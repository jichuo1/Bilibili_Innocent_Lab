// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.hostperf

import android.graphics.Rect
import android.text.TextUtils
import android.view.Choreographer
import android.view.View
import android.widget.TextView
import com.Bilibili_Innocent_Lab.xposedmodule.hook.hostui.common.HostViewVisibility
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.HostThreadGuard
import java.lang.ref.WeakReference
import java.util.WeakHashMap
import kotlin.math.abs

/**
 * 治理宿主 `CustomMarqueeTextView` 的全帧率自旋重绘与重复平台跑马灯循环：
 *
 * 1. 消除 `CustomMarqueeTextView` 在自定义跑马灯启用时同时激活 `android.widget.TextView$Marquee`
 *    导致的双份 `Choreographer` 帧回调（仅使用公开 `TextView.setEllipsize` `MARQUEE -> END` 并在禁用时还原）；
 * 2. 复用 [HostPerfWindowWakeRegistry] 监听离屏唤醒，修复 `onPreDraw` 50ms 节流吞唤醒问题；
 * 3. 对仅因祖先 `alpha <= 0f` 淡入隐藏但几何在屏的视图，首帧允许绘制出有效 DisplayList 后再挂起，
 *    彻底消除控制栏/BGM 控件淡入期间 3–6 帧空白闪烁或永久空白；
 * 4. 在视图 detach 时立即从窗口观察表退订，并在 reattach / `setText` 后可靠恢复自旋链，避免 RecyclerView/ViewPager2 复用卡死；
 * 5. 可见滚动默认通过 `Choreographer.postFrameCallbackDelayed` 对齐 VSync 节流至 30 FPS 并做时间补偿，
 *    消除 `Handler.postDelayed` 非 VSync 对齐造成的 60/90/120Hz 帧率抖动。
 */
internal class HostMarqueeRenderGuard(
    private val accessor: FieldAccessor,
    private val clock: () -> Long = HostPerfWindowWakeRegistry::safeUptimeMs,
    private val visibilityChecker: (View, Rect) -> Boolean = ::isMarqueeViewVisible,
    private val geometryVisibleChecker: (View, Rect) -> Boolean = ::isMarqueeGeometryVisible,
    private val mainThreadCheck: () -> Boolean = HostPerfWindowWakeRegistry::isOnMainThread,
    observerFactory: (View) -> HostPerfWindowWakeRegistry.TreeObserverBinding? =
        HostPerfWindowWakeRegistry::defaultTreeObserverBinding,
    trailingScheduler: HostPerfWindowWakeRegistry.TrailingScheduler? = null,
    private val postDelayed: ((View, Runnable, Long) -> Unit)? = null,
    private val removeCallbacks: ((View, Runnable) -> Unit)? = null,
    private val postOnce: (View, Runnable) -> Unit = { view, runnable ->
        view.post(runnable)
    },
    private val invalidateView: (View) -> Unit = { view -> view.invalidate() },
    private val ellipsizeGetter: (TextView) -> TextUtils.TruncateAt? = { it.ellipsize },
    private val ellipsizeSetter: (TextView, TextUtils.TruncateAt?) -> Unit = { view, truncateAt ->
        view.ellipsize = truncateAt
    },
    private val widthGetter: (View) -> Int = { it.width },
    private val heightGetter: (View) -> Int = { it.height },
    private val onFirstObserved: (() -> Unit)? = null,
    private val onFirstOffscreenPaused: (() -> Unit)? = null,
    private val onFirstPaced: (() -> Unit)? = null
) {
    internal interface FieldAccessor {
        val isBound: Boolean
        fun onInitialized(view: TextView) = Unit
        fun onSetCustomMarqueeEnable(view: TextView, enable: Boolean) = Unit
        fun onAfterSetText(view: TextView, text: CharSequence?) = Unit
        fun isEnabled(view: TextView): Boolean
        fun isScrolling(view: TextView): Boolean
        fun setScrolling(view: TextView, value: Boolean)
        fun getTextWidth(view: TextView): Float
        fun getX1(view: TextView): Float
        fun setX1(view: TextView, value: Float)
        fun getX2(view: TextView): Float
        fun setX2(view: TextView, value: Float)
        fun getSpeed(view: TextView): Float
        fun getGap(view: TextView): Float
    }

    internal enum class DrawAction {
        /** 非自定义跑马灯、文本未超宽或绑定未就绪，完整放行宿主原实现。 */
        PASSTHROUGH,

        /** 控件离屏或尺寸为零，跳过整次 `onDraw` 并交由窗口唤醒监听器接管。 */
        SKIP_OFFSCREEN,

        /** 控件可见（或 `alpha == 0` 首帧绘制有效 DisplayList），已屏蔽原即时 `invalidate()`，需在 `after` 恢复并调度下帧或挂起。 */
        PACED
    }

    private val wakeRegistry = if (trailingScheduler != null) {
        HostPerfWindowWakeRegistry(
            tagPrefix = "host.marquee.guard",
            preDrawIntervalMs = PREDRAW_WAKE_INTERVAL_MS,
            clock = clock,
            mainThreadCheck = mainThreadCheck,
            observerFactory = observerFactory,
            trailingScheduler = trailingScheduler
        )
    } else {
        HostPerfWindowWakeRegistry(
            tagPrefix = "host.marquee.guard",
            preDrawIntervalMs = PREDRAW_WAKE_INTERVAL_MS,
            clock = clock,
            mainThreadCheck = mainThreadCheck,
            observerFactory = observerFactory
        )
    }

    private inner class ViewState(view: TextView) : View.OnAttachStateChangeListener {
        val viewRef = WeakReference(view)
        var suppressedPlatformMarquee = false
        var platformMarqueeFixPosted = false
        var suppressedOriginalStep = false
        var pauseAfterDrawForAlphaZero = false
        var drewInitialFrameWhileAlphaZero = false
        var pausedOffscreen = false
        var resumeOnReattach = false
        var tickPending = false
        var attachListenerInstalled = false
        var lastDrawMs = 0L
        var drawSequence = 0L
        var lastAdvanceMs = 0L
        var lastTickVisibleMs = Long.MIN_VALUE
        var pausedRootRef: WeakReference<View>? = null
        private var scheduledViaChoreographer = false

        val tickRunnable = HostThreadGuard.runnable("host.marquee.guard.tick") {
            onTick(this)
        }

        private val choreographerCallback = Choreographer.FrameCallback {
            HostThreadGuard.run("host.marquee.guard.choreographer_tick") {
                scheduledViaChoreographer = false
                onTick(this)
            }
        }

        fun ensureAttachListener(view: View) {
            if (attachListenerInstalled) return
            view.addOnAttachStateChangeListener(this)
            attachListenerInstalled = true
        }

        fun scheduleTick(view: View, delayMs: Long) {
            if (tickPending) return
            tickPending = true
            val customPost = postDelayed
            if (customPost != null) {
                scheduledViaChoreographer = false
                customPost(view, tickRunnable, delayMs)
                return
            }
            val choreographer = try {
                Choreographer.getInstance()
            } catch (_: Throwable) {
                null
            }
            if (choreographer != null) {
                scheduledViaChoreographer = true
                choreographer.postFrameCallbackDelayed(choreographerCallback, delayMs)
            } else {
                scheduledViaChoreographer = false
                view.postDelayed(tickRunnable, delayMs)
            }
        }

        fun cancelTick(view: View) {
            if (!tickPending) return
            tickPending = false
            val customRemove = removeCallbacks
            if (customRemove != null) {
                customRemove(view, tickRunnable)
                return
            }
            if (scheduledViaChoreographer) {
                scheduledViaChoreographer = false
                try {
                    Choreographer.getInstance().removeFrameCallback(choreographerCallback)
                } catch (_: Throwable) {
                    // JVM 或非 Looper 环境回退
                }
            } else {
                view.removeCallbacks(tickRunnable)
            }
        }

        override fun onViewAttachedToWindow(v: View) = HostThreadGuard.run("host.marquee.guard.attach") {
            val view = v as? TextView ?: return@run
            if (!resumeOnReattach) return@run
            resumeOnReattach = false
            lastAdvanceMs = 0L
            lastTickVisibleMs = Long.MIN_VALUE
            if (accessor.isBound && accessor.isEnabled(view) && accessor.isScrolling(view)) {
                invalidateView(view)
            }
        }

        override fun onViewDetachedFromWindow(v: View) = HostThreadGuard.run("host.marquee.guard.detach") {
            val shouldResumeLater = tickPending || pausedOffscreen || suppressedOriginalStep
            cancelTick(v)
            val view = v as? TextView
            if (view != null) {
                untrackPausedView(view, this)
            }
            pausedOffscreen = false
            pauseAfterDrawForAlphaZero = false
            drewInitialFrameWhileAlphaZero = false
            resumeOnReattach = shouldResumeLater
            lastAdvanceMs = 0L
            lastDrawMs = 0L
            lastTickVisibleMs = Long.MIN_VALUE
        }
    }

    private inner class RootState : HostPerfWindowWakeRegistry.WindowWakeClient {
        val paused = WeakHashMap<TextView, Boolean>()
        private val wakeRect = Rect()

        override fun hasPendingTargets(): Boolean = paused.isNotEmpty()

        override fun onWakeEvent() {
            wakeVisibleViews()
        }

        override fun onRootDetached(rootView: View) {
            if (rootStates[rootView] === this) rootStates.remove(rootView)
            val snapshot = paused.keys.toList()
            paused.clear()
            for (index in 0 until snapshot.size) {
                val view = snapshot[index]
                viewStates[view]?.let { state ->
                    state.pausedOffscreen = false
                    state.pausedRootRef = null
                    state.lastAdvanceMs = 0L
                    state.resumeOnReattach = true
                }
                if (view.isAttachedToWindow) {
                    invalidateView(view)
                }
            }
        }

        private fun wakeVisibleViews() {
            if (paused.isEmpty()) return
            var toWake: ArrayList<TextView>? = null
            val iterator = paused.entries.iterator()
            while (iterator.hasNext()) {
                val view = iterator.next().key
                if (!view.isAttachedToWindow) {
                    iterator.remove()
                    viewStates[view]?.let { state ->
                        state.pausedOffscreen = false
                        state.pausedRootRef = null
                    }
                    continue
                }
                if (widthGetter(view) > 0 && heightGetter(view) > 0 && visibilityChecker(view, wakeRect)) {
                    iterator.remove()
                    if (toWake == null) toWake = ArrayList(2)
                    toWake.add(view)
                }
            }
            if (toWake != null) {
                for (index in 0 until toWake.size) {
                    val view = toWake[index]
                    viewStates[view]?.let { state ->
                        state.pausedOffscreen = false
                        state.pausedRootRef = null
                        state.drewInitialFrameWhileAlphaZero = false
                        state.lastAdvanceMs = 0L
                    }
                    invalidateView(view)
                }
            }
        }
    }

    private val viewStates = WeakHashMap<TextView, ViewState>()
    private val rootStates = WeakHashMap<View, RootState>()
    private val checkRect = Rect()
    private var reportedObserved = false
    private var reportedOffscreenPause = false
    private var reportedPaced = false

    fun onInitialized(view: TextView) {
        if (!mainThreadCheck()) return
        markObserved()
        accessor.onInitialized(view)
        val state = stateFor(view)
        state.ensureAttachListener(view)
        if (!accessor.isBound || accessor.isEnabled(view)) {
            suppressPlatformMarqueeIfNeeded(view, state)
        }
    }

    fun onBeforeSetCustomMarqueeEnable(view: TextView, enable: Boolean) {
        if (!mainThreadCheck()) return
        markObserved()
        val state = stateFor(view)
        state.ensureAttachListener(view)
        if (enable) {
            suppressPlatformMarqueeIfNeeded(view, state)
        } else {
            restorePlatformMarqueeIfNeeded(view, state)
            state.cancelTick(view)
            untrackPausedView(view, state)
            state.pausedOffscreen = false
            state.pauseAfterDrawForAlphaZero = false
            state.drewInitialFrameWhileAlphaZero = false
            state.resumeOnReattach = false
            state.lastAdvanceMs = 0L
            state.lastDrawMs = 0L
        }
    }

    fun onAfterSetCustomMarqueeEnable(view: TextView, enable: Boolean) {
        if (!mainThreadCheck()) return
        accessor.onSetCustomMarqueeEnable(view, enable)
        if (enable) {
            val state = stateFor(view)
            state.lastAdvanceMs = 0L
            state.pausedOffscreen = false
            state.drewInitialFrameWhileAlphaZero = false
            untrackPausedView(view, state)
        }
    }

    fun onAfterSetText(view: TextView, text: CharSequence?) {
        if (!mainThreadCheck()) return
        markObserved()
        accessor.onAfterSetText(view, text)
        val state = stateFor(view)
        state.ensureAttachListener(view)
        if (accessor.isBound && accessor.isEnabled(view)) {
            suppressPlatformMarqueeIfNeeded(view, state)
        }
        val hadActivePacing = state.tickPending || state.pausedOffscreen
        val drawSeqBefore = state.drawSequence
        state.cancelTick(view)
        untrackPausedView(view, state)
        state.pausedOffscreen = false
        state.pauseAfterDrawForAlphaZero = false
        state.drewInitialFrameWhileAlphaZero = false
        state.lastAdvanceMs = 0L
        if (hadActivePacing && view.isAttachedToWindow && accessor.isBound &&
            accessor.isEnabled(view) && accessor.isScrolling(view)
        ) {
            val viewRef = WeakReference(view)
            postOnce(
                view,
                HostThreadGuard.runnable("host.marquee.guard.set_text_wake") {
                    val target = viewRef.get() ?: return@runnable
                    if (!target.isAttachedToWindow) return@runnable
                    val cur = viewStates[target] ?: return@runnable
                    // 若宿主 setText 未触发新 onDraw 且当前无待执行 tick，补一次安全重绘防止跑马灯冻结
                    if (!cur.tickPending && !cur.pausedOffscreen && cur.drawSequence == drawSeqBefore &&
                        accessor.isBound && accessor.isEnabled(target) && accessor.isScrolling(target)
                    ) {
                        invalidateView(target)
                    }
                }
            )
        }
    }

    fun onBeforeDraw(view: TextView): DrawAction {
        if (!mainThreadCheck()) return DrawAction.PASSTHROUGH
        markObserved()
        if (!accessor.isBound) return DrawAction.PASSTHROUGH
        if (!accessor.isEnabled(view)) return DrawAction.PASSTHROUGH

        val state = stateFor(view)
        state.ensureAttachListener(view)
        state.resumeOnReattach = false
        schedulePlatformMarqueeFixIfNeeded(view, state)

        if (!accessor.isScrolling(view)) return DrawAction.PASSTHROUGH

        val width = widthGetter(view)
        val height = heightGetter(view)
        val textWidth = accessor.getTextWidth(view)
        if (!textWidth.isFinite() || textWidth <= 0f) {
            state.cancelTick(view)
            untrackPausedView(view, state)
            state.pausedOffscreen = false
            state.lastAdvanceMs = 0L
            return DrawAction.PASSTHROUGH
        }
        if (width <= 0 || height <= 0) {
            pauseOffscreen(view, state)
            return DrawAction.SKIP_OFFSCREEN
        }
        if (textWidth <= width.toFloat()) {
            state.cancelTick(view)
            untrackPausedView(view, state)
            state.pausedOffscreen = false
            state.lastAdvanceMs = 0L
            return DrawAction.PASSTHROUGH
        }

        val now = clock()
        val recentlyVerifiedVisible = state.lastTickVisibleMs != Long.MIN_VALUE &&
            now >= state.lastTickVisibleMs &&
            now - state.lastTickVisibleMs <= TICK_VISIBILITY_REUSE_MS
        state.lastTickVisibleMs = Long.MIN_VALUE

        if (!recentlyVerifiedVisible && !visibilityChecker(view, checkRect)) {
            // 若几何仍在屏内且仅因 alpha == 0 淡入隐藏，首帧允许绘制有效 DisplayList 后再挂起，消除淡入闪白/永久空白
            if (!state.drewInitialFrameWhileAlphaZero && geometryVisibleChecker(view, checkRect)) {
                state.drewInitialFrameWhileAlphaZero = true
                state.pauseAfterDrawForAlphaZero = true
                state.lastDrawMs = now
                state.drawSequence++
                accessor.setScrolling(view, false)
                state.suppressedOriginalStep = true
                return DrawAction.PACED
            }
            pauseOffscreen(view, state)
            return DrawAction.SKIP_OFFSCREEN
        }

        state.pausedOffscreen = false
        state.pauseAfterDrawForAlphaZero = false
        state.drewInitialFrameWhileAlphaZero = false
        untrackPausedView(view, state)
        if (state.lastAdvanceMs > 0L) {
            val elapsedMs = (now - state.lastAdvanceMs).coerceAtLeast(0L)
            if (elapsedMs > 0L) {
                advanceScrollPositions(view, textWidth, elapsedMs)
                state.lastAdvanceMs = now
            }
        } else {
            state.lastAdvanceMs = now
        }
        state.lastDrawMs = now
        state.drawSequence++
        accessor.setScrolling(view, false)
        state.suppressedOriginalStep = true
        if (!reportedPaced) {
            reportedPaced = true
            onFirstPaced?.let { cb ->
                HostThreadGuard.run("host.marquee.guard.first_paced") { cb() }
            }
        }
        return DrawAction.PACED
    }

    fun onAfterDraw(view: TextView, threw: Boolean = false) {
        if (!mainThreadCheck()) return
        val state = viewStates[view] ?: return
        if (!state.suppressedOriginalStep) return
        state.suppressedOriginalStep = false
        val pauseForAlphaZero = state.pauseAfterDrawForAlphaZero
        state.pauseAfterDrawForAlphaZero = false
        if (accessor.isBound) {
            accessor.setScrolling(view, true)
        }
        if (threw || !view.isAttachedToWindow) return
        if (pauseForAlphaZero) {
            pauseOffscreen(view, state)
            return
        }
        state.scheduleTick(view, TARGET_POST_DELAY_MS)
    }

    internal fun pausedCountFor(rootView: View): Int =
        if (mainThreadCheck()) rootStates[rootView]?.paused?.size ?: 0 else 0

    internal fun watcherCount(): Int =
        if (mainThreadCheck()) rootStates.size else 0

    internal fun isObserving(rootView: View): Boolean =
        if (mainThreadCheck()) wakeRegistry.isObserving(rootView) else false

    private fun markObserved() {
        if (!reportedObserved) {
            reportedObserved = true
            onFirstObserved?.let { cb ->
                HostThreadGuard.run("host.marquee.guard.observed") { cb() }
            }
        }
    }

    private fun stateFor(view: TextView): ViewState =
        viewStates.getOrPut(view) { ViewState(view) }

    private fun suppressPlatformMarqueeIfNeeded(view: TextView, state: ViewState) {
        if (ellipsizeGetter(view) == TextUtils.TruncateAt.MARQUEE) {
            state.suppressedPlatformMarquee = true
            ellipsizeSetter(view, TextUtils.TruncateAt.END)
        }
    }

    private fun restorePlatformMarqueeIfNeeded(view: TextView, state: ViewState) {
        if (state.suppressedPlatformMarquee) {
            state.suppressedPlatformMarquee = false
            if (ellipsizeGetter(view) == TextUtils.TruncateAt.END) {
                ellipsizeSetter(view, TextUtils.TruncateAt.MARQUEE)
            }
        }
    }

    private fun schedulePlatformMarqueeFixIfNeeded(view: TextView, state: ViewState) {
        if (state.platformMarqueeFixPosted) return
        if (ellipsizeGetter(view) != TextUtils.TruncateAt.MARQUEE) return
        state.platformMarqueeFixPosted = true
        val viewRef = WeakReference(view)
        postOnce(
            view,
            HostThreadGuard.runnable("host.marquee.guard.ellipsize") {
                state.platformMarqueeFixPosted = false
                val target = viewRef.get() ?: return@runnable
                if (!target.isAttachedToWindow) return@runnable
                if (!accessor.isBound || accessor.isEnabled(target)) {
                    suppressPlatformMarqueeIfNeeded(target, state)
                }
            }
        )
    }

    private fun advanceScrollPositions(view: TextView, textWidth: Float, elapsedMs: Long) {
        val speed = accessor.getSpeed(view)
        if (!speed.isFinite() || speed <= 0f || !textWidth.isFinite() || textWidth <= 0f) return
        val gap = accessor.getGap(view).let { if (it.isFinite() && it >= 0f) it else 0f }
        val frameFactor = (elapsedMs.toFloat() / BASELINE_60HZ_FRAME_MS).coerceAtMost(MAX_FRAME_FACTOR)
        val step = speed * frameFactor
        if (step <= 0f) return

        var x1 = accessor.getX1(view) - step
        var x2 = accessor.getX2(view) - step
        val cycle = textWidth + gap
        if (cycle > 0f) {
            if (x1 < -textWidth) {
                x1 = x2 + cycle
            }
            if (x2 < -textWidth) {
                x2 = x1 + cycle
            }
        }
        accessor.setX1(view, x1)
        accessor.setX2(view, x2)
    }

    private fun onTick(state: ViewState) {
        state.tickPending = false
        val view = state.viewRef.get() ?: return
        if (!view.isAttachedToWindow || !accessor.isBound) return
        if (!accessor.isEnabled(view) || !accessor.isScrolling(view)) return
        val width = widthGetter(view)
        val height = heightGetter(view)
        if (width <= 0 || height <= 0) {
            pauseOffscreen(view, state)
            return
        }
        if (accessor.getTextWidth(view) <= width.toFloat()) return

        if (!visibilityChecker(view, checkRect)) {
            pauseOffscreen(view, state)
            return
        }

        val now = clock()
        val elapsedSinceDraw = (now - state.lastDrawMs).coerceAtLeast(0L)
        val remaining = TARGET_POST_DELAY_MS - elapsedSinceDraw
        if (remaining > EARLY_TICK_TOLERANCE_MS) {
            state.scheduleTick(view, remaining)
            return
        }
        state.lastTickVisibleMs = now
        invalidateView(view)
    }

    private fun pauseOffscreen(view: TextView, state: ViewState) {
        state.cancelTick(view)
        state.pausedOffscreen = true
        state.lastAdvanceMs = 0L
        if (!reportedOffscreenPause) {
            reportedOffscreenPause = true
            onFirstOffscreenPaused?.let { cb ->
                HostThreadGuard.run("host.marquee.guard.first_offscreen") { cb() }
            }
        }
        if (!view.isAttachedToWindow) return
        val root = view.rootView ?: return
        val rootState = rootStates.getOrPut(root) { RootState() }
        rootState.paused[view] = java.lang.Boolean.TRUE
        state.pausedRootRef = WeakReference(root)
        wakeRegistry.ensureRegistered(root, rootState)
    }

    private fun untrackPausedView(view: TextView, state: ViewState) {
        val root = state.pausedRootRef?.get()
        state.pausedRootRef = null
        if (root == null) return
        val rootState = rootStates[root] ?: return
        rootState.paused.remove(view)
        wakeRegistry.stopIfIdle(root)
    }

    companion object {
        /**
         * 目标 30 FPS（33.3ms 周期）的 VSync 延迟提前量：配合 `Choreographer.postFrameCallbackDelayed`
         * 在 60Hz（÷2）、90Hz（÷3）、120Hz（÷4）屏幕上稳定对齐 VSync，消除 2:3 抖动。
         */
        internal const val TARGET_POST_DELAY_MS = 26L

        /** 若因宿主自身滚动刚刚重绘过，距离目标周期超过该阈值时顺延下一次 tick，避免过早失效。 */
        private const val EARLY_TICK_TOLERANCE_MS = 2L

        /** 宿主原速 `f` 以 60Hz 单帧为基准，按真实耗时等比补偿保证跨刷新率滚动速度一致。 */
        internal const val BASELINE_60HZ_FRAME_MS = 16.666666f

        /** 单帧最大补偿倍率（约 66ms），防止长卡顿或恢复首帧文字瞬移。 */
        internal const val MAX_FRAME_FACTOR = 4.0f

        internal const val PREDRAW_WAKE_INTERVAL_MS = 50L

        /** `onTick` 刚完成可见性校验并触发 `invalidate()` 后，同帧 `onBeforeDraw` 复用结果避免双次树遍历。 */
        internal const val TICK_VISIBILITY_REUSE_MS = 8L

        internal fun matchesFloatApprox(actual: Float, expected: Float, tolerance: Float = 1.0f): Boolean =
            actual.isFinite() && expected.isFinite() && abs(actual - expected) <= tolerance

        internal fun isMarqueeViewVisible(view: View, rect: Rect): Boolean {
            if (!view.isAttachedToWindow) return false
            if (!HostViewVisibility.visible(view, rect)) return false
            return rect.width() > 0 && rect.height() > 0
        }

        internal fun isMarqueeGeometryVisible(view: View, rect: Rect): Boolean {
            if (!view.isAttachedToWindow || !view.isShown) return false
            return view.getGlobalVisibleRect(rect) && rect.width() > 0 && rect.height() > 0
        }
    }
}

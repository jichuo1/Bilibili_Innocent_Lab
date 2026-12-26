// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.Bilibili_Innocent_Lab.xposedmodule.hook.hostui.common

import android.graphics.Rect
import android.os.Looper
import android.os.SystemClock
import android.text.TextUtils
import android.view.View
import android.view.ViewTreeObserver
import android.widget.TextView
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.HostThreadGuard
import java.lang.ref.WeakReference
import java.util.WeakHashMap
import kotlin.math.abs

/**
 * 治理宿主 `CustomMarqueeTextView` 的全帧率自旋重绘与重复平台跑马灯循环（零视觉与功能损失）：
 * 1. 消除 `CustomMarqueeTextView` 在自定义跑马灯启用时同时激活 `android.widget.TextView$Marquee`
 *    导致的双份 `Choreographer` 帧回调（自定义 `onDraw` 不会调用 `super.onDraw`，平台跑马灯完全白跑）；
 *    仅使用公开 `TextView.setEllipsize`（`MARQUEE -> END`）在禁用时完整还原，不碰隐藏 API；
 * 2. 控件完全离屏、零尺寸或不可见时（例如切换至评论页的 `ViewPager2` 离屏简介页、滑出列表、全屏遮盖、
 *    隐藏的 `GeminiPlayerBgmWidget`）完全挂起绘制与失效循环（`0 FPS`），避免 `RenderThread`
 *    每帧全树遍历 `prepareTree`；回到可见区首帧立即无缝唤醒；
 * 3. 控件可见且文本超宽滚动时，以 `30 FPS` 时间补偿步进替代每 VSync 无条件 `invalidate()`，
 *    保持与 60Hz 相同的物理滚动速度与相位连续性，同时在 60/90/120Hz 屏幕上将整窗 UI/RenderThread 重绘削减 50%–75%。
 */
internal class HostMarqueeRenderGuard(
    private val accessor: FieldAccessor,
    private val clock: () -> Long = SystemClock::uptimeMillis,
    private val visibilityChecker: (View, Rect) -> Boolean = ::isMarqueeViewVisible,
    private val mainThreadCheck: () -> Boolean = ::isOnMainThread,
    private val observerFactory: (View) -> HostOffscreenAnimatedDrawableGuard.TreeObserverBinding? =
        HostOffscreenAnimatedDrawableGuard::defaultTreeObserverBinding,
    private val postDelayed: (View, Runnable, Long) -> Unit = { view, runnable, delayMs ->
        view.postDelayed(runnable, delayMs)
    },
    private val removeCallbacks: (View, Runnable) -> Unit = { view, runnable ->
        view.removeCallbacks(runnable)
    },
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

        /** 控件可见且正在滚动，已按时间补偿步进并屏蔽原即时 `invalidate()`，需在 `after` 恢复并调度下帧。 */
        PACED
    }

    private inner class ViewState(view: TextView) : View.OnAttachStateChangeListener {
        val viewRef = WeakReference(view)
        var suppressedPlatformMarquee = false
        var platformMarqueeFixPosted = false
        var suppressedOriginalStep = false
        var pausedOffscreen = false
        var tickPending = false
        var attachListenerInstalled = false
        var lastDrawMs = 0L
        var lastAdvanceMs = 0L
        var lastTickVisibleMs = Long.MIN_VALUE

        val tickRunnable = Runnable {
            HostThreadGuard.run("host.marquee.guard.tick") {
                onTick(this)
            }
        }

        fun ensureAttachListener(view: View) {
            if (attachListenerInstalled) return
            view.addOnAttachStateChangeListener(this)
            attachListenerInstalled = true
        }

        fun cancelTick(view: View) {
            if (!tickPending) return
            tickPending = false
            removeCallbacks(view, tickRunnable)
        }

        override fun onViewAttachedToWindow(v: View) = Unit

        override fun onViewDetachedFromWindow(v: View) = HostThreadGuard.run("host.marquee.guard.detach") {
            cancelTick(v)
            pausedOffscreen = false
            lastAdvanceMs = 0L
            lastDrawMs = 0L
            lastTickVisibleMs = Long.MIN_VALUE
        }
    }

    private val viewStates = WeakHashMap<TextView, ViewState>()
    private val watchers = WeakHashMap<View, WindowWakeWatcher>()
    private val checkRect = Rect()
    private var reportedOffscreenPause = false
    private var reportedPaced = false

    fun onInitialized(view: TextView) {
        if (!mainThreadCheck()) return
        accessor.onInitialized(view)
        val state = stateFor(view)
        state.ensureAttachListener(view)
        if (!accessor.isBound || accessor.isEnabled(view)) {
            suppressPlatformMarqueeIfNeeded(view, state)
        }
    }

    fun onBeforeSetCustomMarqueeEnable(view: TextView, enable: Boolean) {
        if (!mainThreadCheck()) return
        val state = stateFor(view)
        state.ensureAttachListener(view)
        if (enable) {
            suppressPlatformMarqueeIfNeeded(view, state)
        } else {
            restorePlatformMarqueeIfNeeded(view, state)
            state.cancelTick(view)
            state.pausedOffscreen = false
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
        }
    }

    fun onAfterSetText(view: TextView, text: CharSequence?) {
        if (!mainThreadCheck()) return
        accessor.onAfterSetText(view, text)
        val state = stateFor(view)
        state.ensureAttachListener(view)
        if (accessor.isBound && accessor.isEnabled(view)) {
            suppressPlatformMarqueeIfNeeded(view, state)
        }
        state.cancelTick(view)
        state.pausedOffscreen = false
        state.lastAdvanceMs = 0L
        state.lastDrawMs = 0L
    }

    fun onBeforeDraw(view: TextView): DrawAction {
        if (!mainThreadCheck()) return DrawAction.PASSTHROUGH
        if (!accessor.isBound) return DrawAction.PASSTHROUGH
        if (!accessor.isEnabled(view)) return DrawAction.PASSTHROUGH

        val state = stateFor(view)
        state.ensureAttachListener(view)
        schedulePlatformMarqueeFixIfNeeded(view, state)

        if (!accessor.isScrolling(view)) return DrawAction.PASSTHROUGH

        val width = widthGetter(view)
        val height = heightGetter(view)
        val textWidth = accessor.getTextWidth(view)
        if (!textWidth.isFinite() || textWidth <= 0f) {
            state.cancelTick(view)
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
            pauseOffscreen(view, state)
            return DrawAction.SKIP_OFFSCREEN
        }

        state.pausedOffscreen = false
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
        accessor.setScrolling(view, false)
        state.suppressedOriginalStep = true
        if (!reportedPaced) {
            reportedPaced = true
            onFirstPaced?.invoke()
        }
        return DrawAction.PACED
    }

    fun onAfterDraw(view: TextView, threw: Boolean = false) {
        if (!mainThreadCheck()) return
        val state = viewStates[view] ?: return
        if (!state.suppressedOriginalStep) return
        state.suppressedOriginalStep = false
        if (accessor.isBound) {
            accessor.setScrolling(view, true)
        }
        if (threw || !view.isAttachedToWindow) return
        if (!state.tickPending) {
            state.tickPending = true
            postDelayed(view, state.tickRunnable, TARGET_POST_DELAY_MS)
        }
    }

    internal fun pausedCountFor(rootView: View): Int = watchers[rootView]?.pausedCount() ?: 0

    internal fun watcherCount(): Int = watchers.size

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
        postOnce(view, Runnable {
            HostThreadGuard.run("host.marquee.guard.ellipsize") {
                state.platformMarqueeFixPosted = false
                if (!view.isAttachedToWindow) return@run
                if (!accessor.isBound || accessor.isEnabled(view)) {
                    suppressPlatformMarqueeIfNeeded(view, state)
                }
            }
        })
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
            state.tickPending = true
            postDelayed(view, state.tickRunnable, remaining)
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
            onFirstOffscreenPaused?.invoke()
        }
        if (!view.isAttachedToWindow) return
        val root = view.rootView ?: return
        val watcher = watchers.getOrPut(root) { WindowWakeWatcher(root) }
        watcher.pause(view)
    }

    private inner class WindowWakeWatcher(rootView: View) :
        ViewTreeObserver.OnScrollChangedListener,
        ViewTreeObserver.OnGlobalLayoutListener,
        ViewTreeObserver.OnPreDrawListener,
        View.OnAttachStateChangeListener {
        private val rootRef = WeakReference(rootView)
        private val paused = WeakHashMap<TextView, Boolean>()
        private val wakeRect = Rect()
        private var observer: HostOffscreenAnimatedDrawableGuard.TreeObserverBinding? = null
        private var observing = false
        private var attachListenerInstalled = false
        private var lastPreDrawCheckMs = Long.MIN_VALUE

        fun pause(view: TextView) {
            paused[view] = java.lang.Boolean.TRUE
            ensureObserving()
        }

        fun pausedCount(): Int = paused.size

        private fun ensureObserving() {
            val root = rootRef.get() ?: return
            if (!root.isAttachedToWindow) return
            if (!attachListenerInstalled) {
                root.addOnAttachStateChangeListener(this)
                attachListenerInstalled = true
            }
            val current = observerFactory(root) ?: return
            if (!current.isAlive) return
            if (observing && current.matches(observer)) return
            stopObserving()
            current.addOnScrollChangedListener(this)
            current.addOnGlobalLayoutListener(this)
            current.addOnPreDrawListener(this)
            observer = current
            observing = true
            lastPreDrawCheckMs = clock()
        }

        private fun stopObserving() {
            val current = observer
            if (current != null && current.isAlive) {
                current.removeOnScrollChangedListener(this)
                current.removeOnGlobalLayoutListener(this)
                current.removeOnPreDrawListener(this)
            }
            observer = null
            observing = false
        }

        override fun onScrollChanged() = HostThreadGuard.run("host.marquee.guard.scroll") {
            wakeVisibleViews()
        }

        override fun onGlobalLayout() = HostThreadGuard.run("host.marquee.guard.layout") {
            wakeVisibleViews()
        }

        override fun onPreDraw(): Boolean = HostThreadGuard.call("host.marquee.guard.predraw", true) {
            if (paused.isEmpty()) {
                stopObserving()
                return@call true
            }
            val now = clock()
            if (lastPreDrawCheckMs != Long.MIN_VALUE && now - lastPreDrawCheckMs < PREDRAW_WAKE_INTERVAL_MS) {
                return@call true
            }
            lastPreDrawCheckMs = now
            wakeVisibleViews()
            true
        }

        override fun onViewAttachedToWindow(v: View) = HostThreadGuard.run("host.marquee.guard.root_attach") {
            if (paused.isNotEmpty()) ensureObserving()
        }

        override fun onViewDetachedFromWindow(v: View) = HostThreadGuard.run("host.marquee.guard.root_detach") {
            stopObserving()
            paused.clear()
            v.removeOnAttachStateChangeListener(this)
            attachListenerInstalled = false
            if (watchers[v] === this) watchers.remove(v)
        }

        private fun wakeVisibleViews() {
            if (paused.isEmpty()) {
                stopObserving()
                return
            }
            var toWake: ArrayList<TextView>? = null
            val iterator = paused.entries.iterator()
            while (iterator.hasNext()) {
                val view = iterator.next().key
                if (!view.isAttachedToWindow) {
                    iterator.remove()
                    continue
                }
                if (widthGetter(view) > 0 && heightGetter(view) > 0 && visibilityChecker(view, wakeRect)) {
                    iterator.remove()
                    if (toWake == null) toWake = ArrayList(2)
                    toWake.add(view)
                }
            }
            if (paused.isEmpty()) stopObserving()
            if (toWake != null) {
                for (index in 0 until toWake.size) {
                    val view = toWake[index]
                    viewStates[view]?.let { state ->
                        state.pausedOffscreen = false
                        state.lastAdvanceMs = 0L
                    }
                    invalidateView(view)
                }
            }
        }
    }

    companion object {
        /**
         * 目标 30 FPS（33.3ms 周期）的 `postDelayed` 提前量：在 60Hz（÷2）、90Hz（÷3）、
         * 120Hz（÷4）屏幕上均稳定命中整除 VSync，无 3:2 抖动。
         */
        internal const val TARGET_POST_DELAY_MS = 26L

        /** 若因宿主自身滚动刚刚重绘过，距离目标周期超过该阈值时顺延下一次 tick，避免过早失效。 */
        private const val EARLY_TICK_TOLERANCE_MS = 2L

        /** 宿主原速 `f` 以 60Hz 单帧为基准，按真实耗时等比补偿保证跨刷新率滚动速度一致。 */
        internal const val BASELINE_60HZ_FRAME_MS = 16.666666f

        /** 单帧最大补偿倍率（约 66ms），防止长卡顿或恢复首帧文字瞬移。 */
        internal const val MAX_FRAME_FACTOR = 4.0f

        private const val PREDRAW_WAKE_INTERVAL_MS = 50L

        /** `onTick` 刚完成可见性校验并触发 `invalidate()` 后，同帧 `onBeforeDraw` 复用结果避免双次树遍历。 */
        internal const val TICK_VISIBILITY_REUSE_MS = 8L

        internal fun matchesFloatApprox(actual: Float, expected: Float, tolerance: Float = 1.0f): Boolean =
            actual.isFinite() && expected.isFinite() && abs(actual - expected) <= tolerance

        private fun isOnMainThread(): Boolean {
            val main = Looper.getMainLooper() ?: return true
            return Looper.myLooper() === main
        }

        internal fun isMarqueeViewVisible(view: View, rect: Rect): Boolean {
            if (!view.isAttachedToWindow) return false
            if (!HostViewVisibility.visible(view, rect)) return false
            return rect.width() > 0 && rect.height() > 0
        }
    }
}

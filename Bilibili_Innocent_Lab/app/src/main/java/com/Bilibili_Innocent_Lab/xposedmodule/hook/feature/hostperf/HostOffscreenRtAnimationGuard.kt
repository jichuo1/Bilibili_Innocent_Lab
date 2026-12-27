// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.hostperf

import android.graphics.Rect
import android.graphics.drawable.Animatable
import android.graphics.drawable.AnimatedImageDrawable
import android.graphics.drawable.Drawable
import android.os.Build
import android.view.View
import android.widget.ImageView
import com.Bilibili_Innocent_Lab.xposedmodule.hook.hostui.common.HostViewVisibility
import java.lang.ref.WeakReference
import java.util.WeakHashMap

/**
 * 暂停完全离屏且确认无限循环的 RenderThread 原生动画（如 `REPEAT_INFINITE` 的
 * `AnimatedImageDrawable` 及显式认证循环的 `AnimatedVectorDrawable`），
 * 防止主线程休眠时 `CanvasContext::prepareTree` 仍每帧 GPU 空转。
 *
 * 与旧版相比修复：
 * 1. 复用 [HostPerfWindowWakeRegistry]，`onPreDraw` 节流按剩余窗口补排尾随唤醒，root detach 时先恢复再清表；
 * 2. 全部公开入口均校验主线程，内部重入标记使用 `ThreadLocal<Int>` 并在归零时 `.remove()`；
 * 3. 使用代次 token + 待消费合成回调计数（`pendingSyntheticEnds/Starts`），`onExternalStart` 不再清空
 *    滞留合成 `onAnimationEnd` 抑制，杜绝伪结束回调泄漏；
 * 4. 仅暂停 `isInfiniteLoop(drawable) == true` 的动画，防止一次性/有限次动效回屏后被从首帧重播；
 * 5. 多宿主/共享 `Drawable` 标记为 `multiHost` 后立即恢复并永久豁免；
 * 6. 恢复/暂停前校验 `ownerHoldsDrawable(owner, drawable)`，杜绝 `RecyclerView` 复用旧 `ImageView` 误唤醒解绑动图；
 * 7. `pushDrawingOwner(view)` / `popDrawingOwner(view)` 按 View 严格配对并清理死引用。
 */
internal class HostOffscreenRtAnimationGuard(
    private val isRunning: (Drawable) -> Boolean = { (it as? Animatable)?.isRunning == true },
    private val isInfiniteLoop: (Drawable) -> Boolean = ::isInfiniteLoopDrawable,
    private val startDrawable: (Drawable) -> Unit = { (it as? Animatable)?.start() },
    private val stopDrawable: (Drawable) -> Unit = { (it as? Animatable)?.stop() },
    private val invalidateOwner: (View) -> Unit = { it.invalidate() },
    private val ownerHoldsDrawable: (View, Drawable) -> Boolean = ::defaultOwnerHoldsDrawable,
    private val clock: () -> Long = HostPerfWindowWakeRegistry::safeUptimeMs,
    private val visibilityChecker: (View, Rect) -> Boolean = ::isOwnerVisible,
    private val laidOutChecker: (View) -> Boolean = { it.width > 0 && it.height > 0 },
    private val mainThreadCheck: () -> Boolean = HostPerfWindowWakeRegistry::isOnMainThread,
    observerFactory: (View) -> HostPerfWindowWakeRegistry.TreeObserverBinding? =
        HostPerfWindowWakeRegistry::defaultTreeObserverBinding,
    trailingScheduler: HostPerfWindowWakeRegistry.TrailingScheduler? = null,
    private val onFirstPaused: ((Drawable, View) -> Unit)? = null,
    private val onStateRemoved: ((Drawable) -> Unit)? = null
) {
    private val wakeRegistry = if (trailingScheduler != null) {
        HostPerfWindowWakeRegistry(
            tagPrefix = "host.rt_anim.guard",
            preDrawIntervalMs = PREDRAW_SYNC_INTERVAL_MS,
            clock = clock,
            mainThreadCheck = mainThreadCheck,
            observerFactory = observerFactory,
            trailingScheduler = trailingScheduler
        )
    } else {
        HostPerfWindowWakeRegistry(
            tagPrefix = "host.rt_anim.guard",
            preDrawIntervalMs = PREDRAW_SYNC_INTERVAL_MS,
            clock = clock,
            mainThreadCheck = mainThreadCheck,
            observerFactory = observerFactory
        )
    }

    private class TrackedEntry(owner: View, var fromDrawingOwner: Boolean) {
        var ownerRef: WeakReference<View> = WeakReference(owner)
        var pausedByGuard = false
        var multiHost = false
        var generation = 0L
        var pendingSyntheticEnds = 0
        var suppressEndUntilMs = 0L
        var pendingSyntheticStarts = 0
        var suppressStartUntilMs = 0L
    }

    private val statesByRoot = WeakHashMap<View, WindowRtAnimState>()
    private val statesByDrawable = WeakHashMap<Drawable, WindowRtAnimState>()
    private val activeDrawOwners = ArrayList<WeakReference<View>>(4)
    private val guardDepth = ThreadLocal<Int>()
    private var reportedFirstPause = false

    private fun isInGuardCall(): Boolean = (guardDepth.get() ?: 0) > 0

    private inline fun <T> withGuardCall(block: () -> T): T {
        val next = (guardDepth.get() ?: 0) + 1
        guardDepth.set(next)
        return try {
            block()
        } finally {
            val remaining = next - 1
            if (remaining <= 0) {
                guardDepth.remove()
            } else {
                guardDepth.set(remaining)
            }
        }
    }

    fun pushDrawingOwner(view: View) {
        if (!mainThreadCheck()) return
        compactDeadDrawOwners()
        activeDrawOwners.add(WeakReference(view))
    }

    fun popDrawingOwner(view: View? = null) {
        if (!mainThreadCheck()) return
        if (view != null) {
            for (index in activeDrawOwners.size - 1 downTo 0) {
                val current = activeDrawOwners[index].get()
                if (current == null) {
                    activeDrawOwners.removeAt(index)
                } else if (current === view) {
                    activeDrawOwners.removeAt(index)
                    break
                }
            }
            return
        }
        if (activeDrawOwners.isNotEmpty()) {
            activeDrawOwners.removeAt(activeDrawOwners.size - 1)
        }
        compactDeadDrawOwners()
    }

    fun currentDrawingOwner(): View? {
        if (!mainThreadCheck()) return null
        for (index in activeDrawOwners.size - 1 downTo 0) {
            val view = activeDrawOwners[index].get()
            if (view != null) return view
            activeDrawOwners.removeAt(index)
        }
        return null
    }

    private fun compactDeadDrawOwners() {
        for (index in activeDrawOwners.size - 1 downTo 0) {
            if (activeDrawOwners[index].get() == null) {
                activeDrawOwners.removeAt(index)
            }
        }
    }

    fun onDrawableDrawn(drawable: Drawable, ownerView: View, fromDrawingOwner: Boolean = false) {
        if (!mainThreadCheck()) return
        if (!ownerView.isAttachedToWindow) return
        val existingState = statesByDrawable[drawable]
        if (existingState != null) {
            val existingEntry = existingState.entryFor(drawable)
            if (existingEntry != null) {
                if (existingEntry.multiHost) return
                val previousOwner = existingEntry.ownerRef.get()
                if (previousOwner != null && previousOwner !== ownerView && ownerHoldsDrawable(previousOwner, drawable)) {
                    // 同一 Drawable 实例被多个存活宿主同时引用，立即恢复并永久豁免。
                    existingEntry.multiHost = true
                    if (existingEntry.pausedByGuard) {
                        existingState.resumeEntry(drawable, previousOwner, existingEntry)
                    }
                    existingState.removeDrawable(drawable, keepMultiHostMarker = true)
                    return
                }
            }
        }
        val root = ownerView.rootView ?: ownerView
        if (existingState != null && existingState.rootViewOrNull() !== root) {
            existingState.removeDrawable(drawable)
        }
        val state = statesByRoot.getOrPut(root) { WindowRtAnimState(root) }
        val entry = state.track(drawable, ownerView, fromDrawingOwner)
        statesByDrawable[drawable] = state
        state.syncEntry(drawable, entry)
    }

    fun onExternalStart(drawable: Drawable) {
        if (isInGuardCall() || !mainThreadCheck()) return
        val state = statesByDrawable[drawable] ?: return
        val entry = state.entryFor(drawable) ?: return
        if (entry.multiHost) return
        entry.pausedByGuard = false
        // 故意不清空 pendingSyntheticEnds / suppressEndUntilMs，确保先前由护卫 stop() 排入队列的滞留伪结束回调仍被屏蔽。
        entry.pendingSyntheticStarts = 0
        entry.suppressStartUntilMs = 0L
        state.syncEntry(drawable, entry)
    }

    fun onExternalStop(drawable: Drawable) {
        if (isInGuardCall() || !mainThreadCheck()) return
        val state = statesByDrawable.remove(drawable) ?: return
        state.removeDrawable(drawable)
        onStateRemoved?.invoke(drawable)
    }

    fun shouldSuppressEndCallback(drawable: Drawable): Boolean {
        if (!mainThreadCheck()) return false
        val entry = statesByDrawable[drawable]?.entryFor(drawable) ?: return false
        if (entry.pausedByGuard) {
            if (entry.pendingSyntheticEnds > 0) entry.pendingSyntheticEnds--
            return true
        }
        if (entry.pendingSyntheticEnds > 0 && clock() <= entry.suppressEndUntilMs) {
            entry.pendingSyntheticEnds--
            return true
        }
        return false
    }

    fun shouldSuppressStartCallback(drawable: Drawable): Boolean {
        if (!mainThreadCheck()) return false
        val entry = statesByDrawable[drawable]?.entryFor(drawable) ?: return false
        if (entry.pendingSyntheticStarts > 0 && clock() <= entry.suppressStartUntilMs) {
            entry.pendingSyntheticStarts--
            return true
        }
        return false
    }

    internal fun isPausedByGuard(drawable: Drawable): Boolean =
        if (mainThreadCheck()) statesByDrawable[drawable]?.entryFor(drawable)?.pausedByGuard == true else false

    internal fun isMultiHostExempt(drawable: Drawable): Boolean =
        if (mainThreadCheck()) statesByDrawable[drawable]?.entryFor(drawable)?.multiHost == true else false

    internal fun trackedCountFor(rootView: View): Int =
        if (mainThreadCheck()) statesByRoot[rootView]?.trackedCount() ?: 0 else 0

    internal fun activeDrawOwnerCount(): Int =
        if (mainThreadCheck()) activeDrawOwners.size else 0

    private fun entryStillBound(owner: View, drawable: Drawable, entry: TrackedEntry): Boolean {
        if (entry.fromDrawingOwner) {
            return drawable.callback == null
        }
        return ownerHoldsDrawable(owner, drawable)
    }

    private inner class WindowRtAnimState(rootView: View) : HostPerfWindowWakeRegistry.WindowWakeClient {
        private val rootRef = WeakReference(rootView)
        private val entries = WeakHashMap<Drawable, TrackedEntry>()
        private val rect = Rect()

        fun rootViewOrNull(): View? = rootRef.get()

        fun trackedCount(): Int = entries.size

        fun entryFor(drawable: Drawable): TrackedEntry? = entries[drawable]

        fun track(drawable: Drawable, owner: View, fromDrawingOwner: Boolean): TrackedEntry {
            val existing = entries[drawable]
            if (existing != null) {
                existing.ownerRef = WeakReference(owner)
                existing.fromDrawingOwner = fromDrawingOwner
                rootRef.get()?.let { wakeRegistry.ensureRegistered(it, this) }
                return existing
            }
            val created = TrackedEntry(owner, fromDrawingOwner)
            entries[drawable] = created
            rootRef.get()?.let { wakeRegistry.ensureRegistered(it, this) }
            return created
        }

        fun removeDrawable(drawable: Drawable, keepMultiHostMarker: Boolean = false) {
            if (keepMultiHostMarker) {
                // 保留 multiHost 标记避免后续重复接管，同时释放观察者若已无活跃目标。
                if (!hasPendingTargets()) {
                    rootRef.get()?.let { wakeRegistry.stopIfIdle(it) }
                }
                return
            }
            entries.remove(drawable)
            if (statesByDrawable[drawable] === this) {
                statesByDrawable.remove(drawable)
            }
            if (!hasPendingTargets()) {
                rootRef.get()?.let { wakeRegistry.stopIfIdle(it) }
            }
        }

        override fun hasPendingTargets(): Boolean {
            for (entry in entries.values) {
                if (!entry.multiHost) return true
            }
            return false
        }

        override fun onWakeEvent() {
            syncAll()
        }

        override fun onRootDetached(rootView: View) {
            if (statesByRoot[rootView] === this) statesByRoot.remove(rootView)
            val snapshot = entries.entries.toList()
            entries.clear()
            for (index in 0 until snapshot.size) {
                val (drawable, entry) = snapshot[index]
                if (statesByDrawable[drawable] === this) {
                    statesByDrawable.remove(drawable)
                }
                if (entry.pausedByGuard && !entry.multiHost) {
                    val owner = entry.ownerRef.get()
                    if (owner != null && entryStillBound(owner, drawable, entry)) {
                        resumeEntry(drawable, owner, entry, invalidate = false)
                    }
                }
                onStateRemoved?.invoke(drawable)
            }
        }

        fun syncEntry(drawable: Drawable, entry: TrackedEntry) {
            if (entry.multiHost) return
            val root = rootRef.get()
            if (root == null || !root.isAttachedToWindow) {
                clearAllAndResume()
                return
            }
            val owner = entry.ownerRef.get()
            if (owner == null || !owner.isAttachedToWindow || !entryStillBound(owner, drawable, entry)) {
                removeDrawable(drawable)
                onStateRemoved?.invoke(drawable)
                return
            }
            val visible = visibilityChecker(owner, rect)
            if (!visible) {
                if (!entry.pausedByGuard && laidOutChecker(owner) && isInfiniteLoop(drawable) && isRunning(drawable)) {
                    pauseEntry(drawable, owner, entry)
                }
            } else if (entry.pausedByGuard) {
                resumeEntry(drawable, owner, entry)
            }
        }

        fun syncAll() {
            val root = rootRef.get()
            if (root == null || !root.isAttachedToWindow) {
                clearAllAndResume()
                return
            }
            if (entries.isEmpty()) return

            var toRemove: ArrayList<Drawable>? = null
            var toPause: ArrayList<Triple<Drawable, View, TrackedEntry>>? = null
            var toResume: ArrayList<Triple<Drawable, View, TrackedEntry>>? = null

            for ((drawable, entry) in entries) {
                if (entry.multiHost) continue
                val owner = entry.ownerRef.get()
                if (owner == null || !owner.isAttachedToWindow || !entryStillBound(owner, drawable, entry)) {
                    if (toRemove == null) toRemove = ArrayList(2)
                    toRemove.add(drawable)
                    continue
                }
                val visible = visibilityChecker(owner, rect)
                if (!visible) {
                    if (!entry.pausedByGuard && laidOutChecker(owner) && isInfiniteLoop(drawable) && isRunning(drawable)) {
                        if (toPause == null) toPause = ArrayList(2)
                        toPause.add(Triple(drawable, owner, entry))
                    }
                } else if (entry.pausedByGuard) {
                    if (toResume == null) toResume = ArrayList(2)
                    toResume.add(Triple(drawable, owner, entry))
                }
            }

            if (toRemove != null) {
                for (index in 0 until toRemove.size) {
                    val dead = toRemove[index]
                    entries.remove(dead)
                    if (statesByDrawable[dead] === this) statesByDrawable.remove(dead)
                    onStateRemoved?.invoke(dead)
                }
            }
            if (toPause != null) {
                for (index in 0 until toPause.size) {
                    val (drawable, owner, entry) = toPause[index]
                    pauseEntry(drawable, owner, entry)
                }
            }
            if (toResume != null) {
                for (index in 0 until toResume.size) {
                    val (drawable, owner, entry) = toResume[index]
                    resumeEntry(drawable, owner, entry)
                }
            }
        }

        private fun pauseEntry(drawable: Drawable, owner: View, entry: TrackedEntry) {
            entry.generation++
            entry.pausedByGuard = true
            entry.pendingSyntheticEnds++
            entry.suppressEndUntilMs = clock() + CALLBACK_SUPPRESS_WINDOW_MS
            withGuardCall {
                stopDrawable(drawable)
            }
            if (!reportedFirstPause) {
                reportedFirstPause = true
                onFirstPaused?.invoke(drawable, owner)
            }
        }

        fun resumeEntry(
            drawable: Drawable,
            owner: View,
            entry: TrackedEntry,
            invalidate: Boolean = true
        ) {
            entry.generation++
            entry.pausedByGuard = false
            entry.pendingSyntheticStarts++
            entry.suppressStartUntilMs = clock() + CALLBACK_SUPPRESS_WINDOW_MS
            withGuardCall {
                startDrawable(drawable)
            }
            if (invalidate) {
                invalidateOwner(owner)
            }
        }

        private fun clearAllAndResume() {
            val root = rootRef.get()
            if (root != null) wakeRegistry.unregister(root)
            val snapshot = entries.entries.toList()
            entries.clear()
            for (index in 0 until snapshot.size) {
                val (drawable, entry) = snapshot[index]
                if (statesByDrawable[drawable] === this) statesByDrawable.remove(drawable)
                if (entry.pausedByGuard && !entry.multiHost) {
                    val owner = entry.ownerRef.get()
                    if (owner != null && entryStillBound(owner, drawable, entry)) {
                        resumeEntry(drawable, owner, entry, invalidate = false)
                    }
                }
                onStateRemoved?.invoke(drawable)
            }
        }
    }

    companion object {
        internal const val PREDRAW_SYNC_INTERVAL_MS = 80L
        internal const val CALLBACK_SUPPRESS_WINDOW_MS = 300L

        internal fun isOwnerVisible(view: View, rect: Rect): Boolean {
            if (!view.isAttachedToWindow) return false
            if (!HostViewVisibility.visible(view, rect)) return false
            return rect.width() > 0 && rect.height() > 0
        }

        internal fun isInfiniteLoopDrawable(drawable: Drawable): Boolean {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P && drawable is AnimatedImageDrawable) {
                return drawable.repeatCount == AnimatedImageDrawable.REPEAT_INFINITE
            }
            // AnimatedVectorDrawable 未公开 repeatCount，保守豁免防止一次性动效回屏从首帧重播。
            return false
        }

        internal fun defaultOwnerHoldsDrawable(owner: View, drawable: Drawable): Boolean {
            val resolved = HostOffscreenAnimatedDrawableGuard.resolveHostView(drawable)
            if (resolved != null) return resolved === owner
            if (owner is ImageView && owner.drawable === drawable) return true
            if (owner.background === drawable) return true
            return owner.foreground === drawable
        }
    }
}

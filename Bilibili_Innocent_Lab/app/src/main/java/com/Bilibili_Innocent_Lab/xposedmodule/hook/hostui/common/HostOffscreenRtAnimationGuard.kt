// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.Bilibili_Innocent_Lab.xposedmodule.hook.hostui.common

import android.graphics.Rect
import android.graphics.drawable.Animatable
import android.graphics.drawable.Drawable
import android.os.Looper
import android.os.SystemClock
import android.view.View
import android.view.ViewTreeObserver
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.HostThreadGuard
import java.lang.ref.WeakReference
import java.util.WeakHashMap

/**
 * 暂停完全离屏但由 `RenderThread` 自主驱动的原生动画（`AnimatedImageDrawable`、`AnimatedVectorDrawable`），
 * 防止主线程已完全休眠时，`CanvasContext::prepareTree` 仍每帧 `postFrameCallback` 导致 60/90Hz GPU 空转。
 *
 * 机制：
 * - 通过宿主 `View` 或当前绘制中的 `AndroidComposeView` 将动画 Drawable 绑定到所在窗口；
 * - 宿主 View 完成布局且完全离屏时调用 `stop()` 停止 RenderThread 调度，并短暂屏蔽由此产生的合成
 *   `onAnimationEnd` 回调，避免宿主业务监听误判为自然播完；
 * - 宿主 View 回到可见区时立即调用 `start()` 与 `invalidate()` 无缝恢复播放，零视觉损失；
 * - 宿主主动调用 `stop()` 时立刻撤除跟踪，绝不复活宿主已停播的动画。
 */
internal class HostOffscreenRtAnimationGuard(
    private val isRunning: (Drawable) -> Boolean = { (it as? Animatable)?.isRunning == true },
    private val startDrawable: (Drawable) -> Unit = { (it as? Animatable)?.start() },
    private val stopDrawable: (Drawable) -> Unit = { (it as? Animatable)?.stop() },
    private val invalidateOwner: (View) -> Unit = { it.invalidate() },
    private val clock: () -> Long = SystemClock::uptimeMillis,
    private val visibilityChecker: (View, Rect) -> Boolean = ::isOwnerVisible,
    private val laidOutChecker: (View) -> Boolean = { it.width > 0 && it.height > 0 },
    private val mainThreadCheck: () -> Boolean = ::isOnMainThread,
    private val observerFactory: (View) -> HostOffscreenAnimatedDrawableGuard.TreeObserverBinding? =
        ::defaultObserverBinding,
    private val onFirstPaused: ((Drawable, View) -> Unit)? = null
) {
    private class TrackedEntry(owner: View) {
        var ownerRef: WeakReference<View> = WeakReference(owner)
        var pausedByGuard = false
        var suppressEndUntilMs = 0L
        var suppressStartUntilMs = 0L
    }

    private val statesByRoot = WeakHashMap<View, WindowRtAnimState>()
    private val statesByDrawable = WeakHashMap<Drawable, WindowRtAnimState>()
    private val activeDrawOwners = ArrayList<WeakReference<View>>(4)
    private var inGuardCall = false
    private var reportedFirstPause = false

    fun pushDrawingOwner(view: View) {
        if (!mainThreadCheck()) return
        activeDrawOwners.add(WeakReference(view))
    }

    fun popDrawingOwner() {
        if (!mainThreadCheck()) return
        if (activeDrawOwners.isNotEmpty()) {
            activeDrawOwners.removeAt(activeDrawOwners.size - 1)
        }
    }

    fun currentDrawingOwner(): View? {
        if (!mainThreadCheck()) return null
        for (index in activeDrawOwners.size - 1 downTo 0) {
            val view = activeDrawOwners[index].get()
            if (view != null) return view
        }
        return null
    }

    fun onDrawableDrawn(drawable: Drawable, ownerView: View) {
        if (!mainThreadCheck()) return
        if (!ownerView.isAttachedToWindow) return
        val root = ownerView.rootView ?: ownerView
        val previousState = statesByDrawable[drawable]
        if (previousState != null && previousState.rootViewOrNull() !== root) {
            previousState.removeDrawable(drawable)
        }
        val state = statesByRoot.getOrPut(root) { WindowRtAnimState(root) }
        val entry = state.track(drawable, ownerView)
        statesByDrawable[drawable] = state
        state.syncEntry(drawable, entry)
    }

    fun onExternalStart(drawable: Drawable) {
        if (inGuardCall || !mainThreadCheck()) return
        val state = statesByDrawable[drawable] ?: return
        val entry = state.entryFor(drawable) ?: return
        entry.pausedByGuard = false
        entry.suppressEndUntilMs = 0L
        entry.suppressStartUntilMs = 0L
        state.syncEntry(drawable, entry)
    }

    fun onExternalStop(drawable: Drawable) {
        if (inGuardCall || !mainThreadCheck()) return
        val state = statesByDrawable.remove(drawable) ?: return
        state.removeDrawable(drawable)
    }

    fun shouldSuppressEndCallback(drawable: Drawable): Boolean {
        val entry = statesByDrawable[drawable]?.entryFor(drawable) ?: return false
        if (entry.pausedByGuard) return true
        val until = entry.suppressEndUntilMs
        return until > 0L && clock() <= until
    }

    fun shouldSuppressStartCallback(drawable: Drawable): Boolean {
        val entry = statesByDrawable[drawable]?.entryFor(drawable) ?: return false
        val until = entry.suppressStartUntilMs
        return until > 0L && clock() <= until
    }

    internal fun isPausedByGuard(drawable: Drawable): Boolean =
        statesByDrawable[drawable]?.entryFor(drawable)?.pausedByGuard == true

    internal fun trackedCountFor(rootView: View): Int = statesByRoot[rootView]?.trackedCount() ?: 0

    private inner class WindowRtAnimState(rootView: View) :
        ViewTreeObserver.OnScrollChangedListener,
        ViewTreeObserver.OnGlobalLayoutListener,
        ViewTreeObserver.OnPreDrawListener,
        View.OnAttachStateChangeListener {
        private val rootRef = WeakReference(rootView)
        private val entries = WeakHashMap<Drawable, TrackedEntry>()
        private val rect = Rect()
        private var observer: HostOffscreenAnimatedDrawableGuard.TreeObserverBinding? = null
        private var observing = false
        private var rootAttachInstalled = false
        private var lastPreDrawCheckMs = Long.MIN_VALUE

        fun rootViewOrNull(): View? = rootRef.get()

        fun trackedCount(): Int = entries.size

        fun entryFor(drawable: Drawable): TrackedEntry? = entries[drawable]

        fun track(drawable: Drawable, owner: View): TrackedEntry {
            val existing = entries[drawable]
            if (existing != null) {
                if (existing.ownerRef.get() !== owner) {
                    existing.ownerRef = WeakReference(owner)
                }
                ensureObserving()
                return existing
            }
            val created = TrackedEntry(owner)
            entries[drawable] = created
            ensureObserving()
            return created
        }

        fun removeDrawable(drawable: Drawable) {
            entries.remove(drawable)
            if (statesByDrawable[drawable] === this) {
                statesByDrawable.remove(drawable)
            }
            if (entries.isEmpty()) stopObserving()
        }

        fun syncEntry(drawable: Drawable, entry: TrackedEntry) {
            val root = rootRef.get()
            if (root == null || !root.isAttachedToWindow) {
                clearAll()
                return
            }
            val owner = entry.ownerRef.get()
            if (owner == null || !owner.isAttachedToWindow) {
                removeDrawable(drawable)
                return
            }
            val visible = visibilityChecker(owner, rect)
            if (!visible) {
                if (!entry.pausedByGuard && laidOutChecker(owner) && isRunning(drawable)) {
                    pauseEntry(drawable, owner, entry)
                }
            } else if (entry.pausedByGuard) {
                resumeEntry(drawable, owner, entry)
            }
        }

        fun syncAll() {
            val root = rootRef.get()
            if (root == null || !root.isAttachedToWindow) {
                clearAll()
                return
            }
            if (entries.isEmpty()) {
                stopObserving()
                return
            }
            var toRemove: ArrayList<Drawable>? = null
            var toPause: ArrayList<Triple<Drawable, View, TrackedEntry>>? = null
            var toResume: ArrayList<Triple<Drawable, View, TrackedEntry>>? = null

            for ((drawable, entry) in entries) {
                val owner = entry.ownerRef.get()
                if (owner == null || !owner.isAttachedToWindow) {
                    if (toRemove == null) toRemove = ArrayList(2)
                    toRemove.add(drawable)
                    continue
                }
                val visible = visibilityChecker(owner, rect)
                if (!visible) {
                    if (!entry.pausedByGuard && laidOutChecker(owner) && isRunning(drawable)) {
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
            if (entries.isEmpty()) stopObserving()
        }

        private fun pauseEntry(drawable: Drawable, owner: View, entry: TrackedEntry) {
            entry.pausedByGuard = true
            entry.suppressEndUntilMs = clock() + CALLBACK_SUPPRESS_WINDOW_MS
            inGuardCall = true
            try {
                stopDrawable(drawable)
            } finally {
                inGuardCall = false
            }
            if (!reportedFirstPause) {
                reportedFirstPause = true
                onFirstPaused?.invoke(drawable, owner)
            }
        }

        private fun resumeEntry(drawable: Drawable, owner: View, entry: TrackedEntry) {
            entry.pausedByGuard = false
            entry.suppressEndUntilMs = 0L
            entry.suppressStartUntilMs = clock() + CALLBACK_SUPPRESS_WINDOW_MS
            inGuardCall = true
            try {
                startDrawable(drawable)
            } finally {
                inGuardCall = false
            }
            invalidateOwner(owner)
        }

        private fun ensureObserving() {
            val root = rootRef.get() ?: return
            if (!root.isAttachedToWindow) return
            if (!rootAttachInstalled) {
                root.addOnAttachStateChangeListener(this)
                rootAttachInstalled = true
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

        private fun clearAll() {
            stopObserving()
            for (drawable in entries.keys.toList()) {
                if (statesByDrawable[drawable] === this) statesByDrawable.remove(drawable)
            }
            entries.clear()
        }

        override fun onScrollChanged() = HostThreadGuard.run("host.rt_anim.guard.scroll") {
            syncAll()
        }

        override fun onGlobalLayout() = HostThreadGuard.run("host.rt_anim.guard.layout") {
            syncAll()
        }

        override fun onPreDraw(): Boolean = HostThreadGuard.call("host.rt_anim.guard.predraw", true) {
            if (entries.isEmpty()) {
                stopObserving()
                return@call true
            }
            val now = clock()
            if (lastPreDrawCheckMs != Long.MIN_VALUE && now - lastPreDrawCheckMs < PREDRAW_SYNC_INTERVAL_MS) {
                return@call true
            }
            lastPreDrawCheckMs = now
            syncAll()
            true
        }

        override fun onViewAttachedToWindow(v: View) = HostThreadGuard.run("host.rt_anim.guard.root_attach") {
            if (entries.isNotEmpty()) ensureObserving()
        }

        override fun onViewDetachedFromWindow(v: View) = HostThreadGuard.run("host.rt_anim.guard.root_detach") {
            clearAll()
            v.removeOnAttachStateChangeListener(this)
            rootAttachInstalled = false
            if (statesByRoot[v] === this) statesByRoot.remove(v)
        }
    }

    companion object {
        private const val PREDRAW_SYNC_INTERVAL_MS = 80L
        private const val CALLBACK_SUPPRESS_WINDOW_MS = 300L

        private fun isOnMainThread(): Boolean {
            val main = Looper.getMainLooper() ?: return true
            return Looper.myLooper() === main
        }

        internal fun isOwnerVisible(view: View, rect: Rect): Boolean {
            if (!view.isAttachedToWindow) return false
            if (!HostViewVisibility.visible(view, rect)) return false
            return rect.width() > 0 && rect.height() > 0
        }

        private fun defaultObserverBinding(root: View): HostOffscreenAnimatedDrawableGuard.TreeObserverBinding? =
            HostOffscreenAnimatedDrawableGuard.defaultTreeObserverBinding(root)
    }
}

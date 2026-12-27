// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.Bilibili_Innocent_Lab.xposedmodule.hook.hostui.common

import android.graphics.Rect
import android.graphics.drawable.Drawable
import android.os.Looper
import android.os.SystemClock
import android.view.View
import android.view.ViewTreeObserver
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.HostThreadGuard
import java.lang.ref.WeakReference
import java.util.WeakHashMap

/**
 * 抑制完全离屏的 Fresco `AnimatedDrawable2` 帧定时失效，避免离屏分页、滑出列表项或
 * 折叠在状态栏之后的 `AppBarLayout` 持续每帧触发 `ViewRootImpl.scheduleTraversals()`。
 *
 * 挂起时不调用 `stop()`，保留宿主动画运行态与监听语义；仅跳过离屏期间的 `invalidateSelf()`，
 * 并在根视图挂轻量唤醒监听（仅在存在已挂起动图时存活）。一旦宿主 View 回到可见区，
 * 立即执行一次 `invalidateSelf()`，由 `AnimatedDrawable2.draw()` 按墙钟时间无缝续播。
 */
internal class HostOffscreenAnimatedDrawableGuard(
    private val clock: () -> Long = SystemClock::uptimeMillis,
    private val visibilityChecker: (View, Rect) -> Boolean = ::isDrawableHostVisible,
    private val mainThreadCheck: () -> Boolean = ::isOnMainThread,
    private val observerFactory: (View) -> TreeObserverBinding? = ::defaultTreeObserverBinding
) {
    internal interface TreeObserverBinding {
        val isAlive: Boolean
        fun addOnScrollChangedListener(listener: ViewTreeObserver.OnScrollChangedListener)
        fun removeOnScrollChangedListener(listener: ViewTreeObserver.OnScrollChangedListener)
        fun addOnGlobalLayoutListener(listener: ViewTreeObserver.OnGlobalLayoutListener)
        fun removeOnGlobalLayoutListener(listener: ViewTreeObserver.OnGlobalLayoutListener)
        fun addOnPreDrawListener(listener: ViewTreeObserver.OnPreDrawListener)
        fun removeOnPreDrawListener(listener: ViewTreeObserver.OnPreDrawListener)
        fun matches(other: TreeObserverBinding?): Boolean
    }
    private val watchers = WeakHashMap<View, WindowWakeWatcher>()
    private val checkRect = Rect()

    /**
     * 在 `AnimatedDrawable2$1.run()` 执行前调用。
     * 返回 true 表示宿主 View 当前完全离屏，调用方应跳过原 `invalidateSelf()`。
     */
    fun shouldSuppressTick(drawable: Drawable, invalidateRunnable: Runnable): Boolean {
        if (!mainThreadCheck()) return false
        val host = resolveHostView(drawable) ?: return false
        if (visibilityChecker(host, checkRect)) return false
        drawable.unscheduleSelf(invalidateRunnable)
        val root = host.rootView ?: return true
        if (!host.isAttachedToWindow) return true
        val watcher = watchers.getOrPut(root) { WindowWakeWatcher(root) }
        watcher.pause(drawable, host)
        return true
    }

    internal fun pausedCountFor(rootView: View): Int = watchers[rootView]?.pausedCount() ?: 0

    internal fun watcherCount(): Int = watchers.size

    private inner class WindowWakeWatcher(rootView: View) :
        ViewTreeObserver.OnScrollChangedListener,
        ViewTreeObserver.OnGlobalLayoutListener,
        ViewTreeObserver.OnPreDrawListener,
        View.OnAttachStateChangeListener {
        private val rootRef = WeakReference(rootView)
        private val paused = WeakHashMap<Drawable, WeakReference<View>>()
        private val wakeRect = Rect()
        private var observer: TreeObserverBinding? = null
        private var observing = false
        private var attachListenerInstalled = false
        private var lastPreDrawCheckMs = Long.MIN_VALUE

        fun pause(drawable: Drawable, host: View) {
            paused[drawable] = WeakReference(host)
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

        override fun onScrollChanged() = HostThreadGuard.run("host.anim.guard.scroll") {
            wakeVisibleDrawables()
        }

        override fun onGlobalLayout() = HostThreadGuard.run("host.anim.guard.layout") {
            wakeVisibleDrawables()
        }

        override fun onPreDraw(): Boolean = HostThreadGuard.call("host.anim.guard.predraw", true) {
            if (paused.isEmpty()) {
                stopObserving()
                return@call true
            }
            val now = clock()
            if (lastPreDrawCheckMs != Long.MIN_VALUE && now - lastPreDrawCheckMs < PREDRAW_WAKE_INTERVAL_MS) {
                return@call true
            }
            lastPreDrawCheckMs = now
            wakeVisibleDrawables()
            true
        }

        override fun onViewAttachedToWindow(v: View) = HostThreadGuard.run("host.anim.guard.attach") {
            if (paused.isNotEmpty()) ensureObserving()
        }

        override fun onViewDetachedFromWindow(v: View) = HostThreadGuard.run("host.anim.guard.detach") {
            stopObserving()
            paused.clear()
            v.removeOnAttachStateChangeListener(this)
            attachListenerInstalled = false
            if (watchers[v] === this) watchers.remove(v)
        }

        private fun wakeVisibleDrawables() {
            if (paused.isEmpty()) {
                stopObserving()
                return
            }
            var toWake: ArrayList<Drawable>? = null
            val iterator = paused.entries.iterator()
            while (iterator.hasNext()) {
                val entry = iterator.next()
                val drawable = entry.key
                val host = entry.value.get()
                if (host == null || !host.isAttachedToWindow) {
                    iterator.remove()
                    continue
                }
                if (visibilityChecker(host, wakeRect)) {
                    iterator.remove()
                    if (toWake == null) toWake = ArrayList(4)
                    toWake.add(drawable)
                }
            }
            if (paused.isEmpty()) stopObserving()
            if (toWake != null) {
                for (index in 0 until toWake.size) {
                    toWake[index].invalidateSelf()
                }
            }
        }
    }

    companion object {
        private const val MAX_CALLBACK_DEPTH = 12
        private const val MAX_APPBAR_DEPTH = 10
        private const val PREDRAW_WAKE_INTERVAL_MS = 50L

        private class RealTreeObserverBinding(observer: ViewTreeObserver) : TreeObserverBinding {
            private val ref = WeakReference(observer)
            override val isAlive: Boolean get() = ref.get()?.isAlive == true
            override fun addOnScrollChangedListener(listener: ViewTreeObserver.OnScrollChangedListener) {
                ref.get()?.addOnScrollChangedListener(listener)
            }

            override fun removeOnScrollChangedListener(listener: ViewTreeObserver.OnScrollChangedListener) {
                ref.get()?.removeOnScrollChangedListener(listener)
            }

            override fun addOnGlobalLayoutListener(listener: ViewTreeObserver.OnGlobalLayoutListener) {
                ref.get()?.addOnGlobalLayoutListener(listener)
            }

            override fun removeOnGlobalLayoutListener(listener: ViewTreeObserver.OnGlobalLayoutListener) {
                ref.get()?.removeOnGlobalLayoutListener(listener)
            }

            override fun addOnPreDrawListener(listener: ViewTreeObserver.OnPreDrawListener) {
                ref.get()?.addOnPreDrawListener(listener)
            }

            override fun removeOnPreDrawListener(listener: ViewTreeObserver.OnPreDrawListener) {
                ref.get()?.removeOnPreDrawListener(listener)
            }

            override fun matches(other: TreeObserverBinding?): Boolean {
                val otherRef = (other as? RealTreeObserverBinding)?.ref?.get() ?: return false
                return ref.get() === otherRef
            }
        }

        internal fun defaultTreeObserverBinding(root: View): TreeObserverBinding? =
            root.viewTreeObserver?.let(::RealTreeObserverBinding)

        private fun isOnMainThread(): Boolean {
            val main = Looper.getMainLooper() ?: return true
            return Looper.myLooper() === main
        }

        internal fun resolveHostView(drawable: Drawable): View? {
            var current: Any? = drawable.callback
            var depth = 0
            while (current != null && depth++ < MAX_CALLBACK_DEPTH) {
                if (current is View) return current
                current = (current as? Drawable)?.callback
            }
            return null
        }

        internal fun isDrawableHostVisible(view: View, rect: Rect): Boolean {
            if (!view.isAttachedToWindow) return false
            if (!HostViewVisibility.visible(view, rect)) return false
            if (rect.width() <= 0 || rect.height() <= 0) return false
            if (isInsideCollapsedAppBar(view, rect)) return false
            return true
        }

        private fun isInsideCollapsedAppBar(view: View, visibleRect: Rect): Boolean {
            var node: View? = view.parent as? View
            var depth = 0
            while (node != null && depth++ < MAX_APPBAR_DEPTH) {
                if (isAppBarContainer(node)) {
                    if (node.top >= 0) return false
                    val statusBarBottom = resolveStatusBarBottom(view)
                    return statusBarBottom > 0 && visibleRect.bottom <= statusBarBottom
                }
                node = node.parent as? View
            }
            return false
        }

        private fun isAppBarContainer(view: View): Boolean {
            if (HostRecyclerAccess.isAppBarLayout(view)) return true
            val simple = view.javaClass.simpleName
            return simple.contains("AppBarLayout")
        }

        private fun resolveStatusBarBottom(view: View): Int {
            val insets = ViewCompat.getRootWindowInsets(view) ?: return 0
            val statusTop = insets.getInsets(WindowInsetsCompat.Type.statusBars()).top
            val ignoringTop = insets.getInsetsIgnoringVisibility(WindowInsetsCompat.Type.statusBars()).top
            val cutoutTop = insets.displayCutout?.safeInsetTop ?: 0
            return maxOf(statusTop, ignoringTop, cutoutTop).coerceAtLeast(0)
        }
    }
}

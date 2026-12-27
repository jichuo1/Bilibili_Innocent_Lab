// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.hostperf

import android.graphics.Rect
import android.graphics.drawable.Drawable
import android.view.View
import com.Bilibili_Innocent_Lab.xposedmodule.hook.hostui.common.HostRecyclerAccess
import com.Bilibili_Innocent_Lab.xposedmodule.hook.hostui.common.HostViewVisibility
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.HostThreadGuard
import java.lang.ref.WeakReference
import java.util.WeakHashMap

/**
 * 抑制完全离屏的 Fresco `AnimatedDrawable2` 帧定时失效，避免离屏分页、滑出列表项或
 * 完整折叠移出屏幕的 `AppBarLayout` 持续每帧触发 `ViewRootImpl.scheduleTraversals()`。
 *
 * 与旧版相比修复：
 * 1. 复用 [HostPerfWindowWakeRegistry]，`onPreDraw` 节流不再吞掉唤醒，按剩余窗口补排尾随检查；
 * 2. 宿主 View 尚未 attach 时（如 RecyclerView 预绑定）登记一次性 attach 监听而非丢弃 tick；
 * 3. `rootView` detach 清理前先对仍归属原 host 的已挂起动图触发一次 `invalidateSelf()` 恢复调度；
 * 4. 仅在 `AppBarLayout` 整体移出屏幕上边界（`bottom <= 0`）时判定折叠不可见，
 *    避免透明状态栏下仍在状态栏背后可见的头像/横幅被误冻；去除宽泛 `simpleName` 匹配；
 * 5. 唤醒前校验 `resolveHostView(drawable) === host`，防止 RecyclerView 复用误唤醒旧动图。
 */
internal class HostOffscreenAnimatedDrawableGuard(
    private val clock: () -> Long = HostPerfWindowWakeRegistry::safeUptimeMs,
    private val visibilityChecker: (View, Rect) -> Boolean = ::isDrawableHostVisible,
    private val mainThreadCheck: () -> Boolean = HostPerfWindowWakeRegistry::isOnMainThread,
    observerFactory: (View) -> HostPerfWindowWakeRegistry.TreeObserverBinding? =
        HostPerfWindowWakeRegistry::defaultTreeObserverBinding,
    trailingScheduler: HostPerfWindowWakeRegistry.TrailingScheduler? = null
) {
    private val wakeRegistry = if (trailingScheduler != null) {
        HostPerfWindowWakeRegistry(
            tagPrefix = "host.anim.guard",
            preDrawIntervalMs = PREDRAW_WAKE_INTERVAL_MS,
            clock = clock,
            mainThreadCheck = mainThreadCheck,
            observerFactory = observerFactory,
            trailingScheduler = trailingScheduler
        )
    } else {
        HostPerfWindowWakeRegistry(
            tagPrefix = "host.anim.guard",
            preDrawIntervalMs = PREDRAW_WAKE_INTERVAL_MS,
            clock = clock,
            mainThreadCheck = mainThreadCheck,
            observerFactory = observerFactory
        )
    }

    private val rootStates = WeakHashMap<View, RootState>()
    private val pendingAttach = WeakHashMap<View, PendingAttachState>()
    private val checkRect = Rect()

    /**
     * 在 `AnimatedDrawable2` 帧失效 `Runnable.run()` 执行前调用。
     * 返回 true 表示宿主 View 当前完全离屏，调用方应跳过原 `invalidateSelf()`。
     */
    fun shouldSuppressTick(drawable: Drawable, invalidateRunnable: Runnable): Boolean {
        if (!mainThreadCheck()) return false
        val host = resolveHostView(drawable) ?: return false
        if (visibilityChecker(host, checkRect)) return false
        drawable.unscheduleSelf(invalidateRunnable)
        if (!host.isAttachedToWindow) {
            trackPendingAttach(host, drawable)
            return true
        }
        val root = host.rootView ?: return true
        val state = rootStates.getOrPut(root) { RootState() }
        state.paused[drawable] = WeakReference(host)
        wakeRegistry.ensureRegistered(root, state)
        return true
    }

    internal fun pausedCountFor(rootView: View): Int =
        if (mainThreadCheck()) rootStates[rootView]?.paused?.size ?: 0 else 0

    internal fun watcherCount(): Int =
        if (mainThreadCheck()) rootStates.size else 0

    internal fun pendingAttachCount(): Int =
        if (mainThreadCheck()) pendingAttach.size else 0

    private fun trackPendingAttach(host: View, drawable: Drawable) {
        val state = pendingAttach[host]
        if (state != null) {
            state.drawables[drawable] = Unit
            return
        }
        val created = PendingAttachState()
        created.drawables[drawable] = Unit
        pendingAttach[host] = created
        host.addOnAttachStateChangeListener(created)
    }

    private inner class PendingAttachState : View.OnAttachStateChangeListener {
        val drawables = WeakHashMap<Drawable, Unit>()

        override fun onViewAttachedToWindow(v: View) = HostThreadGuard.run("host.anim.guard.pending_attach") {
            v.removeOnAttachStateChangeListener(this)
            if (pendingAttach[v] === this) pendingAttach.remove(v)
            val snapshot = drawables.keys.toList()
            drawables.clear()
            for (index in 0 until snapshot.size) {
                val drawable = snapshot[index]
                if (resolveHostView(drawable) === v) {
                    drawable.invalidateSelf()
                }
            }
        }

        override fun onViewDetachedFromWindow(v: View) = Unit
    }

    private inner class RootState : HostPerfWindowWakeRegistry.WindowWakeClient {
        val paused = WeakHashMap<Drawable, WeakReference<View>>()
        private val wakeRect = Rect()

        override fun hasPendingTargets(): Boolean = paused.isNotEmpty()

        override fun onWakeEvent() {
            wakeVisibleDrawables()
        }

        override fun onRootDetached(rootView: View) {
            if (rootStates[rootView] === this) rootStates.remove(rootView)
            val toRestore = ArrayList<Drawable>(paused.size)
            val iterator = paused.entries.iterator()
            while (iterator.hasNext()) {
                val entry = iterator.next()
                val drawable = entry.key
                val host = entry.value.get()
                iterator.remove()
                if (host != null && resolveHostView(drawable) === host) {
                    toRestore.add(drawable)
                }
            }
            // detach 时恢复一次失效调度，避免缓存页/Fragment 重 attach 后永久停在首帧。
            for (index in 0 until toRestore.size) {
                toRestore[index].invalidateSelf()
            }
        }

        private fun wakeVisibleDrawables() {
            if (paused.isEmpty()) return
            var toWake: ArrayList<Drawable>? = null
            val iterator = paused.entries.iterator()
            while (iterator.hasNext()) {
                val entry = iterator.next()
                val drawable = entry.key
                val host = entry.value.get()
                if (host == null || resolveHostView(drawable) !== host) {
                    iterator.remove()
                    continue
                }
                if (!host.isAttachedToWindow) {
                    iterator.remove()
                    trackPendingAttach(host, drawable)
                    continue
                }
                if (visibilityChecker(host, wakeRect)) {
                    iterator.remove()
                    if (toWake == null) toWake = ArrayList(4)
                    toWake.add(drawable)
                }
            }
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
        internal const val PREDRAW_WAKE_INTERVAL_MS = 50L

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
            if (isInsideCollapsedAppBar(view)) return false
            return true
        }

        private fun isInsideCollapsedAppBar(view: View): Boolean {
            var node: View? = view.parent as? View
            var depth = 0
            while (node != null && depth++ < MAX_APPBAR_DEPTH) {
                if (HostRecyclerAccess.isAppBarLayout(node)) {
                    // 透明状态栏下顶部区域仍可能透出可见；仅当整个 AppBarLayout 完全移出屏幕上界才判定离屏。
                    return node.height > 0 && node.bottom <= 0
                }
                node = node.parent as? View
            }
            return false
        }
    }
}

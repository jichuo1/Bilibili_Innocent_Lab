// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.hostperf

import android.os.Looper
import android.os.SystemClock
import android.view.View
import android.view.ViewTreeObserver
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.HostThreadGuard
import java.lang.ref.WeakReference
import java.util.WeakHashMap

/**
 * 宿主性能优化离屏护卫共享的窗口唤醒注册表（仅主线程使用）。
 *
 * 设计要点：
 * 1. 按 `rootView` 弱键登记轻量 `ViewTreeObserver` 监听，仅在存在待唤醒目标时保持观察；
 * 2. `onPreDraw` 命中节流窗口时不再丢弃唤醒——按剩余窗口补排唯一一次 `postOnAnimationDelayed`
 *    尾随唤醒检查，根治由 `setVisibility`/`translation`/`alpha` 触发后界面即刻静止导致的永久卡帧；
 * 3. `rootView` detach 时先取消尾随任务与观察者，再回调 [WindowWakeClient.onRootDetached] 以便
 *    护卫在清表前恢复已暂停目标，杜绝缓存页/Fragment 重 attach 后永久静止；
 * 4. 所有宿主对象均以弱引用持有，`WeakHashMap` value 不反向强引 key。
 */
internal class HostPerfWindowWakeRegistry(
    private val tagPrefix: String,
    private val preDrawIntervalMs: Long,
    private val clock: () -> Long = ::safeUptimeMs,
    private val mainThreadCheck: () -> Boolean = ::isOnMainThread,
    private val observerFactory: (View) -> TreeObserverBinding? = ::defaultTreeObserverBinding,
    private val trailingScheduler: TrailingScheduler = DEFAULT_TRAILING_SCHEDULER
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

    internal interface TrailingScheduler {
        fun postDelayed(anchor: View, task: Runnable, delayMs: Long)
        fun cancel(anchor: View, task: Runnable)
    }

    internal interface WindowWakeClient {
        /** 仍有需要监听恢复或状态同步的目标时返回 true；返回 false 时自动退订监听。 */
        fun hasPendingTargets(): Boolean

        /** 在滚动、布局、未节流 PreDraw 或尾随延迟唤醒时回调（主线程）。 */
        fun onWakeEvent()

        /** 在 rootView 即将完成 detach 清理时回调，护卫应先恢复仍处于暂停态且引用存活的目标。 */
        fun onRootDetached(rootView: View)

        /** 在已登记的 rootView 重新 attach 且仍有目标时回调。 */
        fun onRootAttached(rootView: View) = Unit
    }

    private val registrations = WeakHashMap<View, Registration>()

    fun ensureRegistered(rootView: View, client: WindowWakeClient) {
        if (!mainThreadCheck()) return
        if (!rootView.isAttachedToWindow) return
        val existing = registrations[rootView]
        if (existing != null && existing.client === client) {
            existing.ensureObserving()
            return
        }
        existing?.detachWithoutClientCallback()
        val created = Registration(rootView, client)
        registrations[rootView] = created
        created.ensureObserving()
    }

    fun stopIfIdle(rootView: View) {
        if (!mainThreadCheck()) return
        val registration = registrations[rootView] ?: return
        if (!registration.client.hasPendingTargets()) {
            registration.stopObserving()
        }
    }

    fun unregister(rootView: View) {
        if (!mainThreadCheck()) return
        val registration = registrations.remove(rootView) ?: return
        registration.detachWithoutClientCallback()
    }

    internal fun activeRootCount(): Int = registrations.size

    internal fun isObserving(rootView: View): Boolean = registrations[rootView]?.isObserving() == true

    private inner class Registration(
        rootView: View,
        val client: WindowWakeClient
    ) : ViewTreeObserver.OnScrollChangedListener,
        ViewTreeObserver.OnGlobalLayoutListener,
        ViewTreeObserver.OnPreDrawListener,
        View.OnAttachStateChangeListener {
        private val rootRef = WeakReference(rootView)
        private var observer: TreeObserverBinding? = null
        private var observing = false
        private var attachListenerInstalled = false
        private var lastCheckMs = Long.MIN_VALUE
        private var trailingPosted = false

        private val trailingTask = HostThreadGuard.runnable("$tagPrefix.trailing") {
            trailingPosted = false
            val root = rootRef.get()
            if (root == null || !root.isAttachedToWindow) {
                stopObserving()
                return@runnable
            }
            if (!client.hasPendingTargets()) {
                stopObserving()
                return@runnable
            }
            lastCheckMs = clock()
            client.onWakeEvent()
            if (!client.hasPendingTargets()) {
                stopObserving()
            }
        }

        fun isObserving(): Boolean = observing

        fun ensureObserving() {
            val root = rootRef.get() ?: return
            if (!root.isAttachedToWindow) return
            if (!attachListenerInstalled) {
                root.addOnAttachStateChangeListener(this)
                attachListenerInstalled = true
            }
            val current = observerFactory(root) ?: return
            if (!current.isAlive) return
            if (observing && current.matches(observer)) return
            removeObserverOnly()
            current.addOnScrollChangedListener(this)
            current.addOnGlobalLayoutListener(this)
            current.addOnPreDrawListener(this)
            observer = current
            observing = true
            lastCheckMs = clock()
        }

        fun stopObserving() {
            cancelTrailing()
            removeObserverOnly()
        }

        fun detachWithoutClientCallback() {
            stopObserving()
            val root = rootRef.get()
            if (attachListenerInstalled && root != null) {
                root.removeOnAttachStateChangeListener(this)
            }
            attachListenerInstalled = false
            if (root != null && registrations[root] === this) {
                registrations.remove(root)
            }
        }

        private fun removeObserverOnly() {
            val current = observer
            if (current != null && current.isAlive) {
                current.removeOnScrollChangedListener(this)
                current.removeOnGlobalLayoutListener(this)
                current.removeOnPreDrawListener(this)
            }
            observer = null
            observing = false
        }

        private fun scheduleTrailing(root: View, delayMs: Long) {
            if (trailingPosted) return
            trailingPosted = true
            trailingScheduler.postDelayed(root, trailingTask, delayMs.coerceAtLeast(1L))
        }

        private fun cancelTrailing() {
            if (!trailingPosted) return
            trailingPosted = false
            rootRef.get()?.let { trailingScheduler.cancel(it, trailingTask) }
        }

        private fun runImmediateWake() {
            cancelTrailing()
            if (!client.hasPendingTargets()) {
                stopObserving()
                return
            }
            lastCheckMs = clock()
            client.onWakeEvent()
            if (!client.hasPendingTargets()) {
                stopObserving()
            }
        }

        override fun onScrollChanged() = HostThreadGuard.run("$tagPrefix.scroll") {
            runImmediateWake()
        }

        override fun onGlobalLayout() = HostThreadGuard.run("$tagPrefix.layout") {
            runImmediateWake()
        }

        override fun onPreDraw(): Boolean = HostThreadGuard.call("$tagPrefix.predraw", true) {
            if (!client.hasPendingTargets()) {
                stopObserving()
                return@call true
            }
            val now = clock()
            val elapsed = if (lastCheckMs == Long.MIN_VALUE) Long.MAX_VALUE else now - lastCheckMs
            if (preDrawIntervalMs > 0L && elapsed in 0L until preDrawIntervalMs) {
                // 节流窗口内不丢弃唤醒：按剩余窗口补排唯一尾随检查，避免界面随后静止导致永久卡帧。
                val root = rootRef.get()
                if (root != null && root.isAttachedToWindow) {
                    scheduleTrailing(root, preDrawIntervalMs - elapsed)
                }
                return@call true
            }
            runImmediateWake()
            true
        }

        override fun onViewAttachedToWindow(v: View) = HostThreadGuard.run("$tagPrefix.root_attach") {
            if (client.hasPendingTargets()) {
                ensureObserving()
                client.onRootAttached(v)
            }
        }

        override fun onViewDetachedFromWindow(v: View) = HostThreadGuard.run("$tagPrefix.root_detach") {
            stopObserving()
            v.removeOnAttachStateChangeListener(this)
            attachListenerInstalled = false
            if (registrations[v] === this) {
                registrations.remove(v)
            }
            client.onRootDetached(v)
        }
    }

    companion object {
        @Volatile
        private var systemClockAvailable = true

        private val DEFAULT_TRAILING_SCHEDULER = object : TrailingScheduler {
            override fun postDelayed(anchor: View, task: Runnable, delayMs: Long) {
                anchor.postOnAnimationDelayed(task, delayMs)
            }

            override fun cancel(anchor: View, task: Runnable) {
                anchor.removeCallbacks(task)
            }
        }

        internal fun safeUptimeMs(): Long {
            if (!systemClockAvailable) return 0L
            return try {
                SystemClock.uptimeMillis()
            } catch (_: Throwable) {
                systemClockAvailable = false
                0L
            }
        }

        internal fun isOnMainThread(): Boolean {
            val main = try {
                Looper.getMainLooper()
            } catch (_: Throwable) {
                return true
            } ?: return true
            return Looper.myLooper() === main
        }

        internal fun defaultTreeObserverBinding(root: View): TreeObserverBinding? =
            root.viewTreeObserver?.let(::RealTreeObserverBinding)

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
    }
}

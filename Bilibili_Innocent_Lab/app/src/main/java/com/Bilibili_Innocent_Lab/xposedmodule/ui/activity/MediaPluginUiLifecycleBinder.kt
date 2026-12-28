// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.Bilibili_Innocent_Lab.xposedmodule.ui.activity

import android.view.View
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.state.MediaPluginStatusSnapshot
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.state.MediaPluginUiChangeBus
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.state.MediaPluginUiStatus
import java.io.Closeable
import java.lang.ref.WeakReference
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

/**
 * 绑定到具体视图与生命周期的媒体插件 UI 刷新句柄；调用 [refresh] 可在弹窗关闭或重试时触发最新一次检查。
 */
internal interface MediaPluginUiLifecycleHandle {
    fun refresh()
    fun dispose()
}

/**
 * 统一管理插件状态 UI 锚点的附着监听、生命周期观察、[MediaPluginUiChangeBus] 订阅与乱序防抖：
 * - 首次附着（含初始已附着）绑定 `LifecycleEventObserver`（`AtomicBoolean` 防重入）；
 * - `ON_START` 立即首查并订阅变更总线；
 * - `ON_RESUME` 仅在 [MediaPluginUiChangeBus.currentRevision] 变化时脏版本门控补查，避免正常启动双查；
 * - `observing == true` 收到总线通知立即合并重查；
 * - `ON_STOP` / `ON_DESTROY` / `onViewDetachedFromWindow` 成对清理监听、订阅并递增代次丢弃过期回调；
 * - 异步回调路径仅持 `WeakReference` 与 `applicationContext`，严防 `Activity` / `View` 强引用泄漏。
 */
internal object MediaPluginUiLifecycleBinder {

    fun bind(
        activity: MainActivity,
        anchor: View,
        pluginId: String,
        requireNativeAbi: Boolean = true,
        onSnapshot: (MediaPluginStatusSnapshot) -> Unit
    ): MediaPluginUiLifecycleHandle {
        val appContext = activity.applicationContext
        val activityRef = WeakReference(activity)
        val onSnapshotRef = AtomicReference<((MediaPluginStatusSnapshot) -> Unit)?>(onSnapshot)
        return bindAction(
            lifecycleOwner = activity,
            anchor = anchor,
            pluginId = pluginId,
            isAlive = {
                val act = activityRef.get()
                act != null && !act.isDestroyed && !act.isFinishing
            },
            onDisposed = { onSnapshotRef.set(null) },
            onRefresh = { _, isStillCurrent ->
                MediaPluginUiStatus.inspectAsync(
                    context = appContext,
                    pluginId = pluginId,
                    requireNativeAbi = requireNativeAbi
                ) { snapshot ->
                    val act = activityRef.get() ?: return@inspectAsync
                    if (act.isDestroyed || act.isFinishing) return@inspectAsync
                    act.runOnUiThread {
                        if (isStillCurrent()) {
                            onSnapshotRef.get()?.invoke(snapshot)
                        }
                    }
                }
            }
        )
    }

    fun bindAction(
        lifecycleOwner: LifecycleOwner,
        anchor: View,
        pluginId: String,
        isAlive: () -> Boolean,
        onDisposed: (() -> Unit)? = null,
        onRefresh: (token: Long, isStillCurrent: () -> Boolean) -> Unit
    ): MediaPluginUiLifecycleHandle {
        val lifecycleRef = WeakReference(lifecycleOwner.lifecycle)
        val anchorRef = WeakReference(anchor)
        val observerAdded = AtomicBoolean(false)
        val observing = AtomicBoolean(false)
        val destroyed = AtomicBoolean(false)
        val generation = AtomicLong(0L)
        val lastSeenRevision = AtomicLong(-1L)
        val busSubscription = AtomicReference<Closeable?>(null)
        val onRefreshRef = AtomicReference<((Long, () -> Boolean) -> Unit)?>(onRefresh)
        val isAliveRef = AtomicReference<(() -> Boolean)?>(isAlive)

        fun isAnchorReady(): Boolean {
            val view = anchorRef.get() ?: return false
            val alive = isAliveRef.get()?.invoke() == true
            return !destroyed.get() && alive && view.isAttachedToWindow
        }

        fun dispatchRefresh() {
            if (!observing.get() || !isAnchorReady()) return
            val token = generation.incrementAndGet()
            val action = onRefreshRef.get() ?: return
            action(token) {
                observing.get() && token == generation.get() && isAnchorReady()
            }
        }

        fun stopObserving() {
            observing.set(false)
            generation.incrementAndGet()
            busSubscription.getAndSet(null)?.let { runCatching { it.close() } }
        }

        fun startObserving() {
            if (!isAnchorReady()) return
            val lifecycle = lifecycleRef.get() ?: return
            if (!lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) return
            if (!observing.compareAndSet(false, true)) return

            val subscription = MediaPluginUiChangeBus.subscribe(pluginId) {
                if (!observing.get() || !isAnchorReady()) return@subscribe
                val latestRevision = MediaPluginUiChangeBus.currentRevision(pluginId)
                if (lastSeenRevision.getAndSet(latestRevision) != latestRevision) {
                    dispatchRefresh()
                }
            }
            val previous = busSubscription.getAndSet(subscription)
            previous?.let { runCatching { it.close() } }
            if (!observing.get()) {
                busSubscription.getAndSet(null)?.let { runCatching { it.close() } }
                return
            }

            lastSeenRevision.set(MediaPluginUiChangeBus.currentRevision(pluginId))
            dispatchRefresh()
        }

        lateinit var lifecycleObserver: LifecycleEventObserver
        lateinit var attachListener: View.OnAttachStateChangeListener

        fun detachLifecycle() {
            if (observerAdded.compareAndSet(true, false)) {
                lifecycleRef.get()?.removeObserver(lifecycleObserver)
            }
        }

        fun disposeInternal() {
            if (!destroyed.compareAndSet(false, true)) return
            stopObserving()
            detachLifecycle()
            anchorRef.get()?.removeOnAttachStateChangeListener(attachListener)
            onRefreshRef.set(null)
            isAliveRef.set(null)
            onDisposed?.invoke()
        }

        fun attachLifecycle() {
            if (destroyed.get()) return
            val lifecycle = lifecycleRef.get() ?: return
            if (lifecycle.currentState == Lifecycle.State.DESTROYED) {
                disposeInternal()
                return
            }
            if (observerAdded.compareAndSet(false, true)) {
                lifecycle.addObserver(lifecycleObserver)
            }
            if (lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
                startObserving()
            }
        }

        lifecycleObserver = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> startObserving()
                Lifecycle.Event.ON_RESUME -> {
                    if (!observing.get()) {
                        startObserving()
                    } else if (isAnchorReady()) {
                        val currentRevision = MediaPluginUiChangeBus.currentRevision(pluginId)
                        if (lastSeenRevision.getAndSet(currentRevision) != currentRevision) {
                            dispatchRefresh()
                        }
                    }
                }
                Lifecycle.Event.ON_STOP -> stopObserving()
                Lifecycle.Event.ON_DESTROY -> disposeInternal()
                else -> Unit
            }
        }

        attachListener = object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(view: View) {
                attachLifecycle()
            }

            override fun onViewDetachedFromWindow(view: View) {
                stopObserving()
                detachLifecycle()
            }
        }

        anchor.addOnAttachStateChangeListener(attachListener)
        if (anchor.isAttachedToWindow) {
            attachLifecycle()
        }

        return object : MediaPluginUiLifecycleHandle {
            override fun refresh() {
                if (destroyed.get()) return
                if (observing.get() && isAnchorReady()) {
                    lastSeenRevision.set(MediaPluginUiChangeBus.currentRevision(pluginId))
                    dispatchRefresh()
                } else {
                    lastSeenRevision.set(-1L)
                }
            }

            override fun dispose() {
                disposeInternal()
            }
        }
    }
}

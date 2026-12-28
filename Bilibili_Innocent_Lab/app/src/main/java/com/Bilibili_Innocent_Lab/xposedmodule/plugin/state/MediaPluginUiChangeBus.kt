// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.Bilibili_Innocent_Lab.xposedmodule.plugin.state

import android.os.Handler
import android.os.Looper
import java.io.Closeable
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 轻量模块进程内插件变更事件总线（供设置页与插件管理面板即时联动刷新）。
 *
 * 设计约束：
 * - 零锁内回调，主线程派发时实时读取未关闭的监听集合并逐个 `try/catch` 隔离；
 * - 订阅句柄 `Closeable.close()` 幂等，离开生命周期立即退订，零 `Activity`/`View` 强引用滞留；
 * - 仅依赖基础 Looper/Handler 与 JDK 并发原语，不反向依赖上层页面控制器或关闭调度器；
 * - 纯 JVM 单测环境（`Looper.getMainLooper() == null` 或未 mock）安全降级为同步派发。
 */
internal object MediaPluginUiChangeBus {

    private class Subscription(
        val pluginId: String?,
        val listener: () -> Unit
    ) {
        val closed = AtomicBoolean(false)
    }

    private const val MAX_TRACKED_PLUGIN_REVISIONS = 64

    private val lock = Any()
    private var nextRevision: Long = 0L
    private var globalChangeRevision: Long = 0L
    private val pluginChangeRevisions = LinkedHashMap<String, Long>(16, 0.75f, true)
    private val subscriptions = LinkedHashSet<Subscription>()

    private val pendingGlobalNotify = AtomicBoolean(false)
    private val pendingPluginNotifies: MutableSet<String> = ConcurrentHashMap.newKeySet()
    private val mainDispatchScheduled = AtomicBoolean(false)
    @Volatile
    private var cachedMainHandler: Pair<Looper, Handler>? = null

    /**
     * 读取当前变更版本号：
     * - `pluginId == null` 返回全量最新版本号；
     * - `pluginId != null` 返回 `max(globalChangeRevision, pluginChangeRevisions[pluginId])`，
     *   确保备份恢复等全量事件能被任意插件订阅者感知，而无关插件的单点变更不会触发冗余刷新。
     */
    fun currentRevision(pluginId: String? = null): Long {
        val normalizedId = pluginId?.trim()?.takeIf { it.isNotEmpty() }
        return synchronized(lock) {
            if (normalizedId == null) {
                nextRevision
            } else {
                maxOf(globalChangeRevision, pluginChangeRevisions[normalizedId] ?: 0L)
            }
        }
    }

    /** 递增变更版本并向匹配监听者合并派发刷新信号（`pluginId == null` 表示全量变更）。 */
    fun notifyChanged(pluginId: String? = null) {
        val normalizedId = pluginId?.trim()?.takeIf { it.isNotEmpty() }
        synchronized(lock) {
            val rev = ++nextRevision
            if (normalizedId == null) {
                globalChangeRevision = rev
            } else {
                pluginChangeRevisions[normalizedId] = rev
                if (pluginChangeRevisions.size > MAX_TRACKED_PLUGIN_REVISIONS) {
                    val iterator = pluginChangeRevisions.entries.iterator()
                    if (iterator.hasNext()) {
                        val evicted = iterator.next()
                        globalChangeRevision = maxOf(globalChangeRevision, evicted.value)
                        iterator.remove()
                    }
                }
            }
        }
        if (normalizedId == null) {
            pendingGlobalNotify.set(true)
        } else {
            pendingPluginNotifies.add(normalizedId)
        }
        val mainLooper = runCatching { Looper.getMainLooper() }.getOrNull()
        if (mainLooper == null) {
            drainAndDispatch()
            return
        }
        val handler = resolveMainHandler(mainLooper)
        if (handler == null) {
            drainAndDispatch()
            return
        }
        if (mainDispatchScheduled.compareAndSet(false, true)) {
            val posted = runCatching {
                handler.post { drainAndDispatch() }
            }.getOrElse {
                mainDispatchScheduled.set(false)
                drainAndDispatch()
                return
            }
            if (!posted) {
                mainDispatchScheduled.set(false)
            }
        }
    }

    private fun resolveMainHandler(mainLooper: Looper): Handler? {
        val cached = cachedMainHandler
        if (cached != null && cached.first === mainLooper) {
            return cached.second
        }
        val created = runCatching { Handler(mainLooper) }.getOrNull() ?: return null
        cachedMainHandler = mainLooper to created
        return created
    }

    /** 订阅插件状态变更；返回幂等 `Closeable`，调用 `close()` 后立即停止接收并释放监听闭包。 */
    fun subscribe(pluginId: String? = null, listener: () -> Unit): Closeable {
        val normalizedId = pluginId?.trim()?.takeIf { it.isNotEmpty() }
        val subscription = Subscription(pluginId = normalizedId, listener = listener)
        synchronized(lock) {
            subscriptions.add(subscription)
        }
        return Closeable {
            if (subscription.closed.compareAndSet(false, true)) {
                synchronized(lock) {
                    subscriptions.remove(subscription)
                }
            }
        }
    }

    private fun drainAndDispatch() {
        while (true) {
            mainDispatchScheduled.set(false)
            val isGlobal = pendingGlobalNotify.getAndSet(false)
            val targeted = if (pendingPluginNotifies.isEmpty()) {
                emptySet()
            } else {
                val collected = HashSet<String>()
                val iterator = pendingPluginNotifies.iterator()
                while (iterator.hasNext()) {
                    val id = iterator.next()
                    if (pendingPluginNotifies.remove(id)) {
                        collected.add(id)
                    }
                }
                collected
            }
            if (!isGlobal && targeted.isEmpty()) break

            val liveTargets = synchronized(lock) {
                subscriptions.mapNotNull { sub ->
                    if (sub.closed.get()) {
                        null
                    } else if (isGlobal || sub.pluginId == null || sub.pluginId in targeted) {
                        sub
                    } else {
                        null
                    }
                }
            }
            for (sub in liveTargets) {
                if (sub.closed.get()) continue
                runCatching { sub.listener() }
            }
            if (!pendingGlobalNotify.get() && pendingPluginNotifies.isEmpty()) break
        }
    }

    internal fun resetForTest() {
        synchronized(lock) {
            nextRevision = 0L
            globalChangeRevision = 0L
            pluginChangeRevisions.clear()
            for (sub in subscriptions) {
                sub.closed.set(true)
            }
            subscriptions.clear()
        }
        pendingGlobalNotify.set(false)
        pendingPluginNotifies.clear()
        mainDispatchScheduled.set(false)
        cachedMainHandler = null
    }
}

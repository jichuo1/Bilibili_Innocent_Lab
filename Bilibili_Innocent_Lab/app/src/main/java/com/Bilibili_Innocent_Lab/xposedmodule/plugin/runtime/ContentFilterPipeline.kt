// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.Bilibili_Innocent_Lab.xposedmodule.plugin.runtime

import com.Bilibili_Innocent_Lab.xposedmodule.runtime.HostThreadGuard
import com.bilab.plugin.api.spi.CommentView
import com.bilab.plugin.api.spi.ContentFilterExtension
import com.bilab.plugin.api.spi.DanmakuBatchFilter
import com.bilab.plugin.api.spi.DanmakuBatchView
import com.bilab.plugin.api.spi.DynamicItemView
import com.bilab.plugin.api.spi.FeedCardView
import com.bilab.plugin.api.spi.FilterDecision
import java.util.Collections
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Thread-safe, host-protected pipeline aggregating active [ContentFilterExtension] and
 * [DanmakuBatchFilter] instances from Tier-B and Tier-C plugins.
 *
 * When zero filters are registered, every evaluation performs only a single volatile reference
 * read and returns immediately with zero heap allocations.
 */
internal class ContentFilterPipeline(
    @Volatile private var faultRecorder: ((pluginId: String, Throwable) -> Unit)? = null
) {
    private class ContentFilterEntry(
        val pluginId: String,
        val extension: ContentFilterExtension,
        val onFault: ((Throwable) -> Unit)?
    )

    private class DanmakuFilterEntry(
        val pluginId: String,
        val filter: DanmakuBatchFilter,
        val onFault: ((Throwable) -> Unit)?
    )

    // Only the detached identity escapes into host list memoization. A stale memo must never
    // pin a filter, its callback captures, or its plugin ClassLoader.
    private class ContentSnapshot(val entries: Array<ContentFilterEntry>, val revision: Any = Any())

    private class DanmakuSnapshot(
        val entries: Array<DanmakuFilterEntry>,
        val filters: List<DanmakuBatchFilter>,
        val revision: Any = Any()
    )

    private val snapshotLock = Any()
    private val contentEntries = ArrayList<ContentFilterEntry>()
    private val danmakuEntries = ArrayList<DanmakuFilterEntry>()
    private val firstContentFilterListeners = ArrayList<() -> Unit>()
    private val firstDanmakuFilterListeners = ArrayList<() -> Unit>()

    @Volatile
    private var contentSnapshot = EMPTY_CONTENT_SNAPSHOT

    @Volatile
    private var danmakuSnapshot = EMPTY_DANMAKU_SNAPSHOT

    fun setFaultRecorder(recorder: ((pluginId: String, Throwable) -> Unit)?) {
        faultRecorder = recorder
    }

    fun addFirstContentFilterListener(listener: () -> Unit) {
        val invokeNow = synchronized(snapshotLock) {
            if (contentEntries.isNotEmpty()) {
                true
            } else {
                firstContentFilterListeners.add(listener)
                false
            }
        }
        if (invokeNow) {
            dispatchFirstListener(listener, SURFACE_CONTENT_LISTENER)
        }
    }

    fun addFirstDanmakuFilterListener(listener: () -> Unit) {
        val invokeNow = synchronized(snapshotLock) {
            if (danmakuEntries.isNotEmpty()) {
                true
            } else {
                firstDanmakuFilterListeners.add(listener)
                false
            }
        }
        if (invokeNow) {
            dispatchFirstListener(listener, SURFACE_DANMAKU_LISTENER)
        }
    }

    fun registerContentFilter(extension: ContentFilterExtension): AutoCloseable =
        registerContentFilter(ANONYMOUS_PLUGIN_ID, extension, onFault = null)

    fun registerContentFilter(
        pluginId: String,
        extension: ContentFilterExtension,
        onFault: ((Throwable) -> Unit)? = null
    ): AutoCloseable {
        val normalizedId = pluginId.ifBlank { ANONYMOUS_PLUGIN_ID }
        val entry = ContentFilterEntry(normalizedId, extension, onFault)
        val listenersToNotify = synchronized(snapshotLock) {
            val becameNonEmpty = contentEntries.isEmpty()
            contentEntries.add(entry)
            refreshContentSnapshotLocked()
            if (becameNonEmpty && firstContentFilterListeners.isNotEmpty()) {
                val snapshot = firstContentFilterListeners.toTypedArray()
                firstContentFilterListeners.clear()
                snapshot
            } else {
                null
            }
        }
        if (listenersToNotify != null) {
            dispatchFirstListeners(listenersToNotify, SURFACE_CONTENT_LISTENER)
        }
        val closed = AtomicBoolean(false)
        return AutoCloseable {
            if (closed.compareAndSet(false, true)) {
                synchronized(snapshotLock) {
                    if (contentEntries.remove(entry)) {
                        refreshContentSnapshotLocked()
                    }
                }
            }
        }
    }

    fun registerDanmakuBatchFilter(filter: DanmakuBatchFilter): AutoCloseable =
        registerDanmakuBatchFilter(ANONYMOUS_PLUGIN_ID, filter, onFault = null)

    fun registerDanmakuBatchFilter(
        pluginId: String,
        filter: DanmakuBatchFilter,
        onFault: ((Throwable) -> Unit)? = null
    ): AutoCloseable {
        val normalizedId = pluginId.ifBlank { ANONYMOUS_PLUGIN_ID }
        val entry = DanmakuFilterEntry(normalizedId, filter, onFault)
        val listenersToNotify = synchronized(snapshotLock) {
            val becameNonEmpty = danmakuEntries.isEmpty()
            danmakuEntries.add(entry)
            refreshDanmakuSnapshotLocked()
            if (becameNonEmpty && firstDanmakuFilterListeners.isNotEmpty()) {
                val snapshot = firstDanmakuFilterListeners.toTypedArray()
                firstDanmakuFilterListeners.clear()
                snapshot
            } else {
                null
            }
        }
        if (listenersToNotify != null) {
            dispatchFirstListeners(listenersToNotify, SURFACE_DANMAKU_LISTENER)
        }
        val closed = AtomicBoolean(false)
        return AutoCloseable {
            if (closed.compareAndSet(false, true)) {
                synchronized(snapshotLock) {
                    if (danmakuEntries.remove(entry)) {
                        refreshDanmakuSnapshotLocked()
                    }
                }
            }
        }
    }

    fun unregisterPlugin(pluginId: String) {
        if (pluginId.isBlank()) return
        synchronized(snapshotLock) {
            if (contentEntries.removeAll { it.pluginId == pluginId }) refreshContentSnapshotLocked()
            if (danmakuEntries.removeAll { it.pluginId == pluginId }) refreshDanmakuSnapshotLocked()
        }
    }

    fun clear() {
        synchronized(snapshotLock) {
            contentEntries.clear()
            danmakuEntries.clear()
            contentSnapshot = EMPTY_CONTENT_SNAPSHOT
            danmakuSnapshot = EMPTY_DANMAKU_SNAPSHOT
        }
    }

    fun hasContentFilters(): Boolean = contentSnapshot.entries.isNotEmpty()

    fun hasDanmakuFilters(): Boolean = danmakuSnapshot.entries.isNotEmpty()

    fun contentFilterCount(): Int = contentSnapshot.entries.size

    /**
     * 不可变内容过滤快照引用令牌：每次增删/替换插件过滤器都会发布新的快照身份，
     * 供原生列表记忆缓存（[com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.FilteredListMemo] 等）
     * 以零装箱引用判等精准失效，避免“总数未变但过滤器已替换”时的陈旧命中。
     */
    fun contentRevisionToken(): Any = contentSnapshot.revision

    fun danmakuFilterCount(): Int = danmakuSnapshot.entries.size

    /** 不可变弹幕过滤快照引用令牌：变更即更换新实例。 */
    fun danmakuRevisionToken(): Any = danmakuSnapshot.revision

    fun danmakuFiltersSnapshot(): List<DanmakuBatchFilter> = danmakuSnapshot.filters

    fun shouldDropFeedCard(card: FeedCardView): Boolean {
        val entries = contentSnapshot.entries
        if (entries.isEmpty()) return false
        for (entry in entries) {
            val decision = runCatching {
                entry.extension.filterFeedCard(card)
            }.getOrElse { throwable ->
                recordFault(entry.pluginId, entry.onFault, SURFACE_FEED, throwable)
                FilterDecision.KEEP
            }
            if (decision == FilterDecision.DROP) return true
        }
        return false
    }

    fun shouldDropComment(comment: CommentView): Boolean {
        val entries = contentSnapshot.entries
        if (entries.isEmpty()) return false
        for (entry in entries) {
            val decision = runCatching {
                entry.extension.filterComment(comment)
            }.getOrElse { throwable ->
                recordFault(entry.pluginId, entry.onFault, SURFACE_COMMENT, throwable)
                FilterDecision.KEEP
            }
            if (decision == FilterDecision.DROP) return true
        }
        return false
    }

    fun shouldDropDynamic(item: DynamicItemView): Boolean {
        val entries = contentSnapshot.entries
        if (entries.isEmpty()) return false
        for (entry in entries) {
            val decision = runCatching {
                entry.extension.filterDynamicItem(item)
            }.getOrElse { throwable ->
                recordFault(entry.pluginId, entry.onFault, SURFACE_DYNAMIC, throwable)
                FilterDecision.KEEP
            }
            if (decision == FilterDecision.DROP) return true
        }
        return false
    }

    fun applyDanmakuBatchFilters(
        view: DanmakuBatchView,
        actionsOut: ByteArray,
        colorsOut: IntArray
    ): Boolean {
        val entries = danmakuSnapshot.entries
        if (entries.isEmpty()) return false
        val count = view.count
        if (count <= 0 || actionsOut.size < count || colorsOut.size < count) return false

        for (i in 0 until count) {
            actionsOut[i] = DanmakuBatchFilter.ACTION_KEEP
            colorsOut[i] = 0
        }

        if (entries.size == 1) {
            val entry = entries[0]
            val applied = runCatching {
                entry.filter.filterBatch(view, actionsOut, colorsOut)
            }.getOrElse { throwable ->
                recordFault(entry.pluginId, entry.onFault, SURFACE_DANMAKU, throwable)
                resetOutputs(actionsOut, colorsOut, count)
                return false
            }
            if (!applied) {
                resetOutputs(actionsOut, colorsOut, count)
                return false
            }
            return normalizeAndDetectChange(actionsOut, colorsOut, count)
        }

        val scratchActions = ByteArray(count)
        val scratchColors = IntArray(count)
        var anyModified = false
        for (entry in entries) {
            resetOutputs(scratchActions, scratchColors, count)
            val applied = runCatching {
                entry.filter.filterBatch(view, scratchActions, scratchColors)
            }.getOrElse { throwable ->
                recordFault(entry.pluginId, entry.onFault, SURFACE_DANMAKU, throwable)
                false
            }
            if (!applied) continue
            for (i in 0 until count) {
                when (scratchActions[i]) {
                    DanmakuBatchFilter.ACTION_DROP -> {
                        actionsOut[i] = DanmakuBatchFilter.ACTION_DROP
                        anyModified = true
                    }
                    DanmakuBatchFilter.ACTION_RECOLOR -> {
                        if (actionsOut[i] != DanmakuBatchFilter.ACTION_DROP) {
                            actionsOut[i] = DanmakuBatchFilter.ACTION_RECOLOR
                            colorsOut[i] = scratchColors[i]
                            anyModified = true
                        }
                    }
                }
            }
        }
        return anyModified
    }

    private fun refreshContentSnapshotLocked() {
        contentSnapshot = if (contentEntries.isEmpty()) {
            EMPTY_CONTENT_SNAPSHOT
        } else {
            ContentSnapshot(contentEntries.toTypedArray())
        }
    }

    private fun refreshDanmakuSnapshotLocked() {
        danmakuSnapshot = if (danmakuEntries.isEmpty()) {
            EMPTY_DANMAKU_SNAPSHOT
        } else {
            val entries = danmakuEntries.toTypedArray()
            DanmakuSnapshot(entries, Collections.unmodifiableList(entries.map { it.filter }))
        }
    }

    private fun recordFault(
        pluginId: String,
        perEntryFault: ((Throwable) -> Unit)?,
        surface: String,
        throwable: Throwable
    ) {
        HostThreadGuard.report("plugin.filter.$surface.$pluginId", throwable)
        runCatching { perEntryFault?.invoke(throwable) }
        runCatching { faultRecorder?.invoke(pluginId, throwable) }
    }

    private fun resetOutputs(actionsOut: ByteArray, colorsOut: IntArray, count: Int) {
        for (i in 0 until count) {
            actionsOut[i] = DanmakuBatchFilter.ACTION_KEEP
            colorsOut[i] = 0
        }
    }

    private fun normalizeAndDetectChange(
        actionsOut: ByteArray,
        colorsOut: IntArray,
        count: Int
    ): Boolean {
        var anyModified = false
        for (i in 0 until count) {
            val action = actionsOut[i]
            if (action == DanmakuBatchFilter.ACTION_DROP || action == DanmakuBatchFilter.ACTION_RECOLOR) {
                anyModified = true
            } else if (action != DanmakuBatchFilter.ACTION_KEEP) {
                actionsOut[i] = DanmakuBatchFilter.ACTION_KEEP
                colorsOut[i] = 0
            }
        }
        return anyModified
    }

    private fun dispatchFirstListeners(listeners: Array<() -> Unit>, surface: String) {
        for (listener in listeners) {
            dispatchFirstListener(listener, surface)
        }
    }

    private fun dispatchFirstListener(listener: () -> Unit, surface: String) {
        try {
            listener()
        } catch (throwable: Throwable) {
            HostThreadGuard.report("plugin.filter.first_listener.$surface", throwable)
        }
    }

    private companion object {
        private const val ANONYMOUS_PLUGIN_ID = "anonymous"
        private const val SURFACE_FEED = "feed"
        private const val SURFACE_COMMENT = "comment"
        private const val SURFACE_DYNAMIC = "dynamic"
        private const val SURFACE_DANMAKU = "danmaku"
        private const val SURFACE_CONTENT_LISTENER = "content"
        private const val SURFACE_DANMAKU_LISTENER = "danmaku"

        private val EMPTY_CONTENT_SNAPSHOT = ContentSnapshot(emptyArray())
        private val EMPTY_DANMAKU_SNAPSHOT = DanmakuSnapshot(emptyArray(), emptyList())
    }
}

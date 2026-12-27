// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.sponsor

/**
 * 详情页 ↔ 竖屏全屏（Story）商单跳过的纯内存交接与跨页延续状态。
 *
 * 设计约束：
 * - 位于中立 `hook/feature/sponsor/` 包，不引用任何 Android `Activity`/`View`/`Player` 或 Theseus/DEX 类型；
 * - 仅保存值对象 [SponsorVideoId]、有界阻塞原因表与单调时间戳，按 LRU 封顶（默认 16 条）防止内存增长；
 * - 显式跟踪详情页前景（`detailForeground`）与竖屏交接活跃（`storyHandoffActive`）两个所有权位：
 *   活跃观看长视频期间不按空闲窗口误判超时，离开活跃所有权后严格恢复 120s / 300s / 10s 有界回收；
 * - 详情页切入竖屏全屏且 `SPONSORBLOCK_STORY` 关闭时，仅凭纯内存精确匹配 [matchesDetailHandoff] 放行同一视频，
 *   对划走的其余短视频零网络请求、零磁盘试探、零隐私增量；
 * - 诊断或日志严禁输出视频标识，内部仅接收固定有界短码原因。
 */
internal class SponsorDetailHandoff(
    private val clock: () -> Long = { System.nanoTime() / 1_000_000L },
    private val handoffWindowMs: Long = DEFAULT_HANDOFF_WINDOW_MS,
    private val continuityWindowMs: Long = DEFAULT_CONTINUITY_WINDOW_MS,
    private val closedGraceWindowMs: Long = DEFAULT_CLOSED_GRACE_WINDOW_MS,
    private val maxEntries: Int = DEFAULT_MAX_ENTRIES
) {
    private class ContinuityEntry(
        val blocked: LinkedHashMap<String, String> = LinkedHashMap(),
        var updatedAtMs: Long,
        var closedAtMs: Long = Long.MIN_VALUE
    )

    private val lock = Any()
    private var activeDetailVideo: SponsorVideoId? = null
    private var activeDetailUpdatedAtMs: Long = Long.MIN_VALUE
    private var detailForeground: Boolean = false
    private var storyHandoffActive: Boolean = false
    private var activeDetailClosed: Boolean = false
    private var detailClosedAtMs: Long = Long.MIN_VALUE
    private val continuity = LinkedHashMap<SponsorVideoId, ContinuityEntry>(maxEntries, 0.75f, true)

    init {
        require(handoffWindowMs > 0L) { "handoffWindowMs must be positive" }
        require(continuityWindowMs > 0L) { "continuityWindowMs must be positive" }
        require(closedGraceWindowMs > 0L) { "closedGraceWindowMs must be positive" }
        require(maxEntries > 0) { "maxEntries must be positive" }
    }

    /**
     * 详情页会话绑定并确认 UGC 视频身份时立即登记并置 `detailForeground = true`，
     * 消除 Detail `onPause` 与 Story `onResume` 的乱序竞态。
     * 切至新详情页视频会立刻替换当前交接目标并清除旧视频的活跃所有权。
     */
    fun recordDetailActive(video: SponsorVideoId, nowMs: Long = clock()) = synchronized(lock) {
        val previous = activeDetailVideo
        if (previous != null && previous != video) {
            detailForeground = false
            storyHandoffActive = false
            markContinuityClosedLocked(previous, nowMs)
        }
        // 先按旧所有权态清理已过期残留（防隔久重看复活旧封锁），再置新前景所有权。
        refreshContinuityLocked(video, nowMs)
        activeDetailVideo = video
        activeDetailUpdatedAtMs = nowMs
        detailForeground = true
        activeDetailClosed = false
        detailClosedAtMs = Long.MIN_VALUE
    }

    /** 详情页进入后台/拉起竖屏全屏触发 `onPause` 时释放前景位并从此刻刷新交接与延续时间窗。 */
    fun recordDetailPaused(video: SponsorVideoId, nowMs: Long = clock()) = synchronized(lock) {
        if (activeDetailVideo == video) {
            if (nowMs < activeDetailUpdatedAtMs) {
                resetActiveDetailLocked()
                continuity.remove(video)
                return@synchronized
            }
            // 在清 detailForeground 前刷新延续条目，确保长视频前景观看超过 300s 切竖屏时阻塞记忆不丢失。
            refreshContinuityLocked(video, nowMs)
            detailForeground = false
            activeDetailUpdatedAtMs = nowMs
            activeDetailClosed = false
            detailClosedAtMs = Long.MIN_VALUE
        } else if (activeDetailVideo == null) {
            activeDetailVideo = video
            activeDetailUpdatedAtMs = nowMs
            detailForeground = false
            storyHandoffActive = false
            activeDetailClosed = false
            detailClosedAtMs = Long.MIN_VALUE
            refreshContinuityLocked(video, nowMs)
        } else {
            refreshContinuityLocked(video, nowMs)
        }
    }

    /**
     * 竖屏全屏承载页成功匹配并绑定交接同视频时取得 `storyHandoffActive = true` 所有权；
     * 仅在 [video] 匹配当前有效交接视频时生效，绝不为非交接视频伪造交接态。
     */
    fun recordStoryHandoffActive(video: SponsorVideoId, nowMs: Long = clock()) = synchronized(lock) {
        if (!isHandoffAliveLocked(video, nowMs)) return@synchronized
        refreshContinuityLocked(video, nowMs)
        storyHandoffActive = true
        activeDetailUpdatedAtMs = nowMs
        activeDetailClosed = false
        detailClosedAtMs = Long.MIN_VALUE
    }

    /**
     * 竖屏全屏承载页暂停或解绑已交接视频时释放 `storyHandoffActive = false`，
     * 并从暂停/解绑这一刻重新计算 120s/300s 空闲窗口（不以可能超时的 `matchesDetailHandoff` 当门控）。
     */
    fun recordStoryHandoffPaused(video: SponsorVideoId, nowMs: Long = clock()) = synchronized(lock) {
        if (activeDetailVideo != video) return@synchronized
        if (nowMs < activeDetailUpdatedAtMs) {
            resetActiveDetailLocked()
            continuity.remove(video)
            return@synchronized
        }
        if (storyHandoffActive) {
            // 在清 storyHandoffActive 前刷新延续条目，确保竖屏观看超过 120s/300s 后息屏再亮屏不丢状态。
            refreshContinuityLocked(video, nowMs)
            storyHandoffActive = false
            activeDetailUpdatedAtMs = nowMs
            activeDetailClosed = false
            detailClosedAtMs = Long.MIN_VALUE
        } else if (isHandoffAliveLocked(video, nowMs)) {
            refreshContinuityLocked(video, nowMs)
            activeDetailUpdatedAtMs = nowMs
            activeDetailClosed = false
            detailClosedAtMs = Long.MIN_VALUE
        }
    }

    /** 兼容既有续期入口：在交接有效期内刷新交接与延续窗口，不篡改所有权位，绝不伪造非交接视频。 */
    fun refreshHandoffWindow(video: SponsorVideoId, nowMs: Long = clock()) = synchronized(lock) {
        if (isHandoffAliveLocked(video, nowMs)) {
            refreshContinuityLocked(video, nowMs)
            activeDetailUpdatedAtMs = nowMs
            activeDetailClosed = false
            detailClosedAtMs = Long.MIN_VALUE
        } else {
            refreshContinuityLocked(video, nowMs)
        }
    }

    /** 纯内存精确判定 [video] 是否匹配当前活跃且未过期的详情页交接目标。 */
    fun matchesDetailHandoff(video: SponsorVideoId, nowMs: Long = clock()): Boolean = synchronized(lock) {
        isHandoffAliveLocked(video, nowMs)
    }

    /** 在活跃延续窗口内读取同视频的跨页阻塞原因表（只读快照）；过期后自动淘汰并返回空表。 */
    fun readBlockedReasons(video: SponsorVideoId, nowMs: Long = clock()): Map<String, String> = synchronized(lock) {
        val entry = continuity[video] ?: return emptyMap()
        if (isEntryExpiredLocked(video, entry, nowMs)) {
            continuity.remove(video)
            return emptyMap()
        }
        if (entry.blocked.isEmpty()) emptyMap() else LinkedHashMap(entry.blocked)
    }

    /**
     * 双向写回跨页阻塞原因（如 `confirmed`/`undo`/`external-seek`/`marker-start`/`marker-end`/`failed`）。
     * 保留首次封锁原因（`putIfAbsent`）并对视频条数与单视频片段数严格设上限。
     */
    fun recordBlockedReason(
        video: SponsorVideoId,
        segmentUuid: String,
        reason: String,
        nowMs: Long = clock()
    ) = synchronized(lock) {
        if (!UUID_REGEX.matches(segmentUuid) || reason !in ALLOWED_BLOCK_REASONS) return@synchronized
        var entry = continuity[video]
        if (entry != null && isEntryExpiredLocked(video, entry, nowMs)) {
            continuity.remove(video)
            entry = null
        }
        if (entry == null) {
            entry = ContinuityEntry(updatedAtMs = nowMs)
            continuity[video] = entry
        } else {
            entry.updatedAtMs = nowMs
            entry.closedAtMs = Long.MIN_VALUE
        }
        if (entry.blocked.size < MAX_SEGMENTS_PER_VIDEO) {
            entry.blocked.putIfAbsent(segmentUuid, reason)
        }
        trimContinuityLocked()
    }

    /**
     * 详情页会话真正销毁或播放器释放时清除 `detailForeground`：
     * - 若竖屏全屏已接管该视频（`storyHandoffActive == true`），不标记关闭，避免 10s 后误清正在播放的竖屏交接与阻塞记忆；
     * - 否则进入有界宽限期 [closedGraceWindowMs]，无竖屏交接续期超时后交接匹配与跨页阻塞记忆自动失效。
     */
    fun clearDetailSession(video: SponsorVideoId, nowMs: Long = clock()) = synchronized(lock) {
        if (activeDetailVideo == video) {
            if (detailForeground && !storyHandoffActive) {
                refreshContinuityLocked(video, nowMs)
            }
            detailForeground = false
            if (!storyHandoffActive) {
                if (!activeDetailClosed) {
                    activeDetailClosed = true
                    detailClosedAtMs = nowMs
                }
                markContinuityClosedLocked(video, nowMs)
            }
        } else {
            markContinuityClosedLocked(video, nowMs)
        }
    }

    private fun isActivelyOwnedLocked(video: SponsorVideoId): Boolean =
        activeDetailVideo == video && (detailForeground || storyHandoffActive)

    private fun isHandoffAliveLocked(video: SponsorVideoId, nowMs: Long): Boolean {
        if (activeDetailVideo != video) return false
        val elapsed = nowMs - activeDetailUpdatedAtMs
        if (elapsed < 0L) {
            resetActiveDetailLocked()
            return false
        }
        if (detailForeground || storyHandoffActive) {
            return true
        }
        if (elapsed > handoffWindowMs) {
            resetActiveDetailLocked()
            return false
        }
        if (activeDetailClosed) {
            val closedElapsed = nowMs - detailClosedAtMs
            if (closedElapsed < 0L || closedElapsed > closedGraceWindowMs) {
                resetActiveDetailLocked()
                return false
            }
        }
        return true
    }

    private fun resetActiveDetailLocked() {
        activeDetailVideo = null
        activeDetailUpdatedAtMs = Long.MIN_VALUE
        detailForeground = false
        storyHandoffActive = false
        activeDetailClosed = false
        detailClosedAtMs = Long.MIN_VALUE
    }

    private fun refreshContinuityLocked(video: SponsorVideoId, nowMs: Long) {
        val entry = continuity[video] ?: return
        if (isEntryExpiredLocked(video, entry, nowMs)) {
            continuity.remove(video)
        } else {
            entry.updatedAtMs = nowMs
            entry.closedAtMs = Long.MIN_VALUE
        }
    }

    private fun markContinuityClosedLocked(video: SponsorVideoId, nowMs: Long) {
        val entry = continuity[video] ?: return
        if (isEntryExpiredLocked(video, entry, nowMs)) {
            continuity.remove(video)
        } else if (entry.closedAtMs == Long.MIN_VALUE) {
            entry.closedAtMs = nowMs
        }
    }

    private fun isEntryExpiredLocked(video: SponsorVideoId, entry: ContinuityEntry, nowMs: Long): Boolean {
        val age = nowMs - entry.updatedAtMs
        if (age < 0L) return true
        if (isActivelyOwnedLocked(video)) return false
        if (age > continuityWindowMs) return true
        if (entry.closedAtMs != Long.MIN_VALUE) {
            val closedAge = nowMs - entry.closedAtMs
            if (closedAge < 0L || closedAge > closedGraceWindowMs) return true
        }
        return false
    }

    private fun trimContinuityLocked() {
        while (continuity.size > maxEntries) {
            val oldest = continuity.keys.firstOrNull() ?: break
            continuity.remove(oldest)
        }
    }

    companion object {
        const val DEFAULT_HANDOFF_WINDOW_MS = 120_000L
        const val DEFAULT_CONTINUITY_WINDOW_MS = 300_000L
        const val DEFAULT_CLOSED_GRACE_WINDOW_MS = 10_000L
        const val DEFAULT_MAX_ENTRIES = 16
        const val MAX_SEGMENTS_PER_VIDEO = 512

        private val UUID_REGEX = Regex("[A-Za-z0-9_-]{1,128}")
        private val ALLOWED_BLOCK_REASONS = setOf(
            "confirmed",
            "undo",
            "external-seek",
            "marker-start",
            "marker-end",
            "failed",
            "interrupted"
        )
    }
}

// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.sponsor

import kotlin.math.abs

/** 一个 StoryPlayer 会话需要的宿主读写；生产实现走反射，单测用假对象。 */
internal interface StorySponsorHost {
    fun alive(): Boolean
    fun resumed(): Boolean
    fun state(): Int
    fun position(): Long
    fun duration(): Long
    fun realPosition(): Long
    fun realDuration(): Long
    fun playable(): StoryPlayableIdentity?
    fun loadedId(): String?
    fun details(): List<StoryDetailSnapshot>
    fun seek(targetMs: Int)
}

/**
 * 一个 StoryPlayer 的商单跳过会话，除 [invalidateExternalSeek] 外都在主线程调用。
 *
 * Story 里一个内核反复装载不同条目，所以每个条目一个新的 [SponsorPlaybackController]：
 * 条目身份通过准入门并且已装载媒体的编号等于数据源游标的编号，才创建控制器并查询。
 * 条目切换、暂停、状态离开播放中都会让控制器停止，回来后重新绑定。
 */
internal class StorySponsorSession(
    private val host: StorySponsorHost,
    private val automatic: Boolean,
    private val lookup: (SponsorVideoId, (SponsorFetchResult) -> Unit) -> SponsorSegmentRepository.Ticket,
    private val budget: StoryLookupBudget,
    private val main: (() -> Unit) -> Unit,
    private val after: (Long, () -> Unit) -> SponsorSegmentRepository.Ticket,
    private val now: () -> Long,
    private val hint: (SponsorPlaybackController.Hint) -> Unit,
    private val applied: () -> Unit,
    private val diagnostic: (String, String) -> Unit,
    /** 每个新控制器取一个会话级记录器（每个条目各记各的）；默认退回进程级的 [diagnostic]。 */
    private val controllerDiagnostic: () -> (String, String) -> Unit = { diagnostic },
    private val onSegmentsChanged: (List<SponsorPlaybackPolicy.Range>, Long) -> Unit = { _, _ -> },
    private val detailHandoffOnly: Boolean = false,
    private val detailHandoff: SponsorDetailHandoff? = null,
    private val onObserved: () -> Unit = {}
) {
    private class Bound(val video: SponsorVideoId, val playableId: String, val controller: SponsorPlaybackController,
        val port: SponsorPlayerPort, val handoffMatched: Boolean)

    @Volatile private var live: Bound? = null
    private var progressSeen = false
    private var stopped = false

    /**
     * 已被判定为永久不适用（广告、非普通投稿、标识非法）的已装载条目编号。
     * 同一个条目再判多少次结果都一样，记住它就不用每秒重新读一遍游标、分页器和详情；换条目时清空。
     */
    private var rejected: String? = null
    private val granted = LinkedHashMap<SponsorVideoId, Long>()

    val bound: SponsorVideoId? get() = live?.video

    internal fun currentHandoffVideo(): SponsorVideoId? = live?.takeIf { it.handoffMatched }?.video

    fun progressTick() {
        if (stopped) return
        progressSeen = true
        reconcile()
        live?.controller?.refresh()
    }

    fun stateChanged() {
        if (stopped) return
        reconcile()
        live?.controller?.stateChanged()
    }

    fun resumed() = reconcile()

    /** 宿主即将替换或释放当前条目：旧条目的控制器作废，下一次进度回调再绑定新条目。 */
    fun itemChanged() {
        if (stopped) return
        progressSeen = false
        rejected = null
        live?.controller?.invalidateExternalSeek()
        unbind()
    }

    fun seekStarted(targetMs: Long) {
        if (!stopped) live?.controller?.seekStarted(targetMs)
    }

    fun seekCompleted() {
        if (!stopped) live?.controller?.seekCompleted()
    }

    /** 宿主线程同步撤销门禁，模块自己发起的 seek（目标吻合且已进入执行）不受影响。 */
    fun invalidateExternalSeek(targetMs: Long) {
        live?.controller?.invalidateExternalSeek(targetMs)
    }

    fun skip() { live?.controller?.skip() }

    fun undo() { live?.controller?.undo() }

    fun dismissHint() { live?.controller?.dismissHint() }

    fun jumpToMarker(range: SponsorPlaybackPolicy.Range, isStart: Boolean, targetMs: Long) {
        live?.controller?.jumpToMarker(range, isStart, targetMs)
    }

    fun stop() {
        if (stopped) return
        stopped = true
        unbind()
    }

    private fun unbind() {
        val old = live ?: return
        live = null
        if (old.handoffMatched) {
            detailHandoff?.recordStoryHandoffPaused(old.video)
        }
        old.controller.stop()
    }

    private fun reconcile() {
        if (stopped) return
        if (!host.alive()) { stop(); return }
        live?.let { current ->
            if (current.port.valid(current.video)) return
            unbind()
        }
        if (!progressSeen || !host.resumed() || host.state() != PLAYING) return
        val loaded = host.loadedId()
        if (loaded != null && loaded == rejected) return
        val duration = host.duration()
        if (duration <= 0 || abs(duration - host.realDuration()) > CLIP_TOLERANCE_MS ||
            abs(host.position() - host.realPosition()) > CLIP_TOLERANCE_MS) {
            diagnostic("bind.denied.clip", "")
            return
        }
        val playable = host.playable()
        val cursorMatched = playable != null && playable.id.isNotEmpty() && loaded != null && loaded == playable.id
        val handoffVideo = if (playable != null && cursorMatched &&
            playable.vupload && playable.ugc && playable.aid > 0 && playable.cid > 0
        ) {
            SponsorVideoId.bvidFromAvid(playable.aid)?.let { bvid ->
                runCatching { SponsorVideoId(bvid, playable.cid) }.getOrNull()
            }
        } else {
            null
        }
        val detailHandoffMatched = handoffVideo != null && detailHandoff?.matchesDetailHandoff(handoffVideo) == true
        if (detailHandoffOnly && !detailHandoffMatched) {
            if (cursorMatched) {
                diagnostic("bind.denied.handoff-only", "")
                rejected = loaded
            }
            return
        }
        when (val verdict = StorySponsorGate.evaluate(playable, loaded, host.details(), detailHandoffMatched)) {
            is StorySponsorVerdict.Deny -> {
                diagnostic("bind.denied.${verdict.reason}", "")
                if (verdict.final) rejected = loaded
            }
            is StorySponsorVerdict.Allow -> bind(verdict, detailHandoffMatched)
        }
    }

    private fun bind(verdict: StorySponsorVerdict.Allow, handoffMatched: Boolean) {
        if (handoffMatched) {
            detailHandoff?.recordStoryHandoffActive(verdict.video)
        }
        val port = Port(verdict.video, verdict.playableId)
        val initialBlocked = detailHandoff?.readBlockedReasons(verdict.video).orEmpty()
        val onSegmentBlocked: ((String, String) -> Unit)? = detailHandoff?.let { handoff ->
            { uuid, reason -> handoff.recordBlockedReason(verdict.video, uuid, reason) }
        }
        val controller = SponsorPlaybackController(verdict.video, automatic, port, ::admitted, main, after, now,
            hint, applied, controllerDiagnostic(), TAIL_GUARD_MS, onSegmentsChanged, initialBlocked, onSegmentBlocked)
        live = Bound(verdict.video, verdict.playableId, controller, port, handoffMatched)
        if (!detailHandoffOnly || handoffMatched) {
            onObserved()
        }
        diagnostic("session.bound", "")
        controller.start()
    }

    /** 同一条目短时间内重新绑定不重复消耗额度，仓库缓存本身会命中；详情页交接视频跳过 Story 配额扣费。 */
    private fun admitted(video: SponsorVideoId, deliver: (SponsorFetchResult) -> Unit): SponsorSegmentRepository.Ticket {
        val handoffAuthorized = live?.let { it.video == video && it.handoffMatched } == true
        val current = now()
        val last = granted[video]
        val free = last != null && current - last < REGRANT_MS
        if (!handoffAuthorized && !free && !budget.tryAcquire()) {
            diagnostic("query.budget", "")
            deliver(SponsorFetchResult.Unavailable("budget"))
            return SponsorSegmentRepository.Ticket { }
        }
        granted.remove(video)
        granted[video] = current
        while (granted.size > MAX_GRANTED) granted.remove(granted.keys.first())
        return lookup(video, deliver)
    }

    private inner class Port(private val video: SponsorVideoId, private val playableId: String) : SponsorPlayerPort {
        override fun valid(video: SponsorVideoId): Boolean = !stopped && live?.port === this && video == this.video &&
            host.alive() && host.resumed() && host.loadedId() == playableId
        override fun position(): Long = if (progressSeen) host.position() else -1L
        override fun duration(): Long = if (progressSeen) host.duration() else 0L
        override fun playing(): Boolean = host.state() == PLAYING
        override fun seekRefusal(): String = "invalid" // seek 只在未收到进度或门禁失效时返回 false
        override fun seek(targetMs: Int, valid: () -> Boolean, executing: () -> Unit): Boolean {
            if (!progressSeen || !valid()) return false
            // seekTo 是同步的：onSeekStart 会在这一行内回调，所以必须先标记已进入执行。
            executing()
            host.seek(targetMs)
            return true
        }
    }

    companion object {
        const val PLAYING = 4
        const val TAIL_GUARD_MS = 1_500L
        const val CLIP_TOLERANCE_MS = 1_000L
        const val BUDGET_LIMIT = 12
        const val BUDGET_WINDOW_MS = 60_000L
        private const val REGRANT_MS = 600_000L
        private const val MAX_GRANTED = 32
    }
}

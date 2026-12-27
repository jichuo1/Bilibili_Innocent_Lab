// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.sponsor

import kotlin.math.abs

/**
 * 主线程会话状态；网络与反射由外层承担，void seek 返回值不代表已跳转。
 *
 * [tailGuardMs] 大于 0 时，终点距视频结尾不足该值的区间不自动跳转，只保留手动「跳过」：
 * 短视频流里 seek 到结尾会让条目播完、循环或触发翻页，自动执行有副作用。
 */
internal class SponsorPlaybackPolicy(
    private val automatic: Boolean,
    private val tailGuardMs: Long = 0L,
    initialBlocked: Map<String, String> = emptyMap(),
    private val onSegmentBlocked: ((uuid: String, reason: String) -> Unit)? = null
) {
    enum class RequestKind { SKIP, UNDO, MARKER_START, MARKER_END }
    data class Range(val startMs: Long, val endMs: Long, val ids: Set<String>)
    data class Request(val serial: Long, val originMs: Long, val targetMs: Long,
        val range: Range, val undo: Boolean, val deadlineMs: Long,
        val kind: RequestKind = if (undo) RequestKind.UNDO else RequestKind.SKIP)
    private data class Undo(val request: Request, val expiresMs: Long)
    private var segments = emptyList<SponsorSegment>()
    private var ranges = emptyList<Range>()
    private var duration = 0L
    private var position = -1L
    private var sequence = 0L
    private var seeking = false
    private var seekDeadline = 0L
    private var autoSuspended = false
    private var userTarget: Long? = null
    /** 区间编号 → 首次被封锁的原因；只用于诊断，判定仍只看是否在表里。 */
    private val blocked = hashMapOf<String, String>()
    private var undo: Undo? = null
    /** 用户手动点叉关闭「跳过商单」提示的区间；离开该区间或主动 seek 后自动解除。 */
    private var dismissedSkipRange: Range? = null
    var pending: Request? = null
        private set

    init {
        var added = 0
        for ((uuid, reason) in initialBlocked) {
            if (added >= MAX_SEGMENTS) break
            if (uuid.isNotEmpty() && reason.isNotEmpty()) {
                blocked.putIfAbsent(uuid, reason)
                added++
            }
        }
    }
    val currentRanges: List<Range> get() = ranges
    val currentDurationMs: Long get() = duration
    val currentRange: Range? get() = ranges.firstOrNull { position >= it.startMs && position < it.endMs }
    val canShowSkipHint: Boolean get() = currentRange?.let { it != dismissedSkipRange } == true

    fun load(items: List<SponsorSegment>) {
        dismissedSkipRange = null
        segments = items.take(512).sortedBy { it.startMs }
        rebuild()
    }

    fun progress(positionMs: Long, durationMs: Long, nowMs: Long) {
        position = positionMs
        if (duration != durationMs) { duration = durationMs; rebuild() }
        if (dismissedSkipRange != null && currentRange != dismissedSkipRange) {
            dismissedSkipRange = null
        }
        expire(nowMs)
    }

    fun request(playing: Boolean, nowMs: Long, manual: Boolean = false): Request? {
        expire(nowMs)
        val range = currentRange ?: return null
        if (denial(playing, manual, range) != null) return null
        dismissedSkipRange = null
        return Request(++sequence, position, range.endMs, range, false, nowMs + 4_000).also { pending = it; undo = null }
    }

    /**
     * 当前位置在商单区间内、却没有自动跳过的原因（纯诊断，无副作用；与 [request] 共用同一份判定）。
     * 区间被封锁时带上首次封锁的原因，例如 `blocked.external-seek`；不在区间内或可以自动跳时为 null。
     */
    fun autoDenial(playing: Boolean, nowMs: Long): String? {
        expire(nowMs)
        val range = currentRange ?: return null
        val reason = denial(playing, manual = false, range) ?: return null
        return if (reason == Denial.BLOCKED) "blocked." + (range.ids.firstNotNullOfOrNull(blocked::get) ?: "unknown")
        else reason.code
    }

    private enum class Denial(val code: String) {
        PENDING("pending"), SEEKING("seeking"), NO_POSITION("no-position"), MANUAL_ONLY("manual-only"),
        PAUSED("paused"), SUSPENDED("suspended"), BLOCKED("blocked"), TAIL_GUARD("tail-guard")
    }

    private fun denial(playing: Boolean, manual: Boolean, range: Range): Denial? = when {
        pending != null -> Denial.PENDING
        seeking -> Denial.SEEKING
        position !in 0 until duration -> Denial.NO_POSITION
        !manual && !automatic -> Denial.MANUAL_ONLY
        !manual && !playing -> Denial.PAUSED
        !manual && autoSuspended -> Denial.SUSPENDED
        !manual && range.ids.any(blocked::containsKey) -> Denial.BLOCKED
        !manual && tailGuardMs > 0 && duration - range.endMs < tailGuardMs -> Denial.TAIL_GUARD
        else -> null
    }

    private fun block(ids: Set<String>, cause: String) {
        ids.forEach { id ->
            if (blocked.putIfAbsent(id, cause) == null) {
                onSegmentBlocked?.invoke(id, cause)
            }
        }
    }

    fun confirm(positionMs: Long, nowMs: Long): Boolean {
        val request = pending ?: return false
        if (nowMs >= request.deadlineMs || abs(positionMs - request.targetMs) > 1_000) return false
        pending = null
        seeking = false
        position = positionMs
        block(request.range.ids, "confirmed")
        undo = if (request.undo) null else Undo(request, nowMs + 6_000)
        return true
    }

    fun canUndo(nowMs: Long): Boolean {
        expire(nowMs)
        return pending == null && !seeking && undo?.let { nowMs <= it.expiresMs && it.request.range in ranges } == true
    }

    fun requestUndo(nowMs: Long): Request? {
        if (!canUndo(nowMs)) return null
        val previous = undo!!.request
        undo = null
        dismissedSkipRange = null
        block(previous.range.ids, "undo")
        return Request(++sequence, position, previous.originMs, previous.range, true, nowMs + 4_000, RequestKind.UNDO).also { pending = it }
    }

    /** 用户主动关闭当前提示条：撤销态直接结束本次撤销窗口；跳过态在离开当前商单段前不再复现。 */
    fun dismissHint(undoHint: Boolean, nowMs: Long): Boolean {
        expire(nowMs)
        if (undoHint) {
            if (!canUndo(nowMs)) return false
            undo = null
            return true
        }
        val range = currentRange ?: return false
        if (dismissedSkipRange == range) return false
        dismissedSkipRange = range
        return true
    }

    /**
     * 用户主动点击进度条上的商单起止跳转标记：
     * - 跳往起点（[isStart] = true）时封锁该区间自动跳过，避免刚跳到起点就立刻又被自动跳过；
     * - 跳往终点（[isStart] = false）时确认后仍保留标准 6 秒撤销入口，误点可撤回。
     */
    fun requestMarkerJump(targetMs: Long, range: Range, isStart: Boolean, nowMs: Long): Request? {
        expire(nowMs)
        if (duration <= 0L || targetMs !in 0L..duration) return null
        if (range !in ranges) return null
        pending?.let { if (it.range != range) block(it.range.ids, "interrupted") }
        pending = null
        undo = null
        dismissedSkipRange = null
        seeking = false
        autoSuspended = false
        block(range.ids, if (isStart) "marker-start" else "marker-end")
        val origin = position.coerceIn(0L, duration)
        val requestKind = if (isStart) RequestKind.MARKER_START else RequestKind.MARKER_END
        return Request(++sequence, origin, targetMs, range, undo = isStart, deadlineMs = nowMs + 4_000, kind = requestKind)
            .also { pending = it }
    }

    fun externalSeekStart(nowMs: Long) {
        pending?.let { block(it.range.ids, "interrupted") }
        pending = null
        undo = null
        dismissedSkipRange = null
        seeking = true
        seekDeadline = nowMs + 4_000
    }

    fun externalSeekComplete(positionMs: Long) {
        seeking = false
        autoSuspended = false
        position = positionMs
        userTarget = positionMs
        currentRange?.let { block(it.ids, "external-seek") }
    }

    fun fail(serial: Long) {
        val request = pending?.takeIf { it.serial == serial } ?: return
        block(request.range.ids, "failed")
        pending = null
        undo = null
    }

    private fun expire(nowMs: Long) {
        if (seeking && nowMs >= seekDeadline) {
            seeking = false
            // 缺少完成回调时只恢复手动操作；不能推断用户已经结束拖动。
            autoSuspended = true
        }
        pending?.takeIf { nowMs >= it.deadlineMs }?.let { fail(it.serial) }
        if (undo?.expiresMs?.let { nowMs > it } == true) undo = null
    }

    private fun rebuild() {
        val merged = mutableListOf<Range>()
        for (segment in segments.filter { it.fits(duration) }) {
            val previous = merged.lastOrNull()
            if (previous != null && segment.startMs <= previous.endMs) {
                merged[merged.lastIndex] = Range(previous.startMs, maxOf(previous.endMs, segment.endMs), previous.ids + segment.uuid)
            } else merged += Range(segment.startMs, segment.endMs, setOf(segment.uuid))
        }
        ranges = merged
        if (dismissedSkipRange != null && dismissedSkipRange !in ranges) dismissedSkipRange = null
        userTarget?.let { target -> ranges.firstOrNull { target >= it.startMs && target < it.endMs }?.let { block(it.ids, "external-seek") } }
        if (pending?.let { it.targetMs !in 0..duration || it.range !in ranges } == true) pending?.let { fail(it.serial) }
    }

    private companion object {
        const val MAX_SEGMENTS = 512
    }
}

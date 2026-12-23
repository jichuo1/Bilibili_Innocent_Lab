// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.hostui.common

import android.os.SystemClock
import android.view.View
import java.lang.ref.WeakReference
import java.util.WeakHashMap
import kotlin.math.abs

/**
 * 宿主下拉刷新（`tv.danmaku.bili.widget.swiperefresh.SwipeRefreshLayout` 与
 * `androidx.swiperefreshlayout.widget.SwipeRefreshLayout` 全版本家族）的起止偏移换算与部分覆写和解。
 *
 * 跨 8.84–9.23 字节码核验一致结论：
 * 1. 非 customStart（原生负 `start`，标准 40dp 为 `-40dp`、装扮 56dp 为 `-56dp`）时，
 *    拉动行程为 `end`（默认 `64dp`），松手停靠顶边在 `end - |start|`；
 *    调用 `setProgressViewOffset` 后 `mUsingCustomStart=true`，拉动行程为 `end - start`，停靠顶边在 `end`。
 * 2. 哔哩哔哩副本在装扮加载或 `.garb.LOAD_EQUIP_CHANGE` 广播后会仅覆写 `mOriginalOffsetTop = -D`
 *    而保留已下移的 `mSpinnerOffsetEnd` 与 `mUsingCustomStart=true`。直接把该半覆写态当新基准
 *    再次叠加 `shift` 会导致二次下移；必须按分量和解，保留原基准 `end`。
 */
internal object HostSwipeRefreshOffsetPolicy {

    /** 保持原生拉动行程与相对内容顶边的停靠间距，将起止偏移整体下移 [shift] 像素。 */
    fun shiftedOffsets(start: Int, end: Int, shift: Int): Pair<Int, Int> =
        shiftedStart(start, shift) to shiftedEnd(start, end, shift)

    fun shiftedStart(start: Int, shift: Int): Int = start + shift

    fun shiftedEnd(start: Int, end: Int, shift: Int): Int =
        if (start < 0) end - abs(start) + shift else end + shift

    /** `setProgressViewOffset` 会把 `mUsingCustomStart` 置为 true；恢复时写回视觉等价的 custom 坐标。 */
    fun restoredOffsets(start: Int, end: Int): Pair<Int, Int> =
        if (start < 0) start to (end - abs(start)) else start to end

    /**
     * 和解当前实测 `(currentStart, currentEnd)` 与上次记录的基准/已写入值：
     * - 完全一致：沿用上次基准；
     * - 仅 `start` 被宿主覆写（如装扮重载仅重置 `mOriginalOffsetTop = -D`）：采纳新 `start` 并保留原基准 `end`；
     * - 仅 `end` 被宿主覆写（如 `setProgressViewEndTarget`）：保留原基准 `start` 并采纳新 `end`；
     * - 两者均被宿主覆写：采纳宿主新基准。
     */
    fun reconcileBase(
        current: Pair<Int, Int>,
        previousBase: Pair<Int, Int>,
        previousApplied: Pair<Int, Int>
    ): Pair<Int, Int> {
        val packed = reconcileBasePacked(
            curStart = current.first,
            curEnd = current.second,
            prevBaseStart = previousBase.first,
            prevBaseEnd = previousBase.second,
            prevAppliedStart = previousApplied.first,
            prevAppliedEnd = previousApplied.second
        )
        return HostRecyclerAccess.unpackProgressStart(packed) to HostRecyclerAccess.unpackProgressEnd(packed)
    }

    fun reconcileBasePacked(
        curStart: Int,
        curEnd: Int,
        prevBaseStart: Int,
        prevBaseEnd: Int,
        prevAppliedStart: Int,
        prevAppliedEnd: Int
    ): Long = when {
        curStart == prevAppliedStart && curEnd == prevAppliedEnd ->
            HostRecyclerAccess.packProgressOffsets(prevBaseStart, prevBaseEnd)
        curStart != prevAppliedStart && curEnd == prevAppliedEnd ->
            HostRecyclerAccess.packProgressOffsets(curStart, prevBaseEnd)
        curStart == prevAppliedStart && curEnd != prevAppliedEnd ->
            HostRecyclerAccess.packProgressOffsets(prevBaseStart, curEnd)
        else -> HostRecyclerAccess.packProgressOffsets(curStart, curEnd)
    }
}

/**
 * 弱引用跟踪各 `SwipeRefreshLayout` 实例的原始基准偏移与熔断计数。
 * Value 仅存整数，绝不反向持住 View。
 */
internal class HostSwipeRefreshOffsetTracker(
    private val churnLimit: Int = CHURN_LIMIT,
    private val churnWindowMs: Long = CHURN_WINDOW_MS
) {
    companion object {
        const val CHURN_LIMIT = 8
        const val CHURN_WINDOW_MS = 1000L

        /** 当前偏移已与目标完全一致，无需写入。 */
        const val ALIGN_ALREADY: Long = Long.MIN_VALUE

        /** 宿主在窗口内持续覆写同一目标偏移，已熔断放行。 */
        const val ALIGN_SUPPRESSED: Long = Long.MIN_VALUE + 1L
    }

    private class Entry(
        var baseStart: Int,
        var baseEnd: Int,
        var appliedStart: Int,
        var appliedEnd: Int,
        var churnWindowStartMs: Long = -1L,
        var churnCount: Int = 0,
        var suppressed: Boolean = false
    )

    private val entries = WeakHashMap<View, Entry>()

    /**
     * 规划下一次目标偏移（打包为 `Long`，热路径零分配）：
     * 返回 [ALIGN_ALREADY]、[ALIGN_SUPPRESSED] 或 `packProgressOffsets(targetStart, targetEnd)`。
     */
    fun planShiftPacked(view: View, curStart: Int, curEnd: Int, shift: Int, nowMs: Long = 0L): Long {
        val previous = entries[view]
        val basePacked = if (previous != null) {
            HostSwipeRefreshOffsetPolicy.reconcileBasePacked(
                curStart = curStart,
                curEnd = curEnd,
                prevBaseStart = previous.baseStart,
                prevBaseEnd = previous.baseEnd,
                prevAppliedStart = previous.appliedStart,
                prevAppliedEnd = previous.appliedEnd
            )
        } else {
            HostRecyclerAccess.packProgressOffsets(curStart, curEnd)
        }
        val baseStart = HostRecyclerAccess.unpackProgressStart(basePacked)
        val baseEnd = HostRecyclerAccess.unpackProgressEnd(basePacked)
        val targetStart = HostSwipeRefreshOffsetPolicy.shiftedStart(baseStart, shift)
        val targetEnd = HostSwipeRefreshOffsetPolicy.shiftedEnd(baseStart, baseEnd, shift)
        if (curStart == targetStart && curEnd == targetEnd) {
            if (previous == null) {
                entries[view] = Entry(baseStart, baseEnd, targetStart, targetEnd)
            } else {
                previous.baseStart = baseStart
                previous.baseEnd = baseEnd
                previous.appliedStart = targetStart
                previous.appliedEnd = targetEnd
            }
            return ALIGN_ALREADY
        }
        if (previous != null && previous.suppressed) {
            if (previous.appliedStart == targetStart && previous.appliedEnd == targetEnd &&
                (nowMs <= 0L || previous.churnWindowStartMs < 0L || nowMs - previous.churnWindowStartMs < churnWindowMs)
            ) {
                return ALIGN_SUPPRESSED
            }
            // 目标位移变化或冷却窗口已过：解除熔断，允许重新尝试对齐。
            previous.suppressed = false
            previous.churnCount = 0
            previous.churnWindowStartMs = -1L
        }
        return HostRecyclerAccess.packProgressOffsets(targetStart, targetEnd)
    }

    /** 仅在 `setProgressViewOffsetIfIdle` 实际写入成功后登记，防止刷新进行中误判已对齐。 */
    fun recordApplied(
        view: View,
        curStart: Int,
        curEnd: Int,
        targetStart: Int,
        targetEnd: Int,
        nowMs: Long = 0L
    ) {
        val previous = entries[view]
        val basePacked = if (previous != null) {
            HostSwipeRefreshOffsetPolicy.reconcileBasePacked(
                curStart = curStart,
                curEnd = curEnd,
                prevBaseStart = previous.baseStart,
                prevBaseEnd = previous.baseEnd,
                prevAppliedStart = previous.appliedStart,
                prevAppliedEnd = previous.appliedEnd
            )
        } else {
            HostRecyclerAccess.packProgressOffsets(curStart, curEnd)
        }
        val baseStart = HostRecyclerAccess.unpackProgressStart(basePacked)
        val baseEnd = HostRecyclerAccess.unpackProgressEnd(basePacked)
        if (previous == null) {
            entries[view] = Entry(baseStart, baseEnd, targetStart, targetEnd)
            return
        }
        val sameTargetRewrite = previous.appliedStart == targetStart && previous.appliedEnd == targetEnd
        previous.baseStart = baseStart
        previous.baseEnd = baseEnd
        previous.appliedStart = targetStart
        previous.appliedEnd = targetEnd
        if (nowMs > 0L) {
            if (sameTargetRewrite) {
                if (previous.churnWindowStartMs < 0L || nowMs - previous.churnWindowStartMs >= churnWindowMs) {
                    previous.churnWindowStartMs = nowMs
                    previous.churnCount = 1
                } else {
                    previous.churnCount++
                    if (previous.churnCount >= churnLimit) {
                        previous.suppressed = true
                    }
                }
            } else {
                previous.churnWindowStartMs = -1L
                previous.churnCount = 0
                previous.suppressed = false
            }
        }
    }
}

/**
 * 120Hz 预绘制热路径的零分配下拉刷新对齐守卫。
 *
 * - 首次发现、切页或顶栏高度变化时当帧立即对齐；
 * - 列表滚离顶部且已对齐时零反射、零时钟读取、零分配；
 * - 停在顶部时按 [driftCheckIntervalMs] 节流复核，捕获装扮重载与宿主异步覆写；
 * - 下拉刷新进行中被延后时按 [deferredRetryIntervalMs] 节流复试，刷新一结束立即补齐。
 */
internal class HostSwipeRefreshGuard(
    private val driftCheckIntervalMs: Long = DEFAULT_DRIFT_CHECK_INTERVAL_MS,
    private val deferredRetryIntervalMs: Long = DEFAULT_DEFERRED_RETRY_INTERVAL_MS,
    private val clock: () -> Long = SystemClock::uptimeMillis
) {
    companion object {
        const val DEFAULT_DRIFT_CHECK_INTERVAL_MS = 250L
        const val DEFAULT_DEFERRED_RETRY_INTERVAL_MS = 50L
    }

    private var alignedRef: WeakReference<View>? = null
    private var alignedShift: Int = Int.MIN_VALUE
    private var deferredRef: WeakReference<View>? = null
    private var lastCheckMs: Long = Long.MIN_VALUE

    fun clear() {
        alignedRef = null
        alignedShift = Int.MIN_VALUE
        deferredRef = null
        lastCheckMs = Long.MIN_VALUE
    }

    fun sync(
        refresh: View?,
        atTop: Boolean,
        shift: Int,
        align: (View, Int, Long) -> Boolean
    ): Boolean {
        if (refresh == null) return false
        val sameTarget = alignedRef?.get() === refresh && alignedShift == shift
        if (sameTarget && !atTop) return false
        val nowMs = clock()
        if (sameTarget && lastCheckMs != Long.MIN_VALUE && nowMs - lastCheckMs < driftCheckIntervalMs) {
            return false
        }
        if (!sameTarget && deferredRef?.get() === refresh &&
            lastCheckMs != Long.MIN_VALUE && nowMs - lastCheckMs < deferredRetryIntervalMs
        ) {
            return false
        }
        lastCheckMs = nowMs
        val ok = align(refresh, shift, nowMs)
        if (ok) {
            if (alignedRef?.get() !== refresh) alignedRef = WeakReference(refresh)
            alignedShift = shift
            deferredRef = null
        } else {
            if (deferredRef?.get() !== refresh) deferredRef = WeakReference(refresh)
            if (alignedRef?.get() === refresh) alignedShift = Int.MIN_VALUE
        }
        return ok
    }
}

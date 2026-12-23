// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.hostui.common

import android.view.View
import android.view.ViewGroup
import android.widget.AbsListView
import java.lang.ref.WeakReference

/**
 * 宿主列表首项顶部重锚守卫（经典首页与 khome 共享）。
 *
 * 9.21+ `WindowPaneStyleComponent` 在冷启动/获焦后异步覆写列表 `paddingTop = 5dp` 并布局卡片，
 * 模块恢复胶囊 `paddingTop` 后 `LinearLayoutManager` 可能因 `spaceChange < 0` 保留首项的旧 5dp 坐标。
 * 本守卫以弱引用持目标、严格受最大重试次数与用户滚动状态约束：
 * - 仅在顶部修复 `paddingTop` 或冷启动空列表首次观测时激活；
 * - 检测到用户滚动（`scrollState != 0`）、列表离窗或首项正常就位时立即释放；
 * - 预测性布局（`NO_POSITION`）或 `isLayoutRequested` 期间保持等待不提前消耗额度。
 */
internal class HostListTopAnchorGuard(
    private val maxAttempts: Int = DEFAULT_MAX_ATTEMPTS
) {
    private var targetRef: WeakReference<View>? = null
    private var remaining = 0

    val isArmed: Boolean get() = remaining > 0

    fun arm(list: View, attempts: Int = maxAttempts) {
        targetRef = WeakReference(list)
        remaining = attempts.coerceAtLeast(0)
    }

    fun armIfEmpty(list: View, attempts: Int = maxAttempts) {
        if ((list as? ViewGroup)?.childCount == 0 && HostRecyclerAccess.scrollStateOf(list) == 0) {
            arm(list, attempts)
        }
    }

    fun clear() {
        targetRef = null
        remaining = 0
    }

    /**
     * 在预绘制读取首项位置并按需执行有界重锚。返回 `true` 表示刚刚发起了 `anchorToTop`，
     * 调用方可据此取消错位单帧或标记布局变化。
     */
    fun step(list: View): Boolean {
        if (remaining <= 0) return false
        if (targetRef?.get() !== list || !list.isAttachedToWindow) {
            clear()
            return false
        }
        if (!list.isShown || list.isLayoutRequested) return false
        if (HostRecyclerAccess.scrollStateOf(list) != 0) {
            clear()
            return false
        }
        val childCount = (list as? ViewGroup)?.childCount ?: 0
        if (childCount == 0) return false
        val probe = probeFirstItemTop(list)
        if (probe == PROBE_PENDING) return false
        val hasFirstItem = probe != PROBE_ABSENT
        return applyDecision(
            hasFirstItem = hasFirstItem,
            firstItemDecoratedTop = probe,
            paddingTop = list.paddingTop,
            childCount = childCount
        ) { HostRecyclerAccess.anchorToTop(list) }
    }

    /**
     * 复用调用方同帧已读取的 `Edge`（避免重复遍历子项）。[edgeResolved] 为 `false` 时表示
     * 尚在预测性布局或列表未填充，继续等待而不消耗重试额度。
     */
    fun stepWithObservedEdge(
        list: View,
        edgeResolved: Boolean,
        hasFirstItem: Boolean,
        firstItemDecoratedTop: Int
    ): Boolean {
        if (remaining <= 0) return false
        if (targetRef?.get() !== list || !list.isAttachedToWindow) {
            clear()
            return false
        }
        if (!list.isShown || list.isLayoutRequested) return false
        if (HostRecyclerAccess.scrollStateOf(list) != 0) {
            clear()
            return false
        }
        if (!edgeResolved) return false
        val childCount = (list as? ViewGroup)?.childCount ?: 0
        return applyDecision(
            hasFirstItem = hasFirstItem,
            firstItemDecoratedTop = firstItemDecoratedTop,
            paddingTop = list.paddingTop,
            childCount = childCount
        ) { HostRecyclerAccess.anchorToTop(list) }
    }

    internal fun applyDecision(
        hasFirstItem: Boolean,
        firstItemDecoratedTop: Int,
        paddingTop: Int,
        childCount: Int,
        onAnchor: () -> Unit
    ): Boolean {
        if (remaining <= 0) return false
        if (isFirstItemTrappedUnderPadding(hasFirstItem, firstItemDecoratedTop, paddingTop)) {
            remaining--
            onAnchor()
            return true
        }
        if (hasFirstItem || childCount > 0) {
            clear()
        }
        return false
    }

    private fun probeFirstItemTop(list: View): Int {
        if (list is AbsListView) {
            if (list.childCount == 0) return PROBE_PENDING
            return if (list.firstVisiblePosition == 0) list.getChildAt(0).top else PROBE_ABSENT
        }
        val group = list as? ViewGroup ?: return PROBE_ABSENT
        if (group.childCount == 0) return PROBE_PENDING
        val manager = HostRecyclerAccess.layoutManagerOf(list) ?: return PROBE_PENDING
        val methods = HostRecyclerAccess.layoutManagerMethodsOf(manager.javaClass)
        val position = methods.getPosition ?: return PROBE_PENDING
        val decoratedTop = methods.getDecoratedTop ?: return PROBE_PENDING
        var pendingLayout = false
        for (i in 0 until group.childCount) {
            val child = group.getChildAt(i)
            val index = try {
                position.invoke(manager, child) as? Int ?: return PROBE_PENDING
            } catch (_: Throwable) {
                return PROBE_PENDING
            }
            if (index < 0) pendingLayout = true
            if (index != 0) continue
            return try {
                decoratedTop.invoke(manager, child) as? Int ?: PROBE_PENDING
            } catch (_: Throwable) {
                PROBE_PENDING
            }
        }
        return if (pendingLayout) PROBE_PENDING else PROBE_ABSENT
    }

    companion object {
        const val DEFAULT_MAX_ATTEMPTS = 2
        private const val PROBE_PENDING = Int.MIN_VALUE
        private const val PROBE_ABSENT = Int.MIN_VALUE + 1

        /**
         * 判断首项是否被困在顶部内边距之下（例如宿主 `WindowPaneStyleComponent` 先将列表布局在 5dp，
         * 随后 paddingTop 恢复为胶囊高度但 `LinearLayoutManager` 因 `spaceChange < 0` 保留了旧锚点）。
         */
        fun isFirstItemTrappedUnderPadding(
            hasFirstItem: Boolean,
            firstItemDecoratedTop: Int,
            paddingTop: Int
        ): Boolean = hasFirstItem && paddingTop > 0 && firstItemDecoratedTop in 0 until paddingTop
    }
}

/**
 * 预绘制取消帧（`OnPreDrawListener` 返回 `false`）熔断器，与 `HostKhomeFloatPolicy` 同口径。
 *
 * 防止未来宿主版本在 `onLayout` 同步覆盖 `paddingTop` 时引发每帧取消绘制导致的界面冻结/黑屏：
 * 同一目标在 [windowMs] 内触发修复超过 [limit] 次后进入冷却放行绘制，直到冷却结束、切换列表或目标内边距变化。
 */
internal class HostPreDrawCancelGuard(
    private val limit: Int = DEFAULT_LIMIT,
    private val windowMs: Long = DEFAULT_WINDOW_MS
) {
    enum class Decision { ALLOW_CANCEL, TRIPPED_NOW, SUPPRESSED }

    private var lastTargetHash = 0
    private var lastExpectedPadding = Int.MIN_VALUE
    private var windowStartMs = 0L
    private var count = 0
    private var suppressedUntilMs = 0L

    fun isSuppressed(nowMs: Long, targetHash: Int, expectedPadding: Int): Boolean {
        if (targetHash != lastTargetHash || expectedPadding != lastExpectedPadding) {
            reset(targetHash, expectedPadding)
            return false
        }
        if (suppressedUntilMs == 0L) return false
        if (nowMs >= suppressedUntilMs) {
            suppressedUntilMs = 0L
            windowStartMs = 0L
            count = 0
            return false
        }
        return true
    }

    fun record(nowMs: Long, targetHash: Int, expectedPadding: Int): Decision {
        if (targetHash != lastTargetHash || expectedPadding != lastExpectedPadding) {
            reset(targetHash, expectedPadding)
        }
        if (suppressedUntilMs != 0L) {
            if (nowMs < suppressedUntilMs) return Decision.SUPPRESSED
            suppressedUntilMs = 0L
            windowStartMs = 0L
            count = 0
        }
        if (windowStartMs == 0L || nowMs - windowStartMs > windowMs) {
            windowStartMs = nowMs
            count = 0
        }
        count++
        if (count > limit) {
            suppressedUntilMs = nowMs + windowMs
            return Decision.TRIPPED_NOW
        }
        return Decision.ALLOW_CANCEL
    }

    fun reset(targetHash: Int = 0, expectedPadding: Int = Int.MIN_VALUE) {
        lastTargetHash = targetHash
        lastExpectedPadding = expectedPadding
        windowStartMs = 0L
        count = 0
        suppressedUntilMs = 0L
    }

    companion object {
        const val DEFAULT_LIMIT = 8
        const val DEFAULT_WINDOW_MS = 1000L
    }
}

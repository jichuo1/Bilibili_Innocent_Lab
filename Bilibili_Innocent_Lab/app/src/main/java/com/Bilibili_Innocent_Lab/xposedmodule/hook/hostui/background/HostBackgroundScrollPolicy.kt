// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.Bilibili_Innocent_Lab.xposedmodule.hook.hostui.background

/**
 * 宿主自定义背景页面的滚动与布局发现纯策略（归属 `hook/hostui/background/`，不耦合可移除的
 * 宿主运行时优化包，亦不受无关特性开关影响）。
 */
internal object HostBackgroundScrollPolicy {
    /** 活跃滚动判定窗口（最近 350ms 内发生过列表滚动）。 */
    const val ACTIVE_SCROLL_WINDOW_MS = 350L

    /** 整页（NATIVE/COMMENT/OPUS/PAGE/COMPOSE）在活跃滚动期合并 `onGlobalLayout -> discover` 的间隔。 */
    const val PAGE_DISCOVER_SCROLL_THROTTLE_MS = 300L

    /** 整页在非滚动期合并连续 `onGlobalLayout` 突发的间隔。 */
    const val PAGE_DISCOVER_IDLE_THROTTLE_MS = 60L

    /** 向下滚动后跳过 `isAtTop` 的默认窗口；若首子项几何或数量变化则立即突破窗口复核。 */
    const val LIST_SCROLL_DOWN_TOP_SKIP_MS = 200L

    /**
     * 计算本次 `onGlobalLayout` 触发的 `discover()` 仍需等待的剩余毫秒数；`0L` 表示立即执行。
     * 结构性脏标记（首次启动、新页 attach、窗口尺寸变化）和浅层 `FEED`/`LIVE` 页始终立即执行。
     */
    fun remainingDiscoverDelayMs(
        wholePage: Boolean,
        structuralDirty: Boolean,
        prepared: Boolean,
        lastDiscoverUptimeMs: Long,
        lastScrollUptimeMs: Long,
        nowUptimeMs: Long
    ): Long {
        if (!wholePage || structuralDirty || !prepared) return 0L
        if (lastDiscoverUptimeMs <= 0L || nowUptimeMs < lastDiscoverUptimeMs) return 0L
        val scrolling = lastScrollUptimeMs > 0L &&
            nowUptimeMs >= lastScrollUptimeMs &&
            nowUptimeMs - lastScrollUptimeMs < ACTIVE_SCROLL_WINDOW_MS
        val minInterval = if (scrolling) PAGE_DISCOVER_SCROLL_THROTTLE_MS else PAGE_DISCOVER_IDLE_THROTTLE_MS
        val elapsed = nowUptimeMs - lastDiscoverUptimeMs
        return if (elapsed < minInterval) minInterval - elapsed else 0L
    }

    fun shouldThrottlePageDiscover(
        wholePage: Boolean,
        structuralDirty: Boolean,
        prepared: Boolean,
        lastDiscoverUptimeMs: Long,
        lastScrollUptimeMs: Long,
        nowUptimeMs: Long
    ): Boolean = remainingDiscoverDelayMs(
        wholePage = wholePage,
        structuralDirty = structuralDirty,
        prepared = prepared,
        lastDiscoverUptimeMs = lastDiscoverUptimeMs,
        lastScrollUptimeMs = lastScrollUptimeMs,
        nowUptimeMs = nowUptimeMs
    ) > 0L

    /**
     * 列表顶部回零检查门控（纯值状态，无 View 强引用）：
     * 1. 偏移为 0 或空列表无需回零；
     * 2. 程序化 `scrollToPosition(0)` / `notifyDataSetChanged()` 即使未触发 `dy < 0`，
     *    只要 `(childCount, firstChildTop, firstChildIdentity)` 改变即突破 200ms 跳过窗口立即复核；
     * 3. 列表静止在中部（几何快照与上次 `isAtTop == false` 时完全一致）时短路跳过，
     *    消除超过 200ms 后每帧持续调用 `isAtTop` 的稳态浪费。
     */
    class ListTopCheckGate {
        private var lastCheckedOffset = 0L
        private var lastCheckedChildCount = -1
        private var lastCheckedFirstChildTop = Int.MIN_VALUE
        private var lastCheckedFirstChildIdentity = 0
        private var hasSnapshot = false

        fun shouldCheck(
            offset: Long,
            mayBeAtTop: Boolean,
            lastScrollDownUptimeMs: Long,
            nowUptimeMs: Long,
            childCount: Int,
            firstChildTop: Int,
            firstChildIdentity: Int
        ): Boolean {
            if (offset == 0L || childCount <= 0) {
                reset()
                return false
            }
            val geometryChanged = !hasSnapshot ||
                childCount != lastCheckedChildCount ||
                firstChildTop != lastCheckedFirstChildTop ||
                firstChildIdentity != lastCheckedFirstChildIdentity
            val offsetChanged = !hasSnapshot || offset != lastCheckedOffset

            if (!geometryChanged && !offsetChanged) {
                return false
            }
            if (!mayBeAtTop && !geometryChanged) {
                if (lastScrollDownUptimeMs > 0L &&
                    nowUptimeMs >= lastScrollDownUptimeMs &&
                    nowUptimeMs - lastScrollDownUptimeMs < LIST_SCROLL_DOWN_TOP_SKIP_MS
                ) {
                    return false
                }
            }
            return true
        }

        fun recordNotAtTop(
            offset: Long,
            childCount: Int,
            firstChildTop: Int,
            firstChildIdentity: Int
        ) {
            lastCheckedOffset = offset
            lastCheckedChildCount = childCount
            lastCheckedFirstChildTop = firstChildTop
            lastCheckedFirstChildIdentity = firstChildIdentity
            hasSnapshot = true
        }

        fun reset() {
            lastCheckedOffset = 0L
            lastCheckedChildCount = -1
            lastCheckedFirstChildTop = Int.MIN_VALUE
            lastCheckedFirstChildIdentity = 0
            hasSnapshot = false
        }
    }
}

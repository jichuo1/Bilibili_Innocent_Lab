// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.Bilibili_Innocent_Lab.xposedmodule.hook.hostui.common

/**
 * 宿主运行时性能优化（零画质/零功能损失）纯策略边界。
 *
 * 覆盖四类已通过实机 `simpleperf` 证实的热点：
 * 1. 宿主 `BLog`/`KLog` 低级别（VERBOSE/DEBUG/INFO）日志短路，保留 WARN/ERROR/ASSERT；
 * 2. Fresco `DiskStorageCache` 磁盘缓存驱逐防抖与 75% 滞回，消除滚动期 `sdcardfs` 全目录三连遍历；
 * 3. `HostBackgroundPages` 整页 `onGlobalLayout -> discover` 在活跃滚动期的节流合并；
 * 4. 列表向下滚动期跳过无意义的 `isAtTop`（`RecyclerView.computeVerticalScrollOffset`）。
 */
internal object HostRuntimeOptimizationPolicy {
    /** Android `Log.WARN = 5`：仅放行 WARN / ERROR / ASSERT，短路 VERBOSE(2) / DEBUG(3) / INFO(4)。 */
    const val BLOG_MIN_ALLOWED_LEVEL = 5

    /** Fresco 磁盘驱逐最短冷却间隔（60s），避免连续滚动期反复全量扫描 `sdcardfs`。 */
    const val FRESCO_EVICT_COOLDOWN_MS = 60_000L

    /** Fresco 冷却期内允许的软突发余量（+20%），超过则立即执行驱逐防止磁盘膨胀。 */
    const val FRESCO_BURST_HEADROOM_NUMERATOR = 6L
    const val FRESCO_BURST_HEADROOM_DENOMINATOR = 5L

    /** Fresco 驱逐目标水位（75%），相对官方 90% 降低约 2.5 倍驱逐频率且仍保留 75% 热缓存。 */
    const val FRESCO_EVICT_TARGET_NUMERATOR = 3L
    const val FRESCO_EVICT_TARGET_DENOMINATOR = 4L

    /** `DefaultDiskStorage.purgeUnexpectedResources` 冷却间隔（5 分钟）。 */
    const val FRESCO_PURGE_COOLDOWN_MS = 300_000L

    /** 未超限时跳过重复 `updateFileCacheSizeLimit` 锁/StatFs 检查的窗口（10s）。 */
    const val FRESCO_SIZE_LIMIT_SYNC_COOLDOWN_MS = 10_000L

    /** 活跃滚动判定窗口（最近 350ms 内发生过列表滚动）。 */
    const val ACTIVE_SCROLL_WINDOW_MS = 350L

    /** 整页（NATIVE/DYNAMIC 等）在活跃滚动期合并 `onGlobalLayout -> discover` 的间隔。 */
    const val PAGE_DISCOVER_SCROLL_THROTTLE_MS = 300L

    /** 整页在非滚动期合并连续 `onGlobalLayout` 突发的间隔。 */
    const val PAGE_DISCOVER_IDLE_THROTTLE_MS = 60L

    /** 向下滚动后跳过 `isAtTop` 检查的窗口（避免逐帧调用 `computeVerticalScrollOffset`）。 */
    const val LIST_SCROLL_DOWN_TOP_SKIP_MS = 200L

    fun shouldSuppressBLogLevel(level: Int): Boolean = level < BLOG_MIN_ALLOWED_LEVEL

    fun shouldDeferFrescoEviction(
        cacheSize: Long,
        cacheLimit: Long,
        lastEvictUptimeMs: Long,
        nowUptimeMs: Long
    ): Boolean {
        if (cacheLimit <= 0L || cacheSize <= cacheLimit) return false
        if (lastEvictUptimeMs <= 0L || nowUptimeMs < lastEvictUptimeMs) return false
        if (nowUptimeMs - lastEvictUptimeMs >= FRESCO_EVICT_COOLDOWN_MS) return false
        val burstCeiling = cacheLimit + (cacheLimit / FRESCO_BURST_HEADROOM_DENOMINATOR)
        return cacheSize < burstCeiling
    }

    fun computeFrescoTargetSize(cacheLimit: Long, minLimit: Long): Long {
        if (cacheLimit <= 0L) return 0L
        val target = (cacheLimit * FRESCO_EVICT_TARGET_NUMERATOR) / FRESCO_EVICT_TARGET_DENOMINATOR
        val clampedMin = minLimit.coerceIn(0L, cacheLimit)
        return maxOf(clampedMin, target)
    }

    fun shouldSkipFrescoPurge(lastPurgeUptimeMs: Long, nowUptimeMs: Long): Boolean {
        if (lastPurgeUptimeMs <= 0L || nowUptimeMs < lastPurgeUptimeMs) return false
        return nowUptimeMs - lastPurgeUptimeMs < FRESCO_PURGE_COOLDOWN_MS
    }

    fun shouldSkipFrescoSizeLimitSync(lastCheckUptimeMs: Long, nowUptimeMs: Long): Boolean {
        if (lastCheckUptimeMs <= 0L || nowUptimeMs < lastCheckUptimeMs) return false
        return nowUptimeMs - lastCheckUptimeMs < FRESCO_SIZE_LIMIT_SYNC_COOLDOWN_MS
    }

    /**
     * 判断 `HostBackgroundPages.Page` 是否应推迟本次由 `onGlobalLayout` 触发的 `discover()`。
     *
     * 结构性脏标记（首次启动、新页 attach、窗口尺寸变化）始终立即执行，绝不推迟；
     * 浅层 `FEED`/`LIVE` 列表页也不推迟，仅对整页容器在高频布局变化期间合并遍历。
     */
    fun shouldThrottlePageDiscover(
        wholePage: Boolean,
        structuralDirty: Boolean,
        prepared: Boolean,
        lastDiscoverUptimeMs: Long,
        lastScrollUptimeMs: Long,
        nowUptimeMs: Long
    ): Boolean {
        if (!wholePage || structuralDirty || !prepared) return false
        if (lastDiscoverUptimeMs <= 0L || nowUptimeMs < lastDiscoverUptimeMs) return false
        val scrolling = lastScrollUptimeMs > 0L &&
            nowUptimeMs >= lastScrollUptimeMs &&
            nowUptimeMs - lastScrollUptimeMs < ACTIVE_SCROLL_WINDOW_MS
        val minInterval = if (scrolling) PAGE_DISCOVER_SCROLL_THROTTLE_MS else PAGE_DISCOVER_IDLE_THROTTLE_MS
        return nowUptimeMs - lastDiscoverUptimeMs < minInterval
    }

    /**
     * 判断当前帧是否需要调用 `HostBackgroundListPosition.isAtTop(list)`。
     *
     * 列表刚经历向下滚动（`dy > 0`）时不可能回到顶部；在 `200ms` 窗口内跳过昂贵的
     * `RecyclerView.computeVerticalScrollOffset()`，向上滚动或滚动停稳后立即恢复校验。
     */
    fun shouldCheckListAtTop(
        offset: Long,
        mayBeAtTop: Boolean,
        lastScrollDownUptimeMs: Long,
        nowUptimeMs: Long
    ): Boolean {
        if (offset == 0L) return false
        if (mayBeAtTop) return true
        if (lastScrollDownUptimeMs <= 0L || nowUptimeMs < lastScrollDownUptimeMs) return true
        return nowUptimeMs - lastScrollDownUptimeMs >= LIST_SCROLL_DOWN_TOP_SKIP_MS
    }
}

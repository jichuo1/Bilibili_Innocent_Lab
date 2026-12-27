// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.hostperf

/**
 * 宿主运行时精简优化（`host_perf_runtime_trim`）纯策略边界（无 Android 强耦合，支持 JVM 完整单测）。
 *
 * 仅覆盖经零信任复审确认低风险、零功能损坏的 6 项运行时精简能力：
 * 1. `LogSetting` 优先级阈值钳制（`VERBOSE/DEBUG/INFO` 抬升至 `WARN`，保留更严阈值与非标准自定义编码）；
 * 2. Fresco `DiskStorageCache` 磁盘驱逐 75% 滞回与防抖（低存储降级模式下自动退出防抖，保障存储空间收缩）；
 * 3. `Neurons` 安全技术遥测白名单（仅限 `trackImage`、`trackNet`、`reportIjk`）；
 * 4. `NativeAvifDecoder` / `OriginAvifDecoder` 静态图 `dav1d` 线程上限治理。
 */
internal object HostRuntimeTrimPolicy {
    /** Android `Log.VERBOSE = 2` .. `Log.ASSERT = 7` 标准级别范围。 */
    const val BLOG_MIN_STANDARD_LEVEL = 2
    const val BLOG_MIN_ALLOWED_LEVEL = 5
    const val BLOG_MAX_STANDARD_LEVEL = 7

    /** Fresco 磁盘驱逐最短冷却间隔（60s），避免连续滚动期反复全量扫描 `sdcardfs`。 */
    const val FRESCO_EVICT_COOLDOWN_MS = 60_000L

    /** Fresco 冷却期内允许的软突发余量（+20%），超过则立即执行驱逐防止磁盘膨胀。 */
    const val FRESCO_BURST_HEADROOM_NUMERATOR = 6L
    const val FRESCO_BURST_HEADROOM_DENOMINATOR = 5L

    /** Fresco 驱逐目标水位（75%），相对官方 90% 降低约 2.5 倍驱逐频次且仍保留 75% 热缓存。 */
    const val FRESCO_EVICT_TARGET_NUMERATOR = 3L
    const val FRESCO_EVICT_TARGET_DENOMINATOR = 4L

    /** `DefaultDiskStorage.purgeUnexpectedResources` 冷却间隔（5 分钟）。 */
    const val FRESCO_PURGE_COOLDOWN_MS = 300_000L

    /** 未超限时跳过重复 `updateFileCacheSizeLimit` 检查的窗口（10s）。 */
    const val FRESCO_SIZE_LIMIT_SYNC_COOLDOWN_MS = 10_000L

    /**
     * AVIF 静态图单线程解码像素面积上限（`1024 × 1024 = 1,048,576` 像素）。
     *
     * 常规封面、头像、表情与列表缩略图已在多线程池并行解码，传 `maxThreads = 1`
     * 可使 `dav1d_open` 零 `dav1d-worker` 线程创建，直接原地同步解码，像素逐位一致。
     */
    const val AVIF_SINGLE_THREAD_MAX_PIXELS = 1_048_576L

    /** 超大 AVIF 原图（`> 1MP`）的线程数上限，防止并发解码时过度订阅 CPU 核心。 */
    const val AVIF_LARGE_IMAGE_MAX_THREADS = 2

    /**
     * `Neurons` 安全技术遥测方法白名单（单一真源）。
     *
     * 仅收敛至图片/网络/播放器技术监控入口，严禁拦截通用埋点或业务/风控上报。
     */
    val NEURON_SAFE_TELEMETRY_METHODS: Set<String> = setOf(
        "trackImage",
        "trackNet",
        "reportIjk"
    )

    fun isSafeNeuronTelemetryMethod(name: String): Boolean = name in NEURON_SAFE_TELEMETRY_METHODS

    /**
     * 将标准 Android `Log` 级别（`VERBOSE=2..ASSERT=7`）钳制到不低于 `WARN(5)`。
     *
     * 保留已更严格阈值（`WARN`/`ERROR`/`ASSERT`/`Int.MAX_VALUE`）；对落在标准区间外的
     * 非 Android 自定义级别编码（如 `< 2` 或 `8..Int.MAX_VALUE-1`）原样透传，避免跨版本误吞错误日志。
     */
    fun clampBLogPriority(priority: Int): Int {
        if (priority in BLOG_MIN_STANDARD_LEVEL until BLOG_MIN_ALLOWED_LEVEL) {
            return BLOG_MIN_ALLOWED_LEVEL
        }
        return priority
    }

    /**
     * 判断 Fresco 磁盘缓存当前是否已处于低存储降级水位（`cacheLimit < defaultLimit`）。
     * 低存储模式下严禁推迟驱逐、跳过容量同步或冷却孤儿清理。
     */
    fun isLowDiskSpaceMode(cacheLimit: Long, defaultLimit: Long): Boolean =
        defaultLimit > 0L && cacheLimit > 0L && cacheLimit < defaultLimit

    fun shouldDeferFrescoEviction(
        cacheSize: Long,
        cacheLimit: Long,
        lastEvictUptimeMs: Long,
        nowUptimeMs: Long,
        lowDiskSpace: Boolean = false
    ): Boolean {
        if (lowDiskSpace) return false
        if (cacheLimit <= 0L || cacheSize <= cacheLimit) return false
        if (lastEvictUptimeMs <= 0L || nowUptimeMs < lastEvictUptimeMs) return false
        if (nowUptimeMs - lastEvictUptimeMs >= FRESCO_EVICT_COOLDOWN_MS) return false
        val headroom = cacheLimit / FRESCO_BURST_HEADROOM_DENOMINATOR
        val burstCeiling = if (cacheLimit > Long.MAX_VALUE - headroom) {
            Long.MAX_VALUE
        } else {
            cacheLimit + headroom
        }
        return cacheSize < burstCeiling
    }

    fun computeFrescoTargetSize(cacheLimit: Long, minLimit: Long): Long {
        if (cacheLimit <= 0L) return 0L
        val q = cacheLimit / FRESCO_EVICT_TARGET_DENOMINATOR
        val r = cacheLimit % FRESCO_EVICT_TARGET_DENOMINATOR
        val target = q * FRESCO_EVICT_TARGET_NUMERATOR +
            (r * FRESCO_EVICT_TARGET_NUMERATOR) / FRESCO_EVICT_TARGET_DENOMINATOR
        val clampedMin = minLimit.coerceIn(0L, cacheLimit)
        return maxOf(clampedMin, target)
    }

    fun shouldSkipFrescoPurge(
        lastPurgeUptimeMs: Long,
        nowUptimeMs: Long,
        lowDiskSpace: Boolean = false
    ): Boolean {
        if (lowDiskSpace) return false
        if (lastPurgeUptimeMs <= 0L || nowUptimeMs < lastPurgeUptimeMs) return false
        return nowUptimeMs - lastPurgeUptimeMs < FRESCO_PURGE_COOLDOWN_MS
    }

    fun shouldSkipFrescoSizeLimitSync(
        lastCheckUptimeMs: Long,
        nowUptimeMs: Long,
        lowDiskSpace: Boolean = false
    ): Boolean {
        if (lowDiskSpace) return false
        if (lastCheckUptimeMs <= 0L || nowUptimeMs < lastCheckUptimeMs) return false
        return nowUptimeMs - lastCheckUptimeMs < FRESCO_SIZE_LIMIT_SYNC_COOLDOWN_MS
    }

    /**
     * 计算 AVIF 静态图单次解码的 `dav1d` 线程数上限。
     *
     * - `requestedThreads <= 1` 保持原值（不放大，也不改写非正异常/auto 入参）；
     * - `width * height <= 1,048,576`（常规封面/头像/表情）钳制为 `1`（零 `dav1d-worker` 线程创建/销毁）；
     * - 超大图（`> 1MP`）或尺寸未就绪时钳制为 `min(requestedThreads, 2)`。
     */
    fun resolveAvifDecodeMaxThreads(width: Int, height: Int, requestedThreads: Int): Int {
        if (requestedThreads <= 1) return requestedThreads
        if (width <= 0 || height <= 0) return minOf(requestedThreads, AVIF_LARGE_IMAGE_MAX_THREADS)
        val pixels = width.toLong() * height.toLong()
        return if (pixels <= AVIF_SINGLE_THREAD_MAX_PIXELS) {
            1
        } else {
            minOf(requestedThreads, AVIF_LARGE_IMAGE_MAX_THREADS)
        }
    }
}

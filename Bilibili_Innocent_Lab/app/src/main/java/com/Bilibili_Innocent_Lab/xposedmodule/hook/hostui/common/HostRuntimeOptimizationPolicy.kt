// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.Bilibili_Innocent_Lab.xposedmodule.hook.hostui.common

import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * 宿主运行时性能优化（零画质/零功能损失）纯策略边界。
 *
 * 覆盖八类已通过实机 `simpleperf` 证实的热点：
 * 1. 宿主 `BLog`/`KLog` 低级别（VERBOSE/DEBUG/INFO）日志短路，保留 WARN/ERROR/ASSERT；
 * 2. Fresco `DiskStorageCache` 磁盘缓存驱逐防抖与 75% 滞回，消除滚动期 `sdcardfs` 全目录三连遍历；
 * 3. `HostBackgroundPages` 整页 `onGlobalLayout -> discover` 在活跃滚动期的节流合并；
 * 4. 列表向下滚动期跳过无意义的 `isAtTop`（`RecyclerView.computeVerticalScrollOffset`）；
 * 5. 首页信息流内联播放参数 `Uri.getQueryParameter` 零 JNI 纯 UTF-8 快速解码，消除 `UriCodec` 逐字符 ICU JNI 开销；
 * 6. 宿主 `BLConfig` / `GDynamicConfig` / `OverrideFF` / `OverrideConfig` / `DDContainer`（`kntr.base.dd`）无锁短 TTL 缓存，
 *    消除 `ConfigManager.getAb/getConfig` 全局 `synchronized` 锁、`OverrideFF` 双重线程名/日志拼装，
 *    以及 `DecisionCenter` 因非可观测属性（如 `buvid`）未命中内部缓存导致的重复规则树求值与 OpenSSL MD5 JNI；
 * 7. 宿主 `OkHttpReporter` 与 `Neuron` 纯技术遥测治理及 `EventFilterInterceptor` 零行为改动快速路径，
 *    消除网络/图片 APM 遥测、技术埋点（`002312`/`002980`）的序列化/IPC/上报开销，并消除空调试白名单时每条埋点空跑 `BuildersKt.runBlocking` 查 `buvid` 的浪费；
 * 8. 宿主 AVIF 静态图解码线程数上限治理（`NativeAvifDecoder.decode` / `OriginAvifDecoder.decode`），
 *    消除 `Fresco#Decode` 与 KMP `DefaultDispatcher` 并发池对每张小图传入 `availableProcessors()` 导致的 `dav1d-worker` 短命线程风暴。
 */
internal object HostRuntimeOptimizationPolicy {
    /**
     * 快速查询参数解码失败/不适用时的回退哨兵（调用方使用 `===` 身份比较，零包装对象分配）。
     * 遇到非法 `%` 转义、非合法 UTF-8 字节序列或非简单 ASCII key 时返回该哨兵，交回宿主原生 `Uri.getQueryParameter`。
     */
    val QUERY_DECODE_FALLBACK = String(charArrayOf('\u0000', 'F', 'A', 'L', 'L', 'B', 'A', 'C', 'K'))

    /** `player_preload` 解码结果 LRU 缓存条目上限（仅缓存长查询串，控制内存上限 < 512 KB）。 */
    const val INLINE_PRELOAD_CACHE_MAX_ENTRIES = 32

    /** 仅当 `encodedQuery` 长度达到该阈值才进入 `player_preload` 解码缓存。 */
    const val INLINE_PRELOAD_CACHE_MIN_QUERY_LEN = 256

    /** 单条 `player_preload` 解码值超过该长度时不写入缓存，防止极端大串常驻内存。 */
    const val INLINE_PRELOAD_CACHE_MAX_VALUE_LEN = 65_536

    const val PLAYER_PRELOAD_QUERY_KEY = "player_preload"

    /** `ConfigManager.getAb/getConfig` 返回的稳定 `Contract` 引用缓存窗口（30s，切环境/清理时即时失效）。 */
    const val CONFIG_CONTRACT_CACHE_TTL_MS = 30_000L

    /** `OverrideFF` / `DDContainer.get` 短 TTL 缓存窗口（10s，配置/属性/环境更新时即时失效）。 */
    const val DD_VALUE_CACHE_TTL_MS = 10_000L

    /** 单张无锁缓存表的最大条目数，超过后整体清空防止极端场景内存增长。 */
    const val DD_VALUE_CACHE_MAX_ENTRIES = 1024

    /** `DecisionCenter` 增量键更新超过该阈值时直接全表清空，避免逐键遍历开销。 */
    const val DD_KEY_INVALIDATION_FULL_CLEAR_THRESHOLD = 64

    /** `EventFilterInterceptor` 调试白名单与采样配置快照 TTL（10s）。 */
    const val NEURON_FILTER_SNAPSHOT_TTL_MS = 10_000L

    /** `Neuron` 技术埋点 `trackT` 专用 `logId`（对应 `EventFilterInterceptor` 的 `trackt rate` 采样规则）。 */
    const val NEURON_TRACK_T_LOG_ID = "002312"

    /** 缓存未命中哨兵（调用方用 `===` 区分“未命中”与“合法缓存了 null 值”）。 */
    val CACHE_MISS = Any()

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

    /**
     * AVIF 静态图单线程解码像素面积上限（`1024 × 1024 = 1,048,576` 像素）。
     *
     * 常规封面、头像、表情与列表缩略图已在 `Fresco#Decode` / `DefaultDispatcher` 多线程池并行解码，
     * 传 `maxThreads = 1` 可使 `dav1d_open` 零 `dav1d-worker` 线程创建，直接原地同步解码，像素结果逐位一致。
     */
    const val AVIF_SINGLE_THREAD_MAX_PIXELS = 1_048_576L

    /** 超大 AVIF 原图（`> 1MP`）的线程数上限，防止并发解码时过度订阅 CPU 核心。 */
    const val AVIF_LARGE_IMAGE_MAX_THREADS = 2

    fun shouldSuppressBLogLevel(level: Int): Boolean = level < BLOG_MIN_ALLOWED_LEVEL

    /** 将 `LogSetting` / `NativeLogger` 的日志优先级阈值抬高到不低于 `WARN`（保留更严格阈值）。 */
    fun clampBLogPriority(priority: Int): Int = maxOf(priority, BLOG_MIN_ALLOWED_LEVEL)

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

    /**
     * 在 `PlayerParamsBuilderKt.addBasicPlayerParams` 作用域之外，也对高开销的 `player_preload`
     * 参数（包含 10–30 KB 百分号编码 JSON）启用零 JNI 快速解码。
     */
    fun shouldFastDecodeQueryKey(key: String): Boolean = key == PLAYER_PRELOAD_QUERY_KEY

    /**
     * 等价实现 AOSP `android.net.Uri.getQueryParameter(key)`，避免 `UriCodec.appendDecoded`
     * 在 JSON 百分号编码（`%22`、`%3A`、`%2C` 等）上反复触发 `CharsetDecoderICU` -> `NativeConverter_decode` JNI。
     *
     * 返回值约定：
     * - `null`：未找到 `key`；
     * - `=== QUERY_DECODE_FALLBACK`：输入超出快路径安全边界（复杂 key 或畸形 `%`/UTF-8），调用方应回退原生实现；
     * - 其他 `String`：与原生 `Uri.getQueryParameter(key)` 逐字符等价的解码结果。
     */
    fun extractQueryParameterFast(encodedQuery: String, key: String): String? {
        if (!isSimpleUnreservedAsciiKey(key)) return QUERY_DECODE_FALLBACK
        val length = encodedQuery.length
        val keyLen = key.length
        var start = 0
        while (true) {
            val nextAmpersand = encodedQuery.indexOf('&', start)
            val end = if (nextAmpersand != -1) nextAmpersand else length
            val eq = encodedQuery.indexOf('=', start)
            val separator = if (eq == -1 || eq > end) end else eq
            if (separator - start == keyLen && encodedQuery.regionMatches(start, key, 0, keyLen)) {
                if (separator == end) return ""
                return decodeQueryValueUtf8Fast(encodedQuery, separator + 1, end)
            }
            if (nextAmpersand != -1) {
                start = nextAmpersand + 1
            } else {
                break
            }
        }
        return null
    }

    internal fun decodeQueryValueUtf8Fast(source: String, start: Int, end: Int): String {
        if (start >= end) return ""
        var firstSpecial = -1
        for (idx in start until end) {
            val ch = source[idx]
            if (ch == '%' || ch == '+') {
                firstSpecial = idx
                break
            }
        }
        if (firstSpecial == -1) return source.substring(start, end)

        val out = CharArray(end - start)
        var outLen = firstSpecial - start
        if (outLen > 0) {
            source.toCharArray(out, 0, start, firstSpecial)
        }

        var i = firstSpecial
        while (i < end) {
            val ch = source[i]
            if (ch == '+') {
                out[outLen++] = ' '
                i++
                continue
            }
            if (ch != '%') {
                out[outLen++] = ch
                i++
                continue
            }
            val b0 = decodePercentByte(source, i, end)
            if (b0 < 0) return QUERY_DECODE_FALLBACK
            when {
                b0 < 0x80 -> {
                    out[outLen++] = b0.toChar()
                    i += 3
                }
                (b0 and 0xE0) == 0xC0 -> {
                    if (b0 < 0xC2) return QUERY_DECODE_FALLBACK
                    val b1 = decodePercentByte(source, i + 3, end)
                    if (b1 < 0 || (b1 and 0xC0) != 0x80) return QUERY_DECODE_FALLBACK
                    val cp = ((b0 and 0x1F) shl 6) or (b1 and 0x3F)
                    out[outLen++] = cp.toChar()
                    i += 6
                }
                (b0 and 0xF0) == 0xE0 -> {
                    val b1 = decodePercentByte(source, i + 3, end)
                    val b2 = decodePercentByte(source, i + 6, end)
                    if (b1 < 0 || b2 < 0 || (b1 and 0xC0) != 0x80 || (b2 and 0xC0) != 0x80) {
                        return QUERY_DECODE_FALLBACK
                    }
                    val cp = ((b0 and 0x0F) shl 12) or ((b1 and 0x3F) shl 6) or (b2 and 0x3F)
                    if (cp < 0x0800 || cp in 0xD800..0xDFFF) return QUERY_DECODE_FALLBACK
                    out[outLen++] = cp.toChar()
                    i += 9
                }
                (b0 and 0xF8) == 0xF0 -> {
                    if (b0 > 0xF4) return QUERY_DECODE_FALLBACK
                    val b1 = decodePercentByte(source, i + 3, end)
                    val b2 = decodePercentByte(source, i + 6, end)
                    val b3 = decodePercentByte(source, i + 9, end)
                    if (b1 < 0 || b2 < 0 || b3 < 0 ||
                        (b1 and 0xC0) != 0x80 || (b2 and 0xC0) != 0x80 || (b3 and 0xC0) != 0x80
                    ) {
                        return QUERY_DECODE_FALLBACK
                    }
                    val cp = ((b0 and 0x07) shl 18) or
                        ((b1 and 0x3F) shl 12) or
                        ((b2 and 0x3F) shl 6) or
                        (b3 and 0x3F)
                    if (cp < 0x10000 || cp > 0x10FFFF) return QUERY_DECODE_FALLBACK
                    val adj = cp - 0x10000
                    out[outLen++] = (0xD800 + (adj ushr 10)).toChar()
                    out[outLen++] = (0xDC00 + (adj and 0x3FF)).toChar()
                    i += 12
                }
                else -> return QUERY_DECODE_FALLBACK
            }
        }
        return String(out, 0, outLen)
    }

    private fun isSimpleUnreservedAsciiKey(key: String): Boolean {
        if (key.isEmpty()) return false
        for (i in 0 until key.length) {
            val c = key[i]
            val ok = (c in 'a'..'z') || (c in 'A'..'Z') || (c in '0'..'9') ||
                c == '_' || c == '-' || c == '.' || c == '~'
            if (!ok) return false
        }
        return true
    }

    private fun decodePercentByte(source: String, index: Int, end: Int): Int {
        if (index + 2 >= end || source[index] != '%') return -1
        val hi = hexDigit(source[index + 1])
        val lo = hexDigit(source[index + 2])
        if (hi < 0 || lo < 0) return -1
        return (hi shl 4) or lo
    }

    private fun hexDigit(c: Char): Int = when (c) {
        in '0'..'9' -> c - '0'
        in 'A'..'F' -> c - 'A' + 10
        in 'a'..'f' -> c - 'a' + 10
        else -> -1
    }

    fun isCacheFresh(cachedAtUptimeMs: Long, nowUptimeMs: Long, ttlMs: Long): Boolean {
        if (ttlMs <= 0L || cachedAtUptimeMs <= 0L || nowUptimeMs < cachedAtUptimeMs) return false
        return nowUptimeMs - cachedAtUptimeMs < ttlMs
    }

    /** 仅允许缓存不可变标量或 `null`，避免自定义反序列化出的可变集合/对象跨调用共享引用。 */
    fun isCacheableDdValue(value: Any?): Boolean =
        value == null || value is Boolean || value is String || value is Number

    /**
     * `EventFilterInterceptor` 空调试白名单下的等价采样判定（与原生字节码 `random < rate` 严格一致）。
     * 仅在确实存在对应采样率时才调用 [nextRandomUnit]，避免无采样配置事件的无谓随机数开销。
     */
    fun shouldKeepNeuronEvent(
        selfSamplePass: Boolean?,
        logId: String?,
        eventId: String?,
        trackTRate: Double?,
        eventRates: Map<*, *>,
        nextRandomUnit: () -> Double
    ): Boolean {
        if (selfSamplePass == false) return false
        if (logId == NEURON_TRACK_T_LOG_ID && trackTRate != null) {
            if (nextRandomUnit() >= trackTRate) return false
        }
        if (eventId != null && eventRates.isNotEmpty()) {
            val eventRate = (eventRates[eventId] as? Number)?.toDouble()
            if (eventRate != null && nextRandomUnit() >= eventRate) return false
        }
        return true
    }

    /**
     * 计算 AVIF 静态图单次解码的 `dav1d` 线程数上限。
     *
     * - `requestedThreads <= 1` 保持原值（不放大，也不改写非正异常入参）；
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

/**
 * 宿主 `ConfigManager` / `OverrideFF` / `DDContainer` 统一无锁短 TTL 缓存存储。
 *
 * 通过单调递增 [epoch] 消除“并发失效与在途回填竞争”导致的陈旧值写回；
 * 不依赖 Android 时钟 API，全部由调用方传入单调毫秒时间戳，便于 JVM 单测覆盖。
 */
internal class HostBlConfigDdCache(
    private val contractTtlMs: Long = HostRuntimeOptimizationPolicy.CONFIG_CONTRACT_CACHE_TTL_MS,
    private val valueTtlMs: Long = HostRuntimeOptimizationPolicy.DD_VALUE_CACHE_TTL_MS,
    private val maxEntriesPerMap: Int = HostRuntimeOptimizationPolicy.DD_VALUE_CACHE_MAX_ENTRIES
) {
    private class ContractSnapshot(
        val owner: Any,
        val contract: Any,
        val cachedAtMs: Long
    )

    private class BoolValueEntry(
        val value: Boolean,
        val cachedAtMs: Long
    )

    private class NullableBoolEntry(
        val defaultValue: Boolean?,
        val value: Boolean?,
        val cachedAtMs: Long
    )

    private class StringConfigEntry(
        val defaultValue: String?,
        val value: String?,
        val cachedAtMs: Long
    )

    private class DdValueEntry(
        val owner: Any,
        val serializer: Any,
        val defaultValue: Any?,
        val value: Any?,
        val cachedAtMs: Long
    )

    private val epoch = AtomicLong(0L)
    @Volatile private var abContractSnapshot: ContractSnapshot? = null
    @Volatile private var configContractSnapshot: ContractSnapshot? = null
    private val ffWithDefaultTrue = ConcurrentHashMap<String, BoolValueEntry>(128)
    private val ffWithDefaultFalse = ConcurrentHashMap<String, BoolValueEntry>(128)
    private val ffNullableGet = ConcurrentHashMap<String, NullableBoolEntry>(64)
    private val stringConfigs = ConcurrentHashMap<String, StringConfigEntry>(128)
    private val ddValues = ConcurrentHashMap<String, DdValueEntry>(256)

    fun currentEpoch(): Long = epoch.get()

    fun getAbContract(owner: Any, nowUptimeMs: Long): Any? {
        val snap = abContractSnapshot ?: return null
        if (snap.owner !== owner) return null
        if (!HostRuntimeOptimizationPolicy.isCacheFresh(snap.cachedAtMs, nowUptimeMs, contractTtlMs)) return null
        return snap.contract
    }

    fun putAbContract(owner: Any, contract: Any, enteredEpoch: Long, nowUptimeMs: Long) {
        if (epoch.get() != enteredEpoch) return
        abContractSnapshot = ContractSnapshot(owner, contract, nowUptimeMs)
    }

    fun getConfigContract(owner: Any, nowUptimeMs: Long): Any? {
        val snap = configContractSnapshot ?: return null
        if (snap.owner !== owner) return null
        if (!HostRuntimeOptimizationPolicy.isCacheFresh(snap.cachedAtMs, nowUptimeMs, contractTtlMs)) return null
        return snap.contract
    }

    fun putConfigContract(owner: Any, contract: Any, enteredEpoch: Long, nowUptimeMs: Long) {
        if (epoch.get() != enteredEpoch) return
        configContractSnapshot = ContractSnapshot(owner, contract, nowUptimeMs)
    }

    fun getOverrideFfWithDefault(key: String, defaultValue: Boolean, nowUptimeMs: Long): Boolean? {
        val map = if (defaultValue) ffWithDefaultTrue else ffWithDefaultFalse
        val entry = map[key] ?: return null
        if (!HostRuntimeOptimizationPolicy.isCacheFresh(entry.cachedAtMs, nowUptimeMs, valueTtlMs)) return null
        return entry.value
    }

    fun putOverrideFfWithDefault(
        key: String,
        defaultValue: Boolean,
        value: Boolean,
        enteredEpoch: Long,
        nowUptimeMs: Long
    ) {
        if (epoch.get() != enteredEpoch) return
        val map = if (defaultValue) ffWithDefaultTrue else ffWithDefaultFalse
        if (map.size >= maxEntriesPerMap) {
            map.clear()
        }
        map[key] = BoolValueEntry(value, nowUptimeMs)
    }

    fun getOverrideFfNullable(key: String, defaultValue: Boolean?, nowUptimeMs: Long): Any? {
        val entry = ffNullableGet[key] ?: return HostRuntimeOptimizationPolicy.CACHE_MISS
        if (entry.defaultValue != defaultValue) return HostRuntimeOptimizationPolicy.CACHE_MISS
        if (!HostRuntimeOptimizationPolicy.isCacheFresh(entry.cachedAtMs, nowUptimeMs, valueTtlMs)) {
            return HostRuntimeOptimizationPolicy.CACHE_MISS
        }
        return entry.value
    }

    fun putOverrideFfNullable(
        key: String,
        defaultValue: Boolean?,
        value: Boolean?,
        enteredEpoch: Long,
        nowUptimeMs: Long
    ) {
        if (epoch.get() != enteredEpoch) return
        if (ffNullableGet.size >= maxEntriesPerMap) {
            ffNullableGet.clear()
        }
        ffNullableGet[key] = NullableBoolEntry(defaultValue, value, nowUptimeMs)
    }

    fun getStringConfig(key: String, defaultValue: String?, nowUptimeMs: Long): Any? {
        val entry = stringConfigs[key] ?: return HostRuntimeOptimizationPolicy.CACHE_MISS
        if (entry.defaultValue != defaultValue) return HostRuntimeOptimizationPolicy.CACHE_MISS
        if (!HostRuntimeOptimizationPolicy.isCacheFresh(entry.cachedAtMs, nowUptimeMs, valueTtlMs)) {
            return HostRuntimeOptimizationPolicy.CACHE_MISS
        }
        return entry.value
    }

    fun putStringConfig(
        key: String,
        defaultValue: String?,
        value: String?,
        enteredEpoch: Long,
        nowUptimeMs: Long
    ) {
        if (epoch.get() != enteredEpoch) return
        if (stringConfigs.size >= maxEntriesPerMap) {
            stringConfigs.clear()
        }
        stringConfigs[key] = StringConfigEntry(defaultValue, value, nowUptimeMs)
    }

    fun getDdValue(
        owner: Any,
        key: String,
        serializer: Any,
        defaultValue: Any?,
        nowUptimeMs: Long
    ): Any? {
        val entry = ddValues[key] ?: return HostRuntimeOptimizationPolicy.CACHE_MISS
        if (entry.owner !== owner || entry.serializer !== serializer || entry.defaultValue != defaultValue) {
            return HostRuntimeOptimizationPolicy.CACHE_MISS
        }
        if (!HostRuntimeOptimizationPolicy.isCacheFresh(entry.cachedAtMs, nowUptimeMs, valueTtlMs)) {
            return HostRuntimeOptimizationPolicy.CACHE_MISS
        }
        return entry.value
    }

    fun putDdValue(
        owner: Any,
        key: String,
        serializer: Any,
        defaultValue: Any?,
        value: Any?,
        enteredEpoch: Long,
        nowUptimeMs: Long
    ) {
        if (epoch.get() != enteredEpoch) return
        if (!HostRuntimeOptimizationPolicy.isCacheableDdValue(value)) return
        if (!HostRuntimeOptimizationPolicy.isCacheableDdValue(defaultValue)) return
        if (ddValues.size >= maxEntriesPerMap) {
            ddValues.clear()
        }
        ddValues[key] = DdValueEntry(owner, serializer, defaultValue, value, nowUptimeMs)
    }

    fun invalidateKeys(keys: Collection<*>?) {
        if (keys == null || keys.isEmpty()) return
        if (keys.size > HostRuntimeOptimizationPolicy.DD_KEY_INVALIDATION_FULL_CLEAR_THRESHOLD) {
            invalidateAll(includeContracts = false)
            return
        }
        epoch.incrementAndGet()
        for (raw in keys) {
            val key = raw as? String ?: continue
            ffWithDefaultTrue.remove(key)
            ffWithDefaultFalse.remove(key)
            ffNullableGet.remove(key)
            stringConfigs.remove(key)
            ddValues.remove(key)
        }
    }

    fun invalidateAll(includeContracts: Boolean) {
        epoch.incrementAndGet()
        if (includeContracts) {
            abContractSnapshot = null
            configContractSnapshot = null
        }
        ffWithDefaultTrue.clear()
        ffWithDefaultFalse.clear()
        ffNullableGet.clear()
        stringConfigs.clear()
        ddValues.clear()
    }
}

/**
 * 仅在缓存未命中时才访问 [ThreadLocal] 的轻量重入跟踪器。
 *
 * 高频缓存命中路径上全局 `inFlight` 绝大多数时间为 0，[enterHit] 与 [exitMissEpoch]
 * 仅需单次原子整型读取即可返回，避免 `before`/`after` 每次命中都查找 `ThreadLocal`。
 */
internal class HostHookMissTracker {
    private class State {
        var depth: Int = 0
        var missMask: Long = 0L
        val epochs: LongArray = LongArray(MAX_TRACKED_DEPTH)

        fun enter(isMiss: Boolean, epoch: Long): Boolean {
            val d = depth
            depth = d + 1
            if (d < MAX_TRACKED_DEPTH) {
                val bit = 1L shl d
                if (isMiss) {
                    missMask = missMask or bit
                    epochs[d] = epoch
                    return true
                } else {
                    missMask = missMask and bit.inv()
                }
            }
            return false
        }

        fun exitMissEpoch(): Long {
            val d = depth - 1
            if (d < 0) {
                depth = 0
                missMask = 0L
                return NO_MISS_EPOCH
            }
            depth = d
            if (d >= MAX_TRACKED_DEPTH) return NO_MISS_EPOCH
            val bit = 1L shl d
            if ((missMask and bit) == 0L) return NO_MISS_EPOCH
            missMask = missMask and bit.inv()
            return epochs[d]
        }
    }

    private val inFlight = AtomicInteger(0)
    private val storage = ThreadLocal<State>()

    fun hasInFlightMiss(): Boolean = inFlight.get() > 0

    fun enterHit() {
        if (inFlight.get() == 0) return
        val state = storage.get() ?: return
        if (state.depth == 0) return
        state.enter(isMiss = false, epoch = NO_MISS_EPOCH)
    }

    fun enterMiss(epoch: Long) {
        val state = storage.get() ?: State().also(storage::set)
        if (state.enter(isMiss = true, epoch = epoch)) {
            inFlight.incrementAndGet()
        }
    }

    fun exitMissEpoch(): Long {
        if (inFlight.get() == 0) return NO_MISS_EPOCH
        val state = storage.get() ?: return NO_MISS_EPOCH
        if (state.depth == 0) return NO_MISS_EPOCH
        val missEpoch = state.exitMissEpoch()
        if (missEpoch != NO_MISS_EPOCH) {
            inFlight.decrementAndGet()
        }
        return missEpoch
    }

    companion object {
        const val NO_MISS_EPOCH = -1L
        private const val MAX_TRACKED_DEPTH = 16
    }
}

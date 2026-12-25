// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.Bilibili_Innocent_Lab.xposedmodule.hook.hostui.common

/**
 * 宿主运行时性能优化（零画质/零功能损失）纯策略边界。
 *
 * 覆盖五类已通过实机 `simpleperf` 证实的热点：
 * 1. 宿主 `BLog`/`KLog` 低级别（VERBOSE/DEBUG/INFO）日志短路，保留 WARN/ERROR/ASSERT；
 * 2. Fresco `DiskStorageCache` 磁盘缓存驱逐防抖与 75% 滞回，消除滚动期 `sdcardfs` 全目录三连遍历；
 * 3. `HostBackgroundPages` 整页 `onGlobalLayout -> discover` 在活跃滚动期的节流合并；
 * 4. 列表向下滚动期跳过无意义的 `isAtTop`（`RecyclerView.computeVerticalScrollOffset`）；
 * 5. 首页信息流内联播放参数 `Uri.getQueryParameter` 零 JNI 纯 UTF-8 快速解码，消除 `UriCodec` 逐字符 ICU JNI 开销。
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
}

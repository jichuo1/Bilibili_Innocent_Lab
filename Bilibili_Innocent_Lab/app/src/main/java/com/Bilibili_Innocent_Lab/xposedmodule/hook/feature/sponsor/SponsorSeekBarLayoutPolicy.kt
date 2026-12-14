package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.sponsor

import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * 商单进度条高亮与可点击起止标记的纯几何布局策略（无 Android 依赖，可完整 JVM 单测）。
 *
 * 职责：
 * 1. 将合并后的商单时间区间投影到 SeekBar 轨道像素坐标（兼容 RTL 与超短片段最小可见宽度）；
 * 2. 为商单起止点计算跳转目标时间（短视频模式遵守 [tailGuardMs]，防止点击终点直接触发翻页）；
 * 3. 对相邻或超短片段的起止按钮做一维防重叠排布并钳制在轨道边界内，同时保留精确的轨道锚点坐标；
 * 4. 对视图树中发现的 SeekBar 候选做优先级打分并排除音量/亮度/弹幕透明度等无关滑块。
 */
internal object SponsorSeekBarLayoutPolicy {

    const val MAX_INTERACTIVE_SEGMENTS = 8
    const val DETAIL_END_MARGIN_MS = 200L

    enum class MarkerKind { START, END }

    data class SegmentSpan(
        val range: SponsorPlaybackPolicy.Range,
        val startFraction: Float,
        val endFraction: Float,
        val leftPx: Float,
        val rightPx: Float
    )

    data class MarkerPlacement(
        val range: SponsorPlaybackPolicy.Range,
        val kind: MarkerKind,
        val targetMs: Long,
        /** 该标记在进度条轨道上对应的精确时间像素 X（供底部指示针/刻度对齐）。 */
        val anchorXPx: Float,
        /** 经防重叠与左右边界钳制后的可点击胶囊中心 X。 */
        val centerXPx: Float,
        val widthPx: Float
    )

    data class MarkerMetrics(
        val chipWidthPx: Float,
        val chipHeightPx: Float,
        val minGapPx: Float,
        val gapToTrackPx: Float,
        val textSizeDp: Float,
        val maxSegments: Int
    )

    data class MarkerVerticalPlacement(
        val topPx: Float,
        val placeBelow: Boolean
    )

    private val EXCLUDED_SEEKBAR_SUBSTRING_TOKENS = listOf(
        "volume",
        "bright",
        "audio",
        "voice",
        "danmaku",
        "alpha",
        "opacity",
        "speed",
        "scale",
        "font",
        "size",
        "margin",
        "rating"
    )

    /** 仅按词边界匹配的排除词（避免未来 "highlight" 等合法命名被 `"light"` 子串误排）。 */
    private val EXCLUDED_SEEKBAR_WORD_TOKENS = setOf(
        "light",
        "backlight",
        "daylight"
    )

    private fun hasExcludedWordToken(raw: String): Boolean {
        if (raw.isEmpty()) return false
        var start = -1
        for (i in raw.indices) {
            val ch = raw[i]
            val isWordChar = ch in 'a'..'z' || ch in 'A'..'Z'
            if (!isWordChar) {
                if (start >= 0) {
                    if (raw.substring(start, i).lowercase(Locale.ROOT) in EXCLUDED_SEEKBAR_WORD_TOKENS) return true
                    start = -1
                }
            } else {
                // 驼峰边界切词：如 BackLightSeekBar / highlightBar -> ["back", "light", "seek", "bar"] / ["highlight", "bar"]
                if (start >= 0 && ch in 'A'..'Z' && raw[i - 1] in 'a'..'z') {
                    if (raw.substring(start, i).lowercase(Locale.ROOT) in EXCLUDED_SEEKBAR_WORD_TOKENS) return true
                    start = i
                } else if (start < 0) {
                    start = i
                }
            }
        }
        if (start >= 0 && raw.substring(start).lowercase(Locale.ROOT) in EXCLUDED_SEEKBAR_WORD_TOKENS) return true
        return false
    }

    private val PASSIVE_BAR_TOKENS = listOf(
        "bottom_progress",
        "mini_progress",
        "simple_progress",
        "tiny_progress",
        "indicator"
    )

    /**
     * 为视图树中探测到的 SeekBar 候选评分；返回值 < 0 表示明确排除（如亮度/音量/弹幕透明度滑块）。
     */
    fun seekBarCandidateScore(className: String, resourceEntryName: String? = null): Int {
        val lowerClass = className.lowercase(Locale.ROOT)
        val lowerId = resourceEntryName?.lowercase(Locale.ROOT).orEmpty()
        if (EXCLUDED_SEEKBAR_SUBSTRING_TOKENS.any { it in lowerClass || it in lowerId }) return -1
        if (hasExcludedWordToken(className) || (resourceEntryName != null && hasExcludedWordToken(resourceEntryName))) {
            return -1
        }
        return when {
            className == "com.bilibili.playerbizcommonv2.widget.seek.v3.PlayerSeekWidget3" -> 100
            className == "com.bilibili.playerbizcommon.widget.control.HighEnergySeekWidget" -> 95
            className == "com.bilibili.playerbizcommon.widget.control.PlayerSeekWidget" -> 90
            className == "com.bilibili.video.story.view.StorySeekBar" -> 90
            "playerseek" in lowerClass || "storyseek" in lowerClass -> 80
            "seekwidget" in lowerClass || "player" in lowerClass -> 60
            "seek" in lowerId || "progress" in lowerId -> 40
            else -> 10
        }
    }

    /**
     * 结合可交互性（启用状态、触控高度、非底部常驻细条）计算候选总优先级：
     * 竖屏同时存在「210dp 可交互主进度条」与「全宽 4dp 底部常驻细条」时，确保可交互主进度条始终胜出。
     */
    fun seekBarCandidatePriority(
        className: String,
        resourceEntryName: String? = null,
        heightPx: Int,
        density: Float,
        isEnabled: Boolean
    ): Int {
        val base = seekBarCandidateScore(className, resourceEntryName)
        if (base < 0) return -1
        val interactive = shouldShowInteractiveMarkers(
            heightPx = heightPx,
            density = density,
            isEnabled = isEnabled,
            isPressed = false,
            resourceEntryName = resourceEntryName
        )
        return if (interactive) base + 100 else base
    }

    /**
     * 决定当前 SeekBar 是否应显示可点击起止胶囊：
     * - 用户拖动中（[isPressed]）：隐藏胶囊避免遮挡宿主缩略图预览，仅保留轨道高亮带与刻度线；
     * - 锁屏/不可交互（![isEnabled]）或常驻底部极细进度条（高度 < 14dp 或命中常驻细条标识）：不浮出胶囊遮字幕。
     */
    fun shouldShowInteractiveMarkers(
        heightPx: Int,
        density: Float,
        isEnabled: Boolean,
        isPressed: Boolean,
        resourceEntryName: String? = null
    ): Boolean {
        if (!isEnabled || isPressed || density <= 0f) return false
        if (heightPx < (14f * density)) return false
        val lowerId = resourceEntryName?.lowercase(Locale.ROOT).orEmpty()
        if (lowerId.isNotEmpty() && PASSIVE_BAR_TOKENS.any { it in lowerId }) return false
        return true
    }

    /**
     * 按场景与实际轨道宽度自适应起止胶囊规格（使用 dp 字号避免系统大字体裁切）：
     * - 竖屏半屏窄轨（< 280dp）切紧凑档并限制最多 3 对胶囊，避免遮满画面底边字幕；
     * - 横屏全屏宽轨使用舒展尺寸与间距，支持最多 8 对商单快速跳转。
     */
    fun resolveMarkerMetrics(
        trackWidthPx: Float,
        density: Float,
        isStory: Boolean,
        isLandscape: Boolean
    ): MarkerMetrics {
        val safeDensity = density.coerceAtLeast(0.5f)
        val trackWidthDp = trackWidthPx / safeDensity
        return when {
            isStory -> MarkerMetrics(
                chipWidthPx = 34f * safeDensity,
                chipHeightPx = 22f * safeDensity,
                minGapPx = 3f * safeDensity,
                gapToTrackPx = 3.5f * safeDensity,
                textSizeDp = 9.5f,
                maxSegments = 4
            )
            !isLandscape && trackWidthDp < 280f -> MarkerMetrics(
                chipWidthPx = 34f * safeDensity,
                chipHeightPx = 22f * safeDensity,
                minGapPx = 3f * safeDensity,
                gapToTrackPx = 3.5f * safeDensity,
                textSizeDp = 9.5f,
                maxSegments = 3
            )
            !isLandscape && trackWidthDp < 440f -> MarkerMetrics(
                chipWidthPx = 38f * safeDensity,
                chipHeightPx = 24f * safeDensity,
                minGapPx = 4f * safeDensity,
                gapToTrackPx = 4.5f * safeDensity,
                textSizeDp = 10f,
                maxSegments = 6
            )
            else -> MarkerMetrics(
                chipWidthPx = 42f * safeDensity,
                chipHeightPx = 26f * safeDensity,
                minGapPx = 6f * safeDensity,
                gapToTrackPx = 5.5f * safeDensity,
                textSizeDp = 10.5f,
                maxSegments = MAX_INTERACTIVE_SEGMENTS
            )
        }
    }

    /**
     * 计算起止胶囊在根容器内的垂直位置：优先贴轨道上方；上方不足时翻转至轨道下方；
     * 极端矮屏兜底钳制在安全区内，不画出窗口可视范围。
     */
    fun resolveMarkerVerticalTop(
        trackTopInRoot: Float,
        trackBottomInRoot: Float,
        chipHeightPx: Float,
        gapToTrackPx: Float,
        safeTopPx: Float,
        safeBottomPx: Float,
        density: Float
    ): MarkerVerticalPlacement {
        val edgeMargin = 4f * density.coerceAtLeast(0.5f)
        val minTop = safeTopPx
        val maxTop = (safeBottomPx - chipHeightPx).coerceAtLeast(minTop)
        val aboveTop = trackTopInRoot - gapToTrackPx - chipHeightPx
        if (aboveTop >= safeTopPx + edgeMargin) {
            return MarkerVerticalPlacement(aboveTop.coerceIn(minTop, maxTop), placeBelow = false)
        }
        val belowTop = trackBottomInRoot + gapToTrackPx
        if (belowTop + chipHeightPx <= safeBottomPx - edgeMargin) {
            return MarkerVerticalPlacement(belowTop.coerceIn(minTop, maxTop), placeBelow = true)
        }
        val spaceAbove = trackTopInRoot - safeTopPx
        val spaceBelow = safeBottomPx - trackBottomInRoot
        return if (spaceBelow > spaceAbove) {
            MarkerVerticalPlacement(belowTop.coerceIn(minTop, maxTop), placeBelow = true)
        } else {
            MarkerVerticalPlacement(aboveTop.coerceIn(minTop, maxTop), placeBelow = false)
        }
    }

    /** 按左右安全区（横屏挖孔/刘海/系统手势边）钳制胶囊左边界。 */
    fun clampMarkerLeft(
        centerInRootPx: Float,
        chipWidthPx: Float,
        safeLeftPx: Float,
        safeRightPx: Float
    ): Float {
        val minLeft = safeLeftPx
        val maxLeft = (safeRightPx - chipWidthPx).coerceAtLeast(minLeft)
        return (centerInRootPx - chipWidthPx * 0.5f).coerceIn(minLeft, maxLeft)
    }

    /** 判定 SeekBar 矩形是否与根视口相交（排除滑出底边的控制栏与 Story 离屏页）。 */
    fun isRectIntersectingViewport(
        relX: Int,
        relY: Int,
        width: Int,
        height: Int,
        rootWidth: Int,
        rootHeight: Int
    ): Boolean {
        if (width <= 0 || height <= 0 || rootWidth <= 0 || rootHeight <= 0) return false
        return relX + width > 0 && relX < rootWidth && relY + height > 0 && relY < rootHeight
    }

    /**
     * 计算所有有效商单片段在轨道 `[trackLeftPx, trackRightPx]` 上的高亮绘制区间。
     */
    fun computeSpans(
        ranges: List<SponsorPlaybackPolicy.Range>,
        durationMs: Long,
        trackLeftPx: Float,
        trackRightPx: Float,
        isRtl: Boolean = false,
        minVisualWidthPx: Float = 2f
    ): List<SegmentSpan> {
        val trackWidth = trackRightPx - trackLeftPx
        if (durationMs <= 0L || trackWidth <= 0f || ranges.isEmpty()) return emptyList()
        val effectiveMinWidth = min(max(minVisualWidthPx, 1f), trackWidth)
        val result = ArrayList<SegmentSpan>(ranges.size)
        for (range in ranges) {
            val clampedStart = range.startMs.coerceIn(0L, durationMs)
            val clampedEnd = range.endMs.coerceIn(0L, durationMs)
            if (clampedEnd <= clampedStart) continue
            val rawStartFraction = clampedStart.toFloat() / durationMs.toFloat()
            val rawEndFraction = clampedEnd.toFloat() / durationMs.toFloat()
            val startFraction = if (isRtl) 1f - rawEndFraction else rawStartFraction
            val endFraction = if (isRtl) 1f - rawStartFraction else rawEndFraction
            var left = trackLeftPx + startFraction * trackWidth
            var right = trackLeftPx + endFraction * trackWidth
            if (right - left < effectiveMinWidth) {
                val mid = (left + right) * 0.5f
                left = (mid - effectiveMinWidth * 0.5f).coerceIn(trackLeftPx, trackRightPx - effectiveMinWidth)
                right = left + effectiveMinWidth
            }
            result += SegmentSpan(
                range = range,
                startFraction = startFraction,
                endFraction = endFraction,
                leftPx = left,
                rightPx = right
            )
        }
        return result
    }

    /**
     * 计算点击商单终点标记时的安全跳转时间：
     * - Story 模式留出 [tailGuardMs] 避免跳到片尾触发自动翻页；
     * - 详情页当片段延伸到视频最末尾时留出 [DETAIL_END_MARGIN_MS]，避免越界直接播完。
     */
    fun endMarkerTargetMs(
        range: SponsorPlaybackPolicy.Range,
        durationMs: Long,
        tailGuardMs: Long = 0L
    ): Long {
        if (durationMs <= 0L) return 0L
        val clampedStart = range.startMs.coerceIn(0L, durationMs)
        val margin = if (tailGuardMs > 0L) tailGuardMs else DETAIL_END_MARGIN_MS
        val maxSafe = (durationMs - margin).coerceAtLeast(clampedStart)
        val target = range.endMs.coerceIn(clampedStart, durationMs)
        return if (target > maxSafe) maxSafe else target
    }

    /**
     * 计算可点击的起止跳转标记位置，带上限控制与双向防重叠排布。
     *
     * 轨道宽度过窄（不足以容纳一对起止按钮）时返回空列表，此时仅保留轨道高亮带，避免按钮互相遮挡。
     */
    fun computeMarkers(
        spans: List<SegmentSpan>,
        trackLeftPx: Float,
        trackRightPx: Float,
        chipWidthPx: Float,
        minGapPx: Float,
        durationMs: Long,
        isRtl: Boolean = false,
        tailGuardMs: Long = 0L,
        maxSegments: Int = MAX_INTERACTIVE_SEGMENTS
    ): List<MarkerPlacement> {
        val trackWidth = trackRightPx - trackLeftPx
        if (spans.isEmpty() || durationMs <= 0L || chipWidthPx <= 0f || trackWidth < chipWidthPx * 2f) {
            return emptyList()
        }
        val limit = maxSegments.coerceAtLeast(1)
        val selected = if (spans.size <= limit) {
            spans
        } else {
            spans.sortedByDescending { it.range.endMs - it.range.startMs }
                .take(limit)
                .sortedBy { it.range.startMs }
        }

        val raw = ArrayList<MarkerPlacement>(selected.size * 2)
        for (span in selected) {
            val startTarget = span.range.startMs.coerceIn(0L, durationMs)
            val endTarget = endMarkerTargetMs(span.range, durationMs, tailGuardMs)
            val startAnchor = if (isRtl) span.rightPx else span.leftPx
            val endAnchor = if (isRtl) span.leftPx else span.rightPx
            raw += MarkerPlacement(
                range = span.range,
                kind = MarkerKind.START,
                targetMs = startTarget,
                anchorXPx = startAnchor,
                centerXPx = startAnchor,
                widthPx = chipWidthPx
            )
            raw += MarkerPlacement(
                range = span.range,
                kind = MarkerKind.END,
                targetMs = endTarget,
                anchorXPx = endAnchor,
                centerXPx = endAnchor,
                widthPx = chipWidthPx
            )
        }

        // 按水平锚点坐标排序；同位置时 START 在前、END 在后（RTL 反之）。
        raw.sortWith(compareBy<MarkerPlacement> { it.anchorXPx }.thenBy {
            val startFirst = !isRtl
            when (it.kind) {
                MarkerKind.START -> if (startFirst) 0 else 1
                MarkerKind.END -> if (startFirst) 1 else 0
            }
        })

        val halfWidth = chipWidthPx * 0.5f
        val minCenter = trackLeftPx + halfWidth
        val maxCenter = trackRightPx - halfWidth
        if (maxCenter < minCenter) return emptyList()

        val step = chipWidthPx + max(minGapPx, 0f)
        val maxFitCount = ((trackWidth + max(minGapPx, 0f)) / step).toInt().coerceAtLeast(2)
        // 如果当前屏幕宽度放不下所有起止按钮，按对裁剪至可无重叠排下的最大片段数。
        val usableCount = if (raw.size <= maxFitCount) raw.size else (maxFitCount / 2) * 2
        if (usableCount < 2) return emptyList()

        val active = if (usableCount == raw.size) {
            raw
        } else {
            val keptRanges = selected.sortedByDescending { it.range.endMs - it.range.startMs }
                .take(usableCount / 2)
                .mapTo(HashSet()) { it.range }
            raw.filterTo(ArrayList(usableCount)) { it.range in keptRanges }
        }

        val centers = FloatArray(active.size) { index ->
            active[index].anchorXPx.coerceIn(minCenter, maxCenter)
        }

        // 对同一片段起止距离极近的情况，先沿中心对称微张开，减少单边漂移感。
        var i = 0
        while (i + 1 < active.size) {
            if (active[i].range == active[i + 1].range && centers[i + 1] - centers[i] < step) {
                val mid = (centers[i] + centers[i + 1]) * 0.5f
                centers[i] = (mid - step * 0.5f).coerceIn(minCenter, maxCenter)
                centers[i + 1] = (mid + step * 0.5f).coerceIn(minCenter, maxCenter)
            }
            i++
        }

        // 前向推开消除左侧重叠
        for (idx in 1 until centers.size) {
            val required = centers[idx - 1] + step
            if (centers[idx] < required) centers[idx] = required
        }
        // 右边界回钳并反向推开
        if (centers.last() > maxCenter) {
            centers[centers.lastIndex] = maxCenter
            for (idx in centers.lastIndex - 1 downTo 0) {
                val limitLeft = centers[idx + 1] - step
                if (centers[idx] > limitLeft) centers[idx] = limitLeft
            }
        }
        // 左边界兜底钳制
        if (centers[0] < minCenter) {
            centers[0] = minCenter
            for (idx in 1 until centers.size) {
                val required = centers[idx - 1] + step
                if (centers[idx] < required) centers[idx] = min(required, maxCenter)
            }
        }

        return ArrayList<MarkerPlacement>(active.size).apply {
            for (idx in active.indices) {
                add(active[idx].copy(centerXPx = centers[idx]))
            }
        }
    }

    /** 格式化毫秒时间戳为 `M:SS` 或 `H:MM:SS`（供无障碍播报使用，不依赖默认区域数字格式）。 */
    fun formatTimestamp(ms: Long): String {
        val totalSeconds = (ms.coerceAtLeast(0L) / 1_000L)
        val hours = totalSeconds / 3_600L
        val minutes = (totalSeconds % 3_600L) / 60L
        val seconds = totalSeconds % 60L
        return if (hours > 0L) {
            String.format(Locale.ROOT, "%d:%02d:%02d", hours, minutes, seconds)
        } else {
            String.format(Locale.ROOT, "%d:%02d", minutes, seconds)
        }
    }

    /** 检查两个高亮区间签名是否等价（避免每帧重复重绘或重建标记）。 */
    fun sameRanges(
        a: List<SponsorPlaybackPolicy.Range>,
        b: List<SponsorPlaybackPolicy.Range>
    ): Boolean {
        if (a.size != b.size) return false
        for (idx in a.indices) {
            val left = a[idx]
            val right = b[idx]
            if (left.startMs != right.startMs || left.endMs != right.endMs || left.ids != right.ids) {
                return false
            }
        }
        return true
    }

    /** 判定两个浮点数是否在半像素内无变化，减少 120Hz 预绘制抖动。 */
    fun almostEqual(a: Float, b: Float): Boolean = abs(a - b) < 0.5f
}

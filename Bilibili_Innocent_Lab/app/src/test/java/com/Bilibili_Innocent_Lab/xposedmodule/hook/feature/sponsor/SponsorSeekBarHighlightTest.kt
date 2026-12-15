package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.sponsor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SponsorSeekBarHighlightTest {

    @Test
    fun `layout policy computes proportional spans, RTL mirror, min width, and safe end targets`() {
        val r1 = SponsorPlaybackPolicy.Range(10_000L, 25_000L, setOf("s1"))
        val r2 = SponsorPlaybackPolicy.Range(99_500L, 100_000L, setOf("s2"))
        val spans = SponsorSeekBarLayoutPolicy.computeSpans(
            ranges = listOf(r1, r2),
            durationMs = 100_000L,
            trackLeftPx = 20f,
            trackRightPx = 1020f,
            isRtl = false,
            minVisualWidthPx = 8f
        )
        assertEquals(2, spans.size)
        assertEquals(120f, spans[0].leftPx, 0.01f)
        assertEquals(270f, spans[0].rightPx, 0.01f)
        // 超短片段保持最小视觉宽度且不越出右边界
        assertTrue(spans[1].rightPx - spans[1].leftPx >= 7.99f)
        assertTrue(spans[1].rightPx <= 1020.01f)

        // RTL 镜像对称
        val rtlSpans = SponsorSeekBarLayoutPolicy.computeSpans(
            ranges = listOf(r1),
            durationMs = 100_000L,
            trackLeftPx = 20f,
            trackRightPx = 1020f,
            isRtl = true,
            minVisualWidthPx = 4f
        )
        assertEquals(1, rtlSpans.size)
        assertEquals(770f, rtlSpans[0].leftPx, 0.01f)
        assertEquals(920f, rtlSpans[0].rightPx, 0.01f)

        // 详情页片尾留 200ms 安全余量；短视频遵守 TAIL_GUARD_MS
        assertEquals(99_800L, SponsorSeekBarLayoutPolicy.endMarkerTargetMs(r2, 100_000L, tailGuardMs = 0L))
        assertEquals(99_500L, SponsorSeekBarLayoutPolicy.endMarkerTargetMs(r2, 100_000L, tailGuardMs = 1_500L))
        assertEquals(25_000L, SponsorSeekBarLayoutPolicy.endMarkerTargetMs(r1, 100_000L, tailGuardMs = 1_500L))
    }

    @Test
    fun `layout policy de-overlaps tight and adjacent markers within track bounds`() {
        // 两个极短且紧挨的商单片段
        val r1 = SponsorPlaybackPolicy.Range(50_000L, 51_000L, setOf("a"))
        val r2 = SponsorPlaybackPolicy.Range(52_000L, 53_000L, setOf("b"))
        val spans = SponsorSeekBarLayoutPolicy.computeSpans(
            ranges = listOf(r1, r2),
            durationMs = 100_000L,
            trackLeftPx = 10f,
            trackRightPx = 410f,
            minVisualWidthPx = 4f
        )
        val chipW = 40f
        val minGap = 4f
        val markers = SponsorSeekBarLayoutPolicy.computeMarkers(
            spans = spans,
            trackLeftPx = 10f,
            trackRightPx = 410f,
            chipWidthPx = chipW,
            minGapPx = minGap,
            durationMs = 100_000L
        )
        assertEquals(4, markers.size)
        for (idx in markers.indices) {
            val m = markers[idx]
            assertTrue("Left edge inside track: ${m.centerXPx}", m.centerXPx - chipW * 0.5f >= 9.99f)
            assertTrue("Right edge inside track: ${m.centerXPx}", m.centerXPx + chipW * 0.5f <= 410.01f)
            if (idx > 0) {
                val delta = m.centerXPx - markers[idx - 1].centerXPx
                assertTrue("Adjacent markers must not overlap: delta=$delta", delta >= chipW + minGap - 0.01f)
            }
        }
        // 极窄轨道（PiP/小窗）降级为仅保留轨道高亮，不绘制拥挤按钮
        val tinyMarkers = SponsorSeekBarLayoutPolicy.computeMarkers(
            spans = spans,
            trackLeftPx = 0f,
            trackRightPx = 60f,
            chipWidthPx = 40f,
            minGapPx = 4f,
            durationMs = 100_000L
        )
        assertTrue(tinyMarkers.isEmpty())
    }

    @Test
    fun `seekbar candidate scoring prefers player seek widgets and rejects volume or brightness sliders`() {
        assertTrue(
            SponsorSeekBarLayoutPolicy.seekBarCandidateScore("com.bilibili.playerbizcommonv2.widget.seek.v3.PlayerSeekWidget3") >
                SponsorSeekBarLayoutPolicy.seekBarCandidateScore("com.bilibili.playerbizcommon.widget.control.PlayerSeekWidget")
        )
        assertTrue(SponsorSeekBarLayoutPolicy.seekBarCandidateScore("com.bilibili.video.story.view.StorySeekBar") >= 90)
        assertTrue(SponsorSeekBarLayoutPolicy.seekBarCandidateScore("android.widget.SeekBar", "brightness_seekbar") < 0)
        assertTrue(SponsorSeekBarLayoutPolicy.seekBarCandidateScore("android.widget.SeekBar", "light_seekbar") < 0)
        assertTrue(SponsorSeekBarLayoutPolicy.seekBarCandidateScore("com.bilibili.widget.BackLightSeekBar") < 0)
        // "highlight" 不得被 "light" 子串误伤为亮度滑块
        assertTrue(SponsorSeekBarLayoutPolicy.seekBarCandidateScore("com.bilibili.player.PlayerHighlightSeekBar") > 0)
        assertTrue(SponsorSeekBarLayoutPolicy.seekBarCandidateScore("android.widget.SeekBar", "highlight_progress_bar") > 0)
        assertTrue(SponsorSeekBarLayoutPolicy.seekBarCandidateScore("android.widget.SeekBar", "volume_slider") < 0)
        assertTrue(SponsorSeekBarLayoutPolicy.seekBarCandidateScore("android.widget.SeekBar", "danmaku_alpha_seek") < 0)
        assertTrue(SponsorSeekBarLayoutPolicy.seekBarCandidateScore("android.widget.RatingBar") < 0)

        assertEquals("0:00", SponsorSeekBarLayoutPolicy.formatTimestamp(0L))
        assertEquals("1:05", SponsorSeekBarLayoutPolicy.formatTimestamp(65_400L))
        assertEquals("1:01:01", SponsorSeekBarLayoutPolicy.formatTimestamp(3_661_000L))
    }

    @Test
    fun `clicking start marker blocks auto re-skip and clicking end marker keeps undo support`() {
        val video = SponsorVideoId("BV1xx411c7mD", 101L)
        val range = SponsorPlaybackPolicy.Range(20_000L, 40_000L, setOf("seg-1"))
        var posMs = 5_000L
        val durationMs = 120_000L
        var playing = true
        var nowMs = 1_000L
        val seeks = mutableListOf<Int>()
        val hints = mutableListOf<SponsorPlaybackController.Hint>()
        val emittedSegments = mutableListOf<Pair<List<SponsorPlaybackPolicy.Range>, Long>>()
        val diagnostics = mutableListOf<String>()
        var appliedCount = 0

        val port = object : SponsorPlayerPort {
            override fun valid(video: SponsorVideoId): Boolean = true
            override fun position(): Long = posMs
            override fun duration(): Long = durationMs
            override fun playing(): Boolean = playing
            override fun seek(targetMs: Int, valid: () -> Boolean, executing: () -> Unit): Boolean {
                if (!valid()) return false
                executing()
                seeks += targetMs
                return true
            }
        }

        val controller = SponsorPlaybackController(
            video = video,
            automatic = true,
            player = port,
            lookup = { _, deliver ->
                deliver(SponsorFetchResult.Available(listOf(SponsorSegment("seg-1", 20_000L, 40_000L, durationMs))))
                SponsorSegmentRepository.Ticket {}
            },
            main = { it() },
            after = { _, _ -> SponsorSegmentRepository.Ticket {} },
            now = { nowMs },
            hint = { hints += it },
            applied = { appliedCount++ },
            diagnostic = { key, _ -> diagnostics += key },
            onSegmentsChanged = { ranges, dur -> emittedSegments += ranges to dur }
        )

        controller.start()
        // 首次拿到片段并确定时长后，应通知进度条绘制层一次
        assertEquals(1, emittedSegments.size)
        assertEquals(listOf(range), emittedSegments[0].first)
        assertEquals(durationMs, emittedSegments[0].second)

        // 重复进度推进不触发冗余重绘回调
        posMs = 6_000L
        controller.refresh()
        assertEquals(1, emittedSegments.size)

        // 1. 用户点击起点标记：跳到 20_000ms，确认后自动跳过被封锁，不弹撤销条，仅提供手动跳过按钮
        controller.jumpToMarker(range, isStart = true, targetMs = 20_000L)
        assertEquals(listOf(20_000), seeks)
        assertTrue("request.marker_start" in diagnostics)

        posMs = 20_000L
        nowMs += 100L
        controller.seekCompleted()
        assertTrue("seek.confirmed.marker_start" in diagnostics)
        assertEquals(1, appliedCount)
        assertEquals(SponsorPlaybackController.Hint.SKIP, hints.last())

        // 播放继续在商单区间内推进时，不会立刻自动把用户又跳走
        posMs = 21_500L
        nowMs += 1_500L
        controller.refresh()
        assertEquals(1, seeks.size)

        // 2. 用户点击终点标记：跳到 40_000ms，确认后展示 6 秒撤销提示
        controller.jumpToMarker(range, isStart = false, targetMs = 40_000L)
        assertEquals(listOf(20_000, 40_000), seeks)
        assertTrue("request.marker_end" in diagnostics)

        posMs = 40_000L
        nowMs += 100L
        controller.seekCompleted()
        assertTrue("seek.confirmed.marker_end" in diagnostics)
        assertEquals(2, appliedCount)
        assertEquals(SponsorPlaybackController.Hint.UNDO, hints.last())

        // 3. 停止会话时清空进度条高亮
        controller.stop()
        assertEquals(2, emittedSegments.size)
        assertTrue(emittedSegments.last().first.isEmpty())
        assertEquals(0L, emittedSegments.last().second)
    }

    @Test
    fun `policy rejects marker jumps for unknown range or out-of-duration target`() {
        val policy = SponsorPlaybackPolicy(automatic = true)
        policy.load(listOf(SponsorSegment("a", 10_000L, 20_000L, 60_000L)))
        policy.progress(positionMs = 5_000L, durationMs = 60_000L, nowMs = 1_000L)

        val validRange = policy.currentRanges.single()
        val staleRange = SponsorPlaybackPolicy.Range(10_000L, 20_000L, setOf("other"))
        assertNull(policy.requestMarkerJump(10_000L, staleRange, isStart = true, nowMs = 1_000L))
        assertNull(policy.requestMarkerJump(70_000L, validRange, isStart = false, nowMs = 1_000L))
        assertNotNull(policy.requestMarkerJump(10_000L, validRange, isStart = true, nowMs = 1_000L))
    }

    @Test
    fun `portrait narrow track vs landscape wide track adapt marker sizing, insets, dragging, and passive bottom bars`() {
        val density = 3f
        // 1. 竖屏半屏窄轨（200dp）切紧凑档且上限 3 对；横屏宽轨（720dp）切舒展档且上限 8 对
        val portrait = SponsorSeekBarLayoutPolicy.resolveMarkerMetrics(
            trackWidthPx = 200f * density,
            density = density,
            isStory = false,
            isLandscape = false
        )
        val landscape = SponsorSeekBarLayoutPolicy.resolveMarkerMetrics(
            trackWidthPx = 720f * density,
            density = density,
            isStory = false,
            isLandscape = true
        )
        assertTrue(portrait.chipWidthPx < landscape.chipWidthPx)
        assertTrue(portrait.chipHeightPx < landscape.chipHeightPx)
        assertTrue(portrait.maxSegments < landscape.maxSegments)
        assertEquals(3, portrait.maxSegments)
        assertEquals(SponsorSeekBarLayoutPolicy.MAX_INTERACTIVE_SEGMENTS, landscape.maxSegments)
        // 极简视觉尺寸控制在 16~18dp 级别，透明触摸热区水平外扩严格不与相邻标重叠
        assertEquals(16f * density, portrait.chipWidthPx, 0.01f)
        assertEquals(13f * density, portrait.chipHeightPx, 0.01f)
        assertEquals(18f * density, landscape.chipWidthPx, 0.01f)
        assertEquals(14f * density, landscape.chipHeightPx, 0.01f)
        assertTrue(portrait.touchPadHorizontalPx * 2f < portrait.minGapPx)
        assertTrue(landscape.touchPadHorizontalPx * 2f < landscape.minGapPx)
        assertTrue(landscape.touchPadOuterPx > landscape.touchPadInnerPx)

        // 2. 拖动中、锁屏禁用态、常驻极细底边进度条不浮出起止胶囊，普通交互进度条正常显示
        assertTrue(
            SponsorSeekBarLayoutPolicy.shouldShowInteractiveMarkers(
                heightPx = (36f * density).toInt(),
                density = density,
                isEnabled = true,
                isPressed = false,
                resourceEntryName = "seek_bar"
            )
        )
        assertFalse(
            SponsorSeekBarLayoutPolicy.shouldShowInteractiveMarkers(
                heightPx = (36f * density).toInt(),
                density = density,
                isEnabled = true,
                isPressed = true,
                resourceEntryName = "seek_bar"
            )
        )
        assertFalse(
            SponsorSeekBarLayoutPolicy.shouldShowInteractiveMarkers(
                heightPx = (36f * density).toInt(),
                density = density,
                isEnabled = false,
                isPressed = false,
                resourceEntryName = "seek_bar"
            )
        )
        assertFalse(
            SponsorSeekBarLayoutPolicy.shouldShowInteractiveMarkers(
                heightPx = (4f * density).toInt(),
                density = density,
                isEnabled = true,
                isPressed = false,
                resourceEntryName = "seek_bar"
            )
        )
        assertFalse(
            SponsorSeekBarLayoutPolicy.shouldShowInteractiveMarkers(
                heightPx = (24f * density).toInt(),
                density = density,
                isEnabled = true,
                isPressed = false,
                resourceEntryName = "player_bottom_progress"
            )
        )

        // 3. 竖屏同时存在可交互主进度条与全宽底部细条时，主进度条总优先级更高
        val interactivePriority = SponsorSeekBarLayoutPolicy.seekBarCandidatePriority(
            className = "com.bilibili.playerbizcommonv2.widget.seek.v3.PlayerSeekWidget3",
            resourceEntryName = "seek_bar",
            heightPx = (32f * density).toInt(),
            density = density,
            isEnabled = true
        )
        val passiveBottomPriority = SponsorSeekBarLayoutPolicy.seekBarCandidatePriority(
            className = "com.bilibili.playerbizcommonv2.widget.seek.v3.PlayerSeekWidget3",
            resourceEntryName = "bottom_progress",
            heightPx = (4f * density).toInt(),
            density = density,
            isEnabled = true
        )
        assertTrue(interactivePriority > passiveBottomPriority)

        // 4. 横屏挖孔屏左右安全区钳制 + 顶部空间不足翻转下方 + 极端矮屏不越界
        val clampedLeft = SponsorSeekBarLayoutPolicy.clampMarkerLeft(
            centerInRootPx = 12f,
            chipWidthPx = landscape.chipWidthPx,
            safeLeftPx = 96f,
            safeRightPx = 2200f
        )
        assertEquals(96f, clampedLeft, 0.01f)
        val clampedRight = SponsorSeekBarLayoutPolicy.clampMarkerLeft(
            centerInRootPx = 2250f,
            chipWidthPx = landscape.chipWidthPx,
            safeLeftPx = 96f,
            safeRightPx = 2200f
        )
        assertEquals(2200f - landscape.chipWidthPx, clampedRight, 0.01f)

        val above = SponsorSeekBarLayoutPolicy.resolveMarkerVerticalTop(
            trackTopInRoot = 900f,
            trackBottomInRoot = 912f,
            chipHeightPx = landscape.chipHeightPx,
            gapToTrackPx = landscape.gapToTrackPx,
            safeTopPx = 72f,
            safeBottomPx = 1080f,
            density = density
        )
        assertFalse(above.placeBelow)
        assertTrue(above.topPx < 900f)

        val flippedBelow = SponsorSeekBarLayoutPolicy.resolveMarkerVerticalTop(
            trackTopInRoot = 80f,
            trackBottomInRoot = 92f,
            chipHeightPx = landscape.chipHeightPx,
            gapToTrackPx = landscape.gapToTrackPx,
            safeTopPx = 72f,
            safeBottomPx = 1080f,
            density = density
        )
        assertTrue(flippedBelow.placeBelow)
        assertTrue(flippedBelow.topPx > 92f)

        // 5. 离屏视图（滑出底边控制栏或 Story 离屏页）视口相交判定返回 false
        assertTrue(SponsorSeekBarLayoutPolicy.isRectIntersectingViewport(100, 500, 600, 48, 1080, 2400))
        assertFalse(SponsorSeekBarLayoutPolicy.isRectIntersectingViewport(100, 2400, 600, 48, 1080, 2400))
        assertFalse(SponsorSeekBarLayoutPolicy.isRectIntersectingViewport(-700, 500, 600, 48, 1080, 2400))
    }
}

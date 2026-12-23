// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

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
    fun `seekbar candidate policy blocks obfuscated brightness volume and setting sliders across host generations`() {
        val density = 3f
        val rootWidth = 1080

        // 1. 详情页编程式混淆亮度/音量 HUD（8.84~9.22：b0/e0、ws0.v/y、Fu0.D/G、pqq1/dpr1、of12/td22）：
        // 内部仅含无 ID 的 SeekBar / AppCompatSeekBar（120dp x 2dp，无 thumb，父容器为 [ImageView + SeekBar]）。
        val detailBrightnessHud = SponsorSeekBarLayoutPolicy.SeekBarCandidateContext(
            classHierarchy = listOf("android.widget.SeekBar"),
            resourceEntryName = null,
            ancestorClassNames = listOf("pqq1", "android.widget.FrameLayout"),
            widthPx = (120f * density).toInt(),
            heightPx = (2f * density).toInt(),
            rootWidthPx = rootWidth,
            density = density,
            isEnabled = true,
            hasThumb = false,
            hasCompactIconSiblingHudParent = true
        )
        assertTrue(
            "Detail brightness HUD SeekBar must be rejected",
            SponsorSeekBarLayoutPolicy.seekBarCandidatePriority(detailBrightnessHud) < 0
        )

        val detailVolumeHud = SponsorSeekBarLayoutPolicy.SeekBarCandidateContext(
            classHierarchy = listOf("androidx.appcompat.widget.AppCompatSeekBar", "android.widget.SeekBar"),
            resourceEntryName = null,
            ancestorClassNames = listOf("dpr1", "android.widget.FrameLayout"),
            widthPx = (120f * density).toInt(),
            heightPx = (2f * density).toInt(),
            rootWidthPx = rootWidth,
            density = density,
            isEnabled = true,
            hasThumb = false,
            hasCompactIconSiblingHudParent = true
        )
        assertTrue(
            "Detail volume HUD AppCompatSeekBar must be rejected",
            SponsorSeekBarLayoutPolicy.seekBarCandidatePriority(detailVolumeHud) < 0
        )

        // 即使未来某版不再满足紧凑父容器，裸无 ID 或裸 seekbar/seek_bar/progress 的通用滑块也必须一律拒绝
        for (genericId in listOf(null, "seekbar", "seek_bar", "progress", "progressbar", "progress_bar")) {
            assertTrue(
                "Generic SeekBar with id=$genericId must be rejected",
                SponsorSeekBarLayoutPolicy.seekBarCandidateScore("androidx.appcompat.widget.AppCompatSeekBar", genericId) < 0
            )
        }

        // 2. Story 亮度/音量浮层（story_brightness / story_volume：AppCompatSeekBar id="seekbar"，祖先为 StoryPlayerBrightnessWidget / VolumeWidget）
        val storyBrightnessHud = SponsorSeekBarLayoutPolicy.SeekBarCandidateContext(
            classHierarchy = listOf("androidx.appcompat.widget.AppCompatSeekBar", "android.widget.SeekBar"),
            resourceEntryName = "seekbar",
            ancestorClassNames = listOf(
                "androidx.constraintlayout.widget.ConstraintLayout",
                "com.bilibili.video.story.action.volumeAndBright.StoryPlayerBrightnessWidget"
            ),
            ancestorResourceEntryNames = listOf("story_landscape_Bright_layout"),
            widthPx = (120f * density).toInt(),
            heightPx = (2f * density).toInt(),
            rootWidthPx = rootWidth,
            density = density,
            isEnabled = true,
            hasThumb = true,
            isStory = true,
            hasCompactIconSiblingHudParent = true
        )
        assertTrue(
            "Story brightness HUD must be rejected",
            SponsorSeekBarLayoutPolicy.seekBarCandidatePriority(storyBrightnessHud) < 0
        )

        val storyVolumeHud = storyBrightnessHud.copy(
            ancestorClassNames = listOf(
                "androidx.constraintlayout.widget.ConstraintLayout",
                "com.bilibili.video.story.action.volumeAndBright.StoryPlayerVolumeWidget"
            ),
            ancestorResourceEntryNames = listOf("story_landscape_volume_layout")
        )
        assertTrue(
            "Story volume HUD must be rejected",
            SponsorSeekBarLayoutPolicy.seekBarCandidatePriority(storyVolumeHud) < 0
        )

        // 即使未来 Story 亮度/音量容器里的内部滑块被赋予带 story/seek 的 ID，祖先拦截仍必须挡住
        assertTrue(
            "Brightness ancestor must override playback-like child ID",
            SponsorSeekBarLayoutPolicy.seekBarCandidatePriority(
                storyBrightnessHud.copy(resourceEntryName = "story_ctrl_seekbar")
            ) < 0
        )

        // 3. xplayer_media_level_bar233（volume_level / brightness_level）
        assertTrue(
            SponsorSeekBarLayoutPolicy.seekBarCandidatePriority(
                SponsorSeekBarLayoutPolicy.SeekBarCandidateContext(
                    classHierarchy = listOf("android.widget.SeekBar"),
                    resourceEntryName = "brightness_level",
                    ancestorClassNames = listOf("android.widget.LinearLayout", "android.widget.RelativeLayout"),
                    ancestorResourceEntryNames = listOf("brightness_bar", "vertically_bars_group"),
                    widthPx = (120f * density).toInt(),
                    heightPx = (2f * density).toInt(),
                    rootWidthPx = rootWidth,
                    density = density,
                    hasThumb = false,
                    hasCompactIconSiblingHudParent = true
                )
            ) < 0
        )

        // 4. 弹幕/播放设置滑块（8.84~9.22 混淆子类 v2b0 / a3d0 位于 LabelSeekbar / PlayerMinMaxLabelSeekBar 内）
        assertTrue(
            "Obfuscated LabelSeekbar inner slider must be rejected",
            SponsorSeekBarLayoutPolicy.seekBarCandidatePriority(
                SponsorSeekBarLayoutPolicy.SeekBarCandidateContext(
                    classHierarchy = listOf("v2b0", "androidx.appcompat.widget.AppCompatSeekBar"),
                    resourceEntryName = null,
                    ancestorClassNames = listOf("com.bilibili.bplus.baseplus.widget.LabelSeekbar"),
                    widthPx = (240f * density).toInt(),
                    heightPx = (32f * density).toInt(),
                    rootWidthPx = rootWidth,
                    density = density
                )
            ) < 0
        )

        // 5. 其他非主播放进度条：浮窗尺寸、信息流内联、剪辑页、评分条、通用播放器非进度条类
        assertTrue(SponsorSeekBarLayoutPolicy.seekBarCandidateScore("tv.danmaku.bili.ui.floatvideo.SectionedSeekBar", "seekbar") < 0)
        assertTrue(SponsorSeekBarLayoutPolicy.seekBarCandidateScore("com.bilibili.app.comm.list.common.inline.view.InlineGestureSeekBar", "gesture_seek") < 0)
        assertTrue(SponsorSeekBarLayoutPolicy.seekBarCandidateScore("com.bilibili.studio.videoeditor.widgets.PlayerSeekBar", "seek_bar") < 0)
        assertTrue(
            SponsorSeekBarLayoutPolicy.seekBarCandidateScore(
                SponsorSeekBarLayoutPolicy.SeekBarCandidateContext(
                    classHierarchy = listOf("ux8"),
                    isRatingBar = true
                )
            ) < 0
        )
        assertTrue(
            "Generic player package non-seek class must not match via broad package substring",
            SponsorSeekBarLayoutPolicy.seekBarCandidateScore("com.bilibili.playerbizcommon.widget.SomeCustomBar", null) < 0
        )
    }

    @Test
    fun `seekbar candidate policy preserves all legitimate detail story legacy listen and persistent playback seekbars`() {
        val density = 3f

        // 1. PlayerSeekWidget3（含混淆父类 t0r1 / dp12 乃至极端混淆名 vol，且位于 tv.danmaku.biliplayerv2.PlayerContainer 下）
        val detailWidget3 = SponsorSeekBarLayoutPolicy.SeekBarCandidateContext(
            classHierarchy = listOf(
                "com.bilibili.playerbizcommonv2.widget.seek.v3.PlayerSeekWidget3",
                "vol",
                "androidx.appcompat.widget.AppCompatSeekBar",
                "android.widget.SeekBar"
            ),
            resourceEntryName = "gemini_halfscreen_seekbar",
            ancestorClassNames = listOf(
                "com.bilibili.app.gemini.player.widget.HalfControlContainerWidget",
                "tv.danmaku.biliplayerv2.PlayerContainer"
            ),
            ancestorResourceEntryNames = listOf("gemini_halfscreen_container"),
            widthPx = (320f * density).toInt(),
            heightPx = (28f * density).toInt(),
            rootWidthPx = 1080,
            density = density,
            isEnabled = true,
            hasThumb = true
        )
        assertEquals(200, SponsorSeekBarLayoutPolicy.seekBarCandidatePriority(detailWidget3))

        // 2. 9.22.0 真实混淆子类 w6j -> PlayerSeekWidget：通过继承链识别为专用播放进度条
        val obfuscatedPlayerSeekSubclass = SponsorSeekBarLayoutPolicy.SeekBarCandidateContext(
            classHierarchy = listOf(
                "w6j",
                "com.bilibili.playerbizcommon.widget.control.PlayerSeekWidget",
                "androidx.appcompat.widget.AppCompatSeekBar"
            ),
            resourceEntryName = null,
            widthPx = (300f * density).toInt(),
            heightPx = (24f * density).toInt(),
            rootWidthPx = 1080,
            density = density
        )
        assertEquals(190, SponsorSeekBarLayoutPolicy.seekBarCandidatePriority(obfuscatedPlayerSeekSubclass))

        // 3. Story 竖屏/横屏 StorySeekBar
        val storySeekBar = SponsorSeekBarLayoutPolicy.SeekBarCandidateContext(
            classHierarchy = listOf(
                "com.bilibili.video.story.view.StorySeekBar",
                "androidx.appcompat.widget.AppCompatSeekBar"
            ),
            resourceEntryName = "story_landscape_ctrl_seekbar",
            ancestorClassNames = listOf("com.bilibili.video.story.module.StorySeekbarModule"),
            ancestorResourceEntryNames = listOf("story_ctrl_seekbar_layer"),
            widthPx = (600f * density).toInt(),
            heightPx = (44f * density).toInt(),
            rootWidthPx = 2400,
            density = density,
            isStory = true
        )
        assertEquals(200, SponsorSeekBarLayoutPolicy.seekBarCandidatePriority(storySeekBar))

        // 4. Bangumi / 一起看 BangumiSeekBarWidget（即使使用通用 seek_bar ID 也靠专用类命中）
        assertEquals(
            185,
            SponsorSeekBarLayoutPolicy.seekBarCandidatePriority(
                className = "com.bilibili.bangumi.ui.player.seek.BangumiSeekBarWidget",
                resourceEntryName = "seek_bar",
                heightPx = (24f * density).toInt(),
                density = density,
                isEnabled = true
            )
        )

        // 5. 听视频面板（player_listen_mode_panel 的 listen_card_progress 通用 SeekBar）
        val listenBar = SponsorSeekBarLayoutPolicy.SeekBarCandidateContext(
            classHierarchy = listOf("android.widget.SeekBar"),
            resourceEntryName = "listen_card_progress",
            ancestorClassNames = listOf("com.bilibili.magicasakura.widgets.TintConstraintLayout"),
            widthPx = (260f * density).toInt(),
            heightPx = (22f * density).toInt(),
            rootWidthPx = 1080,
            density = density,
            isEnabled = true,
            hasThumb = true
        )
        assertEquals(140, SponsorSeekBarLayoutPolicy.seekBarCandidatePriority(listenBar))

        // 6. 全宽 / 平板分屏常驻底部细进度条（无 thumb、4dp 高，但非紧凑 HUD 且具播放域 ID）
        val persistentPhoneBottom = SponsorSeekBarLayoutPolicy.SeekBarCandidateContext(
            classHierarchy = listOf("android.widget.SeekBar"),
            resourceEntryName = "player_bottom_progress",
            widthPx = 1080,
            heightPx = (4f * density).toInt(),
            rootWidthPx = 1080,
            density = density,
            isEnabled = true,
            hasThumb = false,
            hasCompactIconSiblingHudParent = false
        )
        assertEquals(40, SponsorSeekBarLayoutPolicy.seekBarCandidatePriority(persistentPhoneBottom))

        val persistentTabletSplitBottom = persistentPhoneBottom.copy(
            widthPx = (380f * density).toInt(),
            rootWidthPx = (800f * density).toInt()
        )
        assertEquals(40, SponsorSeekBarLayoutPolicy.seekBarCandidatePriority(persistentTabletSplitBottom))

        // 7. 同名播放域 ID 在非 Story 场景通过、但若被误放进紧凑无滑块亮度/音量浮层结构仍被拦截
        val disguisedHud = persistentPhoneBottom.copy(
            widthPx = (120f * density).toInt(),
            heightPx = (2f * density).toInt(),
            hasCompactIconSiblingHudParent = true
        )
        assertTrue(SponsorSeekBarLayoutPolicy.seekBarCandidatePriority(disguisedHud) < 0)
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

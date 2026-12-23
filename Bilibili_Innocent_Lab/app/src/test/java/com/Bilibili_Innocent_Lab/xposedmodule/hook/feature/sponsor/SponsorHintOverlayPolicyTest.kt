// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.sponsor

import com.Bilibili_Innocent_Lab.xposedmodule.runtime.InjectedUiLocale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SponsorHintOverlayPolicyTest {

    @Test
    fun `landscape detail anchors both skip and undo above seekbar at bottom-end with dynamic clearance`() {
        val density = 3f
        val undoLandscape = SponsorHintLayoutPolicy.resolve(
            isStory = false,
            isUndo = true,
            isLandscape = true,
            isRtl = false,
            rootWidthPx = 2400,
            rootHeightPx = 1080,
            insetLeftPx = 96,
            insetRightPx = 48,
            insetTopPx = 0,
            insetBottomPx = 36,
            density = density
        )
        assertEquals(SponsorHintLayoutPolicy.VerticalAlign.BOTTOM, undoLandscape.vertical)
        assertEquals(SponsorHintLayoutPolicy.HorizontalAlign.END, undoLandscape.horizontal)
        assertEquals(48 + 96, undoLandscape.marginStartPx)
        assertEquals(48 + 48, undoLandscape.marginEndPx)
        // 默认 76dp (228px) + insetBottom (36px) = 264px，位于横屏进度条与极简标上方
        assertEquals(228 + 36, undoLandscape.bottomMarginPx)
        assertTrue(undoLandscape.maxTextWidthPx <= (2400 * 0.44f).toInt())

        // 当高控制栏导致进度条/极简标最上沿更高（距顶 760px，即距底 320px）时，动态抬升至 320 + 8dp(24px) = 344px
        val dynamicLift = SponsorHintLayoutPolicy.resolve(
            isStory = false,
            isUndo = false,
            isLandscape = true,
            isRtl = false,
            rootWidthPx = 2400,
            rootHeightPx = 1080,
            insetLeftPx = 96,
            insetRightPx = 48,
            insetTopPx = 0,
            insetBottomPx = 36,
            density = density,
            seekBarOverlayTopPx = 760
        )
        assertEquals(SponsorHintLayoutPolicy.VerticalAlign.BOTTOM, dynamicLift.vertical)
        assertEquals(SponsorHintLayoutPolicy.HorizontalAlign.END, dynamicLift.horizontal)
        assertEquals(320 + 24, dynamicLift.bottomMarginPx)

        // RTL 下左右安全区镜像映射到 start / end
        val rtlLandscape = SponsorHintLayoutPolicy.resolve(
            isStory = false,
            isUndo = true,
            isLandscape = true,
            isRtl = true,
            rootWidthPx = 2400,
            rootHeightPx = 1080,
            insetLeftPx = 96,
            insetRightPx = 48,
            insetTopPx = 0,
            insetBottomPx = 0,
            density = density
        )
        assertEquals(48 + 48, rtlLandscape.marginStartPx)
        assertEquals(48 + 96, rtlLandscape.marginEndPx)
    }

    @Test
    fun `portrait detail anchors both hints directly below video frame on the right and story anchors bottom-end`() {
        val density = 3f
        // 1. 竖屏详情页：实测视频画幅底边（如 730px）生效，紧贴画幅正下方 + 6dp(18px) 靠右
        val portraitMeasuredUndo = SponsorHintLayoutPolicy.resolve(
            isStory = false,
            isUndo = true,
            isLandscape = false,
            isRtl = false,
            rootWidthPx = 1080,
            rootHeightPx = 2400,
            insetLeftPx = 0,
            insetTopPx = 102,
            insetRightPx = 0,
            insetBottomPx = 60,
            density = density,
            playerBottomPx = 730
        )
        assertEquals(SponsorHintLayoutPolicy.VerticalAlign.TOP, portraitMeasuredUndo.vertical)
        assertEquals(SponsorHintLayoutPolicy.HorizontalAlign.END, portraitMeasuredUndo.horizontal)
        assertEquals(730 + 18, portraitMeasuredUndo.topMarginPx)
        assertEquals(0, portraitMeasuredUndo.bottomMarginPx)
        assertEquals(36, portraitMeasuredUndo.marginEndPx)

        // 2. 竖屏详情页手动跳与无实测底边时：回退标准 16:9 画幅（102 + 608 = 710px）+ 6dp(18px)
        val portraitFallbackSkip = SponsorHintLayoutPolicy.resolve(
            isStory = false,
            isUndo = false,
            isLandscape = false,
            isRtl = false,
            rootWidthPx = 1080,
            rootHeightPx = 2400,
            insetLeftPx = 0,
            insetTopPx = 102,
            insetRightPx = 0,
            insetBottomPx = 60,
            density = density,
            playerBottomPx = null
        )
        assertEquals(SponsorHintLayoutPolicy.VerticalAlign.TOP, portraitFallbackSkip.vertical)
        assertEquals(SponsorHintLayoutPolicy.HorizontalAlign.END, portraitFallbackSkip.horizontal)
        assertEquals(102 + 608 + 18, portraitFallbackSkip.topMarginPx)

        // 3. 竖屏样式视频（Story）：手动跳与已跳过均展示在右下角（64dp + insetBottom）
        val storyUndo = SponsorHintLayoutPolicy.resolve(
            isStory = true,
            isUndo = true,
            isLandscape = false,
            isRtl = false,
            rootWidthPx = 1080,
            rootHeightPx = 2400,
            insetLeftPx = 0,
            insetTopPx = 102,
            insetRightPx = 0,
            insetBottomPx = 60,
            density = density
        )
        assertEquals(SponsorHintLayoutPolicy.VerticalAlign.BOTTOM, storyUndo.vertical)
        assertEquals(SponsorHintLayoutPolicy.HorizontalAlign.END, storyUndo.horizontal)
        assertEquals(192 + 60, storyUndo.bottomMarginPx)

        val storySkip = SponsorHintLayoutPolicy.resolve(
            isStory = true,
            isUndo = false,
            isLandscape = false,
            isRtl = false,
            rootWidthPx = 1080,
            rootHeightPx = 2400,
            insetLeftPx = 0,
            insetTopPx = 102,
            insetRightPx = 0,
            insetBottomPx = 60,
            density = density
        )
        assertEquals(SponsorHintLayoutPolicy.VerticalAlign.BOTTOM, storySkip.vertical)
        assertEquals(SponsorHintLayoutPolicy.HorizontalAlign.END, storySkip.horizontal)
        assertEquals(192 + 60, storySkip.bottomMarginPx)
    }

    @Test
    fun `dismissing skip suppresses only current segment until leaving or seeking and dismissing undo ends window`() {
        val video = SponsorVideoId("BV1xx411c7mD", 202L)
        var posMs = 15_000L
        val durationMs = 120_000L
        var nowMs = 1_000L
        var latestHint = SponsorPlaybackController.Hint.NONE
        val diagnostics = mutableListOf<String>()
        val seeks = mutableListOf<Int>()

        val port = object : SponsorPlayerPort {
            override fun valid(video: SponsorVideoId): Boolean = true
            override fun position(): Long = posMs
            override fun duration(): Long = durationMs
            override fun playing(): Boolean = true
            override fun seek(targetMs: Int, valid: () -> Boolean, executing: () -> Unit): Boolean {
                if (!valid()) return false
                executing()
                seeks += targetMs
                return true
            }
        }

        val controller = SponsorPlaybackController(
            video = video,
            automatic = false,
            player = port,
            lookup = { _, deliver ->
                deliver(
                    SponsorFetchResult.Available(
                        listOf(
                            SponsorSegment("s1", 10_000L, 30_000L, durationMs),
                            SponsorSegment("s2", 60_000L, 80_000L, durationMs)
                        )
                    )
                )
                SponsorSegmentRepository.Ticket {}
            },
            main = { it() },
            after = { _, _ -> SponsorSegmentRepository.Ticket {} },
            now = { nowMs },
            hint = { latestHint = it },
            applied = {},
            diagnostic = { key, detail -> diagnostics += "$key:$detail" }
        )

        controller.start()
        assertEquals(SponsorPlaybackController.Hint.SKIP, latestHint)

        // 1. 点击「×」关闭手动跳过提示：在同一商单段内持续刷新不再复现
        controller.dismissHint()
        assertEquals(SponsorPlaybackController.Hint.NONE, latestHint)
        assertTrue("hint.dismissed:skip" in diagnostics)
        posMs = 20_000L
        nowMs += 1_000L
        controller.refresh()
        assertEquals(SponsorPlaybackController.Hint.NONE, latestHint)

        // 2. 离开该商单段再进入第二段后，手动跳过提示恢复正常
        posMs = 35_000L
        controller.refresh()
        assertEquals(SponsorPlaybackController.Hint.NONE, latestHint)
        posMs = 65_000L
        controller.refresh()
        assertEquals(SponsorPlaybackController.Hint.SKIP, latestHint)

        // 3. 手动跳过后弹出「已跳过商单 · 撤销」提示；点击「×」立即结束撤销窗口且不再复现
        controller.skip()
        posMs = 80_000L
        nowMs += 200L
        controller.seekCompleted()
        assertEquals(SponsorPlaybackController.Hint.UNDO, latestHint)

        controller.dismissHint()
        assertEquals(SponsorPlaybackController.Hint.NONE, latestHint)
        assertTrue("hint.dismissed:undo" in diagnostics)
        nowMs += 500L
        controller.refresh()
        assertEquals(SponsorPlaybackController.Hint.NONE, latestHint)
        controller.undo()
        assertEquals(1, seeks.size)
    }

    @Test
    fun `dismiss hint accessibility label follows injected locale`() {
        assertEquals(
            "Dismiss",
            InjectedUiLocale.messages(null, InjectedUiLocale.TAG_ENGLISH).sponsorDismissHint
        )
        assertEquals(
            "关闭提示",
            InjectedUiLocale.messages(null, InjectedUiLocale.TAG_SIMPLIFIED_CHINESE).sponsorDismissHint
        )
        assertEquals(
            "關閉提示",
            InjectedUiLocale.messages(null, InjectedUiLocale.TAG_TRADITIONAL_CHINESE).sponsorDismissHint
        )
    }
}

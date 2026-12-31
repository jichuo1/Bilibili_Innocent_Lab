// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.Bilibili_Innocent_Lab.xposedmodule.hook.hostui.overlays

import android.view.View
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.ComposeTouchAnchorTracker
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 自由复制气泡平板横屏分栏、Compose 整栏锚点与实测宽度定位行为单测（Issue #63）。
 */
class HostCopyBubblePlacementTest {

    @Test
    fun `maxContentWidth caps wide tablet landscape while preserving narrow phone proportion`() {
        // 手机竖屏 1080px @ 2.75x (~392dp)：72% = 777px < 360dp (990px)，保持原比例不变。
        assertEquals(777, HostCopyBubblePlacement.maxContentWidth(safeWidth = 1080, density = 2.75f))
        // 平板横屏 3200px @ 2.75x (~1163dp)：上限收敛至 360dp (990px)，不再拉伸到 2304px 跨栏覆盖播放器。
        assertEquals(990, HostCopyBubblePlacement.maxContentWidth(safeWidth = 3200, density = 2.75f))
        // 平板横屏独立评论分栏（宽 1031px，含内外留白 143px）：再收口至分栏净宽 888px，确保超长评论不盖视频。
        assertEquals(
            888,
            HostCopyBubblePlacement.maxContentWidth(
                safeWidth = 3200,
                density = 2.75f,
                anchorWidth = 1031,
                chromeHorizontal = 143
            )
        )
        // 窄小控件（例如宽 160px 短评论/按钮）绝不被错误压窄。
        assertEquals(
            990,
            HostCopyBubblePlacement.maxContentWidth(
                safeWidth = 3200,
                density = 2.75f,
                anchorWidth = 160,
                chromeHorizontal = 143
            )
        )
        // 极端非法宽度保护
        assertEquals(1, HostCopyBubblePlacement.maxContentWidth(safeWidth = 0, density = 2.75f))
    }

    @Test
    fun `tablet landscape right split pane compose comment lands directly below touched comment`() {
        // 复现 Issue #63 实机场景：3200x2136 @ 2.75x，左视频 0..2168，右评论栏 Compose 容器 2169..3200 x 0..2136。
        val density = 2.75f
        val margin = (8 * density).toInt()
        val gap = (4 * density).toInt()
        val lead = (16 * density).toInt()
        val tailWidth = (12 * density).toInt().toFloat()
        val radius = 14f * density
        val touchHalfHeight = (HostCopyBubblePlacement.TOUCH_ANCHOR_HALF_HEIGHT_DP * density).toInt()

        val result = HostCopyBubblePlacement.resolve(
            anchorX = 2169,
            anchorY = 0,
            anchorWidth = 1031,
            anchorHeight = 2136,
            shown = true,
            bubbleWidth = 467,
            bubbleHeight = 140,
            screenWidth = 3200,
            screenHeight = 2136,
            lead = lead,
            gap = gap,
            margin = margin,
            tailWidth = tailWidth,
            cornerRadius = radius,
            safeTop = 90,
            touchX = 2500f,
            touchY = 485f,
            touchHalfHeight = touchHalfHeight,
            preferTouchAnchor = true
        )

        // 严格留在右侧评论分栏 [2169 + margin, 3200 - margin - 467]，不再偏到左侧视频区 x=775。
        assertTrue("气泡左边缘应在右侧评论栏内，实际 x=${result.x}", result.x >= 2169f + margin)
        assertTrue("气泡右边缘不应溢出屏幕，实际 right=${result.x + 467f}", result.x + 467f <= 3200f - margin)
        assertEquals(2500f - 467f / 2f, result.x, 1f)

        // 紧贴被长按评论下方，不再跳到状态栏底部 y=112。
        assertTrue(result.placedBelow)
        assertTrue("气泡应紧贴触点下方，实际 y=${result.y}", result.y in 520f..570f)

        // 箭头准确指向实际触点中心（467px 气泡正中），而非基于 2403px 上限算出的错位偏移。
        val tailMin = tailWidth / 2f + radius
        assertTrue(result.tailOffset in tailMin..(467f - tailMin))
        assertEquals(2500f - result.x, result.tailOffset, 1f)
    }

    @Test
    fun `tablet landscape long comment stays inside right split pane without drifting onto video`() {
        val density = 2.75f
        val margin = (8 * density).toInt()
        val result = HostCopyBubblePlacement.resolve(
            anchorX = 2169,
            anchorY = 0,
            anchorWidth = 1031,
            anchorHeight = 2136,
            shown = true,
            bubbleWidth = 980,
            bubbleHeight = 320,
            screenWidth = 3200,
            screenHeight = 2136,
            lead = (16 * density).toInt(),
            gap = (4 * density).toInt(),
            margin = margin,
            tailWidth = (12 * density).toInt().toFloat(),
            cornerRadius = 14f * density,
            safeTop = 90,
            touchX = 2250f,
            touchY = 600f,
            touchHalfHeight = (HostCopyBubblePlacement.TOUCH_ANCHOR_HALF_HEIGHT_DP * density).toInt(),
            preferTouchAnchor = true
        )

        assertTrue("长评论气泡仍应约束在右分栏内，实际 x=${result.x}", result.x >= 2169f + margin)
        assertTrue(result.x + 980f <= 3200f - margin)
        assertTrue(result.placedBelow)
    }

    @Test
    fun `oversized compose anchor without touch point falls back inside anchor pane instead of top left`() {
        val result = HostCopyBubblePlacement.resolve(
            anchorX = 2169,
            anchorY = 0,
            anchorWidth = 1031,
            anchorHeight = 2136,
            shown = true,
            bubbleWidth = 467,
            bubbleHeight = 140,
            screenWidth = 3200,
            screenHeight = 2136,
            lead = 44,
            gap = 11,
            margin = 22,
            tailWidth = 33f,
            cornerRadius = 38.5f,
            safeTop = 90,
            preferTouchAnchor = true
        )

        assertTrue("无触点回退也必须留在右分栏内，实际 x=${result.x}", result.x >= 2169f + 22f)
        assertTrue("无触点回退不应贴死状态栏顶边，实际 y=${result.y}", result.y > 300f)
        assertFalse("无明确上方锚点时不绘制悬空上箭头", result.placedBelow)
    }

    @Test
    fun `normal right-side view anchor uses measured bubble width instead of maxBubbleWidth`() {
        // 旧逻辑用 maxBubbleWidth=2403 会把短气泡向左猛推到 775；实测宽 420 应贴着锚点左对齐。
        val result = HostCopyBubblePlacement.resolve(
            anchorX = 2320,
            anchorY = 460,
            anchorWidth = 380,
            anchorHeight = 56,
            shown = true,
            bubbleWidth = 420,
            bubbleHeight = 140,
            screenWidth = 3200,
            screenHeight = 2136,
            lead = 44,
            gap = 11,
            margin = 22,
            tailWidth = 33f,
            cornerRadius = 38.5f,
            safeTop = 90
        )

        assertEquals(2320f - 44f, result.x, 0f)
        assertEquals(460f + 56f + 11f, result.y, 0f)
        assertTrue(result.placedBelow)
        assertEquals((2320f + 190f) - result.x, result.tailOffset, 0.5f)
    }

    @Test
    fun `portrait phone compose comment flips cleanly above touch near bottom and disables top arrow`() {
        val result = HostCopyBubblePlacement.resolve(
            anchorX = 0,
            anchorY = 700,
            anchorWidth = 1080,
            anchorHeight = 1700,
            shown = true,
            bubbleWidth = 600,
            bubbleHeight = 220,
            screenWidth = 1080,
            screenHeight = 2400,
            lead = 44,
            gap = 11,
            margin = 22,
            tailWidth = 33f,
            cornerRadius = 38.5f,
            safeTop = 100,
            safeBottom = 80,
            touchX = 480f,
            touchY = 1860f,
            touchHalfHeight = 50,
            preferTouchAnchor = true
        )

        assertFalse("底部空间不足时翻到触点上方且隐藏指向空白处的顶部箭头", result.placedBelow)
        assertTrue("气泡应位于触点上方区域，实际 y=${result.y}", result.y + 220f <= 1920f)
        assertTrue(result.y >= 122f)
    }

    @Test
    fun `compose touch anchor tracker isolates anchor identity and enforces freshness window`() {
        ComposeTouchAnchorTracker.clear()
        val anchorA = object : View(null) {}
        val anchorB = object : View(null) {}

        ComposeTouchAnchorTracker.recordCoordinates(
            view = anchorA,
            downTime = 100L,
            localX = 331f,
            localY = 485f,
            rawX = 2500f,
            rawY = 485f,
            nowMs = 1_000L
        )

        val hit = ComposeTouchAnchorTracker.readFor(anchorA, nowMs = 1_450L)
        assertNotNull(hit)
        assertEquals(331f, hit!!.localX, 0f)
        assertEquals(485f, hit.localY, 0f)

        // 另一视图不可误用旧触点
        assertNull(ComposeTouchAnchorTracker.readFor(anchorB, nowMs = 1_450L))
        // 超出时效窗口自动失效
        assertNull(ComposeTouchAnchorTracker.readFor(anchorA, nowMs = 1_000L + ComposeTouchAnchorTracker.FRESHNESS_MS + 1L))
        // 非有限坐标拒绝污染
        ComposeTouchAnchorTracker.recordCoordinates(
            view = anchorB,
            downTime = 200L,
            localX = Float.NaN,
            localY = 10f,
            rawX = 10f,
            rawY = 10f,
            nowMs = 2_000L
        )
        assertNull(ComposeTouchAnchorTracker.readFor(anchorB, nowMs = 2_100L))
        ComposeTouchAnchorTracker.clear()
    }
}

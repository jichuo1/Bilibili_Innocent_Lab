package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.livepip

import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.livepip.LivePipEdgeHidePolicy.EdgeSide
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.livepip.LivePipEdgeHidePolicy.HandleReleaseAction
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.livepip.LivePipEdgeHidePolicy.WindowBounds
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LivePipEdgeHidePolicyTest {
    private val portraitBounds = WindowBounds(
        screenWidth = 1080,
        screenHeight = 2400,
        safeLeft = 0,
        safeTop = 108,
        safeRight = 0,
        safeBottom = 48
    )

    private val landscapeCutoutLeftBounds = WindowBounds(
        screenWidth = 2400,
        screenHeight = 1080,
        safeLeft = 112,
        safeTop = 0,
        safeRight = 0,
        safeBottom = 48
    )

    private val windowW = 480
    private val windowH = 270
    private val peekPx = 78
    private val edgeMarginPx = 36
    private val vertMarginPx = 36
    private val flingPx = 2550f
    private val cancelInwardPx = 150f

    @Test
    fun `stashed and expanded positions respect screen edges and landscape display cutouts`() {
        assertEquals(78 - 480, LivePipEdgeHidePolicy.stashedX(EdgeSide.LEFT, windowW, portraitBounds, peekPx))
        assertEquals(1080 - 78, LivePipEdgeHidePolicy.stashedX(EdgeSide.RIGHT, windowW, portraitBounds, peekPx))
        assertEquals(36, LivePipEdgeHidePolicy.expandedX(EdgeSide.LEFT, windowW, portraitBounds, edgeMarginPx))
        assertEquals(1080 - 36 - 480, LivePipEdgeHidePolicy.expandedX(EdgeSide.RIGHT, windowW, portraitBounds, edgeMarginPx))

        // 横屏左侧挖孔时，拉手应停在安全左边界内侧而不是埋进挖孔区。
        assertEquals(
            112 + 78 - 480,
            LivePipEdgeHidePolicy.stashedX(EdgeSide.LEFT, windowW, landscapeCutoutLeftBounds, peekPx)
        )
        assertEquals(
            112 + 36,
            LivePipEdgeHidePolicy.expandedX(EdgeSide.LEFT, windowW, landscapeCutoutLeftBounds, edgeMarginPx)
        )
    }

    @Test
    fun `drop target requires overshoot ratio or outward fling and honors inward cancel`() {
        // 未越界或轻微贴边不触发隐藏。
        assertNull(
            LivePipEdgeHidePolicy.resolveDropTarget(0, 0f, windowW, portraitBounds, flingPx, cancelInwardPx)
        )
        assertNull(
            LivePipEdgeHidePolicy.resolveDropTarget(-120, -200f, windowW, portraitBounds, flingPx, cancelInwardPx)
        )

        // 右侧拖出 >= 35%（168px）无反向速度 -> 贴右侧隐藏。
        val rightThresholdX = 1080 - 480 + 168
        assertEquals(
            EdgeSide.RIGHT,
            LivePipEdgeHidePolicy.resolveDropTarget(rightThresholdX, 0f, windowW, portraitBounds, flingPx, cancelInwardPx)
        )

        // 虽然已拖出 45%，但用户正在明显向左回拉 -> 取消隐藏。
        assertNull(
            LivePipEdgeHidePolicy.resolveDropTarget(rightThresholdX + 60, -260f, windowW, portraitBounds, flingPx, cancelInwardPx)
        )

        // 左侧只拖出 15% 但快速向左轻甩 -> 触发贴左侧隐藏。
        val leftFlingX = -(480 * 0.15f).toInt()
        assertEquals(
            EdgeSide.LEFT,
            LivePipEdgeHidePolicy.resolveDropTarget(leftFlingX, -3000f, windowW, portraitBounds, flingPx, cancelInwardPx)
        )

        // 左侧只拖出 5%，即便速度很大也避免误触。
        assertNull(
            LivePipEdgeHidePolicy.resolveDropTarget(-24, -4000f, windowW, portraitBounds, flingPx, cancelInwardPx)
        )
    }

    @Test
    fun `visual reveal finishes before full expand so live video never leaves a blank gap`() {
        assertEquals(1f, LivePipEdgeHidePolicy.handleAlpha(0f), 0.001f)
        assertEquals(78f, LivePipEdgeHidePolicy.childShiftDeltaX(EdgeSide.RIGHT, peekPx, 0f), 0.001f)
        assertEquals(-78f, LivePipEdgeHidePolicy.childShiftDeltaX(EdgeSide.LEFT, peekPx, 0f), 0.001f)

        // 展开到 35% 时拉手已完全淡出、宿主画面完全归位。
        assertEquals(0f, LivePipEdgeHidePolicy.handleAlpha(0.35f), 0.001f)
        assertEquals(0f, LivePipEdgeHidePolicy.childShiftDeltaX(EdgeSide.RIGHT, peekPx, 0.35f), 0.001f)
        assertEquals(0f, LivePipEdgeHidePolicy.childShiftDeltaX(EdgeSide.LEFT, peekPx, 0.35f), 0.001f)
        assertEquals(0f, LivePipEdgeHidePolicy.handleAlpha(1f), 0.001f)
    }

    @Test
    fun `handle release expands on outward drag or fling and re-stashes otherwise`() {
        val stashedRight = LivePipEdgeHidePolicy.stashedX(EdgeSide.RIGHT, windowW, portraitBounds, peekPx)
        val expandedRight = LivePipEdgeHidePolicy.expandedX(EdgeSide.RIGHT, windowW, portraitBounds, edgeMarginPx)

        // 拉出不足 25% 且无高速甩出 -> 回弹收起。
        val smallPull = stashedRight + ((expandedRight - stashedRight) * 0.15f).toInt()
        assertEquals(
            HandleReleaseAction.STASH,
            LivePipEdgeHidePolicy.resolveHandleRelease(
                EdgeSide.RIGHT, smallPull, 0f, windowW, portraitBounds, peekPx, edgeMarginPx, flingPx
            )
        )

        // 拉出 >= 25% -> 展开。
        val widePull = stashedRight + ((expandedRight - stashedRight) * 0.30f).toInt()
        assertEquals(
            HandleReleaseAction.EXPAND,
            LivePipEdgeHidePolicy.resolveHandleRelease(
                EdgeSide.RIGHT, widePull, 0f, windowW, portraitBounds, peekPx, edgeMarginPx, flingPx
            )
        )

        // 拉出很少但向左快速甩出 -> 展开。
        assertEquals(
            HandleReleaseAction.EXPAND,
            LivePipEdgeHidePolicy.resolveHandleRelease(
                EdgeSide.RIGHT, smallPull, -3200f, windowW, portraitBounds, peekPx, edgeMarginPx, flingPx
            )
        )

        // 拉出很多但向右甩回边缘 -> 收起。
        assertEquals(
            HandleReleaseAction.STASH,
            LivePipEdgeHidePolicy.resolveHandleRelease(
                EdgeSide.RIGHT, widePull, 3200f, windowW, portraitBounds, peekPx, edgeMarginPx, flingPx
            )
        )
    }

    @Test
    fun `vertical clamping and rotation fraction preserve safe position across portrait landscape and foldables`() {
        val minY = LivePipEdgeHidePolicy.minSafeY(portraitBounds, vertMarginPx)
        val maxY = LivePipEdgeHidePolicy.maxSafeY(windowH, portraitBounds, vertMarginPx)
        assertEquals(144, minY)
        assertEquals(2400 - 48 - 36 - 270, maxY)
        assertEquals(minY, LivePipEdgeHidePolicy.clampY(-100, windowH, portraitBounds, vertMarginPx))
        assertEquals(maxY, LivePipEdgeHidePolicy.clampY(9999, windowH, portraitBounds, vertMarginPx))

        val midY = (minY + maxY) / 2
        val frac = LivePipEdgeHidePolicy.yFraction(midY, windowH, portraitBounds, vertMarginPx)
        assertEquals(0.5f, frac, 0.01f)

        val rotatedY = LivePipEdgeHidePolicy.yFromFraction(frac, windowH, landscapeCutoutLeftBounds, vertMarginPx)
        val landMin = LivePipEdgeHidePolicy.minSafeY(landscapeCutoutLeftBounds, vertMarginPx)
        val landMax = LivePipEdgeHidePolicy.maxSafeY(windowH, landscapeCutoutLeftBounds, vertMarginPx)
        assertTrue(rotatedY in landMin..landMax)
        assertEquals((landMin + landMax) / 2, rotatedY)

        // 窗口比可用高度还高时不得崩溃或产生倒挂区间。
        val tinyBounds = WindowBounds(screenWidth = 600, screenHeight = 300, safeTop = 40, safeBottom = 20)
        val centered = LivePipEdgeHidePolicy.clampY(999, 400, tinyBounds, 36)
        assertEquals(-40, centered)
    }

    @Test
    fun `clampRestoredOnAttach rescues windows persisted off-screen without disturbing normal positions`() {
        assertNull(
            LivePipEdgeHidePolicy.clampRestoredOnAttach(
                x = 500, y = 400, windowWidth = windowW, windowHeight = windowH,
                bounds = portraitBounds, edgeMarginPx = edgeMarginPx,
                verticalMarginPx = vertMarginPx, minVisiblePx = 120
            )
        )
        val rescuedLeft = LivePipEdgeHidePolicy.clampRestoredOnAttach(
            x = -410, y = 20, windowWidth = windowW, windowHeight = windowH,
            bounds = portraitBounds, edgeMarginPx = edgeMarginPx,
            verticalMarginPx = vertMarginPx, minVisiblePx = 120
        )
        assertNotNull(rescuedLeft)
        assertEquals(36 to 144, rescuedLeft)

        val rescuedRight = LivePipEdgeHidePolicy.clampRestoredOnAttach(
            x = 1002, y = 2380, windowWidth = windowW, windowHeight = windowH,
            bounds = portraitBounds, edgeMarginPx = edgeMarginPx,
            verticalMarginPx = vertMarginPx, minVisiblePx = 120
        )
        assertNotNull(rescuedRight)
        assertEquals((1080 - 36 - 480) to (2400 - 48 - 36 - 270), rescuedRight)
    }

    @Test
    fun `handle local position and gesture exclusion rect stay anchored and bounded`() {
        assertEquals(0f, LivePipEdgeHidePolicy.handleLocalX(EdgeSide.RIGHT, windowW, peekPx), 0.001f)
        assertEquals((windowW - peekPx).toFloat(), LivePipEdgeHidePolicy.handleLocalX(EdgeSide.LEFT, windowW, peekPx), 0.001f)

        // 竖屏高小窗（height=900）手势豁免矩形应被限制在 maxHeightPx 内并居中。
        val rectRight = LivePipEdgeHidePolicy.gestureExclusionRect(
            EdgeSide.RIGHT, windowW, 900, peekPx, maxHeightPx = 480
        )
        assertEquals(LivePipEdgeHidePolicy.IntRect(0, 210, 78, 690), rectRight)

        val rectLeft = LivePipEdgeHidePolicy.gestureExclusionRect(
            EdgeSide.LEFT, windowW, 270, peekPx, maxHeightPx = 480
        )
        assertEquals(LivePipEdgeHidePolicy.IntRect(402, 0, 480, 270), rectLeft)
    }

    @Test
    fun `handle drag clamp stays strictly between stashed and expanded bounds on both sides`() {
        val rightStashed = LivePipEdgeHidePolicy.stashedX(EdgeSide.RIGHT, windowW, portraitBounds, peekPx)
        val rightExpanded = LivePipEdgeHidePolicy.expandedX(EdgeSide.RIGHT, windowW, portraitBounds, edgeMarginPx)
        assertEquals(rightExpanded, LivePipEdgeHidePolicy.clampHandleDragX(EdgeSide.RIGHT, 100, windowW, portraitBounds, peekPx, edgeMarginPx))
        assertEquals(rightStashed, LivePipEdgeHidePolicy.clampHandleDragX(EdgeSide.RIGHT, 2000, windowW, portraitBounds, peekPx, edgeMarginPx))

        val leftStashed = LivePipEdgeHidePolicy.stashedX(EdgeSide.LEFT, windowW, portraitBounds, peekPx)
        val leftExpanded = LivePipEdgeHidePolicy.expandedX(EdgeSide.LEFT, windowW, portraitBounds, edgeMarginPx)
        assertEquals(leftStashed, LivePipEdgeHidePolicy.clampHandleDragX(EdgeSide.LEFT, -999, windowW, portraitBounds, peekPx, edgeMarginPx))
        assertEquals(leftExpanded, LivePipEdgeHidePolicy.clampHandleDragX(EdgeSide.LEFT, 999, windowW, portraitBounds, peekPx, edgeMarginPx))
    }

    @Test
    fun `raw horizontal velocity tracker measures screen-space speed and ignores stale samples`() {
        val tracker = LivePipEdgeHidePolicy.RawHorizontalVelocityTracker()
        assertEquals(0f, tracker.velocityPxPerSec(), 0.001f)
        tracker.addSample(0L, 100f)
        assertEquals(0f, tracker.velocityPxPerSec(), 0.001f)

        // 0ms..500ms 停顿后再在 500..550ms 内快速向右滑动 150px -> 应只取最近 120ms 窗口得 +3000 px/s。
        tracker.addSample(500L, 100f)
        tracker.addSample(550L, 250f)
        assertEquals(3000f, tracker.velocityPxPerSec(), 1f)

        // 反向甩动向左 -100px / 50ms -> -2000 px/s。
        tracker.reset()
        tracker.addSample(1000L, 600f)
        tracker.addSample(1050L, 500f)
        assertEquals(-2000f, tracker.velocityPxPerSec(), 1f)

        // 覆盖环形缓冲超过容量后仍能正确计算速度。
        tracker.reset()
        for (i in 0..12) {
            tracker.addSample(i * 16L, i * 32f)
        }
        assertEquals(2000f, tracker.velocityPxPerSec(), 1f)
    }
}

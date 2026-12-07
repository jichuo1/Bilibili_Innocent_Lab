package com.Bilibili_Innocent_Lab.xposedmodule.ui.overlay

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.hypot

class ReplyTopologyDragFlingPolicyTest {

    @Test
    fun resolvesVerticalAndDiagonalFlingWithinBounds() {
        val vertical = ReplyTopologyDragFlingPolicy.resolveVelocity(
            rawVx = 0f,
            rawVy = 1600f,
            currentX = 200f,
            currentY = 400f,
            minX = 20f,
            maxX = 600f,
            minY = 80f,
            maxY = 1200f,
            minFlingVelocity = 150f,
            maxFlingVelocity = 8000f
        )
        assertTrue(vertical.isActive)
        assertEquals(0, vertical.vx)
        assertEquals(1600, vertical.vy)

        // 对角超速时按合速度等比缩放，保留方向。
        val diagonal = ReplyTopologyDragFlingPolicy.resolveVelocity(
            rawVx = 6000f,
            rawVy = 8000f,
            currentX = 200f,
            currentY = 400f,
            minX = 20f,
            maxX = 600f,
            minY = 80f,
            maxY = 1200f,
            minFlingVelocity = 150f,
            maxFlingVelocity = 5000f
        )
        assertTrue(diagonal.isActive)
        assertEquals(3000, diagonal.vx)
        assertEquals(4000, diagonal.vy)
        assertEquals(5000.0, hypot(diagonal.vx.toDouble(), diagonal.vy.toDouble()), 1.5)
    }

    @Test
    fun zeroesOutPinnedAxisWhilePreservingFreeAxis() {
        val alongLeftEdge = ReplyTopologyDragFlingPolicy.resolveVelocity(
            rawVx = -1200f,
            rawVy = 1400f,
            currentX = 20f,
            currentY = 300f,
            minX = 20f,
            maxX = 600f,
            minY = 80f,
            maxY = 1200f,
            minFlingVelocity = 150f,
            maxFlingVelocity = 8000f
        )
        assertTrue(alongLeftEdge.isActive)
        assertEquals(0, alongLeftEdge.vx)
        assertEquals(1400, alongLeftEdge.vy)

        val pinnedCorner = ReplyTopologyDragFlingPolicy.resolveVelocity(
            rawVx = 900f,
            rawVy = 900f,
            currentX = 600f,
            currentY = 1200f,
            minX = 20f,
            maxX = 600f,
            minY = 80f,
            maxY = 1200f,
            minFlingVelocity = 150f,
            maxFlingVelocity = 8000f
        )
        assertFalse(pinnedCorner.isActive)
        assertEquals(ReplyTopologyDragFlingPolicy.ZERO, pinnedCorner)
    }

    @Test
    fun rejectsBelowThresholdInvalidBoundsAndNonFiniteValues() {
        assertEquals(
            ReplyTopologyDragFlingPolicy.ZERO,
            ReplyTopologyDragFlingPolicy.resolveVelocity(
                rawVx = 80f,
                rawVy = 100f,
                currentX = 200f,
                currentY = 400f,
                minX = 20f,
                maxX = 600f,
                minY = 80f,
                maxY = 1200f,
                minFlingVelocity = 150f,
                maxFlingVelocity = 8000f
            )
        )
        assertEquals(
            ReplyTopologyDragFlingPolicy.ZERO,
            ReplyTopologyDragFlingPolicy.resolveVelocity(
                rawVx = Float.NaN,
                rawVy = 1200f,
                currentX = 200f,
                currentY = 400f,
                minX = 20f,
                maxX = 600f,
                minY = 80f,
                maxY = 1200f,
                minFlingVelocity = 150f,
                maxFlingVelocity = 8000f
            )
        )
        assertEquals(
            ReplyTopologyDragFlingPolicy.ZERO,
            ReplyTopologyDragFlingPolicy.resolveVelocity(
                rawVx = 0f,
                rawVy = 1200f,
                currentX = 200f,
                currentY = 400f,
                minX = 600f,
                maxX = 20f,
                minY = 80f,
                maxY = 1200f,
                minFlingVelocity = 150f,
                maxFlingVelocity = 8000f
            )
        )
    }
}

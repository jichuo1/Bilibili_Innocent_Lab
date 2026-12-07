package com.Bilibili_Innocent_Lab.xposedmodule.ui.overlay

import kotlin.math.hypot
import kotlin.math.roundToInt

/**
 * 回复脉络悬浮窗标题栏拖拽松手后的边界内惯性速度裁决，无 Android 依赖以便 JVM 直测。
 */
internal object ReplyTopologyDragFlingPolicy {

    data class FlingVelocity(val vx: Int, val vy: Int) {
        val isActive: Boolean get() = vx != 0 || vy != 0
    }

    fun resolveVelocity(
        rawVx: Float,
        rawVy: Float,
        currentX: Float,
        currentY: Float,
        minX: Float,
        maxX: Float,
        minY: Float,
        maxY: Float,
        minFlingVelocity: Float,
        maxFlingVelocity: Float
    ): FlingVelocity {
        if (!rawVx.isFinite() || !rawVy.isFinite()) return ZERO
        if (!minFlingVelocity.isFinite() || !maxFlingVelocity.isFinite()) return ZERO
        if (minFlingVelocity < 0f || maxFlingVelocity <= 0f) return ZERO
        if (maxX < minX || maxY < minY) return ZERO

        val vx = when {
            rawVx < 0f && currentX <= minX -> 0.0
            rawVx > 0f && currentX >= maxX -> 0.0
            else -> rawVx.toDouble()
        }
        val vy = when {
            rawVy < 0f && currentY <= minY -> 0.0
            rawVy > 0f && currentY >= maxY -> 0.0
            else -> rawVy.toDouble()
        }
        val speed = hypot(vx, vy)
        if (!speed.isFinite() || speed < minFlingVelocity.toDouble()) return ZERO
        val maxSpeed = maxFlingVelocity.toDouble()
        val scale = if (speed > maxSpeed) maxSpeed / speed else 1.0
        return FlingVelocity((vx * scale).roundToInt(), (vy * scale).roundToInt())
    }

    val ZERO = FlingVelocity(0, 0)
}

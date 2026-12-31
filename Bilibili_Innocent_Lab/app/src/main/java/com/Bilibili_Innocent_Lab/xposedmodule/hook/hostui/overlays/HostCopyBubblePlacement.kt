// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.Bilibili_Innocent_Lab.xposedmodule.hook.hostui.overlays

/**
 * 自由复制气泡定位策略（纯数学，无 Android 依赖，可在 JVM 直接验证）：
 * - 窄屏保留原有左对齐、底部 20% 留白与失效锚点回退；
 * - 宽屏 / 平板横屏分栏限制可读最大宽度，并按实测气泡宽高（而非最大上限宽度）计算水平位置与箭头偏移；
 * - 覆盖整块面板的超大锚点（如 Compose `AndroidComposeView` 或超长简介容器）优先锚定实际长按触点并约束在分栏可见区域内。
 */
internal object HostCopyBubblePlacement {
    internal const val MAX_READABLE_CONTENT_DP = 360f
    internal const val MIN_SPLIT_PANE_WIDTH_DP = 260f
    internal const val SPLIT_PANE_MAX_SCREEN_RATIO = 0.85f
    internal const val TOUCH_ANCHOR_HALF_HEIGHT_DP = 18f
    internal const val OVERSIZED_ANCHOR_HEIGHT_RATIO = 0.42f

    internal data class Result(
        val x: Float,
        val y: Float,
        val tailOffset: Float,
        val placedBelow: Boolean
    )

    fun maxContentWidth(
        safeWidth: Int,
        density: Float,
        anchorWidth: Int = 0,
        chromeHorizontal: Int = 0
    ): Int {
        val clampedSafe = safeWidth.coerceAtLeast(0)
        val proportional = (clampedSafe * .72f).toInt()
        val hasDensity = density.isFinite() && density > 0f
        val readableCap = if (hasDensity) {
            (MAX_READABLE_CONTENT_DP * density).toInt()
        } else {
            proportional
        }
        var cap = minOf(proportional, readableCap)
        // 平板横屏分栏（例如宽 260dp+ 且小于屏宽 85% 的独立评论分栏）进一步收口到分栏净宽，
        // 避免超长多行评论气泡越界盖到左侧视频播放器上；窄小控件与普通竖屏不受影响。
        val minSplitPanePx = if (hasDensity) (MIN_SPLIT_PANE_WIDTH_DP * density).toInt() else 0
        if (anchorWidth > 0 && anchorWidth >= minSplitPanePx &&
            clampedSafe > 0 && anchorWidth < (clampedSafe * SPLIT_PANE_MAX_SCREEN_RATIO).toInt()
        ) {
            val paneInner = anchorWidth - chromeHorizontal.coerceAtLeast(0)
            if (paneInner > 0) {
                cap = minOf(cap, paneInner)
            }
        }
        return cap.coerceAtLeast(1)
    }

    fun left(
        anchorX: Int,
        bubbleMaxWidth: Int,
        screenWidth: Int,
        lead: Int,
        margin: Int,
        safeLeft: Int = 0,
        safeRight: Int = 0
    ): Float {
        val minLeft = safeLeft.coerceAtLeast(0) + margin
        val maxRight = (screenWidth - safeRight.coerceAtLeast(0) - margin).coerceAtLeast(minLeft)
        var x = (anchorX - lead).toFloat()
        if (x + bubbleMaxWidth > maxRight) x = (maxRight - bubbleMaxWidth).toFloat()
        return x.coerceAtLeast(minLeft.toFloat())
    }

    fun top(
        anchorY: Int,
        anchorHeight: Int,
        shown: Boolean,
        bubbleHeight: Int,
        screenHeight: Int,
        gap: Int,
        margin: Int,
        safeTop: Int = 0,
        safeBottom: Int = 0
    ): Float {
        val minTop = safeTop.coerceAtLeast(0) + margin
        val bottomClearance = maxOf(
            screenHeight - (screenHeight * .8f).toInt(),
            safeBottom.coerceAtLeast(0) + margin
        )
        val maxBottom = (screenHeight - bottomClearance).coerceAtLeast(minTop)
        val y = if (shown && anchorY in 0 until screenHeight) anchorY else (screenHeight * .4f).toInt()
        var top = (y + anchorHeight + gap).toFloat()
        if (top + bubbleHeight > maxBottom) top = (y - bubbleHeight - gap).toFloat()
        if (top + bubbleHeight > maxBottom) top = (maxBottom - bubbleHeight).toFloat()
        return top.coerceAtLeast(minTop.toFloat())
    }

    fun resolve(
        anchorX: Int,
        anchorY: Int,
        anchorWidth: Int,
        anchorHeight: Int,
        shown: Boolean,
        bubbleWidth: Int,
        bubbleHeight: Int,
        screenWidth: Int,
        screenHeight: Int,
        lead: Int,
        gap: Int,
        margin: Int,
        tailWidth: Float,
        cornerRadius: Float,
        safeLeft: Int = 0,
        safeTop: Int = 0,
        safeRight: Int = 0,
        safeBottom: Int = 0,
        touchX: Float = Float.NaN,
        touchY: Float = Float.NaN,
        touchHalfHeight: Int = 0,
        preferTouchAnchor: Boolean = false
    ): Result {
        val actualWidth = bubbleWidth.coerceAtLeast(1)
        val actualHeight = bubbleHeight.coerceAtLeast(1)
        val clampedSafeLeft = safeLeft.coerceAtLeast(0)
        val clampedSafeTop = safeTop.coerceAtLeast(0)
        val clampedSafeRight = safeRight.coerceAtLeast(0)
        val clampedSafeBottom = safeBottom.coerceAtLeast(0)
        val minLeft = clampedSafeLeft + margin
        val maxRight = (screenWidth - clampedSafeRight - margin).coerceAtLeast(minLeft)
        val minTop = clampedSafeTop + margin
        val bottomClearance = maxOf(
            screenHeight - (screenHeight * .8f).toInt(),
            clampedSafeBottom + margin
        )
        val maxBottom = (screenHeight - bottomClearance).coerceAtLeast(minTop)
        val safeHeight = (screenHeight - clampedSafeTop - clampedSafeBottom).coerceAtLeast(0)

        val anchorVisible = shown && anchorWidth > 0 && anchorHeight > 0
        val touchSlack = (margin * 2).coerceAtLeast(16).toFloat()
        val hasValidTouch = touchX.isFinite() && touchY.isFinite() &&
            touchX >= 0f && touchX <= screenWidth.toFloat() &&
            touchY >= 0f && touchY <= screenHeight.toFloat() &&
            (!anchorVisible || (
                touchX >= anchorX - touchSlack &&
                    touchX <= anchorX + anchorWidth + touchSlack &&
                    touchY >= anchorY - touchSlack &&
                    touchY <= anchorY + anchorHeight + touchSlack
                ))
        val oversizedAnchor = anchorVisible && safeHeight > 0 &&
            anchorHeight >= (safeHeight * OVERSIZED_ANCHOR_HEIGHT_RATIO).toInt()
        val useTouch = hasValidTouch && (preferTouchAnchor || oversizedAnchor)

        val x: Float
        val targetCenterX: Float
        if (useTouch) {
            targetCenterX = touchX
            val centeredX = touchX - actualWidth / 2f
            val (boundMin, boundMax) = horizontalBounds(
                minLeft = minLeft,
                maxRight = maxRight,
                anchorX = anchorX,
                anchorWidth = anchorWidth,
                anchorVisible = anchorVisible,
                bubbleWidth = actualWidth,
                margin = margin
            )
            x = centeredX.coerceIn(boundMin.toFloat(), boundMax.toFloat())
        } else if (oversizedAnchor) {
            targetCenterX = anchorX + anchorWidth / 2f
            val centeredX = targetCenterX - actualWidth / 2f
            val (boundMin, boundMax) = horizontalBounds(
                minLeft = minLeft,
                maxRight = maxRight,
                anchorX = anchorX,
                anchorWidth = anchorWidth,
                anchorVisible = true,
                bubbleWidth = actualWidth,
                margin = margin
            )
            x = centeredX.coerceIn(boundMin.toFloat(), boundMax.toFloat())
        } else {
            x = left(anchorX, actualWidth, screenWidth, lead, margin, clampedSafeLeft, clampedSafeRight)
            targetCenterX = if (hasValidTouch && anchorWidth > actualWidth) {
                touchX
            } else {
                anchorX + anchorWidth / 2f
            }
        }

        val y: Float
        val placedBelow: Boolean
        if (useTouch) {
            val halo = touchHalfHeight.coerceAtLeast(0)
            val effTop = (touchY.toInt() - halo).coerceIn(0, (screenHeight - 1).coerceAtLeast(0))
            val belowTop = (effTop + halo * 2 + gap).toFloat()
            if (belowTop + actualHeight <= maxBottom) {
                y = belowTop.coerceAtLeast(minTop.toFloat())
                placedBelow = true
            } else {
                val aboveTop = (effTop - actualHeight - gap).toFloat()
                val clampedAbove = if (aboveTop + actualHeight > maxBottom) {
                    (maxBottom - actualHeight).toFloat()
                } else {
                    aboveTop
                }
                y = clampedAbove.coerceAtLeast(minTop.toFloat())
                placedBelow = false
            }
        } else if (oversizedAnchor) {
            val visibleTop = maxOf(anchorY, minTop)
            val visibleBottom = minOf(anchorY + anchorHeight, maxBottom).coerceAtLeast(visibleTop)
            val span = (visibleBottom - visibleTop - actualHeight).coerceAtLeast(0)
            val maxY = (maxBottom - actualHeight).coerceAtLeast(minTop)
            y = (visibleTop + (span * 0.35f).toInt()).coerceIn(minTop, maxY).toFloat()
            placedBelow = false
        } else {
            val anchorInScreen = shown && anchorY in 0 until screenHeight
            val baseY = if (anchorInScreen) anchorY else (screenHeight * .4f).toInt()
            val belowTop = (baseY + anchorHeight + gap).toFloat()
            if (belowTop + actualHeight <= maxBottom) {
                y = belowTop.coerceAtLeast(minTop.toFloat())
                placedBelow = anchorInScreen
            } else {
                val aboveTop = (baseY - actualHeight - gap).toFloat()
                val clampedAbove = if (aboveTop + actualHeight > maxBottom) {
                    (maxBottom - actualHeight).toFloat()
                } else {
                    aboveTop
                }
                y = clampedAbove.coerceAtLeast(minTop.toFloat())
                placedBelow = false
            }
        }

        val tailOffset = computeTailOffset(
            targetCenterX = targetCenterX,
            bubbleLeft = x,
            bubbleWidth = actualWidth,
            tailWidth = tailWidth,
            cornerRadius = cornerRadius
        )
        return Result(x = x, y = y, tailOffset = tailOffset, placedBelow = placedBelow)
    }

    internal fun computeTailOffset(
        targetCenterX: Float,
        bubbleLeft: Float,
        bubbleWidth: Int,
        tailWidth: Float,
        cornerRadius: Float
    ): Float {
        val widthF = bubbleWidth.coerceAtLeast(1).toFloat()
        val tailMin = tailWidth / 2f + cornerRadius
        val tailMax = widthF - tailMin
        return if (tailMin <= tailMax) {
            (targetCenterX - bubbleLeft).coerceIn(tailMin, tailMax)
        } else {
            widthF / 2f
        }
    }

    private fun horizontalBounds(
        minLeft: Int,
        maxRight: Int,
        anchorX: Int,
        anchorWidth: Int,
        anchorVisible: Boolean,
        bubbleWidth: Int,
        margin: Int
    ): Pair<Int, Int> {
        if (anchorVisible) {
            val paneMin = maxOf(minLeft, anchorX + margin)
            val paneMax = minOf(maxRight, anchorX + anchorWidth - margin)
            if (paneMax - paneMin >= bubbleWidth) {
                return paneMin to (paneMax - bubbleWidth)
            }
        }
        val maxLeft = (maxRight - bubbleWidth).coerceAtLeast(minLeft)
        return minLeft to maxLeft
    }
}

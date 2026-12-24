// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.livepip

import kotlin.math.roundToInt

/**
 * 直播小窗贴边隐藏纯几何与手势决策策略（零 Android 依赖，供控制器与 JVM 单测共用）。
 *
 * 所有坐标均以窗口左上角（`Gravity.TOP | Gravity.START`）及安全显示区 inset 为准，
 * 兼容全面屏刘海/打孔、横竖屏旋转、折叠屏尺寸切换与底部手势条。
 */
internal object LivePipEdgeHidePolicy {
    enum class EdgeSide { LEFT, RIGHT }

    enum class HandleReleaseAction { EXPAND, STASH }

    data class WindowBounds(
        val screenWidth: Int,
        val screenHeight: Int,
        val safeLeft: Int = 0,
        val safeTop: Int = 0,
        val safeRight: Int = 0,
        val safeBottom: Int = 0
    ) {
        val isValid: Boolean
            get() = screenWidth > 0 && screenHeight > 0 &&
                screenWidth > safeLeft + safeRight &&
                screenHeight > safeTop + safeBottom
    }

    data class IntRect(
        val left: Int,
        val top: Int,
        val right: Int,
        val bottom: Int
    )

    const val PEEK_WIDTH_DP = 34f
    const val MAX_HANDLE_HEIGHT_DP = 112f
    const val EDGE_MARGIN_DP = 12f
    const val VERTICAL_MARGIN_DP = 12f
    const val CORNER_RADIUS_DP = 14f
    const val STROKE_WIDTH_DP = 0.75f
    const val CHEVRON_STROKE_DP = 2.0f
    const val CHEVRON_HALF_WIDTH_DP = 4.0f
    const val CHEVRON_HALF_HEIGHT_DP = 8.0f
    const val LIVE_DOT_RADIUS_DP = 2.25f
    const val MIN_RESTORED_VISIBLE_DP = 40f
    const val MAX_GESTURE_EXCLUSION_HEIGHT_DP = 160f

    const val HIDE_RATIO_THRESHOLD = 0.35f
    const val FLING_HIDE_MIN_RATIO = 0.12f
    const val EXPAND_RATIO_THRESHOLD = 0.25f
    const val VISUAL_REVEAL_END_PROGRESS = 0.35f

    const val FLING_VELOCITY_DP_PER_SEC = 850f
    const val CANCEL_INWARD_VELOCITY_DP_PER_SEC = 50f
    const val ANIMATION_DURATION_MS = 280L

    /** 贴边收起后的目标窗口 X（确保露出宽 [peekWidthPx] 的拉手，且避开横屏挖孔侧）。 */
    fun stashedX(
        side: EdgeSide,
        windowWidth: Int,
        bounds: WindowBounds,
        peekWidthPx: Int
    ): Int {
        val peek = peekWidthPx.coerceIn(1, windowWidth.coerceAtLeast(1))
        return when (side) {
            EdgeSide.LEFT -> bounds.safeLeft + peek - windowWidth
            EdgeSide.RIGHT -> bounds.screenWidth - bounds.safeRight - peek
        }
    }

    /** 展开停靠的目标窗口 X。 */
    fun expandedX(
        side: EdgeSide,
        windowWidth: Int,
        bounds: WindowBounds,
        edgeMarginPx: Int
    ): Int {
        val minX = bounds.safeLeft + edgeMarginPx
        val maxX = bounds.screenWidth - bounds.safeRight - edgeMarginPx - windowWidth
        if (maxX < minX) {
            return bounds.safeLeft + (bounds.screenWidth - bounds.safeLeft - bounds.safeRight - windowWidth) / 2
        }
        return when (side) {
            EdgeSide.LEFT -> minX
            EdgeSide.RIGHT -> maxX
        }
    }

    fun minSafeY(bounds: WindowBounds, verticalMarginPx: Int): Int =
        bounds.safeTop + verticalMarginPx

    fun maxSafeY(windowHeight: Int, bounds: WindowBounds, verticalMarginPx: Int): Int =
        bounds.screenHeight - bounds.safeBottom - verticalMarginPx - windowHeight

    fun clampY(
        y: Int,
        windowHeight: Int,
        bounds: WindowBounds,
        verticalMarginPx: Int
    ): Int {
        val minY = minSafeY(bounds, verticalMarginPx)
        val maxY = maxSafeY(windowHeight, bounds, verticalMarginPx)
        if (maxY < minY) {
            return bounds.safeTop + (bounds.screenHeight - bounds.safeTop - bounds.safeBottom - windowHeight) / 2
        }
        return y.coerceIn(minY, maxY)
    }

    fun yFraction(
        y: Int,
        windowHeight: Int,
        bounds: WindowBounds,
        verticalMarginPx: Int
    ): Float {
        val minY = minSafeY(bounds, verticalMarginPx)
        val maxY = maxSafeY(windowHeight, bounds, verticalMarginPx)
        val span = maxY - minY
        if (span <= 0) return 0.5f
        return ((y - minY).toFloat() / span.toFloat()).coerceIn(0f, 1f)
    }

    fun yFromFraction(
        fraction: Float,
        windowHeight: Int,
        bounds: WindowBounds,
        verticalMarginPx: Int
    ): Int {
        val minY = minSafeY(bounds, verticalMarginPx)
        val maxY = maxSafeY(windowHeight, bounds, verticalMarginPx)
        if (maxY <= minY) return clampY(minY, windowHeight, bounds, verticalMarginPx)
        return (minY + (maxY - minY) * fraction.coerceIn(0f, 1f)).roundToInt()
    }

    /** 窗口超出指定安全边界的比例 [0, 1]。 */
    fun hiddenRatio(
        side: EdgeSide,
        x: Int,
        windowWidth: Int,
        bounds: WindowBounds
    ): Float {
        if (windowWidth <= 0) return 0f
        val overflow = when (side) {
            EdgeSide.LEFT -> bounds.safeLeft - x
            EdgeSide.RIGHT -> x + windowWidth - (bounds.screenWidth - bounds.safeRight)
        }
        return (overflow.toFloat() / windowWidth.toFloat()).coerceIn(0f, 1f)
    }

    /**
     * 松手时判断是否进入贴边隐藏。
     * - 反向回拉速度超过 [cancelInwardThresholdPxPerSec] 时取消隐藏，尊重用户反悔；
     * - 越界比例 >= [HIDE_RATIO_THRESHOLD] 或甩出速度达标且越界 >= [FLING_HIDE_MIN_RATIO] 时触发贴边。
     */
    fun resolveDropTarget(
        currentX: Int,
        velocityX: Float,
        windowWidth: Int,
        bounds: WindowBounds,
        flingThresholdPxPerSec: Float,
        cancelInwardThresholdPxPerSec: Float
    ): EdgeSide? {
        if (!bounds.isValid || windowWidth <= 0) return null
        val leftRatio = hiddenRatio(EdgeSide.LEFT, currentX, windowWidth, bounds)
        val rightRatio = hiddenRatio(EdgeSide.RIGHT, currentX, windowWidth, bounds)
        val candidate = when {
            leftRatio > 0f && leftRatio >= rightRatio -> EdgeSide.LEFT
            rightRatio > 0f -> EdgeSide.RIGHT
            else -> return null
        }
        return when (candidate) {
            EdgeSide.LEFT -> when {
                velocityX > cancelInwardThresholdPxPerSec -> null
                leftRatio >= HIDE_RATIO_THRESHOLD -> EdgeSide.LEFT
                velocityX <= -flingThresholdPxPerSec && leftRatio >= FLING_HIDE_MIN_RATIO -> EdgeSide.LEFT
                else -> null
            }
            EdgeSide.RIGHT -> when {
                velocityX < -cancelInwardThresholdPxPerSec -> null
                rightRatio >= HIDE_RATIO_THRESHOLD -> EdgeSide.RIGHT
                velocityX >= flingThresholdPxPerSec && rightRatio >= FLING_HIDE_MIN_RATIO -> EdgeSide.RIGHT
                else -> null
            }
        }
    }

    /** 0 = 完全收起贴边，1 = 完全展开。 */
    fun revealProgress(
        side: EdgeSide,
        currentX: Int,
        windowWidth: Int,
        bounds: WindowBounds,
        peekWidthPx: Int,
        edgeMarginPx: Int
    ): Float {
        val stashed = stashedX(side, windowWidth, bounds, peekWidthPx)
        val expanded = expandedX(side, windowWidth, bounds, edgeMarginPx)
        val span = expanded - stashed
        if (span == 0) return 1f
        return ((currentX - stashed).toFloat() / span.toFloat()).coerceIn(0f, 1f)
    }

    /**
     * 拉手与画面交接的归一化进度：在 [0, VISUAL_REVEAL_END_PROGRESS] 内完成淡出与内容归位，
     * 避免拉开途中出现短暂空白间隙。
     */
    fun visualReveal(progress: Float): Float {
        if (VISUAL_REVEAL_END_PROGRESS <= 0f) return 1f
        return (progress.coerceIn(0f, 1f) / VISUAL_REVEAL_END_PROGRESS).coerceIn(0f, 1f)
    }

    /**
     * 收起期间将宿主子视图额外水平移出屏幕安全边界（含横屏挖孔/刘海侧 [cutoutInsetPx]），
     * 防止 SurfaceView / 关闭按钮透过拉手或挖孔条带露边。
     */
    fun childShiftDeltaX(
        side: EdgeSide,
        peekWidthPx: Int,
        progress: Float,
        cutoutInsetPx: Int = 0
    ): Float {
        val factor = 1f - visualReveal(progress)
        val totalShift = (peekWidthPx.coerceAtLeast(0) + cutoutInsetPx.coerceAtLeast(0)) * factor
        return when (side) {
            EdgeSide.LEFT -> -totalShift
            EdgeSide.RIGHT -> totalShift
        }
    }

    /** 拉手胶囊高度：上限 112dp 并始终位于 160dp 系统手势豁免区内，避免竖屏长窗拉手两端被系统返回手势劫持。 */
    fun handleHeight(windowHeight: Int, maxHandleHeightPx: Int): Int {
        if (windowHeight <= 0) return 1
        return minOf(windowHeight, maxHandleHeightPx.coerceAtLeast(1)).coerceAtLeast(1)
    }

    /** 拉手在窗口内的垂直居中偏移。 */
    fun handleLocalY(windowHeight: Int, handleHeightPx: Int): Float =
        ((windowHeight - handleHeightPx) / 2f).coerceAtLeast(0f)

    /** 仅在 `Gravity.TOP` + 绝对 `LEFT`（含 LTR 下 `START` / RTL 下 `END`）坐标系下接管窗口坐标，避免符号反转错乱。 */
    fun isTopLeftGravity(gravity: Int, isRtl: Boolean): Boolean {
        val vertical = gravity and 0x70
        if (vertical != 0x30) return false // Gravity.TOP = 0x30
        val relative = (gravity and 0x00800000) != 0
        val rawHorizontal = gravity and 0x07
        return if (relative) {
            if (isRtl) rawHorizontal == 0x05 else rawHorizontal == 0x03
        } else {
            rawHorizontal == 0x03 // Gravity.LEFT = 0x03
        }
    }

    /** 仅当原窗口既无 `FLAG_LAYOUT_NO_LIMITS` 又无 `FLAG_LAYOUT_IN_SCREEN` 时，窗口 Y 原点才相对状态栏底边偏移 `safeTop`。 */
    fun needsStatusBarOriginOffset(originalFlags: Int, flagNoLimits: Int, flagInScreen: Int): Boolean =
        (originalFlags and flagNoLimits) == 0 && (originalFlags and flagInScreen) == 0

    /**
     * 将 `NO_LIMITS` 全屏坐标系下的 `screenY` 精确换算回普通非 `IN_SCREEN` 窗口坐标系：
     * 先按当前方向全屏安全边界钳位，再扣除当前方向 `safeTop`（不再重复二次叠加 `safeTop` 下界）。
     */
    fun screenYToWindowY(
        screenY: Int,
        windowHeight: Int,
        bounds: WindowBounds,
        verticalMarginPx: Int
    ): Int {
        val clampedScreenY = clampY(screenY, windowHeight, bounds, verticalMarginPx)
        return (clampedScreenY - bounds.safeTop).coerceAtLeast(0)
    }

    fun handleAlpha(progress: Float): Float = 1f - visualReveal(progress)

    /** 拖拽拉手松手后判定展开或回弹贴边。 */
    fun resolveHandleRelease(
        side: EdgeSide,
        currentX: Int,
        velocityX: Float,
        windowWidth: Int,
        bounds: WindowBounds,
        peekWidthPx: Int,
        edgeMarginPx: Int,
        flingThresholdPxPerSec: Float
    ): HandleReleaseAction {
        val outwardFling = when (side) {
            EdgeSide.LEFT -> velocityX >= flingThresholdPxPerSec
            EdgeSide.RIGHT -> velocityX <= -flingThresholdPxPerSec
        }
        if (outwardFling) return HandleReleaseAction.EXPAND
        val inwardFling = when (side) {
            EdgeSide.LEFT -> velocityX <= -flingThresholdPxPerSec
            EdgeSide.RIGHT -> velocityX >= flingThresholdPxPerSec
        }
        if (inwardFling) return HandleReleaseAction.STASH
        val progress = revealProgress(side, currentX, windowWidth, bounds, peekWidthPx, edgeMarginPx)
        return if (progress >= EXPAND_RATIO_THRESHOLD) HandleReleaseAction.EXPAND else HandleReleaseAction.STASH
    }

    /** 拉手在窗口本地坐标内的位置 X。 */
    fun handleLocalX(side: EdgeSide, windowWidth: Int, peekWidthPx: Int): Float =
        when (side) {
            EdgeSide.LEFT -> (windowWidth - peekWidthPx).coerceAtLeast(0).toFloat()
            EdgeSide.RIGHT -> 0f
        }

    /**
     * 避免宿主上次关闭时把贴边坐标持久化，导致重新打开小窗时丢失在屏幕外。
     * 若当前位置已处于可见范围内，返回 null（不干扰宿主初始位置）。
     */
    fun clampRestoredOnAttach(
        x: Int,
        y: Int,
        windowWidth: Int,
        windowHeight: Int,
        bounds: WindowBounds,
        edgeMarginPx: Int,
        verticalMarginPx: Int,
        minVisiblePx: Int,
        usesStatusBarOriginOffset: Boolean = false
    ): Pair<Int, Int>? {
        if (!bounds.isValid || windowWidth <= 0 || windowHeight <= 0) return null
        val visibleXThreshold = minVisiblePx.coerceIn(1, windowWidth)
        val tooFarLeft = x + windowWidth < bounds.safeLeft + visibleXThreshold
        val tooFarRight = x > bounds.screenWidth - bounds.safeRight - visibleXThreshold
        val screenY = if (usesStatusBarOriginOffset) y + bounds.safeTop else y
        val visibleYThreshold = minVisiblePx.coerceIn(1, windowHeight)
        val tooFarTop = screenY + windowHeight < bounds.safeTop + visibleYThreshold
        val tooFarBottom = screenY > bounds.screenHeight - bounds.safeBottom - visibleYThreshold
        if (!tooFarLeft && !tooFarRight && !tooFarTop && !tooFarBottom) return null
        val targetX = when {
            tooFarLeft -> expandedX(EdgeSide.LEFT, windowWidth, bounds, edgeMarginPx)
            tooFarRight -> expandedX(EdgeSide.RIGHT, windowWidth, bounds, edgeMarginPx)
            else -> x
        }
        val targetY = if (usesStatusBarOriginOffset) {
            screenYToWindowY(screenY, windowHeight, bounds, verticalMarginPx)
        } else {
            clampY(y, windowHeight, bounds, verticalMarginPx)
        }
        return targetX to targetY
    }

    /**
     * 贴边态系统返回手势豁免矩形（窗口本地坐标，居中且高度不超过 [maxHeightPx] / Android 200dp 上限）。
     */
    fun gestureExclusionRect(
        side: EdgeSide,
        windowWidth: Int,
        windowHeight: Int,
        peekWidthPx: Int,
        maxHeightPx: Int
    ): IntRect? {
        if (windowWidth <= 0 || windowHeight <= 0 || peekWidthPx <= 0 || maxHeightPx <= 0) return null
        val clampedW = peekWidthPx.coerceAtMost(windowWidth)
        val clampedH = maxHeightPx.coerceAtMost(windowHeight)
        val left = handleLocalX(side, windowWidth, clampedW).roundToInt()
        val top = ((windowHeight - clampedH) / 2).coerceAtLeast(0)
        return IntRect(left, top, left + clampedW, top + clampedH)
    }

    /** 拖拽中拖动拉手时的实时 X 限制：允许在 [stashedX, expandedX] 之间顺滑跟手。 */
    fun clampHandleDragX(
        side: EdgeSide,
        candidateX: Int,
        windowWidth: Int,
        bounds: WindowBounds,
        peekWidthPx: Int,
        edgeMarginPx: Int
    ): Int {
        val stashed = stashedX(side, windowWidth, bounds, peekWidthPx)
        val expanded = expandedX(side, windowWidth, bounds, edgeMarginPx)
        return if (stashed <= expanded) candidateX.coerceIn(stashed, expanded)
        else candidateX.coerceIn(expanded, stashed)
    }

    /**
     * 基于屏幕绝对坐标（`MotionEvent.rawX`）的零分配水平速度估算器。
     *
     * 悬浮窗拖动时窗口本身随手指平移，窗口本地 `event.x` 几乎不动，系统 `VelocityTracker`
     * 直接读取本地坐标会严重低估速度甚至得到 0；改用 `(eventTimeMs, rawX)` 环形缓冲彻底规避。
     */
    class RawHorizontalVelocityTracker {
        private val times = LongArray(CAPACITY)
        private val xs = FloatArray(CAPACITY)
        private var head = 0
        private var count = 0

        fun reset() {
            head = 0
            count = 0
        }

        fun addSample(timeMs: Long, rawX: Float) {
            times[head] = timeMs
            xs[head] = rawX
            head = (head + 1) % CAPACITY
            if (count < CAPACITY) count++
        }

        fun velocityPxPerSec(): Float {
            if (count < 2) return 0f
            val newestIdx = (head - 1 + CAPACITY) % CAPACITY
            val newestTime = times[newestIdx]
            val newestX = xs[newestIdx]
            var oldestIdx = newestIdx
            for (step in 1 until count) {
                val idx = (newestIdx - step + CAPACITY) % CAPACITY
                val dt = newestTime - times[idx]
                if (dt in 0L..MAX_WINDOW_MS) {
                    oldestIdx = idx
                } else {
                    break
                }
            }
            val dt = newestTime - times[oldestIdx]
            if (dt <= 0L) return 0f
            return (newestX - xs[oldestIdx]) * 1000f / dt.toFloat()
        }

        private companion object {
            const val CAPACITY = 8
            const val MAX_WINDOW_MS = 120L
        }
    }
}

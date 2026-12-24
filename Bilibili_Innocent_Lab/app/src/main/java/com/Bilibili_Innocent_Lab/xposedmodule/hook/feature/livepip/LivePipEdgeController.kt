// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.livepip

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Rect
import android.graphics.drawable.Drawable
import android.os.Build
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.WindowManager
import android.view.animation.PathInterpolator
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.livepip.LivePipEdgeHidePolicy.EdgeSide
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.livepip.LivePipEdgeHidePolicy.HandleReleaseAction
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.livepip.LivePipEdgeHidePolicy.RawHorizontalVelocityTracker
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.livepip.LivePipEdgeHidePolicy.WindowBounds
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.HostThreadGuard
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.InjectedUiLocale
import java.lang.ref.WeakReference
import java.util.WeakHashMap
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * 直播小窗单窗口贴边隐藏控制器（主线程专用）。
 *
 * - 零强引用泄漏：静态表为 `WeakHashMap<ViewGroup, LivePipEdgeController>`，控制器内部仅持
 *   `WeakReference<ViewGroup>` / `WeakReference<WindowManager>` / `WeakReference<LivePipEdgeHandleView>`。
 * - 原值按 View 记账：收起时保存各宿主子视图的 `translationX` 增量、可访问性标志、根背景与
 *   `FLAG_LAYOUT_NO_LIMITS` 改动状态，展开或离窗时精确还原。
 * - 零播放中断：不改变 `LivePlayerWindowView` / `SurfaceView` 的尺寸与可见性。
 */
internal class LivePipEdgeController private constructor(
    root: ViewGroup,
    private val onApplied: () -> Unit,
    private val onError: (Throwable) -> Unit
) {
    private enum class State {
        EXPANDED,
        ANIMATING_STASH,
        STASHED,
        DRAGGING_HANDLE,
        ANIMATING_EXPAND
    }

    private enum class HandleDragAxis {
        UNDECIDED,
        HORIZONTAL,
        VERTICAL
    }

    private val rootRef = WeakReference(root)
    private var windowManagerRef = WeakReference<WindowManager>(
        root.context.getSystemService(Context.WINDOW_SERVICE) as? WindowManager
    )
    private var handleViewRef: WeakReference<LivePipEdgeHandleView>? = null

    private var state: State = State.EXPANDED
    private var stashedSide: EdgeSide? = null
    private var savedExpandedX: Int? = null
    private var savedExpandedY: Int? = null
    private var savedYFraction: Float = 0.5f

    private var addedNoLimits = false
    private var savedOriginalFlags: Int? = null
    private var usesStatusBarOriginOffset = false
    private var appliedStatusBarOffset = 0
    private var lastValidBounds: WindowBounds? = null

    private var savedBackgroundOwner = false
    private var savedBackground: Drawable? = null

    // 以每个宿主子视图为弱键记账本会话施加的水平偏移量与原始可访问性状态。
    private val appliedChildShiftX = WeakHashMap<View, Float>()
    private val savedChildA11y = WeakHashMap<View, Int>()

    private var activeAnimator: ValueAnimator? = null
    private var animGeneration = 0

    // 宿主窗口拖拽追踪（使用屏幕绝对坐标 rawX/rawY，ACTION_MOVE 热路径零对象分配）。
    private val hostVelocityTracker = RawHorizontalVelocityTracker()
    private var hostDownRawX = 0f
    private var hostDownRawY = 0f
    private var hostMovedBeyondSlop = false
    private var hostMultiTouch = false
    private var dispatchingSyntheticCancel = false
    private var suppressHostGestureUntilNextDown = false

    // 拉手自身拖拽追踪（使用屏幕绝对坐标 rawX/rawY，规避窗口平移导致的本地坐标漂移）。
    private val handleVelocityTracker = RawHorizontalVelocityTracker()
    private var handleDownRawX = 0f
    private var handleDownRawY = 0f
    private var handleStartLpX = 0
    private var handleStartLpY = 0
    private var handleAxis = HandleDragAxis.UNDECIDED

    // 依赖密度的缓存参数（在 attach 与 configChange 时刷新）。
    private var density = 1f
    private var touchSlop = 16
    private var touchSlopSq = 256f
    private var peekWidthPx = 102
    private var maxHandleHeightPx = 336
    private var edgeMarginPx = 36
    private var verticalMarginPx = 36
    private var flingThresholdPx = 2550f
    private var cancelInwardThresholdPx = 150f
    private var maxExclusionHeightPx = 480
    private var minRestoredVisiblePx = 120

    private var listenersAttached = false

    private val attachListener = object : View.OnAttachStateChangeListener {
        override fun onViewAttachedToWindow(v: View) {
            HostThreadGuard.run("live_pip.attach") {
                if (v === rootRef.get()) {
                    ensureWindowManager(v)
                    ensureVisibleOnAttach()
                }
            }
        }

        override fun onViewDetachedFromWindow(v: View) {
            HostThreadGuard.run("live_pip.detach") {
                if (v === rootRef.get()) detach()
            }
        }
    }

    private val layoutChangeListener =
        View.OnLayoutChangeListener { v, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom ->
            if (v !== rootRef.get()) return@OnLayoutChangeListener
            val newW = right - left
            val newH = bottom - top
            val oldW = oldRight - oldLeft
            val oldH = oldBottom - oldTop
            if (newW == oldW && newH == oldH) return@OnLayoutChangeListener
            HostThreadGuard.run("live_pip.layout") {
                when (state) {
                    State.STASHED -> applyStashedGeometry(recomputeYFromFraction = false)
                    State.EXPANDED -> ensureVisibleOnAttach()
                    else -> Unit
                }
            }
        }

    init {
        refreshMetrics(root)
        installListeners(root)
    }

    val isHoldingEdge: Boolean
        get() = state != State.EXPANDED

    private fun refreshMetrics(root: View) {
        val ctx = root.context
        val d = LivePipWindowBoundsResolver.resolveDensity(root, windowManagerRef.get())
        density = d
        val slop = ViewConfiguration.get(ctx).scaledTouchSlop.coerceAtLeast(1)
        touchSlop = slop
        touchSlopSq = (slop * slop).toFloat()
        peekWidthPx = (LivePipEdgeHidePolicy.PEEK_WIDTH_DP * d).roundToInt().coerceAtLeast(1)
        maxHandleHeightPx = (LivePipEdgeHidePolicy.MAX_HANDLE_HEIGHT_DP * d).roundToInt().coerceAtLeast(1)
        edgeMarginPx = (LivePipEdgeHidePolicy.EDGE_MARGIN_DP * d).roundToInt()
        verticalMarginPx = (LivePipEdgeHidePolicy.VERTICAL_MARGIN_DP * d).roundToInt()
        flingThresholdPx = LivePipEdgeHidePolicy.FLING_VELOCITY_DP_PER_SEC * d
        cancelInwardThresholdPx = LivePipEdgeHidePolicy.CANCEL_INWARD_VELOCITY_DP_PER_SEC * d
        maxExclusionHeightPx = (LivePipEdgeHidePolicy.MAX_GESTURE_EXCLUSION_HEIGHT_DP * d).roundToInt()
        minRestoredVisiblePx = (LivePipEdgeHidePolicy.MIN_RESTORED_VISIBLE_DP * d).roundToInt()
    }

    private fun installListeners(root: ViewGroup) {
        if (listenersAttached) return
        listenersAttached = true
        root.addOnAttachStateChangeListener(attachListener)
        root.addOnLayoutChangeListener(layoutChangeListener)
    }

    private fun ensureWindowManager(view: View): WindowManager? {
        windowManagerRef.get()?.let { return it }
        val wm = view.context.getSystemService(Context.WINDOW_SERVICE) as? WindowManager
        if (wm != null) windowManagerRef = WeakReference(wm)
        return wm
    }

    /** 若宿主重启/重开小窗时恢复了贴边离屏坐标，立即夹回安全可见区。 */
    fun ensureVisibleOnAttach() {
        if (state != State.EXPANDED) return
        val root = rootRef.get() ?: return
        val lp = root.layoutParams as? WindowManager.LayoutParams ?: return
        if (!root.isAttachedToWindow) return
        val width = effectiveWidth(root, lp)
        val height = effectiveHeight(root, lp)
        if (width <= 0 || height <= 0) {
            root.post {
                HostThreadGuard.run("live_pip.attach_clamp") {
                    if (state == State.EXPANDED && rootRef.get() === root && root.isAttachedToWindow) {
                        ensureVisibleOnAttach()
                    }
                }
            }
            return
        }
        val bounds = resolveBounds(root) ?: return
        val needsStatusBarOffset = LivePipEdgeHidePolicy.needsStatusBarOriginOffset(
            originalFlags = lp.flags,
            flagNoLimits = WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            flagInScreen = WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
        )
        val clamped = LivePipEdgeHidePolicy.clampRestoredOnAttach(
            x = lp.x,
            y = lp.y,
            windowWidth = width,
            windowHeight = height,
            bounds = bounds,
            edgeMarginPx = edgeMarginPx,
            verticalMarginPx = verticalMarginPx,
            minVisiblePx = minRestoredVisiblePx,
            usesStatusBarOriginOffset = needsStatusBarOffset
        ) ?: return
        lp.x = clamped.first
        lp.y = clamped.second
        safeUpdateLayout(root, lp)
    }

    /**
     * 拦截 `LivePlayerWindowView.onTouchEvent`。
     * 仅在用户拖动越过贴边阈值（或快速甩向屏幕边缘）并松手时返回 `true` 消费本次 `ACTION_UP`，
     * 阻止宿主 `k()` 把窗口弹回屏内；其余情况原样放行宿主逻辑。
     */
    fun onHostTouchEvent(liveView: View, event: MotionEvent): Boolean {
        if (dispatchingSyntheticCancel) return false
        val root = rootRef.get() ?: return false
        val lp = root.layoutParams as? WindowManager.LayoutParams ?: return false

        // 非展开态消费宿主触摸，防止动画期间与我方 ValueAnimator 争抢 updateViewLayout 或误点进直播间。
        if (state != State.EXPANDED) {
            suppressHostGestureUntilNextDown =
                event.actionMasked != MotionEvent.ACTION_UP && event.actionMasked != MotionEvent.ACTION_CANCEL
            if (state == State.ANIMATING_STASH && event.actionMasked == MotionEvent.ACTION_DOWN) {
                val side = stashedSide
                if (side != null) {
                    expandFromEdge(side, root, lp)
                }
            }
            return true
        }

        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            suppressHostGestureUntilNextDown = false
        } else if (suppressHostGestureUntilNextDown) {
            if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) {
                suppressHostGestureUntilNextDown = false
            }
            return true
        }

        val isRtl = root.layoutDirection == View.LAYOUT_DIRECTION_RTL
        if (!LivePipEdgeHidePolicy.isTopLeftGravity(lp.gravity, isRtl)) return false

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                cancelAnimator()
                hostDownRawX = event.rawX
                hostDownRawY = event.rawY
                hostMovedBeyondSlop = false
                hostMultiTouch = event.pointerCount > 1
                hostVelocityTracker.reset()
                hostVelocityTracker.addSample(event.eventTime, event.rawX)
                return false
            }

            MotionEvent.ACTION_POINTER_DOWN -> {
                hostMultiTouch = true
                return false
            }

            MotionEvent.ACTION_MOVE -> {
                if (event.pointerCount > 1) {
                    hostMultiTouch = true
                    return false
                }
                if (hostMultiTouch) return false
                hostVelocityTracker.addSample(event.eventTime, event.rawX)
                if (!hostMovedBeyondSlop) {
                    val dx = event.rawX - hostDownRawX
                    val dy = event.rawY - hostDownRawY
                    if (dx * dx + dy * dy > touchSlopSq) {
                        hostMovedBeyondSlop = true
                    }
                }
                return false
            }

            MotionEvent.ACTION_UP -> {
                hostVelocityTracker.addSample(event.eventTime, event.rawX)
                val vx = hostVelocityTracker.velocityPxPerSec()
                val moved = hostMovedBeyondSlop
                val multiTouch = hostMultiTouch
                hostMovedBeyondSlop = false
                hostMultiTouch = false
                hostVelocityTracker.reset()
                if (!moved || multiTouch) return false
                val width = effectiveWidth(root, lp)
                val height = effectiveHeight(root, lp)
                if (width <= 0 || height <= 0) return false
                val bounds = resolveBounds(root) ?: return false
                val side = LivePipEdgeHidePolicy.resolveDropTarget(
                    currentX = lp.x,
                    velocityX = vx,
                    windowWidth = width,
                    bounds = bounds,
                    flingThresholdPxPerSec = flingThresholdPx,
                    cancelInwardThresholdPxPerSec = cancelInwardThresholdPx
                ) ?: return false
                dispatchSyntheticCancel(liveView, event)
                stashToEdge(side, root, lp, width, height, bounds)
                return true
            }

            MotionEvent.ACTION_CANCEL -> {
                hostMovedBeyondSlop = false
                hostMultiTouch = false
                hostVelocityTracker.reset()
                return false
            }

            else -> return false
        }
    }

    private fun dispatchSyntheticCancel(target: View, source: MotionEvent) {
        val cancelEvent = MotionEvent.obtain(source).apply {
            action = MotionEvent.ACTION_CANCEL
        }
        dispatchingSyntheticCancel = true
        try {
            target.onTouchEvent(cancelEvent)
        } catch (_: Throwable) {
            // 宿主合成 CANCEL 异常处理失败时不阻断贴边。
        } finally {
            dispatchingSyntheticCancel = false
            cancelEvent.recycle()
        }
    }

    /** 横竖屏旋转或折叠屏尺寸变更后刷新安全区并重锚贴边拉手。 */
    fun onConfigurationChanged() {
        val root = rootRef.get() ?: return
        // 清空旧方向的缓存窗口边界与展开坐标，防止旋转过渡帧按旧宽高/safeTop 错位计算。
        lastValidBounds = null
        savedExpandedX = null
        savedExpandedY = null
        refreshMetrics(root)
        handleViewRef?.get()?.refreshThemeColors()
        if (state == State.EXPANDED) {
            ensureVisibleOnAttach()
            root.post {
                HostThreadGuard.run("live_pip.config_clamp") {
                    if (state == State.EXPANDED && rootRef.get() === root && root.isAttachedToWindow) {
                        ensureVisibleOnAttach()
                    }
                }
            }
            return
        }
        cancelAnimator()
        if (!applyStashedGeometry(recomputeYFromFraction = true)) {
            if (stashedSide != null) {
                state = State.STASHED
                root.post {
                    HostThreadGuard.run("live_pip.config_stash") {
                        if (state == State.STASHED && rootRef.get() === root && root.isAttachedToWindow) {
                            applyStashedGeometry(recomputeYFromFraction = true)
                        }
                    }
                }
            } else {
                restoreExpandedImmediate(root, root.layoutParams as? WindowManager.LayoutParams)
            }
        }
    }

    private fun stashToEdge(
        side: EdgeSide,
        root: ViewGroup,
        lp: WindowManager.LayoutParams,
        width: Int,
        height: Int,
        bounds: WindowBounds
    ) {
        // 先统一切换至全屏坐标系，确保 savedExpandedY / targetY / savedYFraction 同口径。
        ensureNoLimits(lp, bounds)
        if (state == State.EXPANDED) {
            savedExpandedX = LivePipEdgeHidePolicy.expandedX(side, width, bounds, edgeMarginPx)
            savedExpandedY = LivePipEdgeHidePolicy.clampY(lp.y, height, bounds, verticalMarginPx)
            savedYFraction = LivePipEdgeHidePolicy.yFraction(lp.y, height, bounds, verticalMarginPx)
        }
        stashedSide = side
        val targetX = LivePipEdgeHidePolicy.stashedX(side, width, bounds, peekWidthPx)
        val targetY = LivePipEdgeHidePolicy.clampY(lp.y, height, bounds, verticalMarginPx)
        savedYFraction = LivePipEdgeHidePolicy.yFraction(targetY, height, bounds, verticalMarginPx)

        val handle = ensureHandleView(root, side)
        layoutHandleView(handle, side, width, height)
        captureAndClearBackground(root)
        captureChildA11y(root, handle)
        handle.visibility = View.VISIBLE

        val startProgress = LivePipEdgeHidePolicy.revealProgress(
            side, lp.x, width, bounds, peekWidthPx, edgeMarginPx
        )
        applyVisualProgress(root, handle, side, startProgress, bounds)
        state = State.ANIMATING_STASH
        val startX = lp.x
        val startY = lp.y
        animateWindow(
            root = root,
            lp = lp,
            fromX = startX,
            toX = targetX,
            fromY = startY,
            toY = targetY,
            fromProgress = startProgress,
            toProgress = 0f
        ) {
            state = State.STASHED
            val curW = effectiveWidth(root, lp)
            val curH = effectiveHeight(root, lp)
            if (curW != width || curH != height) {
                applyStashedGeometry(recomputeYFromFraction = false)
            } else {
                applyVisualProgress(root, handle, side, 0f, resolveBounds(root))
                updateGestureExclusion(root, side, width, height)
            }
            onApplied()
        }
    }

    private fun expandFromEdge(side: EdgeSide, root: ViewGroup, lp: WindowManager.LayoutParams) {
        val width = effectiveWidth(root, lp)
        val height = effectiveHeight(root, lp)
        val bounds = resolveBounds(root) ?: run {
            val fallbackX = savedExpandedX ?: lastValidBounds?.takeIf { width > 0 }?.let {
                LivePipEdgeHidePolicy.expandedX(side, width, it, edgeMarginPx)
            }
            if (fallbackX != null) lp.x = fallbackX
            restoreExpandedImmediate(root, lp)
            if (fallbackX == null) {
                root.post {
                    HostThreadGuard.run("live_pip.expand_clamp") {
                        if (state == State.EXPANDED && rootRef.get() === root && root.isAttachedToWindow) {
                            ensureVisibleOnAttach()
                        }
                    }
                }
            }
            return
        }
        val targetX = LivePipEdgeHidePolicy.expandedX(side, width, bounds, edgeMarginPx)
        val targetY = LivePipEdgeHidePolicy.clampY(lp.y, height, bounds, verticalMarginPx)
        savedExpandedX = targetX
        savedExpandedY = targetY
        savedYFraction = LivePipEdgeHidePolicy.yFraction(targetY, height, bounds, verticalMarginPx)

        val startProgress = LivePipEdgeHidePolicy.revealProgress(
            side, lp.x, width, bounds, peekWidthPx, edgeMarginPx
        )
        clearGestureExclusion(root)
        state = State.ANIMATING_EXPAND
        animateWindow(
            root = root,
            lp = lp,
            fromX = lp.x,
            toX = targetX,
            fromY = lp.y,
            toY = targetY,
            fromProgress = startProgress,
            toProgress = 1f
        ) {
            restoreExpandedImmediate(root, lp)
            onApplied()
        }
    }

    private fun restoreExpandedImmediate(root: ViewGroup, lp: WindowManager.LayoutParams?) {
        clearGestureExclusion(root)
        restoreHostChildren(root)
        restoreBackground(root)
        removeHandleView(root)
        if (lp != null) {
            restoreNoLimits(root, lp)
            safeUpdateLayout(root, lp)
        }
        stashedSide = null
        state = State.EXPANDED
    }

    private fun applyStashedGeometry(recomputeYFromFraction: Boolean): Boolean {
        val root = rootRef.get() ?: return false
        val side = stashedSide ?: return false
        val lp = root.layoutParams as? WindowManager.LayoutParams ?: return false
        val width = effectiveWidth(root, lp)
        val height = effectiveHeight(root, lp)
        if (width <= 0 || height <= 0) return false
        val bounds = resolveBounds(root) ?: lastValidBounds ?: return false

        ensureNoLimits(lp, bounds)
        lp.x = LivePipEdgeHidePolicy.stashedX(side, width, bounds, peekWidthPx)
        lp.y = if (recomputeYFromFraction) {
            LivePipEdgeHidePolicy.yFromFraction(savedYFraction, height, bounds, verticalMarginPx)
        } else {
            LivePipEdgeHidePolicy.clampY(lp.y, height, bounds, verticalMarginPx)
        }
        savedExpandedX = LivePipEdgeHidePolicy.expandedX(side, width, bounds, edgeMarginPx)
        savedExpandedY = LivePipEdgeHidePolicy.clampY(lp.y, height, bounds, verticalMarginPx)
        savedYFraction = LivePipEdgeHidePolicy.yFraction(lp.y, height, bounds, verticalMarginPx)
        safeUpdateLayout(root, lp)

        val handle = ensureHandleView(root, side)
        layoutHandleView(handle, side, width, height)
        captureAndClearBackground(root)
        captureChildA11y(root, handle)
        handle.visibility = View.VISIBLE
        applyVisualProgress(root, handle, side, 0f, bounds)
        updateGestureExclusion(root, side, width, height)
        state = State.STASHED
        return true
    }

    private fun animateWindow(
        root: ViewGroup,
        lp: WindowManager.LayoutParams,
        fromX: Int,
        toX: Int,
        fromY: Int,
        toY: Int,
        fromProgress: Float,
        toProgress: Float,
        onComplete: () -> Unit
    ) {
        cancelAnimator()
        val generation = ++animGeneration
        val animator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = LivePipEdgeHidePolicy.ANIMATION_DURATION_MS
            interpolator = EXPAND_STASH_INTERPOLATOR
            var cancelled = false
            addUpdateListener { anim ->
                val targetRoot = rootRef.get() ?: return@addUpdateListener
                if (generation != animGeneration || !targetRoot.isAttachedToWindow) return@addUpdateListener
                val f = anim.animatedValue as Float
                lp.x = (fromX + (toX - fromX) * f).roundToInt()
                lp.y = (fromY + (toY - fromY) * f).roundToInt()
                safeUpdateLayout(targetRoot, lp)
                val side = stashedSide
                val handle = handleViewRef?.get()
                if (side != null && handle != null) {
                    val p = fromProgress + (toProgress - fromProgress) * f
                    applyVisualProgress(targetRoot, handle, side, p, resolveBounds(targetRoot))
                }
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationCancel(animation: Animator) {
                    cancelled = true
                }

                override fun onAnimationEnd(animation: Animator) {
                    if (cancelled || generation != animGeneration) return
                    activeAnimator = null
                    val targetRoot = rootRef.get() ?: return
                    if (!targetRoot.isAttachedToWindow) return
                    onComplete()
                }
            })
        }
        activeAnimator = animator
        animator.start()
    }

    private fun cancelAnimator() {
        animGeneration++
        activeAnimator?.let {
            activeAnimator = null
            it.removeAllUpdateListeners()
            it.removeAllListeners()
            it.cancel()
        }
    }

    private fun applyVisualProgress(
        root: ViewGroup,
        handle: LivePipEdgeHandleView,
        side: EdgeSide,
        progress: Float,
        bounds: WindowBounds?
    ) {
        // 拖动与动画期间严禁置 handle.isEnabled = false，否则 AOSP 跳过 OnTouchListener 导致手势死锁。
        handle.alpha = LivePipEdgeHidePolicy.handleAlpha(progress)
        val cutoutInset = when (side) {
            EdgeSide.LEFT -> bounds?.safeLeft ?: 0
            EdgeSide.RIGHT -> bounds?.safeRight ?: 0
        }
        val targetShift = LivePipEdgeHidePolicy.childShiftDeltaX(side, peekWidthPx, progress, cutoutInset)
        for (i in 0 until root.childCount) {
            val child = root.getChildAt(i)
            if (child === handle) continue
            val prevShift = appliedChildShiftX[child] ?: 0f
            val baseX = child.translationX - prevShift
            child.translationX = baseX + targetShift
            appliedChildShiftX[child] = targetShift
        }
    }

    private fun restoreHostChildren(root: ViewGroup) {
        for (i in 0 until root.childCount) {
            val child = root.getChildAt(i)
            val prevShift = appliedChildShiftX.remove(child)
            if (prevShift != null) {
                child.translationX = child.translationX - prevShift
            }
            val origA11y = savedChildA11y.remove(child)
            if (origA11y != null) {
                child.importantForAccessibility = origA11y
            }
        }
        appliedChildShiftX.clear()
        savedChildA11y.clear()
    }

    private fun captureChildA11y(root: ViewGroup, handle: LivePipEdgeHandleView) {
        for (i in 0 until root.childCount) {
            val child = root.getChildAt(i)
            if (child === handle) continue
            if (child !in savedChildA11y) {
                savedChildA11y[child] = child.importantForAccessibility
                child.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            }
        }
    }

    private fun captureAndClearBackground(root: ViewGroup) {
        if (savedBackgroundOwner) return
        val bg = root.background ?: return
        savedBackground = bg
        savedBackgroundOwner = true
        root.background = null
    }

    private fun restoreBackground(root: ViewGroup) {
        if (!savedBackgroundOwner) return
        val bg = savedBackground
        savedBackground = null
        savedBackgroundOwner = false
        if (root.background == null && bg != null) {
            root.background = bg
        }
    }

    private fun ensureNoLimits(lp: WindowManager.LayoutParams, bounds: WindowBounds) {
        if (lp.flags and WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS != 0) return
        val origFlags = lp.flags
        savedOriginalFlags = origFlags
        addedNoLimits = true
        val needsOffset = LivePipEdgeHidePolicy.needsStatusBarOriginOffset(
            originalFlags = origFlags,
            flagNoLimits = WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            flagInScreen = WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
        )
        usesStatusBarOriginOffset = needsOffset
        appliedStatusBarOffset = if (needsOffset) bounds.safeTop else 0
        lp.flags = origFlags or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
        if (needsOffset) {
            lp.y += bounds.safeTop
        }
    }

    private fun restoreNoLimits(root: ViewGroup, lp: WindowManager.LayoutParams) {
        if (!addedNoLimits) return
        addedNoLimits = false
        val hadOffset = usesStatusBarOriginOffset
        usesStatusBarOriginOffset = false
        val offsetToRevert = appliedStatusBarOffset
        appliedStatusBarOffset = 0
        val orig = savedOriginalFlags
        savedOriginalFlags = null
        if (orig != null) {
            lp.flags = orig
        } else {
            lp.flags = lp.flags and WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS.inv()
        }
        val bounds = resolveBounds(root) ?: lastValidBounds
        if (bounds == null) {
            if (hadOffset && offsetToRevert > 0) {
                lp.y = (lp.y - offsetToRevert).coerceAtLeast(0)
            }
            return
        }
        val height = effectiveHeight(root, lp)
        lp.y = if (hadOffset) {
            LivePipEdgeHidePolicy.screenYToWindowY(lp.y, height, bounds, verticalMarginPx)
        } else {
            LivePipEdgeHidePolicy.clampY(lp.y, height, bounds, verticalMarginPx)
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun ensureHandleView(root: ViewGroup, side: EdgeSide): LivePipEdgeHandleView {
        handleViewRef?.get()?.let { existing ->
            if (existing.parent === root) {
                existing.edgeSide = side
                existing.refreshThemeColors()
                existing.contentDescription = InjectedUiLocale.messages(root.context).livePipExpandDesc
                existing.bringToFront()
                return existing
            }
        }
        val handle = LivePipEdgeHandleView(root.context).apply {
            edgeSide = side
            contentDescription = InjectedUiLocale.messages(root.context).livePipExpandDesc
            elevation = 8f * density
            setOnClickListener {
                val targetRoot = rootRef.get() ?: return@setOnClickListener
                val targetSide = stashedSide ?: return@setOnClickListener
                val targetLp = targetRoot.layoutParams as? WindowManager.LayoutParams ?: return@setOnClickListener
                if (state == State.STASHED || state == State.DRAGGING_HANDLE) {
                    expandFromEdge(targetSide, targetRoot, targetLp)
                }
            }
            setOnTouchListener(::onHandleTouch)
        }
        // 使用通用 ViewGroup.LayoutParams + translationX/Y 定位，避免跨 ClassLoader 引用宿主 ConstraintLayout。
        root.addView(handle, ViewGroup.LayoutParams(peekWidthPx, maxHandleHeightPx))
        handle.bringToFront()
        handleViewRef = WeakReference(handle)
        return handle
    }

    private fun layoutHandleView(
        handle: LivePipEdgeHandleView,
        side: EdgeSide,
        windowWidth: Int,
        windowHeight: Int
    ) {
        val targetHeight = LivePipEdgeHidePolicy.handleHeight(windowHeight, maxHandleHeightPx)
        val lp = handle.layoutParams
        if (lp != null && (lp.width != peekWidthPx || lp.height != targetHeight)) {
            lp.width = peekWidthPx
            lp.height = targetHeight
            handle.layoutParams = lp
        }
        handle.edgeSide = side
        handle.translationX = LivePipEdgeHidePolicy.handleLocalX(side, windowWidth, peekWidthPx)
        handle.translationY = LivePipEdgeHidePolicy.handleLocalY(windowHeight, targetHeight)
        handle.bringToFront()
    }

    private fun removeHandleView(root: ViewGroup) {
        val handle = handleViewRef?.get() ?: return
        handleViewRef = null
        handle.setOnTouchListener(null)
        handle.setOnClickListener(null)
        if (handle.parent === root) {
            root.removeView(handle)
        }
    }

    private fun onHandleTouch(view: View, event: MotionEvent): Boolean {
        val root = rootRef.get() ?: return false
        val handle = view as? LivePipEdgeHandleView ?: return false
        val side = stashedSide ?: return false
        val lp = root.layoutParams as? WindowManager.LayoutParams ?: return false

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                cancelAnimator()
                handle.pressedHighlight = true
                handleDownRawX = event.rawX
                handleDownRawY = event.rawY
                handleStartLpX = lp.x
                handleStartLpY = lp.y
                handleAxis = HandleDragAxis.UNDECIDED
                state = State.DRAGGING_HANDLE
                handleVelocityTracker.reset()
                handleVelocityTracker.addSample(event.eventTime, event.rawX)
                return true
            }

            MotionEvent.ACTION_MOVE -> {
                if (event.pointerCount > 1) return true
                handleVelocityTracker.addSample(event.eventTime, event.rawX)
                val dx = event.rawX - handleDownRawX
                val dy = event.rawY - handleDownRawY
                if (handleAxis == HandleDragAxis.UNDECIDED) {
                    if (abs(dx) <= touchSlop && abs(dy) <= touchSlop) return true
                    handleAxis = if (abs(dx) > abs(dy)) {
                        HandleDragAxis.HORIZONTAL
                    } else {
                        HandleDragAxis.VERTICAL
                    }
                }
                val width = effectiveWidth(root, lp)
                val height = effectiveHeight(root, lp)
                val bounds = resolveBounds(root) ?: return true
                when (handleAxis) {
                    HandleDragAxis.HORIZONTAL -> {
                        val candidateX = handleStartLpX + dx.roundToInt()
                        lp.x = LivePipEdgeHidePolicy.clampHandleDragX(
                            side, candidateX, width, bounds, peekWidthPx, edgeMarginPx
                        )
                        safeUpdateLayout(root, lp)
                        val progress = LivePipEdgeHidePolicy.revealProgress(
                            side, lp.x, width, bounds, peekWidthPx, edgeMarginPx
                        )
                        applyVisualProgress(root, handle, side, progress, bounds)
                    }
                    HandleDragAxis.VERTICAL -> {
                        lp.y = LivePipEdgeHidePolicy.clampY(
                            handleStartLpY + dy.roundToInt(), height, bounds, verticalMarginPx
                        )
                        savedYFraction = LivePipEdgeHidePolicy.yFraction(lp.y, height, bounds, verticalMarginPx)
                        safeUpdateLayout(root, lp)
                        updateGestureExclusion(root, side, width, height)
                    }
                    HandleDragAxis.UNDECIDED -> Unit
                }
                return true
            }

            MotionEvent.ACTION_UP -> {
                handle.pressedHighlight = false
                handleVelocityTracker.addSample(event.eventTime, event.rawX)
                val vx = handleVelocityTracker.velocityPxPerSec()
                handleVelocityTracker.reset()
                val axis = handleAxis
                handleAxis = HandleDragAxis.UNDECIDED
                when (axis) {
                    HandleDragAxis.UNDECIDED -> {
                        // 单击拉手：委托 OnClickListener（与 TalkBack ACTION_CLICK 共用同一展开入口）。
                        view.performClick()
                    }
                    HandleDragAxis.VERTICAL -> {
                        state = State.STASHED
                        applyStashedGeometry(recomputeYFromFraction = false)
                    }
                    HandleDragAxis.HORIZONTAL -> {
                        val width = effectiveWidth(root, lp)
                        val height = effectiveHeight(root, lp)
                        val bounds = resolveBounds(root) ?: run {
                            expandFromEdge(side, root, lp)
                            return true
                        }
                        val action = LivePipEdgeHidePolicy.resolveHandleRelease(
                            side = side,
                            currentX = lp.x,
                            velocityX = vx,
                            windowWidth = width,
                            bounds = bounds,
                            peekWidthPx = peekWidthPx,
                            edgeMarginPx = edgeMarginPx,
                            flingThresholdPxPerSec = flingThresholdPx
                        )
                        if (action == HandleReleaseAction.EXPAND) {
                            expandFromEdge(side, root, lp)
                        } else {
                            stashToEdge(side, root, lp, width, height, bounds)
                        }
                    }
                }
                return true
            }

            MotionEvent.ACTION_CANCEL -> {
                handle.pressedHighlight = false
                handleVelocityTracker.reset()
                handleAxis = HandleDragAxis.UNDECIDED
                if (!applyStashedGeometry(recomputeYFromFraction = false)) {
                    if (stashedSide != null) {
                        state = State.STASHED
                    } else {
                        restoreExpandedImmediate(root, root.layoutParams as? WindowManager.LayoutParams)
                    }
                }
                return true
            }

            else -> return false
        }
    }

    private fun updateGestureExclusion(root: ViewGroup, side: EdgeSide, width: Int, height: Int) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return
        val handleHeight = LivePipEdgeHidePolicy.handleHeight(height, maxHandleHeightPx)
        val rect = LivePipEdgeHidePolicy.gestureExclusionRect(
            side = side,
            windowWidth = width,
            windowHeight = height,
            peekWidthPx = peekWidthPx,
            maxHeightPx = minOf(handleHeight, maxExclusionHeightPx)
        ) ?: return
        try {
            root.systemGestureExclusionRects = listOf(Rect(rect.left, rect.top, rect.right, rect.bottom))
        } catch (_: Throwable) {
            // 个别 ROM 对悬浮窗拒绝手势豁免时不影响贴边核心交互。
        }
    }

    private fun clearGestureExclusion(root: ViewGroup) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return
        try {
            root.systemGestureExclusionRects = emptyList()
        } catch (_: Throwable) {
            // 离窗或 ROM 限制时忽略。
        }
    }

    private fun resolveBounds(root: ViewGroup): WindowBounds? =
        LivePipWindowBoundsResolver.resolveBounds(root, ensureWindowManager(root))
            ?.also { lastValidBounds = it }

    private fun effectiveWidth(root: ViewGroup, lp: WindowManager.LayoutParams): Int =
        when {
            root.width > 0 -> root.width
            lp.width > 0 -> lp.width
            else -> root.measuredWidth
        }

    private fun effectiveHeight(root: ViewGroup, lp: WindowManager.LayoutParams): Int =
        when {
            root.height > 0 -> root.height
            lp.height > 0 -> lp.height
            else -> root.measuredHeight
        }

    private fun safeUpdateLayout(root: ViewGroup, lp: WindowManager.LayoutParams) {
        if (!root.isAttachedToWindow) return
        val wm = ensureWindowManager(root) ?: return
        runCatching {
            wm.updateViewLayout(root, lp)
        }.onFailure { err ->
            // 宿主并发 removeView 属于正常关闭竞争，仅非 IllegalArgumentException 上报异常。
            if (err !is IllegalArgumentException) onError(err)
        }
    }

    fun detach() {
        cancelAnimator()
        hostVelocityTracker.reset()
        handleVelocityTracker.reset()
        val root = rootRef.get()
        if (root != null) {
            if (listenersAttached) {
                listenersAttached = false
                root.removeOnAttachStateChangeListener(attachListener)
                root.removeOnLayoutChangeListener(layoutChangeListener)
            }
            val lp = root.layoutParams as? WindowManager.LayoutParams
            if (state != State.EXPANDED) {
                // 离窗前恢复宿主正常 flags、位置与子视图原状态，避免下次打开继承离屏偏移。
                clearGestureExclusion(root)
                restoreHostChildren(root)
                restoreBackground(root)
                removeHandleView(root)
                if (lp != null) {
                    val rx = savedExpandedX
                    val ry = savedExpandedY
                    if (rx != null) lp.x = rx
                    if (ry != null) lp.y = ry
                    // 先写回全屏坐标系下的展开位置，再调用 restoreNoLimits 统一转换回原窗口坐标系。
                    restoreNoLimits(root, lp)
                }
            }
            controllers.remove(root)
        }
        state = State.EXPANDED
        stashedSide = null
        savedExpandedX = null
        savedExpandedY = null
        lastValidBounds = null
        handleViewRef = null
        suppressHostGestureUntilNextDown = false
    }

    companion object {
        private val EXPAND_STASH_INTERPOLATOR = PathInterpolator(0.22f, 1f, 0.36f, 1f)
        private const val MAX_PARENT_WALK = 6
        private val controllers = WeakHashMap<ViewGroup, LivePipEdgeController>()

        fun getOrCreate(
            root: ViewGroup,
            onApplied: () -> Unit,
            onError: (Throwable) -> Unit
        ): LivePipEdgeController {
            controllers[root]?.let { return it }
            return LivePipEdgeController(root, onApplied, onError).also {
                controllers[root] = it
            }
        }

        fun find(root: ViewGroup): LivePipEdgeController? = controllers[root]

        fun findRootWindowLayout(start: View): ViewGroup? {
            var current: View? = start
            var hops = 0
            while (current != null && hops < MAX_PARENT_WALK) {
                if (current is ViewGroup && current.layoutParams is WindowManager.LayoutParams) {
                    return current
                }
                current = current.parent as? View
                hops++
            }
            return null
        }

        fun detachForView(view: View) {
            findRootWindowLayout(view)?.let { controllers[it]?.detach() }
        }
    }
}

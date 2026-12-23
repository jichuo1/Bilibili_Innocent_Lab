// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.hostui.overlays

import android.annotation.SuppressLint
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.widget.OverScroller
import android.widget.TextView
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.HostThreadGuard
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * 自由复制气泡正文（可选择 TextView）纵向惯性滚动的纯规则层，无 Android 依赖以便 JVM 直测。
 *
 * TextView 的 ArrowKeyMovementMethod/Touch.onTouchEvent 仅在 ACTION_MOVE 时跟手滚动，
 * 松手即停；此处在不拦截文本选择与 ActionMode 的前提下，仅在确已发生单指纵向滚动且未变更
 * 选区时把松手速度转交 OverScroller。
 */
internal object HostCopyBubbleFlingPolicy {

    fun maxScrollY(layoutHeight: Int, viewHeight: Int, paddingTop: Int, paddingBottom: Int): Int {
        if (layoutHeight <= 0 || viewHeight <= 0) return 0
        val viewportHeight = (viewHeight - paddingTop - paddingBottom).coerceAtLeast(0)
        return (layoutHeight - viewportHeight).coerceAtLeast(0)
    }

    fun resolveFlingVelocityY(
        pointerVelocityY: Float,
        currentScrollY: Int,
        maxScrollY: Int,
        minFlingVelocity: Float,
        maxFlingVelocity: Float,
        scrolledVertically: Boolean,
        selectionChanged: Boolean,
        multiTouch: Boolean,
        selectable: Boolean
    ): Int {
        if (!selectable || multiTouch || selectionChanged || !scrolledVertically || maxScrollY <= 0) return 0
        if (!pointerVelocityY.isFinite() || !minFlingVelocity.isFinite() || !maxFlingVelocity.isFinite()) return 0
        if (minFlingVelocity < 0f || maxFlingVelocity <= 0f) return 0
        if (abs(pointerVelocityY) < minFlingVelocity) return 0
        // 手指向上滑（pointerVelocityY < 0）对应 scrollY 增大（内容向下滚动），符号取反。
        val scrollVelocityY = (-pointerVelocityY).coerceIn(-maxFlingVelocity, maxFlingVelocity)
        if (scrollVelocityY > 0f && currentScrollY >= maxScrollY) return 0
        if (scrollVelocityY < 0f && currentScrollY <= 0) return 0
        return scrollVelocityY.roundToInt()
    }
}

/**
 * 为自由复制气泡内可选择 TextView 提供纵向松手惯性；始终返回 false，不截断 TextView
 * 自身的拖选、长按选词、选择手柄与 ActionMode。
 */
internal class HostCopyBubbleScroller(
    private val content: TextView,
    private val canFling: () -> Boolean
) {
    private val scroller = OverScroller(content.context)
    private val config = ViewConfiguration.get(content.context)
    private val minFlingVelocity = config.scaledMinimumFlingVelocity.toFloat()
    private val maxFlingVelocity = config.scaledMaximumFlingVelocity.toFloat()

    private var velocityTracker: VelocityTracker? = null
    private var activePointerId = MotionEvent.INVALID_POINTER_ID
    private var downScrollY = 0
    private var downSelectionStart = -1
    private var downSelectionEnd = -1
    private var scrolledVertically = false
    private var selectionChanged = false
    private var multiTouch = false
    private var flingActive = false
    private var released = false

    private val flingRunnable: Runnable = HostThreadGuard.runnable("host.copy_bubble.fling") {
        if (!flingActive) return@runnable
        if (released || !canFling() || !content.isAttachedToWindow) {
            stopFling()
            return@runnable
        }
        val maxY = currentMaxScrollY()
        if (maxY <= 0 || !scroller.computeScrollOffset()) {
            stopFling()
            return@runnable
        }
        val targetY = scroller.currY.coerceIn(0, maxY)
        if (targetY != content.scrollY) {
            content.scrollTo(content.scrollX, targetY)
        }
        if (scroller.isFinished || targetY != scroller.currY) {
            stopFling()
        } else {
            content.postOnAnimation(flingFrameRunnable())
        }
    }

    private fun flingFrameRunnable(): Runnable = flingRunnable

    @SuppressLint("ClickableViewAccessibility")
    private val touchListener = View.OnTouchListener { _, event ->
        HostThreadGuard.call("host.copy_bubble.touch", false) {
            if (!released) handleTouch(event)
            false
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    fun attach() {
        if (released) return
        content.setOnTouchListener(touchListener)
    }

    fun stop() {
        stopFling()
        recycleTracker()
    }

    @SuppressLint("ClickableViewAccessibility")
    fun release() {
        if (released) return
        released = true
        stop()
        content.setOnTouchListener(null)
    }

    private fun handleTouch(event: MotionEvent) {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                stopFling()
                resetTracker()
                activePointerId = event.getPointerId(0)
                downScrollY = content.scrollY
                downSelectionStart = content.selectionStart
                downSelectionEnd = content.selectionEnd
                scrolledVertically = false
                selectionChanged = false
                multiTouch = false
                addRawMovement(event)
            }

            MotionEvent.ACTION_POINTER_DOWN -> {
                multiTouch = true
                recycleTracker()
            }

            MotionEvent.ACTION_MOVE -> {
                if (multiTouch || !canFling()) return
                addRawMovement(event)
                observeContentProgress()
            }

            MotionEvent.ACTION_UP -> {
                if (!multiTouch && canFling()) {
                    addRawMovement(event)
                    observeContentProgress()
                    val tracker = velocityTracker
                    val pointerIndex = event.findPointerIndex(activePointerId)
                    val pointerVelocityY = if (tracker != null && pointerIndex >= 0) {
                        tracker.computeCurrentVelocity(1000, maxFlingVelocity)
                        tracker.getYVelocity(activePointerId)
                    } else 0f
                    recycleTracker()
                    val maxY = currentMaxScrollY()
                    val currentScrollY = content.scrollY
                    val scrollVelocityY = HostCopyBubbleFlingPolicy.resolveFlingVelocityY(
                        pointerVelocityY = pointerVelocityY,
                        currentScrollY = currentScrollY,
                        maxScrollY = maxY,
                        minFlingVelocity = minFlingVelocity,
                        maxFlingVelocity = maxFlingVelocity,
                        scrolledVertically = scrolledVertically,
                        selectionChanged = selectionChanged,
                        multiTouch = multiTouch,
                        selectable = content.isTextSelectable
                    )
                    if (scrollVelocityY != 0) {
                        startFling(currentScrollY, scrollVelocityY, maxY)
                    }
                } else {
                    recycleTracker()
                }
                activePointerId = MotionEvent.INVALID_POINTER_ID
            }

            MotionEvent.ACTION_CANCEL -> {
                recycleTracker()
                stopFling()
                activePointerId = MotionEvent.INVALID_POINTER_ID
            }
        }
    }

    private fun observeContentProgress() {
        if (content.scrollY != downScrollY) scrolledVertically = true
        if (content.selectionStart != downSelectionStart || content.selectionEnd != downSelectionEnd) {
            selectionChanged = true
        }
    }

    private fun currentMaxScrollY(): Int {
        val layout = content.layout ?: return 0
        return HostCopyBubbleFlingPolicy.maxScrollY(
            layoutHeight = layout.height,
            viewHeight = content.height,
            paddingTop = content.totalPaddingTop,
            paddingBottom = content.totalPaddingBottom
        )
    }

    private fun startFling(startY: Int, scrollVelocityY: Int, maxY: Int) {
        stopFling()
        scroller.fling(
            content.scrollX,
            startY,
            0,
            scrollVelocityY,
            content.scrollX,
            content.scrollX,
            0,
            maxY
        )
        if (scroller.isFinished) return
        flingActive = true
        content.postOnAnimation(flingRunnable)
    }

    private fun stopFling() {
        if (flingActive) {
            flingActive = false
            content.removeCallbacks(flingRunnable)
        }
        if (!scroller.isFinished) scroller.abortAnimation()
    }

    private fun resetTracker() {
        velocityTracker?.clear() ?: run { velocityTracker = VelocityTracker.obtain() }
    }

    private fun addRawMovement(event: MotionEvent) {
        val tracker = velocityTracker ?: return
        val copy = MotionEvent.obtain(event)
        try {
            copy.setLocation(event.rawX, event.rawY)
            tracker.addMovement(copy)
        } finally {
            copy.recycle()
        }
    }

    private fun recycleTracker() {
        velocityTracker?.recycle()
        velocityTracker = null
    }
}

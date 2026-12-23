// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.ui.interaction

import android.graphics.Matrix
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.widget.HorizontalScrollView
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.widget.NestedScrollView
import androidx.recyclerview.widget.RecyclerView
import com.lumen.coacervation.engine.interaction.ElasticMotionPolicy
import com.lumen.coacervation.engine.motion.pager.LumenPagePager
import java.lang.ref.WeakReference
import kotlin.math.abs

/**
 * Adapts window-level touch streams for Lumen's [ElasticInteractionController]:
 * 1. Keeps non-scrolling early finger drift (diagonal jitter, horizontal roll on vertical-only
 *    scroll views, sub-paging-slop drift inside [LumenPagePager], and drift on non-scrolling
 *    surfaces) from prematurely yielding Lumen while Android keeps the white ripple active.
 * 2. Recovers when `ACTION_DOWN` lands during a pending layout pass (`root.isLayoutRequested`),
 *    re-arming Lumen once layout settles without double-dispatching to Android.
 * 3. Guards against the `CheckForTap` (`TAP_TIMEOUT`) vs `HOLD_MILLIS` wall-clock race inside
 *    scrolling containers so Lumen never aborts capture right before Android sets `isPressed`.
 */
internal class WindowElasticTouchInput(
    private val root: View,
    private val controller: ElasticInteractionController
) {
    private val viewConfig = ViewConfiguration.get(root.context)
    private val slop = viewConfig.scaledTouchSlop.toFloat()
    private val pagingSlop = viewConfig.scaledPagingTouchSlop.toFloat().coerceAtLeast(slop)
    private val tapTimeoutMillis = ViewConfiguration.getTapTimeout().toLong()

    private var fingerPointerId = MotionEvent.INVALID_POINTER_ID
    private var downTime = 0L
    private var downEventTime = 0L
    private var tapCheckReadyUptime = 0L
    private var downX = 0f
    private var downY = 0f
    private var lastX = 0f
    private var lastY = 0f
    private var horizontalScrollSlop = slop
    private var verticalScrollSlop = slop
    private var hasScrollingContainer = false
    private var yieldedEarly = false
    private var withheldEarlyMove = false

    private val rootLocation = IntArray(2)
    private val scrollStamps = ArrayList<ScrollStamp>(4)
    private var pageOwnerRef: WeakReference<LumenPagePager>? = null

    private var pendingLayoutDown: MotionEvent? = null
    private var layoutObserver: ViewTreeObserver? = null
    private val layoutListener = ViewTreeObserver.OnGlobalLayoutListener {
        tryRearmAfterPendingLayout()
    }
    private val rootAttachListener = object : View.OnAttachStateChangeListener {
        override fun onViewAttachedToWindow(view: View) = Unit
        override fun onViewDetachedFromWindow(view: View) {
            cancelPendingLayoutRetry()
            clearScrollTracking()
            fingerPointerId = MotionEvent.INVALID_POINTER_ID
        }
    }

    init {
        root.addOnAttachStateChangeListener(rootAttachListener)
    }

    fun dispatch(event: MotionEvent, original: (MotionEvent) -> Boolean): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                cancelPendingLayoutRetry()
                clearScrollTracking()
                yieldedEarly = false
                withheldEarlyMove = false
                val tool = event.getToolType(0)
                val finger = tool == MotionEvent.TOOL_TYPE_FINGER ||
                    (tool == MotionEvent.TOOL_TYPE_UNKNOWN && event.isFromSource(InputDevice.SOURCE_TOUCHSCREEN))
                fingerPointerId = if (finger) event.getPointerId(0) else MotionEvent.INVALID_POINTER_ID
                downTime = event.downTime
                downEventTime = event.eventTime
                val downDispatchUptime = SystemClock.uptimeMillis()
                tapCheckReadyUptime = downDispatchUptime + tapTimeoutMillis + CHECK_FOR_TAP_GUARD_MS
                downX = event.rawX
                downY = event.rawY
                lastX = downX
                lastY = downY
                val layoutWasPending = finger && root.isAttachedToWindow && root.isLaidOut && root.isLayoutRequested
                val handled = controller.dispatch(event, original)
                if (finger && handled) {
                    captureScrollCapabilities(event)
                    if (layoutWasPending && root.isAttachedToWindow) {
                        schedulePendingLayoutRetry(event)
                    }
                } else {
                    fingerPointerId = MotionEvent.INVALID_POINTER_ID
                }
                return handled
            }
            MotionEvent.ACTION_UP -> {
                tryRearmAfterPendingLayout()
                cancelPendingLayoutRetry()
                if (!yieldedEarly && event.pointerCount == 1 && event.downTime == downTime &&
                    event.getPointerId(0) == fingerPointerId &&
                    event.eventTime - downEventTime >= ElasticMotionPolicy.HOLD_MILLIS &&
                    !waitingForTapCheck() &&
                    (withheldEarlyMove || event.rawX != lastX || event.rawY != lastY) &&
                    outsideElasticSlop(event.rawX - downX, event.rawY - downY, slop) &&
                    !didScrollAncestorMove()
                ) {
                    // UP can carry the first out-of-slop position (or follow withheld early moves).
                    // Offer that real sample to Lumen before release; Android only receives CANCEL if Lumen takes the drag.
                    val finalMove = MotionEvent.obtainNoHistory(event)
                    try {
                        finalMove.action = MotionEvent.ACTION_MOVE
                        controller.dispatch(finalMove) { forwarded ->
                            if (forwarded.actionMasked == MotionEvent.ACTION_CANCEL) original(forwarded) else false
                        }
                    } finally {
                        finalMove.recycle()
                    }
                }
                resetStreamState()
            }
            MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_POINTER_DOWN -> resetStreamState()
            MotionEvent.ACTION_MOVE -> if (event.pointerCount == 1 && event.downTime == downTime &&
                event.getPointerId(0) == fingerPointerId
            ) {
                tryRearmAfterPendingLayout()
                lastX = event.rawX
                lastY = event.rawY
                if (yieldedEarly) return controller.dispatch(event, original)
                val deadline = downEventTime + ElasticMotionPolicy.HOLD_MILLIS
                val current = event.historySize
                val earliest = if (current == 0) event.eventTime else event.getHistoricalEventTime(0)
                if (earliest < downEventTime) return controller.dispatch(event, original)
                if (earliest >= deadline) {
                    if (waitingForTapCheck()) {
                        return forwardEarlyMoveOnlyToAndroid(event, original)
                    }
                    return controller.dispatch(event, original)
                }
                val offsetX = event.rawX - event.x
                val offsetY = event.rawY - event.y
                val first = firstElasticMoveSample(
                    sampleCount = current + 1,
                    slop = slop,
                    deadline = deadline,
                    timeAt = { if (it == current) event.eventTime else event.getHistoricalEventTime(it) },
                    dxAt = { if (it == current) event.rawX - downX else event.getHistoricalX(0, it) + offsetX - downX },
                    dyAt = { if (it == current) event.rawY - downY else event.getHistoricalY(0, it) + offsetY - downY },
                    horizontalScrollSlop = horizontalScrollSlop,
                    verticalScrollSlop = verticalScrollSlop
                )
                if (first > current) return forwardEarlyMoveOnlyToAndroid(event, original)
                if (first > 0) {
                    if (waitingForTapCheck()) {
                        return forwardEarlyMoveOnlyToAndroid(event, original)
                    }
                    return dispatchFiltered(event, first, offsetX, offsetY, original)
                }
            }
        }
        return controller.dispatch(event, original)
    }

    fun clear() {
        resetStreamState()
        controller.clear()
    }

    fun dispose() {
        resetStreamState()
        root.removeOnAttachStateChangeListener(rootAttachListener)
        controller.dispose()
    }

    private fun resetStreamState() {
        cancelPendingLayoutRetry()
        clearScrollTracking()
        fingerPointerId = MotionEvent.INVALID_POINTER_ID
        yieldedEarly = false
        withheldEarlyMove = false
    }

    private fun waitingForTapCheck(): Boolean =
        hasScrollingContainer && SystemClock.uptimeMillis() < tapCheckReadyUptime

    private fun forwardEarlyMoveOnlyToAndroid(
        event: MotionEvent,
        original: (MotionEvent) -> Boolean
    ): Boolean {
        withheldEarlyMove = true
        val handled = original(event)
        if (didScrollAncestorMove()) {
            yieldedEarly = true
            cancelPendingLayoutRetry()
            controller.clear()
        }
        return handled
    }

    private fun schedulePendingLayoutRetry(downEvent: MotionEvent) {
        cancelPendingLayoutRetry()
        pendingLayoutDown = MotionEvent.obtainNoHistory(downEvent)
        val observer = root.viewTreeObserver
        if (observer.isAlive) {
            layoutObserver = observer
            observer.addOnGlobalLayoutListener(layoutListener)
        }
    }

    private fun tryRearmAfterPendingLayout() {
        val saved = pendingLayoutDown ?: return
        if (fingerPointerId == MotionEvent.INVALID_POINTER_ID || yieldedEarly || !root.isAttachedToWindow) {
            cancelPendingLayoutRetry()
            return
        }
        if (root.isLayoutRequested) return
        pendingLayoutDown = null
        detachLayoutListener()
        try {
            if (root.hasWindowFocus() && !didScrollAncestorMove()) {
                captureScrollCapabilities(saved)
                // Android already received the real ACTION_DOWN; re-arm Lumen without double-dispatching.
                controller.dispatch(saved) { true }
            }
        } finally {
            saved.recycle()
        }
    }

    private fun cancelPendingLayoutRetry() {
        detachLayoutListener()
        pendingLayoutDown?.recycle()
        pendingLayoutDown = null
    }

    private fun detachLayoutListener() {
        val observer = layoutObserver
        layoutObserver = null
        if (observer != null && observer.isAlive) {
            observer.removeOnGlobalLayoutListener(layoutListener)
        }
    }

    private fun clearScrollTracking() {
        scrollStamps.clear()
        pageOwnerRef = null
        horizontalScrollSlop = slop
        verticalScrollSlop = slop
        hasScrollingContainer = false
    }

    private fun captureScrollCapabilities(event: MotionEvent) {
        scrollStamps.clear()
        pageOwnerRef = null
        horizontalScrollSlop = Float.POSITIVE_INFINITY
        verticalScrollSlop = Float.POSITIVE_INFINITY
        hasScrollingContainer = false
        if (!root.isAttachedToWindow || root.width <= 0 || root.height <= 0) {
            horizontalScrollSlop = slop
            verticalScrollSlop = slop
            return
        }
        root.getLocationOnScreen(rootLocation)
        val localX = event.rawX - rootLocation[0]
        val localY = event.rawY - rootLocation[1]
        if (!localX.isFinite() || !localY.isFinite()) {
            horizontalScrollSlop = slop
            verticalScrollSlop = slop
            return
        }
        inspectScrollAncestors(root, localX, localY, 0)
    }

    private fun inspectScrollAncestors(view: View, x: Float, y: Float, depth: Int): Boolean {
        if (depth >= 64 || view.visibility != View.VISIBLE ||
            x < 0f || y < 0f || x >= view.width || y >= view.height
        ) return false
        when (view) {
            is LumenPagePager -> {
                if (view.canScrollHorizontally(-1) || view.canScrollHorizontally(1)) {
                    horizontalScrollSlop = minOf(horizontalScrollSlop, pagingSlop)
                    hasScrollingContainer = true
                    pageOwnerRef = WeakReference(view)
                }
            }
            is ScrollView, is NestedScrollView -> {
                verticalScrollSlop = minOf(verticalScrollSlop, slop)
                hasScrollingContainer = true
                scrollStamps.add(ScrollStamp(WeakReference(view), view.scrollX, view.scrollY))
            }
            is HorizontalScrollView -> {
                horizontalScrollSlop = minOf(horizontalScrollSlop, slop)
                hasScrollingContainer = true
                scrollStamps.add(ScrollStamp(WeakReference(view), view.scrollX, view.scrollY))
            }
            is RecyclerView -> {
                val lm = view.layoutManager
                val canV = lm?.canScrollVertically() == true
                val canH = lm?.canScrollHorizontally() == true
                if (canV) verticalScrollSlop = minOf(verticalScrollSlop, slop)
                if (canH) horizontalScrollSlop = minOf(horizontalScrollSlop, slop)
                if (canV || canH) {
                    hasScrollingContainer = true
                    scrollStamps.add(ScrollStamp(WeakReference(view), view.scrollX, view.scrollY))
                }
            }
            else -> if (view !is TextView) {
                val canH = view.canScrollHorizontally(-1) || view.canScrollHorizontally(1)
                val canV = view.canScrollVertically(-1) || view.canScrollVertically(1)
                if (canH) horizontalScrollSlop = minOf(horizontalScrollSlop, slop)
                if (canV) verticalScrollSlop = minOf(verticalScrollSlop, slop)
                if (canH || canV) {
                    hasScrollingContainer = true
                    scrollStamps.add(ScrollStamp(WeakReference(view), view.scrollX, view.scrollY))
                }
            }
        }
        if (view is ViewGroup) {
            val childCount = view.childCount
            val point = FloatArray(2)
            var inverse: Matrix? = null
            for (index in childCount - 1 downTo 0) {
                val child = view.getChildAt(index)
                if (child.visibility != View.VISIBLE) continue
                point[0] = x + view.scrollX - child.left
                point[1] = y + view.scrollY - child.top
                if (!child.matrix.isIdentity) {
                    val m = inverse ?: Matrix().also { inverse = it }
                    if (!child.matrix.invert(m)) continue
                    m.mapPoints(point)
                }
                if (inspectScrollAncestors(child, point[0], point[1], depth + 1)) return true
            }
        }
        return true
    }

    private fun didScrollAncestorMove(): Boolean {
        val pager = pageOwnerRef?.get()
        if (pager != null && !pager.isSettled) return true
        for (index in scrollStamps.indices) {
            val stamp = scrollStamps[index]
            val v = stamp.view.get() ?: continue
            if (v.scrollX != stamp.scrollX || v.scrollY != stamp.scrollY) return true
        }
        return false
    }

    private data class ScrollStamp(
        val view: WeakReference<View>,
        val scrollX: Int,
        val scrollY: Int
    )

    private fun dispatchFiltered(
        event: MotionEvent,
        first: Int,
        offsetX: Float,
        offsetY: Float,
        original: (MotionEvent) -> Boolean
    ): Boolean {
        val filtered = if (first == event.historySize) MotionEvent.obtainNoHistory(event)
            else copyMoveFrom(event, first, offsetX, offsetY)
        try {
            return controller.dispatch(filtered) { forwarded ->
                if (forwarded === filtered) original(event)
                else {
                    // Lumen captured the drag and cancelled the native stream. Keep its original coordinates and metadata.
                    val cancelled = MotionEvent.obtain(event)
                    try {
                        cancelled.action = forwarded.action
                        original(cancelled)
                    } finally {
                        cancelled.recycle()
                    }
                }
            }
        } finally {
            filtered.recycle()
        }
    }

    private fun copyMoveFrom(event: MotionEvent, first: Int, offsetX: Float, offsetY: Float): MotionEvent {
        val properties = arrayOf(MotionEvent.PointerProperties())
        val coords = arrayOf(MotionEvent.PointerCoords())
        event.getPointerProperties(0, properties[0])
        fun readSample(index: Int): Long {
            val current = index == event.historySize
            if (current) event.getPointerCoords(0, coords[0])
            else event.getHistoricalPointerCoords(0, index, coords[0])
            coords[0].x += offsetX
            coords[0].y += offsetY
            return if (current) event.eventTime else event.getHistoricalEventTime(index)
        }
        return MotionEvent.obtain(
            event.downTime, readSample(first), MotionEvent.ACTION_MOVE, 1, properties, coords,
            event.metaState, event.buttonState, event.xPrecision, event.yPrecision, event.deviceId,
            event.edgeFlags, event.source, event.flags
        ).apply {
            for (index in (first + 1)..event.historySize) addBatch(readSample(index), coords, event.metaState)
            // Obtain in screen coordinates, then restore the window-local offset without moving raw coordinates.
            offsetLocation(-offsetX, -offsetY)
        }
    }

    private companion object {
        const val CHECK_FOR_TAP_GUARD_MS = 16L
    }
}

private fun outsideElasticSlop(dx: Float, dy: Float, slop: Float): Boolean =
    dx.isFinite() && dy.isFinite() && dx.toDouble() * dx + dy.toDouble() * dy > slop.toDouble() * slop

/** Returns the first sample for Lumen, or sampleCount to forward this early MOVE only to Android. */
internal inline fun firstElasticMoveSample(
    sampleCount: Int,
    slop: Float,
    deadline: Long,
    timeAt: (Int) -> Long,
    dxAt: (Int) -> Float,
    dyAt: (Int) -> Float,
    horizontalScrollSlop: Float = slop,
    verticalScrollSlop: Float = slop
): Int {
    var crossedRadialSlop = false
    val slopSquared = slop.toDouble() * slop
    for (index in 0 until sampleCount) {
        if (timeAt(index) >= deadline) return if (crossedRadialSlop) index else 0
        val dx = dxAt(index)
        val dy = dyAt(index)
        // Preserve any native scroll candidate along axes that can actually scroll.
        if (!dx.isFinite() || !dy.isFinite() ||
            abs(dx) > horizontalScrollSlop || abs(dy) > verticalScrollSlop
        ) return 0
        crossedRadialSlop = crossedRadialSlop || dx.toDouble() * dx + dy.toDouble() * dy > slopSquared
    }
    return if (crossedRadialSlop) sampleCount else 0
}

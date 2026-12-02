package com.Bilibili_Innocent_Lab.xposedmodule.ui.interaction

import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import com.lumen.coacervation.engine.interaction.ElasticMotionPolicy
import kotlin.math.abs

/**
 * Keeps minor diagonal finger motion inside the platform scroll slop during Lumen's hold.
 * The original dispatch still receives the complete stream and can claim it as usual.
 */
internal class WindowElasticTouchInput(root: View, private val controller: ElasticInteractionController) {
    private val slop = ViewConfiguration.get(root.context).scaledTouchSlop.toFloat()
    private var fingerPointerId = MotionEvent.INVALID_POINTER_ID
    private var downTime = 0L
    private var downEventTime = 0L
    private var downX = 0f
    private var downY = 0f
    private var lastX = 0f
    private var lastY = 0f

    fun dispatch(event: MotionEvent, original: (MotionEvent) -> Boolean): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                val tool = event.getToolType(0)
                val finger = tool == MotionEvent.TOOL_TYPE_FINGER ||
                    (tool == MotionEvent.TOOL_TYPE_UNKNOWN && event.isFromSource(InputDevice.SOURCE_TOUCHSCREEN))
                fingerPointerId = if (finger) event.getPointerId(0) else MotionEvent.INVALID_POINTER_ID
                downTime = event.downTime
                downEventTime = event.eventTime
                downX = event.rawX
                downY = event.rawY
                lastX = downX
                lastY = downY
            }
            MotionEvent.ACTION_UP -> {
                if (event.pointerCount == 1 && event.downTime == downTime &&
                    event.getPointerId(0) == fingerPointerId && event.eventTime - downEventTime >= ElasticMotionPolicy.HOLD_MILLIS &&
                    (event.rawX != lastX || event.rawY != lastY) &&
                    outsideElasticSlop(event.rawX - downX, event.rawY - downY, slop)
                ) {
                    // UP can carry the first out-of-slop position. Offer that real sample to
                    // Lumen before release; Android only receives CANCEL if Lumen takes the drag.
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
                fingerPointerId = MotionEvent.INVALID_POINTER_ID
            }
            MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_POINTER_DOWN ->
                fingerPointerId = MotionEvent.INVALID_POINTER_ID
            MotionEvent.ACTION_MOVE -> if (event.pointerCount == 1 && event.downTime == downTime &&
                event.getPointerId(0) == fingerPointerId
            ) {
                lastX = event.rawX
                lastY = event.rawY
                val deadline = downEventTime + ElasticMotionPolicy.HOLD_MILLIS
                val current = event.historySize
                val earliest = if (current == 0) event.eventTime else event.getHistoricalEventTime(0)
                if (earliest < downEventTime || earliest >= deadline) return controller.dispatch(event, original)
                val offsetX = event.rawX - event.x
                val offsetY = event.rawY - event.y
                val first = firstElasticMoveSample(
                    sampleCount = current + 1,
                    slop = slop,
                    deadline = deadline,
                    timeAt = { if (it == current) event.eventTime else event.getHistoricalEventTime(it) },
                    dxAt = { if (it == current) event.rawX - downX else event.getHistoricalX(0, it) + offsetX - downX },
                    dyAt = { if (it == current) event.rawY - downY else event.getHistoricalY(0, it) + offsetY - downY }
                )
                if (first > current) return original(event)
                if (first > 0) return dispatchFiltered(event, first, offsetX, offsetY, original)
            }
        }
        return controller.dispatch(event, original)
    }

    fun clear() {
        fingerPointerId = MotionEvent.INVALID_POINTER_ID
        controller.clear()
    }

    fun dispose() {
        fingerPointerId = MotionEvent.INVALID_POINTER_ID
        controller.dispose()
    }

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
    dyAt: (Int) -> Float
): Int {
    var crossedRadialSlop = false
    val slopSquared = slop.toDouble() * slop
    for (index in 0 until sampleCount) {
        if (timeAt(index) >= deadline) return if (crossedRadialSlop) index else 0
        val dx = dxAt(index)
        val dy = dyAt(index)
        // Preserve any native scroll candidate, even when an earlier sample was only diagonal jitter.
        if (!dx.isFinite() || !dy.isFinite() || abs(dx) > slop || abs(dy) > slop) return 0
        crossedRadialSlop = crossedRadialSlop || dx.toDouble() * dx + dy.toDouble() * dy > slopSquared
    }
    return if (crossedRadialSlop) sampleCount else 0
}

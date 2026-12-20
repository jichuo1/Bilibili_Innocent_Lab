package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.livepip

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.view.View
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.livepip.LivePipEdgeHidePolicy.EdgeSide

/**
 * 直播小窗贴边拉手：纯 Canvas 矢量绘制，零宿主资源 ID 依赖、onDraw 零分配。
 *
 * 贴右侧时左侧圆角并显示 `<`（向左展开）；贴左侧时右侧圆角并显示 `>`（向右展开）。
 */
internal class LivePipEdgeHandleView(context: Context) : View(context) {
    private val density = context.resources.displayMetrics.density.coerceAtLeast(1f)
    private val cornerRadiusPx = LivePipEdgeHidePolicy.CORNER_RADIUS_DP * density
    private val strokePx = LivePipEdgeHidePolicy.STROKE_WIDTH_DP * density
    private val chevronHalfW = LivePipEdgeHidePolicy.CHEVRON_HALF_WIDTH_DP * density
    private val chevronHalfH = LivePipEdgeHidePolicy.CHEVRON_HALF_HEIGHT_DP * density

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = COLOR_FILL_NORMAL
    }
    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = strokePx
        color = COLOR_BORDER
    }
    private val chevronPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = LivePipEdgeHidePolicy.CHEVRON_STROKE_DP * density
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        color = COLOR_CHEVRON
    }

    private val pillPath = Path()
    private val borderPath = Path()
    private val chevronPath = Path()
    private val boundsRect = RectF()
    private val borderRect = RectF()
    private val radii = FloatArray(8)

    var edgeSide: EdgeSide = EdgeSide.RIGHT
        set(value) {
            if (field == value) return
            field = value
            rebuildPaths(width, height)
            invalidate()
        }

    var pressedHighlight: Boolean = false
        set(value) {
            if (field == value) return
            field = value
            fillPaint.color = if (value) COLOR_FILL_PRESSED else COLOR_FILL_NORMAL
            invalidate()
        }

    init {
        isClickable = true
        isFocusable = true
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        rebuildPaths(w, h)
    }

    private fun rebuildPaths(w: Int, h: Int) {
        pillPath.reset()
        borderPath.reset()
        chevronPath.reset()
        if (w <= 0 || h <= 0) return

        val r = cornerRadiusPx.coerceAtMost(minOf(w.toFloat(), h * 0.5f))
        if (edgeSide == EdgeSide.RIGHT) {
            // 贴右边缘：左上/左下圆角，右侧贴边直角。
            radii[0] = r; radii[1] = r
            radii[2] = 0f; radii[3] = 0f
            radii[4] = 0f; radii[5] = 0f
            radii[6] = r; radii[7] = r
        } else {
            // 贴左边缘：右上/右下圆角，左侧贴边直角。
            radii[0] = 0f; radii[1] = 0f
            radii[2] = r; radii[3] = r
            radii[4] = r; radii[5] = r
            radii[6] = 0f; radii[7] = 0f
        }
        boundsRect.set(0f, 0f, w.toFloat(), h.toFloat())
        pillPath.addRoundRect(boundsRect, radii, Path.Direction.CW)

        val halfStroke = strokePx * 0.5f
        if (edgeSide == EdgeSide.RIGHT) {
            borderRect.set(halfStroke, halfStroke, w.toFloat() + strokePx, h.toFloat() - halfStroke)
        } else {
            borderRect.set(-strokePx, halfStroke, w.toFloat() - halfStroke, h.toFloat() - halfStroke)
        }
        borderPath.addRoundRect(borderRect, radii, Path.Direction.CW)

        val cx = w * 0.5f
        val cy = h * 0.5f
        val hw = chevronHalfW.coerceAtMost(w * 0.24f)
        val hh = chevronHalfH.coerceAtMost(h * 0.26f)
        if (edgeSide == EdgeSide.RIGHT) {
            // `<` 指向左侧展开。
            chevronPath.moveTo(cx + hw * 0.65f, cy - hh)
            chevronPath.lineTo(cx - hw * 0.65f, cy)
            chevronPath.lineTo(cx + hw * 0.65f, cy + hh)
        } else {
            // `>` 指向右侧展开。
            chevronPath.moveTo(cx - hw * 0.65f, cy - hh)
            chevronPath.lineTo(cx + hw * 0.65f, cy)
            chevronPath.lineTo(cx - hw * 0.65f, cy + hh)
        }
    }

    override fun onDraw(canvas: Canvas) {
        if (width <= 0 || height <= 0) return
        canvas.drawPath(pillPath, fillPaint)
        canvas.drawPath(borderPath, borderPaint)
        canvas.drawPath(chevronPath, chevronPaint)
    }

    private companion object {
        val COLOR_FILL_NORMAL = Color.argb(0xE8, 0x1A, 0x1C, 0x20)
        val COLOR_FILL_PRESSED = Color.argb(0xF5, 0x2A, 0x2E, 0x35)
        val COLOR_BORDER = Color.argb(0x40, 0xFF, 0xFF, 0xFF)
        val COLOR_CHEVRON = Color.argb(0xF2, 0xFF, 0xFF, 0xFF)
    }
}

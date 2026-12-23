// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.livepip

import android.content.Context
import android.content.res.Configuration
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
 * - 贴右侧时左侧圆角并显示 `<`（向左展开）；贴左侧时右侧圆角并显示 `>`（向右展开）。
 * - 自动适配深浅色模式对比度，并在箭头上方绘制克制的直播活跃状态圆点，提示后台直播仍在播放。
 */
internal class LivePipEdgeHandleView(context: Context) : View(context) {
    private val density = context.resources.displayMetrics.density.coerceAtLeast(1f)
    private val cornerRadiusPx = LivePipEdgeHidePolicy.CORNER_RADIUS_DP * density
    private val strokePx = LivePipEdgeHidePolicy.STROKE_WIDTH_DP * density
    private val chevronHalfW = LivePipEdgeHidePolicy.CHEVRON_HALF_WIDTH_DP * density
    private val chevronHalfH = LivePipEdgeHidePolicy.CHEVRON_HALF_HEIGHT_DP * density
    private val liveDotRadiusPx = LivePipEdgeHidePolicy.LIVE_DOT_RADIUS_DP * density
    private val liveDotGapPx = 7f * density

    private var nightMode = isNightMode(context)

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = strokePx
    }
    private val chevronPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = LivePipEdgeHidePolicy.CHEVRON_STROKE_DP * density
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val liveDotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = COLOR_LIVE_DOT
    }

    private val pillPath = Path()
    private val borderPath = Path()
    private val chevronPath = Path()
    private val boundsRect = RectF()
    private val borderRect = RectF()
    private val radii = FloatArray(8)
    private var liveDotCx = 0f
    private var liveDotCy = 0f
    private var showLiveDot = false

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
            applyThemePalette()
            invalidate()
        }

    init {
        isClickable = true
        isFocusable = true
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
        applyThemePalette()
    }

    fun refreshThemeColors() {
        val nextNight = isNightMode(context)
        if (nextNight != nightMode) {
            nightMode = nextNight
            applyThemePalette()
            invalidate()
        }
    }

    private fun applyThemePalette() {
        fillPaint.color = when {
            nightMode && pressedHighlight -> COLOR_FILL_DARK_PRESSED
            nightMode -> COLOR_FILL_DARK_NORMAL
            pressedHighlight -> COLOR_FILL_LIGHT_PRESSED
            else -> COLOR_FILL_LIGHT_NORMAL
        }
        borderPaint.color = if (nightMode) COLOR_BORDER_DARK else COLOR_BORDER_LIGHT
        chevronPaint.color = COLOR_CHEVRON
    }

    override fun performClick(): Boolean = super.performClick()

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        rebuildPaths(w, h)
    }

    private fun rebuildPaths(w: Int, h: Int) {
        pillPath.reset()
        borderPath.reset()
        chevronPath.reset()
        showLiveDot = false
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
        val hw = chevronHalfW.coerceAtMost(w * 0.24f)
        val hh = chevronHalfH.coerceAtMost(h * 0.24f)
        val hasRoomForDot = h >= (hh * 2f + liveDotRadiusPx * 2f + liveDotGapPx + 12f * density)
        val cy = if (hasRoomForDot) h * 0.5f + liveDotRadiusPx * 1.4f else h * 0.5f
        if (hasRoomForDot) {
            liveDotCx = cx
            liveDotCy = cy - hh - liveDotGapPx
            showLiveDot = liveDotCy - liveDotRadiusPx >= strokePx * 2f
        }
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
        if (showLiveDot) {
            canvas.drawCircle(liveDotCx, liveDotCy, liveDotRadiusPx, liveDotPaint)
        }
        canvas.drawPath(chevronPath, chevronPaint)
    }

    private companion object {
        val COLOR_FILL_LIGHT_NORMAL = Color.argb(0xE8, 0x1A, 0x1C, 0x20)
        val COLOR_FILL_LIGHT_PRESSED = Color.argb(0xF5, 0x2A, 0x2E, 0x35)
        val COLOR_FILL_DARK_NORMAL = Color.argb(0xF0, 0x2D, 0x31, 0x3A)
        val COLOR_FILL_DARK_PRESSED = Color.argb(0xFA, 0x3C, 0x42, 0x4E)
        val COLOR_BORDER_LIGHT = Color.argb(0x45, 0xFF, 0xFF, 0xFF)
        val COLOR_BORDER_DARK = Color.argb(0x6B, 0xFF, 0xFF, 0xFF)
        val COLOR_CHEVRON = Color.argb(0xF5, 0xFF, 0xFF, 0xFF)
        val COLOR_LIVE_DOT = Color.argb(0xF0, 0xFB, 0x72, 0x99)

        fun isNightMode(context: Context): Boolean =
            (context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
                Configuration.UI_MODE_NIGHT_YES
    }
}

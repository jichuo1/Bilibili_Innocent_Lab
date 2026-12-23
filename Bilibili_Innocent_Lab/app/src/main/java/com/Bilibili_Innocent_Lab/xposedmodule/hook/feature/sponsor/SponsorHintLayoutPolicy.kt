// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.sponsor

import kotlin.math.roundToInt

/**
 * 商单提示浮层的纯几何定位策略（无 Android 依赖，可完整 JVM 单测）。
 *
 * 三场景定位规则（手动「跳过」与自动跳过后的「撤销」保持一致位置，避免视线跳动）：
 * - **横屏详情页（`DETAIL` 且横屏）**：统一右下角（`BOTTOM | END`），位于横屏进度条及极简起止标上方
 *   （默认 `76dp + 系统栏下沿`，若实测活跃进度条上沿更高则按需抬升 8dp 避让），不遮挡进度条与底栏按钮。
 * - **竖屏详情页（`DETAIL` 且竖屏）**：统一锚定在视频画幅正下方外侧右侧（`TOP | END`），
 *   优先使用实测视频渲染视图底边，缺失时按 16:9 画幅兜底，贴近简介/标题区右侧且 0% 遮挡视频画面。
 * - **竖屏短视频（`STORY`）**：统一右下角（`BOTTOM | END`，`64dp + 系统栏下沿`）。
 */
internal object SponsorHintLayoutPolicy {
    enum class VerticalAlign { TOP, BOTTOM }
    enum class HorizontalAlign { CENTER, END }

    data class Spec(
        val vertical: VerticalAlign,
        val horizontal: HorizontalAlign,
        val marginStartPx: Int,
        val marginEndPx: Int,
        val topMarginPx: Int,
        val bottomMarginPx: Int,
        val maxTextWidthPx: Int
    )

    fun resolve(
        isStory: Boolean,
        isUndo: Boolean,
        isLandscape: Boolean,
        isRtl: Boolean,
        rootWidthPx: Int,
        rootHeightPx: Int,
        insetLeftPx: Int,
        insetTopPx: Int,
        insetRightPx: Int,
        insetBottomPx: Int,
        density: Float,
        playerBottomPx: Int? = null,
        seekBarOverlayTopPx: Int? = null
    ): Spec {
        val safeDensity = density.coerceAtLeast(0.5f)
        fun dp(value: Int): Int = (value * safeDensity).roundToInt()

        val safeRootW = rootWidthPx.coerceAtLeast(dp(240))
        val safeRootH = rootHeightPx.coerceAtLeast(dp(240))
        val safeTopInset = insetTopPx.coerceAtLeast(0)
        val safeBottomInset = insetBottomPx.coerceAtLeast(0)
        val landscapeDetail = !isStory && isLandscape
        val portraitDetail = !isStory && !isLandscape

        val extraStart = if (landscapeDetail) (if (isRtl) insetRightPx else insetLeftPx) else 0
        val extraEnd = if (landscapeDetail) (if (isRtl) insetLeftPx else insetRightPx) else 0
        val sideBase = dp(if (portraitDetail) 12 else 16)
        val marginStart = sideBase + extraStart.coerceAtLeast(0)
        val marginEnd = sideBase + extraEnd.coerceAtLeast(0)

        val vertical: VerticalAlign
        val topMargin: Int
        val bottomMargin: Int
        when {
            portraitDetail -> {
                vertical = VerticalAlign.TOP
                val minValidPlayerBottom = safeTopInset + dp(80)
                val maxValidPlayerBottom = (safeRootH * 0.78f).roundToInt()
                val resolvedPlayerBottom = playerBottomPx
                    ?.takeIf { it in minValidPlayerBottom..maxValidPlayerBottom }
                    ?: (safeTopInset + (safeRootW * 9f / 16f).roundToInt())
                val minTop = safeTopInset + dp(48)
                val maxTop = (safeRootH - safeBottomInset - dp(56)).coerceAtLeast(minTop)
                topMargin = (resolvedPlayerBottom + dp(6)).coerceIn(minTop, maxTop)
                bottomMargin = 0
            }
            landscapeDetail -> {
                vertical = VerticalAlign.BOTTOM
                topMargin = 0
                val defaultBottom = dp(76) + safeBottomInset
                val maxReasonableBottom = (safeRootH * 0.44f).roundToInt().coerceAtLeast(defaultBottom)
                val dynamicAboveBar = seekBarOverlayTopPx
                    ?.takeIf { it in 1 until safeRootH }
                    ?.let { (safeRootH - it + dp(8)).coerceAtMost(maxReasonableBottom) }
                bottomMargin = maxOf(defaultBottom, dynamicAboveBar ?: 0)
            }
            else -> {
                // Story 竖屏样式视频：手动跳与已跳过均展示在右下角，位于底部进度条上方。
                vertical = VerticalAlign.BOTTOM
                topMargin = 0
                bottomMargin = dp(64) + safeBottomInset
            }
        }

        val availableWidth = (safeRootW - marginStart - marginEnd).coerceAtLeast(dp(120))
        val chromeReserve = dp(if (isUndo) 118 else 68)
        val widthRatioCap = when {
            landscapeDetail -> 0.44f
            portraitDetail -> 0.62f
            else -> 0.72f
        }
        val hardCap = (safeRootW * widthRatioCap).roundToInt()
        val maxTextWidth = (minOf(availableWidth, hardCap) - chromeReserve).coerceAtLeast(dp(48))

        return Spec(
            vertical = vertical,
            horizontal = HorizontalAlign.END,
            marginStartPx = marginStart,
            marginEndPx = marginEnd,
            topMarginPx = topMargin.coerceAtLeast(0),
            bottomMarginPx = bottomMargin.coerceAtLeast(0),
            maxTextWidthPx = maxTextWidth
        )
    }
}

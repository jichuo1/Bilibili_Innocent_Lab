// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.ui.view

import android.content.Context
import android.graphics.Color
import android.graphics.RectF
import android.widget.LinearLayout
import com.Bilibili_Innocent_Lab.xposedmodule.ui.skin.activity.SkinnedActivity
import com.lumen.coacervation.engine.liquid.LiquidMotionSurfaceFrameProvider

/** SectionExpansionController animates the drawable bounds independently of the measured card. */
internal class ExpandingSkinCard(context: Context) : LinearLayout(context), LiquidMotionSurfaceFrameProvider {
    private var radiusPx = 0f
    private var fallbackColor = Color.TRANSPARENT

    fun setCardSurface(activity: SkinnedActivity, color: Int, radiusDp: Float = 15f) {
        radiusPx = radiusDp * resources.displayMetrics.density
        fallbackColor = color
        background = activity.skinCardBackground(color, radiusDp)
    }

    override fun copyLiquidMotionBounds(outBounds: RectF) {
        val surface = background
        if (surface == null) outBounds.setEmpty() else outBounds.set(surface.bounds)
    }

    override fun liquidMotionCornerRadiusPx(): Float = radiusPx

    override fun liquidMotionFallbackColor(): Int = fallbackColor
}

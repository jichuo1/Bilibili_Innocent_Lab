// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

@file:Suppress("SetTextI18n")

package com.Bilibili_Innocent_Lab.xposedmodule.ui.activity

import android.app.Dialog
import android.util.Log
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.edit
import com.Bilibili_Innocent_Lab.xposedmodule.R
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.FeaturePreferences
import com.Bilibili_Innocent_Lab.xposedmodule.hook.hostui.cards.HostVideoCardStyleSpec
import com.Bilibili_Innocent_Lab.xposedmodule.settings.prefs
import com.lumen.coacervation.engine.widget.LumenSlider
import com.lumen.coacervation.engine.widget.LumenSliderOptions
import com.lumen.coacervation.engine.widget.LumenSliderRange
import com.lumen.coacervation.engine.widget.LumenSliderShape
import com.lumen.coacervation.engine.widget.LumenSliderValueFormatter
import io.github.jichuo1.meguviz.android.extensions.textColor
import kotlin.math.roundToInt

internal fun MainActivity.showHostVideoCardRadiusDialog(anchor: View, onSaved: () -> Unit) {
    val density = resources.displayMetrics.density
    val dialog = Dialog(this).also { installDialogElasticInteraction(it) }
    val container = createModalContainer()
    container.addView(TextView(this).apply {
        text = getString(R.string.host_video_card_radius)
        textSize = 17f
        textColor = getColor(R.color.colorTextDark)
    })
    container.addView(TextView(this).apply {
        text = getString(R.string.host_video_card_radius_tip)
        textSize = 12f
        textColor = getColor(R.color.colorTextGray)
    }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = (12 * density).toInt() })
    val value = TextView(this).apply {
        textSize = 16f
        textColor = getColor(R.color.colorTextDark)
        gravity = Gravity.CENTER
    }
    var selectedRadius = (hostVideoCardRadiusDp.takeIf { it >= 0 } ?: 20).coerceIn(0, HostVideoCardStyleSpec.MAX_RADIUS_DP)
    value.text = "$selectedRadius dp"
    val slider = LumenSlider(this).apply {
        contentDescription = getString(R.string.host_video_card_radius)
        valueFormatter = LumenSliderValueFormatter { "${it.roundToInt().coerceIn(0, HostVideoCardStyleSpec.MAX_RADIUS_DP)} dp" }
        configurePreparedSkinSlider(
            slider = this,
            range = LumenSliderRange(from = 0f, to = HostVideoCardStyleSpec.MAX_RADIUS_DP.toFloat(), step = 0f),
            value = selectedRadius.toFloat(),
            options = LumenSliderOptions(shape = LumenSliderShape.CAPSULE, showTicks = false)
        )
        setOnValueChangeListener { _, rawValue, fromUser ->
            if (!fromUser) return@setOnValueChangeListener
            selectedRadius = rawValue.roundToInt().coerceIn(0, HostVideoCardStyleSpec.MAX_RADIUS_DP)
            value.text = "$selectedRadius dp"
        }
    }
    container.addView(value, LinearLayout.LayoutParams(-1, -2).apply { topMargin = (16 * density).toInt() })
    container.addView(slider, LinearLayout.LayoutParams(-1, -2).apply { topMargin = (8 * density).toInt() })
    fun save(radius: Int) {
        runCatching { prefs().edit { putInt(FeaturePreferences.HOST_VIDEO_CARD_RADIUS_DP, radius) } }
            .onSuccess {
                hostVideoCardRadiusDp = radius
                onSaved()
                dismissWithAnimation(dialog, container) {}
            }.onFailure {
                Log.e("BilibiliInnocentLab", "write host video card radius failed", it)
            }
    }
    container.addView(createGitHubMenuRow(
        title = getString(R.string.host_video_card_radius_default),
        subtitle = "",
        highlight = hostVideoCardRadiusDp == HostVideoCardStyleSpec.DEFAULT_RADIUS
    ) { save(HostVideoCardStyleSpec.DEFAULT_RADIUS) },
        LinearLayout.LayoutParams(-1, -2).apply { topMargin = (12 * density).toInt() })
    val buttons = LinearLayout(this).apply { gravity = Gravity.END }
    listOf(R.string.dialog_cancel, R.string.dialog_confirm).forEach { label ->
        buttons.addView(TextView(this).apply {
            text = getString(label)
            textSize = 15f
            textColor = if (label == R.string.dialog_confirm) monetColors.primary else getColor(R.color.colorTextGray)
            setPadding((20 * density).toInt(), (14 * density).toInt(), (20 * density).toInt(), (14 * density).toInt())
            background = selfRippleBackground(14f)
            isClickable = true
            isFocusable = true
            setOnClickListener {
                if (label == R.string.dialog_confirm) save(selectedRadius)
                else dismissWithAnimation(dialog, container) {}
            }
        })
    }
    container.addView(buttons, LinearLayout.LayoutParams(-1, -2))
    presentModalDialog(dialog, container, anchor, onDismissed = { slider.dispose() })
}

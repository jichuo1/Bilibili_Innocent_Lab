// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.ui.activity

import android.app.Dialog
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.annotation.StringRes
import com.Bilibili_Innocent_Lab.xposedmodule.R
import com.Bilibili_Innocent_Lab.xposedmodule.settings.appearance.MaterialColorSource
import com.Bilibili_Innocent_Lab.xposedmodule.settings.appearance.MaterialColorSourceStore
import com.Bilibili_Innocent_Lab.xposedmodule.ui.theme.ModuleBackgroundSeed
import com.Bilibili_Innocent_Lab.xposedmodule.ui.widget.MaxHeightScrollView
import com.lumen.coacervation.engine.background.LiquidBackgroundMode
import com.lumen.coacervation.engine.background.LiquidBackgroundStore
import io.github.jichuo1.meguviz.android.extensions.toast

@StringRes
private fun MaterialColorSource.label() = when (this) {
    MaterialColorSource.SYSTEM -> R.string.material_color_source_system
    MaterialColorSource.IMAGE -> R.string.material_color_source_image
    MaterialColorSource.MIXED -> R.string.material_color_source_mixed
}

internal fun MainActivity.currentMaterialColorSourceSummary(): String =
    getString(MaterialColorSourceStore.read(applicationContext).label())

internal fun MainActivity.showMaterialColorSourceDialog(anchor: View) {
    val dialog = Dialog(this).also { installDialogElasticInteraction(it) }
    val container = createModalContainer()
    val context = applicationContext
    val current = MaterialColorSourceStore.read(context)
    val background = LiquidBackgroundStore.read(context)
    var applying = false
    fun spacing(dp: Int) = LinearLayout.LayoutParams(-1, -2).apply {
        topMargin = (dp * resources.displayMetrics.density).toInt()
    }

    fun select(source: MaterialColorSource) {
        if (applying) return
        applying = true
        fun applySelection() {
            if (activeConfirmDialog !== dialog || !dialog.isShowing || isFinishing || isDestroyed) return
            dismissWithAnimation(dialog, container) {
                if (source != current && !isFinishing && !isDestroyed) {
                    if (MaterialColorSourceStore.write(context, source)) recreate()
                    else toast(getString(R.string.material_color_source_save_failed))
                }
            }
        }
        if (source == current || source == MaterialColorSource.SYSTEM || !background.assetPresent) {
            applySelection()
        } else {
            liquidBackgroundWorker.execute {
                ModuleBackgroundSeed.prepare(context)
                runOnUiThread { applySelection() }
            }
        }
    }

    container.addView(TextView(this).apply {
        setText(R.string.material_color_source_title)
        textSize = 17f
        setTextColor(getColor(R.color.colorTextDark))
    }, spacing(0))
    val choices = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
    MaterialColorSource.entries.forEach { source ->
        val description = when (source) {
            MaterialColorSource.SYSTEM -> R.string.material_color_source_system_tip
            MaterialColorSource.IMAGE -> R.string.material_color_source_image_tip
            MaterialColorSource.MIXED -> R.string.material_color_source_mixed_tip
        }
        choices.addView(createGitHubMenuRow(getString(source.label()), getString(description), source == current) {
            select(source)
        }.apply { isSelected = source == current }, spacing(6))
    }
    if (background.config.mode != LiquidBackgroundMode.CUSTOM || !background.assetPresent) {
        choices.addView(createModalTip(getString(R.string.material_color_source_no_image)), spacing(10))
    }
    container.addView(MaxHeightScrollView(this, modalScrollMaxHeight(440, 0.5f)).apply {
        addView(choices, FrameLayout.LayoutParams(-1, -2))
    }, spacing(0))
    container.addView(createTermsActionButton(getString(R.string.dialog_close), filled = false) {
        dismissWithAnimation(dialog, container) {}
    }, spacing(14))
    presentModalDialog(dialog, container, anchor)
}

// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.ui.activity

import android.app.Dialog
import android.graphics.Typeface
import android.view.View
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.TextView
import androidx.annotation.StringRes
import com.Bilibili_Innocent_Lab.xposedmodule.R
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.FeaturePreferences
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.PlayerToolbarElement
import com.Bilibili_Innocent_Lab.xposedmodule.settings.prefs
import com.Bilibili_Innocent_Lab.xposedmodule.ui.widget.MaxHeightScrollView
import io.github.jichuo1.meguviz.android.extensions.toast

@StringRes
internal fun PlayerToolbarElement.playerToolbarLabel() = when (this) {
    PlayerToolbarElement.LISTEN -> R.string.player_toolbar_element_listen
    PlayerToolbarElement.CAST_SCREEN -> R.string.player_toolbar_element_cast_screen
    PlayerToolbarElement.HOME -> R.string.player_toolbar_element_home
    PlayerToolbarElement.MINI_PLAYER -> R.string.player_toolbar_element_mini_player
}

internal fun MainActivity.selectedPlayerToolbarElements(): Set<PlayerToolbarElement> =
    PlayerToolbarElement.parse(
        prefs().getString(FeaturePreferences.PLAYER_TOOLBAR_ELEMENTS_HIDDEN, "").orEmpty()
    )

internal fun MainActivity.playerToolbarElementsSummary(count: Int): String =
    if (count == 0) getString(R.string.player_toolbar_elements_none)
    else getString(R.string.player_toolbar_elements_selected, count, PlayerToolbarElement.entries.size)

internal fun MainActivity.showPlayerToolbarElementsDialog(anchor: View, onSaved: (Int) -> Unit) {
    if (!playerToolbarElementsEnabled) return
    val density = resources.displayMetrics.density
    val original = selectedPlayerToolbarElements()
    val dialog = Dialog(this).also { installDialogElasticInteraction(it) }
    val container = createModalContainer()
    fun gap(dp: Int) = LinearLayout.LayoutParams(-1, -2).apply { topMargin = (dp * density).toInt() }
    container.addView(TextView(this).apply {
        setText(R.string.player_toolbar_elements_hidden)
        textSize = 18f
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(getColor(R.color.colorTextDark))
    }, gap(0))
    container.addView(createModalTip(getString(R.string.player_toolbar_elements_dialog_tip)), gap(6))

    val items = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
    val checkboxes = PlayerToolbarElement.entries.associateWith { element ->
        CheckBox(this).apply {
            setText(element.playerToolbarLabel())
            textSize = 14f
            setTextColor(getColor(R.color.colorTextDark))
            minimumHeight = (48 * density).toInt()
            isChecked = element in original
            items.addView(this, gap(0))
        }
    }
    container.addView(MaxHeightScrollView(this, modalScrollMaxHeight(440, 0.5f)).apply {
        addView(items)
    }, gap(8))

    val buttons = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
    buttons.addView(createTermsActionButton(getString(R.string.dialog_cancel), filled = false) {
        dismissWithAnimation(dialog, container) {}
    }, LinearLayout.LayoutParams(0, -2, 1f))
    val save = createTermsActionButton(getString(R.string.player_toolbar_elements_save), filled = true) {
        val selected = checkboxes.filterValues { it.isChecked }.keys
        if (selected != original && playerToolbarElementsEnabled) {
            val result = SettingWritePolicy.attemptString(
                { prefs() }, FeaturePreferences.PLAYER_TOOLBAR_ELEMENTS_HIDDEN,
                PlayerToolbarElement.encode(original), PlayerToolbarElement.encode(selected),
                commitSynchronously = true
            )
            if (!result.saved) {
                toast(getString(R.string.player_toolbar_elements_save_failed))
                return@createTermsActionButton
            }
            onSaved(selected.size)
        }
        dismissWithAnimation(dialog, container) {}
    }
    buttons.addView(save, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = (8 * density).toInt() })
    container.addView(buttons, gap(12))
    presentModalDialog(dialog, container, anchor)
}

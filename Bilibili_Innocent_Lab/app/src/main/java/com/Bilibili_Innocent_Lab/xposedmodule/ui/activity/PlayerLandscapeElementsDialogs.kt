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
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.PlayerLandscapeElement
import com.Bilibili_Innocent_Lab.xposedmodule.settings.prefs
import com.Bilibili_Innocent_Lab.xposedmodule.ui.widget.MaxHeightScrollView
import io.github.jichuo1.meguviz.android.extensions.toast

@StringRes
internal fun PlayerLandscapeElement.playerLandscapeLabel() = when (this) {
    PlayerLandscapeElement.UP_FOLLOW -> R.string.player_landscape_element_up_follow
    PlayerLandscapeElement.LIKE -> R.string.player_landscape_element_like
    PlayerLandscapeElement.DISLIKE -> R.string.player_landscape_element_dislike
    PlayerLandscapeElement.COIN -> R.string.player_landscape_element_coin
    PlayerLandscapeElement.CHARGE -> R.string.player_landscape_element_charge
    PlayerLandscapeElement.SHARE -> R.string.player_landscape_element_share
    PlayerLandscapeElement.SCREENSHOT -> R.string.player_landscape_element_screenshot
    PlayerLandscapeElement.SCREEN_LOCK -> R.string.player_landscape_element_screen_lock
    PlayerLandscapeElement.SIDE_RECOMMEND -> R.string.player_landscape_element_side_recommend
    PlayerLandscapeElement.DANMAKU_INPUT -> R.string.player_landscape_element_danmaku_input
    PlayerLandscapeElement.FAVORITE -> R.string.player_landscape_element_favorite
    PlayerLandscapeElement.ONLINE_COUNT -> R.string.player_landscape_element_online_count
    PlayerLandscapeElement.COMMENT -> R.string.player_landscape_element_comment
    PlayerLandscapeElement.BGM -> R.string.player_landscape_element_bgm
    PlayerLandscapeElement.WATCH_POINT -> R.string.player_landscape_element_watch_point
    PlayerLandscapeElement.BATTERY_TIME -> R.string.player_landscape_element_battery_time
}

internal fun MainActivity.selectedPlayerLandscapeElements(): Set<PlayerLandscapeElement> =
    PlayerLandscapeElement.parse(
        prefs().getString(FeaturePreferences.PLAYER_LANDSCAPE_ELEMENTS_HIDDEN, "").orEmpty()
    )

internal fun MainActivity.playerLandscapeElementsSummary(count: Int): String =
    if (count == 0) getString(R.string.player_landscape_elements_none)
    else getString(R.string.player_landscape_elements_selected, count, PlayerLandscapeElement.entries.size)

internal fun MainActivity.showPlayerLandscapeElementsDialog(anchor: View, onSaved: (Int) -> Unit) {
    if (!playerLandscapeElementsEnabled) return
    val density = resources.displayMetrics.density
    val original = selectedPlayerLandscapeElements()
    val dialog = Dialog(this).also { installDialogElasticInteraction(it) }
    val container = createModalContainer()
    fun gap(dp: Int) = LinearLayout.LayoutParams(-1, -2).apply { topMargin = (dp * density).toInt() }
    container.addView(TextView(this).apply {
        setText(R.string.player_landscape_elements_hidden)
        textSize = 18f
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(getColor(R.color.colorTextDark))
    }, gap(0))
    container.addView(createModalTip(getString(R.string.player_landscape_elements_dialog_tip)), gap(6))

    val items = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
    val checkboxes = PlayerLandscapeElement.entries.associateWith { element ->
        CheckBox(this).apply {
            setText(element.playerLandscapeLabel())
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
    val save = createTermsActionButton(getString(R.string.player_landscape_elements_save), filled = true) {
        val selected = checkboxes.filterValues { it.isChecked }.keys
        if (selected != original && playerLandscapeElementsEnabled) {
            val result = SettingWritePolicy.attemptString(
                { prefs() }, FeaturePreferences.PLAYER_LANDSCAPE_ELEMENTS_HIDDEN,
                PlayerLandscapeElement.encode(original), PlayerLandscapeElement.encode(selected),
                commitSynchronously = true
            )
            if (!result.saved) {
                toast(getString(R.string.player_landscape_elements_save_failed))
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

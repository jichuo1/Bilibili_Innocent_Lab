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
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.LiveRoomElement
import com.Bilibili_Innocent_Lab.xposedmodule.settings.prefs
import com.Bilibili_Innocent_Lab.xposedmodule.ui.widget.MaxHeightScrollView
import io.github.jichuo1.meguviz.android.extensions.toast

@StringRes
internal fun LiveRoomElement.liveRoomLabel() = when (this) {
    LiveRoomElement.LIKE_COUNT -> R.string.live_room_element_like_count
    LiveRoomElement.POPULARITY -> R.string.live_room_element_popularity
    LiveRoomElement.SHARE -> R.string.live_room_element_share
    LiveRoomElement.BATTERY -> R.string.live_room_element_battery
    LiveRoomElement.MORE_LIVE -> R.string.live_room_element_more_live
    LiveRoomElement.SCREEN_LOCK -> R.string.live_room_element_screen_lock
    LiveRoomElement.AUDIO_TO_TEXT -> R.string.live_room_element_audio_to_text
    LiveRoomElement.DANMAKU_INPUT -> R.string.live_room_element_danmaku_input
    LiveRoomElement.SHOPPING_CARD -> R.string.live_room_element_shopping_card
    LiveRoomElement.SHOPPING_CART -> R.string.live_room_element_shopping_cart
    LiveRoomElement.GIFT -> R.string.live_room_element_gift
    LiveRoomElement.GAME_PROMOTION -> R.string.live_room_element_game_promotion
}

internal fun MainActivity.selectedLiveRoomElements(): Set<LiveRoomElement> =
    LiveRoomElement.parse(prefs().getString(FeaturePreferences.LIVE_ROOM_ELEMENTS_HIDDEN, "").orEmpty())

internal fun MainActivity.liveRoomElementsSummary(count: Int): String =
    if (count == 0) getString(R.string.live_room_elements_none)
    else getString(R.string.live_room_elements_selected, count, LiveRoomElement.entries.size)

internal fun MainActivity.showLiveRoomElementsDialog(anchor: View, onSaved: (Int) -> Unit) {
    if (!liveRoomElementsEnabled) return
    val density = resources.displayMetrics.density
    val original = selectedLiveRoomElements()
    val dialog = Dialog(this).also { installDialogElasticInteraction(it) }
    val container = createModalContainer()
    fun gap(dp: Int) = LinearLayout.LayoutParams(-1, -2).apply { topMargin = (dp * density).toInt() }
    container.addView(TextView(this).apply {
        setText(R.string.live_room_elements_hidden)
        textSize = 18f
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(getColor(R.color.colorTextDark))
    }, gap(0))
    container.addView(createModalTip(getString(R.string.live_room_elements_dialog_tip)), gap(6))

    val items = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
    val checkboxes = LiveRoomElement.entries.associateWith { element ->
        CheckBox(this).apply {
            setText(element.liveRoomLabel())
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
    val save = createTermsActionButton(getString(R.string.live_room_elements_save), filled = true) {
        val selected = checkboxes.filterValues { it.isChecked }.keys
        if (selected != original && liveRoomElementsEnabled) {
            val result = SettingWritePolicy.attemptString(
                { prefs() }, FeaturePreferences.LIVE_ROOM_ELEMENTS_HIDDEN,
                LiveRoomElement.encode(original), LiveRoomElement.encode(selected), commitSynchronously = true
            )
            if (!result.saved) {
                toast(getString(R.string.live_room_elements_save_failed))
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

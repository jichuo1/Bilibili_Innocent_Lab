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
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.lifecycle.Lifecycle
import com.Bilibili_Innocent_Lab.xposedmodule.R
import com.Bilibili_Innocent_Lab.xposedmodule.settings.terms.UserTermsConsentStore

internal fun MainActivity.showRoamingBackupGuide() {
    val density = resources.displayMetrics.density
    val dialog = Dialog(this).also { installDialogElasticInteraction(it) }
    val container = createModalContainer()
    var shown = false
    var closing = false
    fun recordShown() {
        if (shown) return
        shown = true
        UserTermsConsentStore.recordRoamingBackupGuideShown(applicationContext)
    }
    container.addView(TextView(this).apply {
        setText(R.string.roaming_backup_guide_title)
        setTextColor(getColor(R.color.colorTextDark))
        textSize = 19f
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    })
    val message = TextView(this).apply {
        setText(R.string.roaming_backup_guide_body)
        setTextColor(getColor(R.color.colorTextDark))
        textSize = 14f
        setLineSpacing(5 * density, 1f)
        setPadding((12 * density).toInt(), (10 * density).toInt(), (12 * density).toInt(), (10 * density).toInt())
    }
    container.addView(ScrollView(this).apply { addView(message) },
        LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f).apply { topMargin = (16 * density).toInt() })

    fun addAction(label: Int, filled: Boolean, action: () -> Unit) {
        val button = createTermsActionButton(getString(label), filled) {
            if (!closing) {
                closing = true
                recordShown()
                action()
            }
        }
        container.addView(button,
            LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = (8 * density).toInt() })
    }
    addAction(R.string.roaming_backup_guide_open, filled = true) {
        dismissWithAnimation(dialog, container) {
            if (!isFinishing && !isDestroyed && userTermsDecision.isAuthorized &&
                lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
            ) {
                launchSettingsBackup(useEntryTransition = false)
            }
        }
    }
    addAction(R.string.update_later, filled = false) { dismissWithAnimation(dialog, container) {} }

    presentModalDialog(
        dialog, container,
        onExpanded = { if (lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) recordShown() },
        onBackDismiss = ::recordShown
    )
}

// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.plugin.ui

import android.app.Dialog
import android.graphics.Typeface
import android.text.InputFilter
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import com.Bilibili_Innocent_Lab.xposedmodule.R
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.container.BilpVerifyException
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.container.PluginInstallRejectedException
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.group.PluginGroupImportItem
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.group.PluginGroupImportPreview
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.group.PluginGroupImportReport
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.group.PluginGroupStore
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.state.PluginInstallRejectReason
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.state.PluginInstallUserDecision
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.state.PluginTrustOrigin
import com.Bilibili_Innocent_Lab.xposedmodule.ui.activity.AdaptiveWindowLayout
import com.Bilibili_Innocent_Lab.xposedmodule.ui.activity.BoundedModalContainer
import com.Bilibili_Innocent_Lab.xposedmodule.ui.activity.usableWindowSizePx
import com.Bilibili_Innocent_Lab.xposedmodule.ui.view.MaterialSwitch
import com.Bilibili_Innocent_Lab.xposedmodule.ui.widget.MaxHeightScrollView
import com.bilab.plugin.api.model.PluginQuarantineReason
import kotlin.math.roundToInt

/** Activity-owned, explicit review of the verified members of one .bilgroup. */
internal class PluginGroupInstallDialog(
    private val host: PluginModalHost,
    private val onClosed: () -> Unit
) {
    private val activity = host.activity
    private val dialog = Dialog(activity)
    private val density = activity.resources.displayMetrics.density
    private var closing = false
    private var committing = false
    private val blockedMembers = LinkedHashMap<String, Int>()
    private val memberDisplayNames = LinkedHashMap<String, String>()
    private val root = BoundedModalContainer(
        activity, AdaptiveWindowLayout.modalMaxWidthPx(activity.usableWindowSizePx().first, density)
    ).apply {
        id = R.id.plugin_group_review
        orientation = LinearLayout.VERTICAL
        setPadding(dp(18), dp(18), dp(18), dp(16))
        clipChildren = false
        clipToPadding = false
        background = host.skinModalBackground(host.monetColors.surface)
        elevation = if (host.isLiquidSkinEffective || host.isMaterialYouSkinEffective) 0f else dp(12).toFloat()
    }
    private val title = label(activity.getString(R.string.plugin_group_review_title), heading = true)
    private val body = column()
    private val actions = row()
    private val scroll = MaxHeightScrollView(activity, AdaptiveWindowLayout.modalScrollMaxHeightPx(
        activity.usableWindowSizePx().second, density, capDp = 480, windowFraction = 0.55f, minFloorDp = 120
    )).apply {
        clipToPadding = false
        overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
        addView(body, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
    }

    val active: Boolean get() = !closing && !activity.isFinishing && !activity.isDestroyed &&
        dialog.isShowing && host.currentActiveDialog() === dialog

    fun show(anchor: View? = null): Boolean {
        if (activity.isFinishing || activity.isDestroyed || host.currentActiveDialog() != null) return false
        root.alpha = 0f
        root.scaleX = 0.85f
        root.scaleY = 0.85f
        root.addView(title, matchWrap())
        root.addView(scroll, matchWrap(top = 10))
        root.addView(actions, matchWrap(top = 12))
        showProgress(R.string.plugin_group_review_reading)
        host.onActiveDialogChanged(dialog)
        host.presentModal(
            dialog = dialog,
            container = root,
            anchor = anchor,
            onDismissCleanup = {
                closing = true
                if (host.currentActiveDialog() === dialog) host.onActiveDialogChanged(null)
                onClosed()
            },
            onRequestDismiss = ::close
        )
        return dialog.isShowing
    }

    fun showReview(
        preview: PluginGroupImportPreview,
        onConfirm: (String, Map<String, PluginInstallUserDecision>) -> Unit
    ) {
        if (!active) return
        body.removeAllViews()
        actions.removeAllViews()
        blockedMembers.clear()
        memberDisplayNames.clear()
        for (item in preview.items) {
            blockedReason(item)?.let { blockedMembers[item.pluginId] = it }
            memberDisplayNames[item.pluginId] = item.preview?.displayName?.take(120) ?: item.pluginId
        }
        val name = EditText(activity).apply {
            hint = activity.getString(R.string.plugin_group_review_name)
            contentDescription = hint
            isSingleLine = true
            filters = arrayOf(InputFilter.LengthFilter(PluginGroupStore.MAX_NAME_LENGTH))
            setText(preview.groupName)
            setSelectAllOnFocus(false)
        }
        body.addView(name, matchWrap())
        body.addView(label(activity.getString(
            R.string.plugin_group_review_summary, preview.items.size, preview.items.size - blockedMembers.size
        )), matchWrap(top = 8))
        body.addView(label(activity.getString(R.string.plugin_group_review_disclosure)), matchWrap(top = 5))
        if (preview.items.any { it.preview?.existingVersionCode != null && it.pluginId !in blockedMembers }) {
            body.addView(label(activity.getString(R.string.plugin_group_review_existing)), matchWrap(top = 5))
        }

        val switches = LinkedHashMap<String, MaterialSwitch>()
        val bulkActions = row()
        body.addView(bulkActions, matchWrap(top = 8))
        preview.items.forEach { item ->
            val blocked = blockedMembers[item.pluginId]
            val displayName = memberDisplayNames.getValue(item.pluginId)
            val card = column().apply {
                val padding = dp(11)
                setPadding(padding, padding, padding, padding)
                background = host.skinCardBackground(host.monetColors.surfaceVariant, 15f)
                activity.enablePassiveElasticCard(this, 15f)
                addView(label(displayName, heading = true), matchWrap())
                val details = item.preview
                addView(label(if (details == null) activity.getString(
                    R.string.plugin_group_review_version_unknown, item.pluginId, item.versionCode
                ) else activity.getString(R.string.plugin_group_review_identity,
                    item.pluginId, details.versionName.take(64), details.versionCode)), matchWrap(top = 2))
                if (details != null) {
                    val trust = when (details.trustOrigin) {
                        PluginTrustOrigin.OFFICIAL_SIGNED, PluginTrustOrigin.OFFICIAL_BUILTIN -> R.string.plugin_group_review_trust_official
                        PluginTrustOrigin.EXTERNAL_SIGNED -> R.string.plugin_group_review_trust_external
                        PluginTrustOrigin.UNSIGNED_DECLARATIVE -> R.string.plugin_group_review_trust_declarative
                    }
                    addView(label(activity.getString(trust)), matchWrap(top = 3))
                    if (details.declaredPermissions.isEmpty()) {
                        addView(label(activity.getString(R.string.plugin_group_review_no_permissions)), matchWrap(top = 6))
                    } else {
                        addView(label(activity.getString(R.string.plugin_group_review_permissions), heading = true), matchWrap(top = 6))
                        details.declaredPermissions.sortedBy { it.ordinal }.forEach { permission ->
                            addView(label(PluginInstallPreviewDialog.permissionLabel(activity, permission)), matchWrap(top = 2))
                        }
                    }
                    if (details.conflictFeatureIds.isNotEmpty()) {
                        addView(label(activity.getString(R.string.plugin_group_review_conflicts,
                            details.conflictFeatureIds.sorted().joinToString(", "))), matchWrap(top = 6))
                    }
                }
                if (blocked == null) {
                    val actionLabel = activity.getString(R.string.plugin_group_review_enable_member)
                    val toggle = MaterialSwitch(activity, null).apply {
                        id = R.id.plugin_group_member_enabled
                        tag = item.pluginId
                        text = actionLabel
                        contentDescription = "$displayName · $actionLabel"
                        setSingleLine(false)
                        isChecked = false
                    }
                    switches[item.pluginId] = toggle
                    addView(toggle, matchWrap(top = 4))
                } else {
                    addView(label(activity.getString(R.string.plugin_group_review_blocked, activity.getString(blocked))),
                        matchWrap(top = 6))
                }
            }
            body.addView(card, matchWrap(top = 8))
        }
        if (switches.isEmpty()) {
            bulkActions.visibility = View.GONE
            body.addView(label(activity.getString(R.string.plugin_group_review_no_eligible)), matchWrap(top = 8))
        } else {
            bulkActions.addView(action(R.string.plugin_group_review_enable_all, id = R.id.plugin_group_enable_all) {
                switches.values.forEach { it.isChecked = true }
            }, weighted())
            bulkActions.addView(action(R.string.plugin_group_review_disable_all, id = R.id.plugin_group_disable_all) {
                switches.values.forEach { it.isChecked = false }
            }, weighted(gap = 8))
        }
        actions.addView(action(android.R.string.cancel, onClick = ::close), weighted())
        if (switches.isNotEmpty()) {
            actions.addView(action(R.string.plugin_group_review_install, filled = true, id = R.id.plugin_group_confirm_install) {
                if (!active || committing) return@action
                val groupName = runCatching { PluginGroupStore.normalizedName(name.text.toString()) }.getOrNull()
                if (groupName == null) {
                    name.error = activity.getString(R.string.plugin_group_review_invalid_name)
                    name.requestFocus()
                    return@action
                }
                val decisions = switches.mapValues { (_, control) ->
                    if (control.isChecked) PluginInstallUserDecision.INSTALL_AND_AUTHORIZE
                    else PluginInstallUserDecision.INSTALL_DISABLED
                }
                committing = true
                root.isEnabled = false
                showProgress(R.string.plugin_group_review_installing)
                onConfirm(groupName, decisions)
            }, weighted(gap = 8))
        }
        refresh()
    }

    fun showReport(report: PluginGroupImportReport, digestPublished: Boolean) {
        if (!active) return
        showMessage(R.string.plugin_group_import_result_title)
        report.group?.let { body.addView(label(activity.getString(R.string.plugin_group_import_result_saved, it.name)), matchWrap()) }
        if (report.groupFailure != null) {
            body.addView(label(activity.getString(R.string.plugin_group_import_result_group_failed)), matchWrap(top = 5))
        }
        for (item in report.items) {
            val outcome = item.outcome
            val failure = item.failure
            val reason = failure?.let(::failureLabel) ?: blockedMembers[item.pluginId]
            val status = when {
                outcome != null && failure != null -> activity.getString(R.string.plugin_group_import_result_partial,
                    activity.getString(checkNotNull(reason)))
                outcome != null -> activity.getString(if (outcome.enabledAfterAction) R.string.plugin_group_import_result_enabled
                    else R.string.plugin_group_import_result_disabled)
                failure != null -> activity.getString(R.string.plugin_group_import_result_failed,
                    activity.getString(checkNotNull(reason)))
                reason != null -> activity.getString(R.string.plugin_group_review_blocked, activity.getString(reason))
                else -> activity.getString(R.string.plugin_group_import_result_skipped)
            }
            body.addView(label(memberDisplayNames[item.pluginId] ?: item.pluginId, heading = true), matchWrap(top = 9))
            body.addView(label(status), matchWrap(top = 2))
        }
        if (report.items.any { it.outcome != null }) {
            body.addView(label(activity.getString(if (digestPublished) R.string.plugin_group_import_result_restart
                else R.string.plugin_group_import_result_sync_failed)), matchWrap(top = 10))
        }
        refresh()
    }

    fun showFailure(message: Int) {
        if (!active) return
        showMessage(R.string.plugin_group_review_title)
        body.addView(label(activity.getString(message)), matchWrap())
        refresh()
    }

    private fun showMessage(titleRes: Int) {
        committing = false
        root.isEnabled = true
        title.text = activity.getString(titleRes)
        body.removeAllViews()
        actions.removeAllViews()
        actions.addView(action(R.string.plugin_group_transfer_close, filled = true, onClick = ::close), weighted())
    }

    private fun showProgress(labelRes: Int) {
        body.removeAllViews()
        actions.removeAllViews()
        val status = row().apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(ProgressBar(activity), LinearLayout.LayoutParams(dp(24), dp(24)))
            addView(label(activity.getString(labelRes)), weighted(gap = 8))
        }
        body.addView(status, matchWrap())
        if (!committing) actions.addView(action(android.R.string.cancel, onClick = ::close), weighted())
        refresh()
    }

    private fun close() {
        if (!active || committing) return
        closing = true
        host.dismissModal(dialog, root)
    }

    private fun blockedReason(item: PluginGroupImportItem): Int? {
        val preview = item.preview
        if (preview == null) return item.failure?.let(::failureLabel) ?: R.string.plugin_group_review_blocked_generic
        if (preview.requiresIdentityMigration) return R.string.plugin_group_review_blocked_identity
        return preview.blockedReason?.let(::rejectionLabel)
    }

    private fun failureLabel(failure: Throwable): Int = when (failure) {
        is PluginInstallRejectedException -> rejectionLabel(failure.rejectReason)
        is BilpVerifyException -> when (failure.reason) {
            PluginQuarantineReason.HOST_VERSION_INCOMPATIBLE, PluginQuarantineReason.API_LEVEL_INCOMPATIBLE ->
                R.string.plugin_group_review_blocked_host
            PluginQuarantineReason.SIGNATURE_MISMATCH -> R.string.plugin_group_review_blocked_signature
            PluginQuarantineReason.PERMISSION_DENIED -> R.string.plugin_group_review_blocked_permission
            PluginQuarantineReason.ELF_ALIGNMENT_INVALID -> R.string.plugin_group_review_blocked_native
            else -> R.string.plugin_group_review_blocked_generic
        }
        else -> R.string.plugin_group_review_blocked_generic
    }

    private fun rejectionLabel(reason: PluginInstallRejectReason): Int = when (reason) {
        PluginInstallRejectReason.SIGNER_MISMATCH, PluginInstallRejectReason.TIER_MISMATCH -> R.string.plugin_group_review_blocked_identity
        PluginInstallRejectReason.REVOKED_PACKAGE, PluginInstallRejectReason.REVOKED_PLUGIN, PluginInstallRejectReason.REVOKED_SIGNER ->
            R.string.plugin_group_review_blocked_revoked
        PluginInstallRejectReason.BELOW_MIN_SAFE_VERSION, PluginInstallRejectReason.DOWNGRADE_REJECTED,
        PluginInstallRejectReason.SAME_VERSION_DIFFERENT_PACKAGE -> R.string.plugin_group_review_blocked_version
        else -> R.string.plugin_group_review_blocked_generic
    }

    private fun refresh() {
        scroll.scrollTo(0, 0)
        host.stylePreparedSkinControls(root)
        host.notifyPreparedSkinPositionChanged()
    }

    private fun label(value: String, heading: Boolean = false) = TextView(activity).apply {
        text = value
        textSize = if (heading) 16f else 13f
        setTextColor(activity.getColor(if (heading) R.color.colorTextGray else R.color.colorTextDark))
        if (heading) typeface = Typeface.DEFAULT_BOLD
    }

    private fun action(textRes: Int, filled: Boolean = false, id: Int = View.NO_ID, onClick: () -> Unit) = TextView(activity).apply {
        this.id = id
        text = activity.getString(textRes)
        textSize = 14f
        gravity = Gravity.CENTER
        minHeight = dp(48)
        setPadding(dp(8), dp(8), dp(8), dp(8))
        foreground = activity.skinSelfRippleBackground(20f)
        host.skinActionButton(this, filled)
        isClickable = true
        isFocusable = true
        setOnClickListener { onClick() }
    }

    private fun column() = LinearLayout(activity).apply {
        orientation = LinearLayout.VERTICAL
        clipChildren = false
        clipToPadding = false
    }
    private fun row() = LinearLayout(activity).apply {
        orientation = LinearLayout.HORIZONTAL
        clipChildren = false
        clipToPadding = false
    }
    private fun dp(value: Int): Int = (value * density).roundToInt()
    private fun matchWrap(top: Int = 0) = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(top) }
    private fun weighted(gap: Int = 0) = LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { marginStart = dp(gap) }
}

// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.Bilibili_Innocent_Lab.xposedmodule.ui.activity

import android.view.View
import android.widget.TextView
import com.Bilibili_Innocent_Lab.xposedmodule.R
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.sponsor.OFFICIAL_SPONSORBLOCK_PLUGIN_ID
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.state.MediaPluginStatusSnapshot
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.state.MediaPluginUiState

internal fun MainActivity.bindSponsorBlockPluginSummary(row: View, summaryView: TextView) {
    summaryView.text = getString(R.string.sponsorblock_plugin_checking)
    var latestSnapshot: MediaPluginStatusSnapshot? = null

    val binder = MediaPluginUiLifecycleBinder.bind(
        activity = this,
        anchor = summaryView,
        pluginId = OFFICIAL_SPONSORBLOCK_PLUGIN_ID,
        requireNativeAbi = false
    ) { snapshot ->
        latestSnapshot = snapshot
        summaryView.text = formatSponsorBlockPluginStatus(snapshot)
    }

    row.setOnClickListener { anchorView ->
        if (latestSnapshot?.isTransientError == true) {
            summaryView.text = getString(R.string.sponsorblock_plugin_checking)
            binder.refresh()
            return@setOnClickListener
        }
        openPluginQuickPanel(
            highlightPluginId = OFFICIAL_SPONSORBLOCK_PLUGIN_ID,
            anchor = anchorView,
            onDismissed = { binder.refresh() }
        )
    }
}

private fun MainActivity.formatSponsorBlockPluginStatus(snapshot: MediaPluginStatusSnapshot): String {
    if (snapshot.isTransientError) {
        return getString(R.string.player_plugin_status_check_failed, snapshot.inspectError ?: "UNKNOWN")
    }
    val versionSuffix = snapshot.versionName?.takeIf { it.isNotBlank() }?.let { " ($it)" }.orEmpty()
    return when (snapshot.state) {
        MediaPluginUiState.READY -> getString(R.string.sponsorblock_plugin_ready, versionSuffix)
        MediaPluginUiState.INSTALLED_RESTART_REQUIRED ->
            getString(R.string.sponsorblock_plugin_restart_required, versionSuffix)
        MediaPluginUiState.DISABLED -> getString(R.string.sponsorblock_plugin_disabled, versionSuffix)
        MediaPluginUiState.QUARANTINED ->
            getString(R.string.sponsorblock_plugin_quarantined, snapshot.quarantineReason?.name ?: "UNKNOWN")
        MediaPluginUiState.ABI_UNSUPPORTED,
        MediaPluginUiState.NOT_INSTALLED -> getString(R.string.sponsorblock_plugin_not_installed)
    }
}

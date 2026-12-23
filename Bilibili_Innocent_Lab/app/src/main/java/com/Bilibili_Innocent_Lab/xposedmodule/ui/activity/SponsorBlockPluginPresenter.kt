// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.ui.activity

import android.view.View
import android.widget.TextView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.Bilibili_Innocent_Lab.xposedmodule.R
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.sponsor.OFFICIAL_SPONSORBLOCK_PLUGIN_ID
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.state.MediaPluginStatusSnapshot
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.state.MediaPluginUiState
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.state.MediaPluginUiStatus

private val sponsorBlockPluginUiExecutor = ShutdownSafeExecutor("bil-sponsorblock-plugin-ui")

internal fun MainActivity.bindSponsorBlockPluginSummary(row: View, summaryView: TextView) {
    summaryView.text = getString(R.string.sponsorblock_plugin_checking)

    var observing = false
    var generation = 0L

    fun refreshStatus() {
        val token = generation
        sponsorBlockPluginUiExecutor.submit {
            MediaPluginUiStatus.inspectAsync(
                context = applicationContext,
                pluginId = OFFICIAL_SPONSORBLOCK_PLUGIN_ID,
                requireNativeAbi = false
            ) { snapshot ->
                runOnUiThread {
                    if (observing && token == generation && summaryView.isAttachedToWindow && !isDestroyed) {
                        summaryView.text = formatSponsorBlockPluginStatus(snapshot)
                    }
                }
            }
        }
    }

    row.setOnClickListener { anchorView ->
        openPluginQuickPanel(
            highlightPluginId = OFFICIAL_SPONSORBLOCK_PLUGIN_ID,
            anchor = anchorView,
            onDismissed = { refreshStatus() }
        )
    }

    fun start() {
        if (observing || !summaryView.isAttachedToWindow || !lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) return
        observing = true
        generation++
        refreshStatus()
    }

    fun stop() {
        observing = false
        generation++
    }

    val observer = LifecycleEventObserver { _, event ->
        if (event == Lifecycle.Event.ON_START) start()
        else if (event == Lifecycle.Event.ON_STOP || event == Lifecycle.Event.ON_DESTROY) stop()
    }
    summaryView.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
        override fun onViewAttachedToWindow(v: View) {
            lifecycle.addObserver(observer)
            start()
        }

        override fun onViewDetachedFromWindow(v: View) {
            stop()
            lifecycle.removeObserver(observer)
        }
    })
    if (summaryView.isAttachedToWindow) {
        lifecycle.addObserver(observer)
        start()
    }
}

private fun MainActivity.formatSponsorBlockPluginStatus(snapshot: MediaPluginStatusSnapshot): String {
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

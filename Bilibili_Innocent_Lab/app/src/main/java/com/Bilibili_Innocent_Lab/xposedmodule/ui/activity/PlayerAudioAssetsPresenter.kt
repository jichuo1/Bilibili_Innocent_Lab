// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.ui.activity

import android.app.Dialog
import android.content.ClipData
import android.content.ClipboardManager
import android.view.View
import android.widget.LinearLayout
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.Bilibili_Innocent_Lab.xposedmodule.R
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.audio.OFFICIAL_AUDIO_ORT_PLUGIN_ID
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.state.MediaPluginStatusSnapshot
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.state.MediaPluginUiState
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.state.MediaPluginUiStatus
import io.github.jichuo1.meguviz.android.extensions.toast

private val audioPluginUiExecutor = ShutdownSafeExecutor("bil-audio-plugin-ui")

internal fun MainActivity.addAudioAssetControls(
    body: LinearLayout,
    parentDialog: Dialog? = null,
    parentContainer: View? = null
) {
    val density = resources.displayMetrics.density
    fun gap(dp: Int) = LinearLayout.LayoutParams(-1, -2).apply { topMargin = (dp * density).toInt() }
    fun copyText(value: String) {
        val clipboard = getSystemService(ClipboardManager::class.java) ?: return
        clipboard.setPrimaryClip(ClipData.newPlainText(getString(R.string.player_audio_rescue), value))
        toast(getString(R.string.player_audio_assets_copied))
    }

    body.addView(createModalTip(getString(R.string.player_audio_assets_description)), gap(12))
    val status = createModalStatusCard().apply {
        text = getString(R.string.player_audio_plugin_checking)
    }
    body.addView(status, gap(8))

    fun action(resource: Int, filled: Boolean = false, onClick: () -> Unit) =
        createTermsActionButton(getString(resource), filled, onClick).also { body.addView(it, gap(8)) }

    var latestSnapshot: MediaPluginStatusSnapshot? = null
    var observing = false
    var generation = 0L

    fun refreshStatus() {
        val token = generation
        audioPluginUiExecutor.submit {
            MediaPluginUiStatus.inspectAsync(applicationContext, OFFICIAL_AUDIO_ORT_PLUGIN_ID) { snapshot ->
                runOnUiThread {
                    if (observing && token == generation && status.isAttachedToWindow && !isDestroyed) {
                        latestSnapshot = snapshot
                        status.text = formatAudioPluginStatus(snapshot)
                    }
                }
            }
        }
    }

    var openManagerButton: View? = null
    openManagerButton = action(R.string.player_audio_plugin_open_manager, filled = true) {
        val source = openManagerButton
        openPluginQuickPanel(
            highlightPluginId = OFFICIAL_AUDIO_ORT_PLUGIN_ID,
            morphAnchorBounds = source?.let(::modalAnchorBounds),
            coverBounds = if (parentDialog != null && parentContainer != null) {
                modalSurfaceBounds(parentDialog, parentContainer)
            } else {
                null
            },
            onDismissed = { refreshStatus() },
            recoilAnchor = source
        )
    }
    action(R.string.player_audio_plugin_refresh) {
        refreshStatus()
    }
    action(R.string.player_audio_assets_diagnostics) {
        val s = latestSnapshot
        val summary = if (s == null) {
            "plugin=$OFFICIAL_AUDIO_ORT_PLUGIN_ID state=uninspected"
        } else {
            "plugin=${s.pluginId} state=${s.state} version=${s.versionName ?: "-"} abi=${s.runtimeAbi ?: "-"} reason=${s.quarantineReason ?: "-"}"
        }
        copyText(summary)
    }

    fun start() {
        if (observing || !status.isAttachedToWindow || !lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) return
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
    status.addOnAttachStateChangeListener(object : android.view.View.OnAttachStateChangeListener {
        override fun onViewAttachedToWindow(v: android.view.View) {
            lifecycle.addObserver(observer)
            start()
        }

        override fun onViewDetachedFromWindow(v: android.view.View) {
            stop()
            lifecycle.removeObserver(observer)
        }
    })
}

private fun MainActivity.formatAudioPluginStatus(snapshot: MediaPluginStatusSnapshot): String {
    val versionSuffix = snapshot.versionName?.takeIf { it.isNotBlank() }?.let { " ($it)" }.orEmpty()
    return when (snapshot.state) {
        MediaPluginUiState.READY -> getString(R.string.player_audio_plugin_ready, versionSuffix)
        MediaPluginUiState.INSTALLED_RESTART_REQUIRED ->
            getString(R.string.player_audio_plugin_restart_required, versionSuffix)
        MediaPluginUiState.DISABLED -> getString(R.string.player_audio_plugin_disabled, versionSuffix)
        MediaPluginUiState.ABI_UNSUPPORTED ->
            getString(R.string.player_audio_plugin_abi_unsupported, snapshot.runtimeAbi ?: "unknown")
        MediaPluginUiState.QUARANTINED ->
            getString(R.string.player_audio_plugin_quarantined, snapshot.quarantineReason?.name ?: "UNKNOWN")
        MediaPluginUiState.NOT_INSTALLED -> getString(R.string.player_audio_plugin_not_installed)
    }
}

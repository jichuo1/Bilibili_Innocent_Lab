// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.Bilibili_Innocent_Lab.xposedmodule.ui.activity

import android.content.SharedPreferences
import android.view.View
import android.widget.LinearLayout as NativeLinearLayout
import android.widget.TextView as NativeTextView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.Bilibili_Innocent_Lab.xposedmodule.R
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.FeaturePreferences
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.visual.OFFICIAL_VISUAL_SR_CLS_PLUGIN_ID
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.visual.VisualSrMode
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.visual.VisualSrQualityTier
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.state.MediaPluginStatusSnapshot
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.state.MediaPluginUiState
import com.Bilibili_Innocent_Lab.xposedmodule.settings.ModuleUiSettings
import com.Bilibili_Innocent_Lab.xposedmodule.settings.backup.SettingsCatalog
import com.Bilibili_Innocent_Lab.xposedmodule.settings.prefs
import com.Bilibili_Innocent_Lab.xposedmodule.ui.meguviz.LinearSettingsScope
import io.github.jichuo1.meguviz.android.extensions.textColor
import io.github.jichuo1.meguviz.android.extensions.updatePadding
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 播放页「画质增强」设置区：收敛为 1 开关 + 2 选项（画质偏好、增强策略）+ 自动场景识别插件状态行，
 * 并按生命周期同步外部 SharedPreferences 变更与插件状态，避免备份恢复后摘要陈旧。
 */
internal fun MainActivity.playerSuperResolutionSettingsRows(
    performer: LinearSettingsScope,
    uiSettings: ModuleUiSettings
) {
    with(performer) {
        textView(
            key = "PlayerSuperResolutionPresenter:title",
            lparams = params(widthMatchParent = true) {
                topMargin = AdvancedSubsectionStyle.TOP_MARGIN_DP.dp
                bottomMargin = AdvancedSubsectionStyle.BOTTOM_MARGIN_DP.dp
            }
        ) {
            text = stringResource(R.string.player_visual_super_resolution_title)
            applyAdvancedSubsectionStyle()
        }

        val enabledKey = FeaturePreferences.PLAYER_SUPER_RESOLUTION
        materialSwitch(
            key = "PlayerSuperResolutionPresenter:enabled",
            lparams = params(widthMatchParent = true) {
                topMargin = 12.dp
                bottomMargin = 5.dp
            }
        ) {
            bindFavoriteSwitch(this, enabledKey)
            bindSettingDestination(this, enabledKey)
            text = stringResource(R.string.player_super_resolution)
            isAllCaps = false
            textColor = colorResource(R.color.colorTextGray)
            textSize = 15f
            isChecked = uiSettings.bool(enabledKey)
            setOnCheckedChangeListener { button, checked -> applyModeledToggle(enabledKey, checked, button) }
        }

        val qualityKey = FeaturePreferences.PLAYER_SUPER_RESOLUTION_QUALITY
        var currentQuality = VisualSrQualityTier.fromWire(uiSettings.string(qualityKey))
        var qualitySummary: NativeTextView? = null
        fun qualityLabel(tier: VisualSrQualityTier): String = when (tier) {
            VisualSrQualityTier.BALANCED -> getString(R.string.player_super_resolution_quality_balanced)
            VisualSrQualityTier.QUALITY -> getString(R.string.player_super_resolution_quality_high)
        }
        fun refreshQualitySummary() {
            qualitySummary?.text = getString(R.string.player_super_resolution_quality_summary, qualityLabel(currentQuality))
        }

        linearLayout(
            key = "PlayerSuperResolutionPresenter:quality",
            lparams = params(widthMatchParent = true) { topMargin = 8.dp },
            init = {
                orientation = NativeLinearLayout.VERTICAL
                background = selfRippleBackground(10f)
                updatePadding(horizontal = 0.dp, vertical = 9.dp)
                isClickable = true
                isFocusable = true
                bindSettingDestination(this, qualityKey)
                bindSettingDependency(this, SettingsCatalog.ID_PLAYER_SUPER_RESOLUTION_QUALITY)
                setOnClickListener { anchor ->
                    if (!isEnabled) return@setOnClickListener
                    showSuperResolutionQualityDialog(currentQuality, anchor) { saved ->
                        currentQuality = saved
                        refreshQualitySummary()
                    }
                }
            }
        ) {
            textView(key = "PlayerSuperResolutionPresenter:qualityTitle", lparams = params(widthMatchParent = true)) {
                text = stringResource(R.string.player_super_resolution_quality)
                textColor = colorResource(R.color.colorTextGray)
                textSize = 15f
            }
            textView(
                key = "PlayerSuperResolutionPresenter:qualitySummary",
                lparams = params(widthMatchParent = true) { topMargin = 5.dp }
            ) {
                alpha = 0.6f
                textColor = colorResource(R.color.colorTextDark)
                textSize = 12f
                setLineSpacing(3.dp.toFloat(), 1f)
                qualitySummary = this
                refreshQualitySummary()
            }
        }

        val modeKey = FeaturePreferences.PLAYER_SUPER_RESOLUTION_MODE
        var currentMode = VisualSrMode.fromWire(uiSettings.string(modeKey))
        var modeSummary: NativeTextView? = null
        var latestPluginSnapshot: MediaPluginStatusSnapshot? = null
        var pluginBinder: MediaPluginUiLifecycleHandle? = null
        fun modeLabel(mode: VisualSrMode): String = when (mode) {
            VisualSrMode.AUTO -> getString(R.string.player_super_resolution_mode_auto)
            VisualSrMode.ANIME -> getString(R.string.player_super_resolution_mode_anime)
            VisualSrMode.LIVE -> getString(R.string.player_super_resolution_mode_live)
        }
        fun refreshModeSummary() {
            val fallbackSnapshot = latestPluginSnapshot?.takeIf {
                currentMode == VisualSrMode.AUTO && !it.isTransientError && !it.allowsFeatureSelection
            }
            modeSummary?.text = if (fallbackSnapshot != null) {
                getString(
                    R.string.player_super_resolution_mode_auto_fallback_summary,
                    formatVisualSrClsAutoFallbackReason(fallbackSnapshot)
                )
            } else {
                getString(R.string.player_super_resolution_mode_summary, modeLabel(currentMode))
            }
        }

        linearLayout(
            key = "PlayerSuperResolutionPresenter:mode",
            lparams = params(widthMatchParent = true) { topMargin = 8.dp },
            init = {
                orientation = NativeLinearLayout.VERTICAL
                background = selfRippleBackground(10f)
                updatePadding(horizontal = 0.dp, vertical = 9.dp)
                isClickable = true
                isFocusable = true
                bindSettingDestination(this, modeKey)
                bindSettingDependency(this, SettingsCatalog.ID_PLAYER_SUPER_RESOLUTION_MODE)
                setOnClickListener { anchor ->
                    if (!isEnabled) return@setOnClickListener
                    showSuperResolutionModeDialog(
                        current = currentMode,
                        anchor = anchor,
                        pluginSnapshot = latestPluginSnapshot,
                        onRequestPluginManager = {
                            openPluginQuickPanel(
                                highlightPluginId = OFFICIAL_VISUAL_SR_CLS_PLUGIN_ID,
                                anchor = anchor,
                                onDismissed = { pluginBinder?.refresh() }
                            )
                        }
                    ) { saved ->
                        currentMode = saved
                        refreshModeSummary()
                    }
                }
            }
        ) {
            textView(key = "PlayerSuperResolutionPresenter:modeTitle", lparams = params(widthMatchParent = true)) {
                text = stringResource(R.string.player_super_resolution_mode)
                textColor = colorResource(R.color.colorTextGray)
                textSize = 15f
            }
            textView(
                key = "PlayerSuperResolutionPresenter:modeSummary",
                lparams = params(widthMatchParent = true) { topMargin = 5.dp }
            ) {
                alpha = 0.6f
                textColor = colorResource(R.color.colorTextDark)
                textSize = 12f
                setLineSpacing(3.dp.toFloat(), 1f)
                modeSummary = this
                refreshModeSummary()
            }
        }

        var pluginRow: View? = null
        linearLayout(
            key = "PlayerSuperResolutionPresenter:plugin",
            lparams = params(widthMatchParent = true) { topMargin = 8.dp },
            init = {
                orientation = NativeLinearLayout.VERTICAL
                background = selfRippleBackground(10f)
                updatePadding(horizontal = 0.dp, vertical = 9.dp)
                isClickable = true
                isFocusable = true
                pluginRow = this
            }
        ) {
            textView(
                key = "PlayerSuperResolutionPresenter:pluginTitle",
                lparams = params(widthMatchParent = true)
            ) {
                text = stringResource(R.string.player_super_resolution_plugin_title)
                textColor = colorResource(R.color.colorTextGray)
                textSize = 15f
            }
            textView(
                key = "PlayerSuperResolutionPresenter:pluginSummary",
                lparams = params(widthMatchParent = true) { topMargin = 5.dp }
            ) {
                alpha = 0.6f
                textColor = colorResource(R.color.colorTextDark)
                textSize = 12f
                setLineSpacing(3.dp.toFloat(), 1f)
                pluginRow?.let { row ->
                    pluginBinder = bindVisualSrClsPluginSummary(row, this) { snapshot ->
                        latestPluginSnapshot = snapshot
                        refreshModeSummary()
                    }
                }
            }
        }

        textView(
            key = "PlayerSuperResolutionPresenter:tip",
            lparams = params(widthMatchParent = true) { topMargin = 8.dp }
        ) {
            alpha = 0.6f
            setLineSpacing(3.dp.toFloat(), 1f)
            text = stringResource(R.string.player_super_resolution_tip)
            textColor = colorResource(R.color.colorTextDark)
            textSize = 12f
            bindVisualPickerPreferenceSync(
                anchorView = this,
                observedKeys = setOf(qualityKey, modeKey)
            ) { source ->
                currentQuality = VisualSrQualityTier.fromWire(
                    source.getString(qualityKey, VisualSrQualityTier.DEFAULT_WIRE_VALUE)
                )
                currentMode = VisualSrMode.fromWire(
                    source.getString(modeKey, VisualSrMode.DEFAULT_WIRE_VALUE)
                )
                refreshQualitySummary()
                refreshModeSummary()
            }
        }
    }
}

/**
 * 为视觉增强设置行（超分辨率、自动 HDR）统一绑定生命周期感知的偏好监听，
 * 备份恢复或外部偏好写入后自动刷新摘要，离开窗口或停止生命周期时立即注销以防泄漏。
 */
internal fun MainActivity.bindVisualPickerPreferenceSync(
    anchorView: View,
    observedKeys: Set<String>,
    syncFromPrefs: (SharedPreferences) -> Unit
) {
    val attached = AtomicBoolean(false)
    var observedPrefs: SharedPreferences? = null
    val prefListener = SharedPreferences.OnSharedPreferenceChangeListener { source, changedKey ->
        if (changedKey == null || changedKey in observedKeys) {
            runOnUiThread {
                if (attached.get() && !isDestroyed) {
                    syncFromPrefs(source)
                }
            }
        }
    }

    fun stopObserving() {
        observedPrefs?.unregisterOnSharedPreferenceChangeListener(prefListener)
        observedPrefs = null
        attached.set(false)
    }

    fun startObserving() {
        if (attached.get() || !anchorView.isAttachedToWindow ||
            !lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
        ) {
            return
        }
        if (!attached.compareAndSet(false, true)) return
        runCatching { prefs() }.getOrNull()?.let { currentPrefs ->
            observedPrefs = currentPrefs
            currentPrefs.registerOnSharedPreferenceChangeListener(prefListener)
            syncFromPrefs(currentPrefs)
        } ?: run {
            attached.set(false)
        }
    }

    val lifecycleObserver = LifecycleEventObserver { _, event ->
        when (event) {
            Lifecycle.Event.ON_START -> startObserving()
            Lifecycle.Event.ON_STOP, Lifecycle.Event.ON_DESTROY -> stopObserving()
            else -> Unit
        }
    }

    if (anchorView.isAttachedToWindow) {
        lifecycle.addObserver(lifecycleObserver)
        startObserving()
    }
    anchorView.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
        override fun onViewAttachedToWindow(view: View) {
            lifecycle.addObserver(lifecycleObserver)
            startObserving()
        }

        override fun onViewDetachedFromWindow(view: View) {
            stopObserving()
            lifecycle.removeObserver(lifecycleObserver)
        }
    })
}

private fun MainActivity.bindVisualSrClsPluginSummary(
    row: View,
    summaryView: NativeTextView,
    onSnapshot: (MediaPluginStatusSnapshot) -> Unit
): MediaPluginUiLifecycleHandle {
    summaryView.text = getString(R.string.player_super_resolution_plugin_checking)
    var latestSnapshot: MediaPluginStatusSnapshot? = null

    val binder = MediaPluginUiLifecycleBinder.bind(
        activity = this,
        anchor = summaryView,
        pluginId = OFFICIAL_VISUAL_SR_CLS_PLUGIN_ID,
        requireNativeAbi = true
    ) { snapshot ->
        latestSnapshot = snapshot
        summaryView.text = formatVisualSrClsPluginStatus(snapshot)
        onSnapshot(snapshot)
    }

    row.setOnClickListener { anchorView ->
        if (latestSnapshot?.isTransientError == true) {
            summaryView.text = getString(R.string.player_super_resolution_plugin_checking)
            binder.refresh()
            return@setOnClickListener
        }
        openPluginQuickPanel(
            highlightPluginId = OFFICIAL_VISUAL_SR_CLS_PLUGIN_ID,
            anchor = anchorView,
            onDismissed = { binder.refresh() }
        )
    }

    return binder
}

private fun MainActivity.formatVisualSrClsAutoFallbackReason(snapshot: MediaPluginStatusSnapshot): String =
    when (snapshot.state) {
        MediaPluginUiState.DISABLED -> getString(R.string.player_plugin_reason_disabled)
        MediaPluginUiState.ABI_UNSUPPORTED -> getString(
            R.string.player_plugin_reason_abi_unsupported,
            snapshot.runtimeAbi ?: "unknown"
        )
        MediaPluginUiState.QUARANTINED -> getString(
            R.string.player_plugin_reason_quarantined,
            snapshot.quarantineReason?.name ?: "UNKNOWN"
        )
        MediaPluginUiState.NOT_INSTALLED,
        MediaPluginUiState.READY,
        MediaPluginUiState.INSTALLED_RESTART_REQUIRED -> getString(R.string.player_plugin_reason_not_installed)
    }

private fun MainActivity.formatVisualSrClsPluginStatus(snapshot: MediaPluginStatusSnapshot): String {
    val error = snapshot.inspectError
    if (error != null) {
        return getString(R.string.player_plugin_status_check_failed, error)
    }
    val versionSuffix = snapshot.versionName?.takeIf { it.isNotBlank() }?.let { " ($it)" }.orEmpty()
    return when (snapshot.state) {
        MediaPluginUiState.READY -> getString(R.string.player_super_resolution_plugin_ready, versionSuffix)
        MediaPluginUiState.INSTALLED_RESTART_REQUIRED ->
            getString(R.string.player_super_resolution_plugin_update_required, versionSuffix)
        MediaPluginUiState.DISABLED -> getString(R.string.player_super_resolution_plugin_disabled, versionSuffix)
        MediaPluginUiState.ABI_UNSUPPORTED ->
            getString(R.string.player_super_resolution_plugin_abi_mismatch, snapshot.runtimeAbi ?: "unknown")
        MediaPluginUiState.QUARANTINED ->
            getString(R.string.player_super_resolution_plugin_failed, snapshot.quarantineReason?.name ?: "UNKNOWN")
        MediaPluginUiState.NOT_INSTALLED -> getString(R.string.player_super_resolution_plugin_not_installed)
    }
}

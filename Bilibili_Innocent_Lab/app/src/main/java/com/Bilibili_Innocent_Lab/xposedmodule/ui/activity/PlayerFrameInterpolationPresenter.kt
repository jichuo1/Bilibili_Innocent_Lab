// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.ui.activity

import com.Bilibili_Innocent_Lab.xposedmodule.ui.meguviz.LinearSettingsScope

import android.content.SharedPreferences
import android.view.View
import android.widget.LinearLayout as NativeLinearLayout
import android.widget.TextView as NativeTextView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.Bilibili_Innocent_Lab.xposedmodule.R
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.FeaturePreferences
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.interpolation.FrameGpuCapabilities
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.interpolation.FrameGpuCapabilityProbe
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.interpolation.FrameInterpolationEntryGate
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.interpolation.FrameInterpolationMode
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.interpolation.FrameRateTarget
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.interpolation.OFFICIAL_RIFE_PLUGIN_ID
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.state.MediaPluginStatusSnapshot
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.state.MediaPluginUiState
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.state.MediaPluginUiStatus
import com.Bilibili_Innocent_Lab.xposedmodule.settings.ModuleUiSettings
import com.Bilibili_Innocent_Lab.xposedmodule.settings.prefs
import com.Bilibili_Innocent_Lab.xposedmodule.settings.remote.ModernFrameworkStatusListener
import com.Bilibili_Innocent_Lab.xposedmodule.settings.remote.RemoteHookConfigStore
import io.github.jichuo1.meguviz.android.extensions.textColor
import io.github.jichuo1.meguviz.android.extensions.toast
import io.github.jichuo1.meguviz.android.extensions.updatePadding
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

private val framePluginUiExecutor = ShutdownSafeExecutor("bil-frame-plugin-ui")

/**
 * 播放页「视频插帧」：QCOM 与 RIFE 均由独立官方 `.bilp v2` 插件 (`com.bilab.plugin.frame.rife`) 提供，
 * 设置页展示插件状态、设备 GPU/QCOM 探测能力，并一键跳转插件管理导入或切换。
 */
internal fun MainActivity.playerFrameInterpolationSettingsRows(
    performer: LinearSettingsScope,
    uiSettings: ModuleUiSettings
) {
    if (!FrameInterpolationEntryGate.entryOpen()) return
    with(performer) {
        textView(
            key = "PlayerFrameInterpolationPresenter:39",
            lparams = params(widthMatchParent = true) {
                topMargin = AdvancedSubsectionStyle.TOP_MARGIN_DP.dp
                bottomMargin = AdvancedSubsectionStyle.BOTTOM_MARGIN_DP.dp
            }
        ) {
            text = stringResource(R.string.player_frame_interpolation_title)
            applyAdvancedSubsectionStyle()
        }
        val key = FeaturePreferences.PLAYER_FRAME_INTERPOLATION
        materialSwitch(
            key = "PlayerFrameInterpolationPresenter:49",
            lparams = params(widthMatchParent = true) {
                topMargin = 12.dp
                bottomMargin = 5.dp
            }
        ) {
            bindFavoriteSwitch(this, key)
            bindSettingDestination(this, key)
            text = stringResource(R.string.player_frame_interpolation)
            isAllCaps = false
            textColor = colorResource(R.color.colorTextGray)
            textSize = 15f
            isChecked = uiSettings.bool(key)
            setOnCheckedChangeListener { button, checked -> applyModeledToggle(key, checked, button) }
        }
        val maxFpsKey = FeaturePreferences.PLAYER_FRAME_INTERPOLATION_MAX_FPS
        var maxFps = uiSettings.int(maxFpsKey).takeIf { it in FrameRateTarget.CEILINGS } ?: 60
        var maxFpsSummary: NativeTextView? = null
        fun refreshMaxFps() {
            maxFpsSummary?.text = getString(R.string.player_frame_max_fps_current, maxFps)
        }
        linearLayout(
            key = "PlayerFrameInterpolationPresenter:72",
            lparams = params(widthMatchParent = true) { topMargin = 8.dp },
            init = {
                orientation = NativeLinearLayout.VERTICAL
                background = selfRippleBackground(10f)
                updatePadding(horizontal = 0.dp, vertical = 9.dp)
                isClickable = true
                isFocusable = true
                bindSettingDestination(this, maxFpsKey)
                setOnClickListener { anchor ->
                    if (!isEnabled) return@setOnClickListener
                    showFrameInterpolationMaxFpsDialog(maxFps, anchor) { value ->
                        maxFps = value
                        refreshMaxFps()
                    }
                }
            }
        ) {
            textView(key = "PlayerFrameInterpolationPresenter:86", lparams = params(widthMatchParent = true)) {
                text = stringResource(R.string.player_frame_max_fps)
                textColor = colorResource(R.color.colorTextGray)
                textSize = 15f
            }
            textView(
                key = "PlayerFrameInterpolationPresenter:91",
                lparams = params(widthMatchParent = true) { topMargin = 5.dp }
            ) {
                alpha = 0.6f
                textColor = colorResource(R.color.colorTextDark)
                textSize = 12f
                setLineSpacing(6f, 1f)
                maxFpsSummary = this
                refreshMaxFps()
            }
        }
        val thermalKey = FeaturePreferences.PLAYER_FRAME_INTERPOLATION_DISABLE_THERMAL_CONTROL
        materialSwitch(
            key = "PlayerFrameInterpolationPresenter:101",
            lparams = params(widthMatchParent = true) { topMargin = 8.dp; bottomMargin = 2.dp }
        ) {
            bindFavoriteSwitch(this, thermalKey)
            bindSettingDestination(this, thermalKey)
            text = stringResource(R.string.player_frame_disable_thermal_control)
            isAllCaps = false
            textColor = colorResource(R.color.colorTextGray)
            textSize = 15f
            isChecked = uiSettings.bool(thermalKey)
            setOnCheckedChangeListener { button, checked -> applyModeledToggle(thermalKey, checked, button) }
        }
        textView(key = "PlayerFrameInterpolationPresenter:132", lparams = params(widthMatchParent = true)) {
            alpha = 0.6f
            setLineSpacing(6f, 1f)
            text = stringResource(R.string.player_frame_disable_thermal_control_summary)
            textColor = colorResource(R.color.colorTextDark)
            textSize = 12f
        }
        val statusKey = FeaturePreferences.PLAYER_FRAME_INTERPOLATION_STATUS_TOAST
        materialSwitch(
            key = "PlayerFrameInterpolationPresenter:140",
            lparams = params(widthMatchParent = true) {
                topMargin = 8.dp
                bottomMargin = 2.dp
            }
        ) {
            bindFavoriteSwitch(this, statusKey)
            bindSettingDestination(this, statusKey)
            text = stringResource(R.string.player_frame_status_toast)
            isAllCaps = false
            textColor = colorResource(R.color.colorTextGray)
            textSize = 15f
            isChecked = uiSettings.bool(statusKey)
            setOnCheckedChangeListener { button, checked -> applyModeledToggle(statusKey, checked, button) }
        }
        textView(key = "PlayerFrameInterpolationPresenter:159", lparams = params(widthMatchParent = true)) {
            alpha = 0.6f
            setLineSpacing(6f, 1f)
            text = stringResource(R.string.player_frame_status_toast_summary)
            textColor = colorResource(R.color.colorTextDark)
            textSize = 12f
        }
        val forceModeKey = FeaturePreferences.PLAYER_FRAME_INTERPOLATION_FORCE_MODE
        var forceModeEnabled = uiSettings.bool(forceModeKey)
        materialSwitch(
            key = "PlayerFrameInterpolationPresenter:forceMode",
            lparams = params(widthMatchParent = true) { topMargin = 8.dp; bottomMargin = 2.dp }
        ) {
            bindFavoriteSwitch(this, forceModeKey)
            bindSettingDestination(this, forceModeKey)
            text = stringResource(R.string.player_frame_force_mode)
            isAllCaps = false
            textColor = colorResource(R.color.colorTextGray)
            textSize = 15f
            isChecked = forceModeEnabled
            setOnCheckedChangeListener { button, checked ->
                applyModeledToggle(forceModeKey, checked, button)
            }
        }
        textView(key = "PlayerFrameInterpolationPresenter:forceModeSummary", lparams = params(widthMatchParent = true)) {
            alpha = 0.6f
            setLineSpacing(6f, 1f)
            text = stringResource(R.string.player_frame_force_mode_summary)
            textColor = colorResource(R.color.colorTextDark)
            textSize = 12f
        }

        val modeKey = FeaturePreferences.PLAYER_FRAME_INTERPOLATION_MODE
        var configuredMode = uiSettings.string(modeKey)
        var gpuCapabilities: FrameGpuCapabilities? = FrameGpuCapabilityProbe.cached()
        var gpuProbeFinished = gpuCapabilities != null
        var latestPluginSnapshot: MediaPluginStatusSnapshot? = null
        var modeSummary: NativeTextView? = null
        var summary: NativeTextView? = null
        var refreshPluginAndCapabilitiesAction: (() -> Unit)? = null

        fun isPluginReadyState(state: MediaPluginUiState?): Boolean =
            state == MediaPluginUiState.READY || state == MediaPluginUiState.INSTALLED_RESTART_REQUIRED

        fun openPluginManagerAction(anchor: View? = null) {
            openPluginQuickPanel(
                highlightPluginId = OFFICIAL_RIFE_PLUGIN_ID,
                anchor = anchor,
                onDismissed = { refreshPluginAndCapabilitiesAction?.invoke() }
            )
        }

        fun refreshModeSummary() {
            val view = modeSummary ?: return
            if (!gpuProbeFinished) {
                view.text = getString(R.string.player_frame_mode_checking)
                return
            }
            val pluginState = latestPluginSnapshot?.state
            val caps = gpuCapabilities
            if (caps == null) {
                view.text = if (!isPluginReadyState(pluginState)) {
                    getString(R.string.player_frame_mode_plugin_required_summary)
                } else {
                    getString(R.string.player_frame_mode_unavailable_summary)
                }
                return
            }
            val candidates = FrameInterpolationMode.supportedCandidates(caps)
            if (candidates.isEmpty()) {
                view.text = getString(R.string.player_frame_mode_unavailable_summary)
                return
            }
            val archLabel = frameInterpolationArchitectureLabel(caps)
            val candidateNames = candidates.joinToString(" / ") { mode ->
                getString(
                    when (mode) {
                        FrameInterpolationMode.QCOM -> R.string.player_frame_mode_short_qcom
                        FrameInterpolationMode.RIFE -> R.string.player_frame_mode_short_rife
                    }
                )
            }
            val effective = FrameInterpolationMode.resolveCandidate(configuredMode, candidates)
            val base = if (!forceModeEnabled) {
                getString(R.string.player_frame_mode_auto_summary, archLabel, candidateNames)
            } else {
                val selectedLabel = when (effective) {
                    FrameInterpolationMode.QCOM -> getString(R.string.player_frame_mode_qcom_title)
                    FrameInterpolationMode.RIFE -> getString(R.string.player_frame_mode_rife_title)
                    null -> getString(R.string.player_frame_mode_short_none)
                }
                val features = when (effective) {
                    FrameInterpolationMode.QCOM -> frameInterpolationQcomFeatures(caps)
                    FrameInterpolationMode.RIFE -> frameInterpolationRifeFeatures(caps)
                    null -> archLabel
                }
                getString(R.string.player_frame_mode_forced_summary, selectedLabel, features)
            }
            val needPluginSuffix = pluginState != null && !isPluginReadyState(pluginState)
            view.text = if (needPluginSuffix) "$base\n${getString(R.string.player_frame_mode_need_model_suffix)}" else base
        }

        fun formatFramePluginStatus(snapshot: MediaPluginStatusSnapshot): String {
            val versionSuffix = snapshot.versionName?.takeIf { it.isNotBlank() }?.let { " ($it)" }.orEmpty()
            return when (snapshot.state) {
                MediaPluginUiState.READY -> getString(R.string.player_frame_plugin_ready, versionSuffix)
                MediaPluginUiState.INSTALLED_RESTART_REQUIRED ->
                    getString(R.string.player_frame_plugin_restart_required, versionSuffix)
                MediaPluginUiState.DISABLED -> getString(R.string.player_frame_plugin_disabled, versionSuffix)
                MediaPluginUiState.ABI_UNSUPPORTED ->
                    getString(R.string.player_frame_plugin_abi_unsupported, snapshot.runtimeAbi ?: "unknown")
                MediaPluginUiState.QUARANTINED ->
                    getString(R.string.player_frame_plugin_quarantined, snapshot.quarantineReason?.name ?: "UNKNOWN")
                MediaPluginUiState.NOT_INSTALLED -> getString(R.string.player_frame_plugin_not_installed)
            }
        }

        linearLayout(
            key = "PlayerFrameInterpolationPresenter:mode",
            lparams = params(widthMatchParent = true) { topMargin = 8.dp },
            init = {
                orientation = NativeLinearLayout.VERTICAL
                background = selfRippleBackground(10f)
                updatePadding(horizontal = 0.dp, vertical = 9.dp)
                isClickable = true
                isFocusable = true
                bindSettingDestination(this, modeKey)
                bindSettingDependency(this, "player.frame_interpolation.mode")
                setOnClickListener { anchor ->
                    if (!isEnabled) return@setOnClickListener
                    if (!gpuProbeFinished) {
                        toast(getString(R.string.player_frame_mode_checking))
                        return@setOnClickListener
                    }
                    val caps = gpuCapabilities
                    if (caps == null) {
                        openPluginManagerAction(anchor)
                        return@setOnClickListener
                    }
                    showFrameInterpolationModeDialog(
                        currentMode = configuredMode,
                        capabilities = caps,
                        modelReady = isPluginReadyState(latestPluginSnapshot?.state),
                        anchor = anchor,
                        onSaved = { value ->
                            configuredMode = value
                            refreshModeSummary()
                        },
                        onRequestDownloadModel = { openPluginManagerAction(anchor) }
                    )
                }
            }
        ) {
            textView(key = "PlayerFrameInterpolationPresenter:modeTitle", lparams = params(widthMatchParent = true)) {
                text = stringResource(R.string.player_frame_mode)
                textColor = colorResource(R.color.colorTextGray)
                textSize = 15f
            }
            textView(
                key = "PlayerFrameInterpolationPresenter:modeSummary",
                lparams = params(widthMatchParent = true) { topMargin = 5.dp }
            ) {
                alpha = 0.6f
                textColor = colorResource(R.color.colorTextDark)
                textSize = 12f
                setLineSpacing(6f, 1f)
                modeSummary = this
                refreshModeSummary()
            }
        }

        val attached = AtomicBoolean(false)
        val generation = AtomicLong(0L)
        val probeDispatched = AtomicBoolean(false)

        fun refreshStatusAndCapabilities() {
            if (!probeDispatched.compareAndSet(false, true)) return
            val token = generation.get()
            framePluginUiExecutor.submit {
                try {
                    MediaPluginUiStatus.inspectAsync(applicationContext, OFFICIAL_RIFE_PLUGIN_ID) { pluginSnapshot ->
                        framePluginUiExecutor.submit {
                            try {
                                if (isPluginReadyState(pluginSnapshot.state)) {
                                    val bound = MediaPluginUiStatus.ensureLocalFramePluginBoundForProbe(applicationContext)
                                    if (bound) FrameGpuCapabilityProbe.resetCache()
                                }
                                val probed = if (isPluginReadyState(pluginSnapshot.state)) {
                                    runCatching { FrameGpuCapabilityProbe.probe() }.getOrNull()
                                } else {
                                    null
                                }
                                runOnUiThread {
                                    if (token == generation.get()) {
                                        probeDispatched.set(false)
                                        if (attached.get() && !isDestroyed) {
                                            latestPluginSnapshot = pluginSnapshot
                                            gpuCapabilities = probed
                                            gpuProbeFinished = true
                                            summary?.text = formatFramePluginStatus(pluginSnapshot)
                                            refreshModeSummary()
                                        }
                                    }
                                }
                            } catch (t: Throwable) {
                                runOnUiThread {
                                    if (token == generation.get()) probeDispatched.set(false)
                                }
                                throw t
                            }
                        }
                    }
                } catch (t: Throwable) {
                    runOnUiThread {
                        if (token == generation.get()) probeDispatched.set(false)
                    }
                    throw t
                }
            }
        }
        refreshPluginAndCapabilitiesAction = ::refreshStatusAndCapabilities

        var observedPrefs: SharedPreferences? = null
        val modePrefListener = SharedPreferences.OnSharedPreferenceChangeListener { source, changedKey ->
            if (changedKey == null || changedKey == forceModeKey || changedKey == modeKey || changedKey == maxFpsKey) {
                runOnUiThread {
                    if (attached.get() && !isDestroyed) {
                        forceModeEnabled = source.getBoolean(forceModeKey, false)
                        configuredMode = source.getString(modeKey, FrameInterpolationMode.AUTO_DEFAULT).orEmpty()
                        maxFps = source.getInt(maxFpsKey, maxFps).takeIf { it in FrameRateTarget.CEILINGS } ?: 60
                        refreshMaxFps()
                        refreshModeSummary()
                    }
                }
            }
        }
        val frameworkListener = ModernFrameworkStatusListener {
            runOnUiThread {
                if (attached.get() && !isDestroyed) refreshStatusAndCapabilities()
            }
        }

        fun stopObserving() {
            observedPrefs?.unregisterOnSharedPreferenceChangeListener(modePrefListener)
            observedPrefs = null
            if (!attached.compareAndSet(true, false)) return
            generation.incrementAndGet()
            probeDispatched.set(false)
            RemoteHookConfigStore.removeStatusListener(frameworkListener)
        }

        fun startObserving() {
            if (attached.get() || summary?.isAttachedToWindow != true ||
                !lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
            ) {
                return
            }
            if (!attached.compareAndSet(false, true)) return
            generation.incrementAndGet()
            runCatching { prefs() }.getOrNull()?.let { currentPrefs ->
                observedPrefs = currentPrefs
                currentPrefs.registerOnSharedPreferenceChangeListener(modePrefListener)
                forceModeEnabled = currentPrefs.getBoolean(forceModeKey, false)
                configuredMode = currentPrefs.getString(modeKey, FrameInterpolationMode.AUTO_DEFAULT).orEmpty()
                maxFps = currentPrefs.getInt(maxFpsKey, maxFps).takeIf { it in FrameRateTarget.CEILINGS } ?: 60
                refreshMaxFps()
                refreshModeSummary()
            }
            refreshStatusAndCapabilities()
            RemoteHookConfigStore.addStatusListener(frameworkListener)
        }

        val lifecycleObserver = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> startObserving()
                Lifecycle.Event.ON_STOP, Lifecycle.Event.ON_DESTROY -> stopObserving()
                else -> Unit
            }
        }

        linearLayout(
            key = "PlayerFrameInterpolationPresenter:225",
            lparams = params(widthMatchParent = true) { topMargin = 8.dp },
            init = {
                orientation = NativeLinearLayout.VERTICAL
                background = selfRippleBackground(10f)
                updatePadding(horizontal = 0.dp, vertical = 9.dp)
                isClickable = true
                isFocusable = true
                bindSettingDependency(this, SettingsDependencies.FRAME_MODEL)
                setOnClickListener { anchor ->
                    if (!isEnabled) return@setOnClickListener
                    openPluginManagerAction(anchor)
                }
            }
        ) {
            textView(key = "PlayerFrameInterpolationPresenter:262", lparams = params(widthMatchParent = true)) {
                text = stringResource(R.string.player_frame_model)
                textColor = colorResource(R.color.colorTextGray)
                textSize = 15f
            }
            textView(
                key = "PlayerFrameInterpolationPresenter:267",
                lparams = params(widthMatchParent = true) { topMargin = 5.dp }
            ) {
                alpha = 0.6f
                textColor = colorResource(R.color.colorTextDark)
                textSize = 12f
                text = stringResource(R.string.player_frame_model_checking)
                summary = this
                addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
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
        }
        textView(key = "PlayerFrameInterpolationPresenter:285", lparams = params(widthMatchParent = true)) {
            alpha = 0.6f
            setLineSpacing(6f, 1f)
            text = stringResource(R.string.player_frame_interpolation_tip)
            textColor = colorResource(R.color.colorTextDark)
            textSize = 12f
        }
    }
}

// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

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
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.interpolation.FrameGpuCapabilityProbe
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.interpolation.FrameGpuProbeResult
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.interpolation.FrameInterpolationEntryGate
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.interpolation.FrameInterpolationMode
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.interpolation.FrameInterpolationProviderBridge
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.interpolation.FrameRateTarget
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.interpolation.OFFICIAL_RIFE_PLUGIN_ID
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.state.LocalFrameBindResult
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.state.MediaPluginStatusSnapshot
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.state.MediaPluginUiChangeBus
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.state.MediaPluginUiState
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.state.MediaPluginUiStatus
import com.Bilibili_Innocent_Lab.xposedmodule.settings.ModuleUiSettings
import com.Bilibili_Innocent_Lab.xposedmodule.settings.prefs
import com.Bilibili_Innocent_Lab.xposedmodule.settings.remote.ModernFrameworkStatusListener
import com.Bilibili_Innocent_Lab.xposedmodule.settings.remote.RemoteHookConfigStore
import io.github.jichuo1.meguviz.android.extensions.textColor
import io.github.jichuo1.meguviz.android.extensions.toast
import io.github.jichuo1.meguviz.android.extensions.updatePadding
import java.io.Closeable
import java.lang.ref.WeakReference
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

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
        val initialProvider = FrameInterpolationProviderBridge.activeProvider()
        val probeCoordinator = FramePluginProbeCoordinator(
            initialCapabilities = FrameGpuCapabilityProbe.cached(initialProvider),
            initialProvider = initialProvider
        )
        var probeUiState = probeCoordinator.currentState()
        var modeSummary: NativeTextView? = null
        var summary: NativeTextView? = null
        var triggerRefreshAction: ((Boolean) -> Unit)? = null

        fun openPluginManagerAction(anchor: View? = null) {
            openPluginQuickPanel(
                highlightPluginId = OFFICIAL_RIFE_PLUGIN_ID,
                anchor = anchor,
                onDismissed = { triggerRefreshAction?.invoke(false) }
            )
        }

        fun refreshModeSummary() {
            val view = modeSummary ?: return
            val state = probeUiState
            if (!state.probeFinished) {
                view.text = getString(R.string.player_frame_mode_checking)
                return
            }
            val pluginSnapshot = state.pluginSnapshot
            val caps = state.capabilities
            val probeResult = state.probeResult
            if (caps == null) {
                view.text = when {
                    pluginSnapshot != null && !pluginSnapshot.isTransientError && !pluginSnapshot.allowsFeatureSelection ->
                        when (pluginSnapshot.state) {
                            MediaPluginUiState.ABI_UNSUPPORTED ->
                                getString(
                                    R.string.player_frame_plugin_abi_unsupported,
                                    pluginSnapshot.runtimeAbi ?: "unknown"
                                )
                            else -> getString(R.string.player_frame_mode_plugin_required_summary)
                        }
                    probeResult is FrameGpuProbeResult.RestartRequired ->
                        getString(R.string.player_frame_mode_restart_module_summary)
                    probeResult is FrameGpuProbeResult.TransientFailure ->
                        getString(
                            R.string.player_frame_mode_probe_failed_summary,
                            probeResult.reason.ifBlank { "unknown" }
                        )
                    pluginSnapshot?.isTransientError == true ->
                        getString(
                            R.string.player_frame_mode_probe_failed_summary,
                            pluginSnapshot.inspectError.orEmpty().ifBlank { "inspect_error" }
                        )
                    probeResult is FrameGpuProbeResult.PluginUnavailable ->
                        getString(R.string.player_frame_mode_plugin_required_summary)
                    else -> getString(R.string.player_frame_mode_unavailable_summary)
                }
                return
            }
            val candidates = FrameInterpolationMode.supportedCandidates(caps)
            if (candidates.isEmpty()) {
                view.text = when {
                    pluginSnapshot != null &&
                        !pluginSnapshot.isTransientError &&
                        pluginSnapshot.state == MediaPluginUiState.ABI_UNSUPPORTED ->
                        getString(
                            R.string.player_frame_plugin_abi_unsupported,
                            pluginSnapshot.runtimeAbi ?: "unknown"
                        )
                    probeResult is FrameGpuProbeResult.RestartRequired ->
                        getString(R.string.player_frame_mode_restart_module_summary)
                    probeResult is FrameGpuProbeResult.TransientFailure ->
                        getString(
                            R.string.player_frame_mode_probe_failed_summary,
                            probeResult.reason.ifBlank { "unknown" }
                        )
                    else -> getString(R.string.player_frame_mode_unavailable_summary)
                }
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
            val needPluginSuffix = pluginSnapshot != null &&
                !pluginSnapshot.isTransientError &&
                !pluginSnapshot.allowsFeatureSelection
            view.text = if (needPluginSuffix) "$base\n${getString(R.string.player_frame_mode_need_model_suffix)}" else base
        }

        fun formatFramePluginStatus(snapshot: MediaPluginStatusSnapshot): String {
            val error = snapshot.inspectError
            if (error != null) {
                return getString(R.string.player_plugin_status_check_failed, error)
            }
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
                    val state = probeUiState
                    if (!state.probeFinished) {
                        toast(getString(R.string.player_frame_mode_checking))
                        return@setOnClickListener
                    }
                    val caps = state.capabilities
                    val pluginSnapshot = state.pluginSnapshot
                    val probeResult = state.probeResult
                    val retryProbeAction: () -> Unit = {
                        modeSummary?.text = getString(R.string.player_frame_mode_checking)
                        triggerRefreshAction?.invoke(true)
                    }
                    if (caps == null) {
                        if (pluginSnapshot != null &&
                            !pluginSnapshot.isTransientError &&
                            !pluginSnapshot.allowsFeatureSelection
                        ) {
                            if (pluginSnapshot.canGuideToPluginManager) {
                                openPluginManagerAction(anchor)
                            } else {
                                showFrameInterpolationModeDialog(
                                    currentMode = configuredMode,
                                    capabilities = null,
                                    modelReady = false,
                                    anchor = anchor,
                                    onSaved = { value ->
                                        configuredMode = value
                                        refreshModeSummary()
                                    },
                                    onRequestDownloadModel = { openPluginManagerAction(anchor) },
                                    probeResult = probeResult,
                                    pluginSnapshot = pluginSnapshot,
                                    onRetryProbe = null
                                )
                            }
                            return@setOnClickListener
                        }
                        if (probeResult is FrameGpuProbeResult.TransientFailure ||
                            pluginSnapshot?.isTransientError == true
                        ) {
                            retryProbeAction()
                            return@setOnClickListener
                        }
                        showFrameInterpolationModeDialog(
                            currentMode = configuredMode,
                            capabilities = null,
                            modelReady = pluginSnapshot?.let { it.isTransientError || it.allowsFeatureSelection } ?: true,
                            anchor = anchor,
                            onSaved = { value ->
                                configuredMode = value
                                refreshModeSummary()
                            },
                            onRequestDownloadModel = { openPluginManagerAction(anchor) },
                            probeResult = probeResult,
                            pluginSnapshot = pluginSnapshot,
                            onRetryProbe = retryProbeAction
                        )
                        return@setOnClickListener
                    }
                    // 冷启插件快照尚未回包时按待确认处理，避免把已装插件误判为未安装。
                    val modelReady = pluginSnapshot?.let { it.isTransientError || it.allowsFeatureSelection } ?: true
                    showFrameInterpolationModeDialog(
                        currentMode = configuredMode,
                        capabilities = caps,
                        modelReady = modelReady,
                        anchor = anchor,
                        onSaved = { value ->
                            configuredMode = value
                            refreshModeSummary()
                        },
                        onRequestDownloadModel = { openPluginManagerAction(anchor) },
                        probeResult = probeResult,
                        pluginSnapshot = pluginSnapshot,
                        onRetryProbe = retryProbeAction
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
        val observerAdded = AtomicBoolean(false)
        val lastSeenRevision = AtomicLong(-1L)
        val busSubscription = AtomicReference<Closeable?>(null)
        val appContext = applicationContext
        val activityRef = WeakReference(this@playerFrameInterpolationSettingsRows)
        val completionHandlerRef = AtomicReference<((FramePluginProbeCompletion, MediaPluginStatusSnapshot?) -> Unit)?>(null)
        lateinit var dispatchWave: (FramePluginProbeRequest) -> Unit

        fun applyCompletionOnUi(
            completion: FramePluginProbeCompletion,
            fallbackSnapshot: MediaPluginStatusSnapshot? = null
        ) {
            if (!completion.accepted) return
            if (attached.get() && !isDestroyed && !isFinishing) {
                probeUiState = completion.state
                (completion.state.pluginSnapshot ?: fallbackSnapshot)?.let { snapshot ->
                    summary?.text = formatFramePluginStatus(snapshot)
                }
                refreshModeSummary()
            }
            completion.nextRequest?.let(dispatchWave)
        }
        val uiCompletionHandler: (FramePluginProbeCompletion, MediaPluginStatusSnapshot?) -> Unit =
            { completion, fallbackSnapshot -> applyCompletionOnUi(completion, fallbackSnapshot) }
        completionHandlerRef.set(uiCompletionHandler)

        fun postCompletionToUi(
            completion: FramePluginProbeCompletion,
            fallbackSnapshot: MediaPluginStatusSnapshot? = null
        ) {
            if (!completion.accepted) return
            val act = activityRef.get() ?: return
            if (act.isDestroyed || act.isFinishing) return
            act.runOnUiThread {
                completionHandlerRef.get()?.invoke(completion, fallbackSnapshot)
            }
        }

        fun requestRefresh(forceProbe: Boolean = false) {
            if (!attached.get() || isDestroyed || isFinishing) return
            probeCoordinator.requestRefresh(forceProbe = forceProbe)?.let(dispatchWave)
        }

        dispatchWave = { request ->
            val token = request.token
            if (probeCoordinator.isCurrent(token)) {
                try {
                    MediaPluginUiStatus.inspectAsync(
                        context = appContext,
                        pluginId = OFFICIAL_RIFE_PLUGIN_ID
                    ) { pluginSnapshot ->
                        if (!probeCoordinator.isCurrent(token)) return@inspectAsync
                        if (pluginSnapshot.isTransientError || !pluginSnapshot.allowsFeatureSelection) {
                            val activeProvider = FrameInterpolationProviderBridge.activeProvider()
                            val nonReadyResult = if (pluginSnapshot.isTransientError) {
                                FrameGpuProbeResult.TransientFailure(
                                    pluginSnapshot.inspectError.orEmpty().ifBlank { "inspect_error" }
                                )
                            } else {
                                FrameGpuProbeResult.PluginUnavailable(pluginSnapshot.state.name)
                            }
                            val act = activityRef.get() ?: return@inspectAsync
                            if (act.isDestroyed || act.isFinishing) return@inspectAsync
                            act.runOnUiThread {
                                val completion = probeCoordinator.complete(
                                    token = token,
                                    pluginSnapshot = pluginSnapshot,
                                    probeResult = nonReadyResult,
                                    provider = activeProvider
                                )
                                completionHandlerRef.get()?.invoke(completion, null)
                            }
                            return@inspectAsync
                        }

                        val submitted = probeCoordinator.submitWithGuard(
                            token = token,
                            submit = { task -> framePluginUiExecutor.submit(task) },
                            onRejected = { rejectedCompletion ->
                                postCompletionToUi(rejectedCompletion, pluginSnapshot)
                            }
                        ) {
                            if (!probeCoordinator.isCurrent(token)) return@submitWithGuard
                            var probeProvider: Any? = FrameInterpolationProviderBridge.activeProvider()
                            try {
                                val probeResult = when (
                                    val bind = MediaPluginUiStatus.bindLocalFramePluginForProbe(appContext)
                                ) {
                                    is LocalFrameBindResult.Ready -> {
                                        probeProvider = bind.provider
                                        if (!probeCoordinator.isCurrent(token)) return@submitWithGuard
                                        FrameGpuCapabilityProbe.probeDetailed(
                                            provider = bind.provider,
                                            forceRefresh = request.forceProbe || bind.newlyBound
                                        )
                                    }
                                    is LocalFrameBindResult.RestartRequired ->
                                        FrameGpuProbeResult.RestartRequired(bind.detail)
                                    is LocalFrameBindResult.TransientError ->
                                        FrameGpuProbeResult.TransientFailure(bind.errorType)
                                    is LocalFrameBindResult.NotInstalled ->
                                        FrameGpuProbeResult.PluginUnavailable("not_installed")
                                    is LocalFrameBindResult.Disabled ->
                                        FrameGpuProbeResult.PluginUnavailable("disabled")
                                    is LocalFrameBindResult.Quarantined ->
                                        FrameGpuProbeResult.PluginUnavailable(bind.reason?.name ?: "quarantined")
                                    is LocalFrameBindResult.AbiUnsupported ->
                                        FrameGpuProbeResult.PluginUnavailable(bind.runtimeAbi ?: "abi_unsupported")
                                }
                                val act = activityRef.get() ?: return@submitWithGuard
                                if (act.isDestroyed || act.isFinishing) return@submitWithGuard
                                act.runOnUiThread {
                                    val completion = probeCoordinator.complete(
                                        token = token,
                                        pluginSnapshot = pluginSnapshot,
                                        probeResult = probeResult,
                                        provider = probeProvider
                                    )
                                    completionHandlerRef.get()?.invoke(completion, null)
                                }
                            } catch (t: Throwable) {
                                val reason = t.javaClass.simpleName.ifBlank { "probe_failed" }
                                val act = activityRef.get()
                                if (act != null && !act.isDestroyed && !act.isFinishing) {
                                    act.runOnUiThread {
                                        val completion = probeCoordinator.fail(
                                            token = token,
                                            errorReason = reason,
                                            pluginSnapshot = pluginSnapshot,
                                            provider = probeProvider
                                        )
                                        completionHandlerRef.get()?.invoke(completion, null)
                                    }
                                } else {
                                    probeCoordinator.fail(
                                        token = token,
                                        errorReason = reason,
                                        pluginSnapshot = pluginSnapshot,
                                        provider = probeProvider
                                    )
                                }
                                if (t is Error) throw t
                            }
                        }
                        if (!submitted) return@inspectAsync
                    }
                } catch (t: Throwable) {
                    val reason = t.javaClass.simpleName.ifBlank { "inspect_dispatch_failed" }
                    val activeProvider = FrameInterpolationProviderBridge.activeProvider()
                    val completion = probeCoordinator.fail(
                        token = token,
                        errorReason = reason,
                        provider = activeProvider
                    )
                    postCompletionToUi(completion)
                    if (t is Error) throw t
                }
            }
        }
        triggerRefreshAction = { forceProbe -> requestRefresh(forceProbe) }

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
                if (attached.get() && !isDestroyed && !isFinishing) requestRefresh(forceProbe = false)
            }
        }

        fun stopObserving() {
            observedPrefs?.unregisterOnSharedPreferenceChangeListener(modePrefListener)
            observedPrefs = null
            busSubscription.getAndSet(null)?.let { runCatching { it.close() } }
            completionHandlerRef.set(null)
            if (!attached.compareAndSet(true, false)) return
            probeCoordinator.invalidate()
            RemoteHookConfigStore.removeStatusListener(frameworkListener)
        }

        fun startObserving() {
            if (attached.get() || summary?.isAttachedToWindow != true ||
                !lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED) ||
                isDestroyed || isFinishing
            ) {
                return
            }
            if (!attached.compareAndSet(false, true)) return
            completionHandlerRef.set(uiCompletionHandler)
            val subscription = MediaPluginUiChangeBus.subscribe(OFFICIAL_RIFE_PLUGIN_ID) {
                if (!attached.get() || isDestroyed || isFinishing) return@subscribe
                val latestRev = MediaPluginUiChangeBus.currentRevision(OFFICIAL_RIFE_PLUGIN_ID)
                if (lastSeenRevision.getAndSet(latestRev) != latestRev) {
                    requestRefresh(forceProbe = false)
                }
            }
            busSubscription.getAndSet(subscription)?.let { runCatching { it.close() } }
            if (!attached.get()) {
                busSubscription.getAndSet(null)?.let { runCatching { it.close() } }
                return
            }
            lastSeenRevision.set(MediaPluginUiChangeBus.currentRevision(OFFICIAL_RIFE_PLUGIN_ID))
            runCatching { prefs() }.getOrNull()?.let { currentPrefs ->
                observedPrefs = currentPrefs
                currentPrefs.registerOnSharedPreferenceChangeListener(modePrefListener)
                forceModeEnabled = currentPrefs.getBoolean(forceModeKey, false)
                configuredMode = currentPrefs.getString(modeKey, FrameInterpolationMode.AUTO_DEFAULT).orEmpty()
                maxFps = currentPrefs.getInt(maxFpsKey, maxFps).takeIf { it in FrameRateTarget.CEILINGS } ?: 60
                refreshMaxFps()
                refreshModeSummary()
            }
            requestRefresh(forceProbe = false)
            RemoteHookConfigStore.addStatusListener(frameworkListener)
        }

        lateinit var lifecycleObserver: LifecycleEventObserver
        fun detachLifecycle() {
            if (observerAdded.compareAndSet(true, false)) {
                lifecycle.removeObserver(lifecycleObserver)
            }
        }

        lifecycleObserver = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> startObserving()
                Lifecycle.Event.ON_RESUME -> {
                    if (!attached.get()) {
                        startObserving()
                    } else if (summary?.isAttachedToWindow == true && !isDestroyed && !isFinishing) {
                        val currentRev = MediaPluginUiChangeBus.currentRevision(OFFICIAL_RIFE_PLUGIN_ID)
                        if (lastSeenRevision.getAndSet(currentRev) != currentRev) {
                            requestRefresh(forceProbe = false)
                        }
                    }
                }
                Lifecycle.Event.ON_STOP -> stopObserving()
                Lifecycle.Event.ON_DESTROY -> {
                    stopObserving()
                    detachLifecycle()
                    completionHandlerRef.set(null)
                }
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
                    if (probeUiState.pluginSnapshot?.isTransientError == true) {
                        summary?.text = getString(R.string.player_frame_model_checking)
                        triggerRefreshAction?.invoke(false)
                        return@setOnClickListener
                    }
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
                fun attachLifecycle() {
                    if (isDestroyed || lifecycle.currentState == Lifecycle.State.DESTROYED) return
                    if (observerAdded.compareAndSet(false, true)) {
                        lifecycle.addObserver(lifecycleObserver)
                    }
                    startObserving()
                }
                if (isAttachedToWindow) {
                    attachLifecycle()
                }
                addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
                    override fun onViewAttachedToWindow(view: View) {
                        attachLifecycle()
                    }

                    override fun onViewDetachedFromWindow(view: View) {
                        stopObserving()
                        detachLifecycle()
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

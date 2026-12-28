// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

@file:Suppress("SetTextI18n")

package com.Bilibili_Innocent_Lab.xposedmodule.ui.activity

import android.app.Dialog
import io.github.jichuo1.meguviz.drawable.android.RecipeDrawable
import io.github.jichuo1.meguviz.drawable.model.DrawingRecipe
import io.github.jichuo1.meguviz.drawable.model.FillSpec
import io.github.jichuo1.meguviz.drawable.model.Length
import io.github.jichuo1.meguviz.drawable.model.ShapeSpec
import android.text.InputFilter
import android.text.InputType
import android.util.Log
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import androidx.core.content.edit
import androidx.core.view.setPadding
import com.Bilibili_Innocent_Lab.xposedmodule.R
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.interpolation.FrameGpuCapabilities
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.interpolation.FrameGpuProbeResult
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.interpolation.FrameInterpolationMode
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.interpolation.FrameRateTarget
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.visual.VisualHdrScope
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.visual.VisualHdrStrength
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.visual.VisualSrMode
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.visual.VisualSrQualityTier
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.interpolation.GpuArchitecture
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.DanmakuPurifyPolicy
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.FeaturePreferences
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.PlayerQualityConfig
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.PlayerCodecPreference
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.PlayerDecodeMode
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.PlayerSpeedConfig
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.state.MediaPluginStatusSnapshot
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.state.MediaPluginUiState
import com.Bilibili_Innocent_Lab.xposedmodule.settings.prefs
import com.Bilibili_Innocent_Lab.xposedmodule.ui.widget.MaxHeightScrollView
import io.github.jichuo1.meguviz.android.extensions.textColor
import io.github.jichuo1.meguviz.android.extensions.textToString
import io.github.jichuo1.meguviz.android.extensions.toast
import android.widget.EditText as NativeEditText
import android.widget.FrameLayout as NativeFrameLayout
import android.widget.LinearLayout as NativeLinearLayout
import android.widget.TextView as NativeTextView

/*
 * 播放/评论/弹幕相关的取值弹窗，从 MainActivity 外移而来（函数体逐字搬迁，未改行为）。
 *
 * 写成 `MainActivity` 的扩展函数，是为了原样调用设置页的共用底座——
 * createModalContainer() / presentModalDialog() / dismissWithAnimation()，
 * 那套东西承载了返回手势接管、图标锚点形变、气泡摆放与背景毛玻璃的完整时序，
 * 不能各自复制一份。只有真正被一级界面调用的入口是 internal，其余文件私有。
 *
 * 这些弹窗仍直接读写 MainActivity 上的镜像字段（playerDefaultQualityQn、
 * commentMinLevel 之类），所以那些字段一并放宽成了 internal。等 UI 树也外移后
 * （第 2 步），它们应当改成从设置快照读取，届时这里的直接引用要跟着收敛。
 */

/** 播放器默认画质选择：只写模块配置，实际 Hook 在 B 站下次主进程启动时安装。 */
internal fun MainActivity.showPlayerQualityDialog(anchor: View? = null) {
    val density = resources.displayMetrics.density
    val dialog = Dialog(this).also { installDialogElasticInteraction(it) }
    val container = createModalContainer()

    container.addView(
        NativeTextView(this).apply {
            // 标题必须与来源行**同一个字符串**，否则 ModalTitleMotion 配不上、文字平移
            // 静默退化成只有容器形变（`ModalTitleMotionSpec.matches` 比的是渲染文本）。
            text = getString(R.string.player_default_quality)
            textColor = getColor(R.color.colorTextDark)
            textSize = 17f
            setLineSpacing(4 * density, 1f)
        },
        NativeLinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = (12 * density).toInt() }
    )

    val optionsContainer = NativeLinearLayout(this).apply {
        orientation = NativeLinearLayout.VERTICAL
    }
    PlayerQualityConfig.supportedQns.forEachIndexed { index, qn ->
        optionsContainer.addView(
            createGitHubMenuRow(
                title = playerQualityLabel(qn),
                subtitle = getString(
                    if (qn == 0) R.string.player_default_quality_follow_host_tip
                    else R.string.player_default_quality_override_tip
                ),
                highlight = qn == playerDefaultQualityQn
            ) {
                runCatching {
                    prefs().edit {
                        putInt(FeaturePreferences.PLAYER_DEFAULT_QUALITY_QN, qn)
                    }
                }.onSuccess {
                    playerDefaultQualityQn = qn
                    updatePlayerQualitySummary()
                    dismissWithAnimation(dialog, container) {}
                }.onFailure { throwable ->
                    Log.e(
                        "BilibiliInnocentLab",
                        "write player default quality prefs failed",
                        throwable
                    )
                    toast(getString(R.string.player_codec_setting_save_failed))
                }
            },
            NativeLinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                if (index > 0) topMargin = (4 * density).toInt()
            }
        )
    }
    container.addView(
        MaxHeightScrollView(this, modalScrollMaxHeight(420, 0.52f)).apply {
            isFillViewport = false
            overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
            addView(
                optionsContainer,
                NativeFrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                )
            )
        },
        NativeLinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        )
    )

    val buttonRow = NativeLinearLayout(this).apply {
        orientation = NativeLinearLayout.HORIZONTAL
        gravity = Gravity.END or Gravity.CENTER_VERTICAL
    }
    buttonRow.addView(
        NativeTextView(this).apply {
            text = getString(R.string.dialog_close)
            textColor = getColor(R.color.colorTextGray)
            textSize = 15f
            gravity = Gravity.CENTER
            setPadding(
                (20 * density).toInt(),
                (11 * density).toInt(),
                (20 * density).toInt(),
                (11 * density).toInt()
            )
            background = selfRippleBackground(14f)
            isClickable = true
            isFocusable = true
            setOnClickListener { dismissWithAnimation(dialog, container) {} }
        }
    )
    container.addView(
        buttonRow,
        NativeLinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = (18 * density).toInt() }
    )

    presentModalDialog(dialog, container, anchor)
}

private data class PlayerChoiceOption(
    val value: String,
    val title: String,
    val subtitle: String = "",
    val enabled: Boolean = true,
    val stateDescription: String? = null,
    val clickActionLabel: String? = null,
    val onDisabledClick: (() -> Unit)? = null
)

private fun MainActivity.showPlayerChoiceDialog(
    title: String,
    current: Int,
    options: List<Pair<Int, String>>,
    anchor: View?,
    onSelected: (Int) -> Boolean
) = showPlayerChoiceDialogWithSubtitles(
    title = title,
    current = current.toString(),
    options = options.map { (value, label) -> PlayerChoiceOption(value.toString(), label) },
    anchor = anchor,
    onSelected = { selected -> selected.toIntOrNull()?.let(onSelected) ?: false }
)

private fun MainActivity.showPlayerChoiceDialogWithSubtitles(
    title: String,
    current: String,
    options: List<PlayerChoiceOption>,
    anchor: View?,
    onSelected: (String) -> Boolean
) {
    val density = resources.displayMetrics.density
    val dialog = Dialog(this).also { installDialogElasticInteraction(it) }
    val container = createModalContainer()
    container.addView(NativeTextView(this).apply {
        text = title
        textColor = getColor(R.color.colorTextDark)
        textSize = 17f
        setLineSpacing(4 * density, 1f)
    }, NativeLinearLayout.LayoutParams(-1, -2).apply { bottomMargin = (12 * density).toInt() })
    val hasSubtitles = options.any { it.subtitle.isNotEmpty() }
    val rows = NativeLinearLayout(this).apply { orientation = NativeLinearLayout.VERTICAL }
    options.forEachIndexed { index, option ->
        val rowOnClick: (() -> Unit)? = when {
            option.enabled -> {
                {
                    if (onSelected(option.value)) dismissWithAnimation(dialog, container) {}
                }
            }
            option.onDisabledClick != null -> {
                val disabledAction = option.onDisabledClick
                {
                    // 软置灰仅在当前弹窗收起后跳转引导，严禁叠窗或改写已存偏好。
                    dismissWithAnimation(dialog, container) { disabledAction() }
                }
            }
            else -> null
        }
        rows.addView(
            createGitHubMenuRow(
                title = option.title,
                subtitle = option.subtitle,
                highlight = option.value == current,
                enabled = option.enabled,
                stateDescription = option.stateDescription,
                clickActionLabel = option.clickActionLabel,
                onClick = rowOnClick
            ),
            NativeLinearLayout.LayoutParams(-1, -2).apply {
                if (index > 0) topMargin = ((if (hasSubtitles) 6 else 4) * density).toInt()
            }
        )
    }
    // 按选项数收敛：内容少就按内容高，只有多到超过上限才停住并开始滚动。
    // 带副标题弹窗上限取屏高 50%（与插帧方式面板一致），避免小屏横屏挤占关闭按钮。
    val listCap = modalScrollMaxHeight(if (hasSubtitles) 460 else 360, if (hasSubtitles) 0.50f else 0.44f)
    container.addView(MaxHeightScrollView(this, listCap).apply {
        addView(rows, NativeFrameLayout.LayoutParams(-1, -2))
    }, NativeLinearLayout.LayoutParams(-1, -2))
    container.addView(createPanelCloseRow {
        dismissWithAnimation(dialog, container) {}
    }, NativeLinearLayout.LayoutParams(-1, -2).apply { topMargin = (18 * density).toInt() })
    presentModalDialog(dialog, container, anchor)
}

internal fun MainActivity.showPlayerCodecPreferenceDialog(anchor: View? = null) {
    val options = listOf(
        PlayerCodecPreference.FOLLOW_HOST.value to getString(R.string.player_codec_preference_follow),
        PlayerCodecPreference.H264.value to getString(R.string.player_codec_preference_h264),
        PlayerCodecPreference.H265.value to getString(R.string.player_codec_preference_h265),
        PlayerCodecPreference.AV1.value to getString(R.string.player_codec_preference_av1)
    )
    showPlayerChoiceDialog(getString(R.string.player_codec_preference), playerCodecPreference, options, anchor) { value ->
        val next = PlayerCodecPreference.fromValue(value).value
        if (!savePlayerIntPreference(
                FeaturePreferences.PLAYER_CODEC_PREFERENCE,
                next,
                "write codec preference failed"
            )
        ) {
            toast(getString(R.string.player_codec_setting_save_failed))
            return@showPlayerChoiceDialog false
        }
        playerCodecPreference = next
        updatePlayerCodecSummaries()
        true
    }
}

internal fun MainActivity.showPlayerDecodeModeDialog(anchor: View? = null) {
    val options = listOf(
        PlayerDecodeMode.FOLLOW_HOST.value to getString(R.string.player_decode_mode_follow),
        PlayerDecodeMode.FORCE_HARDWARE.value to getString(R.string.player_decode_mode_hardware),
        PlayerDecodeMode.FORCE_SOFTWARE.value to getString(R.string.player_decode_mode_software)
    )
    showPlayerChoiceDialog(getString(R.string.player_decode_mode), playerDecodeMode, options, anchor) { value ->
        val next = PlayerDecodeMode.fromValue(value).value
        if (!savePlayerIntPreference(
                FeaturePreferences.PLAYER_DECODE_MODE,
                next,
                "write decode mode failed"
            )
        ) {
            toast(getString(R.string.player_codec_setting_save_failed))
            return@showPlayerChoiceDialog false
        }
        playerDecodeMode = next
        updatePlayerCodecSummaries()
        true
    }
}

/** 补帧帧率上限：只是上限，实际目标还受系统实际刷新与本机能力约束。 */
internal fun MainActivity.showFrameInterpolationMaxFpsDialog(current: Int, anchor: View?, onSaved: (Int) -> Unit) {
    val options = FrameRateTarget.CEILINGS.map { it to getString(R.string.player_frame_max_fps_value, it) }
    showPlayerChoiceDialog(getString(R.string.player_frame_max_fps), current, options, anchor) { value ->
        if (!savePlayerIntPreference(FeaturePreferences.PLAYER_FRAME_INTERPOLATION_MAX_FPS, value,
                "write frame interpolation max fps failed")) {
            toast(getString(R.string.player_codec_setting_save_failed))
            return@showPlayerChoiceDialog false
        }
        onSaved(value)
        true
    }
}

private fun MainActivity.showPlayerStringChoiceDialog(
    title: String,
    currentWireValue: String,
    options: List<PlayerChoiceOption>,
    preferenceKey: String,
    failureLogMessage: String,
    anchor: View?,
    onSaved: (String) -> Unit
) {
    val allowedValues = options.asSequence()
        .filter { it.enabled }
        .mapTo(HashSet(options.size)) { it.value }
    showPlayerChoiceDialogWithSubtitles(
        title = title,
        current = currentWireValue,
        options = options,
        anchor = anchor
    ) { wireValue ->
        if (wireValue !in allowedValues) return@showPlayerChoiceDialogWithSubtitles false
        if (!savePlayerStringPreference(preferenceKey, wireValue, failureLogMessage)) {
            toast(getString(R.string.player_codec_setting_save_failed))
            return@showPlayerChoiceDialogWithSubtitles false
        }
        onSaved(wireValue)
        true
    }
}

internal fun MainActivity.showSuperResolutionQualityDialog(
    current: VisualSrQualityTier,
    anchor: View?,
    onSaved: (VisualSrQualityTier) -> Unit
) {
    val options = VisualSrQualityTier.entries.map { tier ->
        when (tier) {
            VisualSrQualityTier.BALANCED -> PlayerChoiceOption(
                value = tier.wireValue,
                title = getString(R.string.player_super_resolution_quality_balanced_option),
                subtitle = getString(R.string.player_super_resolution_quality_balanced_tip)
            )
            VisualSrQualityTier.QUALITY -> PlayerChoiceOption(
                value = tier.wireValue,
                title = getString(R.string.player_super_resolution_quality_high),
                subtitle = getString(R.string.player_super_resolution_quality_high_tip)
            )
        }
    }
    showPlayerStringChoiceDialog(
        title = getString(R.string.player_super_resolution_quality),
        currentWireValue = current.wireValue,
        options = options,
        preferenceKey = FeaturePreferences.PLAYER_SUPER_RESOLUTION_QUALITY,
        failureLogMessage = "write super resolution quality failed",
        anchor = anchor
    ) { wireValue -> onSaved(VisualSrQualityTier.fromWire(wireValue)) }
}

internal fun MainActivity.showSuperResolutionModeDialog(
    current: VisualSrMode,
    anchor: View?,
    pluginSnapshot: MediaPluginStatusSnapshot? = null,
    onRequestPluginManager: (() -> Unit)? = null,
    onSaved: (VisualSrMode) -> Unit
) {
    val autoGateSnapshot = pluginSnapshot?.takeIf { !it.isTransientError && !it.allowsFeatureSelection }
    val options = VisualSrMode.entries.map { mode ->
        when (mode) {
            VisualSrMode.AUTO -> if (autoGateSnapshot == null) {
                PlayerChoiceOption(
                    value = mode.wireValue,
                    title = getString(R.string.player_super_resolution_mode_auto_option),
                    subtitle = getString(R.string.player_super_resolution_mode_auto_tip)
                )
            } else {
                val versionSuffix = autoGateSnapshot.versionName
                    ?.takeIf { it.isNotBlank() }
                    ?.let { " ($it)" }
                    .orEmpty()
                val (subtitle, stateDesc, canGuide) = when (autoGateSnapshot.state) {
                    MediaPluginUiState.NOT_INSTALLED -> Triple(
                        getString(R.string.player_super_resolution_mode_auto_plugin_missing),
                        getString(R.string.player_choice_state_plugin_required),
                        true
                    )
                    MediaPluginUiState.DISABLED -> Triple(
                        getString(R.string.player_super_resolution_mode_auto_plugin_disabled, versionSuffix),
                        getString(R.string.player_choice_state_plugin_disabled),
                        true
                    )
                    MediaPluginUiState.QUARANTINED -> Triple(
                        getString(
                            R.string.player_super_resolution_mode_auto_plugin_quarantined,
                            autoGateSnapshot.quarantineReason?.name ?: "UNKNOWN"
                        ),
                        getString(R.string.player_choice_state_plugin_required),
                        true
                    )
                    MediaPluginUiState.ABI_UNSUPPORTED -> Triple(
                        getString(
                            R.string.player_super_resolution_mode_auto_plugin_abi_unsupported,
                            autoGateSnapshot.runtimeAbi ?: "unknown"
                        ),
                        getString(R.string.player_choice_state_plugin_abi_unsupported),
                        false
                    )
                    MediaPluginUiState.READY,
                    MediaPluginUiState.INSTALLED_RESTART_REQUIRED -> Triple(
                        getString(R.string.player_super_resolution_mode_auto_tip),
                        null,
                        false
                    )
                }
                val guideAction = if (canGuide) onRequestPluginManager else null
                PlayerChoiceOption(
                    value = mode.wireValue,
                    title = getString(R.string.player_super_resolution_mode_auto_option),
                    subtitle = subtitle,
                    enabled = false,
                    stateDescription = stateDesc,
                    clickActionLabel = if (guideAction != null) stateDesc else null,
                    onDisabledClick = guideAction
                )
            }
            VisualSrMode.ANIME -> PlayerChoiceOption(
                value = mode.wireValue,
                title = getString(R.string.player_super_resolution_mode_anime),
                subtitle = getString(R.string.player_super_resolution_mode_anime_tip)
            )
            VisualSrMode.LIVE -> PlayerChoiceOption(
                value = mode.wireValue,
                title = getString(R.string.player_super_resolution_mode_live),
                subtitle = getString(R.string.player_super_resolution_mode_live_tip)
            )
        }
    }
    showPlayerStringChoiceDialog(
        title = getString(R.string.player_super_resolution_mode),
        currentWireValue = current.wireValue,
        options = options,
        preferenceKey = FeaturePreferences.PLAYER_SUPER_RESOLUTION_MODE,
        failureLogMessage = "write super resolution mode failed",
        anchor = anchor
    ) { wireValue -> onSaved(VisualSrMode.fromWire(wireValue)) }
}

internal fun MainActivity.showAutoHdrScopeDialog(
    current: VisualHdrScope,
    anchor: View?,
    onSaved: (VisualHdrScope) -> Unit
) {
    val options = VisualHdrScope.entries.map { scope ->
        when (scope) {
            VisualHdrScope.FULLSCREEN_ONLY -> PlayerChoiceOption(
                value = scope.wireValue,
                title = getString(R.string.player_auto_hdr_scope_fullscreen_option),
                subtitle = getString(R.string.player_auto_hdr_scope_fullscreen_tip)
            )
            VisualHdrScope.ALL -> PlayerChoiceOption(
                value = scope.wireValue,
                title = getString(R.string.player_auto_hdr_scope_all),
                subtitle = getString(R.string.player_auto_hdr_scope_all_tip)
            )
        }
    }
    showPlayerStringChoiceDialog(
        title = getString(R.string.player_auto_hdr_scope),
        currentWireValue = current.wireValue,
        options = options,
        preferenceKey = FeaturePreferences.PLAYER_AUTO_HDR_SCOPE,
        failureLogMessage = "write auto hdr scope failed",
        anchor = anchor
    ) { wireValue -> onSaved(VisualHdrScope.fromWire(wireValue)) }
}

internal fun MainActivity.showAutoHdrStrengthDialog(
    current: VisualHdrStrength,
    anchor: View?,
    onSaved: (VisualHdrStrength) -> Unit
) {
    val options = VisualHdrStrength.entries.map { strength ->
        when (strength) {
            VisualHdrStrength.GENTLE -> PlayerChoiceOption(
                value = strength.wireValue,
                title = getString(R.string.player_auto_hdr_strength_gentle),
                subtitle = getString(R.string.player_auto_hdr_strength_gentle_tip)
            )
            VisualHdrStrength.STANDARD -> PlayerChoiceOption(
                value = strength.wireValue,
                title = getString(R.string.player_auto_hdr_strength_standard_option),
                subtitle = getString(R.string.player_auto_hdr_strength_standard_tip)
            )
            VisualHdrStrength.VIVID -> PlayerChoiceOption(
                value = strength.wireValue,
                title = getString(R.string.player_auto_hdr_strength_vivid),
                subtitle = getString(R.string.player_auto_hdr_strength_vivid_tip)
            )
        }
    }
    showPlayerStringChoiceDialog(
        title = getString(R.string.player_auto_hdr_strength),
        currentWireValue = current.wireValue,
        options = options,
        preferenceKey = FeaturePreferences.PLAYER_AUTO_HDR_STRENGTH,
        failureLogMessage = "write auto hdr strength failed",
        anchor = anchor
    ) { wireValue -> onSaved(VisualHdrStrength.fromWire(wireValue)) }
}

/** 只在明确确认之后回调；返回、取消或点外部均不改变设置。 */
internal fun MainActivity.showFrameInterpolationThermalConfirmDialog(anchor: View?, onConfirm: () -> Unit) {
    val density = resources.displayMetrics.density
    val dialog = Dialog(this).also { installDialogElasticInteraction(it) }
    val container = createModalContainer()
    container.addView(NativeTextView(this).apply {
        text = getString(R.string.player_frame_thermal_confirm_title)
        textColor = getColor(R.color.colorTextDark)
        textSize = 17f
    })
    container.addView(NativeTextView(this).apply {
        text = getString(R.string.player_frame_thermal_confirm_message)
        textColor = getColor(R.color.colorTextGray)
        textSize = 14f
        setLineSpacing(4 * density, 1f)
    }, NativeLinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
        topMargin = (12 * density).toInt(); bottomMargin = (16 * density).toInt()
    })
    val buttons = NativeLinearLayout(this).apply { orientation = NativeLinearLayout.HORIZONTAL; gravity = Gravity.END }
    buttons.addView(createTermsActionButton(getString(R.string.dialog_cancel), filled = false) {
        dismissWithAnimation(dialog, container) {}
    }, NativeLinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
    buttons.addView(createTermsActionButton(getString(R.string.player_frame_thermal_confirm_accept), filled = true) {
        dismissWithAnimation(dialog, container) { onConfirm() }
    }, NativeLinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = (8 * density).toInt() })
    container.addView(buttons)
    presentModalDialog(dialog, container, anchor)
}

/** apply() 不阻塞 UI；立即读回只用于发现本次写入是否被当前 bridge 拒绝。 */
private fun MainActivity.savePlayerIntPreference(key: String, value: Int, logMessage: String): Boolean =
    runCatching {
        val preferences = prefs()
        preferences.edit { putInt(key, value) }
        check(preferences.getInt(key, Int.MIN_VALUE) == value)
    }.onFailure { throwable ->
        Log.e("BilibiliInnocentLab", logMessage, throwable)
    }.isSuccess

private fun MainActivity.savePlayerStringPreference(key: String, value: String, logMessage: String): Boolean =
    runCatching {
        val preferences = prefs()
        preferences.edit { putString(key, value) }
        check(preferences.getString(key, null) == value)
    }.onFailure { throwable ->
        Log.e("BilibiliInnocentLab", logMessage, throwable)
    }.isSuccess

internal fun MainActivity.frameInterpolationArchitectureLabel(capabilities: FrameGpuCapabilities): String =
    getString(when (capabilities.architecture) {
        GpuArchitecture.QUALCOMM_ADRENO -> R.string.player_frame_gpu_arch_adreno
        GpuArchitecture.ARM_MALI -> R.string.player_frame_gpu_arch_mali
        GpuArchitecture.SAMSUNG_XCLIPSE_RDNA -> R.string.player_frame_gpu_arch_xclipse
        GpuArchitecture.IMAGINATION_POWERVR -> R.string.player_frame_gpu_arch_powervr
        GpuArchitecture.HUAWEI_MALEOON -> R.string.player_frame_gpu_arch_maleoon
        GpuArchitecture.GENERIC_VULKAN -> R.string.player_frame_gpu_arch_generic
        GpuArchitecture.UNAVAILABLE -> R.string.player_frame_gpu_arch_unavailable
    })

internal fun MainActivity.frameInterpolationQcomFeatures(capabilities: FrameGpuCapabilities): String =
    getString(if (capabilities.qcomAhbZeroCopy) R.string.player_frame_feat_qcom_ahb else R.string.player_frame_feat_qcom_pbo)

internal fun MainActivity.frameInterpolationRifeFeatures(capabilities: FrameGpuCapabilities): String {
    val tags = buildList {
        if (capabilities.fp16) add(getString(R.string.player_frame_feat_fp16))
        if (capabilities.subgroupOps && capabilities.subgroupSize > 0) {
            add(getString(R.string.player_frame_feat_subgroup, capabilities.subgroupSize))
        }
        if (capabilities.cooperativeMatrix) add(getString(R.string.player_frame_feat_coop_matrix))
        if (capabilities.integerDotProduct) add(getString(R.string.player_frame_feat_dot_product))
        if (capabilities.vulkanAhbZeroCopy) add(getString(R.string.player_frame_feat_vk_ahb))
        if (capabilities.vulkanSyncFd) add(getString(R.string.player_frame_feat_sync_fd))
        if (isEmpty() && capabilities.vulkanCompute) add(getString(R.string.player_frame_feat_vulkan_baseline))
    }
    return tags.joinToString(" · ").ifEmpty { getString(R.string.player_frame_gpu_arch_unavailable) }
}

private fun MainActivity.frameInterpolationAllFeatures(capabilities: FrameGpuCapabilities): String = buildList {
    if (capabilities.qcomMotionSupported) add("QCOM ${frameInterpolationQcomFeatures(capabilities)}")
    if (capabilities.rifeVulkanSupported) add(frameInterpolationRifeFeatures(capabilities))
}.joinToString(" · ").ifEmpty { getString(R.string.player_frame_gpu_arch_unavailable) }

/** 根据检测到的硬件与 GPU 架构能力展示可用的插帧方式；插件未就绪时软/硬置灰 RIFE 并保留 QCOM，无候选时按失败原因分级提示。 */
internal fun MainActivity.showFrameInterpolationModeDialog(
    currentMode: String,
    capabilities: FrameGpuCapabilities?,
    modelReady: Boolean,
    anchor: View?,
    onSaved: (String) -> Unit,
    onRequestDownloadModel: () -> Unit,
    probeResult: FrameGpuProbeResult? = null,
    pluginSnapshot: MediaPluginStatusSnapshot? = null,
    onRetryProbe: (() -> Unit)? = null
) {
    val density = resources.displayMetrics.density
    val dialog = Dialog(this).also { installDialogElasticInteraction(it) }
    val container = createModalContainer()
    container.addView(NativeTextView(this).apply {
        // 标题与来源行完全一致，保持 ModalTitleMotion 文字平移。
        text = getString(R.string.player_frame_mode)
        textColor = getColor(R.color.colorTextDark)
        textSize = 17f
        setLineSpacing(4 * density, 1f)
    }, NativeLinearLayout.LayoutParams(-1, -2).apply { bottomMargin = (8 * density).toInt() })

    if (capabilities != null) {
        val archLabel = frameInterpolationArchitectureLabel(capabilities)
        val featureLabel = frameInterpolationAllFeatures(capabilities)
        container.addView(NativeTextView(this).apply {
            text = getString(R.string.player_frame_mode_panel_hint, archLabel, featureLabel)
            textColor = getColor(R.color.colorTextGray)
            textSize = 12f
            setLineSpacing(4 * density, 1f)
        }, NativeLinearLayout.LayoutParams(-1, -2).apply { bottomMargin = (12 * density).toInt() })
    }

    val candidates = if (capabilities != null) {
        FrameInterpolationMode.supportedCandidates(capabilities)
    } else {
        emptyList()
    }
    val effectiveSelected = FrameInterpolationMode.resolveCandidate(currentMode, candidates)
    val rows = NativeLinearLayout(this).apply { orientation = NativeLinearLayout.VERTICAL }

    fun persistMode(mode: FrameInterpolationMode): Boolean {
        if (!savePlayerStringPreference(
                FeaturePreferences.PLAYER_FRAME_INTERPOLATION_MODE,
                mode.wireValue,
                "write frame interpolation mode failed"
            )
        ) {
            toast(getString(R.string.player_codec_setting_save_failed))
            return false
        }
        onSaved(mode.wireValue)
        return true
    }

    val pluginGateSnapshot = pluginSnapshot?.takeIf { !it.isTransientError && !it.allowsFeatureSelection }
    val rifePluginNotReady = when {
        pluginSnapshot == null -> !modelReady
        pluginSnapshot.isTransientError -> false
        else -> !pluginSnapshot.allowsFeatureSelection
    }
    val rifeAbiUnsupported = pluginGateSnapshot?.state == MediaPluginUiState.ABI_UNSUPPORTED
    val rifeCanGuidePlugin = rifePluginNotReady && !rifeAbiUnsupported

    if (candidates.isEmpty()) {
        val (message, showRetry, showPluginAction) = when {
            pluginGateSnapshot != null -> {
                val versionSuffix = pluginGateSnapshot.versionName
                    ?.takeIf { it.isNotBlank() }
                    ?.let { " ($it)" }
                    .orEmpty()
                when (pluginGateSnapshot.state) {
                    MediaPluginUiState.ABI_UNSUPPORTED -> Triple(
                        getString(
                            R.string.player_frame_plugin_abi_unsupported,
                            pluginGateSnapshot.runtimeAbi ?: "unknown"
                        ),
                        false,
                        false
                    )
                    MediaPluginUiState.DISABLED -> Triple(
                        getString(R.string.player_frame_plugin_disabled, versionSuffix),
                        false,
                        true
                    )
                    MediaPluginUiState.QUARANTINED -> Triple(
                        getString(
                            R.string.player_frame_plugin_quarantined,
                            pluginGateSnapshot.quarantineReason?.name ?: "UNKNOWN"
                        ),
                        false,
                        true
                    )
                    MediaPluginUiState.NOT_INSTALLED,
                    MediaPluginUiState.READY,
                    MediaPluginUiState.INSTALLED_RESTART_REQUIRED -> Triple(
                        getString(R.string.player_frame_mode_plugin_required_summary),
                        false,
                        true
                    )
                }
            }
            probeResult is FrameGpuProbeResult.RestartRequired -> Triple(
                getString(R.string.player_frame_mode_restart_module_dialog),
                false,
                false
            )
            probeResult is FrameGpuProbeResult.TransientFailure -> Triple(
                getString(
                    R.string.player_frame_mode_probe_failed_dialog,
                    probeResult.reason.ifBlank { "unknown" }
                ),
                onRetryProbe != null,
                false
            )
            pluginSnapshot?.isTransientError == true -> Triple(
                getString(
                    R.string.player_frame_mode_probe_failed_dialog,
                    pluginSnapshot.inspectError.orEmpty().ifBlank { "inspect_error" }
                ),
                onRetryProbe != null,
                false
            )
            probeResult is FrameGpuProbeResult.PluginUnavailable -> Triple(
                getString(R.string.player_frame_mode_plugin_required_summary),
                false,
                true
            )
            else -> Triple(
                getString(R.string.player_frame_mode_unavailable_dialog),
                onRetryProbe != null,
                false
            )
        }
        rows.addView(NativeTextView(this).apply {
            text = message
            textColor = getColor(R.color.colorTextGray)
            textSize = 13f
            setLineSpacing(4 * density, 1f)
        }, NativeLinearLayout.LayoutParams(-1, -2))
        if (showRetry && onRetryProbe != null) {
            rows.addView(
                createGitHubMenuRow(
                    title = getString(R.string.player_frame_mode_probe_retry),
                    subtitle = "",
                    highlight = false
                ) {
                    dismissWithAnimation(dialog, container) { onRetryProbe() }
                },
                NativeLinearLayout.LayoutParams(-1, -2).apply { topMargin = (10 * density).toInt() }
            )
        }
        if (showPluginAction) {
            rows.addView(
                createGitHubMenuRow(
                    title = getString(R.string.player_frame_mode_download_model_action),
                    subtitle = getString(R.string.player_frame_mode_download_model_tip),
                    highlight = false
                ) {
                    dismissWithAnimation(dialog, container) { onRequestDownloadModel() }
                },
                NativeLinearLayout.LayoutParams(-1, -2).apply { topMargin = (10 * density).toInt() }
            )
        }
    } else if (capabilities != null) {
        candidates.forEachIndexed { index, mode ->
            val marginParams = NativeLinearLayout.LayoutParams(-1, -2).apply {
                if (index > 0) topMargin = (6 * density).toInt()
            }
            val row = when (mode) {
                FrameInterpolationMode.QCOM -> createGitHubMenuRow(
                    title = getString(R.string.player_frame_mode_qcom_title),
                    subtitle = getString(
                        R.string.player_frame_mode_qcom_subtitle,
                        frameInterpolationQcomFeatures(capabilities)
                    ),
                    highlight = mode == effectiveSelected
                ) {
                    if (persistMode(mode)) dismissWithAnimation(dialog, container) {}
                }
                FrameInterpolationMode.RIFE -> {
                    val rifeFeatures = frameInterpolationRifeFeatures(capabilities)
                    when {
                        !rifePluginNotReady -> createGitHubMenuRow(
                            title = getString(R.string.player_frame_mode_rife_title),
                            subtitle = getString(R.string.player_frame_mode_rife_subtitle_ready, rifeFeatures),
                            highlight = mode == effectiveSelected
                        ) {
                            if (persistMode(mode)) dismissWithAnimation(dialog, container) {}
                        }
                        rifeAbiUnsupported -> createGitHubMenuRow(
                            title = getString(R.string.player_frame_mode_rife_title),
                            subtitle = getString(R.string.player_frame_mode_rife_subtitle_missing, rifeFeatures),
                            highlight = mode == effectiveSelected,
                            enabled = false,
                            stateDescription = getString(R.string.player_choice_state_plugin_abi_unsupported),
                            clickActionLabel = null,
                            onClick = null
                        )
                        else -> {
                            val stateDesc = when (pluginGateSnapshot?.state) {
                                MediaPluginUiState.DISABLED -> getString(R.string.player_choice_state_plugin_disabled)
                                else -> getString(R.string.player_choice_state_plugin_required)
                            }
                            createGitHubMenuRow(
                                title = getString(R.string.player_frame_mode_rife_title),
                                subtitle = getString(
                                    R.string.player_frame_mode_rife_subtitle_tap_install,
                                    rifeFeatures
                                ),
                                highlight = mode == effectiveSelected,
                                enabled = false,
                                stateDescription = stateDesc,
                                clickActionLabel = stateDesc,
                                onClick = {
                                    // 软置灰先收起弹窗再跳转插件管理，不改写已存插帧方式偏好。
                                    dismissWithAnimation(dialog, container) { onRequestDownloadModel() }
                                }
                            )
                        }
                    }
                }
            }
            rows.addView(row, marginParams)
        }
        if (rifeCanGuidePlugin && FrameInterpolationMode.RIFE in candidates) {
            rows.addView(
                createGitHubMenuRow(
                    title = getString(R.string.player_frame_mode_download_model_action),
                    subtitle = getString(R.string.player_frame_mode_download_model_tip),
                    highlight = false
                ) {
                    dismissWithAnimation(dialog, container) { onRequestDownloadModel() }
                },
                NativeLinearLayout.LayoutParams(-1, -2).apply { topMargin = (8 * density).toInt() }
            )
        }
    }

    val listCap = modalScrollMaxHeight(360, 0.48f)
    container.addView(MaxHeightScrollView(this, listCap).apply {
        addView(rows, NativeFrameLayout.LayoutParams(-1, -2))
    }, NativeLinearLayout.LayoutParams(-1, -2))
    container.addView(createPanelCloseRow {
        dismissWithAnimation(dialog, container) {}
    }, NativeLinearLayout.LayoutParams(-1, -2).apply { topMargin = (18 * density).toInt() })
    presentModalDialog(dialog, container, anchor)
}

/** 使用百分比整数发布配置；非法输入留在弹窗内，跟随宿主是独立、明确的操作。 */
internal fun MainActivity.showPlayerSpeedDialog(
    longPress: Boolean,
    anchor: View? = null,
    bypassConflictCheck: Boolean = false
) {
    if (!longPress && !bypassConflictCheck && playerSpeedMenuPercents.isNotEmpty()) {
        showPlayerSpeedConflictDialog(openingMenuOptions = false, anchor = anchor)
        return
    }
    val density = resources.displayMetrics.density
    val dialog = Dialog(this).also { installDialogElasticInteraction(it) }
    val container = createModalContainer()
    val current = if (longPress) playerLongPressSpeedPercent else playerDefaultSpeedPercent
    container.addView(NativeTextView(this).apply {
        text = getString(if (longPress) R.string.player_long_press_speed else R.string.player_default_speed)
        textColor = getColor(R.color.colorTextDark)
        textSize = 17f
    })
    container.addView(NativeTextView(this).apply {
        text = getString(R.string.player_speed_input_tip)
        textColor = getColor(R.color.colorTextGray)
        textSize = 12f
        setLineSpacing(4 * density, 1f)
    }, NativeLinearLayout.LayoutParams(-1, -2).apply { topMargin = (12 * density).toInt() })
    val editor = NativeEditText(this).apply {
        inputType = android.text.InputType.TYPE_CLASS_NUMBER or android.text.InputType.TYPE_NUMBER_FLAG_DECIMAL
        isSingleLine = true
        filters = arrayOf(android.text.InputFilter.LengthFilter(8))
        hint = getString(R.string.player_speed_input_hint)
        if (current != PlayerSpeedConfig.FOLLOW_HOST) setText(PlayerSpeedConfig.formatMultiplier(current))
        setSelection(text.length)
        textColor = getColor(R.color.colorTextDark)
        setHintTextColor(getColor(R.color.colorTextGray))
        textSize = 16f
        setPadding((14 * density).toInt(), (12 * density).toInt(), (14 * density).toInt(), (12 * density).toInt())
        background = RecipeDrawable.forView(
            this,
            DrawingRecipe.of(ShapeSpec.roundRect(Length.dp(14f)), FillSpec.solid(monetColors.surfaceVariant))
        )
    }
    container.addView(editor, NativeLinearLayout.LayoutParams(-1, -2).apply { topMargin = (14 * density).toInt() })
    fun save(percent: Int) {
        val key = if (longPress) FeaturePreferences.PLAYER_LONG_PRESS_SPEED_PERCENT
            else FeaturePreferences.PLAYER_DEFAULT_SPEED_PERCENT
        runCatching {
            prefs().edit {
                putInt(key, percent)
                if (!longPress && percent != PlayerSpeedConfig.FOLLOW_HOST) {
                    putString(FeaturePreferences.PLAYER_SPEED_MENU_PERCENTS, "")
                }
            }
        }.onSuccess {
            if (longPress) {
                playerLongPressSpeedPercent = percent
            } else {
                playerDefaultSpeedPercent = percent
                if (percent != PlayerSpeedConfig.FOLLOW_HOST) {
                    playerSpeedMenuPercents = emptyList()
                }
            }
            updatePlayerSpeedSummaries()
            dismissWithAnimation(dialog, container) {}
        }.onFailure {
            Log.e("BilibiliInnocentLab", "write player speed prefs failed", it)
            editor.error = getString(R.string.player_speed_save_failed)
        }
    }
    container.addView(createGitHubMenuRow(
        title = getString(R.string.player_speed_follow_host),
        subtitle = getString(R.string.player_speed_follow_host_tip),
        highlight = current == PlayerSpeedConfig.FOLLOW_HOST
    ) { save(PlayerSpeedConfig.FOLLOW_HOST) },
        NativeLinearLayout.LayoutParams(-1, -2).apply { topMargin = (12 * density).toInt() })
    val buttons = NativeLinearLayout(this).apply {
        orientation = NativeLinearLayout.HORIZONTAL
        gravity = Gravity.END or Gravity.CENTER_VERTICAL
    }
    listOf(R.string.dialog_cancel, R.string.dialog_confirm).forEach { label ->
        buttons.addView(NativeTextView(this).apply {
            text = getString(label)
            textColor = if (label == R.string.dialog_confirm) monetColors.primary else getColor(R.color.colorTextGray)
            textSize = 15f
            gravity = Gravity.CENTER
            setPadding((20 * density).toInt(), (14 * density).toInt(), (20 * density).toInt(), (14 * density).toInt())
            background = selfRippleBackground(14f)
            isClickable = true
            isFocusable = true
            setOnClickListener {
                if (label == R.string.dialog_cancel) {
                    dismissWithAnimation(dialog, container) {}
                } else {
                    val percent = PlayerSpeedConfig.parseMultiplier(editor.textToString())
                    if (percent == null || percent == PlayerSpeedConfig.FOLLOW_HOST) {
                        editor.error = getString(R.string.player_speed_invalid)
                    } else save(percent)
                }
            }
        })
    }
    container.addView(buttons, NativeLinearLayout.LayoutParams(-1, -2).apply { topMargin = (12 * density).toInt() })
    presentModalDialog(dialog, container, anchor)
}

/**
 * 宿主倍速菜单档位自定义：支持 0.1～8 倍（最多两位小数）的多个档位快捷切换。
 * 与“默认播放倍速”同属普通播放倍速控制，二者互斥；与“长按倍速自定义”互不影响。
 */
internal fun MainActivity.showPlayerSpeedMenuDialog(
    anchor: View? = null,
    bypassConflictCheck: Boolean = false
) {
    if (!bypassConflictCheck && playerDefaultSpeedPercent != PlayerSpeedConfig.FOLLOW_HOST) {
        showPlayerSpeedConflictDialog(openingMenuOptions = true, anchor = anchor)
        return
    }
    val density = resources.displayMetrics.density
    val dialog = Dialog(this).also { installDialogElasticInteraction(it) }
    val container = createModalContainer()
    val current = playerSpeedMenuPercents
    container.addView(NativeTextView(this).apply {
        text = getString(R.string.player_speed_menu)
        textColor = getColor(R.color.colorTextDark)
        textSize = 17f
    })
    container.addView(NativeTextView(this).apply {
        text = getString(R.string.player_speed_menu_input_tip)
        textColor = getColor(R.color.colorTextGray)
        textSize = 12f
        setLineSpacing(4 * density, 1f)
    }, NativeLinearLayout.LayoutParams(-1, -2).apply { topMargin = (12 * density).toInt() })
    val editor = NativeEditText(this).apply {
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        isSingleLine = false
        maxLines = 3
        filters = arrayOf(InputFilter.LengthFilter(PlayerSpeedConfig.MAX_MENU_SPEC_LENGTH))
        hint = getString(R.string.player_speed_menu_input_hint)
        if (current.isNotEmpty()) setText(PlayerSpeedConfig.formatMenuInput(current))
        setSelection(text.length)
        textColor = getColor(R.color.colorTextDark)
        setHintTextColor(getColor(R.color.colorTextGray))
        textSize = 16f
        setPadding((14 * density).toInt(), (12 * density).toInt(), (14 * density).toInt(), (12 * density).toInt())
        background = RecipeDrawable.forView(
            this,
            DrawingRecipe.of(ShapeSpec.roundRect(Length.dp(14f)), FillSpec.solid(monetColors.surfaceVariant))
        )
    }
    container.addView(editor, NativeLinearLayout.LayoutParams(-1, -2).apply { topMargin = (14 * density).toInt() })
    fun save(percents: List<Int>) {
        val encoded = PlayerSpeedConfig.encodeMenuPercents(percents)
        runCatching {
            prefs().edit {
                putString(FeaturePreferences.PLAYER_SPEED_MENU_PERCENTS, encoded)
                if (percents.isNotEmpty()) {
                    putInt(FeaturePreferences.PLAYER_DEFAULT_SPEED_PERCENT, PlayerSpeedConfig.FOLLOW_HOST)
                }
            }
        }.onSuccess {
            playerSpeedMenuPercents = percents
            if (percents.isNotEmpty()) {
                playerDefaultSpeedPercent = PlayerSpeedConfig.FOLLOW_HOST
            }
            updatePlayerSpeedSummaries()
            dismissWithAnimation(dialog, container) {}
        }.onFailure {
            Log.e("BilibiliInnocentLab", "write player speed menu prefs failed", it)
            editor.error = getString(R.string.player_speed_save_failed)
        }
    }
    container.addView(createGitHubMenuRow(
        title = getString(R.string.player_speed_menu_preset_default),
        subtitle = getString(R.string.player_speed_menu_preset_default_tip),
        highlight = false
    ) {
        val template = PlayerSpeedConfig.formatMenuInput(PlayerSpeedConfig.DEFAULT_HOST_MENU_PERCENTS)
        editor.setText(template)
        editor.setSelection(editor.text.length)
        editor.error = null
    }, NativeLinearLayout.LayoutParams(-1, -2).apply { topMargin = (12 * density).toInt() })
    container.addView(createGitHubMenuRow(
        title = getString(R.string.player_speed_follow_host),
        subtitle = getString(R.string.player_speed_follow_host_tip),
        highlight = current.isEmpty()
    ) { save(emptyList()) },
        NativeLinearLayout.LayoutParams(-1, -2).apply { topMargin = (6 * density).toInt() })
    val buttons = NativeLinearLayout(this).apply {
        orientation = NativeLinearLayout.HORIZONTAL
        gravity = Gravity.END or Gravity.CENTER_VERTICAL
    }
    listOf(R.string.dialog_cancel, R.string.dialog_confirm).forEach { label ->
        buttons.addView(NativeTextView(this).apply {
            text = getString(label)
            textColor = if (label == R.string.dialog_confirm) monetColors.primary else getColor(R.color.colorTextGray)
            textSize = 15f
            gravity = Gravity.CENTER
            setPadding((20 * density).toInt(), (14 * density).toInt(), (20 * density).toInt(), (14 * density).toInt())
            background = selfRippleBackground(14f)
            isClickable = true
            isFocusable = true
            setOnClickListener {
                if (label == R.string.dialog_cancel) {
                    dismissWithAnimation(dialog, container) {}
                } else {
                    val parsed = PlayerSpeedConfig.parseMenuMultipliers(editor.textToString())
                    if (parsed.isNullOrEmpty()) {
                        editor.error = getString(R.string.player_speed_menu_invalid)
                    } else save(parsed)
                }
            }
        })
    }
    container.addView(buttons, NativeLinearLayout.LayoutParams(-1, -2).apply { topMargin = (12 * density).toInt() })
    presentModalDialog(dialog, container, anchor)
}

/**
 * 默认播放倍速与倍速菜单档位互斥二级提示弹窗：
 * 当用户已经开启其中一个、又尝试开启另一个时弹出提示，说明二者不能同时开启（不影响长按倍速）。
 */
private fun MainActivity.showPlayerSpeedConflictDialog(
    openingMenuOptions: Boolean,
    anchor: View? = null
) {
    val density = resources.displayMetrics.density
    val dialog = Dialog(this).also { installDialogElasticInteraction(it) }
    val container = createModalContainer()
    container.addView(NativeTextView(this).apply {
        text = getString(R.string.player_speed_conflict_title)
        textColor = getColor(R.color.colorTextDark)
        textSize = 17f
    })
    container.addView(NativeTextView(this).apply {
        text = getString(
            if (openingMenuOptions) R.string.player_speed_conflict_menu_vs_default_message
            else R.string.player_speed_conflict_default_vs_menu_message
        )
        textColor = getColor(R.color.colorTextGray)
        textSize = 13f
        setLineSpacing(4 * density, 1f)
    }, NativeLinearLayout.LayoutParams(-1, -2).apply { topMargin = (12 * density).toInt() })
    container.addView(createGitHubMenuRow(
        title = getString(
            if (openingMenuOptions) R.string.player_speed_conflict_switch_to_menu
            else R.string.player_speed_conflict_switch_to_default
        ),
        subtitle = getString(
            if (openingMenuOptions) R.string.player_speed_conflict_switch_to_menu_tip
            else R.string.player_speed_conflict_switch_to_default_tip
        ),
        highlight = true
    ) {
        // 确认切换后先编辑，最终保存时再在同一个 Editor 内清除冲突项；取消编辑不丢失旧配置。
        dismissWithAnimation(dialog, container) {
            if (openingMenuOptions) {
                showPlayerSpeedMenuDialog(anchor = anchor, bypassConflictCheck = true)
            } else {
                showPlayerSpeedDialog(longPress = false, anchor = anchor, bypassConflictCheck = true)
            }
        }
    }, NativeLinearLayout.LayoutParams(-1, -2).apply { topMargin = (14 * density).toInt() })
    container.addView(createPanelCloseRow {
        dismissWithAnimation(dialog, container) {}
    }, NativeLinearLayout.LayoutParams(-1, -2).apply { topMargin = (14 * density).toInt() })
    presentModalDialog(dialog, container, anchor)
}

/** 评论最低等级选择：沿用播放器画质选择器的模态菜单与进退场动画。 */
internal fun MainActivity.showCommentMinLevelDialog(anchor: View? = null) {
    val density = resources.displayMetrics.density
    val dialog = Dialog(this).also { installDialogElasticInteraction(it) }
    val container = createModalContainer()

    container.addView(
        NativeTextView(this).apply {
            // 复用来源行标题（文字平移要求）；`comment_min_level_dialog_title` 仍留着，
            // 它是 SettingsCatalog 里这一项的 labelRes，两者用途不同。
            text = getString(R.string.comment_min_level_filter)
            textColor = getColor(R.color.colorTextDark)
            textSize = 17f
            setLineSpacing(4 * density, 1f)
        },
        NativeLinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = (12 * density).toInt() }
    )

    val options = NativeLinearLayout(this).apply {
        orientation = NativeLinearLayout.VERTICAL
    }
    (1..6).forEachIndexed { index, level ->
        options.addView(
            createGitHubMenuRow(
                title = getString(R.string.comment_level_value, level),
                subtitle = getString(R.string.comment_min_level_option_tip, level),
                highlight = level == commentMinLevel
            ) {
                runCatching {
                    prefs().edit {
                        putInt(FeaturePreferences.COMMENT_MIN_LEVEL, level)
                    }
                }.onSuccess {
                    commentMinLevel = level
                    commentLevelSummaryView?.text = getString(
                        R.string.comment_min_level_current,
                        level
                    )
                    dismissWithAnimation(dialog, container) {}
                }.onFailure { throwable ->
                    Log.e(
                        "BilibiliInnocentLab",
                        "write comment minimum level prefs failed",
                        throwable
                    )
                    toast(getString(R.string.player_speed_save_failed))
                }
            },
            NativeLinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { if (index > 0) topMargin = (4 * density).toInt() }
        )
    }
    container.addView(
        MaxHeightScrollView(this, modalScrollMaxHeight(380, 0.48f)).apply {
            isFillViewport = false
            overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
            addView(
                options,
                NativeFrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                )
            )
        },
        NativeLinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        )
    )

    val closeRow = NativeLinearLayout(this).apply {
        orientation = NativeLinearLayout.HORIZONTAL
        gravity = Gravity.END or Gravity.CENTER_VERTICAL
    }
    closeRow.addView(
        NativeTextView(this).apply {
            text = getString(R.string.dialog_close)
            textColor = getColor(R.color.colorTextGray)
            textSize = 15f
            gravity = Gravity.CENTER
            setPadding(
                (20 * density).toInt(),
                (11 * density).toInt(),
                (20 * density).toInt(),
                (11 * density).toInt()
            )
            background = selfRippleBackground(14f)
            isClickable = true
            isFocusable = true
            setOnClickListener { dismissWithAnimation(dialog, container) {} }
        }
    )
    container.addView(
        closeRow,
        NativeLinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = (18 * density).toInt() }
    )
    presentModalDialog(dialog, container, anchor)
}

/** 弹幕权重阈值选择；与评论等级选择共用同一套弹窗结构与关闭动画。 */
internal fun MainActivity.showDanmakuWeightDialog(anchor: View? = null) {
    val density = resources.displayMetrics.density
    val dialog = Dialog(this).also { installDialogElasticInteraction(it) }
    val container = createModalContainer()

    container.addView(
        NativeTextView(this).apply {
            // 同上：复用来源行标题；`danmaku_weight_dialog_title` 是 SettingsCatalog 的 labelRes。
            text = getString(R.string.danmaku_weight_filter)
            textColor = getColor(R.color.colorTextDark)
            textSize = 17f
            setLineSpacing(4 * density, 1f)
        },
        NativeLinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = (12 * density).toInt() }
    )

    val options = NativeLinearLayout(this).apply {
        orientation = NativeLinearLayout.VERTICAL
    }
    (DanmakuPurifyPolicy.MIN_WEIGHT..DanmakuPurifyPolicy.MAX_WEIGHT)
        .forEachIndexed { index, weight ->
            options.addView(
                createGitHubMenuRow(
                    title = getString(R.string.danmaku_weight_value, weight),
                    subtitle = getString(R.string.danmaku_weight_option_tip, weight),
                    highlight = weight == danmakuWeightMinimum
                ) {
                    runCatching {
                        prefs().edit {
                            putInt(
                                FeaturePreferences.DANMAKU_WEIGHT_FILTER_MINIMUM,
                                weight
                            )
                        }
                    }.onSuccess {
                        danmakuWeightMinimum = weight
                        danmakuWeightSummaryView?.text = getString(
                            R.string.danmaku_weight_current,
                            weight
                        )
                        dismissWithAnimation(dialog, container) {}
                    }.onFailure { throwable ->
                        Log.e(
                            "BilibiliInnocentLab",
                            "write danmaku weight prefs failed",
                            throwable
                        )
                        toast(getString(R.string.player_speed_save_failed))
                    }
                },
                NativeLinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { if (index > 0) topMargin = (4 * density).toInt() }
            )
        }
    container.addView(
        MaxHeightScrollView(this, modalScrollMaxHeight(380, 0.48f)).apply {
            isFillViewport = false
            overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
            addView(
                options,
                NativeFrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                )
            )
        },
        NativeLinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        )
    )

    val closeRow = NativeLinearLayout(this).apply {
        orientation = NativeLinearLayout.HORIZONTAL
        gravity = Gravity.END or Gravity.CENTER_VERTICAL
    }
    closeRow.addView(
        NativeTextView(this).apply {
            text = getString(R.string.dialog_close)
            textColor = getColor(R.color.colorTextGray)
            textSize = 15f
            gravity = Gravity.CENTER
            setPadding(
                (20 * density).toInt(),
                (11 * density).toInt(),
                (20 * density).toInt(),
                (11 * density).toInt()
            )
            background = selfRippleBackground(14f)
            isClickable = true
            isFocusable = true
            setOnClickListener { dismissWithAnimation(dialog, container) {} }
        }
    )
    container.addView(
        closeRow,
        NativeLinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = (18 * density).toInt() }
    )
    presentModalDialog(dialog, container, anchor)
}

private fun MainActivity.updatePlayerQualitySummary() {
    playerQualitySummaryView?.text = getString(
        R.string.player_default_quality_current,
        playerQualityLabel(playerDefaultQualityQn)
    )
}

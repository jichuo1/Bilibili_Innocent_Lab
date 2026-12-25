// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.Bilibili_Innocent_Lab.xposedmodule.ui.activity

import android.widget.LinearLayout as NativeLinearLayout
import android.widget.TextView as NativeTextView
import com.Bilibili_Innocent_Lab.xposedmodule.R
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.FeaturePreferences
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.visual.VisualAntiFlickerMode
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.visual.VisualSrConfig
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.visual.VisualSrMode
import com.Bilibili_Innocent_Lab.xposedmodule.settings.ModuleUiSettings
import io.github.jichuo1.meguviz.android.extensions.textColor
import io.github.jichuo1.meguviz.android.extensions.updatePadding
import com.Bilibili_Innocent_Lab.xposedmodule.ui.meguviz.LinearSettingsScope

/**
 * 播放页「视觉增强 · 画质超分」：本体内置纯 GLES 3.0 着色器（Anime4K 去噪超分 + AMD FSR 1.0 + T1-Fast 时域抗闪），
 * 零原生 `.so` 依赖、开箱即用；并与下方插帧插件在统一渲染底座内零拷贝串联。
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

        val enhance1080pKey = FeaturePreferences.PLAYER_SUPER_RESOLUTION_ENHANCE_1080P
        materialSwitch(
            key = "PlayerSuperResolutionPresenter:enhance1080p",
            lparams = params(widthMatchParent = true) {
                topMargin = 8.dp
                bottomMargin = 2.dp
            }
        ) {
            bindFavoriteSwitch(this, enhance1080pKey)
            bindSettingDestination(this, enhance1080pKey)
            text = stringResource(R.string.player_super_resolution_enhance_1080p)
            isAllCaps = false
            textColor = colorResource(R.color.colorTextGray)
            textSize = 15f
            isChecked = uiSettings.bool(enhance1080pKey)
            setOnCheckedChangeListener { button, checked -> applyModeledToggle(enhance1080pKey, checked, button) }
        }
        textView(
            key = "PlayerSuperResolutionPresenter:enhance1080pSummary",
            lparams = params(widthMatchParent = true)
        ) {
            bindSettingDependency(this, "player.super_resolution.enhance_1080p")
            alpha = 0.6f
            setLineSpacing(6f, 1f)
            text = stringResource(R.string.player_super_resolution_enhance_1080p_summary)
            textColor = colorResource(R.color.colorTextDark)
            textSize = 12f
        }

        val modeKey = FeaturePreferences.PLAYER_SUPER_RESOLUTION_MODE
        var currentMode = VisualSrMode.fromWire(uiSettings.string(modeKey))
        var modeSummary: NativeTextView? = null
        fun modeLabel(mode: VisualSrMode): String = when (mode) {
            VisualSrMode.ANIME -> getString(R.string.player_super_resolution_mode_anime)
            VisualSrMode.LIVE -> getString(R.string.player_super_resolution_mode_live)
        }
        fun refreshModeSummary() {
            modeSummary?.text = getString(R.string.player_super_resolution_mode_summary, modeLabel(currentMode))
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
                bindSettingDependency(this, "player.super_resolution.mode")
                setOnClickListener { anchor ->
                    if (!isEnabled) return@setOnClickListener
                    showSuperResolutionModeDialog(currentMode, anchor) { saved ->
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
                setLineSpacing(6f, 1f)
                modeSummary = this
                refreshModeSummary()
            }
        }

        val antiFlickerKey = FeaturePreferences.PLAYER_SUPER_RESOLUTION_ANTI_FLICKER
        var currentAntiFlicker = VisualAntiFlickerMode.fromWire(uiSettings.string(antiFlickerKey))
        var antiFlickerSummary: NativeTextView? = null
        fun antiFlickerLabel(mode: VisualAntiFlickerMode): String = when (mode) {
            VisualAntiFlickerMode.OFF -> getString(R.string.player_super_resolution_anti_flicker_off)
            VisualAntiFlickerMode.STANDARD -> getString(R.string.player_super_resolution_anti_flicker_standard)
            VisualAntiFlickerMode.STRONG -> getString(R.string.player_super_resolution_anti_flicker_strong)
        }
        fun refreshAntiFlickerSummary() {
            antiFlickerSummary?.text = getString(
                R.string.player_super_resolution_anti_flicker_summary,
                antiFlickerLabel(currentAntiFlicker)
            )
        }

        linearLayout(
            key = "PlayerSuperResolutionPresenter:antiFlicker",
            lparams = params(widthMatchParent = true) { topMargin = 8.dp },
            init = {
                orientation = NativeLinearLayout.VERTICAL
                background = selfRippleBackground(10f)
                updatePadding(horizontal = 0.dp, vertical = 9.dp)
                isClickable = true
                isFocusable = true
                bindSettingDestination(this, antiFlickerKey)
                bindSettingDependency(this, "player.super_resolution.anti_flicker")
                setOnClickListener { anchor ->
                    if (!isEnabled) return@setOnClickListener
                    showSuperResolutionAntiFlickerDialog(currentAntiFlicker, anchor) { saved ->
                        currentAntiFlicker = saved
                        refreshAntiFlickerSummary()
                    }
                }
            }
        ) {
            textView(key = "PlayerSuperResolutionPresenter:antiFlickerTitle", lparams = params(widthMatchParent = true)) {
                text = stringResource(R.string.player_super_resolution_anti_flicker)
                textColor = colorResource(R.color.colorTextGray)
                textSize = 15f
            }
            textView(
                key = "PlayerSuperResolutionPresenter:antiFlickerSummary",
                lparams = params(widthMatchParent = true) { topMargin = 5.dp }
            ) {
                alpha = 0.6f
                textColor = colorResource(R.color.colorTextDark)
                textSize = 12f
                setLineSpacing(6f, 1f)
                antiFlickerSummary = this
                refreshAntiFlickerSummary()
            }
        }

        val sharpnessKey = FeaturePreferences.PLAYER_SUPER_RESOLUTION_SHARPNESS
        var currentSharpness = uiSettings.int(sharpnessKey)
            .takeIf { it in VisualSrConfig.SHARPNESS_PRESETS } ?: VisualSrConfig.DEFAULT_SHARPNESS
        var sharpnessSummary: NativeTextView? = null
        fun sharpnessLabel(value: Int): String = if (value <= 0) {
            getString(R.string.player_super_resolution_sharpness_off)
        } else {
            getString(R.string.player_super_resolution_sharpness_value, value)
        }
        fun refreshSharpnessSummary() {
            sharpnessSummary?.text = getString(
                R.string.player_super_resolution_sharpness_summary,
                sharpnessLabel(currentSharpness)
            )
        }

        linearLayout(
            key = "PlayerSuperResolutionPresenter:sharpness",
            lparams = params(widthMatchParent = true) { topMargin = 8.dp },
            init = {
                orientation = NativeLinearLayout.VERTICAL
                background = selfRippleBackground(10f)
                updatePadding(horizontal = 0.dp, vertical = 9.dp)
                isClickable = true
                isFocusable = true
                bindSettingDestination(this, sharpnessKey)
                bindSettingDependency(this, "player.super_resolution.sharpness")
                setOnClickListener { anchor ->
                    if (!isEnabled) return@setOnClickListener
                    showSuperResolutionSharpnessDialog(currentSharpness, anchor) { saved ->
                        currentSharpness = saved
                        refreshSharpnessSummary()
                    }
                }
            }
        ) {
            textView(key = "PlayerSuperResolutionPresenter:sharpnessTitle", lparams = params(widthMatchParent = true)) {
                text = stringResource(R.string.player_super_resolution_sharpness)
                textColor = colorResource(R.color.colorTextGray)
                textSize = 15f
            }
            textView(
                key = "PlayerSuperResolutionPresenter:sharpnessSummary",
                lparams = params(widthMatchParent = true) { topMargin = 5.dp }
            ) {
                alpha = 0.6f
                textColor = colorResource(R.color.colorTextDark)
                textSize = 12f
                setLineSpacing(6f, 1f)
                sharpnessSummary = this
                refreshSharpnessSummary()
            }
        }

        textView(
            key = "PlayerSuperResolutionPresenter:tip",
            lparams = params(widthMatchParent = true) { topMargin = 8.dp }
        ) {
            alpha = 0.6f
            setLineSpacing(6f, 1f)
            text = stringResource(R.string.player_super_resolution_tip)
            textColor = colorResource(R.color.colorTextDark)
            textSize = 12f
        }
    }
}

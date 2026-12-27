// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.Bilibili_Innocent_Lab.xposedmodule.ui.activity

import android.widget.LinearLayout as NativeLinearLayout
import android.widget.TextView as NativeTextView
import com.Bilibili_Innocent_Lab.xposedmodule.R
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.FeaturePreferences
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.visual.VisualSrMode
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.visual.VisualSrQualityTier
import com.Bilibili_Innocent_Lab.xposedmodule.settings.ModuleUiSettings
import com.Bilibili_Innocent_Lab.xposedmodule.ui.meguviz.LinearSettingsScope
import io.github.jichuo1.meguviz.android.extensions.textColor
import io.github.jichuo1.meguviz.android.extensions.updatePadding

/**
 * 播放页「画质增强」设置区：收敛为 1 开关 + 2 选项（画质偏好、增强策略）。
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
                bindSettingDependency(this, "player.super_resolution.quality")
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
                setLineSpacing(6f, 1f)
                qualitySummary = this
                refreshQualitySummary()
            }
        }

        val modeKey = FeaturePreferences.PLAYER_SUPER_RESOLUTION_MODE
        var currentMode = VisualSrMode.fromWire(uiSettings.string(modeKey))
        var modeSummary: NativeTextView? = null
        fun modeLabel(mode: VisualSrMode): String = when (mode) {
            VisualSrMode.AUTO -> getString(R.string.player_super_resolution_mode_auto)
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

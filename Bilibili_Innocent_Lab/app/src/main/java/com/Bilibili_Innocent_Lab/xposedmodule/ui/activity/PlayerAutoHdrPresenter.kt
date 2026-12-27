// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.Bilibili_Innocent_Lab.xposedmodule.ui.activity

import android.os.Build
import android.view.Display
import android.widget.LinearLayout as NativeLinearLayout
import android.widget.TextView as NativeTextView
import com.Bilibili_Innocent_Lab.xposedmodule.R
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.FeaturePreferences
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.visual.VisualHdrCapabilities
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.visual.VisualHdrScope
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.visual.VisualHdrStrength
import com.Bilibili_Innocent_Lab.xposedmodule.settings.ModuleUiSettings
import com.Bilibili_Innocent_Lab.xposedmodule.settings.backup.SettingsCatalog
import com.Bilibili_Innocent_Lab.xposedmodule.ui.meguviz.LinearSettingsScope
import io.github.jichuo1.meguviz.android.extensions.textColor
import io.github.jichuo1.meguviz.android.extensions.updatePadding

/**
 * 播放页「自动 HDR」设置区：1 开关 + 2 选项（生效场景、增强强度），
 * 并按生命周期同步外部 SharedPreferences 变更，避免备份恢复后摘要陈旧；
 * 非 HDR 屏幕仅展示温和只读提示（零 EGL 查询），不禁用开关也不影响备份恢复。
 */
internal fun MainActivity.playerAutoHdrSettingsRows(
    performer: LinearSettingsScope,
    uiSettings: ModuleUiSettings
) {
    with(performer) {
        textView(
            key = "PlayerAutoHdrPresenter:title",
            lparams = params(widthMatchParent = true) {
                topMargin = AdvancedSubsectionStyle.TOP_MARGIN_DP.dp
                bottomMargin = AdvancedSubsectionStyle.BOTTOM_MARGIN_DP.dp
            }
        ) {
            text = stringResource(R.string.player_visual_auto_hdr_title)
            applyAdvancedSubsectionStyle()
        }

        val enabledKey = FeaturePreferences.PLAYER_AUTO_HDR
        materialSwitch(
            key = "PlayerAutoHdrPresenter:enabled",
            lparams = params(widthMatchParent = true) {
                topMargin = 12.dp
                bottomMargin = 5.dp
            }
        ) {
            bindFavoriteSwitch(this, enabledKey, directToggle = true)
            bindSettingDestination(this, enabledKey)
            text = stringResource(R.string.player_auto_hdr)
            isAllCaps = false
            textColor = colorResource(R.color.colorTextGray)
            textSize = 15f
            isChecked = uiSettings.bool(enabledKey)
            setOnCheckedChangeListener { button, checked -> applyModeledToggle(enabledKey, checked, button) }
        }

        val displayId = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            display?.displayId ?: Display.DEFAULT_DISPLAY
        } else {
            Display.DEFAULT_DISPLAY
        }
        if (!VisualHdrCapabilities.displaySupportsHdr(this@playerAutoHdrSettingsRows, displayId)) {
            textView(
                key = "PlayerAutoHdrPresenter:displayUnsupportedHint",
                lparams = params(widthMatchParent = true) { topMargin = 4.dp }
            ) {
                alpha = 0.6f
                setLineSpacing(3.dp.toFloat(), 1f)
                text = stringResource(R.string.player_auto_hdr_display_unsupported_hint)
                textColor = colorResource(R.color.colorTextDark)
                textSize = 12f
            }
        }

        val scopeKey = FeaturePreferences.PLAYER_AUTO_HDR_SCOPE
        var currentScope = VisualHdrScope.fromWire(uiSettings.string(scopeKey))
        var scopeSummary: NativeTextView? = null
        fun scopeLabel(scope: VisualHdrScope): String = when (scope) {
            VisualHdrScope.FULLSCREEN_ONLY -> getString(R.string.player_auto_hdr_scope_fullscreen)
            VisualHdrScope.ALL -> getString(R.string.player_auto_hdr_scope_all)
        }
        fun refreshScopeSummary() {
            scopeSummary?.text = getString(R.string.player_auto_hdr_scope_summary, scopeLabel(currentScope))
        }

        linearLayout(
            key = "PlayerAutoHdrPresenter:scope",
            lparams = params(widthMatchParent = true) { topMargin = 8.dp },
            init = {
                orientation = NativeLinearLayout.VERTICAL
                background = selfRippleBackground(10f)
                updatePadding(horizontal = 0.dp, vertical = 9.dp)
                isClickable = true
                isFocusable = true
                bindSettingDestination(this, scopeKey)
                bindSettingDependency(this, SettingsCatalog.ID_PLAYER_AUTO_HDR_SCOPE)
                setOnClickListener { anchor ->
                    if (!isEnabled) return@setOnClickListener
                    showAutoHdrScopeDialog(currentScope, anchor) { saved ->
                        currentScope = saved
                        refreshScopeSummary()
                    }
                }
            }
        ) {
            textView(key = "PlayerAutoHdrPresenter:scopeTitle", lparams = params(widthMatchParent = true)) {
                text = stringResource(R.string.player_auto_hdr_scope)
                textColor = colorResource(R.color.colorTextGray)
                textSize = 15f
            }
            textView(
                key = "PlayerAutoHdrPresenter:scopeSummary",
                lparams = params(widthMatchParent = true) { topMargin = 5.dp }
            ) {
                alpha = 0.6f
                textColor = colorResource(R.color.colorTextDark)
                textSize = 12f
                setLineSpacing(3.dp.toFloat(), 1f)
                scopeSummary = this
                refreshScopeSummary()
            }
        }

        val strengthKey = FeaturePreferences.PLAYER_AUTO_HDR_STRENGTH
        var currentStrength = VisualHdrStrength.fromWire(uiSettings.string(strengthKey))
        var strengthSummary: NativeTextView? = null
        fun strengthLabel(strength: VisualHdrStrength): String = when (strength) {
            VisualHdrStrength.GENTLE -> getString(R.string.player_auto_hdr_strength_gentle)
            VisualHdrStrength.STANDARD -> getString(R.string.player_auto_hdr_strength_standard)
            VisualHdrStrength.VIVID -> getString(R.string.player_auto_hdr_strength_vivid)
        }
        fun refreshStrengthSummary() {
            strengthSummary?.text = getString(R.string.player_auto_hdr_strength_summary, strengthLabel(currentStrength))
        }

        linearLayout(
            key = "PlayerAutoHdrPresenter:strength",
            lparams = params(widthMatchParent = true) { topMargin = 8.dp },
            init = {
                orientation = NativeLinearLayout.VERTICAL
                background = selfRippleBackground(10f)
                updatePadding(horizontal = 0.dp, vertical = 9.dp)
                isClickable = true
                isFocusable = true
                bindSettingDestination(this, strengthKey)
                bindSettingDependency(this, SettingsCatalog.ID_PLAYER_AUTO_HDR_STRENGTH)
                setOnClickListener { anchor ->
                    if (!isEnabled) return@setOnClickListener
                    showAutoHdrStrengthDialog(currentStrength, anchor) { saved ->
                        currentStrength = saved
                        refreshStrengthSummary()
                    }
                }
            }
        ) {
            textView(key = "PlayerAutoHdrPresenter:strengthTitle", lparams = params(widthMatchParent = true)) {
                text = stringResource(R.string.player_auto_hdr_strength)
                textColor = colorResource(R.color.colorTextGray)
                textSize = 15f
            }
            textView(
                key = "PlayerAutoHdrPresenter:strengthSummary",
                lparams = params(widthMatchParent = true) { topMargin = 5.dp }
            ) {
                alpha = 0.6f
                textColor = colorResource(R.color.colorTextDark)
                textSize = 12f
                setLineSpacing(3.dp.toFloat(), 1f)
                strengthSummary = this
                refreshStrengthSummary()
            }
        }

        textView(
            key = "PlayerAutoHdrPresenter:tip",
            lparams = params(widthMatchParent = true) { topMargin = 8.dp }
        ) {
            alpha = 0.6f
            setLineSpacing(3.dp.toFloat(), 1f)
            text = stringResource(R.string.player_auto_hdr_tip)
            textColor = colorResource(R.color.colorTextDark)
            textSize = 12f
            bindVisualPickerPreferenceSync(
                anchorView = this,
                observedKeys = setOf(scopeKey, strengthKey)
            ) { source ->
                currentScope = VisualHdrScope.fromWire(
                    source.getString(scopeKey, VisualHdrScope.DEFAULT_WIRE_VALUE)
                )
                currentStrength = VisualHdrStrength.fromWire(
                    source.getString(strengthKey, VisualHdrStrength.DEFAULT_WIRE_VALUE)
                )
                refreshScopeSummary()
                refreshStrengthSummary()
            }
        }
    }
}

// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

@file:Suppress("SetTextI18n")

package com.Bilibili_Innocent_Lab.xposedmodule.ui.activity

import com.Bilibili_Innocent_Lab.xposedmodule.ui.meguviz.LinearSettingsScope
import com.Bilibili_Innocent_Lab.xposedmodule.ui.meguviz.summaryRow
import com.Bilibili_Innocent_Lab.xposedmodule.ui.meguviz.switchRow

import android.graphics.Typeface
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import androidx.core.view.setPadding
import androidx.core.view.updatePadding
import com.Bilibili_Innocent_Lab.xposedmodule.R
import com.Bilibili_Innocent_Lab.xposedmodule.settings.backup.SettingsCatalog
import io.github.jichuo1.meguviz.android.extensions.textColor
import io.github.jichuo1.meguviz.android.extensions.updatePadding
import com.Bilibili_Innocent_Lab.xposedmodule.settings.ModuleUiSettings
import com.Bilibili_Innocent_Lab.xposedmodule.settings.prefs
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.FeaturePreferences
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.CloudKeyFreezeRules
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.ExactRuleSetCodec
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.TidBlocklistCodec
import android.widget.LinearLayout as NativeLinearLayout
import androidx.core.content.edit
import com.Bilibili_Innocent_Lab.xposedmodule.ui.activity.MainActivity.AdvancedSettingsCategory

/** 进阶增强 · ENHANCE_SYSTEM 分类；标题即 marker，必须是本组第一个子控件。 */
internal fun MainActivity.enhanceSystemCategory(scope: LinearSettingsScope) = with(scope) {
    advancedCategoryTitle(AdvancedSettingsCategory.ENHANCE_SYSTEM) {
        advancedCategoryMarkers[AdvancedSettingsCategory.ENHANCE_SYSTEM] = this
        alpha = 0.9f
        text = stringResource(R.string.advanced_enhance_system)
        textColor = monetColors.primary
        textSize = 12f
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    }
    materialSwitch(key = "EnhanceSettingsSections:47", lparams = params(widthMatchParent = true) { topMargin = 12.dp; bottomMargin = 5.dp }) {
        bindFavoriteSwitch(this, FeaturePreferences.BRAND_SPLASH_SKIP, directToggle = true)
        text = stringResource(R.string.brand_splash_skip)
        isAllCaps = false
        textColor = colorResource(R.color.colorTextGray)
        textSize = 15f
        isChecked = brandSplashSkip
        setOnCheckedChangeListener { button, checked ->
            applyModeledToggle(FeaturePreferences.BRAND_SPLASH_SKIP, checked, button)
        }
    }
    textView(key = "EnhanceSettingsSections:63", lparams = params(widthMatchParent = true)) {
        alpha = 0.6f
        setLineSpacing(6f, 1f)
        text = stringResource(R.string.brand_splash_skip_tip)
        textColor = colorResource(R.color.colorTextDark)
        textSize = 12f
    }
    materialSwitch(key = "EnhanceSettingsSections:70",
        lparams = params(widthMatchParent = true) {
            topMargin = 12.dp
            bottomMargin = 5.dp
        }
    ) {
        bindFavoriteSwitch(this, FeaturePreferences.SYSTEM_MEDIA_NOTIFICATION, directToggle = true)
        text = stringResource(R.string.system_media_notification)
        isAllCaps = false
        textColor = colorResource(R.color.colorTextGray)
        textSize = 15f
        isChecked = systemMediaNotification
        setOnCheckedChangeListener { button, checked ->
            applyModeledToggle(FeaturePreferences.SYSTEM_MEDIA_NOTIFICATION, checked, button)
        }
    }
    textView(key = "EnhanceSettingsSections:100",
        lparams = params(widthMatchParent = true)
    ) {
        alpha = 0.6f
        setLineSpacing(6f, 1f)
        text = stringResource(R.string.system_media_notification_tip)
        textColor = colorResource(R.color.colorTextDark)
        textSize = 12f
    }
    materialSwitch(key = "EnhanceSettingsSections:1120",
        lparams = params(widthMatchParent = true) {
            topMargin = 12.dp
            bottomMargin = 5.dp
        }
    ) {
        bindFavoriteSwitch(this, FeaturePreferences.HOME_FRAME_LEGACY_LOCK, directToggle = true)
        text = stringResource(R.string.home_frame_legacy_lock)
        isAllCaps = false
        textColor = colorResource(R.color.colorTextGray)
        textSize = 15f
        isChecked = homeFrameLegacyLock
        setOnCheckedChangeListener { button, checked ->
            applyModeledToggle(FeaturePreferences.HOME_FRAME_LEGACY_LOCK, checked, button)
        }
    }
    textView(key = "EnhanceSettingsSections:1121",
        lparams = params(widthMatchParent = true)
    ) {
        alpha = 0.6f
        setLineSpacing(6f, 1f)
        text = stringResource(R.string.home_frame_legacy_lock_tip)
        textColor = colorResource(R.color.colorTextDark)
        textSize = 12f
    }
    materialSwitch(key = "EnhanceSettingsSections:1125",
        lparams = params(widthMatchParent = true) {
            topMargin = 12.dp
            bottomMargin = 5.dp
        }
    ) {
        bindFavoriteSwitch(this, FeaturePreferences.HOME_RECOMMEND_EARLY_LOAD, directToggle = true)
        text = stringResource(R.string.home_recommend_early_load)
        isAllCaps = false
        textColor = colorResource(R.color.colorTextGray)
        textSize = 15f
        isChecked = homeRecommendEarlyLoad
        setOnCheckedChangeListener { button, checked ->
            applyModeledToggle(FeaturePreferences.HOME_RECOMMEND_EARLY_LOAD, checked, button)
        }
    }
    textView(key = "EnhanceSettingsSections:1126",
        lparams = params(widthMatchParent = true)
    ) {
        alpha = 0.6f
        setLineSpacing(6f, 1f)
        text = stringResource(R.string.home_recommend_early_load_tip)
        textColor = colorResource(R.color.colorTextDark)
        textSize = 12f
    }
    materialSwitch(key = "EnhanceSettingsSections:1127",
        lparams = params(widthMatchParent = true) {
            topMargin = 12.dp
            bottomMargin = 5.dp
        }
    ) {
        bindFavoriteSwitch(this, FeaturePreferences.FEED_PREVENT_AUTO_REFRESH, directToggle = true)
        text = stringResource(R.string.home_feed_prevent_auto_refresh)
        isAllCaps = false
        textColor = colorResource(R.color.colorTextGray)
        textSize = 15f
        isChecked = feedPreventAutoRefresh
        setOnCheckedChangeListener { button, checked ->
            applyModeledToggle(FeaturePreferences.FEED_PREVENT_AUTO_REFRESH, checked, button)
        }
    }
    textView(key = "EnhanceSettingsSections:1128",
        lparams = params(widthMatchParent = true)
    ) {
        alpha = 0.6f
        setLineSpacing(6f, 1f)
        text = stringResource(R.string.home_feed_prevent_auto_refresh_tip)
        textColor = colorResource(R.color.colorTextDark)
        textSize = 12f
    }
    materialSwitch(key = "EnhanceSettingsSections:1140",
        lparams = params(widthMatchParent = true) {
            topMargin = 12.dp
            bottomMargin = 5.dp
        }
    ) {
        bindFavoriteSwitch(this, FeaturePreferences.VIP_AUTO_CLAIM_EXPERIENCE, directToggle = true)
        text = stringResource(R.string.vip_auto_claim_experience)
        isAllCaps = false
        textColor = colorResource(R.color.colorTextGray)
        textSize = 15f
        isChecked = vipAutoClaimExperience
        setOnCheckedChangeListener { button, checked ->
            applyModeledToggle(FeaturePreferences.VIP_AUTO_CLAIM_EXPERIENCE, checked, button)
        }
    }
    textView(key = "EnhanceSettingsSections:1141",
        lparams = params(widthMatchParent = true)
    ) {
        alpha = 0.6f
        setLineSpacing(6f, 1f)
        text = stringResource(R.string.vip_auto_claim_experience_tip)
        textColor = colorResource(R.color.colorTextDark)
        textSize = 12f
    }
    materialSwitch(key = "EnhanceSettingsSections:1142",
        lparams = params(widthMatchParent = true) {
            topMargin = 12.dp
            bottomMargin = 5.dp
        }
    ) {
        bindFavoriteSwitch(this, FeaturePreferences.VIP_AUTO_CLAIM_BCOIN, directToggle = true)
        text = stringResource(R.string.vip_auto_claim_bcoin)
        isAllCaps = false
        textColor = colorResource(R.color.colorTextGray)
        textSize = 15f
        isChecked = vipAutoClaimBcoin
        setOnCheckedChangeListener { button, checked ->
            applyModeledToggle(FeaturePreferences.VIP_AUTO_CLAIM_BCOIN, checked, button)
        }
    }
    textView(key = "EnhanceSettingsSections:1143",
        lparams = params(widthMatchParent = true)
    ) {
        alpha = 0.6f
        setLineSpacing(6f, 1f)
        text = stringResource(R.string.vip_auto_claim_bcoin_tip)
        textColor = colorResource(R.color.colorTextDark)
        textSize = 12f
    }
    textView(key = "EnhanceSettingsSections:1144",
        lparams = params(widthMatchParent = true) {
            topMargin = 4.dp
        }
    ) {
        vipAutoClaimAccountSummaryView = this
        text = vipAutoClaimAccountSummary()
        textColor = colorResource(R.color.colorTextGray)
        textSize = 15f
        maxLines = 3
        ellipsize = TextUtils.TruncateAt.END
        setLineSpacing(5f, 1f)
        setPadding(12.dp, 10.dp, 12.dp, 10.dp)
        background = selfRippleBackground(10f)
        isClickable = true
        isFocusable = true
        setOnClickListener { showVipCustomAccessKeyDialog(anchor = it) }
    }
    materialSwitch(key = "EnhanceSettingsSections:1130",
        lparams = params(widthMatchParent = true) {
            topMargin = 12.dp
            bottomMargin = 5.dp
        }
    ) {
        bindFavoriteSwitch(this, FeaturePreferences.CLOUD_KEY_FREEZE_ENABLED, directToggle = true)
        text = stringResource(R.string.cloud_key_freeze)
        isAllCaps = false
        textColor = colorResource(R.color.colorTextGray)
        textSize = 15f
        isChecked = cloudKeyFreeze
        setOnCheckedChangeListener { button, checked ->
            applyModeledToggle(FeaturePreferences.CLOUD_KEY_FREEZE_ENABLED, checked, button)
        }
    }
    textView(key = "EnhanceSettingsSections:1131",
        lparams = params(widthMatchParent = true)
    ) {
        alpha = 0.6f
        setLineSpacing(6f, 1f)
        text = stringResource(R.string.cloud_key_freeze_tip)
        textColor = colorResource(R.color.colorTextDark)
        textSize = 12f
    }
    textView(key = "EnhanceSettingsSections:1135",
        lparams = params(widthMatchParent = true) {
            topMargin = 4.dp
        }
    ) {
        bindSettingDestination(this, FeaturePreferences.CLOUD_KEY_FREEZE_PICKED)
        cloudKeyFreezePickedSummaryView = this
        text = cloudKeyFreezePickedSummary()
        textColor = colorResource(R.color.colorTextGray)
        textSize = 15f
        maxLines = 3
        ellipsize = TextUtils.TruncateAt.END
        setLineSpacing(5f, 1f)
        setPadding(12.dp, 10.dp, 12.dp, 10.dp)
        background = selfRippleBackground(10f)
        isClickable = true
        isFocusable = true
        setOnClickListener { openCloudKeyScanPanel() }
    }
    textView(key = "EnhanceSettingsSections:1132",
        lparams = params(widthMatchParent = true) {
            topMargin = 4.dp
        }
    ) {
        bindSettingDestination(this, FeaturePreferences.CLOUD_KEY_FREEZE_RULES)
        cloudKeyFreezeRulesSummaryView = this
        text = cloudKeyFreezeRulesSummary()
        textColor = colorResource(R.color.colorTextGray)
        textSize = 15f
        maxLines = 3
        ellipsize = TextUtils.TruncateAt.END
        setLineSpacing(5f, 1f)
        setPadding(12.dp, 10.dp, 12.dp, 10.dp)
        background = selfRippleBackground(10f)
        isClickable = true
        isFocusable = true
        setOnClickListener {
            showRuleEditorDialog(
                R.string.cloud_key_freeze_rules,
                R.string.cloud_key_freeze_dialog_hint,
                cloudKeyFreezeRules,
                anchor = it
            ) { value ->
                cloudKeyFreezeRules = value
                prefs().edit { putString(FeaturePreferences.CLOUD_KEY_FREEZE_RULES, value) }
                cloudKeyFreezeRulesSummaryView?.text = cloudKeyFreezeRulesSummary()
            }
        }
    }
    materialSwitch(key = "EnhanceSettingsSections:1133",
        lparams = params(widthMatchParent = true) {
            topMargin = 8.dp
            bottomMargin = 5.dp
        }
    ) {
        bindFavoriteSwitch(this, FeaturePreferences.CLOUD_KEY_FREEZE_OBSERVE, directToggle = true)
        text = stringResource(R.string.cloud_key_freeze_observe)
        isAllCaps = false
        textColor = colorResource(R.color.colorTextGray)
        textSize = 15f
        isChecked = cloudKeyFreezeObserve
        setOnCheckedChangeListener { button, checked ->
            applyModeledToggle(FeaturePreferences.CLOUD_KEY_FREEZE_OBSERVE, checked, button)
        }
    }
    textView(key = "EnhanceSettingsSections:1134",
        lparams = params(widthMatchParent = true)
    ) {
        alpha = 0.6f
        setLineSpacing(6f, 1f)
        text = stringResource(R.string.cloud_key_freeze_observe_tip)
        textColor = colorResource(R.color.colorTextDark)
        textSize = 12f
    }
    materialSwitch(key = "EnhanceSettingsSections:109",
        lparams = params(widthMatchParent = true) {
            topMargin = 12.dp
            bottomMargin = 5.dp
        }
    ) {
        bindFavoriteSwitch(this, FeaturePreferences.FORCE_EXTERNAL_BROWSER, directToggle = true)
        text = stringResource(R.string.force_external_browser)
        isAllCaps = false
        textColor = colorResource(R.color.colorTextGray)
        textSize = 15f
        isChecked = forceExternalBrowser
        setOnCheckedChangeListener { button, checked ->
            applyModeledToggle(FeaturePreferences.FORCE_EXTERNAL_BROWSER, checked, button)
        }
    }
    textView(key = "EnhanceSettingsSections:139",
        lparams = params(widthMatchParent = true)
    ) {
        alpha = 0.6f
        setLineSpacing(6f, 1f)
        text = stringResource(R.string.force_external_browser_tip)
        textColor = colorResource(R.color.colorTextDark)
        textSize = 12f
    }
}

/** 进阶增强 · ENHANCE_PERFORMANCE 分类；标题即 marker，必须是本组第一个子控件。 */
internal fun MainActivity.enhancePerformanceCategory(scope: LinearSettingsScope) = with(scope) {
    advancedCategoryTitle(AdvancedSettingsCategory.ENHANCE_PERFORMANCE) {
        advancedCategoryMarkers[AdvancedSettingsCategory.ENHANCE_PERFORMANCE] = this
        alpha = 0.9f
        text = stringResource(R.string.advanced_enhance_performance)
        textColor = monetColors.primary
        textSize = 12f
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    }
    materialSwitch(key = "setting:${FeaturePreferences.HOST_PERF_IDLE_RENDER}",
        lparams = params(widthMatchParent = true) { topMargin = 12.dp; bottomMargin = 5.dp }
    ) {
        bindFavoriteSwitch(this, FeaturePreferences.HOST_PERF_IDLE_RENDER, directToggle = true)
        bindSettingDestination(this, FeaturePreferences.HOST_PERF_IDLE_RENDER)
        text = stringResource(R.string.host_perf_idle_render)
        isAllCaps = false
        textColor = colorResource(R.color.colorTextGray)
        textSize = 15f
        isChecked = hostPerfIdleRender
        setOnCheckedChangeListener { button, checked ->
            applyModeledToggle(FeaturePreferences.HOST_PERF_IDLE_RENDER, checked, button)
        }
    }
    textView(key = "setting-tip:${FeaturePreferences.HOST_PERF_IDLE_RENDER}", lparams = params(widthMatchParent = true)) {
        alpha = 0.6f
        setLineSpacing(3.dp.toFloat(), 1f)
        text = stringResource(R.string.host_perf_idle_render_tip)
        textColor = colorResource(R.color.colorTextDark)
        textSize = 12f
    }
    materialSwitch(key = "setting:${FeaturePreferences.HOST_PERF_CHRONOS}",
        lparams = params(widthMatchParent = true) { topMargin = 12.dp; bottomMargin = 5.dp }
    ) {
        bindFavoriteSwitch(this, FeaturePreferences.HOST_PERF_CHRONOS, directToggle = true)
        bindSettingDestination(this, FeaturePreferences.HOST_PERF_CHRONOS)
        text = stringResource(R.string.host_perf_chronos)
        isAllCaps = false
        textColor = colorResource(R.color.colorTextGray)
        textSize = 15f
        isChecked = hostPerfChronos
        setOnCheckedChangeListener { button, checked ->
            applyModeledToggle(FeaturePreferences.HOST_PERF_CHRONOS, checked, button)
        }
    }
    textView(key = "setting-tip:${FeaturePreferences.HOST_PERF_CHRONOS}", lparams = params(widthMatchParent = true)) {
        alpha = 0.6f
        setLineSpacing(3.dp.toFloat(), 1f)
        text = stringResource(R.string.host_perf_chronos_tip)
        textColor = colorResource(R.color.colorTextDark)
        textSize = 12f
    }
    materialSwitch(key = "setting:${FeaturePreferences.HOST_PERF_LAZY_PROCESS}",
        lparams = params(widthMatchParent = true) { topMargin = 12.dp; bottomMargin = 5.dp }
    ) {
        bindFavoriteSwitch(this, FeaturePreferences.HOST_PERF_LAZY_PROCESS, directToggle = true)
        bindSettingDestination(this, FeaturePreferences.HOST_PERF_LAZY_PROCESS)
        text = stringResource(R.string.host_perf_lazy_process)
        isAllCaps = false
        textColor = colorResource(R.color.colorTextGray)
        textSize = 15f
        isChecked = hostPerfLazyProcess
        setOnCheckedChangeListener { button, checked ->
            applyModeledToggle(FeaturePreferences.HOST_PERF_LAZY_PROCESS, checked, button)
        }
    }
    textView(key = "setting-tip:${FeaturePreferences.HOST_PERF_LAZY_PROCESS}", lparams = params(widthMatchParent = true)) {
        alpha = 0.6f
        setLineSpacing(3.dp.toFloat(), 1f)
        text = stringResource(R.string.host_perf_lazy_process_tip)
        textColor = colorResource(R.color.colorTextDark)
        textSize = 12f
    }
    materialSwitch(key = "setting:${FeaturePreferences.HOST_PERF_RUNTIME_TRIM}",
        lparams = params(widthMatchParent = true) { topMargin = 12.dp; bottomMargin = 5.dp }
    ) {
        bindFavoriteSwitch(this, FeaturePreferences.HOST_PERF_RUNTIME_TRIM, directToggle = true)
        bindSettingDestination(this, FeaturePreferences.HOST_PERF_RUNTIME_TRIM)
        text = stringResource(R.string.host_perf_runtime_trim)
        isAllCaps = false
        textColor = colorResource(R.color.colorTextGray)
        textSize = 15f
        isChecked = hostPerfRuntimeTrim
        setOnCheckedChangeListener { button, checked ->
            applyModeledToggle(FeaturePreferences.HOST_PERF_RUNTIME_TRIM, checked, button)
        }
    }
    textView(key = "setting-tip:${FeaturePreferences.HOST_PERF_RUNTIME_TRIM}", lparams = params(widthMatchParent = true)) {
        alpha = 0.6f
        setLineSpacing(3.dp.toFloat(), 1f)
        text = stringResource(R.string.host_perf_runtime_trim_tip)
        textColor = colorResource(R.color.colorTextDark)
        textSize = 12f
    }
}

/** 进阶增强 · ENHANCE_DISPLAY 分类；标题即 marker，必须是本组第一个子控件。 */
internal fun MainActivity.enhanceDisplayCategory(scope: LinearSettingsScope) = with(scope) {
    advancedCategoryTitle(AdvancedSettingsCategory.ENHANCE_DISPLAY) {
        advancedCategoryMarkers[AdvancedSettingsCategory.ENHANCE_DISPLAY] = this
        alpha = 0.9f
        text = stringResource(R.string.number_display_settings)
        textColor = monetColors.primary
        textSize = 12f
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    }
    materialSwitch(key = "EnhanceSettingsSections:165",
        lparams = params(widthMatchParent = true) {
            bottomMargin = 5.dp
        }
    ) {
        bindFavoriteSwitch(this, FeaturePreferences.SHOW_FULL_NUMBERS, directToggle = true)
        text = stringResource(R.string.show_full_numbers)
        isAllCaps = false
        textColor = colorResource(R.color.colorTextGray)
        textSize = 15f
        isChecked = showFullNumbers
        setOnCheckedChangeListener { button, checked ->
            applyModeledToggle(FeaturePreferences.SHOW_FULL_NUMBERS, checked, button)
        }
    }
    textView(key = "EnhanceSettingsSections:194",
        lparams = params(widthMatchParent = true)
    ) {
        alpha = 0.6f
        setLineSpacing(6f, 1f)
        text = stringResource(R.string.show_full_numbers_tip)
        textColor = colorResource(R.color.colorTextDark)
        textSize = 12f
    }
    // AV 号显示同样是"同一个数字换一种写法"，与完整播放量归在数字显示。
    materialSwitch(key = "EnhanceSettingsSections:204",
        lparams = params(widthMatchParent = true) {
            topMargin = 12.dp
            bottomMargin = 5.dp
        }
    ) {
        bindFavoriteSwitch(this, FeaturePreferences.SHOW_BV_AS_AV, directToggle = true)
        text = stringResource(R.string.show_bv_as_av)
        isAllCaps = false
        textColor = colorResource(R.color.colorTextGray)
        textSize = 15f
        isChecked = showBvAsAv
        setOnCheckedChangeListener { button, checked ->
            applyModeledToggle(FeaturePreferences.SHOW_BV_AS_AV, checked, button)
        }
    }
    textView(key = "EnhanceSettingsSections:234",
        lparams = params(widthMatchParent = true)
    ) {
        alpha = 0.6f
        setLineSpacing(6f, 1f)
        text = stringResource(R.string.show_bv_as_av_tip)
        textColor = colorResource(R.color.colorTextDark)
        textSize = 12f
    }
}

/** 进阶增强 · ENHANCE_COMMENTS 分类；标题即 marker，必须是本组第一个子控件。 */
internal fun MainActivity.enhanceCommentsCategory(scope: LinearSettingsScope) = with(scope) {
    advancedCategoryTitle(AdvancedSettingsCategory.ENHANCE_COMMENTS) {
        advancedCategoryMarkers[AdvancedSettingsCategory.ENHANCE_COMMENTS] = this
        alpha = 0.9f
        text = stringResource(R.string.advanced_enhance_comments)
        textColor = monetColors.primary
        textSize = 12f
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    }
    materialSwitch(key = "EnhanceSettingsSections:260",
        lparams = params(widthMatchParent = true) {
            bottomMargin = 5.dp
        }
    ) {
        bindFavoriteSwitch(this, FeaturePreferences.COMMENT_CLASSIC_STYLE, directToggle = true)
        text = stringResource(R.string.comment_classic_style)
        isAllCaps = false
        textColor = colorResource(R.color.colorTextGray)
        textSize = 15f
        isChecked = commentClassicStyle
        setOnCheckedChangeListener { button, checked ->
            applyModeledToggle(FeaturePreferences.COMMENT_CLASSIC_STYLE, checked, button)
        }
    }
    textView(key = "EnhanceSettingsSections:276",
        lparams = params(widthMatchParent = true)
    ) {
        alpha = 0.6f
        setLineSpacing(6f, 1f)
        text = stringResource(R.string.comment_classic_style_tip)
        textColor = colorResource(R.color.colorTextDark)
        textSize = 12f
    }
    materialSwitch(key = "EnhanceSettingsSections:317",
        lparams = params(widthMatchParent = true) {
            topMargin = 12.dp
            bottomMargin = 5.dp
        }
    ) {
        bindFavoriteSwitch(this, FeaturePreferences.BLOCK_COMMENT_QUICK_REPLY, directToggle = true)
        text = stringResource(R.string.block_comment_quick_reply)
        isAllCaps = false
        textColor = colorResource(R.color.colorTextGray)
        textSize = 15f
        isChecked = blockCommentQuickReply
        setOnCheckedChangeListener { button, checked ->
            applyModeledToggle(FeaturePreferences.BLOCK_COMMENT_QUICK_REPLY, checked, button)
        }
    }
    textView(key = "EnhanceSettingsSections:347",
        lparams = params(widthMatchParent = true)
    ) {
        alpha = 0.6f
        setLineSpacing(6f, 1f)
        text = stringResource(R.string.block_comment_quick_reply_tip)
        textColor = colorResource(R.color.colorTextDark)
        textSize = 12f
    }
    materialSwitch(key = "EnhanceSettingsSections:commentDislikeNoAutoFold",
        lparams = params(widthMatchParent = true) {
            topMargin = 12.dp
            bottomMargin = 5.dp
        }
    ) {
        bindFavoriteSwitch(this, FeaturePreferences.DISABLE_COMMENT_DISLIKE_AUTO_FOLD, directToggle = true)
        text = stringResource(R.string.disable_comment_dislike_auto_fold)
        isAllCaps = false
        textColor = colorResource(R.color.colorTextGray)
        textSize = 15f
        isChecked = disableCommentDislikeAutoFold
        setOnCheckedChangeListener { button, checked ->
            applyModeledToggle(FeaturePreferences.DISABLE_COMMENT_DISLIKE_AUTO_FOLD, checked, button)
        }
    }
    textView(key = "EnhanceSettingsSections:commentDislikeNoAutoFoldTip",
        lparams = params(widthMatchParent = true)
    ) {
        alpha = 0.6f
        setLineSpacing(6f, 1f)
        text = stringResource(R.string.disable_comment_dislike_auto_fold_tip)
        textColor = colorResource(R.color.colorTextDark)
        textSize = 12f
    }
    materialSwitch(key = "EnhanceSettingsSections:commentReportDefaultUnblock",
        lparams = params(widthMatchParent = true) {
            topMargin = 12.dp
            bottomMargin = 5.dp
        }
    ) {
        bindFavoriteSwitch(this, FeaturePreferences.DISABLE_COMMENT_REPORT_DEFAULT_BLACKLIST, directToggle = true)
        text = stringResource(R.string.disable_comment_report_default_blacklist)
        isAllCaps = false
        textColor = colorResource(R.color.colorTextGray)
        textSize = 15f
        isChecked = disableCommentReportDefaultBlacklist
        setOnCheckedChangeListener { button, checked ->
            applyModeledToggle(FeaturePreferences.DISABLE_COMMENT_REPORT_DEFAULT_BLACKLIST, checked, button)
        }
    }
    textView(key = "EnhanceSettingsSections:commentReportDefaultUnblockTip",
        lparams = params(widthMatchParent = true)
    ) {
        alpha = 0.6f
        setLineSpacing(6f, 1f)
        text = stringResource(R.string.disable_comment_report_default_blacklist_tip)
        textColor = colorResource(R.color.colorTextDark)
        textSize = 12f
    }
    materialSwitch(key = "EnhanceSettingsSections:commentAutoExpand",
        lparams = params(widthMatchParent = true) {
            topMargin = 12.dp
            bottomMargin = 5.dp
        }
    ) {
        bindFavoriteSwitch(this, FeaturePreferences.COMMENT_AUTO_EXPAND, directToggle = true)
        text = stringResource(R.string.comment_auto_expand_enabled)
        isAllCaps = false
        textColor = colorResource(R.color.colorTextGray)
        textSize = 15f
        isChecked = commentAutoExpand
        setOnCheckedChangeListener { button, checked ->
            applyModeledToggle(FeaturePreferences.COMMENT_AUTO_EXPAND, checked, button)
        }
    }
    textView(key = "EnhanceSettingsSections:commentAutoExpandTip",
        lparams = params(widthMatchParent = true)
    ) {
        alpha = 0.6f
        setLineSpacing(6f, 1f)
        text = stringResource(R.string.comment_auto_expand_tip)
        textColor = colorResource(R.color.colorTextDark)
        textSize = 12f
    }
}

/** 进阶增强 · ENHANCE_LIVE 分类；标题即 marker，必须是本组第一个子控件。 */
internal fun MainActivity.enhanceLiveCategory(scope: LinearSettingsScope) = with(scope) {
    advancedCategoryTitle(AdvancedSettingsCategory.ENHANCE_LIVE) {
        advancedCategoryMarkers[AdvancedSettingsCategory.ENHANCE_LIVE] = this
        alpha = 0.9f
        text = stringResource(R.string.advanced_enhance_live)
        textColor = monetColors.primary
        textSize = 12f
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    }
    materialSwitch(key = "EnhanceSettingsSections:373",
        lparams = params(widthMatchParent = true) {
            topMargin = 12.dp
            bottomMargin = 5.dp
        }
    ) {
        bindFavoriteSwitch(this, FeaturePreferences.BLOCK_LIVE_ROOM_SWITCH, directToggle = true)
        text = stringResource(R.string.block_live_room_switch)
        isAllCaps = false
        textColor = colorResource(R.color.colorTextGray)
        textSize = 15f
        isChecked = blockLiveRoomSwitch
        setOnCheckedChangeListener { button, checked ->
            applyModeledToggle(FeaturePreferences.BLOCK_LIVE_ROOM_SWITCH, checked, button)
        }
    }
    textView(key = "EnhanceSettingsSections:403",
        lparams = params(widthMatchParent = true)
    ) {
        alpha = 0.6f
        setLineSpacing(6f, 1f)
        text = stringResource(R.string.block_live_room_switch_tip)
        textColor = colorResource(R.color.colorTextDark)
        textSize = 12f
    }
    materialSwitch(key = "EnhanceSettingsSections:412",
        lparams = params(widthMatchParent = true) {
            topMargin = 12.dp
            bottomMargin = 5.dp
        }
    ) {
        bindFavoriteSwitch(this, FeaturePreferences.LIVE_ROOM_DOUBLE_TAP_PAUSE, directToggle = true)
        text = stringResource(R.string.live_room_double_tap_pause)
        isAllCaps = false
        textColor = colorResource(R.color.colorTextGray)
        textSize = 15f
        isChecked = liveRoomDoubleTapPause
        setOnCheckedChangeListener { button, checked ->
            applyModeledToggle(FeaturePreferences.LIVE_ROOM_DOUBLE_TAP_PAUSE, checked, button)
        }
    }
    textView(key = "EnhanceSettingsSections:442",
        lparams = params(widthMatchParent = true)
    ) {
        alpha = 0.6f
        setLineSpacing(6f, 1f)
        text = stringResource(R.string.live_room_double_tap_pause_tip)
        textColor = colorResource(R.color.colorTextDark)
        textSize = 12f
    }
    switchRow(key = "EnhanceSettingsSections:liveRoomElements",
        title = stringResource(R.string.live_room_elements_enabled),
        summary = stringResource(R.string.live_room_elements_tip)
    ) {
        isSingleLine = false
        maxLines = 2
        bindFavoriteSwitch(this, FeaturePreferences.LIVE_ROOM_ELEMENTS_ENABLED)
        isChecked = liveRoomElementsEnabled
        setOnCheckedChangeListener { button, checked ->
            applyModeledToggle(FeaturePreferences.LIVE_ROOM_ELEMENTS_ENABLED, checked, button)
        }
    }
    val title = stringResource(R.string.live_room_elements_hidden)
    lateinit var entry: android.widget.TextView
    entry = summaryRow(key = "EnhanceSettingsSections:liveRoomElementsPicker", title = title,
        summary = liveRoomElementsSummary(selectedLiveRoomElements().size),
        backgroundDrawable = selfRippleBackground(10f),
        init = {
            id = R.id.live_room_elements_entry
            bindSettingDestination(this, FeaturePreferences.LIVE_ROOM_ELEMENTS_HIDDEN)
        }
    ) { anchor ->
        showLiveRoomElementsDialog(anchor) { count -> entry.text = "$title\n${liveRoomElementsSummary(count)}" }
    }
    switchRow(key = "EnhanceSettingsSections:livePipEdgeHide",
        title = stringResource(R.string.live_pip_edge_hide_enabled),
        summary = stringResource(R.string.live_pip_edge_hide_tip)
    ) {
        isSingleLine = false
        maxLines = 2
        bindFavoriteSwitch(this, FeaturePreferences.LIVE_PIP_EDGE_HIDE, directToggle = true)
        isChecked = livePipEdgeHide
        setOnCheckedChangeListener { button, checked ->
            applyModeledToggle(FeaturePreferences.LIVE_PIP_EDGE_HIDE, checked, button)
        }
    }
    switchRow(key = "EnhanceSettingsSections:liveBlockOfflineAutoRedirect",
        title = stringResource(R.string.live_block_offline_auto_redirect_enabled),
        summary = stringResource(R.string.live_block_offline_auto_redirect_tip)
    ) {
        isSingleLine = false
        maxLines = 2
        bindFavoriteSwitch(this, FeaturePreferences.LIVE_BLOCK_OFFLINE_AUTO_REDIRECT, directToggle = true)
        isChecked = liveBlockOfflineAutoRedirect
        setOnCheckedChangeListener { button, checked ->
            applyModeledToggle(FeaturePreferences.LIVE_BLOCK_OFFLINE_AUTO_REDIRECT, checked, button)
        }
    }
}

/** 进阶增强 · ENHANCE_PLAYBACK 分类；标题即 marker，必须是本组第一个子控件。 */
/**
 * @param uiSettings 播放能力那一组是**按动态 key 循环**建开关的，拿不到对应的镜像字段，
 *   所以要把启动快照传进来。刻意用参数而不是字段：快照只在 `onCreate` 构建期有效，
 *   写回偏好之后它就是过期的（见 AGENTS.md 里 `uiSettings` 那条红线）。
 */
internal fun MainActivity.enhancePlaybackCategory(
    scope: LinearSettingsScope,
    uiSettings: ModuleUiSettings
) = with(scope) {
    advancedCategoryTitle(AdvancedSettingsCategory.ENHANCE_PLAYBACK) {
        advancedCategoryMarkers[AdvancedSettingsCategory.ENHANCE_PLAYBACK] = this
        alpha = 0.9f
        text = stringResource(R.string.advanced_enhance_playback)
        textColor = monetColors.primary
        textSize = 12f
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    }
    linearLayout(key = "EnhanceSettingsSections:476",
        lparams = params(widthMatchParent = true) {
            topMargin = 12.dp
        },
        init = {
            orientation = LinearLayout.VERTICAL
            background = selfRippleBackground(10f)
            updatePadding(horizontal = 0.dp, vertical = 9.dp)
            isClickable = true
            isFocusable = true
            setOnClickListener { showPlayerQualityDialog(it) }
        }
    ) {
        textView(key = "EnhanceSettingsSections:489",
            lparams = params(widthMatchParent = true)
        ) {
            text = stringResource(R.string.player_default_quality)
            textColor = colorResource(R.color.colorTextGray)
            textSize = 15f
        }
        textView(key = "EnhanceSettingsSections:496",
            lparams = params(widthMatchParent = true) {
                topMargin = 5.dp
            }
        ) {
            alpha = 0.6f
            setLineSpacing(6f, 1f)
            text = stringResource(
                R.string.player_default_quality_current,
                playerQualityLabel(playerDefaultQualityQn)
            )
            textColor = colorResource(R.color.colorTextDark)
            textSize = 12f
            playerQualitySummaryView = this
        }
    }
    textView(key = "EnhanceSettingsSections:512",
        lparams = params(widthMatchParent = true) {
            topMargin = 4.dp
        }
    ) {
        alpha = 0.6f
        setLineSpacing(6f, 1f)
        text = stringResource(R.string.player_default_quality_tip)
        textColor = colorResource(R.color.colorTextDark)
        textSize = 12f
    }
    listOf(
        Triple(
            R.string.player_codec_preference,
            R.string.player_codec_preference_tip,
            { anchor: View -> showPlayerCodecPreferenceDialog(anchor) }
        ),
        Triple(
            R.string.player_decode_mode,
            R.string.player_decode_mode_tip,
            { anchor: View -> showPlayerDecodeModeDialog(anchor) }
        )
    ).forEachIndexed { index, (titleRes, tipRes, open) ->
        linearLayout(key = "playback-choice:$titleRes",
            lparams = params(widthMatchParent = true) {
                topMargin = if (index == 0) 12.dp else 8.dp
            },
            init = {
                orientation = LinearLayout.VERTICAL
                background = selfRippleBackground(10f)
                updatePadding(horizontal = 0.dp, vertical = 9.dp)
                isClickable = true
                isFocusable = true
                setOnClickListener { open(this) }
            }
        ) {
            textView(key = "EnhanceSettingsSections:548", lparams = params(widthMatchParent = true)) {
                text = stringResource(titleRes)
                textColor = colorResource(R.color.colorTextGray)
                textSize = 15f
            }
            textView(key = "EnhanceSettingsSections:553", lparams = params(widthMatchParent = true) { topMargin = 5.dp }) {
                alpha = 0.6f
                textColor = colorResource(R.color.colorTextDark)
                textSize = 12f
                setLineSpacing(6f, 1f)
                if (index == 0) {
                    playerCodecPreferenceSummaryView = this
                    text = getString(
                        R.string.player_codec_preference_current,
                        playerCodecPreferenceLabel(playerCodecPreference)
                    )
                } else {
                    playerDecodeModeSummaryView = this
                    text = getString(
                        R.string.player_decode_mode_current,
                        playerDecodeModeLabel(playerDecodeMode)
                    )
                }
            }
        }
        textView(key = "playback-choice-tip:$titleRes", lparams = params(widthMatchParent = true)) {
            alpha = 0.6f
            setLineSpacing(6f, 1f)
            text = stringResource(tipRes)
            textColor = colorResource(R.color.colorTextDark)
            textSize = 12f
        }
    }
    playerBufferSettingsRows(this)
    playerAudioRescueSettingsRows(this, uiSettings)
    playerSuperResolutionSettingsRows(this, uiSettings)
    playerAutoHdrSettingsRows(this, uiSettings)
    playerFrameInterpolationSettingsRows(this, uiSettings)
    textView(key = "EnhanceSettingsSections:583",
        lparams = params(widthMatchParent = true) {
            topMargin = AdvancedSubsectionStyle.TOP_MARGIN_DP.dp
            bottomMargin = AdvancedSubsectionStyle.BOTTOM_MARGIN_DP.dp
        }
    ) {
        text = stringResource(R.string.player_capabilities_title)
        applyAdvancedSubsectionStyle()
    }
    listOf(
        FeaturePreferences.PLAYER_UNLOCK_BACKGROUND to R.string.player_unlock_background,
        FeaturePreferences.PLAYER_UNLOCK_SMALL_WINDOW to R.string.player_unlock_small_window,
        FeaturePreferences.PLAYER_UNLOCK_CAST to R.string.player_unlock_cast
    ).forEach { (key, label) ->
        materialSwitch(key = "setting:$key",
            lparams = params(widthMatchParent = true) {
                topMargin = 12.dp
                bottomMargin = 5.dp
            }
        ) {
            bindFavoriteSwitch(this, key)
            text = stringResource(label)
            isAllCaps = false
            textColor = colorResource(R.color.colorTextGray)
            textSize = 15f
            isChecked = uiSettings.bool(key)
            setOnCheckedChangeListener { button, checked -> applyModeledToggle(key, checked, button) }
        }
    }
    textView(key = "EnhanceSettingsSections:616", lparams = params(widthMatchParent = true)) {
        alpha = 0.6f
        setLineSpacing(6f, 1f)
        text = stringResource(R.string.player_capabilities_tip)
        textColor = colorResource(R.color.colorTextDark)
        textSize = 12f
    }
    textView(key = "EnhanceSettingsSections:623", lparams = params(widthMatchParent = true) {
        topMargin = AdvancedSubsectionStyle.TOP_MARGIN_DP.dp
        bottomMargin = AdvancedSubsectionStyle.BOTTOM_MARGIN_DP.dp
    }) {
        text = stringResource(R.string.player_subtitle_title)
        applyAdvancedSubsectionStyle()
    }
    listOf(
        Triple(FeaturePreferences.PLAYER_SUBTITLE_STYLE, R.string.player_subtitle_style, R.string.player_subtitle_style_tip),
        Triple(FeaturePreferences.PLAYER_AI_SUBTITLE, R.string.player_ai_subtitle, R.string.player_ai_subtitle_tip)
    ).forEach { (key, label, tip) ->
        materialSwitch(key = "setting:$key", lparams = params(widthMatchParent = true) { topMargin = 12.dp; bottomMargin = 5.dp }) {
            bindFavoriteSwitch(this, key)
            text = stringResource(label)
            isAllCaps = false
            textColor = colorResource(R.color.colorTextGray)
            textSize = 15f
            isChecked = uiSettings.bool(key)
            setOnCheckedChangeListener { button, checked -> applyModeledToggle(key, checked, button) }
        }
        textView(key = "setting-tip:$key", lparams = params(widthMatchParent = true)) {
            alpha = 0.6f
            text = stringResource(tip)
            textColor = colorResource(R.color.colorTextDark)
            textSize = 12f
            setLineSpacing(6f, 1f)
        }
    }
    textView(key = "EnhanceSettingsSections:661",
        lparams = params(widthMatchParent = true) {
            topMargin = AdvancedSubsectionStyle.TOP_MARGIN_DP.dp
            bottomMargin = AdvancedSubsectionStyle.BOTTOM_MARGIN_DP.dp
        }
    ) {
        text = stringResource(R.string.player_speed_title)
        applyAdvancedSubsectionStyle()
    }
    materialSwitch(key = "EnhanceSettingsSections:670",
        lparams = params(widthMatchParent = true) {
            topMargin = 12.dp
            bottomMargin = 5.dp
        }
    ) {
        bindFavoriteSwitch(this, FeaturePreferences.PLAYER_DISABLE_LONG_PRESS, directToggle = true)
        text = stringResource(R.string.player_disable_long_press)
        isAllCaps = false
        textColor = colorResource(R.color.colorTextGray)
        textSize = 15f
        isChecked = playerDisableLongPress
        setOnCheckedChangeListener { button, checked ->
            applyModeledToggle(FeaturePreferences.PLAYER_DISABLE_LONG_PRESS, checked, button)
        }
    }
    listOf(true, false).forEach { longPress ->
        linearLayout(key = "playback-speed:$longPress",
            lparams = params(widthMatchParent = true) { topMargin = 8.dp },
            init = {
                orientation = LinearLayout.VERTICAL
                background = selfRippleBackground(10f)
                updatePadding(horizontal = 0.dp, vertical = 9.dp)
                isClickable = true
                isFocusable = true
                setOnClickListener { showPlayerSpeedDialog(longPress, it) }
                bindSettingDestination(this, if (longPress) FeaturePreferences.PLAYER_LONG_PRESS_SPEED_PERCENT
                    else FeaturePreferences.PLAYER_DEFAULT_SPEED_PERCENT)
            }
        ) {
            textView(key = "EnhanceSettingsSections:706", lparams = params(widthMatchParent = true)) {
                text = stringResource(if (longPress) R.string.player_long_press_speed else R.string.player_default_speed)
                textColor = colorResource(R.color.colorTextGray)
                textSize = 15f
            }
            textView(key = "EnhanceSettingsSections:711", lparams = params(widthMatchParent = true) { topMargin = 5.dp }) {
                alpha = 0.6f
                textColor = colorResource(R.color.colorTextDark)
                textSize = 12f
                setLineSpacing(6f, 1f)
                if (longPress) playerLongPressSpeedSummary = this else playerDefaultSpeedSummary = this
                updatePlayerSpeedSummaries()
            }
        }
    }
    linearLayout(key = "EnhanceSettingsSections:721",
        lparams = params(widthMatchParent = true) { topMargin = 8.dp },
        init = {
            orientation = LinearLayout.VERTICAL
            background = selfRippleBackground(10f)
            updatePadding(horizontal = 0.dp, vertical = 9.dp)
            isClickable = true
            isFocusable = true
            setOnClickListener { showPlayerSpeedMenuDialog(it) }
            settingsDestinations.bind(SettingsCatalog.ID_PLAYER_SPEED_MENU, this)
        }
    ) {
        textView(key = "EnhanceSettingsSections:733", lparams = params(widthMatchParent = true)) {
            text = stringResource(R.string.player_speed_menu)
            textColor = colorResource(R.color.colorTextGray)
            textSize = 15f
        }
        textView(key = "EnhanceSettingsSections:738", lparams = params(widthMatchParent = true) { topMargin = 5.dp }) {
            alpha = 0.6f
            textColor = colorResource(R.color.colorTextDark)
            textSize = 12f
            setLineSpacing(6f, 1f)
            playerSpeedMenuSummary = this
            updatePlayerSpeedSummaries()
        }
    }
    textView(key = "EnhanceSettingsSections:747", lparams = params(widthMatchParent = true)) {
        alpha = 0.6f
        setLineSpacing(6f, 1f)
        text = stringResource(R.string.player_speed_tip)
        textColor = colorResource(R.color.colorTextDark)
        textSize = 12f
    }
    textView(key = "EnhanceSettingsSections:754", lparams = params(widthMatchParent = true) {
        topMargin = AdvancedSubsectionStyle.TOP_MARGIN_DP.dp
        bottomMargin = AdvancedSubsectionStyle.BOTTOM_MARGIN_DP.dp
    }) {
        text = stringResource(R.string.sponsorblock_title)
        applyAdvancedSubsectionStyle()
    }
    listOf(FeaturePreferences.SPONSORBLOCK_ENABLED to R.string.sponsorblock_enabled,
        FeaturePreferences.SPONSORBLOCK_AUTOMATIC to R.string.sponsorblock_automatic,
        FeaturePreferences.SPONSORBLOCK_STORY to R.string.sponsorblock_story_enabled,
        FeaturePreferences.SPONSORBLOCK_SEEKBAR_HIGHLIGHT to R.string.sponsorblock_seekbar_highlight).forEach { (key, label) ->
        materialSwitch(key = "setting:$key", lparams = params(widthMatchParent = true) {
            topMargin = 12.dp
            bottomMargin = 5.dp
        }) {
            bindFavoriteSwitch(this, key)
            text = stringResource(label)
            isAllCaps = false
            textColor = colorResource(R.color.colorTextGray)
            textSize = 15f
            isChecked = uiSettings.bool(key)
            setOnCheckedChangeListener { button, checked -> applyModeledToggle(key, checked, button) }
        }
    }
    var sponsorBlockPluginRow: View? = null
    linearLayout(key = "EnhanceSettingsSections:sponsorblock_plugin_entry",
        lparams = params(widthMatchParent = true) {
            topMargin = 8.dp
            bottomMargin = 5.dp
        },
        init = {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = selfRippleBackground(10f)
            updatePadding(horizontal = 4.dp, vertical = 9.dp)
            isClickable = true
            isFocusable = true
            contentDescription = stringResource(R.string.sponsorblock_plugin_entry)
            sponsorBlockPluginRow = this
        }
    ) {
        linearLayout(key = "EnhanceSettingsSections:sponsorblock_plugin_text",
            lparams = params { weight = 1f },
            init = { orientation = LinearLayout.VERTICAL }
        ) {
            textView(key = "EnhanceSettingsSections:sponsorblock_plugin_title", lparams = params(widthMatchParent = true)) {
                text = stringResource(R.string.sponsorblock_plugin_entry)
                textColor = colorResource(R.color.colorTextGray)
                textSize = 15f
            }
            textView(key = "EnhanceSettingsSections:sponsorblock_plugin_summary", lparams = params(widthMatchParent = true) { topMargin = 4.dp }) {
                alpha = 0.68f
                textColor = colorResource(R.color.colorTextDark)
                textSize = 12f
                setLineSpacing(5f, 1f)
                sponsorBlockPluginRow?.let { row -> bindSponsorBlockPluginSummary(row, this) }
            }
        }
        imageView(key = "EnhanceSettingsSections:sponsorblock_plugin_chevron", lparams = params(18.dp, 18.dp)) {
            setImageResource(R.drawable.ic_chevron_down)
            rotation = -90f
            alpha = 0.8f
            imageTintList = stateColorResource(R.color.colorTextGray)
        }
    }
    textView(key = "EnhanceSettingsSections:780", lparams = params(widthMatchParent = true)) {
        alpha = 0.6f
        setLineSpacing(6f, 1f)
        text = stringResource(R.string.sponsorblock_tip)
        textColor = colorResource(R.color.colorTextDark)
        textSize = 12f
    }
}

/** 进阶增强 · ENHANCE_BROWSING 分类；标题即 marker，必须是本组第一个子控件。 */
internal fun MainActivity.enhanceBrowsingCategory(scope: LinearSettingsScope) = with(scope) {
    advancedCategoryTitle(AdvancedSettingsCategory.ENHANCE_BROWSING) {
        advancedCategoryMarkers[AdvancedSettingsCategory.ENHANCE_BROWSING] = this
        alpha = 0.9f
        text = stringResource(R.string.advanced_enhance_browsing)
        textColor = monetColors.primary
        textSize = 12f
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    }
    materialSwitch(key = "EnhanceSettingsSections:no-login", lparams = params(widthMatchParent = true) {
        topMargin = 12.dp
        bottomMargin = 5.dp
    }) {
        bindFavoriteSwitch(this, FeaturePreferences.NO_LOGIN_ENABLED, directToggle = true)
        text = stringResource(R.string.no_login_enabled)
        isAllCaps = false
        textColor = colorResource(R.color.colorTextGray)
        textSize = 15f
        isChecked = noLoginEnabled
        setOnCheckedChangeListener { button, checked ->
            applyModeledToggle(FeaturePreferences.NO_LOGIN_ENABLED, checked, button)
        }
    }
    textView(key = "EnhanceSettingsSections:no-login-tip", lparams = params(widthMatchParent = true)) {
        alpha = 0.6f
        setLineSpacing(6f, 1f)
        text = stringResource(R.string.no_login_enabled_tip)
        textColor = colorResource(R.color.colorTextDark)
        textSize = 12f
    }
    materialSwitch(key = "EnhanceSettingsSections:incognito", lparams = params(widthMatchParent = true) {
        topMargin = 12.dp
        bottomMargin = 5.dp
    }) {
        bindFavoriteSwitch(this, FeaturePreferences.INCOGNITO_ENABLED, directToggle = true)
        text = stringResource(R.string.incognito_enabled)
        isAllCaps = false
        textColor = colorResource(R.color.colorTextGray)
        textSize = 15f
        isChecked = incognitoEnabled
        setOnCheckedChangeListener { button, checked ->
            applyModeledToggle(FeaturePreferences.INCOGNITO_ENABLED, checked, button)
        }
    }
    textView(key = "EnhanceSettingsSections:incognito-tip", lparams = params(widthMatchParent = true)) {
        alpha = 0.6f
        setLineSpacing(6f, 1f)
        text = stringResource(R.string.incognito_enabled_tip)
        textColor = colorResource(R.color.colorTextDark)
        textSize = 12f
    }
    materialSwitch(key = "EnhanceSettingsSections:skip-guest-onboarding", lparams = params(widthMatchParent = true) {
        topMargin = 12.dp
        bottomMargin = 5.dp
    }) {
        bindFavoriteSwitch(this, FeaturePreferences.SKIP_GUEST_ONBOARDING, directToggle = true)
        text = stringResource(R.string.skip_guest_onboarding)
        isAllCaps = false
        textColor = colorResource(R.color.colorTextGray)
        textSize = 15f
        isChecked = skipGuestOnboarding
        setOnCheckedChangeListener { button, checked ->
            applyModeledToggle(FeaturePreferences.SKIP_GUEST_ONBOARDING, checked, button)
        }
    }
    textView(key = "EnhanceSettingsSections:skip-guest-onboarding-tip", lparams = params(widthMatchParent = true)) {
        alpha = 0.6f
        setLineSpacing(6f, 1f)
        text = stringResource(R.string.skip_guest_onboarding_tip)
        textColor = colorResource(R.color.colorTextDark)
        textSize = 12f
    }
    materialSwitch(key = "EnhanceSettingsSections:804", lparams = params(widthMatchParent = true) {
        topMargin = 12.dp
        bottomMargin = 5.dp
    }) {
        bindFavoriteSwitch(this, FeaturePreferences.HOME_RECOMMEND_SECTION_PICK_ENABLED, directToggle = true)
        text = stringResource(R.string.home_recommend_section_pick)
        textColor = colorResource(R.color.colorTextGray)
        textSize = 15f
        isChecked = homeRecommendSectionPickEnabled
        setOnCheckedChangeListener { button, checked ->
            applyModeledToggle(FeaturePreferences.HOME_RECOMMEND_SECTION_PICK_ENABLED, checked, button)
        }
    }
    textView(key = "EnhanceSettingsSections:823", lparams = params(widthMatchParent = true)) {
        alpha = 0.6f
        setLineSpacing(6f, 1f)
        text = stringResource(R.string.home_recommend_section_pick_tip)
        textColor = colorResource(R.color.colorTextDark)
        textSize = 12f
    }
    textView(key = "EnhanceSettingsSections:830",
        lparams = params(widthMatchParent = true) { topMargin = 12.dp }
    ) {
        homeRecommendBlockedTidsSummaryView = this
        text = ruleEntryText(
            R.string.home_recommend_blocked_tids,
            R.string.home_recommend_blocked_tids_empty,
            R.string.home_recommend_blocked_tids_current,
            recommendationRuleCount(homeRecommendBlockedTids, tags = true)
        )
        textColor = colorResource(R.color.colorTextGray)
        textSize = 15f
        maxLines = 3
        ellipsize = TextUtils.TruncateAt.END
        setLineSpacing(5f, 1f)
        setPadding(12.dp, 10.dp, 12.dp, 10.dp)
        background = selfRippleBackground(10f)
        isClickable = true
        isFocusable = true
        setOnClickListener {
            showRuleEditorDialog(
                R.string.home_recommend_blocked_tids,
                R.string.home_recommend_blocked_tids_hint,
                prefs().getString(FeaturePreferences.HOME_RECOMMEND_BLOCKED_TIDS, "").orEmpty(),
                anchor = it
            ) { value ->
                // 落库前先规范化：手填的非法项与重复项在这里就清掉，
                // 免得摘要显示一堆过滤链根本不认的内容。
                // 用 normalize 而不是 encode(parse(...))——后者只留数字，
                // 用户填的标签名会在按确定的瞬间被静默吃掉。
                val normalized = TidBlocklistCodec.normalize(value)
                homeRecommendBlockedTids = normalized
                prefs().edit {
                    putString(
                        FeaturePreferences.HOME_RECOMMEND_BLOCKED_TIDS,
                        normalized
                    )
                }
                homeRecommendBlockedTidsSummaryView?.text = ruleEntryText(
                    R.string.home_recommend_blocked_tids,
                    R.string.home_recommend_blocked_tids_empty,
                    R.string.home_recommend_blocked_tids_current,
                    recommendationRuleCount(normalized, tags = true)
                )
            }
        }
    }
    textView(key = "EnhanceSettingsSections:877",
        lparams = params(widthMatchParent = true)
    ) {
        alpha = 0.6f
        setLineSpacing(6f, 1f)
        text = stringResource(R.string.home_recommend_blocked_tids_tip)
        textColor = colorResource(R.color.colorTextDark)
        textSize = 12f
    }
    textView(key = "EnhanceSettingsSections:886",
        lparams = params(widthMatchParent = true) { topMargin = 12.dp }
    ) {
        homeRecommendBlockedAuthorsSummaryView = this
        text = ruleEntryText(
            R.string.home_recommend_blocked_authors,
            R.string.home_recommend_blocked_authors_empty,
            R.string.home_recommend_blocked_authors_current,
            recommendationRuleCount(homeRecommendBlockedAuthors, tags = false)
        )
        textColor = colorResource(R.color.colorTextGray)
        textSize = 15f
        maxLines = 3
        ellipsize = TextUtils.TruncateAt.END
        setLineSpacing(5f, 1f)
        setPadding(12.dp, 10.dp, 12.dp, 10.dp)
        background = selfRippleBackground(10f)
        isClickable = true
        isFocusable = true
        setOnClickListener {
            showRuleEditorDialog(
                R.string.home_recommend_blocked_authors,
                R.string.home_recommend_blocked_authors_hint,
                prefs().getString(FeaturePreferences.HOME_RECOMMEND_BLOCKED_AUTHORS, "").orEmpty(),
                anchor = it
            ) { value ->
                val normalized = ExactRuleSetCodec.encode(ExactRuleSetCodec.parse(value))
                homeRecommendBlockedAuthors = normalized
                prefs().edit {
                    putString(
                        FeaturePreferences.HOME_RECOMMEND_BLOCKED_AUTHORS,
                        normalized
                    )
                }
                homeRecommendBlockedAuthorsSummaryView?.text = ruleEntryText(
                    R.string.home_recommend_blocked_authors,
                    R.string.home_recommend_blocked_authors_empty,
                    R.string.home_recommend_blocked_authors_current,
                    recommendationRuleCount(normalized, tags = false)
                )
            }
        }
    }
    textView(key = "EnhanceSettingsSections:929",
        lparams = params(widthMatchParent = true)
    ) {
        alpha = 0.6f
        setLineSpacing(6f, 1f)
        text = stringResource(R.string.home_recommend_blocked_authors_tip)
        textColor = colorResource(R.color.colorTextDark)
        textSize = 12f
    }
    textView(key = "EnhanceSettingsSections:938", lparams = params(widthMatchParent = true) { topMargin = 12.dp }) {
        text = stringResource(R.string.recommendation_blocklist_manage)
        textColor = colorResource(R.color.colorTextGray)
        textSize = 15f
        setPadding(12.dp, 10.dp, 12.dp, 10.dp)
        background = selfRippleBackground(10f)
        isClickable = true
        isFocusable = true
        // 「自动确认新增屏蔽标签」的开关本体在这个弹窗里，设置树上没有它自己的行；
        // 公告导航落到这一行入口，点进去再打开面板。少了这句，那条 highlight 的
        // 跳转会走 revealHighlightDestination 的 target==null 分支，只弹一句"不可用"。
        settingsDestinations.bind("home.recommend.feedback_auto_confirm", this)
        setOnClickListener {
            showRecommendationBlocklistDialog(anchor = it) { refreshRecommendationBlocklistSummaries() }
        }
    }
    textView(key = "EnhanceSettingsSections:954", lparams = params(widthMatchParent = true)) {
        alpha = 0.6f
        setLineSpacing(6f, 1f)
        text = stringResource(R.string.recommendation_blocklist_manage_tip)
        textColor = colorResource(R.color.colorTextDark)
        textSize = 12f
    }
    // 强力模式是总开关下面的二级勾选面板入口，总开关关着时置灰（宿主侧它只在总开关开着时生效）。
    // 面板里两项独立：屏蔽发布者；获取 access_key（推荐预检，实际生效还要通用授权）。
    materialSwitch(key = "EnhanceSettingsSections:963",
        lparams = params(widthMatchParent = true) {
            topMargin = 12.dp
            bottomMargin = 5.dp
        }
    ) {
        bindFavoriteSwitch(this, FeaturePreferences.BLOCK_AI_DECLARED_VIDEOS, directToggle = true)
        text = stringResource(R.string.block_ai_declared_videos)
        settingsDestinations.bind(SettingsCatalog.ID_AI_DECLARED_VIDEOS_BLOCKED, this)
        isAllCaps = false
        textColor = colorResource(R.color.colorTextGray)
        textSize = 15f
        isChecked = blockAiDeclaredVideos
        setOnCheckedChangeListener { button, checked ->
            applyModeledToggle(FeaturePreferences.BLOCK_AI_DECLARED_VIDEOS, checked, button)
        }
    }
    textView(key = "EnhanceSettingsSections:988", lparams = params(widthMatchParent = true)) {
        alpha = 0.6f
        setLineSpacing(6f, 1f)
        text = stringResource(R.string.block_ai_declared_videos_tip)
        textColor = colorResource(R.color.colorTextDark)
        textSize = 12f
    }
    linearLayout(key = "EnhanceSettingsSections:995",
        lparams = params(widthMatchParent = true) {
            topMargin = 8.dp
            bottomMargin = 5.dp
        },
        init = {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = selfRippleBackground(10f)
            updatePadding(horizontal = 4.dp, vertical = 9.dp)
            isClickable = true
            isFocusable = true
            contentDescription = stringResource(R.string.block_ai_declared_videos_strong_mode)
            settingsDestinations.bind(SettingsCatalog.ID_AI_DECLARED_VIDEOS_STRONG_MODE, this)
            settingsDestinations.bind(SettingsCatalog.ID_AI_DECLARED_VIDEOS_PRECHECK, this)
            setOnClickListener { showAiStrongModeDialog(it) }
            aiStrongModeEntry = this
            isEnabled = blockAiDeclaredVideos
            alpha = if (blockAiDeclaredVideos) 1f else 0.5f
        }
    ) {
        linearLayout(key = "EnhanceSettingsSections:1016",
            lparams = params { weight = 1f },
            init = { orientation = LinearLayout.VERTICAL }
        ) {
            textView(key = "EnhanceSettingsSections:1020", lparams = params(widthMatchParent = true)) {
                text = stringResource(R.string.block_ai_declared_videos_strong_mode)
                textColor = colorResource(R.color.colorTextGray)
                textSize = 15f
            }
            textView(key = "EnhanceSettingsSections:1025", lparams = params(widthMatchParent = true) { topMargin = 4.dp }) {
                aiStrongModeSummaryView = this
                alpha = 0.68f
                text = aiStrongModeSummary()
                textColor = colorResource(R.color.colorTextDark)
                textSize = 12f
            }
            // 供设置搜索命中面板里的两项。
            textView(key = "EnhanceSettingsSections:1033", lparams = params(widthMatchParent = true)) {
                visibility = View.GONE
                text = listOf(R.string.ai_declared_block_author, R.string.ai_declared_precheck)
                    .joinToString(" · ") { stringResource(it) }
            }
        }
        imageView(key = "EnhanceSettingsSections:1039", lparams = params(18.dp, 18.dp)) {
            setImageResource(R.drawable.ic_chevron_down)
            rotation = -90f
            alpha = 0.8f
            imageTintList = stateColorResource(R.color.colorTextGray)
        }
    }
    materialSwitch(key = "EnhanceSettingsSections:1046",
        lparams = params(widthMatchParent = true) {
            topMargin = 12.dp
            bottomMargin = 5.dp
        }
    ) {
        bindFavoriteSwitch(this, FeaturePreferences.HOME_VERTICAL_OPEN_DETAIL, directToggle = true)
        text = stringResource(R.string.home_vertical_open_detail)
        isAllCaps = false
        textColor = colorResource(R.color.colorTextGray)
        textSize = 15f
        isChecked = homeVerticalOpenDetail
        setOnCheckedChangeListener { button, checked ->
            applyModeledToggle(FeaturePreferences.HOME_VERTICAL_OPEN_DETAIL, checked, button)
        }
    }
    textView(key = "EnhanceSettingsSections:1076",
        lparams = params(widthMatchParent = true)
    ) {
        alpha = 0.6f
        setLineSpacing(6f, 1f)
        text = stringResource(R.string.home_vertical_open_detail_tip)
        textColor = colorResource(R.color.colorTextDark)
        textSize = 12f
    }
    materialSwitch(key = "EnhanceSettingsSections:1085",
        lparams = params(widthMatchParent = true) {
            topMargin = 8.dp
            bottomMargin = 5.dp
        }
    ) {
        bindFavoriteSwitch(this, FeaturePreferences.PREFER_DYNAMIC_VIDEO_TAB, directToggle = true)
        text = stringResource(R.string.prefer_dynamic_video_tab)
        isAllCaps = false
        textColor = colorResource(R.color.colorTextGray)
        textSize = 15f
        isChecked = preferDynamicVideoTab
        setOnCheckedChangeListener { button, checked ->
            applyModeledToggle(FeaturePreferences.PREFER_DYNAMIC_VIDEO_TAB, checked, button)
        }
    }
    textView(key = "EnhanceSettingsSections:1115",
        lparams = params(widthMatchParent = true)
    ) {
        alpha = 0.6f
        setLineSpacing(6f, 1f)
        text = stringResource(R.string.prefer_dynamic_video_tab_tip)
        textColor = colorResource(R.color.colorTextDark)
        textSize = 12f
    }
    materialSwitch(key = "EnhanceSettingsSections:detailAutoExpand",
        lparams = params(widthMatchParent = true) {
            topMargin = 12.dp
            bottomMargin = 5.dp
        }
    ) {
        bindFavoriteSwitch(this, FeaturePreferences.DETAIL_AUTO_EXPAND, directToggle = true)
        text = stringResource(R.string.detail_auto_expand_enabled)
        isAllCaps = false
        textColor = colorResource(R.color.colorTextGray)
        textSize = 15f
        isChecked = detailAutoExpand
        setOnCheckedChangeListener { button, checked ->
            applyModeledToggle(FeaturePreferences.DETAIL_AUTO_EXPAND, checked, button)
        }
    }
    textView(key = "EnhanceSettingsSections:detailAutoExpandTip",
        lparams = params(widthMatchParent = true)
    ) {
        alpha = 0.6f
        setLineSpacing(6f, 1f)
        text = stringResource(R.string.detail_auto_expand_tip)
        textColor = colorResource(R.color.colorTextDark)
        textSize = 12f
    }
}

/** 规则行的摘要：标题加上规则条数；写错或被拒绝的条目单独计数，免得用户以为已经生效。 */
internal fun MainActivity.cloudKeyFreezeRulesSummary(): String {
    val parsed = CloudKeyFreezeRules.parse(cloudKeyFreezeRules)
    val dropped = parsed.rejected + parsed.protectedRejected
    return getString(R.string.cloud_key_freeze_rules) + "\n" + when {
        parsed.isEmpty && dropped == 0 -> getString(R.string.cloud_key_freeze_rules_empty)
        dropped == 0 -> getString(R.string.cloud_key_freeze_rules_current, parsed.rules.size)
        else -> getString(R.string.cloud_key_freeze_rules_rejected, parsed.rules.size, dropped)
    }
}

// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

@file:Suppress("SetTextI18n")

package com.Bilibili_Innocent_Lab.xposedmodule.ui.activity

import com.Bilibili_Innocent_Lab.xposedmodule.ui.activity.MainActivity.AdvancedSettingsCategory

import com.Bilibili_Innocent_Lab.xposedmodule.ui.meguviz.LinearSettingsScope
import com.Bilibili_Innocent_Lab.xposedmodule.ui.meguviz.segmentScrubRow

import com.Bilibili_Innocent_Lab.xposedmodule.runtime.compat.CommunicationCompatibilityStore
import android.content.Intent
import android.graphics.Typeface
import io.github.jichuo1.meguviz.drawable.android.RecipeDrawable
import io.github.jichuo1.meguviz.drawable.model.DrawingRecipe
import io.github.jichuo1.meguviz.drawable.model.FillSpec
import io.github.jichuo1.meguviz.drawable.model.Length
import io.github.jichuo1.meguviz.drawable.model.ShapeSpec
import android.util.Log
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.core.widget.doAfterTextChanged
import androidx.core.view.setPadding
import androidx.core.view.updateMargins
import androidx.core.view.updatePadding
import com.Bilibili_Innocent_Lab.xposedmodule.R
import com.Bilibili_Innocent_Lab.xposedmodule.settings.backup.SettingsCatalog
import io.github.jichuo1.meguviz.android.extensions.AndroidVersion
import io.github.jichuo1.meguviz.android.extensions.textColor
import io.github.jichuo1.meguviz.android.extensions.toast
import io.github.jichuo1.meguviz.android.extensions.updateMargins
import io.github.jichuo1.meguviz.android.extensions.updatePadding
import com.Bilibili_Innocent_Lab.xposedmodule.settings.ModuleUiSettings
import com.Bilibili_Innocent_Lab.xposedmodule.settings.prefs
import com.Bilibili_Innocent_Lab.xposedmodule.hook.HookEntry
import com.Bilibili_Innocent_Lab.xposedmodule.hook.RoamingCompatHook
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.FeaturePreferences
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.SemanticSource
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.FreeCopyConfigStore
import com.Bilibili_Innocent_Lab.xposedmodule.settings.appearance.MaterialColorSpec
import com.Bilibili_Innocent_Lab.xposedmodule.settings.appearance.MaterialColorSpecStore
import com.Bilibili_Innocent_Lab.xposedmodule.settings.appearance.ModalBackdropBlurStore
import com.Bilibili_Innocent_Lab.xposedmodule.ui.PredictiveBack
import com.lumen.coacervation.engine.LumenEngine
import com.lumen.coacervation.engine.model.SkinId
import android.widget.LinearLayout as NativeLinearLayout
import androidx.core.graphics.ColorUtils
import androidx.core.content.edit
import android.R as Android_R
import com.Bilibili_Innocent_Lab.xposedmodule.ui.activity.MainActivity.SettingsSearchSection

/** 设置备份入口卡片。 */
internal fun MainActivity.settingsBackupEntryCard(scope: LinearSettingsScope) = with(scope) {
    linearLayout(key = "SettingsCardSections:55",
        lparams = params(widthMatchParent = true) {
            updateMargins(horizontal = 15.dp)
        },
        init = {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            clipChildren = false
            clipToPadding = false
            background = skinCardBackground(monetColors.surfaceVariant)
            foreground = selfRippleBackground(15f)
            updatePadding(horizontal = 15.dp, vertical = 14.dp)
            isClickable = true
            isFocusable = true
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
            settingsBackupEntryView = this
            contentDescription = buildString {
                append(stringResource(R.string.settings_backup_entry_title))
                append(". ")
                append(stringResource(R.string.settings_backup_entry_summary))
            }
            setOnClickListener {
                launchSettingsBackup()
            }
        }
    ) {
        imageView(key = "SettingsCardSections:79",
            lparams = params(22.dp, 22.dp) {
                marginEnd = 12.dp
            }
        ) {
            setImageResource(R.drawable.ic_backup_restore)
            imageTintList = stateColorResource(R.color.colorTextGray)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        linearLayout(key = "SettingsCardSections:88",
            lparams = params {
                weight = 1f
            },
            init = {
                orientation = LinearLayout.VERTICAL
                importantForAccessibility =
                    View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            }
        ) {
            textView(key = "SettingsCardSections:98", lparams = params(widthMatchParent = true)) {
                settingsBackupEntryTitleView = this
                text = stringResource(R.string.settings_backup_entry_title)
                textColor = colorResource(R.color.colorTextGray)
                textSize = 15f
                setTypeface(typeface, Typeface.BOLD)
            }
            textView(key = "SettingsCardSections:114",
                lparams = params(widthMatchParent = true) {
                    topMargin = 4.dp
                }
            ) {
                alpha = 0.68f
                text = stringResource(R.string.settings_backup_entry_summary)
                textColor = colorResource(R.color.colorTextDark)
                textSize = 12f
            }
        }
        textView(key = "SettingsCardSections:125", lparams = params(28.dp, 40.dp)) {
            gravity = Gravity.CENTER
            text = "›"
            textColor = colorResource(R.color.colorTextGray)
            textSize = 24f
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
    }
}

/** 插件管理入口卡片：点击后经容器形变展开独立插件管理二级页。 */
internal fun MainActivity.pluginManagerEntryCard(scope: LinearSettingsScope) = with(scope) {
    linearLayout(key = "SettingsCardSections:plugin-entry",
        lparams = params(widthMatchParent = true) {
            updateMargins(horizontal = 15.dp)
        },
        init = {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            clipChildren = false
            clipToPadding = false
            background = skinCardBackground(monetColors.surfaceVariant)
            foreground = selfRippleBackground(15f)
            updatePadding(horizontal = 15.dp, vertical = 14.dp)
            isClickable = true
            isFocusable = true
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
            pluginManagerEntryView = this
            contentDescription = buildString {
                append(stringResource(R.string.plugin_manager_entry_title))
                append(". ")
                append(stringResource(R.string.plugin_manager_entry_summary))
            }
            setOnClickListener {
                launchPluginManager()
            }
        }
    ) {
        imageView(key = "SettingsCardSections:plugin-icon",
            lparams = params(22.dp, 22.dp) {
                marginEnd = 12.dp
            }
        ) {
            setImageResource(R.drawable.ic_plugin_manager)
            imageTintList = stateColorResource(R.color.colorTextGray)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        linearLayout(key = "SettingsCardSections:plugin-text-col",
            lparams = params {
                weight = 1f
            },
            init = {
                orientation = LinearLayout.VERTICAL
                importantForAccessibility =
                    View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            }
        ) {
            textView(key = "SettingsCardSections:plugin-title", lparams = params(widthMatchParent = true)) {
                pluginManagerEntryTitleView = this
                text = stringResource(R.string.plugin_manager_entry_title)
                textColor = colorResource(R.color.colorTextGray)
                textSize = 15f
                setTypeface(typeface, Typeface.BOLD)
            }
            textView(key = "SettingsCardSections:plugin-summary",
                lparams = params(widthMatchParent = true) {
                    topMargin = 4.dp
                }
            ) {
                alpha = 0.68f
                text = stringResource(R.string.plugin_manager_entry_summary)
                textColor = colorResource(R.color.colorTextDark)
                textSize = 12f
            }
        }
        textView(key = "SettingsCardSections:plugin-chevron", lparams = params(28.dp, 40.dp)) {
            gravity = Gravity.CENTER
            text = "›"
            textColor = colorResource(R.color.colorTextGray)
            textSize = 24f
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
    }
}

/** 净化设置卡片；进阶子分区的分类标题在此注册 marker，顺序必须与 AdvancedSettingsCategory 一致。 */
internal fun MainActivity.purifySettingsCard(scope: LinearSettingsScope) = with(scope) {
    expandingCard(key = "SettingsCardSections:138",
        lparams = params(widthMatchParent = true) {
            updateMargins(horizontal = 15.dp)
        },
        init = {
            purificationSettingsRoot = this
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER or Gravity.START
            setCardSurface(this@purifySettingsCard, monetColors.surfaceVariant)
            updatePadding(left = 15.dp, top = 15.dp, right = 15.dp, bottom = 15.dp)
        }
    ) {
        // 大类主标题：净化
        linearLayout(key = "SettingsCardSections:151",
            lparams = params(widthMatchParent = true) {
                bottomMargin = 12.dp
            },
            init = {
                gravity = Gravity.CENTER or Gravity.START
            }
        ) {
            imageView(key = "SettingsCardSections:159",
                lparams = params(15.dp, 15.dp) {
                    marginEnd = 10.dp
                }
            ) {
                setImageResource(R.drawable.ic_purify)
                imageTintList = stateColorResource(R.color.colorTextGray)
            }
            textView(key = "SettingsCardSections:167",
                lparams = params(widthMatchParent = true)
            ) {
                alpha = 0.85f
                isSingleLine = true
                text = stringResource(R.string.purify_settings)
                textColor = colorResource(R.color.colorTextGray)
                textSize = 12f
            }
        }
        // 子项 1：视频提及游戏广告
        textView(key = "SettingsCardSections:178",
            lparams = params(widthMatchParent = true) {
                bottomMargin = 4.dp
            }
        ) {
            alpha = 0.7f
            isSingleLine = true
            text = stringResource(R.string.gamecard_ad_settings)
            textColor = colorResource(R.color.colorTextGray)
            textSize = 11f
        }
        materialSwitch(key = "SettingsCardSections:189",
            lparams = params(widthMatchParent = true) {
                bottomMargin = 5.dp
            }
        ) {
            bindFavoriteSwitch(this, HookEntry.PREF_GAMECARD_ENABLED, directToggle = true)
            text = stringResource(R.string.gamecard_ad_enable)
            isAllCaps = false
            textColor = colorResource(R.color.colorTextGray)
            textSize = 15f
            isChecked = gamecardAdEnabled
            setOnCheckedChangeListener { button, checked ->
            applyModeledToggle(HookEntry.PREF_GAMECARD_ENABLED, checked, button)
        }
        }
        textView(key = "SettingsCardSections:209",
            lparams = params(widthMatchParent = true) {
                topMargin = 5.dp
            }
        ) {
            alpha = 0.6f
            setLineSpacing(6f, 1f)
            text = stringResource(R.string.gamecard_ad_tip)
            textColor = colorResource(R.color.colorTextDark)
            textSize = 12f
        }
        materialSwitch(key = "SettingsCardSections:220",
            lparams = params(widthMatchParent = true) {
                topMargin = 12.dp
                bottomMargin = 5.dp
            }
        ) {
            bindFavoriteSwitch(this, FeaturePreferences.HIDE_VIDEO_DETAIL_APP_PROMOTION, directToggle = true)
            text = stringResource(R.string.hide_video_detail_app_promotion)
            isAllCaps = false
            textColor = colorResource(R.color.colorTextGray)
            textSize = 15f
            isChecked = hideVideoDetailAppPromotion
            setOnCheckedChangeListener { button, checked ->
            applyModeledToggle(FeaturePreferences.HIDE_VIDEO_DETAIL_APP_PROMOTION, checked, button)
        }
        }
        textView(key = "SettingsCardSections:250",
            lparams = params(widthMatchParent = true)
        ) {
            alpha = 0.6f
            setLineSpacing(6f, 1f)
            text = stringResource(R.string.hide_video_detail_app_promotion_tip)
            textColor = colorResource(R.color.colorTextDark)
            textSize = 12f
        }
        textView(key = "SettingsCardSections:detailAppPromotionUgcOverlapHint",
            lparams = params(widthMatchParent = true) {
                topMargin = 4.dp
            }
        ) {
            detailAppPromotionOverlapHintView = this
            visibility = if (videoRelateUgcOnly) View.VISIBLE else View.GONE
            alpha = 0.82f
            setLineSpacing(5f, 1f)
            text = stringResource(R.string.hide_video_detail_app_promotion_ugc_overlap_tip)
            textColor = monetColors.primary
            textSize = 12f
        }
        // 关注 UP 主后弹出的“你可能感兴趣”推荐 UP 卡（视频详情页推广，归入详情页广告下）
        materialSwitch(key = "SettingsCardSections:followUpRecommend",
            lparams = params(widthMatchParent = true) {
                topMargin = 12.dp
                bottomMargin = 5.dp
            }
        ) {
            bindFavoriteSwitch(this, FeaturePreferences.HIDE_FOLLOW_UP_RECOMMEND, directToggle = true)
            text = stringResource(R.string.hide_follow_up_recommend)
            isAllCaps = false
            textColor = colorResource(R.color.colorTextGray)
            textSize = 15f
            isChecked = hideFollowUpRecommend
            setOnCheckedChangeListener { button, checked ->
                applyModeledToggle(FeaturePreferences.HIDE_FOLLOW_UP_RECOMMEND, checked, button)
            }
        }
        textView(key = "SettingsCardSections:followUpRecommendTip",
            lparams = params(widthMatchParent = true)
        ) {
            alpha = 0.6f
            setLineSpacing(6f, 1f)
            text = stringResource(R.string.hide_follow_up_recommend_tip)
            textColor = colorResource(R.color.colorTextDark)
            textSize = 12f
        }
        // 隐藏 UP主分享好物推广（简介区商品广告——归类到视频详细页广告下）
        materialSwitch(key = "SettingsCardSections:260",
            lparams = params(widthMatchParent = true) {
                topMargin = 12.dp
                bottomMargin = 5.dp
            }
        ) {
            bindFavoriteSwitch(this, HookEntry.PREF_MERCH_ENABLED, directToggle = true)
            text = stringResource(R.string.merch_ad_enable)
            isAllCaps = false
            textColor = colorResource(R.color.colorTextGray)
            textSize = 15f
            isChecked = merchAdEnabled
            setOnCheckedChangeListener { button, checked ->
            applyModeledToggle(HookEntry.PREF_MERCH_ENABLED, checked, button)
        }
        }
        textView(key = "SettingsCardSections:281",
            lparams = params(widthMatchParent = true) {
                topMargin = 0.dp
            }
        ) {
            alpha = 0.6f
            setLineSpacing(6f, 1f)
            text = stringResource(R.string.merch_ad_tip)
            textColor = colorResource(R.color.colorTextDark)
            textSize = 12f
        }
        // 视频暂停页广告（暂停视频后可能弹出的推广大卡；原实验性功能正式化）
        materialSwitch(key = "SettingsCardSections:293",
            lparams = params(widthMatchParent = true) {
                topMargin = 12.dp
                bottomMargin = 5.dp
            }
        ) {
            bindFavoriteSwitch(this, HookEntry.PREF_ENABLED, directToggle = true)
            text = stringResource(R.string.paused_page_ad_enable)
            isAllCaps = false
            textColor = colorResource(R.color.colorTextGray)
            textSize = 15f
            isChecked = adskipEnabled
            setOnCheckedChangeListener { button, checked ->
            applyModeledToggle(HookEntry.PREF_ENABLED, checked, button)
        }
        }
        textView(key = "SettingsCardSections:314",
            lparams = params(widthMatchParent = true) {
                topMargin = 0.dp
            }
        ) {
            alpha = 0.6f
            setLineSpacing(6f, 1f)
            text = stringResource(R.string.paused_page_ad_tip)
            textColor = colorResource(R.color.colorTextDark)
            textSize = 12f
        }
        // 功能区分隔线
        frameLayout(key = "SettingsCardSections:326",
            lparams = params(widthMatchParent = true, height = 1.dp) {
                topMargin = 14.dp
                bottomMargin = 14.dp
            },
            init = {
                setBackgroundColor(ColorUtils.setAlphaComponent(colorResource(R.color.colorTextGray), 0x40))
            }
        )
        // 子项 2：首页大卡轮播
        textView(key = "SettingsCardSections:336",
            lparams = params(widthMatchParent = true) {
                bottomMargin = 4.dp
            }
        ) {
            alpha = 0.7f
            isSingleLine = true
            text = stringResource(R.string.banner_ad_settings)
            textColor = colorResource(R.color.colorTextGray)
            textSize = 11f
        }
        materialSwitch(key = "SettingsCardSections:347",
            lparams = params(widthMatchParent = true) {
                bottomMargin = 5.dp
            }
        ) {
            bindFavoriteSwitch(this, HookEntry.PREF_BANNER_ENABLED, directToggle = true)
            text = stringResource(R.string.banner_ad_enable)
            isAllCaps = false
            textColor = colorResource(R.color.colorTextGray)
            textSize = 15f
            isChecked = bannerAdEnabled
            setOnCheckedChangeListener { button, checked ->
            applyModeledToggle(HookEntry.PREF_BANNER_ENABLED, checked, button)
        }
        }
        textView(key = "SettingsCardSections:367",
            lparams = params(widthMatchParent = true) {
                topMargin = 5.dp
            }
        ) {
            alpha = 0.6f
            setLineSpacing(6f, 1f)
            text = stringResource(R.string.banner_ad_tip)
            textColor = colorResource(R.color.colorTextDark)
            textSize = 12f
        }
        expandingCard(key = "SettingsCardSections:378",
            lparams = params(widthMatchParent = true) {
                topMargin = 14.dp
            },
            init = {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER or Gravity.START
                setCardSurface(this@purifySettingsCard, monetColors.surface, 12f)
                updatePadding(
                    left = SettingsMenuSpacing.ADVANCED_SHELL_DP.dp,
                    top = 5.dp,
                    right = SettingsMenuSpacing.ADVANCED_SHELL_DP.dp,
                    bottom = 5.dp
                )
            }
        ) {
            linearLayout(key = "SettingsCardSections:394",
                lparams = params(widthMatchParent = true),
                init = {
                    gravity = Gravity.CENTER or Gravity.START
                    updatePadding(vertical = 10.dp)
                    background = selfRippleBackground(10f)
                    isClickable = true
                    isFocusable = true
                    setOnClickListener { toggleSecondaryMenu(SettingsSearchSection.PURIFICATION_ADVANCED) }
                }
            ) {
                imageView(key = "SettingsCardSections:402",
                    lparams = params(15.dp, 15.dp) {
                        marginEnd = 10.dp
                    }
                ) {
                    setImageResource(R.drawable.ic_purify)
                    imageTintList = stateColorResource(R.color.colorTextGray)
                }
                textView(key = "SettingsCardSections:410",
                    lparams = params { weight = 1f }
                ) {
                    alpha = 0.85f
                    maxLines = 2
                    text = stringResource(R.string.purification_advanced_settings)
                    textColor = colorResource(R.color.colorTextGray)
                    textSize = 12f
                }
                imageView(key = "SettingsCardSections:419",
                    lparams = params(18.dp, 18.dp)
                ) {
                    purificationAdvancedChevron = this
                    setImageResource(R.drawable.ic_chevron_down)
                    imageTintList = stateColorResource(R.color.colorTextGray)
                    alpha = 0.85f
                }
            }
            linearLayout(key = "SettingsCardSections:428",
                lparams = params(widthMatchParent = true),
                init = {
                    orientation = LinearLayout.VERTICAL
                    visibility = View.GONE
                    purificationAdvancedContent = this
                    updatePadding(bottom = 10.dp)
                }
            ) {
                deferStep { purifyHomeCategory(advancedCategoryScope(AdvancedSettingsCategory.PURIFY_HOME)) }
                deferStep { purifyNavigationCategory(advancedCategoryScope(AdvancedSettingsCategory.PURIFY_NAVIGATION)) }
                deferStep { purifySearchCategory(advancedCategoryScope(AdvancedSettingsCategory.PURIFY_SEARCH)) }
                deferStep { purifyMineCategory(advancedCategoryScope(AdvancedSettingsCategory.PURIFY_MINE)) }
                deferStep { purifyPlaybackCategory(advancedCategoryScope(AdvancedSettingsCategory.PURIFY_PLAYBACK)) }
                deferStep { purifyCommentsCategory(advancedCategoryScope(AdvancedSettingsCategory.PURIFY_COMMENTS)) }
                deferStep { purifyStartupCategory(advancedCategoryScope(AdvancedSettingsCategory.PURIFY_STARTUP)) }
                deferStep { purifyShareCategory(advancedCategoryScope(AdvancedSettingsCategory.PURIFY_SHARE)) }
                deferStep { purifySharedCategory(advancedCategoryScope(AdvancedSettingsCategory.PURIFY_SHARED)) }
            }
        }
    }
}

/** 增强设置卡片；进阶子分区的分类标题在此注册 marker，顺序必须与 AdvancedSettingsCategory 一致。 */
/**
 * @param uiSettings 只有播放能力那一组是**按动态 key 循环**建开关的，拿不到对应的镜像字段，
 *   所以要有偏好快照。刻意用参数而不是字段：快照只在构建期有效，写回偏好之后它就是过期的
 *   （见 AGENTS.md 里 `uiSettings` 那条红线）。进阶分类被推迟成独立步骤（见 [SettingsPagePlan]），
 *   所以传的是读取函数，由播放分类的步骤在**执行时**才读，而不是壳构建时就读一份。
 */
internal fun MainActivity.enhancementSettingsCard(
    scope: LinearSettingsScope,
    uiSettings: () -> ModuleUiSettings
) = with(scope) {
    expandingCard(key = "SettingsCardSections:462",
        lparams = params(widthMatchParent = true) {
            updateMargins(horizontal = 15.dp)
        },
        init = {
            enhancementSettingsRoot = this
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER or Gravity.START
            setCardSurface(this@enhancementSettingsCard, monetColors.surfaceVariant)
            updatePadding(left = 15.dp, top = 15.dp, right = 15.dp, bottom = 15.dp)
        }
    ) {
        linearLayout(key = "SettingsCardSections:474",
            lparams = params(widthMatchParent = true) {
                bottomMargin = 12.dp
            },
            init = {
                gravity = Gravity.CENTER or Gravity.START
            }
        ) {
            imageView(key = "SettingsCardSections:482",
                lparams = params(15.dp, 15.dp) {
                    marginEnd = 10.dp
                }
            ) {
                setImageResource(R.drawable.ic_enhancement)
                imageTintList = stateColorResource(R.color.colorTextGray)
            }
            textView(key = "SettingsCardSections:490",
                lparams = params(widthMatchParent = true)
            ) {
                alpha = 0.85f
                isSingleLine = true
                text = stringResource(R.string.enhancement_settings)
                textColor = colorResource(R.color.colorTextGray)
                textSize = 12f
            }
        }
        // 自由复制能力保留在增强栏，气泡外观由美化栏管理。
        textView(key = "SettingsCardSections:501",
            lparams = params(widthMatchParent = true) {
                bottomMargin = 4.dp
            }
        ) {
            alpha = 0.7f
            isSingleLine = true
            text = stringResource(R.string.free_copy_title)
            textColor = colorResource(R.color.colorTextGray)
            textSize = 11f
        }
        materialSwitch(key = "SettingsCardSections:512",
            lparams = params(widthMatchParent = true) {
                bottomMargin = 5.dp
            }
        ) {
            bindFavoriteSwitch(this, HookEntry.PREF_FREE_COPY_ENABLED, directToggle = true)
            text = stringResource(R.string.free_copy_enable)
            isAllCaps = false
            textColor = colorResource(R.color.colorTextGray)
            textSize = 15f
            isChecked = freeCopyEnabled
            setOnCheckedChangeListener { button, checked ->
            applyModeledToggle(HookEntry.PREF_FREE_COPY_ENABLED, checked, button)
        }
        }
        textView(key = "SettingsCardSections:541",
            lparams = params(widthMatchParent = true) {
                topMargin = 5.dp
            }
        ) {
            alpha = 0.6f
            setLineSpacing(6f, 1f)
            text = stringResource(R.string.free_copy_tip)
            textColor = colorResource(R.color.colorTextDark)
            textSize = 12f
        }
        // 简介长按自由复制（与评论复制并列，共用同一气泡样式）
        materialSwitch(key = "SettingsCardSections:553",
            lparams = params(widthMatchParent = true) {
                topMargin = 5.dp
                bottomMargin = 5.dp
            }
        ) {
            bindFavoriteSwitch(this, HookEntry.PREF_FREE_COPY_DESC_ENABLED, directToggle = true)
            text = stringResource(R.string.free_copy_desc_enable)
            isAllCaps = false
            textColor = colorResource(R.color.colorTextGray)
            textSize = 15f
            isChecked = freeCopyDescEnabled
            setOnCheckedChangeListener { button, checked ->
            applyModeledToggle(HookEntry.PREF_FREE_COPY_DESC_ENABLED, checked, button)
        }
        }
        textView(key = "SettingsCardSections:583",
            lparams = params(widthMatchParent = true) {
                topMargin = 0.dp
            }
        ) {
            alpha = 0.6f
            setLineSpacing(6f, 1f)
            text = stringResource(R.string.free_copy_desc_tip)
            textColor = colorResource(R.color.colorTextDark)
            textSize = 12f
        }
        // 标题长按自由复制（与评论、简介并列，共用同一气泡样式；默认关闭，重启宿主生效）
        materialSwitch(key = "SettingsCardSections:freeCopyTitle",
            lparams = params(widthMatchParent = true) {
                topMargin = 5.dp
                bottomMargin = 5.dp
            }
        ) {
            bindFavoriteSwitch(this, FeaturePreferences.FREE_COPY_TITLE_ENABLED, directToggle = true)
            text = stringResource(R.string.free_copy_video_title_enable)
            isAllCaps = false
            textColor = colorResource(R.color.colorTextGray)
            textSize = 15f
            isChecked = freeCopyTitleEnabled
            setOnCheckedChangeListener { button, checked ->
            applyModeledToggle(FeaturePreferences.FREE_COPY_TITLE_ENABLED, checked, button)
        }
        }
        textView(key = "SettingsCardSections:freeCopyTitleTip",
            lparams = params(widthMatchParent = true) {
                topMargin = 0.dp
            }
        ) {
            alpha = 0.6f
            setLineSpacing(6f, 1f)
            text = stringResource(R.string.free_copy_video_title_tip)
            textColor = colorResource(R.color.colorTextDark)
            textSize = 12f
        }
        // 功能区分隔线
        frameLayout(key = "SettingsCardSections:replyTopologyDivider",
            lparams = params(widthMatchParent = true, height = 1.dp) {
                topMargin = 14.dp
                bottomMargin = 14.dp
            },
            init = {
                setBackgroundColor(ColorUtils.setAlphaComponent(colorResource(R.color.colorTextGray), 0x40))
            }
        )
        // 回复脉络（增强栏一级入口，与自由复制并列）
        textView(key = "SettingsCardSections:replyTopologyTitle",
            lparams = params(widthMatchParent = true) {
                bottomMargin = 4.dp
            }
        ) {
            alpha = 0.7f
            isSingleLine = true
            text = stringResource(R.string.reply_topology_section_title)
            textColor = colorResource(R.color.colorTextGray)
            textSize = 11f
        }
        materialSwitch(key = "SettingsCardSections:replyTopologySwitch",
            lparams = params(widthMatchParent = true) {
                bottomMargin = 5.dp
            }
        ) {
            bindFavoriteSwitch(this, FeaturePreferences.REPLY_TOPOLOGY_ENABLED, directToggle = true)
            text = stringResource(R.string.reply_topology_enabled)
            isAllCaps = false
            textColor = colorResource(R.color.colorTextGray)
            textSize = 15f
            isChecked = replyTopologyEnabled
            setOnCheckedChangeListener { button, checked ->
                applyModeledToggle(FeaturePreferences.REPLY_TOPOLOGY_ENABLED, checked, button)
            }
        }
        textView(key = "SettingsCardSections:replyTopologyTip",
            lparams = params(widthMatchParent = true) {
                topMargin = 0.dp
            }
        ) {
            alpha = 0.6f
            setLineSpacing(6f, 1f)
            text = stringResource(R.string.reply_topology_enabled_tip)
            textColor = colorResource(R.color.colorTextDark)
            textSize = 12f
        }
        expandingCard(key = "SettingsCardSections:594",
            lparams = params(widthMatchParent = true) {
                topMargin = 14.dp
            },
            init = {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER or Gravity.START
                setCardSurface(this@enhancementSettingsCard, monetColors.surface, 12f)
                updatePadding(
                    left = SettingsMenuSpacing.ADVANCED_SHELL_DP.dp,
                    top = 5.dp,
                    right = SettingsMenuSpacing.ADVANCED_SHELL_DP.dp,
                    bottom = 5.dp
                )
            }
        ) {
            linearLayout(key = "SettingsCardSections:610",
                lparams = params(widthMatchParent = true),
                init = {
                    gravity = Gravity.CENTER or Gravity.START
                    updatePadding(vertical = 10.dp)
                    background = selfRippleBackground(10f)
                    isClickable = true
                    isFocusable = true
                    setOnClickListener { toggleSecondaryMenu(SettingsSearchSection.ENHANCEMENT_ADVANCED) }
                }
            ) {
                imageView(key = "SettingsCardSections:618",
                    lparams = params(15.dp, 15.dp) {
                        marginEnd = 10.dp
                    }
                ) {
                    setImageResource(R.drawable.ic_enhancement)
                    imageTintList = stateColorResource(R.color.colorTextGray)
                }
                textView(key = "SettingsCardSections:626",
                    lparams = params { weight = 1f }
                ) {
                    alpha = 0.85f
                    maxLines = 2
                    text = stringResource(R.string.enhancement_advanced_settings)
                    textColor = colorResource(R.color.colorTextGray)
                    textSize = 12f
                }
                imageView(key = "SettingsCardSections:635",
                    lparams = params(18.dp, 18.dp)
                ) {
                    enhancementAdvancedChevron = this
                    setImageResource(R.drawable.ic_chevron_down)
                    imageTintList = stateColorResource(R.color.colorTextGray)
                    alpha = 0.85f
                }
            }
            linearLayout(key = "SettingsCardSections:644",
                lparams = params(widthMatchParent = true),
                init = {
                    orientation = LinearLayout.VERTICAL
                    visibility = View.GONE
                    enhancementAdvancedContent = this
                    // 12dp 留白由共享分组构建器提供，此处不得重复叠加。
                    updatePadding(bottom = 10.dp)
                }
            ) {
                deferStep { enhanceBrowsingCategory(advancedCategoryScope(AdvancedSettingsCategory.ENHANCE_BROWSING)) }
                deferStep { enhancePlaybackCategory(advancedCategoryScope(AdvancedSettingsCategory.ENHANCE_PLAYBACK), uiSettings()) }
                deferStep { enhanceLiveCategory(advancedCategoryScope(AdvancedSettingsCategory.ENHANCE_LIVE)) }
                deferStep { enhanceCommentsCategory(advancedCategoryScope(AdvancedSettingsCategory.ENHANCE_COMMENTS)) }
                deferStep { enhanceDisplayCategory(advancedCategoryScope(AdvancedSettingsCategory.ENHANCE_DISPLAY)) }
                deferStep { enhanceSystemCategory(advancedCategoryScope(AdvancedSettingsCategory.ENHANCE_SYSTEM)) }
            }
        }
    }
}

/**
 * 宿主外观统一入口；复用原控件、偏好键及收藏监听器。
 *
 * 卡片壳之后，每个外观区段是一个推迟步骤（见 [SettingsPagePlan]），按源码顺序紧随壳执行，
 * 同步补完的构建顺序与拆分前逐语句一致；每段在**执行时**才读取镜像字段，不使用壳构建时读好的值。
 */
internal fun MainActivity.beautificationSettingsCard(scope: LinearSettingsScope) = with(scope) {
    linearLayout(key = "SettingsCardSections:668",
        lparams = params(widthMatchParent = true) {
            updateMargins(horizontal = 15.dp)
        },
        init = {
            beautificationSettingsRoot = this
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER or Gravity.START
            background = skinCardBackground(monetColors.surfaceVariant)
            updatePadding(left = 15.dp, top = 15.dp, right = 15.dp, bottom = 15.dp)
        }
    ) {
        // 步骤：顶栏
        deferStep {
            hostAppearanceHeading(this, R.string.host_appearance_top_bar)
            hostTopBarAppearanceRows(this)
        }
        // 步骤：底栏
        deferStep {
            hostAppearanceHeading(this, R.string.host_appearance_bottom_bar)
            hostBottomBarAppearanceRows(this)
        }
        // 步骤：视频卡片与背景
        deferStep {
            hostAppearanceHeading(this, R.string.host_appearance_video_cards)
            hostVideoCardAppearanceRows(this)
            hostBackgroundAppearanceRows(this)
        }
        deferStep {
            hostAppearanceHeading(this, R.string.host_appearance_windows)
            materialSwitch(key = "HostWindowBlur", lparams = params(widthMatchParent = true) {
                topMargin = 12.dp
                bottomMargin = 5.dp
            }) {
                bindFavoriteSwitch(this, FeaturePreferences.HOST_WINDOW_BLUR, directToggle = true)
                text = stringResource(R.string.host_window_blur)
                isAllCaps = false
                textColor = colorResource(R.color.colorTextGray)
                textSize = 15f
                isChecked = hostWindowBlur
                isEnabled = AndroidVersion.isAtLeast(AndroidVersion.S)
                setOnCheckedChangeListener { button, checked ->
                    applyModeledToggle(FeaturePreferences.HOST_WINDOW_BLUR, checked, button)
                }
            }
            textView(key = "HostWindowBlurTip", lparams = params(widthMatchParent = true)) {
                alpha = 0.6f
                setLineSpacing(6f, 1f)
                text = stringResource(R.string.host_window_blur_tip)
                textColor = colorResource(R.color.colorTextDark)
                textSize = 12f
            }
        }
        // 步骤：播放器与启动页
        deferStep {
            hostAppearanceHeading(this, R.string.host_appearance_player)
            materialSwitch(key = "SettingsCardSections:688",
                lparams = params(widthMatchParent = true) {
                    topMargin = 12.dp
                    bottomMargin = 5.dp
                }
            ) {
                bindFavoriteSwitch(this, FeaturePreferences.TRANSPARENT_PLAYER_STATUS_BAR, directToggle = true)
                text = stringResource(R.string.transparent_player_status_bar)
                isAllCaps = false
                textColor = colorResource(R.color.colorTextGray)
                textSize = 15f
                isChecked = transparentPlayerStatusBar
                setOnCheckedChangeListener { button, checked ->
                applyModeledToggle(FeaturePreferences.TRANSPARENT_PLAYER_STATUS_BAR, checked, button)
            }
            }
            textView(key = "SettingsCardSections:718",
                lparams = params(widthMatchParent = true)
            ) {
                alpha = 0.6f
                setLineSpacing(6f, 1f)
                text = stringResource(R.string.transparent_player_status_bar_tip)
                textColor = colorResource(R.color.colorTextDark)
                textSize = 12f
            }
            hostAppearanceHeading(this, R.string.host_appearance_splash)
            materialSwitch(key = "SettingsCardSections:728", lparams = params(widthMatchParent = true) { topMargin = 12.dp; bottomMargin = 5.dp }) {
                bindFavoriteSwitch(this, FeaturePreferences.BRAND_SPLASH_CUSTOM, directToggle = true)
                text = stringResource(R.string.brand_splash_custom)
                isAllCaps = false
                textColor = colorResource(R.color.colorTextGray)
                textSize = 15f
                isChecked = brandSplashCustom
                setOnCheckedChangeListener { button, checked ->
                applyModeledToggle(FeaturePreferences.BRAND_SPLASH_CUSTOM, checked, button)
            }
            }
            textView(key = "SettingsCardSections:744", lparams = params(widthMatchParent = true)) {
                alpha = 0.6f
                setLineSpacing(6f, 1f)
                text = stringResource(R.string.brand_splash_custom_tip)
                textColor = colorResource(R.color.colorTextDark)
                textSize = 12f
            }
            materialSwitch(key = "SettingsCardSections:751",
                lparams = params(widthMatchParent = true) {
                    topMargin = 12.dp
                    bottomMargin = 5.dp
                }
            ) {
                bindFavoriteSwitch(this, FeaturePreferences.SPLASH_AUTO_NIGHT, directToggle = true)
                text = stringResource(R.string.splash_auto_night)
                isAllCaps = false
                textColor = colorResource(R.color.colorTextGray)
                textSize = 15f
                isChecked = splashAutoNight
                setOnCheckedChangeListener { button, checked ->
                applyModeledToggle(FeaturePreferences.SPLASH_AUTO_NIGHT, checked, button)
            }
            }
            textView(key = "SettingsCardSections:781",
                lparams = params(widthMatchParent = true)
            ) {
                alpha = 0.6f
                setLineSpacing(6f, 1f)
                text = stringResource(R.string.splash_auto_night_tip)
                textColor = colorResource(R.color.colorTextDark)
                textSize = 12f
            }
        }
        // 步骤：省电（跨顶栏、底栏与卡片的总开关）
        deferStep {
            hostAppearanceHeading(this, R.string.host_appearance_power)
            materialSwitch(key = "SettingsCardSections:HostUiPowerSaving", lparams = params(widthMatchParent = true) { topMargin = 12.dp; bottomMargin = 5.dp }) {
                bindFavoriteSwitch(this, FeaturePreferences.HOST_UI_POWER_SAVING, directToggle = true)
                text = stringResource(R.string.host_ui_power_saving)
                isAllCaps = false
                textColor = colorResource(R.color.colorTextGray)
                textSize = 15f
                isChecked = hostUiPowerSaving
                setOnCheckedChangeListener { button, checked ->
                    applyModeledToggle(FeaturePreferences.HOST_UI_POWER_SAVING, checked, button)
                }
            }
            textView(key = "SettingsCardSections:HostUiPowerSavingTip", lparams = params(widthMatchParent = true)) {
                alpha = 0.6f
                setLineSpacing(6f, 1f)
                text = stringResource(R.string.host_ui_power_saving_tip)
                textColor = colorResource(R.color.colorTextDark)
                textSize = 12f
            }
        }
        // 步骤：复制气泡外观
        deferStep {
            // Any copy feature (comment, description or title) can display the shared bubble.
            val copyOptions = DependentAppearanceOptions { freeCopyEnabled || freeCopyDescEnabled || freeCopyTitleEnabled }
            refreshCopyAppearanceOptions = copyOptions::refresh
            // 复制气泡外观同时控制评论、简介与标题。
            textView(key = "SettingsCardSections:794",
                lparams = params(widthMatchParent = true) {
                    topMargin = AdvancedSubsectionStyle.TOP_MARGIN_DP.dp
                    bottomMargin = AdvancedSubsectionStyle.BOTTOM_MARGIN_DP.dp
                }
            ) {
                text = stringResource(R.string.free_copy_appearance_settings)
                applyAdvancedSubsectionStyle()
            }
            materialSwitch(key = "SettingsCardSections:803",
                lparams = params(widthMatchParent = true) {
                    topMargin = 12.dp
                    bottomMargin = 5.dp
                }
            ) {
                bindFavoriteSwitch(this, HookEntry.PREF_FREE_COPY_AUTO_LIGHT, directToggle = true)
                text = stringResource(R.string.free_copy_auto_light)
                isAllCaps = false
                textColor = colorResource(R.color.colorTextGray)
                textSize = 15f
                isChecked = freeCopyAutoLight
                setOnCheckedChangeListener { button, checked ->
                applyModeledToggle(HookEntry.PREF_FREE_COPY_AUTO_LIGHT, checked, button)
            }
                autoLightSwitch = this
                copyOptions.add(this)
            }
            textView(key = "SettingsCardSections:829",
                lparams = params(widthMatchParent = true) {
                    topMargin = 0.dp
                }
            ) {
                alpha = 0.6f
                setLineSpacing(6f, 1f)
                text = stringResource(R.string.free_copy_auto_light_tip)
                textColor = colorResource(R.color.colorTextDark)
                textSize = 12f
                copyOptions.add(this)
            }
            materialSwitch(key = "SettingsCardSections:841",
                lparams = params(widthMatchParent = true) {
                    topMargin = 5.dp
                    bottomMargin = 5.dp
                }
            ) {
                bindFavoriteSwitch(this, HookEntry.PREF_FREE_COPY_LIGHT_MODE, directToggle = false)
                text = stringResource(R.string.free_copy_light_mode)
                isAllCaps = false
                textColor = colorResource(R.color.colorTextGray)
                textSize = 15f
                isChecked = freeCopyLightMode
                setOnCheckedChangeListener { button, checked -> applyModeledToggle(HookEntry.PREF_FREE_COPY_LIGHT_MODE, checked, button) }
                manualLightSwitch = this
                copyOptions.add(this)
            }
            textView(key = "SettingsCardSections:894",
                lparams = params(widthMatchParent = true) {
                    topMargin = 0.dp
                }
            ) {
                alpha = 0.6f
                setLineSpacing(6f, 1f)
                text = stringResource(
                    if (freeCopyAutoLight) R.string.free_copy_light_mode_auto_tip
                    else R.string.free_copy_light_mode_tip
                )
                textColor = colorResource(R.color.colorTextDark)
                textSize = 12f
                lightModeTipView = this
                copyOptions.add(this)
            }
        }
    }
}

internal fun MainActivity.hostAppearanceHeading(
    scope: LinearSettingsScope,
    @StringRes title: Int
) = with(scope) {
    textView(key = "appearance-heading:$title",
        lparams = params(widthMatchParent = true) {
            topMargin = AdvancedSubsectionStyle.TOP_MARGIN_DP.dp
            bottomMargin = AdvancedSubsectionStyle.BOTTOM_MARGIN_DP.dp
        }
    ) {
        text = stringResource(title)
        applyAdvancedSubsectionStyle()
    }
}

/**
 * 实验性功能卡片（含外观、风格与配色等子区）。
 *
 * 卡片壳之后，外观子区的两段内容、兼容性子卡及其三段内容各是一个推迟步骤（见 [SettingsPagePlan]）。
 * 兼容性子卡本身也推迟到外观内容之后，嵌套推迟保持深度优先，同步补完的构建顺序与拆分前逐语句一致。
 * @param uiSettings 只有兼容性开关按动态 key 读偏好，需要快照；传读取函数，由该步骤在**执行时**才读，
 *   不使用壳构建时就读好的快照（见 [enhancementSettingsCard] 同名参数的说明）。
 */
internal fun MainActivity.experimentalFeaturesCard(
    scope: LinearSettingsScope,
    uiSettings: () -> ModuleUiSettings
) = with(scope) {
    val noRootSetup = NoRootSetupPolicy.forChannel(
        com.Bilibili_Innocent_Lab.xposedmodule.runtime.noroot.HostConfigChannels.read(this@experimentalFeaturesCard)
    )
    linearLayout(key = "SettingsCardSections:935",
        lparams = params(widthMatchParent = true) {
            updateMargins(horizontal = 15.dp)
        },
        init = {
            experimentalSettingsRoot = this
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER or Gravity.START
            updatePadding(vertical = 15.dp)
        }
    ) {
        linearLayout(key = "SettingsCardSections:946",
            lparams = params(widthMatchParent = true) {
                bottomMargin = 12.dp
            },
            init = {
                gravity = Gravity.CENTER or Gravity.START
            }
        ) {
            imageView(key = "SettingsCardSections:954",
                lparams = params(15.dp, 15.dp) {
                    marginEnd = 10.dp
                }
            ) {
                setImageResource(R.drawable.ic_science)
                imageTintList = stateColorResource(R.color.colorTextGray)
            }
            textView(key = "SettingsCardSections:962",
                lparams = params(widthMatchParent = true)
            ) {
                alpha = 0.85f
                isSingleLine = true
                text = stringResource(R.string.experimental_features)
                textColor = colorResource(R.color.colorTextGray)
                textSize = 12f
            }
        }
        expandingCard(key = "SettingsCardSections:972",
            lparams = params(widthMatchParent = true) {
                topMargin = 10.dp
            },
            init = {
                orientation = LinearLayout.VERTICAL
                setCardSurface(this@experimentalFeaturesCard, monetColors.surface, 12f)
                updatePadding(horizontal = SettingsMenuSpacing.EXPERIMENTAL_SHELL_DP.dp, vertical = 4.dp)
            }
        ) {
            linearLayout(key = "SettingsCardSections:982",
                lparams = params(widthMatchParent = true),
                init = {
                    gravity = Gravity.CENTER_VERTICAL
                    minimumHeight = 52.dp
                    updatePadding(vertical = 10.dp)
                    background = selfRippleBackground(10f)
                    isClickable = true
                    isFocusable = true
                    // 可展开标题参与全局长按弹性：长按后拖动时原生流会收到 CANCEL
                    // （涟漪退场、不触发展开），轻点仍在 UP 前恢复几何后正常展开，
                    // 与「净化/增强进阶设置」两个同型入口一致。
                    setOnClickListener { toggleSecondaryMenu(SettingsSearchSection.APPEARANCE) }
                }
            ) {
                imageView(key = "SettingsCardSections:997",
                    lparams = params(20.dp, 20.dp) {
                        marginEnd = 10.dp
                    }
                ) {
                    setImageResource(R.drawable.ic_palette)
                    imageTintList = stateColorResource(R.color.colorTextGray)
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                }
                linearLayout(key = "SettingsCardSections:1006",
                    lparams = params { weight = 1f },
                    init = { orientation = LinearLayout.VERTICAL }
                ) {
                    textView(key = "SettingsCardSections:1010", lparams = params(widthMatchParent = true)) {
                        text = stringResource(R.string.experimental_appearance)
                        textColor = colorResource(R.color.colorTextGray)
                        textSize = 14f
                        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
                    }
                    textView(key = "SettingsCardSections:1016",
                        lparams = params(widthMatchParent = true) { topMargin = 4.dp }
                    ) {
                        text = stringResource(R.string.experimental_appearance_summary)
                        textColor = colorResource(R.color.colorTextDark)
                        textSize = 12f
                        alpha = 0.68f
                        maxLines = 2
                        ellipsize = TextUtils.TruncateAt.END
                    }
                }
                imageView(key = "SettingsCardSections:1027",
                    lparams = params(18.dp, 18.dp) { marginStart = 8.dp }
                ) {
                    appearanceChevron = this
                    setImageResource(R.drawable.ic_chevron_down)
                    imageTintList = stateColorResource(R.color.colorTextGray)
                    alpha = 0.85f
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                }
            }
            linearLayout(key = "SettingsCardSections:1037",
                lparams = params(widthMatchParent = true),
                init = {
                    orientation = LinearLayout.VERTICAL
                    visibility = View.GONE
                    appearanceContent = this
                    // 所有行共用内容边距，避免入口容器与 Switch 各自增加水平缩进；与下方兼容子卡同一缩进，
                    // 两个子卡的开关、说明与条目上下对齐。
                    val contentPadding = SettingsMenuSpacing.matchingContentPaddingPx(
                        referenceShellPx = SettingsMenuSpacing.ADVANCED_SHELL_DP.dp,
                        ownShellPx = SettingsMenuSpacing.EXPERIMENTAL_SHELL_DP.dp,
                        density = resources.displayMetrics.density
                    )
                    updatePadding(left = contentPadding, right = contentPadding, bottom = 10.dp)
                }
            ) {
                // 步骤：外观 · 风格与配色
                deferStep {
                    textView(key = "SettingsCardSections:1047",
                        lparams = params(widthMatchParent = true) {
                            topMargin = 10.dp
                            bottomMargin = 6.dp
                        }
                    ) {
                        text = stringResource(R.string.appearance_style_and_color)
                        textColor = monetColors.primary
                        textSize = 12f
                        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
                    }
                    materialSwitch(key = "SettingsCardSections:1058",
                        lparams = params(widthMatchParent = true) {
                            bottomMargin = 5.dp
                        }
                    ) {
                        settingsDestinations.bind(RuntimeSettingsNavigationCatalog.ADVANCED_MATERIAL, this)
                        updatePadding(horizontal = 0.dp)
                        text = stringResource(R.string.advanced_material_title)
                        isAllCaps = false
                        textColor = colorResource(R.color.colorTextGray)
                        textSize = 15f
                        isChecked = LumenEngine.requestedMaterial(applicationContext) == SkinId.LIQUID
                        setOnCheckedChangeListener { button, checked ->
                            if (advancedMaterialProgrammaticSwitch) {
                                return@setOnCheckedChangeListener
                            }
                            setAdvancedMaterial(button, checked)
                        }
                    }
                    textView(key = "SettingsCardSections:1076",
                        lparams = params(widthMatchParent = true) {
                            bottomMargin = 10.dp
                        }
                    ) {
                        alpha = 0.6f
                        setLineSpacing(6f, 1f)
                        text = stringResource(R.string.advanced_material_summary)
                        textColor = colorResource(R.color.colorTextDark)
                        textSize = 12f
                    }
                    textView(key = "SettingsCardSections:1087",
                        lparams = params(widthMatchParent = true) {
                            bottomMargin = 10.dp
                        }
                    ) {
                        alpha = 0.6f
                        setLineSpacing(6f, 1f)
                        text = stringResource(R.string.skin_setting_tip)
                        textColor = colorResource(R.color.colorTextDark)
                        textSize = 12f
                    }
                    linearLayout(key = "SettingsCardSections:1098",
                        lparams = params(widthMatchParent = true) {
                            bottomMargin = 10.dp
                        },
                        init = {
                            orientation = LinearLayout.VERTICAL
                            background = selfRippleBackground(10f)
                            updatePadding(horizontal = 0.dp, vertical = 9.dp)
                            isClickable = true
                            isFocusable = true
                            setOnClickListener { showLiquidBackgroundDialog(it) }
                        }
                    ) {
                        textView(key = "SettingsCardSections:1111",
                            lparams = params(widthMatchParent = true)
                        ) {
                            updatePadding(horizontal = 0.dp)
                            text = stringResource(R.string.liquid_background_setting_title)
                            textColor = colorResource(R.color.colorTextGray)
                            textSize = 15f
                        }
                        textView(key = "SettingsCardSections:1119",
                            lparams = params(widthMatchParent = true) {
                                topMargin = 4.dp
                            }
                        ) {
                            alpha = 0.72f
                            liquidBackgroundSummaryView = this
                            text = currentLiquidBackgroundSummary()
                            textColor = colorResource(R.color.colorTextDark)
                            textSize = 12f
                        }
                    }
                    linearLayout(key = "SettingsCardSections:MaterialColorSource",
                        lparams = params(widthMatchParent = true) { bottomMargin = 10.dp },
                        init = {
                            orientation = LinearLayout.VERTICAL
                            background = selfRippleBackground(10f)
                            updatePadding(horizontal = 0.dp, vertical = 9.dp)
                            isFocusable = true
                            settingsDestinations.bind(RuntimeSettingsNavigationCatalog.MATERIAL_COLOR_SOURCE, this)
                            setOnClickListener { showMaterialColorSourceDialog(it) }
                        }
                    ) {
                        textView(key = "SettingsCardSections:MaterialColorSourceTitle", lparams = params(widthMatchParent = true)) {
                            text = stringResource(R.string.material_color_source_title)
                            textColor = colorResource(R.color.colorTextGray)
                            textSize = 15f
                        }
                        textView(key = "SettingsCardSections:MaterialColorSourceSummary",
                            lparams = params(widthMatchParent = true) { topMargin = 4.dp }
                        ) {
                            text = currentMaterialColorSourceSummary()
                            textColor = colorResource(R.color.colorTextDark)
                            textSize = 12f
                            alpha = 0.72f
                        }
                    }
                    materialSwitch(key = "SettingsCardSections:1131",
                        lparams = params(widthMatchParent = true) {
                            bottomMargin = 5.dp
                        }
                    ) {
                        settingsDestinations.bind(RuntimeSettingsNavigationCatalog.MATERIAL_COLOR_SPEC, this)
                        updatePadding(horizontal = 0.dp)
                        text = stringResource(R.string.material_color_spec_title)
                        isAllCaps = false
                        textColor = colorResource(R.color.colorTextGray)
                        textSize = 15f
                        isChecked = MaterialColorSpecStore.read(applicationContext) ==
                            MaterialColorSpec.SPEC_2025
                        setOnCheckedChangeListener { button, checked ->
                            if (materialColorSpecProgrammaticSwitch) {
                                return@setOnCheckedChangeListener
                            }
                            val target = if (checked) {
                                MaterialColorSpec.SPEC_2025
                            } else {
                                MaterialColorSpec.SPEC_2021
                            }
                            if (MaterialColorSpecStore.write(applicationContext, target)) {
                                button.post {
                                    if (!isFinishing && !isDestroyed) recreate()
                                }
                            } else {
                                materialColorSpecProgrammaticSwitch = true
                                button.isChecked = !checked
                                materialColorSpecProgrammaticSwitch = false
                                toast(stringResource(R.string.material_color_spec_save_failed))
                            }
                        }
                    }
                    textView(key = "SettingsCardSections:1164",
                        lparams = params(widthMatchParent = true) {
                            bottomMargin = 10.dp
                        }
                    ) {
                        alpha = 0.6f
                        setLineSpacing(6f, 1f)
                        text = stringResource(R.string.material_color_spec_summary)
                        textColor = colorResource(R.color.colorTextDark)
                        textSize = 12f
                    }
                }
                // 步骤：外观 · 显示（面板模糊、语言与启动器图标）
                deferStep {
                    materialSwitch(key = "SettingsCardSections:1175",
                        lparams = params(widthMatchParent = true) {
                            bottomMargin = 5.dp
                        }
                    ) {
                        settingsDestinations.bind(RuntimeSettingsNavigationCatalog.MODAL_BACKDROP_BLUR, this)
                        updatePadding(horizontal = 0.dp)
                        text = stringResource(R.string.panel_window_blur_title)
                        isAllCaps = false
                        textColor = colorResource(R.color.colorTextGray)
                        textSize = 15f
                        // 未设置时默认关闭，见 ModalBackdropBlurStore.DEFAULT。
                        isChecked = ModalBackdropBlurStore.read(applicationContext)
                        setOnCheckedChangeListener { _, checked ->
                            prefs().edit {
                                putBoolean(ModalBackdropBlurStore.PREF_KEY, checked)
                            }
                        }
                    }
                    textView(key = "SettingsCardSections:1193",
                        lparams = params(widthMatchParent = true) {
                            bottomMargin = 10.dp
                        }
                    ) {
                        alpha = 0.6f
                        setLineSpacing(6f, 1f)
                        text = stringResource(R.string.panel_window_blur_summary)
                        textColor = colorResource(R.color.colorTextDark)
                        textSize = 12f
                    }
                    textView(key = "SettingsCardSections:1204",
                        lparams = params(widthMatchParent = true) {
                            topMargin = 10.dp
                            bottomMargin = 6.dp
                        }
                    ) {
                        text = stringResource(R.string.display_settings)
                        textColor = monetColors.primary
                        textSize = 12f
                        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
                    }
                    linearLayout(key = "SettingsCardSections:1215",
                        lparams = params(widthMatchParent = true) {
                            topMargin = 8.dp
                        },
                        init = {
                            orientation = LinearLayout.VERTICAL
                            background = selfRippleBackground(10f)
                            updatePadding(horizontal = 0.dp, vertical = 9.dp)
                            isClickable = true
                            isFocusable = true
                            setOnClickListener { showAppLanguageDialog(it) }
                        }
                    ) {
                        textView(key = "SettingsCardSections:1228",
                            lparams = params(widthMatchParent = true)
                        ) {
                            updatePadding(horizontal = 0.dp)
                            text = stringResource(R.string.app_language)
                            textColor = colorResource(R.color.colorTextGray)
                            textSize = 15f
                        }
                        textView(key = "SettingsCardSections:1236",
                            lparams = params(widthMatchParent = true) {
                                topMargin = 4.dp
                            }
                        ) {
                            alpha = 0.72f
                            text = currentAppLanguageSummary()
                            textColor = colorResource(R.color.colorTextDark)
                            textSize = 12f
                        }
                    }
                    textView(key = "SettingsCardSections:1247",
                        lparams = params(widthMatchParent = true) {
                            bottomMargin = 5.dp
                        }
                    ) {
                        alpha = 0.6f
                        setLineSpacing(6f, 1f)
                        text = stringResource(R.string.app_language_tip)
                        textColor = colorResource(R.color.colorTextDark)
                        textSize = 12f
                    }
                    materialSwitch(key = "SettingsCardSections:1258",
                        lparams = params(widthMatchParent = true)
                    ) {
                        settingsDestinations.bind(RuntimeSettingsNavigationCatalog.LAUNCHER_ICON, this)
                        updatePadding(horizontal = 0.dp)
                        text = stringResource(R.string.hide_app_icon_on_launcher)
                        isAllCaps = false
                        textColor = colorResource(R.color.colorTextGray)
                        textSize = 15f
                        isChecked = !isLauncherIconShowing
                        setOnCheckedChangeListener { button, isChecked ->
                            if (button.isPressed) hideOrShowLauncherIcon(!isChecked)
                        }
                    }
                    textView(key = "SettingsCardSections:1271",
                        lparams = params(widthMatchParent = true) {
                            bottomMargin = 10.dp
                        }
                    ) {
                        alpha = 0.6f
                        setLineSpacing(6f, 1f)
                        text = stringResource(R.string.hide_app_icon_on_launcher_tip)
                        textColor = colorResource(R.color.colorTextDark)
                        textSize = 12f
                    }
                    textView(key = "SettingsCardSections:1282",
                        lparams = params(widthMatchParent = true) {
                            bottomMargin = 10.dp
                        }
                    ) {
                        alpha = 0.6f
                        setLineSpacing(6f, 1f)
                        text = stringResource(R.string.hide_app_icon_on_launcher_notice)
                        textColor = 0xFFFF5722.toInt()
                        textSize = 12f
                    }
                }
            }
        }
        // 步骤：兼容性子卡；在外观内容之后创建，保持原构建顺序
        deferStep {
            expandingCard(key = "SettingsCardSections:1295",
                lparams = params(widthMatchParent = true) {
                    topMargin = 10.dp
                },
                init = {
                    orientation = LinearLayout.VERTICAL
                    setCardSurface(this@experimentalFeaturesCard, monetColors.surface, 12f)
                    updatePadding(horizontal = SettingsMenuSpacing.EXPERIMENTAL_SHELL_DP.dp, vertical = 4.dp)
                }
            ) {
                linearLayout(key = "SettingsCardSections:1305",
                    lparams = params(widthMatchParent = true),
                    init = {
                        gravity = Gravity.CENTER_VERTICAL
                        minimumHeight = 52.dp
                        updatePadding(vertical = 10.dp)
                        background = selfRippleBackground(10f)
                        isClickable = true
                        isFocusable = true
                        // 可展开标题参与全局长按弹性，同「外观」入口（见上）。
                        setOnClickListener { toggleSecondaryMenu(SettingsSearchSection.COMPATIBILITY) }
                    }
                ) {
                    imageView(key = "SettingsCardSections:1318",
                        lparams = params(20.dp, 20.dp) {
                            marginEnd = 10.dp
                        }
                    ) {
                        setImageResource(R.drawable.ic_extension)
                        imageTintList = stateColorResource(R.color.colorTextGray)
                        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                    }
                    linearLayout(key = "SettingsCardSections:1327",
                        lparams = params { weight = 1f },
                        init = { orientation = LinearLayout.VERTICAL }
                    ) {
                        textView(key = "SettingsCardSections:1331", lparams = params(widthMatchParent = true)) {
                            text = stringResource(R.string.experimental_compatibility)
                            textColor = colorResource(R.color.colorTextGray)
                            textSize = 14f
                            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
                        }
                        textView(key = "SettingsCardSections:1337",
                            lparams = params(widthMatchParent = true) { topMargin = 4.dp }
                        ) {
                            text = stringResource(R.string.experimental_compatibility_summary)
                            textColor = colorResource(R.color.colorTextDark)
                            textSize = 12f
                            alpha = 0.68f
                            maxLines = 2
                            ellipsize = TextUtils.TruncateAt.END
                        }
                    }
                    imageView(key = "SettingsCardSections:1348",
                        lparams = params(18.dp, 18.dp) { marginStart = 8.dp }
                    ) {
                        compatibilityChevron = this
                        setImageResource(R.drawable.ic_chevron_down)
                        imageTintList = stateColorResource(R.color.colorTextGray)
                        alpha = 0.85f
                        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                    }
                }
                linearLayout(key = "SettingsCardSections:1358",
                    lparams = params(widthMatchParent = true),
                    init = {
                        orientation = LinearLayout.VERTICAL
                        visibility = View.GONE
                        compatibilityContent = this
                        val contentPadding = SettingsMenuSpacing.matchingContentPaddingPx(
                            referenceShellPx = SettingsMenuSpacing.ADVANCED_SHELL_DP.dp,
                            ownShellPx = SettingsMenuSpacing.EXPERIMENTAL_SHELL_DP.dp,
                            density = resources.displayMetrics.density
                        )
                        updatePadding(left = contentPadding, right = contentPadding, bottom = 10.dp)
                    }
                ) {
                    // 步骤：兼容 · 通信兼容、授权与 AI Insight
                    deferStep {
                        materialSwitch(key = "SettingsCardSections:1372", lparams = params(widthMatchParent = true) { bottomMargin = 5.dp }) {
                            settingsDestinations.bind(RuntimeSettingsNavigationCatalog.COMMUNICATION_COMPATIBILITY, this)
                            text = stringResource(R.string.communication_compatibility_mode)
                            textColor = colorResource(R.color.colorTextGray)
                            textSize = 15f
                            isAllCaps = false
                            isChecked = uiSettings().bool(CommunicationCompatibilityStore.KEY) &&
                                CommunicationCompatibilityStore.warningAccepted(applicationContext)
                            compatibilityModeSwitch = this
                            setOnCheckedChangeListener { button, checked ->
                                if (compatibilityProgrammaticSwitch) return@setOnCheckedChangeListener
                                compatibilityProgrammaticSwitch = true
                                button.isChecked = CommunicationCompatibilityStore.isEnabled(applicationContext)
                                compatibilityProgrammaticSwitch = false
                                if (checked) showCommunicationCompatibilityConfirmDialog(anchor = button)
                                else setCommunicationCompatibilityEnabled(false)
                            }
                        }
                        textView(key = "SettingsCardSections:1389", lparams = params(widthMatchParent = true) { bottomMargin = 12.dp }) {
                            alpha = 0.6f
                            setLineSpacing(6f, 1f)
                            text = stringResource(R.string.communication_compatibility_tip)
                            textColor = colorResource(R.color.colorTextDark)
                            textSize = 12f
                        }
                        materialSwitch(key = "SettingsCardSections:1396", lparams = params(widthMatchParent = true) { bottomMargin = 5.dp }) {
                            text = stringResource(R.string.bili_access_key_authorize)
                            settingsDestinations.bind(SettingsCatalog.ID_BILI_ACCESS_KEY_AUTHORIZED, this)
                            textColor = colorResource(R.color.colorTextGray)
                            textSize = 15f
                            isAllCaps = false
                            isChecked = biliAccessKeyAuthorized
                            biliAccessKeySwitch = this
                            setOnCheckedChangeListener { button, checked ->
                                if (biliAccessKeyProgrammaticSwitch) return@setOnCheckedChangeListener
                                // 打开必须先过风险确认：开关先弹回原状态，确认后才真正写入。
                                biliAccessKeyProgrammaticSwitch = true
                                button.isChecked = biliAccessKeyAuthorized
                                biliAccessKeyProgrammaticSwitch = false
                                if (checked) showBiliAccessKeyConfirmDialog(anchor = button)
                                else setBiliAccessKeyAuthorized(false)
                            }
                        }
                        textView(key = "SettingsCardSections:1414", lparams = params(widthMatchParent = true) { bottomMargin = 12.dp }) {
                            alpha = 0.6f
                            setLineSpacing(6f, 1f)
                            text = stringResource(R.string.bili_access_key_authorize_tip)
                            textColor = colorResource(R.color.colorTextDark)
                            textSize = 12f
                        }
                        materialSwitch(key = "SettingsCardSections:AiInsightEnabled", lparams = params(widthMatchParent = true) { bottomMargin = 5.dp }) {
                            bindFavoriteSwitch(this, FeaturePreferences.AI_INSIGHT_ENABLED)
                            text = stringResource(R.string.ai_insight_title)
                            textColor = colorResource(R.color.colorTextGray)
                            textSize = 15f
                            isAllCaps = false
                            isChecked = prefs().getBoolean(FeaturePreferences.AI_INSIGHT_ENABLED, false)
                            setOnCheckedChangeListener { button, checked -> applyModeledToggle(FeaturePreferences.AI_INSIGHT_ENABLED, checked, button) }
                        }
                        textView(key = "SettingsCardSections:AiInsightHelp", lparams = params(widthMatchParent = true) { bottomMargin = 8.dp }) {
                            alpha = 0.6f
                            setLineSpacing(6f, 1f)
                            text = stringResource(R.string.ai_insight_help)
                            textColor = colorResource(R.color.colorTextDark)
                            textSize = 12f
                        }
                        materialSwitch(key = "SettingsCardSections:AiInsightAutoChapters", lparams = params(widthMatchParent = true) { bottomMargin = 10.dp }) {
                            bindFavoriteSwitch(this, FeaturePreferences.AI_INSIGHT_AUTO_CHAPTERS)
                            text = stringResource(R.string.ai_insight_auto_chapters)
                            textColor = colorResource(R.color.colorTextGray)
                            textSize = 15f
                            isAllCaps = false
                            isChecked = prefs().getBoolean(FeaturePreferences.AI_INSIGHT_AUTO_CHAPTERS, false)
                            setOnCheckedChangeListener { button, checked -> applyModeledToggle(FeaturePreferences.AI_INSIGHT_AUTO_CHAPTERS, checked, button) }
                        }
                        // AI Insight 专用服务配置入口：与下方「AI 语义判定」来源表相互独立。
                        lateinit var insightSummaryView: android.widget.TextView
                        settingsEntryRow(this, key = "SettingsCardSections:AiInsightService", icon = R.drawable.ic_auto_awesome,
                            title = stringResource(R.string.ai_insight_service_title), summary = aiInsightServiceSummary(),
                            bottomMargin = 4.dp,
                            row = {
                                settingsDestinations.bind(SettingsCatalog.ID_AI_INSIGHT_PROTOCOL, this)
                                settingsDestinations.bind(SettingsCatalog.ID_AI_INSIGHT_BASE_URL, this)
                                settingsDestinations.bind(SettingsCatalog.ID_AI_INSIGHT_AUTO_V1, this)
                                settingsDestinations.bind(SettingsCatalog.ID_AI_INSIGHT_MODEL, this)
                            },
                            label = { insightSummaryView = this }
                        ) { anchor ->
                            showAiInsightConfigDialog(anchor = anchor) {
                                insightSummaryView.text = entryRowText(
                                    getString(R.string.ai_insight_service_title), aiInsightServiceSummary())
                            }
                        }
                    }
                    // 步骤：兼容 · 语义判定与 Agent 入口
                    deferStep {
                        // JEV 语义判定配置：Key / 地址 / 灵敏度 / 首屏等待，都在同一个面板里保存。
                        settingsEntryRow(this, key = "SettingsCardSections:1422", icon = R.drawable.ic_auto_awesome,
                            title = stringResource(R.string.semantic_jev_settings), summary = semanticJevSummaryText(),
                            row = {
                                settingsDestinations.bind(SettingsCatalog.ID_SEMANTIC_JEV_ENDPOINT, this)
                                settingsDestinations.bind(SettingsCatalog.ID_SEMANTIC_JEV_SENSITIVITY, this)
                                settingsDestinations.bind(SettingsCatalog.ID_SEMANTIC_JEV_WAIT_FIRST_SCREEN, this)
                                settingsDestinations.bind(SettingsCatalog.ID_SEMANTIC_JEV_CACHE_DAYS, this)
                                settingsDestinations.bind(SettingsCatalog.ID_SEMANTIC_JEV_PROVIDER, this)
                                settingsDestinations.bind(SettingsCatalog.ID_SEMANTIC_JEV_MODEL, this)
                                settingsDestinations.bind(SettingsCatalog.ID_SEMANTIC_JEV_TIMEOUT_MS, this)
                                settingsDestinations.bind(SettingsCatalog.ID_SEMANTIC_JEV_GUIDANCE, this)
                                (2..SemanticSource.MAX_SOURCES).forEach { index ->
                                    listOf("provider", "endpoint", "model").forEach { field ->
                                        settingsDestinations.bind("compat.semantic_source.$index.$field", this)
                                    }
                                }
                            },
                            label = { semanticJevSummaryView = this }
                        ) {
                            showSemanticJevSettingsDialog(anchor = it) {
                                semanticJevSummaryView?.text = semanticJevEntryText()
                            }
                        }
                        textView(key = "SettingsCardSections:1451", lparams = params(widthMatchParent = true) { bottomMargin = 12.dp }) {
                            alpha = 0.6f
                            setLineSpacing(6f, 1f)
                            text = stringResource(R.string.semantic_jev_tip)
                            textColor = colorResource(R.color.colorTextDark)
                            textSize = 12f
                        }
                        settingsEntryRow(this, key = "SettingsCardSections:1458", icon = R.drawable.ic_smart_toy,
                            title = stringResource(R.string.agent_title), bottomMargin = 6.dp,
                            row = { bindSettingDestination(this, com.Bilibili_Innocent_Lab.xposedmodule.agent.AgentPreferences.ENABLED) }
                        ) { showAgentDialog(anchor = it) }
                    }
                    // 步骤：兼容 · 免 Root 与漫游兼容
                    deferStep {
                        if (noRootSetup.needsOptIn) {
                        materialSwitch(key = "SettingsCardSections:1469",
                            lparams = params(widthMatchParent = true) {
                                bottomMargin = 5.dp
                            }
                        ) {
                            settingsDestinations.bind(RuntimeSettingsNavigationCatalog.NO_ROOT_SUPPORT, this)
                            text = stringResource(R.string.no_root_support_enable)
                            isAllCaps = false
                            textColor = colorResource(R.color.colorTextGray)
                            textSize = 15f
                            isChecked = noRootDesiredEnabled
                            isEnabled = noRootDesiredEnabled ||
                                (
                                    AndroidVersion.isAtLeast(AndroidVersion.P) &&
                                        noRootPrefsBridge != null
                                    )
                            setOnCheckedChangeListener { _, isChecked ->
                                if (noRootProgrammaticSwitch) return@setOnCheckedChangeListener
                                noRootDesiredEnabled = isChecked
                                if (isChecked) enableAndSynchronizeNoRootSupport()
                                else disableNoRootSupport()
                            }
                            noRootSwitch = this
                        }
                        textView(key = "SettingsCardSections:1492",
                            lparams = params(widthMatchParent = true)
                        ) {
                            alpha = 0.6f
                            setLineSpacing(6f, 1f)
                            text = stringResource(R.string.no_root_support_tip)
                            textColor = colorResource(R.color.colorTextDark)
                            textSize = 12f
                        }
                        textView(key = "SettingsCardSections:1501",
                            lparams = params(widthMatchParent = true) {
                                topMargin = 4.dp
                                bottomMargin = 6.dp
                            }
                        ) {
                            alpha = 0.8f
                            setLineSpacing(6f, 1f)
                            text = stringResource(noRootStatusText(currentNoRootDisplayState()))
                            textColor = colorResource(R.color.colorTextGray)
                            textSize = 12f
                            noRootStatusView = this
                        }
                        } else {
                            textView(key = "SettingsCardSections:lspatchSetupDirect",
                                lparams = params(widthMatchParent = true) { bottomMargin = 6.dp }
                            ) {
                                alpha = 0.6f
                                text = stringResource(R.string.lspatch_setup_direct)
                                textColor = colorResource(R.color.colorTextDark)
                                textSize = 12f
                                setLineSpacing(6f, 1f)
                            }
                        }
                        // 免 Root 的三个入口挨在一起：使用向导、热更新、漫游缓存检查；各自的结果行只在有内容时出现。
                        settingsEntryRow(this, key = "SettingsCardSections:noRootSetup", icon = R.drawable.ic_build,
                            title = stringResource(if (noRootSetup.lspatch) R.string.lspatch_setup_title else R.string.npatch_setup_title),
                            row = { if (!noRootSetup.needsOptIn) settingsDestinations.bind(RuntimeSettingsNavigationCatalog.NO_ROOT_SUPPORT, this) }
                        ) { showNPatchSetupDialog(anchor = it) }
                        settingsEntryRow(this, key = "SettingsCardSections:noRootLiveApply", icon = R.drawable.ic_flash_on,
                            title = stringResource(R.string.npatch_live_apply), summary = stringResource(R.string.npatch_live_tip)
                        ) { applyNPatchValues() }
                        entryStatusLine(this, key = "SettingsCardSections:noRootLiveStatus") { liveApplyStatusView = this }
                    }
                    // 步骤：兼容 · 漫游缓存检查与漫游兼容
                    deferStep {
                        settingsEntryRow(this, key = "SettingsCardSections:roamingCacheCheck", icon = R.drawable.ic_cached,
                            title = stringResource(R.string.roaming_cache_check)
                        ) { checkRoamingCache() }
                        entryStatusLine(this, key = "SettingsCardSections:roamingCacheStatus") { roamingCacheStatusView = this }
                        settingsEntryRow(this, key = "SettingsCardSections:roamingCacheRestart", icon = R.drawable.ic_restart,
                            title = stringResource(R.string.roaming_cache_restart),
                            row = {
                                visibility = View.GONE
                                roamingCacheRestartView = this
                            }
                        ) { showRestartConfirmDialog(it) }
                        materialSwitch(key = "SettingsCardSections:1514",
                            lparams = params(widthMatchParent = true) {
                                topMargin = 8.dp
                                bottomMargin = 5.dp
                            }
                        ) {
                            bindFavoriteSwitch(this, HookEntry.PREF_ROAMING_COMPAT_ENABLED, directToggle = true)
                            text = stringResource(R.string.roaming_compat_enable)
                            isAllCaps = false
                            textColor = colorResource(R.color.colorTextGray)
                            textSize = 15f
                            isChecked = roamingCompatEnabled
                            setOnCheckedChangeListener { button, checked ->
                                applyModeledToggle(HookEntry.PREF_ROAMING_COMPAT_ENABLED, checked, button)
                            }
                        }
                        textView(key = "SettingsCardSections:1545",
                            lparams = params(widthMatchParent = true) { bottomMargin = 6.dp }
                        ) {
                            alpha = 0.6f
                            setLineSpacing(6f, 1f)
                            text = stringResource(R.string.roaming_compat_tip)
                            textColor = colorResource(R.color.colorTextDark)
                            textSize = 12f
                        }
                    }
                    // 步骤：兼容 · 预见式返回与手动重新适配
                    deferStep {
                        // 只作用于已适配的宿主本地 Root / Hook 检测点，不改变设备真实状态或全局环境。
                        val blockSystemEnvKey = FeaturePreferences.BLOCK_SYSTEM_ENV_DETECTION
                        materialSwitch(key = "SettingsCardSections:SystemEnvDetection",
                            lparams = params(widthMatchParent = true) { bottomMargin = 5.dp }) {
                            bindFavoriteSwitch(this, blockSystemEnvKey)
                            text = stringResource(R.string.block_system_env_detection)
                            textColor = colorResource(R.color.colorTextGray)
                            textSize = 15f
                            isAllCaps = false
                            isChecked = prefs().getBoolean(blockSystemEnvKey, false)
                            setOnCheckedChangeListener { button, checked ->
                                applyModeledToggle(blockSystemEnvKey, checked, button)
                            }
                        }
                        textView(key = "SettingsCardSections:SystemEnvDetectionTip",
                            lparams = params(widthMatchParent = true) { bottomMargin = 12.dp }) {
                            alpha = 0.6f
                            setLineSpacing(6f, 1f)
                            text = stringResource(R.string.block_system_env_detection_tip)
                            textColor = colorResource(R.color.colorTextDark)
                            textSize = 12f
                        }
                        // 宿主预见式返回（Android 13+，推荐 14+）：B 站清单当前显式关闭了该属性，
                        // 因此即便在 Android 16/17+ 也需单独保留开关；自定义返回页面会自动跳过。
                        val hostPredictiveBackKey = FeaturePreferences.HOST_PREDICTIVE_BACK_ENABLED
                        materialSwitch(key = "SettingsCardSections:HostPredictiveBack",
                            lparams = params(widthMatchParent = true) {
                                topMargin = 5.dp
                                bottomMargin = 5.dp
                            }
                        ) {
                            bindFavoriteSwitch(this, hostPredictiveBackKey)
                            text = stringResource(R.string.host_predictive_back_enable)
                            textColor = colorResource(R.color.colorTextGray)
                            textSize = 15f
                            isAllCaps = false
                            isChecked = prefs().getBoolean(hostPredictiveBackKey, false)
                            setOnCheckedChangeListener { button, checked ->
                                applyModeledToggle(hostPredictiveBackKey, checked, button)
                            }
                        }
                        textView(key = "SettingsCardSections:HostPredictiveBackTip",
                            lparams = params(widthMatchParent = true) { bottomMargin = 12.dp }) {
                            alpha = 0.6f
                            setLineSpacing(6f, 1f)
                            text = stringResource(R.string.host_predictive_back_tip)
                            textColor = colorResource(R.color.colorTextDark)
                            textSize = 12f
                        }
                        // 预见式返回动画（Android 14+）：实验性开关，运行时切换 window 的
                        // OnBackInvokedCallback 体系，返回时显示系统缩放预览动画。
                        // Android 16（API 36）+ 系统对 targetSdk 36+ 的应用强制启用
                        // 预测性返回（隐藏 API 的关闭调用被忽略），开关失去实际效果，
                        // 此时整组隐藏；偏好键与备份 catalog 条目保留以兼容旧备份。
                        if (!PredictiveBack.isSystemEnforced) {
                            materialSwitch(key = "SettingsCardSections:1562",
                                lparams = params(widthMatchParent = true) {
                                    topMargin = 5.dp
                                    bottomMargin = 5.dp
                                }
                            ) {
                                bindFavoriteSwitch(this, HookEntry.PREF_PREDICTIVE_BACK_ENABLED, directToggle = true)
                                text = stringResource(R.string.predictive_back_enable)
                                isAllCaps = false
                                textColor = colorResource(R.color.colorTextGray)
                                textSize = 15f
                                isChecked = predictiveBackEnabled
                                setOnCheckedChangeListener { button, checked ->
                    applyModeledToggle(HookEntry.PREF_PREDICTIVE_BACK_ENABLED, checked, button)
                }
                            }
                            textView(key = "SettingsCardSections:1585",
                                lparams = params(widthMatchParent = true) {
                                    topMargin = 0.dp
                                }
                            ) {
                                alpha = 0.6f
                                setLineSpacing(6f, 1f)
                                text = stringResource(R.string.predictive_back_tip)
                                textColor = colorResource(R.color.colorTextDark)
                                textSize = 12f
                            }
                        }
                        // 手动重新适配：清除版本适配缓存，重启哔哩哔哩后自动重新定位 hook 点；
                        // 点击弹出二级确认菜单（与「重启哔哩哔哩」确认弹窗同规格）。
                        settingsEntryRow(this, key = "SettingsCardSections:1600", icon = R.drawable.ic_restart,
                            title = stringResource(R.string.adapt_manual), topMargin = 6.dp
                        ) { showAdaptConfirmDialog(it) }
                    }
                }
            }
        }
    }
}

/** 日志设置卡片。 */
internal fun MainActivity.logSettingsCard(scope: LinearSettingsScope) = with(scope) {
    linearLayout(key = "SettingsCardSections:1651",
        lparams = params(widthMatchParent = true) {
            updateMargins(horizontal = 15.dp)
        },
        init = {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER or Gravity.START
            background = skinCardBackground(monetColors.surfaceVariant)
            updatePadding(left = 15.dp, top = 15.dp, right = 15.dp, bottom = 15.dp)
            // 日志档位滑块长按拖动时会溢出自身边界（按压缩放约 4dp + 弹性位移 4dp），
            // 默认 clipToPadding=true 会把溢出圆角裁成竖直断框；上界小于 15dp 内边距，装得下。
            clipChildren = false
            clipToPadding = false
        }
    ) {
        linearLayout(key = "SettingsCardSections:1666",
            lparams = params(widthMatchParent = true) {
                bottomMargin = 10.dp
            },
            init = {
                gravity = Gravity.CENTER or Gravity.START
            }
        ) {
            imageView(key = "SettingsCardSections:1674",
                lparams = params(15.dp, 15.dp) {
                    marginEnd = 10.dp
                }
            ) {
                setImageResource(R.drawable.ic_article)
                imageTintList = stateColorResource(R.color.colorTextGray)
            }
            textView(key = "SettingsCardSections:1682",
                lparams = params(widthMatchParent = true)
            ) {
                alpha = 0.85f
                isSingleLine = true
                text = stringResource(R.string.log_settings)
                textColor = colorResource(R.color.colorTextGray)
                textSize = 12f
            }
        }
        materialSwitch(key = "SettingsCardSections:1692",
            lparams = params(widthMatchParent = true) {
                bottomMargin = 5.dp
            }
        ) {
            bindFavoriteSwitch(this, HookEntry.PREF_LOG_ENABLED, directToggle = true)
            text = stringResource(R.string.log_capture_enable)
            isAllCaps = false
            textColor = colorResource(R.color.colorTextGray)
            textSize = 15f
            isChecked = logEnabled
            setOnCheckedChangeListener { button, checked ->
            applyModeledToggle(HookEntry.PREF_LOG_ENABLED, checked, button)
        }
        }
        textView(key = "SettingsCardSections:1712",
            lparams = params(widthMatchParent = true) {
                topMargin = 5.dp
            }
        ) {
            alpha = 0.6f
            setLineSpacing(6f, 1f)
            text = stringResource(R.string.log_capture_tip)
            textColor = colorResource(R.color.colorTextDark)
            textSize = 12f
        }
        // 详细度档位选择器（精简 / 完整）：底栏同款 scrub 控件（长按拖动切换 + 触点高光 + 弹簧回弹）。
        // 不走 skinSelectionControl：它会把这里整份替换成 surface 系表面，
        // 轨道与滑块就都成了灰白系，滑块的 primary 填充随之丢失。
        segmentScrubRow(
            key = "SettingsCardSections:1739",
            label = stringResource(R.string.log_level_label),
            description = stringResource(if (logVerbose) R.string.log_level_complete_desc else R.string.log_level_minimal_desc),
            descriptionInit = { logLevelDesc = this }
        ) {
            bindSettingDestination(this, HookEntry.PREF_LOG_LEVEL)
            configure(
                labels = listOf(
                    stringResource(R.string.log_level_minimal),
                    stringResource(R.string.log_level_complete)
                ),
                colors = com.lumen.coacervation.engine.widget.NavigationBarColors(
                    text = colorResource(R.color.colorTextGray),
                    selectedText = monetColors.onPrimary,
                    highlight = monetColors.primary
                ),
                thumbBackground = logLevelThumbBg(),
                trackBackground = RecipeDrawable(
                    DrawingRecipe.of(ShapeSpec.roundRect(Length.dp(10f)), FillSpec.solid(monetColors.background)),
                    resources.displayMetrics.density
                ),
                selectedIndex = if (logVerbose) 1 else 0,
                onSelect = ::commitLogLevel
            )
        }
    }
}

/**
 * 兼容子卡里的可点条目，与「重新适配当前版本」同一排法：左侧图标、标题（可带一行说明）、行尾箭头。
 * 行本身不留水平内边距，图标占住原来的文字缩进，标题因此与上下开关的文字左对齐，箭头与开关右缘对齐。
 * 只挂三个视图（行、图标、标题）：说明用样式跨度写在标题里，箭头是标题的行尾复合图标，
 * 这样拆分后的每个构建步骤仍在挂载上限之内。
 * 涟漪自绘（不解析主题的 selectableItemBackground）：全局主题模块可能把该属性解析成不透明色块盖住整行。
 */
private fun MainActivity.settingsEntryRow(
    scope: LinearSettingsScope,
    key: String,
    @DrawableRes icon: Int,
    title: String,
    summary: String? = null,
    topMargin: Int = 0,
    bottomMargin: Int = 0,
    row: LinearLayout.() -> Unit = {},
    label: TextView.() -> Unit = {},
    onClick: (View) -> Unit
): LinearLayout = with(scope) {
    // 图标跟标题字号走：系统字体放大时一起放大，不会显得又小又偏。
    val iconSize = (android.util.TypedValue.applyDimension(
        android.util.TypedValue.COMPLEX_UNIT_SP, 15f, resources.displayMetrics) * 1.2f).toInt()
    linearLayout(key = key,
        lparams = params(widthMatchParent = true) {
            this.topMargin = topMargin
            this.bottomMargin = bottomMargin
        },
        init = {
            // 图标、文字与行尾箭头都在整行内上下居中：标题折行或带说明时，图标对着整个条目的中线。
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = 48.dp
            background = selfRippleBackground(10f)
            updatePadding(horizontal = 0.dp, vertical = 10.dp)
            isClickable = true
            isFocusable = true
            setOnClickListener(onClick)
            row()
        }
    ) {
        imageView(key = "$key:icon", lparams = params(iconSize, iconSize) { marginEnd = 10.dp }) {
            setImageResource(icon)
            imageTintList = stateColorResource(R.color.colorTextGray)
            alpha = 0.8f
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        textView(key = "$key:title", lparams = params { weight = 1f }) {
            text = entryRowText(title, summary)
            textColor = colorResource(R.color.colorTextGray)
            textSize = 15f
            setLineSpacing(2.dp.toFloat(), 1f)
            compoundDrawablePadding = 8.dp
            setCompoundDrawablesRelative(null, null, entryChevron(), null)
            label()
        }
    }
}

/** 条目标题与可选说明合成一段文字：说明换行、缩小、减淡，与开关下方的说明同一观感。 */
private fun MainActivity.entryRowText(title: String, summary: String?): CharSequence {
    if (summary.isNullOrEmpty()) return title
    val muted = androidx.core.graphics.ColorUtils.setAlphaComponent(getColor(R.color.colorTextDark), 0x99)
    return android.text.SpannableStringBuilder(title).append('\n').apply {
        val start = length
        append(summary)
        // 15sp 标题里的 12sp 说明：用相对字号，跟随系统字体缩放。
        setSpan(android.text.style.RelativeSizeSpan(12f / 15f), start, length, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        setSpan(android.text.style.ForegroundColorSpan(muted), start, length, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
    }
}

private fun MainActivity.entryChevron(): android.graphics.drawable.Drawable? =
    androidx.appcompat.content.res.AppCompatResources.getDrawable(this, R.drawable.ic_chevron_end)?.mutate()?.apply {
        val size = (16 * resources.displayMetrics.density).toInt()
        setBounds(0, 0, size, size)
        setTint(getColor(R.color.colorTextGray))
        alpha = 0x8C
    }

/** 语义判定条目在设置面板保存后刷新说明。 */
internal fun MainActivity.semanticJevEntryText(): CharSequence =
    entryRowText(getString(R.string.semantic_jev_settings), semanticJevSummaryText())

/**
 * 条目下方的结果行：与条目标题对齐（让出图标位），没有文字时整行收起，不留空白；
 * 写入方只管 setText，显隐跟着内容走。
 */
private fun MainActivity.entryStatusLine(
    scope: LinearSettingsScope,
    key: String,
    init: TextView.() -> Unit
): TextView = with(scope) {
    // 与条目标题左对齐：让出与条目相同的图标位（图标随字号缩放）。
    val iconSize = (android.util.TypedValue.applyDimension(
        android.util.TypedValue.COMPLEX_UNIT_SP, 15f, resources.displayMetrics) * 1.2f).toInt()
    textView(key = key,
        lparams = params(widthMatchParent = true) {
            marginStart = iconSize + 10.dp
            bottomMargin = 6.dp
        }
    ) {
        visibility = View.GONE
        textColor = colorResource(R.color.colorTextGray)
        textSize = 12f
        setLineSpacing(6f, 1f)
        doAfterTextChanged { visibility = if (it.isNullOrEmpty()) View.GONE else View.VISIBLE }
        init()
    }
}

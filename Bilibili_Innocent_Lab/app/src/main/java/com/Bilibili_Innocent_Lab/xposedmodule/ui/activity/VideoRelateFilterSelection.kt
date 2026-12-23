// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.ui.activity

import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.FeaturePreferences

internal data class VideoRelateFilterOption(
    val preferenceKey: String,
    val isMatchingEnhancement: Boolean = false
)

/** 相关推荐勾选面板的稳定顺序；前五项沿用既有偏好，匹配增强固定在末尾。 */
internal object VideoRelateFilterCatalog {
    val contentOptions = listOf(
        VideoRelateFilterOption(FeaturePreferences.REMOVE_RELATE_COMMERCIAL),
        VideoRelateFilterOption(FeaturePreferences.REMOVE_RELATE_GAME),
        VideoRelateFilterOption(FeaturePreferences.REMOVE_RELATE_LIVE),
        VideoRelateFilterOption(FeaturePreferences.REMOVE_RELATE_COURSE),
        VideoRelateFilterOption(FeaturePreferences.REMOVE_RELATE_SPECIAL)
    )

    val panelOptions = contentOptions + VideoRelateFilterOption(
        FeaturePreferences.VIDEO_RELATE_MATCHING_ENHANCEMENT_ENABLED,
        isMatchingEnhancement = true
    )

    val contentPreferenceKeys: Set<String> = contentOptions.mapTo(linkedSetOf()) { it.preferenceKey }
}

/** 弹窗草稿：只有确认保存才生成变化集；隐藏推荐理由区域或置灰重叠项均不会清除已保存配置。 */
internal class VideoRelateFilterDraft(
    initialValues: Map<String, Boolean>,
    initialKeywords: String
) {
    private val supportedKeys = (
        VideoRelateFilterCatalog.panelOptions.map(VideoRelateFilterOption::preferenceKey) +
            listOf(
                FeaturePreferences.VIDEO_RELATE_UGC_ONLY,
                FeaturePreferences.VIDEO_RELATE_STRONG_MODE_ENABLED,
                FeaturePreferences.VIDEO_RELATE_REASON_FILTER_ENABLED
            )
    ).toSet()
    private val initial = supportedKeys.associateWith { initialValues[it] == true }
    private val current = initial.toMutableMap()
    private val initialKeywords = initialKeywords.take(MAX_KEYWORDS_LENGTH)

    var reasonKeywords: String = this.initialKeywords
        set(value) {
            field = value.take(MAX_KEYWORDS_LENGTH)
        }

    val ugcOnlyEnabled: Boolean
        get() = this[FeaturePreferences.VIDEO_RELATE_UGC_ONLY]

    /** 仅展示 UP 主投稿视频开启时，5 项细分类型过滤完全与其重叠，界面置灰但保留原勾选。 */
    val contentOptionsOverriddenByUgcOnly: Boolean
        get() = ugcOnlyEnabled

    fun isOptionOverridden(preferenceKey: String): Boolean =
        contentOptionsOverriddenByUgcOnly &&
            preferenceKey in VideoRelateFilterCatalog.contentPreferenceKeys

    val reasonFilterVisible: Boolean
        get() = this[FeaturePreferences.VIDEO_RELATE_MATCHING_ENHANCEMENT_ENABLED]

    val strongModeVisible: Boolean
        get() = reasonFilterVisible

    val keywordEditorVisible: Boolean
        get() = reasonFilterVisible &&
            this[FeaturePreferences.VIDEO_RELATE_REASON_FILTER_ENABLED]

    operator fun get(preferenceKey: String): Boolean = current[preferenceKey] == true

    operator fun set(preferenceKey: String, enabled: Boolean) {
        require(preferenceKey in current) { "Unknown video relate filter key: $preferenceKey" }
        current[preferenceKey] = enabled
    }

    fun selectedContentCount(): Int = VideoRelateFilterCatalog.contentOptions.count {
        current[it.preferenceKey] == true
    }

    fun selectAll() {
        VideoRelateFilterCatalog.panelOptions.forEach { option ->
            if (!isOptionOverridden(option.preferenceKey)) {
                current[option.preferenceKey] = true
            }
        }
    }

    fun clear() {
        current.keys.forEach { current[it] = false }
    }

    fun changedValues(): Map<String, Boolean> = current.filter { (key, value) ->
        initial[key] != value
    }

    fun keywordsChanged(): Boolean = reasonKeywords != initialKeywords

    companion object {
        const val MAX_KEYWORDS_LENGTH = 4_096
    }
}

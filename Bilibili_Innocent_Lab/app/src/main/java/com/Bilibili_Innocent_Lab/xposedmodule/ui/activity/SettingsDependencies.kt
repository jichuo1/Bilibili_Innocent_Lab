// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.Bilibili_Innocent_Lab.xposedmodule.ui.activity

import com.Bilibili_Innocent_Lab.xposedmodule.hook.HookEntry
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.FeaturePreferences
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.OjinjinEngineMode
import com.Bilibili_Innocent_Lab.xposedmodule.settings.backup.SettingsCatalog
import com.Bilibili_Innocent_Lab.xposedmodule.settings.ModuleUiSettings

/** UI availability only: saved child values and host configuration stay intact. */
internal object SettingsDependencies {
    // Model management is an action, not a backed-up preference or a search destination.
    const val FRAME_MODEL = "player.frame_interpolation.model"

    /** Available while [key] (or any of [alternatives]) has [enabled] and every [requiredWith] key is true. */
    internal data class Requirement(
        val key: String,
        val enabled: Boolean = true,
        val alternatives: List<String> = emptyList(),
        val requiredWith: List<String> = emptyList()
    ) {
        val keys: List<String> get() = listOf(key) + alternatives + requiredWith
        val primaryKeys: List<String> get() = listOf(key) + alternatives
    }

    val requirements: Map<String, Requirement> = buildMap {
        fun children(parent: String, vararg ids: String) {
            ids.forEach { put(it, Requirement(parent)) }
        }
        children(FeaturePreferences.PLAYER_FRAME_INTERPOLATION,
            "player.frame_interpolation.max_fps", "player.frame_interpolation.status_toast",
            "player.frame_interpolation.disable_thermal_control", "player.frame_interpolation.force_mode",
            FRAME_MODEL)
        put("player.frame_interpolation.mode",
            Requirement(FeaturePreferences.PLAYER_FRAME_INTERPOLATION,
                requiredWith = listOf(FeaturePreferences.PLAYER_FRAME_INTERPOLATION_FORCE_MODE)))
        children(
            FeaturePreferences.PLAYER_SUPER_RESOLUTION,
            SettingsCatalog.ID_PLAYER_SUPER_RESOLUTION_QUALITY,
            SettingsCatalog.ID_PLAYER_SUPER_RESOLUTION_MODE
        )
        children(
            FeaturePreferences.PLAYER_AUTO_HDR,
            SettingsCatalog.ID_PLAYER_AUTO_HDR_SCOPE,
            SettingsCatalog.ID_PLAYER_AUTO_HDR_STRENGTH
        )
        children(FeaturePreferences.SPONSORBLOCK_ENABLED, "player.sponsorblock.automatic", "player.sponsorblock.story",
            SettingsCatalog.ID_SPONSORBLOCK_SEEKBAR_HIGHLIGHT)
        children(FeaturePreferences.AI_INSIGHT_ENABLED, "compat.ai_insight.auto_chapters")
        // Onboarding is skipped inside the guest installer, which either browsing mode starts.
        put("browsing.guest.skip_onboarding",
            Requirement(FeaturePreferences.NO_LOGIN_ENABLED, alternatives = listOf(FeaturePreferences.INCOGNITO_ENABLED)))
        put("player.long_press_speed.percent", Requirement(FeaturePreferences.PLAYER_DISABLE_LONG_PRESS, false))
        put("player.end_page_recommend.ads_hidden", Requirement(FeaturePreferences.HIDE_PLAYER_END_PAGE_RECOMMEND, false))
        children(FeaturePreferences.LIVE_ROOM_ELEMENTS_ENABLED, SettingsCatalog.ID_LIVE_ROOM_ELEMENTS_HIDDEN)
        children(FeaturePreferences.PLAYER_LANDSCAPE_ELEMENTS_ENABLED, SettingsCatalog.ID_PLAYER_LANDSCAPE_ELEMENTS_HIDDEN)
        children(FeaturePreferences.PLAYER_TOOLBAR_ELEMENTS_ENABLED, SettingsCatalog.ID_PLAYER_TOOLBAR_ELEMENTS_HIDDEN)
        children(FeaturePreferences.HIDE_MINE_VIP, "mine.vip.space_kept")
        children(FeaturePreferences.HOST_BOTTOM_BAR_LIQUID_GLASS, "host.mine.garb_dim.enabled",
            "host.bottom_bar.badge_accent.enabled")
        children(HookEntry.PREF_LOG_ENABLED, "diagnostics.logging.level")
        children(FeaturePreferences.COMMENT_KEYWORD_FILTER_ENABLED, "comments.keyword_filter.keywords")
        children(FeaturePreferences.COMMENT_MIN_LEVEL_FILTER_ENABLED, "comments.minimum_level_filter.level")
        children(FeaturePreferences.COMMENT_USER_FILTER_ENABLED, "comments.user_filter.rules")
        val fishOrPromo = Requirement(
            FeaturePreferences.COMMENT_FISH_FILTER_ENABLED,
            alternatives = listOf(FeaturePreferences.COMMENT_PROMO_FILTER_ENABLED)
        )
        put("comments.fish_filter.sensitivity", fishOrPromo)
        put("comments.fish_filter.engine_mode", fishOrPromo)
        put("comments.fish_filter.built_in_rule", fishOrPromo)
        put("comments.fish_filter.whitelist", fishOrPromo)
        children(FeaturePreferences.COMMENT_FISH_FILTER_ENABLED,
            "comments.fish_filter.nickname_words", "comments.fish_filter.text_words",
            "comments.fish_filter.protect_high_level", "comments.fish_filter.strong_mode")
        children(FeaturePreferences.DANMAKU_WEIGHT_FILTER_ENABLED, "player.danmaku.weight_filter.minimum")
        children(FeaturePreferences.DYNAMIC_KEYWORD_FILTER_ENABLED, "dynamic.keyword_filter.keywords")
        children(FeaturePreferences.DYNAMIC_AUTHOR_FILTER_ENABLED, "dynamic.author_filter.rules")
        children(FeaturePreferences.SEARCH_KEYWORD_FILTER_ENABLED, "search.keyword_filter.keywords")
        children(FeaturePreferences.SEARCH_AUTHOR_FILTER_ENABLED, "search.author_filter.rules")
        children(FeaturePreferences.HOME_RECOMMEND_TITLE_FILTER_ENABLED, "home.recommend.title_filter.keywords")
        listOf(
            FeaturePreferences.COMMENT_SEMANTIC_FILTER_ENABLED to "comments",
            FeaturePreferences.DANMAKU_SEMANTIC_FILTER_ENABLED to "player.danmaku",
            FeaturePreferences.DYNAMIC_SEMANTIC_FILTER_ENABLED to "dynamic",
            FeaturePreferences.VIDEO_SEMANTIC_FILTER_ENABLED to "video"
        ).forEach { (key, prefix) ->
            children(key, "$prefix.semantic_filter.rules", "$prefix.semantic_filter.custom_rules",
                "$prefix.semantic_filter.source")
        }
    }

    val parentKeys: Set<String> = requirements.values.flatMap { it.keys }.toSet() +
        FeaturePreferences.COMMENT_FISH_ENGINE_MODE

    fun available(id: String, settings: ModuleUiSettings, unavailableFishMode: String? = null): Boolean {
        if (id == SettingsCatalog.ID_COMMENT_FISH_STRONG_MODE) {
            val mode = OjinjinEngineMode.fromId(settings.string(FeaturePreferences.COMMENT_FISH_ENGINE_MODE))
            if (mode != OjinjinEngineMode.RULES_ONLY && mode.id != unavailableFishMode) return false
        }
        return requirements[id]?.let {
            it.primaryKeys.any { key -> settings.bool(key) == it.enabled } &&
                it.requiredWith.all { key -> settings.bool(key) }
        } ?: true
    }
}

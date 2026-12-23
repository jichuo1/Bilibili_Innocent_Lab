// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.settings.backup

import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.DanmakuPurifyPolicy
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.PlayerSpeedConfig
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.RuleSetCodec
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.TextNormalizer
import java.math.BigDecimal

/** 映射到 BIL 的稳定设置 ID。源键和门控按上游 7c792dc8fe 的实际消费者核对。 */
internal object BiliRoamingSettingMappings {
    private const val DEFAULT_SPEED_KEY = "default_speed"
    private const val HOME_TITLES_KEY = "home_filter_keywords_title"
    private const val OLD_HOME_TITLE_SWITCH = "keywords_filter_title_recommend"
    private const val OLD_HOME_TITLES_KEY = "keywords_filter_title_recommend_list"
    private const val HOME_FILTER_MIGRATED = "home_filter_prefs_migrated"
    private const val LONG_PRESS_SPEED_KEY = "long_press_speed"

    private val directSwitches = mapOf(
        "auto_dark_splash" to "splash.auto_night.enabled",
        "music_notification" to "system.media_notification.enabled",
        "teenagers_mode_dialog" to "prompt.teenagers_mode.blocked",
        "purify_share" to "share.content.purified",
        "mini_program" to "share.mini_program.direct_link",
        "force_browser" to "links.external_browser.enabled",
        "enable_av" to "numbers.bv_as_av.enabled",
        "forbid_switch_live_room" to "live.room_switch.blocked",
        "disable_live_room_double_click" to "live.double_tap.pause",
        "forbid_player_long_click_accelerate" to "player.long_press.disabled",
        "disable_story_full" to "player.portrait_control.hidden",
        "replace_story_video" to "home.vertical.open_detail",
        "block_update" to "client.update_prompt.blocked",
        "disable_vip_dm_colorful" to "player.danmaku.vip_colorful.removed",
        "dialog_blur_background" to SettingsCatalog.ID_HOST_WINDOW_BLUR,
        "block_comment_guide" to "comments.empty_guide.removed",
        "search_filter_remove_relate_promote" to "search.commercial.removed",
        "custom_subtitle" to "player.subtitle.style.enabled"
    )
    private val hiddenSwitches = mapOf(
        "purify_splash" to "splash.ads.purified",
        "purify_game" to "home.top_bar.game_menu.hidden",
        "remove_vip_section" to "mine.vip.hidden",
        "remove_video_UgcSeason" to "purify.detail.ugc_season.removed",
        "remove_video_honor" to "purify.detail.honor.removed",
        "block_word_search" to "comments.search_links.removed",
        "block_live_order" to "purify.detail.live_order.removed",
        "remove_up_vip_label" to "purify.detail.up_vip_label.removed",
        "block_video_comment" to "comments.section.hidden",
        "comment_filter_block_at_comment" to "comments.at_only.removed",
        "remove_video_cmd_dms" to "player.interactive_overlays.hidden",
        "purify_city" to "dynamic.city_tab.hidden",
        "purify_campus" to "dynamic.school_tab.hidden",
        "prefer_video_tab" to "dynamic.video_tab.preferred",
        "customize_dynamic_all_rm_topic" to "dynamic.topic_list.hidden",
        "customize_dynamic_rm_blocked" to "dynamic.charge_only.removed"
    )
    private val homeCategories = listOf(
        "advertisement" to "home.recommend.ads.removed",
        "banner" to "ads.home_banner.hidden",
        "picture" to "home.recommend.pictures.removed",
        "vertical" to "home.recommend.vertical.removed",
        "live" to "home.recommend.live.removed",
        "bangumi" to "home.recommend.pgc.removed"
    )
    private val laterHomeCategories = listOf(
        "game" to "home.recommend.game_promotions.removed",
        "large_cover" to "home.recommend.large.removed"
    )
    private val storyCategories = listOf(
        "ad" to "story.ads.removed",
        "short" to "story.short_drama.removed",
        "shopping" to "story.shopping.removed",
        "tv" to "story.tv.removed",
        "doc" to "story.documentaries.removed",
        "movie" to "story.movies.removed",
        "music" to "story.music.removed"
    )
    private val forkStoryCategories = listOf("ad" to "story.ads.removed", "live" to "story.live.removed")

    val mappedKeys: Set<String> = directSwitches.keys + hiddenSwitches.keys + setOf(
        "purify_search", "play_arc_conf", "skip_video_ad", DEFAULT_SPEED_KEY, LONG_PRESS_SPEED_KEY, "danmaku_filter_weight",
        "target_comment_author_level", "comment_copy_enhance", "customize_home_recommend",
        "purify_story_video_ad_tags", "filter_story", "default_playback_speed", "long_press_playback_speed",
        "playback_speed_override", "purify_endpage", HOME_TITLES_KEY, OLD_HOME_TITLE_SWITCH, OLD_HOME_TITLES_KEY
    )
    val sourceKeys: Set<String> = mappedKeys + setOf(
        "hidden", "comment_copy", HOME_FILTER_MIGRATED, "home_filter_title_regex_mode", "hide_short_duration_recommend_limit",
        "home_filter_apply_to_relate"
    )

    fun convert(preferences: Map<String, BiliRoamingPreference>): List<List<Pair<String, SettingValue>>> {
        val hidden = preferences.gate("hidden")
        // Pegasus 从 v1.6.11 起检查 hidden，v1.7.0 才把 CM v2 加入广告选项。
        val supportsCmV2 = preferences[DEFAULT_SPEED_KEY]?.integer() != null ||
            preferences[LONG_PRESS_SPEED_KEY]?.integer() != null || preferences["purify_story_video_ad_tags"]?.type == "set"
        val usesHomeFilterGate = supportsCmV2 || preferences["home_filter_apply_to_relate"]?.boolean() != null ||
            preferences["danmaku_filter_weight"]?.integer() != null
        val newerThanOldPlayer = usesHomeFilterGate || preferences[HOME_TITLES_KEY]?.type == "set" ||
            preferences["hide_short_duration_recommend_limit"]?.integer() != null
        val hasForkPlayer = preferences["default_playback_speed"]?.type == "float" ||
            preferences["long_press_playback_speed"]?.type == "float" || preferences["filter_story"]?.type == "set"
        val hasLegacyHomeFilters = (!newerThanOldPlayer && preferences["default_playback_speed"]?.string() != null) ||
            (preferences.gate(HOME_FILTER_MIGRATED) == false && preferences[OLD_HOME_TITLES_KEY]?.string() != null)
        val homeFiltersEnabled = when {
            usesHomeFilterGate -> hidden
            hidden == true || hasLegacyHomeFilters -> true
            else -> null // 缺少版本证据时，不能把源选中项解释为关闭。
        }
        return preferences.map { (key, preference) ->
            directSwitches[key]?.let { return@map switches(preference.boolean(), it) }
            hiddenSwitches[key]?.let { return@map switches(preference.boolean().withGate(hidden), it) }

            when (key) {
                "purify_search" -> switches(
                    preference.boolean().withGate(hidden), "search.home_recommend.hidden", "home.top_bar.search_word.hidden"
                )
                "play_arc_conf" -> switches(
                    preference.boolean(), "player.capability.background", "player.capability.small_window", "player.capability.cast"
                )
                "skip_video_ad" -> switches(
                    preference.boolean(), "player.sponsorblock.enabled", "player.sponsorblock.automatic"
                )
                DEFAULT_SPEED_KEY -> speed(preference, hostSentinel = 100, SettingsCatalog.ID_PLAYER_DEFAULT_SPEED)
                LONG_PRESS_SPEED_KEY -> speed(preference, hostSentinel = 300, SettingsCatalog.ID_PLAYER_LONG_PRESS_SPEED)
                "default_playback_speed" -> {
                    if (preference.type == "float") {
                        forkSpeed(preference, SettingsCatalog.ID_PLAYER_DEFAULT_SPEED)
                    } else {
                        val percent = preference.string()?.let(::legacyPercent)
                        if (newerThanOldPlayer || DEFAULT_SPEED_KEY in preferences || percent == null) emptyList()
                        else listOf(SettingsCatalog.ID_PLAYER_DEFAULT_SPEED to SettingValue.IntValue(percent))
                    }
                }
                "long_press_playback_speed" -> forkSpeed(preference, SettingsCatalog.ID_PLAYER_LONG_PRESS_SPEED)
                "playback_speed_override" -> if (hasForkPlayer || !newerThanOldPlayer) legacySpeedMenu(preference) else emptyList()
                "purify_endpage" -> switches(
                    preference.boolean().takeUnless { newerThanOldPlayer }, "player.end_page_recommend.hidden"
                )
                "danmaku_filter_weight" -> threshold(
                    preference.integer(),
                    DanmakuPurifyPolicy.MIN_WEIGHT..DanmakuPurifyPolicy.MAX_WEIGHT,
                    "player.danmaku.weight_filter.enabled",
                    SettingsCatalog.ID_DANMAKU_WEIGHT_MINIMUM
                )
                "target_comment_author_level" -> threshold(
                    preference.value?.takeIf { preference.type == "long" }?.toIntOrNull()?.takeIf { it in 0..6 }?.let { level ->
                        when {
                            level == 0 || hidden == true -> level
                            hidden == false -> 0
                            else -> null
                        }
                    },
                    1..6,
                    "comments.minimum_level_filter.enabled",
                    "comments.minimum_level_filter.level"
                )
                "comment_copy_enhance" -> switches(
                    preference.boolean().withGate(preferences.gate("comment_copy")),
                    SettingsCatalog.ID_FREE_COPY_COMMENT, SettingsCatalog.ID_FREE_COPY_DESCRIPTION
                )
                "customize_home_recommend" -> {
                    // v1.4.4 的集合尚无大卡和游戏选项。没有后期设置可佐证时只迁移明确勾选的新增项。
                    val supportsLaterCategories = "game" in preference.strings ||
                        preferences.gate(HOME_FILTER_MIGRATED) == true || usesHomeFilterGate
                    val later = if (supportsLaterCategories) laterHomeCategories
                    else laterHomeCategories.filter { (tag, _) -> tag in preference.strings }
                    val supported = homeCategories + later
                    val supportedCategories = if (supportsCmV2) supported + ("advertisement" to "home.recommend.cm_v2.removed") else supported
                    categories(preference, homeFiltersEnabled, supportedCategories)
                }
                HOME_TITLES_KEY -> {
                    if (preference.type != "set" || homeFiltersEnabled == null ||
                        preferences.gate("home_filter_title_regex_mode") != false
                    ) emptyList()
                    else titleKeywords(preference.strings, homeFiltersEnabled && preference.strings.any(String::isNotEmpty))
                }
                OLD_HOME_TITLE_SWITCH -> {
                    if (OLD_HOME_TITLES_KEY in preferences) emptyList() else legacyTitleKeywords(null, preferences)
                }
                OLD_HOME_TITLES_KEY -> legacyTitleKeywords(preference, preferences)
                "purify_story_video_ad_tags" -> categories(preference, true, storyCategories)
                "filter_story" -> categories(preference, hidden, forkStoryCategories)
                else -> emptyList()
            }
        }
    }

    private fun Map<String, BiliRoamingPreference>.gate(key: String): Boolean? {
        val value = get(key) ?: return false
        return value.boolean()
    }

    private fun Boolean?.withGate(gate: Boolean?): Boolean? = when (this) {
        true -> gate
        false -> false
        null -> null
    }

    private fun switches(value: Boolean?, vararg ids: String): List<Pair<String, SettingValue>> =
        if (value == null) emptyList() else ids.map { it to SettingValue.Bool(value) }

    private fun categories(
        preference: BiliRoamingPreference,
        enabled: Boolean?,
        categories: List<Pair<String, String>>
    ): List<Pair<String, SettingValue>> {
        if (preference.type != "set" || enabled == null) return emptyList()
        val selected = preference.strings.toSet()
        return categories.map { (tag, id) -> id to SettingValue.Bool(enabled && tag in selected) }
    }

    private fun speed(preference: BiliRoamingPreference, hostSentinel: Int, id: String): List<Pair<String, SettingValue>> {
        val percent = preference.integer() ?: return emptyList()
        if (percent == hostSentinel) return listOf(id to SettingValue.IntValue(PlayerSpeedConfig.FOLLOW_HOST))
        if (percent !in PlayerSpeedConfig.MIN_PERCENT..PlayerSpeedConfig.MAX_PERCENT) return emptyList()
        return listOf(id to SettingValue.IntValue(percent))
    }

    /** 旧版保存倍率字符串；显式 "1" 是 1×，与新版整数 100 的哨兵含义不同。 */
    private fun legacyPercent(raw: String): Int? {
        val speed = raw.trim().takeIf { it.length in 1..32 }?.toBigDecimalOrNull() ?: return null
        if (speed < BigDecimal.valueOf(PlayerSpeedConfig.MIN_PERCENT.toLong(), 2) ||
            speed > BigDecimal.valueOf(PlayerSpeedConfig.MAX_PERCENT.toLong(), 2)
        ) return null
        return runCatching { speed.movePointRight(2).intValueExact() }.getOrNull()
    }

    private fun forkSpeed(preference: BiliRoamingPreference, id: String): List<Pair<String, SettingValue>> {
        val raw = preference.value?.takeIf { preference.type == "float" && it.length in 1..32 } ?: return emptyList()
        val percent = if (raw.toBigDecimalOrNull()?.signum() == 0) PlayerSpeedConfig.FOLLOW_HOST else legacyPercent(raw)
        return if (percent == null) emptyList() else listOf(id to SettingValue.IntValue(percent))
    }

    private fun legacySpeedMenu(preference: BiliRoamingPreference): List<Pair<String, SettingValue>> {
        val raw = preference.string()?.takeIf { it.length <= PlayerSpeedConfig.MAX_MENU_SPEC_LENGTH } ?: return emptyList()
        val tokens = raw.split(' ').filter(String::isNotBlank)
        if (tokens.size > PlayerSpeedConfig.MAX_MENU_OPTIONS) return emptyList()
        val percents = tokens.map { legacyPercent(it) ?: return emptyList() }
        return listOf(SettingsCatalog.ID_PLAYER_SPEED_MENU to SettingValue.Text(PlayerSpeedConfig.encodeMenuPercents(percents)))
    }

    private fun legacyTitleKeywords(
        sourceWords: BiliRoamingPreference?,
        preferences: Map<String, BiliRoamingPreference>
    ): List<Pair<String, SettingValue>> {
        if (HOME_TITLES_KEY in preferences || preferences.gate(HOME_FILTER_MIGRATED) != false ||
            preferences.gate("home_filter_title_regex_mode") != false
        ) return emptyList()
        val sourceSwitch = preferences[OLD_HOME_TITLE_SWITCH]
        // v1.5.2 以后的旧字符串版本直接使用标题词。新增的时长偏好可以辨认已失效的旧开关。
        val hasIndependentRules = sourceSwitch == null || preferences["hide_short_duration_recommend_limit"]?.integer() != null
        val raw = sourceWords?.string()
        val words = raw?.split('|').orEmpty()
        val enabled = if (hasIndependentRules) words.any(String::isNotEmpty) else sourceSwitch?.boolean() ?: return emptyList()
        if (sourceWords == null) return if (enabled || hasIndependentRules) emptyList()
        else switches(false, "home.recommend.title_filter.enabled")
        return if (raw == null) emptyList() else titleKeywords(words, enabled)
    }

    private fun titleKeywords(words: List<String>, enabled: Boolean): List<Pair<String, SettingValue>> {
        val terms = words.filter(String::isNotEmpty)
        // BIL 的规则分隔符不可转义。含分隔符的漫游词不能拆成会扩大命中范围的新规则。
        if (terms.any { it != it.trim() || RuleSetCodec.parse(it) != setOf(TextNormalizer.forMatching(it)) }) return emptyList()
        val rules = terms.distinct().joinToString("\n")
        if (rules.length > SettingSpec.DEFAULT_MAX_STRING_LENGTH) return emptyList()
        return listOf(
            "home.recommend.title_filter.enabled" to SettingValue.Bool(enabled),
            "home.recommend.title_filter.keywords" to SettingValue.Text(rules)
        )
    }

    private fun threshold(
        level: Int?,
        supported: IntRange,
        enabledId: String,
        levelId: String
    ): List<Pair<String, SettingValue>> = when {
        level == 0 -> listOf(enabledId to SettingValue.Bool(false))
        level != null && level in supported -> listOf(enabledId to SettingValue.Bool(true), levelId to SettingValue.IntValue(level))
        else -> emptyList()
    }
}

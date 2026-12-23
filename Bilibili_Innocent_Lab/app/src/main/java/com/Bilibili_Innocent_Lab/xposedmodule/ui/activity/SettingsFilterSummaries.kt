// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.ui.activity

import androidx.annotation.StringRes
import com.Bilibili_Innocent_Lab.xposedmodule.R
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.FeaturePreferences
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.ExactRuleSetCodec
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.PublishTimeMode
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.PublishTimePoint
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.PublishTimeUnit
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.TidBlocklistCodec
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.VideoPublishTimeRule
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * 各筛选面板的取值与摘要文案。
 *
 * 全部是纯 getter：读 MainActivity 上的状态字段，拼一行给设置项显示，
 * 不碰视图、不改状态、不发起 IPC。放在这里只是为了让 MainActivity 回到
 * "Activity 骨架 + 界面构建"，摘要口径的改动不必再在近万行里翻。
 *
 * 文件名以 `Summaries.kt` 结尾 = 落进 `SettingsUiSource.VOLUME_SUFFIXES` 的扫描集，
 * 于是 `SettingsDialogExtractionTest` 的四条结构约束继续管着它：
 * 不许顶层 `var`、不许注册生命周期回调、顶层函数必须挂在 MainActivity 上。
 * **不要**把文件改成不在扫描集里的名字——那等于让这些代码脱管。
 */

internal fun MainActivity.homeRecommendFilterValues(): Map<String, Boolean> = mapOf(
    FeaturePreferences.REMOVE_HOME_RECOMMEND_ADS to removeHomeRecommendAds,
    FeaturePreferences.REMOVE_HOME_RECOMMEND_PICTURES to removeHomeRecommendPictures,
    FeaturePreferences.REMOVE_HOME_RECOMMEND_GAME_PROMOTIONS to removeHomeRecommendGamePromotions,
    FeaturePreferences.REMOVE_HOME_RECOMMEND_LIVE to removeHomeRecommendLive,
    FeaturePreferences.REMOVE_HOME_RECOMMEND_PGC to removeHomeRecommendPgc,
    FeaturePreferences.REMOVE_HOME_RECOMMEND_COMIC to removeHomeRecommendComic,
    FeaturePreferences.REMOVE_HOME_RECOMMEND_SPECIAL_CARDS to removeHomeRecommendSpecialCards,
    FeaturePreferences.REMOVE_HOME_RECOMMEND_COURSES to removeHomeRecommendCourses,
    FeaturePreferences.REMOVE_HOME_RECOMMEND_LARGE to removeHomeRecommendLarge
)

internal fun MainActivity.homeRecommendFilterSummary(): String {
    val selected = homeRecommendFilterValues().values.count { it }
    return if (selected == 0) getString(R.string.home_recommend_filter_summary_none) else {
        getString(R.string.home_recommend_filter_summary_selected,
            selected, HomeRecommendFilterCatalog.preferenceKeys.size)
    }
}

@StringRes
internal fun MainActivity.homeRecommendFilterLabel(preferenceKey: String): Int = when (preferenceKey) {
    FeaturePreferences.REMOVE_HOME_RECOMMEND_ADS -> R.string.remove_home_recommend_ads
    FeaturePreferences.REMOVE_HOME_RECOMMEND_PICTURES -> R.string.remove_home_recommend_pictures
    FeaturePreferences.REMOVE_HOME_RECOMMEND_GAME_PROMOTIONS ->
        R.string.remove_home_recommend_game_promotions
    FeaturePreferences.REMOVE_HOME_RECOMMEND_LIVE -> R.string.remove_home_recommend_live
    FeaturePreferences.REMOVE_HOME_RECOMMEND_PGC -> R.string.remove_home_recommend_pgc
    FeaturePreferences.REMOVE_HOME_RECOMMEND_COMIC -> R.string.remove_home_recommend_comic
    FeaturePreferences.REMOVE_HOME_RECOMMEND_SPECIAL_CARDS -> R.string.remove_home_recommend_special_cards
    FeaturePreferences.REMOVE_HOME_RECOMMEND_COURSES -> R.string.remove_home_recommend_courses
    FeaturePreferences.REMOVE_HOME_RECOMMEND_LARGE -> R.string.remove_home_recommend_large
    else -> error("Unknown home recommendation filter key: $preferenceKey")
}

internal fun MainActivity.portraitContentFilterValues(): Map<String, Boolean> = mapOf(
    FeaturePreferences.REMOVE_HOME_RECOMMEND_VERTICAL to removeHomeRecommendVertical,
    FeaturePreferences.REMOVE_STORY_ADS to removeStoryAds,
    FeaturePreferences.REMOVE_STORY_LIVE to removeStoryLive,
    FeaturePreferences.REMOVE_STORY_GAMES to removeStoryGames,
    FeaturePreferences.REMOVE_STORY_COURSES to removeStoryCourses,
    FeaturePreferences.REMOVE_STORY_SHORT_DRAMA to removeStoryShortDrama,
    FeaturePreferences.REMOVE_STORY_SHOPPING to removeStoryShopping,
    FeaturePreferences.REMOVE_STORY_MUSIC to removeStoryMusic,
    FeaturePreferences.REMOVE_STORY_BANGUMI to removeStoryBangumi,
    FeaturePreferences.REMOVE_STORY_MOVIES to removeStoryMovies,
    FeaturePreferences.REMOVE_STORY_DOCUMENTARIES to removeStoryDocumentaries,
    FeaturePreferences.REMOVE_STORY_TV to removeStoryTv,
    FeaturePreferences.REMOVE_STORY_VARIETY to removeStoryVariety
)

internal fun MainActivity.portraitContentFilterSummary(): String {
    val selected = portraitContentFilterValues().values.count { it }
    return if (selected == 0) {
        getString(R.string.portrait_content_filter_summary_none)
    } else {
        getString(
            R.string.portrait_content_filter_summary_selected,
            selected,
            PortraitContentFilterCatalog.options.size
        )
    }
}

internal fun MainActivity.detailModuleFilterValues(): Map<String, Boolean> = mapOf(
    FeaturePreferences.REMOVE_DETAIL_HONOR to removeDetailHonor,
    FeaturePreferences.REMOVE_DETAIL_LIVE_ORDER to removeDetailLiveOrder,
    FeaturePreferences.REMOVE_DETAIL_UGC_SEASON to removeDetailUgcSeason,
    FeaturePreferences.REMOVE_DETAIL_UP_VIP_LABEL to removeDetailUpVipLabel,
    FeaturePreferences.REMOVE_DETAIL_TOPIC_TAGS to removeDetailTopicTags,
    FeaturePreferences.REMOVE_DETAIL_STAFF_FOLLOW to removeDetailStaffFollow,
    FeaturePreferences.REMOVE_DETAIL_HOT_BANNER to removeDetailHotBanner
)

internal fun MainActivity.detailModuleFilterSummary(): String {
    val selected = detailModuleFilterValues().values.count { it }
    return if (selected == 0) {
        getString(R.string.detail_module_purify_summary_none)
    } else {
        getString(
            R.string.detail_module_purify_summary_selected,
            selected,
            DetailComponentPanelCatalog.preferenceKeys.size
        )
    }
}

@StringRes
internal fun MainActivity.detailModuleFilterLabel(preferenceKey: String): Int = when (preferenceKey) {
    FeaturePreferences.REMOVE_DETAIL_HONOR -> R.string.remove_detail_honor
    FeaturePreferences.REMOVE_DETAIL_LIVE_ORDER -> R.string.remove_detail_live_order
    FeaturePreferences.REMOVE_DETAIL_UGC_SEASON -> R.string.remove_detail_ugc_season
    FeaturePreferences.REMOVE_DETAIL_UP_VIP_LABEL -> R.string.remove_detail_up_vip_label
    FeaturePreferences.REMOVE_DETAIL_TOPIC_TAGS -> R.string.remove_detail_topic_tags
    FeaturePreferences.REMOVE_DETAIL_STAFF_FOLLOW -> R.string.remove_detail_staff_follow
    FeaturePreferences.REMOVE_DETAIL_HOT_BANNER -> R.string.remove_detail_hot_banner
    else -> error("Unknown detail module filter key: ")
}

internal fun MainActivity.videoRelateFilterValues(): Map<String, Boolean> = mapOf(
    FeaturePreferences.VIDEO_RELATE_UGC_ONLY to videoRelateUgcOnly,
    FeaturePreferences.REMOVE_RELATE_COMMERCIAL to removeRelateCommercial,
    FeaturePreferences.REMOVE_RELATE_GAME to removeRelateGame,
    FeaturePreferences.REMOVE_RELATE_LIVE to removeRelateLive,
    FeaturePreferences.REMOVE_RELATE_COURSE to removeRelateCourse,
    FeaturePreferences.REMOVE_RELATE_SPECIAL to removeRelateSpecial,
    FeaturePreferences.VIDEO_RELATE_MATCHING_ENHANCEMENT_ENABLED to
        videoRelateMatchingEnhancementEnabled,
    FeaturePreferences.VIDEO_RELATE_STRONG_MODE_ENABLED to
        videoRelateStrongModeEnabled,
    FeaturePreferences.VIDEO_RELATE_REASON_FILTER_ENABLED to
        videoRelateReasonFilterEnabled
)

internal fun MainActivity.videoRelateFilterSummary(): String {
    if (videoRelateUgcOnly) {
        return when {
            videoRelateMatchingEnhancementEnabled && videoRelateStrongModeEnabled ->
                getString(R.string.video_relate_filter_summary_ugc_only_strong)
            videoRelateMatchingEnhancementEnabled ->
                getString(R.string.video_relate_filter_summary_ugc_only_enhanced)
            else -> getString(R.string.video_relate_filter_summary_ugc_only)
        }
    }
    val selected = VideoRelateFilterCatalog.contentOptions.count {
        videoRelateFilterValues()[it.preferenceKey] == true
    }
    return when {
        videoRelateMatchingEnhancementEnabled && videoRelateStrongModeEnabled -> getString(
            R.string.video_relate_filter_summary_strong,
            selected,
            VideoRelateFilterCatalog.contentOptions.size
        )
        videoRelateMatchingEnhancementEnabled -> getString(
            R.string.video_relate_filter_summary_enhanced,
            selected,
            VideoRelateFilterCatalog.contentOptions.size
        )
        selected == 0 -> getString(R.string.video_relate_filter_summary_none)
        else -> getString(
            R.string.video_relate_filter_summary_selected,
            selected,
            VideoRelateFilterCatalog.contentOptions.size
        )
    }
}

internal fun MainActivity.refreshVideoRelateOverlapUi() {
    videoRelateFilterSummaryView?.text = videoRelateFilterSummary()
    detailAppPromotionOverlapHintView?.visibility =
        if (videoRelateUgcOnly) android.view.View.VISIBLE else android.view.View.GONE
}

internal fun MainActivity.recommendationRuleCount(value: String, tags: Boolean): String {
    val count = if (tags) TidBlocklistCodec.parse(value).size + TidBlocklistCodec.parseNames(value).size
        else ExactRuleSetCodec.parse(value).size
    return if (count == 0) "" else count.toString()
}

internal fun MainActivity.ruleEntryText(
    @StringRes titleRes: Int,
    @StringRes emptyRes: Int,
    @StringRes currentRes: Int,
    value: String
): String = getString(titleRes) + "\n" +
    if (value.isBlank()) getString(emptyRes) else getString(currentRes, value)

/** 评论发布者规则入口文案；与评论关键词入口保持同一行结构。 */
internal fun MainActivity.commentUserFilterSummaryText(value: String): String =
    getString(R.string.comment_user_filter_rules) + "\n" +
        if (value.isBlank()) {
            getString(R.string.comment_user_filter_rules_empty)
        } else {
            getString(R.string.comment_user_filter_rules_current, value)
        }

internal fun MainActivity.ruleSummary(value: String): String = if (value.isBlank()) {
    getString(R.string.custom_hide_rules_empty)
} else {
    getString(R.string.custom_hide_rules_current, value)
}

internal fun MainActivity.recommendVideoDurationSummary(): String = when {
    recommendVideoMinDurationSeconds <= 0 && recommendVideoMaxDurationSeconds <= 0 ->
        getString(R.string.recommend_video_duration_range_empty)
    recommendVideoMaxDurationSeconds <= 0 -> getString(
        R.string.recommend_video_duration_min_only,
        formatDurationSeconds(recommendVideoMinDurationSeconds)
    )
    recommendVideoMinDurationSeconds <= 0 -> getString(
        R.string.recommend_video_duration_max_only,
        formatDurationSeconds(recommendVideoMaxDurationSeconds)
    )
    else -> getString(
        R.string.recommend_video_duration_both,
        formatDurationSeconds(recommendVideoMinDurationSeconds),
        formatDurationSeconds(recommendVideoMaxDurationSeconds)
    )
}

internal fun MainActivity.recommendVideoPlayCountSummary(): String = when {
    recommendVideoMinPlayCount <= 0 && recommendVideoMaxPlayCount <= 0 ->
        getString(R.string.recommend_video_play_count_range_empty)
    recommendVideoMaxPlayCount <= 0 -> getString(
        R.string.recommend_video_play_count_min_only,
        formatPlayCount(recommendVideoMinPlayCount)
    )
    recommendVideoMinPlayCount <= 0 -> getString(
        R.string.recommend_video_play_count_max_only,
        formatPlayCount(recommendVideoMaxPlayCount)
    )
    else -> getString(
        R.string.recommend_video_play_count_both,
        formatPlayCount(recommendVideoMinPlayCount),
        formatPlayCount(recommendVideoMaxPlayCount)
    )
}

internal fun MainActivity.recommendVideoPublishTimeSummary(): String {
    val rule = VideoPublishTimeRule.parse(recommendVideoPublishTimeRule)
    return when {
        !rule.isConfigured -> getString(R.string.recommend_video_publish_time_empty)
        !rule.isValid -> getString(R.string.recommend_video_publish_time_invalid_saved)
        else -> recommendVideoPublishTimeSummary(rule, now = null)
    }
}

/**
 * 规则的一句话描述。传入 [now] 时，相对时间点后面附上按此刻折算出的本地时间，
 * 面板预览用它把"3 个月前"落成具体时刻；设置行不传，避免显示一个会过期的时间。
 */
internal fun MainActivity.recommendVideoPublishTimeSummary(
    rule: VideoPublishTimeRule,
    now: Instant?
): String {
    val mode = rule.mode ?: return getString(R.string.recommend_video_publish_time_mode_off)
    val first = rule.first ?: return getString(R.string.recommend_video_publish_time_mode_off)
    val zone = ZoneId.systemDefault()
    val resolvedFormat = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")
    fun describe(point: PublishTimePoint, inRange: Boolean): String = when (point) {
        is PublishTimePoint.Absolute -> if (inRange) {
            point.date.toString()
        } else {
            getString(R.string.recommend_video_publish_time_date_point, point.date.toString())
        }
        is PublishTimePoint.Relative -> {
            val text = getString(
                when (point.unit) {
                    PublishTimeUnit.HOUR -> R.string.recommend_video_publish_time_ago_hour
                    PublishTimeUnit.DAY -> R.string.recommend_video_publish_time_ago_day
                    PublishTimeUnit.WEEK -> R.string.recommend_video_publish_time_ago_week
                    PublishTimeUnit.MONTH -> R.string.recommend_video_publish_time_ago_month
                    PublishTimeUnit.YEAR -> R.string.recommend_video_publish_time_ago_year
                },
                point.amount
            )
            now?.let { instant ->
                "$text (" + point.resolve(instant, zone).atZone(zone).format(resolvedFormat) + ")"
            } ?: text
        }
    }
    return when (mode) {
        PublishTimeMode.BEFORE ->
            getString(R.string.recommend_video_publish_time_summary_before, describe(first, false))
        PublishTimeMode.AFTER ->
            getString(R.string.recommend_video_publish_time_summary_after, describe(first, false))
        PublishTimeMode.BETWEEN, PublishTimeMode.OUTSIDE -> {
            val second = rule.second ?: return getString(R.string.recommend_video_publish_time_mode_off)
            getString(
                if (mode == PublishTimeMode.BETWEEN) {
                    R.string.recommend_video_publish_time_summary_between
                } else {
                    R.string.recommend_video_publish_time_summary_outside
                },
                describe(first, true),
                describe(second, true)
            )
        }
    }
}

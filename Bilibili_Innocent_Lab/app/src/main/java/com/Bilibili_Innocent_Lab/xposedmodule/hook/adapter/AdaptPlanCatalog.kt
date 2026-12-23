// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter

import com.Bilibili_Innocent_Lab.xposedmodule.hook.HookEntry
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.AdaptAssistGate.Attempt
import com.Bilibili_Innocent_Lab.xposedmodule.hook.config.HookConfigSource
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.FeaturePreferences as P

/** 「功能 → 定位家族 → 共享依赖 → 最晚安装时机」唯一映射；未登记家族一律常开（失效安全）。 */
internal object AdaptPlanCatalog {
    enum class Latest { INSTALL_CHAIN, RESIDENT_SCAN, RUNTIME_FLAG }

    sealed interface Signal {
        val keys: Set<String>
        fun active(config: HookConfigSource): Boolean
    }

    class Flag(val key: String, val defaultOn: Boolean = false) : Signal {
        override val keys = setOf(key)
        override fun active(config: HookConfigSource) = config.getBoolean(key, defaultOn)
    }

    class Text(val key: String) : Signal {
        override val keys = setOf(key)
        override fun active(config: HookConfigSource) = config.getString(key, "").isNotBlank()
    }

    class NonZero(val key: String, val off: Int = 0) : Signal {
        override val keys = setOf(key)
        override fun active(config: HookConfigSource) = config.getInt(key, off) != off
    }

    sealed interface Gate {
        data object Always : Gate
        class AnyOf(val signals: List<Signal>) : Gate {
            init { require(signals.isNotEmpty()) { "AnyOf 至少要有一个信号；无条件读取请用 Always" } }
        }
    }

    class Reader(
        val installer: String, val gate: Gate, val latest: Latest = Latest.INSTALL_CHAIN,
        val note: String = "", val refines: Set<String> = emptySet()
    ) {
        fun active(config: HookConfigSource): Boolean = when (gate) {
            Gate.Always -> true
            is Gate.AnyOf -> gate.signals.any { it.active(config) }
        }
        val keys: Set<String> get() = (gate as? Gate.AnyOf)?.signals?.flatMapTo(linkedSetOf()) { it.keys }.orEmpty()
    }

    class Spec(val family: PointFamily, val readers: List<Reader>, val dependsOn: Set<PointFamily> = emptySet(), val evidence: String) {
        val always: Boolean get() = readers.any { it.gate == Gate.Always }
    }

    private fun gated(installer: String, vararg signals: Signal, note: String = "", refines: Set<String> = emptySet()) =
        Reader(installer, Gate.AnyOf(signals.toList()), note = note, refines = refines)

    private fun resident(installer: String, note: String) = Reader(installer, Gate.Always, Latest.RESIDENT_SCAN, note)
    private fun flags(vararg keys: String) = keys.map(::Flag).toTypedArray()
    private fun singleFlag(family: PointFamily, installer: String, key: String, defaultOn: Boolean = false, note: String = "", refines: Set<String> = emptySet(), evidence: String) =
        Spec(family, listOf(gated(installer, Flag(key, defaultOn), note = note, refines = refines)), evidence = evidence)

    private val sharedRangeSignals = arrayOf<Signal>(
        NonZero(P.RECOMMEND_VIDEO_MIN_DURATION_SECONDS), NonZero(P.RECOMMEND_VIDEO_MAX_DURATION_SECONDS),
        NonZero(P.RECOMMEND_VIDEO_MIN_PLAY_COUNT), NonZero(P.RECOMMEND_VIDEO_MAX_PLAY_COUNT),
        Text(P.RECOMMEND_VIDEO_PUBLISH_TIME_RULE)
    )

    val specs: List<Spec> = listOf(
        Spec(PointFamily.COMMENT_LOW, listOf(
            Reader("free_copy.comment", Gate.Always, Latest.RUNTIME_FLAG, "评论自由复制常开"),
            gated("CommentTopologyFeatureInstaller.lowBindPoint", Flag(P.REPLY_TOPOLOGY_ENABLED))
        ), evidence = "HookEntry adaptResult.commentLow; CommentTopologyFeatureInstaller(lowBindPoint)"),
        Spec(PointFamily.COMMENT_HIGH, listOf(
            Reader("free_copy.comment", Gate.Always, Latest.RUNTIME_FLAG, "同 COMMENT_LOW；usableCache 要求 high 存在"),
            gated("CommentTopologyFeatureInstaller.highBindPoint", Flag(P.REPLY_TOPOLOGY_ENABLED))
        ), evidence = "HookEntry adaptResult.commentHigh; CommentTopologyFeatureInstaller(highBindPoint)"),
        Spec(PointFamily.MINE_ENTRY, listOf(resident("MineComponentFilterFeatureInstaller", "MINE_COMPONENTS 定位依赖")),
            evidence = "locateMineComponents(loader, mine)"),
        singleFlag(PointFamily.PAUSE, "PausedAdFeatureInstaller", HookEntry.PREF_ENABLED, defaultOn = true, evidence = "PausedAdFeatureInstaller(points = pause)"),
        singleFlag(PointFamily.BANNER, "HomeBannerFeatureInstaller", HookEntry.PREF_BANNER_ENABLED, defaultOn = true, evidence = "HomeBannerFeatureInstaller(point = banner)"),
        Spec(PointFamily.HOME_TOP_BAR, listOf(
            Reader("HomeTabFilterFeatureInstaller.centering", Gate.Always, Latest.RESIDENT_SCAN, "标签居中常读 baseOnViewCreated"),
            gated("HomeTopBarFeatureInstaller", Flag(P.HIDE_HOME_GAME_MENU), Flag(P.HIDE_HOME_SEARCH_DEFAULT_WORD)),
            resident("HostTopBarFxFeatureInstaller", "顶栏材质/光效无条件读取")
        ), evidence = "HomeTopTabCenteringHooks / HomeTopBarFeatureInstaller / HostTopBarFxFeatureInstaller"),
        singleFlag(PointFamily.MINE_VIP, "MineVipFeatureInstaller", P.HIDE_MINE_VIP, refines = setOf(P.KEEP_MINE_VIP_SPACE), evidence = "MineVipFeatureInstaller(point = mineVip)"),
        singleFlag(PointFamily.BLOCK_UPDATE, "BlockUpdateFeatureInstaller", P.BLOCK_APP_UPDATE, note = "与 BLOCK_UPDATE 同一开关", evidence = "BlockUpdateFeatureInstaller(point = blockUpdate)"),
        Spec(PointFamily.DYNAMIC_TABS, listOf(gated("DynamicTabsFeatureInstaller", *flags(P.HIDE_DYNAMIC_CITY_TAB, P.HIDE_DYNAMIC_SCHOOL_TAB, P.PREFER_DYNAMIC_VIDEO_TAB))),
            evidence = "DynamicTabsFeatureInstaller(point = dynamicTabs)"),
        singleFlag(PointFamily.FULL_NUMBERS, "FullNumberFeatureInstaller", P.SHOW_FULL_NUMBERS, evidence = "FullNumberFeatureInstaller(points = fullNumbers)"),
        singleFlag(PointFamily.PLAYER_PORTRAIT, "PlayerPortraitFeatureInstaller", P.HIDE_PLAYER_PORTRAIT_CONTROL, evidence = "PlayerPortraitFeatureInstaller(points = playerPortrait)"),
        singleFlag(PointFamily.PLAYER_INTERACTIVE_OVERLAYS, "PlayerInteractiveOverlayFeatureInstaller", P.HIDE_PLAYER_INTERACTIVE_OVERLAYS, evidence = "PlayerInteractiveOverlayFeatureInstaller(points = playerInteractiveOverlays)"),
        singleFlag(PointFamily.PGC_AUTO_ACTIVITY_POPUP, "PgcAutoActivityPopupFeatureInstaller", P.HIDE_PGC_AUTO_ACTIVITY_POPUP, evidence = "PgcAutoActivityPopupFeatureInstaller(points = pgcAutoActivityPopup)"),
        singleFlag(PointFamily.PLAYER_STATUS_BAR, "PlayerStatusBarFeatureInstaller", P.TRANSPARENT_PLAYER_STATUS_BAR, evidence = "PlayerStatusBarFeatureInstaller(points = playerStatusBar)"),
        Spec(PointFamily.HOME_RECOMMEND_FEED, listOf(
            gated("HomeVerticalDetailFeatureInstaller", Flag(P.HOME_VERTICAL_OPEN_DETAIL)),
            gated("HomeRecommendPurifyFeatureInstaller", *flags(
                P.REMOVE_HOME_RECOMMEND_ADS, P.REMOVE_HOME_RECOMMEND_CM_V2, P.REMOVE_HOME_RECOMMEND_PICTURES,
                P.REMOVE_HOME_RECOMMEND_GAME_PROMOTIONS, P.HOME_RECOMMEND_TITLE_FILTER_ENABLED, P.REMOVE_HOME_RECOMMEND_LIVE,
                P.REMOVE_HOME_RECOMMEND_PGC, P.REMOVE_HOME_RECOMMEND_COMIC, P.REMOVE_HOME_RECOMMEND_SPECIAL_CARDS,
                P.REMOVE_HOME_RECOMMEND_COURSES, P.REMOVE_HOME_RECOMMEND_VERTICAL, P.REMOVE_HOME_RECOMMEND_LARGE,
                P.HOME_RECOMMEND_SECTION_PICK_ENABLED, P.BLOCK_AI_DECLARED_VIDEOS, P.BLOCK_AI_DECLARED_VIDEOS_STRONG_MODE,
                P.VIDEO_SEMANTIC_FILTER_ENABLED
            ), Flag(HookEntry.PREF_BANNER_ENABLED, defaultOn = true), Text(P.HOME_RECOMMEND_BLOCKED_TIDS), Text(P.HOME_RECOMMEND_BLOCKED_AUTHORS),
                *sharedRangeSignals, note = "removeBanner 默认开", refines = setOf(P.HOME_RECOMMEND_TITLE_FILTER_KEYWORDS, P.VIDEO_SEMANTIC_FILTER_RULES)),
            gated("SectionPickFeatureInstaller", Flag(P.HOME_RECOMMEND_SECTION_PICK_ENABLED), note = "NativeFeedbackPanel 共用")
        ), evidence = "HomeVerticalDetail / HomeRecommendPurify / SectionPick"),
        Spec(PointFamily.VIDEO_RELATE, listOf(
            gated("VideoRelateFilterFeatureInstaller", *flags(
                P.VIDEO_RELATE_UGC_ONLY, P.REMOVE_RELATE_COMMERCIAL, P.REMOVE_RELATE_GAME, P.REMOVE_RELATE_LIVE, P.REMOVE_RELATE_COURSE,
                P.REMOVE_RELATE_SPECIAL, P.VIDEO_RELATE_MATCHING_ENHANCEMENT_ENABLED, P.VIDEO_RELATE_STRONG_MODE_ENABLED,
                P.VIDEO_RELATE_REASON_FILTER_ENABLED, P.HOME_RECOMMEND_SECTION_PICK_ENABLED, P.VIDEO_SEMANTIC_FILTER_ENABLED
            ), Text(P.VIDEO_RELATE_BLOCKED_AUTHORS), Text(P.VIDEO_RELATE_BLOCKED_TAGS), *sharedRangeSignals,
                refines = setOf(P.HOME_RECOMMEND_BLOCKED_TIDS, P.VIDEO_RELATE_REASON_FILTER_KEYWORDS, P.VIDEO_SEMANTIC_FILTER_RULES)),
            gated("SectionPickFeatureInstaller", Flag(P.HOME_RECOMMEND_SECTION_PICK_ENABLED), note = "relatedPoints = videoRelate")
        ), evidence = "VideoRelateFilterFeatureInstaller / SectionPickFeatureInstaller"),
        Spec(PointFamily.HOME_TABS, listOf(resident("HomeTabFilterFeatureInstaller", "扫描面常开")), evidence = "HomeTabFilterFeatureInstaller(points = homeTabs)"),
        Spec(PointFamily.HOME_COMPONENTS, listOf(resident("HomeComponentFilterFeatureInstaller", "扫描面常开")), evidence = "HomeComponentFilterFeatureInstaller(points = homeComponents)"),
        Spec(PointFamily.MINE_COMPONENTS, listOf(resident("MineComponentFilterFeatureInstaller", "scan/filter 常开")),
            dependsOn = setOf(PointFamily.MINE_ENTRY), evidence = "MineComponentFilterFeatureInstaller(points = mineComponents)"),
        Spec(PointFamily.MINE_ACCOUNT_MINE, listOf(resident("MineComponentFilterFeatureInstaller", "accountMine 常开")),
            evidence = "MineComponentFilterFeatureInstaller(accountMinePoints = mineAccountMine)"),
        Spec(PointFamily.STORY_FEED, listOf(gated("StoryPurifyFeatureInstaller", *flags(
            P.REMOVE_STORY_ADS, P.REMOVE_STORY_LIVE, P.REMOVE_STORY_GAMES, P.REMOVE_STORY_BANGUMI, P.REMOVE_STORY_COURSES,
            P.REMOVE_STORY_SHORT_DRAMA, P.REMOVE_STORY_SHOPPING, P.REMOVE_STORY_MOVIES, P.REMOVE_STORY_DOCUMENTARIES,
            P.REMOVE_STORY_TV, P.REMOVE_STORY_VARIETY, P.REMOVE_STORY_MUSIC
        ))), evidence = "StoryPurifyFeatureInstaller(points = storyFeed)"),
        Spec(PointFamily.BOTTOM_BAR, listOf(
            resident("BottomBarFeatureInstaller", "扫描面常开"),
            resident("HostBottomBarFxFeatureInstaller", "底栏材质/光效无条件读取")
        ), evidence = "BottomBarFeatureInstaller / HostBottomBarFxFeatureInstaller"),
        Spec(PointFamily.PLAYER_QUALITY, listOf(gated("PlayerQualityFeatureInstaller", NonZero(P.PLAYER_DEFAULT_QUALITY_QN), note = "非 0 取超集")),
            evidence = "PlayerQualityFeatureInstaller(points = playerQuality)"),
        singleFlag(PointFamily.TEENAGERS_MODE, "TeenagersModeFeatureInstaller", P.BLOCK_TEENAGERS_MODE_PROMPT, evidence = "TeenagersModeFeatureInstaller(points = teenagersMode)"),
        Spec(PointFamily.COMMENT_PURIFY, listOf(gated("CommentPurifyFeatureInstaller", *flags(
            P.REMOVE_COMMENT_SEARCH_LINKS, P.REMOVE_COMMENT_EMPTY_GUIDE, P.REMOVE_COMMENT_VOTE_WIDGETS,
            P.REMOVE_COMMENT_FOLLOW_BUTTONS, P.REMOVE_COMMENT_QOE, P.REMOVE_COMMENT_OPERATIONS, P.BLOCK_COMMENT_QUICK_REPLY
        ))), evidence = "CommentPurifyFeatureInstaller(points = commentPurify)"),
        Spec(PointFamily.COMMENT_FILTER, listOf(gated("CommentFilterFeatureInstaller", *flags(
            P.COMMENT_KEYWORD_FILTER_ENABLED, P.COMMENT_MIN_LEVEL_FILTER_ENABLED, P.REMOVE_AT_ONLY_COMMENTS,
            P.COMMENT_USER_FILTER_ENABLED, P.COMMENT_SEMANTIC_FILTER_ENABLED, P.COMMENT_FISH_FILTER_ENABLED,
            P.COMMENT_PROMO_FILTER_ENABLED
        ), refines = setOf(
            P.COMMENT_FILTER_KEYWORDS, P.COMMENT_MIN_LEVEL, P.COMMENT_USER_FILTER_RULES, P.COMMENT_SEMANTIC_FILTER_RULES,
            P.COMMENT_FISH_SENSITIVITY, P.COMMENT_FISH_NICKNAME_WORDS, P.COMMENT_FISH_TEXT_WORDS, P.COMMENT_FISH_WHITELIST,
            P.COMMENT_FISH_PROTECT_HIGH_LEVEL, P.COMMENT_FISH_STRONG_MODE, P.COMMENT_FISH_ENGINE_MODE, P.COMMENT_FISH_BUILT_IN_RULE
        ))), evidence = "CommentFilterFeatureInstaller(points = commentFilter)"),
        singleFlag(PointFamily.COMMENT_TOPOLOGY, "CommentTopologyFeatureInstaller", P.REPLY_TOPOLOGY_ENABLED, note = "与 COMMENT_TOPOLOGY 同一开关", evidence = "CommentTopologyFeatureInstaller(points = commentTopology)"),
        singleFlag(PointFamily.COMMENT_SECTION, "CommentSectionFeatureInstaller", P.HIDE_COMMENT_SECTION, evidence = "CommentSectionFeatureInstaller(points = commentSection)"),
        singleFlag(PointFamily.SPLASH_ADS, "SplashAdFeatureInstaller", P.PURIFY_SPLASH_ADS, evidence = "SplashAdFeatureInstaller(points = splashAds)")
    )

    private val byFamily: Map<PointFamily, Spec> = specs.associateBy(Spec::family)
    fun spec(family: PointFamily): Spec? = byFamily[family]
    val alwaysFamilies: Set<PointFamily> = closure(PointFamily.entries.filterTo(linkedSetOf()) { byFamily[it]?.always != false })

    internal fun closure(seed: Set<PointFamily>, specOf: (PointFamily) -> Spec? = ::spec): Set<PointFamily> {
        val result = linkedSetOf<PointFamily>()
        val pending = ArrayDeque(seed)
        while (pending.isNotEmpty()) {
            val f = pending.removeFirst()
            if (result.add(f)) specOf(f)?.dependsOn?.forEach(pending::add)
        }
        return result
    }
}

/** 从配置快照生成计划，并判断缓存覆盖范围是否满足计划。 */
internal object AdaptPlanner {
    fun build(config: HookConfigSource, specOf: (PointFamily) -> AdaptPlanCatalog.Spec? = AdaptPlanCatalog::spec): AdaptPlan {
        val requesters = linkedMapOf<PointFamily, MutableList<String>>()
        for (f in PointFamily.entries) {
            val s = specOf(f)
            if (s == null) { requesters.getOrPut(f, ::mutableListOf) += "unmapped(fail-open)"; continue }
            s.readers.filter { it.active(config) }.forEach { requesters.getOrPut(f, ::mutableListOf) += it.installer }
        }
        val required = AdaptPlanCatalog.closure(requesters.keys, specOf)
        required.filter { it !in requesters }.forEach { requesters[it] = mutableListOf("dependency") }
        val always = PointFamily.entries.filterTo(linkedSetOf()) { specOf(it)?.always != false }
        return AdaptPlan(config.revision, required, AdaptPlanCatalog.closure(always, specOf), requesters)
    }

    fun buildWithDemand(
        config: HookConfigSource, pluginFamilyRequests: Map<PointFamily, List<String>>,
        specOf: (PointFamily) -> AdaptPlanCatalog.Spec? = AdaptPlanCatalog::spec
    ): AdaptPlan = build(config, specOf).includingWithRequesters(pluginFamilyRequests)

    fun missing(coverage: AdaptCoverage?, plan: AdaptPlan): Set<PointFamily> =
        plan.required.filterTo(linkedSetOf()) { (coverage?.attempt(it) ?: Attempt.NOT_REQUESTED) == Attempt.NOT_REQUESTED }
}

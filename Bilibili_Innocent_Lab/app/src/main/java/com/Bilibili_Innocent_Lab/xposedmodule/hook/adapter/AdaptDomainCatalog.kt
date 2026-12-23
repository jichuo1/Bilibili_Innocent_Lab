// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter

import com.Bilibili_Innocent_Lab.xposedmodule.hook.StartupAdapterPlan
import com.Bilibili_Innocent_Lab.xposedmodule.hook.VersionAdapter
import com.Bilibili_Innocent_Lab.xposedmodule.hook.VersionAdapter.AdaptResult
import com.Bilibili_Innocent_Lab.xposedmodule.hook.VersionAdapter.BannerPoint
import com.Bilibili_Innocent_Lab.xposedmodule.hook.VersionAdapter.BottomBarPoints
import com.Bilibili_Innocent_Lab.xposedmodule.hook.VersionAdapter.CommentFilterPoints
import com.Bilibili_Innocent_Lab.xposedmodule.hook.VersionAdapter.CommentPurifyPoints
import com.Bilibili_Innocent_Lab.xposedmodule.hook.VersionAdapter.CommentSectionPoints
import com.Bilibili_Innocent_Lab.xposedmodule.hook.VersionAdapter.CommentTopologyPoints
import com.Bilibili_Innocent_Lab.xposedmodule.hook.VersionAdapter.DynamicTabsPoint
import com.Bilibili_Innocent_Lab.xposedmodule.hook.VersionAdapter.FullNumberPoints
import com.Bilibili_Innocent_Lab.xposedmodule.hook.VersionAdapter.HomeComponentPoints
import com.Bilibili_Innocent_Lab.xposedmodule.hook.VersionAdapter.HomeRecommendFeedPoints
import com.Bilibili_Innocent_Lab.xposedmodule.hook.VersionAdapter.HomeTabPoints
import com.Bilibili_Innocent_Lab.xposedmodule.hook.VersionAdapter.HomeTopBarPoints
import com.Bilibili_Innocent_Lab.xposedmodule.hook.VersionAdapter.HookPoint
import com.Bilibili_Innocent_Lab.xposedmodule.hook.VersionAdapter.MineAccountMinePoints
import com.Bilibili_Innocent_Lab.xposedmodule.hook.VersionAdapter.MineComponentPoints
import com.Bilibili_Innocent_Lab.xposedmodule.hook.VersionAdapter.MineEntryPoint
import com.Bilibili_Innocent_Lab.xposedmodule.hook.VersionAdapter.MineVipPoint
import com.Bilibili_Innocent_Lab.xposedmodule.hook.VersionAdapter.PausePoints
import com.Bilibili_Innocent_Lab.xposedmodule.hook.VersionAdapter.PgcAutoActivityPopupPoints
import com.Bilibili_Innocent_Lab.xposedmodule.hook.VersionAdapter.PlayerInteractiveOverlayPoints
import com.Bilibili_Innocent_Lab.xposedmodule.hook.VersionAdapter.PlayerPortraitPoints
import com.Bilibili_Innocent_Lab.xposedmodule.hook.VersionAdapter.PlayerQualityPoints
import com.Bilibili_Innocent_Lab.xposedmodule.hook.VersionAdapter.PlayerStatusBarPoints
import com.Bilibili_Innocent_Lab.xposedmodule.hook.VersionAdapter.SplashAdPoints
import com.Bilibili_Innocent_Lab.xposedmodule.hook.VersionAdapter.StoryFeedPoints
import com.Bilibili_Innocent_Lab.xposedmodule.hook.VersionAdapter.TeenagersModePoints
import com.Bilibili_Innocent_Lab.xposedmodule.hook.VersionAdapter.VideoRelatePoints
import com.Bilibili_Innocent_Lab.xposedmodule.hook.VersionAdapterContract
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.dex.DexAssistQuery
import org.json.JSONObject
import kotlin.reflect.KMutableProperty1
import kotlin.reflect.KProperty1

/** 适配缓存的功能域划分（与 [VersionAdapterContract.DOMAIN_RULE_VERSIONS] 一一对应）。 */
internal enum class AdaptDomain(val key: String) {
    UPDATE("update"), PLAYER_QUALITY("player_quality"), PLAYER_SPEED("player_speed"), PLAYER_UI("player_ui"),
    COMMENT("comment"), HOME_FEED("home_feed"), HOME_CHROME("home_chrome"), DETAIL_RELATE("detail_relate"),
    FOLLOW_PAGE("follow_page"), MINE("mine"), SPLASH("splash"), KMP_WIRE("kmp_wire"), PRIVACY_COMPAT("privacy_compat");

    companion object {
        private val byKey = entries.associateBy(AdaptDomain::key)
        fun fromKey(key: String): AdaptDomain? = byKey[key]
    }
}

/**
 * 29 个同步 [PointFamily] 的单一真值注册表：
 * 统一承载域归属、同步诊断 ID、JSON 编解码、缓存合并、失效域剥离、启动排除与点位存在性，杜绝跨文件多点漏改。
 */
internal object SyncFamilyRegistry {

    internal class Descriptor<T>(
        val family: PointFamily,
        val domain: AdaptDomain,
        val diagnosticIds: Set<String>,
        val read: KProperty1<AdaptResult, T>,
        val write: KMutableProperty1<AdaptResultDraft, T>,
        val emptyValue: T,
        val isPresent: (T) -> Boolean,
        val encode: (JSONObject, T) -> Unit,
        val decode: (JSONObject, AdaptResultDraft) -> Unit,
        val merge: (T, T) -> T,
        val startupFamily: StartupAdapterPlan.Family? = null
    ) {
        fun encodeInto(result: AdaptResult, out: JSONObject) = encode(out, read.get(result))
        fun mergeInto(live: AdaptResult, cached: AdaptResult, draft: AdaptResultDraft) = write.set(draft, merge(read.get(live), read.get(cached)))
        fun strip(draft: AdaptResultDraft) = write.set(draft, emptyValue)
        fun present(result: AdaptResult): Boolean = isPresent(read.get(result))
    }

    private fun <T : Any> nullable(
        family: PointFamily, domain: AdaptDomain, diags: Set<String>,
        read: KProperty1<AdaptResult, T?>, write: KMutableProperty1<AdaptResultDraft, T?>,
        toJson: (T) -> JSONObject, fromJson: (JSONObject) -> T,
        strictPresence: Boolean = false,
        merge: (T?, T?) -> T? = { l, c -> l ?: c },
        startup: StartupAdapterPlan.Family? = null
    ) = Descriptor<T?>(
        family, domain, diags, read, write, null, { it != null },
        encode = { o, v -> v?.let { o.put(family.key, toJson(it)) } },
        decode = { o, d ->
            val v = if (strictPresence) { if (o.has(family.key)) fromJson(o.getJSONObject(family.key)) else null }
            else o.optJSONObject(family.key)?.let(fromJson)
            write.set(d, v)
        },
        merge = merge, startupFamily = startup
    )

    val descriptors: List<Descriptor<*>> = listOf(
        nullable(PointFamily.COMMENT_LOW, AdaptDomain.COMMENT, setOf("comment.low"), AdaptResult::commentLow, AdaptResultDraft::commentLow, HookPoint::toJson, HookPoint::fromJson, strictPresence = true),
        nullable(PointFamily.COMMENT_HIGH, AdaptDomain.COMMENT, setOf("comment.high"), AdaptResult::commentHigh, AdaptResultDraft::commentHigh, HookPoint::toJson, HookPoint::fromJson, strictPresence = true),
        nullable(PointFamily.MINE_ENTRY, AdaptDomain.MINE, setOf("mine.entry"), AdaptResult::mineEntry, AdaptResultDraft::mineEntry, MineEntryPoint::toJson, MineEntryPoint::fromJson),
        Descriptor(
            PointFamily.PAUSE, AdaptDomain.PLAYER_UI, setOf("paused.request", "paused.panel", "paused.countdown"),
            AdaptResult::pause, AdaptResultDraft::pause, AdaptJsonCodec.EMPTY_PAUSE, isPresent = { !it.isEmpty() },
            encode = { o, v -> o.put(PointFamily.PAUSE.key, v.toJson()) },
            decode = { o, d -> d.pause = o.optJSONObject(PointFamily.PAUSE.key)?.let(PausePoints::fromJson) ?: AdaptJsonCodec.EMPTY_PAUSE },
            merge = { l, c -> PausePoints((l.requestMethods + c.requestMethods).distinct(), l.legacyCallback ?: c.legacyCallback, l.panelShow ?: c.panelShow, l.countdown ?: c.countdown, l.apiEntry ?: c.apiEntry) }
        ),
        nullable(PointFamily.BANNER, AdaptDomain.HOME_FEED, setOf("home.banner"), AdaptResult::banner, AdaptResultDraft::banner, BannerPoint::toJson, BannerPoint::fromJson),
        nullable(PointFamily.HOME_TOP_BAR, AdaptDomain.HOME_FEED, setOf("home.top_bar.game", "home.top_bar.game_compose", "home.top_bar.search"),
            AdaptResult::homeTopBar, AdaptResultDraft::homeTopBar, HomeTopBarPoints::toJson, HomeTopBarPoints::fromJson,
            merge = { l, c -> l?.copy(kotlinDefaultWords = l.kotlinDefaultWords ?: c?.kotlinDefaultWords) ?: c }),
        nullable(PointFamily.MINE_VIP, AdaptDomain.MINE, setOf("mine.vip"), AdaptResult::mineVip, AdaptResultDraft::mineVip, MineVipPoint::toJson, MineVipPoint::fromJson),
        nullable(PointFamily.BLOCK_UPDATE, AdaptDomain.UPDATE, setOf("update.block"), AdaptResult::blockUpdate, AdaptResultDraft::blockUpdate, HookPoint::toJson, HookPoint::fromJson),
        nullable(PointFamily.DYNAMIC_TABS, AdaptDomain.HOME_FEED, setOf("dynamic.tabs"), AdaptResult::dynamicTabs, AdaptResultDraft::dynamicTabs, DynamicTabsPoint::toJson, DynamicTabsPoint::fromJson, startup = StartupAdapterPlan.Family.DYNAMIC_TABS),
        nullable(PointFamily.FULL_NUMBERS, AdaptDomain.HOME_FEED, setOf("number.full"), AdaptResult::fullNumbers, AdaptResultDraft::fullNumbers, FullNumberPoints::toJson, FullNumberPoints::fromJson, startup = StartupAdapterPlan.Family.FULL_NUMBERS),
        nullable(PointFamily.PLAYER_PORTRAIT, AdaptDomain.PLAYER_UI, setOf("player.portrait"), AdaptResult::playerPortrait, AdaptResultDraft::playerPortrait, PlayerPortraitPoints::toJson, PlayerPortraitPoints::fromJson, startup = StartupAdapterPlan.Family.PLAYER_PORTRAIT),
        nullable(PointFamily.PLAYER_INTERACTIVE_OVERLAYS, AdaptDomain.PLAYER_UI, setOf("player.interactive_overlay"), AdaptResult::playerInteractiveOverlays, AdaptResultDraft::playerInteractiveOverlays, PlayerInteractiveOverlayPoints::toJson, PlayerInteractiveOverlayPoints::fromJson, startup = StartupAdapterPlan.Family.PLAYER_INTERACTIVE),
        nullable(PointFamily.PGC_AUTO_ACTIVITY_POPUP, AdaptDomain.PLAYER_UI, setOf("pgc.auto_activity_popup"), AdaptResult::pgcAutoActivityPopup, AdaptResultDraft::pgcAutoActivityPopup, PgcAutoActivityPopupPoints::toJson, PgcAutoActivityPopupPoints::fromJson, startup = StartupAdapterPlan.Family.PGC_POPUP),
        nullable(PointFamily.PLAYER_STATUS_BAR, AdaptDomain.PLAYER_UI, setOf("player.status_bar"), AdaptResult::playerStatusBar, AdaptResultDraft::playerStatusBar, PlayerStatusBarPoints::toJson, PlayerStatusBarPoints::fromJson, startup = StartupAdapterPlan.Family.PLAYER_STATUS_BAR),
        nullable(PointFamily.HOME_RECOMMEND_FEED, AdaptDomain.HOME_FEED, setOf("home.recommend_feed"), AdaptResult::homeRecommendFeed, AdaptResultDraft::homeRecommendFeed, HomeRecommendFeedPoints::toJson, HomeRecommendFeedPoints::fromJson),
        nullable(PointFamily.VIDEO_RELATE, AdaptDomain.DETAIL_RELATE, setOf("video.relate"), AdaptResult::videoRelate, AdaptResultDraft::videoRelate, VideoRelatePoints::toJson, VideoRelatePoints::fromJson, startup = StartupAdapterPlan.Family.VIDEO_RELATE),
        nullable(PointFamily.HOME_TABS, AdaptDomain.HOME_FEED, setOf("home.tabs"), AdaptResult::homeTabs, AdaptResultDraft::homeTabs, HomeTabPoints::toJson, HomeTabPoints::fromJson),
        nullable(PointFamily.HOME_COMPONENTS, AdaptDomain.HOME_FEED, setOf("home.components"), AdaptResult::homeComponents, AdaptResultDraft::homeComponents, HomeComponentPoints::toJson, HomeComponentPoints::fromJson),
        nullable(PointFamily.MINE_COMPONENTS, AdaptDomain.MINE, setOf("mine.components"), AdaptResult::mineComponents, AdaptResultDraft::mineComponents, MineComponentPoints::toJson, MineComponentPoints::fromJson),
        nullable(PointFamily.MINE_ACCOUNT_MINE, AdaptDomain.MINE, emptySet(), AdaptResult::mineAccountMine, AdaptResultDraft::mineAccountMine, MineAccountMinePoints::toJson, MineAccountMinePoints::fromJson),
        nullable(PointFamily.STORY_FEED, AdaptDomain.HOME_FEED, setOf("story.feed"), AdaptResult::storyFeed, AdaptResultDraft::storyFeed, StoryFeedPoints::toJson, StoryFeedPoints::fromJson),
        nullable(PointFamily.BOTTOM_BAR, AdaptDomain.HOME_CHROME, setOf("home.bottom_bar"), AdaptResult::bottomBar, AdaptResultDraft::bottomBar, BottomBarPoints::toJson, BottomBarPoints::fromJson),
        nullable(PointFamily.PLAYER_QUALITY, AdaptDomain.PLAYER_QUALITY, setOf("player.default_quality"), AdaptResult::playerQuality, AdaptResultDraft::playerQuality, PlayerQualityPoints::toJson, PlayerQualityPoints::fromJson,
            merge = AdaptResultMerger::mergePlayerQuality, startup = StartupAdapterPlan.Family.PLAYER_QUALITY),
        nullable(PointFamily.TEENAGERS_MODE, AdaptDomain.PRIVACY_COMPAT, setOf("teenagers.mode"), AdaptResult::teenagersMode, AdaptResultDraft::teenagersMode, TeenagersModePoints::toJson, TeenagersModePoints::fromJson, startup = StartupAdapterPlan.Family.TEENAGERS),
        nullable(PointFamily.COMMENT_PURIFY, AdaptDomain.COMMENT,
            setOf("comment.purify.search", "comment.purify.empty_page", "comment.purify.vote", "comment.purify.follow", "comment.purify.qoe", "comment.purify.operation", "comment.quick_reply"),
            AdaptResult::commentPurify, AdaptResultDraft::commentPurify, CommentPurifyPoints::toJson, CommentPurifyPoints::fromJson,
            merge = AdaptResultMerger::mergeCommentPurify, startup = StartupAdapterPlan.Family.COMMENT_PURIFY),
        nullable(PointFamily.COMMENT_FILTER, AdaptDomain.COMMENT, setOf("comment.filter"), AdaptResult::commentFilter, AdaptResultDraft::commentFilter, CommentFilterPoints::toJson, CommentFilterPoints::fromJson, startup = StartupAdapterPlan.Family.COMMENT_FILTER),
        nullable(PointFamily.COMMENT_TOPOLOGY, AdaptDomain.COMMENT, setOf("comment.topology"), AdaptResult::commentTopology, AdaptResultDraft::commentTopology, CommentTopologyPoints::toJson, CommentTopologyPoints::fromJson, startup = StartupAdapterPlan.Family.COMMENT_TOPOLOGY),
        nullable(PointFamily.COMMENT_SECTION, AdaptDomain.COMMENT, setOf("comment.section"), AdaptResult::commentSection, AdaptResultDraft::commentSection, CommentSectionPoints::toJson, CommentSectionPoints::fromJson, startup = StartupAdapterPlan.Family.COMMENT_SECTION),
        nullable(PointFamily.SPLASH_ADS, AdaptDomain.SPLASH, setOf("splash.ads"), AdaptResult::splashAds, AdaptResultDraft::splashAds, SplashAdPoints::toJson, SplashAdPoints::fromJson, startup = StartupAdapterPlan.Family.SPLASH)
    )

    private val byFamily: Map<PointFamily, Descriptor<*>> = descriptors.associateBy(Descriptor<*>::family)
    val startupFamilyMapping: Map<StartupAdapterPlan.Family, PointFamily> = descriptors.mapNotNull { d -> d.startupFamily?.let { it to d.family } }.toMap()

    fun hasPoint(result: AdaptResult, family: PointFamily): Boolean = byFamily.getValue(family).present(result)
    fun encodeAll(result: AdaptResult, out: JSONObject) { for (d in descriptors) d.encodeInto(result, out) }
    fun decodeAll(o: JSONObject, draft: AdaptResultDraft) { for (d in descriptors) d.decode(o, draft) }
    fun mergeAll(live: AdaptResult, cached: AdaptResult, draft: AdaptResultDraft) { for (d in descriptors) d.mergeInto(live, cached, draft) }
    fun stripDomains(stale: Set<AdaptDomain>, draft: AdaptResultDraft) { for (d in descriptors) if (d.domain in stale) d.strip(draft) }
    fun stripStartupExcluded(excluded: Set<String>, draft: AdaptResultDraft) { for (d in descriptors) if (d.startupFamily?.name in excluded) d.strip(draft) }
}

internal object AdaptDomainCatalog {

    val pointFamiliesByDomain: Map<AdaptDomain, Set<PointFamily>> = AdaptDomain.entries.associateWith { domain ->
        SyncFamilyRegistry.descriptors.filter { it.domain == domain }.mapTo(linkedSetOf()) { it.family }
    }

    val dexQueriesByDomain: Map<AdaptDomain, Set<DexAssistQuery>> by lazy(LazyThreadSafetyMode.PUBLICATION) {
        val grouped = AdaptDomain.entries.associateWith { linkedSetOf<DexAssistQuery>() }
        grouped.getValue(AdaptDomain.MINE) += DexAssistQuery.MINE_MODULE_MENU_BUILDER
        DexFeatureRegistry.adapters.forEach { a -> a.domainsByQuery.forEach { (q, d) -> grouped.getValue(d) += q } }
        grouped.mapValues { (_, s) -> s.toSet() }
    }

    val diagnosticIdsByDomain: Map<AdaptDomain, Set<String>> by lazy(LazyThreadSafetyMode.PUBLICATION) {
        val grouped = AdaptDomain.entries.associateWith { linkedSetOf<String>() }
        SyncFamilyRegistry.descriptors.forEach { d -> grouped.getValue(d.domain) += d.diagnosticIds }
        DexFeatureRegistry.adapters.forEach { a -> a.domainsByDiagnostic.forEach { (id, d) -> grouped.getValue(d) += id } }
        grouped.mapValues { (_, s) -> s.toSet() }
    }

    private val familyToDomain: Map<PointFamily, AdaptDomain> = SyncFamilyRegistry.descriptors.associate { it.family to it.domain }
    private val queryToDomain: Map<DexAssistQuery, AdaptDomain> by lazy(LazyThreadSafetyMode.PUBLICATION) {
        buildMap { dexQueriesByDomain.forEach { (d, qs) -> qs.forEach { put(it, d) } } }
    }

    fun domainOf(family: PointFamily): AdaptDomain = familyToDomain.getValue(family)
    fun domainOf(query: DexAssistQuery): AdaptDomain = queryToDomain.getValue(query)

    fun staleDomains(
        cachedVersions: Map<String, Int>,
        expectedVersions: Map<String, Int> = VersionAdapterContract.DOMAIN_RULE_VERSIONS
    ): Set<AdaptDomain> = AdaptDomain.entries.filterTo(linkedSetOf()) { (cachedVersions[it.key] ?: 0) != (expectedVersions[it.key] ?: 0) }

    fun stripDomains(result: AdaptResult, stale: Set<AdaptDomain>): AdaptResult {
        if (stale.isEmpty()) return result
        val staleFamilies = stale.flatMapTo(linkedSetOf()) { pointFamiliesByDomain.getValue(it) }
        val staleDiagIds = stale.flatMapTo(linkedSetOf()) { diagnosticIdsByDomain.getValue(it) }
        val draft = AdaptResultDraft.from(result)
        SyncFamilyRegistry.stripDomains(stale, draft)
        DexFeatureRegistry.stripDomains(stale, draft)
        draft.diagnostics = result.diagnostics.filterNot { it.id in staleDiagIds }
        draft.coverage = result.coverage?.without(staleFamilies)
        draft.domainRuleVersions = result.domainRuleVersions - stale.mapTo(linkedSetOf()) { it.key }
        return draft.build()
    }
}

internal fun VersionAdapter.AdaptResult.withoutDomains(stale: Set<AdaptDomain>): VersionAdapter.AdaptResult =
    AdaptDomainCatalog.stripDomains(this, stale)

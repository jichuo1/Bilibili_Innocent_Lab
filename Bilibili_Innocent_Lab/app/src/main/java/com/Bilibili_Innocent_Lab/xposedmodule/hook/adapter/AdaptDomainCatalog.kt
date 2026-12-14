package com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter

import com.Bilibili_Innocent_Lab.xposedmodule.hook.VersionAdapter
import com.Bilibili_Innocent_Lab.xposedmodule.hook.VersionAdapterContract
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.dex.DexAssistQuery

/**
 * 适配缓存的功能域划分（与 [VersionAdapterContract.DOMAIN_RULE_VERSIONS] 一一对应）。
 *
 * 13 个域的 DEX 查询与诊断集合均直接从 [DexFeatureRegistry] 派生，消除跨文件重复登记与漂移。
 */
internal enum class AdaptDomain(val key: String) {
    UPDATE("update"),
    PLAYER_QUALITY("player_quality"),
    PLAYER_SPEED("player_speed"),
    PLAYER_UI("player_ui"),
    COMMENT("comment"),
    HOME_FEED("home_feed"),
    HOME_CHROME("home_chrome"),
    DETAIL_RELATE("detail_relate"),
    FOLLOW_PAGE("follow_page"),
    MINE("mine"),
    SPLASH("splash"),
    KMP_WIRE("kmp_wire"),
    PRIVACY_COMPAT("privacy_compat");

    companion object {
        private val byKey = entries.associateBy(AdaptDomain::key)
        fun fromKey(key: String): AdaptDomain? = byKey[key]
    }
}

internal object AdaptDomainCatalog {

    val pointFamiliesByDomain: Map<AdaptDomain, Set<PointFamily>> = mapOf(
        AdaptDomain.UPDATE to setOf(PointFamily.BLOCK_UPDATE),
        AdaptDomain.PLAYER_QUALITY to setOf(PointFamily.PLAYER_QUALITY),
        AdaptDomain.PLAYER_SPEED to emptySet(),
        AdaptDomain.PLAYER_UI to setOf(
            PointFamily.PAUSE,
            PointFamily.PLAYER_PORTRAIT,
            PointFamily.PLAYER_INTERACTIVE_OVERLAYS,
            PointFamily.PGC_AUTO_ACTIVITY_POPUP,
            PointFamily.PLAYER_STATUS_BAR
        ),
        AdaptDomain.COMMENT to setOf(
            PointFamily.COMMENT_LOW,
            PointFamily.COMMENT_HIGH,
            PointFamily.COMMENT_PURIFY,
            PointFamily.COMMENT_FILTER,
            PointFamily.COMMENT_TOPOLOGY,
            PointFamily.COMMENT_SECTION
        ),
        AdaptDomain.HOME_FEED to setOf(
            PointFamily.BANNER,
            PointFamily.HOME_TOP_BAR,
            PointFamily.HOME_RECOMMEND_FEED,
            PointFamily.HOME_TABS,
            PointFamily.HOME_COMPONENTS,
            PointFamily.STORY_FEED,
            PointFamily.DYNAMIC_TABS,
            PointFamily.FULL_NUMBERS
        ),
        AdaptDomain.HOME_CHROME to setOf(PointFamily.BOTTOM_BAR),
        AdaptDomain.DETAIL_RELATE to setOf(PointFamily.VIDEO_RELATE),
        AdaptDomain.FOLLOW_PAGE to emptySet(),
        AdaptDomain.MINE to setOf(
            PointFamily.MINE_ENTRY,
            PointFamily.MINE_VIP,
            PointFamily.MINE_COMPONENTS,
            PointFamily.MINE_ACCOUNT_MINE
        ),
        AdaptDomain.SPLASH to setOf(PointFamily.SPLASH_ADS),
        AdaptDomain.KMP_WIRE to emptySet(),
        AdaptDomain.PRIVACY_COMPAT to setOf(PointFamily.TEENAGERS_MODE)
    )

    private val syncDiagnosticIdsByDomain: Map<AdaptDomain, Set<String>> = mapOf(
        AdaptDomain.UPDATE to setOf("update.block"),
        AdaptDomain.PLAYER_QUALITY to setOf("player.default_quality"),
        AdaptDomain.PLAYER_UI to setOf(
            "paused.request", "paused.panel", "paused.countdown",
            "player.portrait", "player.interactive_overlay", "pgc.auto_activity_popup", "player.status_bar"
        ),
        AdaptDomain.COMMENT to setOf(
            "comment.low", "comment.high",
            "comment.purify.search", "comment.purify.empty_page", "comment.purify.vote",
            "comment.purify.follow", "comment.purify.qoe", "comment.purify.operation",
            "comment.quick_reply", "comment.filter", "comment.topology", "comment.section"
        ),
        AdaptDomain.HOME_FEED to setOf(
            "home.banner", "home.top_bar.game", "home.top_bar.game_compose", "home.top_bar.search",
            "home.recommend_feed", "home.tabs", "home.components", "story.feed", "dynamic.tabs", "number.full"
        ),
        AdaptDomain.HOME_CHROME to setOf("home.bottom_bar"),
        AdaptDomain.DETAIL_RELATE to setOf("video.relate"),
        AdaptDomain.MINE to setOf("mine.entry", "mine.vip", "mine.components"),
        AdaptDomain.SPLASH to setOf("splash.ads"),
        AdaptDomain.PRIVACY_COMPAT to setOf("teenagers.mode")
    )

    val dexQueriesByDomain: Map<AdaptDomain, Set<DexAssistQuery>> by lazy(LazyThreadSafetyMode.PUBLICATION) {
        val grouped = AdaptDomain.entries.associateWith { linkedSetOf<DexAssistQuery>() }
        grouped.getValue(AdaptDomain.MINE) += DexAssistQuery.MINE_MODULE_MENU_BUILDER
        DexFeatureRegistry.adapters.forEach { adapter ->
            adapter.domainsByQuery.forEach { (query, domain) ->
                grouped.getValue(domain) += query
            }
        }
        grouped.mapValues { (_, set) -> set.toSet() }
    }

    val diagnosticIdsByDomain: Map<AdaptDomain, Set<String>> by lazy(LazyThreadSafetyMode.PUBLICATION) {
        val grouped = AdaptDomain.entries.associateWith { domain ->
            linkedSetOf<String>().apply { addAll(syncDiagnosticIdsByDomain[domain].orEmpty()) }
        }
        DexFeatureRegistry.adapters.forEach { adapter ->
            adapter.domainsByDiagnostic.forEach { (diagId, domain) ->
                grouped.getValue(domain) += diagId
            }
        }
        grouped.mapValues { (_, set) -> set.toSet() }
    }

    private val familyToDomain: Map<PointFamily, AdaptDomain> = buildMap {
        pointFamiliesByDomain.forEach { (domain, families) ->
            families.forEach { put(it, domain) }
        }
    }

    private val queryToDomain: Map<DexAssistQuery, AdaptDomain> by lazy(LazyThreadSafetyMode.PUBLICATION) {
        buildMap {
            dexQueriesByDomain.forEach { (domain, queries) ->
                queries.forEach { put(it, domain) }
            }
        }
    }

    fun domainOf(family: PointFamily): AdaptDomain = familyToDomain.getValue(family)

    fun domainOf(query: DexAssistQuery): AdaptDomain = queryToDomain.getValue(query)

    fun staleDomains(
        cachedVersions: Map<String, Int>,
        expectedVersions: Map<String, Int> = VersionAdapterContract.DOMAIN_RULE_VERSIONS
    ): Set<AdaptDomain> = AdaptDomain.entries.filterTo(linkedSetOf()) { domain ->
        (cachedVersions[domain.key] ?: 0) != (expectedVersions[domain.key] ?: 0)
    }

    fun stripDomains(
        result: VersionAdapter.AdaptResult,
        stale: Set<AdaptDomain>
    ): VersionAdapter.AdaptResult {
        if (stale.isEmpty()) return result
        val staleFamilies = stale.flatMapTo(linkedSetOf()) { pointFamiliesByDomain.getValue(it) }
        val staleDiagIds = stale.flatMapTo(linkedSetOf()) { diagnosticIdsByDomain.getValue(it) }
        val staleKeys = stale.mapTo(linkedSetOf()) { it.key }
        val draft = AdaptResultDraft.from(result)
        if (AdaptDomain.UPDATE in stale) draft.blockUpdate = null
        if (AdaptDomain.PLAYER_QUALITY in stale) draft.playerQuality = null
        if (AdaptDomain.PLAYER_UI in stale) {
            draft.pause = AdaptJsonCodec.EMPTY_PAUSE
            draft.playerPortrait = null
            draft.playerInteractiveOverlays = null
            draft.pgcAutoActivityPopup = null
            draft.playerStatusBar = null
        }
        if (AdaptDomain.COMMENT in stale) {
            draft.commentLow = null
            draft.commentHigh = null
            draft.commentPurify = null
            draft.commentFilter = null
            draft.commentTopology = null
            draft.commentSection = null
        }
        if (AdaptDomain.HOME_FEED in stale) {
            draft.banner = null
            draft.homeTopBar = null
            draft.dynamicTabs = null
            draft.fullNumbers = null
            draft.homeRecommendFeed = null
            draft.homeTabs = null
            draft.homeComponents = null
            draft.storyFeed = null
        }
        if (AdaptDomain.HOME_CHROME in stale) draft.bottomBar = null
        if (AdaptDomain.DETAIL_RELATE in stale) draft.videoRelate = null
        if (AdaptDomain.MINE in stale) {
            draft.mineEntry = null
            draft.mineVip = null
            draft.mineComponents = null
            draft.mineAccountMine = null
        }
        if (AdaptDomain.SPLASH in stale) draft.splashAds = null
        if (AdaptDomain.PRIVACY_COMPAT in stale) draft.teenagersMode = null
        DexFeatureRegistry.stripDomains(stale, draft)
        draft.diagnostics = result.diagnostics.filterNot { it.id in staleDiagIds }
        draft.coverage = result.coverage?.without(staleFamilies)
        draft.domainRuleVersions = result.domainRuleVersions - staleKeys
        return draft.build()
    }
}

internal fun VersionAdapter.AdaptResult.withoutDomains(
    stale: Set<AdaptDomain>
): VersionAdapter.AdaptResult = AdaptDomainCatalog.stripDomains(this, stale)

package com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter

import com.Bilibili_Innocent_Lab.xposedmodule.hook.VersionAdapter.AdaptDiagnostic
import com.Bilibili_Innocent_Lab.xposedmodule.hook.VersionAdapter.AdaptResult
import com.Bilibili_Innocent_Lab.xposedmodule.hook.VersionAdapter.AdaptState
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
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.AdaptJsonCodec.putObjs
import org.json.JSONObject

/**
 * [AdaptResult] JSON 编解码器。
 *
 * 严格保持 68 个 JSON 缓存键、`SCHEMA_VERSION = 62` 与 `AdaptResultValidator` 结构校验口径；
 * 全部 30 个独立 DEX 字段的编解码统一由 [DexFeatureRegistry] 驱动，避免编解码与校验规则漂移，
 * 且全程不触发 `VersionAdapter.<clinit>`。
 */
internal object AdaptResultCodec {

    internal fun toJson(result: AdaptResult): JSONObject = JSONObject().apply {
        check(result.startupExcluded.isEmpty() && result.diagnostics.none { it.state == AdaptState.NOT_REQUESTED }) {
            "Partial startup adaptation cannot be persisted"
        }
        put("sv", VersionAdapterContract.SCHEMA_VERSION)
        put("v", result.biliVersionCode)
        put("ts", result.ts)
        result.commentLow?.let { put("low", it.toJson()) }
        result.commentHigh?.let { put("high", it.toJson()) }
        result.mineEntry?.let { put("mine", it.toJson()) }
        put("pause", result.pause.toJson())
        result.banner?.let { put("banner", it.toJson()) }
        result.homeTopBar?.let { put("home_top", it.toJson()) }
        result.mineVip?.let { put("mine_vip", it.toJson()) }
        result.blockUpdate?.let { put("block_update", it.toJson()) }
        result.dynamicTabs?.let { put("dynamic_tabs", it.toJson()) }
        result.fullNumbers?.let { put("full_numbers", it.toJson()) }
        result.playerPortrait?.let { put("player_portrait", it.toJson()) }
        result.playerInteractiveOverlays?.let { put("player_interactive_overlays", it.toJson()) }
        result.pgcAutoActivityPopup?.let { put("pgc_auto_activity_popup", it.toJson()) }
        result.playerStatusBar?.let { put("player_status_bar", it.toJson()) }
        result.homeRecommendFeed?.let { put("home_recommend_feed", it.toJson()) }
        result.videoRelate?.let { put("video_relate", it.toJson()) }
        result.homeTabs?.let { put("home_tabs", it.toJson()) }
        result.homeComponents?.let { put("home_components", it.toJson()) }
        result.mineComponents?.let { put("mine_components", it.toJson()) }
        result.mineAccountMine?.let { put("mine_account_mine", it.toJson()) }
        result.storyFeed?.let { put("story_feed", it.toJson()) }
        result.bottomBar?.let { put("bottom_bar", it.toJson()) }
        result.playerQuality?.let { put("player_quality", it.toJson()) }
        result.teenagersMode?.let { put("teenagers_mode", it.toJson()) }
        result.commentPurify?.let { put("comment_purify", it.toJson()) }
        result.commentFilter?.let { put("comment_filter", it.toJson()) }
        result.commentTopology?.let { put("comment_topology", it.toJson()) }
        result.commentSection?.let { put("comment_section", it.toJson()) }
        result.splashAds?.let { put("splash_ads", it.toJson()) }
        DexFeatureRegistry.encodeAll(result, this)
        result.coverage?.let { put("cov", it.toJson()) }
        if (result.domainRuleVersions.isNotEmpty()) {
            put("drv", JSONObject().apply {
                result.domainRuleVersions.toSortedMap().forEach { (k, v) -> put(k, v) }
            })
        }
        put("fp", result.hostFingerprint)
        put("protocol_fp", result.protocolFingerprint)
        put("dex_fp", result.dexSourceFingerprint)
        putObjs("diag", result.diagnostics, AdaptDiagnostic::toJson)
    }

    internal fun fromJson(o: JSONObject): AdaptResult? {
        if (o.optInt("sv", 0) != VersionAdapterContract.SCHEMA_VERSION) return null
        val diagnosticsArray = o.optJSONArray("diag") ?: return null
        val diagnostics = (0 until diagnosticsArray.length()).map { index ->
            AdaptDiagnostic.fromJson(diagnosticsArray.getJSONObject(index)) ?: return null
        }
        val domainRuleVersions = decodeDomainRuleVersions(o) ?: return null
        val draft = AdaptResultDraft(
            biliVersionCode = o.getInt("v"),
            ts = o.optLong("ts", 0L),
            commentLow = if (o.has("low")) HookPoint.fromJson(o.getJSONObject("low")) else null,
            commentHigh = if (o.has("high")) HookPoint.fromJson(o.getJSONObject("high")) else null,
            mineEntry = o.optJSONObject("mine")?.let(MineEntryPoint::fromJson),
            pause = o.optJSONObject("pause")?.let(PausePoints::fromJson) ?: AdaptJsonCodec.EMPTY_PAUSE,
            banner = o.optJSONObject("banner")?.let(BannerPoint::fromJson),
            homeTopBar = o.optJSONObject("home_top")?.let(HomeTopBarPoints::fromJson),
            mineVip = o.optJSONObject("mine_vip")?.let(MineVipPoint::fromJson),
            blockUpdate = o.optJSONObject("block_update")?.let(HookPoint::fromJson),
            dynamicTabs = o.optJSONObject("dynamic_tabs")?.let(DynamicTabsPoint::fromJson),
            fullNumbers = o.optJSONObject("full_numbers")?.let(FullNumberPoints::fromJson),
            playerPortrait = o.optJSONObject("player_portrait")?.let(PlayerPortraitPoints::fromJson),
            playerInteractiveOverlays = o.optJSONObject("player_interactive_overlays")?.let(PlayerInteractiveOverlayPoints::fromJson),
            pgcAutoActivityPopup = o.optJSONObject("pgc_auto_activity_popup")?.let(PgcAutoActivityPopupPoints::fromJson),
            playerStatusBar = o.optJSONObject("player_status_bar")?.let(PlayerStatusBarPoints::fromJson),
            homeRecommendFeed = o.optJSONObject("home_recommend_feed")?.let(HomeRecommendFeedPoints::fromJson),
            videoRelate = o.optJSONObject("video_relate")?.let(VideoRelatePoints::fromJson),
            homeTabs = o.optJSONObject("home_tabs")?.let(HomeTabPoints::fromJson),
            homeComponents = o.optJSONObject("home_components")?.let(HomeComponentPoints::fromJson),
            mineComponents = o.optJSONObject("mine_components")?.let(MineComponentPoints::fromJson),
            mineAccountMine = o.optJSONObject("mine_account_mine")?.let(MineAccountMinePoints::fromJson),
            storyFeed = o.optJSONObject("story_feed")?.let(StoryFeedPoints::fromJson),
            bottomBar = o.optJSONObject("bottom_bar")?.let(BottomBarPoints::fromJson),
            playerQuality = o.optJSONObject("player_quality")?.let(PlayerQualityPoints::fromJson),
            teenagersMode = o.optJSONObject("teenagers_mode")?.let(TeenagersModePoints::fromJson),
            commentPurify = o.optJSONObject("comment_purify")?.let(CommentPurifyPoints::fromJson),
            commentFilter = o.optJSONObject("comment_filter")?.let(CommentFilterPoints::fromJson),
            commentTopology = o.optJSONObject("comment_topology")?.let(CommentTopologyPoints::fromJson),
            commentSection = o.optJSONObject("comment_section")?.let(CommentSectionPoints::fromJson),
            splashAds = o.optJSONObject("splash_ads")?.let(SplashAdPoints::fromJson),
            hostFingerprint = o.optString("fp"),
            protocolFingerprint = o.optString("protocol_fp"),
            diagnostics = diagnostics,
            dexSourceFingerprint = o.getString("dex_fp"),
            coverage = o.optJSONObject("cov")?.let(AdaptCoverage::fromJson),
            domainRuleVersions = domainRuleVersions
        )
        if (!DexFeatureRegistry.decodeAll(o, draft)) return null
        return draft.build().takeIf(AdaptResultValidator::isStructurallyValid)
    }

    private fun decodeDomainRuleVersions(o: JSONObject): Map<String, Int>? {
        if (!o.has("drv")) return emptyMap()
        if (o.isNull("drv")) return null
        val drvObj = o.optJSONObject("drv") ?: return null
        val parsed = linkedMapOf<String, Int>()
        val keys = drvObj.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            if (key !in VersionAdapterContract.DOMAIN_RULE_VERSIONS) continue
            val version = when (val raw = drvObj.get(key)) {
                is Int -> raw
                is Long -> if (raw in 0L..Int.MAX_VALUE.toLong()) raw.toInt() else return null
                else -> return null
            }
            if (version < 0) return null
            parsed[key] = version
        }
        return parsed
    }
}

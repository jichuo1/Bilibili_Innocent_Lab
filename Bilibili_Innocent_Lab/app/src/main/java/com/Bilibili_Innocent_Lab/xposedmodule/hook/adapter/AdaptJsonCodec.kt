// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter

import com.Bilibili_Innocent_Lab.xposedmodule.hook.VersionAdapter.AdaptDiagnostic
import com.Bilibili_Innocent_Lab.xposedmodule.hook.VersionAdapter.AdaptResult
import com.Bilibili_Innocent_Lab.xposedmodule.hook.VersionAdapter.BannerPoint
import com.Bilibili_Innocent_Lab.xposedmodule.hook.VersionAdapter.BottomBarPoints
import com.Bilibili_Innocent_Lab.xposedmodule.hook.VersionAdapter.CommentComposeMenuPoints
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
import com.Bilibili_Innocent_Lab.xposedmodule.hook.hostui.chrome.HomeChromeSemanticsPoint
import org.json.JSONArray
import org.json.JSONObject

/** 适配缓存 JSON 编解码工具与 [AdaptResultDraft] 统一构造草稿（不触碰 `VersionAdapter.<clinit>`）。 */
internal object AdaptJsonCodec {

    val EMPTY_PAUSE = PausePoints(emptyList(), null, null, null)

    inline fun <T> JSONObject.putObjs(key: String, list: List<T>, encode: (T) -> JSONObject) {
        put(key, JSONArray().apply { list.forEach { put(encode(it)) } })
    }
    fun JSONObject.putHook(key: String, point: HookPoint?) { point?.let { put(key, it.toJson()) } }
    fun JSONObject.putHooks(key: String, list: List<HookPoint>) = putObjs(key, list, HookPoint::toJson)
    fun JSONObject.putNonEmptyHooks(key: String, list: List<HookPoint>) { if (list.isNotEmpty()) putHooks(key, list) }
    fun JSONObject.putStr(key: String, value: String?) { value?.let { put(key, it) } }

    fun JSONObject.reqHook(key: String): HookPoint = HookPoint.fromJson(getJSONObject(key))
    fun JSONObject.optHook(key: String): HookPoint? = optJSONObject(key)?.let(HookPoint::fromJson)
    inline fun <T> JSONObject.reqObjs(key: String, decode: (JSONObject) -> T): List<T> = getJSONArray(key).let { a -> List(a.length()) { decode(a.getJSONObject(it)) } }
    inline fun <T> JSONObject.optObjs(key: String, decode: (JSONObject) -> T): List<T> = (optJSONArray(key) ?: return emptyList()).let { a -> List(a.length()) { decode(a.getJSONObject(it)) } }
    inline fun <T : Any> JSONObject.optObjsNotNull(key: String, decode: (JSONObject) -> T?): List<T> = (optJSONArray(key) ?: return emptyList()).let { a -> (0 until a.length()).mapNotNull { decode(a.getJSONObject(it)) } }
    fun JSONObject.reqHooks(key: String): List<HookPoint> = reqObjs(key, HookPoint::fromJson)
    fun JSONObject.optHooks(key: String): List<HookPoint> = optObjs(key, HookPoint::fromJson)
    fun JSONObject.reqStrs(key: String): List<String> = getJSONArray(key).let { a -> List(a.length()) { a.getString(it) } }
    fun JSONObject.optStrs(key: String): List<String> = (optJSONArray(key) ?: return emptyList()).let { a -> List(a.length()) { a.getString(it) } }
    fun JSONObject.optNonBlank(key: String): String? = optString(key).takeIf { it.isNotBlank() }
    fun JSONObject.optNonEmpty(key: String): String? = optString(key).takeIf { it.isNotEmpty() }
    fun JSONObject.strictStringOrNull(key: String): String? = if (isNull(key)) null else opt(key) as? String

    inline fun <T> JSONObject.decodeStrictObj(key: String, parse: (JSONObject) -> T?, assign: (T) -> Unit): Boolean {
        if (!has(key)) return true
        if (isNull(key)) return false
        val parsed = optJSONObject(key)?.let(parse) ?: return false
        assign(parsed)
        return true
    }

    inline fun JSONObject.decodeStrictStr(key: String, allow: (String) -> Boolean, assign: (String) -> Unit): Boolean {
        if (!has(key)) return true
        val raw = strictStringOrNull(key)?.takeIf(allow) ?: return false
        assign(raw)
        return true
    }

    inline fun JSONObject.decodeStrictHook(key: String, valid: (HookPoint) -> Boolean, assign: (HookPoint) -> Unit): Boolean =
        decodeStrictObj(key, { raw -> HookPoint.fromJson(raw).takeIf(valid) }, assign)
}

/** [AdaptResult] 的内部可变装配草稿：收束全量 68 字段的唯一构造点。 */
internal class AdaptResultDraft(
    var biliVersionCode: Int = 0, var ts: Long = 0L,
    var commentLow: HookPoint? = null, var commentHigh: HookPoint? = null,
    var mineEntry: MineEntryPoint? = null, var pause: PausePoints = AdaptJsonCodec.EMPTY_PAUSE,
    var banner: BannerPoint? = null, var homeTopBar: HomeTopBarPoints? = null,
    var mineVip: MineVipPoint? = null, var blockUpdate: HookPoint? = null,
    var dynamicTabs: DynamicTabsPoint? = null, var fullNumbers: FullNumberPoints? = null,
    var playerPortrait: PlayerPortraitPoints? = null, var playerInteractiveOverlays: PlayerInteractiveOverlayPoints? = null,
    var pgcAutoActivityPopup: PgcAutoActivityPopupPoints? = null, var playerStatusBar: PlayerStatusBarPoints? = null,
    var homeRecommendFeed: HomeRecommendFeedPoints? = null, var videoRelate: VideoRelatePoints? = null,
    var homeTabs: HomeTabPoints? = null, var homeComponents: HomeComponentPoints? = null,
    var mineComponents: MineComponentPoints? = null, var mineAccountMine: MineAccountMinePoints? = null,
    var storyFeed: StoryFeedPoints? = null, var bottomBar: BottomBarPoints? = null,
    var playerQuality: PlayerQualityPoints? = null, var teenagersMode: TeenagersModePoints? = null,
    var commentPurify: CommentPurifyPoints? = null, var commentFilter: CommentFilterPoints? = null,
    var commentTopology: CommentTopologyPoints? = null, var commentSection: CommentSectionPoints? = null,
    var splashAds: SplashAdPoints? = null,
    var hostFingerprint: String = "", var protocolFingerprint: String = "",
    var diagnostics: List<AdaptDiagnostic> = emptyList(), var dexSourceFingerprint: String = AdaptCacheStore.DEX_SOURCE_UNAVAILABLE,
    var sponsorPlayer: SponsorPlayerClasses? = null, var playerSpeedSession: PlayerSpeedSessionClasses? = null,
    var playerSpeedCalculator: LongPressCalculatorPoint? = null, var weChatShare: WeChatShareClasses? = null,
    var commentClassicStyle: CommentClassicStylePoints? = null, var playerPopupPromotion: PlayerPopupPromotionPoints? = null,
    var brandSplashDecoder: HookPoint? = null, var followFeedStyle: FollowFeedPoints? = null,
    var startupExcluded: Set<String> = emptySet(), var playerSpeedMenu: PlayerSpeedMenuPoints? = null,
    var pageBoundaries: PageBoundaryPoints? = null, var homeChrome: Map<String, HookPoint> = emptyMap(),
    var homeChromeSemantics: HomeChromeSemanticsPoint? = null, var systemEnvironment: SystemEnvironmentPoints? = null,
    var commentComposeMenu: CommentComposeMenuPoints? = null, var kmpGrpcWireEngine: HookPoint? = null,
    var brandSplashKntrDraw: String? = null, var brandSplashKntrExit: String? = null,
    var brandSplashKntrPage: HookPoint? = null, var cloudKeyFreezeContract: String? = null,
    var privacyIgnetHttp: HookPoint? = null, var privacyKNeuron: String? = null,
    var guestPlayerCore: String? = null, var detailSpecialTagMapper: HookPoint? = null,
    var aiPlaylistDirector: String? = null, var followUpRecommendBodies: Map<String, String> = emptyMap(),
    var detailRelateGameComponent: String? = null, var commentReplyButtonOwners: Map<String, String> = emptyMap(),
    var homeRecommendEarlyLoadListener: String? = null, var legacyStoryDanmakuBind: HookPoint? = null,
    var playerSpeedTheseus2LongPress: Theseus2LongPressPoint? = null, var commentKmpDislikeHttp: HookPoint? = null,
    var coverage: AdaptCoverage? = null, var domainRuleVersions: Map<String, Int> = emptyMap()
) {
    fun build(): AdaptResult = AdaptResult(
        biliVersionCode, ts, commentLow, commentHigh, mineEntry, pause, banner, homeTopBar, mineVip, blockUpdate,
        dynamicTabs, fullNumbers, playerPortrait, playerInteractiveOverlays, pgcAutoActivityPopup, playerStatusBar,
        homeRecommendFeed, videoRelate, homeTabs, homeComponents, mineComponents, mineAccountMine, storyFeed, bottomBar,
        playerQuality, teenagersMode, commentPurify, commentFilter, commentTopology, commentSection, splashAds,
        hostFingerprint, protocolFingerprint, diagnostics, dexSourceFingerprint, sponsorPlayer, playerSpeedSession,
        playerSpeedCalculator, weChatShare, commentClassicStyle, playerPopupPromotion, brandSplashDecoder, followFeedStyle,
        startupExcluded, playerSpeedMenu, pageBoundaries, homeChrome, homeChromeSemantics, systemEnvironment,
        commentComposeMenu, kmpGrpcWireEngine, brandSplashKntrDraw, brandSplashKntrExit, brandSplashKntrPage,
        cloudKeyFreezeContract, privacyIgnetHttp, privacyKNeuron, guestPlayerCore, detailSpecialTagMapper,
        aiPlaylistDirector, followUpRecommendBodies, detailRelateGameComponent, commentReplyButtonOwners,
        homeRecommendEarlyLoadListener, legacyStoryDanmakuBind, playerSpeedTheseus2LongPress, commentKmpDislikeHttp,
        coverage, domainRuleVersions
    )

    companion object {
        fun from(r: AdaptResult): AdaptResultDraft = AdaptResultDraft(
            r.biliVersionCode, r.ts, r.commentLow, r.commentHigh, r.mineEntry, r.pause, r.banner, r.homeTopBar, r.mineVip, r.blockUpdate,
            r.dynamicTabs, r.fullNumbers, r.playerPortrait, r.playerInteractiveOverlays, r.pgcAutoActivityPopup, r.playerStatusBar,
            r.homeRecommendFeed, r.videoRelate, r.homeTabs, r.homeComponents, r.mineComponents, r.mineAccountMine, r.storyFeed, r.bottomBar,
            r.playerQuality, r.teenagersMode, r.commentPurify, r.commentFilter, r.commentTopology, r.commentSection, r.splashAds,
            r.hostFingerprint, r.protocolFingerprint, r.diagnostics, r.dexSourceFingerprint, r.sponsorPlayer, r.playerSpeedSession,
            r.playerSpeedCalculator, r.weChatShare, r.commentClassicStyle, r.playerPopupPromotion, r.brandSplashDecoder, r.followFeedStyle,
            r.startupExcluded, r.playerSpeedMenu, r.pageBoundaries, r.homeChrome, r.homeChromeSemantics, r.systemEnvironment,
            r.commentComposeMenu, r.kmpGrpcWireEngine, r.brandSplashKntrDraw, r.brandSplashKntrExit, r.brandSplashKntrPage,
            r.cloudKeyFreezeContract, r.privacyIgnetHttp, r.privacyKNeuron, r.guestPlayerCore, r.detailSpecialTagMapper,
            r.aiPlaylistDirector, r.followUpRecommendBodies, r.detailRelateGameComponent, r.commentReplyButtonOwners,
            r.homeRecommendEarlyLoadListener, r.legacyStoryDanmakuBind, r.playerSpeedTheseus2LongPress, r.commentKmpDislikeHttp,
            r.coverage, r.domainRuleVersions
        )
    }
}

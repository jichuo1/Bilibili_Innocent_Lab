package com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter

import com.Bilibili_Innocent_Lab.xposedmodule.hook.VersionAdapter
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

/**
 * 适配缓存 JSON 编解码工具与 [AdaptResultDraft] 统一构造草稿。
 *
 * 仅引用 [VersionAdapter] 的嵌套值类型，绝不访问 `VersionAdapter` 单例成员，避免触发 `VersionAdapter.<clinit>`。
 */
internal object AdaptJsonCodec {

    val EMPTY_PAUSE = PausePoints(emptyList(), null, null, null)

    inline fun <T> JSONObject.putObjs(key: String, list: List<T>, encode: (T) -> JSONObject) {
        put(key, JSONArray().apply { list.forEach { put(encode(it)) } })
    }

    fun JSONObject.putHook(key: String, point: HookPoint?) {
        point?.let { put(key, it.toJson()) }
    }

    fun JSONObject.putHooks(key: String, list: List<HookPoint>) = putObjs(key, list, HookPoint::toJson)

    fun JSONObject.putNonEmptyHooks(key: String, list: List<HookPoint>) {
        if (list.isNotEmpty()) putHooks(key, list)
    }

    fun JSONObject.putStr(key: String, value: String?) {
        value?.let { put(key, it) }
    }

    fun JSONObject.reqHook(key: String): HookPoint = HookPoint.fromJson(getJSONObject(key))

    fun JSONObject.optHook(key: String): HookPoint? = optJSONObject(key)?.let(HookPoint::fromJson)

    inline fun <T> JSONObject.reqObjs(key: String, decode: (JSONObject) -> T): List<T> {
        val arr = getJSONArray(key)
        return List(arr.length()) { decode(arr.getJSONObject(it)) }
    }

    inline fun <T> JSONObject.optObjs(key: String, decode: (JSONObject) -> T): List<T> {
        val arr = optJSONArray(key) ?: return emptyList()
        return List(arr.length()) { decode(arr.getJSONObject(it)) }
    }

    inline fun <T : Any> JSONObject.optObjsNotNull(key: String, decode: (JSONObject) -> T?): List<T> {
        val arr = optJSONArray(key) ?: return emptyList()
        return (0 until arr.length()).mapNotNull { decode(arr.getJSONObject(it)) }
    }

    fun JSONObject.reqHooks(key: String): List<HookPoint> = reqObjs(key, HookPoint::fromJson)

    fun JSONObject.optHooks(key: String): List<HookPoint> = optObjs(key, HookPoint::fromJson)

    fun JSONObject.reqStrs(key: String): List<String> {
        val arr = getJSONArray(key)
        return List(arr.length()) { arr.getString(it) }
    }

    fun JSONObject.optStrs(key: String): List<String> {
        val arr = optJSONArray(key) ?: return emptyList()
        return List(arr.length()) { arr.getString(it) }
    }

    fun JSONObject.optNonBlank(key: String): String? = optString(key).takeIf { it.isNotBlank() }

    fun JSONObject.optNonEmpty(key: String): String? = optString(key).takeIf { it.isNotEmpty() }

    fun JSONObject.strictStringOrNull(key: String): String? = if (isNull(key)) null else opt(key) as? String

    inline fun <T> JSONObject.decodeStrictObj(key: String, parse: (JSONObject) -> T?, assign: (T) -> Unit): Boolean {
        if (!has(key)) return true
        if (isNull(key)) return false
        val obj = optJSONObject(key) ?: return false
        val parsed = parse(obj) ?: return false
        assign(parsed)
        return true
    }

    inline fun JSONObject.decodeStrictStr(key: String, allow: (String) -> Boolean, assign: (String) -> Unit): Boolean {
        if (!has(key)) return true
        val raw = strictStringOrNull(key)?.takeIf(allow) ?: return false
        assign(raw)
        return true
    }

    inline fun JSONObject.decodeStrictHook(
        key: String,
        valid: (HookPoint) -> Boolean,
        assign: (HookPoint) -> Unit
    ): Boolean = decodeStrictObj(key, { raw -> HookPoint.fromJson(raw).takeIf(valid) }, assign)
}

/**
 * [AdaptResult] 的内部可变装配草稿，收束 `AdaptResultCodec`、`AdaptResultMerger`、
 * `AdaptDomainCatalog` 与 `VersionAdapter.adapt` 对 62 字段构造器的唯一调用点，避免多处字段漂移。
 */
internal class AdaptResultDraft(
    var biliVersionCode: Int = 0,
    var ts: Long = 0L,
    var commentLow: HookPoint? = null,
    var commentHigh: HookPoint? = null,
    var mineEntry: MineEntryPoint? = null,
    var pause: PausePoints = AdaptJsonCodec.EMPTY_PAUSE,
    var banner: BannerPoint? = null,
    var homeTopBar: HomeTopBarPoints? = null,
    var mineVip: MineVipPoint? = null,
    var blockUpdate: HookPoint? = null,
    var dynamicTabs: DynamicTabsPoint? = null,
    var fullNumbers: FullNumberPoints? = null,
    var playerPortrait: PlayerPortraitPoints? = null,
    var playerInteractiveOverlays: PlayerInteractiveOverlayPoints? = null,
    var pgcAutoActivityPopup: PgcAutoActivityPopupPoints? = null,
    var playerStatusBar: PlayerStatusBarPoints? = null,
    var homeRecommendFeed: HomeRecommendFeedPoints? = null,
    var videoRelate: VideoRelatePoints? = null,
    var homeTabs: HomeTabPoints? = null,
    var homeComponents: HomeComponentPoints? = null,
    var mineComponents: MineComponentPoints? = null,
    var mineAccountMine: MineAccountMinePoints? = null,
    var storyFeed: StoryFeedPoints? = null,
    var bottomBar: BottomBarPoints? = null,
    var playerQuality: PlayerQualityPoints? = null,
    var teenagersMode: TeenagersModePoints? = null,
    var commentPurify: CommentPurifyPoints? = null,
    var commentFilter: CommentFilterPoints? = null,
    var commentTopology: CommentTopologyPoints? = null,
    var commentSection: CommentSectionPoints? = null,
    var splashAds: SplashAdPoints? = null,
    var hostFingerprint: String = "",
    var protocolFingerprint: String = "",
    var diagnostics: List<AdaptDiagnostic> = emptyList(),
    var dexSourceFingerprint: String = AdaptCacheStore.DEX_SOURCE_UNAVAILABLE,
    var sponsorPlayer: SponsorPlayerClasses? = null,
    var playerSpeedSession: PlayerSpeedSessionClasses? = null,
    var playerSpeedCalculator: LongPressCalculatorPoint? = null,
    var weChatShare: WeChatShareClasses? = null,
    var commentClassicStyle: CommentClassicStylePoints? = null,
    var playerPopupPromotion: PlayerPopupPromotionPoints? = null,
    var brandSplashDecoder: HookPoint? = null,
    var followFeedStyle: FollowFeedPoints? = null,
    var startupExcluded: Set<String> = emptySet(),
    var playerSpeedMenu: PlayerSpeedMenuPoints? = null,
    var pageBoundaries: PageBoundaryPoints? = null,
    var homeChrome: Map<String, HookPoint> = emptyMap(),
    var homeChromeSemantics: HomeChromeSemanticsPoint? = null,
    var systemEnvironment: SystemEnvironmentPoints? = null,
    var commentComposeMenu: CommentComposeMenuPoints? = null,
    var kmpGrpcWireEngine: HookPoint? = null,
    var brandSplashKntrDraw: String? = null,
    var brandSplashKntrExit: String? = null,
    var brandSplashKntrPage: HookPoint? = null,
    var cloudKeyFreezeContract: String? = null,
    var privacyIgnetHttp: HookPoint? = null,
    var privacyKNeuron: String? = null,
    var guestPlayerCore: String? = null,
    var detailSpecialTagMapper: HookPoint? = null,
    var aiPlaylistDirector: String? = null,
    var followUpRecommendBodies: Map<String, String> = emptyMap(),
    var detailRelateGameComponent: String? = null,
    var commentReplyButtonOwners: Map<String, String> = emptyMap(),
    var homeRecommendEarlyLoadListener: String? = null,
    var legacyStoryDanmakuBind: HookPoint? = null,
    var playerSpeedTheseus2LongPress: Theseus2LongPressPoint? = null,
    var coverage: AdaptCoverage? = null,
    var domainRuleVersions: Map<String, Int> = emptyMap()
) {
    fun build(): AdaptResult = AdaptResult(
        biliVersionCode = biliVersionCode,
        ts = ts,
        commentLow = commentLow,
        commentHigh = commentHigh,
        mineEntry = mineEntry,
        pause = pause,
        banner = banner,
        homeTopBar = homeTopBar,
        mineVip = mineVip,
        blockUpdate = blockUpdate,
        dynamicTabs = dynamicTabs,
        fullNumbers = fullNumbers,
        playerPortrait = playerPortrait,
        playerInteractiveOverlays = playerInteractiveOverlays,
        pgcAutoActivityPopup = pgcAutoActivityPopup,
        playerStatusBar = playerStatusBar,
        homeRecommendFeed = homeRecommendFeed,
        videoRelate = videoRelate,
        homeTabs = homeTabs,
        homeComponents = homeComponents,
        mineComponents = mineComponents,
        mineAccountMine = mineAccountMine,
        storyFeed = storyFeed,
        bottomBar = bottomBar,
        playerQuality = playerQuality,
        teenagersMode = teenagersMode,
        commentPurify = commentPurify,
        commentFilter = commentFilter,
        commentTopology = commentTopology,
        commentSection = commentSection,
        splashAds = splashAds,
        hostFingerprint = hostFingerprint,
        protocolFingerprint = protocolFingerprint,
        diagnostics = diagnostics,
        dexSourceFingerprint = dexSourceFingerprint,
        sponsorPlayer = sponsorPlayer,
        playerSpeedSession = playerSpeedSession,
        playerSpeedCalculator = playerSpeedCalculator,
        weChatShare = weChatShare,
        commentClassicStyle = commentClassicStyle,
        playerPopupPromotion = playerPopupPromotion,
        brandSplashDecoder = brandSplashDecoder,
        followFeedStyle = followFeedStyle,
        startupExcluded = startupExcluded,
        playerSpeedMenu = playerSpeedMenu,
        pageBoundaries = pageBoundaries,
        homeChrome = homeChrome,
        homeChromeSemantics = homeChromeSemantics,
        systemEnvironment = systemEnvironment,
        commentComposeMenu = commentComposeMenu,
        kmpGrpcWireEngine = kmpGrpcWireEngine,
        brandSplashKntrDraw = brandSplashKntrDraw,
        brandSplashKntrExit = brandSplashKntrExit,
        brandSplashKntrPage = brandSplashKntrPage,
        cloudKeyFreezeContract = cloudKeyFreezeContract,
        privacyIgnetHttp = privacyIgnetHttp,
        privacyKNeuron = privacyKNeuron,
        guestPlayerCore = guestPlayerCore,
        detailSpecialTagMapper = detailSpecialTagMapper,
        aiPlaylistDirector = aiPlaylistDirector,
        followUpRecommendBodies = followUpRecommendBodies,
        detailRelateGameComponent = detailRelateGameComponent,
        commentReplyButtonOwners = commentReplyButtonOwners,
        homeRecommendEarlyLoadListener = homeRecommendEarlyLoadListener,
        legacyStoryDanmakuBind = legacyStoryDanmakuBind,
        playerSpeedTheseus2LongPress = playerSpeedTheseus2LongPress,
        coverage = coverage,
        domainRuleVersions = domainRuleVersions
    )

    companion object {
        fun from(r: AdaptResult): AdaptResultDraft = AdaptResultDraft(
            biliVersionCode = r.biliVersionCode,
            ts = r.ts,
            commentLow = r.commentLow,
            commentHigh = r.commentHigh,
            mineEntry = r.mineEntry,
            pause = r.pause,
            banner = r.banner,
            homeTopBar = r.homeTopBar,
            mineVip = r.mineVip,
            blockUpdate = r.blockUpdate,
            dynamicTabs = r.dynamicTabs,
            fullNumbers = r.fullNumbers,
            playerPortrait = r.playerPortrait,
            playerInteractiveOverlays = r.playerInteractiveOverlays,
            pgcAutoActivityPopup = r.pgcAutoActivityPopup,
            playerStatusBar = r.playerStatusBar,
            homeRecommendFeed = r.homeRecommendFeed,
            videoRelate = r.videoRelate,
            homeTabs = r.homeTabs,
            homeComponents = r.homeComponents,
            mineComponents = r.mineComponents,
            mineAccountMine = r.mineAccountMine,
            storyFeed = r.storyFeed,
            bottomBar = r.bottomBar,
            playerQuality = r.playerQuality,
            teenagersMode = r.teenagersMode,
            commentPurify = r.commentPurify,
            commentFilter = r.commentFilter,
            commentTopology = r.commentTopology,
            commentSection = r.commentSection,
            splashAds = r.splashAds,
            hostFingerprint = r.hostFingerprint,
            protocolFingerprint = r.protocolFingerprint,
            diagnostics = r.diagnostics,
            dexSourceFingerprint = r.dexSourceFingerprint,
            sponsorPlayer = r.sponsorPlayer,
            playerSpeedSession = r.playerSpeedSession,
            playerSpeedCalculator = r.playerSpeedCalculator,
            weChatShare = r.weChatShare,
            commentClassicStyle = r.commentClassicStyle,
            playerPopupPromotion = r.playerPopupPromotion,
            brandSplashDecoder = r.brandSplashDecoder,
            followFeedStyle = r.followFeedStyle,
            startupExcluded = r.startupExcluded,
            playerSpeedMenu = r.playerSpeedMenu,
            pageBoundaries = r.pageBoundaries,
            homeChrome = r.homeChrome,
            homeChromeSemantics = r.homeChromeSemantics,
            systemEnvironment = r.systemEnvironment,
            commentComposeMenu = r.commentComposeMenu,
            kmpGrpcWireEngine = r.kmpGrpcWireEngine,
            brandSplashKntrDraw = r.brandSplashKntrDraw,
            brandSplashKntrExit = r.brandSplashKntrExit,
            brandSplashKntrPage = r.brandSplashKntrPage,
            cloudKeyFreezeContract = r.cloudKeyFreezeContract,
            privacyIgnetHttp = r.privacyIgnetHttp,
            privacyKNeuron = r.privacyKNeuron,
            guestPlayerCore = r.guestPlayerCore,
            detailSpecialTagMapper = r.detailSpecialTagMapper,
            aiPlaylistDirector = r.aiPlaylistDirector,
            followUpRecommendBodies = r.followUpRecommendBodies,
            detailRelateGameComponent = r.detailRelateGameComponent,
            commentReplyButtonOwners = r.commentReplyButtonOwners,
            homeRecommendEarlyLoadListener = r.homeRecommendEarlyLoadListener,
            legacyStoryDanmakuBind = r.legacyStoryDanmakuBind,
            playerSpeedTheseus2LongPress = r.playerSpeedTheseus2LongPress,
            coverage = r.coverage,
            domainRuleVersions = r.domainRuleVersions
        )
    }
}

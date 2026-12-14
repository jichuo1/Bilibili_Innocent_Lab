package com.Bilibili_Innocent_Lab.xposedmodule.hook

import android.content.Context
import android.content.SharedPreferences
import android.widget.Toast
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.AdaptAssistGate
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.AdaptCacheStore
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.AdaptCoverage
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.AdaptDomain
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.AdaptDomainCatalog
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.AdaptJsonCodec.optHook
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.AdaptJsonCodec.optHooks
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.AdaptJsonCodec.optNonBlank
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.AdaptJsonCodec.optNonEmpty
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.AdaptJsonCodec.optObjs
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.AdaptJsonCodec.optObjsNotNull
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.AdaptJsonCodec.optStrs
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.AdaptJsonCodec.putHook
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.AdaptJsonCodec.putHooks
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.AdaptJsonCodec.putNonEmptyHooks
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.AdaptJsonCodec.putObjs
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.AdaptJsonCodec.putStr
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.AdaptJsonCodec.reqHook
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.AdaptJsonCodec.reqHooks
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.AdaptJsonCodec.reqObjs
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.AdaptJsonCodec.reqStrs
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.AdaptPlan
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.AdaptPlanCatalog
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.AdaptPlanner
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.AdaptResultCodec
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.AdaptResultDraft
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.AdaptResultMerger
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.AdaptResultValidator
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.BrandSplashDecoderAdapter
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.CommentClassicStylePoints
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.DexAdaptContext
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.DexFeatureFlags
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.DexFeatureRefreshContext
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.DexFeatureRegistry
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.FollowFeedAdapter
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.FollowFeedPoints
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.KotlinDefaultWordsLocator
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.LocateObserver
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.LongPressCalculatorPoint
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.PageBoundaryPoints
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.PgcAutoActivityPopupLocator
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.PlayerPopupPromotionAdapter
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.PlayerPopupPromotionPoints
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.PlayerSpeedMenuPoints
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.PlayerSpeedSessionClasses
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.PointFamily
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.ProtocolFingerprintBuilder
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.SponsorPlayerClasses
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.StoryQualityLocator
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.StoryQualityPoints
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.SyncLocatorRun
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.SystemEnvironmentPoints
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.Theseus2LongPressPoint
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.WeChatShareClasses
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.dex.DexAssistAttemptGuard
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.dex.DexAssistCandidateSelector
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.dex.DexAssistQuery
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.dex.DexAssistResult
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.dex.DexAssistSession
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.dex.DexMeguvizAssistEngine
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.dex.DexSourceFingerprint
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.locators.CommentLocator
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.locators.CommentTopologyLocator
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.locators.CommentTopologyLocator.CommentTopologyLocateOutcome
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.locators.HomeRecommendFeedLocator
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.locators.LocatorReflectUtils.label
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.locators.LocatorReflectUtils.toHookPoint
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.locators.MediaQualityAndPlayerLocator
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.locators.MineAndHomeUiLocator
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.locators.VideoRelateLocator
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.withoutDomains
import com.Bilibili_Innocent_Lab.xposedmodule.hook.hostui.chrome.HomeChromeSemanticsPoint
import com.Bilibili_Innocent_Lab.xposedmodule.hook.modern.ModernHookLog
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.capability.PluginAuxiliaryAdaptDemand
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.HostThreadGuard
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.KavaMemberLookup
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.StartupTrace
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.ref.classOf
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.ref.isAbstract
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.ref.isStatic
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.lang.reflect.Method
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 哔哩哔哩版本适配器：统一管理同步结构定位（29 家族）、后台 DEX 辅助定位（[DexFeatureRegistry] 38 项）
 * 与缓存生命周期（文件/prefs 双载体 + 13 功能域增量升级 + 全模式内容重绑定）。
 */
object VersionAdapter {

    private val adaptationRunning = AtomicBoolean(false)
    private val dexAuditRunning = AtomicBoolean(false)

    /** 适配状态回调（toast 提示用） */
    interface AdaptCallback {
        fun onAdaptStarted()
        fun onAdaptFinished(ok: Boolean)
        fun onSilentCacheReady(ok: Boolean = true) {}
    }

    /** 单个 hook 点定位结果 */
    data class HookPoint(
        val className: String,
        val methodName: String,
        val paramClassNames: List<String>? = null,
        val viewField: String? = null
    ) {
        fun toJson(): JSONObject = JSONObject().apply {
            put("cls", className)
            put("m", methodName)
            paramClassNames?.let { put("params", JSONArray(it)) }
            putStr("vf", viewField)
        }

        companion object {
            fun fromJson(o: JSONObject): HookPoint = HookPoint(
                className = o.getString("cls"),
                methodName = o.getString("m"),
                paramClassNames = if (o.has("params")) o.reqStrs("params") else null,
                viewField = if (o.has("vf")) o.getString("vf") else null
            )
        }
    }

    /** 构造器适配结果；[listParameterIndex] 只用于以 List 为输入边界的功能。 */
    data class ListConstructorPoint(
        val className: String,
        val paramClassNames: List<String>,
        val listParameterIndex: Int
    ) {
        fun toJson(): JSONObject = JSONObject().apply {
            put("cls", className)
            put("params", JSONArray(paramClassNames))
            put("list_index", listParameterIndex)
        }

        companion object {
            fun fromJson(o: JSONObject): ListConstructorPoint = ListConstructorPoint(
                className = o.getString("cls"),
                paramClassNames = o.reqStrs("params"),
                listParameterIndex = o.getInt("list_index")
            )
        }
    }

    private const val SCHEMA_VERSION = VersionAdapterContract.SCHEMA_VERSION
    private const val ADAPTER_RULE_VERSION = VersionAdapterContract.RULE_VERSION

    private const val DEX_ASSIST_ID_PREFIX = AdaptAssistGate.ID_PREFIX
    internal const val DEX_ASSIST_BLOCK_UPDATE_ID = AdaptAssistGate.BLOCK_UPDATE_ID
    internal const val DEX_ASSIST_COMMENT_TOPOLOGY_ID = AdaptAssistGate.COMMENT_TOPOLOGY_ID
    internal const val DEX_ASSIST_PLAYER_QUALITY_ID = AdaptAssistGate.PLAYER_QUALITY_ID
    private const val DEX_SOURCE_UNAVAILABLE = AdaptCacheStore.DEX_SOURCE_UNAVAILABLE

    /** 计划没有要求该家族：诊断里的「未请求」，既不是 FOUND 也不是 MISSING。 */
    internal const val PLAN_NOT_REQUESTED = "plan:not-requested"

    enum class AdaptState {
        FOUND,
        MISSING,
        NOT_APPLICABLE,
        /** Startup-only omitted locator; never serialized into the complete adaptation cache. */
        NOT_REQUESTED
    }

    data class AdaptDiagnostic(
        val id: String,
        val state: AdaptState,
        val detail: String = ""
    ) {
        fun toJson(): JSONObject = JSONObject().apply {
            put("id", id)
            put("state", state.name)
            if (detail.isNotBlank()) put("detail", detail)
        }

        companion object {
            fun fromJson(o: JSONObject): AdaptDiagnostic? = runCatching {
                AdaptDiagnostic(
                    id = o.getString("id").takeIf { it.isNotBlank() } ?: return@runCatching null,
                    state = AdaptState.valueOf(o.getString("state")),
                    detail = o.optString("detail")
                )
            }.getOrNull()
        }
    }

    data class MineEntryPoint(
        val buildMethods: List<HookPoint>,
        val groupListField: String,
        val adapterField: String?,
        val clickMethod: HookPoint
    ) {
        fun toJson(): JSONObject = JSONObject().apply {
            putHooks("build", buildMethods)
            put("groups", groupListField)
            putStr("adapter", adapterField)
            putHook("click", clickMethod)
        }

        companion object {
            fun fromJson(o: JSONObject): MineEntryPoint = MineEntryPoint(
                buildMethods = o.reqHooks("build"),
                groupListField = o.getString("groups"),
                adapterField = o.optNonEmpty("adapter"),
                clickMethod = o.reqHook("click")
            )
        }
    }

    data class PausePoints(
        val requestMethods: List<HookPoint>,
        val legacyCallback: HookPoint?,
        val panelShow: HookPoint?,
        val countdown: HookPoint?,
        val apiEntry: HookPoint? = null
    ) {
        fun isEmpty(): Boolean = requestMethods.isEmpty() && legacyCallback == null &&
            panelShow == null && countdown == null && apiEntry == null

        fun toJson(): JSONObject = JSONObject().apply {
            putHooks("requests", requestMethods)
            putHook("legacy", legacyCallback)
            putHook("panel", panelShow)
            putHook("countdown", countdown)
            putHook("api_entry", apiEntry)
        }

        companion object {
            fun fromJson(o: JSONObject): PausePoints = PausePoints(
                requestMethods = o.optHooks("requests"),
                legacyCallback = o.optHook("legacy"),
                panelShow = o.optHook("panel"),
                countdown = o.optHook("countdown"),
                apiEntry = o.optHook("api_entry")
            )
        }
    }

    data class BannerPoint(
        val bannerClassName: String,
        val lifecycleMethods: List<HookPoint>
    ) {
        fun toJson(): JSONObject = JSONObject().apply {
            put("cls", bannerClassName)
            putHooks("hooks", lifecycleMethods)
        }

        companion object {
            fun fromJson(o: JSONObject): BannerPoint = BannerPoint(
                bannerClassName = o.getString("cls"),
                lifecycleMethods = o.reqHooks("hooks")
            )
        }
    }

    data class HomeTopBarPoints(
        val gameMenu: HookPoint?,
        val composeGameMenu: HookPoint?,
        val baseOnViewCreated: HookPoint?,
        val defaultWordMethods: List<HookPoint>,
        val kotlinDefaultWords: HookPoint? = null
    ) {
        fun toJson(): JSONObject = JSONObject().apply {
            putHook("kotlin_words", kotlinDefaultWords)
            putHook("game", gameMenu)
            putHook("game_compose", composeGameMenu)
            putHook("view", baseOnViewCreated)
            putHooks("words", defaultWordMethods)
        }

        companion object {
            fun fromJson(o: JSONObject): HomeTopBarPoints = HomeTopBarPoints(
                gameMenu = o.optHook("game"),
                composeGameMenu = o.optHook("game_compose"),
                baseOnViewCreated = o.optHook("view"),
                defaultWordMethods = o.optHooks("words"),
                kotlinDefaultWords = o.optHook("kotlin_words")
            )
        }
    }

    data class MineVipPoint(
        val onResume: HookPoint,
        val bindingField: String,
        val rootGetter: HookPoint
    ) {
        fun toJson(): JSONObject = JSONObject().apply {
            putHook("resume", onResume)
            put("binding", bindingField)
            putHook("root", rootGetter)
        }

        companion object {
            fun fromJson(o: JSONObject): MineVipPoint = MineVipPoint(
                onResume = o.reqHook("resume"),
                bindingField = o.getString("binding"),
                rootGetter = o.reqHook("root")
            )
        }
    }

    data class DynamicTabsPoint(
        val listGetter: HookPoint,
        val addTab: HookPoint,
        val tabCustomViewGetter: HookPoint,
        val mediatorTabClassName: String,
        val itemClassName: String,
        val itemTitleField: String,
        val itemNameField: String
    ) {
        fun toJson(): JSONObject = JSONObject().apply {
            putHook("list", listGetter)
            putHook("add", addTab)
            putHook("custom", tabCustomViewGetter)
            put("tab", mediatorTabClassName)
            put("item", itemClassName)
            put("title", itemTitleField)
            put("name", itemNameField)
        }

        companion object {
            fun fromJson(o: JSONObject): DynamicTabsPoint = DynamicTabsPoint(
                listGetter = o.reqHook("list"),
                addTab = o.reqHook("add"),
                tabCustomViewGetter = o.reqHook("custom"),
                mediatorTabClassName = o.getString("tab"),
                itemClassName = o.getString("item"),
                itemTitleField = o.getString("title"),
                itemNameField = o.getString("name")
            )
        }
    }

    data class FullNumberPoints(val formatterMethods: List<HookPoint>) {
        fun toJson(): JSONObject = JSONObject().apply { putHooks("methods", formatterMethods) }

        companion object {
            fun fromJson(o: JSONObject): FullNumberPoints = FullNumberPoints(o.reqHooks("methods"))
        }
    }

    data class PgcAutoActivityPopupPoints(
        val construct: HookPoint,
        val constructorParameters: List<String>,
        val popupIndex: Int,
        val propertiesField: String
    ) {
        fun toJson(): JSONObject = JSONObject().apply {
            putHook("construct", construct)
            put("params", JSONArray(constructorParameters))
            put("index", popupIndex)
            put("properties", propertiesField)
        }

        internal fun isValid(): Boolean =
            construct.className == "com.bilibili.ship.theseus.ogv.activity.OgvActivityVo_JsonDescriptor" &&
                construct.methodName == "constructWith" &&
                construct.paramClassNames == listOf("[Ljava.lang.Object;") &&
                propertiesField.isNotBlank() && constructorParameters.all { it.isNotBlank() } &&
                popupIndex in constructorParameters.indices &&
                constructorParameters.count { it == "com.bilibili.ship.theseus.ogv.activity.OgvActivityHalfScreenPopup" } == 1 &&
                constructorParameters[popupIndex] == "com.bilibili.ship.theseus.ogv.activity.OgvActivityHalfScreenPopup"

        companion object {
            fun fromJson(o: JSONObject): PgcAutoActivityPopupPoints = PgcAutoActivityPopupPoints(
                construct = o.reqHook("construct"),
                constructorParameters = o.reqStrs("params"),
                popupIndex = o.getInt("index"),
                propertiesField = o.getString("properties")
            )
        }
    }

    data class PlayerPortraitPoints(val visibilityMethods: List<HookPoint>) {
        fun toJson(): JSONObject = JSONObject().apply { putHooks("methods", visibilityMethods) }

        companion object {
            fun fromJson(o: JSONObject): PlayerPortraitPoints = PlayerPortraitPoints(o.reqHooks("methods"))
        }
    }

    data class PlayerInteractiveGuideFamily(
        val replyClassName: String,
        val guideGetter: HookPoint?,
        val guideClears: List<HookPoint>,
        val guideDefault: HookPoint? = null,
        val dmGetter: HookPoint? = null,
        val dmClears: List<HookPoint> = emptyList(),
        val dmDefault: HookPoint? = null
    ) {
        fun toJson(): JSONObject = JSONObject().apply {
            put("reply", replyClassName)
            putHook("getter", guideGetter)
            putHooks("clears", guideClears)
            putHook("default", guideDefault)
            putHook("dm_getter", dmGetter)
            putNonEmptyHooks("dm_clears", dmClears)
            putHook("dm_default", dmDefault)
        }

        companion object {
            fun fromJson(o: JSONObject): PlayerInteractiveGuideFamily = PlayerInteractiveGuideFamily(
                replyClassName = o.getString("reply"),
                guideGetter = o.optHook("getter"),
                guideClears = o.reqHooks("clears"),
                guideDefault = o.optHook("default"),
                dmGetter = o.optHook("dm_getter"),
                dmClears = o.optHooks("dm_clears"),
                dmDefault = o.optHook("dm_default")
            )
        }
    }

    data class PlayerInteractiveOverlayPoints(
        val families: List<PlayerInteractiveGuideFamily>,
        val mossExecutes: List<HookPoint>,
        val commandGetter: HookPoint?,
        val commandClear: HookPoint?,
        val commandDefault: HookPoint?,
        val commandActivityMetaClear: HookPoint? = null,
        val mossAsync: List<HookPoint> = emptyList()
    ) {
        fun toJson(): JSONObject = JSONObject().apply {
            putObjs("families", families, PlayerInteractiveGuideFamily::toJson)
            putHooks("moss", mossExecutes)
            putHooks("moss_async", mossAsync)
            putHook("command_getter", commandGetter)
            putHook("command_clear", commandClear)
            putHook("command_default", commandDefault)
            putHook("activity_meta_clear", commandActivityMetaClear)
        }

        companion object {
            fun fromJson(o: JSONObject): PlayerInteractiveOverlayPoints = PlayerInteractiveOverlayPoints(
                families = o.reqObjs("families", PlayerInteractiveGuideFamily::fromJson),
                mossExecutes = o.optHooks("moss"),
                commandGetter = o.optHook("command_getter"),
                commandClear = o.optHook("command_clear"),
                commandDefault = o.optHook("command_default"),
                commandActivityMetaClear = o.optHook("activity_meta_clear"),
                mossAsync = o.optHooks("moss_async")
            )
        }
    }

    data class PlayerStatusBarPoints(val onCreateMethods: List<HookPoint>) {
        fun toJson(): JSONObject = JSONObject().apply { putHooks("create", onCreateMethods) }

        companion object {
            fun fromJson(o: JSONObject): PlayerStatusBarPoints = PlayerStatusBarPoints(o.reqHooks("create"))
        }
    }

    data class HomeRecommendFeedPoints(
        val responseItemGetters: List<HookPoint>,
        val holderTypeGetter: HookPoint,
        val bizTypeGetter: HookPoint?,
        val adInfoGetter: HookPoint?,
        val cardGotoGetter: HookPoint?,
        val goToGetter: HookPoint?,
        val uriGetter: HookPoint?,
        val paramGetter: HookPoint?,
        val titleGetter: HookPoint?,
        val subtitleGetter: HookPoint?,
        val descGetter: HookPoint?,
        val playerArgsGetter: HookPoint?,
        val playerArgsDurationField: String?,
        val cardTypeGetter: HookPoint? = null,
        val playerArgsDurationGetter: HookPoint? = null,
        val argsGetter: HookPoint? = null,
        val argsTidGetter: HookPoint? = null,
        val argsTnameGetter: HookPoint? = null,
        val argsRidGetter: HookPoint? = null,
        val dislikeReasonSetter: HookPoint? = null,
        val dislikeRecordSetter: HookPoint? = null,
        val dislikeAnchorGetter: HookPoint? = null,
        val dislikeTypeGetter: HookPoint? = null,
        val feedbackItemExtendGetter: HookPoint? = null,
        val feedbackItemIdGetter: HookPoint? = null,
        val feedbackDialogFragmentCreate: HookPoint? = null,
        val feedbackGroupItemsGetter: HookPoint? = null,
        val feedbackGroupStyleGetter: HookPoint? = null,
        val feedbackGroupTitleGetter: HookPoint? = null,
        val feedbackGroupCopy: HookPoint? = null,
        val feedbackItemConstructor: HookPoint? = null,
        val feedbackItemTitleGetter: HookPoint? = null,
        val feedbackItemTypeGetter: HookPoint? = null,
        val feedbackItemOnClickGetter: HookPoint? = null,
        val argsUpIdGetter: HookPoint? = null,
        val argsUpNameGetter: HookPoint? = null,
        val intentHandlerOnCreate: HookPoint? = null
    ) {
        fun toJson(): JSONObject = JSONObject().apply {
            putHooks("responses", responseItemGetters)
            putHook("holder", holderTypeGetter)
            putHook("biz", bizTypeGetter)
            putHook("ad_info", adInfoGetter)
            putHook("card_goto", cardGotoGetter)
            putHook("goto", goToGetter)
            putHook("uri", uriGetter)
            putHook("param", paramGetter)
            putHook("title", titleGetter)
            putHook("subtitle", subtitleGetter)
            putHook("desc", descGetter)
            putHook("player_args", playerArgsGetter)
            putStr("player_args_duration", playerArgsDurationField)
            putHook("card_type", cardTypeGetter)
            putHook("player_args_duration_getter", playerArgsDurationGetter)
            putHook("args", argsGetter)
            putHook("args_tid", argsTidGetter)
            putHook("args_tname", argsTnameGetter)
            putHook("args_rid", argsRidGetter)
            putHook("dislike_reason_setter", dislikeReasonSetter)
            putHook("dislike_record_setter", dislikeRecordSetter)
            putHook("dislike_anchor", dislikeAnchorGetter)
            putHook("dislike_type", dislikeTypeGetter)
            putHook("feedback_item_extend", feedbackItemExtendGetter)
            putHook("feedback_item_id", feedbackItemIdGetter)
            putHook("feedback_dialog_create", feedbackDialogFragmentCreate)
            putHook("feedback_group_items", feedbackGroupItemsGetter)
            putHook("feedback_group_style", feedbackGroupStyleGetter)
            putHook("feedback_group_title", feedbackGroupTitleGetter)
            putHook("feedback_group_copy", feedbackGroupCopy)
            putHook("feedback_item_ctor", feedbackItemConstructor)
            putHook("feedback_item_title", feedbackItemTitleGetter)
            putHook("feedback_item_type", feedbackItemTypeGetter)
            putHook("feedback_item_onclick", feedbackItemOnClickGetter)
            putHook("args_up_id", argsUpIdGetter)
            putHook("args_up_name", argsUpNameGetter)
            putHook("intent_handler_on_create", intentHandlerOnCreate)
        }

        companion object {
            fun fromJson(o: JSONObject): HomeRecommendFeedPoints = HomeRecommendFeedPoints(
                responseItemGetters = o.reqHooks("responses"),
                holderTypeGetter = o.reqHook("holder"),
                bizTypeGetter = o.optHook("biz"),
                adInfoGetter = o.optHook("ad_info"),
                cardGotoGetter = o.optHook("card_goto"),
                goToGetter = o.optHook("goto"),
                uriGetter = o.optHook("uri"),
                paramGetter = o.optHook("param"),
                titleGetter = o.optHook("title"),
                subtitleGetter = o.optHook("subtitle"),
                descGetter = o.optHook("desc"),
                playerArgsGetter = o.optHook("player_args"),
                playerArgsDurationField = o.optNonBlank("player_args_duration"),
                cardTypeGetter = o.optHook("card_type"),
                playerArgsDurationGetter = o.optHook("player_args_duration_getter"),
                argsGetter = o.optHook("args"),
                argsTidGetter = o.optHook("args_tid"),
                argsTnameGetter = o.optHook("args_tname"),
                argsRidGetter = o.optHook("args_rid"),
                dislikeReasonSetter = o.optHook("dislike_reason_setter"),
                dislikeRecordSetter = o.optHook("dislike_record_setter"),
                dislikeAnchorGetter = o.optHook("dislike_anchor"),
                dislikeTypeGetter = o.optHook("dislike_type"),
                feedbackItemExtendGetter = o.optHook("feedback_item_extend"),
                feedbackItemIdGetter = o.optHook("feedback_item_id"),
                feedbackDialogFragmentCreate = o.optHook("feedback_dialog_create"),
                feedbackGroupItemsGetter = o.optHook("feedback_group_items"),
                feedbackGroupStyleGetter = o.optHook("feedback_group_style"),
                feedbackGroupTitleGetter = o.optHook("feedback_group_title"),
                feedbackGroupCopy = o.optHook("feedback_group_copy"),
                feedbackItemConstructor = o.optHook("feedback_item_ctor"),
                feedbackItemTitleGetter = o.optHook("feedback_item_title"),
                feedbackItemTypeGetter = o.optHook("feedback_item_type"),
                feedbackItemOnClickGetter = o.optHook("feedback_item_onclick"),
                argsUpIdGetter = o.optHook("args_up_id"),
                argsUpNameGetter = o.optHook("args_up_name"),
                intentHandlerOnCreate = o.optHook("intent_handler_on_create")
            )
        }
    }

    data class DurationMethodChain(val itemGetter: HookPoint, val durationGetter: HookPoint) {
        fun toJson(): JSONObject = JSONObject().apply {
            putHook("item", itemGetter)
            putHook("duration", durationGetter)
        }

        companion object {
            fun fromJson(o: JSONObject): DurationMethodChain = DurationMethodChain(o.reqHook("item"), o.reqHook("duration"))
        }
    }

    data class PlayCountMethodChain(
        val itemGetter: HookPoint,
        val statGetter: HookPoint,
        val vtGetter: HookPoint,
        val valueGetter: HookPoint
    ) {
        fun toJson(): JSONObject = JSONObject().apply {
            putHook("item", itemGetter)
            putHook("stat", statGetter)
            putHook("vt", vtGetter)
            putHook("value", valueGetter)
        }

        companion object {
            fun fromJson(o: JSONObject): PlayCountMethodChain? {
                val item = o.optHook("item") ?: return null
                val stat = o.optHook("stat") ?: return null
                val vt = o.optHook("vt") ?: return null
                val value = o.optHook("value") ?: return null
                return PlayCountMethodChain(item, stat, vt, value)
            }
        }
    }

    data class SourceTypeMethodChain(val itemGetter: HookPoint, val sourceTypeGetter: HookPoint) {
        fun toJson(): JSONObject = JSONObject().apply {
            putHook("item", itemGetter)
            putHook("source", sourceTypeGetter)
        }

        companion object {
            fun fromJson(o: JSONObject): SourceTypeMethodChain = SourceTypeMethodChain(o.reqHook("item"), o.reqHook("source"))
        }
    }

    data class ReasonMethodChain(val steps: List<HookPoint>) {
        fun toJson(): JSONObject = JSONObject().apply { putHooks("steps", steps) }

        companion object {
            fun fromJson(o: JSONObject): ReasonMethodChain = ReasonMethodChain(o.reqHooks("steps"))
        }
    }

    data class BooleanMethodChain(val steps: List<HookPoint>) {
        fun toJson(): JSONObject = JSONObject().apply { putHooks("steps", steps) }

        companion object {
            fun fromJson(o: JSONObject): BooleanMethodChain = BooleanMethodChain(o.reqHooks("steps"))
        }
    }

    data class DetailRelateServicePoint(
        val componentFactory: HookPoint,
        val typeField: String? = null,
        val typeGetter: HookPoint? = null,
        val titleGetter: HookPoint? = null
    ) {
        fun toJson(): JSONObject = JSONObject().apply {
            putHook("factory", componentFactory)
            putStr("type_field", typeField)
            putHook("type_getter", typeGetter)
            putHook("title_getter", titleGetter)
        }

        companion object {
            fun fromJson(o: JSONObject): DetailRelateServicePoint = DetailRelateServicePoint(
                componentFactory = o.reqHook("factory"),
                typeField = o.optNonBlank("type_field"),
                typeGetter = o.optHook("type_getter"),
                titleGetter = o.optHook("title_getter")
            )
        }
    }

    data class VideoRelatePoints(
        val responseItemGetters: List<HookPoint>,
        val cardCaseGetters: List<HookPoint>,
        val gotoGetters: List<HookPoint>,
        val cardTypeGetters: List<HookPoint>,
        val relateCardTypeGetters: List<HookPoint>,
        val fromSourceTypeGetters: List<HookPoint>,
        val fromSourceTypeChains: List<SourceTypeMethodChain>,
        val relateCardTypeValueGetters: List<HookPoint>,
        val directDurationGetters: List<HookPoint>,
        val durationChains: List<DurationMethodChain>,
        val playCountChains: List<PlayCountMethodChain> = emptyList(),
        val reasonChains: List<ReasonMethodChain> = emptyList(),
        val commercialEvidenceChains: List<BooleanMethodChain> = emptyList(),
        val authorNameChains: List<ReasonMethodChain> = emptyList(),
        val authorMidChains: List<ReasonMethodChain> = emptyList(),
        val tagNameChains: List<ReasonMethodChain> = emptyList(),
        val detailRelateService: DetailRelateServicePoint? = null,
        val publishTextChains: List<ReasonMethodChain> = emptyList()
    ) {
        fun toJson(): JSONObject = JSONObject().apply {
            putHooks("responses", responseItemGetters)
            putHooks("case", cardCaseGetters)
            putHooks("goto", gotoGetters)
            putHooks("type", cardTypeGetters)
            putHooks("relate_type", relateCardTypeGetters)
            putHooks("source_type", fromSourceTypeGetters)
            putObjs("source_type_chains", fromSourceTypeChains, SourceTypeMethodChain::toJson)
            putHooks("relate_type_value", relateCardTypeValueGetters)
            putHooks("direct_duration", directDurationGetters)
            putObjs("duration_chains", durationChains, DurationMethodChain::toJson)
            putObjs("play_count_chains", playCountChains, PlayCountMethodChain::toJson)
            putObjs("reason_chains", reasonChains, ReasonMethodChain::toJson)
            putObjs("commercial_evidence_chains", commercialEvidenceChains, BooleanMethodChain::toJson)
            putObjs("author_name_chains", authorNameChains, ReasonMethodChain::toJson)
            putObjs("author_mid_chains", authorMidChains, ReasonMethodChain::toJson)
            putObjs("tag_name_chains", tagNameChains, ReasonMethodChain::toJson)
            putObjs("publish_text_chains", publishTextChains, ReasonMethodChain::toJson)
            detailRelateService?.let { put("detail_relate_service", it.toJson()) }
        }

        companion object {
            fun fromJson(o: JSONObject): VideoRelatePoints = VideoRelatePoints(
                responseItemGetters = o.reqHooks("responses"),
                cardCaseGetters = o.reqHooks("case"),
                gotoGetters = o.reqHooks("goto"),
                cardTypeGetters = o.reqHooks("type"),
                relateCardTypeGetters = o.reqHooks("relate_type"),
                fromSourceTypeGetters = o.reqHooks("source_type"),
                fromSourceTypeChains = o.reqObjs("source_type_chains", SourceTypeMethodChain::fromJson),
                relateCardTypeValueGetters = o.reqHooks("relate_type_value"),
                directDurationGetters = o.optHooks("direct_duration"),
                durationChains = o.optObjs("duration_chains", DurationMethodChain::fromJson),
                playCountChains = o.optObjsNotNull("play_count_chains", PlayCountMethodChain::fromJson),
                reasonChains = o.reqObjs("reason_chains", ReasonMethodChain::fromJson),
                commercialEvidenceChains = o.optObjs("commercial_evidence_chains", BooleanMethodChain::fromJson),
                authorNameChains = o.optObjs("author_name_chains", ReasonMethodChain::fromJson),
                authorMidChains = o.optObjs("author_mid_chains", ReasonMethodChain::fromJson),
                tagNameChains = o.optObjs("tag_name_chains", ReasonMethodChain::fromJson),
                detailRelateService = o.optJSONObject("detail_relate_service")?.let(DetailRelateServicePoint::fromJson),
                publishTextChains = o.optObjs("publish_text_chains", ReasonMethodChain::fromJson)
            )
        }
    }

    data class HomeTabPoints(
        val buildMethod: HookPoint,
        val resourceClassName: String,
        val idField: String,
        val titleField: String,
        val uriField: String,
        val reporterIdField: String?
    ) {
        fun toJson(): JSONObject = JSONObject().apply {
            putHook("build", buildMethod)
            put("resource", resourceClassName)
            put("id", idField)
            put("title", titleField)
            put("uri", uriField)
            putStr("reporter", reporterIdField)
        }

        companion object {
            fun fromJson(o: JSONObject): HomeTabPoints = HomeTabPoints(
                buildMethod = o.reqHook("build"),
                resourceClassName = o.getString("resource"),
                idField = o.getString("id"),
                titleField = o.getString("title"),
                uriField = o.getString("uri"),
                reporterIdField = o.optNonBlank("reporter")
            )
        }
    }

    data class HomeComponentPoints(val onViewCreated: HookPoint, val parentFragmentGetter: HookPoint) {
        fun toJson(): JSONObject = JSONObject().apply {
            putHook("view", onViewCreated)
            putHook("parent", parentFragmentGetter)
        }

        companion object {
            fun fromJson(o: JSONObject): HomeComponentPoints = HomeComponentPoints(o.reqHook("view"), o.reqHook("parent"))
        }
    }

    data class MineComponentPoints(
        val itemListGetters: List<HookPoint>,
        val itemTitleGetters: List<HookPoint>,
        val itemIdGetters: List<HookPoint> = emptyList(),
        val itemUriGetters: List<HookPoint> = emptyList(),
        val groupTitleGetters: List<HookPoint> = emptyList(),
        val legacyBuildMethods: List<HookPoint> = emptyList(),
        val legacyGroupListField: String? = null,
        val legacyAdapterField: String? = null,
        val legacyGroupClassName: String? = null,
        val legacyItemListField: String? = null,
        val legacyItemClassName: String? = null,
        val legacyItemTitleField: String? = null
    ) {
        fun toJson(): JSONObject = JSONObject().apply {
            putHooks("lists", itemListGetters)
            putHooks("titles", itemTitleGetters)
            putHooks("ids", itemIdGetters)
            putHooks("uris", itemUriGetters)
            putHooks("group_titles", groupTitleGetters)
            if (legacyBuildMethods.isNotEmpty()) {
                putHooks("legacy_build", legacyBuildMethods)
                putStr("legacy_groups", legacyGroupListField)
                putStr("legacy_adapter", legacyAdapterField)
                putStr("legacy_group_class", legacyGroupClassName)
                putStr("legacy_items", legacyItemListField)
                putStr("legacy_item_class", legacyItemClassName)
                putStr("legacy_title", legacyItemTitleField)
            }
        }

        companion object {
            fun fromJson(o: JSONObject): MineComponentPoints = MineComponentPoints(
                itemListGetters = o.optHooks("lists"),
                itemTitleGetters = o.optHooks("titles"),
                itemIdGetters = o.optHooks("ids"),
                itemUriGetters = o.optHooks("uris"),
                groupTitleGetters = o.optHooks("group_titles"),
                legacyBuildMethods = o.optHooks("legacy_build"),
                legacyGroupListField = o.optNonBlank("legacy_groups"),
                legacyAdapterField = o.optNonBlank("legacy_adapter"),
                legacyGroupClassName = o.optNonBlank("legacy_group_class"),
                legacyItemListField = o.optNonBlank("legacy_items"),
                legacyItemClassName = o.optNonBlank("legacy_item_class"),
                legacyItemTitleField = o.optNonBlank("legacy_title")
            )
        }
    }

    data class MineAccountMinePoints(
        val buildMethods: List<HookPoint>,
        val accountMineClass: String,
        val sectionListV2Field: String,
        val groupClass: String,
        val groupTitleField: String?,
        val groupItemListField: String,
        val itemClass: String,
        val itemTitleField: String,
        val itemIdField: String?,
        val itemUriField: String?,
        val itemVisibleField: String?,
        val itemLocalShowField: String?,
        val liveTipField: String?,
        val vipSectionRightField: String?,
        val sectionButtonField: String?
    ) {
        fun toJson(): JSONObject = JSONObject().apply {
            putHooks("build", buildMethods)
            put("account_mine", accountMineClass)
            put("sections", sectionListV2Field)
            put("group", groupClass)
            putStr("group_title", groupTitleField)
            put("group_items", groupItemListField)
            put("item", itemClass)
            put("item_title", itemTitleField)
            putStr("item_id", itemIdField)
            putStr("item_uri", itemUriField)
            putStr("item_visible", itemVisibleField)
            putStr("item_local_show", itemLocalShowField)
            putStr("live_tip", liveTipField)
            putStr("vip_section_right", vipSectionRightField)
            putStr("section_button", sectionButtonField)
        }

        companion object {
            fun fromJson(o: JSONObject): MineAccountMinePoints = MineAccountMinePoints(
                buildMethods = o.reqHooks("build"),
                accountMineClass = o.getString("account_mine"),
                sectionListV2Field = o.getString("sections"),
                groupClass = o.getString("group"),
                groupTitleField = o.optNonBlank("group_title"),
                groupItemListField = o.getString("group_items"),
                itemClass = o.getString("item"),
                itemTitleField = o.getString("item_title"),
                itemIdField = o.optNonBlank("item_id"),
                itemUriField = o.optNonBlank("item_uri"),
                itemVisibleField = o.optNonBlank("item_visible"),
                itemLocalShowField = o.optNonBlank("item_local_show"),
                liveTipField = o.optNonBlank("live_tip"),
                vipSectionRightField = o.optNonBlank("vip_section_right"),
                sectionButtonField = o.optNonBlank("section_button")
            )
        }
    }

    data class StoryFeedPoints(
        val responseItemGetters: List<HookPoint>,
        val pagerListMethods: List<HookPoint>,
        val adGetter: HookPoint?,
        val liveGetter: HookPoint?,
        val gameGetter: HookPoint?,
        val bangumiGetter: HookPoint? = null,
        val courseGetter: HookPoint? = null,
        val musicGetter: HookPoint? = null,
        val cartInfoGetter: HookPoint? = null,
        val dramaPromptGetter: HookPoint? = null,
        val seasonInfoGetter: HookPoint? = null,
        val seasonTypeGetter: HookPoint? = null
    ) {
        fun toJson(): JSONObject = JSONObject().apply {
            putHooks("responses", responseItemGetters)
            putHooks("pager", pagerListMethods)
            putHook("ad", adGetter)
            putHook("live", liveGetter)
            putHook("game", gameGetter)
            putHook("bangumi", bangumiGetter)
            putHook("course", courseGetter)
            putHook("music", musicGetter)
            putHook("cart_info", cartInfoGetter)
            putHook("drama_prompt", dramaPromptGetter)
            putHook("season_info", seasonInfoGetter)
            putHook("season_type", seasonTypeGetter)
        }

        companion object {
            fun fromJson(o: JSONObject): StoryFeedPoints = StoryFeedPoints(
                responseItemGetters = o.reqHooks("responses"),
                pagerListMethods = o.reqHooks("pager"),
                adGetter = o.optHook("ad"),
                liveGetter = o.optHook("live"),
                gameGetter = o.optHook("game"),
                bangumiGetter = o.optHook("bangumi"),
                courseGetter = o.optHook("course"),
                musicGetter = o.optHook("music"),
                cartInfoGetter = o.optHook("cart_info"),
                dramaPromptGetter = o.optHook("drama_prompt"),
                seasonInfoGetter = o.optHook("season_info"),
                seasonTypeGetter = o.optHook("season_type")
            )
        }
    }

    data class CommentSectionPoints(
        val listConstructors: List<ListConstructorPoint>,
        val locatableTagGetter: HookPoint
    ) {
        fun toJson(): JSONObject = JSONObject().apply {
            putObjs("constructors", listConstructors, ListConstructorPoint::toJson)
            putHook("tag", locatableTagGetter)
        }

        companion object {
            fun fromJson(o: JSONObject): CommentSectionPoints = CommentSectionPoints(
                listConstructors = o.reqObjs("constructors", ListConstructorPoint::fromJson),
                locatableTagGetter = o.reqHook("tag")
            )
        }
    }

    data class SplashItemSignalPoint(val role: String, val getter: HookPoint) {
        fun toJson(): JSONObject = JSONObject().put("role", role).put("getter", getter.toJson())

        companion object {
            fun fromJson(o: JSONObject): SplashItemSignalPoint = SplashItemSignalPoint(o.getString("role"), o.reqHook("getter"))
        }
    }

    data class SplashAdPoints(
        val listGetters: List<HookPoint>,
        val itemSignalGetters: List<SplashItemSignalPoint> = emptyList()
    ) {
        fun toJson(): JSONObject = JSONObject().apply {
            putHooks("getters", listGetters)
            putObjs("signals", itemSignalGetters, SplashItemSignalPoint::toJson)
        }

        companion object {
            fun fromJson(o: JSONObject): SplashAdPoints = SplashAdPoints(
                listGetters = o.reqHooks("getters"),
                itemSignalGetters = o.optObjs("signals", SplashItemSignalPoint::fromJson)
            )
        }
    }

    data class BottomBarPoints(
        val tabsGetter: HookPoint,
        val bindTabMethod: HookPoint,
        val itemClassName: String,
        val itemStringFields: List<String>
    ) {
        fun toJson(): JSONObject = JSONObject().apply {
            putHook("tabs", tabsGetter)
            putHook("bind", bindTabMethod)
            put("item", itemClassName)
            put("strings", JSONArray(itemStringFields))
        }

        companion object {
            fun fromJson(o: JSONObject): BottomBarPoints = BottomBarPoints(
                tabsGetter = o.reqHook("tabs"),
                bindTabMethod = o.reqHook("bind"),
                itemClassName = o.getString("item"),
                itemStringFields = o.reqStrs("strings")
            )
        }
    }

    data class CommentFilterPoints(
        val replyListGetters: List<HookPoint>,
        val contentGetter: HookPoint?,
        val messageGetter: HookPoint?,
        val memberGetter: HookPoint?,
        val levelGetter: HookPoint?,
        val memberV2Getter: HookPoint? = null,
        val memberV2BasicGetter: HookPoint? = null,
        val memberV2LevelGetter: HookPoint? = null,
        val topReplyGetters: List<HookPoint> = emptyList(),
        val replyDefaultInstanceGetter: HookPoint? = null,
        val atNameCountGetter: HookPoint? = null,
        val atNameMapGetter: HookPoint? = null,
        val memberNameGetter: HookPoint? = null,
        val memberMidGetter: HookPoint? = null,
        val memberV2NameGetter: HookPoint? = null,
        val memberV2MidGetter: HookPoint? = null
    ) {
        fun toJson(): JSONObject = JSONObject().apply {
            putHooks("lists", replyListGetters)
            putHook("content", contentGetter)
            putHook("message", messageGetter)
            putHook("member", memberGetter)
            putHook("level", levelGetter)
            putHook("member_v2", memberV2Getter)
            putHook("member_v2_basic", memberV2BasicGetter)
            putHook("member_v2_level", memberV2LevelGetter)
            putHooks("top_replies", topReplyGetters)
            putHook("reply_default", replyDefaultInstanceGetter)
            putHook("at_count", atNameCountGetter)
            putHook("at_map", atNameMapGetter)
            putHook("member_name", memberNameGetter)
            putHook("member_mid", memberMidGetter)
            putHook("member_v2_name", memberV2NameGetter)
            putHook("member_v2_mid", memberV2MidGetter)
        }

        companion object {
            fun fromJson(o: JSONObject): CommentFilterPoints = CommentFilterPoints(
                replyListGetters = o.reqHooks("lists"),
                contentGetter = o.optHook("content"),
                messageGetter = o.optHook("message"),
                memberGetter = o.optHook("member"),
                levelGetter = o.optHook("level"),
                memberV2Getter = o.optHook("member_v2"),
                memberV2BasicGetter = o.optHook("member_v2_basic"),
                memberV2LevelGetter = o.optHook("member_v2_level"),
                topReplyGetters = o.optHooks("top_replies"),
                replyDefaultInstanceGetter = o.optHook("reply_default"),
                atNameCountGetter = o.optHook("at_count"),
                atNameMapGetter = o.optHook("at_map"),
                memberNameGetter = o.optHook("member_name"),
                memberMidGetter = o.optHook("member_mid"),
                memberV2NameGetter = o.optHook("member_v2_name"),
                memberV2MidGetter = o.optHook("member_v2_mid")
            )
        }
    }

    data class CommentTopologyPoints(
        val mapperMethods: List<HookPoint>,
        val replyMossClassName: String,
        val methods: Map<String, HookPoint>
    ) {
        fun toJson(): JSONObject = JSONObject().apply {
            putHooks("mappers", mapperMethods)
            put("moss", replyMossClassName)
            put("methods", JSONObject().apply { methods.forEach { (k, p) -> put(k, p.toJson()) } })
        }

        fun hasRequiredMethods(): Boolean =
            mapperMethods.isNotEmpty() && mapperMethods.size <= MAX_MAPPER_METHODS &&
                REQUIRED_METHOD_KEYS.all(methods::containsKey)

        companion object {
            const val REPLY_ID = "reply.id"
            const val COMMENT_ITEM_ID = "comment_item.id"
            const val REPLY_OID = "reply.oid"
            const val REPLY_TYPE = "reply.type"
            const val REPLY_ROOT = "reply.root"
            const val REPLY_PARENT = "reply.parent"
            const val REPLY_DIALOG = "reply.dialog"
            const val REPLY_CTIME = "reply.ctime"
            const val REPLY_COUNT = "reply.count"
            const val REPLY_MID = "reply.mid"
            const val REPLY_CONTENT = "reply.content"
            const val REPLY_MEMBER = "reply.member"
            const val REPLY_MEMBER_V2 = "reply.member_v2"
            const val REPLY_PARENT_MEMBER = "reply.parent_member"
            const val REPLY_CHILDREN = "reply.children"
            const val CONTENT_MESSAGE = "content.message"
            const val MEMBER_NAME = "member.name"
            const val MEMBER_V2_BASIC = "member_v2.basic"
            const val MEMBER_BASIC_NAME = "member_basic.name"
            const val PARENT_MEMBER_NAME = "parent_member.name"
            const val PAGINATION_NEW_BUILDER = "pagination.new_builder"
            const val PAGINATION_SET_OFFSET = "pagination.set_offset"
            const val PAGINATION_BUILD = "pagination.build"
            const val DETAIL_NEW_BUILDER = "detail.new_builder"
            const val DETAIL_SET_OID = "detail.set_oid"
            const val DETAIL_SET_TYPE = "detail.set_type"
            const val DETAIL_SET_MODE = "detail.set_mode"
            const val DETAIL_SET_PAGINATION = "detail.set_pagination"
            const val DETAIL_SET_ROOT = "detail.set_root"
            const val DETAIL_SET_RPID = "detail.set_rpid"
            const val DETAIL_BUILD = "detail.build"
            const val MOSS_DETAIL = "moss.detail"
            const val DETAIL_ROOT = "detail_reply.root"
            const val DETAIL_PAGINATION = "detail_reply.pagination"
            const val PAGINATION_NEXT_OFFSET = "pagination_reply.next_offset"
            const val MAX_MAPPER_METHODS = 24

            val REQUIRED_METHOD_KEYS: Set<String> = linkedSetOf(
                REPLY_ID, COMMENT_ITEM_ID, REPLY_OID, REPLY_TYPE, REPLY_ROOT, REPLY_PARENT,
                REPLY_DIALOG, REPLY_CTIME, REPLY_COUNT, REPLY_MID, REPLY_CONTENT,
                REPLY_MEMBER_V2, REPLY_CHILDREN, CONTENT_MESSAGE,
                MEMBER_V2_BASIC, MEMBER_BASIC_NAME,
                PAGINATION_NEW_BUILDER, PAGINATION_SET_OFFSET, PAGINATION_BUILD,
                DETAIL_NEW_BUILDER, DETAIL_SET_OID, DETAIL_SET_TYPE, DETAIL_SET_MODE,
                DETAIL_SET_PAGINATION, DETAIL_SET_ROOT, DETAIL_SET_RPID, DETAIL_BUILD,
                MOSS_DETAIL, DETAIL_ROOT, DETAIL_PAGINATION, PAGINATION_NEXT_OFFSET
            )

            fun fromJson(o: JSONObject): CommentTopologyPoints {
                val methodObject = o.getJSONObject("methods")
                val methods = linkedMapOf<String, HookPoint>()
                val keys = methodObject.keys()
                while (keys.hasNext()) {
                    val key = keys.next()
                    methods[key] = HookPoint.fromJson(methodObject.getJSONObject(key))
                }
                return CommentTopologyPoints(o.reqHooks("mappers"), o.getString("moss"), methods)
            }
        }
    }

    data class CommentComposeMenuPoints(
        val bubbleRow: HookPoint? = null,
        val groupedRow: HookPoint? = null,
        val groupedItem: HookPoint? = null,
        val legacyRow: HookPoint? = null
    ) {
        fun isEmpty(): Boolean =
            bubbleRow == null && groupedRow == null && groupedItem == null && legacyRow == null

        fun isStructurallyValid(): Boolean {
            fun HookPoint?.validShape(expectedParams: IntRange): Boolean =
                this == null || (className.isNotBlank() && methodName.isNotBlank() &&
                    viewField == null && paramClassNames?.all { it.isNotBlank() } == true &&
                    paramClassNames.size in expectedParams)
            return bubbleRow.validShape(4..4) && groupedRow.validShape(7..7) &&
                groupedItem.validShape(6..6) && legacyRow.validShape(8..9)
        }

        fun toJson(): JSONObject = JSONObject().apply {
            putHook("bubble", bubbleRow)
            putHook("grouped", groupedRow)
            putHook("grouped_item", groupedItem)
            putHook("legacy", legacyRow)
        }

        companion object {
            fun fromJson(o: JSONObject): CommentComposeMenuPoints? = CommentComposeMenuPoints(
                bubbleRow = o.optHook("bubble"),
                groupedRow = o.optHook("grouped"),
                groupedItem = o.optHook("grouped_item"),
                legacyRow = o.optHook("legacy")
            ).takeIf { !it.isEmpty() && it.isStructurallyValid() }
        }
    }

    data class PlayerQualityPoints(
        val defaultQualityMethod: HookPoint?,
        val capabilitySignals: List<String> = emptyList(),
        val story: StoryQualityPoints? = null,
        val normalAutoSwitch: HookPoint? = null
    ) {
        fun toJson(): JSONObject = JSONObject().apply {
            putHook("default", defaultQualityMethod)
            put("capabilities", JSONArray(capabilitySignals))
            story?.let { put("story", it.toJson()) }
            putHook("normal_auto", normalAutoSwitch)
        }

        companion object {
            fun fromJson(o: JSONObject): PlayerQualityPoints = PlayerQualityPoints(
                defaultQualityMethod = o.optHook("default"),
                capabilitySignals = o.optStrs("capabilities"),
                story = o.optJSONObject("story")?.let(StoryQualityPoints::fromJson),
                normalAutoSwitch = o.optHook("normal_auto")
            )
        }
    }

    data class TeenagersModePoints(val onCreateMethods: List<HookPoint>) {
        fun toJson(): JSONObject = JSONObject().apply { putHooks("methods", onCreateMethods) }

        companion object {
            fun fromJson(o: JSONObject): TeenagersModePoints = TeenagersModePoints(o.reqHooks("methods"))
        }
    }

    data class CommentEmptyPagePoint(val contentGetter: HookPoint, val defaultInstanceGetter: HookPoint) {
        fun toJson(): JSONObject = JSONObject().apply {
            putHook("content", contentGetter)
            putHook("default", defaultInstanceGetter)
        }

        companion object {
            fun fromJson(o: JSONObject): CommentEmptyPagePoint = CommentEmptyPagePoint(o.reqHook("content"), o.reqHook("default"))
        }
    }

    data class CommentFollowPoints(
        val widgetStateMethods: List<HookPoint>,
        val headerBindMethods: List<HookPoint>,
        val followButtonClassName: String?
    ) {
        fun toJson(): JSONObject = JSONObject().apply {
            putHooks("widget", widgetStateMethods)
            putHooks("header", headerBindMethods)
            putStr("button", followButtonClassName)
        }

        companion object {
            fun fromJson(o: JSONObject): CommentFollowPoints = CommentFollowPoints(
                widgetStateMethods = o.reqHooks("widget"),
                headerBindMethods = o.reqHooks("header"),
                followButtonClassName = o.optNonEmpty("button")
            )
        }
    }

    data class CommentOptionalPayloadPoint(
        val presenceGetter: HookPoint,
        val contentGetter: HookPoint,
        val defaultInstanceGetter: HookPoint
    ) {
        fun toJson(): JSONObject = JSONObject().apply {
            putHook("presence", presenceGetter)
            putHook("content", contentGetter)
            putHook("default", defaultInstanceGetter)
        }

        companion object {
            fun fromJson(o: JSONObject): CommentOptionalPayloadPoint = CommentOptionalPayloadPoint(
                o.reqHook("presence"), o.reqHook("content"), o.reqHook("default")
            )
        }
    }

    data class CommentPurifyPoints(
        val urlMapGetters: List<HookPoint>,
        val emptyPageGetters: List<CommentEmptyPagePoint>,
        val voteWidgetMethods: List<HookPoint>,
        val follow: CommentFollowPoints?,
        val qoe: CommentOptionalPayloadPoint?,
        val operations: List<CommentOptionalPayloadPoint>,
        val quickReplyDialogMethods: List<HookPoint> = emptyList(),
        val urlSchemaGetters: List<HookPoint> = emptyList()
    ) {
        fun toJson(): JSONObject = JSONObject().apply {
            putHooks("urls", urlMapGetters)
            putHooks("url_schemas", urlSchemaGetters)
            putObjs("empty_pages", emptyPageGetters, CommentEmptyPagePoint::toJson)
            putHooks("vote", voteWidgetMethods)
            follow?.let { put("follow", it.toJson()) }
            qoe?.let { put("qoe", it.toJson()) }
            putObjs("operations", operations, CommentOptionalPayloadPoint::toJson)
            putHooks("quick_reply", quickReplyDialogMethods)
        }

        companion object {
            fun fromJson(o: JSONObject): CommentPurifyPoints = CommentPurifyPoints(
                urlMapGetters = o.reqHooks("urls"),
                emptyPageGetters = o.reqObjs("empty_pages", CommentEmptyPagePoint::fromJson),
                voteWidgetMethods = o.reqHooks("vote"),
                follow = if (o.has("follow")) CommentFollowPoints.fromJson(o.getJSONObject("follow")) else null,
                qoe = o.optJSONObject("qoe")?.let(CommentOptionalPayloadPoint::fromJson),
                operations = o.reqObjs("operations", CommentOptionalPayloadPoint::fromJson),
                quickReplyDialogMethods = o.optHooks("quick_reply"),
                urlSchemaGetters = o.optHooks("url_schemas")
            )
        }
    }

    data class AdaptResult(
        val biliVersionCode: Int,
        val ts: Long,
        val commentLow: HookPoint?,
        val commentHigh: HookPoint?,
        val mineEntry: MineEntryPoint?,
        val pause: PausePoints,
        val banner: BannerPoint?,
        val homeTopBar: HomeTopBarPoints?,
        val mineVip: MineVipPoint?,
        val blockUpdate: HookPoint?,
        val dynamicTabs: DynamicTabsPoint?,
        val fullNumbers: FullNumberPoints?,
        val playerPortrait: PlayerPortraitPoints?,
        val playerInteractiveOverlays: PlayerInteractiveOverlayPoints? = null,
        val pgcAutoActivityPopup: PgcAutoActivityPopupPoints? = null,
        val playerStatusBar: PlayerStatusBarPoints?,
        val homeRecommendFeed: HomeRecommendFeedPoints?,
        val videoRelate: VideoRelatePoints?,
        val homeTabs: HomeTabPoints?,
        val homeComponents: HomeComponentPoints?,
        val mineComponents: MineComponentPoints?,
        val mineAccountMine: MineAccountMinePoints? = null,
        val storyFeed: StoryFeedPoints?,
        val bottomBar: BottomBarPoints?,
        val playerQuality: PlayerQualityPoints?,
        val teenagersMode: TeenagersModePoints?,
        val commentPurify: CommentPurifyPoints?,
        val commentFilter: CommentFilterPoints?,
        val commentTopology: CommentTopologyPoints? = null,
        val commentSection: CommentSectionPoints? = null,
        val splashAds: SplashAdPoints? = null,
        val hostFingerprint: String,
        val protocolFingerprint: String,
        val diagnostics: List<AdaptDiagnostic>,
        val dexSourceFingerprint: String = DEX_SOURCE_UNAVAILABLE,
        val sponsorPlayer: SponsorPlayerClasses? = null,
        val playerSpeedSession: PlayerSpeedSessionClasses? = null,
        val playerSpeedCalculator: LongPressCalculatorPoint? = null,
        val weChatShare: WeChatShareClasses? = null,
        val commentClassicStyle: CommentClassicStylePoints? = null,
        val playerPopupPromotion: PlayerPopupPromotionPoints? = null,
        val brandSplashDecoder: HookPoint? = null,
        val followFeedStyle: FollowFeedPoints? = null,
        val startupExcluded: Set<String> = emptySet(),
        val playerSpeedMenu: PlayerSpeedMenuPoints? = null,
        val pageBoundaries: PageBoundaryPoints? = null,
        val homeChrome: Map<String, HookPoint> = emptyMap(),
        val homeChromeSemantics: HomeChromeSemanticsPoint? = null,
        val systemEnvironment: SystemEnvironmentPoints? = null,
        val commentComposeMenu: CommentComposeMenuPoints? = null,
        val kmpGrpcWireEngine: HookPoint? = null,
        val brandSplashKntrDraw: String? = null,
        val brandSplashKntrExit: String? = null,
        val brandSplashKntrPage: HookPoint? = null,
        val cloudKeyFreezeContract: String? = null,
        val privacyIgnetHttp: HookPoint? = null,
        val privacyKNeuron: String? = null,
        val guestPlayerCore: String? = null,
        val detailSpecialTagMapper: HookPoint? = null,
        val aiPlaylistDirector: String? = null,
        val followUpRecommendBodies: Map<String, String> = emptyMap(),
        val detailRelateGameComponent: String? = null,
        val commentReplyButtonOwners: Map<String, String> = emptyMap(),
        val homeRecommendEarlyLoadListener: String? = null,
        val legacyStoryDanmakuBind: HookPoint? = null,
        val playerSpeedTheseus2LongPress: Theseus2LongPressPoint? = null,
        val coverage: AdaptCoverage? = null,
        val domainRuleVersions: Map<String, Int> = emptyMap()
    ) {
        val diagnosticsById: Map<String, AdaptDiagnostic> by lazy(LazyThreadSafetyMode.PUBLICATION) {
            if (diagnostics.isEmpty()) emptyMap() else diagnostics.associateBy(AdaptDiagnostic::id)
        }

        internal fun hasPoint(family: PointFamily): Boolean = when (family) {
            PointFamily.COMMENT_LOW -> commentLow != null
            PointFamily.COMMENT_HIGH -> commentHigh != null
            PointFamily.MINE_ENTRY -> mineEntry != null
            PointFamily.PAUSE -> !pause.isEmpty()
            PointFamily.BANNER -> banner != null
            PointFamily.HOME_TOP_BAR -> homeTopBar != null
            PointFamily.MINE_VIP -> mineVip != null
            PointFamily.BLOCK_UPDATE -> blockUpdate != null
            PointFamily.DYNAMIC_TABS -> dynamicTabs != null
            PointFamily.FULL_NUMBERS -> fullNumbers != null
            PointFamily.PLAYER_PORTRAIT -> playerPortrait != null
            PointFamily.PLAYER_INTERACTIVE_OVERLAYS -> playerInteractiveOverlays != null
            PointFamily.PGC_AUTO_ACTIVITY_POPUP -> pgcAutoActivityPopup != null
            PointFamily.PLAYER_STATUS_BAR -> playerStatusBar != null
            PointFamily.HOME_RECOMMEND_FEED -> homeRecommendFeed != null
            PointFamily.VIDEO_RELATE -> videoRelate != null
            PointFamily.HOME_TABS -> homeTabs != null
            PointFamily.HOME_COMPONENTS -> homeComponents != null
            PointFamily.MINE_COMPONENTS -> mineComponents != null
            PointFamily.MINE_ACCOUNT_MINE -> mineAccountMine != null
            PointFamily.STORY_FEED -> storyFeed != null
            PointFamily.BOTTOM_BAR -> bottomBar != null
            PointFamily.PLAYER_QUALITY -> playerQuality != null
            PointFamily.TEENAGERS_MODE -> teenagersMode != null
            PointFamily.COMMENT_PURIFY -> commentPurify != null
            PointFamily.COMMENT_FILTER -> commentFilter != null
            PointFamily.COMMENT_TOPOLOGY -> commentTopology != null
            PointFamily.COMMENT_SECTION -> commentSection != null
            PointFamily.SPLASH_ADS -> splashAds != null
        }

        fun toJson(): JSONObject = AdaptResultCodec.toJson(this)
        fun isUsableWith(expectedFingerprint: String): Boolean = AdaptResultValidator.isUsableWith(this, expectedFingerprint)

        fun diagnosticSummary(): String = diagnostics.groupingBy { it.state }.eachCount().let { counts ->
            AdaptState.entries.filter { it != AdaptState.NOT_REQUESTED || (counts[it] ?: 0) > 0 }
                .joinToString(",") { "${it.name.lowercase()}=${counts[it] ?: 0}" }
        }

        private fun isStructurallyValid(): Boolean = AdaptResultValidator.isStructurallyValid(this)

        companion object {
            fun fromJson(o: JSONObject): AdaptResult? = AdaptResultCodec.fromJson(o)
        }
    }

    internal const val PLAYER_INTERACTIVE_PRESERVED_VIDEO_POINT_CLEAR =
        AdaptResultValidator.PLAYER_INTERACTIVE_PRESERVED_VIDEO_POINT_CLEAR

    internal data class PlayerInteractiveFamilySpec(
        val mossClassName: String,
        val replyClassName: String,
        val guideClassName: String,
        val clearNames: List<String>,
        val dmClassName: String? = null,
        val dmClearNames: List<String> = emptyList(),
        val diagnosticFamilyId: String = "unknown"
    )

    internal val PLAYER_INTERACTIVE_MOSS_FAMILIES = MediaQualityAndPlayerLocator.PLAYER_INTERACTIVE_MOSS_FAMILIES
    internal const val PLAYER_INTERACTIVE_DM_MOSS_CLASS = MediaQualityAndPlayerLocator.PLAYER_INTERACTIVE_DM_MOSS_CLASS
    internal const val PLAYER_INTERACTIVE_DM_REPLY_CLASS = MediaQualityAndPlayerLocator.PLAYER_INTERACTIVE_DM_REPLY_CLASS
    internal const val PLAYER_INTERACTIVE_DM_COMMAND_CLASS = MediaQualityAndPlayerLocator.PLAYER_INTERACTIVE_DM_COMMAND_CLASS
    internal const val PLAYER_INTERACTIVE_DM_REPLY_CLEAR = MediaQualityAndPlayerLocator.PLAYER_INTERACTIVE_DM_REPLY_CLEAR
    internal const val PLAYER_INTERACTIVE_DM_ACTIVITY_META_CLEAR = MediaQualityAndPlayerLocator.PLAYER_INTERACTIVE_DM_ACTIVITY_META_CLEAR

    internal fun PlayerQualityPoints.usesLegacyQualityHelper(): Boolean = MediaQualityAndPlayerLocator.usesLegacyQualityHelper(this)
    fun biliVersionCode(context: Context): Int = AdaptCacheStore.biliVersionCode(context)

    internal data class HostIdentity(val versionCode: Int, val fingerprint: String)
    internal data class SplitFileMeta(val name: String, val length: Long, val lastModified: Long)
    internal data class ParsedHostFingerprint(
        val packageName: String,
        val versionCode: Long,
        val versionName: String,
        val baseLength: Long,
        val baseLastModified: Long,
        val splitsHash: String?,
        val ruleVersion: Int
    )

    internal fun buildHostFingerprint(
        versionCode: Long,
        versionName: String,
        baseLength: Long,
        baseLastModified: Long,
        splits: Collection<SplitFileMeta> = emptyList(),
        ruleVersion: Int = ADAPTER_RULE_VERSION
    ): String = ProtocolFingerprintBuilder.buildHostFingerprint(versionCode, versionName, baseLength, baseLastModified, splits, ruleVersion)

    internal fun parseHostFingerprint(fingerprint: String): ParsedHostFingerprint? =
        ProtocolFingerprintBuilder.parseHostFingerprint(fingerprint)

    internal enum class AdaptDecision { REUSE, SUPPLEMENT_SILENTLY, ADAPT }

    internal fun adaptDecision(
        usable: AdaptResult?,
        refreshRequested: Boolean,
        coverageMissing: Set<PointFamily>,
        staleDomains: Set<AdaptDomain> = emptySet()
    ): AdaptDecision = AdaptResultMerger.adaptDecision(usable, refreshRequested, coverageMissing, staleDomains)

    internal fun verifyProtocolFingerprint(loader: ClassLoader, previous: AdaptResult): String? =
        ProtocolFingerprintBuilder.verifyProtocolFingerprint(loader, previous)

    internal fun rebindRepackedCache(
        previous: AdaptResult,
        identity: HostIdentity,
        resetTimestamp: Long,
        actualDex: String?,
        actualProtocol: String?
    ): AdaptResult? = ProtocolFingerprintBuilder.rebindRepackedCache(previous, identity, resetTimestamp, actualDex, actualProtocol)

    internal data class StartupCacheSnapshot(
        val identity: HostIdentity,
        val resetTimestamp: Long,
        val cached: AdaptResult?
    ) {
        fun usableCache(highCandidateExists: Boolean): AdaptResult? = cached?.takeIf {
            val highSatisfied = it.commentHigh != null ||
                !highCandidateExists ||
                it.coverage?.attempt(PointFamily.COMMENT_HIGH) == AdaptAssistGate.Attempt.CONCLUSIVE_MISSING
            it.ts >= resetTimestamp && it.biliVersionCode == identity.versionCode &&
                it.isUsableWith(identity.fingerprint) && highSatisfied
        }

        fun usableCache(highCandidateExists: Boolean, plan: AdaptPlan): AdaptResult? {
            val checkHigh = if (highCandidateExists && PointFamily.COMMENT_HIGH !in plan.required && cached?.coverage != null) {
                false
            } else {
                highCandidateExists
            }
            return usableCache(checkHigh)?.takeIf { AdaptPlanner.missing(it.coverage, plan).isEmpty() }
        }

        fun missingCoverage(highCandidateExists: Boolean, plan: AdaptPlan): Set<PointFamily>? =
            usableCache(highCandidateExists)?.let { AdaptPlanner.missing(it.coverage, plan) }

        internal fun isDiagnosticAttempted(id: String): Boolean {
            val value = usableCache(highCandidateExists = false) ?: return false
            val stale = AdaptDomainCatalog.staleDomains(value.domainRuleVersions)
            val active = if (stale.isEmpty()) value else value.withoutDomains(stale)
            return active.diagnosticsById[id]?.let(AdaptAssistGate::isAttemptedInCache) == true
        }
    }

    private fun isLowMemoryDevice(context: Context): Boolean = runCatching {
        val am = context.getSystemService(android.app.ActivityManager::class.java) ?: return@runCatching false
        if (am.isLowRamDevice) return@runCatching true
        val info = android.app.ActivityManager.MemoryInfo()
        am.getMemoryInfo(info)
        info.lowMemory
    }.getOrDefault(false)

    @Suppress("DEPRECATION")
    private fun readHostIdentity(context: Context): HostIdentity = ProtocolFingerprintBuilder.readHostIdentity(context)
    private fun buildHostFingerprint(context: Context): String = ProtocolFingerprintBuilder.buildHostFingerprint(context)
    internal fun readStartupCache(context: Context, resetTimestamp: Long): StartupCacheSnapshot =
        AdaptCacheStore.readStartupCache(context, resetTimestamp)
    fun cacheStatus(): String = AdaptCacheStore.cacheStatus()
    fun loadCached(context: Context?, resetTimestamp: Long): AdaptResult? = AdaptCacheStore.loadCached(context, resetTimestamp)
    internal fun mergeRuntimeWithCached(runtime: AdaptResult?, cached: AdaptResult?): AdaptResult? =
        AdaptResultMerger.mergeRuntimeWithCached(runtime, cached)
    internal fun AdaptResult.applyStartupExclusions(): AdaptResult = AdaptResultMerger.applyStartupExclusions(this)
    internal fun mergePlayerQuality(live: PlayerQualityPoints?, cached: PlayerQualityPoints?): PlayerQualityPoints? =
        AdaptResultMerger.mergePlayerQuality(live, cached)
    internal fun mergeCommentPurify(live: CommentPurifyPoints?, cached: CommentPurifyPoints?): CommentPurifyPoints? =
        AdaptResultMerger.mergeCommentPurify(live, cached)
    fun isCached(context: Context, resetTimestamp: Long): Boolean = AdaptCacheStore.isCached(context, resetTimestamp)
    fun clearCache(context: Context, modulePrefs: SharedPreferences?) = AdaptCacheStore.clearCache(context, modulePrefs)

    @androidx.annotation.WorkerThread
    private fun inspectHostDexSource(context: Context): DexSourceFingerprint.Result? = runCatching {
        val info = context.packageManager.getPackageInfo("tv.danmaku.bili", 0).applicationInfo
        val patched = com.Bilibili_Innocent_Lab.xposedmodule.runtime.noroot.NPatchRuntimeProfiles
            .read(context, "tv.danmaku.bili").markerPresent ||
            com.Bilibili_Innocent_Lab.xposedmodule.runtime.noroot.LspatchRuntimeProfiles.read(context, "tv.danmaku.bili").modern
        DexSourceFingerprint.inspect(info, File(context.codeCacheDir, "bil-host-dex"), materializeArchiveView = patched)
    }.getOrNull()

    private fun auditDexSourceAsync(context: Context, cached: AdaptResult) {
        val expected = cached.dexSourceFingerprint
        if (!dexAuditRunning.compareAndSet(false, true)) return
        val worker = Thread({
            try {
                HostThreadGuard.run("adapter.dex_audit") {
                    runCatching {
                        if (!AdaptCacheStore.cacheFile(context).exists()) {
                            AdaptCacheStore.writeCache(cached, context)
                        }
                    }.onFailure { ModernHookLog.error("[BIL] 后台适配缓存维护失败", it) }
                    if (expected == DEX_SOURCE_UNAVAILABLE) return@run
                    val actual = inspectHostDexSource(context)?.value
                    when (actual) {
                        null -> ModernHookLog.info("[BIL] DEX 指纹不可读，保留现有适配缓存")
                        expected -> Unit
                        else -> {
                            ModernHookLog.info("[BIL] 宿主 DEX 内容已变化，作废适配缓存 expected=$expected actual=$actual")
                            clearCache(context, modulePrefs = null)
                        }
                    }
                }
            } finally {
                dexAuditRunning.set(false)
            }
        }, "BIL-DexAudit").apply { isDaemon = true }
        runCatching { worker.start() }.onFailure { throwable ->
            dexAuditRunning.set(false)
            ModernHookLog.error("[BIL] DEX 缓存审计线程启动失败", throwable)
        }
    }

    internal fun mergePluginAuxiliaryDemand(
        plan: AdaptPlan,
        flags: DexFeatureFlags,
        pluginDemand: PluginAuxiliaryAdaptDemand
    ): Pair<AdaptPlan, DexFeatureFlags> {
        if (pluginDemand == PluginAuxiliaryAdaptDemand.EMPTY) return plan to flags
        val extra = linkedSetOf<PointFamily>().apply {
            addAll(pluginDemand.extraFamilies)
            if (pluginDemand.blockUpdateRequested) add(PointFamily.BLOCK_UPDATE)
            if (pluginDemand.playerQualityRequested) add(PointFamily.PLAYER_QUALITY)
            if (pluginDemand.pauseAdRequested) add(PointFamily.PAUSE)
            if (pluginDemand.commentPurifyRequested) add(PointFamily.COMMENT_PURIFY)
            if (pluginDemand.commentTopologyRequested) add(PointFamily.COMMENT_TOPOLOGY)
        }
        val mergedPlan = if (extra.isEmpty()) plan else plan.including(extra)
        val mergedFlags = flags.copy(
            blockUpdateEnabled = flags.blockUpdateEnabled || pluginDemand.blockUpdateRequested,
            playerQualityEnabled = flags.playerQualityEnabled || pluginDemand.playerQualityRequested,
            pausedAdEnabled = flags.pausedAdEnabled || pluginDemand.pauseAdRequested,
            commentQuickReplyEnabled = flags.commentQuickReplyEnabled || pluginDemand.commentPurifyRequested,
            commentTopologyEnabled = flags.commentTopologyEnabled || pluginDemand.commentTopologyRequested,
            kmpGrpcWireEnabled = flags.kmpGrpcWireEnabled || pluginDemand.kmpGrpcWireRequested || pluginDemand.commentTopologyRequested,
            homeTabsRequested = flags.homeTabsRequested || mergedPlan.needs(PointFamily.HOME_TABS)
        )
        return mergedPlan to mergedFlags
    }

    fun ensureAdapted(
        context: Context,
        classLoader: ClassLoader,
        resetTimestamp: Long,
        callback: AdaptCallback?,
        kotlinDefaultWordsEnabled: Boolean = false,
        sponsorBlockEnabled: Boolean = false,
        commentClassicStyleEnabled: Boolean = false,
        playerPopupPromotionEnabled: Boolean = false,
        brandSplashCustomEnabled: Boolean = false,
        followFeedStyleEnabled: Boolean = false,
        playerQualityEnabled: Boolean = false,
        playerSpeedMenuEnabled: Boolean = false,
        playerSpeedSessionEnabled: Boolean = false,
        playerSpeedCalculatorEnabled: Boolean = false,
        weChatShareEnabled: Boolean = false,
        searchHomeRecommendEnabled: Boolean = false,
        playerEndPageRecommendEnabled: Boolean = false,
        homeChromeEnabled: Boolean = false,
        homeChromeIconOnly: Boolean = false,
        homeTopTabCenteringEnabled: Boolean = false,
        systemEnvironmentEnabled: Boolean = false,
        blockUpdateEnabled: Boolean = false,
        commentTopologyEnabled: Boolean = false,
        kmpGrpcWireEnabled: Boolean = false,
        cloudKeyFreezeEnabled: Boolean = false,
        incognitoPrivacyEnabled: Boolean = false,
        detailSpecialTagEnabled: Boolean = false,
        commentReplyButtonEnabled: Boolean = false,
        guestBrowsingEnabled: Boolean = false,
        homeRecommendEarlyLoadEnabled: Boolean = false,
        commentQuickReplyEnabled: Boolean = false,
        pausedAdEnabled: Boolean = false,
        brandSplashSkipEnabled: Boolean = false,
        aiDeclaredVideoEnabled: Boolean = false,
        followUpRecommendEnabled: Boolean = false,
        detailRelateGameEnabled: Boolean = false,
        storyDanmakuToggleHidden: Boolean = false,
        playerSpeedLongPressEnabled: Boolean = false,
        splashAutoNightEnabled: Boolean = false
    ) = ensureAdapted(
        context, classLoader, resetTimestamp, callback, readStartupCache(context, resetTimestamp),
        kotlinDefaultWordsEnabled, sponsorBlockEnabled, commentClassicStyleEnabled, playerPopupPromotionEnabled,
        brandSplashCustomEnabled, followFeedStyleEnabled, playerQualityEnabled, playerSpeedMenuEnabled,
        playerSpeedSessionEnabled, playerSpeedCalculatorEnabled, weChatShareEnabled, searchHomeRecommendEnabled,
        playerEndPageRecommendEnabled, homeChromeEnabled, homeChromeIconOnly, homeTopTabCenteringEnabled,
        systemEnvironmentEnabled, blockUpdateEnabled, commentTopologyEnabled, kmpGrpcWireEnabled,
        cloudKeyFreezeEnabled, incognitoPrivacyEnabled, detailSpecialTagEnabled, commentReplyButtonEnabled,
        guestBrowsingEnabled, homeRecommendEarlyLoadEnabled, commentQuickReplyEnabled, pausedAdEnabled,
        brandSplashSkipEnabled, aiDeclaredVideoEnabled, followUpRecommendEnabled, detailRelateGameEnabled,
        storyDanmakuToggleHidden, playerSpeedLongPressEnabled, splashAutoNightEnabled
    )

    internal fun ensureAdapted(
        context: Context,
        classLoader: ClassLoader,
        resetTimestamp: Long,
        callback: AdaptCallback?,
        startupCache: StartupCacheSnapshot,
        kotlinDefaultWordsEnabled: Boolean = false,
        sponsorBlockEnabled: Boolean = false,
        commentClassicStyleEnabled: Boolean = false,
        playerPopupPromotionEnabled: Boolean = false,
        brandSplashCustomEnabled: Boolean = false,
        followFeedStyleEnabled: Boolean = false,
        playerQualityEnabled: Boolean = false,
        playerSpeedMenuEnabled: Boolean = false,
        playerSpeedSessionEnabled: Boolean = false,
        playerSpeedCalculatorEnabled: Boolean = false,
        weChatShareEnabled: Boolean = false,
        searchHomeRecommendEnabled: Boolean = false,
        playerEndPageRecommendEnabled: Boolean = false,
        homeChromeEnabled: Boolean = false,
        homeChromeIconOnly: Boolean = false,
        homeTopTabCenteringEnabled: Boolean = false,
        systemEnvironmentEnabled: Boolean = false,
        blockUpdateEnabled: Boolean = false,
        commentTopologyEnabled: Boolean = false,
        kmpGrpcWireEnabled: Boolean = false,
        cloudKeyFreezeEnabled: Boolean = false,
        incognitoPrivacyEnabled: Boolean = false,
        detailSpecialTagEnabled: Boolean = false,
        commentReplyButtonEnabled: Boolean = false,
        guestBrowsingEnabled: Boolean = false,
        homeRecommendEarlyLoadEnabled: Boolean = false,
        commentQuickReplyEnabled: Boolean = false,
        pausedAdEnabled: Boolean = false,
        brandSplashSkipEnabled: Boolean = false,
        aiDeclaredVideoEnabled: Boolean = false,
        followUpRecommendEnabled: Boolean = false,
        detailRelateGameEnabled: Boolean = false,
        storyDanmakuToggleHidden: Boolean = false,
        playerSpeedLongPressEnabled: Boolean = false,
        splashAutoNightEnabled: Boolean = false,
        plan: AdaptPlan = AdaptPlan.full(),
        pluginDemand: PluginAuxiliaryAdaptDemand = PluginAuxiliaryAdaptDemand.EMPTY
    ) {
        val baseAdaptPlan = plan.including(buildSet {
            if (blockUpdateEnabled) add(PointFamily.BLOCK_UPDATE)
            if (playerQualityEnabled) add(PointFamily.PLAYER_QUALITY)
            if (commentTopologyEnabled) add(PointFamily.COMMENT_TOPOLOGY)
            if (commentQuickReplyEnabled) add(PointFamily.COMMENT_PURIFY)
            if (pausedAdEnabled) add(PointFamily.PAUSE)
        })
        val baseFeatureFlags = DexFeatureFlags(
            kotlinDefaultWordsEnabled, sponsorBlockEnabled, commentClassicStyleEnabled, playerPopupPromotionEnabled,
            brandSplashCustomEnabled, followFeedStyleEnabled, playerQualityEnabled, playerSpeedMenuEnabled,
            playerSpeedSessionEnabled, playerSpeedCalculatorEnabled, weChatShareEnabled, searchHomeRecommendEnabled,
            playerEndPageRecommendEnabled, homeChromeEnabled, homeChromeIconOnly, homeTopTabCenteringEnabled,
            systemEnvironmentEnabled, blockUpdateEnabled, commentTopologyEnabled, kmpGrpcWireEnabled,
            cloudKeyFreezeEnabled, incognitoPrivacyEnabled, detailSpecialTagEnabled, commentReplyButtonEnabled,
            guestBrowsingEnabled, homeRecommendEarlyLoadEnabled, commentQuickReplyEnabled, pausedAdEnabled,
            brandSplashSkipEnabled, aiDeclaredVideoEnabled, followUpRecommendEnabled, detailRelateGameEnabled,
            storyDanmakuToggleHidden, playerSpeedLongPressEnabled, splashAutoNightEnabled,
            homeTabsRequested = baseAdaptPlan.needs(PointFamily.HOME_TABS)
        )
        val (adaptPlan, featureFlags) = mergePluginAuxiliaryDemand(baseAdaptPlan, baseFeatureFlags, pluginDemand)
        val startup = if (startupCache.resetTimestamp == resetTimestamp.coerceAtLeast(0L)) {
            startupCache
        } else {
            readStartupCache(context, resetTimestamp)
        }
        val vc = startup.identity.versionCode
        val highCandidateExists = CommentLocator.COMMENT_HIGH_CANDIDATES.any { KavaMemberLookup.hasClass(classLoader, it) }
        val usable = startup.usableCache(highCandidateExists)
        val staleDomains = usable?.let { AdaptDomainCatalog.staleDomains(it.domainRuleVersions) }.orEmpty()
        val effectiveUsable = usable?.let { if (staleDomains.isEmpty()) it else it.withoutDomains(staleDomains) }
        val rawPopupHistory = startup.usableCache(highCandidateExists = false)
        val popupHistory = rawPopupHistory?.let {
            val stale = AdaptDomainCatalog.staleDomains(it.domainRuleVersions)
            if (stale.isEmpty()) it else it.withoutDomains(stale)
        }
        val coverageMissing = if (effectiveUsable != null) AdaptPlanner.missing(effectiveUsable.coverage, adaptPlan) else emptySet()
        fun runAdaptWithHistory(history: AdaptResult?, dexSource: DexSourceFingerprint.Result?): AdaptResult? =
            adapt(
                context, classLoader, featureFlags, AssistHistory.of(history),
                adaptPlan, history, dexSource, vc, startup.identity.fingerprint
            )
        fun requiresFeatureRefresh(value: AdaptResult): Boolean =
            DexFeatureRegistry.requiresFeatureRefresh(DexFeatureRefreshContext(classLoader, vc, featureFlags), value)
        val refreshRequested = effectiveUsable?.let(::requiresFeatureRefresh) ?: false
        val cached = usable?.takeUnless { refreshRequested || coverageMissing.isNotEmpty() || staleDomains.isNotEmpty() }
        if (cached != null) {
            auditDexSourceAsync(context, cached)
            return
        }
        if (!adaptationRunning.compareAndSet(false, true)) {
            ModernHookLog.info("[BIL] 版本适配已在本进程运行，跳过重复请求")
            return
        }
        val silentSupplement = adaptDecision(usable, refreshRequested, coverageMissing, staleDomains) == AdaptDecision.SUPPLEMENT_SILENTLY
        ModernHookLog.info(
            "[BIL] 版本适配启动 vc=$vc cached=${startup.cached != null} " +
                "cacheStatus=${AdaptCacheStore.cacheStatus()} plan=$adaptPlan " +
                "missing=${coverageMissing.size} stale=${staleDomains.size} silent=$silentSupplement"
        )
        val worker = Thread({
            var result: AdaptResult? = null
            var persisted = false
            var startedNotified = false
            var runSilent = silentSupplement
            try {
                HostThreadGuard.run("adapter.adapt_worker") {
                    var adaptHistory: AdaptResult? = popupHistory
                    val dexSource by lazy(LazyThreadSafetyMode.NONE) { inspectHostDexSource(context) }
                    val repacked = if (startup.cached == null) {
                        AdaptCacheStore.readRawCacheCandidates(context, resetTimestamp).firstNotNullOfOrNull { previous ->
                            val actualProtocol = verifyProtocolFingerprint(classLoader, previous)
                            rebindRepackedCache(previous, startup.identity, resetTimestamp, dexSource?.value, actualProtocol)
                        }?.let { candidate ->
                            val reboundStale = AdaptDomainCatalog.staleDomains(candidate.domainRuleVersions)
                            val reboundStripped = if (reboundStale.isEmpty()) candidate else candidate.withoutDomains(reboundStale)
                            val reboundUsable = StartupCacheSnapshot(startup.identity, resetTimestamp.coerceAtLeast(0L), reboundStripped)
                                .usableCache(highCandidateExists)
                            val reboundCoverageMissing = reboundUsable?.let { AdaptPlanner.missing(reboundStripped.coverage, adaptPlan) }.orEmpty()
                            val reboundRefresh = reboundUsable?.let(::requiresFeatureRefresh) ?: false
                            if (reboundUsable != null && reboundStale.isEmpty() && !reboundRefresh && reboundCoverageMissing.isEmpty()) {
                                runSilent = true
                                AdaptCacheStore.recordCacheStatus("dex-content-rebound")
                                ModernHookLog.info("[BIL] 宿主 DEX 与协议指纹一致，静默复用适配缓存 dex=${candidate.dexSourceFingerprint}")
                                candidate
                            } else {
                                adaptHistory = reboundStripped
                                runSilent = adaptDecision(reboundUsable, reboundRefresh, reboundCoverageMissing, reboundStale) ==
                                    AdaptDecision.SUPPLEMENT_SILENTLY
                                AdaptCacheStore.recordCacheStatus("dex-content-rebound-incremental")
                                ModernHookLog.info(
                                    "[BIL] 宿主 DEX 与协议指纹一致，按增量历史补适配 stale=${reboundStale.size} missing=${reboundCoverageMissing.size} silent=$runSilent"
                                )
                                null
                            }
                        }
                    } else null
                    result = repacked ?: run {
                        if (!runSilent) {
                            startedNotified = true
                            runCatching { callback?.onAdaptStarted() }
                        }
                        runCatching { runAdaptWithHistory(adaptHistory, dexSource) }.getOrNull()
                    }
                    result?.let { adapted ->
                        val fileWritten = AdaptCacheStore.writeCache(adapted, context)
                        if (!fileWritten) ModernHookLog.error("[BIL] 版本适配文件缓存写入失败")
                        val prefsWritten = runCatching {
                            AdaptCacheStore.prefs(context).edit()
                                .putInt(AdaptCacheStore.KEY_ADAPTED_VERSION, adapted.biliVersionCode)
                                .putString(AdaptCacheStore.KEY_ADAPT_RESULT, adapted.toJson().toString())
                                .apply()
                            true
                        }.onFailure { ModernHookLog.error("[BIL] 版本适配 prefs 缓存写入失败", it) }.getOrDefault(false)
                        persisted = fileWritten || prefsWritten
                    }
                }
            } finally {
                val succeeded = result != null && persisted
                adaptationRunning.set(false)
                if (startedNotified || (!succeeded && !runSilent)) {
                    runCatching { callback?.onAdaptFinished(succeeded) }
                } else {
                    runCatching { callback?.onSilentCacheReady(succeeded) }
                }
                ModernHookLog.info(
                    "[BIL] 版本适配${if (result != null) "完成" else "失败"} " +
                        "v=${result?.biliVersionCode} low=${result?.commentLow} high=${result?.commentHigh} " +
                        "dex=${result?.dexSourceFingerprint} protocol=${result?.protocolFingerprint} " +
                        "diag=${result?.diagnosticSummary()}"
                )
            }
        }, "BIL-VersionAdapter").apply { isDaemon = true }
        runCatching { worker.start() }.onFailure { throwable ->
            adaptationRunning.set(false)
            if (silentSupplement) runCatching { callback?.onSilentCacheReady(false) }
            else runCatching { callback?.onAdaptFinished(false) }
            ModernHookLog.error("[BIL] 版本适配线程启动失败", throwable)
        }
    }

    fun quickLocate(loader: ClassLoader): AdaptResult? = quickLocate(loader, AdaptPlan.full())

    internal fun quickLocate(
        loader: ClassLoader,
        plan: AdaptPlan,
        observer: LocateObserver? = null,
        hostVersionCode: Int? = null
    ): AdaptResult? = quickLocatePlanned(loader, plan, observer, emptySet(), hostVersionCode)

    private val STARTUP_FAMILY_MAPPING = mapOf(
        StartupAdapterPlan.Family.DYNAMIC_TABS to PointFamily.DYNAMIC_TABS,
        StartupAdapterPlan.Family.FULL_NUMBERS to PointFamily.FULL_NUMBERS,
        StartupAdapterPlan.Family.PLAYER_PORTRAIT to PointFamily.PLAYER_PORTRAIT,
        StartupAdapterPlan.Family.PLAYER_INTERACTIVE to PointFamily.PLAYER_INTERACTIVE_OVERLAYS,
        StartupAdapterPlan.Family.PGC_POPUP to PointFamily.PGC_AUTO_ACTIVITY_POPUP,
        StartupAdapterPlan.Family.PLAYER_STATUS_BAR to PointFamily.PLAYER_STATUS_BAR,
        StartupAdapterPlan.Family.PLAYER_QUALITY to PointFamily.PLAYER_QUALITY,
        StartupAdapterPlan.Family.TEENAGERS to PointFamily.TEENAGERS_MODE,
        StartupAdapterPlan.Family.COMMENT_PURIFY to PointFamily.COMMENT_PURIFY,
        StartupAdapterPlan.Family.COMMENT_FILTER to PointFamily.COMMENT_FILTER,
        StartupAdapterPlan.Family.COMMENT_TOPOLOGY to PointFamily.COMMENT_TOPOLOGY,
        StartupAdapterPlan.Family.COMMENT_SECTION to PointFamily.COMMENT_SECTION,
        StartupAdapterPlan.Family.SPLASH to PointFamily.SPLASH_ADS,
        StartupAdapterPlan.Family.VIDEO_RELATE to PointFamily.VIDEO_RELATE
    )

    internal fun quickLocateForStartup(
        loader: ClassLoader,
        excluded: Set<String>,
        plan: AdaptPlan = AdaptPlan.full(),
        observer: LocateObserver? = null,
        allowPruneRequested: Boolean = true,
        hostVersionCode: Int? = null
    ): AdaptResult? {
        val names = STARTUP_FAMILY_MAPPING.keys.associateBy { it.name }
        val valid = if (excluded.all { it in names }) excluded else emptySet()
        val requestedOmissions = valid.mapNotNull { names[it]?.let(STARTUP_FAMILY_MAPPING::get) }
            .filterTo(linkedSetOf()) { allowPruneRequested || !plan.needs(it) }
        val required = AdaptPlanCatalog.closure((plan.required - requestedOmissions) + plan.always)
        val effectiveExcluded = valid.filterTo(linkedSetOf()) { name -> STARTUP_FAMILY_MAPPING.getValue(names.getValue(name)) !in required }
        return quickLocatePlanned(loader, AdaptPlan(plan.configRevision, required, plan.always), observer, effectiveExcluded, hostVersionCode)
    }

    private fun quickLocatePlanned(
        loader: ClassLoader,
        plan: AdaptPlan,
        observer: LocateObserver?,
        excluded: Set<String>,
        hostVersionCode: Int?
    ): AdaptResult? = KavaMemberLookup.withLookupBatch(loader) {
        val locators = SyncLocatorRun(plan, observer, traceStartup = true)
        val draft = AdaptResultDraft(
            commentLow = locators.locate(PointFamily.COMMENT_LOW) { locateCommentLow(loader) },
            commentHigh = locators.locate(PointFamily.COMMENT_HIGH) { locateCommentHigh(loader) },
            mineEntry = locators.locate(PointFamily.MINE_ENTRY) { locateMineEntry(loader) },
            pause = locators.locate<PausePoints>(PointFamily.PAUSE, found = { !it.isEmpty() }) { locatePausePoints(loader) }
                ?: EMPTY_PAUSE_POINTS,
            banner = locators.locate(PointFamily.BANNER) { locateBanner(loader) },
            homeTopBar = locators.locate(PointFamily.HOME_TOP_BAR) { locateHomeTopBar(loader) },
            mineVip = locators.locate(PointFamily.MINE_VIP) { locateMineVip(loader) },
            blockUpdate = locators.locate(PointFamily.BLOCK_UPDATE) { locateBlockUpdate(loader, hostVersionCode) },
            dynamicTabs = locators.locate(PointFamily.DYNAMIC_TABS) { locateDynamicTabs(loader) },
            fullNumbers = locators.locate(PointFamily.FULL_NUMBERS) { locateFullNumbers(loader) },
            playerPortrait = locators.locate(PointFamily.PLAYER_PORTRAIT) { locatePlayerPortrait(loader) },
            playerInteractiveOverlays = locators.locate(PointFamily.PLAYER_INTERACTIVE_OVERLAYS) { locatePlayerInteractiveOverlays(loader) },
            pgcAutoActivityPopup = locators.locate(PointFamily.PGC_AUTO_ACTIVITY_POPUP) { locatePgcAutoActivityPopup(loader) },
            playerStatusBar = locators.locate(PointFamily.PLAYER_STATUS_BAR) { locatePlayerStatusBar(loader) },
            homeRecommendFeed = locators.locate(PointFamily.HOME_RECOMMEND_FEED) { locateHomeRecommendFeed(loader) },
            videoRelate = locators.locate(PointFamily.VIDEO_RELATE) { locateVideoRelate(loader) },
            homeTabs = locators.locate(PointFamily.HOME_TABS) { locateHomeTabs(loader) },
            homeComponents = locators.locate(PointFamily.HOME_COMPONENTS) { locateHomeComponents(loader) },
            mineAccountMine = locators.locate(PointFamily.MINE_ACCOUNT_MINE) { locateMineAccountMinePoints(loader) },
            storyFeed = locators.locate(PointFamily.STORY_FEED) { locateStoryFeed(loader) },
            bottomBar = locators.locate(PointFamily.BOTTOM_BAR) { locateBottomBar(loader) },
            playerQuality = locators.locate(PointFamily.PLAYER_QUALITY) { locateDefaultVideoQuality(loader, hostVersionCode = hostVersionCode) },
            teenagersMode = locators.locate(PointFamily.TEENAGERS_MODE) { locateTeenagersMode(loader) },
            commentPurify = locators.locate(PointFamily.COMMENT_PURIFY) { locateCommentPurify(loader) },
            commentFilter = locators.locate(PointFamily.COMMENT_FILTER) { locateCommentFilter(loader) },
            commentSection = locators.locate(PointFamily.COMMENT_SECTION) { locateCommentSection(loader) },
            splashAds = locators.locate(PointFamily.SPLASH_ADS) { locateSplashAds(loader) }
        )
        draft.mineComponents = locators.locate(PointFamily.MINE_COMPONENTS) { locateMineComponents(loader, draft.mineEntry) }
        val commentTopologyOutcome = locators.locate<CommentTopologyLocateOutcome>(
            PointFamily.COMMENT_TOPOLOGY, found = { it.points != null }
        ) { locateCommentTopologyWithDiagnostic(loader, hostVersionCode = hostVersionCode ?: 0) }
        draft.commentTopology = commentTopologyOutcome?.points
        val preliminary = draft.build()
        if (excluded.isEmpty() && PointFamily.entries.none { preliminary.hasPoint(it) }) return@withLookupBatch null
        val protocolFingerprint = StartupTrace.measure("adapter.protocol") {
            ProtocolFingerprintBuilder.buildProtocolStructureFingerprint(
                loader, draft.homeRecommendFeed, draft.videoRelate, draft.commentFilter,
                draft.playerQuality, draft.splashAds, draft.mineAccountMine
            )
        }
        draft.hostFingerprint = "runtime-no-context|rules=$ADAPTER_RULE_VERSION"
        draft.protocolFingerprint = protocolFingerprint.value
        draft.coverage = locators.coverage()
        draft.startupExcluded = excluded
        val located = draft.build()
        val quickLocatePlaceholders = listOf(
            DEX_ASSIST_BLOCK_UPDATE_ID,
            DEX_ASSIST_COMMENT_TOPOLOGY_ID,
            DEX_ASSIST_PLAYER_QUALITY_ID,
            KotlinDefaultWordsLocator.DIAGNOSTIC,
            BrandSplashDecoderAdapter.DIAGNOSTIC,
            FollowFeedAdapter.DIAGNOSTIC,
            StoryQualityLocator.DIAGNOSTIC
        ).map { AdaptDiagnostic(it, AdaptState.NOT_APPLICABLE, "quick-locate") } +
            PlayerPopupPromotionAdapter.Family.entries.map { AdaptDiagnostic(it.diagnostic, AdaptState.NOT_APPLICABLE, "quick-locate") }
        located.copy(
            diagnostics = buildDiagnostics(
                loader, plan, null, located, commentTopologyOutcome?.failureDetail.orEmpty(), hostVersionCode
            ) + protocolFingerprint.toDiagnostic(plan) + quickLocatePlaceholders
        ).applyStartupExclusions()
    }

    private val EMPTY_PAUSE_POINTS = MediaQualityAndPlayerLocator.EMPTY_PAUSE_POINTS

    internal fun locateArchiveContracts(
        context: Context,
        loader: ClassLoader,
        source: DexSourceFingerprint.Result?,
        versionCode: Int,
        fingerprint: String,
        flags: DexFeatureFlags,
        observeMineQuery: ((Boolean, DexAssistResult?) -> Unit)? = null
    ): AdaptResult? = adapt(
        context, loader, flags, dexSource = source, vc = versionCode,
        hostFingerprint = fingerprint, observeMineQuery = observeMineQuery
    )

    /**
     * 后台全量/增量适配主流程：
     * 1. 按 [plan] 执行 29 个同步家族定位或沿用缓存；
     * 2. 结合 3 类 `AdaptAssistGate` 兜底与 [DexFeatureRegistry.planAll] 生成统一单会话查询集；
     * 3. 一次 `DexAssistSession` 后由 [DexFeatureRegistry.executeAll] 完成全部 37 项 DEX 特性落位与诊断生成。
     */
    private fun adapt(
        context: Context,
        loader: ClassLoader,
        flags: DexFeatureFlags = DexFeatureFlags(),
        assistHistory: AssistHistory = AssistHistory.EMPTY,
        plan: AdaptPlan = AdaptPlan.full(),
        previous: AdaptResult? = null,
        dexSource: DexSourceFingerprint.Result? = null,
        vc: Int = 0,
        hostFingerprint: String? = null,
        observeMineQuery: ((Boolean, DexAssistResult?) -> Unit)? = null
    ): AdaptResult? = KavaMemberLookup.withLookupBatch(loader) {
        val blockUpdateEnabled = flags.blockUpdateEnabled
        val playerQualityEnabled = flags.playerQualityEnabled
        val commentTopologyEnabled = flags.commentTopologyEnabled
        val resolvedHostFingerprint = hostFingerprint ?: buildHostFingerprint(context)
        ModernHookLog.info(
            "[BIL] DEX source count=${dexSource?.dexEntryCount ?: 0}, " +
                "isolated=${dexSource?.codePaths?.all { File(it).parentFile?.name == "bil-host-dex" } == true}"
        )
        val locators = SyncLocatorRun(plan)
        val previousCoverage = previous?.coverage ?: AdaptCoverage.EMPTY
        fun <T> sync(family: PointFamily, prior: T?, found: (T) -> Boolean = { true }, block: () -> T?): T? =
            locators.locateOrCarry(family, prior, previousCoverage, found, block)

        val draft = AdaptResultDraft(
            biliVersionCode = vc,
            ts = System.currentTimeMillis(),
            commentLow = sync(PointFamily.COMMENT_LOW, previous?.commentLow) { locateCommentLow(loader) },
            commentHigh = sync(PointFamily.COMMENT_HIGH, previous?.commentHigh) { locateCommentHigh(loader) },
            mineEntry = sync(PointFamily.MINE_ENTRY, previous?.mineEntry) { locateMineEntry(loader) },
            pause = sync<PausePoints>(PointFamily.PAUSE, previous?.pause, found = { !it.isEmpty() }) { locatePausePoints(loader) }
                ?: EMPTY_PAUSE_POINTS,
            banner = sync(PointFamily.BANNER, previous?.banner) { locateBanner(loader) },
            homeTopBar = sync(PointFamily.HOME_TOP_BAR, previous?.homeTopBar) { locateHomeTopBar(loader) },
            mineVip = sync(PointFamily.MINE_VIP, previous?.mineVip) { locateMineVip(loader) },
            dynamicTabs = sync(PointFamily.DYNAMIC_TABS, previous?.dynamicTabs) { locateDynamicTabs(loader) },
            fullNumbers = sync(PointFamily.FULL_NUMBERS, previous?.fullNumbers) { locateFullNumbers(loader) },
            playerPortrait = sync(PointFamily.PLAYER_PORTRAIT, previous?.playerPortrait) { locatePlayerPortrait(loader) },
            playerInteractiveOverlays = sync(PointFamily.PLAYER_INTERACTIVE_OVERLAYS, previous?.playerInteractiveOverlays) {
                locatePlayerInteractiveOverlays(loader)
            },
            pgcAutoActivityPopup = sync(PointFamily.PGC_AUTO_ACTIVITY_POPUP, previous?.pgcAutoActivityPopup) {
                locatePgcAutoActivityPopup(loader)
            },
            playerStatusBar = sync(PointFamily.PLAYER_STATUS_BAR, previous?.playerStatusBar) { locatePlayerStatusBar(loader) },
            homeRecommendFeed = sync(PointFamily.HOME_RECOMMEND_FEED, previous?.homeRecommendFeed) { locateHomeRecommendFeed(loader) },
            videoRelate = sync(PointFamily.VIDEO_RELATE, previous?.videoRelate) { locateVideoRelate(loader) },
            homeTabs = sync(PointFamily.HOME_TABS, previous?.homeTabs) { locateHomeTabs(loader) },
            homeComponents = sync(PointFamily.HOME_COMPONENTS, previous?.homeComponents) { locateHomeComponents(loader) },
            storyFeed = sync(PointFamily.STORY_FEED, previous?.storyFeed) { locateStoryFeed(loader) },
            bottomBar = sync(PointFamily.BOTTOM_BAR, previous?.bottomBar) { locateBottomBar(loader) },
            teenagersMode = sync(PointFamily.TEENAGERS_MODE, previous?.teenagersMode) { locateTeenagersMode(loader) },
            commentPurify = sync(PointFamily.COMMENT_PURIFY, previous?.commentPurify) { locateCommentPurify(loader) },
            commentFilter = sync(PointFamily.COMMENT_FILTER, previous?.commentFilter) { locateCommentFilter(loader) },
            commentSection = sync(PointFamily.COMMENT_SECTION, previous?.commentSection) { locateCommentSection(loader) },
            splashAds = sync(PointFamily.SPLASH_ADS, previous?.splashAds) { locateSplashAds(loader) },
            hostFingerprint = resolvedHostFingerprint,
            dexSourceFingerprint = dexSource?.value ?: DEX_SOURCE_UNAVAILABLE,
            domainRuleVersions = VersionAdapterContract.DOMAIN_RULE_VERSIONS
        )
        draft.mineComponents = sync(PointFamily.MINE_COMPONENTS, previous?.mineComponents) { locateMineComponents(loader, draft.mineEntry) }

        val directBlockUpdate = locators.locate(PointFamily.BLOCK_UPDATE) { locateBlockUpdate(loader, vc) }
        val directMineAccount by lazy(LazyThreadSafetyMode.NONE) {
            MineAndHomeUiLocator.locateMineAccountMinePoints(loader, previous?.mineAccountMine?.buildMethods?.singleOrNull())
        }
        val mineMenuPlanned = plan.needs(PointFamily.MINE_ACCOUNT_MINE) && directMineAccount == null &&
            MineAndHomeUiLocator.ambiguousModuleMenu(loader)
        val directPlayerQuality = locators.locate(PointFamily.PLAYER_QUALITY) { locateDefaultVideoQuality(loader, hostVersionCode = vc) }
        val directTopologyOutcome = locators.locate<CommentTopologyLocateOutcome>(
            PointFamily.COMMENT_TOPOLOGY, found = { it.points != null }
        ) { locateCommentTopologyWithDiagnostic(loader, hostVersionCode = vc) } ?: CommentTopologyLocateOutcome(null, PLAN_NOT_REQUESTED)

        val playerQualityNeedsAssist = directPlayerQuality?.defaultQualityMethod == null || directPlayerQuality.usesLegacyQualityHelper()
        val blockUpdatePlanned = AdaptAssistGate.needsQuery(blockUpdateEnabled, assistHistory.blockUpdate != null,
            assistHistory.attempt(AdaptAssistGate.Family.BLOCK_UPDATE)) { directBlockUpdate != null }
        val playerQualityPlanned = AdaptAssistGate.needsQuery(playerQualityEnabled, assistHistory.hasAssistedQuality,
            assistHistory.attempt(AdaptAssistGate.Family.PLAYER_QUALITY)) { !playerQualityNeedsAssist }
        val topologyPlanned = AdaptAssistGate.needsQuery(commentTopologyEnabled, assistHistory.commentTopology != null,
            assistHistory.attempt(AdaptAssistGate.Family.COMMENT_TOPOLOGY)) { directTopologyOutcome.points != null }

        val adaptCtx = DexAdaptContext(
            loader = loader,
            hostVersionCode = vc,
            flags = flags,
            plan = plan,
            previous = previous,
            draft = draft,
            attemptedPredicate = AdaptAssistGate::isConclusiveMissing,
            directPlayerQuality = directPlayerQuality
        )
        val dexPlanBundle = DexFeatureRegistry.planAll(adaptCtx)

        val dexAssist = dexSource?.let { source ->
            DexAssistSession(
                engine = DexAssistAttemptGuard(
                    marker = AdaptCacheStore.dexAssistMarkerFile(context),
                    key = "$resolvedHostFingerprint|drv=${VersionAdapterContract.domainRulesSignature()}",
                    delegate = DexMeguvizAssistEngine,
                    maxAttempts = DexAssistAttemptGuard.TIERED_MAX_ATTEMPTS,
                    isLowMemory = { isLowMemoryDevice(context) }
                ),
                codePaths = source.codePaths,
                classLoader = loader,
                planned = buildSet {
                    if (blockUpdatePlanned) add(DexAssistQuery.BLOCK_UPDATE)
                    if (mineMenuPlanned) add(DexAssistQuery.MINE_MODULE_MENU_BUILDER)
                    if (playerQualityPlanned) add(DexAssistQuery.PLAYER_DEFAULT_QUALITY)
                    if (topologyPlanned) add(DexAssistQuery.COMMENT_REPLY_MAPPER)
                    addAll(dexPlanBundle.queries)
                }
            )
        }

        val blockUpdateAssist = when {
            blockUpdatePlanned -> locateBlockUpdateByDex(loader, dexAssist)
            directBlockUpdate != null -> BlockUpdateDexAssist(null, AdaptDiagnostic(DEX_ASSIST_BLOCK_UPDATE_ID, AdaptState.NOT_APPLICABLE, "block-update:not-required"))
            else -> BlockUpdateDexAssist(
                point = assistHistory.blockUpdate,
                diagnostic = AdaptAssistGate.skippedDiagnostic(
                    AdaptAssistGate.Family.BLOCK_UPDATE, blockUpdateEnabled,
                    assistHistory.diagnostic(AdaptAssistGate.Family.BLOCK_UPDATE),
                    assistHistory.attempt(AdaptAssistGate.Family.BLOCK_UPDATE)
                )
            )
        }
        draft.blockUpdate = directBlockUpdate ?: blockUpdateAssist.point

        draft.mineAccountMine = sync(PointFamily.MINE_ACCOUNT_MINE, previous?.mineAccountMine) {
            locateMineAccountMinePoints(loader, directMineAccount, dexAssist.takeIf { mineMenuPlanned })
        }
        observeMineQuery?.invoke(mineMenuPlanned, if (mineMenuPlanned) dexAssist?.result(DexAssistQuery.MINE_MODULE_MENU_BUILDER) else null)

        val playerQualityAssist = when {
            playerQualityPlanned -> locatePlayerQualityByDex(loader, dexAssist)
            !playerQualityNeedsAssist -> PlayerQualityDexAssist(null, playerQualityAssistDiagnostic(AdaptState.NOT_APPLICABLE, "not-required"))
            else -> PlayerQualityDexAssist(
                null,
                AdaptAssistGate.skippedDiagnostic(
                    AdaptAssistGate.Family.PLAYER_QUALITY, playerQualityEnabled,
                    assistHistory.diagnostic(AdaptAssistGate.Family.PLAYER_QUALITY),
                    assistHistory.attempt(AdaptAssistGate.Family.PLAYER_QUALITY)
                )
            )
        }
        val carriedQuality = if (playerQualityNeedsAssist && !playerQualityPlanned) assistHistory.assistedQuality else null
        draft.playerQuality = playerQualityAssist.method?.let { locateDefaultVideoQuality(loader, assisted = it) }
            ?: carriedQuality
            ?: directPlayerQuality

        val topologyAssist = when {
            topologyPlanned -> locateCommentTopologyMapperByDex(loader, dexAssist)
            directTopologyOutcome.points != null -> CommentTopologyDexAssist(emptyList(), commentTopologyAssistDiagnostic(AdaptState.NOT_APPLICABLE, "not-required"))
            else -> CommentTopologyDexAssist(
                emptyList(),
                AdaptAssistGate.skippedDiagnostic(
                    AdaptAssistGate.Family.COMMENT_TOPOLOGY, commentTopologyEnabled,
                    assistHistory.diagnostic(AdaptAssistGate.Family.COMMENT_TOPOLOGY),
                    assistHistory.attempt(AdaptAssistGate.Family.COMMENT_TOPOLOGY)
                )
            )
        }
        val commentTopologyOutcome = if (topologyAssist.mapperMethods.isEmpty()) {
            directTopologyOutcome
        } else {
            locateCommentTopologyWithDiagnostic(loader, topologyAssist.mapperMethods, hostVersionCode = vc)
        }
        draft.commentTopology = commentTopologyOutcome.points ?: if (topologyPlanned) null else assistHistory.commentTopology

        val dexDiagnostics = mutableListOf<AdaptDiagnostic>()
        DexFeatureRegistry.executeAll(adaptCtx, dexAssist, dexPlanBundle, draft, dexDiagnostics)

        val preliminary = draft.build()
        if (PointFamily.entries.none { preliminary.hasPoint(it) } && !anyHostCandidateClassExists(loader)) {
            return@withLookupBatch null
        }
        val protocolFingerprint = ProtocolFingerprintBuilder.buildProtocolStructureFingerprint(
            loader, draft.homeRecommendFeed, draft.videoRelate, draft.commentFilter,
            draft.playerQuality, draft.splashAds, draft.mineAccountMine
        )
        draft.protocolFingerprint = protocolFingerprint.value
        val located = draft.build()
        val diagnostics = buildDiagnostics(loader, plan, previous, located, commentTopologyOutcome.failureDetail, vc) +
            protocolFingerprint.toDiagnostic(plan) +
            blockUpdateAssist.diagnostic +
            topologyAssist.diagnostic +
            playerQualityAssist.diagnostic +
            dexDiagnostics
        located.copy(
            diagnostics = diagnostics,
            coverage = coverageOf(located, locators, plan, previous?.coverage)
        )
    }

    private fun anyHostCandidateClassExists(loader: ClassLoader): Boolean =
        SYNC_HOST_CANDIDATE_LISTS.any { list -> list.any { KavaMemberLookup.hasClass(loader, it) } } ||
            SYNC_HOST_CANDIDATE_SINGLES.any { KavaMemberLookup.hasClass(loader, it) }

    private val SYNC_HOST_CANDIDATE_LISTS: List<List<String>> by lazy(LazyThreadSafetyMode.PUBLICATION) {
        listOf(
            CommentLocator.COMMENT_LOW_CANDIDATES,
            CommentLocator.COMMENT_HIGH_CANDIDATES,
            MineAndHomeUiLocator.HOME_TOP_BAR_CANDIDATES,
            MineAndHomeUiLocator.FULL_NUMBER_CLASS_CANDIDATES,
            MediaQualityAndPlayerLocator.PLAYER_PORTRAIT_CLASS_CANDIDATES,
            MediaQualityAndPlayerLocator.PLAYER_INTERACTIVE_CANDIDATE_CLASSES,
            MediaQualityAndPlayerLocator.PLAYER_DETAIL_ACTIVITY_CLASS_CANDIDATES,
            HomeRecommendFeedLocator.PEGASUS_RESPONSE_CLASS_CANDIDATES,
            VideoRelateLocator.VIDEO_RELATE_RESPONSE_CLASS_CANDIDATES,
            MineAndHomeUiLocator.HOME_FRAGMENT_V2_CLASS_CANDIDATES,
            MineAndHomeUiLocator.MINE_MENU_GROUP_CLASS_CANDIDATES,
            MineAndHomeUiLocator.BOTTOM_TAB_HOST_CLASS_CANDIDATES,
            MediaQualityAndPlayerLocator.PLAYER_DEFAULT_QUALITY_CLASS_CANDIDATES,
            MediaQualityAndPlayerLocator.TEENAGERS_MODE_ACTIVITY_CANDIDATES,
            CommentLocator.COMMENT_CONTENT_CLASS_CANDIDATES,
            CommentLocator.COMMENT_EMPTY_PAGE_OWNER_CANDIDATES,
            CommentLocator.COMMENT_VOTE_WIDGET_CLASS_CANDIDATES,
            CommentLocator.COMMENT_FOLLOW_WIDGET_CLASS_CANDIDATES,
            CommentLocator.COMMENT_HEADER_DECORATIVE_CLASS_CANDIDATES,
            CommentLocator.COMMENT_MAIN_LIST_REPLY_CLASS_CANDIDATES,
            CommentLocator.COMMENT_REPLY_INFO_CLASS_CANDIDATES,
            CommentLocator.THESEUS_TAB_PAGER_SERVICE_CLASS_CANDIDATES,
            MediaQualityAndPlayerLocator.SPLASH_RESPONSE_CLASS_CANDIDATES,
            MediaQualityAndPlayerLocator.BLOCK_UPDATE_OWNER_CANDIDATES
        )
    }

    private val SYNC_HOST_CANDIDATE_SINGLES: List<String> = listOf(
        MineAndHomeUiLocator.MINE_FRAGMENT_CLASS,
        MineAndHomeUiLocator.DYNAMIC_MEDIATOR_FRAGMENT_CLASS,
        MineAndHomeUiLocator.STORY_DETAIL_CLASS
    )

    internal fun coverageOf(
        result: AdaptResult,
        locators: SyncLocatorRun,
        plan: AdaptPlan,
        previous: AdaptCoverage?
    ): AdaptCoverage = AdaptCoverage(PointFamily.entries.associateWith { family ->
        val prior = previous?.attempt(family) ?: AdaptAssistGate.Attempt.NOT_REQUESTED
        when {
            plan.needs(family) -> when {
                result.hasPoint(family) -> AdaptAssistGate.Attempt.FOUND
                locators.attemptOf(family) == AdaptAssistGate.Attempt.RETRYABLE -> AdaptAssistGate.Attempt.RETRYABLE
                else -> AdaptAssistGate.Attempt.CONCLUSIVE_MISSING
            }
            result.hasPoint(family) ->
                if (prior == AdaptAssistGate.Attempt.NOT_REQUESTED) prior else AdaptAssistGate.Attempt.FOUND
            prior == AdaptAssistGate.Attempt.CONCLUSIVE_MISSING || prior == AdaptAssistGate.Attempt.RETRYABLE -> prior
            else -> AdaptAssistGate.Attempt.NOT_REQUESTED
        }
    })

    /**
     * 同步家族诊断表：候选类探测只在 `plan.needs(family) && !found` 时惰性求值，零额外 `Lazy` 对象分配。
     */
    internal fun buildDiagnostics(
        loader: ClassLoader,
        plan: AdaptPlan,
        previous: AdaptResult?,
        r: AdaptResult,
        commentTopologyFailureDetail: String,
        hostVersionCode: Int? = null
    ): List<AdaptDiagnostic> {
        val previousCoverage = previous?.coverage
        val previousDiagnostics = if (previousCoverage != null) previous.diagnosticsById else emptyMap()
        val verifiedOwners = hostVersionCode?.let(MediaQualityAndPlayerLocator.VERIFIED_MEDIA_OWNERS::get)
        fun has(cls: String): Boolean = KavaMemberLookup.hasClass(loader, cls)
        fun hasAny(list: List<String>): Boolean = list.any(::has)
        fun List<HookPoint>?.joinLabels(): String = this?.joinToString("|") { it.label() }.orEmpty()

        fun item(
            family: PointFamily,
            id: String,
            found: Boolean,
            candidateProbe: () -> Boolean,
            detail: () -> String
        ): AdaptDiagnostic = if (plan.needs(family)) {
            val state = when {
                found -> AdaptState.FOUND
                candidateProbe() -> AdaptState.MISSING
                else -> AdaptState.NOT_APPLICABLE
            }
            AdaptDiagnostic(id, state, detail())
        } else {
            previousDiagnostics[id]?.takeIf {
                previousCoverage?.attempt(family) != AdaptAssistGate.Attempt.NOT_REQUESTED
            } ?: AdaptDiagnostic(id, AdaptState.NOT_APPLICABLE, PLAN_NOT_REQUESTED)
        }

        val pause = r.pause
        val homeTopBar = r.homeTopBar
        val purify = r.commentPurify
        val searchReady = homeTopBar?.baseOnViewCreated != null && homeTopBar.defaultWordMethods.isNotEmpty()
        return listOf(
            item(PointFamily.COMMENT_LOW, "comment.low", r.commentLow != null, { hasAny(CommentLocator.COMMENT_LOW_CANDIDATES) }) {
                r.commentLow?.label().orEmpty()
            },
            item(PointFamily.COMMENT_HIGH, "comment.high", r.commentHigh != null, { hasAny(CommentLocator.COMMENT_HIGH_CANDIDATES) }) {
                r.commentHigh?.label().orEmpty()
            },
            item(PointFamily.MINE_ENTRY, "mine.entry", r.mineEntry != null, { has(MineAndHomeUiLocator.MINE_FRAGMENT_CLASS) }) {
                r.mineEntry?.let { "build=${it.buildMethods.size},groups=${it.groupListField}" }.orEmpty()
            },
            item(PointFamily.PAUSE, "paused.request", pause.requestMethods.isNotEmpty(), {
                has("kntr.app.ad.biz.videodetail.pausedpage.AdPausedPageApi\$requestPausedPage\$2") ||
                    has("com.bilibili.ship.theseus.united.page.pausedpage.PausedPageService\$requestPausedPageData\$2")
            }) { pause.requestMethods.joinLabels() },
            item(PointFamily.PAUSE, "paused.panel", pause.panelShow != null, {
                has("com.bilibili.ship.theseus.united.page.ad.AdPanelRepository")
            }) { pause.panelShow?.label().orEmpty() },
            item(PointFamily.PAUSE, "paused.countdown", pause.countdown != null, {
                has("com.bilibili.ship.theseus.united.page.pausedpage.PausedPageService\$showPauseBarCountdownToast\$3")
            }) { pause.countdown?.label().orEmpty() },
            item(PointFamily.BANNER, "home.banner", r.banner != null, { has("com.bilibili.pegasus.holders.bannerv8.V8Banner") }) {
                r.banner?.let { "${it.bannerClassName},hooks=${it.lifecycleMethods.size}" }.orEmpty()
            },
            item(PointFamily.HOME_TOP_BAR, "home.top_bar.game", homeTopBar?.gameMenu != null, { has(MineAndHomeUiLocator.HOME_MENU_ITEM_CLASS) }) {
                homeTopBar?.gameMenu?.label().orEmpty()
            },
            item(PointFamily.HOME_TOP_BAR, "home.top_bar.game_compose", homeTopBar?.composeGameMenu != null, {
                hasAny(MineAndHomeUiLocator.HOME_TOP_RIGHT_LAMBDA_CANDIDATES)
            }) { homeTopBar?.composeGameMenu?.label().orEmpty() },
            item(PointFamily.HOME_TOP_BAR, "home.top_bar.search", searchReady, { hasAny(MineAndHomeUiLocator.HOME_MAIN_FRAGMENT_CANDIDATES) }) {
                homeTopBar?.let { "view=${it.baseOnViewCreated?.label().orEmpty()},words=${it.defaultWordMethods.size}" }.orEmpty()
            },
            item(PointFamily.MINE_VIP, "mine.vip", r.mineVip != null, {
                has(MineAndHomeUiLocator.MINE_FRAGMENT_CLASS) && has(MineAndHomeUiLocator.MINE_VIP_MANAGER_CLASS)
            }) { r.mineVip?.let { "resume=${it.onResume.label()},binding=${it.bindingField},root=${it.rootGetter.label()}" }.orEmpty() },
            item(PointFamily.BLOCK_UPDATE, "update.block", r.blockUpdate != null, {
                verifiedOwners?.first != null || hasAny(MediaQualityAndPlayerLocator.BLOCK_UPDATE_OWNER_CANDIDATES)
            }) { r.blockUpdate?.label().orEmpty() },
            item(PointFamily.DYNAMIC_TABS, "dynamic.tabs", r.dynamicTabs != null, {
                has(MineAndHomeUiLocator.DYNAMIC_MEDIATOR_FRAGMENT_CLASS) && has(MineAndHomeUiLocator.DYNAMIC_MEDIATOR_TAB_CLASS)
            }) { r.dynamicTabs?.let { "list=${it.listGetter.label()},item=${it.itemClassName}#${it.itemTitleField}/${it.itemNameField}" }.orEmpty() },
            item(PointFamily.FULL_NUMBERS, "number.full", r.fullNumbers != null, { hasAny(MineAndHomeUiLocator.FULL_NUMBER_CLASS_CANDIDATES) }) {
                r.fullNumbers?.formatterMethods.joinLabels()
            },
            item(PointFamily.PLAYER_PORTRAIT, "player.portrait", r.playerPortrait != null, {
                hasAny(MediaQualityAndPlayerLocator.PLAYER_PORTRAIT_CLASS_CANDIDATES)
            }) { r.playerPortrait?.visibilityMethods.joinLabels() },
            item(PointFamily.PLAYER_INTERACTIVE_OVERLAYS, "player.interactive_overlay", r.playerInteractiveOverlays != null, {
                hasAny(MediaQualityAndPlayerLocator.PLAYER_INTERACTIVE_CANDIDATE_CLASSES)
            }) {
                r.playerInteractiveOverlays?.let { p ->
                    "families=${p.families.size},clears=${p.families.sumOf { it.guideClears.size }}," +
                        "dm=${p.families.sumOf { it.dmClears.size }},moss=${p.mossExecutes.size}," +
                        "command=${p.commandClear != null},activity=${p.commandActivityMetaClear != null}"
                }.orEmpty()
            },
            item(PointFamily.PGC_AUTO_ACTIVITY_POPUP, "pgc.auto_activity_popup", r.pgcAutoActivityPopup != null, {
                has(PgcAutoActivityPopupLocator.MODEL_CLASS)
            }) { r.pgcAutoActivityPopup?.let { "construct:slot=${it.popupIndex}" }.orEmpty() },
            item(PointFamily.PLAYER_STATUS_BAR, "player.status_bar", r.playerStatusBar != null, {
                hasAny(MediaQualityAndPlayerLocator.PLAYER_DETAIL_ACTIVITY_CLASS_CANDIDATES)
            }) { r.playerStatusBar?.onCreateMethods.joinLabels() },
            item(PointFamily.HOME_RECOMMEND_FEED, "home.recommend_feed", r.homeRecommendFeed != null, {
                has(HomeRecommendFeedLocator.PEGASUS_HOLDER_DATA_CLASS) && hasAny(HomeRecommendFeedLocator.PEGASUS_RESPONSE_CLASS_CANDIDATES)
            }) {
                r.homeRecommendFeed?.let {
                    "contract=app-card-v1,responses=${it.responseItemGetters.size}," +
                        "signals=${listOfNotNull(it.cardTypeGetter, it.cardGotoGetter, it.goToGetter, it.adInfoGetter).size}," +
                        "duration=${it.playerArgsDurationGetter != null || !it.playerArgsDurationField.isNullOrBlank()}," +
                        "intent=${it.intentHandlerOnCreate != null}"
                }.orEmpty()
            },
            item(PointFamily.VIDEO_RELATE, "video.relate", r.videoRelate != null, {
                hasAny(VideoRelateLocator.VIDEO_RELATE_RESPONSE_CLASS_CANDIDATES)
            }) {
                r.videoRelate?.let {
                    "contract=viewunite-relate,responses=${it.responseItemGetters.size},types=" +
                        (it.cardCaseGetters.size + it.gotoGetters.size + it.cardTypeGetters.size +
                            it.relateCardTypeGetters.size + it.fromSourceTypeGetters.size +
                            it.fromSourceTypeChains.size + it.relateCardTypeValueGetters.size) +
                        ",reasons=${it.reasonChains.size},commercial=${it.commercialEvidenceChains.size}" +
                        ",writeback=${it.responseItemGetters.count { p -> !p.viewField.isNullOrBlank() }}" +
                        ",service=${it.detailRelateService != null}"
                }.orEmpty()
            },
            item(PointFamily.HOME_TABS, "home.tabs", r.homeTabs != null, { hasAny(MineAndHomeUiLocator.HOME_FRAGMENT_V2_CLASS_CANDIDATES) }) {
                r.homeTabs?.let { "${it.buildMethod.label()},resource=${it.resourceClassName}" }.orEmpty()
            },
            item(PointFamily.HOME_COMPONENTS, "home.components", r.homeComponents != null, { has(MineAndHomeUiLocator.HOST_FRAGMENT_CLASS) }) {
                r.homeComponents?.onViewCreated?.label().orEmpty()
            },
            item(PointFamily.MINE_COMPONENTS, "mine.components", r.mineComponents != null, {
                hasAny(MineAndHomeUiLocator.MINE_MENU_GROUP_CLASS_CANDIDATES)
            }) {
                r.mineComponents?.let { "lists=${it.itemListGetters.size},titles=${it.itemTitleGetters.size},legacy=${it.legacyBuildMethods.size}" }.orEmpty()
            },
            item(PointFamily.STORY_FEED, "story.feed", r.storyFeed != null, {
                has(MineAndHomeUiLocator.STORY_DETAIL_CLASS) &&
                    (has(MineAndHomeUiLocator.STORY_FEED_RESPONSE_CLASS) || has(MineAndHomeUiLocator.STORY_PAGER_PLAYER_CLASS))
            }) {
                r.storyFeed?.let {
                    "responses=${it.responseItemGetters.size},pager=${it.pagerListMethods.size}," +
                        "ad=${it.adGetter != null},live=${it.liveGetter != null},game=${it.gameGetter != null}," +
                        "bangumi=${it.bangumiGetter != null},course=${it.courseGetter != null},music=${it.musicGetter != null}," +
                        "cart=${it.cartInfoGetter != null},drama=${it.dramaPromptGetter != null}," +
                        "season=${it.seasonInfoGetter != null && it.seasonTypeGetter != null}"
                }.orEmpty()
            },
            item(PointFamily.BOTTOM_BAR, "home.bottom_bar", r.bottomBar != null, { hasAny(MineAndHomeUiLocator.BOTTOM_TAB_HOST_CLASS_CANDIDATES) }) {
                r.bottomBar?.let { "tabs=${it.tabsGetter.label()},bind=${it.bindTabMethod.label()},strings=${it.itemStringFields.size}" }.orEmpty()
            },
            item(PointFamily.PLAYER_QUALITY, "player.default_quality", r.playerQuality?.defaultQualityMethod != null, {
                verifiedOwners?.second != null || hasAny(MediaQualityAndPlayerLocator.PLAYER_DEFAULT_QUALITY_CLASS_CANDIDATES)
            }) {
                r.playerQuality?.let {
                    "global-default=${it.defaultQualityMethod != null},story-semantic=${it.story?.semanticComplete == true},capabilities=" +
                        it.capabilitySignals.joinToString("+").ifBlank { "unobserved" }
                }.orEmpty()
            },
            item(PointFamily.TEENAGERS_MODE, "teenagers.mode", r.teenagersMode != null, {
                hasAny(MediaQualityAndPlayerLocator.TEENAGERS_MODE_ACTIVITY_CANDIDATES)
            }) { r.teenagersMode?.onCreateMethods.joinLabels() },
            item(PointFamily.COMMENT_PURIFY, "comment.purify.search", purify?.urlMapGetters?.isNotEmpty() == true, {
                hasAny(CommentLocator.COMMENT_CONTENT_CLASS_CANDIDATES)
            }) { purify?.urlMapGetters.joinLabels() },
            item(PointFamily.COMMENT_PURIFY, "comment.purify.empty_page", purify?.emptyPageGetters?.isNotEmpty() == true, {
                hasAny(CommentLocator.COMMENT_EMPTY_PAGE_OWNER_CANDIDATES)
            }) { purify?.emptyPageGetters?.joinToString("|") { "${it.contentGetter.label()}->${it.defaultInstanceGetter.label()}" }.orEmpty() },
            item(PointFamily.COMMENT_PURIFY, "comment.purify.vote", purify?.voteWidgetMethods?.isNotEmpty() == true, {
                hasAny(CommentLocator.COMMENT_VOTE_WIDGET_CLASS_CANDIDATES)
            }) { purify?.voteWidgetMethods.joinLabels() },
            item(PointFamily.COMMENT_PURIFY, "comment.purify.follow", purify?.follow != null, {
                hasAny(CommentLocator.COMMENT_FOLLOW_WIDGET_CLASS_CANDIDATES) || hasAny(CommentLocator.COMMENT_HEADER_DECORATIVE_CLASS_CANDIDATES)
            }) {
                purify?.follow?.let { f ->
                    "widget=${f.widgetStateMethods.joinLabels()};header=${f.headerBindMethods.joinLabels()};button=${f.followButtonClassName.orEmpty()}"
                }.orEmpty()
            },
            item(PointFamily.COMMENT_PURIFY, "comment.purify.qoe", purify?.qoe != null, {
                hasAny(CommentLocator.COMMENT_MAIN_LIST_REPLY_CLASS_CANDIDATES)
            }) { purify?.qoe?.let { "has=${it.presenceGetter.label()},get=${it.contentGetter.label()},default=${it.defaultInstanceGetter.label()}" }.orEmpty() },
            item(PointFamily.COMMENT_PURIFY, "comment.purify.operation", purify?.operations?.size == 2, {
                hasAny(CommentLocator.COMMENT_MAIN_LIST_REPLY_CLASS_CANDIDATES)
            }) { purify?.operations?.joinToString("|") { "${it.presenceGetter.methodName}/${it.contentGetter.methodName}->${it.defaultInstanceGetter.className}" }.orEmpty() },
            item(PointFamily.COMMENT_PURIFY, "comment.quick_reply", purify?.quickReplyDialogMethods?.isNotEmpty() == true, {
                hasAny(CommentLocator.COMMENT_QUICK_REPLY_COLLECTOR_CLASS_CANDIDATES)
            }) { purify?.quickReplyDialogMethods.joinLabels() },
            item(PointFamily.COMMENT_FILTER, "comment.filter", r.commentFilter != null, {
                hasAny(CommentLocator.COMMENT_REPLY_INFO_CLASS_CANDIDATES)
            }) {
                r.commentFilter?.let { p ->
                    "contract=reply-v1,lists=${p.replyListGetters.size},top=${p.topReplyGetters.size}," +
                        "level_paths=${listOfNotNull(p.levelGetter, p.memberV2LevelGetter).size},at=${p.atNameMapGetter != null}," +
                        "author_paths=${listOfNotNull(p.memberNameGetter, p.memberMidGetter, p.memberV2NameGetter, p.memberV2MidGetter).size}"
                }.orEmpty()
            },
            item(PointFamily.COMMENT_TOPOLOGY, "comment.topology", r.commentTopology != null, {
                hasAny(CommentLocator.COMMENT_REPLY_INFO_CLASS_CANDIDATES) && has(CommentTopologyLocator.COMMENT_ITEM_CLASS)
            }) {
                r.commentTopology?.let { p -> "mappers=${p.mapperMethods.size}[${p.mapperMethods.joinLabels()}],methods=${p.methods.size}" }
                    ?: commentTopologyFailureDetail
            },
            item(PointFamily.COMMENT_SECTION, "comment.section", r.commentSection != null, {
                hasAny(CommentLocator.THESEUS_TAB_PAGER_SERVICE_CLASS_CANDIDATES)
            }) { r.commentSection?.let { "constructors=${it.listConstructors.size},tag=${it.locatableTagGetter.label()}" }.orEmpty() },
            item(PointFamily.SPLASH_ADS, "splash.ads", r.splashAds != null, {
                hasAny(MediaQualityAndPlayerLocator.SPLASH_RESPONSE_CLASS_CANDIDATES)
            }) {
                r.splashAds?.let {
                    "contract=splash-v1,lists=${it.listGetters.size},signals=${it.itemSignalGetters.map(SplashItemSignalPoint::role).distinct().size}"
                }.orEmpty()
            }
        )
    }

    fun locateMineEntry(loader: ClassLoader, allowModuleInstance: Boolean = false, verifiedModuleBuild: HookPoint? = null): MineEntryPoint? =
        MineAndHomeUiLocator.locateMineEntry(loader, allowModuleInstance, verifiedModuleBuild)
    fun locateMineVip(loader: ClassLoader): MineVipPoint? = MineAndHomeUiLocator.locateMineVip(loader)
    fun locateBlockUpdate(loader: ClassLoader, hostVersionCode: Int? = null): HookPoint? =
        MediaQualityAndPlayerLocator.locateBlockUpdate(loader, hostVersionCode)

    internal data class KotlinDefaultWordsDexAssist(val point: HookPoint?, val diagnostic: AdaptDiagnostic)

    internal fun locateKotlinDefaultWordsByDex(session: DexAssistSession?): KotlinDefaultWordsDexAssist {
        val result = session?.result(DexAssistQuery.SEARCH_DEFAULT_WORDS_KOTLIN)
        val selected = (result as? DexAssistResult.Candidates)?.methods?.let(KotlinDefaultWordsLocator::select)
        val reason = when (result) {
            null -> "no-dex-source"
            is DexAssistResult.Unavailable -> result.reason.name.lowercase()
            is DexAssistResult.Candidates -> if (selected == null) "no-unique-verified-entry" else "verified"
        }
        return KotlinDefaultWordsDexAssist(
            selected?.let(KotlinDefaultWordsLocator::point),
            AdaptDiagnostic(KotlinDefaultWordsLocator.DIAGNOSTIC, if (selected == null) AdaptState.MISSING else AdaptState.FOUND, reason)
        )
    }

    internal class AssistHistory(
        val blockUpdate: HookPoint?,
        val playerQuality: PlayerQualityPoints?,
        val commentTopology: CommentTopologyPoints?,
        private val diagnostics: List<AdaptDiagnostic>
    ) {
        private val diagnosticsById: Map<String, AdaptDiagnostic> =
            if (diagnostics.isEmpty()) emptyMap() else diagnostics.associateBy(AdaptDiagnostic::id)

        fun attempt(family: AdaptAssistGate.Family): AdaptAssistGate.Attempt = AdaptAssistGate.attempt(diagnostics, family)
        fun diagnostic(family: AdaptAssistGate.Family): AdaptDiagnostic? = diagnosticsById[family.diagnosticId]

        val assistedQuality: PlayerQualityPoints? = playerQuality
            ?.takeIf { it.defaultQualityMethod != null && !it.usesLegacyQualityHelper() }
            ?.copy(story = null, normalAutoSwitch = null)
        val hasAssistedQuality: Boolean get() = assistedQuality != null

        companion object {
            val EMPTY = AssistHistory(null, null, null, emptyList())
            fun of(result: AdaptResult?): AssistHistory = result?.let {
                AssistHistory(it.blockUpdate, it.playerQuality, it.commentTopology, it.diagnostics)
            } ?: EMPTY
        }
    }

    internal fun assistRefreshNeeded(
        loader: ClassLoader,
        cached: AdaptResult,
        blockUpdateEnabled: Boolean,
        playerQualityEnabled: Boolean,
        commentTopologyEnabled: Boolean
    ): Boolean {
        val history = AssistHistory.of(cached)
        return AdaptAssistGate.needsSupplementalScan(blockUpdateEnabled, history.blockUpdate != null, history.attempt(AdaptAssistGate.Family.BLOCK_UPDATE)) {
            locateBlockUpdate(loader, cached.biliVersionCode) != null
        } || AdaptAssistGate.needsSupplementalScan(playerQualityEnabled, history.hasAssistedQuality, history.attempt(AdaptAssistGate.Family.PLAYER_QUALITY)) {
            locateDefaultVideoQuality(loader, hostVersionCode = cached.biliVersionCode)
                ?.let { it.defaultQualityMethod != null && !it.usesLegacyQualityHelper() } == true
        } || AdaptAssistGate.needsSupplementalScan(commentTopologyEnabled, history.commentTopology != null, history.attempt(AdaptAssistGate.Family.COMMENT_TOPOLOGY)) {
            locateCommentTopology(loader, cached.biliVersionCode) != null
        }
    }

    private data class BlockUpdateDexAssist(val point: HookPoint?, val diagnostic: AdaptDiagnostic)

    private fun locateBlockUpdateByDex(loader: ClassLoader, dexAssist: DexAssistSession?): BlockUpdateDexAssist {
        val session = dexAssist ?: return BlockUpdateDexAssist(null, AdaptDiagnostic(DEX_ASSIST_BLOCK_UPDATE_ID, AdaptState.MISSING, "block-update:no-dex-source"))
        val upgradeInfo = KavaMemberLookup.classOrNull(loader, MediaQualityAndPlayerLocator.BILI_UPGRADE_INFO_CLASS)
            ?: return BlockUpdateDexAssist(null, AdaptDiagnostic(DEX_ASSIST_BLOCK_UPDATE_ID, AdaptState.MISSING, "block-update:return-type-missing"))
        return when (val result = session.result(DexAssistQuery.BLOCK_UPDATE)) {
            is DexAssistResult.Candidates -> {
                val verified = result.methods.filter { !it.isStatic && !it.isAbstract && it.returnType == upgradeInfo && it.parameterTypes.contentEquals(arrayOf(classOf<Context>())) }
                val selected = DexAssistCandidateSelector.selectUniqueLeaf(verified)
                BlockUpdateDexAssist(
                    point = selected?.toHookPoint(),
                    diagnostic = AdaptDiagnostic(
                        DEX_ASSIST_BLOCK_UPDATE_ID,
                        if (selected != null) AdaptState.FOUND else AdaptState.MISSING,
                        selected?.let { "block-update:${it.toHookPoint().label()}" } ?: "block-update:ambiguous:${verified.size}"
                    )
                )
            }
            is DexAssistResult.Unavailable -> BlockUpdateDexAssist(
                null, AdaptDiagnostic(DEX_ASSIST_BLOCK_UPDATE_ID, AdaptState.MISSING, "block-update:${result.reason.name.lowercase()}")
            )
        }
    }

    private data class PlayerQualityDexAssist(val method: Method?, val diagnostic: AdaptDiagnostic)

    private fun playerQualityAssistDiagnostic(state: AdaptState, detail: String): AdaptDiagnostic =
        AdaptDiagnostic(DEX_ASSIST_PLAYER_QUALITY_ID, state, "player-quality:$detail")

    private fun locatePlayerQualityByDex(loader: ClassLoader, dexAssist: DexAssistSession?): PlayerQualityDexAssist {
        val session = dexAssist ?: return PlayerQualityDexAssist(null, playerQualityAssistDiagnostic(AdaptState.MISSING, "no-dex-source"))
        return when (val result = session.result(DexAssistQuery.PLAYER_DEFAULT_QUALITY)) {
            is DexAssistResult.Candidates -> {
                val verified = result.methods.filter { !it.isAbstract && it.parameterCount == 0 && it.returnType == classOf<Int>() }
                val selected = verified.distinctBy(Method::toGenericString).singleOrNull()
                PlayerQualityDexAssist(
                    method = selected,
                    diagnostic = playerQualityAssistDiagnostic(
                        if (selected != null) AdaptState.FOUND else AdaptState.MISSING,
                        selected?.toHookPoint()?.label() ?: "ambiguous:${verified.size}"
                    )
                )
            }
            is DexAssistResult.Unavailable -> PlayerQualityDexAssist(null, playerQualityAssistDiagnostic(AdaptState.MISSING, result.reason.name.lowercase()))
        }
    }

    private data class CommentTopologyDexAssist(val mapperMethods: List<Method>, val diagnostic: AdaptDiagnostic)

    private fun commentTopologyAssistDiagnostic(state: AdaptState, detail: String): AdaptDiagnostic =
        AdaptDiagnostic(DEX_ASSIST_COMMENT_TOPOLOGY_ID, state, "comment-topology:$detail")

    private fun locateCommentTopologyMapperByDex(loader: ClassLoader, dexAssist: DexAssistSession?): CommentTopologyDexAssist {
        val session = dexAssist ?: return CommentTopologyDexAssist(emptyList(), commentTopologyAssistDiagnostic(AdaptState.MISSING, "no-dex-source"))
        val replyInfo = CommentLocator.COMMENT_REPLY_INFO_CLASS_CANDIDATES.asSequence()
            .mapNotNull { KavaMemberLookup.classOrNull(loader, it) }.firstOrNull()
            ?: return CommentTopologyDexAssist(emptyList(), commentTopologyAssistDiagnostic(AdaptState.MISSING, "reply-info-missing"))
        val commentItem = KavaMemberLookup.classOrNull(loader, CommentTopologyLocator.COMMENT_ITEM_CLASS)
            ?: return CommentTopologyDexAssist(emptyList(), commentTopologyAssistDiagnostic(AdaptState.MISSING, "comment-item-missing"))
        return when (val result = session.result(DexAssistQuery.COMMENT_REPLY_MAPPER)) {
            is DexAssistResult.Candidates -> {
                val verified = result.methods.filter { CommentTopologyLocator.isReplyMapper(it, replyInfo, commentItem) }
                val grouped = DexAssistCandidateSelector.selectSingleOwnerGroup(verified)
                val owner = grouped.firstOrNull()?.declaringClass
                CommentTopologyDexAssist(
                    mapperMethods = grouped,
                    diagnostic = commentTopologyAssistDiagnostic(
                        if (owner != null) AdaptState.FOUND else AdaptState.MISSING,
                        owner?.let { "${it.name},mappers=${grouped.size}" }
                            ?: "ambiguous:${verified.map(Method::getDeclaringClass).distinct().size}"
                    )
                )
            }
            is DexAssistResult.Unavailable -> CommentTopologyDexAssist(
                emptyList(), commentTopologyAssistDiagnostic(AdaptState.MISSING, result.reason.name.lowercase())
            )
        }
    }

    fun locateDynamicTabs(loader: ClassLoader): DynamicTabsPoint? = MineAndHomeUiLocator.locateDynamicTabs(loader)
    fun locateFullNumbers(loader: ClassLoader): FullNumberPoints? = MineAndHomeUiLocator.locateFullNumbers(loader)
    fun locatePgcAutoActivityPopup(loader: ClassLoader): PgcAutoActivityPopupPoints? = MediaQualityAndPlayerLocator.locatePgcAutoActivityPopup(loader)
    fun locatePlayerPortrait(loader: ClassLoader): PlayerPortraitPoints? = MediaQualityAndPlayerLocator.locatePlayerPortrait(loader)
    fun locatePlayerInteractiveOverlays(loader: ClassLoader): PlayerInteractiveOverlayPoints? = MediaQualityAndPlayerLocator.locatePlayerInteractiveOverlays(loader)
    fun locatePlayerStatusBar(loader: ClassLoader): PlayerStatusBarPoints? = MediaQualityAndPlayerLocator.locatePlayerStatusBar(loader)
    fun locateHomeRecommendFeed(loader: ClassLoader): HomeRecommendFeedPoints? = HomeRecommendFeedLocator.locate(loader)
    internal fun selectDetailRelateComponentFactory(serviceClass: Class<*>): Method? = VideoRelateLocator.selectDetailRelateComponentFactory(serviceClass)
    internal fun selectDetailRelateServiceReasonGetter(factory: Method): Method? = VideoRelateLocator.selectDetailRelateServiceReasonGetter(factory)
    fun locateVideoRelate(loader: ClassLoader): VideoRelatePoints? = VideoRelateLocator.locate(loader)
    fun locateHomeTabs(loader: ClassLoader): HomeTabPoints? = MineAndHomeUiLocator.locateHomeTabs(loader)
    fun locateHomeComponents(loader: ClassLoader): HomeComponentPoints? = MineAndHomeUiLocator.locateHomeComponents(loader)
    fun locateMineAccountMinePoints(loader: ClassLoader): MineAccountMinePoints? = MineAndHomeUiLocator.locateMineAccountMinePoints(loader)

    private fun locateMineAccountMinePoints(loader: ClassLoader, direct: MineAccountMinePoints?, session: DexAssistSession?): MineAccountMinePoints? {
        if (direct != null) return direct
        val matches = session?.result(DexAssistQuery.MINE_MODULE_MENU_BUILDER) as? DexAssistResult.Candidates ?: return null
        return matches.methods.mapNotNull { MineAndHomeUiLocator.locateMineAccountMinePoints(loader, it.toHookPoint()) }.distinct().singleOrNull()
    }

    fun locateMineComponents(loader: ClassLoader, mineEntry: MineEntryPoint? = null): MineComponentPoints? =
        MineAndHomeUiLocator.locateMineComponents(loader, mineEntry)
    internal fun locateLegacyMineComponents(loader: ClassLoader, mineEntry: MineEntryPoint?): MineComponentPoints? =
        MineAndHomeUiLocator.locateLegacyMineComponents(loader, mineEntry)
    fun locateStoryFeed(loader: ClassLoader): StoryFeedPoints? = MineAndHomeUiLocator.locateStoryFeed(loader)
    fun locateCommentSection(loader: ClassLoader): CommentSectionPoints? = CommentLocator.locateCommentSection(loader)
    fun locateSplashAds(loader: ClassLoader): SplashAdPoints? = MediaQualityAndPlayerLocator.locateSplashAds(loader)
    fun locateBottomBar(loader: ClassLoader): BottomBarPoints? = MineAndHomeUiLocator.locateBottomBar(loader)
    fun locateDefaultVideoQuality(loader: ClassLoader, assisted: Method? = null, hostVersionCode: Int? = null): PlayerQualityPoints? =
        MediaQualityAndPlayerLocator.locateDefaultVideoQuality(loader, assisted, hostVersionCode)
    fun locateTeenagersMode(loader: ClassLoader): TeenagersModePoints? = MediaQualityAndPlayerLocator.locateTeenagersMode(loader)
    fun locateCommentFilter(loader: ClassLoader): CommentFilterPoints? = CommentLocator.locateCommentFilter(loader)
    fun locateCommentTopology(loader: ClassLoader, hostVersionCode: Int = 0): CommentTopologyPoints? =
        CommentTopologyLocator.locate(loader, hostVersionCode)
    private fun locateCommentTopologyWithDiagnostic(loader: ClassLoader, assistedMethods: List<Method> = emptyList(), hostVersionCode: Int = 0): CommentTopologyLocateOutcome =
        CommentTopologyLocator.locateWithDiagnostic(loader, assistedMethods, hostVersionCode)
    fun locateCommentPurify(loader: ClassLoader): CommentPurifyPoints? = CommentLocator.locateCommentPurify(loader)
    private fun locateCommentQuickReplyDirect(loader: ClassLoader): List<HookPoint> = CommentLocator.locateCommentQuickReplyDirect(loader)
    private fun locatePausePoints(loader: ClassLoader): PausePoints = MediaQualityAndPlayerLocator.locatePausePoints(loader)
    private fun locateBanner(loader: ClassLoader): BannerPoint? = MineAndHomeUiLocator.locateBanner(loader)
    fun locateHomeTopBar(loader: ClassLoader): HomeTopBarPoints? = MineAndHomeUiLocator.locateHomeTopBar(loader)
    private fun locateCommentLow(loader: ClassLoader): HookPoint? = CommentLocator.locateCommentLow(loader)
    private fun locateCommentHigh(loader: ClassLoader): HookPoint? = CommentLocator.locateCommentHigh(loader)

    fun showAdaptToast(context: Context, text: String) {
        runCatching {
            android.os.Looper.getMainLooper().let { looper ->
                if (android.os.Looper.myLooper() == looper) {
                    Toast.makeText(context, text, Toast.LENGTH_LONG).show()
                } else {
                    android.os.Handler(looper).post(
                        HostThreadGuard.runnable("adapter.toast") { Toast.makeText(context, text, Toast.LENGTH_LONG).show() }
                    )
                }
            }
        }
    }
}

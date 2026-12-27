// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.dex

import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.*
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.dex.DexAssistResult.Reason
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.FollowUpRecommendFeatureInstaller
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.PauseRequestCoverage
import io.github.jichuo1.dexmeguviz.*
import org.json.JSONArray
import org.json.JSONObject
import java.lang.reflect.Modifier

/** DexMeguviz 1.2.0 类型化图查询计划，复用同一 SourceSetSnapshot 并列执行。 */
internal sealed interface DexGraphPlan {
    val tag: String; val fallbackOnly: Boolean
    fun toQueryIrJson(): String

    data class Entity(override val tag: String, val query: EntityQuery, override val fallbackOnly: Boolean = false) : DexGraphPlan {
        override fun toQueryIrJson() = query.toQueryIrJson()
    }
    data class Graph(override val tag: String, val query: GraphQuery, override val fallbackOnly: Boolean = false) : DexGraphPlan {
        override fun toQueryIrJson() = query.toQueryIrJson()
    }
    data class MethodType(override val tag: String, val query: MethodTypeQuery, override val fallbackOnly: Boolean = false) : DexGraphPlan {
        override fun toQueryIrJson() = query.toQueryIrJson()
    }
    data class MethodUses(override val tag: String, val query: ReflectionMethodUsesQuery, override val fallbackOnly: Boolean = false) : DexGraphPlan {
        override fun toQueryIrJson() = query.toQueryIrJson()
    }
}

/** 纯 JVM 可测的图结果完整性门禁（单归档快照允许 `PARTIAL` / `SOURCE_SCOPE_INCOMPLETE`）。 */
internal object DexGraphResultPolicy {
    const val MAX_MATCHES = DexMeguvizQueries.MAX_MATCHES

    fun failureForEntity(
        expectedSnapshotId: String, resultSnapshotId: String?, executionStatus: Int, reason: Int,
        unknownRows: Long, visitedRows: Int, totalRows: Int, candidateCount: Int
    ): Reason? = commonFailure(expectedSnapshotId, resultSnapshotId, executionStatus, reason, unknownRows, candidateCount, visitedRows != totalRows)

    fun failureForGraph(
        expectedSnapshotId: String, resultSnapshotId: String?, executionStatus: Int, reason: Int, unknownRows: Long, rowCount: Int
    ): Reason? = commonFailure(expectedSnapshotId, resultSnapshotId, executionStatus, reason, unknownRows, rowCount, false)

    fun failureForMethodType(
        expectedSnapshotId: String, resultSnapshotId: String?, executionStatus: Int, reason: Int,
        unknownRows: Long, visitedMethods: Int, totalMethods: Int, rowCount: Int
    ): Reason? = commonFailure(expectedSnapshotId, resultSnapshotId, executionStatus, reason, unknownRows, rowCount, visitedMethods != totalMethods)

    fun resolveOutcomeFailure(hardFailure: Reason?, graphFailure: Reason?, hasCandidates: Boolean, bindFailures: Int): Reason? = when {
        hardFailure != null -> hardFailure
        graphFailure == Reason.TOO_MANY_MATCHES -> Reason.TOO_MANY_MATCHES
        hasCandidates -> null
        graphFailure != null -> graphFailure
        bindFailures > 0 -> Reason.QUERY_FAILED
        else -> Reason.NO_MATCH
    }

    private fun commonFailure(
        expectedId: String, resultId: String?, status: Int, reason: Int, unknown: Long, count: Int, incomplete: Boolean
    ): Reason? = when {
        resultId != expectedId -> Reason.QUERY_FAILED
        reason == DecisionReason.RESULT_LIMIT.ordinal -> Reason.TOO_MANY_MATCHES
        status != ExecutionStatus.COMPLETE.ordinal || unknown != 0L || incomplete || reason == DecisionReason.UNKNOWN_ATTRIBUTE.ordinal -> Reason.QUERY_FAILED
        count > MAX_MATCHES -> Reason.TOO_MANY_MATCHES
        else -> null
    }
}

/** 抗 R8 扁平化与参数个数漂移的 1.2.0 图计划目录。 */
internal object DexMeguvizGraphPlans {
    const val GRAPH_MAX_WORK = 100_000_000L

    internal fun scopedAdvancedGraphQuery(query: GraphQuery, slots: List<String>): AdvancedQuery {
        require(slots.isNotEmpty()) { "At least one snapshot input slot is required" }
        require(slots.none { it.isBlank() }) { "Snapshot input slots must not be blank" }
        require(slots.distinct().size == slots.size) { "Snapshot input slots must be distinct" }
        val json = JSONObject(query.toQueryIrJson()).put("scope", JSONObject().put("slots", JSONArray(slots)))
        val caps = json.optJSONArray("required_capabilities") ?: JSONArray()
        if ((0 until caps.length()).none { caps.optString(it) == "inherited_fields" }) caps.put("inherited_fields")
        return AdvancedQuery(json.put("required_capabilities", caps).toString())
    }

    const val TAG_HOME_EARLY_LOAD = "home_early_load_entity"
    const val TAG_COMMENT_REPLY_MAPPER = "comment_reply_mapper_uses"
    const val TAG_SPONSOR_RUN_PLAYABLE = "sponsor_run_playable_uses"
    const val TAG_SPONSOR_CONTAINER_SCOPE = "sponsor_container_scope_graph"
    const val TAG_SPONSOR_PLAYER_WRAPPER = "sponsor_player_wrapper_graph"
    const val TAG_SPEED_FACTORY_4PARAM = "speed_factory_4param_uses"
    const val TAG_SPEED_COMPACT_OPEN = "speed_compact_open_type"
    const val TAG_COMPOSE_GROUPED_FALLBACK = "compose_grouped_fallback_entity"
    const val TAG_COMPOSE_GROUPED_ITEM_FALLBACK = "compose_grouped_item_fallback_entity"
    const val TAG_COMPOSE_LEGACY_ROW_FALLBACK = "compose_legacy_row_fallback_entity"
    const val TAG_PEGASUS_DIVIDER = "pegasus_divider_graph"
    const val TAG_COMMENT_REPLY_BINDING = "comment_reply_binding_graph"
    const val TAG_STORY_QUALITY_DEFAULT = "story_quality_default_uses"
    const val TAG_COMMENT_QUICK_REPLY = "comment_quick_reply_entity"
    const val TAG_PAUSED_AD_COUNTDOWN = "paused_ad_countdown_graph"
    const val TAG_PAUSED_AD_COUNTDOWN_USES = "paused_ad_countdown_uses"
    const val TAG_PAUSED_AD_REQUEST_API = "paused_ad_request_api_entity"
    const val TAG_BRAND_SPLASH_KNTR_EXIT_CURRENT = "brand_splash_kntr_exit_current_graph"
    const val TAG_BRAND_SPLASH_KNTR_EXIT_LEGACY = "brand_splash_kntr_exit_legacy_graph"
    const val TAG_BRAND_SPLASH_KNTR_DRAW_FALLBACK = "brand_splash_kntr_draw_fallback_graph"
    const val TAG_BRAND_SPLASH_KNTR_PAGE = "brand_splash_kntr_page_entity"
    const val TAG_BRAND_SPLASH_KNTR_PAGE_FALLBACK = "brand_splash_kntr_page_fallback_uses"
    const val TAG_HOME_CHROME_TOP_FALLBACK = "home_chrome_top_fallback_entity"
    const val TAG_HOME_CHROME_TOP_LAYOUT_FALLBACK = "home_chrome_top_layout_fallback_entity"
    const val TAG_HOME_CHROME_TOP_BACKDROP_FALLBACK = "home_chrome_top_backdrop_fallback_graph"
    const val TAG_HOME_CHROME_TOP_RIGHT_ACTIONS_FALLBACK = "home_chrome_top_right_actions_fallback_graph"
    const val TAG_HOME_CHROME_TOP_CONTENT_CLOSURE_FALLBACK = "home_chrome_top_content_closure_fallback_graph"
    const val TAG_HOME_CHROME_TOP_CONTENT_STATIC_FALLBACK = "home_chrome_top_content_static_fallback_entity"
    const val TAG_HOME_CHROME_BOTTOM_FALLBACK = "home_chrome_bottom_fallback_entity"
    const val TAG_HOME_CHROME_BOTTOM_CONTENT_CLOSURE_FALLBACK = "home_chrome_bottom_content_closure_fallback_graph"
    const val TAG_HOME_CHROME_BOTTOM_CONTENT_STATIC_FALLBACK = "home_chrome_bottom_content_static_fallback_entity"
    const val TAG_HOME_CHROME_BOTTOM_ITEM_FALLBACK = "home_chrome_bottom_item_fallback_entity"
    const val TAG_HOME_TAB_RESOURCE = "home_tab_resource_entity"
    const val TAG_HOME_TAB_RESOURCE_MODEL = "home_tab_resource_model_uses"
    const val TAG_AI_PLAYLIST_DIRECTOR = "ai_playlist_director"
    const val TAG_FOLLOW_UP_RECOMMEND_THESEUS2 = "follow_up_recommend_theseus2"
    const val TAG_FOLLOW_UP_RECOMMEND_THESEUS = "follow_up_recommend_theseus"
    const val TAG_DETAIL_RELATE_GAME_IN_PKG = "detail_relate_game_in_pkg"
    const val TAG_DETAIL_RELATE_GAME_BIND_USES = "detail_relate_game_bind_uses"
    const val TAG_LEGACY_STORY_DANMAKU_BIND = "legacy_story_danmaku_bind"
    const val TAG_THESEUS2_LONG_PRESS_LAUNCH = "theseus2_long_press_launch"
    const val TAG_THESEUS2_LONG_PRESS_PORT = "theseus2_long_press_port"
    const val TAG_KMP_GRPC_WIRE_ENGINE = "kmp_grpc_wire_engine_graph"
    const val TAG_HOST_PERF_FEE_MMA_PROCESSOR = "host_perf_fee_mma_processor_entity"
    const val TAG_HOST_PERF_AD_UI_EVENT_QUEUE = "host_perf_ad_ui_event_queue_graph"

    private const val MAX_RESULTS = DexMeguvizQueries.MAX_MATCHES + 1
    private val SYSTEM_DESCRIPTOR_PREFIXES = listOf("Ljava/", "Ljavax/", "Lkotlin/", "Lkotlinx/", "Landroid/", "Landroidx/")
    private val PRIMITIVE_DESCRIPTORS = listOf("Z", "B", "S", "C", "I", "J", "F", "D", "V")

    private const val OBJ = "Ljava/lang/Object;"; private const val STR = "Ljava/lang/String;"; private const val LIST = "Ljava/util/List;"
    private const val CTX = "Landroid/content/Context;"; private const val CONTINUATION = "Lkotlin/coroutines/Continuation;"
    private const val FN0 = "Lkotlin/jvm/functions/Function0;"; private const val FN1 = "Lkotlin/jvm/functions/Function1;"
    private const val FN2 = "Lkotlin/jvm/functions/Function2;"; private const val FN3 = "Lkotlin/jvm/functions/Function3;"
    private const val FN4 = "Lkotlin/jvm/functions/Function4;"; private const val MODIFIER = "Landroidx/compose/ui/Modifier;"
    private const val COMPOSER = "Landroidx/compose/runtime/Composer;"; private const val COMPOSABLE_LAMBDA = "Landroidx/compose/runtime/internal/ComposableLambda;"
    private const val PADDING_VALUES = "Landroidx/compose/foundation/layout/PaddingValues;"; private const val PAINTER = "Landroidx/compose/ui/graphics/painter/Painter;"
    private const val SCROLL_STATE = "Landroidx/compose/foundation/ScrollState;"; private const val STATE = "Landroidx/compose/runtime/State;"
    private const val MUTABLE_STATE = "Landroidx/compose/runtime/MutableState;"; private const val MUTABLE_INT_STATE = "Landroidx/compose/runtime/MutableIntState;"
    private const val SNAPSHOT_MAP = "Landroidx/compose/runtime/snapshots/SnapshotStateMap;"; private const val INVOKE_SUSPEND_PROTO = "(Ljava/lang/Object;)Ljava/lang/Object;"

    internal fun isSystemDescriptor(descriptor: String): Boolean = SYSTEM_DESCRIPTOR_PREFIXES.any { descriptor.startsWith(it) }
    internal fun requiresArchiveSnapshot(query: DexAssistQuery): Boolean = query == DexAssistQuery.COMMENT_REPLY_BUTTON_NATIVE || plans(query).any { !it.fallbackOnly }
    internal fun requiresArchiveSnapshot(queries: Set<DexAssistQuery>): Boolean = queries.any(::requiresArchiveSnapshot)

    fun plans(query: DexAssistQuery): List<DexGraphPlan> = when (query) {
        DexAssistQuery.HOME_RECOMMEND_EARLY_LOAD_LISTENER -> listOf(classEntityPlan(TAG_HOME_EARLY_LOAD, eSuper("Landroidx/recyclerview/widget/RecyclerView\$OnScrollListener;"), eIface("Landroidx/recyclerview/widget/RecyclerView\$OnChildAttachStateChangeListener;"), fallbackOnly = true))
        DexAssistQuery.COMMENT_REPLY_MAPPER -> listOf(commentReplyMapperPlan())
        DexAssistQuery.SPONSOR_RUN_PLAYABLE -> listOf(usesPlan(TAG_SPONSOR_RUN_PLAYABLE, nonStaticMethod(), mMeta(mRet(OBJ), mParamCount(2)), ReflectionMethodPredicate.invokesAll(inv("Lkotlinx/coroutines/sync/Mutex;", "lock", params = 2), inv("Lkotlinx/coroutines/flow/MutableStateFlow;", "setValue", params = 1), inv("Lkotlin/KotlinNothingValueException;", "<init>", proto = "()V")), fallbackOnly = true))
        DexAssistQuery.SPONSOR_CONTAINER_SCOPE -> listOf(semiJoinPlan(TAG_SPONSOR_CONTAINER_SCOPE, classScan(eSuper("Lkotlin/coroutines/jvm/internal/SuspendLambda;")), ownerGroup(2, 64, "ctx" to fieldType(CTX), "container" to fieldType(dexType(SponsorPlayerAccess.CONTAINER_CLASS))), GraphJoinKey.SAME_ENTITY, true))
        DexAssistQuery.SPONSOR_PLAYER_WRAPPER -> listOf(semiJoinPlan(TAG_SPONSOR_PLAYER_WRAPPER, methodScan(eName("seekTo"), eProto("(IZ)V")), ownerGroup(2, 64, "core" to fieldType(dexType(SponsorPlayerAccess.CORE_CLASS)), "scope" to fieldType("Lkotlinx/coroutines/CoroutineScope;")), GraphJoinKey.LOCAL_OWNER, true))
        DexAssistQuery.PLAYER_SPEED_MENU -> listOf(speedFactory4ParamPlan(), speedCompactOpenPlan())
        DexAssistQuery.COMMENT_COMPOSE_MORE_MENU -> listOf(composeGroupedFallbackPlan(), composeGroupedItemFallbackPlan(), composeLegacyRowFallbackPlan())
        DexAssistQuery.PEGASUS_DIVIDER -> listOf(semiJoinPlan(TAG_PEGASUS_DIVIDER, classScan(eSuper("Landroidx/recyclerview/widget/RecyclerView\$ItemDecoration;")), ownerGroup(4, 64, "paint" to fieldType("Landroid/graphics/Paint;"), "rect" to fieldType("Landroid/graphics/RectF;"), "ctx" to fieldType(CTX), "draw" to methodScan(eName("onDrawOver"), eProto("(Landroid/graphics/Canvas;Landroidx/recyclerview/widget/RecyclerView;Landroidx/recyclerview/widget/RecyclerView\$State;)V"))), GraphJoinKey.SAME_ENTITY, true))
        DexAssistQuery.COMMENT_REPLY_BUTTON_NATIVE -> listOf(semiJoinPlan(TAG_COMMENT_REPLY_BINDING, classScan(eIface("Landroidx/viewbinding/ViewBinding;")), ownerGroup(7, 12, "img" to fieldType("Lcom/bilibili/magicasakura/widgets/TintImageView;"), "txt" to fieldType("Lcom/bilibili/magicasakura/widgets/TintTextView;"), "layout" to fieldScan(eAny(eType("Landroidx/constraintlayout/widget/ConstraintLayout;"), eType("Landroid/widget/LinearLayout;")))), GraphJoinKey.SAME_ENTITY, false))
        DexAssistQuery.STORY_QUALITY_DEFAULT -> listOf(usesPlan(TAG_STORY_QUALITY_DEFAULT, rStatic(), mMeta(mParamCount(0)), ReflectionMethodPredicate.invokesAll(inv(dexType(StoryQualityLocator.DEFAULT_HELPER), "getDefaultQuality", ret = "I", params = 0)), fallbackOnly = true))
        DexAssistQuery.COMMENT_QUICK_REPLY_COLLECTOR -> listOf(methodEntityPlan(TAG_COMMENT_QUICK_REPLY, E_NORMAL, eParamCount(2), eParam(0, "PublishDialogIntent;", TextOperation.CONTAINS), eParam(1, CONTINUATION), eRet(OBJ)))
        DexAssistQuery.PAUSED_AD_COUNTDOWN -> listOf(pausedAdCountdownPlan(), pausedAdCountdownInvokePlan())
        DexAssistQuery.PAUSED_AD_REQUEST_API -> listOf(pausedAdRequestApiPlan())
        DexAssistQuery.BRAND_SPLASH_KNTR_EXIT -> listOf(
            graphPlan(TAG_BRAND_SPLASH_KNTR_EXIT_CURRENT, ownerGroup(4, 64, "cb" to fieldType(FN0), "mutable_state" to fieldType(MUTABLE_STATE), "state" to fieldType(STATE), "label" to fieldType("I"))),
            methodEntityPlan(TAG_BRAND_SPLASH_KNTR_EXIT_LEGACY, eOwner("Lkntr/srcs/app/splash/brand/startup/BrandSplashPageKt\$BrandSplashPage\$", TextOperation.PREFIX), eName("invokeSuspend"), eProto(INVOKE_SUSPEND_PROTO))
        )
        DexAssistQuery.BRAND_SPLASH_KNTR_DRAW -> listOf(graphPlan(TAG_BRAND_SPLASH_KNTR_DRAW_FALLBACK, ownerGroup(3, 32, "invoke" to methodScan(E_NORMAL, E_NON_STATIC, eName("invoke"), eParamCount(3)), "ctor" to methodScan(E_CTOR, eProto("Landroidx/compose/ui/unit/Density;Lorg/jetbrains/compose/resources/DrawableResource;Landroidx/compose/runtime/MutableState;", TextOperation.CONTAINS)), "bitmap" to fieldType("Landroidx/compose/ui/graphics/ImageBitmap;")), true))
        DexAssistQuery.BRAND_SPLASH_KNTR_PAGE -> listOf(brandSplashKntrPagePlan(), brandSplashKntrPageFallbackPlan())
        DexAssistQuery.HOME_CHROME_TOP -> listOf(methodEntityPlan(TAG_HOME_CHROME_TOP_FALLBACK, *eStaticVoid(eParamCount(12), nonSystemParameter(0L), *eParams(1, MODIFIER, "F", "F", "F", "J", "J"), eAny(eAll(*eParams(7, "Z", FN1, FN1, COMPOSER, "I")), eAll(*eParams(7, FN1, FN1, COMPOSER, "I", "I")))), fallbackOnly = true))
        DexAssistQuery.HOME_CHROME_TOP_LAYOUT -> listOf(methodEntityPlan(TAG_HOME_CHROME_TOP_LAYOUT_FALLBACK, *eStaticVoid(eParamCount(12, 13), *eParams(0, "I", MODIFIER, "J", "J", "F", "F", FN1, FN3, FN2), eAny(eParam(9, COMPOSABLE_LAMBDA), eParam(9, FN2)), *eParams(10, COMPOSER, "I")), fallbackOnly = true))
        DexAssistQuery.HOME_CHROME_TOP_BACKDROP -> listOf(homeTopBarPlan(TAG_HOME_CHROME_TOP_BACKDROP_FALLBACK))
        DexAssistQuery.HOME_CHROME_TOP_RIGHT_ACTIONS -> listOf(homeTopBarPlan(TAG_HOME_CHROME_TOP_RIGHT_ACTIONS_FALLBACK))
        DexAssistQuery.HOME_CHROME_TOP_CONTENT -> listOf(homeTopContentClosurePlan(), methodEntityPlan(TAG_HOME_CHROME_TOP_CONTENT_STATIC_FALLBACK, E_NORMAL, E_STATIC, eAny(eRet("V"), eRet("Lkotlin/Unit;")), eParamCount(11), *eParams(0, SCROLL_STATE, "F", FN2, "F", STATE, FN2, FN3, "I", MUTABLE_INT_STATE, COMPOSER, "I"), fallbackOnly = true))
        DexAssistQuery.HOME_CHROME_BOTTOM -> listOf(methodEntityPlan(TAG_HOME_CHROME_BOTTOM_FALLBACK, *eStaticVoid(eParamCount(11, 12), *eParams(0, MODIFIER, LIST, FN1, FN1, FN4), nonSystemParameter(5L), *eParams(6, "Z", FN1), nonSystemParameter(8L), *eParams(9, COMPOSER, "I")), fallbackOnly = true))
        DexAssistQuery.HOME_CHROME_BOTTOM_CONTENT -> listOf(homeBottomContentClosurePlan(), methodEntityPlan(TAG_HOME_CHROME_BOTTOM_CONTENT_STATIC_FALLBACK, E_NORMAL, E_STATIC, eAny(eRet("V"), eRet("Lkotlin/Unit;")), eParamCount(12), eParam(0, LIST), nonSystemParameter(1L), nonSystemParameter(2L), *eParams(3, "Z", FN1, FN1, FN1, FN4, MUTABLE_STATE, SNAPSHOT_MAP, COMPOSER, "I"), fallbackOnly = true))
        DexAssistQuery.HOME_CHROME_BOTTOM_ITEM -> listOf(methodEntityPlan(TAG_HOME_CHROME_BOTTOM_ITEM_FALLBACK, *eStaticVoid(eParamCount(8, 9), eParam(0, "I"), nonSystemParameter(1L), nonSystemParameter(2L), *eParams(3, MODIFIER, "Z", FN3, COMPOSER, "I")), fallbackOnly = true))
        DexAssistQuery.HOME_TAB_RESOURCE -> listOf(
            methodEntityPlan(TAG_HOME_TAB_RESOURCE, E_NORMAL, eOwner(dexType(HomeTabResourceAdapter.HOME_FRAGMENT_V2)), eProto("(Ljava/util/List;)Ljava/util/List;"), fallbackOnly = true),
            usesPlan(TAG_HOME_TAB_RESOURCE_MODEL, rPublic(), mMeta(M_NORMAL, mName("equals"), mProto("(Ljava/lang/Object;)Z")), ReflectionMethodPredicate.stringsAll(exactText(HomeTabResourceAdapter.EQUALS_ANCHOR)))
        )
        DexAssistQuery.AI_PLAYLIST_DIRECTOR -> listOf(graphPlan(TAG_AI_PLAYLIST_DIRECTOR, ownerGroup(3, 64, "svc" to fieldType(dexType(AiPlaylistDirectorAdapter.SERVICE_CLASS)), "switch" to methodScan(eName("switchToNext"), eProto("(Z)V")), "has_next" to methodScan(eName("hasNext"), eProto("(Z)Z")))))
        DexAssistQuery.FOLLOW_UP_RECOMMEND_BODY -> listOf(
            followUpRecommendPlan(TAG_FOLLOW_UP_RECOMMEND_THESEUS2, FollowUpRecommendFeatureInstaller.Family.THESEUS2.repository),
            followUpRecommendPlan(TAG_FOLLOW_UP_RECOMMEND_THESEUS, FollowUpRecommendFeatureInstaller.Family.THESEUS.repository)
        )
        DexAssistQuery.DETAIL_RELATE_GAME_COMPONENT -> listOf(detailRelateGameInPkgPlan(), detailRelateGameBindUsesPlan())
        DexAssistQuery.LEGACY_STORY_DANMAKU_BIND -> listOf(legacyStoryDanmakuBindPlan())
        DexAssistQuery.PLAYER_SPEED_THESEUS2_LONG_PRESS -> listOf(theseus2LongPressLaunchPlan(), theseus2LongPressPortPlan())
        DexAssistQuery.KMP_GRPC_WIRE_ENGINE -> listOf(semiJoinPlan(TAG_KMP_GRPC_WIRE_ENGINE, classScan(E_IFACE), ownerGroup(1, 16, "on_next" to methodScan(E_NORMAL, eName("onNext"), eProto("([B)", TextOperation.PREFIX))), GraphJoinKey.SAME_ENTITY, true))
        DexAssistQuery.HOST_PERF_FEE_MMA_PROCESSOR -> listOf(hostPerfFeeMmaProcessorPlan())
        DexAssistQuery.HOST_PERF_AD_UI_EVENT_QUEUE -> listOf(hostPerfAdUiEventQueuePlan())
        else -> emptyList()
    }

    fun commentReplyMethodsForBinding(bindingDescriptor: String): EntityQuery = entityQuery(
        EntityRelation.METHOD_DEFS, E_NORMAL, eRet("V"), eParamCount(2, 5),
        eParam(0, dexType(CommentReplyButtonAdapter.COMMENT_ITEM)), eProto(bindingDescriptor, TextOperation.CONTAINS)
    )

    fun kmpGrpcWireMethodsForHandler(handlerDescriptor: String): EntityQuery = entityQuery(
        EntityRelation.METHOD_DEFS, E_NORMAL, E_PUBLIC, E_NON_STATIC, eRet("V"), eParamCount(4, 6),
        eProto("[B", TextOperation.CONTAINS), eProto(handlerDescriptor, TextOperation.CONTAINS)
    )

    private fun commentReplyMapperPlan(): DexGraphPlan {
        val item = dexType("com.bilibili.app.comment3.data.model.CommentItem")
        val reply = dexType("com.bapis.bilibili.main.community.reply.v1.ReplyInfo")
        val content = dexType("com.bapis.bilibili.main.community.reply.v1.Content")
        return usesPlan(TAG_COMMENT_REPLY_MAPPER, rStatic(), mMeta(mRet(item), mParamCount(1, 8), mParam(0, reply)),
            ReflectionMethodPredicate.invokesAll(inv(reply, "getId", params = 0), inv(reply, "getContent", ret = content, params = 0), inv(item, "<init>", ret = "V")), fallbackOnly = true)
    }

    private fun speedFactory4ParamPlan() = usesPlan(
        TAG_SPEED_FACTORY_4PARAM, rStatic(), mMeta(mRet(LIST), mProto("(${dexType(PlayerSpeedLocator.MEDIA_RESOURCE)}Ljava/lang/Integer;ZI)Ljava/util/List;")),
        ReflectionMethodPredicate.invokesAll(inv("Ljava/util/ArrayList;", "add", proto = "(Ljava/lang/Object;)Z"))
    )

    private fun speedCompactOpenPlan() = DexGraphPlan.MethodType(
        TAG_SPEED_COMPACT_OPEN,
        MethodTypeQuery(MethodTypePredicate.all(
            MethodTypePredicate.metadata(mAll(M_STATIC, mRet("V"), mParamCount(1))),
            MethodTypePredicate.stringsAll(exactText(PlayerSpeedMenuAdapter.OPEN_MARK)),
            MethodTypePredicate.typesAll(MethodTypeTarget(exactText(dexType(PlayerSpeedLocator.THESEUS_SPEED_WIDGET)), TypeUseOpcode.NEW_INSTANCE))
        ), QueryIntent.ENUMERATE, MAX_RESULTS, GRAPH_MAX_WORK, emptyList())
    )

    private fun composeGroupedFallbackPlan() = methodEntityPlan(
        TAG_COMPOSE_GROUPED_FALLBACK, E_STATIC, eRet("V"),
        eProto("(Ljava/util/List;Lkotlin/jvm/functions/Function1;Landroidx/compose/ui/Modifier;Landroidx/compose/foundation/layout/PaddingValues;Landroidx/compose/runtime/Composer;II)V"), fallbackOnly = true
    )

    private fun composeGroupedItemFallbackPlan() = methodEntityPlan(
        TAG_COMPOSE_GROUPED_ITEM_FALLBACK, *eStaticVoid(eParamCount(6), nonSystemParameter(0L), *eParams(1, PADDING_VALUES, "Z", MODIFIER, COMPOSER, "I")), fallbackOnly = true
    )

    private fun composeLegacyRowFallbackPlan() = methodEntityPlan(
        TAG_COMPOSE_LEGACY_ROW_FALLBACK,
        *eStaticVoid(eParamCount(8, 9), eParam(0, "Lkntr/common/bilitheme/compose/bottomsheet/", TextOperation.PREFIX), *eParams(1, STR, PAINTER, MODIFIER, PAINTER),
            eAny(eAll(eParamCount(8), *eParams(5, COMPOSER, "I", "I")), eAll(eParamCount(9), *eParams(5, "Z", COMPOSER, "I", "I")))),
        fallbackOnly = true
    )

    private fun pausedAdCountdownPlan() = graphPlan(
        TAG_PAUSED_AD_COUNTDOWN,
        ownerGroup(4, 64, "svc" to fieldType(dexType(PausedAdDexAdapter.PAUSED_SERVICE)), "bar" to fieldType("Lcom/bapis/bilibili/app/viewunite/v1/KPauseBar;"),
            "label" to fieldScan(eName("label"), eType("I")), "resume" to methodScan(eName("invokeSuspend"), eProto(INVOKE_SUSPEND_PROTO))), true
    )

    private fun pausedAdCountdownInvokePlan(): DexGraphPlan = usesPlan(
        TAG_PAUSED_AD_COUNTDOWN_USES, nonStaticMethod(), mMeta(M_NORMAL, mName("invokeSuspend"), mProto(INVOKE_SUSPEND_PROTO)),
        ReflectionMethodPredicate.invokesAll(inv("Lcom/bilibili/gripper/api/ad/biz/videodetail/pausedpage/IVDPausedPage;", "getCountDownView")), fallbackOnly = true
    )

    private fun pausedAdRequestApiPlan(): DexGraphPlan = methodEntityPlan(
        TAG_PAUSED_AD_REQUEST_API, E_NORMAL, eProto(PauseRequestCoverage.API_REQUEST_PARAMETERS.joinToString("", "(", ")Ljava/lang/Object;", transform = ::dexType)), fallbackOnly = true
    )

    private fun brandSplashKntrPageMeta(withNonSystem0: Boolean): ReflectionMethodPredicate = mMeta(
        *buildList {
            add(M_NORMAL); add(M_STATIC); add(mRet("V")); add(mParamCount(6, 7))
            if (withNonSystem0) add(nonSystemMethodParameter(0L))
            add(mParam(1, FN0)); add(mParam(2, MODIFIER))
            add(MethodPredicate.any(mParam(3, FN0), mParam(3, STR)))
            add(MethodPredicate.any(mParam(4, COMPOSER), mParam(5, COMPOSER)))
        }.toTypedArray()
    )

    private fun brandSplashKntrPagePlan() = usesPlan(
        TAG_BRAND_SPLASH_KNTR_PAGE, rStatic(), brandSplashKntrPageMeta(false),
        ReflectionMethodPredicate.stringsAll(StaticTextMatch(TextOperation.CONTAINS, BrandSplashKntrAdapter.PAGE_TRACE_MARK)), fallbackOnly = true
    )

    private fun brandSplashKntrPageFallbackPlan() = usesPlan(
        TAG_BRAND_SPLASH_KNTR_PAGE_FALLBACK, rStatic(), brandSplashKntrPageMeta(true),
        ReflectionMethodPredicate.any(
            ReflectionMethodPredicate.fieldsAny(FieldTarget(type = exactText("Lkntr/srcs/app/splash/brand/model/BrandSplashMode;")), FieldTarget(type = exactText("Lkntr/srcs/app/splash/brand/model/BrandSplashSource;"))),
            ReflectionMethodPredicate.invokesAny(inv(ret = "Lkntr/srcs/app/splash/brand/model/BrandSplashMode;"), inv(ret = "Lkntr/srcs/app/splash/brand/model/BrandSplashSource;"))
        ), fallbackOnly = true
    )

    private fun homeTopBarPlan(tag: String) = graphPlan(
        tag,
        ownerGroup(3, 32,
            "backdrop" to methodScan(*eStaticVoid(nonSystemParameter(0L), *eParams(1, FN1, COMPOSER, "I"), eOptTrailingInt(4))),
            "actions" to methodScan(*eStaticVoid(nonSystemParameter(0L), *eParams(1, MODIFIER, FN1, COMPOSER, "I"), eOptTrailingInt(5))),
            "foreground" to methodScan(*eStaticVoid(nonSystemParameter(0L), *eParams(1, "F", MODIFIER, "Z", "F", FN1, COMPOSER, "I"), eOptTrailingInt(8)))
        ), true
    )

    private fun homeTopContentClosurePlan() = graphPlan(
        TAG_HOME_CHROME_TOP_CONTENT_CLOSURE_FALLBACK,
        ownerGroup(4, 64, "scroll" to fieldType(SCROLL_STATE), "f3" to fieldType(FN3),
            "state_anchor" to fieldScan(eAny(eType(COMPOSABLE_LAMBDA), eType(MUTABLE_INT_STATE))),
            "invoke" to methodScan(E_NORMAL, eName("invoke"), eAny(eProto("(Ljava/lang/Object;Ljava/lang/Object;)Ljava/lang/Object;"), eProto("(Landroidx/compose/runtime/Composer;I)V")))), true
    )

    private fun homeBottomContentClosurePlan() = graphPlan(
        TAG_HOME_CHROME_BOTTOM_CONTENT_CLOSURE_FALLBACK,
        ownerGroup(5, 64, "list" to fieldType(LIST), "f4" to fieldType(FN4), "state" to fieldType(MUTABLE_STATE), "map" to fieldType(SNAPSHOT_MAP),
            "invoke" to methodScan(E_NORMAL, eName("invoke"), eAny(
                eProto("(Ljava/lang/Object;Ljava/lang/Object;)Ljava/lang/Object;"), eProto("(Ljava/lang/Object;Ljava/lang/Object;Ljava/lang/Object;)Ljava/lang/Object;"),
                eProto("(Landroidx/compose/foundation/layout/BoxWithConstraintsScope;Landroidx/compose/runtime/Composer;I)V"), eProto("(Landroidx/compose/runtime/Composer;I)V")
            ))), true
    )

    private fun followUpRecommendPlan(tag: String, repository: String) = methodEntityPlan(
        tag, E_CTOR, eParamCount(2, 4), eParam(0, dexType(repository)), eProto("Lkotlin/coroutines/Continuation;)V", TextOperation.CONTAINS)
    )

    private fun detailRelateGameInPkgPlan() = methodEntityPlan(
        TAG_DETAIL_RELATE_GAME_IN_PKG, E_NORMAL, eOwner("L${DetailRelateGameAdapter.RELATE_GAME_PACKAGE.replace('.', '/')}/", TextOperation.PREFIX),
        eParamCount(3), *eParams(0, CTX, "Landroid/view/LayoutInflater;", "Landroid/view/ViewGroup;")
    )

    private fun detailRelateGameBindUsesPlan(): DexGraphPlan = usesPlan(
        TAG_DETAIL_RELATE_GAME_BIND_USES, nonStaticMethod(), mMeta(M_NORMAL, mParamCount(2), mParam(1, CONTINUATION), mRet(OBJ)),
        ReflectionMethodPredicate.any(
            ReflectionMethodPredicate.invokesAll(inv("Ltv/danmaku/bili/widget/ratingbar/ReviewRatingBar;", "setRating", proto = "(F)V")),
            ReflectionMethodPredicate.stringsAll(exactText("foreign_link_from_spmid"), exactText("content_id"), exactText("from_spmid"))
        )
    )

    private fun legacyStoryDanmakuBindPlan(): DexGraphPlan = methodEntityPlan(
        TAG_LEGACY_STORY_DANMAKU_BIND, E_NORMAL, eOwner(dexType(LegacyStoryDanmakuAccess.OWNER)), eRet("V"), eParamCount(2), eParam(1, "I")
    )

    private fun theseus2LongPressLaunchPlan() = methodEntityPlan(
        TAG_THESEUS2_LONG_PRESS_LAUNCH, E_CTOR, eProto("(${dexType(PlayerSpeedLocator.THESEUS2_SPEED_SERVICE)}FLjava/lang/Object;Lkotlin/coroutines/Continuation;)V")
    )

    private fun theseus2LongPressPortPlan(): DexGraphPlan {
        val svc = dexType(PlayerSpeedLocator.THESEUS2_SPEED_SERVICE)
        return graphPlan(TAG_THESEUS2_LONG_PRESS_PORT, ownerGroup(3, 16, "svc" to fieldType(svc), "ctor" to methodScan(E_CTOR, eProto("($svc)V")), "start" to methodScan(E_NORMAL, eProto("()Ljava/lang/Float;"))))
    }

    private fun hostPerfFeeMmaProcessorPlan(): DexGraphPlan = methodEntityPlan(
        TAG_HOST_PERF_FEE_MMA_PROCESSOR,
        E_NORMAL, E_NON_STATIC, E_NON_ABSTRACT, eRet("V"), eParamCount(2),
        eParam(0, dexType(HostPerfOptimizationAdapter.FEE_MMA_BASE_RECORD)),
        nonSystemParameter(1L),
        fallbackOnly = true
    )

    private fun hostPerfAdUiEventQueuePlan(): DexGraphPlan = graphPlan(
        TAG_HOST_PERF_AD_UI_EVENT_QUEUE,
        ownerGroup(
            4, 32,
            "enqueue" to methodScan(E_NORMAL, E_STATIC, eProto("(${dexType(HostPerfOptimizationAdapter.FASTJSON_OBJECT)})V")),
            "flush" to methodScan(E_NORMAL, E_STATIC, eProto("(Z)V")),
            "flag" to fieldType("Ljava/util/concurrent/atomic/AtomicBoolean;"),
            "count" to fieldType("I")
        ),
        fallbackOnly = true
    )

    // --- 零额外嵌套 QueryIR DSL 辅助 ---
    private val E_NORMAL = EntityPredicate.normalMethod(); private val E_CTOR = EntityPredicate.constructor()
    private val E_STATIC = EntityPredicate.flags(RawFlagOperation.CONTAINS, RawDexFlags(Modifier.STATIC.toLong()))
    private val E_NON_STATIC = EntityPredicate.not(E_STATIC)
    private val E_NON_ABSTRACT = EntityPredicate.not(EntityPredicate.flags(RawFlagOperation.CONTAINS, RawDexFlags(Modifier.ABSTRACT.toLong())))
    private val E_PUBLIC = EntityPredicate.flags(RawFlagOperation.CONTAINS, RawDexFlags(Modifier.PUBLIC.toLong()))
    private val E_IFACE = EntityPredicate.flags(RawFlagOperation.CONTAINS, RawDexFlags(Modifier.INTERFACE.toLong()))
    private val M_NORMAL = MethodPredicate.normalMethod()
    private val M_STATIC = MethodPredicate.flags(RawFlagOperation.CONTAINS, RawDexFlags(Modifier.STATIC.toLong()))

    private fun entityQuery(relation: EntityRelation, vararg p: EntityPredicate) = EntityQuery(relation, if (p.size == 1) p[0] else EntityPredicate.all(*p), QueryIntent.ENUMERATE, MAX_RESULTS, GRAPH_MAX_WORK)
    private fun methodEntityPlan(tag: String, vararg p: EntityPredicate, fallbackOnly: Boolean = false) = DexGraphPlan.Entity(tag, entityQuery(EntityRelation.METHOD_DEFS, *p), fallbackOnly)
    private fun classEntityPlan(tag: String, vararg p: EntityPredicate, fallbackOnly: Boolean = false) = DexGraphPlan.Entity(tag, entityQuery(EntityRelation.CLASS_DEFS, *p), fallbackOnly)
    private fun usesPlan(tag: String, vararg p: ReflectionMethodPredicate, fallbackOnly: Boolean = false) = DexGraphPlan.MethodUses(tag, ReflectionMethodUsesQuery(ReflectionMethodPredicate.all(*p), QueryIntent.ENUMERATE, MAX_RESULTS, GRAPH_MAX_WORK), fallbackOnly)
    private fun graphPlan(tag: String, expr: GraphExpression, fallbackOnly: Boolean = false) = DexGraphPlan.Graph(tag, GraphQuery(expr, QueryIntent.ENUMERATE, MAX_RESULTS, GRAPH_MAX_WORK), fallbackOnly)
    private fun semiJoinPlan(tag: String, left: GraphExpression, right: GraphExpression, key: GraphJoinKey, fallbackOnly: Boolean) = graphPlan(tag, GraphExpression.semiJoin(left, right, key), fallbackOnly)

    private fun entityScan(relation: EntityRelation, p: EntityPredicate) = GraphExpression.scan(relation, GraphPredicate.from(p))
    private fun fieldScan(vararg p: EntityPredicate) = entityScan(EntityRelation.FIELD_DEFS, if (p.size == 1) p[0] else eAll(*p))
    private fun fieldType(desc: String) = fieldScan(eType(desc))
    private fun methodScan(vararg p: EntityPredicate) = entityScan(EntityRelation.METHOD_DEFS, if (p.size == 1) p[0] else eAll(*p))
    private fun classScan(vararg p: EntityPredicate) = entityScan(EntityRelation.CLASS_DEFS, if (p.size == 1) p[0] else eAll(*p))
    private fun ownerGroup(min: Long, max: Long, vararg roles: Pair<String, GraphExpression>) =
        GraphExpression.groupByOwner(roles.map { (r, e) -> GraphExpression.label(e, r) }, min, max, roles.map { it.first }, GraphRolePolicy.DISTINCT)

    private fun eAll(vararg p: EntityPredicate) = EntityPredicate.all(*p)
    private fun eAny(vararg p: EntityPredicate) = EntityPredicate.any(*p)
    private fun eText(f: EntityTextField, v: String, op: TextOperation = TextOperation.EXACT) = EntityPredicate.text(f, op, v)
    private fun eName(v: String) = eText(EntityTextField.NAME, v)
    private fun eRet(v: String) = eText(EntityTextField.RETURN_TYPE, v)
    private fun eProto(v: String, op: TextOperation = TextOperation.EXACT) = eText(EntityTextField.PROTOTYPE, v, op)
    private fun eOwner(v: String, op: TextOperation = TextOperation.EXACT) = eText(EntityTextField.OWNER, v, op)
    private fun eType(v: String) = eText(EntityTextField.TYPE, v)
    private fun eSuper(v: String) = eText(EntityTextField.SUPERCLASS, v)
    private fun eIface(v: String) = eText(EntityTextField.DIRECT_INTERFACE, v)
    private fun eParam(i: Int, v: String, op: TextOperation = TextOperation.EXACT) = EntityPredicate.parameter(i.toLong(), op, v)
    private fun eParams(start: Int, vararg types: String) = Array(types.size) { i -> eParam(start + i, types[i]) }
    private fun eParamCount(n: Int) = EntityPredicate.parameterCount(n.toLong())
    private fun eParamCount(min: Int, max: Int) = EntityPredicate.parameterCount(min.toLong(), max.toLong())
    private fun eStaticVoid(vararg rest: EntityPredicate) = arrayOf(E_NORMAL, E_STATIC, eRet("V"), *rest)
    private fun eOptTrailingInt(base: Int) = eAny(eParamCount(base), eAll(eParamCount(base + 1), eParam(base, "I")))

    private fun rStatic() = ReflectionMethodPredicate.reflectionFlags(RawFlagOperation.CONTAINS, ReflectionFlags(Modifier.STATIC.toLong()))
    private fun rPublic() = ReflectionMethodPredicate.reflectionFlags(RawFlagOperation.CONTAINS, ReflectionFlags(Modifier.PUBLIC.toLong()))
    private fun nonStaticMethod() = ReflectionMethodPredicate.not(rStatic())
    private fun mAll(vararg p: MethodPredicate) = if (p.size == 1) p[0] else MethodPredicate.all(*p)
    private fun mMeta(vararg p: MethodPredicate) = ReflectionMethodPredicate.metadata(mAll(*p))
    private fun mName(v: String) = MethodPredicate.text(MethodTextField.NAME, TextOperation.EXACT, v)
    private fun mRet(v: String) = MethodPredicate.text(MethodTextField.RETURN_TYPE, TextOperation.EXACT, v)
    private fun mProto(v: String) = MethodPredicate.text(MethodTextField.PROTOTYPE, TextOperation.EXACT, v)
    private fun mParam(i: Int, v: String) = MethodPredicate.parameter(i.toLong(), TextOperation.EXACT, v)
    private fun mParamCount(n: Int) = MethodPredicate.parameterCount(n.toLong())
    private fun mParamCount(min: Int, max: Int) = MethodPredicate.parameterCount(min.toLong(), max.toLong())
    private fun inv(owner: String? = null, name: String? = null, proto: String? = null, ret: String? = null, params: Int? = null) = InvokeTarget(
        owner = owner?.let(::exactText), name = name?.let(::exactText), prototype = proto?.let(::exactText),
        returnType = ret?.let(::exactText), minParameters = params?.toLong(), maxParameters = params?.toLong()
    )
    private fun nonSystemParameter(index: Long) = EntityPredicate.not(EntityPredicate.any(
        *(SYSTEM_DESCRIPTOR_PREFIXES + "[").map { EntityPredicate.parameter(index, TextOperation.PREFIX, it) }.toTypedArray(),
        *PRIMITIVE_DESCRIPTORS.map { EntityPredicate.parameter(index, TextOperation.EXACT, it) }.toTypedArray()
    ))
    private fun nonSystemMethodParameter(index: Long) = MethodPredicate.not(MethodPredicate.any(
        *(SYSTEM_DESCRIPTOR_PREFIXES + "[").map { MethodPredicate.parameter(index, TextOperation.PREFIX, it) }.toTypedArray(),
        *PRIMITIVE_DESCRIPTORS.map { MethodPredicate.parameter(index, TextOperation.EXACT, it) }.toTypedArray()
    ))
    private fun exactText(value: String) = StaticTextMatch(TextOperation.EXACT, value)
    private fun dexType(type: String) = when (type) {
        "void" -> "V"; "boolean" -> "Z"; "int" -> "I"; "long" -> "J"; "float" -> "F"; else -> "L${type.replace('.', '/')};"
    }
}

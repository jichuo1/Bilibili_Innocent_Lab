package com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter

import com.Bilibili_Innocent_Lab.xposedmodule.hook.VersionAdapter
import com.Bilibili_Innocent_Lab.xposedmodule.hook.VersionAdapter.AdaptDiagnostic
import com.Bilibili_Innocent_Lab.xposedmodule.hook.VersionAdapter.AdaptResult
import com.Bilibili_Innocent_Lab.xposedmodule.hook.VersionAdapter.AdaptState
import com.Bilibili_Innocent_Lab.xposedmodule.hook.VersionAdapter.AssistHistory
import com.Bilibili_Innocent_Lab.xposedmodule.hook.VersionAdapter.CommentComposeMenuPoints
import com.Bilibili_Innocent_Lab.xposedmodule.hook.VersionAdapter.CommentPurifyPoints
import com.Bilibili_Innocent_Lab.xposedmodule.hook.VersionAdapter.HomeTabPoints
import com.Bilibili_Innocent_Lab.xposedmodule.hook.VersionAdapter.HomeTopBarPoints
import com.Bilibili_Innocent_Lab.xposedmodule.hook.VersionAdapter.HookPoint
import com.Bilibili_Innocent_Lab.xposedmodule.hook.VersionAdapter.PlayerQualityPoints
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.AdaptJsonCodec.decodeStrictHook
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.AdaptJsonCodec.decodeStrictObj
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.AdaptJsonCodec.decodeStrictStr
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.AdaptResultValidator.isValidHookPoint
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.dex.DexAssistQuery
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.dex.DexAssistResult
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.dex.DexAssistSession
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.locators.CommentLocator
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.locators.MineAndHomeUiLocator
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.DetailUnitedPresentationPurifyPolicy
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.PauseRequestCoverage
import com.Bilibili_Innocent_Lab.xposedmodule.hook.hostui.chrome.HomeChromeSemanticsPoint
import com.Bilibili_Innocent_Lab.xposedmodule.hook.hostui.chrome.HostComposeSemanticsAccess
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.KavaMemberLookup
import org.json.JSONObject
import kotlin.reflect.KMutableProperty1
import kotlin.reflect.KProperty1

/** 适配刷新与 DEX 查询上下文配置开关集合。 */
internal data class DexFeatureFlags(
    val kotlinDefaultWordsEnabled: Boolean = false,
    val sponsorBlockEnabled: Boolean = false,
    val commentClassicStyleEnabled: Boolean = false,
    val playerPopupPromotionEnabled: Boolean = false,
    val brandSplashCustomEnabled: Boolean = false,
    val followFeedStyleEnabled: Boolean = false,
    val playerQualityEnabled: Boolean = false,
    val playerSpeedMenuEnabled: Boolean = false,
    val playerSpeedSessionEnabled: Boolean = false,
    val playerSpeedCalculatorEnabled: Boolean = false,
    val weChatShareEnabled: Boolean = false,
    val searchHomeRecommendEnabled: Boolean = false,
    val playerEndPageRecommendEnabled: Boolean = false,
    val homeChromeEnabled: Boolean = false,
    val homeChromeIconOnly: Boolean = false,
    val homeTopTabCenteringEnabled: Boolean = false,
    val systemEnvironmentEnabled: Boolean = false,
    val blockUpdateEnabled: Boolean = false,
    val commentTopologyEnabled: Boolean = false,
    val kmpGrpcWireEnabled: Boolean = false,
    val cloudKeyFreezeEnabled: Boolean = false,
    val incognitoPrivacyEnabled: Boolean = false,
    val detailSpecialTagEnabled: Boolean = false,
    val commentReplyButtonEnabled: Boolean = false,
    val guestBrowsingEnabled: Boolean = false,
    val homeRecommendEarlyLoadEnabled: Boolean = false,
    val commentQuickReplyEnabled: Boolean = false,
    val pausedAdEnabled: Boolean = false,
    val brandSplashSkipEnabled: Boolean = false,
    val aiDeclaredVideoEnabled: Boolean = false,
    val followUpRecommendEnabled: Boolean = false,
    val detailRelateGameEnabled: Boolean = false,
    val storyDanmakuToggleHidden: Boolean = false,
    val playerSpeedLongPressEnabled: Boolean = false,
    val splashAutoNightEnabled: Boolean = false,
    val homeTabsRequested: Boolean = true
)

internal data class DexFeatureRefreshContext(val loader: ClassLoader, val hostVersionCode: Int, val flags: DexFeatureFlags)

/** 后台 `adapt()` 规划与执行阶段统一上下文（历史诊断 O(1) 查询，与冷启动刷新共享同套判据结构）。 */
internal class DexAdaptContext(
    val loader: ClassLoader,
    val hostVersionCode: Int,
    val flags: DexFeatureFlags,
    val plan: AdaptPlan,
    val previous: AdaptResult?,
    val draft: AdaptResultDraft,
    private val attemptedPredicate: (AdaptDiagnostic) -> Boolean,
    val directPlayerQuality: PlayerQualityPoints? = null,
    val isRefreshOnly: Boolean = false
) {
    private val prevDiags: Map<String, AdaptDiagnostic> = previous?.diagnosticsById.orEmpty()
    fun wasMissing(id: String): Boolean = prevDiags[id]?.let(attemptedPredicate) == true
    fun wasFoundOrMissing(id: String): Boolean = prevDiags[id]?.let { it.state == AdaptState.FOUND || attemptedPredicate(it) } == true
}

internal class DexAdaptPlanBundle(val queries: Set<DexAssistQuery>, val tokens: Map<String, Any?>)
internal data class DexFeatureOutcome<T>(val value: T, val diagnostic: AdaptDiagnostic)

/**
 * 单个 DEX 辅助定位特性的单一真值契约：统一承载域归属、查询集合、诊断 ID、JSON 编解码、
 * 结构校验、缓存合并、失效域剥离、冷启动刷新判定与后台 `adapt()` 规划执行。
 */
internal interface DexFeatureAdapter<T> {
    val featureId: String
    val domain: AdaptDomain
    val diagnosticIds: Set<String>
    val queries: Set<DexAssistQuery>
    val jsonKey: String? get() = null
    val retainMissingOnQuickLocate: Boolean get() = true
    val domainsByDiagnostic: Map<String, AdaptDomain> get() = diagnosticIds.associateWith { domain }
    val domainsByQuery: Map<DexAssistQuery, AdaptDomain> get() = queries.associateWith { domain }

    fun readValue(result: AdaptResult): T
    fun mergeValue(live: T, cached: T): T
    fun mergeInto(live: AdaptResult, cached: AdaptResult, draft: AdaptResultDraft) {}
    fun encodeToJson(result: AdaptResult, out: JSONObject) {}
    fun decodeInto(obj: JSONObject, draft: AdaptResultDraft): Boolean = true
    fun validate(result: AdaptResult): Boolean = true
    fun stripInto(draft: AdaptResultDraft) {}
    fun needsRefresh(context: DexFeatureRefreshContext, value: AdaptResult): Boolean
    fun plan(ctx: DexAdaptContext, outQueries: MutableSet<DexAssistQuery>): Any? = null
    fun execute(ctx: DexAdaptContext, dexAssist: DexAssistSession?, token: Any?, draft: AdaptResultDraft, diagnostics: MutableList<AdaptDiagnostic>) {}
}

internal class StandardDexFeatureAdapter<T>(
    override val featureId: String,
    override val domain: AdaptDomain,
    override val diagnosticIds: Set<String>,
    override val queries: Set<DexAssistQuery>,
    override val jsonKey: String? = null,
    override val retainMissingOnQuickLocate: Boolean = true,
    override val domainsByDiagnostic: Map<String, AdaptDomain> = diagnosticIds.associateWith { domain },
    override val domainsByQuery: Map<DexAssistQuery, AdaptDomain> = queries.associateWith { domain },
    private val reader: (AdaptResult) -> T,
    private val draftProp: KMutableProperty1<AdaptResultDraft, T>? = null,
    private val emptyValue: T? = null,
    private val merger: (live: T, cached: T) -> T = { live, cached -> live ?: cached },
    private val encoder: ((JSONObject, T) -> Unit)? = null,
    private val decoder: ((JSONObject, AdaptResultDraft) -> Boolean)? = null,
    private val validator: ((T) -> Boolean)? = null,
    private val refreshPredicate: ((DexFeatureRefreshContext, AdaptResult) -> Boolean)? = null,
    private val planner: ((DexAdaptContext, MutableSet<DexAssistQuery>) -> Any?)? = null,
    private val executor: ((DexAdaptContext, DexAssistSession?, Any?, AdaptResultDraft, MutableList<AdaptDiagnostic>) -> Unit)? = null
) : DexFeatureAdapter<T> {

    override fun readValue(result: AdaptResult): T = reader(result)
    override fun mergeValue(live: T, cached: T): T = merger(live, cached)
    override fun mergeInto(live: AdaptResult, cached: AdaptResult, draft: AdaptResultDraft) {
        draftProp?.set(draft, merger(reader(live), reader(cached)))
    }
    override fun encodeToJson(result: AdaptResult, out: JSONObject) { encoder?.invoke(out, reader(result)) }
    override fun decodeInto(obj: JSONObject, draft: AdaptResultDraft): Boolean = decoder?.invoke(obj, draft) ?: true
    override fun validate(result: AdaptResult): Boolean = validator?.invoke(reader(result)) ?: true
    @Suppress("UNCHECKED_CAST")
    override fun stripInto(draft: AdaptResultDraft) { draftProp?.set(draft, emptyValue as T) }

    override fun needsRefresh(context: DexFeatureRefreshContext, value: AdaptResult): Boolean {
        refreshPredicate?.let { return it(context, value) }
        val p = planner ?: return false
        val out = linkedSetOf<DexAssistQuery>()
        p(
            DexAdaptContext(
                context.loader, context.hostVersionCode, context.flags, AdaptPlan.full(),
                value, AdaptResultDraft(), AdaptAssistGate::isAttemptedInCache, isRefreshOnly = true
            ),
            out
        )
        return out.isNotEmpty()
    }

    override fun plan(ctx: DexAdaptContext, outQueries: MutableSet<DexAssistQuery>): Any? = planner?.invoke(ctx, outQueries)
    override fun execute(ctx: DexAdaptContext, dexAssist: DexAssistSession?, token: Any?, draft: AdaptResultDraft, diagnostics: MutableList<AdaptDiagnostic>) {
        executor?.invoke(ctx, dexAssist, token, draft, diagnostics)
    }

    companion object {
        fun failedDexReason(dexAssist: DexAssistSession?, planned: Iterable<DexAssistQuery>): String? =
            planned.firstNotNullOfOrNull { query ->
                val result = dexAssist?.result(query) as? DexAssistResult.Unavailable
                result?.reason?.takeUnless { it == DexAssistResult.Reason.NO_MATCH || it == DexAssistResult.Reason.TOO_MANY_MATCHES }
                    ?.name?.lowercase()
            }

        inline fun buildApplicableDiagnostic(
            diagnosticId: String,
            enabled: Boolean,
            applicable: Boolean,
            directFound: Boolean,
            ready: Boolean,
            planned: Boolean,
            previouslyMissing: Boolean,
            dexAssist: DexAssistSession?,
            query: DexAssistQuery,
            crossinline verifiedDetail: () -> String = { "verified" },
            disabledDetail: String = if (previouslyMissing) "feature-disabled:cached-attempt-preserved" else "feature-disabled",
            crossinline candidateFailureDetail: (DexAssistResult.Candidates) -> String = { "unavailable-or-ambiguous:${it.methods.size}" }
        ): AdaptDiagnostic = AdaptDiagnostic(
            diagnosticId,
            when {
                ready -> AdaptState.FOUND
                enabled && applicable && (planned || previouslyMissing) -> AdaptState.MISSING
                !enabled && previouslyMissing -> AdaptState.MISSING
                else -> AdaptState.NOT_APPLICABLE
            },
            when {
                !enabled -> disabledDetail
                !applicable -> if (previouslyMissing) "cached-attempt-preserved" else "not-applicable-host"
                directFound && ready -> "direct"
                ready -> verifiedDetail()
                !planned -> "cached-attempt-preserved"
                dexAssist == null -> "no-dex-source"
                else -> when (val o = dexAssist.result(query)) {
                    is DexAssistResult.Unavailable -> o.reason.name.lowercase()
                    is DexAssistResult.Candidates -> candidateFailureDetail(o)
                }
            }
        )

        inline fun <T> locateAndDiagnoseApplicable(
            loader: ClassLoader,
            dexAssist: DexAssistSession?,
            diagnosticId: String,
            enabled: Boolean,
            planned: Boolean,
            previouslyMissing: Boolean,
            query: DexAssistQuery,
            crossinline applicableCheck: (ClassLoader) -> Boolean,
            crossinline directFoundCheck: (ClassLoader) -> Boolean,
            crossinline locateBlock: () -> T,
            crossinline readyCheck: (T) -> Boolean,
            crossinline verifiedDetail: () -> String = { "verified" },
            disabledDetail: String = if (previouslyMissing) "feature-disabled:cached-attempt-preserved" else "feature-disabled",
            crossinline candidateFailureDetail: (DexAssistResult.Candidates) -> String = { "unavailable-or-ambiguous:${it.methods.size}" }
        ): DexFeatureOutcome<T> {
            val located = locateBlock()
            val applicable = enabled && applicableCheck(loader)
            val directFound = applicable && directFoundCheck(loader)
            val ready = enabled && (directFound || readyCheck(located))
            return DexFeatureOutcome(
                located,
                buildApplicableDiagnostic(
                    diagnosticId, enabled, applicable, directFound, ready, planned, previouslyMissing,
                    dexAssist, query, verifiedDetail, disabledDetail, candidateFailureDetail
                )
            )
        }

        inline fun <T> locateAndDiagnoseDirectOrVerified(
            loader: ClassLoader,
            dexAssist: DexAssistSession?,
            diagnosticId: String,
            enabled: Boolean,
            planned: Boolean,
            previouslyMissing: Boolean,
            query: DexAssistQuery,
            plannedFailureOverride: String? = null,
            crossinline directFoundCheck: (ClassLoader) -> Boolean,
            crossinline locateBlock: () -> T,
            crossinline readyCheck: (T) -> Boolean,
            crossinline candidateFailureDetail: (DexAssistResult.Candidates) -> String = { "unavailable-or-ambiguous:${it.methods.size}" }
        ): DexFeatureOutcome<T> {
            val located = locateBlock()
            val directFound = enabled && directFoundCheck(loader)
            val ready = enabled && (directFound || readyCheck(located))
            return DexFeatureOutcome(
                located,
                AdaptDiagnostic(
                    diagnosticId,
                    when { ready -> AdaptState.FOUND; enabled || previouslyMissing -> AdaptState.MISSING; else -> AdaptState.NOT_APPLICABLE },
                    when {
                        !enabled -> if (previouslyMissing) "feature-disabled:cached-attempt-preserved" else "feature-disabled"
                        directFound -> "direct"
                        ready -> "verified"
                        !planned -> "cached-attempt-preserved"
                        dexAssist == null -> "no-dex-source"
                        plannedFailureOverride != null -> plannedFailureOverride
                        else -> when (val o = dexAssist.result(query)) {
                            is DexAssistResult.Unavailable -> o.reason.name.lowercase()
                            is DexAssistResult.Candidates -> candidateFailureDetail(o)
                        }
                    }
                )
            )
        }
    }
}

/**
 * 全量 DEX 特性单一真值注册表（38 项）：
 * 32 项直接以同一 `planner` 统一驱动冷启动 `requiresFeatureRefresh` 与后台 `adapt()` 规划，
 * 杜绝「刷新判定与后台规划口径漂移」及「新增特性漏改编解码/校验/合并/域剥离」。
 */
internal object DexFeatureRegistry {

    internal fun AdaptResult.isDiagnosticAttemptedInCache(id: String): Boolean =
        diagnosticsById[id]?.let(AdaptAssistGate::isAttemptedInCache) == true

    internal fun AdaptResult.isDiagnosticFoundOrAttempted(id: String): Boolean =
        diagnosticsById[id]?.let { it.state == AdaptState.FOUND || AdaptAssistGate.isAttemptedInCache(it) } == true

    private val CLASSES_FAILURE: (DexAssistResult.Candidates) -> String = { "unavailable-or-ambiguous:${it.classes.size}" }
    private val COMBINED_FAILURE: (DexAssistResult.Candidates) -> String = { "unavailable-or-ambiguous:${it.classes.size + it.methods.size}" }
    private val METHODS_FAILURE: (DexAssistResult.Candidates) -> String = { "unavailable-or-ambiguous:${it.methods.size}" }

    // --- 统一构造模板（单值 / HookPoint / 直接缓存兜底 / 多家族 Map） ---

    private fun <T> applicableFeature(
        featureId: String,
        domain: AdaptDomain,
        diagnosticId: String,
        query: DexAssistQuery,
        jsonKey: String,
        read: KProperty1<AdaptResult, T>,
        write: KMutableProperty1<AdaptResultDraft, T>,
        enabled: (DexFeatureFlags) -> Boolean,
        encoder: (JSONObject, T) -> Unit,
        decoder: (JSONObject, AdaptResultDraft) -> Boolean,
        validator: (T) -> Boolean,
        applicable: (ClassLoader) -> Boolean,
        direct: (ClassLoader) -> Boolean,
        resolve: (ClassLoader, T) -> Boolean,
        needsQuery: (ClassLoader, T, Boolean, Boolean) -> Boolean,
        locate: (ClassLoader, DexAssistSession?, Boolean, T, Boolean) -> T,
        candidateFailureDetail: (DexAssistResult.Candidates) -> String = METHODS_FAILURE
    ): StandardDexFeatureAdapter<T> = StandardDexFeatureAdapter(
        featureId = featureId, domain = domain, diagnosticIds = setOf(diagnosticId), queries = setOf(query), jsonKey = jsonKey,
        reader = read::get, draftProp = write, encoder = encoder, decoder = decoder, validator = validator,
        planner = { ctx, out ->
            @Suppress("UNCHECKED_CAST")
            val prev = ctx.previous?.let(read::get) as T
            val planned = needsQuery(ctx.loader, prev, enabled(ctx.flags), ctx.wasMissing(diagnosticId))
            if (planned) out.add(query)
            planned
        },
        executor = { ctx, dexAssist, token, draft, diags ->
            val en = enabled(ctx.flags); val planned = token == true
            @Suppress("UNCHECKED_CAST")
            val prev = ctx.previous?.let(read::get) as T
            val out = StandardDexFeatureAdapter.locateAndDiagnoseApplicable(
                ctx.loader, dexAssist, diagnosticId, en, planned, ctx.wasMissing(diagnosticId), query,
                applicable, direct, { locate(ctx.loader, dexAssist, en, prev, planned) }, { resolve(ctx.loader, it) },
                candidateFailureDetail = candidateFailureDetail
            )
            write.set(draft, out.value); diags += out.diagnostic
        }
    )

    private fun applicableString(
        id: String, domain: AdaptDomain, diag: String, query: DexAssistQuery, key: String,
        read: KProperty1<AdaptResult, String?>, write: KMutableProperty1<AdaptResultDraft, String?>,
        enabled: (DexFeatureFlags) -> Boolean, allow: (String) -> Boolean,
        applicable: (ClassLoader) -> Boolean, direct: (ClassLoader) -> Boolean,
        resolve: (ClassLoader, String?) -> Boolean, needsQuery: (ClassLoader, String?, Boolean, Boolean) -> Boolean,
        locate: (ClassLoader, DexAssistSession?, Boolean, String?, Boolean) -> String?,
        failureDetail: (DexAssistResult.Candidates) -> String = METHODS_FAILURE
    ) = applicableFeature(
        id, domain, diag, query, key, read, write, enabled,
        encoder = { o, v -> v?.let { o.put(key, it) } },
        decoder = { o, d -> o.decodeStrictStr(key, allow) { write.set(d, it) } },
        validator = { it == null || allow(it) },
        applicable = applicable, direct = direct, resolve = resolve, needsQuery = needsQuery, locate = locate,
        candidateFailureDetail = failureDetail
    )

    private fun applicableHook(
        id: String, domain: AdaptDomain, diag: String, query: DexAssistQuery, key: String,
        read: KProperty1<AdaptResult, HookPoint?>, write: KMutableProperty1<AdaptResultDraft, HookPoint?>,
        enabled: (DexFeatureFlags) -> Boolean, validHook: (HookPoint) -> Boolean,
        applicable: (ClassLoader) -> Boolean, direct: (ClassLoader) -> Boolean,
        resolve: (ClassLoader, HookPoint?) -> Boolean, needsQuery: (ClassLoader, HookPoint?, Boolean, Boolean) -> Boolean,
        locate: (ClassLoader, DexAssistSession?, Boolean, HookPoint?, Boolean) -> HookPoint?
    ) = applicableFeature(
        id, domain, diag, query, key, read, write, enabled,
        encoder = { o, v -> v?.let { o.put(key, it.toJson()) } },
        decoder = { o, d -> o.decodeStrictHook(key, validHook) { write.set(d, it) } },
        validator = { it == null || validHook(it) },
        applicable = applicable, direct = direct, resolve = resolve, needsQuery = needsQuery, locate = locate
    )

    private fun <T : Any> directVerified(
        id: String, domain: AdaptDomain, diag: String, query: DexAssistQuery, allQueries: Set<DexAssistQuery>, key: String,
        read: KProperty1<AdaptResult, T?>, write: KMutableProperty1<AdaptResultDraft, T?>,
        enabled: (DexFeatureFlags) -> Boolean, toJson: (T) -> JSONObject,
        decoder: (JSONObject, AdaptResultDraft) -> Boolean, validator: (T?) -> Boolean = { true },
        direct: (ClassLoader) -> Boolean, resolve: (ClassLoader, T?) -> Boolean,
        needsQuery: (ClassLoader, T?, Boolean, Boolean) -> Boolean,
        locate: (ClassLoader, DexAssistSession?, Boolean, T?, Boolean) -> T?,
        failureQueries: List<DexAssistQuery>? = null
    ) = StandardDexFeatureAdapter<T?>(
        featureId = id, domain = domain, diagnosticIds = setOf(diag), queries = allQueries, jsonKey = key,
        reader = read::get, draftProp = write,
        encoder = { o, v -> v?.let { o.put(key, toJson(it)) } }, decoder = decoder, validator = validator,
        planner = { ctx, out ->
            val planned = needsQuery(ctx.loader, ctx.previous?.let(read::get), enabled(ctx.flags), ctx.wasMissing(diag))
            if (planned) out.addAll(allQueries)
            planned
        },
        executor = { ctx, dexAssist, token, draft, diags ->
            val en = enabled(ctx.flags); val planned = token == true; val prev = ctx.previous?.let(read::get)
            val out = StandardDexFeatureAdapter.locateAndDiagnoseDirectOrVerified(
                ctx.loader, dexAssist, diag, en, planned, ctx.wasMissing(diag), query,
                failureQueries?.let { StandardDexFeatureAdapter.failedDexReason(dexAssist, it) },
                direct, { locate(ctx.loader, dexAssist, en, prev, planned) }, { resolve(ctx.loader, it) }
            )
            write.set(draft, out.value); diags += out.diagnostic
        }
    )

    /** 统一处理「direct -> cached -> assisted + NOT_APPLICABLE/FOUND/MISSING」型特性（speedSession / calculator / weChatShare）。 */
    private fun <T : Any, D : Any> directCachedAssisted(
        id: String, domain: AdaptDomain, diag: String, primaryQuery: DexAssistQuery, queries: Collection<DexAssistQuery>, key: String,
        read: KProperty1<AdaptResult, T?>, write: KMutableProperty1<AdaptResultDraft, T?>,
        enabled: (DexFeatureFlags) -> Boolean,
        toJson: (T) -> JSONObject, fromJson: (JSONObject) -> T?,
        applicable: (ClassLoader) -> Boolean,
        directLocate: (ClassLoader, Int) -> D?,
        directToValue: (D, Int) -> T?,
        resolveCached: (ClassLoader, T) -> Boolean,
        refreshCheck: (Boolean, () -> Boolean, () -> Boolean, () -> Boolean, () -> Boolean) -> Boolean,
        assistedLocate: (ClassLoader, DexAssistSession?) -> T?,
        readyDetail: String,
        refreshResolveCached: ((ClassLoader, T) -> Boolean)? = null
    ) = StandardDexFeatureAdapter<T?>(
        featureId = id, domain = domain, diagnosticIds = setOf(diag), queries = queries.toSet(), jsonKey = key,
        retainMissingOnQuickLocate = false,
        reader = read::get, draftProp = write,
        encoder = { o, v -> v?.let { o.put(key, toJson(it)) } },
        decoder = { o, d -> o.decodeStrictObj(key, fromJson) { write.set(d, it) } },
        planner = { ctx, out ->
            val en = enabled(ctx.flags)
            val attempted = ctx.wasMissing(diag)
            var direct: D? = null
            val directFound: () -> Boolean = if (ctx.isRefreshOnly) {
                { directLocate(ctx.loader, ctx.hostVersionCode) != null }
            } else {
                direct = if (en) directLocate(ctx.loader, ctx.hostVersionCode) else null
                { direct != null }
            }
            val cachedCheck: (ClassLoader, T) -> Boolean = if (ctx.isRefreshOnly && refreshResolveCached != null) {
                refreshResolveCached
            } else {
                resolveCached
            }
            val planned = refreshCheck(
                en,
                { applicable(ctx.loader) },
                directFound,
                { ctx.previous?.let(read::get)?.let { cachedCheck(ctx.loader, it) } == true },
                { attempted }
            )
            if (planned) out.addAll(queries)
            Triple(direct, planned, attempted)
        },
        executor = { ctx, dexAssist, token, draft, diags ->
            @Suppress("UNCHECKED_CAST")
            val (direct, planned, attempted) = token as Triple<D?, Boolean, Boolean>
            val en = enabled(ctx.flags); val prev = ctx.previous?.let(read::get)
            val located = when {
                !en -> prev
                direct != null -> directToValue(direct, ctx.hostVersionCode)
                prev?.let { resolveCached(ctx.loader, it) } == true -> prev
                planned -> assistedLocate(ctx.loader, dexAssist)
                else -> prev
            }
            write.set(draft, located)
            val ready = en && (direct != null || located?.let { resolveCached(ctx.loader, it) } == true)
            diags += AdaptDiagnostic(
                diag,
                when { !en || !applicable(ctx.loader) -> AdaptState.NOT_APPLICABLE; ready -> AdaptState.FOUND; planned || attempted -> AdaptState.MISSING; else -> AdaptState.NOT_APPLICABLE },
                when {
                    ready -> readyDetail
                    !en -> "feature-disabled"
                    planned && dexAssist == null -> "no-dex-source"
                    planned -> (if (queries.size > 1) StandardDexFeatureAdapter.failedDexReason(dexAssist, queries) else null)
                        ?: when (val o = dexAssist?.result(primaryQuery)) {
                            is DexAssistResult.Unavailable -> o.reason.name.lowercase()
                            else -> "missing-or-ambiguous-structure"
                        }
                    else -> "cached-attempt"
                }
            )
        }
    )

    // --- 38 项单一真值适配器注册 ---

    private val pageBoundariesAdapter = StandardDexFeatureAdapter<PageBoundaryPoints?>(
        featureId = "page_boundaries", domain = AdaptDomain.FOLLOW_PAGE,
        diagnosticIds = PageBoundaryAdapter.queries.mapTo(linkedSetOf(), PageBoundaryAdapter::diagnostic),
        queries = PageBoundaryAdapter.queries, jsonKey = "page_boundaries",
        reader = AdaptResult::pageBoundaries, draftProp = AdaptResultDraft::pageBoundaries,
        encoder = { o, v -> v?.let { o.put("page_boundaries", it.toJson()) } },
        decoder = { o, d -> o.decodeStrictObj("page_boundaries", PageBoundaryPoints::fromJson) { d.pageBoundaries = it } },
        validator = { it?.isValid() != false },
        planner = { ctx, out ->
            val attempted = PageBoundaryAdapter.queries.filterTo(linkedSetOf()) { ctx.wasFoundOrMissing(PageBoundaryAdapter.diagnostic(it)) }
            val planned = PageBoundaryAdapter.planned(
                ctx.loader, ctx.previous?.pageBoundaries, ctx.flags.searchHomeRecommendEnabled,
                ctx.flags.playerEndPageRecommendEnabled, attempted, styleEnabled = ctx.flags.followFeedStyleEnabled
            )
            out.addAll(planned)
            planned to attempted
        },
        executor = { ctx, dexAssist, token, draft, diags ->
            @Suppress("UNCHECKED_CAST")
            val (planned, attempted) = token as Pair<Set<DexAssistQuery>, Set<DexAssistQuery>>
            val pages = PageBoundaryAdapter.locate(ctx.loader, ctx.previous?.pageBoundaries, dexAssist, planned)
            draft.pageBoundaries = pages
            PageBoundaryAdapter.queries.forEach { q ->
                val en = when (q) {
                    in HostCardSemanticAdapter.queries -> ctx.flags.followFeedStyleEnabled
                    DexAssistQuery.PLAYER_END_PAGE_MERGER -> ctx.flags.playerEndPageRecommendEnabled
                    else -> ctx.flags.searchHomeRecommendEnabled
                }
                val ready = en && PageBoundaryAdapter.ready(ctx.loader, pages, q)
                diags += AdaptDiagnostic(
                    PageBoundaryAdapter.diagnostic(q),
                    when { !en -> AdaptState.NOT_APPLICABLE; ready -> AdaptState.FOUND; else -> AdaptState.MISSING },
                    when {
                        !en -> "disabled"; ready -> "verified-boundary"; q in attempted -> "previously-missing"
                        q !in planned -> "not-applicable-host"; dexAssist == null -> "no-dex-source"
                        else -> (dexAssist.result(q) as? DexAssistResult.Unavailable)?.reason?.name?.lowercase() ?: "missing-or-ambiguous"
                    }
                )
            }
        }
    )

    private val playerPopupPromotionAdapter = StandardDexFeatureAdapter<PlayerPopupPromotionPoints?>(
        featureId = "player_popup_promotion", domain = AdaptDomain.PLAYER_UI,
        diagnosticIds = PlayerPopupPromotionAdapter.Family.entries.mapTo(linkedSetOf()) { it.diagnostic },
        queries = PlayerPopupPromotionAdapter.Family.entries.mapTo(linkedSetOf()) { it.query },
        jsonKey = "player_popup_promotion",
        reader = AdaptResult::playerPopupPromotion, draftProp = AdaptResultDraft::playerPopupPromotion,
        merger = PlayerPopupPromotionAdapter::merge,
        encoder = { o, v -> v?.let { o.put("player_popup_promotion", it.toJson()) } },
        decoder = { o, d -> o.decodeStrictObj("player_popup_promotion", PlayerPopupPromotionPoints::fromJson) { d.playerPopupPromotion = it } },
        refreshPredicate = { ctx, value ->
            ctx.flags.playerPopupPromotionEnabled && PlayerPopupPromotionAdapter.missing(ctx.loader, value.playerPopupPromotion).any { family ->
                !value.isDiagnosticAttemptedInCache(family.diagnostic)
            }
        },
        planner = { ctx, out ->
            val en = ctx.flags.playerPopupPromotionEnabled
            val prevMissing = PlayerPopupPromotionAdapter.Family.entries.filterTo(linkedSetOf()) { ctx.wasMissing(it.diagnostic) }
            val directMissing = if (en) PlayerPopupPromotionAdapter.missing(ctx.loader) else emptySet()
            val planned = PlayerPopupPromotionAdapter.planned(ctx.loader, ctx.previous?.playerPopupPromotion, prevMissing, en)
            planned.forEach { out.add(it.query) }
            Triple(directMissing, planned, prevMissing)
        },
        executor = { ctx, dexAssist, token, draft, diags ->
            @Suppress("UNCHECKED_CAST")
            val (popupMissing, popupPlanned, prevMissing) =
                token as Triple<Set<PlayerPopupPromotionAdapter.Family>, Set<PlayerPopupPromotionAdapter.Family>, Set<PlayerPopupPromotionAdapter.Family>>
            val en = ctx.flags.playerPopupPromotionEnabled
            val prev = ctx.previous?.playerPopupPromotion
            val popup = if (en) PlayerPopupPromotionAdapter.locate(ctx.loader, dexAssist, true, prev, popupPlanned) else prev
            draft.playerPopupPromotion = popup
            val unresolved = if (en && popup != null) PlayerPopupPromotionAdapter.missing(ctx.loader, popup) else emptySet()
            PlayerPopupPromotionAdapter.Family.entries.forEach { family ->
                val found = en && family !in unresolved
                val detail = when {
                    !en && family in prevMissing -> "feature-disabled:cached-attempt-preserved"
                    !en -> "feature-disabled"
                    family !in popupMissing -> "direct"
                    family in prevMissing && family in unresolved && family !in popupPlanned -> "cached-attempt-preserved"
                    family !in popupPlanned && found -> "cached-verified"
                    found -> "verified"
                    dexAssist == null -> "no-dex-source"
                    else -> when (val o = dexAssist.result(family.query)) {
                        is DexAssistResult.Unavailable -> o.reason.name.lowercase()
                        is DexAssistResult.Candidates -> "unavailable-or-ambiguous:${o.methods.size}"
                    }
                }
                diags += AdaptDiagnostic(
                    family.diagnostic,
                    if (found) AdaptState.FOUND else if (en || family in prevMissing) AdaptState.MISSING else AdaptState.NOT_APPLICABLE,
                    detail
                )
            }
        }
    )

    private val commentClassicStyleAdapter = StandardDexFeatureAdapter<CommentClassicStylePoints?>(
        featureId = "comment_classic_style", domain = AdaptDomain.COMMENT,
        diagnosticIds = setOf(CommentClassicStyleLocator.DIAGNOSTIC),
        queries = setOf(DexAssistQuery.COMMENT_CLASSIC_NATIVE, DexAssistQuery.COMMENT_CLASSIC_KOTLIN),
        jsonKey = "comment_classic", retainMissingOnQuickLocate = false,
        reader = AdaptResult::commentClassicStyle, draftProp = AdaptResultDraft::commentClassicStyle,
        merger = CommentClassicStyleLocator::merge,
        encoder = { o, v -> v?.let { o.put("comment_classic", it.toJson()) } },
        decoder = { o, d -> o.decodeStrictObj("comment_classic", CommentClassicStylePoints::fromJson) { d.commentClassicStyle = it } },
        planner = { ctx, out ->
            val en = ctx.flags.commentClassicStyleEnabled
            val prevMissing = ctx.wasMissing(CommentClassicStyleLocator.DIAGNOSTIC)
            val directMissing = if (en && !ctx.isRefreshOnly) CommentClassicStyleLocator.missing(ctx.loader) else emptySet()
            val missing = if (en && !prevMissing) CommentClassicStyleLocator.missing(ctx.loader, ctx.previous?.commentClassicStyle) else emptySet()
            missing.forEach { out.add(it.query) }
            Triple(directMissing, missing, prevMissing)
        },
        executor = { ctx, dexAssist, token, draft, diags ->
            @Suppress("UNCHECKED_CAST")
            val (directMissing, missing, prevMissing) = token as Triple<Set<CommentClassicStyleLocator.Family>, Set<CommentClassicStyleLocator.Family>, Boolean>
            val en = ctx.flags.commentClassicStyleEnabled; val prev = ctx.previous?.commentClassicStyle
            val classic = if (en) CommentClassicStyleLocator.locate(ctx.loader, dexAssist, true, prev, missing) else prev
            draft.commentClassicStyle = classic
            val rem = if (en && classic != null) CommentClassicStyleLocator.missing(ctx.loader, classic) else emptySet()
            val ready = en && classic != null && rem.isEmpty()
            diags += AdaptDiagnostic(
                CommentClassicStyleLocator.DIAGNOSTIC,
                when { ready -> AdaptState.FOUND; (en && !ready) || prevMissing -> AdaptState.MISSING; else -> AdaptState.NOT_APPLICABLE },
                when {
                    !en -> if (prevMissing) "feature-disabled:cached-attempt-preserved" else "feature-disabled"
                    ready -> if (directMissing.isEmpty()) "direct" else if (missing.isEmpty()) "cached-verified" else "verified"
                    prevMissing && missing.isEmpty() -> "cached-attempt-preserved"
                    dexAssist == null && missing.isNotEmpty() -> "no-dex-source"
                    else -> StandardDexFeatureAdapter.failedDexReason(dexAssist, missing.map { it.query }) ?: "unavailable-or-ambiguous"
                }
            )
        }
    )

    private val sponsorPlayerAdapter = StandardDexFeatureAdapter<SponsorPlayerClasses?>(
        featureId = "sponsor_player", domain = AdaptDomain.PLAYER_SPEED,
        diagnosticIds = setOf(SponsorPlayerLocator.DIAGNOSTIC), queries = SponsorPlayerLocator.queries.toSet(), jsonKey = "sponsor_player",
        reader = AdaptResult::sponsorPlayer, draftProp = AdaptResultDraft::sponsorPlayer,
        encoder = { o, v -> v?.let { o.put("sponsor_player", it.toJson()) } },
        decoder = { o, d -> d.sponsorPlayer = o.optJSONObject("sponsor_player")?.let(SponsorPlayerClasses::fromJson); true },
        planner = { ctx, out ->
            val en = ctx.flags.sponsorBlockEnabled
            val prevMissing = ctx.wasMissing(SponsorPlayerLocator.DIAGNOSTIC)
            if (ctx.isRefreshOnly && (!en || prevMissing)) {
                Triple(null, null, false)
            } else {
                val direct = if (en) SponsorPlayerLocator.direct(ctx.loader) else null
                val cached = if (en && direct == null) ctx.previous?.sponsorPlayer?.let { SponsorPlayerLocator.resolve(ctx.loader, it) } else null
                val needs = en && SponsorPlayerLocator.needsQuery(en, SponsorPlayerLocator.applicable(ctx.loader), direct != null) &&
                    cached == null && !prevMissing
                if (needs) out.addAll(SponsorPlayerLocator.queries)
                Triple(direct, cached, needs)
            }
        },
        executor = { ctx, dexAssist, token, draft, diags ->
            @Suppress("UNCHECKED_CAST")
            val (direct, cached, needs) = token as Triple<SponsorPlayerLocator.Resolved?, SponsorPlayerLocator.Resolved?, Boolean>
            val en = ctx.flags.sponsorBlockEnabled; val prevMissing = ctx.wasMissing(SponsorPlayerLocator.DIAGNOSTIC)
            val sponsor = direct ?: cached ?: if (needs) SponsorPlayerLocator.assisted(ctx.loader, dexAssist) else null
            draft.sponsorPlayer = if (en) sponsor?.classes else ctx.previous?.sponsorPlayer
            diags += AdaptDiagnostic(
                SponsorPlayerLocator.DIAGNOSTIC,
                when { en && sponsor != null -> AdaptState.FOUND; needs || prevMissing -> AdaptState.MISSING; else -> AdaptState.NOT_APPLICABLE },
                when {
                    !en -> if (prevMissing) "feature-disabled:cached-attempt-preserved" else "feature-disabled"
                    direct != null -> "direct"; cached != null -> "cached-verified"; sponsor != null -> "verified"
                    prevMissing -> "cached-attempt-preserved"; needs && dexAssist == null -> "no-dex-source"
                    needs -> StandardDexFeatureAdapter.failedDexReason(dexAssist, SponsorPlayerLocator.queries) ?: "unavailable-or-ambiguous"
                    else -> "not-applicable-host"
                }
            )
        }
    )

    private val playerSpeedSessionAdapter = directCachedAssisted(
        id = "player_speed_session", domain = AdaptDomain.PLAYER_SPEED, diag = PlayerSpeedSessionLocator.DIAGNOSTIC,
        primaryQuery = DexAssistQuery.SPONSOR_RUN_PLAYABLE, queries = PlayerSpeedSessionLocator.queries, key = "player_speed_session",
        read = AdaptResult::playerSpeedSession, write = AdaptResultDraft::playerSpeedSession,
        enabled = DexFeatureFlags::playerSpeedSessionEnabled,
        toJson = PlayerSpeedSessionClasses::toJson, fromJson = PlayerSpeedSessionClasses::fromJson,
        applicable = PlayerSpeedSessionLocator::applicable,
        directLocate = { l, _ -> PlayerSpeedSessionLocator.modern(l) },
        directToValue = { d, _ -> PlayerSpeedSessionClasses(d.run.declaringClass.name, d.wrapper?.declaringClass?.name) },
        resolveCached = { l, c -> PlayerSpeedSessionLocator.resolve(l, c) != null },
        refreshCheck = { en, a, d, c, t -> PlayerSpeedSessionLocator.refreshCache(en, a, d, c, t) },
        assistedLocate = PlayerSpeedSessionLocator::assisted,
        readyDetail = "verified-speed-session-owner"
    )

    private val playerSpeedCalculatorAdapter = directCachedAssisted(
        id = "player_speed_calculator", domain = AdaptDomain.PLAYER_SPEED, diag = PlayerSpeedLocator.CALCULATOR_DIAGNOSTIC,
        primaryQuery = DexAssistQuery.PLAYER_SPEED_LONG_PRESS_CALCULATOR, queries = PlayerSpeedLocator.calculatorQueries, key = "player_speed_calculator",
        read = AdaptResult::playerSpeedCalculator, write = AdaptResultDraft::playerSpeedCalculator,
        enabled = DexFeatureFlags::playerSpeedCalculatorEnabled,
        toJson = LongPressCalculatorPoint::toJson, fromJson = LongPressCalculatorPoint::fromJson,
        applicable = PlayerSpeedLocator::calculatorApplicable,
        directLocate = { l, vc -> PlayerSpeedLocator.theseus2LongPressCalculator(l, vc) },
        directToValue = { m, _ -> LongPressCalculatorPoint(m.declaringClass.name, m.name, m.parameterTypes[0].name) },
        resolveCached = { l, c -> PlayerSpeedLocator.resolveCalculator(l, c) != null },
        refreshCheck = { en, a, d, c, t -> PlayerSpeedLocator.calculatorRefreshCache(en, a, d, c, t) },
        assistedLocate = PlayerSpeedLocator::assistedCalculator,
        readyDetail = "verified-long-press-calculator"
    )

    private val weChatShareAdapter = directCachedAssisted(
        id = "wechat_share", domain = AdaptDomain.PRIVACY_COMPAT, diag = WeChatShareCompatAccess.DIAGNOSTIC,
        primaryQuery = DexAssistQuery.WECHAT_SHARE_WRAPPER_DISCOVERY, queries = WeChatShareCompatAccess.queries, key = "wechat_share",
        read = AdaptResult::weChatShare, write = AdaptResultDraft::weChatShare,
        enabled = DexFeatureFlags::weChatShareEnabled,
        toJson = WeChatShareClasses::toJson, fromJson = WeChatShareClasses::fromJson,
        applicable = { WeChatShareCompatAccess.applicable(it) },
        directLocate = { l, vc -> WeChatShareCompatAccess.locate(l, vc)?.takeIf { it.wrappers.size == it.expectedWrappers } },
        directToValue = { _, vc -> WeChatShareVersionProfile.forVersion(vc)?.let(WeChatShareClasses::fromProfile) },
        resolveCached = { l, c -> WeChatShareCompatAccess.resolve(l, c) != null },
        refreshCheck = { en, a, d, c, t -> WeChatShareCompatAccess.refreshCache(en, a, d, c, t) },
        assistedLocate = { l, s -> WeChatShareCompatAccess.assisted(l, s) },
        readyDetail = "verified-wechat-share-wrappers",
        refreshResolveCached = { l, c -> WeChatShareCompatAccess.resolve(l, c)?.let { it.wrappers.size == it.expectedWrappers } == true }
    )

    private val systemEnvironmentAdapter = StandardDexFeatureAdapter<SystemEnvironmentPoints?>(
        featureId = "system_environment", domain = AdaptDomain.PRIVACY_COMPAT,
        diagnosticIds = SystemEnvironmentAdapter.Family.entries.mapTo(linkedSetOf()) { it.diagnostic },
        queries = SystemEnvironmentAdapter.Family.entries.mapTo(linkedSetOf()) { it.query }, jsonKey = "system_environment",
        reader = AdaptResult::systemEnvironment, draftProp = AdaptResultDraft::systemEnvironment,
        merger = SystemEnvironmentAdapter::merge,
        encoder = { o, v -> v?.let { o.put("system_environment", it.toJson()) } },
        decoder = { o, d -> o.decodeStrictObj("system_environment", SystemEnvironmentPoints::fromJson) { d.systemEnvironment = it } },
        validator = { it?.isStructurallyValid() != false },
        planner = { ctx, out ->
            val prevMissing = SystemEnvironmentAdapter.Family.entries.filterTo(linkedSetOf()) { ctx.wasMissing(it.diagnostic) }
            val planned = SystemEnvironmentAdapter.planned(ctx.loader, ctx.previous?.systemEnvironment, prevMissing, ctx.flags.systemEnvironmentEnabled)
            planned.forEach { out.add(it.query) }
            planned to prevMissing
        },
        executor = { ctx, dexAssist, token, draft, diags ->
            @Suppress("UNCHECKED_CAST")
            val (planned, prevMissing) = token as Pair<Set<SystemEnvironmentAdapter.Family>, Set<SystemEnvironmentAdapter.Family>>
            val en = ctx.flags.systemEnvironmentEnabled; val prev = ctx.previous?.systemEnvironment
            val located = if (en) SystemEnvironmentAdapter.locate(ctx.loader, dexAssist, true, prev, planned) else prev
            draft.systemEnvironment = located
            SystemEnvironmentAdapter.Family.entries.forEach { f ->
                val found = en && SystemEnvironmentAdapter.resolve(ctx.loader, f, located) != null
                val outcome = if (f in planned) dexAssist?.result(f.query) else null
                val conclusive = f in prevMissing || (f in planned && SystemEnvironmentAdapter.conclusive(outcome))
                diags += AdaptDiagnostic(
                    f.diagnostic,
                    when { found -> AdaptState.FOUND; !en && f in prevMissing -> AdaptState.MISSING; !en -> AdaptState.NOT_APPLICABLE; conclusive -> AdaptState.MISSING; else -> AdaptState.NOT_APPLICABLE },
                    when {
                        found -> "verified-local-result-boundary"
                        !en && f in prevMissing -> "feature-disabled:cached-attempt-preserved"
                        !en -> "feature-disabled"
                        f in prevMissing && f !in planned -> "cached-attempt-preserved"
                        outcome is DexAssistResult.Unavailable -> outcome.reason.name.lowercase()
                        conclusive -> "no-safe-result-boundary"
                        else -> "no-dex-source"
                    }
                )
            }
        }
    )

    private val playerSpeedMenuAdapter = StandardDexFeatureAdapter<PlayerSpeedMenuPoints?>(
        featureId = "player_speed_menu", domain = AdaptDomain.PLAYER_SPEED,
        diagnosticIds = setOf(PlayerSpeedMenuAdapter.DIAGNOSTIC), queries = setOf(PlayerSpeedMenuAdapter.query), jsonKey = "player_speed_menu",
        reader = AdaptResult::playerSpeedMenu, draftProp = AdaptResultDraft::playerSpeedMenu,
        encoder = { o, v -> v?.let { o.put("player_speed_menu", it.toJson()) } },
        decoder = { o, d -> o.decodeStrictObj("player_speed_menu", PlayerSpeedMenuPoints::fromJson) { d.playerSpeedMenu = it } },
        validator = { it?.isStructurallyValid() != false },
        planner = { ctx, out ->
            val attempted = ctx.wasFoundOrMissing(PlayerSpeedMenuAdapter.DIAGNOSTIC)
            val planned = PlayerSpeedMenuAdapter.needsQuery(ctx.loader, ctx.previous?.playerSpeedMenu, ctx.flags.playerSpeedMenuEnabled, attempted)
            if (planned) out.add(PlayerSpeedMenuAdapter.query)
            planned to attempted
        },
        executor = { ctx, dexAssist, token, draft, diags ->
            @Suppress("UNCHECKED_CAST")
            val (planned, attempted) = token as Pair<Boolean, Boolean>
            val en = ctx.flags.playerSpeedMenuEnabled
            val located = PlayerSpeedMenuAdapter.locate(ctx.loader, dexAssist, ctx.previous?.playerSpeedMenu, en, planned)
            draft.playerSpeedMenu = located
            val complete = en && PlayerSpeedMenuAdapter.complete(ctx.loader, PlayerSpeedMenuAdapter.resolve(ctx.loader, located))
            diags += AdaptDiagnostic(
                PlayerSpeedMenuAdapter.DIAGNOSTIC,
                if (complete) AdaptState.FOUND else if (en || attempted) AdaptState.MISSING else AdaptState.NOT_APPLICABLE,
                when {
                    !en -> if (attempted) "feature-disabled:cached-attempt-preserved" else "feature-disabled"
                    complete -> "verified"; !planned -> "cached-attempt"; dexAssist == null -> "no-dex-source"
                    else -> (dexAssist.result(PlayerSpeedMenuAdapter.query) as? DexAssistResult.Unavailable)?.reason?.name?.lowercase() ?: "missing-or-ambiguous-structure"
                }
            )
        }
    )

    private val storyQualityAdapter = StandardDexFeatureAdapter<StoryQualityPoints?>(
        featureId = "story_quality", domain = AdaptDomain.PLAYER_QUALITY,
        diagnosticIds = setOf(StoryQualityLocator.DIAGNOSTIC),
        queries = setOf(DexAssistQuery.STORY_QUALITY_DEFAULT, DexAssistQuery.STORY_QUALITY_RESOURCE, DexAssistQuery.STORY_QUALITY_MATCH),
        reader = { it.playerQuality?.story }, merger = StoryQualityLocator::merge,
        planner = { ctx, out ->
            val planned = StoryQualityLocator.planned(ctx.loader, ctx.previous?.playerQuality?.story, ctx.flags.playerQualityEnabled, ctx.wasMissing(StoryQualityLocator.DIAGNOSTIC))
            out.addAll(planned)
            planned
        },
        executor = { ctx, dexAssist, token, draft, diags ->
            @Suppress("UNCHECKED_CAST")
            val planned = token as Set<DexAssistQuery>
            val en = ctx.flags.playerQualityEnabled; val prevMissing = ctx.wasMissing(StoryQualityLocator.DIAGNOSTIC)
            val story = StoryQualityLocator.locate(ctx.loader, dexAssist, ctx.previous?.playerQuality?.story, planned)
            draft.playerQuality = draft.playerQuality?.copy(story = story) ?: story?.let { PlayerQualityPoints(null, story = it) }
            val fail = if (planned.isEmpty() || story?.semanticComplete == true) null
            else if (dexAssist == null) "no-dex-source" else StandardDexFeatureAdapter.failedDexReason(dexAssist, planned)
            diags += AdaptDiagnostic(
                StoryQualityLocator.DIAGNOSTIC,
                if (story?.semanticComplete == true) AdaptState.FOUND else if (en || prevMissing) AdaptState.MISSING else AdaptState.NOT_APPLICABLE,
                when {
                    !en -> if (prevMissing) "feature-disabled:cached-attempt-preserved" else "feature-disabled"
                    story?.semanticComplete == true -> "semantic-roles-complete;runtime-requires-session-admission"
                    fail != null -> fail; story == null -> "missing-stable-owner-contract"
                    else -> "partial:policy=${story.policyMethod != null},resource=${story.resourceSelectionMethod != null},match=${story.matchPreferenceMethod != null}"
                }
            )
        }
    )

    private val normalAutoSwitchAdapter = StandardDexFeatureAdapter<HookPoint?>(
        featureId = "normal_auto_switch", domain = AdaptDomain.PLAYER_QUALITY,
        diagnosticIds = setOf(NormalQualityLocator.DIAGNOSTIC), queries = setOf(NormalQualityLocator.query),
        reader = { it.playerQuality?.normalAutoSwitch },
        refreshPredicate = { ctx, value ->
            NormalQualityLocator.needsQuery(
                ctx.loader, value.playerQuality?.defaultQualityMethod, value.playerQuality?.normalAutoSwitch,
                ctx.flags.playerQualityEnabled, value.isDiagnosticAttemptedInCache(NormalQualityLocator.DIAGNOSTIC)
            )
        },
        planner = { ctx, out ->
            val planned = NormalQualityLocator.needsQuery(
                ctx.loader, ctx.directPlayerQuality?.defaultQualityMethod, ctx.previous?.playerQuality?.normalAutoSwitch,
                ctx.flags.playerQualityEnabled, ctx.wasMissing(NormalQualityLocator.DIAGNOSTIC)
            )
            if (planned) out.add(NormalQualityLocator.query)
            planned
        },
        executor = { ctx, dexAssist, token, draft, diags ->
            val planned = token == true; val en = ctx.flags.playerQualityEnabled
            val prevMissing = ctx.wasMissing(NormalQualityLocator.DIAGNOSTIC); val prevAuto = ctx.previous?.playerQuality?.normalAutoSwitch
            val effectiveDefault = draft.playerQuality?.defaultQualityMethod ?: ctx.directPlayerQuality?.defaultQualityMethod
            val autoSwitch = NormalQualityLocator.locateAutoSwitch(ctx.loader, dexAssist, effectiveDefault, en, prevAuto, planned)
            draft.playerQuality = draft.playerQuality?.copy(normalAutoSwitch = autoSwitch) ?: autoSwitch?.let { PlayerQualityPoints(null, normalAutoSwitch = it) }
            val ready = en && NormalQualityLocator.resolveAutoSwitch(ctx.loader, autoSwitch) != null
            diags += AdaptDiagnostic(
                NormalQualityLocator.DIAGNOSTIC,
                when {
                    ready -> AdaptState.FOUND
                    en && NormalQualityLocator.applicableModern(ctx.loader, effectiveDefault, prevAuto) && (planned || prevMissing) -> AdaptState.MISSING
                    !en && prevMissing -> AdaptState.MISSING
                    else -> AdaptState.NOT_APPLICABLE
                },
                when {
                    !en -> if (prevMissing) "feature-disabled:cached-attempt-preserved" else "feature-disabled"
                    NormalQualityLocator.applicable(effectiveDefault) -> "legacy-hook-active"
                    !NormalQualityLocator.applicableModern(ctx.loader, effectiveDefault, prevAuto) -> if (prevMissing) "cached-attempt-preserved" else "not-applicable-host"
                    ready -> "verified"; !planned -> "cached-attempt-preserved"; dexAssist == null -> "no-dex-source"
                    else -> when (val o = dexAssist.result(NormalQualityLocator.query)) {
                        is DexAssistResult.Unavailable -> o.reason.name.lowercase()
                        is DexAssistResult.Candidates -> "unavailable-or-ambiguous:${o.methods.size}"
                    }
                }
            )
        }
    )

    private val detailSpecialTagAdapter = applicableHook(
        "detail_special_tag_mapper", AdaptDomain.DETAIL_RELATE, DetailSpecialTagAdapter.DIAGNOSTIC, DetailSpecialTagAdapter.query, "detail_special_tag_mapper",
        AdaptResult::detailSpecialTagMapper, AdaptResultDraft::detailSpecialTagMapper, DexFeatureFlags::detailSpecialTagEnabled,
        { it.isValidHookPoint() && it.viewField == null && it.paramClassNames == listOf(DetailUnitedPresentationPurifyPolicy.SPECIAL_TAG_CLASS) && DetailSpecialTagAdapter.allowedOwnerName(it.className) },
        DetailSpecialTagAdapter::applicable, { DetailSpecialTagAdapter.direct(it) != null }, { l, p -> DetailSpecialTagAdapter.resolve(l, p) != null },
        DetailSpecialTagAdapter::needsQuery, DetailSpecialTagAdapter::locate
    )

    private val commentReplyButtonAdapter = StandardDexFeatureAdapter<Map<String, String>>(
        featureId = "comment_reply_button_owners", domain = AdaptDomain.COMMENT,
        diagnosticIds = setOf(CommentReplyButtonAdapter.DIAGNOSTIC), queries = setOf(CommentReplyButtonAdapter.query), jsonKey = "comment_reply_button_owners",
        reader = AdaptResult::commentReplyButtonOwners, draftProp = AdaptResultDraft::commentReplyButtonOwners, emptyValue = emptyMap(),
        merger = { live, cached -> cached + live },
        encoder = { o, v -> if (v.isNotEmpty()) o.put("comment_reply_button_owners", CommentReplyButtonAdapter.toJson(v)) },
        decoder = { o, d -> o.decodeStrictObj("comment_reply_button_owners", CommentReplyButtonAdapter::fromJson) { d.commentReplyButtonOwners = it } },
        validator = CommentReplyButtonAdapter::validCache,
        planner = { ctx, out ->
            val planned = CommentReplyButtonAdapter.needsQuery(
                ctx.loader, ctx.previous?.commentReplyButtonOwners.orEmpty(), ctx.flags.commentReplyButtonEnabled, ctx.wasMissing(CommentReplyButtonAdapter.DIAGNOSTIC)
            )
            if (planned) out.add(CommentReplyButtonAdapter.query)
            planned
        },
        executor = { ctx, dexAssist, token, draft, diags ->
            val en = ctx.flags.commentReplyButtonEnabled; val planned = token == true
            val owners = CommentReplyButtonAdapter.locate(ctx.loader, dexAssist, en, ctx.previous?.commentReplyButtonOwners.orEmpty(), planned)
            draft.commentReplyButtonOwners = owners
            val resolved = if (en) CommentReplyButtonAdapter.resolveOwners(ctx.loader, owners) else emptyMap()
            diags += StandardDexFeatureAdapter.buildApplicableDiagnostic(
                CommentReplyButtonAdapter.DIAGNOSTIC, en, CommentReplyButtonAdapter.applicable(ctx.loader),
                CommentReplyButtonAdapter.directOwners(ctx.loader).size == CommentReplyButtonAdapter.FAMILIES.size,
                en && resolved.size == CommentReplyButtonAdapter.FAMILIES.size, planned, ctx.wasMissing(CommentReplyButtonAdapter.DIAGNOSTIC),
                dexAssist, CommentReplyButtonAdapter.query,
                candidateFailureDetail = { "incomplete:families=${resolved.keys.sorted().joinToString("+")}" }
            )
        }
    )

    private val followFeedAdapter = directVerified(
        "follow_feed_style", AdaptDomain.FOLLOW_PAGE, FollowFeedAdapter.DIAGNOSTIC, DexAssistQuery.FOLLOW_FEED_STYLE, FollowFeedAdapter.queries, "follow_feed_style",
        AdaptResult::followFeedStyle, AdaptResultDraft::followFeedStyle, DexFeatureFlags::followFeedStyleEnabled, FollowFeedPoints::toJson,
        { o, d -> o.decodeStrictObj("follow_feed_style", FollowFeedPoints::fromJson) { d.followFeedStyle = it } },
        direct = { FollowFeedAdapter.direct(it) != null }, resolve = { l, p -> FollowFeedAdapter.resolve(l, p) != null },
        needsQuery = FollowFeedAdapter::needsQuery, locate = FollowFeedAdapter::locate,
        failureQueries = listOf(DexAssistQuery.FOLLOW_FEED_STYLE, DexAssistQuery.FOLLOW_FEED_DECORATION_CONSTRUCTORS)
    )

    private val brandSplashDecoderAdapter = directVerified(
        "brand_splash_decoder", AdaptDomain.SPLASH, BrandSplashDecoderAdapter.DIAGNOSTIC, BrandSplashDecoderAdapter.query, setOf(BrandSplashDecoderAdapter.query), "brand_splash_decoder",
        AdaptResult::brandSplashDecoder, AdaptResultDraft::brandSplashDecoder, DexFeatureFlags::brandSplashCustomEnabled, HookPoint::toJson,
        { o, d -> o.decodeStrictHook("brand_splash_decoder", { it.isValidHookPoint() && it.viewField == null && it.paramClassNames == listOf(BrandSplashDecoderAdapter.INFO) }) { d.brandSplashDecoder = it } },
        validator = { it == null || (it.isValidHookPoint() && it.viewField == null && it.paramClassNames == listOf(BrandSplashDecoderAdapter.INFO)) },
        direct = { BrandSplashDecoderAdapter.direct(it) != null }, resolve = { l, p -> BrandSplashDecoderAdapter.resolve(l, p) != null },
        needsQuery = BrandSplashDecoderAdapter::needsQuery, locate = BrandSplashDecoderAdapter::locate
    )

    private val brandSplashKntrDrawAdapter = applicableString(
        "brand_splash_kntr_draw", AdaptDomain.SPLASH, BrandSplashKntrAdapter.DIAGNOSTIC, BrandSplashKntrAdapter.query, "brand_splash_kntr_draw",
        AdaptResult::brandSplashKntrDraw, AdaptResultDraft::brandSplashKntrDraw, DexFeatureFlags::brandSplashCustomEnabled,
        BrandSplashKntrAdapter::allowedOwnerName, BrandSplashKntrAdapter::applicable, { BrandSplashKntrAdapter.direct(it) != null },
        { l, s -> BrandSplashKntrAdapter.resolve(l, s) != null }, BrandSplashKntrAdapter::needsQuery, BrandSplashKntrAdapter::locate
    )

    private val brandSplashKntrExitAdapter = applicableString(
        "brand_splash_kntr_exit", AdaptDomain.SPLASH, BrandSplashKntrAdapter.DIAGNOSTIC_EXIT, BrandSplashKntrAdapter.queryExit, "brand_splash_kntr_exit",
        AdaptResult::brandSplashKntrExit, AdaptResultDraft::brandSplashKntrExit, { it.brandSplashCustomEnabled || it.brandSplashSkipEnabled },
        BrandSplashKntrAdapter::allowedOwnerName, BrandSplashKntrAdapter::applicable, { BrandSplashKntrAdapter.directExit(it) != null },
        { l, s -> BrandSplashKntrAdapter.resolveExit(l, s) != null }, BrandSplashKntrAdapter::needsExitQuery, BrandSplashKntrAdapter::locateExit, COMBINED_FAILURE
    )

    private val brandSplashKntrPageAdapter = applicableHook(
        "brand_splash_kntr_page", AdaptDomain.SPLASH, BrandSplashKntrAdapter.DIAGNOSTIC_PAGE, BrandSplashKntrAdapter.queryPage, "brand_splash_kntr_page",
        AdaptResult::brandSplashKntrPage, AdaptResultDraft::brandSplashKntrPage, { it.brandSplashCustomEnabled || it.splashAutoNightEnabled },
        { it.isValidHookPoint() && it.viewField == null && it.paramClassNames?.size in 6..7 && BrandSplashKntrAdapter.allowedOwnerName(it.className) },
        BrandSplashKntrAdapter::applicable, { BrandSplashKntrAdapter.directPage(it) != null }, { l, p -> BrandSplashKntrAdapter.resolvePage(l, p) != null },
        BrandSplashKntrAdapter::needsPageQuery, BrandSplashKntrAdapter::locatePage
    )

    private val commentQuickReplyAdapter = StandardDexFeatureAdapter<List<HookPoint>>(
        featureId = "comment_quick_reply", domain = AdaptDomain.COMMENT,
        diagnosticIds = setOf(CommentQuickReplyAdapter.DIAGNOSTIC), queries = setOf(CommentQuickReplyAdapter.query),
        reader = { it.commentPurify?.quickReplyDialogMethods.orEmpty() }, merger = { live, cached -> live.ifEmpty { cached } },
        refreshPredicate = { ctx, value ->
            val cached = value.commentPurify?.quickReplyDialogMethods.orEmpty()
            ctx.flags.commentQuickReplyEnabled && !value.isDiagnosticAttemptedInCache(CommentQuickReplyAdapter.DIAGNOSTIC) &&
                CommentQuickReplyAdapter.applicable(ctx.loader) && CommentQuickReplyAdapter.resolve(ctx.loader, cached).isEmpty() &&
                CommentQuickReplyAdapter.needsQuery(ctx.loader, CommentLocator.locateCommentQuickReplyDirect(ctx.loader), cached, true, false)
        },
        planner = { ctx, out ->
            val en = ctx.flags.commentQuickReplyEnabled
            val direct = if (en) ctx.draft.commentPurify?.quickReplyDialogMethods?.takeIf { it.isNotEmpty() } ?: CommentLocator.locateCommentQuickReplyDirect(ctx.loader) else emptyList()
            val planned = CommentQuickReplyAdapter.needsQuery(ctx.loader, direct, ctx.previous?.commentPurify?.quickReplyDialogMethods.orEmpty(), en, ctx.wasMissing(CommentQuickReplyAdapter.DIAGNOSTIC))
            if (planned) out.add(CommentQuickReplyAdapter.query)
            direct to planned
        },
        executor = { ctx, dexAssist, token, draft, diags ->
            @Suppress("UNCHECKED_CAST")
            val (direct, planned) = token as Pair<List<HookPoint>, Boolean>
            val en = ctx.flags.commentQuickReplyEnabled
            val out = StandardDexFeatureAdapter.locateAndDiagnoseApplicable(
                ctx.loader, dexAssist, CommentQuickReplyAdapter.DIAGNOSTIC, en, planned, ctx.wasMissing(CommentQuickReplyAdapter.DIAGNOSTIC),
                CommentQuickReplyAdapter.query, CommentQuickReplyAdapter::applicable, { direct.isNotEmpty() },
                { if (en) CommentQuickReplyAdapter.locate(ctx.loader, dexAssist, true, direct, ctx.previous?.commentPurify?.quickReplyDialogMethods.orEmpty(), planned) else emptyList() },
                { it.isNotEmpty() }, verifiedDetail = { if (!planned) "cached-verified" else "verified" }
            )
            if (en && out.value.isNotEmpty()) {
                val cur = draft.commentPurify
                draft.commentPurify = when {
                    cur == null -> CommentPurifyPoints(emptyList(), emptyList(), emptyList(), null, null, emptyList(), out.value, emptyList())
                    cur.quickReplyDialogMethods.isNotEmpty() -> cur
                    else -> cur.copy(quickReplyDialogMethods = out.value)
                }
            }
            diags += out.diagnostic
        }
    )

    private val pausedCountdownAdapter = StandardDexFeatureAdapter<HookPoint?>(
        featureId = "paused_countdown", domain = AdaptDomain.PLAYER_UI,
        diagnosticIds = setOf(PausedAdDexAdapter.DIAGNOSTIC_COUNTDOWN), queries = setOf(PausedAdDexAdapter.queryCountdown),
        reader = { it.pause.countdown },
        refreshPredicate = { ctx, value ->
            PausedAdDexAdapter.needsCountdownQuery(ctx.loader, null, value.pause.countdown, ctx.flags.pausedAdEnabled, value.isDiagnosticAttemptedInCache(PausedAdDexAdapter.DIAGNOSTIC_COUNTDOWN))
        },
        planner = { ctx, out ->
            val planned = PausedAdDexAdapter.needsCountdownQuery(ctx.loader, ctx.draft.pause.countdown, ctx.previous?.pause?.countdown, ctx.flags.pausedAdEnabled, ctx.wasMissing(PausedAdDexAdapter.DIAGNOSTIC_COUNTDOWN))
            if (planned) out.add(PausedAdDexAdapter.queryCountdown)
            planned
        },
        executor = { ctx, dexAssist, token, draft, diags ->
            val en = ctx.flags.pausedAdEnabled; val planned = token == true
            val out = StandardDexFeatureAdapter.locateAndDiagnoseApplicable(
                ctx.loader, dexAssist, PausedAdDexAdapter.DIAGNOSTIC_COUNTDOWN, en, planned, ctx.wasMissing(PausedAdDexAdapter.DIAGNOSTIC_COUNTDOWN),
                PausedAdDexAdapter.queryCountdown, PausedAdDexAdapter::applicableCountdown, { PausedAdDexAdapter.directCountdown(it) != null },
                { draft.pause.countdown ?: if (en) PausedAdDexAdapter.locateCountdown(ctx.loader, dexAssist, true, draft.pause.countdown, ctx.previous?.pause?.countdown, planned) else null },
                { PausedAdDexAdapter.resolveCountdown(ctx.loader, it) != null }, verifiedDetail = { if (!planned) "cached-verified" else "verified" }
            )
            draft.pause = draft.pause.copy(countdown = out.value); diags += out.diagnostic
        }
    )

    private val pausedRequestApiAdapter = StandardDexFeatureAdapter<HookPoint?>(
        featureId = "paused_request_api", domain = AdaptDomain.PLAYER_UI,
        diagnosticIds = setOf(PausedAdDexAdapter.DIAGNOSTIC_REQUEST_API), queries = setOf(PausedAdDexAdapter.queryRequestApi),
        reader = { it.pause.apiEntry },
        planner = { ctx, out ->
            val planned = PausedAdDexAdapter.needsRequestApiQuery(ctx.loader, ctx.hostVersionCode, ctx.previous?.pause?.apiEntry, ctx.flags.pausedAdEnabled, ctx.wasMissing(PausedAdDexAdapter.DIAGNOSTIC_REQUEST_API))
            if (planned) out.add(PausedAdDexAdapter.queryRequestApi)
            planned
        },
        executor = { ctx, dexAssist, token, draft, diags ->
            val en = ctx.flags.pausedAdEnabled; val planned = token == true
            val out = StandardDexFeatureAdapter.locateAndDiagnoseApplicable(
                ctx.loader, dexAssist, PausedAdDexAdapter.DIAGNOSTIC_REQUEST_API, en, planned, ctx.wasMissing(PausedAdDexAdapter.DIAGNOSTIC_REQUEST_API),
                PausedAdDexAdapter.queryRequestApi, PausedAdDexAdapter::applicableRequestApi, { PauseRequestCoverage.hasVerifiedApiEntry(it, ctx.hostVersionCode, null) },
                { (if (en) PausedAdDexAdapter.locateRequestApi(ctx.loader, ctx.hostVersionCode, dexAssist, true, ctx.previous?.pause?.apiEntry, planned) else null) ?: draft.pause.apiEntry },
                { PauseRequestCoverage.resolveApiEntry(ctx.loader, it) != null }, verifiedDetail = { if (!planned) "cached-verified" else "verified" }
            )
            draft.pause = draft.pause.copy(apiEntry = out.value); diags += out.diagnostic
        }
    )

    private val homeTabResourceAdapter = StandardDexFeatureAdapter<HomeTabPoints?>(
        featureId = "home_tab_resource", domain = AdaptDomain.HOME_FEED,
        diagnosticIds = setOf(HomeTabResourceAdapter.DIAGNOSTIC), queries = setOf(HomeTabResourceAdapter.query),
        reader = AdaptResult::homeTabs,
        refreshPredicate = { ctx, value ->
            ctx.flags.homeTabsRequested && !value.isDiagnosticAttemptedInCache(HomeTabResourceAdapter.DIAGNOSTIC) &&
                HomeTabResourceAdapter.applicable(ctx.loader) && HomeTabResourceAdapter.resolve(ctx.loader, value.homeTabs) == null &&
                HomeTabResourceAdapter.needsQuery(ctx.loader, MineAndHomeUiLocator.locateHomeTabs(ctx.loader) != null, value.homeTabs, true, false)
        },
        planner = { ctx, out ->
            val direct = ctx.draft.homeTabs
            val planned = HomeTabResourceAdapter.needsQuery(ctx.loader, direct != null, ctx.previous?.homeTabs, ctx.plan.needs(PointFamily.HOME_TABS), ctx.wasMissing(HomeTabResourceAdapter.DIAGNOSTIC))
            if (planned) out.add(HomeTabResourceAdapter.query)
            direct to planned
        },
        executor = { ctx, dexAssist, token, draft, diags ->
            @Suppress("UNCHECKED_CAST")
            val (direct, planned) = token as Pair<HomeTabPoints?, Boolean>
            val en = ctx.plan.needs(PointFamily.HOME_TABS); val prevMissing = ctx.wasMissing(HomeTabResourceAdapter.DIAGNOSTIC)
            val out = StandardDexFeatureAdapter.locateAndDiagnoseApplicable(
                ctx.loader, dexAssist, HomeTabResourceAdapter.DIAGNOSTIC, en, planned, prevMissing,
                HomeTabResourceAdapter.query, HomeTabResourceAdapter::applicable, { direct != null },
                { direct ?: if (en) HomeTabResourceAdapter.locate(ctx.loader, dexAssist, true, null, ctx.previous?.homeTabs, planned) else null },
                { it != null }, verifiedDetail = { if (!planned) "cached-verified" else "verified" },
                disabledDetail = if (prevMissing) "plan-not-requested:cached-attempt-preserved" else "plan-not-requested"
            )
            draft.homeTabs = out.value; diags += out.diagnostic
        }
    )

    private val cloudKeyFreezeAdapter = applicableString(
        "cloud_key_freeze_contract", AdaptDomain.PRIVACY_COMPAT, CloudKeyFreezeAdapter.DIAGNOSTIC, CloudKeyFreezeAdapter.query, "cloud_key_freeze_contract",
        AdaptResult::cloudKeyFreezeContract, AdaptResultDraft::cloudKeyFreezeContract, DexFeatureFlags::cloudKeyFreezeEnabled,
        CloudKeyFreezeAdapter::allowedOwnerName, CloudKeyFreezeAdapter::applicable, { CloudKeyFreezeAdapter.direct(it) != null },
        { l, s -> CloudKeyFreezeAdapter.resolve(l, s) != null }, CloudKeyFreezeAdapter::needsQuery, CloudKeyFreezeAdapter::locate
    )

    private val privacyIgnetAdapter = applicableHook(
        "privacy_ignet_http", AdaptDomain.PRIVACY_COMPAT, PrivacyChannelAdapter.DIAGNOSTIC_IGNET, PrivacyChannelAdapter.queryIgnet, "privacy_ignet_http",
        AdaptResult::privacyIgnetHttp, AdaptResultDraft::privacyIgnetHttp, { it.incognitoPrivacyEnabled || it.guestBrowsingEnabled },
        { it.isValidHookPoint() && it.viewField == null && it.paramClassNames.isNullOrEmpty() && PrivacyChannelAdapter.allowedIgnetOwnerName(it.className) },
        PrivacyChannelAdapter::applicableIgnet, { PrivacyChannelAdapter.directIgnet(it) != null },
        { l, p -> PrivacyChannelAdapter.resolveIgHttpRequest(l, p) != null }, PrivacyChannelAdapter::needsIgnetQuery, PrivacyChannelAdapter::locateIgnet
    )

    private val privacyKNeuronAdapter = applicableString(
        "privacy_kneuron", AdaptDomain.PRIVACY_COMPAT, PrivacyChannelAdapter.DIAGNOSTIC_KNEURON, PrivacyChannelAdapter.queryKNeuron, "privacy_kneuron",
        AdaptResult::privacyKNeuron, AdaptResultDraft::privacyKNeuron, DexFeatureFlags::incognitoPrivacyEnabled,
        PrivacyChannelAdapter::allowedKNeuronOwnerName, PrivacyChannelAdapter::applicableKNeuron, { PrivacyChannelAdapter.directKNeuron(it) != null },
        { l, s -> PrivacyChannelAdapter.resolveKNeuron(l, s) != null }, PrivacyChannelAdapter::needsKNeuronQuery, PrivacyChannelAdapter::locateKNeuron
    )

    private val guestPlayerCoreAdapter = applicableString(
        "guest_player_core", AdaptDomain.PLAYER_UI, GuestPlayerCoreAdapter.DIAGNOSTIC, GuestPlayerCoreAdapter.query, "guest_player_core",
        AdaptResult::guestPlayerCore, AdaptResultDraft::guestPlayerCore, DexFeatureFlags::guestBrowsingEnabled,
        GuestPlayerCoreAdapter::allowedOwnerName, GuestPlayerCoreAdapter::applicable, { GuestPlayerCoreAdapter.direct(it) != null },
        { l, s -> GuestPlayerCoreAdapter.resolve(l, s) != null }, GuestPlayerCoreAdapter::needsQuery, GuestPlayerCoreAdapter::locate
    )

    private val homeRecommendEarlyLoadAdapter = applicableString(
        "home_recommend_early_load_listener", AdaptDomain.HOME_FEED, HomeRecommendEarlyLoadAdapter.DIAGNOSTIC, HomeRecommendEarlyLoadAdapter.query, "home_recommend_early_load_listener",
        AdaptResult::homeRecommendEarlyLoadListener, AdaptResultDraft::homeRecommendEarlyLoadListener, DexFeatureFlags::homeRecommendEarlyLoadEnabled,
        HomeRecommendEarlyLoadAdapter::allowedClassName, HomeRecommendEarlyLoadAdapter::applicable, { HomeRecommendEarlyLoadAdapter.direct(it) != null },
        { l, s -> HomeRecommendEarlyLoadAdapter.resolve(l, s) != null }, HomeRecommendEarlyLoadAdapter::needsQuery, HomeRecommendEarlyLoadAdapter::locate, CLASSES_FAILURE
    )

    private val aiPlaylistDirectorAdapter = applicableString(
        "ai_playlist_director", AdaptDomain.DETAIL_RELATE, AiPlaylistDirectorAdapter.DIAGNOSTIC, AiPlaylistDirectorAdapter.query, "ai_playlist_director",
        AdaptResult::aiPlaylistDirector, AdaptResultDraft::aiPlaylistDirector, DexFeatureFlags::aiDeclaredVideoEnabled,
        AiPlaylistDirectorAdapter::allowedOwnerName, AiPlaylistDirectorAdapter::applicable, { AiPlaylistDirectorAdapter.direct(it) != null },
        { l, s -> AiPlaylistDirectorAdapter.resolve(l, s) != null }, AiPlaylistDirectorAdapter::needsQuery, AiPlaylistDirectorAdapter::locate, CLASSES_FAILURE
    )

    private val followUpRecommendAdapter = StandardDexFeatureAdapter<Map<String, String>>(
        featureId = "follow_up_recommend_bodies", domain = AdaptDomain.DETAIL_RELATE,
        diagnosticIds = setOf(FollowUpRecommendAdapter.DIAGNOSTIC), queries = setOf(FollowUpRecommendAdapter.query), jsonKey = "follow_up_recommend_bodies",
        reader = AdaptResult::followUpRecommendBodies, draftProp = AdaptResultDraft::followUpRecommendBodies, emptyValue = emptyMap(),
        merger = { live, cached -> cached + live },
        encoder = { o, v -> if (v.isNotEmpty()) o.put("follow_up_recommend_bodies", FollowUpRecommendAdapter.toJson(v)) },
        decoder = { o, d -> o.decodeStrictObj("follow_up_recommend_bodies", FollowUpRecommendAdapter::fromJson) { d.followUpRecommendBodies = it } },
        validator = FollowUpRecommendAdapter::validCache,
        planner = { ctx, out ->
            val planned = FollowUpRecommendAdapter.needsQuery(
                ctx.loader, ctx.previous?.followUpRecommendBodies.orEmpty(), ctx.flags.followUpRecommendEnabled, ctx.wasMissing(FollowUpRecommendAdapter.DIAGNOSTIC)
            )
            if (planned) out.add(FollowUpRecommendAdapter.query)
            planned
        },
        executor = { ctx, dexAssist, token, draft, diags ->
            val en = ctx.flags.followUpRecommendEnabled; val planned = token == true
            val bodies = FollowUpRecommendAdapter.locate(ctx.loader, dexAssist, en, ctx.previous?.followUpRecommendBodies.orEmpty(), planned)
            draft.followUpRecommendBodies = bodies
            val applicable = FollowUpRecommendAdapter.applicable(ctx.loader)
            val missingAfter = if (en && applicable) FollowUpRecommendAdapter.missingFamilies(ctx.loader, bodies) else emptyList()
            diags += StandardDexFeatureAdapter.buildApplicableDiagnostic(
                FollowUpRecommendAdapter.DIAGNOSTIC, en, applicable,
                FollowUpRecommendAdapter.missingFamilies(ctx.loader, emptyMap()).isEmpty(),
                en && applicable && missingAfter.isEmpty(), planned, ctx.wasMissing(FollowUpRecommendAdapter.DIAGNOSTIC),
                dexAssist, FollowUpRecommendAdapter.query,
                candidateFailureDetail = { "incomplete:missing=${missingAfter.joinToString("+") { f -> f.key }}" }
            )
        }
    )

    private val detailRelateGameAdapter = applicableString(
        "detail_relate_game_component", AdaptDomain.DETAIL_RELATE, DetailRelateGameAdapter.DIAGNOSTIC, DetailRelateGameAdapter.query, "detail_relate_game_component",
        AdaptResult::detailRelateGameComponent, AdaptResultDraft::detailRelateGameComponent, DexFeatureFlags::detailRelateGameEnabled,
        DetailRelateGameAdapter::allowedComponentName, DetailRelateGameAdapter::applicable, { DetailRelateGameAdapter.direct(it) != null },
        { l, s -> DetailRelateGameAdapter.resolve(l, s) != null }, DetailRelateGameAdapter::needsQuery, DetailRelateGameAdapter::locate, COMBINED_FAILURE
    )

    private val legacyStoryDanmakuAdapter = applicableHook(
        "legacy_story_danmaku_bind", AdaptDomain.PLAYER_UI, LegacyStoryDanmakuAdapter.DIAGNOSTIC, LegacyStoryDanmakuAdapter.query, "legacy_story_danmaku_bind",
        AdaptResult::legacyStoryDanmakuBind, AdaptResultDraft::legacyStoryDanmakuBind, DexFeatureFlags::storyDanmakuToggleHidden,
        AdaptResultValidator::isValidLegacyStoryDanmakuBind, LegacyStoryDanmakuAdapter::applicable, { LegacyStoryDanmakuAdapter.direct(it) != null },
        { l, p -> LegacyStoryDanmakuAdapter.resolve(l, p) != null }, LegacyStoryDanmakuAdapter::needsQuery, LegacyStoryDanmakuAdapter::locate
    )

    private val theseus2LongPressAdapter = StandardDexFeatureAdapter<Theseus2LongPressPoint?>(
        featureId = "player_speed_theseus2_long_press", domain = AdaptDomain.PLAYER_SPEED,
        diagnosticIds = setOf(PlayerSpeedLocator.THESEUS2_LONG_PRESS_DIAGNOSTIC), queries = PlayerSpeedLocator.theseus2LongPressQueries.toSet(), jsonKey = "player_speed_theseus2_long_press",
        reader = AdaptResult::playerSpeedTheseus2LongPress, draftProp = AdaptResultDraft::playerSpeedTheseus2LongPress,
        encoder = { o, v -> v?.let { o.put("player_speed_theseus2_long_press", it.toJson()) } },
        decoder = { o, d -> o.decodeStrictObj("player_speed_theseus2_long_press", Theseus2LongPressPoint::fromJson) { d.playerSpeedTheseus2LongPress = it } },
        validator = {
            it == null || (PlayerSpeedLocator.allowedTheseus2Owner(it.launchClass) && PlayerSpeedLocator.allowedTheseus2Owner(it.portClass) &&
                it.portMethod.isNotBlank() && it.portMethod != "<init>" && it.portMethod != "<clinit>")
        },
        planner = { ctx, out ->
            val planned = PlayerSpeedLocator.theseus2LongPressNeedsQuery(
                ctx.loader, ctx.previous?.playerSpeedTheseus2LongPress, ctx.flags.playerSpeedLongPressEnabled, ctx.wasMissing(PlayerSpeedLocator.THESEUS2_LONG_PRESS_DIAGNOSTIC)
            )
            if (planned) out.addAll(PlayerSpeedLocator.theseus2LongPressQueries)
            planned
        },
        executor = { ctx, dexAssist, token, draft, diags ->
            val en = ctx.flags.playerSpeedLongPressEnabled; val planned = token == true
            val svc = PlayerSpeedLocator.theseus2LongPressService(ctx.loader)
            val cont = KavaMemberLookup.classOrNull(ctx.loader, "kotlin.coroutines.Continuation")
            val out = StandardDexFeatureAdapter.locateAndDiagnoseApplicable(
                ctx.loader, dexAssist, PlayerSpeedLocator.THESEUS2_LONG_PRESS_DIAGNOSTIC, en, planned, ctx.wasMissing(PlayerSpeedLocator.THESEUS2_LONG_PRESS_DIAGNOSTIC),
                DexAssistQuery.PLAYER_SPEED_THESEUS2_LONG_PRESS, { svc != null && cont != null },
                { svc != null && PlayerSpeedLocator.theseus2LongPress(it, svc, null) != null },
                { PlayerSpeedLocator.locateTheseus2LongPress(ctx.loader, dexAssist, en, ctx.previous?.playerSpeedTheseus2LongPress, planned) },
                { pt -> svc != null && pt != null && PlayerSpeedLocator.resolveTheseus2LongPress(ctx.loader, svc, pt, cont) != null },
                candidateFailureDetail = COMBINED_FAILURE
            )
            draft.playerSpeedTheseus2LongPress = out.value; diags += out.diagnostic
        }
    )

    private val homeChromeAdapter = StandardDexFeatureAdapter<Map<String, HookPoint>>(
        featureId = "home_chrome", domain = AdaptDomain.HOME_CHROME,
        diagnosticIds = HomeChromeAdapter.families.keys.mapTo(linkedSetOf(), HomeChromeAdapter::diagnostic),
        queries = HomeChromeAdapter.families.keys, jsonKey = "home_chrome", retainMissingOnQuickLocate = false,
        reader = AdaptResult::homeChrome, draftProp = AdaptResultDraft::homeChrome, emptyValue = emptyMap(),
        merger = { live, cached -> cached + live },
        encoder = { o, v -> if (v.isNotEmpty()) o.put("home_chrome", HomeChromeAdapter.toJson(v)) },
        decoder = { o, d -> o.decodeStrictObj("home_chrome", HomeChromeAdapter::fromJson) { d.homeChrome = it } },
        validator = HomeChromeAdapter::validCache,
        refreshPredicate = { ctx, value ->
            val attempted = HomeChromeAdapter.families.keys.filterTo(linkedSetOf()) { query ->
                value.isDiagnosticAttemptedInCache(HomeChromeAdapter.diagnostic(query))
            }
            HomeChromeAdapter.planned(
                ctx.loader, value.homeChrome, ctx.flags.homeChromeEnabled, attempted,
                ctx.flags.homeChromeIconOnly, ctx.flags.homeTopTabCenteringEnabled
            ).isNotEmpty()
        },
        planner = { ctx, out ->
            val attempted = HomeChromeAdapter.families.keys.filterTo(linkedSetOf()) { ctx.wasMissing(HomeChromeAdapter.diagnostic(it)) }
            val planned = HomeChromeAdapter.planned(
                ctx.loader, ctx.previous?.homeChrome.orEmpty(), ctx.flags.homeChromeEnabled, attempted,
                ctx.flags.homeChromeIconOnly, ctx.flags.homeTopTabCenteringEnabled
            )
            out.addAll(planned)
            planned to attempted
        },
        executor = { ctx, dexAssist, token, draft, diags ->
            @Suppress("UNCHECKED_CAST")
            val (planned, attempted) = token as Pair<Set<DexAssistQuery>, Set<DexAssistQuery>>
            val chrome = HomeChromeAdapter.locate(ctx.loader, ctx.previous?.homeChrome.orEmpty(), dexAssist, planned)
            draft.homeChrome = chrome
            val applicable = HomeChromeAdapter.applicable(ctx.loader)
            HomeChromeAdapter.families.forEach { (query, family) ->
                val found = family in chrome
                val outcome = if (query in planned) dexAssist?.result(query) else null
                val done = query in attempted || HomeChromeAdapter.conclusive(outcome)
                val en = HomeChromeAdapter.enabled(family, ctx.flags.homeChromeEnabled, ctx.flags.homeChromeIconOnly, ctx.flags.homeTopTabCenteringEnabled)
                diags += AdaptDiagnostic(
                    HomeChromeAdapter.diagnostic(query),
                    when { !en || !applicable -> AdaptState.NOT_APPLICABLE; found -> AdaptState.FOUND; done -> AdaptState.MISSING; else -> AdaptState.NOT_APPLICABLE },
                    when {
                        found -> "verified-local-compose-boundary"; done -> "no-safe-boundary"
                        outcome is DexAssistResult.Unavailable -> outcome.reason.name.lowercase()
                        query in planned && dexAssist == null -> "no-dex-source"
                        query in planned -> "query_failed"; else -> "disabled-or-absent"
                    }
                )
            }
        }
    )

    private val homeChromeSemanticsAdapter = StandardDexFeatureAdapter<HomeChromeSemanticsPoint?>(
        featureId = "home_chrome_semantics", domain = AdaptDomain.HOME_CHROME,
        diagnosticIds = setOf(HomeChromeAdapter.SEMANTICS_DIAGNOSTIC), queries = setOf(DexAssistQuery.HOME_CHROME_SEMANTICS),
        jsonKey = "home_chrome_semantics", retainMissingOnQuickLocate = false,
        reader = AdaptResult::homeChromeSemantics, draftProp = AdaptResultDraft::homeChromeSemantics,
        encoder = { o, v -> v?.let { o.put("home_chrome_semantics", it.toJson()) } },
        decoder = { o, d -> o.decodeStrictObj("home_chrome_semantics", HomeChromeSemanticsPoint::fromJson) { d.homeChromeSemantics = it } },
        validator = { it?.isStructurallyValid() != false },
        planner = { ctx, out ->
            val attempted = ctx.wasMissing(HomeChromeAdapter.SEMANTICS_DIAGNOSTIC)
            val planned = HomeChromeAdapter.semanticsNeedsQuery(ctx.loader, ctx.previous?.homeChromeSemantics, ctx.flags.homeChromeEnabled, attempted, ctx.flags.homeChromeIconOnly)
            if (planned) out.add(DexAssistQuery.HOME_CHROME_SEMANTICS)
            planned to attempted
        },
        executor = { ctx, dexAssist, token, draft, diags ->
            @Suppress("UNCHECKED_CAST")
            val (planned, attempted) = token as Pair<Boolean, Boolean>
            val outcome = if (planned) dexAssist?.result(DexAssistQuery.HOME_CHROME_SEMANTICS) else null
            val semantics = HomeChromeAdapter.locateSemantics(ctx.loader, ctx.previous?.homeChromeSemantics, outcome)
            draft.homeChromeSemantics = semantics
            val applicable = ctx.flags.homeChromeEnabled && ctx.flags.homeChromeIconOnly && HomeChromeAdapter.applicable(ctx.loader)
            val ready = applicable && HostComposeSemanticsAccess.resolve(ctx.loader, semantics) != null
            val conclusive = attempted || HomeChromeAdapter.conclusive(outcome)
            diags += AdaptDiagnostic(
                HomeChromeAdapter.SEMANTICS_DIAGNOSTIC,
                when { !applicable -> AdaptState.NOT_APPLICABLE; ready -> AdaptState.FOUND; conclusive -> AdaptState.MISSING; else -> AdaptState.NOT_APPLICABLE },
                when {
                    ready -> "verified-canonical-content-description"; conclusive -> "no-safe-semantics-key"
                    outcome is DexAssistResult.Unavailable -> outcome.reason.name.lowercase()
                    planned && dexAssist == null -> "no-dex-source"
                    planned -> "query_failed"; else -> "disabled-or-absent"
                }
            )
        }
    )

    private val commentComposeMenuAdapter = StandardDexFeatureAdapter<CommentComposeMenuPoints?>(
        featureId = "comment_compose_menu", domain = AdaptDomain.COMMENT,
        diagnosticIds = setOf(CommentComposeMenuAdapter.DIAGNOSTIC), queries = setOf(CommentComposeMenuAdapter.query), jsonKey = "comment_compose_menu",
        reader = AdaptResult::commentComposeMenu, draftProp = AdaptResultDraft::commentComposeMenu, merger = CommentComposeMenuAdapter::merge,
        encoder = { o, v -> v?.let { o.put("comment_compose_menu", it.toJson()) } },
        decoder = { o, d -> o.decodeStrictObj("comment_compose_menu", CommentComposeMenuPoints::fromJson) { d.commentComposeMenu = it } },
        validator = { it?.isStructurallyValid() != false },
        planner = { ctx, out ->
            val planned = CommentComposeMenuAdapter.needsQuery(ctx.loader, ctx.previous?.commentComposeMenu, ctx.flags.commentTopologyEnabled, ctx.wasMissing(CommentComposeMenuAdapter.DIAGNOSTIC))
            if (planned) out.add(CommentComposeMenuAdapter.query)
            planned
        },
        executor = { ctx, dexAssist, token, draft, diags ->
            val en = ctx.flags.commentTopologyEnabled; val planned = token == true; val prevMissing = ctx.wasMissing(CommentComposeMenuAdapter.DIAGNOSTIC)
            val located = CommentComposeMenuAdapter.locate(ctx.loader, dexAssist, en, ctx.previous?.commentComposeMenu, planned)
            draft.commentComposeMenu = located
            val resolved = CommentComposeMenuAdapter.resolve(ctx.loader, located); val applicable = CommentComposeMenuAdapter.applicable(ctx.loader)
            diags += AdaptDiagnostic(
                CommentComposeMenuAdapter.DIAGNOSTIC,
                when { !en || !applicable -> if (prevMissing) AdaptState.MISSING else AdaptState.NOT_APPLICABLE; resolved.isComplete() -> AdaptState.FOUND; planned || prevMissing -> AdaptState.MISSING; else -> AdaptState.NOT_APPLICABLE },
                when {
                    !en -> if (prevMissing) "feature-disabled:cached-attempt-preserved" else "feature-disabled"
                    !applicable -> if (prevMissing) "cached-attempt-preserved" else "not-applicable-host"
                    resolved.isComplete() -> "bubble=${resolved.bubbleRow != null},grouped=${resolved.groupedRow != null},legacy=${resolved.legacyRow != null}"
                    !planned -> "cached-attempt-preserved"; dexAssist == null -> "no-dex-source"
                    else -> when (val o = dexAssist.result(CommentComposeMenuAdapter.query)) {
                        is DexAssistResult.Unavailable -> o.reason.name.lowercase()
                        is DexAssistResult.Candidates -> "incomplete-or-ambiguous:${o.methods.size}"
                    }
                }
            )
        }
    )

    private val kmpGrpcWireAdapter = applicableHook(
        "kmp_grpc_wire_engine", AdaptDomain.KMP_WIRE, KmpGrpcWireAdapter.DIAGNOSTIC, KmpGrpcWireAdapter.query, "kmp_grpc_wire_engine",
        AdaptResult::kmpGrpcWireEngine, AdaptResultDraft::kmpGrpcWireEngine, { it.kmpGrpcWireEnabled || it.commentTopologyEnabled },
        { it.isValidHookPoint() && it.viewField == null && it.paramClassNames?.size in 4..6 },
        KmpGrpcWireAdapter::applicable, { KmpGrpcWireAdapter.direct(it) != null }, { l, p -> KmpGrpcWireAdapter.resolve(l, p) != null },
        KmpGrpcWireAdapter::needsQuery, KmpGrpcWireAdapter::locate
    )

    private val kotlinDefaultWordsAdapter = StandardDexFeatureAdapter<HookPoint?>(
        featureId = "kotlin_default_words", domain = AdaptDomain.HOME_FEED,
        diagnosticIds = setOf(KotlinDefaultWordsLocator.DIAGNOSTIC), queries = setOf(DexAssistQuery.SEARCH_DEFAULT_WORDS_KOTLIN),
        retainMissingOnQuickLocate = false, reader = { it.homeTopBar?.kotlinDefaultWords },
        refreshPredicate = { ctx, value ->
            ctx.flags.kotlinDefaultWordsEnabled && KotlinDefaultWordsLocator.refreshCache(
                true, KotlinDefaultWordsLocator.applicable(ctx.loader), KotlinDefaultWordsLocator.direct(ctx.loader) != null,
                value.homeTopBar?.kotlinDefaultWords != null, value.isDiagnosticAttemptedInCache(KotlinDefaultWordsLocator.DIAGNOSTIC)
            )
        },
        planner = { ctx, out ->
            val directFound = ctx.draft.homeTopBar?.kotlinDefaultWords != null
            val carried = if (!directFound) ctx.previous?.homeTopBar?.kotlinDefaultWords?.takeIf { KotlinDefaultWordsLocator.resolve(ctx.loader, it) != null } else null
            if (!directFound && carried != null) {
                ctx.draft.homeTopBar = ctx.draft.homeTopBar?.copy(kotlinDefaultWords = carried) ?: HomeTopBarPoints(null, null, null, emptyList(), carried)
            }
            val needs = KotlinDefaultWordsLocator.refreshCache(
                ctx.flags.kotlinDefaultWordsEnabled, KotlinDefaultWordsLocator.applicable(ctx.loader),
                directFound, directFound || carried != null, ctx.wasMissing(KotlinDefaultWordsLocator.DIAGNOSTIC)
            )
            if (needs) out.add(DexAssistQuery.SEARCH_DEFAULT_WORDS_KOTLIN)
            needs to (carried != null)
        },
        executor = { ctx, dexAssist, token, draft, diags ->
            @Suppress("UNCHECKED_CAST")
            val (needs, carried) = token as Pair<Boolean, Boolean>
            val en = ctx.flags.kotlinDefaultWordsEnabled; val prevMissing = ctx.wasMissing(KotlinDefaultWordsLocator.DIAGNOSTIC)
            val assist = if (needs) VersionAdapter.locateKotlinDefaultWordsByDex(dexAssist) else {
                val resolved = en && draft.homeTopBar?.kotlinDefaultWords != null
                VersionAdapter.KotlinDefaultWordsDexAssist(
                    null,
                    AdaptDiagnostic(
                        KotlinDefaultWordsLocator.DIAGNOSTIC,
                        when { resolved -> AdaptState.FOUND; prevMissing -> AdaptState.MISSING; else -> AdaptState.NOT_APPLICABLE },
                        when {
                            !en -> if (prevMissing) "feature-disabled:cached-attempt-preserved" else "feature-disabled"
                            resolved && carried -> "cached-verified"; resolved -> "direct"; prevMissing -> "cached-attempt-preserved"; else -> "not-required"
                        }
                    )
                )
            }
            assist.point?.let { p -> draft.homeTopBar = draft.homeTopBar?.copy(kotlinDefaultWords = p) ?: HomeTopBarPoints(null, null, null, emptyList(), p) }
            diags += assist.diagnostic
        }
    )

    private val assistGateAdapter = StandardDexFeatureAdapter<AssistHistory>(
        featureId = "adapt_assist_gate", domain = AdaptDomain.UPDATE,
        diagnosticIds = setOf(AdaptAssistGate.BLOCK_UPDATE_ID, AdaptAssistGate.PLAYER_QUALITY_ID, AdaptAssistGate.COMMENT_TOPOLOGY_ID),
        queries = setOf(DexAssistQuery.BLOCK_UPDATE, DexAssistQuery.PLAYER_DEFAULT_QUALITY, DexAssistQuery.COMMENT_REPLY_MAPPER),
        domainsByDiagnostic = mapOf(
            AdaptAssistGate.BLOCK_UPDATE_ID to AdaptDomain.UPDATE,
            AdaptAssistGate.PLAYER_QUALITY_ID to AdaptDomain.PLAYER_QUALITY,
            AdaptAssistGate.COMMENT_TOPOLOGY_ID to AdaptDomain.COMMENT
        ),
        domainsByQuery = mapOf(
            DexAssistQuery.BLOCK_UPDATE to AdaptDomain.UPDATE,
            DexAssistQuery.PLAYER_DEFAULT_QUALITY to AdaptDomain.PLAYER_QUALITY,
            DexAssistQuery.COMMENT_REPLY_MAPPER to AdaptDomain.COMMENT
        ),
        reader = AssistHistory::of, merger = { live, _ -> live },
        refreshPredicate = { ctx, value ->
            VersionAdapter.assistRefreshNeeded(ctx.loader, value, ctx.flags.blockUpdateEnabled, ctx.flags.playerQualityEnabled, ctx.flags.commentTopologyEnabled)
        }
    )

    internal val adapters: List<DexFeatureAdapter<*>> = listOf(
        pageBoundariesAdapter, playerPopupPromotionAdapter, commentClassicStyleAdapter, sponsorPlayerAdapter,
        playerSpeedSessionAdapter, playerSpeedCalculatorAdapter, weChatShareAdapter, systemEnvironmentAdapter,
        playerSpeedMenuAdapter, storyQualityAdapter, normalAutoSwitchAdapter, detailSpecialTagAdapter,
        commentReplyButtonAdapter, followFeedAdapter, brandSplashDecoderAdapter, brandSplashKntrDrawAdapter,
        brandSplashKntrExitAdapter, brandSplashKntrPageAdapter, commentQuickReplyAdapter, pausedCountdownAdapter,
        pausedRequestApiAdapter, homeTabResourceAdapter, cloudKeyFreezeAdapter, privacyIgnetAdapter,
        privacyKNeuronAdapter, guestPlayerCoreAdapter, homeRecommendEarlyLoadAdapter, aiPlaylistDirectorAdapter,
        followUpRecommendAdapter, detailRelateGameAdapter, legacyStoryDanmakuAdapter, theseus2LongPressAdapter,
        homeChromeAdapter, homeChromeSemanticsAdapter, commentComposeMenuAdapter, kmpGrpcWireAdapter,
        assistGateAdapter, kotlinDefaultWordsAdapter
    )

    internal val standaloneAdapters: List<DexFeatureAdapter<*>> by lazy(LazyThreadSafetyMode.PUBLICATION) { adapters.filter { it.jsonKey != null } }

    internal val quickLocateMissingRetainedDiagnosticIds: Set<String> by lazy(LazyThreadSafetyMode.PUBLICATION) {
        adapters.asSequence().filter { it.retainMissingOnQuickLocate }.flatMap { it.diagnosticIds.asSequence() }.toSet()
    }

    internal fun requiresFeatureRefresh(context: DexFeatureRefreshContext, value: AdaptResult): Boolean =
        KavaMemberLookup.withLookupBatch(context.loader) { adapters.any { it.needsRefresh(context, value) } }

    internal fun planAll(ctx: DexAdaptContext): DexAdaptPlanBundle {
        val queries = linkedSetOf<DexAssistQuery>()
        val tokens = HashMap<String, Any?>(adapters.size * 2)
        for (adapter in adapters) tokens[adapter.featureId] = adapter.plan(ctx, queries)
        return DexAdaptPlanBundle(queries, tokens)
    }

    internal fun executeAll(
        ctx: DexAdaptContext,
        dexAssist: DexAssistSession?,
        bundle: DexAdaptPlanBundle,
        draft: AdaptResultDraft,
        diagnostics: MutableList<AdaptDiagnostic>
    ) {
        for (adapter in adapters) adapter.execute(ctx, dexAssist, bundle.tokens[adapter.featureId], draft, diagnostics)
    }

    internal fun encodeAll(result: AdaptResult, out: JSONObject) {
        for (adapter in standaloneAdapters) adapter.encodeToJson(result, out)
    }

    internal fun decodeAll(obj: JSONObject, draft: AdaptResultDraft): Boolean {
        for (adapter in standaloneAdapters) if (!adapter.decodeInto(obj, draft)) return false
        return true
    }

    internal fun validateAll(result: AdaptResult): Boolean = standaloneAdapters.all { it.validate(result) }

    internal fun mergeAll(live: AdaptResult, cached: AdaptResult, draft: AdaptResultDraft) {
        for (adapter in standaloneAdapters) adapter.mergeInto(live, cached, draft)
    }

    internal fun stripDomains(stale: Set<AdaptDomain>, draft: AdaptResultDraft) {
        for (adapter in standaloneAdapters) if (adapter.domain in stale) adapter.stripInto(draft)
    }
}

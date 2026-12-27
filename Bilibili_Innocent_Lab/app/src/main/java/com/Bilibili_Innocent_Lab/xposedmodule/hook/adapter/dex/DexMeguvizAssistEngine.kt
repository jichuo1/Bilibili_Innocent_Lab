// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.dex

import android.graphics.Canvas
import android.widget.ImageView
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.*
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.dex.DexAssistResult.Reason
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.dex.DexMeguvizQueries.MAX_MATCHES
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.dex.DexMeguvizQueries.dexType
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.PauseCountdownAdapter
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.PegasusLoadMoreShape
import com.Bilibili_Innocent_Lab.xposedmodule.hook.hostui.chrome.HomeChromeComposeLocator
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.KavaMemberLookup
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.ModuleNativeLoader
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.ref.makeAccessible
import com.bilab.plugin.api.model.DexQuerySpec
import io.github.jichuo1.dexmeguviz.*
import io.github.jichuo1.meguviz.hook.dex.DexRefHookBridge
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.lang.reflect.Constructor
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import java.util.IdentityHashMap

/** 宿主静态 DEX 后台兜底。归档快照与调用事实只在本次适配中持有。 */
internal interface TieredDexAssistEngine : DexAssistEngine {
    fun resolveAll(
        queries: Set<DexAssistQuery>, codePaths: List<String>, classLoader: ClassLoader, allowTier2: Boolean
    ): Map<DexAssistQuery, DexAssistResult>
}

internal object DexMeguvizAssistEngine : TieredDexAssistEngine {

    private const val MAX_CODE_ARCHIVES = DexSourceFingerprint.MAX_CODE_ARCHIVES
    private const val MAX_BATCH_RULES = 32
    private const val MAX_PARALLEL_RULES = 64
    private const val MAX_BRIDGE_CANDIDATES = 4096
    private const val MAX_BRIDGE_QUERIES = 4096
    private const val MAX_SPLIT_NAME_CHARS = 122
    private const val MAX_INVOKES = 128
    private const val MAX_EDGE_INVOKES = 512
    private const val MAX_QUERY_WORK = 100_000_000L
    private const val MIB = 1024L * 1024
    private const val NATIVE_OK = 0
    private const val NATIVE_RESULT_LIMIT = 4
    private const val METHOD_REFERENCE = 2L
    private const val NATIVE_LIBRARY_NAME = "dexmeguviz"
    private const val PEGASUS_FRAGMENT_DESCRIPTOR = "Lcom/bilibili/pegasus/PegasusFragment;"
    private const val END_PAGE_SERVICE_DESCRIPTOR =
        "Lcom/bilibili/ship/theseus/ugc/endpage/relatedrecommand/UGCEndPageRelatedRecommendService;"
    private const val SEARCH_VIEW_MODEL_DESCRIPTOR = "Lcom/bilibili/search2/main/MainSearchViewModel;"
    private const val SPONSOR_CONTAINER_PROVIDER_DESCRIPTOR =
        "Lcom/bilibili/ship/theseus/united/player/oldway/playercontainer/TheseusPlayerContainerProvider;"

    private val WORKER_COUNT = Runtime.getRuntime().availableProcessors().coerceIn(2, 4)
    private val limits = ApkFdLimits(1024 * MIB, 512 * MIB, 512 * MIB, 512 * MIB, 64 * MIB, 512 * MIB, 100_000, 16 * MIB, 8 * MIB)
    private val parallelSourceSetLimits = TrustedApkDexSource.SourceSetLimits(
        TrustedApkDexSource.Limits(WORKER_COUNT, 512, (64 * MIB).toInt(), 100_000, 512 * MIB, 512 * MIB, false),
        MAX_CODE_ARCHIVES, 512, 512 * MIB, 512 * MIB
    )
    private val factsOnly = setOf(
        DexAssistQuery.COMMENT_CLASSIC_NATIVE, DexAssistQuery.COMMENT_CLASSIC_KOTLIN,
        DexAssistQuery.SPONSOR_CONTAINER_SCOPE, DexAssistQuery.SEARCH_HOME_STATE, DexAssistQuery.HOME_CHROME_SEMANTICS,
        DexAssistQuery.FOLLOW_FEED_DECORATION_CONSTRUCTORS, DexAssistQuery.COMMENT_REPLY_BUTTON_NATIVE,
        DexAssistQuery.HOME_RECOMMEND_EARLY_LOAD_LISTENER
    )
    private val chromeFallbackFamilies = mapOf(
        DexMeguvizGraphPlans.TAG_HOME_CHROME_TOP_BACKDROP_FALLBACK to "top_backdrop",
        DexMeguvizGraphPlans.TAG_HOME_CHROME_TOP_RIGHT_ACTIONS_FALLBACK to "top_right_actions",
        DexMeguvizGraphPlans.TAG_HOME_CHROME_TOP_CONTENT_CLOSURE_FALLBACK to "top_content",
        DexMeguvizGraphPlans.TAG_HOME_CHROME_BOTTOM_CONTENT_CLOSURE_FALLBACK to "bottom_content"
    )
    private val homeTabFactCategories = setOf(MethodFactsResult.Category.TYPES, MethodFactsResult.Category.FIELDS)

    @Volatile private var nativeState = NativeState.NOT_TRIED
    private enum class NativeState { NOT_TRIED, AVAILABLE, UNAVAILABLE }
    internal enum class ScanStrategy { TIER1_THEN_OPTIONAL_TIER2, DIRECT_TIER2_SNAPSHOT }

    fun nativeAvailability(): String = nativeState.name

    internal fun scanStrategy(queries: Set<DexAssistQuery>): ScanStrategy =
        if (DexMeguvizGraphPlans.requiresArchiveSnapshot(queries)) ScanStrategy.DIRECT_TIER2_SNAPSHOT
        else ScanStrategy.TIER1_THEN_OPTIONAL_TIER2

    override fun resolve(request: DexAssistRequest): DexAssistResult =
        resolveAll(setOf(request.query), request.codePaths, request.classLoader).getValue(request.query)

    override fun resolveAll(
        queries: Set<DexAssistQuery>, codePaths: List<String>, classLoader: ClassLoader
    ): Map<DexAssistQuery, DexAssistResult> = resolveAll(queries, codePaths, classLoader, allowTier2 = true)

    override fun resolveAll(
        queries: Set<DexAssistQuery>, codePaths: List<String>, classLoader: ClassLoader, allowTier2: Boolean
    ): Map<DexAssistQuery, DexAssistResult> {
        if (queries.isEmpty()) return emptyMap()
        fun all(reason: Reason) = queries.associateWith { DexAssistResult.Unavailable(reason) }
        val paths = codePaths.distinct()
        if (paths.isEmpty()) return all(Reason.NO_CODE_PATH)
        if (paths.size > MAX_CODE_ARCHIVES) return all(Reason.TOO_MANY_ARCHIVES)
        if (!ensureNativeLoaded()) return all(Reason.NATIVE_UNAVAILABLE)

        val outcomes = queries.associateWith { Outcome() }
        val rulesByQuery = queries.associateWith(DexMeguvizQueries::rules)
        val rules = rulesByQuery.entries.flatMap { (q, rs) -> rs.map { Rule(q, it) } }
        val graphPlans = queries.associateWith(DexMeguvizQueries::graphPlans).filterValues { it.isNotEmpty() }
        val splitNames = DexSourceFingerprint.splitNamesFor(paths)
        val generation = Any()
        runSafely(onError = { outcomes.values.forEach { if (it.failure == null) it.failure = Reason.QUERY_FAILED } }) {
            if (allowTier2 && scanStrategy(queries) == ScanStrategy.DIRECT_TIER2_SNAPSHOT) {
                runArchive(paths, splitNames, classLoader, generation, rules, graphPlans, outcomes)
            } else {
                val tier1 = runTier1Streaming(paths, splitNames, rules, outcomes, classLoader, generation)
                if (allowTier2) runTier2Supplement(paths, splitNames, classLoader, generation, rules, graphPlans, tier1, outcomes)
                else markDeferredTier2AsRetryable(
                    queries,
                    graphPlans::containsKey,
                    { graphPlans[it]?.any { plan -> plan.fallbackOnly } == true },
                    tier1.crossDexFallbackQueries,
                    outcomes
                )
            }
        }
        return outcomes.mapValues { (_, o) -> o.result() }
    }

    private fun runTier2Supplement(
        paths: List<String>, splitNames: List<String?>, loader: ClassLoader, generation: Any,
        rules: List<Rule>, graphPlans: Map<DexAssistQuery, List<DexGraphPlan>>, tier1: Tier1Summary, outcomes: Map<DexAssistQuery, Outcome>
    ) {
        val tier2Rules = if (tier1.completed) {
            tier1.crossDexFallbackQueries.forEach { outcomes.getValue(it).resetPartial() }
            rules.filter { it.query in tier1.crossDexFallbackQueries && outcomes.getValue(it.query).failure == null }
        } else rules
        val tooManyFallback = linkedSetOf<DexAssistQuery>()
        val tier2Plans = buildMap {
            for ((query, plans) in graphPlans) {
                val o = outcomes.getValue(query)
                val selected = selectTier2Plans(plans, o.failure, o.hasCandidates(), query in tier1.crossDexFallbackQueries)
                if (selected.isEmpty()) continue
                if (o.failure == Reason.TOO_MANY_MATCHES) { tooManyFallback += query; o.resetAll() }
                put(query, selected)
            }
        }
        runArchive(paths, splitNames, loader, generation, tier2Rules, tier2Plans, outcomes)
        restoreUnrescuedTooManyMatches(tooManyFallback, outcomes)
    }

    private fun runArchive(
        paths: List<String>, splitNames: List<String?>, loader: ClassLoader, generation: Any,
        rules: List<Rule>, graphPlans: Map<DexAssistQuery, List<DexGraphPlan>>, outcomes: Map<DexAssistQuery, Outcome>
    ) {
        if (rules.isEmpty() && graphPlans.isEmpty()) return
        withArchiveSnapshot(paths, splitNames) { snapshot ->
            val archive = Archive(snapshot, loader, generation)
            if (rules.isNotEmpty()) archive.collect(rules, outcomes)
            if (graphPlans.isNotEmpty()) archive.collectGraphPlans(graphPlans, outcomes)
        }
    }

    internal fun <T> withArchiveSnapshot(path: String, read: (NativeEngine.SourceSetSnapshot) -> T): T =
        withArchiveSnapshot(listOf(path), read)

    internal fun <T> withArchiveSnapshot(paths: List<String>, read: (NativeEngine.SourceSetSnapshot) -> T): T =
        withArchiveSnapshot(paths, DexSourceFingerprint.splitNamesFor(paths), read)

    internal fun <T> withArchiveSnapshot(
        paths: List<String>, splitNames: List<String?>, read: (NativeEngine.SourceSetSnapshot) -> T
    ): T {
        require(paths.isNotEmpty()) { "paths must not be empty" }
        require(paths.size <= MAX_CODE_ARCHIVES) { "paths count ${paths.size} exceeds MAX_CODE_ARCHIVES ($MAX_CODE_ARCHIVES)" }
        val plan = if (paths.size == 1) ApkMetadataPlan.from(paths[0], null, null, false, null) else {
            val splits = paths.drop(1)
            ApkMetadataPlan.from(paths[0], resolveSplitSlotNames(splits, splitNames.drop(1)), splits.toTypedArray(), false, BooleanArray(splits.size) { false })
        }
        return AndroidApkSources.open(plan, null, limits).use { read(it.snapshot) }
    }

    internal fun resolveSplitSlotNames(splitPaths: List<String>, splitNames: List<String?>): Array<String> {
        val used = HashSet<String>(splitPaths.size * 2)
        return Array(splitPaths.size) { idx ->
            val raw = splitNames.getOrNull(idx)?.takeIf(String::isNotBlank) ?: File(splitPaths[idx]).nameWithoutExtension.removePrefix("split_")
            val cleaned = buildString { for (ch in raw) if (ch.code in 33..126) append(ch) }.ifBlank { "s$idx" }.take(MAX_SPLIT_NAME_CHARS)
            var unique = cleaned; var n = idx
            while (!used.add(unique)) { val s = "-$n"; unique = cleaned.take((MAX_SPLIT_NAME_CHARS - s.length).coerceAtLeast(1)) + s; n++ }
            unique
        }
    }

    internal fun calculateCandidateChunks(
        counts: List<Int>, maxCandidates: Int = MAX_BRIDGE_CANDIDATES, maxQueries: Int = MAX_BRIDGE_QUERIES
    ): List<IntRange> {
        if (counts.isEmpty()) return emptyList()
        val chunks = mutableListOf<IntRange>()
        var start = 0; var sum = 0; var queryCount = 0
        for (i in counts.indices) {
            val count = counts[i].coerceAtLeast(0)
            require(count <= maxCandidates) { "single query candidates ($count) exceeds limit ($maxCandidates)" }
            if (queryCount > 0 && (sum + count > maxCandidates || queryCount + 1 > maxQueries)) {
                chunks += start until i; start = i; sum = 0; queryCount = 0
            }
            sum += count; queryCount++
        }
        if (start < counts.size) chunks += start until counts.size
        return chunks
    }

    private data class Rule(val query: DexAssistQuery, val bytes: ByteArray)
    private class Rejected(val reason: Reason) : RuntimeException()
    private class CrossDexRequired : RuntimeException()
    private data class BoundCandidate(val candidate: NativeEngine.MethodCandidate, val method: Method?)

    private class Outcome {
        val methods = linkedSetOf<Method>()
        val classes = linkedSetOf<Class<*>>()
        val related = linkedMapOf<Method, MutableSet<Class<*>>>()
        var failure: Reason? = null
        var graphFailure: Reason? = null
        var bindFailures = 0

        fun hasCandidates() = methods.isNotEmpty() || classes.isNotEmpty()
        fun relate(method: Method, type: Class<*>) { related.getOrPut(method) { linkedSetOf() } += type }
        fun ensureWithinCap() {
            if (methods.size > MAX_MATCHES || classes.size > MAX_MATCHES || related.values.any { it.size > MAX_MATCHES }) {
                throw Rejected(Reason.TOO_MANY_MATCHES)
            }
        }
        fun resetPartial() { methods.clear(); classes.clear(); related.clear(); bindFailures = 0 }
        fun resetAll() { resetPartial(); failure = null; graphFailure = null }
        fun result(): DexAssistResult =
            DexGraphResultPolicy.resolveOutcomeFailure(failure, graphFailure, hasCandidates(), bindFailures)
                ?.let(DexAssistResult::Unavailable)
                ?: DexAssistResult.Candidates(methods.toList(), classes.toList(), related.mapValues { it.value.toList() })
    }

    private interface FactBackend {
        fun invokes(data: NativeEngine.MethodCandidate): List<MethodCallsResult.Row>
        fun invokesBounded(data: NativeEngine.MethodCandidate): List<MethodCallsResult.Row>
        fun declarationCandidate(owner: String, name: String, prototype: String): NativeEngine.MethodCandidate?
        fun peersByNameAndProto(name: String, prototype: String): List<NativeEngine.MethodCandidate>
        fun members(owner: String): List<BoundCandidate>
        fun storyResourceMember(owner: String): BoundCandidate?
        fun homeTabFacts(data: NativeEngine.MethodCandidate): Pair<Set<String>, Set<String>>?
        fun ownerHasAdDomainCall(data: NativeEngine.MethodCandidate): Boolean
        fun bindMethodDescriptor(owner: String, name: String, prototype: String): Method?
        fun bindOwner(descriptor: String): Class<*>?
    }

    private class Tier1Slice(
        val dexOrdinal: Int,
        val resultsByChunkRule: List<NativeEngine.QueryResult>,
        val calls: Map<Long, List<MethodCallsResult.Row>>,
        val homeTabFacts: Map<Long, Pair<Set<String>, Set<String>>>,
        val storyOwnerMemberResults: Map<String, NativeEngine.QueryResult>,
        val sameDexDeclarations: Map<Triple<String, String, String>, NativeEngine.MethodCandidate?>,
        val adQueueOwnersWithAdCall: Set<String>,
        val crossDexQueries: Set<DexAssistQuery>,
        val sliceFailures: Map<DexAssistQuery, Reason>
    )

    private class Tier1Summary(val completed: Boolean, val crossDexFallbackQueries: Set<DexAssistQuery>)

    // --- 共享查询/绑定/结果校验辅助 ---

    private inline fun runSafely(onError: () -> Unit, block: () -> Unit) {
        try { block() } catch (_: Exception) { onError() } catch (_: LinkageError) { onError() }
    }

    private fun String.descriptorToClassName() = removePrefix("L").removeSuffix(";").replace('/', '.')
    private fun String.descriptorInner() = removePrefix("L").removeSuffix(";")
    private fun isRegularMethod(name: String) = name != "<init>" && name != "<clinit>"
    private fun isUserDescriptor(desc: String) =
        desc.isNotBlank() && desc.startsWith("L") && desc.endsWith(";") && !DexMeguvizGraphPlans.isSystemDescriptor(desc)

    private fun queryResultFailure(result: NativeEngine.QueryResult, expectedSnapshotId: String): Reason? = when {
        result.snapshotId != expectedSnapshotId -> Reason.QUERY_FAILED
        result.reason == NATIVE_RESULT_LIMIT -> Reason.TOO_MANY_MATCHES
        result.executionStatus != NATIVE_OK || result.unknownRows != 0L || result.visitedMethods != result.totalMethods -> Reason.QUERY_FAILED
        result.candidateCount() > MAX_MATCHES -> Reason.TOO_MANY_MATCHES
        else -> null
    }

    private fun bindMethodShared(loader: ClassLoader, generation: Any, owner: String, name: String, prototype: String): Method? =
        if (!isRegularMethod(name)) null
        else RuntimeMethodBinder.bindDescriptor(loader, generation, owner, name, prototype).method?.takeIf { it.makeAccessible() }

    private fun bindOwnerShared(loader: ClassLoader, generation: Any, descriptor: String): Class<*>? =
        descriptor.takeIf(String::isNotBlank)
            ?.let { RuntimeMemberBinder.bindOwnerDescriptor(loader, generation, it) }
            ?.takeIf { it.status == RuntimeMemberBinder.Status.OWNER_ONLY }?.declaringClass

    private fun hasStoryPolicyAbi(ownerCls: Class<*>?): Boolean =
        ownerCls == null || KavaMemberLookup.declaredMethods(ownerCls, makeAccessible = true) {
            StoryQualityLocator.policyAbi(it, it.returnType.name)
        }.isNotEmpty()

    private fun executeBatchBisect(
        snapshot: NativeEngine.SourceSetSnapshot, payloads: List<ByteArray>,
        onResult: (Int, NativeEngine.QueryResult) -> Unit, onSingleFailure: (Int) -> Unit
    ) {
        fun runRange(from: Int, to: Int) {
            val count = to - from
            if (count <= 0) return
            if (count == 1) {
                try { onResult(from, snapshot.queryMethods(payloads[from])) }
                catch (_: NativeEngine.NativeFailure) { onSingleFailure(from) }
                catch (_: Exception) { onSingleFailure(from) }
                return
            }
            val arr = Array(count) { payloads[from + it] }
            val batch = try { MethodBatchQuery.execute(snapshot, arr, 4 * MIB, MAX_QUERY_WORK) }
            catch (_: MethodBatchQuery.Failure) { val mid = from + count / 2; runRange(from, mid); runRange(mid, to); return }
            catch (_: NativeEngine.NativeFailure) { val mid = from + count / 2; runRange(from, mid); runRange(mid, to); return }
            for (i in 0 until count) onResult(from + i, batch.get(i))
        }
        runRange(0, payloads.size)
    }

    private fun collectAcceptedResults(
        accepted: Map<DexAssistQuery, List<NativeEngine.QueryResult>>,
        bindings: IdentityHashMap<NativeEngine.QueryResult, DexRefHookBridge.QueryBindings>,
        collector: CandidateCollector, outcomes: Map<DexAssistQuery, Outcome>, onCrossDex: ((DexAssistQuery) -> Unit)? = null
    ) {
        for ((query, results) in accepted) {
            val outcome = outcomes.getValue(query)
            try {
                for (result in results) {
                    val bound = bindings[result]
                    for (index in 0 until result.candidateCount()) {
                        collector.collectCandidate(query, result.candidate(index), bound?.candidates()?.get(index)?.method(), outcome)
                        outcome.ensureWithinCap()
                    }
                }
            } catch (_: CrossDexRequired) { if (onCrossDex != null) onCrossDex(query) else outcome.failure = Reason.QUERY_FAILED }
            catch (rejected: Rejected) { outcome.failure = rejected.reason }
            catch (_: Exception) { outcome.failure = Reason.QUERY_FAILED }
            catch (_: LinkageError) { outcome.failure = Reason.QUERY_FAILED }
        }
    }

    private fun callsLimitForQuery(query: DexAssistQuery): Int? = when (query) {
        DexAssistQuery.COMMENT_CLASSIC_NATIVE, DexAssistQuery.COMMENT_CLASSIC_KOTLIN,
        DexAssistQuery.PLAYER_POPUP_ADVERT_FLOAT, DexAssistQuery.PLAYER_SPEED_MENU,
        DexAssistQuery.SPONSOR_RUN_PLAYABLE, DexAssistQuery.SPONSOR_PLAYER_WRAPPER,
        DexAssistQuery.STORY_QUALITY_MATCH -> MAX_INVOKES
        DexAssistQuery.FOLLOW_FEED_DECORATION_CONSTRUCTORS, DexAssistQuery.PEGASUS_DIVIDER,
        DexAssistQuery.PLAYER_END_PAGE_MERGER, DexAssistQuery.SEARCH_HOME_STATE,
        DexAssistQuery.SPONSOR_CONTAINER_SCOPE, DexAssistQuery.HOME_RECOMMEND_EARLY_LOAD_LISTENER -> MAX_EDGE_INVOKES
        else -> null
    }

    private fun shouldInspectCallsInTier1(query: DexAssistQuery, cand: NativeEngine.MethodCandidate): Boolean = when (query) {
        DexAssistQuery.PEGASUS_DIVIDER, DexAssistQuery.HOME_RECOMMEND_EARLY_LOAD_LISTENER -> cand.owner == PEGASUS_FRAGMENT_DESCRIPTOR
        DexAssistQuery.PLAYER_END_PAGE_MERGER -> cand.owner == END_PAGE_SERVICE_DESCRIPTOR
        DexAssistQuery.SEARCH_HOME_STATE -> cand.owner == SEARCH_VIEW_MODEL_DESCRIPTOR
        DexAssistQuery.SPONSOR_CONTAINER_SCOPE -> cand.owner == SPONSOR_CONTAINER_PROVIDER_DESCRIPTOR
        DexAssistQuery.PLAYER_SPEED_MENU, DexAssistQuery.SPONSOR_RUN_PLAYABLE,
        DexAssistQuery.SPONSOR_PLAYER_WRAPPER, DexAssistQuery.STORY_QUALITY_MATCH -> isRegularMethod(cand.name)
        DexAssistQuery.COMMENT_CLASSIC_NATIVE, DexAssistQuery.COMMENT_CLASSIC_KOTLIN,
        DexAssistQuery.FOLLOW_FEED_DECORATION_CONSTRUCTORS, DexAssistQuery.PLAYER_POPUP_ADVERT_FLOAT -> true
        else -> false
    }

    private fun countPrototypeParams(prototype: String): Int {
        if (!prototype.startsWith("(")) return -1
        var i = 1; var count = 0
        while (i < prototype.length && prototype[i] != ')') {
            while (i < prototype.length && prototype[i] == '[') i++
            if (i >= prototype.length) return -1
            if (prototype[i] == 'L') { i = prototype.indexOf(';', i).takeIf { it >= 0 }?.plus(1) ?: return -1 } else i++
            count++
        }
        return if (i < prototype.length && prototype[i] == ')') count else -1
    }

    private fun filterMethodCalls(inspected: MethodCallsResult): List<MethodCallsResult.Row> =
        (0 until inspected.rowCount()).map(inspected::row).filter { it.targetDomain == METHOD_REFERENCE }

    private fun extractHomeTabFactSets(facts: MethodFactsResult): Pair<Set<String>, Set<String>> {
        val casts = linkedSetOf<String>(); val fields = linkedSetOf<String>()
        if (facts.availability(MethodFactsResult.Category.TYPES) == MethodFactsResult.Availability.CHECKED) {
            for (i in 0 until facts.typeCount()) facts.type(i).takeIf { it.opcode == TypeUseOpcode.CHECK_CAST.code.toLong() }?.let { casts += it.descriptor }
        }
        if (facts.availability(MethodFactsResult.Category.FIELDS) == MethodFactsResult.Availability.CHECKED) {
            for (i in 0 until facts.fieldCount()) facts.field(i).takeIf { it.typeDescriptor == "Ljava/lang/String;" }?.let { fields += it.owner }
        }
        return casts to fields
    }

    private fun needsCandidateBinding(query: DexAssistQuery, data: NativeEngine.MethodCandidate): Boolean =
        query !in factsOnly && isRegularMethod(data.name) &&
            !(query == DexAssistQuery.PEGASUS_DIVIDER && data.owner == PEGASUS_FRAGMENT_DESCRIPTOR) &&
            !(query == DexAssistQuery.PLAYER_END_PAGE_MERGER && data.owner == END_PAGE_SERVICE_DESCRIPTOR)

    private fun bindMethodQueries(
        accepted: Map<DexAssistQuery, List<NativeEngine.QueryResult>>, loader: ClassLoader
    ): IdentityHashMap<NativeEngine.QueryResult, DexRefHookBridge.QueryBindings> {
        val toBind = ArrayList<NativeEngine.QueryResult>()
        val seen = IdentityHashMap<NativeEngine.QueryResult, Boolean>()
        for ((query, results) in accepted) {
            if (query in factsOnly) continue
            for (res in results) {
                val n = res.candidateCount()
                if (n > 0 && !seen.containsKey(res) && (0 until n).any { needsCandidateBinding(query, res.candidate(it)) }) {
                    seen[res] = true; toBind.add(res)
                }
            }
        }
        val out = IdentityHashMap<NativeEngine.QueryResult, DexRefHookBridge.QueryBindings>(toBind.size)
        for (range in calculateCandidateChunks(toBind.map { it.candidateCount() })) {
            val sub = toBind.subList(range.first, range.last + 1)
            val boundQueries = DexRefHookBridge.bindBatch(sub, loader, sub.sumOf { it.candidateCount() }.coerceIn(1, MAX_BRIDGE_CANDIDATES)).queries()
            for (i in sub.indices) out[sub[i]] = boundQueries[i]
        }
        return out
    }

    private fun runTier1Streaming(
        paths: List<String>, splitNames: List<String?>, rules: List<Rule>,
        outcomes: Map<DexAssistQuery, Outcome>, loader: ClassLoader, generation: Any
    ): Tier1Summary {
        if (rules.isEmpty()) return Tier1Summary(completed = true, emptySet())
        val splitSlots = if (paths.size > 1) resolveSplitSlotNames(paths.drop(1), splitNames.drop(1)) else emptyArray()
        val inputs = paths.mapIndexed { idx, p -> TrustedApkDexSource.Input(File(p), if (idx == 0) "base" else "split.${splitSlots[idx - 1]}", false) }
        val scanned = linkedMapOf<DexAssistQuery, MutableList<Pair<Tier1Slice, NativeEngine.QueryResult>>>()
        val crossDexFallback = linkedSetOf<DexAssistQuery>()
        var streamOk = true
        runSafely(onError = { outcomes.values.forEach(Outcome::resetAll); streamOk = false }) {
            for (chunk in rules.chunked(MAX_PARALLEL_RULES)) {
                val result = ParallelDexQuery.mapAll(
                    inputs, TrustedApkDexSource.Policy.TRUSTED_IMMUTABLE_APK, parallelSourceSetLimits,
                    chunk.map { ParallelDexQuery.Rule.method(it.bytes) }, 64 * MIB, true, 4 * MIB, MAX_QUERY_WORK,
                    ParallelDexQuery.SourceMapper { entry, dexSnapshot, ruleResults ->
                        val snapId = dexSnapshot.info().snapshotId
                        val callsMap = mutableMapOf<Long, List<MethodCallsResult.Row>>()
                        val homeTabMap = mutableMapOf<Long, Pair<Set<String>, Set<String>>>()
                        val storyMembersMap = mutableMapOf<String, NativeEngine.QueryResult>()
                        val sameDexDeclsMap = mutableMapOf<Triple<String, String, String>, NativeEngine.MethodCandidate?>()
                        val adQueueOwnersChecked = linkedSetOf<String>()
                        val adQueueOwnersWithAdCall = linkedSetOf<String>()
                        val sliceCrossDex = linkedSetOf<DexAssistQuery>()
                        val sliceFailures = linkedMapOf<DexAssistQuery, Reason>()
                        val qrList = ArrayList<NativeEngine.QueryResult>(ruleResults.size)

                        fun inspectCallsInSnapshot(cand: NativeEngine.MethodCandidate, limit: Int): List<MethodCallsResult.Row>? {
                            callsMap[cand.methodIndex]?.let { return it }
                            val inspected = dexSnapshot.inspectMethodCalls(cand.methodIndex, limit + 1, MAX_QUERY_WORK, 0)
                            if (inspected.snapshotId != snapId || inspected.callerOwner != cand.owner ||
                                inspected.callerName != cand.name || inspected.callerPrototype != cand.prototype) return null
                            if (inspected.rowCount() > limit) throw Rejected(Reason.TOO_MANY_MATCHES)
                            return filterMethodCalls(inspected).also { callsMap[cand.methodIndex] = it }
                        }

                        for (idx in ruleResults.indices) {
                            val query = chunk[idx].query
                            val qr = ruleResults[idx].method().also(qrList::add)
                            val singleErr = queryResultFailure(qr, snapId)
                            if (singleErr != null) { sliceFailures.putIfAbsent(query, singleErr); continue }
                            val count = qr.candidateCount()
                            if (count == 0) continue
                            if (query == DexAssistQuery.COMMENT_REPLY_BUTTON_NATIVE) { sliceCrossDex += query; continue }
                            val callLimit = callsLimitForQuery(query)
                            try {
                                for (cIdx in 0 until count) {
                                    val cand = qr.candidate(cIdx)
                                    if (callLimit != null && shouldInspectCallsInTier1(query, cand)) {
                                        val rows = inspectCallsInSnapshot(cand, callLimit) ?: run { sliceFailures.putIfAbsent(query, Reason.QUERY_FAILED); break }
                                        if (query == DexAssistQuery.COMMENT_CLASSIC_KOTLIN) {
                                            for (callee in rows) {
                                                if (callee.name == "<init>" || countPrototypeParams(callee.prototype) != 6) continue
                                                val key = Triple(callee.owner, callee.name, callee.prototype)
                                                if (!sameDexDeclsMap.containsKey(key)) {
                                                    val decl = dexSnapshot.queryMethods(DexMeguvizQueries.declaration(callee.owner, callee.name, callee.prototype))
                                                    val wrapper = if (queryResultFailure(decl, snapId) == null && decl.candidateCount() == 1) decl.candidate(0) else null
                                                    sameDexDeclsMap[key] = wrapper
                                                    wrapper?.let { inspectCallsInSnapshot(it, MAX_INVOKES) }
                                                }
                                            }
                                        }
                                    }
                                    if (query == DexAssistQuery.HOME_TAB_RESOURCE && isRegularMethod(cand.name)) {
                                        val facts = MethodFactsExecution.inspect(dexSnapshot, cand.methodIndex, MethodFactsRequest(homeTabFactCategories, MAX_EDGE_INVOKES + 1, MAX_QUERY_WORK, 0L))
                                        if (facts.snapshotId == snapId && facts.methodRef == cand.methodIndex) homeTabMap[cand.methodIndex] = extractHomeTabFactSets(facts)
                                    }
                                    if (query == DexAssistQuery.STORY_QUALITY_DEFAULT && isRegularMethod(cand.name) && !storyMembersMap.containsKey(cand.owner)) {
                                        val membersRes = dexSnapshot.queryMethods(DexMeguvizQueries.ownerMembers(cand.owner))
                                        queryResultFailure(membersRes, snapId)?.let { sliceFailures.putIfAbsent(query, it) } ?: run {
                                            storyMembersMap[cand.owner] = membersRes
                                            for (mIdx in 0 until membersRes.candidateCount()) inspectCallsInSnapshot(membersRes.candidate(mIdx), MAX_INVOKES)
                                        }
                                    }
                                    if (query == DexAssistQuery.STORY_QUALITY_MATCH && isRegularMethod(cand.name) &&
                                        callsMap[cand.methodIndex].orEmpty().any { it.name != "<init>" && StoryQualityLocator.flattenedQualityOwner(it.owner.descriptorToClassName()) }
                                    ) sliceCrossDex += query
                                    if (query == DexAssistQuery.HOST_PERF_AD_UI_EVENT_QUEUE && isRegularMethod(cand.name) && cand.owner !in adQueueOwnersChecked) {
                                        adQueueOwnersChecked += cand.owner
                                        val membersRes = dexSnapshot.queryMethods(DexMeguvizQueries.ownerMembers(cand.owner))
                                        if (queryResultFailure(membersRes, snapId) == null) {
                                            for (mIdx in 0 until membersRes.candidateCount()) {
                                                val rows = runCatching {
                                                    inspectCallsInSnapshot(membersRes.candidate(mIdx), MAX_INVOKES)
                                                }.getOrNull().orEmpty()
                                                if (rows.any { HostPerfOptimizationAdapter.isAdDomainDescriptor(it.owner) }) {
                                                    adQueueOwnersWithAdCall += cand.owner
                                                    break
                                                }
                                            }
                                        }
                                    }
                                }
                            } catch (rejected: Rejected) { sliceFailures.putIfAbsent(query, rejected.reason) }
                        }
                        Tier1Slice(entry.ordinal, qrList, callsMap, homeTabMap, storyMembersMap, sameDexDeclsMap, adQueueOwnersWithAdCall, sliceCrossDex, sliceFailures)
                    }
                )
                for (sr in result.ordered) {
                    val slice = sr.value
                    crossDexFallback += slice.crossDexQueries
                    slice.sliceFailures.forEach { (q, r) -> outcomes.getValue(q).let { if (it.failure == null) it.failure = r } }
                    slice.resultsByChunkRule.forEachIndexed { idx, qr -> scanned.getOrPut(chunk[idx].query) { mutableListOf() } += slice to qr }
                }
            }
        }
        if (!streamOk) return Tier1Summary(completed = false, emptySet())

        val candidateToSlice = IdentityHashMap<NativeEngine.MethodCandidate, Tier1Slice>()
        val accepted = linkedMapOf<DexAssistQuery, List<NativeEngine.QueryResult>>()
        for ((query, slicePairs) in scanned) {
            val outcome = outcomes.getValue(query)
            if (outcome.failure != null || query in crossDexFallback) continue
            val uniqueCount = slicePairs.asSequence()
                .flatMap { (s, qr) -> (0 until qr.candidateCount()).asSequence().map { s.dexOrdinal to qr.candidate(it).methodIndex } }
                .distinct().count()
            if (uniqueCount + outcome.methods.size > MAX_MATCHES) { outcome.failure = Reason.TOO_MANY_MATCHES; continue }
            accepted[query] = slicePairs.map { (s, qr) ->
                for (i in 0 until qr.candidateCount()) candidateToSlice[qr.candidate(i)] = s; qr
            }
        }
        val tier1Backend = createTier1Backend(candidateToSlice, loader, generation)
        collectAcceptedResults(accepted, bindMethodQueries(accepted, loader), CandidateCollector(tier1Backend, loader, generation), outcomes) { crossDexFallback += it }
        return Tier1Summary(completed = true, crossDexFallbackQueries = crossDexFallback)
    }

    private fun createTier1Backend(
        candidateToSlice: IdentityHashMap<NativeEngine.MethodCandidate, Tier1Slice>, loader: ClassLoader, generation: Any
    ): FactBackend = object : FactBackend {
        private val cachedMembers = mutableMapOf<String, List<BoundCandidate>>()
        private fun sliceOf(data: NativeEngine.MethodCandidate) = candidateToSlice[data] ?: throw CrossDexRequired()
        override fun invokes(data: NativeEngine.MethodCandidate) = sliceOf(data).calls[data.methodIndex] ?: throw Rejected(Reason.QUERY_FAILED)
        override fun invokesBounded(data: NativeEngine.MethodCandidate) = invokes(data)
        override fun declarationCandidate(owner: String, name: String, prototype: String): NativeEngine.MethodCandidate? {
            val key = Triple(owner, name, prototype)
            for (slice in candidateToSlice.values.distinct()) slice.sameDexDeclarations[key]?.let { candidateToSlice[it] = slice; return it }
            throw CrossDexRequired()
        }
        override fun peersByNameAndProto(name: String, prototype: String) = throw CrossDexRequired()
        override fun members(owner: String): List<BoundCandidate> = cachedMembers.getOrPut(owner) {
            if (!hasStoryPolicyAbi(bindOwner(owner))) return@getOrPut emptyList()
            val slice = candidateToSlice.values.firstOrNull { it.storyOwnerMemberResults.containsKey(owner) } ?: throw CrossDexRequired()
            DexRefHookBridge.bind(slice.storyOwnerMemberResults.getValue(owner), loader, MAX_MATCHES).candidates().map { b ->
                candidateToSlice[b.candidate()] = slice; BoundCandidate(b.candidate(), b.method())
            }
        }
        override fun storyResourceMember(owner: String) = throw CrossDexRequired()
        override fun homeTabFacts(data: NativeEngine.MethodCandidate) = sliceOf(data).homeTabFacts[data.methodIndex]
        override fun ownerHasAdDomainCall(data: NativeEngine.MethodCandidate) = data.owner in sliceOf(data).adQueueOwnersWithAdCall
        override fun bindMethodDescriptor(owner: String, name: String, prototype: String) = bindMethodShared(loader, generation, owner, name, prototype)
        override fun bindOwner(descriptor: String) = bindOwnerShared(loader, generation, descriptor)
    }

    private class CandidateCollector(
        private val backend: FactBackend, private val loader: ClassLoader, private val generation: Any
    ) {
        private fun invokes(data: NativeEngine.MethodCandidate) = backend.invokes(data)
        private fun invokesBounded(data: NativeEngine.MethodCandidate) = backend.invokesBounded(data)
        private fun members(owner: String) = backend.members(owner)
        private fun bindOwner(descriptor: String) = backend.bindOwner(descriptor)
        private fun bindCtor(owner: String, proto: String): Constructor<*>? =
            RuntimeMemberBinder.bindConstructorDescriptor(loader, generation, owner, proto).constructor
        private fun resolveInvoke(row: MethodCallsResult.Row): Method? =
            if (row.name == "<init>") null else backend.bindMethodDescriptor(row.owner, row.name, row.prototype)
        private fun initInvokes(data: NativeEngine.MethodCandidate): List<Pair<String, String>> =
            invokes(data).mapNotNull { if (it.name == "<init>") it.owner to it.prototype else null }
        private fun MethodCallsResult.Row.references(c: NativeEngine.MethodCandidate) = owner == c.owner && name == c.name && prototype == c.prototype
        private fun MethodCallsResult.Row.readsDefaultQuality() =
            owner == "Lcom/bilibili/playerbizcommon/utils/PlayerSettingHelper;" && name == "getDefaultQuality" && prototype == "()I"

        private inline fun forEachConstructed(
            data: NativeEngine.MethodCandidate, proto: String? = null, onMiss: () -> Unit = {}, action: (Constructor<*>) -> Unit
        ) {
            for (row in invokesBounded(data)) {
                if (row.name != "<init>" || (proto != null && row.prototype != proto)) continue
                bindCtor(row.owner, row.prototype)?.let(action) ?: onMiss()
            }
        }

        fun collectCandidate(query: DexAssistQuery, data: NativeEngine.MethodCandidate, bound: Method?, outcome: Outcome) {
            when {
                query == DexAssistQuery.COMMENT_CLASSIC_NATIVE || query == DexAssistQuery.COMMENT_CLASSIC_KOTLIN -> { collectClassic(query, data, outcome); return }
                query == DexAssistQuery.FOLLOW_FEED_DECORATION_CONSTRUCTORS -> { collectDecorationConstructors(data, outcome); return }
                query == DexAssistQuery.COMMENT_REPLY_BUTTON_NATIVE -> { collectCommentReplyButton(data, outcome); return }
                query == DexAssistQuery.PEGASUS_DIVIDER && data.owner == PEGASUS_FRAGMENT_DESCRIPTOR -> { collectPegasusDividerEdges(data, outcome); return }
                query == DexAssistQuery.PLAYER_END_PAGE_MERGER && data.owner == END_PAGE_SERVICE_DESCRIPTOR -> { collectEndPageMergerEdges(data, outcome); return }
                query == DexAssistQuery.SEARCH_HOME_STATE && data.owner == SEARCH_VIEW_MODEL_DESCRIPTOR -> {
                    forEachConstructed(data, "(Ljava/util/List;)V", onMiss = { outcome.bindFailures++ }) { outcome.classes += it.declaringClass }; return
                }
                query == DexAssistQuery.SPONSOR_CONTAINER_SCOPE && data.owner == SPONSOR_CONTAINER_PROVIDER_DESCRIPTOR -> {
                    forEachConstructed(data) { if (isSponsorContainerScope(it.declaringClass)) outcome.classes += it.declaringClass }; return
                }
                query == DexAssistQuery.HOME_RECOMMEND_EARLY_LOAD_LISTENER -> { collectHomeEarlyLoadListener(data, outcome); return }
                query == DexAssistQuery.SPONSOR_CONTAINER_SCOPE || query == DexAssistQuery.SEARCH_HOME_STATE -> {
                    val owner = RuntimeMemberBinder.bindConstructor(loader, generation, data).constructor?.declaringClass ?: run { outcome.bindFailures++; return }
                    if (query == DexAssistQuery.SPONSOR_CONTAINER_SCOPE && !isSponsorContainerScope(owner)) return
                    outcome.classes += owner; return
                }
                query == DexAssistQuery.HOME_CHROME_SEMANTICS -> {
                    outcome.classes += bindOwner(data.owner) ?: run { outcome.bindFailures++; return }; return
                }
            }
            if (!isRegularMethod(data.name)) return
            val method = bound?.takeIf { it.makeAccessible() } ?: run { outcome.bindFailures++; return }
            if (query == DexAssistQuery.SPONSOR_PLAYER_WRAPPER &&
                !declaresFields(method.declaringClass, SponsorPlayerAccess.CORE_CLASS, "kotlinx.coroutines.CoroutineScope")) return
            if (query == DexAssistQuery.PLAYER_POPUP_ADVERT_FLOAT) {
                if (invokes(data).any { it.owner == "Lcom/bilibili/adcommon/data/model/Card;" && it.name == "isValidDanmaku" }) return
                if (!PlayerPopupPromotionAdapter.verifiedAdvertFloat(method)) return
            }
            if (query == DexAssistQuery.STORY_QUALITY_MATCH && !collectStoryMatch(data, method, outcome)) return
            if (query == DexAssistQuery.HOST_PERF_FEE_MMA_PROCESSOR &&
                !HostPerfOptimizationAdapter.verify(loader, HostPerfOptimizationAdapter.Family.FEE_MMA_PROCESSOR, method.declaringClass)) return
            if (query == DexAssistQuery.HOST_PERF_AD_UI_EVENT_QUEUE) {
                if (!backend.ownerHasAdDomainCall(data)) return
                if (!HostPerfOptimizationAdapter.verify(loader, HostPerfOptimizationAdapter.Family.AD_UI_EVENT_QUEUE, method.declaringClass)) return
                val adExec = KavaMemberLookup.classOrNull(loader, HostPerfOptimizationAdapter.AD_EXECUTOR) ?: return
                outcome.methods += method
                outcome.relate(method, adExec)
                return
            }
            outcome.methods += method
            if (query == DexAssistQuery.PLAYER_SPEED_MENU && PlayerSpeedMenuAdapter.factoryAbi(method)) relateSpeedOptionModels(method, initInvokes(data), outcome)
            if (query == DexAssistQuery.STORY_QUALITY_DEFAULT && StoryQualityLocator.integerAbi(method)) collectStoryDefault(data, outcome)
            if (query in SponsorPlayerLocator.queries) relateSponsorSeekClasses(method, initInvokes(data), outcome)
            if (query == DexAssistQuery.HOME_TAB_RESOURCE && HomeTabResourceAdapter.verifiedBuildMethod(method)) {
                backend.homeTabFacts(data)?.let { (casts, fields) -> relateHomeTabDescriptors(method, casts, fields, outcome) }
            }
        }

        fun declaresFields(owner: Class<*>, first: String, second: String): Boolean {
            val types = KavaMemberLookup.declaredFields(owner).mapTo(hashSetOf()) { it.type.name }
            return first in types && second in types
        }

        fun isSponsorContainerScope(owner: Class<*>) =
            owner.superclass?.name == "kotlin.coroutines.jvm.internal.SuspendLambda" &&
                declaresFields(owner, "android.content.Context", SponsorPlayerAccess.CONTAINER_CLASS)

        fun isItemDecoration(constructed: Class<*>): Boolean =
            generateSequence<Class<*>>(constructed.superclass) { it.superclass }.any { it.name == "androidx.recyclerview.widget.RecyclerView\$ItemDecoration" }

        fun addPegasusDividerMethods(cls: Class<*>, recycler: Class<*>, state: Class<*>, outcome: Outcome) {
            KavaMemberLookup.declaredMethods(cls, makeAccessible = true) {
                it.name == "onDrawOver" && !Modifier.isAbstract(it.modifiers) && !Modifier.isStatic(it.modifiers) &&
                    it.returnType == Void.TYPE && it.parameterTypes.contentEquals(arrayOf(Canvas::class.java, recycler, state))
            }.forEach { outcome.methods += it }
        }

        private fun collectDecorationConstructors(data: NativeEngine.MethodCandidate, outcome: Outcome) {
            val caller = backend.bindMethodDescriptor(data.owner, data.name, data.prototype) ?: return
            outcome.methods += caller
            forEachConstructed(data) { if (isItemDecoration(it.declaringClass)) outcome.relate(caller, it.declaringClass) }
        }

        private fun collectPegasusDividerEdges(data: NativeEngine.MethodCandidate, outcome: Outcome) {
            val recycler = KavaMemberLookup.classOrNull(loader, "androidx.recyclerview.widget.RecyclerView") ?: return
            val state = KavaMemberLookup.classOrNull(loader, "androidx.recyclerview.widget.RecyclerView\$State") ?: return
            forEachConstructed(data) { if (isItemDecoration(it.declaringClass)) addPegasusDividerMethods(it.declaringClass, recycler, state, outcome) }
        }

        private fun collectEndPageMergerEdges(data: NativeEngine.MethodCandidate, outcome: Outcome) {
            for (row in invokesBounded(data)) {
                if (row.prototype != "(Ljava/util/List;Ljava/util/List;)Ljava/util/List;") continue
                resolveInvoke(row)?.let { outcome.methods += it } ?: outcome.bindFailures++
            }
        }

        private fun collectHomeEarlyLoadListener(data: NativeEngine.MethodCandidate, outcome: Outcome) {
            val scroll = KavaMemberLookup.classOrNull(loader, "androidx.recyclerview.widget.RecyclerView\$OnScrollListener") ?: return
            val attach = KavaMemberLookup.classOrNull(loader, "androidx.recyclerview.widget.RecyclerView\$OnChildAttachStateChangeListener")
                ?.takeIf { it.isInterface } ?: return
            fun isListener(t: Class<*>) = t.superclass == scroll && attach.isAssignableFrom(t)
            fun checkContCtor(c: Constructor<*>) = c.parameterTypes.takeIf {
                it.size == 3 && it[0].name == PegasusLoadMoreShape.PEGASUS_FRAGMENT && it[2].name == PegasusLoadMoreShape.CONTINUATION && isListener(it[1])
            }?.get(1)
            if (data.owner == PEGASUS_FRAGMENT_DESCRIPTOR) {
                forEachConstructed(data) { ctor ->
                    val cls = ctor.declaringClass
                    if (isListener(cls)) outcome.classes += cls
                    else if (cls.name.startsWith("${PegasusLoadMoreShape.PEGASUS_FRAGMENT}\$")) checkContCtor(ctor)?.let { outcome.classes += it }
                }
                return
            }
            val ctor = RuntimeMemberBinder.bindConstructor(loader, generation, data).constructor ?: run { outcome.bindFailures++; return }
            checkContCtor(ctor)?.let { outcome.classes += it }
        }

        private fun collectCommentReplyButton(data: NativeEngine.MethodCandidate, outcome: Outcome) {
            val anchor = backend.bindMethodDescriptor(data.owner, data.name, data.prototype) ?: return
            if (Modifier.isStatic(anchor.modifiers) || anchor.returnType != Void.TYPE || anchor.parameterCount != 5 ||
                anchor.parameterTypes[3] != List::class.java || anchor.parameterTypes[4] != Int::class.javaPrimitiveType) return
            val holders = linkedMapOf("${data.owner}|${data.name}|${data.prototype}" to data)
            for (peer in backend.peersByNameAndProto(data.name, data.prototype)) holders["${peer.owner}|${peer.name}|${peer.prototype}"] = peer
            for (holder in holders.values) {
                for (row in invokesBounded(holder)) {
                    if (!isRegularMethod(row.name) || !CommentReplyButtonAdapter.allowedOwnerName(row.owner.descriptorToClassName())) continue
                    resolveInvoke(row)?.takeIf(::isCommentReplyButtonTarget)?.let { outcome.methods += it }
                }
            }
        }

        fun isCommentReplyButtonTarget(target: Method) = !target.isBridge && !target.isSynthetic &&
            target.returnType == Void.TYPE && target.parameterCount in 2..5 && target.parameterTypes[0].name == CommentReplyButtonAdapter.COMMENT_ITEM

        private fun collectClassic(query: DexAssistQuery, data: NativeEngine.MethodCandidate, outcome: Outcome) {
            val family = if (query == DexAssistQuery.COMMENT_CLASSIC_NATIVE)
                CommentClassicStyleLocator.Family.NATIVE else CommentClassicStyleLocator.Family.KOTLIN
            for (callee in invokes(data)) {
                val method = resolveInvoke(callee)?.takeIf { CommentClassicStyleLocator.verified(it, family) } ?: continue
                outcome.methods += method
                if (family == CommentClassicStyleLocator.Family.KOTLIN && method.parameterCount == 6) {
                    val wrapper = backend.declarationCandidate(callee.owner, callee.name, callee.prototype) ?: throw Rejected(Reason.QUERY_FAILED)
                    invokes(wrapper).filter { it.owner == callee.owner }.mapNotNull(::resolveInvoke)
                        .filter { CommentClassicStyleLocator.isDefaultDelegate(method, it) }.forEach { outcome.methods += it }
                }
            }
        }

        private fun collectStoryMatch(data: NativeEngine.MethodCandidate, match: Method, outcome: Outcome): Boolean {
            if (!StoryQualityLocator.matchAbi(match)) return false
            val preference = StoryQualityLocator.direct(loader)?.preferenceClassName ?: return false
            val policies = invokes(data).mapNotNull { call ->
                resolveInvoke(call)?.takeIf { StoryQualityLocator.policyAbi(it, preference) }?.let { call to it }
            }.distinctBy { (_, m) -> m }
            val owner = policies.map { (_, m) -> m.declaringClass }.distinct().singleOrNull() ?: return false
            if (StoryQualityLocator.flattenedQualityOwner(owner.name)) {
                val (call, policy) = policies.singleOrNull() ?: return false
                val declaration = backend.declarationCandidate(call.owner, call.name, call.prototype) ?: return false
                if (invokes(declaration).none { it.readsDefaultQuality() }) return false
                val resBinding = backend.storyResourceMember(call.owner) ?: return false
                val resCalls = invokes(resBinding.candidate)
                if (resCalls.none { it.readsDefaultQuality() } ||
                    resCalls.none { it.owner == call.owner && it.name == call.name && it.prototype == call.prototype }) return false
                val resource = resBinding.method?.takeIf {
                    it.declaringClass === owner && it.makeAccessible() && StoryQualityLocator.resourceAbi(it)
                } ?: return false
                outcome.methods += policy; outcome.methods += resource
            }
            outcome.relate(match, owner); return true
        }

        private fun collectStoryDefault(data: NativeEngine.MethodCandidate, outcome: Outcome) {
            collectStoryDefaultForDescriptor(data.owner, data.name, data.prototype, outcome)
        }

        fun collectStoryDefaultForDescriptor(ownerDesc: String, targetName: String, targetPrototype: String, outcome: Outcome) {
            fun MethodCallsResult.Row.matchesTarget() = owner == ownerDesc && name == targetName && prototype == targetPrototype
            val members = members(ownerDesc)
            val policy = members.mapNotNull { b ->
                b.method?.takeIf { it.makeAccessible() && StoryQualityLocator.policyAbi(it, it.returnType.name) && invokes(b.candidate).any { r -> r.matchesTarget() } }
            }.distinct().singleOrNull() ?: return
            outcome.methods += policy

            val resourceOwner = "L${StoryQualityLocator.MEDIA_RESOURCE.replace('.', '/')};"
            members.mapNotNull { b ->
                val candidate = b.method?.takeIf { it.makeAccessible() && StoryQualityLocator.resourceAbi(it) } ?: return@mapNotNull null
                val calls = invokes(b.candidate)
                if (calls.none { it.owner == resourceOwner && it.name == "findMaxAvailableQuality" } ||
                    calls.none { it.owner == resourceOwner && it.name == "setResolvedIndex" }) return@mapNotNull null
                val readsInt = calls.any { inv ->
                    inv.matchesTarget() || (inv.owner == ownerDesc && members.any { r ->
                        inv.references(r.candidate) && r.method?.let(StoryQualityLocator::integerAbi) == true && invokes(r.candidate).any { it.matchesTarget() }
                    })
                }
                candidate.takeIf { readsInt }
            }.distinct().singleOrNull()?.let { outcome.methods += it }
        }

        fun relateSpeedOptionModels(method: Method, initInvokes: List<Pair<String, String>>, outcome: Outcome) {
            val prefix = "L${PlayerSpeedLocator.SPEED_UTILS_PKG.trimEnd('.').replace('.', '/')}/"
            val flattened = PlayerSpeedMenuAdapter.flattenedOwner(method.declaringClass.name)
            initInvokes.asSequence()
                .filter { (o, p) -> if (flattened) p == "(FZ)V" && PlayerSpeedMenuAdapter.flattenedOwner(o.descriptorInner()) else o.startsWith(prefix) }
                .mapNotNull { (o, p) -> bindCtor(o, p)?.declaringClass }.distinct()
                .filter { PlayerSpeedLocator.verifyOptionModel(it) != null }.forEach { outcome.relate(method, it) }
        }

        fun relateSponsorSeekClasses(method: Method, initInvokes: List<Pair<String, String>>, outcome: Outcome) {
            initInvokes.asSequence()
                .filter { (o, _) -> o.startsWith("Lcom/bilibili/ship/theseus/") || PlayerSpeedMenuAdapter.flattenedOwner(o.descriptorInner()) }
                .mapNotNull { (o, p) -> bindCtor(o, p) }.filter { it.parameterCount in 2..5 }
                .forEach { outcome.relate(method, it.declaringClass) }
        }

        fun relateHomeTabDescriptors(method: Method, castDescriptors: Set<String>, fieldDescriptors: Set<String>, outcome: Outcome) {
            fun addVerified(descs: Set<String>) = descs.count { d ->
                isUserDescriptor(d) && bindOwner(d)?.takeIf { HomeTabResourceAdapter.verifiedResourceClass(it) != null }
                    ?.also { outcome.relate(method, it) } != null
            }
            if (addVerified(castDescriptors) == 0) addVerified(fieldDescriptors)
        }
    }

    private class Archive(
        private val snapshot: NativeEngine.SourceSetSnapshot, private val loader: ClassLoader, private val generation: Any = Any()
    ) : FactBackend {
        private val snapshotInfo = snapshot.info()
        private val snapshotId = snapshotInfo.snapshotId
        private val snapshotSlots = (0 until snapshotInfo.inputCount()).map { snapshotInfo.input(it).slot }
        private val calls = mutableMapOf<Pair<Int, Long>, List<MethodCallsResult.Row>>()
        private val methodFacts = mutableMapOf<Triple<Int, Long, Int>, MethodFactsResult>()
        private val ownerMembers = mutableMapOf<String, List<BoundCandidate>>()
        private val graphCache = mutableMapOf<String, AdvancedResult>()
        private val entityCache = mutableMapOf<String, NativeEngine.EntityResult>()
        private val methodTypeCache = mutableMapOf<String, MethodTypeResult>()
        private val methodUsesCache = mutableMapOf<String, NativeEngine.EntityResult>()
        private val collector = CandidateCollector(this, loader, generation)

        fun collect(rules: List<Rule>, outcomes: Map<DexAssistQuery, Outcome>) {
            val scanned = linkedMapOf<DexAssistQuery, MutableList<NativeEngine.QueryResult>>()
            for (batch in rules.chunked(MAX_BATCH_RULES)) {
                val active = batch.filter { outcomes.getValue(it.query).failure == null }
                if (active.isEmpty()) continue
                executeBatchBisect(
                    snapshot, active.map(Rule::bytes),
                    onResult = { i, res -> scanned.getOrPut(active[i].query) { mutableListOf() } += res },
                    onSingleFailure = { i -> outcomes.getValue(active[i].query).let { if (it.failure == null) it.failure = Reason.QUERY_FAILED } }
                )
            }
            val accepted = scanned.filter { (query, rows) ->
                val o = outcomes.getValue(query)
                if (o.failure != null) return@filter false
                o.failure = rows.firstNotNullOfOrNull { queryResultFailure(it, snapshotId) }
                if (o.failure == null) {
                    val unique = rows.asSequence().flatMap { r -> (0 until r.candidateCount()).asSequence().map { r.candidate(it) } }
                        .map { it.sourceIndex to it.methodIndex }.distinct().count()
                    if (unique + o.methods.size > MAX_MATCHES) o.failure = Reason.TOO_MANY_MATCHES
                }
                o.failure == null
            }
            collectAcceptedResults(accepted, bindMethodQueries(accepted, loader), collector, outcomes)
        }

        override fun invokes(data: NativeEngine.MethodCandidate): List<MethodCallsResult.Row> =
            calls.getOrPut(data.sourceIndex to data.methodIndex) {
                val inspected = queryCallsSnapshot(data, MAX_INVOKES)
                if (inspected.rowCount() > MAX_INVOKES) throw Rejected(Reason.TOO_MANY_MATCHES)
                filterMethodCalls(inspected)
            }

        override fun invokesBounded(data: NativeEngine.MethodCandidate): List<MethodCallsResult.Row> =
            calls.getOrPut(data.sourceIndex to data.methodIndex) {
                val inspected = queryCallsSnapshot(data, MAX_EDGE_INVOKES)
                if (inspected.rowCount() > MAX_EDGE_INVOKES) throw Rejected(Reason.TOO_MANY_MATCHES)
                filterMethodCalls(inspected)
            }

        private fun queryCallsSnapshot(data: NativeEngine.MethodCandidate, limit: Int): MethodCallsResult =
            snapshot.inspectMethodCalls(data.sourceIndex, data.methodIndex, limit + 1, MAX_QUERY_WORK, 0).also {
                if (it.snapshotId != snapshotId || it.callerOwner != data.owner || it.callerName != data.name || it.callerPrototype != data.prototype) {
                    throw Rejected(Reason.QUERY_FAILED)
                }
            }

        private fun queryVerified(rule: ByteArray): NativeEngine.QueryResult =
            snapshot.queryMethods(rule).also { queryResultFailure(it, snapshotId)?.let { r -> throw Rejected(r) } }

        override fun declarationCandidate(owner: String, name: String, prototype: String): NativeEngine.MethodCandidate? =
            queryVerified(DexMeguvizQueries.declaration(owner, name, prototype)).let { if (it.candidateCount() == 1) it.candidate(0) else null }

        override fun peersByNameAndProto(name: String, prototype: String): List<NativeEngine.MethodCandidate> {
            val peers = snapshot.queryMethods(DexMeguvizQueries.methodByNameAndPrototype(name, prototype))
            if (queryResultFailure(peers, snapshotId) != null || peers.candidateCount() > 16) return emptyList()
            return (0 until peers.candidateCount()).map(peers::candidate)
        }

        override fun members(owner: String): List<BoundCandidate> = ownerMembers.getOrPut(owner) {
            if (!hasStoryPolicyAbi(bindOwner(owner))) return@getOrPut emptyList()
            DexRefHookBridge.bind(queryVerified(DexMeguvizQueries.ownerMembers(owner)), loader, MAX_MATCHES).candidates()
                .map { BoundCandidate(it.candidate(), it.method()) }
        }

        override fun storyResourceMember(owner: String): BoundCandidate? {
            val res = queryVerified(DexMeguvizQueries.storyResourceForOwner(owner))
            if (res.candidateCount() != 1) return null
            return DexRefHookBridge.bind(res, loader, MAX_MATCHES).candidates().singleOrNull()?.let { BoundCandidate(it.candidate(), it.method()) }
        }

        override fun homeTabFacts(data: NativeEngine.MethodCandidate) =
            inspectFacts(data.sourceIndex, data.methodIndex, homeTabFactCategories)?.let(::extractHomeTabFactSets)

        override fun ownerHasAdDomainCall(data: NativeEngine.MethodCandidate): Boolean =
            ownerHasAdDomainCallByDescriptor(data.owner)

        private fun ownerHasAdDomainCallByDescriptor(ownerDescriptor: String): Boolean {
            val membersRes = snapshot.queryMethods(DexMeguvizQueries.ownerMembers(ownerDescriptor))
            if (queryResultFailure(membersRes, snapshotId) != null) return false
            for (mIdx in 0 until membersRes.candidateCount()) {
                val rows = runCatching { filterMethodCalls(queryCallsSnapshot(membersRes.candidate(mIdx), MAX_INVOKES)) }.getOrNull().orEmpty()
                if (rows.any { HostPerfOptimizationAdapter.isAdDomainDescriptor(it.owner) }) return true
            }
            return false
        }

        override fun bindMethodDescriptor(owner: String, name: String, prototype: String) = bindMethodShared(loader, generation, owner, name, prototype)
        override fun bindOwner(descriptor: String) = bindOwnerShared(loader, generation, descriptor)

        fun collectGraphPlans(plansByQuery: Map<DexAssistQuery, List<DexGraphPlan>>, outcomes: Map<DexAssistQuery, Outcome>) {
            for ((query, plans) in plansByQuery) {
                val o = outcomes.getValue(query)
                for (plan in plans) {
                    if (o.failure != null || (plan.fallbackOnly && o.hasCandidates())) continue
                    try { executeGraphPlan(plan, o); o.ensureWithinCap() }
                    catch (r: Rejected) { val (f, gf) = applyGraphRejection(o.failure, o.graphFailure, r.reason); o.failure = f; o.graphFailure = gf }
                    catch (_: Exception) { if (o.graphFailure == null) o.graphFailure = Reason.QUERY_FAILED }
                    catch (_: LinkageError) { if (o.graphFailure == null) o.graphFailure = Reason.QUERY_FAILED }
                }
            }
        }

        private inline fun forEachGraphOwner(result: AdvancedResult, outcome: Outcome, countBindFailure: Boolean = true, action: (Class<*>) -> Unit) {
            for (i in 0 until result.rowCount()) {
                val e = result.row(i).entity
                val desc = e.typeDescriptor?.takeIf(String::isNotBlank) ?: e.owner
                val cls = bindOwner(desc)
                if (cls != null) action(cls) else if (countBindFailure) outcome.bindFailures++
            }
        }

        private fun executeGraphPlan(plan: DexGraphPlan, outcome: Outcome) = when (plan) {
            is DexGraphPlan.Entity -> executeEntityPlan(plan, outcome)
            is DexGraphPlan.MethodUses -> executeMethodUsesPlan(plan, outcome)
            is DexGraphPlan.MethodType -> {
                val result = methodTypeCache.getOrPut(plan.toQueryIrJson()) { MethodTypeExecution.execute(snapshot, plan.query) }
                failureForMethodTypeResult(result)?.let { throw Rejected(it) }
                for (i in 0 until result.rowCount()) {
                    val r = result.row(i)
                    bindMethodDescriptor(r.owner, r.name, r.prototype)?.let { outcome.methods += it } ?: outcome.bindFailures++
                }
            }
            is DexGraphPlan.Graph -> executeAdvancedGraphPlan(plan, outcome)
        }

        private inline fun forEachEntity(result: NativeEngine.EntityResult, action: (NativeEngine.EntityCandidate) -> Unit) {
            failureForEntityResult(result)?.let { throw Rejected(it) }
            for (i in 0 until result.candidateCount()) action(result.candidate(i))
        }

        private fun bindEntityMethod(c: NativeEngine.EntityCandidate, outcome: Outcome): Method? =
            bindMethodDescriptor(c.owner, c.name, c.prototype) ?: run { outcome.bindFailures++; null }

        private fun executeEntityPlan(plan: DexGraphPlan.Entity, outcome: Outcome) =
            forEachEntity(entityCache.getOrPut(plan.toQueryIrJson()) { QueryExecution.execute(snapshot, plan.query) }) { c ->
                when (plan.tag) {
                    DexMeguvizGraphPlans.TAG_HOME_EARLY_LOAD ->
                        RuntimeMemberBinder.bindClass(loader, generation, c).declaringClass?.let { outcome.classes += it } ?: outcome.bindFailures++
                    DexMeguvizGraphPlans.TAG_THESEUS2_LONG_PRESS_LAUNCH,
                    DexMeguvizGraphPlans.TAG_FOLLOW_UP_RECOMMEND_THESEUS2,
                    DexMeguvizGraphPlans.TAG_FOLLOW_UP_RECOMMEND_THESEUS ->
                        RuntimeMemberBinder.bindConstructorDescriptor(loader, generation, c.owner, c.prototype).constructor?.declaringClass
                            ?.let { outcome.classes += it } ?: outcome.bindFailures++
                    else -> {
                        val method = bindEntityMethod(c, outcome) ?: return@forEachEntity
                        if (plan.tag == DexMeguvizGraphPlans.TAG_LEGACY_STORY_DANMAKU_BIND &&
                            !isLegacyStoryDanmakuBindCandidate(method, c.sourceIndex, c.referenceIndex)) return@forEachEntity
                        outcome.methods += method
                        if (plan.tag == DexMeguvizGraphPlans.TAG_HOME_TAB_RESOURCE && HomeTabResourceAdapter.verifiedBuildMethod(method)) {
                            relateHomeTabResourceTypes(method, c.sourceIndex, c.referenceIndex, outcome)
                        }
                    }
                }
            }

        private fun executeMethodUsesPlan(plan: DexGraphPlan.MethodUses, outcome: Outcome) =
            forEachEntity(methodUsesCache.getOrPut(plan.toQueryIrJson()) { TypedReflectionMethodUsesExecution.execute(snapshot, plan.query) }) { c ->
                val method = bindEntityMethod(c, outcome) ?: return@forEachEntity
                when (plan.tag) {
                    DexMeguvizGraphPlans.TAG_SPONSOR_RUN_PLAYABLE -> {
                        outcome.methods += method; collector.relateSponsorSeekClasses(method, factInitInvokes(c.sourceIndex, c.referenceIndex), outcome)
                    }
                    DexMeguvizGraphPlans.TAG_SPEED_FACTORY_4PARAM -> if (PlayerSpeedMenuAdapter.factoryAbi(method)) {
                        outcome.methods += method; collector.relateSpeedOptionModels(method, factInitInvokes(c.sourceIndex, c.referenceIndex), outcome)
                    }
                    DexMeguvizGraphPlans.TAG_STORY_QUALITY_DEFAULT -> {
                        outcome.methods += method
                        if (StoryQualityLocator.integerAbi(method)) collector.collectStoryDefaultForDescriptor(c.owner, c.name, c.prototype, outcome)
                    }
                    DexMeguvizGraphPlans.TAG_HOME_TAB_RESOURCE_MODEL ->
                        if (HomeTabResourceAdapter.verifiedResourceClass(method.declaringClass) != null) outcome.classes += method.declaringClass
                    DexMeguvizGraphPlans.TAG_PAUSED_AD_COUNTDOWN_USES ->
                        KavaMemberLookup.classOrNull(loader, PausedAdDexAdapter.PAUSED_SERVICE)
                            ?.let { PauseCountdownAdapter.resolve(loader, method.declaringClass, it)?.entry }?.let { outcome.methods += it }
                    else -> outcome.methods += method
                }
            }

        private fun executeAdvancedGraphPlan(plan: DexGraphPlan.Graph, outcome: Outcome) {
            val result = graphCache.getOrPut(plan.toQueryIrJson()) {
                AdvancedExecution.execute(snapshot, DexMeguvizGraphPlans.scopedAdvancedGraphQuery(plan.query, snapshotSlots))
            }
            failureForAdvancedResult(result)?.let { throw Rejected(it) }
            chromeFallbackFamilies[plan.tag]?.let { family ->
                forEachGraphOwner(result, outcome) { cls ->
                    KavaMemberLookup.declaredMethods(cls, makeAccessible = true) { HomeChromeComposeLocator.verified(loader, family, it) }
                        .forEach { outcome.methods += it }
                }
                return
            }
            when (plan.tag) {
                DexMeguvizGraphPlans.TAG_SPONSOR_CONTAINER_SCOPE ->
                    forEachGraphOwner(result, outcome) { if (collector.isSponsorContainerScope(it)) outcome.classes += it }
                DexMeguvizGraphPlans.TAG_SPONSOR_PLAYER_WRAPPER -> for (i in 0 until result.rowCount()) {
                    val e = result.row(i).entity
                    val m = bindMethodDescriptor(e.owner, e.name, e.prototype) ?: run { outcome.bindFailures++; continue }
                    if (!collector.declaresFields(m.declaringClass, SponsorPlayerAccess.CORE_CLASS, "kotlinx.coroutines.CoroutineScope")) continue
                    outcome.methods += m; collector.relateSponsorSeekClasses(m, factInitInvokes(e.sourceIndex, e.referenceIndex), outcome)
                }
                DexMeguvizGraphPlans.TAG_PEGASUS_DIVIDER -> {
                    val recycler = KavaMemberLookup.classOrNull(loader, "androidx.recyclerview.widget.RecyclerView") ?: return
                    val state = KavaMemberLookup.classOrNull(loader, "androidx.recyclerview.widget.RecyclerView\$State") ?: return
                    forEachGraphOwner(result, outcome, countBindFailure = false) { if (collector.isItemDecoration(it)) collector.addPegasusDividerMethods(it, recycler, state, outcome) }
                }
                DexMeguvizGraphPlans.TAG_COMMENT_REPLY_BINDING -> {
                    val verifiedBindings = linkedSetOf<String>()
                    forEachGraphOwner(result, outcome, countBindFailure = false) { if (CommentReplyButtonAdapter.bindingShape(it) != null) verifiedBindings += "L${it.name.replace('.', '/')};" }
                    for (desc in verifiedBindings) collectEntityMethods(DexMeguvizGraphPlans.commentReplyMethodsForBinding(desc), outcome) { m ->
                        collector.isCommentReplyButtonTarget(m) && CommentReplyButtonAdapter.allowedOwnerName(m.declaringClass.name)
                    }
                }
                DexMeguvizGraphPlans.TAG_PAUSED_AD_COUNTDOWN -> {
                    val svc = KavaMemberLookup.classOrNull(loader, PausedAdDexAdapter.PAUSED_SERVICE) ?: return
                    forEachGraphOwner(result, outcome) { PauseCountdownAdapter.resolve(loader, it, svc)?.entry?.let { e -> outcome.methods += e } }
                }
                DexMeguvizGraphPlans.TAG_BRAND_SPLASH_KNTR_EXIT_CURRENT, DexMeguvizGraphPlans.TAG_AI_PLAYLIST_DIRECTOR,
                DexMeguvizGraphPlans.TAG_THESEUS2_LONG_PRESS_PORT -> forEachGraphOwner(result, outcome) { outcome.classes += it }
                DexMeguvizGraphPlans.TAG_HOST_PERF_AD_UI_EVENT_QUEUE -> forEachGraphOwner(result, outcome) { cls ->
                    if (!ownerHasAdDomainCallByDescriptor(dexType(cls.name))) return@forEachGraphOwner
                    if (!HostPerfOptimizationAdapter.verify(loader, HostPerfOptimizationAdapter.Family.AD_UI_EVENT_QUEUE, cls)) return@forEachGraphOwner
                    val enqueue = HostPerfOptimizationAdapter.findAdUiQueueEnqueueMethod(loader, cls) ?: return@forEachGraphOwner
                    val adExec = KavaMemberLookup.classOrNull(loader, HostPerfOptimizationAdapter.AD_EXECUTOR) ?: return@forEachGraphOwner
                    outcome.classes += cls
                    outcome.methods += enqueue
                    outcome.relate(enqueue, adExec)
                }
                DexMeguvizGraphPlans.TAG_BRAND_SPLASH_KNTR_DRAW_FALLBACK -> forEachGraphOwner(result, outcome) { cls ->
                    if (BrandSplashKntrAdapter.verified(loader, cls)) KavaMemberLookup.declaredMethods(cls, makeAccessible = true) {
                        !Modifier.isStatic(it.modifiers) && !Modifier.isAbstract(it.modifiers) && it.name == "invoke" && it.parameterCount == 3
                    }.forEach { outcome.methods += it }
                }
                DexMeguvizGraphPlans.TAG_KMP_GRPC_WIRE_ENGINE -> {
                    val handlers = (0 until result.rowCount()).mapNotNullTo(linkedSetOf()) { i ->
                        val e = result.row(i).entity; (e.typeDescriptor?.takeIf(String::isNotBlank) ?: e.owner).takeIf(::isUserDescriptor)
                    }
                    for (desc in handlers) collectEntityMethods(DexMeguvizGraphPlans.kmpGrpcWireMethodsForHandler(desc), outcome) { KmpGrpcWireAdapter.inspectEntry(it) != null }
                }
            }
        }

        private fun collectEntityMethods(query: EntityQuery, outcome: Outcome, accept: (Method) -> Boolean) =
            forEachEntity(QueryExecution.execute(snapshot, query)) { mc -> bindEntityMethod(mc, outcome)?.takeIf(accept)?.let { outcome.methods += it } }

        private fun failureForEntityResult(r: NativeEngine.EntityResult) =
            DexGraphResultPolicy.failureForEntity(snapshotId, r.snapshotId, r.executionStatus, r.reason, r.unknownRows, r.visitedRows, r.totalRows, r.candidateCount())
        private fun failureForAdvancedResult(r: AdvancedResult) =
            DexGraphResultPolicy.failureForGraph(snapshotId, r.snapshotId, r.executionStatus, r.reason, r.unknownRows, r.rowCount())
        private fun failureForMethodTypeResult(r: MethodTypeResult) =
            DexGraphResultPolicy.failureForMethodType(snapshotId, r.snapshotId, r.executionStatus, r.reason, r.unknownRows, r.visitedMethods, r.totalMethods, r.rowCount())

        private fun inspectFacts(sourceIndex: Int, methodRef: Long, categories: Set<MethodFactsResult.Category>): MethodFactsResult? {
            if (methodRef < 0L) return null
            val request = MethodFactsRequest(categories, MAX_EDGE_INVOKES + 1, MAX_QUERY_WORK, 0L)
            return methodFacts.getOrPut(Triple(sourceIndex, methodRef, categories.fold(0) { acc, c -> acc or c.mask })) {
                MethodFactsExecution.inspect(snapshot, sourceIndex, methodRef, request).also {
                    if (it.snapshotId != snapshotId || it.methodRef != methodRef) throw Rejected(Reason.QUERY_FAILED)
                }
            }
        }

        private fun factInitInvokes(sourceIndex: Int, methodRef: Long): List<Pair<String, String>> {
            val r = inspectFacts(sourceIndex, methodRef, setOf(MethodFactsResult.Category.INVOKES)) ?: return emptyList()
            if (r.availability(MethodFactsResult.Category.INVOKES) != MethodFactsResult.Availability.CHECKED) return emptyList()
            if (r.invokeCount() > MAX_EDGE_INVOKES) throw Rejected(Reason.TOO_MANY_MATCHES)
            return (0 until r.invokeCount()).map(r::invoke).filter { it.targetDomain == METHOD_REFERENCE && it.name == "<init>" }.map { it.owner to it.prototype }
        }

        private fun relateHomeTabResourceTypes(method: Method, sourceIndex: Int, methodRef: Long, outcome: Outcome) {
            inspectFacts(sourceIndex, methodRef, homeTabFactCategories)?.let {
                val (casts, fields) = extractHomeTabFactSets(it); collector.relateHomeTabDescriptors(method, casts, fields, outcome)
            }
        }

        private fun isLegacyStoryDanmakuBindCandidate(method: Method, sourceIndex: Int, methodRef: Long): Boolean {
            val player = LegacyStoryDanmakuAccess.resolvePlayerType(method.declaringClass, ImageView::class.java) ?: return false
            if (!LegacyStoryDanmakuAccess.matchesBindCandidate(method, player)) return false
            val facts = inspectFacts(sourceIndex, methodRef, setOf(MethodFactsResult.Category.FIELDS, MethodFactsResult.Category.INVOKES)) ?: return false
            return (facts.availability(MethodFactsResult.Category.FIELDS) == MethodFactsResult.Availability.CHECKED &&
                (0 until facts.fieldCount()).any { facts.field(it).name == "mDanmakuToggle" }) ||
                (facts.availability(MethodFactsResult.Category.INVOKES) == MethodFactsResult.Availability.CHECKED &&
                    (0 until facts.invokeCount()).any { facts.invoke(it).name.let { n -> n == "getMDanmakuToggle" || n == "setMDanmakuToggle" } })
        }
    }

    /** 单趟解析经过校验的插件 [DexQuerySpec]，强制唯一命中语义。 */
    @JvmOverloads
    fun resolvePluginDexQueries(
        apkPaths: List<File>, queries: List<DexQuerySpec>,
        classLoader: ClassLoader = DexMeguvizAssistEngine::class.java.classLoader ?: ClassLoader.getSystemClassLoader()
    ): Map<String, Method?> {
        if (queries.isEmpty()) return emptyMap()
        val results = LinkedHashMap<String, Method?>(queries.size)
        val validSpecs = ArrayList<DexQuerySpec>(queries.size.coerceAtMost(DexQuerySpec.MAX_TOTAL_PLUGIN_QUERIES))
        val seenIds = HashSet<String>()
        for (spec in queries) {
            if (spec.queryId.isBlank() || !seenIds.add(spec.queryId)) continue
            results[spec.queryId] = null
            if (validSpecs.size < DexQuerySpec.MAX_TOTAL_PLUGIN_QUERIES && spec.validate().isEmpty() && spec.uniqueOnly) validSpecs += spec
        }
        val resolvedPaths = apkPaths.asSequence().filter { it.isFile && it.canRead() }.map(File::getAbsolutePath).distinct().take(MAX_CODE_ARCHIVES).toList()
        if (validSpecs.isEmpty() || resolvedPaths.isEmpty() || !ensureNativeLoaded()) return results
        val ruleEntries = validSpecs.flatMap { spec -> buildPluginDexQueryPayloads(spec).map { spec to it } }
        if (ruleEntries.isEmpty()) return results

        val uniqueCandidates = LinkedHashMap<String, MutableMap<Pair<Int, Long>, NativeEngine.MethodCandidate>>()
        val ambiguous = HashSet<String>()
        val completed = runCatching {
            withArchiveSnapshot(resolvedPaths) { snapshot ->
                val snapshotId = snapshot.info().snapshotId
                for (chunk in ruleEntries.chunked(MAX_BATCH_RULES)) {
                    val batchResults = arrayOfNulls<NativeEngine.QueryResult>(chunk.size)
                    executeBatchBisect(snapshot, chunk.map { it.second }, { i, r -> batchResults[i] = r }, {})
                    for (i in chunk.indices) {
                        val qid = chunk[i].first.queryId
                        if (qid in ambiguous) continue
                        val qr = batchResults[i]
                        if (qr == null || queryResultFailure(qr, snapshotId) != null || qr.candidateCount() > 1) { ambiguous += qid; continue }
                        if (qr.candidateCount() == 1) {
                            val c = qr.candidate(0)
                            val bucket = uniqueCandidates.getOrPut(qid) { linkedMapOf() }
                            bucket[c.sourceIndex to c.methodIndex] = c
                            if (bucket.size > 1) ambiguous += qid
                        }
                    }
                }
            }
            true
        }.getOrDefault(false)
        if (!completed) return results

        val generation = Any()
        for ((qid, bucket) in uniqueCandidates) {
            if (qid in ambiguous || bucket.size != 1) continue
            val c = bucket.values.single()
            if (!isRegularMethod(c.name)) continue
            val bound = runCatching { RuntimeMethodBinder.bind(classLoader, generation, c) }.getOrNull() ?: continue
            if (bound.status == RuntimeMethodBinder.Status.BOUND) results[qid] = bound.method?.takeIf { it.makeAccessible() }
        }
        return results
    }

    private fun buildPluginDexQueryPayloads(spec: DexQuerySpec): List<ByteArray> {
        val packages = spec.withinPackages.mapNotNull { it.trim().trimEnd('.').takeIf(String::isNotEmpty)?.let { p -> "L${p.replace('.', '/')}/" } }.distinct()
        return packages.ifEmpty { listOf<String?>(null) }.map { pkgPrefix ->
            val where = JSONObject()
            pkgPrefix?.let { where.put("owner", JSONObject().put("op", "prefix").put("value", it)) }
            spec.methodName?.takeIf(String::isNotBlank)?.let { where.put("name", it) }
            spec.returnType?.takeIf(String::isNotBlank)?.let { where.put("return_type", dexType(it)) }
            spec.parameterTypes?.let { where.put("parameters", JSONArray(it.map(::dexType))) }
            spec.requiredStrings.filter(String::isNotEmpty).takeIf { it.isNotEmpty() }?.let { where.put("using_strings", JSONObject().put("all", JSONArray(it))) }
            val invokesArr = JSONArray().apply { spec.invokedMethods.mapNotNull(::parsePluginInvokeSpec).forEach(::put) }
            if (invokesArr.length() > 0) where.put("invokes", JSONObject().put("all", invokesArr))
            JSONObject().put("schema_version", 1).put("relation", "method_defs").put("where", where)
                .put("intent", "enumerate").put("max_results", 2).toString().toByteArray(Charsets.UTF_8)
        }
    }

    private fun parsePluginInvokeSpec(raw: String): JSONObject? {
        val trimmed = raw.trim().ifEmpty { return null }
        val arrowIdx = trimmed.indexOf("->"); val hashIdx = trimmed.indexOf('#')
        val (ownerPart, memberPart) = when {
            arrowIdx >= 0 -> trimmed.substring(0, arrowIdx).trim().ifEmpty { null } to trimmed.substring(arrowIdx + 2).trim()
            hashIdx >= 0 -> trimmed.substring(0, hashIdx).trim().ifEmpty { null } to trimmed.substring(hashIdx + 1).trim()
            else -> null to trimmed
        }
        val obj = JSONObject()
        ownerPart?.let { obj.put("owner", dexType(it)) }
        val parenIdx = memberPart.indexOf('(')
        if (parenIdx >= 0) {
            memberPart.substring(0, parenIdx).trim().takeIf(String::isNotEmpty)?.let { obj.put("name", it) }
            val closeIdx = memberPart.indexOf(')', parenIdx + 1)
            if (closeIdx > parenIdx) memberPart.substring(closeIdx + 1).trim().takeIf(String::isNotEmpty)?.let { obj.put("return_type", dexType(it)) }
        } else if (memberPart.isNotEmpty()) obj.put("name", memberPart)
        return obj.takeIf { it.length() > 0 }
    }

    internal fun applyGraphRejection(currentFailure: Reason?, currentGraphFailure: Reason?, rejectedReason: Reason): Pair<Reason?, Reason?> =
        if (rejectedReason == Reason.TOO_MANY_MATCHES) Reason.TOO_MANY_MATCHES to currentGraphFailure
        else currentFailure to (currentGraphFailure ?: rejectedReason)

    internal fun selectTier2Plans(plans: List<DexGraphPlan>, tier1Failure: Reason?, hasCandidates: Boolean, isCrossDex: Boolean): List<DexGraphPlan> = when {
        tier1Failure == Reason.TOO_MANY_MATCHES -> plans.filter { it.fallbackOnly }
        tier1Failure != null -> emptyList()
        isCrossDex || plans.any { !it.fallbackOnly || !hasCandidates } -> plans
        else -> emptyList()
    }

    internal fun resolveTooManyMatchesFallbackFailure(hasCandidates: Boolean, currentFailure: Reason?, currentGraphFailure: Reason?): Reason? =
        if (!hasCandidates && currentFailure == null && currentGraphFailure == null) Reason.TOO_MANY_MATCHES else currentFailure

    internal fun resolveDeferredTier2Failure(
        hasGraphPlans: Boolean, isCrossDex: Boolean, hasCandidates: Boolean, currentFailure: Reason?,
        hasFallbackGraphPlans: Boolean = false
    ): Reason? = when {
        currentFailure == Reason.TOO_MANY_MATCHES && hasFallbackGraphPlans -> Reason.QUERY_FAILED
        currentFailure != null || hasCandidates -> currentFailure
        hasGraphPlans || isCrossDex -> Reason.QUERY_FAILED
        else -> null
    }

    private fun restoreUnrescuedTooManyMatches(queries: Set<DexAssistQuery>, outcomes: Map<DexAssistQuery, Outcome>) {
        for (q in queries) outcomes.getValue(q).let { it.failure = resolveTooManyMatchesFallbackFailure(it.hasCandidates(), it.failure, it.graphFailure) }
    }

    private fun markDeferredTier2AsRetryable(
        queries: Set<DexAssistQuery>, hasGraphPlans: (DexAssistQuery) -> Boolean,
        hasFallbackGraphPlans: (DexAssistQuery) -> Boolean,
        crossDexQueries: Set<DexAssistQuery>, outcomes: Map<DexAssistQuery, Outcome>
    ) {
        for (q in queries) outcomes.getValue(q).let { o ->
            o.failure = resolveDeferredTier2Failure(
                hasGraphPlans(q),
                q in crossDexQueries,
                o.hasCandidates(),
                o.failure ?: o.graphFailure,
                hasFallbackGraphPlans(q)
            ) ?: o.failure
        }
    }

    private fun ensureNativeLoaded(): Boolean {
        if (nativeState == NativeState.NOT_TRIED) synchronized(this) {
            if (nativeState == NativeState.NOT_TRIED) nativeState = try {
                ModuleNativeLoader.load(NATIVE_LIBRARY_NAME)
                if (NativeEngine.abiVersion() == 1) NativeState.AVAILABLE else NativeState.UNAVAILABLE
            } catch (_: Throwable) { NativeState.UNAVAILABLE }
        }
        return nativeState == NativeState.AVAILABLE
    }
}

// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter

import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.AdaptAssistGate.Attempt
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.StartupTrace
import org.json.JSONObject
import java.util.EnumMap

/** 同步定位最小调度单位：一次定位器调用 = 一个家族；[key] 同时是缓存 JSON 键与 `cov` 覆盖键。 */
internal enum class PointFamily(val key: String) {
    COMMENT_LOW("low"), COMMENT_HIGH("high"), MINE_ENTRY("mine"), PAUSE("pause"), BANNER("banner"),
    HOME_TOP_BAR("home_top"), MINE_VIP("mine_vip"), BLOCK_UPDATE("block_update"), DYNAMIC_TABS("dynamic_tabs"),
    FULL_NUMBERS("full_numbers"), PLAYER_PORTRAIT("player_portrait"), PLAYER_INTERACTIVE_OVERLAYS("player_interactive_overlays"),
    PGC_AUTO_ACTIVITY_POPUP("pgc_auto_activity_popup"), PLAYER_STATUS_BAR("player_status_bar"),
    HOME_RECOMMEND_FEED("home_recommend_feed"), VIDEO_RELATE("video_relate"), HOME_TABS("home_tabs"),
    HOME_COMPONENTS("home_components"), MINE_COMPONENTS("mine_components"), MINE_ACCOUNT_MINE("mine_account_mine"),
    STORY_FEED("story_feed"), BOTTOM_BAR("bottom_bar"), PLAYER_QUALITY("player_quality"), TEENAGERS_MODE("teenagers_mode"),
    COMMENT_PURIFY("comment_purify"), COMMENT_FILTER("comment_filter"), COMMENT_TOPOLOGY("comment_topology"),
    COMMENT_SECTION("comment_section"), SPLASH_ADS("splash_ads");

    companion object {
        private val byKey = entries.associateBy(PointFamily::key)
        fun fromKey(key: String): PointFamily? = byKey[key]
    }
}

/** 由安装链配置快照生成的不可变定位计划（只增不减）。 */
internal class AdaptPlan internal constructor(
    val configRevision: Long,
    val required: Set<PointFamily>,
    val always: Set<PointFamily>,
    private val requesters: Map<PointFamily, List<String>> = emptyMap()
) {
    init { require(always.all { it in required }) { "always 必须是 required 的子集" } }

    fun needs(family: PointFamily): Boolean = family in required
    val pruned: Set<PointFamily> get() = PointFamily.entries.toSet() - required
    fun requestedBy(family: PointFamily): List<String> = requesters[family].orEmpty()

    fun including(extra: Set<PointFamily>): AdaptPlan {
        if (required.containsAll(extra)) return this
        val expanded = AdaptPlanCatalog.closure(required + extra)
        val added = (expanded - required).associateWith { listOf("explicit-flag") }
        return AdaptPlan(configRevision, expanded, always, requesters + added)
    }

    fun includingWithRequesters(extra: Map<PointFamily, List<String>>): AdaptPlan {
        if (extra.isEmpty()) return this
        val expanded = AdaptPlanCatalog.closure(required + extra.keys)
        val merged = expanded.associateWithTo(LinkedHashMap(expanded.size)) { f ->
            (requesters[f].orEmpty() + extra[f].orEmpty()).distinct().ifEmpty { listOf("dependency") }
        }
        return AdaptPlan(configRevision, expanded, always, merged)
    }

    override fun equals(other: Any?): Boolean = other is AdaptPlan && configRevision == other.configRevision && required == other.required && always == other.always
    override fun hashCode(): Int = 31 * (31 * configRevision.hashCode() + required.hashCode()) + always.hashCode()
    override fun toString(): String = "AdaptPlan(rev=$configRevision, required=${required.size}/${PointFamily.entries.size}, always=${always.size})"

    companion object {
        fun full(configRevision: Long = 0L): AdaptPlan = AdaptPlan(
            configRevision, PointFamily.entries.toSet(), AdaptPlanCatalog.alwaysFamilies,
            PointFamily.entries.associateWith { listOf("full-plan") }
        )
    }
}

internal fun interface LocateObserver {
    fun located(family: PointFamily, elapsedNanos: Long, outcome: Attempt)
}

internal class LocateTimings : LocateObserver {
    private val nanos = EnumMap<PointFamily, Long>(PointFamily::class.java)
    private val outcomes = EnumMap<PointFamily, Attempt>(PointFamily::class.java)

    override fun located(family: PointFamily, elapsedNanos: Long, outcome: Attempt) {
        nanos[family] = elapsedNanos; outcomes[family] = outcome
    }

    val familyCount: Int get() = nanos.size
    val totalNanos: Long get() = nanos.values.sum()

    fun summary(top: Int = 3): String {
        val slowest = nanos.entries.sortedByDescending { it.value }.take(top).joinToString(",") { "${it.key.key}=${it.value / 1000}us" }
        return "families=$familyCount/${PointFamily.entries.size} locatorsTotal=${totalNanos / 1000}us slowest=[$slowest]"
    }
}

/** 缓存里每个家族的尝试状态（复用 [Attempt] 语义）；缺键旧缓存读成 null 以触发补扫。 */
class AdaptCoverage internal constructor(source: Map<PointFamily, Attempt>) {
    private val attempts: Map<PointFamily, Attempt> = EnumMap<PointFamily, Attempt>(PointFamily::class.java).also { map ->
        source.forEach { (family, attempt) -> if (attempt != Attempt.NOT_REQUESTED) map[family] = attempt }
    }

    internal fun attempt(family: PointFamily): Attempt = attempts[family] ?: Attempt.NOT_REQUESTED
    internal val attempted: Set<PointFamily> get() = attempts.keys
    internal fun without(families: Set<PointFamily>): AdaptCoverage = if (families.isEmpty()) this else AdaptCoverage(attempts.filterKeys { it !in families })
    fun toJson(): JSONObject = JSONObject().also { j -> attempts.forEach { (f, a) -> j.put(f.key, a.name) } }

    override fun equals(other: Any?): Boolean = other is AdaptCoverage && attempts == other.attempts
    override fun hashCode(): Int = attempts.hashCode()
    override fun toString(): String = attempts.entries.joinToString(prefix = "AdaptCoverage(", postfix = ")") { "${it.key.key}=${it.value}" }

    companion object {
        internal val EMPTY = AdaptCoverage(emptyMap())

        fun fromJson(json: JSONObject): AdaptCoverage = AdaptCoverage(buildMap {
            json.keys().forEach { key ->
                val family = PointFamily.fromKey(key) ?: return@forEach
                val attempt = runCatching { Attempt.valueOf(json.getString(key)) }.getOrNull() ?: return@forEach
                put(family, attempt)
            }
        })

        internal fun merge(live: AdaptCoverage?, cached: AdaptCoverage?): AdaptCoverage? = when {
            live == null -> cached
            cached == null -> live
            else -> AdaptCoverage(PointFamily.entries.associateWith { f -> live.attempt(f).takeIf { it != Attempt.NOT_REQUESTED } ?: cached.attempt(f) })
        }
    }
}

/** 一轮定位的执行器：只对计划内家族调用定位器并记录尝试状态。 */
internal class SyncLocatorRun(
    val plan: AdaptPlan, private val observer: LocateObserver? = null, private val traceStartup: Boolean = false
) {
    private val attempts = EnumMap<PointFamily, Attempt>(PointFamily::class.java)

    fun <T> locate(family: PointFamily, found: (T) -> Boolean = { true }, block: () -> T?): T? {
        if (!plan.needs(family)) return null
        val started = if (observer != null) System.nanoTime() else 0L
        val value: T?
        val outcome: Attempt
        try {
            value = if (traceStartup && StartupTrace.enabled) {
                val traceName = when (family) {
                    PointFamily.MINE_ENTRY -> "mine"
                    PointFamily.HOME_TOP_BAR -> "hometopbar"
                    PointFamily.COMMENT_TOPOLOGY -> "commenttopologyoutcome"
                    else -> family.key.replace("_", "")
                }
                StartupTrace.measure("locate.$traceName", block)
            } else block()
            outcome = if (value != null && found(value)) Attempt.FOUND else Attempt.CONCLUSIVE_MISSING
        } catch (failure: Throwable) {
            if (failure is VirtualMachineError) throw failure
            attempts[family] = Attempt.RETRYABLE
            observer?.located(family, System.nanoTime() - started, Attempt.RETRYABLE)
            return null
        }
        attempts[family] = outcome
        observer?.located(family, System.nanoTime() - started, outcome)
        return value
    }

    fun <T> locateOrCarry(family: PointFamily, prior: T?, previous: AdaptCoverage?, found: (T) -> Boolean = { true }, block: () -> T?): T? =
        if (plan.needs(family)) locate(family, found, block)
        else prior.takeIf { (previous?.attempt(family) ?: Attempt.NOT_REQUESTED) != Attempt.NOT_REQUESTED }

    fun coverage(): AdaptCoverage = AdaptCoverage(attempts)
    fun attemptOf(family: PointFamily): Attempt = attempts[family] ?: Attempt.NOT_REQUESTED
}

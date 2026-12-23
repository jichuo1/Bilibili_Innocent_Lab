// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.plugin.capability

import com.Bilibili_Innocent_Lab.xposedmodule.hook.VersionAdapter
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.AdaptAssistGate
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.PointFamily
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.sandbox.HostResolvedFieldRef
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.sandbox.HostResolvedMemberRef
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.sandbox.SandboxedPluginHookRegistrar
import com.bilab.plugin.api.model.PluginCapabilityAccessMode
import com.bilab.plugin.api.model.PluginCapabilityFailureReason
import com.bilab.plugin.api.model.PluginProcessScope
import com.bilab.plugin.api.spi.HookHandle
import java.lang.reflect.Executable
import java.lang.reflect.Field
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap

internal enum class FamilyReadiness {
    READY,
    NOT_REQUESTED,
    CONCLUSIVE_MISSING,
    RETRYABLE
}

internal data class CapabilityReadiness(
    val capabilityId: String,
    val ready: Boolean,
    val familyStates: Map<PointFamily, FamilyReadiness>,
    val failureReason: PluginCapabilityFailureReason?,
    val detail: String = ""
)

/**
 * 基于已验证 `AdaptResult` + `AdaptCoverage` 的只读能力就绪度与 opaque ref 发放器：
 * - 强制执行「无覆盖证明不就绪」规则：若 `coverage == null` 或家族状态为 `NOT_REQUESTED`，即使旧字段非空也不允许就绪；
 * - 发放 `HostResolvedMemberRef` / `HostResolvedFieldRef` 时校验该 `pointId` 确实属于请求的能力且为 `PUBLIC`，
 *   绝不因 `AdaptPlanCatalog.closure` 拉入依赖点（如 `MINE_ENTRY`）而顺带泄露其访问权限。
 */
internal class HostPointSnapshot(
    private val adaptResult: VersionAdapter.AdaptResult? = null,
    private val explicitReadiness: Map<PointFamily, FamilyReadiness>? = null,
    private val resolvedMembers: Map<String, Executable> = emptyMap(),
    private val resolvedFields: Map<String, Field> = emptyMap(),
    private val auxiliaryReadyKeys: Set<String> = emptySet(),
    private val payloadReadyCapabilityIds: Set<String> = emptySet(),
    private val lazyMemberResolver: ((String) -> Executable?)? = null
) {

    private val lazyResolvedCache = ConcurrentHashMap<String, Executable>()
    private val lazyMissingCache = ConcurrentHashMap.newKeySet<String>()

    private fun resolveMember(pointId: String): Executable? {
        resolvedMembers[pointId]?.let { return it }
        val resolver = lazyMemberResolver ?: return null
        lazyResolvedCache[pointId]?.let { return it }
        if (pointId in lazyMissingCache) return null
        val resolved = resolver(pointId)
        if (resolved != null) {
            lazyResolvedCache.putIfAbsent(pointId, resolved)
            return lazyResolvedCache[pointId] ?: resolved
        }
        lazyMissingCache.add(pointId)
        return null
    }

    fun readinessOf(family: PointFamily): FamilyReadiness {
        if (explicitReadiness != null) {
            return explicitReadiness[family] ?: FamilyReadiness.NOT_REQUESTED
        }
        val result = adaptResult ?: return FamilyReadiness.NOT_REQUESTED
        val coverage = result.coverage ?: return FamilyReadiness.NOT_REQUESTED
        return when (coverage.attempt(family)) {
            AdaptAssistGate.Attempt.NOT_REQUESTED -> FamilyReadiness.NOT_REQUESTED
            AdaptAssistGate.Attempt.FOUND ->
                if (result.hasPoint(family)) FamilyReadiness.READY else FamilyReadiness.CONCLUSIVE_MISSING
            AdaptAssistGate.Attempt.CONCLUSIVE_MISSING -> FamilyReadiness.CONCLUSIVE_MISSING
            AdaptAssistGate.Attempt.RETRYABLE -> FamilyReadiness.RETRYABLE
        }
    }

    fun evaluateCapabilityReadiness(
        capabilityId: String,
        processScope: PluginProcessScope = PluginProcessScope.MAIN,
        auxReadyOverride: Set<String>? = null,
        payloadReadyOverride: Boolean? = null
    ): CapabilityReadiness {
        val spec = HostCapabilityCatalog.spec(capabilityId)
            ?: return CapabilityReadiness(
                capabilityId = capabilityId,
                ready = false,
                familyStates = emptyMap(),
                failureReason = PluginCapabilityFailureReason.HOST_POINT_MISSING,
                detail = "Unknown capability '$capabilityId'"
            )
        val familyStates = LinkedHashMap<PointFamily, FamilyReadiness>(spec.requiredFamilies.size)
        for (family in spec.requiredFamilies) {
            familyStates[family] = readinessOf(family)
        }
        if (processScope !in spec.descriptor.supportedProcesses) {
            return CapabilityReadiness(
                capabilityId = capabilityId,
                ready = false,
                familyStates = Collections.unmodifiableMap(familyStates),
                failureReason = PluginCapabilityFailureReason.DISABLED,
                detail = "Capability '$capabilityId' is unsupported in process $processScope"
            )
        }
        val missingRestartFamily = familyStates.entries.firstOrNull { it.value == FamilyReadiness.NOT_REQUESTED }?.key
        if (missingRestartFamily != null) {
            return CapabilityReadiness(
                capabilityId = capabilityId,
                ready = false,
                familyStates = Collections.unmodifiableMap(familyStates),
                failureReason = PluginCapabilityFailureReason.RESTART_REQUIRED,
                detail = "Required family '${missingRestartFamily.key}' was not requested in current startup plan"
            )
        }
        val unreadyFamily = familyStates.entries.firstOrNull { it.value != FamilyReadiness.READY }
        if (unreadyFamily != null) {
            return CapabilityReadiness(
                capabilityId = capabilityId,
                ready = false,
                familyStates = Collections.unmodifiableMap(familyStates),
                failureReason = PluginCapabilityFailureReason.HOST_POINT_MISSING,
                detail = "Required family '${unreadyFamily.key.key}' state=${unreadyFamily.value}"
            )
        }
        val readyAux = auxReadyOverride
            ?: auxiliaryReadyKeys.ifEmpty { deriveAuxiliaryReadyKeys(adaptResult) }
        val missingAux = spec.auxiliaryKeys.firstOrNull { it !in readyAux }
        if (missingAux != null) {
            return CapabilityReadiness(
                capabilityId = capabilityId,
                ready = false,
                familyStates = Collections.unmodifiableMap(familyStates),
                failureReason = PluginCapabilityFailureReason.PREPARING,
                detail = "Auxiliary dependency '$missingAux' is not ready"
            )
        }
        if (spec.descriptor.requiresNativePayload) {
            val payloadReady = payloadReadyOverride ?: (capabilityId in payloadReadyCapabilityIds)
            if (!payloadReady) {
                return CapabilityReadiness(
                    capabilityId = capabilityId,
                    ready = false,
                    familyStates = Collections.unmodifiableMap(familyStates),
                    failureReason = PluginCapabilityFailureReason.PREPARING,
                    detail = "Native payload for '$capabilityId' is not materialized"
                )
            }
        }
        return CapabilityReadiness(
            capabilityId = capabilityId,
            ready = true,
            familyStates = Collections.unmodifiableMap(familyStates),
            failureReason = null
        )
    }

    fun hasResolvedPoint(pointId: String): Boolean = resolveMember(pointId) != null || pointId in resolvedFields

    fun issueOpaqueMemberRef(
        registrar: SandboxedPluginHookRegistrar,
        capabilityId: String,
        pointId: String,
        accessMode: PluginCapabilityAccessMode = PluginCapabilityAccessMode.OBSERVE,
        leaseActive: () -> Boolean = { true },
        onHookRegistered: ((HookHandle) -> Unit)? = null
    ): HostResolvedMemberRef? {
        val capSpec = HostCapabilityCatalog.spec(capabilityId) ?: return null
        if (pointId !in capSpec.pointIds) return null
        val pointSpec = runCatching { HostHookPointCatalog.requireExportable(pointId) }.getOrNull() ?: return null
        pointSpec.family?.let { family ->
            if (readinessOf(family) != FamilyReadiness.READY) return null
        }
        val executable = resolveMember(pointId) ?: return null
        if (accessMode !in pointSpec.allowedModes || !leaseActive()) return null
        return registrar.issueMemberRef(
            executable = executable,
            accessMode = accessMode,
            leaseActive = leaseActive,
            orderedWrites = pointSpec.writerPolicy == HookPointWriterPolicy.ORDERED_CHAIN,
            onHookRegistered = onHookRegistered
        )
    }

    fun issueOpaqueFieldRef(
        registrar: SandboxedPluginHookRegistrar,
        capabilityId: String,
        fieldId: String
    ): HostResolvedFieldRef? {
        val capSpec = HostCapabilityCatalog.spec(capabilityId) ?: return null
        if (fieldId !in capSpec.pointIds) return null
        val pointSpec = runCatching { HostHookPointCatalog.requireExportable(fieldId) }.getOrNull() ?: return null
        pointSpec.family?.let { family ->
            if (readinessOf(family) != FamilyReadiness.READY) return null
        }
        val field = resolvedFields[fieldId] ?: return null
        return registrar.issueFieldRef(field)
    }

    companion object {
        fun fromAdaptation(result: VersionAdapter.AdaptResult?, loader: ClassLoader): HostPointSnapshot {
            if (result == null) return HostPointSnapshot()
            val registry by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
                com.Bilibili_Innocent_Lab.xposedmodule.hook.HookPointRegistry(loader)
            }
            val candidates = mapOf(
                "comment.low.bind" to result.commentLow,
                "comment.high.bind" to result.commentHigh,
                "comment.filter.apply" to result.commentFilter?.replyListGetters?.firstOrNull(),
                "feed.recommend.card" to result.homeRecommendFeed?.responseItemGetters?.firstOrNull(),
                "detail.relate.item" to result.videoRelate?.responseItemGetters?.firstOrNull(),
                "home.tabs.filter" to result.homeTabs?.buildMethod,
                "home.top_bar.layout" to result.homeTopBar?.baseOnViewCreated,
                "home.bottom_bar.tab" to result.bottomBar?.bindTabMethod,
                "home.banner.bind" to result.banner?.lifecycleMethods?.firstOrNull(),
                "home.components.render" to result.homeComponents?.onViewCreated,
                "home.dynamic_tabs.list" to result.dynamicTabs?.listGetter,
                "home.story_feed.item" to result.storyFeed?.responseItemGetters?.firstOrNull(),
                "mine.components.item" to result.mineComponents?.itemListGetters?.firstOrNull(),
                "mine.account.info" to result.mineAccountMine?.buildMethods?.firstOrNull(),
                "mine.vip.badge" to result.mineVip?.rootGetter,
                "player.status_bar.render" to result.playerStatusBar?.onCreateMethods?.firstOrNull(),
                "player.portrait.layout" to result.playerPortrait?.visibilityMethods?.firstOrNull(),
                "player.overlays.bind" to result.playerInteractiveOverlays?.commandGetter,
                "splash.ads.load" to result.splashAds?.listGetters?.firstOrNull(),
                "update.check.invoke" to result.blockUpdate,
                "player.quality.select" to result.playerQuality?.defaultQualityMethod,
                "player.pause_ad.show" to result.pause.panelShow,
                "comment.purify.item" to result.commentPurify?.urlMapGetters?.firstOrNull(),
                "comment.topology.tree" to result.commentTopology?.mapperMethods?.firstOrNull()
            )
            return HostPointSnapshot(
                adaptResult = result,
                lazyMemberResolver = { id ->
                    val point = candidates[id] ?: return@HostPointSnapshot null
                    registry.resolveAdapted(id, point.className, point.methodName, point.paramClassNames)
                }
            )
        }

        fun deriveAuxiliaryReadyKeys(result: VersionAdapter.AdaptResult?): Set<String> {
            if (result == null) return emptySet()
            val keys = linkedSetOf<String>()
            if (result.blockUpdate != null) keys += "dex.assist"
            if (result.playerQuality?.defaultQualityMethod != null) keys += "dex.assist.player_quality"
            if (!result.pause.isEmpty()) keys += "paused_ad_dex"
            if (result.commentPurify != null) keys += "comment_purify_dex"
            if (result.commentTopology != null) keys += "dex.assist.comment_topology"
            if (result.kmpGrpcWireEngine != null) keys += "kmp_grpc_wire"
            if (result.commentComposeMenu != null && result.kmpGrpcWireEngine != null) keys += "compose_kmp_wire"
            return Collections.unmodifiableSet(keys)
        }
    }
}

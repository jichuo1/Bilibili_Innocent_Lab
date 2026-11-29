package com.Bilibili_Innocent_Lab.xposedmodule.plugin.capability

import com.Bilibili_Innocent_Lab.xposedmodule.hook.VersionAdapter
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.AdaptAssistGate
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.PointFamily
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.sandbox.HostResolvedFieldRef
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.sandbox.HostResolvedMemberRef
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.sandbox.SandboxedPluginHookRegistrar
import com.bilab.plugin.api.model.PluginCapabilityFailureReason
import com.bilab.plugin.api.model.PluginProcessScope
import java.lang.reflect.Executable
import java.lang.reflect.Field
import java.util.Collections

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
    private val payloadReadyCapabilityIds: Set<String> = emptySet()
) {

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

    fun issueOpaqueMemberRef(
        registrar: SandboxedPluginHookRegistrar,
        capabilityId: String,
        pointId: String
    ): HostResolvedMemberRef? {
        val capSpec = HostCapabilityCatalog.spec(capabilityId) ?: return null
        if (pointId !in capSpec.pointIds) return null
        val pointSpec = runCatching { HostHookPointCatalog.requireExportable(pointId) }.getOrNull() ?: return null
        pointSpec.family?.let { family ->
            if (readinessOf(family) != FamilyReadiness.READY) return null
        }
        val executable = resolvedMembers[pointId] ?: return null
        return registrar.issueMemberRef(executable)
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

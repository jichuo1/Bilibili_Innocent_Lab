// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.plugin.capability

import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.AdaptPlan
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.AdaptPlanCatalog
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.PointFamily
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.state.PluginGrantStore
import com.bilab.plugin.api.model.PluginCapabilityAccessMode
import com.bilab.plugin.api.model.PluginCapabilityFailureReason
import com.bilab.plugin.api.model.PluginCapabilityRequirement
import com.bilab.plugin.api.model.PluginPermission
import com.bilab.plugin.api.model.PluginProcessScope
import com.bilab.plugin.api.model.PluginQuarantineReason
import com.bilab.plugin.api.model.PluginTier
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.security.MessageDigest
import java.util.Collections
import java.util.Locale

internal data class PluginPreflightCandidate(
    val pluginId: String,
    val versionCode: Int,
    val packageSha256: String,
    val tier: PluginTier,
    val enabled: Boolean,
    val quarantineReason: PluginQuarantineReason? = null,
    val revoked: Boolean = false,
    val hostVersionCompatible: Boolean = true,
    val apiCompatible: Boolean = true,
    val grantedPermissions: Set<PluginPermission> = emptySet(),
    val requires: List<PluginCapabilityRequirement> = emptyList(),
    val targetProcesses: Set<PluginProcessScope> = setOf(PluginProcessScope.MAIN)
)

internal data class PluginAuxiliaryAdaptDemand(
    val blockUpdateRequested: Boolean = false,
    val playerQualityRequested: Boolean = false,
    val pauseAdRequested: Boolean = false,
    val commentPurifyRequested: Boolean = false,
    val commentTopologyRequested: Boolean = false,
    val kmpGrpcWireRequested: Boolean = false,
    val extraFamilies: Set<PointFamily> = emptySet()
) {
    val hasAnyDexDemand: Boolean
        get() = blockUpdateRequested || playerQualityRequested || pauseAdRequested ||
            commentPurifyRequested || commentTopologyRequested || kmpGrpcWireRequested

    companion object {
        val EMPTY = PluginAuxiliaryAdaptDemand()
    }
}

internal data class PluginAdaptDemand(
    val familyRequests: Map<PointFamily, List<String>> = emptyMap(),
    val closureFamilies: Set<PointFamily> = emptySet(),
    val auxiliaryRequests: Map<String, List<String>> = emptyMap(),
    val readinessRequirements: Map<String, Set<PointFamily>> = emptyMap(),
    val requestRevision: String = ""
) {
    fun applyToPlan(corePlan: AdaptPlan): AdaptPlan =
        corePlan.includingWithRequesters(familyRequests)

    fun toAuxiliaryDemand(): PluginAuxiliaryAdaptDemand {
        if (familyRequests.isEmpty() && closureFamilies.isEmpty() && auxiliaryRequests.isEmpty()) {
            return PluginAuxiliaryAdaptDemand.EMPTY
        }
        val auxKeys = auxiliaryRequests.keys
        val families = familyRequests.keys
        val blockUpdate = "dex.assist" in auxKeys || PointFamily.BLOCK_UPDATE in families
        val playerQuality = "dex.assist.player_quality" in auxKeys || PointFamily.PLAYER_QUALITY in families
        val pauseAd = "paused_ad_dex" in auxKeys || PointFamily.PAUSE in families
        val commentPurify = "comment_purify_dex" in auxKeys || PointFamily.COMMENT_PURIFY in families
        val commentTopology = "dex.assist.comment_topology" in auxKeys ||
            "compose_kmp_wire" in auxKeys ||
            PointFamily.COMMENT_TOPOLOGY in families
        val kmpGrpcWire = commentTopology || "kmp_grpc_wire" in auxKeys
        return PluginAuxiliaryAdaptDemand(
            blockUpdateRequested = blockUpdate,
            playerQualityRequested = playerQuality,
            pauseAdRequested = pauseAd,
            commentPurifyRequested = commentPurify,
            commentTopologyRequested = commentTopology,
            kmpGrpcWireRequested = kmpGrpcWire,
            extraFamilies = closureFamilies
        )
    }

    companion object {
        val EMPTY = PluginAdaptDemand()
    }
}

internal data class PluginPreflightResult(
    val acceptedCapabilitiesByPlugin: Map<String, Set<String>>,
    val rejectedCapabilitiesByPlugin: Map<String, Map<String, PluginCapabilityFailureReason>>,
    val rejectedPlugins: Map<String, PluginCapabilityFailureReason>,
    val demand: PluginAdaptDemand
) {
    companion object {
        val EMPTY = PluginPreflightResult(
            acceptedCapabilitiesByPlugin = emptyMap(),
            rejectedCapabilitiesByPlugin = emptyMap(),
            rejectedPlugins = emptyMap(),
            demand = PluginAdaptDemand.EMPTY
        )
    }
}

/**
 * 宿主 `AdaptPlanner.build` 前的纯数据 Pre-flight：
 * - 不加载任何插件 DEX 或 native；
 * - 禁用、隔离、吊销、版本不兼容或非当前进程目标插件一律不进入定位需求；
 * - 未知 `capabilityId` 严格 fail-closed 拒绝（非 optional 直接拒收整插件），绝不沿用核心 fail-open；
 * - 严格隔离 `installerEnabled` 与 `locationRequested`，插件请求定位永不反向开启核心设置开关。
 */
internal object PluginPreflight {

    fun evaluate(
        candidates: List<PluginPreflightCandidate>,
        processScope: PluginProcessScope = PluginProcessScope.MAIN,
        coreConfigRevision: Long = 0L,
        pluginIndexDigest: String = "",
        supportsWireExtensions: Boolean = false
    ): PluginPreflightResult {
        if (candidates.isEmpty()) return PluginPreflightResult.EMPTY

        val acceptedCaps = LinkedHashMap<String, Set<String>>()
        val rejectedCaps = LinkedHashMap<String, Map<String, PluginCapabilityFailureReason>>()
        val rejectedPlugins = LinkedHashMap<String, PluginCapabilityFailureReason>()
        val familyRequesters = LinkedHashMap<PointFamily, MutableList<String>>()
        val auxiliaryRequesters = LinkedHashMap<String, MutableList<String>>()
        val readinessRequirements = LinkedHashMap<String, Set<PointFamily>>()

        for (candidate in candidates) {
            val blockReason = when {
                candidate.revoked || candidate.quarantineReason != null -> PluginCapabilityFailureReason.QUARANTINED
                !candidate.enabled -> PluginCapabilityFailureReason.DISABLED
                !candidate.apiCompatible || !candidate.hostVersionCompatible -> PluginCapabilityFailureReason.API_INCOMPATIBLE
                processScope !in candidate.targetProcesses -> PluginCapabilityFailureReason.DISABLED
                else -> null
            }
            if (blockReason != null) {
                rejectedPlugins[candidate.pluginId] = blockReason
                continue
            }

            val grantedClosure = PluginGrantStore.expandPermissionClosure(candidate.grantedPermissions)
            val candidateFamilies = LinkedHashMap<PointFamily, MutableList<String>>()
            val candidateAux = LinkedHashMap<String, MutableList<String>>()
            val candidateReadiness = LinkedHashMap<String, Set<PointFamily>>()
            val acceptedForPlugin = linkedSetOf<String>()
            val rejectedForPlugin = LinkedHashMap<String, PluginCapabilityFailureReason>()
            var fatalFailure: PluginCapabilityFailureReason? = null

            for (req in candidate.requires) {
                val failure = validateRequirement(
                    req = req,
                    tier = candidate.tier,
                    grantedClosure = grantedClosure,
                    processScope = processScope,
                    supportsWireExtensions = supportsWireExtensions
                )
                if (failure != null) {
                    rejectedForPlugin[req.capabilityId] = failure
                    if (!req.optional && fatalFailure == null) {
                        fatalFailure = failure
                    }
                    continue
                }
                val spec = HostCapabilityCatalog.spec(req.capabilityId)!!
                val requesterTag = "plugin:${candidate.pluginId}:${req.capabilityId}"
                acceptedForPlugin += req.capabilityId
                val allFamilies = spec.requiredFamilies + spec.optionalFamilies
                for (family in allFamilies) {
                    candidateFamilies.getOrPut(family, ::mutableListOf) += requesterTag
                }
                for (aux in spec.auxiliaryKeys) {
                    candidateAux.getOrPut(aux, ::mutableListOf) += requesterTag
                }
                candidateReadiness["${candidate.pluginId}:${req.capabilityId}"] = spec.requiredFamilies
            }

            if (fatalFailure != null) {
                rejectedPlugins[candidate.pluginId] = fatalFailure
                rejectedCaps[candidate.pluginId] = Collections.unmodifiableMap(rejectedForPlugin)
                continue
            }

            if (rejectedForPlugin.isNotEmpty()) {
                rejectedCaps[candidate.pluginId] = Collections.unmodifiableMap(rejectedForPlugin)
            }
            if (acceptedForPlugin.isNotEmpty()) {
                acceptedCaps[candidate.pluginId] = Collections.unmodifiableSet(acceptedForPlugin)
            }
            candidateFamilies.forEach { (family, reqs) ->
                val list = familyRequesters.getOrPut(family, ::mutableListOf)
                reqs.forEach { if (it !in list) list += it }
            }
            candidateAux.forEach { (aux, reqs) ->
                val list = auxiliaryRequesters.getOrPut(aux, ::mutableListOf)
                reqs.forEach { if (it !in list) list += it }
            }
            readinessRequirements.putAll(candidateReadiness)
        }

        val closureFamilies = AdaptPlanCatalog.closure(familyRequesters.keys)
        val immutableFamilyReq = Collections.unmodifiableMap(
            familyRequesters.mapValues { Collections.unmodifiableList(it.value.sorted()) }
        )
        val immutableAuxReq = Collections.unmodifiableMap(
            auxiliaryRequesters.mapValues { Collections.unmodifiableList(it.value.sorted()) }
        )
        val revision = computeRequestRevision(
            coreConfigRevision = coreConfigRevision,
            pluginIndexDigest = pluginIndexDigest,
            familyRequests = immutableFamilyReq,
            auxiliaryRequests = immutableAuxReq
        )

        return PluginPreflightResult(
            acceptedCapabilitiesByPlugin = Collections.unmodifiableMap(acceptedCaps),
            rejectedCapabilitiesByPlugin = Collections.unmodifiableMap(rejectedCaps),
            rejectedPlugins = Collections.unmodifiableMap(rejectedPlugins),
            demand = PluginAdaptDemand(
                familyRequests = immutableFamilyReq,
                closureFamilies = Collections.unmodifiableSet(closureFamilies),
                auxiliaryRequests = immutableAuxReq,
                readinessRequirements = Collections.unmodifiableMap(readinessRequirements),
                requestRevision = revision
            )
        )
    }

    fun validateRequirement(
        req: PluginCapabilityRequirement,
        tier: PluginTier,
        grantedClosure: Set<PluginPermission>,
        processScope: PluginProcessScope,
        supportsWireExtensions: Boolean = false
    ): PluginCapabilityFailureReason? {
        val spec = HostCapabilityCatalog.spec(req.capabilityId)
            ?: return PluginCapabilityFailureReason.HOST_POINT_MISSING
        if (spec.descriptor.version !in req.versionRange) {
            return PluginCapabilityFailureReason.API_INCOMPATIBLE
        }
        if (processScope !in req.processes || processScope !in spec.descriptor.supportedProcesses) {
            return PluginCapabilityFailureReason.DISABLED
        }
        if (req.accessMode !in spec.descriptor.supportedAccessModes) {
            return PluginCapabilityFailureReason.PERMISSION_DENIED
        }
        if (req.accessMode != PluginCapabilityAccessMode.OBSERVE && !spec.writeEnabledInCurrentWave) {
            return PluginCapabilityFailureReason.PERMISSION_DENIED
        }
        if (tier == PluginTier.DECLARATIVE_BUNDLE && req.accessMode == PluginCapabilityAccessMode.EXCLUSIVE) {
            return PluginCapabilityFailureReason.PERMISSION_DENIED
        }
        if (spec.descriptor.requiredPermission !in grantedClosure) {
            return PluginCapabilityFailureReason.PERMISSION_DENIED
        }
        if (req.capabilityId == "host.wire.grpc" && !supportsWireExtensions) {
            return PluginCapabilityFailureReason.HOST_POINT_MISSING
        }
        return null
    }

    private fun computeRequestRevision(
        coreConfigRevision: Long,
        pluginIndexDigest: String,
        familyRequests: Map<PointFamily, List<String>>,
        auxiliaryRequests: Map<String, List<String>>
    ): String {
        val bytes = ByteArrayOutputStream().use { baos ->
            DataOutputStream(baos).use { out ->
                out.writeLong(coreConfigRevision)
                out.writeInt(HostCapabilityCatalog.CATALOG_VERSION)
                out.writeUTF(pluginIndexDigest)
                for (family in familyRequests.keys.sortedBy { it.key }) {
                    out.writeUTF(family.key)
                    val list = familyRequests.getValue(family)
                    out.writeInt(list.size)
                    list.forEach(out::writeUTF)
                }
                for (aux in auxiliaryRequests.keys.sorted()) {
                    out.writeUTF(aux)
                    val list = auxiliaryRequests.getValue(aux)
                    out.writeInt(list.size)
                    list.forEach(out::writeUTF)
                }
            }
            baos.toByteArray()
        }
        return MessageDigest.getInstance("SHA-256")
            .digest(bytes)
            .joinToString("") { "%02x".format(Locale.ROOT, it) }
    }
}

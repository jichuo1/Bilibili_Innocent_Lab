// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.plugin.conflict

import com.Bilibili_Innocent_Lab.xposedmodule.plugin.capability.HostCapabilityCatalog
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.catalog.CoreFeatureConflictCatalog
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.catalog.FeatureSuspensionMode
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.state.PluginGrantStore
import com.bilab.plugin.api.model.ConflictResolutionMode
import com.bilab.plugin.api.model.OnDemandPermissionRequest
import com.bilab.plugin.api.model.OnDemandPermissionResponse
import com.bilab.plugin.api.model.PermissionApplyTiming
import com.bilab.plugin.api.model.PermissionRequestOutcome
import com.bilab.plugin.api.model.PluginPermission
import java.util.Collections
import java.util.UUID

/**
 * Bounded lease representing hot suppression of a HOT_GATE core feature by an active plugin.
 */
internal data class FeatureSuppressionLease(
    val leaseId: String,
    val featureId: String,
    val ownerPluginId: String,
    val grantedAtEpochMs: Long,
    val reason: String
)

/**
 * Thread-safe registry tracking active HOT_GATE core feature suppression leases keyed by feature
 * and lease ID so unloading or revoking a plugin immediately restores the host feature.
 */
internal class FeatureSuppressionRegistry {
    private val lock = Any()
    private val leasesByFeature = HashMap<String, LinkedHashMap<String, FeatureSuppressionLease>>()
    private val leaseToFeature = HashMap<String, String>()
    @Volatile private var suppressedFeatures: Set<String> = emptySet()

    fun suppress(
        featureId: String,
        ownerPluginId: String,
        reason: String = "",
        grantedAtEpochMs: Long = System.currentTimeMillis()
    ): FeatureSuppressionLease? {
        if (ownerPluginId.isBlank() || !CoreFeatureConflictCatalog.isHotGatePilot(featureId)) {
            return null
        }
        val lease = FeatureSuppressionLease(
            leaseId = UUID.randomUUID().toString(),
            featureId = featureId,
            ownerPluginId = ownerPluginId,
            grantedAtEpochMs = grantedAtEpochMs,
            reason = reason
        )
        synchronized(lock) {
            val leases = leasesByFeature.getOrPut(featureId) { LinkedHashMap() }
            val firstLease = leases.isEmpty()
            leases[lease.leaseId] = lease
            leaseToFeature[lease.leaseId] = featureId
            if (firstLease) suppressedFeatures = suppressedFeatures + featureId
        }
        return lease
    }

    fun releaseLease(leaseId: String): Boolean = synchronized(lock) {
        val featureId = leaseToFeature.remove(leaseId) ?: return@synchronized false
        val map = leasesByFeature[featureId] ?: return@synchronized false
        val removed = map.remove(leaseId) != null
        if (map.isEmpty()) {
            leasesByFeature.remove(featureId)
            suppressedFeatures = suppressedFeatures - featureId
        }
        removed
    }

    fun releaseAllForPlugin(ownerPluginId: String): Int {
        if (ownerPluginId.isBlank()) return 0
        var removedCount = 0
        synchronized(lock) {
            val featureIter = leasesByFeature.entries.iterator()
            while (featureIter.hasNext()) {
                val (_, map) = featureIter.next()
                val leaseIter = map.entries.iterator()
                while (leaseIter.hasNext()) {
                    val entry = leaseIter.next()
                    if (entry.value.ownerPluginId == ownerPluginId) {
                        leaseIter.remove()
                        leaseToFeature.remove(entry.key)
                        removedCount += 1
                    }
                }
                if (map.isEmpty()) {
                    featureIter.remove()
                }
            }
            if (removedCount != 0) suppressedFeatures = leasesByFeature.keys.toSet()
        }
        return removedCount
    }

    fun isActive(lease: FeatureSuppressionLease): Boolean = synchronized(lock) {
        leaseToFeature[lease.leaseId] == lease.featureId
    }

    fun isSuppressed(featureId: String): Boolean = featureId in suppressedFeatures

    fun activeOwners(featureId: String): Set<String> = synchronized(lock) {
        val map = leasesByFeature[featureId] ?: return emptySet()
        Collections.unmodifiableSet(map.values.mapTo(LinkedHashSet()) { it.ownerPluginId })
    }

    fun activeLeases(): List<FeatureSuppressionLease> = synchronized(lock) {
        leasesByFeature.values.flatMap { it.values }
    }

    fun clear() {
        synchronized(lock) {
            leasesByFeature.clear()
            leaseToFeature.clear()
            suppressedFeatures = emptySet()
        }
    }
}

/**
 * Planned outcome for resolving core feature conflicts during plugin permission arbitration.
 */
internal data class ConflictArbitrationPlan(
    val resolutionMode: ConflictResolutionMode,
    val applyTiming: PermissionApplyTiming,
    val suppressedHotFeatures: Set<String> = emptySet(),
    val coldOnlyFeatures: Set<String> = emptySet(),
    val forbiddenFeatures: Set<String> = emptySet(),
    val acquiredLeases: List<FeatureSuppressionLease> = emptyList(),
    val detail: String = ""
)

/**
 * Coordinates conflict classification (HOT_GATE vs COLD_ONLY vs FORBIDDEN) and on-demand capability
 * permission grants, issuing hot suppression leases only for approved HOT_GATE pilots and falling back
 * to RESTART_REQUIRED whenever host restart is mandatory.
 */
internal class PluginConflictArbitrator(
    private val suppressionRegistry: FeatureSuppressionRegistry,
    private val grantStore: PluginGrantStore? = null,
    private val hotGrantCapabilities: Set<String> = HOT_GRANT_CAPABILITIES,
    private val clockMillis: () -> Long = { System.currentTimeMillis() }
) {

    fun arbitrate(
        request: OnDemandPermissionRequest,
        declaredPermissions: Set<PluginPermission> = emptySet(),
        declaredCapabilities: Set<String> = emptySet()
    ): OnDemandPermissionResponse {
        val validationErrors = request.validate()
        if (validationErrors.isNotEmpty()) {
            return OnDemandPermissionResponse(
                outcome = PermissionRequestOutcome.DENIED,
                applyTiming = PermissionApplyTiming.RESTART_REQUIRED,
                conflictMode = ConflictResolutionMode.DENIED_BY_USER,
                detail = validationErrors.joinToString("; ")
            )
        }

        val spec = HostCapabilityCatalog.spec(request.capabilityId)
        if (spec == null) {
            return OnDemandPermissionResponse(
                outcome = PermissionRequestOutcome.DENIED,
                applyTiming = PermissionApplyTiming.RESTART_REQUIRED,
                conflictMode = ConflictResolutionMode.DENIED_BY_USER,
                detail = "Unknown capability '${request.capabilityId}'"
            )
        }

        if (declaredCapabilities.isNotEmpty() && request.capabilityId !in declaredCapabilities) {
            return OnDemandPermissionResponse(
                outcome = PermissionRequestOutcome.FORBIDDEN,
                applyTiming = PermissionApplyTiming.RESTART_REQUIRED,
                conflictMode = ConflictResolutionMode.DENIED_CORE_IMMUTABLE,
                detail = "Capability '${request.capabilityId}' is not declared in manifest"
            )
        }

        if (declaredPermissions.isNotEmpty() &&
            declaredPermissions.none { it.includes(spec.descriptor.requiredPermission) }
        ) {
            return OnDemandPermissionResponse(
                outcome = PermissionRequestOutcome.FORBIDDEN,
                applyTiming = PermissionApplyTiming.RESTART_REQUIRED,
                conflictMode = ConflictResolutionMode.DENIED_CORE_IMMUTABLE,
                detail = "Manifest lacks required permission ${spec.descriptor.requiredPermission}"
            )
        }

        if (request.accessMode !in spec.descriptor.supportedAccessModes) {
            return OnDemandPermissionResponse(
                outcome = PermissionRequestOutcome.DENIED,
                applyTiming = PermissionApplyTiming.RESTART_REQUIRED,
                conflictMode = ConflictResolutionMode.DENIED_BY_USER,
                detail = "Access mode ${request.accessMode} not supported by '${request.capabilityId}'"
            )
        }

        if (!request.userApprovedHotGrant || !request.userApprovedTakeover) {
            return OnDemandPermissionResponse(
                outcome = PermissionRequestOutcome.DENIED,
                applyTiming = PermissionApplyTiming.RESTART_REQUIRED,
                conflictMode = ConflictResolutionMode.DENIED_BY_USER,
                detail = "User declined on-demand permission or conflict takeover"
            )
        }

        val forbiddenIds = LinkedHashSet<String>()
        val coldOnlyIds = LinkedHashSet<String>()
        val hotGateIds = LinkedHashSet<String>()
        for (featureId in request.takeOverCoreFeatureIds) {
            val conflictSpec = CoreFeatureConflictCatalog.spec(featureId)
            when (conflictSpec?.mode) {
                null, FeatureSuspensionMode.FORBIDDEN -> forbiddenIds += featureId
                FeatureSuspensionMode.COLD_ONLY -> coldOnlyIds += featureId
                FeatureSuspensionMode.HOT_GATE -> {
                    val capabilityId = conflictSpec.takeoverCapabilityId
                    if (capabilityId == null || capabilityId == request.capabilityId) hotGateIds += featureId
                    else forbiddenIds += featureId
                }
            }
        }

        if (forbiddenIds.isNotEmpty()) {
            return OnDemandPermissionResponse(
                outcome = PermissionRequestOutcome.FORBIDDEN,
                applyTiming = PermissionApplyTiming.RESTART_REQUIRED,
                conflictMode = ConflictResolutionMode.DENIED_CORE_IMMUTABLE,
                detail = "Forbidden or unmapped core features cannot be suppressed: ${forbiddenIds.joinToString()}"
            )
        }

        val capabilityHotEligible = request.capabilityId in hotGrantCapabilities &&
            spec.descriptor.requiredPermission != PluginPermission.L3_NATIVE_OR_PRIVILEGED &&
            !spec.descriptor.requiresNativePayload

        val plan = buildArbitrationPlan(
            ownerPluginId = request.pluginId,
            reason = request.reason,
            hotGateIds = hotGateIds,
            coldOnlyIds = coldOnlyIds,
            capabilityHotEligible = capabilityHotEligible
        )

        recordGrant(request, spec.descriptor.requiredPermission)

        val outcome = when (plan.applyTiming) {
            PermissionApplyTiming.IMMEDIATE -> PermissionRequestOutcome.GRANTED_HOT
            PermissionApplyTiming.RESTART_REQUIRED -> PermissionRequestOutcome.GRANTED_RESTART_REQUIRED
        }
        return OnDemandPermissionResponse(
            outcome = outcome,
            applyTiming = plan.applyTiming,
            conflictMode = plan.resolutionMode,
            grantedCapabilityId = request.capabilityId,
            suppressedFeatureIds = plan.suppressedHotFeatures,
            restartRequiredFeatureIds = plan.coldOnlyFeatures,
            detail = plan.detail
        )
    }

    private fun buildArbitrationPlan(
        ownerPluginId: String,
        reason: String,
        hotGateIds: Set<String>,
        coldOnlyIds: Set<String>,
        capabilityHotEligible: Boolean
    ): ConflictArbitrationPlan {
        if (!capabilityHotEligible || coldOnlyIds.isNotEmpty()) {
            val coldFeatures = Collections.unmodifiableSet(LinkedHashSet(coldOnlyIds))
            val detail = when {
                coldFeatures.isNotEmpty() ->
                    "Cold-only core features require host restart: ${coldFeatures.joinToString()}"
                else ->
                    "Capability requires host restart before taking effect"
            }
            return ConflictArbitrationPlan(
                resolutionMode = ConflictResolutionMode.RESTART_REQUIRED,
                applyTiming = PermissionApplyTiming.RESTART_REQUIRED,
                coldOnlyFeatures = coldFeatures,
                detail = detail
            )
        }

        val now = clockMillis()
        val acquiredLeases = ArrayList<FeatureSuppressionLease>(hotGateIds.size)
        val suppressed = LinkedHashSet<String>()
        for (featureId in hotGateIds) {
            val lease = suppressionRegistry.suppress(
                featureId = featureId,
                ownerPluginId = ownerPluginId,
                reason = reason.ifBlank { "on_demand_takeover" },
                grantedAtEpochMs = now
            )
            if (lease != null) {
                acquiredLeases += lease
                suppressed += featureId
            }
        }
        return ConflictArbitrationPlan(
            resolutionMode = ConflictResolutionMode.PLUGIN_TAKES_OVER_HOT,
            applyTiming = PermissionApplyTiming.IMMEDIATE,
            suppressedHotFeatures = Collections.unmodifiableSet(suppressed),
            acquiredLeases = Collections.unmodifiableList(acquiredLeases),
            detail = if (suppressed.isEmpty()) {
                "Granted hot without core suppression"
            } else {
                "Granted hot; suppressed core pilots: ${suppressed.joinToString()}"
            }
        )
    }

    private fun recordGrant(
        request: OnDemandPermissionRequest,
        requiredPermission: PluginPermission
    ) {
        val store = grantStore ?: return
        val existing = store.grantFor(request.pluginId) ?: return
        store.recordGrant(
            pluginId = request.pluginId,
            versionCode = existing.versionCode,
            packageSha256 = existing.packageSha256,
            tier = existing.tier,
            verifiedSignerSha256 = existing.verifiedSignerSha256,
            permissions = existing.grantedPermissions + requiredPermission,
            scope = existing.scope,
            nowMs = clockMillis()
        )
    }

    companion object {
        val HOT_GRANT_CAPABILITIES: Set<String> = Collections.unmodifiableSet(
            linkedSetOf(
                "host.comment.observe",
                "host.comment.purify",
                "host.comment.topology",
                "host.feed.recommend.observe",
                "host.detail.relate.observe",
                "host.home.tabs.observe",
                "host.home.top_bar.observe",
                "host.home.bottom_bar.observe",
                "host.home.banner.observe",
                "host.home.components.observe",
                "host.home.dynamic_tabs.observe",
                "host.home.story_feed.observe",
                "host.mine.components.observe",
                "host.mine.account.observe",
                "host.mine.vip.observe",
                "host.player.portrait.observe",
                "host.player.overlays.observe",
                "host.splash.ads.observe",
                "host.danmaku.batch",
                "host.wire.grpc"
            )
        )
    }
}

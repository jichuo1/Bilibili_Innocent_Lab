// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.bilab.plugin.api.model

/**
 * When a newly granted permission or conflict takeover becomes effective.
 */
enum class PermissionApplyTiming {
    IMMEDIATE,
    RESTART_REQUIRED
}

/**
 * Outcome of a plugin's runtime on-demand permission request.
 */
enum class PermissionRequestOutcome {
    GRANTED_HOT,
    GRANTED_RESTART_REQUIRED,
    DENIED,
    FORBIDDEN
}

/**
 * How a conflict between a plugin capability and a host core feature is arbitrated.
 */
enum class ConflictResolutionMode {
    PLUGIN_TAKES_OVER_HOT,
    RESTART_REQUIRED,
    DENIED_CORE_IMMUTABLE,
    DENIED_BY_USER
}

/**
 * Structured on-demand capability permission and conflict takeover request.
 */
data class OnDemandPermissionRequest(
    val pluginId: String,
    val capabilityId: String,
    val accessMode: PluginCapabilityAccessMode = PluginCapabilityAccessMode.OBSERVE,
    val reason: String = "",
    val takeOverCoreFeatureIds: Set<String> = emptySet(),
    val userApprovedHotGrant: Boolean = true,
    val userApprovedTakeover: Boolean = true
) {
    fun validate(): List<String> {
        val errors = mutableListOf<String>()
        if (pluginId.isBlank()) {
            errors += "pluginId must not be blank"
        }
        if (capabilityId.isBlank()) {
            errors += "capabilityId must not be blank"
        }
        if (takeOverCoreFeatureIds.any { it.isBlank() }) {
            errors += "takeOverCoreFeatureIds must not contain blank ids"
        }
        return errors
    }
}

/**
 * Arbitration and permission decision returned to the host or requesting plugin.
 */
data class OnDemandPermissionResponse(
    val outcome: PermissionRequestOutcome,
    val applyTiming: PermissionApplyTiming,
    val conflictMode: ConflictResolutionMode = ConflictResolutionMode.PLUGIN_TAKES_OVER_HOT,
    val grantedCapabilityId: String? = null,
    val suppressedFeatureIds: Set<String> = emptySet(),
    val restartRequiredFeatureIds: Set<String> = emptySet(),
    val detail: String = ""
)

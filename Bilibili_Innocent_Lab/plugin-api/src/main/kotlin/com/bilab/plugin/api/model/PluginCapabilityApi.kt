// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.bilab.plugin.api.model

import com.bilab.plugin.api.spi.ResolvedFieldRef
import com.bilab.plugin.api.spi.ResolvedMemberRef

enum class PluginCapabilityAccessMode {
    OBSERVE,
    WRITE,
    EXCLUSIVE
}

enum class PluginCapabilityRequestTiming {
    INSTALL_TIME,
    POST_INSTALL,
    ON_DEMAND
}

enum class PluginProcessScope {
    MAIN,
    IJK_SERVICE
}

enum class PluginCapabilityFailureReason {
    NOT_INSTALLED,
    DISABLED,
    PERMISSION_DENIED,
    API_INCOMPATIBLE,
    HOST_POINT_MISSING,
    POINT_BUSY,
    PREPARING,
    ABI_UNSUPPORTED,
    RESTART_REQUIRED,
    QUARANTINED
}

data class CapabilityVersionRange(
    val minVersion: Int = 1,
    val maxVersion: Int = Int.MAX_VALUE
) {
    operator fun contains(version: Int): Boolean =
        minVersion >= 1 && maxVersion >= minVersion && version in minVersion..maxVersion

    fun validate(): List<String> {
        val errors = mutableListOf<String>()
        if (minVersion < 1) {
            errors += "capability minVersion must be >= 1"
        }
        if (maxVersion < minVersion) {
            errors += "capability maxVersion ($maxVersion) must be >= minVersion ($minVersion)"
        }
        return errors
    }
}

data class PluginCapabilityRequirement(
    val capabilityId: String,
    val versionRange: CapabilityVersionRange = CapabilityVersionRange(),
    val accessMode: PluginCapabilityAccessMode = PluginCapabilityAccessMode.OBSERVE,
    val optional: Boolean = false,
    val processes: Set<PluginProcessScope> = setOf(PluginProcessScope.MAIN),
    val requestTiming: PluginCapabilityRequestTiming = PluginCapabilityRequestTiming.INSTALL_TIME
) {
    fun validate(): List<String> {
        val errors = mutableListOf<String>()
        if (!CAPABILITY_ID_REGEX.matches(capabilityId)) {
            errors += "Invalid capabilityId '$capabilityId'"
        }
        errors += versionRange.validate()
        if (processes.isEmpty()) {
            errors += "Requirement '$capabilityId' must declare at least one target process"
        }
        return errors
    }

    companion object {
        val CAPABILITY_ID_REGEX = Regex("[a-z][a-z0-9_.-]{2,63}")
    }
}

data class HostCapabilityDescriptor(
    val capabilityId: String,
    val version: Int,
    val displayName: String,
    val supportedAccessModes: Set<PluginCapabilityAccessMode>,
    val supportedProcesses: Set<PluginProcessScope>,
    val requiredPermission: PluginPermission,
    val supportsHotGrant: Boolean = false,
    val requiresNativePayload: Boolean = false
)

data class CapabilityLeaseToken(
    val leaseId: String,
    val pluginId: String,
    val packageSha256: String,
    val sessionGeneration: Long,
    val capabilityId: String,
    val accessMode: PluginCapabilityAccessMode,
    val processName: String
)

sealed interface CapabilityPrepareResult {
    data class Ready(val descriptor: HostCapabilityDescriptor) : CapabilityPrepareResult
    data class Preparing(val detail: String = "") : CapabilityPrepareResult
    data class Failed(
        val reason: PluginCapabilityFailureReason,
        val detail: String = ""
    ) : CapabilityPrepareResult
}

sealed interface CapabilityAcquireResult {
    data class Acquired(val handle: HostCapabilityHandle) : CapabilityAcquireResult
    data class Failed(
        val reason: PluginCapabilityFailureReason,
        val detail: String = ""
    ) : CapabilityAcquireResult
}

interface HostCapabilityHandle : AutoCloseable {
    val lease: CapabilityLeaseToken
    val isActive: Boolean

    fun resolvedPoint(pointId: String): ResolvedMemberRef?
    fun resolvedField(fieldId: String): ResolvedFieldRef?
}

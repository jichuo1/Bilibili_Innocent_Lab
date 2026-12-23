// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.bilab.plugin.api.spi

import com.bilab.plugin.api.model.CapabilityAcquireResult
import com.bilab.plugin.api.model.CapabilityPrepareResult
import com.bilab.plugin.api.model.HostCapabilityDescriptor
import com.bilab.plugin.api.model.PluginCapabilityAccessMode
import com.bilab.plugin.api.model.PluginCapabilityFailureReason

/**
 * Versioned, capability-gated client exposed by the host runtime so plugins can inspect, prepare,
 * and acquire bounded host capabilities without direct coupling to host internals.
 */
interface PluginCapabilityClient {
    fun describe(capabilityId: String): HostCapabilityDescriptor?

    fun listDeclaredCapabilities(): List<HostCapabilityDescriptor>

    fun prepare(capabilityId: String): CapabilityPrepareResult

    fun acquire(
        capabilityId: String,
        accessMode: PluginCapabilityAccessMode = PluginCapabilityAccessMode.OBSERVE
    ): CapabilityAcquireResult

    companion object {
        val NO_OP: PluginCapabilityClient = object : PluginCapabilityClient {
            override fun describe(capabilityId: String): HostCapabilityDescriptor? = null

            override fun listDeclaredCapabilities(): List<HostCapabilityDescriptor> = emptyList()

            override fun prepare(capabilityId: String): CapabilityPrepareResult =
                CapabilityPrepareResult.Failed(
                    reason = PluginCapabilityFailureReason.NOT_INSTALLED,
                    detail = "No capability client bound"
                )

            override fun acquire(
                capabilityId: String,
                accessMode: PluginCapabilityAccessMode
            ): CapabilityAcquireResult = CapabilityAcquireResult.Failed(
                reason = PluginCapabilityFailureReason.NOT_INSTALLED,
                detail = "No capability client bound"
            )
        }
    }
}

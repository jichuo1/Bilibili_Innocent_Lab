// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.bilab.plugin.sponsorblock

import com.bilab.plugin.api.model.CapabilityVersionRange
import com.bilab.plugin.api.model.PluginCapabilityRequirement
import com.bilab.plugin.api.model.PluginManifest
import com.bilab.plugin.api.model.PluginPermission
import com.bilab.plugin.api.model.PluginProcessScope
import com.bilab.plugin.api.model.PluginTier
import com.bilab.plugin.api.spi.BilPlugin
import com.bilab.plugin.api.spi.PluginHostContext
import com.bilab.plugin.api.spi.PluginSession

/**
 * Lightweight `.bilp v2` entrypoint shipped in root `classes.dex`.
 *
 * Keeps HTTP client and JSON parser inside the lazily materialized
 * `host.player.sponsorblock_client` capability DEX so host bootstrap stays near-zero overhead.
 */
class SponsorBlockPluginEntry : BilPlugin {

    override val manifest: PluginManifest = PluginManifest(
        id = "com.bilab.plugin.sponsorblock",
        versionCode = 1,
        versionName = "1.0.0",
        displayName = "商单片段跳过（SponsorBlock）",
        tier = PluginTier.SIGNED_CODE,
        minApiLevel = 2,
        maxApiLevel = 2,
        minHostVersionCode = 1L,
        permissions = setOf(PluginPermission.L1_CONTENT_FILTER),
        entryClass = SponsorBlockPluginEntry::class.java.name,
        requires = listOf(
            PluginCapabilityRequirement(
                capabilityId = "host.player.sponsorblock_client",
                versionRange = CapabilityVersionRange(1, 1)
            )
        ),
        targetProcesses = setOf(PluginProcessScope.MAIN)
    )

    override fun onLoad(host: PluginHostContext): PluginSession = SponsorPluginSession(manifest.id)

    private class SponsorPluginSession(override val pluginId: String) : PluginSession {
        @Volatile
        override var isActive: Boolean = true

        override fun close() {
            isActive = false
        }
    }
}

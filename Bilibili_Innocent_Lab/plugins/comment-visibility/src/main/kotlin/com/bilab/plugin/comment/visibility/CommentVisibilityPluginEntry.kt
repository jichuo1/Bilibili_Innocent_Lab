// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.bilab.plugin.comment.visibility

import com.bilab.plugin.api.model.CapabilityVersionRange
import com.bilab.plugin.api.model.PluginCapabilityAccessMode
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
 * Keeps the HTTP probe client, bounded JSON parser and evidence reducer strictly inside the
 * lazily materialized `host.comment.visibility_evidence` payload DEX so host startup overhead
 * stays near zero.
 */
class CommentVisibilityPluginEntry : BilPlugin {

    override val manifest: PluginManifest = PluginManifest(
        id = PLUGIN_ID,
        versionCode = 1,
        versionName = "1.0.0",
        displayName = "评论可见性核验",
        tier = PluginTier.SIGNED_CODE,
        minApiLevel = 2,
        maxApiLevel = 2,
        minHostVersionCode = 1L,
        permissions = setOf(PluginPermission.L1_CONTENT_FILTER),
        entryClass = CommentVisibilityPluginEntry::class.java.name,
        requires = listOf(
            PluginCapabilityRequirement(
                capabilityId = CAPABILITY_EVIDENCE,
                versionRange = CapabilityVersionRange(1, 1),
                accessMode = PluginCapabilityAccessMode.OBSERVE,
                optional = false
            )
        ),
        targetProcesses = setOf(PluginProcessScope.MAIN)
    )

    override fun onLoad(host: PluginHostContext): PluginSession = Session(manifest.id)

    private class Session(override val pluginId: String) : PluginSession {
        @Volatile
        override var isActive: Boolean = true

        override fun close() {
            isActive = false
        }
    }

    companion object {
        const val PLUGIN_ID = "com.bilab.plugin.comment.visibility"
        const val CAPABILITY_EVIDENCE = "host.comment.visibility_evidence"
    }
}

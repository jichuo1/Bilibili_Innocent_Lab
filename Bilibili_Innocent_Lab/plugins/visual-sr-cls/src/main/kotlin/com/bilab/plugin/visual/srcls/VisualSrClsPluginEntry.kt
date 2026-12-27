// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.bilab.plugin.visual.srcls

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
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Lightweight `.bilp v2` entrypoint shipped in root `classes.dex`.
 *
 * Deliberately holds zero references to classifier SPI, weights, or JNI classes so host process
 * startup triggers zero native extraction or model I/O until Auto SR mode actually activates.
 */
class VisualSrClsPluginEntry : BilPlugin {

    override val manifest: PluginManifest = PluginManifest(
        id = PLUGIN_ID,
        versionCode = VERSION_CODE,
        versionName = VERSION_NAME,
        displayName = DISPLAY_NAME,
        tier = PluginTier.SIGNED_CODE,
        minApiLevel = MIN_API_LEVEL,
        maxApiLevel = MAX_API_LEVEL,
        minHostVersionCode = MIN_HOST_VERSION_CODE,
        permissions = setOf(
            PluginPermission.L2_ADAPT_AND_HOOK,
            PluginPermission.L3_NATIVE_OR_PRIVILEGED
        ),
        entryClass = VisualSrClsPluginEntry::class.java.name,
        requires = listOf(
            PluginCapabilityRequirement(
                capabilityId = CAPABILITY_ID,
                versionRange = CapabilityVersionRange(minVersion = 1, maxVersion = 1),
                accessMode = PluginCapabilityAccessMode.OBSERVE,
                optional = false,
                processes = setOf(PluginProcessScope.MAIN, PluginProcessScope.IJK_SERVICE)
            )
        ),
        targetProcesses = setOf(PluginProcessScope.MAIN, PluginProcessScope.IJK_SERVICE)
    )

    override fun onLoad(host: PluginHostContext): PluginSession = SrClsPluginSession(manifest.id)

    private class SrClsPluginSession(override val pluginId: String) : PluginSession {
        private val active = AtomicBoolean(true)

        override val isActive: Boolean get() = active.get()

        override fun close() {
            active.set(false)
        }
    }

    companion object {
        const val PLUGIN_ID = "com.bilab.plugin.visual.sr_cls"
        const val CAPABILITY_ID = "host.media.visual_sr_cls"
        const val VERSION_CODE = 1
        const val VERSION_NAME = "1.0.0"
        const val DISPLAY_NAME = "Super-Resolution Auto Scene Classifier"
        const val MIN_API_LEVEL = 2
        const val MAX_API_LEVEL = 2
        const val MIN_HOST_VERSION_CODE = 1L
    }
}

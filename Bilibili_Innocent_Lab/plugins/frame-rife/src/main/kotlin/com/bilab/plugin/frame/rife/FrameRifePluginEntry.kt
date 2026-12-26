// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.bilab.plugin.frame.rife

import com.bilab.plugin.api.model.PluginManifest
import com.bilab.plugin.api.model.PluginPermission
import com.bilab.plugin.api.model.PluginProcessScope
import com.bilab.plugin.api.model.PluginTier
import com.bilab.plugin.api.spi.BilPlugin
import com.bilab.plugin.api.spi.PluginHostContext
import com.bilab.plugin.api.spi.PluginSession
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Lightweight entrypoint shipped in root `classes.dex`.
 * Deliberately holds zero references to QCOM or RIFE media classes so process startup triggers zero native extraction.
 */
class FrameRifePluginEntry : BilPlugin {
    override val manifest: PluginManifest = PluginManifest(
        id = "com.bilab.plugin.frame.rife",
        versionCode = 6,
        versionName = "1.1.0",
        displayName = "QCOM & RIFE v4.22 Lite Frame Interpolation",
        tier = PluginTier.SIGNED_CODE,
        permissions = setOf(
            PluginPermission.L2_ADAPT_AND_HOOK,
            PluginPermission.L3_NATIVE_OR_PRIVILEGED
        ),
        entryClass = FrameRifePluginEntry::class.java.name,
        targetProcesses = setOf(PluginProcessScope.MAIN, PluginProcessScope.IJK_SERVICE)
    )

    override fun onLoad(host: PluginHostContext): PluginSession {
        val active = AtomicBoolean(true)
        return object : PluginSession {
            override val pluginId: String = manifest.id
            override val isActive: Boolean get() = active.get()
            override fun close() {
                active.set(false)
            }
        }
    }
}

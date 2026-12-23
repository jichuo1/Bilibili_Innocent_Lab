// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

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
        versionCode = 4,
        versionName = "1.0.3",
        displayName = "QCOM & RIFE v4.6 Frame Interpolation",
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

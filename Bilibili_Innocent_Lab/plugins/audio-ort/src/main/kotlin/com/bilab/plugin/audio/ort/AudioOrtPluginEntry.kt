// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.bilab.plugin.audio.ort

import com.bilab.plugin.api.model.PluginManifest
import com.bilab.plugin.api.model.PluginPermission
import com.bilab.plugin.api.model.PluginProcessScope
import com.bilab.plugin.api.model.PluginTier
import com.bilab.plugin.api.spi.BilPlugin
import com.bilab.plugin.api.spi.PluginHostContext
import com.bilab.plugin.api.spi.PluginSession
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Lightweight plugin entrypoint shipped in root `classes.dex`.
 * Deliberately holds zero references to ONNX Runtime so process startup triggers zero native extraction.
 */
class AudioOrtPluginEntry : BilPlugin {
    override val manifest: PluginManifest = PluginManifest(
        id = "com.bilab.plugin.audio.ort",
        versionCode = 3,
        versionName = "1.0.2",
        displayName = "GTCRN ONNX Runtime Audio Enhancer",
        tier = PluginTier.SIGNED_CODE,
        permissions = setOf(
            PluginPermission.L2_ADAPT_AND_HOOK,
            PluginPermission.L3_NATIVE_OR_PRIVILEGED
        ),
        entryClass = AudioOrtPluginEntry::class.java.name,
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

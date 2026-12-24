// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.bilab.plugin.comment.classifier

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
 * Declarative `.bilp v2` entrypoint for the unified ONNX comment AI classifier runtime.
 *
 * Keeps `classes.dex` free of `ai.onnxruntime.*` classes so host bootstrap stays zero-overhead;
 * actual ONNX Runtime + tokenizers live in the lazily materialized `host.comment.classifier_runtime` capability.
 */
class CommentClassifierPluginEntry : BilPlugin {

    override val manifest: PluginManifest = PluginManifest(
        id = "com.bilab.plugin.comment.classifier",
        versionCode = 6,
        versionName = "1.1.3",
        displayName = "AI 评论分类器运行时（OjinjinNet + MeguvizCAC）",
        tier = PluginTier.SIGNED_CODE,
        minApiLevel = 2,
        maxApiLevel = 2,
        minHostVersionCode = 1L,
        permissions = setOf(
            PluginPermission.L2_ADAPT_AND_HOOK,
            PluginPermission.L3_NATIVE_OR_PRIVILEGED
        ),
        entryClass = CommentClassifierPluginEntry::class.java.name,
        requires = listOf(PluginCapabilityRequirement(
            capabilityId = "host.comment.classifier_runtime",
            versionRange = CapabilityVersionRange(1, 1)
        )),
        targetProcesses = setOf(PluginProcessScope.MAIN)
    )

    override fun onLoad(host: PluginHostContext): PluginSession = ClassifierPluginSession(manifest.id)

    private class ClassifierPluginSession(override val pluginId: String) : PluginSession {
        @Volatile
        override var isActive: Boolean = true

        override fun close() {
            isActive = false
        }
    }
}

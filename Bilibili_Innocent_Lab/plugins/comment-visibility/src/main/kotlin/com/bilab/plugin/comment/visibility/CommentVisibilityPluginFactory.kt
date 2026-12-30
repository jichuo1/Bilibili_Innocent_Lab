// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.bilab.plugin.comment.visibility

import com.bilab.plugin.api.spi.PluginCommentVisibilityClient
import com.bilab.plugin.api.spi.PluginCommentVisibilityFactory

/**
 * Capability factory loaded inside the isolated `host.comment.visibility_evidence` ClassLoader.
 */
class CommentVisibilityPluginFactory : PluginCommentVisibilityFactory {
    override fun open(
        moduleVersion: String,
        settings: Map<String, String>
    ): PluginCommentVisibilityClient = CommentVisibilityProbeClient(
        moduleVersion = moduleVersion,
        settings = settings
    )
}

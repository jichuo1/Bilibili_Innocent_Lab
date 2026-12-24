// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.bilab.plugin.sponsorblock

import com.bilab.plugin.api.spi.PluginSponsorBlockClient
import com.bilab.plugin.api.spi.PluginSponsorBlockFactory

/**
 * Capability factory loaded inside the isolated `host.player.sponsorblock_client` ClassLoader.
 */
class SponsorBlockPluginFactory : PluginSponsorBlockFactory {
    override fun open(
        moduleVersion: String,
        settings: Map<String, String>
    ): PluginSponsorBlockClient = SponsorBlockHttpClient(
        moduleVersion = moduleVersion,
        settings = settings
    )
}

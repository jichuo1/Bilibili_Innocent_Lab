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

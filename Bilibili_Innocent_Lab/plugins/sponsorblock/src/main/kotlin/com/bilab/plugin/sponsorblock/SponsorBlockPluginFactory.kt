// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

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

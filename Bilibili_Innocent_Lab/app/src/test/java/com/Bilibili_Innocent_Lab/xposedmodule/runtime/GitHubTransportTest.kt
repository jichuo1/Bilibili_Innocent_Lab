// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.runtime

import com.Bilibili_Innocent_Lab.xposedmodule.plugin.store.OfficialPluginCatalogConfig
import org.junit.Assert.assertEquals
import org.junit.Test

class GitHubTransportTest {
    @Test
    fun updateAndCatalogMetadataKeepTheSameMirrorOrder() {
        val updateEndpoints = GitHubReleaseChecker.RELEASE_ENDPOINTS
        assertEquals(listOf("GitHub", "gh-proxy.org", "gh-proxy.com"), updateEndpoints.map { it.name })
        assertEquals(updateEndpoints.drop(1).map { it.name },
            OfficialPluginCatalogConfig.CATALOG_ENDPOINTS.drop(2).map { it.name })
    }

    @Test
    fun canaryFollowUpUsesTheRouteThatSuppliedTheRunList() {
        val artifacts = "https://api.github.com/repos/jichuo1/Bilibili_Innocent_Lab/actions/runs/73/artifacts?per_page=20"
        val routes = GitHubReleaseChecker.apiEndpoints(CanaryBuildChecker.RUNS_API)

        assertEquals(listOf(artifacts, "https://gh-proxy.org/$artifacts", "https://gh-proxy.com/$artifacts"),
            routes.map { it.forResource(artifacts).url })
        assertEquals(routes.map { it.readTimeoutMs }, routes.map { it.forResource(artifacts).readTimeoutMs })
    }
}

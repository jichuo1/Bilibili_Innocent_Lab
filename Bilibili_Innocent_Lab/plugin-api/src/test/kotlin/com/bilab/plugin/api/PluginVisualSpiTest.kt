// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.bilab.plugin.api

import com.bilab.plugin.api.spi.PluginVisualEngineCatalog
import com.bilab.plugin.api.spi.VisualCapabilityKind
import com.bilab.plugin.api.spi.VisualCostTier
import com.bilab.plugin.api.spi.VisualEngineDescriptor
import com.bilab.plugin.api.spi.VisualParameterSpec
import com.bilab.plugin.api.spi.VisualSceneTag
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PluginVisualSpiTest {
    @Test
    fun descriptorAndParameterModelsPreserveContract() {
        val builtIn = VisualEngineDescriptor(
            engineId = "core.sr.anime4k_ud_s",
            displayName = "Anime4K Denoise x2 (S)",
            capabilityKind = VisualCapabilityKind.SR,
            sceneTags = setOf(VisualSceneTag.ANIME),
            costTier = VisualCostTier.LIGHT
        )
        assertTrue(builtIn.isBuiltIn)

        val pluginEngine = VisualEngineDescriptor(
            engineId = "plugin.hdr.semantic_gain",
            displayName = "Auto-HDR Semantic Gain",
            capabilityKind = VisualCapabilityKind.HDR,
            sceneTags = setOf(VisualSceneTag.ANIME, VisualSceneTag.LIVE),
            costTier = VisualCostTier.MEDIUM,
            parameters = listOf(
                VisualParameterSpec.Toggle("protect_subtitles", "Anchor white subtitles", true),
                VisualParameterSpec.Choice(
                    key = "output_eotf",
                    label = "Output EOTF",
                    options = listOf(
                        VisualParameterSpec.Choice.Option("pq10", "HDR10 PQ"),
                        VisualParameterSpec.Choice.Option("hlg10", "HLG10")
                    ),
                    defaultValue = "pq10"
                ),
                VisualParameterSpec.IntRange("peak_nits", "Peak brightness", 400, 1000, step = 100, defaultValue = 800)
            ),
            pluginId = "com.bilab.plugin.visual.hdr"
        )
        assertFalse(pluginEngine.isBuiltIn)
        assertEquals(3, pluginEngine.parameters.size)

        val catalog = object : PluginVisualEngineCatalog {
            override fun listEngines(): List<VisualEngineDescriptor> = listOf(pluginEngine)
        }
        assertEquals(listOf(pluginEngine), catalog.listEngines())
    }
}

// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.bilab.plugin.api.spi

/**
 * Capability domain declared by a visual enhancement plugin engine.
 */
enum class VisualCapabilityKind {
    /** Frame interpolation (e.g. QCOM hardware optical flow, RIFE). */
    VFI,
    /** Video super-resolution (built-in GLSL shaders or mobile AI SR plugins). */
    SR,
    /** Automatic SDR-to-HDR inverse tone mapping. */
    HDR
}

/**
 * Content domain where a visual engine is tuned to perform best.
 */
enum class VisualSceneTag {
    ANIME,
    LIVE,
    GENERAL
}

/**
 * Relative GPU/NPU cost bucket used by host UI badges and synergy warnings.
 */
enum class VisualCostTier {
    ULTRA_LIGHT,
    LIGHT,
    MEDIUM,
    HEAVY
}

/**
 * Declarative engine parameter rendered natively by the host unified Visual Enhancement settings UI.
 */
sealed class VisualParameterSpec {
    abstract val key: String
    abstract val label: String

    data class Toggle(
        override val key: String,
        override val label: String,
        val defaultValue: Boolean
    ) : VisualParameterSpec()

    data class Choice(
        override val key: String,
        override val label: String,
        val options: List<Option>,
        val defaultValue: String
    ) : VisualParameterSpec() {
        data class Option(val value: String, val label: String)
    }

    data class IntRange(
        override val key: String,
        override val label: String,
        val min: Int,
        val max: Int,
        val step: Int = 1,
        val defaultValue: Int
    ) : VisualParameterSpec()
}

/**
 * Self-describing metadata for a visual processing engine (Scheme C descriptor SPI).
 * Host core merges built-in engines with plugin-provided descriptors into one unified selector,
 * automatically falling back to built-in defaults when a plugin is absent or disabled.
 */
data class VisualEngineDescriptor(
    val engineId: String,
    val displayName: String,
    val capabilityKind: VisualCapabilityKind,
    val sceneTags: Set<VisualSceneTag> = setOf(VisualSceneTag.GENERAL),
    val costTier: VisualCostTier = VisualCostTier.LIGHT,
    val parameters: List<VisualParameterSpec> = emptyList(),
    val pluginId: String? = null
) {
    val isBuiltIn: Boolean get() = pluginId == null
}

/**
 * Optional SPI implemented by visual enhancement plugins to publish available engines
 * into the host's unified Visual Enhancement settings surface without host hardcoding.
 */
interface PluginVisualEngineCatalog {
    fun listEngines(): List<VisualEngineDescriptor>
}

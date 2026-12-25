// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.visual

/**
 * Pure-GLSL super-resolution algorithm preset built into the core module (< 50 KB, zero native `.so`).
 */
internal enum class VisualSrMode(val wireValue: String) {
    /** MIT Anime4K v4.0.1 Upscale+Denoise CNN x2 (S): 5 passes, ~2.96 ms @ 540p->1080p on Adreno 650. */
    ANIME("anime"),
    /** MIT AMD FidelityFX FSR 1.0 (EASU + configurable soft RCAS): 2 passes, ~2.91 ms on Adreno 650. */
    LIVE("live");

    companion object {
        const val DEFAULT_WIRE_VALUE = "anime"
        val ALLOWED_STORAGE_VALUES: Set<String> = entries.mapTo(linkedSetOf()) { it.wireValue }

        fun fromWire(value: String?): VisualSrMode =
            entries.firstOrNull { it.wireValue.equals(value?.trim(), ignoreCase = true) } ?: ANIME
    }
}

/**
 * Single-pass temporal anti-flicker stabilizer (`T1-Fast`: 5-tap cross YCoCg variance clipping +
 * low-res source frame motion gate, ~1.26 ms @ 1080p on Adreno 650).
 */
internal enum class VisualAntiFlickerMode(
    val wireValue: String,
    val alphaMax: Float,
    val varianceGamma: Float,
    val motionSigma: Float
) {
    OFF("off", alphaMax = 0f, varianceGamma = 1.0f, motionSigma = 0.025f),
    STANDARD("standard", alphaMax = 0.55f, varianceGamma = 1.0f, motionSigma = 0.025f),
    STRONG("strong", alphaMax = 0.75f, varianceGamma = 1.25f, motionSigma = 0.030f);

    val enabled: Boolean get() = this != OFF

    companion object {
        const val DEFAULT_WIRE_VALUE = "standard"
        val ALLOWED_STORAGE_VALUES: Set<String> = entries.mapTo(linkedSetOf()) { it.wireValue }

        fun fromWire(value: String?): VisualAntiFlickerMode =
            entries.firstOrNull { it.wireValue.equals(value?.trim(), ignoreCase = true) } ?: STANDARD
    }
}

/**
 * Immutable runtime configuration for built-in core super-resolution + temporal anti-flicker.
 */
internal data class VisualSrConfig(
    val enabled: Boolean = false,
    val mode: VisualSrMode = VisualSrMode.ANIME,
    val antiFlicker: VisualAntiFlickerMode = VisualAntiFlickerMode.STANDARD,
    /** RCAS sharpening level for [VisualSrMode.LIVE] (`0` = EASU only, `35` = soft default, `100` = max). */
    val sharpness: Int = DEFAULT_SHARPNESS,
    /**
     * Enables dedicated 1080p enhancement (default `true`):
     * - Anime: `Restore_CNN_S + Clamp_Highlights` (+ `FSR1 EASU` when scaling to 1.5K/2K)
     * - Live: single-pass `FSR1 RCAS` at 1x native 1080p (and `EASU + RCAS` when scaling to 1.5K/2K)
     */
    val enhance1080p: Boolean = DEFAULT_ENHANCE_1080P
) {
    val clampedSharpness: Int get() = sharpness.coerceIn(MIN_SHARPNESS, MAX_SHARPNESS)

    /** Whether FSR1 should execute the second RCAS sharpening pass after EASU. */
    val rcasEnabled: Boolean get() = mode == VisualSrMode.LIVE && clampedSharpness > 0

    /**
     * Maps user sharpness (`0..100`) to AMD RCAS lobe scale (`0.0..0.87055`).
     * Default `35` maps to ~0.48 (gentler than stock 0.87 so compressed Bilibili streams do not shimmer).
     */
    fun rcasLobeScale(): Float {
        val s = clampedSharpness
        if (s <= 0) return 0f
        val t = s / 100f
        return (0.20f + 0.67055f * t).coerceIn(0f, 0.87055f)
    }

    companion object {
        const val MIN_SHARPNESS = 0
        const val MAX_SHARPNESS = 100
        const val DEFAULT_SHARPNESS = 35
        const val DEFAULT_ENHANCE_1080P = true
        val SHARPNESS_PRESETS: Set<Int> = setOf(0, 20, 35, 55, 75, 100)
        val DISABLED = VisualSrConfig(enabled = false)
    }
}

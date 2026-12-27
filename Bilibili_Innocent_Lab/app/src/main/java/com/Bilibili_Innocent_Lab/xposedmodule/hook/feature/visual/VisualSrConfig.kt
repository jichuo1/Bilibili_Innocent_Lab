// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.visual

/**
 * Concrete spatial scene branch executed for a given frame.
 */
internal enum class VisualSrScene(val wireValue: String) {
    ANIME("anime"),
    LIVE("live")
}

/**
 * User-facing scene selection mode (`画面类型`).
 * - [AUTO]: Default. Starts safely in live-action mode and classifies frames asynchronously at 2 Hz.
 * - [ANIME]: Always runs the anime enhancement branch (zero classifier CPU/memory overhead).
 * - [LIVE]: Always runs the live-action enhancement branch (zero classifier CPU/memory overhead).
 */
internal enum class VisualSrMode(val wireValue: String) {
    AUTO("auto"),
    ANIME("anime"),
    LIVE("live");

    companion object {
        const val DEFAULT_WIRE_VALUE = "auto"
        val ALLOWED_STORAGE_VALUES: Set<String> = entries.mapTo(linkedSetOf()) { it.wireValue }

        fun fromWire(value: String?): VisualSrMode =
            entries.firstOrNull { it.wireValue.equals(value?.trim(), ignoreCase = true) } ?: AUTO
    }
}

/**
 * User-facing quality preference (`画质偏好`) controlling anime <=900p CNN tier.
 * - [BALANCED]: Default. `CuNNy-fast-DS` (3-MRT, ultra-low GPU load & power).
 * - [QUALITY]: `ArtCNN-C4F16-DS` (split 2-MRT, sharpest anime line reconstruction on capable GPUs).
 */
internal enum class VisualSrQualityTier(val wireValue: String) {
    BALANCED("balanced"),
    QUALITY("quality");

    companion object {
        const val DEFAULT_WIRE_VALUE = "balanced"
        val ALLOWED_STORAGE_VALUES: Set<String> = entries.mapTo(linkedSetOf()) { it.wireValue }

        fun fromWire(value: String?): VisualSrQualityTier =
            entries.firstOrNull { it.wireValue.equals(value?.trim(), ignoreCase = true) } ?: BALANCED
    }
}

/**
 * Built-in single-pass temporal anti-flicker stabilizer parameters (`T1-Fast`: 5-tap cross YCoCg
 * variance clipping + low-res source motion gate, always enabled in v1.2 at standard strength).
 */
internal enum class VisualAntiFlickerMode(
    val wireValue: String,
    val alphaMax: Float,
    val varianceGamma: Float,
    val motionSigma: Float
) {
    OFF("off", alphaMax = 0f, varianceGamma = 1.0f, motionSigma = 0.025f),
    STANDARD("standard", alphaMax = 0.55f, varianceGamma = 1.0f, motionSigma = 0.025f);

    val enabled: Boolean get() = this != OFF
}

/**
 * Immutable runtime configuration for built-in core super-resolution v1.2 + real-time Auto scene routing.
 *
 * UI exposes strictly 1 switch ([enabled]) + 2 selectors ([qualityTier], [mode]).
 * `T1-Fast` anti-flicker (`STANDARD`), `1080p` enhancement (`true`), and soft-tuned MWSR gains
 * are internalized as always-on defaults.
 */
internal data class VisualSrConfig(
    val enabled: Boolean = false,
    val mode: VisualSrMode = VisualSrMode.AUTO,
    val qualityTier: VisualSrQualityTier = VisualSrQualityTier.BALANCED
) {
    val antiFlicker: VisualAntiFlickerMode get() = VisualAntiFlickerMode.STANDARD
    val enhance1080p: Boolean get() = true

    companion object {
        val DISABLED = VisualSrConfig(enabled = false)
    }
}

// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.visual

import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.interpolation.FrameMediaPolicy

/**
 * Where Auto HDR activates on the main video player (`生效场景`).
 * - [FULLSCREEN_ONLY]: Default. Activates in landscape or vertical fullscreen; keeps portrait
 *   half-screen and PiP/mini windows pure SDR so white comment sections never dim or gray out.
 * - [ALL]: Activates in both fullscreen and portrait half-screen (half-screen uses a conservative
 *   headroom cap to reduce white UI dimming).
 */
internal enum class VisualHdrScope(val wireValue: String) {
    FULLSCREEN_ONLY("fullscreen"),
    ALL("all");

    companion object {
        const val DEFAULT_WIRE_VALUE = "fullscreen"
        val ALLOWED_STORAGE_VALUES: Set<String> = entries.mapTo(linkedSetOf()) { it.wireValue }

        fun fromWire(value: String?): VisualHdrScope =
            entries.firstOrNull { it.wireValue.equals(value?.trim(), ignoreCase = true) } ?: FULLSCREEN_ONLY
    }
}

internal enum class VisualHdrTransfer(val wireLabel: String) {
    PQ10("pq10"),
    HLG10("hlg10")
}

/**
 * User-facing highlight expansion strength (`增强强度`).
 */
internal enum class VisualHdrStrength(
    val wireValue: String,
    val maxBoost: Float,
    val fullscreenHeadroom: Float,
    val halfScreenHeadroom: Float
) {
    GENTLE(
        wireValue = "gentle",
        maxBoost = 0.65f,
        fullscreenHeadroom = 3.0f,
        halfScreenHeadroom = 1.40f
    ),
    STANDARD(
        wireValue = "standard",
        maxBoost = 1.00f,
        fullscreenHeadroom = 5.0f,
        halfScreenHeadroom = 1.80f
    ),
    VIVID(
        wireValue = "vivid",
        maxBoost = 1.35f,
        fullscreenHeadroom = 8.0f,
        halfScreenHeadroom = 2.30f
    );

    companion object {
        const val DEFAULT_WIRE_VALUE = "standard"
        val ALLOWED_STORAGE_VALUES: Set<String> = entries.mapTo(linkedSetOf()) { it.wireValue }

        fun fromWire(value: String?): VisualHdrStrength =
            entries.firstOrNull { it.wireValue.equals(value?.trim(), ignoreCase = true) } ?: STANDARD
    }
}

/**
 * Immutable runtime configuration for built-in Auto HDR (Phase 1: 10-bit PQ10 with SMPTE ST 2086
 * & CTA-861.3 static metadata and HLG10 fallback).
 */
internal data class VisualHdrConfig(
    val enabled: Boolean = false,
    val scope: VisualHdrScope = VisualHdrScope.FULLSCREEN_ONLY,
    val strength: VisualHdrStrength = VisualHdrStrength.STANDARD
) {
    companion object {
        val DISABLED = VisualHdrConfig(enabled = false)
    }
}

/**
 * Pure-JVM policy for Auto HDR eligibility, fullscreen vs portrait half-screen / PiP detection,
 * low-brightness OLED-safe attenuation, and SurfaceView HDR headroom budgeting.
 */
internal object VisualHdrPolicy {
    const val LOW_BRIGHTNESS_KNEE = 0.06f
    const val MIN_LOW_BRIGHTNESS_SCALE = 0.45f
    const val HALF_SCREEN_BOOST_SCALE = 0.55f
    const val PORTRAIT_FULLSCREEN_HEIGHT_RATIO = 0.65f
    const val PORTRAIT_FULLSCREEN_MIN_WIDTH_RATIO = 0.50f
    const val LANDSCAPE_FULLSCREEN_LONG_RATIO = 0.75f
    const val LANDSCAPE_FULLSCREEN_SHORT_RATIO = 0.80f
    const val MAX_TEMPORAL_GAP_NS = 250_000_000L

    /**
     * Rejects DRM/protected, secure, tunneled, or native HDR (PQ/HLG/Dolby Vision/BT.2020/10-bit+)
     * streams so native HDR videos always pass straight through untouched.
     */
    fun isStreamEligible(
        signal: FrameMediaPolicy.Signal,
        decoded: FrameMediaPolicy.Signal,
        protectedContent: Boolean,
        secureDecoder: Boolean,
        tunneled: Boolean
    ): Boolean = VisualSrPolicy.isStreamEligible(signal, decoded, protectedContent, secureDecoder, tunneled)

    /**
     * Distinguishes fullscreen playback (landscape fullscreen of 4:3/16:9/21:9/9:16 ratios, or tall
     * vertical fullscreen) from portrait half-screen and small PiP / floating mini windows.
     */
    fun isFullscreenExtent(
        outWidth: Int,
        outHeight: Int,
        displayWidth: Int,
        displayHeight: Int,
        isLandscapeDisplay: Boolean
    ): Boolean {
        if (outWidth <= 0 || outHeight <= 0) return false
        if (displayWidth <= 0 || displayHeight <= 0) {
            return isLandscapeDisplay || (outWidth > outHeight && outWidth >= 1400)
        }
        val longDisp = maxOf(displayWidth, displayHeight).toFloat()
        val shortDisp = minOf(displayWidth, displayHeight).toFloat()
        if (isLandscapeDisplay) {
            val w = outWidth.toFloat()
            val h = outHeight.toFloat()
            // Accepts 21:9 (fills horizontal long edge) and 16:9/4:3/9:16 letterboxed fullscreen
            // (fills vertical short edge), while rejecting landscape PiP, split-screen tiles, and
            // narrow sidebars/strips.
            val fillsLongOrShortEdge = w >= longDisp * LANDSCAPE_FULLSCREEN_LONG_RATIO ||
                h >= shortDisp * LANDSCAPE_FULLSCREEN_SHORT_RATIO
            val notNarrowSliver = w >= shortDisp * 0.40f && h >= shortDisp * 0.35f
            return fillsLongOrShortEdge && notNarrowSliver
        }
        return outHeight.toFloat() >= longDisp * PORTRAIT_FULLSCREEN_HEIGHT_RATIO &&
            outWidth.toFloat() >= shortDisp * PORTRAIT_FULLSCREEN_MIN_WIDTH_RATIO
    }

    /**
     * Whether the EGL window surface should currently present an HDR colorspace (`BT2020_PQ` or
     * `BT2020_HLG`) rather than staying in pure SDR to avoid HBM / white comment section dimming.
     */
    fun shouldPresentHdrSurface(
        config: VisualHdrConfig,
        isFullscreen: Boolean,
        hardwareHdrSupported: Boolean,
        isDirectSurfaceView: Boolean
    ): Boolean {
        if (!config.enabled || !hardwareHdrSupported || !isDirectSurfaceView) return false
        return when (config.scope) {
            VisualHdrScope.FULLSCREEN_ONLY -> isFullscreen
            VisualHdrScope.ALL -> true
        }
    }

    /**
     * Computes effective highlight expansion boost in `[0.0, 1.35]`, incorporating half-screen
     * restraint, low-brightness OLED/eye-safety tapering, and live display `hdrSdrRatio` limits.
     */
    fun effectiveBoost(
        config: VisualHdrConfig,
        isFullscreen: Boolean,
        screenBrightness01: Float = -1f,
        hdrSdrRatio: Float = Float.NaN
    ): Float {
        if (!config.enabled) return 0f
        if (!isFullscreen && config.scope == VisualHdrScope.FULLSCREEN_ONLY) return 0f

        var boost = config.strength.maxBoost * if (isFullscreen) 1.0f else HALF_SCREEN_BOOST_SCALE
        if (screenBrightness01.isFinite() && screenBrightness01 >= 0f && screenBrightness01 < LOW_BRIGHTNESS_KNEE) {
            val t = (screenBrightness01 / LOW_BRIGHTNESS_KNEE).coerceIn(0f, 1f)
            val lowScale = MIN_LOW_BRIGHTNESS_SCALE + (1f - MIN_LOW_BRIGHTNESS_SCALE) * t
            boost *= lowScale
        }
        if (hdrSdrRatio.isFinite() && hdrSdrRatio > 1.05f) {
            val headroomFactor = ((hdrSdrRatio - 1.0f) / 2.2f).coerceIn(0.65f, 1.15f)
            boost = minOf(boost, config.strength.maxBoost * headroomFactor)
        }
        return if (boost.isFinite()) boost.coerceIn(0f, 1.35f) else 0f
    }

    /**
     * Adaptive diffuse-white scene-linear anchor for the `HLG10` fallback path:
     * - When live `hdrSdrRatio >= 2.5x`, uses standard ITU-R BT.2408 `75% HLG` (`0.26496`).
     * - When `hdrSdrRatio` is unavailable (`NaN`) or near `1.0x`, lifts diffuse white to `0.48`.
     */
    fun hlgDiffuseWhiteAnchor(hdrSdrRatio: Float): Float {
        if (!hdrSdrRatio.isFinite() || hdrSdrRatio <= 1.15f) return 0.48f
        if (hdrSdrRatio >= 2.50f) return 0.26496f
        val t = ((hdrSdrRatio - 1.15f) / (2.50f - 1.15f)).coerceIn(0f, 1f)
        return 0.48f + (0.26496f - 0.48f) * t
    }

    /**
     * Target `SurfaceView.setDesiredHdrHeadroom()` value (API 35+).
     * Returns `1.0f` when HDR is inactive so SurfaceFlinger does not boost panel HBM.
     */
    fun desiredHeadroom(
        config: VisualHdrConfig,
        isFullscreen: Boolean,
        screenBrightness01: Float = -1f
    ): Float {
        if (!config.enabled) return 1.0f
        if (!isFullscreen && config.scope == VisualHdrScope.FULLSCREEN_ONLY) return 1.0f
        val base = (if (isFullscreen) config.strength.fullscreenHeadroom else config.strength.halfScreenHeadroom)
            .let { if (it.isFinite()) it.coerceAtLeast(1.0f) else 1.0f }
        if (screenBrightness01.isFinite() && screenBrightness01 >= 0f && screenBrightness01 < LOW_BRIGHTNESS_KNEE) {
            val t = (screenBrightness01 / LOW_BRIGHTNESS_KNEE).coerceIn(0f, 1f)
            val reduced = 1.0f + (base - 1.0f) * (0.50f + 0.50f * t)
            return reduced.coerceIn(1.0f, base)
        }
        return base
    }

    fun shouldResetTemporalState(
        hasHistory: Boolean,
        prevPtsNs: Long,
        currPtsNs: Long
    ): Boolean {
        if (!hasHistory) return true
        if (prevPtsNs == Long.MIN_VALUE || currPtsNs == Long.MIN_VALUE) return true
        val delta = currPtsNs - prevPtsNs
        return delta <= 0L || delta > MAX_TEMPORAL_GAP_NS
    }
}

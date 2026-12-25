// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.visual

import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.interpolation.FrameMediaPolicy
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.interpolation.OFFICIAL_RIFE_PLUGIN_ID
import com.bilab.plugin.api.spi.VisualCapabilityKind
import com.bilab.plugin.api.spi.VisualCostTier
import com.bilab.plugin.api.spi.VisualEngineDescriptor
import com.bilab.plugin.api.spi.VisualSceneTag
import kotlin.math.abs

/**
 * Pure-JVM decision policy for built-in super-resolution trigger thresholds,
 * temporal history resets, and SDR/DRM stream safety checks.
 */
internal object VisualSrPolicy {
    /** Only run super-resolution when the display surface enlarges the source by at least 15%. */
    const val UPSCALE_RATIO_THRESHOLD = 1.15f
    const val MIN_DIMENSION = 64
    const val MAX_SOURCE_WIDTH = 3840
    const val MAX_SOURCE_HEIGHT = 2160
    const val MAX_OUTPUT_DIMENSION = 4096
    /** Reset temporal history when timestamp jumps backward or skips more than 250 ms (seek/pause/cut). */
    const val MAX_TEMPORAL_GAP_NS = 250_000_000L

    fun shouldUpscale(srcWidth: Int, srcHeight: Int, outWidth: Int, outHeight: Int): Boolean {
        if (srcWidth !in MIN_DIMENSION..MAX_SOURCE_WIDTH || srcHeight !in MIN_DIMENSION..MAX_SOURCE_HEIGHT) return false
        if (outWidth !in MIN_DIMENSION..MAX_OUTPUT_DIMENSION || outHeight !in MIN_DIMENSION..MAX_OUTPUT_DIMENSION) return false
        val scaleX = outWidth.toFloat() / srcWidth.toFloat()
        val scaleY = outHeight.toFloat() / srcHeight.toFloat()
        return maxOf(scaleX, scaleY) >= UPSCALE_RATIO_THRESHOLD
    }

    fun shouldResetHistory(
        hasHistory: Boolean,
        prevPtsNs: Long,
        currPtsNs: Long,
        prevSrcW: Int,
        prevSrcH: Int,
        srcW: Int,
        srcH: Int,
        prevOutW: Int,
        prevOutH: Int,
        outW: Int,
        outH: Int
    ): Boolean {
        if (!hasHistory) return true
        if (prevSrcW != srcW || prevSrcH != srcH || prevOutW != outW || prevOutH != outH) return true
        if (prevPtsNs == Long.MIN_VALUE || currPtsNs == Long.MIN_VALUE) return true
        val delta = currPtsNs - prevPtsNs
        if (delta <= 0L || delta > MAX_TEMPORAL_GAP_NS) return true
        return false
    }

    /**
     * Rejects DRM/protected, secure, tunneled, or HDR (10-bit PQ/HLG/BT.2020) streams
     * so built-in 8-bit SDR super-resolution never breaks protected playback or downgrades native HDR.
     */
    fun isStreamEligible(
        signal: FrameMediaPolicy.Signal,
        decoded: FrameMediaPolicy.Signal,
        protectedContent: Boolean,
        secureDecoder: Boolean,
        tunneled: Boolean
    ): Boolean {
        if (protectedContent || secureDecoder || tunneled) return false
        if (isHdrOrHighBitDepth(signal) || isHdrOrHighBitDepth(decoded)) return false
        return true
    }

    private fun isHdrOrHighBitDepth(s: FrameMediaPolicy.Signal): Boolean {
        if (s.transfer == FrameMediaPolicy.Transfer.PQ || s.transfer == FrameMediaPolicy.Transfer.HLG) return true
        if (s.standard == FrameMediaPolicy.Standard.BT2020) return true
        if (s.hdrStatic == FrameMediaPolicy.Evidence.YES || s.hdrDynamic == FrameMediaPolicy.Evidence.YES) return true
        if ((s.bitDepth ?: 8) > 8) return true
        return false
    }

    /**
     * Returns true when Anime4K's 2x depth-to-space pass can write directly to the target display extent
     * without an extra downscale pass.
     */
    fun anime4kOutputExtent(srcWidth: Int, srcHeight: Int, outWidth: Int, outHeight: Int): Pair<Int, Int> {
        val maxW = (srcWidth * 2).coerceAtMost(MAX_OUTPUT_DIMENSION)
        val maxH = (srcHeight * 2).coerceAtMost(MAX_OUTPUT_DIMENSION)
        val w = outWidth.coerceIn(MIN_DIMENSION, maxW)
        val h = outHeight.coerceIn(MIN_DIMENSION, maxH)
        return w to h
    }

    fun isAspectAligned(srcWidth: Int, srcHeight: Int, outWidth: Int, outHeight: Int): Boolean {
        if (srcWidth <= 0 || srcHeight <= 0 || outWidth <= 0 || outHeight <= 0) return false
        val srcRatio = srcWidth.toFloat() / srcHeight.toFloat()
        val outRatio = outWidth.toFloat() / outHeight.toFloat()
        return abs(srcRatio - outRatio) <= 0.15f * maxOf(srcRatio, outRatio)
    }

    /**
     * Computes the upscaled buffer extent `(width, height)` when rendering into an offscreen
     * host compositor `SurfaceTexture` (e.g. Bilibili 9.x `tv.danmaku.render.core`), capped at
     * 2x the source resolution and within the physical display bounds while preserving aspect ratio.
     * Returns `null` when the source already fills the display (1080p/4K passthrough).
     */
    fun surfaceTextureTargetExtent(
        srcWidth: Int,
        srcHeight: Int,
        displayWidth: Int,
        displayHeight: Int
    ): Pair<Int, Int>? {
        if (srcWidth !in MIN_DIMENSION..MAX_SOURCE_WIDTH || srcHeight !in MIN_DIMENSION..MAX_SOURCE_HEIGHT) return null
        if (displayWidth <= 0 || displayHeight <= 0) return null
        val longDisplay = maxOf(displayWidth, displayHeight).coerceAtMost(MAX_OUTPUT_DIMENSION)
        val shortDisplay = minOf(displayWidth, displayHeight).coerceAtMost(MAX_OUTPUT_DIMENSION)
        val isLandscape = srcWidth >= srcHeight
        val maxW = if (isLandscape) longDisplay else shortDisplay
        val maxH = if (isLandscape) shortDisplay else longDisplay
        val fitScale = minOf(maxW.toFloat() / srcWidth.toFloat(), maxH.toFloat() / srcHeight.toFloat())
        val targetScale = minOf(2.0f, fitScale)
        if (targetScale < UPSCALE_RATIO_THRESHOLD) return null
        val outW = ((srcWidth * targetScale).toInt() and 1.inv()).coerceIn(MIN_DIMENSION, MAX_OUTPUT_DIMENSION)
        val outH = ((srcHeight * targetScale).toInt() and 1.inv()).coerceIn(MIN_DIMENSION, MAX_OUTPUT_DIMENSION)
        return if (shouldUpscale(srcWidth, srcHeight, outW, outH)) outW to outH else null
    }
}

/**
 * Scheme C unified visual engine catalog combining built-in core GLSL engines with
 * dynamically discovered plugin descriptors, providing automatic core fallback.
 */
internal object VisualEnhancementRegistry {
    const val ENGINE_CORE_SR_ANIME4K_S = "core.sr.anime4k_ud_s"
    const val ENGINE_CORE_SR_FSR1 = "core.sr.fsr1"
    const val ENGINE_PLUGIN_VFI_QCOM = "plugin.vfi.qcom"
    const val ENGINE_PLUGIN_VFI_RIFE = "plugin.vfi.rife"

    val builtInEngines: List<VisualEngineDescriptor> = listOf(
        VisualEngineDescriptor(
            engineId = ENGINE_CORE_SR_ANIME4K_S,
            displayName = "Anime4K Denoise x2 (S)",
            capabilityKind = VisualCapabilityKind.SR,
            sceneTags = setOf(VisualSceneTag.ANIME),
            costTier = VisualCostTier.LIGHT
        ),
        VisualEngineDescriptor(
            engineId = ENGINE_CORE_SR_FSR1,
            displayName = "AMD FSR 1.0 (EASU + RCAS)",
            capabilityKind = VisualCapabilityKind.SR,
            sceneTags = setOf(VisualSceneTag.LIVE, VisualSceneTag.GENERAL),
            costTier = VisualCostTier.LIGHT
        )
    )

    fun pluginVfiDescriptors(qcomAvailable: Boolean, rifeAvailable: Boolean): List<VisualEngineDescriptor> = buildList {
        if (qcomAvailable) {
            add(
                VisualEngineDescriptor(
                    engineId = ENGINE_PLUGIN_VFI_QCOM,
                    displayName = "QCOM Hardware Motion",
                    capabilityKind = VisualCapabilityKind.VFI,
                    sceneTags = setOf(VisualSceneTag.GENERAL),
                    costTier = VisualCostTier.LIGHT,
                    pluginId = OFFICIAL_RIFE_PLUGIN_ID
                )
            )
        }
        if (rifeAvailable) {
            add(
                VisualEngineDescriptor(
                    engineId = ENGINE_PLUGIN_VFI_RIFE,
                    displayName = "RIFE Neural Interpolation",
                    capabilityKind = VisualCapabilityKind.VFI,
                    sceneTags = setOf(VisualSceneTag.ANIME, VisualSceneTag.LIVE),
                    costTier = VisualCostTier.HEAVY,
                    pluginId = OFFICIAL_RIFE_PLUGIN_ID
                )
            )
        }
    }

    /**
     * Merges built-in and plugin descriptors (deduplicated by `engineId`, built-ins first).
     */
    fun merge(pluginEngines: List<VisualEngineDescriptor>): List<VisualEngineDescriptor> {
        val merged = LinkedHashMap<String, VisualEngineDescriptor>()
        builtInEngines.forEach { merged[it.engineId] = it }
        pluginEngines.forEach { descriptor ->
            if (descriptor.engineId !in merged) merged[descriptor.engineId] = descriptor
        }
        return merged.values.toList()
    }

    /**
     * Resolves a saved engine ID for a capability, gracefully falling back to the built-in default
     * when a previously selected plugin engine is missing or disabled.
     */
    fun resolveOrFallback(
        selectedEngineId: String?,
        kind: VisualCapabilityKind,
        available: List<VisualEngineDescriptor>
    ): VisualEngineDescriptor? {
        val matchingKind = available.filter { it.capabilityKind == kind }
        if (matchingKind.isEmpty()) return null
        if (!selectedEngineId.isNullOrBlank()) {
            matchingKind.firstOrNull { it.engineId == selectedEngineId }?.let { return it }
        }
        return matchingKind.firstOrNull { it.isBuiltIn } ?: matchingKind.first()
    }
}

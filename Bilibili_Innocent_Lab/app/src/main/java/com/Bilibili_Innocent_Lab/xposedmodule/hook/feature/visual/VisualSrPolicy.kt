// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.visual

import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.interpolation.FrameMediaPolicy
import java.util.Locale
import kotlin.math.abs

/**
 * Spatial execution plan resolved per frame from source/output extents, scene classification,
 * and quality tier (v1.2).
 */
internal enum class VisualSrExecutionPlan {
    /** Pass through untouched (>=1440p/4K, downscale, or portrait mini-window). */
    PASSTHROUGH,
    /** Anime <=900p Balanced: CuNNy-fast-DS (3-MRT 4-pass conv + 4-tap 2x subpixel bilinear D2S). */
    UPSCALE_ANIME_CUNNY,
    /** Anime <=900p Quality: ArtCNN-C4F16-DS (split 2-MRT 14-pass conv with skip + 4-tap 2x subpixel bilinear D2S). */
    UPSCALE_ANIME_ARTCNN,
    /** Anime 1080p native 1x: Anime4K Restore CNN (S) + fused 5x5 Clamp_Highlights. */
    ENHANCE_ANIME_1X,
    /** Anime 1080p -> 1.5K/2K: Anime4K Restore CNN (S) + Clamp_Highlights chained into soft MWSR. */
    ENHANCE_ANIME_MWSR,
    /** Live-action <=1080p -> 1.5K/2K: single-pass soft-tuned MWSR directional upscaler. */
    UPSCALE_LIVE_MWSR,
    /** Live-action 1080p native 1x: single-pass 5-tap cross clamped MWSR sharpener (30%). */
    ENHANCE_LIVE_MWSR_1X
}

/**
 * Pure-JVM decision policy for built-in super-resolution v1.2 trigger thresholds,
 * 1080p enhancement routing, temporal history resets, and SDR/DRM stream safety checks.
 */
internal object VisualSrPolicy {
    /** Upscale whenever the display enlarges the source by at least 10% (covers 1080p -> 1220p 1.5K = 1.13x). */
    const val UPSCALE_RATIO_THRESHOLD = 1.10f
    /** Minimum output/source scale for 1x 1080p enhancement so portrait mini-windows stay passthrough. */
    const val SAME_RES_MIN_RATIO = 0.95f
    const val ENHANCE_1080P_MIN_LONG = 1400
    const val ENHANCE_1080P_MAX_LONG = 2100
    const val ENHANCE_1080P_MIN_SHORT = 960
    const val ENHANCE_1080P_CINEMA_MIN_LONG = 1800
    const val ENHANCE_1080P_CINEMA_MIN_SHORT = 760
    const val ENHANCE_1080P_MAX_SHORT = 1200
    const val MIN_DIMENSION = 64
    const val MAX_SOURCE_WIDTH = 3840
    const val MAX_SOURCE_HEIGHT = 2160
    const val MAX_OUTPUT_DIMENSION = 4096
    /** Reset temporal history when timestamp jumps backward or skips more than 250 ms (seek/pause/cut). */
    const val MAX_TEMPORAL_GAP_NS = 250_000_000L

    fun shouldUpscale(srcWidth: Int, srcHeight: Int, outWidth: Int, outHeight: Int): Boolean {
        if (!validExtents(srcWidth, srcHeight, outWidth, outHeight)) return false
        val scaleX = outWidth.toFloat() / srcWidth.toFloat()
        val scaleY = outHeight.toFloat() / srcHeight.toFloat()
        return maxOf(scaleX, scaleY) >= UPSCALE_RATIO_THRESHOLD && minOf(scaleX, scaleY) >= SAME_RES_MIN_RATIO
    }

    /**
     * Identifies native high-resolution streams (>=1440p / 4K in either landscape or portrait
     * orientation) that must stay zero-overhead native passthrough even when display bounds are unknown.
     */
    fun isNativeHighResSource(srcWidth: Int, srcHeight: Int): Boolean {
        if (srcWidth <= 0 || srcHeight <= 0) return false
        val longEdge = maxOf(srcWidth, srcHeight)
        val shortEdge = minOf(srcWidth, srcHeight)
        return longEdge > ENHANCE_1080P_MAX_LONG || shortEdge > ENHANCE_1080P_MAX_SHORT
    }

    /**
     * Identifies 1080p-class streams (standard 1920x1080, cinema 1920x800, 4:3 1440x1080, portrait 1080x1920)
     * while routing <=900p (including 1600x900, 1280x720, 960x540, 856x480) to the 2x CNN domain
     * and keeping >=1440p/4K as zero-overhead native passthrough.
     */
    fun is1080pClassSource(srcWidth: Int, srcHeight: Int): Boolean {
        val longEdge = maxOf(srcWidth, srcHeight)
        val shortEdge = minOf(srcWidth, srcHeight)
        if (longEdge !in ENHANCE_1080P_MIN_LONG..ENHANCE_1080P_MAX_LONG || shortEdge > ENHANCE_1080P_MAX_SHORT) {
            return false
        }
        return shortEdge >= ENHANCE_1080P_MIN_SHORT ||
            (longEdge >= ENHANCE_1080P_CINEMA_MIN_LONG && shortEdge >= ENHANCE_1080P_CINEMA_MIN_SHORT)
    }

    /**
     * Resolves the exact spatial execution plan for the current frame dimensions, resolved scene
     * (`ANIME` or `LIVE`), and quality tier.
     */
    fun resolvePlan(
        srcWidth: Int,
        srcHeight: Int,
        outWidth: Int,
        outHeight: Int,
        config: VisualSrConfig,
        resolvedScene: VisualSrScene = defaultSceneFor(config.mode)
    ): VisualSrExecutionPlan {
        if (!config.enabled || !validExtents(srcWidth, srcHeight, outWidth, outHeight)) {
            return VisualSrExecutionPlan.PASSTHROUGH
        }
        if (isNativeHighResSource(srcWidth, srcHeight)) {
            return VisualSrExecutionPlan.PASSTHROUGH
        }
        val scaleX = outWidth.toFloat() / srcWidth.toFloat()
        val scaleY = outHeight.toFloat() / srcHeight.toFloat()
        val minScale = minOf(scaleX, scaleY)
        val maxScale = maxOf(scaleX, scaleY)
        if (minScale < SAME_RES_MIN_RATIO) {
            return VisualSrExecutionPlan.PASSTHROUGH
        }

        val upscaling = maxScale >= UPSCALE_RATIO_THRESHOLD
        val is1080p = is1080pClassSource(srcWidth, srcHeight)
        return when (resolvedScene) {
            VisualSrScene.ANIME -> when {
                is1080p && upscaling -> VisualSrExecutionPlan.ENHANCE_ANIME_MWSR
                is1080p -> VisualSrExecutionPlan.ENHANCE_ANIME_1X
                upscaling -> when (config.qualityTier) {
                    VisualSrQualityTier.BALANCED -> VisualSrExecutionPlan.UPSCALE_ANIME_CUNNY
                    VisualSrQualityTier.QUALITY -> VisualSrExecutionPlan.UPSCALE_ANIME_ARTCNN
                }
                else -> VisualSrExecutionPlan.PASSTHROUGH
            }
            VisualSrScene.LIVE -> when {
                upscaling -> VisualSrExecutionPlan.UPSCALE_LIVE_MWSR
                is1080p -> VisualSrExecutionPlan.ENHANCE_LIVE_MWSR_1X
                else -> VisualSrExecutionPlan.PASSTHROUGH
            }
        }
    }

    /**
     * Returns `true` when [config] produces a non-passthrough plan for at least one scene
     * reachable under `config.mode` (checks both `LIVE` and `ANIME` when `mode == AUTO`).
     */
    fun canActivateForExtent(
        srcWidth: Int,
        srcHeight: Int,
        outWidth: Int,
        outHeight: Int,
        config: VisualSrConfig
    ): Boolean {
        if (!config.enabled) return false
        return when (config.mode) {
            VisualSrMode.AUTO ->
                resolvePlan(srcWidth, srcHeight, outWidth, outHeight, config, VisualSrScene.LIVE) != VisualSrExecutionPlan.PASSTHROUGH ||
                    resolvePlan(srcWidth, srcHeight, outWidth, outHeight, config, VisualSrScene.ANIME) != VisualSrExecutionPlan.PASSTHROUGH
            VisualSrMode.ANIME ->
                resolvePlan(srcWidth, srcHeight, outWidth, outHeight, config, VisualSrScene.ANIME) != VisualSrExecutionPlan.PASSTHROUGH
            VisualSrMode.LIVE ->
                resolvePlan(srcWidth, srcHeight, outWidth, outHeight, config, VisualSrScene.LIVE) != VisualSrExecutionPlan.PASSTHROUGH
        }
    }

    fun defaultSceneFor(mode: VisualSrMode): VisualSrScene = when (mode) {
        VisualSrMode.ANIME -> VisualSrScene.ANIME
        // AUTO starts conservatively in LIVE until the classifier confirms ANIME.
        VisualSrMode.AUTO, VisualSrMode.LIVE -> VisualSrScene.LIVE
    }

    /**
     * Returns true when a stream of `srcWidth x srcHeight` can activate SR or 1080p enhancement
     * at full display bounds (`displayWidth x displayHeight`). Used to skip EGL takeover completely
     * for >=1440p/4K streams (zero GPU overhead on both SurfaceView and TextureView).
     */
    fun canActivateOnDisplay(
        srcWidth: Int,
        srcHeight: Int,
        displayWidth: Int,
        displayHeight: Int,
        config: VisualSrConfig
    ): Boolean {
        if (!config.enabled || isNativeHighResSource(srcWidth, srcHeight)) return false
        val target = surfaceTextureTargetExtent(
            srcWidth = srcWidth,
            srcHeight = srcHeight,
            displayWidth = displayWidth,
            displayHeight = displayHeight,
            enhance1080p = config.enhance1080p
        ) ?: return false
        return canActivateForExtent(srcWidth, srcHeight, target.first, target.second, config)
    }

    private fun validExtents(srcWidth: Int, srcHeight: Int, outWidth: Int, outHeight: Int): Boolean {
        val srcLong = maxOf(srcWidth, srcHeight)
        val srcShort = minOf(srcWidth, srcHeight)
        return srcWidth >= MIN_DIMENSION &&
            srcHeight >= MIN_DIMENSION &&
            srcLong <= MAX_SOURCE_WIDTH &&
            srcShort <= MAX_SOURCE_HEIGHT &&
            outWidth in MIN_DIMENSION..MAX_OUTPUT_DIMENSION &&
            outHeight in MIN_DIMENSION..MAX_OUTPUT_DIMENSION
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
     * Rejects DRM/protected, secure, tunneled, or native HDR (PQ/HLG/Dolby Vision/LINEAR/BT.2020/10-bit+)
     * streams so built-in SDR super-resolution and Auto HDR never break protected playback or
     * double-process native HDR content.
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

    internal fun isDolbyVision(signal: FrameMediaPolicy.Signal): Boolean {
        if (signal.mime?.trim()?.lowercase(Locale.ROOT) == "video/dolby-vision") return true
        val codecs = signal.codecs?.takeIf { it.isNotBlank() } ?: return false
        return codecs.split(',').any { token ->
            token.trim().substringBefore('.').lowercase(Locale.ROOT) in DOLBY_VISION_PREFIXES
        }
    }

    private fun isHdrOrHighBitDepth(s: FrameMediaPolicy.Signal): Boolean {
        if (isDolbyVision(s)) return true
        if (s.transfer == FrameMediaPolicy.Transfer.PQ ||
            s.transfer == FrameMediaPolicy.Transfer.HLG ||
            s.transfer == FrameMediaPolicy.Transfer.LINEAR
        ) return true
        if (s.standard == FrameMediaPolicy.Standard.BT2020) return true
        if (s.hdrStatic == FrameMediaPolicy.Evidence.YES || s.hdrDynamic == FrameMediaPolicy.Evidence.YES) return true
        if ((s.bitDepth ?: 8) > 8) return true
        return false
    }

    private val DOLBY_VISION_PREFIXES = setOf("dvhe", "dvh1", "dvav", "dva1", "dav1")

    fun isAspectAligned(srcWidth: Int, srcHeight: Int, outWidth: Int, outHeight: Int): Boolean {
        if (srcWidth <= 0 || srcHeight <= 0 || outWidth <= 0 || outHeight <= 0) return false
        val srcRatio = srcWidth.toFloat() / srcHeight.toFloat()
        val outRatio = outWidth.toFloat() / outHeight.toFloat()
        return abs(srcRatio - outRatio) <= 0.15f * maxOf(srcRatio, outRatio)
    }

    /**
     * Computes the target buffer extent `(width, height)` when rendering into an offscreen
     * host compositor `SurfaceTexture` (e.g. Bilibili 9.x `tv.danmaku.render.core`), capped at
     * 2x the source resolution and within the physical display bounds while preserving aspect ratio.
     *
     * When [enhance1080p] is true and a 1080p-class source matches a 1080p display (`fitScale >= 0.95`),
     * returns the native source extent so 1x 1080p enhancement can run.
     * Returns `null` when no SR or 1080p enhancement applies (e.g. >=1440p/4K passthrough).
     */
    fun surfaceTextureTargetExtent(
        srcWidth: Int,
        srcHeight: Int,
        displayWidth: Int,
        displayHeight: Int,
        enhance1080p: Boolean = true
    ): Pair<Int, Int>? {
        if (srcWidth < MIN_DIMENSION || srcHeight < MIN_DIMENSION || isNativeHighResSource(srcWidth, srcHeight)) {
            return null
        }
        if (displayWidth <= 0 || displayHeight <= 0) return null
        val is1080p = is1080pClassSource(srcWidth, srcHeight)
        if (is1080p && !enhance1080p) return null
        val longDisplay = maxOf(displayWidth, displayHeight).coerceAtMost(MAX_OUTPUT_DIMENSION)
        val shortDisplay = minOf(displayWidth, displayHeight).coerceAtMost(MAX_OUTPUT_DIMENSION)
        val isLandscape = srcWidth >= srcHeight
        val maxW = if (isLandscape) longDisplay else shortDisplay
        val maxH = if (isLandscape) shortDisplay else longDisplay
        val fitScale = minOf(maxW.toFloat() / srcWidth.toFloat(), maxH.toFloat() / srcHeight.toFloat())
        val targetScale = minOf(2.0f, fitScale)
        if (targetScale >= UPSCALE_RATIO_THRESHOLD) {
            val outW = ((srcWidth * targetScale).toInt() and 1.inv()).coerceIn(MIN_DIMENSION, MAX_OUTPUT_DIMENSION)
            val outH = ((srcHeight * targetScale).toInt() and 1.inv()).coerceIn(MIN_DIMENSION, MAX_OUTPUT_DIMENSION)
            return if (shouldUpscale(srcWidth, srcHeight, outW, outH)) outW to outH else null
        }
        if (enhance1080p && is1080p && fitScale >= SAME_RES_MIN_RATIO) {
            return srcWidth to srcHeight
        }
        return null
    }
}

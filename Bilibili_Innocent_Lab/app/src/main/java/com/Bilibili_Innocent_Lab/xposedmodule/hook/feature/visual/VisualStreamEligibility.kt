// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.visual

import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.interpolation.FrameHostMediaSignals
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.interpolation.FrameMediaPolicy

/**
 * Single source of truth for SDR/DRM/HDR and resolution eligibility checks shared by
 * `FramePlaybackRoutes` and [VisualSrOnlyBridge].
 */
internal object VisualStreamEligibility {
    const val MAX_SR_METADATA_WAIT_ATTEMPTS = 3

    enum class AttachDecision {
        ELIGIBLE,
        WAIT_FOR_MEDIA,
        INELIGIBLE_STREAM,
        NATIVE_EXTENT
    }

    fun canAttach(
        configured: FrameHostMediaSignals.Values,
        decoded: FrameHostMediaSignals.Values?,
        width: Int,
        height: Int,
        displayBounds: Pair<Int, Int>?,
        protectedContent: Boolean,
        secureDecoder: Boolean,
        tunneled: Boolean,
        config: VisualSrConfig,
        hdrActive: Boolean = false
    ): Boolean = evaluateAttach(
        configured = configured,
        decoded = decoded,
        width = width,
        height = height,
        displayBounds = displayBounds,
        protectedContent = protectedContent,
        secureDecoder = secureDecoder,
        tunneled = tunneled,
        config = config,
        hasOutputFormat = decoded != null,
        hdrActive = hdrActive
    ) == AttachDecision.ELIGIBLE

    fun evaluateAttach(
        configured: FrameHostMediaSignals.Values,
        decoded: FrameHostMediaSignals.Values?,
        width: Int,
        height: Int,
        displayBounds: Pair<Int, Int>?,
        protectedContent: Boolean,
        secureDecoder: Boolean,
        tunneled: Boolean,
        config: VisualSrConfig,
        hasOutputFormat: Boolean,
        hdrActive: Boolean = false
    ): AttachDecision {
        if (!config.enabled && !hdrActive) return AttachDecision.INELIGIBLE_STREAM
        val actual = decoded?.fillFrom(configured) ?: configured
        val merged = configured.fillFrom(actual)
        val outputDecodedDepth = decoded?.let { FrameHostMediaSignals.decodedBitDepth(it, configured) }
        val signal = FrameHostMediaSignals.signal(merged, outputDecodedDepth)
        val decodedSignal = FrameHostMediaSignals.signal(actual, outputDecodedDepth)
        val isProtected = protectedContent || FrameHostMediaSignals.hasProtectedSignal(merged)
        val isSecure = secureDecoder || FrameHostMediaSignals.hasSecureSignal(merged)
        val isTunneled = tunneled || FrameHostMediaSignals.hasTunneledSignal(merged)
        if (!VisualSrPolicy.isStreamEligible(signal, decodedSignal, isProtected, isSecure, isTunneled)) {
            return AttachDecision.INELIGIBLE_STREAM
        }
        if (!hdrActive) {
            if (VisualSrPolicy.isNativeHighResSource(width, height)) {
                return AttachDecision.NATIVE_EXTENT
            }
            if (displayBounds != null &&
                !VisualSrPolicy.canActivateOnDisplay(width, height, displayBounds.first, displayBounds.second, config)
            ) {
                return AttachDecision.NATIVE_EXTENT
            }
        } else {
            if (width !in VisualSrPolicy.MIN_DIMENSION..VisualSrPolicy.MAX_OUTPUT_DIMENSION ||
                height !in VisualSrPolicy.MIN_DIMENSION..VisualSrPolicy.MAX_OUTPUT_DIMENSION
            ) {
                return AttachDecision.NATIVE_EXTENT
            }
        }
        if (!hasOutputFormat && needsDeferredColorMetadata(signal, decodedSignal)) {
            return AttachDecision.WAIT_FOR_MEDIA
        }
        return AttachDecision.ELIGIBLE
    }

    fun isRuntimeEligible(
        configuredSource: FrameHostMediaSignals.Values,
        input: FrameHostMediaSignals.Values?,
        output: FrameHostMediaSignals.Values,
        protectedContent: Boolean,
        secureDecoder: Boolean,
        tunneled: Boolean,
        codecName: String?
    ): Boolean {
        if (codecName?.contains("dolby", ignoreCase = true) == true) return false
        val currentSource = input?.let(configuredSource::fillFrom) ?: configuredSource
        val actual = output.fillFrom(currentSource)
        val merged = currentSource.fillFrom(actual)
        val depth = FrameHostMediaSignals.decodedBitDepth(output, currentSource)
        val signal = FrameHostMediaSignals.signal(merged, depth)
        val decoded = FrameHostMediaSignals.signal(actual, depth)
        val isProtected = protectedContent || FrameHostMediaSignals.hasProtectedSignal(merged)
        val isSecure = secureDecoder || codecName?.endsWith(".secure") == true ||
            FrameHostMediaSignals.hasSecureSignal(merged)
        val isTunneled = tunneled || FrameHostMediaSignals.hasTunneledSignal(merged)
        return VisualSrPolicy.isStreamEligible(signal, decoded, isProtected, isSecure, isTunneled)
    }

    private fun needsDeferredColorMetadata(
        signal: FrameMediaPolicy.Signal,
        decoded: FrameMediaPolicy.Signal
    ): Boolean {
        val transferKnown = signal.transfer != FrameMediaPolicy.Transfer.UNKNOWN ||
            decoded.transfer != FrameMediaPolicy.Transfer.UNKNOWN
        val standardKnown = signal.standard != FrameMediaPolicy.Standard.UNKNOWN ||
            decoded.standard != FrameMediaPolicy.Standard.UNKNOWN
        val depthKnown = signal.bitDepth != null || decoded.bitDepth != null
        // Defer briefly before hijacking the Surface when configure() exposed neither color
        // transfer/standard nor bit-depth, preventing 1-frame SDR hijack flashes on HDR10/HLG streams.
        return !transferKnown && !standardKnown && !depthKnown
    }
}

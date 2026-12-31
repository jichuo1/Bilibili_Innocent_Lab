// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.interpolation

import android.graphics.SurfaceTexture
import android.media.MediaCodec
import android.media.MediaFormat
import android.view.Display
import android.view.Surface
import android.view.SurfaceView
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.visual.VisualHdrConfig
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.visual.VisualSrConfig
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.visual.VisualSrOnlyBridge
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.visual.VisualStreamEligibility

internal interface FramePlaybackBridge {
    /** Called after this decoder's active bridge can resolve external surface requests. */
    fun onPublished() = Unit
    fun onFlush()
    fun close()
    /** Notifies the bridge that its display surface resized or display orientation changed (null matches any active surface). */
    fun onWindowGeometryChanged(surface: Surface? = null) = Unit
    /** Acquire the current codec input for a repeat of its exact logical display. */
    fun decoderInputFor(display: Surface): Surface? = null
    fun finishDecoderInput() = Unit
}

/** Runs on the attachment worker, with the host still presenting originals until a route takes over. */
internal class FramePlaybackRoutes(
    val rife: FrameInterpolationEngineHolder?,
    val strategy: Strategy = Strategy.Auto,
    private val interpolationEnabled: Boolean = true,
    private val srConfig: VisualSrConfig = VisualSrConfig.DISABLED,
    private val hdrConfig: VisualHdrConfig = VisualHdrConfig.DISABLED,
    private val resolveSurfaceTexture: (Surface) -> SurfaceTexture? = { null },
    private val isExternalRenderSurface: (Surface) -> Boolean = { false },
    private val resolveSurfaceView: (Surface) -> SurfaceView? = { null },
    private val displayBoundsProvider: () -> Pair<Int, Int>? = { null },
    private val displaySupportsHdrProvider: () -> Boolean = { false },
    private val activeDisplayIdProvider: () -> Int = { Display.DEFAULT_DISPLAY }
) {
    sealed interface Strategy {
        val allowsQcom: Boolean
        val allowsRife: Boolean
        val bypassFrameBudget: Boolean
        val logName: String

        object Auto : Strategy {
            override val allowsQcom = true
            override val allowsRife = true
            override val bypassFrameBudget = false
            override val logName = "auto"
        }

        data class Forced(val mode: FrameInterpolationMode) : Strategy {
            override val allowsQcom = mode == FrameInterpolationMode.QCOM
            override val allowsRife = mode == FrameInterpolationMode.RIFE
            override val bypassFrameBudget = true
            override val logName get() = "forced:${mode.wireValue}"
        }

        object Unavailable : Strategy {
            override val allowsQcom = false
            override val allowsRife = false
            override val bypassFrameBudget = true
            override val logName = "unavailable"
        }
    }

    class Attempt {
        @Volatile var rifeOnly = false
            internal set
        @Volatile var rifeAhbTried = false
            private set
        @Volatile var displayLimitHz: Float? = null
            internal set
        @Volatile var observedSourceFps: Float? = null
            internal set
        private var consecutiveRifeReopens = 0
        private var initialColorReopened = false
        private var consecutiveQcomResizes = 0
        private var mediaWaitAttempts = 0
        private var srMetadataWaitAttempts = 0
        @Volatile var mediaRetryDelayMs = 0L
            private set

        @Synchronized fun waitForMedia(reason: FrameMediaPolicy.Reason): Boolean {
            if (reason !in WAITABLE || mediaWaitAttempts >= MAX_MEDIA_WAIT_ATTEMPTS) return false
            mediaWaitAttempts++
            // Preloaded or paused decoders can expose their first output/PCM track much later.
            mediaRetryDelayMs = (mediaRetryDelayMs * 2).coerceIn(150L, 3_000L)
            return true
        }

        @Synchronized fun waitForSrMetadata(): Boolean {
            if (srMetadataWaitAttempts >= VisualStreamEligibility.MAX_SR_METADATA_WAIT_ATTEMPTS) return false
            srMetadataWaitAttempts++
            mediaRetryDelayMs = (mediaRetryDelayMs * 2).coerceIn(150L, 1_000L)
            return true
        }

        @Synchronized fun limitDisplayHz(hz: Float) {
            if (hz.isFinite() && hz > 0f) {
                displayLimitHz = minOf(displayLimitHz ?: hz, hz)
            }
        }

        @Synchronized fun resetDisplayLimit() {
            displayLimitHz = null
        }

        /**
         * A portrait/fullscreen resize or ABR source resolution switch invalidates the current extent
         * but does not mean QCOM is broken. Allow bounded QCOM reattach at the new extent.
         */
        @Synchronized fun retireQcom(reason: String, hadMidpoint: Boolean, allowRifeFallback: Boolean = true): Boolean {
            if (reason == "window_size" || reason == "source_size") {
                consecutiveQcomResizes = if (hadMidpoint) 0 else consecutiveQcomResizes + 1
                if (consecutiveQcomResizes <= MAX_ZERO_MIDPOINT_RESIZES) return true
            }
            if (allowRifeFallback) rifeOnly = true
            return false
        }

        /** A window replacement, initial post-attach color discovery, or SDR matrix change needs a fresh AHB session. */
        @Synchronized fun retireRifeWindow(reason: String, hadMidpoint: Boolean) {
            if (reason == "color_initialized") {
                if (!initialColorReopened) {
                    initialColorReopened = true
                    rifeAhbTried = false
                }
                return
            }
            if (reason != "window_size" && reason != "color_changed" && reason != "source_size") return
            consecutiveRifeReopens = if (hadMidpoint) 0 else consecutiveRifeReopens + 1
            if (consecutiveRifeReopens <= MAX_ZERO_MIDPOINT_RESIZES) rifeAhbTried = false
        }

        /** The attach worker is the sole claimant. A restored codec keeps this attempt on retarget. */
        fun claimRifeAhb(modelLoaded: Boolean): Boolean {
            if (!modelLoaded || rifeAhbTried) return false
            rifeAhbTried = true
            return true
        }
    }

    sealed interface Result {
        class Attached(val bridge: FramePlaybackBridge, val backend: String) : Result
        object WaitForMedia : Result
        object WaitForRife : Result
        object Original : Result
    }

    fun attach(codec: MediaCodec, format: MediaFormat, display: Surface, crypto: Any?, host: FrameCaptureBridge.Host,
               attempt: Attempt, requestedTargetFps: Int? = null, isCurrent: () -> Boolean,
               attach: (Surface) -> Boolean, configureFlags: Int = 0, onWindowFailed: (String) -> Unit): Result {
        if (!isCurrent() || crypto != null || !display.isValid) return Result.Original
        val outputFormat = runCatching { codec.outputFormat }.getOrNull()
        val inputFormat = runCatching { codec.inputFormat }.getOrNull()
        val configureRotation = FrameCaptureBridge.formatRotation(format)
        val (width, height) = FrameCaptureBridge.formatExtent(outputFormat, fallbackRotation = configureRotation)
            ?: FrameCaptureBridge.formatExtent(format)
            ?: return Result.Original
        if (width !in 1..4096 || height !in 1..4096 || width.toLong() * height > 4096L * 2160) return Result.Original

        val configured = FrameCaptureBridge.values(format)
        val input = inputFormat?.let(FrameCaptureBridge::values)
        val source = input?.let(configured::fillFrom) ?: configured
        val output = outputFormat?.let(FrameCaptureBridge::values)
        val decoded = output?.fillFrom(source) ?: source
        val merged = source.fillFrom(decoded)
        val isProtected = FrameHostMediaSignals.hasProtectedSignal(merged, configureFlags)
        val isSecureDecoder = runCatching { codec.name.endsWith(".secure") }.getOrDefault(true) ||
            FrameHostMediaSignals.hasSecureSignal(merged)
        val isTunneled = FrameHostMediaSignals.hasTunneledSignal(merged)
        if (isProtected || isSecureDecoder || isTunneled) {
            host.log("route.native", "media=protected=$isProtected:secure=$isSecureDecoder:tunneled=$isTunneled")
            if (interpolationEnabled) {
                host.onStatus(FrameStatus.Inactive(if (isProtected || isSecureDecoder) FrameStatus.Reason.MEDIA else FrameStatus.Reason.FORMAT))
            }
            return Result.Original
        }
        fun evidence(value: Boolean) = if (value) FrameMediaPolicy.Evidence.YES else FrameMediaPolicy.Evidence.NO
        val outputDecodedDepth = output?.let { FrameHostMediaSignals.decodedBitDepth(it, source) }
        val signal = FrameHostMediaSignals.signal(merged, outputDecodedDepth)
        val decodedSignal = FrameHostMediaSignals.signal(
            decoded,
            outputDecodedDepth ?: FrameHostMediaSignals.decodedBitDepth(FrameHostMediaSignals.Values(), source)
        )

        val backingSt = resolveSurfaceTexture(display)
        val externalRender = isExternalRenderSurface(display)
        val surfaceView = resolveSurfaceView(display)
        val displayBounds = displayBoundsProvider()
        val hdrDisplaySupported = hdrConfig.enabled && displaySupportsHdrProvider()
        val hdrSurface = evaluateHdrSurface(
            hdrConfig = hdrConfig,
            displaySupportsHdr = hdrDisplaySupported,
            hasBackingSurfaceTexture = backingSt != null,
            isExternalRenderSurface = externalRender
        )
        val hdrEligibleForSurface = hdrSurface.hdrEligible
        val effectiveHdrConfig = if (hdrEligibleForSurface) hdrConfig else VisualHdrConfig.DISABLED

        fun attachSrOnly(): Result {
            if (!isCurrent()) return Result.Original
            if (!srConfig.enabled && !hdrEligibleForSurface) {
                hdrSurface.skipReason?.let { host.log("hdr.only.skip", it) }
                return Result.Original
            }
            when (
                VisualStreamEligibility.evaluateAttach(
                    configured = source,
                    decoded = output,
                    width = width,
                    height = height,
                    displayBounds = displayBounds,
                    protectedContent = isProtected,
                    secureDecoder = isSecureDecoder,
                    tunneled = isTunneled,
                    config = srConfig,
                    hasOutputFormat = outputFormat != null,
                    hdrActive = hdrEligibleForSurface
                )
            ) {
                VisualStreamEligibility.AttachDecision.INELIGIBLE_STREAM -> {
                    host.log(if (srConfig.enabled) "sr.only.skip" else "hdr.only.skip", "ineligible_stream")
                    return Result.Original
                }
                VisualStreamEligibility.AttachDecision.NATIVE_EXTENT -> {
                    val dispLabel = displayBounds?.let { "${it.first}x${it.second}" } ?: "unknown"
                    host.log(
                        "sr.only.skip",
                        "native_extent ${width}x${height} disp=$dispLabel mode=${srConfig.mode.wireValue} quality=${srConfig.qualityTier.wireValue} st=${backingSt != null}"
                    )
                    return Result.Original
                }
                VisualStreamEligibility.AttachDecision.WAIT_FOR_MEDIA -> {
                    if (attempt.waitForSrMetadata()) return Result.WaitForMedia
                }
                VisualStreamEligibility.AttachDecision.ELIGIBLE -> Unit
            }
            val srBridge = VisualSrOnlyBridge.create(
                codec = codec,
                display = display,
                width = width,
                height = height,
                configuredSource = source,
                srConfig = srConfig,
                host = host,
                isCurrent = isCurrent,
                attach = attach,
                protectedContent = isProtected,
                secureDecoder = isSecureDecoder,
                tunneled = isTunneled,
                backingSurfaceTexture = backingSt,
                displayBounds = displayBounds,
                hdrConfig = effectiveHdrConfig,
                targetSurfaceView = surfaceView,
                activeDisplayIdProvider = activeDisplayIdProvider
            ) ?: return Result.Original
            val backend = selectVisualOnlyBackend(srConfig.enabled, hdrEligibleForSurface)
            host.log(
                "route.selected",
                "$backend ${width}x${height} sr=${srConfig.enabled}(${srConfig.mode.wireValue}/${srConfig.qualityTier.wireValue}) hdr=$hdrEligibleForSurface(${hdrConfig.scope.wireValue}/${hdrConfig.strength.wireValue}) st=${backingSt != null} ext=$externalRender sv=${surfaceView != null}"
            )
            return Result.Attached(srBridge, backend)
        }

        if (!interpolationEnabled) {
            return attachSrOnly()
        }

        val decision = FrameMediaPolicy.evaluate(FrameMediaPolicy.Snapshot(width, height, signal, decodedSignal,
            FrameMediaPolicy.Capture.VERIFIED_SDR_RGB8, evidence(isProtected), evidence(isSecureDecoder),
            evidence(isTunneled), host.audio(), codecInput = input?.let { FrameHostMediaSignals.signal(it) }))
        if (!decision.eligible) {
            if (attempt.waitForMedia(decision.reason)) return Result.WaitForMedia
            host.log("route.native", "media=${decision.reason}")
            host.onStatus(FrameStatus.Inactive(FrameStatus.forMediaReason(decision.reason)))
            return attachSrOnly()
        }

        val explicitFps = attempt.observedSourceFps
            ?: FrameCaptureBridge.resolveFpsHintAcrossFormats(format, inputFormat, outputFormat)
        val fpsHintExplicit = explicitFps != null
        val fps = explicitFps ?: 30f
        val target = if (kotlin.math.abs(host.playbackRateReader(display)() - 1.0) <= 0.01)
            FrameRateTarget.midpoint(fps, requestedTargetFps ?: host.maxFps(),
                FrameCaptureBridge.displayModes(host.context()), host.displayLimitHz()) else null
        if (!strategy.allowsQcom && !strategy.allowsRife) {
            host.log("route.native", "mode_unavailable")
            host.onStatus(FrameStatus.Inactive(FrameStatus.Reason.CAPABILITY))
            return attachSrOnly()
        }
        if (!attempt.rifeOnly && strategy.allowsQcom) {
            val qcomColor = qcomColorEligible(signal, decodedSignal)
            if (target != null && qcomColor && isCurrent()) {
                val qcom = FrameQcomBridge.create(codec, display, width, height, fps, target, source, host, isCurrent,
                    attach, initialColorStandard = merged.colorStandard,
                    bypassFrameBudget = strategy.bypassFrameBudget,
                    protectedContent = isProtected, secureDecoder = isSecureDecoder, tunneled = isTunneled,
                    srConfig = srConfig,
                    backingSurfaceTexture = backingSt,
                    displayBounds = displayBounds,
                    hdrConfig = effectiveHdrConfig,
                    targetSurfaceView = surfaceView,
                    activeDisplayIdProvider = activeDisplayIdProvider,
                    fpsHintExplicit = fpsHintExplicit,
                    configuredRotation = configureRotation,
                    outputFormatReadyAtAttach = outputFormat != null,
                    requestedTargetFps = requestedTargetFps) { reason, hadMidpoint ->
                    val retryQcom = attempt.retireQcom(reason, hadMidpoint, allowRifeFallback = strategy.allowsRife)
                    if (retryQcom) onWindowFailed(if (reason == "source_size") "qcom-source-size" else "qcom-resize")
                    else if (strategy.allowsRife) onWindowFailed("qcom")
                    else host.onStatus(FrameStatus.Inactive(forcedQcomFailureReason(reason)))
                }
                if (qcom != null) {
                    host.log("route.selected", "qcom ${width}x${height} target=$target std=${signal.standard}/${decodedSignal.standard} forced=${!strategy.allowsRife} sr=${srConfig.enabled} hdr=$hdrEligibleForSurface")
                    return Result.Attached(qcom, "qcom")
                }
            }
            if (!strategy.allowsRife) {
                if (!isCurrent()) return Result.Original
                val reason = forcedQcomRejectReason(target, qcomColor)
                host.log("route.native", "qcom_forced=$reason src=${signal.standard} dec=${decodedSignal.standard} raw=${merged.colorStandard}/${decoded.colorStandard}")
                host.onStatus(FrameStatus.Inactive(reason))
                return attachSrOnly()
            }
            attempt.rifeOnly = true
            host.log("route.fallback", "rife ${width}x${height}")
        } else if (!attempt.rifeOnly) {
            attempt.rifeOnly = true
        }
        if (!isCurrent() || !strategy.allowsRife) return attachSrOnly()
        val rife = this.rife ?: return attachSrOnly()
        // A model can be ready before RGB capability measurement finishes. AHB proves its own
        // Vulkan interop, pixel extent and pair-to-draw budget on the actual EGL owner.
        // The OES capture is decoder output. The compressed stream may use a different SDR matrix.
        val windowColor = decoded.colorStandard?.takeIf(FrameQcomBridge::supportsSdrWindowColorStandard)
        if (target != null && windowColor != null && attempt.claimRifeAhb(rife.ahbCandidateLoaded())) {
            val window = FrameQcomBridge.createRife(codec, display, width, height, fps, target, source,
                host, isCurrent, attach, { outputWidth, outputHeight ->
                    FrameRifeAhbBackend.open(rife, width, height, outputWidth, outputHeight, fps, target,
                        androidColorStandard = windowColor, isCurrent = isCurrent,
                        bypassFrameBudget = strategy.bypassFrameBudget)
                }, initialColorStandard = windowColor, bypassFrameBudget = strategy.bypassFrameBudget,
                protectedContent = isProtected, secureDecoder = isSecureDecoder, tunneled = isTunneled,
                srConfig = srConfig,
                backingSurfaceTexture = backingSt,
                displayBounds = displayBounds,
                hdrConfig = effectiveHdrConfig,
                targetSurfaceView = surfaceView,
                activeDisplayIdProvider = activeDisplayIdProvider,
                fpsHintExplicit = fpsHintExplicit,
                configuredRotation = configureRotation,
                outputFormatReadyAtAttach = outputFormat != null,
                requestedTargetFps = requestedTargetFps) { reason, hadMidpoint ->
                attempt.retireRifeWindow(reason, hadMidpoint)
                onWindowFailed("rife-ahb")
            }
            if (window != null) {
                if (window.awaitingRetirement) {
                    host.log("route.retiring", "rife-ahb")
                    return Result.Attached(window, "rife-ahb-retiring")
                }
                host.log("route.selected", "rife-ahb ${width}x${height} target=$target sr=${srConfig.enabled} hdr=$hdrEligibleForSurface")
                return Result.Attached(window, "rife-ahb")
            }
            host.log("route.fallback", "rife-rgb ${width}x${height}")
        }
        if (!isCurrent()) return Result.Original
        if (!rife.ready()) {
            rife.warmUp(windowOnly = !attempt.rifeAhbTried && target != null && windowColor != null)
            rife.retryIfDue()
            return if (rife.state == FrameInterpolationEngineHolder.State.FAILED && !rife.recoveryPending()) {
                host.onStatus(FrameStatus.Inactive(FrameStatus.Reason.ENGINE))
                attachSrOnly()
            } else {
                host.onStatus(FrameStatus.Inactive(FrameStatus.Reason.LOADING))
                Result.WaitForRife
            }
        }
        val fallback = FrameCaptureBridge.create(FrameCaptureBridge.Config(bypassFrameBudget = strategy.bypassFrameBudget),
            codec, format, display, crypto, rife, host, requestedTargetFps, attach, isCurrent, configureFlags,
            observedSourceFps = attempt.observedSourceFps)
            ?: return attachSrOnly()
        if (fallback.restoringNative) {
            host.log("route.retiring", "rife-rgb")
            return Result.Attached(fallback, "rife-rgb-retiring")
        }
        if (srConfig.enabled) {
            host.log("sr.skipped", "reason=rife_rgb_unsupported ${width}x${height}")
        }
        if (effectiveHdrConfig.enabled) {
            host.log("hdr.skipped", "reason=rife_rgb_unsupported ${width}x${height}")
        }
        host.log("route.selected", "rife")
        return Result.Attached(fallback, "rife")
    }

    fun rifeCanAdvance(attempt: Attempt): Boolean {
        val rifeHolder = rife ?: return false
        if (rifeHolder.isRetired()) return false
        return interpolationEnabled && strategy.allowsRife && (rifeHolder.ready() ||
            rifeHolder.state == FrameInterpolationEngineHolder.State.MODEL_READY ||
            (!attempt.rifeAhbTried && rifeHolder.ahbCandidateLoaded()) ||
            (rifeHolder.state == FrameInterpolationEngineHolder.State.FAILED && !rifeHolder.recoveryPending()))
    }

    companion object {
        internal const val MAX_MEDIA_WAIT_ATTEMPTS = 8
        private const val MAX_ZERO_MIDPOINT_RESIZES = 2
        private val SDR_WINDOW_STANDARDS = setOf(FrameMediaPolicy.Standard.BT601, FrameMediaPolicy.Standard.BT709)
        private val WAITABLE = setOf(FrameMediaPolicy.Reason.UNKNOWN_COLOR, FrameMediaPolicy.Reason.UNKNOWN_BIT_DEPTH,
            FrameMediaPolicy.Reason.UNKNOWN_AUDIO_PATH)

        internal data class VisualSurfaceEligibility(
            val displaySupported: Boolean,
            val directSurface: Boolean,
            val hdrEligible: Boolean,
            val skipReason: String?
        )

        internal fun evaluateHdrSurface(
            hdrConfig: VisualHdrConfig,
            displaySupportsHdr: Boolean,
            hasBackingSurfaceTexture: Boolean,
            isExternalRenderSurface: Boolean
        ): VisualSurfaceEligibility {
            val directSurface = !hasBackingSurfaceTexture && !isExternalRenderSurface
            if (!hdrConfig.enabled) {
                return VisualSurfaceEligibility(
                    displaySupported = false,
                    directSurface = directSurface,
                    hdrEligible = false,
                    skipReason = null
                )
            }
            val reason = when {
                !displaySupportsHdr -> "display_unsupported"
                isExternalRenderSurface -> "external_render_surface"
                hasBackingSurfaceTexture -> "backing_surface_texture"
                else -> null
            }
            return VisualSurfaceEligibility(
                displaySupported = displaySupportsHdr,
                directSurface = directSurface,
                hdrEligible = reason == null,
                skipReason = reason
            )
        }

        internal fun selectVisualOnlyBackend(srEnabled: Boolean, hdrEligible: Boolean): String = when {
            srEnabled && hdrEligible -> "sr+hdr"
            srEnabled -> "sr-only"
            else -> "hdr-only"
        }

        internal fun qcomColorEligible(signal: FrameMediaPolicy.Signal, decoded: FrameMediaPolicy.Signal): Boolean =
            signal.standard in SDR_WINDOW_STANDARDS && decoded.standard in SDR_WINDOW_STANDARDS

        internal fun forcedQcomRejectReason(target: Int?, qcomColor: Boolean): FrameStatus.Reason = when {
            target == null -> FrameStatus.Reason.RATE
            !qcomColor -> FrameStatus.Reason.COLOR
            else -> FrameStatus.Reason.ENGINE
        }

        internal fun forcedQcomFailureReason(reason: String): FrameStatus.Reason = when (reason) {
            "speed" -> FrameStatus.Reason.SPEED
            "cadence" -> FrameStatus.Reason.RATE
            "source_size" -> FrameStatus.Reason.FORMAT
            else -> FrameStatus.Reason.ENGINE
        }
    }
}

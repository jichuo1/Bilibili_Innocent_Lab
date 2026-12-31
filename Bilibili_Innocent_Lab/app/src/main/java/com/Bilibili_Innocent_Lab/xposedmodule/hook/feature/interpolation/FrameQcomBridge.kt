// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.interpolation

import android.graphics.SurfaceTexture
import android.media.MediaCodec
import android.media.MediaFormat
import android.opengl.GLES30
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.view.Display
import android.view.Surface
import android.view.SurfaceView
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.visual.VisualHdrConfig
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.visual.VisualHdrSurfaceController
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.visual.VisualHdrTransfer
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.visual.VisualSrConfig
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.visual.VisualSrGlPipeline
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.visual.VisualSrPolicy
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.visual.VisualSurfaceTextureSizer
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.ModuleNativeLoader
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.StartupTrace
import com.bilab.plugin.api.spi.PluginFrameWindowBackend
import com.bilab.plugin.api.spi.PluginWindowBackpressureException
import java.lang.ref.WeakReference
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs
import kotlin.math.roundToLong

/** Optional for a WindowBackend wrapper that owns a generation-aware Media session. */
internal interface FrameWindowEpoch { fun invalidate() }

/** One OES decoder producer, one EGL window owner, and at most one GPU midpoint in flight. */
internal class FrameQcomBridge private constructor(
    codec: MediaCodec,
    private val sourceWidth: Int,
    private val sourceHeight: Int,
    private var sourceFps: Float,
    private var targetFps: Int,
    private val source: FrameHostMediaSignals.Values,
    private val mode: FrameStatus.Backend,
    private val bypassFrameBudget: Boolean,
    private val initialColorStandard: Int?,
    private val protectedContent: Boolean,
    private val secureDecoder: Boolean,
    private val tunneled: Boolean,
    private var rifeFactory: ((Int, Int) -> PluginFrameWindowBackend?)?,
    private var playback: Playback?,
    private val srConfig: VisualSrConfig = VisualSrConfig.DISABLED,
    private val backingSurfaceTexture: SurfaceTexture? = null,
    private val displayBounds: Pair<Int, Int>? = null,
    private val hdrConfig: VisualHdrConfig = VisualHdrConfig.DISABLED,
    private val targetSurfaceView: WeakReference<SurfaceView>? = null,
    private val activeDisplayIdProvider: () -> Int = { Display.DEFAULT_DISPLAY },
    private val fpsHintExplicit: Boolean = true,
    private val configuredRotation: Int? = null,
    private val outputFormatReadyAtAttach: Boolean = true,
    private val requestedTargetFps: Int? = null
) : FramePlaybackBridge {
    private class Playback(val display: Surface, val host: FrameCaptureBridge.Host, val isCurrent: () -> Boolean,
                           val attach: (Surface) -> Boolean, val onBackendFailed: (String, Boolean) -> Unit) {
        val rate = host.playbackRateReader(display)
    }
    private val display get() = checkNotNull(playback).display
    private val host get() = checkNotNull(playback).host
    private val observer = WeakReference(host)
    private fun isCurrent() = playback?.isCurrent?.invoke() == true
    private val logName = if (mode == FrameStatus.Backend.QCOM) "qcom" else "rife.ahb"
    private class Original(val frame: Any, val ptsNs: Long, val dueNs: Long, var shown: Boolean = false)
    private val decoder = WeakReference(codec)
    private val thread = HandlerThread(if (mode == FrameStatus.Backend.QCOM) "BIL-QcomFrames" else "BIL-RifeAhbFrames").apply { start() }
    private val handler = Handler(thread.looper)
    private val egl = FrameQcomEgl()
    private val output = FrameQcomOutputBorrow<Surface>()
    private val closed = AtomicBoolean()
    private val transform = FloatArray(16)
    private var periodNs = (2_000_000_000.0 / targetFps).roundToLong()
    private var preparedWidth = sourceWidth
    private var preparedHeight = sourceHeight
    // The right endpoint is required before estimation. Leave one full source period to finish it.
    private var delayNs = periodNs + periodNs / 2
    private var cadenceCalibrated = fpsHintExplicit
    private val calibrationGaps = LongArray(CADENCE_CALIBRATION_SAMPLES)
    private var calibrationCount = 0
    private var outputColorConfirmed = outputFormatReadyAtAttach
    private var inPlaceResizeRebuilds = 0
    private var power: FramePowerAdvisor? = null
    private var warp: PluginFrameWindowBackend? = null
    private val hdrController = VisualHdrSurfaceController(
        hdrConfig = hdrConfig,
        isDirectSurfaceView = backingSurfaceTexture == null,
        displayBoundsProvider = { displayBounds },
        activeDisplayIdProvider = activeDisplayIdProvider,
        targetSurfaceView = targetSurfaceView,
        contextProvider = { playback?.host?.context() },
        log = { ev, dt -> playback?.host?.log(ev, dt) }
    )
    private var effectiveHdr: VisualHdrConfig = VisualHdrConfig.DISABLED
    private val visualEnabled: Boolean get() = srConfig.enabled || effectiveHdr.enabled
    private var srPipeline: VisualSrGlPipeline? = null
    private var srState: SrChainState = if (srConfig.enabled || hdrConfig.enabled) SrChainState.STANDBY else SrChainState.DISABLED
    private var resizedSurfaceTexture = false
    private var hostReapplyAttempts = 0
    private var preflightRetirement: AutoCloseable? = null
    @Volatile var awaitingRetirement = false
        private set
    private var ahb = if (mode == FrameStatus.Backend.QCOM) {
        FrameGpuCapabilityProbe.cached()?.qcomAhbZeroCopy ?: true
    } else {
        true
    }
    private var previous: Original? = null
    /** The previous source remains ours while the async PBOs become readable. */
    private var waitingLeft: Original? = null
    private var blockedOriginal: Original? = null
    private var captureRetryUntil = 0L
    private var nextId = 0L
    private var anchorPts = Long.MIN_VALUE
    private var anchorNs = 0L
    private var job = 0L
    private var midDue = 0L
    private var midPts = 0L
    private var jobObsolete = false
    private var failures = 0
    private var cadence = FrameQcomCadence(periodNs)
    private var nextPolicyCheck = 0L
    private var lastReport = 0L
    private var originals = 0L
    private var midpoints = 0L
    private var missed = 0L
    private var lastWorkNs = 0L
    private var connectedToCodec = false
    private var inputArrived = false
    private var stopping = false
    private var fallback = false
    private var failureReason = ""
    private var restored = false
    private var allowNextBackend = false
    private var afterRetirement: (() -> Unit)? = null
    private var stopAttempts = 0
    @Volatile private var released = false
    @Volatile private var parked = false

    /** Only preflight runs before takeover. A late preflight can never attach to a superseded codec. */
    private fun start(): Boolean {
        val finished = CountDownLatch(1)
        var prepared = false
        handler.post {
            try {
                val prefer10Bit = hdrController.probeForEgl()
                egl.prepare(sourceWidth, sourceHeight, prefer10Bit = prefer10Bit)
                effectiveHdr = hdrController.resolveEffectiveConfig(egl)
                // Querying ANativeWindow does not connect a producer. Keep the codec presenting
                // originals while any expensive RIFE configuration is measured at the actual extent.
                val probedExtent = FrameWindowGeometry.size(display)?.also { (width, height) ->
                    check(validExtent(width, height))
                }
                val (resolvedW, resolvedH) = resolvePreparedExtent(
                    sourceWidth = sourceWidth,
                    sourceHeight = sourceHeight,
                    probedWindowExtent = probedExtent,
                    srEnabled = srConfig.enabled,
                    hasBackingSurfaceTexture = backingSurfaceTexture != null,
                    displayBounds = displayBounds,
                    enhance1080p = srConfig.enhance1080p
                )
                preparedWidth = resolvedW
                preparedHeight = resolvedH
                if (visualEnabled) {
                    srState = SrChainState.STANDBY
                    if (canChainVisual(preparedWidth, preparedHeight) && !ensureSrPipelineActive()) {
                        // srState already transitioned to FAULTED inside ensureSrPipelineActive().
                    }
                } else {
                    srState = SrChainState.DISABLED
                }
                val warpWidth = if (visualEnabled && srState != SrChainState.FAULTED) sourceWidth else preparedWidth
                val warpHeight = if (visualEnabled && srState != SrChainState.FAULTED) sourceHeight else preparedHeight
                warp = openBackend(warpWidth, warpHeight)
                egl.texture!!.setOnFrameAvailableListener({
                    if (egl.connected) guarded { capture() } else inputArrived = true
                }, handler)
                prepared = true
            } catch (failure: Throwable) {
                host.log("$logName.unavailable", failure.javaClass.simpleName)
            } finally {
                finished.countDown()
            }
        }
        val timeoutNs = TimeUnit.SECONDS.toNanos(if (mode == FrameStatus.Backend.QCOM) 6L else 15L)
        val started = System.nanoTime()
        val ready = try {
            while (!finished.await(100, TimeUnit.MILLISECONDS) && isCurrent() && System.nanoTime() - started < timeoutNs) {
                // Cold pipeline construction runs on its EGL owner. Release this attachment
                // worker promptly if the codec is reconfigured while the GPU is preparing.
            }
            finished.count == 0L
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            false
        }
        if (mode == FrameStatus.Backend.RIFE && isCurrent() && (!ready || preflightRetirement != null)) {
            // No decoder takeover occurred. Occupy this attempt until the original
            // EGL owner confirms cleanup, including a preflight that is still running.
            awaitingRetirement = true
            return true
        }
        if (!ready || !prepared || !isCurrent()) {
            close()
            return false
        }
        if (!runCatching { checkNotNull(playback).attach(checkNotNull(egl.input)) }.getOrDefault(false)) {
            if (mode == FrameStatus.Backend.RIFE && isCurrent()) {
                awaitingRetirement = true
                return true
            }
            close()
            return false
        }
        output.connect(display, checkNotNull(egl.input))
        connectedToCodec = true
        return true
    }

    override fun onPublished() {
        // Only claim the real display once the installer can redirect an identical
        // host setOutputSurface call to our decoder input for this exact generation.
        handler.post {
            guarded {
                if (awaitingRetirement) { fail("preflight_retirement"); return@guarded }
                if (egl.connected) return@guarded
                if (srConfig.enabled && srState != SrChainState.FAULTED) applySurfaceTextureBufferSize()
                hdrController.refreshTelemetry()
                val initialCs = if (visualEnabled && srState != SrChainState.FAULTED && canChainVisual(preparedWidth, preparedHeight)) {
                    hdrController.initialColorSpace(preparedWidth, preparedHeight)
                } else {
                    FrameQcomEgl.SurfaceColorSpace.DEFAULT_SDR
                }
                egl.connect(
                    display,
                    targetFps,
                    colorSpace = initialCs,
                    allowHlgFallback = hdrController.allowHlgFallback
                )
                if (visualEnabled && srState != SrChainState.FAULTED) {
                    reconcileSrState(egl.width, egl.height)
                    if (srState == SrChainState.ACTIVE && canChainVisual(egl.width, egl.height)) {
                        hdrController.reconcile(egl, display, egl.width, egl.height, logName) {
                            srPipeline?.resetHistory()
                        }
                    } else {
                        hdrController.forceSdr(egl, display, logName) {
                            srPipeline?.resetHistory()
                        }
                    }
                    if (!egl.connected) {
                        fail("hdr_surface_lost")
                        return@guarded
                    }
                } else if (egl.width != preparedWidth || egl.height != preparedHeight) {
                    if (mode == FrameStatus.Backend.RIFE) {
                        fail("window_size"); return@guarded
                    } else {
                        // The public window backend draws at its configured extent. Sample OES directly
                        // into that extent so a smaller playback surface gets the complete image.
                        check(validExtent(egl.width, egl.height))
                        hdrController.forceSdr(egl, display, logName)
                        if (!egl.connected) {
                            fail("hdr_surface_lost")
                            return@guarded
                        }
                        warp?.close()
                        warp = null
                        warp = openBackend(egl.width, egl.height)
                    }
                }
                power?.close()
                power = FramePowerAdvisor(host.context(), periodNs / 2)
                rifeFactory = null
                host.log("$logName.selected", "source=${sourceWidth}x$sourceHeight output=${egl.width}x${egl.height} sourceFps=$sourceFps target=$targetFps input=${if (ahb) "AHB" else "PBO"} cs=${egl.activeColorSpace.wireLabel}")
                // A decoder can deliver its only frame while we are switching the window producer.
                if (inputArrived) { inputArrived = false; capture() }
            }
        }
    }

    private fun openBackend(width: Int, height: Int): PluginFrameWindowBackend {
        if (mode == FrameStatus.Backend.RIFE) {
            try { return checkNotNull(rifeFactory?.invoke(width, height)) { "RIFE AHB unavailable" } }
            catch (pending: FrameWindowRetirementPending) {
                preflightRetirement = pending.retirement
                throw pending
            }
        }
        val (backend, usedAhb) = openQcomBackend(width, height, ahb) { w, h, asyncReadback, useAhb ->
            val factory = FrameInterpolationProviderBridge.qcomFactory()
                ?: FrameInterpolationProviderBridge.prepareQcom(ModuleNativeLoader.runtimeAbi())
                ?: throw IllegalStateException(QCOM_PLUGIN_NOT_READY_MESSAGE)
            factory.openQcomWindow(w, h, asyncReadback, useAhb)
        }
        ahb = usedAhb
        return backend
    }

    override fun onFlush() {
        handler.post { if (parked) resumeRetirement() else guarded { cadence.reset(); resetTimeline() } }
    }

    override fun onWindowGeometryChanged(surface: Surface?) {
        if (closed.get()) return
        hdrController.scheduleGeometryChange(
            handler = handler,
            surface = surface,
            expectedDisplay = { playback?.display },
            isActive = { !parked && !stopping && !released && egl.connected }
        ) {
            guarded {
                if (!visualEnabled || !egl.connected) return@guarded
                val pipeline = srPipeline ?: return@guarded
                val extentChanged = egl.refreshExtent()
                val outW = egl.width
                val outH = egl.height
                if (outW <= 0 || outH <= 0) return@guarded
                hdrController.refreshTelemetry()
                val prevState = srState
                val prevCs = egl.activeColorSpace
                val targetActive = canChainVisual(outW, outH) && prevState != SrChainState.DISABLED && prevState != SrChainState.FAULTED
                if (targetActive) {
                    reconcileSrState(outW, outH)
                    val hdrState = hdrController.reconcile(egl, display, outW, outH, logName) {
                        pipeline.resetHistory()
                    }
                    if (!egl.connected) {
                        fail("hdr_surface_lost")
                        return@guarded
                    }
                    if (extentChanged || egl.activeColorSpace != prevCs) {
                        pipeline.resetHistory()
                        if (pipeline.renderLastLrToScreen(
                                outWidth = outW,
                                outHeight = outH,
                                hdrOutputActive = hdrState.active,
                                hdrBoost = hdrState.boost,
                                hdrTransfer = hdrState.transfer,
                                hlgDiffuseWhite = hdrState.hlgDiffuseWhite,
                                freezeTemporal = true
                            )
                        ) {
                            egl.swapImmediate()
                        }
                    }
                } else {
                    // When dropping ACTIVE -> STANDBY, redraw one SDR frame while scratch/last-LR targets
                    // are still alive before reconcileSrState() releases scratch pools.
                    var switchedToSdr = false
                    hdrController.forceSdr(egl, display, logName) {
                        switchedToSdr = true
                        pipeline.resetHistory()
                    }
                    if (!egl.connected) {
                        fail("hdr_surface_lost")
                        return@guarded
                    }
                    if ((prevState == SrChainState.ACTIVE || switchedToSdr || egl.activeColorSpace != prevCs) &&
                        pipeline.isReady &&
                        pipeline.renderLastLrToScreen(
                            outWidth = outW,
                            outHeight = outH,
                            hdrOutputActive = false,
                            hdrBoost = 0f,
                            hdrTransfer = hdrController.activeTransfer(egl),
                            hlgDiffuseWhite = hdrController.hlgDiffuseWhite,
                            freezeTemporal = true
                        )
                    ) {
                        egl.swapImmediate()
                    }
                    reconcileSrState(outW, outH)
                }
            }
        }
    }

    override fun decoderInputFor(display: Surface): Surface? {
        if (closed.get() || !isCurrent()) return null
        return output.borrow(display)
    }

    override fun finishDecoderInput() {
        if (output.finish()) handler.post { if (parked) resumeRetirement() else if (stopping) stop() }
    }

    override fun close() {
        if (closed.compareAndSet(false, true)) {
            output.revoke()
            registerActiveRetirement()
            if (!handler.post { if (parked) resumeRetirement() else stop() }) {
                synchronized(ownersLock) {
                    activeRetirements.remove(this)
                    ownersLock.notifyAll()
                }
            }
        }
    }

    private inline fun guarded(action: () -> Unit) {
        if (stopping || fallback) return
        if (closed.get() || !isCurrent()) { stop(); return }
        try {
            action()
        } catch (failure: Throwable) {
            fail(failure.javaClass.simpleName)
        }
    }

    private val captureRetry = Runnable { guarded { if (captureRetryUntil != 0L) capture(retry = true) } }
    private fun capture(retry: Boolean = false) {
        val tex = checkNotNull(egl.texture)
        if (!retry) {
            handler.removeCallbacks(captureRetry)
            if (captureRetryUntil != 0L) {
                missed++
                captureRetryUntil = 0L
                if (!bypassFrameBudget && ++failures >= MAX_MISSES) { fail("capture_pressure"); return }
                if (checkZeroMidpointStartup()) return
            }
            tex.updateTexImage()
        }
        val pts = tex.timestamp
        val now = System.nanoTime()
        if (abs(checkNotNull(playback).rate() - 1.0) > 0.01) { fail("speed"); return }
        // Check EGL window extent on every frame so SR standby/active transitions stay in sync
        // with resize/PiP without a 1-second stale-extent window or out-of-bounds backbuffer copies.
        if (!egl.extentUnchanged()) {
            if (visualEnabled && srState != SrChainState.DISABLED) {
                egl.syncExtent()
                if (srConfig.enabled &&
                    backingSurfaceTexture != null &&
                    srState != SrChainState.FAULTED &&
                    hostReapplyAttempts < VisualSurfaceTextureSizer.MAX_HOST_REAPPLY_ATTEMPTS &&
                    VisualSurfaceTextureSizer.shouldReapplyAfterHostResize(
                        srcWidth = sourceWidth,
                        srcHeight = sourceHeight,
                        actualWidth = egl.width,
                        actualHeight = egl.height,
                        displayBounds = displayBounds,
                        enhance1080p = srConfig.enhance1080p
                    )
                ) {
                    hostReapplyAttempts++
                    applySurfaceTextureBufferSize()
                    egl.syncExtent()
                }
                hdrController.refreshTelemetry()
                reconcileSrState(egl.width, egl.height)
            } else if (!visualEnabled &&
                mode == FrameStatus.Backend.QCOM &&
                inPlaceResizeRebuilds < MAX_IN_PLACE_RESIZE_REBUILDS &&
                (ahb || job == 0L) &&
                rebuildQcomWarpInPlace()
            ) {
                // QCOM warp rebuilt in place at the new window extent without tearing down EGL/codec takeover.
            } else {
                fail("window_size"); return
            }
        }
        if (now >= nextPolicyCheck) {
            nextPolicyCheck = now + 1_000_000_000L
            hdrController.refreshTelemetry()
            when (val check = checkRuntimeEligibility()) {
                RuntimeEligibility.Eligible -> Unit
                is RuntimeEligibility.MediaRejected -> { fail("media:${check.reason}", FrameStatus.forMediaReason(check.reason)); return }
                RuntimeEligibility.ColorInitialized -> { fail("color_initialized"); return }
                RuntimeEligibility.ColorChanged -> { fail("color_changed"); return }
                RuntimeEligibility.SourceSizeChanged -> { fail("source_size"); return }
                RuntimeEligibility.DecoderUnavailable -> { fail("decoder_gone"); return }
            }
            if (FrameThermalControl.pauseHeadroom(host.thermalControlEnabled()) { power?.thermalHeadroom(now) } != null) {
                fail("thermal", FrameStatus.Reason.THERMAL); return
            }
        }
        if (previous?.ptsNs == pts) return
        poll()
        if (stopping || fallback) return
        val initialPrev = previous
        val initialGap = if (initialPrev == null) 0L else pts - initialPrev.ptsNs
        val calibratingBeforeFrame = !cadenceCalibrated
        if (!cadenceCalibrated && !retry && initialPrev != null &&
            initialGap in MIN_CALIBRATION_GAP_NS..MAX_CALIBRATION_GAP_NS
        ) {
            calibrationGaps[calibrationCount++] = initialGap
            if (calibrationCount >= CADENCE_CALIBRATION_SAMPLES) {
                if (!applyObservedCadence()) return
            }
        }
        // Re-read previous after cadence adaptation because applyObservedCadence() may call resetTimeline().
        val prev = previous
        val gap = if (prev == null) 0L else pts - prev.ptsNs
        val adjacent = prev != null && (if (retry || !cadenceCalibrated) cadence.matches(gap) else cadence.observe(gap))
        if (cadence.unsuitable) { fail("cadence", FrameStatus.Reason.RATE); return }
        if (prev != null && (gap <= 0 || gap > periodNs * 4 ||
                (anchorPts != Long.MIN_VALUE && abs(now - (anchorNs + pts - anchorPts)) > 180_000_000L))
        ) {
            resetTimeline()
        }
        if (anchorPts == Long.MIN_VALUE) {
            anchorPts = pts
            anchorNs = now
            host.setAudioDelayUs(delayNs / 1_000L)
        }
        // Resolve backend after rebuildQcomWarpInPlace() and poll() so in-place resize uses the live warp.
        val backend = checkNotNull(warp)
        val left = previous
        if (left != null && !left.shown) {
            // A newer input arrived while the prior midpoint was running. Preserve the
            // original, and retire that job without allowing a late frame out of order.
            if (job != 0L && !jobObsolete) {
                jobObsolete = true
                backend.cancel(job)
            }
            if (waitingLeft != null) {
                releaseWaiting(); missed++
                if (!bypassFrameBudget) failures++
                if (checkZeroMidpointStartup()) return
            }
            if (!showOriginal(left)) { fail("original_backpressure"); return }
        }
        tex.getTransformMatrix(transform)
        val captured = backend.capture(egl.oes, transform, ++nextId, pts / 1000L)
        if (captured == null) {
            if (mode == FrameStatus.Backend.RIFE && temporary(backend.lastCaptureStatus())) {
                if (!retry) captureRetryUntil = now + periodNs / 2
                if (System.nanoTime() < captureRetryUntil) {
                    handler.postDelayed(captureRetry, 2)
                    return
                }
            }
            fail("capture_pressure")
            return
        }
        captureRetryUntil = 0L
        val right = Original(captured, pts, anchorNs + (pts - anchorPts) + delayNs)
        previous = right
        try {
            if (left == null) { showOriginal(right); return }
            val due = left.dueNs + gap / 2
            if (adjacent && job == 0L && due > System.nanoTime()) {
                midDue = due
                midPts = left.ptsNs + gap / 2
                if (!ahb && !backend.inputsReady(left.frame, right.frame)) {
                    waitingLeft = left
                    postPoll()
                    return
                }
                val accepted = backend.submit(left.frame, right.frame, due)
                if (accepted > 0L) {
                    job = accepted
                    jobObsolete = false
                    postPoll()
                    return
                }
            }
            showOriginal(right)
            if (!calibratingBeforeFrame || adjacent) {
                missed++
                if (!bypassFrameBudget && ++failures >= MAX_MISSES) fail("midpoint_pressure")
                else checkZeroMidpointStartup()
            }
        } finally {
            if (left != null && waitingLeft !== left) backend.release(left.frame)
        }
    }

    private val pollTask = Runnable { guarded { poll(); if (!fallback && !stopping && (job != 0L || waitingLeft != null)) postPoll() } }
    private fun postPoll() {
        handler.removeCallbacks(pollTask)
        handler.postDelayed(pollTask, ((midDue - System.nanoTime()) / 4_000_000L).coerceIn(1L, 4L))
    }

    private fun poll() {
        val backend = checkNotNull(warp)
        waitingLeft?.let { left ->
            val right = checkNotNull(previous)
            // poll() advances the compact luma readbacks even when no midpoint job exists.
            check(backend.poll() == null)
            if (System.nanoTime() >= midDue) {
                releaseWaiting()
                missed++
                showOriginal(right)
                if (!bypassFrameBudget && ++failures >= MAX_MISSES) fail("readback_deadline")
                else checkZeroMidpointStartup()
            } else if (backend.inputsReady(left.frame, right.frame)) {
                val accepted = backend.submit(left.frame, right.frame, midDue)
                if (accepted > 0L) {
                    job = accepted
                    jobObsolete = false
                    releaseWaiting()
                }
            }
            return
        }
        if (job == 0L) {
            // Progress an abandoned readback or Media's import/release fences before taking the next source slot.
            if (!ahb || mode == FrameStatus.Backend.RIFE) {
                val stray = backend.poll()
                if (stray != null) {
                    stray.frame?.let(backend::release)
                    error("unexpected midpoint receipt")
                }
            }
            return
        }
        val receipt = backend.poll()
        if (receipt == null) {
            val now = System.nanoTime()
            val workerTimeout = if (bypassFrameBudget) maxOf(periodNs * 12L, WORKER_HANG_SAFETY_NS) else periodNs * 3L
            if (now > midDue + workerTimeout) { fail("worker_timeout"); return }
            if (now >= midDue) {
                previous?.let { if (!it.shown) showOriginal(it) }
                if (bypassFrameBudget && now > midDue + periodNs * 3L && !jobObsolete) {
                    jobObsolete = true
                    backend.cancel(job)
                }
            }
            return
        }
        check(receipt.jobId == job)
        job = 0L
        handler.removeCallbacks(pollTask)
        lastWorkNs = receipt.workDurationNs
        val right = previous
        val output = receipt.frame
        val usable = !jobObsolete && right != null && !right.shown && output != null &&
            receipt.status == 0 && receipt.frameKind == 2 && System.nanoTime() < midDue
        try {
            if (usable && draw(checkNotNull(output), midDue, midPts, midpoint = true)) {
                failures = 0
            } else if (!jobObsolete) {
                missed++
                if (!bypassFrameBudget) failures++
            }
        } finally {
            if (output != null) backend.release(output)
        }
        if (right != null && !right.shown) showOriginal(right)
        if (receipt.status != 0 && receipt.status != -9 && !(jobObsolete && receipt.status == -13) ||
            (!bypassFrameBudget && failures >= MAX_MISSES)) fail("worker:${receipt.status}")
        else checkZeroMidpointStartup()
    }

    private fun checkZeroMidpointStartup(): Boolean {
        if (midpoints == 0L && missed >= MAX_MISSES) {
            fail("midpoint_zero_startup")
            return true
        }
        return false
    }

    private fun applyObservedCadence(): Boolean {
        cadenceCalibrated = true
        val normalized = normalizeObservedCadence(calibrationGaps, calibrationCount) ?: return true
        val adaptedTarget = FrameRateTarget.midpoint(
            normalized.toFloat(),
            requestedTargetFps ?: host.maxFps(),
            FrameCaptureBridge.displayModes(host.context()),
            host.displayLimitHz()
        )
        if (adaptedTarget == null) {
            fail("cadence", FrameStatus.Reason.RATE)
            return false
        }
        val changed = adaptedTarget != targetFps || abs(sourceFps - normalized.toFloat()) > 0.5f
        sourceFps = normalized.toFloat()
        targetFps = adaptedTarget
        periodNs = (2_000_000_000.0 / adaptedTarget).roundToLong()
        delayNs = periodNs + periodNs / 2
        cadence = FrameQcomCadence(periodNs)
        if (changed) {
            egl.updateFrameRate(display, adaptedTarget)
            power?.close()
            power = FramePowerAdvisor(host.context(), periodNs / 2)
            resetTimeline()
            if (midpoints == 0L) missed = 0L
            host.log("$logName.cadence.adapted", "sourceFps=$normalized target=$adaptedTarget")
        }
        return true
    }

    private fun rebuildQcomWarpInPlace(): Boolean {
        egl.syncExtent()
        if (!validExtent(egl.width, egl.height)) return false
        return try {
            if (job != 0L) {
                val backend = warp ?: return false
                if (!jobObsolete) {
                    jobObsolete = true
                    backend.cancel(job)
                }
                val receipt = backend.poll() ?: return false
                job = 0L
                receipt.frame?.let(backend::release)
            }
            resetTimeline()
            warp?.close()
            warp = null
            warp = openBackend(egl.width, egl.height)
            preparedWidth = egl.width
            preparedHeight = egl.height
            inPlaceResizeRebuilds++
            host.log("$logName.window.rebuilt", "output=${egl.width}x${egl.height} count=$inPlaceResizeRebuilds")
            true
        } catch (_: Throwable) {
            false
        }
    }

    private val originalRetry = Runnable { guarded {
        val frame = blockedOriginal
        if (frame != null && frame === previous && !frame.shown) showOriginal(frame)
    } }
    private fun showOriginal(frame: Original): Boolean {
        if (!draw(frame.frame, frame.dueNs, frame.ptsNs, midpoint = false)) {
            val deadline = if (bypassFrameBudget) maxOf(periodNs * 8L, ORIGINAL_HANG_SAFETY_NS) else periodNs
            if (System.nanoTime() >= frame.dueNs + deadline) fail("original_deadline")
            else {
                blockedOriginal = frame
                handler.removeCallbacks(originalRetry)
                handler.postDelayed(originalRetry, 2)
            }
            return false
        }
        blockedOriginal = null
        handler.removeCallbacks(originalRetry)
        frame.shown = true
        return true
    }

    private fun applySurfaceTextureBufferSize() {
        val applied = VisualSurfaceTextureSizer.apply(
            surfaceTexture = backingSurfaceTexture,
            srcWidth = sourceWidth,
            srcHeight = sourceHeight,
            displayBounds = displayBounds,
            enhance1080p = srConfig.enhance1080p,
            resetToSourceWhenNoTarget = false
        )
        if (applied) resizedSurfaceTexture = true
    }

    private fun restoreSurfaceTextureBufferSize() {
        VisualSurfaceTextureSizer.restore(
            surfaceTexture = backingSurfaceTexture,
            srcWidth = sourceWidth,
            srcHeight = sourceHeight,
            wasResized = resizedSurfaceTexture
        )
        resizedSurfaceTexture = false
    }

    private fun canChainSr(outWidth: Int, outHeight: Int): Boolean =
        canChainSrForExtent(mode, sourceWidth, sourceHeight, outWidth, outHeight, srConfig)

    private fun canChainHdr(outWidth: Int, outHeight: Int): Boolean {
        if (!effectiveHdr.enabled || backingSurfaceTexture != null) return false
        if (mode == FrameStatus.Backend.QCOM && (outWidth < sourceWidth || outHeight < sourceHeight)) return false
        return true
    }

    private fun canChainVisual(outWidth: Int, outHeight: Int): Boolean =
        (srConfig.enabled && canChainSr(outWidth, outHeight)) || canChainHdr(outWidth, outHeight)

    private fun ensureSrPipelineActive(): Boolean {
        if (srState == SrChainState.FAULTED || !visualEnabled) return false
        val existing = srPipeline
        if (existing != null && existing.isReady) {
            srState = SrChainState.ACTIVE
            return true
        }
        val preferredTransfer = if (hdrController.preferredHdrColorSpace == FrameQcomEgl.SurfaceColorSpace.BT2020_HLG) {
            VisualHdrTransfer.HLG10
        } else {
            VisualHdrTransfer.PQ10
        }
        val pipeline = VisualSrGlPipeline(srConfig, effectiveHdr) { ev, dt -> host.log(ev, dt) }
        return if (pipeline.prepare(preferredTransfer)) {
            srPipeline = pipeline
            srState = SrChainState.ACTIVE
            true
        } else {
            pipeline.release()
            srState = SrChainState.FAULTED
            host.log("sr.chain.bypassed", "init_failed")
            false
        }
    }

    private fun faultSrChain(reason: String) {
        srPipeline?.release()
        srPipeline = null
        srState = SrChainState.FAULTED
        host.log("sr.chain.bypassed", reason)
    }

    private fun reconcileSrState(outWidth: Int, outHeight: Int) {
        val previous = srState
        val eligible = canChainVisual(outWidth, outHeight)
        val next = transitionSrChainState(previous, eligible)
        when (next) {
            SrChainState.ACTIVE -> {
                if (ensureSrPipelineActive()) {
                    srPipeline?.resetHistory()
                    if (previous == SrChainState.STANDBY) {
                        host.log("sr.chain.active", "${sourceWidth}x${sourceHeight}->${outWidth}x${outHeight}")
                    }
                }
            }
            SrChainState.STANDBY -> {
                if (previous == SrChainState.ACTIVE) {
                    hdrController.forceSdr(egl, display, logName)
                    srPipeline?.releaseScratchTargets()
                    host.log("sr.chain.standby", "${sourceWidth}x${sourceHeight}->${outWidth}x${outHeight}")
                }
                srState = SrChainState.STANDBY
            }
            SrChainState.DISABLED, SrChainState.FAULTED -> {
                srState = next
            }
        }
    }

    private fun drawWarp(frame: Any, width: Int, height: Int, midpoint: Boolean): Boolean {
        return try {
            checkNotNull(warp).draw(frame, width, height)
            true
        } catch (pressure: PluginWindowBackpressureException) {
            if (mode == FrameStatus.Backend.RIFE && (temporary(pressure.status) || midpoint && pressure.status == -9)) return false
            throw pressure
        }
    }

    private fun drawVfiFallbackToScreen(frame: Any, midpoint: Boolean): Boolean {
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        GLES30.glDisable(GLES30.GL_SCISSOR_TEST)
        GLES30.glColorMask(true, true, true, true)
        GLES30.glViewport(0, 0, egl.width, egl.height)
        GLES30.glClearColor(0f, 0f, 0f, 1f)
        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)
        return drawWarp(frame, egl.width, egl.height, midpoint)
    }

    private fun draw(frame: Any, dueNs: Long, ptsNs: Long, midpoint: Boolean): Boolean {
        val pipeline = srPipeline
        if (srState == SrChainState.ACTIVE && pipeline != null && pipeline.isReady && canChainVisual(egl.width, egl.height)) {
            val hdrState = hdrController.reconcile(egl, display, egl.width, egl.height, logName) {
                pipeline.resetHistory()
            }
            if (!egl.connected) {
                fail("hdr_surface_lost")
                return false
            }
            if (mode == FrameStatus.Backend.RIFE) {
                // RIFE AHB mgm_android_draw renders directly into the currently bound FBO (zero copy).
                if (pipeline.bindExternalInputFbo(sourceWidth, sourceHeight)) {
                    val drawn = try {
                        drawWarp(frame, sourceWidth, sourceHeight, midpoint)
                    } finally {
                        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
                    }
                    if (!drawn) return false
                    val rendered = runCatching {
                        pipeline.renderCurrentLrToScreen(
                            srcWidth = sourceWidth,
                            srcHeight = sourceHeight,
                            ptsNs = ptsNs,
                            outWidth = egl.width,
                            outHeight = egl.height,
                            hdrOutputActive = hdrState.active,
                            hdrBoost = hdrState.boost,
                            hdrTransfer = hdrState.transfer,
                            hlgDiffuseWhite = hdrState.hlgDiffuseWhite
                        )
                    }.getOrDefault(false)
                    if (!rendered) {
                        faultSrChain("rife_render")
                        hdrController.forceSdr(egl, display, logName)
                        if (!egl.connected) { fail("hdr_surface_lost"); return false }
                        if (!drawVfiFallbackToScreen(frame, midpoint)) return false
                    }
                } else {
                    faultSrChain("rife_fbo")
                    hdrController.forceSdr(egl, display, logName)
                    if (!egl.connected) { fail("hdr_surface_lost"); return false }
                    if (!drawVfiFallbackToScreen(frame, midpoint)) return false
                }
            } else {
                // QCOM GlesMotionWarp binds FBO 0 internally; capture bottom-left LR region on-GPU,
                // then overwrite the full display surface with SR/HDR output before swap.
                if (!drawWarp(frame, sourceWidth, sourceHeight, midpoint)) return false
                val captured = runCatching {
                    pipeline.captureDefaultFramebufferToLr(sourceWidth, sourceHeight)
                }.getOrDefault(false)
                val rendered = captured && runCatching {
                    pipeline.renderCurrentLrToScreen(
                        srcWidth = sourceWidth,
                        srcHeight = sourceHeight,
                        ptsNs = ptsNs,
                        outWidth = egl.width,
                        outHeight = egl.height,
                        hdrOutputActive = hdrState.active,
                        hdrBoost = hdrState.boost,
                        hdrTransfer = hdrState.transfer,
                        hlgDiffuseWhite = hdrState.hlgDiffuseWhite
                    )
                }.getOrDefault(false)
                if (!rendered) {
                    faultSrChain(if (!captured) "qcom_capture" else "qcom_render")
                    hdrController.forceSdr(egl, display, logName)
                    if (!egl.connected) { fail("hdr_surface_lost"); return false }
                    if (!drawVfiFallbackToScreen(frame, midpoint)) return false
                }
            }
        } else {
            // Non-chained frame (e.g. QCOM shrunk back to portrait half-screen or HDR bypassed):
            // unconditionally reset window surface to SDR and headroom to 1.0f.
            hdrController.forceSdr(egl, display, logName)
            if (!egl.connected) {
                fail("hdr_surface_lost")
                return false
            }
            if (!drawWarp(frame, egl.width, egl.height, midpoint)) return false
        }
        egl.swap(dueNs)
        val submitted = System.nanoTime()
        if (midpoint) {
            inPlaceResizeRebuilds = 0
            if (++midpoints == 1L) {
                StartupTrace.mark("plugin.effect.frame_submit")
                host.onStatus(FrameStatus.Active(sourceFps, targetFps, mode))
            }
        } else originals++
        host.onFrameSubmitted(dueNs, submitted)
        if (host.diagnostics()) host.log("$logName.submit", "kind=${if (midpoint) "midpoint" else "original"} dueNs=$dueNs swapNs=$submitted ptsUs=${ptsNs / 1000L}")
        if (submitted - lastReport > 5_000_000_000L) { lastReport = submitted; report() }
        return true
    }

    private fun report() = host.log("$logName.window", "originals=$originals midpoints=$midpoints missed=$missed tsRejected=${egl.timestampRejected} workNs=$lastWorkNs")

    private fun checkRuntimeEligibility(): RuntimeEligibility {
        val codec = decoder.get() ?: return RuntimeEligibility.DecoderUnavailable
        val format = runCatching { codec.outputFormat }.getOrNull() ?: return RuntimeEligibility.DecoderUnavailable
        val input = runCatching { codec.inputFormat }.getOrNull()?.let(FrameCaptureBridge::values)
        val output = FrameCaptureBridge.values(format)
        val rawW = runCatching { if (format.containsKey(MediaFormat.KEY_WIDTH)) format.getInteger(MediaFormat.KEY_WIDTH) else null }.getOrNull()
        val rawH = runCatching { if (format.containsKey(MediaFormat.KEY_HEIGHT)) format.getInteger(MediaFormat.KEY_HEIGHT) else null }.getOrNull()
        val effectiveRotation = FrameCaptureBridge.formatRotation(format) ?: configuredRotation
        val (rotatedRawW, rotatedRawH) = if (rawW != null && rawH != null) {
            FrameCaptureBridge.applyRotationToExtent(rawW, rawH, effectiveRotation)
        } else {
            rawW to rawH
        }
        val (outputWidth, outputHeight) = FrameCaptureBridge.formatExtent(
            format,
            sourceWidth,
            sourceHeight,
            fallbackRotation = configuredRotation
        ) ?: (sourceWidth to sourceHeight)
        val wasOutputColorConfirmed = outputColorConfirmed
        if (!outputColorConfirmed && output.colorStandard != null) {
            outputColorConfirmed = true
        }
        return evaluateRuntimeEligibility(
            mode = mode,
            sourceWidth = sourceWidth,
            sourceHeight = sourceHeight,
            configuredSource = source,
            input = input,
            output = output,
            audio = host.audio(),
            outputWidth = outputWidth,
            outputHeight = outputHeight,
            initialColorStandard = initialColorStandard,
            protectedContent = protectedContent,
            secureDecoder = secureDecoder,
            tunneled = tunneled,
            codecName = runCatching { codec.name }.getOrNull(),
            rawOutputWidth = rotatedRawW,
            rawOutputHeight = rotatedRawH,
            outputColorInitializedBefore = wasOutputColorConfirmed
        )
    }

    private fun resetTimeline() {
        handler.removeCallbacks(originalRetry)
        handler.removeCallbacks(captureRetry)
        blockedOriginal = null
        captureRetryUntil = 0L
        when (val backend = warp) {
            is FrameWindowEpoch -> backend.invalidate()
            else -> {
                if (mode == FrameStatus.Backend.RIFE) {
                    backend?.invalidate()
                } else if (job != 0L && !jobObsolete) {
                    backend?.cancel(job)
                }
            }
        }
        jobObsolete = true
        releaseWaiting()
        previous?.let { warp?.release(it.frame) }
        previous = null
        srPipeline?.resetSceneAndHistory()
        hostReapplyAttempts = 0
        anchorPts = Long.MIN_VALUE
        failures = 0
        nextPolicyCheck = 0L
    }

    private fun releaseWaiting() {
        waitingLeft?.let { warp?.release(it.frame) }
        waitingLeft = null
    }

    private fun registerActiveRetirement() {
        synchronized(ownersLock) {
            if (!released && !parked) {
                activeRetirements.add(this)
            }
        }
    }

    private fun fail(reason: String, nativeReason: FrameStatus.Reason? = null) {
        if (fallback) return
        output.revoke()
        host.log("$logName.fallback", reason)
        fallback = true
        failureReason = reason
        allowNextBackend = nativeReason == null
        if (nativeReason != null) host.onStatus(FrameStatus.Inactive(nativeReason))
        registerActiveRetirement()
        // Let the active capture/draw callback return its local frame references first.
        if (!handler.post(::stop)) {
            synchronized(ownersLock) {
                activeRetirements.remove(this)
                ownersLock.notifyAll()
            }
        }
    }

    private fun stop() {
        if (released || parked) return
        if (!stopping) {
            stopping = true
            registerActiveRetirement()
            handler.removeCallbacks(pollTask)
            handler.removeCallbacks(originalRetry)
            handler.removeCallbacks(captureRetry)
            blockedOriginal = null
            egl.texture?.setOnFrameAvailableListener(null)
            if (connectedToCodec && isCurrent()) host.setAudioDelayUs(0)
            report()
        }
        // Disconnect EGL first. A failed retirement keeps this context and its GPU
        // resources on the original owner until the library confirms release.
        try {
            // The platform call from a repeated host setOutputSurface may still be executing.
            // No generation or codec operation runs under the borrow lock.
            check(output.revoke()) { "host_output_in_flight" }
            hdrController.resetHeadroom()
            egl.disconnect()
            restoreSurfaceTextureBufferSize()
            playback?.let { route ->
                if (connectedToCodec && decoder.get() != null && route.isCurrent() && !restored) {
                    check(route.attach(route.display)) { "decoder_restore" }
                    restored = true
                }
                if (allowNextBackend && !closed.get() && route.isCurrent()) {
                    val current = route.isCurrent
                    val next = route.onBackendFailed
                    val reason = failureReason
                    val hadMidpoint = midpoints > 0L
                    afterRetirement = { if (!closed.get() && current()) next(reason, hadMidpoint) }
                }
                // A late GPU fence needs its EGL owner, but no longer needs the player's
                // surface, rate reader, activity callbacks or audio/thermal context.
                playback = null
                rifeFactory = null
                power?.close()
                power = null
            }
            preflightRetirement?.close()
            preflightRetirement = null
            if (job != 0L) {
                val backend = checkNotNull(warp)
                if (ahb) {
                    if (!jobObsolete) {
                        jobObsolete = true
                        if (mode == FrameStatus.Backend.RIFE) backend.invalidate() else backend.cancel(job)
                    }
                    val receipt = backend.poll()
                    if (receipt != null) {
                        job = 0L
                        receipt.frame?.let(backend::release)
                    } else if (mode == FrameStatus.Backend.RIFE) {
                        error("AHB job still retiring")
                    }
                } else {
                    // Media 1.2.2's PBO close waits for its Future without a deadline.
                    // Poll first on the owner, using the same bounded retirement retries as AHB.
                    val receipt = checkNotNull(backend.poll()) { "PBO job still retiring" }
                    check(receipt.jobId == job)
                    job = 0
                    receipt.frame?.let(backend::release)
                }
            }
            releaseWaiting()
            previous?.let { warp?.release(it.frame) }
            previous = null
            srPipeline?.release()
            srPipeline = null
            srState = if (visualEnabled) SrChainState.FAULTED else SrChainState.DISABLED
            warp?.close()
            job = 0L
            warp = null
            egl.close()
            synchronized(ownersLock) {
                released = true
                unresolvedOwners.remove(this)
                activeRetirements.remove(this)
                ownersLock.notifyAll()
            }
            thread.quitSafely()
            val next = afterRetirement
            afterRetirement = null
            next?.invoke()
        } catch (failure: Throwable) {
            if (++stopAttempts <= MAX_RETIRE_RETRIES) {
                val delayMs = if (stopAttempts == 1) 40L else 150L * stopAttempts
                handler.postDelayed(::stop, delayMs)
            } else {
                // Unproven fences or a still-attached codec must keep their original owner/context.
                // Suspend new QCOM admissions; a subsequent codec lifecycle event can resume cleanup.
                synchronized(ownersLock) {
                    parked = true
                    activeRetirements.remove(this)
                    unresolvedOwners.add(this)
                    ownersLock.notifyAll()
                }
                observer.get()?.log("$logName.retirement.parked", "restored=$restored cause=${failure.javaClass.simpleName}")
            }
        }
    }

    private fun resumeRetirement() {
        parked = false
        stopAttempts = 0
        stop()
    }

    internal enum class SrChainState {
        DISABLED,
        STANDBY,
        ACTIVE,
        FAULTED
    }

    internal sealed interface RuntimeEligibility {
        object Eligible : RuntimeEligibility
        data class MediaRejected(val reason: FrameMediaPolicy.Reason) : RuntimeEligibility
        object ColorInitialized : RuntimeEligibility
        object ColorChanged : RuntimeEligibility
        object SourceSizeChanged : RuntimeEligibility
        object DecoderUnavailable : RuntimeEligibility
    }

    companion object {
        private const val MAX_MISSES = 12
        private const val MAX_RETIRE_RETRIES = 4
        private const val MAX_IN_PLACE_RESIZE_REBUILDS = 4
        private const val CADENCE_CALIBRATION_SAMPLES = 6
        private const val MIN_CALIBRATION_GAP_NS = 10_000_000L
        private const val MAX_CALIBRATION_GAP_NS = 120_000_000L
        private const val ACTIVE_RETIREMENT_WAIT_NS = 400_000_000L
        private const val WORKER_HANG_SAFETY_NS = 500_000_000L
        private const val ORIGINAL_HANG_SAFETY_NS = 250_000_000L
        internal const val VULKAN_QCOM_UNAVAILABLE_MESSAGE = "Vulkan QCOM block matcher unavailable"
        internal const val COMPACT_LUMA_AHB_PREFLIGHT_FAILED_MESSAGE = "compact luma AHB preflight failed"
        internal const val QCOM_PLUGIN_NOT_READY_MESSAGE = "QCOM plugin capability unavailable"
        private fun temporary(status: Int) = status == -7 || status == -8 || status == -12
        private val ownersLock = Object()
        private val unresolvedOwners = mutableSetOf<FrameQcomBridge>()
        private val activeRetirements = mutableSetOf<FrameQcomBridge>()
        private var nextRetirementWakeNs = 0L
        private val qcomUnavailable = AtomicBoolean(false)

        internal fun normalizeObservedCadence(gapsNs: LongArray, count: Int = gapsNs.size): Int? {
            val n = minOf(count, gapsNs.size)
            if (n <= 0) return null
            val copy = gapsNs.copyOf(n)
            copy.sort()
            val medianNs = copy[n / 2]
            if (medianNs <= 0L) return null
            val observedFps = (1_000_000_000.0 / medianNs).toFloat()
            return FrameRateTarget.normalizeSource(observedFps)
        }

        internal fun isQcomUnavailable(): Boolean = qcomUnavailable.get()

        internal fun resetQcomUnavailableForTest() {
            qcomUnavailable.set(false)
        }

        internal fun openQcomBackend(
            width: Int,
            height: Int,
            tryAhb: Boolean,
            createWarp: (Int, Int, Boolean, Boolean) -> PluginFrameWindowBackend
        ): Pair<PluginFrameWindowBackend, Boolean> {
            if (qcomUnavailable.get()) {
                throw IllegalStateException(VULKAN_QCOM_UNAVAILABLE_MESSAGE)
            }
            fun invoke(asyncReadback: Boolean, useAhb: Boolean, latchOnMissingMatcher: Boolean): PluginFrameWindowBackend = try {
                createWarp(width, height, asyncReadback, useAhb)
            } catch (error: LinkageError) {
                qcomUnavailable.set(true)
                throw error
            } catch (failure: IllegalStateException) {
                if (latchOnMissingMatcher && failure.message == VULKAN_QCOM_UNAVAILABLE_MESSAGE) {
                    qcomUnavailable.set(true)
                }
                throw failure
            }
            if (tryAhb) {
                try {
                    return invoke(asyncReadback = false, useAhb = true, latchOnMissingMatcher = false) to true
                } catch (failure: IllegalStateException) {
                    // On newer Adreno/Android drivers, AHB zero-copy creation can throw either
                    // COMPACT_LUMA_AHB_PREFLIGHT_FAILED_MESSAGE or VULKAN_QCOM_UNAVAILABLE_MESSAGE
                    // while async PBO still works. Always retry async PBO before latching off QCOM.
                    if (failure.message != COMPACT_LUMA_AHB_PREFLIGHT_FAILED_MESSAGE &&
                        failure.message != VULKAN_QCOM_UNAVAILABLE_MESSAGE
                    ) {
                        throw failure
                    }
                }
            }
            return invoke(asyncReadback = true, useAhb = false, latchOnMissingMatcher = true) to false
        }

        internal fun supportsSdrWindowColorStandard(colorStandard: Int?): Boolean =
            FrameHostMediaSignals.windowColorCode(colorStandard) != null

        internal fun evaluateRuntimeEligibility(
            mode: FrameStatus.Backend,
            sourceWidth: Int,
            sourceHeight: Int,
            configuredSource: FrameHostMediaSignals.Values,
            input: FrameHostMediaSignals.Values?,
            output: FrameHostMediaSignals.Values,
            audio: FrameMediaPolicy.Audio,
            outputWidth: Int,
            outputHeight: Int,
            initialColorStandard: Int?,
            protectedContent: Boolean = false,
            secureDecoder: Boolean = false,
            tunneled: Boolean = false,
            codecName: String? = null,
            rawOutputWidth: Int? = null,
            rawOutputHeight: Int? = null,
            outputColorInitializedBefore: Boolean = true
        ): RuntimeEligibility {
            val currentSource = input?.let(configuredSource::fillFrom) ?: configuredSource
            val actual = output.fillFrom(currentSource)
            val merged = currentSource.fillFrom(actual)
            val decodedDepth = FrameHostMediaSignals.decodedBitDepth(output, currentSource)
            val signal = FrameHostMediaSignals.signal(merged, decodedDepth)
            val decoded = FrameHostMediaSignals.signal(actual, decodedDepth)
            fun evidence(value: Boolean) = if (value) FrameMediaPolicy.Evidence.YES else FrameMediaPolicy.Evidence.NO
            val isProtected = protectedContent || FrameHostMediaSignals.hasProtectedSignal(merged)
            val isSecure = secureDecoder || (codecName?.endsWith(".secure") == true) ||
                FrameHostMediaSignals.hasSecureSignal(merged)
            val isTunneled = tunneled || FrameHostMediaSignals.hasTunneledSignal(merged)
            val decision = FrameMediaPolicy.evaluate(FrameMediaPolicy.Snapshot(
                sourceWidth, sourceHeight, signal, decoded,
                FrameMediaPolicy.Capture.VERIFIED_SDR_RGB8, evidence(isProtected),
                evidence(isSecure), evidence(isTunneled), audio, codecInput = input?.let { FrameHostMediaSignals.signal(it) }
            ))
            if (!decision.eligible) return RuntimeEligibility.MediaRejected(decision.reason)
            if (mode == FrameStatus.Backend.QCOM) {
                if (FrameHostMediaSignals.converterStandard(signal.standard) == null ||
                    FrameHostMediaSignals.converterStandard(decoded.standard) == null) {
                    return RuntimeEligibility.MediaRejected(FrameMediaPolicy.Reason.UNSUPPORTED_COLOR)
                }
            } else if (!supportsSdrWindowColorStandard(actual.colorStandard)) {
                return RuntimeEligibility.ColorChanged
            } else if (actual.colorStandard != initialColorStandard) {
                return if (!outputColorInitializedBefore && output.colorStandard != null) {
                    RuntimeEligibility.ColorInitialized
                } else {
                    RuntimeEligibility.ColorChanged
                }
            }
            val alignmentMatch = outputWidth > 0 && outputHeight > 0 &&
                abs(outputWidth - sourceWidth) < 64 && abs(outputHeight - sourceHeight) < 64
            val codedPaddingMatch = rawOutputWidth != null && rawOutputHeight != null &&
                rawOutputWidth == sourceWidth && rawOutputHeight == sourceHeight &&
                outputWidth in (sourceWidth - 64)..sourceWidth &&
                outputHeight in (sourceHeight - 64)..sourceHeight
            if ((outputWidth != sourceWidth || outputHeight != sourceHeight) && !alignmentMatch && !codedPaddingMatch) {
                return RuntimeEligibility.SourceSizeChanged
            }
            return RuntimeEligibility.Eligible
        }

        private fun ownersReady(): Boolean {
            val mainLooper = runCatching { Looper.getMainLooper() }.getOrNull()
            val isMainThread = mainLooper != null && runCatching { Looper.myLooper() === mainLooper }.getOrDefault(false)
            val waitDeadlineNs = System.nanoTime() + ACTIVE_RETIREMENT_WAIT_NS
            synchronized(ownersLock) {
                while (activeRetirements.isNotEmpty()) {
                    if (isMainThread) return false
                    val remainingMs = (waitDeadlineNs - System.nanoTime()) / 1_000_000L
                    if (remainingMs <= 0L) return false
                    try {
                        ownersLock.wait(remainingMs)
                    } catch (_: InterruptedException) {
                        Thread.currentThread().interrupt()
                        return false
                    }
                }
            }
            val owners = synchronized(ownersLock) {
                if (unresolvedOwners.isEmpty()) return true
                val now = System.nanoTime()
                if (now < nextRetirementWakeNs) return false
                nextRetirementWakeNs = now + 3_000_000_000L
                unresolvedOwners.toList()
            }
            // An old codec may already have left the registry when its last fence retired.
            // New admission wakes a bounded cleanup on the original owner; never steals its EGL context.
            val checked = CountDownLatch(owners.size)
            for (owner in owners) {
                if (!owner.handler.post {
                    try { if (owner.parked) owner.resumeRetirement() } finally { checked.countDown() }
                }) checked.countDown()
            }
            if (!isMainThread) {
                try { checked.await(120, TimeUnit.MILLISECONDS) } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                }
            }
            return synchronized(ownersLock) { unresolvedOwners.isEmpty() && activeRetirements.isEmpty() }
        }

        internal fun canChainSrForExtent(
            mode: FrameStatus.Backend,
            sourceWidth: Int,
            sourceHeight: Int,
            outWidth: Int,
            outHeight: Int,
            srConfig: VisualSrConfig
        ): Boolean {
            if (!VisualSrPolicy.canActivateForExtent(sourceWidth, sourceHeight, outWidth, outHeight, srConfig)) {
                return false
            }
            // QCOM GlesMotionWarp binds FBO 0 internally; backbuffer must cover sourceWidth x sourceHeight
            // so glCopyTexSubImage2D can capture the full interpolated frame before SR overwrites FBO 0.
            if (mode == FrameStatus.Backend.QCOM && (outWidth < sourceWidth || outHeight < sourceHeight)) {
                return false
            }
            return true
        }

        internal fun transitionSrChainState(current: SrChainState, canChain: Boolean): SrChainState = when (current) {
            SrChainState.DISABLED -> SrChainState.DISABLED
            SrChainState.FAULTED -> SrChainState.FAULTED
            SrChainState.STANDBY, SrChainState.ACTIVE -> if (canChain) SrChainState.ACTIVE else SrChainState.STANDBY
        }

        internal fun resolvePreparedExtent(
            sourceWidth: Int,
            sourceHeight: Int,
            probedWindowExtent: Pair<Int, Int>?,
            srEnabled: Boolean,
            hasBackingSurfaceTexture: Boolean,
            displayBounds: Pair<Int, Int>?,
            enhance1080p: Boolean = true
        ): Pair<Int, Int> {
            if (srEnabled && hasBackingSurfaceTexture && displayBounds != null) {
                VisualSrPolicy.surfaceTextureTargetExtent(
                    srcWidth = sourceWidth,
                    srcHeight = sourceHeight,
                    displayWidth = displayBounds.first,
                    displayHeight = displayBounds.second,
                    enhance1080p = enhance1080p
                )?.let { return it }
            }
            return probedWindowExtent ?: (sourceWidth to sourceHeight)
        }

        private fun validExtent(w: Int, h: Int) = w in 1..4096 && h in 1..4096 && w.toLong() * h <= 4096L * 2160

        fun create(codec: MediaCodec, display: Surface, width: Int, height: Int, sourceFps: Float,
                   targetFps: Int, source: FrameHostMediaSignals.Values, host: FrameCaptureBridge.Host,
                   isCurrent: () -> Boolean, attach: (Surface) -> Boolean,
                   initialColorStandard: Int? = source.colorStandard,
                   bypassFrameBudget: Boolean = false,
                   protectedContent: Boolean = false,
                   secureDecoder: Boolean = false,
                   tunneled: Boolean = false,
                   srConfig: VisualSrConfig = VisualSrConfig.DISABLED,
                   backingSurfaceTexture: SurfaceTexture? = null,
                   displayBounds: Pair<Int, Int>? = null,
                   hdrConfig: VisualHdrConfig = VisualHdrConfig.DISABLED,
                   targetSurfaceView: SurfaceView? = null,
                   activeDisplayIdProvider: () -> Int = { Display.DEFAULT_DISPLAY },
                   fpsHintExplicit: Boolean = true,
                   configuredRotation: Int? = null,
                   outputFormatReadyAtAttach: Boolean = true,
                   requestedTargetFps: Int? = null,
                   onBackendFailed: (String, Boolean) -> Unit): FrameQcomBridge? {
            val isProtected = protectedContent || FrameHostMediaSignals.hasProtectedSignal(source)
            val isSecure = secureDecoder || runCatching { codec.name.endsWith(".secure") }.getOrDefault(false) ||
                FrameHostMediaSignals.hasSecureSignal(source)
            val isTunneled = tunneled || FrameHostMediaSignals.hasTunneledSignal(source)
            if (qcomUnavailable.get() || isProtected || isSecure || isTunneled || !validExtent(width, height) ||
                !display.isValid || !sourceFps.isFinite() || targetFps !in 24..240 ||
                abs(sourceFps * 2 - targetFps) > 2.1 || !supportsSdrWindowColorStandard(initialColorStandard) ||
                !ownersReady()) return null
            val bridge = FrameQcomBridge(codec, width, height, sourceFps, targetFps, source, FrameStatus.Backend.QCOM,
                bypassFrameBudget, initialColorStandard, isProtected, isSecure, isTunneled, null,
                Playback(display, host, isCurrent, attach, onBackendFailed), srConfig, backingSurfaceTexture, displayBounds,
                hdrConfig, targetSurfaceView?.let(::WeakReference), activeDisplayIdProvider,
                fpsHintExplicit, configuredRotation, outputFormatReadyAtAttach, requestedTargetFps)
            return if (bridge.start()) bridge else null
        }

        fun createRife(codec: MediaCodec, display: Surface, width: Int, height: Int, sourceFps: Float,
                       targetFps: Int, source: FrameHostMediaSignals.Values, host: FrameCaptureBridge.Host,
                       isCurrent: () -> Boolean, attach: (Surface) -> Boolean,
                       openBackend: (Int, Int) -> PluginFrameWindowBackend?,
                       initialColorStandard: Int? = source.colorStandard,
                       bypassFrameBudget: Boolean = false,
                       protectedContent: Boolean = false,
                       secureDecoder: Boolean = false,
                       tunneled: Boolean = false,
                       srConfig: VisualSrConfig = VisualSrConfig.DISABLED,
                       backingSurfaceTexture: SurfaceTexture? = null,
                       displayBounds: Pair<Int, Int>? = null,
                       hdrConfig: VisualHdrConfig = VisualHdrConfig.DISABLED,
                       targetSurfaceView: SurfaceView? = null,
                       activeDisplayIdProvider: () -> Int = { Display.DEFAULT_DISPLAY },
                       fpsHintExplicit: Boolean = true,
                       configuredRotation: Int? = null,
                       outputFormatReadyAtAttach: Boolean = true,
                       requestedTargetFps: Int? = null,
                       onBackendFailed: (String, Boolean) -> Unit): FrameQcomBridge? {
            val isProtected = protectedContent || FrameHostMediaSignals.hasProtectedSignal(source)
            val isSecure = secureDecoder || runCatching { codec.name.endsWith(".secure") }.getOrDefault(false) ||
                FrameHostMediaSignals.hasSecureSignal(source)
            val isTunneled = tunneled || FrameHostMediaSignals.hasTunneledSignal(source)
            if (isProtected || isSecure || isTunneled || !validExtent(width, height) || !display.isValid ||
                !sourceFps.isFinite() || targetFps !in 24..240 ||
                abs(sourceFps * 2 - targetFps) > 2.1 || !ownersReady()) return null
            val bridge = FrameQcomBridge(codec, width, height, sourceFps, targetFps, source, FrameStatus.Backend.RIFE,
                bypassFrameBudget, initialColorStandard, isProtected, isSecure, isTunneled, openBackend,
                Playback(display, host, isCurrent, attach, onBackendFailed), srConfig, backingSurfaceTexture, displayBounds,
                hdrConfig, targetSurfaceView?.let(::WeakReference), activeDisplayIdProvider,
                fpsHintExplicit, configuredRotation, outputFormatReadyAtAttach, requestedTargetFps)
            return if (bridge.start()) bridge else null
        }
    }
}

/** A sporadic seek can restart a timestamp anchor; repeated incompatible intervals must still accumulate. */
internal class FrameQcomCadence(private val periodNs: Long) {
    private var offRate = 0
    val unsuitable: Boolean get() = offRate >= 8

    fun matches(gapNs: Long): Boolean {
        val tolerance = (periodNs + 4L) / 5L
        return gapNs in (periodNs - tolerance)..(periodNs + tolerance)
    }

    fun observe(gapNs: Long): Boolean {
        val matches = matches(gapNs)
        offRate = if (matches) 0 else offRate + 1
        return matches
    }

    fun reset() { offRate = 0 }
}

/** Keep the capture producer alive through the platform call, including a concurrent native restore. */
internal class FrameQcomOutputBorrow<T : Any> {
    private var display: T? = null
    private var input: T? = null
    private var borrowers = 0

    @Synchronized fun connect(display: T, input: T) { this.display = display; this.input = input }
    @Synchronized fun borrow(requested: T): T? {
        if (requested !== display) return null
        val owned = input ?: return null
        borrowers++
        return owned
    }
    @Synchronized fun finish(): Boolean {
        check(borrowers > 0)
        borrowers--
        return input == null && borrowers == 0
    }
    @Synchronized fun revoke(): Boolean {
        display = null
        input = null
        return borrowers == 0
    }
}

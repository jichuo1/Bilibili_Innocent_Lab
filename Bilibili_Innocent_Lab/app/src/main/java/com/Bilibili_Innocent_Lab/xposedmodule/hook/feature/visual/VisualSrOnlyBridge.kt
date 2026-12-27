// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.visual

import android.graphics.SurfaceTexture
import android.media.MediaCodec
import android.os.Handler
import android.os.HandlerThread
import android.view.Surface
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.interpolation.FrameCaptureBridge
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.interpolation.FrameHostMediaSignals
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.interpolation.FramePlaybackBridge
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.interpolation.FrameQcomEgl
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.interpolation.FrameQcomOutputBorrow
import java.lang.ref.WeakReference
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Lightweight standalone GLES 3.0 super-resolution bridge used when:
 * 1. Super-resolution is enabled without frame interpolation; or
 * 2. Frame interpolation is enabled but declined/unavailable (e.g. non-1x speed, high-fps source,
 *    or interpolation plugin not installed).
 *
 * Introduces zero audio delay, zero frame buffering, and dynamically adapts to window resizes
 * (e.g. portrait half-screen <-> fullscreen) without detaching the MediaCodec.
 */
internal class VisualSrOnlyBridge private constructor(
    codec: MediaCodec,
    private var sourceWidth: Int,
    private var sourceHeight: Int,
    private val configuredSource: FrameHostMediaSignals.Values,
    private val srConfig: VisualSrConfig,
    private val protectedContent: Boolean,
    private val secureDecoder: Boolean,
    private val tunneled: Boolean,
    private val backingSurfaceTexture: SurfaceTexture?,
    private val displayBounds: Pair<Int, Int>?,
    private var playback: Playback?
) : FramePlaybackBridge {
    private class Playback(
        val display: Surface,
        val host: FrameCaptureBridge.Host,
        val isCurrent: () -> Boolean,
        val attach: (Surface) -> Boolean
    )

    private val decoder = WeakReference(codec)
    private val thread = HandlerThread("BIL-VisualSr").apply { start() }
    private val handler = Handler(thread.looper)
    private val egl = FrameQcomEgl()
    private val output = FrameQcomOutputBorrow<Surface>()
    private val closed = AtomicBoolean()
    private val transform = FloatArray(16)
    private var srPipeline: VisualSrGlPipeline? = null
    private var connectedToCodec = false
    private var inputArrived = false
    private var stopping = false
    private var released = false
    private var restored = false
    private var resizedSurfaceTexture = false
    private var hostReapplyAttempts = 0
    private var nextEligibilityCheckNs = 0L
    private var framesRendered = 0L
    private var lastReportNs = 0L

    private fun isCurrent(): Boolean = playback?.isCurrent?.invoke() == true
    private fun log(event: String, detail: String) = playback?.host?.log(event, detail)

    /**
     * Phase 1 (before host routes publish): prepares offscreen EGL/OES input and SR shaders,
     * then switches MediaCodec onto our input surface so the real display surface is released
     * before [onPublished] connects EGL to it.
     */
    private fun start(): Boolean {
        val latch = CountDownLatch(1)
        var prepared = false
        handler.post {
            try {
                val route = playback ?: return@post
                if (closed.get() || !route.isCurrent()) return@post
                egl.prepare(sourceWidth, sourceHeight)
                val pipeline = VisualSrGlPipeline(srConfig, requireOesInput = true) { ev, dt ->
                    route.host.log(ev, dt)
                }
                if (!pipeline.prepare()) {
                    pipeline.release()
                    return@post
                }
                srPipeline = pipeline
                egl.texture!!.setOnFrameAvailableListener({
                    if (egl.connected) guarded { onFrameAvailable() } else inputArrived = true
                }, handler)
                prepared = true
            } catch (failure: Throwable) {
                log("sr.only.start_failed", failure.javaClass.simpleName)
                stopInternal()
            } finally {
                latch.countDown()
            }
        }
        val completed = try {
            latch.await(1_500L, TimeUnit.MILLISECONDS)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            false
        }
        if (!completed || !prepared || !isCurrent()) {
            close()
            return false
        }
        val route = playback ?: run {
            close()
            return false
        }
        val codecInput = egl.input ?: run {
            close()
            return false
        }
        if (!runCatching { route.attach(codecInput) }.getOrDefault(false)) {
            log("sr.only.attach_failed", "${sourceWidth}x${sourceHeight}")
            close()
            return false
        }
        output.connect(route.display, codecInput)
        connectedToCodec = true
        return true
    }

    /**
     * Phase 2 (after installer publishes this bridge): claims the real display surface with EGL
     * now that MediaCodec has detached from it and redirects are active.
     */
    override fun onPublished() {
        handler.post {
            guarded {
                val route = playback ?: return@guarded
                if (egl.connected) return@guarded
                applySurfaceTextureBufferSize()
                egl.connect(route.display, fps = 0)
                log(
                    "sr.only.connected",
                    "src=${sourceWidth}x${sourceHeight} out=${egl.width}x${egl.height} st=${backingSurfaceTexture != null}"
                )
                if (inputArrived) {
                    inputArrived = false
                    onFrameAvailable()
                }
            }
        }
    }

    private fun applySurfaceTextureBufferSize() {
        val applied = VisualSurfaceTextureSizer.apply(
            surfaceTexture = backingSurfaceTexture,
            srcWidth = sourceWidth,
            srcHeight = sourceHeight,
            displayBounds = displayBounds,
            enhance1080p = srConfig.enhance1080p,
            resetToSourceWhenNoTarget = true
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

    override fun onFlush() {
        handler.post {
            if (!stopping && !released) {
                hostReapplyAttempts = 0
                srPipeline?.resetSceneAndHistory()
            }
        }
    }

    override fun decoderInputFor(display: Surface): Surface? {
        if (closed.get() || !isCurrent()) return null
        return output.borrow(display)
    }

    override fun finishDecoderInput() {
        if (output.finish()) handler.post { if (stopping && !released) stopInternal() }
    }

    override fun close() {
        if (closed.compareAndSet(false, true)) {
            output.revoke()
            handler.post { stopInternal() }
        }
    }

    private inline fun guarded(action: () -> Unit) {
        if (stopping || released) return
        if (closed.get() || !isCurrent()) {
            stopInternal()
            return
        }
        try {
            action()
        } catch (failure: Throwable) {
            log("sr.only.fallback", failure.javaClass.simpleName)
            stopInternal()
        }
    }

    private fun onFrameAvailable() {
        val tex = egl.texture ?: return
        val pipeline = srPipeline ?: return
        tex.updateTexImage()
        tex.getTransformMatrix(transform)
        val ptsNs = tex.timestamp
        val now = System.nanoTime()

        if (now >= nextEligibilityCheckNs) {
            nextEligibilityCheckNs = now + 1_000_000_000L
            if (!checkStreamStillEligible()) {
                log("sr.only.stream_ineligible", "restore_native")
                stopInternal()
                return
            }
        }

        if (egl.refreshExtent()) {
            if (backingSurfaceTexture != null &&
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
            pipeline.resetHistory()
        }
        val outW = egl.width
        val outH = egl.height
        if (outW <= 0 || outH <= 0) return

        val rendered = pipeline.renderOesToScreen(
            oesTex = egl.oes,
            texMatrix = transform,
            srcWidth = sourceWidth,
            srcHeight = sourceHeight,
            ptsNs = ptsNs,
            outWidth = outW,
            outHeight = outH
        )
        if (!rendered) {
            log("sr.only.render_failed", "${sourceWidth}x${sourceHeight}->${outW}x${outH}")
            stopInternal()
            return
        }
        egl.swapImmediate()
        framesRendered++
        if (now - lastReportNs > 10_000_000_000L) {
            lastReportNs = now
            log("sr.only.stats", "frames=$framesRendered src=${sourceWidth}x${sourceHeight} out=${outW}x${outH} mode=${pipeline.activeModeLabel()}")
        }
    }

    private fun checkStreamStillEligible(): Boolean {
        val codec = decoder.get() ?: return false
        val format = runCatching { codec.outputFormat }.getOrNull() ?: return true
        val input = runCatching { codec.inputFormat }.getOrNull()?.let(FrameCaptureBridge::values)
        val outputVals = FrameCaptureBridge.values(format)
        val codecName = runCatching { codec.name }.getOrNull()
        if (!VisualStreamEligibility.isRuntimeEligible(
                configuredSource = configuredSource,
                input = input,
                output = outputVals,
                protectedContent = protectedContent,
                secureDecoder = secureDecoder,
                tunneled = tunneled,
                codecName = codecName
            )
        ) {
            return false
        }
        FrameCaptureBridge.formatExtent(format, sourceWidth, sourceHeight)?.let { (w, h) ->
            if (w != sourceWidth || h != sourceHeight) {
                if (VisualSrPolicy.isNativeHighResSource(w, h) ||
                    (displayBounds != null &&
                        !VisualSrPolicy.canActivateOnDisplay(w, h, displayBounds.first, displayBounds.second, srConfig))
                ) {
                    log("sr.only.stream_highres", "${w}x${h}")
                    return false
                }
                if (w >= VisualSrPolicy.MIN_DIMENSION && h >= VisualSrPolicy.MIN_DIMENSION) {
                    sourceWidth = w
                    sourceHeight = h
                    hostReapplyAttempts = 0
                    applySurfaceTextureBufferSize()
                    egl.syncExtent()
                    srPipeline?.resetSceneAndHistory()
                }
            }
        }
        return true
    }

    private fun stopInternal() {
        if (released) return
        if (!stopping) {
            stopping = true
            egl.texture?.setOnFrameAvailableListener(null)
        }
        if (!output.revoke()) {
            handler.postDelayed({ stopInternal() }, 50L)
            return
        }
        try {
            srPipeline?.release()
            srPipeline = null
            egl.disconnect()
            restoreSurfaceTextureBufferSize()
            playback?.let { route ->
                if (connectedToCodec && decoder.get() != null && route.isCurrent() && !restored) {
                    restored = runCatching { route.attach(route.display) }.getOrDefault(false)
                }
                playback = null
            }
        } finally {
            try {
                egl.close()
            } catch (_: Throwable) {
            }
            released = true
            thread.quitSafely()
        }
    }

    companion object {
        fun create(
            codec: MediaCodec,
            display: Surface,
            width: Int,
            height: Int,
            configuredSource: FrameHostMediaSignals.Values,
            srConfig: VisualSrConfig,
            host: FrameCaptureBridge.Host,
            isCurrent: () -> Boolean,
            attach: (Surface) -> Boolean,
            protectedContent: Boolean,
            secureDecoder: Boolean,
            tunneled: Boolean,
            backingSurfaceTexture: SurfaceTexture? = null,
            displayBounds: Pair<Int, Int>? = null
        ): VisualSrOnlyBridge? {
            if (!srConfig.enabled || !display.isValid || !isCurrent()) return null
            val bridge = VisualSrOnlyBridge(
                codec = codec,
                sourceWidth = width,
                sourceHeight = height,
                configuredSource = configuredSource,
                srConfig = srConfig,
                protectedContent = protectedContent,
                secureDecoder = secureDecoder,
                tunneled = tunneled,
                backingSurfaceTexture = backingSurfaceTexture,
                displayBounds = displayBounds,
                playback = Playback(display, host, isCurrent, attach)
            )
            return if (bridge.start()) bridge else null
        }
    }
}

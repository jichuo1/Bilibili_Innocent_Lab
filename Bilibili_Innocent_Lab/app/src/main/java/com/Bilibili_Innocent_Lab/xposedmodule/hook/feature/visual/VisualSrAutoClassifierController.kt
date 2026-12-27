// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.visual

import android.opengl.GLES30
import android.os.Handler
import android.os.HandlerThread
import android.os.Process
import java.nio.ByteBuffer
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

/**
 * Zero-stall GLES 3.0 double-buffered PBO sampler + single background CPU classifier for `Auto` SR mode.
 *
 * Lifecycle:
 * - Only instantiated when `config.mode == VisualSrMode.AUTO` (manual `ANIME` / `LIVE` allocate zero GL
 *   objects, zero weights, and zero threads).
 * - GL methods ([prepareGl], [onFrame], [release]) must be called on the owning GL thread.
 * - Classification runs asynchronously on a dedicated background-priority thread (`BIL-VisualAutoCls`)
 *   at ~2 Hz steady state (with two quick initial probes at 0 ms & 250 ms for snappy episode start).
 */
internal class VisualSrAutoClassifierController(
    private val progBlit: Int,
    private val uBlitSrc: Int,
    private val log: (String, String) -> Unit = { _, _ -> }
) {
    private val currentScene = AtomicReference(VisualSrScene.LIVE)
    private val generation = AtomicLong(0L)
    private val workerBusy = AtomicBoolean(false)
    private val released = AtomicBoolean(false)

    // GL-thread-only resources
    private var sampleTex = 0
    private var sampleFbo = 0
    private val pbos = IntArray(2)
    private var pboPending = false
    private var pboSlot = 0
    private var pendingGen = 0L
    private var nextSampleNs = 0L
    private var burstSamples = 0
    private var glReady = false
    private val transferBuf = ByteArray(SAMPLE_BYTES)

    // Background worker (lazily initialized on first submitted frame)
    private var workerThread: HandlerThread? = null
    private var workerHandler: Handler? = null
    private var classifier: AutoSrSceneClassifier? = null
    private var classifierLoadFailed = false
    private var hysteresis: AutoSrModeHysteresis? = null
    private var workerGen = -1L

    @Volatile var lastInferenceMs: Float = 0f
        private set
    @Volatile var lastAnimeProb: Float = 0f
        private set
    @Volatile var inferencesCompleted: Long = 0L
        private set

    val activeScene: VisualSrScene get() = currentScene.get()

    fun prepareGl(): Boolean {
        if (glReady) return true
        val texArr = IntArray(1)
        val fboArr = IntArray(1)
        GLES30.glGenTextures(1, texArr, 0)
        GLES30.glGenFramebuffers(1, fboArr, 0)
        sampleTex = texArr[0]
        sampleFbo = fboArr[0]
        if (sampleTex == 0 || sampleFbo == 0) {
            releaseGl()
            return false
        }
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, sampleTex)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexImage2D(
            GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RGBA8,
            SAMPLE_W, SAMPLE_H, 0, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, null
        )
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, sampleFbo)
        GLES30.glFramebufferTexture2D(
            GLES30.GL_FRAMEBUFFER, GLES30.GL_COLOR_ATTACHMENT0,
            GLES30.GL_TEXTURE_2D, sampleTex, 0
        )
        val status = GLES30.glCheckFramebufferStatus(GLES30.GL_FRAMEBUFFER)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        if (status != GLES30.GL_FRAMEBUFFER_COMPLETE) {
            releaseGl()
            log("sr.auto.fbo_incomplete", "0x${status.toString(16)}")
            return false
        }

        GLES30.glGenBuffers(2, pbos, 0)
        if (pbos[0] == 0 || pbos[1] == 0) {
            releaseGl()
            log("sr.auto.pbo_failed", "gen")
            return false
        }
        for (i in 0 until 2) {
            GLES30.glBindBuffer(GLES30.GL_PIXEL_PACK_BUFFER, pbos[i])
            GLES30.glBufferData(GLES30.GL_PIXEL_PACK_BUFFER, SAMPLE_BYTES, null, GLES30.GL_STREAM_READ)
        }
        GLES30.glBindBuffer(GLES30.GL_PIXEL_PACK_BUFFER, 0)
        glReady = true
        return true
    }

    /**
     * Resets scene state back to safe [VisualSrScene.LIVE] on video switch, seek, or flush.
     * Does NOT need to be called on portrait<->fullscreen window resizes of the same video.
     */
    fun resetScene() {
        generation.incrementAndGet()
        currentScene.set(VisualSrScene.LIVE)
        pboPending = false
        nextSampleNs = 0L
        burstSamples = 0
    }

    /**
     * Called on the GL thread with the current upright 2D low-res source texture [lrTex].
     * Assumes a valid fullscreen VAO is bound and restores FBO / PBO bindings before returning.
     */
    fun onFrame(lrTex: Int, nowNs: Long = System.nanoTime()) {
        if (!glReady || released.get() || classifierLoadFailed) return

        // Step 1: Drain previously scheduled PBO without stalling the GPU pipeline.
        if (pboPending && !workerBusy.get()) {
            val readSlot = pboSlot
            val jobGen = pendingGen
            pboPending = false
            pboSlot = 1 - pboSlot
            if (jobGen == generation.get()) {
                var copied = false
                try {
                    GLES30.glBindBuffer(GLES30.GL_PIXEL_PACK_BUFFER, pbos[readSlot])
                    val mapped = GLES30.glMapBufferRange(
                        GLES30.GL_PIXEL_PACK_BUFFER,
                        0,
                        SAMPLE_BYTES,
                        GLES30.GL_MAP_READ_BIT
                    ) as? ByteBuffer
                    if (mapped != null && mapped.remaining() >= SAMPLE_BYTES) {
                        mapped.get(transferBuf, 0, SAMPLE_BYTES)
                        copied = true
                    }
                    GLES30.glUnmapBuffer(GLES30.GL_PIXEL_PACK_BUFFER)
                } finally {
                    GLES30.glBindBuffer(GLES30.GL_PIXEL_PACK_BUFFER, 0)
                }
                if (copied) {
                    submitToWorker(jobGen)
                }
            }
        }

        // Step 2: Schedule next async downscale + PBO DMA readback at 2 Hz (fast initial 250 ms burst).
        if (!pboPending && !workerBusy.get() && nowNs >= nextSampleNs) {
            try {
                GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, sampleFbo)
                GLES30.glViewport(0, 0, SAMPLE_W, SAMPLE_H)
                GLES30.glUseProgram(progBlit)
                GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
                GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, lrTex)
                if (uBlitSrc >= 0) GLES30.glUniform1i(uBlitSrc, 0)
                GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, 3)

                GLES30.glPixelStorei(GLES30.GL_PACK_ALIGNMENT, 4)
                GLES30.glBindBuffer(GLES30.GL_PIXEL_PACK_BUFFER, pbos[pboSlot])
                GLES30.glReadPixels(
                    0, 0, SAMPLE_W, SAMPLE_H,
                    GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, 0
                )
                pboPending = true
                pendingGen = generation.get()
                val intervalNs = if (burstSamples < 2) INITIAL_BURST_INTERVAL_NS else STEADY_INTERVAL_NS
                burstSamples++
                nextSampleNs = nowNs + intervalNs
            } finally {
                GLES30.glBindBuffer(GLES30.GL_PIXEL_PACK_BUFFER, 0)
                GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
            }
        }
    }

    private fun submitToWorker(jobGen: Long) {
        if (released.get() || !workerBusy.compareAndSet(false, true)) return
        val handler = ensureWorkerHandler()
        if (handler == null) {
            workerBusy.set(false)
            return
        }
        // transferBuf is exclusively owned by worker while workerBusy == true (zero per-frame allocation!).
        val posted = handler.post {
            try {
                runInferenceOnWorker(jobGen)
            } catch (t: Throwable) {
                log("sr.auto.worker_err", t.javaClass.simpleName)
            } finally {
                workerBusy.set(false)
            }
        }
        if (!posted) {
            workerBusy.set(false)
        }
    }

    private fun ensureWorkerHandler(): Handler? {
        workerHandler?.let { return it }
        if (released.get()) return null
        val thread = HandlerThread("BIL-VisualAutoCls", Process.THREAD_PRIORITY_BACKGROUND).apply { start() }
        val handler = Handler(thread.looper)
        workerThread = thread
        workerHandler = handler
        return handler
    }

    private fun runInferenceOnWorker(jobGen: Long) {
        if (released.get() || jobGen != generation.get()) return
        val cls = classifier ?: run {
            val t0 = System.nanoTime()
            val loaded = runCatching { AutoSrSceneClassifier.loadBundled() }.getOrNull()
            if (loaded == null) {
                classifierLoadFailed = true
                log("sr.auto.weights_missing", AutoSrSceneClassifier.BUNDLED_WEIGHTS_RESOURCE)
                return
            }
            classifier = loaded
            hysteresis = AutoSrModeHysteresis(
                enterThreshold = loaded.enterAnimeThreshold,
                exitThreshold = loaded.exitAnimeThreshold
            )
            val loadMs = (System.nanoTime() - t0) / 1_000_000f
            log(
                "sr.auto.loaded",
                "in=${loaded.inputSize} enter=${loaded.enterAnimeThreshold} exit=${loaded.exitAnimeThreshold} loadMs=${String.format(Locale.US, "%.1f", loadMs)}"
            )
            loaded
        }
        val hyst = hysteresis ?: return
        if (workerGen != jobGen) {
            hyst.reset()
            workerGen = jobGen
        }
        val t0 = System.nanoTime()
        val pred = cls.classifyRgba(transferBuf, SAMPLE_W, SAMPLE_H, flipVertical = true)
        val inferMs = (System.nanoTime() - t0) / 1_000_000f
        if (released.get() || jobGen != generation.get()) return

        val nextMode = hyst.update(pred)
        val nextScene = if (nextMode == AutoSrModeHysteresis.Mode.ANIME) VisualSrScene.ANIME else VisualSrScene.LIVE
        lastInferenceMs = inferMs
        lastAnimeProb = pred.probAnime
        inferencesCompleted++

        val prevScene = currentScene.getAndSet(nextScene)
        if (prevScene != nextScene) {
            log(
                "sr.auto.switch",
                "${prevScene.wireValue}->${nextScene.wireValue} pAnime=${String.format(Locale.US, "%.3f", pred.probAnime)} ms=${String.format(Locale.US, "%.1f", inferMs)}"
            )
        }
    }

    fun release() {
        if (!released.compareAndSet(false, true)) return
        generation.incrementAndGet()
        releaseGl()
        val thread = workerThread
        val handler = workerHandler
        workerThread = null
        workerHandler = null
        if (handler != null && thread != null) {
            handler.post {
                classifier = null
                hysteresis = null
                thread.quitSafely()
            }
        }
    }

    private fun releaseGl() {
        glReady = false
        pboPending = false
        if (pbos[0] != 0 || pbos[1] != 0) {
            try { GLES30.glDeleteBuffers(2, pbos, 0) } catch (_: Throwable) {}
            pbos[0] = 0
            pbos[1] = 0
        }
        if (sampleFbo != 0) {
            try { GLES30.glDeleteFramebuffers(1, intArrayOf(sampleFbo), 0) } catch (_: Throwable) {}
            sampleFbo = 0
        }
        if (sampleTex != 0) {
            try { GLES30.glDeleteTextures(1, intArrayOf(sampleTex), 0) } catch (_: Throwable) {}
            sampleTex = 0
        }
    }

    companion object {
        const val SAMPLE_W = 256
        const val SAMPLE_H = 144
        const val SAMPLE_BYTES = SAMPLE_W * SAMPLE_H * 4
        const val INITIAL_BURST_INTERVAL_NS = 250_000_000L
        const val STEADY_INTERVAL_NS = 500_000_000L
    }
}

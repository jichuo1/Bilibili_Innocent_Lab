// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.visual

import android.opengl.EGL14
import android.opengl.GLES30
import android.os.Handler
import android.os.HandlerThread
import android.os.Process
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.HostThreadGuard
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.ModuleNativeLoader
import com.bilab.plugin.api.spi.PluginSrSceneClassifier
import com.bilab.plugin.api.spi.PluginSrScenePrediction
import java.nio.ByteBuffer
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

/**
 * Zero-stall GLES 3.0 fenced double-buffered PBO sampler + single background CPU classifier for
 * `Auto` SR mode.
 *
 * Lifecycle:
 * - Only instantiated when `config.mode == VisualSrMode.AUTO` (manual `ANIME` / `LIVE` allocate zero GL
 *   objects, zero weights, and zero threads).
 * - GL methods ([prepareGl], [onFrame], [release]) must be called on the owning GL thread.
 * - Each PBO slot tracks an explicit `glFenceSync` polled non-blockingly (`timeout = 0`) so
 *   `glMapBufferRange` never stalls the GPU pipeline.
 * - Classification runs asynchronously on a dedicated background-priority thread (`BIL-VisualAutoCls`)
 *   wrapped in [HostThreadGuard] at ~2 Hz steady state (with two quick initial probes at 0 ms & 250 ms).
 */
internal class VisualSrAutoClassifierController(
    private val progBlit: Int,
    private val uBlitSrc: Int,
    private val clsProvider: VisualSrClsPluginProvider,
    private val log: (String, String) -> Unit = { _, _ -> }
) {
    private val currentScene = AtomicReference(VisualSrScene.LIVE)
    private val generation = AtomicLong(0L)
    private val workerBusy = AtomicBoolean(false)
    private val released = AtomicBoolean(false)
    private val workerLock = Any()

    // GL-thread-only resources
    private var glThreadId = -1L
    private var sampleTex = 0
    private var sampleFbo = 0
    private val pbos = IntArray(2)
    private val pboState = IntArray(2)
    private val pboSync = LongArray(2)
    private val pboGen = LongArray(2)
    private val pboSampleNs = LongArray(2)
    private val packAlignBuf = IntArray(1)
    private var writeSlot = 0
    private var nextSampleNs = 0L
    private var burstSamples = 0
    private var lastSubmittedPtsNs = Long.MIN_VALUE
    private var glReady = false
    private val transferBuf = ByteArray(SAMPLE_BYTES)

    // Background worker (lazily initialized under workerLock)
    private var workerThread: HandlerThread? = null
    private var workerHandler: Handler? = null
    @Volatile private var session: VisualSrClsSessionHandle? = null
    @Volatile private var classifierLoadFailed = false
    @Volatile var isDegraded: Boolean = false
        private set
    @Volatile var lastLoadFailureReason: String? = null
        private set
    @Volatile var lastBackendCode: Int = PluginSrSceneClassifier.BACKEND_UNKNOWN
        private set
    private val degradedLogged = AtomicBoolean(false)
    private var hysteresis: VisualSrModeHysteresis? = null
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
        if (released.get()) return false
        glThreadId = Thread.currentThread().id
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
            pboState[i] = PBO_IDLE
            pboSync[i] = 0L
            pboGen[i] = 0L
            pboSampleNs[i] = 0L
        }
        GLES30.glBindBuffer(GLES30.GL_PIXEL_PACK_BUFFER, 0)
        glReady = true
        return true
    }

    /**
     * Resets scene state back to safe [VisualSrScene.LIVE] on video switch, seek, or flush.
     * In-flight PBO fences remain tracked under their old generation and are retired cleanly
     * without reusing active slots or stalling the GPU.
     */
    fun resetScene() {
        generation.incrementAndGet()
        currentScene.set(VisualSrScene.LIVE)
        nextSampleNs = 0L
        burstSamples = 0
        lastSubmittedPtsNs = Long.MIN_VALUE
    }

    /**
     * Called on the GL thread with the current upright 2D low-res source texture [lrTex].
     * Assumes a valid fullscreen VAO is bound and restores FBO / PBO / PACK_ALIGNMENT bindings.
     */
    fun onFrame(lrTex: Int, nowNs: Long = System.nanoTime(), ptsNs: Long = Long.MIN_VALUE) {
        if (!glReady || released.get() || classifierLoadFailed) return

        val currGen = generation.get()

        // Step 1: Non-blockingly poll fenced PBO slots and retire stale generations immediately.
        pollFencedSlots(currGen)

        // Step 2: Drain at most one ready current-generation slot when the worker is idle.
        if (!workerBusy.get()) {
            val readSlot = pickReadySlot(currGen)
            if (readSlot >= 0) {
                val jobGen = pboGen[readSlot]
                val sampleNs = pboSampleNs[readSlot]
                pboState[readSlot] = PBO_IDLE
                var copied = false
                var isMapped = false
                try {
                    GLES30.glBindBuffer(GLES30.GL_PIXEL_PACK_BUFFER, pbos[readSlot])
                    val mapped = GLES30.glMapBufferRange(
                        GLES30.GL_PIXEL_PACK_BUFFER,
                        0,
                        SAMPLE_BYTES,
                        GLES30.GL_MAP_READ_BIT
                    ) as? ByteBuffer
                    if (mapped != null) {
                        isMapped = true
                        if (mapped.remaining() >= SAMPLE_BYTES) {
                            mapped.get(transferBuf, 0, SAMPLE_BYTES)
                            copied = true
                        }
                    }
                } finally {
                    if (isMapped) {
                        val unmapped = try {
                            GLES30.glUnmapBuffer(GLES30.GL_PIXEL_PACK_BUFFER)
                        } catch (_: Throwable) {
                            false
                        }
                        if (!unmapped) {
                            copied = false
                            log("sr.auto.unmap_corrupt", "slot=$readSlot")
                        }
                    }
                    GLES30.glBindBuffer(GLES30.GL_PIXEL_PACK_BUFFER, 0)
                }
                if (copied) {
                    submitToWorker(jobGen, sampleNs)
                }
            }
        }

        // Step 3: Schedule next fenced async downscale + PBO DMA readback (skipping paused still frames).
        val isDuplicateStillFrame = ptsNs != Long.MIN_VALUE && ptsNs == lastSubmittedPtsNs
        if (!isDuplicateStillFrame && !workerBusy.get() && nowNs >= nextSampleNs && pboState[writeSlot] == PBO_IDLE) {
            val slot = writeSlot
            var prevPackAlign = 4
            var changedPackAlign = false
            try {
                GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, sampleFbo)
                GLES30.glViewport(0, 0, SAMPLE_W, SAMPLE_H)
                GLES30.glUseProgram(progBlit)
                GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
                GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, lrTex)
                if (uBlitSrc >= 0) GLES30.glUniform1i(uBlitSrc, 0)
                GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, 3)

                GLES30.glGetIntegerv(GLES30.GL_PACK_ALIGNMENT, packAlignBuf, 0)
                prevPackAlign = packAlignBuf[0]
                if (prevPackAlign != 4) {
                    GLES30.glPixelStorei(GLES30.GL_PACK_ALIGNMENT, 4)
                    changedPackAlign = true
                }
                GLES30.glBindBuffer(GLES30.GL_PIXEL_PACK_BUFFER, pbos[slot])
                GLES30.glReadPixels(
                    0, 0, SAMPLE_W, SAMPLE_H,
                    GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, 0
                )
                val sync = GLES30.glFenceSync(GLES30.GL_SYNC_GPU_COMMANDS_COMPLETE, 0)
                if (sync != 0L) {
                    // Promptly flush so GPU completes the downscale DMA without stalling later map.
                    GLES30.glFlush()
                    pboSync[slot] = sync
                    pboGen[slot] = currGen
                    pboSampleNs[slot] = nowNs
                    pboState[slot] = PBO_FENCED
                    writeSlot = 1 - slot
                    lastSubmittedPtsNs = ptsNs
                } else {
                    log("sr.auto.fence_failed", "slot=$slot")
                }
                val intervalNs = if (burstSamples < 2) INITIAL_BURST_INTERVAL_NS else STEADY_INTERVAL_NS
                burstSamples++
                nextSampleNs = nowNs + intervalNs
            } finally {
                if (changedPackAlign) {
                    GLES30.glPixelStorei(GLES30.GL_PACK_ALIGNMENT, prevPackAlign)
                }
                GLES30.glBindBuffer(GLES30.GL_PIXEL_PACK_BUFFER, 0)
                GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
            }
        }
    }

    private fun pollFencedSlots(currGen: Long) {
        for (slot in 0 until 2) {
            if (pboState[slot] != PBO_FENCED) continue
            val sync = pboSync[slot]
            if (sync == 0L) {
                pboState[slot] = PBO_IDLE
                continue
            }
            val waitResult = GLES30.glClientWaitSync(sync, 0, 0L)
            when (waitResult) {
                GLES30.GL_ALREADY_SIGNALED, GLES30.GL_CONDITION_SATISFIED -> {
                    GLES30.glDeleteSync(sync)
                    pboSync[slot] = 0L
                    pboState[slot] = if (pboGen[slot] == currGen) PBO_READY else PBO_IDLE
                }
                GLES30.GL_TIMEOUT_EXPIRED -> Unit
                else -> {
                    GLES30.glDeleteSync(sync)
                    pboSync[slot] = 0L
                    pboState[slot] = PBO_IDLE
                    log("sr.auto.fence_wait_failed", "slot=$slot")
                }
            }
        }
    }

    private fun pickReadySlot(currGen: Long): Int {
        val oldest = (writeSlot + 1) and 1
        for (offset in 0 until 2) {
            val slot = (oldest + offset) and 1
            if (pboState[slot] != PBO_READY) continue
            if (pboGen[slot] != currGen) {
                pboState[slot] = PBO_IDLE
                continue
            }
            return slot
        }
        return -1
    }

    private fun submitToWorker(jobGen: Long, sampleNs: Long) {
        if (released.get() || !workerBusy.compareAndSet(false, true)) return
        val handler = ensureWorkerHandler()
        if (handler == null) {
            workerBusy.set(false)
            return
        }
        // transferBuf is exclusively owned by worker while workerBusy == true (zero per-frame allocation).
        val posted = handler.post {
            HostThreadGuard.run("visual.sr.auto_cls") {
                try {
                    runInferenceOnWorker(jobGen, sampleNs)
                } finally {
                    workerBusy.set(false)
                }
            }
        }
        if (!posted) {
            workerBusy.set(false)
        }
    }

    private fun ensureWorkerHandler(): Handler? {
        synchronized(workerLock) {
            if (released.get()) return null
            workerHandler?.let { return it }
            val thread = HandlerThread("BIL-VisualAutoCls", Process.THREAD_PRIORITY_BACKGROUND).apply { start() }
            val handler = Handler(thread.looper)
            workerThread = thread
            workerHandler = handler
            return handler
        }
    }

    internal fun invokeWorkerForTest(
        jobGen: Long,
        sampleNs: Long,
        runtimeAbi: String? = ModuleNativeLoader.runtimeAbi()
    ) {
        runInferenceOnWorker(jobGen, sampleNs, runtimeAbi)
    }

    private fun runInferenceOnWorker(
        jobGen: Long,
        sampleNs: Long,
        runtimeAbi: String? = ModuleNativeLoader.runtimeAbi()
    ) {
        if (released.get() || classifierLoadFailed || jobGen != generation.get()) return
        val handle = session ?: run {
            val t0 = System.nanoTime()
            val preparedState = try {
                clsProvider.prepare(runtimeAbi)
            } catch (err: Throwable) {
                latchDegraded(err.javaClass.simpleName)
                return
            }
            if (preparedState != VisualSrClsProviderState.READY) {
                latchDegraded(clsProvider.lastFailureReason ?: preparedState.name.lowercase(Locale.US))
                return
            }
            val opened = try {
                clsProvider.openSession()
            } catch (err: Throwable) {
                latchDegraded(err.javaClass.simpleName)
                return
            }
            if (opened == null) {
                latchDegraded(clsProvider.lastFailureReason ?: "session_open_failed")
                return
            }
            if (released.get()) {
                runCatching { opened.close() }
                return
            }
            session = opened
            lastBackendCode = opened.backendCode
            hysteresis = VisualSrModeHysteresis(
                enterThreshold = opened.enterAnimeThreshold,
                exitThreshold = opened.exitAnimeThreshold
            )
            val loadMs = (System.nanoTime() - t0) / 1_000_000f
            log(
                "sr.auto.loaded",
                "in=${opened.inputSize} enter=${opened.enterAnimeThreshold} exit=${opened.exitAnimeThreshold} loadMs=${String.format(Locale.US, "%.1f", loadMs)} native=${opened.isNativeLoaded} backend=${opened.backendCode}"
            )
            opened
        }
        val hyst = hysteresis ?: return
        if (released.get() || jobGen != generation.get()) return
        if (workerGen != jobGen) {
            hyst.reset()
            workerGen = jobGen
        }
        val t0 = System.nanoTime()
        val pred = try {
            handle.classifyRgba(transferBuf, SAMPLE_W, SAMPLE_H, flipVertical = true)
        } catch (err: Throwable) {
            latchDegraded(err.javaClass.simpleName)
            closeSessionOnWorker()
            return
        }
        val inferMs = (System.nanoTime() - t0) / 1_000_000f
        if (released.get() || jobGen != generation.get()) return
        lastBackendCode = handle.backendCode

        when (pred.statusCode) {
            PluginSrScenePrediction.STATUS_OK -> {
                if (pred.isTransition) {
                    // Transition frame: freeze hysteresis without updating mode or probabilities.
                    return
                }
                val nextMode = hyst.update(
                    probLive = pred.liveProb,
                    probAnime = pred.animeProb,
                    probUi = pred.uiProb,
                    isTransition = false,
                    nowNs = sampleNs
                )
                val nextScene = if (nextMode == VisualSrModeHysteresis.Mode.ANIME) {
                    VisualSrScene.ANIME
                } else {
                    VisualSrScene.LIVE
                }
                lastInferenceMs = inferMs
                lastAnimeProb = pred.animeProb
                inferencesCompleted++

                val prevScene = currentScene.getAndSet(nextScene)
                if (prevScene != nextScene) {
                    log(
                        "sr.auto.switch",
                        "${prevScene.wireValue}->${nextScene.wireValue} pAnime=${String.format(Locale.US, "%.3f", pred.animeProb)} pUi=${String.format(Locale.US, "%.3f", pred.uiProb)} ms=${String.format(Locale.US, "%.1f", inferMs)}"
                    )
                }
            }
            PluginSrScenePrediction.STATUS_TRANSITION,
            PluginSrScenePrediction.STATUS_INVALID_INPUT -> {
                // Never feed placeholder zeros into hysteresis on transition or malformed frames.
                return
            }
            PluginSrScenePrediction.STATUS_CLOSED,
            PluginSrScenePrediction.STATUS_INFERENCE_ERROR -> {
                latchDegraded("status_${pred.statusCode}_err_${pred.errorCode}")
                closeSessionOnWorker()
                return
            }
            else -> {
                latchDegraded("status_${pred.statusCode}_err_${pred.errorCode}")
                closeSessionOnWorker()
                return
            }
        }
    }

    private fun latchDegraded(reason: String) {
        lastLoadFailureReason = reason
        classifierLoadFailed = true
        isDegraded = true
        currentScene.set(VisualSrScene.LIVE)
        if (degradedLogged.compareAndSet(false, true)) {
            log("sr.auto.degraded", "reason=$reason")
        }
    }

    private fun closeSessionOnWorker() {
        val toClose = session
        session = null
        hysteresis = null
        if (toClose != null) {
            runCatching { toClose.close() }
        }
    }

    fun release() {
        val thread: HandlerThread?
        val handler: Handler?
        synchronized(workerLock) {
            if (!released.compareAndSet(false, true)) return
            generation.incrementAndGet()
            thread = workerThread
            handler = workerHandler
            workerThread = null
            workerHandler = null
        }
        releaseGl()
        if (handler != null && thread != null) {
            val posted = handler.post {
                HostThreadGuard.run("visual.sr.auto_cls.release") {
                    closeSessionOnWorker()
                    thread.quitSafely()
                }
            }
            if (!posted) {
                closeSessionOnWorker()
                runCatching { thread.quitSafely() }
            }
        } else {
            closeSessionOnWorker()
        }
    }

    private fun releaseGl() {
        glReady = false
        val sameGlThread = glThreadId == -1L || Thread.currentThread().id == glThreadId
        val hasEglContext = runCatching { EGL14.eglGetCurrentContext() != EGL14.EGL_NO_CONTEXT }.getOrDefault(false)
        if (!sameGlThread || !hasEglContext) {
            if (pbos[0] != 0 || pbos[1] != 0 || sampleFbo != 0 || sampleTex != 0 || pboSync[0] != 0L || pboSync[1] != 0L) {
                log("sr.auto.release_wrong_thread", "sameThread=$sameGlThread egl=$hasEglContext")
            }
            pboSync[0] = 0L
            pboSync[1] = 0L
            pboState[0] = PBO_IDLE
            pboState[1] = PBO_IDLE
            pbos[0] = 0
            pbos[1] = 0
            sampleFbo = 0
            sampleTex = 0
            return
        }
        for (slot in 0 until 2) {
            val sync = pboSync[slot]
            if (sync != 0L) {
                try { GLES30.glDeleteSync(sync) } catch (_: Throwable) {}
                pboSync[slot] = 0L
            }
            pboState[slot] = PBO_IDLE
        }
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

        private const val PBO_IDLE = 0
        private const val PBO_FENCED = 1
        private const val PBO_READY = 2
    }
}

// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.bilab.plugin.frame.rife

import android.content.Context
import android.opengl.GLES30
import com.bilab.plugin.api.spi.PluginAhbWindowRequest
import com.bilab.plugin.api.spi.PluginFrameReceipt
import com.bilab.plugin.api.spi.PluginFrameRifeEngine
import com.bilab.plugin.api.spi.PluginFrameRifeFactory
import com.bilab.plugin.api.spi.PluginFrameRifeOpenResult
import com.bilab.plugin.api.spi.PluginFrameWindowBackend
import com.bilab.plugin.api.spi.PluginWindowBackpressureException
import com.bilab.plugin.api.spi.PluginWindowRetirementPendingException
import io.github.jichuo1.meguviz.media.AndroidMediaSession
import io.github.jichuo1.meguviz.media.FrameGenerationProfile
import io.github.jichuo1.meguviz.media.FrameGenerationSession
import io.github.jichuo1.meguviz.media.MediaNative
import io.github.jichuo1.meguviz.media.MediaRuntime
import io.github.jichuo1.meguviz.media.WindowBackend
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.LockSupport
import kotlin.math.min
import kotlin.math.roundToLong
import kotlin.math.sqrt

/**
 * Capability provider for `host.media.frame_interpolation`.
 * Isolates RIFE NCNN inference + AHB window preflight inside the plugin ClassLoader.
 */
class FrameRifePluginFactory : PluginFrameRifeFactory {

    private class WindowSessionAdapter(
        private val delegate: FrameGenerationSession
    ) : PluginFrameWindowBackend {
        override fun capture(oesTexture: Int, transform: FloatArray, frameId: Long, ptsUs: Long): Any? =
            delegate.capture(oesTexture, transform, frameId, ptsUs)

        override fun lastCaptureStatus(): Int = delegate.lastCaptureStatus()

        override fun inputsReady(leftFrame: Any, rightFrame: Any): Boolean =
            delegate.inputsReady(leftFrame, rightFrame)

        override fun submit(leftFrame: Any, rightFrame: Any, deadlineNs: Long): Long =
            delegate.submit(leftFrame, rightFrame, deadlineNs)

        override fun cancel(jobId: Long) = delegate.cancel(jobId)

        override fun poll(): PluginFrameReceipt? = delegate.poll()?.let { c ->
            PluginFrameReceipt(
                jobId = c.jobId,
                status = c.status,
                frameKind = c.frameKind,
                frame = c.frame,
                workDurationNs = c.workDurationNs
            )
        }

        override fun draw(frame: Any, width: Int, height: Int) {
            try {
                delegate.draw(frame, width, height)
            } catch (bp: WindowBackend.Backpressure) {
                throw PluginWindowBackpressureException(bp.status, bp.message ?: "draw backpressure")
            }
        }

        override fun release(frame: Any) = delegate.release(frame)

        override fun invalidate() = delegate.invalidate()

        override fun close() {
            try {
                delegate.close()
            } catch (bp: WindowBackend.Backpressure) {
                throw PluginWindowBackpressureException(bp.status, bp.message ?: "close backpressure")
            }
        }
    }

    private class AhbProbe(
        val session: AndroidMediaSession
    ) : AutoCloseable {
        private val frames = mutableListOf<AndroidMediaSession.Frame>()
        private var job = 0L
        private var cancelled = false
        private var closed = false
        private var resourcesVerified = false
        var stage = "resources"
            private set
        var lastNs = 0L
            private set
        var stagesNs = ""
            private set

        fun qualify(
            profile: FrameGenerationProfile,
            fixture: FrameAhbProbeSurface,
            path: Int,
            width: Int,
            height: Int,
            flow: Int,
            current: () -> Boolean
        ): FrameGenerationProfile.Qualification? {
            stage = "resources"
            if (!resourcesVerified) {
                val fields = session.probe()
                if (fields.size < 13 || fields[0] != 0L || fields[1] != width.toLong() ||
                    fields[2] != height.toLong() || fields[3] < width || (6..9).any { fields[it] != 0L } ||
                    path == AndroidMediaSession.AHB_GPU_SYNC && (fields[10] != 0L || fields[11] != 0L)
                ) {
                    return null
                }
                resourcesVerified = true
            }
            val times = LongArray(5)
            fixture.input(0)
            var left = session.capture(fixture.oes, fixture.transform, 1, 0, profile.primaries, profile.matrix)
            frames.add(left)
            for (sample in 0..times.size) {
                if (!current()) return null
                stage = "capture"
                fixture.clearForVerification()
                fixture.input(sample + 1)
                val rightStart = System.nanoTime()
                val right = session.capture(
                    fixture.oes,
                    fixture.transform,
                    sample + 2L,
                    (sample + 1L) * profile.sourcePeriodNs / 1000,
                    profile.primaries,
                    profile.matrix
                )
                frames.add(right)
                val capturedAt = System.nanoTime()
                val limit = rightStart + TimeUnit.MILLISECONDS.toNanos(if (sample == 0) 800 else 160)
                stage = "submit"
                job = session.submit(left, right, 0.5, limit, flow)
                var result: AndroidMediaSession.Completed? = null
                while (current() && !Thread.currentThread().isInterrupted && System.nanoTime() < limit) {
                    result = drain()
                    if (result != null) break
                    LockSupport.parkNanos(250_000L)
                }
                if (Thread.currentThread().isInterrupted) return null
                stage = "completion:${result?.status}/${result?.frameKind}/${result?.effectiveFlowScale}"
                if (result == null || result.status != 0 || result.frameKind != INFERRED || result.effectiveFlowScale != flow) {
                    return null
                }
                val output = result.frame ?: return null
                val completedAt = System.nanoTime()
                fixture.bindOutput()
                stage = "draw"
                while (true) {
                    try {
                        session.draw(output, profile.outputWidth, profile.outputHeight)
                        break
                    } catch (failure: AndroidMediaSession.MediaException) {
                        if (failure.status !in TEMPORARY || System.nanoTime() >= limit || !current() ||
                            Thread.currentThread().isInterrupted
                        ) throw failure
                        session.poll(0)
                        LockSupport.parkNanos(250_000L)
                    }
                }
                GLES30.glFlush()
                val submittedAt = System.nanoTime()
                val elapsed = submittedAt - rightStart
                lastNs = elapsed
                stagesNs = "${capturedAt - rightStart}/${completedAt - capturedAt}/${submittedAt - completedAt}"
                stage = "pixels"
                if (GLES30.glGetError() != GLES30.GL_NO_ERROR || !fixture.validDraw()) return null
                output.close()
                frames.remove(output)
                left.close()
                frames.remove(left)
                left = right
                if (sample > 0) {
                    times[sample - 1] = elapsed
                }
            }
            releaseFrames()
            val sorted = times.sortedArray()
            val robustNs = sorted[times.size / 2]
            if (robustNs > profile.midpointBudgetNs) {
                stage = "over-budget"
                return null
            }
            stage = "qualified"
            val modelId = session.modelId()?.takeIf { it.isNotEmpty() }
            return if (modelId != null) {
                profile.qualifyRife(width, height, path, flow, robustNs, modelId)
            } else {
                profile.qualifyRife(width, height, path, flow, robustNs)
            }
        }

        private fun drain(): AndroidMediaSession.Completed? {
            val state = session.poll(0)
            val result = session.pollCompleted()
            if (result != null) {
                result.frame?.let(frames::add)
                if (result.jobId != 0L) {
                    check(result.jobId == job)
                    job = 0
                    return result
                }
            }
            if (state < 0 && state !in TEMPORARY) throw IllegalStateException("RIFE AHB poll $state")
            return null
        }

        private fun releaseFrames() {
            while (frames.isNotEmpty()) {
                frames.last().close()
                frames.removeAt(frames.lastIndex)
            }
        }

        override fun close() {
            if (closed) return
            if (job != 0L) {
                if (!cancelled) {
                    session.cancel(job)
                    cancelled = true
                }
                val limit = System.nanoTime() + 100_000_000L
                while (job != 0L && System.nanoTime() < limit) {
                    if (drain() == null) Thread.sleep(1)
                }
                check(job == 0L) { "AHB calibration awaiting retirement" }
            }
            releaseFrames()
            val limit = System.nanoTime() + 180_000_000L
            while (!closed) {
                try {
                    session.poll(0)
                } catch (_: IllegalStateException) {
                }
                try {
                    session.close()
                    closed = true
                } catch (failure: AndroidMediaSession.MediaException) {
                    if (failure.status !in TEMPORARY || System.nanoTime() >= limit) throw failure
                    Thread.sleep(2)
                }
            }
        }
    }

    private class RifeEngineAdapter(
        private var handle: Long,
        private val maxPixels: Long
    ) : PluginFrameRifeEngine {

        @Synchronized
        override fun process(
            left: ByteBuffer,
            right: ByteBuffer,
            output: ByteBuffer,
            width: Int,
            height: Int,
            alpha: Float,
            leftStride: Int,
            rightStride: Int,
            outputStride: Int,
            leftId: Long,
            rightId: Long,
            flowScale: Int
        ): Int {
            if (handle == 0L) return STATUS_NOT_LOADED
            return MediaNative.frameProcess(
                handle, left, right, output, width, height,
                leftStride, rightStride, outputStride, alpha, leftId, rightId, flowScale
            )
        }

        @Synchronized
        override fun probeInterpolation(
            left: ByteBuffer,
            right: ByteBuffer,
            output: ByteBuffer,
            width: Int,
            height: Int,
            flowScale: Int,
            leftId: Long,
            rightId: Long
        ): Int {
            val status = process(left, right, output, width, height, 0.5f, width * 3, width * 3, width * 3, leftId, rightId, flowScale)
            if (status != 0) return status
            return if (MediaNative.frameLastFrameKind(handle) == FRAME_INFERRED &&
                MediaNative.frameLastEffectiveFlowScale(handle) == flowScale
            ) {
                0
            } else {
                STATUS_INVALID_OUTPUT
            }
        }

        override fun rgbaToRgb(rgba: ByteBuffer, width: Int, height: Int, rgbOut: ByteBuffer, outputStride: Int): Int =
            MediaNative.rgbaToRgb(rgba, width, height, rgbOut, outputStride)

        override fun isDuplicate(previous: ByteBuffer, current: ByteBuffer, width: Int, height: Int, stride: Int): Boolean =
            MediaNative.isDuplicate(previous, current, width, height, stride) == 1

        override fun analyzeScene(left: ByteBuffer, right: ByteBuffer, width: Int, height: Int, stride: Int): Int =
            MediaNative.analyzeScene(left, right, width, height, stride)

        @Synchronized
        private fun openWindowSession(
            width: Int,
            height: Int,
            sourceWidth: Int,
            sourceHeight: Int,
            path: Int
        ): AndroidMediaSession {
            check(handle != 0L && width.toLong() * height <= maxPixels)
            return AndroidMediaSession(handle, width, height, sourceWidth, sourceHeight, 8, path, false, null)
        }

        private fun openPrepared(
            width: Int,
            height: Int,
            sourceWidth: Int,
            sourceHeight: Int,
            path: Int,
            current: () -> Boolean
        ): AhbProbe? {
            AndroidMediaSession.prepareCreationAsync()
            val limit = System.nanoTime() + 500_000_000L
            while (current()) {
                try {
                    return AhbProbe(openWindowSession(width, height, sourceWidth, sourceHeight, path))
                } catch (failure: AndroidMediaSession.MediaException) {
                    if (failure.status != -7 || System.nanoTime() >= limit) throw failure
                    AndroidMediaSession.servicePendingCreation()
                    Thread.sleep(8)
                }
            }
            return null
        }

        override fun openAhbWindow(
            request: PluginAhbWindowRequest,
            isCurrent: () -> Boolean,
            onProbeLog: (String) -> Unit
        ): PluginFrameWindowBackend? {
            if (!request.sourceFps.isFinite() || request.sourceFps <= 0f || request.targetFps <= 0 || !isCurrent()) {
                return null
            }
            if (!AndroidMediaSession.isCreationProtocolSupported()) return null
            val period = (1e9 / request.sourceFps).roundToLong()
            val budget = if (request.bypassFrameBudget) {
                TimeUnit.MILLISECONDS.toNanos(120)
            } else {
                minOf(period, (request.capabilityLimitMs * 1e6).toLong())
            }
            val targetFrameNanos = 1_000_000_000L / request.targetFps
            val profile = FrameGenerationProfile(
                request.sourceWidth,
                request.sourceHeight,
                request.outputWidth,
                request.outputHeight,
                request.primaries,
                request.matrix,
                true,
                period,
                targetFrameNanos,
                budget
            )
            val maxLong = maxOf(request.outputWidth, request.outputHeight)
            val maxShort = minOf(request.outputWidth, request.outputHeight)
            val sizes = request.pixelBudgets.toList().mapNotNull { pixels ->
                fitProcessingSize(request.sourceWidth, request.sourceHeight, pixels, maxLong, maxShort)
            }.distinct()
            if (sizes.isEmpty()) return null

            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
            val searchEnd = deadline - TimeUnit.SECONDS.toNanos(2)
            fun current(until: Long) = isCurrent() && handle != 0L && System.nanoTime() < until

            val fixture = FrameAhbProbeSurface()
            var owned: AhbProbe? = null
            var transferred: FrameGenerationSession? = null
            fun retireTrial() {
                owned?.close()
                owned = null
            }
            fun measure(sizeW: Int, sizeH: Int, path: Int, flows: IntArray, until: Long): FrameGenerationProfile.Qualification? {
                check(owned == null)
                try {
                    val trial = openPrepared(sizeW, sizeH, request.sourceWidth, request.sourceHeight, path) { current(until) }
                        ?: return null
                    owned = trial
                    for (flow in flows) {
                        if (!current(until)) break
                        val q = trial.qualify(profile, fixture, path, sizeW, sizeH, flow) { current(until) }
                        onProbeLog(
                            "path=$path size=${sizeW}x$sizeH flow=$flow stage=${trial.stage} sampleNs=${trial.lastNs} captureInferDrawNs=${trial.stagesNs} p95Ns=${q?.pairToDrawP95Ns ?: -1}"
                        )
                        if (q != null) return q
                        if (trial.stage != "over-budget") break
                        trial.session.beginEpoch(trial.session.epoch() + 1)
                    }
                } catch (failure: AndroidMediaSession.MediaException) {
                    onProbeLog("path=$path status=${failure.status}")
                }
                return null
            }

            val syncPaths = intArrayOf(AndroidMediaSession.AHB_GPU_SYNC, AndroidMediaSession.AHB_HOST_WAIT)
            val qualified = mutableListOf<FrameGenerationProfile.Qualification>()
            try {
                fixture.prepare(request.sourceWidth, request.sourceHeight, request.outputWidth, request.outputHeight)
                val floor = sizes.last()
                for ((sw, sh) in listOf(floor) + sizes.dropLast(1)) {
                    if (!current(searchEnd)) break
                    for ((index, path) in syncPaths.withIndex()) {
                        val now = System.nanoTime()
                        val until = if (sw == floor.first && sh == floor.second && index == 0) {
                            now + (searchEnd - now) / 2
                        } else {
                            searchEnd
                        }
                        if (!current(until)) continue
                        measure(sw, sh, path, request.flowTiers, until)?.let(qualified::add)
                        retireTrial()
                    }
                    if ((sw != floor.first || sh != floor.second) &&
                        qualified.any { it.rifeWidth == sw && it.rifeHeight == sh }
                    ) {
                        break
                    }
                }
                while (qualified.isNotEmpty() && current(deadline)) {
                    val best = profile.selectRife(*qualified.toTypedArray()) ?: break
                    qualified.remove(best)
                    val fresh = measure(best.rifeWidth, best.rifeHeight, best.rifePath, intArrayOf(best.flowScale), deadline)
                    if (fresh != null && current(deadline)) {
                        val live = checkNotNull(owned).session
                        live.beginEpoch(live.epoch() + 1)
                        transferred = FrameGenerationSession.openQualified(profile, fresh, live, null)
                        if (transferred != null) {
                            (request.hostContext as? Context)?.let { appContext ->
                                runCatching { live.setAdpfExperimentEnabled(appContext, period, true) }
                            }
                            owned = null
                            onProbeLog(
                                "selected path=${fresh.rifePath} size=${fresh.rifeWidth}x${fresh.rifeHeight} flow=${fresh.flowScale} p95Ns=${fresh.pairToDrawP95Ns}"
                            )
                            break
                        }
                    }
                    retireTrial()
                }
            } finally {
                val retire = AutoCloseable {
                    retireTrial()
                    check(AndroidMediaSession.servicePendingCreation() == 0) { "AHB creation still retiring" }
                    fixture.close()
                }
                try {
                    retire.close()
                } catch (failure: Throwable) {
                    val selected = transferred
                    throw PluginWindowRetirementPendingException(
                        AutoCloseable {
                            selected?.close()
                            retire.close()
                        },
                        failure
                    )
                }
            }
            return transferred?.let(::WindowSessionAdapter)
        }

        @Synchronized
        override fun unreliablePermille(): Int =
            if (handle == 0L) 0 else MediaNative.frameLastUnreliablePermille(handle)

        @Synchronized
        override fun histogramPermille(): Int =
            if (handle == 0L) 0 else MediaNative.frameLastHistogramPermille(handle)

        @Synchronized
        override fun patchedTiles(): Int =
            if (handle == 0L) 0 else MediaNative.frameLastPatchedTiles(handle)

        @Synchronized
        override fun setMotionGuard(enabled: Boolean) {
            if (handle != 0L) MediaNative.frameSetMotionGuard(handle, enabled)
        }

        @Synchronized
        override fun stageNanos(): LongArray =
            if (handle == 0L) LongArray(3) else MediaNative.frameLastStageNanos(handle)

        @Synchronized
        override fun executionInfo(): String? =
            if (handle == 0L) null else MediaNative.frameExecutionInfo(handle)

        @Synchronized
        override fun deviceLost(): Boolean =
            handle != 0L && MediaNative.frameDeviceLossStatus(handle) == MGC_DEVICE_LOST

        @Synchronized
        override fun nativeWorkerCpuNanos(): Long? =
            if (handle == 0L) null else MediaNative.frameLastWorkerCpuNanos(handle).takeIf { it >= 0L }

        @Synchronized
        override fun close() {
            val previous = handle
            handle = 0L
            if (previous != 0L) MediaNative.frameClose(previous)
        }
    }

    override fun open(
        nativeDir: File,
        paramFile: File,
        paramSize: Long,
        paramSha256: String,
        weightsFile: File,
        weightsSize: Long,
        weightsSha256: String,
        backendNativeValue: Int,
        maxPixels: Long,
        threads: Int,
        flags: Int,
        withDirectStorage: (Int, (ByteBuffer) -> Unit) -> Unit
    ): PluginFrameRifeOpenResult {
        ensureNativeAttached(nativeDir)
        require(paramSize in 1L..MAX_PART_BYTES && weightsSize in 1L..MAX_PART_BYTES) {
            "Invalid RIFE model part sizes"
        }
        val paramCanonical = paramFile.canonicalFile
        val weightsCanonical = weightsFile.canonicalFile
        require(paramCanonical.isFile && paramCanonical.length() == paramSize) {
            "Invalid RIFE param file"
        }
        require(weightsCanonical.isFile && weightsCanonical.length() == weightsSize) {
            "Invalid RIFE weights file"
        }

        val alignedParam = ((paramSize.toInt() + 15) / 16) * 16
        val totalStorage = alignedParam + weightsSize.toInt()
        var openResult = PluginFrameRifeOpenResult(statusCode = STATUS_INVALID_MODEL)
        withDirectStorage(totalStorage) { storage ->
            val param = sliceRegion(storage, 0, paramSize.toInt())
            val weights = sliceRegion(storage, alignedParam, weightsSize.toInt())
            readVerified(paramCanonical, paramSize, paramSha256, param)
            readVerified(weightsCanonical, weightsSize, weightsSha256, weights)
            openResult = openVerifiedModel(backendNativeValue, threads, maxPixels, flags, param, weights)
        }
        return openResult
    }

    override fun rgbaToRgb(rgba: ByteBuffer, width: Int, height: Int, rgbOut: ByteBuffer, outputStride: Int): Int =
        if (!MediaRuntime.isAttached()) -1 else MediaNative.rgbaToRgb(rgba, width, height, rgbOut, outputStride)

    override fun isDuplicate(previous: ByteBuffer, current: ByteBuffer, width: Int, height: Int, stride: Int): Boolean =
        MediaRuntime.isAttached() && MediaNative.isDuplicate(previous, current, width, height, stride) == 1

    override fun analyzeScene(left: ByteBuffer, right: ByteBuffer, width: Int, height: Int, stride: Int): Int =
        if (!MediaRuntime.isAttached()) -1 else MediaNative.analyzeScene(left, right, width, height, stride)

    override fun discardPreparedAhbAsync() {
        if (MediaRuntime.isAttached()) {
            runCatching { AndroidMediaSession.discardPreparedCreationAsync() }
        }
    }

    private fun openVerifiedModel(
        backendNativeValue: Int,
        threads: Int,
        maxPixels: Long,
        flags: Int,
        param: ByteBuffer,
        weights: ByteBuffer
    ): PluginFrameRifeOpenResult {
        val created = runCatching {
            MediaNative.frameCreate(backendNativeValue, 0, threads, maxPixels)
        }.getOrElse {
            return PluginFrameRifeOpenResult(STATUS_NATIVE_UNAVAILABLE)
        }
        if (created.size != 2 || created[0] != 0L || created[1] <= 0L) {
            val code = created.firstOrNull()?.let { if (it == 0L) 9 else it.toInt() } ?: -1
            return PluginFrameRifeOpenResult(code)
        }
        val handle = created[1]
        val configured = configureEngine(handle, backendNativeValue, flags)
        if (configured != 0) {
            runCatching { MediaNative.frameClose(handle) }
            return PluginFrameRifeOpenResult(configured)
        }
        val loaded = runCatching { MediaNative.frameLoad(handle, param, weights) }
            .getOrElse { STATUS_MODEL_LOAD_FAILED }
        if (loaded != 0) {
            runCatching { MediaNative.frameClose(handle) }
            return PluginFrameRifeOpenResult(loaded)
        }
        return try {
            PluginFrameRifeOpenResult(0, RifeEngineAdapter(handle, maxPixels))
        } catch (failure: Throwable) {
            runCatching { MediaNative.frameClose(handle) }
            if (failure is OutOfMemoryError) PluginFrameRifeOpenResult(9) else throw failure
        }
    }

    /**
     * Configures MeguvizMedia 1.2.3 for `rife-v4.22-lite`:
     * - Vulkan FP16 requests `PRECISION_VULKAN_FP16_STORAGE_FP32_MATH` so small residual `beta`
     *   scales (~3.65e-5) stay free of FP16 arithmetic drift while keeping FP16 storage bandwidth.
     * - Enables `OPT_RIFE_V422_RECOMMENDED` (tail prune, direct reduced input, AddLeaky fusion,
     *   Conv+beta folding, identity op pruning) when reduced-scale Vulkan GPU I/O + fused warp is active,
     *   or the safe graph-folding subset otherwise.
     */
    private fun configureEngine(handle: Long, backendNativeValue: Int, flags: Int): Int {
        val fp16 = (flags and 1) != 0
        val flowScale = when (flags and 6) {
            6 -> 8
            4 -> 4
            2 -> 2
            else -> 1
        }
        val gpuIo = (flags and 8) != 0
        val protectStaticDetails = (flags and 16) != 0
        val fusedWarp = (flags and 32) != 0
        val rawGpuInput = (flags and 64) != 0
        val adaptiveFlow = (flags and 128) != 0

        val configured = if (backendNativeValue == BACKEND_VULKAN) {
            val precision = if (fp16) {
                MediaNative.PRECISION_VULKAN_FP16_STORAGE_FP32_MATH
            } else {
                MediaNative.PRECISION_VULKAN_FP32_LEGACY
            }
            val executionFlags =
                (if (adaptiveFlow) MediaNative.EXECUTION_ADAPTIVE_FLOW else 0) or
                (if (!fusedWarp && flowScale > 1) MediaNative.EXECUTION_SEPARATE_WARP else 0) or
                (if (rawGpuInput) MediaNative.EXECUTION_RAW_GPU_INPUT else 0) or
                (if (!gpuIo) MediaNative.EXECUTION_GPU_IO_DISABLED else 0)
            val guardFlags =
                (if (protectStaticDetails) MediaNative.GUARD_STATIC_DETAIL else 0) or
                MediaNative.GUARD_MOTION
            val exResult = runCatching {
                MediaNative.frameConfigureEx(handle, precision, flowScale, executionFlags, guardFlags)
            }.getOrElse { STATUS_NATIVE_UNAVAILABLE }
            if (exResult == STATUS_UNSUPPORTED_BACKEND && flags != 0) {
                runCatching { MediaNative.frameConfigure(handle, flags) }.getOrElse { STATUS_NATIVE_UNAVAILABLE }
            } else {
                exResult
            }
        } else if (flags != 0) {
            runCatching { MediaNative.frameConfigure(handle, flags) }.getOrElse { STATUS_NATIVE_UNAVAILABLE }
        } else {
            0
        }
        if (configured != 0) return configured

        val optFlags = if (backendNativeValue == BACKEND_VULKAN && flowScale > 1 && gpuIo && fusedWarp) {
            MediaNative.OPT_RIFE_V422_RECOMMENDED
        } else {
            MediaNative.OPT_FOLD_CONV_BETA or MediaNative.OPT_PRUNE_IDENTITY_OPS
        }
        val optResult = runCatching { MediaNative.frameSetOptimizationFlags(handle, optFlags) }
            .getOrElse { STATUS_NATIVE_UNAVAILABLE }
        // Older/unsupported DSOs may reject extended opt flags; keep base configuration rather than hard-failing.
        return if (optResult == STATUS_UNSUPPORTED_BACKEND) 0 else optResult
    }

    companion object {
        private const val LIB_RIFE = "libmeguviz_media_rife_ncnn.so"
        private const val FRAME_INFERRED = 1
        private const val INFERRED = 2
        private const val MGC_DEVICE_LOST = -11
        private const val BACKEND_VULKAN = 1
        private const val STATUS_UNSUPPORTED_BACKEND = 2
        private const val STATUS_INVALID_MODEL = 5
        private const val STATUS_MODEL_LOAD_FAILED = 6
        private const val STATUS_NOT_LOADED = 7
        private const val STATUS_INVALID_OUTPUT = 11
        private const val STATUS_NATIVE_UNAVAILABLE = -1
        private const val MAX_PART_BYTES = 32L * 1024L * 1024L
        private val TEMPORARY = setOf(-7, -8, -12)

        private val loadLock = Any()

        @Volatile
        private var attachedDirCanonical: String? = null

        private fun ensureNativeAttached(nativeDir: File) {
            val so = File(nativeDir.canonicalFile, LIB_RIFE).canonicalFile
            check(so.isFile) { "Missing $LIB_RIFE under $nativeDir" }
            if (MediaRuntime.isAttached()) {
                check(attachedDirCanonical == null || attachedDirCanonical == so.parentFile?.path) {
                    "RIFE native runtime already bound to a different directory"
                }
                return
            }
            synchronized(loadLock) {
                if (MediaRuntime.isAttached()) {
                    check(attachedDirCanonical == null || attachedDirCanonical == so.parentFile?.path) {
                        "RIFE native runtime already bound to a different directory"
                    }
                    return
                }
                MediaRuntime.loadValidatedAbsolutePath(so.path)
                attachedDirCanonical = so.parentFile?.path
            }
        }

        private fun sliceRegion(storage: ByteBuffer, offset: Int, size: Int): ByteBuffer {
            val view = storage.duplicate()
            view.limit(offset + size)
            view.position(offset)
            return view.slice().order(ByteOrder.nativeOrder())
        }

        private fun readVerified(file: File, expectedSize: Long, expectedSha256: String, target: ByteBuffer) {
            val expectedNormalized = expectedSha256.lowercase(Locale.ROOT)
            val digest = MessageDigest.getInstance("SHA-256")
            val chunk = ByteArray(16 * 1024)
            var total = 0L
            file.inputStream().buffered().use { input ->
                while (true) {
                    val read = input.read(chunk)
                    if (read < 0) break
                    if (read == 0) continue
                    total += read.toLong()
                    require(total <= expectedSize) { "Model stream exceeded expectedSize" }
                    digest.update(chunk, 0, read)
                    target.put(chunk, 0, read)
                }
            }
            require(total == expectedSize) { "Incomplete model stream: $total != $expectedSize" }
            val actual = digest.digest().joinToString("") { "%02x".format(Locale.ROOT, it) }
            require(
                MessageDigest.isEqual(
                    actual.toByteArray(Charsets.US_ASCII),
                    expectedNormalized.toByteArray(Charsets.US_ASCII)
                )
            ) { "RIFE model digest mismatch: ${file.name}" }
            target.flip()
        }

        private fun fitProcessingSize(
            sourceWidth: Int,
            sourceHeight: Int,
            maxPixels: Long,
            displayLong: Int,
            displayShort: Int
        ): Pair<Int, Int>? {
            if (sourceWidth <= 0 || sourceHeight <= 0 || maxPixels <= 0L) return null
            val long = maxOf(sourceWidth, sourceHeight).toDouble()
            val short = minOf(sourceWidth, sourceHeight).toDouble()
            var scale = min(1.0, sqrt(maxPixels.toDouble() / (long * short)))
            if (displayLong > 0 && displayShort > 0) {
                scale = min(scale, min(displayLong / long, displayShort / short))
            }
            val widthLimit = if (displayLong > 0 && displayShort > 0) {
                min(sourceWidth, if (sourceWidth >= sourceHeight) displayLong else displayShort)
            } else {
                sourceWidth
            }
            val heightLimit = if (displayLong > 0 && displayShort > 0) {
                min(sourceHeight, if (sourceWidth >= sourceHeight) displayShort else displayLong)
            } else {
                sourceHeight
            }
            fun even(value: Double, limit: Int): Int =
                (Math.round(value / 2.0) * 2).coerceAtLeast(2L).coerceAtMost((limit.toLong() / 2) * 2).toInt()
            var w = even(sourceWidth * scale, widthLimit)
            var h = even(sourceHeight * scale, heightLimit)
            while (w.toLong() * h > maxPixels && w > 2 && h > 2) {
                scale *= 0.99
                w = even(sourceWidth * scale, widthLimit)
                h = even(sourceHeight * scale, heightLimit)
            }
            return if (w < 64 || h < 64) null else w to h
        }
    }
}

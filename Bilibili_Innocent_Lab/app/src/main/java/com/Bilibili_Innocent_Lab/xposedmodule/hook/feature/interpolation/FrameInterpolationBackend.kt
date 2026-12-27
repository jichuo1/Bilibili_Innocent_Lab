// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.interpolation

import android.content.Context
import android.os.Looper
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.ModuleNativeLoader
import com.bilab.plugin.api.spi.PluginAhbWindowRequest
import com.bilab.plugin.api.spi.PluginFrameRifeEngine
import com.bilab.plugin.api.spi.PluginFrameWindowBackend
import io.github.jichuo1.meguviz.memory.android.ManagedMemoryDomain
import java.io.File
import java.nio.ByteBuffer
import java.util.concurrent.ConcurrentHashMap

/**
 * Host-side interpolation backend wrapper backed cleanly by `:plugin-api` [PluginFrameRifeEngine].
 * Core APK carries zero `io.github.jichuo1.meguviz.media` classes or native RIFE binaries.
 */
internal class FrameInterpolationBackend private constructor(
    private val engine: PluginFrameRifeEngine,
    private val maxPixels: Long
) : AutoCloseable {
    enum class Backend(val nativeValue: Int) { CPU_RESEARCH(0), VULKAN(1) }
    enum class Status(val nativeValue: Int) {
        OK(0), INVALID_ARGUMENT(1), UNSUPPORTED_BACKEND(2), GPU_UNAVAILABLE(3), MODEL_TOO_LARGE(4),
        INVALID_MODEL(5), MODEL_LOAD_FAILED(6), NOT_LOADED(7), BUSY(8), ALLOCATION_FAILED(9),
        INFERENCE_FAILED(10), INVALID_OUTPUT(11), NATIVE_UNAVAILABLE(-1);

        companion object {
            fun fromNative(value: Int): Status = entries.firstOrNull { it.nativeValue == value } ?: INFERENCE_FAILED
        }
    }

    data class OpenResult(val status: Status, val engine: FrameInterpolationBackend? = null)

    private val warmSizes = ConcurrentHashMap.newKeySet<Pair<Int, Int>>()
    @Volatile private var closed = false

    fun claimWarmup(size: Pair<Int, Int>): Boolean = warmSizes.add(size)
    fun finishWarmup(size: Pair<Int, Int>, status: Status) {
        if (status != Status.OK) warmSizes.remove(size)
    }

    @Synchronized fun process(
        left: ByteBuffer,
        right: ByteBuffer,
        output: ByteBuffer,
        width: Int,
        height: Int,
        timestep: Float,
        leftStride: Int = width * 3,
        rightStride: Int = width * 3,
        outputStride: Int = width * 3,
        leftId: Long = -1L,
        rightId: Long = -1L,
        flowScale: Int = 0
    ): Status {
        requireWorker()
        if (closed) return Status.NOT_LOADED
        if (!timestep.isFinite() || timestep !in 0f..1f || output.isReadOnly ||
            !planeValid(left, width, height, leftStride, maxPixels) ||
            !planeValid(right, width, height, rightStride, maxPixels) ||
            !planeValid(output, width, height, outputStride, maxPixels) ||
            flowScale !in setOf(0, 4, 6, 8)
        ) {
            return Status.INVALID_ARGUMENT
        }
        return Status.fromNative(
            engine.process(
                left, right, output, width, height, timestep,
                leftStride, rightStride, outputStride, leftId, rightId, flowScale
            )
        )
    }

    @Synchronized fun probeInterpolation(
        left: ByteBuffer,
        right: ByteBuffer,
        output: ByteBuffer,
        width: Int,
        height: Int,
        flowScale: Int,
        leftId: Long = -1L,
        rightId: Long = -1L
    ): Status {
        requireWorker()
        if (closed) return Status.NOT_LOADED
        if (!planeValid(left, width, height, width * 3, maxPixels) ||
            !planeValid(right, width, height, width * 3, maxPixels) ||
            !planeValid(output, width, height, width * 3, maxPixels) ||
            output.isReadOnly ||
            flowScale !in setOf(0, 4, 6, 8)
        ) {
            return Status.INVALID_ARGUMENT
        }
        return Status.fromNative(
            engine.probeInterpolation(left, right, output, width, height, flowScale, leftId, rightId)
        )
    }

    @Synchronized fun analyzeScene(left: ByteBuffer, right: ByteBuffer, width: Int, height: Int, stride: Int): Int =
        if (closed) -1 else engine.analyzeScene(left, right, width, height, stride)

    @Synchronized fun isDuplicate(previous: ByteBuffer, current: ByteBuffer, width: Int, height: Int, stride: Int): Boolean =
        !closed && engine.isDuplicate(previous, current, width, height, stride)

    @Synchronized fun rgbaToRgb(rgba: ByteBuffer, width: Int, height: Int, output: ByteBuffer, outputStride: Int): Int =
        if (closed) -1 else engine.rgbaToRgb(rgba, width, height, output, outputStride)

    @Synchronized fun unreliablePermille(): Int = if (closed) 0 else engine.unreliablePermille()

    @Synchronized fun histogramPermille(): Int = if (closed) 0 else engine.histogramPermille()

    @Synchronized fun patchedTiles(): Int = if (closed) 0 else engine.patchedTiles()

    @Synchronized fun setMotionGuard(enabled: Boolean) {
        if (!closed) engine.setMotionGuard(enabled)
    }

    @Synchronized fun stageNanos(): LongArray = if (closed) LongArray(3) else engine.stageNanos()

    @Synchronized fun executionInfo(): String? = if (closed) null else engine.executionInfo()

    @Synchronized fun deviceLost(): Boolean = !closed && engine.deviceLost()

    @Synchronized fun openAhbWindow(
        request: PluginAhbWindowRequest,
        isCurrent: () -> Boolean,
        onProbeLog: (String) -> Unit
    ): PluginFrameWindowBackend? {
        if (closed) return null
        return engine.openAhbWindow(request, isCurrent, onProbeLog)
    }

    @Synchronized fun nativeWorkerCpuNanos(): Long? = if (closed) null else engine.nativeWorkerCpuNanos()

    @Synchronized override fun close() {
        requireWorker()
        if (closed) return
        closed = true
        engine.close()
    }

    companion object {
        const val MAX_PIXELS = 1920L * 1080L

        fun openFromPlugin(
            backend: Backend,
            threads: Int = 1,
            fp16: Boolean = false,
            flowScale: Int = 1,
            gpuIo: Boolean = false,
            protectStaticDetails: Boolean = false,
            maxPixels: Long = MAX_PIXELS,
            fusedWarp: Boolean = gpuIo && flowScale > 1,
            rawGpuInput: Boolean = false,
            adaptiveFlow: Boolean = false,
            overrideModelDirectory: File? = null
        ): OpenResult {
            requireWorker()
            if (threads !in 1..4 || flowScale !in setOf(1, 2, 4, 8) || protectStaticDetails && !gpuIo ||
                maxPixels !in 1L..(4096L * 2160L) || fusedWarp && (!gpuIo || flowScale == 1) ||
                rawGpuInput && !fusedWarp || adaptiveFlow && flowScale != 4
            ) {
                return OpenResult(Status.INVALID_ARGUMENT)
            }
            val abi = ModuleNativeLoader.runtimeAbi() ?: return OpenResult(Status.NATIVE_UNAVAILABLE)
            val factory = FrameInterpolationProviderBridge.prepareRifeFactory(abi)
                ?: return OpenResult(Status.NATIVE_UNAVAILABLE)
            val nativeDir = FrameInterpolationProviderBridge.preparedRifeNativeDir()
                ?: return OpenResult(Status.NATIVE_UNAVAILABLE)
            val (paramFile, weightsFile) = if (overrideModelDirectory != null) {
                val root = overrideModelDirectory.canonicalFile
                if (!root.isDirectory) return OpenResult(Status.INVALID_MODEL)
                File(root, FrameModelSpec.PARAM.fileName) to File(root, FrameModelSpec.WEIGHTS.fileName)
            } else {
                FrameInterpolationProviderBridge.preparedRifeModelFiles()
                    ?: return OpenResult(Status.INVALID_MODEL)
            }
            if (FrameModelSpec.matchesLegacyV46File(paramFile) || FrameModelSpec.matchesLegacyV46File(weightsFile)) {
                return OpenResult(Status.INVALID_MODEL)
            }
            val flags = (if (fp16) 1 else 0) or
                (if (flowScale == 2 || flowScale == 8) 2 else 0) or
                (if (flowScale == 4 || flowScale == 8) 4 else 0) or
                (if (gpuIo) 8 else 0) or
                (if (protectStaticDetails) 16 else 0) or
                (if (fusedWarp) 32 else 0) or
                (if (rawGpuInput) 64 else 0) or
                (if (adaptiveFlow) 128 else 0)
            return try {
                val opened = factory.open(
                    nativeDir = nativeDir,
                    paramFile = paramFile,
                    paramSize = FrameModelSpec.PARAM.size.toLong(),
                    paramSha256 = FrameModelSpec.PARAM.sha256,
                    weightsFile = weightsFile,
                    weightsSize = FrameModelSpec.WEIGHTS.size.toLong(),
                    weightsSha256 = FrameModelSpec.WEIGHTS.sha256,
                    backendNativeValue = backend.nativeValue,
                    maxPixels = maxPixels,
                    threads = threads,
                    flags = flags,
                    withDirectStorage = { totalBytes, consumer ->
                        FramePreparationMemory.withStorage(totalBytes) { storage ->
                            consumer(storage)
                        }
                    }
                )
                val status = Status.fromNative(opened.statusCode)
                if (status != Status.OK || opened.engine == null) {
                    OpenResult(status)
                } else {
                    OpenResult(Status.OK, FrameInterpolationBackend(opened.engine!!, maxPixels))
                }
            } catch (failure: Throwable) {
                when (failure) {
                    is OutOfMemoryError, is ManagedMemoryDomain.ManagedException -> OpenResult(Status.ALLOCATION_FAILED)
                    is LinkageError -> OpenResult(Status.NATIVE_UNAVAILABLE)
                    else -> OpenResult(Status.INVALID_MODEL)
                }
            }
        }

        private fun planeValid(buffer: ByteBuffer, width: Int, height: Int, stride: Int, maxPixels: Long): Boolean {
            if (!buffer.isDirect || buffer.position() != 0 || width <= 0 || height <= 0 ||
                width.toLong() * height > maxPixels || stride.toLong() < width.toLong() * 3
            ) {
                return false
            }
            return (height - 1L) * stride + width.toLong() * 3 <= buffer.limit().toLong()
        }

        private fun requireWorker() {
            val main = runCatching { Looper.getMainLooper() }.getOrNull() ?: return
            val current = runCatching { Looper.myLooper() }.getOrNull()
            check(current != main) { "Frame inference requires a background worker" }
        }
    }
}

internal object FrameInterpolationNative {
    enum class Status { NOT_PREPARED, READY, UNSUPPORTED_ABI, PLUGIN_UPDATE_REQUIRED, RESTART_REQUIRED, FAILED }

    val status: Status
        get() {
            val abi = ModuleNativeLoader.runtimeAbi()
            if (abi !in setOf("arm64-v8a", "armeabi-v7a")) return Status.UNSUPPORTED_ABI
            val provider = FrameInterpolationProviderBridge.activeProvider() ?: return Status.NOT_PREPARED
            return when (provider.state) {
                FrameRifeProviderState.READY -> Status.READY
                FrameRifeProviderState.ABI_UNSUPPORTED -> Status.UNSUPPORTED_ABI
                FrameRifeProviderState.PLUGIN_UPDATE_REQUIRED -> Status.PLUGIN_UPDATE_REQUIRED
                FrameRifeProviderState.RESTART_REQUIRED,
                FrameRifeProviderState.CLASSLOADER_MISMATCH -> Status.RESTART_REQUIRED
                FrameRifeProviderState.HASH_MISMATCH,
                FrameRifeProviderState.FAILED -> Status.FAILED
                else -> Status.NOT_PREPARED
            }
        }

    val available: Boolean get() = status == Status.READY

    fun prepare(runtimeAbi: String? = ModuleNativeLoader.runtimeAbi()): Status {
        if (runtimeAbi !in setOf("arm64-v8a", "armeabi-v7a")) return Status.UNSUPPORTED_ABI
        val provider = FrameInterpolationProviderBridge.activeProvider() ?: return Status.NOT_PREPARED
        return when (provider.prepare(runtimeAbi)) {
            FrameRifeProviderState.READY -> Status.READY
            FrameRifeProviderState.ABI_UNSUPPORTED -> Status.UNSUPPORTED_ABI
            FrameRifeProviderState.PLUGIN_UPDATE_REQUIRED -> Status.PLUGIN_UPDATE_REQUIRED
            FrameRifeProviderState.RESTART_REQUIRED,
            FrameRifeProviderState.CLASSLOADER_MISMATCH -> Status.RESTART_REQUIRED
            FrameRifeProviderState.HASH_MISMATCH,
            FrameRifeProviderState.FAILED -> Status.FAILED
            else -> Status.NOT_PREPARED
        }
    }
}

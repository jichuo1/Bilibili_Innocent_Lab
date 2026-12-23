// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.bilab.plugin.api.spi

import java.io.File
import java.nio.ByteBuffer

/**
 * Pure-JVM audio speech neural model contract exposed by signed audio plugins.
 */
interface PluginSpeechModel : AutoCloseable {
    fun infer(spectrum: FloatArray, caches: Array<FloatArray>): FloatArray

    fun infer(
        spectrum: FloatArray,
        caches: Array<FloatArray>,
        output: FloatArray
    ): FloatArray = infer(spectrum, caches)

    fun profile(): LongArray = longArrayOf()

    override fun close() = Unit
}

/**
 * Entry factory implemented by signed audio runtime plugins.
 */
interface PluginAudioSpeechFactory {
    fun open(
        nativeDir: File,
        modelFile: File,
        expectedSize: Long,
        expectedSha256: String,
        bufferAllocator: (Int) -> ByteBuffer
    ): PluginSpeechModel

    fun openFromBuffer(
        nativeDir: File,
        modelBuffer: ByteBuffer
    ): PluginSpeechModel
}

/**
 * Completion receipt emitted by an opaque [PluginFrameWindowBackend].
 */
data class PluginFrameReceipt(
    val jobId: Long,
    val status: Int,
    val frameKind: Int,
    val frame: Any?,
    val workDurationNs: Long
)

/**
 * Raised by [PluginFrameWindowBackend.draw] when window submission experiences temporary pressure.
 */
class PluginWindowBackpressureException @JvmOverloads constructor(
    val status: Int = 0,
    message: String = "draw backpressure"
) : RuntimeException(message)

/**
 * Raised when AHB preflight retains async native work that must retire on the owning EGL thread.
 */
class PluginWindowRetirementPendingException(
    val retirement: AutoCloseable,
    cause: Throwable
) : Exception(cause)

/**
 * Pure-JVM window-mode frame interpolation backend (implemented by QCOM or AHB RIFE inside a plugin).
 * Calls must be serialized on the creating EGL owner thread.
 */
interface PluginFrameWindowBackend : AutoCloseable {
    fun capture(oesTexture: Int, transform: FloatArray, frameId: Long, ptsUs: Long): Any?

    fun lastCaptureStatus(): Int = 0

    fun inputsReady(leftFrame: Any, rightFrame: Any): Boolean = true

    fun submit(leftFrame: Any, rightFrame: Any, deadlineNs: Long): Long

    fun cancel(jobId: Long) = Unit

    fun poll(): PluginFrameReceipt?

    fun draw(frame: Any, width: Int, height: Int)

    fun release(frame: Any)

    fun invalidate() = Unit

    override fun close()
}

/**
 * Capability provider for `host.media.frame_qcom` (QCOM block-match motion & window geometry).
 */
interface PluginFrameQcomFactory {
    /**
     * Queries the current buffer geometry `[width, height]` of an opaque platform window surface,
     * or returns `null` when unavailable.
     */
    fun probeSurfaceExtent(surface: Any): IntArray?

    /**
     * Headless Vulkan physical-device capability bitmask, or `0L` when unavailable.
     */
    fun probeGpuCapabilities(): Long

    /**
     * Returns `true` when QCOM motion estimation native runtime initializes in the plugin namespace.
     */
    fun isQcomAvailable(): Boolean

    /**
     * Opens a QCOM window-mode interpolation backend on the current EGL owner thread.
     */
    fun openQcomWindow(
        width: Int,
        height: Int,
        asyncReadback: Boolean,
        useAhb: Boolean
    ): PluginFrameWindowBackend
}

/**
 * Parameters for negotiating and qualifying an AHB RIFE window session inside the plugin.
 */
data class PluginAhbWindowRequest(
    val sourceWidth: Int,
    val sourceHeight: Int,
    val outputWidth: Int,
    val outputHeight: Int,
    val sourceFps: Float,
    val targetFps: Int,
    val primaries: Int,
    val matrix: Int,
    val pixelBudgets: LongArray,
    val flowTiers: IntArray,
    val capabilityLimitMs: Double,
    val bypassFrameBudget: Boolean,
    val hostContext: Any? = null
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is PluginAhbWindowRequest) return false
        return sourceWidth == other.sourceWidth &&
            sourceHeight == other.sourceHeight &&
            outputWidth == other.outputWidth &&
            outputHeight == other.outputHeight &&
            sourceFps == other.sourceFps &&
            targetFps == other.targetFps &&
            primaries == other.primaries &&
            matrix == other.matrix &&
            pixelBudgets.contentEquals(other.pixelBudgets) &&
            flowTiers.contentEquals(other.flowTiers) &&
            capabilityLimitMs == other.capabilityLimitMs &&
            bypassFrameBudget == other.bypassFrameBudget &&
            hostContext == other.hostContext
    }

    override fun hashCode(): Int {
        var result = sourceWidth
        result = 31 * result + sourceHeight
        result = 31 * result + outputWidth
        result = 31 * result + outputHeight
        result = 31 * result + sourceFps.hashCode()
        result = 31 * result + targetFps
        result = 31 * result + primaries
        result = 31 * result + matrix
        result = 31 * result + pixelBudgets.contentHashCode()
        result = 31 * result + flowTiers.contentHashCode()
        result = 31 * result + capabilityLimitMs.hashCode()
        result = 31 * result + bypassFrameBudget.hashCode()
        result = 31 * result + (hostContext?.hashCode() ?: 0)
        return result
    }
}

/**
 * Active RIFE inference engine instance owned by a signed frame-interpolation plugin.
 */
interface PluginFrameRifeEngine : AutoCloseable {
    fun process(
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
    ): Int

    fun probeInterpolation(
        left: ByteBuffer,
        right: ByteBuffer,
        output: ByteBuffer,
        width: Int,
        height: Int,
        flowScale: Int,
        leftId: Long,
        rightId: Long
    ): Int

    fun rgbaToRgb(
        rgba: ByteBuffer,
        width: Int,
        height: Int,
        rgbOut: ByteBuffer,
        outputStride: Int
    ): Int

    fun isDuplicate(
        previous: ByteBuffer,
        current: ByteBuffer,
        width: Int,
        height: Int,
        stride: Int
    ): Boolean

    fun analyzeScene(
        left: ByteBuffer,
        right: ByteBuffer,
        width: Int,
        height: Int,
        stride: Int
    ): Int

    fun openAhbWindow(
        request: PluginAhbWindowRequest,
        isCurrent: () -> Boolean,
        onProbeLog: (String) -> Unit
    ): PluginFrameWindowBackend?

    fun unreliablePermille(): Int

    fun histogramPermille(): Int

    fun patchedTiles(): Int

    fun setMotionGuard(enabled: Boolean)

    fun stageNanos(): LongArray

    fun executionInfo(): String?

    fun deviceLost(): Boolean

    fun nativeWorkerCpuNanos(): Long?

    override fun close()
}

/**
 * Result of opening a RIFE engine through [PluginFrameRifeFactory.open].
 */
data class PluginFrameRifeOpenResult(
    val statusCode: Int,
    val engine: PluginFrameRifeEngine? = null
)

/**
 * Capability provider for `host.media.frame_interpolation` (RIFE native runtime + model).
 */
interface PluginFrameRifeFactory {
    fun open(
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
    ): PluginFrameRifeOpenResult

    fun rgbaToRgb(
        rgba: ByteBuffer,
        width: Int,
        height: Int,
        rgbOut: ByteBuffer,
        outputStride: Int
    ): Int

    fun isDuplicate(
        previous: ByteBuffer,
        current: ByteBuffer,
        width: Int,
        height: Int,
        stride: Int
    ): Boolean

    fun analyzeScene(
        left: ByteBuffer,
        right: ByteBuffer,
        width: Int,
        height: Int,
        stride: Int
    ): Int

    fun discardPreparedAhbAsync() = Unit
}

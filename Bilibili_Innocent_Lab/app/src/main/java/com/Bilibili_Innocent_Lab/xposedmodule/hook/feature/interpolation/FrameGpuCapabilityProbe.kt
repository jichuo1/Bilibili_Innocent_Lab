// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.interpolation

import android.os.Looper
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.ModuleNativeLoader
import java.lang.ref.WeakReference

/** Bounded GPU capability snapshot derived from headless Vulkan physical-device queries. */
internal enum class GpuArchitecture(val vendorId: Int) {
    QUALCOMM_ADRENO(0x5143),
    ARM_MALI(0x13B5),
    SAMSUNG_XCLIPSE_RDNA(0x1002),
    IMAGINATION_POWERVR(0x1010),
    HUAWEI_MALEOON(0x19E5),
    GENERIC_VULKAN(0),
    UNAVAILABLE(0);

    companion object {
        private const val SAMSUNG_VENDOR_ID = 0x144D

        fun fromVendorId(vendorId: Int, vulkanCompute: Boolean): GpuArchitecture = when {
            !vulkanCompute -> UNAVAILABLE
            vendorId == QUALCOMM_ADRENO.vendorId -> QUALCOMM_ADRENO
            vendorId == ARM_MALI.vendorId -> ARM_MALI
            vendorId == SAMSUNG_XCLIPSE_RDNA.vendorId || vendorId == SAMSUNG_VENDOR_ID -> SAMSUNG_XCLIPSE_RDNA
            vendorId == IMAGINATION_POWERVR.vendorId -> IMAGINATION_POWERVR
            vendorId == HUAWEI_MALEOON.vendorId -> HUAWEI_MALEOON
            else -> GENERIC_VULKAN
        }
    }
}

internal data class FrameGpuCapabilities(
    val vulkanAvailable: Boolean,
    val vulkanCompute: Boolean,
    val qcomBlockMatch: Boolean,
    val qcomLibraryReady: Boolean,
    val qcomAhbZeroCopy: Boolean,
    val vulkanAhbZeroCopy: Boolean,
    val vulkanSyncFd: Boolean,
    val fp16: Boolean,
    val subgroupOps: Boolean,
    val subgroupSize: Int,
    val cooperativeMatrix: Boolean,
    val integerDotProduct: Boolean,
    val architecture: GpuArchitecture,
    val supportedRuntimeAbi: Boolean
) {
    val qcomMotionSupported: Boolean
        get() = qcomBlockMatch && qcomLibraryReady && supportedRuntimeAbi

    val transientQcomLibraryMiss: Boolean
        get() = qcomBlockMatch && !qcomLibraryReady && supportedRuntimeAbi

    val rifeVulkanSupported: Boolean
        get() = vulkanCompute && supportedRuntimeAbi
}

internal sealed class FrameGpuProbeResult {
    data class Ready(val capabilities: FrameGpuCapabilities) : FrameGpuProbeResult()
    data class HardwareUnsupported(val capabilities: FrameGpuCapabilities) : FrameGpuProbeResult()
    data class PluginUnavailable(val detail: String?) : FrameGpuProbeResult()
    data class RestartRequired(val detail: String?) : FrameGpuProbeResult()
    data class TransientFailure(val reason: String) : FrameGpuProbeResult()
}

internal object FrameGpuCapabilityProbe {
    const val FLAG_VULKAN_AVAILABLE = 1L shl 0
    const val FLAG_VULKAN_COMPUTE = 1L shl 1
    const val FLAG_QCOM_BLOCK_MATCH = 1L shl 2
    const val FLAG_QCOM_AHB = 1L shl 3
    const val FLAG_VULKAN_AHB = 1L shl 4
    const val FLAG_VULKAN_SYNC_FD = 1L shl 5
    const val FLAG_SHADER_FP16 = 1L shl 6
    const val FLAG_SUBGROUP_OPS = 1L shl 7
    const val FLAG_COOP_MATRIX = 1L shl 8
    const val FLAG_DOT_PRODUCT = 1L shl 9

    private val SUPPORTED_ABIS = setOf("arm64-v8a", "armeabi-v7a")
    private val TRANSIENT_RETRY_BACKOFF_MS = longArrayOf(30L, 80L)

    private data class ProviderCapabilities(
        val provider: WeakReference<FrameRifePluginProvider>,
        val result: FrameGpuProbeResult
    )

    @Volatile private var cachedResult: ProviderCapabilities? = null
    @Volatile private var cacheGeneration = 0L

    private fun cachedResultFor(provider: FrameRifePluginProvider?): FrameGpuProbeResult? {
        if (provider == null) return null
        val snapshot = cachedResult ?: return null
        val cachedProvider = snapshot.provider.get() ?: return null
        return if (cachedProvider === provider) snapshot.result else null
    }

    fun cached(provider: FrameRifePluginProvider? = FrameInterpolationProviderBridge.activeProvider()): FrameGpuCapabilities? =
        when (val hit = cachedResultFor(provider)) {
            is FrameGpuProbeResult.Ready -> hit.capabilities
            is FrameGpuProbeResult.HardwareUnsupported -> hit.capabilities
            else -> null
        }

    fun resetCache() {
        synchronized(this) {
            cacheGeneration++
            cachedResult = null
        }
    }

    /**
     * Runs native Vulkan physical-device enumeration on a background worker against a single locked
     * [provider] snapshot, distinguishing verified hardware capability from plugin/restart/transient failures.
     */
    fun probeDetailed(
        provider: FrameRifePluginProvider? = FrameInterpolationProviderBridge.activeProvider(),
        forceRefresh: Boolean = false,
        sleepMs: (Long) -> Unit = Thread::sleep,
        runtimeAbi: String? = ModuleNativeLoader.runtimeAbi()
    ): FrameGpuProbeResult {
        if (!forceRefresh) {
            cachedResultFor(provider)?.let { return it }
        }
        val mainLooper = runCatching { Looper.getMainLooper() }.getOrNull()
        if (mainLooper != null) {
            check(Looper.myLooper() != mainLooper) { "GPU capability probe requires a background worker" }
        }
        synchronized(this) {
            if (!forceRefresh) {
                cachedResultFor(provider)?.let { return it }
            }
            val generation = cacheGeneration
            if (provider == null) {
                return FrameGpuProbeResult.PluginUnavailable("provider_missing")
            }
            if (provider.qcomStatus() == FrameRifeProviderState.RESTART_REQUIRED ||
                provider.qcomStatus() == FrameRifeProviderState.CLASSLOADER_MISMATCH
            ) {
                clearCacheIfMatchesLocked(provider)
                return FrameGpuProbeResult.RestartRequired(provider.lastQcomError() ?: "qcom_restart_required")
            }
            val runtimeAbiSupported = runtimeAbi != null && runtimeAbi in SUPPORTED_ABIS

            var attempt = 0
            while (true) {
                when (val rawOutcome = FrameWindowGeometry.rawGpuCapabilitiesDetailed(provider, runtimeAbi)) {
                    is RawGpuProbeOutcome.RestartRequired -> {
                        clearCacheIfMatchesLocked(provider)
                        return FrameGpuProbeResult.RestartRequired(rawOutcome.detail)
                    }
                    is RawGpuProbeOutcome.PluginUnavailable -> {
                        clearCacheIfMatchesLocked(provider)
                        return FrameGpuProbeResult.PluginUnavailable(rawOutcome.detail)
                    }
                    is RawGpuProbeOutcome.Failed -> {
                        return FrameGpuProbeResult.TransientFailure(rawOutcome.errorType)
                    }
                    is RawGpuProbeOutcome.Value -> {
                        val raw = rawOutcome.raw
                        val vulkanCompute = (raw and FLAG_VULKAN_COMPUTE) != 0L
                        val vendorId = (raw ushr 32).toInt()
                        val incompleteEnumeration = raw == 0L || (!vulkanCompute && vendorId == 0)
                        if (incompleteEnumeration) {
                            if (attempt < TRANSIENT_RETRY_BACKOFF_MS.size) {
                                sleepMs(TRANSIENT_RETRY_BACKOFF_MS[attempt])
                                attempt++
                                continue
                            }
                            return FrameGpuProbeResult.TransientFailure(
                                if (raw == 0L) "vulkan_probe_zero" else "vulkan_probe_incomplete"
                            )
                        }

                        if (!vulkanCompute) {
                            val unsupported = unpack(
                                raw = raw,
                                qcomLibraryReady = false,
                                supportedRuntimeAbi = runtimeAbiSupported
                            )
                            val result = FrameGpuProbeResult.HardwareUnsupported(unsupported)
                            cacheTerminalResultLocked(provider, generation, result)
                            return result
                        }

                        val wantsQcomProbe = runtimeAbiSupported && (raw and FLAG_QCOM_BLOCK_MATCH) != 0L
                        val qcomLibraryReady = if (wantsQcomProbe) {
                            probeQcomMotionLibrary(provider, runtimeAbi)
                        } else {
                            false
                        }
                        if (wantsQcomProbe && !qcomLibraryReady &&
                            provider.qcomStatus() == FrameRifeProviderState.RESTART_REQUIRED
                        ) {
                            clearCacheIfMatchesLocked(provider)
                            return FrameGpuProbeResult.RestartRequired(
                                provider.lastQcomError() ?: "qcom_restart_required"
                            )
                        }
                        val unpacked = unpack(
                            raw = raw,
                            qcomLibraryReady = qcomLibraryReady,
                            supportedRuntimeAbi = runtimeAbiSupported
                        )
                        val transientQcomLibraryMiss = unpacked.transientQcomLibraryMiss
                        val result = if (FrameInterpolationMode.supportedCandidates(unpacked).isEmpty()) {
                            FrameGpuProbeResult.HardwareUnsupported(unpacked)
                        } else {
                            FrameGpuProbeResult.Ready(unpacked)
                        }
                        if (!transientQcomLibraryMiss) {
                            cacheTerminalResultLocked(provider, generation, result)
                        }
                        return result
                    }
                }
            }
        }
    }

    private fun clearCacheIfMatchesLocked(provider: FrameRifePluginProvider) {
        if (cachedResult?.provider?.get() === provider) {
            cachedResult = null
        }
    }

    private fun cacheTerminalResultLocked(
        provider: FrameRifePluginProvider,
        generation: Long,
        result: FrameGpuProbeResult
    ) {
        if (generation == cacheGeneration &&
            provider.qcomFactoryOrNull() != null &&
            provider === FrameInterpolationProviderBridge.activeProvider()
        ) {
            cachedResult = ProviderCapabilities(WeakReference(provider), result)
        }
    }

    /** Runs native Vulkan physical-device enumeration on a background worker and caches the result. */
    fun probe(): FrameGpuCapabilities = when (val outcome = probeDetailed()) {
        is FrameGpuProbeResult.Ready -> outcome.capabilities
        is FrameGpuProbeResult.HardwareUnsupported -> outcome.capabilities
        is FrameGpuProbeResult.RestartRequired ->
            throw IllegalStateException("GPU capability probe requires restart: ${outcome.detail ?: "unknown"}")
        is FrameGpuProbeResult.PluginUnavailable ->
            throw IllegalStateException("GPU capability probe helper unavailable: ${outcome.detail ?: "unavailable"}")
        is FrameGpuProbeResult.TransientFailure ->
            throw IllegalStateException("GPU capability probe transient failure: ${outcome.reason}")
    }

    fun unpack(
        raw: Long,
        qcomLibraryReady: Boolean,
        supportedRuntimeAbi: Boolean
    ): FrameGpuCapabilities {
        val vulkanAvailable = (raw and FLAG_VULKAN_AVAILABLE) != 0L
        val vulkanCompute = (raw and FLAG_VULKAN_COMPUTE) != 0L
        val qcomBlockMatch = vulkanCompute && (raw and FLAG_QCOM_BLOCK_MATCH) != 0L
        val subgroupSize = ((raw ushr 16) and 0xFFL).toInt()
        val vendorId = (raw ushr 32).toInt()
        return FrameGpuCapabilities(
            vulkanAvailable = vulkanAvailable,
            vulkanCompute = vulkanCompute,
            qcomBlockMatch = qcomBlockMatch,
            qcomLibraryReady = qcomLibraryReady,
            qcomAhbZeroCopy = qcomBlockMatch && (raw and FLAG_QCOM_AHB) != 0L,
            vulkanAhbZeroCopy = vulkanCompute && (raw and FLAG_VULKAN_AHB) != 0L,
            vulkanSyncFd = vulkanCompute && (raw and FLAG_VULKAN_SYNC_FD) != 0L,
            fp16 = vulkanCompute && (raw and FLAG_SHADER_FP16) != 0L,
            subgroupOps = vulkanCompute && (raw and FLAG_SUBGROUP_OPS) != 0L,
            subgroupSize = subgroupSize,
            cooperativeMatrix = vulkanCompute && (raw and FLAG_COOP_MATRIX) != 0L,
            integerDotProduct = vulkanCompute && (raw and FLAG_DOT_PRODUCT) != 0L,
            architecture = GpuArchitecture.fromVendorId(vendorId, vulkanCompute),
            supportedRuntimeAbi = supportedRuntimeAbi
        )
    }

    private fun probeQcomMotionLibrary(provider: FrameRifePluginProvider?, runtimeAbi: String?): Boolean = probeQcomMotionLibraryWith {
        val qcomFactory = provider?.qcomFactoryOrNull() ?: provider?.prepareQcom(runtimeAbi)
            ?: error("QCOM plugin capability unavailable")
        check(qcomFactory.isQcomAvailable()) { "QCOM native library init returned false" }
    }

    internal fun probeQcomMotionLibraryWith(loader: () -> Unit): Boolean = try {
        loader()
        true
    } catch (_: LinkageError) {
        false
    } catch (_: Throwable) {
        false
    }
}

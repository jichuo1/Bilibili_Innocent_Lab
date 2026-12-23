// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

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

    val rifeVulkanSupported: Boolean
        get() = vulkanCompute && supportedRuntimeAbi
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

    private data class ProviderCapabilities(
        val provider: WeakReference<FrameRifePluginProvider>,
        val capabilities: FrameGpuCapabilities
    )
    @Volatile private var cachedResult: ProviderCapabilities? = null
    @Volatile private var cacheGeneration = 0L

    fun cached(): FrameGpuCapabilities? = cachedResult?.takeIf {
        val provider = it.provider.get()
        provider != null && provider === FrameInterpolationProviderBridge.activeProvider()
    }?.capabilities

    fun resetCache() {
        synchronized(this) {
            cacheGeneration++
            cachedResult = null
        }
    }

    /** Runs native Vulkan physical-device enumeration on a background worker and caches the result. */
    fun probe(): FrameGpuCapabilities {
        cached()?.let { return it }
        check(Looper.myLooper() != Looper.getMainLooper()) { "GPU capability probe requires a background worker" }
        synchronized(this) {
            cached()?.let { return it }
            val generation = cacheGeneration
            val provider = FrameInterpolationProviderBridge.activeProvider()
            cachedResult = null
            val runtimeAbi = ModuleNativeLoader.runtimeAbi()
            val runtimeAbiSupported = runtimeAbi != null && runtimeAbi in SUPPORTED_ABIS
            val raw = FrameWindowGeometry.rawGpuCapabilitiesOrNull()
            check(raw != null && raw != 0L) { "GPU capability probe helper unavailable" }
            val qcomLibraryReady = runtimeAbiSupported &&
                (raw and FLAG_QCOM_BLOCK_MATCH) != 0L &&
                probeQcomMotionLibrary(provider, runtimeAbi)
            val unpacked = unpack(
                raw = raw,
                qcomLibraryReady = qcomLibraryReady,
                supportedRuntimeAbi = runtimeAbiSupported
            )
            // Cache once the official plugin capability is active and no transient QCOM library load failure occurred.
            val transientQcomLibraryMiss = unpacked.qcomBlockMatch && !unpacked.qcomLibraryReady
            if (!transientQcomLibraryMiss &&
                generation == cacheGeneration &&
                provider?.qcomFactoryOrNull() != null &&
                provider === FrameInterpolationProviderBridge.activeProvider()
            ) {
                cachedResult = ProviderCapabilities(WeakReference(provider), unpacked)
            }
            return unpacked
        }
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

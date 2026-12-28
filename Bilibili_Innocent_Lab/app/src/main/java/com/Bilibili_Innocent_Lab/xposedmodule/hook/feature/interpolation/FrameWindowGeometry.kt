// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.interpolation

import android.view.Surface
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.ModuleNativeLoader
import java.util.Locale

internal sealed class RawGpuProbeOutcome {
    data class Value(val raw: Long) : RawGpuProbeOutcome()
    data class PluginUnavailable(val detail: String?) : RawGpuProbeOutcome()
    data class RestartRequired(val detail: String?) : RawGpuProbeOutcome()
    data class Failed(val errorType: String) : RawGpuProbeOutcome()
}

/**
 * Queries display window extent and headless Vulkan GPU capabilities through the verified
 * `host.media.frame_qcom` plugin capability; returns safe empty defaults when not installed.
 */
internal object FrameWindowGeometry {
    fun size(surface: Surface): Pair<Int, Int>? {
        if (!surface.isValid) return null
        val factory = FrameInterpolationProviderBridge.qcomFactory()
            ?: FrameInterpolationProviderBridge.prepareQcom(ModuleNativeLoader.runtimeAbi())
            ?: return null
        val extent = runCatching { factory.probeSurfaceExtent(surface) }.getOrNull() ?: return null
        if (extent.size < 2) return null
        val width = extent[0]
        val height = extent[1]
        return if (width > 0 && height > 0) width to height else null
    }

    /**
     * Headless Vulkan physical-device capability query bound strictly to [provider],
     * distinguishing plugin unavailability, process restart lock, and transient execution failures.
     */
    fun rawGpuCapabilitiesDetailed(
        provider: FrameRifePluginProvider?,
        runtimeAbi: String? = ModuleNativeLoader.runtimeAbi()
    ): RawGpuProbeOutcome {
        if (provider == null) {
            return RawGpuProbeOutcome.PluginUnavailable("provider_missing")
        }
        when (val preStatus = provider.qcomStatus()) {
            FrameRifeProviderState.RESTART_REQUIRED,
            FrameRifeProviderState.CLASSLOADER_MISMATCH -> {
                return RawGpuProbeOutcome.RestartRequired(provider.lastQcomError() ?: "qcom_restart_required")
            }
            FrameRifeProviderState.DISABLED,
            FrameRifeProviderState.ABI_UNSUPPORTED,
            FrameRifeProviderState.HASH_MISMATCH,
            FrameRifeProviderState.PLUGIN_UPDATE_REQUIRED -> {
                return RawGpuProbeOutcome.PluginUnavailable(
                    provider.lastQcomError() ?: preStatus.name.lowercase(Locale.ROOT)
                )
            }
            else -> Unit
        }
        val factory = provider.qcomFactoryOrNull() ?: provider.prepareQcom(runtimeAbi)
        if (factory == null) {
            val postStatus = provider.qcomStatus()
            val detail = provider.lastQcomError()
            return when (postStatus) {
                FrameRifeProviderState.RESTART_REQUIRED,
                FrameRifeProviderState.CLASSLOADER_MISMATCH ->
                    RawGpuProbeOutcome.RestartRequired(detail ?: "qcom_restart_required")
                FrameRifeProviderState.FAILED ->
                    RawGpuProbeOutcome.Failed(detail ?: "qcom_prepare_failed")
                else ->
                    RawGpuProbeOutcome.PluginUnavailable(detail ?: postStatus.name.lowercase(Locale.ROOT))
            }
        }
        return try {
            RawGpuProbeOutcome.Value(factory.probeGpuCapabilities())
        } catch (err: Throwable) {
            val postStatus = provider.qcomStatus()
            val linkage = BilpRifePluginProvider.findLinkageErrorInCauseChain(err)
            if (postStatus == FrameRifeProviderState.RESTART_REQUIRED || linkage != null) {
                RawGpuProbeOutcome.RestartRequired(
                    provider.lastQcomError() ?: (linkage ?: err).javaClass.simpleName
                )
            } else {
                RawGpuProbeOutcome.Failed(provider.lastQcomError() ?: err.javaClass.simpleName)
            }
        }
    }

    /**
     * Headless Vulkan physical-device capability bitmask; returns `null` when the plugin helper
     * is unavailable or fails to execute so callers can distinguish probe-unavailable from a
     * verified CPU-only Vulkan device.
     */
    fun rawGpuCapabilitiesOrNull(
        provider: FrameRifePluginProvider? = FrameInterpolationProviderBridge.activeProvider(),
        runtimeAbi: String? = ModuleNativeLoader.runtimeAbi()
    ): Long? = (rawGpuCapabilitiesDetailed(provider, runtimeAbi) as? RawGpuProbeOutcome.Value)?.raw

    /** Headless Vulkan physical-device capability bitmask; runs Vulkan queries in native plugin C++. */
    fun rawGpuCapabilities(): Long = rawGpuCapabilitiesOrNull() ?: 0L
}

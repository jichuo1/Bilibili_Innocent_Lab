package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.interpolation

import android.view.Surface
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.ModuleNativeLoader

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

    /** Headless Vulkan physical-device capability bitmask; runs Vulkan queries in native plugin C++. */
    fun rawGpuCapabilities(): Long {
        val factory = FrameInterpolationProviderBridge.qcomFactory()
            ?: FrameInterpolationProviderBridge.prepareQcom(ModuleNativeLoader.runtimeAbi())
            ?: return 0L
        return runCatching { factory.probeGpuCapabilities() }.getOrDefault(0L)
    }
}

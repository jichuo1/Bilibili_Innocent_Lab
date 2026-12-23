// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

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

    /**
     * Headless Vulkan physical-device capability bitmask; returns `null` when the plugin helper
     * is unavailable or fails to execute so callers can distinguish probe-unavailable from a
     * verified CPU-only Vulkan device.
     */
    fun rawGpuCapabilitiesOrNull(): Long? {
        val factory = FrameInterpolationProviderBridge.qcomFactory()
            ?: FrameInterpolationProviderBridge.prepareQcom(ModuleNativeLoader.runtimeAbi())
            ?: return null
        return runCatching { factory.probeGpuCapabilities() }.getOrNull()
    }

    /** Headless Vulkan physical-device capability bitmask; runs Vulkan queries in native plugin C++. */
    fun rawGpuCapabilities(): Long = rawGpuCapabilitiesOrNull() ?: 0L
}

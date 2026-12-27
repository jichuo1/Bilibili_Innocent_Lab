// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.visual

import android.graphics.SurfaceTexture

/**
 * Single source of truth for resizing and restoring offscreen host compositor
 * `Surface(SurfaceTexture)` buffers (e.g. Bilibili 8.84–9.25 `IjkExternalRenderThread`) across
 * both standalone [VisualSrOnlyBridge] and VFI-chained `FrameQcomBridge`.
 */
internal object VisualSurfaceTextureSizer {
    const val MAX_HOST_REAPPLY_ATTEMPTS = 4

    fun computeTarget(
        srcWidth: Int,
        srcHeight: Int,
        displayBounds: Pair<Int, Int>?,
        enhance1080p: Boolean
    ): Pair<Int, Int>? {
        val bounds = displayBounds ?: return null
        return VisualSrPolicy.surfaceTextureTargetExtent(
            srcWidth = srcWidth,
            srcHeight = srcHeight,
            displayWidth = bounds.first,
            displayHeight = bounds.second,
            enhance1080p = enhance1080p
        )
    }

    /**
     * Applies the computed SR buffer extent to [surfaceTexture].
     *
     * When [computeTarget] returns `null` (e.g. native >=1440p/4K or `displayBounds == null`),
     * [resetToSourceWhenNoTarget] controls whether the buffer is explicitly reset back to
     * `srcWidth x srcHeight` (standalone SR) or left untouched (VFI bridge without SR resize).
     *
     * @return `true` if `setDefaultBufferSize` was actually invoked and succeeded.
     */
    fun apply(
        surfaceTexture: SurfaceTexture?,
        srcWidth: Int,
        srcHeight: Int,
        displayBounds: Pair<Int, Int>?,
        enhance1080p: Boolean,
        resetToSourceWhenNoTarget: Boolean
    ): Boolean {
        val st = surfaceTexture ?: return false
        val target = computeTarget(srcWidth, srcHeight, displayBounds, enhance1080p)
        val targetW: Int
        val targetH: Int
        if (target != null) {
            targetW = target.first
            targetH = target.second
        } else if (resetToSourceWhenNoTarget && srcWidth > 0 && srcHeight > 0) {
            targetW = srcWidth
            targetH = srcHeight
        } else {
            return false
        }
        return try {
            st.setDefaultBufferSize(targetW, targetH)
            true
        } catch (_: Throwable) {
            false
        }
    }

    /**
     * Returns `true` when the host compositor has overwritten [surfaceTexture] to either a
     * non-aspect-aligned extent (e.g. portrait window dimensions `1080x2250` on a 16:9 stream)
     * or reset it back to native `srcWidth x srcHeight` even though an upscaled SR target applies.
     */
    fun shouldReapplyAfterHostResize(
        srcWidth: Int,
        srcHeight: Int,
        actualWidth: Int,
        actualHeight: Int,
        displayBounds: Pair<Int, Int>?,
        enhance1080p: Boolean
    ): Boolean {
        if (srcWidth <= 0 || srcHeight <= 0 || actualWidth <= 0 || actualHeight <= 0) return false
        if (!VisualSrPolicy.isAspectAligned(srcWidth, srcHeight, actualWidth, actualHeight)) return true
        val target = computeTarget(srcWidth, srcHeight, displayBounds, enhance1080p) ?: return false
        if (target.first == srcWidth && target.second == srcHeight) return false
        // Host render thread reset the offscreen SurfaceTexture back to native source dimensions
        // (e.g. after rotation/fullscreen transition); re-assert the SR target extent.
        return actualWidth == srcWidth && actualHeight == srcHeight
    }

    fun restore(
        surfaceTexture: SurfaceTexture?,
        srcWidth: Int,
        srcHeight: Int,
        wasResized: Boolean
    ) {
        if (!wasResized) return
        val st = surfaceTexture ?: return
        if (srcWidth <= 0 || srcHeight <= 0) return
        try {
            st.setDefaultBufferSize(srcWidth, srcHeight)
        } catch (_: Throwable) {
        }
    }
}

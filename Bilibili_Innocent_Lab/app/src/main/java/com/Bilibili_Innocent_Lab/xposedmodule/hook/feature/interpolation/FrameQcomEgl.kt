// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.interpolation

import android.graphics.SurfaceTexture
import android.opengl.EGL14
import android.opengl.EGLExt
import android.opengl.EGLSurface
import android.opengl.GLES11Ext
import android.opengl.GLES30
import android.os.Build
import android.view.Surface

/** The pbuffer keeps the QCOM capture and retirement context current after the host window disconnects. */
internal class FrameQcomEgl {
    enum class SurfaceColorSpace(val wireLabel: String) {
        DEFAULT_SDR("sdr"),
        BT2020_PQ("bt2020_pq"),
        BT2020_HLG("bt2020_hlg");

        val isHdr: Boolean get() = this == BT2020_PQ || this == BT2020_HLG
    }

    private var egl: FrameGl.Egl? = null
    private var scratch: EGLSurface = EGL14.EGL_NO_SURFACE
    private var window: EGLSurface = EGL14.EGL_NO_SURFACE
    private var rateOwner: Surface? = null
    private val extent = IntArray(1)
    private var textureId = 0
    private val presentationTime = PresentationTimeTracker()
    private val failedColorSpaces = mutableSetOf<SurfaceColorSpace>()
    var texture: SurfaceTexture? = null
        private set
    var input: Surface? = null
        private set
    var width = 0
        private set
    var height = 0
        private set
    var activeColorSpace: SurfaceColorSpace = SurfaceColorSpace.DEFAULT_SDR
        private set
    val oes: Int get() = textureId
    val connected: Boolean get() = window != EGL14.EGL_NO_SURFACE
    val is10BitContext: Boolean get() = egl?.colorFormat == FrameGl.ColorFormat.RGB10A2_HDR
    val supportsPq10: Boolean
        get() = is10BitContext && egl?.hasPqColorspace == true && SurfaceColorSpace.BT2020_PQ !in failedColorSpaces
    val supportsHlg10: Boolean
        get() = is10BitContext && egl?.hasHlgColorspace == true && SurfaceColorSpace.BT2020_HLG !in failedColorSpaces
    val supportsAnyHdr10: Boolean get() = supportsPq10 || supportsHlg10
    val timestampRejected: Long get() = presentationTime.rejectedCount

    fun preferredHdrColorSpace(displaySupportsPq: Boolean, displaySupportsHlg: Boolean): SurfaceColorSpace? = when {
        displaySupportsPq && supportsPq10 -> SurfaceColorSpace.BT2020_PQ
        displaySupportsHlg && supportsHlg10 -> SurfaceColorSpace.BT2020_HLG
        else -> null
    }

    fun prepare(width: Int, height: Int, prefer10Bit: Boolean = false) {
        failedColorSpaces.clear()
        val e = checkNotNull(
            FrameGl.create(
                EGL14.EGL_PBUFFER_BIT or EGL14.EGL_WINDOW_BIT,
                clientVersion = 3,
                prefer10Bit = prefer10Bit
            )
        )
        egl = e
        presentationTime.configure(EGL14.eglQueryString(e.display, EGL14.EGL_EXTENSIONS))
        scratch = EGL14.eglCreatePbufferSurface(
            e.display, e.config,
            intArrayOf(EGL14.EGL_WIDTH, 1, EGL14.EGL_HEIGHT, 1, EGL14.EGL_NONE), 0
        )
        check(scratch != EGL14.EGL_NO_SURFACE && EGL14.eglMakeCurrent(e.display, scratch, scratch, e.context))
        textureId = FrameGl.texture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES)
        check(textureId != 0)
        val queue = SurfaceTexture(textureId)
        texture = queue
        queue.setDefaultBufferSize(width, height)
        input = Surface(queue)
    }

    fun connect(
        display: Surface,
        fps: Int,
        colorSpace: SurfaceColorSpace = SurfaceColorSpace.DEFAULT_SDR,
        allowHlgFallback: Boolean = false
    ) {
        val e = checkNotNull(egl)
        val (created, usedCs) = createAndMakeCurrentWithFallback(
            e,
            display,
            effectiveTargetFor(colorSpace, allowHlgFallback),
            allowHlgFallback
        )
        window = created
        activeColorSpace = usedCs
        check(connected)
        width = dimension(EGL14.EGL_WIDTH)
        height = dimension(EGL14.EGL_HEIGHT)
        if (fps > 0 && Build.VERSION.SDK_INT >= 31) {
            try {
                display.setFrameRate(fps.toFloat(), Surface.FRAME_RATE_COMPATIBILITY_FIXED_SOURCE, Surface.CHANGE_FRAME_RATE_ALWAYS)
                rateOwner = display
            } catch (_: Throwable) {
            }
        }
    }

    fun updateFrameRate(display: Surface, fps: Int) {
        if (!connected || fps <= 0 || Build.VERSION.SDK_INT < 31 || !display.isValid) return
        try {
            display.setFrameRate(fps.toFloat(), Surface.FRAME_RATE_COMPATIBILITY_FIXED_SOURCE, Surface.CHANGE_FRAME_RATE_ALWAYS)
            rateOwner = display
        } catch (_: Throwable) {
        }
    }

    /**
     * Switches the window `EGLSurface` colorspace (`DEFAULT_SDR` <-> `BT2020_PQ` / `BT2020_HLG`)
     * on the same `EGLContext` without tearing down compiled shaders or FBOs. Any colorspace
     * rejected by the driver is latched in [failedColorSpaces] so callers never thrash per frame.
     */
    fun reconfigureColorSpace(
        display: Surface,
        target: SurfaceColorSpace,
        allowHlgFallback: Boolean = false
    ): Boolean {
        val e = egl ?: return false
        if (!connected || !runCatching { display.isValid }.getOrDefault(false)) return false
        val effectiveTarget = effectiveTargetFor(target, allowHlgFallback)
        if (effectiveTarget == activeColorSpace) return false

        val oldWindow = window
        window = EGL14.EGL_NO_SURFACE
        val switchedToScratch = runCatching {
            EGL14.eglMakeCurrent(e.display, scratch, scratch, e.context)
        }.getOrDefault(false)
        if (!switchedToScratch) {
            EGL14.eglGetError()
            window = oldWindow
            failedColorSpaces += effectiveTarget
            return false
        }
        try {
            EGL14.eglDestroySurface(e.display, oldWindow)
        } catch (_: Throwable) {
        }
        val (created, usedCs) = createAndMakeCurrentWithFallback(e, display, effectiveTarget, allowHlgFallback)
        if (created == EGL14.EGL_NO_SURFACE) {
            activeColorSpace = SurfaceColorSpace.DEFAULT_SDR
            failedColorSpaces += effectiveTarget
            try {
                EGL14.eglMakeCurrent(e.display, scratch, scratch, e.context)
            } catch (_: Throwable) {
            }
            return false
        }
        window = created
        activeColorSpace = usedCs
        syncExtent()
        return true
    }

    private fun effectiveTargetFor(requested: SurfaceColorSpace, allowHlgFallback: Boolean): SurfaceColorSpace = when (requested) {
        SurfaceColorSpace.BT2020_PQ -> when {
            supportsPq10 -> SurfaceColorSpace.BT2020_PQ
            allowHlgFallback && supportsHlg10 -> SurfaceColorSpace.BT2020_HLG
            else -> SurfaceColorSpace.DEFAULT_SDR
        }
        SurfaceColorSpace.BT2020_HLG -> if (supportsHlg10) SurfaceColorSpace.BT2020_HLG else SurfaceColorSpace.DEFAULT_SDR
        SurfaceColorSpace.DEFAULT_SDR -> SurfaceColorSpace.DEFAULT_SDR
    }

    private fun createAndMakeCurrentWithFallback(
        e: FrameGl.Egl,
        display: Surface,
        requested: SurfaceColorSpace,
        allowHlgFallback: Boolean
    ): Pair<EGLSurface, SurfaceColorSpace> {
        if (requested == SurfaceColorSpace.BT2020_PQ &&
            e.colorFormat == FrameGl.ColorFormat.RGB10A2_HDR &&
            e.hasPqColorspace &&
            SurfaceColorSpace.BT2020_PQ !in failedColorSpaces
        ) {
            val pqAttrs = intArrayOf(EGL_GL_COLORSPACE_KHR, EGL_GL_COLORSPACE_BT2020_PQ_EXT, EGL14.EGL_NONE)
            val pqSurface = tryCreateAndBindSurface(e, display, pqAttrs) { surface ->
                applyHdr10StaticMetadata(e, surface)
            }
            if (pqSurface != EGL14.EGL_NO_SURFACE) return pqSurface to SurfaceColorSpace.BT2020_PQ
            failedColorSpaces += SurfaceColorSpace.BT2020_PQ
        }
        if ((requested == SurfaceColorSpace.BT2020_HLG || (requested == SurfaceColorSpace.BT2020_PQ && allowHlgFallback)) &&
            e.colorFormat == FrameGl.ColorFormat.RGB10A2_HDR &&
            e.hasHlgColorspace &&
            SurfaceColorSpace.BT2020_HLG !in failedColorSpaces
        ) {
            val hlgAttrs = intArrayOf(EGL_GL_COLORSPACE_KHR, EGL_GL_COLORSPACE_BT2020_HLG_EXT, EGL14.EGL_NONE)
            val hlgSurface = tryCreateAndBindSurface(e, display, hlgAttrs)
            if (hlgSurface != EGL14.EGL_NO_SURFACE) return hlgSurface to SurfaceColorSpace.BT2020_HLG
            failedColorSpaces += SurfaceColorSpace.BT2020_HLG
        }

        val sdrSurface = tryCreateAndBindSurface(e, display, intArrayOf(EGL14.EGL_NONE))
        if (sdrSurface != EGL14.EGL_NO_SURFACE) return sdrSurface to SurfaceColorSpace.DEFAULT_SDR

        // Some strict R10G10B10A2 drivers reject [EGL_NONE]; fall back to explicit linear colorspace
        // (pass-through, avoids double-gamma encoding of EGL_GL_COLORSPACE_SRGB_KHR).
        if (e.colorFormat == FrameGl.ColorFormat.RGB10A2_HDR && e.hasLinearColorspace) {
            val linearAttrs = intArrayOf(EGL_GL_COLORSPACE_KHR, EGL_GL_COLORSPACE_LINEAR_KHR, EGL14.EGL_NONE)
            val linearSurface = tryCreateAndBindSurface(e, display, linearAttrs)
            if (linearSurface != EGL14.EGL_NO_SURFACE) return linearSurface to SurfaceColorSpace.DEFAULT_SDR
        }
        return EGL14.EGL_NO_SURFACE to SurfaceColorSpace.DEFAULT_SDR
    }

    private fun tryCreateAndBindSurface(
        e: FrameGl.Egl,
        display: Surface,
        attrs: IntArray,
        configure: ((EGLSurface) -> Unit)? = null
    ): EGLSurface {
        val surface = try {
            EGL14.eglCreateWindowSurface(e.display, e.config, display, attrs, 0)
        } catch (_: Throwable) {
            EGL14.eglGetError()
            return EGL14.EGL_NO_SURFACE
        }
        if (surface == EGL14.EGL_NO_SURFACE) {
            EGL14.eglGetError()
            return EGL14.EGL_NO_SURFACE
        }
        configure?.invoke(surface)
        val bound = try {
            EGL14.eglMakeCurrent(e.display, surface, surface, e.context)
        } catch (_: Throwable) {
            false
        }
        if (!bound) {
            EGL14.eglGetError()
            try { EGL14.eglDestroySurface(e.display, surface) } catch (_: Throwable) {}
            return EGL14.EGL_NO_SURFACE
        }
        return surface
    }

    /**
     * Attaches DCI-P3 D65 / 1000-nit SMPTE ST 2086 & consistent CTA-861.3 HDR10 static metadata
     * (`MaxCLL == MasteringMax == 1000 nits`). Checks every return value and clears EGL errors.
     */
    private fun applyHdr10StaticMetadata(e: FrameGl.Egl, surface: EGLSurface): Boolean {
        fun setAttr(attr: Int, value: Int): Boolean {
            val ok = try {
                EGL14.eglSurfaceAttrib(e.display, surface, attr, value)
            } catch (_: Throwable) {
                false
            }
            if (!ok) EGL14.eglGetError()
            return ok
        }
        var ok = true
        if (e.hasSmpte2086Metadata) {
            ok = setAttr(EGL_SMPTE2086_DISPLAY_PRIMARY_RX_EXT, 34000) && // 0.680
                setAttr(EGL_SMPTE2086_DISPLAY_PRIMARY_RY_EXT, 16000) && // 0.320
                setAttr(EGL_SMPTE2086_DISPLAY_PRIMARY_GX_EXT, 13250) && // 0.265
                setAttr(EGL_SMPTE2086_DISPLAY_PRIMARY_GY_EXT, 34500) && // 0.690
                setAttr(EGL_SMPTE2086_DISPLAY_PRIMARY_BX_EXT, 7500) &&  // 0.150
                setAttr(EGL_SMPTE2086_DISPLAY_PRIMARY_BY_EXT, 3000) &&  // 0.060
                setAttr(EGL_SMPTE2086_WHITE_POINT_X_EXT, 15635) &&      // 0.3127
                setAttr(EGL_SMPTE2086_WHITE_POINT_Y_EXT, 16450) &&      // 0.3290
                setAttr(EGL_SMPTE2086_MAX_LUMINANCE_EXT, HDR10_MASTERING_MAX_NITS * EGL_METADATA_SCALING_EXT) &&
                setAttr(EGL_SMPTE2086_MIN_LUMINANCE_EXT, 50)            // 0.001 nits
        }
        if (e.hasCta8613Metadata) {
            ok = setAttr(EGL_CTA861_3_MAX_CONTENT_LIGHT_LEVEL_EXT, HDR10_MAX_CLL_NITS * EGL_METADATA_SCALING_EXT) &&
                setAttr(EGL_CTA861_3_MAX_FRAME_AVERAGE_LEVEL_EXT, HDR10_MAX_FALL_NITS * EGL_METADATA_SCALING_EXT) &&
                ok
        }
        return ok
    }

    private fun dimension(key: Int): Int {
        check(EGL14.eglQuerySurface(checkNotNull(egl).display, window, key, extent, 0))
        return extent[0]
    }

    fun extentUnchanged() = width == dimension(EGL14.EGL_WIDTH) && height == dimension(EGL14.EGL_HEIGHT)

    /** Synchronizes cached EGL window dimensions unconditionally. */
    fun syncExtent() {
        width = dimension(EGL14.EGL_WIDTH)
        height = dimension(EGL14.EGL_HEIGHT)
    }

    /** Refreshes cached EGL window dimensions (e.g. after portrait/fullscreen resize). Returns true if changed. */
    fun refreshExtent(): Boolean {
        val prevW = width
        val prevH = height
        syncExtent()
        return width != prevW || height != prevH
    }

    fun swap(dueNs: Long) {
        val e = checkNotNull(egl)
        val applied = presentationTime.apply {
            EGLExt.eglPresentationTimeANDROID(e.display, window, dueNs)
        }
        if (!applied) Unit
        check(EGL14.eglSwapBuffers(e.display, window))
    }

    fun swapImmediate() {
        val e = checkNotNull(egl)
        check(EGL14.eglSwapBuffers(e.display, window))
    }

    fun disconnect() {
        val surface = window
        val owner = rateOwner
        window = EGL14.EGL_NO_SURFACE
        rateOwner = null
        activeColorSpace = SurfaceColorSpace.DEFAULT_SDR
        if (surface == EGL14.EGL_NO_SURFACE && owner == null) return
        val e = egl
        try {
            if (e != null && e.display != EGL14.EGL_NO_DISPLAY) {
                val restored = runCatching {
                    EGL14.eglMakeCurrent(e.display, scratch, scratch, e.context)
                }.getOrDefault(false)
                if (!restored) {
                    try {
                        EGL14.eglMakeCurrent(e.display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
                    } catch (_: Throwable) {
                    }
                }
            }
            if (Build.VERSION.SDK_INT >= 31 && owner != null && runCatching { owner.isValid }.getOrDefault(false)) {
                try {
                    owner.setFrameRate(0f, Surface.FRAME_RATE_COMPATIBILITY_DEFAULT)
                } catch (_: Throwable) {
                }
            }
        } finally {
            if (e != null && e.display != EGL14.EGL_NO_DISPLAY && surface != EGL14.EGL_NO_SURFACE) {
                try {
                    EGL14.eglDestroySurface(e.display, surface)
                } catch (_: Throwable) {
                }
            }
        }
    }

    fun close() {
        try {
            disconnect()
        } finally {
            failedColorSpaces.clear()
            try { input?.release() } catch (_: Throwable) {}
            input = null
            try { texture?.release() } catch (_: Throwable) {}
            texture = null
            val e = egl
            val tex = textureId
            textureId = 0
            val pbuffer = scratch
            scratch = EGL14.EGL_NO_SURFACE
            egl = null
            if (e != null) {
                try {
                    if (tex != 0 && runCatching { EGL14.eglGetCurrentContext() == e.context }.getOrDefault(false)) {
                        try { GLES30.glDeleteTextures(1, intArrayOf(tex), 0) } catch (_: Throwable) {}
                    }
                    if (pbuffer != EGL14.EGL_NO_SURFACE && e.display != EGL14.EGL_NO_DISPLAY) {
                        try { EGL14.eglDestroySurface(e.display, pbuffer) } catch (_: Throwable) {}
                    }
                } finally {
                    try { FrameGl.release(e) } catch (_: Throwable) {}
                }
            }
        }
    }

    internal class PresentationTimeTracker {
        @Volatile var supported: Boolean = true
            private set
        @Volatile var rejectedCount: Long = 0L
            private set

        fun configure(extensions: String?) {
            supported = supportsPresentationTime(extensions)
        }

        fun apply(action: () -> Boolean): Boolean {
            val applied = tryPresentationTime(supported, action)
            if (!applied) rejectedCount++
            return applied
        }
    }

    companion object {
        private const val PRESENTATION_TIME_EXTENSION = "EGL_ANDROID_presentation_time"
        private const val EGL_GL_COLORSPACE_KHR = 0x309D
        private const val EGL_GL_COLORSPACE_LINEAR_KHR = 0x308A
        private const val EGL_GL_COLORSPACE_BT2020_PQ_EXT = 0x3340
        private const val EGL_GL_COLORSPACE_BT2020_HLG_EXT = 0x3540
        private const val EGL_SMPTE2086_DISPLAY_PRIMARY_RX_EXT = 0x3341
        private const val EGL_SMPTE2086_DISPLAY_PRIMARY_RY_EXT = 0x3342
        private const val EGL_SMPTE2086_DISPLAY_PRIMARY_GX_EXT = 0x3343
        private const val EGL_SMPTE2086_DISPLAY_PRIMARY_GY_EXT = 0x3344
        private const val EGL_SMPTE2086_DISPLAY_PRIMARY_BX_EXT = 0x3345
        private const val EGL_SMPTE2086_DISPLAY_PRIMARY_BY_EXT = 0x3346
        private const val EGL_SMPTE2086_WHITE_POINT_X_EXT = 0x3347
        private const val EGL_SMPTE2086_WHITE_POINT_Y_EXT = 0x3348
        private const val EGL_SMPTE2086_MAX_LUMINANCE_EXT = 0x3349
        private const val EGL_SMPTE2086_MIN_LUMINANCE_EXT = 0x334A
        private const val EGL_CTA861_3_MAX_CONTENT_LIGHT_LEVEL_EXT = 0x3360
        private const val EGL_CTA861_3_MAX_FRAME_AVERAGE_LEVEL_EXT = 0x3361
        private const val EGL_METADATA_SCALING_EXT = 50000
        internal const val HDR10_MASTERING_MAX_NITS = 1000
        internal const val HDR10_MAX_CLL_NITS = 1000
        internal const val HDR10_MAX_FALL_NITS = 350

        internal fun supportsPresentationTime(extensions: String?): Boolean =
            extensions == null || extensions.splitToSequence(' ', '\t', '\n', '\r')
                .any { it == PRESENTATION_TIME_EXTENSION }

        internal fun tryPresentationTime(supported: Boolean, apply: () -> Boolean): Boolean =
            supported && runCatching { apply() }.getOrDefault(false)
    }
}

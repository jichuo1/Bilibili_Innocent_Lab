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
    private var egl: FrameGl.Egl? = null
    private var scratch: EGLSurface = EGL14.EGL_NO_SURFACE
    private var window: EGLSurface = EGL14.EGL_NO_SURFACE
    private var rateOwner: Surface? = null
    private val extent = IntArray(1)
    private var textureId = 0
    private val presentationTime = PresentationTimeTracker()
    var texture: SurfaceTexture? = null
        private set
    var input: Surface? = null
        private set
    var width = 0
        private set
    var height = 0
        private set
    val oes: Int get() = textureId
    val connected: Boolean get() = window != EGL14.EGL_NO_SURFACE
    val timestampRejected: Long get() = presentationTime.rejectedCount

    fun prepare(width: Int, height: Int) {
        val e = checkNotNull(FrameGl.create(EGL14.EGL_PBUFFER_BIT or EGL14.EGL_WINDOW_BIT, clientVersion = 3))
        egl = e
        presentationTime.configure(EGL14.eglQueryString(e.display, EGL14.EGL_EXTENSIONS))
        scratch = EGL14.eglCreatePbufferSurface(e.display, e.config,
            intArrayOf(EGL14.EGL_WIDTH, 1, EGL14.EGL_HEIGHT, 1, EGL14.EGL_NONE), 0)
        check(scratch != EGL14.EGL_NO_SURFACE && EGL14.eglMakeCurrent(e.display, scratch, scratch, e.context))
        textureId = FrameGl.texture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES)
        check(textureId != 0)
        val queue = SurfaceTexture(textureId)
        texture = queue
        queue.setDefaultBufferSize(width, height)
        input = Surface(queue)
    }

    fun connect(display: Surface, fps: Int) {
        val e = checkNotNull(egl)
        window = EGL14.eglCreateWindowSurface(e.display, e.config, display, intArrayOf(EGL14.EGL_NONE), 0)
        check(connected && EGL14.eglMakeCurrent(e.display, window, window, e.context))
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

        internal fun supportsPresentationTime(extensions: String?): Boolean =
            extensions == null || extensions.splitToSequence(' ', '\t', '\n', '\r')
                .any { it == PRESENTATION_TIME_EXTENSION }

        internal fun tryPresentationTime(supported: Boolean, apply: () -> Boolean): Boolean =
            supported && runCatching { apply() }.getOrDefault(false)
    }
}

// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.interpolation

import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.GLES20
import java.nio.FloatBuffer

/** 捕获与呈现线程共用的最小 GLES2/EGL 工具；每个线程各有自己的显示连接与上下文。 */
internal object FrameGl {
    enum class ColorFormat {
        RGBA8_SDR,
        RGB10A2_HDR
    }

    class Egl(
        val display: EGLDisplay,
        val config: EGLConfig,
        val context: EGLContext,
        val colorFormat: ColorFormat = ColorFormat.RGBA8_SDR,
        val hasHlgColorspace: Boolean = false,
        val hasPqColorspace: Boolean = false,
        val hasLinearColorspace: Boolean = false,
        val hasSmpte2086Metadata: Boolean = false,
        val hasCta8613Metadata: Boolean = false
    )

    internal const val EGL_OPENGL_ES3_BIT_KHR = 0x0040
    internal const val EXT_GL_COLORSPACE = "EGL_KHR_gl_colorspace"
    internal const val EXT_BT2020_HLG = "EGL_EXT_gl_colorspace_bt2020_hlg"
    internal const val EXT_BT2020_PQ = "EGL_EXT_gl_colorspace_bt2020_pq"
    internal const val EXT_SMPTE2086_METADATA = "EGL_EXT_surface_SMPTE2086_metadata"
    internal const val EXT_CTA861_3_METADATA = "EGL_EXT_surface_CTA861_3_metadata"
    private const val MAX_ENUM_CONFIGS = 4096

    /**
     * highPriority：呈现上下文请求 EGL_IMG_context_priority 的高优先级。呈现绘制与 Vulkan 推理共用 GPU，
     * 推理（约 20 ms）在跑时普通优先级的绘制要排在其后，交付时刻因此抖动约 10 ms（真机）；扩展缺失时照常创建。
     *
     * prefer10Bit：仅在 clientVersion == 3 且设备同时支持 R10G10B10A2 与 BT2020_HLG/PQ 扩展时选择 10-bit 配置；
     * 10-bit/高优先级创建失败时逐级降为 10-bit 普通优先级 → 8-bit 高优先级 → 8-bit 普通优先级。
     */
    fun create(
        surfaceType: Int,
        highPriority: Boolean = false,
        clientVersion: Int = 2,
        prefer10Bit: Boolean = false
    ): Egl? {
        require(clientVersion == 2 || clientVersion == 3)
        val display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        val version = IntArray(2)
        if (display == EGL14.EGL_NO_DISPLAY || !EGL14.eglInitialize(display, version, 0, version, 1)) {
            EGL14.eglGetError()
            return null
        }
        val extTokens = parseExtensionTokens(EGL14.eglQueryString(display, EGL14.EGL_EXTENSIONS))
        val hasCs = EXT_GL_COLORSPACE in extTokens
        val hasHlg = hasCs && (EXT_BT2020_HLG in extTokens)
        val hasPq = hasCs && (EXT_BT2020_PQ in extTokens)
        val hasSmpte2086 = EXT_SMPTE2086_METADATA in extTokens
        val hasCta8613 = EXT_CTA861_3_METADATA in extTokens
        val canHighPriority = highPriority && ("EGL_IMG_context_priority" in extTokens)

        if (prefer10Bit && clientVersion == 3 && (hasHlg || hasPq)) {
            val hdrConfig = chooseExactConfig(
                display, surfaceType, clientVersion, red = 10, green = 10, blue = 10, alpha = 2
            )
            if (hdrConfig != null) {
                val hdrCtx = createContextWithPriorityFallback(display, hdrConfig, clientVersion, canHighPriority)
                if (hdrCtx != EGL14.EGL_NO_CONTEXT) {
                    return Egl(
                        display = display,
                        config = hdrConfig,
                        context = hdrCtx,
                        colorFormat = ColorFormat.RGB10A2_HDR,
                        hasHlgColorspace = hasHlg,
                        hasPqColorspace = hasPq,
                        hasLinearColorspace = hasCs,
                        hasSmpte2086Metadata = hasSmpte2086,
                        hasCta8613Metadata = hasCta8613
                    )
                }
            }
        }

        val sdrConfig = chooseExactConfig(
            display, surfaceType, clientVersion, red = 8, green = 8, blue = 8, alpha = 8
        ) ?: return null
        val sdrCtx = createContextWithPriorityFallback(display, sdrConfig, clientVersion, canHighPriority)
        if (sdrCtx == EGL14.EGL_NO_CONTEXT) return null
        return Egl(
            display = display,
            config = sdrConfig,
            context = sdrCtx,
            colorFormat = ColorFormat.RGBA8_SDR,
            hasHlgColorspace = hasHlg,
            hasPqColorspace = hasPq,
            hasLinearColorspace = hasCs,
            hasSmpte2086Metadata = hasSmpte2086,
            hasCta8613Metadata = hasCta8613
        )
    }

    /** Single-source 10-bit EGL extension + exact `R10G10B10A2` config probe for [VisualHdrCapabilities]. */
    internal fun probe10BitHdrSupport(): Pair<Boolean, Boolean> {
        return runCatching {
            val display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
            if (display == EGL14.EGL_NO_DISPLAY) return@runCatching false to false
            val ver = IntArray(2)
            if (!EGL14.eglInitialize(display, ver, 0, ver, 1)) {
                EGL14.eglGetError()
                return@runCatching false to false
            }
            val extTokens = parseExtensionTokens(EGL14.eglQueryString(display, EGL14.EGL_EXTENSIONS))
            val hasCs = EXT_GL_COLORSPACE in extTokens
            val hasHlg = hasCs && (EXT_BT2020_HLG in extTokens)
            val hasPq = hasCs && (EXT_BT2020_PQ in extTokens)
            if (!hasHlg && !hasPq) return@runCatching false to false
            val exact10 = chooseExactConfig(
                display = display,
                surfaceType = EGL14.EGL_WINDOW_BIT or EGL14.EGL_PBUFFER_BIT,
                clientVersion = 3,
                red = 10,
                green = 10,
                blue = 10,
                alpha = 2
            ) != null
            (exact10 && hasHlg) to (exact10 && hasPq)
        }.getOrDefault(false to false)
    }

    internal fun parseExtensionTokens(extensions: String?): Set<String> =
        extensions.orEmpty().splitToSequence(' ', '\t', '\n', '\r').filter { it.isNotEmpty() }.toHashSet()

    internal fun chooseExactConfig(
        display: EGLDisplay,
        surfaceType: Int,
        clientVersion: Int,
        red: Int,
        green: Int,
        blue: Int,
        alpha: Int
    ): EGLConfig? {
        val attributes = intArrayOf(
            EGL14.EGL_COLOR_BUFFER_TYPE, EGL14.EGL_RGB_BUFFER,
            EGL14.EGL_RED_SIZE, red,
            EGL14.EGL_GREEN_SIZE, green,
            EGL14.EGL_BLUE_SIZE, blue,
            EGL14.EGL_ALPHA_SIZE, alpha,
            EGL14.EGL_RENDERABLE_TYPE,
            if (clientVersion == 3) EGL_OPENGL_ES3_BIT_KHR else EGL14.EGL_OPENGL_ES2_BIT,
            EGL14.EGL_SURFACE_TYPE, surfaceType,
            EGL14.EGL_NONE
        )
        val total = IntArray(1)
        if (!EGL14.eglChooseConfig(display, attributes, 0, null, 0, 0, total, 0) || total[0] < 1) {
            EGL14.eglGetError()
            return null
        }
        val capacity = total[0].coerceAtMost(MAX_ENUM_CONFIGS)
        val configs = arrayOfNulls<EGLConfig>(capacity)
        val count = IntArray(1)
        if (!EGL14.eglChooseConfig(display, attributes, 0, configs, 0, configs.size, count, 0) || count[0] < 1) {
            EGL14.eglGetError()
            return null
        }
        val v = IntArray(1)
        var firstExactClean: EGLConfig? = null
        var firstConformantSdr: EGLConfig? = null
        for (i in 0 until count[0]) {
            val c = configs[i] ?: continue
            val bufType = if (EGL14.eglGetConfigAttrib(display, c, EGL14.EGL_COLOR_BUFFER_TYPE, v, 0)) v[0] else -1
            if (bufType != EGL14.EGL_RGB_BUFFER) continue
            val caveat = if (EGL14.eglGetConfigAttrib(display, c, EGL14.EGL_CONFIG_CAVEAT, v, 0)) v[0] else EGL14.EGL_SLOW_CONFIG
            if (caveat == EGL14.EGL_SLOW_CONFIG) continue
            if (red == 10 && caveat != EGL14.EGL_NONE) continue
            val r = if (EGL14.eglGetConfigAttrib(display, c, EGL14.EGL_RED_SIZE, v, 0)) v[0] else -1
            val g = if (EGL14.eglGetConfigAttrib(display, c, EGL14.EGL_GREEN_SIZE, v, 0)) v[0] else -1
            val b = if (EGL14.eglGetConfigAttrib(display, c, EGL14.EGL_BLUE_SIZE, v, 0)) v[0] else -1
            val a = if (EGL14.eglGetConfigAttrib(display, c, EGL14.EGL_ALPHA_SIZE, v, 0)) v[0] else -1
            if (r == red && g == green && b == blue && a == alpha) {
                val depth = if (EGL14.eglGetConfigAttrib(display, c, EGL14.EGL_DEPTH_SIZE, v, 0)) v[0] else -1
                val stencil = if (EGL14.eglGetConfigAttrib(display, c, EGL14.EGL_STENCIL_SIZE, v, 0)) v[0] else -1
                val samples = if (EGL14.eglGetConfigAttrib(display, c, EGL14.EGL_SAMPLES, v, 0)) v[0] else -1
                if (depth == 0 && stencil == 0 && samples == 0) return c
                if (firstExactClean == null) firstExactClean = c
            } else if (red == 8 && firstConformantSdr == null) {
                firstConformantSdr = c
            }
        }
        return firstExactClean ?: if (red == 8) (firstConformantSdr ?: configs[0]) else null
    }

    private fun createContextWithPriorityFallback(
        display: EGLDisplay,
        config: EGLConfig,
        clientVersion: Int,
        tryHighPriority: Boolean
    ): EGLContext {
        if (tryHighPriority) {
            val hiAttrs = intArrayOf(
                EGL14.EGL_CONTEXT_CLIENT_VERSION, clientVersion,
                CONTEXT_PRIORITY_LEVEL_IMG, CONTEXT_PRIORITY_HIGH_IMG,
                EGL14.EGL_NONE
            )
            val hiCtx = EGL14.eglCreateContext(display, config, EGL14.EGL_NO_CONTEXT, hiAttrs, 0)
            if (hiCtx != EGL14.EGL_NO_CONTEXT) return hiCtx
            EGL14.eglGetError()
        }
        val stdAttrs = intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, clientVersion, EGL14.EGL_NONE)
        val stdCtx = EGL14.eglCreateContext(display, config, EGL14.EGL_NO_CONTEXT, stdAttrs, 0)
        if (stdCtx == EGL14.EGL_NO_CONTEXT) EGL14.eglGetError()
        return stdCtx
    }

    fun release(egl: Egl?) {
        egl ?: return
        EGL14.eglMakeCurrent(egl.display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
        EGL14.eglDestroyContext(egl.display, egl.context)
        EGL14.eglReleaseThread()
    }

    fun texture(kind: Int): Int {
        val names = IntArray(1)
        GLES20.glGenTextures(1, names, 0)
        GLES20.glBindTexture(kind, names[0])
        GLES20.glTexParameteri(kind, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(kind, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(kind, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(kind, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
        return names[0]
    }

    fun program(vertexSource: String, fragmentSource: String): Int? {
        fun shader(type: Int, source: String): Int? {
            val shader = GLES20.glCreateShader(type)
            if (shader == 0) return null
            GLES20.glShaderSource(shader, source)
            GLES20.glCompileShader(shader)
            val status = IntArray(1)
            GLES20.glGetShaderiv(shader, GLES20.GL_COMPILE_STATUS, status, 0)
            if (status[0] == 0) {
                GLES20.glDeleteShader(shader)
                return null
            }
            return shader
        }
        val vertex = shader(GLES20.GL_VERTEX_SHADER, vertexSource) ?: return null
        val fragment = shader(GLES20.GL_FRAGMENT_SHADER, fragmentSource) ?: run {
            GLES20.glDeleteShader(vertex)
            return null
        }
        val program = GLES20.glCreateProgram()
        if (program == 0) {
            GLES20.glDeleteShader(vertex)
            GLES20.glDeleteShader(fragment)
            return null
        }
        GLES20.glAttachShader(program, vertex)
        GLES20.glAttachShader(program, fragment)
        GLES20.glLinkProgram(program)
        val status = IntArray(1)
        GLES20.glGetProgramiv(program, GLES20.GL_LINK_STATUS, status, 0)
        GLES20.glDeleteShader(vertex)
        GLES20.glDeleteShader(fragment)
        if (status[0] == 0) {
            GLES20.glDeleteProgram(program)
            return null
        }
        return program
    }

    private const val CONTEXT_PRIORITY_LEVEL_IMG = 0x3100
    private const val CONTEXT_PRIORITY_HIGH_IMG = 0x3101
}

/** [FrameGlApi] 的真实实现：转调当前线程的 GLES20 上下文；无状态，可在各 GL 线程间共用。 */
internal object FrameGlEs2 : FrameGlApi {
    override fun attribLocation(program: Int, name: String): Int = GLES20.glGetAttribLocation(program, name)
    override fun uniformLocation(program: Int, name: String): Int = GLES20.glGetUniformLocation(program, name)
    override fun enableAttribute(location: Int) = GLES20.glEnableVertexAttribArray(location)
    override fun attributePointer(location: Int, size: Int, stride: Int, data: FloatBuffer) =
        GLES20.glVertexAttribPointer(location, size, GLES20.GL_FLOAT, false, stride, data)
}

// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.visual

import android.opengl.GLES30
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.interpolation.FrameGl

/**
 * Phase 1 GPU-only Auto HDR presentation pass (SDR BT.709 -> 10-bit `BT2020_PQ` primary /
 * `BT2020_HLG` fallback).
 *
 * Architecture:
 * 1. `LOCAL_ANALYSIS_FRAG` (160x90 RGBA16F with RGBA8 fallback, ~0.15 ms): captures regional SDR
 *    luma, bright coverage (detecting large anime flat-white regions / bright UI), high-contrast
 *    edge density (detecting crisp burned-in white subtitles), and local saturation.
 * 2. `LOCAL_BLUR_EMA_FRAG` (160x90 ping-pong RGBA16F/RGBA8, ~0.15 ms): 9-tap spatial blur +
 *    motion-gated temporal EMA smoothing (zero CPU readback, zero synchronous GPU stalls,
 *    instant reset hard-short-circuit avoiding uninitialized FP16 `NaN` propagation).
 * 3. `PQ10_PRESENT_FRAG` (primary) / `HLG10_PRESENT_FRAG` (fallback) (full-res single pass to
 *    FBO 0 `RGBA_1010102`, ~0.8-1.2 ms):
 *    - Exact Gamma 2.2 -> BT.709 -> BT.2020 display-linear conversion in `highp` with pure-black-safe
 *      `pow` and gentle OLED shadow grounding.
 *    - `250.0 nits` PQ diffuse-white anchor (4x diffuse-to-mastering headroom aligned with the
 *      `1000 nits` SMPTE ST 2086 / CTA-861.3 static metadata on `FrameQcomEgl`, keeping SDR
 *      midtones bright on `hdrSdrRatio == 1.0` panels while letting flagship OLEDs expand true
 *      specular highlights smoothly with C1-continuous `2400 -> 3600 nits` soft rolloff).
 *    - Combined luminance + peak-channel emitter drive (`peakDrive`) with local specular isolation
 *      (`peakDrive - localMean`) so fire, neon, specular water, lamps, and anime glows pop.
 *    - Smooth YCbCr skin-tone protection + achromatic-only flat-white & bottom-subtitle suppression.
 *    - Gamut-safe highlight P3/BT.2020 color volume expansion (non-negative BT.2020 cone limit) +
 *      C1-continuous peak rolloff + black-safe 10-bit triangular Interleaved Gradient Noise dithering
 *      into `out highp vec4 fragColor`.
 *
 * Must be created, invoked, and released exclusively on its owning EGL 3.0 thread.
 */
internal class VisualHdrGlPass(
    private val log: (String, String) -> Unit = { _, _ -> }
) {
    private class Target(val tex: Int, val fbo: Int, val halfFloat: Boolean)

    private var initialized = false
    private var healthy = false
    private var activeTransfer: VisualHdrTransfer = VisualHdrTransfer.PQ10
    private var progAnalysis = 0
    private var progBlurEma = 0
    private var progPresentPq = 0
    private var progPresentHlg = 0

    // Uniforms: analysis
    private var uAnaSrc = -1
    private var uAnaSrcPt = -1

    // Uniforms: blur + temporal EMA
    private var uBlurCurr = -1
    private var uBlurPrev = -1
    private var uBlurPt = -1
    private var uBlurReset = -1

    // Uniforms: full-res PQ10 present
    private var uPqSrc = -1
    private var uPqLocal = -1
    private var uPqBoost = -1
    private var uPqOutSize = -1
    private var uPqFramePhase = -1

    // Uniforms: full-res HLG10 fallback present
    private var uHlgSrc = -1
    private var uHlgLocal = -1
    private var uHlgBoost = -1
    private var uHlgDiffuseWhite = -1
    private var uHlgOutSize = -1
    private var uHlgFramePhase = -1

    private var analysisTarget: Target? = null
    private val emaTargets = arrayOfNulls<Target>(2)
    private var emaIndex = 0
    private var hasTemporalHistory = false
    private var prevPtsNs = Long.MIN_VALUE
    private var frameCounter = 0

    val isReady: Boolean get() = initialized && healthy
    val transfer: VisualHdrTransfer get() = activeTransfer

    fun prepare(
        supportsHalfFloatFbo: Boolean,
        preferredTransfer: VisualHdrTransfer = VisualHdrTransfer.PQ10
    ): Boolean {
        if (initialized) return healthy
        initialized = true
        activeTransfer = preferredTransfer

        progAnalysis = FrameGl.program(VisualSrShaders.FULLSCREEN_VERT, LOCAL_ANALYSIS_FRAG) ?: 0
        progBlurEma = FrameGl.program(VisualSrShaders.FULLSCREEN_VERT, LOCAL_BLUR_EMA_FRAG) ?: 0
        if (progAnalysis == 0 || progBlurEma == 0) {
            log("hdr.init.failed", "compile ana=$progAnalysis blur=$progBlurEma")
            release()
            return false
        }

        if (!ensurePresentProgram(preferredTransfer)) {
            log("hdr.init.failed", "compile present=${preferredTransfer.wireLabel}")
            release()
            return false
        }

        uAnaSrc = GLES30.glGetUniformLocation(progAnalysis, "u_src")
        uAnaSrcPt = GLES30.glGetUniformLocation(progAnalysis, "u_src_pt")

        uBlurCurr = GLES30.glGetUniformLocation(progBlurEma, "u_curr")
        uBlurPrev = GLES30.glGetUniformLocation(progBlurEma, "u_prev")
        uBlurPt = GLES30.glGetUniformLocation(progBlurEma, "u_pt")
        uBlurReset = GLES30.glGetUniformLocation(progBlurEma, "u_reset")

        if (!allocateLowResTargets(supportsHalfFloatFbo)) {
            log("hdr.init.failed", "fbo")
            release()
            return false
        }

        healthy = true
        val actualFp16 = analysisTarget?.halfFloat == true
        log("hdr.pass.ready", "transfer=${preferredTransfer.wireLabel} grid=${GRID_W}x${GRID_H} fp16=$actualFp16")
        return true
    }

    private fun allocateLowResTargets(preferHalfFloat: Boolean): Boolean {
        if (preferHalfFloat) {
            if (tryAllocateTargetSet(halfFloat = true)) return true
            log("hdr.fbo.fp16_fallback", "grid=${GRID_W}x${GRID_H}")
            clearLowResTargets()
        }
        return tryAllocateTargetSet(halfFloat = false)
    }

    private fun tryAllocateTargetSet(halfFloat: Boolean): Boolean {
        val ana = createLowResTarget(halfFloat) ?: return false
        val ema0 = createLowResTarget(halfFloat)
        val ema1 = if (ema0 != null) createLowResTarget(halfFloat) else null
        if (ema0 == null || ema1 == null) {
            deleteTarget(ana)
            deleteTarget(ema0)
            deleteTarget(ema1)
            return false
        }
        analysisTarget = ana
        emaTargets[0] = ema0
        emaTargets[1] = ema1
        return true
    }

    private fun clearLowResTargets() {
        deleteTarget(analysisTarget); analysisTarget = null
        for (i in emaTargets.indices) {
            deleteTarget(emaTargets[i])
            emaTargets[i] = null
        }
    }

    private fun ensurePresentProgram(transfer: VisualHdrTransfer): Boolean {
        return when (transfer) {
            VisualHdrTransfer.PQ10 -> {
                if (progPresentPq != 0) return true
                val prog = FrameGl.program(VisualSrShaders.FULLSCREEN_VERT, PQ10_PRESENT_FRAG) ?: return false
                progPresentPq = prog
                uPqSrc = GLES30.glGetUniformLocation(prog, "u_src")
                uPqLocal = GLES30.glGetUniformLocation(prog, "u_local")
                uPqBoost = GLES30.glGetUniformLocation(prog, "u_boost")
                uPqOutSize = GLES30.glGetUniformLocation(prog, "u_out_size")
                uPqFramePhase = GLES30.glGetUniformLocation(prog, "u_frame_phase")
                true
            }
            VisualHdrTransfer.HLG10 -> {
                if (progPresentHlg != 0) return true
                val prog = FrameGl.program(VisualSrShaders.FULLSCREEN_VERT, HLG10_PRESENT_FRAG) ?: return false
                progPresentHlg = prog
                uHlgSrc = GLES30.glGetUniformLocation(prog, "u_src")
                uHlgLocal = GLES30.glGetUniformLocation(prog, "u_local")
                uHlgBoost = GLES30.glGetUniformLocation(prog, "u_boost")
                uHlgDiffuseWhite = GLES30.glGetUniformLocation(prog, "u_diffuse_white")
                uHlgOutSize = GLES30.glGetUniformLocation(prog, "u_out_size")
                uHlgFramePhase = GLES30.glGetUniformLocation(prog, "u_frame_phase")
                true
            }
        }
    }

    fun resetTemporalHistory() {
        hasTemporalHistory = false
        prevPtsNs = Long.MIN_VALUE
    }

    /**
     * Renders [finalSdrTex] directly into FBO `0` (10-bit `BT2020_PQ` or `BT2020_HLG`), using
     * [analysisSourceTex] (the low-res 2D SDR frame) for cheap 160x90 local highlight, specular
     * contrast, flat-white, and subtitle analysis.
     *
     * When [freezeTemporal] is `true` (used by paused window redraws), reuses the latest EMA map
     * without advancing `emaIndex`, `hasTemporalHistory`, `prevPtsNs`, or dithering phase; if no
     * history exists yet (e.g. immediately after a colorspace switch reset), computes a one-shot
     * spatial analysis with `u_reset = 1.0` without mutating temporal tracking state.
     *
     * Caller must hold the pipeline VAO and clean GL state (`beginGlState()`).
     */
    fun renderToHdr10Screen(
        finalSdrTex: Int,
        analysisSourceTex: Int,
        analysisSrcWidth: Int,
        analysisSrcHeight: Int,
        ptsNs: Long,
        outWidth: Int,
        outHeight: Int,
        boost: Float,
        transfer: VisualHdrTransfer = activeTransfer,
        hlgDiffuseWhite: Float = FALLBACK_HLG_DIFFUSE_WHITE,
        freezeTemporal: Boolean = false
    ): Boolean {
        if (!isReady || outWidth <= 0 || outHeight <= 0) return false
        if (!ensurePresentProgram(transfer)) return false
        activeTransfer = transfer
        val ana = analysisTarget ?: return false
        val emaNext = emaTargets[emaIndex] ?: return false
        val emaPrev = emaTargets[1 - emaIndex] ?: return false

        val localStatTex: Int
        if (freezeTemporal && hasTemporalHistory) {
            localStatTex = emaPrev.tex
        } else {
            val reset = freezeTemporal ||
                VisualHdrPolicy.shouldResetTemporalState(hasTemporalHistory, prevPtsNs, ptsNs)

            // Pass 1: 160x90 local luminance, bright-area coverage, high-contrast edge density, and saturation
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, ana.fbo)
            GLES30.glViewport(0, 0, GRID_W, GRID_H)
            GLES30.glUseProgram(progAnalysis)
            bind2d(0, analysisSourceTex, uAnaSrc)
            GLES30.glUniform2f(
                uAnaSrcPt,
                1f / analysisSrcWidth.coerceAtLeast(1).toFloat(),
                1f / analysisSrcHeight.coerceAtLeast(1).toFloat()
            )
            GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, 3)

            // Pass 2: 9-tap spatial neighborhood blur + motion-gated temporal EMA (prevents pumping)
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, emaNext.fbo)
            GLES30.glViewport(0, 0, GRID_W, GRID_H)
            GLES30.glUseProgram(progBlurEma)
            bind2d(0, ana.tex, uBlurCurr)
            bind2d(1, emaPrev.tex, uBlurPrev)
            GLES30.glUniform2f(uBlurPt, 1f / GRID_W.toFloat(), 1f / GRID_H.toFloat())
            GLES30.glUniform1f(uBlurReset, if (reset) 1f else 0f)
            GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, 3)
            localStatTex = emaNext.tex
        }

        // Pass 3: Full-resolution zero-copy 10-bit PQ or HLG present to FBO 0
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        GLES30.glViewport(0, 0, outWidth, outHeight)
        val clampedBoost = if (boost.isFinite()) boost.coerceIn(0f, 1.35f) else 0f
        val clampedHlgWhite = if (hlgDiffuseWhite.isFinite()) {
            hlgDiffuseWhite.coerceIn(0.24f, 0.56f)
        } else {
            FALLBACK_HLG_DIFFUSE_WHITE
        }
        val phase = ((if (freezeTemporal) frameCounter else frameCounter++) and 63).toFloat()
        if (transfer == VisualHdrTransfer.PQ10) {
            GLES30.glUseProgram(progPresentPq)
            bind2d(0, finalSdrTex, uPqSrc)
            bind2d(1, localStatTex, uPqLocal)
            GLES30.glUniform1f(uPqBoost, clampedBoost)
            GLES30.glUniform2f(uPqOutSize, outWidth.toFloat(), outHeight.toFloat())
            GLES30.glUniform1f(uPqFramePhase, phase)
        } else {
            GLES30.glUseProgram(progPresentHlg)
            bind2d(0, finalSdrTex, uHlgSrc)
            bind2d(1, localStatTex, uHlgLocal)
            GLES30.glUniform1f(uHlgBoost, clampedBoost)
            GLES30.glUniform1f(uHlgDiffuseWhite, clampedHlgWhite)
            GLES30.glUniform2f(uHlgOutSize, outWidth.toFloat(), outHeight.toFloat())
            GLES30.glUniform1f(uHlgFramePhase, phase)
        }
        GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, 3)

        if (!freezeTemporal) {
            hasTemporalHistory = true
            prevPtsNs = ptsNs
            emaIndex = 1 - emaIndex
        }
        return true
    }

    fun release() {
        healthy = false
        initialized = false
        resetTemporalHistory()
        clearLowResTargets()
        deleteProgram(progAnalysis); progAnalysis = 0
        deleteProgram(progBlurEma); progBlurEma = 0
        deleteProgram(progPresentPq); progPresentPq = 0
        deleteProgram(progPresentHlg); progPresentHlg = 0
    }

    private fun drainGlErrors() {
        var guard = 0
        while (GLES30.glGetError() != GLES30.GL_NO_ERROR && guard++ < 8) {
            // Clear pre-existing GL error state before probing texture allocation.
        }
    }

    private fun createLowResTarget(halfFloat: Boolean): Target? {
        drainGlErrors()
        val texArr = IntArray(1)
        val fboArr = IntArray(1)
        GLES30.glGenTextures(1, texArr, 0)
        GLES30.glGenFramebuffers(1, fboArr, 0)
        val tex = texArr[0]
        val fbo = fboArr[0]
        if (tex == 0 || fbo == 0) {
            if (tex != 0) GLES30.glDeleteTextures(1, texArr, 0)
            if (fbo != 0) GLES30.glDeleteFramebuffers(1, fboArr, 0)
            return null
        }
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, tex)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
        if (halfFloat) {
            GLES30.glTexImage2D(GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RGBA16F, GRID_W, GRID_H, 0, GLES30.GL_RGBA, GLES30.GL_HALF_FLOAT, null)
        } else {
            GLES30.glTexImage2D(GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RGBA8, GRID_W, GRID_H, 0, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, null)
        }
        val allocErr = GLES30.glGetError()
        if (allocErr != GLES30.GL_NO_ERROR) {
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)
            GLES30.glDeleteFramebuffers(1, fboArr, 0)
            GLES30.glDeleteTextures(1, texArr, 0)
            log("hdr.tex.alloc_err", "fp16=$halfFloat err=0x${allocErr.toString(16)}")
            return null
        }
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, fbo)
        GLES30.glFramebufferTexture2D(GLES30.GL_FRAMEBUFFER, GLES30.GL_COLOR_ATTACHMENT0, GLES30.GL_TEXTURE_2D, tex, 0)
        val status = GLES30.glCheckFramebufferStatus(GLES30.GL_FRAMEBUFFER)
        if (status != GLES30.GL_FRAMEBUFFER_COMPLETE) {
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)
            GLES30.glDeleteFramebuffers(1, fboArr, 0)
            GLES30.glDeleteTextures(1, texArr, 0)
            log("hdr.fbo.incomplete", "fp16=$halfFloat status=0x${status.toString(16)}")
            return null
        }
        // Clear newly allocated VRAM immediately so FP16 history targets never contain garbage NaN/Inf.
        GLES30.glDisable(GLES30.GL_SCISSOR_TEST)
        GLES30.glColorMask(true, true, true, true)
        GLES30.glViewport(0, 0, GRID_W, GRID_H)
        GLES30.glClearColor(0f, 0f, 0f, 0f)
        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)
        return Target(tex, fbo, halfFloat)
    }

    private fun deleteTarget(target: Target?) {
        target ?: return
        try { GLES30.glDeleteFramebuffers(1, intArrayOf(target.fbo), 0) } catch (_: Throwable) {}
        try { GLES30.glDeleteTextures(1, intArrayOf(target.tex), 0) } catch (_: Throwable) {}
    }

    private fun deleteProgram(prog: Int) {
        if (prog != 0) try { GLES30.glDeleteProgram(prog) } catch (_: Throwable) {}
    }

    private fun bind2d(unit: Int, tex: Int, uniformLoc: Int) {
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0 + unit)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, tex)
        if (uniformLoc >= 0) GLES30.glUniform1i(uniformLoc, unit)
    }

    internal companion object {
        const val GRID_W = 160
        const val GRID_H = 90
        const val BT2408_HLG_DIFFUSE_WHITE = 0.26496f
        const val FALLBACK_HLG_DIFFUSE_WHITE = 0.48f

        /**
         * Pass 1 (160x90): samples a 5-tap area around each cell to compute:
         * - R: mean SDR luma
         * - G: bright coverage (fraction of pixels > 0.76, identifies flat anime white / bright sky)
         * - B: local high-contrast edge density (identifies crisp hard subtitles / dark-outlined text)
         * - A: local HSV saturation (vivid lights have chroma; white UI/text is near achromatic)
         */
        internal const val LOCAL_ANALYSIS_FRAG = """#version 300 es
precision mediump float;
in highp vec2 v_uv;
out highp vec4 fragColor;
uniform sampler2D u_src;
uniform highp vec2 u_src_pt;
const vec3 LUMA709 = vec3(0.2126, 0.7152, 0.0722);
void main() {
    highp vec2 d = u_src_pt * 2.5;
    vec3 c0 = clamp(texture(u_src, v_uv + vec2(-d.x, -d.y)).rgb, 0.0, 1.0);
    vec3 c1 = clamp(texture(u_src, v_uv + vec2( d.x, -d.y)).rgb, 0.0, 1.0);
    vec3 c2 = clamp(texture(u_src, v_uv + vec2(-d.x,  d.y)).rgb, 0.0, 1.0);
    vec3 c3 = clamp(texture(u_src, v_uv + vec2( d.x,  d.y)).rgb, 0.0, 1.0);
    vec3 cc = clamp(texture(u_src, v_uv).rgb, 0.0, 1.0);
    float y0 = dot(c0, LUMA709);
    float y1 = dot(c1, LUMA709);
    float y2 = dot(c2, LUMA709);
    float y3 = dot(c3, LUMA709);
    float yc = dot(cc, LUMA709);
    float yMean = (y0 + y1 + y2 + y3 + yc) * 0.2;
    float yMax = max(max(max(y0, y1), max(y2, y3)), yc);
    float yMin = min(min(min(y0, y1), min(y2, y3)), yc);
    float brightCov = (smoothstep(0.76, 0.92, y0) + smoothstep(0.76, 0.92, y1) +
        smoothstep(0.76, 0.92, y2) + smoothstep(0.76, 0.92, y3) + smoothstep(0.76, 0.92, yc)) * 0.2;
    float edgeContrast = clamp((yMax - yMin) * 1.6, 0.0, 1.0);
    vec3 cAvg = (c0 + c1 + c2 + c3 + cc) * 0.2;
    float cMax = max(cAvg.r, max(cAvg.g, cAvg.b));
    float cMin = min(cAvg.r, min(cAvg.g, cAvg.b));
    float sat = clamp((cMax - cMin) / max(cMax, 1e-4), 0.0, 1.0);
    fragColor = vec4(yMean, brightCov, edgeContrast, sat);
}
"""

        /**
         * Pass 2 (160x90): wide 9-tap blur of bright coverage / mean luma (detects large flat-white
         * regions vs small point highlights) combined with motion-gated temporal EMA smoothing.
         * Hard-short-circuits before reading `u_prev` on reset so uninitialized FP16 NaN/Inf can
         * never poison the ping-pong EMA buffer.
         */
        internal const val LOCAL_BLUR_EMA_FRAG = """#version 300 es
precision mediump float;
in highp vec2 v_uv;
out highp vec4 fragColor;
uniform sampler2D u_curr;
uniform sampler2D u_prev;
uniform highp vec2 u_pt;
uniform float u_reset;
void main() {
    vec4 center = texture(u_curr, v_uv);
    highp vec2 o1 = u_pt * 3.0;
    highp vec2 o2 = u_pt * 6.0;
    vec4 sum = center * 0.20;
    sum += texture(u_curr, v_uv + vec2(-o1.x, -o1.y)) * 0.10;
    sum += texture(u_curr, v_uv + vec2( o1.x, -o1.y)) * 0.10;
    sum += texture(u_curr, v_uv + vec2(-o1.x,  o1.y)) * 0.10;
    sum += texture(u_curr, v_uv + vec2( o1.x,  o1.y)) * 0.10;
    sum += texture(u_curr, v_uv + vec2(-o2.x,  0.0))  * 0.10;
    sum += texture(u_curr, v_uv + vec2( o2.x,  0.0))  * 0.10;
    sum += texture(u_curr, v_uv + vec2( 0.0,  -o2.y)) * 0.10;
    sum += texture(u_curr, v_uv + vec2( 0.0,   o2.y)) * 0.10;
    vec4 currStat = clamp(vec4(sum.r, sum.g, max(center.b, sum.b * 0.7), center.a), 0.0, 1.0);
    if (u_reset > 0.5) {
        fragColor = currStat;
        return;
    }
    vec4 prevRaw = texture(u_prev, v_uv);
    if (any(isnan(prevRaw)) || any(isinf(prevRaw))) {
        fragColor = currStat;
        return;
    }
    vec4 prevStat = clamp(prevRaw, 0.0, 1.0);
    float diff = abs(currStat.r - prevStat.r) + 0.5 * abs(currStat.g - prevStat.g);
    float alpha = mix(0.14, 1.0, smoothstep(0.03, 0.14, diff));
    fragColor = mix(prevStat, currStat, alpha);
}
"""

        /**
         * Shared high-precision helpers stored once in DEX and composed at runtime into both
         * [PQ10_PRESENT_FRAG] and [HLG10_PRESENT_FRAG] to prevent formula drift and DEX duplication.
         */
        private const val COMMON_PRESENT_HELPERS = """
const highp mat3 BT709_TO_BT2020 = mat3(
    0.6274040, 0.0690970, 0.0163916,
    0.3292820, 0.9195400, 0.0880132,
    0.0433136, 0.0113612, 0.8955950
);
const highp vec3 LUMA709 = vec3(0.2126, 0.7152, 0.0722);
const highp vec3 LUMA2020 = vec3(0.2627, 0.6780, 0.0593);
highp vec3 safePow3(highp vec3 x, highp float p, highp float eps) {
    return mix(vec3(0.0), pow(max(x, vec3(eps)), vec3(p)), greaterThan(x, vec3(0.0)));
}
float computeSkinMask(vec3 sdr, float y) {
    float cb = -0.1146 * sdr.r - 0.3854 * sdr.g + 0.5000 * sdr.b;
    float cr =  0.5000 * sdr.r - 0.4542 * sdr.g - 0.0458 * sdr.b;
    float mCr = smoothstep(0.02, 0.06, cr) * (1.0 - smoothstep(0.18, 0.28, cr));
    float mCb = smoothstep(-0.19, -0.12, cb) * (1.0 - smoothstep(-0.02, 0.02, cb));
    float mY  = smoothstep(0.15, 0.28, y) * (1.0 - smoothstep(0.78, 0.90, y));
    return clamp(mCr * mCb * mY, 0.0, 1.0);
}
highp float ign(highp vec2 p) {
    highp vec3 magic = vec3(0.06711056, 0.00583715, 52.9829189);
    return fract(magic.z * fract(dot(p, magic.xy)));
}
highp vec3 applySafeChromaLift(highp vec3 rgb, highp float yExp, highp float desiredLift) {
    highp float minCh = min(rgb.r, min(rgb.g, rgb.b));
    highp float maxSafeLift = (yExp > minCh + 1e-6) ? (yExp / (yExp - minCh)) : desiredLift;
    return max(mix(vec3(yExp), rgb, min(desiredLift, maxSafeLift)), vec3(0.0));
}
"""

        private const val COMMON_PRESENT_MAIN_PROLOGUE = """
void main() {
    highp vec3 sdr = clamp(texture(u_src, v_uv).rgb, 0.0, 1.0);
    vec4 localStat = clamp(texture(u_local, v_uv), 0.0, 1.0);
    highp float sdrLuma = dot(sdr, LUMA709);
    highp float maxC = max(sdr.r, max(sdr.g, sdr.b));
    highp float minC = min(sdr.r, min(sdr.g, sdr.b));
    float sat = clamp((maxC - minC) / max(maxC, 1e-4), 0.0, 1.0);
    float skin = computeSkinMask(sdr, sdrLuma);
    highp vec3 lin709 = safePow3(sdr, 2.2, 1e-6);
    highp vec3 lin2020 = max(BT709_TO_BT2020 * lin709, vec3(0.0));
    highp float shadowGround = 0.95 + 0.05 * smoothstep(0.01, 0.16, sdrLuma);
    float peakDrive = mix(sdrLuma, maxC, 0.60 * (1.0 - 0.90 * skin));
    float t = clamp((peakDrive - 0.42) / 0.58, 0.0, 1.0);
    float shoulder = t * t * (1.95 - 0.95 * t);
    float localDiff = clamp(peakDrive - localStat.r, 0.0, 0.8);
    float achromatic = 1.0 - smoothstep(0.10, 0.34, sat);
    float specularPop = 1.0 + 1.45 * smoothstep(0.06, 0.42, localDiff) *
        (1.0 - 0.55 * achromatic * smoothstep(0.38, 0.78, localStat.g));
    float flatWhiteGuard = 1.0 - 0.82 * achromatic * smoothstep(0.48, 0.88, localStat.g);
    float aplGuard = 1.0 - 0.44 * achromatic * smoothstep(0.65, 0.92, localStat.r);
    float inBottomBand = 1.0 - smoothstep(0.18, 0.25, v_uv.y);
    float localAchromatic = 1.0 - smoothstep(0.10, 0.30, localStat.a);
    float crispText = smoothstep(0.45, 0.85, localStat.b);
    float subtitleGuard = 1.0 - 0.95 * (inBottomBand * min(achromatic, localAchromatic) * crispText);
    float localGuard = clamp(flatWhiteGuard * aplGuard * subtitleGuard * (1.0 - 0.86 * skin), 0.03, 1.0);
    float satWeight = smoothstep(0.12, 0.55, sat) * (1.0 - 0.92 * skin);
"""

        private const val COMMON_PRESENT_MAIN_EPILOGUE = """
    highp float nonBlack = smoothstep(0.0, 0.004, maxC);
    highp vec2 px = v_uv * u_out_size + vec2(u_frame_phase * 5.588238, u_frame_phase * 3.141592);
    highp float dither = ((ign(px) - ign(px + vec2(17.0, 31.0))) / 1023.0) * nonBlack;
    fragColor = vec4(clamp(encoded + vec3(dither), 0.0, 1.0), 1.0);
}
"""

        private const val PQ10_PRESENT_HEADER = """#version 300 es
precision mediump float;
in highp vec2 v_uv;
out highp vec4 fragColor;
uniform sampler2D u_src;
uniform sampler2D u_local;
uniform highp float u_boost;
uniform highp vec2 u_out_size;
uniform highp float u_frame_phase;
"""

        /**
         * PQ reference diffuse white = 250.0 nits (4x diffuse-to-mastering headroom aligned with
         * 1000 nits SMPTE ST 2086 / CTA-861.3 static metadata on `FrameQcomEgl`), paired with
         * IEEE-754 FP32 SMPTE ST 2084 OETF and pure-black-safe `pow`.
         */
        private const val PQ10_PRESENT_ENCODE = """
const highp float PQ_DIFFUSE_WHITE_NITS = 250.0;
highp vec3 encodePq(highp vec3 nits) {
    highp vec3 L = clamp(nits * 0.0001, 0.0, 1.0);
    const highp float m1 = 0.1593017578125;
    const highp float m2 = 78.84375;
    const highp float c1 = 0.8359375;
    const highp float c2 = 18.8515625;
    const highp float c3 = 18.6875;
    highp vec3 Lm = safePow3(L, m1, 1e-12);
    highp vec3 pq = safePow3(clamp((vec3(c1) + c2 * Lm) / (vec3(1.0) + c3 * Lm), 0.0, 1.0), m2, 1e-12);
    return mix(vec3(0.0), pq, greaterThan(L, vec3(0.0)));
}
"""

        private const val PQ10_PRESENT_BODY = """
    highp vec3 baseNits = lin2020 * (PQ_DIFFUSE_WHITE_NITS * shadowGround);
    highp float extraGain = 3.20 * u_boost * shoulder * specularPop * localGuard;
    highp vec3 expanded = baseNits * (1.0 + extraGain);
    highp float chromaLift = 1.0 + (0.14 + 0.30 * shoulder) * satWeight *
        clamp(u_boost, 0.0, 1.35) * (0.45 + 0.55 * localGuard);
    expanded = applySafeChromaLift(expanded, dot(expanded, LUMA2020), chromaLift);
    highp float maxNits = max(expanded.r, max(expanded.g, expanded.b));
    if (maxNits > 2400.0) {
        highp float rolled = 2400.0 + 1200.0 * tanh((maxNits - 2400.0) / 1200.0);
        expanded *= (rolled / maxNits);
    }
    highp vec3 encoded = encodePq(expanded);
"""

        private const val HLG10_PRESENT_HEADER = """#version 300 es
precision mediump float;
in highp vec2 v_uv;
out highp vec4 fragColor;
uniform sampler2D u_src;
uniform sampler2D u_local;
uniform highp float u_boost;
uniform highp float u_diffuse_white;
uniform highp vec2 u_out_size;
uniform highp float u_frame_phase;
"""

        private const val HLG10_PRESENT_ENCODE = """
const highp float HLG_INV_OOTF_EXP = -0.1666667;
highp vec3 encodeHlg(highp vec3 e) {
    highp vec3 ec = clamp(e, 0.0, 1.0);
    const highp float a = 0.17883277;
    const highp float b = 0.28466892;
    const highp float c = 0.55991073;
    highp vec3 low = sqrt(max(3.0 * ec, vec3(0.0)));
    highp vec3 high = a * log(max(12.0 * ec - b, vec3(1e-6))) + c;
    return mix(low, high, step(vec3(1.0 / 12.0), ec));
}
"""

        private const val HLG10_PRESENT_BODY = """
    highp float yLin = max(dot(lin2020, LUMA2020), 1e-6);
    highp float invOotf = pow(yLin, HLG_INV_OOTF_EXP);
    highp vec3 sceneBase = lin2020 * (u_diffuse_white * shadowGround * invOotf);
    highp float headroomScale = max((1.0 / max(u_diffuse_white, 0.24)) - 1.0, 0.8);
    highp float extraGain = headroomScale * 1.05 * u_boost * shoulder * specularPop * localGuard;
    highp vec3 expanded = sceneBase * (1.0 + extraGain);
    highp float chromaLift = 1.0 + (0.14 + 0.30 * shoulder) * satWeight *
        clamp(u_boost, 0.0, 1.35) * (0.45 + 0.55 * localGuard);
    expanded = applySafeChromaLift(expanded, dot(expanded, LUMA2020), chromaLift);
    highp float maxScene = max(expanded.r, max(expanded.g, expanded.b));
    if (maxScene > 0.88) {
        highp float rolled = 0.88 + 0.12 * tanh((maxScene - 0.88) / 0.12);
        expanded *= (rolled / maxScene);
    }
    highp vec3 encoded = encodeHlg(expanded);
"""

        /**
         * Pass 3 (Primary — full-res single pass -> FBO 0 10-bit `BT2020_PQ` / SMPTE ST 2084).
         * Composed at runtime from deduplicated GLSL fragments to save ~3.7 KB in DEX.
         */
        internal val PQ10_PRESENT_FRAG: String by lazy {
            PQ10_PRESENT_HEADER +
                COMMON_PRESENT_HELPERS +
                PQ10_PRESENT_ENCODE +
                COMMON_PRESENT_MAIN_PROLOGUE +
                PQ10_PRESENT_BODY +
                COMMON_PRESENT_MAIN_EPILOGUE
        }

        /**
         * Pass 3 (Fallback for HLG-only devices — full-res single pass -> FBO 0 10-bit `BT2020_HLG`).
         * Shares the exact local specular / skin-safe / gamut-safe chroma logic with [PQ10_PRESENT_FRAG].
         */
        internal val HLG10_PRESENT_FRAG: String by lazy {
            HLG10_PRESENT_HEADER +
                COMMON_PRESENT_HELPERS +
                HLG10_PRESENT_ENCODE +
                COMMON_PRESENT_MAIN_PROLOGUE +
                HLG10_PRESENT_BODY +
                COMMON_PRESENT_MAIN_EPILOGUE
        }
    }
}

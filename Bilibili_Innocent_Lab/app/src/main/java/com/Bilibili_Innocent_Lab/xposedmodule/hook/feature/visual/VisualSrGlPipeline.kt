// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.visual

import android.opengl.GLES11Ext
import android.opengl.GLES30
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.interpolation.FrameGl

/**
 * Self-contained OpenGL ES 3.0 video super-resolution and `T1-Fast` temporal anti-flicker pipeline.
 *
 * Must be created, invoked, and released exclusively on a single owning EGL 3.0 thread
 * (either [VisualSrOnlyBridge] or [com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.interpolation.FrameQcomBridge]).
 *
 * All GL state changes (VAO, FBO, active texture unit, program) are restored before returning so
 * external renderers sharing the same EGL context (QCOM / RIFE AHB) are never disturbed.
 */
internal class VisualSrGlPipeline(
    private val config: VisualSrConfig,
    private val log: (String, String) -> Unit = { _, _ -> }
) {
    private class RenderTarget(
        val tex: Int,
        val fbo: Int,
        val width: Int,
        val height: Int,
        val halfFloat: Boolean
    )

    private var initialized = false
    private var healthy = false
    private var supportsHalfFloatFbo = false
    private var supportsOesEssl3 = false
    private var effectiveMode: VisualSrMode = config.mode
    private var vao = 0

    // Compiled shader programs
    private var progOesTo2d = 0
    private var progBlit = 0
    private var progFsrEasu = 0
    private var progFsrRcas = 0
    private var progT1Fast = 0
    private val progAnime4k = IntArray(5)
    private val progAnime4kRestore = IntArray(5)
    private var animeRestoreReady = false

    // Uniform locations (cached once after link)
    private var uOesSampler = -1
    private var uOesMatrix = -1
    private var uBlitSrc = -1
    private var uEasuSrc = -1
    private var uEasuSrcSize = -1
    private var uEasuSrcPt = -1
    private var uRcasEasu = -1
    private var uRcasEasuPt = -1
    private var uRcasSharpness = -1
    private var uT1Curr = -1
    private var uT1CurrPt = -1
    private var uT1Prev = -1
    private var uT1LrCurr = -1
    private var uT1LrPrev = -1
    private var uT1AlphaMax = -1
    private var uT1Gamma = -1
    private var uT1SigmaM = -1
    private val uA4kSrc = IntArray(5) { -1 }
    private val uA4kSrcPt = IntArray(5) { -1 }
    private val uA4kConv = IntArray(5) { -1 }
    private val uA4kConvSize = IntArray(5) { -1 }
    private val uA4kConvPt = IntArray(5) { -1 }
    private val uRestoreSrc = IntArray(5) { -1 }
    private val uRestoreSrcPt = IntArray(5) { -1 }
    private val uRestoreConv = IntArray(5) { -1 }
    private val uRestoreConvPt = IntArray(5) { -1 }
    private val uRestoreStats = IntArray(5) { -1 }

    // Ping-pong source LR targets (current & previous frame for T1-Fast motion gating)
    private var lrTargets = arrayOfNulls<RenderTarget>(2)
    private var lrIndex = 0
    // Ping-pong RGBA16F targets for Anime4K conv layers (only 2 allocated!)
    private var convTargets = arrayOfNulls<RenderTarget>(2)
    // Intermediate native-res RGBA8 target when chaining Anime4K Restore+Clamp into FSR1 EASU (1080p->1.5K/2K)
    private var restoreMidTarget: RenderTarget? = null
    // Intermediate HR target (between EASU->RCAS or SR->T1-Fast)
    private var srStageTarget: RenderTarget? = null
    // Ping-pong stabilized HR history targets for T1-Fast
    private var histTargets = arrayOfNulls<RenderTarget>(2)
    private var histIndex = 0

    // Temporal history validity tracking
    private var hasHistory = false
    private var prevPtsNs = Long.MIN_VALUE
    private var prevSrcW = 0
    private var prevSrcH = 0
    private var prevOutW = 0
    private var prevOutH = 0

    val isReady: Boolean get() = initialized && healthy
    val activeMode: VisualSrMode get() = effectiveMode

    fun prepare(): Boolean {
        if (initialized) return healthy
        initialized = true
        val extensions = runCatching { GLES30.glGetString(GLES30.GL_EXTENSIONS).orEmpty() }.getOrDefault("")
        supportsOesEssl3 = extensions.contains("GL_OES_EGL_image_external_essl3")
        supportsHalfFloatFbo = extensions.contains("GL_EXT_color_buffer_half_float") ||
            extensions.contains("GL_EXT_color_buffer_float")

        val vaoArr = IntArray(1)
        GLES30.glGenVertexArrays(1, vaoArr, 0)
        vao = vaoArr[0]
        if (vao == 0) {
            log("sr.init.failed", "vao")
            return false
        }

        progBlit = FrameGl.program(VisualSrShaders.FULLSCREEN_VERT, VisualSrShaders.BLIT_2D_FRAG) ?: run {
            log("sr.init.failed", "blit")
            release()
            return false
        }
        uBlitSrc = GLES30.glGetUniformLocation(progBlit, "u_src")

        if (supportsOesEssl3) {
            progOesTo2d = FrameGl.program(VisualSrShaders.FULLSCREEN_VERT, VisualSrShaders.OES_TO_2D_FRAG) ?: 0
            if (progOesTo2d != 0) {
                uOesSampler = GLES30.glGetUniformLocation(progOesTo2d, "u_oes")
                uOesMatrix = GLES30.glGetUniformLocation(progOesTo2d, "u_tex_matrix")
            }
        }

        effectiveMode = if (config.mode == VisualSrMode.ANIME && supportsHalfFloatFbo) {
            if (compileAnime4k()) VisualSrMode.ANIME else VisualSrMode.LIVE
        } else {
            if (config.mode == VisualSrMode.ANIME && !supportsHalfFloatFbo) {
                log("sr.fallback.fsr1", "no_half_float_fbo")
            }
            VisualSrMode.LIVE
        }

        if (effectiveMode == VisualSrMode.ANIME && config.enhance1080p) {
            animeRestoreReady = compileAnime4kRestore() && compileFsrEasu()
            if (!animeRestoreReady) {
                log("sr.restore.disabled", "compile_failed")
            }
        }

        if (effectiveMode == VisualSrMode.LIVE && !compileFsr1()) {
            log("sr.init.failed", "fsr1")
            release()
            return false
        }

        if (config.antiFlicker.enabled) {
            progT1Fast = FrameGl.program(VisualSrShaders.FULLSCREEN_VERT, VisualSrShaders.T1_FAST_ANTI_FLICKER_FRAG) ?: 0
            if (progT1Fast != 0) {
                uT1Curr = GLES30.glGetUniformLocation(progT1Fast, "u_curr")
                uT1CurrPt = GLES30.glGetUniformLocation(progT1Fast, "u_curr_pt")
                uT1Prev = GLES30.glGetUniformLocation(progT1Fast, "u_prev")
                uT1LrCurr = GLES30.glGetUniformLocation(progT1Fast, "u_lr_curr")
                uT1LrPrev = GLES30.glGetUniformLocation(progT1Fast, "u_lr_prev")
                uT1AlphaMax = GLES30.glGetUniformLocation(progT1Fast, "u_alpha_max")
                uT1Gamma = GLES30.glGetUniformLocation(progT1Fast, "u_gamma")
                uT1SigmaM = GLES30.glGetUniformLocation(progT1Fast, "u_sigma_m")
            } else {
                log("sr.t1.disabled", "compile_failed")
            }
        }

        healthy = true
        log("sr.ready", "mode=${effectiveMode.wireValue} enhance1080p=${config.enhance1080p} restore=$animeRestoreReady antiFlicker=${config.antiFlicker.wireValue} rcas=${config.rcasEnabled} oes3=$supportsOesEssl3")
        return true
    }

    /**
     * Binds the current low-res 2D FBO (`srcW x srcH`) so an upstream renderer that respects
     * the currently bound FBO (e.g. RIFE AHB `mgm_android_draw`) can render directly into GPU texture memory.
     * Follow with [renderCurrentLrToScreen].
     */
    fun bindExternalInputFbo(srcWidth: Int, srcHeight: Int): Boolean {
        if (!isReady) return false
        val target = ensureLrTarget(lrIndex, srcWidth, srcHeight) ?: return false
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, target.fbo)
        GLES30.glViewport(0, 0, srcWidth, srcHeight)
        return true
    }

    /**
     * Copies the bottom-left `srcWidth x srcHeight` region of default framebuffer `0` into the
     * current low-res 2D texture on-GPU (zero CPU copy). Used when chaining after an upstream
     * renderer that explicitly binds `FBO 0` internally (such as QCOM `GlesMotionWarp.draw`),
     * before [renderCurrentLrToScreen] overwrites the full `FBO 0` window extent.
     */
    fun captureDefaultFramebufferToLr(srcWidth: Int, srcHeight: Int): Boolean {
        if (!isReady) return false
        val target = ensureLrTarget(lrIndex, srcWidth, srcHeight) ?: return false
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, target.tex)
        GLES30.glCopyTexSubImage2D(GLES30.GL_TEXTURE_2D, 0, 0, 0, 0, 0, srcWidth, srcHeight)
        return true
    }

    /**
     * Captures a decoder `samplerExternalOES` texture (with SurfaceTexture transform matrix)
     * into the current LR 2D FBO and renders upscaled (+ anti-flickered) output to screen FBO `0`.
     */
    fun renderOesToScreen(
        oesTex: Int,
        texMatrix: FloatArray,
        srcWidth: Int,
        srcHeight: Int,
        ptsNs: Long,
        outWidth: Int,
        outHeight: Int
    ): Boolean {
        if (!isReady || progOesTo2d == 0) return false
        val lrCurr = ensureLrTarget(lrIndex, srcWidth, srcHeight) ?: return false
        beginGlState()
        try {
            // Pass 0: OES -> upright 2D RGBA8 at native source resolution
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, lrCurr.fbo)
            GLES30.glViewport(0, 0, srcWidth, srcHeight)
            GLES30.glUseProgram(progOesTo2d)
            GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
            GLES30.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, oesTex)
            GLES30.glUniform1i(uOesSampler, 0)
            GLES30.glUniformMatrix4fv(uOesMatrix, 1, false, texMatrix, 0)
            GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, 3)

            return executeFromLrToScreen(lrCurr, srcWidth, srcHeight, ptsNs, outWidth, outHeight)
        } finally {
            endGlState()
        }
    }

    /**
     * Runs super-resolution + optional `T1-Fast` anti-flicker from the LR texture populated via
     * [bindExternalInputFbo] and draws the final frame to default framebuffer `0`.
     */
    fun renderCurrentLrToScreen(
        srcWidth: Int,
        srcHeight: Int,
        ptsNs: Long,
        outWidth: Int,
        outHeight: Int
    ): Boolean {
        if (!isReady) return false
        val lrCurr = lrTargets[lrIndex] ?: return false
        if (lrCurr.width != srcWidth || lrCurr.height != srcHeight) return false
        beginGlState()
        try {
            return executeFromLrToScreen(lrCurr, srcWidth, srcHeight, ptsNs, outWidth, outHeight)
        } finally {
            endGlState()
        }
    }

    fun resetHistory() {
        hasHistory = false
        prevPtsNs = Long.MIN_VALUE
    }

    fun release() {
        healthy = false
        initialized = false
        resetHistory()
        for (i in lrTargets.indices) { deleteTarget(lrTargets[i]); lrTargets[i] = null }
        for (i in convTargets.indices) { deleteTarget(convTargets[i]); convTargets[i] = null }
        deleteTarget(restoreMidTarget); restoreMidTarget = null
        deleteTarget(srStageTarget); srStageTarget = null
        for (i in histTargets.indices) { deleteTarget(histTargets[i]); histTargets[i] = null }
        deleteProgram(progOesTo2d); progOesTo2d = 0
        deleteProgram(progBlit); progBlit = 0
        deleteProgram(progFsrEasu); progFsrEasu = 0
        deleteProgram(progFsrRcas); progFsrRcas = 0
        deleteProgram(progT1Fast); progT1Fast = 0
        for (i in progAnime4k.indices) { deleteProgram(progAnime4k[i]); progAnime4k[i] = 0 }
        for (i in progAnime4kRestore.indices) { deleteProgram(progAnime4kRestore[i]); progAnime4kRestore[i] = 0 }
        animeRestoreReady = false
        if (vao != 0) {
            runCatching { GLES30.glDeleteVertexArrays(1, intArrayOf(vao), 0) }
            vao = 0
        }
    }

    private fun executeFromLrToScreen(
        lrCurr: RenderTarget,
        srcWidth: Int,
        srcHeight: Int,
        ptsNs: Long,
        outWidth: Int,
        outHeight: Int
    ): Boolean {
        val rawPlan = VisualSrPolicy.resolvePlan(
            srcWidth = srcWidth,
            srcHeight = srcHeight,
            outWidth = outWidth,
            outHeight = outHeight,
            config = config,
            effectiveMode = effectiveMode
        )
        val plan = when (rawPlan) {
            VisualSrExecutionPlan.ENHANCE_ANIME_1X ->
                if (animeRestoreReady) rawPlan else VisualSrExecutionPlan.PASSTHROUGH
            VisualSrExecutionPlan.ENHANCE_ANIME_EASU ->
                if (animeRestoreReady) rawPlan else VisualSrExecutionPlan.UPSCALE_ANIME_UD
            VisualSrExecutionPlan.ENHANCE_LIVE_RCAS_1X ->
                if (progFsrRcas != 0 && config.rcasEnabled) rawPlan else VisualSrExecutionPlan.PASSTHROUGH
            else -> rawPlan
        }
        if (plan == VisualSrExecutionPlan.PASSTHROUGH) {
            resetHistory()
            drawBlit(lrCurr.tex, 0, outWidth, outHeight)
            return true
        }

        val useTemporal = config.antiFlicker.enabled && progT1Fast != 0
        val reset = VisualSrPolicy.shouldResetHistory(
            hasHistory = hasHistory,
            prevPtsNs = prevPtsNs,
            currPtsNs = ptsNs,
            prevSrcW = prevSrcW,
            prevSrcH = prevSrcH,
            srcW = srcWidth,
            srcH = srcHeight,
            prevOutW = prevOutW,
            prevOutH = prevOutH,
            outW = outWidth,
            outH = outHeight
        )

        if (!useTemporal) {
            // Render final SR pass directly to screen FBO 0 (zero extra copy!)
            if (!runSpatialPlan(plan, lrCurr, targetFbo = 0, outWidth = outWidth, outHeight = outHeight)) return false
            resetHistory()
            return true
        }

        // Temporal path: render spatial SR into srStageTarget, stabilize into histNext, blit to FBO 0
        val srOut = ensureStageTarget(outWidth, outHeight) ?: return false
        if (!runSpatialPlan(plan, lrCurr, targetFbo = srOut.fbo, outWidth = outWidth, outHeight = outHeight)) return false

        val histNextIdx = histIndex
        val histPrevIdx = 1 - histIndex
        val histNext = ensureHistTarget(histNextIdx, outWidth, outHeight) ?: return false
        val histPrev = histTargets[histPrevIdx]
        val lrPrev = lrTargets[1 - lrIndex]

        if (reset || histPrev == null || lrPrev == null ||
            histPrev.width != outWidth || histPrev.height != outHeight ||
            lrPrev.width != srcWidth || lrPrev.height != srcHeight
        ) {
            // Warmup frame or scene/size reset: copy SR output directly to histNext & screen
            drawBlit(srOut.tex, histNext.fbo, outWidth, outHeight)
            drawBlit(srOut.tex, 0, outWidth, outHeight)
        } else {
            // Run T1-Fast anti-flicker stabilizer -> histNext -> screen FBO 0
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, histNext.fbo)
            GLES30.glViewport(0, 0, outWidth, outHeight)
            GLES30.glUseProgram(progT1Fast)
            bind2d(0, srOut.tex, uT1Curr)
            GLES30.glUniform2f(uT1CurrPt, 1f / outWidth.toFloat(), 1f / outHeight.toFloat())
            bind2d(1, histPrev.tex, uT1Prev)
            bind2d(2, lrCurr.tex, uT1LrCurr)
            bind2d(3, lrPrev.tex, uT1LrPrev)
            GLES30.glUniform1f(uT1AlphaMax, config.antiFlicker.alphaMax)
            GLES30.glUniform1f(uT1Gamma, config.antiFlicker.varianceGamma)
            GLES30.glUniform1f(uT1SigmaM, config.antiFlicker.motionSigma)
            GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, 3)

            drawBlit(histNext.tex, 0, outWidth, outHeight)
        }

        // Advance ping-pong indices & history metadata
        hasHistory = true
        prevPtsNs = ptsNs
        prevSrcW = srcWidth
        prevSrcH = srcHeight
        prevOutW = outWidth
        prevOutH = outHeight
        histIndex = 1 - histIndex
        lrIndex = 1 - lrIndex
        return true
    }

    private fun runSpatialPlan(
        plan: VisualSrExecutionPlan,
        lrCurr: RenderTarget,
        targetFbo: Int,
        outWidth: Int,
        outHeight: Int
    ): Boolean {
        return when (plan) {
            VisualSrExecutionPlan.PASSTHROUGH -> {
                drawBlit(lrCurr.tex, targetFbo, outWidth, outHeight)
                true
            }
            VisualSrExecutionPlan.UPSCALE_ANIME_UD -> runAnime4kUdS(lrCurr, targetFbo, outWidth, outHeight)
            VisualSrExecutionPlan.ENHANCE_ANIME_1X -> runAnime4kRestoreS(lrCurr, targetFbo, outWidth, outHeight, upscaleWithEasu = false)
            VisualSrExecutionPlan.ENHANCE_ANIME_EASU -> runAnime4kRestoreS(lrCurr, targetFbo, outWidth, outHeight, upscaleWithEasu = true)
            VisualSrExecutionPlan.UPSCALE_LIVE_FSR1 -> runFsr1(lrCurr, targetFbo, outWidth, outHeight)
            VisualSrExecutionPlan.ENHANCE_LIVE_RCAS_1X -> runFsr1RcasOnly(lrCurr, targetFbo, outWidth, outHeight)
        }
    }

    private fun runAnime4kUdS(lrCurr: RenderTarget, targetFbo: Int, outWidth: Int, outHeight: Int): Boolean {
        val sw = lrCurr.width
        val sh = lrCurr.height
        val c0 = ensureConvTarget(0, sw, sh) ?: return false
        val c1 = ensureConvTarget(1, sw, sh) ?: return false
        val ptX = 1f / sw.toFloat()
        val ptY = 1f / sh.toFloat()

        // Pass 0: lrCurr -> c0
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, c0.fbo)
        GLES30.glViewport(0, 0, sw, sh)
        GLES30.glUseProgram(progAnime4k[0])
        bind2d(0, lrCurr.tex, uA4kSrc[0])
        GLES30.glUniform2f(uA4kSrcPt[0], ptX, ptY)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, 3)

        // Pass 1: c0 -> c1
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, c1.fbo)
        GLES30.glUseProgram(progAnime4k[1])
        bind2d(0, c0.tex, uA4kConv[1])
        GLES30.glUniform2f(uA4kConvPt[1], ptX, ptY)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, 3)

        // Pass 2: c1 -> c0
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, c0.fbo)
        GLES30.glUseProgram(progAnime4k[2])
        bind2d(0, c1.tex, uA4kConv[2])
        GLES30.glUniform2f(uA4kConvPt[2], ptX, ptY)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, 3)

        // Pass 3: c0 -> c1
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, c1.fbo)
        GLES30.glUseProgram(progAnime4k[3])
        bind2d(0, c0.tex, uA4kConv[3])
        GLES30.glUniform2f(uA4kConvPt[3], ptX, ptY)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, 3)

        // Pass 4: Cross-texel 4-tap 2x subpixel bilinear Depth-to-Space + residual add at target resolution
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, targetFbo)
        GLES30.glViewport(0, 0, outWidth, outHeight)
        GLES30.glUseProgram(progAnime4k[4])
        bind2d(0, lrCurr.tex, uA4kSrc[4])
        bind2d(1, c1.tex, uA4kConv[4])
        GLES30.glUniform2f(uA4kConvSize[4], sw.toFloat(), sh.toFloat())
        if (uA4kConvPt[4] >= 0) GLES30.glUniform2f(uA4kConvPt[4], ptX, ptY)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, 3)
        return true
    }

    /**
     * Runs Anime4K Restore CNN (S) + fused 5x5 Clamp_Highlights (candidate A) at native resolution,
     * optionally followed by AMD FSR 1.0 EASU when scaling 1080p -> 1.5K / 2K.
     * Reuses the 2 existing RGBA16F conv targets with zero extra half-float allocations.
     */
    private fun runAnime4kRestoreS(
        lrCurr: RenderTarget,
        targetFbo: Int,
        outWidth: Int,
        outHeight: Int,
        upscaleWithEasu: Boolean
    ): Boolean {
        val sw = lrCurr.width
        val sh = lrCurr.height
        val c0 = ensureConvTarget(0, sw, sh) ?: return false
        val c1 = ensureConvTarget(1, sw, sh) ?: return false
        val ptX = 1f / sw.toFloat()
        val ptY = 1f / sh.toFloat()

        // Pass 0: lrCurr -> c0
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, c0.fbo)
        GLES30.glViewport(0, 0, sw, sh)
        GLES30.glUseProgram(progAnime4kRestore[0])
        bind2d(0, lrCurr.tex, uRestoreSrc[0])
        GLES30.glUniform2f(uRestoreSrcPt[0], ptX, ptY)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, 3)

        // Pass 1: c0 -> c1
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, c1.fbo)
        GLES30.glUseProgram(progAnime4kRestore[1])
        bind2d(0, c0.tex, uRestoreConv[1])
        GLES30.glUniform2f(uRestoreConvPt[1], ptX, ptY)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, 3)

        // Pass 2: c1 -> c0
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, c0.fbo)
        GLES30.glUseProgram(progAnime4kRestore[2])
        bind2d(0, c1.tex, uRestoreConv[2])
        GLES30.glUniform2f(uRestoreConvPt[2], ptX, ptY)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, 3)

        // Pass 3: Horizontal 5-tap max luma of lrCurr -> c1 (c1 is free after Pass 2)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, c1.fbo)
        GLES30.glUseProgram(progAnime4kRestore[3])
        bind2d(0, lrCurr.tex, uRestoreSrc[3])
        GLES30.glUniform2f(uRestoreSrcPt[3], ptX, ptY)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, 3)

        // Pass 4: Restore Conv3 + residual + vertical 5-tap Clamp_Highlights
        val restoreDestFbo: Int
        val restoreDestW: Int
        val restoreDestH: Int
        val restoreMid: RenderTarget?
        if (upscaleWithEasu) {
            restoreMid = ensureRestoreMidTarget(sw, sh) ?: return false
            restoreDestFbo = restoreMid.fbo
            restoreDestW = sw
            restoreDestH = sh
        } else {
            restoreMid = null
            restoreDestFbo = targetFbo
            restoreDestW = outWidth
            restoreDestH = outHeight
        }
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, restoreDestFbo)
        GLES30.glViewport(0, 0, restoreDestW, restoreDestH)
        GLES30.glUseProgram(progAnime4kRestore[4])
        bind2d(0, lrCurr.tex, uRestoreSrc[4])
        bind2d(1, c0.tex, uRestoreConv[4])
        bind2d(2, c1.tex, uRestoreStats[4])
        GLES30.glUniform2f(uRestoreConvPt[4], ptX, ptY)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, 3)

        if (restoreMid != null) {
            // Pass 5: Directional EASU upscale from restored 1080p -> 1.5K/2K target
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, targetFbo)
            GLES30.glViewport(0, 0, outWidth, outHeight)
            GLES30.glUseProgram(progFsrEasu)
            bind2d(0, restoreMid.tex, uEasuSrc)
            GLES30.glUniform2f(uEasuSrcSize, sw.toFloat(), sh.toFloat())
            GLES30.glUniform2f(uEasuSrcPt, ptX, ptY)
            GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, 3)
        }
        return true
    }

    /** Single-pass AMD FSR 1.0 RCAS for 1x live-action 1080p enhancement (skips EASU). */
    private fun runFsr1RcasOnly(lrCurr: RenderTarget, targetFbo: Int, outWidth: Int, outHeight: Int): Boolean {
        if (progFsrRcas == 0 || !config.rcasEnabled) {
            drawBlit(lrCurr.tex, targetFbo, outWidth, outHeight)
            return true
        }
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, targetFbo)
        GLES30.glViewport(0, 0, outWidth, outHeight)
        GLES30.glUseProgram(progFsrRcas)
        bind2d(0, lrCurr.tex, uRcasEasu)
        GLES30.glUniform2f(uRcasEasuPt, 1f / lrCurr.width.toFloat(), 1f / lrCurr.height.toFloat())
        GLES30.glUniform1f(uRcasSharpness, config.rcasLobeScale())
        GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, 3)
        return true
    }

    private fun runFsr1(lrCurr: RenderTarget, targetFbo: Int, outWidth: Int, outHeight: Int): Boolean {
        val sw = lrCurr.width
        val sh = lrCurr.height
        if (!config.rcasEnabled || progFsrRcas == 0) {
            // EASU only -> direct to targetFbo
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, targetFbo)
            GLES30.glViewport(0, 0, outWidth, outHeight)
            GLES30.glUseProgram(progFsrEasu)
            bind2d(0, lrCurr.tex, uEasuSrc)
            GLES30.glUniform2f(uEasuSrcSize, sw.toFloat(), sh.toFloat())
            GLES30.glUniform2f(uEasuSrcPt, 1f / sw.toFloat(), 1f / sh.toFloat())
            GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, 3)
            return true
        }

        // EASU -> intermediate FBO -> RCAS -> targetFbo
        // If targetFbo IS srStageTarget (temporal path), use histTargets[0] or dedicated intermediate?
        // Reuse convTargets[0] as RGBA8 intermediate when in LIVE mode so there is zero FBO feedback!
        val easuMid = ensureLiveMidTarget(outWidth, outHeight) ?: return false
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, easuMid.fbo)
        GLES30.glViewport(0, 0, outWidth, outHeight)
        GLES30.glUseProgram(progFsrEasu)
        bind2d(0, lrCurr.tex, uEasuSrc)
        GLES30.glUniform2f(uEasuSrcSize, sw.toFloat(), sh.toFloat())
        GLES30.glUniform2f(uEasuSrcPt, 1f / sw.toFloat(), 1f / sh.toFloat())
        GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, 3)

        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, targetFbo)
        GLES30.glViewport(0, 0, outWidth, outHeight)
        GLES30.glUseProgram(progFsrRcas)
        bind2d(0, easuMid.tex, uRcasEasu)
        GLES30.glUniform2f(uRcasEasuPt, 1f / outWidth.toFloat(), 1f / outHeight.toFloat())
        GLES30.glUniform1f(uRcasSharpness, config.rcasLobeScale())
        GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, 3)
        return true
    }

    private fun drawBlit(tex: Int, targetFbo: Int, width: Int, height: Int) {
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, targetFbo)
        GLES30.glViewport(0, 0, width, height)
        GLES30.glUseProgram(progBlit)
        bind2d(0, tex, uBlitSrc)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, 3)
    }

    private fun compileAnime4k(): Boolean {
        val sources = arrayOf(
            VisualSrAnime4kShaders.PASS_0_CONV0,
            VisualSrAnime4kShaders.PASS_1_CONV1,
            VisualSrAnime4kShaders.PASS_2_CONV2,
            VisualSrAnime4kShaders.PASS_3_CONV3,
            VisualSrAnime4kShaders.PASS_4_DEPTH_TO_SPACE
        )
        for (i in sources.indices) {
            val prog = FrameGl.program(VisualSrShaders.FULLSCREEN_VERT, sources[i]) ?: run {
                for (j in 0 until i) { deleteProgram(progAnime4k[j]); progAnime4k[j] = 0 }
                log("sr.anime4k.compile_failed", "pass=$i")
                return false
            }
            progAnime4k[i] = prog
            uA4kSrc[i] = GLES30.glGetUniformLocation(prog, "u_src")
            uA4kSrcPt[i] = GLES30.glGetUniformLocation(prog, "u_src_pt")
            uA4kConv[i] = GLES30.glGetUniformLocation(prog, "u_conv")
            uA4kConvSize[i] = GLES30.glGetUniformLocation(prog, "u_conv_size")
            uA4kConvPt[i] = GLES30.glGetUniformLocation(prog, "u_conv_pt")
        }
        return true
    }

    private fun compileAnime4kRestore(): Boolean {
        val sources = arrayOf(
            VisualSrAnime4kShaders.RESTORE_PASS_0_CONV0,
            VisualSrAnime4kShaders.RESTORE_PASS_1_CONV1,
            VisualSrAnime4kShaders.RESTORE_PASS_2_CONV2,
            VisualSrAnime4kShaders.CLAMP_HIGHLIGHTS_H,
            VisualSrAnime4kShaders.RESTORE_PASS_3_CONV3_CLAMP
        )
        for (i in sources.indices) {
            val prog = FrameGl.program(VisualSrShaders.FULLSCREEN_VERT, sources[i]) ?: run {
                for (j in 0 until i) { deleteProgram(progAnime4kRestore[j]); progAnime4kRestore[j] = 0 }
                log("sr.restore.compile_failed", "pass=$i")
                return false
            }
            progAnime4kRestore[i] = prog
            uRestoreSrc[i] = GLES30.glGetUniformLocation(prog, "u_src")
            uRestoreSrcPt[i] = GLES30.glGetUniformLocation(prog, "u_src_pt")
            uRestoreConv[i] = GLES30.glGetUniformLocation(prog, "u_conv")
            uRestoreConvPt[i] = GLES30.glGetUniformLocation(prog, "u_conv_pt")
            uRestoreStats[i] = GLES30.glGetUniformLocation(prog, "u_stats")
        }
        return true
    }

    private fun compileFsrEasu(): Boolean {
        if (progFsrEasu != 0) return true
        progFsrEasu = FrameGl.program(VisualSrShaders.FULLSCREEN_VERT, VisualSrShaders.FSR1_EASU_FRAG) ?: return false
        uEasuSrc = GLES30.glGetUniformLocation(progFsrEasu, "u_src")
        uEasuSrcSize = GLES30.glGetUniformLocation(progFsrEasu, "u_src_size")
        uEasuSrcPt = GLES30.glGetUniformLocation(progFsrEasu, "u_src_pt")
        return true
    }

    private fun compileFsr1(): Boolean {
        if (!compileFsrEasu()) return false
        if (config.rcasEnabled) {
            progFsrRcas = FrameGl.program(VisualSrShaders.FULLSCREEN_VERT, VisualSrShaders.FSR1_RCAS_FRAG) ?: 0
            if (progFsrRcas != 0) {
                uRcasEasu = GLES30.glGetUniformLocation(progFsrRcas, "u_easu")
                uRcasEasuPt = GLES30.glGetUniformLocation(progFsrRcas, "u_easu_pt")
                uRcasSharpness = GLES30.glGetUniformLocation(progFsrRcas, "u_sharpness_scale")
            }
        }
        return true
    }

    private fun ensureLrTarget(slot: Int, w: Int, h: Int): RenderTarget? {
        val existing = lrTargets[slot]
        if (existing != null && existing.width == w && existing.height == h) return existing
        deleteTarget(existing)
        return createTarget(w, h, halfFloat = false).also { lrTargets[slot] = it }
    }

    private fun ensureConvTarget(slot: Int, w: Int, h: Int): RenderTarget? {
        val existing = convTargets[slot]
        if (existing != null && existing.width == w && existing.height == h && existing.halfFloat) return existing
        deleteTarget(existing)
        return createTarget(w, h, halfFloat = true).also { convTargets[slot] = it }
    }

    private fun ensureLiveMidTarget(w: Int, h: Int): RenderTarget? {
        val existing = convTargets[0]
        if (existing != null && existing.width == w && existing.height == h && !existing.halfFloat) return existing
        deleteTarget(existing)
        return createTarget(w, h, halfFloat = false).also { convTargets[0] = it }
    }

    private fun ensureRestoreMidTarget(w: Int, h: Int): RenderTarget? {
        val existing = restoreMidTarget
        if (existing != null && existing.width == w && existing.height == h) return existing
        deleteTarget(existing)
        return createTarget(w, h, halfFloat = false).also { restoreMidTarget = it }
    }

    private fun ensureStageTarget(w: Int, h: Int): RenderTarget? {
        val existing = srStageTarget
        if (existing != null && existing.width == w && existing.height == h) return existing
        deleteTarget(existing)
        return createTarget(w, h, halfFloat = false).also { srStageTarget = it }
    }

    private fun ensureHistTarget(slot: Int, w: Int, h: Int): RenderTarget? {
        val existing = histTargets[slot]
        if (existing != null && existing.width == w && existing.height == h) return existing
        deleteTarget(existing)
        return createTarget(w, h, halfFloat = false).also { histTargets[slot] = it }
    }

    private fun createTarget(w: Int, h: Int, halfFloat: Boolean): RenderTarget? {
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
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, tex)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
        if (halfFloat) {
            GLES30.glTexImage2D(GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RGBA16F, w, h, 0, GLES30.GL_RGBA, GLES30.GL_HALF_FLOAT, null)
        } else {
            GLES30.glTexImage2D(GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RGBA8, w, h, 0, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, null)
        }
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, fbo)
        GLES30.glFramebufferTexture2D(GLES30.GL_FRAMEBUFFER, GLES30.GL_COLOR_ATTACHMENT0, GLES30.GL_TEXTURE_2D, tex, 0)
        val status = GLES30.glCheckFramebufferStatus(GLES30.GL_FRAMEBUFFER)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        if (status != GLES30.GL_FRAMEBUFFER_COMPLETE) {
            GLES30.glDeleteFramebuffers(1, fboArr, 0)
            GLES30.glDeleteTextures(1, texArr, 0)
            log("sr.fbo.incomplete", "w=$w h=$h fp16=$halfFloat status=0x${status.toString(16)}")
            return null
        }
        return RenderTarget(tex, fbo, w, h, halfFloat)
    }

    private fun deleteTarget(target: RenderTarget?) {
        target ?: return
        runCatching { GLES30.glDeleteFramebuffers(1, intArrayOf(target.fbo), 0) }
        runCatching { GLES30.glDeleteTextures(1, intArrayOf(target.tex), 0) }
    }

    private fun deleteProgram(prog: Int) {
        if (prog != 0) runCatching { GLES30.glDeleteProgram(prog) }
    }

    private fun bind2d(unit: Int, tex: Int, uniformLoc: Int) {
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0 + unit)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, tex)
        if (uniformLoc >= 0) GLES30.glUniform1i(uniformLoc, unit)
    }

    private fun beginGlState() {
        GLES30.glDisable(GLES30.GL_DEPTH_TEST)
        GLES30.glDisable(GLES30.GL_BLEND)
        GLES30.glDisable(GLES30.GL_CULL_FACE)
        GLES30.glDisable(GLES30.GL_SCISSOR_TEST)
        GLES30.glBindVertexArray(vao)
    }

    private fun endGlState() {
        GLES30.glBindVertexArray(0)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glUseProgram(0)
    }
}

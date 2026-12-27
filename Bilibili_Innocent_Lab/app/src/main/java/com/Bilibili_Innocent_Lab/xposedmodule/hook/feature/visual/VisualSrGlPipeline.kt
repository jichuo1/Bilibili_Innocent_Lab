// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.visual

import android.opengl.GLES11Ext
import android.opengl.GLES30
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.interpolation.FrameGl

/**
 * Self-contained OpenGL ES 3.0 video super-resolution v1.2, `T1-Fast` temporal anti-flicker,
 * and real-time asynchronous `Auto` scene routing pipeline.
 *
 * Spatial routing:
 * - Anime <=900p: `CuNNy-fast-DS` (3-MRT fragment, Balanced) or `ArtCNN-C4F16-DS` (split 2-MRT fragment, Quality).
 * - Anime 1080p: `Anime4K Restore-S + Clamp_Highlights` (+ 1-Pass soft `MWSR` for 1.5K/2K).
 * - Live <=1080p -> 1.5K/2K: 1-Pass soft-tuned `MWSR`.
 * - Live 1080p 1x: 5-tap cross clamped `MWSR 1x` (30%).
 * - >=1440p / 4K / downscale: passthrough.
 *
 * Heavy anime CNN shaders are compiled lazily on first demand so startup stays well under 100 ms.
 * Must be created, invoked, and released exclusively on a single owning EGL 3.0 thread.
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

    private class MrtGroup(
        val textures: IntArray,
        val fbo: Int,
        val width: Int,
        val height: Int
    ) {
        val count: Int get() = textures.size
    }

    private var initialized = false
    private var healthy = false
    private var supportsHalfFloatFbo = false
    private var supportsMrt2 = false
    private var supportsMrt3 = false
    private var supportsOesEssl3 = false
    private var vao = 0

    // Core lightweight shader programs (compiled eagerly in prepare())
    private var progOesTo2d = 0
    private var progBlit = 0
    private var progMwsrUp = 0
    private var progMwsrSharpen1x = 0
    private var progT1Fast = 0

    // Lazily compiled anime CNN programs
    private val progCunny = IntArray(5)
    private var cunnyReady = false
    private var cunnyFailed = false

    private val progArtCnn = IntArray(14)
    private var artCnnReady = false
    private var artCnnFailed = false

    private val progAnime4kRestore = IntArray(5)
    private var animeRestoreReady = false
    private var animeRestoreFailed = false

    // Uniform locations (core)
    private var uOesSampler = -1
    private var uOesMatrix = -1
    private var uBlitSrc = -1

    private var uMwsrSrc = -1
    private var uMwsrSrcSize = -1
    private var uMwsrSrcPt = -1
    private var uMwsrScale = -1
    private var uMwsrK0 = -1
    private var uMwsrAcross = -1

    private var uMwsr1xSrc = -1
    private var uMwsr1xMaxCoord = -1
    private var uMwsr1xGain = -1

    private var uT1Curr = -1
    private var uT1CurrPt = -1
    private var uT1Prev = -1
    private var uT1LrCurr = -1
    private var uT1LrPrev = -1
    private var uT1AlphaMax = -1
    private var uT1Gamma = -1
    private var uT1SigmaM = -1

    // Uniform locations (CuNNy-fast-DS)
    private var uCunny0Src = -1
    private var uCunny0MaxCoord = -1
    private val uCunnyT = Array(4) { IntArray(3) { -1 } }
    private val uCunnyMaxCoord = IntArray(4) { -1 }
    private var uCunnyD2sSrc = -1
    private var uCunnyD2sFeat = -1
    private var uCunnyD2sSrcSize = -1

    // Uniform locations (ArtCNN-C4F16-DS split 2-MRT fragment + D2S)
    private val uArt0Src = IntArray(2) { -1 }
    private val uArtT = Array(13) { IntArray(4) { -1 } }
    private val uArtS = IntArray(4) { -1 }
    private val uArtMaxCoord = IntArray(13) { -1 }
    private var uArtD2sSrc = -1
    private var uArtD2sFeat = -1
    private var uArtD2sSrcSize = -1

    // Uniform locations (Anime4K Restore-S + Clamp_Highlights)
    private val uRestoreSrc = IntArray(5) { -1 }
    private val uRestoreSrcPt = IntArray(5) { -1 }
    private val uRestoreConv = IntArray(5) { -1 }
    private val uRestoreConvPt = IntArray(5) { -1 }
    private val uRestoreStats = IntArray(5) { -1 }

    // Render targets
    private var lrTargets = arrayOfNulls<RenderTarget>(2)
    private var lrIndex = 0
    // MRT ping-pong pool for CuNNy-fast-DS (3 attachments each)
    private var mrtGroups = arrayOfNulls<MrtGroup>(2)
    // Split 2-MRT pools for ArtCNN-C4F16-DS: [0..1]=save(lo,hi), [2..3]=ping(lo,hi), [4..5]=pong(lo,hi)
    private var artPairs = arrayOfNulls<MrtGroup>(6)
    // Ping-pong single-RT RGBA16F targets for 1080p Anime4K Restore-S
    private var restoreConvTargets = arrayOfNulls<RenderTarget>(2)
    // Intermediate native-res RGBA8 target when chaining Anime4K Restore+Clamp into soft MWSR (1080p->1.5K/2K)
    private var restoreMidTarget: RenderTarget? = null
    // Intermediate HR target between spatial SR and T1-Fast
    private var srStageTarget: RenderTarget? = null
    // Ping-pong stabilized HR history targets for T1-Fast
    private var histTargets = arrayOfNulls<RenderTarget>(2)
    private var histIndex = 0

    // Async Auto scene classifier (only allocated when config.mode == VisualSrMode.AUTO)
    private var autoController: VisualSrAutoClassifierController? = null

    // Temporal history validity tracking
    private var hasHistory = false
    private var prevPtsNs = Long.MIN_VALUE
    private var prevSrcW = 0
    private var prevSrcH = 0
    private var prevOutW = 0
    private var prevOutH = 0
    private var prevExecutedPlan: VisualSrExecutionPlan? = null
    private var currentResolvedScene: VisualSrScene = VisualSrPolicy.defaultSceneFor(config.mode)

    val isReady: Boolean get() = initialized && healthy
    val activeScene: VisualSrScene get() = currentResolvedScene
    val lastExecutedPlan: VisualSrExecutionPlan? get() = prevExecutedPlan
    val autoInferencesCompleted: Long get() = autoController?.inferencesCompleted ?: 0L
    val autoLastInferenceMs: Float get() = autoController?.lastInferenceMs ?: 0f
    val autoLastAnimeProb: Float get() = autoController?.lastAnimeProb ?: 0f

    fun activeModeLabel(): String {
        val scene = currentResolvedScene.wireValue
        val tier = config.qualityTier.wireValue
        return if (config.mode == VisualSrMode.AUTO) {
            "auto:$scene($tier)"
        } else {
            "$scene($tier)"
        }
    }

    fun prepare(): Boolean {
        if (initialized) return healthy
        initialized = true
        val extensions = runCatching { GLES30.glGetString(GLES30.GL_EXTENSIONS).orEmpty() }.getOrDefault("")
        supportsOesEssl3 = extensions.contains("GL_OES_EGL_image_external_essl3")
        supportsHalfFloatFbo = extensions.contains("GL_EXT_color_buffer_half_float") ||
            extensions.contains("GL_EXT_color_buffer_float")

        val limits = IntArray(2)
        GLES30.glGetIntegerv(GLES30.GL_MAX_COLOR_ATTACHMENTS, limits, 0)
        GLES30.glGetIntegerv(GLES30.GL_MAX_DRAW_BUFFERS, limits, 1)
        val maxMrt = minOf(limits[0], limits[1])
        supportsMrt2 = supportsHalfFloatFbo && maxMrt >= 2
        supportsMrt3 = supportsHalfFloatFbo && maxMrt >= 3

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

        if (!compileMwsr()) {
            log("sr.init.failed", "mwsr")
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

        if (config.mode == VisualSrMode.AUTO) {
            val ctrl = VisualSrAutoClassifierController(progBlit, uBlitSrc, log)
            if (ctrl.prepareGl()) {
                autoController = ctrl
            } else {
                ctrl.release()
                log("sr.auto.disabled", "gl_init_failed")
            }
        }

        healthy = true
        log(
            "sr.ready",
            "mode=${config.mode.wireValue} quality=${config.qualityTier.wireValue} mrt=$maxMrt fp16=$supportsHalfFloatFbo auto=${autoController != null} t1=${progT1Fast != 0} oes3=$supportsOesEssl3"
        )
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
     * renderer that explicitly binds `FBO 0` internally (such as QCOM `GlesMotionWarp.draw`).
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
     * Runs super-resolution + `T1-Fast` anti-flicker from the LR texture populated via
     * [bindExternalInputFbo] or [captureDefaultFramebufferToLr] and draws the final frame to FBO `0`.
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

    /**
     * Resets `T1-Fast` temporal history (e.g. on portrait<->fullscreen window resize),
     * preserving the current video's `Auto` scene classification.
     */
    fun resetHistory() {
        hasHistory = false
        prevPtsNs = Long.MIN_VALUE
        prevExecutedPlan = null
    }

    /**
     * Resets both `T1-Fast` temporal history and `Auto` scene classification (on flush / seek / new video).
     */
    fun resetSceneAndHistory() {
        resetHistory()
        autoController?.resetScene()
        currentResolvedScene = VisualSrPolicy.defaultSceneFor(config.mode)
    }

    fun release() {
        healthy = false
        initialized = false
        resetHistory()
        autoController?.release()
        autoController = null

        for (i in lrTargets.indices) { deleteTarget(lrTargets[i]); lrTargets[i] = null }
        for (i in mrtGroups.indices) { deleteMrtGroup(mrtGroups[i]); mrtGroups[i] = null }
        for (i in artPairs.indices) { deleteMrtGroup(artPairs[i]); artPairs[i] = null }
        for (i in restoreConvTargets.indices) { deleteTarget(restoreConvTargets[i]); restoreConvTargets[i] = null }
        deleteTarget(restoreMidTarget); restoreMidTarget = null
        deleteTarget(srStageTarget); srStageTarget = null
        for (i in histTargets.indices) { deleteTarget(histTargets[i]); histTargets[i] = null }

        deleteProgram(progOesTo2d); progOesTo2d = 0
        deleteProgram(progBlit); progBlit = 0
        deleteProgram(progMwsrUp); progMwsrUp = 0
        deleteProgram(progMwsrSharpen1x); progMwsrSharpen1x = 0
        deleteProgram(progT1Fast); progT1Fast = 0
        for (i in progCunny.indices) { deleteProgram(progCunny[i]); progCunny[i] = 0 }
        cunnyReady = false
        cunnyFailed = false
        for (i in progArtCnn.indices) { deleteProgram(progArtCnn[i]); progArtCnn[i] = 0 }
        artCnnReady = false
        artCnnFailed = false
        for (i in progAnime4kRestore.indices) { deleteProgram(progAnime4kRestore[i]); progAnime4kRestore[i] = 0 }
        animeRestoreReady = false
        animeRestoreFailed = false

        if (vao != 0) {
            try { GLES30.glDeleteVertexArrays(1, intArrayOf(vao), 0) } catch (_: Throwable) {}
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
        val resolvedScene = if (config.mode == VisualSrMode.AUTO) {
            val ctrl = autoController
            if (ctrl != null) {
                ctrl.onFrame(lrCurr.tex)
                ctrl.activeScene
            } else {
                VisualSrScene.LIVE
            }
        } else {
            VisualSrPolicy.defaultSceneFor(config.mode)
        }
        currentResolvedScene = resolvedScene

        val rawPlan = VisualSrPolicy.resolvePlan(
            srcWidth = srcWidth,
            srcHeight = srcHeight,
            outWidth = outWidth,
            outHeight = outHeight,
            config = config,
            resolvedScene = resolvedScene
        )
        val plan = resolveExecutablePlan(rawPlan)
        if (plan == VisualSrExecutionPlan.PASSTHROUGH) {
            resetHistory()
            drawBlit(lrCurr.tex, 0, outWidth, outHeight)
            return true
        }

        val useTemporal = config.antiFlicker.enabled && progT1Fast != 0
        val planChanged = prevExecutedPlan != null && prevExecutedPlan != plan
        val reset = planChanged || VisualSrPolicy.shouldResetHistory(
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
        prevExecutedPlan = plan

        if (!useTemporal) {
            if (!runSpatialPlan(plan, lrCurr, targetFbo = 0, outWidth = outWidth, outHeight = outHeight)) return false
            hasHistory = false
            prevPtsNs = Long.MIN_VALUE
            return true
        }

        // Temporal path: spatial SR -> srStageTarget -> T1-Fast -> histNext -> FBO 0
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
            drawBlit(srOut.tex, histNext.fbo, outWidth, outHeight)
            drawBlit(srOut.tex, 0, outWidth, outHeight)
        } else {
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

    /**
     * Ensures required shaders for [rawPlan] are compiled lazily and degrades gracefully
     * (`ArtCNN -> CuNNy -> MWSR`, `Restore-S -> MWSR`) if a GPU lacks half-float MRT support.
     */
    private fun resolveExecutablePlan(rawPlan: VisualSrExecutionPlan): VisualSrExecutionPlan {
        return when (rawPlan) {
            VisualSrExecutionPlan.UPSCALE_ANIME_ARTCNN -> when {
                supportsMrt2 && ensureArtCnnCompiled() -> VisualSrExecutionPlan.UPSCALE_ANIME_ARTCNN
                supportsMrt3 && ensureCunnyCompiled() -> VisualSrExecutionPlan.UPSCALE_ANIME_CUNNY
                else -> VisualSrExecutionPlan.UPSCALE_LIVE_MWSR
            }
            VisualSrExecutionPlan.UPSCALE_ANIME_CUNNY -> when {
                supportsMrt3 && ensureCunnyCompiled() -> VisualSrExecutionPlan.UPSCALE_ANIME_CUNNY
                else -> VisualSrExecutionPlan.UPSCALE_LIVE_MWSR
            }
            VisualSrExecutionPlan.ENHANCE_ANIME_1X -> when {
                supportsHalfFloatFbo && ensureRestoreCompiled() -> VisualSrExecutionPlan.ENHANCE_ANIME_1X
                else -> VisualSrExecutionPlan.ENHANCE_LIVE_MWSR_1X
            }
            VisualSrExecutionPlan.ENHANCE_ANIME_MWSR -> when {
                supportsHalfFloatFbo && ensureRestoreCompiled() -> VisualSrExecutionPlan.ENHANCE_ANIME_MWSR
                else -> VisualSrExecutionPlan.UPSCALE_LIVE_MWSR
            }
            VisualSrExecutionPlan.ENHANCE_LIVE_MWSR_1X ->
                if (progMwsrSharpen1x != 0) rawPlan else VisualSrExecutionPlan.PASSTHROUGH
            else -> rawPlan
        }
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
            VisualSrExecutionPlan.UPSCALE_ANIME_CUNNY -> runCunnyFastDs(lrCurr, targetFbo, outWidth, outHeight)
            VisualSrExecutionPlan.UPSCALE_ANIME_ARTCNN -> runArtCnnC4F16Ds(lrCurr, targetFbo, outWidth, outHeight)
            VisualSrExecutionPlan.ENHANCE_ANIME_1X -> runAnime4kRestoreS(lrCurr, targetFbo, outWidth, outHeight, upscaleWithMwsr = false)
            VisualSrExecutionPlan.ENHANCE_ANIME_MWSR -> runAnime4kRestoreS(lrCurr, targetFbo, outWidth, outHeight, upscaleWithMwsr = true)
            VisualSrExecutionPlan.UPSCALE_LIVE_MWSR -> runMwsrUp(lrCurr.tex, lrCurr.width, lrCurr.height, targetFbo, outWidth, outHeight)
            VisualSrExecutionPlan.ENHANCE_LIVE_MWSR_1X -> runMwsrSharpen1x(lrCurr, targetFbo, outWidth, outHeight)
        }
    }

    /**
     * CuNNy-fast-DS (Balanced Anime <=900p): 3-MRT 4-pass conv + 4-tap 2x subpixel bilinear D2S.
     */
    private fun runCunnyFastDs(lrCurr: RenderTarget, targetFbo: Int, outWidth: Int, outHeight: Int): Boolean {
        val sw = lrCurr.width
        val sh = lrCurr.height
        val g0 = ensureMrtGroup(0, 3, sw, sh) ?: return runMwsrUp(lrCurr.tex, sw, sh, targetFbo, outWidth, outHeight)
        val g1 = ensureMrtGroup(1, 3, sw, sh) ?: return runMwsrUp(lrCurr.tex, sw, sh, targetFbo, outWidth, outHeight)
        val maxX = sw - 1
        val maxY = sh - 1

        // Pass 0 (in): u_src -> g0 (3 MRT)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, g0.fbo)
        GLES30.glDrawBuffers(3, DRAW_BUFFERS_3, 0)
        GLES30.glViewport(0, 0, sw, sh)
        GLES30.glUseProgram(progCunny[0])
        bind2d(0, lrCurr.tex, uCunny0Src)
        GLES30.glUniform2i(uCunny0MaxCoord, maxX, maxY)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, 3)

        // Pass 1 (conv1): g0[0..2] -> g1 (3 MRT)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, g1.fbo)
        GLES30.glDrawBuffers(3, DRAW_BUFFERS_3, 0)
        GLES30.glUseProgram(progCunny[1])
        for (i in 0 until 3) bind2d(i, g0.textures[i], uCunnyT[1][i])
        GLES30.glUniform2i(uCunnyMaxCoord[1], maxX, maxY)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, 3)

        // Pass 2 (conv2): g1[0..2] -> g0 (2 MRT)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, g0.fbo)
        GLES30.glDrawBuffers(2, DRAW_BUFFERS_2, 0)
        GLES30.glUseProgram(progCunny[2])
        for (i in 0 until 3) bind2d(i, g1.textures[i], uCunnyT[2][i])
        GLES30.glUniform2i(uCunnyMaxCoord[2], maxX, maxY)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, 3)

        // Pass 3 (out): g0[0..1] -> g1[0] (1 RT: 4 subpixel dY residuals)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, g1.fbo)
        GLES30.glDrawBuffers(1, DRAW_BUFFERS_1, 0)
        GLES30.glUseProgram(progCunny[3])
        for (i in 0 until 2) bind2d(i, g0.textures[i], uCunnyT[3][i])
        GLES30.glUniform2i(uCunnyMaxCoord[3], maxX, maxY)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, 3)

        // Pass 4 (Depth-to-Space 4-tap bilinear residual add at target resolution)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, targetFbo)
        GLES30.glViewport(0, 0, outWidth, outHeight)
        GLES30.glUseProgram(progCunny[4])
        bind2d(0, lrCurr.tex, uCunnyD2sSrc)
        bind2d(1, g1.textures[0], uCunnyD2sFeat)
        GLES30.glUniform2f(uCunnyD2sSrcSize, sw.toFloat(), sh.toFloat())
        GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, 3)
        return true
    }

    /**
     * ArtCNN-C4F16-DS (Quality Anime <=900p): split 2-MRT GLES 3.00 es conv (72 mat4s per pass,
     * staying inside mobile GPU constant files and 2-MRT GMEM budgets) + skip + 4-tap D2S.
     */
    private fun runArtCnnC4F16Ds(lrCurr: RenderTarget, targetFbo: Int, outWidth: Int, outHeight: Int): Boolean {
        val sw = lrCurr.width
        val sh = lrCurr.height
        val saveLo = ensureArtPair(0, sw, sh) ?: return runArtCnnFallback(lrCurr, targetFbo, outWidth, outHeight)
        val saveHi = ensureArtPair(1, sw, sh) ?: return runArtCnnFallback(lrCurr, targetFbo, outWidth, outHeight)
        val pingLo = ensureArtPair(2, sw, sh) ?: return runArtCnnFallback(lrCurr, targetFbo, outWidth, outHeight)
        val pingHi = ensureArtPair(3, sw, sh) ?: return runArtCnnFallback(lrCurr, targetFbo, outWidth, outHeight)
        val pongLo = ensureArtPair(4, sw, sh) ?: return runArtCnnFallback(lrCurr, targetFbo, outWidth, outHeight)
        val pongHi = ensureArtPair(5, sw, sh) ?: return runArtCnnFallback(lrCurr, targetFbo, outWidth, outHeight)
        val maxX = sw - 1
        val maxY = sh - 1

        GLES30.glViewport(0, 0, sw, sh)

        // Pass 0A & 0B (conv0): u_src -> saveLo [t0, t1], saveHi [t2, t3] (retained for pass 6 skip)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, saveLo.fbo)
        GLES30.glDrawBuffers(2, DRAW_BUFFERS_2, 0)
        GLES30.glUseProgram(progArtCnn[0])
        bind2d(0, lrCurr.tex, uArt0Src[0])
        GLES30.glUniform2i(uArtMaxCoord[0], maxX, maxY)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, 3)

        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, saveHi.fbo)
        GLES30.glDrawBuffers(2, DRAW_BUFFERS_2, 0)
        GLES30.glUseProgram(progArtCnn[1])
        bind2d(0, lrCurr.tex, uArt0Src[1])
        GLES30.glUniform2i(uArtMaxCoord[1], maxX, maxY)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, 3)

        // Layers 1..5: ping-pong split 2-MRT convolutions (save -> ping -> pong -> ping -> pong -> ping)
        val inLo = arrayOf(saveLo, pingLo, pongLo, pingLo, pongLo)
        val inHi = arrayOf(saveHi, pingHi, pongHi, pingHi, pongHi)
        val outLo = arrayOf(pingLo, pongLo, pingLo, pongLo, pingLo)
        val outHi = arrayOf(pingHi, pongHi, pingHi, pongHi, pingHi)
        for (layer in 0 until 5) {
            val idxA = 2 + layer * 2
            val idxB = idxA + 1
            val sLo = inLo[layer]
            val sHi = inHi[layer]

            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, outLo[layer].fbo)
            GLES30.glDrawBuffers(2, DRAW_BUFFERS_2, 0)
            GLES30.glUseProgram(progArtCnn[idxA])
            bind2d(0, sLo.textures[0], uArtT[idxA][0])
            bind2d(1, sLo.textures[1], uArtT[idxA][1])
            bind2d(2, sHi.textures[0], uArtT[idxA][2])
            bind2d(3, sHi.textures[1], uArtT[idxA][3])
            GLES30.glUniform2i(uArtMaxCoord[idxA], maxX, maxY)
            GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, 3)

            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, outHi[layer].fbo)
            GLES30.glDrawBuffers(2, DRAW_BUFFERS_2, 0)
            GLES30.glUseProgram(progArtCnn[idxB])
            bind2d(0, sLo.textures[0], uArtT[idxB][0])
            bind2d(1, sLo.textures[1], uArtT[idxB][1])
            bind2d(2, sHi.textures[0], uArtT[idxB][2])
            bind2d(3, sHi.textures[1], uArtT[idxB][3])
            GLES30.glUniform2i(uArtMaxCoord[idxB], maxX, maxY)
            GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, 3)
        }

        // Pass 6 (conv6_skip): ping (conv5) + save (conv0) -> pongLo[0] (1 RT: 4 subpixel absolute Y_sr)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, pongLo.fbo)
        GLES30.glDrawBuffers(1, DRAW_BUFFERS_1, 0)
        GLES30.glUseProgram(progArtCnn[12])
        bind2d(0, pingLo.textures[0], uArtT[12][0])
        bind2d(1, pingLo.textures[1], uArtT[12][1])
        bind2d(2, pingHi.textures[0], uArtT[12][2])
        bind2d(3, pingHi.textures[1], uArtT[12][3])
        bind2d(4, saveLo.textures[0], uArtS[0])
        bind2d(5, saveLo.textures[1], uArtS[1])
        bind2d(6, saveHi.textures[0], uArtS[2])
        bind2d(7, saveHi.textures[1], uArtS[3])
        GLES30.glUniform2i(uArtMaxCoord[12], maxX, maxY)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, 3)

        // Pass 7 (Depth-to-Space 4-tap bilinear absolute luma reconstruction at target resolution)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, targetFbo)
        GLES30.glViewport(0, 0, outWidth, outHeight)
        GLES30.glUseProgram(progArtCnn[13])
        bind2d(0, lrCurr.tex, uArtD2sSrc)
        bind2d(1, pongLo.textures[0], uArtD2sFeat)
        GLES30.glUniform2f(uArtD2sSrcSize, sw.toFloat(), sh.toFloat())
        GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, 3)
        return true
    }

    private fun runArtCnnFallback(lrCurr: RenderTarget, targetFbo: Int, outWidth: Int, outHeight: Int): Boolean {
        return if (supportsMrt3 && ensureCunnyCompiled()) {
            runCunnyFastDs(lrCurr, targetFbo, outWidth, outHeight)
        } else {
            runMwsrUp(lrCurr.tex, lrCurr.width, lrCurr.height, targetFbo, outWidth, outHeight)
        }
    }

    /**
     * Anime4K Restore CNN (S) + fused 5x5 Clamp_Highlights at native 1080p,
     * optionally chained into 1-Pass soft MWSR for 1080p -> 1.5K/2K.
     */
    private fun runAnime4kRestoreS(
        lrCurr: RenderTarget,
        targetFbo: Int,
        outWidth: Int,
        outHeight: Int,
        upscaleWithMwsr: Boolean
    ): Boolean {
        val sw = lrCurr.width
        val sh = lrCurr.height
        val c0 = ensureRestoreConvTarget(0, sw, sh) ?: return runMwsrUp(lrCurr.tex, sw, sh, targetFbo, outWidth, outHeight)
        val c1 = ensureRestoreConvTarget(1, sw, sh) ?: return runMwsrUp(lrCurr.tex, sw, sh, targetFbo, outWidth, outHeight)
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

        // Pass 3: Horizontal 5-tap max luma of lrCurr -> c1
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, c1.fbo)
        GLES30.glUseProgram(progAnime4kRestore[3])
        bind2d(0, lrCurr.tex, uRestoreSrc[3])
        GLES30.glUniform2f(uRestoreSrcPt[3], ptX, ptY)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, 3)

        // Pass 4: Restore Conv3 + residual + vertical 5-tap Clamp_Highlights
        val restoreMid: RenderTarget?
        val restoreDestFbo: Int
        val restoreDestW: Int
        val restoreDestH: Int
        if (upscaleWithMwsr) {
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
            return runMwsrUp(restoreMid.tex, sw, sh, targetFbo, outWidth, outHeight)
        }
        return true
    }

    /** Soft-tuned 1-Pass MWSR directional upscaler for live-action (<=1080p) and anime 1080p->1.5K/2K. */
    private fun runMwsrUp(
        srcTex: Int,
        srcWidth: Int,
        srcHeight: Int,
        targetFbo: Int,
        outWidth: Int,
        outHeight: Int
    ): Boolean {
        val params = VisualSrMwsrParams.compute(srcWidth, srcHeight, outWidth, outHeight)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, targetFbo)
        GLES30.glViewport(0, 0, outWidth, outHeight)
        GLES30.glUseProgram(progMwsrUp)
        bind2d(0, srcTex, uMwsrSrc)
        GLES30.glUniform2f(uMwsrSrcSize, srcWidth.toFloat(), srcHeight.toFloat())
        GLES30.glUniform2f(uMwsrSrcPt, 1f / srcWidth.toFloat(), 1f / srcHeight.toFloat())
        GLES30.glUniform2f(uMwsrScale, params.scaleX, params.scaleY)
        GLES30.glUniform4f(uMwsrK0, params.kc, params.kg, params.kl, params.kwc)
        GLES30.glUniform2f(uMwsrAcross, params.acrossX, params.acrossY)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, 3)
        return true
    }

    /** Single-pass 5-tap cross clamped MWSR sharpener (30%) for 1x native 1080p live-action enhancement. */
    private fun runMwsrSharpen1x(lrCurr: RenderTarget, targetFbo: Int, outWidth: Int, outHeight: Int): Boolean {
        if (progMwsrSharpen1x == 0) {
            drawBlit(lrCurr.tex, targetFbo, outWidth, outHeight)
            return true
        }
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, targetFbo)
        GLES30.glViewport(0, 0, outWidth, outHeight)
        GLES30.glUseProgram(progMwsrSharpen1x)
        bind2d(0, lrCurr.tex, uMwsr1xSrc)
        GLES30.glUniform2i(uMwsr1xMaxCoord, lrCurr.width - 1, lrCurr.height - 1)
        GLES30.glUniform1f(uMwsr1xGain, VisualSrMwsrParams.SHARPEN_1X_GAIN)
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

    private fun compileMwsr(): Boolean {
        progMwsrUp = FrameGl.program(VisualSrShaders.FULLSCREEN_VERT, VisualSrShaders.MWSR_UP_FRAG) ?: return false
        uMwsrSrc = GLES30.glGetUniformLocation(progMwsrUp, "u_src")
        uMwsrSrcSize = GLES30.glGetUniformLocation(progMwsrUp, "u_src_size")
        uMwsrSrcPt = GLES30.glGetUniformLocation(progMwsrUp, "u_src_pt")
        uMwsrScale = GLES30.glGetUniformLocation(progMwsrUp, "u_scale")
        uMwsrK0 = GLES30.glGetUniformLocation(progMwsrUp, "u_mwsr_k0")
        uMwsrAcross = GLES30.glGetUniformLocation(progMwsrUp, "u_mwsr_across")

        progMwsrSharpen1x = FrameGl.program(VisualSrShaders.FULLSCREEN_VERT, VisualSrShaders.MWSR_SHARPEN_1X_FRAG) ?: 0
        if (progMwsrSharpen1x != 0) {
            uMwsr1xSrc = GLES30.glGetUniformLocation(progMwsrSharpen1x, "u_src")
            uMwsr1xMaxCoord = GLES30.glGetUniformLocation(progMwsrSharpen1x, "u_max_coord")
            uMwsr1xGain = GLES30.glGetUniformLocation(progMwsrSharpen1x, "u_gain")
        }
        return true
    }

    private fun ensureCunnyCompiled(): Boolean {
        if (cunnyReady) return true
        if (cunnyFailed) return false
        val t0 = System.nanoTime()
        val sources = arrayOf(
            VisualSrCunnyShaders.PASS_0_IN,
            VisualSrCunnyShaders.PASS_1_CONV1,
            VisualSrCunnyShaders.PASS_2_CONV2,
            VisualSrCunnyShaders.PASS_3_OUT,
            VisualSrCunnyShaders.PASS_4_DEPTH_TO_SPACE
        )
        for (i in sources.indices) {
            val prog = FrameGl.program(VisualSrShaders.FULLSCREEN_VERT, sources[i]) ?: run {
                for (j in 0 until i) { deleteProgram(progCunny[j]); progCunny[j] = 0 }
                cunnyFailed = true
                log("sr.cunny.compile_failed", "pass=$i")
                return false
            }
            progCunny[i] = prog
            when (i) {
                0 -> {
                    uCunny0Src = GLES30.glGetUniformLocation(prog, "u_src")
                    uCunny0MaxCoord = GLES30.glGetUniformLocation(prog, "u_max_coord")
                }
                1, 2, 3 -> {
                    for (c in 0 until 3) uCunnyT[i][c] = GLES30.glGetUniformLocation(prog, "u_t$c")
                    uCunnyMaxCoord[i] = GLES30.glGetUniformLocation(prog, "u_max_coord")
                }
                4 -> {
                    uCunnyD2sSrc = GLES30.glGetUniformLocation(prog, "u_src")
                    uCunnyD2sFeat = GLES30.glGetUniformLocation(prog, "u_feat")
                    uCunnyD2sSrcSize = GLES30.glGetUniformLocation(prog, "u_src_size")
                }
            }
        }
        cunnyReady = true
        val ms = (System.nanoTime() - t0) / 1_000_000L
        log("sr.cunny.ready", "compileMs=$ms")
        return true
    }

    private fun ensureArtCnnCompiled(): Boolean {
        if (artCnnReady) return true
        if (artCnnFailed) return false
        val t0 = System.nanoTime()
        val sources = arrayOf(
            VisualSrArtCnnShaders.PASS_0A_CONV0,
            VisualSrArtCnnShaders.PASS_0B_CONV0,
            VisualSrArtCnnShaders.PASS_1A_CONV1_RELU,
            VisualSrArtCnnShaders.PASS_1B_CONV1_RELU,
            VisualSrArtCnnShaders.PASS_2A_CONV2_RELU,
            VisualSrArtCnnShaders.PASS_2B_CONV2_RELU,
            VisualSrArtCnnShaders.PASS_3A_CONV3_RELU,
            VisualSrArtCnnShaders.PASS_3B_CONV3_RELU,
            VisualSrArtCnnShaders.PASS_4A_CONV4_RELU,
            VisualSrArtCnnShaders.PASS_4B_CONV4_RELU,
            VisualSrArtCnnShaders.PASS_5A_CONV5,
            VisualSrArtCnnShaders.PASS_5B_CONV5,
            VisualSrArtCnnShaders.PASS_6_CONV6_SKIP,
            VisualSrArtCnnShaders.PASS_7_DEPTH_TO_SPACE
        )
        for (i in sources.indices) {
            val prog = FrameGl.program(VisualSrShaders.FULLSCREEN_VERT, sources[i]) ?: run {
                for (j in 0 until i) { deleteProgram(progArtCnn[j]); progArtCnn[j] = 0 }
                artCnnFailed = true
                log("sr.artcnn.compile_failed", "pass=$i")
                return false
            }
            progArtCnn[i] = prog
            when (i) {
                0, 1 -> {
                    uArt0Src[i] = GLES30.glGetUniformLocation(prog, "u_src")
                    uArtMaxCoord[i] = GLES30.glGetUniformLocation(prog, "u_max_coord")
                }
                in 2..11 -> {
                    for (c in 0 until 4) uArtT[i][c] = GLES30.glGetUniformLocation(prog, "u_t$c")
                    uArtMaxCoord[i] = GLES30.glGetUniformLocation(prog, "u_max_coord")
                }
                12 -> {
                    for (c in 0 until 4) {
                        uArtT[12][c] = GLES30.glGetUniformLocation(prog, "u_t$c")
                        uArtS[c] = GLES30.glGetUniformLocation(prog, "u_s$c")
                    }
                    uArtMaxCoord[12] = GLES30.glGetUniformLocation(prog, "u_max_coord")
                }
                13 -> {
                    uArtD2sSrc = GLES30.glGetUniformLocation(prog, "u_src")
                    uArtD2sFeat = GLES30.glGetUniformLocation(prog, "u_feat")
                    uArtD2sSrcSize = GLES30.glGetUniformLocation(prog, "u_src_size")
                }
            }
        }
        artCnnReady = true
        val ms = (System.nanoTime() - t0) / 1_000_000L
        log("sr.artcnn.ready", "compileMs=$ms mode=split2mrt")
        return true
    }

    private fun ensureRestoreCompiled(): Boolean {
        if (animeRestoreReady) return true
        if (animeRestoreFailed) return false
        val t0 = System.nanoTime()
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
                animeRestoreFailed = true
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
        animeRestoreReady = true
        val ms = (System.nanoTime() - t0) / 1_000_000L
        log("sr.restore.ready", "compileMs=$ms")
        return true
    }

    private fun ensureLrTarget(slot: Int, w: Int, h: Int): RenderTarget? {
        val existing = lrTargets[slot]
        if (existing != null && existing.width == w && existing.height == h) return existing
        deleteTarget(existing)
        return createTarget(w, h, halfFloat = false).also { lrTargets[slot] = it }
    }

    private fun ensureMrtGroup(slot: Int, count: Int, w: Int, h: Int): MrtGroup? {
        val existing = mrtGroups[slot]
        if (existing != null && existing.width == w && existing.height == h && existing.count >= count) return existing
        deleteMrtGroup(existing)
        return createMrtGroup(count, w, h).also { mrtGroups[slot] = it }
    }

    private fun ensureArtPair(slot: Int, w: Int, h: Int): MrtGroup? {
        val existing = artPairs[slot]
        if (existing != null && existing.width == w && existing.height == h && existing.count == 2) return existing
        deleteMrtGroup(existing)
        return createMrtGroup(2, w, h).also { artPairs[slot] = it }
    }

    private fun ensureRestoreConvTarget(slot: Int, w: Int, h: Int): RenderTarget? {
        val existing = restoreConvTargets[slot]
        if (existing != null && existing.width == w && existing.height == h && existing.halfFloat) return existing
        deleteTarget(existing)
        return createTarget(w, h, halfFloat = true).also { restoreConvTargets[slot] = it }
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

    private fun createMrtGroup(count: Int, w: Int, h: Int): MrtGroup? {
        val textures = IntArray(count)
        val fboArr = IntArray(1)
        GLES30.glGenTextures(count, textures, 0)
        GLES30.glGenFramebuffers(1, fboArr, 0)
        val fbo = fboArr[0]
        if (fbo == 0 || textures.any { it == 0 }) {
            if (fbo != 0) GLES30.glDeleteFramebuffers(1, fboArr, 0)
            GLES30.glDeleteTextures(count, textures, 0)
            return null
        }
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, fbo)
        for (i in 0 until count) {
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, textures[i])
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_NEAREST)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_NEAREST)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
            GLES30.glTexImage2D(GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RGBA16F, w, h, 0, GLES30.GL_RGBA, GLES30.GL_HALF_FLOAT, null)
            GLES30.glFramebufferTexture2D(
                GLES30.GL_FRAMEBUFFER,
                GLES30.GL_COLOR_ATTACHMENT0 + i,
                GLES30.GL_TEXTURE_2D,
                textures[i],
                0
            )
        }
        val drawBufs = when (count) {
            3 -> DRAW_BUFFERS_3
            4 -> DRAW_BUFFERS_4
            2 -> DRAW_BUFFERS_2
            else -> DRAW_BUFFERS_1
        }
        GLES30.glDrawBuffers(count, drawBufs, 0)
        val status = GLES30.glCheckFramebufferStatus(GLES30.GL_FRAMEBUFFER)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        if (status != GLES30.GL_FRAMEBUFFER_COMPLETE) {
            GLES30.glDeleteFramebuffers(1, fboArr, 0)
            GLES30.glDeleteTextures(count, textures, 0)
            log("sr.mrt.incomplete", "n=$count w=$w h=$h status=0x${status.toString(16)}")
            return null
        }
        return MrtGroup(textures, fbo, w, h)
    }

    private fun deleteTarget(target: RenderTarget?) {
        target ?: return
        try { GLES30.glDeleteFramebuffers(1, intArrayOf(target.fbo), 0) } catch (_: Throwable) {}
        try { GLES30.glDeleteTextures(1, intArrayOf(target.tex), 0) } catch (_: Throwable) {}
    }

    private fun deleteMrtGroup(group: MrtGroup?) {
        group ?: return
        try { GLES30.glDeleteFramebuffers(1, intArrayOf(group.fbo), 0) } catch (_: Throwable) {}
        try { GLES30.glDeleteTextures(group.count, group.textures, 0) } catch (_: Throwable) {}
    }

    private fun deleteProgram(prog: Int) {
        if (prog != 0) try { GLES30.glDeleteProgram(prog) } catch (_: Throwable) {}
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
        GLES30.glBindBuffer(GLES30.GL_PIXEL_PACK_BUFFER, 0)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glUseProgram(0)
    }

    private companion object {
        val DRAW_BUFFERS_1 = intArrayOf(GLES30.GL_COLOR_ATTACHMENT0)
        val DRAW_BUFFERS_2 = intArrayOf(GLES30.GL_COLOR_ATTACHMENT0, GLES30.GL_COLOR_ATTACHMENT1)
        val DRAW_BUFFERS_3 = intArrayOf(
            GLES30.GL_COLOR_ATTACHMENT0,
            GLES30.GL_COLOR_ATTACHMENT1,
            GLES30.GL_COLOR_ATTACHMENT2
        )
        val DRAW_BUFFERS_4 = intArrayOf(
            GLES30.GL_COLOR_ATTACHMENT0,
            GLES30.GL_COLOR_ATTACHMENT1,
            GLES30.GL_COLOR_ATTACHMENT2,
            GLES30.GL_COLOR_ATTACHMENT3
        )
    }
}

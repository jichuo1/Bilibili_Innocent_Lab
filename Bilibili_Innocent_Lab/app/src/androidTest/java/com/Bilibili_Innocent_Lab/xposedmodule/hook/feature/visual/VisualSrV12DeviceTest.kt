// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.visual

import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLSurface
import android.opengl.GLES30
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale

/**
 * Real-device OpenGL ES 3.0 GPU + Auto Scene Classifier verification for Visual SR v1.2.
 *
 * Verifies on hardware GPU (e.g. Mi 10 / Adreno 650):
 * 1. All v1.2 GLES3 shaders (CuNNy-fast-DS 3-MRT, ArtCNN-C4F16-DS 4-MRT, Restore-S + MWSR,
 *    Soft MWSR, MWSR 1x, T1-Fast) compile, link, and execute with 0 GL errors and valid pixel output.
 * 2. Startup compile time (`prepare()`) stays well under VisualSrOnlyBridge's 1,500 ms latch.
 * 3. Per-frame GPU timing across 720p->1.5K and 1080p->1.5K/1x.
 * 4. Zero-stall double-buffered PBO readback + background `AutoSrSceneClassifier` end-to-end execution.
 */
@RunWith(AndroidJUnit4::class)
class VisualSrV12DeviceTest {

    private class OffscreenEgl(val width: Int, val height: Int) {
        val display: EGLDisplay = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        val context: EGLContext
        val surface: EGLSurface

        init {
            val ver = IntArray(2)
            assertTrue("eglInitialize", EGL14.eglInitialize(display, ver, 0, ver, 1))
            val cfgAttr = intArrayOf(
                EGL14.EGL_RED_SIZE, 8,
                EGL14.EGL_GREEN_SIZE, 8,
                EGL14.EGL_BLUE_SIZE, 8,
                EGL14.EGL_ALPHA_SIZE, 8,
                EGL14.EGL_RENDERABLE_TYPE, 0x0040, // EGL_OPENGL_ES3_BIT_KHR
                EGL14.EGL_SURFACE_TYPE, EGL14.EGL_PBUFFER_BIT,
                EGL14.EGL_NONE
            )
            val configs = arrayOfNulls<EGLConfig>(1)
            val num = IntArray(1)
            assertTrue("eglChooseConfig", EGL14.eglChooseConfig(display, cfgAttr, 0, configs, 0, 1, num, 0))
            assertTrue("num configs > 0", num[0] > 0)
            val ctxAttr = intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 3, EGL14.EGL_NONE)
            context = EGL14.eglCreateContext(display, configs[0], EGL14.EGL_NO_CONTEXT, ctxAttr, 0)
            assertTrue("eglCreateContext", context != EGL14.EGL_NO_CONTEXT)
            val surfAttr = intArrayOf(EGL14.EGL_WIDTH, width, EGL14.EGL_HEIGHT, height, EGL14.EGL_NONE)
            surface = EGL14.eglCreatePbufferSurface(display, configs[0], surfAttr, 0)
            assertTrue("eglCreatePbufferSurface", surface != EGL14.EGL_NO_SURFACE)
            assertTrue("eglMakeCurrent", EGL14.eglMakeCurrent(display, surface, surface, context))
        }

        fun release() {
            EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
            EGL14.eglDestroySurface(display, surface)
            EGL14.eglDestroyContext(display, context)
            EGL14.eglTerminate(display)
        }
    }

    private fun uploadSyntheticPatternToLr(pipeline: VisualSrGlPipeline, srcW: Int, srcH: Int) {
        assertTrue("bindExternalInputFbo", pipeline.bindExternalInputFbo(srcW, srcH))
        // Draw crisp synthetic split pattern (top bright sky + sharp dark horizontal/vertical line + gradient bottom)
        // directly into the currently bound LR FBO using glClear/glScissor so zero extra shaders are needed.
        GLES30.glEnable(GLES30.GL_SCISSOR_TEST)
        // Full background: medium warm sky (R=0.82, G=0.86, B=0.92)
        GLES30.glScissor(0, 0, srcW, srcH)
        GLES30.glClearColor(0.82f, 0.86f, 0.92f, 1.0f)
        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)
        // Bottom half: darker earth (R=0.22, G=0.30, B=0.25)
        GLES30.glScissor(0, 0, srcW, srcH / 2)
        GLES30.glClearColor(0.22f, 0.30f, 0.25f, 1.0f)
        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)
        // Sharp 3-pixel black anime ink line across the middle
        GLES30.glScissor(srcW / 8, srcH / 2 - 2, srcW * 3 / 4, 4)
        GLES30.glClearColor(0.04f, 0.04f, 0.06f, 1.0f)
        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)
        // Bright highlight bar on upper right
        GLES30.glScissor(srcW / 2, srcH * 3 / 4, srcW / 4, srcH / 8)
        GLES30.glClearColor(0.95f, 0.45f, 0.35f, 1.0f)
        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)
        GLES30.glDisable(GLES30.GL_SCISSOR_TEST)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
    }

    private fun readRgba(width: Int, height: Int): ByteArray {
        val buf = ByteBuffer.allocateDirect(width * height * 4).order(ByteOrder.nativeOrder())
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        GLES30.glReadPixels(0, 0, width, height, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, buf)
        val arr = ByteArray(width * height * 4)
        buf.get(arr)
        return arr
    }

    private fun assertValidOutputAndUpright(pixels: ByteArray, w: Int, h: Int, label: String) {
        // Upper region (y = 7/8 h in GL bottom-up) should stay bright sky (~0.82 -> ~209)
        // Lower region (y = 1/4 h in GL bottom-up) should stay darker earth (~0.22 -> ~56)
        fun sampleR(x: Int, y: Int): Int = pixels[(y * w + x) * 4].toInt() and 0xFF
        val topR = sampleR(w / 4, h * 7 / 8)
        val botR = sampleR(w / 4, h / 4)
        val midLineR = sampleR(w / 2, h / 2)
        val highlightR = sampleR(w * 5 / 8, h * 13 / 16)
        Log.i(TAG, "$label pixelCheck: topR=$topR botR=$botR midLineR=$midLineR highlightR=$highlightR")
        assertTrue("$label top region should stay bright (got $topR)", topR in 175..240)
        assertTrue("$label bottom region should stay dark earth (got $botR)", botR in 25..95)
        assertTrue("$label sharp center ink line should remain dark (got $midLineR)", midLineR < 65)
        assertTrue("$label upper-right coral bar should remain bright red (got $highlightR)", highlightR > 200)
    }

    private fun benchmarkPlan(
        label: String,
        config: VisualSrConfig,
        expectedPlan: VisualSrExecutionPlan,
        srcW: Int,
        srcH: Int,
        outW: Int,
        outH: Int
    ) {
        val egl = OffscreenEgl(outW, outH)
        try {
            val events = mutableListOf<String>()
            val pipeline = VisualSrGlPipeline(config) { ev, dt ->
                events += "$ev:$dt"
                Log.i(TAG, "[$label] $ev $dt")
            }
            val tPrep0 = System.nanoTime()
            assertTrue("$label prepare() failed", pipeline.prepare())
            val prepMs = (System.nanoTime() - tPrep0) / 1_000_000.0
            assertTrue("$label prepareMs=$prepMs exceeded 1500ms latch", prepMs < 1500.0)

            // Frame 0 triggers lazy shader compile if any
            val tFirst0 = System.nanoTime()
            uploadSyntheticPatternToLr(pipeline, srcW, srcH)
            assertTrue(
                "$label first frame failed",
                pipeline.renderCurrentLrToScreen(srcW, srcH, 1_000_000_000L, outW, outH)
            )
            GLES30.glFinish()
            val firstMs = (System.nanoTime() - tFirst0) / 1_000_000.0
            assertEquals("$label GL error after first frame", GLES30.GL_NO_ERROR, GLES30.glGetError())
            assertEquals("$label executed plan mismatch", expectedPlan, pipeline.lastExecutedPlan)

            // Warmup 3 frames, then time 10 steady-state frames (includes T1-Fast temporal stabilization).
            // Sync per frame via glFinish() to match real eglSwapBuffers pacing and avoid multi-frame command piling.
            var pts = 1_033_333_333L
            for (i in 0 until 3) {
                uploadSyntheticPatternToLr(pipeline, srcW, srcH)
                assertTrue(pipeline.renderCurrentLrToScreen(srcW, srcH, pts, outW, outH))
                GLES30.glFinish()
                pts += 33_333_333L
            }

            val runs = 10
            val t0 = System.nanoTime()
            for (i in 0 until runs) {
                uploadSyntheticPatternToLr(pipeline, srcW, srcH)
                assertTrue(pipeline.renderCurrentLrToScreen(srcW, srcH, pts, outW, outH))
                GLES30.glFinish()
                pts += 33_333_333L
            }
            val avgMs = (System.nanoTime() - t0) / 1_000_000.0 / runs
            assertEquals("$label GL error after benchmark", GLES30.GL_NO_ERROR, GLES30.glGetError())

            val pixels = readRgba(outW, outH)
            assertValidOutputAndUpright(pixels, outW, outH, label)
            Log.i(
                TAG,
                String.format(
                    Locale.US,
                    "BENCH %-24s | %dx%d->%dx%d | prepare=%.1fms first=%.1fms steady=%.2fms | plan=%s",
                    label, srcW, srcH, outW, outH, prepMs, firstMs, avgMs, pipeline.lastExecutedPlan
                )
            )
            pipeline.release()
            assertEquals("$label GL error after release", GLES30.GL_NO_ERROR, GLES30.glGetError())
        } finally {
            egl.release()
        }
    }

    @Test
    fun allV12ShadersCompileAndRenderWithoutGlErrors() {
        val balancedAnime = VisualSrConfig(enabled = true, mode = VisualSrMode.ANIME, qualityTier = VisualSrQualityTier.BALANCED)
        val qualityAnime = VisualSrConfig(enabled = true, mode = VisualSrMode.ANIME, qualityTier = VisualSrQualityTier.QUALITY)
        val live = VisualSrConfig(enabled = true, mode = VisualSrMode.LIVE)

        // 720p -> 1.5K (2168x1220)
        benchmarkPlan("CuNNy_720p_15k", balancedAnime, VisualSrExecutionPlan.UPSCALE_ANIME_CUNNY, 1280, 720, 2168, 1220)
        benchmarkPlan("ArtCNN_720p_15k", qualityAnime, VisualSrExecutionPlan.UPSCALE_ANIME_ARTCNN, 1280, 720, 2168, 1220)
        benchmarkPlan("MWSR_720p_15k", live, VisualSrExecutionPlan.UPSCALE_LIVE_MWSR, 1280, 720, 2168, 1220)

        // 1080p -> 1.5K (2168x1220)
        benchmarkPlan("RestoreMWSR_1080p_15k", balancedAnime, VisualSrExecutionPlan.ENHANCE_ANIME_MWSR, 1920, 1080, 2168, 1220)
        benchmarkPlan("MWSR_1080p_15k", live, VisualSrExecutionPlan.UPSCALE_LIVE_MWSR, 1920, 1080, 2168, 1220)

        // 1080p -> 1080p (1x)
        benchmarkPlan("Restore_1080p_1x", balancedAnime, VisualSrExecutionPlan.ENHANCE_ANIME_1X, 1920, 1080, 1920, 1080)
        benchmarkPlan("MWSR_1080p_1x", live, VisualSrExecutionPlan.ENHANCE_LIVE_MWSR_1X, 1920, 1080, 1920, 1080)

        // Near-1:1 1080p windows (0.95 <= scale < 1.10): verifies normalized UV sampling without border smearing or crop
        benchmarkPlan("MWSR_1080p_106x", live, VisualSrExecutionPlan.ENHANCE_LIVE_MWSR_1X, 1920, 1080, 2040, 1148)
        benchmarkPlan("MWSR_1080p_096x", live, VisualSrExecutionPlan.ENHANCE_LIVE_MWSR_1X, 1920, 1080, 1840, 1035)
        benchmarkPlan("Restore_1080p_106x", balancedAnime, VisualSrExecutionPlan.ENHANCE_ANIME_1X, 1920, 1080, 2040, 1148)
    }

    @Test
    fun passthroughReclaimsScratchAndSkipsClassifierCleanlyOnDevice() {
        val egl = OffscreenEgl(2168, 1220)
        try {
            val cfg = VisualSrConfig(enabled = true, mode = VisualSrMode.AUTO, qualityTier = VisualSrQualityTier.BALANCED)
            val pipeline = VisualSrGlPipeline(cfg) { ev, dt -> Log.i(TAG, "[Transition] $ev $dt") }
            assertTrue("Transition pipeline prepare() failed", pipeline.prepare())

            // Active SR frame at 720p -> 1.5K
            uploadSyntheticPatternToLr(pipeline, 1280, 720)
            assertTrue(pipeline.renderCurrentLrToScreen(1280, 720, 1_000_000_000L, 2168, 1220))
            assertEquals(VisualSrExecutionPlan.UPSCALE_LIVE_MWSR, pipeline.lastExecutedPlan)

            // Shrink to mini-window passthrough (720p -> 480x270): must keep GL error-free and not crash on recovery.
            uploadSyntheticPatternToLr(pipeline, 1280, 720)
            assertTrue(pipeline.renderCurrentLrToScreen(1280, 720, 1_033_333_333L, 480, 270))
            assertEquals(VisualSrExecutionPlan.PASSTHROUGH, pipeline.lastExecutedPlan)

            // Standby scratch reclaim + return to fullscreen 1.5K
            pipeline.releaseScratchTargets()
            uploadSyntheticPatternToLr(pipeline, 1280, 720)
            assertTrue(pipeline.renderCurrentLrToScreen(1280, 720, 1_066_666_666L, 2168, 1220))
            assertEquals(VisualSrExecutionPlan.UPSCALE_LIVE_MWSR, pipeline.lastExecutedPlan)
            assertEquals(GLES30.GL_NO_ERROR, GLES30.glGetError())

            pipeline.release()
            assertEquals(GLES30.GL_NO_ERROR, GLES30.glGetError())
        } finally {
            egl.release()
        }
    }

    @Test
    fun autoPboReadbackAndClassifierRunsEndToEndOnDevice() {
        // 1. Direct CPU latency benchmark + native NEON vs Kotlin numerical parity check on device SoC
        val tLoad0 = System.nanoTime()
        val cls = AutoSrSceneClassifier.loadBundled()
        val loadMs = (System.nanoTime() - tLoad0) / 1_000_000.0
        assertNotNull("AutoSrSceneClassifier.loadBundled() must succeed on device APK", cls)
        cls!!
        assertTrue("Expected ARM NEON native AutoSrClsNative to be available on device", AutoSrClsNative.isAvailable)
        val dummyRgba = ByteArray(256 * 144 * 4) { i -> ((i * 37) and 0xFF).toByte() }
        val nativePred = cls.classifyRgba(dummyRgba, 256, 144, flipVertical = true)
        val kotlinPred = try {
            AutoSrClsNative.setDisabledForTest(true)
            cls.classifyRgba(dummyRgba, 256, 144, flipVertical = true)
        } finally {
            AutoSrClsNative.setDisabledForTest(false)
        }
        val parityErr = maxOf(
            kotlin.math.abs(nativePred.probLive - kotlinPred.probLive),
            kotlin.math.abs(nativePred.probAnime - kotlinPred.probAnime),
            kotlin.math.abs(nativePred.probUi - kotlinPred.probUi)
        )
        assertTrue("Native NEON vs Kotlin parity error too large: $parityErr", parityErr < 1e-4f)
        // Warmup 2 runs + measure 10 runs
        repeat(2) { cls.classifyRgba(dummyRgba, 256, 144, flipVertical = true) }
        val tInf0 = System.nanoTime()
        repeat(10) { cls.classifyRgba(dummyRgba, 256, 144, flipVertical = true) }
        val cpuAvgMs = (System.nanoTime() - tInf0) / 1_000_000.0 / 10.0
        Log.i(
            TAG,
            String.format(
                Locale.US,
                "AUTO_CPU_BENCH native=%s load=%.1fms inferAvg=%.2fms parityErr=%.2e",
                AutoSrClsNative.isAvailable, loadMs, cpuAvgMs, parityErr
            )
        )
        assertTrue("Native NEON CPU inference should finish well within 100ms budget (got $cpuAvgMs ms)", cpuAvgMs < 100.0)

        // 2. Full GLES3 double-buffered PBO readback -> worker inference loop
        val egl = OffscreenEgl(1920, 1080)
        try {
            val cfg = VisualSrConfig(enabled = true, mode = VisualSrMode.AUTO, qualityTier = VisualSrQualityTier.BALANCED)
            val pipeline = VisualSrGlPipeline(cfg) { ev, dt -> Log.i(TAG, "[AutoE2E] $ev $dt") }
            assertTrue("Auto pipeline prepare() failed", pipeline.prepare())

            var pts = 1_000_000_000L
            val deadline = System.nanoTime() + 3_000_000_000L
            while (System.nanoTime() < deadline && pipeline.autoInferencesCompleted < 2L) {
                uploadSyntheticPatternToLr(pipeline, 1280, 720)
                assertTrue(pipeline.renderCurrentLrToScreen(1280, 720, pts, 1920, 1080))
                assertEquals("GL error during Auto PBO loop", GLES30.GL_NO_ERROR, GLES30.glGetError())
                pts += 33_333_333L
                Thread.sleep(35L)
            }
            Log.i(
                TAG,
                String.format(
                    Locale.US,
                    "AUTO_E2E inferences=%d lastMs=%.2f lastProb=%.3f active=%s",
                    pipeline.autoInferencesCompleted,
                    pipeline.autoLastInferenceMs,
                    pipeline.autoLastAnimeProb,
                    pipeline.activeModeLabel()
                )
            )
            assertTrue(
                "Expected >=2 async PBO classifications within 3s, got ${pipeline.autoInferencesCompleted}",
                pipeline.autoInferencesCompleted >= 2L
            )
            pipeline.release()
            assertEquals("GL error after Auto release", GLES30.GL_NO_ERROR, GLES30.glGetError())
        } finally {
            egl.release()
        }
    }

    companion object {
        private const val TAG = "VisualSrV12DeviceTest"
    }
}

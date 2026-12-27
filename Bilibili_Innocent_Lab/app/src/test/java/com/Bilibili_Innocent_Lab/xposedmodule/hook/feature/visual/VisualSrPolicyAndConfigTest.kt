// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.visual

import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.interpolation.FrameHostMediaSignals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class VisualSrPolicyAndConfigTest {

    @Test
    fun configParsesWireValuesAndDefaultsToAutoBalanced() {
        assertEquals(VisualSrMode.AUTO, VisualSrMode.fromWire(null))
        assertEquals(VisualSrMode.AUTO, VisualSrMode.fromWire("unknown"))
        assertEquals(VisualSrMode.AUTO, VisualSrMode.fromWire("auto"))
        assertEquals(VisualSrMode.ANIME, VisualSrMode.fromWire("ANIME"))
        assertEquals(VisualSrMode.LIVE, VisualSrMode.fromWire("LIVE"))

        assertEquals(VisualSrQualityTier.BALANCED, VisualSrQualityTier.fromWire(null))
        assertEquals(VisualSrQualityTier.BALANCED, VisualSrQualityTier.fromWire("unknown"))
        assertEquals(VisualSrQualityTier.BALANCED, VisualSrQualityTier.fromWire("balanced"))
        assertEquals(VisualSrQualityTier.QUALITY, VisualSrQualityTier.fromWire("QUALITY"))

        val defaultCfg = VisualSrConfig(enabled = true)
        assertEquals(VisualSrMode.AUTO, defaultCfg.mode)
        assertEquals(VisualSrQualityTier.BALANCED, defaultCfg.qualityTier)
        assertEquals(VisualAntiFlickerMode.STANDARD, defaultCfg.antiFlicker)
        assertTrue(defaultCfg.antiFlicker.enabled)
        assertTrue(defaultCfg.enhance1080p)
    }

    @Test
    fun mwsrSoftParamsAreFiniteAndWellBoundedAcrossDisplayScales() {
        val p720To15k = VisualSrMwsrParams.compute(1280, 720, 2168, 1220)
        assertTrue(p720To15k.kc.isFinite() && p720To15k.kc > 0.5f)
        assertTrue(p720To15k.kg.isFinite() && p720To15k.kg > 0.5f)
        assertTrue(p720To15k.kl.isFinite() && p720To15k.kl in 0.05f..0.40f)
        assertTrue(p720To15k.acrossX > 0f && p720To15k.acrossY > 0f)

        val stock = VisualSrMwsrParams.compute(1280, 720, 2168, 1220, kgScale = 1f, klScale = 1f)
        assertEquals(stock.kg * VisualSrMwsrParams.SOFT_KG_SCALE, p720To15k.kg, 1e-5f)
        assertEquals(stock.kl * VisualSrMwsrParams.SOFT_KL_SCALE, p720To15k.kl, 1e-5f)

        val p1080To15k = VisualSrMwsrParams.compute(1920, 1080, 2168, 1220)
        assertTrue(p1080To15k.kg > 0f && p1080To15k.kwc > 0f)
    }

    @Test
    fun upscaleThresholdTriggersOnlyWhenDisplayEnlargesSourceMeaningfully() {
        assertTrue(VisualSrPolicy.shouldUpscale(960, 540, 1920, 1080))
        assertTrue(VisualSrPolicy.shouldUpscale(1280, 720, 1920, 1080))
        assertTrue(VisualSrPolicy.shouldUpscale(1920, 1080, 2168, 1220))
        assertTrue(VisualSrPolicy.shouldUpscale(1920, 1080, 2560, 1440))
        // Portrait half-screen 720p -> 1080x608 (downscale 0.84x) must NOT upscale
        assertFalse(VisualSrPolicy.shouldUpscale(1280, 720, 1080, 608))
        // Native 1080p -> 1080p (1.0x), tiny <10% scale (1.05x), and 4K -> 1080p must pass through
        assertFalse(VisualSrPolicy.shouldUpscale(1920, 1080, 1920, 1080))
        assertFalse(VisualSrPolicy.shouldUpscale(1920, 1080, 2016, 1134))
        assertFalse(VisualSrPolicy.shouldUpscale(3840, 2160, 1920, 1080))
        assertFalse(VisualSrPolicy.shouldUpscale(32, 32, 1920, 1080))
        assertFalse(VisualSrPolicy.shouldUpscale(960, 540, 0, 0))
    }

    @Test
    fun resolvePlanRoutesV12EnginesAcrossResolutionsTiersAndAutoScenes() {
        // 1080p-class detector covers 16:9, cinema 2.4:1, 4:3, portrait 1080p; excludes <=900p and >=1440p/4K
        assertTrue(VisualSrPolicy.is1080pClassSource(1920, 1080))
        assertTrue(VisualSrPolicy.is1080pClassSource(1920, 800))
        assertTrue(VisualSrPolicy.is1080pClassSource(1440, 1080))
        assertTrue(VisualSrPolicy.is1080pClassSource(1080, 1920))
        assertFalse(VisualSrPolicy.is1080pClassSource(1600, 900))
        assertFalse(VisualSrPolicy.is1080pClassSource(1280, 720))
        assertFalse(VisualSrPolicy.is1080pClassSource(2560, 1440))
        assertFalse(VisualSrPolicy.is1080pClassSource(3840, 2160))

        val animeBalanced = VisualSrConfig(enabled = true, mode = VisualSrMode.ANIME, qualityTier = VisualSrQualityTier.BALANCED)
        val animeQuality = VisualSrConfig(enabled = true, mode = VisualSrMode.ANIME, qualityTier = VisualSrQualityTier.QUALITY)
        val liveCfg = VisualSrConfig(enabled = true, mode = VisualSrMode.LIVE)
        val autoBalanced = VisualSrConfig(enabled = true, mode = VisualSrMode.AUTO, qualityTier = VisualSrQualityTier.BALANCED)
        val autoQuality = VisualSrConfig(enabled = true, mode = VisualSrMode.AUTO, qualityTier = VisualSrQualityTier.QUALITY)

        // <=900p anime -> Balanced uses CuNNy-fast-DS, Quality uses ArtCNN-C4F16-DS
        assertEquals(VisualSrExecutionPlan.UPSCALE_ANIME_CUNNY, VisualSrPolicy.resolvePlan(1280, 720, 2168, 1220, animeBalanced))
        assertEquals(VisualSrExecutionPlan.UPSCALE_ANIME_CUNNY, VisualSrPolicy.resolvePlan(1600, 900, 2560, 1440, animeBalanced))
        assertEquals(VisualSrExecutionPlan.UPSCALE_ANIME_ARTCNN, VisualSrPolicy.resolvePlan(1280, 720, 2168, 1220, animeQuality))
        // AUTO defaults conservatively to LIVE until classifier confirms ANIME
        assertEquals(VisualSrExecutionPlan.UPSCALE_LIVE_MWSR, VisualSrPolicy.resolvePlan(1280, 720, 2168, 1220, autoBalanced))
        assertEquals(
            VisualSrExecutionPlan.UPSCALE_ANIME_CUNNY,
            VisualSrPolicy.resolvePlan(1280, 720, 2168, 1220, autoBalanced, VisualSrScene.ANIME)
        )
        assertEquals(
            VisualSrExecutionPlan.UPSCALE_ANIME_ARTCNN,
            VisualSrPolicy.resolvePlan(1280, 720, 2168, 1220, autoQuality, VisualSrScene.ANIME)
        )

        // <=1080p live -> 1-Pass soft MWSR
        assertEquals(VisualSrExecutionPlan.UPSCALE_LIVE_MWSR, VisualSrPolicy.resolvePlan(1280, 720, 2168, 1220, liveCfg))
        assertEquals(VisualSrExecutionPlan.UPSCALE_LIVE_MWSR, VisualSrPolicy.resolvePlan(1920, 1080, 2168, 1220, liveCfg))

        // 1080p on 1080p display -> Restore-S 1x (Anime) / MWSR 1x sharpen (Live)
        assertEquals(VisualSrExecutionPlan.ENHANCE_ANIME_1X, VisualSrPolicy.resolvePlan(1920, 1080, 1920, 1080, animeBalanced))
        assertEquals(VisualSrExecutionPlan.ENHANCE_LIVE_MWSR_1X, VisualSrPolicy.resolvePlan(1920, 1080, 1920, 1080, liveCfg))

        // 1080p on 1.5K & 2K display -> Restore-S + soft MWSR (Anime) / soft MWSR (Live)
        assertEquals(VisualSrExecutionPlan.ENHANCE_ANIME_MWSR, VisualSrPolicy.resolvePlan(1920, 1080, 2168, 1220, animeBalanced))
        assertEquals(VisualSrExecutionPlan.ENHANCE_ANIME_MWSR, VisualSrPolicy.resolvePlan(1920, 1080, 2560, 1440, animeQuality))

        // Portrait half-screen 1080p (downscale) stays passthrough
        assertEquals(VisualSrExecutionPlan.PASSTHROUGH, VisualSrPolicy.resolvePlan(1920, 1080, 1080, 608, animeBalanced))
        assertEquals(VisualSrExecutionPlan.PASSTHROUGH, VisualSrPolicy.resolvePlan(1920, 1080, 1080, 608, liveCfg))

        // 4K and 2K native streams stay zero-overhead passthrough across 1080p / 1.5K / 2K displays
        assertFalse(VisualSrPolicy.canActivateOnDisplay(3840, 2160, 1080, 2340, autoBalanced))
        assertFalse(VisualSrPolicy.canActivateOnDisplay(3840, 2160, 1220, 2712, animeBalanced))
        assertFalse(VisualSrPolicy.canActivateOnDisplay(3840, 2160, 1440, 3200, liveCfg))
        assertFalse(VisualSrPolicy.canActivateOnDisplay(2560, 1440, 1440, 3200, autoBalanced))
        // 1080p & 720p activate across 1080p / 1.5K / 2K displays
        assertTrue(VisualSrPolicy.canActivateOnDisplay(1920, 1080, 1080, 2340, autoBalanced))
        assertTrue(VisualSrPolicy.canActivateOnDisplay(1920, 1080, 1220, 2712, autoBalanced))
        assertTrue(VisualSrPolicy.canActivateOnDisplay(1920, 1080, 1440, 3200, liveCfg))
        assertTrue(VisualSrPolicy.canActivateOnDisplay(1280, 720, 1220, 2712, autoQuality))
    }

    @Test
    fun temporalHistoryResetsOnResizeSeekOrSceneGap() {
        assertFalse(
            VisualSrPolicy.shouldResetHistory(
                hasHistory = true,
                prevPtsNs = 1_000_000_000L,
                currPtsNs = 1_041_666_667L,
                prevSrcW = 960, prevSrcH = 540, srcW = 960, srcH = 540,
                prevOutW = 1920, prevOutH = 1080, outW = 1920, outH = 1080
            )
        )
        assertTrue(
            VisualSrPolicy.shouldResetHistory(
                hasHistory = false,
                prevPtsNs = 1_000_000_000L, currPtsNs = 1_041_666_667L,
                prevSrcW = 960, prevSrcH = 540, srcW = 960, srcH = 540,
                prevOutW = 1920, prevOutH = 1080, outW = 1920, outH = 1080
            )
        )
        assertTrue(
            VisualSrPolicy.shouldResetHistory(
                hasHistory = true,
                prevPtsNs = 1_000_000_000L, currPtsNs = 1_041_666_667L,
                prevSrcW = 960, prevSrcH = 540, srcW = 960, srcH = 540,
                prevOutW = 1080, prevOutH = 608, outW = 1920, outH = 1080
            )
        )
        assertTrue(
            VisualSrPolicy.shouldResetHistory(
                hasHistory = true,
                prevPtsNs = 5_000_000_000L, currPtsNs = 2_000_000_000L,
                prevSrcW = 960, prevSrcH = 540, srcW = 960, srcH = 540,
                prevOutW = 1920, prevOutH = 1080, outW = 1920, outH = 1080
            )
        )
        assertTrue(
            VisualSrPolicy.shouldResetHistory(
                hasHistory = true,
                prevPtsNs = 1_000_000_000L, currPtsNs = 1_400_000_000L,
                prevSrcW = 960, prevSrcH = 540, srcW = 960, srcH = 540,
                prevOutW = 1920, prevOutH = 1080, outW = 1920, outH = 1080
            )
        )
    }

    @Test
    fun streamEligibilityProtectsHdrAndDrmContent() {
        val sdr = FrameHostMediaSignals.signal(
            FrameHostMediaSignals.Values(colorStandard = 1, colorTransfer = 3)
        )
        val hdrPq = FrameHostMediaSignals.signal(
            FrameHostMediaSignals.Values(colorStandard = 6, colorTransfer = 6)
        )
        assertTrue(VisualSrPolicy.isStreamEligible(sdr, sdr, protectedContent = false, secureDecoder = false, tunneled = false))
        assertFalse(VisualSrPolicy.isStreamEligible(hdrPq, hdrPq, protectedContent = false, secureDecoder = false, tunneled = false))
        assertFalse(VisualSrPolicy.isStreamEligible(sdr, sdr, protectedContent = true, secureDecoder = false, tunneled = false))
        assertFalse(VisualSrPolicy.isStreamEligible(sdr, sdr, protectedContent = false, secureDecoder = true, tunneled = false))
        assertFalse(VisualSrPolicy.isStreamEligible(sdr, sdr, protectedContent = false, secureDecoder = false, tunneled = true))
    }

    @Test
    fun surfaceTextureTargetExtentCapsAt2xAndDisplayBoundsAndSkipsNative() {
        assertEquals(1712 to 960, VisualSrPolicy.surfaceTextureTargetExtent(856, 480, 1080, 2340))
        assertEquals(1920 to 1080, VisualSrPolicy.surfaceTextureTargetExtent(960, 540, 1080, 2340))
        assertEquals(1920 to 1080, VisualSrPolicy.surfaceTextureTargetExtent(1280, 720, 1080, 2340))
        assertEquals(1920 to 1080, VisualSrPolicy.surfaceTextureTargetExtent(1920, 1080, 1080, 2340))
        assertEquals(2168 to 1220, VisualSrPolicy.surfaceTextureTargetExtent(1920, 1080, 1220, 2712))
        assertEquals(2560 to 1440, VisualSrPolicy.surfaceTextureTargetExtent(1920, 1080, 1440, 3200))
        assertNull(VisualSrPolicy.surfaceTextureTargetExtent(3840, 2160, 1080, 2340))
        assertNull(VisualSrPolicy.surfaceTextureTargetExtent(3840, 2160, 1440, 3200))
        assertEquals(960 to 1712, VisualSrPolicy.surfaceTextureTargetExtent(480, 856, 1080, 2340))
        assertEquals(1080 to 1920, VisualSrPolicy.surfaceTextureTargetExtent(720, 1280, 1080, 2340))
    }

    @Test
    fun aspectAlignmentDetectsPortraitSurfaceTextureReset() {
        assertTrue(VisualSrPolicy.isAspectAligned(852, 480, 1704, 960))
        assertTrue(VisualSrPolicy.isAspectAligned(1280, 720, 1920, 1080))
        assertFalse(VisualSrPolicy.isAspectAligned(852, 480, 1080, 2250))
        assertFalse(VisualSrPolicy.isAspectAligned(852, 480, 0, 960))
    }

    @Test
    fun streamEligibilityHandlesUnknownDisplayBoundsDeferredHdrAndRuntimeChecks() {
        val cfg = VisualSrConfig(enabled = true)
        val sdr = FrameHostMediaSignals.Values(colorStandard = 1, colorTransfer = 3)
        val unknownColor = FrameHostMediaSignals.Values()
        val hdrPq = FrameHostMediaSignals.Values(colorStandard = 6, colorTransfer = 6)

        // When displayBounds is unknown, >=1440p/4K (landscape or portrait) must still be rejected as NATIVE_EXTENT.
        assertEquals(
            VisualStreamEligibility.AttachDecision.NATIVE_EXTENT,
            VisualStreamEligibility.evaluateAttach(
                configured = sdr, decoded = sdr, width = 3840, height = 2160,
                displayBounds = null, protectedContent = false, secureDecoder = false, tunneled = false,
                config = cfg, hasOutputFormat = true
            )
        )
        assertEquals(
            VisualStreamEligibility.AttachDecision.NATIVE_EXTENT,
            VisualStreamEligibility.evaluateAttach(
                configured = sdr, decoded = sdr, width = 2160, height = 3840,
                displayBounds = null, protectedContent = false, secureDecoder = false, tunneled = false,
                config = cfg, hasOutputFormat = true
            )
        )
        assertEquals(
            VisualStreamEligibility.AttachDecision.NATIVE_EXTENT,
            VisualStreamEligibility.evaluateAttach(
                configured = sdr, decoded = sdr, width = 2560, height = 1440,
                displayBounds = null, protectedContent = false, secureDecoder = false, tunneled = false,
                config = cfg, hasOutputFormat = true
            )
        )
        // Missing outputFormat + unknown color/bit-depth defers briefly to prevent 1-frame SDR hijack on HDR streams.
        assertEquals(
            VisualStreamEligibility.AttachDecision.WAIT_FOR_MEDIA,
            VisualStreamEligibility.evaluateAttach(
                configured = unknownColor, decoded = null, width = 1920, height = 1080,
                displayBounds = 1220 to 2712, protectedContent = false, secureDecoder = false, tunneled = false,
                config = cfg, hasOutputFormat = false
            )
        )
        assertEquals(
            VisualStreamEligibility.AttachDecision.ELIGIBLE,
            VisualStreamEligibility.evaluateAttach(
                configured = sdr, decoded = null, width = 1280, height = 720,
                displayBounds = null, protectedContent = false, secureDecoder = false, tunneled = false,
                config = cfg, hasOutputFormat = false
            )
        )
        assertEquals(
            VisualStreamEligibility.AttachDecision.INELIGIBLE_STREAM,
            VisualStreamEligibility.evaluateAttach(
                configured = unknownColor, decoded = hdrPq, width = 1920, height = 1080,
                displayBounds = 1220 to 2712, protectedContent = false, secureDecoder = false, tunneled = false,
                config = cfg, hasOutputFormat = true
            )
        )
        assertTrue(
            VisualStreamEligibility.isRuntimeEligible(
                configuredSource = sdr, input = null, output = sdr,
                protectedContent = false, secureDecoder = false, tunneled = false, codecName = "c2.qti.avc.decoder"
            )
        )
        assertFalse(
            VisualStreamEligibility.isRuntimeEligible(
                configuredSource = sdr, input = null, output = sdr,
                protectedContent = false, secureDecoder = false, tunneled = false, codecName = "c2.qti.avc.decoder.secure"
            )
        )
        assertFalse(
            VisualStreamEligibility.isRuntimeEligible(
                configuredSource = sdr, input = null, output = hdrPq,
                protectedContent = false, secureDecoder = false, tunneled = false, codecName = "c2.qti.hevc.decoder"
            )
        )
    }

    @Test
    fun surfaceTextureSizerDetectsBothAspectMismatchAndNativeReset() {
        // Portrait window overwrite (non-aspect-aligned) must reapply.
        assertTrue(
            VisualSurfaceTextureSizer.shouldReapplyAfterHostResize(
                srcWidth = 852, srcHeight = 480, actualWidth = 1080, actualHeight = 2250,
                displayBounds = 1080 to 2340, enhance1080p = true
            )
        )
        // Host render thread resetting 720p back to native 1280x720 on a 1080p display must reapply SR target.
        assertTrue(
            VisualSurfaceTextureSizer.shouldReapplyAfterHostResize(
                srcWidth = 1280, srcHeight = 720, actualWidth = 1280, actualHeight = 720,
                displayBounds = 1080 to 2340, enhance1080p = true
            )
        )
        // Already at upscaled SR target (1920x1080) -> no reapply needed.
        assertFalse(
            VisualSurfaceTextureSizer.shouldReapplyAfterHostResize(
                srcWidth = 1280, srcHeight = 720, actualWidth = 1920, actualHeight = 1080,
                displayBounds = 1080 to 2340, enhance1080p = true
            )
        )
        // 1080p on 1080p display where target == native 1080p -> no reapply loop.
        assertFalse(
            VisualSurfaceTextureSizer.shouldReapplyAfterHostResize(
                srcWidth = 1920, srcHeight = 1080, actualWidth = 1920, actualHeight = 1080,
                displayBounds = 1080 to 2340, enhance1080p = true
            )
        )
        // Exact GL extension tokenization rejects substring false positives.
        val exts = VisualSrGlPipeline.parseExtensions("GL_OES_EGL_image_external GL_EXT_color_buffer_float_fake")
        assertTrue("GL_OES_EGL_image_external" in exts)
        assertFalse("GL_OES_EGL_image_external_essl3" in exts)
        assertFalse("GL_EXT_color_buffer_float" in exts)
    }

    @Test
    fun bundledAnimeShadersDecompressVerifyIntegrityAndCoreShadersAreWellFormed() {
        val bundled = VisualSrAnimeShaderBundle.loadAllOrNull()
        assertNotNull("Expected bil_sr/anime_shaders.bin.gz to load on JVM classpath", bundled)
        assertEquals(VisualSrAnimeShaderBundle.EXPECTED_ENTRY_COUNT, bundled!!.size)
        // Tampered payload must fail SHA-256 verification.
        assertThrows(IllegalArgumentException::class.java) {
            VisualSrAnimeShaderBundle.parseAndVerify(ByteArray(32))
        }

        val fragmentShaders = listOf(
            VisualSrShaders.OES_TO_2D_FRAG,
            VisualSrShaders.BLIT_2D_FRAG,
            VisualSrShaders.MWSR_UP_FRAG,
            VisualSrShaders.MWSR_SHARPEN_1X_FRAG,
            VisualSrShaders.T1_FAST_ANTI_FLICKER_FRAG,
            VisualSrCunnyShaders.PASS_0_IN,
            VisualSrCunnyShaders.PASS_1_CONV1,
            VisualSrCunnyShaders.PASS_2_CONV2,
            VisualSrCunnyShaders.PASS_3_OUT,
            VisualSrCunnyShaders.PASS_4_DEPTH_TO_SPACE,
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
            VisualSrArtCnnShaders.PASS_7_DEPTH_TO_SPACE,
            VisualSrAnime4kShaders.RESTORE_PASS_0_CONV0,
            VisualSrAnime4kShaders.RESTORE_PASS_1_CONV1,
            VisualSrAnime4kShaders.RESTORE_PASS_2_CONV2,
            VisualSrAnime4kShaders.CLAMP_HIGHLIGHTS_H,
            VisualSrAnime4kShaders.RESTORE_PASS_3_CONV3_CLAMP
        )
        assertTrue(VisualSrShaders.FULLSCREEN_VERT.trimStart().startsWith("#version 300 es"))
        assertTrue(VisualSrShaders.FULLSCREEN_VERT.contains("void main()"))
        assertTrue(VisualSrShaders.FULLSCREEN_VERT_ESSL1.trimStart().startsWith("#version 100"))
        assertTrue(VisualSrShaders.OES_TO_2D_FRAG_ESSL1.trimStart().startsWith("#version 100"))
        assertTrue(VisualSrShaders.OES_TO_2D_FRAG_ESSL1.contains("GL_OES_EGL_image_external"))
        fragmentShaders.forEach { frag ->
            assertTrue("Missing #version 300 es", frag.trimStart().startsWith("#version 300 es"))
            assertTrue("Missing void main()", frag.contains("void main()"))
            assertTrue("Fragment shader should use mediump FP16 compute", frag.contains("precision mediump float;"))
            assertTrue("Fragment shader should keep highp UV", frag.contains("in highp vec2 v_uv;"))
        }
        // Verify upright GL FBO orientation in CuNNy, ArtCNN, and Anime4K Restore passes
        assertTrue(VisualSrCunnyShaders.PASS_4_DEPTH_TO_SPACE.contains("((c.y & 1) == 1) ? feat.xy : feat.zw"))
        assertTrue(VisualSrArtCnnShaders.PASS_7_DEPTH_TO_SPACE.contains("((c.y & 1) == 1) ? feat.xy : feat.zw"))
        listOf(
            VisualSrAnime4kShaders.RESTORE_PASS_0_CONV0,
            VisualSrAnime4kShaders.RESTORE_PASS_1_CONV1,
            VisualSrAnime4kShaders.RESTORE_PASS_2_CONV2,
            VisualSrAnime4kShaders.RESTORE_PASS_3_CONV3_CLAMP
        ).forEach { pass ->
            assertTrue("Anime4K pass must negate y_off for GL upright FBO", pass.contains("vec2(x_off, -(y_off))"))
            assertFalse("Anime4K pass must not keep unflipped mpv y_off", pass.contains("vec2(x_off, y_off)"))
        }
        // Verify MWSR 1x sharpen uses normalized v_uv + u_src_pt (never raw gl_FragCoord.xy texelFetch)
        assertTrue(VisualSrShaders.MWSR_SHARPEN_1X_FRAG.contains("uniform highp vec2 u_src_pt;"))
        assertFalse(VisualSrShaders.MWSR_SHARPEN_1X_FRAG.contains("gl_FragCoord"))
        // Verify MWSR up keeps highp luma & gradient normalization
        assertTrue(VisualSrShaders.MWSR_UP_FRAG.contains("const highp vec3 MWSR_LUMA"))
        assertTrue(VisualSrShaders.MWSR_UP_FRAG.contains("highp vec3 rMh = rM;"))
        assertTrue(VisualSrShaders.MWSR_UP_FRAG.contains("highp float g2 = dot(gM, gM);"))
        assertTrue(VisualSrShaders.MWSR_UP_FRAG.contains("textureLod"))
    }
}

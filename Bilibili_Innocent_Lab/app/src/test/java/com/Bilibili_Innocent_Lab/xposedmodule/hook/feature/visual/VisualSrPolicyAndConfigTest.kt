// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.visual

import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.interpolation.FrameHostMediaSignals
import com.bilab.plugin.api.spi.VisualCapabilityKind
import com.bilab.plugin.api.spi.VisualCostTier
import com.bilab.plugin.api.spi.VisualEngineDescriptor
import com.bilab.plugin.api.spi.VisualSceneTag
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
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
    fun registryMergesBuiltInAndPluginEnginesWithCoreFallback() {
        val pluginSr = VisualEngineDescriptor(
            engineId = "plugin.sr.mobile_tiny",
            displayName = "Mobile AI SR",
            capabilityKind = VisualCapabilityKind.SR,
            sceneTags = setOf(VisualSceneTag.ANIME),
            costTier = VisualCostTier.MEDIUM,
            pluginId = "com.bilab.plugin.visual.sr"
        )
        val merged = VisualEnhancementRegistry.merge(
            listOf(pluginSr) + VisualEnhancementRegistry.pluginVfiDescriptors(qcomAvailable = true, rifeAvailable = true)
        )
        assertEquals(pluginSr, VisualEnhancementRegistry.resolveOrFallback("plugin.sr.mobile_tiny", VisualCapabilityKind.SR, merged))

        val coreOnly = VisualEnhancementRegistry.merge(emptyList())
        val fallback = VisualEnhancementRegistry.resolveOrFallback("plugin.sr.mobile_tiny", VisualCapabilityKind.SR, coreOnly)
        assertNotNull(fallback)
        assertTrue(fallback!!.isBuiltIn)
        assertEquals(VisualEnhancementRegistry.ENGINE_CORE_SR_CUNNY_DS, fallback.engineId)
    }

    @Test
    fun embeddedV12Gles300ShadersAreWellFormedAndUseMediumpCompute() {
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
        fragmentShaders.forEach { frag ->
            assertTrue("Missing #version 300 es", frag.trimStart().startsWith("#version 300 es"))
            assertTrue("Missing void main()", frag.contains("void main()"))
            assertTrue("Fragment shader should use mediump FP16 compute", frag.contains("precision mediump float;"))
            assertTrue("Fragment shader should keep highp UV", frag.contains("in highp vec2 v_uv;"))
        }
        // Verify upright GL FBO orientation in both CuNNy and ArtCNN depth-to-space passes
        assertTrue(VisualSrCunnyShaders.PASS_4_DEPTH_TO_SPACE.contains("((c.y & 1) == 1) ? feat.xy : feat.zw"))
        assertTrue(VisualSrArtCnnShaders.PASS_7_DEPTH_TO_SPACE.contains("((c.y & 1) == 1) ? feat.xy : feat.zw"))
        // Verify MWSR keeps highp gradient normalization to prevent FP16 subnormal flush-to-zero
        assertTrue(VisualSrShaders.MWSR_UP_FRAG.contains("highp float g2 = dot(gM, gM);"))
        assertTrue(VisualSrShaders.MWSR_UP_FRAG.contains("textureLod"))
    }
}

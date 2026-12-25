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
    fun configParsesWireValuesAndMapsRcasSharpnessSafely() {
        assertEquals(VisualSrMode.ANIME, VisualSrMode.fromWire(null))
        assertEquals(VisualSrMode.ANIME, VisualSrMode.fromWire("unknown"))
        assertEquals(VisualSrMode.LIVE, VisualSrMode.fromWire("LIVE"))

        assertEquals(VisualAntiFlickerMode.STANDARD, VisualAntiFlickerMode.fromWire(null))
        assertEquals(VisualAntiFlickerMode.OFF, VisualAntiFlickerMode.fromWire("off"))
        assertEquals(VisualAntiFlickerMode.STRONG, VisualAntiFlickerMode.fromWire("strong"))
        assertFalse(VisualAntiFlickerMode.OFF.enabled)
        assertTrue(VisualAntiFlickerMode.STANDARD.enabled)
        assertTrue(VisualAntiFlickerMode.STRONG.enabled)

        val easuOnly = VisualSrConfig(enabled = true, mode = VisualSrMode.LIVE, sharpness = 0)
        assertFalse(easuOnly.rcasEnabled)
        assertEquals(0f, easuOnly.rcasLobeScale(), 1e-5f)

        val defaultSoft = VisualSrConfig(enabled = true, mode = VisualSrMode.LIVE, sharpness = 35)
        assertTrue(defaultSoft.rcasEnabled)
        assertTrue(defaultSoft.rcasLobeScale() in 0.40f..0.50f)

        val maxSharp = VisualSrConfig(enabled = true, mode = VisualSrMode.LIVE, sharpness = 999)
        assertEquals(100, maxSharp.clampedSharpness)
        assertEquals(0.87055f, maxSharp.rcasLobeScale(), 1e-4f)

        val animeIgnoresRcas = VisualSrConfig(enabled = true, mode = VisualSrMode.ANIME, sharpness = 80)
        assertFalse(animeIgnoresRcas.rcasEnabled)
    }

    @Test
    fun upscaleThresholdTriggersOnlyWhenDisplayEnlargesSourceMeaningfully() {
        // 540p -> 1080p (2.0x) and 720p -> 1080p (1.5x) should upscale
        assertTrue(VisualSrPolicy.shouldUpscale(960, 540, 1920, 1080))
        assertTrue(VisualSrPolicy.shouldUpscale(1280, 720, 1920, 1080))
        // Portrait half-screen 720p -> 1080x608 (downscale 0.84x) must NOT upscale
        assertFalse(VisualSrPolicy.shouldUpscale(1280, 720, 1080, 608))
        // Native 1080p -> 1080p (1.0x) and 4K -> 1080p must pass through
        assertFalse(VisualSrPolicy.shouldUpscale(1920, 1080, 1920, 1080))
        assertFalse(VisualSrPolicy.shouldUpscale(3840, 2160, 1920, 1080))
        // Tiny/invalid extents rejected
        assertFalse(VisualSrPolicy.shouldUpscale(32, 32, 1920, 1080))
        assertFalse(VisualSrPolicy.shouldUpscale(960, 540, 0, 0))
    }

    @Test
    fun temporalHistoryResetsOnResizeSeekOrSceneGap() {
        // Normal consecutive 24fps frame (~41.6 ms gap) keeps history
        assertFalse(
            VisualSrPolicy.shouldResetHistory(
                hasHistory = true,
                prevPtsNs = 1_000_000_000L,
                currPtsNs = 1_041_666_667L,
                prevSrcW = 960, prevSrcH = 540, srcW = 960, srcH = 540,
                prevOutW = 1920, prevOutH = 1080, outW = 1920, outH = 1080
            )
        )
        // First frame resets
        assertTrue(
            VisualSrPolicy.shouldResetHistory(
                hasHistory = false,
                prevPtsNs = 1_000_000_000L, currPtsNs = 1_041_666_667L,
                prevSrcW = 960, prevSrcH = 540, srcW = 960, srcH = 540,
                prevOutW = 1920, prevOutH = 1080, outW = 1920, outH = 1080
            )
        )
        // Window resize (portrait -> fullscreen) resets
        assertTrue(
            VisualSrPolicy.shouldResetHistory(
                hasHistory = true,
                prevPtsNs = 1_000_000_000L, currPtsNs = 1_041_666_667L,
                prevSrcW = 960, prevSrcH = 540, srcW = 960, srcH = 540,
                prevOutW = 1080, prevOutH = 608, outW = 1920, outH = 1080
            )
        )
        // Backward seek resets
        assertTrue(
            VisualSrPolicy.shouldResetHistory(
                hasHistory = true,
                prevPtsNs = 5_000_000_000L, currPtsNs = 2_000_000_000L,
                prevSrcW = 960, prevSrcH = 540, srcW = 960, srcH = 540,
                prevOutW = 1920, prevOutH = 1080, outW = 1920, outH = 1080
            )
        )
        // > 250 ms gap (pause / forward seek) resets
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
            FrameHostMediaSignals.Values(colorStandard = 1 /* BT709 */, colorTransfer = 3 /* SDR_VIDEO */)
        )
        val hdrPq = FrameHostMediaSignals.signal(
            FrameHostMediaSignals.Values(colorStandard = 6 /* BT2020 */, colorTransfer = 6 /* ST2084 */)
        )
        assertTrue(VisualSrPolicy.isStreamEligible(sdr, sdr, protectedContent = false, secureDecoder = false, tunneled = false))
        assertFalse(VisualSrPolicy.isStreamEligible(hdrPq, hdrPq, protectedContent = false, secureDecoder = false, tunneled = false))
        assertFalse(VisualSrPolicy.isStreamEligible(sdr, sdr, protectedContent = true, secureDecoder = false, tunneled = false))
        assertFalse(VisualSrPolicy.isStreamEligible(sdr, sdr, protectedContent = false, secureDecoder = true, tunneled = false))
        assertFalse(VisualSrPolicy.isStreamEligible(sdr, sdr, protectedContent = false, secureDecoder = false, tunneled = true))
    }

    @Test
    fun surfaceTextureTargetExtentCapsAt2xAndDisplayBoundsAndSkipsNative() {
        // 480p on 1080x2340 display -> exact 2x (1712x960)
        assertEquals(1712 to 960, VisualSrPolicy.surfaceTextureTargetExtent(856, 480, 1080, 2340))
        // 540p -> exact 2x (1920x1080)
        assertEquals(1920 to 1080, VisualSrPolicy.surfaceTextureTargetExtent(960, 540, 1080, 2340))
        // 720p -> capped to 1080p height preserving 16:9 (1920x1080)
        assertEquals(1920 to 1080, VisualSrPolicy.surfaceTextureTargetExtent(1280, 720, 1080, 2340))
        // 1080p on 1080x2340 -> native passthrough (null, zero GPU overhead)
        assertNull(VisualSrPolicy.surfaceTextureTargetExtent(1920, 1080, 1080, 2340))
        // 4K -> native passthrough (null)
        assertNull(VisualSrPolicy.surfaceTextureTargetExtent(3840, 2160, 1080, 2340))
        // Portrait 480x856 -> 960x1712
        assertEquals(960 to 1712, VisualSrPolicy.surfaceTextureTargetExtent(480, 856, 1080, 2340))
        // Portrait 720x1280 -> 1080x1920
        assertEquals(1080 to 1920, VisualSrPolicy.surfaceTextureTargetExtent(720, 1280, 1080, 2340))
    }

    @Test
    fun aspectAlignmentDetectsPortraitSurfaceTextureReset() {
        assertTrue(VisualSrPolicy.isAspectAligned(852, 480, 1704, 960))
        assertTrue(VisualSrPolicy.isAspectAligned(1280, 720, 1920, 1080))
        // Host resetting landscape SurfaceTexture to full portrait screen extent (1080x2250) must be flagged.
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

        // When plugin is uninstalled/disabled, saved plugin engineId gracefully falls back to built-in core SR
        val coreOnly = VisualEnhancementRegistry.merge(emptyList())
        val fallback = VisualEnhancementRegistry.resolveOrFallback("plugin.sr.mobile_tiny", VisualCapabilityKind.SR, coreOnly)
        assertNotNull(fallback)
        assertTrue(fallback!!.isBuiltIn)
        assertEquals(VisualEnhancementRegistry.ENGINE_CORE_SR_ANIME4K_S, fallback.engineId)
    }

    @Test
    fun embeddedGles300ShadersAreWellFormedAndUseMediumpCompute() {
        val allShaders = listOf(
            VisualSrShaders.FULLSCREEN_VERT,
            VisualSrShaders.OES_TO_2D_FRAG,
            VisualSrShaders.BLIT_2D_FRAG,
            VisualSrShaders.FSR1_EASU_FRAG,
            VisualSrShaders.FSR1_RCAS_FRAG,
            VisualSrShaders.T1_FAST_ANTI_FLICKER_FRAG,
            VisualSrAnime4kShaders.PASS_0_CONV0,
            VisualSrAnime4kShaders.PASS_1_CONV1,
            VisualSrAnime4kShaders.PASS_2_CONV2,
            VisualSrAnime4kShaders.PASS_3_CONV3,
            VisualSrAnime4kShaders.PASS_4_DEPTH_TO_SPACE
        )
        allShaders.forEach { src ->
            assertTrue("Missing #version 300 es", src.trimStart().startsWith("#version 300 es"))
            assertTrue("Missing void main()", src.contains("void main()"))
        }
        // Every fragment shader uses mediump FP16 compute with highp UV coordinates
        allShaders.drop(1).forEach { frag ->
            assertTrue("Fragment shader should use mediump FP16 compute", frag.contains("precision mediump float;"))
            assertTrue("Fragment shader should keep highp UV", frag.contains("in highp vec2 v_uv;"))
        }
    }
}

// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.visual

import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.interpolation.FrameMediaPolicy
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.interpolation.FrameQcomEgl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VisualHdrPolicyAndConfigTest {

    @Test
    fun scopeAndStrengthWireParsingAndDefaultsStaySafe() {
        assertFalse(VisualHdrConfig().enabled)
        assertFalse(VisualHdrConfig.DISABLED.enabled)
        assertEquals(VisualHdrScope.FULLSCREEN_ONLY, VisualHdrScope.fromWire(null))
        assertEquals(VisualHdrScope.FULLSCREEN_ONLY, VisualHdrScope.fromWire("unknown"))
        assertEquals(VisualHdrScope.ALL, VisualHdrScope.fromWire("all"))
        assertEquals(VisualHdrScope.ALL, VisualHdrScope.fromWire(" ALL "))

        assertEquals(VisualHdrStrength.STANDARD, VisualHdrStrength.fromWire(null))
        assertEquals(VisualHdrStrength.STANDARD, VisualHdrStrength.fromWire("invalid"))
        assertEquals(VisualHdrStrength.GENTLE, VisualHdrStrength.fromWire("gentle"))
        assertEquals(VisualHdrStrength.VIVID, VisualHdrStrength.fromWire("VIVID"))

        assertEquals(setOf("fullscreen", "all"), VisualHdrScope.ALLOWED_STORAGE_VALUES)
        assertEquals(setOf("gentle", "standard", "vivid"), VisualHdrStrength.ALLOWED_STORAGE_VALUES)
    }

    @Test
    fun fullscreenExtentCoversAspectRatiosAndRejectsLandscapePipAndHalfScreen() {
        // Landscape fullscreen: 16:9, 4:3, 21:9, and vertical 9:16 letterboxed fullscreen
        assertTrue(VisualHdrPolicy.isFullscreenExtent(1920, 1080, 2400, 1080, isLandscapeDisplay = true))
        assertTrue(VisualHdrPolicy.isFullscreenExtent(1440, 1080, 2400, 1080, isLandscapeDisplay = true))
        assertTrue(VisualHdrPolicy.isFullscreenExtent(2400, 1028, 2400, 1080, isLandscapeDisplay = true))
        assertTrue(VisualHdrPolicy.isFullscreenExtent(608, 1080, 2400, 1080, isLandscapeDisplay = true))

        // Negative: landscape PiP / floating mini-window / split-screen tile must NOT trigger fullscreen HDR
        assertFalse(VisualHdrPolicy.isFullscreenExtent(480, 270, 2400, 1080, isLandscapeDisplay = true))
        assertFalse(VisualHdrPolicy.isFullscreenExtent(800, 450, 2400, 1080, isLandscapeDisplay = true))
        assertFalse(VisualHdrPolicy.isFullscreenExtent(1180, 540, 2400, 1080, isLandscapeDisplay = true))

        // Portrait fullscreen vs half-screen vs vertical mini PiP
        assertTrue(VisualHdrPolicy.isFullscreenExtent(1080, 1920, 1080, 2400, isLandscapeDisplay = false))
        assertFalse(VisualHdrPolicy.isFullscreenExtent(1080, 608, 1080, 2400, isLandscapeDisplay = false))
        assertFalse(VisualHdrPolicy.isFullscreenExtent(360, 640, 1080, 2400, isLandscapeDisplay = false))

        // Degenerate dimensions
        assertFalse(VisualHdrPolicy.isFullscreenExtent(0, 1080, 2400, 1080, isLandscapeDisplay = true))
        assertFalse(VisualHdrPolicy.isFullscreenExtent(1920, -1, 2400, 1080, isLandscapeDisplay = true))
    }

    @Test
    fun boostHeadroomAndHlgAnchorClampSafelyAcrossEdgeInputs() {
        val disabled = VisualHdrConfig.DISABLED
        assertEquals(0f, VisualHdrPolicy.effectiveBoost(disabled, isFullscreen = true), 1e-6f)
        assertEquals(1.0f, VisualHdrPolicy.desiredHeadroom(disabled, isFullscreen = true), 1e-6f)

        val fsOnlyGentle = VisualHdrConfig(enabled = true, scope = VisualHdrScope.FULLSCREEN_ONLY, strength = VisualHdrStrength.GENTLE)
        assertEquals(0f, VisualHdrPolicy.effectiveBoost(fsOnlyGentle, isFullscreen = false), 1e-6f)
        assertEquals(1.0f, VisualHdrPolicy.desiredHeadroom(fsOnlyGentle, isFullscreen = false), 1e-6f)

        // Regression test: GENTLE half-screen at zero brightness must taper down to 1.20f, NOT clamp up to 1.25f.
        val allGentle = VisualHdrConfig(enabled = true, scope = VisualHdrScope.ALL, strength = VisualHdrStrength.GENTLE)
        val reducedGentle = VisualHdrPolicy.desiredHeadroom(allGentle, isFullscreen = false, screenBrightness01 = 0f)
        assertEquals(1.20f, reducedGentle, 1e-4f)
        assertTrue(reducedGentle <= allGentle.strength.halfScreenHeadroom)

        val vividFs = VisualHdrConfig(enabled = true, scope = VisualHdrScope.FULLSCREEN_ONLY, strength = VisualHdrStrength.VIVID)
        assertEquals(1.35f, VisualHdrPolicy.effectiveBoost(vividFs, isFullscreen = true, screenBrightness01 = 0.5f, hdrSdrRatio = 4.0f), 1e-5f)
        assertEquals(1.35f, VisualHdrPolicy.effectiveBoost(vividFs, isFullscreen = true, screenBrightness01 = Float.NaN, hdrSdrRatio = Float.NaN), 1e-5f)
        assertEquals(8.0f, VisualHdrPolicy.desiredHeadroom(vividFs, isFullscreen = true, screenBrightness01 = Float.POSITIVE_INFINITY), 1e-5f)

        // Low-brightness tapering reduces boost smoothly
        val darkBoost = VisualHdrPolicy.effectiveBoost(vividFs, isFullscreen = true, screenBrightness01 = 0f)
        assertTrue(darkBoost < 1.35f && darkBoost > 0f)

        // HLG diffuse white anchor
        assertEquals(0.48f, VisualHdrPolicy.hlgDiffuseWhiteAnchor(Float.NaN), 1e-5f)
        assertEquals(0.48f, VisualHdrPolicy.hlgDiffuseWhiteAnchor(1.0f), 1e-5f)
        assertEquals(0.26496f, VisualHdrPolicy.hlgDiffuseWhiteAnchor(3.0f), 1e-5f)
        val midAnchor = VisualHdrPolicy.hlgDiffuseWhiteAnchor(1.825f)
        assertTrue(midAnchor in 0.26496f..0.48f)
    }

    @Test
    fun temporalResetAndHdrSurfaceEligibilityGuardAllUnsafeStates() {
        assertTrue(VisualHdrPolicy.shouldResetTemporalState(hasHistory = false, prevPtsNs = 100L, currPtsNs = 133_000_000L))
        assertTrue(VisualHdrPolicy.shouldResetTemporalState(hasHistory = true, prevPtsNs = Long.MIN_VALUE, currPtsNs = 133_000_000L))
        assertTrue(VisualHdrPolicy.shouldResetTemporalState(hasHistory = true, prevPtsNs = 500_000_000L, currPtsNs = 500_000_000L))
        assertTrue(VisualHdrPolicy.shouldResetTemporalState(hasHistory = true, prevPtsNs = 500_000_000L, currPtsNs = 400_000_000L))
        assertTrue(VisualHdrPolicy.shouldResetTemporalState(hasHistory = true, prevPtsNs = 100_000_000L, currPtsNs = 400_000_000L))
        assertFalse(VisualHdrPolicy.shouldResetTemporalState(hasHistory = true, prevPtsNs = 100_000_000L, currPtsNs = 133_333_333L))

        val cfg = VisualHdrConfig(enabled = true, scope = VisualHdrScope.FULLSCREEN_ONLY)
        assertFalse(VisualHdrPolicy.shouldPresentHdrSurface(cfg, isFullscreen = true, hardwareHdrSupported = false, isDirectSurfaceView = true))
        assertFalse(VisualHdrPolicy.shouldPresentHdrSurface(cfg, isFullscreen = true, hardwareHdrSupported = true, isDirectSurfaceView = false))
        assertFalse(VisualHdrPolicy.shouldPresentHdrSurface(cfg, isFullscreen = false, hardwareHdrSupported = true, isDirectSurfaceView = true))
        assertTrue(VisualHdrPolicy.shouldPresentHdrSurface(cfg, isFullscreen = true, hardwareHdrSupported = true, isDirectSurfaceView = true))

        val sdr = FrameMediaPolicy.Signal(
            standard = FrameMediaPolicy.Standard.BT709,
            transfer = FrameMediaPolicy.Transfer.SDR,
            bitDepth = 8
        )
        assertTrue(VisualHdrPolicy.isStreamEligible(sdr, sdr, protectedContent = false, secureDecoder = false, tunneled = false))
        assertFalse(VisualHdrPolicy.isStreamEligible(sdr, sdr, protectedContent = true, secureDecoder = false, tunneled = false))
        assertFalse(VisualHdrPolicy.isStreamEligible(sdr, sdr, protectedContent = false, secureDecoder = true, tunneled = false))
        assertFalse(VisualHdrPolicy.isStreamEligible(sdr, sdr, protectedContent = false, secureDecoder = false, tunneled = true))

        val pq = sdr.copy(transfer = FrameMediaPolicy.Transfer.PQ, standard = FrameMediaPolicy.Standard.BT2020, bitDepth = 10)
        assertFalse(VisualHdrPolicy.isStreamEligible(pq, pq, protectedContent = false, secureDecoder = false, tunneled = false))
        val hlg = sdr.copy(transfer = FrameMediaPolicy.Transfer.HLG, standard = FrameMediaPolicy.Standard.BT2020, bitDepth = 10)
        assertFalse(VisualHdrPolicy.isStreamEligible(hlg, hlg, protectedContent = false, secureDecoder = false, tunneled = false))
        val dvMime = sdr.copy(mime = "video/dolby-vision")
        assertFalse(VisualHdrPolicy.isStreamEligible(dvMime, dvMime, protectedContent = false, secureDecoder = false, tunneled = false))
        val dvCodec = sdr.copy(codecs = "dvhe.05.06")
        assertFalse(VisualHdrPolicy.isStreamEligible(dvCodec, dvCodec, protectedContent = false, secureDecoder = false, tunneled = false))
        val linear = sdr.copy(transfer = FrameMediaPolicy.Transfer.LINEAR)
        assertFalse(VisualHdrPolicy.isStreamEligible(linear, linear, protectedContent = false, secureDecoder = false, tunneled = false))
    }

    @Test
    fun capabilitiesCacheMetadataConsistencyAndShaderStaticSafetyHold() {
        VisualHdrCapabilities.resetCacheForTest()
        assertNull(VisualHdrCapabilities.cachedDisplaySupportsHdr(0))
        // Null context must fail safely without poisoning the display cache.
        assertFalse(VisualHdrCapabilities.displaySupportsHdr(null, 0))
        assertNull(VisualHdrCapabilities.cachedDisplaySupportsHdr(0))
        VisualHdrCapabilities.invalidateProbe(0)
        assertNull(VisualHdrCapabilities.cachedDisplaySupportsHdr(0))
        assertEquals(1.0f, VisualHdrCapabilities.applySurfaceViewHeadroom(null, 5.0f, 1.0f), 1e-6f)

        assertTrue(
            "CTA-861.3 MaxCLL must not exceed SMPTE ST 2086 Mastering Max Luminance",
            FrameQcomEgl.HDR10_MAX_CLL_NITS <= FrameQcomEgl.HDR10_MASTERING_MAX_NITS
        )
        assertEquals("sdr", FrameQcomEgl.SurfaceColorSpace.DEFAULT_SDR.wireLabel)
        assertEquals("bt2020_pq", FrameQcomEgl.SurfaceColorSpace.BT2020_PQ.wireLabel)
        assertEquals("bt2020_hlg", FrameQcomEgl.SurfaceColorSpace.BT2020_HLG.wireLabel)

        val shaders = listOf(
            VisualHdrGlPass.LOCAL_ANALYSIS_FRAG,
            VisualHdrGlPass.LOCAL_BLUR_EMA_FRAG,
            VisualHdrGlPass.PQ10_PRESENT_FRAG,
            VisualHdrGlPass.HLG10_PRESENT_FRAG
        )
        for (src in shaders) {
            assertFalse("HDR shader must not contain readback/finish calls", src.contains("glReadPixels") || src.contains("glFinish"))
            assertTrue("HDR shader must declare highp fragColor output", src.contains("out highp vec4 fragColor;"))
        }
        assertTrue(VisualHdrGlPass.LOCAL_BLUR_EMA_FRAG.contains("u_reset > 0.5"))
        assertTrue(VisualHdrGlPass.PQ10_PRESENT_FRAG.contains("encodePq"))
        assertTrue(VisualHdrGlPass.HLG10_PRESENT_FRAG.contains("encodeHlg"))
        assertTrue(VisualHdrGlPass.PQ10_PRESENT_FRAG.contains("computeSkinMask"))
        assertTrue(VisualHdrGlPass.PQ10_PRESENT_FRAG.contains("/ 1023.0"))
        assertTrue(VisualHdrGlPass.HLG10_PRESENT_FRAG.contains("HLG_INV_OOTF_EXP"))
    }
}

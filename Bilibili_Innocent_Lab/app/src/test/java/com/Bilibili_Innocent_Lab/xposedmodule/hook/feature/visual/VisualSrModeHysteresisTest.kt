// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.visual

import com.Bilibili_Innocent_Lab.xposedmodule.runtime.ModuleResourceLoader
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

class VisualSrModeHysteresisTest {

    @Test
    fun transitionUiOverlayNonFiniteAndMinDwellHysteresisBehaveSafely() {
        val hyst = VisualSrModeHysteresis(
            enterThreshold = 0.80f,
            exitThreshold = 0.55f
        )
        assertEquals(VisualSrModeHysteresis.Mode.LIVE, hyst.currentMode)

        // Single anime hit does not switch yet (enterHits = 2)
        assertEquals(
            VisualSrModeHysteresis.Mode.LIVE,
            hyst.update(probLive = 0.03f, probAnime = 0.95f, probUi = 0.02f, isTransition = false)
        )
        // Transition frame freezes without clearing or triggering
        assertEquals(
            VisualSrModeHysteresis.Mode.LIVE,
            hyst.update(probLive = 0f, probAnime = 0f, probUi = 0f, isTransition = true)
        )
        // Non-finite probabilities freeze without corrupting counters
        assertEquals(
            VisualSrModeHysteresis.Mode.LIVE,
            hyst.update(probLive = Float.NaN, probAnime = 0.0f, probUi = 0.0f, isTransition = false)
        )
        // Second anime hit switches to ANIME
        assertEquals(
            VisualSrModeHysteresis.Mode.ANIME,
            hyst.update(probLive = 0.03f, probAnime = 0.95f, probUi = 0.02f, isTransition = false)
        )

        // Mid-confidence frame keeps ANIME
        assertEquals(
            VisualSrModeHysteresis.Mode.ANIME,
            hyst.update(probLive = 0.30f, probAnime = 0.65f, probUi = 0.05f, isTransition = false)
        )

        // UI/text-dominant frame (title card / PPT overlay) freezes ANIME rather than fast-exiting
        assertEquals(
            VisualSrModeHysteresis.Mode.ANIME,
            hyst.update(probLive = 0.005f, probAnime = 0.005f, probUi = 0.99f, isTransition = false)
        )
        assertEquals(
            VisualSrModeHysteresis.Mode.ANIME,
            hyst.update(probLive = 0f, probAnime = 0f, probUi = 0f, isTransition = true)
        )

        // Single strong live frame (< fastExit 0.25 && probLive >= 0.60) exits immediately when no dwell elapsed
        assertEquals(
            VisualSrModeHysteresis.Mode.LIVE,
            hyst.update(probLive = 0.95f, probAnime = 0.03f, probUi = 0.02f, isTransition = false)
        )

        // Re-enter ANIME, then test normal 2-hit exit
        hyst.update(probLive = 0.03f, probAnime = 0.95f, probUi = 0.02f, isTransition = false)
        assertEquals(
            VisualSrModeHysteresis.Mode.ANIME,
            hyst.update(probLive = 0.03f, probAnime = 0.95f, probUi = 0.02f, isTransition = false)
        )
        assertEquals(
            VisualSrModeHysteresis.Mode.ANIME,
            hyst.update(probLive = 0.55f, probAnime = 0.40f, probUi = 0.05f, isTransition = false)
        )
        assertEquals(
            VisualSrModeHysteresis.Mode.LIVE,
            hyst.update(probLive = 0.55f, probAnime = 0.40f, probUi = 0.05f, isTransition = false)
        )

        // Minimum dwell suppresses rapid ping-pong on AMV / OP-ED cuts
        hyst.reset()
        assertEquals(
            VisualSrModeHysteresis.Mode.LIVE,
            hyst.update(probLive = 0.03f, probAnime = 0.95f, probUi = 0.02f, isTransition = false, nowNs = 1_000_000_000L)
        )
        assertEquals(
            VisualSrModeHysteresis.Mode.ANIME,
            hyst.update(probLive = 0.03f, probAnime = 0.95f, probUi = 0.02f, isTransition = false, nowNs = 1_500_000_000L)
        )
        assertEquals(
            VisualSrModeHysteresis.Mode.ANIME,
            hyst.update(probLive = 0.95f, probAnime = 0.03f, probUi = 0.02f, isTransition = false, nowNs = 2_000_000_000L)
        )
        assertEquals(
            VisualSrModeHysteresis.Mode.ANIME,
            hyst.update(probLive = 0.95f, probAnime = 0.03f, probUi = 0.02f, isTransition = false, nowNs = 3_000_000_000L)
        )
        assertEquals(
            VisualSrModeHysteresis.Mode.LIVE,
            hyst.update(probLive = 0.95f, probAnime = 0.03f, probUi = 0.02f, isTransition = false, nowNs = 3_600_000_000L)
        )
    }

    @Test
    fun moduleResourceLoaderRejectsTraversalAndCapsGzipDecompression() {
        assertNull(ModuleResourceLoader.normalizeSafeEntryPath("../secret"))
        assertNull(ModuleResourceLoader.normalizeSafeEntryPath("/abs/path"))
        assertNull(ModuleResourceLoader.normalizeSafeEntryPath("a\\b"))
        assertNull(ModuleResourceLoader.normalizeSafeEntryPath("a//b"))
        assertNull(ModuleResourceLoader.normalizeSafeEntryPath("a/./b"))
        assertEquals(
            "bil_sr/anime_shaders.bin.gz",
            ModuleResourceLoader.normalizeSafeEntryPath("bil_sr/anime_shaders.bin.gz")
        )

        val payload = ByteArray(1024) { 0x41 }
        val bos = ByteArrayOutputStream()
        GZIPOutputStream(bos).use { it.write(payload) }
        val gz = bos.toByteArray()

        val readOk = ModuleResourceLoader.readBounded(GZIPInputStream(ByteArrayInputStream(gz)), 1024)
        assertEquals(1024, readOk.size)
        try {
            ModuleResourceLoader.readBounded(GZIPInputStream(ByteArrayInputStream(gz)), 512)
            fail("Expected IOException when decompressed payload exceeds cap")
        } catch (_: IOException) {
            // Expected
        }
    }
}

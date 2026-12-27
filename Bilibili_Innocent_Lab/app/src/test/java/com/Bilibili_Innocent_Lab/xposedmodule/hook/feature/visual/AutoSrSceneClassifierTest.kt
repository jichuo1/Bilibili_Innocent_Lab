// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.visual

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64
import kotlin.math.abs

class AutoSrSceneClassifierTest {

    @Test
    fun bundledWeightsLoadAndMatchPyTorchGoldenVectorsExactly() {
        val classifier = AutoSrSceneClassifier.loadBundled()
        assertNotNull("Bundled bil_sr/auto_cls_weights.bin must load from classpath", classifier)
        classifier!!
        assertEquals(224, classifier.inputSize)
        assertEquals(0.84f, classifier.enterAnimeThreshold, 1e-4f)
        assertEquals(0.52f, classifier.exitAnimeThreshold, 1e-4f)

        val jsonText = requireNotNull(
            AutoSrSceneClassifierTest::class.java.classLoader
                ?.getResourceAsStream("visual_sr/golden_vectors_mini.json")
        ).bufferedReader().use { it.readText() }

        val samplePattern = Regex(
            """"sample_id"\s*:\s*"([^"]+)"[\s\S]*?"label"\s*:\s*"([^"]+)"[\s\S]*?"rgb_u8_b64"\s*:\s*"([^"]+)"[\s\S]*?"expected_probs_live_anime_ui"\s*:\s*\[\s*([0-9.eE+-]+)\s*,\s*([0-9.eE+-]+)\s*,\s*([0-9.eE+-]+)\s*]"""
        )
        val matches = samplePattern.findAll(jsonText).toList()
        assertEquals("Expected 3 golden vectors in mini fixture", 3, matches.size)

        val size = classifier.inputSize
        for (m in matches) {
            val id = m.groupValues[1]
            val label = m.groupValues[2]
            val rgb = Base64.getDecoder().decode(m.groupValues[3])
            assertEquals(size * size * 3, rgb.size)
            val expLive = m.groupValues[4].toFloat()
            val expAnime = m.groupValues[5].toFloat()
            val expUi = m.groupValues[6].toFloat()

            // Convert RGB -> RGBA (upright) and bottom-up RGBA (OpenGL glReadPixels layout)
            val rgbaUpright = ByteArray(size * size * 4)
            val rgbaFlipped = ByteArray(size * size * 4)
            for (y in 0 until size) {
                val fy = size - 1 - y
                for (x in 0 until size) {
                    val srcIdx = (y * size + x) * 3
                    val dstUp = (y * size + x) * 4
                    val dstFl = (fy * size + x) * 4
                    val r = rgb[srcIdx]
                    val g = rgb[srcIdx + 1]
                    val b = rgb[srcIdx + 2]
                    rgbaUpright[dstUp] = r
                    rgbaUpright[dstUp + 1] = g
                    rgbaUpright[dstUp + 2] = b
                    rgbaUpright[dstUp + 3] = 0xFF.toByte()

                    rgbaFlipped[dstFl] = r
                    rgbaFlipped[dstFl + 1] = g
                    rgbaFlipped[dstFl + 2] = b
                    rgbaFlipped[dstFl + 3] = 0xFF.toByte()
                }
            }

            val predUp = classifier.classifyRgba(rgbaUpright, size, size, flipVertical = false)
            assertFalse("Golden sample $id must not be flagged as transition", predUp.isTransition)
            assertTrue("Live prob mismatch on $id ($label): got ${predUp.probLive} vs $expLive", abs(predUp.probLive - expLive) < 1e-3f)
            assertTrue("Anime prob mismatch on $id ($label): got ${predUp.probAnime} vs $expAnime", abs(predUp.probAnime - expAnime) < 1e-3f)
            assertTrue("UI prob mismatch on $id ($label): got ${predUp.probUi} vs $expUi", abs(predUp.probUi - expUi) < 1e-3f)

            // Verify flipVertical=true produces bit-identical output on bottom-up GL PBO buffers
            val predFlipped = classifier.classifyRgba(rgbaFlipped, size, size, flipVertical = true)
            assertEquals("flipVertical live parity on $id", predUp.probLive, predFlipped.probLive, 1e-6f)
            assertEquals("flipVertical anime parity on $id", predUp.probAnime, predFlipped.probAnime, 1e-6f)
            assertEquals("flipVertical ui parity on $id", predUp.probUi, predFlipped.probUi, 1e-6f)
        }
    }

    @Test
    fun blackTransitionFramesFreezeAndHysteresisSwitchesAsymmetrically() {
        val classifier = requireNotNull(AutoSrSceneClassifier.loadBundled())
        val blackFrame = ByteArray(128 * 72 * 4)
        val blackPred = classifier.classifyRgba(blackFrame, 128, 72, flipVertical = true)
        assertTrue("Solid black frame must be flagged as transition", blackPred.isTransition)

        val hyst = AutoSrModeHysteresis(
            enterThreshold = classifier.enterAnimeThreshold,
            exitThreshold = classifier.exitAnimeThreshold
        )
        assertEquals(AutoSrModeHysteresis.Mode.LIVE, hyst.currentMode)

        // Single anime hit does not switch yet (enterHits = 2)
        val highAnime = AutoSrSceneClassifier.Prediction(0.03f, 0.95f, 0.02f, isTransition = false)
        assertEquals(AutoSrModeHysteresis.Mode.LIVE, hyst.update(highAnime))
        // Transition frame freezes without clearing or triggering
        assertEquals(AutoSrModeHysteresis.Mode.LIVE, hyst.update(blackPred))
        // Second anime hit switches to ANIME
        assertEquals(AutoSrModeHysteresis.Mode.ANIME, hyst.update(highAnime))

        // Mid-confidence frame (between exit 0.52 and enter 0.84) keeps ANIME
        val midFrame = AutoSrSceneClassifier.Prediction(0.30f, 0.65f, 0.05f, isTransition = false)
        assertEquals(AutoSrModeHysteresis.Mode.ANIME, hyst.update(midFrame))

        // Transition frame freezes ANIME
        assertEquals(AutoSrModeHysteresis.Mode.ANIME, hyst.update(blackPred))

        // Single strong live frame (< fastExit 0.25) exits immediately
        val strongLive = AutoSrSceneClassifier.Prediction(0.95f, 0.03f, 0.02f, isTransition = false)
        assertEquals(AutoSrModeHysteresis.Mode.LIVE, hyst.update(strongLive))

        // Re-enter ANIME, then test normal 2-hit exit (0.25 <= p < 0.52)
        hyst.update(highAnime)
        assertEquals(AutoSrModeHysteresis.Mode.ANIME, hyst.update(highAnime))
        val softNonAnime = AutoSrSceneClassifier.Prediction(0.55f, 0.40f, 0.05f, isTransition = false)
        assertEquals(AutoSrModeHysteresis.Mode.ANIME, hyst.update(softNonAnime))
        assertEquals(AutoSrModeHysteresis.Mode.LIVE, hyst.update(softNonAnime))

        // Reset returns to LIVE
        hyst.update(highAnime)
        assertEquals(AutoSrModeHysteresis.Mode.ANIME, hyst.update(highAnime))
        hyst.reset()
        assertEquals(AutoSrModeHysteresis.Mode.LIVE, hyst.currentMode)
    }
}

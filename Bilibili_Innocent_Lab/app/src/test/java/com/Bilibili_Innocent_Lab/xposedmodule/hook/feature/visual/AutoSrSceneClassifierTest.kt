// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.visual

import com.Bilibili_Innocent_Lab.xposedmodule.runtime.ModuleResourceLoader
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Base64
import java.util.zip.GZIPOutputStream
import kotlin.math.abs

class AutoSrSceneClassifierTest {

    @Test
    fun bundledWeightsLoadAndMatchPyTorchGoldenVectorsExactly() {
        AutoSrSceneClassifier.clearBundledCacheForTest()
        val classifier = AutoSrSceneClassifier.loadBundled()
        assertNotNull("Bundled bil_sr/auto_cls_weights.bin must load from classpath", classifier)
        classifier!!
        val second = requireNotNull(AutoSrSceneClassifier.loadBundled())
        assertSame("Immutable weights must be reused via process-level cache", classifier.sharedWeightsToken, second.sharedWeightsToken)
        assertNotEquals("Each instance must own independent classifier wrapper/workspaces", System.identityHashCode(classifier), System.identityHashCode(second))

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

            val predFlipped = classifier.classifyRgba(rgbaFlipped, size, size, flipVertical = true)
            assertEquals("flipVertical live parity on $id", predUp.probLive, predFlipped.probLive, 1e-6f)
            assertEquals("flipVertical anime parity on $id", predUp.probAnime, predFlipped.probAnime, 1e-6f)
            assertEquals("flipVertical ui parity on $id", predUp.probUi, predFlipped.probUi, 1e-6f)
        }
    }

    @Test
    fun blackTransitionUiOverlayAndMinDwellHysteresisBehaveSafely() {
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

        // Mid-confidence frame keeps ANIME
        val midFrame = AutoSrSceneClassifier.Prediction(0.30f, 0.65f, 0.05f, isTransition = false)
        assertEquals(AutoSrModeHysteresis.Mode.ANIME, hyst.update(midFrame))

        // UI/text-dominant frame (title card / PPT overlay) freezes ANIME rather than fast-exiting
        val uiCard = AutoSrSceneClassifier.Prediction(0.005f, 0.005f, 0.99f, isTransition = false)
        assertEquals(AutoSrModeHysteresis.Mode.ANIME, hyst.update(uiCard))
        assertEquals(AutoSrModeHysteresis.Mode.ANIME, hyst.update(blackPred))

        // Single strong live frame (< fastExit 0.25 && probLive >= 0.60) exits immediately when no dwell elapsed
        val strongLive = AutoSrSceneClassifier.Prediction(0.95f, 0.03f, 0.02f, isTransition = false)
        assertEquals(AutoSrModeHysteresis.Mode.LIVE, hyst.update(strongLive))

        // Re-enter ANIME, then test normal 2-hit exit
        hyst.update(highAnime)
        assertEquals(AutoSrModeHysteresis.Mode.ANIME, hyst.update(highAnime))
        val softNonAnime = AutoSrSceneClassifier.Prediction(0.55f, 0.40f, 0.05f, isTransition = false)
        assertEquals(AutoSrModeHysteresis.Mode.ANIME, hyst.update(softNonAnime))
        assertEquals(AutoSrModeHysteresis.Mode.LIVE, hyst.update(softNonAnime))

        // Minimum dwell suppresses rapid ping-pong on AMV / OP-ED cuts
        hyst.reset()
        assertEquals(AutoSrModeHysteresis.Mode.LIVE, hyst.update(highAnime, nowNs = 1_000_000_000L))
        assertEquals(AutoSrModeHysteresis.Mode.ANIME, hyst.update(highAnime, nowNs = 1_500_000_000L))
        assertEquals(AutoSrModeHysteresis.Mode.ANIME, hyst.update(strongLive, nowNs = 2_000_000_000L))
        assertEquals(AutoSrModeHysteresis.Mode.ANIME, hyst.update(strongLive, nowNs = 3_000_000_000L))
        assertEquals(AutoSrModeHysteresis.Mode.LIVE, hyst.update(strongLive, nowNs = 3_600_000_000L))
    }

    @Test
    fun bil2ParserRejectsMalformedTruncatedTrailingAndHostileModels() {
        val valid = requireNotNull(
            ModuleResourceLoader.readBytes(
                AutoSrSceneClassifier.BUNDLED_WEIGHTS_RESOURCE,
                maxBytes = 2 * 1024 * 1024,
                fallbackClassLoader = AutoSrSceneClassifier::class.java.classLoader
            )
        )
        // SHA-256 mismatch rejected
        assertThrowsIllegalArg("sha mismatch") {
            AutoSrSceneClassifier.load(valid, expectedSha256Hex = "0".repeat(64))
        }
        // Trailing byte rejected
        assertThrowsIllegalArg("trailing byte") {
            AutoSrSceneClassifier.load(valid + byteArrayOf(0))
        }
        // Truncated rejected
        assertThrowsIllegalArg("truncated") {
            AutoSrSceneClassifier.load(valid.copyOf(valid.size - 1))
        }
        // Bad magic rejected
        assertThrowsIllegalArg("bad magic") {
            AutoSrSceneClassifier.load(valid.copyOf().also { it[0] = 'X'.code.toByte() })
        }
        // Invalid hysteresis thresholds rejected
        assertThrowsIllegalArg("bad thresholds") {
            val copy = valid.copyOf()
            val bb = ByteBuffer.wrap(copy).order(ByteOrder.LITTLE_ENDIAN)
            bb.putFloat(12, 0.40f)
            bb.putFloat(16, 0.80f)
            AutoSrSceneClassifier.load(copy)
        }
        // Empty head rejected
        assertThrowsIllegalArg("empty head") {
            AutoSrSceneClassifier.load(buildMinimalBil2(nHead = 0, outF = 3))
        }
        // Wrong class count rejected
        assertThrowsIllegalArg("wrong classes") {
            AutoSrSceneClassifier.load(buildMinimalBil2(nHead = 1, outF = 2))
        }
        // Even kernel rejected
        assertThrowsIllegalArg("even kernel") {
            AutoSrSceneClassifier.load(buildMinimalBil2(k = 2))
        }
        // Zero groups rejected
        assertThrowsIllegalArg("zero groups") {
            AutoSrSceneClassifier.load(buildMinimalBil2(groups = 0))
        }
        // Unsupported act rejected
        assertThrowsIllegalArg("bad act") {
            AutoSrSceneClassifier.load(buildMinimalBil2(act = 4))
        }
        // Non-finite scale rejected
        assertThrowsIllegalArg("nan scale") {
            AutoSrSceneClassifier.load(buildMinimalBil2(scale = Float.NaN))
        }
        // Dangling ResStart rejected
        assertThrowsIllegalArg("dangling res") {
            AutoSrSceneClassifier.load(buildMinimalBil2(includeDanglingRes = true))
        }
        // Minimal valid model succeeds
        val minimal = AutoSrSceneClassifier.load(buildMinimalBil2())
        assertEquals(32, minimal.inputSize)
    }

    @Test
    fun moduleResourceLoaderRejectsTraversalAndCapsGzipDecompression() {
        assertNull(ModuleResourceLoader.normalizeSafeEntryPath("../secret"))
        assertNull(ModuleResourceLoader.normalizeSafeEntryPath("/abs/path"))
        assertNull(ModuleResourceLoader.normalizeSafeEntryPath("a\\b"))
        assertNull(ModuleResourceLoader.normalizeSafeEntryPath("a//b"))
        assertNull(ModuleResourceLoader.normalizeSafeEntryPath("a/./b"))
        assertEquals("bil_sr/auto_cls_weights.bin", ModuleResourceLoader.normalizeSafeEntryPath("bil_sr/auto_cls_weights.bin"))

        val payload = ByteArray(1024) { 0x41 }
        val bos = ByteArrayOutputStream()
        GZIPOutputStream(bos).use { it.write(payload) }
        val gz = bos.toByteArray()

        val readOk = ModuleResourceLoader.readBounded(java.util.zip.GZIPInputStream(ByteArrayInputStream(gz)), 1024)
        assertEquals(1024, readOk.size)
        try {
            ModuleResourceLoader.readBounded(java.util.zip.GZIPInputStream(ByteArrayInputStream(gz)), 512)
            fail("Expected IOException when decompressed payload exceeds cap")
        } catch (_: IOException) {
            // Expected
        }
    }

    @Test
    fun nativeWrapperCountsFallbacksAndBacksOffAfterRepeatedRejects() {
        AutoSrClsNative.resetForTest()
        assertFalse("JVM unit test environment has no Android native library", AutoSrClsNative.isAvailable)
        assertNotNull(AutoSrClsNative.lastFailureReason)
        assertFalse(AutoSrClsNative.executeWithBackoff { true })
        assertEquals(1L, AutoSrClsNative.nativeFallbackCount)
    }

    private fun assertThrowsIllegalArg(label: String, block: () -> Unit) {
        try {
            block()
            fail("Expected failure for $label")
        } catch (_: IllegalArgumentException) {
            // Expected
        } catch (_: IllegalStateException) {
            // Expected for error(...)
        }
    }

    private fun buildMinimalBil2(
        inputSize: Int = 32,
        k: Int = 1,
        groups: Int = 1,
        act: Int = 1,
        nHead: Int = 1,
        outF: Int = 3,
        scale: Float = 0.01f,
        includeDanglingRes: Boolean = false,
    ): ByteArray {
        val out = ByteArrayOutputStream()
        fun putShort(v: Int) {
            out.write(v and 0xFF)
            out.write((v ushr 8) and 0xFF)
        }
        fun putFloat(v: Float) {
            val bits = java.lang.Float.floatToRawIntBits(v)
            for (shift in 0..24 step 8) out.write((bits ushr shift) and 0xFF)
        }
        fun putWeights(rows: Int, cols: Int, rowScale: Float) {
            repeat(rows) { putFloat(rowScale) }
            repeat(rows) { putFloat(0f) }
            repeat(rows * cols) { out.write(1) }
        }
        val nOps = if (includeDanglingRes) 2 else 1
        out.write(byteArrayOf('B'.code.toByte(), 'I'.code.toByte(), 'L'.code.toByte(), '2'.code.toByte()))
        putShort(1) // ver
        putShort(inputSize)
        putShort(nOps)
        putShort(nHead)
        putFloat(0.84f)
        putFloat(0.52f)
        // Op 1: Conv 3 -> 3
        out.write(1)
        putShort(3)
        putShort(3)
        out.write(k)
        out.write(1)
        putShort(groups)
        out.write(act)
        val safeGroups = if (groups <= 0) 1 else groups
        putWeights(3, (3 / safeGroups) * k * k, scale)
        if (includeDanglingRes) {
            out.write(2) // ResStart without ResAdd
        }
        repeat(nHead) {
            putShort(3)
            putShort(outF)
            putWeights(outF, 3, scale)
        }
        return out.toByteArray()
    }
}

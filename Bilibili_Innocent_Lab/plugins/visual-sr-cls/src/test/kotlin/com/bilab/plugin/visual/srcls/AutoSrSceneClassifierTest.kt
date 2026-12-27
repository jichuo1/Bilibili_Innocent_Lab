// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.bilab.plugin.visual.srcls

import com.bilab.plugin.api.model.HostAppInfo
import com.bilab.plugin.api.model.HostThemeSnapshot
import com.bilab.plugin.api.model.PluginCapabilityAccessMode
import com.bilab.plugin.api.model.PluginPermission
import com.bilab.plugin.api.model.PluginProcessScope
import com.bilab.plugin.api.model.PluginTier
import com.bilab.plugin.api.spi.AgentToolExtension
import com.bilab.plugin.api.spi.ContentFilterExtension
import com.bilab.plugin.api.spi.DanmakuBatchFilter
import com.bilab.plugin.api.spi.PluginHookRegistrar
import com.bilab.plugin.api.spi.PluginHostContext
import com.bilab.plugin.api.spi.PluginResourceScope
import com.bilab.plugin.api.spi.PluginSrSceneClassifier
import com.bilab.plugin.api.spi.PluginSrSceneClassifierOpenResult
import com.bilab.plugin.api.spi.PluginSrScenePrediction
import com.bilab.plugin.api.spi.ResolvedFieldRef
import com.bilab.plugin.api.spi.ResolvedMemberRef
import com.bilab.plugin.api.spi.WireExtension
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.util.Base64
import kotlin.math.abs

class AutoSrSceneClassifierTest {

    private fun locateModelWeightsFile(): File {
        val candidates = listOf(
            File("src/main/models/${AutoSrSceneClassifier.WEIGHTS_FILE_NAME}"),
            File("plugins/visual-sr-cls/src/main/models/${AutoSrSceneClassifier.WEIGHTS_FILE_NAME}"),
            File("Bilibili_Innocent_Lab/plugins/visual-sr-cls/src/main/models/${AutoSrSceneClassifier.WEIGHTS_FILE_NAME}")
        )
        return candidates.firstOrNull { it.isFile }
            ?: error("Unable to locate ${AutoSrSceneClassifier.WEIGHTS_FILE_NAME} from ${File(".").absolutePath}")
    }

    @Test
    fun bundledWeightsLoadAndMatchPyTorchGoldenVectorsExactly() {
        AutoSrSceneClassifier.clearWeightsCacheForTest()
        val weightsFile = locateModelWeightsFile()
        assertEquals(AutoSrSceneClassifier.EXPECTED_WEIGHT_FILE_SIZE, weightsFile.length())

        val classifier = AutoSrSceneClassifier.loadFromFile(
            weightsFile = weightsFile,
            expectedSize = AutoSrSceneClassifier.EXPECTED_WEIGHT_FILE_SIZE,
            expectedSha256Hex = AutoSrSceneClassifier.EXPECTED_BUNDLED_SHA256
        )
        val second = AutoSrSceneClassifier.loadFromFile(
            weightsFile = weightsFile,
            expectedSize = AutoSrSceneClassifier.EXPECTED_WEIGHT_FILE_SIZE,
            expectedSha256Hex = AutoSrSceneClassifier.EXPECTED_BUNDLED_SHA256
        )
        assertSame(
            "Immutable weights must be reused via process-level SoftReference cache",
            classifier.sharedWeightsToken,
            second.sharedWeightsToken
        )
        assertNotEquals(
            "Each instance must own independent classifier wrapper/workspaces",
            System.identityHashCode(classifier),
            System.identityHashCode(second)
        )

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

        val blackFrame = ByteArray(256 * 144 * 4)
        val blackPred = classifier.classifyRgba(blackFrame, 256, 144, flipVertical = true)
        assertTrue("Solid black frame must be flagged as transition", blackPred.isTransition)
    }

    @Test
    fun bil2ParserRejectsMalformedTruncatedTrailingAndHostileModels() {
        val valid = locateModelWeightsFile().readBytes()

        // Wrong SHA-256 rejected
        assertThrowsIllegalArg("wrong sha256") {
            AutoSrSceneClassifier.load(valid, expectedSha256Hex = "0".repeat(64))
        }
        // Trailing garbage bytes rejected
        assertThrowsIllegalArg("trailing byte") {
            AutoSrSceneClassifier.load(valid + byteArrayOf(0))
        }
        // Truncated payload rejected
        assertThrowsIllegalArg("truncated") {
            AutoSrSceneClassifier.load(valid.copyOf(valid.size - 1))
        }
        // Corrupted magic rejected
        assertThrowsIllegalArg("bad magic") {
            AutoSrSceneClassifier.load(valid.copyOf().also { it[0] = 'X'.code.toByte() })
        }
        // Corrupted enter/exit threshold ordering rejected (enter <= exit)
        assertThrowsIllegalArg("bad thresholds") {
            val copy = valid.copyOf()
            val bb = ByteBuffer.wrap(copy).order(ByteOrder.LITTLE_ENDIAN)
            bb.putFloat(12, 0.40f)
            bb.putFloat(16, 0.80f)
            AutoSrSceneClassifier.load(copy)
        }
        // Zero head layers rejected
        assertThrowsIllegalArg("nHead=0") {
            AutoSrSceneClassifier.load(buildMinimalBil2(nHead = 0, outF = 3))
        }
        // Wrong class count rejected
        assertThrowsIllegalArg("outF=2") {
            AutoSrSceneClassifier.load(buildMinimalBil2(nHead = 1, outF = 2))
        }
        // Even kernel size rejected
        assertThrowsIllegalArg("even kernel") {
            AutoSrSceneClassifier.load(buildMinimalBil2(k = 2))
        }
        // Invalid groups rejected
        assertThrowsIllegalArg("groups=0") {
            AutoSrSceneClassifier.load(buildMinimalBil2(groups = 0))
        }
        // Invalid activation code rejected
        assertThrowsIllegalArg("act=4") {
            AutoSrSceneClassifier.load(buildMinimalBil2(act = 4))
        }
        // NaN scale rejected
        assertThrowsIllegalArg("NaN scale") {
            AutoSrSceneClassifier.load(buildMinimalBil2(scale = Float.NaN))
        }
        // Dangling residual add without resStart rejected
        assertThrowsIllegalArg("dangling resAdd") {
            AutoSrSceneClassifier.load(buildMinimalBil2(includeDanglingRes = true))
        }
        // Well-formed minimal synthetic BIL2 parses and runs cleanly
        val minimal = AutoSrSceneClassifier.load(buildMinimalBil2())
        val pred = minimal.classifyRgba(ByteArray(32 * 32 * 4) { 80 }, 32, 32, flipVertical = false)
        assertTrue(pred.probLive.isFinite() && pred.probAnime.isFinite() && pred.probUi.isFinite())
    }

    @Test
    fun nativeWrapperCountsFallbacksAndBacksOffAfterRepeatedRejects() {
        AutoSrClsNative.resetForTest()
        val tempDir = Files.createTempDirectory("bil-sr-cls-native-test").toFile()
        try {
            assertFalse("JVM test environment has no Android native library", AutoSrClsNative.ensureLoaded(tempDir))
            assertFalse(AutoSrClsNative.isAvailable)
            assertEquals(PluginSrSceneClassifier.BACKEND_KOTLIN, AutoSrClsNative.currentBackendCode())
            assertNotNull(AutoSrClsNative.lastFailureReason)
            assertFalse(AutoSrClsNative.executeWithBackoff { true })
            assertEquals(1L, AutoSrClsNative.nativeFallbackCount)
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun pluginEntryAndFactoryRespectSpiContractAndClosedLifecycle() {
        val entry = VisualSrClsPluginEntry()
        val manifest = entry.manifest
        assertEquals("com.bilab.plugin.visual.sr_cls", manifest.id)
        assertEquals(PluginTier.SIGNED_CODE, manifest.tier)
        assertEquals(2, manifest.minApiLevel)
        assertEquals(2, manifest.maxApiLevel)
        assertEquals(setOf(PluginProcessScope.MAIN, PluginProcessScope.IJK_SERVICE), manifest.targetProcesses)
        assertEquals(VisualSrClsPluginEntry::class.java.name, manifest.entryClass)
        assertEquals(
            setOf(PluginPermission.L2_ADAPT_AND_HOOK, PluginPermission.L3_NATIVE_OR_PRIVILEGED),
            manifest.permissions
        )
        assertTrue("Manifest validation errors: ${manifest.validate()}", manifest.validate().isEmpty())
        assertEquals(1, manifest.requires.size)
        val req = manifest.requires[0]
        assertEquals("host.media.visual_sr_cls", req.capabilityId)
        assertEquals(PluginCapabilityAccessMode.OBSERVE, req.accessMode)
        assertEquals(setOf(PluginProcessScope.MAIN, PluginProcessScope.IJK_SERVICE), req.processes)
        assertFalse(req.optional)

        val stubHost = object : PluginHostContext {
            override val appInfo: HostAppInfo get() = throw UnsupportedOperationException()
            override val themeSnapshot: HostThemeSnapshot get() = throw UnsupportedOperationException()
            override val resourceScope: PluginResourceScope get() = throw UnsupportedOperationException()
            override val hookRegistrar: PluginHookRegistrar? = null
            override fun isPermissionGranted(permission: PluginPermission): Boolean = false
            override fun resolveMember(queryId: String): ResolvedMemberRef? = null
            override fun resolveField(queryId: String): ResolvedFieldRef? = null
            override fun readSettingBool(key: String, defaultValue: Boolean): Boolean = defaultValue
            override fun readSettingInt(key: String, defaultValue: Int): Int = defaultValue
            override fun readSettingString(key: String, defaultValue: String): String = defaultValue
            override fun registerContentFilter(extension: ContentFilterExtension): AutoCloseable = AutoCloseable { }
            override fun registerDanmakuBatchFilter(filter: DanmakuBatchFilter): AutoCloseable = AutoCloseable { }
            override fun registerWireExtension(extension: WireExtension): AutoCloseable = AutoCloseable { }
            override fun registerAgentToolExtension(extension: AgentToolExtension): AutoCloseable = AutoCloseable { }
            override fun logInfo(tag: String, message: String) {}
            override fun logError(tag: String, message: String) {}
        }
        val session = entry.onLoad(stubHost)
        assertEquals(manifest.id, session.pluginId)
        assertTrue(session.isActive)
        session.close()
        assertFalse(session.isActive)

        AutoSrClsNative.resetForTest()
        AutoSrSceneClassifier.clearWeightsCacheForTest()
        val factory = VisualSrClsPluginFactory()
        assertEquals(VisualSrClsPluginFactory.FACTORY_API_VERSION, factory.factoryApiVersion)

        val weightsFile = locateModelWeightsFile()
        val tempDir = Files.createTempDirectory("bil-sr-cls-factory-test").toFile()
        try {
            val missingDir = File(tempDir, "does-not-exist")
            val rMissingDir = factory.open(
                missingDir,
                weightsFile,
                AutoSrSceneClassifier.EXPECTED_WEIGHT_FILE_SIZE,
                AutoSrSceneClassifier.EXPECTED_BUNDLED_SHA256
            )
            assertEquals(PluginSrSceneClassifierOpenResult.STATUS_NATIVE_UNAVAILABLE, rMissingDir.statusCode)
            assertEquals(PluginSrSceneClassifierOpenResult.ERROR_MISSING_NATIVE_DIR, rMissingDir.errorCode)
            assertNull(rMissingDir.classifier)

            val rMissingFile = factory.open(
                tempDir,
                File(tempDir, "missing.bin"),
                AutoSrSceneClassifier.EXPECTED_WEIGHT_FILE_SIZE,
                AutoSrSceneClassifier.EXPECTED_BUNDLED_SHA256
            )
            assertEquals(PluginSrSceneClassifierOpenResult.STATUS_WEIGHTS_INVALID, rMissingFile.statusCode)
            assertEquals(PluginSrSceneClassifierOpenResult.ERROR_MISSING_WEIGHTS_FILE, rMissingFile.errorCode)

            val rSizeMismatch = factory.open(
                tempDir,
                weightsFile,
                AutoSrSceneClassifier.EXPECTED_WEIGHT_FILE_SIZE - 1L,
                AutoSrSceneClassifier.EXPECTED_BUNDLED_SHA256
            )
            assertEquals(PluginSrSceneClassifierOpenResult.STATUS_WEIGHTS_INVALID, rSizeMismatch.statusCode)
            assertEquals(PluginSrSceneClassifierOpenResult.ERROR_WEIGHTS_SIZE_MISMATCH, rSizeMismatch.errorCode)

            val rHashMismatch = factory.open(
                tempDir,
                weightsFile,
                AutoSrSceneClassifier.EXPECTED_WEIGHT_FILE_SIZE,
                "0".repeat(64)
            )
            assertEquals(PluginSrSceneClassifierOpenResult.STATUS_WEIGHTS_HASH_MISMATCH, rHashMismatch.statusCode)
            assertEquals(PluginSrSceneClassifierOpenResult.ERROR_WEIGHTS_SHA256_MISMATCH, rHashMismatch.errorCode)

            val opened = factory.open(
                tempDir,
                weightsFile,
                AutoSrSceneClassifier.EXPECTED_WEIGHT_FILE_SIZE,
                AutoSrSceneClassifier.EXPECTED_BUNDLED_SHA256
            )
            assertEquals(PluginSrSceneClassifierOpenResult.STATUS_OK, opened.statusCode)
            assertEquals(PluginSrSceneClassifierOpenResult.ERROR_NONE, opened.errorCode)
            assertEquals(PluginSrSceneClassifier.BACKEND_KOTLIN, opened.backendCode)
            val cls = requireNotNull(opened.classifier)
            assertTrue(cls.isAvailable)
            assertFalse(cls.isNativeLoaded)
            assertEquals(PluginSrSceneClassifier.BACKEND_KOTLIN, cls.backendCode)
            assertEquals(224, cls.inputSize)
            assertEquals(0.84f, cls.enterAnimeThreshold, 1e-4f)
            assertEquals(0.52f, cls.exitAnimeThreshold, 1e-4f)

            val badDim = cls.classifyRgba(ByteArray(16), 0, 144, true)
            assertEquals(PluginSrScenePrediction.STATUS_INVALID_INPUT, badDim.statusCode)
            assertEquals(PluginSrScenePrediction.ERROR_INVALID_DIMENSIONS, badDim.errorCode)

            val smallBuf = cls.classifyRgba(ByteArray(16), 256, 144, true)
            assertEquals(PluginSrScenePrediction.STATUS_INVALID_INPUT, smallBuf.statusCode)
            assertEquals(PluginSrScenePrediction.ERROR_BUFFER_TOO_SMALL, smallBuf.errorCode)

            val black = cls.classifyRgba(ByteArray(256 * 144 * 4), 256, 144, true)
            assertEquals(PluginSrScenePrediction.STATUS_TRANSITION, black.statusCode)
            assertTrue(black.isTransition)
            assertEquals(PluginSrScenePrediction.ERROR_NONE, black.errorCode)

            cls.close()
            assertFalse(cls.isAvailable)
            assertFalse(cls.isNativeLoaded)
            assertEquals(PluginSrSceneClassifier.BACKEND_UNKNOWN, cls.backendCode)
            val afterClose = cls.classifyRgba(ByteArray(256 * 144 * 4), 256, 144, true)
            assertEquals(PluginSrScenePrediction.STATUS_CLOSED, afterClose.statusCode)
            assertEquals(PluginSrScenePrediction.ERROR_SESSION_CLOSED, afterClose.errorCode)
        } finally {
            tempDir.deleteRecursively()
        }
    }

    private fun assertThrowsIllegalArg(label: String, block: () -> Unit) {
        try {
            block()
            fail("Expected IllegalArgumentException for $label")
        } catch (_: IllegalArgumentException) {
            // Expected
        }
    }

    private fun buildMinimalBil2(
        inputSize: Int = 32,
        nHead: Int = 1,
        outF: Int = 3,
        k: Int = 3,
        groups: Int = 1,
        act: Int = 1,
        scale: Float = 0.01f,
        includeDanglingRes: Boolean = false
    ): ByteArray {
        val out = ByteArrayOutputStream()
        fun putShort(v: Int) {
            val b = ByteBuffer.allocate(2).order(ByteOrder.LITTLE_ENDIAN).putShort(v.toShort()).array()
            out.write(b)
        }
        fun putFloat(v: Float) {
            val b = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putFloat(v).array()
            out.write(b)
        }
        fun putWeights(rows: Int, cols: Int, rowScale: Float) {
            out.write(8) // qbits = 8
            repeat(rows) { putFloat(rowScale) }
            repeat(rows) { putFloat(0f) }
            out.write(ByteArray(rows * cols))
        }

        out.write("BIL2".toByteArray(Charsets.US_ASCII))
        putShort(2) // version
        putShort(inputSize)
        putShort(if (includeDanglingRes) 2 else 1) // nOps
        putShort(nHead)
        putFloat(0.84f)
        putFloat(0.52f)

        // Op 0: Conv 3 -> 4
        out.write(1)
        putShort(3)
        putShort(4)
        out.write(k)
        out.write(2)
        putShort(groups)
        out.write(act)
        putWeights(4, (3 / groups.coerceAtLeast(1)) * k * k, scale)

        if (includeDanglingRes) {
            out.write(3) // ResAdd without ResStart
        }

        repeat(nHead) {
            putShort(4)
            putShort(outF)
            putWeights(outF, 4, scale)
        }
        return out.toByteArray()
    }
}

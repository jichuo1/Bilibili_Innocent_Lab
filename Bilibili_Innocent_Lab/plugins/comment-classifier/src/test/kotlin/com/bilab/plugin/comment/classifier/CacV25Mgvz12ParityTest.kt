// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.bilab.plugin.comment.classifier

import ai.onnxruntime.OrtEnvironment
import com.bilab.plugin.api.spi.PluginCommentPageItem
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.util.regex.Pattern
import java.util.zip.ZipFile
import kotlin.math.abs

class CacV25Mgvz12ParityTest {

    @Test
    fun `mgvz12 decoder supports all 6 codecs accurately`() {
        // Synthetic self-contained tests covering fp16, w8, u4, nf4, any4, u3
        val oneFp16 = floatToFp16Bits(1.0f)
        val halfFp16 = floatToFp16Bits(0.5f)
        val negTwoFp16 = floatToFp16Bits(-2.0f)

        // 1. fp16
        val fp16Buf = ByteBuffer.allocate(6).order(ByteOrder.LITTLE_ENDIAN)
            .putShort(oneFp16.toShort()).putShort(halfFp16.toShort()).putShort(negTwoFp16.toShort()).array()
        val fp16Out = Mgvz12Unpacker.decodePayload(fp16Buf, 3, "fp16", 64)
        assertEquals(1.0f, fp16Out[0], 1e-6f)
        assertEquals(0.5f, fp16Out[1], 1e-6f)
        assertEquals(-2.0f, fp16Out[2], 1e-6f)

        // 2. w8 (gs=4, 1 group, scale=0.5, q=[-127, 0, 10, 127])
        val w8Buf = ByteArray(2 + 4).apply {
            this[0] = (halfFp16 and 0xFF).toByte()
            this[1] = ((halfFp16 ushr 8) and 0xFF).toByte()
            this[2] = (-127).toByte()
            this[3] = 0
            this[4] = 10
            this[5] = 127
        }
        val w8Out = Mgvz12Unpacker.decodePayload(w8Buf, 4, "w8", 4)
        assertEquals(-63.5f, w8Out[0], 1e-5f)
        assertEquals(0.0f, w8Out[1], 1e-5f)
        assertEquals(5.0f, w8Out[2], 1e-5f)
        assertEquals(63.5f, w8Out[3], 1e-5f)

        // 3. u4 (gs=4, scale=1.0, q=[0(-7), 7(0), 14(+7), 10(+3)])
        val u4Buf = ByteArray(2 + 2).apply {
            this[0] = (oneFp16 and 0xFF).toByte()
            this[1] = ((oneFp16 ushr 8) and 0xFF).toByte()
            this[2] = (0 or (7 shl 4)).toByte()
            this[3] = (14 or (10 shl 4)).toByte()
        }
        val u4Out = Mgvz12Unpacker.decodePayload(u4Buf, 4, "u4", 4)
        assertEquals(-1.0f, u4Out[0], 1e-6f)
        assertEquals(0.0f, u4Out[1], 1e-6f)
        assertEquals(1.0f, u4Out[2], 1e-6f)
        assertEquals(3.0f / 7.0f, u4Out[3], 1e-6f)

        // 4. nf4 (gs=4, scale=0.5, indices=[0, 7, 15, 3])
        val nf4Buf = ByteArray(2 + 2).apply {
            this[0] = (halfFp16 and 0xFF).toByte()
            this[1] = ((halfFp16 ushr 8) and 0xFF).toByte()
            this[2] = (0 or (7 shl 4)).toByte()
            this[3] = (15 or (3 shl 4)).toByte()
        }
        val nf4Out = Mgvz12Unpacker.decodePayload(nf4Buf, 4, "nf4", 4)
        assertEquals(Mgvz12Unpacker.NF4_LUT_V230[0] * 0.5f, nf4Out[0], 1e-6f)
        assertEquals(0.0f, nf4Out[1], 1e-6f)
        assertEquals(0.5f, nf4Out[2], 1e-6f)
        assertEquals(Mgvz12Unpacker.NF4_LUT_V230[3] * 0.5f, nf4Out[3], 1e-6f)

        // 5. any4 (16 fp16 LUT + scale=1.0 + packed indices [0, 1, 14, 15])
        val any4Baos = ByteArrayOutputStream()
        for (i in 0 until 16) {
            val bits = floatToFp16Bits((i - 8) * 0.125f)
            any4Baos.write(bits and 0xFF)
            any4Baos.write((bits ushr 8) and 0xFF)
        }
        any4Baos.write(oneFp16 and 0xFF)
        any4Baos.write((oneFp16 ushr 8) and 0xFF)
        any4Baos.write(0 or (1 shl 4))
        any4Baos.write(14 or (15 shl 4))
        val any4Out = Mgvz12Unpacker.decodePayload(any4Baos.toByteArray(), 4, "any4", 4)
        assertEquals(-1.0f, any4Out[0], 1e-5f)
        assertEquals(-0.875f, any4Out[1], 1e-5f)
        assertEquals(0.75f, any4Out[2], 1e-5f)
        assertEquals(0.875f, any4Out[3], 1e-5f)

        // 6. u3 (gs=8, scale=1.0, q=[0(-3), 1(-2), 2(-1), 3(0), 4(+1), 5(+2), 6(+3), 3(0)])
        val q3 = intArrayOf(0, 1, 2, 3, 4, 5, 6, 3)
        var packed24 = 0
        for (k in 0 until 8) packed24 = packed24 or (q3[k] shl (3 * k))
        val u3Buf = ByteArray(2 + 3).apply {
            this[0] = (oneFp16 and 0xFF).toByte()
            this[1] = ((oneFp16 ushr 8) and 0xFF).toByte()
            this[2] = (packed24 and 0xFF).toByte()
            this[3] = ((packed24 ushr 8) and 0xFF).toByte()
            this[4] = ((packed24 ushr 16) and 0xFF).toByte()
        }
        val u3Out = Mgvz12Unpacker.decodePayload(u3Buf, 8, "u3", 8)
        for (k in 0 until 8) {
            assertEquals((q3[k] - 3) / 3.0f, u3Out[k], 1e-6f)
        }
    }

    @Test
    fun `mgvz12 unpacker matches python all_codecs reference bundle when present`() {
        val dirPath = System.getProperty("bilab.mgvz12AllCodecsDir")
            ?.takeIf { it.isNotBlank() }
            ?: System.getenv("BILAB_MGVZ12_ALL_CODECS_DIR")?.takeIf { it.isNotBlank() }
        assumeTrue("Set BILAB_MGVZ12_ALL_CODECS_DIR to run Python all_codecs reference parity", dirPath != null)
        val bundle = File(dirPath!!, "all_codecs.mgvz")
        val expectedFile = File(dirPath, "all_codecs_expected.json")
        assumeTrue("Python all_codecs reference not present in $dirPath", bundle.isFile && expectedFile.isFile)

        val expected = JSONObject(expectedFile.readText(StandardCharsets.UTF_8))
        Mgvz12Unpacker(bundle).use { unpacker ->
            assertEquals("test_all_codecs", unpacker.arch)
            for (codecTensor in listOf("t_fp16", "t_w8", "t_u4", "t_nf4", "t_any4", "t_u3")) {
                val actual = unpacker.decodeTensor(codecTensor)
                val vals = expected.getJSONObject(codecTensor).getJSONArray("values")
                assertEquals("Length mismatch for $codecTensor", vals.length(), actual.size)
                var maxDiff = 0.0
                for (i in actual.indices) {
                    val d = abs(actual[i].toDouble() - vals.getDouble(i))
                    if (d > maxDiff) maxDiff = d
                }
                assertTrue("$codecTensor maxDiff=$maxDiff > 1e-5", maxDiff <= 1e-5)
            }
        }
    }

    @Test
    fun `regex flag probe falls back cleanly when Android ICU rejects UNICODE_CHARACTER_CLASS`() {
        assertEquals(
            Pattern.UNICODE_CHARACTER_CLASS,
            CacV25FeatureExtractor.probeUnicodeClassFlag(Pattern::compile)
        )
        assertEquals(
            0,
            CacV25FeatureExtractor.probeUnicodeClassFlag { _, flags ->
                if ((flags and Pattern.UNICODE_CHARACTER_CLASS) != 0) {
                    throw IllegalArgumentException("UNICODE_CHARACTER_CLASS flag not supported")
                }
                Pattern.compile("\\s", flags)
            }
        )
        // Android ICU parses unescaped `[:...:]` as POSIX/Unicode properties and throws
        // PatternSyntaxException on ART even though Desktop JVM accepts it silently.
        val unescapedIcuPosix = Regex("(?<!\\\\)\\[:|(?<!\\\\):\\]")
        for (field in CacV25FeatureExtractor::class.java.declaredFields) {
            if (field.type == Pattern::class.java) {
                field.isAccessible = true
                val pat = (field.get(CacV25FeatureExtractor) as Pattern).pattern()
                assertFalse(
                    "Android ICU regex hazard in ${field.name}: $pat",
                    unescapedIcuPosix.containsMatchIn(pat)
                )
            }
        }
    }

    @Test
    fun `canonicalizer tokenizer and feature helpers are deterministic and zero-unk`() {
        val clean = CacV25FeatureExtractor.canonicalizeV230(
            "回复 @测试用户 : 這是一個\u200b測試評論！加微 wx_abc12345 领券"
        )
        assertFalse(clean.contains("测试用户"))
        assertFalse(clean.contains("\u200b"))
        assertFalse(clean.contains("wx_abc12345"))
        assertTrue(clean.contains("这是一个测试评论"))
        assertTrue(clean.contains("<CONTACT_ID>"))

        // Synthetic ZeroUnkWordPieceTokenizerV210 test (checks astral emoji byte fallback + added token + zero [UNK])
        val tmp = Files.createTempFile("tok_v210", ".json").toFile()
        try {
            val vocabObj = JSONObject()
                .put("[PAD]", 0).put("[CLS]", 1).put("[SEP]", 2).put("[MASK]", 3)
                .put("<REPLY_HDR>", 4).put("<MENTION>", 5).put("<URL>", 6).put("[UNK]", 7)
                .put("你", 8).put("好", 9).put("a", 10).put("##b", 11).put("b", 12)
            val byteOff = 13
            for (b in 0 until 256) {
                vocabObj.put(String.format("<0x%02X>", b), byteOff + b)
            }
            val tokJson = JSONObject()
                .put("added_tokens", org.json.JSONArray().put(JSONObject().put("id", 5).put("content", "<MENTION>")))
                .put("normalizer", JSONObject().put("type", "BertNormalizer").put("clean_text", true).put("handle_chinese_chars", true).put("lowercase", true))
                .put("model", JSONObject().put("type", "WordPiece").put("unk_token", "[UNK]").put("continuing_subword_prefix", "##").put("vocab", vocabObj))
            tmp.writeText(tokJson.toString(), StandardCharsets.UTF_8)

            val tok = ZeroUnkWordPieceTokenizerV210(tmp)
            val enc = tok.encodeWithOffsets("<MENTION>你好AB 🚀")
            assertTrue("Must never emit [UNK]", enc.ids.none { it == tok.unkId })
            assertEquals(5, enc.ids[0])
            assertEquals(8, enc.ids[1])
            assertEquals(9, enc.ids[2])
            assertEquals(10, enc.ids[3])
            assertEquals(11, enc.ids[4])
            // 🚀 is 4 UTF-8 bytes (F0 9F 9A 80), all mapped to the single code point offset [14, 15)
            assertEquals(9, enc.ids.size)
            assertEquals(byteOff + 0xF0, enc.ids[5])
            assertEquals(14, enc.offsets[5 * 2])
            assertEquals(15, enc.offsets[5 * 2 + 1])
        } finally {
            tmp.delete()
        }
    }

    @Test
    fun `end to end golden numerical parity against certified v250 bootable zip`() {
        val zipPath = System.getProperty("bilab.cacV25BootZip")
            ?.takeIf { it.isNotBlank() }
            ?: System.getenv("BILAB_CAC_V25_BOOT_ZIP")?.takeIf { it.isNotBlank() }
        assumeTrue("Set BILAB_CAC_V25_BOOT_ZIP to run certified v2.5.0 bootable zip parity", zipPath != null)
        val bootZip = File(zipPath!!)
        assumeTrue("Certified MeguvizCAC v2.5.0 bootable zip not present at $zipPath", bootZip.isFile)

        val goldenStream = javaClass.classLoader!!.getResourceAsStream("cac_v25_golden_20.json")
        assertNotNull("Missing test resource cac_v25_golden_20.json", goldenStream)
        val goldenRoot = JSONObject(goldenStream!!.bufferedReader(StandardCharsets.UTF_8).readText())
        val samplesArr = goldenRoot.getJSONArray("samples")
        assertEquals(20, samplesArr.length())

        val texts = List(samplesArr.length()) { samplesArr.getJSONObject(it).getString("text") }
        val expectedLogits = DoubleArray(samplesArr.length()) { samplesArr.getJSONObject(it).getDouble("logit_ai") }
        val expectedProbsAi = DoubleArray(samplesArr.length()) { samplesArr.getJSONObject(it).getDouble("prob_ai") }
        val expectedProbsPromo = DoubleArray(samplesArr.length()) { samplesArr.getJSONObject(it).getDouble("prob_promo") }

        val workDir = Files.createTempDirectory("cac_v25_golden_e2e").toFile()
        try {
            val modelDir = File(workDir, "model").apply { mkdirs() }
            ZipFile(bootZip).use { zf ->
                val entries = zf.entries()
                while (entries.hasMoreElements()) {
                    val e = entries.nextElement()
                    if (!e.isDirectory) {
                        val out = File(modelDir, e.name.substringAfterLast('/'))
                        zf.getInputStream(e).use { inp -> out.outputStream().use { inp.copyTo(it) } }
                    }
                }
            }
            assertEquals(CommentModelFormat.CAC_V25_MGVZ12, UnifiedCommentOrtClassifier.detectFormat(modelDir))

            val env = OrtEnvironment.getEnvironment()
            val tColdStart = System.nanoTime()
            val coldBackend = CacV25Mgvz12OrtBackend.open(
                env = env,
                modelDir = modelDir,
                modelId = "meguvizcac_v2_5_0_apexprism_zenith_bootable_v12",
                intraOpThreads = 2
            )
            val coldMs = (System.nanoTime() - tColdStart) / 1_000_000.0
            try {
                assertFalse("First open must hydrate skeletons (cache miss)", coldBackend.hydratedCacheHit)

                val tInfer = System.nanoTime()
                val score = coldBackend.predictBatch(texts)
                val inferMs = (System.nanoTime() - tInfer) / 1_000_000.0
                val calProbs = requireNotNull(score.calibratedProbs) { "calibratedProbs must not be null" }
                val promoProbs = requireNotNull(score.promoProbs) { "promoProbs must not be null" }

                var maxLogitDiff = 0.0
                var maxProbAiDiff = 0.0
                var maxProbPromoDiff = 0.0
                for (i in texts.indices) {
                    val dL = abs(score.logits[i].toDouble() - expectedLogits[i])
                    val dP = abs(calProbs[i].toDouble() - expectedProbsAi[i])
                    val dPr = abs(promoProbs[i].toDouble() - expectedProbsPromo[i])
                    if (dL > maxLogitDiff) maxLogitDiff = dL
                    if (dP > maxProbAiDiff) maxProbAiDiff = dP
                    if (dPr > maxProbPromoDiff) maxProbPromoDiff = dPr
                    assertTrue(
                        "Sample[$i] logit diff $dL > 1e-4 (got=${score.logits[i]}, expected=${expectedLogits[i]})",
                        dL <= 1e-4
                    )
                    assertTrue(
                        "Sample[$i] prob_ai diff $dP > 1e-4 (got=${calProbs[i]}, expected=${expectedProbsAi[i]})",
                        dP <= 1e-4
                    )
                    assertTrue(
                        "Sample[$i] prob_promo diff $dPr > 1e-4 (got=${promoProbs[i]}, expected=${expectedProbsPromo[i]})",
                        dPr <= 1e-4
                    )
                }

                // Meta-V2.3 page-batch golden numerical parity
                val pageArr = goldenRoot.getJSONArray("page_fusion")
                val pageItems = List(pageArr.length()) { idx ->
                    val o = pageArr.getJSONObject(idx)
                    PluginCommentPageItem(
                        text = o.getString("text"),
                        postedEpochSec = o.getLong("posted_ts"),
                        isTop = o.getBoolean("is_top"),
                        replyCount = o.getInt("thread_reply_count"),
                        videoTitle = o.getString("video_title"),
                        videoId = o.getString("video_id")
                    )
                }
                val pageScore = coldBackend.predictPageBatch(pageItems)
                val pageProbs = requireNotNull(pageScore.calibratedProbs)
                var maxMetaLogitDiff = 0.0
                var maxMetaProbDiff = 0.0
                for (i in pageItems.indices) {
                    val o = pageArr.getJSONObject(i)
                    val dMl = abs(pageScore.logits[i].toDouble() - o.getDouble("fused_logit_ai"))
                    val dMp = abs(pageProbs[i].toDouble() - o.getDouble("fused_prob_ai"))
                    if (dMl > maxMetaLogitDiff) maxMetaLogitDiff = dMl
                    if (dMp > maxMetaProbDiff) maxMetaProbDiff = dMp
                    assertTrue("Meta-V2.3 page[$i] logit diff $dMl > 1e-4", dMl <= 1e-4)
                    assertTrue("Meta-V2.3 page[$i] prob diff $dMp > 1e-4", dMp <= 1e-4)
                }

                // Zero-mask zero-drift check on predictPageBatch (same 4-item batch -> bit-exact 0.0f drift!)
                val bareTexts = texts.take(4)
                val bareBase = coldBackend.predictBatch(bareTexts)
                val bareBaseProbs = requireNotNull(bareBase.calibratedProbs)
                val barePage = coldBackend.predictPageBatch(bareTexts.map { PluginCommentPageItem(text = it) })
                val bareProbs = requireNotNull(barePage.calibratedProbs)
                for (i in 0 until 4) {
                    assertEquals(bareBaseProbs[i], bareProbs[i], 0.0f)
                }

                println(
                    String.format(
                        "CAC v2.5.0 GOLDEN PARITY PASS: maxLogitDiff=%.2e maxProbAiDiff=%.2e maxProbPromoDiff=%.2e " +
                            "maxMetaLogitDiff=%.2e maxMetaProbDiff=%.2e coldOpenMs=%.1f infer20Ms=%.1f",
                        maxLogitDiff, maxProbAiDiff, maxProbPromoDiff, maxMetaLogitDiff, maxMetaProbDiff, coldMs, inferMs
                    )
                )
            } finally {
                coldBackend.close()
            }

            // Warm start must hit SHA-256 hydrated cache (zero re-unpacking) and match identically
            val tWarmStart = System.nanoTime()
            val warmBackend = CacV25Mgvz12OrtBackend.open(
                env = env,
                modelDir = modelDir,
                modelId = "meguvizcac_v2_5_0_apexprism_zenith_bootable_v12",
                intraOpThreads = 2
            )
            val warmMs = (System.nanoTime() - tWarmStart) / 1_000_000.0
            try {
                assertTrue("Second open must hit hydrated disk cache", warmBackend.hydratedCacheHit)
                val warmScore = warmBackend.predictBatch(texts.take(3))
                for (i in 0 until 3) {
                    assertEquals(expectedProbsAi[i], warmScore.calibratedProbs!![i].toDouble(), 1e-4)
                }
                println(String.format("CAC v2.5.0 WARM CACHE HIT PASS: warmOpenMs=%.1f", warmMs))
            } finally {
                warmBackend.close()
            }

            // Corrupted hydrated ONNX cache must auto-heal via clean re-hydration.
            val cacheRoot = File(modelDir, ".cac_v25_hydrated_cache")
            val deepHydrated = cacheRoot.walkTopDown().first { it.isFile && it.name == "v230_deep_fp32.hydrated.onnx" }
            deepHydrated.writeBytes(byteArrayOf(0x01, 0x02, 0x03, 0x04))
            val healedBackend = CacV25Mgvz12OrtBackend.open(
                env = env,
                modelDir = modelDir,
                modelId = "meguvizcac_v2_5_0_apexprism_zenith_bootable_v12",
                intraOpThreads = 2
            )
            try {
                assertFalse("Corrupted cache must trigger automatic re-hydration", healedBackend.hydratedCacheHit)
                val healedScore = healedBackend.predictBatch(texts.take(3))
                for (i in 0 until 3) {
                    assertEquals(expectedProbsAi[i], healedScore.calibratedProbs!![i].toDouble(), 1e-4)
                }
            } finally {
                healedBackend.close()
            }

            // Fused CharLM single-pass must match standalone extract9d / extractPh16 identically.
            val charLm = CompactCharLmV180.load(File(modelDir, "charlm_v180.bin"))
            for (sampleText in texts.take(5)) {
                val cl = CacV25FeatureExtractor.canonicalizeV230(sampleText)
                val cps = ZeroUnkWordPieceTokenizerV210.stringToCodePoints(cl)
                val fused = charLm.extractFusedR0AndLocal(cps)
                val standalone9 = charLm.extract9d(cps)
                val standalone16 = charLm.extractPh16(cps)
                for (k in standalone9.indices) assertEquals(standalone9[k], fused.lm9[k], 1e-6f)
                for (k in standalone16.indices) assertEquals(standalone16[k], fused.ph16[k], 1e-6f)
            }
        } finally {
            workDir.deleteRecursively()
        }
    }

    @Test
    fun `v320 tok_side20 augmentation satisfies P1 pad invariance and astral codepoint span projection`() {
        // 7 valid tokens padded to L=8 vs L=16 with adversarial noise in padding positions
        val validPpl = floatArrayOf(1.2f, 2.5f, 0.8f, 3.1f, 2.9f, 1.0f, 4.4f)
        fun runWithPad(seqLen: Int): FloatArray {
            val ts12 = FloatArray(seqLen * 12) { idx -> if (idx / 12 >= validPpl.size) 77.5f else 0.25f }
            val msk = FloatArray(seqLen) { t -> if (t < validPpl.size) 1.0f else 0.0f }
            for (t in validPpl.indices) ts12[t * 12] = validPpl[t]
            val txt = "🚀🔥首先，这个模型支持\n1. 多维评测，联系 vx 199元！"
            return CacV25FeatureExtractor.augmentTokSide12To20(ts12, msk, 1, seqLen, listOf(txt))
        }
        val out8 = runWithPad(8)
        val out16 = runWithPad(16)
        // Strict P1 === 0.0f across all 20 channels for every valid token
        for (t in validPpl.indices) {
            for (c in 0 until 20) {
                assertEquals("P1 mismatch at t=$t c=$c", out8[t * 20 + c], out16[t * 20 + c], 0.0f)
            }
        }
        // Padding tokens must stay exact 0.0f across all 20 channels
        for (t in validPpl.size until 16) {
            for (c in 0 until 20) {
                assertEquals("Pad bleed at t=$t c=$c", 0.0f, out16[t * 20 + c], 0.0f)
            }
        }
        // Structural masks ch17 (enum: "首先"/"1."), ch18 (newline), ch19 (contact/price: "vx"/"199元") all fire
        assertTrue((0 until validPpl.size).any { t -> out8[t * 20 + 17] == 1.0f })
        assertTrue((0 until validPpl.size).any { t -> out8[t * 20 + 18] == 1.0f })
        assertTrue((0 until validPpl.size).any { t -> out8[t * 20 + 19] == 1.0f })
        // ch12 velocity at t=0 is 0; ch13 accel at t=0 and t=validLen-1 is 0
        assertEquals(0.0f, out8[12], 0.0f)
        assertEquals(0.0f, out8[13], 0.0f)
        assertEquals(0.0f, out8[(validPpl.size - 1) * 20 + 13], 0.0f)
    }

    @Test
    fun `v320 arch5 foveated 3-zone windowing produces sorted duplicate-free exact indices`() {
        val idxsShort = CacV25FeatureExtractor.selectFoveated3ZoneIndices(300)
        assertEquals(300, idxsShort.size)
        assertEquals(0, idxsShort.first())
        assertEquals(299, idxsShort.last())

        val idxsSingle = CacV25FeatureExtractor.selectFoveated3ZoneIndices(
            seqLen = 900,
            r0AiPeakRel = 0.55,
            r0PrPeakRel = 0.50,
            prSuspWeight = 0.10
        )
        assertEquals(512, idxsSingle.size)
        for (k in 1 until idxsSingle.size) {
            assertTrue("Indices must be strictly increasing", idxsSingle[k] > idxsSingle[k - 1])
        }

        val idxsDual = CacV25FeatureExtractor.selectFoveated3ZoneIndices(
            seqLen = 1000,
            r0AiPeakRel = 0.35,
            r0PrPeakRel = 0.72,
            prSuspWeight = 0.85
        )
        assertEquals(512, idxsDual.size)
        for (k in 1 until idxsDual.size) {
            assertTrue("Dual-peak indices must be strictly increasing", idxsDual[k] > idxsDual[k - 1])
        }

        val longAstral = "🚀".repeat(600) + "尾"
        val assembled = CacV25FeatureExtractor.assembleFoveated3ZoneText(longAstral, r0AiPeakRel = 0.5)
        assertEquals(512, assembled.codePointCount(0, assembled.length))
        assertTrue(assembled.endsWith("尾"))
    }

    @Test
    fun `v320 meta40 feature extractor matches python golden matrix and zero-anchors clean videos`() {
        val goldenStream = javaClass.classLoader!!.getResourceAsStream("cac_v320_golden_20.json")
        assertNotNull("Missing test resource cac_v320_golden_20.json", goldenStream)
        val goldenRoot = JSONObject(goldenStream!!.bufferedReader(StandardCharsets.UTF_8).readText())
        val pageArr = goldenRoot.getJSONArray("page_fusion")
        val n = pageArr.length()
        assertTrue(n >= 4)

        val items = List(n) { idx ->
            val o = pageArr.getJSONObject(idx)
            PluginCommentPageItem(
                text = o.getString("text"),
                postedEpochSec = o.getLong("posted_ts"),
                isTop = o.getBoolean("is_top"),
                replyCount = o.getInt("thread_reply_count"),
                videoTitle = o.getString("video_title"),
                videoId = o.getString("video_id")
            )
        }
        val peerProbs = DoubleArray(n) { idx ->
            val pc = pageArr.getJSONObject(idx).getDouble("base_prob_ai").coerceIn(1e-5, 1.0 - 1e-5)
            val z = kotlin.math.ln(pc / (1.0 - pc))
            1.0 / (1.0 + kotlin.math.exp(-(z / 1.6).coerceIn(-30.0, 30.0)))
        }

        val batch = CacV25FeatureExtractor.extractMetaBatch(
            items = items,
            peerProbs = peerProbs,
            featDim = CacV25FeatureExtractor.META_V25_DIM,
            useCohort = true
        )
        assertEquals(40, batch.featDim)
        var maxFeatDiff = 0.0
        for (i in 0 until n) {
            val expectedMeta40 = pageArr.getJSONObject(i).getJSONArray("meta40")
            assertEquals(40, expectedMeta40.length())
            for (c in 0 until 40) {
                val actual = batch.meta32[i * 40 + c].toDouble()
                val expected = expectedMeta40.getDouble(c)
                val diff = abs(actual - expected)
                if (diff > maxFeatDiff) maxFeatDiff = diff
                assertTrue(
                    "meta40[$i,$c] diff=$diff > 1e-4 (got=$actual, expected=$expected)",
                    diff <= 1e-4
                )
            }
        }
        println(String.format("META40 GOLDEN FEATURE PARITY PASS: maxFeatDiff=%.2e (8x40=320 values)", maxFeatDiff))

        // Clean-section zero-anchor check: when all peers have prob <= 0.20 (p_hard == 0), cols 36..39 must be exact 0.0f
        val cleanPeers = DoubleArray(n) { 0.05 }
        val cleanBatch = CacV25FeatureExtractor.extractMetaBatch(items, cleanPeers, featDim = 40, useCohort = true)
        for (i in 0 until n) {
            for (c in 36 until 40) {
                assertEquals("Clean video meta40[$i,$c] must be zero-anchored", 0.0f, cleanBatch.meta32[i * 40 + c], 0.0f)
            }
        }
    }

    @Test
    fun `end to end golden numerical parity against certified v320 bootable zip`() {
        val zipPath = System.getProperty("bilab.cacV320BootZip")
            ?.takeIf { it.isNotBlank() }
            ?: System.getenv("BILAB_CAC_V320_BOOT_ZIP")?.takeIf { it.isNotBlank() }
        assumeTrue("Set BILAB_CAC_V320_BOOT_ZIP to run certified v3.2.0 bootable zip parity", zipPath != null)
        val bootZip = File(zipPath!!)
        assumeTrue("Certified MeguvizCAC v3.2.0 bootable zip not present at $zipPath", bootZip.isFile)

        val goldenStream = javaClass.classLoader!!.getResourceAsStream("cac_v320_golden_20.json")
        assertNotNull("Missing test resource cac_v320_golden_20.json", goldenStream)
        val goldenRoot = JSONObject(goldenStream!!.bufferedReader(StandardCharsets.UTF_8).readText())
        val samplesArr = goldenRoot.getJSONArray("samples")
        val benchArr = goldenRoot.getJSONArray("benchmark_20")
        assertEquals(20, samplesArr.length())
        assertEquals(20, benchArr.length())

        val texts = List(samplesArr.length()) { samplesArr.getJSONObject(it).getString("text") }
        val expectedLogits = DoubleArray(samplesArr.length()) { samplesArr.getJSONObject(it).getDouble("logit_ai") }
        val expectedProbsAi = DoubleArray(samplesArr.length()) { samplesArr.getJSONObject(it).getDouble("prob_ai") }
        val expectedProbsPromo = DoubleArray(samplesArr.length()) { samplesArr.getJSONObject(it).getDouble("prob_promo") }

        val benchTexts = List(benchArr.length()) { benchArr.getJSONObject(it).getString("text") }
        val benchExpectedLogits = DoubleArray(benchArr.length()) { benchArr.getJSONObject(it).getDouble("logit_ai") }
        val benchExpectedProbsAi = DoubleArray(benchArr.length()) { benchArr.getJSONObject(it).getDouble("prob_ai") }
        val benchExpectedProbsPromo = DoubleArray(benchArr.length()) { benchArr.getJSONObject(it).getDouble("prob_promo") }

        val workDir = Files.createTempDirectory("cac_v320_golden_e2e").toFile()
        try {
            val modelDir = File(workDir, "model").apply { mkdirs() }
            ZipFile(bootZip).use { zf ->
                val entries = zf.entries()
                while (entries.hasMoreElements()) {
                    val e = entries.nextElement()
                    if (!e.isDirectory) {
                        val out = File(modelDir, e.name.substringAfterLast('/'))
                        zf.getInputStream(e).use { inp -> out.outputStream().use { inp.copyTo(it) } }
                    }
                }
            }
            assertEquals(CommentModelFormat.CAC_V25_MGVZ12, UnifiedCommentOrtClassifier.detectFormat(modelDir))

            val env = OrtEnvironment.getEnvironment()
            val tColdStart = System.nanoTime()
            val coldBackend = CacV25Mgvz12OrtBackend.open(
                env = env,
                modelDir = modelDir,
                modelId = "meguvizcac_v3_2_0_aegisprism_zenith_crown_bootable_v12",
                intraOpThreads = 2
            )
            val coldMs = (System.nanoTime() - tColdStart) / 1_000_000.0
            try {
                assertFalse("First open must hydrate skeletons (cache miss)", coldBackend.hydratedCacheHit)

                val tInfer = System.nanoTime()
                val score = coldBackend.predictBatch(texts)
                val inferMs = (System.nanoTime() - tInfer) / 1_000_000.0
                val calProbs = requireNotNull(score.calibratedProbs)
                val promoProbs = requireNotNull(score.promoProbs)

                var maxLogitDiff = 0.0
                var maxProbAiDiff = 0.0
                var maxProbPromoDiff = 0.0
                for (i in texts.indices) {
                    val dL = abs(score.logits[i].toDouble() - expectedLogits[i])
                    val dP = abs(calProbs[i].toDouble() - expectedProbsAi[i])
                    val dPr = abs(promoProbs[i].toDouble() - expectedProbsPromo[i])
                    if (dL > maxLogitDiff) maxLogitDiff = dL
                    if (dP > maxProbAiDiff) maxProbAiDiff = dP
                    if (dPr > maxProbPromoDiff) maxProbPromoDiff = dPr
                    assertTrue(
                        "v3.2.0 Sample[$i] logit diff $dL > 1e-4 (got=${score.logits[i]}, expected=${expectedLogits[i]})",
                        dL <= 1e-4
                    )
                    assertTrue(
                        "v3.2.0 Sample[$i] prob_ai diff $dP > 1e-4 (got=${calProbs[i]}, expected=${expectedProbsAi[i]})",
                        dP <= 1e-4
                    )
                    assertTrue(
                        "v3.2.0 Sample[$i] prob_promo diff $dPr > 1e-4 (got=${promoProbs[i]}, expected=${expectedProbsPromo[i]})",
                        dPr <= 1e-4
                    )
                }

                // Exact 20-comment CommentModelLocalBenchmark suite parity
                val benchScore = coldBackend.predictBatch(benchTexts)
                val benchCalProbs = requireNotNull(benchScore.calibratedProbs)
                val benchPromoProbs = requireNotNull(benchScore.promoProbs)
                var maxBenchDiff = 0.0
                for (i in benchTexts.indices) {
                    val dL = abs(benchScore.logits[i].toDouble() - benchExpectedLogits[i])
                    val dP = abs(benchCalProbs[i].toDouble() - benchExpectedProbsAi[i])
                    val dPr = abs(benchPromoProbs[i].toDouble() - benchExpectedProbsPromo[i])
                    val m = maxOf(dL, dP, dPr)
                    if (m > maxBenchDiff) maxBenchDiff = m
                    assertTrue("v3.2.0 Benchmark[$i] diff $m > 1e-4", m <= 1e-4)
                }

                // Meta-V2.5 (meta40) page-batch golden numerical parity
                val pageArr = goldenRoot.getJSONArray("page_fusion")
                val pageItems = List(pageArr.length()) { idx ->
                    val o = pageArr.getJSONObject(idx)
                    PluginCommentPageItem(
                        text = o.getString("text"),
                        postedEpochSec = o.getLong("posted_ts"),
                        isTop = o.getBoolean("is_top"),
                        replyCount = o.getInt("thread_reply_count"),
                        videoTitle = o.getString("video_title"),
                        videoId = o.getString("video_id")
                    )
                }
                val pageScore = coldBackend.predictPageBatch(pageItems)
                val pageProbs = requireNotNull(pageScore.calibratedProbs)
                var maxMetaLogitDiff = 0.0
                var maxMetaProbDiff = 0.0
                for (i in pageItems.indices) {
                    val o = pageArr.getJSONObject(i)
                    val dMl = abs(pageScore.logits[i].toDouble() - o.getDouble("fused_logit_ai"))
                    val dMp = abs(pageProbs[i].toDouble() - o.getDouble("fused_prob_ai"))
                    if (dMl > maxMetaLogitDiff) maxMetaLogitDiff = dMl
                    if (dMp > maxMetaProbDiff) maxMetaProbDiff = dMp
                    assertTrue("Meta-V2.5 page[$i] logit diff $dMl > 1e-4", dMl <= 1e-4)
                    assertTrue("Meta-V2.5 page[$i] prob diff $dMp > 1e-4", dMp <= 1e-4)
                }

                // Zero-mask zero-drift check on predictPageBatch
                val bareTexts = texts.take(4)
                val bareBase = coldBackend.predictBatch(bareTexts)
                val bareBaseProbs = requireNotNull(bareBase.calibratedProbs)
                val barePage = coldBackend.predictPageBatch(bareTexts.map { PluginCommentPageItem(text = it) })
                val bareProbs = requireNotNull(barePage.calibratedProbs)
                for (i in 0 until 4) {
                    assertEquals(bareBaseProbs[i], bareProbs[i], 0.0f)
                }

                println(
                    String.format(
                        "CAC v3.2.0 GOLDEN PARITY PASS: maxLogitDiff=%.2e maxProbAiDiff=%.2e maxProbPromoDiff=%.2e " +
                            "maxBenchDiff=%.2e maxMetaLogitDiff=%.2e maxMetaProbDiff=%.2e coldOpenMs=%.1f infer20Ms=%.1f",
                        maxLogitDiff, maxProbAiDiff, maxProbPromoDiff, maxBenchDiff,
                        maxMetaLogitDiff, maxMetaProbDiff, coldMs, inferMs
                    )
                )
            } finally {
                coldBackend.close()
            }

            // Warm start cache hit check
            val warmBackend = CacV25Mgvz12OrtBackend.open(
                env = env,
                modelDir = modelDir,
                modelId = "meguvizcac_v3_2_0_aegisprism_zenith_crown_bootable_v12",
                intraOpThreads = 2
            )
            try {
                assertTrue("Second v3.2.0 open must hit hydrated disk cache", warmBackend.hydratedCacheHit)
                val warmScore = warmBackend.predictBatch(texts.take(3))
                for (i in 0 until 3) {
                    assertEquals(expectedProbsAi[i], warmScore.calibratedProbs!![i].toDouble(), 1e-4)
                }
            } finally {
                warmBackend.close()
            }
        } finally {
            workDir.deleteRecursively()
        }
    }

    private fun floatToFp16Bits(value: Float): Int {
        val fbits = java.lang.Float.floatToIntBits(value)
        val sign = (fbits ushr 16) and 0x8000
        var exp = ((fbits ushr 23) and 0xFF) - 127 + 15
        var mant = (fbits and 0x7FFFFF) ushr 13
        if (exp <= 0) {
            return sign
        } else if (exp >= 31) {
            return sign or 0x7C00
        }
        return sign or (exp shl 10) or mant
    }
}

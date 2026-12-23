// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.bilab.plugin.comment.classifier

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import ai.onnxruntime.TensorInfo
import com.bilab.plugin.api.spi.PluginCommentBatchScore
import org.json.JSONObject
import java.io.File
import java.nio.FloatBuffer
import java.nio.LongBuffer
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.util.Arrays
import java.util.Locale
import kotlin.math.exp
import kotlin.math.ln

internal fun resolveCacModelFile(modelDir: File, name: String): File {
    require(name.isNotBlank() && '/' !in name && '\\' !in name && name.endsWith(".onnx", ignoreCase = true)) {
        "Invalid ONNX model file name"
    }
    val file = File(modelDir, name)
    require(Files.isRegularFile(file.toPath(), NOFOLLOW_LINKS) && file.canonicalFile.parentFile == modelDir.canonicalFile) {
        "ONNX model file must be in its model directory"
    }
    return file
}

internal enum class OrtWorkers { PRIVATE_SLEEPING, PRIVATE_BOUNDED_SPIN, SHARED_CASCADE }

internal object OrtTensorCompat {
    fun openSession(
        environment: OrtEnvironment,
        modelFile: File,
        threads: Int,
        workers: OrtWorkers = OrtWorkers.PRIVATE_SLEEPING
    ): OrtSession =
        OrtSession.SessionOptions().use { opts ->
            opts.setExecutionMode(OrtSession.SessionOptions.ExecutionMode.SEQUENTIAL)
            opts.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
            if (workers == OrtWorkers.SHARED_CASCADE) {
                opts.disablePerSessionThreads()
            } else {
                opts.setIntraOpNumThreads(threads.coerceIn(1, 4))
                opts.setInterOpNumThreads(1)
                val spin = workers == OrtWorkers.PRIVATE_BOUNDED_SPIN
                opts.addConfigEntry("session.intra_op.allow_spinning", if (spin) "1" else "0")
                opts.addConfigEntry("session.inter_op.allow_spinning", "0")
                if (spin) {
                    opts.addConfigEntry("session.intra_op.spin_duration_us", "1000")
                    opts.addConfigEntry("session.intra_op.spin_backoff_max", "8")
                    opts.addConfigEntry("session.force_spinning_stop", "1")
                }
            }
            environment.createSession(modelFile.absolutePath, opts)
        }

    fun getTensorByNameOrIndex(res: OrtSession.Result, name: String, fallbackIndex: Int): OnnxTensor {
        val opt = res.get(name)
        if (opt.isPresent) {
            return opt.get() as OnnxTensor
        }
        return res[fallbackIndex] as OnnxTensor
    }

    fun readFloat1D(res: OrtSession.Result, fallbackIndex: Int, bs: Int, name: String? = null): FloatArray {
        val tensor = if (name != null) getTensorByNameOrIndex(res, name, fallbackIndex) else res[fallbackIndex] as OnnxTensor
        val buf = tensor.floatBuffer
        val available = buf.remaining()
        val copyCount = minOf(bs, available)
        val out = FloatArray(bs)
        if (copyCount > 0) {
            buf.get(out, 0, copyCount)
        }
        return out
    }

    fun readFloatTensorData(tensor: OnnxTensor): Pair<FloatArray, LongArray> {
        val info = tensor.info as TensorInfo
        val buf = tensor.floatBuffer
        val out = FloatArray(buf.remaining())
        buf.get(out)
        return out to info.shape
    }
}

/**
 * Dual-graph INT8 QAT Ouro adaptive early-exit backend matching `MeguvizCAC/meguviz_cac/v03_runtime.py`.
 */
internal class CacV03LoopOrtBackend(
    private val environment: OrtEnvironment,
    private val modelDir: File,
    private val tierLabel: String,
    intraOpThreads: Int
) : AutoCloseable {

    private val manifest = JSONObject(File(modelDir, "manifest.json").readText(StandardCharsets.UTF_8))
    private val maxLen = manifest.optInt("max_len", CacByteFallbackTokenizer.DEFAULT_MAX_LEN)
    private val headChars = manifest.optInt("head_chars", CacByteFallbackTokenizer.DEFAULT_HEAD_CHARS)
    private val tailChars = manifest.optInt("tail_chars", CacByteFallbackTokenizer.DEFAULT_TAIL_CHARS)
    private val numLoops = manifest.optInt("num_loops", 4).coerceAtLeast(1)
    private val normalMaxLoops = manifest.optInt("normal_max_loops", minOf(3, numLoops)).coerceIn(1, numLoops)
    private val byteOffset = manifest.optInt("byte_offset", CacByteFallbackTokenizer.BASE_VOCAB_SIZE)

    private val exitPolicy = manifest.optJSONObject("exit_policy")
    private val exitLow = exitPolicy?.optDouble("exit_low", 0.25)?.toFloat() ?: 0.25f
    private val exitHigh = exitPolicy?.optDouble("exit_high", 0.85)?.toFloat() ?: 0.85f
    private val haltThreshold = exitPolicy?.optDouble("halt_threshold", 0.85)?.toFloat() ?: 0.85f

    private val tokenizer = CacByteFallbackTokenizer.load(
        modelDir = modelDir,
        byteFallback = true,
        defaultLowercase = false,
        byteOffset = byteOffset
    )
    private val preludeFile = resolveCacModelFile(modelDir, manifest.optString("prelude_file", "prelude.onnx"))
    private val coreFile = resolveCacModelFile(modelDir, manifest.optString("core_file", "core_step.onnx"))
    private val workers = if (intraOpThreads > 1) OrtWorkers.PRIVATE_BOUNDED_SPIN else OrtWorkers.PRIVATE_SLEEPING
    private val preludeSess = OrtTensorCompat.openSession(environment, preludeFile, intraOpThreads, workers)
    private val coreSess = OrtTensorCompat.openSession(environment, coreFile, intraOpThreads, workers)
    private val stepIdShape: LongArray = run {
        val info = coreSess.inputInfo["step_id"]?.info as? TensorInfo
        val shape = info?.shape
        if (shape != null && shape.size == 1) longArrayOf(1L) else longArrayOf()
    }

    fun predictBatch(texts: List<String>): PluginCommentBatchScore {
        if (texts.isEmpty()) {
            return PluginCommentBatchScore(FloatArray(0), emptyArray(), 0, FloatArray(0))
        }
        val encoded = Array(texts.size) { i ->
            tokenizer.encodeIds(texts[i], maxLen = maxLen, headChars = headChars, tailChars = tailChars)
        }
        val lengths = IntArray(texts.size) { encoded[it].size }
        val microBatches = CacByteFallbackTokenizer.packLengthBuckets(lengths, maxBatch = 32)
        val outProbs = FloatArray(texts.size) { 0.5f }
        val outLogits = FloatArray(texts.size)
        val usedTiers = Array(texts.size) { tierLabel }

        for (mb in microBatches) {
            runMicroBatch(mb, encoded, lengths, outProbs, outLogits)
        }
        return PluginCommentBatchScore(
            logits = outLogits,
            usedTiers = usedTiers,
            escalatedCount = 0,
            calibratedProbs = outProbs
        )
    }

    private fun runMicroBatch(
        mb: IntArray,
        encoded: Array<LongArray>,
        lengths: IntArray,
        outProbs: FloatArray,
        outLogits: FloatArray
    ) {
        val bs = mb.size
        var maxSeq = 1
        for (origIdx in mb) {
            if (lengths[origIdx] > maxSeq) maxSeq = lengths[origIdx]
        }
        val initIds = LongArray(bs * maxSeq)
        if (tokenizer.padId != 0) Arrays.fill(initIds, tokenizer.padId.toLong())
        var curMask = LongArray(bs * maxSeq)
        for (row in 0 until bs) {
            val seq = encoded[mb[row]]
            System.arraycopy(seq, 0, initIds, row * maxSeq, seq.size)
            Arrays.fill(curMask, row * maxSeq, row * maxSeq + seq.size, 1L)
        }

        val preludeShape = longArrayOf(bs.toLong(), maxSeq.toLong())
        var curH0Data: FloatArray
        var embedDim: Int
        val tInitIds = OnnxTensor.createTensor(environment, LongBuffer.wrap(initIds), preludeShape)
        var tInitMask: OnnxTensor? = null
        try {
            tInitMask = OnnxTensor.createTensor(environment, LongBuffer.wrap(curMask), preludeShape)
            preludeSess.run(mapOf("input_ids" to tInitIds, "attention_mask" to tInitMask)).use { res ->
                val h0Tensor = OrtTensorCompat.getTensorByNameOrIndex(res, "h0", 0)
                val (data, shape) = OrtTensorCompat.readFloatTensorData(h0Tensor)
                require(shape.size == 3 && shape[0].toInt() == bs) {
                    "Unexpected prelude h0 shape: ${shape.contentToString()}"
                }
                embedDim = shape[2].toInt()
                curH0Data = data
            }
        } finally {
            runCatching { tInitMask?.close() }
            runCatching { tInitIds.close() }
        }

        var curZData = curH0Data
        var activeOrig = IntArray(bs) { mb[it] }
        var surv = FloatArray(bs) { 1.0f }
        var curSeq = maxSeq

        for (step in 0 until normalMaxLoops) {
            val curB = activeOrig.size
            if (curB == 0) break

            val featShape = longArrayOf(curB.toLong(), curSeq.toLong(), embedDim.toLong())
            val maskShape = longArrayOf(curB.toLong(), curSeq.toLong())
            val tZPrev = OnnxTensor.createTensor(environment, FloatBuffer.wrap(curZData), featShape)
            var tH0: OnnxTensor? = null
            var tMask: OnnxTensor? = null
            var tStep: OnnxTensor? = null
            var nextZData: FloatArray
            val stepProb: FloatArray
            val stepLogit: FloatArray
            val haltProb: FloatArray
            try {
                tH0 = OnnxTensor.createTensor(environment, FloatBuffer.wrap(curH0Data), featShape)
                tMask = OnnxTensor.createTensor(environment, LongBuffer.wrap(curMask), maskShape)
                tStep = OnnxTensor.createTensor(environment, LongBuffer.wrap(longArrayOf(step.toLong())), stepIdShape)
                coreSess.run(
                    mapOf("z_prev" to tZPrev, "h0" to tH0, "attention_mask" to tMask, "step_id" to tStep)
                ).use { res ->
                    val zTensor = OrtTensorCompat.getTensorByNameOrIndex(res, "z_next", 0)
                    nextZData = OrtTensorCompat.readFloatTensorData(zTensor).first
                    stepProb = OrtTensorCompat.readFloat1D(res, 1, curB, name = "prob")
                    stepLogit = OrtTensorCompat.readFloat1D(res, 2, curB, name = "logit")
                    haltProb = OrtTensorCompat.readFloat1D(res, 3, curB, name = "halt_prob")
                }
            } finally {
                runCatching { tStep?.close() }
                runCatching { tMask?.close() }
                runCatching { tH0?.close() }
                runCatching { tZPrev.close() }
            }

            val keepRows = ArrayList<Int>(curB)
            val isLastStep = step == normalMaxLoops - 1
            for (row in 0 until curB) {
                surv[row] *= (1.0f - haltProb[row].coerceIn(0.0f, 1.0f))
                val cumHalt = 1.0f - surv[row]
                val p = stepProb[row]
                val shouldExit = isLastStep || p <= exitLow || p >= exitHigh || cumHalt >= haltThreshold
                if (shouldExit) {
                    val orig = activeOrig[row]
                    outProbs[orig] = p
                    outLogits[orig] = stepLogit[row]
                } else {
                    keepRows += row
                }
            }
            if (keepRows.isEmpty()) break

            val nextB = keepRows.size
            var maxActiveSeq = 1
            for (row in keepRows) {
                var rowLen = 0
                val maskBase = row * curSeq
                for (c in 0 until curSeq) {
                    if (curMask[maskBase + c] != 0L) rowLen++
                }
                if (rowLen > maxActiveSeq) maxActiveSeq = rowLen
            }
            val nextSeq = minOf(curSeq, maxActiveSeq.coerceAtLeast(1))
            val compactedOrig = IntArray(nextB)
            val compactedSurv = FloatArray(nextB)
            val compactedMask = LongArray(nextB * nextSeq)
            val rowStrideSrc = curSeq * embedDim
            val rowStrideDst = nextSeq * embedDim
            val compactedZ = FloatArray(nextB * rowStrideDst)
            val compactedH0 = FloatArray(nextB * rowStrideDst)

            for (dstRow in 0 until nextB) {
                val srcRow = keepRows[dstRow]
                compactedOrig[dstRow] = activeOrig[srcRow]
                compactedSurv[dstRow] = surv[srcRow]
                System.arraycopy(curMask, srcRow * curSeq, compactedMask, dstRow * nextSeq, nextSeq)
                System.arraycopy(nextZData, srcRow * rowStrideSrc, compactedZ, dstRow * rowStrideDst, rowStrideDst)
                System.arraycopy(curH0Data, srcRow * rowStrideSrc, compactedH0, dstRow * rowStrideDst, rowStrideDst)
            }
            activeOrig = compactedOrig
            surv = compactedSurv
            curMask = compactedMask
            curZData = compactedZ
            curH0Data = compactedH0
            curSeq = nextSeq
        }
    }

    override fun close() {
        runCatching { coreSess.close() }
        runCatching { preludeSess.close() }
    }
}

/**
 * Single-graph INT8 backend matching `MeguvizCAC v0.2` (`verify_onnx.py`).
 */
internal class CacV02OrtBackend(
    private val environment: OrtEnvironment,
    modelDir: File,
    private val tierLabel: String,
    intraOpThreads: Int
) : AutoCloseable {

    private val manifest = File(modelDir, "manifest.json").let { mf ->
        if (mf.isFile) JSONObject(mf.readText(StandardCharsets.UTF_8)) else JSONObject()
    }
    private val maxLen = manifest.optInt("max_len", CacByteFallbackTokenizer.DEFAULT_MAX_LEN)
    private val headChars = manifest.optInt("head_chars", CacByteFallbackTokenizer.DEFAULT_HEAD_CHARS)
    private val tailChars = manifest.optInt("tail_chars", CacByteFallbackTokenizer.DEFAULT_TAIL_CHARS)

    private val tokenizer = CacByteFallbackTokenizer.load(
        modelDir = modelDir,
        byteFallback = false,
        defaultLowercase = false
    )
    private val onnxFile = resolveV02OnnxFile(modelDir, manifest)
    private val workers = if (intraOpThreads > 1) OrtWorkers.PRIVATE_BOUNDED_SPIN else OrtWorkers.PRIVATE_SLEEPING
    private val session = OrtTensorCompat.openSession(environment, onnxFile, intraOpThreads, workers)
    private val needsTokenTypeIds = "token_type_ids" in session.inputNames
    private val firstOutputName = session.outputNames.firstOrNull()?.lowercase(Locale.ROOT).orEmpty()

    fun predictBatch(texts: List<String>): PluginCommentBatchScore {
        if (texts.isEmpty()) {
            return PluginCommentBatchScore(FloatArray(0), emptyArray(), 0, FloatArray(0))
        }
        val encoded = Array(texts.size) { i ->
            tokenizer.encodeIds(texts[i], maxLen = maxLen, headChars = headChars, tailChars = tailChars)
        }
        val lengths = IntArray(texts.size) { encoded[it].size }
        val microBatches = CacByteFallbackTokenizer.packLengthBuckets(lengths, maxBatch = 32)
        val outProbs = FloatArray(texts.size) { 0.5f }
        val outLogits = FloatArray(texts.size)
        val usedTiers = Array(texts.size) { tierLabel }

        for (mb in microBatches) {
            val bs = mb.size
            var maxSeq = 1
            for (origIdx in mb) {
                if (lengths[origIdx] > maxSeq) maxSeq = lengths[origIdx]
            }
            val ids = LongArray(bs * maxSeq)
            val mask = LongArray(bs * maxSeq)
            if (tokenizer.padId != 0) Arrays.fill(ids, tokenizer.padId.toLong())
            for (row in 0 until bs) {
                val seq = encoded[mb[row]]
                System.arraycopy(seq, 0, ids, row * maxSeq, seq.size)
                Arrays.fill(mask, row * maxSeq, row * maxSeq + seq.size, 1L)
            }
            val shape = longArrayOf(bs.toLong(), maxSeq.toLong())
            val tIds = OnnxTensor.createTensor(environment, LongBuffer.wrap(ids), shape)
            var tMask: OnnxTensor? = null
            var tTypeIds: OnnxTensor? = null
            try {
                tMask = OnnxTensor.createTensor(environment, LongBuffer.wrap(mask), shape)
                val inputs = HashMap<String, OnnxTensor>(4).apply {
                    put("input_ids", tIds)
                    put("attention_mask", tMask)
                    if (needsTokenTypeIds) {
                        tTypeIds = OnnxTensor.createTensor(environment, LongBuffer.wrap(LongArray(bs * maxSeq)), shape)
                        put("token_type_ids", tTypeIds!!)
                    }
                }
                session.run(inputs).use { res ->
                    val (probs, logits) = decodeV02Outputs(res, bs, firstOutputName)
                    for (row in 0 until bs) {
                        val orig = mb[row]
                        outProbs[orig] = probs[row]
                        outLogits[orig] = logits[row]
                    }
                }
            } finally {
                runCatching { tTypeIds?.close() }
                runCatching { tMask?.close() }
                runCatching { tIds.close() }
            }
        }
        return PluginCommentBatchScore(
            logits = outLogits,
            usedTiers = usedTiers,
            escalatedCount = 0,
            calibratedProbs = outProbs
        )
    }

    override fun close() {
        runCatching { session.close() }
    }

    companion object {
        internal fun decodeV02Outputs(
            res: OrtSession.Result,
            bs: Int,
            firstOutputName: String
        ): Pair<FloatArray, FloatArray> {
            val probOpt = res.get("prob")
            val logitOpt = res.get("logit")
            if (probOpt.isPresent) {
                val probs = OrtTensorCompat.readFloat1D(res, 0, bs, name = "prob")
                val logits = if (logitOpt.isPresent) {
                    OrtTensorCompat.readFloat1D(res, 1, bs, name = "logit")
                } else if (res.size() > 1) {
                    OrtTensorCompat.readFloat1D(res, 1, bs, name = null)
                } else {
                    FloatArray(bs) { i ->
                        val p = probs[i].toDouble().coerceIn(1e-6, 1.0 - 1e-6)
                        ln(p / (1.0 - p)).toFloat()
                    }
                }
                return probs to logits
            }
            val firstTensor = res[0] as OnnxTensor
            val (flat, shape) = OrtTensorCompat.readFloatTensorData(firstTensor)
            // Standard 2-class classifier [B, 2] -> softmax(c1 - c0)
            if (shape.size == 2 && shape[0].toInt() == bs && shape[1].toInt() == 2 && flat.size >= bs * 2) {
                val probs = FloatArray(bs)
                val logits = FloatArray(bs)
                for (i in 0 until bs) {
                    val diff = (flat[i * 2 + 1] - flat[i * 2]).toDouble()
                    logits[i] = diff.toFloat()
                    probs[i] = sigmoidCompat(diff).toFloat()
                }
                return probs to logits
            }
            val raw = FloatArray(bs) { i -> if (i < flat.size) flat[i] else 0.0f }
            val looksLikeLogit = "logit" in firstOutputName || raw.any { it < 0.0f || it > 1.0f }
            return if (looksLikeLogit) {
                val probs = FloatArray(bs) { i -> sigmoidCompat(raw[i].toDouble()).toFloat() }
                probs to raw
            } else {
                val logits = if (res.size() > 1) {
                    OrtTensorCompat.readFloat1D(res, 1, bs, name = "logit")
                } else {
                    FloatArray(bs)
                }
                raw to logits
            }
        }

        private fun sigmoidCompat(z: Double): Double = when {
            z > 30.0 -> 1.0
            z < -30.0 -> 0.0
            else -> 1.0 / (1.0 + exp(-z))
        }

        private fun resolveV02OnnxFile(modelDir: File, manifest: JSONObject): File {
            val declared = manifest.optString("onnx_file", "").trim()
            if (declared.isNotEmpty()) return resolveCacModelFile(modelDir, declared)
            val name = modelDir.listFiles()?.singleOrNull { it.extension.equals("onnx", ignoreCase = true) }?.name
                ?: error("Expected a single ONNX file for MeguvizCAC v0.2")
            return resolveCacModelFile(modelDir, name)
        }
    }
}

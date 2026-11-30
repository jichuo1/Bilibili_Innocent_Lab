package com.bilab.plugin.comment.classifier

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import com.bilab.plugin.api.spi.PluginCommentBatchScore
import org.json.JSONObject
import java.io.File
import java.nio.LongBuffer
import java.nio.charset.StandardCharsets
import java.util.Arrays
import kotlin.math.exp

/**
 * ONNX Runtime INT8 inference backend for OjinjinNet models (`nano`, `lite`, `pro`, `cascade`,
 * or locally imported OjinjinNet-format custom bundles).
 */
internal class OjinjinOrtBackend(
    private val environment: OrtEnvironment,
    private val modelDirs: Map<String, File>,
    private val intraOpThreads: Int
) : AutoCloseable {

    private class TierBundle(
        val dir: File,
        val tokenizer: OjinjinWordPieceTokenizer,
        val session: OrtSession,
        val cascadeSession: OrtSession?,
        val cascadeCutoff: Double,
        val maxLen: Int,
        val headLen: Int,
        val fusionWeightsJson: String?
    ) : AutoCloseable {
        override fun close() {
            runCatching { session.close() }
            runCatching { cascadeSession?.close() }
        }
    }

    private val lock = Any()
    private val loadedTiers = HashMap<String, TierBundle>(4)
    @Volatile
    private var closed = false

    fun fusionWeightsJson(key: String): String? {
        val dir = modelDirs[key] ?: return null
        val file = File(dir, "fusion_weights.json")
        return if (file.isFile) runCatching { file.readText(StandardCharsets.UTF_8) }.getOrNull() else null
    }

    fun predictSingleKey(texts: List<String>, dirKey: String, reportedTier: String): PluginCommentBatchScore {
        val bundle = getOrOpenTier(dirKey, needCascade = false)
        val seqs = Array(texts.size) { i ->
            bundle.tokenizer.encode(texts[i], maxLen = bundle.maxLen, headLen = bundle.headLen)
        }
        val logits = runBucketedSingle(bundle.session, seqs, bundle.tokenizer.padId, bundle.maxLen)
        val usedTiers = Array(texts.size) { reportedTier }
        return PluginCommentBatchScore(logits = logits, usedTiers = usedTiers, escalatedCount = 0, calibratedProbs = null)
    }

    fun predictCascade(texts: List<String>): PluginCommentBatchScore {
        val nanoKey = if ("ojinjin_nano" in modelDirs) "ojinjin_nano" else return predictSingleKey(
            texts,
            "ojinjin_pro",
            "pro"
        )
        val nano = getOrOpenTier(nanoKey, needCascade = true)
        val seqs = Array(texts.size) { i ->
            nano.tokenizer.encode(texts[i], maxLen = nano.maxLen, headLen = nano.headLen)
        }

        val cascadeSess = nano.cascadeSession
        val fastLogits = FloatArray(texts.size)
        val deferProbs = FloatArray(texts.size)

        if (cascadeSess != null) {
            runBucketedCascade(cascadeSess, seqs, nano.tokenizer.padId, nano.maxLen, fastLogits, deferProbs)
        } else {
            val z = runBucketedSingle(nano.session, seqs, nano.tokenizer.padId, nano.maxLen)
            System.arraycopy(z, 0, fastLogits, 0, z.size)
            for (i in z.indices) {
                val p = sigmoid(z[i].toDouble()).toFloat()
                deferProbs[i] = 0.5f - kotlin.math.abs(p - 0.5f)
            }
        }

        val usedTiers = Array(texts.size) { "nano" }
        val proDir = modelDirs["ojinjin_pro"] ?: return PluginCommentBatchScore(fastLogits, usedTiers, 0, null)

        val escalateIndices = ArrayList<Int>()
        for (i in deferProbs.indices) {
            if (deferProbs[i].toDouble() >= nano.cascadeCutoff) {
                escalateIndices += i
            }
        }
        if (escalateIndices.isEmpty() || !proDir.isDirectory) {
            return PluginCommentBatchScore(fastLogits, usedTiers, 0, null)
        }

        val pro = getOrOpenTier("ojinjin_pro", needCascade = false)
        val proSeqs = Array(escalateIndices.size) { k ->
            pro.tokenizer.encode(texts[escalateIndices[k]], maxLen = pro.maxLen, headLen = pro.headLen)
        }
        val proLogits = runBucketedSingle(pro.session, proSeqs, pro.tokenizer.padId, pro.maxLen)
        for (k in escalateIndices.indices) {
            val idx = escalateIndices[k]
            fastLogits[idx] = proLogits[k]
            usedTiers[idx] = "pro"
        }
        return PluginCommentBatchScore(
            logits = fastLogits,
            usedTiers = usedTiers,
            escalatedCount = escalateIndices.size,
            calibratedProbs = null
        )
    }

    private fun getOrOpenTier(key: String, needCascade: Boolean): TierBundle {
        synchronized(lock) {
            check(!closed) { "OjinjinOrtBackend closed" }
            val existing = loadedTiers[key]
            if (existing != null && (!needCascade || existing.cascadeSession != null ||
                !File(existing.dir, "model_cascade_int8.onnx").isFile)
            ) {
                return existing
            }
            val dir = requireNotNull(modelDirs[key]) { "Missing model directory for '$key'" }
            val vocabFile = File(dir, "vocab.txt").also { require(it.isFile) { "Missing vocab.txt in $dir" } }
            val modelFile = File(dir, "model_int8.onnx").also { require(it.isFile) { "Missing model_int8.onnx in $dir" } }
            val manifestFile = File(dir, "manifest.json")
            val fusionFile = File(dir, "fusion_weights.json")

            var maxLen = DEFAULT_MAX_LEN
            var headLen = DEFAULT_HEAD_LEN
            var cascadeCutoff = DEFAULT_CASCADE_L2D_CUTOFF
            if (manifestFile.isFile) {
                val obj = JSONObject(manifestFile.readText(StandardCharsets.UTF_8))
                maxLen = obj.optInt("max_len", maxLen)
                headLen = obj.optInt("head_len", if (maxLen == 128) 94 else DEFAULT_HEAD_LEN)
                obj.optJSONObject("cascade_thresholds")
                    ?.optJSONObject("l2d_fp")
                    ?.optDouble("10", cascadeCutoff)
                    ?.let { if (!it.isNaN()) cascadeCutoff = it }
            }
            val fusionJson = if (fusionFile.isFile) fusionFile.readText(StandardCharsets.UTF_8) else null

            val tokenizer = existing?.tokenizer ?: OjinjinWordPieceTokenizer(vocabFile)
            val mainSession = existing?.session ?: OrtTensorCompat.openSession(environment, modelFile, intraOpThreads)
            val cascadeFile = File(dir, "model_cascade_int8.onnx")
            val cascadeSession = existing?.cascadeSession ?: if (needCascade && cascadeFile.isFile) {
                OrtTensorCompat.openSession(environment, cascadeFile, intraOpThreads)
            } else {
                null
            }
            val bundle = TierBundle(
                dir = dir,
                tokenizer = tokenizer,
                session = mainSession,
                cascadeSession = cascadeSession,
                cascadeCutoff = cascadeCutoff,
                maxLen = maxLen,
                headLen = headLen,
                fusionWeightsJson = fusionJson
            )
            loadedTiers[key] = bundle
            return bundle
        }
    }

    private fun runBucketedSingle(
        session: OrtSession,
        seqs: Array<LongArray>,
        padId: Int,
        maxLen: Int
    ): FloatArray {
        val out = FloatArray(seqs.size)
        forEachBucketBatch(seqs, maxLen) { indices ->
            val logits = withPreparedBatch(indices, seqs, padId) { inputs, bs ->
                session.run(inputs).use { res ->
                    OrtTensorCompat.readFloat1D(res, 0, bs)
                }
            }
            for (k in indices.indices) {
                out[indices[k]] = logits[k]
            }
        }
        return out
    }

    private fun runBucketedCascade(
        session: OrtSession,
        seqs: Array<LongArray>,
        padId: Int,
        maxLen: Int,
        outLogits: FloatArray,
        outDeferProbs: FloatArray
    ) {
        forEachBucketBatch(seqs, maxLen) { indices ->
            val (z, d) = withPreparedBatch(indices, seqs, padId) { inputs, bs ->
                session.run(inputs).use { res ->
                    val logits = OrtTensorCompat.readFloat1D(res, 0, bs)
                    val deferRaw = OrtTensorCompat.readFloat1D(res, 1, bs)
                    val deferProb = FloatArray(bs) { i -> sigmoid(deferRaw[i].toDouble()).toFloat() }
                    logits to deferProb
                }
            }
            for (k in indices.indices) {
                val origIdx = indices[k]
                outLogits[origIdx] = z[k]
                outDeferProbs[origIdx] = d[k]
            }
        }
    }

    private inline fun forEachBucketBatch(
        seqs: Array<LongArray>,
        @Suppress("UNUSED_PARAMETER") maxLen: Int,
        block: (IntArray) -> Unit
    ) {
        val b32 = ArrayList<Int>()
        val b64 = ArrayList<Int>()
        val b128 = ArrayList<Int>()
        val bMax = ArrayList<Int>()
        for (i in seqs.indices) {
            val n = seqs[i].size
            when {
                n <= 32 -> b32 += i
                n <= 64 -> b64 += i
                n <= 128 -> b128 += i
                else -> bMax += i
            }
        }
        for (bucket in arrayOf(b32, b64, b128, bMax)) {
            var offset = 0
            while (offset < bucket.size) {
                val end = minOf(offset + MAX_BATCH_SIZE, bucket.size)
                val chunk = IntArray(end - offset) { bucket[offset + it] }
                block(chunk)
                offset = end
            }
        }
    }

    private inline fun <R> withPreparedBatch(
        indices: IntArray,
        seqs: Array<LongArray>,
        padId: Int,
        block: (Map<String, OnnxTensor>, Int) -> R
    ): R {
        val bs = indices.size
        var ml = 1
        for (idx in indices) {
            val len = seqs[idx].size
            if (len > ml) ml = len
        }
        val ids = LongArray(bs * ml)
        val mask = LongArray(bs * ml)
        if (padId != 0) Arrays.fill(ids, padId.toLong())
        for (row in 0 until bs) {
            val seq = seqs[indices[row]]
            System.arraycopy(seq, 0, ids, row * ml, seq.size)
            Arrays.fill(mask, row * ml, row * ml + seq.size, 1L)
        }
        val shape = longArrayOf(bs.toLong(), ml.toLong())
        val tIds = OnnxTensor.createTensor(environment, LongBuffer.wrap(ids), shape)
        var tMask: OnnxTensor? = null
        return try {
            tMask = OnnxTensor.createTensor(environment, LongBuffer.wrap(mask), shape)
            val inputs = HashMap<String, OnnxTensor>(4).apply {
                put("input_ids", tIds)
                put("attention_mask", tMask)
            }
            block(inputs, bs)
        } finally {
            runCatching { tMask?.close() }
            runCatching { tIds.close() }
        }
    }

    override fun close() {
        val toClose: List<TierBundle>
        synchronized(lock) {
            if (closed) return
            closed = true
            toClose = loadedTiers.values.toList()
            loadedTiers.clear()
        }
        for (bundle in toClose) {
            bundle.close()
        }
    }

    companion object {
        private const val DEFAULT_MAX_LEN = 192
        private const val DEFAULT_HEAD_LEN = 140
        private const val DEFAULT_CASCADE_L2D_CUTOFF = 0.05894513800740242
        private const val MAX_BATCH_SIZE = 32

        private fun sigmoid(z: Double): Double = when {
            z > 30.0 -> 1.0
            z < -30.0 -> 0.0
            else -> 1.0 / (1.0 + exp(-z))
        }
    }
}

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
import com.bilab.plugin.api.spi.PluginCommentPageItem
import org.json.JSONObject
import java.io.File
import java.nio.FloatBuffer
import java.nio.LongBuffer
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.util.Locale
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Dual-stage FP32 Opset-17 ONNX cascade backend for MeguvizCAC `v2.5.0-ApexPrism-Zenith` (`MGVZ12`),
 * aligned 1:1 with `meguviz_cac/v230_onnx_engine.py` (`MeguvizV230CascadeEngine`) and
 * `meguviz_cac/train_v212_meta_v22_head.py` (`v212_meta_v22_fusion.onnx`).
 */
internal class CacV25Mgvz12OrtBackend private constructor(
    private val env: OrtEnvironment,
    private val modelId: String,
    private val modelDir: File,
    private val r0Session: OrtSession,
    private val deepSession: OrtSession,
    private val tokenizer: ZeroUnkWordPieceTokenizerV210,
    private val charLm: CompactCharLmV180?,
    private val cfg: ModelConfig,
    private val intraOpThreads: Int,
    internal val hydratedCacheHit: Boolean
) : AutoCloseable {

    private data class SplineLut(val x: DoubleArray, val y: DoubleArray)

    private data class FocalRouterConfig(
        val enabled: Boolean = false,
        val minChars: Int = 260,
        val winChars: Int = 160,
        val lambda: Float = 0.92f,
        val rampChars: Int = 60,
        val blendW: Double = 0.55,
        val zNormGate: Double? = null,
        val focalGate: Double = 2.0
    )

    private data class ModelConfig(
        val arch: String,
        val maxLen: Int,
        val headLen: Int,
        val maxPos: Int,
        val r0B2: Int,
        val r0B3: Int,
        val engramBuckets: Int,
        val useTokSide12: Boolean,
        val tokSideDim: Int,
        val useEngram: Boolean,
        val useR0Seam: Boolean,
        val useR0DualFovea: Boolean,
        val tempAi: Double,
        val tempPromo: Double,
        val lutAiR0: SplineLut?,
        val lutAiFull: SplineLut?,
        val lutPromoR0: SplineLut?,
        val lutPromoFull: SplineLut?,
        val r0ExitTauLo: Double,
        val r0ExitTauPr: Double,
        val r0ExitApdMin: Double,
        val r0ExitMaxChars: Int,
        val focalRouter: FocalRouterConfig,
        val metaOnnxName: String,
        val metaManifestName: String
    )

    private val metaLock = Any()
    @Volatile
    private var metaSession: OrtSession? = null
    @Volatile
    private var metaInitialized: Boolean = false
    @Volatile
    private var metaPeerOodTemp: Double = 1.6
    @Volatile
    private var metaInputName: String = "meta32"
    @Volatile
    private var metaFeatureDim: Int = CacV25FeatureExtractor.META_V22_DIM

    fun predictBatch(texts: List<String>): PluginCommentBatchScore =
        predictBatchInternal(texts, maxBatch = 32, forceFull = false, allowFocal = true)

    fun predictPageBatch(items: List<PluginCommentPageItem>): PluginCommentBatchScore {
        val n = items.size
        if (n == 0) {
            return PluginCommentBatchScore(
                logits = FloatArray(0),
                usedTiers = emptyArray(),
                escalatedCount = 0,
                calibratedProbs = FloatArray(0),
                promoProbs = FloatArray(0)
            )
        }
        val base = predictBatch(items.map { it.text })
        val metaSess = getOrOpenMetaSession() ?: return base
        val baseProbs = base.calibratedProbs ?: return base

        val zText = FloatArray(n)
        val peerProbs = DoubleArray(n)
        val effT = max(1.0, metaPeerOodTemp)
        for (i in 0 until n) {
            val pc = baseProbs[i].toDouble().coerceIn(1e-5, 1.0 - 1e-5)
            val z = ln(pc / (1.0 - pc))
            zText[i] = z.toFloat()
            peerProbs[i] = sigmoid((z / effT).coerceIn(-30.0, 30.0))
        }

        val metaFeats = CacV25FeatureExtractor.extractMetaBatch(
            items = items,
            peerProbs = peerProbs,
            featDim = metaFeatureDim,
            useCohort = true
        )
        var anyMask = false
        for (mv in metaFeats.groupMask5) {
            if (mv > 0.0f) {
                anyMask = true
                break
            }
        }
        if (!anyMask) return base

        val tLogit = OnnxTensor.createTensor(env, FloatBuffer.wrap(zText), longArrayOf(n.toLong()))
        val tLen = OnnxTensor.createTensor(env, FloatBuffer.wrap(metaFeats.textLen), longArrayOf(n.toLong()))
        val tMeta = OnnxTensor.createTensor(
            env,
            FloatBuffer.wrap(metaFeats.meta32),
            longArrayOf(n.toLong(), metaFeats.featDim.toLong())
        )
        val tMask = OnnxTensor.createTensor(
            env,
            FloatBuffer.wrap(metaFeats.groupMask5),
            longArrayOf(n.toLong(), CacV25FeatureExtractor.META_V22_GROUPS.toLong())
        )
        try {
            return runCatching {
                metaSess.run(
                    mapOf(
                        "logit_ai_text" to tLogit,
                        "text_len" to tLen,
                        metaInputName to tMeta,
                        "group_mask5" to tMask
                    )
                ).use { res ->
                    val fusedLogits = readTensor1dFloat(res, 0, n)
                    val fusedProbs = readTensor1dFloat(res, 1, n)
                    PluginCommentBatchScore(
                        logits = fusedLogits,
                        usedTiers = base.usedTiers,
                        escalatedCount = base.escalatedCount,
                        calibratedProbs = fusedProbs,
                        promoProbs = base.promoProbs
                    )
                }
            }.getOrElse { base }
        } finally {
            tLogit.close()
            tLen.close()
            tMeta.close()
            tMask.close()
        }
    }

    private fun predictBatchInternal(
        texts: List<String>,
        maxBatch: Int,
        forceFull: Boolean,
        allowFocal: Boolean
    ): PluginCommentBatchScore {
        val n = texts.size
        if (n == 0) {
            return PluginCommentBatchScore(
                logits = FloatArray(0),
                usedTiers = emptyArray(),
                escalatedCount = 0,
                calibratedProbs = FloatArray(0),
                promoProbs = FloatArray(0)
            )
        }

        val clean = Array(n) { i -> CacV25FeatureExtractor.canonicalizeV230(texts[i]) }
        val cleanLen = IntArray(n) { i -> clean[i].codePointCount(0, clean[i].length) }
        val order = (0 until n).sortedBy { cleanLen[it] }

        val baseTier = if (modelId.startsWith("meguvizcac_v2_") || modelId.startsWith("meguvizcac_v3_")) {
            modelId
        } else {
            "$modelId:cac_v25"
        }
        val outLogits = FloatArray(n)
        val outProbsAi = FloatArray(n)
        val outProbsPromo = FloatArray(n)
        val outTiers = Array(n) { baseTier }
        val rawLaF = DoubleArray(n) { Double.NaN }
        val r0PeakRels = DoubleArray(n) { Double.NaN }
        var escalated = 0

        var start = 0
        while (start < n) {
            val firstLen = max(16, cleanLen[order[start]])
            var end = start + 1
            while (end < n && (end - start) < maxBatch) {
                val nextLen = max(16, cleanLen[order[end]])
                val paddedTokens = (end - start + 1) * nextLen
                if (nextLen > firstLen * 2 + 16 || paddedTokens > 768) break
                end++
            }
            val subIdx = IntArray(end - start) { order[start + it] }
            val bs = subIdx.size
            val subClean = List(bs) { clean[subIdx[it]] }

            val base = CacV25FeatureExtractor.extractR0AndBaseBatch(
                rawCleanTexts = subClean,
                tokenizer = tokenizer,
                charLm = charLm,
                maxLen = cfg.maxLen,
                headLen = cfg.headLen,
                engramBuckets = cfg.engramBuckets,
                r0B2 = cfg.r0B2,
                r0B3 = cfg.r0B3
            )

            // Stage 0: Run R0 ONNX session
            val r0Res = runR0(base)
            if (r0Res.r0PeakRel != null) {
                for (i in 0 until bs) {
                    r0PeakRels[subIdx[i]] = r0Res.r0PeakRel[i].toDouble()
                }
            }

            val pAiR0 = FloatArray(bs) { i ->
                applySplineLut(sigmoid(r0Res.logitAiR0[i].toDouble().coerceIn(-30.0, 30.0)), cfg.lutAiR0)
            }
            val pPrR0 = FloatArray(bs) { i ->
                applySplineLut(sigmoid(r0Res.logitPrR0[i].toDouble().coerceIn(-30.0, 30.0)), cfg.lutPromoR0)
            }

            // Strict Zero-FN SCRC/IUT early-exit gate
            val needDeep = ArrayList<Int>(bs)
            for (i in 0 until bs) {
                val origI = subIdx[i]
                val canExit = (!forceFull) &&
                    cfg.r0ExitTauLo > 0.0 &&
                    cleanLen[origI] <= cfg.r0ExitMaxChars &&
                    pAiR0[i].toDouble() <= cfg.r0ExitTauLo &&
                    r0Res.pApdSafe[i].toDouble() >= cfg.r0ExitApdMin &&
                    pPrR0[i].toDouble() <= cfg.r0ExitTauPr
                if (canExit) {
                    outLogits[origI] = r0Res.logitAiR0[i]
                    outProbsAi[origI] = pAiR0[i]
                    outProbsPromo[origI] = pPrR0[i]
                    outTiers[origI] = "$baseTier:r0"
                } else {
                    needDeep += i
                }
            }

            // Stage 1: Run 12L-256 ApexPrism Deep ONNX session for non-exited items
            if (needDeep.isNotEmpty()) {
                val deepOut = runDeep(base, r0Res, needDeep, pPrR0)
                val tAi = max(0.05, cfg.tempAi)
                val tPr = max(0.05, cfg.tempPromo)
                for (k in needDeep.indices) {
                    val localI = needDeep[k]
                    val origI = subIdx[localI]
                    val la = deepOut.logitAi[k]
                    val lp = deepOut.logitPr[k]
                    val pAi = applySplineLut(sigmoid((la.toDouble() / tAi).coerceIn(-30.0, 30.0)), cfg.lutAiFull)
                    val pPr = applySplineLut(sigmoid((lp.toDouble() / tPr).coerceIn(-30.0, 30.0)), cfg.lutPromoFull)
                    rawLaF[origI] = la.toDouble()
                    outLogits[origI] = la
                    outProbsAi[origI] = pAi
                    outProbsPromo[origI] = pPr
                    outTiers[origI] = baseTier
                    escalated++
                }
            }

            start = end
        }

        // Optional Zero-Byte Long-Text Focal Window Router (v2.4.0)
        if (allowFocal && cfg.focalRouter.enabled) {
            val fr = cfg.focalRouter
            val candOrig = ArrayList<Int>()
            val candTexts = ArrayList<String>()
            for (i in 0 until n) {
                if (cleanLen[i] < fr.minChars || rawLaF[i].isNaN()) continue
                val pkRel = r0PeakRels[i].takeIf { it.isFinite() }
                val ftxt = selectFocalWindowV240(clean[i], fr.winChars, fr.lambda, pkRel)
                val fLen = ftxt.codePointCount(0, ftxt.length)
                if (fLen >= 36) {
                    var qCnt = 0
                    for (idx in 0 until ftxt.length) {
                        if (ftxt[idx] in FOCAL_QUOTE_CHARS) qCnt++
                    }
                    val qFrac = min(1.0, qCnt.toDouble() / max(4.0, fLen.toDouble() * 0.08))
                    if (qFrac < 0.25) {
                        candOrig += i
                        candTexts += ftxt
                    }
                }
            }
            if (candTexts.isNotEmpty()) {
                val fOuts = predictBatchInternal(candTexts, maxBatch = maxBatch, forceFull = true, allowFocal = false)
                val tAi = max(0.05, cfg.tempAi)
                for (k in candOrig.indices) {
                    val origI = candOrig[k]
                    val zF = fOuts.logits[k].toDouble()
                    val zDoc = rawLaF[origI]
                    val zNew = applyFocalBlendV240(zDoc, zF, cleanLen[origI], cfg.tempAi, fr)
                    if (zNew != null) {
                        val pNew = applySplineLut(sigmoid((zNew / tAi).coerceIn(-30.0, 30.0)), cfg.lutAiFull)
                        if (pNew > outProbsAi[origI]) outProbsAi[origI] = pNew
                        if (zNew.toFloat() > outLogits[origI]) outLogits[origI] = zNew.toFloat()
                    }
                }
            }
        }

        return PluginCommentBatchScore(
            logits = outLogits,
            usedTiers = outTiers,
            escalatedCount = escalated,
            calibratedProbs = outProbsAi,
            promoProbs = outProbsPromo
        )
    }

    private data class R0Outputs(
        val logitAiR0: FloatArray,
        val logitPrR0: FloatArray,
        val zChar: FloatArray,      // [B * 64]
        val zCharDim: Int,
        val pApdSafe: FloatArray,
        val r0Local4: FloatArray?,  // [B * 4]
        val r0PeakRel: FloatArray?,
        val r0PrPeakRel: FloatArray?
    )

    private fun runR0(base: CacV25FeatureExtractor.R0BatchTensors): R0Outputs {
        val bs = base.batchSize.toLong()
        val ml = base.seqLen.toLong()
        val tC1 = OnnxTensor.createTensor(env, LongBuffer.wrap(base.c1), longArrayOf(bs, ml))
        val tC2 = OnnxTensor.createTensor(env, LongBuffer.wrap(base.c2), longArrayOf(bs, ml))
        val tC3 = OnnxTensor.createTensor(env, LongBuffer.wrap(base.c3), longArrayOf(bs, ml))
        val tCm = OnnxTensor.createTensor(env, FloatBuffer.wrap(base.cm), longArrayOf(bs, ml))
        val tCf = OnnxTensor.createTensor(
            env,
            FloatBuffer.wrap(base.cf26),
            longArrayOf(bs, CacV25FeatureExtractor.R0_FEAT_DIM.toLong())
        )
        val tM6 = OnnxTensor.createTensor(
            env,
            FloatBuffer.wrap(base.m6Ph16),
            longArrayOf(bs, CacV25FeatureExtractor.M6_PH_DIM.toLong())
        )
        val tM7s = OnnxTensor.createTensor(
            env,
            FloatBuffer.wrap(base.m7Surf8),
            longArrayOf(bs, CacV25FeatureExtractor.M7_SURF_DIM.toLong())
        )
        val tM7u = OnnxTensor.createTensor(
            env,
            FloatBuffer.wrap(base.m7Uisr64),
            longArrayOf(bs, CacV25FeatureExtractor.M7_UISR_DIM.toLong())
        )
        try {
            r0Session.run(
                mapOf(
                    "c1" to tC1,
                    "c2" to tC2,
                    "c3" to tC3,
                    "cm" to tCm,
                    "cf17" to tCf,
                    "m6_ph16" to tM6,
                    "m7_surf8" to tM7s,
                    "m7_uisr64" to tM7u
                )
            ).use { res ->
                val n = base.batchSize
                val la = readTensor1dFloat(res, 0, n)
                val lp = readTensor1dFloat(res, 1, n)
                val (zFlat, zDim) = readTensor2dFloat(res, 2, n)
                val apd = readTensor1dFloat(res, 3, n)
                val loc4 = if (res.size() >= 5) readTensor2dFloat(res, 4, n).first else null
                val pkRel = if (res.size() >= 6) readTensor1dFloat(res, 5, n) else null
                val prPkRel = if (res.size() >= 7) readTensor1dFloat(res, 6, n) else null
                return R0Outputs(la, lp, zFlat, zDim, apd, loc4, pkRel, prPkRel)
            }
        } finally {
            tC1.close(); tC2.close(); tC3.close(); tCm.close()
            tCf.close(); tM6.close(); tM7s.close(); tM7u.close()
        }
    }

    private data class DeepOutputs(
        val logitAi: FloatArray,
        val logitPr: FloatArray
    )

    private fun runDeep(
        base: CacV25FeatureExtractor.R0BatchTensors,
        r0: R0Outputs,
        needDeep: List<Int>,
        pPrR0: FloatArray
    ): DeepOutputs {
        val nd = needDeep.size
        val tensors = ArrayList<OnnxTensor>(12)
        try {
            val feed = HashMap<String, OnnxTensor>(12)

            // Optional Arch-5: R0 Dual-Channel 3-Zone Foveated Windowing for ultra-long comments (>maxLen)
            var baseUse = base
            var ndUse = needDeep
            if (cfg.useR0DualFovea && needDeep.any { base.cleanCodePoints[it].size > cfg.maxLen }) {
                val headC = if (cfg.maxLen == 512) 224 else (cfg.maxLen * 7) / 16
                val tailC = if (cfg.maxLen == 512) 128 else cfg.maxLen / 4
                val midC = cfg.maxLen - headC - tailC
                val subNdFov = List(nd) { k ->
                    val origBi = needDeep[k]
                    val txtI = base.cleanTexts[origBi]
                    if (base.cleanCodePoints[origBi].size > cfg.maxLen) {
                        CacV25FeatureExtractor.assembleFoveated3ZoneText(
                            cleanText = txtI,
                            maxChars = cfg.maxLen,
                            headC = headC,
                            midC = midC,
                            tailC = tailC,
                            r0AiPeakRel = r0.r0PeakRel?.getOrNull(origBi)?.toDouble(),
                            r0PrPeakRel = r0.r0PrPeakRel?.getOrNull(origBi)?.toDouble(),
                            prSuspWeight = pPrR0[origBi].toDouble()
                        )
                    } else {
                        txtI
                    }
                }
                baseUse = CacV25FeatureExtractor.extractR0AndBaseBatch(
                    rawCleanTexts = subNdFov,
                    tokenizer = tokenizer,
                    charLm = charLm,
                    maxLen = cfg.maxLen,
                    headLen = cfg.headLen,
                    engramBuckets = cfg.engramBuckets,
                    r0B2 = cfg.r0B2,
                    r0B3 = cfg.r0B3
                )
                ndUse = List(nd) { it }
            }

            if (cfg.useTokSide12) {
                var maxRs = 2
                for (localI in ndUse) {
                    val rl = baseUse.fullTokenIds[localI].size
                    if (rl > maxRs) maxRs = rl
                }
                val lNd = min(cfg.maxPos, max(8, ((max(1, maxRs - 2) + 7) / 8) * 8))
                val ids = LongArray(nd * lNd)
                val msk = FloatArray(nd * lNd)
                val ts12 = FloatArray(nd * lNd * CacV25FeatureExtractor.TOK_SIDE_V25_DIM)
                val egIds = if (cfg.useEngram) LongArray(nd * lNd) else null

                for (k in 0 until nd) {
                    val localI = ndUse[k]
                    val fullIds = baseUse.fullTokenIds[localI]
                    val fullOffs = baseUse.fullTokenOffsets[localI]
                    val fullEg = baseUse.fullEngramIds[localI]
                    val rl = fullIds.size
                    val loc8 = charLm?.extractTokenLocal8ch(
                        baseUse.cleanTexts[localI],
                        baseUse.cleanCodePoints[localI],
                        fullOffs,
                        rl,
                        precomputed = baseUse.charLmCaches.getOrNull(localI)
                    ) ?: FloatArray(rl * 8)
                    val qsc4 = CacV25FeatureExtractor.extractQuoteScope4d(
                        baseUse.cleanCodePoints[localI],
                        fullOffs,
                        rl
                    )

                    val rowIdOff = k * lNd
                    val rowTsOff = k * lNd * CacV25FeatureExtractor.TOK_SIDE_V25_DIM
                    val ln: Int
                    val srcShift: Int
                    if (rl >= 3 && fullIds[0] == tokenizer.bosId && fullIds[rl - 1] == tokenizer.eosId) {
                        ln = min(rl - 2, lNd)
                        srcShift = 1
                    } else if (rl >= 1) {
                        ln = min(rl, lNd)
                        srcShift = 0
                    } else {
                        ln = 1
                        srcShift = -1
                    }
                    if (srcShift >= 0) {
                        for (t in 0 until ln) {
                            val srcT = srcShift + t
                            ids[rowIdOff + t] = fullIds[srcT].toLong()
                            val tsDst = rowTsOff + t * CacV25FeatureExtractor.TOK_SIDE_V25_DIM
                            System.arraycopy(loc8, srcT * 8, ts12, tsDst, 8)
                            System.arraycopy(qsc4, srcT * 4, ts12, tsDst + 8, 4)
                            if (egIds != null) {
                                egIds[rowIdOff + t] = (fullEg[srcT] % cfg.engramBuckets).toLong()
                            }
                        }
                    }
                    for (t in 0 until ln) {
                        msk[rowIdOff + t] = 1.0f
                    }
                }

                val (tsFeed, tsDim) = if (cfg.tokSideDim >= CacV25FeatureExtractor.TOK_SIDE_V320_DIM) {
                    val subNdClean = List(nd) { k -> baseUse.cleanTexts[ndUse[k]] }
                    CacV25FeatureExtractor.augmentTokSide12To20(ts12, msk, nd, lNd, subNdClean) to
                        CacV25FeatureExtractor.TOK_SIDE_V320_DIM
                } else {
                    ts12 to CacV25FeatureExtractor.TOK_SIDE_V25_DIM
                }

                val tIds = OnnxTensor.createTensor(env, LongBuffer.wrap(ids), longArrayOf(nd.toLong(), lNd.toLong())).also { tensors += it }
                val tMsk = OnnxTensor.createTensor(env, FloatBuffer.wrap(msk), longArrayOf(nd.toLong(), lNd.toLong())).also { tensors += it }
                val tTs = OnnxTensor.createTensor(env, FloatBuffer.wrap(tsFeed), longArrayOf(nd.toLong(), lNd.toLong(), tsDim.toLong())).also { tensors += it }
                feed["input_ids"] = tIds
                feed["attn_mask"] = tMsk
                feed["tok_side12"] = tTs
                if (egIds != null) {
                    val tEg = OnnxTensor.createTensor(env, LongBuffer.wrap(egIds), longArrayOf(nd.toLong(), lNd.toLong())).also { tensors += it }
                    feed["eg_ids"] = tEg
                }
            } else {
                // Non-tok12 single-pass path (up to maxPos)
                val headLen = (cfg.maxPos * 0.68).toInt()
                val tailLen = cfg.maxPos - headLen
                val seqs = Array(nd) { k ->
                    val raw = tokenizer.encode(baseUse.cleanTexts[ndUse[k]])
                    when {
                        raw.isEmpty() -> intArrayOf(0)
                        raw.size > cfg.maxPos -> IntArray(cfg.maxPos).apply {
                            System.arraycopy(raw, 0, this, 0, headLen)
                            System.arraycopy(raw, raw.size - tailLen, this, headLen, tailLen)
                        }
                        else -> raw
                    }
                }
                var maxL = 1
                for (s in seqs) if (s.size > maxL) maxL = s.size
                val lNd = min(cfg.maxPos, max(8, ((maxL + 7) / 8) * 8))
                val ids = LongArray(nd * lNd)
                val msk = FloatArray(nd * lNd)
                for (k in 0 until nd) {
                    val s = seqs[k]
                    val ln = min(s.size, lNd)
                    val off = k * lNd
                    for (t in 0 until ln) {
                        ids[off + t] = s[t].toLong()
                        msk[off + t] = 1.0f
                    }
                }
                feed["input_ids"] = OnnxTensor.createTensor(env, LongBuffer.wrap(ids), longArrayOf(nd.toLong(), lNd.toLong())).also { tensors += it }
                feed["attn_mask"] = OnnxTensor.createTensor(env, FloatBuffer.wrap(msk), longArrayOf(nd.toLong(), lNd.toLong())).also { tensors += it }
            }

            val stNd = sliceRows(base.style56, CacV25FeatureExtractor.STYLE_FEAT_DIM, needDeep)
            val m6Nd = sliceRows(base.m6Ph16, CacV25FeatureExtractor.M6_PH_DIM, needDeep)
            val m7sNd = sliceRows(base.m7Surf8, CacV25FeatureExtractor.M7_SURF_DIM, needDeep)
            val m7uNd = sliceRows(base.m7Uisr64, CacV25FeatureExtractor.M7_UISR_DIM, needDeep)
            val zcNd = sliceRows(r0.zChar, r0.zCharDim, needDeep)
            val laNd = FloatArray(nd) { r0.logitAiR0[needDeep[it]] }
            val lpNd = FloatArray(nd) { r0.logitPrR0[needDeep[it]] }

            feed["style56"] = OnnxTensor.createTensor(
                env, FloatBuffer.wrap(stNd), longArrayOf(nd.toLong(), CacV25FeatureExtractor.STYLE_FEAT_DIM.toLong())
            ).also { tensors += it }
            feed["m6_ph16"] = OnnxTensor.createTensor(
                env, FloatBuffer.wrap(m6Nd), longArrayOf(nd.toLong(), CacV25FeatureExtractor.M6_PH_DIM.toLong())
            ).also { tensors += it }
            feed["m7_surf8"] = OnnxTensor.createTensor(
                env, FloatBuffer.wrap(m7sNd), longArrayOf(nd.toLong(), CacV25FeatureExtractor.M7_SURF_DIM.toLong())
            ).also { tensors += it }
            feed["m7_uisr64"] = OnnxTensor.createTensor(
                env, FloatBuffer.wrap(m7uNd), longArrayOf(nd.toLong(), CacV25FeatureExtractor.M7_UISR_DIM.toLong())
            ).also { tensors += it }
            feed["z_char"] = OnnxTensor.createTensor(
                env, FloatBuffer.wrap(zcNd), longArrayOf(nd.toLong(), r0.zCharDim.toLong())
            ).also { tensors += it }
            feed["logit_ai_r0"] = OnnxTensor.createTensor(
                env, FloatBuffer.wrap(laNd), longArrayOf(nd.toLong())
            ).also { tensors += it }
            feed["logit_pr_r0"] = OnnxTensor.createTensor(
                env, FloatBuffer.wrap(lpNd), longArrayOf(nd.toLong())
            ).also { tensors += it }

            if (cfg.useR0Seam && r0.r0Local4 != null) {
                val loc4Nd = sliceRows(r0.r0Local4, 4, needDeep)
                feed["r0_local4"] = OnnxTensor.createTensor(
                    env, FloatBuffer.wrap(loc4Nd), longArrayOf(nd.toLong(), 4L)
                ).also { tensors += it }
            }

            deepSession.run(feed).use { res ->
                val laF = readTensor1dFloat(res, 0, nd)
                val lpF = readTensor1dFloat(res, 1, nd)
                return DeepOutputs(laF, lpF)
            }
        } finally {
            for (t in tensors) runCatching { t.close() }
        }
    }

    private fun selectFocalWindowV240(
        cl: String,
        winC: Int,
        lamK: Float,
        r0PeakRel: Double?
    ): String {
        val cps = ZeroUnkWordPieceTokenizerV210.stringToCodePoints(cl)
        val n = cps.size
        if (n <= winC) return CacV25FeatureExtractor.trimUnicodeWhitespace(cl)
        if (r0PeakRel != null && r0PeakRel.isFinite()) {
            val center = (r0PeakRel.coerceIn(0.0, 1.0) * n.toDouble()).roundToInt()
            val fs = max(0, min(n - winC, center - winC / 2))
            val fe = min(n, fs + winC)
            return CacV25FeatureExtractor.trimUnicodeWhitespace(sliceCodePoints(cps, fs, fe))
        }
        if (charLm != null) {
            val kd = charLm.kadaneFocalWindow(cps, winC, lamK)
            if (kd[1] > kd[0]) {
                return CacV25FeatureExtractor.trimUnicodeWhitespace(sliceCodePoints(cps, kd[0], kd[1]))
            }
        }
        val midS = max(0, (n - winC) / 2)
        return CacV25FeatureExtractor.trimUnicodeWhitespace(sliceCodePoints(cps, midS, min(n, midS + winC)))
    }

    private fun applyFocalBlendV240(
        zDoc: Double,
        zF: Double,
        textLen: Int,
        tempAi: Double,
        fr: FocalRouterConfig
    ): Double? {
        val tEff = max(0.05, tempAi)
        val passes = if (fr.zNormGate != null) {
            (zF / tEff) >= fr.zNormGate
        } else {
            zF >= fr.focalGate
        }
        if (!passes || zF <= zDoc || textLen < fr.minChars) return null
        val ramp = min(1.0, max(0.0, (textLen - fr.minChars).toDouble() / max(1, fr.rampChars).toDouble()))
        val wEff = fr.blendW * (0.25 + 0.75 * ramp)
        return wEff * zF + (1.0 - wEff) * zDoc
    }

    private fun getOrOpenMetaSession(): OrtSession? {
        if (metaInitialized) return metaSession
        synchronized(metaLock) {
            if (metaInitialized) return metaSession
            val metaFile = File(modelDir, cfg.metaOnnxName)
            if (metaFile.isFile) {
                val manifestFile = File(modelDir, cfg.metaManifestName)
                if (manifestFile.isFile) {
                    runCatching {
                        val obj = JSONObject(manifestFile.readText(StandardCharsets.UTF_8))
                        val t = obj.optDouble("peer_ood_temp", 1.6)
                        if (t.isFinite() && t >= 1.0) metaPeerOodTemp = t
                    }
                }
                val opened = runCatching {
                    OrtTensorCompat.openSession(env, metaFile, threads = 1, workers = OrtWorkers.PRIVATE_SLEEPING)
                }.getOrNull()
                if (opened != null) {
                    val inNames = opened.inputNames
                    val detectedName = when {
                        "meta40" in inNames -> "meta40"
                        "meta36" in inNames -> "meta36"
                        "meta32" in inNames -> "meta32"
                        else -> inNames.firstOrNull { it.startsWith("meta") } ?: "meta32"
                    }
                    val detectedDim = (opened.inputInfo[detectedName]?.info as? TensorInfo)
                        ?.shape?.getOrNull(1)?.toInt()?.takeIf { it >= CacV25FeatureExtractor.META_V22_DIM }
                        ?: when (detectedName) {
                            "meta40" -> CacV25FeatureExtractor.META_V25_DIM
                            "meta36" -> CacV25FeatureExtractor.META_V24_DIM
                            else -> CacV25FeatureExtractor.META_V22_DIM
                        }
                    metaInputName = detectedName
                    metaFeatureDim = detectedDim
                }
                metaSession = opened
            }
            metaInitialized = true
            return metaSession
        }
    }

    override fun close() {
        runCatching { r0Session.close() }
        runCatching { deepSession.close() }
        synchronized(metaLock) {
            runCatching { metaSession?.close() }
            metaSession = null
        }
    }

    companion object {
        private val FOCAL_QUOTE_CHARS = setOf('「', '」', '『', '』', '“', '”', '"', '\'', '《', '》', '【', '】')

        fun open(
            env: OrtEnvironment,
            modelDir: File,
            modelId: String,
            intraOpThreads: Int,
            cacheParentDir: File = modelDir
        ): CacV25Mgvz12OrtBackend {
            val manifestFile = File(modelDir, "manifest.json")
            require(manifestFile.isFile) { "Missing manifest.json in ${modelDir.absolutePath}" }
            val manifest = JSONObject(manifestFile.readText(StandardCharsets.UTF_8))
            val tokFile = resolveTokenizerFile(modelDir, manifest)
            val tokenizer = ZeroUnkWordPieceTokenizerV210(tokFile)

            val charLmFile = resolveCharLmFileOrNull(modelDir, manifest)
            val charLm = charLmFile?.let { CompactCharLmV180.load(it) }

            val threads = intraOpThreads.coerceIn(1, 4)
            // Keep tiny R0 session single-threaded without spinning so it never contends with
            // Deep's multi-threaded pool on big.LITTLE ARM64 cores; Deep uses bounded spin with
            // force_spinning_stop=1 to avoid 12-layer futex wakeups while burning zero idle CPU.
            val r0Threads = 1
            val r0Workers = OrtWorkers.PRIVATE_SLEEPING
            val deepWorkers = if (threads > 1) OrtWorkers.PRIVATE_BOUNDED_SPIN else OrtWorkers.PRIVATE_SLEEPING

            var hydrated = OnnxSkeletonHydrator.ensureHydratedPair(
                modelDir = modelDir,
                cacheParentDir = cacheParentDir,
                forceRehydrate = false,
                manifest = manifest
            )

            fun openPair(pair: OnnxSkeletonHydrator.HydratedPair): Pair<OrtSession, OrtSession> {
                var r0Sess: OrtSession? = null
                var deepSess: OrtSession? = null
                try {
                    r0Sess = OrtTensorCompat.openSession(env, pair.r0Onnx, r0Threads, r0Workers)
                    deepSess = OrtTensorCompat.openSession(env, pair.deepOnnx, threads, deepWorkers)
                    return r0Sess to deepSess
                } catch (t: Throwable) {
                    runCatching { r0Sess?.close() }
                    runCatching { deepSess?.close() }
                    throw t
                }
            }

            val (r0Sess, deepSess) = try {
                openPair(hydrated)
            } catch (firstErr: Throwable) {
                if (!hydrated.cacheHit) throw firstErr
                // Self-heal corrupted/evicted hydrated cache on disk by re-hydrating once cleanly.
                hydrated = OnnxSkeletonHydrator.ensureHydratedPair(
                    modelDir = modelDir,
                    cacheParentDir = cacheParentDir,
                    forceRehydrate = true,
                    manifest = manifest
                )
                openPair(hydrated)
            }

            val cfg = parseModelConfig(manifest, r0Sess, deepSess)
            return CacV25Mgvz12OrtBackend(
                env = env,
                modelId = modelId,
                modelDir = modelDir,
                r0Session = r0Sess,
                deepSession = deepSess,
                tokenizer = tokenizer,
                charLm = charLm,
                cfg = cfg,
                intraOpThreads = threads,
                hydratedCacheHit = hydrated.cacheHit
            )
        }

        private fun safeChildFile(modelDir: File, name: String?): File? {
            val trimmed = name?.trim().orEmpty()
            if (trimmed.isEmpty() || '/' in trimmed || '\\' in trimmed || ".." in trimmed) return null
            val f = File(modelDir, trimmed)
            return if (Files.isRegularFile(f.toPath(), NOFOLLOW_LINKS) &&
                runCatching { f.canonicalFile.parentFile == modelDir.canonicalFile }.getOrDefault(false)
            ) f else null
        }

        private fun resolveTokenizerFile(modelDir: File, manifest: JSONObject): File {
            safeChildFile(modelDir, manifest.optString("tokenizer_file", ""))?.let { return it }
            safeChildFile(modelDir, "bili_zero_unk_wp_v210.json")?.let { return it }
            safeChildFile(modelDir, "tokenizer.json")?.let { return it }
            val fallback = modelDir.listFiles()?.firstOrNull {
                Files.isRegularFile(it.toPath(), NOFOLLOW_LINKS) &&
                    it.name.lowercase(Locale.ROOT).let { n -> n.endsWith(".json") && ("wp" in n || "tokenizer" in n) }
            }
            return requireNotNull(fallback) { "Missing WordPiece tokenizer JSON in ${modelDir.absolutePath}" }
        }

        private fun resolveCharLmFileOrNull(modelDir: File, manifest: JSONObject): File? {
            safeChildFile(modelDir, manifest.optString("charlm_file", ""))?.let { return it }
            safeChildFile(modelDir, "charlm_v180.bin")?.let { return it }
            return modelDir.listFiles()?.singleOrNull {
                Files.isRegularFile(it.toPath(), NOFOLLOW_LINKS) &&
                    it.name.lowercase(Locale.ROOT).let { n -> n.startsWith("charlm") && n.endsWith(".bin") }
            }
        }

        private fun parseModelConfig(
            manifest: JSONObject,
            r0Sess: OrtSession,
            deepSess: OrtSession
        ): ModelConfig {
            val arch = manifest.optString("arch", "prism_electra_hybrid_tok12_engram_r0seam_12l_256_v240")
            val deepInputs = deepSess.inputNames
            val useTokSide12 = "tok_side12" in deepInputs
            val inferredTokSideDim = (deepSess.inputInfo["tok_side12"]?.info as? TensorInfo)
                ?.shape?.getOrNull(2)?.toInt()?.takeIf { it >= CacV25FeatureExtractor.TOK_SIDE_V25_DIM }
            val tokSideDim = inferredTokSideDim
                ?: manifest.optInt("tok_side_dim", CacV25FeatureExtractor.TOK_SIDE_V25_DIM)
                    .coerceAtLeast(CacV25FeatureExtractor.TOK_SIDE_V25_DIM)
            val useEngram = "eg_ids" in deepInputs
            val useR0Seam = "r0_local4" in deepInputs && r0Sess.outputNames.size >= 6
            val useR0DualFovea = manifest.optBoolean("enable_r0_dual_fovea_inference", false)
            val maxLen = manifest.optInt("max_len", 512).coerceIn(64, 2048)
            val defaultMaxPos = if ("electra_hybrid" in arch) 512 else 1024
            val maxPos = manifest.optInt("max_pos", defaultMaxPos).coerceIn(64, 2048)
            val headLen = manifest.optInt("head_len", (maxLen * 0.68).toInt()).coerceIn(32, maxLen)

            val frObj = manifest.optJSONObject("long_focal_router")
            val fr = if (frObj != null) {
                FocalRouterConfig(
                    enabled = frObj.optBoolean("enabled", false),
                    minChars = frObj.optInt("min_chars", 260),
                    winChars = frObj.optInt("win_chars", 160),
                    lambda = frObj.optDouble("lambda", 0.92).toFloat(),
                    rampChars = frObj.optInt("ramp_chars", 60),
                    blendW = frObj.optDouble("blend_w", 0.55),
                    zNormGate = if (frObj.has("z_norm_gate") && !frObj.isNull("z_norm_gate")) {
                        frObj.optDouble("z_norm_gate")
                    } else null,
                    focalGate = frObj.optDouble("focal_gate", 2.0)
                )
            } else {
                FocalRouterConfig()
            }

            return ModelConfig(
                arch = arch,
                maxLen = maxLen,
                headLen = headLen,
                maxPos = maxPos,
                r0B2 = manifest.optInt("r0_b2", 32768).coerceAtLeast(1024),
                r0B3 = manifest.optInt("r0_b3", 24576).coerceAtLeast(1024),
                engramBuckets = manifest.optInt("engram_buckets", 4096).coerceAtLeast(256),
                useTokSide12 = useTokSide12,
                tokSideDim = tokSideDim,
                useEngram = useEngram,
                useR0Seam = useR0Seam,
                useR0DualFovea = useR0DualFovea,
                tempAi = manifest.optDouble("temp_ai", 1.0),
                tempPromo = manifest.optDouble("temp_promo", 1.0),
                lutAiR0 = parseLut(manifest.optJSONObject("lut_ai_r0")),
                lutAiFull = parseLut(manifest.optJSONObject("lut_ai_full")),
                lutPromoR0 = parseLut(manifest.optJSONObject("lut_promo_r0")),
                lutPromoFull = parseLut(manifest.optJSONObject("lut_promo_full")),
                r0ExitTauLo = manifest.optDouble("r0_exit_tau_lo", 0.01),
                r0ExitTauPr = manifest.optDouble("r0_exit_tau_pr", 0.05),
                r0ExitApdMin = manifest.optDouble("r0_exit_apd_min", 0.50),
                r0ExitMaxChars = manifest.optInt("r0_exit_max_chars", 200),
                focalRouter = fr,
                metaOnnxName = manifest.optString("meta_v22_onnx", "v212_meta_v22_fusion.onnx"),
                metaManifestName = manifest.optString("meta_v22_manifest", "meta_v22_fusion_head_v212.json")
            )
        }

        private fun parseLut(obj: JSONObject?): SplineLut? {
            if (obj == null) return null
            val xs = obj.optJSONArray("x") ?: return null
            val ys = obj.optJSONArray("y") ?: return null
            val len = min(xs.length(), ys.length())
            if (len < 2) return null
            return SplineLut(
                x = DoubleArray(len) { xs.getDouble(it) },
                y = DoubleArray(len) { ys.getDouble(it) }
            )
        }

        private fun applySplineLut(pAfterT: Double, lut: SplineLut?): Float {
            if (lut == null) return pAfterT.toFloat()
            val xs = lut.x
            val ys = lut.y
            val n = xs.size
            if (pAfterT <= xs[0]) return ys[0].toFloat()
            if (pAfterT >= xs[n - 1]) return ys[n - 1].toFloat()
            // Binary search matching numpy.interp
            var lo = 0
            var hi = n - 1
            while (hi - lo > 1) {
                val mid = (lo + hi) ushr 1
                if (xs[mid] <= pAfterT) lo = mid else hi = mid
            }
            val x0 = xs[lo]
            val x1 = xs[hi]
            val y0 = ys[lo]
            val y1 = ys[hi]
            if (x1 <= x0) return y0.toFloat()
            val t = (pAfterT - x0) / (x1 - x0)
            return (y0 + t * (y1 - y0)).toFloat()
        }

        private fun sigmoid(x: Double): Double = 1.0 / (1.0 + exp(-x))

        private fun sliceRows(src: FloatArray, dim: Int, indices: List<Int>): FloatArray {
            val out = FloatArray(indices.size * dim)
            for (k in indices.indices) {
                System.arraycopy(src, indices[k] * dim, out, k * dim, dim)
            }
            return out
        }

        private fun sliceCodePoints(cps: IntArray, start: Int, end: Int): String {
            val sb = StringBuilder(end - start)
            for (i in start until end) sb.appendCodePoint(cps[i])
            return sb.toString()
        }

        private fun readTensor1dFloat(res: OrtSession.Result, index: Int, expectedLen: Int): FloatArray {
            val tensor = res[index] as? OnnxTensor
            if (tensor != null) {
                val buf = tensor.floatBuffer
                val avail = buf.remaining()
                val out = FloatArray(expectedLen)
                if (avail > 0) buf.get(out, 0, min(expectedLen, avail))
                return out
            }
            return extract1dFloat(res.get(index).value, expectedLen)
        }

        private fun readTensor2dFloat(res: OrtSession.Result, index: Int, expectedRows: Int): Pair<FloatArray, Int> {
            val tensor = res[index] as? OnnxTensor
            if (tensor != null) {
                val info = tensor.info as? TensorInfo
                val shape = info?.shape
                val buf = tensor.floatBuffer
                val flat = FloatArray(buf.remaining())
                buf.get(flat)
                val dim = if (shape != null && shape.size >= 2) {
                    shape[1].toInt()
                } else if (expectedRows > 0) {
                    flat.size / expectedRows
                } else {
                    0
                }
                return flat to dim
            }
            return extract2dFloat(res.get(index).value, expectedRows)
        }

        private fun extract1dFloat(raw: Any?, expectedLen: Int): FloatArray = when (raw) {
            is FloatArray -> if (raw.size == expectedLen) raw else raw.copyOf(expectedLen)
            is Array<*> -> FloatArray(expectedLen) { i ->
                when (val row = raw[i]) {
                    is FloatArray -> row.firstOrNull() ?: 0.0f
                    is Number -> row.toFloat()
                    else -> 0.0f
                }
            }
            else -> error("Unexpected 1D ONNX float output: ${raw?.javaClass}")
        }

        private fun extract2dFloat(raw: Any?, expectedRows: Int): Pair<FloatArray, Int> = when (raw) {
            is Array<*> -> {
                val first = raw.firstOrNull() as? FloatArray
                    ?: error("Unexpected 2D ONNX float row: ${raw.firstOrNull()?.javaClass}")
                val dim = first.size
                val flat = FloatArray(expectedRows * dim)
                for (i in 0 until expectedRows) {
                    val row = raw[i] as FloatArray
                    System.arraycopy(row, 0, flat, i * dim, dim)
                }
                flat to dim
            }
            is FloatArray -> {
                val dim = if (expectedRows > 0) raw.size / expectedRows else 0
                raw to dim
            }
            else -> error("Unexpected 2D ONNX float output: ${raw?.javaClass}")
        }
    }
}

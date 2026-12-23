// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.bilab.plugin.comment.classifier

import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets
import java.util.Arrays
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt
import kotlin.math.tanh

/**
 * Pure-Kotlin reader and inference core for `charlm_v180.bin` (`MGLM140\0`),
 * aligned 1:1 with `CompactCharLMV140` / `CompactCharLMV150` / `v170_features._ph16_one_py`
 * and `meguviz_native/src/lib.rs::CharLMCore`.
 */
internal class CompactCharLmV180 private constructor(
    private val bmpVocabToId: IntArray, // [65536], default 1 (UNK)
    private val astralVocabToId: HashMap<Int, Int>?,
    private val unigrams: FloatArray, // [4096 * 2]
    private val tables: Array<OrderTable>, // 3 tables for orders 1..3
    private val featMean: FloatArray, // [33]
    private val featScale: FloatArray, // [33]
    private val coef: FloatArray, // [33]
    private val bias: Float,
    val maxChars: Int
) {

    /**
     * Fused single-pass CharLM output shared across R0 `cf17[17..25]` (`lm9`),
     * M6 `m6_ph16` (`ph16`), and Deep `tok_side12` (`localLlr`/`localHit` when `n <= min(maxChars, 1024)`).
     */
    internal class FusedR0AndLocal(
        val lm9: FloatArray,
        val ph16: FloatArray,
        val localLlr: FloatArray?,
        val localHit: FloatArray?
    )

    private inline fun lookupVocabId(cp: Int): Int =
        if (cp in 0..0xFFFF) bmpVocabToId[cp] else (astralVocabToId?.get(cp) ?: 1)

    /**
     * Computes `extract9d`, `extractPh16`, and (for comments within [maxChars]) raw per-char
     * LLR/hit buffers for [extractTokenLocal8ch] in ONE pass of n-gram binary searches.
     */
    fun extractFusedR0AndLocal(cleanCps: IntArray): FusedR0AndLocal {
        val rawN = cleanCps.size
        val len = min(rawN, maxChars)
        if (len == 0) {
            val ph16 = FloatArray(16).apply {
                this[3] = 1.0f
                this[14] = 1.0f
            }
            return FusedR0AndLocal(
                lm9 = extract9d(cleanCps),
                ph16 = ph16,
                localLlr = null,
                localHit = null
            )
        }

        val captureLocal = rawN <= maxChars && rawN <= MAX_LOCAL_EVAL_CHARS
        val localLlr = if (captureLocal) FloatArray(rawN * 4) else null
        val localHit = if (captureLocal) FloatArray(rawN * 4) else null

        val ids = IntArray(len)
        val p0 = DoubleArray(len)
        val p1 = DoubleArray(len)
        val keys = LongArray(len)
        var covVocCnt = 0
        for (i in 0 until len) {
            val cid = lookupVocabId(cleanCps[i])
            ids[i] = cid
            if (cid >= 2) covVocCnt++
            p0[i] = unigrams[cid * 2].toDouble()
            p1[i] = unigrams[cid * 2 + 1].toDouble()
            keys[i] = cid.toLong()
        }

        val raw33 = FloatArray(33)
        val meanH = DoubleArray(4)
        val h4 = DoubleArray(len)
        var covGe3Cnt = 0
        val invL = 1.0 / len.toDouble()

        for (order in 0 until CHARLM_ORDER) {
            var sumLlr = 0.0
            var sumPos = 0.0
            var sumNeg = 0.0
            var sumSq = 0.0
            var sumLp0 = 0.0
            var sumLp1 = 0.0
            var minLlr = Double.POSITIVE_INFINITY
            var maxLlr = Double.NEGATIVE_INFINITY
            var sumH = 0.0

            if (order == 0) {
                for (i in 0 until len) {
                    val lp0 = ln(max(p0[i], 1e-12))
                    val lp1 = ln(max(p1[i], 1e-12))
                    val llr = lp1 - lp0
                    sumLlr += llr
                    if (llr > 0.0) sumPos += llr else sumNeg += llr
                    sumSq += llr * llr
                    sumLp0 += lp0
                    sumLp1 += lp1
                    if (llr < minLlr) minLlr = llr
                    if (llr > maxLlr) maxLlr = llr

                    val hv = (-lp0).coerceIn(PH_CLIP_LO, PH_CLIP_HI)
                    sumH += hv

                    if (localLlr != null && localHit != null) {
                        val dst = i * 4
                        localHit[dst] = if (ids[i] >= 2) 1.0f else 0.0f
                        localLlr[dst] = llr.toFloat().coerceIn(-3.0f, 3.0f)
                    }
                }
            } else {
                val tb = tables[order - 1]
                val sm = CHARLM_SMOOTH[order]
                val shift = CHARLM_BITS * order
                val tbKeys = tb.keys
                val tbC0 = tb.count0
                val tbC1 = tb.count1
                val tbCtx = tb.contexts
                val tbD0 = tb.den0
                val tbD1 = tb.den1
                for (i in 0 until len) {
                    val lag = if (i >= order) ids[i - order].toLong() else 0L
                    val k = keys[i] or (lag shl shift)
                    keys[i] = k
                    val ji = Arrays.binarySearch(tbKeys, k)
                    val j0 = if (ji >= 0) tbC0[ji].toDouble() else 0.0
                    val j1 = if (ji >= 0) tbC1[ji].toDouble() else 0.0
                    val ctx = k ushr CHARLM_BITS
                    val di = Arrays.binarySearch(tbCtx, ctx)
                    val d0 = if (di >= 0) tbD0[di].toDouble() else 0.0
                    val d1 = if (di >= 0) tbD1[di].toDouble() else 0.0
                    val np0 = (j0 + sm * p0[i]) / (d0 + sm)
                    val np1 = (j1 + sm * p1[i]) / (d1 + sm)
                    p0[i] = np0
                    p1[i] = np1

                    val lp0 = ln(max(np0, 1e-12))
                    val lp1 = ln(max(np1, 1e-12))
                    val llr = lp1 - lp0
                    sumLlr += llr
                    if (llr > 0.0) sumPos += llr else sumNeg += llr
                    sumSq += llr * llr
                    sumLp0 += lp0
                    sumLp1 += lp1
                    if (llr < minLlr) minLlr = llr
                    if (llr > maxLlr) maxLlr = llr

                    val hv = (-lp0).coerceIn(PH_CLIP_LO, PH_CLIP_HI)
                    sumH += hv
                    if (order == 2 && j0 > 0.0) {
                        covGe3Cnt++
                    } else if (order == 3) {
                        h4[i] = hv
                    }

                    if (localLlr != null && localHit != null) {
                        val dst = i * 4 + order
                        localHit[dst] = if (j0 + j1 > 0.0) 1.0f else 0.0f
                        localLlr[dst] = llr.toFloat().coerceIn(-3.0f, 3.0f)
                    }
                }
            }

            meanH[order] = sumH * invL
            val avg = sumLlr * invL
            val std = sqrt(max(sumSq * invL - avg * avg, 0.0))
            val base = order * 8
            raw33[base + 0] = avg.toFloat()
            raw33[base + 1] = (sumPos * invL).toFloat()
            raw33[base + 2] = (sumNeg * invL).toFloat()
            raw33[base + 3] = std.toFloat()
            raw33[base + 4] = (sumLp0 * invL).toFloat()
            raw33[base + 5] = (sumLp1 * invL).toFloat()
            raw33[base + 6] = minLlr.toFloat()
            raw33[base + 7] = maxLlr.toFloat()
        }
        raw33[32] = ln(1.0 + len.toDouble()).toFloat()

        var zRaw = bias
        for (k in 0 until 33) {
            val xs = ((raw33[k] - featMean[k]) / featScale[k]).coerceIn(-8.0f, 8.0f)
            zRaw += xs * coef[k]
        }
        val zSoft = (4.0 * tanh((zRaw / 4.0f).toDouble())).toFloat()
        val lm9 = floatArrayOf(
            raw33[0].coerceIn(-3.0f, 3.0f),
            raw33[8].coerceIn(-3.0f, 3.0f),
            raw33[16].coerceIn(-3.0f, 3.0f),
            raw33[24].coerceIn(-3.0f, 3.0f),
            raw33[25].coerceIn(0.0f, 3.0f),
            raw33[26].coerceIn(-3.0f, 0.0f),
            raw33[27].coerceIn(0.0f, 3.0f),
            (raw33[31] / 3.0f).coerceIn(-2.0f, 2.0f),
            zSoft
        )

        val ph16 = finishPh16(h4, meanH, covGe3Cnt, covVocCnt, len, invL)
        return FusedR0AndLocal(lm9, ph16, localLlr, localHit)
    }

    private fun finishPh16(
        h4: DoubleArray,
        meanH: DoubleArray,
        covGe3Cnt: Int,
        covVocCnt: Int,
        l: Int,
        invL: Double
    ): FloatArray {
        val out = FloatArray(16)
        // FP64 Welford mean & variance on h4
        var wMean = 0.0
        var wM2 = 0.0
        var jTailSum = 0.0
        for (i in 0 until l) {
            val x = h4[i]
            val delta = x - wMean
            wMean += delta / (i + 1).toDouble()
            wM2 += delta * (x - wMean)
            if (x > PH_Q90_THRESH) {
                jTailSum += x - PH_Q90_THRESH
            }
        }
        val variance = wM2 * invL

        var dSum = 0.0
        for (i in 0 until l - 1) {
            val diff = h4[i + 1] - h4[i]
            dSum += diff * diff
        }
        val dVal = if (l >= 2) dSum / (l - 1).toDouble() else 0.0

        val validQ = if (l >= 6 && variance > 1e-6) 1.0 else 0.0
        val qVal = if (validQ > 0.5) dVal / (variance + 1e-6) else 1.0

        val ps = DoubleArray(l + 1)
        for (i in 0 until l) {
            ps[i + 1] = ps[i] + h4[i]
        }

        val n2 = l / 2
        var e2 = 0.0
        if (n2 >= 3) {
            var s2 = 0.0
            for (j in 0 until n2) {
                val diff2 = ((ps[2 * j + 2] - ps[2 * j + 1]) - (ps[2 * j + 1] - ps[2 * j])) * 0.5
                s2 += diff2 * diff2
            }
            e2 = s2 / n2.toDouble()
        }

        val n4 = l / 4
        var e4 = 0.0
        if (n4 >= 3) {
            var s4 = 0.0
            for (j in 0 until n4) {
                val diff4 = ((ps[4 * j + 4] - ps[4 * j + 2]) - (ps[4 * j + 2] - ps[4 * j])) * 0.25
                s4 += diff4 * diff4
            }
            e4 = s4 / n4.toDouble()
        }

        val validHaar = if (n4 >= 3) 1.0 else 0.0
        val r42 = if (validHaar > 0.5) e4 / (e2 + 1e-4) else 1.0

        out[0] = sanitizeFinite(wMean.toFloat(), -18.0f, 18.0f)
        out[1] = sanitizeFinite(ln(variance + 1e-4).toFloat(), -18.0f, 18.0f)
        out[2] = sanitizeFinite(ln(dVal + 1e-4).toFloat(), -18.0f, 18.0f)
        out[3] = sanitizeFinite(qVal.toFloat(), -18.0f, 18.0f)
        out[4] = validQ.toFloat()
        out[5] = sanitizeFinite((meanH[0] - meanH[3]).toFloat(), -18.0f, 18.0f)
        out[6] = sanitizeFinite((meanH[1] - meanH[2]).toFloat(), -18.0f, 18.0f)
        out[7] = sanitizeFinite((meanH[2] - meanH[3]).toFloat(), -18.0f, 18.0f)
        out[8] = (covGe3Cnt.toDouble() * invL).toFloat()
        out[9] = (covVocCnt.toDouble() * invL).toFloat()
        out[10] = ln(1.0 + l.toDouble()).toFloat()
        out[11] = (jTailSum * invL).toFloat()
        out[12] = sanitizeFinite(ln(e2 + 1e-4).toFloat(), -18.0f, 18.0f)
        out[13] = sanitizeFinite(ln(e4 + 1e-4).toFloat(), -18.0f, 18.0f)
        out[14] = sanitizeFinite(r42.toFloat(), -18.0f, 18.0f)
        out[15] = validHaar.toFloat()
        return out
    }

    private class OrderTable(
        val keys: LongArray,
        val count0: IntArray,
        val count1: IntArray,
        val contexts: LongArray,
        val den0: IntArray,
        val den1: IntArray
    )

    /** Global 9-d CharLM LLR vector appended to R0 `cf17` (`[17..25]`). */
    fun extract9d(cleanCps: IntArray): FloatArray {
        val len = min(cleanCps.size, maxChars)
        val effLen = max(1, len)
        val ids = IntArray(effLen)
        if (len == 0) {
            ids[0] = lookupVocabId(0)
        } else {
            for (i in 0 until len) {
                ids[i] = lookupVocabId(cleanCps[i])
            }
        }

        val p0 = DoubleArray(effLen)
        val p1 = DoubleArray(effLen)
        val keys = LongArray(effLen)
        for (i in 0 until effLen) {
            val cid = ids[i]
            p0[i] = unigrams[cid * 2].toDouble()
            p1[i] = unigrams[cid * 2 + 1].toDouble()
            keys[i] = cid.toLong()
        }

        val raw33 = FloatArray(33)
        val invL = 1.0 / effLen.toDouble()
        for (order in 0 until CHARLM_ORDER) {
            if (order > 0) {
                val tb = tables[order - 1]
                val sm = CHARLM_SMOOTH[order]
                val shift = CHARLM_BITS * order
                for (i in 0 until effLen) {
                    val lag = if (i >= order) ids[i - order].toLong() else 0L
                    val k = keys[i] or (lag shl shift)
                    keys[i] = k
                    val ji = Arrays.binarySearch(tb.keys, k)
                    val j0 = if (ji >= 0) tb.count0[ji].toDouble() else 0.0
                    val j1 = if (ji >= 0) tb.count1[ji].toDouble() else 0.0
                    val ctx = k ushr CHARLM_BITS
                    val di = Arrays.binarySearch(tb.contexts, ctx)
                    val d0 = if (di >= 0) tb.den0[di].toDouble() else 0.0
                    val d1 = if (di >= 0) tb.den1[di].toDouble() else 0.0
                    p0[i] = (j0 + sm * p0[i]) / (d0 + sm)
                    p1[i] = (j1 + sm * p1[i]) / (d1 + sm)
                }
            }
            var sumLlr = 0.0
            var sumPos = 0.0
            var sumNeg = 0.0
            var sumSq = 0.0
            var sumLp0 = 0.0
            var sumLp1 = 0.0
            var minLlr = Double.POSITIVE_INFINITY
            var maxLlr = Double.NEGATIVE_INFINITY
            for (i in 0 until effLen) {
                val lp0 = ln(max(p0[i], 1e-12))
                val lp1 = ln(max(p1[i], 1e-12))
                val llr = lp1 - lp0
                sumLlr += llr
                if (llr > 0.0) sumPos += llr else sumNeg += llr
                sumSq += llr * llr
                sumLp0 += lp0
                sumLp1 += lp1
                if (llr < minLlr) minLlr = llr
                if (llr > maxLlr) maxLlr = llr
            }
            val avg = sumLlr * invL
            val std = sqrt(max(sumSq * invL - avg * avg, 0.0))
            val base = order * 8
            raw33[base + 0] = avg.toFloat()
            raw33[base + 1] = (sumPos * invL).toFloat()
            raw33[base + 2] = (sumNeg * invL).toFloat()
            raw33[base + 3] = std.toFloat()
            raw33[base + 4] = (sumLp0 * invL).toFloat()
            raw33[base + 5] = (sumLp1 * invL).toFloat()
            raw33[base + 6] = minLlr.toFloat()
            raw33[base + 7] = maxLlr.toFloat()
        }
        raw33[32] = ln(1.0 + effLen.toDouble()).toFloat()

        var zRaw = bias
        for (k in 0 until 33) {
            val xs = ((raw33[k] - featMean[k]) / featScale[k]).coerceIn(-8.0f, 8.0f)
            zRaw += xs * coef[k]
        }
        val zSoft = (4.0 * tanh((zRaw / 4.0f).toDouble())).toFloat()
        return floatArrayOf(
            raw33[0].coerceIn(-3.0f, 3.0f),
            raw33[8].coerceIn(-3.0f, 3.0f),
            raw33[16].coerceIn(-3.0f, 3.0f),
            raw33[24].coerceIn(-3.0f, 3.0f),
            raw33[25].coerceIn(0.0f, 3.0f),
            raw33[26].coerceIn(-3.0f, 0.0f),
            raw33[27].coerceIn(0.0f, 3.0f),
            (raw33[31] / 3.0f).coerceIn(-2.0f, 2.0f),
            zSoft
        )
    }

    /** M6 pure `P_H^(1..4)` 16-d features (`m6_ph16`). */
    fun extractPh16(cleanCps: IntArray): FloatArray {
        val out = FloatArray(16)
        out[3] = 1.0f // Q default
        out[14] = 1.0f // R42 default
        val l = min(cleanCps.size, maxChars)
        if (l == 0) return out

        val ids = IntArray(l)
        val p0 = DoubleArray(l)
        val keys = LongArray(l)
        var covVocCnt = 0
        for (i in 0 until l) {
            val cid = lookupVocabId(cleanCps[i])
            ids[i] = cid
            if (cid >= 2) covVocCnt++
            p0[i] = unigrams[cid * 2].toDouble()
            keys[i] = cid.toLong()
        }

        val meanH = DoubleArray(4)
        val h4 = DoubleArray(l)
        var covGe3Cnt = 0
        val invL = 1.0 / l.toDouble()

        for (order in 0 until CHARLM_ORDER) {
            if (order == 0) {
                var s = 0.0
                for (i in 0 until l) {
                    val hv = (-ln(max(1e-12, p0[i]))).coerceIn(PH_CLIP_LO, PH_CLIP_HI)
                    s += hv
                }
                meanH[0] = s * invL
            } else {
                val tb = tables[order - 1]
                val sm = CHARLM_SMOOTH[order]
                val shift = CHARLM_BITS * order
                var s = 0.0
                for (i in 0 until l) {
                    val lag = if (i >= order) ids[i - order].toLong() else 0L
                    val k = keys[i] or (lag shl shift)
                    keys[i] = k
                    val ji = Arrays.binarySearch(tb.keys, k)
                    val j0 = if (ji >= 0) tb.count0[ji].toDouble() else 0.0
                    val ctx = k ushr CHARLM_BITS
                    val di = Arrays.binarySearch(tb.contexts, ctx)
                    val d0 = if (di >= 0) tb.den0[di].toDouble() else 0.0
                    p0[i] = (j0 + sm * p0[i]) / (d0 + sm)
                    val hv = (-ln(max(1e-12, p0[i]))).coerceIn(PH_CLIP_LO, PH_CLIP_HI)
                    s += hv
                    if (order == 2 && j0 > 0.0) {
                        covGe3Cnt++
                    } else if (order == 3) {
                        h4[i] = hv
                    }
                }
                meanH[order] = s * invL
            }
        }

        // FP64 Welford mean & variance on h4
        var wMean = 0.0
        var wM2 = 0.0
        var jTailSum = 0.0
        for (i in 0 until l) {
            val x = h4[i]
            val delta = x - wMean
            wMean += delta / (i + 1).toDouble()
            wM2 += delta * (x - wMean)
            if (x > PH_Q90_THRESH) {
                jTailSum += x - PH_Q90_THRESH
            }
        }
        val variance = wM2 * invL

        var dSum = 0.0
        for (i in 0 until l - 1) {
            val diff = h4[i + 1] - h4[i]
            dSum += diff * diff
        }
        val dVal = if (l >= 2) dSum / (l - 1).toDouble() else 0.0

        val validQ = if (l >= 6 && variance > 1e-6) 1.0 else 0.0
        val qVal = if (validQ > 0.5) dVal / (variance + 1e-6) else 1.0

        val ps = DoubleArray(l + 1)
        for (i in 0 until l) {
            ps[i + 1] = ps[i] + h4[i]
        }

        val n2 = l / 2
        var e2 = 0.0
        if (n2 >= 3) {
            var s2 = 0.0
            for (j in 0 until n2) {
                val diff2 = ((ps[2 * j + 2] - ps[2 * j + 1]) - (ps[2 * j + 1] - ps[2 * j])) * 0.5
                s2 += diff2 * diff2
            }
            e2 = s2 / n2.toDouble()
        }

        val n4 = l / 4
        var e4 = 0.0
        if (n4 >= 3) {
            var s4 = 0.0
            for (j in 0 until n4) {
                val diff4 = ((ps[4 * j + 4] - ps[4 * j + 2]) - (ps[4 * j + 2] - ps[4 * j])) * 0.25
                s4 += diff4 * diff4
            }
            e4 = s4 / n4.toDouble()
        }

        val validHaar = if (n4 >= 3) 1.0 else 0.0
        val r42 = if (validHaar > 0.5) e4 / (e2 + 1e-4) else 1.0

        out[0] = sanitizeFinite(wMean.toFloat(), -18.0f, 18.0f)
        out[1] = sanitizeFinite(ln(variance + 1e-4).toFloat(), -18.0f, 18.0f)
        out[2] = sanitizeFinite(ln(dVal + 1e-4).toFloat(), -18.0f, 18.0f)
        out[3] = sanitizeFinite(qVal.toFloat(), -18.0f, 18.0f)
        out[4] = validQ.toFloat()
        out[5] = sanitizeFinite((meanH[0] - meanH[3]).toFloat(), -18.0f, 18.0f)
        out[6] = sanitizeFinite((meanH[1] - meanH[2]).toFloat(), -18.0f, 18.0f)
        out[7] = sanitizeFinite((meanH[2] - meanH[3]).toFloat(), -18.0f, 18.0f)
        out[8] = (covGe3Cnt.toDouble() * invL).toFloat()
        out[9] = (covVocCnt.toDouble() * invL).toFloat()
        out[10] = ln(1.0 + l.toDouble()).toFloat()
        out[11] = (jTailSum * invL).toFloat()
        out[12] = sanitizeFinite(ln(e2 + 1e-4).toFloat(), -18.0f, 18.0f)
        out[13] = sanitizeFinite(ln(e4 + 1e-4).toFloat(), -18.0f, 18.0f)
        out[14] = sanitizeFinite(r42.toFloat(), -18.0f, 18.0f)
        out[15] = validHaar.toFloat()
        return out
    }

    /**
     * Token-aligned 8-channel local CharLM LLR & hit-rates (`[nTok * 8]`),
     * matching `CompactCharLMV150.extract_token_local_8ch` & `CharLMCore::extract_local_8ch_one`.
     */
    fun extractTokenLocal8ch(
        cleanText: String,
        cleanCps: IntArray,
        offsets: IntArray,
        nTok: Int,
        precomputed: FusedR0AndLocal? = null
    ): FloatArray {
        val out = FloatArray(nTok * 8)
        val n = cleanCps.size
        if (nTok == 0 || n == 0) return out

        val validCh = BooleanArray(n) { idx -> cleanCps[idx] >= 128 }
        markPlaceholderCharsInvalid(cleanText, validCh)

        val charLlr: FloatArray
        val charHit: FloatArray
        val cachedLlr = precomputed?.localLlr
        val cachedHit = precomputed?.localHit
        if (cachedLlr != null && cachedHit != null && cachedLlr.size == n * 4) {
            charLlr = cachedLlr.copyOf()
            charHit = cachedHit.copyOf()
        } else {
            charLlr = FloatArray(n * 4)
            charHit = FloatArray(n * 4)

            fun scoreSpan(start: Int, end: Int, keepFrom: Int) {
                val l = end - start
                if (l <= 0) return
                val ids = IntArray(l)
                val p0 = DoubleArray(l)
                val p1 = DoubleArray(l)
                val keys = LongArray(l)
                for (i in 0 until l) {
                    val cid = lookupVocabId(cleanCps[start + i])
                    ids[i] = cid
                    p0[i] = unigrams[cid * 2].toDouble()
                    p1[i] = unigrams[cid * 2 + 1].toDouble()
                    keys[i] = cid.toLong()
                }
                val off = keepFrom - start
                for (order in 0 until CHARLM_ORDER) {
                    if (order == 0) {
                        for (i in off until l) {
                            val dst = (start + i) * 4
                            charHit[dst] = if (ids[i] >= 2) 1.0f else 0.0f
                            val lp0 = ln(max(p0[i], 1e-12))
                            val lp1 = ln(max(p1[i], 1e-12))
                            charLlr[dst] = (lp1 - lp0).toFloat().coerceIn(-3.0f, 3.0f)
                        }
                    } else {
                        val tb = tables[order - 1]
                        val sm = CHARLM_SMOOTH[order]
                        val shift = CHARLM_BITS * order
                        for (i in 0 until l) {
                            val lag = if (i >= order) ids[i - order].toLong() else 0L
                            val k = keys[i] or (lag shl shift)
                            keys[i] = k
                            val ji = Arrays.binarySearch(tb.keys, k)
                            val j0 = if (ji >= 0) tb.count0[ji].toDouble() else 0.0
                            val j1 = if (ji >= 0) tb.count1[ji].toDouble() else 0.0
                            val ctx = k ushr CHARLM_BITS
                            val di = Arrays.binarySearch(tb.contexts, ctx)
                            val d0 = if (di >= 0) tb.den0[di].toDouble() else 0.0
                            val d1 = if (di >= 0) tb.den1[di].toDouble() else 0.0
                            p0[i] = (j0 + sm * p0[i]) / (d0 + sm)
                            p1[i] = (j1 + sm * p1[i]) / (d1 + sm)
                            if (i >= off) {
                                val dst = (start + i) * 4 + order
                                charHit[dst] = if (j0 + j1 > 0.0) 1.0f else 0.0f
                                val lp0 = ln(max(p0[i], 1e-12))
                                val lp1 = ln(max(p1[i], 1e-12))
                                charLlr[dst] = (lp1 - lp0).toFloat().coerceIn(-3.0f, 3.0f)
                            }
                        }
                    }
                }
            }

            if (n <= MAX_LOCAL_EVAL_CHARS) {
                scoreSpan(0, n, 0)
            } else {
                val half = MAX_LOCAL_EVAL_CHARS / 2
                scoreSpan(0, half, 0)
                val tailKeep = n - half
                val ctxStart = max(0, tailKeep - 3)
                scoreSpan(ctxStart, n, tailKeep)
            }
        }

        for (i in 0 until n) {
            if (!validCh[i]) {
                val base = i * 4
                for (o in 0 until 4) {
                    charLlr[base + o] = 0.0f
                    charHit[base + o] = 0.0f
                }
            }
        }

        val share = FloatArray(n)
        for (ti in 0 until nTok) {
            val a = offsets[ti * 2]
            val b = offsets[ti * 2 + 1]
            if (a in 0 until b && b <= n) {
                for (ci in a until b) {
                    share[ci] += 1.0f
                }
            }
        }
        for (i in 0 until n) {
            if (share[i] < 1.0f) share[i] = 1.0f
        }

        for (ti in 0 until nTok) {
            val a = offsets[ti * 2]
            val bRaw = offsets[ti * 2 + 1]
            if (a < 0 || bRaw <= a || a >= n) continue
            val b = min(bRaw, n)
            var wSum = 0.0
            for (ci in a until b) {
                wSum += 1.0 / share[ci].toDouble()
            }
            if (wSum <= 1e-8) continue
            val invW = 1.0 / wSum
            val outBase = ti * 8
            for (ci in a until b) {
                val wn = (1.0 / share[ci].toDouble()) * invW
                val cBase = ci * 4
                for (o in 0 until 4) {
                    out[outBase + o] += (charLlr[cBase + o].toDouble() * wn).toFloat()
                    out[outBase + 4 + o] += (charHit[cBase + o].toDouble() * wn).toFloat()
                }
            }
        }
        return out
    }

    /** Fallback Kadane focal window selector for `long_focal_router` if `r0_peak_rel` is absent. */
    fun kadaneFocalWindow(cleanCps: IntArray, winChars: Int = 160, lambda: Float = 0.92f): IntArray {
        val n = cleanCps.size
        if (n <= winChars) return intArrayOf(0, n)
        val ids = IntArray(n) { lookupVocabId(cleanCps[it]) }
        val p0 = DoubleArray(n) { unigrams[ids[it] * 2].toDouble() }
        val p1 = DoubleArray(n) { unigrams[ids[it] * 2 + 1].toDouble() }
        val keys = LongArray(n) { ids[it].toLong() }
        for (order in 1 until CHARLM_ORDER) {
            val tb = tables[order - 1]
            val sm = CHARLM_SMOOTH[order]
            val shift = CHARLM_BITS * order
            for (i in 0 until n) {
                val lag = if (i >= order) ids[i - order].toLong() else 0L
                val k = keys[i] or (lag shl shift)
                keys[i] = k
                val ji = Arrays.binarySearch(tb.keys, k)
                val j0 = if (ji >= 0) tb.count0[ji].toDouble() else 0.0
                val j1 = if (ji >= 0) tb.count1[ji].toDouble() else 0.0
                val ctx = k ushr CHARLM_BITS
                val di = Arrays.binarySearch(tb.contexts, ctx)
                val d0 = if (di >= 0) tb.den0[di].toDouble() else 0.0
                val d1 = if (di >= 0) tb.den1[di].toDouble() else 0.0
                p0[i] = (j0 + sm * p0[i]) / (d0 + sm)
                p1[i] = (j1 + sm * p1[i]) / (d1 + sm)
            }
        }
        val scores = DoubleArray(n) { i ->
            if (cleanCps[i] < 128) 0.0
            else (ln(max(p1[i], 1e-12)) - ln(max(p0[i], 1e-12))).coerceIn(-3.0, 3.0)
        }
        val ps = DoubleArray(n + 1)
        for (i in 0 until n) ps[i + 1] = ps[i] + scores[i]
        var bestSum = Double.NEGATIVE_INFINITY
        var bestStart = 0
        for (st in 0..(n - winChars)) {
            val s = ps[st + winChars] - ps[st]
            if (s > bestSum) {
                bestSum = s
                bestStart = st
            }
        }
        return intArrayOf(bestStart, bestStart + winChars)
    }

    private fun markPlaceholderCharsInvalid(cleanText: String, validCh: BooleanArray) {
        if ('<' !in cleanText) return
        // Build UTF-16 index -> code-point index map only when '<' appears.
        val utf16ToCp = IntArray(cleanText.length + 1)
        var cpIdx = 0
        var u = 0
        while (u < cleanText.length) {
            utf16ToCp[u] = cpIdx
            val cp = cleanText.codePointAt(u)
            val step = Character.charCount(cp)
            if (step == 2) utf16ToCp[u + 1] = cpIdx
            u += step
            cpIdx++
        }
        utf16ToCp[cleanText.length] = cpIdx

        for (m in PII_PLACEHOLDER_RE.findAll(cleanText)) {
            val sCp = utf16ToCp[m.range.first]
            val eCp = utf16ToCp[m.range.last + 1]
            for (ci in sCp until min(eCp, validCh.size)) {
                validCh[ci] = false
            }
        }
    }

    companion object {
        private val MAGIC = byteArrayOf(
            'M'.code.toByte(), 'G'.code.toByte(), 'L'.code.toByte(), 'M'.code.toByte(),
            '1'.code.toByte(), '4'.code.toByte(), '0'.code.toByte(), 0x00
        )
        private const val CHARLM_BITS = 12
        private const val CHARLM_VOCAB = 1 shl CHARLM_BITS // 4096
        private const val CHARLM_ORDER = 4
        private val CHARLM_SMOOTH = doubleArrayOf(0.0, 8.0, 8.0, 12.0)
        private const val MAX_LOCAL_EVAL_CHARS = 1024
        private const val PH_CLIP_LO = 0.05
        private const val PH_CLIP_HI = 18.0
        private const val PH_Q90_THRESH = 14.0

        private val PII_PLACEHOLDER_RE = Regex("<(?:MENTION|URL|CONTACT_ID|REPLY_HDR|BOS|EOS|PAD|SEP|UNK)>")

        private fun sanitizeFinite(v: Float, lo: Float, hi: Float): Float = when {
            v.isNaN() -> 0.0f
            v == Float.POSITIVE_INFINITY -> hi
            v == Float.NEGATIVE_INFINITY -> lo
            else -> v
        }

        fun load(file: File): CompactCharLmV180 {
            val data = file.readBytes()
            require(data.size >= 16 && data.copyOfRange(0, 8).contentEquals(MAGIC)) {
                "Invalid CompactCharLM magic in ${file.name}"
            }
            val bb = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN)
            bb.position(8)
            val nVocab = bb.short.toInt() and 0xFFFF
            val maxChars = bb.short.toInt() and 0xFFFF
            val vocabByteLen = bb.int
            val vocabBytes = ByteArray(vocabByteLen)
            bb.get(vocabBytes)
            val vocabStr = String(vocabBytes, StandardCharsets.UTF_8)
            val vocabCps = ZeroUnkWordPieceTokenizerV210.stringToCodePoints(vocabStr)
            require(vocabCps.size == nVocab) { "CharLM vocab mismatch: ${vocabCps.size} != $nVocab" }
            val bmpVocab = IntArray(65536) { 1 }
            var astralVocab: HashMap<Int, Int>? = null
            for (i in vocabCps.indices) {
                val cp = vocabCps[i]
                val vid = i + 2
                if (cp in 0..0xFFFF) {
                    bmpVocab[cp] = vid
                } else {
                    val map = astralVocab ?: HashMap<Int, Int>().also { astralVocab = it }
                    map[cp] = vid
                }
            }

            val unigrams = FloatArray(CHARLM_VOCAB * 2) { bb.float }
            val featMean = FloatArray(33) { bb.float }
            val featScale = FloatArray(33) { max(bb.float, 1e-5f) }
            val coef = FloatArray(33) { bb.float }
            val bias = bb.float

            val tables = Array(CHARLM_ORDER - 1) { oi ->
                val nk = bb.int
                val nOv = bb.int
                val keys = LongArray(nk)
                if (oi == 0) {
                    for (i in 0 until nk) {
                        keys[i] = bb.int.toLong() and 0xFFFFFFFFL
                    }
                } else {
                    for (i in 0 until nk) {
                        keys[i] = bb.int.toLong() and 0xFFFFFFFFL
                    }
                    for (i in 0 until nk) {
                        val hi = bb.short.toLong() and 0xFFFFL
                        keys[i] = keys[i] or (hi shl 32)
                    }
                }
                val c0 = IntArray(nk)
                val c1 = IntArray(nk)
                for (i in 0 until nk) {
                    c0[i] = bb.short.toInt() and 0xFFFF
                    c1[i] = bb.short.toInt() and 0xFFFF
                }
                if (nOv > 0) {
                    val ovIdx = IntArray(nOv) { bb.int }
                    for (k in 0 until nOv) {
                        val idx = ovIdx[k]
                        c0[idx] = bb.int
                        c1[idx] = bb.int
                    }
                }
                // Keys are stored strictly sorted, so (keys >>> 12) is monotonically non-decreasing.
                if (nk == 0) {
                    OrderTable(keys, c0, c1, LongArray(0), IntArray(0), IntArray(0))
                } else {
                    var uniqCtx = 1
                    var prevCtx = keys[0] ushr CHARLM_BITS
                    for (i in 1 until nk) {
                        val ctx = keys[i] ushr CHARLM_BITS
                        if (ctx != prevCtx) {
                            uniqCtx++
                            prevCtx = ctx
                        }
                    }
                    val contexts = LongArray(uniqCtx)
                    val den0 = IntArray(uniqCtx)
                    val den1 = IntArray(uniqCtx)
                    var outIdx = 0
                    prevCtx = keys[0] ushr CHARLM_BITS
                    contexts[0] = prevCtx
                    var s0 = c0[0]
                    var s1 = c1[0]
                    for (i in 1 until nk) {
                        val ctx = keys[i] ushr CHARLM_BITS
                        if (ctx == prevCtx) {
                            s0 += c0[i]
                            s1 += c1[i]
                        } else {
                            den0[outIdx] = s0
                            den1[outIdx] = s1
                            outIdx++
                            prevCtx = ctx
                            contexts[outIdx] = ctx
                            s0 = c0[i]
                            s1 = c1[i]
                        }
                    }
                    den0[outIdx] = s0
                    den1[outIdx] = s1
                    OrderTable(keys, c0, c1, contexts, den0, den1)
                }
            }
            return CompactCharLmV180(bmpVocab, astralVocab, unigrams, tables, featMean, featScale, coef, bias, maxChars)
        }
    }
}

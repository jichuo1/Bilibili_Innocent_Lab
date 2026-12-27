// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.bilab.plugin.visual.srcls

import java.io.File
import java.lang.ref.SoftReference
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.util.Locale
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Ultra-lightweight Auto SR Scene Classifier (Anime vs Live/General) using compact 'BIL2' INT8/INT4
 * weights inside the official `visual-sr-cls` plugin.
 *
 * - Zero external ML framework dependencies; optional standalone NEON JNI (`libbil_visual_sr_cls.so`)
 *   with automatic pure-Kotlin fallback.
 * - Immutable [ModelWeights] are verified (magic, version, exact length, constant-time SHA-256,
 *   full static graph/shape validation) and cached process-wide behind a [SoftReference].
 * - Mutable scratch buffers remain strictly instance-private so sessions never share writable state.
 */
internal class AutoSrSceneClassifier private constructor(
    private val weights: ModelWeights,
) {
    val inputSize: Int get() = weights.inputSize
    val enterAnimeThreshold: Float get() = weights.enterAnimeThreshold
    val exitAnimeThreshold: Float get() = weights.exitAnimeThreshold

    data class Prediction(
        val probLive: Float,
        val probAnime: Float,
        val probUi: Float,
        val isTransition: Boolean,
    )

    private sealed interface Op {
        object ResStart : Op
        object ResAdd : Op
        object TapPool : Op

        class Conv(
            val inC: Int,
            val outC: Int,
            val k: Int,
            val stride: Int,
            val groups: Int,
            val act: Int, // 0=none, 1=relu, 2=relu6, 3=hardswish
            val weight: FloatArray,
            val bias: FloatArray,
        ) : Op

        class SE(
            val inC: Int,
            val midC: Int,
            val w1: FloatArray,
            val b1: FloatArray,
            val w2: FloatArray,
            val b2: FloatArray,
        ) : Op
    }

    private class LinearLayer(
        val inF: Int,
        val outF: Int,
        val weight: FloatArray,
        val bias: FloatArray,
    )

    private class ModelWeights(
        val inputSize: Int,
        val enterAnimeThreshold: Float,
        val exitAnimeThreshold: Float,
        val ops: List<Op>,
        val headLayers: List<LinearLayer>,
        val maxActElements: Int,
        val maxResElements: Int,
        val maxSeChannels: Int,
        val maxSeMid: Int,
    )

    // Strictly instance-private workspaces (never shared across threads/controllers).
    private val inputBuf = FloatArray(3 * weights.inputSize * weights.inputSize)
    private val bufA = FloatArray(weights.maxActElements)
    private val bufB = FloatArray(weights.maxActElements)
    private val resBuf = FloatArray(weights.maxResElements)
    private val pooledBuf = FloatArray(weights.headLayers.first().inF)
    private val headBufs = Array(weights.headLayers.size) { FloatArray(weights.headLayers[it].outF) }
    private val seGapBuf = FloatArray(weights.maxSeChannels)
    private val seMidBuf = FloatArray(weights.maxSeMid)
    private var rowMeanBuf = FloatArray(0)
    private var rowStdBuf = FloatArray(0)
    private var colSumBuf = FloatArray(0)
    private var colSqBuf = FloatArray(0)
    private val activeBoxOut = IntArray(4)

    internal val sharedWeightsToken: Any get() = weights

    private fun ensureActiveBoxScratch(sh: Int, sw: Int) {
        if (rowMeanBuf.size < sh) {
            rowMeanBuf = FloatArray(sh)
            rowStdBuf = FloatArray(sh)
        }
        if (colSumBuf.size < sw) {
            colSumBuf = FloatArray(sw)
            colSqBuf = FloatArray(sw)
        } else {
            colSumBuf.fill(0f, 0, sw)
            colSqBuf.fill(0f, 0, sw)
        }
    }

    private fun poolGapOnlyInto(buf: FloatArray, channels: Int, spatial: Int, dst: FloatArray, offset: Int): Int {
        val invSpatial = 1f / spatial.toFloat()
        for (c in 0 until channels) {
            val base = c * spatial
            var sum = 0f
            for (i in 0 until spatial) sum += buf[base + i]
            dst[offset + c] = sum * invSpatial
        }
        return offset + channels
    }

    private fun poolGapGmpInto(buf: FloatArray, channels: Int, spatial: Int, dst: FloatArray, offset: Int): Int {
        val invSpatial = 1f / spatial.toFloat()
        for (c in 0 until channels) {
            val base = c * spatial
            var sum = 0f
            var mx = Float.NEGATIVE_INFINITY
            for (i in 0 until spatial) {
                val v = buf[base + i]
                sum += v
                if (v > mx) mx = v
            }
            dst[offset + c] = sum * invSpatial
            dst[offset + channels + c] = mx
        }
        return offset + channels * 2
    }

    /**
     * Classify an RGBA_8888 video frame (row-major, width * height * 4 bytes).
     *
     * @param flipVertical Set true when passing raw OpenGL ES `glReadPixels` / PBO buffers (bottom-up rows)
     *                     to avoid extra buffer copies.
     */
    fun classifyRgba(rgba: ByteArray, width: Int, height: Int, flipVertical: Boolean = false): Prediction {
        if (width < 32 || height < 32 || width.toLong() * height.toLong() * 4L > rgba.size.toLong()) {
            return Prediction(1f, 0f, 0f, isTransition = true)
        }
        if (isTransitionFrameRgba(rgba, width, height)) {
            return Prediction(0f, 0f, 0f, isTransition = true)
        }
        val box = if (width < 64 || height < 64) {
            activeBoxOut[0] = 0
            activeBoxOut[1] = 0
            activeBoxOut[2] = width
            activeBoxOut[3] = height
            activeBoxOut
        } else {
            val sh = (height + 7) / 8
            val sw = (width + 7) / 8
            ensureActiveBoxScratch(sh, sw)
            detectActiveBoxRgbaInto(
                rgba, width, height, flipVertical,
                rowMeanBuf, rowStdBuf, colSumBuf, colSqBuf, activeBoxOut
            )
            activeBoxOut
        }
        val x0 = box[0]
        val y0 = box[1]
        val cw = box[2] - x0
        val ch = box[3] - y0
        preprocessRgbaToNormalizedChw(rgba, width, height, x0, y0, cw, ch, weights.inputSize, flipVertical, inputBuf)
        return inferNormalizedChw(inputBuf)
    }

    /**
     * Classify a pre-resized RGB_888 uint8 array (inputSize * inputSize * 3 bytes).
     * Used directly by golden numerical parity unit tests.
     */
    fun classifyResizedRgb(rgb: ByteArray): Prediction {
        val plane = weights.inputSize * weights.inputSize
        require(rgb.size == plane * 3) { "Expected ${plane * 3} RGB bytes, got ${rgb.size}" }
        for (i in 0 until plane) {
            val p = i * 3
            val r = (rgb[p].toInt() and 0xFF) * INV_255
            val g = (rgb[p + 1].toInt() and 0xFF) * INV_255
            val b = (rgb[p + 2].toInt() and 0xFF) * INV_255
            inputBuf[i] = (r - MEAN_R) * INV_STD_R
            inputBuf[plane + i] = (g - MEAN_G) * INV_STD_G
            inputBuf[2 * plane + i] = (b - MEAN_B) * INV_STD_B
        }
        return inferNormalizedChw(inputBuf)
    }

    /**
     * Run forward pass on ImageNet-normalized CHW float32 input.
     */
    fun inferNormalizedChw(inputChw: FloatArray): Prediction {
        val inputSize = weights.inputSize
        val expectedInputLen = 3 * inputSize * inputSize
        require(inputChw.size >= expectedInputLen) {
            "Expected >= $expectedInputLen input floats, got ${inputChw.size}"
        }
        var curH = inputSize
        var curW = inputSize
        var curC = 3
        var curBuf = inputChw
        var useA = true
        var resLen = 0
        var poolOff = 0

        for (op in weights.ops) {
            when (op) {
                is Op.ResStart -> {
                    resLen = curC * curH * curW
                    System.arraycopy(curBuf, 0, resBuf, 0, resLen)
                }
                is Op.ResAdd -> {
                    for (i in 0 until resLen) {
                        curBuf[i] += resBuf[i]
                    }
                }
                is Op.TapPool -> {
                    poolOff = poolGapGmpInto(curBuf, curC, curH * curW, pooledBuf, poolOff)
                }
                is Op.SE -> {
                    applySEInPlace(curBuf, curC, curH * curW, op)
                }
                is Op.Conv -> {
                    val outH = (curH + op.stride - 1) / op.stride
                    val outW = (curW + op.stride - 1) / op.stride
                    val outBuf = if (useA) bufA else bufB
                    if (op.k == 1 && op.groups == 1 && op.stride == 1) {
                        val plane = curH * curW
                        if (!AutoSrClsNative.conv1x1(curBuf, op.inC, op.outC, plane, op.weight, op.bias, op.act, outBuf)) {
                            conv1x1(curBuf, plane, op, outBuf)
                        }
                    } else if (op.groups == op.inC) {
                        if (!AutoSrClsNative.dwConv(curBuf, curH, curW, op.inC, op.k, op.stride, op.weight, op.bias, op.act, outBuf, outH, outW)) {
                            dwConv(curBuf, curH, curW, op, outBuf, outH, outW)
                        }
                    } else {
                        if (!AutoSrClsNative.stdConv(curBuf, curH, curW, op.inC, op.outC, op.k, op.stride, op.weight, op.bias, op.act, outBuf, outH, outW)) {
                            stdConv(curBuf, curH, curW, op, outBuf, outH, outW)
                        }
                    }
                    curBuf = outBuf
                    curC = op.outC
                    curH = outH
                    curW = outW
                    useA = !useA
                }
            }
        }

        // Exact pooling contract already verified in load() (no stale pooledBuf reuse possible).
        val remaining = pooledBuf.size - poolOff
        when (remaining) {
            curC -> poolGapOnlyInto(curBuf, curC, curH * curW, pooledBuf, poolOff)
            curC * 2 -> poolGapGmpInto(curBuf, curC, curH * curW, pooledBuf, poolOff)
            else -> error("BIL2 head pool dimension mismatch: remaining=$remaining curC=$curC")
        }

        var vec = pooledBuf
        val headLayers = weights.headLayers
        for (i in headLayers.indices) {
            val lyr = headLayers[i]
            val out = headBufs[i]
            val w = lyr.weight
            val b = lyr.bias
            val inF = lyr.inF
            val applyRelu = i < headLayers.lastIndex
            for (o in 0 until lyr.outF) {
                var sum = b[o]
                val rowOff = o * inF
                for (j in 0 until inF) sum += w[rowOff + j] * vec[j]
                out[o] = if (applyRelu && !(sum > 0f)) 0f else sum
            }
            vec = out
        }

        val m = max(vec[0], max(vec[1], vec[2]))
        val e0 = exp((vec[0] - m).toDouble()).toFloat()
        val e1 = exp((vec[1] - m).toDouble()).toFloat()
        val e2 = exp((vec[2] - m).toDouble()).toFloat()
        val inv = 1f / (e0 + e1 + e2)
        return Prediction(probLive = e0 * inv, probAnime = e1 * inv, probUi = e2 * inv, isTransition = false)
    }

    private fun applyAct(v: Float, act: Int): Float = when (act) {
        1 -> if (v > 0f) v else 0f
        2 -> when {
            v <= 0f -> 0f
            v >= 6f -> 6f
            else -> v
        }
        3 -> {
            val h = v + 3f
            when {
                h <= 0f -> 0f
                h >= 6f -> v
                else -> v * h * INV_6
            }
        }
        else -> v
    }

    private fun applySEInPlace(buf: FloatArray, channels: Int, spatial: Int, se: Op.SE) {
        val invSp = 1f / spatial.toFloat()
        val gap = seGapBuf
        for (c in 0 until channels) {
            val base = c * spatial
            var s = 0f
            for (i in 0 until spatial) s += buf[base + i]
            gap[c] = s * invSp
        }
        val mid = seMidBuf
        for (m in 0 until se.midC) {
            var acc = se.b1[m]
            val off = m * channels
            for (c in 0 until channels) acc += se.w1[off + c] * gap[c]
            mid[m] = if (acc > 0f) acc else 0f
        }
        for (c in 0 until channels) {
            var acc = se.b2[c]
            val off = c * se.midC
            for (m in 0 until se.midC) acc += se.w2[off + m] * mid[m]
            val h = acc + 3f
            val gate = when {
                h <= 0f -> 0f
                h >= 6f -> 1f
                else -> h * INV_6
            }
            val base = c * spatial
            for (i in 0 until spatial) buf[base + i] *= gate
        }
    }

    private fun conv1x1(src: FloatArray, plane: Int, op: Op.Conv, dst: FloatArray) {
        val inC = op.inC
        val outC = op.outC
        val w = op.weight
        val b = op.bias
        val act = op.act
        val inC4 = inC and -4
        val outC2 = outC and -2

        var oc = 0
        while (oc < outC2) {
            val out0 = oc * plane
            val out1 = out0 + plane
            val wb0 = oc * inC
            val wb1 = wb0 + inC
            val bias0 = b[oc]
            val bias1 = b[oc + 1]
            var p = 0
            while (p < plane) {
                dst[out0 + p] = bias0
                dst[out1 + p] = bias1
                p++
            }
            var ic = 0
            while (ic < inC4) {
                val a0 = w[wb0 + ic]; val a1 = w[wb0 + ic + 1]; val a2 = w[wb0 + ic + 2]; val a3 = w[wb0 + ic + 3]
                val c0 = w[wb1 + ic]; val c1 = w[wb1 + ic + 1]; val c2 = w[wb1 + ic + 2]; val c3 = w[wb1 + ic + 3]
                val b0 = ic * plane
                val b1 = b0 + plane
                val b2 = b1 + plane
                val b3 = b2 + plane
                p = 0
                while (p < plane) {
                    val s0 = src[b0 + p]
                    val s1 = src[b1 + p]
                    val s2 = src[b2 + p]
                    val s3 = src[b3 + p]
                    dst[out0 + p] += s0 * a0 + s1 * a1 + s2 * a2 + s3 * a3
                    dst[out1 + p] += s0 * c0 + s1 * c1 + s2 * c2 + s3 * c3
                    p++
                }
                ic += 4
            }
            while (ic < inC) {
                val a0 = w[wb0 + ic]
                val c0 = w[wb1 + ic]
                val inBase = ic * plane
                p = 0
                while (p < plane) {
                    val s = src[inBase + p]
                    dst[out0 + p] += s * a0
                    dst[out1 + p] += s * c0
                    p++
                }
                ic++
            }
            applyActSlice(dst, out0, plane * 2, act)
            oc += 2
        }

        while (oc < outC) {
            val outBase = oc * plane
            val wBase = oc * inC
            val biasVal = b[oc]
            var p = 0
            while (p < plane) {
                dst[outBase + p] = biasVal
                p++
            }
            var ic = 0
            while (ic < inC4) {
                val w0 = w[wBase + ic]
                val w1 = w[wBase + ic + 1]
                val w2 = w[wBase + ic + 2]
                val w3 = w[wBase + ic + 3]
                val b0 = ic * plane
                val b1 = b0 + plane
                val b2 = b1 + plane
                val b3 = b2 + plane
                p = 0
                while (p < plane) {
                    dst[outBase + p] += src[b0 + p] * w0 + src[b1 + p] * w1 + src[b2 + p] * w2 + src[b3 + p] * w3
                    p++
                }
                ic += 4
            }
            while (ic < inC) {
                val wt = w[wBase + ic]
                val inBase = ic * plane
                p = 0
                while (p < plane) {
                    dst[outBase + p] += src[inBase + p] * wt
                    p++
                }
                ic++
            }
            applyActSlice(dst, outBase, plane, act)
            oc++
        }
    }

    private fun applyActSlice(dst: FloatArray, start: Int, len: Int, act: Int) {
        val end = start + len
        when (act) {
            1 -> {
                var p = start
                while (p < end) {
                    val v = dst[p]
                    dst[p] = if (v > 0f) v else 0f
                    p++
                }
            }
            2 -> {
                var p = start
                while (p < end) {
                    val v = dst[p]
                    dst[p] = if (v <= 0f) 0f else if (v >= 6f) 6f else v
                    p++
                }
            }
            3 -> {
                var p = start
                while (p < end) {
                    val v = dst[p]
                    val h = v + 3f
                    dst[p] = if (h <= 0f) 0f else if (h >= 6f) v else v * h * INV_6
                    p++
                }
            }
        }
    }

    private fun dwConv(src: FloatArray, inH: Int, inW: Int, op: Op.Conv, dst: FloatArray, outH: Int, outW: Int) {
        val channels = op.inC
        val k = op.k
        val stride = op.stride
        val w = op.weight
        val b = op.bias
        val act = op.act
        val inPlane = inH * inW
        val outPlane = outH * outW

        if (k == 3 && outH >= 3 && outW >= 3 && inH >= outH && inW >= outW) {
            val yEnd = if ((outH - 1) * stride + 1 < inH) outH else outH - 1
            val xEnd = if ((outW - 1) * stride + 1 < inW) outW else outW - 1
            for (c in 0 until channels) {
                val inBase = c * inPlane
                val outBase = c * outPlane
                val wb = c * 9
                val k0 = w[wb]; val k1 = w[wb + 1]; val k2 = w[wb + 2]
                val k3 = w[wb + 3]; val k4 = w[wb + 4]; val k5 = w[wb + 5]
                val k6 = w[wb + 6]; val k7 = w[wb + 7]; val k8 = w[wb + 8]
                val biasVal = b[c]

                var oy = 1
                while (oy < yEnd) {
                    val iy = oy * stride
                    val r0 = inBase + (iy - 1) * inW
                    val r1 = r0 + inW
                    val r2 = r1 + inW
                    val outRow = outBase + oy * outW
                    var ox = 1
                    var ix = stride
                    while (ox < xEnd) {
                        val acc = biasVal +
                            src[r0 + ix - 1] * k0 + src[r0 + ix] * k1 + src[r0 + ix + 1] * k2 +
                            src[r1 + ix - 1] * k3 + src[r1 + ix] * k4 + src[r1 + ix + 1] * k5 +
                            src[r2 + ix - 1] * k6 + src[r2 + ix] * k7 + src[r2 + ix + 1] * k8
                        dst[outRow + ox] = applyAct(acc, act)
                        ox++
                        ix += stride
                    }
                    oy++
                }
                for (by in 0 until outH) {
                    val isInnerY = by in 1 until yEnd
                    val iyBase = by * stride - 1
                    val outRow = outBase + by * outW
                    for (bx in 0 until outW) {
                        if (isInnerY && bx in 1 until xEnd) continue
                        val ixBase = bx * stride - 1
                        var acc = biasVal
                        for (ky in 0 until 3) {
                            val iy = iyBase + ky
                            if (iy < 0 || iy >= inH) continue
                            val inRow = inBase + iy * inW
                            val wRow = wb + ky * 3
                            for (kx in 0 until 3) {
                                val ix = ixBase + kx
                                if (ix < 0 || ix >= inW) continue
                                acc += src[inRow + ix] * w[wRow + kx]
                            }
                        }
                        dst[outRow + bx] = applyAct(acc, act)
                    }
                }
            }
            return
        }

        if (k == 5 && outH >= 5 && outW >= 5 && inH >= outH && inW >= outW) {
            val yStart = if (stride == 1) 2 else 1
            val xStart = if (stride == 1) 2 else 1
            val yEnd = if ((outH - 1) * stride + 2 < inH) outH else outH - (if (stride == 1) 2 else 1)
            val xEnd = if ((outW - 1) * stride + 2 < inW) outW else outW - (if (stride == 1) 2 else 1)
            for (c in 0 until channels) {
                val inBase = c * inPlane
                val outBase = c * outPlane
                val wb = c * 25
                val biasVal = b[c]

                var oy = yStart
                while (oy < yEnd) {
                    val iy = oy * stride
                    val r0 = inBase + (iy - 2) * inW
                    val r1 = r0 + inW
                    val r2 = r1 + inW
                    val r3 = r2 + inW
                    val r4 = r3 + inW
                    val outRow = outBase + oy * outW
                    var ox = xStart
                    var ix = xStart * stride
                    while (ox < xEnd) {
                        val acc = biasVal +
                            src[r0 + ix - 2] * w[wb] + src[r0 + ix - 1] * w[wb + 1] + src[r0 + ix] * w[wb + 2] + src[r0 + ix + 1] * w[wb + 3] + src[r0 + ix + 2] * w[wb + 4] +
                            src[r1 + ix - 2] * w[wb + 5] + src[r1 + ix - 1] * w[wb + 6] + src[r1 + ix] * w[wb + 7] + src[r1 + ix + 1] * w[wb + 8] + src[r1 + ix + 2] * w[wb + 9] +
                            src[r2 + ix - 2] * w[wb + 10] + src[r2 + ix - 1] * w[wb + 11] + src[r2 + ix] * w[wb + 12] + src[r2 + ix + 1] * w[wb + 13] + src[r2 + ix + 2] * w[wb + 14] +
                            src[r3 + ix - 2] * w[wb + 15] + src[r3 + ix - 1] * w[wb + 16] + src[r3 + ix] * w[wb + 17] + src[r3 + ix + 1] * w[wb + 18] + src[r3 + ix + 2] * w[wb + 19] +
                            src[r4 + ix - 2] * w[wb + 20] + src[r4 + ix - 1] * w[wb + 21] + src[r4 + ix] * w[wb + 22] + src[r4 + ix + 1] * w[wb + 23] + src[r4 + ix + 2] * w[wb + 24]
                        dst[outRow + ox] = applyAct(acc, act)
                        ox++
                        ix += stride
                    }
                    oy++
                }
                for (by in 0 until outH) {
                    val isInnerY = by in yStart until yEnd
                    val iyBase = by * stride - 2
                    val outRow = outBase + by * outW
                    for (bx in 0 until outW) {
                        if (isInnerY && bx in xStart until xEnd) continue
                        val ixBase = bx * stride - 2
                        var acc = biasVal
                        for (ky in 0 until 5) {
                            val iy = iyBase + ky
                            if (iy < 0 || iy >= inH) continue
                            val inRow = inBase + iy * inW
                            val wRow = wb + ky * 5
                            for (kx in 0 until 5) {
                                val ix = ixBase + kx
                                if (ix < 0 || ix >= inW) continue
                                acc += src[inRow + ix] * w[wRow + kx]
                            }
                        }
                        dst[outRow + bx] = applyAct(acc, act)
                    }
                }
            }
            return
        }

        val pad = k / 2
        val kk = k * k
        for (c in 0 until channels) {
            val inBase = c * inPlane
            val outBase = c * outPlane
            val wBase = c * kk
            val biasVal = b[c]
            for (oy in 0 until outH) {
                val iyBase = oy * stride - pad
                val outRow = outBase + oy * outW
                for (ox in 0 until outW) {
                    val ixBase = ox * stride - pad
                    var acc = biasVal
                    for (ky in 0 until k) {
                        val iy = iyBase + ky
                        if (iy < 0 || iy >= inH) continue
                        val inRow = inBase + iy * inW
                        val wRow = wBase + ky * k
                        for (kx in 0 until k) {
                            val ix = ixBase + kx
                            if (ix < 0 || ix >= inW) continue
                            acc += src[inRow + ix] * w[wRow + kx]
                        }
                    }
                    dst[outRow + ox] = applyAct(acc, act)
                }
            }
        }
    }

    private fun stdConv(src: FloatArray, inH: Int, inW: Int, op: Op.Conv, dst: FloatArray, outH: Int, outW: Int) {
        val inC = op.inC
        val outC = op.outC
        val k = op.k
        val pad = k / 2
        val kk = k * k
        val stride = op.stride
        val w = op.weight
        val b = op.bias
        val act = op.act
        val inPlane = inH * inW
        val outPlane = outH * outW

        for (oc in 0 until outC) {
            val outBase = oc * outPlane
            val wOcBase = oc * inC * kk
            val biasVal = b[oc]
            for (oy in 0 until outH) {
                val iyBase = oy * stride - pad
                val outRow = outBase + oy * outW
                for (ox in 0 until outW) {
                    val ixBase = ox * stride - pad
                    var acc = biasVal
                    for (ic in 0 until inC) {
                        val inBase = ic * inPlane
                        val wBase = wOcBase + ic * kk
                        for (ky in 0 until k) {
                            val iy = iyBase + ky
                            if (iy < 0 || iy >= inH) continue
                            val inRow = inBase + iy * inW
                            val wRow = wBase + ky * k
                            for (kx in 0 until k) {
                                val ix = ixBase + kx
                                if (ix < 0 || ix >= inW) continue
                                acc += src[inRow + ix] * w[wRow + kx]
                            }
                        }
                    }
                    dst[outRow + ox] = applyAct(acc, act)
                }
            }
        }
    }

    internal class WeightsSizeMismatchException(message: String) : IllegalArgumentException(message)
    internal class WeightsHashMismatchException(message: String) : IllegalArgumentException(message)
    internal class WeightsUnsupportedFormatException(message: String) : IllegalArgumentException(message)

    companion object {
        const val WEIGHTS_FILE_NAME = "auto_cls_weights.bin"
        const val EXPECTED_WEIGHT_FILE_SIZE = 985_733L
        internal const val EXPECTED_BUNDLED_SHA256 =
            "d5c1c62993f49834858c5bde0d2c7df5f7e41a6eb964095d70d77c8331917df8"
        internal const val MAX_WEIGHT_FILE_BYTES = 4 * 1024 * 1024
        private const val MAX_INPUT_SIZE = 512
        private const val MAX_OPS = 256
        private const val MAX_HEAD_LAYERS = 8
        private const val MAX_CHANNELS = 2048
        private const val MAX_KERNEL = 15
        private const val MAX_STRIDE = 16
        private const val MAX_LAYER_WEIGHTS = 4 * 1024 * 1024
        private const val MAX_TENSOR_ELEMENTS = 16 * 1024 * 1024
        private const val MAX_HEAD_FEATURES = 16384
        private const val NUM_CLASSES = 3
        private const val READ_CHUNK_BYTES = 16 * 1024

        private class CachedWeights(val cacheKey: String, val weights: ModelWeights)

        private val fileCacheLock = Any()
        private var fileWeightsCache: SoftReference<CachedWeights>? = null

        internal fun clearWeightsCacheForTest() {
            synchronized(fileCacheLock) {
                fileWeightsCache = null
            }
        }

        /**
         * Reads [weightsFile] with strict bounded size enforcement (`<= MAX_WEIGHT_FILE_BYTES` and
         * exact [expectedSize]) and constant-time SHA-256 verification ([MessageDigest.isEqual]).
         *
         * Parsed immutable [ModelWeights] are cached process-wide behind a [SoftReference] keyed
         * by canonical file path, size, last-modified timestamp, and expected digest; each returned
         * [AutoSrSceneClassifier] owns strictly instance-private scratch buffers.
         */
        fun loadFromFile(
            weightsFile: File,
            expectedSize: Long,
            expectedSha256Hex: String
        ): AutoSrSceneClassifier {
            if (expectedSize !in 20L..MAX_WEIGHT_FILE_BYTES.toLong()) {
                throw WeightsSizeMismatchException("Invalid BIL2 expected size: $expectedSize")
            }
            val canonical = weightsFile.canonicalFile
            if (!canonical.isFile || canonical.length() != expectedSize) {
                throw WeightsSizeMismatchException("Unexpected BIL2 file size: ${canonical.length()}")
            }
            val expectedNormalized = expectedSha256Hex.lowercase(Locale.ROOT)
            val cacheKey = "${canonical.path}:$expectedSize:${canonical.lastModified()}:$expectedNormalized"
            synchronized(fileCacheLock) {
                val cached = fileWeightsCache?.get()
                if (cached != null && cached.cacheKey == cacheKey) {
                    return AutoSrSceneClassifier(cached.weights)
                }
            }

            val targetSize = expectedSize.toInt()
            val bytes = ByteArray(targetSize)
            val digest = MessageDigest.getInstance("SHA-256")
            val chunk = ByteArray(READ_CHUNK_BYTES)
            var total = 0
            canonical.inputStream().buffered().use { input ->
                while (true) {
                    val read = input.read(chunk)
                    if (read < 0) break
                    if (read == 0) continue
                    if (total + read > targetSize) {
                        throw WeightsSizeMismatchException("BIL2 stream exceeded expectedSize: $expectedSize")
                    }
                    System.arraycopy(chunk, 0, bytes, total, read)
                    digest.update(chunk, 0, read)
                    total += read
                }
            }
            if (total != targetSize) {
                throw WeightsSizeMismatchException("Incomplete BIL2 stream: $total != $targetSize")
            }
            val actualHex = digestToHex(digest.digest())
            if (!MessageDigest.isEqual(
                    actualHex.toByteArray(Charsets.US_ASCII),
                    expectedNormalized.toByteArray(Charsets.US_ASCII)
                )
            ) {
                throw WeightsHashMismatchException("BIL2 SHA-256 mismatch")
            }

            val weights = parseWeights(bytes, expectedSha256Hex = null)
            synchronized(fileCacheLock) {
                fileWeightsCache = SoftReference(CachedWeights(cacheKey, weights))
            }
            return AutoSrSceneClassifier(weights)
        }

        private const val INV_255 = 1f / 255f
        private const val INV_6 = 1f / 6f
        private const val MEAN_R = 0.485f
        private const val MEAN_G = 0.456f
        private const val MEAN_B = 0.406f
        private const val INV_STD_R = 1f / 0.229f
        private const val INV_STD_G = 1f / 0.224f
        private const val INV_STD_B = 1f / 0.225f

        fun load(bytes: ByteArray, expectedSha256Hex: String? = null): AutoSrSceneClassifier =
            AutoSrSceneClassifier(parseWeights(bytes, expectedSha256Hex))

        internal fun sha256Hex(bytes: ByteArray): String =
            digestToHex(MessageDigest.getInstance("SHA-256").digest(bytes))

        private fun digestToHex(digest: ByteArray): String {
            val chars = CharArray(digest.size * 2)
            val hex = "0123456789abcdef"
            for (i in digest.indices) {
                val v = digest[i].toInt() and 0xFF
                chars[i * 2] = hex[v ushr 4]
                chars[i * 2 + 1] = hex[v and 0x0F]
            }
            return String(chars)
        }

        private fun checkedMul(a: Int, b: Int, limit: Int, label: String): Int {
            require(a > 0 && b > 0 && a <= limit / b) { "BIL2 $label overflow/out-of-bounds: $a * $b" }
            return a * b
        }

        private fun checkedAdd(a: Int, b: Int, limit: Int, label: String): Int {
            require(a >= 0 && b >= 0 && a <= limit - b) { "BIL2 $label overflow/out-of-bounds: $a + $b" }
            return a + b
        }

        private fun requireRemaining(bb: ByteBuffer, needed: Long, label: String) {
            require(needed >= 0L && bb.remaining().toLong() >= needed) {
                "BIL2 truncated at $label: need=$needed remaining=${bb.remaining()}"
            }
        }

        private fun parseWeights(bytes: ByteArray, expectedSha256Hex: String?): ModelWeights {
            if (bytes.size !in 20..MAX_WEIGHT_FILE_BYTES) {
                throw WeightsSizeMismatchException("Invalid BIL2 byte length: ${bytes.size}")
            }
            if (expectedSha256Hex != null) {
                val actual = sha256Hex(bytes)
                val expectedNormalized = expectedSha256Hex.lowercase(Locale.ROOT)
                if (!MessageDigest.isEqual(
                        actual.toByteArray(Charsets.US_ASCII),
                        expectedNormalized.toByteArray(Charsets.US_ASCII)
                    )
                ) {
                    throw WeightsHashMismatchException("BIL2 SHA-256 mismatch")
                }
            }

            val bb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            requireRemaining(bb, 20L, "header")
            val magic = ByteArray(4).also { bb.get(it) }
            if (!magic.contentEquals(byteArrayOf('B'.code.toByte(), 'I'.code.toByte(), 'L'.code.toByte(), '2'.code.toByte()))) {
                throw WeightsUnsupportedFormatException("Invalid BIL2 weight magic")
            }
            val ver = bb.short.toInt() and 0xFFFF
            if (ver != 1 && ver != 2) {
                throw WeightsUnsupportedFormatException("Unsupported BIL2 version: $ver")
            }
            val inputSize = bb.short.toInt() and 0xFFFF
            val nOps = bb.short.toInt() and 0xFFFF
            val nHead = bb.short.toInt() and 0xFFFF
            val enterThr = bb.float
            val exitThr = bb.float

            require(inputSize in 32..MAX_INPUT_SIZE) { "Invalid BIL2 inputSize: $inputSize" }
            require(nOps in 1..MAX_OPS) { "Invalid BIL2 nOps: $nOps" }
            require(nHead in 1..MAX_HEAD_LAYERS) { "Invalid BIL2 nHead: $nHead" }
            require(enterThr.isFinite() && exitThr.isFinite() && exitThr > 0f && exitThr < enterThr && enterThr < 1f) {
                "Invalid BIL2 hysteresis thresholds: enter=$enterThr exit=$exitThr"
            }

            fun readScaledWeights(rows: Int, cols: Int, label: String): Pair<FloatArray, FloatArray> {
                require(rows > 0 && cols > 0) { "Invalid BIL2 weight dims at $label: ${rows}x$cols" }
                val total = checkedMul(rows, cols, MAX_LAYER_WEIGHTS, label)
                val qbits = if (ver >= 2) {
                    requireRemaining(bb, 1L, "$label.qbits")
                    bb.get().toInt() and 0xFF
                } else {
                    8
                }
                require(qbits == 8 || qbits == 4) { "Unsupported BIL2 qbits at $label: $qbits" }
                val payloadBytes = if (qbits == 8) total.toLong() else (total.toLong() + 1L) / 2L
                requireRemaining(bb, rows.toLong() * 8L + payloadBytes, "$label.data")

                val scales = FloatArray(rows) {
                    bb.float.also { require(it.isFinite()) { "Non-finite BIL2 scale at $label" } }
                }
                val bias = FloatArray(rows) {
                    bb.float.also { require(it.isFinite()) { "Non-finite BIL2 bias at $label" } }
                }
                val w = FloatArray(total)
                if (qbits == 8) {
                    for (r in 0 until rows) {
                        val s = scales[r]
                        val base = r * cols
                        for (c in 0 until cols) w[base + c] = bb.get().toFloat() * s
                    }
                } else {
                    val packedLen = payloadBytes.toInt()
                    val packed = ByteArray(packedLen).also { bb.get(it) }
                    var idx = 0
                    for (r in 0 until rows) {
                        val s = scales[r]
                        val base = r * cols
                        for (c in 0 until cols) {
                            val bVal = packed[idx ushr 1].toInt()
                            val nibble = if ((idx and 1) == 0) (bVal shl 28) shr 28 else (bVal shl 24) shr 28
                            w[base + c] = nibble.toFloat() * s
                            idx++
                        }
                    }
                }
                return w to bias
            }

            var curC = 3
            var curH = inputSize
            var curW = inputSize
            var resC = 0
            var resH = 0
            var resW = 0
            var hasRes = false
            var poolDim = 0
            var maxActElements = checkedMul(3, checkedMul(inputSize, inputSize, MAX_TENSOR_ELEMENTS, "input"), MAX_TENSOR_ELEMENTS, "input")
            var maxResElements = 0
            var maxSeChannels = 0
            var maxSeMid = 0

            val ops = ArrayList<Op>(nOps)
            for (opIdx in 0 until nOps) {
                requireRemaining(bb, 1L, "op[$opIdx].type")
                when (val opType = bb.get().toInt() and 0xFF) {
                    1 -> {
                        requireRemaining(bb, 9L, "op[$opIdx].conv")
                        val inC = bb.short.toInt() and 0xFFFF
                        val outC = bb.short.toInt() and 0xFFFF
                        val k = bb.get().toInt() and 0xFF
                        val stride = bb.get().toInt() and 0xFF
                        val groups = bb.short.toInt() and 0xFFFF
                        val act = bb.get().toInt() and 0xFF

                        require(inC == curC && inC in 1..MAX_CHANNELS) { "BIL2 conv[$opIdx] inC mismatch: $inC vs $curC" }
                        require(outC in 1..MAX_CHANNELS) { "BIL2 conv[$opIdx] invalid outC: $outC" }
                        require(k in 1..MAX_KERNEL && (k and 1) == 1) { "BIL2 conv[$opIdx] invalid kernel: $k" }
                        require(stride in 1..MAX_STRIDE) { "BIL2 conv[$opIdx] invalid stride: $stride" }
                        require(groups > 0 && inC % groups == 0 && (groups == 1 || groups == inC)) {
                            "BIL2 conv[$opIdx] unsupported groups=$groups for inC=$inC"
                        }
                        require(act in 0..3) { "BIL2 conv[$opIdx] invalid act: $act" }

                        val cols = checkedMul(inC / groups, checkedMul(k, k, MAX_LAYER_WEIGHTS, "k*k"), MAX_LAYER_WEIGHTS, "conv[$opIdx].cols")
                        val (w, b) = readScaledWeights(outC, cols, "conv[$opIdx]")
                        ops.add(Op.Conv(inC, outC, k, stride, groups, act, w, b))

                        curH = (curH + stride - 1) / stride
                        curW = (curW + stride - 1) / stride
                        curC = outC
                        val elems = checkedMul(curC, checkedMul(curH, curW, MAX_TENSOR_ELEMENTS, "plane"), MAX_TENSOR_ELEMENTS, "act[$opIdx]")
                        if (elems > maxActElements) maxActElements = elems
                    }
                    2 -> {
                        require(!hasRes) { "BIL2 nested ResStart at op[$opIdx]" }
                        hasRes = true
                        resC = curC
                        resH = curH
                        resW = curW
                        val elems = checkedMul(resC, checkedMul(resH, resW, MAX_TENSOR_ELEMENTS, "resPlane"), MAX_TENSOR_ELEMENTS, "res[$opIdx]")
                        if (elems > maxResElements) maxResElements = elems
                        ops.add(Op.ResStart)
                    }
                    3 -> {
                        require(hasRes && curC == resC && curH == resH && curW == resW) {
                            "BIL2 unmatched ResAdd at op[$opIdx]"
                        }
                        hasRes = false
                        ops.add(Op.ResAdd)
                    }
                    4 -> {
                        requireRemaining(bb, 4L, "op[$opIdx].se")
                        val inC = bb.short.toInt() and 0xFFFF
                        val midC = bb.short.toInt() and 0xFFFF
                        require(inC == curC && inC in 1..MAX_CHANNELS) { "BIL2 se[$opIdx] inC mismatch: $inC vs $curC" }
                        require(midC in 1..MAX_CHANNELS) { "BIL2 se[$opIdx] invalid midC: $midC" }
                        val (w1, b1) = readScaledWeights(midC, inC, "se[$opIdx].fc1")
                        val (w2, b2) = readScaledWeights(inC, midC, "se[$opIdx].fc2")
                        if (inC > maxSeChannels) maxSeChannels = inC
                        if (midC > maxSeMid) maxSeMid = midC
                        ops.add(Op.SE(inC, midC, w1, b1, w2, b2))
                    }
                    5 -> {
                        poolDim = checkedAdd(poolDim, checkedMul(curC, 2, MAX_HEAD_FEATURES, "tap"), MAX_HEAD_FEATURES, "poolDim")
                        ops.add(Op.TapPool)
                    }
                    else -> error("Unknown BIL2 op code: $opType")
                }
            }
            require(!hasRes) { "BIL2 dangling ResStart without ResAdd" }

            var expectedInF = -1
            val headLayers = List(nHead) { headIdx ->
                requireRemaining(bb, 4L, "head[$headIdx]")
                val inF = bb.short.toInt() and 0xFFFF
                val outF = bb.short.toInt() and 0xFFFF
                require(inF in 1..MAX_HEAD_FEATURES && outF in 1..MAX_HEAD_FEATURES) {
                    "BIL2 head[$headIdx] invalid dims: ${inF}x$outF"
                }
                if (headIdx == 0) {
                    val gapOnly = checkedAdd(poolDim, curC, MAX_HEAD_FEATURES, "head.gap")
                    val gapGmp = checkedAdd(poolDim, checkedMul(curC, 2, MAX_HEAD_FEATURES, "head.gmp"), MAX_HEAD_FEATURES, "head.gapGmp")
                    require(inF == gapOnly || inF == gapGmp) {
                        "BIL2 head[0] inF=$inF does not match poolDim=$poolDim curC=$curC"
                    }
                } else {
                    require(inF == expectedInF) {
                        "BIL2 head[$headIdx] inF=$inF does not match previous outF=$expectedInF"
                    }
                }
                val (w, b) = readScaledWeights(outF, inF, "head[$headIdx]")
                expectedInF = outF
                LinearLayer(inF, outF, w, b)
            }
            require(headLayers.last().outF == NUM_CLASSES) {
                "BIL2 final head outF must be $NUM_CLASSES, got ${headLayers.last().outF}"
            }
            require(!bb.hasRemaining()) { "BIL2 has ${bb.remaining()} trailing bytes" }

            return ModelWeights(
                inputSize = inputSize,
                enterAnimeThreshold = enterThr,
                exitAnimeThreshold = exitThr,
                ops = ops,
                headLayers = headLayers,
                maxActElements = maxActElements,
                maxResElements = maxResElements,
                maxSeChannels = maxSeChannels,
                maxSeMid = maxSeMid,
            )
        }

        fun isTransitionFrameRgba(rgba: ByteArray, width: Int, height: Int): Boolean {
            val stepY = max(1, height / 24)
            val stepX = max(1, width / 24)
            var sum = 0.0
            var sumSq = 0.0
            var count = 0
            var y = 0
            while (y < height) {
                var x = 0
                val rowOff = y * width * 4
                while (x < width) {
                    val idx = rowOff + x * 4
                    val r = rgba[idx].toInt() and 0xFF
                    val g = rgba[idx + 1].toInt() and 0xFF
                    val b = rgba[idx + 2].toInt() and 0xFF
                    val luma = 0.299 * r + 0.587 * g + 0.114 * b
                    sum += luma
                    sumSq += luma * luma
                    count++
                    x += stepX
                }
                y += stepY
            }
            if (count == 0) return true
            val mean = sum / count
            val std = sqrt(max(0.0, sumSq / count - mean * mean))
            return std < 10.0 || (mean < 12.0 && std < 18.0) || (mean > 243.0 && std < 18.0)
        }

        fun detectActiveBoxRgba(rgba: ByteArray, width: Int, height: Int, flipVertical: Boolean = false): IntArray {
            if (width < 64 || height < 64) return intArrayOf(0, 0, width, height)
            val sh = (height + 7) / 8
            val sw = (width + 7) / 8
            val out = IntArray(4)
            detectActiveBoxRgbaInto(
                rgba, width, height, flipVertical,
                FloatArray(sh), FloatArray(sh), FloatArray(sw), FloatArray(sw), out
            )
            return out
        }

        private fun detectActiveBoxRgbaInto(
            rgba: ByteArray,
            width: Int,
            height: Int,
            flipVertical: Boolean,
            rowMean: FloatArray,
            rowStd: FloatArray,
            colSum: FloatArray,
            colSq: FloatArray,
            out: IntArray,
        ) {
            val sh = (height + 7) / 8
            val sw = (width + 7) / 8

            for (sy in 0 until sh) {
                val logicalY = sy * 8
                val srcY = if (flipVertical) height - 1 - logicalY else logicalY
                val rowOff = srcY * width * 4
                var rSum = 0f
                var rSq = 0f
                for (sx in 0 until sw) {
                    val idx = rowOff + sx * 8 * 4
                    val r = rgba[idx].toInt() and 0xFF
                    val g = rgba[idx + 1].toInt() and 0xFF
                    val b = rgba[idx + 2].toInt() and 0xFF
                    val luma = 0.299f * r + 0.587f * g + 0.114f * b
                    rSum += luma
                    rSq += luma * luma
                    colSum[sx] += luma
                    colSq[sx] += luma * luma
                }
                val m = rSum / sw
                rowMean[sy] = m
                rowStd[sy] = sqrt(max(0f, rSq / sw - m * m))
            }

            var rFirst = -1
            var rLast = -1
            var validR = 0
            for (sy in 0 until sh) {
                if (rowMean[sy] > 12f || rowStd[sy] > 6f) {
                    if (rFirst == -1) rFirst = sy
                    rLast = sy
                    validR++
                }
            }
            var cFirst = -1
            var cLast = -1
            var validC = 0
            for (sx in 0 until sw) {
                val m = colSum[sx] / sh
                val s = sqrt(max(0f, colSq[sx] / sh - m * m))
                if (m > 12f || s > 6f) {
                    if (cFirst == -1) cFirst = sx
                    cLast = sx
                    validC++
                }
            }
            if (validR < sh * 0.35f || validC < sw * 0.35f) {
                out[0] = 0; out[1] = 0; out[2] = width; out[3] = height
                return
            }
            val y0 = rFirst * 8
            val y1 = min(height, (rLast + 1) * 8)
            val x0 = cFirst * 8
            val x1 = min(width, (cLast + 1) * 8)
            if (y1 - y0 < 64 || x1 - x0 < 64) {
                out[0] = 0; out[1] = 0; out[2] = width; out[3] = height
                return
            }
            out[0] = x0; out[1] = y0; out[2] = x1; out[3] = y1
        }

        private fun preprocessRgbaToNormalizedChw(
            rgba: ByteArray, strideW: Int, totalH: Int,
            x0: Int, y0: Int, cw: Int, ch: Int,
            dstSize: Int, flipVertical: Boolean, outChw: FloatArray,
        ) {
            val plane = dstSize * dstSize
            val scaleX = cw.toFloat() / dstSize.toFloat()
            val scaleY = ch.toFloat() / dstSize.toFloat()

            for (dy in 0 until dstSize) {
                val fy = (dy + 0.5f) * scaleY - 0.5f
                val sy0 = max(0, min(ch - 1, floor(fy.toDouble()).toInt()))
                val sy1 = min(ch - 1, sy0 + 1)
                val wy = (fy - sy0).coerceIn(0f, 1f)
                val wy0 = 1f - wy
                val ly0 = y0 + sy0
                val ly1 = y0 + sy1
                val row0 = (if (flipVertical) totalH - 1 - ly0 else ly0) * strideW * 4
                val row1 = (if (flipVertical) totalH - 1 - ly1 else ly1) * strideW * 4
                val outRow = dy * dstSize

                for (dx in 0 until dstSize) {
                    val fx = (dx + 0.5f) * scaleX - 0.5f
                    val sx0 = max(0, min(cw - 1, floor(fx.toDouble()).toInt()))
                    val sx1 = min(cw - 1, sx0 + 1)
                    val wx = (fx - sx0).coerceIn(0f, 1f)
                    val wx0 = 1f - wx

                    val w00 = wy0 * wx0
                    val w01 = wy0 * wx
                    val w10 = wy * wx0
                    val w11 = wy * wx

                    val p00 = row0 + (x0 + sx0) * 4
                    val p01 = row0 + (x0 + sx1) * 4
                    val p10 = row1 + (x0 + sx0) * 4
                    val p11 = row1 + (x0 + sx1) * 4

                    val r = ((rgba[p00].toInt() and 0xFF) * w00 + (rgba[p01].toInt() and 0xFF) * w01 +
                        (rgba[p10].toInt() and 0xFF) * w10 + (rgba[p11].toInt() and 0xFF) * w11) * INV_255
                    val g = ((rgba[p00 + 1].toInt() and 0xFF) * w00 + (rgba[p01 + 1].toInt() and 0xFF) * w01 +
                        (rgba[p10 + 1].toInt() and 0xFF) * w10 + (rgba[p11 + 1].toInt() and 0xFF) * w11) * INV_255
                    val b = ((rgba[p00 + 2].toInt() and 0xFF) * w00 + (rgba[p01 + 2].toInt() and 0xFF) * w01 +
                        (rgba[p10 + 2].toInt() and 0xFF) * w10 + (rgba[p11 + 2].toInt() and 0xFF) * w11) * INV_255

                    val idx = outRow + dx
                    outChw[idx] = (r - MEAN_R) * INV_STD_R
                    outChw[plane + idx] = (g - MEAN_G) * INV_STD_G
                    outChw[2 * plane + idx] = (b - MEAN_B) * INV_STD_B
                }
            }
        }
    }
}

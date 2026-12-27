// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.visual

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Ultra-lightweight Auto SR Scene Classifier (Anime vs Live/General) using compact 'BIL2' INT8 weights.
 *
 * - Zero external ML libraries / zero .so dependencies.
 * - Supports BN-folded MobileNetV2 & MobileNetV3-Small truncated backbones (Conv, DWConv k=3/5,
 *   Pointwise Conv, ReLU/ReLU6/HardSwish, Residual Add, Squeeze-and-Excitation, GAP+GMP, Linear).
 * - Intended to run on a background worker thread at 2-3 Hz via async double-buffered PBO readback.
 */
internal class AutoSrSceneClassifier private constructor(
    val inputSize: Int,
    val enterAnimeThreshold: Float,
    val exitAnimeThreshold: Float,
    private val ops: List<Op>,
    private val headLayers: List<LinearLayer>,
) {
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

    private val inputBuf = FloatArray(3 * inputSize * inputSize)
    private var bufA = FloatArray(64 * 64 * 32)
    private var bufB = FloatArray(64 * 64 * 32)
    private var resBuf = FloatArray(64 * 64 * 32)
    private val pooledBuf = FloatArray(headLayers.first().inF)
    private val headBufs = Array(headLayers.size) { FloatArray(headLayers[it].outF) }

    private fun ensureCap(buf: FloatArray, needed: Int): FloatArray =
        if (buf.size >= needed) buf else FloatArray(needed)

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
        if (width < 32 || height < 32 || rgba.size < width * height * 4) {
            return Prediction(1f, 0f, 0f, isTransition = true)
        }
        if (isTransitionFrameRgba(rgba, width, height)) {
            return Prediction(0f, 0f, 0f, isTransition = true)
        }
        val box = detectActiveBoxRgba(rgba, width, height, flipVertical)
        val x0 = box[0]
        val y0 = box[1]
        val cw = box[2] - x0
        val ch = box[3] - y0
        preprocessRgbaToNormalizedChw(rgba, width, height, x0, y0, cw, ch, inputSize, flipVertical, inputBuf)
        return inferNormalizedChw(inputBuf)
    }

    /**
     * Classify a pre-resized RGB_888 uint8 array (inputSize * inputSize * 3 bytes).
     * Used directly by golden numerical parity unit tests.
     */
    fun classifyResizedRgb(rgb: ByteArray): Prediction {
        val plane = inputSize * inputSize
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
        var curH = inputSize
        var curW = inputSize
        var curC = 3
        var curBuf = inputChw
        var useA = true
        var resLen = 0
        var poolOff = 0

        for (op in ops) {
            when (op) {
                is Op.ResStart -> {
                    resLen = curC * curH * curW
                    resBuf = ensureCap(resBuf, resLen)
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
                    val needed = op.outC * outH * outW
                    val outBuf = if (useA) {
                        bufA = ensureCap(bufA, needed)
                        bufA
                    } else {
                        bufB = ensureCap(bufB, needed)
                        bufB
                    }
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

        // Append final feature map pooling (auto-detects GAP-only vs GAP+GMP from head input size)
        val remaining = pooledBuf.size - poolOff
        if (remaining == curC) {
            poolGapOnlyInto(curBuf, curC, curH * curW, pooledBuf, poolOff)
        } else if (remaining >= curC * 2) {
            poolGapGmpInto(curBuf, curC, curH * curW, pooledBuf, poolOff)
        }

        var vec = pooledBuf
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
                out[o] = if (applyRelu && sum < 0f) 0f else sum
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
        val gap = FloatArray(channels)
        for (c in 0 until channels) {
            val base = c * spatial
            var s = 0f
            for (i in 0 until spatial) s += buf[base + i]
            gap[c] = s * invSp
        }
        val mid = FloatArray(se.midC)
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
                    if (dst[p] < 0f) dst[p] = 0f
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

        if (k == 3 && outH >= 3 && outW >= 3) {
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

                // Fast branchless interior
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
                // Borders (top row, bottom rows, left/right columns)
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

        if (k == 5 && outH >= 5 && outW >= 5) {
            val yStart = if (stride == 1) 2 else 1
            val xStart = if (stride == 1) 2 else 1
            val yEnd = if ((outH - 1) * stride + 2 < inH) outH else outH - (if (stride == 1) 2 else 1)
            val xEnd = if ((outW - 1) * stride + 2 < inW) outW else outW - (if (stride == 1) 2 else 1)
            for (c in 0 until channels) {
                val inBase = c * inPlane
                val outBase = c * outPlane
                val wb = c * 25
                val biasVal = b[c]

                // Fast branchless interior for 5x5 DWConv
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
                        var acc = biasVal +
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
                // Borders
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

    companion object {
        const val BUNDLED_WEIGHTS_RESOURCE = "bil_sr/auto_cls_weights.bin"

        fun loadBundled(classLoader: ClassLoader? = AutoSrSceneClassifier::class.java.classLoader): AutoSrSceneClassifier? {
            val stream = classLoader?.getResourceAsStream(BUNDLED_WEIGHTS_RESOURCE) ?: return null
            val bytes = stream.use { it.readBytes() }
            return load(bytes)
        }
        private const val INV_255 = 1f / 255f
        private const val INV_6 = 1f / 6f
        private const val MEAN_R = 0.485f
        private const val MEAN_G = 0.456f
        private const val MEAN_B = 0.406f
        private const val INV_STD_R = 1f / 0.229f
        private const val INV_STD_G = 1f / 0.224f
        private const val INV_STD_B = 1f / 0.225f

        fun load(bytes: ByteArray): AutoSrSceneClassifier {
            val bb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            val magic = ByteArray(4).also { bb.get(it) }
            require(magic.contentEquals(byteArrayOf('B'.code.toByte(), 'I'.code.toByte(), 'L'.code.toByte(), '2'.code.toByte()))) {
                "Invalid BIL2 weight magic"
            }
            val ver = bb.short.toInt() and 0xFFFF
            require(ver == 1 || ver == 2) { "Unsupported BIL2 version: $ver" }
            val inputSize = bb.short.toInt() and 0xFFFF
            val nOps = bb.short.toInt() and 0xFFFF
            val nHead = bb.short.toInt() and 0xFFFF
            val enterThr = bb.float
            val exitThr = bb.float

            fun readScaledWeights(rows: Int, cols: Int): Pair<FloatArray, FloatArray> {
                val qbits = if (ver >= 2) (bb.get().toInt() and 0xFF) else 8
                val scales = FloatArray(rows) { bb.float }
                val bias = FloatArray(rows) { bb.float }
                val total = rows * cols
                val w = FloatArray(total)
                if (qbits == 8) {
                    for (r in 0 until rows) {
                        val s = scales[r]
                        val base = r * cols
                        for (c in 0 until cols) w[base + c] = bb.get().toFloat() * s
                    }
                } else if (qbits == 4) {
                    val packedLen = (total + 1) / 2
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
                } else {
                    error("Unsupported BIL2 qbits: $qbits")
                }
                return w to bias
            }

            val ops = ArrayList<Op>(nOps)
            repeat(nOps) {
                when (val opType = bb.get().toInt() and 0xFF) {
                    1 -> {
                        val inC = bb.short.toInt() and 0xFFFF
                        val outC = bb.short.toInt() and 0xFFFF
                        val k = bb.get().toInt() and 0xFF
                        val stride = bb.get().toInt() and 0xFF
                        val groups = bb.short.toInt() and 0xFFFF
                        val act = bb.get().toInt() and 0xFF
                        val (w, b) = readScaledWeights(outC, (inC / groups) * k * k)
                        ops.add(Op.Conv(inC, outC, k, stride, groups, act, w, b))
                    }
                    2 -> ops.add(Op.ResStart)
                    3 -> ops.add(Op.ResAdd)
                    4 -> {
                        val inC = bb.short.toInt() and 0xFFFF
                        val midC = bb.short.toInt() and 0xFFFF
                        val (w1, b1) = readScaledWeights(midC, inC)
                        val (w2, b2) = readScaledWeights(inC, midC)
                        ops.add(Op.SE(inC, midC, w1, b1, w2, b2))
                    }
                    5 -> ops.add(Op.TapPool)
                    else -> error("Unknown BIL2 op code: $opType")
                }
            }

            val headLayers = List(nHead) {
                val inF = bb.short.toInt() and 0xFFFF
                val outF = bb.short.toInt() and 0xFFFF
                val (w, b) = readScaledWeights(outF, inF)
                LinearLayer(inF, outF, w, b)
            }
            return AutoSrSceneClassifier(inputSize, enterThr, exitThr, ops, headLayers)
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
            val rowMean = FloatArray(sh)
            val rowStd = FloatArray(sh)
            val colSum = FloatArray(sw)
            val colSq = FloatArray(sw)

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
            if (validR < sh * 0.35f || validC < sw * 0.35f) return intArrayOf(0, 0, width, height)
            val y0 = rFirst * 8
            val y1 = min(height, (rLast + 1) * 8)
            val x0 = cFirst * 8
            val x1 = min(width, (cLast + 1) * 8)
            if (y1 - y0 < 64 || x1 - x0 < 64) return intArrayOf(0, 0, width, height)
            return intArrayOf(x0, y0, x1, y1)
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

/**
 * Asymmetric temporal hysteresis state machine:
 * - Starts safely in LIVE mode.
 * - LIVE -> ANIME requires `enterHits` consecutive high-confidence anime frames (>= enterThreshold).
 * - ANIME -> LIVE reacts fast: single strong non-anime frame (< fastExitThreshold) or `exitHits` frames (< exitThreshold).
 * - Transition frames (black/white/fade) freeze the current mode.
 */
internal class AutoSrModeHysteresis(
    private val enterThreshold: Float,
    private val exitThreshold: Float,
    private val fastExitThreshold: Float = 0.25f,
    private val enterHits: Int = 2,
    private val exitHits: Int = 2,
) {
    enum class Mode { LIVE, ANIME }

    var currentMode: Mode = Mode.LIVE
        private set

    private var consecEnter = 0
    private var consecExit = 0

    fun reset() {
        currentMode = Mode.LIVE
        consecEnter = 0
        consecExit = 0
    }

    fun update(pred: AutoSrSceneClassifier.Prediction): Mode {
        if (pred.isTransition) return currentMode
        val p = pred.probAnime
        if (currentMode == Mode.LIVE) {
            if (p >= enterThreshold) {
                consecEnter++
                if (consecEnter >= enterHits) {
                    currentMode = Mode.ANIME
                    consecEnter = 0
                    consecExit = 0
                }
            } else {
                consecEnter = 0
            }
        } else {
            if (p < fastExitThreshold) {
                currentMode = Mode.LIVE
                consecEnter = 0
                consecExit = 0
            } else if (p < exitThreshold) {
                consecExit++
                if (consecExit >= exitHits) {
                    currentMode = Mode.LIVE
                    consecEnter = 0
                    consecExit = 0
                }
            } else {
                consecExit = 0
            }
        }
        return currentMode
    }
}

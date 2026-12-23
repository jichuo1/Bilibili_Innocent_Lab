// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.bilab.plugin.comment.classifier

import org.json.JSONObject
import java.io.Closeable
import java.io.File
import java.io.RandomAccessFile
import java.nio.charset.StandardCharsets

/**
 * Random-access reader and multi-codec dequantizer for `MGVZ12` weight bundles
 * (`bundle_v12_prism_hybrid.mgvz`), aligned 1:1 with `meguviz_cac/v230_prism_hybrid.py`.
 *
 * Supports all 6 codecs (`fp16`, `w8`, `u4`, `nf4`, `any4`, `u3`) with per-tensor on-demand reads
 * so cold-start hydration never holds all FP32 tensors in JVM heap simultaneously.
 */
internal class Mgvz12Unpacker(private val bundleFile: File) : Closeable {

    data class TensorEntry(
        val name: String,
        val shape: IntArray,
        val codec: String,
        val groupSize: Int,
        val offset: Long,
        val nbytes: Int
    ) {
        val numel: Int = shape.fold(1) { acc, d -> acc * d }
    }

    private val raf = RandomAccessFile(bundleFile, "r")
    val arch: String
    val entries: Map<String, TensorEntry>
    private val dataBaseOffset: Long

    init {
        try {
            val fileLen = raf.length()
            require(fileLen >= 12L) { "MGVZ12 bundle too small: $fileLen" }
            val magic = ByteArray(8)
            raf.readFully(magic)
            require(magic.contentEquals(MGVZ12_MAGIC)) { "Invalid MGVZ12 magic header" }
            val hlenBytes = ByteArray(4)
            raf.readFully(hlenBytes)
            val headerLen = readU32Le(hlenBytes, 0)
            require(headerLen in 2L..MAX_HEADER_BYTES && 12L + headerLen <= fileLen) {
                "Invalid MGVZ12 header length: $headerLen"
            }
            val headerBytes = ByteArray(headerLen.toInt())
            raf.readFully(headerBytes)
            dataBaseOffset = 12L + headerLen

            val hdr = JSONObject(String(headerBytes, StandardCharsets.UTF_8))
            arch = hdr.optString("arch", "")
            val arr = hdr.getJSONArray("tensors")
            val map = LinkedHashMap<String, TensorEntry>(arr.length())
            for (i in 0 until arr.length()) {
                val obj = arr.getJSONObject(i)
                val name = obj.getString("name")
                val shapeArr = obj.getJSONArray("shape")
                val shape = IntArray(shapeArr.length()) { idx -> shapeArr.getInt(idx) }
                val codec = obj.getString("codec")
                val gs = obj.optInt("gs", 64).coerceAtLeast(1)
                val offset = obj.getLong("offset")
                val nbytes = obj.getInt("nbytes")
                require(offset >= 0L && nbytes >= 0 && dataBaseOffset + offset + nbytes <= fileLen) {
                    "MGVZ12 tensor slice out of bounds: $name"
                }
                map[name] = TensorEntry(
                    name = name,
                    shape = shape,
                    codec = codec,
                    groupSize = gs,
                    offset = offset,
                    nbytes = nbytes
                )
            }
            entries = map
        } catch (t: Throwable) {
            runCatching { raf.close() }
            throw t
        }
    }

    fun decodeTensor(entry: TensorEntry): FloatArray {
        val raw = ByteArray(entry.nbytes)
        raf.seek(dataBaseOffset + entry.offset)
        raf.readFully(raw)
        val out = decodePayload(raw, entry.numel, entry.codec, entry.groupSize)
        for (v in out) {
            check(v.isFinite()) { "Non-finite value decoded for MGVZ12 tensor ${entry.name}" }
        }
        return out
    }

    fun decodeTensor(name: String): FloatArray {
        val entry = entries[name] ?: error("Missing MGVZ12 tensor: $name")
        return decodeTensor(entry)
    }

    override fun close() {
        raf.close()
    }

    companion object {
        private val MGVZ12_MAGIC = byteArrayOf(
            'M'.code.toByte(), 'G'.code.toByte(), 'V'.code.toByte(), 'Z'.code.toByte(),
            '1'.code.toByte(), '2'.code.toByte(), 0x00, 0x01
        )
        private const val MAX_HEADER_BYTES = 16L * 1024L * 1024L

        internal val NF4_LUT_V230 = floatArrayOf(
            -1.0f, -0.6961928f, -0.52507305f, -0.3949175f,
            -0.28444138f, -0.18477343f, -0.091050036f, 0.0f,
            0.0795803f, 0.1609302f, 0.2461123f, 0.33791524f,
            0.44070983f, 0.562617f, 0.72295684f, 1.0f
        )

        internal fun decodePayload(
            buf: ByteArray,
            numel: Int,
            codec: String,
            gs: Int
        ): FloatArray {
            val out = FloatArray(numel)
            if (numel == 0) return out
            when (codec) {
                "fp16" -> {
                    require(buf.size >= numel * 2) { "Truncated fp16 payload: ${buf.size} < ${numel * 2}" }
                    for (i in 0 until numel) {
                        out[i] = fp16BitsToFloat(readU16Le(buf, i * 2))
                    }
                }
                "w8" -> {
                    val nGroups = (numel + gs - 1) / gs
                    val scalesEnd = nGroups * 2
                    require(buf.size >= scalesEnd + nGroups * gs) { "Truncated w8 payload" }
                    var outIdx = 0
                    var qPos = scalesEnd
                    for (g in 0 until nGroups) {
                        val sc = fp16BitsToFloat(readU16Le(buf, g * 2))
                        val limit = minOf(gs, numel - outIdx)
                        for (j in 0 until limit) {
                            out[outIdx++] = buf[qPos + j].toInt().toFloat() * sc
                        }
                        qPos += gs
                    }
                }
                "u4" -> {
                    val nGroups = (numel + gs - 1) / gs
                    val scalesEnd = nGroups * 2
                    val packedLen = (nGroups * gs + 1) / 2
                    require(buf.size >= scalesEnd + packedLen) { "Truncated u4 payload" }
                    var outIdx = 0
                    var pIdx = 0
                    for (g in 0 until nGroups) {
                        val scStep = fp16BitsToFloat(readU16Le(buf, g * 2)) / 7.0f
                        var j = 0
                        while (j < gs) {
                            val b = buf[scalesEnd + pIdx].toInt() and 0xFF
                            pIdx++
                            val lo = (b and 0x0F) - 7
                            if (outIdx < numel) {
                                out[outIdx++] = lo.toFloat() * scStep
                            }
                            j++
                            if (j < gs) {
                                val hi = ((b ushr 4) and 0x0F) - 7
                                if (outIdx < numel) {
                                    out[outIdx++] = hi.toFloat() * scStep
                                }
                                j++
                            }
                        }
                    }
                }
                "nf4", "any4" -> {
                    var pos = 0
                    val lut = if (codec == "any4") {
                        require(buf.size >= 32) { "Truncated any4 LUT" }
                        FloatArray(16) { idx -> fp16BitsToFloat(readU16Le(buf, idx * 2)) }.also { pos = 32 }
                    } else {
                        NF4_LUT_V230
                    }
                    val nGroups = (numel + gs - 1) / gs
                    val scalesEnd = pos + nGroups * 2
                    val packedLen = (nGroups * gs + 1) / 2
                    require(buf.size >= scalesEnd + packedLen) { "Truncated $codec payload" }
                    var outIdx = 0
                    var pIdx = 0
                    for (g in 0 until nGroups) {
                        val sc = fp16BitsToFloat(readU16Le(buf, pos + g * 2))
                        var j = 0
                        while (j < gs) {
                            val b = buf[scalesEnd + pIdx].toInt() and 0xFF
                            pIdx++
                            val loIdx = b and 0x0F
                            if (outIdx < numel) {
                                out[outIdx++] = lut[loIdx] * sc
                            }
                            j++
                            if (j < gs) {
                                val hiIdx = (b ushr 4) and 0x0F
                                if (outIdx < numel) {
                                    out[outIdx++] = lut[hiIdx] * sc
                                }
                                j++
                            }
                        }
                    }
                }
                "u3" -> {
                    val nGroups = (numel + gs - 1) / gs
                    val scalesEnd = nGroups * 2
                    val totalPadded = nGroups * gs
                    val nBlocks8 = (totalPadded + 7) / 8
                    require(buf.size >= scalesEnd + nBlocks8 * 3) { "Truncated u3 payload" }
                    val scales = FloatArray(nGroups) { g -> fp16BitsToFloat(readU16Le(buf, g * 2)) / 3.0f }
                    var flatIdx = 0
                    var bytePos = scalesEnd
                    for (blk in 0 until nBlocks8) {
                        val b0 = buf[bytePos].toInt() and 0xFF
                        val b1 = buf[bytePos + 1].toInt() and 0xFF
                        val b2 = buf[bytePos + 2].toInt() and 0xFF
                        bytePos += 3
                        val bits = b0 or (b1 shl 8) or (b2 shl 16)
                        for (k in 0 until 8) {
                            if (flatIdx >= numel) break
                            val q = ((bits ushr (3 * k)) and 0x07) - 3
                            val gIdx = flatIdx / gs
                            out[flatIdx] = q.toFloat() * scales[gIdx]
                            flatIdx++
                        }
                        if (flatIdx >= numel) break
                    }
                }
                else -> throw IllegalArgumentException("Unsupported MGVZ12 codec: $codec")
            }
            return out
        }

        private fun readU16Le(buf: ByteArray, offset: Int): Int =
            (buf[offset].toInt() and 0xFF) or ((buf[offset + 1].toInt() and 0xFF) shl 8)

        private fun readU32Le(buf: ByteArray, offset: Int): Long =
            (buf[offset].toLong() and 0xFFL) or
                ((buf[offset + 1].toLong() and 0xFFL) shl 8) or
                ((buf[offset + 2].toLong() and 0xFFL) shl 16) or
                ((buf[offset + 3].toLong() and 0xFFL) shl 24)

        /** Bit-exact IEEE 754 binary16 -> binary32 conversion (API 27+ compatible). */
        internal fun fp16BitsToFloat(bits: Int): Float {
            val sign = (bits ushr 15) and 0x1
            val exp = (bits ushr 10) and 0x1F
            val mant = bits and 0x3FF
            val fBits = when (exp) {
                0 -> {
                    if (mant == 0) {
                        sign shl 31
                    } else {
                        var m = mant
                        var e = -14
                        while ((m and 0x400) == 0) {
                            m = m shl 1
                            e--
                        }
                        m = m and 0x3FF
                        (sign shl 31) or ((e + 127) shl 23) or (m shl 13)
                    }
                }
                31 -> {
                    // Inf or NaN
                    (sign shl 31) or (0xFF shl 23) or (mant shl 13)
                }
                else -> {
                    (sign shl 31) or ((exp + 112) shl 23) or (mant shl 13)
                }
            }
            return java.lang.Float.intBitsToFloat(fBits)
        }
    }
}

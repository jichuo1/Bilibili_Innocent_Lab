// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.bilab.plugin.comment.classifier

import org.json.JSONObject
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.OutputStream
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.Locale

/**
 * Zero-dependency two-pass streaming Protobuf hydrator for MeguvizCAC `v2.3+` ONNX skeletons.
 *
 * Restores stripped FP32 initializers (`dims == [1]`, `data_type == FLOAT`) from `MGVZ12` weights:
 * - Direct / wrapper-prefix mapped tensors (`r0.* -> rung0.*`, `m.* -> *`)
 * - Constant-folded PyTorch linear `onnx::MatMul_*` tensors resolved via unique consumer
 *   `MatMul` node path (`/<module>/MatMul -> <module>.weight`, 2D transposed `[out, in] -> [in, out]`).
 *
 * Peak heap during hydration stays bounded to a single tensor (~4 MiB) rather than materializing
 * the full ~50 MiB FP32 model in RAM, and outputs are atomically cached on disk keyed by SHA-256.
 */
internal object OnnxSkeletonHydrator {

    private const val CACHE_SCHEMA_VERSION = "v2"
    private const val PROTO_FLOAT_DTYPE = 1
    private const val CACHE_DIR_NAME = ".cac_v25_hydrated_cache"

    data class BundleFiles(
        val mgvzFile: File,
        val r0SkelFile: File,
        val deepSkelFile: File
    )

    data class HydratedPair(
        val r0Onnx: File,
        val deepOnnx: File,
        val cacheKeySha256: String,
        val cacheHit: Boolean
    )

    internal fun resolveBundleFilesOrNull(modelDir: File, manifest: JSONObject? = null): BundleFiles? {
        val dirCanonical = runCatching { modelDir.canonicalFile }.getOrNull() ?: return null
        val parsedManifest = manifest ?: File(modelDir, "manifest.json").takeIf { it.isFile }?.let {
            runCatching { JSONObject(it.readText(StandardCharsets.UTF_8)) }.getOrNull()
        }
        fun safeChild(name: String?): File? {
            val trimmed = name?.trim().orEmpty()
            if (trimmed.isEmpty() || '/' in trimmed || '\\' in trimmed || ".." in trimmed) return null
            val f = File(modelDir, trimmed)
            return if (Files.isRegularFile(f.toPath(), NOFOLLOW_LINKS) &&
                runCatching { f.canonicalFile.parentFile == dirCanonical }.getOrDefault(false)
            ) f else null
        }

        val allFiles = modelDir.listFiles()?.filter {
            Files.isRegularFile(it.toPath(), NOFOLLOW_LINKS)
        }.orEmpty()

        val mgvz = safeChild(parsedManifest?.optString("mgvz_file", ""))
            ?: safeChild(parsedManifest?.optString("bundle_file", ""))
            ?: safeChild("bundle_v12_prism_hybrid.mgvz")
            ?: allFiles.singleOrNull { it.name.endsWith(".mgvz", ignoreCase = true) }
            ?: return null

        val r0Skel = safeChild(parsedManifest?.optString("r0_skeleton_file", ""))
            ?: safeChild(parsedManifest?.optString("r0_skel_file", ""))
            ?: safeChild("v230_r0_fp32.skel.onnx")
            ?: allFiles.singleOrNull {
                val lower = it.name.lowercase(Locale.ROOT)
                lower.endsWith(".skel.onnx") && ("r0" in lower || "rung0" in lower)
            }
            ?: return null

        val deepSkel = safeChild(parsedManifest?.optString("deep_skeleton_file", ""))
            ?: safeChild(parsedManifest?.optString("deep_skel_file", ""))
            ?: safeChild("v230_deep_fp32.skel.onnx")
            ?: allFiles.singleOrNull {
                val lower = it.name.lowercase(Locale.ROOT)
                lower.endsWith(".skel.onnx") && it.name != r0Skel.name && ("deep" in lower || "prism" in lower)
            }
            ?: allFiles.singleOrNull {
                it.name.lowercase(Locale.ROOT).endsWith(".skel.onnx") && it.name != r0Skel.name
            }
            ?: return null

        return BundleFiles(mgvz, r0Skel, deepSkel)
    }

    private data class FieldSlice(
        val fieldNumber: Int,
        val wireType: Int,
        val fieldStart: Int,
        val fieldEnd: Int,
        val valueStart: Int,
        val valueEnd: Int,
        val varintValue: Long = 0L
    )

    private data class NodeConsumer(
        val name: String,
        val opType: String
    )

    private data class TensorHeaderInfo(
        val name: String,
        val dims: List<Long>,
        val dataType: Int,
        val rawDataLen: Int,
        val floatDataCount: Int
    ) {
        val isStrippedFloatPlaceholder: Boolean
            get() = dims.size == 1 && dims[0] == 1L && dataType == PROTO_FLOAT_DTYPE &&
                (rawDataLen == 4 || floatDataCount == 1)
    }

    private data class HydrationBinding(
        val entry: Mgvz12Unpacker.TensorEntry,
        val transpose2d: Boolean
    ) {
        val targetShape: IntArray
            get() = if (transpose2d) {
                require(entry.shape.size == 2) {
                    "Expected 2D weight for MatMul transpose: ${entry.name} shape=${entry.shape.contentToString()}"
                }
                intArrayOf(entry.shape[1], entry.shape[0])
            } else {
                entry.shape
            }
    }

    /**
     * Ensures hydrated `v230_r0_fp32.hydrated.onnx` and `v230_deep_fp32.hydrated.onnx` exist
     * in a SHA-256 keyed cache directory under [cacheParentDir] (defaults to [modelDir]).
     */
    fun ensureHydratedPair(
        modelDir: File,
        cacheParentDir: File = modelDir,
        forceRehydrate: Boolean = false,
        manifest: JSONObject? = null
    ): HydratedPair {
        val bundle = resolveBundleFilesOrNull(modelDir, manifest)
            ?: throw IllegalArgumentException("Missing MGVZ12 bundle or ONNX skeletons in ${modelDir.absolutePath}")
        val mgvzFile = bundle.mgvzFile
        val r0Skel = bundle.r0SkelFile
        val deepSkel = bundle.deepSkelFile

        val digestHex = computeFilesSha256(listOf(mgvzFile, r0Skel, deepSkel))
        val cacheRoot = File(cacheParentDir, CACHE_DIR_NAME)
        val versionDir = File(cacheRoot, "v12_${digestHex.take(16)}")
        val r0Out = File(versionDir, "v230_r0_fp32.hydrated.onnx")
        val deepOut = File(versionDir, "v230_deep_fp32.hydrated.onnx")
        val readyFile = File(versionDir, ".ready")
        val expectedReady = "$CACHE_SCHEMA_VERSION:$digestHex"

        if (!forceRehydrate &&
            readyFile.isFile &&
            r0Out.isFile && r0Out.length() > 0L &&
            deepOut.isFile && deepOut.length() > 0L &&
            runCatching { readyFile.readText(StandardCharsets.UTF_8) == expectedReady }.getOrDefault(false)
        ) {
            return HydratedPair(r0Out, deepOut, digestHex, cacheHit = true)
        }

        versionDir.mkdirs()
        val r0Tmp = File(versionDir, "v230_r0_fp32.hydrated.onnx.tmp")
        val deepTmp = File(versionDir, "v230_deep_fp32.hydrated.onnx.tmp")
        val readyTmp = File(versionDir, ".ready.tmp")
        try {
            Mgvz12Unpacker(mgvzFile).use { unpacker ->
                hydrateSkeletonFile(r0Skel, r0Tmp, unpacker)
                hydrateSkeletonFile(deepSkel, deepTmp, unpacker)
            }
            moveAtomically(r0Tmp, r0Out)
            moveAtomically(deepTmp, deepOut)
            readyTmp.writeText(expectedReady, StandardCharsets.UTF_8)
            moveAtomically(readyTmp, readyFile)
            pruneStaleSiblingCaches(cacheRoot, keepName = versionDir.name)
        } finally {
            runCatching { if (r0Tmp.exists()) r0Tmp.delete() }
            runCatching { if (deepTmp.exists()) deepTmp.delete() }
            runCatching { if (readyTmp.exists()) readyTmp.delete() }
        }
        return HydratedPair(r0Out, deepOut, digestHex, cacheHit = false)
    }

    /**
     * Hydrates a single `.skel.onnx` file directly to [outFile] using two-pass streaming Protobuf writes.
     */
    internal fun hydrateSkeletonFile(
        skelFile: File,
        outFile: File,
        unpacker: Mgvz12Unpacker
    ): Int {
        val skelBytes = skelFile.readBytes()
        val modelFields = parseMessageFields(skelBytes, 0, skelBytes.size)
        val graphFieldIdx = modelFields.indexOfFirst { it.fieldNumber == 7 && it.wireType == 2 }
        check(graphFieldIdx >= 0) { "ONNX skeleton missing GraphProto (field 7): ${skelFile.name}" }
        val graphField = modelFields[graphFieldIdx]
        val graphFields = parseMessageFields(skelBytes, graphField.valueStart, graphField.valueEnd)

        // Build inputName -> consumer NodeProto list for resolving constant-folded onnx::MatMul_* tensors.
        val inputConsumers = HashMap<String, MutableList<NodeConsumer>>()
        for (gf in graphFields) {
            if (gf.fieldNumber == 1 && gf.wireType == 2) {
                parseNodeConsumers(skelBytes, gf.valueStart, gf.valueEnd, inputConsumers)
            }
        }

        // Pass 1: Resolve every stripped initializer and compute exact serialized GraphProto byte size.
        val bindingsByFieldIndex = HashMap<Int, Pair<String, HydrationBinding>>()
        var newGraphLen = 0L
        var hydratedCount = 0
        for ((idx, gf) in graphFields.withIndex()) {
            if (gf.fieldNumber == 5 && gf.wireType == 2) {
                val info = parseTensorHeader(skelBytes, gf.valueStart, gf.valueEnd)
                val binding = if (info.isStrippedFloatPlaceholder) {
                    resolveBinding(info.name, unpacker, inputConsumers)
                } else {
                    null
                }
                if (binding != null) {
                    bindingsByFieldIndex[idx] = info.name to binding
                    val tensorPayloadLen = computeTensorProtoSize(info.name, binding.targetShape, binding.entry.numel)
                    // Field tag (field 5, wire type 2 => 0x2A, 1 byte) + length varint + tensor payload
                    newGraphLen += 1L + varintSize(tensorPayloadLen) + tensorPayloadLen
                    hydratedCount++
                    continue
                }
            }
            newGraphLen += (gf.fieldEnd - gf.fieldStart).toLong()
        }

        // Pass 2: Stream ModelProto + GraphProto directly to disk, decoding only one tensor at a time.
        outFile.parentFile?.mkdirs()
        BufferedOutputStream(FileOutputStream(outFile), 64 * 1024).use { out ->
            val floatIoBuf = ByteArray(64 * 1024)
            for ((mIdx, mf) in modelFields.withIndex()) {
                if (mIdx != graphFieldIdx) {
                    out.write(skelBytes, mf.fieldStart, mf.fieldEnd - mf.fieldStart)
                } else {
                    // Tag for ModelProto.graph (field 7, wire type 2 = (7 << 3) | 2 = 0x3A)
                    out.write(0x3A)
                    writeVarint(out, newGraphLen)
                    for ((gIdx, gf) in graphFields.withIndex()) {
                        val bound = bindingsByFieldIndex[gIdx]
                        if (bound == null) {
                            out.write(skelBytes, gf.fieldStart, gf.fieldEnd - gf.fieldStart)
                        } else {
                            val (initName, binding) = bound
                            val rawWeights = unpacker.decodeTensor(binding.entry)
                            val finalWeights = if (binding.transpose2d) {
                                transpose2d(rawWeights, binding.entry.shape[0], binding.entry.shape[1])
                            } else {
                                rawWeights
                            }
                            val targetShape = binding.targetShape
                            val tensorPayloadLen = computeTensorProtoSize(initName, targetShape, finalWeights.size)
                            out.write(0x2A) // GraphProto.initializer (field 5, wire type 2)
                            writeVarint(out, tensorPayloadLen)
                            writeFloatTensorProto(out, initName, targetShape, finalWeights, floatIoBuf)
                        }
                    }
                }
            }
            out.flush()
        }
        return hydratedCount
    }

    private fun resolveBinding(
        initName: String,
        unpacker: Mgvz12Unpacker,
        inputConsumers: Map<String, List<NodeConsumer>>
    ): HydrationBinding {
        val entries = unpacker.entries
        entries[initName]?.let { return HydrationBinding(it, transpose2d = false) }
        if (initName.startsWith("r0.")) {
            entries["rung0." + initName.substring(3)]?.let { return HydrationBinding(it, transpose2d = false) }
        }
        if (initName.startsWith("m.")) {
            entries[initName.substring(2)]?.let { return HydrationBinding(it, transpose2d = false) }
        }
        val consumers = inputConsumers[initName].orEmpty()
        if (consumers.size == 1 && consumers[0].opType == "MatMul") {
            val parts = consumers[0].name.split('/').filter { it.isNotEmpty() }
            if (parts.size >= 2 && parts.last() == "MatMul") {
                val base = parts.dropLast(1).toMutableList()
                when (base.first()) {
                    "r0" -> base[0] = "rung0"
                    "m" -> base.removeAt(0)
                }
                val candidate = base.joinToString(".") + ".weight"
                entries[candidate]?.let { return HydrationBinding(it, transpose2d = true) }
                // PyTorch ONNX exporter emits repeated parent prefixes for nested nn.Sequential
                // modules (e.g. `/ai_head/blk_cp/blk_ffn/blk_ffn.0/MatMul` -> `ai_head.blk_cp.blk_ffn.0.weight`).
                val dedup = ArrayList<String>(base.size)
                for (part in base) {
                    if (dedup.isNotEmpty() && part.startsWith(dedup.last() + ".")) {
                        dedup[dedup.lastIndex] = part
                    } else {
                        dedup += part
                    }
                }
                val dedupCandidate = dedup.joinToString(".") + ".weight"
                if (dedupCandidate != candidate) {
                    entries[dedupCandidate]?.let { return HydrationBinding(it, transpose2d = true) }
                }
            }
        }
        throw IllegalStateException(
            "Unable to bind stripped ONNX initializer '$initName' to MGVZ12 weights (consumers=$consumers)"
        )
    }

    private fun transpose2d(src: FloatArray, rows: Int, cols: Int): FloatArray {
        val dst = FloatArray(rows * cols)
        for (r in 0 until rows) {
            val rOff = r * cols
            for (c in 0 until cols) {
                dst[c * rows + r] = src[rOff + c]
            }
        }
        return dst
    }

    private fun computeTensorProtoSize(name: String, shape: IntArray, numel: Int): Long {
        var size = 0L
        // field 1: repeated int64 dims (unpacked varints: tag 0x08 + varint)
        for (d in shape) {
            size += 1L + varintSize(d.toLong())
        }
        // field 2: int32 data_type = 1 (tag 0x10 + 0x01)
        size += 2L
        // field 8: string name (tag 0x42 + len + utf8)
        val nameBytes = name.toByteArray(StandardCharsets.UTF_8)
        size += 1L + varintSize(nameBytes.size.toLong()) + nameBytes.size.toLong()
        // field 9: bytes raw_data (tag 0x4A + len + numel * 4)
        val rawBytes = numel.toLong() * 4L
        size += 1L + varintSize(rawBytes) + rawBytes
        return size
    }

    private fun writeFloatTensorProto(
        out: OutputStream,
        name: String,
        shape: IntArray,
        weights: FloatArray,
        ioBuf: ByteArray
    ) {
        for (d in shape) {
            out.write(0x08) // field 1, wire type 0
            writeVarint(out, d.toLong())
        }
        out.write(0x10) // field 2, wire type 0
        out.write(PROTO_FLOAT_DTYPE)
        val nameBytes = name.toByteArray(StandardCharsets.UTF_8)
        out.write(0x42) // field 8, wire type 2
        writeVarint(out, nameBytes.size.toLong())
        out.write(nameBytes)
        val rawBytes = weights.size.toLong() * 4L
        out.write(0x4A) // field 9, wire type 2
        writeVarint(out, rawBytes)
        var pos = 0
        for (w in weights) {
            if (pos + 4 > ioBuf.size) {
                out.write(ioBuf, 0, pos)
                pos = 0
            }
            val bits = java.lang.Float.floatToRawIntBits(w)
            ioBuf[pos] = (bits and 0xFF).toByte()
            ioBuf[pos + 1] = ((bits ushr 8) and 0xFF).toByte()
            ioBuf[pos + 2] = ((bits ushr 16) and 0xFF).toByte()
            ioBuf[pos + 3] = ((bits ushr 24) and 0xFF).toByte()
            pos += 4
        }
        if (pos > 0) {
            out.write(ioBuf, 0, pos)
        }
    }

    private fun parseNodeConsumers(
        buf: ByteArray,
        start: Int,
        end: Int,
        sink: MutableMap<String, MutableList<NodeConsumer>>
    ) {
        val inputs = ArrayList<String>(4)
        var name = ""
        var opType = ""
        for (f in parseMessageFields(buf, start, end)) {
            if (f.wireType != 2) continue
            when (f.fieldNumber) {
                1 -> inputs += String(buf, f.valueStart, f.valueEnd - f.valueStart, StandardCharsets.UTF_8)
                3 -> name = String(buf, f.valueStart, f.valueEnd - f.valueStart, StandardCharsets.UTF_8)
                4 -> opType = String(buf, f.valueStart, f.valueEnd - f.valueStart, StandardCharsets.UTF_8)
            }
        }
        val consumer = NodeConsumer(name, opType)
        for (inp in inputs) {
            if (inp.isNotEmpty()) {
                sink.getOrPut(inp) { ArrayList(2) }.add(consumer)
            }
        }
    }

    private fun parseTensorHeader(buf: ByteArray, start: Int, end: Int): TensorHeaderInfo {
        val dims = ArrayList<Long>(4)
        var dataType = 0
        var name = ""
        var rawDataLen = 0
        var floatDataCount = 0
        for (f in parseMessageFields(buf, start, end)) {
            when (f.fieldNumber) {
                1 -> {
                    if (f.wireType == 0) {
                        dims += f.varintValue
                    } else if (f.wireType == 2) {
                        var p = f.valueStart
                        while (p < f.valueEnd) {
                            val r = readVarint(buf, p, f.valueEnd)
                            dims += r.first
                            p = r.second
                        }
                    }
                }
                2 -> if (f.wireType == 0) dataType = f.varintValue.toInt()
                4 -> {
                    if (f.wireType == 5) floatDataCount++
                    else if (f.wireType == 2) floatDataCount += (f.valueEnd - f.valueStart) / 4
                }
                8 -> if (f.wireType == 2) {
                    name = String(buf, f.valueStart, f.valueEnd - f.valueStart, StandardCharsets.UTF_8)
                }
                9 -> if (f.wireType == 2) {
                    rawDataLen = f.valueEnd - f.valueStart
                }
            }
        }
        return TensorHeaderInfo(name, dims, dataType, rawDataLen, floatDataCount)
    }

    private fun parseMessageFields(buf: ByteArray, start: Int, end: Int): List<FieldSlice> {
        val out = ArrayList<FieldSlice>(32)
        var pos = start
        while (pos < end) {
            val fieldStart = pos
            val (tag, afterTag) = readVarint(buf, pos, end)
            pos = afterTag
            val fieldNumber = (tag ushr 3).toInt()
            val wireType = (tag and 7L).toInt()
            when (wireType) {
                0 -> {
                    val (v, nextPos) = readVarint(buf, pos, end)
                    out += FieldSlice(fieldNumber, wireType, fieldStart, nextPos, pos, nextPos, v)
                    pos = nextPos
                }
                1 -> {
                    val nextPos = pos + 8
                    check(nextPos <= end) { "Truncated fixed64 field $fieldNumber" }
                    out += FieldSlice(fieldNumber, wireType, fieldStart, nextPos, pos, nextPos)
                    pos = nextPos
                }
                2 -> {
                    val (lenLong, valStart) = readVarint(buf, pos, end)
                    val len = lenLong.toInt()
                    val nextPos = valStart + len
                    check(len >= 0 && nextPos <= end) { "Truncated length-delimited field $fieldNumber" }
                    out += FieldSlice(fieldNumber, wireType, fieldStart, nextPos, valStart, nextPos)
                    pos = nextPos
                }
                5 -> {
                    val nextPos = pos + 4
                    check(nextPos <= end) { "Truncated fixed32 field $fieldNumber" }
                    out += FieldSlice(fieldNumber, wireType, fieldStart, nextPos, pos, nextPos)
                    pos = nextPos
                }
                else -> throw IllegalStateException("Unsupported Protobuf wireType=$wireType at offset $fieldStart")
            }
        }
        return out
    }

    private fun readVarint(buf: ByteArray, start: Int, end: Int): Pair<Long, Int> {
        var result = 0L
        var shift = 0
        var pos = start
        while (pos < end) {
            val b = buf[pos++].toInt() and 0xFF
            result = result or ((b and 0x7F).toLong() shl shift)
            if ((b and 0x80) == 0) return result to pos
            shift += 7
            check(shift < 70) { "Malformed Protobuf varint at offset $start" }
        }
        throw IllegalStateException("Truncated Protobuf varint at offset $start")
    }

    private fun varintSize(value: Long): Long {
        var v = value
        var count = 1L
        while ((v ushr 7) != 0L) {
            v = v ushr 7
            count++
        }
        return count
    }

    private fun writeVarint(out: OutputStream, value: Long) {
        var v = value
        while (true) {
            if ((v and 0x7FL.inv()) == 0L) {
                out.write(v.toInt())
                return
            }
            out.write(((v.toInt() and 0x7F) or 0x80))
            v = v ushr 7
        }
    }

    private fun computeFilesSha256(files: List<File>): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val buf = ByteArray(64 * 1024)
        for (file in files) {
            digest.update(file.name.toByteArray(StandardCharsets.UTF_8))
            digest.update(0)
            FileInputStream(file).use { input ->
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    if (n > 0) digest.update(buf, 0, n)
                }
            }
        }
        return digest.digest().joinToString("") { "%02x".format(Locale.ROOT, it) }
    }

    private fun moveAtomically(src: File, dst: File) {
        try {
            Files.move(src.toPath(), dst.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        } catch (_: Throwable) {
            Files.move(src.toPath(), dst.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
    }

    private fun pruneStaleSiblingCaches(cacheRoot: File, keepName: String) {
        cacheRoot.listFiles()?.forEach { child ->
            if (child.isDirectory && child.name != keepName && child.name.startsWith("v12_")) {
                runCatching { child.deleteRecursively() }
            }
        }
    }
}

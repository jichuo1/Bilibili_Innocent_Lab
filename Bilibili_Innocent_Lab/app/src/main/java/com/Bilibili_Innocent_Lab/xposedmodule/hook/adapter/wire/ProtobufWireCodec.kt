// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.wire

import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets

/** 单个顶层或子消息 protobuf wire 字段的零拷贝切片视图。 */
internal data class WireFieldSlice(
    val fieldNumber: Int, val wireType: Int, val rawStart: Int, val rawEnd: Int,
    val payloadStart: Int, val payloadEnd: Int, val varintValue: Long = 0L
) {
    val rawLength: Int get() = rawEnd - rawStart
    val payloadLength: Int get() = payloadEnd - payloadStart

    inline fun isVarint(field: Int): Boolean = fieldNumber == field && wireType == ProtobufWireCodec.WIRE_TYPE_VARINT
    inline fun isDelimited(field: Int): Boolean = fieldNumber == field && wireType == ProtobufWireCodec.WIRE_TYPE_LENGTH_DELIMITED
    fun utf8(bytes: ByteArray): String? = ProtobufWireCodec.decodeUtf8OrNull(bytes, payloadStart, payloadEnd)
    fun varintOrUtf8Long(bytes: ByteArray): Long? = when (wireType) {
        ProtobufWireCodec.WIRE_TYPE_VARINT -> varintValue
        ProtobufWireCodec.WIRE_TYPE_LENGTH_DELIMITED -> utf8(bytes)?.toLongOrNull()
        else -> null
    }
}

internal data class VarintRead(val value: Long, val nextOffset: Int)

/** Copy-on-change wire 重写动作。 */
internal sealed interface WireRewriteAction {
    data object Keep : WireRewriteAction
    data object Drop : WireRewriteAction
    class ReplaceRaw(val newRawBytes: ByteArray) : WireRewriteAction
    class ReplaceLengthDelimited(val fieldNumber: Int, val newPayloadBytes: ByteArray) : WireRewriteAction
}

/** 零依赖纯 Kotlin Protobuf Wire 编解码器：严格校验边界/varint/有界 group，copy-on-change 无损保留未知字段。 */
internal object ProtobufWireCodec {

    const val WIRE_TYPE_VARINT = 0; const val WIRE_TYPE_FIXED64 = 1; const val WIRE_TYPE_LENGTH_DELIMITED = 2
    const val WIRE_TYPE_START_GROUP = 3; const val WIRE_TYPE_END_GROUP = 4; const val WIRE_TYPE_FIXED32 = 5
    const val MAX_FIELD_NUMBER = 536_870_911 // (1 shl 29) - 1
    const val MAX_GROUP_DEPTH = 32
    const val DEFAULT_MAX_BYTES = 16 * 1024 * 1024

    fun makeTag(fieldNumber: Int, wireType: Int): Long {
        require(fieldNumber in 1..MAX_FIELD_NUMBER) { "Invalid fieldNumber: $fieldNumber" }
        require(wireType in WIRE_TYPE_VARINT..WIRE_TYPE_FIXED32) { "Invalid wireType: $wireType" }
        return (fieldNumber.toLong() shl 3) or wireType.toLong()
    }

    fun varintSize(value: Long): Int {
        var v = value; var count = 1
        while (v and 0x7FL.inv() != 0L) { v = v ushr 7; count++ }
        return count
    }

    fun writeVarint(value: Long, out: ByteArray, offset: Int): Int {
        var v = value; var pos = offset
        while (true) {
            if (v and 0x7FL.inv() == 0L) { out[pos++] = v.toByte(); return pos }
            out[pos++] = ((v.toInt() and 0x7F) or 0x80).toByte(); v = v ushr 7
        }
    }

    fun writeVarint(value: Long): ByteArray = ByteArray(varintSize(value)).also { writeVarint(value, it, 0) }

    /** 安全读取最多 10 字节 64 位 varint；截断、超长或第 10 字节溢出返回 `null`。 */
    fun readVarint(bytes: ByteArray, offset: Int, limit: Int = bytes.size): VarintRead? {
        if (offset < 0 || limit > bytes.size || offset >= limit) return null
        var value = 0L; var shift = 0; var pos = offset; var count = 0
        while (count < 10) {
            if (pos >= limit) return null
            val b = bytes[pos++].toInt() and 0xFF
            if (count == 9 && b > 1) return null
            value = value or ((b.toLong() and 0x7FL) shl shift)
            if ((b and 0x80) == 0) return VarintRead(value, pos)
            shift += 7; count++
        }
        return null
    }

    fun readFixed32Le(bytes: ByteArray, offset: Int, limit: Int = bytes.size): Int? =
        if (offset < 0 || limit > bytes.size || limit - offset < 4) null
        else (bytes[offset].toInt() and 0xFF) or ((bytes[offset + 1].toInt() and 0xFF) shl 8) or
            ((bytes[offset + 2].toInt() and 0xFF) shl 16) or ((bytes[offset + 3].toInt() and 0xFF) shl 24)

    fun readFixed64Le(bytes: ByteArray, offset: Int, limit: Int = bytes.size): Long? {
        if (offset < 0 || limit > bytes.size || limit - offset < 8) return null
        var v = 0L
        for (i in 0 until 8) v = v or ((bytes[offset + i].toLong() and 0xFFL) shl (i * 8))
        return v
    }

    /** 严格校验并解码 UTF-8 切片；非法序列返回 `null`，绝不用 U+FFFD 掩盖畸形输入。 */
    fun decodeUtf8OrNull(bytes: ByteArray, start: Int = 0, end: Int = bytes.size): String? {
        if (start < 0 || end < start || end > bytes.size) return null
        val len = end - start
        if (len == 0) return ""
        var allAscii = true
        for (i in start until end) if (bytes[i] < 0) { allAscii = false; break }
        if (allAscii) return String(bytes, start, len, StandardCharsets.US_ASCII)
        return try {
            StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes, start, len)).toString()
        } catch (_: CharacterCodingException) { null }
    }

    /** 解码 packed varint 序列；任一元素截断/溢出返回 `null`。 */
    fun readPackedVarints(bytes: ByteArray, start: Int = 0, end: Int = bytes.size): LongArray? {
        if (start < 0 || end < start || end > bytes.size) return null
        if (start == end) return LongArray(0)
        var pos = start; var buf = LongArray(minOf(16, end - start)); var count = 0
        while (pos < end) {
            val read = readVarint(bytes, pos, end) ?: return null
            if (count == buf.size) buf = buf.copyOf(buf.size * 2)
            buf[count++] = read.value; pos = read.nextOffset
        }
        return if (count == buf.size) buf else buf.copyOf(count)
    }

    fun scanTopLevel(
        bytes: ByteArray, offset: Int = 0,
        length: Int = if (offset in 0..bytes.size) bytes.size - offset else -1, maxBytes: Int = DEFAULT_MAX_BYTES
    ): List<WireFieldSlice>? {
        if (!isValidBounds(bytes, offset, length, maxBytes)) return null
        if (length == 0) return emptyList()
        val slices = ArrayList<WireFieldSlice>()
        return if (visitFieldsInternal(bytes, offset, offset + length) { slices.add(it); true }) slices else null
    }

    inline fun forEachField(
        bytes: ByteArray, offset: Int = 0,
        length: Int = if (offset in 0..bytes.size) bytes.size - offset else -1,
        maxBytes: Int = DEFAULT_MAX_BYTES, crossinline visitor: (WireFieldSlice) -> Boolean
    ): Boolean {
        if (!isValidBounds(bytes, offset, length, maxBytes)) return false
        return length == 0 || visitFieldsInternal(bytes, offset, offset + length) { visitor(it) }
    }

    fun readLastUtf8Field(bytes: ByteArray, offset: Int, length: Int, fieldNumber: Int): String? {
        var value: String? = null
        forEachField(bytes, offset, length) { s -> if (s.isDelimited(fieldNumber)) value = s.utf8(bytes); true }
        return value
    }

    fun readLastVarintField(bytes: ByteArray, offset: Int, length: Int, fieldNumber: Int): Long? {
        var value: Long? = null
        forEachField(bytes, offset, length) { s -> if (s.isVarint(fieldNumber)) value = s.varintValue; true }
        return value
    }

    /** 零拷贝遍历嵌套 length-delimited 路径。 */
    fun forEachAtPath(bytes: ByteArray, offset: Int, length: Int, path: IntArray, depth: Int = 0, visitor: (WireFieldSlice) -> Unit) {
        val target = path[depth]
        forEachField(bytes, offset, length) { s ->
            if (s.isDelimited(target)) {
                if (depth == path.lastIndex) visitor(s) else forEachAtPath(bytes, s.payloadStart, s.payloadLength, path, depth + 1, visitor)
            }
            true
        }
    }

    /** Copy-on-change 重写嵌套 length-delimited 路径末级字段；无改动返回原 [bytes]（`===`）。 */
    fun rewriteAtPath(bytes: ByteArray, path: IntArray, leafField: Int, transform: (WireFieldSlice) -> WireRewriteAction): ByteArray {
        fun step(offset: Int, length: Int, depth: Int): ByteArray? = rewriteSubMessageOrNullIfKeep(bytes, offset, length) { s ->
            when {
                depth == path.size -> if (s.isDelimited(leafField)) transform(s) else WireRewriteAction.Keep
                s.isDelimited(path[depth]) -> step(s.payloadStart, s.payloadLength, depth + 1)
                    ?.let { WireRewriteAction.ReplaceLengthDelimited(s.fieldNumber, it) } ?: WireRewriteAction.Keep
                else -> WireRewriteAction.Keep
            }
        }
        return step(0, bytes.size, 0) ?: bytes
    }

    @PublishedApi internal fun isValidBounds(bytes: ByteArray, offset: Int, length: Int, maxBytes: Int): Boolean =
        offset >= 0 && length >= 0 && maxBytes >= 0 && length <= maxBytes && offset <= bytes.size - length

    @PublishedApi internal fun readValidTag(bytes: ByteArray, pos: Int, limit: Int): VarintRead? =
        readVarint(bytes, pos, limit)?.takeIf { it.value > 0L && (it.value ushr 32) == 0L && (it.value ushr 3) > 0L }

    @PublishedApi internal inline fun visitFieldsInternal(
        bytes: ByteArray, start: Int, limit: Int, visitor: (WireFieldSlice) -> Boolean
    ): Boolean {
        var pos = start
        while (pos < limit) {
            val rawStart = pos
            val tagRead = readValidTag(bytes, pos, limit) ?: return false
            val fieldNumber = (tagRead.value ushr 3).toInt(); val wireType = (tagRead.value and 7L).toInt()
            pos = tagRead.nextOffset
            val slice = when (wireType) {
                WIRE_TYPE_VARINT -> {
                    val v = readVarint(bytes, pos, limit) ?: return false; pos = v.nextOffset
                    WireFieldSlice(fieldNumber, wireType, rawStart, pos, tagRead.nextOffset, pos, v.value)
                }
                WIRE_TYPE_FIXED64 -> {
                    if (limit - pos < 8) return false; val ps = pos; pos += 8
                    WireFieldSlice(fieldNumber, wireType, rawStart, pos, ps, pos)
                }
                WIRE_TYPE_LENGTH_DELIMITED -> {
                    val lenRead = readVarint(bytes, pos, limit) ?: return false
                    val lenLong = lenRead.value; val ps = lenRead.nextOffset
                    if (lenLong < 0L || lenLong > (limit - ps).toLong()) return false
                    pos = ps + lenLong.toInt()
                    WireFieldSlice(fieldNumber, wireType, rawStart, pos, ps, pos, lenLong)
                }
                WIRE_TYPE_START_GROUP -> {
                    val ps = pos; val end = skipGroupBody(bytes, pos, limit, fieldNumber) ?: return false; pos = end.rawEnd
                    WireFieldSlice(fieldNumber, wireType, rawStart, pos, ps, end.payloadEnd)
                }
                WIRE_TYPE_FIXED32 -> {
                    if (limit - pos < 4) return false; val ps = pos; pos += 4
                    WireFieldSlice(fieldNumber, wireType, rawStart, pos, ps, pos)
                }
                else -> return false
            }
            if (!visitor(slice)) return true
        }
        return pos == limit
    }

    internal data class GroupBounds(val payloadEnd: Int, val rawEnd: Int)

    internal fun skipGroupBody(bytes: ByteArray, startPos: Int, limit: Int, initialFieldNumber: Int): GroupBounds? {
        val stack = IntArray(MAX_GROUP_DEPTH).also { it[0] = initialFieldNumber }
        var depth = 1; var pos = startPos
        while (pos < limit) {
            val tagStart = pos
            val tagRead = readValidTag(bytes, pos, limit) ?: return null
            val fieldNumber = (tagRead.value ushr 3).toInt(); val wireType = (tagRead.value and 7L).toInt()
            pos = tagRead.nextOffset
            when (wireType) {
                WIRE_TYPE_VARINT -> pos = (readVarint(bytes, pos, limit) ?: return null).nextOffset
                WIRE_TYPE_FIXED64 -> { if (limit - pos < 8) return null; pos += 8 }
                WIRE_TYPE_LENGTH_DELIMITED -> {
                    val lenRead = readVarint(bytes, pos, limit) ?: return null; pos = lenRead.nextOffset
                    if (lenRead.value < 0L || lenRead.value > (limit - pos).toLong()) return null
                    pos += lenRead.value.toInt()
                }
                WIRE_TYPE_START_GROUP -> { if (depth >= MAX_GROUP_DEPTH) return null; stack[depth++] = fieldNumber }
                WIRE_TYPE_END_GROUP -> {
                    if (depth <= 0 || stack[depth - 1] != fieldNumber) return null
                    if (--depth == 0) return GroupBounds(tagStart, pos)
                }
                WIRE_TYPE_FIXED32 -> { if (limit - pos < 4) return null; pos += 4 }
                else -> return null
            }
        }
        return null
    }

    fun rewriteFields(bytes: ByteArray, maxBytes: Int = DEFAULT_MAX_BYTES, transform: (WireFieldSlice) -> WireRewriteAction): ByteArray =
        rewriteFieldsOrNull(bytes, maxBytes, transform) ?: bytes

    fun rewriteFieldsOrNull(bytes: ByteArray, maxBytes: Int = DEFAULT_MAX_BYTES, transform: (WireFieldSlice) -> WireRewriteAction): ByteArray? {
        if (bytes.size > maxBytes) return null
        if (bytes.isEmpty()) return bytes
        val slices = scanTopLevel(bytes, 0, bytes.size, maxBytes) ?: return null
        return rewriteSlicesToBufOrNull(bytes, 0, bytes.size, slices, transform)?.toByteArray() ?: bytes
    }

    fun rewriteSubMessageOrNullIfKeep(
        bytes: ByteArray, offset: Int, length: Int, maxBytes: Int = DEFAULT_MAX_BYTES,
        onMalformed: () -> ByteArray? = { null }, transform: (WireFieldSlice) -> WireRewriteAction
    ): ByteArray? {
        if (!isValidBounds(bytes, offset, length, maxBytes)) return onMalformed()
        if (length == 0) return null
        val slices = scanTopLevel(bytes, offset, length, maxBytes) ?: return onMalformed()
        return rewriteSlicesToBufOrNull(bytes, offset, length, slices, transform)?.toByteArray()
    }

    private fun rewriteSlicesToBufOrNull(
        bytes: ByteArray, offset: Int, length: Int, slices: List<WireFieldSlice>, transform: (WireFieldSlice) -> WireRewriteAction
    ): ByteBuf? {
        var out: ByteBuf? = null
        fun ensureOut(s: WireFieldSlice) = out ?: ByteBuf(length).apply { write(bytes, offset, s.rawStart - offset); out = this }
        for (slice in slices) when (val action = transform(slice)) {
            WireRewriteAction.Keep -> out?.write(bytes, slice.rawStart, slice.rawLength)
            WireRewriteAction.Drop -> ensureOut(slice)
            is WireRewriteAction.ReplaceRaw -> ensureOut(slice).write(action.newRawBytes, 0, action.newRawBytes.size)
            is WireRewriteAction.ReplaceLengthDelimited -> {
                require(action.fieldNumber in 1..MAX_FIELD_NUMBER) { "Invalid fieldNumber: ${action.fieldNumber}" }
                ensureOut(slice).writeLengthDelimited(action.fieldNumber, action.newPayloadBytes)
            }
        }
        return out
    }

    internal class ByteBuf(initialCapacity: Int = 64) {
        private var buf = ByteArray(maxOf(16, initialCapacity)); private var size = 0
        fun write(src: ByteArray, srcPos: Int, len: Int) { if (len > 0) { ensure(len); System.arraycopy(src, srcPos, buf, size, len); size += len } }
        fun writeVarint(value: Long) { val n = varintSize(value); ensure(n); size = writeVarint(value, buf, size) }
        fun writeLengthDelimited(fieldNumber: Int, payload: ByteArray, offset: Int = 0, length: Int = payload.size) {
            writeVarint(makeTag(fieldNumber, WIRE_TYPE_LENGTH_DELIMITED)); writeVarint(length.toLong()); write(payload, offset, length)
        }
        fun writeVarintField(fieldNumber: Int, value: Long) { writeVarint(makeTag(fieldNumber, WIRE_TYPE_VARINT)); writeVarint(value) }
        fun toByteArray(): ByteArray = buf.copyOf(size)
        private fun ensure(extra: Int) { val req = size + extra; if (req > buf.size) buf = buf.copyOf(maxOf(buf.size * 2, req)) }
    }
}

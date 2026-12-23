// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.plugin.sandbox

import com.Bilibili_Innocent_Lab.xposedmodule.plugin.container.BilpPackageBudgets
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.payload.SecurePayloadStore
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.util.zip.ZipFile

/**
 * 轻量只读 DEX `string_ids` 常量探测工具（纯 JVM，零外部依赖）：
 * - 用于检查 `.bilp` 内 DEX 是否声明了可共享运行时协议标记（如 `bilab.shared_runtime.onnxruntime.v1`），
 *   确保旧版未适配共享父 ClassLoader 的历史包继续走隔离回退路径，避免 ART `UnsatisfiedLinkError`；
 * - 严格受体积上界保护，面对截断、损坏或测试占位 DEX 一律安全返回 `false`。
 */
internal object DexStringInspector {

    private const val DEX_HEADER_MIN_SIZE = 112
    private const val ENDIAN_CONSTANT = 0x1234_5678
    private const val STRING_IDS_SIZE_OFF = 56
    private const val STRING_IDS_OFF_OFF = 60

    fun containsString(dexBytes: ByteArray, target: String): Boolean {
        if (target.isEmpty() || dexBytes.size < DEX_HEADER_MIN_SIZE) return false
        if (dexBytes.size > BilpPackageBudgets.MAX_DEX_ENTRY_BYTES) return false
        if (!isValidDexHeader(dexBytes)) return false

        val header = ByteBuffer.wrap(dexBytes, 0, DEX_HEADER_MIN_SIZE).order(ByteOrder.LITTLE_ENDIAN)
        val fileSize = header.getInt(32)
        val headerSize = header.getInt(36)
        val endianTag = header.getInt(40)
        if (endianTag != ENDIAN_CONSTANT || headerSize < DEX_HEADER_MIN_SIZE) return false
        if (fileSize < DEX_HEADER_MIN_SIZE || fileSize > dexBytes.size) return false

        val stringIdsSize = header.getInt(STRING_IDS_SIZE_OFF)
        val stringIdsOff = header.getInt(STRING_IDS_OFF_OFF)
        if (stringIdsSize <= 0 || stringIdsOff < headerSize) return false
        val tableEnd = stringIdsOff.toLong() + stringIdsSize.toLong() * 4L
        if (tableEnd > dexBytes.size.toLong()) return false

        val targetUtf8 = target.toByteArray(Charsets.UTF_8)
        val targetUtf16Len = target.length
        val idBuf = ByteBuffer.wrap(dexBytes, stringIdsOff, stringIdsSize * 4).order(ByteOrder.LITTLE_ENDIAN)

        for (i in 0 until stringIdsSize) {
            val dataOff = idBuf.getInt(stringIdsOff + i * 4)
            if (dataOff < headerSize || dataOff >= dexBytes.size) continue
            if (matchesMutf8String(dexBytes, dataOff, targetUtf16Len, targetUtf8)) {
                return true
            }
        }
        return false
    }

    fun containsString(dexFiles: List<File>, target: String): Boolean {
        if (target.isEmpty()) return false
        for (file in dexFiles) {
            if (!SecurePayloadStore.isSafeRegularFile(file)) continue
            val len = file.length()
            if (len < DEX_HEADER_MIN_SIZE || len > BilpPackageBudgets.MAX_DEX_ENTRY_BYTES.toLong()) continue
            val bytes = runCatching { Files.readAllBytes(file.toPath()) }.getOrNull() ?: continue
            if (containsString(bytes, target)) return true
        }
        return false
    }

    fun containsStringInZip(
        packageFile: File,
        dexEntryNames: Collection<String>,
        target: String
    ): Boolean {
        if (target.isEmpty() || dexEntryNames.isEmpty()) return false
        if (!SecurePayloadStore.isSafeRegularFile(packageFile)) return false
        return runCatching {
            ZipFile(packageFile).use { zip ->
                var totalRead = 0L
                val maxTotal = BilpPackageBudgets.MAX_DEX_ENTRY_BYTES.toLong() * 2L
                for (name in dexEntryNames) {
                    val entry = zip.getEntry(name) ?: continue
                    if (entry.isDirectory) continue
                    val remaining = maxTotal - totalRead
                    if (remaining < DEX_HEADER_MIN_SIZE) break
                    val cap = minOf(remaining, BilpPackageBudgets.MAX_DEX_ENTRY_BYTES.toLong())
                    val bytes = zip.getInputStream(entry).use { readBounded(it, cap) } ?: continue
                    totalRead += bytes.size.toLong()
                    if (containsString(bytes, target)) return@use true
                }
                false
            }
        }.getOrDefault(false)
    }

    fun containsString(dexBuffers: Array<ByteBuffer>, target: String): Boolean {
        if (target.isEmpty()) return false
        for (buf in dexBuffers) {
            val dup = buf.duplicate()
            val rem = dup.remaining()
            if (rem < DEX_HEADER_MIN_SIZE || rem > BilpPackageBudgets.MAX_DEX_ENTRY_BYTES) continue
            val bytes = ByteArray(rem)
            dup.get(bytes)
            if (containsString(bytes, target)) return true
        }
        return false
    }

    private fun isValidDexHeader(bytes: ByteArray): Boolean {
        if (bytes[0] != 'd'.code.toByte() ||
            bytes[1] != 'e'.code.toByte() ||
            bytes[2] != 'x'.code.toByte() ||
            bytes[3] != '\n'.code.toByte() ||
            bytes[7] != 0.toByte()
        ) {
            return false
        }
        for (idx in 4..6) {
            val ch = bytes[idx].toInt() and 0xFF
            if (ch < '0'.code || ch > '9'.code) return false
        }
        return true
    }

    private fun matchesMutf8String(
        dexBytes: ByteArray,
        startOffset: Int,
        expectedUtf16Len: Int,
        expectedBytes: ByteArray
    ): Boolean {
        var cursor = startOffset
        var utf16Len = 0
        var shift = 0
        while (true) {
            if (cursor >= dexBytes.size || shift > 28) return false
            val b = dexBytes[cursor++].toInt() and 0xFF
            utf16Len = utf16Len or ((b and 0x7F) shl shift)
            if ((b and 0x80) == 0) break
            shift += 7
        }
        if (utf16Len != expectedUtf16Len) return false
        if (cursor + expectedBytes.size >= dexBytes.size) return false
        for (i in expectedBytes.indices) {
            if (dexBytes[cursor + i] != expectedBytes[i]) return false
        }
        return dexBytes[cursor + expectedBytes.size] == 0.toByte()
    }

    private fun readBounded(input: InputStream, maxBytes: Long): ByteArray? {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(8192)
        var total = 0L
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            if (n == 0) continue
            total += n.toLong()
            if (total > maxBytes) return null
            out.write(buf, 0, n)
        }
        return out.toByteArray()
    }
}

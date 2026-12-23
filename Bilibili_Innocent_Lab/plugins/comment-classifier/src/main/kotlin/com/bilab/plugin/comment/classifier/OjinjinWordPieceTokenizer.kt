// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.bilab.plugin.comment.classifier

import java.io.BufferedReader
import java.io.File
import java.io.FileInputStream
import java.io.InputStreamReader
import java.nio.charset.StandardCharsets
import java.text.Normalizer
import java.util.Locale

/**
 * Minimal BERT Chinese WordPiece tokenizer aligned 1:1 with `ojinjinnet.infer.WordPieceTokenizer`,
 * implementing Head+Tail truncation (`head_len = 140`, `max_len = 192`).
 */
internal class OjinjinWordPieceTokenizer(vocabFile: File) {

    private val vocab = HashMap<String, Int>(16384)
    // Most Chinese comments consist of single BMP ideographs. Avoid a String allocation per lookup.
    private val commonHanIds = IntArray(0x9FFF - 0x4E00 + 1) { -1 }
    val padId: Int
    val unkId: Int
    private val clsId: Int
    private val sepId: Int

    private val cacheLock = Any()
    private val wordpieceCache = object : LinkedHashMap<String, IntArray>(1024, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, IntArray>?): Boolean =
            size > WORDPIECE_CACHE_LIMIT
    }

    init {
        BufferedReader(InputStreamReader(FileInputStream(vocabFile), StandardCharsets.UTF_8)).use { reader ->
            var idx = 0
            while (true) {
                val line = reader.readLine() ?: break
                vocab[line] = idx
                if (line.length == 1 && line[0].code in 0x4E00..0x9FFF) {
                    commonHanIds[line[0].code - 0x4E00] = idx
                }
                idx++
            }
        }
        padId = vocab["[PAD]"] ?: 0
        unkId = vocab["[UNK]"] ?: 100
        clsId = vocab["[CLS]"] ?: 101
        sepId = vocab["[SEP]"] ?: 102
    }

    fun encode(text: String, maxLen: Int = 192, headLen: Int = 140): LongArray {
        val ids = ArrayList<Int>(minOf(maxLen, text.length + 8))
        val raw = StringBuilder()

        fun flushRaw() {
            if (raw.isEmpty()) return
            val norm = stripAccents(raw.toString().lowercase(Locale.ROOT))
            raw.setLength(0)
            var start = 0
            for (i in 0 until norm.length) {
                if (isPunctuation(norm[i])) {
                    if (i > start) appendWordpiece(norm.substring(start, i), ids)
                    appendWordpiece(norm.substring(i, i + 1), ids)
                    start = i + 1
                }
            }
            if (start < norm.length) appendWordpiece(norm.substring(start), ids)
        }

        var offset = 0
        while (offset < text.length) {
            val cp = text.codePointAt(offset)
            val step = Character.charCount(cp)
            when {
                cp in 0x4E00..0x9FFF -> {
                    flushRaw()
                    val id = commonHanIds[cp - 0x4E00]
                    ids.add(if (id >= 0) id else unkId)
                }
                cp == 0 || cp == 0xFFFD || isControl(cp) -> Unit
                isWhitespace(cp) -> flushRaw()
                isOtherChineseChar(cp) -> {
                    flushRaw()
                    val s = String(Character.toChars(cp))
                    ids.add(vocab[s] ?: unkId)
                }
                else -> raw.appendCodePoint(cp)
            }
            offset += step
        }
        flushRaw()

        val bodyBudget = maxLen - 2
        val bodyCount = ids.size
        if (bodyCount > bodyBudget) {
            val clampedHead = headLen.coerceIn(0, bodyBudget)
            val tailLen = bodyBudget - clampedHead
            val out = LongArray(bodyBudget + 2)
            out[0] = clsId.toLong()
            for (i in 0 until clampedHead) out[i + 1] = ids[i].toLong()
            val tailStart = bodyCount - tailLen
            for (i in 0 until tailLen) out[1 + clampedHead + i] = ids[tailStart + i].toLong()
            out[out.lastIndex] = sepId.toLong()
            return out
        }

        val out = LongArray(bodyCount + 2)
        out[0] = clsId.toLong()
        for (i in 0 until bodyCount) out[i + 1] = ids[i].toLong()
        out[out.lastIndex] = sepId.toLong()
        return out
    }

    private fun appendWordpiece(token: String, out: MutableList<Int>) {
        if (token.isEmpty()) return
        val cached = synchronized(cacheLock) { wordpieceCache[token] }
        if (cached != null) {
            for (id in cached) out.add(id)
            return
        }
        val computed = computeWordpiece(token)
        synchronized(cacheLock) {
            wordpieceCache[token] = computed
        }
        for (id in computed) out.add(id)
    }

    private fun computeWordpiece(token: String): IntArray {
        if (token.length > 100) return intArrayOf(unkId)
        val subIds = ArrayList<Int>(4)
        var start = 0
        val n = token.length
        while (start < n) {
            var end = n
            var found = -1
            while (start < end) {
                val sub = if (start == 0) token.substring(start, end) else "##" + token.substring(start, end)
                val tid = vocab[sub]
                if (tid != null) {
                    found = tid
                    break
                }
                end--
            }
            if (found < 0) return intArrayOf(unkId)
            subIds.add(found)
            start = end
        }
        return subIds.toIntArray()
    }

    companion object {
        private const val WORDPIECE_CACHE_LIMIT = 8192

        private fun isWhitespace(cp: Int): Boolean =
            cp == ' '.code || cp == '\t'.code || cp == '\n'.code || cp == '\r'.code ||
                Character.getType(cp) == Character.SPACE_SEPARATOR.toInt()

        private fun isControl(cp: Int): Boolean {
            if (cp == '\t'.code || cp == '\n'.code || cp == '\r'.code) return false
            val t = Character.getType(cp)
            return t == Character.CONTROL.toInt() || t == Character.FORMAT.toInt()
        }

        private fun isPunctuation(ch: Char): Boolean {
            val cp = ch.code
            if (cp in 33..47 || cp in 58..64 || cp in 91..96 || cp in 123..126) return true
            val t = Character.getType(ch)
            return t == Character.CONNECTOR_PUNCTUATION.toInt() ||
                t == Character.DASH_PUNCTUATION.toInt() ||
                t == Character.START_PUNCTUATION.toInt() ||
                t == Character.END_PUNCTUATION.toInt() ||
                t == Character.INITIAL_QUOTE_PUNCTUATION.toInt() ||
                t == Character.FINAL_QUOTE_PUNCTUATION.toInt() ||
                t == Character.OTHER_PUNCTUATION.toInt()
        }

        private fun isOtherChineseChar(cp: Int): Boolean =
            cp in 0x3400..0x4DBF ||
                cp in 0x20000..0x2A6DF ||
                cp in 0x2A700..0x2B73F ||
                cp in 0x2B740..0x2B81F ||
                cp in 0x2B820..0x2CEAF ||
                cp in 0xF900..0xFAFF ||
                cp in 0x2F800..0x2FA1F

        private fun stripAccents(text: String): String {
            val nfd = Normalizer.normalize(text, Normalizer.Form.NFD)
            val sb = StringBuilder(nfd.length)
            for (i in 0 until nfd.length) {
                val ch = nfd[i]
                if (Character.getType(ch) != Character.NON_SPACING_MARK.toInt()) {
                    sb.append(ch)
                }
            }
            return sb.toString()
        }
    }
}

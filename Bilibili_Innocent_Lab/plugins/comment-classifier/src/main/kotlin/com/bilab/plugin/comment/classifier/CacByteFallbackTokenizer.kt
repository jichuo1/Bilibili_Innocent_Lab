// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.bilab.plugin.comment.classifier

import org.json.JSONObject
import java.io.BufferedReader
import java.io.File
import java.io.FileInputStream
import java.io.InputStreamReader
import java.nio.charset.StandardCharsets
import java.text.Normalizer
import java.util.Locale

/**
 * WordPiece + UTF-8 Byte-Fallback tokenizer aligned 1:1 with
 * `MeguvizCAC/meguviz_cac/v03_tokenizer.py` and `verify_onnx.py`.
 *
 * When [byteFallback] is true (`MeguvizCAC v0.3-Loop`), any out-of-vocabulary character/byte
 * maps cleanly into `[byteOffset, byteOffset + 255]` so `[UNK]` count stays strictly zero.
 */
internal class CacByteFallbackTokenizer private constructor(
    private val vocab: Map<String, Int>,
    private val lowercase: Boolean,
    val byteFallback: Boolean,
    val byteOffset: Int
) {
    val padId: Int = vocab["[PAD]"] ?: 0
    val unkId: Int = vocab["[UNK]"] ?: 100
    private val clsId: Int = vocab["[CLS]"] ?: 101
    private val sepId: Int = vocab["[SEP]"] ?: 102

    fun encodeIds(
        text: String,
        maxLen: Int = DEFAULT_MAX_LEN,
        headChars: Int = DEFAULT_HEAD_CHARS,
        tailChars: Int = DEFAULT_TAIL_CHARS
    ): LongArray {
        val budget = (maxLen - 1).coerceAtLeast(1)
        val ids = ArrayList<Int>(minOf(maxLen, text.length + 8))
        ids += clsId

        val prepared = prepareText(text, maxLen = maxLen, headChars = headChars, tailChars = tailChars)
        for (tok in basicTokenize(prepared)) {
            if (ids.size >= budget) break
            val wholeId = vocab[tok]
            if (wholeId != null) {
                ids += wholeId
                continue
            }

            if (byteFallback) {
                var start = 0
                var subwordCont = false
                while (start < tok.length && ids.size < budget) {
                    var end = tok.length
                    var foundId: Int? = null
                    while (start < end) {
                        val sub = if (subwordCont) "##" + tok.substring(start, end) else tok.substring(start, end)
                        val tid = vocab[sub]
                        if (tid != null) {
                            foundId = tid
                            break
                        }
                        // Backtrack by whole Unicode code point so surrogate pairs are never split.
                        val prevCp = tok.codePointBefore(end)
                        end -= Character.charCount(prevCp)
                    }
                    if (foundId != null) {
                        ids += foundId
                        start = end
                        subwordCont = true
                    } else {
                        val cp = tok.codePointAt(start)
                        val cpChars = Character.charCount(cp)
                        val utf8 = tok.substring(start, start + cpChars).toByteArray(StandardCharsets.UTF_8)
                        if (ids.size + utf8.size > budget) {
                            while (ids.size > budget) ids.removeAt(ids.lastIndex)
                            start = tok.length
                            break
                        }
                        for (b in utf8) {
                            ids += (byteOffset + (b.toInt() and 0xFF))
                        }
                        start += cpChars
                        subwordCont = false
                    }
                }
            } else {
                var start = 0
                val subTokens = ArrayList<Int>(4)
                var bad = false
                while (start < tok.length) {
                    var end = tok.length
                    var foundId: Int? = null
                    while (start < end) {
                        val sub = if (start > 0) "##" + tok.substring(start, end) else tok.substring(start, end)
                        val tid = vocab[sub]
                        if (tid != null) {
                            foundId = tid
                            break
                        }
                        val prevCp = tok.codePointBefore(end)
                        end -= Character.charCount(prevCp)
                    }
                    if (foundId == null) {
                        bad = true
                        break
                    }
                    subTokens += foundId
                    start = end
                }
                if (bad) {
                    ids += unkId
                } else {
                    for (tid in subTokens) {
                        if (ids.size >= budget) break
                        ids += tid
                    }
                }
            }
        }

        val capped = minOf(ids.size, budget)
        val out = LongArray(capped + 1)
        for (i in 0 until capped) {
            out[i] = ids[i].toLong()
        }
        out[capped] = sepId.toLong()
        return out
    }

    private fun basicTokenize(preparedText: String): List<String> {
        val text = if (lowercase) preparedText.lowercase(Locale.ROOT) else preparedText
        val out = ArrayList<String>(text.length / 2 + 4)
        val current = StringBuilder()

        fun flush() {
            if (current.isNotEmpty()) {
                out += current.toString()
                current.setLength(0)
            }
        }

        var offset = 0
        while (offset < text.length) {
            val cp = text.codePointAt(offset)
            val charLen = Character.charCount(cp)
            when {
                isControl(cp) -> Unit
                isCjk(cp) || isPunct(cp) -> {
                    flush()
                    out += String(Character.toChars(cp))
                }
                Character.isWhitespace(cp) -> flush()
                else -> current.appendCodePoint(cp)
            }
            offset += charLen
        }
        flush()
        return out
    }

    companion object {
        const val DEFAULT_MAX_LEN = 192
        const val DEFAULT_HEAD_CHARS = 140
        const val DEFAULT_TAIL_CHARS = 50
        const val BASE_VOCAB_SIZE = 21128

        fun load(
            modelDir: File,
            byteFallback: Boolean,
            defaultLowercase: Boolean = false,
            byteOffset: Int = BASE_VOCAB_SIZE
        ): CacByteFallbackTokenizer {
            var lowercase = defaultLowercase
            val vocab = HashMap<String, Int>(24576)
            val tokenizerJson = File(modelDir, "tokenizer.json").takeIf { it.isFile }
                ?: modelDir.listFiles()?.firstOrNull {
                    it.isFile && it.name.lowercase(Locale.ROOT).let { n -> n.endsWith(".json") && ("wp" in n || "tokenizer" in n) }
                }
            if (tokenizerJson != null && tokenizerJson.isFile) {
                val obj = JSONObject(tokenizerJson.readText(StandardCharsets.UTF_8))
                val modelObj = obj.optJSONObject("model")
                val vocabObj = modelObj?.optJSONObject("vocab")
                if (vocabObj != null) {
                    val keys = vocabObj.keys()
                    while (keys.hasNext()) {
                        val tok = keys.next()
                        vocab[tok] = vocabObj.getInt(tok)
                    }
                }
                val normObj = obj.optJSONObject("normalizer")
                if (normObj != null && normObj.has("lowercase")) {
                    lowercase = normObj.optBoolean("lowercase", lowercase)
                }
            }
            if (vocab.isEmpty()) {
                val vocabTxt = File(modelDir, "vocab.txt")
                require(vocabTxt.isFile) { "Missing tokenizer.json and vocab.txt in $modelDir" }
                BufferedReader(InputStreamReader(FileInputStream(vocabTxt), StandardCharsets.UTF_8)).use { reader ->
                    var idx = 0
                    while (true) {
                        val tok = reader.readLine() ?: break
                        if (tok.isNotEmpty() || idx < BASE_VOCAB_SIZE) {
                            vocab[tok] = idx
                        }
                        idx++
                    }
                }
            }
            return CacByteFallbackTokenizer(
                vocab = vocab,
                lowercase = lowercase,
                byteFallback = byteFallback,
                byteOffset = byteOffset
            )
        }

        fun prepareText(
            text: String,
            maxLen: Int = DEFAULT_MAX_LEN,
            headChars: Int = DEFAULT_HEAD_CHARS,
            tailChars: Int = DEFAULT_TAIL_CHARS
        ): String {
            val norm = Normalizer.normalize(text, Normalizer.Form.NFKC)
            val collapsed = StringBuilder(norm.length)
            var inSpace = true
            var i = 0
            while (i < norm.length) {
                val cp = norm.codePointAt(i)
                val step = Character.charCount(cp)
                if (Character.isWhitespace(cp)) {
                    if (!inSpace) {
                        collapsed.append(' ')
                        inSpace = true
                    }
                } else {
                    collapsed.appendCodePoint(cp)
                    inSpace = false
                }
                i += step
            }
            if (collapsed.isNotEmpty() && collapsed[collapsed.lastIndex] == ' ') {
                collapsed.setLength(collapsed.length - 1)
            }
            val joined = collapsed.toString()
            if (joined.length > maxLen && headChars > 0 && tailChars > 0 && headChars + tailChars < joined.length) {
                return joined.substring(0, headChars) + " " + joined.substring(joined.length - tailChars)
            }
            return joined
        }

        fun packLengthBuckets(
            lengths: IntArray,
            maxBatch: Int = 32,
            boundaries: IntArray = intArrayOf(32, 64, 128, 192)
        ): List<IntArray> {
            if (lengths.isEmpty()) return emptyList()
            require(maxBatch > 0) { "maxBatch must be positive" }
            val sortedBounds = boundaries.sortedArray()
            val numBuckets = sortedBounds.size + 1
            val buckets = Array(numBuckets) { ArrayList<Int>() }
            for (idx in lengths.indices) {
                val len = lengths[idx]
                var placed = false
                for (bIdx in sortedBounds.indices) {
                    if (len <= sortedBounds[bIdx]) {
                        buckets[bIdx] += idx
                        placed = true
                        break
                    }
                }
                if (!placed) buckets[numBuckets - 1] += idx
            }
            val out = ArrayList<IntArray>()
            for (bucket in buckets) {
                if (bucket.isEmpty()) continue
                bucket.sortBy { lengths[it] }
                var start = 0
                while (start < bucket.size) {
                    val end = minOf(start + maxBatch, bucket.size)
                    out += IntArray(end - start) { bucket[start + it] }
                    start = end
                }
            }
            return out
        }

        private fun isPunct(cp: Int): Boolean {
            if (cp in 33..47 || cp in 58..64 || cp in 91..96 || cp in 123..126) return true
            val t = Character.getType(cp)
            return t == Character.CONNECTOR_PUNCTUATION.toInt() ||
                t == Character.DASH_PUNCTUATION.toInt() ||
                t == Character.START_PUNCTUATION.toInt() ||
                t == Character.END_PUNCTUATION.toInt() ||
                t == Character.INITIAL_QUOTE_PUNCTUATION.toInt() ||
                t == Character.FINAL_QUOTE_PUNCTUATION.toInt() ||
                t == Character.OTHER_PUNCTUATION.toInt()
        }

        private fun isCjk(cp: Int): Boolean =
            cp in 0x4E00..0x9FFF ||
                cp in 0x3400..0x4DBF ||
                cp in 0x20000..0x2A6DF ||
                cp in 0xF900..0xFAFF

        private fun isControl(cp: Int): Boolean {
            if (cp == '\t'.code || cp == '\n'.code || cp == '\r'.code) return false
            val t = Character.getType(cp)
            return t == Character.CONTROL.toInt() ||
                t == Character.FORMAT.toInt() ||
                t == Character.SURROGATE.toInt() ||
                t == Character.PRIVATE_USE.toInt()
        }
    }
}

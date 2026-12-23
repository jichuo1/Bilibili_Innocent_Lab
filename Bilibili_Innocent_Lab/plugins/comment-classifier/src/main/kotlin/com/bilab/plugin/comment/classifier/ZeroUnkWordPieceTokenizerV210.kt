// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.bilab.plugin.comment.classifier

import org.json.JSONObject
import java.io.File
import java.nio.charset.StandardCharsets
import java.text.Normalizer
import java.util.Locale

/**
 * Pure-Kotlin Zero-`[UNK]` WordPiece + 64 Explicit Symbols + 256 UTF-8 Byte Fallback tokenizer,
 * aligned 1:1 with `meguviz_cac/v210_apex_prism_v2.py` (`bili_zero_unk_wp_v210.json`).
 *
 * Returns exact Unicode code-point offsets `(startCp, endCp)` matching Python/Rust `str` indexing
 * so surrogate pairs (astral emojis & math symbols) never shift token-aligned sidecar features.
 */
internal class ZeroUnkWordPieceTokenizerV210(tokenizerJsonFile: File) {

    data class Encoding(
        val ids: IntArray,
        /** Packed `[startCp0, endCp0, startCp1, endCp1, ...]` in Unicode code-point coordinates. */
        val offsets: IntArray
    )

    private data class AddedToken(val content: String, val codePoints: IntArray, val id: Int)
    private data class NormUnit(val cp: Int, val origStartCp: Int, val origEndCp: Int)
    private data class PreToken(val normCps: IntArray, val origStartCps: IntArray, val origEndCps: IntArray)

    val vocabSize: Int
    val padId: Int
    val bosId: Int
    val eosId: Int
    val maskId: Int
    val unkId: Int
    val byteOffset: Int

    private val continuingPrefix: String
    private val maxInputCharsPerWord: Int
    private val cleanText: Boolean
    private val handleChineseChars: Boolean
    private val lowercase: Boolean
    private val stripAccents: Boolean

    private val vocab: HashMap<String, Int>
    private val bmpSingleCpToId: IntArray
    private val singleCpToId: HashMap<Int, Int>
    private val addedTokens: List<AddedToken>
    private val addedAsciiFirst: BooleanArray
    private val addedNonAsciiFirst: HashSet<Int>?

    init {
        val root = JSONObject(tokenizerJsonFile.readText(StandardCharsets.UTF_8))
        val model = root.getJSONObject("model")
        continuingPrefix = model.optString("continuing_subword_prefix", "##")
        maxInputCharsPerWord = model.optInt("max_input_chars_per_word", 100)

        val norm = root.optJSONObject("normalizer")
        cleanText = norm?.optBoolean("clean_text", true) ?: true
        handleChineseChars = norm?.optBoolean("handle_chinese_chars", true) ?: true
        lowercase = norm?.optBoolean("lowercase", true) ?: true
        // HuggingFace BertNormalizer: when strip_accents is null, defaults to lowercase!
        stripAccents = if (norm != null && !norm.isNull("strip_accents")) {
            norm.optBoolean("strip_accents", lowercase)
        } else {
            lowercase
        }

        val vocabObj = model.getJSONObject("vocab")
        val map = HashMap<String, Int>(vocabObj.length() * 2)
        val keys = vocabObj.keys()
        while (keys.hasNext()) {
            val k = keys.next()
            map[k] = vocabObj.getInt(k)
        }

        val addedList = ArrayList<AddedToken>()
        val addedArr = root.optJSONArray("added_tokens")
        if (addedArr != null) {
            for (i in 0 until addedArr.length()) {
                val obj = addedArr.getJSONObject(i)
                val content = obj.getString("content")
                val id = obj.getInt("id")
                map.putIfAbsent(content, id)
                addedList += AddedToken(content, stringToCodePoints(content), id)
            }
        }
        // Longest added token first to match HuggingFace Aho-Corasick left-longest priority.
        addedList.sortByDescending { it.codePoints.size }
        addedTokens = addedList
        val asciiMask = BooleanArray(128)
        var nonAsciiSet: HashSet<Int>? = null
        for (at in addedList) {
            if (at.codePoints.isNotEmpty()) {
                val first = at.codePoints[0]
                if (first in 0..127) {
                    asciiMask[first] = true
                } else {
                    val s = nonAsciiSet ?: HashSet<Int>().also { nonAsciiSet = it }
                    s.add(first)
                }
            }
        }
        addedAsciiFirst = asciiMask
        addedNonAsciiFirst = nonAsciiSet
        vocab = map
        vocabSize = map.size

        padId = map["[PAD]"] ?: map["<PAD>"] ?: 0
        bosId = map["[CLS]"] ?: map["<BOS>"] ?: 1
        eosId = map["[SEP]"] ?: map["<EOS>"] ?: 2
        maskId = map["[MASK]"] ?: map["<SEP>"] ?: 3
        unkId = map["[UNK]"] ?: map["<UNK>"] ?: 7
        byteOffset = map["<0x00>"] ?: error("Tokenizer ${tokenizerJsonFile.name} missing '<0x00>' byte fallback token")

        val charMap = HashMap<Int, Int>(4096)
        val bmpCharMap = IntArray(65536) { -1 }
        for ((tok, tid) in map) {
            if (tid < byteOffset && tid != unkId && tok.codePointCount(0, tok.length) == 1) {
                val cp = tok.codePointAt(0)
                charMap[cp] = tid
                if (cp in 0..0xFFFF) bmpCharMap[cp] = tid
            }
        }
        singleCpToId = charMap
        bmpSingleCpToId = bmpCharMap
    }

    fun encodeWithOffsets(text: String): Encoding {
        if (text.isEmpty()) return Encoding(IntArray(0), IntArray(0))
        val cps = stringToCodePoints(text)
        val n = cps.size
        val outIds = IntArrayList(n + 8)
        val outOffs = IntArrayList((n + 8) * 2)

        var segStart = 0
        var i = 0
        while (i < n) {
            val matched = matchAddedTokenAt(cps, i)
            if (matched != null) {
                if (i > segStart) {
                    encodeSegment(cps, segStart, i, outIds, outOffs)
                }
                outIds.add(matched.id)
                outOffs.add(i)
                outOffs.add(i + matched.codePoints.size)
                i += matched.codePoints.size
                segStart = i
            } else {
                i++
            }
        }
        if (segStart < n) {
            encodeSegment(cps, segStart, n, outIds, outOffs)
        }
        return Encoding(outIds.toIntArray(), outOffs.toIntArray())
    }

    fun encode(text: String): IntArray = encodeWithOffsets(text).ids

    private fun matchAddedTokenAt(cps: IntArray, pos: Int): AddedToken? {
        if (addedTokens.isEmpty()) return null
        val first = cps[pos]
        if (first in 0..127) {
            if (!addedAsciiFirst[first]) return null
        } else {
            val nonAscii = addedNonAsciiFirst ?: return null
            if (first !in nonAscii) return null
        }
        for (at in addedTokens) {
            val pat = at.codePoints
            val len = pat.size
            if (pos + len > cps.size || pat[0] != first) continue
            var ok = true
            for (k in 1 until len) {
                if (cps[pos + k] != pat[k]) {
                    ok = false
                    break
                }
            }
            if (ok) return at
        }
        return null
    }

    private fun encodeSegment(
        cps: IntArray,
        start: Int,
        end: Int,
        outIds: IntArrayList,
        outOffs: IntArrayList
    ) {
        val units = normalizeBert(cps, start, end)
        if (units.isEmpty()) return
        val preTokens = preTokenizeBert(units)
        for (pt in preTokens) {
            wordPieceWithZeroUnk(cps, pt, outIds, outOffs)
        }
    }

    private fun normalizeBert(cps: IntArray, start: Int, end: Int): ArrayList<NormUnit> {
        val out = ArrayList<NormUnit>((end - start) + 8)
        for (idx in start until end) {
            val cp = cps[idx]
            if (cleanText) {
                if (cp == 0 || cp == 0xFFFD || isBertControl(cp)) {
                    continue
                }
                if (isBertWhitespace(cp)) {
                    out += NormUnit(' '.code, idx, idx + 1)
                    continue
                }
            }
            if (cp in 0x20..0x7E) {
                val outCp = if (lowercase && cp in 'A'.code..'Z'.code) cp + 32 else cp
                out += NormUnit(outCp, idx, idx + 1)
                continue
            }
            if (handleChineseChars && isBertChineseChar(cp)) {
                out += NormUnit(' '.code, idx, idx)
                out += NormUnit(cp, idx, idx + 1)
                out += NormUnit(' '.code, idx + 1, idx + 1)
                continue
            }
            var transformed = codePointToString(cp)
            if (lowercase) {
                transformed = transformed.lowercase(Locale.ROOT)
            }
            if (stripAccents) {
                transformed = Normalizer.normalize(transformed, Normalizer.Form.NFD)
            }
            var k = 0
            while (k < transformed.length) {
                val tcp = transformed.codePointAt(k)
                k += Character.charCount(tcp)
                if (stripAccents && Character.getType(tcp) == Character.NON_SPACING_MARK.toInt()) {
                    continue
                }
                out += NormUnit(tcp, idx, idx + 1)
            }
        }
        return out
    }

    private fun preTokenizeBert(units: List<NormUnit>): List<PreToken> {
        val tokens = ArrayList<PreToken>(units.size)
        val n = units.size
        var i = 0
        while (i < n) {
            val cp = units[i].cp
            if (isUnicodeWhitespace(cp)) {
                i++
                continue
            }
            if (isBertPunctuation(cp)) {
                val u = units[i]
                tokens += PreToken(
                    intArrayOf(u.cp),
                    intArrayOf(u.origStartCp),
                    intArrayOf(u.origEndCp)
                )
                i++
                continue
            }
            val start = i
            while (i < n && !isUnicodeWhitespace(units[i].cp) && !isBertPunctuation(units[i].cp)) {
                i++
            }
            val len = i - start
            val normCps = IntArray(len)
            val origStarts = IntArray(len)
            val origEnds = IntArray(len)
            for (k in 0 until len) {
                val u = units[start + k]
                normCps[k] = u.cp
                origStarts[k] = u.origStartCp
                origEnds[k] = u.origEndCp
            }
            tokens += PreToken(normCps, origStarts, origEnds)
        }
        return tokens
    }

    private fun wordPieceWithZeroUnk(
        origCps: IntArray,
        pt: PreToken,
        outIds: IntArrayList,
        outOffs: IntArrayList
    ) {
        val len = pt.normCps.size
        if (len == 0) return
        if (len == 1) {
            val cp0 = pt.normCps[0]
            val fastId = if (cp0 in 0..0xFFFF) bmpSingleCpToId[cp0] else (singleCpToId[cp0] ?: -1)
            if (fastId >= 0) {
                outIds.add(fastId)
                outOffs.add(pt.origStartCps[0])
                outOffs.add(pt.origEndCps[0])
                return
            }
        }
        val wordStartCp = pt.origStartCps[0]
        val wordEndCp = pt.origEndCps[len - 1]
        if (len > maxInputCharsPerWord) {
            expandUnkSpan(origCps, wordStartCp, wordEndCp, outIds, outOffs)
            return
        }

        val subIds = IntArrayList(4)
        val subStarts = IntArrayList(4)
        val subEnds = IntArrayList(4)
        var isBad = false
        var start = 0
        val sb = StringBuilder(32)
        while (start < len) {
            var end = len
            var curId = -1
            while (start < end) {
                sb.setLength(0)
                if (start > 0) sb.append(continuingPrefix)
                for (k in start until end) {
                    sb.appendCodePoint(pt.normCps[k])
                }
                val cand = vocab[sb.toString()]
                if (cand != null) {
                    curId = cand
                    break
                }
                end--
            }
            if (curId == -1) {
                isBad = true
                break
            }
            subIds.add(curId)
            subStarts.add(pt.origStartCps[start])
            subEnds.add(pt.origEndCps[end - 1])
            start = end
        }
        if (isBad) {
            expandUnkSpan(origCps, wordStartCp, wordEndCp, outIds, outOffs)
        } else {
            for (k in 0 until subIds.size) {
                val tid = subIds[k]
                val a = subStarts[k]
                val b = subEnds[k]
                if (tid == unkId) {
                    expandUnkSpan(origCps, a, b, outIds, outOffs)
                } else {
                    outIds.add(tid)
                    outOffs.add(a)
                    outOffs.add(b)
                }
            }
        }
    }

    /**
     * Exact `_ZeroUnkHFProxy._expand_single` logic:
     * for each original code point in `[sa, sb)`, try `charToId[ch]`, then `charToId[ch.lower()]`,
     * else emit UTF-8 bytes `byteOffset + bv`.
     */
    private fun expandUnkSpan(
        origCps: IntArray,
        rawStart: Int,
        rawEnd: Int,
        outIds: IntArrayList,
        outOffs: IntArrayList
    ) {
        val n = origCps.size
        val sa = rawStart.coerceIn(0, n)
        val sb = rawEnd.coerceIn(sa, n)
        if (sa >= sb) {
            outIds.add(byteOffset + 0x20)
            outOffs.add(sa)
            outOffs.add(sb)
            return
        }
        for (pos in sa until sb) {
            val cp = origCps[pos]
            var mapped = if (cp in 0..0xFFFF) bmpSingleCpToId[cp].takeIf { it >= 0 } else singleCpToId[cp]
            if (mapped == null) {
                val lowerStr = codePointToString(cp).lowercase(Locale.ROOT)
                if (lowerStr.codePointCount(0, lowerStr.length) == 1) {
                    val lowerCp = lowerStr.codePointAt(0)
                    if (lowerCp != cp) {
                        mapped = if (lowerCp in 0..0xFFFF) bmpSingleCpToId[lowerCp].takeIf { it >= 0 } else singleCpToId[lowerCp]
                    }
                }
            }
            if (mapped != null && mapped != unkId) {
                outIds.add(mapped)
                outOffs.add(pos)
                outOffs.add(pos + 1)
            } else {
                val utf8 = codePointToString(cp).toByteArray(StandardCharsets.UTF_8)
                for (bv in utf8) {
                    outIds.add(byteOffset + (bv.toInt() and 0xFF))
                    outOffs.add(pos)
                    outOffs.add(pos + 1)
                }
            }
        }
    }

    private class IntArrayList(initialCapacity: Int = 16) {
        private var data = IntArray(initialCapacity.coerceAtLeast(8))
        var size: Int = 0
            private set

        fun add(v: Int) {
            if (size == data.size) {
                data = data.copyOf(data.size * 2)
            }
            data[size++] = v
        }

        operator fun get(index: Int): Int = data[index]

        fun toIntArray(): IntArray = data.copyOf(size)
    }

    companion object {
        internal fun stringToCodePoints(s: String): IntArray {
            val count = s.codePointCount(0, s.length)
            val out = IntArray(count)
            var idx = 0
            var i = 0
            while (i < s.length) {
                val cp = s.codePointAt(i)
                out[idx++] = cp
                i += Character.charCount(cp)
            }
            return out
        }

        internal fun codePointToString(cp: Int): String =
            if (Character.isBmpCodePoint(cp)) cp.toChar().toString()
            else String(Character.toChars(cp))

        private fun isBertWhitespace(cp: Int): Boolean {
            if (cp == ' '.code || cp == '\t'.code || cp == '\n'.code || cp == '\r'.code) return true
            return Character.getType(cp) == Character.SPACE_SEPARATOR.toInt()
        }

        private fun isUnicodeWhitespace(cp: Int): Boolean {
            if (cp == ' '.code || cp == '\t'.code || cp == '\n'.code || cp == '\r'.code ||
                cp == 0x0B || cp == 0x0C
            ) return true
            return Character.isWhitespace(cp) || Character.isSpaceChar(cp)
        }

        private fun isBertControl(cp: Int): Boolean {
            if (cp == '\t'.code || cp == '\n'.code || cp == '\r'.code) return false
            val t = Character.getType(cp)
            return t == Character.CONTROL.toInt() || t == Character.FORMAT.toInt() ||
                t == Character.PRIVATE_USE.toInt() || t == Character.SURROGATE.toInt()
        }

        private fun isBertPunctuation(cp: Int): Boolean {
            if ((cp in 33..47) || (cp in 58..64) || (cp in 91..96) || (cp in 123..126)) return true
            val t = Character.getType(cp)
            return t == Character.CONNECTOR_PUNCTUATION.toInt() ||
                t == Character.DASH_PUNCTUATION.toInt() ||
                t == Character.START_PUNCTUATION.toInt() ||
                t == Character.END_PUNCTUATION.toInt() ||
                t == Character.INITIAL_QUOTE_PUNCTUATION.toInt() ||
                t == Character.FINAL_QUOTE_PUNCTUATION.toInt() ||
                t == Character.OTHER_PUNCTUATION.toInt()
        }

        /** Matches HuggingFace `BertNormalizer::is_chinese_char`. */
        private fun isBertChineseChar(cp: Int): Boolean =
            (cp in 0x4E00..0x9FFF) ||
                (cp in 0x3400..0x4DBF) ||
                (cp in 0x20000..0x2A6DF) ||
                (cp in 0x2A700..0x2B73F) ||
                (cp in 0x2B740..0x2B81F) ||
                (cp in 0x2B820..0x2CEAF) ||
                (cp in 0xF900..0xFAFF) ||
                (cp in 0x2F800..0x2FA1F)
    }
}

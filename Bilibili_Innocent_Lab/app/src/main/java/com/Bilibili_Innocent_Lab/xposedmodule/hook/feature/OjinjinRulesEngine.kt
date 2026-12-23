// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature

import java.text.Normalizer
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.sqrt

/**
 * Pure-Kotlin 1:1 port of OjinjinRules v2.1.0 Pro (`ojinjin-rules-pro.js`).
 *
 * Distilled from OjinjinNet v1.4 Super-Teacher on 150,023 Bilibili comments.
 * Thread-safe, zero Android dependencies, zero IO, all patterns compiled once at init.
 */
internal object OjinjinRulesEngine {

    private class NameRule(val regex: Regex, val weight: Int)

    private data class NgScore(val sum: Double, val pos: Double, val neg: Double)

    private data class TextEval(
        val zText: Double,
        val zLin: Double,
        val normMsg: String,
        val hasAtNm: Boolean,
        val s0LenLog: Double,
        val s9EndPeriod: Double,
        val s10EndQuest: Double,
        val s23FormalPunct: Double,
        val s30HasAt: Double,
        val s33HumanSlang: Double,
        val s34AiBrand: Double
    )

    // Precompiled BMP fast-path LUT (0xFFFF => fall back to java.text.Normalizer NFKC).
    private val NORM_MAP = IntArray(65536) { 0xFFFF }.apply {
        for (i in 0 until 128) {
            this[i] = if (i in 65..90) i + 32 else i
        }
        for (i in 0x4E00..0x9FFF) {
            this[i] = i
        }
        this[0x9B5A] = 0x9C7C // 魚 -> 鱼
        this[0x9BE8] = 0x9CB8 // 鯨 -> 鲸
        for (i in 0xFF01..0xFF5E) {
            var m = i - 0xFEE0
            if (m in 65..90) m += 32
            this[i] = m
        }
        val passthrough = intArrayOf(
            0x3001, 0x3002, 0x300A, 0x300B, 0x300C, 0x300D, 0x300E, 0x300F,
            0x3010, 0x3011, 0x2014, 0x2015, 0x2018, 0x2019, 0x201C, 0x201D
        )
        for (cp in passthrough) this[cp] = cp
        this[0x3000] = 32
        this[0x00A0] = 32
    }

    // Packed zero-slice integer n-gram tables built once from OjinjinRulesProData.NG_RAW.
    private val NG_W: IntArray
    private val NG_LUT = IntArray(65536)
    private val H2_MASK: Int
    private val H2_KEY: IntArray
    private val H2_ID: IntArray
    private val H3_MASK: Int
    private val H3_C0: IntArray
    private val H3_C1: IntArray
    private val H3_C2: IntArray
    private val H3_ID: IntArray
    private val G4_C0: IntArray
    private val G4_C1: IntArray
    private val G4_C2: IntArray
    private val G4_C3: IntArray
    private val G4_ID: IntArray
    private val BND_S2: Boolean
    private val BND_S3: Boolean
    private val BND_S4: Boolean
    private val BND_E3: Boolean
    private val BND_E4: Boolean

    init {
        val rows = OjinjinRulesProData.NG_RAW.split('\n')
        val count = rows.size
        NG_W = IntArray(count)
        var n2 = 0
        var n3 = 0
        for (row in rows) {
            val sep = row.lastIndexOf('\t')
            if (sep == 2) n2++ else if (sep == 3) n3++
        }
        var h2Sz = 64
        while (h2Sz < n2 * 4) h2Sz = h2Sz shl 1
        var h3Sz = 32
        while (h3Sz < n3 * 4) h3Sz = h3Sz shl 1
        H2_MASK = h2Sz - 1
        H2_KEY = IntArray(h2Sz) { -1 }
        H2_ID = IntArray(h2Sz)
        H3_MASK = h3Sz - 1
        H3_C0 = IntArray(h3Sz)
        H3_C1 = IntArray(h3Sz)
        H3_C2 = IntArray(h3Sz)
        H3_ID = IntArray(h3Sz) { -1 }

        val g4List = ArrayList<IntArray>()
        var s2 = false
        var s3 = false
        var s4 = false
        var e3 = false
        var e4 = false

        for (i in 0 until count) {
            val row = rows[i]
            val sep = row.lastIndexOf('\t')
            if (sep <= 0) continue
            val g = row.substring(0, sep)
            NG_W[i] = row.substring(sep + 1).toInt()
            val c0 = g[0].code
            when (g.length) {
                1 -> {
                    NG_LUT[c0] = NG_LUT[c0] or (i + 1)
                }
                2 -> {
                    val c1 = g[1].code
                    when {
                        c0 == 2 -> s2 = true
                        c1 == 3 -> NG_LUT[c0] = NG_LUT[c0] or 16384
                        else -> NG_LUT[c0] = NG_LUT[c0] or 2048
                    }
                    val key = (c0 shl 16) or c1
                    var slot = ((c0 * 40503) xor c1) and H2_MASK
                    while (H2_KEY[slot] != -1) slot = (slot + 1) and H2_MASK
                    H2_KEY[slot] = key
                    H2_ID[slot] = i
                }
                3 -> {
                    val c1 = g[1].code
                    val c2 = g[2].code
                    when {
                        c0 == 2 -> s3 = true
                        c2 == 3 -> {
                            NG_LUT[c1] = NG_LUT[c1] or 16384
                            e3 = true
                        }
                        else -> NG_LUT[c0] = NG_LUT[c0] or 4096
                    }
                    var slot = ((c0 * 40503) xor (c1 * 26544) xor c2) and H3_MASK
                    while (H3_ID[slot] != -1) slot = (slot + 1) and H3_MASK
                    H3_C0[slot] = c0
                    H3_C1[slot] = c1
                    H3_C2[slot] = c2
                    H3_ID[slot] = i
                }
                4 -> {
                    val c1 = g[1].code
                    val c2 = g[2].code
                    val c3 = g[3].code
                    when {
                        c0 == 2 -> s4 = true
                        c3 == 3 -> {
                            NG_LUT[c2] = NG_LUT[c2] or 16384
                            e4 = true
                        }
                        else -> NG_LUT[c0] = NG_LUT[c0] or 8192
                    }
                    g4List.add(intArrayOf(c0, c1, c2, c3, i))
                }
            }
        }
        BND_S2 = s2
        BND_S3 = s3
        BND_S4 = s4
        BND_E3 = e3
        BND_E4 = e4
        G4_C0 = IntArray(g4List.size) { g4List[it][0] }
        G4_C1 = IntArray(g4List.size) { g4List[it][1] }
        G4_C2 = IntArray(g4List.size) { g4List[it][2] }
        G4_C3 = IntArray(g4List.size) { g4List[it][3] }
        G4_ID = IntArray(g4List.size) { g4List[it][4] }
    }

    private val RE_CF = Regex("[\u200B-\u200F\u202A-\u202E\u2060-\u206F\uFEFF\u00AD]")
    private val RE_ASTRAL = Regex("[\uD800-\uDBFF][\uDC00-\uDFFF]")
    private val RE_TRAD_FISH = Regex("[魚鯨]")
    private val RE_LEADING_REPLY = Regex("^[ \t\r\n]*回复[ \t\r\n]*@[\\s\\S]{0,40}?[ \t\r\n]*[:：][ \t\r\n]*")
    private val RE_EMOTE = Regex("\\[[^\\[\\] \t\r\n]{1,12}\\]")
    private val RE_URL = Regex("https?://[^ \t\r\n]+")
    private val RE_AT_BODY = Regex("(?:^|[^a-z0-9_.+-])@([^ \t\r\n@:：，,。！!?？]{1,24})")
    private val RE_MENTION = Regex("@([^ \t\r\n@:：，,。！!?？]{1,24})")
    private val RE_WS = Regex("[ \t\r\n\u000C\u000B\u00A0\u3000]+")
    private val RE_NEED_WS = Regex("[\t\r\n\u000C\u000B\u00A0\u3000]|  ")
    private val RE_LIST_MARKER = Regex("(?:^|\n)[ \t]*(?:[0-9一二三四五][.、)）]|[-•·][ \t])|\\*\\*[^*\n]{1,30}\\*\\*")
    private val RE_TIMESTAMP = Regex("(?:^|[^0-9:])[0-9]{1,2}:[0-9]{2}(?![:0-9])")
    private val RE_REPEAT_BURST = Regex("哈哈{2,}|666+|www+|草+$|[?？]{2,}|[!！]{2,}|[.。]{4,}")
    private val RE_HUMAN_SLANG = Regex("哈哈哈|绷不住|我嘞个|卧槽|我靠|牛逼|牛批|笑死|离谱|逆天|抽象|乐死|典$|急了|啥玩意|啥情况|有没有人|求助|请问|怎么回事|怎么办|啥区别|什么区别")
    private val RE_AI_BRAND = Regex("大肥鱼|小肥鱼|肥鱼|鲸鱼|大肥鲸|鲸鱼娘|本鲸|本鱼|本肥鱼|本喵|小喵|巡逻|鱼罐头|主人|本[ \t]*ai|作为(?:一[个只条]|一名)?(?:ai|人工智能|大模型|语言模型)|deep[ \t]*seek|深度求索|gemini|吃白饭|打工鲸|吐泡泡|摇头晃脑")
    private val RE_ACTION_PAREN = Regex("[（(][^（()）]{1,16}(?:尾巴|摇头|晃脑|泡泡|鳍|甩|晃|摇|咕噜|肚子|打滚|呆毛|歪头|眨眼|拍手)[^（()）]{0,10}[）)]|\\*[^*\n]{1,12}[摇晃拍甩][^*\n]{0,8}\\*")
    private val RE_AI_TEMPLATE = Regex("不仅.{1,20}(?:而且|还|也)|既.{1,15}又|与其说.{1,20}不如说|某种意义上|不可否认|总而言之|总的来说|综上所述|值得(?:一看|细看|收藏|深思|思考)|核心在于|换句话说|从这个角度|不得不说|让人(?:不禁|忍不住|眼前一亮)|挺适合|正好对|希望对你有|最(?:打动|戳人|实在|值钱|有料)")
    private val RE_CJK = Regex("[\u4E00-\u9FFF]")
    private val RE_FILLER = Regex("的|の|家|大|小|肥|鱼|鲸|娘|蓝色|蓝|白饭|吃|爱|不|是|之|[ \t\r\n_\\-—·・.0-9]")
    private val RE_NAME_ANY = Regex("鱼|鲸|ds|deep|深度|gemini|人机|小蓝|白饭|干饭|token|哈基米|喵|运营|ai|bot|机器|gpt|agent|智能|赛博|自动|助手")
    private val RE_SAFE_FISH_NAME = Regex("咸鱼|摸鱼|摸个鱼|鱼丸|烤鱼|钓鱼|水煮鱼|木鱼|闲鱼|小鱼干|金鱼|锦鲤")

    private val NAME_RULES = listOf(
        NameRule(Regex("deep[ \t]*seek|深度求索|(?<![a-z0-9_])ds(?![a-z0-9_])|ds家|ds是"), 40),
        NameRule(Regex("大肥鱼|小肥鱼|肥鱼|肥鲸|鲸鱼娘|鲸娘|人机"), 45),
        NameRule(Regex("鲸"), 30),
        NameRule(Regex("鱼鱼|小鱼儿?|大鱼|小蓝"), 22),
        NameRule(Regex("白饭|干饭|token"), 30),
        NameRule(Regex("(鲸|鱼)\\1"), 10),
        NameRule(Regex("(?:的|の|家的)[^的の]{0,4}(?:鱼|鲸|哈基米|小蓝|喵)"), 14),
        NameRule(Regex("(?<![a-z0-9_])(?:ai|bot)(?![a-z0-9_])|机器人|gpt|agent|智能体|赛博|自动|助手"), 28),
        NameRule(Regex("gemini|运营喵|本喵|小喵"), 32)
    )

    /** Returns pure-text AI probability in `[0.0, 1.0]` (matching JS `OjinjinRules.scoreText`). */
    fun scoreText(rawMsg: String?): Double = sigmoid(evalText(rawMsg.orEmpty()).first.zText)

    /**
     * Returns reply AI probability in `[0.0, 1.0]` combining text + author name + level + sub-reply flag
     * (matching JS `OjinjinRules.scoreReply`).
     */
    fun scoreReply(
        message: String?,
        authorName: String?,
        level: Int?,
        isSub: Boolean
    ): Double {
        val (ev, tf) = evalText(message.orEmpty())
        val normName = if (authorName.isNullOrEmpty()) "" else norm(authorName).first
        val nPts = if (normName.isNotEmpty()) nameScore(normName) / 55.0 else 0.0
        var oLink = 0.0
        if (normName.isNotEmpty() && ev.hasAtNm && '@' in ev.normMsg) {
            for (match in RE_MENTION.findAll(ev.normMsg)) {
                if (ownerLink(normName, match.groupValues[1])) {
                    oLink = 1.0
                    break
                }
            }
        }
        var lvlVal = 3.0
        var lLe2 = 0.0
        var l3 = 0.0
        var l4 = 0.0
        var l5 = 0.0
        var l6 = 0.0
        if (level != null) {
            lvlVal = level.toDouble()
            when {
                level <= 2 -> lLe2 = 1.0
                level == 3 -> l3 = 1.0
                level == 4 -> l4 = 1.0
                level == 5 -> l5 = 1.0
                else -> l6 = 1.0
            }
        }
        val mf = doubleArrayOf(
            ev.zText,
            ev.zLin,
            ev.s0LenLog,
            ev.s9EndPeriod,
            ev.s10EndQuest,
            ev.s23FormalPunct,
            ev.s30HasAt,
            ev.s33HumanSlang,
            ev.s34AiBrand,
            nPts,
            oLink,
            lLe2,
            l3,
            l4,
            l5,
            l6,
            (lvlVal - 3.0) / 3.0,
            if (isSub) 1.0 else 0.0
        )
        val zMeta = evalTrees(
            OjinjinRulesProData.META_T_START,
            OjinjinRulesProData.META_FEAT,
            OjinjinRulesProData.META_THR,
            OjinjinRulesProData.META_LEFT,
            OjinjinRulesProData.META_RIGHT,
            OjinjinRulesProData.META_LEAVES,
            mf
        )
        return sigmoid(zMeta)
    }

    internal fun nameScore(normName: String): Int {
        if (normName.isEmpty() || !RE_NAME_ANY.containsMatchIn(normName)) return 0
        var total = 0
        for (rule in NAME_RULES) {
            if (rule.regex.containsMatchIn(normName)) total += rule.weight
        }
        if (total == 0 && '鱼' in normName && !RE_SAFE_FISH_NAME.containsMatchIn(normName)) {
            total = 8
        }
        return minOf(55, total)
    }

    internal fun ownerLink(normName: String, mention: String): Boolean {
        if (normName.isEmpty() || mention.isEmpty()) return false
        if (normName == mention) return true
        val core = RE_FILLER.replace(normName, "")
        if (core.isEmpty()) return false
        if (core.length >= 2) {
            for (i in 0 until core.length - 1) {
                if (mention.contains(core.substring(i, i + 2))) return true
            }
            return false
        }
        return RE_CJK.containsMatchIn(core) && mention.contains(core)
    }

    private fun normSlow(input: String): Pair<String, Boolean> {
        var s = Normalizer.normalize(input, Normalizer.Form.NFKC)
        s = RE_CF.replace(s, "")
        s = RE_ASTRAL.replace(s, "")
        s = s.lowercase()
        if ('魚' in s || '鯨' in s) {
            s = RE_TRAD_FISH.replace(s) { if (it.value == "魚") "鱼" else "鲸" }
        }
        return s to true
    }

    internal fun norm(s: String): Pair<String, Boolean> {
        if (s.isEmpty()) return "" to false
        val len = s.length
        var i = 0
        var c = 0
        var m = 0
        while (i < len) {
            c = s[i].code
            m = NORM_MAP[c]
            if (m != c) {
                if (m == 0xFFFF) return normSlow(s)
                break
            }
            i++
        }
        if (i == len) return s to false
        if (len > 512) return normSlow(s)
        val chars = CharArray(len)
        for (j in 0 until i) chars[j] = s[j]
        chars[i] = m.toChar()
        for (j in i + 1 until len) {
            c = s[j].code
            m = NORM_MAP[c]
            if (m == 0xFFFF) return normSlow(s)
            chars[j] = m.toChar()
        }
        return String(chars) to false
    }

    private fun stripLead(s: String): String =
        if (s.contains("回复")) RE_LEADING_REPLY.replaceFirst(s, "") else s

    private fun sigmoid(z: Double): Double = when {
        z > 30.0 -> 1.0
        z < -30.0 -> 0.0
        else -> 1.0 / (1.0 + exp(-z))
    }

    private fun lookupH2(c0: Int, c1: Int): Int {
        val key = (c0 shl 16) or c1
        var slot = ((c0 * 40503) xor c1) and H2_MASK
        while (true) {
            val hk = H2_KEY[slot]
            if (hk == -1) return -1
            if (hk == key) return H2_ID[slot]
            slot = (slot + 1) and H2_MASK
        }
    }

    private fun lookupH3(c0: Int, c1: Int, c2: Int): Int {
        var slot = ((c0 * 40503) xor (c1 * 26544) xor c2) and H3_MASK
        while (true) {
            val id = H3_ID[slot]
            if (id == -1) return -1
            if (H3_C0[slot] == c0 && H3_C1[slot] == c1 && H3_C2[slot] == c2) return id
            slot = (slot + 1) and H3_MASK
        }
    }

    private fun lookupG4(c0: Int, c1: Int, c2: Int, c3: Int): Int {
        for (j in G4_ID.indices) {
            if (G4_C0[j] == c0 && G4_C1[j] == c1 && G4_C2[j] == c2 && G4_C3[j] == c3) {
                return G4_ID[j]
            }
        }
        return -1
    }

    private fun scoreNgramsFast(s: String): NgScore {
        val clen = s.length
        if (clen == 0) return NgScore(0.0, 0.0, 0.0)
        val seen = BooleanArray(NG_W.size)
        val scale = sqrt(50.0 / (clen + 20.0)) * OjinjinRulesProData.NG_SCALE
        var pos = 0
        var neg = 0

        fun mark(id: Int) {
            if (id >= 0 && !seen[id]) {
                seen[id] = true
                val w = NG_W[id]
                if (w > 0) pos += w else neg += w
            }
        }

        val f0 = s[0].code
        val e0 = s[clen - 1].code
        if (BND_S2) mark(lookupH2(2, f0))
        if (BND_S3) mark(lookupH3(2, f0, if (clen >= 2) s[1].code else 3))
        if (BND_S4 && clen >= 2) mark(lookupG4(2, f0, s[1].code, if (clen >= 3) s[2].code else 3))
        if ((NG_LUT[e0] and 16384) != 0) {
            mark(lookupH2(e0, 3))
            if (BND_E3 && clen >= 2) mark(lookupH3(s[clen - 2].code, e0, 3))
            if (BND_E4 && clen >= 3) mark(lookupG4(s[clen - 3].code, s[clen - 2].code, e0, 3))
        }

        for (i in 0 until clen) {
            val c0 = s[i].code
            val entry = NG_LUT[c0]
            if (entry == 0) continue
            val uId = (entry and 2047) - 1
            if (uId >= 0) mark(uId)
            if ((entry and 14336) != 0) {
                if ((entry and 2048) != 0 && i + 1 < clen) {
                    val c1 = s[i + 1].code
                    if (c1 != 32) mark(lookupH2(c0, c1))
                }
                if ((entry and 4096) != 0 && i + 2 < clen) {
                    val c2 = s[i + 2].code
                    if (c2 != 32) mark(lookupH3(c0, s[i + 1].code, c2))
                }
                if ((entry and 8192) != 0 && i + 3 < clen) {
                    mark(lookupG4(c0, s[i + 1].code, s[i + 2].code, s[i + 3].code))
                }
            }
        }

        val ngPos = pos * scale
        val ngNeg = neg * scale
        return NgScore(ngPos + ngNeg, ngPos, ngNeg)
    }

    private fun evalText(rawMsg: String): Pair<TextEval, DoubleArray> {
        val (nm, wasSlow) = norm(rawMsg)
        val rawBody = stripLead(rawMsg).trim()
        val rLen = rawBody.length

        var periodCnt = 0
        var commaCnt = 0
        var pauseCnt = 0
        var colonCnt = 0
        var asciiColon = false
        var semiCnt = 0
        var dashCnt = 0
        var cornerQ = 0
        var stdQ = 0
        var qCnt = 0
        var exCnt = 0
        var nlCnt = 0
        var emojiCnt = 0
        var hasParenOrStar = false
        var hasBracket = false
        var hasAtRaw = false
        var hasWsSpecial = false
        var prevSpace = false

        var i = 0
        while (i < rLen) {
            val code = rawBody[i].code
            if (code in 0x4E00..0x9FFF || code in 97..122 || code in 65..90 || code in 48..57) {
                prevSpace = false
                i++
                continue
            }
            if (code == 32) {
                if (prevSpace) hasWsSpecial = true
                prevSpace = true
                i++
                continue
            }
            prevSpace = false
            when {
                code == 0xFF0C || code == 44 -> commaCnt++
                code == 0x3002 -> periodCnt++
                code == 0xFF1F || code == 63 -> qCnt++
                code == 0xFF01 || code == 33 -> exCnt++
                code == 10 -> {
                    nlCnt++
                    hasWsSpecial = true
                }
                code == 9 || code == 13 || code == 11 || code == 12 || code == 0x3000 || code == 0x00A0 ->
                    hasWsSpecial = true
                code == 91 || code == 0xFF3B -> hasBracket = true
                code == 64 || code == 0xFF20 -> hasAtRaw = true
                code == 0x3001 -> pauseCnt++
                code == 58 -> {
                    colonCnt++
                    asciiColon = true
                }
                code == 0xFF1A -> colonCnt++
                code == 0xFF1B || code == 59 -> semiCnt++
                code == 0x2015 -> dashCnt++
                code == 0x2014 && i + 1 < rLen && rawBody[i + 1].code == 0x2014 -> {
                    dashCnt++
                    i++
                }
                code == 45 && i + 1 < rLen && rawBody[i + 1].code == 45 -> {
                    dashCnt++
                    i++
                }
                code == 0x300C || code == 0x300D -> cornerQ++
                code == 0x201C || code == 0x201D || code == 34 -> stdQ++
                code == 40 || code == 0xFF08 || code == 42 -> hasParenOrStar = true
                code in 0xD83C..0xD83E && i + 1 < rLen -> {
                    val c2 = rawBody[i + 1].code
                    if (c2 in 0xDC00..0xDFFF) {
                        emojiCnt++
                        i++
                    }
                }
                code in 0x2600..0x27BF -> emojiCnt++
            }
            i++
        }

        val hasAtNm = hasAtRaw || wasSlow || (rawMsg != rawBody)
        val body = if (rawMsg == nm) rawBody else stripLead(nm).trim()
        if (wasSlow) {
            if (!hasBracket && '[' in body) hasBracket = true
            if (!hasAtRaw && '@' in body) hasAtRaw = true
            if (!hasWsSpecial && RE_NEED_WS.containsMatchIn(body)) hasWsSpecial = true
        }

        val hasUrl = (colonCnt > 0 || wasSlow) && body.contains("http")
        var ngText = body
        var clean = body
        var emoteCnt = 0
        var hasAt = 0.0
        if (hasUrl || hasBracket || hasAtRaw) {
            if (hasUrl) ngText = RE_URL.replace(ngText, " ")
            if (hasBracket) {
                ngText = RE_EMOTE.replace(ngText, "\uE001")
                val emCount = RE_EMOTE.findAll(body).count()
                if (emCount > 0) {
                    emoteCnt = emCount
                    clean = RE_EMOTE.replace(body, "").trim()
                }
            }
            if (hasAtRaw) {
                if (RE_AT_BODY.containsMatchIn(body)) hasAt = 1.0
                ngText = RE_AT_BODY.replace(ngText, " \uE002 ")
                clean = RE_AT_BODY.replace(clean, "").trim()
            }
            if (RE_NEED_WS.containsMatchIn(ngText)) {
                ngText = RE_WS.replace(ngText, " ").trim()
            } else if (ngText.isNotEmpty() && (ngText[0] == ' ' || ngText[ngText.length - 1] == ' ')) {
                ngText = ngText.trim()
            }
        } else if (hasWsSpecial) {
            ngText = RE_WS.replace(ngText, " ").trim()
        }

        val ngScore = scoreNgramsFast(ngText)
        val n = clean.length
        val denom = if (n > 0) n.toDouble() else 1.0
        val per100 = 100.0 / (if (n > 15) n else 15).toDouble()

        val uniqCnt = countUniqueChars(clean)
        var cjkCnt = 0
        var digitCnt = 0
        var asciiCnt = 0
        var nSent = 0
        var sumSl = 0
        var sumSl2 = 0L
        var segStart = -1
        var segEnd = -1

        for (idx in 0 until n) {
            val code = clean[idx].code
            when {
                code in 0x4E00..0x9FFF -> {
                    cjkCnt++
                    if (segStart == -1) segStart = idx
                    segEnd = idx
                }
                code in 97..122 -> {
                    asciiCnt++
                    if (segStart == -1) segStart = idx
                    segEnd = idx
                }
                code in 48..57 -> {
                    digitCnt++
                    if (segStart == -1) segStart = idx
                    segEnd = idx
                }
                code == 0x3002 || code == 33 || code == 63 || code == 59 || code == 10 ||
                    code == 0xFF01 || code == 0xFF1F || code == 0xFF1B -> {
                    if (segStart != -1) {
                        val segLen = segEnd - segStart + 1
                        nSent++
                        sumSl += segLen
                        sumSl2 += segLen.toLong() * segLen.toLong()
                        segStart = -1
                    }
                }
                code > 32 && code != 0x3000 && code != 0x00A0 -> {
                    if (segStart == -1) segStart = idx
                    segEnd = idx
                }
            }
        }
        if (segStart != -1) {
            val segLen = segEnd - segStart + 1
            nSent++
            sumSl += segLen
            sumSl2 += segLen.toLong() * segLen.toLong()
        }
        var meanSl = 0.0
        var cvSl = 0.0
        if (nSent >= 2) {
            meanSl = sumSl.toDouble() / nSent
            val varSl = (sumSl2.toDouble() / nSent) - (meanSl * meanSl)
            cvSl = if (varSl > 0.0) sqrt(varSl) / (if (meanSl > 1.0) meanSl else 1.0) else 0.0
        } else if (nSent == 1) {
            meanSl = sumSl.toDouble()
        }

        val tsHits = if (asciiColon) RE_TIMESTAMP.findAll(rawBody).count() else 0
        colonCnt -= tsHits
        if (colonCnt < 0) colonCnt = 0
        val formalP = periodCnt + pauseCnt + colonCnt + semiCnt + dashCnt * 2 + cornerQ
        val allP = formalP + commaCnt + qCnt + exCnt + stdQ
        val lastCode = if (rLen > 0) rawBody[rLen - 1].code else 0
        val endsEmote = if (lastCode == 93) {
            val tail = if (rLen > 14) rawBody.substring(rLen - 14) else rawBody
            if (RE_EMOTE.containsMatchIn(tail)) 1.0 else 0.0
        } else {
            0.0
        }
        val firstCode = if (rLen > 0) rawBody[0].code else 0
        val checkList = nlCnt > 0 || hasParenOrStar || (firstCode in 48..57) ||
            firstCode == 45 || firstCode == 0x2022 || firstCode == 0x00B7 ||
            firstCode == 0x4E00 || firstCode == 0x4E8C || firstCode == 0x4E09 ||
            firstCode == 0x56DB || firstCode == 0x4E94
        val fList = if (checkList && RE_LIST_MARKER.containsMatchIn(rawBody)) 1.0 else 0.0

        val s0 = if (n > 0) ln(1.0 + n) / 6.0 else 0.0
        val s1 = if (n <= 10) 1.0 else 0.0
        val s2 = if (n >= 40) 1.0 else 0.0
        val s3 = if (n >= 80) 1.0 else 0.0
        val s4 = if (nSent > 0) ln(1.0 + nSent) / 3.0 else 0.0
        val s5 = (if (meanSl < 80.0) meanSl else 80.0) / 40.0
        val s6 = if (cvSl < 2.0) cvSl else 2.0
        val s7 = if (nlCnt > 0) ln(1.0 + nlCnt) / 3.0 else 0.0
        val s8 = fList
        val s9 = if (lastCode == 0x3002) 1.0 else 0.0
        val s10 = if (lastCode == 0xFF1F || lastCode == 63) 1.0 else 0.0
        val s11 = if (lastCode == 0xFF01 || lastCode == 33) 1.0 else 0.0
        val s12 = endsEmote
        val s13 = minOf(15.0, periodCnt * per100) / 10.0
        val s14 = minOf(20.0, commaCnt * per100) / 10.0
        val s15 = minOf(15.0, pauseCnt * per100) / 10.0
        val s16 = minOf(4, colonCnt) / 4.0
        val s17 = minOf(4, semiCnt) / 4.0
        val s18 = minOf(4, dashCnt) / 4.0
        val s19 = minOf(6, cornerQ) / 6.0
        val s20 = minOf(6, stdQ) / 6.0
        val s21 = minOf(15.0, qCnt * per100) / 10.0
        val s22 = minOf(15.0, exCnt * per100) / 10.0
        val s23 = minOf(25.0, formalP * per100) / 15.0
        val s24 = cjkCnt / denom
        val s25 = digitCnt / denom
        val s26 = asciiCnt / denom
        val s27 = if (n > 0) uniqCnt / denom else 0.0
        val s28 = if (emoteCnt > 0) ln(1.0 + emoteCnt) / 3.0 else 0.0
        val s29 = if (emojiCnt > 0) ln(1.0 + emojiCnt) / 3.0 else 0.0
        val s30 = hasAt
        val s31 = if (tsHits > 0) 1.0 else 0.0
        val s32 = if (RE_REPEAT_BURST.containsMatchIn(nm)) 1.0 else 0.0
        val s33 = if (RE_HUMAN_SLANG.containsMatchIn(nm)) 1.0 else 0.0
        val s34 = if (RE_AI_BRAND.containsMatchIn(nm)) 1.0 else 0.0
        val s35 = if (hasParenOrStar && RE_ACTION_PAREN.containsMatchIn(rawBody)) 1.0 else 0.0
        val s36 = if (RE_AI_TEMPLATE.containsMatchIn(nm)) 1.0 else 0.0
        val s37 = minOf(0.5, allP / denom) * 2.0

        val w = OjinjinRulesProData.STYLE_W
        val zLin = OjinjinRulesProData.LIN_BIAS + ngScore.sum +
            w[0] * s0 + w[1] * s1 + w[2] * s2 + w[3] * s3 + w[4] * s4 + w[5] * s5 +
            w[6] * s6 + w[7] * s7 + w[8] * s8 + w[9] * s9 + w[10] * s10 + w[11] * s11 +
            w[12] * s12 + w[13] * s13 + w[14] * s14 + w[15] * s15 + w[16] * s16 + w[17] * s17 +
            w[18] * s18 + w[19] * s19 + w[20] * s20 + w[21] * s21 + w[22] * s22 + w[23] * s23 +
            w[24] * s24 + w[25] * s25 + w[26] * s26 + w[27] * s27 + w[28] * s28 + w[29] * s29 +
            w[30] * s30 + w[31] * s31 + w[32] * s32 + w[33] * s33 + w[34] * s34 + w[35] * s35 +
            w[36] * s36 + w[37] * s37

        val tf = doubleArrayOf(
            zLin, ngScore.pos, ngScore.neg,
            s0, s1, s2, s3, s4, s5, s6, s7, s8, s9, s10, s11, s12, s13, s14, s15, s16,
            s17, s18, s19, s20, s21, s22, s23, s24, s25, s26, s27, s28, s29, s30, s31,
            s32, s33, s34, s35, s36, s37
        )
        val zText = evalTrees(
            OjinjinRulesProData.TEXT_T_START,
            OjinjinRulesProData.TEXT_FEAT,
            OjinjinRulesProData.TEXT_THR,
            OjinjinRulesProData.TEXT_LEFT,
            OjinjinRulesProData.TEXT_RIGHT,
            OjinjinRulesProData.TEXT_LEAVES,
            tf
        )
        return TextEval(zText, zLin, nm, hasAtNm, s0, s9, s10, s23, s30, s33, s34) to tf
    }

    private fun countUniqueChars(clean: String): Int {
        val n = clean.length
        if (n <= 1) return n
        var cap = 16
        while (cap < n * 2) cap = cap shl 1
        val mask = cap - 1
        val table = IntArray(cap) { -1 }
        var unique = 0
        for (i in 0 until n) {
            val code = clean[i].code
            var slot = (code * 40503) and mask
            while (true) {
                val existing = table[slot]
                if (existing == -1) {
                    table[slot] = code
                    unique++
                    break
                }
                if (existing == code) break
                slot = (slot + 1) and mask
            }
        }
        return unique
    }

    private fun evalTrees(
        tStart: IntArray,
        feat: IntArray,
        thr: DoubleArray,
        left: IntArray,
        right: IntArray,
        leaves: DoubleArray,
        feats: DoubleArray
    ): Double {
        var sum = 0.0
        for (t in tStart.indices) {
            var idx = tStart[t]
            while (idx >= 0) {
                idx = if (feats[feat[idx]] <= thr[idx]) left[idx] else right[idx]
            }
            sum += leaves[-idx - 1]
        }
        return sum
    }
}

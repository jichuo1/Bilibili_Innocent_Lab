// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.comment

import com.Bilibili_Innocent_Lab.xposedmodule.runtime.KavaMemberLookup
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.ref.isStatic
import java.lang.reflect.Constructor
import java.lang.reflect.Method
import java.util.LinkedHashMap
import java.util.LinkedHashSet
import kotlin.math.ceil

/**
 * 自动展开长评论策略与手动收起状态记忆（纯 JVM 可测，零 View 强引用）。
 *
 * 覆盖两套宿主评论容器家族（8.84–9.25+）：
 * 1. **Classic View（`CommentExpandableTextView`）**：
 *    宿主在 `onDraw` 中以真实 `getLineCount() > expandLines` 决定是否追加“收起”，因此短评论天然无多余“收起”；
 *    本策略用有界 LRU 记住用户手动点击“收起”后的正文指纹，避免 RecyclerView 复用重绑时再次强制展开。
 * 2. **KMP Compose（`CommentRichTextRendererModel`）**：
 *    宿主在 `expanded == true` 时会无条件拼接 `collapse`（“收起”），因此不能对所有短评论盲设 `expanded = true`；
 *    本策略按 Unicode 码点/字素簇与 B 站表情短码估算视觉行数，分三档处理：
 *    - 明显超行或带折图（`pictureFolded`）：置 `expanded = true`（全文 + 原生“收起”）；
 *    - 临界行数：放开 `maxLines = Int.MAX_VALUE`（保持 `expanded = false`，全文可见且绝不误挂“收起”）；
 *    - 短评论 / 已手动收起 / `EXPOSED_CHILD` / `DETAIL_ROOT`：原样放行。
 *    手动收起仅在 `copy` 产生真实 `true -> false` 展开态跃迁时记入有界 LRU，避免翻译/链接刷新类 `copy` 误锁死。
 */
internal class CommentAutoExpandPolicy(
    private val maxTrackedEntries: Int = DEFAULT_MAX_TRACKED_ENTRIES
) {
    private val classicCollapsed = LinkedHashSet<TextFingerprint>()
    private val composeCollapsed = LinkedHashSet<ComposeCommentKey>()
    private val composeLastExpanded = LinkedHashMap<ComposeCommentKey, Boolean>()

    data class TextFingerprint(
        val length: Int,
        val hash64: Long,
        val prefix: String
    ) {
        companion object {
            private const val PREFIX_LEN = 48

            fun from(text: CharSequence): TextFingerprint {
                val len = text.length
                val prefixLen = minOf(len, PREFIX_LEN)
                val prefix = if (prefixLen == 0) "" else text.subSequence(0, prefixLen).toString()
                return TextFingerprint(len, fnv1a64(text, len), prefix)
            }

            fun matchesDisplayedExpanded(displayed: CharSequence, bound: TextFingerprint): Boolean {
                if (bound.length <= 0 || displayed.isEmpty()) return false
                // 宿主在富文本规范化（去尾随空白/表情 ImageSpan 替换）后长度可能略微变化；
                // 优先识别明确末尾动作词（“收起”=已展开，“展开”=已收起），再回退精确前缀与全文哈希。
                val tail = trailingTrimmed(displayed, 8)
                if (tail.endsWith("收起")) return true
                if (tail.endsWith("展开") || tail.endsWith("展開")) return false
                if (displayed.length < bound.length) return false
                for (i in 0 until bound.prefix.length) {
                    if (displayed[i] != bound.prefix[i]) return false
                }
                return fnv1a64(displayed, bound.length) == bound.hash64
            }

            private fun trailingTrimmed(seq: CharSequence, maxChars: Int): String {
                var end = seq.length
                while (end > 0 && seq[end - 1].isWhitespace()) end--
                if (end <= 0) return ""
                val start = maxOf(0, end - maxChars)
                return seq.subSequence(start, end).toString()
            }

            private fun fnv1a64(seq: CharSequence, count: Int): Long {
                var hash = -3750763034362895579L // 0xcbf29ce484222325
                for (i in 0 until count) {
                    hash = hash xor seq[i].code.toLong()
                    hash *= 1099511628211L // 0x100000001b3
                }
                return hash
            }
        }
    }

    data class ComposeCommentKey(
        val cardId: Long,
        val commentId: Long
    ) {
        val isTrackable: Boolean get() = cardId > 0L || commentId > 0L
    }

    enum class ComposeDecision {
        KEEP_DEFAULT,
        UNBOUND_MAX_LINES,
        EXPAND_WITH_COLLAPSE
    }

    data class ComposeConstructorSpec(
        val constructor: Constructor<*>,
        val rawTextIdx: Int,
        val styleIdx: Int,
        val expandedIdx: Int,
        val maxLinesIdx: Int,
        val collapseIdx: Int,
        val pictureFoldedIdx: Int
    )

    @Synchronized
    fun shouldAutoExpandClassic(
        fingerprint: TextFingerprint,
        isCollapsed: Boolean,
        showActionSpan: Boolean
    ): Boolean {
        if (!isCollapsed || !showActionSpan || fingerprint.length == 0) return false
        return fingerprint !in classicCollapsed
    }

    @Synchronized
    fun onClassicUserToggle(bound: TextFingerprint, displayed: CharSequence) {
        if (bound.length == 0) return
        val expanded = TextFingerprint.matchesDisplayedExpanded(displayed, bound)
        if (expanded) {
            classicCollapsed.remove(bound)
        } else {
            recordLru(classicCollapsed, bound)
        }
    }

    @Synchronized
    fun isClassicManuallyCollapsed(fingerprint: TextFingerprint): Boolean =
        fingerprint in classicCollapsed

    /** 记录非 copy 构造后该评论的最终展开态，供后续 copy 区分真实手动“收起”与无关字段拷贝。 */
    @Synchronized
    fun onComposeObservedState(cardId: Long, commentId: Long, finalExpanded: Boolean) {
        val key = ComposeCommentKey(cardId, commentId)
        if (!key.isTrackable) return
        recordLruMap(composeLastExpanded, key, finalExpanded)
    }

    /**
     * 仅在 `copy` 造成真实 `expanded` 状态跃迁时更新手动收起记忆：
     * - `true -> false`：用户手动点“收起” → 记入 `composeCollapsed`；
     * - `false -> true`（或历史未知但新值为 `true`）：用户手动点“展开” → 移出 `composeCollapsed`；
     * - `false -> false`：翻译/链接等无关字段 `copy` → 不误标为手动收起。
     */
    @Synchronized
    fun onComposeCopyState(cardId: Long, commentId: Long, newExpanded: Boolean) {
        val key = ComposeCommentKey(cardId, commentId)
        if (!key.isTrackable) return
        val previous = composeLastExpanded[key]
        if (newExpanded) {
            composeCollapsed.remove(key)
        } else if (previous == true) {
            recordLru(composeCollapsed, key)
        }
        recordLruMap(composeLastExpanded, key, newExpanded)
    }

    @Synchronized
    fun isComposeManuallyCollapsed(cardId: Long, commentId: Long): Boolean {
        val key = ComposeCommentKey(cardId, commentId)
        return key.isTrackable && key in composeCollapsed
    }

    @Synchronized
    fun decideComposeExpansion(
        cardId: Long,
        commentId: Long,
        rawText: String?,
        styleName: String?,
        expanded: Boolean,
        maxLines: Int,
        hasCollapseSpan: Boolean,
        pictureFolded: Boolean,
        contentWidthDp: Float,
        fontScale: Float
    ): ComposeDecision {
        if (expanded || !hasCollapseSpan) return ComposeDecision.KEEP_DEFAULT
        if (maxLines !in 1 until Int.MAX_VALUE) return ComposeDecision.KEEP_DEFAULT
        if (styleName == STYLE_EXPOSED_CHILD || styleName == STYLE_DETAIL_ROOT) {
            return ComposeDecision.KEEP_DEFAULT
        }
        val key = ComposeCommentKey(cardId, commentId)
        if (key.isTrackable && key in composeCollapsed) return ComposeDecision.KEEP_DEFAULT

        if (pictureFolded) return ComposeDecision.EXPAND_WITH_COLLAPSE
        if (rawText.isNullOrEmpty()) return ComposeDecision.KEEP_DEFAULT

        val textSp = if (styleName == STYLE_IMAGE_VIEWER) 13f else 15f
        val safeFontScale = fontScale.coerceIn(0.75f, 2.5f)
        val safeWidthDp = contentWidthDp.coerceIn(180f, 600f)
        val charsPerLine = (safeWidthDp / (textSp * safeFontScale)).coerceAtLeast(4f)

        val metrics = estimateLineMetrics(rawText, charsPerLine)
        return when {
            metrics.explicitLines > maxLines -> ComposeDecision.EXPAND_WITH_COLLAPSE
            metrics.estimatedLines > maxLines + CLEAR_OVERFLOW_MARGIN_LINES ->
                ComposeDecision.EXPAND_WITH_COLLAPSE
            metrics.estimatedLines > maxLines - BORDERLINE_BELOW_MARGIN_LINES ->
                ComposeDecision.UNBOUND_MAX_LINES
            else -> ComposeDecision.KEEP_DEFAULT
        }
    }

    private fun <T> recordLru(set: LinkedHashSet<T>, item: T) {
        set.remove(item)
        set.add(item)
        while (set.size > maxTrackedEntries) {
            val iterator = set.iterator()
            if (!iterator.hasNext()) break
            iterator.next()
            iterator.remove()
        }
    }

    private fun <K, V> recordLruMap(map: LinkedHashMap<K, V>, key: K, value: V) {
        map.remove(key)
        map[key] = value
        while (map.size > maxTrackedEntries) {
            val iterator = map.entries.iterator()
            if (!iterator.hasNext()) break
            iterator.next()
            iterator.remove()
        }
    }

    internal data class LineMetrics(
        val explicitLines: Int,
        val estimatedLines: Float
    )

    companion object {
        const val DEFAULT_MAX_TRACKED_ENTRIES = 512
        private const val STYLE_EXPOSED_CHILD = "EXPOSED_CHILD"
        private const val STYLE_DETAIL_ROOT = "DETAIL_ROOT"
        private const val STYLE_IMAGE_VIEWER = "IMAGE_VIEWER"

        // 超过 maxLines + 1.2 行时几乎必触发折叠，安全使用 expanded=true（带原生“收起”）；
        // 在 (maxLines - 0.6) .. (maxLines + 1.2) 临界带内仅放开 maxLines，既防截断又绝不误挂“收起”。
        private const val CLEAR_OVERFLOW_MARGIN_LINES = 1.2f
        private const val BORDERLINE_BELOW_MARGIN_LINES = 0.6f
        private const val MAX_EMOTICON_SHORTCODE_LEN = 12

        const val CLASSIC_TEXT_VIEW_CLASS =
            "com.bilibili.app.comm.comment2.widget.CommentExpandableTextView"
        const val KMP_RICH_TEXT_MODEL_CLASS =
            "kntr.common.comment.card.model.comment.CommentRichTextRendererModel"
        const val KMP_COMMENT_STYLE_CLASS =
            "kntr.common.comment.card.model.comment.CommentModel\$Style"

        internal fun estimateLineMetrics(rawText: String, charsPerLine: Float): LineMetrics {
            var explicitLines = 1
            var totalLines = 0f
            var currentLineUnits = 0f
            var i = 0
            val len = rawText.length
            var zwjPending = false
            while (i < len) {
                val ch = rawText[i]
                if (ch == '\r') {
                    zwjPending = false
                    i++
                    continue
                }
                if (ch == '\n') {
                    totalLines += if (currentLineUnits <= 0f) 1f else ceil(currentLineUnits / charsPerLine)
                    currentLineUnits = 0f
                    explicitLines++
                    zwjPending = false
                    i++
                    continue
                }
                // B 站表情短码如 [doge] / [笑哭] 实际渲染为单个图标（约 1.25 字宽），避免被按 ASCII 长度高估。
                if (ch == '[') {
                    val shortcodeEnd = findEmoticonShortcodeEnd(rawText, i)
                    if (shortcodeEnd > i) {
                        currentLineUnits += 1.25f
                        zwjPending = false
                        i = shortcodeEnd + 1
                        continue
                    }
                }
                val cp = Character.codePointAt(rawText, i)
                val step = Character.charCount(cp)
                when {
                    cp == 0x200D -> zwjPending = true // ZWJ 连接下一 emoji，不额外计宽
                    isZeroWidthClusterModifier(cp) -> Unit
                    zwjPending -> {
                        // 与前一 emoji 合成单个字素簇
                        zwjPending = false
                    }
                    else -> {
                        currentLineUnits += codePointWidthUnits(cp)
                    }
                }
                i += step
            }
            if (currentLineUnits > 0f || totalLines == 0f) {
                totalLines += if (currentLineUnits <= 0f) 1f else (currentLineUnits / charsPerLine)
            }
            return LineMetrics(explicitLines = explicitLines, estimatedLines = totalLines)
        }

        private fun findEmoticonShortcodeEnd(text: String, openBracketIdx: Int): Int {
            val maxEnd = minOf(text.length - 1, openBracketIdx + MAX_EMOTICON_SHORTCODE_LEN + 1)
            for (j in openBracketIdx + 1..maxEnd) {
                val c = text[j]
                if (c == ']') return if (j > openBracketIdx + 1) j else -1
                if (c == '[' || c == '\n' || c == '\r' || c.isWhitespace()) return -1
            }
            return -1
        }

        private fun isZeroWidthClusterModifier(cp: Int): Boolean =
            cp == 0xFE0E ||
                cp == 0xFE0F ||
                cp == 0x20E3 ||
                cp in 0x1F3FB..0x1F3FF ||
                cp in 0x0300..0x036F ||
                cp in 0x1AB0..0x1AFF ||
                cp in 0x20D0..0x20FF ||
                cp in 0xE0020..0xE007F

        private fun codePointWidthUnits(cp: Int): Float = when {
            cp == '\t'.code -> 2.0f
            cp <= 0x7F -> if (cp == ' '.code || cp == 'i'.code || cp == 'l'.code || cp == '.'.code || cp == ','.code) 0.35f else 0.56f
            cp in 0xFF61..0xFFDC -> 0.55f // 半角片假名/半角符号
            cp in 0xFF00..0xFFEF ||
                cp in 0x3000..0x9FFF ||
                cp in 0x3400..0x4DBF ||
                cp in 0xAC00..0xD7AF ||
                cp in 0x20000..0x2FA1F -> 1.0f
            cp >= 0x1F000 || cp in 0x2600..0x27BF -> 1.15f // 单个 Emoji 图标
            else -> 0.85f
        }

        fun resolveClassicBindMethod(textViewClass: Class<*>): Method? =
            KavaMemberLookup.declaredMethods(textViewClass, makeAccessible = true) { method ->
                !method.isStatic &&
                    !method.isSynthetic &&
                    !method.isBridge &&
                    method.returnType == Void.TYPE &&
                    method.parameterCount == 4 &&
                    method.parameterTypes[0] == CharSequence::class.java &&
                    method.parameterTypes[1] == Boolean::class.javaPrimitiveType &&
                    method.parameterTypes[2] == Boolean::class.javaPrimitiveType &&
                    method.parameterTypes[3] == Boolean::class.javaPrimitiveType
            }.singleOrNull()

        fun resolveClassicSetExpandableTextMethod(textViewClass: Class<*>): Method? =
            KavaMemberLookup.methodOrNull(textViewClass, "setExpandableText", CharSequence::class.java)
                ?.takeIf { !it.isStatic && it.returnType == Void.TYPE }

        fun resolveComposeConstructor(
            modelClass: Class<*>,
            styleClass: Class<*>
        ): ComposeConstructorSpec? {
            val matches = modelClass.declaredConstructors.mapNotNull { ctor ->
                val params = ctor.parameterTypes
                if (params.size < 15) return@mapNotNull null
                if (params.last().name == "kotlin.jvm.internal.DefaultConstructorMarker") return@mapNotNull null
                if (params[0] != Long::class.javaPrimitiveType || params[1] != Long::class.javaPrimitiveType) {
                    return@mapNotNull null
                }
                val styleIdx = params.indexOf(styleClass)
                if (styleIdx < 5) return@mapNotNull null
                val rawTextIdx = styleIdx - 1
                val expandedIdx = styleIdx + 1
                if (params[rawTextIdx] != String::class.java ||
                    expandedIdx >= params.size ||
                    params[expandedIdx] != Boolean::class.javaPrimitiveType
                ) {
                    return@mapNotNull null
                }
                val intIndices = params.indices.filter { params[it] == Int::class.javaPrimitiveType }
                if (intIndices.size != 1) return@mapNotNull null
                val maxLinesIdx = intIndices.single()
                val collapseIdx = maxLinesIdx + 2
                val pictureFoldedIdx = maxLinesIdx + 3
                if (pictureFoldedIdx >= params.size) return@mapNotNull null
                if (params[maxLinesIdx + 1] != params[collapseIdx]) return@mapNotNull null
                if (params[pictureFoldedIdx] != Boolean::class.javaPrimitiveType) return@mapNotNull null
                ctor.isAccessible = true
                ComposeConstructorSpec(
                    constructor = ctor,
                    rawTextIdx = rawTextIdx,
                    styleIdx = styleIdx,
                    expandedIdx = expandedIdx,
                    maxLinesIdx = maxLinesIdx,
                    collapseIdx = collapseIdx,
                    pictureFoldedIdx = pictureFoldedIdx
                )
            }
            return matches.singleOrNull()
        }

        /**
         * 匹配 Kotlin data class 的实例 `copy(...)` 与静态 `copy$default(...)`（含 R8 改名或保留 `ACC_SYNTHETIC` 的静态拷贝方法）。
         * 必须返回 `modelClass`，绝不依赖单一固定参数偏移，避免 R8 裁剪未用参数或保留合成标记导致漏拦截。
         */
        fun resolveComposeCopyMethods(modelClass: Class<*>): List<Method> =
            KavaMemberLookup.declaredMethods(modelClass, makeAccessible = true) { method ->
                if (method.isBridge || method.returnType != modelClass) return@declaredMethods false
                if (!method.isStatic) {
                    !method.isSynthetic && method.name == "copy"
                } else {
                    val params = method.parameterTypes
                    if (params.size < 2 || params[0] != modelClass) return@declaredMethods false
                    val isKotlinCopyDefault = params.size >= 3 &&
                        params[params.lastIndex - 1] == Int::class.javaPrimitiveType &&
                        params[params.lastIndex] == Any::class.java
                    val isShrunkCopy = !method.isSynthetic &&
                        params.drop(1).any { it == Boolean::class.javaPrimitiveType }
                    isKotlinCopyDefault || isShrunkCopy || method.name.startsWith("copy")
                }
            }.sortedBy { it.toGenericString() }
    }
}

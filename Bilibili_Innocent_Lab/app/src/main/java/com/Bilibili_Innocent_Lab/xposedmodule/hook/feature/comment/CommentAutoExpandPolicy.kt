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
 *    本策略结合屏幕有效宽度与字体缩放估算视觉行数，分三档处理：
 *    - 明显超行或带折图（`pictureFolded`）：置 `expanded = true`（全文 + 原生“收起”）；
 *    - 临界行数：放开 `maxLines = Int.MAX_VALUE`（保持 `expanded = false`，全文可见且绝不误挂“收起”）；
 *    - 短评论 / 已手动收起 / `EXPOSED_CHILD` 预览：原样放行。
 */
internal class CommentAutoExpandPolicy(
    private val maxTrackedEntries: Int = DEFAULT_MAX_TRACKED_ENTRIES
) {
    private val classicCollapsed = LinkedHashSet<TextFingerprint>()
    private val composeCollapsed = LinkedHashSet<ComposeCommentKey>()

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
                if (bound.length <= 0 || displayed.length < bound.length) return false
                for (i in 0 until bound.prefix.length) {
                    if (displayed[i] != bound.prefix[i]) return false
                }
                return fnv1a64(displayed, bound.length) == bound.hash64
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
    )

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

    @Synchronized
    fun onComposeCopyState(cardId: Long, commentId: Long, expanded: Boolean) {
        val key = ComposeCommentKey(cardId, commentId)
        if (expanded) {
            composeCollapsed.remove(key)
        } else {
            recordLru(composeCollapsed, key)
        }
    }

    @Synchronized
    fun isComposeManuallyCollapsed(cardId: Long, commentId: Long): Boolean =
        ComposeCommentKey(cardId, commentId) in composeCollapsed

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
        if (key in composeCollapsed) return ComposeDecision.KEEP_DEFAULT

        if (pictureFolded) return ComposeDecision.EXPAND_WITH_COLLAPSE
        if (rawText.isNullOrEmpty()) return ComposeDecision.KEEP_DEFAULT

        val textSp = if (styleName == STYLE_IMAGE_VIEWER) 13f else 15f
        val safeFontScale = fontScale.coerceIn(0.75f, 2.0f)
        val safeWidthDp = contentWidthDp.coerceIn(220f, 520f)
        val charsPerLine = (safeWidthDp / (textSp * safeFontScale)).coerceAtLeast(10f)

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
            while (i < len) {
                val ch = rawText[i]
                if (ch == '\r') {
                    i++
                    continue
                }
                if (ch == '\n') {
                    totalLines += if (currentLineUnits <= 0f) 1f else ceil(currentLineUnits / charsPerLine)
                    currentLineUnits = 0f
                    explicitLines++
                    i++
                    continue
                }
                currentLineUnits += charWidthUnits(ch)
                i++
            }
            if (currentLineUnits > 0f || totalLines == 0f) {
                totalLines += if (currentLineUnits <= 0f) 1f else (currentLineUnits / charsPerLine)
            }
            return LineMetrics(explicitLines = explicitLines, estimatedLines = totalLines)
        }

        private fun charWidthUnits(ch: Char): Float = when {
            ch.code <= 0x7F -> if (ch == ' ' || ch == '\t' || ch == 'i' || ch == 'l' || ch == '.' || ch == ',') 0.35f else 0.56f
            ch in '\uFF00'..'\uFFEF' || ch in '\u3000'..'\u9FFF' || ch in '\uAC00'..'\uD7AF' -> 1.0f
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
            KavaMemberLookup.declaredMethodOrNull(textViewClass, "setExpandableText", CharSequence::class.java)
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

        fun resolveComposeCopyMethods(modelClass: Class<*>): List<Method> =
            KavaMemberLookup.declaredMethods(modelClass, makeAccessible = true) { method ->
                !method.isSynthetic &&
                    !method.isBridge &&
                    method.returnType == modelClass &&
                    (
                        (method.isStatic && method.parameterCount >= 2 &&
                            method.parameterTypes[0] == modelClass &&
                            method.parameterTypes[1] == Boolean::class.javaPrimitiveType) ||
                            (!method.isStatic && method.name == "copy")
                        )
            }.sortedBy { it.toGenericString() }
    }
}

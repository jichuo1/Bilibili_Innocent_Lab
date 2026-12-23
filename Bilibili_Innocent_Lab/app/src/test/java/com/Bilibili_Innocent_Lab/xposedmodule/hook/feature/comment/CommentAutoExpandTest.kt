// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.comment

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CommentAutoExpandTest {

    private enum class FakeStyle {
        LIST,
        DETAIL_ROOT,
        DETAIL,
        DIALOG,
        EXPOSED_CHILD,
        IMAGE_VIEWER
    }

    private class FakeRichText

    private class FakeExpandableTextView {
        fun X(text: CharSequence?, collapsed: Boolean, ellipsize: Boolean, showAction: Boolean) = Unit
        private fun setExpandableText(text: CharSequence?) = Unit
    }

    private class FakeComposeModel(
        val cardId: Long,
        val commentId: Long,
        val rootId: Long,
        val parentId: Long,
        val dialogId: Any?,
        val rawText: String,
        val style: FakeStyle,
        val expanded: Boolean,
        val translation: Any?,
        val origin: FakeRichText,
        val translated: FakeRichText?,
        val adLinks: List<Any>?,
        val translatedAdLinks: List<Any>?,
        val maxLines: Int,
        val truncation: FakeRichText?,
        val collapse: FakeRichText?,
        val pictureFolded: Boolean
    ) {
        companion object {
            @JvmStatic
            fun b(
                orig: FakeComposeModel,
                expanded: Boolean,
                translation: Any?,
                translated: FakeRichText?,
                links: List<Any>?,
                truncation: FakeRichText?,
                mask: Int
            ): FakeComposeModel = orig
        }
    }

    @Test
    fun `classic policy auto-expands initially and honors manual collapse and re-expand`() {
        val policy = CommentAutoExpandPolicy(maxTrackedEntries = 4)
        val fullText = "第一行长评论内容\n第二行长评论内容\n第三行长评论内容\n第四行长评论内容\n第五行长评论内容\n第六行长评论内容\n第七行长评论内容"
        val fp = CommentAutoExpandPolicy.TextFingerprint.from(fullText)

        assertTrue(policy.shouldAutoExpandClassic(fp, isCollapsed = true, showActionSpan = true))
        assertFalse(policy.shouldAutoExpandClassic(fp, isCollapsed = true, showActionSpan = false))
        assertFalse(policy.shouldAutoExpandClassic(fp, isCollapsed = false, showActionSpan = true))

        // User taps "收起" -> displayed text is truncated and no longer starts with fullText
        policy.onClassicUserToggle(fp, "第一行长评论内容\n第二行长评论内容...\n展开")
        assertTrue(policy.isClassicManuallyCollapsed(fp))
        assertFalse(policy.shouldAutoExpandClassic(fp, isCollapsed = true, showActionSpan = true))

        // User taps "展开" -> displayed text starts with fullText followed by "\n收起"
        policy.onClassicUserToggle(fp, "$fullText\n收起")
        assertFalse(policy.isClassicManuallyCollapsed(fp))
        assertTrue(policy.shouldAutoExpandClassic(fp, isCollapsed = true, showActionSpan = true))
    }

    @Test
    fun `compose policy avoids spurious collapse on short comments and expands long comments cleanly`() {
        val policy = CommentAutoExpandPolicy()

        // Short comment: must stay default (no spurious "收起")
        assertEquals(
            CommentAutoExpandPolicy.ComposeDecision.KEEP_DEFAULT,
            policy.decideComposeExpansion(
                cardId = 1L,
                commentId = 10L,
                rawText = "哈哈哈哈不错",
                styleName = "LIST",
                expanded = false,
                maxLines = 6,
                hasCollapseSpan = true,
                pictureFolded = false,
                contentWidthDp = 315f,
                fontScale = 1f
            )
        )

        // Borderline comment (~6 lines): unbind maxLines without appending "收起"
        val borderline = "测".repeat(126) // 315 / 15 = 21 chars/line -> ~6.0 lines
        assertEquals(
            CommentAutoExpandPolicy.ComposeDecision.UNBOUND_MAX_LINES,
            policy.decideComposeExpansion(
                cardId = 1L,
                commentId = 11L,
                rawText = borderline,
                styleName = "LIST",
                expanded = false,
                maxLines = 6,
                hasCollapseSpan = true,
                pictureFolded = false,
                contentWidthDp = 315f,
                fontScale = 1f
            )
        )

        // Clearly long comment (explicit newlines > maxLines): expand with native "收起"
        val longMultiline = "1\n2\n3\n4\n5\n6\n7"
        assertEquals(
            CommentAutoExpandPolicy.ComposeDecision.EXPAND_WITH_COLLAPSE,
            policy.decideComposeExpansion(
                cardId = 1L,
                commentId = 12L,
                rawText = longMultiline,
                styleName = "LIST",
                expanded = false,
                maxLines = 6,
                hasCollapseSpan = true,
                pictureFolded = false,
                contentWidthDp = 315f,
                fontScale = 1f
            )
        )

        // Folded picture comment: always expand with collapse
        assertEquals(
            CommentAutoExpandPolicy.ComposeDecision.EXPAND_WITH_COLLAPSE,
            policy.decideComposeExpansion(
                cardId = 1L,
                commentId = 13L,
                rawText = "看图",
                styleName = "LIST",
                expanded = false,
                maxLines = 6,
                hasCollapseSpan = true,
                pictureFolded = true,
                contentWidthDp = 315f,
                fontScale = 1f
            )
        )

        // EXPOSED_CHILD preview stays compact
        assertEquals(
            CommentAutoExpandPolicy.ComposeDecision.KEEP_DEFAULT,
            policy.decideComposeExpansion(
                cardId = 1L,
                commentId = 14L,
                rawText = longMultiline,
                styleName = "EXPOSED_CHILD",
                expanded = false,
                maxLines = 2,
                hasCollapseSpan = true,
                pictureFolded = false,
                contentWidthDp = 315f,
                fontScale = 1f
            )
        )

        // Manual collapse via copy(expanded = false) keeps comment collapsed on re-parse
        policy.onComposeCopyState(1L, 12L, expanded = false)
        assertTrue(policy.isComposeManuallyCollapsed(1L, 12L))
        assertEquals(
            CommentAutoExpandPolicy.ComposeDecision.KEEP_DEFAULT,
            policy.decideComposeExpansion(
                cardId = 1L,
                commentId = 12L,
                rawText = longMultiline,
                styleName = "LIST",
                expanded = false,
                maxLines = 6,
                hasCollapseSpan = true,
                pictureFolded = false,
                contentWidthDp = 315f,
                fontScale = 1f
            )
        )

        // Manual re-expand clears collapse memory
        policy.onComposeCopyState(1L, 12L, expanded = true)
        assertFalse(policy.isComposeManuallyCollapsed(1L, 12L))
    }

    @Test
    fun `lru evicts oldest entries when cap is exceeded`() {
        val policy = CommentAutoExpandPolicy(maxTrackedEntries = 2)
        policy.onComposeCopyState(1L, 1L, expanded = false)
        policy.onComposeCopyState(1L, 2L, expanded = false)
        policy.onComposeCopyState(1L, 3L, expanded = false)

        assertFalse(policy.isComposeManuallyCollapsed(1L, 1L))
        assertTrue(policy.isComposeManuallyCollapsed(1L, 2L))
        assertTrue(policy.isComposeManuallyCollapsed(1L, 3L))
    }

    @Test
    fun `structural resolvers match classic and compose comment members`() {
        assertEquals(
            "X",
            CommentAutoExpandPolicy.resolveClassicBindMethod(FakeExpandableTextView::class.java)?.name
        )
        assertEquals(
            "setExpandableText",
            CommentAutoExpandPolicy.resolveClassicSetExpandableTextMethod(FakeExpandableTextView::class.java)?.name
        )

        val ctorSpec = CommentAutoExpandPolicy.resolveComposeConstructor(
            FakeComposeModel::class.java,
            FakeStyle::class.java
        )
        assertNotNull(ctorSpec)
        assertEquals(5, ctorSpec!!.rawTextIdx)
        assertEquals(6, ctorSpec.styleIdx)
        assertEquals(7, ctorSpec.expandedIdx)
        assertEquals(13, ctorSpec.maxLinesIdx)
        assertEquals(15, ctorSpec.collapseIdx)
        assertEquals(16, ctorSpec.pictureFoldedIdx)

        val copies = CommentAutoExpandPolicy.resolveComposeCopyMethods(FakeComposeModel::class.java)
        assertEquals(listOf("b"), copies.map { it.name })
    }
}

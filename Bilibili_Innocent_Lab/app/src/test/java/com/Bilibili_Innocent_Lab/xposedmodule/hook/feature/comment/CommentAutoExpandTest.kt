// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.comment

import android.graphics.Canvas
import com.Bilibili_Innocent_Lab.xposedmodule.hook.HookPointRegistry
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.CommentAutoExpandFeatureInstaller
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.FeatureInstallResult
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.HookEnvironment
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.PlayerPortTestRegistrar
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CommentAutoExpandTest {

    private class FakeExpandableTextView {
        fun X(text: CharSequence, isCollapsed: Boolean, flag2: Boolean, showActionSpan: Boolean) = Unit
        fun setExpandableText(text: CharSequence) = Unit
        fun onDraw(canvas: Canvas) = Unit
        fun other(text: CharSequence) = Unit
    }

    private enum class FakeStyle {
        LIST,
        EXPOSED_CHILD,
        DETAIL_ROOT,
        IMAGE_VIEWER
    }

    private class FakeRichText
    private class FakeActionSpan

    @Suppress("UNUSED_PARAMETER")
    private class FakeComposeModel(
        val cardId: Long,
        val commentId: Long,
        val p2: Any?,
        val p3: Any?,
        val p4: Any?,
        val rawText: String,
        val style: FakeStyle,
        val expanded: Boolean,
        val p8: FakeRichText?,
        val p9: FakeRichText?,
        val p10: FakeRichText?,
        val p11: FakeRichText?,
        val p12: Any?,
        val maxLines: Int,
        val expandSpan: FakeActionSpan?,
        val collapseSpan: FakeActionSpan?,
        val pictureFolded: Boolean,
        val p17: Boolean,
        val p18: Any?
    ) {
        companion object {
            @JvmStatic
            fun b(orig: FakeComposeModel, expanded: Boolean, mask: Int): FakeComposeModel = orig

            @JvmStatic
            fun `copy$default`(
                orig: FakeComposeModel,
                cardId: Long,
                expanded: Boolean,
                mask: Int,
                marker: Any?
            ): FakeComposeModel = orig
        }
    }

    @Suppress("UNUSED_PARAMETER")
    private class FakeComposeModelWithoutCopy(
        val cardId: Long,
        val commentId: Long,
        val p2: Any?,
        val p3: Any?,
        val p4: Any?,
        val rawText: String,
        val style: FakeStyle,
        val expanded: Boolean,
        val p8: FakeRichText?,
        val p9: FakeRichText?,
        val p10: FakeRichText?,
        val p11: FakeRichText?,
        val p12: Any?,
        val maxLines: Int,
        val expandSpan: FakeActionSpan?,
        val collapseSpan: FakeActionSpan?,
        val pictureFolded: Boolean,
        val p17: Boolean,
        val p18: Any?
    )

    @Test
    fun `classic policy auto-expands long comments respects manual collapse and handles rich-text cues`() {
        val policy = CommentAutoExpandPolicy(maxTrackedEntries = 4)
        val rawLong = "这是一条非常长的评论正文".repeat(12)
        val fp = CommentAutoExpandPolicy.TextFingerprint.from(rawLong)

        assertTrue(policy.shouldAutoExpandClassic(fp, isCollapsed = true, showActionSpan = true))
        assertFalse(policy.shouldAutoExpandClassic(fp, isCollapsed = true, showActionSpan = false))
        assertFalse(policy.shouldAutoExpandClassic(fp, isCollapsed = false, showActionSpan = true))

        // User taps "收起" -> displayed text is truncated and ends with "展开"
        policy.onClassicUserToggle(fp, rawLong.take(60) + "...展开")
        assertTrue(policy.isClassicManuallyCollapsed(fp))
        assertFalse(policy.shouldAutoExpandClassic(fp, isCollapsed = true, showActionSpan = true))

        // User taps "展开" -> even if host normalized rich text length (e.g., ImageSpan replaced shortcode),
        // trailing "收起" cue clears manual collapse state.
        policy.onClassicUserToggle(fp, rawLong.take(80) + "  收起")
        assertFalse(policy.isClassicManuallyCollapsed(fp))
        assertTrue(policy.shouldAutoExpandClassic(fp, isCollapsed = true, showActionSpan = true))
    }

    @Test
    fun `compose policy avoids spurious collapse on short emoji shortcode and borderline comments`() {
        val policy = CommentAutoExpandPolicy(maxTrackedEntries = 4)

        // Short comment: stays KEEP_DEFAULT so Compose never appends spurious "收起"
        assertEquals(
            CommentAutoExpandPolicy.ComposeDecision.KEEP_DEFAULT,
            policy.decideComposeExpansion(
                cardId = 1L,
                commentId = 10L,
                rawText = "好耶，支持一下！",
                styleName = "LIST",
                expanded = false,
                maxLines = 6,
                hasCollapseSpan = true,
                pictureFolded = false,
                contentWidthDp = 315f,
                fontScale = 1f
            )
        )

        // Short comment packed with ZWJ family emoji and Bilibili shortcodes must NOT be over-estimated as long!
        val emojiAndShortcodes = "👨‍👩‍👧‍👦👨‍👩‍👧‍👦[doge][笑哭][妙啊][星星眼] 哈哈"
        assertEquals(
            CommentAutoExpandPolicy.ComposeDecision.KEEP_DEFAULT,
            policy.decideComposeExpansion(
                cardId = 1L,
                commentId = 101L,
                rawText = emojiAndShortcodes,
                styleName = "LIST",
                expanded = false,
                maxLines = 6,
                hasCollapseSpan = true,
                pictureFolded = false,
                contentWidthDp = 315f,
                fontScale = 1f
            )
        )

        // Borderline (~6 lines at 315dp / 15sp = 21 chars/line -> ~126 chars): UNBOUND_MAX_LINES (no spurious "收起")
        val borderline = "测".repeat(126)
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

        // Clearly long multiline comment (> 6 lines): EXPAND_WITH_COLLAPSE
        val longMultiline = (1..9).joinToString("\n") { "第 $it 行评论内容测试" }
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

        // Large fontScale (2.0f) on narrow screen (220dp -> 7.3 chars/line) expands 60-char comment cleanly
        assertEquals(
            CommentAutoExpandPolicy.ComposeDecision.EXPAND_WITH_COLLAPSE,
            policy.decideComposeExpansion(
                cardId = 1L,
                commentId = 120L,
                rawText = "大字体长评论测试内容".repeat(6),
                styleName = "LIST",
                expanded = false,
                maxLines = 6,
                hasCollapseSpan = true,
                pictureFolded = false,
                contentWidthDp = 220f,
                fontScale = 2.0f
            )
        )

        // Picture folded comment expands even if text is short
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
    }

    @Test
    fun `compose copy state transition ignores unrelated false-to-false copy and untrackable zero keys`() {
        val policy = CommentAutoExpandPolicy(maxTrackedEntries = 4)
        val longMultiline = (1..9).joinToString("\n") { "第 $it 行评论内容测试" }

        // Unrelated copy (e.g. translation/adLinks update) while comment was never expanded (false -> false)
        // must NOT lock comment as manually collapsed!
        policy.onComposeObservedState(1L, 12L, finalExpanded = false)
        policy.onComposeCopyState(1L, 12L, newExpanded = false)
        assertFalse(policy.isComposeManuallyCollapsed(1L, 12L))

        // Once expanded (observed true), copy(expanded = false) IS a real manual collapse!
        policy.onComposeObservedState(1L, 12L, finalExpanded = true)
        policy.onComposeCopyState(1L, 12L, newExpanded = false)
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
        policy.onComposeCopyState(1L, 12L, newExpanded = true)
        assertFalse(policy.isComposeManuallyCollapsed(1L, 12L))

        // Placeholder (0L, 0L) key never pollutes manual collapse tracker
        policy.onComposeObservedState(0L, 0L, finalExpanded = true)
        policy.onComposeCopyState(0L, 0L, newExpanded = false)
        assertFalse(policy.isComposeManuallyCollapsed(0L, 0L))
    }

    @Test
    fun `lru evicts oldest entries when cap is exceeded`() {
        val policy = CommentAutoExpandPolicy(maxTrackedEntries = 2)
        for (id in 1L..3L) {
            policy.onComposeObservedState(1L, id, finalExpanded = true)
            policy.onComposeCopyState(1L, id, newExpanded = false)
        }

        assertFalse(policy.isComposeManuallyCollapsed(1L, 1L))
        assertTrue(policy.isComposeManuallyCollapsed(1L, 2L))
        assertTrue(policy.isComposeManuallyCollapsed(1L, 3L))
    }

    @Test
    fun `structural resolvers match classic bind and both shrunk and default compose copy methods`() {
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

        val copyNames = CommentAutoExpandPolicy.resolveComposeCopyMethods(FakeComposeModel::class.java)
            .map { it.name }.toSet()
        assertTrue("b" in copyNames)
        assertTrue("copy\$default" in copyNames)
    }

    @Test
    fun `installer fails closed on compose without copy guard and reports coverage accurately`() {
        fun loaderWith(mapping: Map<String, Class<*>>): ClassLoader = object : ClassLoader(javaClass.classLoader) {
            override fun loadClass(name: String, resolve: Boolean): Class<*> =
                mapping[name] ?: if (name.startsWith("com.bilibili.") || name.startsWith("kntr.")) {
                    throw ClassNotFoundException(name)
                } else {
                    super.loadClass(name, resolve)
                }
        }

        fun runInstall(loader: ClassLoader): Pair<FeatureInstallResult, Map<String, String>> {
            val status = mutableMapOf<String, String>()
            val env = HookEnvironment(
                processName = "tv.danmaku.bili",
                classLoader = loader,
                hookPoints = HookPointRegistry(loader),
                registrar = PlayerPortTestRegistrar(),
                logInfo = { _, _ -> },
                logError = { _, _ -> },
                reportStatus = { k, v -> status[k] = v }
            )
            return CommentAutoExpandFeatureInstaller(enabled = true).install(env) to status
        }

        // Both Classic + Compose present and valid -> 2/2 complete
        val (fullRes, fullStatus) = runInstall(
            loaderWith(
                mapOf(
                    CommentAutoExpandPolicy.CLASSIC_TEXT_VIEW_CLASS to FakeExpandableTextView::class.java,
                    CommentAutoExpandPolicy.KMP_RICH_TEXT_MODEL_CLASS to FakeComposeModel::class.java,
                    CommentAutoExpandPolicy.KMP_COMMENT_STYLE_CLASS to FakeStyle::class.java
                )
            )
        )
        assertTrue(fullRes is FeatureInstallResult.Installed && fullRes.complete && fullRes.hookCount == 2)
        assertEquals("success", fullStatus["comment_auto_expand_status"])

        // Compose model without any copy method fails closed -> partial:1/2 (never breaks manual collapse)
        val (partialRes, partialStatus) = runInstall(
            loaderWith(
                mapOf(
                    CommentAutoExpandPolicy.CLASSIC_TEXT_VIEW_CLASS to FakeExpandableTextView::class.java,
                    CommentAutoExpandPolicy.KMP_RICH_TEXT_MODEL_CLASS to FakeComposeModelWithoutCopy::class.java,
                    CommentAutoExpandPolicy.KMP_COMMENT_STYLE_CLASS to FakeStyle::class.java
                )
            )
        )
        assertTrue(partialRes is FeatureInstallResult.Installed && !partialRes.complete && partialRes.hookCount == 1)
        assertEquals("partial:1/2", partialStatus["comment_auto_expand_status"])
    }
}

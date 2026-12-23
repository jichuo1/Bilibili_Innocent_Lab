// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature

import android.content.res.Resources
import android.graphics.Canvas
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.comment.CommentAutoExpandPolicy
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.KavaMemberLookup
import java.util.Collections
import java.util.WeakHashMap
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 自动展开长评论（独立开关，默认关闭；支持手动“收起”）。
 *
 * 按评论容器家族双链覆盖（8.84–9.25+，零硬编码版本号、零混淆方法/字段名）：
 * 1. **Classic View（`CommentExpandableTextView`，8.84–9.25+）**：
 *    - 结构匹配唯一 4 参绑定方法 `(CharSequence, boolean, boolean, boolean) -> void`，
 *      当 `isCollapsed == true && showActionSpan == true` 且未被用户手动收起时翻为 `false`；
 *    - 借助未混淆的 `onDraw(Canvas)` 与 `setExpandableText(CharSequence)` 区分系统渲染与用户点击
 *      “收起/展开”，将手动收起状态记入有界 LRU（弱键表仅保存不可变指纹，零 View 强引用泄漏）。
 * 2. **KMP Compose（`CommentRichTextRendererModel`，9.01–9.25+）**：
 *    - 挂接 `copy` / 静态 `copy$default` 建立线程局部深度守卫，并在主构造函数中按三档策略自动展开长评论，
 *      同时把用户在 `copy` 中触发的手动“收起/展开”同步到有界 LRU，避免重组/滚动回弹。
 */
internal class CommentAutoExpandFeatureInstaller(
    private val enabled: Boolean
) : FeatureInstaller {

    override val id: String = ID
    override val capabilityIds: List<String> = if (enabled) listOf(ID) else emptyList()

    override fun install(environment: HookEnvironment): FeatureInstallResult {
        if (!enabled) {
            environment.reportStatus(CHANNEL_STATUS, "disabled")
            return FeatureInstallResult.Skipped("disabled")
        }
        if (environment.processName != TARGET_PACKAGE) {
            return FeatureInstallResult.Skipped("non-main-process")
        }
        val loader = environment.classLoader ?: return missing(environment, "missing-class-loader")

        val policy = CommentAutoExpandPolicy()
        val loggedError = AtomicBoolean(false)
        val observedOnce = AtomicBoolean(false)
        fun markObserved() {
            if (observedOnce.compareAndSet(false, true)) {
                environment.reportRuntimeEvidence(ID, FeatureRuntimeStage.OBSERVED)
            }
        }
        fun markApplied() {
            markObserved()
            environment.reportRuntimeEvidence(ID, FeatureRuntimeStage.APPLIED)
        }
        fun logFailure(stage: String, err: Throwable) {
            environment.reportRuntimeEvidence(ID, FeatureRuntimeStage.ERROR)
            if (loggedError.compareAndSet(false, true)) {
                environment.logError(
                    "${ID}_$stage",
                    "[BIL] 自动展开长评论异常($stage): ${err.javaClass.simpleName}"
                )
            }
        }

        var expected = 0
        var installed = 0

        // 1. Classic View 评论容器（8.84–9.25+ 均存在）
        val classicClass = KavaMemberLookup.classOrNull(loader, CommentAutoExpandPolicy.CLASSIC_TEXT_VIEW_CLASS)
        if (classicClass != null) {
            expected++
            if (installClassicFamily(environment, classicClass, policy, ::markApplied, ::logFailure)) {
                installed++
            }
        }

        // 2. KMP Compose 评论容器（9.01–9.25+ 存在）
        val composeModelClass = KavaMemberLookup.classOrNull(loader, CommentAutoExpandPolicy.KMP_RICH_TEXT_MODEL_CLASS)
        if (composeModelClass != null) {
            expected++
            if (installComposeFamily(environment, loader, composeModelClass, policy, ::markApplied, ::logFailure)) {
                installed++
            }
        }

        val finalExpected = maxOf(expected, 1)
        environment.reportCapabilityCoverage(ID, true, installed, finalExpected)
        if (installed == 0) {
            environment.reportStatus(CHANNEL_STATUS, "missing-targets")
            return FeatureInstallResult.Skipped("missing-comment-auto-expand-targets")
        }
        environment.reportRuntimeEvidence(ID, FeatureRuntimeStage.ADAPTED)
        val complete = installed == finalExpected
        environment.reportStatus(CHANNEL_STATUS, if (complete) "success" else "partial:$installed/$finalExpected")
        return FeatureInstallResult.Installed(installed, complete = complete)
    }

    private fun installClassicFamily(
        environment: HookEnvironment,
        textViewClass: Class<*>,
        policy: CommentAutoExpandPolicy,
        onApplied: () -> Unit,
        onError: (String, Throwable) -> Unit
    ): Boolean {
        val bindMethod = CommentAutoExpandPolicy.resolveClassicBindMethod(textViewClass) ?: return false
        val setExpandableTextMethod = CommentAutoExpandPolicy.resolveClassicSetExpandableTextMethod(textViewClass)
            ?: return false
        val onDrawMethod = KavaMemberLookup.declaredMethodOrNull(textViewClass, "onDraw", Canvas::class.java)
            ?: return false

        val inBindDepth = ThreadLocal<Int>()
        val inDrawDepth = ThreadLocal<Int>()
        val boundByView = Collections.synchronizedMap(
            WeakHashMap<Any, CommentAutoExpandPolicy.TextFingerprint>()
        )

        val bindOk = runCatching {
            environment.registrar.exact(
                "$ID.classic.bind",
                textViewClass,
                bindMethod.name,
                *bindMethod.parameterTypes
            ) {
                before {
                    pushDepth(inBindDepth)
                    val view = instance ?: return@before
                    val raw = argOrNull(0) as? CharSequence ?: ""
                    val isCollapsed = argOrNull(1) as? Boolean ?: return@before
                    val showActionSpan = argOrNull(3) as? Boolean ?: return@before
                    val fingerprint = CommentAutoExpandPolicy.TextFingerprint.from(raw)
                    boundByView[view] = fingerprint
                    if (policy.shouldAutoExpandClassic(fingerprint, isCollapsed, showActionSpan)) {
                        setArg(1, false)
                        onApplied()
                    }
                }
                after {
                    popDepth(inBindDepth)
                }
            }
            true
        }.getOrElse {
            onError("classic_bind", it)
            false
        }
        if (!bindOk) return false

        val drawOk = runCatching {
            environment.registrar.exact(
                "$ID.classic.on_draw",
                textViewClass,
                onDrawMethod.name,
                Canvas::class.java
            ) {
                before { pushDepth(inDrawDepth) }
                after { popDepth(inDrawDepth) }
            }
            true
        }.getOrElse {
            onError("classic_draw", it)
            false
        }

        val toggleOk = if (drawOk) {
            runCatching {
                environment.registrar.exact(
                    "$ID.classic.set_expandable_text",
                    textViewClass,
                    setExpandableTextMethod.name,
                    CharSequence::class.java
                ) {
                    before {
                        if (depthOf(inBindDepth) > 0 || depthOf(inDrawDepth) > 0) return@before
                        val view = instance ?: return@before
                        val displayed = argOrNull(0) as? CharSequence ?: return@before
                        val bound = boundByView[view] ?: return@before
                        policy.onClassicUserToggle(bound, displayed)
                    }
                }
                true
            }.getOrElse {
                onError("classic_toggle", it)
                false
            }
        } else {
            false
        }

        return bindOk && drawOk && toggleOk
    }

    private fun installComposeFamily(
        environment: HookEnvironment,
        loader: ClassLoader,
        modelClass: Class<*>,
        policy: CommentAutoExpandPolicy,
        onApplied: () -> Unit,
        onError: (String, Throwable) -> Unit
    ): Boolean {
        val styleClass = KavaMemberLookup.classOrNull(loader, CommentAutoExpandPolicy.KMP_COMMENT_STYLE_CLASS)
            ?: return false
        val ctorSpec = CommentAutoExpandPolicy.resolveComposeConstructor(modelClass, styleClass)
            ?: return false
        val copyMethods = CommentAutoExpandPolicy.resolveComposeCopyMethods(modelClass)

        val inCopyDepth = ThreadLocal<Int>()

        var hookedCopies = 0
        copyMethods.forEachIndexed { idx, copyMethod ->
            val ok = runCatching {
                environment.registrar.exact(
                    "$ID.compose.copy.$idx",
                    modelClass,
                    copyMethod.name,
                    *copyMethod.parameterTypes
                ) {
                    before { pushDepth(inCopyDepth) }
                    after { popDepth(inCopyDepth) }
                }
                true
            }.getOrElse {
                onError("compose_copy_$idx", it)
                false
            }
            if (ok) hookedCopies++
        }
        if (copyMethods.isNotEmpty() && hookedCopies == 0) return false

        return runCatching {
            environment.registrar.constructor("$ID.compose.ctor", ctorSpec.constructor) {
                before {
                    val cardId = (argOrNull(0) as? Number)?.toLong() ?: return@before
                    val commentId = (argOrNull(1) as? Number)?.toLong() ?: return@before
                    val expanded = argOrNull(ctorSpec.expandedIdx) as? Boolean ?: return@before
                    val maxLines = (argOrNull(ctorSpec.maxLinesIdx) as? Number)?.toInt() ?: return@before
                    val hasCollapseSpan = argOrNull(ctorSpec.collapseIdx) != null

                    if (depthOf(inCopyDepth) > 0) {
                        if (hasCollapseSpan && maxLines in 1 until Int.MAX_VALUE) {
                            policy.onComposeCopyState(cardId, commentId, expanded)
                        }
                        return@before
                    }

                    val rawText = argOrNull(ctorSpec.rawTextIdx) as? String
                    val styleName = (argOrNull(ctorSpec.styleIdx) as? Enum<*>)?.name
                    val pictureFolded = argOrNull(ctorSpec.pictureFoldedIdx) as? Boolean ?: false
                    val (contentWidthDp, fontScale) = currentCommentViewportMetrics()

                    when (
                        policy.decideComposeExpansion(
                            cardId = cardId,
                            commentId = commentId,
                            rawText = rawText,
                            styleName = styleName,
                            expanded = expanded,
                            maxLines = maxLines,
                            hasCollapseSpan = hasCollapseSpan,
                            pictureFolded = pictureFolded,
                            contentWidthDp = contentWidthDp,
                            fontScale = fontScale
                        )
                    ) {
                        CommentAutoExpandPolicy.ComposeDecision.EXPAND_WITH_COLLAPSE -> {
                            setArg(ctorSpec.expandedIdx, true)
                            onApplied()
                        }
                        CommentAutoExpandPolicy.ComposeDecision.UNBOUND_MAX_LINES -> {
                            setArg(ctorSpec.maxLinesIdx, Int.MAX_VALUE)
                            onApplied()
                        }
                        CommentAutoExpandPolicy.ComposeDecision.KEEP_DEFAULT -> Unit
                    }
                }
            }
            true
        }.getOrElse {
            onError("compose_ctor", it)
            false
        }
    }

    private fun currentCommentViewportMetrics(): Pair<Float, Float> {
        val sysRes = runCatching { Resources.getSystem() }.getOrNull()
        val dm = sysRes?.displayMetrics
        val density = dm?.density?.takeIf { it > 0f } ?: 3f
        val minWidthPx = if (dm != null) minOf(dm.widthPixels, dm.heightPixels) else 1080
        val screenWidthDp = (minWidthPx / density).coerceIn(300f, 600f)
        val contentWidthDp = (screenWidthDp - COMMENT_HORIZONTAL_CHROME_DP).coerceAtLeast(220f)
        val fontScale = sysRes?.configuration?.fontScale?.takeIf { it > 0f } ?: 1f
        return contentWidthDp to fontScale
    }

    private fun pushDepth(slot: ThreadLocal<Int>) {
        slot.set((slot.get() ?: 0) + 1)
    }

    private fun popDepth(slot: ThreadLocal<Int>) {
        val current = slot.get() ?: 0
        if (current <= 1) {
            slot.remove()
        } else {
            slot.set(current - 1)
        }
    }

    private fun depthOf(slot: ThreadLocal<Int>): Int = slot.get() ?: 0

    private fun missing(environment: HookEnvironment, reason: String): FeatureInstallResult {
        environment.reportCapabilityCoverage(ID, true, 0, 1)
        environment.reportStatus(CHANNEL_STATUS, reason)
        return FeatureInstallResult.Skipped(reason)
    }

    companion object {
        const val ID = "comment_auto_expand"
        private const val CHANNEL_STATUS = "comment_auto_expand_status"
        private const val TARGET_PACKAGE = "tv.danmaku.bili"
        private const val COMMENT_HORIZONTAL_CHROME_DP = 76f
    }
}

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
import com.Bilibili_Innocent_Lab.xposedmodule.hook.modern.ReflectAccess
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.KavaMemberLookup
import io.github.jichuo1.meguviz.hook.api.ParameterAccess
import java.lang.reflect.Method
import java.util.Collections
import java.util.WeakHashMap
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 自动展开长评论（独立开关，默认关闭；支持手动“收起”）。
 *
 * 按评论容器家族双链覆盖（8.84–9.25+，零硬编码版本号、零混淆方法/字段名）：
 * 1. **Classic View（`CommentExpandableTextView`，8.84–9.25+）**：
 *    - 结构匹配唯一 4 参绑定方法 `(CharSequence, boolean, boolean, boolean) -> void`，
 *      当 `isCollapsed == true && showActionSpan == true` 且未被用户手动收起时翻为 `false`；
 *    - 使用零装箱 `ThreadLocal<IntArray>` 配合 `onDraw(Canvas)` 与 `setExpandableText(CharSequence)`
 *      区分系统渲染与用户手动点击“收起/展开”，将手动收起状态记入有界 LRU（零 View 强引用泄漏）。
 * 2. **KMP Compose（`CommentRichTextRendererModel`，9.01–9.25+）**：
 *    - 仅当 `copy` / 静态 `copy$default` 全部挂接成功时才启用构造自动展开（防止无法手动收起）；
 *    - 在主构造函数中按三档策略自动展开长评论，并基于 `copy` 前后真实展开态跃迁记录手动收起。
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
        val loggedStages = ConcurrentHashMap.newKeySet<String>()
        val observedOnce = AtomicBoolean(false)
        val appliedOnce = AtomicBoolean(false)
        fun markObserved() {
            if (observedOnce.compareAndSet(false, true)) {
                environment.reportRuntimeEvidence(ID, FeatureRuntimeStage.OBSERVED)
            }
        }
        fun markApplied() {
            markObserved()
            if (appliedOnce.compareAndSet(false, true)) {
                environment.reportRuntimeEvidence(ID, FeatureRuntimeStage.APPLIED)
            }
        }
        fun logFailure(stage: String, err: Throwable) {
            environment.reportRuntimeEvidence(ID, FeatureRuntimeStage.ERROR)
            if (loggedStages.add(stage)) {
                environment.logError(
                    "${ID}_$stage",
                    "[BIL] 自动展开长评论异常($stage): ${err.javaClass.simpleName}"
                )
            }
        }

        var expected = 0
        var installed = 0

        // 1. Classic View 评论容器（8.84–9.25+ 均存在，始终计入分母）
        expected++
        val classicClass = KavaMemberLookup.classOrNull(loader, CommentAutoExpandPolicy.CLASSIC_TEXT_VIEW_CLASS)
        if (classicClass != null &&
            installClassicFamily(environment, classicClass, policy, ::markObserved, ::markApplied, ::logFailure)
        ) {
            installed++
        }

        // 2. KMP Compose 评论容器（9.01–9.25+ 存在时计入分母并安装）
        val composeModelClass = KavaMemberLookup.classOrNull(loader, CommentAutoExpandPolicy.KMP_RICH_TEXT_MODEL_CLASS)
        if (composeModelClass != null) {
            expected++
            if (installComposeFamily(environment, loader, composeModelClass, policy, ::markObserved, ::markApplied, ::logFailure)) {
                installed++
            }
        }

        val ready = installed > 0
        environment.reportCapabilityCoverage(ID, ready, installed, expected)
        if (installed == 0) {
            environment.reportStatus(CHANNEL_STATUS, "missing-targets")
            return FeatureInstallResult.Skipped("missing-comment-auto-expand-targets")
        }
        environment.reportRuntimeEvidence(ID, FeatureRuntimeStage.ADAPTED)
        val complete = installed == expected
        environment.reportStatus(CHANNEL_STATUS, if (complete) "success" else "partial:$installed/$expected")
        return FeatureInstallResult.Installed(installed, complete = complete)
    }

    private fun installClassicFamily(
        environment: HookEnvironment,
        textViewClass: Class<*>,
        policy: CommentAutoExpandPolicy,
        onObserved: () -> Unit,
        onApplied: () -> Unit,
        onError: (String, Throwable) -> Unit
    ): Boolean {
        val bindMethod = CommentAutoExpandPolicy.resolveClassicBindMethod(textViewClass) ?: return false
        val setExpandableTextMethod = CommentAutoExpandPolicy.resolveClassicSetExpandableTextMethod(textViewClass)
            ?: return false
        val onDrawMethod = resolveClassicOnDrawMethod(textViewClass) ?: return false

        val inBindDepth = ThreadLocal.withInitial { IntArray(1) }
        val inDrawDepth = ThreadLocal.withInitial { IntArray(1) }
        val boundByView = Collections.synchronizedMap(
            WeakHashMap<Any, CommentAutoExpandPolicy.TextFingerprint>()
        )

        // 先挂 onDraw 与 setExpandableText，全部到位后再挂 bind（避免手动收起追踪缺失却继续强制展开）。
        val drawOk = runCatching {
            environment.registrar.exact(
                "$ID.classic.on_draw",
                onDrawMethod.declaringClass,
                onDrawMethod.name,
                Canvas::class.java
            ) {
                before(ParameterAccess.NO_ARGS) { pushDepth(inDrawDepth) }
                after(ParameterAccess.NO_ARGS) { popDepth(inDrawDepth) }
            }
            true
        }.getOrElse {
            onError("classic_draw", it)
            false
        }
        if (!drawOk) return false

        val toggleOk = runCatching {
            environment.registrar.exact(
                "$ID.classic.set_expandable_text",
                setExpandableTextMethod.declaringClass,
                setExpandableTextMethod.name,
                CharSequence::class.java
            ) {
                before(ParameterAccess.READ_ARGS_VIEW) {
                    if (depthOf(inBindDepth) > 0 || depthOf(inDrawDepth) > 0) return@before
                    val view = instance ?: return@before
                    val displayed = argOrNull(0) as? CharSequence ?: return@before
                    val bound = boundByView[view] ?: return@before
                    runCatching { policy.onClassicUserToggle(bound, displayed) }
                        .onFailure { onError("classic_toggle_run", it) }
                }
            }
            true
        }.getOrElse {
            onError("classic_toggle", it)
            false
        }
        if (!toggleOk) return false

        return runCatching {
            environment.registrar.exact(
                "$ID.classic.bind",
                bindMethod.declaringClass,
                bindMethod.name,
                *bindMethod.parameterTypes
            ) {
                before {
                    // 仅当 before 完整无异常返回后才保留递增后的深度，防止 ModernHookRuntime 跳过 after 导致深度永久卡死。
                    try {
                        val view = instance
                        val isCollapsed = argOrNull(1) as? Boolean
                        val showActionSpan = argOrNull(3) as? Boolean
                        if (view != null && isCollapsed != null && showActionSpan != null) {
                            if (!isCollapsed && !showActionSpan) {
                                boundByView.remove(view)
                            } else {
                                onObserved()
                                val raw = argOrNull(0) as? CharSequence ?: ""
                                val fingerprint = CommentAutoExpandPolicy.TextFingerprint.from(raw)
                                boundByView[view] = fingerprint
                                if (policy.shouldAutoExpandClassic(fingerprint, isCollapsed, showActionSpan)) {
                                    setArg(1, false)
                                    onApplied()
                                }
                            }
                        }
                    } catch (err: Throwable) {
                        onError("classic_bind_run", err)
                    }
                    pushDepth(inBindDepth)
                }
                after(ParameterAccess.NO_ARGS) {
                    popDepth(inBindDepth)
                }
            }
            true
        }.getOrElse {
            onError("classic_bind", it)
            false
        }
    }

    private fun installComposeFamily(
        environment: HookEnvironment,
        loader: ClassLoader,
        modelClass: Class<*>,
        policy: CommentAutoExpandPolicy,
        onObserved: () -> Unit,
        onApplied: () -> Unit,
        onError: (String, Throwable) -> Unit
    ): Boolean {
        val styleClass = KavaMemberLookup.classOrNull(loader, CommentAutoExpandPolicy.KMP_COMMENT_STYLE_CLASS)
            ?: return false
        val ctorSpec = CommentAutoExpandPolicy.resolveComposeConstructor(modelClass, styleClass)
            ?: return false
        val copyMethods = CommentAutoExpandPolicy.resolveComposeCopyMethods(modelClass)
        // 没有可用的 copy 守卫时失败封闭，避免用户完全无法手动收起 Compose 评论。
        if (copyMethods.isEmpty()) return false

        val inCopyDepth = ThreadLocal.withInitial { IntArray(1) }

        var hookedCopies = 0
        copyMethods.forEachIndexed { idx, copyMethod ->
            val ok = runCatching {
                environment.registrar.exact(
                    "$ID.compose.copy.$idx",
                    modelClass,
                    copyMethod.name,
                    *copyMethod.parameterTypes
                ) {
                    before(ParameterAccess.NO_ARGS) { pushDepth(inCopyDepth) }
                    after(ParameterAccess.NO_ARGS) { popDepth(inCopyDepth) }
                }
                true
            }.getOrElse {
                onError("compose_copy_$idx", it)
                false
            }
            if (ok) hookedCopies++
        }
        if (hookedCopies != copyMethods.size) return false

        return runCatching {
            environment.registrar.constructor("$ID.compose.ctor", ctorSpec.constructor) {
                before {
                    runCatching {
                        val cardId = (argOrNull(0) as? Number)?.toLong() ?: return@runCatching
                        val commentId = (argOrNull(1) as? Number)?.toLong() ?: return@runCatching
                        val expanded = argOrNull(ctorSpec.expandedIdx) as? Boolean ?: return@runCatching
                        val maxLines = (argOrNull(ctorSpec.maxLinesIdx) as? Number)?.toInt() ?: return@runCatching
                        val hasCollapseSpan = argOrNull(ctorSpec.collapseIdx) != null

                        if (depthOf(inCopyDepth) > 0) {
                            if (hasCollapseSpan && maxLines in 1 until Int.MAX_VALUE) {
                                policy.onComposeCopyState(cardId, commentId, expanded)
                            }
                            return@runCatching
                        }

                        onObserved()
                        val rawText = argOrNull(ctorSpec.rawTextIdx) as? String
                        val styleName = (argOrNull(ctorSpec.styleIdx) as? Enum<*>)?.name
                        val pictureFolded = argOrNull(ctorSpec.pictureFoldedIdx) as? Boolean ?: false
                        val (contentWidthDp, fontScale) = currentCommentViewportMetrics()

                        var finalExpanded = expanded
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
                                finalExpanded = true
                                onApplied()
                            }
                            CommentAutoExpandPolicy.ComposeDecision.UNBOUND_MAX_LINES -> {
                                setArg(ctorSpec.maxLinesIdx, Int.MAX_VALUE)
                                onApplied()
                            }
                            CommentAutoExpandPolicy.ComposeDecision.KEEP_DEFAULT -> Unit
                        }
                        policy.onComposeObservedState(cardId, commentId, finalExpanded)
                    }.onFailure { onError("compose_ctor_run", it) }
                }
            }
            true
        }.getOrElse {
            onError("compose_ctor", it)
            false
        }
    }

    private fun resolveClassicOnDrawMethod(textViewClass: Class<*>): Method? {
        KavaMemberLookup.methodOrNull(textViewClass, "onDraw", Canvas::class.java)?.let { return it }
        val inherited = KavaMemberLookup.inheritedMethodOrNull(textViewClass, "onDraw", Canvas::class.java)
            ?: return null
        val ownerName = inherited.declaringClass.name
        if (ownerName.startsWith("android.widget.") || ownerName.startsWith("android.view.")) return null
        return inherited
    }

    private fun currentCommentViewportMetrics(): Pair<Float, Float> {
        val res = runCatching { ReflectAccess.currentApplication()?.resources }.getOrNull()
            ?: runCatching { Resources.getSystem() }.getOrNull()
        val dm = res?.displayMetrics
        val density = dm?.density?.takeIf { it > 0f } ?: 3f
        val widthPx = dm?.widthPixels?.takeIf { it > 0 } ?: 1080
        val screenWidthDp = (widthPx / density).coerceIn(260f, 680f)
        val contentWidthDp = (screenWidthDp - COMMENT_HORIZONTAL_CHROME_DP).coerceIn(180f, 600f)
        val fontScale = res?.configuration?.fontScale?.takeIf { it > 0f } ?: 1f
        return contentWidthDp to fontScale
    }

    private fun pushDepth(slot: ThreadLocal<IntArray>) {
        val box = slot.get() ?: return
        box[0]++
    }

    private fun popDepth(slot: ThreadLocal<IntArray>) {
        val box = slot.get() ?: return
        if (box[0] > 0) box[0]--
    }

    private fun depthOf(slot: ThreadLocal<IntArray>): Int = slot.get()?.get(0) ?: 0

    private fun missing(environment: HookEnvironment, reason: String): FeatureInstallResult {
        environment.reportCapabilityCoverage(ID, false, 0, 1)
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

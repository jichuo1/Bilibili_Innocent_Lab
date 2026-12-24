// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.comment

import android.content.Context
import android.view.View
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.CommentComposeViewAccess
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.CommentTopologyFeatureInstaller
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.FeatureInstallResult
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.FeatureRuntimeStage
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.HookEnvironment
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.ReplyTopologySeed
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.hostProxyDefaultValue
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.reportRuntimeEvidence
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.HostThreadGuard
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.InjectedUiLocale
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.KavaMemberLookup
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.ref.isStatic
import java.lang.ref.WeakReference
import java.lang.reflect.Constructor
import java.lang.reflect.Field
import java.lang.reflect.Method
import java.lang.reflect.Proxy
import java.util.concurrent.atomic.AtomicReference

/**
 * 读取 KMP/Compose 评论操作栏模型（`CommentActionBarRendererModel`）的楼层身份。
 *
 * 9.23.0（9230300）反编译证实：前 4 个 `long` 构造参数与声明字段依次为
 * `a=cardId, b=commentId, c=rootCommentId, d=parentCommentId`。
 * 仅当 `commentId > 0`、`parentCommentId == 0` 且 `rootCommentId == 0 || rootCommentId == commentId`
 * 时认定为一级根评论并返回 `commentId`；二级/子楼层一律返回 null。
 */
internal class CommentActionBarModelAccess private constructor(
    private val commentIdField: Field,
    private val rootCommentIdField: Field,
    private val parentCommentIdField: Field
) {
    fun topLevelRootId(model: Any): Long? = runCatching {
        val commentId = commentIdField.getLong(model)
        if (commentId <= 0L) return@runCatching null
        val rootId = rootCommentIdField.getLong(model)
        val parentId = parentCommentIdField.getLong(model)
        if (parentId != 0L) return@runCatching null
        if (rootId != 0L && rootId != commentId) return@runCatching null
        commentId
    }.getOrNull()

    companion object {
        fun resolve(modelClass: Class<*>): CommentActionBarModelAccess? {
            val fields = KavaMemberLookup.declaredFields(modelClass, makeAccessible = true)
                .filterNot { it.isStatic }
            val byName = fields.associateBy { it.name }
            val namedComment = byName["commentId"]?.takeIf { it.type == java.lang.Long.TYPE }
            val namedRoot = byName["rootCommentId"]?.takeIf { it.type == java.lang.Long.TYPE }
            val namedParent = byName["parentCommentId"]?.takeIf { it.type == java.lang.Long.TYPE }
            if (namedComment != null && namedRoot != null && namedParent != null) {
                return CommentActionBarModelAccess(namedComment, namedRoot, namedParent)
            }
            val hasFourLeadingLongCtor = KavaMemberLookup.declaredConstructors(modelClass).any { ctor ->
                !ctor.isSynthetic && ctor.parameterCount >= 4 &&
                    (0 until 4).all { idx -> ctor.parameterTypes[idx] == java.lang.Long.TYPE }
            }
            if (!hasFourLeadingLongCtor) return null
            val fieldA = byName["a"]?.takeIf { it.type == java.lang.Long.TYPE } ?: return null
            val fieldB = byName["b"]?.takeIf { it.type == java.lang.Long.TYPE } ?: return null
            val fieldC = byName["c"]?.takeIf { it.type == java.lang.Long.TYPE } ?: return null
            val fieldD = byName["d"]?.takeIf { it.type == java.lang.Long.TYPE } ?: return null
            return CommentActionBarModelAccess(fieldB, fieldC, fieldD)
        }
    }
}

/**
 * 在 KMP/Compose 评论底部操作栏（`CommentActionBarRenderer`）的更多按钮（⋮）前直接绘制原生样式
 * 「脉络」入口按钮，复用宿主自带的 `AnimatedActionButton` 与当前主题图标/文字颜色，与传统原生
 * `ReplyTopologyAnchorBinder` 保持一致的展示位置与一级评论范围。
 *
 * 槽表安全与性能约束：
 * - 所有 Class/Method/Field/Modifier/12sp 与空白 StateValue 均在安装期一次性解析，热路径零扫描；
 * - 注入时机位于 `MoreButton` 自己的 `startRestartGroup` 之内、原 `ActionButton` 调用之前，
 *   外层恒包裹对称的 `startReplaceGroup(TOPOLOGY_ACTION_GROUP_KEY) / endReplaceGroup()`，
 *   无论首次组合、整行重组还是 `MoreButton` 独立 `ScopeUpdateScope` 局部重组都严格保持槽表一致；
 * - 点击回调仅弱持有 `LocalView` 锚点，不强持任何宿主 View、Activity 或模型。
 */
internal class ReplyTopologyComposeActionBar(
    private val findSeed: (Long) -> ReplyTopologySeed?,
    private val viewContext: (View) -> Context = View::getContext,
    private val open: (View, ReplyTopologySeed) -> Unit
) {
    private val installedHooks = hashSetOf<String>()
    private val renderCaptureFlags = ThreadLocal.withInitial { ArrayDeque<Boolean>() }
    private val lockedMoreMethodKey = AtomicReference<String?>(null)
    private val pendingMoreSlots = ThreadLocal.withInitial { ArrayDeque<Pair<String, Any>>() }
    private val activeMoreModels = ThreadLocal.withInitial { ArrayDeque<Any>() }
    private val injecting = ThreadLocal.withInitial { false }

    internal data class ResolvedMembers(
        val renderButton: Method,
        val moreEnum: Any,
        val slotButtonMethods: List<Method>,
        val modelAccess: CommentActionBarModelAccess,
        val actionButton: Method,
        val actionComposerIndex: Int,
        val animatedActionButton: Method,
        val animatedComposerIndex: Int,
        val animatedHasDefaultMask: Boolean,
        val stateValueCtor: Constructor<*>,
        val emptyStateValue: Any,
        val colorPairIconField: Field,
        val colorPairCtor: Constructor<*>,
        val startReplaceGroup: Method,
        val endReplaceGroup: Method,
        val function0Class: Class<*>,
        val unitInstance: Any,
        val viewAccess: CommentComposeViewAccess,
        val buttonModifier: Any,
        val textSp12: Long
    )

    fun install(environment: HookEnvironment): FeatureInstallResult {
        val loader = environment.classLoader ?: return FeatureInstallResult.Skipped("missing-class-loader")
        val resolved = resolveMembers(loader)
            ?: return FeatureInstallResult.Skipped("missing-compose-action-bar-shape")

        var installed = 0
        var expected = 0

        expected++
        val renderHookId = "reply.topology.compose.actionbar.render"
        if (renderHookId in installedHooks) {
            installed++
        } else try {
            environment.registrar.exact(
                renderHookId,
                resolved.renderButton.declaringClass,
                resolved.renderButton.name,
                *resolved.renderButton.parameterTypes
            ) {
                before {
                    val flags = renderCaptureFlags.get()
                    if (lockedMoreMethodKey.get() == null) {
                        flags.addLast(argOrNull(0) === resolved.moreEnum)
                    } else if (flags.isNotEmpty()) {
                        // 极少数场景：外层尚未退出时已锁定，维持栈深度平衡。
                        flags.addLast(false)
                    }
                }
                after {
                    val flags = renderCaptureFlags.get()
                    if (flags.isNotEmpty()) {
                        flags.removeLast()
                    }
                }
            }
            installedHooks += renderHookId
            installed++
        } catch (throwable: Throwable) {
            environment.logError(
                "comment_topology_compose_action_bar_render",
                "[BIL] 回复脉络 Compose 操作栏分发 Hook 注册失败: $throwable"
            )
        }

        resolved.slotButtonMethods.forEachIndexed { index, buttonMethod ->
            expected++
            val hookId = "reply.topology.compose.actionbar.slot.$index"
            if (hookId in installedHooks) {
                installed++
            } else try {
                val pushedDepth = ThreadLocal.withInitial { IntArray(1) }
                val pushedPendingDepth = ThreadLocal.withInitial { IntArray(1) }
                val methodKey = buildString {
                    append(buttonMethod.name)
                    append('(')
                    buttonMethod.parameterTypes.joinTo(this, ",") { it.name }
                    append(')')
                }
                environment.registrar.exact(
                    hookId,
                    buttonMethod.declaringClass,
                    buttonMethod.name,
                    *buttonMethod.parameterTypes
                ) {
                    before {
                        val locked = lockedMoreMethodKey.get()
                        if (locked == null) {
                            if (renderCaptureFlags.get().lastOrNull() != true) return@before
                            val model = argOrNull(0) ?: return@before
                            pendingMoreSlots.get().addLast(methodKey to model)
                            pushedPendingDepth.get()[0]++
                            return@before
                        }
                        if (locked != methodKey) return@before
                        val model = argOrNull(0) ?: return@before
                        activeMoreModels.get().addLast(model)
                        pushedDepth.get()[0]++
                    }
                    after {
                        val pendingDepth = pushedPendingDepth.get()
                        if (pendingDepth[0] > 0) {
                            pendingDepth[0]--
                            val pending = pendingMoreSlots.get()
                            if (pending.isNotEmpty()) pending.removeLast()
                        }
                        val depth = pushedDepth.get()
                        if (depth[0] > 0) {
                            depth[0]--
                            val stack = activeMoreModels.get()
                            if (stack.isNotEmpty()) stack.removeLast()
                        }
                    }
                }
                installedHooks += hookId
                installed++
            } catch (throwable: Throwable) {
                environment.logError(
                    "comment_topology_compose_action_bar_slot_$index",
                    "[BIL] 回复脉络 Compose 操作栏槽位 Hook 注册失败: $throwable"
                )
            }
        }

        expected++
        val buttonHookId = "reply.topology.compose.actionbar.emit"
        if (buttonHookId in installedHooks) {
            installed++
        } else try {
            environment.registrar.exact(
                buttonHookId,
                resolved.actionButton.declaringClass,
                resolved.actionButton.name,
                *resolved.actionButton.parameterTypes
            ) {
                before {
                    if (injecting.get()) return@before
                    // MoreButton 是纯图标入口（icon != null && text == null），先核对再锁定槽位，
                    // 避免外层 Render(e#4) 或带文本子按钮错误抢占锁。
                    if (argOrNull(4) == null || argOrNull(6) != null) return@before
                    val model = activeMoreModels.get().lastOrNull() ?: run {
                        if (lockedMoreMethodKey.get() != null) return@before
                        val pending = pendingMoreSlots.get().lastOrNull() ?: return@before
                        lockedMoreMethodKey.compareAndSet(null, pending.first)
                        if (lockedMoreMethodKey.get() != pending.first) return@before
                        pending.second
                    }
                    val composer = argOrNull(resolved.actionComposerIndex) ?: return@before
                    val rawColors = argOrNull(9) ?: return@before
                    val hostTextStyle = argOrNull(7)
                    val hostPadding1 = argOrNull(11)
                    val hostPadding2 = argOrNull(12)
                    val hostPadding3 = argOrNull(13)

                    val rootId = resolved.modelAccess.topLevelRootId(model)
                    val seed = rootId?.let(findSeed)

                    injecting.set(true)
                    try {
                        resolved.startReplaceGroup.invoke(composer, TOPOLOGY_ACTION_GROUP_KEY)
                        try {
                            if (seed != null) {
                                emitInlineTopologyButton(
                                    loader = loader,
                                    environment = environment,
                                    resolved = resolved,
                                    composer = composer,
                                    rawColors = rawColors,
                                    hostTextStyle = hostTextStyle,
                                    hostPadding1 = hostPadding1,
                                    hostPadding2 = hostPadding2,
                                    hostPadding3 = hostPadding3,
                                    seed = seed
                                )
                            }
                        } finally {
                            resolved.endReplaceGroup.invoke(composer)
                        }
                    } catch (throwable: Throwable) {
                        environment.logError(
                            "comment_topology_compose_action_bar_emit",
                            "[BIL] 回复脉络 Compose 操作栏入口绘制失败: $throwable"
                        )
                    } finally {
                        injecting.set(false)
                    }
                }
            }
            installedHooks += buttonHookId
            installed++
        } catch (throwable: Throwable) {
            environment.logError(
                "comment_topology_compose_action_bar_emit_reg",
                "[BIL] 回复脉络 Compose 操作栏绘制 Hook 注册失败: $throwable"
            )
        }

        return if (installed > 0) {
            FeatureInstallResult.Installed(installed, complete = installed == expected)
        } else {
            FeatureInstallResult.Skipped("compose-action-bar-registration-failed")
        }
    }

    private fun emitInlineTopologyButton(
        loader: ClassLoader,
        environment: HookEnvironment,
        resolved: ResolvedMembers,
        composer: Any,
        rawColors: Any,
        hostTextStyle: Any?,
        hostPadding1: Any?,
        hostPadding2: Any?,
        hostPadding3: Any?,
        seed: ReplyTopologySeed
    ) {
        val anchorView = resolved.viewAccess.read(composer) ?: return
        val iconColor = resolved.colorPairIconField.get(rawColors) ?: return
        val textColors = resolved.colorPairCtor.newInstance(resolved.emptyStateValue, iconColor)
        val messages = InjectedUiLocale.messages(viewContext(anchorView))
        val label = messages.replyTopologyEntryLabel
        val description = messages.replyTopologyEntryDescription
        val labelState = resolved.stateValueCtor.newInstance(label, label, label)
        val anchorRef = WeakReference(anchorView)
        val onClick = Proxy.newProxyInstance(loader, arrayOf(resolved.function0Class)) { proxy, method, proxyArgs ->
            when (method.name) {
                "invoke" -> {
                    HostThreadGuard.run("reply_topology.compose_action_bar_click") {
                        val view = anchorRef.get() ?: return@run
                        if (!view.isAttachedToWindow || !view.isShown || view.windowToken == null) return@run
                        open(view, seed)
                    }
                    resolved.unitInstance
                }
                "equals" -> proxy === proxyArgs?.getOrNull(0)
                "hashCode" -> System.identityHashCode(proxy)
                "toString" -> "InnocentReplyTopologyActionBarButton"
                else -> hostProxyDefaultValue(method.returnType)
            }
        }
        val invokeArgs = buildAnimatedButtonArgs(
            parameterTypes = resolved.animatedActionButton.parameterTypes,
            composerIndex = resolved.animatedComposerIndex,
            hasDefaultMask = resolved.animatedHasDefaultMask,
            onClick = onClick,
            modifier = resolved.buttonModifier,
            emptyStateValue = resolved.emptyStateValue,
            labelState = labelState,
            hostTextStyle = hostTextStyle,
            textSp12 = resolved.textSp12,
            textColors = textColors,
            hostPadding1 = hostPadding1,
            hostPadding2 = hostPadding2,
            hostPadding3 = hostPadding3,
            label = label,
            description = description,
            composer = composer
        )
        resolved.animatedActionButton.invoke(null, *invokeArgs)
        environment.reportRuntimeEvidence(CommentTopologyFeatureInstaller.ID, FeatureRuntimeStage.OBSERVED)
    }

    companion object {
        internal const val RENDERER = "kntr.common.comment.card.renderer.comment.CommentActionBarRenderer"
        internal const val BUTTON_TYPE = "kntr.common.comment.card.model.comment.ActionBarButtonType"
        internal const val COMMON_UI_PACKAGE = "kntr.common.comment.common.ui"
        private const val COMPOSER = "androidx.compose.runtime.Composer"
        private const val MODIFIER = "androidx.compose.ui.Modifier"
        private const val TEXT_STYLE = "androidx.compose.ui.text.TextStyle"
        private const val PADDING_VALUES = "androidx.compose.foundation.layout.PaddingValues"
        private const val PADDING_KT = "androidx.compose.foundation.layout.PaddingKt"
        private const val TEXT_UNIT_KT = "androidx.compose.ui.unit.TextUnitKt"
        private const val ROLE = "androidx.compose.ui.semantics.Role"
        private const val FUNCTION0 = "kotlin.jvm.functions.Function0"
        private const val TOPOLOGY_ACTION_GROUP_KEY = 0x52544F50 // "RTOP"
        private const val PACKED_SP_12: Long = 0x100000000L or 0x41400000L

        private val uiOwnerCandidates: List<String> =
            (listOf("ActionButtonKt") +
                ('a'..'z').map(Char::toString) +
                ('A'..'Z').map(Char::toString))
                .map { "$COMMON_UI_PACKAGE.$it" }

        internal fun resolveMembers(loader: ClassLoader): ResolvedMembers? = runCatching {
            val rendererClass = KavaMemberLookup.classOrNull(loader, RENDERER) ?: return@runCatching null
            val buttonTypeClass = KavaMemberLookup.classOrNull(loader, BUTTON_TYPE) ?: return@runCatching null
            val moreEnum = buttonTypeClass.enumConstants?.singleOrNull { (it as? Enum<*>)?.name == "MORE" }
                ?: return@runCatching null
            val composerClass = KavaMemberLookup.classOrNull(loader, COMPOSER) ?: return@runCatching null
            val modifierClass = KavaMemberLookup.classOrNull(loader, MODIFIER) ?: return@runCatching null
            val function0Class = KavaMemberLookup.classOrNull(loader, FUNCTION0) ?: return@runCatching null
            val unitInstance = KavaMemberLookup.classOrNull(loader, "kotlin.Unit")
                ?.let { KavaMemberLookup.fieldOrNull(it, "INSTANCE")?.get(null) }
                ?: return@runCatching null
            val viewAccess = CommentComposeViewAccess.resolve(loader) ?: return@runCatching null

            val renderButton = KavaMemberLookup.declaredMethods(rendererClass).singleOrNull { method ->
                !method.isStatic && !method.isBridge && !method.isSynthetic &&
                    method.returnType == Void.TYPE && method.parameterCount >= 4 &&
                    method.parameterTypes[0] == buttonTypeClass &&
                    method.parameterTypes.count { it == composerClass } == 1
            } ?: return@runCatching null

            val modelClass = renderButton.parameterTypes[1]
            val modelAccess = CommentActionBarModelAccess.resolve(modelClass) ?: return@runCatching null

            val interfaceMethodNames = rendererClass.interfaces
                .flatMap { KavaMemberLookup.declaredMethods(it) }
                .map { it.name }
                .toSet()
            // 9.23 为 4 参 (model, callbacks, Composer, Int)；9.24–9.25 起按钮槽位在 Composer 前新增 Boolean 参数。
            val slotButtonMethods = KavaMemberLookup.declaredMethods(rendererClass).filter { method ->
                val params = method.parameterTypes
                !method.isStatic && !method.isBridge && !method.isSynthetic &&
                    method.returnType == Void.TYPE &&
                    method.name !in interfaceMethodNames &&
                    params.size in 4..6 &&
                    params[0] == modelClass &&
                    !params[1].isPrimitive &&
                    params[1] != composerClass &&
                    params[params.size - 2] == composerClass &&
                    params[params.size - 1] == Integer.TYPE &&
                    (2 until params.size - 2).all { idx -> params[idx] == java.lang.Boolean.TYPE }
            }.sortedWith(compareBy<Method> { it.name }.thenBy { it.parameterCount })
            if (slotButtonMethods.isEmpty()) return@runCatching null
            if (slotButtonMethods.map { it.parameterTypes[1] }.distinct().size != 1) {
                return@runCatching null
            }

            val uiPair = resolveActionButtonPair(loader, composerClass) ?: return@runCatching null
            val (actionButton, animatedActionButton) = uiPair
            val stateValueClass = actionButton.parameterTypes[4]
            val colorPairClass = actionButton.parameterTypes[9]

            val stateValueCtor = KavaMemberLookup.declaredConstructors(stateValueClass).singleOrNull { ctor ->
                !ctor.isSynthetic && ctor.parameterCount == 3 &&
                    ctor.parameterTypes.all { it == Any::class.java }
            }?.apply { isAccessible = true } ?: return@runCatching null
            val emptyStateValue = stateValueCtor.newInstance(null, null, null)

            val colorPairFields = KavaMemberLookup.declaredFields(colorPairClass, makeAccessible = true)
                .filterNot { it.isStatic }
                .sortedBy { it.name }
            if (colorPairFields.size != 2 || colorPairFields.any { it.type != stateValueClass }) {
                return@runCatching null
            }
            val colorPairCtor = KavaMemberLookup.declaredConstructors(colorPairClass).singleOrNull { ctor ->
                !ctor.isSynthetic && ctor.parameterTypes.contentEquals(arrayOf(stateValueClass, stateValueClass))
            }?.apply { isAccessible = true } ?: return@runCatching null

            val startReplaceGroup = (KavaMemberLookup.inheritedMethodOrNull(
                composerClass,
                "startReplaceGroup",
                Integer.TYPE
            ) ?: KavaMemberLookup.inheritedMethodOrNull(
                composerClass,
                "startReplaceableGroup",
                Integer.TYPE
            ))?.apply { isAccessible = true } ?: return@runCatching null
            val endReplaceGroup = (KavaMemberLookup.inheritedMethodOrNull(
                composerClass,
                "endReplaceGroup"
            ) ?: KavaMemberLookup.inheritedMethodOrNull(
                composerClass,
                "endReplaceableGroup"
            ))?.apply { isAccessible = true } ?: return@runCatching null

            val modifierCompanion = KavaMemberLookup.fieldOrNull(modifierClass, "Companion")?.get(null)
                ?: return@runCatching null
            val buttonModifier = resolvePaddedModifier(loader, modifierClass, modifierCompanion)
                ?: modifierCompanion
            val textSp12 = resolveSp12(loader)

            val actionComposerIndex = actionButton.parameterTypes.indexOfFirst { it == composerClass }
            val animatedComposerIndex = animatedActionButton.parameterTypes.indexOfFirst { it == composerClass }
            if (actionComposerIndex < 14 || animatedComposerIndex < 15) return@runCatching null
            val animatedTrailingInts = animatedActionButton.parameterTypes.size - animatedComposerIndex - 1
            val animatedChangedCount = composeChangedParamCount(animatedComposerIndex)
            val animatedHasDefaultMask = animatedTrailingInts == animatedChangedCount + 1

            ResolvedMembers(
                renderButton = renderButton,
                moreEnum = moreEnum,
                slotButtonMethods = slotButtonMethods,
                modelAccess = modelAccess,
                actionButton = actionButton,
                actionComposerIndex = actionComposerIndex,
                animatedActionButton = animatedActionButton,
                animatedComposerIndex = animatedComposerIndex,
                animatedHasDefaultMask = animatedHasDefaultMask,
                stateValueCtor = stateValueCtor,
                emptyStateValue = emptyStateValue,
                colorPairIconField = colorPairFields[0],
                colorPairCtor = colorPairCtor,
                startReplaceGroup = startReplaceGroup,
                endReplaceGroup = endReplaceGroup,
                function0Class = function0Class,
                unitInstance = unitInstance,
                viewAccess = viewAccess,
                buttonModifier = buttonModifier,
                textSp12 = textSp12
            )
        }.getOrNull()

        private fun resolveActionButtonPair(
            loader: ClassLoader,
            composerClass: Class<*>
        ): Pair<Method, Method>? {
            val matches = uiOwnerCandidates.mapNotNull { KavaMemberLookup.classOrNull(loader, it) }
                .distinct()
                .mapNotNull { owner ->
                    val methods = KavaMemberLookup.declaredMethods(owner, makeAccessible = true)
                    val action = methods.singleOrNull { isActionButton(it, composerClass) }
                        ?: return@mapNotNull null
                    val stateValueClass = action.parameterTypes[4]
                    val colorPairClass = action.parameterTypes[9]
                    val animated = methods.singleOrNull {
                        isAnimatedActionButton(it, stateValueClass, colorPairClass, composerClass)
                    } ?: return@mapNotNull null
                    action to animated
                }
            return matches.singleOrNull()
        }

        /** Compose 编译器每 10 个用户参数分配 1 个 changed 位掩码整型（至少 1 个）。 */
        internal fun composeChangedParamCount(userParamCount: Int): Int =
            ((userParamCount + 9) / 10).coerceAtLeast(1)

        /**
         * 构造跨版本（8.99 18 参 / 9.06 18 参 / 9.12–9.18 25 参 / 9.19–9.23 23 参）的
         * `AnimatedActionButton` 调用实参：优先复用宿主 `MoreButton` 已传入的 `TextStyle` / `PaddingValues`，
         * 缺省时仅当目标签名含 `defaultMask` 槽位时置入对应 bit，防止空参破坏 Compose 槽表。
         */
        internal fun buildAnimatedButtonArgs(
            parameterTypes: Array<Class<*>>,
            composerIndex: Int,
            hasDefaultMask: Boolean,
            onClick: Any,
            modifier: Any,
            emptyStateValue: Any,
            labelState: Any,
            hostTextStyle: Any?,
            textSp12: Long,
            textColors: Any,
            hostPadding1: Any?,
            hostPadding2: Any?,
            hostPadding3: Any?,
            label: String,
            description: String,
            composer: Any
        ): Array<Any?> {
            val args = arrayOfNulls<Any?>(parameterTypes.size)
            var defaultMask = 0
            args[0] = onClick
            args[1] = modifier
            args[2] = true
            args[3] = false
            args[4] = emptyStateValue
            args[5] = 0f
            args[6] = labelState
            args[7] = hostTextStyle
            if (hostTextStyle == null) defaultMask = defaultMask or (1 shl 7)
            args[8] = textSp12
            args[9] = textColors
            args[10] = 0f
            args[11] = hostPadding1
            if (hostPadding1 == null) defaultMask = defaultMask or (1 shl 11)
            args[12] = hostPadding2
            if (hostPadding2 == null) defaultMask = defaultMask or (1 shl 12)
            args[13] = hostPadding3
            if (hostPadding3 == null) defaultMask = defaultMask or (1 shl 13)
            args[14] = false

            var stringAssigned = 0
            for (idx in 15 until composerIndex) {
                val type = parameterTypes[idx]
                when {
                    type == String::class.java -> {
                        val value = when (stringAssigned++) {
                            0 -> label
                            1 -> description
                            else -> null
                        }
                        args[idx] = value
                        if (value == null && idx < 31) defaultMask = defaultMask or (1 shl idx)
                    }
                    type == java.lang.Boolean.TYPE -> args[idx] = false
                    type == Integer.TYPE -> args[idx] = 0
                    else -> {
                        args[idx] = null
                        if (idx < 31) defaultMask = defaultMask or (1 shl idx)
                    }
                }
            }
            args[composerIndex] = composer
            for (idx in (composerIndex + 1) until parameterTypes.size) {
                args[idx] = 0
            }
            if (hasDefaultMask && parameterTypes.size > composerIndex + 1) {
                args[parameterTypes.lastIndex] = defaultMask
            }
            return args
        }

        private fun matchesCommonPrefix(p: Array<Class<*>>): Boolean =
            p.size >= 17 &&
                p[0].name == FUNCTION0 &&
                p[1].name == MODIFIER &&
                p[2] == java.lang.Boolean.TYPE &&
                p[3] == java.lang.Boolean.TYPE &&
                !p[4].isPrimitive &&
                p[4] == p[6] &&
                p[5] == java.lang.Float.TYPE &&
                p[7].name == TEXT_STYLE &&
                p[8] == java.lang.Long.TYPE &&
                !p[9].isPrimitive &&
                p[10] == java.lang.Float.TYPE &&
                p[11].name == PADDING_VALUES &&
                p[12].name == PADDING_VALUES &&
                p[13].name == PADDING_VALUES

        private fun matchesOptionalA11yTail(p: Array<Class<*>>, start: Int, endExclusive: Int): Boolean {
            for (i in start until endExclusive) {
                val t = p[i]
                if (t != String::class.java && t.name != ROLE && t != java.lang.Boolean::class.java) {
                    return false
                }
            }
            return true
        }

        private fun composerIndexIfValid(p: Array<Class<*>>, composerClass: Class<*>): Int {
            val composerIndex = p.indexOfFirst { it == composerClass }
            if (composerIndex < 14) return -1
            val trailingInts = p.size - composerIndex - 1
            val changedCount = composeChangedParamCount(composerIndex)
            if (trailingInts !in changedCount..(changedCount + 1)) return -1
            for (i in (composerIndex + 1) until p.size) {
                if (p[i] != Integer.TYPE) return -1
            }
            return composerIndex
        }

        internal fun isActionButton(method: Method, composerClass: Class<*>): Boolean {
            if (!method.isStatic || method.isSynthetic || method.isBridge || method.returnType != Void.TYPE) {
                return false
            }
            val p = method.parameterTypes
            if (!matchesCommonPrefix(p)) return false
            val composerIndex = composerIndexIfValid(p, composerClass)
            if (composerIndex < 0) return false
            // 8.99: 14 位直接是 Composer（18 参）；9.06+: 14=Boolean, 15=Int, 16=Int，其后为可选无障碍 String/Role/Boolean（21/27/28 参）。
            if (composerIndex == 14) return true
            return composerIndex >= 17 &&
                p[14] == java.lang.Boolean.TYPE &&
                p[15] == Integer.TYPE &&
                p[16] == Integer.TYPE &&
                matchesOptionalA11yTail(p, 17, composerIndex)
        }

        internal fun isAnimatedActionButton(
            method: Method,
            stateValueClass: Class<*>,
            colorPairClass: Class<*>,
            composerClass: Class<*>
        ): Boolean {
            if (!method.isStatic || method.isSynthetic || method.isBridge || method.returnType != Void.TYPE) {
                return false
            }
            val p = method.parameterTypes
            if (!matchesCommonPrefix(p)) return false
            if (p[4] != stateValueClass || p[6] != stateValueClass || p[9] != colorPairClass) {
                return false
            }
            val composerIndex = composerIndexIfValid(p, composerClass)
            if (composerIndex < 15) return false
            // 8.99/9.06: 14=Boolean, 15=Composer（18 参）；9.12–9.18: 25 参；9.19–9.23: 23 参。
            return p[14] == java.lang.Boolean.TYPE &&
                matchesOptionalA11yTail(p, 15, composerIndex)
        }

        private fun resolvePaddedModifier(
            loader: ClassLoader,
            modifierClass: Class<*>,
            modifierCompanion: Any
        ): Any? = runCatching {
            val paddingKt = KavaMemberLookup.classOrNull(loader, PADDING_KT) ?: return@runCatching null
            val paddingMethod = KavaMemberLookup.declaredMethods(paddingKt, makeAccessible = true) { m ->
                m.isStatic && !m.isSynthetic && !m.isBridge &&
                    m.name.startsWith("padding-") &&
                    m.returnType == modifierClass &&
                    m.parameterTypes.contentEquals(arrayOf(modifierClass, java.lang.Float.TYPE, java.lang.Float.TYPE))
            }.singleOrNull() ?: return@runCatching null
            paddingMethod.invoke(null, modifierCompanion, 6f, 4f)
        }.getOrNull()

        private fun resolveSp12(loader: ClassLoader): Long = runCatching {
            val textUnitKt = KavaMemberLookup.classOrNull(loader, TEXT_UNIT_KT) ?: return@runCatching PACKED_SP_12
            val getSp = KavaMemberLookup.declaredMethods(textUnitKt, makeAccessible = true) { m ->
                m.isStatic && !m.isSynthetic && m.name == "getSp" &&
                    m.returnType == java.lang.Long.TYPE &&
                    m.parameterTypes.contentEquals(arrayOf(Integer.TYPE))
            }.singleOrNull() ?: return@runCatching PACKED_SP_12
            (getSp.invoke(null, 12) as? Long) ?: PACKED_SP_12
        }.getOrDefault(PACKED_SP_12)
    }
}

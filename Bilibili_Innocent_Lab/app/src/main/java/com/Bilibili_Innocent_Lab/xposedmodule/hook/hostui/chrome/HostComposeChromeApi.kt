// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.hostui.chrome

import android.graphics.Canvas
import com.Bilibili_Innocent_Lab.xposedmodule.hook.hostui.cards.HostComposeCardPositionAccess
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.KavaMemberLookup as Lookup
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import java.lang.reflect.Proxy

internal fun matchesComposeName(name: String, base: String): Boolean =
    !name.endsWith("\$default") && (name == base || name.startsWith("$base-"))

/** Host-loader public Compose ABI only. No module Compose object crosses this boundary. */
internal class HostComposeChromeApi private constructor(
    val modifier: Class<*>, val updater: Method, val setter: Any, val applyModifier: Method, private val getModifier: Method,
    private val empty: Any, private val fold: Method, private val then: Method, private val fill: HostChromeRootFill,
    private val wholeArea: Any?,
    val backdropLeaves: List<BackdropLeaf>, val backdropImagesReady: Boolean,
    private val behind: Method, private val withContent: Method, private val drawContent: Method, val rowPolicy: Method?, private val height: Method, private val padding: Method, private val f1: Class<*>, private val f2: Class<*>, private val unit: Any,
    private val size: Method, private val context: Method, private val canvas: Method, private val native: Method,
    private val position: HostComposeCardPositionAccess,
    private val dynamicLayout: HostComposeDynamicDockLayout?
) {
    internal data class BackdropLeaf(val method: Method, val modifierIndex: Int)

    val hasDynamicLayout: Boolean get() = dynamicLayout != null

    /** Match the host's own fillMaxSize element, never a guessed R8 class or an image URL. */
    fun fillsBackdrop(original: Any): Boolean {
        val marker = wholeArea ?: return false
        // Certified background image call sites supply only fillMaxSize. A chain with sizing,
        // input or semantics is foreground/unknown and must not become eligible by containing it.
        return original === marker || original == marker
    }

    fun decorate(original: Any, painter: HostComposeChromePainter, layer: HostChromeLayer): Any {
        if (layer == HostChromeLayer.TOP_BACKDROP) {
            if (!painter.glass) return original
            return HostChromeBackdropPaint.suppress(original, empty, withContent, then, f1, unit,
                { try { painter.backdropActive } catch (failure: Throwable) { painter.failure(failure); false } }) { scope ->
                try { drawContent.invoke(scope) } catch (failure: InvocationTargetException) { throw failure.targetException }
            }
        }
        // Replace only the scoped root's opaque fill. All layout, clip, click and pointer elements survive.
        val base = when {
            layer == HostChromeLayer.BOTTOM_ROW || !painter.glass -> original
            dynamicLayout != null -> dynamicLayout.wrap(original, painter)
            else -> painter.layout()?.let { dock ->
                val padded = padding.invoke(null, empty, dock.marginDp, 0f, dock.marginDp, dock.bottomDp)!!
                then.invoke(dock.heightDp?.let { height.invoke(null, padded, it) } ?: padded, original)!!
            } ?: original
        }
        if (layer == HostChromeLayer.BOTTOM_OUTER) {
            if (!painter.glass) return base
            val clipped = function(f1, "HostChromeOuterClip") { args ->
                args?.firstOrNull()?.let { scope ->
                    painter.clipRoot({ dimensions(scope) }, { targetCanvas(scope) }) {
                        try { drawContent.invoke(scope) } catch (failure: InvocationTargetException) { throw failure.targetException }
                    }
                }
                unit
            }
            return requireNotNull(withContent.invoke(null, base, clipped))
        }
        val withoutFill = if (painter.glass) fold.invoke(base, empty, function(f2, "HostChromeRootFill") { args ->
            val accumulated = requireNotNull(args?.getOrNull(0))
            val element = requireNotNull(args.getOrNull(1))
            if (fill.matches(element)) accumulated
            else requireNotNull(then.invoke(accumulated, element))
        })!! else base
        // 9.16+ moves the pinned row's ComposeView by AppBarLayout offsets, which never re-run the
        // positioned callback. A root-local offset lets the painter add the View's live location.
        val positioned = if (position.rootPositions) position.attach(withoutFill, painter::rootPosition, painter::failure, root = true)
            else position.attach(withoutFill, painter::position, painter::failure)
        val draw = function(f1, "HostChromeSurface") { args ->
            args?.firstOrNull()?.let { scope ->
                painter.draw({ dimensions(scope) }, { targetCanvas(scope) })
            }
            unit
        }
        return requireNotNull(behind.invoke(null, positioned, draw))
    }

    private fun dimensions(scope: Any): Long = size.invoke(scope) as Long
    private fun targetCanvas(scope: Any) = native.invoke(null, canvas.invoke(context.invoke(scope))) as Canvas
    fun signal() = position.signal()

    fun restore(node: Any, expected: Any, original: Any) {
        if (getModifier.invoke(node) === expected) applyModifier.invoke(node, original)
    }

    private fun function(type: Class<*>, label: String, invoke: (Array<out Any?>?) -> Any?): Any =
        Proxy.newProxyInstance(type.classLoader, arrayOf(type)) { proxy, method, args ->
            when (method.name) {
                "invoke" -> invoke(args)
                "equals" -> proxy === args?.firstOrNull()
                "hashCode" -> System.identityHashCode(proxy)
                "toString" -> label
                else -> null
            }
        }

    companion object {
        internal data class CompositionModifierUpdater(val updater: Method, val setter: Any)

        /**
         * 阶段 1（Composition）Modifier 装饰入口：`Updater.set-impl(Composer, Object, Function2)`
         * 与 `ComposeUiNode.Companion.getSetModifier()` 实参实例。
         *
         * Compose 在 Composition 期间只通过 `Updater.set-impl` 把 Modifier 排入 `ChangeList`，
         * 真正的 `LayoutNode.setModifier` 延后至 `applyChanges` 阶段才执行（此时 Composable 作用域栈已弹出，
         * RecomposeScope 也已结束快照读订阅）。因此按作用域装饰 Modifier 必须停留在阶段 1。
         */
        internal fun resolveUpdater(loader: ClassLoader): CompositionModifierUpdater {
            val composer = requireNotNull(Lookup.classOrNull(loader, "androidx.compose.runtime.Composer")) {
                "Missing host Compose ABI androidx.compose.runtime.Composer"
            }
            val f2 = requireNotNull(Lookup.classOrNull(loader, "kotlin.jvm.functions.Function2")) {
                "Missing host Compose ABI kotlin.jvm.functions.Function2"
            }
            val updaterClass = requireNotNull(Lookup.classOrNull(loader, "androidx.compose.runtime.Updater")) {
                "Missing host Compose ABI androidx.compose.runtime.Updater"
            }
            val updater = Lookup.declaredMethods(updaterClass, makeAccessible = true).singleOrNull {
                matchesComposeName(it.name, "set") && Modifier.isStatic(it.modifiers) &&
                    !Modifier.isAbstract(it.modifiers) && it.returnType == Void.TYPE &&
                    it.parameterTypes.contentEquals(arrayOf(composer, Any::class.java, f2))
            } ?: error("Missing or ambiguous host Compose ABI ${updaterClass.name}.set/3")
            val node = requireNotNull(Lookup.classOrNull(loader, "androidx.compose.ui.node.ComposeUiNode")) {
                "Missing host Compose ABI androidx.compose.ui.node.ComposeUiNode"
            }
            val companionClass = Lookup.classOrNull(loader, "androidx.compose.ui.node.ComposeUiNode\$Companion")
                ?: Lookup.fieldOrNull(node, "Companion")?.type
                ?: error("Missing host Compose ABI androidx.compose.ui.node.ComposeUiNode\$Companion")
            val companionField = Lookup.fieldOrNull(node, "Companion")
                ?: Lookup.declaredFields(node, makeAccessible = true).singleOrNull { it.type == companionClass }
                ?: error("Missing host Compose ABI ComposeUiNode.Companion")
            val companion = requireNotNull(companionField.get(null)) {
                "Null host Compose ABI ComposeUiNode.Companion"
            }
            val getSetModifier = Lookup.declaredMethods(companion.javaClass, makeAccessible = true).singleOrNull {
                matchesComposeName(it.name, "getSetModifier") && !Modifier.isStatic(it.modifiers) &&
                    it.parameterCount == 0 && f2.isAssignableFrom(it.returnType)
            } ?: error("Missing or ambiguous host Compose ABI ${companion.javaClass.name}.getSetModifier/0")
            val setter = requireNotNull(getSetModifier.invoke(companion)) {
                "Null host Compose ABI ComposeUiNode.Companion.getSetModifier()"
            }
            return CompositionModifierUpdater(updater, setter)
        }

        internal fun resolveSetModifier(loader: ClassLoader, modifier: Class<*>): Method {
            return requireNotNull(HostComposeLayoutNodeAccess.resolve(loader, modifier)) {
                "Missing concrete host Compose ABI ComposeUiNode.setModifier"
            }.setModifier
        }

        fun resolve(loader: ClassLoader, onError: (Throwable) -> Unit = {}): HostComposeChromeApi? = runCatching {
            fun type(name: String) = requireNotNull(Lookup.classOrNull(loader, name))
            fun exact(owner: Class<*>, prefix: String, result: Class<*>, vararg p: Class<*>) =
                Lookup.declaredMethods(owner, makeAccessible = true).singleOrNull {
                    matchesComposeName(it.name, prefix) &&
                        it.returnType == result && it.parameterTypes.contentEquals(p)
                } ?: error("Missing or ambiguous host Compose ABI ${owner.name}.$prefix/${p.size}")
            val modifier = type("androidx.compose.ui.Modifier")
            val f1 = type("kotlin.jvm.functions.Function1")
            val empty = requireNotNull(Lookup.fieldOrNull(modifier, "Companion")).get(null)!!
            val shape = type("androidx.compose.ui.graphics.Shape")
            val rectShapeKt = Lookup.classOrNull(loader, "androidx.compose.ui.graphics.RectangleShapeKt")
            val probeShape = rectShapeKt?.let { kt ->
                Lookup.declaredMethods(kt, makeAccessible = true).singleOrNull {
                    matchesComposeName(it.name, "getRectangleShape") && Modifier.isStatic(it.modifiers) &&
                        it.parameterCount == 0 && shape.isAssignableFrom(it.returnType)
                }?.invoke(null) ?: Lookup.fieldOrNull(kt, "RectangleShape")?.get(null)
            }
            // 颜色背景工厂带值类哈希后缀（9.18/9.19 实证为 background-bw27NRU），
            // 裸 "background-" 前缀在重打包宿主上落空；后缀随 Compose 代次可能变化，
            // 只认前缀 + 精确参数面，$default 变体由 matchesComposeName 排除。
            val fill = HostChromeRootFill(
                modifier,
                type("androidx.compose.ui.graphics.Brush"),
                shape,
                f1,
                empty,
                exact(type("androidx.compose.foundation.BackgroundKt"), "background", modifier, modifier, Long::class.javaPrimitiveType!!, shape),
                probeShape
            )
            val f2 = type("kotlin.jvm.functions.Function2")
            val f3 = Lookup.classOrNull(loader, "kotlin.jvm.functions.Function3")
            val composer = type("androidx.compose.runtime.Composer")
            val obj = Any::class.java
            val thenMethod = exact(modifier, "then", modifier, modifier)
            val sizeKt = type("androidx.compose.foundation.layout.SizeKt")
            val sizeKtMethods = Lookup.declaredMethods(sizeKt, makeAccessible = true)
            val wholeArea = sizeKtMethods.singleOrNull {
                it.name == "fillMaxSize\$default" && Modifier.isStatic(it.modifiers) &&
                    it.returnType == modifier && it.parameterTypes.toList() == listOf(
                    modifier, Float::class.javaPrimitiveType!!, Int::class.javaPrimitiveType!!, obj
                )
            }?.invoke(null, empty, 0f, 1, null) ?: sizeKtMethods.singleOrNull {
                matchesComposeName(it.name, "fillMaxSize") && Modifier.isStatic(it.modifiers) &&
                    it.returnType == modifier && it.parameterTypes.contentEquals(arrayOf(modifier, Float::class.javaPrimitiveType!!))
            }?.invoke(null, empty, 1f)
            val compositionUpdater = resolveUpdater(loader)
            val node = type("androidx.compose.ui.node.ComposeUiNode")
            // 绝不直接 Hook ComposeUiNode 接口抽象方法：始终通过 HostComposeLayoutNodeAccess 定位具体 LayoutNode.setModifier(Modifier)。
            val applyModifier = resolveSetModifier(loader, modifier)
            val drawScope = type("androidx.compose.ui.graphics.drawscope.DrawScope")
            val drawContext = type("androidx.compose.ui.graphics.drawscope.DrawContext")
            val hostCanvas = type("androidx.compose.ui.graphics.Canvas")
            val unit = requireNotNull(Lookup.fieldOrNull(type("kotlin.Unit"), "INSTANCE")).get(null)!!
            val image = Lookup.classOrNull(loader, "kntr.base.imageloader.BiliImageKt")
            val imageRequest = Lookup.classOrNull(loader, "kntr.base.imageloader.ImmutableImageRequest")
            val imageLeaf = image?.let {
                Lookup.declaredMethods(it, makeAccessible = true).filter { method ->
                    val p = method.parameterTypes
                    Modifier.isStatic(method.modifiers) && method.name == "BiliImage" && method.returnType == Void.TYPE &&
                        p.size >= 4 && imageRequest != null && p[0] == imageRequest &&
                        p[1] == modifier && composer in p
                }.singleOrNull()?.let { method -> BackdropLeaf(method, 1) }
            }
            val rowPolicy = runCatching {
                exact(
                    type("androidx.compose.foundation.layout.RowKt"),
                    "rowMeasurePolicy",
                    type("androidx.compose.ui.layout.MeasurePolicy"),
                    type("androidx.compose.foundation.layout.Arrangement\$Horizontal"),
                    type("androidx.compose.ui.Alignment\$Vertical"),
                    composer,
                    Int::class.javaPrimitiveType!!
                )
            }.getOrNull()
            val dynamicLayout = f3?.let { HostComposeDynamicDockLayout.resolve(loader, modifier, empty, thenMethod, f1, it, unit, onError) }
            HostComposeChromeApi(modifier, compositionUpdater.updater, compositionUpdater.setter, applyModifier, exact(node, "getModifier", modifier),
                empty,
                exact(modifier, "foldIn", obj, obj, f2), thenMethod, fill, wholeArea,
                listOf("BoxKt" to "Box", "SpacerKt" to "Spacer").mapNotNull { (owner, name) ->
                    runCatching { exact(type("androidx.compose.foundation.layout.$owner"), name, Void.TYPE,
                        modifier, composer, Int::class.javaPrimitiveType!!).also { check(Modifier.isStatic(it.modifiers)) } }
                        .getOrNull()?.let { BackdropLeaf(it, 0) }
                } + listOfNotNull(imageLeaf), image == null || imageLeaf != null && wholeArea != null,
                exact(type("androidx.compose.ui.draw.DrawModifierKt"), "drawBehind", modifier, modifier, f1),
                exact(type("androidx.compose.ui.draw.DrawModifierKt"), "drawWithContent", modifier, modifier, f1),
                exact(type("androidx.compose.ui.graphics.drawscope.ContentDrawScope"), "drawContent", Void.TYPE),
                rowPolicy,
                exact(sizeKt, "height", modifier, modifier, Float::class.javaPrimitiveType!!),
                exact(type("androidx.compose.foundation.layout.PaddingKt"), "padding", modifier, modifier,
                    Float::class.javaPrimitiveType!!, Float::class.javaPrimitiveType!!, Float::class.javaPrimitiveType!!, Float::class.javaPrimitiveType!!), f1, f2,
                unit,
                exact(drawScope, "getSize", Long::class.javaPrimitiveType!!),
                exact(drawScope, "getDrawContext", drawContext), exact(drawContext, "getCanvas", hostCanvas),
                exact(type("androidx.compose.ui.graphics.AndroidCanvas_androidKt"), "getNativeCanvas", Canvas::class.java, hostCanvas),
                requireNotNull(HostComposeCardPositionAccess.resolve(loader)),
                dynamicLayout)
        }.onFailure { runCatching { onError(it) } }.getOrNull()
    }
}

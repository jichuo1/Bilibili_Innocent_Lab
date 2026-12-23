// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.hostui.chrome

import com.Bilibili_Innocent_Lab.xposedmodule.runtime.KavaMemberLookup as Lookup
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import java.lang.reflect.Proxy
import kotlin.math.roundToInt

/**
 * 测量期动态胶囊边距/高度修饰器。
 * 在 Compose `Measure` 阶段直接读取实时父 `Constraints`，避免在 `onMeasure` 期间因静态读取
 * 尚未更新的 `View.getWidth()` 把过时宽屏内缩带入窄窗或平行视界，将内容宽度压成 0 引发渲染死锁。
 */
internal class HostComposeDynamicDockLayout private constructor(
    private val empty: Any,
    private val layoutModifier: Method,
    private val then: Method,
    private val f1: Class<*>,
    private val f3: Class<*>,
    private val scope: Class<*>,
    private val measurable: Class<*>,
    private val measureChild: Method,
    private val unboxConstraints: Method,
    private val constraintsClass: Class<*>,
    private val getMinWidth: Method,
    private val getMaxWidth: Method,
    private val getHasBoundedWidth: Method,
    private val getMinHeight: Method,
    private val getMaxHeight: Method,
    private val getHasBoundedHeight: Method,
    private val buildConstraints: Method,
    private val scopeLayout: Method,
    private val placeWidth: Method,
    private val placeHeight: Method,
    private val placeRelative: Method,
    private val unit: Any
) {
    fun wrap(original: Any, painter: HostComposeChromePainter): Any {
        val block = function(f3, "HostChromeDockMeasure") { args ->
            val values = requireNotNull(args)
            val receiver = requireNotNull(values.getOrNull(0)).also { check(scope.isInstance(it)) }
            val child = requireNotNull(values.getOrNull(1)).also { check(measurable.isInstance(it)) }
            val packed = runCatching {
                val raw = values.getOrNull(2)
                when (raw) {
                    is Long -> raw
                    else -> nativeCall {
                        unboxConstraints.invoke(requireNotNull(raw).also { check(constraintsClass.isInstance(it)) }) as Long
                    }
                }
            }.getOrElse { error ->
                runCatching { painter.failure(error) }.let { }
                return@function safeScopeLayout(receiver, painter, 0, 0, measured = null, offsetX = 0)
            }
            measure(receiver, child, packed, painter)
        }
        val layoutOnly = requireNotNull(nativeCall { layoutModifier.invoke(null, empty, block) })
        return requireNotNull(nativeCall { then.invoke(layoutOnly, original) })
    }

    private fun measure(scopeReceiver: Any, child: Any, packed: Long, painter: HostComposeChromePainter): Any {
        val planned = runCatching { nativeCall { plan(packed, painter) } }.getOrElse { error ->
            runCatching { painter.failure(error) }.let { }
            null
        } ?: return measurePassThrough(scopeReceiver, child, packed, painter)

        val measured = nativeCall { measureChild.invoke(child, planned.childConstraints)!! }
        return runCatching {
            val childW = nativeCall { placeWidth.invoke(measured) as Int }.coerceAtLeast(0)
            val childH = nativeCall { placeHeight.invoke(measured) as Int }.coerceAtLeast(0)
            val outerW = (childW + planned.marginPx * 2).let {
                if (planned.hasBoundedW) it.coerceIn(planned.minW, planned.maxW) else it.coerceAtLeast(planned.minW)
            }.coerceAtLeast(0)
            val outerH = (childH + planned.bottomPx).let {
                if (planned.hasBoundedH) it.coerceIn(planned.minH, planned.maxH) else it.coerceAtLeast(planned.minH)
            }.coerceAtLeast(0)
            val placement = safePlacement(painter, measured, planned.marginPx)
            requireNotNull(nativeCall {
                scopeLayout.invoke(scopeReceiver, outerW, outerH, emptyMap<Any, Any>(), placement)
            })
        }.getOrElse { error ->
            runCatching { painter.failure(error) }.let { }
            val w = runCatching { nativeCall { placeWidth.invoke(measured) as Int } }.getOrDefault(0).coerceAtLeast(0)
            val h = runCatching { nativeCall { placeHeight.invoke(measured) as Int } }.getOrDefault(0).coerceAtLeast(0)
            safeScopeLayout(scopeReceiver, painter, w, h, measured, offsetX = 0)
        }
    }

    private fun measurePassThrough(scopeReceiver: Any, child: Any, packed: Long, painter: HostComposeChromePainter): Any {
        val measured = nativeCall { measureChild.invoke(child, packed)!! }
        val w = runCatching { nativeCall { placeWidth.invoke(measured) as Int } }.getOrDefault(0).coerceAtLeast(0)
        val h = runCatching { nativeCall { placeHeight.invoke(measured) as Int } }.getOrDefault(0).coerceAtLeast(0)
        return safeScopeLayout(scopeReceiver, painter, w, h, measured, offsetX = 0)
    }

    private fun safePlacement(painter: HostComposeChromePainter, measured: Any, offsetX: Int): Any =
        function(f1, "HostChromeDockPlace") { placeArgs ->
            runCatching {
                placeArgs?.firstOrNull()?.let { placementScope ->
                    nativeCall { placeRelative.invoke(placementScope, measured, offsetX, 0, 0f) }
                }
            }.onFailure { error -> runCatching { painter.failure(error) }.let { } }
            unit
        }

    private fun safeScopeLayout(
        scopeReceiver: Any,
        painter: HostComposeChromePainter,
        width: Int,
        height: Int,
        measured: Any?,
        offsetX: Int
    ): Any {
        val placement = if (measured != null) {
            safePlacement(painter, measured, offsetX)
        } else {
            function(f1, "HostChromeDockEmptyPlace") { unit }
        }
        return runCatching {
            requireNotNull(nativeCall {
                scopeLayout.invoke(scopeReceiver, width.coerceAtLeast(0), height.coerceAtLeast(0), emptyMap<Any, Any>(), placement)
            })
        }.getOrElse { error ->
            runCatching { painter.failure(error) }.let { }
            throw error
        }
    }

    private class PlannedMeasure(
        val childConstraints: Long,
        val marginPx: Int,
        val bottomPx: Int,
        val minW: Int,
        val maxW: Int,
        val hasBoundedW: Boolean,
        val minH: Int,
        val maxH: Int,
        val hasBoundedH: Boolean
    )

    private fun plan(packed: Long, painter: HostComposeChromePainter): PlannedMeasure? {
        val hasBoundedW = getHasBoundedWidth.invoke(null, packed) as Boolean
        val maxW = getMaxWidth.invoke(null, packed) as Int
        val minW = getMinWidth.invoke(null, packed) as Int
        val hasBoundedH = getHasBoundedHeight.invoke(null, packed) as Boolean
        val maxH = getMaxHeight.invoke(null, packed) as Int
        val minH = getMinHeight.invoke(null, packed) as Int

        val dock = painter.measureLayout(if (hasBoundedW) maxW else null) ?: return null
        val density = painter.currentDensity()
        if (!density.isFinite() || density <= 0f) return null

        val rawMarginPx = if (dock.marginDp > 0f) (dock.marginDp * density).roundToInt().coerceAtLeast(0) else 0
        val marginPx = if (hasBoundedW) rawMarginPx.coerceIn(0, ((maxW - 1).coerceAtLeast(0)) / 2) else rawMarginPx
        val rawBottomPx = if (dock.bottomDp > 0f) (dock.bottomDp * density).roundToInt().coerceAtLeast(0) else 0
        // 无论是否固定高度，有界高度容器均至少保留 1px 内容区，防止极端压缩时内容退化为 0px。
        val bottomPx = if (hasBoundedH) rawBottomPx.coerceIn(0, (maxH - 1).coerceAtLeast(0)) else rawBottomPx
        if (marginPx == 0 && bottomPx == 0 && dock.heightDp == null) return null

        val innerMaxW = if (hasBoundedW) (maxW - marginPx * 2).coerceAtLeast(0) else maxW
        val innerMinW = (minW - marginPx * 2).coerceIn(0, innerMaxW)
        val availMaxH = if (hasBoundedH) (maxH - bottomPx).coerceAtLeast(0) else maxH
        val availMinH = (minH - bottomPx).coerceIn(0, availMaxH)
        val (innerMinH, innerMaxH) = if (dock.heightDp != null) {
            val minContentH = if (availMaxH > 0) 1 else 0
            val fixedH = (dock.heightDp * density).roundToInt().coerceAtLeast(minContentH).coerceIn(availMinH, availMaxH)
            fixedH to fixedH
        } else {
            availMinH to availMaxH
        }
        val childConstraints = buildConstraints.invoke(null, innerMinW, innerMaxW, innerMinH, innerMaxH) as Long
        return PlannedMeasure(
            childConstraints = childConstraints,
            marginPx = marginPx,
            bottomPx = bottomPx,
            minW = minW,
            maxW = maxW,
            hasBoundedW = hasBoundedW,
            minH = minH,
            maxH = maxH,
            hasBoundedH = hasBoundedH
        )
    }

    companion object {
        private inline fun <T> nativeCall(block: () -> T): T = try {
            block()
        } catch (failure: InvocationTargetException) {
            throw failure.targetException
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

        fun resolve(
            loader: ClassLoader,
            modifier: Class<*>,
            empty: Any,
            then: Method,
            f1: Class<*>,
            f3: Class<*>,
            unit: Any,
            onError: (Throwable) -> Unit = {}
        ): HostComposeDynamicDockLayout? {
            val layoutModifierClass = Lookup.classOrNull(loader, "androidx.compose.ui.layout.LayoutModifierKt") ?: return null
            val layoutModifier = Lookup.declaredMethods(layoutModifierClass, makeAccessible = true).singleOrNull {
                matchesComposeName(it.name, "layout") &&
                    Modifier.isStatic(it.modifiers) &&
                    it.returnType == modifier &&
                    it.parameterTypes.contentEquals(arrayOf(modifier, f3))
            } ?: return null
            return runCatching {
                fun type(name: String) = requireNotNull(Lookup.classOrNull(loader, name))
                fun declaredExact(owner: Class<*>, prefix: String, staticOnly: Boolean, result: Class<*>, vararg params: Class<*>) =
                    Lookup.declaredMethods(owner, makeAccessible = true).single {
                        matchesComposeName(it.name, prefix) &&
                            Modifier.isStatic(it.modifiers) == staticOnly &&
                            it.returnType == result &&
                            it.parameterTypes.contentEquals(params)
                    }

                val intType = Int::class.javaPrimitiveType!!
                val longType = Long::class.javaPrimitiveType!!
                val floatType = Float::class.javaPrimitiveType!!
                val boolType = Boolean::class.javaPrimitiveType!!

                val scope = type("androidx.compose.ui.layout.MeasureScope")
                val measurable = type("androidx.compose.ui.layout.Measurable")
                val placeable = type("androidx.compose.ui.layout.Placeable")
                val placementScope = type("androidx.compose.ui.layout.Placeable\$PlacementScope")
                val result = type("androidx.compose.ui.layout.MeasureResult")
                val constraintsClass = type("androidx.compose.ui.unit.Constraints")
                val constraintsKt = type("androidx.compose.ui.unit.ConstraintsKt")

                val measureChild = Lookup.methods(measurable, includeSuperclasses = true, makeAccessible = true).single {
                    matchesComposeName(it.name, "measure") && it.returnType == placeable &&
                        it.parameterTypes.contentEquals(arrayOf(longType))
                }
                val unboxConstraints = declaredExact(constraintsClass, "unbox", staticOnly = false, result = longType)
                val getMinWidth = declaredExact(constraintsClass, "getMinWidth", staticOnly = true, result = intType, longType)
                val getMaxWidth = declaredExact(constraintsClass, "getMaxWidth", staticOnly = true, result = intType, longType)
                val getHasBoundedWidth = declaredExact(constraintsClass, "getHasBoundedWidth", staticOnly = true, result = boolType, longType)
                val getMinHeight = declaredExact(constraintsClass, "getMinHeight", staticOnly = true, result = intType, longType)
                val getMaxHeight = declaredExact(constraintsClass, "getMaxHeight", staticOnly = true, result = intType, longType)
                val getHasBoundedHeight = declaredExact(constraintsClass, "getHasBoundedHeight", staticOnly = true, result = boolType, longType)
                val buildConstraints = declaredExact(constraintsKt, "Constraints", staticOnly = true, result = longType, intType, intType, intType, intType)
                val scopeLayout = requireNotNull(Lookup.publicMethodOrNull(scope, "layout", intType, intType, Map::class.java, f1))
                    .also { check(it.returnType == result) }
                val placeWidth = requireNotNull(Lookup.publicMethodOrNull(placeable, "getWidth"))
                val placeHeight = requireNotNull(Lookup.publicMethodOrNull(placeable, "getHeight"))
                val placeRelative = declaredExact(placementScope, "placeRelative", staticOnly = false, result = Void.TYPE, placeable, intType, intType, floatType)

                HostComposeDynamicDockLayout(
                    empty = empty,
                    layoutModifier = layoutModifier,
                    then = then,
                    f1 = f1,
                    f3 = f3,
                    scope = scope,
                    measurable = measurable,
                    measureChild = measureChild,
                    unboxConstraints = unboxConstraints,
                    constraintsClass = constraintsClass,
                    getMinWidth = getMinWidth,
                    getMaxWidth = getMaxWidth,
                    getHasBoundedWidth = getHasBoundedWidth,
                    getMinHeight = getMinHeight,
                    getMaxHeight = getMaxHeight,
                    getHasBoundedHeight = getHasBoundedHeight,
                    buildConstraints = buildConstraints,
                    scopeLayout = scopeLayout,
                    placeWidth = placeWidth,
                    placeHeight = placeHeight,
                    placeRelative = placeRelative,
                    unit = unit
                )
            }.onFailure { runCatching { onError(it) }.let { } }.getOrNull()
        }
    }
}

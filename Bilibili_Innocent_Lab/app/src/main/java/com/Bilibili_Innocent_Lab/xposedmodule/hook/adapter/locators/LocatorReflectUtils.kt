// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.locators

import com.Bilibili_Innocent_Lab.xposedmodule.hook.VersionAdapter.HookPoint
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.KavaMemberLookup
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.ref.classOf
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.ref.isPublic
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.ref.isStatic
import java.lang.reflect.Method
import java.lang.reflect.ParameterizedType
import java.lang.reflect.Type
import java.lang.reflect.WildcardType
import java.util.ArrayDeque

/** 跨包入口（供 `VersionAdapter` 显式导入）；同包定位器直接使用下方包级反射原语。 */
internal object LocatorReflectUtils {
    internal fun Method.toHookPoint(): HookPoint = HookPoint(declaringClass.name, name, parameterTypes.map { it.name })
    internal fun HookPoint.label(): String = "$className#$methodName${paramClassNames?.joinToString(",", "(", ")").orEmpty()}"
}

internal val INTEGRAL_TYPES: Set<Class<*>> = setOf(
    classOf<Int>(), classOf<Long>(), classOf<Int>(primitiveType = false), classOf<Long>(primitiveType = false)
)
internal val BOOLEAN_TYPES: Set<Class<*>> = setOf(classOf<Boolean>(), classOf<Boolean>(primitiveType = false))

internal fun Class<*>.isIntegralType(): Boolean = this in INTEGRAL_TYPES
internal fun Class<*>.isBooleanType(): Boolean = this in BOOLEAN_TYPES
internal fun Class<*>.isNonPrimitive(): Boolean = !isPrimitive && this != Void.TYPE

internal fun Type.rawClassOrNull(): Class<*>? = when (this) {
    is Class<*> -> this
    is ParameterizedType -> rawType as? Class<*>
    is WildcardType -> upperBounds.firstNotNullOfOrNull { it.rawClassOrNull() }
    else -> null
}

internal fun Type.singleTypeArgRawClass(): Class<*>? =
    (this as? ParameterizedType)?.actualTypeArguments?.singleOrNull()?.rawClassOrNull()

internal fun Type.singleTypeArgClass(): Class<*>? =
    (this as? ParameterizedType)?.actualTypeArguments?.singleOrNull() as? Class<*>

internal fun Method.toHookPoint(): HookPoint = HookPoint(declaringClass.name, name, parameterTypes.map { it.name })
internal fun HookPoint.label(): String = "$className#$methodName${paramClassNames?.joinToString(",", "(", ")").orEmpty()}"

/** 按宿主类层级名称判断类型，避免模块与宿主各自打包 AndroidX 时 Class 身份不同。 */
internal fun Class<*>.hasSuperclassNamed(expectedName: String): Boolean =
    generateSequence(this) { it.superclass }.any { it.name == expectedName }

/** 通过类名遍历接口层级，避免宿主 AndroidX 与模块 ClassLoader 身份差异。 */
internal fun Class<*>.implementsInterfaceNamed(expectedName: String): Boolean {
    val pending = ArrayDeque<Class<*>>().apply { add(this@implementsInterfaceNamed) }
    val visited = HashSet<Class<*>>()
    while (pending.isNotEmpty()) {
        val current = pending.removeFirst()
        if (!visited.add(current)) continue
        current.interfaces.forEach { if (it.name == expectedName) return true; pending.addLast(it) }
        current.superclass?.let(pending::addLast)
    }
    return false
}

internal fun ClassLoader.firstClass(candidates: Iterable<String>): Class<*>? =
    candidates.firstNotNullOfOrNull { KavaMemberLookup.classOrNull(this, it) }

internal fun ClassLoader.loadClasses(candidates: Iterable<String>): Sequence<Class<*>> =
    candidates.asSequence().mapNotNull { KavaMemberLookup.classOrNull(this, it) }

internal fun ClassLoader.collectMethods(
    candidates: Iterable<String>, includeSupers: Boolean = true,
    classFilter: (Class<*>) -> Boolean = { true }, accept: (Class<*>, Method) -> Boolean
): List<Method> = loadClasses(candidates).filter(classFilter).flatMap { owner ->
    val list = if (includeSupers) KavaMemberLookup.methods(owner, includeSuperclasses = true, makeAccessible = true) { accept(owner, it) }
    else KavaMemberLookup.declaredMethods(owner, makeAccessible = true) { accept(owner, it) }
    list.asSequence()
}.distinctBy(Method::toGenericString).toList()

internal fun ClassLoader.collectHookPoints(
    candidates: Iterable<String>, includeSupers: Boolean = true,
    classFilter: (Class<*>) -> Boolean = { true }, accept: (Class<*>, Method) -> Boolean
): List<HookPoint> = collectMethods(candidates, includeSupers, classFilter, accept).map { it.toHookPoint() }

internal fun Class<*>.uniqueMethod(includeSupers: Boolean = true, accept: (Method) -> Boolean): Method? {
    val list = if (includeSupers) KavaMemberLookup.methods(this, includeSuperclasses = true, makeAccessible = true, accept)
    else KavaMemberLookup.declaredMethods(this, makeAccessible = true, accept)
    return list.distinctBy(Method::toGenericString).singleOrNull()
}

internal fun Class<*>.uniqueGetter(
    name: String, publicOnly: Boolean = false, includeSupers: Boolean = true, accept: (Method) -> Boolean = { true }
): Method? = uniqueMethod(includeSupers) {
    it.name == name && it.parameterCount == 0 && !it.isStatic && (!publicOnly || it.isPublic) && accept(it)
}

internal fun Class<*>.exactNoArg(name: String, publicOnly: Boolean = false, accept: (Method) -> Boolean = { true }): Method? =
    KavaMemberLookup.methodOrNull(this, name)?.takeIf {
        !it.isStatic && it.parameterCount == 0 && (!publicOnly || it.isPublic) && accept(it)
    }

internal fun Class<*>.defaultInstanceMethod(): Method? =
    KavaMemberLookup.methodOrNull(this, "getDefaultInstance")?.takeIf {
        it.isStatic && it.parameterCount == 0 && it.returnType == this
    }

internal fun <T> selectUniqueHighestScore(candidates: Iterable<T>, score: (T) -> Int): T? {
    val scored = candidates.map { it to score(it) }.filter { it.second > 0 }
    val highest = scored.maxOfOrNull { it.second } ?: return null
    return scored.filter { it.second == highest }.map { it.first }.singleOrNull()
}

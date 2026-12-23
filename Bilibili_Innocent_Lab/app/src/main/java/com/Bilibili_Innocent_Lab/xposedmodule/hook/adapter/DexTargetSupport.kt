// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter

import com.Bilibili_Innocent_Lab.xposedmodule.hook.VersionAdapter.HookPoint
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.dex.DexAssistQuery
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.dex.DexAssistResult
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.dex.DexAssistSession
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.KavaMemberLookup as Lookup
import org.json.JSONObject
import java.lang.reflect.Method
import java.lang.reflect.Modifier

/**
 * 适配目标通用契约与安全反射辅助：
 * 统一承载类名/方法名白名单、R8 根包扁平化判定、有界 DEX 候选提取、HookPoint 复验、
 * `Map<String, String>` 严格 JSON 编解码与通用 `locate`/`needsQuery` 模板，杜绝 30+ 适配器重复实现。
 */
internal object DexTargetSupport {

    const val MAX_CANDIDATES = 32
    val SYSTEM_PREFIXES = listOf("java.", "javax.", "android.", "androidx.", "kotlin.", "kotlinx.", "dalvik.")
    private val ANONYMOUS_SUFFIX = Regex("""\$\d+$""")

    fun isAsciiIdentifierStart(c: Char): Boolean = c in 'a'..'z' || c in 'A'..'Z' || c == '_' || c == '$'
    fun isAsciiIdentifierPart(c: Char): Boolean = isAsciiIdentifierStart(c) || c in '0'..'9'

    /** R8 扁平化至根包的单段类名（无包点号、1..128 合法 Java 标识符）。 */
    fun isFlattenedOwner(name: String): Boolean = name.length in 1..128 &&
        Character.isJavaIdentifierStart(name[0]) && name.all(Character::isJavaIdentifierPart)

    fun isValidClassName(name: String): Boolean = name.length in 1..512 && !name.startsWith('[') &&
        name.split('.').all { seg ->
            seg.isNotEmpty() && Character.isJavaIdentifierStart(seg[0]) && seg.all(Character::isJavaIdentifierPart)
        }

    fun isValidAsciiClassName(name: String): Boolean = name.length in 1..512 &&
        name.split('.').all { seg -> seg.isNotEmpty() && isAsciiIdentifierStart(seg[0]) && seg.all(::isAsciiIdentifierPart) }

    fun isValidMethodName(name: String): Boolean = name.length in 1..256 &&
        Character.isJavaIdentifierStart(name[0]) && name.all(Character::isJavaIdentifierPart)

    fun isValidAsciiMethodName(name: String): Boolean = name.length in 1..256 &&
        isAsciiIdentifierStart(name[0]) && name.all(::isAsciiIdentifierPart)

    fun allowedOwner(name: String, vararg prefixes: String, allowFlattened: Boolean = true): Boolean =
        name.length in 1..512 && (prefixes.any { name.startsWith(it) } || (allowFlattened && isFlattenedOwner(name)))

    fun allowedNonSystemOwner(
        name: String,
        extraBlocked: List<String> = emptyList(),
        rejectAnonymous: Boolean = false
    ): Boolean = isValidClassName(name) &&
        SYSTEM_PREFIXES.none { name.startsWith(it) } &&
        extraBlocked.none { name.startsWith(it) } &&
        (!rejectAnonymous || !ANONYMOUS_SUFFIX.containsMatchIn(name))

    fun hasAllClasses(loader: ClassLoader, vararg names: String): Boolean = names.all { Lookup.hasClass(loader, it) }
    fun hasAnyClass(loader: ClassLoader, vararg names: String): Boolean = names.any { Lookup.hasClass(loader, it) }

    fun Class<*>.isConcreteClass(): Boolean = !isInterface && !Modifier.isAbstract(modifiers)

    fun Method.isConcreteMethod(static: Boolean? = null): Boolean =
        !isSynthetic && !isBridge && !Modifier.isAbstract(modifiers) &&
            (static == null || Modifier.isStatic(modifiers) == static)

    fun Method.toHookPoint(): HookPoint = HookPoint(declaringClass.name, name, parameterTypes.map(Class<*>::getName))

    fun resolveHookMethod(
        loader: ClassLoader,
        point: HookPoint?,
        expectedParams: List<String>? = null,
        allowedOwner: ((String) -> Boolean)? = null,
        makeAccessible: Boolean = true,
        verify: (Method) -> Boolean = { true }
    ): Method? {
        if (point == null || point.viewField != null) return null
        if (expectedParams != null && point.paramClassNames != expectedParams) return null
        if (allowedOwner != null && !allowedOwner(point.className)) return null
        val owner = Lookup.classOrNull(loader, point.className) ?: return null
        return Lookup.declaredMethods(owner, makeAccessible = makeAccessible) { method ->
            method.name == point.methodName &&
                (point.paramClassNames == null || method.parameterTypes.map(Class<*>::getName) == point.paramClassNames) &&
                verify(method)
        }.singleOrNull()
    }

    fun DexAssistSession?.boundedMethods(query: DexAssistQuery, max: Int = MAX_CANDIDATES): List<Method>? {
        val methods = (this?.result(query) as? DexAssistResult.Candidates)?.methods ?: return null
        return methods.takeIf { it.size <= max }
    }

    fun DexAssistSession?.boundedClasses(query: DexAssistQuery, max: Int = MAX_CANDIDATES): List<Class<*>>? {
        val classes = (this?.result(query) as? DexAssistResult.Candidates)?.classes ?: return null
        return classes.takeIf { it.size <= max }
    }

    fun DexAssistSession?.boundedOwners(query: DexAssistQuery, max: Int = MAX_CANDIDATES): List<Class<*>>? {
        val res = this?.result(query) as? DexAssistResult.Candidates ?: return null
        if (res.classes.size > max || res.methods.size > max) return null
        return (res.classes + res.methods.map(Method::getDeclaringClass)).distinctBy(Class<*>::getName)
    }

    fun DexAssistSession?.boundedMethodOwners(query: DexAssistQuery, max: Int = MAX_CANDIDATES): List<Class<*>>? =
        boundedMethods(query, max)?.map(Method::getDeclaringClass)?.distinct()

    fun isConclusive(result: DexAssistResult?): Boolean = result is DexAssistResult.Candidates ||
        (result is DexAssistResult.Unavailable &&
            (result.reason == DexAssistResult.Reason.NO_MATCH || result.reason == DexAssistResult.Reason.TOO_MANY_MATCHES))

    fun stringMapToJson(map: Map<String, String>, sorted: Boolean = false): JSONObject = JSONObject().apply {
        (if (sorted) map.toSortedMap() else map).forEach { (k, v) -> put(k, v) }
    }

    fun stringMapFromJson(
        obj: JSONObject,
        validKey: (String) -> Boolean,
        validValue: (String) -> Boolean
    ): Map<String, String>? {
        val out = linkedMapOf<String, String>()
        val keys = obj.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            if (!validKey(key) || obj.isNull(key)) return null
            val value = (obj.opt(key) as? String)?.takeIf(validValue) ?: return null
            out[key] = value
        }
        return out
    }
}

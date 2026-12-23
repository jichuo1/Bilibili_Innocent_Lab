// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter

import com.Bilibili_Innocent_Lab.xposedmodule.hook.VersionAdapter.HomeTabPoints
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.DexTargetSupport.isConcreteMethod
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.DexTargetSupport.resolveHookMethod
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.DexTargetSupport.toHookPoint
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.dex.DexAssistQuery
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.dex.DexAssistResult
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.dex.DexAssistSession
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.KavaMemberLookup as Lookup
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.ref.classOf
import java.lang.reflect.Field
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import java.lang.reflect.ParameterizedType

/** 定位 HomeFragmentV2 的 List<Resource> -> List 构建入口及被扁平化/泛型擦除的 Resource 类。 */
internal object HomeTabResourceAdapter {
    const val DIAGNOSTIC = "dex.assist.home_tab_resource"
    val query = DexAssistQuery.HOME_TAB_RESOURCE
    const val HOME_FRAGMENT_V2 = "tv.danmaku.bili.ui.main2.HomeFragmentV2"
    const val EQUALS_ANCHOR = "home_primary_equals_ignore_from"
    private val SYSTEM_PREFIXES = listOf("[", "com.google.") + DexTargetSupport.SYSTEM_PREFIXES
    private val UNSAFE_PROBE_PREFIXES = listOf("android.content.", "android.view.", "android.app.", "android.os.", "java.io.", "java.net.", "kotlinx.coroutines.")
    private val CAMEL_SPLIT = Regex("([a-z0-9])([A-Z])")
    private val PROBE_PAIR = Regex("([A-Za-z_][A-Za-z0-9_]*)[=:]'?(__bil_probe_[0-9]+__)'?")

    internal data class FieldMapping(val idField: String, val titleField: String, val uriField: String, val reporterIdField: String?)

    fun applicable(loader: ClassLoader): Boolean = Lookup.hasClass(loader, HOME_FRAGMENT_V2)

    fun allowedResourceClassName(name: String): Boolean = name.isNotBlank() && name.length <= 512 &&
        !name.startsWith(HOME_FRAGMENT_V2) && SYSTEM_PREFIXES.none { name.startsWith(it) }

    fun verifiedBuildMethod(method: Method): Boolean = method.declaringClass.name == HOME_FRAGMENT_V2 &&
        method.isConcreteMethod(static = false) && method.parameterCount == 1 &&
        List::class.java.isAssignableFrom(method.parameterTypes[0]) && List::class.java.isAssignableFrom(method.returnType)

    fun verifiedResourceClass(type: Class<*>): List<Field>? = runCatching {
        if (type.isInterface || type.isPrimitive || type.isArray || type.isEnum || !allowedResourceClassName(type.name)) return null
        Lookup.declaredFields(type, makeAccessible = true) { !Modifier.isStatic(it.modifiers) && it.type == classOf<String>() }.takeIf { it.size >= 3 }
    }.getOrNull()

    private fun semanticTokens(field: Field): Set<String> = linkedSetOf(field.name).also {
        extractJsonAnnotationTokens(field.annotations, it)
    }.mapTo(linkedSetOf(), String::lowercase)

    private fun extractJsonAnnotationTokens(annotations: Array<Annotation>, out: MutableSet<String>) {
        for (ann in annotations) {
            val cls = ann.annotationClass.java
            if (cls.simpleName != "JSONField" && cls.simpleName != "SerializedName") continue
            for (attr in listOf("name", "value")) {
                runCatching { cls.getMethod(attr).invoke(ann) as? String }.getOrNull()?.trim()?.takeIf(String::isNotBlank)?.let { out += it }
            }
            for (attr in listOf("alternateNames", "alternate")) {
                runCatching { cls.getMethod(attr).invoke(ann) as? Array<*> }.getOrNull()?.forEach { item ->
                    (item as? String)?.trim()?.takeIf(String::isNotBlank)?.let { out += it }
                }
            }
        }
    }

    private fun roleFromTokenWords(tokens: Set<String>): String? {
        for (token in tokens) {
            val words = token.replace(CAMEL_SPLIT, "$1_$2").split('_', '-', '.').map(String::lowercase).filter(String::isNotEmpty)
            val joined = words.joinToString("")
            when {
                joined in setOf("reporterid", "reportid", "tabid") || (("report" in words || "reporter" in words) && "id" in words) -> return "reporter"
                joined == "id" || (words.lastOrNull() == "id" && "tab" in words) -> return "id"
                joined in setOf("title", "name") || "title" in words || words.lastOrNull() == "name" -> return "title"
                joined in setOf("uri", "url") || "uri" in words || "url" in words -> return "uri"
            }
        }
        return null
    }

    private fun isSafeProbeClass(type: Class<*>, stringFields: List<Field>): Boolean = !Modifier.isAbstract(type.modifiers) && stringFields.size <= 16 &&
        Lookup.declaredFields(type) { !Modifier.isStatic(it.modifiers) }.all { f -> UNSAFE_PROBE_PREFIXES.none { f.type.name.startsWith(it) } }

    private fun inferR8RolesByUsageAndConstants(resource: Class<*>, stringFields: List<Field>): Map<String, Field> {
        val inferred = linkedMapOf<String, MutableSet<Field>>()
        fun record(role: String, field: Field) { inferred.getOrPut(role) { linkedSetOf() } += field }
        stringFields.forEach { f -> roleFromTokenWords(semanticTokens(f))?.let { record(it, f) } }
        if (isSafeProbeClass(resource, stringFields)) runCatching {
            val instance = Lookup.declaredConstructors(resource, makeAccessible = true).firstOrNull { it.parameterCount == 0 }?.newInstance() ?: return@runCatching
            for (f in stringFields) {
                val init = f.get(instance) as? String ?: continue
                val l = init.lowercase()
                if (l.startsWith("http://") || l.startsWith("https://") || l.startsWith("bilibili://") || (init.startsWith("/") && init.length > 1)) record("uri", f)
            }
            val markerToField = linkedMapOf<String, Field>()
            stringFields.forEachIndexed { i, f ->
                val marker = "__bil_probe_${i}__"
                if (runCatching { f.set(instance, marker) }.isSuccess) markerToField[marker] = f
            }
            if (markerToField.isNotEmpty()) {
                Lookup.declaredMethods(resource, makeAccessible = true) {
                    !Modifier.isStatic(it.modifiers) && it.parameterCount == 0 && it.returnType == classOf<String>() && it.name != "toString"
                }.forEach { g ->
                    val tokens = linkedSetOf(g.name.removePrefix("get").lowercase()).also { extractJsonAnnotationTokens(g.annotations, it) }
                    val role = roleFromTokenWords(tokens) ?: return@forEach
                    runCatching { g.invoke(instance) as? String }.getOrNull()?.let(markerToField::get)?.let { record(role, it) }
                }
                if (runCatching { resource.getMethod("toString").declaringClass != Any::class.java }.getOrDefault(false)) {
                    val rendered = runCatching { instance.toString() }.getOrNull().orEmpty()
                    for (m in PROBE_PAIR.findAll(rendered)) {
                        val field = markerToField[m.groupValues[2]] ?: continue
                        roleFromTokenWords(setOf(m.groupValues[1].lowercase()))?.let { record(it, field) }
                    }
                }
            }
        }
        val uniqueByRole = inferred.mapNotNull { (r, fs) -> fs.singleOrNull()?.let { r to it } }.toMap()
        val counts = uniqueByRole.values.groupingBy { it }.eachCount()
        return uniqueByRole.filterValues { counts[it] == 1 }
    }

    internal fun resolveFieldMapping(resource: Class<*>): FieldMapping? {
        val stringFields = verifiedResourceClass(resource) ?: return null
        val tokensByField = stringFields.associateWith(::semanticTokens)
        fun uniqueField(vararg keys: String) = stringFields.singleOrNull { f -> keys.any { it in tokensByField.getValue(f) } }
        val semId = uniqueField("id"); val semTitle = uniqueField("title", "name"); val semUri = uniqueField("uri", "url")
        val semRep = uniqueField("reporterid", "reportid", "report_id", "tabid", "tab_id")
        if (semId != null && semTitle != null && semUri != null && setOf(semId, semTitle, semUri).size == 3) {
            return FieldMapping(semId.name, semTitle.name, semUri.name, semRep?.takeIf { it != semId && it != semTitle && it != semUri }?.name)
        }
        val used = linkedSetOf<Field>()
        val rId = semId?.also(used::add); val rTitle = semTitle?.takeIf(used::add); val rUri = semUri?.takeIf(used::add); val rRep = semRep?.takeIf(used::add)
        val inferred = inferR8RolesByUsageAndConstants(resource, stringFields)
        val fId = rId ?: inferred["id"]?.takeIf(used::add)
        val fTitle = rTitle ?: inferred["title"]?.takeIf(used::add)
        val fUri = rUri ?: inferred["uri"]?.takeIf(used::add)
        val fRep = rRep ?: inferred["reporter"]?.takeIf(used::add)
        val remaining = stringFields.filter { it !in used }.sortedBy(Field::getName).iterator()
        fun next() = if (remaining.hasNext()) remaining.next() else null
        val id = fId ?: next() ?: return null
        val title = fTitle ?: next() ?: return null
        val uri = fUri ?: next() ?: return null
        return FieldMapping(id.name, title.name, uri.name, (fRep ?: next())?.name)
    }

    internal fun hasResourceConstructorShape(type: Class<*>): Boolean = runCatching {
        val str = classOf<String>()
        Lookup.declaredConstructors(type).any { c ->
            val p = c.parameterTypes
            (p.size == 4 || p.size == 5) && p[0] == str && p[1] == str && p[2] != str && !p[2].isPrimitive && p[3] == str && (p.size == 4 || p[4] == str)
        }
    }.getOrDefault(false)

    fun buildPoints(build: Method, resource: Class<*>): HomeTabPoints? {
        if (!verifiedBuildMethod(build)) return null
        val m = resolveFieldMapping(resource) ?: return null
        return HomeTabPoints(build.toHookPoint(), resource.name, m.idField, m.titleField, m.uriField, m.reporterIdField)
    }

    fun resolve(loader: ClassLoader, cached: HomeTabPoints?): HomeTabPoints? {
        val points = cached ?: return null
        if (points.buildMethod.className != HOME_FRAGMENT_V2 || !allowedResourceClassName(points.resourceClassName)) return null
        val build = resolveHookMethod(loader, points.buildMethod, makeAccessible = false, verify = ::verifiedBuildMethod) ?: return null
        val resource = Lookup.classOrNull(loader, points.resourceClassName) ?: return null
        val names = verifiedResourceClass(resource)?.mapTo(hashSetOf(), Field::getName) ?: return null
        val required = listOf(points.idField, points.titleField, points.uriField)
        if (required.any { it.isBlank() || it !in names } || required.distinct().size != 3) return null
        val reporter = points.reporterIdField
        if (reporter != null && (reporter.isBlank() || reporter !in names || reporter in required)) return null
        return HomeTabPoints(build.toHookPoint(), resource.name, points.idField, points.titleField, points.uriField, reporter)
    }

    fun select(candidates: DexAssistResult.Candidates): HomeTabPoints? {
        if (candidates.methods.size > DexTargetSupport.MAX_CANDIDATES || candidates.classes.size > DexTargetSupport.MAX_CANDIDATES) return null
        val validBuilds = candidates.methods.asSequence().filter(::verifiedBuildMethod).distinctBy(Method::toGenericString).toList()
        if (validBuilds.isEmpty()) return null
        val anchored = candidates.classes.distinctBy(Class<*>::getName).filter { verifiedResourceClass(it) != null }
        if (anchored.size > 1) return null
        if (anchored.size == 1) return validBuilds.singleOrNull()?.let { buildPoints(it, anchored.single()) }
        return validBuilds.mapNotNull { build ->
            val genericArg = (build.genericParameterTypes.firstOrNull() as? ParameterizedType)?.actualTypeArguments?.singleOrNull() as? Class<*>
            val pool = (candidates.relatedClasses[build].orEmpty() + listOfNotNull(genericArg)).distinctBy(Class<*>::getName).filter { verifiedResourceClass(it) != null }
            val resource = pool.singleOrNull() ?: pool.filter(::hasResourceConstructorShape).singleOrNull() ?: return@mapNotNull null
            buildPoints(build, resource)
        }.singleOrNull()
    }

    fun needsQuery(loader: ClassLoader, directFound: Boolean, cached: HomeTabPoints?, enabled: Boolean, attempted: Boolean): Boolean =
        enabled && !attempted && !directFound && applicable(loader) && resolve(loader, cached) == null

    fun locate(loader: ClassLoader, session: DexAssistSession?, enabled: Boolean, direct: HomeTabPoints?, cached: HomeTabPoints?, planned: Boolean): HomeTabPoints? {
        if (!enabled) return direct ?: cached
        direct?.let { return it }
        resolve(loader, cached)?.let { return it }
        if (!planned) return null
        return (session?.result(query) as? DexAssistResult.Candidates)?.let(::select)
    }
}

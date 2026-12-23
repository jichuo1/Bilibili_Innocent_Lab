// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter

import android.view.View
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.DexTargetSupport.allowedOwner
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.DexTargetSupport.boundedMethodOwners
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.DexTargetSupport.isConcreteClass
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.DexTargetSupport.stringMapFromJson
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.DexTargetSupport.stringMapToJson
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.dex.DexAssistQuery
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.dex.DexAssistSession
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.commentReplyBindingShape
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.KavaMemberLookup as Lookup
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.ref.classOf
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.ref.isStatic
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.ref.isSubclassOf
import org.json.JSONObject
import java.lang.reflect.Method
import java.lang.reflect.Modifier

/** Discovers and structurally verifies the three native comment action-bar reply-button handler owners (`legacy`, `next`, `exp3`). */
internal object CommentReplyButtonAdapter {
    const val DIAGNOSTIC = "dex.assist.comment_reply_button_native"
    val query = DexAssistQuery.COMMENT_REPLY_BUTTON_NATIVE
    const val COMMENT_ITEM = "com.bilibili.app.comment3.data.model.CommentItem"
    const val HOLDER_PACKAGE = "com.bilibili.app.comment3.ui.holder"
    const val PLANT_SEEDS_VIEW = "com.bilibili.app.comment3.ui.widget.CommentCmPlantSeedsView"
    val FAMILIES = listOf("legacy", "next", "exp3")
    val LEGACY_PACKAGES = mapOf(
        "legacy" to "com.bilibili.app.comment3.ui.holder.handle",
        "next" to "com.bilibili.app.comment3.ui.nextholder.handle",
        "exp3" to "com.bilibili.app.comment3.ui.nextholderexp3.handle"
    )
    private val LEGACY_PREFIXES = LEGACY_PACKAGES.values.map { "$it." }.toTypedArray()
    private const val MAX_CANDIDATES = 64

    data class NativePlan(val method: Method, val index: Int, val binding: Class<*>)

    fun applicable(loader: ClassLoader): Boolean = Lookup.hasClass(loader, COMMENT_ITEM)
    fun allowedOwnerName(name: String): Boolean = allowedOwner(name, *LEGACY_PREFIXES)
    fun validCache(owners: Map<String, String>): Boolean = owners.keys.all { it in FAMILIES } && owners.values.all(::allowedOwnerName)
    fun toJson(owners: Map<String, String>): JSONObject = stringMapToJson(owners)
    fun fromJson(obj: JSONObject): Map<String, String>? = stringMapFromJson(obj, { it in FAMILIES }, ::allowedOwnerName)

    internal fun bindingShape(type: Class<*>): String? {
        if (type.isPrimitive || type.isArray || type.isInterface) return null
        if (type.interfaces.none { it.name == "androidx.viewbinding.ViewBinding" }) return null
        if (Lookup.declaredMethods(type).none { it.name == "getRoot" && it.parameterCount == 0 && it.returnType isSubclassOf classOf<View>() }) return null
        val fields = Lookup.declaredFields(type).filterNot { it.isStatic }
        if (fields.any { !Modifier.isFinal(it.modifiers) }) return null
        return commentReplyBindingShape(fields.map { it.type.name })
    }

    internal fun inspectOwnerForAnyFamily(owner: Class<*>): Pair<String, List<NativePlan>>? = runCatching {
        if (!allowedOwnerName(owner.name) || !owner.isConcreteClass()) return null
        val shapes = hashMapOf<Class<*>, String?>()
        val matched = Lookup.declaredMethods(owner).mapNotNull { method ->
            if (method.isBridge || method.isSynthetic || method.returnType != Void.TYPE ||
                method.parameterCount !in 2..5 || method.parameterTypes[0].name != COMMENT_ITEM) return@mapNotNull null
            val hits = method.parameterTypes.indices.mapNotNull { i ->
                val t = method.parameterTypes[i]
                shapes.getOrPut(t) { bindingShape(t) }?.let { i to (t to it) }
            }
            hits.singleOrNull()?.let { (i, bs) -> NativePlan(method, i, bs.first) to bs.second }
        }
        if (matched.isEmpty()) return null
        val family = matched.map { it.second }.distinct().singleOrNull() ?: return null
        val plans = matched.map { it.first }
        if (plans.map { it.binding }.distinct().size != 1) return null
        family to plans
    }.getOrNull()

    internal fun inspectOwner(owner: Class<*>, family: String): List<NativePlan> =
        inspectOwnerForAnyFamily(owner)?.takeIf { it.first == family }?.second.orEmpty()

    private fun directPlansFor(loader: ClassLoader, families: Collection<String>): Map<String, List<NativePlan>> = buildMap {
        LEGACY_PACKAGES.forEach { (family, pkg) ->
            if (family !in families) return@forEach
            ('a'..'z').mapNotNull { s -> Lookup.classOrNull(loader, "$pkg.$s")?.let { inspectOwner(it, family).takeIf(List<*>::isNotEmpty) } }
                .singleOrNull()?.let { put(family, it) }
        }
    }

    fun directPlans(loader: ClassLoader): Map<String, List<NativePlan>> = directPlansFor(loader, FAMILIES)
    fun directOwners(loader: ClassLoader): Map<String, String> = directPlans(loader).mapValues { it.value.first().method.declaringClass.name }

    fun resolvePlans(loader: ClassLoader, cached: Map<String, String>): Map<String, List<NativePlan>> = buildMap {
        FAMILIES.forEach { f ->
            val owner = cached[f]?.takeIf(::allowedOwnerName)?.let { Lookup.classOrNull(loader, it) } ?: return@forEach
            inspectOwner(owner, f).takeIf { it.isNotEmpty() }?.let { put(f, it) }
        }
        val missing = FAMILIES.filter { it !in this }
        if (missing.isNotEmpty()) putAll(directPlansFor(loader, missing))
    }

    fun resolveOwners(loader: ClassLoader, cached: Map<String, String>): Map<String, String> =
        resolvePlans(loader, cached).mapValues { it.value.first().method.declaringClass.name }

    fun needsQuery(loader: ClassLoader, cached: Map<String, String>, enabled: Boolean, attempted: Boolean): Boolean =
        enabled && !attempted && applicable(loader) && resolveOwners(loader, cached).size < FAMILIES.size

    fun locate(loader: ClassLoader, session: DexAssistSession?, enabled: Boolean, cached: Map<String, String>, planned: Boolean): Map<String, String> {
        if (!enabled) return cached
        val resolved = resolveOwners(loader, cached).toMutableMap()
        if (!planned || resolved.size == FAMILIES.size) return resolved
        val owners = session.boundedMethodOwners(query, MAX_CANDIDATES) ?: return resolved
        val discovered = linkedMapOf<String, MutableSet<String>>()
        owners.forEach { o -> inspectOwnerForAnyFamily(o)?.let { (f, _) -> discovered.getOrPut(f) { linkedSetOf() } += o.name } }
        FAMILIES.forEach { f -> if (f !in resolved) discovered[f]?.singleOrNull()?.let { resolved[f] = it } }
        return resolved
    }
}

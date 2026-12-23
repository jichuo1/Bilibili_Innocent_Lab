// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter

import com.Bilibili_Innocent_Lab.xposedmodule.hook.VersionAdapter.HookPoint
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.DexTargetSupport.allowedOwner
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.DexTargetSupport.boundedMethods
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.DexTargetSupport.isConcreteClass
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.DexTargetSupport.isConcreteMethod
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.DexTargetSupport.toHookPoint
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.dex.DexAssistQuery
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.dex.DexAssistSession
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.DetailUnitedPresentationPurifyPolicy
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.SpecialTopicTagsModelCleaner
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.KavaMemberLookup as Lookup
import java.lang.reflect.Method

/** Discovers and structurally verifies the detail page `SpecialTag -> tags model` static mapper. */
internal object DetailSpecialTagAdapter {
    const val DIAGNOSTIC = "dex.assist.detail_special_tag_mapper"
    val query = DexAssistQuery.DETAIL_SPECIAL_TAG_MAPPER
    const val SPECIAL_TAG_CLASS = DetailUnitedPresentationPurifyPolicy.SPECIAL_TAG_CLASS
    const val LEGACY_MAPPER_PACKAGE = "com.bilibili.ship.theseus.united.page.intro.module.tags"
    private val legacyMapperClasses = (listOf("f", "j") + ('a'..'z').map(Char::toString)).distinct().map { "$LEGACY_MAPPER_PACKAGE.$it" }

    data class Plan(val method: Method, val cleaner: SpecialTopicTagsModelCleaner)

    fun applicable(loader: ClassLoader): Boolean = Lookup.hasClass(loader, SPECIAL_TAG_CLASS)
    fun allowedOwnerName(name: String): Boolean = allowedOwner(name, "$LEGACY_MAPPER_PACKAGE.")

    fun inspectMapper(loader: ClassLoader, owner: Class<*>): Plan? = runCatching {
        if (!allowedOwnerName(owner.name) || !owner.isConcreteClass()) return null
        val specialTag = Lookup.classOrNull(loader, SPECIAL_TAG_CLASS) ?: return null
        Lookup.declaredMethods(owner, makeAccessible = true) { m ->
            m.isConcreteMethod(static = true) && m.parameterTypes.contentEquals(arrayOf(specialTag)) &&
                m.returnType != specialTag && !m.returnType.name.startsWith("com.bapis.") &&
                !m.returnType.isPrimitive && m.returnType != Void.TYPE
        }.mapNotNull { m -> SpecialTopicTagsModelCleaner.resolve(m.returnType)?.let { Plan(m, it) } }
            .distinctBy { it.method.toGenericString() }.singleOrNull()
    }.getOrNull()

    fun direct(loader: ClassLoader): Plan? = runCatching {
        legacyMapperClasses.mapNotNull { Lookup.classOrNull(loader, it)?.let { c -> inspectMapper(loader, c) } }
            .distinctBy { it.method.toGenericString() }.singleOrNull()
    }.getOrNull()

    fun resolve(loader: ClassLoader, cached: HookPoint?): Plan? {
        direct(loader)?.let { return it }
        if (cached == null || cached.viewField != null || cached.paramClassNames != listOf(SPECIAL_TAG_CLASS) || !allowedOwnerName(cached.className)) return null
        return Lookup.classOrNull(loader, cached.className)?.let { inspectMapper(loader, it) }?.takeIf { it.method.name == cached.methodName }
    }

    fun needsQuery(loader: ClassLoader, cached: HookPoint?, enabled: Boolean, attempted: Boolean): Boolean =
        enabled && !attempted && applicable(loader) && resolve(loader, cached) == null

    fun locate(loader: ClassLoader, session: DexAssistSession?, enabled: Boolean, cached: HookPoint?, planned: Boolean): HookPoint? {
        if (!enabled) return cached
        resolve(loader, cached)?.let { return it.method.toHookPoint() }
        if (!planned) return null
        return session.boundedMethods(query)?.mapNotNull { m -> inspectMapper(loader, m.declaringClass)?.takeIf { it.method == m } }
            ?.distinctBy { it.method.toGenericString() }?.singleOrNull()?.method?.toHookPoint()
    }
}

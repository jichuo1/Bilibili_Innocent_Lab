// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter

import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.DexTargetSupport.allowedOwner
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.DexTargetSupport.boundedMethodOwners
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.DexTargetSupport.hasAllClasses
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.dex.DexAssistQuery
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.dex.DexAssistSession
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.KavaMemberLookup as Lookup
import java.lang.reflect.Modifier

/** 发现被 R8 扁平化的 TypedContract FeatureFlagContract 子类；复用时重新验真继承与方法签名。 */
internal object CloudKeyFreezeAdapter {
    const val TYPED_CONTRACT_CLASS = "com.bilibili.lib.blconfig.internal.TypedContract"
    const val FEATURE_FLAG_CONTRACT_CLASS = "com.bilibili.lib.blconfig.FeatureFlagContract"
    const val BLCONFIG_INTERNAL_PACKAGE = "com.bilibili.lib.blconfig.internal."
    const val DIAGNOSTIC = "dex.assist.cloud_key_freeze_contract"
    val query = DexAssistQuery.CLOUD_KEY_FREEZE_CONTRACT
    private val LEAF_NAMES = ('a'..'z').map(Char::toString) + ('A'..'Z').map(Char::toString)

    fun applicable(loader: ClassLoader): Boolean = hasAllClasses(loader, TYPED_CONTRACT_CLASS, FEATURE_FLAG_CONTRACT_CLASS)
    fun allowedOwnerName(name: String): Boolean = allowedOwner(name, BLCONFIG_INTERNAL_PACKAGE)

    fun verified(loader: ClassLoader, owner: Class<*>): Boolean = runCatching {
        if (!allowedOwnerName(owner.name)) return false
        val base = Lookup.classOrNull(loader, TYPED_CONTRACT_CLASS) ?: return false
        val flag = Lookup.classOrNull(loader, FEATURE_FLAG_CONTRACT_CLASS) ?: return false
        if (owner.superclass != base || !flag.isAssignableFrom(owner)) return false
        Lookup.declaredMethods(owner) {
            !Modifier.isStatic(it.modifiers) && !Modifier.isAbstract(it.modifiers) &&
                it.name == "getWithDefault" && it.returnType == Boolean::class.javaPrimitiveType &&
                it.parameterTypes.contentEquals(arrayOf(String::class.java, Boolean::class.javaPrimitiveType!!))
        }.size == 1
    }.getOrDefault(false)

    fun direct(loader: ClassLoader): String? = LEAF_NAMES.mapNotNull { Lookup.classOrNull(loader, BLCONFIG_INTERNAL_PACKAGE + it) }
        .filter { verified(loader, it) }.map(Class<*>::getName).distinct().singleOrNull()

    fun resolve(loader: ClassLoader, cached: String?): String? =
        cached?.takeIf(::allowedOwnerName)?.let { Lookup.classOrNull(loader, it) }?.takeIf { verified(loader, it) }?.name

    fun needsQuery(loader: ClassLoader, cached: String?, enabled: Boolean, attempted: Boolean): Boolean =
        enabled && !attempted && applicable(loader) && resolve(loader, cached) == null && direct(loader) == null

    fun locate(loader: ClassLoader, session: DexAssistSession?, enabled: Boolean, cached: String?, planned: Boolean): String? {
        if (!enabled) return cached
        direct(loader)?.let { return it }
        resolve(loader, cached)?.let { return it }
        if (!planned) return null
        return session.boundedMethodOwners(query)?.filter { verified(loader, it) }?.singleOrNull()?.name
    }
}

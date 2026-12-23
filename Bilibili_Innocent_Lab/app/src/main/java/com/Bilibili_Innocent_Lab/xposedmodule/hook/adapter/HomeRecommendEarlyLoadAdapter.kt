// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter

import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.DexTargetSupport.allowedNonSystemOwner
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.DexTargetSupport.boundedClasses
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.DexTargetSupport.hasAllClasses
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.DexTargetSupport.isConcreteClass
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.dex.DexAssistQuery
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.dex.DexAssistSession
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.PegasusLoadMoreShape
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.KavaMemberLookup as Lookup

/** 定位并结构验真首页推荐“加载更多”监听器的底层类名。 */
internal object HomeRecommendEarlyLoadAdapter {
    const val DIAGNOSTIC = "dex.assist.home_recommend_early_load"
    val query = DexAssistQuery.HOME_RECOMMEND_EARLY_LOAD_LISTENER
    private const val RECYCLER_SCROLL_LISTENER = "androidx.recyclerview.widget.RecyclerView\$OnScrollListener"
    private const val RECYCLER_ATTACH_LISTENER = "androidx.recyclerview.widget.RecyclerView\$OnChildAttachStateChangeListener"
    private const val FUNCTION0 = "kotlin.jvm.functions.Function0"
    private const val LEGACY_WIDGET_PACKAGE = "com.bilibili.pegasus.widget."

    fun allowedClassName(name: String): Boolean = allowedNonSystemOwner(name)

    fun applicable(loader: ClassLoader): Boolean =
        hasAllClasses(loader, PegasusLoadMoreShape.PEGASUS_FRAGMENT, RECYCLER_SCROLL_LISTENER, RECYCLER_ATTACH_LISTENER, FUNCTION0)

    fun verify(loader: ClassLoader, candidate: Class<*>): Boolean = runCatching {
        if (!allowedClassName(candidate.name) || !candidate.isConcreteClass()) return false
        val scroll = Lookup.classOrNull(loader, RECYCLER_SCROLL_LISTENER) ?: return false
        val attach = Lookup.classOrNull(loader, RECYCLER_ATTACH_LISTENER)?.takeIf { it.isInterface } ?: return false
        val function0 = Lookup.classOrNull(loader, FUNCTION0)?.takeIf { it.isInterface } ?: return false
        candidate.superclass == scroll && attach.isAssignableFrom(candidate) && PegasusLoadMoreShape.hasValidFields(candidate, function0) != null
    }.getOrDefault(false)

    fun direct(loader: ClassLoader): Class<*>? {
        val scroll = Lookup.classOrNull(loader, RECYCLER_SCROLL_LISTENER) ?: return null
        val attach = Lookup.classOrNull(loader, RECYCLER_ATTACH_LISTENER)?.takeIf { it.isInterface } ?: return null
        val function0 = Lookup.classOrNull(loader, FUNCTION0)?.takeIf { it.isInterface } ?: return null
        PegasusLoadMoreShape.resolveRelocatedListener(loader, scroll, attach, function0)?.takeIf { verify(loader, it) }?.let { return it }
        return ('a'..'z').mapNotNull { Lookup.classOrNull(loader, "$LEGACY_WIDGET_PACKAGE$it")?.takeIf { c -> verify(loader, c) } }.singleOrNull()
    }

    fun resolve(loader: ClassLoader, cached: String?): Class<*>? =
        direct(loader) ?: cached?.takeIf(::allowedClassName)?.let { Lookup.classOrNull(loader, it) }?.takeIf { verify(loader, it) }

    fun needsQuery(loader: ClassLoader, cached: String?, enabled: Boolean, attempted: Boolean): Boolean =
        enabled && !attempted && applicable(loader) && resolve(loader, cached) == null

    fun locate(loader: ClassLoader, session: DexAssistSession?, enabled: Boolean, cached: String?, planned: Boolean): String? {
        if (!enabled) return cached
        resolve(loader, cached)?.let { return it.name }
        if (!planned) return null
        return session.boundedClasses(query)?.filter { verify(loader, it) }?.distinct()?.singleOrNull()?.name
    }
}

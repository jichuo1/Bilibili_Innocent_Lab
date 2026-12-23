// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter

import com.Bilibili_Innocent_Lab.xposedmodule.hook.VersionAdapter.HookPoint
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.DexTargetSupport.resolveHookMethod
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.DexTargetSupport.toHookPoint
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.MemberReflectSupport.cls
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.dex.DexAssistQuery
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.dex.DexAssistResult
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.dex.DexAssistSession
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.HostVideoCardDividerHooks
import com.Bilibili_Innocent_Lab.xposedmodule.hook.hostui.cards.HostOgvCardAdapter
import java.lang.reflect.Method

/** Source trace markers select single-card leaves, never their Lazy/outer page lambdas. */
internal object HostCardSemanticAdapter {
    val families = linkedMapOf(
        DexAssistQuery.OGV_TRENDING_CARD to "trending", DexAssistQuery.OGV_DOUBLE_CARD to "double",
        DexAssistQuery.OGV_UPCOMING_CARD to "upcoming", DexAssistQuery.PEGASUS_DIVIDER to "pegasus_divider"
    )
    val queries: Set<DexAssistQuery> get() = families.keys
    val marks = mapOf(
        DexAssistQuery.OGV_TRENDING_CARD to "com.bilibili.ogv.kmm.operation.trending.TrendingInnerItem (",
        DexAssistQuery.OGV_DOUBLE_CARD to "com.bilibili.ogv.kmm.operation.doublefeed.FeedItemUi (",
        DexAssistQuery.OGV_UPCOMING_CARD to "com.bilibili.ogv.kmm.operation.coming.ComingCardItem ("
    )

    fun validCache(points: Map<String, HookPoint>): Boolean = points.all { (family, p) ->
        family in families.values && p.className.isNotBlank() && p.methodName.isNotBlank() &&
            p.viewField == null && p.paramClassNames?.let { it.size in 3..6 && it.all(String::isNotBlank) } == true
    }

    fun ready(loader: ClassLoader, cached: Map<String, HookPoint>, query: DexAssistQuery): Boolean {
        val family = families[query] ?: return false
        return if (query == DexAssistQuery.PEGASUS_DIVIDER) HostVideoCardDividerHooks.pegasusBoundary(loader, cached[family]) != null
        else HostOgvCardAdapter.resolve(loader, cached).families.singleOrNull { it.id == family }?.points?.isNotEmpty() == true
    }

    fun applicable(loader: ClassLoader, query: DexAssistQuery): Boolean = if (query == DexAssistQuery.PEGASUS_DIVIDER) {
        loader.cls("com.bilibili.pegasus.PegasusFragment") != null
    } else listOf("com.bilibili.ogv.operation3.module.operablecard.a", HostOgvCardAdapter.HCARDS, HostOgvCardAdapter.VCARDS).any { loader.cls(it) != null }

    fun verified(loader: ClassLoader, family: String, method: Method): Boolean =
        if (family == "pegasus_divider") HostVideoCardDividerHooks.verifiedPegasus(loader, method)
        else family in families.values && HostOgvCardAdapter.semanticPoint(loader, family, method) != null

    fun resolve(loader: ClassLoader, family: String, point: HookPoint?): Method? =
        point?.takeIf { validCache(mapOf(family to it)) }?.let { resolveHookMethod(loader, it) { m -> verified(loader, family, m) } }

    fun locate(loader: ClassLoader, cached: Map<String, HookPoint>, session: DexAssistSession?, planned: Set<DexAssistQuery>): Map<String, HookPoint> = buildMap {
        families.forEach { (query, family) ->
            val candidates = if (query in planned) (session?.result(query) as? DexAssistResult.Candidates)?.methods.orEmpty() else emptyList()
            val method = candidates.filter { verified(loader, family, it) }.distinct().singleOrNull()
                ?: if (query !in planned) resolve(loader, family, cached[family]) else null
            method?.let { put(family, it.toHookPoint()) }
        }
    }
}

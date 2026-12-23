// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter

import com.Bilibili_Innocent_Lab.xposedmodule.hook.VersionAdapter.HookPoint
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.DexTargetSupport.toHookPoint
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.MemberReflectSupport.cls
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.dex.DexAssistQuery
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.dex.DexAssistResult
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.dex.DexAssistSession
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.PlayerEndPageRecommendLocator
import org.json.JSONObject

data class PageBoundaryPoints(
    val searchDelivery: String? = null, val searchState: String? = null,
    val endPageMerger: HookPoint? = null, val cardSurfaces: Map<String, HookPoint> = emptyMap()
) {
    fun isValid(): Boolean = HostCardSemanticAdapter.validCache(cardSurfaces) &&
        (searchDelivery == null || SearchHomeRecommendLocator.acceptsDeliveryOwner(searchDelivery)) &&
        (searchState == null || SearchHomeRecommendLocator.acceptsStateOwner(searchState)) &&
        (endPageMerger == null || PlayerEndPageRecommendLocator.mergerOwnerSupported(endPageMerger.className) &&
            endPageMerger.methodName.isNotBlank() && endPageMerger.viewField == null && endPageMerger.paramClassNames == listOf("java.util.List", "java.util.List"))

    fun toJson() = JSONObject().apply {
        searchDelivery?.let { put("search_delivery", it) }
        searchState?.let { put("search_state", it) }
        endPageMerger?.let { put("end_page_merger", it.toJson()) }
        if (cardSurfaces.isNotEmpty()) put("card_surfaces", JSONObject().apply { cardSurfaces.forEach { (f, p) -> put(f, p.toJson()) } })
    }

    companion object {
        fun fromJson(value: JSONObject): PageBoundaryPoints? = runCatching {
            PageBoundaryPoints(
                if (value.has("search_delivery")) value.getString("search_delivery") else null,
                if (value.has("search_state")) value.getString("search_state") else null,
                if (value.has("end_page_merger")) HookPoint.fromJson(value.getJSONObject("end_page_merger")) else null,
                if (value.has("card_surfaces")) value.getJSONObject("card_surfaces").let { c ->
                    c.keys().asSequence().associateWith { HookPoint.fromJson(c.getJSONObject(it)) }
                } else emptyMap()
            ).takeIf(PageBoundaryPoints::isValid)
        }.getOrNull()
    }
}

/** Page-specific, typed boundaries; persisted only inside the exact host/rule fingerprint. */
internal object PageBoundaryAdapter {
    val queries = setOf(DexAssistQuery.SEARCH_HOME_DELIVERY, DexAssistQuery.SEARCH_HOME_STATE, DexAssistQuery.PLAYER_END_PAGE_MERGER) + HostCardSemanticAdapter.queries
    fun diagnostic(query: DexAssistQuery) = "dex.assist.page_boundary." + query.name.lowercase()

    fun ready(loader: ClassLoader, cached: PageBoundaryPoints?, query: DexAssistQuery): Boolean = when (query) {
        DexAssistQuery.SEARCH_HOME_DELIVERY -> SearchHomeRecommendLocator.fastCachedDelivery(loader, cached) || SearchHomeRecommendLocator.locate(loader, cached)?.delivery != null
        DexAssistQuery.SEARCH_HOME_STATE -> SearchHomeRecommendLocator.fastCachedState(loader, cached) || SearchHomeRecommendLocator.locate(loader, cached)?.let { !it.stateExpected || it.state != null } == true
        DexAssistQuery.PLAYER_END_PAGE_MERGER -> PlayerEndPageRecommendLocator.resolve(loader, cached?.endPageMerger)?.mergedList != null
        else -> HostCardSemanticAdapter.ready(loader, cached?.cardSurfaces.orEmpty(), query)
    }

    fun planned(
        loader: ClassLoader, cached: PageBoundaryPoints?, searchEnabled: Boolean, endPageEnabled: Boolean,
        attempted: Set<DexAssistQuery>, styleEnabled: Boolean = false
    ): Set<DexAssistQuery> = buildSet {
        if (styleEnabled) HostCardSemanticAdapter.queries.filterTo(this) {
            it !in attempted && HostCardSemanticAdapter.applicable(loader, it) && !HostCardSemanticAdapter.ready(loader, cached?.cardSurfaces.orEmpty(), it)
        }
        if (searchEnabled) {
            val deliveryOk = DexAssistQuery.SEARCH_HOME_DELIVERY in attempted || SearchHomeRecommendLocator.fastCachedDelivery(loader, cached)
            val stateOk = DexAssistQuery.SEARCH_HOME_STATE in attempted || SearchHomeRecommendLocator.fastCachedState(loader, cached)
            if (!deliveryOk || !stateOk) SearchHomeRecommendLocator.locate(loader, cached)?.let { s ->
                if (!deliveryOk && s.delivery == null) add(DexAssistQuery.SEARCH_HOME_DELIVERY)
                if (!stateOk && s.stateExpected && s.state == null) add(DexAssistQuery.SEARCH_HOME_STATE)
            }
        }
        if (endPageEnabled && loader.cls(PlayerEndPageRecommendLocator.SERVICE) != null &&
            PlayerEndPageRecommendLocator.resolve(loader, cached?.endPageMerger)?.mergedList == null &&
            DexAssistQuery.PLAYER_END_PAGE_MERGER !in attempted) add(DexAssistQuery.PLAYER_END_PAGE_MERGER)
    }

    fun locate(loader: ClassLoader, cached: PageBoundaryPoints?, session: DexAssistSession?, planned: Set<DexAssistQuery>): PageBoundaryPoints? {
        fun cand(q: DexAssistQuery) = if (q in planned) session?.result(q) as? DexAssistResult.Candidates else null
        val delivery = cand(DexAssistQuery.SEARCH_HOME_DELIVERY)?.methods.orEmpty().map { it.declaringClass }.distinct()
            .filter { SearchHomeRecommendLocator.acceptsDeliveryOwner(it.name) && SearchHomeRecommendLocator.delivery(it) != null }.singleOrNull()?.name
        val state = cand(DexAssistQuery.SEARCH_HOME_STATE)?.classes.orEmpty().distinct()
            .filter { SearchHomeRecommendLocator.acceptsStateOwner(it.name) && SearchHomeRecommendLocator.state(it) != null }.singleOrNull()?.name
        val merger = cand(DexAssistQuery.PLAYER_END_PAGE_MERGER)?.methods.orEmpty()
            .filter { PlayerEndPageRecommendLocator.mergerAbi(it, loader) }.distinct().singleOrNull()?.toHookPoint()
        return PageBoundaryPoints(
            delivery ?: cached?.searchDelivery?.takeIf { SearchHomeRecommendLocator.acceptsDeliveryOwner(it) && loader.cls(it)?.let(SearchHomeRecommendLocator::delivery) != null },
            state ?: cached?.searchState?.takeIf { SearchHomeRecommendLocator.acceptsStateOwner(it) && loader.cls(it)?.let(SearchHomeRecommendLocator::state) != null },
            merger ?: cached?.endPageMerger?.takeIf { PlayerEndPageRecommendLocator.cachedMerger(loader, it) != null },
            HostCardSemanticAdapter.locate(loader, cached?.cardSurfaces.orEmpty(), session, planned)
        ).takeIf { it.searchDelivery != null || it.searchState != null || it.endPageMerger != null || it.cardSurfaces.isNotEmpty() }
    }
}

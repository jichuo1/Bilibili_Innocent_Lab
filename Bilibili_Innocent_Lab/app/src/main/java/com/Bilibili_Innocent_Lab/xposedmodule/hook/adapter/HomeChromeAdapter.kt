// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter

import com.Bilibili_Innocent_Lab.xposedmodule.hook.VersionAdapter.HookPoint
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.DexTargetSupport.isConclusive
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.DexTargetSupport.toHookPoint
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.dex.DexAssistQuery
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.dex.DexAssistResult
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.dex.DexAssistSession
import com.Bilibili_Innocent_Lab.xposedmodule.hook.hostui.chrome.HomeChromeComposeLocator
import com.Bilibili_Innocent_Lab.xposedmodule.hook.hostui.chrome.HomeChromeSemanticsPoint
import com.Bilibili_Innocent_Lab.xposedmodule.hook.hostui.chrome.HostComposeSemanticsAccess
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.KavaMemberLookup
import org.json.JSONObject

/** Semantic local chrome boundaries share the existing background DEX session and host cache. */
internal object HomeChromeAdapter {
    val SEMANTICS_MARKS = listOf("ContentDescription", "StateDescription", "TestTag")
    const val SEMANTICS_DIAGNOSTIC = "home.chrome.semantics"
    val families = linkedMapOf(
        DexAssistQuery.HOME_CHROME_TOP to "top", DexAssistQuery.HOME_CHROME_TOP_LAYOUT to "top_layout",
        DexAssistQuery.HOME_CHROME_TOP_BACKDROP to "top_backdrop", DexAssistQuery.HOME_CHROME_TOP_CONTENT to "top_content",
        DexAssistQuery.HOME_CHROME_TOP_RIGHT_ACTIONS to "top_right_actions", DexAssistQuery.HOME_CHROME_BOTTOM to "bottom",
        DexAssistQuery.HOME_CHROME_BOTTOM_ITEM to "bottom_item", DexAssistQuery.HOME_CHROME_BOTTOM_CONTENT to "bottom_content"
    )
    val marks = mapOf(
        DexAssistQuery.HOME_CHROME_TOP to "tv.danmaku.bili.khome.widget.topbar.HomeTopTabRow (",
        DexAssistQuery.HOME_CHROME_TOP_LAYOUT to "tv.danmaku.bili.khome.widget.topbar.CustomScrollableTabRow (",
        DexAssistQuery.HOME_CHROME_TOP_BACKDROP to "tv.danmaku.bili.khome.widget.topbar.NormalScreenSecondRow (",
        DexAssistQuery.HOME_CHROME_TOP_CONTENT to "tv.danmaku.bili.khome.widget.topbar.CustomScrollableTabRow.<anonymous>",
        DexAssistQuery.HOME_CHROME_TOP_RIGHT_ACTIONS to "tv.danmaku.bili.khome.widget.topbar.RightActionButtons (",
        DexAssistQuery.HOME_CHROME_BOTTOM to "tv.danmaku.bili.khome.widget.bottomtab.HomeBottomTabContainer (",
        DexAssistQuery.HOME_CHROME_BOTTOM_ITEM to "tv.danmaku.bili.khome.widget.bottomtab.HomeBottomTabItemView (",
        DexAssistQuery.HOME_CHROME_BOTTOM_CONTENT to "tv.danmaku.bili.khome.widget.bottomtab.HomeBottomTabContainer."
    )

    fun ownerPackage(family: String) = "tv.danmaku.bili.khome.widget.${if (family.startsWith("top")) "topbar" else "bottomtab"}"
    fun flattenedOwner(owner: String, allowNested: Boolean = true): Boolean = owner.isNotEmpty() && '.' !in owner && (allowNested || '$' !in owner)
    fun acceptsOwner(family: String, owner: String): Boolean =
        owner.startsWith(ownerPackage(family) + ".") || flattenedOwner(owner, allowNested = family == "top_content" || family == "bottom_content")
    fun diagnostic(query: DexAssistQuery) = "home.chrome.${families.getValue(query)}"
    fun applicable(loader: ClassLoader): Boolean = KavaMemberLookup.hasClass(loader, "tv.danmaku.bili.khome.vm.HomeFrameViewModel")

    fun validCache(points: Map<String, HookPoint>): Boolean = points.all { (family, p) ->
        family in families.values && acceptsOwner(family, p.className) && p.methodName.isNotBlank() && p.viewField == null &&
            p.paramClassNames?.let {
                (when (family) { "top_content" -> it.size in setOf(2, 11); "bottom_content" -> it.size in setOf(2, 3, 12); else -> it.size in 4..20 }) &&
                    it.all(String::isNotBlank)
            } == true
    }

    fun conclusive(result: DexAssistResult?): Boolean = isConclusive(result)
    fun semanticsNeedsQuery(loader: ClassLoader, previous: HomeChromeSemanticsPoint?, enabled: Boolean, attempted: Boolean, iconOnly: Boolean): Boolean =
        enabled && iconOnly && !attempted && applicable(loader) && HostComposeSemanticsAccess.resolve(loader, previous) == null

    fun locateSemantics(loader: ClassLoader, previous: HomeChromeSemanticsPoint?, result: DexAssistResult?): HomeChromeSemanticsPoint? =
        if (previous != null && HostComposeSemanticsAccess.resolve(loader, previous) != null) previous
        else HostComposeSemanticsAccess.locate(loader, (result as? DexAssistResult.Candidates)?.classes.orEmpty())

    fun planned(loader: ClassLoader, previous: Map<String, HookPoint>, enabled: Boolean, attempted: Set<DexAssistQuery>,
                iconOnly: Boolean = false, topTabCentering: Boolean = false): Set<DexAssistQuery> {
        if ((!enabled && !topTabCentering) || !applicable(loader)) return emptySet()
        val available = HomeChromeComposeLocator.resolve(loader, previous)
        return families.filter { (q, f) -> enabled(f, enabled, iconOnly, topTabCentering) && f !in available && q !in attempted }.keys
    }

    fun enabled(family: String, chrome: Boolean, iconOnly: Boolean, topTabCentering: Boolean): Boolean = when (family) {
        "top_content", "top_right_actions" -> topTabCentering
        "top" -> chrome || topTabCentering
        "bottom_item" -> chrome && iconOnly
        else -> chrome
    }

    fun locate(loader: ClassLoader, previous: Map<String, HookPoint>, session: DexAssistSession?, planned: Set<DexAssistQuery>): Map<String, HookPoint> = buildMap {
        putAll(HomeChromeComposeLocator.resolve(loader, previous))
        planned.forEach { query ->
            val family = families.getValue(query)
            (session?.result(query) as? DexAssistResult.Candidates)?.methods.orEmpty()
                .filter { HomeChromeComposeLocator.verified(loader, family, it) }.distinct().singleOrNull()
                ?.let { put(family, it.toHookPoint()) }
        }
    }

    fun toJson(points: Map<String, HookPoint>) = JSONObject().apply { points.forEach { (k, p) -> put(k, p.toJson()) } }
    fun fromJson(value: JSONObject): Map<String, HookPoint>? = runCatching {
        value.keys().asSequence().associateWith { HookPoint.fromJson(value.getJSONObject(it)) }.takeIf(::validCache)
    }.getOrNull()
}

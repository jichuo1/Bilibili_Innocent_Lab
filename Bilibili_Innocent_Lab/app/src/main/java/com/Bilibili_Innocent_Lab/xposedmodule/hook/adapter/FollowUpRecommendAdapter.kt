// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter

import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.DexTargetSupport.allowedOwner
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.DexTargetSupport.boundedOwners
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.DexTargetSupport.stringMapFromJson
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.DexTargetSupport.stringMapToJson
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.dex.DexAssistQuery
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.dex.DexAssistSession
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.FollowUpRecommendFeatureInstaller
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.FollowUpRecommendFeatureInstaller.Family
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.KavaMemberLookup as Lookup
import org.json.JSONObject

/** 定位关注后推荐 UP 请求协程体（theseus / theseus2 双家族 `$requestRecommendUp$1` 漂移与根包扁平化兜底）。 */
internal object FollowUpRecommendAdapter {
    const val DIAGNOSTIC = "dex.assist.follow_up_recommend"
    val query = DexAssistQuery.FOLLOW_UP_RECOMMEND_BODY
    private const val THESEUS2_PACKAGE = "com.bilibili.ship.theseus2.ugc.intro.uprecommend."
    private const val THESEUS_PACKAGE = "com.bilibili.ship.theseus.ugc.intro.uprecommend."
    private val FAMILY_KEYS = Family.entries.map(Family::key).toSet()

    fun applicable(loader: ClassLoader): Boolean = Family.entries.any { Lookup.hasClass(loader, it.repository) }
    fun allowedOwnerName(name: String): Boolean = allowedOwner(name, THESEUS2_PACKAGE, THESEUS_PACKAGE)
    fun validCache(cached: Map<String, String>): Boolean = cached.all { (k, v) -> k in FAMILY_KEYS && allowedOwnerName(v) }
    fun toJson(cached: Map<String, String>): JSONObject = stringMapToJson(cached, sorted = true)
    fun fromJson(o: JSONObject): Map<String, String>? = stringMapFromJson(o, { it in FAMILY_KEYS }, ::allowedOwnerName)

    private fun verifyBody(loader: ClassLoader, family: Family, name: String): String? {
        val repo = Lookup.classOrNull(loader, family.repository) ?: return null
        val body = Lookup.classOrNull(loader, name) ?: return null
        return body.name.takeIf { FollowUpRecommendFeatureInstaller.requestBodyEntry(loader, body, repo) != null }
    }

    fun direct(loader: ClassLoader, family: Family): String? = verifyBody(loader, family, family.requestBody)
    fun resolve(loader: ClassLoader, family: Family, cachedName: String?): String? =
        cachedName?.takeIf(::allowedOwnerName)?.let { verifyBody(loader, family, it) }

    fun missingFamilies(loader: ClassLoader, cached: Map<String, String>): List<Family> = Family.entries.filter { f ->
        Lookup.hasClass(loader, f.repository) && direct(loader, f) == null && resolve(loader, f, cached[f.key]) == null
    }

    fun resolveAll(loader: ClassLoader, cached: Map<String, String>): Map<String, String> = buildMap {
        for (f in Family.entries) {
            if (!Lookup.hasClass(loader, f.repository)) continue
            (direct(loader, f) ?: resolve(loader, f, cached[f.key]))?.let { put(f.key, it) }
        }
    }

    fun needsQuery(loader: ClassLoader, cached: Map<String, String>, enabled: Boolean, attempted: Boolean): Boolean =
        enabled && !attempted && missingFamilies(loader, cached).isNotEmpty()

    fun locate(loader: ClassLoader, session: DexAssistSession?, enabled: Boolean, cached: Map<String, String>, planned: Boolean): Map<String, String> {
        if (!enabled) return cached
        val missing = missingFamilies(loader, cached)
        val candidates = if (planned && missing.isNotEmpty()) session.boundedOwners(query).orEmpty() else emptyList()
        return buildMap {
            for (f in Family.entries) {
                val repo = Lookup.classOrNull(loader, f.repository) ?: continue
                if (direct(loader, f) != null) { resolve(loader, f, cached[f.key])?.let { put(f.key, it) }; continue }
                resolve(loader, f, cached[f.key])?.let { put(f.key, it); continue }
                if (!planned || candidates.isEmpty()) continue
                candidates.filter { allowedOwnerName(it.name) && FollowUpRecommendFeatureInstaller.requestBodyEntry(loader, it, repo) != null }
                    .singleOrNull()?.let { put(f.key, it.name) }
            }
        }
    }
}

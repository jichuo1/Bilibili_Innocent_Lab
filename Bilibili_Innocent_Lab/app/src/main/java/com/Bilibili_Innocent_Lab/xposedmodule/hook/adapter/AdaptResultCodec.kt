// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter

import com.Bilibili_Innocent_Lab.xposedmodule.hook.VersionAdapter.AdaptDiagnostic
import com.Bilibili_Innocent_Lab.xposedmodule.hook.VersionAdapter.AdaptResult
import com.Bilibili_Innocent_Lab.xposedmodule.hook.VersionAdapter.AdaptState
import com.Bilibili_Innocent_Lab.xposedmodule.hook.VersionAdapterContract
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.AdaptJsonCodec.putObjs
import org.json.JSONObject

/**
 * [AdaptResult] JSON 编解码器：
 * 29 个同步家族由 [SyncFamilyRegistry] 驱动，30 个独立 DEX 字段由 [DexFeatureRegistry] 驱动，
 * 严格维持 68 个 JSON 缓存键与 `SCHEMA_VERSION = 62`，且不触发 `VersionAdapter.<clinit>`。
 */
internal object AdaptResultCodec {

    internal fun toJson(result: AdaptResult): JSONObject = JSONObject().apply {
        check(result.startupExcluded.isEmpty() && result.diagnostics.none { it.state == AdaptState.NOT_REQUESTED }) {
            "Partial startup adaptation cannot be persisted"
        }
        put("sv", VersionAdapterContract.SCHEMA_VERSION)
        put("v", result.biliVersionCode)
        put("ts", result.ts)
        SyncFamilyRegistry.encodeAll(result, this)
        DexFeatureRegistry.encodeAll(result, this)
        result.coverage?.let { put("cov", it.toJson()) }
        if (result.domainRuleVersions.isNotEmpty()) {
            put("drv", JSONObject().apply { result.domainRuleVersions.toSortedMap().forEach { (k, v) -> put(k, v) } })
        }
        put("fp", result.hostFingerprint)
        put("protocol_fp", result.protocolFingerprint)
        put("dex_fp", result.dexSourceFingerprint)
        putObjs("diag", result.diagnostics, AdaptDiagnostic::toJson)
    }

    internal fun fromJson(o: JSONObject): AdaptResult? {
        if (o.optInt("sv", 0) != VersionAdapterContract.SCHEMA_VERSION) return null
        val diagArr = o.optJSONArray("diag") ?: return null
        val diagnostics = (0 until diagArr.length()).map { AdaptDiagnostic.fromJson(diagArr.getJSONObject(it)) ?: return null }
        val domainRuleVersions = decodeDomainRuleVersions(o) ?: return null
        val draft = AdaptResultDraft(
            biliVersionCode = o.getInt("v"), ts = o.optLong("ts", 0L),
            hostFingerprint = o.optString("fp"), protocolFingerprint = o.optString("protocol_fp"),
            diagnostics = diagnostics, dexSourceFingerprint = o.getString("dex_fp"),
            coverage = o.optJSONObject("cov")?.let(AdaptCoverage::fromJson), domainRuleVersions = domainRuleVersions
        )
        SyncFamilyRegistry.decodeAll(o, draft)
        if (!DexFeatureRegistry.decodeAll(o, draft)) return null
        return draft.build().takeIf(AdaptResultValidator::isStructurallyValid)
    }

    private fun decodeDomainRuleVersions(o: JSONObject): Map<String, Int>? {
        if (!o.has("drv")) return emptyMap()
        val drvObj = if (o.isNull("drv")) return null else o.optJSONObject("drv") ?: return null
        val parsed = linkedMapOf<String, Int>()
        val keys = drvObj.keys()
        while (keys.hasNext()) {
            val k = keys.next()
            if (k !in VersionAdapterContract.DOMAIN_RULE_VERSIONS) continue
            val v = when (val raw = drvObj.get(k)) {
                is Int -> raw
                is Long -> if (raw in 0L..Int.MAX_VALUE.toLong()) raw.toInt() else return null
                else -> return null
            }
            if (v < 0) return null
            parsed[k] = v
        }
        return parsed
    }
}

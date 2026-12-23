// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter

import com.Bilibili_Innocent_Lab.xposedmodule.hook.VersionAdapter.HookPoint
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.AdaptJsonCodec.putHook
import org.json.JSONObject

/** 仅保存宿主成员描述；语义角色齐全仍不等于当前条目、准入及播放起点已确认。 */
data class StoryQualityPoints(
    val preferenceClassName: String, val manualMethod: HookPoint, val serviceFieldName: String,
    val ownerOnCreate: HookPoint, val ownerRelease: HookPoint, val ownerOnDestroy: HookPoint,
    val integerDefaultMethod: HookPoint? = null, val policyMethod: HookPoint? = null,
    val resourceSelectionMethod: HookPoint? = null, val matchPreferenceMethod: HookPoint? = null
) {
    val semanticComplete: Boolean get() = isStructurallyValid() &&
        policyMethod != null && resourceSelectionMethod != null && matchPreferenceMethod != null &&
        policyMethod.className == resourceSelectionMethod.className

    fun toJson() = JSONObject().apply {
        put("preference", preferenceClassName); putHook("manual", manualMethod)
        put("service_field", serviceFieldName); putHook("create", ownerOnCreate)
        putHook("release", ownerRelease); putHook("destroy", ownerOnDestroy)
        putHook("integer_default", integerDefaultMethod); putHook("policy", policyMethod)
        putHook("resource", resourceSelectionMethod); putHook("match", matchPreferenceMethod)
    }

    fun isStructurallyValid(): Boolean {
        fun id(v: String) = v.length in 1..256 && v.all { it.isLetterOrDigit() || it == '_' || it == '$' }
        val flat = policyMethod?.className?.takeIf(StoryQualityLocator::flattenedQualityOwner)
        if (flat != null && (resourceSelectionMethod?.className != flat || matchPreferenceMethod == null)) return false
        fun q(p: HookPoint?) = p == null || ((p.className.startsWith(StoryQualityLocator.QUALITY_PACKAGE + ".") || p.className == flat) &&
            id(p.methodName) && p.paramClassNames != null && p.viewField == null)
        fun owner(p: HookPoint, m: String, ps: List<String>) =
            p.className == StoryQualityLocator.OWNER && p.methodName == m && p.paramClassNames == ps && p.viewField == null
        return (preferenceClassName.startsWith(StoryQualityLocator.PREFERENCE_PACKAGE + ".") || StoryQualityLocator.flattenedQualityOwner(preferenceClassName)) &&
            preferenceClassName.length <= 512 && id(serviceFieldName) &&
            manualMethod.className == StoryQualityLocator.SERVICE && id(manualMethod.methodName) && manualMethod.viewField == null &&
            manualMethod.paramClassNames == listOf(preferenceClassName, StoryQualityLocator.CONTINUATION) &&
            owner(ownerOnCreate, "onCreate", listOf(StoryQualityLocator.LIFECYCLE_OWNER)) &&
            owner(ownerRelease, "release", emptyList()) && owner(ownerOnDestroy, "onDestroy", listOf(StoryQualityLocator.LIFECYCLE_OWNER)) &&
            q(integerDefaultMethod) && integerDefaultMethod?.paramClassNames?.isEmpty() != false &&
            q(policyMethod) && policyMethod?.paramClassNames?.isEmpty() != false &&
            q(resourceSelectionMethod) && resourceSelectionMethod?.paramClassNames?.let { it == listOf(StoryQualityLocator.MEDIA_RESOURCE) } != false &&
            q(matchPreferenceMethod) && matchPreferenceMethod?.let {
                it.className == StoryQualityLocator.SERVICE && it.paramClassNames?.singleOrNull() in setOf(StoryQualityLocator.CONTINUATION, StoryQualityLocator.CONTINUATION_IMPL)
            } != false &&
            (integerDefaultMethod == null || policyMethod == null || integerDefaultMethod.className == policyMethod.className) &&
            (policyMethod == null || resourceSelectionMethod == null || policyMethod.className == resourceSelectionMethod.className)
    }

    companion object {
        fun fromJson(value: JSONObject): StoryQualityPoints? = runCatching {
            fun pt(k: String) = HookPoint.fromJson(value.getJSONObject(k)).also {
                require(it.viewField == null && it.paramClassNames != null && it.paramClassNames.size <= 2 &&
                    it.className.length in 1..512 && it.methodName.length in 1..256 && it.paramClassNames.all { n -> n.length in 1..512 })
            }
            fun opt(k: String) = if (value.has(k)) pt(k) else null
            StoryQualityPoints(value.getString("preference"), pt("manual"), value.getString("service_field"),
                pt("create"), pt("release"), pt("destroy"), opt("integer_default"), opt("policy"), opt("resource"), opt("match"))
                .takeIf(StoryQualityPoints::isStructurallyValid)
        }.getOrNull()
    }
}

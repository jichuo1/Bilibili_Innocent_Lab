// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter

import com.Bilibili_Innocent_Lab.xposedmodule.hook.VersionAdapter.HookPoint
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.DexTargetSupport.boundedMethods
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.DexTargetSupport.isAsciiIdentifierPart
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.DexTargetSupport.resolveHookMethod
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.DexTargetSupport.toHookPoint
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.MemberReflectSupport.INT
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.MemberReflectSupport.cls
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.MemberReflectSupport.isInstanceMethod
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.MemberReflectSupport.namedField
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.MemberReflectSupport.typedField
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.MemberReflectSupport.uniqueDeclaredMethod
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.dex.DexAssistQuery
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.dex.DexAssistResult
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.dex.DexAssistSession
import java.lang.reflect.Field
import java.lang.reflect.Method
import java.lang.reflect.Modifier

/** 稳定 owner 仅反射；混淆的画质计算角色必须有方法体语义证据，不能按字母名猜测。 */
internal object StoryQualityLocator {
    const val QUALITY_PACKAGE = "com.bilibili.video.story.player.quality"
    const val PREFERENCE_PACKAGE = "com.bilibili.player.tangram.basic"
    const val SERVICE = "$QUALITY_PACKAGE.StoryQualityService"
    const val OWNER = "com.bilibili.video.story.player.StoryPlayer"
    const val CONTINUATION = "kotlin.coroutines.Continuation"
    const val CONTINUATION_IMPL = "kotlin.coroutines.jvm.internal.ContinuationImpl"
    const val LIFECYCLE_OWNER = "androidx.lifecycle.LifecycleOwner"
    const val MEDIA_RESOURCE = "com.bilibili.lib.media.resource.MediaResource"
    const val SETTING_COMPANION = "tv.danmaku.biliplayerv2.service.setting.IPlayerSettingService\$Companion"
    const val DEFAULT_HELPER = "com.bilibili.playerbizcommon.utils.PlayerSettingHelper"
    const val WIFI_KEY = "pref_player_mediaSource_quality_wifi_key"
    const val RESOURCE_MARK = "set MediaResource resolvedIndex "
    const val MATCH_MARK = "matchPreferenceQuality switch to auto"
    const val DIAGNOSTIC = "dex.assist.story_quality"
    val queries = setOf(DexAssistQuery.STORY_QUALITY_DEFAULT, DexAssistQuery.STORY_QUALITY_RESOURCE, DexAssistQuery.STORY_QUALITY_MATCH)

    data class HostAccess(
        val points: StoryQualityPoints, val owner: Class<*>, val service: Class<*>,
        val preference: StoryQualityPreferenceAccess, val manual: Method, val serviceField: Field,
        val onCreate: Method, val release: Method, val onDestroy: Method, val settingIntReader: Method,
        val integerDefault: Method?, val policy: Method?, val resourceSelection: Method?, val matchPreference: Method?
    )

    fun applicable(loader: ClassLoader): Boolean = loader.cls(SERVICE) != null

    fun direct(loader: ClassLoader): StoryQualityPoints? = runCatching {
        val service = loader.cls(SERVICE) ?: return null
        val owner = loader.cls(OWNER) ?: return null
        val manual = service.uniqueDeclaredMethod { m ->
            m.isInstanceMethod() && Modifier.isPublic(m.modifiers) && m.returnType == Any::class.java &&
                m.parameterCount == 2 && preferenceType(m.parameterTypes[0]) && m.parameterTypes[1].name == CONTINUATION
        } ?: return null
        val field = owner.typedField(service) ?: return null
        fun lifecycle(name: String, params: List<String>) = owner.uniqueDeclaredMethod {
            it.isInstanceMethod() && it.name == name && it.returnType == Void.TYPE && it.parameterTypes.map(Class<*>::getName) == params
        }
        StoryQualityPoints(
            manual.parameterTypes[0].name, manual.toHookPoint(), field.name,
            (lifecycle("onCreate", listOf(LIFECYCLE_OWNER)) ?: return null).toHookPoint(),
            (lifecycle("release", emptyList()) ?: return null).toHookPoint(),
            (lifecycle("onDestroy", listOf(LIFECYCLE_OWNER)) ?: return null).toHookPoint()
        )
    }.getOrNull()

    fun planned(loader: ClassLoader, cached: StoryQualityPoints?, enabled: Boolean, attempted: Boolean): Set<DexAssistQuery> {
        if (!enabled || attempted || !applicable(loader)) return emptySet()
        val pts = merge(direct(loader), validated(loader, cached)) ?: return queries
        return buildSet {
            if (pts.policyMethod == null) add(DexAssistQuery.STORY_QUALITY_DEFAULT)
            if (pts.resourceSelectionMethod == null) add(DexAssistQuery.STORY_QUALITY_RESOURCE)
            if (pts.matchPreferenceMethod == null) add(DexAssistQuery.STORY_QUALITY_MATCH)
        }
    }

    fun locate(loader: ClassLoader, session: DexAssistSession?, cached: StoryQualityPoints?, planned: Set<DexAssistQuery>): StoryQualityPoints? {
        var pts = merge(direct(loader), validated(loader, cached)) ?: return null
        fun methods(q: DexAssistQuery) = if (q in planned) session.boundedMethods(q).orEmpty() else emptyList()
        if (DexAssistQuery.STORY_QUALITY_DEFAULT in planned) {
            val defs = methods(DexAssistQuery.STORY_QUALITY_DEFAULT)
            val integer = defs.filter(::integerAbi).distinct().singleOrNull()
            val policy = defs.filter { policyAbi(it, pts.preferenceClassName) }.distinct().singleOrNull()
            val res = defs.filter(::resourceAbi).distinct().singleOrNull()
            if (integer == null || policy == null || integer.declaringClass == policy.declaringClass) pts = pts.copy(
                integerDefaultMethod = integer?.toHookPoint(), policyMethod = policy?.toHookPoint(),
                resourceSelectionMethod = res?.takeIf { policy?.declaringClass == it.declaringClass }?.toHookPoint()
            )
        }
        if (DexAssistQuery.STORY_QUALITY_RESOURCE in planned) {
            methods(DexAssistQuery.STORY_QUALITY_RESOURCE).filter(::resourceAbi).distinct().singleOrNull()?.let { res ->
                if (pts.policyMethod == null || pts.policyMethod.className == res.declaringClass.name) pts = pts.copy(resourceSelectionMethod = res.toHookPoint())
            }
        }
        if (DexAssistQuery.STORY_QUALITY_MATCH in planned) {
            val res = session?.result(DexAssistQuery.STORY_QUALITY_MATCH) as? DexAssistResult.Candidates
            val cands = methods(DexAssistQuery.STORY_QUALITY_MATCH)
            cands.filter(::matchAbi).filter { res?.relatedClasses?.get(it)?.singleOrNull()?.name == pts.policyMethod?.className }.distinct().singleOrNull()
                ?.let { pts = pts.copy(matchPreferenceMethod = it.toHookPoint()) }
            if (!pts.semanticComplete && res != null) pts = locateFlattened(pts, cands, res.relatedClasses) ?: pts
        }
        return pts.takeIf(StoryQualityPoints::isStructurallyValid)
    }

    private fun locateFlattened(pts: StoryQualityPoints, cands: List<Method>, related: Map<Method, List<Class<*>>>): StoryQualityPoints? {
        val match = cands.filter(::matchAbi).distinct().singleOrNull() ?: return null
        val owner = related[match]?.singleOrNull()?.takeIf { flattenedQualityOwner(it.name) } ?: return null
        val members = cands.filter { it.declaringClass === owner }.distinct()
        val policy = members.singleOrNull { policyAbi(it, pts.preferenceClassName) } ?: return null
        val res = members.singleOrNull(::resourceAbi) ?: return null
        return pts.copy(integerDefaultMethod = pts.integerDefaultMethod?.takeIf { it.className == owner.name },
            policyMethod = policy.toHookPoint(), resourceSelectionMethod = res.toHookPoint(), matchPreferenceMethod = match.toHookPoint())
    }

    fun merge(live: StoryQualityPoints?, cached: StoryQualityPoints?): StoryQualityPoints? {
        live ?: return cached
        if (cached == null || live.preferenceClassName != cached.preferenceClassName ||
            live.manualMethod != cached.manualMethod || live.serviceFieldName != cached.serviceFieldName) return live
        val liveOwner = live.policyMethod?.className ?: live.integerDefaultMethod?.className ?: live.resourceSelectionMethod?.className
        val cachedOwner = cached.policyMethod?.className ?: cached.integerDefaultMethod?.className ?: cached.resourceSelectionMethod?.className
        if (liveOwner != null && cachedOwner != null && liveOwner != cachedOwner) return live
        val policy = live.policyMethod ?: cached.policyMethod
        val res = live.resourceSelectionMethod ?: cached.resourceSelectionMethod
        return live.copy(
            integerDefaultMethod = live.integerDefaultMethod ?: cached.integerDefaultMethod, policyMethod = policy,
            resourceSelectionMethod = if (policy == null || res?.className == policy.className) res else null,
            matchPreferenceMethod = live.matchPreferenceMethod ?: cached.matchPreferenceMethod
        )
    }

    fun validated(loader: ClassLoader, points: StoryQualityPoints?): StoryQualityPoints? {
        if (points == null || !points.isStructurallyValid()) return null
        val d = direct(loader) ?: return null
        if (d.preferenceClassName != points.preferenceClassName || d.manualMethod != points.manualMethod ||
            d.serviceFieldName != points.serviceFieldName || d.ownerOnCreate != points.ownerOnCreate ||
            d.ownerRelease != points.ownerRelease || d.ownerOnDestroy != points.ownerOnDestroy) return null
        return d.copy(
            integerDefaultMethod = resolvePoint(loader, points.integerDefaultMethod, ::integerAbi)?.toHookPoint(),
            policyMethod = resolvePoint(loader, points.policyMethod) { policyAbi(it, d.preferenceClassName) }?.toHookPoint(),
            resourceSelectionMethod = resolvePoint(loader, points.resourceSelectionMethod, ::resourceAbi)?.toHookPoint(),
            matchPreferenceMethod = resolvePoint(loader, points.matchPreferenceMethod, ::matchAbi)?.toHookPoint()
        ).takeIf(StoryQualityPoints::isStructurallyValid)
    }

    fun resolve(loader: ClassLoader, points: StoryQualityPoints?): HostAccess? = runCatching {
        val valid = validated(loader, points) ?: return null
        val owner = loader.cls(OWNER) ?: return null
        val service = loader.cls(SERVICE) ?: return null
        val pref = StoryQualityPreferenceAccess.resolve(loader, loader.cls(valid.preferenceClassName) ?: return null) ?: return null
        val field = owner.namedField(valid.serviceFieldName, service) ?: return null
        val intReader = loader.cls(SETTING_COMPANION)?.uniqueDeclaredMethod {
            it.isInstanceMethod() && it.name == "getInt" && it.returnType == INT && it.parameterTypes.contentEquals(arrayOf(String::class.java, INT))
        } ?: return null
        HostAccess(
            valid, owner, service, pref,
            resolvePoint(loader, valid.manualMethod) { it.isInstanceMethod() } ?: return null, field,
            resolvePoint(loader, valid.ownerOnCreate) { it.isInstanceMethod() } ?: return null,
            resolvePoint(loader, valid.ownerRelease) { it.isInstanceMethod() } ?: return null,
            resolvePoint(loader, valid.ownerOnDestroy) { it.isInstanceMethod() } ?: return null, intReader,
            resolvePoint(loader, valid.integerDefaultMethod, ::integerAbi),
            resolvePoint(loader, valid.policyMethod) { policyAbi(it, valid.preferenceClassName) },
            resolvePoint(loader, valid.resourceSelectionMethod, ::resourceAbi),
            resolvePoint(loader, valid.matchPreferenceMethod, ::matchAbi)
        )
    }.getOrNull()

    private fun resolvePoint(loader: ClassLoader, point: HookPoint?, abi: (Method) -> Boolean): Method? =
        if (point?.paramClassNames == null) null else resolveHookMethod(loader, point, verify = abi)

    internal fun flattenedQualityOwner(name: String): Boolean =
        name.length in 1..128 && (name[0] in 'a'..'z' || name[0] in 'A'..'Z') && name.all(::isAsciiIdentifierPart)
    private fun staticQuality(m: Method, allowFlattened: Boolean = false) =
        Modifier.isStatic(m.modifiers) && !Modifier.isAbstract(m.modifiers) && !m.isBridge &&
            (m.declaringClass.name.startsWith("$QUALITY_PACKAGE.") || (allowFlattened && flattenedQualityOwner(m.declaringClass.name)))
    internal fun integerAbi(method: Method) = staticQuality(method, true) && method.parameterCount == 0 && method.returnType == INT
    private fun preferenceType(t: Class<*>) = !t.isPrimitive && !t.isArray && Modifier.isAbstract(t.modifiers) &&
        (t.name.startsWith("$PREFERENCE_PACKAGE.") || flattenedQualityOwner(t.name))
    internal fun policyAbi(method: Method, preference: String) = staticQuality(method, true) && method.parameterCount == 0 &&
        method.returnType.name == preference && preferenceType(method.returnType)
    internal fun resourceAbi(method: Method) = staticQuality(method, true) && method.returnType == Void.TYPE &&
        method.parameterTypes.map(Class<*>::getName) == listOf(MEDIA_RESOURCE)
    internal fun matchAbi(method: Method) = method.isInstanceMethod() && method.declaringClass.name == SERVICE &&
        method.returnType == Any::class.java && method.parameterTypes.singleOrNull()?.name in setOf(CONTINUATION, CONTINUATION_IMPL)
}

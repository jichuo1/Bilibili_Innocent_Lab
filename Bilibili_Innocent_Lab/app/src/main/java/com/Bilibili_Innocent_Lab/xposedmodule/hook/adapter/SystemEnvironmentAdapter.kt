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
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.DexTargetSupport.isConclusive
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.DexTargetSupport.isValidAsciiClassName
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.DexTargetSupport.isValidAsciiMethodName
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.DexTargetSupport.resolveHookMethod
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.DexTargetSupport.toHookPoint
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.dex.DexAssistCandidateSelector
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.dex.DexAssistQuery
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.dex.DexAssistResult
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.dex.DexAssistSession
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.ref.classOf
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.ref.isStatic
import org.json.JSONObject
import java.lang.reflect.Method
import java.lang.reflect.Modifier

/** 只在后台适配验真的本地检测结果边界，不保留宿主返回值或业务实例。 */
data class SystemEnvironmentPoints(val environment: HookPoint? = null, val hook: HookPoint? = null) {
    val isEmpty: Boolean get() = environment == null && hook == null

    fun toJson() = JSONObject().apply {
        environment?.let { put("environment", it.toJson()) }
        hook?.let { put("hook", it.toJson()) }
    }

    internal fun isStructurallyValid(): Boolean = !isEmpty &&
        (environment == null || validPoint(environment, listOf(SystemEnvironmentAdapter.ENV_PARAM_SET))) &&
        (hook == null || validPoint(hook, emptyList()))

    companion object {
        internal fun fromJson(json: JSONObject): SystemEnvironmentPoints? = runCatching {
            fun read(key: String, expected: List<String>): HookPoint? {
                if (!json.has(key)) return null
                val raw = json.getJSONObject(key)
                require(raw.has("params") && raw.getJSONArray("params").length() == expected.size)
                return HookPoint.fromJson(raw).also { require(validPoint(it, expected)) }
            }
            SystemEnvironmentPoints(read("environment", listOf(SystemEnvironmentAdapter.ENV_PARAM_SET)), read("hook", emptyList()))
                .takeUnless { it.isEmpty }
        }.getOrNull()

        private fun validPoint(point: HookPoint, expectedParams: List<String>): Boolean = point.viewField == null &&
            isValidAsciiClassName(point.className) && isValidAsciiMethodName(point.methodName) && point.paramClassNames == expectedParams
    }
}

/** 安装期只做有界反射验真；语义 DEX 查询由 VersionAdapter 后台共享 Session 调度。 */
internal object SystemEnvironmentAdapter {
    const val ENV_PARAM_SET = "java.util.Set"
    val ENV_STRINGS = listOf("biliid.hook", "axposed", "is_root", "root", "maps")
    val HOOK_STRINGS = listOf("xposed", "substrate", "frida", "riru", "RIRU_API_VERSION")
    const val MAX_CANDIDATES = DexTargetSupport.MAX_CANDIDATES

    enum class Family(val key: String, val query: DexAssistQuery, val diagnostic: String) {
        ENVIRONMENT("environment", DexAssistQuery.SYSTEM_ENV_ROOT_RESULT, "dex.assist.system_environment_root"),
        HOOK("hook", DexAssistQuery.SYSTEM_ENV_HOOK_RESULT, "dex.assist.system_environment_hook")
    }

    fun verifiedEnvironment(method: Method): Boolean = safeStaticMap(method) && method.parameterTypes.contentEquals(arrayOf(classOf<Set<*>>()))
    fun verifiedHook(method: Method): Boolean = safeStaticMap(method) && method.parameterCount == 0
    fun resolveEnvironment(loader: ClassLoader, point: HookPoint?): Method? =
        resolveHookMethod(loader, point, expectedParams = listOf(ENV_PARAM_SET), verify = ::verifiedEnvironment)
    fun resolveHook(loader: ClassLoader, point: HookPoint?): Method? =
        resolveHookMethod(loader, point, expectedParams = emptyList(), verify = ::verifiedHook)
    fun resolve(loader: ClassLoader, family: Family, points: SystemEnvironmentPoints?): Method? = when (family) {
        Family.ENVIRONMENT -> resolveEnvironment(loader, points?.environment)
        Family.HOOK -> resolveHook(loader, points?.hook)
    }

    fun conclusive(result: DexAssistResult?): Boolean = isConclusive(result)
    fun missing(loader: ClassLoader, cached: SystemEnvironmentPoints? = null): Set<Family> =
        Family.entries.filterTo(linkedSetOf()) { resolve(loader, it, cached) == null }
    fun planned(loader: ClassLoader, cached: SystemEnvironmentPoints?, attemptedMissing: Set<Family>, enabled: Boolean): Set<Family> =
        if (!enabled) emptySet() else missing(loader, cached) - attemptedMissing

    fun locate(
        loader: ClassLoader, session: DexAssistSession?, enabled: Boolean,
        cached: SystemEnvironmentPoints? = null, planned: Set<Family> = Family.entries.toSet()
    ): SystemEnvironmentPoints? {
        if (!enabled) return cached
        fun assisted(family: Family): HookPoint? {
            if (family !in planned) return null
            val verified = session.boundedMethods(family.query, MAX_CANDIDATES)?.mapNotNull { c ->
                val p = c.toHookPoint()
                if (family == Family.ENVIRONMENT) resolveEnvironment(loader, p) else resolveHook(loader, p)
            } ?: return null
            return DexAssistCandidateSelector.selectUniqueLeaf(verified)?.toHookPoint()
        }
        val env = resolveEnvironment(loader, cached?.environment)?.toHookPoint() ?: assisted(Family.ENVIRONMENT)
        val hook = resolveHook(loader, cached?.hook)?.toHookPoint() ?: assisted(Family.HOOK)
        return SystemEnvironmentPoints(env, hook).takeUnless { it.isEmpty }
    }

    fun merge(live: SystemEnvironmentPoints?, cached: SystemEnvironmentPoints?): SystemEnvironmentPoints? =
        if (live == null) cached else SystemEnvironmentPoints(live.environment ?: cached?.environment, live.hook ?: cached?.hook).takeUnless { it.isEmpty }

    fun point(method: Method): HookPoint = method.toHookPoint()

    private fun safeStaticMap(method: Method): Boolean = method.isStatic && !Modifier.isAbstract(method.modifiers) &&
        !method.isBridge && !method.declaringClass.isInterface && method.returnType == classOf<Map<*, *>>()
}

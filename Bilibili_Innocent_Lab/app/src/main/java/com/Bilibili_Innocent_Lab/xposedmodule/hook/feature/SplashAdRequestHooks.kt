// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature

import com.Bilibili_Innocent_Lab.xposedmodule.runtime.KavaMemberLookup as Lookup
import io.github.jichuo1.meguviz.hook.api.ParameterAccess
import java.lang.reflect.Modifier

/** 实时开屏广告 show 请求。预加载 list 请求另有调度配置，由既有列表净化处理。 */
internal object SplashAdRequestHooks {
    private const val LEGACY = "tv.danmaku.bili.ui.splash.ad"
    private const val NATIVE = "tv.danmaku.bili.splash.ad"

    fun install(environment: HookEnvironment): Int {
        val loader = environment.classLoader ?: return 0
        var installed = 0
        if (installShow(environment, loader, "native", "$NATIVE.services.SplashServiceHelperKt",
                "$NATIVE.model.SplashShowResponse")) installed++
        if (installShow(environment, loader, "legacy", "$LEGACY.service.SplashServiceHelperKt",
                "$LEGACY.model.SplashShowData")) installed++
        return installed
    }

    private fun installShow(environment: HookEnvironment, loader: ClassLoader, route: String,
                            helperName: String, responseName: String): Boolean = runCatching {
        val helper = Lookup.classOrNull(loader, helperName) ?: return@runCatching false
        val response = Lookup.classOrNull(loader, responseName) ?: return@runCatching false
        installShow(environment, route, helper, response)
    }.onFailure {
        environment.logError("splash_request_${route}_error", "[BIL] 开屏实时广告请求边界安装失败（$route）")
    }.getOrDefault(false)

    internal fun installShow(environment: HookEnvironment, route: String, helper: Class<*>, response: Class<*>): Boolean {
        val request = Lookup.declaredMethods(helper, makeAccessible = true) {
            Modifier.isStatic(it.modifiers) && Modifier.isPublic(it.modifiers) && !it.isSynthetic &&
                it.returnType == response && it.parameterTypes.singleOrNull() == String::class.java
        }.singleOrNull() ?: return false
        val getter = Lookup.methodOrNull(response, "getStrategyList") ?: return false
        if (Modifier.isStatic(getter.modifiers) || !List::class.java.isAssignableFrom(getter.returnType)) return false
        val strategy = Lookup.fieldOrNull(response, "strategyList")?.takeIf {
            !Modifier.isStatic(it.modifiers) && List::class.java.isAssignableFrom(it.type)
        } ?: return false
        val emptyResponse = Lookup.constructorOrNull(response)?.takeIf { Modifier.isPublic(it.modifiers) } ?: return false
        environment.registrar.exact("splash.request.show.$route", helper, request.name, *request.parameterTypes) {
            before(ParameterAccess.NO_ARGS) {
                // 直接核对底层字段。列表净化层可能已接管 getStrategyList 的返回值。
                val empty = runCatching {
                    val candidate = emptyResponse.newInstance()
                    val strategies = strategy.get(candidate) as? List<*>
                    candidate.takeIf { strategies.isNullOrEmpty() }
                }.getOrNull() ?: return@before
                result = empty
                environment.reportRuntimeEvidence(SplashAdFeatureInstaller.ID, FeatureRuntimeStage.OBSERVED)
                environment.reportRuntimeEvidence(SplashAdFeatureInstaller.ID, FeatureRuntimeStage.APPLIED)
            }
        }
        return true
    }
}

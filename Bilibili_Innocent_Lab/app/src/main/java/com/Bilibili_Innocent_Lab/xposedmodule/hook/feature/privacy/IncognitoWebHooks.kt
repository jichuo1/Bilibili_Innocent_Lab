// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.privacy

import android.webkit.ServiceWorkerController
import android.webkit.WebSettings
import android.webkit.WebView
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.FeatureRuntimeStage
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.HookEnvironment
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.reportRuntimeEvidence
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.KavaMemberLookup as Lookup
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.ref.classOf
import java.util.concurrent.ConcurrentHashMap

/** Chromium bypasses the host OkHttp boundary and can reuse the real profile's cookies.
 * Until it has an independently verified ephemeral profile adapter, embedded pages stay offline. */
internal class IncognitoWebHooks {
    /** WebView anchors are platform classes present on every supported API; prepare never fails. */
    fun prepare(env: HookEnvironment): (() -> Int) = { install(env) }

    fun install(env: HookEnvironment): Int {
        val cachedSetters = ConcurrentHashMap<Class<*>, List<Pair<java.lang.reflect.Method, Any>>>()
        val hookedMembers = ConcurrentHashMap.newKeySet<java.lang.reflect.Method>()
        fun settings(target: Any) {
            val type = target.javaClass
            val resolved = cachedSetters[type] ?: run {
                val setters = listOf("setBlockNetworkLoads" to true, "setCacheMode" to WebSettings.LOAD_NO_CACHE)
                val members = setters.map { (name, value) ->
                    val parameter = if (value is Boolean) classOf<Boolean>() else classOf<Int>()
                    requireNotNull(Lookup.inheritedMethodOrNull(type, name, parameter)) to value
                }
                members.forEach { (member, value) ->
                    if (hookedMembers.add(member)) {
                        try {
                            env.registrar.exact("incognito.web.settings.${type.name}.${member.name}",
                                member.declaringClass, member.name, member.parameterTypes[0]) {
                                before { args[0] = value }
                            }
                        } catch (failure: Exception) {
                            hookedMembers.remove(member)
                            throw failure
                        }
                    }
                }
                cachedSetters.putIfAbsent(type, members) ?: members
            }
            // Reapply per entry too: a host attempt to re-enable network cannot open a gap.
            resolved.forEach { (member, value) ->
                member.invoke(target, value)
            }
        }
        fun isolate(view: WebView): Boolean = runCatching {
            settings(view.settings)
            runCatching { ServiceWorkerController.getInstance().serviceWorkerWebSettings }.getOrNull()?.let(::settings)
            env.reportRuntimeEvidence("incognito_privacy", FeatureRuntimeStage.APPLIED)
        }.onFailure { env.reportRuntimeEvidence("incognito_privacy", FeatureRuntimeStage.ERROR) }.isSuccess

        val web = classOf<WebView>()
        var count = 0
        Lookup.declaredConstructors(web).forEachIndexed { index, constructor ->
            env.registrar.constructor("incognito.web.constructor.$index", constructor) {
                after { if (!hasThrowable) (instance as? WebView)?.let(::isolate) }
            }
            count++
        }
        Lookup.declaredMethods(web) { it.name in setOf("loadUrl", "postUrl", "loadData",
            "loadDataWithBaseURL", "evaluateJavascript", "reload", "goBack", "goForward", "goBackOrForward") }.forEach { method ->
            env.registrar.exact("incognito.web.entry.${method.name}.${method.parameterCount}",
                web, method.name, *method.parameterTypes) {
                before {
                    val view = instance as? WebView
                    if (view == null || !isolate(view)) result = null
                }
            }
            count++
        }
        return count
    }
}

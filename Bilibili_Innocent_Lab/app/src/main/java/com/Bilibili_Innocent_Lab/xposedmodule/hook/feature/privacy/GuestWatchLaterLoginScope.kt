// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.privacy

import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.HookEnvironment
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.KavaMemberLookup as Lookup
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.ref.isStatic
import java.lang.reflect.Method
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Let a guest add to watch later on 8.97 and later builds through the host's own flow.
 *
 * Every add there (`MainCommonService.addToWatchLater` for an Activity or a Fragment, and `batchAddToWatchLater`) wraps the
 * host's add action in `LoginScopeKt.loginRequire(...)`, which runs it only when logged in and otherwise routes to the login
 * page (matrix q64, 26 builds; 9.0.0 & 9.22.0 decompiled). On 8.97–9.18 the `Function0` lives in
 * `tv.danmaku.bili.ui.watchlater.widget`; on 9.19–9.22 R8 flattens the lambda into the root package while passing the
 * watch-later `RouteRequest` singleton from `tv.danmaku.bili.ui.watchlater.widget.a` and capturing `WatchLaterToastTheme`.
 * For a guest this runs that action directly, exactly what the helper does for a logged-in user. The action then posts
 * `/x/v2/history/toview/add` through `BiliCall`, which [GuestNativeListHttpHooks] answers from the local library, and the
 * host shows its own "added" popup. Other callers of the helper (report, appeal, manual login) keep the login gate.
 *
 * Install this only where the list short circuit is installed, so a guest add never reaches the network.
 */
internal class GuestWatchLaterLoginScope(private val isGuest: () -> Boolean) {
    fun install(env: HookEnvironment) {
        val loader = requireNotNull(env.classLoader)
        val scope = requireNotNull(PrivacyStructuralResolver.type(loader, SCOPE_CLASS)) { SCOPE_CLASS }
        val function0 = requireNotNull(PrivacyStructuralResolver.type(loader, FUNCTION0)) { FUNCTION0 }
        val gate = requireNotNull(locateGate(scope, function0)) { "LoginScopeKt.loginRequire" }
        val invoke = requireNotNull(Lookup.methodOrNull(function0, "invoke")) { "Function0.invoke" }
        val routeRequestClass = PrivacyStructuralResolver.type(loader, ROUTE_REQUEST_CLASS)
        val routeRequestIndex = routeRequestClass?.let { gate.parameterTypes.indexOf(it) }?.takeIf { it >= 0 }
        val watchLaterRouteRequests = resolveWatchLaterRouteRequests(loader, routeRequestClass)
        val toastThemeClass = PrivacyStructuralResolver.type(loader, TOAST_THEME_CLASS)
        val flattenedActionCache = ConcurrentHashMap<Class<*>, Boolean>()
        val applied = AtomicBoolean(false)
        env.registrar.exact("guest.watch_later.login_scope", scope, gate.name, *gate.parameterTypes) {
            before {
                if (!runCatching { isGuest() }.getOrDefault(false)) return@before
                val action = argOrNull(gate.parameterCount - 1) ?: return@before
                val routeRequest = routeRequestIndex?.let(::argOrNull)
                val matched = isWatchLaterAction(action.javaClass) ||
                    (routeRequest != null && watchLaterRouteRequests.any { it === routeRequest }) ||
                    isFlattenedWatchLaterAction(action.javaClass, toastThemeClass, flattenedActionCache)
                if (!matched) return@before
                // The helper returns no observer when it runs the action at once; nothing waits for a sign-in.
                result = null
                invoke.invoke(action)
                if (applied.compareAndSet(false, true)) env.reportStatus("guest_watch_later_login_scope_applied", "seen")
            }
        }
    }

    internal companion object {
        const val SCOPE_CLASS = "com.bilibili.app.comm.list.common.router.LoginScopeKt"
        private const val FUNCTION0 = "kotlin.jvm.functions.Function0"
        private const val ACTION_PACKAGE = "tv.danmaku.bili.ui.watchlater.widget."
        internal const val ROUTE_REQUEST_CLASS = "com.bilibili.lib.blrouter.RouteRequest"
        internal const val TOAST_THEME_CLASS = "com.bilibili.moduleservice.main.WatchLaterToastTheme"
        private const val MAX_ACTION_CACHE = 64

        /** The single static `loginRequire(..., Function0)` with the action last; the `$default` bridge delegates to it. */
        fun locateGate(scope: Class<*>, function0: Class<*>): Method? = PrivacyStructuralResolver.uniqueMethod(scope) { m ->
            m.isStatic && m.name == "loginRequire" && m.parameterTypes.lastOrNull() == function0
        }

        /** An action class declared directly in the watch-later widget package (not a nested or unrelated class). */
        fun isWatchLaterAction(type: Class<*>): Boolean = type.name.startsWith(ACTION_PACKAGE) &&
            type.name.indexOf('.', ACTION_PACKAGE.length) < 0 && '$' !in type.name

        /** Static `RouteRequest` singletons held in `tv.danmaku.bili.ui.watchlater.widget.{a..z}` (e.g. `a.a` on 9.19–9.22). */
        internal fun resolveWatchLaterRouteRequests(loader: ClassLoader, routeRequestClass: Class<*>?): List<Any> {
            routeRequestClass ?: return emptyList()
            val found = ArrayList<Any>(2)
            for (suffix in 'a'..'z') {
                val owner = PrivacyStructuralResolver.type(loader, "$ACTION_PACKAGE$suffix") ?: continue
                Lookup.declaredFields(owner, makeAccessible = true) { field ->
                    field.isStatic && field.type == routeRequestClass
                }.forEach { field ->
                    runCatching { field.get(null) }.getOrNull()?.let(found::add)
                }
            }
            return found
        }

        /**
         * Root-flattened watch-later `Function0` on 9.19–9.22+ (`ih23`, etc.) captures `WatchLaterToastTheme`
         * in an instance field; unrelated callers (report, appeal, login) do not.
         */
        internal fun isFlattenedWatchLaterAction(
            type: Class<*>,
            toastThemeClass: Class<*>?,
            cache: ConcurrentHashMap<Class<*>, Boolean>? = null
        ): Boolean {
            if (toastThemeClass == null || '.' in type.name) return false
            cache?.get(type)?.let { return it }
            val matched = runCatching {
                Lookup.declaredFields(type) { field ->
                    !field.isStatic && field.type == toastThemeClass
                }.isNotEmpty()
            }.getOrDefault(false)
            if (cache != null && cache.size < MAX_ACTION_CACHE) {
                cache.putIfAbsent(type, matched)
            }
            return matched
        }
    }
}

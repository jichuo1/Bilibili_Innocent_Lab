// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.privacy

import com.Bilibili_Innocent_Lab.xposedmodule.hook.HookPointRegistry
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.HookEnvironment
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.PlayerPortTestRegistrar
import com.Bilibili_Innocent_Lab.xposedmodule.testsupport.TestRenamingClassLoader
import com.bilibili.app.comm.list.common.router.LoginScopeKt
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

class GuestWatchLaterLoginScopeTest {
    private val statuses = linkedMapOf<String, String>()
    private val registrar = PlayerPortTestRegistrar()

    private fun environment() = javaClass.classLoader!!.let { loader ->
        HookEnvironment("tv.danmaku.bili", loader, HookPointRegistry(loader), registrar,
            { _, _ -> }, { _, _ -> }, { key, value -> statuses[key] = value })
    }

    private fun login(action: () -> Any?): Any? {
        val args = arrayOf<Any?>(false, null, null, 0L, action)
        return registrar.invoke("guest.watch_later.login_scope", null, args) {
            LoginScopeKt.loginRequire(false, null, null, 0L, action)
        }
    }

    fun reset() {
        LoginScopeKt.loggedIn = false
        LoginScopeKt.loginRoutes = 0
        statuses.clear()
    }

    fun guestRunsTheHostsOwnWatchLaterActionInsteadOfTheLoginPage() {
        var guest = true
        GuestWatchLaterLoginScope { guest }.install(environment())
        val action = tv.danmaku.bili.ui.watchlater.widget.b()

        assertNull(login(action))                // the helper's "ran at once" answer: no sign-in observer
        assertEquals(1, action.runs)
        assertEquals(0, LoginScopeKt.loginRoutes)
        assertEquals("seen", statuses["guest_watch_later_login_scope_applied"])

        // A logged-in user goes through the host helper untouched.
        guest = false
        LoginScopeKt.loggedIn = true
        login(action)
        assertEquals(2, action.runs)
        assertEquals(0, LoginScopeKt.loginRoutes)
    }

    fun otherActionsKeepTheLoginGateForGuests() {
        GuestWatchLaterLoginScope { true }.install(environment())
        var ran = false
        val report: () -> Any? = { ran = true }  // a report/appeal action declared outside the watch-later widget package
        assertNotNull(login(report))
        assertFalse(ran)
        assertEquals(1, LoginScopeKt.loginRoutes)
        assertNull(statuses["guest_watch_later_login_scope_applied"])
    }

    fun onlyClassesDeclaredDirectlyInTheWidgetPackageAreWatchLaterActions() {
        assertTrue(GuestWatchLaterLoginScope.isWatchLaterAction(tv.danmaku.bili.ui.watchlater.widget.b::class.java))
        assertFalse(GuestWatchLaterLoginScope.isWatchLaterAction(Runnable::class.java))
        assertFalse(GuestWatchLaterLoginScope.isWatchLaterAction(Nested.Inner::class.java))
    }

    fun gateIsTheStaticHelperNotItsDefaultBridge() {
        val gate = GuestWatchLaterLoginScope.locateGate(LoginScopeKt::class.java, kotlin.jvm.functions.Function0::class.java)
        assertEquals("loginRequire", gate?.name)
        assertEquals(5, gate?.parameterCount)
        assertNull(GuestWatchLaterLoginScope.locateGate(Nested::class.java, kotlin.jvm.functions.Function0::class.java))
    }

    class Nested { class Inner }

    class TemplateRouteRequest
    class TemplateToastTheme
    object TemplateRouteHolder {
        @JvmField val a: TemplateRouteRequest = TemplateRouteRequest()
    }
    object TemplateFlattenedLoginScope {
        @JvmField var loginRoutes: Int = 0
        @JvmStatic
        @Suppress("UNUSED_PARAMETER")
        fun loginRequire(
            wait: Boolean,
            lifecycle: Any?,
            route: TemplateRouteRequest?,
            id: Long,
            action: kotlin.jvm.functions.Function0<*>
        ): Any? {
            loginRoutes++
            return Any()
        }
    }
    class TemplateFlattenedAction(@JvmField val theme: TemplateToastTheme) : kotlin.jvm.functions.Function0<Unit> {
        @JvmField var runs: Int = 0
        override fun invoke() { runs++ }
    }
    class TemplateUnrelatedFlattenedAction : kotlin.jvm.functions.Function0<Unit> {
        @JvmField var runs: Int = 0
        override fun invoke() { runs++ }
    }

    interface SemanticMenuCallback {
        fun onGroupClick()
        fun onUnfollowClick()
        fun onSpecialClick(current: Boolean)
    }
    interface ObfuscatedMenuCallback {
        fun a()
        fun b()
        fun c(current: Boolean)
    }
    interface MalformedMenuCallback {
        fun x()
        fun y()
        fun z(current: Boolean)
    }

    fun flattened919To922WatchLaterActionMatchesRouteOrToastThemeAndFollowMenuResolvesSafely() {
        val routeName = GuestWatchLaterLoginScope.ROUTE_REQUEST_CLASS
        val themeName = GuestWatchLaterLoginScope.TOAST_THEME_CLASS
        val flatLoader = TestRenamingClassLoader(
            parent = javaClass.classLoader!!,
            templates = mapOf(
                routeName to TemplateRouteRequest::class.java,
                themeName to TemplateToastTheme::class.java,
                "tv.danmaku.bili.ui.watchlater.widget.a" to TemplateRouteHolder::class.java,
                GuestWatchLaterLoginScope.SCOPE_CLASS to TemplateFlattenedLoginScope::class.java,
                "ih23" to TemplateFlattenedAction::class.java,
                "zz99" to TemplateUnrelatedFlattenedAction::class.java
            ),
            replacements = mapOf(
                TemplateRouteRequest::class.java.name.replace('.', '/') to routeName.replace('.', '/'),
                TemplateToastTheme::class.java.name.replace('.', '/') to themeName.replace('.', '/')
            )
        )
        val flatRegistrar = PlayerPortTestRegistrar()
        val flatStatuses = linkedMapOf<String, String>()
        val flatEnv = HookEnvironment(
            "tv.danmaku.bili", flatLoader, HookPointRegistry(flatLoader), flatRegistrar,
            { _, _ -> }, { _, _ -> }, { k, v -> flatStatuses[k] = v }
        )
        GuestWatchLaterLoginScope { true }.install(flatEnv)

        val scopeCls = flatLoader.loadClass(GuestWatchLaterLoginScope.SCOPE_CLASS)
        val routeCls = flatLoader.loadClass(routeName)
        val themeCls = flatLoader.loadClass(themeName)
        val watchLaterRoute = flatLoader.loadClass("tv.danmaku.bili.ui.watchlater.widget.a").getDeclaredField("a").get(null)
        val otherRoute = routeCls.getDeclaredConstructor().newInstance()
        val loginMethod = scopeCls.declaredMethods.single {
            it.name == "loginRequire" && java.lang.reflect.Modifier.isStatic(it.modifiers)
        }

        // 1. Root-flattened action with WatchLaterToastTheme runs even without route singleton.
        val flatWatchLater = flatLoader.loadClass("ih23")
            .getDeclaredConstructor(themeCls).newInstance(themeCls.getDeclaredConstructor().newInstance())
        assertNull(flatRegistrar.invoke("guest.watch_later.login_scope", null,
            arrayOf<Any?>(false, null, otherRoute, 0L, flatWatchLater)) { args ->
            loginMethod.invoke(null, *args)
        })
        assertEquals(1, flatWatchLater.javaClass.getDeclaredField("runs").getInt(flatWatchLater))
        assertEquals(0, scopeCls.getDeclaredField("loginRoutes").getInt(null))

        // 2. Root-flattened action without theme still matches when passed the watch-later RouteRequest singleton.
        val batchAction = flatLoader.loadClass("zz99").getDeclaredConstructor().newInstance()
        assertNull(flatRegistrar.invoke("guest.watch_later.login_scope", null,
            arrayOf<Any?>(false, null, watchLaterRoute, 0L, batchAction)) { args ->
            loginMethod.invoke(null, *args)
        })
        assertEquals(1, batchAction.javaClass.getDeclaredField("runs").getInt(batchAction))
        assertEquals(0, scopeCls.getDeclaredField("loginRoutes").getInt(null))

        // 3. Unrelated root-flattened action with an unrelated route stays behind the login gate.
        val unrelated = flatLoader.loadClass("zz99").getDeclaredConstructor().newInstance()
        assertNotNull(flatRegistrar.invoke("guest.watch_later.login_scope", null,
            arrayOf<Any?>(false, null, otherRoute, 0L, unrelated)) { args ->
            loginMethod.invoke(null, *args)
        })
        assertEquals(0, unrelated.javaClass.getDeclaredField("runs").getInt(unrelated))
        assertEquals(1, scopeCls.getDeclaredField("loginRoutes").getInt(null))
        assertEquals("seen", flatStatuses["guest_watch_later_login_scope_applied"])

        // 4. GuestNativeFollowGroupMenu callback resolution accepts semantic names & audited a/b/c, rejects unknown shapes.
        assertEquals(
            Triple("onGroupClick", "onUnfollowClick", "onSpecialClick"),
            GuestNativeFollowGroupMenu.resolveMenuCallbacks(SemanticMenuCallback::class.java.declaredMethods.toList())
        )
        assertEquals(
            Triple("a", "b", "c"),
            GuestNativeFollowGroupMenu.resolveMenuCallbacks(ObfuscatedMenuCallback::class.java.declaredMethods.toList())
        )
        assertNull(
            GuestNativeFollowGroupMenu.resolveMenuCallbacks(MalformedMenuCallback::class.java.declaredMethods.toList())
        )
    }

    @org.junit.Test
    fun verifyAllCases() {
        fun runIsolated(block: (GuestWatchLaterLoginScopeTest) -> Unit) {
            val s = GuestWatchLaterLoginScopeTest()
            s.reset()
            block(s)
        }
        runIsolated { s -> s.guestRunsTheHostsOwnWatchLaterActionInsteadOfTheLoginPage() }
        runIsolated { s -> s.otherActionsKeepTheLoginGateForGuests() }
        runIsolated { s -> s.onlyClassesDeclaredDirectlyInTheWidgetPackageAreWatchLaterActions() }
        runIsolated { s -> s.gateIsTheStaticHelperNotItsDefaultBridge() }
        runIsolated { s -> s.flattened919To922WatchLaterActionMatchesRouteOrToastThemeAndFollowMenuResolvesSafely() }
    }
}

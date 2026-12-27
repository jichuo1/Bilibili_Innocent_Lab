// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.hostperf

import com.Bilibili_Innocent_Lab.xposedmodule.hook.HookPointRegistry
import com.Bilibili_Innocent_Lab.xposedmodule.hook.VersionAdapter
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.HostPerfOptimizationPoints
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.FeatureInstallCoordinator
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.FeatureInstallResult
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.FeatureRuntimeStage
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.HookEnvironment
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.HookRegistrar
import com.Bilibili_Innocent_Lab.xposedmodule.hook.modern.HookExceptionPolicy
import com.Bilibili_Innocent_Lab.xposedmodule.hook.modern.ModernMemberHookCreator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.reflect.Constructor
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

class HostLazyProcessPolicyTest {

    @Test
    fun `prewarm web service blocks SmallAppService NeulService and explicit MallPreloadService actions only`() {
        assertTrue(
            HostLazyProcessPolicy.shouldSkipPrewarmWebService(
                HostLazyProcessPolicy.TARGET_PACKAGE,
                HostLazyProcessPolicy.SMALL_APP_SERVICE,
                null
            )
        )
        assertTrue(
            HostLazyProcessPolicy.shouldSkipPrewarmWebService(
                null,
                HostLazyProcessPolicy.NEUL_SERVICE,
                "any"
            )
        )
        assertTrue(
            HostLazyProcessPolicy.shouldSkipPrewarmWebService(
                HostLazyProcessPolicy.TARGET_PACKAGE,
                HostLazyProcessPolicy.MALL_PRELOAD_SERVICE,
                HostLazyProcessPolicy.ACTION_PRELOAD_BY_URL
            )
        )
        assertTrue(
            HostLazyProcessPolicy.shouldSkipPrewarmWebService(
                HostLazyProcessPolicy.TARGET_PACKAGE,
                HostLazyProcessPolicy.MALL_PRELOAD_SERVICE,
                HostLazyProcessPolicy.ACTION_PRELOAD_BY_URLS
            )
        )
        // P1 fix: null action must never be blindly blocked on MallPreloadService.
        assertFalse(
            HostLazyProcessPolicy.shouldSkipPrewarmWebService(
                HostLazyProcessPolicy.TARGET_PACKAGE,
                HostLazyProcessPolicy.MALL_PRELOAD_SERVICE,
                null
            )
        )
        assertFalse(
            HostLazyProcessPolicy.shouldSkipPrewarmWebService(
                HostLazyProcessPolicy.TARGET_PACKAGE,
                HostLazyProcessPolicy.MALL_PRELOAD_SERVICE,
                "action_open_real_page"
            )
        )
        // Must never touch another package's service.
        assertFalse(
            HostLazyProcessPolicy.shouldSkipPrewarmWebService(
                "com.other.app",
                HostLazyProcessPolicy.SMALL_APP_SERVICE,
                null
            )
        )
        assertFalse(
            HostLazyProcessPolicy.isPrewarmWebServiceCandidate(
                "com.other.app",
                HostLazyProcessPolicy.SMALL_APP_SERVICE
            )
        )
        assertTrue(
            HostLazyProcessPolicy.isPrewarmWebServiceCandidate(
                HostLazyProcessPolicy.TARGET_PACKAGE,
                HostLazyProcessPolicy.MALL_PRELOAD_SERVICE
            )
        )
    }

    @Test
    fun `kdownloader selection fails open when two-param feature flag is unavailable`() {
        val primary = Any()
        val fallback = Any()
        assertSame(primary, HostLazyProcessPolicy.chooseKDownloader(false, primary, fallback, null))
        assertNull(HostLazyProcessPolicy.chooseKDownloader(false, null, fallback, true))
        assertNull(HostLazyProcessPolicy.chooseKDownloader(true, primary, fallback, null))
        assertSame(primary, HostLazyProcessPolicy.chooseKDownloader(true, primary, fallback, true))
        assertSame(fallback, HostLazyProcessPolicy.chooseKDownloader(true, primary, fallback, false))
        assertSame(primary, HostLazyProcessPolicy.chooseKDownloader(true, primary, null, false))
    }

    @Test
    fun `widget bypass actions include system and explicit add pin prepare guide actions`() {
        assertTrue(HostLazyProcessPolicy.isWidgetBypassAction("android.appwidget.action.APPWIDGET_UPDATE"))
        assertTrue(HostLazyProcessPolicy.isWidgetBypassAction("tv.danmaku.bili.action.appwidget.AUTO_ADD_WIDGET"))
        assertTrue(HostLazyProcessPolicy.isWidgetBypassAction("tv.danmaku.bili.action.appwidget.PIN_WIDGET"))
        assertTrue(HostLazyProcessPolicy.isWidgetBypassAction("tv.danmaku.bili.action.appwidget.PREPARE_WIDGET"))
        assertTrue(HostLazyProcessPolicy.isWidgetBypassAction("tv.danmaku.bili.action.appwidget.REQUEST_PIN_WIDGET"))
        assertTrue(HostLazyProcessPolicy.isWidgetBypassAction("tv.danmaku.bili.action.appwidget.WIDGET_CLICK_GUIDE"))
        assertTrue(HostLazyProcessPolicy.isWidgetBypassAction("com.bilibili.biligame.WIDGET_ADDED"))

        assertFalse(HostLazyProcessPolicy.isWidgetBypassAction("tv.danmaku.bili.action.appwidget.MANUAL_CLICK"))
        assertFalse(HostLazyProcessPolicy.isWidgetBypassAction("tv.danmaku.bili.action.appwidget.LOGIN_CHANGE"))
        assertFalse(HostLazyProcessPolicy.isWidgetBypassAction("tv.danmaku.bili.action.appwidget.UPDATE_WIDGET"))
    }

    @Test
    fun `widget broadcast decision uses dynamic snapshot and fails open on missing stale or unknown providers`() {
        val knownA = "tv.danmaku.bili.widget.ProviderA"
        val knownB = "tv.danmaku.bili.widget.ProviderB"
        val newUnknown = "tv.danmaku.bili.widget.NewProviderC"
        val emptySnapshot = HostLazyProcessPolicy.WidgetInventorySnapshot(
            knownProviderClasses = setOf(knownA, knownB),
            activeProviderClasses = emptySet(),
            refreshedAtMs = 1_000L,
            authoritative = true
        )
        val activeSnapshot = emptySnapshot.copy(activeProviderClasses = setOf(knownB))
        val nonAuthSnapshot = emptySnapshot.copy(authoritative = false)

        // Non-target package always allowed without triggering refresh.
        assertEquals(
            HostLazyProcessPolicy.WidgetBroadcastDecision.ALLOW,
            HostLazyProcessPolicy.decideWidgetBroadcast(
                "com.other.app", knownA, "tv.danmaku.bili.action.appwidget.MANUAL_CLICK", emptySnapshot, 2_000L
            )
        )
        // Missing snapshot: prefix match refreshes & allows; unrelated broadcast does not spam refresh.
        assertEquals(
            HostLazyProcessPolicy.WidgetBroadcastDecision.ALLOW_AND_REFRESH,
            HostLazyProcessPolicy.decideWidgetBroadcast(
                HostLazyProcessPolicy.TARGET_PACKAGE, null, "tv.danmaku.bili.action.appwidget.LOGIN_CHANGE", null, 2_000L
            )
        )
        assertEquals(
            HostLazyProcessPolicy.WidgetBroadcastDecision.ALLOW,
            HostLazyProcessPolicy.decideWidgetBroadcast(
                HostLazyProcessPolicy.TARGET_PACKAGE, "com.other.Receiver", "android.intent.action.BATTERY_CHANGED", null, 2_000L
            )
        )
        // Bypass action invalidates cache and refreshes.
        assertEquals(
            HostLazyProcessPolicy.WidgetBroadcastDecision.ALLOW_AND_INVALIDATE_REFRESH,
            HostLazyProcessPolicy.decideWidgetBroadcast(
                HostLazyProcessPolicy.TARGET_PACKAGE, knownA, "tv.danmaku.bili.action.appwidget.PIN_WIDGET", emptySnapshot, 2_000L
            )
        )
        // Non-authoritative, expired, unavailable clock (<=0), and clock rollback all fail open.
        assertEquals(
            HostLazyProcessPolicy.WidgetBroadcastDecision.ALLOW_AND_REFRESH,
            HostLazyProcessPolicy.decideWidgetBroadcast(
                HostLazyProcessPolicy.TARGET_PACKAGE, knownA, "tv.danmaku.bili.action.appwidget.MANUAL_CLICK", nonAuthSnapshot, 2_000L
            )
        )
        assertEquals(
            HostLazyProcessPolicy.WidgetBroadcastDecision.ALLOW_AND_REFRESH,
            HostLazyProcessPolicy.decideWidgetBroadcast(
                HostLazyProcessPolicy.TARGET_PACKAGE,
                knownA,
                "tv.danmaku.bili.action.appwidget.MANUAL_CLICK",
                emptySnapshot,
                1_000L + HostLazyProcessPolicy.WIDGET_CACHE_TTL_MS
            )
        )
        assertEquals(
            HostLazyProcessPolicy.WidgetBroadcastDecision.ALLOW_AND_REFRESH,
            HostLazyProcessPolicy.decideWidgetBroadcast(
                HostLazyProcessPolicy.TARGET_PACKAGE, knownA, "tv.danmaku.bili.action.appwidget.MANUAL_CLICK", emptySnapshot, 0L
            )
        )
        assertEquals(
            HostLazyProcessPolicy.WidgetBroadcastDecision.ALLOW_AND_REFRESH,
            HostLazyProcessPolicy.decideWidgetBroadcast(
                HostLazyProcessPolicy.TARGET_PACKAGE, knownA, "tv.danmaku.bili.action.appwidget.MANUAL_CLICK", emptySnapshot, 500L
            )
        )
        // Fresh authoritative empty snapshot skips known provider and wildcard prefix broadcast.
        assertEquals(
            HostLazyProcessPolicy.WidgetBroadcastDecision.SKIP,
            HostLazyProcessPolicy.decideWidgetBroadcast(
                HostLazyProcessPolicy.TARGET_PACKAGE, knownA, "tv.danmaku.bili.action.appwidget.MANUAL_CLICK", emptySnapshot, 2_000L
            )
        )
        assertEquals(
            HostLazyProcessPolicy.WidgetBroadcastDecision.SKIP,
            HostLazyProcessPolicy.decideWidgetBroadcast(
                HostLazyProcessPolicy.TARGET_PACKAGE, null, "tv.danmaku.bili.action.appwidget.LOGIN_CHANGE", emptySnapshot, 2_000L
            )
        )
        // Unknown newly added provider fails open even on empty snapshot.
        assertEquals(
            HostLazyProcessPolicy.WidgetBroadcastDecision.ALLOW,
            HostLazyProcessPolicy.decideWidgetBroadcast(
                HostLazyProcessPolicy.TARGET_PACKAGE, newUnknown, "tv.danmaku.bili.action.appwidget.MANUAL_CLICK", emptySnapshot, 2_000L
            )
        )
        // Active widget allows wildcard broadcast and active provider, while still skipping inactive known provider.
        assertEquals(
            HostLazyProcessPolicy.WidgetBroadcastDecision.ALLOW,
            HostLazyProcessPolicy.decideWidgetBroadcast(
                HostLazyProcessPolicy.TARGET_PACKAGE, null, "tv.danmaku.bili.action.appwidget.LOGIN_CHANGE", activeSnapshot, 2_000L
            )
        )
        assertEquals(
            HostLazyProcessPolicy.WidgetBroadcastDecision.ALLOW,
            HostLazyProcessPolicy.decideWidgetBroadcast(
                HostLazyProcessPolicy.TARGET_PACKAGE, knownB, "tv.danmaku.bili.action.appwidget.MANUAL_CLICK", activeSnapshot, 2_000L
            )
        )
        assertEquals(
            HostLazyProcessPolicy.WidgetBroadcastDecision.SKIP,
            HostLazyProcessPolicy.decideWidgetBroadcast(
                HostLazyProcessPolicy.TARGET_PACKAGE, knownA, "tv.danmaku.bili.action.appwidget.MANUAL_CLICK", activeSnapshot, 2_000L
            )
        )
    }

    @Test
    fun `foreground transition invalidation triggers only on 0 to positive`() {
        assertTrue(HostLazyProcessPolicy.shouldInvalidateWidgetCacheOnForeground(0, 1))
        assertFalse(HostLazyProcessPolicy.shouldInvalidateWidgetCacheOnForeground(1, 2))
        assertFalse(HostLazyProcessPolicy.shouldInvalidateWidgetCacheOnForeground(2, 1))
        assertFalse(HostLazyProcessPolicy.shouldInvalidateWidgetCacheOnForeground(0, 0))
    }

    @Test
    fun `async widget cache discards stale queued and in-flight results after invalidation and fails open on error`() {
        val now = AtomicLong(10_000L)
        val queued = ArrayDeque<Runnable>()
        val fetchCount = AtomicInteger(0)
        val stages = mutableListOf<FeatureRuntimeStage>()
        val errors = mutableListOf<String>()
        val env = testEnv(processName = HostLazyProcessPolicy.TARGET_PACKAGE, loader = javaClass.classLoader, stages = stages, errors = errors)
        lateinit var cache: HostLazyProcessFeatureInstaller.AsyncWidgetInventoryCache
        cache = HostLazyProcessFeatureInstaller.AsyncWidgetInventoryCache(
            clockMs = now::get,
            fetcher = {
                val n = fetchCount.incrementAndGet()
                if (n == 1) {
                    // Simulate invalidation arriving mid-flight before fetch #1 returns.
                    cache.invalidateAndRefreshAsync(env)
                }
                if (n == 2) error("simulated binder denial with secret uri=content://foo")
                HostLazyProcessPolicy.WidgetInventorySnapshot(
                    knownProviderClasses = setOf("p1"),
                    activeProviderClasses = if (n == 1) emptySet() else setOf("p1"),
                    refreshedAtMs = now.get(),
                    authoritative = true
                )
            },
            taskRunner = { runnable -> queued.addLast(runnable) }
        )

        // Initial refresh queued, not executed synchronously.
        cache.requestRefreshAsync(env, force = true)
        assertNull(cache.snapshot)
        assertEquals(1, queued.size)

        // Pre-execution invalidation must skip wasted fetch #0 completely and enqueue a fresh rerun.
        cache.invalidateAndRefreshAsync(env)
        queued.removeFirst().run()
        assertEquals(0, fetchCount.get())
        assertNull(cache.snapshot)
        assertEquals(1, queued.size)

        // Mid-flight invalidation inside fetch #1 must discard stale empty result and enqueue rerun #2.
        queued.removeFirst().run()
        assertEquals(1, fetchCount.get())
        assertTrue(cache.snapshot == null || cache.snapshot?.authoritative == false)
        assertEquals(1, queued.size)

        // Fetch #2 fails: snapshot stays non-authoritative (fail-open) and error message is sanitized.
        queued.removeFirst().run()
        assertEquals(2, fetchCount.get())
        assertTrue(cache.snapshot == null || cache.snapshot?.authoritative == false)
        assertTrue(errors.isNotEmpty())
        assertTrue(errors.all { !it.contains("secret") && !it.contains("content://") })
        assertTrue(errors.any { it.contains("IllegalStateException") })

        // Fetch #3 succeeds with active provider.
        cache.requestRefreshAsync(env, force = true)
        queued.removeFirst().run()
        assertEquals(3, fetchCount.get())
        assertNotNull(cache.snapshot)
        assertTrue(cache.snapshot!!.authoritative)
        assertEquals(setOf("p1"), cache.snapshot!!.activeProviderClasses)
        cache.release()
    }

    @Test
    fun `installer skips when disabled or non-main process and records failures on empty loader`() {
        val stages = mutableListOf<FeatureRuntimeStage>()
        val errors = mutableListOf<String>()

        val disabled = HostLazyProcessFeatureInstaller(enabled = false)
        assertEquals(
            FeatureInstallResult.Skipped("disabled"),
            disabled.install(testEnv(HostLazyProcessPolicy.TARGET_PACKAGE, javaClass.classLoader, stages, errors))
        )

        val nonMain = HostLazyProcessFeatureInstaller(enabled = true)
        assertEquals(
            FeatureInstallResult.Skipped("non-main-process"),
            nonMain.install(testEnv("tv.danmaku.bili:web", javaClass.classLoader, stages, errors))
        )

        // Missing classes in test JVM loader must stay honestly reported as failed/skipped, never silent success.
        val points = HostPerfOptimizationPoints()
        val missingEnv = testEnv(HostLazyProcessPolicy.TARGET_PACKAGE, javaClass.classLoader, stages, errors)
        val installer = HostLazyProcessFeatureInstaller(enabled = true, hostPerfOptProvider = { points })
        val result = installer.install(missingEnv)
        assertTrue(result is FeatureInstallResult.Skipped)
        assertFalse(installer.requiresAdaptationRetry)
        val diag = missingEnv.hookPoints.snapshot()
        assertTrue(diag.any { it.state == HookPointRegistry.State.MISSING_CLASS })
        assertTrue(diag.any { it.id == "${HostLazyProcessFeatureInstaller.ID}.kdownloader_provider" && it.state == HookPointRegistry.State.FAILED })
    }

    @Test
    fun `retryAdaptation marks adaptationFinished before reinstalling`() {
        val stages = mutableListOf<FeatureRuntimeStage>()
        val errors = mutableListOf<String>()
        val env = testEnv(HostLazyProcessPolicy.TARGET_PACKAGE, javaClass.classLoader, stages, errors)
        val installer = HostLazyProcessFeatureInstaller(enabled = true)
        val coordinator = FeatureInstallCoordinator(env)
        // No pending retry initially -> no-op.
        installer.retryAdaptation(coordinator)
        assertFalse(installer.requiresAdaptationRetry)
        installer.markAdaptationFinished()
        assertFalse(installer.requiresAdaptationRetry)
    }

    private fun testEnv(
        processName: String,
        loader: ClassLoader?,
        stages: MutableList<FeatureRuntimeStage>,
        errors: MutableList<String>
    ): HookEnvironment {
        val registrar = object : HookRegistrar {
            override fun first(id: String, className: String, methodName: String, block: ModernMemberHookCreator.() -> Unit) = Unit
            override fun all(id: String, className: String, methodName: String, block: ModernMemberHookCreator.() -> Unit) = Unit
            override fun exact(id: String, owner: Class<*>, methodName: String, vararg parameterTypes: Class<*>, block: ModernMemberHookCreator.() -> Unit) = Unit
            override fun adapted(id: String, point: VersionAdapter.HookPoint, exceptionPolicy: HookExceptionPolicy, block: ModernMemberHookCreator.() -> Unit) = Unit
            override fun constructor(id: String, constructor: Constructor<*>, block: ModernMemberHookCreator.() -> Unit) = Unit
        }
        return HookEnvironment(
            processName = processName,
            classLoader = loader,
            hookPoints = HookPointRegistry(loader),
            registrar = registrar,
            logInfo = { _, _ -> },
            logError = { _, msg -> errors += msg },
            reportStatus = { _, _ -> },
            runtimeEvidence = { _, stage, _ -> stages += stage }
        )
    }
}

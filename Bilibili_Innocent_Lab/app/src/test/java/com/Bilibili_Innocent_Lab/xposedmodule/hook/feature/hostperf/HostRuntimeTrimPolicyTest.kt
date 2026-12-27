// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.hostperf

import com.Bilibili_Innocent_Lab.xposedmodule.hook.HookPointRegistry
import com.Bilibili_Innocent_Lab.xposedmodule.hook.VersionAdapter
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.FeatureInstallCoordinator
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.FeatureInstallResult
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.HookEnvironment
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.HookRegistrar
import com.Bilibili_Innocent_Lab.xposedmodule.hook.modern.HookExceptionPolicy
import com.Bilibili_Innocent_Lab.xposedmodule.hook.modern.ModernMemberHookCreator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.reflect.Constructor

class HostRuntimeTrimPolicyTest {

    private class NoOpRegistrar : HookRegistrar {
        override fun first(id: String, className: String, methodName: String, block: ModernMemberHookCreator.() -> Unit) = Unit
        override fun all(id: String, className: String, methodName: String, block: ModernMemberHookCreator.() -> Unit) = Unit
        override fun exact(
            id: String,
            owner: Class<*>,
            methodName: String,
            vararg parameterTypes: Class<*>,
            block: ModernMemberHookCreator.() -> Unit
        ) = Unit
        override fun adapted(
            id: String,
            point: VersionAdapter.HookPoint,
            exceptionPolicy: HookExceptionPolicy,
            block: ModernMemberHookCreator.() -> Unit
        ) = Unit
        override fun constructor(id: String, constructor: Constructor<*>, block: ModernMemberHookCreator.() -> Unit) = Unit
    }

    @Test
    fun blogPriorityClampRaisesStandardLowLevelsAndPreservesStricterOrCustomCodes() {
        // Standard Android Log VERBOSE(2) / DEBUG(3) / INFO(4) -> WARN(5)
        assertEquals(5, HostRuntimeTrimPolicy.clampBLogPriority(2))
        assertEquals(5, HostRuntimeTrimPolicy.clampBLogPriority(3))
        assertEquals(5, HostRuntimeTrimPolicy.clampBLogPriority(4))

        // Stricter levels preserved untouched.
        assertEquals(5, HostRuntimeTrimPolicy.clampBLogPriority(5))
        assertEquals(6, HostRuntimeTrimPolicy.clampBLogPriority(6))
        assertEquals(7, HostRuntimeTrimPolicy.clampBLogPriority(7))
        assertEquals(Int.MAX_VALUE, HostRuntimeTrimPolicy.clampBLogPriority(Int.MAX_VALUE))

        // Non-standard/custom level encodings pass through untouched to avoid cross-version inversion.
        assertEquals(-1, HostRuntimeTrimPolicy.clampBLogPriority(-1))
        assertEquals(0, HostRuntimeTrimPolicy.clampBLogPriority(0))
        assertEquals(1, HostRuntimeTrimPolicy.clampBLogPriority(1))
        assertEquals(8, HostRuntimeTrimPolicy.clampBLogPriority(8))
    }

    @Test
    fun frescoEvictionRespectsCooldownBurstHeadroomLowDiskModeAndOverflowSafety() {
        val limit = 200L * 1024L * 1024L
        val minLimit = 40L * 1024L * 1024L

        // Target size is 75% of limit, clamped to minLimit..limit.
        assertEquals(150L * 1024L * 1024L, HostRuntimeTrimPolicy.computeFrescoTargetSize(limit, minLimit))
        assertEquals(180L * 1024L * 1024L, HostRuntimeTrimPolicy.computeFrescoTargetSize(limit, 180L * 1024L * 1024L))
        assertEquals(limit, HostRuntimeTrimPolicy.computeFrescoTargetSize(limit, 250L * 1024L * 1024L))
        assertEquals(0L, HostRuntimeTrimPolicy.computeFrescoTargetSize(0L, minLimit))
        // Overflow-safe computation for extreme Long.MAX_VALUE input.
        assertTrue(HostRuntimeTrimPolicy.computeFrescoTargetSize(Long.MAX_VALUE, 0L) > 0L)

        // Low-disk mode detection.
        assertTrue(HostRuntimeTrimPolicy.isLowDiskSpaceMode(cacheLimit = 50L, defaultLimit = 200L))
        assertFalse(HostRuntimeTrimPolicy.isLowDiskSpaceMode(cacheLimit = 200L, defaultLimit = 200L))
        assertFalse(HostRuntimeTrimPolicy.isLowDiskSpaceMode(cacheLimit = 200L, defaultLimit = 0L))

        // First eviction or boundary cacheSize <= cacheLimit never deferred.
        assertFalse(HostRuntimeTrimPolicy.shouldDeferFrescoEviction(limit + 1024L, limit, 0L, 10_000L))
        assertFalse(HostRuntimeTrimPolicy.shouldDeferFrescoEviction(limit, limit, 1_000L, 2_000L))
        assertFalse(HostRuntimeTrimPolicy.shouldDeferFrescoEviction(limit + 1024L, limit, 10_000L, 9_000L))

        // Within 60s cooldown and below +20% headroom -> deferred when not in low-disk mode.
        assertTrue(
            HostRuntimeTrimPolicy.shouldDeferFrescoEviction(
                cacheSize = 220L * 1024L * 1024L,
                cacheLimit = limit,
                lastEvictUptimeMs = 10_000L,
                nowUptimeMs = 40_000L,
                lowDiskSpace = false
            )
        )
        // Low-disk mode unconditionally disables deferral.
        assertFalse(
            HostRuntimeTrimPolicy.shouldDeferFrescoEviction(
                cacheSize = 220L * 1024L * 1024L,
                cacheLimit = limit,
                lastEvictUptimeMs = 10_000L,
                nowUptimeMs = 40_000L,
                lowDiskSpace = true
            )
        )
        // Reaching +20% burst ceiling (240 MB) forces immediate eviction even inside cooldown.
        assertFalse(
            HostRuntimeTrimPolicy.shouldDeferFrescoEviction(
                cacheSize = 240L * 1024L * 1024L,
                cacheLimit = limit,
                lastEvictUptimeMs = 10_000L,
                nowUptimeMs = 40_000L
            )
        )
        // Cooldown expired -> evict normally.
        assertFalse(
            HostRuntimeTrimPolicy.shouldDeferFrescoEviction(
                cacheSize = 205L * 1024L * 1024L,
                cacheLimit = limit,
                lastEvictUptimeMs = 10_000L,
                nowUptimeMs = 70_000L
            )
        )

        // Purge & size-limit sync cooldowns respect low-disk override.
        assertFalse(HostRuntimeTrimPolicy.shouldSkipFrescoPurge(0L, 1_000L))
        assertTrue(HostRuntimeTrimPolicy.shouldSkipFrescoPurge(1_000L, 100_000L, lowDiskSpace = false))
        assertFalse(HostRuntimeTrimPolicy.shouldSkipFrescoPurge(1_000L, 100_000L, lowDiskSpace = true))
        assertFalse(HostRuntimeTrimPolicy.shouldSkipFrescoPurge(1_000L, 301_000L))

        assertFalse(HostRuntimeTrimPolicy.shouldSkipFrescoSizeLimitSync(0L, 1_000L))
        assertTrue(HostRuntimeTrimPolicy.shouldSkipFrescoSizeLimitSync(1_000L, 5_000L, lowDiskSpace = false))
        assertFalse(HostRuntimeTrimPolicy.shouldSkipFrescoSizeLimitSync(1_000L, 5_000L, lowDiskSpace = true))
        assertFalse(HostRuntimeTrimPolicy.shouldSkipFrescoSizeLimitSync(1_000L, 11_000L))
    }

    @Test
    fun neuronSafeTelemetryWhitelistStrictlyExcludesBroadOrBusinessMethods() {
        assertEquals(setOf("trackImage", "trackNet", "reportIjk"), HostRuntimeTrimPolicy.NEURON_SAFE_TELEMETRY_METHODS)
        assertTrue(HostRuntimeTrimPolicy.isSafeNeuronTelemetryMethod("trackImage"))
        assertTrue(HostRuntimeTrimPolicy.isSafeNeuronTelemetryMethod("trackNet"))
        assertTrue(HostRuntimeTrimPolicy.isSafeNeuronTelemetryMethod("reportIjk"))

        // High-risk/broad telemetry & business/risk-control entrypoints must never be intercepted here.
        val forbidden = listOf(
            "track",
            "trackT",
            "trackTInCurrentProcess",
            "reportTracker",
            "reportH5Tracker",
            "reportClick",
            "reportExposure",
            "reportPageView",
            "reportPlayer",
            "report",
            "trackXCrash"
        )
        for (name in forbidden) {
            assertFalse("Method $name must not be in safe telemetry whitelist", HostRuntimeTrimPolicy.isSafeNeuronTelemetryMethod(name))
        }
    }

    @Test
    fun avifDecodeMaxThreadsCapsRegularAndLargeImagesDefensively() {
        assertEquals(-1, HostRuntimeTrimPolicy.resolveAvifDecodeMaxThreads(480, 300, -1))
        assertEquals(0, HostRuntimeTrimPolicy.resolveAvifDecodeMaxThreads(480, 300, 0))
        assertEquals(1, HostRuntimeTrimPolicy.resolveAvifDecodeMaxThreads(480, 300, 1))
        assertEquals(1, HostRuntimeTrimPolicy.resolveAvifDecodeMaxThreads(3840, 2160, 1))

        assertEquals(1, HostRuntimeTrimPolicy.resolveAvifDecodeMaxThreads(64, 64, 8))
        assertEquals(1, HostRuntimeTrimPolicy.resolveAvifDecodeMaxThreads(480, 300, 8))
        assertEquals(1, HostRuntimeTrimPolicy.resolveAvifDecodeMaxThreads(1024, 1024, 8))

        assertEquals(2, HostRuntimeTrimPolicy.resolveAvifDecodeMaxThreads(1025, 1024, 8))
        assertEquals(2, HostRuntimeTrimPolicy.resolveAvifDecodeMaxThreads(1920, 1080, 8))
        assertEquals(2, HostRuntimeTrimPolicy.resolveAvifDecodeMaxThreads(4000, 3000, 2))

        assertEquals(2, HostRuntimeTrimPolicy.resolveAvifDecodeMaxThreads(0, 0, 8))
        assertEquals(2, HostRuntimeTrimPolicy.resolveAvifDecodeMaxThreads(-1, 500, 8))
        val first = HostRuntimeTrimPolicy.resolveAvifDecodeMaxThreads(1920, 1080, 8)
        assertEquals(first, HostRuntimeTrimPolicy.resolveAvifDecodeMaxThreads(1920, 1080, first))
    }

    @Test
    fun installerEnforcesDisabledMainProcessMissingLoaderAndHookPointTracking() {
        val statuses = linkedMapOf<String, String>()
        // Dedicated empty loader (bootstrap parent only) avoids picking up unrelated test-classpath host stubs.
        val emptyHostLoader = object : ClassLoader(null) {}
        val emptyHookPoints = HookPointRegistry(emptyHostLoader)

        fun buildEnv(
            process: String,
            loader: ClassLoader?,
            registry: HookPointRegistry = emptyHookPoints
        ): HookEnvironment = HookEnvironment(
            processName = process,
            classLoader = loader,
            hookPoints = registry,
            registrar = NoOpRegistrar(),
            logInfo = { _, _ -> },
            logError = { _, _ -> },
            reportStatus = { k, v -> statuses[k] = v }
        )

        val disabled = HostRuntimeTrimFeatureInstaller(enabled = false)
        assertEquals(
            FeatureInstallResult.Skipped("disabled"),
            disabled.install(buildEnv(HostPerfHookSupport.TARGET_MAIN_PROCESS, emptyHostLoader))
        )
        assertFalse(disabled.requiresAdaptationRetry)
        assertEquals("disabled", statuses["host_perf_runtime_trim_status"])

        val subProcess = HostRuntimeTrimFeatureInstaller(enabled = true)
        assertEquals(
            FeatureInstallResult.Skipped("non-main-process"),
            subProcess.install(buildEnv("tv.danmaku.bili:web", emptyHostLoader))
        )
        assertFalse(subProcess.requiresAdaptationRetry)

        val missingLoader = HostRuntimeTrimFeatureInstaller(enabled = true)
        assertEquals(
            FeatureInstallResult.Skipped("missing-class-loader"),
            missingLoader.install(buildEnv(HostPerfHookSupport.TARGET_MAIN_PROCESS, null))
        )

        val hostNotApplicable = HostRuntimeTrimFeatureInstaller(enabled = true)
        val env = buildEnv(HostPerfHookSupport.TARGET_MAIN_PROCESS, emptyHostLoader)
        assertEquals(FeatureInstallResult.Skipped("not-applicable-host"), hostNotApplicable.install(env))
        assertFalse(hostNotApplicable.requiresAdaptationRetry)
        // Missing host classes must be recorded via HookPointRegistry instead of swallowed silently.
        assertTrue(emptyHookPoints.snapshot().any { it.id == "host_perf_runtime_trim.blog_log_setting" })
        assertTrue(emptyHookPoints.snapshot().any { it.id == "host_perf_runtime_trim.fresco_disk_cache" })
        assertTrue(emptyHookPoints.snapshot().any { it.id == "host_perf_runtime_trim.neurons" })
        assertTrue(emptyHookPoints.snapshot().any { it.id == "host_perf_runtime_trim.native_avif_decode" })

        // Test classpath contains a partial Neurons fixture without safe telemetry methods -> fails denominator honestly.
        val partialHostRegistry = HookPointRegistry(javaClass.classLoader)
        val partialInstaller = HostRuntimeTrimFeatureInstaller(enabled = true)
        assertEquals(
            FeatureInstallResult.Skipped("registration-failed"),
            partialInstaller.install(
                buildEnv(HostPerfHookSupport.TARGET_MAIN_PROCESS, javaClass.classLoader, partialHostRegistry)
            )
        )

        // retryAdaptation is a safe no-op when no retry is pending.
        val coordinator = FeatureInstallCoordinator(env)
        hostNotApplicable.retryAdaptation(coordinator)
        hostNotApplicable.markAdaptationFinished()
        assertFalse(hostNotApplicable.requiresAdaptationRetry)
    }
}

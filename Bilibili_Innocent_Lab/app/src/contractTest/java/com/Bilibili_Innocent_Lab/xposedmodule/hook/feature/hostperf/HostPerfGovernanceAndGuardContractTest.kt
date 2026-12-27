// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.hostperf

import com.Bilibili_Innocent_Lab.xposedmodule.contract.KotlinSourceScanner
import com.Bilibili_Innocent_Lab.xposedmodule.contract.SourceContract
import com.Bilibili_Innocent_Lab.xposedmodule.contract.after
import com.Bilibili_Innocent_Lab.xposedmodule.contract.before
import com.Bilibili_Innocent_Lab.xposedmodule.diagnostics.DiagnosticCapabilityCatalog
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.AdaptDomain
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.HostPerfOptimizationAdapter
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.FeaturePreferences
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.catalog.CoreFeatureConflictCatalog
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.catalog.FeatureSuspensionMode
import com.Bilibili_Innocent_Lab.xposedmodule.settings.backup.SettingValue
import com.Bilibili_Innocent_Lab.xposedmodule.settings.backup.SettingsCatalog
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 宿主性能优化（`hook/feature/hostperf/`）铁壁治理与防回归契约：
 * - 11 项高危/堆叠拦截永不复活（仅扫代码体，不误伤 KDoc 历史说明）；
 * - 4 域默认关闭、独立于 `HostUiPowerPolicy`、精准门控 `HOST_PERF` DEX 扫描；
 * - 全接 `HostPerfHookSupport`（`isMainProcess`、`HostThreadGuard`、脱敏、`env.hookPoints`）；
 * - 热 Hook 回调零同步 `AppWidgetManager`/`PackageManager` IPC、零裸 `Handler.post`；
 * - 6 家族 `HostPerfOptimizationAdapter` 与 4 项诊断叶/冲突目录/设置目录 1:1 对齐。
 */
class HostPerfGovernanceAndGuardContractTest {

    @Test
    fun removedHighRiskTargetsAndObfuscatedHardcodingStayBanned() {
        val hostPerfFiles = SourceContract.mainSourcesUnder("hook/feature/hostperf")
        assertTrue("hook/feature/hostperf must contain Kotlin sources", hostPerfFiles.isNotEmpty())

        val bannedTokens = listOf(
            "StorageProvider",
            "getDefaultUserAgent",
            "VideoDownloadClientV2",
            "PreGameDownloadManagerTri",
            "GameDownloadManagerTri",
            "AD_APK_DOWNLOAD_HELPER",
            "GAME_DOWNLOAD_CLIENT",
            "parkedCookies",
            "deliverVsyncCookie",
            "shouldParkVsync",
            "VsyncWaiter",
            "EventFilterInterceptor",
            "FpsMonitor",
            "BLConfig",
            "GDynamicConfig",
            "OverrideFF",
            "OverrideConfig",
            "DDContainer",
            "HostOffscreenComposeGuard",
            "HostRuntimeOptimizationPolicy",
            "HostUiPowerPolicy",
            "trackTInCurrentProcess",
            "facade.utils.a",
            "AnimatedDrawable2\$1"
        )
        val bannedRegexes = listOf(
            "single-letter obfuscated class literal" to Regex("\"[a-z0-9_]+(?:\\.[a-z0-9_]+)+\\.a\""),
            "coroutine anonymous lambda class" to Regex("""\$(?:init|launch)\$1(?:\$1)?\b"""),
            "global Uri.getQueryParameter hook" to Regex("""Uri\.getQueryParameter""")
        )

        for ((path, raw) in hostPerfFiles) {
            val code = KotlinSourceScanner.code(raw)
            for (token in bannedTokens) {
                assertFalse("$path must not revive banned HostPerf symbol '$token'", code.contains(token))
            }
            for ((label, regex) in bannedRegexes) {
                assertFalse("$path must not contain $label", regex.containsMatchIn(code))
            }
        }

        val entry = KotlinSourceScanner.code(SourceContract.read("hook/HookEntry.kt"))
        for (removed in listOf(
            "HostIdleRenderOptimizationFeatureInstaller",
            "HostLazyProcessOptimizationFeatureInstaller",
            "HostRuntimeOptimizationFeatureInstaller"
        )) {
            assertFalse("HookEntry must not reference removed installer $removed", entry.contains(removed))
        }
    }

    @Test
    fun installersHonorMainProcessGuardThreadGuardHookPointsAndNoSyncIpc() {
        val support = KotlinSourceScanner.code(SourceContract.read("hook/feature/hostperf/HostPerfHookSupport.kt"))
        assertTrue(support.contains("env.processName == TARGET_MAIN_PROCESS"))
        assertTrue(support.contains("HostThreadGuard.run("))
        assertTrue(support.contains("HostThreadGuard.runnable("))
        assertTrue(support.contains("HostThreadGuard.report("))
        assertTrue(support.contains("env.hookPoints.resolveClass("))
        assertTrue(support.contains("env.hookPoints.resolveField("))
        assertTrue(support.contains("ParameterAccess.READ_ARGS_VIEW"))

        val installers = listOf(
            "hook/feature/hostperf/HostIdleRenderFeatureInstaller.kt",
            "hook/feature/hostperf/HostLazyProcessFeatureInstaller.kt",
            "hook/feature/hostperf/HostRuntimeTrimFeatureInstaller.kt",
            "hook/feature/hostperf/chronos/HostChronosPerfFeatureInstaller.kt"
        )
        for (path in installers) {
            val code = KotlinSourceScanner.code(SourceContract.read(path))
            assertTrue("$path must enforce main-process guard", code.contains("HostPerfHookSupport.isMainProcess("))
            assertTrue("$path must route hook/log/tracking through HostPerfHookSupport", code.contains("HostPerfHookSupport."))
            assertFalse(
                "$path must not silently swallow missing classes via classOrNull ?: return false",
                Regex("""classOrNull\([^)]*\)\s*\?:\s*return\s+false""").containsMatchIn(code)
            )
            assertFalse(
                "$path must not call raw Handler.post without HostThreadGuard",
                Regex("""\b\w*[Hh]andler\.post\(""").containsMatchIn(code)
            )
        }

        val lazyProcess = KotlinSourceScanner.code(SourceContract.read("hook/feature/hostperf/HostLazyProcessFeatureInstaller.kt"))
        val widgetQueryFn = lazyProcess.after("private fun queryWidgetInventory(")
        assertTrue("AppWidgetManager must stay isolated in queryWidgetInventory", widgetQueryFn.contains("AppWidgetManager.getInstance("))
        val sendBroadcastBlock = lazyProcess.after("val decision = HostLazyProcessPolicy.decideWidgetBroadcast(")
            .before("private fun queryWidgetInventory(")
        assertFalse("sendBroadcast hook callback must not call AppWidgetManager", sendBroadcastBlock.contains("AppWidgetManager"))
        assertFalse("sendBroadcast hook callback must not call PackageManager", sendBroadcastBlock.contains("PackageManager"))

        val chronosGuard = KotlinSourceScanner.code(SourceContract.read("hook/feature/hostperf/chronos/HostChronosIdleGuard.kt"))
        assertTrue(
            "HostChronosIdleGuard must wrap Handler.post targets with HostThreadGuard",
            chronosGuard.contains("HostThreadGuard.runnable(") && !chronosGuard.contains("mainHandler.post({")
        )

        val idleRender = KotlinSourceScanner.code(SourceContract.read("hook/feature/hostperf/HostIdleRenderFeatureInstaller.kt"))
        assertFalse(
            "HostIdleRenderFeatureInstaller must not hook AnimatedVectorDrawable (no public repeatCount API)",
            idleRender.contains("AnimatedVectorDrawable")
        )

        val chronosInstaller = KotlinSourceScanner.code(SourceContract.read("hook/feature/hostperf/chronos/HostChronosPerfFeatureInstaller.kt"))
        val chronosBinder = KotlinSourceScanner.code(SourceContract.read("hook/feature/hostperf/chronos/HostChronosSignalBinder.kt"))
        for ((name, code) in listOf(
            "HostChronosPerfFeatureInstaller" to chronosInstaller,
            "HostChronosSignalBinder" to chronosBinder
        )) {
            assertTrue("$name must register Chronos hooks via HostPerfHookSupport.registerExactGuarded", code.contains("HostPerfHookSupport.registerExactGuarded("))
            assertFalse("$name must not bypass HostPerfHookSupport via raw registrar.register", code.contains("registrar.register("))
        }
        assertTrue(
            "HostChronosSignalBinder must check rightMaterial via hasOptionalProtobufOverlay (not bare != null)",
            chronosBinder.contains("hasOptionalProtobufOverlay(guide, hasRightMaterial, getRightMaterial)")
        )
        assertTrue(
            "HostChronosSignalBinder must check contractCard via hasOptionalProtobufOverlay",
            chronosBinder.contains("hasOptionalProtobufOverlay(guide, hasContractCard, getContractCard)")
        )
        assertFalse(
            "HostChronosSignalBinder must not use bare getRightMaterial != null checks (proto3 default instance trap)",
            Regex("""getRightMaterial(?:\?\.invoke\([^)]*\)|\(\))\s*!=\s*null""").containsMatchIn(chronosBinder)
        )
    }

    @Test
    fun governanceDefaultsDiagnosticsConflictsAndSixAdapterFamiliesAlign() {
        val defaults = HostPerfConfig()
        assertFalse(defaults.idleRenderEnabled)
        assertFalse(defaults.chronosEnabled)
        assertFalse(defaults.lazyProcessEnabled)
        assertFalse(defaults.runtimeTrimEnabled)
        assertFalse(defaults.requiresPerfAdapter)
        assertTrue(HostPerfConfig(lazyProcessEnabled = true).requiresPerfAdapter)
        assertTrue(HostPerfConfig(runtimeTrimEnabled = true).requiresPerfAdapter)
        assertFalse(HostPerfConfig(idleRenderEnabled = true, chronosEnabled = true).requiresPerfAdapter)

        assertEquals(6, HostPerfOptimizationAdapter.Family.entries.size)
        assertTrue(AdaptDomain.HOST_PERF in AdaptDomain.entries)

        val expectedDomains = listOf(
            Triple(SettingsCatalog.ID_HOST_PERF_IDLE_RENDER, FeaturePreferences.HOST_PERF_IDLE_RENDER, "host_perf_idle_render") to "host_perf.idle_render",
            Triple(SettingsCatalog.ID_HOST_PERF_CHRONOS, FeaturePreferences.HOST_PERF_CHRONOS, "host_perf_chronos") to "host_perf.chronos",
            Triple(SettingsCatalog.ID_HOST_PERF_LAZY_PROCESS, FeaturePreferences.HOST_PERF_LAZY_PROCESS, "host_perf_lazy_process") to "host_perf.lazy_process",
            Triple(SettingsCatalog.ID_HOST_PERF_RUNTIME_TRIM, FeaturePreferences.HOST_PERF_RUNTIME_TRIM, "host_perf_runtime_trim") to "host_perf.runtime_trim"
        )
        for ((ids, conflictId) in expectedDomains) {
            val (settingId, prefKey, diagId) = ids
            val setting = SettingsCatalog.byId[settingId]
            assertNotNull("Missing SettingsCatalog entry $settingId", setting)
            assertEquals(prefKey, setting!!.storageKey)
            assertEquals(SettingValue.Bool(false), setting.defaultValue)

            val diag = DiagnosticCapabilityCatalog.definitions.singleOrNull { it.id == diagId }
            assertNotNull("Missing DiagnosticCapabilityCatalog entry $diagId", diag)
            assertEquals(diagId, diag!!.parentId)
            assertEquals(58, diag.introducedCatalogVersion)
            assertEquals(setOf(settingId), diag.settingIds)

            val conflict = CoreFeatureConflictCatalog.spec(conflictId)
            assertNotNull("Missing CoreFeatureConflictCatalog entry $conflictId", conflict)
            assertEquals("host_perf", conflict!!.domainKey)
            assertEquals(FeatureSuspensionMode.COLD_ONLY, conflict.mode)
        }

        // 防止 b7310aa5 的默认开启总开关与重复旧键回流（维持 Round 1 4 独立默认关开关架构）。
        val hostPerfSpecs = SettingsCatalog.specs.filter { it.id.startsWith("host_perf.") }
        assertEquals(
            expectedDomains.map { it.first.first }.toSet(),
            hostPerfSpecs.map { it.id }.toSet()
        )
        assertTrue(
            "All host_perf.* settings must default to false",
            hostPerfSpecs.all { it.defaultValue == SettingValue.Bool(false) }
        )
        for (legacyKey in listOf("host_perf_optimization", "host_perf_runtime")) {
            assertEquals("Legacy storage key $legacyKey must not be reintroduced", null, SettingsCatalog.byStorageKey[legacyKey])
        }
        for (legacyDiag in listOf("host_lazy_process_opt", "host_runtime_opt", "host_idle_render_opt")) {
            assertEquals("Legacy diagnostic leaf $legacyDiag must not be reintroduced", null, DiagnosticCapabilityCatalog.byId[legacyDiag])
        }
        val hookEntryCode = KotlinSourceScanner.code(SourceContract.read("hook/HookEntry.kt"))
        assertFalse("HookEntry must not reference legacy master switch HOST_PERF_OPTIMIZATION", hookEntryCode.contains("HOST_PERF_OPTIMIZATION"))
        assertFalse("HookEntry must not reference legacy storage key host_perf_optimization", hookEntryCode.contains("host_perf_optimization"))
    }
}

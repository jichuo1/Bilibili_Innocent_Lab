// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature

import com.Bilibili_Innocent_Lab.xposedmodule.contract.SourceContract
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Issue #48 非手动刷新拦截器的源码契约护栏：
 * - 全链路零 DexKit / 零原始反射 / 零硬编码混淆方法名；
 * - 使用 KavaMemberLookup 统一解析边界，按唯一结构签名匹配；
 * - 正确登记至 HookEntry、SettingsCatalog 与 DiagnosticCapabilityCatalog。
 */
class FeedAutoRefreshGuardContractTest {

    @Test
    fun `feed auto refresh guard stays DexKit-free, structurally resolved, and wired across catalogs`() {
        val installer = SourceContract.read("hook/feature/FeedAutoRefreshGuardFeatureInstaller.kt")
        val policy = SourceContract.read("hook/feature/FeedAutoRefreshGuardPolicy.kt")

        for (forbidden in listOf("DexKit", "DexMeguviz", "DexAssist", "getDeclaredMethod", "Class.forName")) {
            assertFalse("Installer must not use $forbidden", installer.contains(forbidden))
            assertFalse("Policy must not use $forbidden", policy.contains(forbidden))
        }
        assertFalse("Installer must enumerate via KavaMemberLookup, not raw declaredMethods",
            installer.contains("owner.declaredMethods"))
        assertTrue(installer.contains("KavaMemberLookup.declaredMethods"))
        assertTrue(installer.contains("KavaMemberLookup.inheritedMethodOrNull"))
        assertTrue(installer.contains("registrationStarted.compareAndSet(false, true)"))
        assertTrue(installer.contains("FeatureInstallResult.Installed("))
        assertTrue(installer.contains("environment.reportCapability(ID, installResult)"))

        val hook = SourceContract.read("hook/HookEntry.kt")
        assertTrue(hook.contains("FeedAutoRefreshGuardFeatureInstaller("))
        assertTrue(hook.contains("FeaturePreferences.FEED_PREVENT_AUTO_REFRESH"))

        val catalog = SourceContract.read("settings/backup/SettingsCatalog.kt")
        assertTrue(catalog.contains("ID_FEED_PREVENT_AUTO_REFRESH"))
        assertTrue(catalog.contains("ID_SPONSORBLOCK_SEEKBAR_HIGHLIGHT"))

        val diag = SourceContract.read("diagnostics/DiagnosticCapabilityCatalog.kt")
        assertTrue(diag.contains("\"feed_auto_refresh_guard\""))
    }
}

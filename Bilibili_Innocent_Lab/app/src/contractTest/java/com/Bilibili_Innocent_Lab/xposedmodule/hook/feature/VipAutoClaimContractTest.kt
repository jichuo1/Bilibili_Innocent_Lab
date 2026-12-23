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
 * 大会员自动领取（经验 / B 币券）源码契约：
 * - 零 DexKit、零原始反射；仅用 KavaMemberLookup 预解析；
 * - 自定义 access_key 作为签名运行时秘密隔离在目录/备份/诊断之外并受插件安全网关保护；
 * - 仅允许向官方 HTTPS 域名（passport.bilibili.com / api.bilibili.com）发请求且禁重定向、有超时与体量上限；
 * - 后台线程与生命周期回调过 HostThreadGuard，绝不记录令牌/Cookie/正文原文；
 * - 设置页复用既有 access_key 授权确认框，并支持手填密码框与状态同步。
 */
class VipAutoClaimContractTest {

    @Test
    fun `vip auto claim runtime keeps strict security, containment, and host guard boundaries`() {
        val vipFiles = listOf(
            "hook/feature/VipAutoClaimFeatureInstaller.kt",
            "hook/feature/vip/VipAutoClaimPolicy.kt",
            "hook/feature/vip/VipAutoClaimHttpClient.kt",
            "hook/feature/vip/VipHostCredentialReader.kt",
            "hook/feature/vip/VipAutoClaimStateStore.kt",
            "hook/feature/vip/VipAutoClaimCoordinator.kt",
            "hook/feature/vip/VipAutoClaimToastStrings.kt"
        )
        vipFiles.forEach { path ->
            val src = SourceContract.read(path)
            assertFalse("$path must not use DexKit", src.contains("DexKit"))
            assertFalse("$path must not use Class.forName", src.contains("Class.forName"))
            assertFalse("$path must not use getDeclaredMethod", src.contains("getDeclaredMethod"))
            assertFalse("$path must not use getDeclaredField", src.contains("getDeclaredField"))
            assertFalse("$path must not print raw tokens via println", src.contains("println("))
        }

        val http = SourceContract.read("hook/feature/vip/VipAutoClaimHttpClient.kt")
        assertTrue(http.contains("instanceFollowRedirects = false"))
        assertTrue(http.contains("url.protocol.equals(\"https\", ignoreCase = true)"))
        assertTrue(http.contains("ALLOWED_HOSTS = setOf(PASSPORT_HOST, API_HOST)"))
        assertTrue(http.contains("MAX_RESPONSE_BYTES = 64 * 1024"))
        assertTrue(http.contains("PATH_WEB_NAV = \"/x/web-interface/nav\""))
        assertFalse(http.contains("runCatching { conn?.disconnect() }"))

        val coordinator = SourceContract.read("hook/feature/vip/VipAutoClaimCoordinator.kt")
        assertTrue(coordinator.contains("HostThreadGuard.runnable(\"vip_auto_claim.run\")"))
        assertTrue(coordinator.contains("HostThreadGuard.run(\"vip_auto_claim.resume\")"))
        assertTrue(coordinator.contains("HostThreadGuard.runnable(\"vip_auto_claim.toast\")"))
        assertTrue(coordinator.contains("transport.fetchVipStatus("))
        assertTrue(coordinator.contains("private val toastNotifier:"))
        assertTrue(coordinator.contains("isDaemon = true"))

        val policy = SourceContract.read("hook/feature/vip/VipAutoClaimPolicy.kt")
        assertTrue(policy.contains("nonVipCheckedDay"))
        assertTrue(policy.contains("NON_VIP_TODAY"))
        assertTrue(policy.contains("fun parseNavVipStatusResponse("))

        val store = SourceContract.read("hook/feature/vip/VipAutoClaimStateStore.kt")
        assertTrue(store.contains("prefs.edit {"))
        assertFalse(store.contains("prefs.edit().putString"))
        assertTrue(store.contains("\"non_vip_day\""))

        val toastStrings = SourceContract.read("hook/feature/vip/VipAutoClaimToastStrings.kt")
        assertTrue(toastStrings.contains("InjectedUiLocale.resolveEffectiveTag("))

        val reader = SourceContract.read("hook/feature/vip/VipHostCredentialReader.kt")
        assertTrue(reader.contains("if (!authorized) return HostCurrentAccountResult.NotAuthorized"))
        assertTrue(reader.contains("KavaMemberLookup.classOrNull"))
        assertTrue(reader.contains("KavaMemberLookup.methodOrNull"))

        val installer = SourceContract.read("hook/feature/VipAutoClaimFeatureInstaller.kt")
        assertTrue(installer.contains("if (config.incognitoEnabled)"))
        assertTrue(installer.contains("FeatureRuntimeStage.ADAPTED"))
        assertTrue(installer.contains("private val application: Application? = null"))
        assertTrue(installer.contains("coordinator.start(application ?: appContext as? Application)"))

        val hookEntry = SourceContract.read("hook/HookEntry.kt")
        assertTrue(hookEntry.contains("VipAutoClaimFeatureInstaller("))
        assertTrue(hookEntry.contains("application = hostApplicationRef.get()"))
        assertTrue(hookEntry.contains("authorizeAndInstall(args.firstOrNull() as? Context, hostApp)"))
        assertTrue(hookEntry.contains("RemoteHookConfigContract.KEY_VIP_CUSTOM_ACCESS_KEY"))
        assertTrue(hookEntry.contains("FeaturePreferences.VIP_AUTO_CLAIM_EXPERIENCE"))
        assertTrue(hookEntry.contains("FeaturePreferences.VIP_AUTO_CLAIM_BCOIN"))

        val gateway = SourceContract.read("plugin/security/PluginSecurityGateway.kt")
        assertTrue(gateway.contains("\"vip_custom_access_key\""))
        assertTrue(gateway.contains("lower.contains(\"access_key\")"))
    }

    @Test
    fun `vip auto claim UI guides existing access_key authorization and masks custom key input`() {
        val dialogs = SourceContract.read("ui/activity/VipAutoClaimDialogs.kt")
        assertTrue(dialogs.contains("showBiliAccessKeyConfirmDialog("))
        assertTrue(dialogs.contains("PasswordTransformationMethod.getInstance()"))
        assertTrue(dialogs.contains("RemoteHookConfigContract.KEY_VIP_CUSTOM_ACCESS_KEY"))
        assertFalse("custom secret must not read via uiSettings", dialogs.contains("uiSettings"))

        val biliDialogs = SourceContract.read("ui/activity/BiliAccessKeyDialogs.kt")
        assertTrue(biliDialogs.contains("updateVipAutoClaimAccountEntry()"))

        val bindings = SourceContract.read("ui/activity/SettingsModelBindingsPresenter.kt")
        assertTrue(bindings.contains("FeaturePreferences.VIP_AUTO_CLAIM_EXPERIENCE"))
        assertTrue(bindings.contains("FeaturePreferences.VIP_AUTO_CLAIM_BCOIN"))
        assertTrue(bindings.contains("showVipAccessKeyGuideDialog("))
    }
}

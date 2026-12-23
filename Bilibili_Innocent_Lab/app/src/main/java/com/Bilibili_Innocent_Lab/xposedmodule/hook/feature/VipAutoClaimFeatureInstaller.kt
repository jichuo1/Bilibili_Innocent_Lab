// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature

import android.app.Application
import android.content.Context
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.vip.SharedPreferencesVipClaimStateStorage
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.vip.VipAutoClaimConfig
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.vip.VipAutoClaimCoordinator
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.vip.VipAutoClaimHttpClient
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.vip.VipAutoClaimPolicy
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.vip.VipHostCredentialReader
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 大会员自动领取（每日经验 / 每月 B 币券）安装器。
 *
 * - 仅在宿主主进程运行；无痕模式下一律跳过，避免产生账号身份流量；
 * - 优先使用用户手填的自定义 access_key；未填写时复用「获取哔哩哔哩 access_key」通用授权读取当前账号；
 * - 同步安装阶段零磁盘/网络 IO，全部请求延后到受 [HostThreadGuard] 保护的后台守护线程执行。
 */
internal class VipAutoClaimFeatureInstaller(
    private val context: Context?,
    private val config: VipAutoClaimConfig,
    private val application: Application? = null
) : FeatureInstaller {

    override val id: String = ID

    override val capabilityIds: List<String>
        get() = buildList {
            if (config.experienceEnabled) add(CAPABILITY_EXPERIENCE)
            if (config.bcoinEnabled) add(CAPABILITY_BCOIN)
        }

    private val started = AtomicBoolean(false)

    override fun install(environment: HookEnvironment): FeatureInstallResult {
        if (!config.anyEnabled) {
            environment.reportStatus(CHANNEL_STATUS, "disabled")
            return FeatureInstallResult.Skipped("disabled")
        }
        if (environment.processName != TARGET_PACKAGE) {
            return FeatureInstallResult.Skipped("non-main-process")
        }
        if (config.incognitoEnabled) {
            environment.reportStatus(CHANNEL_STATUS, "incognito-disabled")
            return FeatureInstallResult.Skipped("incognito-disabled")
        }
        val source = VipAutoClaimPolicy.resolveCredentialSource(
            customAccessKey = config.customAccessKey,
            accessKeyAuthorized = config.accessKeyAuthorized,
            noLoginEnabled = config.noLoginEnabled,
            incognitoEnabled = config.incognitoEnabled
        )
        if (source == VipAutoClaimPolicy.CredentialSource.UNAVAILABLE) {
            environment.reportStatus(CHANNEL_STATUS, "missing-access-key-authorization")
            return FeatureInstallResult.Skipped("missing-access-key-authorization")
        }
        val loader = environment.classLoader ?: run {
            environment.reportStatus(CHANNEL_STATUS, "missing-class-loader")
            return FeatureInstallResult.Skipped("missing-class-loader")
        }
        val appContext = context?.applicationContext ?: context ?: run {
            environment.reportStatus(CHANNEL_STATUS, "missing-context")
            return FeatureInstallResult.Skipped("missing-context")
        }
        val reader = VipHostCredentialReader.resolve(loader)
        val missingReason = when (source) {
            VipAutoClaimPolicy.CredentialSource.CUSTOM_ACCESS_KEY ->
                if (!reader.canSignSsoQuery) "missing-host-signer" else null

            VipAutoClaimPolicy.CredentialSource.CURRENT_ACCOUNT -> when {
                !reader.canReadCurrentAccount -> "missing-host-account-api"
                !reader.canReadLocalCookies && !reader.canSignSsoQuery -> "missing-host-cookie-and-signer"
                else -> null
            }

            VipAutoClaimPolicy.CredentialSource.UNAVAILABLE -> "missing-access-key-authorization"
        }
        if (missingReason != null) {
            environment.reportStatus(CHANNEL_STATUS, missingReason)
            environment.logError("vip_auto_claim_missing", "[BIL] 大会员自动领取宿主适配缺失 ($missingReason)")
            return FeatureInstallResult.Skipped(missingReason)
        }
        if (!started.compareAndSet(false, true)) {
            return FeatureInstallResult.Skipped("already-registered")
        }

        val coordinator = VipAutoClaimCoordinator(
            context = appContext,
            config = config,
            credentials = reader,
            transport = VipAutoClaimHttpClient(),
            storage = SharedPreferencesVipClaimStateStorage(appContext),
            onStage = { capabilityId, stage ->
                environment.reportRuntimeEvidence(capabilityId, stage)
            },
            onStatus = { key, value ->
                environment.reportStatus(key, value)
            }
        )
        coordinator.start(application ?: appContext as? Application)

        val caps = capabilityIds
        val installResult = FeatureInstallResult.Installed(
            hookCount = caps.size,
            complete = true
        )
        caps.forEach { capId ->
            environment.reportRuntimeEvidence(capId, FeatureRuntimeStage.ADAPTED)
            environment.reportCapability(capId, installResult)
        }
        environment.reportStatus(
            CHANNEL_STATUS,
            if (source == VipAutoClaimPolicy.CredentialSource.CUSTOM_ACCESS_KEY) "installed:custom" else "installed:host"
        )
        environment.logInfo(
            "vip_auto_claim_ok",
            "[BIL] 大会员自动领取已启动 (mode=${source.name.lowercase(Locale.ROOT)}, caps=${caps.size})"
        )
        return installResult
    }

    companion object {
        const val ID = "vip_auto_claim"
        const val CAPABILITY_EXPERIENCE = "vip_auto_claim_experience"
        const val CAPABILITY_BCOIN = "vip_auto_claim_bcoin"
        const val CHANNEL_STATUS = "vip_auto_claim_status"
        const val CREDENTIAL_STATUS = "vip_auto_claim_credential_status"
        const val RUN_STATUS = "vip_auto_claim_run_status"
        private const val TARGET_PACKAGE = "tv.danmaku.bili"
    }
}

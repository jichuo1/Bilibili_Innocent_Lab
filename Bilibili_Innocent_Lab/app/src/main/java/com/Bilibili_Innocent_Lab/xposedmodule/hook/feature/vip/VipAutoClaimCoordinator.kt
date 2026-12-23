// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.vip

import android.app.Activity
import android.app.Application
import android.content.Context
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.FeatureRuntimeStage
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.VipAutoClaimFeatureInstaller
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.HostThreadGuard
import io.github.jichuo1.meguviz.android.extensions.toast
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

internal data class VipAutoClaimConfig(
    val experienceEnabled: Boolean,
    val bcoinEnabled: Boolean,
    val accessKeyAuthorized: Boolean,
    val customAccessKey: String,
    val noLoginEnabled: Boolean = false,
    val incognitoEnabled: Boolean = false
) {
    val anyEnabled: Boolean get() = experienceEnabled || bcoinEnabled
}

/**
 * 大会员自动领取后台协调器：
 * - 单守护线程 + [HostThreadGuard]，绝不在同步 Hook 回调或主线程执行网络/磁盘 IO；
 * - 每次启动延迟检测一次：已领取周期或当日已识别为非大会员直接短路零网络请求；
 * - 有待检任务时先经 `/x/web-interface/nav` 核实大会员身份（`vipStatus == 1 && vipType > 0`），
 *   非大会员记当日状态直接跳过；仅在每日经验尚未看视频（`state == 2`）等确需补检场景下才允许前台冷却后重试；
 * - 仅在本次真正成功领取（经验或 B 币券至少一项 `CLAIMED`）后切主线程弹出简短 Toast；
 * - 优先使用宿主本地未过期 Cookie（仅当前账号模式），失效或自定义 access_key 时走官方 SSO 换取临时 Cookie，
 *   全链路令牌与 Cookie 仅停留局部调用栈，不落盘、不进日志/诊断。
 */
internal class VipAutoClaimCoordinator(
    private val context: Context?,
    private val config: VipAutoClaimConfig,
    private val credentials: VipHostCredentialAccess,
    private val transport: VipAutoClaimTransport,
    private val storage: VipClaimStateStorage,
    private val clock: () -> Long = System::currentTimeMillis,
    executorFactory: () -> ScheduledExecutorService = ::defaultExecutor,
    private val onStage: (String, FeatureRuntimeStage) -> Unit = { _, _ -> },
    private val onStatus: (String, String) -> Unit = { _, _ -> },
    private val toastNotifier: (String) -> Unit = { message -> showClaimToast(context, message) },
    private val toastStringsProvider: () -> VipAutoClaimToastStrings = { VipAutoClaimToastStrings.resolve(context) }
) {
    private val executor by lazy(executorFactory)
    private val inFlight = AtomicBoolean(false)
    private val scheduled = AtomicBoolean(false)
    private val lifecycleRegistered = AtomicBoolean(false)
    @Volatile private var nextForegroundCheckAtMs: Long = 0L
    @Volatile private var lastObservedDay: String = ""
    @Volatile private var lastObservedMonth: String = ""
    @Volatile private var pendingWatchRetry: Boolean = false
    @Volatile private var hasPendingTransientRetry: Boolean = false

    fun start(application: Application? = context?.applicationContext as? Application) {
        if (!config.anyEnabled) return
        scheduleRun(VipAutoClaimPolicy.STARTUP_DELAY_MS)
        if (application != null && lifecycleRegistered.compareAndSet(false, true)) {
            try {
                application.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
                    override fun onActivityResumed(activity: Activity) {
                        HostThreadGuard.run("vip_auto_claim.resume") {
                            onForegroundActivityResumed()
                        }
                    }

                    override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
                    override fun onActivityStarted(activity: Activity) = Unit
                    override fun onActivityPaused(activity: Activity) = Unit
                    override fun onActivityStopped(activity: Activity) = Unit
                    override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
                    override fun onActivityDestroyed(activity: Activity) = Unit
                })
            } catch (_: Throwable) {
                // 生命周期回调注册失败时静默降级，仍保留启动一次检测。
            }
        }
    }

    internal fun onForegroundActivityResumed() {
        val now = clock()
        if (now < nextForegroundCheckAtMs) return
        val dayChanged = lastObservedDay.isNotEmpty() && VipAutoClaimPolicy.beijingDayKey(now) != lastObservedDay
        val monthChanged = lastObservedMonth.isNotEmpty() && VipAutoClaimPolicy.beijingMonthKey(now) != lastObservedMonth
        if (!pendingWatchRetry && !hasPendingTransientRetry && !dayChanged && !monthChanged) return
        nextForegroundCheckAtMs = now + VipAutoClaimPolicy.MIN_RETRY_INTERVAL_MS
        scheduleRun(VipAutoClaimPolicy.RESUME_TRIGGER_DELAY_MS)
    }

    private fun scheduleRun(delayMs: Long) {
        if (!scheduled.compareAndSet(false, true)) return
        try {
            executor.schedule(
                HostThreadGuard.runnable("vip_auto_claim.run") {
                    scheduled.set(false)
                    runOnce()
                },
                delayMs,
                TimeUnit.MILLISECONDS
            )
        } catch (_: Throwable) {
            scheduled.set(false)
        }
    }

    /** 执行一轮有界自动领取；供后台线程与单测同步验证。 */
    internal fun runOnce(): String {
        if (!config.anyEnabled) return "disabled"
        if (!inFlight.compareAndSet(false, true)) return "busy"
        try {
            val now = clock()
            lastObservedDay = VipAutoClaimPolicy.beijingDayKey(now)
            lastObservedMonth = VipAutoClaimPolicy.beijingMonthKey(now)
            val source = VipAutoClaimPolicy.resolveCredentialSource(
                customAccessKey = config.customAccessKey,
                accessKeyAuthorized = config.accessKeyAuthorized,
                noLoginEnabled = config.noLoginEnabled,
                incognitoEnabled = config.incognitoEnabled
            )
            if (source == VipAutoClaimPolicy.CredentialSource.UNAVAILABLE) {
                val reason = if (config.incognitoEnabled) "incognito_blocked" else "unauthorized"
                onStatus(VipAutoClaimFeatureInstaller.CREDENTIAL_STATUS, reason)
                pendingWatchRetry = false
                hasPendingTransientRetry = false
                nextForegroundCheckAtMs = VipAutoClaimPolicy.nextBeijingMidnightMs(now)
                return reason
            }

            val accessKey: String
            var localCookies: VipAutoClaimPolicy.WebSessionCookies? = null
            val bucket: String
            when (source) {
                VipAutoClaimPolicy.CredentialSource.CUSTOM_ACCESS_KEY -> {
                    accessKey = VipAutoClaimPolicy.sanitizeCustomAccessKey(config.customAccessKey)
                    if (accessKey.isEmpty()) {
                        onStatus(VipAutoClaimFeatureInstaller.CREDENTIAL_STATUS, "invalid_custom_key")
                        pendingWatchRetry = false
                        hasPendingTransientRetry = false
                        return "invalid_custom_key"
                    }
                    bucket = VipAutoClaimPolicy.accountBucket("custom", accessKey)
                    onStatus(VipAutoClaimFeatureInstaller.CREDENTIAL_STATUS, "custom_ready")
                }

                VipAutoClaimPolicy.CredentialSource.CURRENT_ACCOUNT -> {
                    when (val current = credentials.readCurrentAccount(context, config.accessKeyAuthorized, now)) {
                        is HostCurrentAccountResult.Ready -> {
                            accessKey = current.accessKey
                            localCookies = current.localCookies
                            bucket = VipAutoClaimPolicy.accountBucket("host", accessKey)
                            onStatus(VipAutoClaimFeatureInstaller.CREDENTIAL_STATUS, "host_ready")
                        }

                        HostCurrentAccountResult.NotAuthorized -> {
                            onStatus(VipAutoClaimFeatureInstaller.CREDENTIAL_STATUS, "unauthorized")
                            pendingWatchRetry = false
                            hasPendingTransientRetry = false
                            return "unauthorized"
                        }

                        HostCurrentAccountResult.NotLoggedIn -> {
                            onStatus(VipAutoClaimFeatureInstaller.CREDENTIAL_STATUS, "not_logged_in")
                            pendingWatchRetry = false
                            hasPendingTransientRetry = true
                            nextForegroundCheckAtMs = now + VipAutoClaimPolicy.MIN_RETRY_INTERVAL_MS
                            return "not_logged_in"
                        }

                        HostCurrentAccountResult.Expired -> {
                            onStatus(VipAutoClaimFeatureInstaller.CREDENTIAL_STATUS, "expired")
                            pendingWatchRetry = false
                            hasPendingTransientRetry = true
                            nextForegroundCheckAtMs = now + VipAutoClaimPolicy.AUTH_FAILURE_BACKOFF_MS
                            return "expired"
                        }

                        HostCurrentAccountResult.Unavailable -> {
                            onStatus(VipAutoClaimFeatureInstaller.CREDENTIAL_STATUS, "account_unavailable")
                            pendingWatchRetry = false
                            hasPendingTransientRetry = true
                            nextForegroundCheckAtMs = now + VipAutoClaimPolicy.NON_VIP_BACKOFF_MS
                            return "account_unavailable"
                        }
                    }
                }

                VipAutoClaimPolicy.CredentialSource.UNAVAILABLE -> return "unauthorized"
            }

            val existing = storage.read(bucket)
            val skip = VipAutoClaimPolicy.shouldSkipAttempt(
                record = existing,
                wantExperience = config.experienceEnabled,
                wantBcoin = config.bcoinEnabled,
                nowMs = now
            )
            if (skip != null) {
                when (skip) {
                    VipAutoClaimPolicy.SkipReason.ALREADY_SATISFIED -> {
                        pendingWatchRetry = false
                        hasPendingTransientRetry = false
                        reportObservedForEnabled()
                        onStatus(VipAutoClaimFeatureInstaller.RUN_STATUS, "already_satisfied")
                        nextForegroundCheckAtMs = VipAutoClaimPolicy.nextPeriodBoundaryMs(
                            wantExperience = config.experienceEnabled,
                            wantBcoin = config.bcoinEnabled,
                            nowMs = now
                        )
                        return "already_satisfied"
                    }

                    VipAutoClaimPolicy.SkipReason.NON_VIP_TODAY -> {
                        pendingWatchRetry = false
                        hasPendingTransientRetry = false
                        reportObservedForEnabled()
                        onStatus(VipAutoClaimFeatureInstaller.RUN_STATUS, "not_vip_today")
                        nextForegroundCheckAtMs = maxOf(
                            existing.globalBackoffUntilMs,
                            VipAutoClaimPolicy.nextBeijingMidnightMs(now)
                        )
                        return "not_vip_today"
                    }

                    VipAutoClaimPolicy.SkipReason.DAILY_CAP_REACHED -> {
                        pendingWatchRetry = false
                        hasPendingTransientRetry = false
                        nextForegroundCheckAtMs = VipAutoClaimPolicy.nextBeijingMidnightMs(now)
                        return "daily_cap_reached"
                    }

                    VipAutoClaimPolicy.SkipReason.COOLDOWN -> {
                        val nextDue = VipAutoClaimPolicy.nextDueTimestampMs(
                            existing,
                            config.experienceEnabled,
                            config.bcoinEnabled,
                            now
                        )
                        nextForegroundCheckAtMs = maxOf(
                            nextDue,
                            now + VipAutoClaimPolicy.MIN_RETRY_INTERVAL_MS
                        )
                        if (!pendingWatchRetry && nextDue < VipAutoClaimPolicy.nextBeijingMidnightMs(now)) {
                            hasPendingTransientRetry = true
                        }
                        return "cooldown"
                    }
                }
            }

            val bcoinDueBefore = VipAutoClaimPolicy.isBcoinDue(existing, config.bcoinEnabled, now)
            val expDueBefore = VipAutoClaimPolicy.isExperienceDue(existing, config.experienceEnabled, now)
            var updated = VipAutoClaimPolicy.recordAttemptStarted(existing, now)
            storage.write(bucket, updated)

            var usedLocalCookies = localCookies != null
            var cookies = localCookies
            if (cookies == null) {
                when (val sso = exchangeViaSso(accessKey, now)) {
                    is VipSsoExchangeResult.Ready -> cookies = sso.cookies
                    VipSsoExchangeResult.AuthFailed -> {
                        updated = updated.copy(globalBackoffUntilMs = now + VipAutoClaimPolicy.AUTH_FAILURE_BACKOFF_MS, updatedAtMs = now)
                        storage.write(bucket, updated)
                        pendingWatchRetry = false
                        hasPendingTransientRetry = true
                        nextForegroundCheckAtMs = updated.globalBackoffUntilMs
                        onStatus(VipAutoClaimFeatureInstaller.RUN_STATUS, "sso_auth_failed")
                        reportErrorForEnabled()
                        return "sso_auth_failed"
                    }

                    VipSsoExchangeResult.RateLimited -> {
                        updated = updated.copy(globalBackoffUntilMs = now + VipAutoClaimPolicy.RATE_LIMIT_BACKOFF_MS, updatedAtMs = now)
                        storage.write(bucket, updated)
                        pendingWatchRetry = false
                        hasPendingTransientRetry = true
                        nextForegroundCheckAtMs = updated.globalBackoffUntilMs
                        onStatus(VipAutoClaimFeatureInstaller.RUN_STATUS, "rate_limited")
                        return "rate_limited"
                    }

                    is VipSsoExchangeResult.Error -> {
                        val backoffUntil = maxOf(updated.globalBackoffUntilMs, now + VipAutoClaimPolicy.MIN_RETRY_INTERVAL_MS)
                        updated = updated.copy(globalBackoffUntilMs = backoffUntil, updatedAtMs = now)
                        storage.write(bucket, updated)
                        nextForegroundCheckAtMs = backoffUntil
                        onStatus(VipAutoClaimFeatureInstaller.RUN_STATUS, "sso_${sso.reason}")
                        pendingWatchRetry = false
                        hasPendingTransientRetry = true
                        return "sso_${sso.reason}"
                    }
                }
            }

            val today = VipAutoClaimPolicy.beijingDayKey(now)
            val month = VipAutoClaimPolicy.beijingMonthKey(now)

            var vipStatusResult = transport.fetchVipStatus(cookies)
            if (vipStatusResult is VipAutoClaimPolicy.VipStatusResult.AuthFailed && usedLocalCookies) {
                usedLocalCookies = false
                when (val refreshed = exchangeViaSso(accessKey, now)) {
                    is VipSsoExchangeResult.Ready -> {
                        cookies = refreshed.cookies
                        vipStatusResult = transport.fetchVipStatus(cookies)
                    }

                    VipSsoExchangeResult.AuthFailed -> {
                        updated = updated.copy(globalBackoffUntilMs = now + VipAutoClaimPolicy.AUTH_FAILURE_BACKOFF_MS, updatedAtMs = now)
                        storage.write(bucket, updated)
                        pendingWatchRetry = false
                        hasPendingTransientRetry = true
                        nextForegroundCheckAtMs = updated.globalBackoffUntilMs
                        onStatus(VipAutoClaimFeatureInstaller.RUN_STATUS, "auth_failed")
                        reportErrorForEnabled()
                        return "auth_failed"
                    }

                    VipSsoExchangeResult.RateLimited -> {
                        updated = updated.copy(globalBackoffUntilMs = now + VipAutoClaimPolicy.RATE_LIMIT_BACKOFF_MS, updatedAtMs = now)
                        storage.write(bucket, updated)
                        pendingWatchRetry = false
                        hasPendingTransientRetry = true
                        nextForegroundCheckAtMs = updated.globalBackoffUntilMs
                        onStatus(VipAutoClaimFeatureInstaller.RUN_STATUS, "rate_limited")
                        return "rate_limited"
                    }

                    is VipSsoExchangeResult.Error -> {
                        val backoffUntil = maxOf(updated.globalBackoffUntilMs, now + VipAutoClaimPolicy.MIN_RETRY_INTERVAL_MS)
                        updated = updated.copy(globalBackoffUntilMs = backoffUntil, updatedAtMs = now)
                        storage.write(bucket, updated)
                        pendingWatchRetry = false
                        hasPendingTransientRetry = true
                        nextForegroundCheckAtMs = backoffUntil
                        onStatus(VipAutoClaimFeatureInstaller.RUN_STATUS, "sso_${refreshed.reason}")
                        return "sso_${refreshed.reason}"
                    }
                }
            }

            val vipStatus = when (val res = vipStatusResult) {
                is VipAutoClaimPolicy.VipStatusResult.Ok -> res.status
                VipAutoClaimPolicy.VipStatusResult.AuthFailed -> {
                    updated = updated.copy(globalBackoffUntilMs = now + VipAutoClaimPolicy.AUTH_FAILURE_BACKOFF_MS, updatedAtMs = now)
                    storage.write(bucket, updated)
                    pendingWatchRetry = false
                    hasPendingTransientRetry = true
                    nextForegroundCheckAtMs = updated.globalBackoffUntilMs
                    onStatus(VipAutoClaimFeatureInstaller.RUN_STATUS, "auth_failed")
                    reportErrorForEnabled()
                    return "auth_failed"
                }

                VipAutoClaimPolicy.VipStatusResult.RateLimited -> {
                    updated = updated.copy(globalBackoffUntilMs = now + VipAutoClaimPolicy.RATE_LIMIT_BACKOFF_MS, updatedAtMs = now)
                    storage.write(bucket, updated)
                    pendingWatchRetry = false
                    hasPendingTransientRetry = true
                    nextForegroundCheckAtMs = updated.globalBackoffUntilMs
                    onStatus(VipAutoClaimFeatureInstaller.RUN_STATUS, "rate_limited")
                    return "rate_limited"
                }

                is VipAutoClaimPolicy.VipStatusResult.Error -> {
                    val backoffUntil = maxOf(updated.globalBackoffUntilMs, now + VipAutoClaimPolicy.MIN_RETRY_INTERVAL_MS)
                    updated = updated.copy(globalBackoffUntilMs = backoffUntil, updatedAtMs = now)
                    storage.write(bucket, updated)
                    pendingWatchRetry = false
                    hasPendingTransientRetry = true
                    nextForegroundCheckAtMs = backoffUntil
                    onStatus(VipAutoClaimFeatureInstaller.RUN_STATUS, "vip_check_${res.code}")
                    return "vip_check_${res.code}"
                }
            }

            if (!vipStatus.isVipActive) {
                updated = updated.copy(nonVipCheckedDay = today, updatedAtMs = now)
                storage.write(bucket, updated)
                pendingWatchRetry = false
                hasPendingTransientRetry = false
                nextForegroundCheckAtMs = maxOf(
                    updated.globalBackoffUntilMs,
                    VipAutoClaimPolicy.nextBeijingMidnightMs(now)
                )
                reportObservedForEnabled()
                onStatus(VipAutoClaimFeatureInstaller.RUN_STATUS, "not_vip")
                return "not_vip"
            }
            if (updated.nonVipCheckedDay.isNotEmpty()) {
                updated = updated.copy(nonVipCheckedDay = "", updatedAtMs = now)
            }

            var myResult = transport.fetchMyPrivileges(cookies)
            if (myResult is VipAutoClaimPolicy.PrivilegeMyResult.AuthFailed && usedLocalCookies) {
                usedLocalCookies = false
                when (val refreshed = exchangeViaSso(accessKey, now)) {
                    is VipSsoExchangeResult.Ready -> {
                        cookies = refreshed.cookies
                        myResult = transport.fetchMyPrivileges(cookies)
                    }

                    VipSsoExchangeResult.AuthFailed -> {
                        updated = updated.copy(globalBackoffUntilMs = now + VipAutoClaimPolicy.AUTH_FAILURE_BACKOFF_MS, updatedAtMs = now)
                        storage.write(bucket, updated)
                        pendingWatchRetry = false
                        hasPendingTransientRetry = true
                        nextForegroundCheckAtMs = updated.globalBackoffUntilMs
                        onStatus(VipAutoClaimFeatureInstaller.RUN_STATUS, "auth_failed")
                        reportErrorForEnabled()
                        return "auth_failed"
                    }

                    VipSsoExchangeResult.RateLimited -> {
                        updated = updated.copy(globalBackoffUntilMs = now + VipAutoClaimPolicy.RATE_LIMIT_BACKOFF_MS, updatedAtMs = now)
                        storage.write(bucket, updated)
                        pendingWatchRetry = false
                        hasPendingTransientRetry = true
                        nextForegroundCheckAtMs = updated.globalBackoffUntilMs
                        onStatus(VipAutoClaimFeatureInstaller.RUN_STATUS, "rate_limited")
                        return "rate_limited"
                    }

                    is VipSsoExchangeResult.Error -> {
                        val backoffUntil = maxOf(updated.globalBackoffUntilMs, now + VipAutoClaimPolicy.MIN_RETRY_INTERVAL_MS)
                        updated = updated.copy(globalBackoffUntilMs = backoffUntil, updatedAtMs = now)
                        storage.write(bucket, updated)
                        pendingWatchRetry = false
                        hasPendingTransientRetry = true
                        nextForegroundCheckAtMs = backoffUntil
                        onStatus(VipAutoClaimFeatureInstaller.RUN_STATUS, "sso_${refreshed.reason}")
                        return "sso_${refreshed.reason}"
                    }
                }
            }

            val snapshot = when (val res = myResult) {
                is VipAutoClaimPolicy.PrivilegeMyResult.Ok -> res.snapshot
                VipAutoClaimPolicy.PrivilegeMyResult.AuthFailed -> {
                    updated = updated.copy(globalBackoffUntilMs = now + VipAutoClaimPolicy.AUTH_FAILURE_BACKOFF_MS, updatedAtMs = now)
                    storage.write(bucket, updated)
                    pendingWatchRetry = false
                    hasPendingTransientRetry = true
                    nextForegroundCheckAtMs = updated.globalBackoffUntilMs
                    onStatus(VipAutoClaimFeatureInstaller.RUN_STATUS, "auth_failed")
                    reportErrorForEnabled()
                    return "auth_failed"
                }

                VipAutoClaimPolicy.PrivilegeMyResult.RateLimited -> {
                    updated = updated.copy(globalBackoffUntilMs = now + VipAutoClaimPolicy.RATE_LIMIT_BACKOFF_MS, updatedAtMs = now)
                    storage.write(bucket, updated)
                    pendingWatchRetry = false
                    hasPendingTransientRetry = true
                    nextForegroundCheckAtMs = updated.globalBackoffUntilMs
                    onStatus(VipAutoClaimFeatureInstaller.RUN_STATUS, "rate_limited")
                    return "rate_limited"
                }

                is VipAutoClaimPolicy.PrivilegeMyResult.Error -> {
                    val backoffUntil = maxOf(updated.globalBackoffUntilMs, now + VipAutoClaimPolicy.MIN_RETRY_INTERVAL_MS)
                    updated = updated.copy(globalBackoffUntilMs = backoffUntil, updatedAtMs = now)
                    storage.write(bucket, updated)
                    pendingWatchRetry = false
                    hasPendingTransientRetry = true
                    nextForegroundCheckAtMs = backoffUntil
                    onStatus(VipAutoClaimFeatureInstaller.RUN_STATUS, "query_${res.code}")
                    return "query_${res.code}"
                }
            }

            reportObservedForEnabled()

            if (!snapshot.isVipActive) {
                updated = updated.copy(nonVipCheckedDay = today, updatedAtMs = now)
                storage.write(bucket, updated)
                pendingWatchRetry = false
                hasPendingTransientRetry = false
                nextForegroundCheckAtMs = maxOf(
                    updated.globalBackoffUntilMs,
                    VipAutoClaimPolicy.nextBeijingMidnightMs(now)
                )
                onStatus(VipAutoClaimFeatureInstaller.RUN_STATUS, "not_vip")
                return "not_vip"
            }

            var globalBackoff = updated.globalBackoffUntilMs
            var bcoinNextAllowed = updated.bcoinNextAllowedAtMs
            var expNextAllowed = updated.expNextAllowedAtMs
            var needRetryAfterWatch = false
            var needTransientRetry = false
            var claimedExperienceNow = false
            var claimedBcoinNow = false
            val outcomes = mutableListOf<String>()

            try {
                if (bcoinDueBefore) {
                    when (snapshot.bcoinState) {
                        VipAutoClaimPolicy.PRIVILEGE_STATE_CLAIMED -> {
                            updated = updated.copy(
                                bcoinClaimedMonth = month,
                                bcoinClaimedUntilMs = maxOf(updated.bcoinClaimedUntilMs, snapshot.bcoinPeriodEndMs),
                                updatedAtMs = now
                            )
                            onStage(VipAutoClaimFeatureInstaller.CAPABILITY_BCOIN, FeatureRuntimeStage.APPLIED)
                            outcomes += "bcoin:already"
                        }

                        VipAutoClaimPolicy.PRIVILEGE_STATE_CLAIMABLE -> {
                            var bcoinRes = transport.claimBcoin(cookies)
                            if (bcoinRes is VipAutoClaimPolicy.ClaimActionResult.AuthFailed && usedLocalCookies) {
                                usedLocalCookies = false
                                val refreshed = exchangeViaSso(accessKey, now)
                                if (refreshed is VipSsoExchangeResult.Ready) {
                                    cookies = refreshed.cookies
                                    bcoinRes = transport.claimBcoin(cookies)
                                }
                            }
                            when (bcoinRes) {
                                VipAutoClaimPolicy.ClaimActionResult.Claimed -> {
                                    updated = updated.copy(
                                        bcoinClaimedMonth = month,
                                        bcoinClaimedUntilMs = maxOf(updated.bcoinClaimedUntilMs, snapshot.bcoinPeriodEndMs),
                                        updatedAtMs = now
                                    )
                                    onStage(VipAutoClaimFeatureInstaller.CAPABILITY_BCOIN, FeatureRuntimeStage.APPLIED)
                                    claimedBcoinNow = true
                                    outcomes += "bcoin:claimed"
                                }

                                VipAutoClaimPolicy.ClaimActionResult.AlreadyClaimed -> {
                                    updated = updated.copy(
                                        bcoinClaimedMonth = month,
                                        bcoinClaimedUntilMs = maxOf(updated.bcoinClaimedUntilMs, snapshot.bcoinPeriodEndMs),
                                        updatedAtMs = now
                                    )
                                    onStage(VipAutoClaimFeatureInstaller.CAPABILITY_BCOIN, FeatureRuntimeStage.APPLIED)
                                    outcomes += "bcoin:already"
                                }

                                VipAutoClaimPolicy.ClaimActionResult.RateLimited -> {
                                    globalBackoff = maxOf(globalBackoff, now + VipAutoClaimPolicy.RATE_LIMIT_BACKOFF_MS)
                                    needTransientRetry = true
                                    outcomes += "bcoin:rate_limited"
                                }

                                VipAutoClaimPolicy.ClaimActionResult.AuthFailed -> {
                                    globalBackoff = maxOf(globalBackoff, now + VipAutoClaimPolicy.AUTH_FAILURE_BACKOFF_MS)
                                    needTransientRetry = true
                                    onStage(VipAutoClaimFeatureInstaller.CAPABILITY_BCOIN, FeatureRuntimeStage.ERROR)
                                    outcomes += "bcoin:auth_failed"
                                }

                                is VipAutoClaimPolicy.ClaimActionResult.DeferredRetry -> {
                                    bcoinNextAllowed = maxOf(bcoinNextAllowed, VipAutoClaimPolicy.nextBeijingMidnightMs(now))
                                    outcomes += "bcoin:code_${bcoinRes.code}"
                                }

                                is VipAutoClaimPolicy.ClaimActionResult.NetworkError -> {
                                    bcoinNextAllowed = maxOf(bcoinNextAllowed, now + VipAutoClaimPolicy.MIN_RETRY_INTERVAL_MS)
                                    needTransientRetry = true
                                    outcomes += "bcoin:${bcoinRes.reason}"
                                }
                            }
                        }

                        else -> {
                            // 月度大会员或当期无 B 币券资格：延后至次日北京零点，不阻断每日经验补检，也不在当日重复请求。
                            bcoinNextAllowed = maxOf(bcoinNextAllowed, VipAutoClaimPolicy.nextBeijingMidnightMs(now))
                            outcomes += "bcoin:ineligible"
                        }
                    }
                }

                if (expDueBefore) {
                    when (snapshot.experienceState) {
                        VipAutoClaimPolicy.PRIVILEGE_STATE_CLAIMED -> {
                            updated = updated.copy(expClaimedDay = today, updatedAtMs = now)
                            onStage(VipAutoClaimFeatureInstaller.CAPABILITY_EXPERIENCE, FeatureRuntimeStage.APPLIED)
                            outcomes += "exp:already"
                        }

                        VipAutoClaimPolicy.PRIVILEGE_STATE_INCOMPLETE -> {
                            // 尚未完成观看视频前置任务：延后并在用户回到前台后再检查。
                            expNextAllowed = maxOf(expNextAllowed, now + VipAutoClaimPolicy.WATCH_TASK_RETRY_MS)
                            needRetryAfterWatch = true
                            outcomes += "exp:awaiting_watch"
                        }

                        else -> {
                            // state == 0（可领取）或服务端列表省略 type=9 时发起一次有界领取。
                            var expRes = transport.claimExperience(cookies)
                            if (expRes is VipAutoClaimPolicy.ClaimActionResult.AuthFailed && usedLocalCookies) {
                                usedLocalCookies = false
                                val refreshed = exchangeViaSso(accessKey, now)
                                if (refreshed is VipSsoExchangeResult.Ready) {
                                    cookies = refreshed.cookies
                                    expRes = transport.claimExperience(cookies)
                                }
                            }
                            when (expRes) {
                                VipAutoClaimPolicy.ClaimActionResult.Claimed -> {
                                    updated = updated.copy(expClaimedDay = today, updatedAtMs = now)
                                    onStage(VipAutoClaimFeatureInstaller.CAPABILITY_EXPERIENCE, FeatureRuntimeStage.APPLIED)
                                    claimedExperienceNow = true
                                    outcomes += "exp:claimed"
                                }

                                VipAutoClaimPolicy.ClaimActionResult.AlreadyClaimed -> {
                                    updated = updated.copy(expClaimedDay = today, updatedAtMs = now)
                                    onStage(VipAutoClaimFeatureInstaller.CAPABILITY_EXPERIENCE, FeatureRuntimeStage.APPLIED)
                                    outcomes += "exp:already"
                                }

                                VipAutoClaimPolicy.ClaimActionResult.RateLimited -> {
                                    globalBackoff = maxOf(globalBackoff, now + VipAutoClaimPolicy.RATE_LIMIT_BACKOFF_MS)
                                    needTransientRetry = true
                                    outcomes += "exp:rate_limited"
                                }

                                VipAutoClaimPolicy.ClaimActionResult.AuthFailed -> {
                                    globalBackoff = maxOf(globalBackoff, now + VipAutoClaimPolicy.AUTH_FAILURE_BACKOFF_MS)
                                    needTransientRetry = true
                                    onStage(VipAutoClaimFeatureInstaller.CAPABILITY_EXPERIENCE, FeatureRuntimeStage.ERROR)
                                    outcomes += "exp:auth_failed"
                                }

                                is VipAutoClaimPolicy.ClaimActionResult.DeferredRetry -> {
                                    expNextAllowed = maxOf(expNextAllowed, now + VipAutoClaimPolicy.WATCH_TASK_RETRY_MS)
                                    needRetryAfterWatch = true
                                    outcomes += "exp:deferred_${expRes.code}"
                                }

                                is VipAutoClaimPolicy.ClaimActionResult.NetworkError -> {
                                    expNextAllowed = maxOf(expNextAllowed, now + VipAutoClaimPolicy.MIN_RETRY_INTERVAL_MS)
                                    needTransientRetry = true
                                    outcomes += "exp:${expRes.reason}"
                                }
                            }
                        }
                    }
                }
            } finally {
                updated = updated.copy(
                    globalBackoffUntilMs = globalBackoff,
                    bcoinNextAllowedAtMs = bcoinNextAllowed,
                    expNextAllowedAtMs = expNextAllowed,
                    updatedAtMs = now
                )
                storage.write(bucket, updated)
            }

            val satisfiedNow = VipAutoClaimPolicy.isSatisfiedForCurrentPeriod(
                record = updated,
                wantExperience = config.experienceEnabled,
                wantBcoin = config.bcoinEnabled,
                nowMs = now
            )
            pendingWatchRetry = needRetryAfterWatch && !satisfiedNow
            hasPendingTransientRetry = needTransientRetry && !satisfiedNow
            nextForegroundCheckAtMs = VipAutoClaimPolicy.nextDueTimestampMs(
                record = updated,
                wantExperience = config.experienceEnabled,
                wantBcoin = config.bcoinEnabled,
                nowMs = now
            )
            val summary = if (outcomes.isEmpty()) "noop" else outcomes.joinToString(",")
            onStatus(VipAutoClaimFeatureInstaller.RUN_STATUS, summary)
            if (claimedExperienceNow || claimedBcoinNow) {
                val toastMessage = toastStringsProvider().messageFor(
                    claimedExperience = claimedExperienceNow,
                    claimedBcoin = claimedBcoinNow
                )
                if (!toastMessage.isNullOrBlank()) {
                    try {
                        toastNotifier(toastMessage)
                    } catch (_: Throwable) {
                        // Toast 异常静默兜底，绝不中断后台领取流程。
                    }
                }
            }
            return summary
        } finally {
            inFlight.set(false)
        }
    }

    private fun exchangeViaSso(accessKey: String, nowMs: Long): VipSsoExchangeResult {
        val signedQuery = credentials.signSsoQuery(accessKey, nowMs)
            ?: return VipSsoExchangeResult.Error("signer_unavailable")
        return transport.exchangeAccessKeyForCookies(signedQuery)
    }

    private fun reportObservedForEnabled() {
        if (config.experienceEnabled) {
            onStage(VipAutoClaimFeatureInstaller.CAPABILITY_EXPERIENCE, FeatureRuntimeStage.OBSERVED)
        }
        if (config.bcoinEnabled) {
            onStage(VipAutoClaimFeatureInstaller.CAPABILITY_BCOIN, FeatureRuntimeStage.OBSERVED)
        }
    }

    private fun reportErrorForEnabled() {
        if (config.experienceEnabled) {
            onStage(VipAutoClaimFeatureInstaller.CAPABILITY_EXPERIENCE, FeatureRuntimeStage.ERROR)
        }
        if (config.bcoinEnabled) {
            onStage(VipAutoClaimFeatureInstaller.CAPABILITY_BCOIN, FeatureRuntimeStage.ERROR)
        }
    }

    companion object {
        internal fun showClaimToast(context: Context?, message: String) {
            val appContext = context?.applicationContext ?: context ?: return
            if (message.isBlank()) return
            try {
                val mainLooper = Looper.getMainLooper() ?: return
                Handler(mainLooper).post(
                    HostThreadGuard.runnable("vip_auto_claim.toast") {
                        try {
                            appContext.toast(message)
                        } catch (_: Throwable) {
                            // Toast 展示异常静默兜底。
                        }
                    }
                )
            } catch (_: Throwable) {
                // 主线程调度异常静默兜底。
            }
        }

        private fun defaultExecutor(): ScheduledExecutorService =
            ScheduledThreadPoolExecutor(1) { runnable ->
                Thread(runnable, "BIL-VipAutoClaim").apply { isDaemon = true }
            }.apply {
                setRemoveOnCancelPolicy(true)
                executeExistingDelayedTasksAfterShutdownPolicy = false
            }
    }
}

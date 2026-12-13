package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.vip

import android.app.Activity
import android.app.Application
import android.content.Context
import android.os.Bundle
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.FeatureRuntimeStage
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.VipAutoClaimFeatureInstaller
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.HostThreadGuard
import java.util.Locale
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
 * - 启动延迟后执行一次；若每日经验处于「需先观看视频」状态或跨北京时间零点/月初，
 *   通过轻量 Activity 生命周期回调在冷却到期后补检，且每日最多尝试 6 次防风控；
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
    private val onStatus: (String, String) -> Unit = { _, _ -> }
) {
    private val executor by lazy(executorFactory)
    private val inFlight = AtomicBoolean(false)
    private val scheduled = AtomicBoolean(false)
    private val lifecycleRegistered = AtomicBoolean(false)
    @Volatile private var nextForegroundCheckAtMs: Long = 0L
    @Volatile private var lastObservedDay: String = ""
    @Volatile private var lastObservedMonth: String = ""
    @Volatile private var pendingWatchRetry: Boolean = false

    fun start(application: Application? = context?.applicationContext as? Application) {
        if (!config.anyEnabled) return
        scheduleRun(VipAutoClaimPolicy.STARTUP_DELAY_MS)
        if (application != null && lifecycleRegistered.compareAndSet(false, true)) {
            runCatching {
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
            }
        }
    }

    internal fun onForegroundActivityResumed() {
        val now = clock()
        if (now < nextForegroundCheckAtMs) return
        val dayChanged = lastObservedDay.isNotEmpty() && VipAutoClaimPolicy.beijingDayKey(now) != lastObservedDay
        val monthChanged = lastObservedMonth.isNotEmpty() && VipAutoClaimPolicy.beijingMonthKey(now) != lastObservedMonth
        if (!pendingWatchRetry && !dayChanged && !monthChanged) return
        nextForegroundCheckAtMs = now + VipAutoClaimPolicy.MIN_RETRY_INTERVAL_MS
        scheduleRun(VipAutoClaimPolicy.RESUME_TRIGGER_DELAY_MS)
    }

    private fun scheduleRun(delayMs: Long) {
        if (!scheduled.compareAndSet(false, true)) return
        runCatching {
            executor.schedule(
                HostThreadGuard.runnable("vip_auto_claim.run") {
                    scheduled.set(false)
                    runOnce()
                },
                delayMs,
                TimeUnit.MILLISECONDS
            )
        }.onFailure {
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
                nextForegroundCheckAtMs = now + VipAutoClaimPolicy.NON_VIP_BACKOFF_MS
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
                            return "unauthorized"
                        }

                        HostCurrentAccountResult.NotLoggedIn -> {
                            onStatus(VipAutoClaimFeatureInstaller.CREDENTIAL_STATUS, "not_logged_in")
                            pendingWatchRetry = true
                            nextForegroundCheckAtMs = now + VipAutoClaimPolicy.MIN_RETRY_INTERVAL_MS
                            return "not_logged_in"
                        }

                        HostCurrentAccountResult.Expired -> {
                            onStatus(VipAutoClaimFeatureInstaller.CREDENTIAL_STATUS, "expired")
                            nextForegroundCheckAtMs = now + VipAutoClaimPolicy.AUTH_FAILURE_BACKOFF_MS
                            return "expired"
                        }

                        HostCurrentAccountResult.Unavailable -> {
                            onStatus(VipAutoClaimFeatureInstaller.CREDENTIAL_STATUS, "account_unavailable")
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
                if (skip == VipAutoClaimPolicy.SkipReason.ALREADY_SATISFIED) {
                    pendingWatchRetry = false
                    reportObservedForEnabled()
                    onStatus(VipAutoClaimFeatureInstaller.RUN_STATUS, "already_satisfied")
                    nextForegroundCheckAtMs = now + VipAutoClaimPolicy.MIN_RETRY_INTERVAL_MS
                    return "already_satisfied"
                }
                nextForegroundCheckAtMs = maxOf(
                    VipAutoClaimPolicy.nextDueTimestampMs(existing, config.experienceEnabled, config.bcoinEnabled, now),
                    now + VipAutoClaimPolicy.MIN_RETRY_INTERVAL_MS
                )
                return skip.name.lowercase(Locale.ROOT)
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
                        nextForegroundCheckAtMs = updated.globalBackoffUntilMs
                        onStatus(VipAutoClaimFeatureInstaller.RUN_STATUS, "sso_auth_failed")
                        reportErrorForEnabled()
                        return "sso_auth_failed"
                    }

                    VipSsoExchangeResult.RateLimited -> {
                        updated = updated.copy(globalBackoffUntilMs = now + VipAutoClaimPolicy.RATE_LIMIT_BACKOFF_MS, updatedAtMs = now)
                        storage.write(bucket, updated)
                        nextForegroundCheckAtMs = updated.globalBackoffUntilMs
                        onStatus(VipAutoClaimFeatureInstaller.RUN_STATUS, "rate_limited")
                        return "rate_limited"
                    }

                    is VipSsoExchangeResult.Error -> {
                        nextForegroundCheckAtMs = updated.globalBackoffUntilMs
                        onStatus(VipAutoClaimFeatureInstaller.RUN_STATUS, "sso_${sso.reason}")
                        pendingWatchRetry = true
                        return "sso_${sso.reason}"
                    }
                }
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
                        nextForegroundCheckAtMs = updated.globalBackoffUntilMs
                        onStatus(VipAutoClaimFeatureInstaller.RUN_STATUS, "auth_failed")
                        reportErrorForEnabled()
                        return "auth_failed"
                    }

                    VipSsoExchangeResult.RateLimited -> {
                        updated = updated.copy(globalBackoffUntilMs = now + VipAutoClaimPolicy.RATE_LIMIT_BACKOFF_MS, updatedAtMs = now)
                        storage.write(bucket, updated)
                        nextForegroundCheckAtMs = updated.globalBackoffUntilMs
                        onStatus(VipAutoClaimFeatureInstaller.RUN_STATUS, "rate_limited")
                        return "rate_limited"
                    }

                    is VipSsoExchangeResult.Error -> {
                        nextForegroundCheckAtMs = updated.globalBackoffUntilMs
                        onStatus(VipAutoClaimFeatureInstaller.RUN_STATUS, "sso_${refreshed.reason}")
                        pendingWatchRetry = true
                        return "sso_${refreshed.reason}"
                    }
                }
            }

            val snapshot = when (val res = myResult) {
                is VipAutoClaimPolicy.PrivilegeMyResult.Ok -> res.snapshot
                VipAutoClaimPolicy.PrivilegeMyResult.AuthFailed -> {
                    updated = updated.copy(globalBackoffUntilMs = now + VipAutoClaimPolicy.AUTH_FAILURE_BACKOFF_MS, updatedAtMs = now)
                    storage.write(bucket, updated)
                    nextForegroundCheckAtMs = updated.globalBackoffUntilMs
                    onStatus(VipAutoClaimFeatureInstaller.RUN_STATUS, "auth_failed")
                    reportErrorForEnabled()
                    return "auth_failed"
                }

                VipAutoClaimPolicy.PrivilegeMyResult.RateLimited -> {
                    updated = updated.copy(globalBackoffUntilMs = now + VipAutoClaimPolicy.RATE_LIMIT_BACKOFF_MS, updatedAtMs = now)
                    storage.write(bucket, updated)
                    nextForegroundCheckAtMs = updated.globalBackoffUntilMs
                    onStatus(VipAutoClaimFeatureInstaller.RUN_STATUS, "rate_limited")
                    return "rate_limited"
                }

                is VipAutoClaimPolicy.PrivilegeMyResult.Error -> {
                    nextForegroundCheckAtMs = updated.globalBackoffUntilMs
                    onStatus(VipAutoClaimFeatureInstaller.RUN_STATUS, "query_${res.code}")
                    pendingWatchRetry = true
                    return "query_${res.code}"
                }
            }

            reportObservedForEnabled()

            if (!snapshot.isVipActive) {
                updated = updated.copy(globalBackoffUntilMs = now + VipAutoClaimPolicy.NON_VIP_BACKOFF_MS, updatedAtMs = now)
                storage.write(bucket, updated)
                pendingWatchRetry = false
                nextForegroundCheckAtMs = updated.globalBackoffUntilMs
                onStatus(VipAutoClaimFeatureInstaller.RUN_STATUS, "not_vip")
                return "not_vip"
            }

            val today = VipAutoClaimPolicy.beijingDayKey(now)
            val month = VipAutoClaimPolicy.beijingMonthKey(now)
            var globalBackoff = updated.globalBackoffUntilMs
            var bcoinNextAllowed = updated.bcoinNextAllowedAtMs
            var expNextAllowed = updated.expNextAllowedAtMs
            var needRetryAfterWatch = false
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
                                    outcomes += "bcoin:rate_limited"
                                }

                                VipAutoClaimPolicy.ClaimActionResult.AuthFailed -> {
                                    globalBackoff = maxOf(globalBackoff, now + VipAutoClaimPolicy.AUTH_FAILURE_BACKOFF_MS)
                                    onStage(VipAutoClaimFeatureInstaller.CAPABILITY_BCOIN, FeatureRuntimeStage.ERROR)
                                    outcomes += "bcoin:auth_failed"
                                }

                                is VipAutoClaimPolicy.ClaimActionResult.DeferredRetry -> {
                                    bcoinNextAllowed = maxOf(bcoinNextAllowed, now + VipAutoClaimPolicy.NON_VIP_BACKOFF_MS)
                                    outcomes += "bcoin:code_${bcoinRes.code}"
                                }

                                is VipAutoClaimPolicy.ClaimActionResult.NetworkError -> {
                                    bcoinNextAllowed = maxOf(bcoinNextAllowed, now + VipAutoClaimPolicy.MIN_RETRY_INTERVAL_MS)
                                    needRetryAfterWatch = true
                                    outcomes += "bcoin:${bcoinRes.reason}"
                                }
                            }
                        }

                        else -> {
                            // 月度大会员或当期无 B 币券资格：仅延后 B 币券检查，不阻断每日经验补检。
                            bcoinNextAllowed = maxOf(bcoinNextAllowed, now + VipAutoClaimPolicy.NON_VIP_BACKOFF_MS)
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
                                    outcomes += "exp:claimed"
                                }

                                VipAutoClaimPolicy.ClaimActionResult.AlreadyClaimed -> {
                                    updated = updated.copy(expClaimedDay = today, updatedAtMs = now)
                                    onStage(VipAutoClaimFeatureInstaller.CAPABILITY_EXPERIENCE, FeatureRuntimeStage.APPLIED)
                                    outcomes += "exp:already"
                                }

                                VipAutoClaimPolicy.ClaimActionResult.RateLimited -> {
                                    globalBackoff = maxOf(globalBackoff, now + VipAutoClaimPolicy.RATE_LIMIT_BACKOFF_MS)
                                    needRetryAfterWatch = true
                                    outcomes += "exp:rate_limited"
                                }

                                VipAutoClaimPolicy.ClaimActionResult.AuthFailed -> {
                                    globalBackoff = maxOf(globalBackoff, now + VipAutoClaimPolicy.AUTH_FAILURE_BACKOFF_MS)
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
                                    needRetryAfterWatch = true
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

            pendingWatchRetry = needRetryAfterWatch && !VipAutoClaimPolicy.isSatisfiedForCurrentPeriod(
                record = updated,
                wantExperience = config.experienceEnabled,
                wantBcoin = config.bcoinEnabled,
                nowMs = now
            )
            nextForegroundCheckAtMs = VipAutoClaimPolicy.nextDueTimestampMs(
                record = updated,
                wantExperience = config.experienceEnabled,
                wantBcoin = config.bcoinEnabled,
                nowMs = now
            )
            val summary = if (outcomes.isEmpty()) "noop" else outcomes.joinToString(",")
            onStatus(VipAutoClaimFeatureInstaller.RUN_STATUS, summary)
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
        private fun defaultExecutor(): ScheduledExecutorService =
            ScheduledThreadPoolExecutor(1) { runnable ->
                Thread(runnable, "BIL-VipAutoClaim").apply { isDaemon = true }
            }.apply {
                setRemoveOnCancelPolicy(true)
                executeExistingDelayedTasksAfterShutdownPolicy = false
            }
    }
}

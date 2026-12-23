// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.vip

import android.content.Context
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.FeatureRuntimeStage
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.VipAutoClaimFeatureInstaller
import com.bilibili.lib.accounts.BiliAccounts
import com.bilibili.lib.accounts.service.AccessToken
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.util.concurrent.Delayed
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit

class VipAutoClaimCoordinatorTest {

    @After
    fun tearDown() {
        BiliAccounts.fail = false
        BiliAccounts.current = null
    }

    @Test
    fun `custom access key exchanges via SSO without reading host accounts and deduplicates repeats`() {
        val rawCustomKey = "0123456789abcdef0123456789abcdef"
        var now = Instant.parse("2026-12-14T04:00:00Z").toEpochMilli()
        val storage = InMemoryClaimStorage()
        val credentials = FakeCredentials(currentAccountShouldThrow = true)
        val transport = FakeTransport(
            ssoResult = VipSsoExchangeResult.Ready(VipAutoClaimPolicy.WebSessionCookies("s1", "c1")),
            privilegeResult = VipAutoClaimPolicy.PrivilegeMyResult.Ok(
                VipAutoClaimPolicy.PrivilegeSnapshot(
                    isVipActive = true,
                    vipType = 2,
                    bcoinState = 0,
                    bcoinPeriodEndMs = now + 10 * 86_400_000L,
                    experienceState = 0
                )
            )
        )
        val stages = mutableListOf<Pair<String, FeatureRuntimeStage>>()
        val toasts = mutableListOf<String>()
        val executor = RecordingScheduledExecutor()
        val coordinator = VipAutoClaimCoordinator(
            context = null,
            config = VipAutoClaimConfig(
                experienceEnabled = true,
                bcoinEnabled = true,
                accessKeyAuthorized = false,
                customAccessKey = rawCustomKey
            ),
            credentials = credentials,
            transport = transport,
            storage = storage,
            clock = { now },
            executorFactory = { executor },
            onStage = { cap, stage -> stages += cap to stage },
            toastNotifier = { toasts += it },
            toastStringsProvider = { VipAutoClaimToastStrings.resolve(null, "zh-CN") }
        )

        val first = coordinator.runOnce()
        assertEquals("bcoin:claimed,exp:claimed", first)
        assertEquals(0, credentials.currentReadCalls)
        assertEquals(1, credentials.signCalls)
        assertEquals(1, transport.ssoCalls)
        assertEquals(1, transport.vipStatusCalls)
        assertEquals(1, transport.privilegeCalls)
        assertEquals(1, transport.bcoinCalls)
        assertEquals(1, transport.expCalls)
        assertEquals(listOf("已自动领取大会员经验与B币券"), toasts)
        assertTrue((VipAutoClaimFeatureInstaller.CAPABILITY_EXPERIENCE to FeatureRuntimeStage.APPLIED) in stages)
        assertTrue((VipAutoClaimFeatureInstaller.CAPABILITY_BCOIN to FeatureRuntimeStage.APPLIED) in stages)
        // Stored keys must never contain raw access_key
        assertTrue(storage.records.keys.none { it.contains(rawCustomKey) })

        // Same-day foreground resume must not schedule redundant work
        now += 60 * 60_000L
        coordinator.onForegroundActivityResumed()
        assertTrue(executor.scheduledDelays.isEmpty())

        // Cold restart (fresh coordinator sharing persisted storage) same day: zero HTTP calls, zero Toast
        val restarted = VipAutoClaimCoordinator(
            context = null,
            config = VipAutoClaimConfig(
                experienceEnabled = true,
                bcoinEnabled = true,
                accessKeyAuthorized = false,
                customAccessKey = rawCustomKey
            ),
            credentials = credentials,
            transport = transport,
            storage = storage,
            clock = { now },
            executorFactory = { executor },
            toastNotifier = { toasts += it },
            toastStringsProvider = { VipAutoClaimToastStrings.resolve(null, "zh-CN") }
        )
        assertEquals("already_satisfied", restarted.runOnce())
        assertEquals(1, transport.ssoCalls)
        assertEquals(1, transport.vipStatusCalls)
        assertEquals(1, transport.privilegeCalls)
        assertEquals(1, transport.bcoinCalls)
        assertEquals(1, transport.expCalls)
        assertEquals(1, toasts.size)
        restarted.onForegroundActivityResumed()
        assertTrue(executor.scheduledDelays.isEmpty())
    }

    @Test
    fun `current account uses local cookies first and falls back to SSO once on auth failure`() {
        var now = Instant.parse("2026-12-14T04:00:00Z").toEpochMilli()
        val storage = InMemoryClaimStorage()
        val credentials = FakeCredentials(
            currentResult = HostCurrentAccountResult.Ready(
                accessKey = "fedcba9876543210fedcba9876543210",
                localCookies = VipAutoClaimPolicy.WebSessionCookies("stale_s", "stale_c")
            )
        )
        val transport = FakeTransport(
            ssoResult = VipSsoExchangeResult.Ready(VipAutoClaimPolicy.WebSessionCookies("fresh_s", "fresh_c")),
            vipStatusSequence = ArrayDeque(
                listOf(
                    VipAutoClaimPolicy.VipStatusResult.AuthFailed,
                    VipAutoClaimPolicy.VipStatusResult.Ok(
                        VipAutoClaimPolicy.VipStatusSnapshot(isLogin = true, vipStatus = 1, vipType = 2)
                    )
                )
            ),
            privilegeResult = VipAutoClaimPolicy.PrivilegeMyResult.Ok(
                VipAutoClaimPolicy.PrivilegeSnapshot(
                    isVipActive = true,
                    vipType = 2,
                    bcoinState = 1,
                    bcoinPeriodEndMs = 0L,
                    experienceState = 0
                )
            )
        )
        val toasts = mutableListOf<String>()
        val coordinator = VipAutoClaimCoordinator(
            context = null,
            config = VipAutoClaimConfig(
                experienceEnabled = true,
                bcoinEnabled = true,
                accessKeyAuthorized = true,
                customAccessKey = ""
            ),
            credentials = credentials,
            transport = transport,
            storage = storage,
            clock = { now },
            toastNotifier = { toasts += it },
            toastStringsProvider = { VipAutoClaimToastStrings.resolve(null, "zh-CN") }
        )

        val result = coordinator.runOnce()
        assertEquals("bcoin:already,exp:claimed", result)
        assertEquals(1, credentials.currentReadCalls)
        assertEquals(1, transport.ssoCalls)
        assertEquals(2, transport.vipStatusCalls)
        assertEquals(1, transport.privilegeCalls)
        assertEquals(0, transport.bcoinCalls)
        assertEquals(1, transport.expCalls)
        assertEquals("fresh_c", transport.lastExpCookie?.biliJct)
        assertEquals(listOf("已自动领取大会员经验"), toasts)
    }

    @Test
    fun `awaiting watch task skips POST and succeeds on later retry after cooldown`() {
        var now = Instant.parse("2026-12-14T04:00:00Z").toEpochMilli()
        val storage = InMemoryClaimStorage()
        val credentials = FakeCredentials(
            currentResult = HostCurrentAccountResult.Ready(
                accessKey = "11112222333344445555666677778888",
                localCookies = VipAutoClaimPolicy.WebSessionCookies("s", "c")
            )
        )
        val transport = FakeTransport(
            privilegeSequence = ArrayDeque(
                listOf(
                    VipAutoClaimPolicy.PrivilegeMyResult.Ok(
                        VipAutoClaimPolicy.PrivilegeSnapshot(
                            isVipActive = true,
                            vipType = 1,
                            bcoinState = null,
                            bcoinPeriodEndMs = 0L,
                            experienceState = VipAutoClaimPolicy.PRIVILEGE_STATE_INCOMPLETE
                        )
                    ),
                    VipAutoClaimPolicy.PrivilegeMyResult.Ok(
                        VipAutoClaimPolicy.PrivilegeSnapshot(
                            isVipActive = true,
                            vipType = 1,
                            bcoinState = null,
                            bcoinPeriodEndMs = 0L,
                            experienceState = VipAutoClaimPolicy.PRIVILEGE_STATE_CLAIMABLE
                        )
                    )
                )
            )
        )
        val toasts = mutableListOf<String>()
        val executor = RecordingScheduledExecutor()
        val coordinator = VipAutoClaimCoordinator(
            context = null,
            config = VipAutoClaimConfig(
                experienceEnabled = true,
                bcoinEnabled = false,
                accessKeyAuthorized = true,
                customAccessKey = ""
            ),
            credentials = credentials,
            transport = transport,
            storage = storage,
            clock = { now },
            executorFactory = { executor },
            toastNotifier = { toasts += it },
            toastStringsProvider = { VipAutoClaimToastStrings.resolve(null, "zh-CN") }
        )

        assertEquals("exp:awaiting_watch", coordinator.runOnce())
        assertEquals(0, transport.expCalls)
        assertTrue(toasts.isEmpty())

        // Immediately retrying is blocked by cooldown and foreground resume does not schedule early
        now += 60_000L
        coordinator.onForegroundActivityResumed()
        assertTrue(executor.scheduledDelays.isEmpty())
        assertEquals("cooldown", coordinator.runOnce())
        assertEquals(1, transport.privilegeCalls)

        // After cooldown elapses and user watched a video, foreground resume schedules once and experience is claimed
        now += VipAutoClaimPolicy.WATCH_TASK_RETRY_MS
        coordinator.onForegroundActivityResumed()
        assertEquals(listOf(VipAutoClaimPolicy.RESUME_TRIGGER_DELAY_MS), executor.scheduledDelays)
        executor.runLast()
        assertEquals(1, transport.expCalls)
        assertEquals(listOf("已自动领取大会员经验"), toasts)

        // Once claimed for the day, later foreground resume stays completely silent even with scheduled flag cleared
        now += 60 * 60_000L
        coordinator.onForegroundActivityResumed()
        assertEquals(1, executor.scheduledDelays.size)
    }

    @Test
    fun `non-vip skips privilege and claim requests for the day, resets across midnight or account switch, and incognito blocks all traffic`() {
        var now = Instant.parse("2026-12-14T00:00:00Z").toEpochMilli() // 08:00 Beijing time
        val storage = InMemoryClaimStorage()
        val accountA = "aaaa1111bbbb2222cccc3333dddd4444"
        val accountB = "bbbb2222cccc3333dddd4444eeee5555"
        var currentKey = accountA
        val credentials = object : VipHostCredentialAccess {
            override val canReadCurrentAccount: Boolean = true
            override val canReadLocalCookies: Boolean = true
            override val canSignSsoQuery: Boolean = true
            override fun readCurrentAccount(context: Context?, authorized: Boolean, nowMs: Long): HostCurrentAccountResult =
                HostCurrentAccountResult.Ready(
                    accessKey = currentKey,
                    localCookies = VipAutoClaimPolicy.WebSessionCookies("s_$currentKey", "c_$currentKey")
                )

            override fun signSsoQuery(accessKey: String, nowMs: Long): String = "access_key=$accessKey&sign=fake"
        }
        val transport = FakeTransport(
            vipStatusSequence = ArrayDeque(
                listOf(
                    VipAutoClaimPolicy.VipStatusResult.Ok(
                        VipAutoClaimPolicy.VipStatusSnapshot(isLogin = true, vipStatus = 0, vipType = 0)
                    ),
                    VipAutoClaimPolicy.VipStatusResult.Ok(
                        VipAutoClaimPolicy.VipStatusSnapshot(isLogin = true, vipStatus = 1, vipType = 2)
                    ),
                    VipAutoClaimPolicy.VipStatusResult.Ok(
                        VipAutoClaimPolicy.VipStatusSnapshot(isLogin = true, vipStatus = 1, vipType = 1)
                    )
                )
            ),
            privilegeResult = VipAutoClaimPolicy.PrivilegeMyResult.Ok(
                VipAutoClaimPolicy.PrivilegeSnapshot(
                    isVipActive = true,
                    vipType = 1,
                    bcoinState = null,
                    bcoinPeriodEndMs = 0L,
                    experienceState = VipAutoClaimPolicy.PRIVILEGE_STATE_CLAIMABLE
                )
            )
        )
        val toasts = mutableListOf<String>()
        val executor = RecordingScheduledExecutor()
        val nonVipCoord = VipAutoClaimCoordinator(
            context = null,
            config = VipAutoClaimConfig(
                experienceEnabled = true,
                bcoinEnabled = true,
                accessKeyAuthorized = true,
                customAccessKey = ""
            ),
            credentials = credentials,
            transport = transport,
            storage = storage,
            clock = { now },
            executorFactory = { executor },
            toastNotifier = { toasts += it },
            toastStringsProvider = { VipAutoClaimToastStrings.resolve(null, "zh-CN") }
        )

        // First startup check: nav confirms non-VIP -> zero privilege/claim calls, zero Toast
        assertEquals("not_vip", nonVipCoord.runOnce())
        assertEquals(1, transport.vipStatusCalls)
        assertEquals(0, transport.privilegeCalls)
        assertEquals(0, transport.bcoinCalls)
        assertEquals(0, transport.expCalls)
        assertTrue(toasts.isEmpty())

        // 8 hours later on the SAME Beijing day (16:00 UTC+8): cached non-VIP short-circuits with zero network calls
        now += 8 * 60 * 60_000L
        nonVipCoord.onForegroundActivityResumed()
        assertTrue(executor.scheduledDelays.isEmpty())
        assertEquals("not_vip_today", nonVipCoord.runOnce())
        assertEquals(1, transport.vipStatusCalls)
        assertEquals(0, transport.privilegeCalls)
        assertTrue(toasts.isEmpty())

        // Switching to another account on the same day is NOT blocked by account A's non-VIP cache
        currentKey = accountB
        assertEquals("bcoin:ineligible,exp:claimed", nonVipCoord.runOnce())
        assertEquals(2, transport.vipStatusCalls)
        assertEquals(1, transport.privilegeCalls)
        assertEquals(1, transport.expCalls)
        assertEquals(listOf("已自动领取大会员经验"), toasts)

        // Crossing Beijing midnight (next day 00:10 UTC+8): account A re-checks and claims after upgrading to VIP
        currentKey = accountA
        now = Instant.parse("2026-12-14T16:10:00Z").toEpochMilli()
        assertEquals("bcoin:ineligible,exp:claimed", nonVipCoord.runOnce())
        assertEquals(3, transport.vipStatusCalls)
        assertEquals(2, transport.expCalls)
        assertEquals(2, toasts.size)

        val incognitoCoord = VipAutoClaimCoordinator(
            context = null,
            config = VipAutoClaimConfig(
                experienceEnabled = true,
                bcoinEnabled = true,
                accessKeyAuthorized = true,
                customAccessKey = "0123456789abcdef0123456789abcdef",
                incognitoEnabled = true
            ),
            credentials = FakeCredentials(currentAccountShouldThrow = true),
            transport = FakeTransport(),
            storage = InMemoryClaimStorage(),
            clock = { now },
            toastNotifier = { toasts += it }
        )
        assertEquals("incognito_blocked", incognitoCoord.runOnce())
        assertEquals(2, toasts.size)
    }

    @Test
    fun `custom access key performs independent VIP verification without reading host account`() {
        var now = Instant.parse("2026-12-14T04:00:00Z").toEpochMilli()
        val storage = InMemoryClaimStorage()
        val credentials = FakeCredentials(currentAccountShouldThrow = true)
        val transport = FakeTransport(
            ssoResult = VipSsoExchangeResult.Ready(VipAutoClaimPolicy.WebSessionCookies("custom_s", "custom_c")),
            vipStatusResult = VipAutoClaimPolicy.VipStatusResult.Ok(
                VipAutoClaimPolicy.VipStatusSnapshot(isLogin = true, vipStatus = 0, vipType = 2) // expired VIP
            )
        )
        val toasts = mutableListOf<String>()
        val coordinator = VipAutoClaimCoordinator(
            context = null,
            config = VipAutoClaimConfig(
                experienceEnabled = true,
                bcoinEnabled = true,
                accessKeyAuthorized = false,
                customAccessKey = "abcdef0123456789abcdef0123456789"
            ),
            credentials = credentials,
            transport = transport,
            storage = storage,
            clock = { now },
            toastNotifier = { toasts += it },
            toastStringsProvider = { VipAutoClaimToastStrings.resolve(null, "zh-CN") }
        )

        assertEquals("not_vip", coordinator.runOnce())
        assertEquals(0, credentials.currentReadCalls)
        assertEquals(1, transport.ssoCalls)
        assertEquals(1, transport.vipStatusCalls)
        assertEquals(0, transport.privilegeCalls)
        assertEquals(0, transport.bcoinCalls)
        assertEquals(0, transport.expCalls)
        assertTrue(toasts.isEmpty())

        // Second launch same day: short-circuits before SSO too (zero network calls)
        now += 2 * 60 * 60_000L
        assertEquals("not_vip_today", coordinator.runOnce())
        assertEquals(1, transport.ssoCalls)
        assertEquals(1, transport.vipStatusCalls)
        assertTrue(toasts.isEmpty())
    }

    @Test
    fun `toast fires only for actual claim outcomes and stays silent for already-claimed or failures`() {
        val now = Instant.parse("2026-12-14T04:00:00Z").toEpochMilli()
        val creds = FakeCredentials(
            currentResult = HostCurrentAccountResult.Ready(
                accessKey = "33334444555566667777888899990000",
                localCookies = VipAutoClaimPolicy.WebSessionCookies("s", "c")
            )
        )

        // 1. B-coin only claimed (experience already claimed)
        val bcoinOnlyToasts = mutableListOf<String>()
        val bcoinOnlyCoord = VipAutoClaimCoordinator(
            context = null,
            config = VipAutoClaimConfig(experienceEnabled = true, bcoinEnabled = true, accessKeyAuthorized = true, customAccessKey = ""),
            credentials = creds,
            transport = FakeTransport(
                privilegeResult = VipAutoClaimPolicy.PrivilegeMyResult.Ok(
                    VipAutoClaimPolicy.PrivilegeSnapshot(
                        isVipActive = true,
                        vipType = 2,
                        bcoinState = VipAutoClaimPolicy.PRIVILEGE_STATE_CLAIMABLE,
                        bcoinPeriodEndMs = now + 5 * 86_400_000L,
                        experienceState = VipAutoClaimPolicy.PRIVILEGE_STATE_CLAIMED
                    )
                )
            ),
            storage = InMemoryClaimStorage(),
            clock = { now },
            toastNotifier = { bcoinOnlyToasts += it },
            toastStringsProvider = { VipAutoClaimToastStrings.resolve(null, "zh-CN") }
        )
        assertEquals("bcoin:claimed,exp:already", bcoinOnlyCoord.runOnce())
        assertEquals(listOf("已自动领取B币券"), bcoinOnlyToasts)

        // 2. Both already claimed via privilege/my state == 1 -> zero Toast
        val alreadyStateToasts = mutableListOf<String>()
        val alreadyStateCoord = VipAutoClaimCoordinator(
            context = null,
            config = VipAutoClaimConfig(experienceEnabled = true, bcoinEnabled = true, accessKeyAuthorized = true, customAccessKey = ""),
            credentials = creds,
            transport = FakeTransport(
                privilegeResult = VipAutoClaimPolicy.PrivilegeMyResult.Ok(
                    VipAutoClaimPolicy.PrivilegeSnapshot(
                        isVipActive = true,
                        vipType = 2,
                        bcoinState = VipAutoClaimPolicy.PRIVILEGE_STATE_CLAIMED,
                        bcoinPeriodEndMs = now + 5 * 86_400_000L,
                        experienceState = VipAutoClaimPolicy.PRIVILEGE_STATE_CLAIMED
                    )
                )
            ),
            storage = InMemoryClaimStorage(),
            clock = { now },
            toastNotifier = { alreadyStateToasts += it },
            toastStringsProvider = { VipAutoClaimToastStrings.resolve(null, "zh-CN") }
        )
        assertEquals("bcoin:already,exp:already", alreadyStateCoord.runOnce())
        assertTrue(alreadyStateToasts.isEmpty())

        // 3. Server returns AlreadyClaimed (69801 / 69198) -> zero Toast
        val alreadyPostToasts = mutableListOf<String>()
        val alreadyPostCoord = VipAutoClaimCoordinator(
            context = null,
            config = VipAutoClaimConfig(experienceEnabled = true, bcoinEnabled = true, accessKeyAuthorized = true, customAccessKey = ""),
            credentials = creds,
            transport = FakeTransport(
                privilegeResult = VipAutoClaimPolicy.PrivilegeMyResult.Ok(
                    VipAutoClaimPolicy.PrivilegeSnapshot(
                        isVipActive = true,
                        vipType = 2,
                        bcoinState = VipAutoClaimPolicy.PRIVILEGE_STATE_CLAIMABLE,
                        bcoinPeriodEndMs = 0L,
                        experienceState = VipAutoClaimPolicy.PRIVILEGE_STATE_CLAIMABLE
                    )
                ),
                bcoinResult = VipAutoClaimPolicy.ClaimActionResult.AlreadyClaimed,
                expResult = VipAutoClaimPolicy.ClaimActionResult.AlreadyClaimed
            ),
            storage = InMemoryClaimStorage(),
            clock = { now },
            toastNotifier = { alreadyPostToasts += it },
            toastStringsProvider = { VipAutoClaimToastStrings.resolve(null, "zh-CN") }
        )
        assertEquals("bcoin:already,exp:already", alreadyPostCoord.runOnce())
        assertTrue(alreadyPostToasts.isEmpty())

        // 4. Claim failure (network / rate limit) -> zero Toast
        val failedToasts = mutableListOf<String>()
        val failedCoord = VipAutoClaimCoordinator(
            context = null,
            config = VipAutoClaimConfig(experienceEnabled = true, bcoinEnabled = true, accessKeyAuthorized = true, customAccessKey = ""),
            credentials = creds,
            transport = FakeTransport(
                privilegeResult = VipAutoClaimPolicy.PrivilegeMyResult.Ok(
                    VipAutoClaimPolicy.PrivilegeSnapshot(
                        isVipActive = true,
                        vipType = 2,
                        bcoinState = VipAutoClaimPolicy.PRIVILEGE_STATE_CLAIMABLE,
                        bcoinPeriodEndMs = 0L,
                        experienceState = VipAutoClaimPolicy.PRIVILEGE_STATE_CLAIMABLE
                    )
                ),
                bcoinResult = VipAutoClaimPolicy.ClaimActionResult.RateLimited,
                expResult = VipAutoClaimPolicy.ClaimActionResult.NetworkError("timeout")
            ),
            storage = InMemoryClaimStorage(),
            clock = { now },
            toastNotifier = { failedToasts += it },
            toastStringsProvider = { VipAutoClaimToastStrings.resolve(null, "zh-CN") }
        )
        assertEquals("bcoin:rate_limited,exp:timeout", failedCoord.runOnce())
        assertTrue(failedToasts.isEmpty())

        // 5. Toast exception is safely swallowed without breaking claim result or persistence
        val throwingStorage = InMemoryClaimStorage()
        val throwingCoord = VipAutoClaimCoordinator(
            context = null,
            config = VipAutoClaimConfig(experienceEnabled = true, bcoinEnabled = false, accessKeyAuthorized = true, customAccessKey = ""),
            credentials = creds,
            transport = FakeTransport(
                privilegeResult = VipAutoClaimPolicy.PrivilegeMyResult.Ok(
                    VipAutoClaimPolicy.PrivilegeSnapshot(
                        isVipActive = true,
                        vipType = 1,
                        bcoinState = null,
                        bcoinPeriodEndMs = 0L,
                        experienceState = VipAutoClaimPolicy.PRIVILEGE_STATE_CLAIMABLE
                    )
                )
            ),
            storage = throwingStorage,
            clock = { now },
            toastNotifier = { throw IllegalStateException("toast unavailable") },
            toastStringsProvider = { VipAutoClaimToastStrings.resolve(null, "zh-CN") }
        )
        assertEquals("exp:claimed", throwingCoord.runOnce())
        assertEquals(1, throwingStorage.records.size)
    }

    @Test
    fun `monthly vip bcoin ineligibility does not block daily experience watch retry`() {
        var now = Instant.parse("2026-12-14T04:00:00Z").toEpochMilli()
        val storage = InMemoryClaimStorage()
        val credentials = FakeCredentials(
            currentResult = HostCurrentAccountResult.Ready(
                accessKey = "22223333444455556666777788889999",
                localCookies = VipAutoClaimPolicy.WebSessionCookies("s", "c")
            )
        )
        val transport = FakeTransport(
            privilegeSequence = ArrayDeque(
                listOf(
                    VipAutoClaimPolicy.PrivilegeMyResult.Ok(
                        VipAutoClaimPolicy.PrivilegeSnapshot(
                            isVipActive = true,
                            vipType = 1,
                            bcoinState = null,
                            bcoinPeriodEndMs = 0L,
                            experienceState = VipAutoClaimPolicy.PRIVILEGE_STATE_INCOMPLETE
                        )
                    ),
                    VipAutoClaimPolicy.PrivilegeMyResult.Ok(
                        VipAutoClaimPolicy.PrivilegeSnapshot(
                            isVipActive = true,
                            vipType = 1,
                            bcoinState = null,
                            bcoinPeriodEndMs = 0L,
                            experienceState = VipAutoClaimPolicy.PRIVILEGE_STATE_CLAIMABLE
                        )
                    )
                )
            )
        )
        val coordinator = VipAutoClaimCoordinator(
            context = null,
            config = VipAutoClaimConfig(
                experienceEnabled = true,
                bcoinEnabled = true,
                accessKeyAuthorized = true,
                customAccessKey = ""
            ),
            credentials = credentials,
            transport = transport,
            storage = storage,
            clock = { now }
        )

        assertEquals("bcoin:ineligible,exp:awaiting_watch", coordinator.runOnce())
        assertEquals(0, transport.bcoinCalls)
        assertEquals(0, transport.expCalls)

        // 10 min later (well before B-coin's next-day boundary), experience retries and claims cleanly
        now += VipAutoClaimPolicy.WATCH_TASK_RETRY_MS
        assertEquals("exp:claimed", coordinator.runOnce())
        assertEquals(0, transport.bcoinCalls)
        assertEquals(1, transport.expCalls)

        // 7 hours later on the same Beijing day: monthly VIP does not re-probe B-coin coupon
        now += 7 * 60 * 60_000L
        assertEquals("cooldown", coordinator.runOnce())
        assertEquals(2, transport.vipStatusCalls)
        assertEquals(2, transport.privilegeCalls)
    }

    @Test
    fun `transient failures allow bounded foreground retry after backoff while terminal states stay silent`() {
        var now = Instant.parse("2026-12-14T04:00:00Z").toEpochMilli()
        val storage = InMemoryClaimStorage()
        var loggedIn = false
        val credentials = object : VipHostCredentialAccess {
            override val canReadCurrentAccount: Boolean = true
            override val canReadLocalCookies: Boolean = true
            override val canSignSsoQuery: Boolean = true
            override fun readCurrentAccount(context: Context?, authorized: Boolean, nowMs: Long): HostCurrentAccountResult =
                if (!loggedIn) HostCurrentAccountResult.NotLoggedIn
                else HostCurrentAccountResult.Ready(
                    accessKey = "99998888777766665555444433332222",
                    localCookies = VipAutoClaimPolicy.WebSessionCookies("s_ok", "c_ok")
                )

            override fun signSsoQuery(accessKey: String, nowMs: Long): String = "access_key=$accessKey&sign=fake"
        }
        val transport = FakeTransport(
            vipStatusSequence = ArrayDeque(
                listOf(
                    VipAutoClaimPolicy.VipStatusResult.Error("-500"),
                    VipAutoClaimPolicy.VipStatusResult.Ok(
                        VipAutoClaimPolicy.VipStatusSnapshot(isLogin = true, vipStatus = 1, vipType = 2)
                    )
                )
            ),
            privilegeResult = VipAutoClaimPolicy.PrivilegeMyResult.Ok(
                VipAutoClaimPolicy.PrivilegeSnapshot(
                    isVipActive = true,
                    vipType = 2,
                    bcoinState = VipAutoClaimPolicy.PRIVILEGE_STATE_CLAIMED,
                    bcoinPeriodEndMs = now + 5 * 86_400_000L,
                    experienceState = VipAutoClaimPolicy.PRIVILEGE_STATE_CLAIMABLE
                )
            )
        )
        val executor = RecordingScheduledExecutor()
        val toasts = mutableListOf<String>()
        val coordinator = VipAutoClaimCoordinator(
            context = null,
            config = VipAutoClaimConfig(
                experienceEnabled = true,
                bcoinEnabled = true,
                accessKeyAuthorized = true,
                customAccessKey = ""
            ),
            credentials = credentials,
            transport = transport,
            storage = storage,
            clock = { now },
            executorFactory = { executor },
            toastNotifier = { toasts += it },
            toastStringsProvider = { VipAutoClaimToastStrings.resolve(null, "zh-CN") }
        )

        // 1. NotLoggedIn sets bounded backoff and allows foreground retry after backoff elapses.
        assertEquals("not_logged_in", coordinator.runOnce())
        now += 60_000L
        coordinator.onForegroundActivityResumed()
        assertTrue("must not retry before MIN_RETRY_INTERVAL_MS", executor.scheduledDelays.isEmpty())

        loggedIn = true
        now += VipAutoClaimPolicy.MIN_RETRY_INTERVAL_MS
        coordinator.onForegroundActivityResumed()
        assertEquals(1, executor.scheduledDelays.size)
        executor.runLast() // hits VipStatusResult.Error(-500) -> bounded backoff
        assertEquals(1, transport.vipStatusCalls)
        assertTrue(toasts.isEmpty())

        // 2. Network/server error during nav check enforces MIN_RETRY_INTERVAL_MS before next foreground retry.
        now += 60_000L
        coordinator.onForegroundActivityResumed()
        assertEquals(1, executor.scheduledDelays.size)

        now += VipAutoClaimPolicy.MIN_RETRY_INTERVAL_MS
        coordinator.onForegroundActivityResumed()
        assertEquals(2, executor.scheduledDelays.size)
        executor.runLast() // succeeds and claims experience
        assertEquals(2, transport.vipStatusCalls)
        assertEquals(1, transport.expCalls)
        assertEquals(listOf("已自动领取大会员经验"), toasts)

        // 3. Once satisfied for the current period, foreground resumes stay silent.
        now += 60 * 60_000L
        coordinator.onForegroundActivityResumed()
        assertEquals(2, executor.scheduledDelays.size)
    }

    @Test
    fun `host credential reader resolves BiliAccounts and LibBili and enforces authorization gate`() {
        val reader = VipHostCredentialReader.resolve(BiliAccounts::class.java.classLoader!!)
        assertTrue(reader.canReadCurrentAccount)
        assertTrue(reader.canSignSsoQuery)

        BiliAccounts.current = object : AccessToken {
            override fun getAccessKey(): String = "0123456789abcdef0123456789abcdef"
            override fun isValid(): Boolean = true
            override fun isExpired(): Boolean = false
        }
        // Unauthorized must fail closed without touching BiliAccounts
        assertEquals(
            HostCurrentAccountResult.NotAuthorized,
            reader.readCurrentAccount(context = null, authorized = false, nowMs = 1_700_000_000_000L)
        )
        val ready = reader.readCurrentAccount(context = null, authorized = true, nowMs = 1_700_000_000_000L)
            as HostCurrentAccountResult.Ready
        assertEquals("0123456789abcdef0123456789abcdef", ready.accessKey)

        val signed = reader.signSsoQuery("0123456789abcdef0123456789abcdef", 1_700_000_000_000L)
        assertFalse(signed.isNullOrBlank())
        assertTrue(signed!!.contains("access_key=0123456789abcdef0123456789abcdef"))
        assertTrue(signed.contains("sign=fixture"))
    }

    private class InMemoryClaimStorage : VipClaimStateStorage {
        val records = linkedMapOf<String, VipAutoClaimPolicy.AccountClaimRecord>()
        override fun read(bucket: String): VipAutoClaimPolicy.AccountClaimRecord =
            records[bucket] ?: VipAutoClaimPolicy.AccountClaimRecord()

        override fun write(bucket: String, record: VipAutoClaimPolicy.AccountClaimRecord) {
            records[bucket] = record
        }
    }

    private class FakeCredentials(
        private val currentResult: HostCurrentAccountResult = HostCurrentAccountResult.NotLoggedIn,
        private val currentAccountShouldThrow: Boolean = false
    ) : VipHostCredentialAccess {
        var currentReadCalls = 0
        var signCalls = 0
        override val canReadCurrentAccount: Boolean = true
        override val canReadLocalCookies: Boolean = true
        override val canSignSsoQuery: Boolean = true

        override fun readCurrentAccount(context: Context?, authorized: Boolean, nowMs: Long): HostCurrentAccountResult {
            check(!currentAccountShouldThrow) { "custom access_key mode must never read host BiliAccounts" }
            currentReadCalls++
            return if (!authorized) HostCurrentAccountResult.NotAuthorized else currentResult
        }

        override fun signSsoQuery(accessKey: String, nowMs: Long): String {
            signCalls++
            return "access_key=$accessKey&ts=${nowMs / 1000L}&sign=fake"
        }
    }

    private class FakeTransport(
        private val ssoResult: VipSsoExchangeResult = VipSsoExchangeResult.AuthFailed,
        private val vipStatusResult: VipAutoClaimPolicy.VipStatusResult = VipAutoClaimPolicy.VipStatusResult.Ok(
            VipAutoClaimPolicy.VipStatusSnapshot(isLogin = true, vipStatus = 1, vipType = 2)
        ),
        private val vipStatusSequence: ArrayDeque<VipAutoClaimPolicy.VipStatusResult>? = null,
        private val privilegeResult: VipAutoClaimPolicy.PrivilegeMyResult = VipAutoClaimPolicy.PrivilegeMyResult.AuthFailed,
        private val privilegeSequence: ArrayDeque<VipAutoClaimPolicy.PrivilegeMyResult>? = null,
        private val expResult: VipAutoClaimPolicy.ClaimActionResult = VipAutoClaimPolicy.ClaimActionResult.Claimed,
        private val bcoinResult: VipAutoClaimPolicy.ClaimActionResult = VipAutoClaimPolicy.ClaimActionResult.Claimed
    ) : VipAutoClaimTransport {
        var ssoCalls = 0
        var vipStatusCalls = 0
        var privilegeCalls = 0
        var expCalls = 0
        var bcoinCalls = 0
        var lastExpCookie: VipAutoClaimPolicy.WebSessionCookies? = null

        override fun exchangeAccessKeyForCookies(signedQuery: String): VipSsoExchangeResult {
            ssoCalls++
            return ssoResult
        }

        override fun fetchVipStatus(cookies: VipAutoClaimPolicy.WebSessionCookies): VipAutoClaimPolicy.VipStatusResult {
            vipStatusCalls++
            return vipStatusSequence?.removeFirstOrNull() ?: vipStatusResult
        }

        override fun fetchMyPrivileges(cookies: VipAutoClaimPolicy.WebSessionCookies): VipAutoClaimPolicy.PrivilegeMyResult {
            privilegeCalls++
            return privilegeSequence?.removeFirstOrNull() ?: privilegeResult
        }

        override fun claimExperience(cookies: VipAutoClaimPolicy.WebSessionCookies): VipAutoClaimPolicy.ClaimActionResult {
            expCalls++
            lastExpCookie = cookies
            return expResult
        }

        override fun claimBcoin(cookies: VipAutoClaimPolicy.WebSessionCookies): VipAutoClaimPolicy.ClaimActionResult {
            bcoinCalls++
            return bcoinResult
        }
    }

    private class RecordingScheduledExecutor : ScheduledThreadPoolExecutor(1) {
        val scheduledDelays = mutableListOf<Long>()
        private var lastCommand: Runnable? = null

        fun runLast() {
            val cmd = checkNotNull(lastCommand) { "expected a scheduled command" }
            lastCommand = null
            cmd.run()
        }

        override fun schedule(command: Runnable, delay: Long, unit: TimeUnit): ScheduledFuture<*> {
            scheduledDelays += unit.toMillis(delay)
            lastCommand = command
            return object : ScheduledFuture<Any?> {
                override fun getDelay(u: TimeUnit): Long = 0L
                override fun compareTo(other: Delayed): Int = 0
                override fun cancel(mayInterruptIfRunning: Boolean): Boolean = false
                override fun isCancelled(): Boolean = false
                override fun isDone(): Boolean = true
                override fun get(): Any? = null
                override fun get(timeout: Long, u: TimeUnit): Any? = null
            }
        }
    }
}

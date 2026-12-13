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
            onStage = { cap, stage -> stages += cap to stage }
        )

        val first = coordinator.runOnce()
        assertEquals("bcoin:claimed,exp:claimed", first)
        assertEquals(0, credentials.currentReadCalls)
        assertEquals(1, credentials.signCalls)
        assertEquals(1, transport.ssoCalls)
        assertEquals(1, transport.privilegeCalls)
        assertEquals(1, transport.bcoinCalls)
        assertEquals(1, transport.expCalls)
        assertTrue((VipAutoClaimFeatureInstaller.CAPABILITY_EXPERIENCE to FeatureRuntimeStage.APPLIED) in stages)
        assertTrue((VipAutoClaimFeatureInstaller.CAPABILITY_BCOIN to FeatureRuntimeStage.APPLIED) in stages)
        // Stored keys must never contain raw access_key
        assertTrue(storage.records.keys.none { it.contains(rawCustomKey) })

        // Second run same day: zero HTTP calls
        now += 60 * 60_000L
        assertEquals("already_satisfied", coordinator.runOnce())
        assertEquals(1, transport.ssoCalls)
        assertEquals(1, transport.privilegeCalls)
        assertEquals(1, transport.bcoinCalls)
        assertEquals(1, transport.expCalls)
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
            privilegeSequence = ArrayDeque(
                listOf(
                    VipAutoClaimPolicy.PrivilegeMyResult.AuthFailed,
                    VipAutoClaimPolicy.PrivilegeMyResult.Ok(
                        VipAutoClaimPolicy.PrivilegeSnapshot(
                            isVipActive = true,
                            vipType = 2,
                            bcoinState = 1,
                            bcoinPeriodEndMs = 0L,
                            experienceState = 0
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

        val result = coordinator.runOnce()
        assertEquals("bcoin:already,exp:claimed", result)
        assertEquals(1, credentials.currentReadCalls)
        assertEquals(1, transport.ssoCalls)
        assertEquals(2, transport.privilegeCalls)
        assertEquals(0, transport.bcoinCalls)
        assertEquals(1, transport.expCalls)
        assertEquals("fresh_c", transport.lastExpCookie?.biliJct)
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
            clock = { now }
        )

        assertEquals("exp:awaiting_watch", coordinator.runOnce())
        assertEquals(0, transport.expCalls)

        // Immediately retrying is blocked by cooldown
        now += 60_000L
        assertEquals("cooldown", coordinator.runOnce())
        assertEquals(1, transport.privilegeCalls)

        // After cooldown elapses and user watched a video, experience is claimed cleanly
        now += VipAutoClaimPolicy.WATCH_TASK_RETRY_MS
        assertEquals("exp:claimed", coordinator.runOnce())
        assertEquals(1, transport.expCalls)
    }

    @Test
    fun `non-vip skips all claim POSTs and incognito blocks all network traffic`() {
        val now = Instant.parse("2026-12-14T04:00:00Z").toEpochMilli()
        val storage = InMemoryClaimStorage()
        val credentials = FakeCredentials(
            currentResult = HostCurrentAccountResult.Ready(
                accessKey = "aaaa1111bbbb2222cccc3333dddd4444",
                localCookies = VipAutoClaimPolicy.WebSessionCookies("s", "c")
            )
        )
        val transport = FakeTransport(
            privilegeResult = VipAutoClaimPolicy.PrivilegeMyResult.Ok(
                VipAutoClaimPolicy.PrivilegeSnapshot(
                    isVipActive = false,
                    vipType = 0,
                    bcoinState = null,
                    bcoinPeriodEndMs = 0L,
                    experienceState = null
                )
            )
        )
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
            clock = { now }
        )
        assertEquals("not_vip", nonVipCoord.runOnce())
        assertEquals(0, transport.bcoinCalls)
        assertEquals(0, transport.expCalls)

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
            clock = { now }
        )
        assertEquals("incognito_blocked", incognitoCoord.runOnce())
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

        // 10 min later (well before B-coin's 6h cooldown), experience retries and claims cleanly
        now += VipAutoClaimPolicy.WATCH_TASK_RETRY_MS
        assertEquals("exp:claimed", coordinator.runOnce())
        assertEquals(0, transport.bcoinCalls)
        assertEquals(1, transport.expCalls)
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
        private val privilegeResult: VipAutoClaimPolicy.PrivilegeMyResult = VipAutoClaimPolicy.PrivilegeMyResult.AuthFailed,
        private val privilegeSequence: ArrayDeque<VipAutoClaimPolicy.PrivilegeMyResult>? = null,
        private val expResult: VipAutoClaimPolicy.ClaimActionResult = VipAutoClaimPolicy.ClaimActionResult.Claimed,
        private val bcoinResult: VipAutoClaimPolicy.ClaimActionResult = VipAutoClaimPolicy.ClaimActionResult.Claimed
    ) : VipAutoClaimTransport {
        var ssoCalls = 0
        var privilegeCalls = 0
        var expCalls = 0
        var bcoinCalls = 0
        var lastExpCookie: VipAutoClaimPolicy.WebSessionCookies? = null

        override fun exchangeAccessKeyForCookies(signedQuery: String): VipSsoExchangeResult {
            ssoCalls++
            return ssoResult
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
}

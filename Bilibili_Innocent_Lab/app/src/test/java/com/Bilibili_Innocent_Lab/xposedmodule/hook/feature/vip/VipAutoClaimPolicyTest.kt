// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.vip

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.time.Instant

class VipAutoClaimPolicyTest {

    @Test
    fun `custom access key validation trims valid keys and rejects malformed inputs`() {
        assertEquals(
            VipAutoClaimPolicy.CustomAccessKeyValidation.Empty,
            VipAutoClaimPolicy.validateCustomAccessKeyInput("   ")
        )
        assertEquals(
            VipAutoClaimPolicy.CustomAccessKeyValidation.Valid("0123456789abcdef0123456789abcdef"),
            VipAutoClaimPolicy.validateCustomAccessKeyInput("  0123456789abcdef0123456789abcdef \n")
        )
        assertEquals(
            VipAutoClaimPolicy.CustomAccessKeyValidation.Valid("AbC_123.456-7890"),
            VipAutoClaimPolicy.validateCustomAccessKeyInput("AbC_123.456-7890")
        )
        assertEquals(
            VipAutoClaimPolicy.CustomAccessKeyValidation.InvalidLength,
            VipAutoClaimPolicy.validateCustomAccessKeyInput("short_key_123")
        )
        assertEquals(
            VipAutoClaimPolicy.CustomAccessKeyValidation.InvalidLength,
            VipAutoClaimPolicy.validateCustomAccessKeyInput("a".repeat(VipAutoClaimPolicy.CUSTOM_ACCESS_KEY_MAX_LENGTH + 1))
        )
        assertEquals(
            VipAutoClaimPolicy.CustomAccessKeyValidation.InvalidCharacters,
            VipAutoClaimPolicy.validateCustomAccessKeyInput("0123456789abcdef&evil=1")
        )
        assertEquals(
            VipAutoClaimPolicy.CustomAccessKeyValidation.InvalidCharacters,
            VipAutoClaimPolicy.validateCustomAccessKeyInput("0123456789abcdef 12345")
        )
        assertEquals("", VipAutoClaimPolicy.sanitizeCustomAccessKey("bad key\r\nX-Inject: 1"))
    }

    @Test
    fun `credential source prioritizes custom key, enforces incognito and no-login boundaries`() {
        val validKey = "0123456789abcdef0123456789abcdef"
        assertEquals(
            VipAutoClaimPolicy.CredentialSource.CUSTOM_ACCESS_KEY,
            VipAutoClaimPolicy.resolveCredentialSource(validKey, accessKeyAuthorized = false)
        )
        assertEquals(
            VipAutoClaimPolicy.CredentialSource.CUSTOM_ACCESS_KEY,
            VipAutoClaimPolicy.resolveCredentialSource(validKey, accessKeyAuthorized = true, noLoginEnabled = true)
        )
        assertEquals(
            VipAutoClaimPolicy.CredentialSource.CURRENT_ACCOUNT,
            VipAutoClaimPolicy.resolveCredentialSource("", accessKeyAuthorized = true)
        )
        assertEquals(
            VipAutoClaimPolicy.CredentialSource.UNAVAILABLE,
            VipAutoClaimPolicy.resolveCredentialSource("", accessKeyAuthorized = false)
        )
        assertEquals(
            VipAutoClaimPolicy.CredentialSource.UNAVAILABLE,
            VipAutoClaimPolicy.resolveCredentialSource("", accessKeyAuthorized = true, noLoginEnabled = true)
        )
        assertEquals(
            VipAutoClaimPolicy.CredentialSource.UNAVAILABLE,
            VipAutoClaimPolicy.resolveCredentialSource(validKey, accessKeyAuthorized = true, incognitoEnabled = true)
        )
    }

    @Test
    fun `beijing day and month keys roll over at UTC+8 midnight`() {
        val beforeMidnightUtc8 = Instant.parse("2026-12-31T15:59:59Z").toEpochMilli()
        val atMidnightUtc8 = Instant.parse("2026-12-31T16:00:00Z").toEpochMilli()

        assertEquals("20261231", VipAutoClaimPolicy.beijingDayKey(beforeMidnightUtc8))
        assertEquals("202612", VipAutoClaimPolicy.beijingMonthKey(beforeMidnightUtc8))
        assertEquals("20270101", VipAutoClaimPolicy.beijingDayKey(atMidnightUtc8))
        assertEquals("202701", VipAutoClaimPolicy.beijingMonthKey(atMidnightUtc8))
        assertEquals(atMidnightUtc8, VipAutoClaimPolicy.nextBeijingMidnightMs(beforeMidnightUtc8))
        assertEquals(atMidnightUtc8, VipAutoClaimPolicy.nextBeijingMonthStartMs(beforeMidnightUtc8))
        assertEquals(
            Instant.parse("2027-01-31T16:00:00Z").toEpochMilli(),
            VipAutoClaimPolicy.nextBeijingMonthStartMs(atMidnightUtc8)
        )
    }

    @Test
    fun `account bucket hashes identity irreversibly and separates host vs custom`() {
        val raw = "0123456789abcdef0123456789abcdef"
        val hostBucket = VipAutoClaimPolicy.accountBucket("host", raw)
        val customBucket = VipAutoClaimPolicy.accountBucket("custom", raw)
        assertTrue(hostBucket.startsWith("host_"))
        assertTrue(customBucket.startsWith("custom_"))
        assertNotEquals(hostBucket, customBucket)
        assertFalse(hostBucket.contains(raw))
        assertFalse(customBucket.contains(raw))
        assertEquals(hostBucket, VipAutoClaimPolicy.accountBucket("host", raw))
    }

    @Test
    fun `shouldSkipAttempt enforces period satisfaction, cooldown, and daily cap`() {
        val now = Instant.parse("2026-12-14T04:00:00Z").toEpochMilli()
        val today = VipAutoClaimPolicy.beijingDayKey(now)
        val month = VipAutoClaimPolicy.beijingMonthKey(now)

        assertNull(
            VipAutoClaimPolicy.shouldSkipAttempt(
                VipAutoClaimPolicy.AccountClaimRecord(),
                wantExperience = true,
                wantBcoin = true,
                nowMs = now
            )
        )
        assertEquals(
            VipAutoClaimPolicy.SkipReason.ALREADY_SATISFIED,
            VipAutoClaimPolicy.shouldSkipAttempt(
                VipAutoClaimPolicy.AccountClaimRecord(expClaimedDay = today, bcoinClaimedMonth = month),
                wantExperience = true,
                wantBcoin = true,
                nowMs = now
            )
        )
        assertEquals(
            VipAutoClaimPolicy.SkipReason.COOLDOWN,
            VipAutoClaimPolicy.shouldSkipAttempt(
                VipAutoClaimPolicy.AccountClaimRecord(globalBackoffUntilMs = now + 60_000L),
                wantExperience = true,
                wantBcoin = false,
                nowMs = now
            )
        )
        // Per-capability cooldown isolation: B-coin 6h backoff must NOT block experience retry
        assertNull(
            VipAutoClaimPolicy.shouldSkipAttempt(
                VipAutoClaimPolicy.AccountClaimRecord(
                    bcoinNextAllowedAtMs = now + VipAutoClaimPolicy.NON_VIP_BACKOFF_MS,
                    expNextAllowedAtMs = now - 1L
                ),
                wantExperience = true,
                wantBcoin = true,
                nowMs = now
            )
        )
        assertEquals(
            VipAutoClaimPolicy.SkipReason.DAILY_CAP_REACHED,
            VipAutoClaimPolicy.shouldSkipAttempt(
                VipAutoClaimPolicy.AccountClaimRecord(
                    attemptDay = today,
                    attemptCount = VipAutoClaimPolicy.MAX_ATTEMPTS_PER_DAY
                ),
                wantExperience = true,
                wantBcoin = false,
                nowMs = now
            )
        )
        // Next day resets daily cap cleanly
        val tomorrow = now + 24 * 60 * 60_000L
        assertNull(
            VipAutoClaimPolicy.shouldSkipAttempt(
                VipAutoClaimPolicy.AccountClaimRecord(
                    attemptDay = today,
                    attemptCount = VipAutoClaimPolicy.MAX_ATTEMPTS_PER_DAY
                ),
                wantExperience = true,
                wantBcoin = false,
                nowMs = tomorrow
            )
        )

        // Non-VIP cached for the current Beijing day short-circuits and resets across Beijing midnight
        val beforeMidnight = Instant.parse("2026-12-14T15:59:59Z").toEpochMilli()
        val afterMidnight = Instant.parse("2026-12-14T16:00:00Z").toEpochMilli()
        val nonVipRecord = VipAutoClaimPolicy.AccountClaimRecord(nonVipCheckedDay = today)
        assertEquals(
            VipAutoClaimPolicy.SkipReason.NON_VIP_TODAY,
            VipAutoClaimPolicy.shouldSkipAttempt(
                nonVipRecord,
                wantExperience = true,
                wantBcoin = true,
                nowMs = beforeMidnight
            )
        )
        assertFalse(VipAutoClaimPolicy.isExperienceDue(nonVipRecord, wantExperience = true, nowMs = beforeMidnight))
        assertFalse(VipAutoClaimPolicy.isBcoinDue(nonVipRecord, wantBcoin = true, nowMs = beforeMidnight))
        assertNull(
            VipAutoClaimPolicy.shouldSkipAttempt(
                nonVipRecord,
                wantExperience = true,
                wantBcoin = true,
                nowMs = afterMidnight
            )
        )
    }

    @Test
    fun `extractWebCookiesFromSetCookieHeaders handles valid, deleted, and hostile values`() {
        val cookies = VipAutoClaimPolicy.extractWebCookiesFromSetCookieHeaders(
            listOf(
                "DedeUserID=12345; Domain=.bilibili.com; Path=/",
                "SESSDATA=abc%2Cdef123; Domain=.bilibili.com; HttpOnly; Secure",
                "bili_jct=csrf_token_xyz; Domain=.bilibili.com; Path=/"
            )
        )
        assertNotNull(cookies)
        assertEquals("abc%2Cdef123", cookies!!.sessdata)
        assertEquals("csrf_token_xyz", cookies.biliJct)
        assertEquals("SESSDATA=abc%2Cdef123; bili_jct=csrf_token_xyz", cookies.cookieHeader())

        assertNull(
            VipAutoClaimPolicy.extractWebCookiesFromSetCookieHeaders(
                listOf("SESSDATA=deleted; Path=/", "bili_jct=csrf_token_xyz; Path=/")
            )
        )
        assertNull(
            VipAutoClaimPolicy.extractWebCookiesFromSetCookieHeaders(
                listOf("SESSDATA=bad\r\nvalue; Path=/", "bili_jct=csrf_token_xyz; Path=/")
            )
        )
    }

    @Test
    fun `parsePrivilegeMyResponse and parseClaimActionResponse classify Bilibili API payloads accurately`() {
        val annualJson = """
            {
              "code": 0,
              "data": {
                "is_vip": true,
                "vip_status": 1,
                "vip_type": 2,
                "list": [
                  {"type": 1, "state": 0, "vip_type": 2, "period_end_unix": 1798732799},
                  {"type": 9, "state": 2, "vip_type": 2}
                ]
              }
            }
        """.trimIndent()
        val parsed = VipAutoClaimPolicy.parsePrivilegeMyResponse(annualJson) as VipAutoClaimPolicy.PrivilegeMyResult.Ok
        assertTrue(parsed.snapshot.isVipActive)
        assertEquals(2, parsed.snapshot.vipType)
        assertEquals(0, parsed.snapshot.bcoinState)
        assertEquals(1798732799000L, parsed.snapshot.bcoinPeriodEndMs)
        assertEquals(2, parsed.snapshot.experienceState)

        val nonVip = VipAutoClaimPolicy.parsePrivilegeMyResponse(
            """{"code":0,"data":{"is_vip":false,"vip_status":0,"vip_type":0,"list":[]}}"""
        ) as VipAutoClaimPolicy.PrivilegeMyResult.Ok
        assertFalse(nonVip.snapshot.isVipActive)

        // Expired VIP with catalog items carrying required vip_type must still be treated as non-VIP
        val expiredVip = VipAutoClaimPolicy.parsePrivilegeMyResponse(
            """{"code":0,"data":{"is_vip":false,"vip_status":0,"vip_type":2,"list":[{"type":1,"state":0,"vip_type":2}]}}"""
        ) as VipAutoClaimPolicy.PrivilegeMyResult.Ok
        assertFalse(expiredVip.snapshot.isVipActive)

        assertEquals(
            VipAutoClaimPolicy.PrivilegeMyResult.AuthFailed,
            VipAutoClaimPolicy.parsePrivilegeMyResponse("""{"code":-101,"message":"not login"}""")
        )
        assertEquals(
            VipAutoClaimPolicy.PrivilegeMyResult.RateLimited,
            VipAutoClaimPolicy.parsePrivilegeMyResponse("""{"code":-412}""")
        )

        assertEquals(
            VipAutoClaimPolicy.ClaimActionResult.Claimed,
            VipAutoClaimPolicy.parseClaimActionResponse("""{"code":0,"data":{"is_grant":true}}""", VipAutoClaimPolicy.ClaimKind.EXPERIENCE)
        )
        assertEquals(
            VipAutoClaimPolicy.ClaimActionResult.AlreadyClaimed,
            VipAutoClaimPolicy.parseClaimActionResponse("""{"code":69198}""", VipAutoClaimPolicy.ClaimKind.EXPERIENCE)
        )
        assertEquals(
            VipAutoClaimPolicy.ClaimActionResult.RateLimited,
            VipAutoClaimPolicy.parseClaimActionResponse("""{"code":6034007}""", VipAutoClaimPolicy.ClaimKind.EXPERIENCE)
        )
        assertEquals(
            VipAutoClaimPolicy.ClaimActionResult.AlreadyClaimed,
            VipAutoClaimPolicy.parseClaimActionResponse("""{"code":69801}""", VipAutoClaimPolicy.ClaimKind.BCOIN)
        )
        assertEquals(
            VipAutoClaimPolicy.ClaimActionResult.RateLimited,
            VipAutoClaimPolicy.parseClaimActionResponse("""{"code":69800}""", VipAutoClaimPolicy.ClaimKind.BCOIN)
        )
        assertEquals(
            VipAutoClaimPolicy.ClaimActionResult.AuthFailed,
            VipAutoClaimPolicy.parseClaimActionResponse("""{"code":-111}""", VipAutoClaimPolicy.ClaimKind.BCOIN)
        )
    }

    @Test
    fun `parseNavVipStatusResponse classifies active vip, non-vip, expired vip, and errors accurately`() {
        val annual = VipAutoClaimPolicy.parseNavVipStatusResponse(
            """{"code":0,"data":{"isLogin":true,"vipStatus":1,"vipType":2}}"""
        ) as VipAutoClaimPolicy.VipStatusResult.Ok
        assertTrue(annual.status.isVipActive)
        assertEquals(2, annual.status.vipType)

        val monthly = VipAutoClaimPolicy.parseNavVipStatusResponse(
            """{"code":0,"data":{"isLogin":true,"vipStatus":1,"vipType":1}}"""
        ) as VipAutoClaimPolicy.VipStatusResult.Ok
        assertTrue(monthly.status.isVipActive)
        assertEquals(1, monthly.status.vipType)

        val nested = VipAutoClaimPolicy.parseNavVipStatusResponse(
            """{"code":0,"data":{"isLogin":true,"vip":{"status":1,"type":2}}}"""
        ) as VipAutoClaimPolicy.VipStatusResult.Ok
        assertTrue(nested.status.isVipActive)

        val nonVip = VipAutoClaimPolicy.parseNavVipStatusResponse(
            """{"code":0,"data":{"isLogin":true,"vipStatus":0,"vipType":0}}"""
        ) as VipAutoClaimPolicy.VipStatusResult.Ok
        assertFalse(nonVip.status.isVipActive)

        val expiredVip = VipAutoClaimPolicy.parseNavVipStatusResponse(
            """{"code":0,"data":{"isLogin":true,"vipStatus":0,"vipType":2}}"""
        ) as VipAutoClaimPolicy.VipStatusResult.Ok
        assertFalse(expiredVip.status.isVipActive)

        val zeroType = VipAutoClaimPolicy.parseNavVipStatusResponse(
            """{"code":0,"data":{"isLogin":true,"vipStatus":1,"vipType":0}}"""
        ) as VipAutoClaimPolicy.VipStatusResult.Ok
        assertFalse(zeroType.status.isVipActive)

        assertEquals(
            VipAutoClaimPolicy.VipStatusResult.AuthFailed,
            VipAutoClaimPolicy.parseNavVipStatusResponse("""{"code":0,"data":{"isLogin":false,"vipStatus":0,"vipType":0}}""")
        )
        assertEquals(
            VipAutoClaimPolicy.VipStatusResult.AuthFailed,
            VipAutoClaimPolicy.parseNavVipStatusResponse("""{"code":-101,"message":"not login"}""")
        )
        assertEquals(
            VipAutoClaimPolicy.VipStatusResult.RateLimited,
            VipAutoClaimPolicy.parseNavVipStatusResponse("""{"code":-412}""")
        )
        assertEquals(
            VipAutoClaimPolicy.VipStatusResult.Error("missing_vip_fields"),
            VipAutoClaimPolicy.parseNavVipStatusResponse("""{"code":0,"data":{"isLogin":true}}""")
        )
    }

    @Test
    fun `toast strings resolve localized zh-CN, zh-Hant, and en messages only when claimed`() {
        val zhCn = VipAutoClaimToastStrings.resolve(null, "zh-CN")
        assertNull(zhCn.messageFor(claimedExperience = false, claimedBcoin = false))
        assertEquals("已自动领取大会员经验", zhCn.messageFor(claimedExperience = true, claimedBcoin = false))
        assertEquals("已自动领取B币券", zhCn.messageFor(claimedExperience = false, claimedBcoin = true))
        assertEquals("已自动领取大会员经验与B币券", zhCn.messageFor(claimedExperience = true, claimedBcoin = true))

        val zhHant = VipAutoClaimToastStrings.resolve(null, "zh-Hant")
        assertEquals("已自動領取大會員經驗", zhHant.messageFor(claimedExperience = true, claimedBcoin = false))
        assertEquals("已自動領取B幣券", zhHant.messageFor(claimedExperience = false, claimedBcoin = true))
        assertEquals("已自動領取大會員經驗與B幣券", zhHant.messageFor(claimedExperience = true, claimedBcoin = true))

        val en = VipAutoClaimToastStrings.resolve(null, "en")
        assertNull(en.messageFor(claimedExperience = false, claimedBcoin = false))
        assertTrue(en.messageFor(claimedExperience = true, claimedBcoin = false)!!.contains("EXP"))
        assertTrue(en.messageFor(claimedExperience = false, claimedBcoin = true)!!.contains("B-Coin"))
        assertTrue(en.messageFor(claimedExperience = true, claimedBcoin = true)!!.contains("B-Coin"))
    }

    @Test
    fun `http client enforces strict HTTPS host allowlist, no redirects, bounded body, and sends exact forms`() {
        assertNull(VipAutoClaimHttpClient.verifiedUrl("http://api.bilibili.com/x/vip/privilege/my"))
        assertNull(VipAutoClaimHttpClient.verifiedUrl("https://evil.example.com/x/vip/privilege/my"))
        assertNull(VipAutoClaimHttpClient.verifiedUrl("https://api.bilibili.com:8443/x/vip/privilege/my"))
        assertNotNull(VipAutoClaimHttpClient.verifiedUrl("https://api.bilibili.com/x/web-interface/nav"))
        assertNotNull(VipAutoClaimHttpClient.verifiedUrl("https://api.bilibili.com/x/vip/privilege/my"))
        assertNotNull(VipAutoClaimHttpClient.verifiedUrl("https://passport.bilibili.com/api/login/sso?a=1"))

        assertNull(VipAutoClaimHttpClient.readBoundedStream(ByteArrayInputStream(ByteArray(VipAutoClaimHttpClient.MAX_RESPONSE_BYTES + 1)), VipAutoClaimHttpClient.MAX_RESPONSE_BYTES))

        val captured = mutableListOf<FakeHttpConnection>()
        val client = VipAutoClaimHttpClient { url ->
            val conn = when {
                url.path == VipAutoClaimHttpClient.PATH_SSO -> FakeHttpConnection(
                    url = url,
                    code = 302,
                    headers = mapOf(
                        "Set-Cookie" to listOf(
                            "SESSDATA=s_val; HttpOnly",
                            "bili_jct=csrf_val; Path=/"
                        )
                    )
                )

                url.path == VipAutoClaimHttpClient.PATH_WEB_NAV -> FakeHttpConnection(
                    url = url,
                    code = 200,
                    body = """{"code":0,"data":{"isLogin":true,"vipStatus":1,"vipType":2}}"""
                )

                url.path == VipAutoClaimHttpClient.PATH_PRIVILEGE_MY -> FakeHttpConnection(
                    url = url,
                    code = 200,
                    body = """{"code":0,"data":{"is_vip":true,"vip_status":1,"vip_type":2,"list":[{"type":1,"state":0},{"type":9,"state":0}]}}"""
                )

                else -> FakeHttpConnection(
                    url = url,
                    code = 200,
                    body = """{"code":0,"message":"0"}"""
                )
            }
            captured += conn
            conn
        }

        val sso = client.exchangeAccessKeyForCookies("?access_key=abc&sign=xyz") as VipSsoExchangeResult.Ready
        assertEquals("s_val", sso.cookies.sessdata)
        assertEquals("csrf_val", sso.cookies.biliJct)
        assertFalse(captured.last().instanceFollowRedirects)
        assertTrue(client.exchangeAccessKeyForCookies("access_key=abc#frag") is VipSsoExchangeResult.Error)
        assertTrue(client.exchangeAccessKeyForCookies("access_key=a b") is VipSsoExchangeResult.Error)

        val nav = client.fetchVipStatus(sso.cookies) as VipAutoClaimPolicy.VipStatusResult.Ok
        assertTrue(nav.status.isVipActive)
        assertEquals("SESSDATA=s_val; bili_jct=csrf_val", captured.last().getRequestProperty("Cookie"))

        val priv = client.fetchMyPrivileges(sso.cookies)
        assertTrue(priv is VipAutoClaimPolicy.PrivilegeMyResult.Ok)
        assertEquals("SESSDATA=s_val; bili_jct=csrf_val", captured.last().getRequestProperty("Cookie"))

        assertEquals(VipAutoClaimPolicy.ClaimActionResult.Claimed, client.claimExperience(sso.cookies))
        assertEquals("csrf=csrf_val", captured.last().writtenBody())

        assertEquals(VipAutoClaimPolicy.ClaimActionResult.Claimed, client.claimBcoin(sso.cookies))
        assertEquals("type=1&csrf=csrf_val", captured.last().writtenBody())
    }

    @Test
    fun `state store json codec round-trips and bounds bucket count`() {
        val many = (1..12).associate { i ->
            "host_bucket_$i" to VipAutoClaimPolicy.AccountClaimRecord(
                expClaimedDay = "20261214",
                bcoinClaimedMonth = "202612",
                nonVipCheckedDay = if (i % 2 == 0) "20261214" else "",
                updatedAtMs = i * 1000L
            )
        }
        val trimmed = SharedPreferencesVipClaimStateStorage.trimBuckets(many)
        assertEquals(VipAutoClaimPolicy.MAX_PERSISTED_BUCKETS, trimmed.size)
        assertTrue("host_bucket_12" in trimmed)
        assertFalse("host_bucket_1" in trimmed)

        val json = SharedPreferencesVipClaimStateStorage.encodeJson(trimmed)
        val decoded = SharedPreferencesVipClaimStateStorage.decodeJson(json)
        assertEquals(trimmed, decoded)
        assertTrue(SharedPreferencesVipClaimStateStorage.decodeJson("{not-json").isEmpty())
        val legacyDecoded = SharedPreferencesVipClaimStateStorage.decodeJson(
            """{"host_legacy":{"exp_day":"20261214","updated_at_ms":100}}"""
        )
        assertEquals("", legacyDecoded["host_legacy"]?.nonVipCheckedDay)
    }

    private class FakeHttpConnection(
        url: URL,
        private val code: Int,
        private val body: String = "",
        private val headers: Map<String, List<String>> = emptyMap()
    ) : HttpURLConnection(url) {
        private val out = ByteArrayOutputStream()
        override fun connect() = Unit
        override fun disconnect() = Unit
        override fun usingProxy(): Boolean = false
        override fun getResponseCode(): Int = code
        override fun getHeaderFields(): Map<String, List<String>> = headers
        override fun getInputStream(): InputStream = ByteArrayInputStream(body.toByteArray(Charsets.UTF_8))
        override fun getOutputStream(): OutputStream = out
        fun writtenBody(): String = out.toString(Charsets.UTF_8.name())
    }
}

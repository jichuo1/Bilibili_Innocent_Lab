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
    fun `http client enforces strict HTTPS host allowlist, no redirects, bounded body, and sends exact forms`() {
        assertNull(VipAutoClaimHttpClient.verifiedUrl("http://api.bilibili.com/x/vip/privilege/my"))
        assertNull(VipAutoClaimHttpClient.verifiedUrl("https://evil.example.com/x/vip/privilege/my"))
        assertNull(VipAutoClaimHttpClient.verifiedUrl("https://api.bilibili.com:8443/x/vip/privilege/my"))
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

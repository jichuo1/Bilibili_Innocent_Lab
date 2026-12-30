// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.bilab.plugin.comment.visibility

import com.bilab.plugin.api.model.PluginCapabilityAccessMode
import com.bilab.plugin.api.model.PluginPermission
import com.bilab.plugin.api.model.PluginProcessScope
import com.bilab.plugin.api.model.PluginTier
import com.bilab.plugin.api.spi.PluginCommentProbeCancellation
import com.bilab.plugin.api.spi.PluginCommentProbeFailure
import com.bilab.plugin.api.spi.PluginCommentProbeMode
import com.bilab.plugin.api.spi.PluginCommentProbeTarget
import com.bilab.plugin.api.spi.PluginCommentThreadHealth
import com.bilab.plugin.api.spi.PluginCommentVisibilityVerdict
import com.bilab.plugin.comment.visibility.evidence.MonotonicClock
import com.bilab.plugin.comment.visibility.evidence.ObservationFailureKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URL
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

class CommentVisibilityPluginTest {

    @Test
    fun entryManifestAndFactoryMatchPureDexContract() {
        val entry = CommentVisibilityPluginEntry()
        val manifest = entry.manifest
        assertEquals("com.bilab.plugin.comment.visibility", manifest.id)
        assertEquals(1, manifest.versionCode)
        assertEquals("1.0.0", manifest.versionName)
        assertEquals("评论可见性核验", manifest.displayName)
        assertEquals(PluginTier.SIGNED_CODE, manifest.tier)
        assertEquals(2, manifest.minApiLevel)
        assertEquals(2, manifest.maxApiLevel)
        assertEquals(setOf(PluginPermission.L1_CONTENT_FILTER), manifest.permissions)
        assertEquals(setOf(PluginProcessScope.MAIN), manifest.targetProcesses)
        assertEquals(1, manifest.requires.size)
        val req = manifest.requires.single()
        assertEquals("host.comment.visibility_evidence", req.capabilityId)
        assertEquals(PluginCapabilityAccessMode.OBSERVE, req.accessMode)
        assertFalse(req.optional)

        val client = CommentVisibilityPluginFactory().open(
            moduleVersion = "1.2.7",
            settings = mapOf(
                CommentVisibilityConfig.KEY_FRESHNESS to "1 分钟",
                CommentVisibilityConfig.KEY_AUTO_CHECK_ON_SEND to "false",
                CommentVisibilityConfig.KEY_RECHECK_DELAY to "180 秒",
                CommentVisibilityConfig.KEY_ANONYMOUS_FINGERPRINT to "false"
            )
        )
        assertFalse(client.isAutoCheckOnSendEnabled())
        assertEquals(180_000L, client.delayedRecheckDelayMillis())
        client.close()
    }

    @Test
    fun settingsParserSupportsAllFieldsAndDegradesSafelyOnLegacyOrInvalidValues() {
        val defaults = CommentVisibilityConfig.fromSettings(emptyMap())
        assertEquals(300_000L, defaults.freshnessWindowMillis)
        assertTrue(defaults.autoCheckOnSend)
        assertEquals(60_000L, defaults.delayedRecheckDelayMillis)
        assertTrue(defaults.anonymousFingerprintEnabled)

        val custom = CommentVisibilityConfig.fromSettings(
            mapOf(
                CommentVisibilityConfig.KEY_FRESHNESS to "15 分钟",
                CommentVisibilityConfig.KEY_AUTO_CHECK_ON_SEND to "false",
                CommentVisibilityConfig.KEY_RECHECK_DELAY to "关闭",
                CommentVisibilityConfig.KEY_ANONYMOUS_FINGERPRINT to "0"
            )
        )
        assertEquals(900_000L, custom.freshnessWindowMillis)
        assertFalse(custom.autoCheckOnSend)
        assertEquals(0L, custom.delayedRecheckDelayMillis)
        assertFalse(custom.anonymousFingerprintEnabled)

        val invalid = CommentVisibilityConfig.fromSettings(
            mapOf(
                CommentVisibilityConfig.KEY_FRESHNESS to "bogus",
                CommentVisibilityConfig.KEY_RECHECK_DELAY to "999 秒",
                CommentVisibilityConfig.KEY_AUTO_CHECK_ON_SEND to "maybe"
            )
        )
        assertEquals(300_000L, invalid.freshnessWindowMillis)
        assertEquals(60_000L, invalid.delayedRecheckDelayMillis)
        assertTrue(invalid.autoCheckOnSend)
    }

    @Test
    fun anonymousFingerprintCachesValidBuvidsRejectsInjectedTokensAndNeverUsesAccountCookies() {
        val now = AtomicLong(1_000L)
        var calls = 0
        val fp = BilibiliAnonymousFingerprint(
            enabled = true,
            clock = MonotonicClock { now.get() },
            openConnection = { url ->
                calls++
                assertEquals(BilibiliAnonymousFingerprint.SPI_ENDPOINT, url.toString())
                FakeHttpURLConnection(
                    url = url,
                    status = 200,
                    body = """{"code":0,"data":{"b_3":"ABCDEF1234567890infoc","b_4":"ZYXWVU0987654321=="}}"""
                )
            }
        )
        val first = fp.cookieHeaderOrNull { false }
        val second = fp.cookieHeaderOrNull { false }
        assertEquals("buvid3=ABCDEF1234567890infoc; buvid4=ZYXWVU0987654321==", first)
        assertEquals(first, second)
        assertEquals(1, calls)

        // Header-injection payload rejected strictly.
        assertNull(
            BilibiliAnonymousFingerprint.parseSpiCookieHeader(
                """{"code":0,"data":{"b_3":"abc12345; SESSDATA=stolen","b_4":"ok12345678"}}"""
            )
        )
    }

    @Test
    fun boundedJsonParserHandlesEscapesNumbersAndRejectsOversizedOrDeepInput() {
        val parsed = BoundedJsonParser.parseObject(
            """{"code":0,"data":{"root":{"rpid":123456789012,"invisible":false},"replies":[{"rpid":987}],"control":{"web_selection":true}}}"""
        )
        assertEquals(0L, parsed["code"])
        val data = parsed["data"] as Map<*, *>
        val root = data["root"] as Map<*, *>
        assertEquals(123456789012L, root["rpid"])
        assertEquals(false, root["invisible"])

        var deepFailed = false
        try {
            BoundedJsonParser.parseObject("{\"a\":".repeat(30) + "1" + "}".repeat(30))
        } catch (_: IllegalArgumentException) {
            deepFailed = true
        }
        assertTrue(deepFailed)
    }

    @Test
    fun publicProbeUsesAnonymousHeadersDisablesRedirectsAndNeverSendsAccountCookies() {
        val recorded = CopyOnWriteArrayList<FakeHttpURLConnection>()
        val fp = BilibiliAnonymousFingerprint(
            enabled = true,
            clock = MonotonicClock { 1_000L },
            openConnection = { url ->
                FakeHttpURLConnection(
                    url = url,
                    status = 200,
                    body = """{"code":0,"data":{"b_3":"B3TOKEN123456789","b_4":"B4TOKEN123456789"}}"""
                )
            }
        )
        val probe = BilibiliPublicReplyProbe(
            moduleVersion = "1.2.7",
            fingerprint = fp,
            openConnection = { url ->
                FakeHttpURLConnection(
                    url = url,
                    status = 200,
                    body = """{"code":0,"data":{"control":{"web_selection":true,"input_disable":false},"replies":[{"rpid":200,"invisible":false,"replies":[{"rpid":300,"invisible":false}]}]}}"""
                ).also(recorded::add)
            }
        )
        val result = probe.fetchMainSeek(1L, 100L, 300L, mode = 2, pageSize = 5) { false }
        assertTrue(result is MainSeekFetchResult.Ok)
        val ok = result as MainSeekFetchResult.Ok
        assertTrue(ok.foundNested)
        assertFalse(ok.targetInvisible)
        assertEquals(PluginCommentThreadHealth.SELECTION_ONLY, ok.threadHealth)

        val conn = recorded.single()
        assertFalse(conn.instanceFollowRedirects)
        assertEquals("GET", conn.requestMethod)
        assertEquals(BilibiliAnonymousFingerprint.STANDARD_REFERER, conn.headers["Referer"])
        assertEquals("buvid3=B3TOKEN123456789; buvid4=B4TOKEN123456789", conn.headers["Cookie"])
        assertFalse(conn.headers["Cookie"].orEmpty().contains("SESSDATA"))
        assertNull(conn.headers["Authorization"])
    }

    @Test
    fun seekMainFindsDeepSubReplyInSingleRequestAndExtractsThreadHealth() {
        val requestedUrls = CopyOnWriteArrayList<String>()
        val client = createClient(
            now = AtomicLong(1_000L),
            responder = { url ->
                requestedUrls += url.toString()
                assertTrue(url.toString().contains("/x/v2/reply/main"))
                FakeHttpURLConnection(
                    url = url,
                    status = 200,
                    body = """{"code":0,"data":{"control":{"web_selection":true,"input_disable":false},"replies":[{"rpid":500,"invisible":false,"replies":[{"rpid":999,"invisible":false}]}]}}"""
                )
            }
        )
        val res = client.probe(
            PluginCommentProbeTarget(
                replyType = 1L,
                oid = 170001L,
                rootRpid = 500L,
                targetRpid = 999L,
                seenInCurrentView = true,
                dialogId = 501L
            ),
            FakeCancellation()
        )
        assertEquals(PluginCommentVisibilityVerdict.PUBLIC_VISIBLE, res.verdict)
        assertEquals(PluginCommentThreadHealth.SELECTION_ONLY, res.threadHealth)
        assertEquals("seek_main", res.probeStrategy)
        assertFalse(res.appealSupported)
        assertEquals(1, requestedUrls.size)
    }

    @Test
    fun platformInvisibleFlagReportsSelfOnlyAndSupportsAppeal() {
        val client = createClient(
            now = AtomicLong(1_000L),
            responder = { url ->
                FakeHttpURLConnection(
                    url = url,
                    status = 200,
                    body = """{"code":0,"data":{"control":{"web_selection":false,"input_disable":false},"replies":[{"rpid":500,"invisible":true}]}}"""
                )
            }
        )
        val res = client.probe(
            PluginCommentProbeTarget(1L, 100L, 500L, 500L, seenInCurrentView = true),
            FakeCancellation()
        )
        assertEquals(PluginCommentVisibilityVerdict.PLATFORM_SELF_ONLY, res.verdict)
        assertTrue(res.appealSupported)
    }

    @Test
    fun sendReceiptRejectedReturnsSendRejectedWithoutNetworkCall() {
        var networkCalls = 0
        val client = createClient(
            now = AtomicLong(1_000L),
            responder = { url ->
                networkCalls++
                FakeHttpURLConnection(url, 200, """{"code":0,"data":{}}""")
            }
        )
        val res = client.probe(
            PluginCommentProbeTarget(
                replyType = 1L,
                oid = 100L,
                rootRpid = 500L,
                targetRpid = 500L,
                sendReceiptCode = 12016,
                sendAccepted = false,
                probeMode = PluginCommentProbeMode.POST_SEND_INITIAL
            ),
            FakeCancellation()
        )
        assertEquals(PluginCommentVisibilityVerdict.SEND_REJECTED, res.verdict)
        assertEquals(12016, res.platformCode)
        assertEquals("send_receipt", res.probeStrategy)
        assertEquals(0, networkCalls)
    }

    @Test
    fun missingFromSeekAndExplicitRemovedFromThreadReportsPlatformRemoved() {
        val client = createClient(
            now = AtomicLong(1_000L),
            responder = { url ->
                if (url.toString().contains("/x/v2/reply/main")) {
                    FakeHttpURLConnection(
                        url = url,
                        status = 200,
                        body = """{"code":0,"data":{"control":{"web_selection":false,"input_disable":false},"replies":[{"rpid":111}]}}"""
                    )
                } else {
                    FakeHttpURLConnection(url = url, status = 200, body = """{"code":12006,"message":"没有该评论"}""")
                }
            }
        )
        val res = client.probe(
            PluginCommentProbeTarget(1L, 100L, 500L, 500L, seenInCurrentView = true),
            FakeCancellation()
        )
        assertEquals(PluginCommentVisibilityVerdict.PLATFORM_REMOVED, res.verdict)
        assertEquals(12006, res.platformCode)
        assertEquals("seek_main+reply_thread", res.probeStrategy)
        assertTrue(res.appealSupported)
    }

    @Test
    fun deepSubReplyUsesDialogCursorWhenSeekAndThreadPage1Miss() {
        val urls = CopyOnWriteArrayList<String>()
        val client = createClient(
            now = AtomicLong(1_000L),
            responder = { url ->
                val s = url.toString()
                urls += s
                when {
                    s.contains("/x/v2/reply/main") ->
                        FakeHttpURLConnection(url, 200, """{"code":0,"data":{"replies":[]}}""")
                    s.contains("/x/v2/reply/reply") ->
                        FakeHttpURLConnection(
                            url,
                            200,
                            """{"code":0,"data":{"root":{"rpid":500},"page":{"num":1,"size":20,"count":120},"replies":[{"rpid":501}]}}"""
                        )
                    s.contains("/x/v2/reply/dialog/cursor") ->
                        FakeHttpURLConnection(
                            url,
                            200,
                            """{"code":0,"data":{"replies":[{"rpid":777,"invisible":false}]}}"""
                        )
                    else -> FakeHttpURLConnection(url, 404, "{}")
                }
            }
        )
        val res = client.probe(
            PluginCommentProbeTarget(1L, 100L, 500L, 777L, seenInCurrentView = true, dialogId = 501L),
            FakeCancellation()
        )
        assertEquals(PluginCommentVisibilityVerdict.PUBLIC_VISIBLE, res.verdict)
        assertEquals("seek_main+reply_thread+dialog", res.probeStrategy)
        assertEquals(4, urls.size)
        assertTrue(urls.any { it.contains("mode=2") })
        assertTrue(urls.any { it.contains("mode=3") })
    }

    @Test
    fun rootFallbackUsesJumpWhenMainAndThreadAreRateLimited() {
        val client = createClient(
            now = AtomicLong(1_000L),
            responder = { url ->
                val s = url.toString()
                when {
                    s.contains("/x/v2/reply/main") ->
                        FakeHttpURLConnection(url, 200, """{"code":-352,"message":"risk"}""")
                    s.contains("/x/v2/reply/reply") ->
                        FakeHttpURLConnection(url, 412, "")
                    s.contains("/x/v2/reply/jump") ->
                        FakeHttpURLConnection(
                            url,
                            200,
                            """{"code":0,"data":{"replies":[{"rpid":500,"invisible":false}]}}"""
                        )
                    else -> FakeHttpURLConnection(url, 404, "{}")
                }
            }
        )
        val res = client.probe(
            PluginCommentProbeTarget(1L, 100L, 500L, 500L, seenInCurrentView = true),
            FakeCancellation()
        )
        assertEquals(PluginCommentVisibilityVerdict.PUBLIC_VISIBLE, res.verdict)
        assertEquals("seek_main+reply_thread+jump", res.probeStrategy)
    }

    @Test
    fun delayedRecheckDetectsPostPublishShadowbanRegressionInHistory() {
        val now = AtomicLong(1_000L)
        var phase = 1
        val client = createClient(
            now = now,
            responder = { url ->
                val s = url.toString()
                when {
                    phase == 1 && s.contains("/x/v2/reply/main") ->
                        FakeHttpURLConnection(url, 200, """{"code":0,"data":{"replies":[{"rpid":500,"invisible":false}]}}""")
                    phase == 2 && s.contains("/x/v2/reply/main") ->
                        FakeHttpURLConnection(url, 200, """{"code":0,"data":{"replies":[{"rpid":111}]}}""")
                    else ->
                        FakeHttpURLConnection(url, 200, """{"code":0,"data":{"root":null,"replies":null}}""")
                }
            }
        )
        val initial = client.probe(
            PluginCommentProbeTarget(
                1L, 100L, 500L, 500L,
                seenInCurrentView = true,
                probeMode = PluginCommentProbeMode.POST_SEND_INITIAL
            ),
            FakeCancellation()
        )
        assertEquals(PluginCommentVisibilityVerdict.PUBLIC_VISIBLE, initial.verdict)
        assertNull(initial.previousVerdict)

        phase = 2
        now.addAndGet(60_000L)
        val recheck = client.probe(
            PluginCommentProbeTarget(
                1L, 100L, 500L, 500L,
                seenInCurrentView = true,
                forceRefresh = true,
                probeMode = PluginCommentProbeMode.POST_SEND_RECHECK
            ),
            FakeCancellation()
        )
        assertEquals(PluginCommentVisibilityVerdict.NOT_SEEN_IN_COMPLETE_SCAN, recheck.verdict)
        assertEquals(PluginCommentVisibilityVerdict.PUBLIC_VISIBLE, recheck.previousVerdict)
        assertTrue(recheck.appealSupported)

        val history = client.recentHistory(limit = 10)
        assertEquals(1, history.size)
        assertTrue(history[0].verdictChanged)
        assertEquals(1, history[0].recheckCount)
        assertEquals(PluginCommentVisibilityVerdict.PUBLIC_VISIBLE, history[0].previousVerdict)
    }

    @Test
    fun rateLimitWithoutFallbackAndAnonymousPage2SentinelStayConservative() {
        val sentinel = BilibiliPublicReplyProbe.parseThreadResponse(
            rawJson = """{"code":0,"data":{"root":null,"replies":[],"page":{"num":0,"size":0,"count":0}}}""",
            expectedRootRpid = 500L,
            expectedPageNum = 2
        )
        assertTrue(sentinel is PublicReplyFetchResult.AnonymousPageLimit)

        val client = createClient(
            now = AtomicLong(1_000L),
            responder = { url ->
                if (url.toString().contains("/x/v2/reply/main")) {
                    FakeHttpURLConnection(url, 200, """{"code":-352,"message":"risk"}""")
                } else {
                    FakeHttpURLConnection(
                        url,
                        200,
                        """{"code":0,"data":{"root":{"rpid":500},"page":{"num":1,"size":20,"count":120},"replies":[{"rpid":501}]}}"""
                    )
                }
            }
        )
        val res = client.probe(
            PluginCommentProbeTarget(1L, 100L, 500L, 999L, seenInCurrentView = true),
            FakeCancellation()
        )
        assertEquals(PluginCommentVisibilityVerdict.INSUFFICIENT_EVIDENCE, res.verdict)
        assertEquals(PluginCommentProbeFailure.RATE_LIMITED, res.failure)
        assertFalse(res.completeScan)
    }

    @Test
    fun timeoutAndPreCancelledProbeAbortPromptly() {
        val timeoutClient = createClient(
            now = AtomicLong(1_000L),
            responder = { url -> FakeHttpURLConnection(url, 200, "{}", throwOnConnect = SocketTimeoutException("read timeout")) }
        )
        val timeoutRes = timeoutClient.probe(
            PluginCommentProbeTarget(1L, 100L, 500L, 500L, seenInCurrentView = true),
            FakeCancellation()
        )
        assertEquals(PluginCommentVisibilityVerdict.INSUFFICIENT_EVIDENCE, timeoutRes.verdict)
        assertEquals(PluginCommentProbeFailure.TIMEOUT, timeoutRes.failure)

        val cancel = FakeCancellation().apply { cancel() }
        val cancelled = timeoutClient.probe(PluginCommentProbeTarget(1L, 100L, 500L, 500L), cancel)
        assertEquals(PluginCommentProbeFailure.CANCELLED, cancelled.failure)
    }

    @Test
    fun parseThreadResponseDetectsMismatchedIdentityAndErrorCodes() {
        val mismatch = BilibiliPublicReplyProbe.parseThreadResponse(
            rawJson = """{"code":0,"data":{"root":{"rpid":999},"page":{"num":1,"size":20,"count":0},"replies":[]}}""",
            expectedRootRpid = 500L,
            expectedPageNum = 1
        )
        assertTrue(mismatch is PublicReplyFetchResult.Failed)
        assertEquals(ObservationFailureKind.CONTRACT_MISMATCH, (mismatch as PublicReplyFetchResult.Failed).failure)

        val deleted = BilibiliPublicReplyProbe.parseThreadResponse(
            rawJson = """{"code":12022,"message":"deleted"}""",
            expectedRootRpid = 500L,
            expectedPageNum = 1
        )
        assertTrue(deleted is PublicReplyFetchResult.ExplicitRemoved)
        assertEquals(12022, (deleted as PublicReplyFetchResult.ExplicitRemoved).platformCode)
    }

    @Test
    fun mainSeekFallsBackToHotModeWhenTimeModeMissesAndRespectsClosedThreadHonesty() {
        val now = AtomicLong(1_000L)
        val hotHitClient = createClient(
            now = now,
            responder = { url ->
                val q = url.query.orEmpty()
                when {
                    q.contains("mode=2") -> FakeHttpURLConnection(
                        url,
                        200,
                        """{"code":0,"data":{"control":{"web_selection":true},"replies":[{"rpid":111}]}}"""
                    )
                    q.contains("mode=3") -> FakeHttpURLConnection(
                        url,
                        200,
                        """{"code":0,"data":{"control":{"web_selection":true},"replies":[{"rpid":500,"replies":[{"rpid":555}]}]}}"""
                    )
                    else -> error("unexpected request: $url")
                }
            }
        )
        val hotRes = hotHitClient.probe(
            PluginCommentProbeTarget(1L, 100L, 500L, 555L, seenInCurrentView = true),
            FakeCancellation()
        )
        assertEquals(PluginCommentVisibilityVerdict.PUBLIC_VISIBLE, hotRes.verdict)
        assertEquals(PluginCommentThreadHealth.SELECTION_ONLY, hotRes.threadHealth)

        val closedClient = createClient(
            now = now,
            responder = { url ->
                if (url.path.endsWith("/x/v2/reply/main")) {
                    FakeHttpURLConnection(
                        url,
                        200,
                        """{"code":0,"data":{"control":{"input_disable":true},"replies":[]}}"""
                    )
                } else {
                    FakeHttpURLConnection(
                        url,
                        200,
                        """{"code":0,"data":{"root":{"rpid":500},"page":{"num":1,"size":20,"count":0},"replies":[]}}"""
                    )
                }
            }
        )
        val closedRes = closedClient.probe(
            PluginCommentProbeTarget(1L, 100L, 500L, 555L, seenInCurrentView = true),
            FakeCancellation()
        )
        assertEquals(PluginCommentVisibilityVerdict.INSUFFICIENT_EVIDENCE, closedRes.verdict)
        assertEquals(PluginCommentProbeFailure.ACCESS_UNAVAILABLE, closedRes.failure)
        assertEquals(PluginCommentThreadHealth.INPUT_DISABLED, closedRes.threadHealth)
    }

    @Test
    fun cacheIsolatesDistinctReplyTypesAndRiskControlInvalidatesFingerprint() {
        val now = AtomicLong(1_000L)
        var mainHits = 0
        val client = createClient(
            now = now,
            responder = { url ->
                mainHits++
                FakeHttpURLConnection(
                    url,
                    200,
                    """{"code":0,"data":{"replies":[{"rpid":500}]}}"""
                )
            }
        )
        val type11 = client.probe(PluginCommentProbeTarget(11L, 100L, 500L, 500L), FakeCancellation())
        val type17 = client.probe(PluginCommentProbeTarget(17L, 100L, 500L, 500L), FakeCancellation())
        assertFalse(type11.fromCache)
        assertFalse(type17.fromCache)
        assertEquals(2, mainHits)

        var spiCalls = 0
        val clock = MonotonicClock { now.get() }
        val fp = BilibiliAnonymousFingerprint(
            enabled = true,
            clock = clock,
            openConnection = { url ->
                spiCalls++
                FakeHttpURLConnection(
                    url,
                    200,
                    """{"code":0,"data":{"b_3":"ABCDEF12:34%56.infoc","b_4":"TOKEN_4_VAL==/+"}}"""
                )
            }
        )
        val probe = BilibiliPublicReplyProbe(
            moduleVersion = "1.2.7",
            fingerprint = fp,
            openConnection = { url ->
                FakeHttpURLConnection(url, 200, """{"code":-352,"message":"risk control"}""")
            }
        )
        val first = probe.fetchMainSeek(1L, 100L, 500L, isAborted = { false })
        assertTrue(first is MainSeekFetchResult.Failed)
        assertEquals(1, spiCalls)
        // Because -352 invalidated the cached fingerprint, a subsequent probe fetches a fresh one.
        probe.fetchMainSeek(1L, 100L, 500L, isAborted = { false })
        assertEquals(2, spiCalls)
    }

    private fun createClient(
        now: AtomicLong,
        responder: (URL) -> HttpURLConnection
    ): CommentVisibilityProbeClient {
        val clock = MonotonicClock { now.get() }
        val config = CommentVisibilityConfig(
            freshnessWindowMillis = 300_000L,
            anonymousFingerprintEnabled = false,
            pageDelayMillis = 0L
        )
        val fp = BilibiliAnonymousFingerprint(enabled = false, clock = clock)
        return CommentVisibilityProbeClient(
            moduleVersion = "1.2.7",
            settings = emptyMap(),
            config = config,
            clock = clock,
            fingerprint = fp,
            probe = BilibiliPublicReplyProbe("1.2.7", fingerprint = fp, openConnection = responder),
            wallClockMillis = { 1_700_000_000_000L + now.get() }
        )
    }

    private class FakeCancellation : PluginCommentProbeCancellation {
        private val cancelled = AtomicBoolean(false)
        private val actions = CopyOnWriteArrayList<() -> Unit>()
        override val isCancelled: Boolean get() = cancelled.get()
        override fun onCancel(action: () -> Unit) {
            if (cancelled.get()) action() else actions += action
        }

        fun cancel() {
            if (cancelled.compareAndSet(false, true)) {
                actions.forEach { it() }
            }
        }
    }

    private class FakeHttpURLConnection(
        url: URL,
        private val status: Int,
        private val body: String,
        private val throwOnConnect: Exception? = null
    ) : HttpURLConnection(url) {
        val headers = LinkedHashMap<String, String>()

        override fun setRequestProperty(key: String?, value: String?) {
            if (key != null && value != null) headers[key] = value
        }

        override fun getResponseCode(): Int {
            throwOnConnect?.let { throw it }
            return status
        }

        override fun getInputStream(): InputStream {
            throwOnConnect?.let { throw it }
            return ByteArrayInputStream(body.toByteArray(Charsets.UTF_8))
        }

        override fun disconnect() = Unit
        override fun usingProxy(): Boolean = false
        override fun connect() = Unit
    }
}

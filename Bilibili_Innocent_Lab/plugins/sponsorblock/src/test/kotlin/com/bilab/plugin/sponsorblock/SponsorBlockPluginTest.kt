// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.bilab.plugin.sponsorblock

import com.bilab.plugin.api.model.PluginPermission
import com.bilab.plugin.api.model.PluginProcessScope
import com.bilab.plugin.api.model.PluginTier
import com.bilab.plugin.api.spi.PluginSponsorCancellation
import com.bilab.plugin.api.spi.PluginSponsorFetchResult
import com.bilab.plugin.api.spi.PluginSponsorParseSummary
import com.bilab.plugin.api.spi.PluginSponsorSegment
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URL
import java.net.UnknownHostException
import javax.net.ssl.SSLException

class SponsorBlockPluginTest {

    private class FakeCancellation(private var cancelled: Boolean = false) : PluginSponsorCancellation {
        private val callbacks = mutableListOf<() -> Unit>()
        override val isCancelled: Boolean get() = cancelled
        override fun onCancel(action: () -> Unit) {
            callbacks += action
            if (cancelled) action()
        }

        fun cancel() {
            cancelled = true
            callbacks.forEach { it() }
        }
    }

    private class FakeConnection(
        url: URL,
        private val status: Int,
        private val body: InputStream
    ) : HttpURLConnection(url) {
        var released = false
        val headers = LinkedHashMap<String, String>()
        override fun setRequestProperty(key: String?, value: String?) {
            if (key != null && value != null) headers[key] = value
        }

        override fun getResponseCode(): Int = status
        override fun getInputStream(): InputStream = body
        override fun disconnect() {
            released = true
        }

        override fun usingProxy(): Boolean = false
        override fun connect() {}
    }

    @Test
    fun `manifest declares pure main-process signed plugin with minimal permissions`() {
        val entry = SponsorBlockPluginEntry()
        val manifest = entry.manifest
        assertEquals(emptyList<String>(), manifest.validate())
        assertEquals("com.bilab.plugin.sponsorblock", manifest.id)
        assertEquals(PluginTier.SIGNED_CODE, manifest.tier)
        assertEquals(2, manifest.minApiLevel)
        assertEquals(2, manifest.maxApiLevel)
        assertEquals(setOf(PluginPermission.L1_CONTENT_FILTER), manifest.permissions)
        assertEquals(setOf(PluginProcessScope.MAIN), manifest.targetProcesses)
        assertEquals(listOf("host.player.sponsorblock_client"), manifest.requires.map { it.capabilityId })
    }

    @Test
    fun `server catalog maps all three servers_json presets and fails closed on invalid custom urls`() {
        assertEquals(3, SponsorBlockServerCatalog.PRESETS.size)
        assertEquals("https://bsb.prts.cc", SponsorBlockServerCatalog.resolveServerBaseUrl(emptyMap()))
        assertEquals(
            "https://bsb.prts.cc",
            SponsorBlockServerCatalog.resolveServerBaseUrl(
                mapOf(SponsorBlockServerCatalog.KEY_SERVER_PRESET to SponsorBlockServerCatalog.OPTION_PRIMARY)
            )
        )
        assertEquals(
            "https://bsb.nkbe.top",
            SponsorBlockServerCatalog.resolveServerBaseUrl(
                mapOf(SponsorBlockServerCatalog.KEY_SERVER_PRESET to SponsorBlockServerCatalog.OPTION_MIRROR_NKBE)
            )
        )
        assertEquals(
            "https://bsb.mugendaimewtype.com",
            SponsorBlockServerCatalog.resolveServerBaseUrl(
                mapOf(SponsorBlockServerCatalog.KEY_SERVER_PRESET to SponsorBlockServerCatalog.OPTION_MIRROR_MUGENDAI)
            )
        )
        assertEquals(
            "https://sb.example.org:8443/prefix",
            SponsorBlockServerCatalog.resolveServerBaseUrl(
                mapOf(
                    SponsorBlockServerCatalog.KEY_SERVER_PRESET to SponsorBlockServerCatalog.OPTION_CUSTOM,
                    SponsorBlockServerCatalog.KEY_CUSTOM_SERVER_URL to " https://SB.Example.Org:8443/prefix/ "
                )
            )
        )
        assertEquals(
            "https://sb.example.org",
            SponsorBlockServerCatalog.normalizeCustomHttpsBaseUrl("https://sb.example.org:443/")
        )

        for (bad in listOf(
            "",
            "   ",
            "http://bsb.prts.cc",
            "https://user:pass@bsb.prts.cc",
            "https://bsb.prts.cc?foo=bar",
            "https://bsb.prts.cc#frag",
            "https://bsb.prts.cc/../escape",
            "https://bsb.prts.cc\\bad",
            "https://bsb.prts.cc:99999",
            "ftp://bsb.prts.cc"
        )) {
            assertNull("Expected rejection for $bad", SponsorBlockServerCatalog.normalizeCustomHttpsBaseUrl(bad))
            assertNull(
                SponsorBlockServerCatalog.resolveServerBaseUrl(
                    mapOf(
                        SponsorBlockServerCatalog.KEY_SERVER_PRESET to SponsorBlockServerCatalog.OPTION_CUSTOM,
                        SponsorBlockServerCatalog.KEY_CUSTOM_SERVER_URL to bad
                    )
                )
            )
        }
        assertNull(
            SponsorBlockServerCatalog.resolveServerBaseUrl(
                mapOf(SponsorBlockServerCatalog.KEY_SERVER_PRESET to "unknown-preset")
            )
        )
    }

    @Test
    fun `http client queries only selected server, enforces headers and budgets, and parses segments`() {
        val requestedUrls = mutableListOf<String>()
        val body = """
            [
              {
                "videoID": "BV1Yo3sz6EbG",
                "segments": [
                  {"cid":"30808542485","category":"sponsor","actionType":"skip","segment":[30,45.979],"UUID":"u1","videoDuration":200},
                  {"cid":"30808542485","category":"intro","actionType":"skip","segment":[0,5],"UUID":"u2","videoDuration":200},
                  {"cid":"30808542485","category":"sponsor","actionType":"mute","segment":[50,60],"UUID":"u3","videoDuration":200},
                  {"cid":"99999","category":"sponsor","actionType":"skip","segment":[60,70],"UUID":"u4","videoDuration":200}
                ]
              }
            ]
        """.trimIndent()
        var lastConn: FakeConnection? = null
        val client = SponsorBlockHttpClient(
            moduleVersion = "1.2.0",
            settings = mapOf(SponsorBlockServerCatalog.KEY_SERVER_PRESET to SponsorBlockServerCatalog.OPTION_MIRROR_NKBE)
        ) { url ->
            requestedUrls += url.toString()
            FakeConnection(url, 200, ByteArrayInputStream(body.toByteArray())).also { lastConn = it }
        }

        val result = client.fetch("BV1Yo3sz6EbG", 30808542485L, "0000", FakeCancellation())
        assertEquals(listOf("https://bsb.nkbe.top/api/skipSegments/0000"), requestedUrls)
        val conn = checkNotNull(lastConn)
        assertTrue(conn.released)
        assertFalse(conn.instanceFollowRedirects)
        assertEquals("application/json", conn.headers["Accept"])
        assertEquals("Bilibili-Innocent-Lab/1.2.0", conn.headers["User-Agent"])
        assertEquals(
            PluginSponsorFetchResult.Available(
                segments = listOf(PluginSponsorSegment("u1", 30_000L, 45_979L, 200_000L)),
                summary = PluginSponsorParseSummary(total = 4, category = 1, action = 1, cid = 1, invalid = 0)
            ),
            result
        )
    }

    @Test
    fun `http client fails closed on invalid custom config, errors, oversized responses, and cancellation`() {
        var opened = false
        val invalidClient = SponsorBlockHttpClient(
            moduleVersion = "1.2.0",
            settings = mapOf(
                SponsorBlockServerCatalog.KEY_SERVER_PRESET to SponsorBlockServerCatalog.OPTION_CUSTOM,
                SponsorBlockServerCatalog.KEY_CUSTOM_SERVER_URL to "http://insecure.example.com"
            )
        ) {
            opened = true
            error("must not open")
        }
        assertEquals(
            PluginSponsorFetchResult.Unavailable("invalid-server-config"),
            invalidClient.fetch("BV14741127BN", 1L, "a1b2", FakeCancellation())
        )
        assertFalse(opened)

        val cancelled = FakeCancellation(cancelled = true)
        val cancelClient = SponsorBlockHttpClient("1.2.0", emptyMap()) {
            opened = true
            error("must not open")
        }
        assertEquals(
            PluginSponsorFetchResult.Unavailable("cancelled"),
            cancelClient.fetch("BV14741127BN", 1L, "a1b2", cancelled)
        )
        assertFalse(opened)

        fun fetchStatus(status: Int, payload: String = "[]"): PluginSponsorFetchResult {
            val client = SponsorBlockHttpClient("1.2.0", emptyMap()) { url ->
                FakeConnection(url, status, ByteArrayInputStream(payload.toByteArray()))
            }
            return client.fetch("BV14741127BN", 1L, "a1b2", FakeCancellation())
        }

        assertEquals(PluginSponsorFetchResult.Available(emptyList()), fetchStatus(404))
        assertEquals(PluginSponsorFetchResult.Unavailable("rate-limited", 60_000L), fetchStatus(429))
        assertEquals(PluginSponsorFetchResult.Unavailable("http-503", 5_000L), fetchStatus(503))
        assertEquals(PluginSponsorFetchResult.Unavailable("http-403", 0L), fetchStatus(403))
        assertEquals(PluginSponsorFetchResult.Unavailable("invalid-response"), fetchStatus(200, "not-json"))
        assertEquals(
            PluginSponsorFetchResult.Unavailable("invalid-response"),
            fetchStatus(200, "x".repeat(SponsorBlockHttpClient.MAX_RESPONSE_BYTES + 1))
        )

        for ((err, expected) in listOf(
            SocketTimeoutException() to PluginSponsorFetchResult.Unavailable("timeout", 2_000L),
            UnknownHostException() to PluginSponsorFetchResult.Unavailable("dns-error", 2_000L),
            SSLException("secret") to PluginSponsorFetchResult.Unavailable("tls-error", 0L)
        )) {
            val errClient = SponsorBlockHttpClient("1.2.0", emptyMap()) { throw err }
            assertEquals(expected, errClient.fetch("BV14741127BN", 1L, "a1b2", FakeCancellation()))
        }
    }

    @Test
    fun `parser rejects conflicting duplicate uuids, malformed ranges, and preserves large cid vector`() {
        val invalidRangesBody = """
            [{"videoID":"BV14741127BN","segments":[
              {"UUID":"bad1","cid":"168885122","category":"sponsor","actionType":"skip","segment":[-1,5],"videoDuration":100},
              {"UUID":"bad2","cid":"168885122","category":"sponsor","actionType":"skip","segment":[5,4],"videoDuration":100},
              {"UUID":"bad3","cid":"168885122","category":"sponsor","actionType":"skip","segment":[1],"videoDuration":100},
              {"UUID":"bad4","cid":"168885122","category":"sponsor","actionType":"skip","segment":[1,999999999],"videoDuration":100},
              {"UUID":"nocid","category":"sponsor","actionType":"skip","segment":[10,20],"videoDuration":100}
            ]}]
        """.trimIndent()
        val parsedInvalid = SponsorBlockSegmentParser.parseDetailed(invalidRangesBody, "BV14741127BN", 168_885_122L)
        assertTrue(parsedInvalid.segments.isEmpty())
        assertEquals(PluginSponsorParseSummary(total = 5, category = 0, action = 0, cid = 1, invalid = 4), parsedInvalid.summary)

        val conflictingBody = """
            [{"videoID":"BV14741127BN","segments":[
              {"UUID":"dup","cid":"168885122","category":"sponsor","actionType":"skip","segment":[10,20],"videoDuration":100},
              {"UUID":"dup","cid":"168885122","category":"sponsor","actionType":"skip","segment":[11,22],"videoDuration":100}
            ]}]
        """.trimIndent()
        val conflictResult = SponsorBlockHttpClient("1.2.0", emptyMap()) { url ->
            FakeConnection(url, 200, ByteArrayInputStream(conflictingBody.toByteArray()))
        }.fetch("BV14741127BN", 168_885_122L, "5759", FakeCancellation())
        assertEquals(PluginSponsorFetchResult.Unavailable("invalid-response"), conflictResult)

        val largeCidBody = """[{"videoID":"BV1FnhC6qEck","segments":[{
            "UUID":"f64c944a842c28eb2df0b60ae108285d74aa4b4abe6791d178abf85f4f1ca70c7",
            "cid":"42072543108","category":"sponsor","actionType":"skip",
            "segment":[450.415,509.762],"videoDuration":654}]}]"""
        val parsedLarge = SponsorBlockSegmentParser.parseDetailed(largeCidBody, "BV1FnhC6qEck", 42_072_543_108L)
        assertEquals(PluginSponsorParseSummary(1, 0, 0, 0, 0), parsedLarge.summary)
        assertEquals(
            listOf(
                PluginSponsorSegment(
                    uuid = "f64c944a842c28eb2df0b60ae108285d74aa4b4abe6791d178abf85f4f1ca70c7",
                    startMs = 450_415L,
                    endMs = 509_762L,
                    declaredDurationMs = 654_000L
                )
            ),
            parsedLarge.segments
        )

        val factoryClient = SponsorBlockPluginFactory().open(
            moduleVersion = "1.2.0",
            settings = mapOf(SponsorBlockServerCatalog.KEY_SERVER_PRESET to SponsorBlockServerCatalog.OPTION_MIRROR_MUGENDAI)
        )
        assertEquals("https://bsb.mugendaimewtype.com", (factoryClient as SponsorBlockHttpClient).resolvedBaseUrl)
        factoryClient.close()
        assertEquals(
            PluginSponsorFetchResult.Unavailable("closed"),
            factoryClient.fetch("BV14741127BN", 1L, "5759", FakeCancellation())
        )
    }
}

// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.bilab.plugin.sponsorblock

import com.bilab.plugin.api.spi.PluginSponsorBlockClient
import com.bilab.plugin.api.spi.PluginSponsorCancellation
import com.bilab.plugin.api.spi.PluginSponsorFetchResult
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URL
import java.net.UnknownHostException
import java.util.concurrent.atomic.AtomicBoolean
import javax.net.ssl.SSLException

/**
 * Isolated SponsorBlock HTTP client that queries only the single user-selected server
 * (one of the built-in presets or a validated custom HTTPS endpoint) without reusing host cookies
 * or uploading submissions/votes/account identity.
 */
internal class SponsorBlockHttpClient(
    private val moduleVersion: String,
    settings: Map<String, String>,
    private val openConnection: (URL) -> HttpURLConnection = { it.openConnection() as HttpURLConnection }
) : PluginSponsorBlockClient {

    internal val resolvedBaseUrl: String? = SponsorBlockServerCatalog.resolveServerBaseUrl(settings)
    private val closed = AtomicBoolean(false)

    override fun fetch(
        bvid: String,
        cid: Long,
        hashPrefix: String,
        cancellation: PluginSponsorCancellation
    ): PluginSponsorFetchResult {
        if (closed.get()) return PluginSponsorFetchResult.Unavailable("closed")
        val baseUrl = resolvedBaseUrl
            ?: return PluginSponsorFetchResult.Unavailable("invalid-server-config")
        val cancelledFlag = AtomicBoolean(false)
        cancellation.onCancel { cancelledFlag.set(true) }

        fun isAborted(): Boolean =
            closed.get() || cancelledFlag.get() || cancellation.isCancelled || Thread.currentThread().isInterrupted

        fun checkNotAborted() {
            check(!isAborted()) { "cancelled" }
        }

        var connection: HttpURLConnection? = null
        try {
            checkNotAborted()
            val endpoint = SponsorBlockServerCatalog.skipSegmentsEndpoint(baseUrl, hashPrefix)
            val request = openConnection(URL(endpoint)).apply {
                requestMethod = "GET"
                instanceFollowRedirects = false
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = READ_TIMEOUT_MS
                useCaches = false
                setRequestProperty("Accept", "application/json")
                setRequestProperty("User-Agent", "Bilibili-Innocent-Lab/$moduleVersion")
                setRequestProperty("Origin", "https://github.com/jichuo1/Bilibili_Innocent_Lab")
                setRequestProperty("X-EXT-VERSION", moduleVersion)
            }
            connection = request
            checkNotAborted()
            val status = request.responseCode
            if (status == 404) return PluginSponsorFetchResult.Available(emptyList())
            if (status != 200) {
                return PluginSponsorFetchResult.Unavailable(
                    reason = if (status == 429) "rate-limited" else "http-$status",
                    retryAfterMs = when {
                        status == 429 -> 60_000L
                        status in 500..599 -> 5_000L
                        else -> 0L
                    }
                )
            }
            val body = ByteArrayOutputStream()
            request.inputStream.use { input ->
                val buffer = ByteArray(8_192)
                while (true) {
                    checkNotAborted()
                    val count = input.read(buffer)
                    if (count < 0) break
                    require(body.size() + count <= MAX_RESPONSE_BYTES) { "response-budget" }
                    body.write(buffer, 0, count)
                }
            }
            return SponsorBlockSegmentParser.parseDetailed(body.toString("UTF-8"), bvid, cid)
        } catch (failure: Exception) {
            return when {
                isAborted() -> PluginSponsorFetchResult.Unavailable("cancelled")
                failure is SocketTimeoutException -> PluginSponsorFetchResult.Unavailable("timeout", 2_000L)
                failure is UnknownHostException -> PluginSponsorFetchResult.Unavailable("dns-error", 2_000L)
                failure is SSLException -> PluginSponsorFetchResult.Unavailable("tls-error")
                failure is IOException -> PluginSponsorFetchResult.Unavailable("network-error", 2_000L)
                else -> PluginSponsorFetchResult.Unavailable("invalid-response")
            }
        } finally {
            runCatching { connection?.disconnect() }
        }
    }

    override fun close() {
        closed.set(true)
    }

    companion object {
        const val MAX_RESPONSE_BYTES = 512 * 1024
        private const val CONNECT_TIMEOUT_MS = 5_000
        private const val READ_TIMEOUT_MS = 5_000
    }
}

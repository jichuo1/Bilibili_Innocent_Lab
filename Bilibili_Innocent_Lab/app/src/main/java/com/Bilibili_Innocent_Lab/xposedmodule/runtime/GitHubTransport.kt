// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.runtime

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

internal data class GitHubEndpoint(
    val name: String,
    val url: String,
    val connectTimeoutMs: Int = 8_000,
    val readTimeoutMs: Int = 10_000,
    private val mirrorHost: String? = null
) {
    fun forResource(officialUrl: String): GitHubEndpoint = copy(
        url = if (mirrorHost == null) officialUrl else "https://$mirrorHost/$officialUrl"
    )

    fun atMirror(host: String): GitHubEndpoint =
        copy(name = host, mirrorHost = host).forResource(url)
}

internal object GitHubTransport {
    val mirrorHosts = listOf("gh-proxy.org", "gh-proxy.com")

    fun mirrorsOf(official: GitHubEndpoint): List<GitHubEndpoint> =
        mirrorHosts.map(official::atMirror)

    data class Fetched<T>(val value: T, val endpoint: GitHubEndpoint, val usedFallback: Boolean)

    @Throws(IOException::class)
    fun <T> fetchFirst(
        endpoints: List<GitHubEndpoint>,
        failureMessage: String,
        endpointFailure: String,
        fetch: (GitHubEndpoint) -> T
    ): Fetched<T> {
        require(endpoints.isNotEmpty()) { "At least one GitHub endpoint is required" }
        val failures = ArrayList<IOException>(endpoints.size)
        for ((index, endpoint) in endpoints.withIndex()) {
            try {
                return Fetched(fetch(endpoint), endpoint, usedFallback = index != 0)
            } catch (error: IOException) {
                if (Thread.currentThread().isInterrupted) throw error
                failures += IOException("${endpoint.name} $endpointFailure", error)
            }
        }
        throw IOException(failureMessage, failures.last()).also { combined ->
            failures.dropLast(1).forEach(combined::addSuppressed)
        }
    }

    @Throws(IOException::class)
    fun fetchText(
        endpoint: GitHubEndpoint,
        maxBytes: Int,
        userAgent: String,
        headers: Map<String, String>,
        open: (URL) -> HttpURLConnection = { it.openConnection() as HttpURLConnection }
    ): String {
        require(maxBytes > 0)
        val expected = URL(endpoint.url)
        val connection = openSafeRedirectedConnection(
            open = open,
            initialUrl = endpoint.url,
            connectTimeoutMs = endpoint.connectTimeoutMs,
            readTimeoutMs = endpoint.readTimeoutMs,
            headers = headers,
            userAgent = userAgent,
            isAllowedRouteUrl = { url ->
                url.host.equals(expected.host, ignoreCase = true) &&
                    url.path == expected.path && url.query == expected.query
            }
        )
        try {
            val status = connection.responseCode
            if (status !in 200..299) throw IOException("${endpoint.name} returned HTTP $status")
            if (connection.contentLengthLong > maxBytes) throw IOException("Response exceeds size limit")
            val out = ByteArrayOutputStream()
            val buffer = ByteArray(16 * 1024)
            connection.inputStream.use { input ->
                while (true) {
                    val remaining = maxBytes - out.size()
                    val count = input.read(buffer, 0, minOf(remaining, buffer.size - 1) + 1)
                    if (count < 0) break
                    if (count > remaining) throw IOException("Response exceeds size limit")
                    out.write(buffer, 0, count)
                }
            }
            return out.toString(Charsets.UTF_8.name())
        } finally {
            connection.disconnect()
        }
    }
}

internal fun isAllowedHttpsUrl(url: URL): Boolean =
    url.protocol.equals("https", ignoreCase = true) && url.userInfo == null &&
        (url.port == -1 || url.port == 443) && url.ref == null

/** Every connection is validated before opening and discarded connections are closed here. */
internal fun openSafeRedirectedConnection(
    open: (URL) -> HttpURLConnection,
    initialUrl: String,
    connectTimeoutMs: Int,
    readTimeoutMs: Int,
    headers: Map<String, String> = emptyMap(),
    onConnectionOpened: (HttpURLConnection) -> Unit = {},
    userAgent: String,
    isAllowedRouteUrl: (URL) -> Boolean
): HttpURLConnection {
    var currentUrl = URL(initialUrl)
    var redirects = 0
    while (true) {
        if (!isAllowedHttpsUrl(currentUrl) || !isAllowedRouteUrl(currentUrl)) {
            throw IOException("Disallowed redirect/endpoint host: ${currentUrl.host}")
        }
        val connection = open(currentUrl)
        var handedOff = false
        try {
            connection.apply {
                requestMethod = "GET"
                connectTimeout = connectTimeoutMs
                readTimeout = readTimeoutMs
                instanceFollowRedirects = false
                useCaches = false
                setRequestProperty("User-Agent", userAgent)
                for ((name, value) in headers) setRequestProperty(name, value)
            }
            onConnectionOpened(connection)
            val status = connection.responseCode
            if (status !in REDIRECT_CODES) {
                handedOff = true
                return connection
            }
            val location = connection.getHeaderField("Location")?.trim().orEmpty()
            if (location.isEmpty()) throw IOException("HTTP $status redirect missing Location")
            if (++redirects > MAX_REDIRECTS) throw IOException("Too many redirects (>$MAX_REDIRECTS)")
            currentUrl = URL(currentUrl, location)
        } finally {
            if (!handedOff) runCatching { connection.disconnect() }
        }
    }
}

private const val MAX_REDIRECTS = 5
private val REDIRECT_CODES = setOf(301, 302, 303, 307, 308)

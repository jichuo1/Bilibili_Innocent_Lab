// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.bilab.plugin.comment.visibility

import com.bilab.plugin.comment.visibility.evidence.MonotonicClock
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.atomic.AtomicReference

/**
 * Ephemeral, zero-account anonymous browser device fingerprint (`buvid3` / `buvid4`) obtained from
 * Bilibili's public `/x/frontend/finger/spi` endpoint.
 *
 * Privacy & safety invariants:
 * - Contains zero account identifiers (`SESSDATA`, `bili_jct`, `DedeUserID` are never read or sent).
 * - Kept strictly in memory with bounded TTL and negative failure backoff; never written to disk.
 * - Redirects disabled; strict character allowlist prevents header/cookie injection.
 */
internal class BilibiliAnonymousFingerprint(
    private val enabled: Boolean = true,
    private val clock: MonotonicClock,
    private val openConnection: (URL) -> HttpURLConnection = { it.openConnection() as HttpURLConnection }
) {
    private val lock = Any()
    private val fetchLock = Any()
    private var cachedCookieHeader: String? = null
    private var cachedAtMillis: Long = -1L
    private var lastFailureAtMillis: Long = -1L

    fun cookieHeaderOrNull(
        activeConnection: AtomicReference<HttpURLConnection?>? = null,
        isAborted: () -> Boolean
    ): String? {
        if (!enabled || isAborted()) return null
        val now = clock.nowMillis()
        synchronized(lock) {
            val existing = cachedCookieHeader
            if (existing != null && cachedAtMillis >= 0L && (now - cachedAtMillis) in 0L..FINGERPRINT_TTL_MS) {
                return existing
            }
            if (lastFailureAtMillis >= 0L && (now - lastFailureAtMillis) in 0L..FAILURE_BACKOFF_MS) {
                return null
            }
        }
        synchronized(fetchLock) {
            if (isAborted()) return null
            val recheckNow = clock.nowMillis()
            synchronized(lock) {
                val existing = cachedCookieHeader
                if (existing != null && cachedAtMillis >= 0L &&
                    (recheckNow - cachedAtMillis) in 0L..FINGERPRINT_TTL_MS
                ) {
                    return existing
                }
                if (lastFailureAtMillis >= 0L &&
                    (recheckNow - lastFailureAtMillis) in 0L..FAILURE_BACKOFF_MS
                ) {
                    return null
                }
            }
            val fetched = fetchFresh(isAborted, activeConnection)
            val finishedAt = clock.nowMillis()
            synchronized(lock) {
                if (fetched != null) {
                    cachedCookieHeader = fetched
                    cachedAtMillis = finishedAt
                    lastFailureAtMillis = -1L
                } else if (!isAborted()) {
                    lastFailureAtMillis = finishedAt
                }
            }
            return fetched
        }
    }

    fun invalidate() {
        synchronized(lock) {
            cachedCookieHeader = null
            cachedAtMillis = -1L
            lastFailureAtMillis = -1L
        }
    }

    private fun fetchFresh(
        isAborted: () -> Boolean,
        activeConnection: AtomicReference<HttpURLConnection?>?
    ): String? {
        var connection: HttpURLConnection? = null
        return try {
            if (isAborted()) return null
            val request = openConnection(URL(SPI_ENDPOINT)).apply {
                requestMethod = "GET"
                instanceFollowRedirects = false
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = READ_TIMEOUT_MS
                useCaches = false
                setRequestProperty("Accept", "application/json")
                setRequestProperty("User-Agent", STANDARD_USER_AGENT)
                setRequestProperty("Referer", STANDARD_REFERER)
            }
            connection = request
            activeConnection?.set(request)
            if (isAborted() || request.responseCode != 200) return null
            val body = ByteArrayOutputStream()
            request.inputStream.use { input ->
                val buffer = ByteArray(4_096)
                while (true) {
                    if (isAborted()) return null
                    val read = input.read(buffer)
                    if (read < 0) break
                    if (body.size() + read > MAX_SPI_BYTES) return null
                    body.write(buffer, 0, read)
                }
            }
            parseSpiCookieHeader(body.toString("UTF-8"))
        } catch (_: Exception) {
            null
        } finally {
            activeConnection?.compareAndSet(connection, null)
            try {
                connection?.disconnect()
            } catch (_: Throwable) {
            }
        }
    }

    companion object {
        const val SPI_ENDPOINT = "https://api.bilibili.com/x/frontend/finger/spi"
        const val STANDARD_USER_AGENT =
            "Mozilla/5.0 (Linux; Android 15; Mobile) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/134.0.0.0 Mobile Safari/537.36"
        const val STANDARD_REFERER = "https://www.bilibili.com/"

        private const val CONNECT_TIMEOUT_MS = 4_000
        private const val READ_TIMEOUT_MS = 5_000
        private const val MAX_SPI_BYTES = 64 * 1024
        private const val FINGERPRINT_TTL_MS = 1_800_000L
        private const val FAILURE_BACKOFF_MS = 60_000L
        private val TOKEN_REGEX = Regex("^[A-Za-z0-9._=+/:%-]{8,256}$")

        internal fun parseSpiCookieHeader(rawJson: String): String? {
            val root = try {
                BoundedJsonParser.parseObject(rawJson)
            } catch (_: Exception) {
                return null
            }
            if ((root["code"] as? Long)?.toInt() != 0) return null
            val data = root["data"] as? Map<*, *> ?: return null
            val b3 = (data["b_3"] as? String)?.trim()?.takeIf { TOKEN_REGEX.matches(it) } ?: return null
            val b4 = (data["b_4"] as? String)?.trim()?.takeIf { TOKEN_REGEX.matches(it) }
            return if (b4 != null) "buvid3=$b3; buvid4=$b4" else "buvid3=$b3"
        }
    }
}

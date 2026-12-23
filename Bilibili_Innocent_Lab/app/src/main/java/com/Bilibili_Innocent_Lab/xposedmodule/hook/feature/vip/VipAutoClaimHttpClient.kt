// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.vip

import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URL
import java.net.URLEncoder
import java.util.Locale

internal sealed interface VipSsoExchangeResult {
    data class Ready(val cookies: VipAutoClaimPolicy.WebSessionCookies) : VipSsoExchangeResult
    data object AuthFailed : VipSsoExchangeResult
    data object RateLimited : VipSsoExchangeResult
    data class Error(val reason: String) : VipSsoExchangeResult
}

internal interface VipAutoClaimTransport {
    fun exchangeAccessKeyForCookies(signedQuery: String): VipSsoExchangeResult
    fun fetchVipStatus(cookies: VipAutoClaimPolicy.WebSessionCookies): VipAutoClaimPolicy.VipStatusResult
    fun fetchMyPrivileges(cookies: VipAutoClaimPolicy.WebSessionCookies): VipAutoClaimPolicy.PrivilegeMyResult
    fun claimExperience(cookies: VipAutoClaimPolicy.WebSessionCookies): VipAutoClaimPolicy.ClaimActionResult
    fun claimBcoin(cookies: VipAutoClaimPolicy.WebSessionCookies): VipAutoClaimPolicy.ClaimActionResult
}

/**
 * 大会员自动领取专用 HTTPS 客户端：
 * - 严格 HTTPS 与白名单主机（仅 `passport.bilibili.com`、`api.bilibili.com`）；
 * - 禁止自动跟随重定向（防 302 泄露 Cookie / access_key）；
 * - 固定连接/读取超时与 64 KiB 响应体上限；
 * - 任何路径均不将令牌、Cookie、正文或原始异常串暴露给上层日志。
 */
internal class VipAutoClaimHttpClient(
    private val connect: (URL) -> HttpURLConnection = { it.openConnection() as HttpURLConnection }
) : VipAutoClaimTransport {

    override fun exchangeAccessKeyForCookies(signedQuery: String): VipSsoExchangeResult {
        val cleanQuery = signedQuery.trim().removePrefix("?")
        if (cleanQuery.isEmpty() || cleanQuery.any { it == '\r' || it == '\n' || it == '#' || it.isWhitespace() }) {
            return VipSsoExchangeResult.Error("invalid_query")
        }
        val url = verifiedUrl("https://$PASSPORT_HOST$PATH_SSO?$cleanQuery")
            ?: return VipSsoExchangeResult.Error("invalid_url")
        return executeConnection(
            url = url,
            method = "GET",
            onError = { reason -> VipSsoExchangeResult.Error(reason) }
        ) { conn ->
            val status = conn.responseCode
            if (status == 429) return@executeConnection VipSsoExchangeResult.RateLimited
            if (status == 401 || status == 403) return@executeConnection VipSsoExchangeResult.AuthFailed
            if (status !in 200..399) return@executeConnection VipSsoExchangeResult.Error("http_$status")
            val setCookies = collectSetCookieHeaders(conn)
            val cookies = VipAutoClaimPolicy.extractWebCookiesFromSetCookieHeaders(setCookies)
            if (cookies != null) {
                VipSsoExchangeResult.Ready(cookies)
            } else {
                // 302 未下发 SESSDATA/bili_jct 通常意味着 access_key 无效或已过期。
                VipSsoExchangeResult.AuthFailed
            }
        }
    }

    override fun fetchVipStatus(
        cookies: VipAutoClaimPolicy.WebSessionCookies
    ): VipAutoClaimPolicy.VipStatusResult {
        val url = verifiedUrl("https://$API_HOST$PATH_WEB_NAV")
            ?: return VipAutoClaimPolicy.VipStatusResult.Error("invalid_url")
        return executeConnection(
            url = url,
            method = "GET",
            cookieHeader = cookies.cookieHeader(),
            referer = VIP_REFERER,
            onError = { reason -> VipAutoClaimPolicy.VipStatusResult.Error(reason) }
        ) { conn ->
            val status = conn.responseCode
            if (status == 429) return@executeConnection VipAutoClaimPolicy.VipStatusResult.RateLimited
            if (status == 401 || status == 403) return@executeConnection VipAutoClaimPolicy.VipStatusResult.AuthFailed
            if (status !in 200..299) return@executeConnection VipAutoClaimPolicy.VipStatusResult.Error("http_$status")
            val body = readBoundedBody(conn)
                ?: return@executeConnection VipAutoClaimPolicy.VipStatusResult.Error("body_too_large")
            VipAutoClaimPolicy.parseNavVipStatusResponse(body)
        }
    }

    override fun fetchMyPrivileges(
        cookies: VipAutoClaimPolicy.WebSessionCookies
    ): VipAutoClaimPolicy.PrivilegeMyResult {
        val url = verifiedUrl("https://$API_HOST$PATH_PRIVILEGE_MY")
            ?: return VipAutoClaimPolicy.PrivilegeMyResult.Error("invalid_url")
        return executeConnection(
            url = url,
            method = "GET",
            cookieHeader = cookies.cookieHeader(),
            referer = VIP_REFERER,
            onError = { reason -> VipAutoClaimPolicy.PrivilegeMyResult.Error(reason) }
        ) { conn ->
            val status = conn.responseCode
            if (status == 429) return@executeConnection VipAutoClaimPolicy.PrivilegeMyResult.RateLimited
            if (status == 401 || status == 403) return@executeConnection VipAutoClaimPolicy.PrivilegeMyResult.AuthFailed
            if (status !in 200..299) return@executeConnection VipAutoClaimPolicy.PrivilegeMyResult.Error("http_$status")
            val body = readBoundedBody(conn)
                ?: return@executeConnection VipAutoClaimPolicy.PrivilegeMyResult.Error("body_too_large")
            VipAutoClaimPolicy.parsePrivilegeMyResponse(body)
        }
    }

    override fun claimExperience(
        cookies: VipAutoClaimPolicy.WebSessionCookies
    ): VipAutoClaimPolicy.ClaimActionResult {
        val url = verifiedUrl("https://$API_HOST$PATH_EXPERIENCE_ADD")
            ?: return VipAutoClaimPolicy.ClaimActionResult.NetworkError("invalid_url")
        val form = "csrf=${urlEncode(cookies.biliJct)}"
        return postForm(url, cookies, form, VipAutoClaimPolicy.ClaimKind.EXPERIENCE)
    }

    override fun claimBcoin(
        cookies: VipAutoClaimPolicy.WebSessionCookies
    ): VipAutoClaimPolicy.ClaimActionResult {
        val url = verifiedUrl("https://$API_HOST$PATH_PRIVILEGE_RECEIVE")
            ?: return VipAutoClaimPolicy.ClaimActionResult.NetworkError("invalid_url")
        val form = "type=${VipAutoClaimPolicy.PRIVILEGE_TYPE_BCOIN}&csrf=${urlEncode(cookies.biliJct)}"
        return postForm(url, cookies, form, VipAutoClaimPolicy.ClaimKind.BCOIN)
    }

    private fun postForm(
        url: URL,
        cookies: VipAutoClaimPolicy.WebSessionCookies,
        formBody: String,
        kind: VipAutoClaimPolicy.ClaimKind
    ): VipAutoClaimPolicy.ClaimActionResult {
        return executeConnection(
            url = url,
            method = "POST",
            cookieHeader = cookies.cookieHeader(),
            referer = VIP_REFERER,
            origin = VIP_ORIGIN,
            formBody = formBody,
            onError = { reason -> VipAutoClaimPolicy.ClaimActionResult.NetworkError(reason) }
        ) { conn ->
            val status = conn.responseCode
            if (status == 429) return@executeConnection VipAutoClaimPolicy.ClaimActionResult.RateLimited
            if (status == 401 || status == 403) return@executeConnection VipAutoClaimPolicy.ClaimActionResult.AuthFailed
            if (status !in 200..299) return@executeConnection VipAutoClaimPolicy.ClaimActionResult.NetworkError("http_$status")
            val body = readBoundedBody(conn)
                ?: return@executeConnection VipAutoClaimPolicy.ClaimActionResult.NetworkError("body_too_large")
            VipAutoClaimPolicy.parseClaimActionResponse(body, kind)
        }
    }

    private fun <T> executeConnection(
        url: URL,
        method: String,
        cookieHeader: String? = null,
        referer: String? = null,
        origin: String? = null,
        formBody: String? = null,
        onError: (String) -> T,
        handle: (HttpURLConnection) -> T
    ): T {
        var conn: HttpURLConnection? = null
        return try {
            conn = connect(url).apply {
                requestMethod = method
                instanceFollowRedirects = false
                useCaches = false
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = READ_TIMEOUT_MS
                setRequestProperty("Accept", "application/json")
                setRequestProperty("User-Agent", USER_AGENT)
                if (cookieHeader != null) setRequestProperty("Cookie", cookieHeader)
                if (referer != null) setRequestProperty("Referer", referer)
                if (origin != null) setRequestProperty("Origin", origin)
                if (formBody != null) {
                    val payload = formBody.toByteArray(Charsets.UTF_8)
                    doOutput = true
                    setRequestProperty("Content-Type", "application/x-www-form-urlencoded; charset=UTF-8")
                    setFixedLengthStreamingMode(payload.size)
                    outputStream.use { it.write(payload) }
                }
            }
            handle(conn)
        } catch (_: SocketTimeoutException) {
            onError("timeout")
        } catch (_: Throwable) {
            onError("network")
        } finally {
            try {
                conn?.disconnect()
            } catch (_: Throwable) {
                // 忽略连接关闭异常。
            }
        }
    }

    companion object {
        const val PASSPORT_HOST = "passport.bilibili.com"
        const val API_HOST = "api.bilibili.com"
        const val PATH_SSO = "/api/login/sso"
        const val PATH_WEB_NAV = "/x/web-interface/nav"
        const val PATH_PRIVILEGE_MY = "/x/vip/privilege/my"
        const val PATH_EXPERIENCE_ADD = "/x/vip/experience/add"
        const val PATH_PRIVILEGE_RECEIVE = "/x/vip/privilege/receive"
        const val CONNECT_TIMEOUT_MS = 10_000
        const val READ_TIMEOUT_MS = 10_000
        const val MAX_RESPONSE_BYTES = 64 * 1024

        private val ALLOWED_HOSTS = setOf(PASSPORT_HOST, API_HOST)
        private const val VIP_ORIGIN = "https://account.bilibili.com"
        private const val VIP_REFERER = "https://account.bilibili.com/account/big/myPackage"
        private const val USER_AGENT =
            "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Mobile Safari/537.36"

        internal fun verifiedUrl(raw: String): URL? {
            val url = runCatching { URL(raw) }.getOrNull() ?: return null
            if (!url.protocol.equals("https", ignoreCase = true)) return null
            val host = url.host?.lowercase(Locale.ROOT).orEmpty()
            if (host !in ALLOWED_HOSTS) return null
            if (url.port != -1 && url.port != 443) return null
            return url
        }

        private fun collectSetCookieHeaders(conn: HttpURLConnection): List<String> {
            val out = mutableListOf<String>()
            runCatching { conn.headerFields }.getOrNull()?.forEach { (key, values) ->
                if (key != null && key.equals("Set-Cookie", ignoreCase = true) && values != null) {
                    out.addAll(values)
                }
            }
            return out
        }

        private fun readBoundedBody(conn: HttpURLConnection): String? {
            val stream = runCatching { conn.inputStream }.getOrNull()
                ?: runCatching { conn.errorStream }.getOrNull()
                ?: return ""
            return stream.use { input -> readBoundedStream(input, MAX_RESPONSE_BYTES) }
        }

        internal fun readBoundedStream(input: InputStream, limit: Int): String? {
            val out = ByteArrayOutputStream()
            val buf = ByteArray(4096)
            var total = 0
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                total += n
                if (total > limit) return null
                out.write(buf, 0, n)
            }
            return out.toString(Charsets.UTF_8.name())
        }

        private fun urlEncode(value: String): String = URLEncoder.encode(value, "UTF-8")
    }
}

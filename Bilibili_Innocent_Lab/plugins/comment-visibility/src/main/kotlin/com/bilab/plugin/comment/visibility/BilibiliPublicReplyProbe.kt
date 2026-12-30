// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.bilab.plugin.comment.visibility

import com.bilab.plugin.api.spi.PluginCommentThreadHealth
import com.bilab.plugin.comment.visibility.evidence.ObservationFailureKind
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URL
import java.net.UnknownHostException
import java.util.concurrent.atomic.AtomicReference
import javax.net.ssl.SSLException

internal sealed interface MainSeekFetchResult {
    data class Ok(
        val foundTop: Boolean,
        val foundNested: Boolean,
        val targetInvisible: Boolean,
        val threadHealth: PluginCommentThreadHealth,
        val topCount: Int,
        val nestedCount: Int
    ) : MainSeekFetchResult {
        val found: Boolean get() = foundTop || foundNested
    }

    data class Failed(
        val failure: ObservationFailureKind,
        val httpStatus: Int? = null,
        val platformCode: Int? = null
    ) : MainSeekFetchResult
}

internal sealed interface PublicReplyFetchResult {
    data class Ok(
        val rootRpid: Long?,
        val rootInvisible: Boolean,
        val replyRpids: Set<Long>,
        val invisibleRpids: Set<Long>,
        val itemCount: Int,
        val pageNum: Int?,
        val pageSize: Int?,
        val totalCount: Int?
    ) : PublicReplyFetchResult

    /** Returned when Bilibili's anonymous `/x/v2/reply/reply` stops serving pages beyond `pn=1`. */
    data object AnonymousPageLimit : PublicReplyFetchResult

    data class ExplicitRemoved(val platformCode: Int) : PublicReplyFetchResult

    data class Failed(
        val failure: ObservationFailureKind,
        val httpStatus: Int? = null,
        val platformCode: Int? = null
    ) : PublicReplyFetchResult
}

internal sealed interface DialogCursorFetchResult {
    data class Ok(
        val replyRpids: Set<Long>,
        val invisibleRpids: Set<Long>,
        val itemCount: Int
    ) : DialogCursorFetchResult

    data class Failed(
        val failure: ObservationFailureKind,
        val httpStatus: Int? = null,
        val platformCode: Int? = null
    ) : DialogCursorFetchResult
}

internal sealed interface JumpPageFetchResult {
    data class Ok(
        val foundTop: Boolean,
        val foundNested: Boolean,
        val targetInvisible: Boolean,
        val topCount: Int
    ) : JumpPageFetchResult {
        val found: Boolean get() = foundTop || foundNested
    }

    data class Failed(
        val failure: ObservationFailureKind,
        val httpStatus: Int? = null,
        val platformCode: Int? = null
    ) : JumpPageFetchResult
}

/**
 * Unauthenticated, zero-account, read-only multi-endpoint client for Bilibili's public reply APIs:
 * - `/x/v2/reply/main?seek_rpid=...` (targeted server-side lookup for root & deep sub-replies + `data.control`)
 * - `/x/v2/reply/reply` (root existence, explicit `12006`/`12022` deletion confirmation, `pn=1` sub-replies)
 * - `/x/v2/reply/dialog/cursor` (direct conversation-chain check for deep sub-replies with `dialogId`)
 * - `/x/v2/reply/jump` (secondary fallback for root comments)
 *
 * Security & honesty invariants:
 * - Never sends `SESSDATA`, `bili_jct`, `DedeUserID`, `Authorization` or any user/account identifier.
 * - May attach only an ephemeral, public, zero-account `buvid3`/`buvid4` device fingerprint from
 *   `/x/frontend/finger/spi` when enabled.
 * - Never follows redirects, never bypasses CAPTCHA/WBI/risk-control (`412`/`429`/`-352`/`-412` report
 *   `RATE_LIMITED` honestly).
 * - Never retains comment message text, author names, MIDs, URLs or raw response bodies.
 */
internal class BilibiliPublicReplyProbe(
    @Suppress("UNUSED_PARAMETER")
    private val moduleVersion: String,
    private val fingerprint: BilibiliAnonymousFingerprint? = null,
    private val openConnection: (URL) -> HttpURLConnection = { it.openConnection() as HttpURLConnection }
) {

    fun fetchMainSeek(
        replyType: Long,
        oid: Long,
        seekRpid: Long,
        mode: Int? = MODE_TIME,
        pageSize: Int = 5,
        activeConnection: AtomicReference<HttpURLConnection?>? = null,
        isAborted: () -> Boolean
    ): MainSeekFetchResult {
        if (replyType < 0L || oid <= 0L || seekRpid <= 0L || pageSize !in 1..20) {
            return MainSeekFetchResult.Failed(ObservationFailureKind.CONTRACT_MISMATCH)
        }
        val modeParam = mode?.let { "&mode=$it" }.orEmpty()
        val endpoint = "$REPLY_MAIN_ENDPOINT?type=$replyType&oid=$oid&seek_rpid=$seekRpid$modeParam&ps=$pageSize"
        return when (val raw = executeGet(endpoint, isAborted, activeConnection)) {
            is RawHttpResult.Ok -> {
                val parsed = parseMainSeekResponse(raw.body, targetRpid = seekRpid)
                if (parsed is MainSeekFetchResult.Failed && parsed.platformCode == CODE_RISK_CONTROL) {
                    fingerprint?.invalidate()
                }
                parsed
            }
            is RawHttpResult.Failed -> MainSeekFetchResult.Failed(raw.failure, raw.httpStatus)
        }
    }

    fun fetchThreadPage(
        replyType: Long,
        oid: Long,
        rootRpid: Long,
        pageNum: Int,
        pageSize: Int,
        activeConnection: AtomicReference<HttpURLConnection?>? = null,
        isAborted: () -> Boolean
    ): PublicReplyFetchResult {
        if (replyType < 0L || oid <= 0L || rootRpid <= 0L || pageNum < 1 || pageSize !in 1..20) {
            return PublicReplyFetchResult.Failed(ObservationFailureKind.CONTRACT_MISMATCH)
        }
        val endpoint = "$REPLY_THREAD_ENDPOINT?type=$replyType&oid=$oid&root=$rootRpid&pn=$pageNum&ps=$pageSize"
        return when (val raw = executeGet(endpoint, isAborted, activeConnection)) {
            is RawHttpResult.Ok -> {
                val parsed = parseThreadResponse(
                    rawJson = raw.body,
                    expectedRootRpid = rootRpid,
                    expectedPageNum = pageNum
                )
                if (parsed is PublicReplyFetchResult.Failed && parsed.platformCode == CODE_RISK_CONTROL) {
                    fingerprint?.invalidate()
                }
                parsed
            }
            is RawHttpResult.Failed -> PublicReplyFetchResult.Failed(raw.failure, raw.httpStatus)
        }
    }

    fun fetchDialogCursor(
        replyType: Long,
        oid: Long,
        rootRpid: Long,
        dialogId: Long,
        size: Int = 20,
        activeConnection: AtomicReference<HttpURLConnection?>? = null,
        isAborted: () -> Boolean
    ): DialogCursorFetchResult {
        if (replyType < 0L || oid <= 0L || rootRpid <= 0L || dialogId <= 0L || size !in 1..30) {
            return DialogCursorFetchResult.Failed(ObservationFailureKind.CONTRACT_MISMATCH)
        }
        val endpoint = "$REPLY_DIALOG_ENDPOINT?type=$replyType&oid=$oid&root=$rootRpid&dialog=$dialogId&size=$size"
        return when (val raw = executeGet(endpoint, isAborted, activeConnection)) {
            is RawHttpResult.Ok -> {
                val parsed = parseDialogResponse(raw.body)
                if (parsed is DialogCursorFetchResult.Failed && parsed.platformCode == CODE_RISK_CONTROL) {
                    fingerprint?.invalidate()
                }
                parsed
            }
            is RawHttpResult.Failed -> DialogCursorFetchResult.Failed(raw.failure, raw.httpStatus)
        }
    }

    fun fetchJumpPage(
        replyType: Long,
        oid: Long,
        targetRpid: Long,
        pageSize: Int = 5,
        activeConnection: AtomicReference<HttpURLConnection?>? = null,
        isAborted: () -> Boolean
    ): JumpPageFetchResult {
        if (replyType < 0L || oid <= 0L || targetRpid <= 0L || pageSize !in 1..20) {
            return JumpPageFetchResult.Failed(ObservationFailureKind.CONTRACT_MISMATCH)
        }
        val endpoint = "$REPLY_JUMP_ENDPOINT?type=$replyType&oid=$oid&rpid=$targetRpid&ps=$pageSize"
        return when (val raw = executeGet(endpoint, isAborted, activeConnection)) {
            is RawHttpResult.Ok -> {
                val parsed = parseJumpResponse(raw.body, targetRpid = targetRpid)
                if (parsed is JumpPageFetchResult.Failed && parsed.platformCode == CODE_RISK_CONTROL) {
                    fingerprint?.invalidate()
                }
                parsed
            }
            is RawHttpResult.Failed -> JumpPageFetchResult.Failed(raw.failure, raw.httpStatus)
        }
    }

    private sealed interface RawHttpResult {
        data class Ok(val body: String) : RawHttpResult
        data class Failed(val failure: ObservationFailureKind, val httpStatus: Int? = null) : RawHttpResult
    }

    private fun executeGet(
        endpoint: String,
        isAborted: () -> Boolean,
        activeConnection: AtomicReference<HttpURLConnection?>?
    ): RawHttpResult {
        var connection: HttpURLConnection? = null
        try {
            if (isAborted()) return RawHttpResult.Failed(ObservationFailureKind.UNKNOWN)
            val anonCookie = fingerprint?.cookieHeaderOrNull(activeConnection, isAborted)
            if (isAborted()) return RawHttpResult.Failed(ObservationFailureKind.UNKNOWN)
            val request = openConnection(URL(endpoint)).apply {
                requestMethod = "GET"
                instanceFollowRedirects = false
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = READ_TIMEOUT_MS
                useCaches = false
                setRequestProperty("Accept", "application/json")
                setRequestProperty("User-Agent", BilibiliAnonymousFingerprint.STANDARD_USER_AGENT)
                setRequestProperty("Referer", BilibiliAnonymousFingerprint.STANDARD_REFERER)
                if (!anonCookie.isNullOrBlank()) {
                    setRequestProperty("Cookie", anonCookie)
                }
            }
            connection = request
            activeConnection?.set(request)
            if (isAborted()) return RawHttpResult.Failed(ObservationFailureKind.UNKNOWN)
            val status = request.responseCode
            when {
                status == 412 || status == 429 -> {
                    return RawHttpResult.Failed(ObservationFailureKind.RATE_LIMITED, httpStatus = status)
                }
                status == 401 || status == 403 || status == 404 -> {
                    return RawHttpResult.Failed(ObservationFailureKind.ACCESS_UNAVAILABLE, httpStatus = status)
                }
                status != 200 -> {
                    return RawHttpResult.Failed(ObservationFailureKind.HTTP_ERROR, httpStatus = status)
                }
            }
            val body = ByteArrayOutputStream()
            request.inputStream.use { input ->
                val buffer = ByteArray(8_192)
                while (true) {
                    if (isAborted()) return RawHttpResult.Failed(ObservationFailureKind.UNKNOWN)
                    val read = input.read(buffer)
                    if (read < 0) break
                    if (body.size() + read > MAX_RESPONSE_BYTES) {
                        return RawHttpResult.Failed(ObservationFailureKind.PARSE_ERROR, httpStatus = status)
                    }
                    body.write(buffer, 0, read)
                }
            }
            return RawHttpResult.Ok(body.toString("UTF-8"))
        } catch (failure: Exception) {
            return when {
                isAborted() -> RawHttpResult.Failed(ObservationFailureKind.UNKNOWN)
                failure is SocketTimeoutException -> RawHttpResult.Failed(ObservationFailureKind.TIMEOUT)
                failure is UnknownHostException || failure is SSLException || failure is IOException ->
                    RawHttpResult.Failed(ObservationFailureKind.NETWORK)
                else -> RawHttpResult.Failed(ObservationFailureKind.PARSE_ERROR)
            }
        } finally {
            activeConnection?.compareAndSet(connection, null)
            try {
                connection?.disconnect()
            } catch (_: Throwable) {
            }
        }
    }

    companion object {
        const val REPLY_MAIN_ENDPOINT = "https://api.bilibili.com/x/v2/reply/main"
        const val REPLY_THREAD_ENDPOINT = "https://api.bilibili.com/x/v2/reply/reply"
        const val REPLY_DIALOG_ENDPOINT = "https://api.bilibili.com/x/v2/reply/dialog/cursor"
        const val REPLY_JUMP_ENDPOINT = "https://api.bilibili.com/x/v2/reply/jump"
        const val MAX_RESPONSE_BYTES = 1024 * 1024

        const val MODE_TIME = 2
        const val MODE_HOT = 3

        private const val CONNECT_TIMEOUT_MS = 5_000
        private const val READ_TIMEOUT_MS = 6_000

        const val CODE_OK = 0
        const val CODE_BAD_REQUEST = -400
        const val CODE_NOT_FOUND = -404
        const val CODE_UNAUTHENTICATED = -101
        const val CODE_RISK_CONTROL = -352
        const val CODE_RATE_LIMIT_412 = -412
        const val CODE_RATE_LIMIT_509 = -509
        const val CODE_RATE_LIMIT_799 = -799
        const val CODE_THREAD_CLOSED = 12002
        const val CODE_COMMENT_MISSING = 12006
        const val CODE_INVALID_TYPE = 12009
        const val CODE_COMMENT_DELETED = 12022

        private fun mapErrorCode(code: Int): ObservationFailureKind = when (code) {
            CODE_RISK_CONTROL, CODE_RATE_LIMIT_412, CODE_RATE_LIMIT_509, CODE_RATE_LIMIT_799 ->
                ObservationFailureKind.RATE_LIMITED
            CODE_THREAD_CLOSED, CODE_UNAUTHENTICATED, CODE_NOT_FOUND ->
                ObservationFailureKind.ACCESS_UNAVAILABLE
            CODE_BAD_REQUEST, CODE_INVALID_TYPE ->
                ObservationFailureKind.CONTRACT_MISMATCH
            else -> ObservationFailureKind.UNKNOWN
        }

        internal fun parseMainSeekResponse(
            rawJson: String,
            targetRpid: Long
        ): MainSeekFetchResult {
            val rootObj = try {
                BoundedJsonParser.parseObject(rawJson)
            } catch (_: Exception) {
                return MainSeekFetchResult.Failed(ObservationFailureKind.PARSE_ERROR)
            }
            val code = (rootObj["code"] as? Long)?.toInt()
                ?: return MainSeekFetchResult.Failed(ObservationFailureKind.CONTRACT_MISMATCH)
            if (code != CODE_OK) {
                return MainSeekFetchResult.Failed(mapErrorCode(code), platformCode = code)
            }
            val dataObj = rootObj["data"] as? Map<*, *>
                ?: return MainSeekFetchResult.Failed(ObservationFailureKind.CONTRACT_MISMATCH, platformCode = code)

            val threadHealth = parseThreadHealth(dataObj["control"] as? Map<*, *>)
            var foundTop = false
            var foundNested = false
            var targetInvisible = false
            var topCount = 0
            var nestedCount = 0

            fun inspectReply(reply: Map<*, *>, isNested: Boolean) {
                val rpid = asPositiveLong(reply["rpid"])
                if (isNested) nestedCount++ else topCount++
                if (rpid == targetRpid) {
                    if (isNested) foundNested = true else foundTop = true
                    if (isReplyInvisible(reply)) targetInvisible = true
                }
                if (!isNested) {
                    val children = reply["replies"] as? List<*>
                    if (children != null) {
                        for (child in children) {
                            val childMap = child as? Map<*, *> ?: continue
                            inspectReply(childMap, isNested = true)
                        }
                    }
                }
            }

            when (val repliesRaw = dataObj["replies"]) {
                null -> Unit
                is List<*> -> {
                    for (entry in repliesRaw) {
                        val obj = entry as? Map<*, *> ?: continue
                        inspectReply(obj, isNested = false)
                    }
                }
                else -> return MainSeekFetchResult.Failed(ObservationFailureKind.CONTRACT_MISMATCH, platformCode = code)
            }
            val topReplies = dataObj["top_replies"] as? List<*>
            if (topReplies != null) {
                for (entry in topReplies) {
                    val obj = entry as? Map<*, *> ?: continue
                    inspectReply(obj, isNested = false)
                }
            }
            val topObj = dataObj["top"] as? Map<*, *>
            if (topObj != null) {
                for (key in listOf("upper", "admin", "vote")) {
                    val pinned = topObj[key] as? Map<*, *> ?: continue
                    inspectReply(pinned, isNested = false)
                }
            }
            return MainSeekFetchResult.Ok(
                foundTop = foundTop,
                foundNested = foundNested,
                targetInvisible = targetInvisible,
                threadHealth = threadHealth,
                topCount = topCount,
                nestedCount = nestedCount
            )
        }

        internal fun parseThreadResponse(
            rawJson: String,
            expectedRootRpid: Long,
            expectedPageNum: Int
        ): PublicReplyFetchResult {
            val rootObj = try {
                BoundedJsonParser.parseObject(rawJson)
            } catch (_: Exception) {
                return PublicReplyFetchResult.Failed(ObservationFailureKind.PARSE_ERROR)
            }
            val code = (rootObj["code"] as? Long)?.toInt()
                ?: return PublicReplyFetchResult.Failed(ObservationFailureKind.CONTRACT_MISMATCH)
            when (code) {
                CODE_OK -> Unit
                CODE_COMMENT_DELETED, CODE_COMMENT_MISSING ->
                    return PublicReplyFetchResult.ExplicitRemoved(platformCode = code)
                else ->
                    return PublicReplyFetchResult.Failed(mapErrorCode(code), platformCode = code)
            }

            val dataObj = rootObj["data"] as? Map<*, *>
                ?: return PublicReplyFetchResult.Failed(ObservationFailureKind.CONTRACT_MISMATCH, platformCode = code)

            val rootNodeRaw = dataObj["root"]
            val rootNode = when (rootNodeRaw) {
                null -> null
                is Map<*, *> -> rootNodeRaw
                else -> return PublicReplyFetchResult.Failed(ObservationFailureKind.CONTRACT_MISMATCH, platformCode = code)
            }

            val pageRaw = dataObj["page"]
            val pageObj = when (pageRaw) {
                null -> null
                is Map<*, *> -> pageRaw
                else -> return PublicReplyFetchResult.Failed(ObservationFailureKind.CONTRACT_MISMATCH, platformCode = code)
            }
            val pageNum = pageObj?.get("num")?.let(::asNonNegativeInt)
            val pageSize = pageObj?.get("size")?.let(::asNonNegativeInt)
            val totalCount = pageObj?.get("count")?.let(::asNonNegativeInt)
            val repliesRaw = dataObj["replies"]

            // Unauthenticated `/x/v2/reply/reply` stops serving beyond pn=1 and returns an empty
            // sentinel `{root:null, replies:[], page:{num:0,size:0,count:0}}` on code=0.
            if (expectedPageNum > 1 &&
                rootNode == null &&
                (repliesRaw == null || (repliesRaw is List<*> && repliesRaw.isEmpty())) &&
                pageNum == 0 && pageSize == 0 && totalCount == 0
            ) {
                return PublicReplyFetchResult.AnonymousPageLimit
            }

            val rootRpid = if (rootNode != null) {
                val parsed = asPositiveLong(rootNode["rpid"])
                    ?: return PublicReplyFetchResult.Failed(ObservationFailureKind.CONTRACT_MISMATCH, platformCode = code)
                if (parsed != expectedRootRpid) {
                    return PublicReplyFetchResult.Failed(ObservationFailureKind.CONTRACT_MISMATCH, platformCode = code)
                }
                parsed
            } else {
                null
            }
            val rootInvisible = rootNode != null && isReplyInvisible(rootNode)

            if (pageNum != null && pageNum != expectedPageNum) {
                return PublicReplyFetchResult.Failed(ObservationFailureKind.CONTRACT_MISMATCH, platformCode = code)
            }

            val rpids = LinkedHashSet<Long>()
            val invisibleRpids = LinkedHashSet<Long>()
            var itemCount = 0
            when (repliesRaw) {
                null -> Unit
                is List<*> -> {
                    itemCount = repliesRaw.size
                    for (entry in repliesRaw) {
                        val obj = entry as? Map<*, *> ?: continue
                        val id = asPositiveLong(obj["rpid"]) ?: continue
                        rpids.add(id)
                        if (isReplyInvisible(obj)) invisibleRpids.add(id)
                    }
                }
                else -> return PublicReplyFetchResult.Failed(ObservationFailureKind.CONTRACT_MISMATCH, platformCode = code)
            }
            // Also inspect preview children embedded on root without distorting page itemCount.
            val embeddedReplies = rootNode?.get("replies") as? List<*>
            if (embeddedReplies != null) {
                for (entry in embeddedReplies) {
                    val obj = entry as? Map<*, *> ?: continue
                    val id = asPositiveLong(obj["rpid"]) ?: continue
                    rpids.add(id)
                    if (isReplyInvisible(obj)) invisibleRpids.add(id)
                }
            }

            return PublicReplyFetchResult.Ok(
                rootRpid = rootRpid,
                rootInvisible = rootInvisible,
                replyRpids = rpids,
                invisibleRpids = invisibleRpids,
                itemCount = itemCount,
                pageNum = pageNum,
                pageSize = pageSize,
                totalCount = totalCount
            )
        }

        internal fun parseDialogResponse(rawJson: String): DialogCursorFetchResult {
            val rootObj = try {
                BoundedJsonParser.parseObject(rawJson)
            } catch (_: Exception) {
                return DialogCursorFetchResult.Failed(ObservationFailureKind.PARSE_ERROR)
            }
            val code = (rootObj["code"] as? Long)?.toInt()
                ?: return DialogCursorFetchResult.Failed(ObservationFailureKind.CONTRACT_MISMATCH)
            if (code != CODE_OK) {
                return DialogCursorFetchResult.Failed(mapErrorCode(code), platformCode = code)
            }
            val dataObj = rootObj["data"] as? Map<*, *>
                ?: return DialogCursorFetchResult.Failed(ObservationFailureKind.CONTRACT_MISMATCH, platformCode = code)
            val repliesRaw = dataObj["replies"]
            val rpids = LinkedHashSet<Long>()
            val invisibleRpids = LinkedHashSet<Long>()
            var itemCount = 0
            when (repliesRaw) {
                null -> Unit
                is List<*> -> {
                    itemCount = repliesRaw.size
                    for (entry in repliesRaw) {
                        val obj = entry as? Map<*, *> ?: continue
                        val id = asPositiveLong(obj["rpid"]) ?: continue
                        rpids.add(id)
                        if (isReplyInvisible(obj)) invisibleRpids.add(id)
                    }
                }
                else -> return DialogCursorFetchResult.Failed(ObservationFailureKind.CONTRACT_MISMATCH, platformCode = code)
            }
            return DialogCursorFetchResult.Ok(
                replyRpids = rpids,
                invisibleRpids = invisibleRpids,
                itemCount = itemCount
            )
        }

        internal fun parseJumpResponse(
            rawJson: String,
            targetRpid: Long
        ): JumpPageFetchResult {
            val rootObj = try {
                BoundedJsonParser.parseObject(rawJson)
            } catch (_: Exception) {
                return JumpPageFetchResult.Failed(ObservationFailureKind.PARSE_ERROR)
            }
            val code = (rootObj["code"] as? Long)?.toInt()
                ?: return JumpPageFetchResult.Failed(ObservationFailureKind.CONTRACT_MISMATCH)
            if (code != CODE_OK) {
                return JumpPageFetchResult.Failed(mapErrorCode(code), platformCode = code)
            }
            val dataObj = rootObj["data"] as? Map<*, *>
                ?: return JumpPageFetchResult.Failed(ObservationFailureKind.CONTRACT_MISMATCH, platformCode = code)
            var foundTop = false
            var foundNested = false
            var targetInvisible = false
            var topCount = 0
            when (val repliesRaw = dataObj["replies"]) {
                null -> Unit
                is List<*> -> {
                    topCount = repliesRaw.size
                    for (entry in repliesRaw) {
                        val obj = entry as? Map<*, *> ?: continue
                        if (asPositiveLong(obj["rpid"]) == targetRpid) {
                            foundTop = true
                            if (isReplyInvisible(obj)) targetInvisible = true
                        }
                        val children = obj["replies"] as? List<*> ?: continue
                        for (child in children) {
                            val childObj = child as? Map<*, *> ?: continue
                            if (asPositiveLong(childObj["rpid"]) == targetRpid) {
                                foundNested = true
                                if (isReplyInvisible(childObj)) targetInvisible = true
                            }
                        }
                    }
                }
                else -> return JumpPageFetchResult.Failed(ObservationFailureKind.CONTRACT_MISMATCH, platformCode = code)
            }
            return JumpPageFetchResult.Ok(
                foundTop = foundTop,
                foundNested = foundNested,
                targetInvisible = targetInvisible,
                topCount = topCount
            )
        }

        internal fun parseThreadHealth(control: Map<*, *>?): PluginCommentThreadHealth {
            if (control == null) return PluginCommentThreadHealth.UNKNOWN
            if (control["input_disable"] == true) return PluginCommentThreadHealth.INPUT_DISABLED
            if (control["web_selection"] == true) return PluginCommentThreadHealth.SELECTION_ONLY
            return PluginCommentThreadHealth.NORMAL
        }

        private fun isReplyInvisible(reply: Map<*, *>): Boolean {
            if (reply["invisible"] == true) return true
            val control = reply["reply_control"] as? Map<*, *>
            return control?.get("invisible") == true || control?.get("blocked") == true
        }

        private fun asPositiveLong(value: Any?): Long? {
            val number = when (value) {
                is Long -> value
                is Int -> value.toLong()
                is String -> value.toLongOrNull()
                else -> null
            }
            return number?.takeIf { it > 0L }
        }

        private fun asNonNegativeInt(value: Any?): Int? = when (value) {
            is Long -> value.takeIf { it in 0L..Int.MAX_VALUE.toLong() }?.toInt()
            is Int -> value.takeIf { it >= 0 }
            is String -> value.toIntOrNull()?.takeIf { it >= 0 }
            else -> null
        }
    }
}

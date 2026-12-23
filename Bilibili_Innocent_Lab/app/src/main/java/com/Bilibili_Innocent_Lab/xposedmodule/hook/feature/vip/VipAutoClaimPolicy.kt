// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.vip

import org.json.JSONObject
import java.security.MessageDigest
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * 大会员自动领取（每日经验 / 每月 B 币券）纯策略层：
 * - 自定义 access_key 格式校验与清洗；
 * - 凭据来源决策（自定义优先，否则复用已授权的当前账号；无痕模式一律停用）；
 * - 北京时间（UTC+8）自然日 / 自然月周期键与单向哈希分桶（落盘绝不保存令牌/mid 原文）；
 * - `/x/vip/privilege/my` 权益状态解析与 `/x/vip/experience/add`、`/x/vip/privilege/receive` 响应分类与退避。
 */
internal object VipAutoClaimPolicy {
    const val CUSTOM_ACCESS_KEY_MIN_LENGTH = 16
    const val CUSTOM_ACCESS_KEY_MAX_LENGTH = 128

    const val STARTUP_DELAY_MS = 10_000L
    const val RESUME_TRIGGER_DELAY_MS = 4_000L
    const val MIN_RETRY_INTERVAL_MS = 5 * 60_000L
    const val WATCH_TASK_RETRY_MS = 10 * 60_000L
    const val RATE_LIMIT_BACKOFF_MS = 30 * 60_000L
    const val AUTH_FAILURE_BACKOFF_MS = 2 * 60 * 60_000L
    const val NON_VIP_BACKOFF_MS = 6 * 60 * 60_000L
    const val MAX_ATTEMPTS_PER_DAY = 6
    const val MAX_PERSISTED_BUCKETS = 8

    const val PRIVILEGE_TYPE_BCOIN = 1
    const val PRIVILEGE_TYPE_EXPERIENCE = 9

    const val PRIVILEGE_STATE_CLAIMABLE = 0
    const val PRIVILEGE_STATE_CLAIMED = 1
    const val PRIVILEGE_STATE_INCOMPLETE = 2

    private val CUSTOM_KEY_PATTERN = Regex("^[A-Za-z0-9._-]+$")
    private val COOKIE_VALUE_PATTERN = Regex("^[\\x21\\x23-\\x2B\\x2D-\\x3A\\x3C-\\x5B\\x5D-\\x7E]+$")
    private val BEIJING_OFFSET = ZoneOffset.ofHours(8)
    private val DAY_FORMATTER = DateTimeFormatter.ofPattern("yyyyMMdd", Locale.ROOT)
    private val MONTH_FORMATTER = DateTimeFormatter.ofPattern("yyyyMM", Locale.ROOT)

    enum class CredentialSource {
        CUSTOM_ACCESS_KEY,
        CURRENT_ACCOUNT,
        UNAVAILABLE
    }

    sealed interface CustomAccessKeyValidation {
        data object Empty : CustomAccessKeyValidation
        data class Valid(val normalized: String) : CustomAccessKeyValidation
        data object InvalidLength : CustomAccessKeyValidation
        data object InvalidCharacters : CustomAccessKeyValidation
    }

    enum class SkipReason {
        ALREADY_SATISFIED,
        NON_VIP_TODAY,
        COOLDOWN,
        DAILY_CAP_REACHED
    }

    enum class ClaimKind {
        EXPERIENCE,
        BCOIN
    }

    data class WebSessionCookies(
        val sessdata: String,
        val biliJct: String
    ) {
        fun cookieHeader(): String = "SESSDATA=$sessdata; bili_jct=$biliJct"
    }

    data class AccountClaimRecord(
        val expClaimedDay: String = "",
        val expNextAllowedAtMs: Long = 0L,
        val bcoinClaimedMonth: String = "",
        val bcoinClaimedUntilMs: Long = 0L,
        val bcoinNextAllowedAtMs: Long = 0L,
        val nonVipCheckedDay: String = "",
        val globalBackoffUntilMs: Long = 0L,
        val attemptDay: String = "",
        val attemptCount: Int = 0,
        val updatedAtMs: Long = 0L
    )

    data class VipStatusSnapshot(
        val isLogin: Boolean,
        val vipStatus: Int,
        val vipType: Int
    ) {
        val isVipActive: Boolean get() = isLogin && vipStatus == 1 && vipType > 0
    }

    sealed interface VipStatusResult {
        data class Ok(val status: VipStatusSnapshot) : VipStatusResult
        data object AuthFailed : VipStatusResult
        data object RateLimited : VipStatusResult
        data class Error(val code: String) : VipStatusResult
    }

    data class PrivilegeSnapshot(
        val isVipActive: Boolean,
        val vipType: Int,
        val bcoinState: Int?,
        val bcoinPeriodEndMs: Long,
        val experienceState: Int?
    )

    sealed interface PrivilegeMyResult {
        data class Ok(val snapshot: PrivilegeSnapshot) : PrivilegeMyResult
        data object AuthFailed : PrivilegeMyResult
        data object RateLimited : PrivilegeMyResult
        data class Error(val code: String) : PrivilegeMyResult
    }

    sealed interface ClaimActionResult {
        data object Claimed : ClaimActionResult
        data object AlreadyClaimed : ClaimActionResult
        data object AuthFailed : ClaimActionResult
        data object RateLimited : ClaimActionResult
        data class DeferredRetry(val code: Int) : ClaimActionResult
        data class NetworkError(val reason: String) : ClaimActionResult
    }

    fun validateCustomAccessKeyInput(raw: String?): CustomAccessKeyValidation {
        val trimmed = raw?.trim().orEmpty()
        if (trimmed.isEmpty()) return CustomAccessKeyValidation.Empty
        if (trimmed.length !in CUSTOM_ACCESS_KEY_MIN_LENGTH..CUSTOM_ACCESS_KEY_MAX_LENGTH) {
            return CustomAccessKeyValidation.InvalidLength
        }
        if (!CUSTOM_KEY_PATTERN.matches(trimmed)) {
            return CustomAccessKeyValidation.InvalidCharacters
        }
        return CustomAccessKeyValidation.Valid(trimmed)
    }

    fun sanitizeCustomAccessKey(raw: String?): String =
        (validateCustomAccessKeyInput(raw) as? CustomAccessKeyValidation.Valid)?.normalized.orEmpty()

    fun hasValidCustomAccessKey(raw: String?): Boolean = sanitizeCustomAccessKey(raw).isNotEmpty()

    fun resolveCredentialSource(
        customAccessKey: String?,
        accessKeyAuthorized: Boolean,
        noLoginEnabled: Boolean = false,
        incognitoEnabled: Boolean = false
    ): CredentialSource {
        if (incognitoEnabled) return CredentialSource.UNAVAILABLE
        if (hasValidCustomAccessKey(customAccessKey)) return CredentialSource.CUSTOM_ACCESS_KEY
        if (!noLoginEnabled && accessKeyAuthorized) return CredentialSource.CURRENT_ACCOUNT
        return CredentialSource.UNAVAILABLE
    }

    fun beijingDayKey(nowMs: Long): String =
        Instant.ofEpochMilli(nowMs).atOffset(BEIJING_OFFSET).format(DAY_FORMATTER)

    fun beijingMonthKey(nowMs: Long): String =
        Instant.ofEpochMilli(nowMs).atOffset(BEIJING_OFFSET).format(MONTH_FORMATTER)

    fun nextBeijingMidnightMs(nowMs: Long): Long =
        Instant.ofEpochMilli(nowMs)
            .atOffset(BEIJING_OFFSET)
            .toLocalDate()
            .plusDays(1)
            .atStartOfDay()
            .toInstant(BEIJING_OFFSET)
            .toEpochMilli()

    fun nextBeijingMonthStartMs(nowMs: Long): Long =
        Instant.ofEpochMilli(nowMs)
            .atOffset(BEIJING_OFFSET)
            .toLocalDate()
            .withDayOfMonth(1)
            .plusMonths(1)
            .atStartOfDay()
            .toInstant(BEIJING_OFFSET)
            .toEpochMilli()

    fun nextPeriodBoundaryMs(
        wantExperience: Boolean,
        wantBcoin: Boolean,
        nowMs: Long
    ): Long = when {
        wantExperience -> nextBeijingMidnightMs(nowMs)
        wantBcoin -> nextBeijingMonthStartMs(nowMs)
        else -> nextBeijingMidnightMs(nowMs)
    }

    /** 仅存单向哈希前 16 位 hex，落盘状态绝不暴露 access_key / mid / Cookie 原文。 */
    fun accountBucket(sourceTag: String, identityMaterial: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest("$sourceTag:$identityMaterial".toByteArray(Charsets.UTF_8))
        val hex = buildString(16) {
            for (i in 0 until 8) {
                val b = digest[i].toInt() and 0xFF
                append(HEX_CHARS[b ushr 4])
                append(HEX_CHARS[b and 0x0F])
            }
        }
        return "${sourceTag}_$hex"
    }

    fun isExperienceClaimedForDay(record: AccountClaimRecord, nowMs: Long): Boolean =
        record.expClaimedDay == beijingDayKey(nowMs)

    fun isBcoinClaimedForPeriod(record: AccountClaimRecord, nowMs: Long): Boolean {
        val monthKey = beijingMonthKey(nowMs)
        if (record.bcoinClaimedMonth == monthKey) return true
        return record.bcoinClaimedUntilMs > 0L && nowMs < record.bcoinClaimedUntilMs
    }

    fun isSatisfiedForCurrentPeriod(
        record: AccountClaimRecord,
        wantExperience: Boolean,
        wantBcoin: Boolean,
        nowMs: Long
    ): Boolean {
        val expDone = !wantExperience || isExperienceClaimedForDay(record, nowMs)
        val bcoinDone = !wantBcoin || isBcoinClaimedForPeriod(record, nowMs)
        return expDone && bcoinDone
    }

    fun isNonVipForDay(record: AccountClaimRecord, nowMs: Long): Boolean =
        record.nonVipCheckedDay == beijingDayKey(nowMs)

    fun isExperienceDue(record: AccountClaimRecord, wantExperience: Boolean, nowMs: Long): Boolean {
        if (!wantExperience || isExperienceClaimedForDay(record, nowMs) || isNonVipForDay(record, nowMs)) return false
        return nowMs >= maxOf(record.globalBackoffUntilMs, record.expNextAllowedAtMs)
    }

    fun isBcoinDue(record: AccountClaimRecord, wantBcoin: Boolean, nowMs: Long): Boolean {
        if (!wantBcoin || isBcoinClaimedForPeriod(record, nowMs) || isNonVipForDay(record, nowMs)) return false
        return nowMs >= maxOf(record.globalBackoffUntilMs, record.bcoinNextAllowedAtMs)
    }

    fun nextDueTimestampMs(
        record: AccountClaimRecord,
        wantExperience: Boolean,
        wantBcoin: Boolean,
        nowMs: Long
    ): Long {
        if (isNonVipForDay(record, nowMs)) {
            return maxOf(record.globalBackoffUntilMs, nextBeijingMidnightMs(nowMs))
        }
        if (isSatisfiedForCurrentPeriod(record, wantExperience, wantBcoin, nowMs)) {
            return nextPeriodBoundaryMs(wantExperience, wantBcoin, nowMs)
        }
        val candidates = mutableListOf<Long>()
        if (wantExperience && !isExperienceClaimedForDay(record, nowMs)) {
            candidates += maxOf(record.globalBackoffUntilMs, record.expNextAllowedAtMs)
        }
        if (wantBcoin && !isBcoinClaimedForPeriod(record, nowMs)) {
            candidates += maxOf(record.globalBackoffUntilMs, record.bcoinNextAllowedAtMs)
        }
        return candidates.minOrNull() ?: nextPeriodBoundaryMs(wantExperience, wantBcoin, nowMs)
    }

    fun shouldSkipAttempt(
        record: AccountClaimRecord,
        wantExperience: Boolean,
        wantBcoin: Boolean,
        nowMs: Long
    ): SkipReason? {
        if (!wantExperience && !wantBcoin) return SkipReason.ALREADY_SATISFIED
        if (isSatisfiedForCurrentPeriod(record, wantExperience, wantBcoin, nowMs)) {
            return SkipReason.ALREADY_SATISFIED
        }
        if (isNonVipForDay(record, nowMs)) {
            return SkipReason.NON_VIP_TODAY
        }
        if (!isExperienceDue(record, wantExperience, nowMs) && !isBcoinDue(record, wantBcoin, nowMs)) {
            return SkipReason.COOLDOWN
        }
        val today = beijingDayKey(nowMs)
        if (record.attemptDay == today && record.attemptCount >= MAX_ATTEMPTS_PER_DAY) {
            return SkipReason.DAILY_CAP_REACHED
        }
        return null
    }

    fun recordAttemptStarted(record: AccountClaimRecord, nowMs: Long): AccountClaimRecord {
        val today = beijingDayKey(nowMs)
        val count = if (record.attemptDay == today) record.attemptCount + 1 else 1
        return record.copy(
            attemptDay = today,
            attemptCount = count,
            globalBackoffUntilMs = maxOf(record.globalBackoffUntilMs, nowMs + MIN_RETRY_INTERVAL_MS),
            updatedAtMs = nowMs
        )
    }

    fun buildSsoParams(
        accessKey: String,
        nowMs: Long,
        appKey: String? = null
    ): LinkedHashMap<String, String> = linkedMapOf<String, String>().apply {
        put("access_key", accessKey)
        if (!appKey.isNullOrBlank()) {
            put("appkey", appKey.trim())
        }
        put("gourl", "https://www.bilibili.com")
        put("mobi_app", "android")
        put("platform", "android")
        put("ts", (nowMs / 1000L).coerceAtLeast(0L).toString())
        put("webview_cookie", "1")
    }

    fun sanitizeCookieValue(raw: String?): String? {
        val trimmed = raw?.trim().orEmpty()
        if (trimmed.isEmpty() || trimmed.equals("deleted", ignoreCase = true)) return null
        if (trimmed.length > 512) return null
        if (!COOKIE_VALUE_PATTERN.matches(trimmed)) return null
        return trimmed
    }

    fun extractWebCookiesFromSetCookieHeaders(headers: List<String>): WebSessionCookies? {
        var sessdata: String? = null
        var biliJct: String? = null
        headers.forEach { header ->
            val firstSegment = header.substringBefore(';').trim()
            val eq = firstSegment.indexOf('=')
            if (eq <= 0) return@forEach
            val name = firstSegment.substring(0, eq).trim()
            val value = sanitizeCookieValue(firstSegment.substring(eq + 1)) ?: return@forEach
            when (name) {
                "SESSDATA" -> sessdata = value
                "bili_jct" -> biliJct = value
            }
        }
        val s = sessdata ?: return null
        val c = biliJct ?: return null
        return WebSessionCookies(sessdata = s, biliJct = c)
    }

    fun parseNavVipStatusResponse(body: String): VipStatusResult {
        val root = runCatching { JSONObject(body) }.getOrNull()
            ?: return VipStatusResult.Error("invalid_json")
        if (!root.has("code")) return VipStatusResult.Error("missing_code")
        val code = root.optInt("code", Int.MIN_VALUE)
        when (code) {
            0 -> Unit
            -101, -111 -> return VipStatusResult.AuthFailed
            -412, -352, -509, 6034007, 69800 -> return VipStatusResult.RateLimited
            else -> return VipStatusResult.Error("api_$code")
        }
        val data = root.optJSONObject("data") ?: return VipStatusResult.Error("missing_data")
        if (!data.optBoolean("isLogin", false)) {
            return VipStatusResult.AuthFailed
        }
        val nestedVip = data.optJSONObject("vip")
        val hasVipFields = data.has("vipStatus") || data.has("vipType") || nestedVip != null
        if (!hasVipFields) {
            return VipStatusResult.Error("missing_vip_fields")
        }
        val vipStatus = if (data.has("vipStatus")) {
            data.optInt("vipStatus", 0)
        } else {
            nestedVip?.optInt("status", 0) ?: 0
        }
        val vipType = if (data.has("vipType")) {
            data.optInt("vipType", 0)
        } else {
            nestedVip?.optInt("type", 0) ?: 0
        }
        return VipStatusResult.Ok(
            VipStatusSnapshot(
                isLogin = true,
                vipStatus = vipStatus,
                vipType = vipType
            )
        )
    }

    fun parsePrivilegeMyResponse(body: String): PrivilegeMyResult {
        val root = runCatching { JSONObject(body) }.getOrNull()
            ?: return PrivilegeMyResult.Error("invalid_json")
        if (!root.has("code")) return PrivilegeMyResult.Error("missing_code")
        val code = root.optInt("code", Int.MIN_VALUE)
        when (code) {
            0 -> Unit
            -101, -111 -> return PrivilegeMyResult.AuthFailed
            -412, -352, -509, 6034007, 69800 -> return PrivilegeMyResult.RateLimited
            else -> return PrivilegeMyResult.Error("api_$code")
        }
        val data = root.optJSONObject("data") ?: return PrivilegeMyResult.Error("missing_data")
        val list = data.optJSONArray("list")
        var bcoinState: Int? = null
        var bcoinPeriodEndMs = 0L
        var experienceState: Int? = null
        var listVipType = 0
        if (list != null) {
            for (i in 0 until list.length()) {
                val item = list.optJSONObject(i) ?: continue
                val type = item.optInt("type", -1)
                val state = if (item.has("state")) item.optInt("state", -1) else -1
                val itemVipType = item.optInt("vip_type", 0)
                if (itemVipType > listVipType) listVipType = itemVipType
                if (type == PRIVILEGE_TYPE_BCOIN && state >= 0) {
                    bcoinState = state
                    val periodEndSec = item.optLong("period_end_unix", 0L)
                    if (periodEndSec > 0L) {
                        bcoinPeriodEndMs = periodEndSec * 1000L
                    }
                } else if (type == PRIVILEGE_TYPE_EXPERIENCE && state >= 0) {
                    experienceState = state
                }
            }
        }
        val topVipType = data.optInt("vip_type", 0)
        val hasVipStatus = data.has("vip_status")
        val hasIsVip = data.has("is_vip")
        val hasTopVipType = data.has("vip_type")
        val isVipActive = when {
            hasVipStatus -> {
                val statusActive = data.optInt("vip_status", 0) == 1
                val typeActive = if (hasTopVipType) topVipType > 0 else true
                statusActive && typeActive
            }

            hasIsVip -> {
                val flagActive = data.optBoolean("is_vip", false)
                val typeActive = if (hasTopVipType) topVipType > 0 else true
                flagActive && typeActive
            }

            hasTopVipType -> topVipType > 0
            else -> bcoinState != null || experienceState != null
        }
        val vipType = if (hasTopVipType) topVipType else listVipType
        return PrivilegeMyResult.Ok(
            PrivilegeSnapshot(
                isVipActive = isVipActive,
                vipType = vipType,
                bcoinState = bcoinState,
                bcoinPeriodEndMs = bcoinPeriodEndMs,
                experienceState = experienceState
            )
        )
    }

    fun parseClaimActionResponse(body: String, kind: ClaimKind): ClaimActionResult {
        val root = runCatching { JSONObject(body) }.getOrNull()
            ?: return ClaimActionResult.NetworkError("invalid_json")
        if (!root.has("code")) return ClaimActionResult.NetworkError("missing_code")
        val code = root.optInt("code", Int.MIN_VALUE)
        return when (code) {
            0 -> ClaimActionResult.Claimed
            -101, -111 -> ClaimActionResult.AuthFailed
            -412, -352, -509 -> ClaimActionResult.RateLimited
            else -> when (kind) {
                ClaimKind.EXPERIENCE -> when (code) {
                    69198 -> ClaimActionResult.AlreadyClaimed
                    6034007 -> ClaimActionResult.RateLimited
                    else -> ClaimActionResult.DeferredRetry(code)
                }
                ClaimKind.BCOIN -> when (code) {
                    69801 -> ClaimActionResult.AlreadyClaimed
                    69800 -> ClaimActionResult.RateLimited
                    else -> ClaimActionResult.DeferredRetry(code)
                }
            }
        }
    }

    private val HEX_CHARS = "0123456789abcdef".toCharArray()
}

// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.bilab.plugin.comment.visibility

import com.bilab.plugin.comment.visibility.evidence.EvidencePolicy

/**
 * Parsed runtime settings for the comment visibility plugin.
 */
internal data class CommentVisibilityConfig(
    val freshnessWindowMillis: Long = DEFAULT_FRESHNESS_WINDOW_MS,
    val autoCheckOnSend: Boolean = DEFAULT_AUTO_CHECK_ON_SEND,
    val delayedRecheckDelayMillis: Long = DEFAULT_RECHECK_DELAY_MS,
    val anonymousFingerprintEnabled: Boolean = DEFAULT_ANONYMOUS_FINGERPRINT,
    val maxPublicPages: Int = DEFAULT_MAX_PUBLIC_PAGES,
    val pageSize: Int = DEFAULT_PAGE_SIZE,
    val pageDelayMillis: Long = DEFAULT_PAGE_DELAY_MS
) {
    fun toEvidencePolicy(): EvidencePolicy = EvidencePolicy(
        freshnessWindowMillis = freshnessWindowMillis,
        maxEventAgeMillis = maxOf(freshnessWindowMillis * 2L, DEFAULT_MAX_EVENT_AGE_MS)
    )

    companion object {
        const val KEY_FRESHNESS = "plg.com.bilab.plugin.comment.visibility.freshness"
        const val KEY_AUTO_CHECK_ON_SEND = "plg.com.bilab.plugin.comment.visibility.auto_check_on_send"
        const val KEY_RECHECK_DELAY = "plg.com.bilab.plugin.comment.visibility.recheck_delay"
        const val KEY_ANONYMOUS_FINGERPRINT = "plg.com.bilab.plugin.comment.visibility.anonymous_fingerprint"

        const val OPTION_1_MIN = "1 分钟"
        const val OPTION_5_MIN = "5 分钟"
        const val OPTION_15_MIN = "15 分钟"

        const val RECHECK_OFF = "关闭"
        const val RECHECK_30_SEC = "30 秒"
        const val RECHECK_60_SEC = "60 秒"
        const val RECHECK_180_SEC = "180 秒"

        const val DEFAULT_FRESHNESS_WINDOW_MS = 300_000L
        const val DEFAULT_AUTO_CHECK_ON_SEND = true
        const val DEFAULT_RECHECK_DELAY_MS = 60_000L
        const val DEFAULT_ANONYMOUS_FINGERPRINT = true
        const val DEFAULT_MAX_EVENT_AGE_MS = 600_000L
        const val DEFAULT_MAX_APPLIED_EVENTS = 64
        const val DEFAULT_MAX_PUBLIC_PAGES = 1
        const val DEFAULT_PAGE_SIZE = 20
        const val DEFAULT_PAGE_DELAY_MS = 180L

        fun fromSettings(settings: Map<String, String>): CommentVisibilityConfig {
            val freshnessRaw = settings[KEY_FRESHNESS]?.trim()
            val windowMs = when (freshnessRaw) {
                OPTION_1_MIN, "1m", "60", "60000" -> 60_000L
                OPTION_5_MIN, "5m", "300", "300000", null, "" -> DEFAULT_FRESHNESS_WINDOW_MS
                OPTION_15_MIN, "15m", "900", "900000" -> 900_000L
                else -> DEFAULT_FRESHNESS_WINDOW_MS
            }
            val autoCheck = parseBoolean(settings[KEY_AUTO_CHECK_ON_SEND], DEFAULT_AUTO_CHECK_ON_SEND)
            val recheckRaw = settings[KEY_RECHECK_DELAY]?.trim()
            val recheckMs = when (recheckRaw) {
                RECHECK_OFF, "off", "0", "false" -> 0L
                RECHECK_30_SEC, "30s", "30", "30000" -> 30_000L
                RECHECK_60_SEC, "60s", "60", "60000", null, "" -> DEFAULT_RECHECK_DELAY_MS
                RECHECK_180_SEC, "180s", "180", "180000" -> 180_000L
                else -> DEFAULT_RECHECK_DELAY_MS
            }
            val anonFp = parseBoolean(settings[KEY_ANONYMOUS_FINGERPRINT], DEFAULT_ANONYMOUS_FINGERPRINT)
            return CommentVisibilityConfig(
                freshnessWindowMillis = windowMs,
                autoCheckOnSend = autoCheck,
                delayedRecheckDelayMillis = recheckMs,
                anonymousFingerprintEnabled = anonFp
            )
        }

        private fun parseBoolean(raw: String?, defaultValue: Boolean): Boolean = when (raw?.trim()?.lowercase()) {
            "true", "1", "yes", "on" -> true
            "false", "0", "no", "off" -> false
            else -> defaultValue
        }
    }
}

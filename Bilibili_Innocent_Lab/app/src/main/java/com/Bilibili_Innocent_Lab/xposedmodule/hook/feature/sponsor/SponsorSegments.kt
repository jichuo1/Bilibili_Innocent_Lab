// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.sponsor

import java.security.MessageDigest
import kotlin.math.abs

internal data class SponsorVideoId(val bvid: String, val cid: Long) {
    init { require(BVID.matches(bvid) && cid > 0) }
    val hashPrefix: String get() = MessageDigest.getInstance("SHA-256")
        .digest(bvid.toByteArray(Charsets.UTF_8)).take(2).joinToString("") { "%02x".format(it) }

    companion object {
        private val BVID = Regex("BV[0-9A-Za-z]{10}")
        private const val MAX_AID = 2_251_799_813_685_248L
        private const val XOR_CODE = 23_442_827_791_579L
        private const val ALPHABET = "FcwAPNKTMug3GV5Lj7EJnHpWsx4tb8haYeviqBz6rkCy12mUSDQX9RdoZf"

        /** 与 BilibiliSponsorBlock 的 bvidAvidUtils 相同的编号映射，不请求额外接口。 */
        fun bvidFromAvid(avid: Long): String? {
            if (avid <= 0 || avid >= MAX_AID) return null
            val chars = "BV1000000000".toCharArray()
            var value = (MAX_AID or avid) xor XOR_CODE
            for (index in 11 downTo 3) {
                chars[index] = ALPHABET[(value % 58).toInt()]
                value /= 58
            }
            val third = chars[3]; chars[3] = chars[9]; chars[9] = third
            val fourth = chars[4]; chars[4] = chars[7]; chars[7] = fourth
            return String(chars)
        }
    }
}

internal data class SponsorSegment(val uuid: String, val startMs: Long, val endMs: Long, val declaredDurationMs: Long) {
    fun fits(durationMs: Long): Boolean = durationMs in 1..Int.MAX_VALUE.toLong() &&
        startMs >= 0 && startMs < endMs && endMs <= durationMs &&
        (declaredDurationMs == 0L || abs(declaredDurationMs - durationMs) <= 2_000L)
}

internal sealed interface SponsorFetchResult {
    /** [origin] 为空表示刚从网络解析；`disk` 是未过期的本地缓存，`disk-stale` 是联网失败后退回的较旧缓存。 */
    data class Available(val segments: List<SponsorSegment>, val summary: SponsorParseSummary? = null,
        val origin: String = "") : SponsorFetchResult
    data class Unavailable(val reason: String, val retryAfterMs: Long = 0) : SponsorFetchResult
}

internal data class SponsorParseSummary(val total: Int, val category: Int, val action: Int, val cid: Int, val invalid: Int)

// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.bilab.plugin.sponsorblock

import com.bilab.plugin.api.spi.PluginSponsorFetchResult
import com.bilab.plugin.api.spi.PluginSponsorParseSummary
import com.bilab.plugin.api.spi.PluginSponsorSegment
import org.json.JSONArray
import kotlin.math.roundToLong

/**
 * Strict SponsorBlock response parser matching host boundaries:
 * accepts only `category == "sponsor"`, `actionType == "skip"`, and exact `cid` match;
 * enforces bounded bucket/segment counts and rejects conflicting duplicate UUIDs.
 */
internal object SponsorBlockSegmentParser {
    private val UUID_REGEX = Regex("[A-Za-z0-9_-]{1,128}")
    private const val MAX_BUCKETS = 256
    private const val MAX_SEGMENTS = 512

    fun parseDetailed(body: String, bvid: String, cid: Long): PluginSponsorFetchResult.Available {
        val buckets = JSONArray(body)
        require(buckets.length() <= MAX_BUCKETS) { "response-budget" }
        val matches = (0 until buckets.length())
            .mapNotNull { buckets.optJSONObject(it) }
            .filter { it.optString("videoID") == bvid }
        require(matches.size <= 1) { "duplicate-video" }
        val array = matches.singleOrNull()?.getJSONArray("segments")
            ?: return PluginSponsorFetchResult.Available(
                emptyList(),
                PluginSponsorParseSummary(0, 0, 0, 0, 0)
            )
        require(array.length() <= MAX_SEGMENTS) { "segment-budget" }
        val result = LinkedHashMap<String, PluginSponsorSegment>()
        var category = 0
        var action = 0
        var cidMismatch = 0
        var invalid = 0
        for (index in 0 until array.length()) {
            val item = array.optJSONObject(index)
            if (item == null) {
                invalid++
                continue
            }
            if (item.optString("category") != "sponsor") {
                category++
                continue
            }
            if (item.optString("actionType") != "skip") {
                action++
                continue
            }
            if (item.opt("cid")?.toString()?.toLongOrNull() != cid) {
                cidMismatch++
                continue
            }
            val uuid = item.optString("UUID").takeIf(UUID_REGEX::matches)
            val range = item.optJSONArray("segment")?.takeIf { it.length() == 2 }
            val start = range?.let { millis(it.opt(0)) }
            val end = range?.let { millis(it.opt(1)) }
            val duration = millis(item.opt("videoDuration") ?: 0)
            if (uuid == null || start == null || end == null || duration == null ||
                start >= end || (duration > 0 && end > duration + 2_000)
            ) {
                invalid++
                continue
            }
            val segment = PluginSponsorSegment(uuid, start, end, duration)
            val previous = result.putIfAbsent(uuid, segment)
            require(previous == null || previous == segment) { "conflicting-segment" }
        }
        return PluginSponsorFetchResult.Available(
            result.values.sortedBy { it.startMs },
            PluginSponsorParseSummary(array.length(), category, action, cidMismatch, invalid)
        )
    }

    private fun millis(value: Any?): Long? {
        val seconds = (value as? Number)?.toDouble() ?: return null
        if (!seconds.isFinite() || seconds < 0 || seconds > Int.MAX_VALUE / 1000.0) return null
        return (seconds * 1_000).roundToLong().takeIf { it <= Int.MAX_VALUE }
    }
}

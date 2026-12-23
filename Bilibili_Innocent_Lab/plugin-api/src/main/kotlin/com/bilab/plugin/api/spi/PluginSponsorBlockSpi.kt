// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.bilab.plugin.api.spi

/**
 * Pure-JVM sponsor segment interval returned by a signed SponsorBlock plugin.
 */
data class PluginSponsorSegment(
    val uuid: String,
    val startMs: Long,
    val endMs: Long,
    val declaredDurationMs: Long
)

/**
 * Sanitized parse accounting emitted alongside accepted sponsor segments.
 */
data class PluginSponsorParseSummary(
    val total: Int,
    val category: Int,
    val action: Int,
    val cid: Int,
    val invalid: Int
)

/**
 * Result of a bounded SponsorBlock server lookup.
 */
sealed interface PluginSponsorFetchResult {
    data class Available(
        val segments: List<PluginSponsorSegment>,
        val summary: PluginSponsorParseSummary?
    ) : PluginSponsorFetchResult {
        constructor(segments: List<PluginSponsorSegment>) : this(segments, null)
    }

    data class Unavailable(
        val reason: String,
        val retryAfterMs: Long
    ) : PluginSponsorFetchResult {
        constructor(reason: String) : this(reason, 0L)
    }
}

/**
 * Cooperative cancellation token bridged from the host repository to a SponsorBlock plugin.
 */
interface PluginSponsorCancellation {
    val isCancelled: Boolean

    fun onCancel(action: () -> Unit)
}

/**
 * Active SponsorBlock query client owned by a signed SponsorBlock plugin.
 */
interface PluginSponsorBlockClient : AutoCloseable {
    fun fetch(
        bvid: String,
        cid: Long,
        hashPrefix: String,
        cancellation: PluginSponsorCancellation
    ): PluginSponsorFetchResult

    override fun close() = Unit
}

/**
 * Reflection/SPI entry factory implemented by the official SponsorBlock `.bilp v2` plugin.
 */
interface PluginSponsorBlockFactory {
    fun open(
        moduleVersion: String,
        settings: Map<String, String>
    ): PluginSponsorBlockClient
}

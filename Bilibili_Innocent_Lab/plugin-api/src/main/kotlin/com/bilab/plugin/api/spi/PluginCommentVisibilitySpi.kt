// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.bilab.plugin.api.spi

/**
 * Probe intent for one comment visibility check.
 */
enum class PluginCommentProbeMode {
    AUTO,
    MANUAL_DEEP,
    POST_SEND_INITIAL,
    POST_SEND_RECHECK
}

/**
 * Public thread health / moderation mode observed from Bilibili's reply control payload.
 */
enum class PluginCommentThreadHealth {
    UNKNOWN,
    NORMAL,
    SELECTION_ONLY,
    INPUT_DISABLED
}

/**
 * Pure-JVM anonymous visibility probe target for one explicit Bilibili comment.
 * Carries numeric discussion identifiers and local boolean signals only (never text, URLs, UIDs or cookies).
 */
data class PluginCommentProbeTarget(
    val replyType: Long,
    val oid: Long,
    val rootRpid: Long,
    val targetRpid: Long,
    val seenInCurrentView: Boolean = false,
    val filteredLocally: Boolean? = null,
    val forceRefresh: Boolean = false,
    val dialogId: Long = 0L,
    val parentRpid: Long = 0L,
    val platformMarkedInvisible: Boolean? = null,
    val sendReceiptCode: Int? = null,
    val sendAccepted: Boolean? = null,
    val probeMode: PluginCommentProbeMode = PluginCommentProbeMode.AUTO
)

/**
 * Cooperative cancellation token bridged from the host overlay or auto-probe session to the visibility plugin.
 */
interface PluginCommentProbeCancellation {
    val isCancelled: Boolean

    fun onCancel(action: () -> Unit)
}

/**
 * Conservative verdict emitted by the comment visibility plugin.
 * Absence from a complete anonymous public scan maps to [NOT_SEEN_IN_COMPLETE_SCAN] and never
 * fabricates deletion or internal moderation penalties.
 */
enum class PluginCommentVisibilityVerdict {
    PUBLIC_VISIBLE,
    NOT_SEEN_IN_COMPLETE_SCAN,
    PLATFORM_REMOVED,
    PLATFORM_SELF_ONLY,
    SEND_REJECTED,
    CURRENT_VIEW_ONLY,
    CONFLICTING_EVIDENCE,
    STALE_EVIDENCE,
    INSUFFICIENT_EVIDENCE,
    REVOKED
}

/**
 * Sanitized failure reason from an anonymous public reply lookup.
 */
enum class PluginCommentProbeFailure {
    NONE,
    NETWORK,
    TIMEOUT,
    HTTP_ERROR,
    RATE_LIMITED,
    PARSE_ERROR,
    CONTRACT_MISMATCH,
    ACCESS_UNAVAILABLE,
    CANCELLED,
    UNKNOWN
}

/**
 * Metadata-only history entry retained in memory by the visibility plugin for regression / delayed-recheck tracking.
 * Never retains comment body text, author names, MIDs, URLs or credentials.
 */
data class PluginCommentProbeHistoryEntry(
    val replyType: Long,
    val oid: Long,
    val rootRpid: Long,
    val targetRpid: Long,
    val verdict: PluginCommentVisibilityVerdict,
    val failure: PluginCommentProbeFailure = PluginCommentProbeFailure.NONE,
    val threadHealth: PluginCommentThreadHealth = PluginCommentThreadHealth.UNKNOWN,
    val observedAtEpochMs: Long = 0L,
    val recheckCount: Int = 0,
    val verdictChanged: Boolean = false,
    val previousVerdict: PluginCommentVisibilityVerdict? = null
)

/**
 * Metadata-only result of one comment visibility probe.
 */
data class PluginCommentProbeResult(
    val verdict: PluginCommentVisibilityVerdict,
    val failure: PluginCommentProbeFailure = PluginCommentProbeFailure.NONE,
    val freshnessWindowMs: Long = 300_000L,
    val seenInCurrentView: Boolean = false,
    val filteredLocally: Boolean? = null,
    val coveredPages: Int = 0,
    val totalExpectedPages: Int? = null,
    val completeScan: Boolean = false,
    val targetFoundPublic: Boolean = false,
    val isRootComment: Boolean = false,
    val platformCode: Int? = null,
    val fromCache: Boolean = false,
    val threadHealth: PluginCommentThreadHealth = PluginCommentThreadHealth.UNKNOWN,
    val probeStrategy: String = "",
    val previousVerdict: PluginCommentVisibilityVerdict? = null,
    val observedAtEpochMs: Long = 0L,
    val appealSupported: Boolean = false
)

/**
 * Active anonymous comment visibility probe client owned by the signed `.bilp v2` plugin.
 */
interface PluginCommentVisibilityClient : AutoCloseable {
    fun probe(
        target: PluginCommentProbeTarget,
        cancellation: PluginCommentProbeCancellation
    ): PluginCommentProbeResult

    fun recentHistory(limit: Int = 20): List<PluginCommentProbeHistoryEntry> = emptyList()

    fun clearHistory() = Unit

    fun isAutoCheckOnSendEnabled(): Boolean = true

    fun delayedRecheckDelayMillis(): Long = 60_000L

    fun invalidateSession() = Unit

    override fun close() = Unit
}

/**
 * Capability factory implemented inside the isolated `host.comment.visibility_evidence` payload DEX.
 */
interface PluginCommentVisibilityFactory {
    fun open(
        moduleVersion: String,
        settings: Map<String, String>
    ): PluginCommentVisibilityClient
}

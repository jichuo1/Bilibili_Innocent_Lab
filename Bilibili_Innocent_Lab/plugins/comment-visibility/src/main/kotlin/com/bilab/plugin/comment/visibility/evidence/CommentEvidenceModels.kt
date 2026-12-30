// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.bilab.plugin.comment.visibility.evidence

/**
 * Injected monotonic time source (for example `SystemClock.elapsedRealtime()` on Android,
 * or a deterministic fake clock in JVM tests). Wall-clock time is never read by the kernel.
 */
fun interface MonotonicClock {
    fun nowMillis(): Long
}

enum class SubjectKind {
    VIDEO,
    ARTICLE,
    DYNAMIC,
    OTHER
}

/**
 * Complete discussion-thread identity for one explicit target comment. Every event must match
 * both this identity and the session epoch; partial IDs or parent-only keys are never merged.
 */
data class DiscussionIdentity(
    val subjectKind: SubjectKind,
    val subjectId: Long,
    val rootCommentId: Long,
    val targetCommentId: Long
) {
    init {
        require(subjectId > 0L && rootCommentId > 0L && targetCommentId > 0L) {
            "discussion ids must be positive"
        }
    }
}

/**
 * Whether an observation comes from the current viewer's own perspective or an independent
 * public perspective (anonymous or a separate account without viewer-specific context).
 */
enum class ObservationPerspective {
    CURRENT_VIEW,
    INDEPENDENT_PUBLIC
}

enum class SendReceiptStatus {
    ACCEPTED,
    REJECTED
}

/**
 * Platform item state supplied explicitly by a direct platform response field. Callers must
 * never pass inferred values here (absence from a list is NOT an explicit platform state).
 */
enum class ExplicitPlatformState {
    PRESENT,
    REMOVED,
    SELF_ONLY
}

/**
 * Historical/latest explicit platform-side standing. Only direct platform receipts or explicit
 * platform item states can change it; observations, local filters and user imports never do.
 */
enum class PlatformStatus {
    UNKNOWN,
    SEND_ACCEPTED,
    SEND_REJECTED,
    EXPLICIT_PRESENT,
    EXPLICIT_REMOVED,
    EXPLICIT_SELF_ONLY
}

enum class LocalFilterStatus {
    UNKNOWN,
    FILTERED_LOCALLY,
    NOT_FILTERED_LOCALLY
}

/** User-supplied assertion imported from outside; always kept separate from platform state. */
enum class UserReportClaim {
    NONE,
    REPORTED_PRESENT,
    REPORTED_SELF_ONLY,
    REPORTED_MISSING,
    REPORTED_DELETED
}

enum class ObservationFailureKind {
    NETWORK,
    TIMEOUT,
    HTTP_ERROR,
    RATE_LIMITED,
    PARSE_ERROR,
    CONTRACT_MISMATCH,
    ACCESS_UNAVAILABLE,
    UNKNOWN
}

enum class EvidenceFreshness {
    NO_EVIDENCE,
    FRESH,
    EXPIRED
}

/**
 * Conservative, enum-only observation/conclusion summary.
 *
 * Absence from a complete public scan yields [NOT_SEEN_IN_COMPLETE_PUBLIC_SCAN], which is an
 * observation outcome and never asserts deletion, self-only visibility or review punishment.
 * There is intentionally no shadowban/review-penalty verdict produced from indirect signals.
 */
enum class EvidenceAssessment {
    REVOKED,
    SEND_REJECTED,
    EXPLICIT_REMOVED,
    EXPLICIT_SELF_ONLY,
    OBSERVED_PUBLIC,
    OBSERVED_CURRENT_VIEW,
    NOT_SEEN_IN_COMPLETE_PUBLIC_SCAN,
    CONFLICTING_EVIDENCE,
    STALE_EVIDENCE,
    INSUFFICIENT_EVIDENCE
}

enum class ReduceDisposition {
    APPLIED,
    DUPLICATE_IGNORED,
    OUT_OF_ORDER_IGNORED,
    REJECTED_SESSION_MISMATCH,
    REJECTED_IDENTITY_MISMATCH,
    REJECTED_REVOKED,
    REJECTED_STALE_TIMESTAMP,
    REJECTED_EVENT_EXPIRED,
    REJECTED_PAGE_OUT_OF_RANGE,
    REJECTED_INVALID_INPUT
}

/** Source family of a trace record; [USER_IMPORT] is never interchangeable with platform sources. */
enum class EvidenceChannel {
    SEND_RECEIPT,
    PLATFORM_STATE,
    CURRENT_VIEW,
    INDEPENDENT_PUBLIC,
    LOCAL_FILTER,
    USER_IMPORT,
    OBSERVATION_FAILURE,
    LIFECYCLE
}

enum class TraceOutcome {
    POSITIVE,
    NEGATIVE,
    NEUTRAL,
    FAILURE,
    REVOKED
}

data class EvidencePolicy(
    val freshnessWindowMillis: Long = 300_000L,
    val maxEventAgeMillis: Long = 600_000L,
    val maxPages: Int = 64,
    val maxTraces: Int = 16,
    val maxTrackedEventIds: Int = 128
) {
    init {
        require(freshnessWindowMillis > 0L) { "freshnessWindowMillis must be positive" }
        require(maxEventAgeMillis >= freshnessWindowMillis) { "maxEventAgeMillis must cover freshnessWindowMillis" }
        require(maxPages in 1..64) { "maxPages must be in 1..64" }
        require(maxTraces in 1..64) { "maxTraces must be in 1..64" }
        require(maxTrackedEventIds in 16..512) { "maxTrackedEventIds must be in 16..512" }
    }
}

/** Metadata-only trace: enums and monotonic timestamps only, never text, URLs or account identifiers. */
data class EvidenceTrace(
    val channel: EvidenceChannel,
    val outcome: TraceOutcome,
    val observedAtMillis: Long,
    val recordedAtMillis: Long
)

/** Bounded pagination coverage derived from fixed-size page bitmasks. */
data class PublicPaginationSummary(
    val coveredPages: Int = 0,
    val contiguousPages: Int = 0,
    val emptyPages: Int = 0,
    val failedPages: Int = 0,
    val terminalPageIndex: Int? = null,
    val cursorChainIntact: Boolean = true,
    val completeThreadCovered: Boolean = false,
    val targetFoundInCoveredPages: Boolean = false
)

sealed interface CommentEvidenceEvent {
    val eventId: Long
    val identity: DiscussionIdentity
    val sessionEpoch: Long
    val observedAtMillis: Long

    data class SendReceiptObserved(
        override val eventId: Long,
        override val identity: DiscussionIdentity,
        override val sessionEpoch: Long,
        override val observedAtMillis: Long,
        val status: SendReceiptStatus,
        val platformCode: Int? = null
    ) : CommentEvidenceEvent

    data class PlatformStateObserved(
        override val eventId: Long,
        override val identity: DiscussionIdentity,
        override val sessionEpoch: Long,
        override val observedAtMillis: Long,
        val state: ExplicitPlatformState,
        val platformCode: Int? = null
    ) : CommentEvidenceEvent

    /**
     * Non-paginated sighting. Only positive sightings establish presence; a negative non-page
     * sighting is traced but never treated as evidence of absence from the thread.
     */
    data class TargetSighted(
        override val eventId: Long,
        override val identity: DiscussionIdentity,
        override val sessionEpoch: Long,
        override val observedAtMillis: Long,
        val perspective: ObservationPerspective,
        val targetPresent: Boolean = true
    ) : CommentEvidenceEvent

    /**
     * One raw parsed page before local filtering. [targetPresent] must describe the platform
     * payload, not the post-filter UI list. [cursorContinuous] confirms no skipped cursor between
     * this page and the preceding page in the same pagination chain.
     */
    data class PageObserved(
        override val eventId: Long,
        override val identity: DiscussionIdentity,
        override val sessionEpoch: Long,
        override val observedAtMillis: Long,
        val perspective: ObservationPerspective,
        val pageIndex: Int,
        val itemCount: Int,
        val targetPresent: Boolean,
        val hasMore: Boolean,
        val cursorContinuous: Boolean = true
    ) : CommentEvidenceEvent

    data class LocalFilterObserved(
        override val eventId: Long,
        override val identity: DiscussionIdentity,
        override val sessionEpoch: Long,
        override val observedAtMillis: Long,
        val filteredLocally: Boolean
    ) : CommentEvidenceEvent

    data class UserRecordImported(
        override val eventId: Long,
        override val identity: DiscussionIdentity,
        override val sessionEpoch: Long,
        override val observedAtMillis: Long,
        val claim: UserReportClaim
    ) : CommentEvidenceEvent

    /** [pageIndex] marks a specific failed public page attempt when non-null and public. */
    data class ObservationFailed(
        override val eventId: Long,
        override val identity: DiscussionIdentity,
        override val sessionEpoch: Long,
        override val observedAtMillis: Long,
        val scope: ObservationPerspective,
        val failure: ObservationFailureKind,
        val pageIndex: Int? = null
    ) : CommentEvidenceEvent

    /** Terminal explicit invalidation for this session; late evidence is rejected afterwards. */
    data class Revoke(
        override val eventId: Long,
        override val identity: DiscussionIdentity,
        override val sessionEpoch: Long,
        override val observedAtMillis: Long
    ) : CommentEvidenceEvent
}

data class CommentEvidenceState internal constructor(
    val identity: DiscussionIdentity,
    val sessionEpoch: Long,
    val sessionStartedAtMillis: Long,
    val clockHighWaterMillis: Long,
    val updatedAtMillis: Long,
    val revoked: Boolean = false,
    val platformStatus: PlatformStatus = PlatformStatus.UNKNOWN,
    val platformStatusAtMillis: Long = -1L,
    val platformStatusEventId: Long = -1L,
    val platformCode: Int? = null,
    val publicPageAtMillis: List<Long> = emptyList(),
    val publicPageEventIds: List<Long> = emptyList(),
    val publicSuccessMask: Long = 0L,
    val publicTerminalMask: Long = 0L,
    val publicFoundMask: Long = 0L,
    val publicEmptyMask: Long = 0L,
    val publicFailedMask: Long = 0L,
    val publicCursorBrokenMask: Long = 0L,
    val lastPublicPositiveAtMillis: Long = -1L,
    val lastPublicPositiveEventId: Long = -1L,
    val currentViewSeenAtMillis: Long = -1L,
    val currentViewEventId: Long = -1L,
    val localFilterStatus: LocalFilterStatus = LocalFilterStatus.UNKNOWN,
    val localFilterAtMillis: Long = -1L,
    val localFilterEventId: Long = -1L,
    val userReport: UserReportClaim = UserReportClaim.NONE,
    val userReportAtMillis: Long = -1L,
    val userReportEventId: Long = -1L,
    val lastFailure: ObservationFailureKind? = null,
    val lastFailureAtMillis: Long = -1L,
    val lastFailureEventId: Long = -1L,
    val seenEventIds: List<Long> = emptyList(),
    val traces: List<EvidenceTrace> = emptyList(),
    val freshness: EvidenceFreshness = EvidenceFreshness.NO_EVIDENCE,
    val assessment: EvidenceAssessment = EvidenceAssessment.INSUFFICIENT_EVIDENCE,
    val pagination: PublicPaginationSummary = PublicPaginationSummary()
)

data class CommentEvidenceReduceResult(
    val state: CommentEvidenceState,
    val disposition: ReduceDisposition
) {
    val applied: Boolean get() = disposition == ReduceDisposition.APPLIED
}

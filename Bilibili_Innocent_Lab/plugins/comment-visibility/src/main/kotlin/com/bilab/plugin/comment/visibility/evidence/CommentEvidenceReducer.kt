// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.bilab.plugin.comment.visibility.evidence

/**
 * Pure-JVM, offline, deterministic evidence kernel for one target comment and its discussion thread.
 *
 * Boundaries:
 * - No Android, host, network, file, logging or plugin-SPI dependencies; no content/UID/URL/cookie fields.
 * - Monotonic clock is injected and clamped against a per-state high-water mark.
 * - Fixed-size bitmasks and capped lists bound memory regardless of event count.
 * - Observation outcomes, explicit platform standing, local filtering and user imports stay independent.
 * - Never infers deletion, self-only visibility or review punishment from absence, partial scans or failures.
 */
class CommentEvidenceReducer(
    private val clock: MonotonicClock,
    private val policy: EvidencePolicy = EvidencePolicy()
) {

    fun initialState(identity: DiscussionIdentity, sessionEpoch: Long): CommentEvidenceState {
        require(sessionEpoch >= 0L) { "sessionEpoch must be non-negative" }
        val now = clock.nowMillis().coerceAtLeast(0L)
        val base = CommentEvidenceState(
            identity = identity,
            sessionEpoch = sessionEpoch,
            sessionStartedAtMillis = now,
            clockHighWaterMillis = now,
            updatedAtMillis = now,
            publicPageAtMillis = List(policy.maxPages) { -1L },
            publicPageEventIds = List(policy.maxPages) { -1L }
        )
        return withDerived(base, now)
    }

    /** Re-evaluates time-dependent freshness/expiry without ingesting new evidence. */
    fun refresh(state: CommentEvidenceState): CommentEvidenceState {
        val now = maxOf(clock.nowMillis(), state.clockHighWaterMillis, 0L)
        return withDerived(state.copy(clockHighWaterMillis = now), now)
    }

    fun reduce(state: CommentEvidenceState, event: CommentEvidenceEvent): CommentEvidenceReduceResult {
        val now = maxOf(clock.nowMillis(), state.clockHighWaterMillis, 0L)

        fun ignored(disposition: ReduceDisposition) = CommentEvidenceReduceResult(state, disposition)

        if (event.sessionEpoch != state.sessionEpoch) return ignored(ReduceDisposition.REJECTED_SESSION_MISMATCH)
        if (event.identity != state.identity) return ignored(ReduceDisposition.REJECTED_IDENTITY_MISMATCH)
        if (state.revoked) {
            return if (event is CommentEvidenceEvent.Revoke) {
                ignored(ReduceDisposition.DUPLICATE_IGNORED)
            } else {
                ignored(ReduceDisposition.REJECTED_REVOKED)
            }
        }
        if (event.eventId < 0L || event.observedAtMillis < 0L) {
            return ignored(ReduceDisposition.REJECTED_INVALID_INPUT)
        }
        if (event.observedAtMillis < state.sessionStartedAtMillis) {
            return ignored(ReduceDisposition.REJECTED_STALE_TIMESTAMP)
        }
        if (now - event.observedAtMillis > policy.maxEventAgeMillis) {
            return ignored(ReduceDisposition.REJECTED_EVENT_EXPIRED)
        }
        if (event.eventId in state.seenEventIds) return ignored(ReduceDisposition.DUPLICATE_IGNORED)

        val effectiveAt = minOf(event.observedAtMillis, now)

        fun applyUpdate(raw: CommentEvidenceState, trace: EvidenceTrace): CommentEvidenceReduceResult {
            val seen = (raw.seenEventIds + event.eventId).takeLast(policy.maxTrackedEventIds)
            val traces = (raw.traces + trace).takeLast(policy.maxTraces)
            val next = withDerived(
                raw.copy(
                    seenEventIds = seen,
                    traces = traces,
                    clockHighWaterMillis = now,
                    updatedAtMillis = now
                ),
                now
            )
            return CommentEvidenceReduceResult(next, ReduceDisposition.APPLIED)
        }

        fun trace(channel: EvidenceChannel, outcome: TraceOutcome) =
            EvidenceTrace(channel, outcome, effectiveAt, now)

        return when (event) {
            is CommentEvidenceEvent.SendReceiptObserved -> {
                if (!isNewer(effectiveAt, event.eventId, state.platformStatusAtMillis, state.platformStatusEventId)) {
                    return ignored(ReduceDisposition.OUT_OF_ORDER_IGNORED)
                }
                val status = if (event.status == SendReceiptStatus.ACCEPTED) {
                    PlatformStatus.SEND_ACCEPTED
                } else {
                    PlatformStatus.SEND_REJECTED
                }
                applyUpdate(
                    state.copy(
                        platformStatus = status,
                        platformStatusAtMillis = effectiveAt,
                        platformStatusEventId = event.eventId,
                        platformCode = event.platformCode
                    ),
                    trace(
                        EvidenceChannel.SEND_RECEIPT,
                        if (event.status == SendReceiptStatus.ACCEPTED) TraceOutcome.POSITIVE else TraceOutcome.NEGATIVE
                    )
                )
            }

            is CommentEvidenceEvent.PlatformStateObserved -> {
                if (!isNewer(effectiveAt, event.eventId, state.platformStatusAtMillis, state.platformStatusEventId)) {
                    return ignored(ReduceDisposition.OUT_OF_ORDER_IGNORED)
                }
                val status = when (event.state) {
                    ExplicitPlatformState.PRESENT -> PlatformStatus.EXPLICIT_PRESENT
                    ExplicitPlatformState.REMOVED -> PlatformStatus.EXPLICIT_REMOVED
                    ExplicitPlatformState.SELF_ONLY -> PlatformStatus.EXPLICIT_SELF_ONLY
                }
                val outcome = if (event.state == ExplicitPlatformState.PRESENT) {
                    TraceOutcome.POSITIVE
                } else {
                    TraceOutcome.NEGATIVE
                }
                applyUpdate(
                    state.copy(
                        platformStatus = status,
                        platformStatusAtMillis = effectiveAt,
                        platformStatusEventId = event.eventId,
                        platformCode = event.platformCode
                    ),
                    trace(EvidenceChannel.PLATFORM_STATE, outcome)
                )
            }

            is CommentEvidenceEvent.TargetSighted -> {
                val channel = if (event.perspective == ObservationPerspective.INDEPENDENT_PUBLIC) {
                    EvidenceChannel.INDEPENDENT_PUBLIC
                } else {
                    EvidenceChannel.CURRENT_VIEW
                }
                if (!event.targetPresent) {
                    // Non-paginated non-sighting is inconclusive and never evidence of platform absence.
                    return applyUpdate(state, trace(channel, TraceOutcome.NEUTRAL))
                }
                if (event.perspective == ObservationPerspective.INDEPENDENT_PUBLIC) {
                    val next = if (isNewer(
                            effectiveAt, event.eventId,
                            state.lastPublicPositiveAtMillis, state.lastPublicPositiveEventId
                        )
                    ) {
                        state.copy(
                            lastPublicPositiveAtMillis = effectiveAt,
                            lastPublicPositiveEventId = event.eventId
                        )
                    } else {
                        state
                    }
                    applyUpdate(next, trace(channel, TraceOutcome.POSITIVE))
                } else {
                    val next = if (isNewer(
                            effectiveAt, event.eventId,
                            state.currentViewSeenAtMillis, state.currentViewEventId
                        )
                    ) {
                        state.copy(
                            currentViewSeenAtMillis = effectiveAt,
                            currentViewEventId = event.eventId
                        )
                    } else {
                        state
                    }
                    applyUpdate(next, trace(channel, TraceOutcome.POSITIVE))
                }
            }

            is CommentEvidenceEvent.PageObserved -> {
                if (event.pageIndex !in 0 until policy.maxPages) {
                    return ignored(ReduceDisposition.REJECTED_PAGE_OUT_OF_RANGE)
                }
                if (event.itemCount < 0) return ignored(ReduceDisposition.REJECTED_INVALID_INPUT)
                val bit = 1L shl event.pageIndex
                if (event.perspective == ObservationPerspective.INDEPENDENT_PUBLIC) {
                    if (!isNewer(
                            effectiveAt, event.eventId,
                            state.publicPageAtMillis[event.pageIndex],
                            state.publicPageEventIds[event.pageIndex]
                        )
                    ) {
                        return ignored(ReduceDisposition.OUT_OF_ORDER_IGNORED)
                    }
                    val positiveNewer = event.targetPresent && isNewer(
                        effectiveAt, event.eventId,
                        state.lastPublicPositiveAtMillis, state.lastPublicPositiveEventId
                    )
                    val next = state.copy(
                        publicPageAtMillis = withSlot(state.publicPageAtMillis, event.pageIndex, effectiveAt),
                        publicPageEventIds = withSlot(state.publicPageEventIds, event.pageIndex, event.eventId),
                        publicSuccessMask = state.publicSuccessMask or bit,
                        publicTerminalMask = putBit(state.publicTerminalMask, bit, !event.hasMore),
                        publicFoundMask = putBit(state.publicFoundMask, bit, event.targetPresent),
                        publicEmptyMask = putBit(state.publicEmptyMask, bit, event.itemCount == 0),
                        publicFailedMask = state.publicFailedMask and bit.inv(),
                        publicCursorBrokenMask = putBit(
                            state.publicCursorBrokenMask, bit, !event.cursorContinuous
                        ),
                        lastPublicPositiveAtMillis = if (positiveNewer) {
                            effectiveAt
                        } else {
                            state.lastPublicPositiveAtMillis
                        },
                        lastPublicPositiveEventId = if (positiveNewer) {
                            event.eventId
                        } else {
                            state.lastPublicPositiveEventId
                        }
                    )
                    applyUpdate(
                        next,
                        trace(
                            EvidenceChannel.INDEPENDENT_PUBLIC,
                            if (event.targetPresent) TraceOutcome.POSITIVE else TraceOutcome.NEUTRAL
                        )
                    )
                } else {
                    val next = if (event.targetPresent && isNewer(
                            effectiveAt, event.eventId,
                            state.currentViewSeenAtMillis, state.currentViewEventId
                        )
                    ) {
                        state.copy(
                            currentViewSeenAtMillis = effectiveAt,
                            currentViewEventId = event.eventId
                        )
                    } else {
                        state
                    }
                    applyUpdate(
                        next,
                        trace(
                            EvidenceChannel.CURRENT_VIEW,
                            if (event.targetPresent) TraceOutcome.POSITIVE else TraceOutcome.NEUTRAL
                        )
                    )
                }
            }

            is CommentEvidenceEvent.LocalFilterObserved -> {
                if (!isNewer(effectiveAt, event.eventId, state.localFilterAtMillis, state.localFilterEventId)) {
                    return ignored(ReduceDisposition.OUT_OF_ORDER_IGNORED)
                }
                applyUpdate(
                    state.copy(
                        localFilterStatus = if (event.filteredLocally) {
                            LocalFilterStatus.FILTERED_LOCALLY
                        } else {
                            LocalFilterStatus.NOT_FILTERED_LOCALLY
                        },
                        localFilterAtMillis = effectiveAt,
                        localFilterEventId = event.eventId
                    ),
                    trace(EvidenceChannel.LOCAL_FILTER, TraceOutcome.NEUTRAL)
                )
            }

            is CommentEvidenceEvent.UserRecordImported -> {
                if (event.claim == UserReportClaim.NONE) return ignored(ReduceDisposition.REJECTED_INVALID_INPUT)
                if (!isNewer(effectiveAt, event.eventId, state.userReportAtMillis, state.userReportEventId)) {
                    return ignored(ReduceDisposition.OUT_OF_ORDER_IGNORED)
                }
                applyUpdate(
                    state.copy(
                        userReport = event.claim,
                        userReportAtMillis = effectiveAt,
                        userReportEventId = event.eventId
                    ),
                    trace(EvidenceChannel.USER_IMPORT, TraceOutcome.NEUTRAL)
                )
            }

            is CommentEvidenceEvent.ObservationFailed -> {
                if (event.pageIndex != null && event.pageIndex !in 0 until policy.maxPages) {
                    return ignored(ReduceDisposition.REJECTED_PAGE_OUT_OF_RANGE)
                }
                var next = if (isNewer(
                        effectiveAt, event.eventId,
                        state.lastFailureAtMillis, state.lastFailureEventId
                    )
                ) {
                    state.copy(
                        lastFailure = event.failure,
                        lastFailureAtMillis = effectiveAt,
                        lastFailureEventId = event.eventId
                    )
                } else {
                    state
                }
                val failedPage = event.pageIndex
                if (event.scope == ObservationPerspective.INDEPENDENT_PUBLIC && failedPage != null) {
                    val bit = 1L shl failedPage
                    if (isNewer(
                            effectiveAt, event.eventId,
                            state.publicPageAtMillis[failedPage],
                            state.publicPageEventIds[failedPage]
                        )
                    ) {
                        // Only a newer failure invalidates cached coverage of this page.
                        next = next.copy(
                            publicPageAtMillis = withSlot(next.publicPageAtMillis, failedPage, effectiveAt),
                            publicPageEventIds = withSlot(next.publicPageEventIds, failedPage, event.eventId),
                            publicSuccessMask = next.publicSuccessMask and bit.inv(),
                            publicTerminalMask = next.publicTerminalMask and bit.inv(),
                            publicFoundMask = next.publicFoundMask and bit.inv(),
                            publicEmptyMask = next.publicEmptyMask and bit.inv(),
                            publicFailedMask = next.publicFailedMask or bit,
                            publicCursorBrokenMask = next.publicCursorBrokenMask and bit.inv()
                        )
                    }
                }
                applyUpdate(next, trace(EvidenceChannel.OBSERVATION_FAILURE, TraceOutcome.FAILURE))
            }

            is CommentEvidenceEvent.Revoke -> {
                applyUpdate(
                    state.copy(revoked = true),
                    trace(EvidenceChannel.LIFECYCLE, TraceOutcome.REVOKED)
                )
            }
        }
    }

    private fun withDerived(state: CommentEvidenceState, now: Long): CommentEvidenceState {
        var contiguous = 0
        while (
            contiguous < policy.maxPages &&
            (state.publicSuccessMask and (1L shl contiguous)) != 0L
        ) {
            contiguous++
        }
        val highestCovered = if (state.publicSuccessMask == 0L) {
            -1
        } else {
            63 - state.publicSuccessMask.countLeadingZeroBits()
        }
        val terminalPageIndex = if (
            contiguous > 0 &&
            (state.publicTerminalMask and (1L shl (contiguous - 1))) != 0L
        ) {
            contiguous - 1
        } else {
            null
        }
        val cursorChainIntact = state.publicCursorBrokenMask == 0L
        val completeThreadCovered = contiguous > 0 &&
            terminalPageIndex == contiguous - 1 &&
            highestCovered == contiguous - 1 &&
            cursorChainIntact

        var minCoveredAt = Long.MAX_VALUE
        var maxCoveredAt = -1L
        for (index in 0 until policy.maxPages) {
            if (state.publicSuccessMask and (1L shl index) != 0L) {
                val at = state.publicPageAtMillis.getOrElse(index) { -1L }
                if (at >= 0L) {
                    if (at < minCoveredAt) minCoveredAt = at
                    if (at > maxCoveredAt) maxCoveredAt = at
                }
            }
        }

        val pagination = PublicPaginationSummary(
            coveredPages = state.publicSuccessMask.countOneBits(),
            contiguousPages = contiguous,
            emptyPages = (state.publicEmptyMask and state.publicSuccessMask).countOneBits(),
            failedPages = (state.publicFailedMask and state.publicSuccessMask.inv()).countOneBits(),
            terminalPageIndex = terminalPageIndex,
            cursorChainIntact = cursorChainIntact,
            completeThreadCovered = completeThreadCovered,
            targetFoundInCoveredPages = (state.publicFoundMask and state.publicSuccessMask) != 0L
        )

        val platformFresh = state.platformStatus != PlatformStatus.UNKNOWN &&
            isFresh(state.platformStatusAtMillis, now)
        val publicPositiveFresh = state.lastPublicPositiveAtMillis >= 0L &&
            isFresh(state.lastPublicPositiveAtMillis, now)
        val publicScanFresh = maxCoveredAt >= 0L && isFresh(maxCoveredAt, now)
        val currentViewFresh = state.currentViewSeenAtMillis >= 0L &&
            isFresh(state.currentViewSeenAtMillis, now)

        val freshness = when {
            platformFresh || publicPositiveFresh || publicScanFresh || currentViewFresh ->
                EvidenceFreshness.FRESH
            state.platformStatus != PlatformStatus.UNKNOWN ||
                state.lastPublicPositiveAtMillis >= 0L ||
                maxCoveredAt >= 0L ||
                state.currentViewSeenAtMillis >= 0L -> EvidenceFreshness.EXPIRED
            else -> EvidenceFreshness.NO_EVIDENCE
        }

        val assessment = when {
            state.revoked -> EvidenceAssessment.REVOKED
            platformFresh && state.platformStatus == PlatformStatus.SEND_REJECTED ->
                EvidenceAssessment.SEND_REJECTED
            platformFresh && (
                state.platformStatus == PlatformStatus.EXPLICIT_REMOVED ||
                    state.platformStatus == PlatformStatus.EXPLICIT_SELF_ONLY
                ) -> {
                when {
                    publicPositiveFresh && state.lastPublicPositiveAtMillis > state.platformStatusAtMillis ->
                        EvidenceAssessment.CONFLICTING_EVIDENCE
                    state.platformStatus == PlatformStatus.EXPLICIT_REMOVED -> EvidenceAssessment.EXPLICIT_REMOVED
                    else -> EvidenceAssessment.EXPLICIT_SELF_ONLY
                }
            }
            else -> {
                val completeFreshAbsence = pagination.completeThreadCovered &&
                    !pagination.targetFoundInCoveredPages && publicScanFresh
                when {
                    publicPositiveFresh -> {
                        val positiveInsideAbsenceScan = completeFreshAbsence &&
                            state.lastPublicPositiveAtMillis in minCoveredAt..maxCoveredAt
                        if (positiveInsideAbsenceScan) {
                            EvidenceAssessment.CONFLICTING_EVIDENCE
                        } else {
                            EvidenceAssessment.OBSERVED_PUBLIC
                        }
                    }
                    completeFreshAbsence -> EvidenceAssessment.NOT_SEEN_IN_COMPLETE_PUBLIC_SCAN
                    currentViewFresh -> EvidenceAssessment.OBSERVED_CURRENT_VIEW
                    freshness == EvidenceFreshness.EXPIRED -> EvidenceAssessment.STALE_EVIDENCE
                    else -> EvidenceAssessment.INSUFFICIENT_EVIDENCE
                }
            }
        }

        return state.copy(freshness = freshness, assessment = assessment, pagination = pagination)
    }

    private fun isFresh(observedAtMillis: Long, now: Long): Boolean {
        if (observedAtMillis < 0L) return false
        val age = now - observedAtMillis
        return age in 0L..policy.freshnessWindowMillis
    }

    private fun isNewer(at: Long, eventId: Long, oldAt: Long, oldEventId: Long): Boolean {
        return oldAt < 0L || at > oldAt || (at == oldAt && eventId > oldEventId)
    }

    private fun putBit(mask: Long, bit: Long, enabled: Boolean): Long {
        return if (enabled) mask or bit else mask and bit.inv()
    }

    private fun withSlot(list: List<Long>, index: Int, value: Long): List<Long> {
        return ArrayList(list).apply { set(index, value) }
    }
}

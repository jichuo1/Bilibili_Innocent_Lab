// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.bilab.plugin.comment.visibility.evidence

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.reflect.Modifier

class CommentEvidenceReducerTest {

    private class FakeClock(var now: Long = 10_000L) : MonotonicClock {
        override fun nowMillis(): Long = now
        fun advanceBy(delta: Long) {
            now += delta
        }
    }

    private val identity = DiscussionIdentity(
        subjectKind = SubjectKind.VIDEO,
        subjectId = 1001L,
        rootCommentId = 200L,
        targetCommentId = 201L
    )
    private val epoch = 7L

    private fun setup(
        freshnessWindowMillis: Long = 5_000L,
        maxEventAgeMillis: Long = 20_000L,
        maxPages: Int = 64,
        maxTraces: Int = 16,
        maxTrackedEventIds: Int = 128
    ): Triple<FakeClock, CommentEvidenceReducer, CommentEvidenceState> {
        val clock = FakeClock(10_000L)
        val reducer = CommentEvidenceReducer(
            clock,
            EvidencePolicy(
                freshnessWindowMillis = freshnessWindowMillis,
                maxEventAgeMillis = maxEventAgeMillis,
                maxPages = maxPages,
                maxTraces = maxTraces,
                maxTrackedEventIds = maxTrackedEventIds
            )
        )
        return Triple(clock, reducer, reducer.initialState(identity, epoch))
    }

    private fun page(
        eventId: Long,
        pageIndex: Int,
        itemCount: Int = 20,
        targetPresent: Boolean = false,
        hasMore: Boolean = true,
        at: Long,
        cursorContinuous: Boolean = true,
        perspective: ObservationPerspective = ObservationPerspective.INDEPENDENT_PUBLIC,
        session: Long = epoch,
        id: DiscussionIdentity = identity
    ) = CommentEvidenceEvent.PageObserved(
        eventId, id, session, at, perspective, pageIndex, itemCount, targetPresent, hasMore, cursorContinuous
    )

    private fun sight(
        eventId: Long,
        perspective: ObservationPerspective,
        present: Boolean = true,
        at: Long,
        session: Long = epoch,
        id: DiscussionIdentity = identity
    ) = CommentEvidenceEvent.TargetSighted(eventId, id, session, at, perspective, present)

    @Test
    fun `normal flow separates platform receipt current view and independent public evidence`() {
        val (clock, reducer, initial) = setup()
        assertEquals(EvidenceAssessment.INSUFFICIENT_EVIDENCE, initial.assessment)
        assertEquals(PlatformStatus.UNKNOWN, initial.platformStatus)
        assertEquals(EvidenceFreshness.NO_EVIDENCE, initial.freshness)

        val r1 = reducer.reduce(
            initial,
            CommentEvidenceEvent.SendReceiptObserved(1L, identity, epoch, clock.now, SendReceiptStatus.ACCEPTED)
        )
        assertTrue(r1.applied)
        assertEquals(PlatformStatus.SEND_ACCEPTED, r1.state.platformStatus)
        assertEquals(EvidenceAssessment.INSUFFICIENT_EVIDENCE, r1.state.assessment)

        val r2 = reducer.reduce(
            r1.state,
            sight(2L, ObservationPerspective.CURRENT_VIEW, at = clock.now)
        )
        assertEquals(EvidenceAssessment.OBSERVED_CURRENT_VIEW, r2.state.assessment)
        assertEquals(PlatformStatus.SEND_ACCEPTED, r2.state.platformStatus)

        clock.advanceBy(100L)
        val r3 = reducer.reduce(
            r2.state,
            page(3L, pageIndex = 0, targetPresent = true, hasMore = false, at = clock.now)
        )
        assertEquals(EvidenceAssessment.OBSERVED_PUBLIC, r3.state.assessment)
        assertEquals(PlatformStatus.SEND_ACCEPTED, r3.state.platformStatus)
        assertTrue(r3.state.pagination.completeThreadCovered)
        assertTrue(r3.state.pagination.targetFoundInCoveredPages)
        assertEquals(3, r3.state.traces.size)
        assertEquals(
            listOf(EvidenceChannel.SEND_RECEIPT, EvidenceChannel.CURRENT_VIEW, EvidenceChannel.INDEPENDENT_PUBLIC),
            r3.state.traces.map { it.channel }
        )
        assertEquals(clock.now - 100L, r3.state.traces[0].observedAtMillis)
        assertEquals(clock.now - 100L, r3.state.traces[0].recordedAtMillis)
    }

    @Test
    fun `explicit send rejection is platform status and not a review punishment claim`() {
        val (clock, reducer, initial) = setup()
        val result = reducer.reduce(
            initial,
            CommentEvidenceEvent.SendReceiptObserved(
                1L, identity, epoch, clock.now, SendReceiptStatus.REJECTED, platformCode = 12051
            )
        )
        assertEquals(PlatformStatus.SEND_REJECTED, result.state.platformStatus)
        assertEquals(12051, result.state.platformCode)
        assertEquals(EvidenceAssessment.SEND_REJECTED, result.state.assessment)
        assertEquals(TraceOutcome.NEGATIVE, result.state.traces.single().outcome)
        assertTrue(
            EvidenceAssessment.values().none {
                it.name.contains("SHADOWBAN") || it.name.contains("PUNISH") || it.name.contains("REVIEW_PENALTY")
            }
        )
    }

    @Test
    fun `self view present plus complete public absence never infers self only or deletion`() {
        val (clock, reducer, initial) = setup()
        var state = reducer.reduce(
            initial,
            CommentEvidenceEvent.SendReceiptObserved(1L, identity, epoch, clock.now, SendReceiptStatus.ACCEPTED)
        ).state
        state = reducer.reduce(
            state,
            sight(2L, ObservationPerspective.CURRENT_VIEW, at = clock.now + 10L)
        ).state
        clock.now = clock.now + 20L
        state = reducer.reduce(
            state,
            page(3L, pageIndex = 0, itemCount = 15, targetPresent = false, hasMore = false, at = clock.now)
        ).state

        assertEquals(PlatformStatus.SEND_ACCEPTED, state.platformStatus)
        assertEquals(EvidenceAssessment.NOT_SEEN_IN_COMPLETE_PUBLIC_SCAN, state.assessment)
        assertTrue(state.pagination.completeThreadCovered)
        assertFalse(state.pagination.targetFoundInCoveredPages)
        assertEquals(EvidenceFreshness.FRESH, state.freshness)
    }

    @Test
    fun `partial pagination and missing middle page never count as complete absence`() {
        val (clock, reducer, initial) = setup()
        var state = reducer.reduce(
            initial,
            page(1L, pageIndex = 0, targetPresent = false, hasMore = true, at = clock.now)
        ).state
        assertEquals(1, state.pagination.coveredPages)
        assertEquals(1, state.pagination.contiguousPages)
        assertFalse(state.pagination.completeThreadCovered)
        assertEquals(EvidenceAssessment.INSUFFICIENT_EVIDENCE, state.assessment)

        clock.advanceBy(10L)
        state = reducer.reduce(
            state,
            page(2L, pageIndex = 2, targetPresent = false, hasMore = false, at = clock.now)
        ).state
        assertEquals(2, state.pagination.coveredPages)
        assertEquals(1, state.pagination.contiguousPages)
        assertNull(state.pagination.terminalPageIndex)
        assertFalse(state.pagination.completeThreadCovered)
        assertEquals(EvidenceAssessment.INSUFFICIENT_EVIDENCE, state.assessment)

        clock.advanceBy(10L)
        state = reducer.reduce(
            state,
            page(3L, pageIndex = 1, targetPresent = false, hasMore = true, at = clock.now)
        ).state
        assertEquals(3, state.pagination.contiguousPages)
        assertEquals(2, state.pagination.terminalPageIndex)
        assertTrue(state.pagination.completeThreadCovered)
        assertEquals(EvidenceAssessment.NOT_SEEN_IN_COMPLETE_PUBLIC_SCAN, state.assessment)
    }

    @Test
    fun `broken cursor chain prevents complete thread coverage`() {
        val (clock, reducer, initial) = setup()
        var state = reducer.reduce(
            initial,
            page(1L, 0, targetPresent = false, hasMore = true, at = clock.now, cursorContinuous = false)
        ).state
        clock.advanceBy(5L)
        state = reducer.reduce(
            state,
            page(2L, 1, targetPresent = false, hasMore = false, at = clock.now)
        ).state
        assertEquals(2, state.pagination.contiguousPages)
        assertFalse(state.pagination.cursorChainIntact)
        assertFalse(state.pagination.completeThreadCovered)
        assertEquals(EvidenceAssessment.INSUFFICIENT_EVIDENCE, state.assessment)
    }

    @Test
    fun `empty terminal page is complete empty scan while non terminal empty page is partial`() {
        val (clock, reducer, initial) = setup()
        val emptyTerminal = reducer.reduce(
            initial,
            page(1L, 0, itemCount = 0, targetPresent = false, hasMore = false, at = clock.now)
        ).state
        assertEquals(1, emptyTerminal.pagination.emptyPages)
        assertTrue(emptyTerminal.pagination.completeThreadCovered)
        assertEquals(EvidenceAssessment.NOT_SEEN_IN_COMPLETE_PUBLIC_SCAN, emptyTerminal.assessment)
        assertEquals(PlatformStatus.UNKNOWN, emptyTerminal.platformStatus)

        val (clock2, reducer2, initial2) = setup()
        var partial = reducer2.reduce(
            initial2,
            page(1L, 0, itemCount = 0, targetPresent = false, hasMore = true, at = clock2.now)
        ).state
        clock2.advanceBy(10L)
        partial = reducer2.reduce(
            partial,
            CommentEvidenceEvent.ObservationFailed(
                2L, identity, epoch, clock2.now,
                ObservationPerspective.INDEPENDENT_PUBLIC, ObservationFailureKind.NETWORK, pageIndex = 1
            )
        ).state
        assertEquals(1, partial.pagination.emptyPages)
        assertEquals(1, partial.pagination.failedPages)
        assertEquals(1, partial.pagination.coveredPages)
        assertFalse(partial.pagination.completeThreadCovered)
        assertEquals(EvidenceAssessment.INSUFFICIENT_EVIDENCE, partial.assessment)
    }

    @Test
    fun `local filter explains local hiding without changing platform or public assessment`() {
        val (clock, reducer, initial) = setup()
        val filtered = reducer.reduce(
            initial,
            CommentEvidenceEvent.LocalFilterObserved(1L, identity, epoch, clock.now, filteredLocally = true)
        ).state
        assertEquals(LocalFilterStatus.FILTERED_LOCALLY, filtered.localFilterStatus)
        assertEquals(PlatformStatus.UNKNOWN, filtered.platformStatus)

        val currentViewPage = reducer.reduce(
            filtered,
            page(
                2L, 0, targetPresent = false, hasMore = false, at = clock.now,
                perspective = ObservationPerspective.CURRENT_VIEW
            )
        ).state
        assertEquals(0, currentViewPage.pagination.coveredPages)
        assertEquals(EvidenceAssessment.INSUFFICIENT_EVIDENCE, currentViewPage.assessment)

        val publicSighting = reducer.reduce(
            currentViewPage,
            sight(3L, ObservationPerspective.INDEPENDENT_PUBLIC, at = clock.now)
        ).state
        assertEquals(EvidenceAssessment.OBSERVED_PUBLIC, publicSighting.assessment)
        assertEquals(LocalFilterStatus.FILTERED_LOCALLY, publicSighting.localFilterStatus)
        assertEquals(PlatformStatus.UNKNOWN, publicSighting.platformStatus)
    }

    @Test
    fun `network failure is traced and breaks cached complete coverage without asserting absence`() {
        val (clock, reducer, initial) = setup()
        var state = reducer.reduce(
            initial,
            page(1L, 0, targetPresent = false, hasMore = false, at = clock.now)
        ).state
        assertEquals(EvidenceAssessment.NOT_SEEN_IN_COMPLETE_PUBLIC_SCAN, state.assessment)

        clock.advanceBy(50L)
        state = reducer.reduce(
            state,
            CommentEvidenceEvent.ObservationFailed(
                2L, identity, epoch, clock.now,
                ObservationPerspective.INDEPENDENT_PUBLIC, ObservationFailureKind.TIMEOUT, pageIndex = 0
            )
        ).state
        assertEquals(ObservationFailureKind.TIMEOUT, state.lastFailure)
        assertEquals(1, state.pagination.failedPages)
        assertEquals(0, state.pagination.coveredPages)
        assertFalse(state.pagination.completeThreadCovered)
        assertEquals(EvidenceAssessment.INSUFFICIENT_EVIDENCE, state.assessment)
        assertEquals(PlatformStatus.UNKNOWN, state.platformStatus)

        // Retrying page 0 successfully clears the failed page marker.
        clock.advanceBy(50L)
        state = reducer.reduce(
            state,
            page(3L, 0, targetPresent = true, hasMore = false, at = clock.now)
        ).state
        assertEquals(0, state.pagination.failedPages)
        assertTrue(state.pagination.completeThreadCovered)
        assertEquals(EvidenceAssessment.OBSERVED_PUBLIC, state.assessment)
    }

    @Test
    fun `duplicate events are idempotent and return identical state reference`() {
        val (clock, reducer, initial) = setup()
        val event = CommentEvidenceEvent.SendReceiptObserved(
            42L, identity, epoch, clock.now, SendReceiptStatus.ACCEPTED
        )
        val first = reducer.reduce(initial, event)
        val second = reducer.reduce(first.state, event.copy())
        assertEquals(ReduceDisposition.DUPLICATE_IGNORED, second.disposition)
        assertFalse(second.applied)
        assertSame(first.state, second.state)

        clock.advanceBy(10L)
        val pageEvent = page(43L, 0, targetPresent = true, hasMore = false, at = clock.now)
        val p1 = reducer.reduce(second.state, pageEvent)
        val p2 = reducer.reduce(p1.state, pageEvent)
        assertEquals(ReduceDisposition.DUPLICATE_IGNORED, p2.disposition)
        assertSame(p1.state, p2.state)
        assertEquals(2, p2.state.traces.size)
    }

    @Test
    fun `out of order pages merge by per page sequence and stale updates are ignored`() {
        val (clock, reducer, initial) = setup()
        clock.now = 10_100L
        // Later page 1 arrives before earlier page 0.
        var state = reducer.reduce(
            initial,
            page(11L, pageIndex = 1, targetPresent = false, hasMore = false, at = 10_100L)
        ).state
        assertFalse(state.pagination.completeThreadCovered)
        state = reducer.reduce(
            state,
            page(10L, pageIndex = 0, targetPresent = true, hasMore = true, at = 10_050L)
        ).state
        assertTrue(state.pagination.completeThreadCovered)
        assertTrue(state.pagination.targetFoundInCoveredPages)
        assertEquals(EvidenceAssessment.OBSERVED_PUBLIC, state.assessment)

        // Stale rewrite of page 0 with an older timestamp cannot erase the found target.
        val stale = reducer.reduce(
            state,
            page(99L, pageIndex = 0, targetPresent = false, hasMore = true, at = 10_020L)
        )
        assertEquals(ReduceDisposition.OUT_OF_ORDER_IGNORED, stale.disposition)
        assertSame(state, stale.state)

        // Same timestamp resolves deterministically by higher eventId regardless of arrival order.
        clock.now = 10_300L
        val ts = 10_200L
        val aFirst = reducer.reduce(
            reducer.reduce(initial, page(20L, 0, targetPresent = true, hasMore = false, at = ts)).state,
            page(15L, 0, targetPresent = false, hasMore = true, at = ts)
        )
        val bFirst = reducer.reduce(
            reducer.reduce(initial, page(15L, 0, targetPresent = false, hasMore = true, at = ts)).state,
            page(20L, 0, targetPresent = true, hasMore = true, at = ts)
        )

        assertEquals(ReduceDisposition.OUT_OF_ORDER_IGNORED, aFirst.disposition)
        assertEquals(ReduceDisposition.APPLIED, bFirst.disposition)
        assertTrue(aFirst.state.publicFoundMask and 1L != 0L)
        assertTrue(bFirst.state.publicFoundMask and 1L != 0L)

        // Older send receipt cannot overwrite newer platform receipt.
        clock.now = 10_600L
        val r1 = reducer.reduce(
            initial,
            CommentEvidenceEvent.SendReceiptObserved(30L, identity, epoch, 10_500L, SendReceiptStatus.REJECTED)
        )
        val r2 = reducer.reduce(
            r1.state,
            CommentEvidenceEvent.SendReceiptObserved(31L, identity, epoch, 10_400L, SendReceiptStatus.ACCEPTED)
        )
        assertEquals(ReduceDisposition.OUT_OF_ORDER_IGNORED, r2.disposition)
        assertEquals(PlatformStatus.SEND_REJECTED, r2.state.platformStatus)
    }

    @Test
    fun `non overlapping channel permutations converge to identical derived state`() {
        val orders = listOf(
            listOf(1L, 2L, 3L, 4L, 5L, 6L),
            listOf(6L, 3L, 1L, 5L, 2L, 4L),
            listOf(2L, 5L, 4L, 6L, 1L, 3L)
        )
        val events = listOf(
            CommentEvidenceEvent.SendReceiptObserved(
                1L, identity, epoch, 10_015L, SendReceiptStatus.ACCEPTED
            ),
            page(2L, 0, targetPresent = false, hasMore = true, at = 10_020L),
            page(3L, 1, targetPresent = false, hasMore = false, at = 10_030L),
            sight(4L, ObservationPerspective.CURRENT_VIEW, at = 10_025L),
            CommentEvidenceEvent.LocalFilterObserved(
                5L, identity, epoch, 10_035L, filteredLocally = true
            ),
            CommentEvidenceEvent.UserRecordImported(
                6L, identity, epoch, 10_040L, UserReportClaim.REPORTED_SELF_ONLY
            )
        )
        val projections = orders.map { order ->
            val (clock, reducer, initial) = setup()
            var state = initial
            for (id in order) {
                clock.advanceBy(100L)
                state = reducer.reduce(state, events.first { it.eventId == id }).state
            }
            state.copy(
                seenEventIds = emptyList(),
                traces = emptyList(),
                updatedAtMillis = 0L,
                clockHighWaterMillis = 0L
            )
        }
        assertEquals(projections[0], projections[1])
        assertEquals(projections[0], projections[2])
        assertEquals(PlatformStatus.SEND_ACCEPTED, projections[0].platformStatus)
        assertEquals(UserReportClaim.REPORTED_SELF_ONLY, projections[0].userReport)
        assertEquals(LocalFilterStatus.FILTERED_LOCALLY, projections[0].localFilterStatus)
        assertEquals(EvidenceAssessment.NOT_SEEN_IN_COMPLETE_PUBLIC_SCAN, projections[0].assessment)
    }

    @Test
    fun `old session epoch and pre session late events are rejected`() {
        val (clock, reducer, initial) = setup()
        val oldSession = reducer.reduce(
            initial,
            sight(1L, ObservationPerspective.INDEPENDENT_PUBLIC, session = epoch - 1L, at = clock.now)
        )
        assertEquals(ReduceDisposition.REJECTED_SESSION_MISMATCH, oldSession.disposition)
        assertSame(initial, oldSession.state)

        clock.advanceBy(5_000L)
        val nextSession = reducer.initialState(identity, epoch + 1L)
        val lateFromOld = reducer.reduce(
            nextSession,
            sight(2L, ObservationPerspective.INDEPENDENT_PUBLIC, session = epoch, at = 12_000L)
        )
        assertEquals(ReduceDisposition.REJECTED_SESSION_MISMATCH, lateFromOld.disposition)

        val preSessionTimestamp = reducer.reduce(
            nextSession,
            sight(3L, ObservationPerspective.INDEPENDENT_PUBLIC, session = epoch + 1L, at = 14_999L)
        )
        assertEquals(ReduceDisposition.REJECTED_STALE_TIMESTAMP, preSessionTimestamp.disposition)
        assertSame(nextSession, preSessionTimestamp.state)
    }

    @Test
    fun `expired events and excessive event age are rejected`() {
        val (clock, reducer, initial) = setup(maxEventAgeMillis = 2_000L, freshnessWindowMillis = 1_000L)
        clock.now = 20_000L
        val tooOld = reducer.reduce(
            initial,
            sight(1L, ObservationPerspective.INDEPENDENT_PUBLIC, at = 17_999L)
        )
        assertEquals(ReduceDisposition.REJECTED_EVENT_EXPIRED, tooOld.disposition)
        assertSame(initial, tooOld.state)
    }

    @Test
    fun `evidence freshness expiry downgrades assessment but preserves platform and timestamps`() {
        val (clock, reducer, initial) = setup(freshnessWindowMillis = 1_000L, maxEventAgeMillis = 10_000L)
        var state = reducer.reduce(
            initial,
            CommentEvidenceEvent.PlatformStateObserved(
                1L, identity, epoch, clock.now, ExplicitPlatformState.REMOVED, platformCode = 404
            )
        ).state
        assertEquals(EvidenceAssessment.EXPLICIT_REMOVED, state.assessment)
        assertEquals(PlatformStatus.EXPLICIT_REMOVED, state.platformStatus)

        clock.advanceBy(1_001L)
        val refreshed = reducer.refresh(state)
        assertEquals(EvidenceFreshness.EXPIRED, refreshed.freshness)
        assertEquals(EvidenceAssessment.STALE_EVIDENCE, refreshed.assessment)
        assertEquals(PlatformStatus.EXPLICIT_REMOVED, refreshed.platformStatus)
        assertEquals(10_000L, refreshed.platformStatusAtMillis)
        assertEquals(404, refreshed.platformCode)
        assertEquals(1, refreshed.traces.size)

        // Positive observation expiry also downgrades to STALE_EVIDENCE.
        clock.advanceBy(1_000L)
        val publicState = reducer.reduce(
            refreshed,
            sight(2L, ObservationPerspective.INDEPENDENT_PUBLIC, at = clock.now)
        ).state
        assertEquals(EvidenceAssessment.OBSERVED_PUBLIC, publicState.assessment)
        clock.advanceBy(1_001L)
        val expiredPublic = reducer.refresh(publicState)
        assertEquals(EvidenceFreshness.EXPIRED, expiredPublic.freshness)
        assertEquals(EvidenceAssessment.STALE_EVIDENCE, expiredPublic.assessment)
    }

    @Test
    fun `explicit revoke invalidates session and rejects all late evidence`() {
        val (clock, reducer, initial) = setup()
        var state = reducer.reduce(
            initial,
            sight(1L, ObservationPerspective.INDEPENDENT_PUBLIC, at = clock.now)
        ).state
        clock.advanceBy(10L)
        val revokeEvent = CommentEvidenceEvent.Revoke(2L, identity, epoch, clock.now)
        state = reducer.reduce(state, revokeEvent).state
        assertTrue(state.revoked)
        assertEquals(EvidenceAssessment.REVOKED, state.assessment)

        val late = reducer.reduce(
            state,
            sight(3L, ObservationPerspective.INDEPENDENT_PUBLIC, at = clock.now)
        )
        assertEquals(ReduceDisposition.REJECTED_REVOKED, late.disposition)
        assertSame(state, late.state)
        assertEquals(EvidenceAssessment.REVOKED, reducer.refresh(state).assessment)

        val revokeAgain = reducer.reduce(state, revokeEvent.copy(eventId = 4L))
        assertEquals(ReduceDisposition.DUPLICATE_IGNORED, revokeAgain.disposition)
        assertSame(state, revokeAgain.state)

        // A fresh generation starts clean and rejects old epoch results.
        clock.advanceBy(100L)
        val nextGen = reducer.initialState(identity, epoch + 1L)
        assertFalse(nextGen.revoked)
        assertEquals(PlatformStatus.UNKNOWN, nextGen.platformStatus)
        assertEquals(
            ReduceDisposition.REJECTED_SESSION_MISMATCH,
            reducer.reduce(nextGen, sight(5L, ObservationPerspective.INDEPENDENT_PUBLIC, at = clock.now)).disposition
        )
    }

    @Test
    fun `mismatched discussion identities are all rejected without mutation`() {
        val (clock, reducer, initial) = setup()
        val wrongIds = listOf(
            identity.copy(subjectKind = SubjectKind.ARTICLE),
            identity.copy(subjectId = identity.subjectId + 1L),
            identity.copy(rootCommentId = identity.rootCommentId + 1L),
            identity.copy(targetCommentId = identity.targetCommentId + 1L)
        )
        for ((index, wrong) in wrongIds.withIndex()) {
            val result = reducer.reduce(
                initial,
                sight(100L + index, ObservationPerspective.INDEPENDENT_PUBLIC, at = clock.now, id = wrong)
            )
            assertEquals(ReduceDisposition.REJECTED_IDENTITY_MISMATCH, result.disposition)
            assertSame(initial, result.state)
        }
    }

    @Test
    fun `user imported records never masquerade as platform status or change assessment`() {
        val (clock, reducer, initial) = setup()
        var state = reducer.reduce(
            initial,
            sight(1L, ObservationPerspective.INDEPENDENT_PUBLIC, at = clock.now)
        ).state
        assertEquals(EvidenceAssessment.OBSERVED_PUBLIC, state.assessment)
        val beforePlatform = state.platformStatus

        for ((offset, claim) in listOf(
            UserReportClaim.REPORTED_DELETED,
            UserReportClaim.REPORTED_SELF_ONLY,
            UserReportClaim.REPORTED_MISSING
        ).withIndex()) {
            clock.advanceBy(10L)
            state = reducer.reduce(
                state,
                CommentEvidenceEvent.UserRecordImported(10L + offset, identity, epoch, clock.now, claim)
            ).state
        }

        assertEquals(UserReportClaim.REPORTED_MISSING, state.userReport)
        assertEquals(beforePlatform, state.platformStatus)
        assertEquals(PlatformStatus.UNKNOWN, state.platformStatus)
        assertNull(state.platformCode)
        assertEquals(EvidenceAssessment.OBSERVED_PUBLIC, state.assessment)
        val importTraces = state.traces.filter { it.channel == EvidenceChannel.USER_IMPORT }
        assertEquals(3, importTraces.size)
        assertTrue(state.traces.filter { it.channel == EvidenceChannel.INDEPENDENT_PUBLIC }.isNotEmpty())
    }

    @Test
    fun `non paginated negative sighting is inconclusive and never proves absence`() {
        val (clock, reducer, initial) = setup()
        val state = reducer.reduce(
            initial,
            sight(1L, ObservationPerspective.INDEPENDENT_PUBLIC, present = false, at = clock.now)
        ).state
        assertEquals(EvidenceAssessment.INSUFFICIENT_EVIDENCE, state.assessment)
        assertFalse(state.pagination.completeThreadCovered)
        assertEquals(PlatformStatus.UNKNOWN, state.platformStatus)
        assertEquals(TraceOutcome.NEUTRAL, state.traces.single().outcome)
    }

    @Test
    fun `user imported deleted claim on fresh state stays platform unknown and insufficient`() {
        val (clock, reducer, initial) = setup()
        val state = reducer.reduce(
            initial,
            CommentEvidenceEvent.UserRecordImported(
                1L, identity, epoch, clock.now, UserReportClaim.REPORTED_DELETED
            )
        ).state
        assertEquals(PlatformStatus.UNKNOWN, state.platformStatus)
        assertEquals(EvidenceAssessment.INSUFFICIENT_EVIDENCE, state.assessment)
        assertEquals(UserReportClaim.REPORTED_DELETED, state.userReport)
    }

    @Test
    fun `contradictory evidence yields conflict rather than deletion or self only guess`() {
        val (clock, reducer, initial) = setup()
        // Platform explicitly removed, then fresher public sighting contradicts it.
        var explicitFirst = reducer.reduce(
            initial,
            CommentEvidenceEvent.PlatformStateObserved(
                1L, identity, epoch, clock.now, ExplicitPlatformState.REMOVED
            )
        ).state
        assertEquals(EvidenceAssessment.EXPLICIT_REMOVED, explicitFirst.assessment)
        clock.advanceBy(100L)
        explicitFirst = reducer.reduce(
            explicitFirst,
            sight(2L, ObservationPerspective.INDEPENDENT_PUBLIC, at = clock.now)
        ).state
        assertEquals(EvidenceAssessment.CONFLICTING_EVIDENCE, explicitFirst.assessment)
        assertEquals(PlatformStatus.EXPLICIT_REMOVED, explicitFirst.platformStatus)

        // Temporal sequence in the other order is not a contradiction: newer platform removal wins.
        val (clock2, reducer2, initial2) = setup()
        var seenThenRemoved = reducer2.reduce(
            initial2,
            sight(1L, ObservationPerspective.INDEPENDENT_PUBLIC, at = 10_000L)
        ).state
        clock2.now = 10_100L
        seenThenRemoved = reducer2.reduce(
            seenThenRemoved,
            CommentEvidenceEvent.PlatformStateObserved(
                2L, identity, epoch, clock2.now, ExplicitPlatformState.REMOVED
            )
        ).state
        assertEquals(EvidenceAssessment.EXPLICIT_REMOVED, seenThenRemoved.assessment)

        // Positive public sighting inside the time window of a zero-found complete scan conflicts.
        val (clock3, reducer3, initial3) = setup()
        var scanConflict = reducer3.reduce(
            initial3,
            page(1L, 0, targetPresent = false, hasMore = true, at = 10_000L)
        ).state
        clock3.now = 10_050L
        scanConflict = reducer3.reduce(
            scanConflict,
            sight(2L, ObservationPerspective.INDEPENDENT_PUBLIC, at = 10_050L)
        ).state
        clock3.now = 10_100L
        scanConflict = reducer3.reduce(
            scanConflict,
            page(3L, 1, targetPresent = false, hasMore = false, at = 10_100L)
        ).state
        assertTrue(scanConflict.pagination.completeThreadCovered)
        assertEquals(EvidenceAssessment.CONFLICTING_EVIDENCE, scanConflict.assessment)
        assertEquals(PlatformStatus.UNKNOWN, scanConflict.platformStatus)

        // Positive public sighting after the complete scan wins as newer public observation.
        clock3.now = 10_200L
        val afterScan = reducer3.reduce(
            scanConflict,
            sight(4L, ObservationPerspective.INDEPENDENT_PUBLIC, at = 10_200L)
        ).state
        assertEquals(EvidenceAssessment.OBSERVED_PUBLIC, afterScan.assessment)
    }

    @Test
    fun `explicit self only platform flag is the only source of explicit self only verdict`() {
        val (clock, reducer, initial) = setup()
        val state = reducer.reduce(
            initial,
            CommentEvidenceEvent.PlatformStateObserved(
                1L, identity, epoch, clock.now, ExplicitPlatformState.SELF_ONLY
            )
        ).state
        assertEquals(PlatformStatus.EXPLICIT_SELF_ONLY, state.platformStatus)
        assertEquals(EvidenceAssessment.EXPLICIT_SELF_ONLY, state.assessment)
    }

    @Test
    fun `monotonic clock high water survives backwards clock jumps`() {
        val (clock, reducer, initial) = setup()
        assertEquals(10_000L, initial.clockHighWaterMillis)
        clock.now = 5_000L
        val fromBeforeSession = reducer.reduce(
            initial,
            sight(1L, ObservationPerspective.INDEPENDENT_PUBLIC, at = 5_000L)
        )
        assertEquals(ReduceDisposition.REJECTED_STALE_TIMESTAMP, fromBeforeSession.disposition)

        val boundary = reducer.reduce(
            initial,
            sight(2L, ObservationPerspective.INDEPENDENT_PUBLIC, at = 10_000L)
        )
        assertTrue(boundary.applied)
        assertEquals(10_000L, boundary.state.clockHighWaterMillis)
        assertEquals(10_000L, boundary.state.lastPublicPositiveAtMillis)
        assertEquals(EvidenceAssessment.OBSERVED_PUBLIC, boundary.state.assessment)
    }

    @Test
    fun `out of range pages negative counts and invalid ids are rejected without state change`() {
        val (clock, reducer, initial) = setup(maxPages = 4)
        assertEquals(
            ReduceDisposition.REJECTED_PAGE_OUT_OF_RANGE,
            reducer.reduce(initial, page(1L, pageIndex = 4, at = clock.now)).disposition
        )
        assertEquals(
            ReduceDisposition.REJECTED_PAGE_OUT_OF_RANGE,
            reducer.reduce(
                initial,
                CommentEvidenceEvent.ObservationFailed(
                    2L, identity, epoch, clock.now,
                    ObservationPerspective.INDEPENDENT_PUBLIC, ObservationFailureKind.HTTP_ERROR, pageIndex = -1
                )
            ).disposition
        )
        assertEquals(
            ReduceDisposition.REJECTED_INVALID_INPUT,
            reducer.reduce(initial, page(3L, pageIndex = 0, itemCount = -1, at = clock.now)).disposition
        )
        assertEquals(
            ReduceDisposition.REJECTED_INVALID_INPUT,
            reducer.reduce(initial, sight(-1L, ObservationPerspective.INDEPENDENT_PUBLIC, at = clock.now)).disposition
        )
        assertEquals(
            ReduceDisposition.REJECTED_INVALID_INPUT,
            reducer.reduce(
                initial,
                CommentEvidenceEvent.UserRecordImported(
                    4L, identity, epoch, clock.now, UserReportClaim.NONE
                )
            ).disposition
        )
        assertSame(initial, reducer.reduce(initial, page(5L, pageIndex = 9, at = clock.now)).state)
    }

    @Test
    fun `memory stays strictly bounded under thousands of events`() {
        val (clock, reducer, initial) = setup(
            maxPages = 8,
            maxTraces = 8,
            maxTrackedEventIds = 32
        )
        var state = initial
        for (i in 1L..10_000L) {
            clock.advanceBy(1L)
            val event = if (i % 3L == 0L) {
                CommentEvidenceEvent.SendReceiptObserved(
                    i, identity, epoch, clock.now,
                    if (i % 2L == 0L) SendReceiptStatus.ACCEPTED else SendReceiptStatus.REJECTED
                )
            } else {
                page(i, (i % 8L).toInt(), targetPresent = i % 5L == 0L, hasMore = true, at = clock.now)
            }
            state = reducer.reduce(state, event).state
            assertTrue(state.traces.size <= 8)
            assertTrue(state.seenEventIds.size <= 32)
            assertEquals(8, state.publicPageAtMillis.size)
            assertEquals(8, state.publicPageEventIds.size)
        }
        assertEquals(8, state.traces.size)
        assertEquals(32, state.seenEventIds.size)
        assertEquals((10_000L - 31L).toInt(), state.seenEventIds.first().toInt())
    }

    @Test
    fun `model fields contain no strings or sensitive text carriers`() {
        val modelClasses = listOf(
            DiscussionIdentity::class.java,
            EvidencePolicy::class.java,
            EvidenceTrace::class.java,
            PublicPaginationSummary::class.java,
            CommentEvidenceState::class.java,
            CommentEvidenceReduceResult::class.java,
            CommentEvidenceEvent.SendReceiptObserved::class.java,
            CommentEvidenceEvent.PlatformStateObserved::class.java,
            CommentEvidenceEvent.TargetSighted::class.java,
            CommentEvidenceEvent.PageObserved::class.java,
            CommentEvidenceEvent.LocalFilterObserved::class.java,
            CommentEvidenceEvent.UserRecordImported::class.java,
            CommentEvidenceEvent.ObservationFailed::class.java,
            CommentEvidenceEvent.Revoke::class.java
        )
        for (clazz in modelClasses) {
            val instanceFields = clazz.declaredFields.filterNot {
                Modifier.isStatic(it.modifiers) || it.isSynthetic
            }
            for (field in instanceFields) {
                assertTrue("$clazz.${field.name} must not be String", field.type != String::class.java)
                assertFalse(
                    "$clazz.${field.name} must not carry android types",
                    field.type.name.startsWith("android.")
                )
                assertFalse(
                    "$clazz.${field.name} must not carry host types",
                    field.type.name.startsWith("com.Bilibili_Innocent_Lab")
                )
            }
        }
    }
}

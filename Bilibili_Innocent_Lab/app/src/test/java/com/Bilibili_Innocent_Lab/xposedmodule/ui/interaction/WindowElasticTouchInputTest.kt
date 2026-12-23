// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.ui.interaction

import com.lumen.coacervation.engine.interaction.ElasticGestureDecision
import com.lumen.coacervation.engine.interaction.ElasticGestureGate
import com.lumen.coacervation.engine.interaction.ElasticMotionPolicy
import org.junit.Assert.assertEquals
import org.junit.Test

class WindowElasticTouchInputTest {
    private val down = 1_000L
    private val deadline = down + ElasticMotionPolicy.HOLD_MILLIS
    private val slop = 8f

    @Test
    fun diagonalJitterBeforeHoldDoesNotTurnTheLaterDragIntoAClick() {
        val diagonalJitter = Sample(down + 20, 6f, 6f)
        val gate = ElasticGestureGate().apply { begin(down) }
        assertEquals(ElasticGestureDecision.YIELD, gate.move(diagonalJitter.time, 6f, 6f, slop))
        gate.begin(down)

        val earlyMove = listOf(diagonalJitter, Sample(down + 40, 7f, 2f))
        val first = select(earlyMove)
        assertEquals(earlyMove.size, first)
        assertEquals(ElasticGestureDecision.OBSERVE, applySamples(gate, earlyMove, first))
        assertEquals(ElasticGestureDecision.CAPTURE,
            applySamples(gate, listOf(Sample(deadline, 12f, 3f)), 0))
    }

    @Test
    fun batchingKeepsTheFirstHeldDragSampleEvenWhenTheFingerReturnsInsideSlop() {
        val batch = listOf(
            Sample(down + 20, 6f, 6f),
            Sample(deadline - 1, 5f, 0f),
            Sample(deadline, 11f, 0f),
            Sample(deadline + 10, 2f, 0f)
        )
        val first = select(batch)
        assertEquals(2, first)
        assertEquals(ElasticGestureDecision.DRAG, applySamples(ElasticGestureGate().apply { begin(down) }, batch, first))
    }

    @Test
    fun earlyScrollOnEitherAxisStaysEligibleForAndroidEvenAfterDiagonalJitter() {
        for (scroll in listOf(Sample(down + 30, 9f, 0f), Sample(down + 30, 0f, -9f))) {
            val batch = listOf(Sample(down + 20, 6f, 6f), scroll, Sample(deadline + 1, 13f, 0f))
            val first = select(batch)
            assertEquals(0, first)
            assertEquals(ElasticGestureDecision.YIELD, applySamples(ElasticGestureGate().apply { begin(down) }, batch, first))
        }
    }

    @Test
    fun stationaryTapAndHeldDiagonalMoveUseLumenWithoutFiltering() {
        assertEquals(0, select(listOf(Sample(down + 20, 3f, 4f))))
        assertEquals(0, select(listOf(Sample(deadline, 6f, 6f))))
    }

    @Test
    fun horizontalDriftOnVerticalOnlyScrollViewDoesNotPrematurelyYieldElasticHold() {
        val gate = ElasticGestureGate().apply { begin(down) }
        val earlyHorizontalDrift = listOf(Sample(down + 40, 14f, 2f), Sample(down + 120, 18f, 3f))
        val first = select(earlyHorizontalDrift, horizontalScrollSlop = Float.POSITIVE_INFINITY, verticalScrollSlop = slop)
        assertEquals(earlyHorizontalDrift.size, first)
        assertEquals(ElasticGestureDecision.OBSERVE, applySamples(gate, earlyHorizontalDrift, first))
        assertEquals(
            ElasticGestureDecision.CAPTURE,
            applySamples(gate, listOf(Sample(deadline, 20f, 3f)), 0)
        )
        // Vertical scroll on the same vertical-only scroll view still yields immediately.
        val verticalScroll = listOf(Sample(down + 40, 2f, 10f))
        assertEquals(0, select(verticalScroll, horizontalScrollSlop = Float.POSITIVE_INFINITY, verticalScrollSlop = slop))
        assertEquals(ElasticGestureDecision.YIELD, applySamples(ElasticGestureGate().apply { begin(down) }, verticalScroll, 0))
    }

    @Test
    fun subPagingHorizontalDriftInsidePagerPreservesHoldWhilePagingSwipeYields() {
        val pagingSlop = slop * 2f
        val subPaging = listOf(Sample(down + 50, 12f, 2f), Sample(deadline + 4, 18f, 2f))
        val firstSub = select(subPaging, horizontalScrollSlop = pagingSlop, verticalScrollSlop = slop)
        assertEquals(1, firstSub)
        assertEquals(ElasticGestureDecision.CAPTURE, applySamples(ElasticGestureGate().apply { begin(down) }, subPaging, firstSub))

        val pagingSwipe = listOf(Sample(down + 50, 18f, 2f), Sample(deadline + 4, 24f, 2f))
        val firstSwipe = select(pagingSwipe, horizontalScrollSlop = pagingSlop, verticalScrollSlop = slop)
        assertEquals(0, firstSwipe)
        assertEquals(ElasticGestureDecision.YIELD, applySamples(ElasticGestureGate().apply { begin(down) }, pagingSwipe, firstSwipe))
    }

    @Test
    fun nonScrollableSurfacePreservesEarlyDriftBeforeDeadline() {
        val drift = listOf(Sample(down + 30, 12f, 12f), Sample(down + 110, 15f, -10f))
        val first = select(drift, horizontalScrollSlop = Float.POSITIVE_INFINITY, verticalScrollSlop = Float.POSITIVE_INFINITY)
        assertEquals(drift.size, first)
    }

    private data class Sample(val time: Long, val x: Float, val y: Float)

    private fun select(
        samples: List<Sample>,
        horizontalScrollSlop: Float = slop,
        verticalScrollSlop: Float = slop
    ): Int = firstElasticMoveSample(
        samples.size, slop, deadline, { samples[it].time }, { samples[it].x }, { samples[it].y },
        horizontalScrollSlop = horizontalScrollSlop,
        verticalScrollSlop = verticalScrollSlop
    )

    private fun applySamples(gate: ElasticGestureGate, samples: List<Sample>, first: Int): ElasticGestureDecision {
        var decision = ElasticGestureDecision.OBSERVE
        for (index in first until samples.size) {
            val sample = samples[index]
            decision = gate.move(sample.time, sample.x, sample.y, slop)
        }
        return decision
    }
}

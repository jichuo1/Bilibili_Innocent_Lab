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

    private data class Sample(val time: Long, val x: Float, val y: Float)

    private fun select(samples: List<Sample>): Int = firstElasticMoveSample(
        samples.size, slop, deadline, { samples[it].time }, { samples[it].x }, { samples[it].y }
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

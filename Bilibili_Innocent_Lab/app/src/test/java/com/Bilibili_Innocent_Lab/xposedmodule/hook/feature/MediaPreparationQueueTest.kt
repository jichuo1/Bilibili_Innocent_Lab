// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.ArrayDeque
import java.util.concurrent.Executor

class MediaPreparationQueueTest {
    private val tasks = ArrayDeque<Runnable>()
    private val queue = MediaPreparationQueue<Any>(Executor { tasks.addLast(it) })

    @Test
    fun mergesRepeatedRequestsAndRunsOnlyTheLatestWaitingProvider() {
        val first = Any()
        val replaced = Any()
        val latest = Any()
        val prepared = mutableListOf<Any>()
        queue.submit(first, demanded = false) {
            prepared += first
            queue.submit(first, demanded = true) { error("duplicate running provider") }
            queue.submit(replaced, demanded = true) { error("old pending provider") }
            queue.submit(latest, demanded = true) { prepared += latest }
            queue.submit(latest, demanded = true) { error("duplicate pending provider") }
            assertTrue(tasks.isEmpty())
        }
        tasks.removeFirst().run()
        assertEquals(listOf(first), prepared)
        assertEquals(1, tasks.size)
        tasks.removeFirst().run()
        assertEquals(listOf(first, latest), prepared)
        assertTrue(tasks.isEmpty())
    }

    @Test
    fun playbackGetsAnotherRunAfterWorkerObservedCancellation() {
        val provider = Any()
        var prepared = 0
        queue.submit(provider, demanded = false) { shouldKeep ->
            queue.cancelOptional()
            assertFalse(shouldKeep())
            queue.submit(provider, demanded = true) { keep ->
                assertTrue(keep())
                prepared++
            }
            queue.submit(provider, demanded = true) { error("duplicate playback request") }
            queue.cancelOptional()
            assertFalse(shouldKeep())
        }
        tasks.removeFirst().run()
        tasks.removeFirst().run()
        assertEquals(1, prepared)
        assertTrue(tasks.isEmpty())
    }

    @Test
    fun returningToTheRunningProviderSupersedesAnInterveningProvider() {
        val first = Any()
        var refreshes = 0
        queue.submit(first, true) {
            queue.submit(Any(), true) { error("superseded provider") }
            queue.submit(first, true) { refreshes++ }
        }
        tasks.removeFirst().run()
        tasks.removeFirst().run()
        assertEquals(1, refreshes)
        assertTrue(tasks.isEmpty())
    }

    @Test
    fun trimDropsQueuedPrefetchAndActiveDemandKeepsAlreadyStartedWork() {
        val provider = Any()
        queue.submit(provider, demanded = false) { error("cancelled queued prefetch") }
        queue.cancelOptional()
        tasks.removeFirst().run()
        assertTrue(tasks.isEmpty())

        queue.submit(provider, demanded = false) { shouldKeep ->
            assertTrue(shouldKeep())
            queue.cancelOptional()
            queue.submit(provider, demanded = true) { error("demand must join current work") }
            assertTrue(shouldKeep())
            queue.cancelOptional()
            assertTrue(shouldKeep())
        }
        tasks.removeFirst().run()
        assertTrue(tasks.isEmpty())
    }

    @Test
    fun resubmittingCancelledSameProviderWithoutDemandClearsCancellation() {
        val provider = Any()
        queue.submit(provider, demanded = false) { shouldKeep ->
            queue.cancelOptional()
            // Re-submit same provider with demanded=false before worker checks cancellationObserved.
            queue.submit(provider, demanded = false) { error("should reuse running work") }
            assertTrue(shouldKeep())
            // Non-demanded flag is preserved so a subsequent cancelOptional cancels again.
            queue.cancelOptional()
            assertFalse(shouldKeep())
        }
        tasks.removeFirst().run()
        assertTrue(tasks.isEmpty())
    }
}

// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.audio

import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AudioWriteLifetimeTest {
    @Test fun retiringABusyTrackDoesNotWaitForAudioWriteAndReleasesExactlyOnce() {
        val closes = AtomicInteger()
        val lifetime = AudioWriteLifetime { closes.incrementAndGet() }
        val releaser = Executors.newSingleThreadExecutor()
        try {
            assertTrue(lifetime.beginWrite())
            try {
                releaser.submit { lifetime.retire() }.get(5, TimeUnit.SECONDS)
                assertEquals(0, closes.get())
            } finally {
                lifetime.endWrite()
            }
            assertEquals(1, closes.get())
            assertFalse(lifetime.beginWrite())
            lifetime.retire()
            assertEquals(1, closes.get())
        } finally {
            releaser.shutdownNow()
        }
    }

    @Test fun reentrantReleaseWaitsForTheOuterWriteToFinish() {
        var closes = 0
        val lifetime = AudioWriteLifetime { closes++ }
        assertTrue(lifetime.beginWrite())
        lifetime.retire()
        assertEquals(0, closes)
        assertFalse(lifetime.beginWrite())
        lifetime.endWrite()
        assertEquals(1, closes)
    }
}

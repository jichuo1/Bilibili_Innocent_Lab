// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.Bilibili_Innocent_Lab.xposedmodule.hook.hostui.common

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HostRuntimeOptimizationPolicyTest {

    @Test
    fun blogLevelFilterSuppressesVerboseDebugInfoAndPreservesWarnErrorAssert() {
        assertTrue(HostRuntimeOptimizationPolicy.shouldSuppressBLogLevel(2)) // VERBOSE
        assertTrue(HostRuntimeOptimizationPolicy.shouldSuppressBLogLevel(3)) // DEBUG
        assertTrue(HostRuntimeOptimizationPolicy.shouldSuppressBLogLevel(4)) // INFO
        assertFalse(HostRuntimeOptimizationPolicy.shouldSuppressBLogLevel(5)) // WARN
        assertFalse(HostRuntimeOptimizationPolicy.shouldSuppressBLogLevel(6)) // ERROR
        assertFalse(HostRuntimeOptimizationPolicy.shouldSuppressBLogLevel(7)) // ASSERT
    }

    @Test
    fun frescoEvictionDeferralAndTargetSizeRespectCooldownAndBurstHeadroom() {
        val limit = 200L * 1024L * 1024L
        val minLimit = 40L * 1024L * 1024L

        // Target size is 75% of limit, clamped to minLimit..limit.
        assertEquals(150L * 1024L * 1024L, HostRuntimeOptimizationPolicy.computeFrescoTargetSize(limit, minLimit))
        assertEquals(180L * 1024L * 1024L, HostRuntimeOptimizationPolicy.computeFrescoTargetSize(limit, 180L * 1024L * 1024L))
        assertEquals(limit, HostRuntimeOptimizationPolicy.computeFrescoTargetSize(limit, 250L * 1024L * 1024L))

        // First eviction (lastEvictUptimeMs == 0) is never deferred.
        assertFalse(HostRuntimeOptimizationPolicy.shouldDeferFrescoEviction(limit + 1024L, limit, 0L, 10_000L))

        // Within 60s cooldown and below +20% headroom -> deferred.
        assertTrue(
            HostRuntimeOptimizationPolicy.shouldDeferFrescoEviction(
                cacheSize = 220L * 1024L * 1024L,
                cacheLimit = limit,
                lastEvictUptimeMs = 10_000L,
                nowUptimeMs = 40_000L
            )
        )

        // Exceeding +20% burst ceiling (240 MB) forces immediate eviction even inside cooldown.
        assertFalse(
            HostRuntimeOptimizationPolicy.shouldDeferFrescoEviction(
                cacheSize = 240L * 1024L * 1024L,
                cacheLimit = limit,
                lastEvictUptimeMs = 10_000L,
                nowUptimeMs = 40_000L
            )
        )

        // Cooldown expired -> evict normally.
        assertFalse(
            HostRuntimeOptimizationPolicy.shouldDeferFrescoEviction(
                cacheSize = 205L * 1024L * 1024L,
                cacheLimit = limit,
                lastEvictUptimeMs = 10_000L,
                nowUptimeMs = 70_000L
            )
        )

        // Purge & size-limit sync cooldowns.
        assertFalse(HostRuntimeOptimizationPolicy.shouldSkipFrescoPurge(0L, 1_000L))
        assertTrue(HostRuntimeOptimizationPolicy.shouldSkipFrescoPurge(1_000L, 100_000L))
        assertFalse(HostRuntimeOptimizationPolicy.shouldSkipFrescoPurge(1_000L, 301_000L))
        assertFalse(HostRuntimeOptimizationPolicy.shouldSkipFrescoSizeLimitSync(0L, 1_000L))
        assertTrue(HostRuntimeOptimizationPolicy.shouldSkipFrescoSizeLimitSync(1_000L, 5_000L))
        assertFalse(HostRuntimeOptimizationPolicy.shouldSkipFrescoSizeLimitSync(1_000L, 11_000L))
    }
}

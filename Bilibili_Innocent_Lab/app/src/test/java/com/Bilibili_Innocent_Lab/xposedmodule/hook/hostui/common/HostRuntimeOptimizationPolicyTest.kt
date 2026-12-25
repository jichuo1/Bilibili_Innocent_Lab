// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.Bilibili_Innocent_Lab.xposedmodule.hook.hostui.common

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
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

    @Test
    fun pageDiscoverThrottlingAndListTopCheckFollowScrollState() {
        // Structural dirty, unprepared, or shallow FEED page are never throttled.
        assertFalse(
            HostRuntimeOptimizationPolicy.shouldThrottlePageDiscover(
                wholePage = true,
                structuralDirty = true,
                prepared = true,
                lastDiscoverUptimeMs = 1_000L,
                lastScrollUptimeMs = 1_050L,
                nowUptimeMs = 1_060L
            )
        )
        assertFalse(
            HostRuntimeOptimizationPolicy.shouldThrottlePageDiscover(
                wholePage = true,
                structuralDirty = false,
                prepared = false,
                lastDiscoverUptimeMs = 1_000L,
                lastScrollUptimeMs = 1_050L,
                nowUptimeMs = 1_060L
            )
        )
        assertFalse(
            HostRuntimeOptimizationPolicy.shouldThrottlePageDiscover(
                wholePage = false,
                structuralDirty = false,
                prepared = true,
                lastDiscoverUptimeMs = 1_000L,
                lastScrollUptimeMs = 1_050L,
                nowUptimeMs = 1_060L
            )
        )

        // Active scroll throttles wholePage layout discover for 300ms.
        assertTrue(
            HostRuntimeOptimizationPolicy.shouldThrottlePageDiscover(
                wholePage = true,
                structuralDirty = false,
                prepared = true,
                lastDiscoverUptimeMs = 1_000L,
                lastScrollUptimeMs = 1_200L,
                nowUptimeMs = 1_299L
            )
        )
        assertFalse(
            HostRuntimeOptimizationPolicy.shouldThrottlePageDiscover(
                wholePage = true,
                structuralDirty = false,
                prepared = true,
                lastDiscoverUptimeMs = 1_000L,
                lastScrollUptimeMs = 1_200L,
                nowUptimeMs = 1_300L
            )
        )

        // Non-scrolling idle burst throttles for 60ms.
        assertTrue(
            HostRuntimeOptimizationPolicy.shouldThrottlePageDiscover(
                wholePage = true,
                structuralDirty = false,
                prepared = true,
                lastDiscoverUptimeMs = 1_000L,
                lastScrollUptimeMs = 0L,
                nowUptimeMs = 1_050L
            )
        )
        assertFalse(
            HostRuntimeOptimizationPolicy.shouldThrottlePageDiscover(
                wholePage = true,
                structuralDirty = false,
                prepared = true,
                lastDiscoverUptimeMs = 1_000L,
                lastScrollUptimeMs = 0L,
                nowUptimeMs = 1_060L
            )
        )

        // List top check skips during active downward scroll window, resumes on upward scroll or settle.
        assertFalse(HostRuntimeOptimizationPolicy.shouldCheckListAtTop(0L, true, 0L, 1_000L))
        assertTrue(HostRuntimeOptimizationPolicy.shouldCheckListAtTop(500L, true, 1_000L, 1_050L))
        assertFalse(HostRuntimeOptimizationPolicy.shouldCheckListAtTop(500L, false, 1_000L, 1_199L))
        assertTrue(HostRuntimeOptimizationPolicy.shouldCheckListAtTop(500L, false, 1_000L, 1_200L))
    }

    @Test
    fun fastQueryParameterExtractionMatchesAndroidUriSemantics() {
        assertTrue(HostRuntimeOptimizationPolicy.shouldFastDecodeQueryKey("player_preload"))
        assertFalse(HostRuntimeOptimizationPolicy.shouldFastDecodeQueryKey("trackid"))

        val preloadEncoded = "%7B%22cid%22%3A123456%2C%22url%22%3A%22https%3A%2F%2Fexample.com%2Fv%3Fa%3D1%26b%3D2%22%2C%22title%22%3A%22%E4%B8%AD%E6%96%87+test%20%F0%9F%98%82%22%7D"
        val query = "player_preload_extra=ignored&trackid=all_42.shylf&player_preload=$preloadEncoded&empty=&bare&dup=first&dup=second"

        assertEquals(
            "{\"cid\":123456,\"url\":\"https://example.com/v?a=1&b=2\",\"title\":\"中文 test 😂\"}",
            HostRuntimeOptimizationPolicy.extractQueryParameterFast(query, "player_preload")
        )
        assertEquals("all_42.shylf", HostRuntimeOptimizationPolicy.extractQueryParameterFast(query, "trackid"))
        assertEquals("", HostRuntimeOptimizationPolicy.extractQueryParameterFast(query, "empty"))
        assertEquals("", HostRuntimeOptimizationPolicy.extractQueryParameterFast(query, "bare"))
        assertEquals("first", HostRuntimeOptimizationPolicy.extractQueryParameterFast(query, "dup"))
        assertNull(HostRuntimeOptimizationPolicy.extractQueryParameterFast(query, "missing"))

        // 2-byte UTF-8 + mixed raw non-ASCII + plus signs.
        assertEquals(
            "café 汉字 +",
            HostRuntimeOptimizationPolicy.extractQueryParameterFast("k=caf%C3%A9+%E6%B1%89字+%2B", "k")
        )
    }

    @Test
    fun fastQueryParameterFallsBackOnMalformedPercentOrComplexKeys() {
        val fallback = HostRuntimeOptimizationPolicy.QUERY_DECODE_FALLBACK
        // Malformed percent / incomplete UTF-8 / overlong / surrogate / lone continuation.
        assertSame(fallback, HostRuntimeOptimizationPolicy.extractQueryParameterFast("k=abc%2", "k"))
        assertSame(fallback, HostRuntimeOptimizationPolicy.extractQueryParameterFast("k=abc%ZZ", "k"))
        assertSame(fallback, HostRuntimeOptimizationPolicy.extractQueryParameterFast("k=%C0%AF", "k"))
        assertSame(fallback, HostRuntimeOptimizationPolicy.extractQueryParameterFast("k=%ED%A0%80", "k"))
        assertSame(fallback, HostRuntimeOptimizationPolicy.extractQueryParameterFast("k=%80", "k"))
        assertSame(fallback, HostRuntimeOptimizationPolicy.extractQueryParameterFast("k=%E4%B8", "k"))
        assertSame(fallback, HostRuntimeOptimizationPolicy.extractQueryParameterFast("k=%F4%90%80%80", "k"))
        // Complex / empty keys fall back to native Uri.encode(key, null).
        assertSame(fallback, HostRuntimeOptimizationPolicy.extractQueryParameterFast("a=1", ""))
        assertSame(fallback, HostRuntimeOptimizationPolicy.extractQueryParameterFast("a=1", "bad key"))
        assertSame(fallback, HostRuntimeOptimizationPolicy.extractQueryParameterFast("a=1", "a%20b"))
    }
}

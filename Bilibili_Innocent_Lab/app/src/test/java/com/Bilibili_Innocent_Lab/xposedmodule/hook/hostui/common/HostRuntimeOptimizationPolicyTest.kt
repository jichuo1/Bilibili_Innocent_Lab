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

        assertEquals(5, HostRuntimeOptimizationPolicy.clampBLogPriority(2))
        assertEquals(5, HostRuntimeOptimizationPolicy.clampBLogPriority(3))
        assertEquals(5, HostRuntimeOptimizationPolicy.clampBLogPriority(4))
        assertEquals(5, HostRuntimeOptimizationPolicy.clampBLogPriority(5))
        assertEquals(6, HostRuntimeOptimizationPolicy.clampBLogPriority(6))
        assertEquals(7, HostRuntimeOptimizationPolicy.clampBLogPriority(7))
        assertEquals(Int.MAX_VALUE, HostRuntimeOptimizationPolicy.clampBLogPriority(Int.MAX_VALUE))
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

    @Test
    fun blConfigDdCacheRespectsTtlDefaultsImmutabilityAndInvalidation() {
        assertTrue(HostRuntimeOptimizationPolicy.isCacheableDdValue(null))
        assertTrue(HostRuntimeOptimizationPolicy.isCacheableDdValue(true))
        assertTrue(HostRuntimeOptimizationPolicy.isCacheableDdValue("v1"))
        assertTrue(HostRuntimeOptimizationPolicy.isCacheableDdValue(42))
        assertFalse(HostRuntimeOptimizationPolicy.isCacheableDdValue(mutableListOf("a")))
        assertFalse(HostRuntimeOptimizationPolicy.isCacheableDdValue(mutableMapOf("k" to "v")))

        val cache = HostBlConfigDdCache(contractTtlMs = 30_000L, valueTtlMs = 10_000L, maxEntriesPerMap = 4)
        val manager = Any()
        val otherManager = Any()
        val abContract = Any()
        val configContract = Any()

        // Contract snapshot caches per owner and expires at TTL.
        val e0 = cache.currentEpoch()
        cache.putAbContract(manager, abContract, e0, 1_000L)
        cache.putConfigContract(manager, configContract, e0, 1_000L)
        assertSame(abContract, cache.getAbContract(manager, 30_999L))
        assertSame(configContract, cache.getConfigContract(manager, 30_999L))
        assertNull(cache.getAbContract(otherManager, 2_000L))
        assertNull(cache.getAbContract(manager, 31_000L))

        // OverrideFF keeps true/false default values isolated for the same key.
        cache.putOverrideFfWithDefault("ff_a", defaultValue = true, value = true, enteredEpoch = e0, nowUptimeMs = 1_000L)
        cache.putOverrideFfWithDefault("ff_a", defaultValue = false, value = false, enteredEpoch = e0, nowUptimeMs = 1_000L)
        assertEquals(true, cache.getOverrideFfWithDefault("ff_a", defaultValue = true, nowUptimeMs = 10_999L))
        assertEquals(false, cache.getOverrideFfWithDefault("ff_a", defaultValue = false, nowUptimeMs = 10_999L))
        assertNull(cache.getOverrideFfWithDefault("ff_a", defaultValue = true, nowUptimeMs = 11_000L))

        // OverrideFF nullable get caches null explicitly vs CACHE_MISS.
        assertSame(HostRuntimeOptimizationPolicy.CACHE_MISS, cache.getOverrideFfNullable("ff_null", true, 2_000L))
        cache.putOverrideFfNullable("ff_null", defaultValue = true, value = null, enteredEpoch = e0, nowUptimeMs = 2_000L)
        assertNull(cache.getOverrideFfNullable("ff_null", defaultValue = true, nowUptimeMs = 5_000L))
        assertSame(HostRuntimeOptimizationPolicy.CACHE_MISS, cache.getOverrideFfNullable("ff_null", defaultValue = false, nowUptimeMs = 5_000L))

        // OverrideConfig string config caches null and non-null values and respects default match & TTL.
        assertSame(HostRuntimeOptimizationPolicy.CACHE_MISS, cache.getStringConfig("cfg_a", "d1", 2_000L))
        cache.putStringConfig("cfg_a", defaultValue = "d1", value = "v1", enteredEpoch = e0, nowUptimeMs = 2_000L)
        cache.putStringConfig("cfg_null", defaultValue = null, value = null, enteredEpoch = e0, nowUptimeMs = 2_000L)
        assertEquals("v1", cache.getStringConfig("cfg_a", "d1", 11_999L))
        assertSame(HostRuntimeOptimizationPolicy.CACHE_MISS, cache.getStringConfig("cfg_a", "d2", 5_000L))
        assertSame(HostRuntimeOptimizationPolicy.CACHE_MISS, cache.getStringConfig("cfg_a", "d1", 12_000L))
        assertNull(cache.getStringConfig("cfg_null", null, 5_000L))

        // DDContainer value cache verifies owner, serializer identity, default equality, and rejects mutable results.
        val ddOwner = Any()
        val strSer = Any()
        val boolSer = Any()
        cache.putDdValue(ddOwner, "k1", strSer, null, null, e0, 3_000L)
        cache.putDdValue(ddOwner, "k2", boolSer, false, true, e0, 3_000L)
        cache.putDdValue(ddOwner, "k_mut", strSer, null, mutableListOf("x"), e0, 3_000L)
        assertNull(cache.getDdValue(ddOwner, "k1", strSer, null, 8_000L))
        assertEquals(true, cache.getDdValue(ddOwner, "k2", boolSer, false, 8_000L))
        assertSame(HostRuntimeOptimizationPolicy.CACHE_MISS, cache.getDdValue(ddOwner, "k2", strSer, false, 8_000L))
        assertSame(HostRuntimeOptimizationPolicy.CACHE_MISS, cache.getDdValue(ddOwner, "k2", boolSer, true, 8_000L))
        assertSame(HostRuntimeOptimizationPolicy.CACHE_MISS, cache.getDdValue(ddOwner, "k_mut", strSer, null, 8_000L))

        // Targeted key invalidation removes only affected keys and rejects stale in-flight writes via epoch.
        cache.invalidateKeys(setOf("k2", "ff_a", "cfg_a"))
        assertNull(cache.getOverrideFfWithDefault("ff_a", true, 5_000L))
        assertSame(HostRuntimeOptimizationPolicy.CACHE_MISS, cache.getStringConfig("cfg_a", "d1", 5_000L))
        assertNull(cache.getStringConfig("cfg_null", null, 5_000L))
        assertSame(HostRuntimeOptimizationPolicy.CACHE_MISS, cache.getDdValue(ddOwner, "k2", boolSer, false, 5_000L))
        assertNull(cache.getDdValue(ddOwner, "k1", strSer, null, 5_000L)) // unaffected key stays cached
        cache.putDdValue(ddOwner, "k2", boolSer, false, false, enteredEpoch = e0, nowUptimeMs = 5_500L)
        assertSame(HostRuntimeOptimizationPolicy.CACHE_MISS, cache.getDdValue(ddOwner, "k2", boolSer, false, 5_600L))

        // Capacity bound resets cleanly without unbounded growth.
        val e1 = cache.currentEpoch()
        for (i in 0 until 6) {
            cache.putOverrideFfWithDefault("k_$i", true, true, e1, 6_000L)
        }
        assertEquals(true, cache.getOverrideFfWithDefault("k_5", true, 6_100L))
        assertNull(cache.getOverrideFfWithDefault("k_0", true, 6_100L))

        // Full invalidation clears value caches and optionally contracts.
        cache.invalidateAll(includeContracts = false)
        assertSame(abContract, cache.getAbContract(manager, 10_000L))
        assertNull(cache.getOverrideFfWithDefault("k_5", true, 6_200L))
        cache.invalidateAll(includeContracts = true)
        assertNull(cache.getAbContract(manager, 10_000L))
    }

    @Test
    fun hookMissTrackerSkipsThreadLocalOnHitsAndBalancesReentrancy() {
        val tracker = HostHookMissTracker()
        assertFalse(tracker.hasInFlightMiss())

        // Pure hit path never marks inFlight.
        tracker.enterHit()
        assertFalse(tracker.hasInFlightMiss())
        assertEquals(HostHookMissTracker.NO_MISS_EPOCH, tracker.exitMissEpoch())

        // Nested hit inside outer miss preserves outer epoch and clears inFlight at outer exit.
        tracker.enterMiss(7L)
        assertTrue(tracker.hasInFlightMiss())
        tracker.enterHit()
        assertEquals(HostHookMissTracker.NO_MISS_EPOCH, tracker.exitMissEpoch())
        assertTrue(tracker.hasInFlightMiss())
        assertEquals(7L, tracker.exitMissEpoch())
        assertFalse(tracker.hasInFlightMiss())

        // Nested miss inside outer miss (including epoch 0) unwinds LIFO and clears inFlight.
        tracker.enterMiss(0L)
        tracker.enterMiss(3L)
        assertEquals(3L, tracker.exitMissEpoch())
        assertTrue(tracker.hasInFlightMiss())
        assertEquals(0L, tracker.exitMissEpoch())
        assertFalse(tracker.hasInFlightMiss())

        // Exceeding tracked depth (> 16) still balances inFlight back to zero.
        for (i in 0 until 20) {
            tracker.enterMiss(i.toLong())
        }
        assertTrue(tracker.hasInFlightMiss())
        var returnedMisses = 0
        for (i in 0 until 20) {
            if (tracker.exitMissEpoch() != HostHookMissTracker.NO_MISS_EPOCH) {
                returnedMisses++
            }
        }
        assertEquals(16, returnedMisses)
        assertFalse(tracker.hasInFlightMiss())
    }

    @Test
    fun neuronEventSamplingMatchesNativeSemanticsWithoutUnnecessaryRandomCalls() {
        var randomCalls = 0
        val nextRand: () -> Double = {
            randomCalls++
            0.5
        }

        // Self-sampler returning false drops immediately without invoking RNG.
        assertFalse(
            HostRuntimeOptimizationPolicy.shouldKeepNeuronEvent(
                selfSamplePass = false,
                logId = "001538",
                eventId = "app.feed.click",
                trackTRate = 1.0,
                eventRates = mapOf("app.feed.click" to 1.0),
                nextRandomUnit = nextRand
            )
        )
        assertEquals(0, randomCalls)

        // Normal 001538 event with no matching event rate keeps without invoking RNG.
        assertTrue(
            HostRuntimeOptimizationPolicy.shouldKeepNeuronEvent(
                selfSamplePass = null,
                logId = "001538",
                eventId = "app.feed.click",
                trackTRate = 0.0,
                eventRates = mapOf("other.event" to 0.0),
                nextRandomUnit = nextRand
            )
        )
        assertEquals(0, randomCalls)

        // trackT (002312) respects trackTRate boundary: random < rate keeps, random >= rate drops.
        assertFalse(
            HostRuntimeOptimizationPolicy.shouldKeepNeuronEvent(
                selfSamplePass = true,
                logId = "002312",
                eventId = "infra.perf",
                trackTRate = 0.5,
                eventRates = emptyMap<String, Double>(),
                nextRandomUnit = nextRand
            )
        )
        assertEquals(1, randomCalls)
        assertTrue(
            HostRuntimeOptimizationPolicy.shouldKeepNeuronEvent(
                selfSamplePass = true,
                logId = "002312",
                eventId = "infra.perf",
                trackTRate = 0.51,
                eventRates = emptyMap<String, Double>(),
                nextRandomUnit = nextRand
            )
        )

        // Per-event rate applies to any logId and drops when random >= rate.
        assertFalse(
            HostRuntimeOptimizationPolicy.shouldKeepNeuronEvent(
                selfSamplePass = null,
                logId = "001538",
                eventId = "noisy.event",
                trackTRate = null,
                eventRates = mapOf("noisy.event" to 0.5),
                nextRandomUnit = { 0.5 }
            )
        )
        assertTrue(
            HostRuntimeOptimizationPolicy.shouldKeepNeuronEvent(
                selfSamplePass = null,
                logId = "001538",
                eventId = "noisy.event",
                trackTRate = null,
                eventRates = mapOf("noisy.event" to 0.5),
                nextRandomUnit = { 0.49 }
            )
        )
    }

    @Test
    fun avifDecodeMaxThreadsEliminatesWorkerStormOnRegularImagesAndCapsLargeImages() {
        // Non-positive or already single-threaded requests pass through untouched.
        assertEquals(-1, HostRuntimeOptimizationPolicy.resolveAvifDecodeMaxThreads(480, 300, -1))
        assertEquals(0, HostRuntimeOptimizationPolicy.resolveAvifDecodeMaxThreads(480, 300, 0))
        assertEquals(1, HostRuntimeOptimizationPolicy.resolveAvifDecodeMaxThreads(480, 300, 1))
        assertEquals(1, HostRuntimeOptimizationPolicy.resolveAvifDecodeMaxThreads(3840, 2160, 1))

        // Regular images <= 1MP (avatars, emojis, feed covers, exact 1024x1024 boundary) force single thread.
        assertEquals(1, HostRuntimeOptimizationPolicy.resolveAvifDecodeMaxThreads(64, 64, 8))
        assertEquals(1, HostRuntimeOptimizationPolicy.resolveAvifDecodeMaxThreads(96, 96, 8))
        assertEquals(1, HostRuntimeOptimizationPolicy.resolveAvifDecodeMaxThreads(480, 300, 8))
        assertEquals(1, HostRuntimeOptimizationPolicy.resolveAvifDecodeMaxThreads(1080, 400, 8))
        assertEquals(1, HostRuntimeOptimizationPolicy.resolveAvifDecodeMaxThreads(1024, 1024, 8))

        // Large images > 1MP cap at 2 threads without amplifying smaller requests.
        assertEquals(2, HostRuntimeOptimizationPolicy.resolveAvifDecodeMaxThreads(1025, 1024, 8))
        assertEquals(2, HostRuntimeOptimizationPolicy.resolveAvifDecodeMaxThreads(1920, 1080, 8))
        assertEquals(2, HostRuntimeOptimizationPolicy.resolveAvifDecodeMaxThreads(4000, 3000, 2))

        // Invalid/zero dimensions still cap defensively and remain idempotent.
        assertEquals(2, HostRuntimeOptimizationPolicy.resolveAvifDecodeMaxThreads(0, 0, 8))
        assertEquals(2, HostRuntimeOptimizationPolicy.resolveAvifDecodeMaxThreads(-1, 500, 8))
        val first = HostRuntimeOptimizationPolicy.resolveAvifDecodeMaxThreads(1920, 1080, 8)
        assertEquals(first, HostRuntimeOptimizationPolicy.resolveAvifDecodeMaxThreads(1920, 1080, first))
    }
}

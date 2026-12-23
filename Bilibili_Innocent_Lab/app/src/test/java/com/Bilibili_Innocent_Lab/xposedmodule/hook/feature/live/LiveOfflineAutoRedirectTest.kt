// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.live

import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.LiveOfflineAutoRedirectFeatureInstaller
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LiveOfflineAutoRedirectTest {

    private enum class FakeBehaviorType {
        LIVE_FEEDS_NOW_LIVE_CLOSE,
        LIVE_FEEDS_MANUAL_SWIPE
    }

    private class FakeBehavior(val type: FakeBehaviorType, val roomId: Long)

    private class FakeGlobalFeedService {
        fun sh(behavior: FakeBehavior) = Unit
        fun qh(roomId: Long) = Unit
        companion object {
            @JvmStatic
            fun staticHelper(behavior: FakeBehavior) = Unit
        }
    }

    private class AmbiguousGlobalFeedService {
        fun first(behavior: FakeBehavior) = Unit
        fun second(behavior: FakeBehavior) = Unit
    }

    private class FakeFeedRoomListStore {
        fun k(roomId: Long) = Unit
        fun l(roomId: java.lang.Long?) = Unit
        fun n(roomId: java.lang.Long?, items: List<String>) = Unit
        fun helper(roomId: Long): Boolean = false
        companion object {
            @JvmStatic
            fun staticOp(roomId: Long) = Unit
        }
    }

    private class AmbiguousFeedRoomListStore {
        fun k(roomId: Long) = Unit
        fun extra(roomId: Long) = Unit
    }

    @Test
    fun `kconfig key matching is exact and never intercepts unrelated keys`() {
        assertTrue(LiveOfflineAutoRedirectPolicy.shouldOverrideKConfigFlag("dd.live_room_close_scroll_next"))
        assertFalse(LiveOfflineAutoRedirectPolicy.shouldOverrideKConfigFlag("live_room_close_scroll_next"))
        assertFalse(LiveOfflineAutoRedirectPolicy.shouldOverrideKConfigFlag("dd.live_room_close_scroll_next_v2"))
        assertFalse(LiveOfflineAutoRedirectPolicy.shouldOverrideKConfigFlag(""))
        assertFalse(LiveOfflineAutoRedirectPolicy.shouldOverrideKConfigFlag(null))
    }

    @Test
    fun `behavior type guard only suppresses offline room close behavior`() {
        assertTrue(LiveOfflineAutoRedirectPolicy.shouldSuppressBehaviorTypeName("LIVE_FEEDS_NOW_LIVE_CLOSE"))
        assertFalse(LiveOfflineAutoRedirectPolicy.shouldSuppressBehaviorTypeName("LIVE_FEEDS_MANUAL_SWIPE"))
        assertFalse(LiveOfflineAutoRedirectPolicy.shouldSuppressBehaviorTypeName("LIVE_FEEDS_RELOAD"))
        assertFalse(LiveOfflineAutoRedirectPolicy.shouldSuppressBehaviorTypeName(null))
    }

    @Test
    fun `structural resolvers pick unique classic behavior field and sink method`() {
        val field = LiveOfflineAutoRedirectFeatureInstaller.resolveBehaviorTypeField(
            FakeBehavior::class.java,
            FakeBehaviorType::class.java
        )
        assertNotNull(field)
        val instance = FakeBehavior(FakeBehaviorType.LIVE_FEEDS_NOW_LIVE_CLOSE, 1001L)
        assertEquals(FakeBehaviorType.LIVE_FEEDS_NOW_LIVE_CLOSE, field!!.get(instance))

        val sink = LiveOfflineAutoRedirectFeatureInstaller.resolveBehaviorSinkMethod(
            FakeGlobalFeedService::class.java,
            FakeBehavior::class.java
        )
        assertNotNull(sink)
        assertEquals("sh", sink!!.name)

        assertNull(
            LiveOfflineAutoRedirectFeatureInstaller.resolveBehaviorSinkMethod(
                AmbiguousGlobalFeedService::class.java,
                FakeBehavior::class.java
            )
        )
    }

    @Test
    fun `feedroom store resolver isolates primitive long void method from boxed Long and rejects ambiguity`() {
        val method = LiveOfflineAutoRedirectFeatureInstaller.resolveFeedRoomAutoSlideMethod(
            FakeFeedRoomListStore::class.java
        )
        assertNotNull(method)
        assertEquals("k", method!!.name)

        assertNull(
            LiveOfflineAutoRedirectFeatureInstaller.resolveFeedRoomAutoSlideMethod(
                AmbiguousFeedRoomListStore::class.java
            )
        )
    }
}

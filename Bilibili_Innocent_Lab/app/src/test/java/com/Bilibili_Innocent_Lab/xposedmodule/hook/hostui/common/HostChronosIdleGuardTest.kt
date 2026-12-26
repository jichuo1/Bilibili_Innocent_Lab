// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.Bilibili_Innocent_Lab.xposedmodule.hook.hostui.common

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HostChronosIdleGuardTest {

    private class FakeScheduler(var now: Long = 10_000L) {
        data class Scheduled(val runAt: Long, val task: Runnable)
        val queue = mutableListOf<Scheduled>()

        fun schedule(delayMs: Long, task: Runnable) {
            queue.add(Scheduled(now + delayMs, task))
        }

        fun cancel(task: Runnable) {
            queue.removeAll { it.task === task }
        }

        fun advanceBy(deltaMs: Long) {
            now += deltaMs
            while (true) {
                val next = queue.filter { it.runAt <= now }.minByOrNull { it.runAt } ?: break
                queue.remove(next)
                next.task.run()
            }
        }
    }

    private class Harness {
        val scheduler = FakeScheduler()
        val maxFpsCalls = mutableListOf<Pair<Any, Float>>()
        val visibilityCalls = mutableListOf<Pair<Any, Boolean>>()
        val deliveredCookies = mutableListOf<Long>()
        var firstPausedThrottleCalls = 0
        var firstDeepSleepCalls = 0

        val guard = HostChronosIdleGuard(
            nowMs = { scheduler.now },
            scheduleOnMain = scheduler::schedule,
            cancelOnMain = scheduler::cancel,
            runOnMain = { it.run() },
            applyMaxFps = { v, fps -> maxFpsCalls.add(v to fps) },
            applyCoordinatorVisibility = { c, vis -> visibilityCalls.add(c to vis) },
            deliverVsyncCookie = { deliveredCookies.add(it) },
            onFirstPausedThrottle = { firstPausedThrottleCalls++ },
            onFirstDeepSleep = { firstDeepSleepCalls++ }
        )
    }

    @Test
    fun `paused video keeps coordinator visible and parks VSync after settle then wakes on touch and play`() {
        val h = Harness()
        val view = Any()
        val coord = Any()
        val handler = Any()

        h.guard.onChronosViewAttached(view, coord)
        h.guard.onRemoteHandlerBindChronosView(handler, view, coord)
        h.guard.onPlayerClockChanged(handler, 1.0f)
        h.scheduler.advanceBy(1000L)

        // Playing: VSync must NEVER be parked.
        assertFalse(h.guard.shouldParkVsync(101L))
        assertTrue(h.visibilityCalls.isEmpty())

        // Video paused -> wait settle -> VSync paused, coordinator visibility untouched!
        h.guard.onPlayerClockChanged(handler, 0.0f)
        assertFalse(h.guard.shouldParkVsync(102L))
        h.scheduler.advanceBy(HostChronosIdleGuard.PAUSE_SETTLE_MS - 1L)
        assertFalse(h.guard.shouldParkVsync(103L))

        h.scheduler.advanceBy(1L)
        assertTrue(h.guard.isViewVsyncPausedForTest(view))
        assertFalse(h.guard.isViewDeepSleptForTest(view))
        assertTrue(h.visibilityCalls.isEmpty())
        assertEquals(listOf(view to HostChronosIdleGuard.PAUSED_FALLBACK_MAX_FPS), h.maxFpsCalls)
        // Paused throttle reports immediately on setMaximumFrameRate (Android 7+ native AChoreographer path)
        assertEquals(1, h.firstPausedThrottleCalls)

        // VSync cookie is parked at 0Hz (legacy fallback) without double-reporting!
        assertTrue(h.guard.shouldParkVsync(201L))
        assertEquals(1, h.guard.parkedCookieCountForTest())
        assertEquals(1, h.firstPausedThrottleCalls)

        // User taps frozen danmaku -> immediate wake + cookie drained + fps restored!
        h.guard.onChronosUserInput(view)
        assertFalse(h.guard.isViewVsyncPausedForTest(view))
        assertEquals(listOf(201L), h.deliveredCookies)
        assertEquals(0f, h.maxFpsCalls.last().second)
        assertFalse(h.guard.shouldParkVsync(202L))

        // After interactive burst expires (still paused), settles back to 0Hz.
        h.scheduler.advanceBy(HostChronosIdleGuard.INTERACTION_WAKE_MS)
        assertTrue(h.guard.isViewVsyncPausedForTest(view))
        assertTrue(h.guard.shouldParkVsync(203L))

        // User resumes playback -> immediate wake + cookie drained!
        h.guard.onPlayerClockChanged(handler, 1.0f)
        assertFalse(h.guard.isViewVsyncPausedForTest(view))
        assertEquals(listOf(201L, 203L), h.deliveredCookies)
        assertEquals(0f, h.maxFpsCalls.last().second)
        assertTrue(h.visibilityCalls.isEmpty())
    }

    @Test
    fun `unmanaged active ChronosView blocks global VSync parking while keeping per-instance fps cap`() {
        val h = Harness()
        val playerView = Any()
        val playerCoord = Any()
        val handler = Any()
        val liveOrEffectView = Any()
        val liveOrEffectCoord = Any()

        h.guard.onChronosViewAttached(playerView, playerCoord)
        h.guard.onRemoteHandlerBindChronosView(handler, playerView, playerCoord)
        h.guard.onChronosViewAttached(liveOrEffectView, liveOrEffectCoord)
        h.guard.onPlayerClockChanged(handler, 0.0f)
        h.scheduler.advanceBy(2000L)

        // Player view itself gets paused fps cap, but global VSyncWaiter MUST NOT park because liveOrEffectView is active!
        assertTrue(h.guard.isViewVsyncPausedForTest(playerView))
        assertFalse(h.guard.shouldParkVsync(301L))

        // Once unmanaged view detaches, global VSync parking becomes safe.
        h.guard.onChronosViewDetached(liveOrEffectView)
        assertTrue(h.guard.shouldParkVsync(302L))

        // Detaching player view immediately flushes parked cookie to prevent native leak.
        h.guard.onChronosViewDetached(playerView)
        assertEquals(listOf(302L), h.deliveredCookies)
        assertEquals(0, h.guard.parkedCookieCountForTest())
    }

    @Test
    fun `danmaku off with no non-danmaku overlays deep sleeps coordinator and resumes on danmaku or subtitle`() {
        val h = Harness()
        val view = Any()
        val coord = Any()
        val handler = Any()

        h.guard.onChronosViewAttached(view, coord)
        h.guard.onRemoteHandlerBindChronosView(handler, view, coord)
        h.guard.onSceneAndBizChanged(handler, true)
        h.guard.onPlayerClockChanged(handler, 1.0f)
        h.guard.onDanmakuVisibilityChanged(handler, false)

        // Wait settle period
        h.scheduler.advanceBy(HostChronosIdleGuard.DANMAKU_OFF_SETTLE_MS - 1L)
        assertFalse(h.guard.isViewDeepSleptForTest(view))
        h.scheduler.advanceBy(1L)
        assertTrue(h.guard.isViewDeepSleptForTest(view))
        assertEquals(listOf(coord to false), h.visibilityCalls)
        assertEquals(1, h.firstDeepSleepCalls)

        // User enables CC subtitle while danmaku is still OFF -> immediate resume!
        h.guard.onSubtitleStateChanged(handler, true)
        assertFalse(h.guard.isViewDeepSleptForTest(view))
        assertEquals(listOf(coord to false, coord to true), h.visibilityCalls)

        // Subtitle turned OFF again -> re-enters deep sleep after wake burst + settle.
        h.guard.onSubtitleStateChanged(handler, false)
        h.scheduler.advanceBy(HostChronosIdleGuard.INTERACTION_WAKE_MS + HostChronosIdleGuard.DANMAKU_OFF_SETTLE_MS)
        assertTrue(h.guard.isViewDeepSleptForTest(view))
        assertEquals(coord to false, h.visibilityCalls.last())

        // User turns danmaku back ON -> immediate resume!
        h.guard.onDanmakuVisibilityChanged(handler, true)
        assertFalse(h.guard.isViewDeepSleptForTest(view))
        assertEquals(coord to true, h.visibilityCalls.last())
    }

    @Test
    fun `disallowed scene or non-danmaku overlay blocks deep sleep even when danmaku is off`() {
        val h = Harness()
        val view = Any()
        val coord = Any()
        val handler = Any()

        h.guard.onChronosViewAttached(view, coord)
        h.guard.onRemoteHandlerBindChronosView(handler, view, coord)
        h.guard.onPlayerClockChanged(handler, 1.0f)
        h.guard.onDanmakuVisibilityChanged(handler, false)

        // Scene/biz not whitelisted yet -> no deep sleep.
        h.scheduler.advanceBy(5000L)
        assertFalse(h.guard.isViewDeepSleptForTest(view))
        assertTrue(h.visibilityCalls.isEmpty())

        // Whitelist scene/biz, but chapter guide / attention card present -> still no deep sleep!
        h.guard.onSceneAndBizChanged(handler, true)
        h.guard.onViewProgressChanged(handler, true)
        h.scheduler.advanceBy(5000L)
        assertFalse(h.guard.isViewDeepSleptForTest(view))
        assertTrue(h.visibilityCalls.isEmpty())

        // Even with non-danmaku overlay present, pausing playback STILL engages VSync 0Hz sleep!
        h.guard.onPlayerClockChanged(handler, 0.0f)
        h.scheduler.advanceBy(HostChronosIdleGuard.PAUSE_SETTLE_MS)
        assertTrue(h.guard.isViewVsyncPausedForTest(view))
        assertTrue(h.guard.shouldParkVsync(401L))
    }

    @Test
    fun `work change wakes deep slept view for initialization and re-enters deep sleep cleanly`() {
        val h = Harness()
        val view = Any()
        val coord = Any()
        val handler = Any()

        h.guard.onChronosViewAttached(view, coord)
        h.guard.onRemoteHandlerBindChronosView(handler, view, coord)
        h.guard.onSceneAndBizChanged(handler, true)
        h.guard.onPlayerClockChanged(handler, 1.0f)
        h.guard.onDanmakuVisibilityChanged(handler, false)
        h.scheduler.advanceBy(HostChronosIdleGuard.DANMAKU_OFF_SETTLE_MS)
        assertTrue(h.guard.isViewDeepSleptForTest(view))

        // Switch to another video: wakes immediately for init handshake, then re-sleeps once settled.
        h.guard.onWorkChanged(handler)
        assertFalse(h.guard.isViewDeepSleptForTest(view))
        assertEquals(coord to true, h.visibilityCalls.last())

        h.scheduler.advanceBy(HostChronosIdleGuard.WORK_CHANGE_WAKE_MS)
        assertTrue(h.guard.isViewDeepSleptForTest(view))
        assertEquals(coord to false, h.visibilityCalls.last())
    }

    @Test
    fun `online info allows deep sleep in portrait and wakes immediately on entering fullscreen`() {
        val h = Harness()
        val view = Any()
        val coord = Any()
        val handler = Any()

        h.guard.onChronosViewAttached(view, coord)
        h.guard.onRemoteHandlerBindChronosView(handler, view, coord, initialFullScreen = false)
        h.guard.onSceneAndBizChanged(handler, true)
        h.guard.onPlayerClockChanged(handler, 1.0f)
        h.guard.onOnlineInfoChanged(handler, true)
        h.guard.onDanmakuVisibilityChanged(handler, false)

        // Portrait (!isFullScreen): onlineViewer is always hidden in JS, so deep sleep MUST engage!
        h.scheduler.advanceBy(HostChronosIdleGuard.DANMAKU_OFF_SETTLE_MS)
        assertTrue(h.guard.isViewDeepSleptForTest(view))
        assertEquals(listOf(coord to false), h.visibilityCalls)

        // User enters fullscreen while onlineInfoEnabled=true -> wakes immediately for onlineViewer badge!
        h.guard.onFullScreenChangedForView(view, true)
        assertFalse(h.guard.isViewDeepSleptForTest(view))
        assertEquals(coord to true, h.visibilityCalls.last())

        // Stays awake in fullscreen while onlineInfoEnabled=true.
        h.scheduler.advanceBy(5000L)
        assertFalse(h.guard.isViewDeepSleptForTest(view))

        // Exiting fullscreen back to portrait -> re-enters deep sleep after settle!
        h.guard.onFullScreenChangedForView(view, false)
        h.scheduler.advanceBy(HostChronosIdleGuard.DANMAKU_OFF_SETTLE_MS)
        assertTrue(h.guard.isViewDeepSleptForTest(view))
        assertEquals(coord to false, h.visibilityCalls.last())

        // Turning CC subtitle ON via DanmakuConfigChange$SubtitleConfig wakes immediately; "NULL" re-sleeps.
        h.guard.onSubtitleStateChangedForView(view, HostChronosIdleGuard.isActiveSubtitleLanguage("ai-zh"))
        assertFalse(h.guard.isViewDeepSleptForTest(view))
        assertEquals(coord to true, h.visibilityCalls.last())

        h.guard.onSubtitleStateChangedForView(view, HostChronosIdleGuard.isActiveSubtitleLanguage("NULL"))
        h.scheduler.advanceBy(HostChronosIdleGuard.INTERACTION_WAKE_MS + HostChronosIdleGuard.DANMAKU_OFF_SETTLE_MS)
        assertTrue(h.guard.isViewDeepSleptForTest(view))
        assertEquals(coord to false, h.visibilityCalls.last())
    }

    @Test
    fun `safe scene biz and interactive message classifiers behave as expected`() {
        assertTrue(HostChronosIdleGuard.isSafeSceneAndBizName("SCENE_DETAIL", "BIZ_UGC"))
        assertTrue(HostChronosIdleGuard.isSafeSceneAndBizName("SCENE_OFFLINE", "BIZ_OGV"))
        assertFalse(HostChronosIdleGuard.isSafeSceneAndBizName("SCENE_STORY", "BIZ_UGC"))
        assertFalse(HostChronosIdleGuard.isSafeSceneAndBizName("SCENE_DETAIL", "BIZ_LIVE"))
        assertFalse(HostChronosIdleGuard.isSafeSceneAndBizName("SCENE_DETAIL", "BIZ_PUGV"))
        assertTrue(HostChronosIdleGuard.isInteractiveOverlayMessageClassName("com.foo.InteractiveVideoRequest"))
        assertFalse(HostChronosIdleGuard.isInteractiveOverlayMessageClassName("DanmakuVisibleChange\$Request"))
        assertTrue(HostChronosIdleGuard.isActiveSubtitleLanguage("ai-zh"))
        assertFalse(HostChronosIdleGuard.isActiveSubtitleLanguage("NULL"))
        assertFalse(HostChronosIdleGuard.isActiveSubtitleLanguage("null"))
        assertFalse(HostChronosIdleGuard.isActiveSubtitleLanguage(""))
        assertFalse(HostChronosIdleGuard.isActiveSubtitleLanguage(null))
    }
}

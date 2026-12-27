// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.hostperf

import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.hostperf.chronos.HostChronosIdleGuard
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.hostperf.chronos.HostChronosSignalBinder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HostChronosIdleGuardTest {

    private class FakeScheduler(var now: Long = 10_000L) {
        data class Scheduled(val runAt: Long, val task: Runnable)
        val queue = mutableListOf<Scheduled>()

        fun schedule(delayMs: Long, block: () -> Unit): Runnable {
            val task = Runnable { block() }
            queue.add(Scheduled(now + delayMs, task))
            return task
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

    private class Harness(
        deepSleepAllowed: Boolean = true,
        private val deferMainApplies: Boolean = false
    ) {
        val scheduler = FakeScheduler()
        val pendingMainApplies = mutableListOf<() -> Unit>()
        val maxFpsCalls = mutableListOf<Pair<Any, Float>>()
        val visibilityCalls = mutableListOf<Pair<Any, Boolean>>()
        var observedCalls = 0
        var firstPausedThrottleCalls = 0
        var firstDeepSleepCalls = 0
        var viewReleasedCalls = 0

        val guard = HostChronosIdleGuard(
            deepSleepAllowed = deepSleepAllowed,
            nowMs = { scheduler.now },
            scheduleOnMain = scheduler::schedule,
            cancelOnMain = scheduler::cancel,
            runOnMain = { block ->
                if (deferMainApplies) {
                    pendingMainApplies.add(block)
                } else {
                    block()
                }
            },
            applyMaxFps = { v, fps -> maxFpsCalls.add(v to fps) },
            applyCoordinatorVisibility = { c, vis -> visibilityCalls.add(c to vis) },
            onFirstObserved = { observedCalls++ },
            onFirstPausedThrottle = { firstPausedThrottleCalls++ },
            onFirstDeepSleep = { firstDeepSleepCalls++ },
            onViewReleased = { viewReleasedCalls++ }
        )

        fun drainMainApplies() {
            val copy = pendingMainApplies.toList()
            pendingMainApplies.clear()
            copy.forEach { it() }
        }
    }

    @Test
    fun `paused video throttles single instance fps without touching coordinator visibility and restores host fps`() {
        val h = Harness(deepSleepAllowed = false)
        val view = Any()
        val coord = Any()
        val handler = Any()

        // Host sets explicit 120fps BEFORE attach: must be preserved instead of reset to 0f.
        h.guard.onHostSetMaximumFrameRate(view, 120f)
        assertEquals(120f, h.guard.recordedHostMaxFpsForTest(view))

        h.guard.onChronosViewAttached(view, coord)
        h.guard.onRemoteHandlerBindChronosView(handler, view, coord)
        h.guard.onPlayerClockChanged(handler, 1.0f)
        h.scheduler.advanceBy(1000L)
        assertEquals(1, h.observedCalls)
        assertFalse(h.guard.isViewPausedThrottledForTest(view))
        assertTrue(h.visibilityCalls.isEmpty())

        // Video paused -> wait settle -> per-instance fps lowered, coordinator visibility untouched.
        h.guard.onPlayerClockChanged(handler, 0.0f)
        h.scheduler.advanceBy(HostChronosIdleGuard.PAUSE_SETTLE_MS - 1L)
        assertFalse(h.guard.isViewPausedThrottledForTest(view))

        h.scheduler.advanceBy(1L)
        assertTrue(h.guard.isViewPausedThrottledForTest(view))
        assertFalse(h.guard.isViewDeepSleptForTest(view))
        assertTrue(h.visibilityCalls.isEmpty())
        assertEquals(listOf(view to HostChronosIdleGuard.PAUSED_FALLBACK_MAX_FPS), h.maxFpsCalls)
        assertEquals(1, h.firstPausedThrottleCalls)

        // User taps frozen danmaku -> immediate restore to recorded host 120fps.
        h.guard.onChronosUserInput(view)
        assertFalse(h.guard.isViewPausedThrottledForTest(view))
        assertEquals(120f, h.maxFpsCalls.last().second)

        // After interaction wake expires while still paused, settles back to fallback fps.
        h.scheduler.advanceBy(HostChronosIdleGuard.INTERACTION_WAKE_MS)
        assertTrue(h.guard.isViewPausedThrottledForTest(view))
        assertEquals(1, h.firstPausedThrottleCalls)

        // Resume playback -> immediate restore to 120fps.
        h.guard.onPlayerClockChanged(handler, 1.0f)
        assertFalse(h.guard.isViewPausedThrottledForTest(view))
        assertEquals(120f, h.maxFpsCalls.last().second)
        assertTrue(h.visibilityCalls.isEmpty())

        // Releasing view notifies canvas cache invalidation callback.
        h.guard.onChronosViewReleased(view)
        assertEquals(1, h.viewReleasedCalls)
    }

    @Test
    fun `deep sleep stays fail-closed when deepSleepAllowed is false even if danmaku is off`() {
        val h = Harness(deepSleepAllowed = false)
        val view = Any()
        val coord = Any()
        val handler = Any()

        h.guard.onChronosViewAttached(view, coord)
        h.guard.onRemoteHandlerBindChronosView(handler, view, coord)
        h.guard.onSceneAndBizChanged(handler, true)
        h.guard.onPlayerClockChanged(handler, 1.0f)
        h.guard.onDanmakuVisibilityChanged(handler, false)
        h.scheduler.advanceBy(5000L)

        assertFalse(h.guard.isViewDeepSleptForTest(view))
        assertTrue(h.visibilityCalls.isEmpty())
    }

    @Test
    fun `danmaku off deep sleeps when protection complete and wakes on danmaku subtitle touch or style refresh`() {
        val h = Harness(deepSleepAllowed = true)
        val view = Any()
        val coord = Any()
        val handler = Any()

        h.guard.onChronosViewAttached(view, coord)
        h.guard.onRemoteHandlerBindChronosView(handler, view, coord)
        h.guard.onSceneAndBizChanged(handler, true)
        h.guard.onPlayerClockChanged(handler, 1.0f)
        h.guard.onDanmakuVisibilityChanged(handler, false)

        h.scheduler.advanceBy(HostChronosIdleGuard.DANMAKU_OFF_SETTLE_MS - 1L)
        assertFalse(h.guard.isViewDeepSleptForTest(view))
        h.scheduler.advanceBy(1L)
        assertTrue(h.guard.isViewDeepSleptForTest(view))
        assertEquals(listOf(coord to false), h.visibilityCalls)
        assertEquals(1, h.firstDeepSleepCalls)

        // Module subtitle style refresh wakes deep sleep immediately!
        h.guard.onSubtitleStyleRefreshed(handler)
        assertFalse(h.guard.isViewDeepSleptForTest(view))
        assertEquals(coord to true, h.visibilityCalls.last())

        // Re-enters deep sleep after wake window.
        h.scheduler.advanceBy(HostChronosIdleGuard.INTERACTION_WAKE_MS)
        assertTrue(h.guard.isViewDeepSleptForTest(view))

        // User touch on ChronosView wakes deep sleep immediately!
        h.guard.onChronosUserInput(view)
        assertFalse(h.guard.isViewDeepSleptForTest(view))
        assertEquals(coord to true, h.visibilityCalls.last())

        // Re-enters deep sleep, then runtime downgrade setDeepSleepAllowed(false) wakes immediately.
        h.scheduler.advanceBy(HostChronosIdleGuard.INTERACTION_WAKE_MS)
        assertTrue(h.guard.isViewDeepSleptForTest(view))
        h.guard.setDeepSleepAllowed(false)
        assertFalse(h.guard.isViewDeepSleptForTest(view))
        assertEquals(coord to true, h.visibilityCalls.last())
    }

    @Test
    fun `stale queued async main-thread visibility and fps actions are discarded by generation guard`() {
        // Simulates background thread queuing SetCoordinatorVisible(false) / SetMaxFps(0.25f)
        // before a newer main-thread wake runs synchronously: stale queued action MUST NOT overwrite live engine!
        val h = Harness(deepSleepAllowed = true, deferMainApplies = true)
        val view = Any()
        val coord = Any()
        val handler = Any()

        h.guard.onChronosViewAttached(view, coord)
        h.guard.onRemoteHandlerBindChronosView(handler, view, coord)
        h.guard.onSceneAndBizChanged(handler, true)
        h.guard.onPlayerClockChanged(handler, 1.0f)
        h.guard.onDanmakuVisibilityChanged(handler, false)
        h.scheduler.advanceBy(HostChronosIdleGuard.DANMAKU_OFF_SETTLE_MS)

        // Pending async action #0 is SetCoordinatorVisible(false).
        assertEquals(1, h.pendingMainApplies.size)
        val staleSleepAction = h.pendingMainApplies.removeAt(0)

        // Now user enables danmaku (newer generation) and its wake action runs first!
        h.guard.onDanmakuVisibilityChanged(handler, true)
        h.drainMainApplies()
        assertEquals(listOf(coord to true), h.visibilityCalls)

        // Now stale queued SetCoordinatorVisible(false) finally arrives on main looper -> MUST be ignored!
        staleSleepAction()
        assertEquals(listOf(coord to true), h.visibilityCalls)
        assertFalse(h.guard.isViewDeepSleptForTest(view))

        // Same ABA test for SetMaxFps(0.25f) vs playback resume!
        // Note: enabling danmaku above armed INTERACTION_WAKE_MS (1500ms > PAUSE_SETTLE_MS).
        h.guard.onPlayerClockChanged(handler, 0.0f)
        h.scheduler.advanceBy(HostChronosIdleGuard.INTERACTION_WAKE_MS)
        assertEquals(1, h.pendingMainApplies.size)
        val staleThrottleAction = h.pendingMainApplies.removeAt(0)

        h.guard.onPlayerClockChanged(handler, 1.0f)
        h.drainMainApplies()
        assertEquals(listOf(view to 0f), h.maxFpsCalls)

        staleThrottleAction()
        assertEquals(listOf(view to 0f), h.maxFpsCalls)
        assertFalse(h.guard.isViewPausedThrottledForTest(view))
    }

    @Test
    fun `early runner signals before initChronosView bind are preserved and block deep sleep`() {
        val h = Harness(deepSleepAllowed = true)
        val view = Any()
        val coord = Any()
        val handler = Any()

        // Subtitle signal arrives via sendMessageAsync BEFORE RemoteServiceHandler binds ChronosView!
        h.guard.onSubtitleStateChangedForView(view, true)
        h.guard.onChronosViewAttached(view, coord)
        h.guard.onRemoteHandlerBindChronosView(handler, view, coord)
        h.guard.onSceneAndBizChanged(handler, true)
        h.guard.onPlayerClockChanged(handler, 1.0f)
        h.guard.onDanmakuVisibilityChanged(handler, false)
        h.scheduler.advanceBy(5000L)

        // Must NOT deep sleep because pre-bind subtitle signal was merged into session!
        assertFalse(h.guard.isViewDeepSleptForTest(view))
        assertTrue(h.visibilityCalls.isEmpty())
    }

    @Test
    fun `work change clears stale paused clock without wiping active subtitle`() {
        val h = Harness(deepSleepAllowed = true)
        val view = Any()
        val coord = Any()
        val handler = Any()

        h.guard.onChronosViewAttached(view, coord)
        h.guard.onRemoteHandlerBindChronosView(handler, view, coord)
        h.guard.onSceneAndBizChanged(handler, true)
        h.guard.onDanmakuVisibilityChanged(handler, false)
        // Video 1 finished paused + subtitle loaded (subtitle activation arms INTERACTION_WAKE_MS).
        h.guard.onPlayerClockChanged(handler, 0.0f)
        h.guard.onSubtitleStateChanged(handler, true)
        h.scheduler.advanceBy(HostChronosIdleGuard.INTERACTION_WAKE_MS)
        assertTrue(h.guard.isViewPausedThrottledForTest(view))

        // Switch episode -> buffering takes 3 seconds before playback rate arrives
        h.guard.onWorkChanged(handler)
        assertFalse(h.guard.isViewPausedThrottledForTest(view))
        h.scheduler.advanceBy(3000L)

        // Must neither re-throttle from stale paused clock nor deep-sleep over active subtitle!
        assertFalse(h.guard.isViewPausedThrottledForTest(view))
        assertFalse(h.guard.isViewDeepSleptForTest(view))
        assertTrue(h.visibilityCalls.isEmpty())
    }

    @Test
    fun `online info allows deep sleep in portrait and wakes immediately on entering fullscreen`() {
        val h = Harness(deepSleepAllowed = true)
        val view = Any()
        val coord = Any()
        val handler = Any()

        h.guard.onChronosViewAttached(view, coord)
        h.guard.onRemoteHandlerBindChronosView(handler, view, coord, initialFullScreen = false)
        h.guard.onSceneAndBizChanged(handler, true)
        h.guard.onPlayerClockChanged(handler, 1.0f)
        h.guard.onOnlineInfoChanged(handler, true)
        h.guard.onDanmakuVisibilityChanged(handler, false)

        h.scheduler.advanceBy(HostChronosIdleGuard.DANMAKU_OFF_SETTLE_MS)
        assertTrue(h.guard.isViewDeepSleptForTest(view))
        assertEquals(listOf(coord to false), h.visibilityCalls)

        h.guard.onFullScreenChangedForView(view, true)
        assertFalse(h.guard.isViewDeepSleptForTest(view))
        assertEquals(coord to true, h.visibilityCalls.last())

        h.scheduler.advanceBy(5000L)
        assertFalse(h.guard.isViewDeepSleptForTest(view))

        h.guard.onFullScreenChangedForView(view, false)
        h.scheduler.advanceBy(HostChronosIdleGuard.DANMAKU_OFF_SETTLE_MS)
        assertTrue(h.guard.isViewDeepSleptForTest(view))
        assertEquals(coord to false, h.visibilityCalls.last())
    }

    @Test
    fun `conservative scene biz whitelist interactive overlay classifier and explicit subtitle disable work`() {
        assertTrue(HostChronosIdleGuard.isSafeSceneAndBizName("SCENE_DETAIL", "BIZ_UGC"))
        assertTrue(HostChronosIdleGuard.isSafeSceneAndBizName("SCENE_OFFLINE", "BIZ_UGC"))
        assertFalse(HostChronosIdleGuard.isSafeSceneAndBizName("SCENE_UGC_DETAIL_OLD", "BIZ_UGC"))
        assertFalse(HostChronosIdleGuard.isSafeSceneAndBizName("SCENE_DETAIL", "BIZ_OGV"))
        assertFalse(HostChronosIdleGuard.isSafeSceneAndBizName("SCENE_STORY", "BIZ_UGC"))
        assertFalse(HostChronosIdleGuard.isSafeSceneAndBizName("SCENE_DETAIL", "BIZ_LIVE"))

        assertTrue(HostChronosIdleGuard.isInteractiveOverlayMessageClassName("com.foo.InteractiveVideoRequest"))
        assertTrue(HostChronosIdleGuard.isInteractiveOverlayMessageClassName("com.foo.CommandDmUpdate"))
        assertTrue(HostChronosIdleGuard.isInteractiveOverlayMessageClassName("com.foo.VoteDialogEvent"))
        assertTrue(HostChronosIdleGuard.isInteractiveOverlayMessageClassName("com.foo.HighEnergyCard"))
        assertTrue(HostChronosIdleGuard.isInteractiveOverlayMessageClassName("com.foo.AiSummaryOverlay"))
        assertFalse(HostChronosIdleGuard.isInteractiveOverlayMessageClassName("DanmakuVisibleChange\$Request"))

        // Proto3 default empty string "" must NOT be treated as explicit subtitle disable!
        assertFalse(HostChronosSignalBinder.isExplicitSubtitleDisabled("", ""))
        assertFalse(HostChronosSignalBinder.isExplicitSubtitleDisabled(null, null))
        assertTrue(HostChronosSignalBinder.isExplicitSubtitleDisabled("NULL", ""))
        assertTrue(HostChronosSignalBinder.isExplicitSubtitleDisabled("null", "NULL"))
        assertFalse(HostChronosSignalBinder.isExplicitSubtitleDisabled("NULL", "en-US"))
    }

    @Suppress("unused")
    private class FakeVideoPoint(private val points: List<Any>) {
        fun getVideoPointList(): List<Any> = points
    }

    @Suppress("unused")
    private class FakeVideoGuide(
        private val point: FakeVideoPoint? = null,
        private val commands: List<Any> = emptyList(),
        private val opCards: List<Any> = emptyList(),
        private val contract: Boolean = false
    ) {
        fun getVideoPoint(): FakeVideoPoint? = point
        fun getCommandDmsList(): List<Any> = commands
        fun getOperationCardList(): List<Any> = opCards
        fun hasContractCard(): Boolean = contract
    }

    @Suppress("unused")
    private class FakeAttentionCard(private val times: List<Any>) {
        fun getShowTimeList(): List<Any> = times
    }

    @Suppress("unused")
    private class FakeDmResource(
        private val attention: FakeAttentionCard? = null,
        private val cards: List<Any> = emptyList()
    ) {
        fun getAttentionCard(): FakeAttentionCard? = attention
        fun getCardsList(): List<Any> = cards
    }

    @Suppress("unused")
    private class FakeViewProgressDetail(
        private val guide: FakeVideoGuide? = null,
        private val dmRes: FakeDmResource? = null,
        private val throwOnRead: Boolean = false
    ) {
        fun getVideoGuide(): FakeVideoGuide? {
            if (throwOnRead) error("boom")
            return guide
        }

        fun getDmResource(): FakeDmResource? = dmRes
    }

    @Test
    fun `view progress inspector is fail-closed and detects commandDms cards and contractCard`() {
        // Incomplete inspector MUST fail-closed (return true to block deep sleep).
        val incomplete = HostChronosSignalBinder.ViewProgressInspector(
            getVideoGuide = null,
            getVideoPoint = null,
            getVideoPointList = null,
            guideListGetters = emptyList(),
            hasContractCard = null,
            getContractCard = null,
            getDmResource = null,
            getAttentionCard = null,
            getShowTimeList = null,
            dmResourceListGetters = emptyList()
        )
        assertFalse(incomplete.isComplete)
        assertTrue(incomplete.hasNonDanmakuOverlay(FakeViewProgressDetail()))

        fun Class<*>.accessibleMethod(name: String) = getMethod(name).apply { isAccessible = true }

        val complete = HostChronosSignalBinder.ViewProgressInspector(
            getVideoGuide = FakeViewProgressDetail::class.java.accessibleMethod("getVideoGuide"),
            getVideoPoint = FakeVideoGuide::class.java.accessibleMethod("getVideoPoint"),
            getVideoPointList = FakeVideoPoint::class.java.accessibleMethod("getVideoPointList"),
            guideListGetters = listOf(
                FakeVideoGuide::class.java.accessibleMethod("getCommandDmsList"),
                FakeVideoGuide::class.java.accessibleMethod("getOperationCardList")
            ),
            hasContractCard = FakeVideoGuide::class.java.accessibleMethod("hasContractCard"),
            getContractCard = null,
            getDmResource = FakeViewProgressDetail::class.java.accessibleMethod("getDmResource"),
            getAttentionCard = FakeDmResource::class.java.accessibleMethod("getAttentionCard"),
            getShowTimeList = FakeAttentionCard::class.java.accessibleMethod("getShowTimeList"),
            dmResourceListGetters = listOf(FakeDmResource::class.java.accessibleMethod("getCardsList"))
        )
        assertTrue(complete.isComplete)
        assertFalse(complete.hasNonDanmakuOverlay(FakeViewProgressDetail(FakeVideoGuide(), FakeDmResource())))
        assertTrue(complete.hasNonDanmakuOverlay(FakeViewProgressDetail(FakeVideoGuide(commands = listOf("vote")))))
        assertTrue(complete.hasNonDanmakuOverlay(FakeViewProgressDetail(FakeVideoGuide(opCards = listOf("op")))))
        assertTrue(complete.hasNonDanmakuOverlay(FakeViewProgressDetail(FakeVideoGuide(contract = true))))
        assertTrue(complete.hasNonDanmakuOverlay(FakeViewProgressDetail(dmRes = FakeDmResource(cards = listOf("card")))))
        // Exception during inspection MUST fail-closed!
        assertTrue(complete.hasNonDanmakuOverlay(FakeViewProgressDetail(throwOnRead = true)))
    }

    @Test
    fun `paused fallback fps is 2hz and rpc touch plus handled gesture cover popup lifecycle without waking deep sleep`() {
        assertEquals(2.0f, HostChronosIdleGuard.PAUSED_FALLBACK_MAX_FPS, 0.0001f)
        assertEquals(1500L, HostChronosIdleGuard.PAUSE_SETTLE_MS)
        assertEquals(1500L, HostChronosIdleGuard.DANMAKU_OFF_SETTLE_MS)
        assertEquals(2000L, HostChronosIdleGuard.INTERACTION_WAKE_MS)
        assertEquals(6500L, HostChronosIdleGuard.GESTURE_HANDLED_WAKE_MS)
        assertEquals(1500L, HostChronosIdleGuard.STATE_CHANGE_WAKE_MS)

        val h = Harness(deepSleepAllowed = true)
        val view = Any()
        val coord = Any()
        val handler = Any()

        h.guard.onChronosViewAttached(view, coord)
        h.guard.onRemoteHandlerBindChronosView(handler, view, coord)
        h.guard.onSceneAndBizChanged(handler, true)
        h.guard.onDanmakuVisibilityChanged(handler, true)
        h.guard.onPlayerClockChanged(handler, 0.0f)
        h.scheduler.advanceBy(HostChronosIdleGuard.INTERACTION_WAKE_MS)
        assertTrue(h.guard.isViewPausedThrottledForTest(view))
        assertEquals(HostChronosIdleGuard.PAUSED_FALLBACK_MAX_FPS, h.maxFpsCalls.last().second, 0.0001f)

        // RPC touch wakes paused Chronos immediately before input reaches libchronos.
        h.guard.onTransientActivity(handler, HostChronosIdleGuard.INTERACTION_WAKE_MS, wakeDeepSleep = false)
        assertFalse(h.guard.isViewPausedThrottledForTest(view))
        assertEquals(0f, h.maxFpsCalls.last().second, 0.0001f)

        // Gesture handled by danmaku popup extends wake window past 5s LOAD_TIMEOUT_TIME + animation.
        h.guard.onTransientActivity(handler, HostChronosIdleGuard.GESTURE_HANDLED_WAKE_MS, wakeDeepSleep = true)
        h.scheduler.advanceBy(5500L)
        assertFalse(h.guard.isViewPausedThrottledForTest(view))

        h.scheduler.advanceBy(HostChronosIdleGuard.GESTURE_HANDLED_WAKE_MS - 5500L)
        assertTrue(h.guard.isViewPausedThrottledForTest(view))
        assertEquals(HostChronosIdleGuard.PAUSED_FALLBACK_MAX_FPS, h.maxFpsCalls.last().second, 0.0001f)

        // When playing with danmaku OFF and already in DEEP_SLEEP, passive RPC touch/bar/config MUST NOT wake DEEP_SLEEP.
        h.guard.onPlayerClockChanged(handler, 1.0f)
        h.guard.onDanmakuVisibilityChanged(handler, false)
        h.scheduler.advanceBy(HostChronosIdleGuard.DANMAKU_OFF_SETTLE_MS)
        assertTrue(h.guard.isViewDeepSleptForTest(view))
        assertEquals(listOf(coord to false), h.visibilityCalls)

        h.guard.onTransientActivity(handler, HostChronosIdleGuard.INTERACTION_WAKE_MS, wakeDeepSleep = false)
        h.guard.onTransientActivityForView(view, HostChronosIdleGuard.STATE_CHANGE_WAKE_MS, wakeDeepSleep = false)
        // Follow-up redundant OFF must also remain deep-slept (proving passive RPC did not pollute wakeUntilMs).
        h.guard.onDanmakuVisibilityChanged(handler, false)
        assertTrue(h.guard.isViewDeepSleptForTest(view))
        assertEquals(1, h.visibilityCalls.size)

        // Explicit handled gesture with wakeDeepSleep = true wakes DEEP_SLEEP immediately.
        h.guard.onTransientActivityForView(view, HostChronosIdleGuard.GESTURE_HANDLED_WAKE_MS, wakeDeepSleep = true)
        assertFalse(h.guard.isViewDeepSleptForTest(view))
        assertEquals(coord to true, h.visibilityCalls.last())
    }

    @Test
    fun `turning danmaku off while paused with active overlay wakes immediately to render clear frame`() {
        val h = Harness(deepSleepAllowed = true)
        val view = Any()
        val coord = Any()
        val handler = Any()

        h.guard.onChronosViewAttached(view, coord)
        h.guard.onRemoteHandlerBindChronosView(handler, view, coord)
        h.guard.onSceneAndBizChanged(handler, true)
        h.guard.onSubtitleStateChanged(handler, true)
        h.guard.onDanmakuVisibilityChanged(handler, true)
        h.guard.onPlayerClockChanged(handler, 0.0f)
        h.scheduler.advanceBy(HostChronosIdleGuard.INTERACTION_WAKE_MS + HostChronosIdleGuard.PAUSE_SETTLE_MS)
        assertTrue(h.guard.isViewPausedThrottledForTest(view))
        assertFalse(h.guard.isViewDeepSleptForTest(view))

        // Subtitle blocks DEEP_SLEEP; toggling danmaku OFF MUST still wake paused FPS to render clear frame.
        h.guard.onDanmakuVisibilityChangedForView(view, false)
        assertFalse(h.guard.isViewPausedThrottledForTest(view))
        assertFalse(h.guard.isViewDeepSleptForTest(view))
        assertEquals(0f, h.maxFpsCalls.last().second, 0.0001f)
        assertTrue(h.visibilityCalls.isEmpty())

        // Once clear frames finish, returns to paused idle without touching coordinator visibility.
        h.scheduler.advanceBy(HostChronosIdleGuard.STATE_CHANGE_WAKE_MS - 1L)
        assertFalse(h.guard.isViewPausedThrottledForTest(view))
        h.scheduler.advanceBy(1L)
        assertTrue(h.guard.isViewPausedThrottledForTest(view))
        assertTrue(h.visibilityCalls.isEmpty())
    }

    @Test
    fun `turning subtitle off long after danmaku off waits state change settle before entering deep sleep`() {
        val h = Harness(deepSleepAllowed = true)
        val view = Any()
        val coord = Any()
        val handler = Any()

        h.guard.onChronosViewAttached(view, coord)
        h.guard.onRemoteHandlerBindChronosView(handler, view, coord)
        h.guard.onSceneAndBizChanged(handler, true)
        h.guard.onPlayerClockChanged(handler, 1.0f)
        h.guard.onDanmakuVisibilityChanged(handler, false)
        h.guard.onSubtitleStateChanged(handler, true)

        // Play for 60s with danmaku off and subtitle on -> danmakuOffSinceMs is far in the past.
        h.scheduler.advanceBy(60_000L)
        assertFalse(h.guard.isViewDeepSleptForTest(view))

        // Turning subtitle OFF MUST NOT deep-sleep synchronously before clear frame renders.
        h.guard.onSubtitleStateChanged(handler, false)
        assertFalse(h.guard.isViewDeepSleptForTest(view))
        assertTrue(h.visibilityCalls.isEmpty())

        h.scheduler.advanceBy(HostChronosIdleGuard.STATE_CHANGE_WAKE_MS - 1L)
        assertFalse(h.guard.isViewDeepSleptForTest(view))
        h.scheduler.advanceBy(1L)
        assertTrue(h.guard.isViewDeepSleptForTest(view))
        assertEquals(listOf(coord to false), h.visibilityCalls)

        // Duplicate OFF message while already deep-slept must NOT wake coordinator.
        h.guard.onDanmakuVisibilityChangedForView(view, false)
        assertTrue(h.guard.isViewDeepSleptForTest(view))
        assertEquals(1, h.visibilityCalls.size)
    }

    @Test
    fun `playback status clock fallback via view merges pre-bind pending clock and wakes paused chronos`() {
        val h = Harness(deepSleepAllowed = false)
        val view = Any()
        val coord = Any()
        val handler = Any()

        // Early PlaybackStatusChange arrives before initChronosView bind -> preserved via pendingSession.
        h.guard.onPlayerClockChangedForView(view, 0.0f)
        h.guard.onChronosViewAttached(view, coord)
        h.guard.onRemoteHandlerBindChronosView(handler, view, coord)

        h.scheduler.advanceBy(HostChronosIdleGuard.PAUSE_SETTLE_MS - 1L)
        assertFalse(h.guard.isViewPausedThrottledForTest(view))
        h.scheduler.advanceBy(1L)
        assertTrue(h.guard.isViewPausedThrottledForTest(view))
        assertEquals(HostChronosIdleGuard.PAUSED_FALLBACK_MAX_FPS, h.maxFpsCalls.last().second, 0.0001f)

        // Playback resume via PlaybackStatusChange wakes paused Chronos immediately.
        h.guard.onPlayerClockChangedForView(view, 1.0f)
        assertFalse(h.guard.isViewPausedThrottledForTest(view))
        assertEquals(0f, h.maxFpsCalls.last().second, 0.0001f)
    }

    @Test
    fun `danmaku switch three-state resolver command danmaku overlay and sync wake filter work`() {
        assertEquals(true, HostChronosIdleGuard.resolveDanmakuVisibleFromSwitch(false, 1))
        assertEquals(true, HostChronosIdleGuard.resolveDanmakuVisibleFromSwitch(false, 2))
        assertEquals(true, HostChronosIdleGuard.resolveDanmakuVisibleFromSwitch(null, 2))
        assertEquals(false, HostChronosIdleGuard.resolveDanmakuVisibleFromSwitch(true, 3))
        assertEquals(true, HostChronosIdleGuard.resolveDanmakuVisibleFromSwitch(true, null))
        assertEquals(false, HostChronosIdleGuard.resolveDanmakuVisibleFromSwitch(false, null))
        assertEquals(false, HostChronosIdleGuard.resolveDanmakuVisibleFromSwitch(false, 0))

        // CommandDanmaku MUST block DEEP_SLEEP as an interactive overlay, not merely a transient wake.
        assertTrue(HostChronosIdleGuard.isInteractiveOverlayMessageClassName("CommandDanmaku\$Request"))
        assertTrue(HostChronosIdleGuard.isInteractiveOverlayMessageClassName("AppendCommandDanmaku\$Request"))

        assertTrue(HostChronosIdleGuard.isUserInteractionMessageClassName("TouchEventReceive\$Request"))
        assertTrue(HostChronosIdleGuard.isUserInteractionMessageClassName("GestureEventReceived\$Request"))
        assertTrue(HostChronosIdleGuard.isUserInteractionMessageClassName("LiveGestureEventReceived\$Request"))
        assertTrue(HostChronosIdleGuard.isUserInteractionMessageClassName("PlayerControlBarChange\$Request"))
        assertTrue(HostChronosIdleGuard.isUserInteractionMessageClassName("DanmakuFilterChange\$Request"))
        assertTrue(HostChronosIdleGuard.isUserInteractionMessageClassName("DanmakuSent\$Request"))
        assertFalse(HostChronosIdleGuard.isUserInteractionMessageClassName("OnlineInfoChange\$Request"))
        assertFalse(HostChronosIdleGuard.isUserInteractionMessageClassName(null))

        // sendMessageSync wake filter must wake on interaction/overlay RPCs and ignore unrelated sync RPCs.
        assertTrue(HostChronosSignalBinder.shouldWakeOnSyncMessage("GestureEventReceived\$Request"))
        assertTrue(HostChronosSignalBinder.shouldWakeOnSyncMessage("CommandDanmaku\$Request"))
        assertFalse(HostChronosSignalBinder.shouldWakeOnSyncMessage("OnlineInfoChange\$Request"))
        assertFalse(HostChronosSignalBinder.shouldWakeOnSyncMessage("PlaybackHeartbeat\$Request"))
    }

    @Suppress("unused")
    private class FakeProtoPayload(private val serializedSize: Int) {
        fun getSerializedSize(): Int = serializedSize
    }

    @Suppress("unused")
    private class FakeMaterialVideoGuide(
        private val materials: List<Any> = emptyList(),
        private val rightMaterial: Any? = null,
        private val rightMaterialPresent: Boolean = false
    ) {
        fun getMaterialList(): List<Any> = materials
        fun getRightMaterial(): Any? = rightMaterial
        fun hasRightMaterial(): Boolean = rightMaterialPresent
    }

    @Suppress("unused")
    private class FakeMaterialDetail(
        private val guide: FakeMaterialVideoGuide? = null,
        private val dmRes: FakeDmResource? = FakeDmResource()
    ) {
        fun getVideoGuide(): FakeMaterialVideoGuide? = guide
        fun getDmResource(): FakeDmResource? = dmRes
    }

    @Test
    fun `view progress inspector detects materialList and handles proto3 default rightMaterial without locking deep sleep`() {
        fun Class<*>.accessibleMethod(name: String) = getMethod(name).apply { isAccessible = true }

        val getterOnlyInspector = HostChronosSignalBinder.ViewProgressInspector(
            getVideoGuide = FakeMaterialDetail::class.java.accessibleMethod("getVideoGuide"),
            getVideoPoint = null,
            getVideoPointList = null,
            guideListGetters = listOf(FakeMaterialVideoGuide::class.java.accessibleMethod("getMaterialList")),
            hasContractCard = null,
            getContractCard = null,
            hasRightMaterial = null,
            getRightMaterial = FakeMaterialVideoGuide::class.java.accessibleMethod("getRightMaterial"),
            getDmResource = FakeMaterialDetail::class.java.accessibleMethod("getDmResource"),
            getAttentionCard = FakeDmResource::class.java.accessibleMethod("getAttentionCard"),
            getShowTimeList = FakeAttentionCard::class.java.accessibleMethod("getShowTimeList"),
            dmResourceListGetters = listOf(FakeDmResource::class.java.accessibleMethod("getCardsList"))
        )
        assertTrue(getterOnlyInspector.isComplete)
        // Proto3 default empty instance (getSerializedSize() == 0) MUST NOT falsely lock out DEEP_SLEEP!
        assertFalse(
            getterOnlyInspector.hasNonDanmakuOverlay(
                FakeMaterialDetail(FakeMaterialVideoGuide(rightMaterial = FakeProtoPayload(0)))
            )
        )
        // Populated rightMaterial proto3 message MUST block DEEP_SLEEP.
        assertTrue(
            getterOnlyInspector.hasNonDanmakuOverlay(
                FakeMaterialDetail(FakeMaterialVideoGuide(rightMaterial = FakeProtoPayload(16)))
            )
        )
        // Non-empty materialList MUST block DEEP_SLEEP.
        assertTrue(
            getterOnlyInspector.hasNonDanmakuOverlay(
                FakeMaterialDetail(FakeMaterialVideoGuide(materials = listOf("card")))
            )
        )

        val hasGetterInspector = HostChronosSignalBinder.ViewProgressInspector(
            getVideoGuide = FakeMaterialDetail::class.java.accessibleMethod("getVideoGuide"),
            getVideoPoint = null,
            getVideoPointList = null,
            guideListGetters = listOf(FakeMaterialVideoGuide::class.java.accessibleMethod("getMaterialList")),
            hasContractCard = null,
            getContractCard = null,
            hasRightMaterial = FakeMaterialVideoGuide::class.java.accessibleMethod("hasRightMaterial"),
            getRightMaterial = FakeMaterialVideoGuide::class.java.accessibleMethod("getRightMaterial"),
            getDmResource = FakeMaterialDetail::class.java.accessibleMethod("getDmResource"),
            getAttentionCard = FakeDmResource::class.java.accessibleMethod("getAttentionCard"),
            getShowTimeList = FakeAttentionCard::class.java.accessibleMethod("getShowTimeList"),
            dmResourceListGetters = listOf(FakeDmResource::class.java.accessibleMethod("getCardsList"))
        )
        assertFalse(
            hasGetterInspector.hasNonDanmakuOverlay(
                FakeMaterialDetail(
                    FakeMaterialVideoGuide(
                        rightMaterial = FakeProtoPayload(16),
                        rightMaterialPresent = false
                    )
                )
            )
        )
        assertTrue(
            hasGetterInspector.hasNonDanmakuOverlay(
                FakeMaterialDetail(
                    FakeMaterialVideoGuide(
                        rightMaterial = FakeProtoPayload(0),
                        rightMaterialPresent = true
                    )
                )
            )
        )
    }
}

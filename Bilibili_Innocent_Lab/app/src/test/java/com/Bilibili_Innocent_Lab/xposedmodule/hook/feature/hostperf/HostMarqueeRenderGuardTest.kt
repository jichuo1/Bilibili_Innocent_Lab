// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.hostperf

import android.text.TextUtils
import android.view.View
import android.view.ViewTreeObserver
import android.widget.TextView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HostMarqueeRenderGuardTest {

    private class FakeObserverBinding : HostPerfWindowWakeRegistry.TreeObserverBinding {
        val scrollListeners = mutableListOf<ViewTreeObserver.OnScrollChangedListener>()
        val layoutListeners = mutableListOf<ViewTreeObserver.OnGlobalLayoutListener>()
        val preDrawListeners = mutableListOf<ViewTreeObserver.OnPreDrawListener>()
        override var isAlive: Boolean = true

        override fun addOnScrollChangedListener(listener: ViewTreeObserver.OnScrollChangedListener) {
            scrollListeners.add(listener)
        }

        override fun removeOnScrollChangedListener(listener: ViewTreeObserver.OnScrollChangedListener) {
            scrollListeners.remove(listener)
        }

        override fun addOnGlobalLayoutListener(listener: ViewTreeObserver.OnGlobalLayoutListener) {
            layoutListeners.add(listener)
        }

        override fun removeOnGlobalLayoutListener(listener: ViewTreeObserver.OnGlobalLayoutListener) {
            layoutListeners.remove(listener)
        }

        override fun addOnPreDrawListener(listener: ViewTreeObserver.OnPreDrawListener) {
            preDrawListeners.add(listener)
        }

        override fun removeOnPreDrawListener(listener: ViewTreeObserver.OnPreDrawListener) {
            preDrawListeners.remove(listener)
        }

        override fun matches(other: HostPerfWindowWakeRegistry.TreeObserverBinding?): Boolean = other === this
    }

    private class FakeRootView : View(null) {
        var attached = true
        val attachListeners = mutableListOf<OnAttachStateChangeListener>()

        override fun isAttachedToWindow(): Boolean = attached
        override fun getRootView(): View = this
        override fun addOnAttachStateChangeListener(listener: OnAttachStateChangeListener) {
            attachListeners.add(listener)
        }

        override fun removeOnAttachStateChangeListener(listener: OnAttachStateChangeListener) {
            attachListeners.remove(listener)
        }

        fun detach() {
            attached = false
            attachListeners.toList().forEach { it.onViewDetachedFromWindow(this) }
        }
    }

    private class FakeMarqueeTextView(private val root: View?) : TextView(null) {
        var attached = true
        var fakeWidth = 369
        var fakeHeight = 45
        var fakeEllipsize: TextUtils.TruncateAt? = TextUtils.TruncateAt.MARQUEE
        var invalidateCount = 0
        val attachListeners = mutableListOf<OnAttachStateChangeListener>()

        override fun isAttachedToWindow(): Boolean = attached
        override fun getRootView(): View = root ?: this
        override fun addOnAttachStateChangeListener(listener: OnAttachStateChangeListener) {
            attachListeners.add(listener)
        }

        override fun removeOnAttachStateChangeListener(listener: OnAttachStateChangeListener) {
            attachListeners.remove(listener)
        }

        fun detach() {
            attached = false
            attachListeners.toList().forEach { it.onViewDetachedFromWindow(this) }
        }

        fun reattach() {
            attached = true
            attachListeners.toList().forEach { it.onViewAttachedToWindow(this) }
        }
    }

    private class FakeAccessor(
        override var isBound: Boolean = true,
        var enabled: Boolean = true,
        var scrolling: Boolean = true,
        var textWidth: Float = 600f,
        var x1: Float = 0f,
        var x2: Float = 650f,
        var speed: Float = 1.0f,
        var gap: Float = 50f
    ) : HostMarqueeRenderGuard.FieldAccessor {
        override fun isEnabled(view: TextView): Boolean = enabled
        override fun isScrolling(view: TextView): Boolean = scrolling
        override fun setScrolling(view: TextView, value: Boolean) {
            scrolling = value
        }

        override fun getTextWidth(view: TextView): Float = textWidth
        override fun getX1(view: TextView): Float = x1
        override fun setX1(view: TextView, value: Float) {
            x1 = value
        }

        override fun getX2(view: TextView): Float = x2
        override fun setX2(view: TextView, value: Float) {
            x2 = value
        }

        override fun getSpeed(view: TextView): Float = speed
        override fun getGap(view: TextView): Float = gap
    }

    private data class ScheduledTask(val runnable: Runnable, val runAtMs: Long)

    private class Harness(
        val accessor: FakeAccessor = FakeAccessor(),
        var nowMs: Long = 1000L,
        var visible: Boolean = true,
        var geometryVisible: Boolean = false
    ) {
        val observer = FakeObserverBinding()
        val root = FakeRootView()
        val view = FakeMarqueeTextView(root)
        val delayedTasks = mutableListOf<ScheduledTask>()
        val trailingTasks = mutableListOf<ScheduledTask>()
        val postedTasks = mutableListOf<Runnable>()
        var offscreenPausedCallbacks = 0
        var pacedCallbacks = 0
        var visibilityChecks = 0

        private val trailingScheduler = object : HostPerfWindowWakeRegistry.TrailingScheduler {
            override fun postDelayed(anchor: View, task: Runnable, delayMs: Long) {
                trailingTasks.add(ScheduledTask(task, nowMs + delayMs))
            }

            override fun cancel(anchor: View, task: Runnable) {
                trailingTasks.removeAll { it.runnable === task }
            }
        }

        val guard = HostMarqueeRenderGuard(
            accessor = accessor,
            clock = { nowMs },
            visibilityChecker = { _, _ ->
                visibilityChecks++
                visible
            },
            geometryVisibleChecker = { _, _ -> geometryVisible },
            mainThreadCheck = { true },
            observerFactory = { observer },
            trailingScheduler = trailingScheduler,
            postDelayed = { _, runnable, delayMs ->
                delayedTasks.add(ScheduledTask(runnable, nowMs + delayMs))
            },
            removeCallbacks = { _, runnable ->
                delayedTasks.removeAll { it.runnable === runnable }
            },
            postOnce = { _, runnable ->
                postedTasks.add(runnable)
            },
            invalidateView = { v -> (v as FakeMarqueeTextView).invalidateCount++ },
            ellipsizeGetter = { (it as FakeMarqueeTextView).fakeEllipsize },
            ellipsizeSetter = { v, truncateAt -> (v as FakeMarqueeTextView).fakeEllipsize = truncateAt },
            widthGetter = { (it as FakeMarqueeTextView).fakeWidth },
            heightGetter = { (it as FakeMarqueeTextView).fakeHeight },
            onFirstOffscreenPaused = { offscreenPausedCallbacks++ },
            onFirstPaced = { pacedCallbacks++ }
        )

        fun drainDueTasks() {
            val due = delayedTasks.filter { it.runAtMs <= nowMs }.toList()
            delayedTasks.removeAll(due.toSet())
            due.forEach { it.runnable.run() }
        }

        fun drainDueTrailingTasks() {
            val due = trailingTasks.filter { it.runAtMs <= nowMs }.toList()
            trailingTasks.removeAll(due.toSet())
            due.forEach { it.runnable.run() }
        }

        fun drainPostedTasks() {
            val copy = postedTasks.toList()
            postedTasks.clear()
            copy.forEach { it.run() }
        }
    }

    @Test
    fun `suppresses redundant platform marquee ellipsize and restores on disable`() {
        val h = Harness()
        h.guard.onInitialized(h.view)
        assertEquals(TextUtils.TruncateAt.END, h.view.fakeEllipsize)

        h.guard.onBeforeSetCustomMarqueeEnable(h.view, false)
        h.accessor.enabled = false
        h.guard.onAfterSetCustomMarqueeEnable(h.view, false)
        assertEquals(TextUtils.TruncateAt.MARQUEE, h.view.fakeEllipsize)

        h.guard.onBeforeSetCustomMarqueeEnable(h.view, true)
        h.accessor.enabled = true
        h.guard.onAfterSetCustomMarqueeEnable(h.view, true)
        assertEquals(TextUtils.TruncateAt.END, h.view.fakeEllipsize)
    }

    @Test
    fun `visible marquee paces to 30fps with time-compensated speed and seamless wrap`() {
        val h = Harness()
        h.guard.onInitialized(h.view)

        assertEquals(HostMarqueeRenderGuard.DrawAction.PACED, h.guard.onBeforeDraw(h.view))
        assertFalse(h.accessor.scrolling)
        assertEquals(0f, h.accessor.x1, 0.001f)
        assertEquals(650f, h.accessor.x2, 0.001f)
        h.guard.onAfterDraw(h.view)
        assertTrue(h.accessor.scrolling)
        assertEquals(1, h.delayedTasks.size)
        assertEquals(1000L + HostMarqueeRenderGuard.TARGET_POST_DELAY_MS, h.delayedTasks[0].runAtMs)
        assertEquals(1, h.pacedCallbacks)

        h.nowMs = 1033L
        h.drainDueTasks()
        assertEquals(1, h.view.invalidateCount)

        assertEquals(HostMarqueeRenderGuard.DrawAction.PACED, h.guard.onBeforeDraw(h.view))
        val expectedStep = 33f / HostMarqueeRenderGuard.BASELINE_60HZ_FRAME_MS
        assertEquals(-expectedStep, h.accessor.x1, 0.01f)
        assertEquals(650f - expectedStep, h.accessor.x2, 0.01f)
        h.guard.onAfterDraw(h.view)

        h.accessor.x1 = -599.5f
        h.accessor.x2 = 50.5f
        h.nowMs = 1066L
        assertEquals(HostMarqueeRenderGuard.DrawAction.PACED, h.guard.onBeforeDraw(h.view))
        assertEquals(50.5f - expectedStep, h.accessor.x2, 0.01f)
        assertEquals(h.accessor.x2 + 650f, h.accessor.x1, 0.01f)
        h.guard.onAfterDraw(h.view)
    }

    @Test
    fun `alpha zero fade-in populates DisplayList on first frame then pauses without spinning`() {
        // Parent fading in from alpha=0: visibilityChecker=false, geometryVisibleChecker=true.
        val h = Harness(visible = false, geometryVisible = true)
        h.guard.onInitialized(h.view)

        // Frame 0: MUST draw via PACED (not SKIP_OFFSCREEN) so hardware DisplayList is populated!
        assertEquals(HostMarqueeRenderGuard.DrawAction.PACED, h.guard.onBeforeDraw(h.view))
        assertFalse(h.accessor.scrolling)
        h.guard.onAfterDraw(h.view)
        assertTrue(h.accessor.scrolling)
        // Paused immediately after frame 0 without scheduling a spinning 30fps tick!
        assertTrue(h.delayedTasks.isEmpty())
        assertEquals(1, h.guard.pausedCountFor(h.root))
        assertEquals(1, h.offscreenPausedCallbacks)

        // Subsequent draw while still alpha=0 can safely SKIP_OFFSCREEN since DisplayList already has content.
        assertEquals(HostMarqueeRenderGuard.DrawAction.SKIP_OFFSCREEN, h.guard.onBeforeDraw(h.view))
        h.guard.onAfterDraw(h.view)

        // Parent fades in 10ms later (inside 50ms preDraw throttle window) and UI settles:
        // trailing wake scheduled by HostPerfWindowWakeRegistry wakes it reliably!
        h.visible = true
        h.nowMs = 1010L
        h.observer.preDrawListeners.first().onPreDraw()
        assertEquals(0, h.view.invalidateCount)
        assertEquals(1, h.trailingTasks.size)

        h.nowMs = 1050L
        h.drainDueTrailingTasks()
        assertEquals(1, h.view.invalidateCount)
        assertEquals(0, h.guard.pausedCountFor(h.root))
        assertTrue(h.observer.preDrawListeners.isEmpty())
    }

    @Test
    fun `detach unregisters paused view from window observer and reattach resumes scrolling`() {
        val h = Harness(visible = false, geometryVisible = false)
        h.guard.onInitialized(h.view)

        assertEquals(HostMarqueeRenderGuard.DrawAction.SKIP_OFFSCREEN, h.guard.onBeforeDraw(h.view))
        assertEquals(1, h.guard.pausedCountFor(h.root))
        assertTrue(h.guard.isObserving(h.root))

        // Detaching the only offscreen marquee view MUST stop ViewTreeObserver immediately!
        h.view.detach()
        assertEquals(0, h.guard.pausedCountFor(h.root))
        assertFalse(h.guard.isObserving(h.root))
        assertTrue(h.observer.preDrawListeners.isEmpty())

        // Reattaching in RecyclerView/ViewPager2 MUST trigger invalidate so scrolling resumes!
        h.visible = true
        h.view.reattach()
        assertEquals(1, h.view.invalidateCount)
    }

    @Test
    fun `setText during active pacing schedules guarded fallback wakeup if host skips redraw`() {
        val h = Harness(visible = true)
        h.guard.onInitialized(h.view)

        h.guard.onBeforeDraw(h.view)
        h.guard.onAfterDraw(h.view)
        assertEquals(1, h.delayedTasks.size)

        // Host updates text without causing a synchronous onDraw.
        h.guard.onAfterSetText(h.view, "New very long title text")
        assertTrue(h.delayedTasks.isEmpty())
        assertEquals(1, h.postedTasks.size)

        // Fallback wakeup fires -> triggers invalidate so marquee does NOT freeze!
        h.drainPostedTasks()
        assertEquals(1, h.view.invalidateCount)
    }

    @Test
    fun `setText fallback wakeup is a no-op if host already redrew`() {
        val h = Harness(visible = true)
        h.guard.onInitialized(h.view)

        h.guard.onBeforeDraw(h.view)
        h.guard.onAfterDraw(h.view)

        h.guard.onAfterSetText(h.view, "New title")
        // Host redraws normally at t=1010 before posted fallback runs.
        h.nowMs = 1010L
        h.guard.onBeforeDraw(h.view)
        h.guard.onAfterDraw(h.view)

        h.drainPostedTasks()
        assertEquals(0, h.view.invalidateCount)
    }

    @Test
    fun `early unrelated redraw defers pending tick and same-frame draw reuses visibility check`() {
        val h = Harness(visible = true)
        h.guard.onInitialized(h.view)

        h.guard.onBeforeDraw(h.view)
        h.guard.onAfterDraw(h.view)
        assertEquals(1, h.visibilityChecks)

        h.nowMs = 1016L
        h.guard.onBeforeDraw(h.view)
        h.guard.onAfterDraw(h.view)
        assertEquals(1, h.delayedTasks.size)

        h.nowMs = 1026L
        h.drainDueTasks()
        assertEquals(0, h.view.invalidateCount)
        assertEquals(1042L, h.delayedTasks[0].runAtMs)

        h.nowMs = 1042L
        h.drainDueTasks()
        assertEquals(1, h.view.invalidateCount)
        val checksAfterTick = h.visibilityChecks

        // Draw 3ms after tick reuses tick visibility check without redundant traversal.
        h.nowMs = 1045L
        assertEquals(HostMarqueeRenderGuard.DrawAction.PACED, h.guard.onBeforeDraw(h.view))
        assertEquals(checksAfterTick, h.visibilityChecks)
        h.guard.onAfterDraw(h.view)
    }

    @Test
    fun `restores scrolling flag on throw and root detach cleans watcher state`() {
        val h = Harness(visible = true)
        h.guard.onInitialized(h.view)

        assertEquals(HostMarqueeRenderGuard.DrawAction.PACED, h.guard.onBeforeDraw(h.view))
        assertFalse(h.accessor.scrolling)
        h.guard.onAfterDraw(h.view, threw = true)
        assertTrue(h.accessor.scrolling)
        assertTrue(h.delayedTasks.isEmpty())

        h.visible = false
        h.geometryVisible = false
        assertEquals(HostMarqueeRenderGuard.DrawAction.SKIP_OFFSCREEN, h.guard.onBeforeDraw(h.view))
        assertEquals(1, h.guard.watcherCount())
        h.root.detach()
        assertEquals(0, h.guard.watcherCount())
        assertTrue(h.observer.scrollListeners.isEmpty())
        assertTrue(h.observer.preDrawListeners.isEmpty())
        // Still-attached child view receives restore invalidate on root detach.
        assertEquals(1, h.view.invalidateCount)
    }

    @Test
    fun `throttled predraw schedules trailing wake`() {
        val h = Harness(visible = false, geometryVisible = false)
        h.guard.onInitialized(h.view)

        assertEquals(HostMarqueeRenderGuard.DrawAction.SKIP_OFFSCREEN, h.guard.onBeforeDraw(h.view))
        assertEquals(1, h.guard.pausedCountFor(h.root))
        assertTrue(h.observer.preDrawListeners.isNotEmpty())

        // Advance past initial registration check window so first preDraw wakes immediately.
        h.nowMs = 1060L
        h.observer.preDrawListeners.first().onPreDraw()
        assertEquals(0, h.view.invalidateCount)
        assertTrue(h.trailingTasks.isEmpty())

        // Inside the 50ms throttle window after t=1060, visibility flips true and UI settles:
        // must coalesce a single trailing wake for remaining 30ms (at t=1110).
        h.visible = true
        h.nowMs = 1080L
        h.observer.preDrawListeners.first().onPreDraw()
        h.nowMs = 1090L
        h.observer.preDrawListeners.first().onPreDraw()
        assertEquals(0, h.view.invalidateCount)
        assertEquals(1, h.trailingTasks.size)
        assertEquals(1110L, h.trailingTasks.first().runAtMs)

        h.nowMs = 1110L
        h.drainDueTrailingTasks()
        assertEquals(1, h.view.invalidateCount)
        assertEquals(0, h.guard.pausedCountFor(h.root))
        assertTrue(h.observer.preDrawListeners.isEmpty())
    }
}

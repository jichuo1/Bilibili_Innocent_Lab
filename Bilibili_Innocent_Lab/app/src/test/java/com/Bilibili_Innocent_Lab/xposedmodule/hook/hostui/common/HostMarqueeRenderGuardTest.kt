// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.Bilibili_Innocent_Lab.xposedmodule.hook.hostui.common

import android.text.TextUtils
import android.view.View
import android.view.ViewTreeObserver
import android.widget.TextView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HostMarqueeRenderGuardTest {

    private class FakeObserverBinding : HostOffscreenAnimatedDrawableGuard.TreeObserverBinding {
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

        override fun matches(other: HostOffscreenAnimatedDrawableGuard.TreeObserverBinding?): Boolean = other === this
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
        var visible: Boolean = true
    ) {
        val observer = FakeObserverBinding()
        val root = FakeRootView()
        val view = FakeMarqueeTextView(root)
        val delayedTasks = mutableListOf<ScheduledTask>()
        val postedTasks = mutableListOf<Runnable>()
        var offscreenPausedCallbacks = 0
        var pacedCallbacks = 0
        var visibilityChecks = 0

        val guard = HostMarqueeRenderGuard(
            accessor = accessor,
            clock = { nowMs },
            visibilityChecker = { _, _ ->
                visibilityChecks++
                visible
            },
            mainThreadCheck = { true },
            observerFactory = { observer },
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

        // Frame 0: initial position untouched, host scrolling suppressed during draw then restored.
        assertEquals(HostMarqueeRenderGuard.DrawAction.PACED, h.guard.onBeforeDraw(h.view))
        assertFalse(h.accessor.scrolling)
        assertEquals(0f, h.accessor.x1, 0.001f)
        assertEquals(650f, h.accessor.x2, 0.001f)
        h.guard.onAfterDraw(h.view)
        assertTrue(h.accessor.scrolling)
        assertEquals(1, h.delayedTasks.size)
        assertEquals(1000L + HostMarqueeRenderGuard.TARGET_POST_DELAY_MS, h.delayedTasks[0].runAtMs)
        assertEquals(1, h.pacedCallbacks)

        // Tick fires at +33.33ms (e.g. next 30fps VSync): invalidates view.
        h.nowMs = 1033L
        h.drainDueTasks()
        assertEquals(1, h.view.invalidateCount)

        // Frame 1 at +33ms: advances by ~2.0px (same 60px/s physical speed as 60Hz).
        assertEquals(HostMarqueeRenderGuard.DrawAction.PACED, h.guard.onBeforeDraw(h.view))
        val expectedStep = 33f / HostMarqueeRenderGuard.BASELINE_60HZ_FRAME_MS
        assertEquals(-expectedStep, h.accessor.x1, 0.01f)
        assertEquals(650f - expectedStep, h.accessor.x2, 0.01f)
        h.guard.onAfterDraw(h.view)

        // Wrap-around check: when x1 crosses -textWidth, x1 wraps to x2 + textWidth + gap with zero jump.
        h.accessor.x1 = -599.5f
        h.accessor.x2 = 50.5f
        h.nowMs = 1066L
        assertEquals(HostMarqueeRenderGuard.DrawAction.PACED, h.guard.onBeforeDraw(h.view))
        assertEquals(50.5f - expectedStep, h.accessor.x2, 0.01f)
        assertEquals(h.accessor.x2 + 650f, h.accessor.x1, 0.01f)
        h.guard.onAfterDraw(h.view)
    }

    @Test
    fun `early unrelated redraw defers pending tick without extra invalidation`() {
        val h = Harness()
        h.guard.onInitialized(h.view)

        // Draw at t=1000 schedules tick at t=1026.
        h.guard.onBeforeDraw(h.view)
        h.guard.onAfterDraw(h.view)

        // Unrelated parent scroll triggers draw at t=1016 (16ms later).
        h.nowMs = 1016L
        h.guard.onBeforeDraw(h.view)
        h.guard.onAfterDraw(h.view)
        assertEquals(1, h.delayedTasks.size)

        // Original tick wakes at t=1026: only 10ms since last draw, defers by 16ms instead of invalidating.
        h.nowMs = 1026L
        h.drainDueTasks()
        assertEquals(0, h.view.invalidateCount)
        assertEquals(1, h.delayedTasks.size)
        assertEquals(1042L, h.delayedTasks[0].runAtMs)

        // At t=1042 tick fires and invalidates once.
        h.nowMs = 1042L
        h.drainDueTasks()
        assertEquals(1, h.view.invalidateCount)
    }

    @Test
    fun `offscreen view pauses completely and wakes immediately on return to viewport`() {
        val h = Harness(visible = false)
        h.guard.onInitialized(h.view)

        assertEquals(HostMarqueeRenderGuard.DrawAction.SKIP_OFFSCREEN, h.guard.onBeforeDraw(h.view))
        h.guard.onAfterDraw(h.view)
        assertTrue(h.delayedTasks.isEmpty())
        assertEquals(1, h.guard.pausedCountFor(h.root))
        assertEquals(1, h.offscreenPausedCallbacks)
        assertEquals(1, h.observer.scrollListeners.size)

        // Scrolling while still offscreen keeps it paused.
        h.observer.scrollListeners.first().onScrollChanged()
        assertEquals(0, h.view.invalidateCount)
        assertEquals(1, h.guard.pausedCountFor(h.root))

        // Returns to visible viewport: scroll wakes immediately and removes observers.
        h.visible = true
        h.nowMs = 60_000L
        h.observer.scrollListeners.first().onScrollChanged()
        assertEquals(1, h.view.invalidateCount)
        assertEquals(0, h.guard.pausedCountFor(h.root))
        assertTrue(h.observer.scrollListeners.isEmpty())

        // First draw after long pause does NOT teleport x1/x2 across 59 seconds.
        assertEquals(HostMarqueeRenderGuard.DrawAction.PACED, h.guard.onBeforeDraw(h.view))
        assertEquals(0f, h.accessor.x1, 0.001f)
        assertEquals(650f, h.accessor.x2, 0.001f)
        h.guard.onAfterDraw(h.view)
    }

    @Test
    fun `going offscreen between ticks pauses without firing a wasted invalidate`() {
        val h = Harness(visible = true)
        h.guard.onInitialized(h.view)

        h.guard.onBeforeDraw(h.view)
        h.guard.onAfterDraw(h.view)

        // User switches to Comments tab before next tick fires.
        h.visible = false
        h.nowMs = 1030L
        h.drainDueTasks()

        assertEquals(0, h.view.invalidateCount)
        assertTrue(h.delayedTasks.isEmpty())
        assertEquals(1, h.guard.pausedCountFor(h.root))
    }

    @Test
    fun `zero size view skips offscreen and short text passes through untouched`() {
        val h = Harness(visible = true)
        h.view.fakeWidth = 0
        h.view.fakeHeight = 0
        assertEquals(HostMarqueeRenderGuard.DrawAction.SKIP_OFFSCREEN, h.guard.onBeforeDraw(h.view))
        assertTrue(h.delayedTasks.isEmpty())

        // Short text (textWidth <= width) passes through with zero scheduled ticks.
        h.view.fakeWidth = 500
        h.view.fakeHeight = 45
        h.accessor.textWidth = 300f
        assertEquals(HostMarqueeRenderGuard.DrawAction.PASSTHROUGH, h.guard.onBeforeDraw(h.view))
        h.guard.onAfterDraw(h.view)
        assertTrue(h.delayedTasks.isEmpty())
    }

    @Test
    fun `restores scrolling flag even if host onDraw throws and cancels tick on detach`() {
        val h = Harness(visible = true)
        h.guard.onInitialized(h.view)

        assertEquals(HostMarqueeRenderGuard.DrawAction.PACED, h.guard.onBeforeDraw(h.view))
        assertFalse(h.accessor.scrolling)
        h.guard.onAfterDraw(h.view, threw = true)
        assertTrue(h.accessor.scrolling)
        assertTrue(h.delayedTasks.isEmpty())

        // Normal draw schedules tick; detaching view cancels pending tick.
        h.guard.onBeforeDraw(h.view)
        h.guard.onAfterDraw(h.view)
        assertEquals(1, h.delayedTasks.size)
        h.view.detach()
        assertTrue(h.delayedTasks.isEmpty())
    }

    @Test
    fun `same-frame draw after tick reuses tick visibility check without redundant traversal`() {
        val h = Harness(visible = true)
        h.guard.onInitialized(h.view)

        h.guard.onBeforeDraw(h.view)
        h.guard.onAfterDraw(h.view)
        assertEquals(1, h.visibilityChecks)

        // Tick checks visibility once at t=1030 and calls invalidate(); onDraw 3ms later reuses it.
        h.nowMs = 1030L
        h.drainDueTasks()
        assertEquals(2, h.visibilityChecks)

        h.nowMs = 1033L
        assertEquals(HostMarqueeRenderGuard.DrawAction.PACED, h.guard.onBeforeDraw(h.view))
        assertEquals(2, h.visibilityChecks)
        h.guard.onAfterDraw(h.view)

        // An unrelated draw > 8ms later still checks visibility normally.
        h.nowMs = 1050L
        h.visible = false
        assertEquals(HostMarqueeRenderGuard.DrawAction.SKIP_OFFSCREEN, h.guard.onBeforeDraw(h.view))
        assertEquals(3, h.visibilityChecks)
    }

    @Test
    fun `root detach cleans watcher state`() {
        val h = Harness(visible = false)
        h.guard.onBeforeDraw(h.view)
        assertEquals(1, h.guard.watcherCount())
        h.root.detach()
        assertEquals(0, h.guard.watcherCount())
        assertTrue(h.observer.scrollListeners.isEmpty())
        assertTrue(h.observer.preDrawListeners.isEmpty())
    }
}

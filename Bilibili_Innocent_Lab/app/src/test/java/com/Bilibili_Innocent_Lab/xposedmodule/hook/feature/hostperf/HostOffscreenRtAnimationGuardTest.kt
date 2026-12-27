// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.hostperf

import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.PixelFormat
import android.graphics.drawable.Drawable
import android.view.View
import android.view.ViewTreeObserver
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class HostOffscreenRtAnimationGuardTest {

    private class FakeObserverBinding : HostPerfWindowWakeRegistry.TreeObserverBinding {
        override var isAlive = true
        val scrollListeners = mutableListOf<ViewTreeObserver.OnScrollChangedListener>()
        val layoutListeners = mutableListOf<ViewTreeObserver.OnGlobalLayoutListener>()
        val preDrawListeners = mutableListOf<ViewTreeObserver.OnPreDrawListener>()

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

        fun dispatchScroll() = scrollListeners.toList().forEach { it.onScrollChanged() }
        fun dispatchPreDraw() = preDrawListeners.toList().forEach { it.onPreDraw() }
    }

    private class FakeTrailingScheduler : HostPerfWindowWakeRegistry.TrailingScheduler {
        var pendingTask: Runnable? = null
        var lastDelayMs: Long = -1L

        override fun postDelayed(anchor: View, task: Runnable, delayMs: Long) {
            pendingTask = task
            lastDelayMs = delayMs
        }

        override fun cancel(anchor: View, task: Runnable) {
            if (pendingTask === task) pendingTask = null
        }

        fun fire() {
            val task = pendingTask ?: return
            pendingTask = null
            task.run()
        }
    }

    private class FakeView(private val root: View? = null) : View(null) {
        var attached = true
        val attachListeners = mutableListOf<OnAttachStateChangeListener>()

        override fun isAttachedToWindow(): Boolean = attached
        override fun getRootView(): View = root ?: this
        override fun addOnAttachStateChangeListener(listener: OnAttachStateChangeListener) {
            attachListeners.add(listener)
        }

        override fun removeOnAttachStateChangeListener(listener: OnAttachStateChangeListener) {
            attachListeners.remove(listener)
        }

        fun dispatchDetach() {
            attached = false
            attachListeners.toList().forEach { it.onViewDetachedFromWindow(this) }
        }
    }

    private class FakeDrawable : Drawable() {
        var callbackTarget: Callback? = null
        override fun draw(canvas: Canvas) = Unit
        override fun setAlpha(alpha: Int) = Unit
        override fun setColorFilter(colorFilter: ColorFilter?) = Unit
        @Suppress("OVERRIDE_DEPRECATION")
        override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
        override fun getCallback(): Callback? = callbackTarget
    }

    @Test
    fun `pauses offscreen infinite animation and resumes with invalidate when visible`() {
        val root = FakeView()
        val owner = FakeView(root)
        val drawable = FakeDrawable().apply { callbackTarget = owner }
        val obs = FakeObserverBinding()
        var now = 1_000L
        var running = true
        var visible = false
        var starts = 0
        var stops = 0
        var invalidates = 0
        var firstPaused = 0

        val guard = HostOffscreenRtAnimationGuard(
            isRunning = { running },
            isInfiniteLoop = { true },
            startDrawable = { running = true; starts++ },
            stopDrawable = { running = false; stops++ },
            invalidateOwner = { invalidates++ },
            ownerHoldsDrawable = { v, d -> d.callback === v },
            clock = { now },
            visibilityChecker = { _, _ -> visible },
            laidOutChecker = { true },
            mainThreadCheck = { true },
            observerFactory = { obs },
            onFirstPaused = { _, _ -> firstPaused++ }
        )

        guard.onDrawableDrawn(drawable, owner)
        assertFalse(running)
        assertEquals(1, stops)
        assertEquals(1, firstPaused)
        assertTrue(guard.isPausedByGuard(drawable))
        assertTrue(guard.shouldSuppressEndCallback(drawable))

        visible = true
        now = 1_050L
        obs.dispatchScroll()
        assertTrue(running)
        assertEquals(1, starts)
        assertEquals(1, invalidates)
        assertFalse(guard.isPausedByGuard(drawable))
        assertTrue(guard.shouldSuppressStartCallback(drawable))
        // 仅消费一次合成 start 回调
        assertFalse(guard.shouldSuppressStartCallback(drawable))
    }

    @Test
    fun `non-infinite animation is never paused offscreen`() {
        val root = FakeView()
        val owner = FakeView(root)
        val drawable = FakeDrawable().apply { callbackTarget = owner }
        var running = true
        var stops = 0
        val guard = HostOffscreenRtAnimationGuard(
            isRunning = { running },
            isInfiniteLoop = { false },
            stopDrawable = { running = false; stops++ },
            ownerHoldsDrawable = { v, d -> d.callback === v },
            visibilityChecker = { _, _ -> false },
            laidOutChecker = { true },
            mainThreadCheck = { true },
            observerFactory = { FakeObserverBinding() }
        )

        guard.onDrawableDrawn(drawable, owner)
        assertTrue(running)
        assertEquals(0, stops)
        assertFalse(guard.isPausedByGuard(drawable))
    }

    @Test
    fun `throttled predraw schedules trailing wake for idle resume`() {
        val root = FakeView()
        val owner = FakeView(root)
        val drawable = FakeDrawable().apply { callbackTarget = owner }
        val obs = FakeObserverBinding()
        val scheduler = FakeTrailingScheduler()
        var now = 2_000L
        var running = true
        var visible = false

        val guard = HostOffscreenRtAnimationGuard(
            isRunning = { running },
            isInfiniteLoop = { true },
            startDrawable = { running = true },
            stopDrawable = { running = false },
            invalidateOwner = {},
            ownerHoldsDrawable = { v, d -> d.callback === v },
            clock = { now },
            visibilityChecker = { _, _ -> visible },
            laidOutChecker = { true },
            mainThreadCheck = { true },
            observerFactory = { obs },
            trailingScheduler = scheduler
        )

        guard.onDrawableDrawn(drawable, owner)
        assertFalse(running)

        now = 2_030L
        visible = true
        obs.dispatchPreDraw()
        assertFalse(running)
        assertEquals(50L, scheduler.lastDelayMs)

        now = 2_080L
        scheduler.fire()
        assertTrue(running)
        assertFalse(guard.isPausedByGuard(drawable))
    }

    @Test
    fun `external start keeps pending synthetic end suppression intact`() {
        val root = FakeView()
        val owner = FakeView(root)
        val drawable = FakeDrawable().apply { callbackTarget = owner }
        val obs = FakeObserverBinding()
        var now = 5_000L
        var running = true
        var visible = false

        val guard = HostOffscreenRtAnimationGuard(
            isRunning = { running },
            isInfiniteLoop = { true },
            startDrawable = { running = true },
            stopDrawable = { running = false },
            invalidateOwner = {},
            ownerHoldsDrawable = { v, d -> d.callback === v },
            clock = { now },
            visibilityChecker = { _, _ -> visible },
            laidOutChecker = { true },
            mainThreadCheck = { true },
            observerFactory = { obs }
        )

        guard.onDrawableDrawn(drawable, owner)
        assertTrue(guard.isPausedByGuard(drawable))

        visible = true
        running = true
        guard.onExternalStart(drawable)
        assertFalse(guard.isPausedByGuard(drawable))
        // 先前护卫 stop() 产生的滞留合成 onAnimationEnd 在 300ms 窗口内仍须被吞掉一次。
        now = 5_100L
        assertTrue(guard.shouldSuppressEndCallback(drawable))
        assertFalse(guard.shouldSuppressEndCallback(drawable))
    }

    @Test
    fun `shared multi-host drawable resumes and stays permanently exempt`() {
        val root = FakeView()
        val ownerA = FakeView(root)
        val ownerB = FakeView(root)
        val drawable = FakeDrawable()
        val obs = FakeObserverBinding()
        var running = true
        var starts = 0
        var stops = 0
        val guard = HostOffscreenRtAnimationGuard(
            isRunning = { running },
            isInfiniteLoop = { true },
            startDrawable = { running = true; starts++ },
            stopDrawable = { running = false; stops++ },
            invalidateOwner = {},
            ownerHoldsDrawable = { _, _ -> true },
            clock = { 1_000L },
            visibilityChecker = { v, _ -> v === ownerB },
            laidOutChecker = { true },
            mainThreadCheck = { true },
            observerFactory = { obs }
        )

        guard.onDrawableDrawn(drawable, ownerA)
        assertFalse(running)
        assertEquals(1, stops)

        guard.onDrawableDrawn(drawable, ownerB)
        assertTrue(running)
        assertEquals(1, starts)
        assertTrue(guard.isMultiHostExempt(drawable))

        guard.onDrawableDrawn(drawable, ownerA)
        assertTrue(running)
        assertEquals(1, stops)
    }

    @Test
    fun `recycled owner no longer holding drawable does not resurrect old animation`() {
        val root = FakeView()
        val owner = FakeView(root)
        val drawable = FakeDrawable().apply { callbackTarget = owner }
        val obs = FakeObserverBinding()
        var running = true
        var visible = false
        var starts = 0
        val removed = mutableListOf<Drawable>()

        val guard = HostOffscreenRtAnimationGuard(
            isRunning = { running },
            isInfiniteLoop = { true },
            startDrawable = { running = true; starts++ },
            stopDrawable = { running = false },
            invalidateOwner = {},
            ownerHoldsDrawable = { v, d -> d.callback === v },
            clock = { 1_000L },
            visibilityChecker = { _, _ -> visible },
            laidOutChecker = { true },
            mainThreadCheck = { true },
            observerFactory = { obs },
            onStateRemoved = { removed.add(it) }
        )

        guard.onDrawableDrawn(drawable, owner)
        assertFalse(running)

        drawable.callbackTarget = null
        visible = true
        obs.dispatchScroll()
        assertFalse(running)
        assertEquals(0, starts)
        assertTrue(removed.contains(drawable))
    }

    @Test
    fun `root detach resumes paused drawable before removing state`() {
        val root = FakeView()
        val owner = FakeView(root)
        val drawable = FakeDrawable().apply { callbackTarget = owner }
        val obs = FakeObserverBinding()
        var running = true
        var starts = 0
        val guard = HostOffscreenRtAnimationGuard(
            isRunning = { running },
            isInfiniteLoop = { true },
            startDrawable = { running = true; starts++ },
            stopDrawable = { running = false },
            invalidateOwner = {},
            ownerHoldsDrawable = { v, d -> d.callback === v },
            clock = { 1_000L },
            visibilityChecker = { _, _ -> false },
            laidOutChecker = { true },
            mainThreadCheck = { true },
            observerFactory = { obs }
        )

        guard.onDrawableDrawn(drawable, owner)
        assertFalse(running)
        root.dispatchDetach()
        assertTrue(running)
        assertEquals(1, starts)
        assertEquals(0, guard.trackedCountFor(root))
    }

    @Test
    fun `matched push and pop drawing owner restores parent and ignores mismatched pop`() {
        val parent = FakeView()
        val child = FakeView(parent)
        val unrelated = FakeView()
        val guard = HostOffscreenRtAnimationGuard(mainThreadCheck = { true })

        guard.pushDrawingOwner(parent)
        guard.pushDrawingOwner(child)
        assertSame(child, guard.currentDrawingOwner())

        guard.popDrawingOwner(unrelated)
        assertSame(child, guard.currentDrawingOwner())

        guard.popDrawingOwner(child)
        assertSame(parent, guard.currentDrawingOwner())

        guard.popDrawingOwner(parent)
        assertNull(guard.currentDrawingOwner())
        assertEquals(0, guard.activeDrawOwnerCount())
    }

    @Test
    fun `off main thread fails open`() {
        val root = FakeView()
        val owner = FakeView(root)
        val drawable = FakeDrawable().apply { callbackTarget = owner }
        var running = true
        val guard = HostOffscreenRtAnimationGuard(
            isRunning = { running },
            isInfiniteLoop = { true },
            stopDrawable = { running = false },
            mainThreadCheck = { false }
        )

        guard.onDrawableDrawn(drawable, owner)
        assertTrue(running)
        assertFalse(guard.shouldSuppressEndCallback(drawable))
        assertFalse(guard.shouldSuppressStartCallback(drawable))
    }
}

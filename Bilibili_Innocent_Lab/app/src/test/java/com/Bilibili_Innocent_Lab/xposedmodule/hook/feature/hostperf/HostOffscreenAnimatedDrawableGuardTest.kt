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
import org.junit.Assert.assertTrue
import org.junit.Test

class HostOffscreenAnimatedDrawableGuardTest {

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
        var cancelCount = 0

        override fun postDelayed(anchor: View, task: Runnable, delayMs: Long) {
            pendingTask = task
            lastDelayMs = delayMs
        }

        override fun cancel(anchor: View, task: Runnable) {
            if (pendingTask === task) {
                pendingTask = null
                cancelCount++
            }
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

        fun dispatchAttach() {
            attached = true
            attachListeners.toList().forEach { it.onViewAttachedToWindow(this) }
        }

        fun dispatchDetach() {
            attached = false
            attachListeners.toList().forEach { it.onViewDetachedFromWindow(this) }
        }
    }

    private class FakeDrawable : Drawable() {
        var invalidateCount = 0
        var unscheduleCount = 0
        var callbackTarget: Callback? = null

        override fun draw(canvas: Canvas) = Unit
        override fun setAlpha(alpha: Int) = Unit
        override fun setColorFilter(colorFilter: ColorFilter?) = Unit
        @Suppress("OVERRIDE_DEPRECATION")
        override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
        override fun getCallback(): Callback? = callbackTarget
        override fun unscheduleSelf(what: Runnable) {
            unscheduleCount++
        }

        override fun invalidateSelf() {
            invalidateCount++
        }
    }

    private class ForwardingDrawable(var next: Drawable.Callback?) : Drawable(), Drawable.Callback {
        override fun draw(canvas: Canvas) = Unit
        override fun setAlpha(alpha: Int) = Unit
        override fun setColorFilter(colorFilter: ColorFilter?) = Unit
        @Suppress("OVERRIDE_DEPRECATION")
        override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
        override fun getCallback(): Callback? = next
        override fun invalidateDrawable(who: Drawable) = Unit
        override fun scheduleDrawable(who: Drawable, what: Runnable, `when`: Long) = Unit
        override fun unscheduleDrawable(who: Drawable, what: Runnable) = Unit
    }

    @Test
    fun `visible drawable ticks pass through untouched`() {
        val root = FakeView()
        val host = FakeView(root)
        val drawable = FakeDrawable().apply { callbackTarget = host }
        val obs = FakeObserverBinding()
        val guard = HostOffscreenAnimatedDrawableGuard(
            visibilityChecker = { _, _ -> true },
            mainThreadCheck = { true },
            observerFactory = { obs }
        )

        assertFalse(guard.shouldSuppressTick(drawable, Runnable {}))
        assertEquals(0, drawable.unscheduleCount)
        assertEquals(0, guard.watcherCount())
    }

    @Test
    fun `offscreen drawable through forwarding chain suppresses and resumes on scroll`() {
        val root = FakeView()
        val host = FakeView(root)
        val wrapper = ForwardingDrawable(host)
        val drawable = FakeDrawable().apply { callbackTarget = wrapper }
        val obs = FakeObserverBinding()
        var visible = false
        val guard = HostOffscreenAnimatedDrawableGuard(
            clock = { 1_000L },
            visibilityChecker = { _, _ -> visible },
            mainThreadCheck = { true },
            observerFactory = { obs }
        )

        assertTrue(guard.shouldSuppressTick(drawable, Runnable {}))
        assertEquals(1, drawable.unscheduleCount)
        assertEquals(1, guard.pausedCountFor(root))
        assertEquals(1, obs.scrollListeners.size)

        visible = true
        obs.dispatchScroll()
        assertEquals(1, drawable.invalidateCount)
        assertEquals(0, guard.pausedCountFor(root))
        assertTrue(obs.scrollListeners.isEmpty())
    }

    @Test
    fun `throttled predraw schedules trailing wake so idle visibility change still resumes`() {
        val root = FakeView()
        val host = FakeView(root)
        val drawable = FakeDrawable().apply { callbackTarget = host }
        val obs = FakeObserverBinding()
        val scheduler = FakeTrailingScheduler()
        var now = 1_000L
        var visible = false
        val guard = HostOffscreenAnimatedDrawableGuard(
            clock = { now },
            visibilityChecker = { _, _ -> visible },
            mainThreadCheck = { true },
            observerFactory = { obs },
            trailingScheduler = scheduler
        )

        assertTrue(guard.shouldSuppressTick(drawable, Runnable {}))
        // 仅过 20ms (< 50ms)：不能吞掉唤醒，须按剩余 30ms 排入尾随检查。
        now = 1_020L
        visible = true
        obs.dispatchPreDraw()
        assertEquals(0, drawable.invalidateCount)
        assertEquals(30L, scheduler.lastDelayMs)

        now = 1_050L
        scheduler.fire()
        assertEquals(1, drawable.invalidateCount)
        assertEquals(0, guard.pausedCountFor(root))
    }

    @Test
    fun `unattached host registers pending attach listener and resumes on attach`() {
        val host = FakeView(null).apply { attached = false }
        val drawable = FakeDrawable().apply { callbackTarget = host }
        val guard = HostOffscreenAnimatedDrawableGuard(
            visibilityChecker = { _, _ -> false },
            mainThreadCheck = { true },
            observerFactory = { null }
        )

        assertTrue(guard.shouldSuppressTick(drawable, Runnable {}))
        assertEquals(1, guard.pendingAttachCount())

        host.dispatchAttach()
        assertEquals(0, guard.pendingAttachCount())
        assertEquals(1, drawable.invalidateCount)
    }

    @Test
    fun `root detach restores still-bound paused drawables before clearing state`() {
        val root = FakeView()
        val host = FakeView(root)
        val drawable = FakeDrawable().apply { callbackTarget = host }
        val obs = FakeObserverBinding()
        val guard = HostOffscreenAnimatedDrawableGuard(
            clock = { 1_000L },
            visibilityChecker = { _, _ -> false },
            mainThreadCheck = { true },
            observerFactory = { obs }
        )

        assertTrue(guard.shouldSuppressTick(drawable, Runnable {}))
        root.dispatchDetach()
        assertEquals(1, drawable.invalidateCount)
        assertEquals(0, guard.pausedCountFor(root))
        assertEquals(0, guard.watcherCount())
        assertTrue(obs.preDrawListeners.isEmpty())
    }

    @Test
    fun `recycled view mismatch does not wake old detached drawable`() {
        val root = FakeView()
        val host = FakeView(root)
        val drawable = FakeDrawable().apply { callbackTarget = host }
        val obs = FakeObserverBinding()
        var visible = false
        val guard = HostOffscreenAnimatedDrawableGuard(
            clock = { 1_000L },
            visibilityChecker = { _, _ -> visible },
            mainThreadCheck = { true },
            observerFactory = { obs }
        )

        assertTrue(guard.shouldSuppressTick(drawable, Runnable {}))
        drawable.callbackTarget = FakeView(root)
        visible = true
        obs.dispatchScroll()
        assertEquals(0, drawable.invalidateCount)
        assertEquals(0, guard.pausedCountFor(root))
    }

    @Test
    fun `off main thread fails open without touching maps`() {
        val root = FakeView()
        val host = FakeView(root)
        val drawable = FakeDrawable().apply { callbackTarget = host }
        val guard = HostOffscreenAnimatedDrawableGuard(
            visibilityChecker = { _, _ -> false },
            mainThreadCheck = { false },
            observerFactory = { FakeObserverBinding() }
        )

        assertFalse(guard.shouldSuppressTick(drawable, Runnable {}))
        assertEquals(0, drawable.unscheduleCount)
    }
}

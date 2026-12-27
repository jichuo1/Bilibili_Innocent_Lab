// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.Bilibili_Innocent_Lab.xposedmodule.hook.hostui.common

import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.PixelFormat
import android.graphics.drawable.Drawable
import android.view.View
import android.view.ViewTreeObserver
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class HostOffscreenAnimatedDrawableGuardTest {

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

    private class FakeView(private val root: View?) : View(null) {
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
    }

    private open class FakeDrawable : Drawable() {
        var customCallback: Callback? = null
        var invalidatedCount = 0
        var unscheduledCount = 0

        override fun getCallback(): Callback? = customCallback
        override fun invalidateSelf() {
            invalidatedCount++
        }

        override fun unscheduleSelf(what: Runnable) {
            unscheduledCount++
        }

        override fun draw(canvas: Canvas) = Unit
        override fun setAlpha(alpha: Int) = Unit
        override fun setColorFilter(colorFilter: ColorFilter?) = Unit
        @Suppress("OVERRIDE_DEPRECATION")
        override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
    }

    private class WrapperDrawable(outerCallback: Callback) : FakeDrawable(), Drawable.Callback {
        init {
            customCallback = outerCallback
        }

        override fun invalidateDrawable(who: Drawable) = Unit
        override fun scheduleDrawable(who: Drawable, what: Runnable, `when`: Long) = Unit
        override fun unscheduleDrawable(who: Drawable, what: Runnable) = Unit
    }

    @Test
    fun `visible drawable ticks pass through untouched`() {
        val obs = FakeObserverBinding()
        val root = FakeView(null)
        val host = FakeView(root)
        val drawable = FakeDrawable().apply { customCallback = host }
        val guard = HostOffscreenAnimatedDrawableGuard(
            clock = { 1000L },
            visibilityChecker = { _, _ -> true },
            mainThreadCheck = { true },
            observerFactory = { obs }
        )

        assertFalse(guard.shouldSuppressTick(drawable, Runnable {}))
        assertEquals(0, drawable.unscheduledCount)
        assertEquals(0, guard.pausedCountFor(root))
        assertTrue(obs.scrollListeners.isEmpty())
        assertTrue(obs.preDrawListeners.isEmpty())
    }

    @Test
    fun `offscreen drawable through forwarding chain suppresses and resumes on scroll`() {
        val obs = FakeObserverBinding()
        val root = FakeView(null)
        val host = FakeView(root)
        val rootDrawable = WrapperDrawable(host)
        val fadeDrawable = WrapperDrawable(rootDrawable)
        val scaleDrawable = WrapperDrawable(fadeDrawable)
        val animated = FakeDrawable().apply { customCallback = scaleDrawable }

        assertSame(host, HostOffscreenAnimatedDrawableGuard.resolveHostView(animated))

        var visible = false
        var now = 1000L
        val guard = HostOffscreenAnimatedDrawableGuard(
            clock = { now },
            visibilityChecker = { _, _ -> visible },
            mainThreadCheck = { true },
            observerFactory = { obs }
        )

        assertTrue(guard.shouldSuppressTick(animated, Runnable {}))
        assertEquals(1, animated.unscheduledCount)
        assertEquals(0, animated.invalidatedCount)
        assertEquals(1, guard.pausedCountFor(root))
        assertEquals(1, obs.scrollListeners.size)
        assertEquals(1, obs.layoutListeners.size)
        assertEquals(1, obs.preDrawListeners.size)

        // Still offscreen during scroll: stays paused.
        obs.scrollListeners.single().onScrollChanged()
        assertEquals(0, animated.invalidatedCount)
        assertEquals(1, guard.pausedCountFor(root))

        // Scrolls back into view: wakes immediately and removes all listeners.
        visible = true
        obs.scrollListeners.single().onScrollChanged()
        assertEquals(1, animated.invalidatedCount)
        assertEquals(0, guard.pausedCountFor(root))
        assertTrue(obs.scrollListeners.isEmpty())
        assertTrue(obs.layoutListeners.isEmpty())
        assertTrue(obs.preDrawListeners.isEmpty())
    }

    @Test
    fun `predraw wake check throttles then wakes drawable on visibility change`() {
        val obs = FakeObserverBinding()
        val root = FakeView(null)
        val host = FakeView(root)
        val animated = FakeDrawable().apply { customCallback = host }
        var visible = false
        var now = 5000L
        val guard = HostOffscreenAnimatedDrawableGuard(
            clock = { now },
            visibilityChecker = { _, _ -> visible },
            mainThreadCheck = { true },
            observerFactory = { obs }
        )

        assertTrue(guard.shouldSuppressTick(animated, Runnable {}))
        val preDraw = obs.preDrawListeners.single()

        // Within 50ms throttle window -> skipped.
        visible = true
        now = 5020L
        assertTrue(preDraw.onPreDraw())
        assertEquals(0, animated.invalidatedCount)

        // At >= 50ms -> wakes immediately and unregisters listeners.
        now = 5060L
        assertTrue(preDraw.onPreDraw())
        assertEquals(1, animated.invalidatedCount)
        assertEquals(0, guard.pausedCountFor(root))
        assertTrue(obs.preDrawListeners.isEmpty())
    }

    @Test
    fun `root detach cleans up paused drawables and listeners`() {
        val obs = FakeObserverBinding()
        val root = FakeView(null)
        val host = FakeView(root)
        val animated = FakeDrawable().apply { customCallback = host }
        val guard = HostOffscreenAnimatedDrawableGuard(
            clock = { 1000L },
            visibilityChecker = { _, _ -> false },
            mainThreadCheck = { true },
            observerFactory = { obs }
        )

        assertTrue(guard.shouldSuppressTick(animated, Runnable {}))
        assertEquals(1, guard.watcherCount())
        assertEquals(1, root.attachListeners.size)

        root.attachListeners.single().onViewDetachedFromWindow(root)
        assertEquals(0, guard.watcherCount())
        assertTrue(obs.scrollListeners.isEmpty())
        assertTrue(root.attachListeners.isEmpty())
    }
}

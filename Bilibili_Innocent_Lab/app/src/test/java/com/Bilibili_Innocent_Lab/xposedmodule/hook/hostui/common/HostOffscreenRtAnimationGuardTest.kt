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
import org.junit.Assert.assertTrue
import org.junit.Test

class HostOffscreenRtAnimationGuardTest {

    private class FakeObserverBinding : HostOffscreenAnimatedDrawableGuard.TreeObserverBinding {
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

        override fun matches(other: HostOffscreenAnimatedDrawableGuard.TreeObserverBinding?): Boolean = other === this

        fun dispatchScroll() {
            scrollListeners.toList().forEach { it.onScrollChanged() }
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
    }

    private class FakeDrawable : Drawable() {
        override fun draw(canvas: Canvas) = Unit
        override fun setAlpha(alpha: Int) = Unit
        override fun setColorFilter(colorFilter: ColorFilter?) = Unit
        @Suppress("OVERRIDE_DEPRECATION")
        override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
    }

    @Test
    fun `pauses offscreen running drawable on draw and resumes with invalidate when visible`() {
        val root = FakeView()
        val owner = FakeView(root)
        val drawable = FakeDrawable()
        val binding = FakeObserverBinding()
        var now = 1000L
        var running = true
        var visible = false
        var starts = 0
        var stops = 0
        var invalidates = 0
        var firstPaused = 0

        val guard = HostOffscreenRtAnimationGuard(
            isRunning = { running },
            startDrawable = { running = true; starts++ },
            stopDrawable = { running = false; stops++ },
            invalidateOwner = { invalidates++ },
            clock = { now },
            visibilityChecker = { _, _ -> visible },
            laidOutChecker = { true },
            mainThreadCheck = { true },
            observerFactory = { binding },
            onFirstPaused = { _, _ -> firstPaused++ }
        )

        guard.onDrawableDrawn(drawable, owner)
        assertEquals(1, stops)
        assertEquals(0, starts)
        assertEquals(1, firstPaused)
        assertFalse(running)
        assertTrue(guard.isPausedByGuard(drawable))
        assertTrue(guard.shouldSuppressEndCallback(drawable))

        // Scroll back into visibility -> seamless resume + owner invalidate + start callback suppression.
        visible = true
        now += 100L
        binding.dispatchScroll()
        assertEquals(1, starts)
        assertEquals(1, invalidates)
        assertTrue(running)
        assertFalse(guard.isPausedByGuard(drawable))
        assertFalse(guard.shouldSuppressEndCallback(drawable))
        assertTrue(guard.shouldSuppressStartCallback(drawable))

        // After callback suppress window expires, normal callbacks pass through.
        now += 500L
        assertFalse(guard.shouldSuppressStartCallback(drawable))
    }

    @Test
    fun `visible drawable pauses later when scrolled offscreen and stays stopped if host stops it`() {
        val root = FakeView()
        val owner = FakeView(root)
        val drawable = FakeDrawable()
        val binding = FakeObserverBinding()
        var running = true
        var visible = true
        var starts = 0
        var stops = 0

        val guard = HostOffscreenRtAnimationGuard(
            isRunning = { running },
            startDrawable = { running = true; starts++ },
            stopDrawable = { running = false; stops++ },
            invalidateOwner = {},
            clock = { 1000L },
            visibilityChecker = { _, _ -> visible },
            laidOutChecker = { true },
            mainThreadCheck = { true },
            observerFactory = { binding }
        )

        guard.onDrawableDrawn(drawable, owner)
        assertEquals(0, stops)
        assertTrue(running)

        // User switches away -> offscreen -> paused automatically.
        visible = false
        binding.dispatchScroll()
        assertEquals(1, stops)
        assertFalse(running)
        assertTrue(guard.isPausedByGuard(drawable))

        // Host explicitly stops the drawable (e.g., Compose onForgotten) -> untracked, never resurrected.
        guard.onExternalStop(drawable)
        assertEquals(0, guard.trackedCountFor(root))
        assertTrue(binding.scrollListeners.isEmpty())

        visible = true
        binding.dispatchScroll()
        assertEquals(0, starts)
    }

    @Test
    fun `nested drawing owner stack restores parent owner cleanly`() {
        val outer = FakeView()
        val inner = FakeView()
        val guard = HostOffscreenRtAnimationGuard(mainThreadCheck = { true })

        assertEquals(null, guard.currentDrawingOwner())
        guard.pushDrawingOwner(outer)
        assertEquals(outer, guard.currentDrawingOwner())
        guard.pushDrawingOwner(inner)
        assertEquals(inner, guard.currentDrawingOwner())
        guard.popDrawingOwner()
        assertEquals(outer, guard.currentDrawingOwner())
        guard.popDrawingOwner()
        assertEquals(null, guard.currentDrawingOwner())
    }
}

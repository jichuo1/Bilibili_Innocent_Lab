// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.Bilibili_Innocent_Lab.xposedmodule.hook.hostui.common

import android.view.View
import android.view.ViewTreeObserver
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HostOffscreenComposeGuardTest {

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

    @Test
    fun `pauses recomposer when all attached compose views are laid out and offscreen`() {
        val obs = FakeObserverBinding()
        val root = FakeView(null)
        val cv = FakeView(root)
        val recomposer = Any()
        var pauses = 0
        var resumes = 0
        var laidOut = false
        var visible = false

        val guard = HostOffscreenComposeGuard(
            pauseFrameClock = { pauses++ },
            resumeFrameClock = { resumes++ },
            clock = { 1000L },
            visibilityChecker = { _, _ -> visible },
            laidOutChecker = { laidOut },
            mainThreadCheck = { true },
            observerFactory = { obs }
        )

        guard.onRecomposerCreated(root, recomposer)
        guard.onComposeViewAttached(cv)
        // Not laid out yet -> must not pause before initial composition.
        assertEquals(0, pauses)
        assertFalse(guard.isPausedByGuard(root))

        // Layout completes while offscreen -> pauses recomposer frame clock.
        laidOut = true
        obs.layoutListeners.single().onGlobalLayout()
        assertEquals(1, pauses)
        assertTrue(guard.isPausedByGuard(root))

        // User scrolls ComposeView into view -> resumes immediately!
        visible = true
        obs.scrollListeners.single().onScrollChanged()
        assertEquals(1, resumes)
        assertFalse(guard.isPausedByGuard(root))

        // Scroll back offscreen -> pauses again!
        visible = false
        obs.scrollListeners.single().onScrollChanged()
        assertEquals(2, pauses)
        assertTrue(guard.isPausedByGuard(root))

        // External ON_STOP pauses lifecycle -> visibility change MUST NOT override external pause!
        guard.onExternalPause(recomposer)
        visible = true
        obs.scrollListeners.single().onScrollChanged()
        assertEquals(1, resumes)
        assertFalse(guard.isPausedByGuard(root))

        // External ON_START resumes lifecycle while offscreen -> re-pauses via guard.
        visible = false
        guard.onExternalResume(recomposer)
        assertEquals(3, pauses)
        assertTrue(guard.isPausedByGuard(root))

        // ComposeView detaches -> resumes recomposer and tears down listeners.
        cv.attached = false
        cv.attachListeners.single().onViewDetachedFromWindow(cv)
        assertEquals(2, resumes)
        assertFalse(guard.isPausedByGuard(root))
        assertEquals(0, guard.trackedComposeViewCount(root))
        assertTrue(obs.scrollListeners.isEmpty())
    }
}

// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.hostperf

import android.view.View
import android.view.ViewTreeObserver
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HostPerfWindowWakeRegistryTest {

    private class FakeObserverBinding : HostPerfWindowWakeRegistry.TreeObserverBinding {
        override var isAlive: Boolean = true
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
    }

    private class FakeRootView : View(null) {
        var attached: Boolean = true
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

    private class FakeTrailingScheduler : HostPerfWindowWakeRegistry.TrailingScheduler {
        var pendingTask: Runnable? = null
        var lastDelayMs: Long = -1L
        var postCount: Int = 0
        var cancelCount: Int = 0

        override fun postDelayed(anchor: View, task: Runnable, delayMs: Long) {
            pendingTask = task
            lastDelayMs = delayMs
            postCount++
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

    private class FakeClient(
        var pending: Boolean = true,
        var clearPendingOnWake: Boolean = false
    ) : HostPerfWindowWakeRegistry.WindowWakeClient {
        var wakeEvents: Int = 0
        var detachedRoots = mutableListOf<View>()

        override fun hasPendingTargets(): Boolean = pending

        override fun onWakeEvent() {
            wakeEvents++
            if (clearPendingOnWake) {
                pending = false
            }
        }

        override fun onRootDetached(rootView: View) {
            detachedRoots.add(rootView)
        }
    }

    @Test
    fun `throttled preDraw coalesces single trailing wake and unsubscribes once idle`() {
        var now = 1_000L
        val root = FakeRootView()
        val observer = FakeObserverBinding()
        val scheduler = FakeTrailingScheduler()
        val client = FakeClient(pending = true)
        val registry = HostPerfWindowWakeRegistry(
            tagPrefix = "test.wake",
            preDrawIntervalMs = 50L,
            clock = { now },
            mainThreadCheck = { true },
            observerFactory = { observer },
            trailingScheduler = scheduler
        )

        registry.ensureRegistered(root, client)
        assertTrue(registry.isObserving(root))

        now = 1_020L
        assertTrue(observer.preDrawListeners.first().onPreDraw())
        assertEquals(0, client.wakeEvents)
        assertEquals(1, scheduler.postCount)
        assertEquals(30L, scheduler.lastDelayMs)

        // Second preDraw inside throttle window does not schedule a duplicate trailing callback.
        now = 1_035L
        assertTrue(observer.preDrawListeners.first().onPreDraw())
        assertEquals(1, scheduler.postCount)

        now = 1_050L
        client.clearPendingOnWake = true
        scheduler.fire()
        assertEquals(1, client.wakeEvents)
        assertFalse(registry.isObserving(root))
        assertTrue(observer.preDrawListeners.isEmpty())
    }

    @Test
    fun `scroll cancels pending trailing wake and wakes immediately`() {
        var now = 2_000L
        val root = FakeRootView()
        val observer = FakeObserverBinding()
        val scheduler = FakeTrailingScheduler()
        val client = FakeClient(pending = true)
        val registry = HostPerfWindowWakeRegistry(
            tagPrefix = "test.wake",
            preDrawIntervalMs = 50L,
            clock = { now },
            mainThreadCheck = { true },
            observerFactory = { observer },
            trailingScheduler = scheduler
        )

        registry.ensureRegistered(root, client)
        now = 2_015L
        observer.preDrawListeners.first().onPreDraw()
        assertEquals(1, scheduler.postCount)

        now = 2_025L
        observer.scrollListeners.first().onScrollChanged()
        assertEquals(1, scheduler.cancelCount)
        assertEquals(1, client.wakeEvents)
        assertTrue(registry.isObserving(root))
    }

    @Test
    fun `root detach cancels trailing wake, removes observer, and invokes onRootDetached`() {
        var now = 3_000L
        val root = FakeRootView()
        val observer = FakeObserverBinding()
        val scheduler = FakeTrailingScheduler()
        val client = FakeClient(pending = true)
        val registry = HostPerfWindowWakeRegistry(
            tagPrefix = "test.wake",
            preDrawIntervalMs = 50L,
            clock = { now },
            mainThreadCheck = { true },
            observerFactory = { observer },
            trailingScheduler = scheduler
        )

        registry.ensureRegistered(root, client)
        now = 3_010L
        observer.preDrawListeners.first().onPreDraw()
        assertEquals(1, scheduler.postCount)

        root.detach()
        assertEquals(1, scheduler.cancelCount)
        assertEquals(0, registry.activeRootCount())
        assertTrue(observer.scrollListeners.isEmpty())
        assertTrue(observer.layoutListeners.isEmpty())
        assertTrue(observer.preDrawListeners.isEmpty())
        assertEquals(listOf<View>(root), client.detachedRoots)
    }

    @Test
    fun `stopIfIdle detaches observer when no targets remain`() {
        val root = FakeRootView()
        val observer = FakeObserverBinding()
        val client = FakeClient(pending = true)
        val registry = HostPerfWindowWakeRegistry(
            tagPrefix = "test.wake",
            preDrawIntervalMs = 50L,
            clock = { 4_000L },
            mainThreadCheck = { true },
            observerFactory = { observer }
        )

        registry.ensureRegistered(root, client)
        assertTrue(registry.isObserving(root))

        client.pending = false
        registry.stopIfIdle(root)
        assertFalse(registry.isObserving(root))
        assertTrue(observer.preDrawListeners.isEmpty())
    }
}

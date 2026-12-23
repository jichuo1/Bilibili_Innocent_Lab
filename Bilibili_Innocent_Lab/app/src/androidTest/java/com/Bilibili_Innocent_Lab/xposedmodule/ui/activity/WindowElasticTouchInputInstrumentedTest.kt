// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.ui.activity

import android.animation.ValueAnimator
import android.app.Dialog
import android.os.SystemClock
import android.view.Gravity
import android.view.InputDevice
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.widget.Button
import android.widget.FrameLayout
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lumen.coacervation.engine.interaction.ElasticInteractionController
import com.lumen.coacervation.engine.interaction.ElasticMotionPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.roundToInt

@RunWith(AndroidJUnit4::class)
class WindowElasticTouchInputInstrumentedTest {
    @Test fun heldFingerCrossingSlopAtReleaseCancelsTheNativeClick() {
        assumeTrue("Lumen requires platform animations", ValueAnimator.areAnimatorsEnabled())
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            lateinit var fixture: DialogFixture
            scenario.onActivity { fixture = DialogFixture(it) }
            try {
                assertTrue(fixture.focused.await(5, TimeUnit.SECONDS))
                InstrumentationRegistry.getInstrumentation().waitForIdleSync()
                scenario.onActivity {
                    val down = SystemClock.uptimeMillis() - ElasticMotionPolicy.HOLD_MILLIS - 48L
                    val held = down + ElasticMotionPolicy.HOLD_MILLIS
                    fixture.begin(down)
                    fixture.send(MotionEvent.ACTION_MOVE, Sample(held, .5f, 0f))
                    fixture.send(MotionEvent.ACTION_UP, Sample(held + 16, 2f, 0f))
                    assertEquals(listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE, MotionEvent.ACTION_CANCEL),
                        fixture.nativeActions)
                }
                InstrumentationRegistry.getInstrumentation().waitForIdleSync()
                scenario.onActivity {
                    assertEquals(0, fixture.clicks)
                    val down = SystemClock.uptimeMillis() - ElasticMotionPolicy.HOLD_MILLIS - 24L
                    fixture.begin(down)
                    fixture.send(MotionEvent.ACTION_UP, Sample(down + ElasticMotionPolicy.HOLD_MILLIS + 16, 0f, 0f))
                    assertEquals(listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP), fixture.nativeActions)
                }
                InstrumentationRegistry.getInstrumentation().waitForIdleSync()
                scenario.onActivity { assertEquals(1, fixture.clicks) }
            } finally {
                scenario.onActivity { fixture.close() }
            }
        }
    }

    @Test fun diagonalJitterPreservesTapAndBatchedHoldCapturesDrag() {
        assumeTrue("Lumen requires platform animations", ValueAnimator.areAnimatorsEnabled())
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            lateinit var fixture: DialogFixture
            scenario.onActivity { fixture = DialogFixture(it) }
            try {
                assertTrue("Dialog never acquired window focus", fixture.focused.await(5, TimeUnit.SECONDS))
                InstrumentationRegistry.getInstrumentation().waitForIdleSync()
                scenario.onActivity {
                    val down = SystemClock.uptimeMillis() - ElasticMotionPolicy.HOLD_MILLIS - 48L
                    fixture.begin(down)
                    fixture.send(MotionEvent.ACTION_MOVE, Sample(down + 16, .8f, .8f))
                    fixture.send(MotionEvent.ACTION_UP, Sample(down + 32, .8f, .8f))
                    assertEquals(listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE, MotionEvent.ACTION_UP),
                        fixture.nativeActions)
                }
                InstrumentationRegistry.getInstrumentation().waitForIdleSync()
                scenario.onActivity {
                    assertEquals(1, fixture.clicks)
                    val down = SystemClock.uptimeMillis() - ElasticMotionPolicy.HOLD_MILLIS - 48L
                    val held = down + ElasticMotionPolicy.HOLD_MILLIS
                    fixture.begin(down)
                    assertTrue("The native button did not receive the down event", fixture.button.isPressed)
                    fixture.send(MotionEvent.ACTION_MOVE,
                        Sample(down + 16, .8f, .8f), Sample(held + 8, 2f, 0f), Sample(held + 24, 3f, 0f))
                    assertTrue("The held drag did not move the target", fixture.button.translationX > 0f)
                    fixture.send(MotionEvent.ACTION_UP, Sample(held + 40, 3f, 0f))
                    assertEquals(listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_CANCEL), fixture.nativeActions)
                    assertEquals(1, fixture.clicks)
                }
            } finally {
                scenario.onActivity { fixture.close() }
            }
        }
    }

    private data class Sample(val time: Long, val xInSlops: Float, val yInSlops: Float)

    private class DialogFixture(activity: MainActivity) {
        val focused = CountDownLatch(1)
        val nativeActions = mutableListOf<Int>()
        var clicks = 0
            private set
        private var submittedMove: MotionEvent? = null
        private val dialog = object : Dialog(activity) {
            override fun dispatchTouchEvent(event: MotionEvent): Boolean {
                nativeActions += event.actionMasked
                if (event.actionMasked == MotionEvent.ACTION_MOVE) assertSame(submittedMove, event)
                return super.dispatchTouchEvent(event)
            }
        }
        val button = Button(dialog.context).apply { setOnClickListener { clicks++ } }
        private val window = requireNotNull(dialog.window)
        private val release: () -> Unit
        private var downTime = 0L
        private val origin = IntArray(2)
        private val windowOrigin = IntArray(2)

        init {
            fun dp(value: Int) = (value * dialog.context.resources.displayMetrics.density).roundToInt()
            val frame = FrameLayout(dialog.context).apply {
                tag = ElasticInteractionController.CONTAINER_TAG
                addView(button, FrameLayout.LayoutParams(dp(100), dp(56), Gravity.CENTER))
            }
            dialog.setContentView(frame)
            release = activity.installDialogElasticInteraction(dialog)
            dialog.setOnDismissListener { release() }
            dialog.show()
            window.setLayout(dp(280), dp(200))
            val decor = window.decorView
            decor.viewTreeObserver.addOnWindowFocusChangeListener { hasFocus -> if (hasFocus) focused.countDown() }
            if (decor.hasWindowFocus()) focused.countDown()
        }

        fun begin(time: Long) {
            assertTrue(button.isAttachedToWindow && button.width > 0 && button.height > 0)
            nativeActions.clear()
            downTime = time
            button.getLocationOnScreen(origin)
            origin[0] += button.width / 2
            origin[1] += button.height / 2
            window.decorView.getLocationOnScreen(windowOrigin)
            send(MotionEvent.ACTION_DOWN, Sample(time, 0f, 0f))
        }

        fun send(action: Int, first: Sample, vararg remaining: Sample) {
            val slop = ViewConfiguration.get(button.context).scaledTouchSlop
            val properties = arrayOf(MotionEvent.PointerProperties().apply {
                id = 0
                toolType = MotionEvent.TOOL_TYPE_FINGER
            })
            val coords = arrayOf(MotionEvent.PointerCoords().apply { pressure = 1f; size = 1f })
            fun place(sample: Sample) {
                coords[0].x = origin[0] + slop * sample.xInSlops
                coords[0].y = origin[1] + slop * sample.yInSlops
            }
            place(first)
            val event = MotionEvent.obtain(downTime, first.time, action, 1, properties, coords, 0, 0,
                1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0)
            try {
                for (sample in remaining) {
                    place(sample)
                    event.addBatch(sample.time, coords, 0)
                }
                event.offsetLocation(-windowOrigin[0].toFloat(), -windowOrigin[1].toFloat())
                submittedMove = if (action == MotionEvent.ACTION_MOVE) event else null
                assertTrue(requireNotNull(window.callback).dispatchTouchEvent(event))
            } finally {
                submittedMove = null
                event.recycle()
            }
        }

        fun close() {
            dialog.dismiss()
        }
    }
}

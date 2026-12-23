// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature

import android.app.Dialog
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.WindowManager.LayoutParams
import android.widget.PopupWindow
import android.widget.TextView
import androidx.annotation.RequiresApi
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import com.Bilibili_Innocent_Lab.xposedmodule.ui.activity.MainActivity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.function.Consumer

@SdkSuppress(minSdkVersion = 31)
@RequiresApi(31)
@RunWith(AndroidJUnit4::class)
class HostWindowBlurInstrumentedTest {
    @Test fun restoresOnlyItsOwnWindowAttributes() {
        val state = HostWindowBlurRequest(21)
        val initial = LayoutParams().apply {
            flags = LayoutParams.FLAG_DIM_BEHIND
            dimAmount = 0.32f
            blurBehindRadius = 3
        }
        val applied = requireNotNull(state.update(initial, true))
        assertTrue(state.matchesRequest(applied))
        assertNull(state.update(applied, true))
        applied.flags = applied.flags or LayoutParams.FLAG_SECURE
        val restored = requireNotNull(state.update(applied, false))
        assertEquals(initial.flags or LayoutParams.FLAG_SECURE, restored.flags)
        assertEquals(3, restored.blurBehindRadius)
        assertEquals(initial.dimAmount, restored.dimAmount, 0f)
        assertNull(state.update(restored, false))

        val hostBlur = LayoutParams().apply { copyFrom(applied); blurBehindRadius = 29 }
        assertNull(state.update(hostBlur, true))
        requireNotNull(state.update(initial, true))
        assertNull(state.update(hostBlur, false))
        assertNull(state.update(initial, true))
    }

    @Test fun dialogFollowsDeviceCapabilityAndCanBeReusedAfterDismiss() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            lateinit var dialog: Dialog
            lateinit var windows: HostWindowBlur
            val hits = mutableListOf<FeatureRuntimeStage>()
            scenario.onActivity { activity ->
                windows = HostWindowBlur(activity.packageName) { hits.add(it) }
                dialog = Dialog(activity).apply {
                    setContentView(TextView(activity).apply { text = "Dialog" })
                    val window = requireNotNull(this.window)
                    window.clearFlags(LayoutParams.FLAG_BLUR_BEHIND or LayoutParams.FLAG_SECURE)
                    show()
                    windows.window(window)
                    windows.window(window)
                }
            }
            instrumentation.waitForIdleSync()
            scenario.onActivity { activity ->
                val window = requireNotNull(dialog.window)
                val supported = activity.windowManager.isCrossWindowBlurEnabled
                instrumentation.sendStatus(0, Bundle().apply { putString("hostWindowBlur", "systemEnabled=$supported") })
                assertEquals(1, hits.count { it == FeatureRuntimeStage.OBSERVED })
                assertEquals(supported, FeatureRuntimeStage.APPLIED in hits)
                assertEquals(supported, window.attributes.flags and LayoutParams.FLAG_BLUR_BEHIND != 0)
                dialog.dismiss()
                assertEquals(0, window.attributes.flags and LayoutParams.FLAG_BLUR_BEHIND)
                window.addFlags(LayoutParams.FLAG_SECURE)
                dialog.show()
                windows.window(window)
            }
            instrumentation.waitForIdleSync()
            scenario.onActivity {
                val window = requireNotNull(dialog.window)
                assertEquals(0, window.attributes.flags and LayoutParams.FLAG_BLUR_BEHIND)
                assertFalse(window.attributes.flags and LayoutParams.FLAG_SECURE == 0)
                assertEquals(1, hits.count { it == FeatureRuntimeStage.OBSERVED })
                dialog.dismiss()
            }
        }
    }

    @Test fun dismissDuringInitialBlurDeliveryReleasesRegistrationAndAllowsReuse() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            lateinit var dialog: Dialog
            lateinit var windows: HostWindowBlur
            val callbacks = mutableListOf<Consumer<Boolean>>()
            var removed = 0
            scenario.onActivity { activity ->
                dialog = Dialog(activity).apply {
                    setContentView(TextView(activity))
                    requireNotNull(window).clearFlags(LayoutParams.FLAG_BLUR_BEHIND or LayoutParams.FLAG_SECURE)
                    show()
                }
                windows = HostWindowBlur(activity.packageName, { _, _, callback ->
                    callbacks.add(callback)
                    callback.accept(true)
                    if (callbacks.size == 1) dialog.dismiss()
                    val unregister: () -> Unit = { removed++ }
                    unregister
                }) { }
            }
            instrumentation.waitForIdleSync()
            scenario.onActivity {
                val window = requireNotNull(dialog.window)
                windows.window(window)
                assertEquals(1, removed)
                assertEquals(0, window.attributes.flags and LayoutParams.FLAG_BLUR_BEHIND)
                dialog.show()
                windows.window(window)
            }
            instrumentation.waitForIdleSync()
            scenario.onActivity {
                val window = requireNotNull(dialog.window)
                callbacks.first().accept(false)
                assertEquals(2, callbacks.size)
                assertTrue(window.attributes.flags and LayoutParams.FLAG_BLUR_BEHIND != 0)
                dialog.dismiss()
                assertEquals(2, removed)
            }
        }
    }

    @Test fun popupTracksChangesAndIgnoresQueuedSignalsFromPreviousShow() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            lateinit var popup: PopupWindow
            lateinit var windows: HostWindowBlur
            lateinit var anchor: View
            val callbacks = mutableListOf<Consumer<Boolean>>()
            var removed = 0
            val stages = mutableListOf<FeatureRuntimeStage>()
            fun params() = requireNotNull(popup.contentView).rootView.layoutParams as LayoutParams
            scenario.onActivity { activity ->
                anchor = activity.window.decorView
                windows = HostWindowBlur(activity.packageName, { _, _, callback ->
                    callbacks.add(callback)
                    val unregister: () -> Unit = { removed++ }
                    unregister
                }) { stages.add(it) }
                popup = PopupWindow(TextView(activity), 80, 80, true).apply {
                    animationStyle = 0
                    showAsDropDown(anchor)
                }
                windows.popup(popup, anchor)
                windows.popup(popup, anchor)
            }
            instrumentation.waitForIdleSync()
            scenario.onActivity {
                val listener = callbacks.single()
                val original = params()
                listener.accept(true)
                assertTrue(params().blurBehindRadius > 0)
                assertTrue(params().flags and LayoutParams.FLAG_BLUR_BEHIND != 0)
                assertEquals(1, stages.count { it == FeatureRuntimeStage.APPLIED })
                listener.accept(false)
                assertEquals(original.flags, params().flags)
                assertEquals(original.blurBehindRadius, params().blurBehindRadius)
                popup.dismiss()
                assertEquals(1, removed)
                popup.showAtLocation(anchor, Gravity.CENTER, 0, 0)
                windows.popup(popup, anchor)
            }
            instrumentation.waitForIdleSync()
            scenario.onActivity {
                assertEquals(2, callbacks.size)
                callbacks.first().accept(true)
                assertEquals(0, params().flags and LayoutParams.FLAG_BLUR_BEHIND)
                callbacks.last().accept(true)
                assertEquals(2, stages.count { it == FeatureRuntimeStage.APPLIED })
                popup.dismiss()
                assertEquals(2, removed)
            }
        }
    }
}

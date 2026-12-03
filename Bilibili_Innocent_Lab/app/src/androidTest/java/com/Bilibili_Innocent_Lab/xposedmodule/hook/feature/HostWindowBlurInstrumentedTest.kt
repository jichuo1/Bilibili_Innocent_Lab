package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature

import android.app.Dialog
import android.os.Bundle
import android.view.WindowManager.LayoutParams
import android.widget.TextView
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

@SdkSuppress(minSdkVersion = 31)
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
                windows = HostWindowBlur(activity.packageName, hits::add)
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
}

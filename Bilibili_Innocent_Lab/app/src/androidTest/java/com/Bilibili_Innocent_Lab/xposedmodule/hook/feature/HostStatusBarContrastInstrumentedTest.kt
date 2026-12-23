// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature

import androidx.core.view.WindowCompat
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.Bilibili_Innocent_Lab.xposedmodule.hook.hostui.common.HostStatusBarContrast
import com.Bilibili_Innocent_Lab.xposedmodule.ui.activity.MainActivity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class HostStatusBarContrastInstrumentedTest {
    @Test fun contrastRestoresOnlyItsOwnForegroundAndAdoptsHostChanges() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                activity.activeConfirmDialog?.dismiss()
                val decor = activity.window.decorView
                val controller = WindowCompat.getInsetsController(activity.window, decor)
                val initial = controller.isAppearanceLightStatusBars
                val contrast = HostStatusBarContrast()
                try {
                    contrast.apply(decor, darkContent = false)
                    assertTrue(controller.isAppearanceLightStatusBars)
                    contrast.restore(decor)
                    assertEquals(initial, controller.isAppearanceLightStatusBars)

                    controller.isAppearanceLightStatusBars = true
                    contrast.apply(decor, darkContent = false)
                    assertTrue(controller.isAppearanceLightStatusBars)
                    contrast.restore(decor)
                    assertTrue("restoring a light bar that was already light must never turn icons white",
                        controller.isAppearanceLightStatusBars)

                    contrast.apply(decor, darkContent = true)
                    assertFalse(controller.isAppearanceLightStatusBars)
                    controller.isAppearanceLightStatusBars = true
                    contrast.apply(decor, darkContent = true)
                    assertFalse(controller.isAppearanceLightStatusBars)
                    contrast.restore(decor)
                    assertTrue("A host foreground written after ours must become the restored value",
                        controller.isAppearanceLightStatusBars)
                } finally {
                    controller.isAppearanceLightStatusBars = initial
                }
            }
        }
    }
}

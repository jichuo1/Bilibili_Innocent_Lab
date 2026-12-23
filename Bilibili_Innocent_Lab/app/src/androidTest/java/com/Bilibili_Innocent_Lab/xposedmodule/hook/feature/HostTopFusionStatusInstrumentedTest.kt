// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature

import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.core.view.WindowCompat
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.Bilibili_Innocent_Lab.xposedmodule.hook.hostui.common.HostChromeColors
import com.Bilibili_Innocent_Lab.xposedmodule.hook.hostui.top.HostTopFusionBinding
import com.Bilibili_Innocent_Lab.xposedmodule.hook.hostui.top.HostTopIslandPageActions
import com.Bilibili_Innocent_Lab.xposedmodule.ui.activity.MainActivity
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class HostTopFusionStatusInstrumentedTest {
    @Test fun wallpaperAndDockedMaterialOwnStatusForegroundOnlyWhenVisible() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                activity.activeConfirmDialog?.dismiss()
                val decor = activity.window.decorView as ViewGroup
                val controller = WindowCompat.getInsetsController(activity.window, decor)
                val initial = controller.isAppearanceLightStatusBars
                val container = FrameLayout(activity)
                decor.addView(container, ViewGroup.LayoutParams(320, 240))
                val colors = HostChromeColors(false, 0xFFFF6699.toInt())
                val binding = HostTopFusionBinding.attach(
                    container = container,
                    pager = null,
                    pageActions = HostTopIslandPageActions(container, null),
                    backdrop = null,
                    basePadding = 0,
                    density = activity.resources.displayMetrics.density,
                    statusBarInset = 24,
                    palette = colors.palette(),
                    isDark = false
                )
                assertNotNull(binding)
                binding ?: return@onActivity
                val progressField = HostTopFusionBinding::class.java.getDeclaredField("dockingProgress")
                progressField.isAccessible = true
                try {
                    controller.isAppearanceLightStatusBars = false

                    binding.refreshMaterial(colors, preserveHostArtwork = false, wallpaper = true)
                    binding.sync()
                    assertTrue("module wallpaper must not keep white icons on a light top surface",
                        controller.isAppearanceLightStatusBars)

                    binding.refreshMaterial(colors, preserveHostArtwork = true, wallpaper = false)
                    binding.sync()
                    assertFalse("host artwork keeps its own foreground while docked at top",
                        controller.isAppearanceLightStatusBars)

                    progressField.setFloat(binding, 0f)
                    binding.sync()
                    assertTrue("scrolled glass material owns the foreground even over host artwork",
                        controller.isAppearanceLightStatusBars)

                    progressField.setFloat(binding, 1f)
                    binding.sync()
                    assertFalse("returning to the host artwork restores its foreground",
                        controller.isAppearanceLightStatusBars)

                    // 纯色彩色皮肤（如少女粉，preserveHostArtwork=false、wallpaper=false）：
                    // 回顶保留宿主白色图标；下拉进入液态玻璃切深色图标；回顶还原白色图标。
                    binding.refreshMaterial(colors, preserveHostArtwork = false, wallpaper = false)
                    binding.sync()
                    assertFalse("pure colored host theme keeps its white icons while docked at top",
                        controller.isAppearanceLightStatusBars)

                    progressField.setFloat(binding, 0f)
                    binding.sync()
                    assertTrue("scrolled light glass turns icons dark over pure colored theme",
                        controller.isAppearanceLightStatusBars)

                    progressField.setFloat(binding, 1f)
                    binding.sync()
                    assertFalse("returning to top restores white icons for pure colored theme",
                        controller.isAppearanceLightStatusBars)

                    // 简约白日间主题：下拉再回顶全程保持深色图标，不得变白。
                    controller.isAppearanceLightStatusBars = true
                    progressField.setFloat(binding, 0f)
                    binding.sync()
                    assertTrue("scrolled light glass keeps dark icons on white day theme",
                        controller.isAppearanceLightStatusBars)

                    progressField.setFloat(binding, 1f)
                    binding.sync()
                    assertTrue("returning to top on white day theme must never turn icons white",
                        controller.isAppearanceLightStatusBars)
                } finally {
                    decor.removeView(container)
                    controller.isAppearanceLightStatusBars = initial
                }
            }
        }
    }
}

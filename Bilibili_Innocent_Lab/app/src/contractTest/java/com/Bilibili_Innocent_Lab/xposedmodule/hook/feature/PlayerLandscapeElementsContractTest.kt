// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature

import com.Bilibili_Innocent_Lab.xposedmodule.contract.SourceContract
import com.Bilibili_Innocent_Lab.xposedmodule.contract.after
import com.Bilibili_Innocent_Lab.xposedmodule.contract.before
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 视频横屏全屏播放器组件屏蔽的边界与接线契约：
 * - 严格按横屏与非竖屏全屏控制器门控，绝不误伤竖屏详情页、锁屏解锁按钮或相邻核心控件；
 * - 弹幕输入框使用 `View.INVISIBLE` 保持底栏约束链，配合 `OnPreDrawListener` 防止宿主显隐切换闪回；
 * - 宿主回调全部经 `HostThreadGuard`，离窗释放监听与视图所有权，不强缓存宿主 View / Activity；
 * - 设置页未开启总开关时勾选入口通过 `SettingsDependencies` 自动置灰且保留历史勾选。
 */
class PlayerLandscapeElementsContractTest {

    @Test
    fun `installer and view filter preserve portrait isolation, unlock safety, and guarded cleanup`() {
        val installer = SourceContract.read("hook/feature/PlayerLandscapeElementsFeatureInstaller.kt")
        val filter = SourceContract.read("hook/feature/PlayerLandscapeElementsViewFilter.kt")
        val targets = SourceContract.read("hook/feature/PlayerLandscapeControlTargets.kt")

        // 安装器仅挂接横屏控制器根视图构造器并用弱集合去重，不强持有 View/Activity。
        val installBody = installer.after("override fun install(").before("private fun reportAll(")
        assertTrue(installBody.contains("PlayerLandscapeControlTargets.CONTROLLER_CLASSES"))
        assertTrue(installBody.contains("Collections.newSetFromMap(WeakHashMap())"))
        assertTrue(installBody.contains("environment.registrar.constructor("))
        assertFalse(installBody.contains("Activity::class"))

        // ControllerWindow 的全部回调经 HostThreadGuard 保护，离窗撤销双监听并释放归属。
        val windowBody = installer.after("class ControllerWindow(").before("companion object")
        listOf(
            "HostThreadGuard.run(\"player_landscape_elements.attach\")",
            "HostThreadGuard.run(\"player_landscape_elements.detach\")",
            "HostThreadGuard.run(\"player_landscape_elements.layout\")",
            "HostThreadGuard.run(\"player_landscape_elements.predraw\")"
        ).forEach { needle ->
            assertTrue("missing guard: $needle", windowBody.contains(needle))
        }
        assertTrue(windowBody.contains("it.removeOnGlobalLayoutListener(this)"))
        assertTrue(windowBody.contains("if (watchingInvisible) it.removeOnPreDrawListener(this)"))
        assertTrue(windowBody.contains("filter.release()"))
        assertTrue(windowBody.contains("Configuration.ORIENTATION_LANDSCAPE"))

        // 过滤器对非横屏或竖屏全屏控制器立即归还视图，保护解锁按钮，并用 WeakHashMap 不反向持 View。
        val applyBody = filter.after("fun apply(").before("fun reapplyInvisible(")
        assertTrue(applyBody.contains("if (!landscape || isVerticalFullscreenController(root))"))
        assertTrue(applyBody.contains("if (owned.isNotEmpty()) release()"))
        val visitBody = filter.after("private fun visit(").before("private fun matchRule(")
        assertTrue(visitBody.contains("viewId in protectedIds"))
        assertTrue(visitBody.contains("PlayerLandscapeControlTargets.TRIPLE_WRAPPER_CLASS"))
        assertTrue(visitBody.contains("viewId in unlockIds"))
        assertTrue(visitBody.contains("isLegacySideRecommendHandle(view)"))

        val ownedStateDecl = filter.after("private class OwnedState(").before("private val byId")
        assertFalse("WeakHashMap value must not retain a View", ownedStateDecl.contains("View"))
        assertTrue(targets.contains("hiddenVisibility = View.INVISIBLE"))
        assertTrue(targets.contains("bbplayer_fullscreen_lockscreen_off_left"))
        assertTrue(targets.contains("bbplayer_fullscreen_lockscreen_off_right"))
    }

    @Test
    fun `hook entry, settings dependencies, modal dialog, and search wiring stay complete`() {
        val hookEntry = SourceContract.read("hook/HookEntry.kt")
        val registerBlock = hookEntry.after("LiveRoomElementsFeatureInstaller(")
            .before("LiveRoomWidgetFeatureInstaller(")
        assertTrue(registerBlock.contains("PlayerLandscapeElementsFeatureInstaller("))
        assertTrue(registerBlock.contains("FeaturePreferences.PLAYER_LANDSCAPE_ELEMENTS_ENABLED"))
        assertTrue(registerBlock.contains("FeaturePreferences.PLAYER_LANDSCAPE_ELEMENTS_HIDDEN"))

        val dependencies = SourceContract.read("ui/activity/SettingsDependencies.kt")
        assertTrue(
            dependencies.contains(
                "children(FeaturePreferences.PLAYER_LANDSCAPE_ELEMENTS_ENABLED, SettingsCatalog.ID_PLAYER_LANDSCAPE_ELEMENTS_HIDDEN)"
            )
        )

        val section = SourceContract.read("ui/activity/PurifySettingsSections.kt")
            .after("internal fun MainActivity.purifyPlaybackCategory(")
            .before("materialSwitch(key = \"PurifySettingsSections:1016\"")
        assertTrue(section.contains("PurifySettingsSections:playerLandscapeElements"))
        assertTrue(section.contains("FeaturePreferences.PLAYER_LANDSCAPE_ELEMENTS_ENABLED"))
        assertTrue(section.contains("R.id.player_landscape_elements_entry"))
        assertTrue(section.contains("FeaturePreferences.PLAYER_LANDSCAPE_ELEMENTS_HIDDEN"))
        assertTrue(section.contains("showPlayerLandscapeElementsDialog(anchor)"))

        val dialog = SourceContract.read("ui/activity/PlayerLandscapeElementsDialogs.kt")
        assertTrue(dialog.contains("if (!playerLandscapeElementsEnabled) return"))
        assertTrue(dialog.contains("installDialogElasticInteraction(it)"))
        assertTrue(dialog.contains("SettingWritePolicy.attemptString("))
        assertTrue(dialog.contains("presentModalDialog(dialog, container, anchor)"))

        val main = SourceContract.read("ui/activity/MainActivity.kt")
        assertTrue(main.contains("R.id.player_landscape_elements_entry"))
        assertTrue(main.contains("R.string.player_landscape_elements_hidden -> playerLandscapeElementSearchDetail"))
    }
}

// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature

import com.Bilibili_Innocent_Lab.xposedmodule.contract.KotlinSourceScanner
import com.Bilibili_Innocent_Lab.xposedmodule.contract.SourceContract
import com.Bilibili_Innocent_Lab.xposedmodule.contract.after
import com.Bilibili_Innocent_Lab.xposedmodule.contract.before
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 竖屏/半屏播放器顶栏（含暂停态）组件屏蔽的边界与接线契约：
 * - 按结构语义解析 `theseus`/`theseus2` 共同抑制器基类，禁止硬编码混淆类名或短方法名；
 * - 绝不触碰返回按钮（`ToolbarBackRepository`）与更多菜单；
 * - 仅挂接主进程构造器、不持有宿主实例或 View 强引用，失败封闭并如实上报覆盖与运行证据；
 * - 设置页总开关、依赖置灰、弹窗保存与搜索索引保持完整接线。
 */
class PlayerToolbarElementsContractTest {

    @Test
    fun `targets and installer remain obfuscation-free, fail-closed, and leak-free`() {
        val targets = KotlinSourceScanner.code(SourceContract.read("hook/feature/PlayerToolbarControlTargets.kt"))
        val installer = SourceContract.read("hook/feature/PlayerToolbarElementsFeatureInstaller.kt")

        assertTrue(targets.contains("PlayerToolbarElement.LISTEN"))
        assertTrue(targets.contains("PlayerToolbarElement.CAST_SCREEN"))
        assertTrue(targets.contains("PlayerToolbarElement.HOME"))
        assertTrue(targets.contains("PlayerToolbarElement.MINI_PLAYER"))
        assertFalse("must never hide back button", targets.contains("ToolbarBackRepository"))
        assertFalse("must never hardcode obfuscated base class", targets.contains("wnq2"))
        assertFalse("must never hardcode obfuscated base class", targets.contains("xnq2"))
        assertFalse("must never hardcode obfuscated base class", targets.contains("qs3"))
        assertTrue(targets.contains("MUTABLE_STATE_FLOW_CLASS"))
        assertTrue(targets.contains("STATE_FLOW_CLASS"))
        assertTrue(targets.contains("flowOk"))
        assertTrue(targets.contains("val mutableFlowGetter: Method,"))
        assertTrue(targets.contains("set.remove(SUPPRESS_TOKEN)"))
        assertTrue(
            PlayerToolbarControlTargets.TARGET_CLASSES.values.flatten().none {
                it.contains("ToolbarBackRepository") || it.contains("wnq2") || it.contains("xnq2") || it.contains("qs3")
            }
        )

        val installBody = installer.after("override fun install(").before("private fun reportAll(")
        assertTrue(installBody.contains("environment.processName != HOST"))
        assertTrue(installBody.contains("PlayerToolbarControlTargets.resolveSuppressorBase("))
        assertTrue(installBody.contains("environment.registrar.constructor("))
        assertTrue(installBody.contains("PlayerToolbarControlTargets.applySuppression("))
        assertTrue(installBody.contains("presentFamilies++"))
        assertTrue(installBody.contains("FeatureRuntimeStage.ERROR"))
        assertFalse(installBody.contains("Activity::class"))
        assertFalse(installBody.contains("View::class"))
    }

    @Test
    fun `hook entry, settings dependencies, dialog, and search wiring stay complete`() {
        val hookEntry = SourceContract.read("hook/HookEntry.kt")
        val registerBlock = hookEntry.after("PlayerLandscapeElementsFeatureInstaller(")
            .before("LiveRoomWidgetFeatureInstaller(")
        assertTrue(registerBlock.contains("PlayerToolbarElementsFeatureInstaller("))
        assertTrue(registerBlock.contains("FeaturePreferences.PLAYER_TOOLBAR_ELEMENTS_ENABLED"))
        assertTrue(registerBlock.contains("FeaturePreferences.PLAYER_TOOLBAR_ELEMENTS_HIDDEN"))

        val dependencies = SourceContract.read("ui/activity/SettingsDependencies.kt")
        assertTrue(
            dependencies.contains(
                "children(FeaturePreferences.PLAYER_TOOLBAR_ELEMENTS_ENABLED, SettingsCatalog.ID_PLAYER_TOOLBAR_ELEMENTS_HIDDEN)"
            )
        )

        val section = SourceContract.read("ui/activity/PurifySettingsSections.kt")
            .after("internal fun MainActivity.purifyPlaybackCategory(")
            .before("materialSwitch(key = \"PurifySettingsSections:1016\"")
        assertTrue(section.contains("PurifySettingsSections:playerToolbarElements"))
        assertTrue(section.contains("FeaturePreferences.PLAYER_TOOLBAR_ELEMENTS_ENABLED"))
        assertTrue(section.contains("R.id.player_toolbar_elements_entry"))
        assertTrue(section.contains("FeaturePreferences.PLAYER_TOOLBAR_ELEMENTS_HIDDEN"))
        assertTrue(section.contains("showPlayerToolbarElementsDialog(anchor)"))

        val dialog = SourceContract.read("ui/activity/PlayerToolbarElementsDialogs.kt")
        assertTrue(dialog.contains("if (!playerToolbarElementsEnabled) return"))
        assertTrue(dialog.contains("installDialogElasticInteraction(it)"))
        assertTrue(dialog.contains("SettingWritePolicy.attemptString("))
        assertTrue(dialog.contains("presentModalDialog(dialog, container, anchor)"))

        val main = SourceContract.read("ui/activity/MainActivity.kt")
        assertTrue(main.contains("R.id.player_toolbar_elements_entry"))
        assertTrue(main.contains("R.string.player_toolbar_elements_hidden -> playerToolbarElementSearchDetail"))
    }
}

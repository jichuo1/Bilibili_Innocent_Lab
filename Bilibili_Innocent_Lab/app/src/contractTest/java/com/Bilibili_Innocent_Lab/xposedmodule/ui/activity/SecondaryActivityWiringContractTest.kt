// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.ui.activity

import com.Bilibili_Innocent_Lab.xposedmodule.contract.SourceContract
import com.Bilibili_Innocent_Lab.xposedmodule.contract.after
import com.Bilibili_Innocent_Lab.xposedmodule.contract.before
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 诊断页 ViewModel 安全执行器与二级页面动效宿主接线契约。 */
class SecondaryActivityWiringContractTest {

    @Test
    fun diagnosticsViewModelRoutesAllSubmissionsThroughShutdownSafeExecutor() {
        val source = SourceContract.read("ui/activity/DiagnosticsViewModel.kt")
        val viewModel = source.after("internal class DiagnosticsViewModel")
        assertTrue("执行器必须是关闭后丢弃的那一种", viewModel.contains("private val worker = ShutdownSafeExecutor("))
        assertFalse("ViewModel 不得再直接持有裸 ExecutorService", viewModel.contains("Executors.newSingleThreadExecutor"))
        val refresh = viewModel.after("fun refresh(").before("private fun collectAsync(")
        assertTrue(
            "迟到的查询回调必须先检查是否已关闭",
            refresh.indexOf("if (worker.isShutdown) return@query") in 0 until refresh.indexOf("collectAsync(")
        )
        assertEquals("两个提交点（采集、导出）都走安全执行器", 2, Regex("""worker\.submit \{""").findAll(viewModel).count())
        val cleared = viewModel.after("override fun onCleared()")
        assertTrue(cleared.contains("worker.shutdownNow()"))
    }

    @Test
    fun secondaryActivityMotionHostsWireControllerSkinNotifyGuardsAndCleanup() {
        for (page in listOf(
            "SettingsBackupActivity",
            "DiagnosticsActivity",
            "PluginManagerActivity",
            "PluginGroupManagementActivity",
            "PluginPermissionCenterActivity",
            "PluginPermissionCategoryActivity",
            "PluginPermissionDetailActivity"
        )) {
            val code = SourceContract.read("ui/activity/$page.kt")
            assertTrue(page, code.contains("motionController = ContainerMorphController("))
            assertTrue("$page must read ContainerMorphOrigin so LCE 1.6.4 source recoil binds on return", code.contains("ContainerMorphOrigin.from(intent)"))
            assertTrue("$page must pass launchOrigin into ContainerMorphController", code.contains("launchOrigin = launchOrigin"))
            assertFalse("$page must not bypass ContainerMorphOrigin with launchOrigin = null", code.contains("launchOrigin = null"))
            assertFalse("$page must not disable live origin tracking", code.contains("preferLiveOrigin = false"))
            assertTrue(page, code.contains("motionController.start(savedInstanceState == null)"))
            assertTrue(page, code.contains("motionController.onDestroy()"))
            assertTrue(page, code.contains("notifyPositionChanged = ::notifyPreparedSkinPositionChanged"))
            assertFalse(page, code.contains("private fun animateMotionTo("))
        }
        val main = SourceContract.read("ui/activity/MainActivity.kt")
        val launchBackup = main.after("internal fun launchSettingsBackup(").before("internal fun launchPluginManager(")
        assertTrue("MainActivity must launch SettingsBackupActivity via ContainerMorphLauncher", launchBackup.contains("ContainerMorphLauncher.launch("))
        assertTrue("MainActivity must clear prepared elastic leases before launching SettingsBackupActivity", launchBackup.contains("clearPreparedElasticInteractions()"))
        val launchPlugin = main.after("internal fun launchPluginManager(").before("internal fun openPluginQuickPanel(")
        assertTrue("MainActivity must launch PluginManagerActivity via ContainerMorphLauncher", launchPlugin.contains("ContainerMorphLauncher.launch("))
        assertTrue("MainActivity must clear prepared elastic leases before launching PluginManagerActivity", launchPlugin.contains("clearPreparedElasticInteractions()"))
        val launchDiag = main.after("internal fun launchDiagnostics(").before("private fun suppressLegacyActivityTransition(")
        assertTrue("MainActivity must launch DiagnosticsActivity via ContainerMorphLauncher", launchDiag.contains("ContainerMorphLauncher.launch("))
        assertTrue("MainActivity must clear prepared elastic leases before launching DiagnosticsActivity", launchDiag.contains("clearPreparedElasticInteractions()"))
        assertTrue("MainActivity must clear ContainerMorphLauncher registrations in onDestroy", main.contains("ContainerMorphLauncher.clear(SettingsBackupActivity::class.java"))
        assertTrue("MainActivity must clear ContainerMorphLauncher registrations in onDestroy", main.contains("ContainerMorphLauncher.clear(PluginManagerActivity::class.java"))
        assertTrue("MainActivity must clear ContainerMorphLauncher registrations in onDestroy", main.contains("ContainerMorphLauncher.clear(DiagnosticsActivity::class.java"))
        val diagnostics = SourceContract.read("ui/activity/DiagnosticsActivity.kt")
        assertTrue(diagnostics.contains("pendingScreenState = state"))
        assertTrue(diagnostics.contains("exportRunning || pickerOpen || activeDialog != null"))
        assertTrue(diagnostics.contains("motionHost::registerNavigationBack"))

        val backup = SourceContract.read("ui/activity/SettingsBackupActivity.kt")
        assertTrue(backup.contains("busy || pickerOpen || page == Page.WORKING"))
        assertTrue(backup.contains("motionHost.registerNavigationBack(this)"))

        val pluginManager = SourceContract.read("ui/activity/PluginManagerActivity.kt")
        assertTrue(pluginManager.contains("pickerOpen || activeDialog != null"))
        assertTrue(pluginManager.contains("motionHost.registerNavigationBack(this)"))

        val pluginGroups = SourceContract.read("ui/activity/PluginGroupManagementActivity.kt")
        assertTrue(pluginGroups.contains("pickerOpen || activeDialog != null"))
        assertTrue(pluginGroups.contains("motionHost.registerNavigationBack(this)"))

        for (permPage in listOf(
            "PluginPermissionCenterActivity",
            "PluginPermissionCategoryActivity",
            "PluginPermissionDetailActivity"
        )) {
            val code = SourceContract.read("ui/activity/$permPage.kt")
            assertTrue(permPage, code.contains("activeDialog != null"))
            assertTrue(permPage, code.contains("motionHost.registerNavigationBack(this)"))
        }
    }

    @Test
    fun pluginManagerAndThirdLevelActivitiesKeepBackRoutingAndContainerMorphs() {
        val manifest = SourceContract.read("src/main/AndroidManifest.xml")
        for (activityName in listOf(
            "PluginManagerActivity",
            "PluginGroupManagementActivity",
            "PluginPermissionCenterActivity",
            "PluginPermissionCategoryActivity",
            "PluginPermissionDetailActivity"
        )) {
            val block = manifest.after("android:name=\".ui.activity.$activityName\"").before("/>")
            assertTrue(activityName, block.contains("android:enableOnBackInvokedCallback=\"true\""))
            assertTrue(activityName, block.contains("android:exported=\"false\""))
            assertTrue(activityName, block.contains("android:theme=\"@style/Theme.PluginManagerTransition\""))
        }

        val pluginManager = SourceContract.read("ui/activity/PluginManagerActivity.kt")
        assertFalse(pluginManager.contains("applyPredictiveBack("))
        assertFalse("PluginManagerActivity must not misuse modal IconAnchoredMotionLayer for full-screen subpages",
            pluginManager.contains("IconAnchoredMotionLayer"))
        assertFalse(pluginManager.contains("IconAnchoredMotionController"))
        assertTrue(pluginManager.contains("ContainerMorphLauncher.launch("))
        assertTrue(pluginManager.contains("PluginGroupManagementActivity::class.java"))
        assertTrue(pluginManager.contains("PluginPermissionCenterActivity::class.java"))
        assertTrue(pluginManager.contains("PluginGroupManagementActivity.openIntent("))
        assertTrue(pluginManager.contains("PluginPermissionCenterActivity.openIntent("))
        assertTrue(pluginManager.contains("suppressLegacyActivityTransition()"))
        val registration = pluginManager.after("morphDelegate.attachPredictiveBack(").before("motionController.start(")
        assertTrue(registration.contains("animateProgress = PredictiveBack.isSystemEnforced"))
        assertTrue(registration.contains("HookEntry.PREF_PREDICTIVE_BACK_ENABLED"))

        val pluginPermissions = SourceContract.read("ui/activity/PluginPermissionCenterActivity.kt")
        assertTrue(pluginPermissions.contains("ContainerMorphLauncher.launch("))
        assertTrue(pluginPermissions.contains("PluginPermissionCategoryActivity::class.java"))
        assertTrue(pluginPermissions.contains("PluginPermissionDetailActivity::class.java"))
        assertTrue(pluginPermissions.contains("animateProgress = PredictiveBack.isSystemEnforced"))

        val pluginCategory = SourceContract.read("ui/activity/PluginPermissionCategoryActivity.kt")
        assertTrue(pluginCategory.contains("ContainerMorphOrigin.from(intent)"))
        assertTrue(pluginCategory.contains("ContainerMorphLauncher.launch("))
        assertTrue(pluginCategory.contains("PluginPermissionDetailActivity::class.java"))
        assertTrue(pluginCategory.contains("animateProgress = PredictiveBack.isSystemEnforced"))

        val pluginDetail = SourceContract.read("ui/activity/PluginPermissionDetailActivity.kt")
        assertTrue(pluginDetail.contains("ContainerMorphOrigin.from(intent)"))
        assertTrue(pluginDetail.contains("animateProgress = PredictiveBack.isSystemEnforced"))

        val pluginPermissionUi = SourceContract.read("plugin/ui/PluginPermissionCenter.kt")
        assertFalse("Permission center drill-down must use continuous Activity ContainerMorph instead of LumenPagePager",
            pluginPermissionUi.contains("LumenPagePager"))

        val pluginGroups = SourceContract.read("ui/activity/PluginGroupManagementActivity.kt")
        assertTrue(pluginGroups.contains("animateProgress = PredictiveBack.isSystemEnforced"))

        val delegate = SourceContract.read("ui/activity/ContainerMorphActivityDelegate.kt")
        val attach = delegate.after("fun attachPredictiveBack(").before("fun installStretch(")
        assertTrue(attach.contains("animateProgress: Boolean = true"))
        assertTrue(attach.contains("if (animateProgress) controller.beginPredictiveBack()"))
        assertTrue(attach.contains("if (animateProgress) controller.progressPredictiveBack("))
        assertTrue(attach.contains("if (animateProgress) controller.cancelPredictiveBack()"))
        assertTrue(attach.contains("override fun handleOnBackPressed() {\n                controller.commitBack()"))
    }
}

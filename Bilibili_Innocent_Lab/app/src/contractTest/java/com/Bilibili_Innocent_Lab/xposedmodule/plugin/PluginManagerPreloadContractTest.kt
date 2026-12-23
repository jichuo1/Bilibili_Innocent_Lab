// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.plugin

import com.Bilibili_Innocent_Lab.xposedmodule.contract.KotlinSourceScanner
import com.Bilibili_Innocent_Lab.xposedmodule.contract.SourceContract
import com.Bilibili_Innocent_Lab.xposedmodule.contract.after
import com.Bilibili_Innocent_Lab.xposedmodule.contract.before
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 插件管理页预加载、进程级快照、延迟转圈与官方目录双层缓存架构契约。
 */
class PluginManagerPreloadContractTest {

    @Test
    fun pluginManagerAttachesBeforeMorphWithoutHardcodedBuildRootSpinner() {
        val manager = SourceContract.read("ui/activity/PluginManagerActivity.kt")
        val buildRoot = KotlinSourceScanner.functions(manager, "buildRoot").single()
        assertFalse(
            "PluginManagerActivity.buildRoot must not hardcode a blocking ProgressBar before morph",
            buildRoot.contains("ProgressBar(")
        )

        val onCreate = KotlinSourceScanner.functions(manager, "onCreate").single()
        val attachIdx = onCreate.indexOf("PluginManagementDialogController.attachEmbedded(")
        val startIdx = onCreate.indexOf("motionController.start(")
        assertTrue(
            "PluginManagerActivity.onCreate must attach embedded controller before starting ContainerMorphController",
            attachIdx in 0 until startIdx
        )
        assertTrue(
            "PluginManagerActivity.onCreate must defer mid-morph updates until expanded",
            onCreate.after("PluginManagementDialogController.attachEmbedded(")
                .before("motionController.start(")
                .contains("deferRenderUntilExpanded = { !motionController.isExpanded }")
        )

        val onExpanded = KotlinSourceScanner.functions(manager, "onMotionExpanded").single()
        assertTrue(
            "PluginManagerActivity.onMotionExpanded must flush deferred updates",
            onExpanded.contains("PluginManagementDialogController.onEmbeddedMotionExpanded(")
        )
    }

    @Test
    fun mainActivityIdlePrewarmStaysOfflineAndLaunchPrewarmNeverWakesHost() {
        val main = SourceContract.read("ui/activity/MainActivity.kt")
        val idlePrewarm = main.after("private val prewarmPluginManagerWhenIdle = Runnable {")
            .before("/** Liquid 专用共享回弹层")
        assertTrue(
            "MainActivity idle prewarm must stay offline (includeCatalogNetworkRefresh = false)",
            idlePrewarm.contains("includeCatalogNetworkRefresh = false")
        )
        assertFalse(
            "MainActivity idle prewarm must never wake host",
            idlePrewarm.contains("allowWake = true") || idlePrewarm.contains("HostReceiptClient")
        )

        val launch = KotlinSourceScanner.functions(main, "launchPluginManager").single()
        assertTrue(
            "launchPluginManager must start prewarm before startActivity",
            launch.indexOf("PluginManagementDialogController.prewarmAsync(") in 0 until launch.indexOf("startActivity(")
        )
        assertTrue(
            "launchPluginManager diagnostics pre-query must keep allowWake = false",
            launch.contains("allowWake = false")
        )
        assertFalse(
            "launchPluginManager must never wake host automatically",
            launch.contains("allowWake = true")
        )
    }

    @Test
    fun controllerAndThirdLevelPagesUseSnapshotsVisualDiffingAndFailClosedCatalogDiskCache() {
        val controller = SourceContract.read("plugin/ui/PluginManagementDialogController.kt")
        val renderLoaded = KotlinSourceScanner.functions(controller, "renderLoadedList").single()
        assertTrue(
            "renderLoadedList must skip full View rebuild when state is visually equivalent",
            renderLoaded.contains("isVisuallyEquivalentTo(")
        )

        val inspect = KotlinSourceScanner.functions(controller, "inspectInstalledPackage").single()
        assertTrue(
            "inspectInstalledPackage must memoize verified inspection via PluginManagerSnapshotCache",
            inspect.contains("PluginManagerSnapshotCache.getOrInspectPackage(")
        )

        val snapshotStore = SourceContract.read("plugin/store/OfficialPluginCatalogSnapshotStore.kt")
        val readDisk = KotlinSourceScanner.functions(snapshotStore, "readDiskSnapshot").single()
        assertTrue(
            "Disk catalog snapshot must be re-validated fail-closed through OfficialPluginCatalogCodec.decodeJson",
            readDisk.contains("OfficialPluginCatalogCodec.decodeJson(")
        )
        assertTrue(
            "Disk catalog snapshot must reject symlinks",
            readDisk.contains("Files.isSymbolicLink(")
        )

        val groupPage = SourceContract.read("plugin/ui/PluginGroupManagementPage.kt")
        assertTrue(
            "PluginGroupManagementPage must seed initial state from cached snapshot",
            groupPage.contains("PluginManagementDialogController.peekGroupManagementState()")
        )

        val permCenter = SourceContract.read("plugin/ui/PluginPermissionCenter.kt")
        assertTrue(
            "PluginPermissionCenter must seed initial items from cached snapshot",
            permCenter.contains("PluginManagementDialogController.peekPermissionCenterItems()")
        )
    }
}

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
 * 议题 #57（自动展开长评论与视频详情）与 #58（阻止已下播直播间自动跳转）源码契约：
 * 1) 三个开关各自独立，完整接入偏好键、备份目录、诊断目录、HookEntry、设置页、命令镜像、搜索目录与亮点公告；
 * 2) 严格遵循全版本家族化约束：零版本码分支、零写死混淆类/字段名、弱引用或有界缓存避免泄漏；
 * 3) 新旧评论/详情/直播容器家族并存且保留用户手动收起或手动切换。
 */
class Issues57And58ContractTest {

    @Test
    fun `all three switches are independently wired end to end`() {
        val prefs = SourceContract.read("hook/feature/FeaturePreferences.kt")
        val hookEntry = SourceContract.read("hook/HookEntry.kt")
        val catalog = SourceContract.read("settings/backup/SettingsCatalog.kt")
        val playerSpecs = SourceContract.read("settings/backup/specs/PlayerCatalogSpecs.kt")
        val commentSpecs = SourceContract.read("settings/backup/specs/CommentCatalogSpecs.kt")
        val homeSpecs = SourceContract.read("settings/backup/specs/HomeCatalogSpecs.kt")
        val diag = SourceContract.read("diagnostics/DiagnosticCapabilityCatalog.kt")
        val registry = SourceContract.read("diagnostics/DiagnosticFeatureRegistry.kt")
        val sections = SourceContract.read("ui/activity/EnhanceSettingsSections.kt")
        val uiCatalog = SourceContract.read("ui/activity/SettingsUiCatalog.kt")
        val presenter = SourceContract.read("ui/activity/SettingCommandsPresenter.kt")
        val mainActivity = SourceContract.read("ui/activity/MainActivity.kt")
        val highlights = SourceContract.read("ui/release/ReleaseHighlightsCatalog.kt")

        val prefEntries = listOf(
            "LIVE_BLOCK_OFFLINE_AUTO_REDIRECT" to "live_block_offline_auto_redirect",
            "COMMENT_AUTO_EXPAND" to "comment_auto_expand",
            "DETAIL_AUTO_EXPAND" to "detail_auto_expand"
        )
        for ((constName, key) in prefEntries) {
            assertTrue("Missing pref $constName", prefs.contains("const val $constName = \"$key\""))
            assertTrue("Missing UI section for $constName", sections.contains("FeaturePreferences.$constName"))
            assertTrue("Missing SettingsUiCatalog for $constName", uiCatalog.contains("FeaturePreferences.$constName"))
            assertTrue("Missing presenter mirror/key for $constName", presenter.contains("FeaturePreferences.$constName"))
            assertTrue("Missing MainActivity read for $constName", mainActivity.contains("FeaturePreferences.$constName"))
            assertTrue("Missing diagnostic capability $key", diag.contains("\"$key\""))
            assertTrue("Missing diagnostic registry $key", registry.contains("\"$key\""))
        }

        // HookEntry 分别在对应功能组注册
        val liveBlock = hookEntry.after("LivePipEdgeHideFeatureInstaller(").before("val weChatShareInstaller")
        assertTrue(liveBlock.contains("LiveOfflineAutoRedirectFeatureInstaller("))
        assertTrue(liveBlock.contains("FeaturePreferences.LIVE_BLOCK_OFFLINE_AUTO_REDIRECT"))

        val commentBlock = hookEntry.after("CommentDislikeFoldFeatureInstaller(").before("CommentPurifyFeatureInstaller(")
        assertTrue(commentBlock.contains("CommentAutoExpandFeatureInstaller("))
        assertTrue(commentBlock.contains("FeaturePreferences.COMMENT_AUTO_EXPAND"))

        val detailBlock = hookEntry.after("DetailUnitedModulePurifyFeatureInstaller(").before("val detailSpecialTagMapperSlot")
        assertTrue(detailBlock.contains("DetailAutoExpandFeatureInstaller("))
        assertTrue(detailBlock.contains("FeaturePreferences.DETAIL_AUTO_EXPAND"))

        // 备份目录与亮点公告
        for (catalogId in listOf(
            "ID_LIVE_BLOCK_OFFLINE_AUTO_REDIRECT",
            "ID_COMMENT_AUTO_EXPAND",
            "ID_DETAIL_AUTO_EXPAND"
        )) {
            assertTrue("Missing catalog id $catalogId", catalog.contains(catalogId))
            assertTrue("Missing release highlight $catalogId", highlights.contains(catalogId))
        }
        assertTrue(playerSpecs.contains("SettingsCatalog.ID_LIVE_BLOCK_OFFLINE_AUTO_REDIRECT"))
        assertTrue(commentSpecs.contains("SettingsCatalog.ID_COMMENT_AUTO_EXPAND"))
        assertTrue(homeSpecs.contains("SettingsCatalog.ID_DETAIL_AUTO_EXPAND"))
    }

    @Test
    fun `live offline redirect covers classic and compose families without version branching`() {
        val installer = KotlinSourceScanner.stripCommentsAndStrings(
            SourceContract.read("hook/feature/LiveOfflineAutoRedirectFeatureInstaller.kt")
        )
        val raw = SourceContract.read("hook/feature/LiveOfflineAutoRedirectFeatureInstaller.kt")
        assertFalse("禁止在直播防跳转安装器读取版本码", installer.contains("versionCode"))
        assertTrue("须按开关名精确守门避免影响其他 KConfig", raw.contains("LiveOfflineAutoRedirectPolicy.isOfflineAutoScrollConfigKey"))
        assertTrue("须覆盖经典直播间关闭跳转开关", raw.contains("getLiveRoomCloseScrollNext"))
        assertTrue("须覆盖新版 Compose 直播间 KConfig 路径", raw.contains("KConfig"))
        assertTrue("须兜底 LiveFeedRoomListStore 下播关闭事件", raw.contains("LiveFeedRoomListStore"))
    }

    @Test
    fun `comment and detail auto expand avoid leaks spurious collapse and hardcoded obfuscated names`() {
        val commentRaw = SourceContract.read("hook/feature/CommentAutoExpandFeatureInstaller.kt")
        val commentCode = KotlinSourceScanner.stripCommentsAndStrings(commentRaw)
        assertFalse("禁止在评论自动展开安装器读取版本码", commentCode.contains("versionCode"))
        assertTrue("经典评论视图追踪须使用 WeakHashMap 防止 View 泄漏", commentCode.contains("WeakHashMap"))
        assertTrue("Compose 评论手动收起记录须有界防无限增长", commentRaw.contains("BoundedCollapseTracker"))
        assertTrue("Compose 评论须采用三档策略防止短评论出现误加收起", commentRaw.contains("decideComposeExpansion"))

        val detailRaw = SourceContract.read("hook/feature/DetailAutoExpandFeatureInstaller.kt")
        val detailCode = KotlinSourceScanner.stripCommentsAndStrings(detailRaw)
        assertFalse("禁止在视频详情自动展开安装器读取版本码", detailCode.contains("versionCode"))
        assertTrue("Theseus v1 状态流缓存须使用 WeakHashMap + WeakReference 防泄漏",
            detailCode.contains("WeakHashMap") && detailCode.contains("WeakReference"))
        assertTrue("须同时覆盖 Theseus v1 与 Theseus2 Compose",
            detailRaw.contains("UgcHeadlineService") && detailRaw.contains("createHeadlineUi"))
    }
}

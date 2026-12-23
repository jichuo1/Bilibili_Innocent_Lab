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
 * 2) 严格遵循全版本家族化约束：零版本码分支、零写死宿主版本号字面量、零无锚点盲吞、弱引用与有界 LRU 防泄漏；
 * 3) 热路径使用只读/无参 `ParameterAccess` 与原子快路径守卫，新旧家族并存且保护用户手动收起或手动切换。
 */
class Issues57And58ContractTest {

    private val biliVersionLiteral = Regex("""\b[789]\d{4}00L?\b""")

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
        val mirrorsBlock = presenter.after("fun MainActivity.bindSettingsStateMirrors()").before("internal val modeledToggleKeys")
        val modeledKeysBlock = presenter.after("internal val modeledToggleKeys")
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
            assertTrue("Missing explicit directToggle binding for $constName",
                sections.contains("bindFavoriteSwitch(this, FeaturePreferences.$constName, directToggle = true)"))
            assertTrue("Missing SettingsUiCatalog for $constName", uiCatalog.contains("FeaturePreferences.$constName"))
            assertTrue("Missing presenter mirror for $constName", mirrorsBlock.contains("FeaturePreferences.$constName"))
            assertTrue("Missing presenter modeledToggleKeys for $constName", modeledKeysBlock.contains("FeaturePreferences.$constName"))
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
    fun `live offline redirect covers classic and compose families without version branching or blind swallows`() {
        val raw = SourceContract.read("hook/feature/LiveOfflineAutoRedirectFeatureInstaller.kt")
        val code = KotlinSourceScanner.code(raw)
        assertFalse("禁止在直播防跳转安装器读取版本码", code.contains("versionCode"))
        assertFalse("禁止硬编码宿主版本号字面量", biliVersionLiteral.containsMatchIn(code))
        assertTrue("须按开关名精确守门避免影响其他 KConfig", raw.contains("LiveOfflineAutoRedirectPolicy.shouldOverrideKConfigFlag"))
        assertTrue("须覆盖经典直播间关闭跳转开关", raw.contains("getLiveRoomCloseScrollNext"))
        assertTrue("须覆盖新版 Compose 直播间 KConfig 路径", raw.contains("KConfig"))
        assertTrue("须校验 LIVE_FEEDS_NOW_LIVE_CLOSE 枚举常量存在性", raw.contains("hasNowLiveCloseConstant"))
        assertTrue("KConfig 热路径须使用 ParameterAccess.READ_ARGS_VIEW", raw.contains("ParameterAccess.READ_ARGS_VIEW"))
        assertFalse("禁止无语义锚点盲吞 LiveFeedRoomListStore 方法", code.contains("LiveFeedRoomListStore"))
    }

    @Test
    fun `comment and detail auto expand protect manual collapse avoid leaks and guard hot paths`() {
        val commentRaw = SourceContract.read("hook/feature/CommentAutoExpandFeatureInstaller.kt")
        val commentCode = KotlinSourceScanner.code(commentRaw)
        val commentPolicyRaw = SourceContract.read("hook/feature/comment/CommentAutoExpandPolicy.kt")
        val commentPolicyCode = KotlinSourceScanner.code(commentPolicyRaw)
        assertFalse("禁止在评论自动展开安装器读取版本码", commentCode.contains("versionCode"))
        assertFalse("禁止在评论策略硬编码宿主版本号字面量", biliVersionLiteral.containsMatchIn(commentCode) || biliVersionLiteral.containsMatchIn(commentPolicyCode))
        assertTrue("经典评论视图追踪须使用 WeakHashMap 防止 View 泄漏", commentCode.contains("WeakHashMap"))
        assertTrue("评论 onDraw 热路径须使用无装箱 ThreadLocal<IntArray> 与 ParameterAccess.NO_ARGS",
            commentRaw.contains("ThreadLocal.withInitial { IntArray(1) }") && commentRaw.contains("ParameterAccess.NO_ARGS"))
        assertTrue("Compose 评论手动收起记录须有界 LRU 防无限增长",
            commentPolicyRaw.contains("DEFAULT_MAX_TRACKED_ENTRIES") && commentPolicyRaw.contains("composeCollapsed"))
        assertTrue("Compose 评论须采用三档策略防止短评论出现误加收起", commentRaw.contains("decideComposeExpansion"))
        assertTrue("Compose 评论须校验 copy 状态跃迁避免无关 copy 误锁收起", commentRaw.contains("onComposeObservedState"))

        val detailRaw = SourceContract.read("hook/feature/DetailAutoExpandFeatureInstaller.kt")
        val detailCode = KotlinSourceScanner.code(detailRaw)
        val detailPolicyRaw = SourceContract.read("hook/feature/detail/DetailAutoExpandPolicy.kt")
        val detailPolicyCode = KotlinSourceScanner.code(detailPolicyRaw)
        assertFalse("禁止在视频详情自动展开安装器读取版本码", detailCode.contains("versionCode"))
        assertFalse("禁止在视频详情硬编码宿主版本号字面量", biliVersionLiteral.containsMatchIn(detailCode) || biliVersionLiteral.containsMatchIn(detailPolicyCode))
        assertTrue("FlowKt.combine 热路径须先经原子深度计数短路并使用只读视图",
            detailRaw.contains("activeCreateDepth.get() == 0") && detailRaw.contains("ParameterAccess.READ_ARGS_VIEW"))
        assertTrue("Theseus v1 状态流缓存须使用 WeakHashMap + WeakReference 防泄漏",
            detailCode.contains("WeakHashMap") && detailCode.contains("WeakReference"))
        assertTrue("Theseus v1 须保证每流仅首次自动展开一次以保护手动收起", detailRaw.contains("autoExpandedFlows"))
        assertTrue("Theseus2 须按视频指纹去重以保护重组/旋转时的手动收起", detailRaw.contains("expandedHeadlineKeyByService"))
        assertTrue("须同时覆盖 Theseus v1（含 FlowKt__ZipKt 回退）与 Theseus2 Compose",
            detailPolicyRaw.contains("FlowKt__ZipKt") && detailRaw.contains("THESEUS2_CREATE_HEADLINE_LAMBDA_CLASS"))
    }
}

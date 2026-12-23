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
 * 插件管理界面「官方插件仓库」下方「第三方插件开发标准」入口条目的源码契约：
 * 1. 仓库常量与官方插件仓库解耦并固定指向规范仓库；
 * 2. 入口卡片位于 catalogContainer 下方且独立于 catalogContainer.removeAllViews() 刷新周期；
 * 3. 首部图标与主界面 GitHub 面板保持同款（R.mipmap.ic_github + R.color.colorTextGray）；
 * 4. 点击跳转严格校验 HTTPS + CATEGORY_BROWSABLE 并兜底 ActivityNotFoundException；
 * 5. zh-CN / zh-TW / en-US 三语标题与副标题完整对齐。
 */
class PluginDeveloperStandardsEntryContractTest {

    @Test
    fun officialCatalogDefinesCanonicalThirdPartyStandardsConstants() {
        val catalogSource = SourceContract.read("plugin/store/OfficialPluginCatalog.kt")
        val configBlock = catalogSource.after("internal object OfficialPluginCatalogConfig {").before("\ninternal typealias CatalogEndpoint")
        assertTrue(
            "OfficialPluginCatalogConfig must declare canonical third-party standards repository slug",
            configBlock.contains("const val THIRD_PARTY_STANDARDS_REPOSITORY = \"jichuo1/Bilibili_Innocent_Lab_Plugin_Standard\"")
        )
        assertTrue(
            "OfficialPluginCatalogConfig must declare canonical third-party standards HTTPS URL",
            configBlock.contains("const val THIRD_PARTY_STANDARDS_REPOSITORY_URL = \"https://github.com/jichuo1/Bilibili_Innocent_Lab_Plugin_Standard\"")
        )
        assertTrue(
            "OfficialPluginCatalogConfig must validate external HTTPS URLs with isAllowedHttpsUrl and non-blank host",
            configBlock.contains("fun isAllowedExternalHttpsUrl(") &&
                configBlock.contains("isAllowedHttpsUrl(parsed)") &&
                configBlock.contains("parsed.host.isNotBlank()")
        )
    }

    @Test
    fun entryCardStaysDirectlyBelowOfficialCatalogContainerAndSurvivesCatalogRefresh() {
        val controller = SourceContract.read("plugin/ui/PluginManagementDialogController.kt")
        val renderLoaded = KotlinSourceScanner.functions(controller, "renderLoadedList").single()
        val afterCatalogAdd = renderLoaded.after("bodyContainer.addView(catalogContainer,")
        val renderCatalogIdx = afterCatalogAdd.indexOf("renderCatalogSection(")
        val standardsAddIdx = afterCatalogAdd.indexOf("buildDeveloperStandardsEntryCard(")
        val styleControlsIdx = afterCatalogAdd.indexOf("host.stylePreparedSkinControls(bodyContainer)")

        assertTrue(
            "renderLoadedList must render catalogContainer right after adding it and before adding developer standards entry",
            renderCatalogIdx in 0 until standardsAddIdx
        )
        assertTrue(
            "Developer standards entry must be attached to bodyContainer before host.stylePreparedSkinControls(bodyContainer)",
            standardsAddIdx in 0 until styleControlsIdx
        )

        val renderCatalog = KotlinSourceScanner.functions(controller, "renderCatalogSection").single()
        assertFalse(
            "Developer standards entry must not be mounted inside catalogContainer so catalogContainer.removeAllViews() never flickers or drops it",
            renderCatalog.contains("buildDeveloperStandardsEntryCard")
        )
    }

    @Test
    fun entryCardUsesMainGitHubIconParitySkinAccessibilityAndSafeHttpsLaunch() {
        val mainActivity = SourceContract.read("ui/activity/MainActivity.kt")
        val mainGithubAnchor = mainActivity.after("setImageResource(R.mipmap.ic_github)").before("setOnClickListener { showGitHubMenuDialog(it) }")
        assertTrue(
            "MainActivity GitHub icon baseline must remain R.color.colorTextGray",
            mainGithubAnchor.contains("R.color.colorTextGray")
        )

        val controller = SourceContract.read("plugin/ui/PluginManagementDialogController.kt")
        val cardFn = KotlinSourceScanner.functions(controller, "buildDeveloperStandardsEntryCard").single()
        assertTrue(
            "Developer standards entry must reuse R.mipmap.ic_github icon",
            cardFn.contains("setImageResource(R.mipmap.ic_github)")
        )
        assertTrue(
            "Developer standards entry must tint R.mipmap.ic_github with R.color.colorTextGray matching MainActivity",
            cardFn.contains("ColorStateList.valueOf(activity.getColor(R.color.colorTextGray))")
        )
        assertTrue(
            "Developer standards entry must match plugin manager navigation card surface and elastic ripple",
            cardFn.contains("host.skinCardBackground(host.monetColors.surfaceVariant, 15f)") &&
                cardFn.contains("activity.skinSelfRippleBackground(15f)") &&
                cardFn.contains("clipChildren = false") &&
                cardFn.contains("clipToPadding = false")
        )
        assertTrue(
            "Developer standards entry must satisfy clickability, focusability, touch height, and accessibility",
            cardFn.contains("minimumHeight = dp(60)") &&
                cardFn.contains("isClickable = true") &&
                cardFn.contains("isFocusable = true") &&
                cardFn.contains("contentDescription =") &&
                cardFn.contains("ViewCompat.setScreenReaderFocusable(this, true)") &&
                cardFn.contains("R.drawable.ic_plugin_permission_forward")
        )
        assertTrue(
            "Developer standards entry click must open OfficialPluginCatalogConfig.THIRD_PARTY_STANDARDS_REPOSITORY_URL safely",
            cardFn.contains("openExternalHttpsUrl(activity, OfficialPluginCatalogConfig.THIRD_PARTY_STANDARDS_REPOSITORY_URL)")
        )

        val openUrlFn = KotlinSourceScanner.functions(controller, "openExternalHttpsUrl").single()
        assertTrue(
            "openExternalHttpsUrl must enforce HTTPS guard before launching external browser",
            openUrlFn.contains("OfficialPluginCatalogConfig.isAllowedExternalHttpsUrl(") &&
                openUrlFn.contains("uri.scheme.equals(\"https\", ignoreCase = true)")
        )
        assertTrue(
            "openExternalHttpsUrl must use Intent.ACTION_VIEW with CATEGORY_BROWSABLE and catch ActivityNotFoundException",
            openUrlFn.contains("Intent(Intent.ACTION_VIEW, uri)") &&
                openUrlFn.contains("addCategory(Intent.CATEGORY_BROWSABLE)") &&
                openUrlFn.contains("catch (_: ActivityNotFoundException)") &&
                openUrlFn.contains("R.string.open_link_failed")
        )
    }

    @Test
    fun developerStandardsEntryProvidesCompleteTriLocaleStrings() {
        val controller = SourceContract.read("plugin/ui/PluginManagementDialogController.kt")
        val zhCn = controller.after("data object ZH_CN : PluginUiStrings {").before("data object ZH_HANT : PluginUiStrings {")
        val zhHant = controller.after("data object ZH_HANT : PluginUiStrings {").before("data object EN : PluginUiStrings {")
        val en = controller.after("data object EN : PluginUiStrings {")

        assertTrue(
            "ZH_CN must define developer standards title and subtitle",
            zhCn.contains("override val developerStandardsTitle = \"第三方插件开发标准\"") &&
                zhCn.contains("override val developerStandardsSubtitle = \"开发规范、架构说明、.bilp 与插件组格式\"")
        )
        assertTrue(
            "ZH_HANT must define developer standards title and subtitle",
            zhHant.contains("override val developerStandardsTitle = \"第三方外掛程式開發標準\"") &&
                zhHant.contains("override val developerStandardsSubtitle = \"開發規範、架構說明、.bilp 與外掛程式組格式\"")
        )
        assertTrue(
            "EN must define developer standards title and subtitle",
            en.contains("override val developerStandardsTitle = \"Third-Party Plugin Standards\"") &&
                en.contains("override val developerStandardsSubtitle = \"Developer guide, architecture, .bilp & plugin group specs\"")
        )
    }
}

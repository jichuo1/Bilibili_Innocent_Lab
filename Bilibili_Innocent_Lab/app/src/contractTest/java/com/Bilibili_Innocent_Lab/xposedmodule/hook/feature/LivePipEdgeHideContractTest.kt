// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature

import com.Bilibili_Innocent_Lab.xposedmodule.contract.KotlinSourceScanner
import com.Bilibili_Innocent_Lab.xposedmodule.contract.SourceContract
import com.Bilibili_Innocent_Lab.xposedmodule.contract.after
import com.Bilibili_Innocent_Lab.xposedmodule.contract.before
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 直播小窗贴边隐藏源码契约：
 * - 独立开关默认关闭，已全链路登记至 HookEntry、SettingsCatalog、DiagnosticCapabilityCatalog、UI、ReleaseHighlights；
 * - 禁止使用动态 Proxy 包装 setOnTouchHandler（高版本 R8 会强转内联实现类）；
 * - 禁止硬编码 B 站版本码或混淆类/字段名。
 */
class LivePipEdgeHideContractTest {
    @Test
    fun livePipEdgeHideIsRegisteredEndToEndAndUsesNoProxyOrHardcodedObfuscation() {
        val prefs = SourceContract.read("hook/feature/FeaturePreferences.kt")
        assertTrue(prefs.contains("const val LIVE_PIP_EDGE_HIDE = \"live_pip_edge_hide\""))

        val hookEntry = SourceContract.read("hook/HookEntry.kt")
        assertTrue(hookEntry.contains("LivePipEdgeHideFeatureInstaller("))
        val registerBlock = hookEntry.after("LiveRoomWidgetFeatureInstaller(")
            .before("val weChatShareInstaller")
        assertTrue(registerBlock.contains("FeaturePreferences.LIVE_PIP_EDGE_HIDE"))

        val catalog = SourceContract.read("settings/backup/SettingsCatalog.kt")
        assertTrue(catalog.contains("ID_LIVE_PIP_EDGE_HIDE"))
        assertTrue(catalog.contains("PlayerCatalogSpecs.livePipEdgeHideSpecs"))

        val diag = SourceContract.read("diagnostics/DiagnosticCapabilityCatalog.kt")
        assertTrue(diag.contains("\"live_pip_edge_hide\""))

        val registry = SourceContract.read("diagnostics/DiagnosticFeatureRegistry.kt")
        assertTrue(registry.contains("\"live_pip_edge_hide\""))

        val sections = SourceContract.read("ui/activity/EnhanceSettingsSections.kt")
        assertTrue(sections.contains("FeaturePreferences.LIVE_PIP_EDGE_HIDE"))

        val uiCatalog = SourceContract.read("ui/activity/SettingsUiCatalog.kt")
        assertTrue(uiCatalog.contains("FeaturePreferences.LIVE_PIP_EDGE_HIDE"))
        val presenter = SourceContract.read("ui/activity/SettingCommandsPresenter.kt")
        assertTrue(presenter.contains("FeaturePreferences.LIVE_PIP_EDGE_HIDE"))
        val mainActivity = SourceContract.read("ui/activity/MainActivity.kt")
        assertTrue(mainActivity.contains("FeaturePreferences.LIVE_PIP_EDGE_HIDE"))
        val highlights = SourceContract.read("ui/release/ReleaseHighlightsCatalog.kt")
        assertTrue(highlights.contains("ID_LIVE_PIP_EDGE_HIDE"))

        val installerRaw = SourceContract.read("hook/feature/LivePipEdgeHideFeatureInstaller.kt")
        val installer = KotlinSourceScanner.code(installerRaw)
        assertFalse("禁止对 setOnTouchHandler 使用动态 Proxy（9.24 R8 会强转内联类）", installer.contains("Proxy"))
        assertFalse("禁止硬编码宿主版本码", Regex("""\b[789]\d{4}00L?\b""").containsMatchIn(installer))
        assertTrue("覆盖分母必须固定以防缺失类掩盖部分失败", installer.contains("private const val EXPECTED_HOOKS = 4"))

        val controllerRaw = SourceContract.read("hook/feature/livepip/LivePipEdgeController.kt")
        val controller = KotlinSourceScanner.code(controllerRaw)
        assertTrue("控制器静态表必须是 WeakHashMap 防泄漏", controller.contains("WeakHashMap<ViewGroup, LivePipEdgeController>"))
        assertTrue("必须通过 WeakReference 持有根视图避免反向强引用", controller.contains("WeakReference(root)"))
        assertTrue("必须通过通用 ViewGroup.LayoutParams 挂载拉手避免跨 ClassLoader 引用宿主 ConstraintLayout",
            controller.contains("ViewGroup.LayoutParams("))
        assertFalse("禁止在控制器中直接引用 ConstraintLayout", controller.contains("ConstraintLayout"))
        assertTrue("必须基于 rawX 估算速度避免随窗平移导致速度归零", controller.contains("RawHorizontalVelocityTracker"))
        assertTrue("拉手必须绑定 OnClickListener 保证 TalkBack 无障碍点击展开",
            controller.after("private fun ensureHandleView(").before("private fun layoutHandleView(").contains("setOnClickListener"))
        assertFalse("严禁在视觉进度更新中禁用拉手 View 导致拖动死锁",
            controller.after("private fun applyVisualProgress(").before("private fun restoreHostChildren(").contains("isEnabled ="))
        assertTrue("必须清理 systemGestureExclusionRects",
            controller.after("private fun clearGestureExclusion(").before("private fun resolveBounds(").contains("emptyList()"))
        val onConfig = controller.after("fun onConfigurationChanged()").before("private fun stashToEdge(")
        assertTrue("配置变更必须先清空过期窗口边界防止旋转错位",
            onConfig.indexOf("lastValidBounds = null") in 0 until onConfig.indexOf("applyStashedGeometry("))
        assertTrue("配置变更必须先清空旧方向展开坐标",
            onConfig.contains("savedExpandedX = null") && onConfig.contains("savedExpandedY = null"))
    }
}

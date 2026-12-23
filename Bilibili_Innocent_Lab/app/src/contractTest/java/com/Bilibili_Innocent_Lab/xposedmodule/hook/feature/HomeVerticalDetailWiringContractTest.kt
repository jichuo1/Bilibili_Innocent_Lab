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
 * 竖屏视频强制普通详情页（8.84–9.23+）源码契约护栏：
 * - 零 DexKit、零原始 `getDeclaredMethod`/`getDeclaredConstructor`/`Class.forName`；
 * - 覆盖 `BLRouter.newCall` 与 `BRouter.launch` 前置改写（且严禁 Hook `BRouter.find`）；
 * - `BLRouter` 重建跳过空串 `aid`/`bvid` 占位避免阻断宿主路径回填，`BRouter` 回退调用 `clearQuery`；
 * - 覆盖 9.22+ `experimental-bilibili://story*` 与 `VertexActivity` `blrouter.pureurl` 兜底；
 * - `United` 契约按 String 写入 `from`/`jumpFrom`，绝不伪造未注册 `player_preload` 令牌；
 * - 保留 `PlayConfig`/`KPlayConfig` 自动 Story 抑制与 `from_spmid == united.player-video-detail.0.0` 精确放行。
 */
class HomeVerticalDetailWiringContractTest {

    @Test
    fun `home vertical detail keeps multi-version router boundaries, zero raw reflection, and safe united contract`() {
        val installer = SourceContract.read("hook/feature/HomeVerticalDetailFeatureInstaller.kt")
        val routing = SourceContract.read("hook/feature/HomeVerticalDetailRouting.kt")
        val bridge = SourceContract.read("hook/feature/HomeVerticalDetailRouterBridge.kt")

        for (forbidden in listOf("DexKit", "DexMeguviz", "DexAssist", "getDeclaredMethod", "getDeclaredConstructor", "Class.forName")) {
            assertFalse("Installer must not use $forbidden", installer.contains(forbidden))
            assertFalse("Routing must not use $forbidden", routing.contains(forbidden))
            assertFalse("RouterBridge must not use $forbidden", bridge.contains(forbidden))
        }

        // 前置路由边界：BLRouter.newCall + BRouter.launch（严禁 Hook BRouter.find，避免破坏 VertexActivity 内部查找）
        val installBody = installer.after("override fun install(").before("private fun resolveBackends(")
        assertTrue(installBody.contains("installBLRouterEntry(environment)"))
        assertTrue(installBody.contains("installBRouterEntry(environment)"))
        assertTrue(installBody.contains("installActivityLaunchBoundary(environment, backends)"))
        assertTrue(installBody.contains("installPlayConfigStorySuppression(environment)"))
        assertTrue(installBody.contains("installIntentHandlerSanitizer(environment)"))

        val bRouterSection = installer.after("private fun installBRouterEntry(").before("private fun installActivityLaunchBoundary(")
        assertTrue(bRouterSection.contains("it.name == \"launch\""))
        assertTrue(bRouterSection.contains("\"home.vertical.brouter.launch\""))
        assertFalse("BRouter must never hook Router.find(Uri)", bRouterSection.contains("\"find\""))

        // 桥接稳定性护栏：跳过空串 aid/bvid 占位 + clearQuery 回退
        assertTrue(bridge.contains("key in IDENTITY_EXTRA_KEYS && value is String && value.isBlank()"))
        assertTrue(bridge.contains("builderClearQuery?.invoke(builder)"))
        assertTrue(bridge.contains("readStoryAttributes("))
        assertTrue(bridge.contains("readRoutingExtras("))

        // United 契约与伪造令牌护栏
        val buildIntentSection = installer.after("private fun buildIntent(").before("private fun logSkipOnce(")
        assertTrue(buildIntentSection.contains("STORY_AND_VERTEX_STRIPPED_EXTRAS.forEach(rewritten::removeExtra)"))
        assertTrue(buildIntentSection.contains("UNITED_REPLACED_EXTRAS.forEach(rewritten::removeExtra)"))
        assertTrue(buildIntentSection.contains("rewritten.putExtra(FROM_EXTRA, DETAIL_SOURCE_VALUE)"))
        assertTrue(buildIntentSection.contains("rewritten.putExtra(JUMP_FROM_EXTRA, DETAIL_SOURCE_VALUE)"))
        assertFalse("Must never fabricate fake player_preload tokens", installer.contains("nextPlayerPreloadToken"))
        assertFalse("United contract must not put fake player_preload", buildIntentSection.contains("putExtra(PLAYER_PRELOAD_EXTRA"))

        // 9.22+ KMP Story & VertexActivity 支持
        assertTrue(routing.contains("experimental-bilibili://story_translucent"))
        assertTrue(routing.contains("experimental-bilibili://story"))
        assertTrue(routing.contains("isVertexActivityClassName"))
        assertTrue(installer.contains("BLROUTER_PURE_URL_EXTRA"))

        // 手动详情页竖屏开关精确放行必须先于长度与身份检查
        val routerPlan = routing.after("fun planRouterRewrite(").before("fun planActivityLaunch(")
        assertTrue(routerPlan.indexOf("isDetailPageVerticalSwitch") < routerPlan.indexOf("MAX_ROUTE_LENGTH"))
        val launchPlan = routing.after("fun planActivityLaunch(").before("fun sanitizeIntentHandlerUri(")
        assertTrue(launchPlan.indexOf("isDetailPageVerticalSwitch") < launchPlan.indexOf("MAX_ROUTE_LENGTH"))
        assertTrue(routing.contains("fromSpmid == DETAIL_PLAYER_SPMID"))

        // PlayConfig + KPlayConfig 抑制
        val playConfigBody = installer.after("private fun installPlayConfigStorySuppression(").before("private fun installPlayConfigGetters(")
        assertTrue(playConfigBody.contains("PLAY_CONFIG_CLASS"))
        assertTrue(playConfigBody.contains("K_PLAY_CONFIG_CLASS"))
    }
}

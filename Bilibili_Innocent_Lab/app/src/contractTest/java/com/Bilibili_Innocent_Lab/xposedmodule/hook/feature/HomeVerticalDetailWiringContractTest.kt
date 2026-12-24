// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature

import com.Bilibili_Innocent_Lab.xposedmodule.contract.SourceContract
import com.Bilibili_Innocent_Lab.xposedmodule.contract.after
import com.Bilibili_Innocent_Lab.xposedmodule.contract.before
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 竖屏视频强制普通详情页（8.84–9.25+）源码契约护栏：
 * - 零 DexKit、零原始 `getDeclaredMethod`/`getDeclaredConstructor`/`Class.forName`；
 * - 覆盖 `BLRouter.newCall` 与 `BRouter.launch` 前置洁净改写（严禁 Hook 只读探测入口 `BLRouter.findRoutes` 与 `BRouter.find`）；
 * - 普通 `bilibili://video` 热路径必须短路 `getPureUri()` 与 23 键白名单扫描；
 * - `BLRouter` 重建走洁净白名单：绝不拷贝 `props`/`forward`/`prev`/`runtime`/`options` 或死重载 `mutablePutLong`；
 * - `BRouter` 按宿主 `kntr-base-router` 注册表探测 `experimental-bilibili://video/{id}`，未注册时 fail-open；
 *   `rebuildViaBuilder` 必须优先 `encodedAuthority`、调 `clearQuery` 并显式覆写 `encodedFragment`；
 * - `Instrumentation` 安全网覆盖 `execStartActivity` + `execStartActivities` / `AsUser`，零全宿主 `Intent.getExtras()` 急切反序列化，
 *   `buildIntent` 必须新建 `Intent(Intent.ACTION_VIEW)` 且绝不伪造 `player_preload`；
 * - `PlayConfig`/`KPlayConfig` 抑制严禁误报 `OBSERVED`/`APPLIED`，且在存在 `theseus2` `StoryEntranceService` 时
 *   不得隐藏手动“竖屏”按钮（保留 `getShouldAutoStory`）；
 * - `IntentHandlerActivity` 脱离 Pegasus 强依赖，且必须守住 Issue #9 与仅限 Story/Video 路由边界；
 * - 手动详情页切竖屏精确放行（`from_spmid == united.player-video-detail.0.0`）必须先于长度与身份检查（带 `>= 0` 守卫）。
 */
class HomeVerticalDetailWiringContractTest {

    @Test
    fun `home vertical detail keeps clean-room multi-version boundaries, zero raw reflection, and safe united contract`() {
        val installer = SourceContract.read("hook/feature/HomeVerticalDetailFeatureInstaller.kt")
        val routing = SourceContract.read("hook/feature/HomeVerticalDetailRouting.kt")
        val bridge = SourceContract.read("hook/feature/HomeVerticalDetailRouterBridge.kt")

        for (forbidden in listOf("DexKit", "DexMeguviz", "DexAssist", "getDeclaredMethod", "getDeclaredConstructor", "Class.forName")) {
            assertFalse("Installer must not use $forbidden", installer.contains(forbidden))
            assertFalse("Routing must not use $forbidden", routing.contains(forbidden))
            assertFalse("RouterBridge must not use $forbidden", bridge.contains(forbidden))
        }

        // 安装入口与分层完整性护栏
        val installBody = installer.after("override fun install(").before("private fun resolveBackends(")
        assertTrue(installBody.contains("installBLRouterEntry(environment)"))
        assertTrue(installBody.contains("installBRouterEntry(environment)"))
        assertTrue(installBody.contains("installActivityLaunchBoundary(environment, backends)"))
        assertTrue(installBody.contains("installPlayConfigStorySuppression(environment)"))
        assertTrue(installBody.contains("installIntentHandlerSanitizer(environment)"))
        assertTrue(installBody.contains("activityBoundaryInstalled"))

        // BLRouter 前置层：只 Hook newCall（绝不 Hook 只读探测 findRoutes），普通视频热路径短路 getPureUri
        val blRouterInstall = installer.after("private fun installBLRouterEntry(").before("private fun rewriteBLRouterArg(")
        assertTrue(blRouterInstall.contains("\"home.vertical.blrouter.newCall\""))
        assertFalse("Must never hook read-only BLRouter.findRoutes", blRouterInstall.contains("findRoutes"))
        val blRouterHotPath = installer.after("private fun rewriteBLRouterArg(").before("private fun installBRouterEntry(")
        val h5Idx = blRouterHotPath.indexOf("bridge.readH5AwakenExtra(request)")
        val pureIdx = blRouterHotPath.indexOf("bridge.pureUriString(request)")
        val extrasIdx = blRouterHotPath.indexOf("bridge.readRoutingExtras(")
        assertTrue("BLRouter hot path must probe h5awaken before lazy pureUriString", h5Idx >= 0 && pureIdx > h5Idx)
        assertTrue("BLRouter hot path must short-circuit before 23-key readRoutingExtras", extrasIdx > pureIdx)

        // BLRouter 洁净重建护栏：禁止整包拷贝 props/forward/prev/runtime/options 及死重载 mutablePutLong
        val rebuildSection = bridge.after("fun rebuildRequest(").before("private fun readNonBlankString(")
        assertFalse("Must never copy Story props into rebuilt RouteRequest", rebuildSection.contains("getProps"))
        assertFalse("Must never copy Story forward into rebuilt RouteRequest", rebuildSection.contains("getForward"))
        assertFalse("Must never copy Story prev into rebuilt RouteRequest", rebuildSection.contains("getPrev"))
        assertFalse("Must never copy Story runtime into rebuilt RouteRequest", rebuildSection.contains("getRuntime"))
        assertFalse("Must never copy Story options into rebuilt RouteRequest", rebuildSection.contains("getOptions"))
        assertFalse("MutableBundleLike has no primitive put overloads in host", bridge.contains("mutablePutLong"))
        assertTrue(bridge.contains("\"getPureUri\""))
        assertTrue(bridge.contains("SAFE_NAVIGATION_FLAGS_MASK"))

        // BRouter 入口与 builder 回退护栏（严禁 Hook Router.find，按注册表探测 experimental-bilibili://video）
        val bRouterSection = installer.after("private fun installBRouterEntry(").before("private fun installActivityLaunchBoundary(")
        assertTrue(bRouterSection.contains("it.name == \"launch\""))
        assertTrue(bRouterSection.contains("\"home.vertical.brouter.launch\""))
        assertTrue(bRouterSection.contains("bridge.rewriteUriForRouter("))
        assertFalse("BRouter installer must never hook Router.find(Uri)", bRouterSection.contains("home.vertical.brouter.find"))
        val bRouterBuilderSection = bridge.after("private fun rebuildViaBuilder(").before("companion object {")
        assertTrue(bRouterBuilderSection.contains("builderEncodedAuthority"))
        assertTrue(bRouterBuilderSection.contains("builderClearQuery.invoke(builder)"))
        assertTrue(bRouterBuilderSection.contains("builderEncodedFragment.invoke(builder, encodedFragment)"))
        assertTrue(bridge.contains("UnregisteredTarget"))

        // Activity 启动安全网：覆盖单发与批量，零全宿主 Intent.getExtras() 急切拷贝，洁净新建 Intent
        val launchBoundary = installer.after("private fun installActivityLaunchBoundary(").before("private fun installIntentHandlerSanitizer(")
        assertTrue(launchBoundary.contains("\"execStartActivity\""))
        assertTrue(launchBoundary.contains("\"execStartActivities\""))
        assertTrue(launchBoundary.contains("\"execStartActivitiesAsUser\""))
        val processLaunch = installer.after("private fun processLaunchIntent(").before("private fun installIntentHandlerSanitizer(")
        assertFalse("processLaunchIntent must not eagerly touch intent.extras", processLaunch.contains("intent.extras"))
        val buildIntentSection = installer.after("internal fun buildIntent(").before("private fun logSkipOnce(")
        assertTrue("buildIntent must start from a clean Intent(ACTION_VIEW)", buildIntentSection.contains("Intent(Intent.ACTION_VIEW)"))
        assertFalse("buildIntent must not clone dirty Story Intent(intent)", buildIntentSection.contains("Intent(intent)"))
        assertTrue(buildIntentSection.contains("rewritten.putExtra(FROM_EXTRA, DETAIL_SOURCE_VALUE)"))
        assertTrue(buildIntentSection.contains("rewritten.putExtra(JUMP_FROM_EXTRA, DETAIL_SOURCE_VALUE)"))
        assertFalse("Must never fabricate fake player_preload tokens", installer.contains("nextPlayerPreloadToken"))
        assertFalse("United contract must not put fake player_preload", buildIntentSection.contains("putExtra(PLAYER_PRELOAD_EXTRA"))

        // IntentHandler 脱离 Pegasus 强依赖 + Issue #9 放行 + 仅作用于 Story/Video 路由
        val intentSanitizer = installer.after("private fun installIntentHandlerSanitizer(").before("private fun rewriteIntentSafely(")
        assertTrue(intentSanitizer.contains("INTENT_HANDLER_ACTIVITY_CLASS"))
        assertTrue(intentSanitizer.contains("isStoryOrVideoRoute"))
        assertTrue(intentSanitizer.contains("isDetailPageVerticalSwitch"))
        assertTrue(intentSanitizer.contains("stripStoryAndPollutionExtras"))

        // 9.22+ KMP Story、StoryTransparentActivity、h5awaken 与统一查询区边界护栏
        assertTrue(routing.contains("experimental-bilibili://story_translucent"))
        assertTrue(routing.contains("experimental-bilibili://story"))
        assertTrue(routing.contains("isVertexActivityClassName"))
        assertTrue(routing.contains("isStoryActivityClassName"))
        assertTrue(routing.contains("hasStoryH5AwakenHint"))
        assertTrue(routing.contains("hasAnyStoryH5AwakenInQuery"))
        assertTrue(routing.contains("private fun queryBounds("))
        val fastHintBody = routing.after("private fun hasStoryRoutingHintFast(").before("private fun hasStoryRoutingHintInQuery(")
        assertFalse("hasStoryRoutingHintFast must not use naive indexOf(\"story\")", fastHintBody.contains("indexOf(\"story\""))
        assertFalse("Dead ConcreteHomeVerticalRouteMutator must remain removed", routing.contains("ConcreteHomeVerticalRouteMutator"))

        // 手动详情页竖屏开关精确放行（Issue #9）必须先于长度与身份检查（带 >= 0 守卫，防 -1 < N 假通过）
        val routerPlan = routing.after("fun planRouterRewrite(").before("fun planActivityLaunch(")
        val routerSwitchIdx = routerPlan.indexOf("isDetailPageVerticalSwitch")
        val routerMaxIdx = routerPlan.indexOf("MAX_ROUTE_LENGTH")
        assertTrue("planRouterRewrite must check Issue #9 before MAX_ROUTE_LENGTH", routerSwitchIdx >= 0 && routerMaxIdx > routerSwitchIdx)
        val launchPlan = routing.after("fun planActivityLaunch(").before("fun buildUnitedDetailUri(")
        val launchSwitchIdx = launchPlan.indexOf("isDetailPageVerticalSwitch")
        val launchMaxIdx = launchPlan.indexOf("MAX_ROUTE_LENGTH")
        assertTrue("planActivityLaunch must check Issue #9 before MAX_ROUTE_LENGTH", launchSwitchIdx >= 0 && launchMaxIdx > launchSwitchIdx)
        assertTrue(routing.contains("== DETAIL_PLAYER_SPMID"))

        // PlayConfig + KPlayConfig 抑制：覆盖双代次、theseus2 保留手动竖屏按钮且严禁误报 OBSERVED/APPLIED
        val playConfigBody = installer.after("private fun installPlayConfigStorySuppression(").before("private data class HookLayerCoverage(")
        assertTrue(playConfigBody.contains("PLAY_CONFIG_CLASS"))
        assertTrue(playConfigBody.contains("K_PLAY_CONFIG_CLASS"))
        assertTrue(playConfigBody.contains("THESEUS2_STORY_ENTRANCE_CLASS"))
        assertTrue(playConfigBody.contains("PLAY_CONFIG_LANDSCAPE_ONLY_GETTERS"))
        assertFalse("PlayConfig getters must not emit false-positive OBSERVED/APPLIED", playConfigBody.contains("reportRuntimeEvidence"))
    }
}

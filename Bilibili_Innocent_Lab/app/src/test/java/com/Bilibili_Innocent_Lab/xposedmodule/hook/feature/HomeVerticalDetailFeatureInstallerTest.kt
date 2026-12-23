// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature

import com.Bilibili_Innocent_Lab.xposedmodule.hook.HookPointRegistry
import com.Bilibili_Innocent_Lab.xposedmodule.testsupport.TestRenamingClassLoader
import com.google.gson.annotations.SerializedName
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HomeVerticalDetailFeatureInstallerTest {

    fun `layer status compares only the installed layers with the expected landings`() {
        assertEquals("success", HomeVerticalDetailFeatureInstaller.layerStatus(5, 5))
        assertEquals("partial:4/5", HomeVerticalDetailFeatureInstaller.layerStatus(4, 5))
        assertEquals("success", HomeVerticalDetailFeatureInstaller.layerStatus(0, 0))
    }

    fun `rewrites only a valid story route and preserves query`() {
        assertEquals(
            "bilibili://video/BV1xx411c7mD?from=feed#page",
            HomeVerticalDetailFeatureInstaller.normalizeVideoRouteUri(
                "bilibili://story/BV1xx411c7mD?from=feed#page"
            )
        )
        assertNull(
            HomeVerticalDetailFeatureInstaller.normalizeVideoRouteUri(
                "bilibili://video/BV1xx411c7mD"
            )
        )
        assertNull(
            HomeVerticalDetailFeatureInstaller.normalizeVideoRouteUri(
                "bilibili://story/not-a-video"
            )
        )
        assertEquals(
            "bilibili://video/BV1xx411c7mD?from=feed#page",
            HomeVerticalDetailFeatureInstaller.normalizeVideoRouteUri(
                "bilibili://story/BV1xx411c7mD?from=feed&-Arouter=story&-Atype=story#page"
            )
        )
    }

    fun `normalizes every identified video route but preserves story roots and conflicts`() {
        assertEquals(
            "bilibili://video/123456789?aid=123456789&from=search#page",
            HomeVerticalDetailFeatureInstaller.normalizeVideoRouteUri(
                "bilibili://story?aid=123456789&-%41router=story&from=search#page"
            )
        )
        assertEquals(
            "bilibili://video/BV1xx411c7mD?from=dynamic",
            HomeVerticalDetailFeatureInstaller.normalizeVideoRouteUri(
                "bilibili://video/BV1xx411c7mD?-Atype=story&from=dynamic"
            )
        )
        assertEquals(
            "bilibili://united_video/123456789?from=h5",
            HomeVerticalDetailFeatureInstaller.normalizeVideoRouteUri(
                "bilibili://united_video/123456789?-Arouter=story&from=h5"
            )
        )
        assertEquals(
            "bilibili://video/123456789?from=kmp",
            HomeVerticalDetailFeatureInstaller.normalizeVideoRouteUri(
                "experimental-bilibili://story/123456789?from=kmp"
            )
        )
        assertEquals(
            "bilibili://video/BV1xx411c7mD?from=kmp",
            HomeVerticalDetailFeatureInstaller.normalizeVideoRouteUri(
                "experimental-bilibili://story_translucent/BV1xx411c7mD?from=kmp&-Arouter=story"
            )
        )
        // experimental-bilibili://video 本身是 theseus2 详情页路由，无 Story 提示时不得误改。
        assertNull(
            HomeVerticalDetailFeatureInstaller.normalizeVideoRouteUri(
                "experimental-bilibili://video/123456789?from=kmp"
            )
        )
        assertNull(HomeVerticalDetailFeatureInstaller.normalizeVideoRouteUri("bilibili://story"))
        assertNull(HomeVerticalDetailFeatureInstaller.normalizeVideoRouteUri("experimental-bilibili://story"))
        assertEquals(
            "bilibili://video/BV1xx411c7mD?from=feed",
            HomeVerticalDetailFeatureInstaller.normalizeVideoRouteUri(
                "bilibili://story_translucent/BV1xx411c7mD?from=feed&-Atype=story"
            )
        )
        assertNull(
            HomeVerticalDetailFeatureInstaller.normalizeVideoRouteUri(
                "bilibili://story_translucent"
            )
        )
        assertNull(
            HomeVerticalDetailFeatureInstaller.normalizeVideoRouteUri(
                "bilibili://story/123456789?aid=987654321"
            )
        )
        assertNull(
            HomeVerticalDetailFeatureInstaller.normalizeVideoRouteUri(
                "https://www.bilibili.com/video/BV1xx411c7mD"
            )
        )
    }

    fun `fails closed when the unit android jar exposes no activity launch hook`() {
        val statuses = mutableListOf<Pair<String, String>>()
        val environment = HookEnvironment(
            processName = "tv.danmaku.bili",
            classLoader = javaClass.classLoader,
            hookPoints = HookPointRegistry(javaClass.classLoader),
            registrar = TestHookRegistrar,
            logInfo = { _, _ -> },
            logError = { _, _ -> },
            reportStatus = { channel, status -> statuses += channel to status }
        )

        val result = HomeVerticalDetailFeatureInstaller(
            enabled = true,
            points = null
        ).install(environment)

        assertEquals(
            FeatureInstallResult.Skipped("no-safe-activity-launch-hook-point"),
            result
        )
        assertEquals(
            listOf(
                "home_vertical_detail_status" to "no-safe-activity-launch-hook-point"
            ),
            statuses
        )
    }

    fun `builds united launch contract for aid, bv-only, optional cid, and experimental story`() {
        val withCid = planOf(
            HomeVerticalActivityLaunchSnapshot(
                dataUri = "bilibili://story/123456789?from_spmid=main.1.0.0&" +
                    "player_preload=%7B%22cid%22%3A987654321%7D&-Arouter=story",
                componentPackage = "tv.danmaku.bili",
                aid = "123456789",
                preloadCid = 987654321L
            ),
            HomeVerticalDetailBackend.UNITED
        ) as HomeVerticalActivityLaunchPlan.United

        assertEquals(
            "bilibili://united_video/123456789?from_spmid=main.1.0.0&" +
                "aid=123456789&bvid=",
            withCid.detailUri
        )
        assertEquals("bilibili://united_video/123456789", withCid.targetUrl)
        assertEquals(123456789L, withCid.aid)
        assertEquals("", withCid.bvid)
        assertEquals(987654321L, withCid.cid)

        // 9.18-9.23 player_preload 令牌化后无 cid，United 详情页仍原生支持。
        val withoutCid = planOf(
            HomeVerticalActivityLaunchSnapshot(
                dataUri = "experimental-bilibili://story/123456789?from_spmid=tm.recommend.0.0",
                preloadCid = null
            ),
            HomeVerticalDetailBackend.UNITED
        ) as HomeVerticalActivityLaunchPlan.United
        assertEquals(123456789L, withoutCid.aid)
        assertEquals("", withoutCid.bvid)
        assertNull(withoutCid.cid)
        assertEquals("bilibili://united_video/123456789", withoutCid.targetUrl)

        // 8.86+ 不再有 Legacy 后端，BV-only Story 路由也必须由 United 承接。
        val bvOnly = planOf(
            HomeVerticalActivityLaunchSnapshot(
                dataUri = "experimental-bilibili://story_translucent/BV1xx411c7mD?cid=556677",
                preloadCid = null
            ),
            HomeVerticalDetailBackend.UNITED
        ) as HomeVerticalActivityLaunchPlan.United
        assertNull(bvOnly.aid)
        assertEquals("BV1xx411c7mD", bvOnly.bvid)
        assertEquals(556677L, bvOnly.cid)
        assertEquals("bilibili://united_video/BV1xx411c7mD", bvOnly.targetUrl)
        assertEquals("bilibili://united_video/BV1xx411c7mD?aid=&bvid=BV1xx411c7mD", bvOnly.detailUri)

        // 同时具备 aid 和 bvid 时两者一并写入。
        val both = planOf(
            HomeVerticalActivityLaunchSnapshot(
                dataUri = "bilibili://story/123456789?bvid=BV1xx411c7mD",
                preloadCid = null
            ),
            HomeVerticalDetailBackend.UNITED
        ) as HomeVerticalActivityLaunchPlan.United
        assertEquals(123456789L, both.aid)
        assertEquals("BV1xx411c7mD", both.bvid)
        assertEquals("bilibili://united_video/123456789?aid=123456789&bvid=BV1xx411c7mD", both.detailUri)
    }

    /** 每条放行都必须给出可归因的有界原因，不允许静默返回。 */
    fun `reports a bounded reason for every united skip`() {
        assertEquals(
            HomeVerticalLaunchSkip.NOT_STORY_ROUTE,
            skipOf(
                HomeVerticalActivityLaunchSnapshot(dataUri = "bilibili://video/123456789"),
                HomeVerticalDetailBackend.UNITED
            )
        )
        assertEquals(
            HomeVerticalLaunchSkip.NO_DATA_URI,
            skipOf(
                HomeVerticalActivityLaunchSnapshot(dataUri = null),
                HomeVerticalDetailBackend.UNITED
            )
        )
        assertEquals(
            HomeVerticalLaunchSkip.CROSS_PACKAGE,
            skipOf(
                HomeVerticalActivityLaunchSnapshot(
                    dataUri = "bilibili://story/123456789",
                    componentPackage = "com.example.other",
                    preloadCid = 1L
                ),
                HomeVerticalDetailBackend.UNITED
            )
        )
        assertEquals(
            HomeVerticalLaunchSkip.IDENTITY_CONFLICT,
            skipOf(
                HomeVerticalActivityLaunchSnapshot(
                    dataUri = "bilibili://story/123456789",
                    aid = "987654321",
                    preloadCid = 1L
                ),
                HomeVerticalDetailBackend.UNITED
            )
        )
        assertEquals(
            HomeVerticalLaunchSkip.MALFORMED_ROUTE,
            skipOf(
                HomeVerticalActivityLaunchSnapshot(
                    dataUri = "experimental-bilibili://story/not-a-video"
                ),
                HomeVerticalDetailBackend.UNITED
            )
        )
        assertEquals(
            HomeVerticalLaunchSkip.MALFORMED_INTENT_IDENTITY,
            skipOf(
                HomeVerticalActivityLaunchSnapshot(
                    dataUri = "bilibili://story/123456789",
                    bvid = "invalid-bv"
                ),
                HomeVerticalDetailBackend.UNITED
            )
        )
    }

    /**
     * issue #9：开启"竖屏视频进入普通详情页"后，在普通详情页里点播放器右下角"竖屏"，页面会闪回
     * 当前视频的详情页而进不了竖屏。
     *
     * 根因（9.13.0 / 9.14.0 反汇编）：那颗按钮经 `StoryEntranceService` 用
     * `RouteRequest(bilibili://story/{aid}).requestCode(1101)` 启动 Story，被启动边界当成首页卡片点击
     * 又改写成"再开一个详情页"。两种启动形态（共享 / 不共享播放器）的 extras 都带
     * `from_spmid = united.player-video-detail.0.0`，所以判据只认来源埋点。
     */
    fun `lets the detail page vertical switch button reach the story page`() {
        val detailSpmid = "united.player-video-detail.0.0"
        // 详情页发起的 Story 启动带 avid/cid extra；身份与 cid 都齐全，旧实现会照改写。
        val fromDetailPage = HomeVerticalActivityLaunchSnapshot(
            dataUri = "bilibili://story/123456789",
            componentPackage = "tv.danmaku.bili",
            avid = "123456789",
            preloadCid = 987654321L,
            fromSpmid = detailSpmid
        )
        HomeVerticalDetailBackend.entries.forEach { backend ->
            assertEquals(
                backend.name,
                HomeVerticalLaunchSkip.DETAIL_PAGE_VERTICAL_SWITCH,
                skipOf(fromDetailPage, backend)
            )
            assertNull(backend.name, planOf(fromDetailPage, backend))
        }
        // story_translucent 与无 cid 的形态同样是详情页来源，同样放行（不能因缺 cid 反而走到别的原因）。
        assertEquals(
            HomeVerticalLaunchSkip.DETAIL_PAGE_VERTICAL_SWITCH,
            skipOf(
                fromDetailPage.copy(dataUri = "bilibili://story_translucent/123456789", preloadCid = null),
                HomeVerticalDetailBackend.UNITED
            )
        )
        // 内联了 35 KB DASH manifest 的超长 URI 也是先判来源、后判长度。
        assertEquals(
            HomeVerticalLaunchSkip.DETAIL_PAGE_VERTICAL_SWITCH,
            skipOf(
                fromDetailPage.copy(dataUri = "bilibili://story/123456789?player_preload=" + "x".repeat(300_000)),
                HomeVerticalDetailBackend.UNITED
            )
        )
    }

    /** 放行只针对详情页播放器这一个来源；首页卡片、搜索、动态等入口的替换一律不受影响。 */
    fun `keeps replacing story launches from every other origin`() {
        val base = HomeVerticalActivityLaunchSnapshot(
            dataUri = "bilibili://story/123456789",
            componentPackage = "tv.danmaku.bili",
            aid = "123456789",
            preloadCid = 987654321L
        )
        listOf(
            null,
            "",
            "main.homepage-gateway.0.0",
            "main.homepage-gateway.card.click",
            "united.relate-recommend.0.0",
            "search.search-result.0.0",
            "dynamic.homepage.0.0",
            // 同一命名空间下的事件名（宿主埋点里有几百条）不是"竖屏按钮"，不能被放行。
            "united.player-video-detail.banner.0.click",
            "united.player-video-detail.caching.button.click",
            "united.player-video-detail.0.0.pv",
            "united.player-video-detail",
            "xunited.player-video-detail.0.0",
            "UNITED.PLAYER-VIDEO-DETAIL.0.0"
        ).forEach { origin ->
            assertTrue(
                "origin=$origin",
                planOf(base.copy(fromSpmid = origin), HomeVerticalDetailBackend.UNITED)
                    is HomeVerticalActivityLaunchPlan.United
            )
            assertTrue(
                "origin=$origin",
                planOf(base.copy(fromSpmid = origin), HomeVerticalDetailBackend.LEGACY)
                    is HomeVerticalActivityLaunchPlan.Legacy
            )
        }
    }

    fun `detail page origin predicate is an exact match not a prefix`() {
        assertTrue(HomeVerticalDetailRoutePolicy.isDetailPageVerticalSwitch("united.player-video-detail.0.0"))
        assertFalse(HomeVerticalDetailRoutePolicy.isDetailPageVerticalSwitch(null))
        assertFalse(HomeVerticalDetailRoutePolicy.isDetailPageVerticalSwitch(""))
        assertFalse(HomeVerticalDetailRoutePolicy.isDetailPageVerticalSwitch("united.player-video-detail"))
        assertFalse(HomeVerticalDetailRoutePolicy.isDetailPageVerticalSwitch("united.player-video-detail.0.0.pv"))
        assertFalse(HomeVerticalDetailRoutePolicy.isDetailPageVerticalSwitch("united.player-video-detail.banner.0.click"))
        assertFalse(HomeVerticalDetailRoutePolicy.isDetailPageVerticalSwitch("main.homepage-gateway.0.0"))
    }

    // ---- 后端可用性：8.84.0 里 VideoDetailsActivity 只是空壳（只有 attachBaseContext，无 onCreate）----

    @Suppress("unused")
    private open class DeclaresOnCreate {
        open fun onCreate(savedInstanceState: android.os.Bundle?) = Unit
    }

    @Suppress("unused")
    private class InheritsOnCreate : DeclaresOnCreate()

    @Suppress("unused")
    private class OnlyAttachBaseContext {
        fun attachBaseContext(base: android.content.Context?) = Unit
    }

    fun `legacy backend needs its own onCreate while united does not`() {
        assertTrue(HomeVerticalDetailBackend.LEGACY.requiresOnCreate)
        assertFalse(HomeVerticalDetailBackend.UNITED.requiresOnCreate)
        assertTrue(HomeVerticalDetailFeatureInstaller.declaresOnCreate(DeclaresOnCreate::class.java))
        // 空壳（8.84.0 的 VideoDetailsActivity 形状）与"只继承、不声明"都不算能承载详情页。
        assertFalse(HomeVerticalDetailFeatureInstaller.declaresOnCreate(OnlyAttachBaseContext::class.java))
        assertFalse(HomeVerticalDetailFeatureInstaller.declaresOnCreate(InheritsOnCreate::class.java))
    }

    /** 宿主同时注册了 story_translucent；它与 story 的身份契约一致，不应整条放行。 */
    fun `handles story translucent on both backends`() {
        val legacy = planOf(
            HomeVerticalActivityLaunchSnapshot(
                dataUri = "bilibili://story_translucent/BV1xx411c7mD?from=feed&-Atype=story"
            ),
            HomeVerticalDetailBackend.LEGACY
        ) as HomeVerticalActivityLaunchPlan.Legacy
        assertEquals("bilibili://video/BV1xx411c7mD?from=feed", legacy.detailUri)

        val united = planOf(
            HomeVerticalActivityLaunchSnapshot(
                dataUri = "bilibili://story_translucent/123456789",
                preloadCid = 987654321L
            ),
            HomeVerticalDetailBackend.UNITED
        ) as HomeVerticalActivityLaunchPlan.United
        assertEquals(123456789L, united.aid)
        assertEquals(987654321L, united.cid)
    }

    /** 宿主注册了裸 bilibili://story；身份来自查询串或 Intent 结构化字段时同样要接管。 */
    fun `recovers identity from query string and intent extras without a path token`() {
        val fromQuery = planOf(
            HomeVerticalActivityLaunchSnapshot(
                dataUri = "bilibili://story?aid=123456789",
                preloadCid = 987654321L
            ),
            HomeVerticalDetailBackend.UNITED
        ) as HomeVerticalActivityLaunchPlan.United
        assertEquals(123456789L, fromQuery.aid)

        val fromExtras = planOf(
            HomeVerticalActivityLaunchSnapshot(
                dataUri = "bilibili://story",
                aid = "123456789",
                preloadCid = 987654321L
            ),
            HomeVerticalDetailBackend.UNITED
        ) as HomeVerticalActivityLaunchPlan.United
        assertEquals(123456789L, fromExtras.aid)

        assertEquals(
            HomeVerticalLaunchSkip.NO_IDENTITY,
            skipOf(
                HomeVerticalActivityLaunchSnapshot(
                    dataUri = "bilibili://story",
                    preloadCid = 987654321L
                ),
                HomeVerticalDetailBackend.UNITED
            )
        )
    }

    /**
     * 回归锁：宿主 9.9.0 实测的真实 Story URI 长 35,657 字符，`player_preload` 内联了完整
     * DASH manifest。旧上限 4096/8192 会把每一条带预加载的 URI 整条丢弃，且因为拒绝发生在
     * 静默的入口门禁上，失败连日志都没有。
     */
    fun `handles a real world story uri with an inlined dash manifest`() {
        val dashPadding = "%22base_url%22%3A%22https%3A%2F%2Fupos-sz-mirrorcos.bilivideo.com" +
            "%2Fupgcxcode%2F90%2F37%2F41429503790%2F41429503790-1-100022.m4s%22%2C"
        val preload = "%7B%22expire_time%22%3A1788360455%2C%22cid%22%3A41429503790%2C" +
            "%22video_codecid%22%3A7%2C%22dash%22%3A%7B" +
            dashPadding.repeat(120) +
            "%22end%22%3A1%7D%7D"
        val uri = "bilibili://story/117184055543713?story_item=%7B%7D&player_height=4660&" +
            "player_preload=$preload"
        assertTrue(uri.length > 8_192)
        assertTrue(HomeVerticalDetailRoutePolicy.isStrictStoryVideoRoute(uri))

        val plan = planOf(
            HomeVerticalActivityLaunchSnapshot(
                dataUri = uri,
                componentPackage = "tv.danmaku.bili",
                preloadCid = 41429503790L
            ),
            HomeVerticalDetailBackend.UNITED
        ) as HomeVerticalActivityLaunchPlan.United
        assertEquals(117184055543713L, plan.aid)
        assertEquals(41429503790L, plan.cid)

        // 入口门禁不再设长度上限；超长仍要有可归因的原因，而不是静默消失。
        val oversized = "bilibili://story/117184055543713?x=" + "a".repeat(300_000)
        assertTrue(HomeVerticalDetailRoutePolicy.isStrictStoryVideoRoute(oversized))
        assertEquals(
            HomeVerticalLaunchSkip.ROUTE_TOO_LONG,
            skipOf(
                HomeVerticalActivityLaunchSnapshot(dataUri = oversized, preloadCid = 1L),
                HomeVerticalDetailBackend.UNITED
            )
        )
    }

    fun `falls back to legacy detail activity contract without united cid`() {
        val plan = planOf(
            HomeVerticalActivityLaunchSnapshot(
                dataUri = "bilibili://story/BV1xx411c7mD?from=feed&-Atype=story",
                targetPackage = "tv.danmaku.bili"
            ),
            HomeVerticalDetailBackend.LEGACY
        ) as HomeVerticalActivityLaunchPlan.Legacy

        assertEquals("bilibili://video/BV1xx411c7mD?from=feed", plan.detailUri)
    }

    fun `parses bounded preload cid and only sanitizes forced story hints`() {
        assertEquals(
            987654321L,
            HomeVerticalDetailRoutePolicy.parsePlayerPreloadCid(
                "{\"cid\":987654321,\"quality\":80}"
            )
        )
        assertNull(HomeVerticalDetailRoutePolicy.parsePlayerPreloadCid("{\"cid\":0}"))
        assertNull(HomeVerticalDetailRoutePolicy.parsePlayerPreloadCid("not-json"))
        // 9.18-9.23 令牌化的 player_preload（纯数字 / dionysus_player_preload:<uuid>）零异常跳过。
        assertNull(HomeVerticalDetailRoutePolicy.parsePlayerPreloadCid("12345678"))
        assertNull(HomeVerticalDetailRoutePolicy.parsePlayerPreloadCid("dionysus_player_preload:abc-123"))
        assertEquals(
            987654321L,
            HomeVerticalDetailRoutePolicy.extractPlayerPreloadCidFromUri(
                "bilibili://story/123?player_preload=%7B%22cid%22%3A987654321%7D"
            )
        )
        assertNull(
            HomeVerticalDetailRoutePolicy.extractPlayerPreloadCidFromUri(
                "bilibili://story/123?player_preload=dionysus_player_preload:abc-123"
            )
        )
        assertEquals(
            "bilibili://story/123456789?from=feed#page",
            HomeVerticalDetailRoutePolicy.sanitizeIntentHandlerUri(
                "bilibili://story/123456789?-%41router=story&from=feed&-Atype=story#page"
            )
        )
        assertEquals(
            "experimental-bilibili://story/123456789?from=feed",
            HomeVerticalDetailRoutePolicy.sanitizeIntentHandlerUri(
                "experimental-bilibili://story/123456789?-Arouter=story&from=feed"
            )
        )
        assertEquals(
            "bilibili://video/BV1xx411c7mD?from=h5",
            HomeVerticalDetailRoutePolicy.sanitizeIntentHandlerUri(
                "bilibili://video/BV1xx411c7mD?-Arouter=story&from=h5"
            )
        )
        assertEquals(
            "bilibili://united_video/123456789?from=h5",
            HomeVerticalDetailRoutePolicy.sanitizeIntentHandlerUri(
                "bilibili://united_video/123456789?-Atype=story&from=h5"
            )
        )
        assertNull(
            HomeVerticalDetailRoutePolicy.sanitizeIntentHandlerUri(
                "https://www.bilibili.com/video/BV1xx411c7mD?-Atype=story"
            )
        )
    }

    fun `identifies vertex activities and preserves non-story router attributes`() {
        assertTrue(HomeVerticalDetailRoutePolicy.isVertexActivityClassName("kntr.common.compose.launcher.VertexActivity"))
        assertTrue(HomeVerticalDetailRoutePolicy.isVertexActivityClassName("kntr.common.compose.launcher.UserPortraitVertexActivity"))
        assertTrue(HomeVerticalDetailRoutePolicy.isVertexActivityClassName("kntr.common.compose.launcher.TranslucentVertexActivity"))
        assertTrue(HomeVerticalDetailRoutePolicy.isVertexActivityClassName("com.example.CustomVertexActivity"))
        assertFalse(HomeVerticalDetailRoutePolicy.isVertexActivityClassName("com.bilibili.ship.theseus.detail.UnitedBizDetailsActivity"))
        assertFalse(HomeVerticalDetailRoutePolicy.isVertexActivityClassName(null))

        assertEquals(
            "bilibili://video/123?from=feed&-Ascene=home#top",
            HomeVerticalDetailRoutePolicy.appendPreservedRouterAttributes(
                "bilibili://video/123?from=feed#top",
                linkedMapOf("scene" to "home")
            )
        )
        // 已存在的 -A 属性不重复拼接。
        assertEquals(
            "bilibili://video/123?-Ascene=home&from=feed",
            HomeVerticalDetailRoutePolicy.appendPreservedRouterAttributes(
                "bilibili://video/123?-Ascene=home&from=feed",
                linkedMapOf("scene" to "home")
            )
        )
    }

    fun `plans router entry rewrites for kmp story, attributes, and detail switch exemption`() {
        val kmpPlan = (HomeVerticalDetailRoutePolicy.planRouterRewrite(
            HomeVerticalRouterRequestSnapshot(
                targetUri = "experimental-bilibili://story/123456789?cid=987&from=recommend"
            )
        ) as HomeVerticalRouterRewriteOutcome.Planned).plan
        assertEquals("bilibili://video/123456789?cid=987&from=recommend", kmpPlan.detailUri)
        assertFalse(kmpPlan.clearStoryAttributes)

        val attrPlan = (HomeVerticalDetailRoutePolicy.planRouterRewrite(
            HomeVerticalRouterRequestSnapshot(
                targetUri = "bilibili://video/BV1xx411c7mD?from=dynamic",
                routerAttribute = "story"
            )
        ) as HomeVerticalRouterRewriteOutcome.Planned).plan
        assertEquals("bilibili://video/BV1xx411c7mD?from=dynamic", attrPlan.detailUri)
        assertTrue(attrPlan.clearStoryAttributes)

        // theseus2 详情页手动切竖屏带 query from_spmid=united.player-video-detail.0.0，必须放行。
        assertEquals(
            HomeVerticalRouterRewriteOutcome.Skipped(HomeVerticalLaunchSkip.DETAIL_PAGE_VERTICAL_SWITCH),
            HomeVerticalDetailRoutePolicy.planRouterRewrite(
                HomeVerticalRouterRequestSnapshot(
                    targetUri = "bilibili://story/123456789?cid=987&from_spmid=united.player-video-detail.0.0&request_from=2"
                )
            )
        )
        assertEquals(
            HomeVerticalRouterRewriteOutcome.Skipped(HomeVerticalLaunchSkip.NO_IDENTITY),
            HomeVerticalDetailRoutePolicy.planRouterRewrite(
                HomeVerticalRouterRequestSnapshot(targetUri = "bilibili://story")
            )
        )
    }

    // ---- BLRouter.newCall 与 BRouter.launch 端到端 JVM 钩子接线集成测试 ----

    fun `rewrites story RouteRequest at BLRouter newCall while preserving metadata and detail switch`() {
        val base = javaClass.classLoader!!
        val map = mapOf(
            "com.bilibili.lib.blrouter.BLRouter" to FakeBLRouter::class.java,
            "com.bilibili.lib.blrouter.RouteRequest" to FakeRouteRequest::class.java,
            "com.bilibili.lib.blrouter.RouteRequest\$Builder" to FakeRouteRequestBuilder::class.java,
            "com.bilibili.lib.blrouter.AttributeContainer" to FakeAttributeContainer::class.java,
            "com.bilibili.lib.blrouter.BundleLike" to FakeBundleLike::class.java,
            "com.bilibili.lib.blrouter.MutableBundleLike" to FakeMutableBundleLike::class.java
        )
        val replacements = map.entries.associate { (target, tpl) ->
            tpl.name.replace('.', '/') to target.replace('.', '/')
        }
        val loader = TestRenamingClassLoader(
            parent = base,
            templates = map,
            replacements = replacements,
            hiddenPrefixes = setOf("kntr.base.router.", "com.bapis.bilibili.app.distribution.")
        )
        val registrar = PlayerPortTestRegistrar()
        val stages = mutableListOf<FeatureRuntimeStage>()
        val environment = HookEnvironment(
            processName = "tv.danmaku.bili",
            classLoader = loader,
            hookPoints = HookPointRegistry(loader),
            registrar = registrar,
            logInfo = { _, _ -> },
            logError = { _, _ -> },
            reportStatus = { _, _ -> },
            runtimeEvidence = { _, stage, _ -> stages += stage }
        )
        val result = HomeVerticalDetailFeatureInstaller(enabled = true, points = null).install(environment)
        assertTrue(result is FeatureInstallResult.Installed)
        assertTrue("home.vertical.blrouter.newCall" in registrar.hooks)

        val builderCls = loader.loadClass("com.bilibili.lib.blrouter.RouteRequest\$Builder")
        val rrCls = loader.loadClass("com.bilibili.lib.blrouter.RouteRequest")
        val newBuilder = builderCls.getConstructor(String::class.java)
        val build = builderCls.getMethod("build")
        val setFlags = builderCls.getMethod("setFlags", Int::class.javaPrimitiveType)
        val setRequestCode = builderCls.getMethod("setRequestCode", Int::class.javaPrimitiveType)
        val setAnimIn = builderCls.getMethod("setAnimIn", Int::class.javaPrimitiveType)
        val setAnimOut = builderCls.getMethod("setAnimOut", Int::class.javaPrimitiveType)
        val builderExtras = builderCls.getMethod("getExtras")
        val builderProps = builderCls.getMethod("getProps")
        val putStr = loader.loadClass("com.bilibili.lib.blrouter.MutableBundleLike")
            .getMethod("put", String::class.java, String::class.java)
        val getTargetUri = rrCls.getMethod("getTargetUri")
        val getAttrs = rrCls.getMethod("getAttributes")
        val getAttr = loader.loadClass("com.bilibili.lib.blrouter.AttributeContainer")
            .getMethod("getAttribute", String::class.java)
        val getExtras = rrCls.getMethod("getExtras")
        val getProps = rrCls.getMethod("getProps")
        val getExtraStr = loader.loadClass("com.bilibili.lib.blrouter.BundleLike")
            .getMethod("get", String::class.java)
        val getFlags = rrCls.getMethod("getFlags")
        val getRequestCode = rrCls.getMethod("getRequestCode")
        val getAnimIn = rrCls.getMethod("getAnimIn")
        val getAnimOut = rrCls.getMethod("getAnimOut")

        // 1. 9.22+ experimental-bilibili://story -> bilibili://video，保留 extras/props/flags/anim/非 story 属性，清理 story 污染 extra 与空串 aid/bvid 占位。
        val b1 = newBuilder.newInstance("experimental-bilibili://story/123456789?cid=987&-Arouter=story&-Ascene=home")
        setFlags.invoke(b1, 0x1000)
        setRequestCode.invoke(b1, 42)
        setAnimIn.invoke(b1, 10)
        setAnimOut.invoke(b1, 20)
        putStr.invoke(builderExtras.invoke(b1), "trackid", "trk_1")
        putStr.invoke(builderExtras.invoke(b1), "from_story_bottom_drag", "1")
        putStr.invoke(builderExtras.invoke(b1), "aid", "")
        putStr.invoke(builderExtras.invoke(b1), "bvid", "   ")
        putStr.invoke(builderProps.invoke(b1), "p1", "v1")
        val req1 = build.invoke(b1)
        val rewritten1 = registrar.invoke(
            "home.vertical.blrouter.newCall",
            args = arrayOf<Any?>(req1, null, null, null, true),
            original = { it[0] }
        )!!
        assertNotNull(rewritten1)
        assertEquals("bilibili://video/123456789?cid=987&-Ascene=home", getTargetUri.invoke(rewritten1).toString())
        assertNull(getAttr.invoke(getAttrs.invoke(rewritten1), "router"))
        assertEquals("home", getAttr.invoke(getAttrs.invoke(rewritten1), "scene"))
        assertEquals("trk_1", getExtraStr.invoke(getExtras.invoke(rewritten1), "trackid"))
        assertNull(getExtraStr.invoke(getExtras.invoke(rewritten1), "from_story_bottom_drag"))
        assertNull(getExtraStr.invoke(getExtras.invoke(rewritten1), "aid"))
        assertNull(getExtraStr.invoke(getExtras.invoke(rewritten1), "bvid"))
        assertEquals("v1", getExtraStr.invoke(getProps.invoke(rewritten1), "p1"))
        assertEquals(0x1000, getFlags.invoke(rewritten1))
        assertEquals(42, getRequestCode.invoke(rewritten1))
        assertEquals(10, getAnimIn.invoke(rewritten1))
        assertEquals(20, getAnimOut.invoke(rewritten1))
        assertTrue(FeatureRuntimeStage.APPLIED in stages)

        // 2. bilibili://video 带 router=story 属性（已从 URI 剥离到 attributes）仍被清除并保留非 story 属性。
        val b2 = newBuilder.newInstance("bilibili://video/BV1xx411c7mD?from=dynamic")
        builderCls.getMethod("putAttrForTest", String::class.java, String::class.java)
            .invoke(b2, "router", "story")
        builderCls.getMethod("putAttrForTest", String::class.java, String::class.java)
            .invoke(b2, "keep", "yes")
        val req2 = build.invoke(b2)
        val rewritten2 = registrar.invoke(
            "home.vertical.blrouter.newCall",
            args = arrayOf<Any?>(req2, null, null, null, true),
            original = { it[0] }
        )!!
        assertEquals("bilibili://video/BV1xx411c7mD?from=dynamic&-Akeep=yes", getTargetUri.invoke(rewritten2).toString())
        assertNull(getAttr.invoke(getAttrs.invoke(rewritten2), "router"))
        assertEquals("yes", getAttr.invoke(getAttrs.invoke(rewritten2), "keep"))

        // 3. 详情页手动点竖屏（from_spmid == united.player-video-detail.0.0）必须放行且不计 OBSERVED。
        stages.clear()
        val b3 = newBuilder.newInstance("bilibili://story/123456789")
        putStr.invoke(builderExtras.invoke(b3), "from_spmid", "united.player-video-detail.0.0")
        val req3 = build.invoke(b3)
        val out3 = registrar.invoke(
            "home.vertical.blrouter.newCall",
            args = arrayOf<Any?>(req3, null, null, null, true),
            original = { it[0] }
        )
        assertEquals(req3, out3)
        assertTrue(stages.isEmpty())

        // 4. 裸 bilibili://story 缺身份 / 非视频路由 bilibili://main/home 均原样放行。
        val req4 = build.invoke(newBuilder.newInstance("bilibili://story"))
        assertEquals(
            req4,
            registrar.invoke(
                "home.vertical.blrouter.newCall",
                args = arrayOf<Any?>(req4, null, null, null, true),
                original = { it[0] }
            )
        )

        val req5 = build.invoke(newBuilder.newInstance("bilibili://main/home"))
        assertEquals(
            req5,
            registrar.invoke(
                "home.vertical.blrouter.newCall",
                args = arrayOf<Any?>(req5, null, null, null, true),
                original = { it[0] }
            )
        )
    }

    fun `rewrites story Uri at BRouter launch via UrisKt and via buildUpon fallback`() {
        val base = javaClass.classLoader!!

        fun runCase(includeUrisKt: Boolean) {
            val map = linkedMapOf<String, Class<*>>(
                "kntr.base.router.Router" to FakeBRouter::class.java,
                "com.bilibili.lib.brouter.uri.Uri" to FakeBRouterUri::class.java,
                "com.bilibili.lib.brouter.uri.Builder" to FakeBRouterUriBuilder::class.java
            )
            if (includeUrisKt) {
                map["kntr.common.router.UrisKt"] = FakeUrisKt::class.java
            }
            val replacements = map.entries.associate { (target, tpl) ->
                tpl.name.replace('.', '/') to target.replace('.', '/')
            }
            val loader = TestRenamingClassLoader(
                parent = base,
                templates = map,
                replacements = replacements,
                hiddenPrefixes = setOf("com.bilibili.lib.blrouter.", "com.bapis.bilibili.app.distribution.")
            )
            val registrar = PlayerPortTestRegistrar()
            val environment = HookEnvironment(
                processName = "tv.danmaku.bili",
                classLoader = loader,
                hookPoints = HookPointRegistry(loader),
                registrar = registrar,
                logInfo = { _, _ -> },
                logError = { _, _ -> },
                reportStatus = { _, _ -> }
            )
            val result = HomeVerticalDetailFeatureInstaller(enabled = true, points = null).install(environment)
            assertTrue("includeUrisKt=$includeUrisKt", result is FeatureInstallResult.Installed)
            assertTrue("home.vertical.brouter.launch" in registrar.hooks)

            val uriCls = loader.loadClass("com.bilibili.lib.brouter.uri.Uri")
            val newUri = uriCls.getConstructor(String::class.java)
            val router = loader.loadClass("kntr.base.router.Router").getDeclaredConstructor().newInstance()

            // KMP Story -> bilibili://video（带 query 与无 query 清理验证）
            val u1 = newUri.newInstance("experimental-bilibili://story_translucent/BV1xx411c7mD?from=kmp&-Atype=story#s")
            val out1 = registrar.invoke(
                "home.vertical.brouter.launch",
                receiver = router,
                args = arrayOf<Any?>(u1),
                original = { it[0] }
            )
            assertEquals("bilibili://video/BV1xx411c7mD?from=kmp#s", out1.toString())

            val u1NoQuery = newUri.newInstance("experimental-bilibili://story/123456789?-Arouter=story")
            val out1NoQuery = registrar.invoke(
                "home.vertical.brouter.launch",
                receiver = router,
                args = arrayOf<Any?>(u1NoQuery),
                original = { it[0] }
            )
            assertEquals("bilibili://video/123456789", out1NoQuery.toString())

            // theseus2 详情页手动切竖屏放行
            val u2 = newUri.newInstance("bilibili://story/123456789?cid=999&from_spmid=united.player-video-detail.0.0&request_from=2")
            val out2 = registrar.invoke(
                "home.vertical.brouter.launch",
                receiver = router,
                args = arrayOf<Any?>(u2),
                original = { it[0] }
            )
            assertEquals(u2, out2)
        }

        runCase(includeUrisKt = true)
        runCase(includeUrisKt = false)
    }

    fun `keeps broken BLRouter in expected denominator when present with incompatible signature`() {
        val base = javaClass.classLoader!!
        val map = mapOf(
            "com.bilibili.lib.blrouter.BLRouter" to BrokenBLRouter::class.java,
            "kntr.base.router.Router" to FakeBRouter::class.java,
            "com.bilibili.lib.brouter.uri.Uri" to FakeBRouterUri::class.java,
            "com.bilibili.lib.brouter.uri.Builder" to FakeBRouterUriBuilder::class.java,
            "kntr.common.router.UrisKt" to FakeUrisKt::class.java
        )
        val replacements = map.entries.associate { (target, tpl) ->
            tpl.name.replace('.', '/') to target.replace('.', '/')
        }
        val loader = TestRenamingClassLoader(
            parent = base,
            templates = map,
            replacements = replacements,
            hiddenPrefixes = setOf("com.bapis.bilibili.app.distribution.")
        )
        val statuses = mutableListOf<Pair<String, String>>()
        val registrar = PlayerPortTestRegistrar()
        val environment = HookEnvironment(
            processName = "tv.danmaku.bili",
            classLoader = loader,
            hookPoints = HookPointRegistry(loader),
            registrar = registrar,
            logInfo = { _, _ -> },
            logError = { _, _ -> },
            reportStatus = { channel, status -> statuses += channel to status }
        )
        val result = HomeVerticalDetailFeatureInstaller(enabled = true, points = null).install(environment)
        assertTrue(result is FeatureInstallResult.Installed)
        assertFalse((result as FeatureInstallResult.Installed).complete)
        assertEquals(listOf("home_vertical_detail_status" to "partial:1/2"), statuses)
    }

    @Suppress("unused")
    open class FakeAttributeContainer(private val map: MutableMap<String, String>) {
        fun getAttribute(key: String): String? = map[key]
        fun isEmpty(): Boolean = map.isEmpty()
        fun getKeySet(): Set<String> = map.keys
    }

    @Suppress("unused")
    open class FakeBundleLike(protected val map: LinkedHashMap<String, Any?> = linkedMapOf()) {
        fun get(key: String): String? = map[key] as? String
        fun getBundle(key: String): android.os.Bundle? = map[key] as? android.os.Bundle
        fun isEmpty(): Boolean = map.isEmpty()
        fun keySet(): Set<String> = map.keys
        fun toBundle(): android.os.Bundle? = null
    }

    @Suppress("unused")
    class FakeMutableBundleLike(map: LinkedHashMap<String, Any?> = linkedMapOf()) : FakeBundleLike(map) {
        fun put(key: String, value: String): FakeMutableBundleLike {
            map[key] = value
            return this
        }

        fun put(key: String, value: android.os.Bundle): FakeMutableBundleLike {
            map[key] = value
            return this
        }
    }

    @Suppress("unused")
    class FakeRouteRequest(
        private val uri: String,
        private val attrs: FakeAttributeContainer,
        private val extras: FakeBundleLike,
        private val props: FakeBundleLike,
        private val flags: Int,
        private val requestCode: Int,
        private val animIn: Int,
        private val animOut: Int
    ) {
        fun getTargetUri(): Any = uri
        fun getAttributes(): FakeAttributeContainer = attrs
        fun getExtras(): FakeBundleLike = extras
        fun getProps(): FakeBundleLike = props
        fun getData(): android.net.Uri? = null
        fun getFlags(): Int = flags
        fun getRequestCode(): Int = requestCode
        fun getOptions(): android.os.Bundle? = null
        fun getClipData(): android.content.ClipData? = null
        fun getAnimIn(): Int = animIn
        fun getAnimOut(): Int = animOut
        fun getForward(): FakeRouteRequest? = null
        fun getPrev(): FakeRouteRequest? = null
        fun getRuntime(): List<Any> = emptyList()
    }

    @Suppress("unused")
    class FakeRouteRequestBuilder(private val uri: String) {
        private val attrs = linkedMapOf<String, String>()
        private val extras = FakeMutableBundleLike()
        private val props = FakeMutableBundleLike()
        private var flags: Int = 0
        private var requestCode: Int = -1
        private var animIn: Int = -1
        private var animOut: Int = -1

        init {
            val qStart = uri.indexOf('?')
            if (qStart >= 0) {
                val fStart = uri.indexOf('#', qStart + 1).takeIf { it >= 0 } ?: uri.length
                uri.substring(qStart + 1, fStart).split('&').forEach { comp ->
                    val eq = comp.indexOf('=')
                    if (eq > 2 && comp.startsWith("-A")) {
                        attrs[comp.substring(2, eq)] = comp.substring(eq + 1)
                    }
                }
            }
        }

        fun putAttrForTest(key: String, value: String) {
            attrs[key] = value
        }

        fun getExtras(): FakeMutableBundleLike = extras
        fun getProps(): FakeMutableBundleLike = props
        fun setFlags(value: Int) {
            flags = value
        }

        fun setRequestCode(value: Int) {
            requestCode = value
        }

        fun setAnimIn(value: Int) {
            animIn = value
        }

        fun setAnimOut(value: Int) {
            animOut = value
        }

        fun build(): FakeRouteRequest = FakeRouteRequest(
            uri = uri,
            attrs = FakeAttributeContainer(attrs),
            extras = extras,
            props = props,
            flags = flags,
            requestCode = requestCode,
            animIn = animIn,
            animOut = animOut
        )
    }

    @Suppress("unused")
    object FakeBLRouter {
        @JvmStatic
        fun newCall(
            request: FakeRouteRequest,
            context: android.content.Context?,
            fragment: Any?,
            mode: Any?,
            force: Boolean
        ): Any? = request
    }

    @Suppress("unused")
    object BrokenBLRouter

    @Suppress("unused")
    class FakeBRouterUri(private val raw: String) {
        fun buildUpon(): FakeBRouterUriBuilder = FakeBRouterUriBuilder(raw)
        override fun toString(): String = raw
    }

    @Suppress("unused")
    class FakeBRouterUriBuilder(initialRaw: String = "") {
        private var scheme: String = ""
        private var authority: String = ""
        private var encodedPath: String = ""
        private var encodedQuery: String? = initialRaw.indexOf('?').takeIf { it >= 0 }?.let { q ->
            val f = initialRaw.indexOf('#', q + 1).takeIf { it >= 0 } ?: initialRaw.length
            initialRaw.substring(q + 1, f)
        }
        private var encodedFragment: String? = null

        fun scheme(value: String): FakeBRouterUriBuilder {
            scheme = value
            return this
        }

        fun authority(value: String): FakeBRouterUriBuilder {
            authority = value
            return this
        }

        fun encodedPath(value: String): FakeBRouterUriBuilder {
            encodedPath = value
            return this
        }

        fun clearQuery(): FakeBRouterUriBuilder {
            encodedQuery = null
            return this
        }

        fun encodedQuery(value: String): FakeBRouterUriBuilder {
            encodedQuery = value
            return this
        }

        fun encodedFragment(value: String): FakeBRouterUriBuilder {
            encodedFragment = value
            return this
        }

        fun build(): FakeBRouterUri {
            val built = buildString {
                append(scheme).append("://").append(authority).append(encodedPath)
                if (!encodedQuery.isNullOrEmpty()) append('?').append(encodedQuery)
                if (!encodedFragment.isNullOrEmpty()) append('#').append(encodedFragment)
            }
            return FakeBRouterUri(built)
        }
    }

    @Suppress("unused")
    object FakeUrisKt {
        @JvmStatic
        fun toUri(raw: String): FakeBRouterUri = FakeBRouterUri(raw)
    }

    @Suppress("unused")
    class FakeBRouter {
        fun launch(uri: FakeBRouterUri): Any = uri
    }

    fun `mutates annotated concrete fields behind abstract getters and clears uri cache`() {
        val card = AnnotatedCard(
            cardGoto = "vertical_av",
            goTo = "vertical_av",
            uri = "bilibili://story/BV1xx411c7mD"
        )
        val snapshot = card.snapshot()
        val result = ConcreteHomeVerticalRouteMutator().apply(
            card,
            snapshot,
            rewritePlan("bilibili://video/BV1xx411c7mD", rewriteGoTo = true),
            readers()
        )

        assertEquals(HomeVerticalMutationResult.APPLIED, result)
        assertEquals("av", card.getCardGoto())
        assertEquals("av", card.getGoTo())
        assertEquals("bilibili://video/BV1xx411c7mD", card.getUri())
    }

    fun `rolls back earlier route writes when a later writer fails`() {
        val card = ThrowingUriCard()
        val snapshot = card.snapshot()
        val result = ConcreteHomeVerticalRouteMutator().apply(
            card,
            snapshot,
            rewritePlan("bilibili://video/BV1xx411c7mD", rewriteGoTo = false),
            readers()
        )

        assertEquals(HomeVerticalMutationResult.ROLLED_BACK, result)
        assertEquals("vertical_av", card.getCardGoto())
        assertEquals("bilibili://story/BV1xx411c7mD", card.getUri())
    }

    private fun AbstractRouteCard.snapshot(): HomeVerticalRouteSnapshot =
        HomeVerticalRouteSnapshot(
            cardGoto = getCardGoto(),
            goTo = getGoTo(),
            uri = getUri(),
            param = getParam()
        )

    private fun planOf(
        snapshot: HomeVerticalActivityLaunchSnapshot,
        backend: HomeVerticalDetailBackend
    ): HomeVerticalActivityLaunchPlan? =
        (HomeVerticalDetailRoutePolicy.planActivityLaunch(snapshot, backend)
            as? HomeVerticalActivityLaunchOutcome.Planned)?.plan

    private fun skipOf(
        snapshot: HomeVerticalActivityLaunchSnapshot,
        backend: HomeVerticalDetailBackend
    ): HomeVerticalLaunchSkip? =
        (HomeVerticalDetailRoutePolicy.planActivityLaunch(snapshot, backend)
            as? HomeVerticalActivityLaunchOutcome.Skipped)?.reason

    /**
     * 直接构造改写计划。原先经 `decide()` 生成，但该函数在单一写入点重构后已成死代码并
     * 于本次清理删除；直接构造反而让这两个用例真正隔离测试变异器本身。
     */
    private fun rewritePlan(
        detailUri: String,
        rewriteGoTo: Boolean
    ): HomeVerticalRoutePlan = HomeVerticalRoutePlan(
        identity = CanonicalHomeVideoId(CanonicalHomeVideoId.Kind.BV, "BV1xx411c7mD"),
        detailUri = detailUri,
        rewriteCardGoto = true,
        rewriteGoTo = rewriteGoTo,
        rewriteUri = true
    )

    private fun readers(): HomeVerticalReadAccessors = HomeVerticalReadAccessors(
        cardGoto = AbstractRouteCard::class.java.getMethod("getCardGoto"),
        goTo = AbstractRouteCard::class.java.getMethod("getGoTo"),
        uri = AbstractRouteCard::class.java.getMethod("getUri")
    )

    private abstract class AbstractRouteCard {
        abstract fun getCardGoto(): String
        abstract fun getGoTo(): String
        abstract fun getUri(): String?
        abstract fun getParam(): String?
    }

    private class AnnotatedCard(
        cardGoto: String,
        goTo: String,
        uri: String
    ) : AbstractRouteCard() {
        @field:SerializedName("card_goto")
        private var storedCardGoto: String = cardGoto

        @field:SerializedName("goto")
        private var storedGoTo: String = goTo

        @field:SerializedName("uri")
        private var storedUri: String = uri

        @Suppress("unused")
        private var stringUriCache: String? = uri

        override fun getCardGoto(): String = storedCardGoto
        override fun getGoTo(): String = storedGoTo
        override fun getUri(): String = stringUriCache ?: storedUri
        override fun getParam(): String = "BV1xx411c7mD"
    }

    private class ThrowingUriCard : AbstractRouteCard() {
        @field:SerializedName("card_goto")
        private var storedCardGoto: String = "vertical_av"

        private val originalUri = "bilibili://story/BV1xx411c7mD"

        override fun getCardGoto(): String = storedCardGoto
        override fun getGoTo(): String = "av"
        override fun getUri(): String = originalUri
        override fun getParam(): String = "BV1xx411c7mD"

        @Suppress("UNUSED_PARAMETER")
        fun setUri(value: String) {
            error("simulated host setter failure")
        }
    }

    @org.junit.Test
    fun verifyAllCases() {
        fun runIsolated(block: (HomeVerticalDetailFeatureInstallerTest) -> Unit) {
            val s = HomeVerticalDetailFeatureInstallerTest()
            block(s)
        }
        runIsolated { s -> s.`layer status compares only the installed layers with the expected landings`() }
        runIsolated { s -> s.`rewrites only a valid story route and preserves query`() }
        runIsolated { s -> s.`normalizes every identified video route but preserves story roots and conflicts`() }
        runIsolated { s -> s.`fails closed when the unit android jar exposes no activity launch hook`() }
        runIsolated { s -> s.`builds united launch contract for aid, bv-only, optional cid, and experimental story`() }
        runIsolated { s -> s.`reports a bounded reason for every united skip`() }
        runIsolated { s -> s.`lets the detail page vertical switch button reach the story page`() }
        runIsolated { s -> s.`keeps replacing story launches from every other origin`() }
        runIsolated { s -> s.`detail page origin predicate is an exact match not a prefix`() }
        runIsolated { s -> s.`legacy backend needs its own onCreate while united does not`() }
        runIsolated { s -> s.`handles story translucent on both backends`() }
        runIsolated { s -> s.`recovers identity from query string and intent extras without a path token`() }
        runIsolated { s -> s.`handles a real world story uri with an inlined dash manifest`() }
        runIsolated { s -> s.`falls back to legacy detail activity contract without united cid`() }
        runIsolated { s -> s.`parses bounded preload cid and only sanitizes forced story hints`() }
        runIsolated { s -> s.`identifies vertex activities and preserves non-story router attributes`() }
        runIsolated { s -> s.`plans router entry rewrites for kmp story, attributes, and detail switch exemption`() }
        runIsolated { s -> s.`rewrites story RouteRequest at BLRouter newCall while preserving metadata and detail switch`() }
        runIsolated { s -> s.`rewrites story Uri at BRouter launch via UrisKt and via buildUpon fallback`() }
        runIsolated { s -> s.`keeps broken BLRouter in expected denominator when present with incompatible signature`() }
        runIsolated { s -> s.`mutates annotated concrete fields behind abstract getters and clears uri cache`() }
        runIsolated { s -> s.`rolls back earlier route writes when a later writer fails`() }
    }
}

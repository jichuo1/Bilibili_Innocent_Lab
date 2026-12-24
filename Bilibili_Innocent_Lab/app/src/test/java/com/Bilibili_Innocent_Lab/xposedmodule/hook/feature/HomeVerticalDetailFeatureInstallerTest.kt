// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import com.Bilibili_Innocent_Lab.xposedmodule.hook.HookPointRegistry
import com.Bilibili_Innocent_Lab.xposedmodule.testsupport.TestRenamingClassLoader
import java.util.Base64
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HomeVerticalDetailFeatureInstallerTest {

    @Test
    fun `layer status compares installed layers against expected landings`() {
        assertEquals("success", HomeVerticalDetailFeatureInstaller.layerStatus(3, 3))
        assertEquals("success", HomeVerticalDetailFeatureInstaller.layerStatus(0, 0))
        assertEquals("partial:2/3", HomeVerticalDetailFeatureInstaller.layerStatus(2, 3))
        assertEquals("partial:0/1", HomeVerticalDetailFeatureInstaller.layerStatus(0, 1))
    }

    @Test
    fun `rewrites both story routes and story-hinted video routes by strict whitelist`() {
        val dirtyStory = "bilibili://story/AV123456/?from_spmid=main.recommend.0.0&cid=9988" +
            "&start_progress=42&preload_info=%7B%22aid%22%3A123456%7D" +
            "&player_preload=dionysus_player_preload%3Aabc&player_shared_id=shared-1" +
            "&story_item=%7B%22id%22%3A1%7D&h5awaken=eyJpc19zdG9yeV9wbGF5IjoiMSJ9" +
            "&fullscreen_mode=1&window_fullscreen=true&-Arouter=story&-Atype=story&-Bpt.forward=bilibili%3A%2F%2Fstory%2F9"
        val rewritten = HomeVerticalDetailFeatureInstaller.normalizeVideoRouteUri(dirtyStory)
        assertEquals(
            "bilibili://video/123456?from_spmid=main.recommend.0.0&cid=9988&start_progress=42",
            rewritten
        )
        for (dirty in listOf("preload_info", "player_preload", "player_shared_id", "story_item", "h5awaken", "fullscreen_mode", "window_fullscreen", "-Bpt.forward", "AV123456")) {
            assertFalse("Dirty token $dirty must not survive", rewritten!!.contains(dirty))
        }

        // video 根带 -Arouter=story 与全套 Story 污染参数时，同样走白名单清洗，杜绝污染逃逸！
        val dirtyVideoWithHint = "bilibili://video/AV123456?from_spmid=main.history.0.0&-Arouter=%73tory" +
            "&preload_info=%7B%22aid%22%3A123456%7D&player_preload=tok&player_shared_id=s1" +
            "&story_item=%7B%7D&window_fullscreen=true&from_story_bottom_drag=1&-Bpt.forward=bilibili%3A%2F%2Fstory%2F1#stale"
        assertEquals(
            "bilibili://video/123456?from_spmid=main.history.0.0",
            HomeVerticalDetailFeatureInstaller.normalizeVideoRouteUri(dirtyVideoWithHint)
        )

        // 普通视频（含 from_spmid=main.history.0.0）绝不误判为 Story 路由
        assertFalse(
            HomeVerticalDetailRoutePolicy.isPotentialStoryRouterUri(
                "bilibili://video/BV1xx411c7mD?from_spmid=main.history.0.0&trackid=abc"
            )
        )
        assertNull(
            HomeVerticalDetailFeatureInstaller.normalizeVideoRouteUri(
                "bilibili://video/BV1xx411c7mD?from_spmid=main.history.0.0"
            )
        )
    }

    @Test
    fun `detects real theseus2 percent-encoded open_app_addition h5awaken, whitespace, no-padding, and duplicate h5awaken`() {
        // 真实 9.19.4 theseus2/detail/route/ugc/b->a 形态：Base64(URL + % 编码 open_app_addition)
        val realUrlPayload = "bilibili://video/123456?open_app_from_type=h5&" +
            "open_app_addition=%7B%22is_story_play%22%3A%221%22%7D"
        val realB64NoPad = Base64.getEncoder().withoutPadding().encodeToString(realUrlPayload.toByteArray())
        val realB64WithSpaces = realB64NoPad.chunked(12).joinToString(" \t\n")
        assertTrue(HomeVerticalDetailRoutePolicy.hasStoryH5AwakenHint(realB64NoPad))
        assertTrue(HomeVerticalDetailRoutePolicy.hasStoryH5AwakenHint(realB64WithSpaces))

        // +1 / 01 / true 变体
        val plusOneB64 = Base64.getEncoder()
            .encodeToString("""{"is_story_play":"+1"}""".toByteArray())
        assertTrue(HomeVerticalDetailRoutePolicy.hasStoryH5AwakenHint(plusOneB64))

        // 重复 h5awaken（首个无害、第二个为 Story）必须命中并剥离
        val benignB64 = Base64.getEncoder().encodeToString("""{"foo":1}""".toByteArray())
        val dupUri = "bilibili://video/123456?from_spmid=main.share.0.0&h5awaken=$benignB64&h5awaken=$realB64NoPad"
        assertEquals(
            "bilibili://video/123456?from_spmid=main.share.0.0",
            HomeVerticalDetailFeatureInstaller.normalizeVideoRouteUri(dupUri)
        )
    }

    @Test
    fun `isolates fragment from query across all scanners and preserves web av prefix and strict Base58 BV`() {
        // #fragment?key=val 绝不被误解析为 query！
        assertNull(HomeVerticalDetailFeatureInstaller.normalizeVideoRouteUri("bilibili://story#foo?aid=123456"))
        assertEquals(
            "bilibili://video/123456",
            HomeVerticalDetailFeatureInstaller.normalizeVideoRouteUri("bilibili://story/123456#foo?aid=654321&from_spmid=united.player-video-detail.0.0&cid=999")
        )
        assertFalse(
            HomeVerticalDetailRoutePolicy.isPotentialStoryRouterUri("bilibili://video/123456#foo?-Arouter=story")
        )
        assertFalse(
            HomeVerticalDetailRoutePolicy.hasDetailPageVerticalSwitchInQuery("bilibili://story/123456#foo?from_spmid=united.player-video-detail.0.0")
        )

        // Web URL 保留 av 前缀（或 BV）
        assertEquals(
            "https://www.bilibili.com/video/av123456?p=2",
            HomeVerticalDetailFeatureInstaller.normalizeVideoRouteUri(
                "https://www.bilibili.com/video/AV123456?p=2&-Arouter=story&preload_info=dirty"
            )
        )
        assertEquals(
            "https://www.bilibili.com/video/BV1xx411c7mD?p=2",
            HomeVerticalDetailFeatureInstaller.normalizeVideoRouteUri(
                "https://www.bilibili.com/video/BV1xx411c7mD?aid=123456&p=2&-Arouter=story"
            )
        )
        assertEquals(
            "https://m.bilibili.com/video/av123456",
            HomeVerticalDetailFeatureInstaller.normalizeVideoRouteUri(
                "https://m.bilibili.com/video/123456?-Atype=story"
            )
        )

        // 严格 Base58 BV：排除非 Base58 字符（0/O/I/l）及英文词 bvid1234 / bvranking
        assertNull(HomeVerticalDetailFeatureInstaller.normalizeVideoRouteUri("bilibili://story/bvid1234"))
        assertNull(HomeVerticalDetailFeatureInstaller.normalizeVideoRouteUri("bilibili://story/bvranking"))
        assertNull(HomeVerticalDetailFeatureInstaller.normalizeVideoRouteUri("bilibili://story/BV0OIl123456"))
        // 非法 UTF-8 与全角十六进制 %４２ 均安全拒绝
        assertNull(HomeVerticalDetailFeatureInstaller.normalizeVideoRouteUri("bilibili://story/%FF%FE"))
        assertNull(HomeVerticalDetailFeatureInstaller.normalizeVideoRouteUri("bilibili://story/%４２%５６1xx411c7mD"))

        // 重复冲突 cid 被丢弃不误选错误分 P
        val conflictCid = HomeVerticalDetailFeatureInstaller.normalizeVideoRouteUri(
            "bilibili://story/123456?cid=111&cid=222&from_spmid=tm.recommend.0.0"
        )
        assertEquals("bilibili://video/123456?from_spmid=tm.recommend.0.0", conflictCid)

        // 合法多字节中文 search_query（超 3x 编码膨胀）与字面 '+' 均完整保留
        val cjk = "测试竖屏搜索".repeat(40)
        val encodedCjk = java.net.URLEncoder.encode(cjk, "UTF-8")
        val cjkOut = HomeVerticalDetailFeatureInstaller.normalizeVideoRouteUri(
            "bilibili://story/123456?search_query=$encodedCjk"
        )
        assertTrue(cjkOut!!.contains("search_query="))
        assertEquals(
            "bilibili://video/123456?search_query=a%2Bb",
            HomeVerticalDetailFeatureInstaller.normalizeVideoRouteUri("bilibili://story/123456?search_query=a+b")
        )
    }

    @Test
    fun `handles http story, trailing slash, placeholders including bvid=0, and exact IDENTITY_CONFLICT classification`() {
        assertEquals("bilibili://video/123456", HomeVerticalDetailFeatureInstaller.normalizeVideoRouteUri("https://story/123456/"))
        assertEquals("bilibili://video/BV1xx411c7mD", HomeVerticalDetailFeatureInstaller.normalizeVideoRouteUri("http://story/BV1xx411c7mD/"))
        assertEquals("bilibili://video/123456", HomeVerticalDetailFeatureInstaller.normalizeVideoRouteUri("experimental-bilibili://story/av123456?aid=&bvid=0&avid=0"))
        assertEquals("bilibili://video/BV1xx411c7mD", HomeVerticalDetailFeatureInstaller.normalizeVideoRouteUri("bilibili://story/%42%561xx411c7mD?aid=0&bvid="))

        // 同种身份冲突（无论在 URI 内还是 extras 内）精确归因为 IDENTITY_CONFLICT，不被 MALFORMED_ROUTE / NO_IDENTITY 掩盖
        assertEquals(
            HomeVerticalLaunchSkip.IDENTITY_CONFLICT,
            skipReasonOf(
                HomeVerticalActivityLaunchSnapshot(dataUri = "bilibili://story/123?aid=456"),
                HomeVerticalDetailBackend.UNITED
            )
        )
        assertEquals(
            HomeVerticalLaunchSkip.IDENTITY_CONFLICT,
            skipReasonOf(
                HomeVerticalActivityLaunchSnapshot(dataUri = "bilibili://story", aid = "123", avid = "456"),
                HomeVerticalDetailBackend.UNITED
            )
        )
        assertNull(HomeVerticalDetailFeatureInstaller.normalizeVideoRouteUri("https://story.example.com/123456"))
        assertNull(HomeVerticalDetailFeatureInstaller.normalizeVideoRouteUri("bilibili://story/123456/extra"))
    }

    @Test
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

        val result = HomeVerticalDetailFeatureInstaller(enabled = true, points = null).install(environment)
        assertEquals(FeatureInstallResult.Skipped("no-safe-activity-launch-hook-point"), result)
        assertEquals(listOf("home_vertical_detail_status" to "no-safe-activity-launch-hook-point"), statuses)
    }

    @Test
    fun `builds united launch contract without empty placeholders and respects Issue 9 everywhere`() {
        val withCid = planOf(
            HomeVerticalActivityLaunchSnapshot(
                dataUri = "bilibili://story/AV123456789?from_spmid=main.1.0.0&start_progress=33&-Arouter=story",
                componentPackage = "tv.danmaku.bili",
                preloadCid = 987654321L
            ),
            HomeVerticalDetailBackend.UNITED
        ) as HomeVerticalActivityLaunchPlan.United
        assertEquals(123456789L, withCid.aid)
        assertEquals("", withCid.bvid)
        assertEquals(987654321L, withCid.cid)
        assertEquals(
            "bilibili://united_video/123456789?from_spmid=main.1.0.0&aid=123456789&cid=987654321",
            withCid.detailUri
        )

        // buildUnitedDetailUri 同步补写懒解析 cid
        assertEquals(
            "bilibili://united_video/123456789?from_spmid=main.1.0.0&aid=123456789&cid=555",
            HomeVerticalDetailRoutePolicy.buildUnitedDetailUri(
                targetUrl = "bilibili://united_video/123456789",
                fromSpmid = "main.1.0.0",
                aid = 123456789L,
                bvid = "",
                cid = 555L
            )
        )

        // StoryActivity 收到带 -Arouter=story 的 video 路由也能被兜底接管
        val storyActVideo = planOf(
            HomeVerticalActivityLaunchSnapshot(
                dataUri = "bilibili://video/123456?-Arouter=story",
                allowStoryHintVideoRoute = true
            ),
            HomeVerticalDetailBackend.UNITED
        ) as HomeVerticalActivityLaunchPlan.United
        assertEquals(123456L, storyActVideo.aid)

        // Issue #9：超长 URI、重复冲突 from_spmid、IntentHandlerActivity 均精确放行
        val hugePayload = "x".repeat(300_000)
        assertEquals(
            HomeVerticalLaunchSkip.DETAIL_PAGE_VERTICAL_SWITCH,
            skipReasonOf(
                HomeVerticalActivityLaunchSnapshot(
                    dataUri = "bilibili://story/123456?from_spmid=tm.recommend.0.0&from_spmid=united.player-video-detail.0.0&blob=$hugePayload"
                ),
                HomeVerticalDetailBackend.UNITED
            )
        )
        assertNull(
            HomeVerticalDetailRoutePolicy.sanitizeIntentHandlerUri(
                "bilibili://video/123456?from_spmid=united.player-video-detail.0.0&-Arouter=story"
            )
        )
        // 非精确值（如点击埋点名）绝不误放行
        assertFalse(HomeVerticalDetailRoutePolicy.isDetailPageVerticalSwitch("united.player-video-detail.story-back.type.click"))
        assertNotNull(
            planOf(
                HomeVerticalActivityLaunchSnapshot(
                    dataUri = "bilibili://story/123456?from_spmid=united.player-video-detail.story-back.type.click"
                ),
                HomeVerticalDetailBackend.UNITED
            )
        )
    }

    @Test
    fun `IntentHandler sanitizer guards non-video routes and Issue 9 while stripping story extras`() {
        val storyAwaken = Base64.getEncoder()
            .encodeToString("""{"open_app_addition":{"is_story_play":"1"}}""".toByteArray())
        // 非视频深链（bilibili://main/home）带 type=story 绝不误删
        assertFalse(
            HomeVerticalDetailFeatureInstaller.shouldSanitizeIntentHandlerExtras(
                routeUri = "bilibili://main/home",
                fromSpmidExtra = null,
                extraReader = { key -> if (key == "type") "story" else null }
            )
        )
        // Issue #9 详情页主动切竖屏绝不清理
        assertFalse(
            HomeVerticalDetailFeatureInstaller.shouldSanitizeIntentHandlerExtras(
                routeUri = "bilibili://video/123456?-Arouter=story",
                fromSpmidExtra = "united.player-video-detail.0.0",
                extraReader = { key -> if (key == "-arouter") "story" else null }
            )
        )
        // 普通视频深链带 Story h5awaken 正常命中清理
        assertTrue(
            HomeVerticalDetailFeatureInstaller.shouldSanitizeIntentHandlerExtras(
                routeUri = "bilibili://video/123456",
                fromSpmidExtra = "main.share.0.0",
                extraReader = { key -> if (key == "h5awaken") storyAwaken else null }
            )
        )
        // IntentHandler URI 清理同步走白名单，不遗留 preload_info 等脏参数
        assertEquals(
            "bilibili://video/123456?from_spmid=main.share.0.0",
            HomeVerticalDetailRoutePolicy.sanitizeIntentHandlerUri(
                "bilibili://video/AV123456?from_spmid=main.share.0.0&-Arouter=story&preload_info=dirty&window_fullscreen=true"
            )
        )
    }

    private open class DeclaresOnCreate {
        @Suppress("unused", "UNUSED_PARAMETER")
        fun onCreate(savedInstanceState: Bundle?) = Unit
    }

    private class InheritsOnCreate : DeclaresOnCreate()

    @Test
    fun `legacy backend onCreate check, Vertex and StoryTransparentActivity candidate URI, and safe flags`() {
        assertTrue(HomeVerticalDetailFeatureInstaller.declaresOnCreate(DeclaresOnCreate::class.java))
        assertFalse(HomeVerticalDetailFeatureInstaller.declaresOnCreate(InheritsOnCreate::class.java))
        assertEquals(
            "bilibili://story_translucent/98765",
            HomeVerticalDetailFeatureInstaller.resolveCandidateRouteUri(
                dataUri = "bilibili://empty",
                componentClassName = "com.bilibili.video.story.StoryTransparentActivity",
                pureUrlExtra = "bilibili://story_translucent/98765"
            )
        )
        assertEquals(
            Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP,
            HomeVerticalDetailFeatureInstaller.filterSafeNavigationFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS
            )
        )
    }

    @Test
    fun `clean-room BLRouter rebuild avoids hot-path pureUri on normal video, does not hook findRoutes, and blocks DI pollution`() {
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
            hiddenPrefixes = setOf(
                "com.bilibili.ship.theseus.",
                "kntr.base.router.",
                "com.bapis.bilibili.app.distribution.",
                "tv.danmaku.bili.ui.intent."
            )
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

        val installResult = HomeVerticalDetailFeatureInstaller(enabled = true, points = null).install(environment)
        assertTrue(installResult is FeatureInstallResult.Installed)
        assertTrue((installResult as FeatureInstallResult.Installed).complete)
        assertTrue("home.vertical.blrouter.newCall" in registrar.hooks)
        // 严禁 Hook 只读探测入口 BLRouter.findRoutes
        assertFalse("home.vertical.blrouter.findRoutes" in registrar.hooks)

        val builderCls = loader.loadClass("com.bilibili.lib.blrouter.RouteRequest\$Builder")
        val rrCls = loader.loadClass("com.bilibili.lib.blrouter.RouteRequest")
        val newBuilder = builderCls.getConstructor(String::class.java)
        val build = builderCls.getMethod("build")
        val setFlags = builderCls.getMethod("setFlags", Int::class.javaPrimitiveType)
        val setRequestCode = builderCls.getMethod("setRequestCode", Int::class.javaPrimitiveType)
        val putAttrForTest = builderCls.getMethod("putAttrForTest", String::class.java, String::class.java)
        val setForwardForTest = builderCls.getMethod("setForwardForTest", rrCls)
        val builderExtras = builderCls.getMethod("getExtras")
        val builderProps = builderCls.getMethod("getProps")
        val putStr = loader.loadClass("com.bilibili.lib.blrouter.MutableBundleLike")
            .getMethod("put", String::class.java, String::class.java)
        val getTargetUri = rrCls.getMethod("getTargetUri")
        val getPureUriCalls = rrCls.getMethod("getPureUriCallCount")
        val getBundleGetCalls = loader.loadClass("com.bilibili.lib.blrouter.BundleLike")
            .getMethod("getGetCallCount")
        val getAttrs = rrCls.getMethod("getAttributes")
        val getAttr = loader.loadClass("com.bilibili.lib.blrouter.AttributeContainer")
            .getMethod("getAttribute", String::class.java)
        val isAttrEmpty = loader.loadClass("com.bilibili.lib.blrouter.AttributeContainer")
            .getMethod("isEmpty")
        val getExtras = rrCls.getMethod("getExtras")
        val getProps = rrCls.getMethod("getProps")
        val isPropsEmpty = loader.loadClass("com.bilibili.lib.blrouter.BundleLike")
            .getMethod("isEmpty")
        val getExtraStr = loader.loadClass("com.bilibili.lib.blrouter.BundleLike")
            .getMethod("get", String::class.java)
        val getFlags = rrCls.getMethod("getFlags")
        val getRequestCode = rrCls.getMethod("getRequestCode")
        val getForward = rrCls.getMethod("getForward")

        // 1. 热路径回归验证：普通 bilibili://video/{id}?from_spmid=main.history.0.0 绝不调 getPureUri() 且至多 1 次 bundleGet(h5awaken)
        val reqNormalVideo = build.invoke(
            newBuilder.newInstance("bilibili://video/123456?from_spmid=main.history.0.0&trackid=t1")
        )
        assertEquals(
            reqNormalVideo,
            registrar.invoke(
                "home.vertical.blrouter.newCall",
                args = arrayOf<Any?>(reqNormalVideo, null, null, null, false),
                original = { it[0] }
            )
        )
        assertEquals(0, getPureUriCalls.invoke(reqNormalVideo))
        assertEquals(1, getBundleGetCalls.invoke(getExtras.invoke(reqNormalVideo)))

        // 2. Story 路由洁净白名单重建（阻断 9.13 BusinessScopeDriverImpl DI 污染与空串 aid/bvid）
        val storyAwaken = Base64.getEncoder()
            .encodeToString("bilibili://video/778899?open_app_addition=%7B%22is_story_play%22%3A%221%22%7D".toByteArray())
        val b1 = newBuilder.newInstance(
            "bilibili://story/AV778899?from_spmid=tm.recommend.0.0&cid=5566&start_progress=18" +
                "&preload_info=%7B%22aid%22%3A778899%7D&player_preload=tok&player_shared_id=shared-99" +
                "&story_item=%7B%7D&h5awaken=$storyAwaken"
        )
        putAttrForTest.invoke(b1, "Router", "story")
        val b1Extras = builderExtras.invoke(b1)
        putStr.invoke(b1Extras, "aid", "")
        putStr.invoke(b1Extras, "bvid", "")
        putStr.invoke(b1Extras, "fullscreen_mode", "1")
        putStr.invoke(b1Extras, "window_fullscreen", "true")
        putStr.invoke(b1Extras, "__compat_prop_in_extras_", "dirty")
        putStr.invoke(builderProps.invoke(b1), "story_prop", "leak")
        setFlags.invoke(b1, Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS)
        setRequestCode.invoke(b1, 42)
        setForwardForTest.invoke(b1, build.invoke(newBuilder.newInstance("bilibili://story/999999")))
        val req1 = build.invoke(b1)

        val rebuilt = registrar.invoke(
            "home.vertical.blrouter.newCall",
            args = arrayOf<Any?>(req1, null, null, null, false),
            original = { it[0] }
        )!!
        assertEquals("bilibili://video/778899", getTargetUri.invoke(rebuilt)?.toString())
        assertEquals("778899", getExtraStr.invoke(getExtras.invoke(rebuilt), "aid"))
        assertNull(getExtraStr.invoke(getExtras.invoke(rebuilt), "bvid"))
        assertEquals("7", getExtraStr.invoke(getExtras.invoke(rebuilt), "from"))
        assertEquals("tm.recommend.0.0", getExtraStr.invoke(getExtras.invoke(rebuilt), "from_spmid"))
        assertEquals("5566", getExtraStr.invoke(getExtras.invoke(rebuilt), "cid"))
        assertEquals("18", getExtraStr.invoke(getExtras.invoke(rebuilt), "start_progress"))
        assertEquals(Intent.FLAG_ACTIVITY_NEW_TASK, getFlags.invoke(rebuilt))
        assertEquals(42, getRequestCode.invoke(rebuilt))
        for (forbidden in listOf("preload_info", "player_preload", "player_shared_id", "story_item", "h5awaken", "fullscreen_mode", "window_fullscreen", "__compat_prop_in_extras_")) {
            assertNull("Pollution $forbidden must not leak", getExtraStr.invoke(getExtras.invoke(rebuilt), forbidden))
        }
        assertEquals(true, isPropsEmpty.invoke(getProps.invoke(rebuilt)))
        assertNull(getForward.invoke(rebuilt))
        assertEquals(true, isAttrEmpty.invoke(getAttrs.invoke(rebuilt)))

        // 3. 普通 bilibili://video/{id} 带多值 h5awaken（首个无害、第二个为真实 percent-encoded Story）也能命中并清洗
        val benignAwaken = Base64.getEncoder().encodeToString("""{"foo":1}""".toByteArray())
        val bAwaken = newBuilder.newInstance(
            "bilibili://video/AV445566?from_spmid=main.share.0.0&h5awaken=$benignAwaken&h5awaken=$storyAwaken&preload_info=dirty"
        )
        putAttrForTest.invoke(bAwaken, "custom", "keep")
        putAttrForTest.invoke(bAwaken, "router", "story_translucent")
        val reqAwaken = build.invoke(bAwaken)
        val rebuiltAwaken = registrar.invoke(
            "home.vertical.blrouter.newCall",
            args = arrayOf<Any?>(reqAwaken, null, null, null, false),
            original = { it[0] }
        )!!
        assertEquals("bilibili://video/445566", getTargetUri.invoke(rebuiltAwaken)?.toString())
        assertNull(getExtraStr.invoke(getExtras.invoke(rebuiltAwaken), "h5awaken"))
        assertNull(getExtraStr.invoke(getExtras.invoke(rebuiltAwaken), "preload_info"))
        assertEquals("keep", getAttr.invoke(getAttrs.invoke(rebuiltAwaken), "custom"))
        assertNull(getAttr.invoke(getAttrs.invoke(rebuiltAwaken), "router"))

        // 4. Issue #9 详情页主动切竖屏精确放行
        stages.clear()
        val reqSwitch = build.invoke(
            newBuilder.newInstance("bilibili://story/778899?from_spmid=united.player-video-detail.0.0")
        )
        assertEquals(
            reqSwitch,
            registrar.invoke(
                "home.vertical.blrouter.newCall",
                args = arrayOf<Any?>(reqSwitch, null, null, null, false),
                original = { it[0] }
            )
        )
        assertTrue(stages.isEmpty())
    }

    @Test
    fun `BRouter launch probes kntr-base-router registration preferring experimental-bilibili and failing open on UnregisteredTarget`() {
        val base = javaClass.classLoader!!

        fun runCase(includeUrisKt: Boolean, routerTemplate: Class<*>, expectedStoryRewrite: String, expectFailOpen: Boolean = false) {
            val map = linkedMapOf<String, Class<*>>(
                "kntr.base.router.Router" to routerTemplate,
                "kntr.base.router.target.UnregisteredTarget" to FakeUnregisteredTarget::class.java,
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
                hiddenPrefixes = setOf(
                    "com.bilibili.ship.theseus.",
                    "com.bilibili.lib.blrouter.",
                    "com.bapis.bilibili.app.distribution.",
                    "tv.danmaku.bili.ui.intent.",
                    "kntr.common.router."
                )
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
            assertTrue(result is FeatureInstallResult.Installed)
            assertTrue((result as FeatureInstallResult.Installed).complete)
            assertTrue("home.vertical.brouter.launch" in registrar.hooks)
            assertFalse("home.vertical.brouter.find" in registrar.hooks)

            val uriCls = loader.loadClass("com.bilibili.lib.brouter.uri.Uri")
            val newUri = uriCls.getConstructor(String::class.java)
            val routerObj = loader.loadClass("kntr.base.router.Router").getConstructor().newInstance()
            fun invokeLaunch(raw: String): String = registrar.invoke(
                "home.vertical.brouter.launch",
                receiver = routerObj,
                args = arrayOf<Any?>(newUri.newInstance(raw)),
                original = { it[0] }
            )!!.toString()

            val dirtyInput = "experimental-bilibili://story/AV123456?from_spmid=tm.recommend.0.0&cid=777" +
                "&preload_info=dirty&player_preload=dirty&h5awaken=dirty#oldfrag?x=1"
            if (expectFailOpen) {
                assertEquals(dirtyInput, invokeLaunch(dirtyInput))
            } else {
                assertEquals(expectedStoryRewrite, invokeLaunch(dirtyInput))
                // video 根带 -Arouter=story + 污染参数同样彻底白名单清洗
                assertEquals(
                    expectedStoryRewrite.substringBefore('?') + "?from_spmid=tm.recommend.0.0",
                    invokeLaunch(
                        "bilibili://video/AV123456?from_spmid=tm.recommend.0.0&-Arouter=story&preload_info=dirty&story_item=1#stale"
                    )
                )
            }
            val switchUri = "experimental-bilibili://story/123456?from_spmid=united.player-video-detail.0.0"
            assertEquals(switchUri, invokeLaunch(switchUri))
        }

        // 1. 9.17–9.19.4+ theseus2：仅 experimental-bilibili://video 注册 → 必须命中 experimental-bilibili://video（绝不死链！）
        runCase(
            includeUrisKt = true,
            routerTemplate = FakeTheseus2BRouter::class.java,
            expectedStoryRewrite = "experimental-bilibili://video/123456?from_spmid=tm.recommend.0.0&cid=777"
        )
        runCase(
            includeUrisKt = false,
            routerTemplate = FakeTheseus2BRouter::class.java,
            expectedStoryRewrite = "experimental-bilibili://video/123456?from_spmid=tm.recommend.0.0&cid=777"
        )
        // 2. 若某宿主仅注册 bilibili://video → 回退 bilibili://video
        runCase(
            includeUrisKt = true,
            routerTemplate = FakeNativeOnlyBRouter::class.java,
            expectedStoryRewrite = "bilibili://video/123456?from_spmid=tm.recommend.0.0&cid=777"
        )
        // 3. 若两者在 kntr-base-router 均未注册（返回 UnregisteredTarget）→ fail-open 绝不产出死链！
        runCase(
            includeUrisKt = true,
            routerTemplate = FakeUnregisteredBRouter::class.java,
            expectedStoryRewrite = "",
            expectFailOpen = true
        )
    }

    @Test
    fun `PlayConfig suppresses auto story without false-positive evidence, and KPlayConfig preserves manual vertical button on theseus2`() {
        fun runPlayConfigCase(hasTheseus2StoryEntrance: Boolean) {
            val base = javaClass.classLoader!!
            val map = linkedMapOf<String, Class<*>>(
                "com.bilibili.lib.blrouter.BLRouter" to FakeBLRouter::class.java,
                "com.bilibili.lib.blrouter.RouteRequest" to FakeRouteRequest::class.java,
                "com.bilibili.lib.blrouter.RouteRequest\$Builder" to FakeRouteRequestBuilder::class.java,
                "com.bilibili.lib.blrouter.AttributeContainer" to FakeAttributeContainer::class.java,
                "com.bilibili.lib.blrouter.BundleLike" to FakeBundleLike::class.java,
                "com.bilibili.lib.blrouter.MutableBundleLike" to FakeMutableBundleLike::class.java,
                "com.bapis.bilibili.app.distribution.BoolValue" to FakeBoolValue::class.java,
                "com.bapis.bilibili.app.distribution.setting.play.PlayConfig" to FakePlayConfig::class.java,
                "com.bapis.bilibili.app.distribution.KBoolValue" to FakeKBoolValue::class.java,
                "com.bapis.bilibili.app.distribution.setting.play.KPlayConfig" to FakeKPlayConfig::class.java,
                "tv.danmaku.bili.ui.intent.IntentHandlerActivity" to FakeIntentHandlerActivity::class.java
            )
            if (hasTheseus2StoryEntrance) {
                map["com.bilibili.ship.theseus2.united.page.story.StoryEntranceService"] = FakeTheseus2StoryEntrance::class.java
            }
            val replacements = map.entries.associate { (target, tpl) ->
                tpl.name.replace('.', '/') to target.replace('.', '/')
            }
            val loader = TestRenamingClassLoader(
                parent = base,
                templates = map,
                replacements = replacements,
                hiddenPrefixes = setOf("com.bilibili.ship.theseus.", "kntr.base.router.")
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
            assertTrue((result as FeatureInstallResult.Installed).complete)
            assertTrue("home.vertical.intent_handler_sanitizer" in registrar.hooks)
            assertTrue("home.vertical.k_play_config.getLandscapeAutoStory" in registrar.hooks)
            if (hasTheseus2StoryEntrance) {
                // theseus2 下绝不 Hook KPlayConfig.getShouldAutoStory，确保手动“竖屏”按钮不被隐藏（Issue #9）
                assertFalse("home.vertical.k_play_config.getShouldAutoStory" in registrar.hooks)
            } else {
                assertTrue("home.vertical.k_play_config.getShouldAutoStory" in registrar.hooks)
            }
            val kResult = registrar.invoke(
                "home.vertical.k_play_config.getLandscapeAutoStory",
                args = emptyArray(),
                original = { null }
            )!!
            val getValue = loader.loadClass("com.bapis.bilibili.app.distribution.KBoolValue").getMethod("getValue")
            assertEquals(false, getValue.invoke(kResult))
            assertEquals(listOf(FeatureRuntimeStage.ADAPTED), stages)
        }

        runPlayConfigCase(hasTheseus2StoryEntrance = false)
        runPlayConfigCase(hasTheseus2StoryEntrance = true)
    }

    @Test
    fun `keeps broken BLRouter and missing activity boundary in expected denominator`() {
        val base = javaClass.classLoader!!
        val map = mapOf(
            "com.bilibili.lib.blrouter.BLRouter" to BrokenBLRouter::class.java,
            "kntr.base.router.Router" to FakeTheseus2BRouter::class.java,
            "kntr.base.router.target.UnregisteredTarget" to FakeUnregisteredTarget::class.java,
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
            hiddenPrefixes = setOf(
                "com.bapis.bilibili.app.distribution.",
                "tv.danmaku.bili.ui.intent."
            )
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
        val installed = result as FeatureInstallResult.Installed
        assertFalse(installed.complete)
        assertEquals("partial:1/3", statuses.single().second)
    }

    // ---- 逼近真实宿主 8.84–9.19.4 语义的 Fake 类 ----

    class BrokenBLRouter

    class FakeTheseus2StoryEntrance

    class FakeUnregisteredTarget

    class FakeAttributeContainer(val map: LinkedHashMap<String, String> = linkedMapOf()) {
        fun getAttribute(key: String): String? = map[key]
        fun isEmpty(): Boolean = map.isEmpty()
        fun getKeySet(): Set<String> = map.keys
    }

    open class FakeBundleLike(val map: LinkedHashMap<String, Any?> = linkedMapOf()) {
        private var getCalls = 0
        fun get(key: String): String? {
            getCalls += 1
            return map[key] as? String
        }
        fun getGetCallCount(): Int = getCalls
        fun getBundle(key: String): Bundle? = map[key] as? Bundle
        fun isEmpty(): Boolean = map.isEmpty()
        fun keySet(): Set<String> = map.keys
        fun toBundle(): Bundle? = null
    }

    class FakeMutableBundleLike(map: LinkedHashMap<String, Any?> = linkedMapOf()) : FakeBundleLike(map) {
        fun put(key: String, value: String): FakeMutableBundleLike {
            map[key] = value
            return this
        }

        fun put(key: String, value: Bundle): FakeMutableBundleLike {
            map[key] = value
            return this
        }

        fun remove(key: String): FakeMutableBundleLike {
            map.remove(key)
            return this
        }
    }

    class FakeRouteRequest(
        private val pureUri: String,
        private val attrs: FakeAttributeContainer = FakeAttributeContainer(),
        private val extras: FakeBundleLike = FakeBundleLike(),
        private val props: FakeBundleLike = FakeBundleLike(),
        private val flags: Int = 0,
        private val requestCode: Int = -1,
        private val forward: FakeRouteRequest? = null
    ) {
        private var pureUriCalls = 0
        fun getTargetUri(): Any = pureUri.substringBefore('?').substringBefore('#')
        fun getPureUri(): Any {
            pureUriCalls += 1
            return pureUri
        }
        fun getPureUriCallCount(): Int = pureUriCalls
        fun getAttributes(): FakeAttributeContainer = attrs
        fun getExtras(): FakeBundleLike = extras
        fun getProps(): FakeBundleLike = props
        fun getFlags(): Int = flags
        fun getRequestCode(): Int = requestCode
        fun getForward(): FakeRouteRequest? = forward
    }

    class FakeRouteRequestBuilder(private val uri: String) {
        private val attrs = FakeAttributeContainer()
        private val extras = FakeMutableBundleLike()
        private val props = FakeMutableBundleLike()
        private var flags: Int = 0
        private var requestCode: Int = -1
        private var forward: FakeRouteRequest? = null

        init {
            val queryStart = uri.indexOf('?')
            if (queryStart >= 0) {
                val query = uri.substring(queryStart + 1).substringBefore('#')
                query.split('&').forEach { pair ->
                    val eq = pair.indexOf('=')
                    if (eq <= 0) return@forEach
                    val k = pair.substring(0, eq)
                    val v = pair.substring(eq + 1)
                    if (k.startsWith("-A", ignoreCase = true) && k.length > 2) {
                        attrs.map[k.substring(2)] = v
                    } else if (k !in extras.map) {
                        // 模拟真实 DefaultMultiMap.b(k) 返回首个值
                        extras.put(k, v)
                    }
                }
            }
        }

        fun putAttrForTest(key: String, value: String) { attrs.map[key] = value }
        fun setForwardForTest(req: FakeRouteRequest?) { forward = req }
        fun getExtras(): FakeMutableBundleLike = extras
        fun getProps(): FakeMutableBundleLike = props
        fun setFlags(value: Int) { flags = value }
        fun setRequestCode(value: Int) { requestCode = value }
        fun build(): FakeRouteRequest = FakeRouteRequest(
            pureUri = uri,
            attrs = attrs,
            extras = extras,
            props = props,
            flags = flags,
            requestCode = requestCode,
            forward = forward
        )
    }

    object FakeBLRouter {
        @JvmStatic
        @Suppress("UNUSED_PARAMETER")
        fun newCall(
            request: FakeRouteRequest,
            context: Any?,
            fragment: Any?,
            mode: Any?,
            onlyRoute: Boolean
        ): Any = request

        @JvmStatic
        fun findRoutes(request: FakeRouteRequest): Any = request
    }

    class FakeBRouterUri(private val raw: String) {
        fun buildUpon(): FakeBRouterUriBuilder = FakeBRouterUriBuilder(raw)
        override fun toString(): String = raw
    }

    class FakeBRouterUriBuilder(initialRaw: String = "") {
        private var scheme: String = initialRaw.substringBefore("://", "")
        private var authority: String = ""
        private var encodedPath: String = ""
        private var encodedQuery: String? = null
        private var encodedFragment: String? = null

        init {
            val schemeEnd = initialRaw.indexOf("://")
            if (schemeEnd > 0) {
                val afterScheme = initialRaw.substring(schemeEnd + 3)
                val fragIdx = afterScheme.indexOf('#')
                val noFrag = if (fragIdx >= 0) {
                    encodedFragment = afterScheme.substring(fragIdx + 1)
                    afterScheme.substring(0, fragIdx)
                } else {
                    afterScheme
                }
                val qIdx = noFrag.indexOf('?')
                val pathPart = if (qIdx >= 0) {
                    encodedQuery = noFrag.substring(qIdx + 1)
                    noFrag.substring(0, qIdx)
                } else {
                    noFrag
                }
                val slashIdx = pathPart.indexOf('/')
                if (slashIdx >= 0) {
                    authority = pathPart.substring(0, slashIdx)
                    encodedPath = pathPart.substring(slashIdx)
                } else {
                    authority = pathPart
                }
            }
        }

        fun scheme(value: String): FakeBRouterUriBuilder { scheme = value; return this }
        fun encodedAuthority(value: String): FakeBRouterUriBuilder { authority = value; return this }
        fun encodedPath(value: String): FakeBRouterUriBuilder { encodedPath = value; return this }
        fun clearQuery(): FakeBRouterUriBuilder { encodedQuery = null; return this }
        fun encodedQuery(value: String): FakeBRouterUriBuilder { encodedQuery = value; return this }
        fun encodedFragment(value: String?): FakeBRouterUriBuilder { encodedFragment = value; return this }

        fun build(): FakeBRouterUri = FakeBRouterUri(
            buildString {
                append(scheme).append("://").append(authority).append(encodedPath)
                encodedQuery?.takeIf(String::isNotEmpty)?.let { append('?').append(it) }
                encodedFragment?.takeIf(String::isNotEmpty)?.let { append('#').append(it) }
            }
        )
    }

    object FakeUrisKt {
        @JvmStatic
        fun toUri(raw: String): FakeBRouterUri = FakeBRouterUri(raw)
    }

    /** 模拟真实 9.17–9.19.4+ theseus2：仅注册 experimental-bilibili://video，未注册 bilibili://video。 */
    class FakeTheseus2BRouter {
        fun launch(uri: FakeBRouterUri): Any = uri
        fun find(uri: FakeBRouterUri): Any =
            if (uri.toString().startsWith("experimental-bilibili://video/")) "RegisteredTheseus2Target"
            else FakeUnregisteredTarget()
    }

    /** 模拟仅注册 bilibili://video 的路由器。 */
    class FakeNativeOnlyBRouter {
        fun launch(uri: FakeBRouterUri): Any = uri
        fun find(uri: FakeBRouterUri): Any =
            if (uri.toString().startsWith("bilibili://video/")) "RegisteredNativeTarget"
            else FakeUnregisteredTarget()
    }

    /** 模拟 kntr-base-router 均未注册视频路由的旧宿主。 */
    class FakeUnregisteredBRouter {
        fun launch(uri: FakeBRouterUri): Any = uri
        @Suppress("UNUSED_PARAMETER")
        fun find(uri: FakeBRouterUri): Any = FakeUnregisteredTarget()
    }

    class FakeBoolValue private constructor() {
        companion object {
            private val DEFAULT = FakeBoolValue()
            @JvmStatic
            fun getDefaultInstance(): FakeBoolValue = DEFAULT
        }
    }

    class FakePlayConfig {
        fun getLandscapeAutoStory(): FakeBoolValue = FakeBoolValue.getDefaultInstance()
        fun getShouldAutoStory(): FakeBoolValue = FakeBoolValue.getDefaultInstance()
    }

    class FakeKBoolValue(private val value: Boolean = false) {
        fun getValue(): Boolean = value
    }

    class FakeKPlayConfig {
        fun getLandscapeAutoStory(): FakeKBoolValue = FakeKBoolValue(true)
        fun getShouldAutoStory(): FakeKBoolValue = FakeKBoolValue(true)
    }

    class FakeIntentHandlerActivity : Activity() {
        override fun onCreate(savedInstanceState: Bundle?) {
            super.onCreate(savedInstanceState)
        }
    }

    private fun planOf(
        snapshot: HomeVerticalActivityLaunchSnapshot,
        backend: HomeVerticalDetailBackend
    ): HomeVerticalActivityLaunchPlan? =
        (HomeVerticalDetailRoutePolicy.planActivityLaunch(snapshot, backend)
            as? HomeVerticalActivityLaunchOutcome.Planned)?.plan

    private fun skipReasonOf(
        snapshot: HomeVerticalActivityLaunchSnapshot,
        backend: HomeVerticalDetailBackend
    ): HomeVerticalLaunchSkip? =
        (HomeVerticalDetailRoutePolicy.planActivityLaunch(snapshot, backend)
            as? HomeVerticalActivityLaunchOutcome.Skipped)?.reason
}

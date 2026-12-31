// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature

import com.Bilibili_Innocent_Lab.xposedmodule.hook.HookPointRegistry
import com.Bilibili_Innocent_Lab.xposedmodule.hook.VersionAdapter
import com.Bilibili_Innocent_Lab.xposedmodule.hook.modern.HookExceptionPolicy
import com.Bilibili_Innocent_Lab.xposedmodule.hook.modern.ModernMemberHookCreator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Issue #62 行为单测：开启竖屏流购物（及各类 Story 内容）过滤后，主动点开的目标竖屏稿件
 * 必须在响应与播放器双边界受到精确保护，避免宿主提示“视频不见了”并换播；
 * 同时后续推荐流、续页、无目标根流与真失效稿件保持原有净化行为。
 */
class StoryPurifyTargetProtectionTest {

    class FakeStoryItem(
        private val aid: Long = 0L,
        private val cid: Long = 0L,
        private val bvid: String? = null,
        private val roomId: Long = 0L,
        private val param: String? = null,
        private val cartInfo: Any? = null,
        private val ad: Boolean = false,
        private val live: Boolean = false,
        private val music: Boolean = false,
        private val course: Boolean = false
    ) {
        fun getAid(): Long = aid
        fun getCid(): Long = cid
        fun getBvid(): String? = bvid
        fun getRoomId(): Long = roomId
        fun getParam(): String? = param
        fun getCartIconInfo(): Any? = cartInfo
        fun isAd(): Boolean = ad
        fun isLive(): Boolean = live
        fun isMusic(): Boolean = music
        fun isCheese(): Boolean = course
    }

    class FakeStoryResponse(private val items: List<FakeStoryItem>) {
        fun getItems(): List<FakeStoryItem> = items
    }

    class FakeStoryPager {
        var lastReceived: List<FakeStoryItem> = emptyList()
        fun setItems(items: List<FakeStoryItem>) {
            lastReceived = items
        }
    }

    private fun points(): VersionAdapter.StoryFeedPoints = VersionAdapter.StoryFeedPoints(
        responseItemGetters = listOf(
            VersionAdapter.HookPoint(FakeStoryResponse::class.java.name, "getItems", emptyList())
        ),
        pagerListMethods = listOf(
            VersionAdapter.HookPoint(FakeStoryPager::class.java.name, "setItems", listOf(List::class.java.name))
        ),
        adGetter = VersionAdapter.HookPoint(FakeStoryItem::class.java.name, "isAd", emptyList()),
        liveGetter = VersionAdapter.HookPoint(FakeStoryItem::class.java.name, "isLive", emptyList()),
        gameGetter = null,
        bangumiGetter = null,
        courseGetter = VersionAdapter.HookPoint(FakeStoryItem::class.java.name, "isCheese", emptyList()),
        musicGetter = VersionAdapter.HookPoint(FakeStoryItem::class.java.name, "isMusic", emptyList()),
        cartInfoGetter = VersionAdapter.HookPoint(FakeStoryItem::class.java.name, "getCartIconInfo", emptyList())
    )

    private fun newRecordingEnv(): Pair<PlayerPortTestRegistrar, HookEnvironment> {
        val recorded = PlayerPortTestRegistrar()
        val registrar = object : HookRegistrar by recorded {
            override fun adapted(
                id: String,
                point: VersionAdapter.HookPoint,
                exceptionPolicy: HookExceptionPolicy,
                block: ModernMemberHookCreator.() -> Unit
            ) {
                recorded.exact(
                    id,
                    Class.forName(point.className),
                    point.methodName,
                    *point.paramClassNames.orEmpty().map { Class.forName(it) }.toTypedArray(),
                    block = block
                )
            }
        }
        val env = HookEnvironment(
            processName = "tv.danmaku.bili",
            classLoader = javaClass.classLoader,
            hookPoints = HookPointRegistry(javaClass.classLoader),
            registrar = registrar,
            logInfo = { _, _ -> },
            logError = { _, _ -> },
            reportStatus = { _, _ -> }
        )
        return recorded to env
    }

    @Test
    fun `parses explicit story target across deep links pure urls extras preload and ignores root tab`() {
        // Issue #62 真实复现样本深链
        val issue62 = StoryOpenedTarget.fromSignals(
            dataUri = "bilibili://story/117750756349959?cid=44283792188&avid=117750756349959"
        )
        assertEquals(StoryOpenedTarget(aid = 117750756349959L, cid = 44283792188L), issue62)

        // 透明页 BV 号路由 + experimental 协议
        val translucentBv = StoryOpenedTarget.fromSignals(
            pureUrl = "experimental-bilibili://story_translucent/BV1xx411c7mD?cid=998877"
        )
        assertEquals(StoryOpenedTarget(bvid = "BV1xx411c7mD", cid = 998877L), translucentBv)

        // 非视频 ID 子路径查询参数（/feed?aid=... / /live?room_id=...）
        val feedQuery = StoryOpenedTarget.fromSignals(
            dataUri = "bilibili://story/feed?aid=987654321&cid=12345"
        )
        assertEquals(StoryOpenedTarget(aid = 987654321L, cid = 12345L), feedQuery)

        val liveQuery = StoryOpenedTarget.fromSignals(
            dataUri = "bilibili://story/live?room_id=778899"
        )
        assertEquals(StoryOpenedTarget(roomId = 778899L), liveQuery)

        // player_preload JSON 与纯 extra 回退
        val preloadOnly = StoryOpenedTarget.fromSignals(
            playerPreloadExtra = """{"aid":556677,"cid":889900}"""
        )
        assertEquals(StoryOpenedTarget(aid = 556677L, cid = 889900L), preloadOnly)

        // 无目标 Story 根页或 0 占位必须返回 null，绝不误放行泛推荐流
        assertNull(StoryOpenedTarget.fromSignals(dataUri = "bilibili://story"))
        assertNull(StoryOpenedTarget.fromSignals(dataUri = "bilibili://story/", aidExtra = 0L, avidExtra = "0"))

        // 跨代矩阵（8.84–9.26）确认的三类 Story Activity 家族均受识别，普通页面不误判
        assertTrue(StoryOpenedTarget.isTrackedStoryActivity("com.bilibili.video.story.StoryVideoActivity", null))
        assertTrue(StoryOpenedTarget.isTrackedStoryActivity("com.bilibili.video.story.StoryTransparentActivity", null))
        assertTrue(StoryOpenedTarget.isTrackedStoryActivity("kntr.common.compose.launcher.StoryVideoCmpActivity", null))
        assertFalse(StoryOpenedTarget.isTrackedStoryActivity("tv.danmaku.bili.MainActivityV2", null))
    }

    @Test
    fun `protects opened shopping story video across response and pager while filtering recommendations and continuation`() {
        val (recorded, env) = newRecordingEnv()
        val store = StoryOpenedTargetSessionStore()
        val installer = StoryPurifyFeatureInstaller(
            removeAds = true,
            removeLive = true,
            removeGames = false,
            removeBangumi = false,
            removeCourses = true,
            removeShortDrama = false,
            removeShopping = true,
            removeMovies = false,
            removeDocumentaries = false,
            removeTv = false,
            removeVariety = false,
            removeMusic = true,
            points = points(),
            targetStore = store
        )
        val installed = installer.install(env)
        assertTrue(installed is FeatureInstallResult.Installed && installed.complete)

        // 模拟用户主动点开 Issue #62 的带购物入口竖屏稿件
        val storyActivityToken = Any()
        val target = StoryOpenedTarget.fromSignals(
            dataUri = "bilibili://story/117750756349959?cid=44283792188&avid=117750756349959"
        )
        assertNotNull(target)
        store.onStoryLaunch(storyActivityToken, target)

        val openedShopping = FakeStoryItem(aid = 117750756349959L, cid = 44283792188L, cartInfo = Any())
        val recShopping = FakeStoryItem(aid = 222L, cid = 2220L, cartInfo = Any())
        val recNormal = FakeStoryItem(aid = 333L, cid = 3330L)
        val recMusic = FakeStoryItem(aid = 444L, music = true)

        // 1. 首刷响应边界：目标购物稿件保留在首位，后续推荐流里的购物/音乐仍被过滤
        val initialList = listOf(openedShopping, recShopping, recNormal, recMusic)
        val responseFiltered = recorded.invoke("story.response.0", FakeStoryResponse(initialList)) {
            initialList
        } as List<*>
        assertEquals(listOf(openedShopping, recNormal), responseFiltered)

        // 2. 播放器列表边界：与响应边界一致，不会二次误杀目标稿件
        val pager = FakeStoryPager()
        val pagerArgs = arrayOf<Any?>(listOf(openedShopping, recShopping, recNormal))
        recorded.invoke("story.pager.0", pager, pagerArgs) { invokedArgs ->
            @Suppress("UNCHECKED_CAST")
            pager.setItems(invokedArgs[0] as List<FakeStoryItem>)
        }
        assertEquals(listOf(openedShopping, recNormal), pager.lastReceived)
        assertTrue(
            "应同时安装 Story 目标追踪辅助生命周期钩子",
            recorded.hooks.keys.containsAll(
                listOf("story.target.create", "story.target.new_intent", "story.target.resume", "story.target.destroy")
            )
        )

        // 3. 续页（下滑加载更多）：续页里的购物/课程条目照常全部过滤
        val moreShopping = FakeStoryItem(aid = 555L, cartInfo = Any())
        val moreCourse = FakeStoryItem(aid = 666L, course = true)
        val moreNormal = FakeStoryItem(aid = 777L)
        val moreList = listOf(moreShopping, moreCourse, moreNormal)
        val moreFiltered = recorded.invoke("story.response.0", FakeStoryResponse(moreList)) {
            moreList
        } as List<*>
        assertEquals(listOf(moreNormal), moreFiltered)

        // 4. 真正失效/已删稿件（服务端未返回 117750756349959）：不误保护替代首位里的购物条，交由宿主正常提示
        val missingTargetResponse = listOf(recShopping, recNormal)
        val missingFiltered = recorded.invoke("story.response.0", FakeStoryResponse(missingTargetResponse)) {
            missingTargetResponse
        } as List<*>
        assertEquals(listOf(recNormal), missingFiltered)
    }

    @Test
    fun `nested story sessions and memo rules stay isolated without leaking protection after destroy`() {
        val (recorded, env) = newRecordingEnv()
        val store = StoryOpenedTargetSessionStore()
        StoryPurifyFeatureInstaller(
            removeAds = false,
            removeLive = true,
            removeGames = false,
            removeBangumi = false,
            removeCourses = false,
            removeShortDrama = false,
            removeShopping = true,
            removeMovies = false,
            removeDocumentaries = false,
            removeTv = false,
            removeVariety = false,
            removeMusic = false,
            points = points(),
            targetStore = store
        ).install(env)

        val itemA = FakeStoryItem(aid = 111L, cartInfo = Any())
        val itemB = FakeStoryItem(aid = 222L, cartInfo = Any())
        val itemLiveC = FakeStoryItem(roomId = 8888L, live = true)
        val itemNormal = FakeStoryItem(aid = 333L)
        // 使用同一个 List 实例验证 FilteredListMemo 随活跃目标切换自动失效，绝不串用旧缓存。
        val sharedList = listOf(itemA, itemB, itemLiveC, itemNormal)

        // 无目标（如泛 Story Tab）：全部过滤
        assertEquals(
            listOf(itemNormal),
            recorded.invoke("story.response.0", FakeStoryResponse(sharedList)) { sharedList }
        )

        // 打开 Story A（aid=111）
        val actA = Any()
        store.onStoryLaunch(actA, StoryOpenedTarget(aid = 111L))
        assertEquals(
            listOf(itemA, itemNormal),
            recorded.invoke("story.response.0", FakeStoryResponse(sharedList)) { sharedList }
        )

        // 叠开 Story B（aid=222）：A 不再被保护，B 被保护
        val actB = Any()
        store.onStoryLaunch(actB, StoryOpenedTarget(aid = 222L))
        assertEquals(
            listOf(itemB, itemNormal),
            recorded.invoke("story.response.0", FakeStoryResponse(sharedList)) { sharedList }
        )

        // 叠开 Story C（主动点开竖屏直播间 roomId=8888）
        val actC = Any()
        store.onStoryLaunch(actC, StoryOpenedTarget(roomId = 8888L))
        assertEquals(
            listOf(itemLiveC, itemNormal),
            recorded.invoke("story.response.0", FakeStoryResponse(sharedList)) { sharedList }
        )

        // 关闭 C、B 返回 A：恢复保护 A
        store.onStoryDestroy(actC)
        store.onStoryDestroy(actB)
        store.onStoryResume(actA)
        assertEquals(
            listOf(itemA, itemNormal),
            recorded.invoke("story.response.0", FakeStoryResponse(sharedList)) { sharedList }
        )

        // 打开无目标 Story Tab 覆盖在 A 之上：当前活跃目标清空为 null，不再保护 A
        val untargetedTab = Any()
        store.onStoryLaunch(untargetedTab, null)
        assertEquals(
            listOf(itemNormal),
            recorded.invoke("story.response.0", FakeStoryResponse(sharedList)) { sharedList }
        )

        // 全部销毁：回到无保护状态
        store.onStoryDestroy(untargetedTab)
        store.onStoryDestroy(actA)
        assertNull(store.currentSnapshot().target)
        assertEquals(
            listOf(itemNormal),
            recorded.invoke("story.response.0", FakeStoryResponse(sharedList)) { sharedList }
        )
    }

    @Test
    fun `identity accessors support bvid and param fallback when aid getter is zero`() {
        val accessors = StoryDetailIdentityAccessors.resolve(FakeStoryItem::class.java)
        assertTrue(accessors.isAvailable)

        val paramOnly = FakeStoryItem(aid = 0L, param = "117750756349959", cartInfo = Any())
        assertTrue(accessors.matches(paramOnly, StoryOpenedTarget(aid = 117750756349959L)))
        assertFalse(accessors.matches(paramOnly, StoryOpenedTarget(aid = 999L)))

        val bvOnly = FakeStoryItem(aid = 0L, bvid = "BV1xx411c7mD", cartInfo = Any())
        assertTrue(accessors.matches(bvOnly, StoryOpenedTarget(bvid = "BV1xx411c7mD")))
        assertFalse(accessors.matches(bvOnly, StoryOpenedTarget(bvid = "BV1yy411c7mD")))

        // aid 一致时即使服务端刷新了 cid 仍放行，避免误报视频不见了
        val refreshedCid = FakeStoryItem(aid = 117750756349959L, cid = 999999L, cartInfo = Any())
        assertTrue(accessors.matches(refreshedCid, StoryOpenedTarget(aid = 117750756349959L, cid = 44283792188L)))
    }
}

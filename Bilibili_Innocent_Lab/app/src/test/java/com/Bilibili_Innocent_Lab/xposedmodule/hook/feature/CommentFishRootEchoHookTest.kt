// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.commentfishfixture

import com.Bilibili_Innocent_Lab.xposedmodule.hook.HookPointRegistry
import com.Bilibili_Innocent_Lab.xposedmodule.hook.VersionAdapter
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.CommentFilterFeatureInstaller
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.FeatureInstallResult
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.FishScorePolicy
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.FishVideoMetadata
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.HookEnvironment
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.HookRegistrar
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.OjinjinEngineMode
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.OjinjinFusionWeights
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.PlayerPortTestRegistrar
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.comment.CommentClassifierPluginProvider
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.comment.CommentClassifierProviderState
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.comment.CommentClassifierRuntimeCoordinator
import com.Bilibili_Innocent_Lab.xposedmodule.hook.modern.HookExceptionPolicy
import com.Bilibili_Innocent_Lab.xposedmodule.hook.modern.ModernMemberHookCreator
import com.bilab.plugin.api.spi.PluginCommentBatchScore
import com.bilab.plugin.api.spi.PluginCommentPageItem
import java.io.File
import java.util.concurrent.AbstractExecutorService
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** 评论列表 getter 真的把"装着这批回复的消息"（楼中楼里就是主评论）交给了 AI 账号判据。 */
class CommentFishRootEchoHookTest {

    class EchoMember(private val who: String, private val lv: Int) {
        fun getName() = who
        fun getLevel() = lv
    }

    class EchoContent(private val text: String) {
        fun getMessage() = text
    }

    /** 与宿主 ReplyInfo 同形：正文、作者、子回复列表都可配置。 */
    class EchoReply(
        private val text: String,
        private val who: String,
        private val lv: Int,
        private val replies: List<EchoReply> = emptyList(),
        private val oid: Long = 0L,
        private val type: Long = 1L,
        private val id: Long = 0L,
        private val mid: Long = 0L,
        private val root: Long = 0L,
        private val ctime: Long = 0L,
        private val count: Long = replies.size.toLong()
    ) {
        fun getContent() = EchoContent(text)
        fun getMember() = EchoMember(who, lv)
        fun getRepliesList(): List<EchoReply> = replies
        fun getOid() = oid
        fun getType() = type
        fun getId() = id
        fun getMid() = mid
        fun getRoot() = root
        fun getParent() = root
        fun getCtime() = ctime
        fun getCount() = count
    }

    /** 主楼响应：它的列表挂在响应上，不挂在某条评论上，没有主评论可对照。 */
    class EchoMainList(private val replies: List<EchoReply>, private val top: EchoReply? = null) {
        fun getRepliesList(): List<EchoReply> = replies
        fun getTopReply(): EchoReply = top ?: DEFAULT_REPLY

        companion object {
            val DEFAULT_REPLY = EchoReply("", "", 0)
            @JvmStatic
            fun getDefaultInstance(): EchoReply = DEFAULT_REPLY
        }
    }

    /** 详情页响应：根评论挂在单条槽位，并附带无关列表 getter（验证不会误触非 ReplyInfo 列表）。 */
    class EchoDetailList(private val root: EchoReply?) {
        fun hasRoot(): Boolean = root != null
        fun getRoot(): EchoReply = root ?: error("root absent")
        fun getPicturesList(): List<String> = error("must not invoke unrelated list getters")
    }

    private fun point(owner: Class<*>, name: String) = VersionAdapter.HookPoint(owner.name, name, emptyList())

    private val points = VersionAdapter.CommentFilterPoints(
        replyListGetters = listOf(point(EchoReply::class.java, "getRepliesList"), point(EchoMainList::class.java, "getRepliesList")),
        contentGetter = point(EchoReply::class.java, "getContent"),
        messageGetter = point(EchoContent::class.java, "getMessage"),
        memberGetter = point(EchoReply::class.java, "getMember"),
        levelGetter = point(EchoMember::class.java, "getLevel"),
        memberNameGetter = point(EchoMember::class.java, "getName")
    )

    private val recorded = PlayerPortTestRegistrar()
    private var status = ""
    private val registrar = object : HookRegistrar by recorded {
        override fun adapted(
            id: String,
            point: VersionAdapter.HookPoint,
            exceptionPolicy: HookExceptionPolicy,
            block: ModernMemberHookCreator.() -> Unit
        ) {
            recorded.exact(id, Class.forName(point.className), point.methodName,
                *point.paramClassNames.orEmpty().map { Class.forName(it) }.toTypedArray(), block = block)
        }
    }
    private val env = HookEnvironment("tv.danmaku.bili", javaClass.classLoader, HookPointRegistry(javaClass.classLoader),
        registrar, { _, _ -> }, { _, _ -> }, { _, s -> status = s })

    private val rootText = "一米宽的画布能画出四季变化，镜头里的细节太绝了"
    private val echoText = "一米宽的画布能画出四季变化真的太有意思了"
    private val ownText = "我昨天也去看了展览，人太多了根本挤不进去"

    private fun install(sensitivity: String = "standard", metadata: FishVideoMetadata = FishVideoMetadata()) {
        val fish = FishScorePolicy.Config(enabled = true, sensitivityId = sensitivity)
        val installer = CommentFilterFeatureInstaller(
            false, "", false, 3, points = points, fishFilter = fish, fishVideoMetadata = metadata
        )
        assertTrue(installer.install(env) is FeatureInstallResult.Installed)
    }

    private fun judge(owner: Any?, replies: List<EchoReply>, id: String = "comment.filter.list.0"): List<*> =
        recorded.invoke(id, receiver = owner) { replies } as List<*>

    fun `replies under a root are compared with that root through the getter receiver`() {
        install()
        val echoing = EchoReply(echoText, "深海大鱼君", 2)
        val unrelated = EchoReply(ownText, "深海大鱼君", 2)
        val plain = EchoReply(echoText, "路人甲", 2)
        val replies = listOf(echoing, unrelated, plain)
        val root = EchoReply(rootText, "画家本人", 4, replies)

        assertEquals(listOf(unrelated, plain), judge(root, replies))
        assertEquals(3, replies.size)
    }

    fun `without a root nothing is compared and the same replies stay`() {
        install()
        val echoing = EchoReply(echoText, "深海大鱼君", 2)
        val replies = listOf(echoing)
        // 主楼列表挂在响应上，没有主评论；接收者读不到时同样不比。
        assertSame(replies, judge(EchoMainList(replies), replies, "comment.filter.list.1"))
        assertSame(replies, judge(null, replies))
    }

    fun `the thread owner answering in their own thread is kept`() {
        install()
        val own = EchoReply(echoText, "深海大鱼君", 2)
        val replies = listOf(own)
        assertSame(replies, judge(EchoReply(rootText, "深海大鱼君", 4, replies), replies))
    }

    fun `the verdict is reused for the same list instance`() {
        install()
        val replies = listOf(EchoReply(echoText, "深海大鱼君", 2), EchoReply(ownText, "深海大鱼君", 2))
        val root = EchoReply(rootText, "画家本人", 4, replies)
        val first = judge(root, replies)
        val second = judge(root, replies)
        assertEquals(1, first.size)
        assertEquals(first, second)
    }

    fun `the same list is reconsidered after matching video metadata arrives`() {
        val metadata = FishVideoMetadata()
        install(metadata = metadata)
        val video = EchoReply(echoText, "深海大鱼君", 2, oid = 42L)
        val otherVideo = EchoReply(echoText, "深海大鱼君", 2, oid = 43L)
        val nonVideo = EchoReply(echoText, "深海大鱼君", 2, oid = 42L, type = 11L)
        val replies = listOf(video, otherVideo, nonVideo)
        val main = EchoMainList(replies)

        assertSame(replies, judge(main, replies, "comment.filter.list.1"))
        metadata.remember(42L, null, rootText)
        assertEquals(listOf(otherVideo, nonVideo), judge(main, replies, "comment.filter.list.1"))
    }

    fun `a peer snapshot changes only the matching video reply verdict`() {
        install(sensitivity = "strict")
        val message = "三道题都没提帧率，三次全给24帧"
        val video = EchoReply(message, "大鱼君", 2, oid = 42L, id = 1L, mid = 10L)
        val other = EchoReply(message, "大鱼君", 2, oid = 43L, id = 1L, mid = 10L)
        val nonVideo = EchoReply(message, "大鱼君", 2, oid = 42L, type = 11L, id = 1L, mid = 10L)
        val replies = listOf(video, other, nonVideo)
        val main = EchoMainList(replies)
        assertSame(replies, judge(main, replies, "comment.filter.list.1"))
        val raw = EchoMainList(listOf(
            video,
            EchoReply("三次不说帧率就给24帧，确实是这套", "甲", 4, oid = 42L, id = 2L, mid = 20L),
            EchoReply("没指定帧率，连续三次都默认24帧", "乙", 4, oid = 42L, id = 3L, mid = 30L),
            EchoReply("三次都没设置帧率，每次默认24帧", "丙", 4, oid = 42L, id = 4L, mid = 40L)
        ))
        assertSame(raw, recorded.invoke("comment.semantic.sync.mainList", ReplyMoss(), arrayOf(raw)) { raw })
        assertEquals(listOf(other, nonVideo), judge(main, replies, "comment.filter.list.1"))
    }

    fun `neural page fusion receives ctime, structure, reply count, video title, and filters standard threshold replies`() {
        val observedBatches = mutableListOf<List<PluginCommentPageItem>>()
        val provider = object : CommentClassifierPluginProvider {
            override val state: CommentClassifierProviderState = CommentClassifierProviderState.READY
            override fun isReadyFor(mode: OjinjinEngineMode): Boolean = true
            override fun prepareForMode(
                mode: OjinjinEngineMode,
                hostCodeCache: File,
                runtimeAbi: String?,
                log: (String, String) -> Unit
            ): CommentClassifierProviderState = CommentClassifierProviderState.READY

            override fun predictBatch(texts: List<String>, mode: OjinjinEngineMode): PluginCommentBatchScore {
                error("CAC v3.2.0 with page metadata must call predictPageBatch, not predictBatch")
            }

            override fun predictPageBatch(
                items: List<PluginCommentPageItem>,
                mode: OjinjinEngineMode
            ): PluginCommentBatchScore {
                observedBatches += items
                val probs = FloatArray(items.size) { i ->
                    val item = items[i]
                    if (item.videoTitle?.contains("5060ti") == true && item.text.contains("5060ti")) 0.51f else 0.01f
                }
                return PluginCommentBatchScore(
                    logits = FloatArray(items.size) { 4.07f },
                    usedTiers = Array(items.size) { mode.id },
                    escalatedCount = items.size,
                    calibratedProbs = probs
                )
            }

            override fun fusionWeights(tier: String): OjinjinFusionWeights? = null
            override fun releaseIfIdle(): Boolean = true
        }
        val directExecutor = object : AbstractExecutorService() {
            override fun shutdown() = Unit
            override fun shutdownNow(): List<Runnable> = emptyList()
            override fun isShutdown(): Boolean = false
            override fun isTerminated(): Boolean = false
            override fun awaitTermination(timeout: Long, unit: TimeUnit): Boolean = true
            override fun execute(command: Runnable) = command.run()
        }
        val coord = CommentClassifierRuntimeCoordinator(
            providerLookup = { provider },
            abiResolver = { "arm64-v8a" },
            backgroundExecutor = directExecutor
        )
        val metadata = FishVideoMetadata().apply {
            remember(99L, "修一张5060ti 16G显卡", null)
        }
        val modeId = "meguvizcac_v3_2_0_aegisprism_zenith_crown_bootable_v12"
        val installer = CommentFilterFeatureInstaller(
            keywordFilterEnabled = false,
            rawKeywords = "",
            minimumLevelFilterEnabled = false,
            minimumLevel = 3,
            points = points,
            fishFilter = FishScorePolicy.Config(
                enabled = true,
                sensitivityId = "standard",
                protectHighLevel = false,
                engineModeId = modeId
            ),
            isMainThread = { false },
            fishVideoMetadata = metadata,
            hostCodeCacheDir = File("build"),
            ojinjinCoordinator = coord
        )
        assertTrue(installer.install(env) is FeatureInstallResult.Installed)

        val aiSub = EchoReply(
            text = "5060ti 16G 版确实值得等，8G 位宽卡早晚得掉帧。",
            who = "スーパーヒーロー-",
            lv = 2,
            oid = 99L,
            type = 1L,
            id = 202L,
            mid = 2L,
            root = 200L,
            ctime = 1795674000L,
            count = 0L
        )
        val humanSub = EchoReply(
            text = "16g板子很缺货",
            who = "季伯檬",
            lv = 5,
            oid = 99L,
            type = 1L,
            id = 203L,
            mid = 3L,
            root = 200L,
            ctime = 1795674060L,
            count = 0L
        )
        val rootReply = EchoReply(
            text = "是不是手贱刷了vbios呢",
            who = "楼主",
            lv = 6,
            replies = listOf(aiSub, humanSub),
            oid = 99L,
            type = 1L,
            id = 200L,
            mid = 1L,
            root = 0L,
            ctime = 1795673820L,
            count = 2L
        )
        val mainList = EchoMainList(listOf(rootReply))
        assertSame(mainList, recorded.invoke("comment.semantic.sync.mainList", ReplyMoss(), arrayOf(mainList)) { mainList })

        assertEquals(1, observedBatches.size)
        val batch = observedBatches.single()
        assertEquals(3, batch.size)
        val rootItem = batch.first { it.text == "是不是手贱刷了vbios呢" }
        assertEquals(true, rootItem.isTop)
        assertEquals(2, rootItem.replyCount)
        assertEquals(1795673820L, rootItem.postedEpochSec)
        assertEquals("修一张5060ti 16G显卡", rootItem.videoTitle)
        assertEquals("1:99", rootItem.videoId)

        val subItem = batch.first { it.text.contains("5060ti") }
        assertEquals(false, subItem.isTop)
        assertEquals(0, subItem.replyCount)
        assertEquals(1795674000L, subItem.postedEpochSec)
        assertEquals("修一张5060ti 16G显卡", subItem.videoTitle)
        assertEquals("1:99", subItem.videoId)

        // At standard sensitivity (threshold 60), meta-fused prob 0.51 -> score 60 -> aiSub is filtered, humanSub stays!
        assertEquals(listOf(humanSub), judge(rootReply, listOf(aiSub, humanSub)))
    }

    @Test
    fun `detail response single-slot visitor extracts root and subreplies without invoking unrelated list getters`() {
        val observedBatches = mutableListOf<List<PluginCommentPageItem>>()
        val provider = object : CommentClassifierPluginProvider {
            override val state: CommentClassifierProviderState = CommentClassifierProviderState.READY
            override fun isReadyFor(mode: OjinjinEngineMode): Boolean = true
            override fun prepareForMode(
                mode: OjinjinEngineMode,
                hostCodeCache: File,
                runtimeAbi: String?,
                log: (String, String) -> Unit
            ): CommentClassifierProviderState = CommentClassifierProviderState.READY

            override fun predictBatch(texts: List<String>, mode: OjinjinEngineMode): PluginCommentBatchScore =
                error("CAC v3 detail response should invoke predictPageBatch")

            override fun predictPageBatch(
                items: List<PluginCommentPageItem>,
                mode: OjinjinEngineMode
            ): PluginCommentBatchScore {
                observedBatches += items
                return PluginCommentBatchScore(
                    logits = FloatArray(items.size) { 0f },
                    usedTiers = Array(items.size) { mode.id },
                    escalatedCount = 0,
                    calibratedProbs = FloatArray(items.size) { 0.05f }
                )
            }

            override fun fusionWeights(tier: String): OjinjinFusionWeights? = null
            override fun releaseIfIdle(): Boolean = true
        }
        val directExecutor = object : AbstractExecutorService() {
            override fun shutdown() = Unit
            override fun shutdownNow(): List<Runnable> = emptyList()
            override fun isShutdown(): Boolean = false
            override fun isTerminated(): Boolean = false
            override fun awaitTermination(timeout: Long, unit: TimeUnit): Boolean = true
            override fun execute(command: Runnable) = command.run()
        }
        val coord = CommentClassifierRuntimeCoordinator(
            providerLookup = { provider },
            abiResolver = { "arm64-v8a" },
            backgroundExecutor = directExecutor
        )
        val metadata = FishVideoMetadata().apply {
            remember(188L, "跨容器详情页标题", null)
        }
        val installer = CommentFilterFeatureInstaller(
            keywordFilterEnabled = false,
            rawKeywords = "",
            minimumLevelFilterEnabled = false,
            minimumLevel = 3,
            points = points,
            fishFilter = FishScorePolicy.Config(
                enabled = true,
                sensitivityId = "standard",
                protectHighLevel = false,
                engineModeId = "meguvizcac_v3_2_0_aegisprism_zenith_crown_bootable_v12"
            ),
            isMainThread = { false },
            fishVideoMetadata = metadata,
            hostCodeCacheDir = File("build"),
            ojinjinCoordinator = coord
        )
        assertTrue(installer.install(env) is FeatureInstallResult.Installed)

        val child = EchoReply(
            text = "这是详情页楼中楼子回复",
            who = "路人",
            lv = 4,
            oid = 188L,
            type = 1L,
            id = 502L,
            mid = 22L,
            root = 500L,
            ctime = 1795680100L,
            count = 0L
        )
        val root = EchoReply(
            text = "这是详情页主楼根评论",
            who = "楼主",
            lv = 5,
            replies = listOf(child),
            oid = 188L,
            type = 1L,
            id = 500L,
            mid = 11L,
            root = 0L,
            ctime = 1795680000L,
            count = 1L
        )
        val detail = EchoDetailList(root)
        assertSame(detail, recorded.invoke("comment.semantic.sync.detailList", ReplyMoss(), arrayOf(detail)) { detail })

        assertEquals(1, observedBatches.size)
        val batch = observedBatches.single()
        assertEquals(2, batch.size)
        assertTrue(batch.any { it.text == "这是详情页主楼根评论" && it.isTop == true && it.videoTitle == "跨容器详情页标题" })
        assertTrue(batch.any { it.text == "这是详情页楼中楼子回复" && it.isTop == false && it.videoId == "1:188" })
    }

    fun `promo-only filter skips on non-cac mode and filters list and pinned lv6 promos via lean predictBatch on cac v3`() {
        val loggedInfos = mutableListOf<Pair<String, String>>()
        val promoEnv = HookEnvironment(
            "tv.danmaku.bili",
            javaClass.classLoader,
            HookPointRegistry(javaClass.classLoader),
            registrar,
            { tag, msg -> loggedInfos += tag to msg },
            { _, _ -> },
            { _, s -> status = s }
        )

        // 1. Non-CAC mode with promo-only enabled skips cleanly and logs the unsupported-mode reason.
        val unsupportedInstaller = CommentFilterFeatureInstaller(
            keywordFilterEnabled = false,
            rawKeywords = "",
            minimumLevelFilterEnabled = false,
            minimumLevel = 3,
            points = points,
            fishFilter = FishScorePolicy.Config(
                enabled = false,
                promoEnabled = true,
                engineModeId = "cac_v03_2x4_e192"
            )
        )
        assertTrue(unsupportedInstaller.capabilityIds.isEmpty())
        val skipResult = unsupportedInstaller.install(promoEnv)
        assertTrue(skipResult is FeatureInstallResult.Skipped)
        assertEquals("disabled", (skipResult as FeatureInstallResult.Skipped).reason)
        assertTrue(loggedInfos.any { it.first == "comment_promo_unsupported_mode" })

        // 2. CAC v3.2.0 promo-only mode uses lean predictBatch (no predictPageBatch) and blocks Lv6 promos in list & pinned slot.
        var batchCalls = 0
        var pageCalls = 0
        val provider = object : CommentClassifierPluginProvider {
            override val state: CommentClassifierProviderState = CommentClassifierProviderState.READY
            override fun isReadyFor(mode: OjinjinEngineMode): Boolean = true
            override fun prepareForMode(
                mode: OjinjinEngineMode,
                hostCodeCache: File,
                runtimeAbi: String?,
                log: (String, String) -> Unit
            ): CommentClassifierProviderState = CommentClassifierProviderState.READY

            override fun predictBatch(texts: List<String>, mode: OjinjinEngineMode): PluginCommentBatchScore {
                batchCalls++
                return PluginCommentBatchScore(
                    logits = FloatArray(texts.size) { idx -> if (texts[idx].contains("AI")) 5.5f else -3.5f },
                    usedTiers = Array(texts.size) { mode.id },
                    escalatedCount = 0,
                    calibratedProbs = FloatArray(texts.size) { idx -> if (texts[idx].contains("AI")) 0.995f else 0.002f },
                    promoProbs = FloatArray(texts.size) { idx -> if (texts[idx].contains("券后")) 0.998f else 0.02f }
                )
            }

            override fun predictPageBatch(items: List<PluginCommentPageItem>, mode: OjinjinEngineMode): PluginCommentBatchScore {
                pageCalls++
                error("promo-only mode should use lean predictBatch instead of predictPageBatch")
            }

            override fun fusionWeights(tier: String): OjinjinFusionWeights? = null
            override fun releaseIfIdle(): Boolean = true
        }
        val directExecutor = object : AbstractExecutorService() {
            override fun shutdown() = Unit
            override fun shutdownNow(): List<Runnable> = emptyList()
            override fun isShutdown(): Boolean = false
            override fun isTerminated(): Boolean = false
            override fun awaitTermination(timeout: Long, unit: TimeUnit): Boolean = true
            override fun execute(command: Runnable) = command.run()
        }
        val coord = CommentClassifierRuntimeCoordinator(
            providerLookup = { provider },
            abiResolver = { "arm64-v8a" },
            backgroundExecutor = directExecutor
        )
        val promoPoints = points.copy(
            topReplyGetters = listOf(point(EchoMainList::class.java, "getTopReply")),
            replyDefaultInstanceGetter = point(EchoMainList::class.java, "getDefaultInstance")
        )
        val modeId = "meguvizcac_v3_2_0_aegisprism_zenith_crown_bootable_v12"
        val installer = CommentFilterFeatureInstaller(
            keywordFilterEnabled = false,
            rawKeywords = "",
            minimumLevelFilterEnabled = false,
            minimumLevel = 3,
            points = promoPoints,
            fishFilter = FishScorePolicy.Config(
                enabled = false,
                promoEnabled = true,
                sensitivityId = "standard",
                rawWhitelist = "放行UP主",
                protectHighLevel = true,
                engineModeId = modeId
            ),
            isMainThread = { false },
            hostCodeCacheDir = File("build"),
            ojinjinCoordinator = coord
        )
        assertEquals(listOf("comments_promo_filter_enabled"), installer.capabilityIds)
        assertTrue(installer.install(promoEnv) is FeatureInstallResult.Installed)

        val pinnedPromo = EchoReply("亲测好用！券后只要29.9元，置顶蓝链直达", "商单UP主", lv = 6)
        val whitelistedPromo = EchoReply("亲测好用！券后只要19.9元，粉丝福利", "放行UP主", lv = 6)
        val pureAi = EchoReply("AI夸夸评论，这个视频太棒了", "小蓝的大肥鱼", lv = 2)
        val normalHuman = EchoReply("教程写得很清楚，已三连", "普通观众", lv = 4)
        val mainList = EchoMainList(listOf(pinnedPromo, whitelistedPromo, pureAi, normalHuman), top = pinnedPromo)

        val filteredList = judge(mainList, mainList.getRepliesList(), "comment.filter.list.1")
        assertEquals(listOf(whitelistedPromo, pureAi, normalHuman), filteredList)

        val filteredTop = recorded.invoke("comment.filter.top.0", receiver = mainList) { pinnedPromo }
        assertSame(EchoMainList.DEFAULT_REPLY, filteredTop)

        assertTrue(batchCalls >= 1)
        assertEquals(0, pageCalls)
    }

    fun `dual ai and promo mode shares single predictPageBatch pass and blocks both ai and lv6 promo comments`() {
        var pageCalls = 0
        val provider = object : CommentClassifierPluginProvider {
            override val state: CommentClassifierProviderState = CommentClassifierProviderState.READY
            override fun isReadyFor(mode: OjinjinEngineMode): Boolean = true
            override fun prepareForMode(
                mode: OjinjinEngineMode,
                hostCodeCache: File,
                runtimeAbi: String?,
                log: (String, String) -> Unit
            ): CommentClassifierProviderState = CommentClassifierProviderState.READY

            override fun predictBatch(texts: List<String>, mode: OjinjinEngineMode): PluginCommentBatchScore =
                error("dual mode with page metadata should invoke predictPageBatch")

            override fun predictPageBatch(items: List<PluginCommentPageItem>, mode: OjinjinEngineMode): PluginCommentBatchScore {
                pageCalls++
                return PluginCommentBatchScore(
                    logits = FloatArray(items.size) { idx -> if (items[idx].text.contains("AI")) 5.2f else -3.0f },
                    usedTiers = Array(items.size) { mode.id },
                    escalatedCount = 0,
                    calibratedProbs = FloatArray(items.size) { idx -> if (items[idx].text.contains("AI")) 0.992f else 0.01f },
                    promoProbs = FloatArray(items.size) { idx -> if (items[idx].text.contains("券后")) 0.996f else 0.02f }
                )
            }

            override fun fusionWeights(tier: String): OjinjinFusionWeights? = null
            override fun releaseIfIdle(): Boolean = true
        }
        val directExecutor = object : AbstractExecutorService() {
            override fun shutdown() = Unit
            override fun shutdownNow(): List<Runnable> = emptyList()
            override fun isShutdown(): Boolean = false
            override fun isTerminated(): Boolean = false
            override fun awaitTermination(timeout: Long, unit: TimeUnit): Boolean = true
            override fun execute(command: Runnable) = command.run()
        }
        val coord = CommentClassifierRuntimeCoordinator(
            providerLookup = { provider },
            abiResolver = { "arm64-v8a" },
            backgroundExecutor = directExecutor
        )
        val modeId = "meguvizcac_v3_2_0_aegisprism_zenith_crown_bootable_v12"
        val installer = CommentFilterFeatureInstaller(
            keywordFilterEnabled = false,
            rawKeywords = "",
            minimumLevelFilterEnabled = false,
            minimumLevel = 3,
            points = points,
            fishFilter = FishScorePolicy.Config(
                enabled = true,
                promoEnabled = true,
                sensitivityId = "standard",
                protectHighLevel = true,
                engineModeId = modeId
            ),
            isMainThread = { false },
            hostCodeCacheDir = File("build"),
            ojinjinCoordinator = coord
        )
        assertEquals(
            listOf("comments_fish_filter_enabled", "comments_promo_filter_enabled"),
            installer.capabilityIds
        )
        assertTrue(installer.install(env) is FeatureInstallResult.Installed)

        val aiComment = EchoReply("AI水军夸夸文案", "路人甲", lv = 2, oid = 88L, id = 1L, ctime = 1795681000L)
        val lv6Promo = EchoReply("同款好物券后29.9元，点置顶蓝链", "大UP主", lv = 6, oid = 88L, id = 2L, ctime = 1795681010L)
        val human = EchoReply("这个知识点讲得很扎实", "观众乙", lv = 3, oid = 88L, id = 3L, ctime = 1795681020L)
        val mainList = EchoMainList(listOf(aiComment, lv6Promo, human))
        assertSame(mainList, recorded.invoke("comment.semantic.sync.mainList", ReplyMoss(), arrayOf(mainList)) { mainList })

        assertEquals(1, pageCalls)
        assertEquals(listOf(human), judge(mainList, mainList.getRepliesList(), "comment.filter.list.1"))
    }

    @org.junit.Test
    fun verifyAllCases() {
        fun runIsolated(block: (CommentFishRootEchoHookTest) -> Unit) {
            val s = CommentFishRootEchoHookTest()
            block(s)
        }
        runIsolated { s -> s.`replies under a root are compared with that root through the getter receiver`() }
        runIsolated { s -> s.`without a root nothing is compared and the same replies stay`() }
        runIsolated { s -> s.`the thread owner answering in their own thread is kept`() }
        runIsolated { s -> s.`the verdict is reused for the same list instance`() }
        runIsolated { s -> s.`the same list is reconsidered after matching video metadata arrives`() }
        runIsolated { s -> s.`a peer snapshot changes only the matching video reply verdict`() }
        runIsolated { s -> s.`neural page fusion receives ctime, structure, reply count, video title, and filters standard threshold replies`() }
        runIsolated { s -> s.`detail response single-slot visitor extracts root and subreplies without invoking unrelated list getters`() }
        runIsolated { s -> s.`promo-only filter skips on non-cac mode and filters list and pinned lv6 promos via lean predictBatch on cac v3`() }
        runIsolated { s -> s.`dual ai and promo mode shares single predictPageBatch pass and blocks both ai and lv6 promo comments`() }
    }
}

/** 与测试评论同包，让安装器走真实的 Java Moss 响应观察路径。 */
class ReplyMoss {
    fun executeMainList(response: CommentFishRootEchoHookTest.EchoMainList) = response
    fun executeDetailList(response: CommentFishRootEchoHookTest.EchoDetailList) = response
}

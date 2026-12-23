// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature

import com.Bilibili_Innocent_Lab.xposedmodule.hook.HookPointRegistry
import com.Bilibili_Innocent_Lab.xposedmodule.hook.VersionAdapter
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.locators.HomeRecommendFeedLocator
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.locators.VideoRelateLocator
import com.Bilibili_Innocent_Lab.xposedmodule.hook.modern.HookExceptionPolicy
import com.Bilibili_Innocent_Lab.xposedmodule.hook.modern.ModernMemberHookCreator
import com.bapis.bilibili.app.dynamic.v2.DynAllReply
import com.bapis.bilibili.app.dynamic.v2.DynamicItem
import com.bapis.bilibili.app.dynamic.v2.DynamicList
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * B 站 9.23.0（9230300）非完播页全链路广告与商业推广净化特征增强测试。
 *
 * 每个覆盖面均同时验证：
 * 1. 正向命中：9.23.0 实证新增/补齐的商业广告、伪装广告、带货卡片特征；
 * 2. 负向放行：易混淆的正常有机内容（空广告位占位 `isAdLoc`/`isAdLocal`、普通视频标题、
 *    正常动态附加卡、普通搜索意图卡片、普通直播/评论）必须严格保留，零误杀。
 */
class PurifyBoost923Test {

    // ---- 1. 共享分类器与 AdInfoPayloadInspector -----------------------------

    @Test
    fun `classifier detects 9230300 ad tokens uris and mini program without organic false positives`() {
        val positiveTokens = listOf(
            "vertical_ad_av",
            "vertical_ad_live",
            "vertical_ad_picture",
            "cm_double_v9",
            "cm_single_v7",
            "cm_stock",
            "nature_ad",
            "brand_ad",
            "inline_ad",
            "sneaking_ad",
            "ad_inline_live"
        )
        for (token in positiveTokens) {
            val kinds = HostContentSemanticClassifier.classify(HostContentSignals(cardGoto = token))
            assertTrue("expected ADVERTISEMENT for $token", HostContentKind.ADVERTISEMENT in kinds)
        }

        val negativeTokens = listOf(
            "av",
            "small_cover_v2",
            "vertical_av",
            "live",
            "bangumi",
            "head_card",
            "download",
            "broadcast",
            "thread",
            "pegasus",
            "unknown"
        )
        for (token in negativeTokens) {
            val kinds = HostContentSemanticClassifier.classify(HostContentSignals(cardGoto = token))
            assertFalse("unexpected ADVERTISEMENT for organic $token", HostContentKind.ADVERTISEMENT in kinds)
        }

        // ad.bilibili.com 独立权威域名命中，但内嵌链接与邻居域名不误判。
        assertTrue(
            HostContentKind.ADVERTISEMENT in HostContentSemanticClassifier.classify(
                HostContentSignals(uri = "https://ad.bilibili.com/landing/1")
            )
        )
        assertTrue(
            HostContentKind.ADVERTISEMENT in HostContentSemanticClassifier.classify(
                HostContentSignals(uri = "http://ad.bilibili.com/promo")
            )
        )
        assertFalse(
            HostContentKind.ADVERTISEMENT in HostContentSemanticClassifier.classify(
                HostContentSignals(uri = "https://notad.bilibili.com/promo")
            )
        )
        assertFalse(
            HostContentKind.ADVERTISEMENT in HostContentSemanticClassifier.classify(
                HostContentSignals(uri = "bilibili://video/1?ref=https://ad.bilibili.com/promo")
            )
        )

        // MINI_PROGRAM (12) 归入商业与推广类别，且 cm_v2 严格保持精确匹配。
        val miniByValue = HostContentSemanticClassifier.classify(HostContentSignals(relateCardTypeValue = 12))
        assertTrue(HostContentKind.ADVERTISEMENT in miniByValue)
        assertTrue(HostContentKind.SPECIAL in miniByValue)
        val miniByToken = HostContentSemanticClassifier.classify(HostContentSignals(relateCardType = "MINI_PROGRAM"))
        assertTrue(HostContentKind.ADVERTISEMENT in miniByToken)
        assertTrue(HostContentKind.SPECIAL in miniByToken)

        assertTrue(HostContentSemanticClassifier.isCmV2(HostContentSignals(cardType = "cm_v2")))
        assertFalse(HostContentSemanticClassifier.isCmV2(HostContentSignals(cardType = "cm_double_v9")))
        assertFalse(HostContentSemanticClassifier.isCmV2(HostContentSignals(cardType = "vertical_ad_av")))
    }

    @Test
    fun `ad info payload inspector distinguishes positive ads from empty adLoc organic slots`() {
        val homeInspector = requireNotNull(
            AdInfoPayloadInspector.resolve(Fake923AdInfo::class.java, treatOpaqueAsAd = true)
        )
        val storyInspector = requireNotNull(
            AdInfoPayloadInspector.resolve(Fake923FeedAdInfo::class.java, treatOpaqueAsAd = false)
        )

        // 首页 AdInfo：正向标志命中；仅 isAdLoc=true 且无任何正向商业载荷的空占位必须放行。
        assertTrue(homeInspector.isPositiveAd(Fake923AdInfo(ad = true)))
        assertTrue(homeInspector.isPositiveAd(Fake923AdInfo(natureAd = 1)))
        assertTrue(homeInspector.isPositiveAd(Fake923AdInfo(creativeId = 9001L)))
        assertTrue(homeInspector.isPositiveAd(Fake923AdInfo(creativeContent = Any())))
        assertTrue(homeInspector.isPositiveAd(Fake923AdInfo(cmMark = 1)))
        assertFalse(homeInspector.isPositiveAd(Fake923AdInfo(ad = false, adLoc = true)))
        assertFalse(homeInspector.isPositiveAd(null))

        // Story FeedAdInfo：仅认 isAd / getFeedIsAd / natureAd==1 / ecomAd，绝不误伤空广告位或仅带 creativeId 的库存槽。
        assertTrue(storyInspector.isPositiveAd(Fake923FeedAdInfo(ad = true)))
        assertTrue(storyInspector.isPositiveAd(Fake923FeedAdInfo(feedIsAd = true)))
        assertTrue(storyInspector.isPositiveAd(Fake923FeedAdInfo(natureAd = 1)))
        assertTrue(storyInspector.isPositiveAd(Fake923FeedAdInfo(ecomAd = true)))
        assertFalse(storyInspector.isPositiveAd(Fake923FeedAdInfo(ad = false, adLoc = true, creativeId = 123L)))
        assertFalse(storyInspector.isPositiveAd(Fake923FeedAdInfo()))
        assertNull(AdInfoPayloadInspector.resolve(Any::class.java, treatOpaqueAsAd = false))
    }

    // ---- 2. 首页推荐流（Pegasus / BizType 枚举 + FeedItem） -----------------

    @Test
    fun `home recommend locates enum BizType and filters 9230300 ads while keeping empty adLoc organic cards`() {
        val loader = aliasingLoader(
            "com.bilibili.pegasus.PegasusHolderData" to Fake923PegasusCard::class.java,
            "com.bilibili.pegasus.data.base.BasePegasusData" to Fake923PegasusCard::class.java,
            "com.bilibili.pegasus.data.base.PegasusResponse" to Fake923PegasusResponse::class.java,
            "com.bilibili.adcommon.data.model.FeedItem" to Fake923AdFeedItem::class.java,
            blocked = setOf(
                "tv.danmaku.bili.ui.intent.IntentHandlerActivity",
                "com.bilibili.pegasus.data.card.DislikeItemData",
                "kntr.app.pegasus.feedbackdialog.model.FeedbackItem"
            )
        )
        val points = requireNotNull(HomeRecommendFeedLocator.locate(loader))
        assertEquals("getBizType", points.bizTypeGetter?.methodName)

        val registrar = AdaptedTestRegistrar(loader)
        val env = environment(loader, registrar)
        val installer = HomeRecommendPurifyFeatureInstaller(
            removeAds = true,
            removeCmV2 = false,
            removeBanner = false,
            removePictures = false,
            removeGamePromotions = false,
            titleFilterEnabled = false,
            rawTitleKeywords = "",
            removeLive = false,
            removeCourses = false,
            removeVertical = false,
            removeLarge = false,
            minDurationSeconds = 0,
            maxDurationSeconds = 0,
            points = points
        )
        val installed = installer.install(env)
        assertTrue(installed is FeatureInstallResult.Installed)

        val organicWithEmptyAdLoc = Fake923PegasusCard(
            bizType = Fake923BizType.PEGASUS,
            adInfo = Fake923AdInfo(ad = false, adLoc = true),
            title = "正常科技评测视频"
        )
        val enumBizAd = Fake923PegasusCard(bizType = Fake923BizType.AD, title = "枚举 BizType 广告")
        val natureAd = Fake923PegasusCard(
            bizType = Fake923BizType.PEGASUS,
            adInfo = Fake923AdInfo(natureAd = 1),
            title = "伪装原生视频广告"
        )
        val verticalAdGoto = Fake923PegasusCard(cardGoto = "vertical_ad_av", title = "竖屏广告路由")
        val cmDoubleType = Fake923PegasusCard(cardType = "cm_double_v9", title = "双列商业广告")
        val adFeedItemCard = Fake923AdFeedItem(
            feedAdInfo = Fake923FeedAdInfo(ecomAd = true),
            feedCardType = "small_cover_v2"
        )
        val cmInfoFeedItem = Fake923AdFeedItem(cmInfo = Any())
        val organicFeedItem = Fake923AdFeedItem(
            feedAdInfo = Fake923FeedAdInfo(ad = false, adLoc = true),
            cmInfo = null
        )

        val source = listOf<Any>(
            organicWithEmptyAdLoc,
            organicFeedItem,
            enumBizAd,
            natureAd,
            verticalAdGoto,
            cmDoubleType,
            adFeedItemCard,
            cmInfoFeedItem
        )
        val filtered = registrar.invoke("home.recommend.purify.0", Fake923PegasusResponse(source)) { source } as List<*>
        assertEquals(listOf<Any>(organicWithEmptyAdLoc, organicFeedItem), filtered)
    }

    // ---- 3. Story 竖屏短视频流 ---------------------------------------------

    @Test
    fun `story purify catches 9230300 disguised native ecom and goto ads without touching isAdLocal organic videos`() {
        val loader = requireNotNull(javaClass.classLoader)
        val points = VersionAdapter.StoryFeedPoints(
            responseItemGetters = listOf(
                VersionAdapter.HookPoint(Fake923StoryResponse::class.java.name, "getItems", emptyList())
            ),
            pagerListMethods = emptyList(),
            adGetter = VersionAdapter.HookPoint(Fake923StoryDetail::class.java.name, "isAd", emptyList()),
            liveGetter = null,
            gameGetter = VersionAdapter.HookPoint(Fake923StoryDetail::class.java.name, "isGame", emptyList()),
            courseGetter = VersionAdapter.HookPoint(Fake923StoryDetail::class.java.name, "isCheese", emptyList())
        )
        val registrar = AdaptedTestRegistrar(loader)
        val env = environment(loader, registrar)
        val installed = StoryPurifyFeatureInstaller(
            removeAds = true,
            removeLive = false,
            removeGames = false,
            removeBangumi = false,
            removeCourses = false,
            removeShortDrama = false,
            removeShopping = false,
            removeMovies = false,
            removeDocumentaries = false,
            removeTv = false,
            removeVariety = false,
            removeMusic = false,
            points = points
        ).install(env)
        assertTrue(installed is FeatureInstallResult.Installed && installed.complete)

        val organicWithAdLocal = Fake923StoryDetail(
            ad = false,
            adLocal = true,
            adInfo = Fake923FeedAdInfo(ad = false, feedIsAd = false, natureAd = 0, ecomAd = false, adLoc = true),
            goTo = "vertical_av",
            cardGoto = "vertical_av"
        )
        val organicGameCardWhenGamesOff = Fake923StoryDetail(
            ad = false,
            game = true,
            gameInfo = Any(),
            goTo = "vertical_av"
        )
        val disguisedNativeAd = Fake923StoryDetail(ad = false, naturalAd = true, goTo = "vertical_av")
        val gotoOnlyAd = Fake923StoryDetail(ad = false, gotoIsAd = true, adInfo = null, goTo = "vertical_ad_av")
        val ecomFeedAd = Fake923StoryDetail(ad = false, adInfo = Fake923FeedAdInfo(ecomAd = true))
        val imageAd = Fake923StoryDetail(ad = false, adImage = true)
        val liveAd = Fake923StoryDetail(ad = false, adLive = true)
        val hardFlyAd = Fake923StoryDetail(ad = false, adHardAndFly = true)
        val cardGotoAd = Fake923StoryDetail(ad = false, cardGoto = "vertical_ad_picture")

        val source = listOf(
            organicWithAdLocal,
            organicGameCardWhenGamesOff,
            disguisedNativeAd,
            gotoOnlyAd,
            ecomFeedAd,
            imageAd,
            liveAd,
            hardFlyAd,
            cardGotoAd
        )
        val filtered = registrar.invoke("story.response.0", Fake923StoryResponse(source)) { source } as List<*>
        assertEquals(listOf(organicWithAdLocal, organicGameCardWhenGamesOff), filtered)

        // 开启游戏与课程过滤后，补充的 gameInfo / cheeseInfo / isCheesePreviewVideo 也生效且不伤普通视频。
        val registrar2 = AdaptedTestRegistrar(loader)
        val env2 = environment(loader, registrar2)
        StoryPurifyFeatureInstaller(
            removeAds = false,
            removeLive = false,
            removeGames = true,
            removeBangumi = false,
            removeCourses = true,
            removeShortDrama = false,
            removeShopping = false,
            removeMovies = false,
            removeDocumentaries = false,
            removeTv = false,
            removeVariety = false,
            removeMusic = false,
            points = points
        ).install(env2)
        val gameInfoOnly = Fake923StoryDetail(game = false, gameInfo = Any())
        val cheeseInfoOnly = Fake923StoryDetail(cheese = false, cheeseInfo = Any())
        val cheesePreviewOnly = Fake923StoryDetail(cheese = false, cheesePreview = true)
        val source2 = listOf(organicWithAdLocal, gameInfoOnly, cheeseInfoOnly, cheesePreviewOnly)
        val filtered2 = registrar2.invoke("story.response.0", Fake923StoryResponse(source2)) { source2 } as List<*>
        assertEquals(listOf(organicWithAdLocal), filtered2)
    }

    // ---- 4. 动态流（Dynamic v2） -------------------------------------------

    @Test
    fun `dynamic purify detects ad banner goods and adCount while preserving sneaking slot reservation and interactive toy`() {
        assertEquals(
            DynamicPurifyPolicy.PROMOTION_ADDITIONAL_TYPE_FIELDS.size,
            DynamicPurifyPolicy.FALLBACK_PROMOTION_ADDITIONAL_TYPES.size
        )
        assertEquals(setOf(2, 6), DynamicPurifyPolicy.FALLBACK_PROMOTION_ADDITIONAL_TYPES)
        assertEquals(listOf(15, 19), DynamicPurifyPolicy.FALLBACK_PROMOTION_DYNAMIC_TYPES)
        assertEquals(listOf(14, 15), DynamicPurifyPolicy.FALLBACK_PROMOTION_MODULE_TYPES)
        assertEquals(37, DynamicPurifyPolicy.FALLBACK_SNEAKING_AD_MODULE_TYPE)
        assertEquals(listOf(6, 14), DynamicPurifyPolicy.FALLBACK_PROMOTION_DESC_TYPES)
        assertEquals(listOf(7, 26, 27, 35), DynamicPurifyPolicy.FALLBACK_PROMOTION_LINK_NODE_TYPES)
        assertEquals(2, DynamicPurifyPolicy.FALLBACK_GOODS_DRAW_TAG_TYPE)

        // 4A. 端到端 copy-on-write：验证 DynamicV2Fixtures 中带货(2)/UP推荐(6)被移除，投票(3)/UP预约(8)/互动小玩具(16)保留。
        val defaultLoader = requireNotNull(javaClass.classLoader)
        val e2eRegistrar = PlayerPortTestRegistrar()
        val e2eEnv = environment(defaultLoader, e2eRegistrar)
        val e2eInstaller = DynamicPurifyFeatureInstaller(
            keywordFilterEnabled = false,
            rawKeywords = "",
            authorFilterEnabled = false,
            rawAuthorRules = "",
            removePromotion = true,
            removeLockedChargeOnly = false,
            hideTopicList = false,
            removeLiveUpEntries = false
        )
        assertTrue(e2eInstaller.install(e2eEnv) is FeatureInstallResult.Installed)
        val goodsPromo = DynamicItem(text = "带货商品卡", promotion = 2)
        val upRcmdPromo = DynamicItem(text = "UP 推荐卡", promotion = 6)
        val toyOrganic = DynamicItem(text = "UP 互动小玩具", promotion = 16)
        val voteOrganic = DynamicItem(text = "UP 投票动态", promotion = 3)
        val reserveOrganic = DynamicItem(text = "UP 直播预约", promotion = 8)
        val originalReply = DynAllReply(items = DynamicList(listOf(goodsPromo, upRcmdPromo, toyOrganic, voteOrganic, reserveOrganic)))
        val filteredReply = e2eRegistrar.invoke("dynamic.purify.sync.executeDynAll") { originalReply } as DynAllReply
        assertNotSame(originalReply, filteredReply)
        assertEquals(listOf(toyOrganic, voteOrganic, reserveOrganic), filteredReply.items.items)
        assertEquals(5, originalReply.items.items.size)

        // 4B. 9.23.0 完整字段解析与逐条信号判定（确认防误删边界：sneaking_ad 不整条删除，hasUp 预约与 toy 互动玩具放行）。
        val loader923 = aliasingLoader(
            "com.bapis.bilibili.app.dynamic.v2.DynamicItem" to Fake923DynamicItem::class.java,
            "com.bapis.bilibili.app.dynamic.v2.Module" to Fake923DynamicModule::class.java,
            "com.bapis.bilibili.app.dynamic.v2.AdditionalType" to Fake923AdditionalType::class.java,
            "com.bapis.bilibili.app.dynamic.v2.DynamicType" to Fake923DynamicType::class.java,
            "com.bapis.bilibili.app.dynamic.v2.DynModuleType" to Fake923DynModuleType::class.java
        )
        val resolveMembers = DynamicPurifyFeatureInstaller::class.java
            .getDeclaredMethod("resolveItemMembers", ClassLoader::class.java)
            .apply { isAccessible = true }
        val members = requireNotNull(resolveMembers.invoke(e2eInstaller, loader923))
        val itemMembersClass = Class.forName(
            "${DynamicPurifyFeatureInstaller::class.java.name}\$ItemMembers"
        )
        val readSignals = DynamicPurifyFeatureInstaller::class.java
            .getDeclaredMethod(
                "readSignals",
                Any::class.java,
                itemMembersClass,
                DynamicPurifyPolicy.Plan::class.java,
                Boolean::class.javaPrimitiveType
            )
            .apply { isAccessible = true }
        val promoPlan = DynamicPurifyPolicy.Plan(
            keywords = emptySet(),
            authorRules = AuthorRuleSet.EMPTY,
            removePromotion = true,
            removeLockedChargeOnly = false
        )
        fun isRemoved(item: Fake923DynamicItem): Boolean {
            val signals = readSignals.invoke(e2eInstaller, item, members, promoPlan, false) as DynamicPurifyPolicy.Signals
            return DynamicPurifyPolicy.shouldRemove(signals, promoPlan)
        }

        // 正向命中
        assertTrue(isRemoved(Fake923DynamicItem(cardTypeValue = 15)))
        assertTrue(isRemoved(Fake923DynamicItem(cardTypeValue = 19)))
        assertTrue(isRemoved(Fake923DynamicItem(itemTypeValue = 15)))
        assertTrue(isRemoved(Fake923DynamicItem(extend = Fake923DynamicExtend(origDynTypeValue = 15))))
        assertTrue(isRemoved(Fake923DynamicItem(modules = listOf(Fake923DynamicModule(hasAd = true)))))
        assertTrue(isRemoved(Fake923DynamicItem(modules = listOf(Fake923DynamicModule(hasBanner = true)))))
        assertTrue(isRemoved(Fake923DynamicItem(modules = listOf(Fake923DynamicModule(recommendAdCount = 1)))))
        assertTrue(isRemoved(Fake923DynamicItem(modules = listOf(Fake923DynamicModule(additional = Fake923DynamicAdditional(typeValue = 2))))))
        assertTrue(isRemoved(Fake923DynamicItem(modules = listOf(Fake923DynamicModule(additional = Fake923DynamicAdditional(typeValue = 6))))))
        assertTrue(isRemoved(Fake923DynamicItem(modules = listOf(Fake923DynamicModule(additional = Fake923DynamicAdditional(hasGoods = true))))))

        // 负向放行（易混淆正常动态：sneaking slot 不触发整条删除、hasUp 为 UP 主预约、toy 为互动小玩具、itemType=19 不误伤）
        assertFalse(isRemoved(Fake923DynamicItem(cardTypeValue = 8, itemTypeValue = 8)))
        assertFalse(isRemoved(Fake923DynamicItem(cardTypeValue = 8, itemTypeValue = 19)))
        assertFalse(isRemoved(Fake923DynamicItem(modules = listOf(Fake923DynamicModule(hasSneakingAd = true)))))
        assertFalse(isRemoved(Fake923DynamicItem(modules = listOf(Fake923DynamicModule(moduleTypeValue = 37)))))
        assertFalse(isRemoved(Fake923DynamicItem(modules = listOf(Fake923DynamicModule(moduleTypeValue = 4, recommendAdCount = 0)))))
        assertFalse(isRemoved(Fake923DynamicItem(modules = listOf(Fake923DynamicModule(additional = Fake923DynamicAdditional(typeValue = 3))))))
        assertFalse(isRemoved(Fake923DynamicItem(modules = listOf(Fake923DynamicModule(additional = Fake923DynamicAdditional(typeValue = 8, hasUp = true))))))
        assertFalse(isRemoved(Fake923DynamicItem(modules = listOf(Fake923DynamicModule(additional = Fake923DynamicAdditional(typeValue = 10))))))
        assertFalse(isRemoved(Fake923DynamicItem(modules = listOf(Fake923DynamicModule(additional = Fake923DynamicAdditional(typeValue = 16, hasToy = true))))))
    }

    // ---- 5. 视频详情与关联推荐（Relate + Reason + Blackboard URI） ----------

    @Test
    fun `detail relate locates miniProgram and badge chains and applies strict zero-FP reason and promo uri rules`() {
        val loader = aliasingLoader(
            "com.bapis.bilibili.app.viewunite.common.Relates" to Fake923Relates::class.java,
            "com.bapis.bilibili.app.viewunite.common.RelateCard" to Fake923RelateCard::class.java,
            "com.bapis.bilibili.app.view.v1.Relate" to Fake923LegacyRelate::class.java,
            blocked = setOf(
                "com.bapis.bilibili.app.viewunite.v1.Relates",
                "com.bapis.bilibili.app.viewunite.v1.RelatesFeedReply",
                "com.bapis.bilibili.app.view.v1.RelatesFeedReply",
                "com.bapis.bilibili.app.view.v1.ViewReply",
                "com.bapis.bilibili.app.view.v1.PlayerRelatesReply",
                "com.bilibili.ship.theseus.united.page.intro.module.relate.DetailRelateService"
            )
        )
        val points = requireNotNull(VideoRelateLocator.locate(loader))
        val commercialRoots = points.commercialEvidenceChains.map { it.steps.first().methodName }.toSet()
        assertTrue("expected hasMiniProgram in $commercialRoots", "hasMiniProgram" in commercialRoots)
        val reasonRoots = points.reasonChains.map { it.steps.first().methodName }.toSet()
        assertTrue("expected getBadge in $reasonRoots", "getBadge" in reasonRoots)
        assertTrue("expected getBadgeStyle in $reasonRoots", "getBadgeStyle" in reasonRoots)

        // 推荐理由：精确徽标与明确商业 CTA 命中；易混淆正常视频标题/理由严格放行。
        for (badge in listOf("广告", "推广", "游戏推广", "活动推广", "直播推广", "小程序")) {
            assertTrue(badge, VideoRelateReasonMatcher.matchesHighConfidencePromotion(setOf(badge)))
        }
        for (cta in listOf("品牌推广", "应用推广", "商品推广", "立即试玩", "点击试玩", "领券购买", "立即抢购", "限时抢购")) {
            assertTrue(cta, VideoRelateReasonMatcher.matchesHighConfidencePromotion(setOf("新活动$cta")))
        }
        for (organic in listOf(
            "普通话推广",
            "独立游戏推广指南",
            "微信小程序开发教程",
            "限时福利领取攻略",
            "3万点赞",
            "大家都在看",
            "立即体验",
            "UP主精选"
        )) {
            assertFalse(
                "organic text should not match high-confidence promotion: $organic",
                VideoRelateReasonMatcher.matchesHighConfidencePromotion(setOf(organic))
            )
        }

        // 详情页活动角标 URI：扩展 activity-<id> 与 m.bilibili.com/blackboard/x/<id>，拒绝伪造/越界/普通页。
        assertTrue(DetailUnitedPresentationPurifyPolicy.isPromotionalLabelUri("https://www.bilibili.com/blackboard/era/abc_123.html"))
        assertTrue(DetailUnitedPresentationPurifyPolicy.isPromotionalLabelUri("https://www.bilibili.com/blackboard/activity-2026_spring.html"))
        assertTrue(DetailUnitedPresentationPurifyPolicy.isPromotionalLabelUri("https://m.bilibili.com/blackboard/x/promo_923.html"))
        assertFalse(DetailUnitedPresentationPurifyPolicy.isPromotionalLabelUri("https://www.bilibili.com/blackboard/activity.html"))
        assertFalse(DetailUnitedPresentationPurifyPolicy.isPromotionalLabelUri("https://www.bilibili.com/blackboard/other/abc.html"))
        assertFalse(DetailUnitedPresentationPurifyPolicy.isPromotionalLabelUri("https://www.bilibili.com/blackboard/x/../abc.html"))
        assertFalse(DetailUnitedPresentationPurifyPolicy.isPromotionalLabelUri("https://evil.bilibili.com/blackboard/activity-123.html"))
        assertFalse(DetailUnitedPresentationPurifyPolicy.isPromotionalLabelUri("https://www.bilibili.com/video/BV1xx411c7mD"))
    }

    // ---- 6. 评论区（MainListReply.cm + Content.cardInfo） -------------------

    @Test
    fun `comment kotlin purifier clears cm and goods cardInfo while preserving organic text pictures and defaultInstance`() {
        val events = mutableListOf<Pair<String, FeatureRuntimeStage>>()
        val purifier = CommentKotlinPurifier(
            replyInfoClass = Fake923ReplyInfo::class.java,
            isSearchUrl = { value -> value == "bilibili://search?keyword=ad" },
            clearEmptyPage = false,
            payloads = mapOf(
                "Operation" to "comments_operations_removed",
                "Cm" to "comments_operations_removed"
            ),
            clearGoodsCard = true
        ) { cap, stage, _ -> events += cap to stage }

        val childWithGoods = Fake923ReplyInfo(
            content = Fake923ReplyContent(
                message = "子评论正文不能丢",
                pictures = listOf("pic_child.jpg"),
                cardInfoPresent = true
            )
        )
        val rootWithBoth = Fake923ReplyInfo(
            content = Fake923ReplyContent(
                message = "主评论正文保留",
                pictures = listOf("pic_root.jpg"),
                urls = linkedMapOf(
                    "搜词" to "bilibili://search?keyword=ad",
                    "视频" to "bilibili://video/BV1"
                ),
                cardInfoPresent = true
            ),
            replies = listOf(childWithGoods)
        )
        val organicReply = Fake923ReplyInfo(
            content = Fake923ReplyContent(
                message = "完全正常的评论",
                pictures = listOf("normal.jpg"),
                urls = linkedMapOf("视频" to "bilibili://video/BV2"),
                cardInfoPresent = false
            )
        )
        val original = Fake923MainListReply(
            replies = listOf(rootWithBoth, organicReply),
            hasOperation = true,
            hasCm = true
        )

        val rebuilt = purifier.purify(original) as Fake923MainListReply
        assertNotSame(original, rebuilt)
        assertFalse(rebuilt.hasOperation())
        assertFalse(rebuilt.hasCm())
        assertTrue(original.hasCm()) // 原对象未原地修改

        val cleanedRoot = rebuilt.getRepliesList()[0]
        assertEquals("主评论正文保留", cleanedRoot.getContent().message)
        assertEquals(listOf("pic_root.jpg"), cleanedRoot.getContent().pictures)
        assertEquals(setOf("视频"), cleanedRoot.getContent().getUrlsMap().keys)
        assertFalse(cleanedRoot.getContent().hasCardInfo())
        assertFalse(cleanedRoot.getRepliesList().single().getContent().hasCardInfo())
        assertEquals("子评论正文不能丢", cleanedRoot.getRepliesList().single().getContent().message)
        assertSame(organicReply, rebuilt.getRepliesList()[1]) // 未命中任何广告特征的评论零复制
        assertTrue("comments_operations_removed" to FeatureRuntimeStage.APPLIED in events)
        assertTrue("comments_search_links_removed" to FeatureRuntimeStage.APPLIED in events)

        // 默认单例绝不修改，无变化有机响应保持同一引用。
        assertSame(Fake923MainListReply.getDefaultInstance(), purifier.purify(Fake923MainListReply.getDefaultInstance()))
        val cleanReply = Fake923MainListReply(replies = listOf(organicReply), hasOperation = false, hasCm = false)
        assertSame(cleanReply, purifier.purify(cleanReply))
    }

    @Test
    fun `comment java installer registers optional cm and goods card hooks without inflating core count`() {
        val loader = aliasingLoader(
            "com.bapis.bilibili.main.community.reply.v1.MainListReply" to Fake923JavaMainListReply::class.java,
            "com.bapis.bilibili.main.community.reply.v1.Content" to Fake923JavaContent::class.java,
            blocked = setOf("com.bapis.bilibili.main.community.reply.v1.ReplyInfo")
        )
        val op1 = VersionAdapter.CommentOptionalPayloadPoint(
            presenceGetter = VersionAdapter.HookPoint(Fake923JavaMainListReply::class.java.name, "hasOperation", emptyList()),
            contentGetter = VersionAdapter.HookPoint(Fake923JavaMainListReply::class.java.name, "getOperation", emptyList()),
            defaultInstanceGetter = VersionAdapter.HookPoint(Fake923JavaOp::class.java.name, "getDefaultInstance", emptyList())
        )
        val op2 = VersionAdapter.CommentOptionalPayloadPoint(
            presenceGetter = VersionAdapter.HookPoint(Fake923JavaMainListReply::class.java.name, "hasOperationV2", emptyList()),
            contentGetter = VersionAdapter.HookPoint(Fake923JavaMainListReply::class.java.name, "getOperationV2", emptyList()),
            defaultInstanceGetter = VersionAdapter.HookPoint(Fake923JavaOp::class.java.name, "getDefaultInstance", emptyList())
        )
        val points = VersionAdapter.CommentPurifyPoints(
            urlMapGetters = emptyList(),
            emptyPageGetters = emptyList(),
            voteWidgetMethods = emptyList(),
            follow = null,
            qoe = null,
            operations = listOf(op1, op2)
        )
        val registrar = AdaptedTestRegistrar(loader)
        val statuses = linkedMapOf<String, String>()
        val env = environment(loader, registrar, statuses)
        val result = CommentPurifyFeatureInstaller(
            removeSearchLinks = false,
            removeEmptyGuide = false,
            removeVoteWidgets = false,
            removeFollowButtons = false,
            removeQoe = false,
            removeOperations = true,
            points = points
        ).install(env)

        // 核心 2 组 Operation 计数契约不变，同时 9.23.0 cm 与 goods_card 增强钩子均成功挂上。
        assertEquals(FeatureInstallResult.Installed(4), result)
        assertEquals("success", statuses["comment_purify_status"])
        assertEquals(false, registrar.invoke("comment.purify.cm.presence") { true })
        assertSame(Fake923JavaCm.getDefaultInstance(), registrar.invoke("comment.purify.cm.content") { Fake923JavaCm() })
        assertEquals(false, registrar.invoke("comment.purify.goods_card.presence") { true })
        assertSame(
            Fake923JavaGoodsCard.getDefaultInstance(),
            registrar.invoke("comment.purify.goods_card.content") { Fake923JavaGoodsCard() }
        )

        // KotlinMossChannel.raw 读取窗口内必须放行原始值，保证 KMP 通道可完整观测原消息。
        val realCm = Fake923JavaCm()
        val rawPass = KotlinMossChannel.raw {
            registrar.invoke("comment.purify.cm.content") { realCm }
        }
        assertSame(realCm, rawPass)
    }

    // ---- 7. 搜索结果（Search v1） ------------------------------------------

    @Test
    fun `search purify removes 9230300 commercial banner nps and ad goto items while keeping organic search intent`() {
        val loader = aliasingLoader(
            "com.bapis.bilibili.polymer.app.search.v1.SearchAllResponse" to Fake923SearchAllResponse::class.java,
            "com.bapis.bilibili.polymer.app.search.v1.Item" to Fake923SearchItem::class.java,
            blocked = setOf(
                "com.bapis.bilibili.polymer.app.search.v1.KSearchMoss",
                "com.bapis.bilibili.polymer.app.search.v1.SearchByTypeResponse"
            )
        )
        val registrar = PlayerPortTestRegistrar()
        val env = environment(loader, registrar)
        val installed = SearchPurifyFeatureInstaller(
            removeCommercial = true,
            keywordFilterEnabled = false,
            rawKeywords = "",
            authorFilterEnabled = false,
            rawAuthorRules = ""
        ).install(env)
        assertTrue(installed is FeatureInstallResult.Installed && installed.complete)

        val organicVideo = Fake923SearchItem(goTo = "av", originGoto = "av", av = true)
        val organicGame = Fake923SearchItem(goTo = "game", originGoto = "game")
        val organicPurchase = Fake923SearchItem(goTo = "purchase", originGoto = "purchase")
        val organicAuthor = Fake923SearchItem(goTo = "author", originGoto = "author")
        val specialGuide = Fake923SearchItem(specialGuide = true)
        val banner = Fake923SearchItem(banner = true)
        val hotBanner = Fake923SearchItem(hotBanner = true)
        val starBanner = Fake923SearchItem(starBanner = true)
        val nps = Fake923SearchItem(npsCard = true)
        val adGoto = Fake923SearchItem(goTo = "ad_av")
        val originCmGoto = Fake923SearchItem(goTo = "av", originGoto = "cm_v2")
        val verticalAdGoto = Fake923SearchItem(goTo = "vertical_ad_av")

        val source = listOf(
            organicVideo,
            organicGame,
            organicPurchase,
            organicAuthor,
            specialGuide,
            banner,
            hotBanner,
            starBanner,
            nps,
            adGoto,
            originCmGoto,
            verticalAdGoto
        )
        val filtered = registrar.invoke("search.purify.item_list") { source } as List<*>
        assertEquals(listOf(organicVideo, organicGame, organicPurchase, organicAuthor), filtered)
    }

    // ---- 8. 直播首页推广 ---------------------------------------------------

    @Test
    fun `live home promotion covers banner v1-v3 topview and 9230300 superPowerBanner without touching ordinary cards`() {
        for (promo in listOf("banner_v1", "banner_v2", "banner_v3", "topview_v1", "topview_v2", "super_power_banner")) {
            assertTrue(promo, LiveHomePromotionFeatureInstaller.isPromotionCardType(promo))
        }
        for (keep in listOf("my_idol_v1", "small_card_v1", "area_entrance_v3", "activity_card_v1", "BANNER_V2", "banner_v20", "", null)) {
            assertFalse("$keep", LiveHomePromotionFeatureInstaller.isPromotionCardType(keep))
        }

        val loader = aliasingLoader(
            LiveHomePromotionFeatureInstaller.DATA_CLASS to Fake923LiveFeedCard::class.java,
            LiveHomePromotionFeatureInstaller.PAGE_CLASS to Fake923LiveFeedPage::class.java
        )
        val registrar = PlayerPortTestRegistrar()
        val env = environment(loader, registrar)
        assertEquals(FeatureInstallResult.Installed(), LiveHomePromotionFeatureInstaller(true).install(env))

        val payload = Any()
        assertNull(registrar.invoke(LiveHomePromotionFeatureInstaller.HOOK_ID, Fake923LiveFeedCard("banner_v3")) { payload })
        assertNull(registrar.invoke(LiveHomePromotionFeatureInstaller.HOOK_ID, Fake923LiveFeedCard("topview_v1")) { payload })
        assertNull(registrar.invoke(LiveHomePromotionFeatureInstaller.HOOK_ID, Fake923LiveFeedCard("super_power_banner")) { payload })
        assertSame(payload, registrar.invoke(LiveHomePromotionFeatureInstaller.HOOK_ID, Fake923LiveFeedCard("small_card_v1")) { payload })
        assertNull(registrar.invoke(LiveHomePromotionFeatureInstaller.SUPER_POWER_BANNER_HOOK_ID, Fake923LiveFeedPage()) { payload })
    }

    // ---- 测试辅助设施 ------------------------------------------------------

    private fun aliasingLoader(
        vararg aliases: Pair<String, Class<*>>,
        blocked: Set<String> = emptySet()
    ): ClassLoader {
        val map = aliases.toMap()
        return object : ClassLoader(javaClass.classLoader) {
            override fun loadClass(name: String, resolve: Boolean): Class<*> = when {
                name in blocked -> throw ClassNotFoundException(name)
                name in map -> map.getValue(name)
                else -> super.loadClass(name, resolve)
            }
        }
    }

    private fun environment(
        loader: ClassLoader,
        registrar: HookRegistrar,
        statuses: MutableMap<String, String> = linkedMapOf()
    ) = HookEnvironment(
        processName = "tv.danmaku.bili",
        classLoader = loader,
        hookPoints = HookPointRegistry(loader),
        registrar = registrar,
        logInfo = { _, _ -> },
        logError = { _, _ -> },
        reportStatus = { channel, status -> statuses[channel] = status }
    )

    private class AdaptedTestRegistrar(
        private val targetLoader: ClassLoader
    ) : HookRegistrar by TestHookRegistrar {
        override val rootRegistrar: HookRegistrar get() = this
        private val delegate = PlayerPortTestRegistrar()

        override fun adapted(
            id: String,
            point: VersionAdapter.HookPoint,
            exceptionPolicy: HookExceptionPolicy,
            block: ModernMemberHookCreator.() -> Unit
        ) {
            val owner = Class.forName(point.className, false, targetLoader)
            val params = point.paramClassNames.orEmpty()
                .map { Class.forName(it, false, targetLoader) }
                .toTypedArray()
            delegate.exact(id, owner, point.methodName, *params, block = block)
        }

        fun invoke(id: String, receiver: Any? = null, original: () -> Any?): Any? =
            delegate.invoke(id, receiver) { original() }
    }

    // ---- 9.23.0 结构测试替身（全部保持 public 以便公开反射解析） ------------

    enum class Fake923BizType { UNKNOWN, PEGASUS, AD }

    class Fake923AdInfo(
        private val ad: Boolean = false,
        private val adLoc: Boolean = false,
        private val natureAd: Int = 0,
        private val creativeId: Long = 0L,
        private val creativeContent: Any? = null,
        private val cmMark: Int = 0
    ) {
        fun isAd(): Boolean = ad
        fun isAdLoc(): Boolean = adLoc
        fun getNatureAd(): Int = natureAd
        fun getCreativeId(): Long = creativeId
        fun getCreativeContent(): Any? = creativeContent
        fun getCmMark(): Int = cmMark
    }

    class Fake923FeedAdInfo(
        private val ad: Boolean = false,
        private val feedIsAd: Boolean = false,
        private val adLoc: Boolean = false,
        private val natureAd: Int = 0,
        private val ecomAd: Boolean = false,
        private val creativeId: Long = 0L
    ) {
        fun isAd(): Boolean = ad
        fun getFeedIsAd(): Boolean = feedIsAd
        fun isAdLoc(): Boolean = adLoc
        fun getNatureAd(): Int = natureAd
        fun getEcomAd(): Boolean = ecomAd
        fun getCreativeId(): Long = creativeId
    }

    class Fake923PegasusResponse(private val items: List<Any>) {
        fun getItems(): List<Any> = items
    }

    class Fake923PegasusCard(
        private val holderType: String = "small_cover_v2",
        private val bizType: Fake923BizType = Fake923BizType.PEGASUS,
        private val adInfo: Fake923AdInfo? = null,
        private val cardType: String = "small_cover_v2",
        private val cardGoto: String = "av",
        private val goTo: String = "av",
        private val uri: String = "bilibili://video/100",
        private val title: String = "普通视频"
    ) {
        fun getHolderType(): String = holderType
        fun getBizType(): Fake923BizType = bizType
        fun getAdInfo(): Fake923AdInfo? = adInfo
        fun getCardType(): String = cardType
        fun getCardGoto(): String = cardGoto
        fun getGoTo(): String = goTo
        fun getUri(): String = uri
        fun getTitle(): String = title
    }

    class Fake923AdFeedItem(
        private val feedAdInfo: Fake923FeedAdInfo? = null,
        private val cmInfo: Any? = null,
        private val feedCardType: String = "small_cover_v2",
        private val cardGoto: String = "av",
        private val goTo: String = "av",
        private val uri: String = "bilibili://video/200"
    ) {
        fun getFeedAdInfo(): Fake923FeedAdInfo? = feedAdInfo
        fun getCmInfo(): Any? = cmInfo
        fun getFeedCardType(): String = feedCardType
        fun getCardGoto(): String = cardGoto
        fun getGoTo(): String = goTo
        fun getUri(): String = uri
    }

    class Fake923StoryResponse(private val items: List<Fake923StoryDetail>) {
        fun getItems(): List<Fake923StoryDetail> = items
    }

    class Fake923StoryDetail(
        private val ad: Boolean = false,
        private val naturalAd: Boolean = false,
        private val gotoIsAd: Boolean = false,
        private val adHardAndFly: Boolean = false,
        private val adImage: Boolean = false,
        private val adLive: Boolean = false,
        private val adLocal: Boolean = false,
        private val adInfo: Fake923FeedAdInfo? = null,
        private val cardGoto: String = "vertical_av",
        private val goTo: String = "vertical_av",
        private val game: Boolean = false,
        private val gameInfo: Any? = null,
        private val cheese: Boolean = false,
        private val cheeseInfo: Any? = null,
        private val cheesePreview: Boolean = false
    ) {
        fun isAd(): Boolean = ad
        fun isNaturalAd(): Boolean = naturalAd
        fun getGotoIsAd(): Boolean = gotoIsAd
        fun isAdHardAndFly(): Boolean = adHardAndFly
        fun isAdImage(): Boolean = adImage
        fun isAdLive(): Boolean = adLive
        fun isAdLocal(): Boolean = adLocal
        fun getAdInfo(): Fake923FeedAdInfo? = adInfo
        fun getCardGoto(): String = cardGoto
        fun getGoto(): String = goTo
        fun isGame(): Boolean = game
        fun getGameInfo(): Any? = gameInfo
        fun isCheese(): Boolean = cheese
        fun getCheeseInfo(): Any? = cheeseInfo
        fun isCheesePreviewVideo(): Boolean = cheesePreview
    }

    object Fake923AdditionalType {
        @JvmField val additional_type_goods_VALUE: Int = 2
        @JvmField val additional_type_up_rcmd_VALUE: Int = 6
        @JvmField val additional_type_toy_VALUE: Int = 16
    }

    object Fake923DynamicType {
        @JvmField val ad_VALUE: Int = 15
        @JvmField val banner_VALUE: Int = 19
    }

    object Fake923DynModuleType {
        @JvmField val module_ad_VALUE: Int = 14
        @JvmField val module_banner_VALUE: Int = 15
        @JvmField val module_sneaking_ad_VALUE: Int = 37
    }

    class Fake923DynamicExtend(private val origDynTypeValue: Int = 0) {
        fun getOrigDynTypeValue(): Int = origDynTypeValue
    }

    class Fake923DynamicRecommend(private val adCount: Int) {
        fun getAdCount(): Int = adCount
    }

    class Fake923DynamicAdditional(
        private val typeValue: Int = 0,
        private val hasGoods: Boolean = false,
        private val hasUp: Boolean = false,
        private val hasToy: Boolean = false
    ) {
        fun getTypeValue(): Int = typeValue
        fun hasGoods(): Boolean = hasGoods
        fun hasUp(): Boolean = hasUp
        fun hasToy(): Boolean = hasToy
    }

    class Fake923DynamicModule(
        private val moduleTypeValue: Int = 0,
        private val hasAd: Boolean = false,
        private val hasSneakingAd: Boolean = false,
        private val hasBanner: Boolean = false,
        private val recommendAdCount: Int? = null,
        private val additional: Fake923DynamicAdditional? = null
    ) {
        fun getModuleTypeValue(): Int = moduleTypeValue
        fun hasModuleAd(): Boolean = hasAd
        fun hasModuleSneakingAd(): Boolean = hasSneakingAd
        fun hasModuleBanner(): Boolean = hasBanner
        fun hasModuleRecommend(): Boolean = recommendAdCount != null
        fun getModuleRecommend(): Fake923DynamicRecommend = Fake923DynamicRecommend(recommendAdCount ?: 0)
        fun hasModuleAdditional(): Boolean = additional != null
        fun getModuleAdditional(): Fake923DynamicAdditional = additional ?: Fake923DynamicAdditional()
    }

    class Fake923DynamicItem(
        private val cardTypeValue: Int = 8,
        private val itemTypeValue: Int = 8,
        private val extend: Fake923DynamicExtend = Fake923DynamicExtend(),
        private val modules: List<Fake923DynamicModule> = emptyList()
    ) {
        fun getCardTypeValue(): Int = cardTypeValue
        fun getItemTypeValue(): Int = itemTypeValue
        fun getExtend(): Fake923DynamicExtend = extend
        fun getModulesList(): List<Fake923DynamicModule> = modules
    }

    class Fake923Relates(private val cards_: List<Any> = emptyList()) {
        fun getCardsList(): List<Any> = cards_
    }

    class Fake923BadgeStyle(private val text: String = "广告") {
        fun getText(): String = text
    }

    class Fake923RelateCard {
        fun getRelateCardTypeValue(): Int = 12
        fun hasCm(): Boolean = false
        fun hasCmStock(): Boolean = false
        fun hasMiniProgram(): Boolean = true
    }

    class Fake923LegacyRelate {
        fun getGoto(): String = "av"
        fun getRcmdReason(): String = ""
        fun getBadge(): String = "推广"
        fun getBadgeStyle(): Fake923BadgeStyle = Fake923BadgeStyle()
    }

    class Fake923ReplyContent(
        val message: String = "",
        val pictures: List<String> = emptyList(),
        private val urls: Map<String, Any> = emptyMap(),
        private val cardInfoPresent: Boolean = false
    ) {
        fun getUrlsMap(): Map<String, Any> = urls
        fun hasCardInfo(): Boolean = cardInfoPresent

        class Builder(private val original: Fake923ReplyContent) {
            private var urls = LinkedHashMap<String, Any>(original.urls)
            private var cardInfoPresent = original.cardInfoPresent
            fun clearUrls(): Builder = apply { urls.clear() }
            fun putAllUrls(entries: Map<*, *>): Builder = apply {
                entries.forEach { (k, v) -> if (k is String && v != null) urls[k] = v }
            }
            fun clearCardInfo(): Builder = apply { cardInfoPresent = false }
            fun build(): Fake923ReplyContent =
                Fake923ReplyContent(original.message, original.pictures, LinkedHashMap(urls), cardInfoPresent)
        }

        companion object {
            private val DEFAULT = Fake923ReplyContent()
            @JvmStatic fun getDefaultInstance(): Fake923ReplyContent = DEFAULT
            @JvmStatic fun newBuilder(original: Fake923ReplyContent): Builder = Builder(original)
        }
    }

    class Fake923ReplyInfo(
        private val content: Fake923ReplyContent = Fake923ReplyContent.getDefaultInstance(),
        private val replies: List<Fake923ReplyInfo> = emptyList()
    ) {
        fun getContent(): Fake923ReplyContent = content
        fun getRepliesList(): List<Fake923ReplyInfo> = replies
        fun getReplies(index: Int): Fake923ReplyInfo = replies[index]

        class Builder(private val original: Fake923ReplyInfo) {
            private var content = original.content
            private var replies = original.replies.toMutableList()
            fun setContent(value: Fake923ReplyContent): Builder = apply { content = value }
            fun clearReplies(): Builder = apply { replies.clear() }
            fun addAllReplies(items: Iterable<*>): Builder = apply {
                items.forEach { if (it is Fake923ReplyInfo) replies += it }
            }
            fun build(): Fake923ReplyInfo = Fake923ReplyInfo(content, replies.toList())
        }

        companion object {
            private val DEFAULT = Fake923ReplyInfo()
            @JvmStatic fun getDefaultInstance(): Fake923ReplyInfo = DEFAULT
            @JvmStatic fun newBuilder(original: Fake923ReplyInfo): Builder = Builder(original)
        }
    }

    class Fake923MainListReply(
        private val replies: List<Fake923ReplyInfo> = emptyList(),
        private val hasOperation: Boolean = false,
        private val hasCm: Boolean = false
    ) {
        fun getRepliesList(): List<Fake923ReplyInfo> = replies
        fun getReplies(index: Int): Fake923ReplyInfo = replies[index]
        fun hasOperation(): Boolean = hasOperation
        fun hasCm(): Boolean = hasCm

        class Builder(private val original: Fake923MainListReply) {
            private var replies = original.replies.toMutableList()
            private var hasOperation = original.hasOperation
            private var hasCm = original.hasCm
            fun clearReplies(): Builder = apply { replies.clear() }
            fun addAllReplies(items: Iterable<*>): Builder = apply {
                items.forEach { if (it is Fake923ReplyInfo) replies += it }
            }
            fun clearOperation(): Builder = apply { hasOperation = false }
            fun clearCm(): Builder = apply { hasCm = false }
            fun build(): Fake923MainListReply = Fake923MainListReply(replies.toList(), hasOperation, hasCm)
        }

        companion object {
            private val DEFAULT = Fake923MainListReply()
            @JvmStatic fun getDefaultInstance(): Fake923MainListReply = DEFAULT
            @JvmStatic fun newBuilder(original: Fake923MainListReply): Builder = Builder(original)
        }
    }

    class Fake923JavaOp {
        companion object {
            private val DEFAULT = Fake923JavaOp()
            @JvmStatic fun getDefaultInstance(): Fake923JavaOp = DEFAULT
        }
    }

    class Fake923JavaCm {
        companion object {
            private val DEFAULT = Fake923JavaCm()
            @JvmStatic fun getDefaultInstance(): Fake923JavaCm = DEFAULT
        }
    }

    class Fake923JavaGoodsCard {
        companion object {
            private val DEFAULT = Fake923JavaGoodsCard()
            @JvmStatic fun getDefaultInstance(): Fake923JavaGoodsCard = DEFAULT
        }
    }

    class Fake923JavaMainListReply {
        fun hasOperation(): Boolean = true
        fun getOperation(): Fake923JavaOp = Fake923JavaOp()
        fun hasOperationV2(): Boolean = true
        fun getOperationV2(): Fake923JavaOp = Fake923JavaOp()
        fun hasCm(): Boolean = true
        fun getCm(): Fake923JavaCm = Fake923JavaCm()
    }

    class Fake923JavaContent {
        fun hasCardInfo(): Boolean = true
        fun getCardInfo(): Fake923JavaGoodsCard = Fake923JavaGoodsCard()
    }

    class Fake923SearchAllResponse(private val items: List<Fake923SearchItem> = emptyList()) {
        fun getItemList(): List<Fake923SearchItem> = items
    }

    class Fake923SearchVideoCard {
        fun getTitle(): String = "视频标题"
        fun getAuthor(): String = "普通UP"
        fun getMid(): Long = 1001L
    }

    class Fake923SearchItem(
        private val cm: Boolean = false,
        private val special: Boolean = false,
        private val specialGuide: Boolean = false,
        private val banner: Boolean = false,
        private val hotBanner: Boolean = false,
        private val starBanner: Boolean = false,
        private val npsCard: Boolean = false,
        private val goTo: String = "av",
        private val originGoto: String = "av",
        private val av: Boolean = false
    ) {
        fun hasCm(): Boolean = cm
        fun hasSpecial(): Boolean = special
        fun hasSpecialGuide(): Boolean = specialGuide
        fun hasBanner(): Boolean = banner
        fun hasHotBanner(): Boolean = hotBanner
        fun hasStarBanner(): Boolean = starBanner
        fun hasNpsCard(): Boolean = npsCard
        fun getGoto(): String = goTo
        fun getOriginGoto(): String = originGoto
        fun hasAv(): Boolean = av
        fun getAv(): Fake923SearchVideoCard = Fake923SearchVideoCard()
    }

    class Fake923LiveFeedCard(@JvmField var cardType: String?) {
        fun getCardData(): Any? = null
    }

    class Fake923LiveFeedPage {
        fun feedPageData(): List<Any> = emptyList()
        fun getCardList(): List<Any> = emptyList()
        fun getSuperPowerBanner(): Any? = Any()
    }
}

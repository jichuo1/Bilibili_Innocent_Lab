// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature

import com.Bilibili_Innocent_Lab.xposedmodule.hook.HookPointRegistry
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.runtime.ContentFilterPipeline
import com.bilab.plugin.api.spi.ContentFilterExtension
import com.bilab.plugin.api.spi.DynamicItemView
import com.bilab.plugin.api.spi.FilterDecision
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 动态页带货/商单/广告识别与防误删回归测试：
 * - 验证 `ModuleSneakingAd` 仅做模块级 copy-on-write 剔除而不整条删除正常动态，防止动态页刷空；
 * - 验证 `AdditionUP`（UP 主预约，type=8 & hasUp=true）与 `AdditionToy`（UP 互动小玩具，type=16）不被误杀；
 * - 验证 Opus 图文带货卡/内联商品蓝链/摘要封面商品标签、正文内联商品/淘宝蓝链、图片商品标签、转发带货卡的精准识别；
 * - 验证正文/卡片标题/Opus 段落/转发正文提取对关键词、AI 语义过滤与插件视图生效，以及 `ModuleAuthor` 作者回退；
 * - 验证缺少新版 proto 类的旧宿主优雅降级。
 */
class DynamicPurifyPromotionAndOpusTest {

    // ---- 1. ModuleSneakingAd 模块级剥离与整页保活 --------------------------

    @Test
    fun `sneaking ad slot strips only the sneaking module via copy-on-write without dropping organic dynamics`() {
        val loader = fullSchemaLoader()
        val registrar = PlayerPortTestRegistrar()
        val stages = mutableListOf<Pair<String, FeatureRuntimeStage>>()
        val env = environment(loader, registrar, stages)
        val installer = DynamicPurifyFeatureInstaller(
            keywordFilterEnabled = false,
            rawKeywords = "",
            authorFilterEnabled = false,
            rawAuthorRules = "",
            removePromotion = true,
            removeLockedChargeOnly = false,
            hideTopicList = false,
            removeLiveUpEntries = false
        )
        assertTrue(installer.install(env) is FeatureInstallResult.Installed)

        val authorMod = RichModule(moduleType = 1, moduleAuthor = RichModuleAuthor(mid = 1001L, user = RichUserInfo("正常UP", 1001L)))
        val descMod = RichModule(moduleType = 2, moduleDesc = RichModuleDesc(text = "今天更新啦"))
        val sneakingByFlag = RichModule(moduleType = 0, hasSneakingAd = true)
        val sneakingByType = RichModule(moduleType = 37)
        val statMod = RichModule(moduleType = 7)

        val organicWithSneaking = RichDynamicItem(
            modules = listOf(authorMod, descMod, sneakingByFlag, sneakingByType, statMod)
        )
        val organicPlain = RichDynamicItem(
            modules = listOf(authorMod, descMod, statMod)
        )
        val originalList = RichDynamicList(
            items = listOf(organicWithSneaking, organicPlain),
            historyOffset = "cursor-page-2",
            hasMore = true,
            updateBaseline = "base-99"
        )
        val originalReply = RichDynAllReply(dynamicList = originalList)

        val delivered = registrar.invoke("dynamic.purify.sync.executeDynAll") { originalReply } as RichDynAllReply

        assertNotSame(originalReply, delivered)
        assertEquals("cursor-page-2", delivered.dynamicList.historyOffset)
        assertTrue(delivered.dynamicList.hasMore)
        assertEquals("base-99", delivered.dynamicList.updateBaseline)
        // 两条正常动态均被保留，不会因为挂了 sneaking slot 导致动态页刷不出全部动态。
        assertEquals(2, delivered.dynamicList.items.size)
        val sanitized = delivered.dynamicList.items[0]
        assertNotSame(organicWithSneaking, sanitized)
        assertEquals(listOf(authorMod, descMod, statMod), sanitized.getModulesList())
        // 每条动态只读一次 getModulesList()，不产生冗余反射。
        assertEquals(1, organicWithSneaking.moduleReads)
        assertEquals(1, organicPlain.moduleReads)
        // 原对象不可变，且无 sneaking 的第二条保持引用恒等。
        assertEquals(5, organicWithSneaking.mutableModules.size)
        assertSame(organicPlain, delivered.dynamicList.items[1])
        assertTrue(DynamicPurifyFeatureInstaller.ID to FeatureRuntimeStage.APPLIED in stages)
    }

    @Test
    fun `sneaking ad strip never produces empty-module shell, never mutates default instance, and degrades safely on builder failure`() {
        val loader = fullSchemaLoader()
        val members = requireNotNull(DynamicItemProtoInspector.resolve(loader, includePluginMeta = false))
        val promo = requireNotNull(members.promotion)

        val onlySneaking = RichDynamicItem(modules = listOf(RichModule(moduleType = 37, hasSneakingAd = true)))
        assertSame(
            onlySneaking,
            DynamicItemProtoInspector.stripSneakingAdModules(onlySneaking, onlySneaking.getModulesList(), members, promo)
        )

        val defaultItem = RichDynamicItem.getDefaultInstance()
        assertSame(
            defaultItem,
            DynamicItemProtoInspector.stripSneakingAdModules(
                defaultItem,
                listOf(RichModule(moduleType = 2), RichModule(moduleType = 37, hasSneakingAd = true)),
                members,
                promo
            )
        )

        val failingItem = RichDynamicItem(
            modules = listOf(RichModule(moduleType = 2), RichModule(moduleType = 37, hasSneakingAd = true)),
            failBuild = true
        )
        assertSame(
            failingItem,
            DynamicItemProtoInspector.stripSneakingAdModules(failingItem, failingItem.getModulesList(), members, promo)
        )
    }

    // ---- 2. 多形态商单/带货精准识别与零误杀边界 ---------------------------

    @Test
    fun `promotion detection covers Opus goods cards and links, inline goods descriptions, draw goods tags, and reposted promos with zero false positives`() {
        val loader = fullSchemaLoader()
        val members = requireNotNull(DynamicItemProtoInspector.resolve(loader, includePluginMeta = false))
        val plan = DynamicPurifyPolicy.Plan(
            keywords = emptySet(),
            authorRules = AuthorRuleSet.EMPTY,
            removePromotion = true,
            removeLockedChargeOnly = false
        )
        fun isRemoved(item: RichDynamicItem): Boolean {
            val signals = DynamicItemProtoInspector.readSignals(item, members, plan)
            return DynamicPurifyPolicy.shouldRemove(signals, plan)
        }

        // ---- 正向命中（严格商业/带货结构） ----
        // 1) Opus CardParagraph 内嵌 AdditionGoods 与带货 LinkNodeType
        assertTrue(isRemoved(RichDynamicItem(modules = listOf(
            RichModule(paragraph = RichModuleParagraph(RichParagraph(linkCard = RichCardParagraph(
                bizTypeValue = 1,
                additionalCard = RichAdditional(typeValue = 2, hasGoods = true)
            ))))
        ))))
        assertTrue(isRemoved(RichDynamicItem(modules = listOf(
            RichModule(paragraph = RichModuleParagraph(RichParagraph(linkCard = RichCardParagraph(bizTypeValue = 7))))
        ))))
        assertTrue(isRemoved(RichDynamicItem(modules = listOf(
            RichModule(paragraph = RichModuleParagraph(RichParagraph(linkCard = RichCardParagraph(bizTypeValue = 26))))
        ))))
        assertTrue(isRemoved(RichDynamicItem(modules = listOf(
            RichModule(paragraph = RichModuleParagraph(RichParagraph(linkCard = RichCardParagraph(bizTypeValue = 27))))
        ))))
        assertTrue(isRemoved(RichDynamicItem(modules = listOf(
            RichModule(paragraph = RichModuleParagraph(RichParagraph(linkCard = RichCardParagraph(bizTypeValue = 35))))
        ))))

        // 2) Opus TextParagraph 内联商品蓝链（hasGoodsItem / LinkNodeType）
        assertTrue(isRemoved(RichDynamicItem(modules = listOf(
            RichModule(paragraph = RichModuleParagraph(RichParagraph(text = RichTextParagraph(listOf(
                RichTextNode(word = RichWordNode("点击下方蓝链：")),
                RichTextNode(link = RichLinkNode(hasGoodsItem = true, showText = RichWordNode("某商品")))
            )))))
        ))))
        assertTrue(isRemoved(RichDynamicItem(modules = listOf(
            RichModule(opusSummary = RichModuleOpusSummary(
                summary = RichParagraph(text = RichTextParagraph(listOf(
                    RichTextNode(link = RichLinkNode(linkTypeEnumValue = 7, showText = RichWordNode("好物链接")))
                )))
            ))
        ))))

        // 3) 正文内联商品/淘宝蓝链（ModuleDesc.descList & Extend.descList / origDescList）
        assertTrue(isRemoved(RichDynamicItem(modules = listOf(
            RichModule(moduleDesc = RichModuleDesc(text = "种草好物", descList = listOf(
                RichDescription(typeValue = 1, origText = "种草好物"),
                RichDescription(typeValue = 6, hasGoods = true, origText = "领券购买")
            )))
        ))))
        assertTrue(isRemoved(RichDynamicItem(extend = RichExtend(descList = listOf(
            RichDescription(typeValue = 14, origText = "淘宝直达")
        )))))
        assertTrue(isRemoved(RichDynamicItem(extend = RichExtend(origDescList = listOf(
            RichDescription(typeValue = 1, hasGoods = true, origText = "原动态带货蓝链")
        )))))

        // 4) 图片内嵌商品小黄车标签（MdlDynDraw / PicParagraph / OpusSummary.covers / LinkNode.linkPics）
        val goodsDraw = RichMdlDynDraw(listOf(RichMdlDynDrawItem(listOf(RichMdlDynDrawTag(typeValue = 2)))))
        assertTrue(isRemoved(RichDynamicItem(modules = listOf(
            RichModule(moduleDynamic = RichModuleDynamic(dynDraw = goodsDraw))
        ))))
        assertTrue(isRemoved(RichDynamicItem(modules = listOf(
            RichModule(paragraph = RichModuleParagraph(RichParagraph(pic = RichPicParagraph(pics = goodsDraw))))
        ))))
        assertTrue(isRemoved(RichDynamicItem(modules = listOf(
            RichModule(opusSummary = RichModuleOpusSummary(covers = listOf(RichMdlDynDrawItem(listOf(RichMdlDynDrawTag(typeValue = 2))))))
        ))))
        assertTrue(isRemoved(RichDynamicItem(modules = listOf(
            RichModule(paragraph = RichModuleParagraph(RichParagraph(text = RichTextParagraph(listOf(
                RichTextNode(link = RichLinkNode(linkPics = goodsDraw))
            )))))
        ))))

        // 5) 转发带货/广告动态（MdlDynForward.item 深度=1 递归识别）
        val repostedGoods = RichDynamicItem(modules = listOf(
            RichModule(additional = RichAdditional(typeValue = 2, hasGoods = true))
        ))
        assertTrue(isRemoved(RichDynamicItem(modules = listOf(
            RichModule(moduleDynamic = RichModuleDynamic(dynForward = RichMdlDynForward(item = repostedGoods)))
        ))))
        val repostedOpusGoods = RichDynamicItem(modules = listOf(
            RichModule(paragraph = RichModuleParagraph(RichParagraph(text = RichTextParagraph(listOf(
                RichTextNode(link = RichLinkNode(hasGoodsItem = true))
            )))))
        ))
        assertTrue(isRemoved(RichDynamicItem(modules = listOf(
            RichModule(moduleDynamic = RichModuleDynamic(dynForward = RichMdlDynForward(item = repostedOpusGoods)))
        ))))

        // ---- 负向放行（易混淆正常动态，严禁误杀） ----
        // 1) UP 主直播/投稿/首映预约（additional_type_up_reservation = 8 且 hasUp = true）
        assertFalse(isRemoved(RichDynamicItem(modules = listOf(
            RichModule(additional = RichAdditional(typeValue = 8, hasUp = true, up = RichAdditionUp("新片首映预约", "预约")))
        ))))
        // 2) UP 主互动小玩具（additional_type_toy = 16 且 hasToy = true）
        assertFalse(isRemoved(RichDynamicItem(modules = listOf(
            RichModule(additional = RichAdditional(typeValue = 16, hasToy = true))
        ))))
        // 3) 普通通用附加卡（AdditionCommon=4，如活动/话题/游戏资料卡）
        assertFalse(isRemoved(RichDynamicItem(modules = listOf(
            RichModule(additional = RichAdditional(typeValue = 4, common = RichAdditionCommon("游戏情报", "新资料片", "点击查看", "")))
        ))))
        // 4) 仅挂 ModuleSneakingAd 的正常动态（不整条删除）
        assertFalse(isRemoved(RichDynamicItem(modules = listOf(
            RichModule(moduleDesc = RichModuleDesc(text = "日常动态")),
            RichModule(moduleType = 37, hasSneakingAd = true)
        ))))
        // 5) itemType = banner(19) 但 cardType = 普通动态(8)
        assertFalse(isRemoved(RichDynamicItem(cardTypeValue = 8, itemTypeValue = 19)))
        // 6) Opus 正常卡片与外链：视频(1)、预约(2)、投票(3)、普通网址(16)、演出票务(31)、互动玩具(48)
        for (organicBiz in listOf(1, 2, 3, 13, 16, 28, 31, 48)) {
            assertFalse("bizType=$organicBiz should stay", isRemoved(RichDynamicItem(modules = listOf(
                RichModule(paragraph = RichModuleParagraph(RichParagraph(linkCard = RichCardParagraph(
                    bizTypeValue = organicBiz,
                    additionalCard = RichAdditional(typeValue = 8, hasUp = true)
                ))))
            ))))
            assertFalse("linkType=$organicBiz should stay", isRemoved(RichDynamicItem(modules = listOf(
                RichModule(paragraph = RichModuleParagraph(RichParagraph(text = RichTextParagraph(listOf(
                    RichTextNode(link = RichLinkNode(linkTypeEnumValue = organicBiz, showText = RichWordNode("普通链接")))
                )))))
            ))))
        }
        // 7) 正文普通链接/搜索词/话题/视频 BV 号
        assertFalse(isRemoved(RichDynamicItem(modules = listOf(
            RichModule(moduleDesc = RichModuleDesc(text = "参考资料", descList = listOf(
                RichDescription(typeValue = 1, origText = "普通文本"),
                RichDescription(typeValue = 7, origText = "BV1xx411c7mD"),
                RichDescription(typeValue = 13, origText = "https://example.com"),
                RichDescription(typeValue = 18, origText = "搜索词")
            )))
        ))))
        // 8) 图片普通标签（common=1, user=3, topic=4, lbs=5）
        assertFalse(isRemoved(RichDynamicItem(modules = listOf(
            RichModule(moduleDynamic = RichModuleDynamic(dynDraw = RichMdlDynDraw(listOf(
                RichMdlDynDrawItem(listOf(
                    RichMdlDynDrawTag(typeValue = 1),
                    RichMdlDynDrawTag(typeValue = 3),
                    RichMdlDynDrawTag(typeValue = 4),
                    RichMdlDynDrawTag(typeValue = 5)
                ))
            ))))
        ))))
        // 9) 转发正常动态（含 sneaking slot 与 UP 预约）及自引用防死循环
        val organicForwardTarget = RichDynamicItem(modules = listOf(
            RichModule(additional = RichAdditional(typeValue = 8, hasUp = true)),
            RichModule(moduleType = 37, hasSneakingAd = true)
        ))
        assertFalse(isRemoved(RichDynamicItem(modules = listOf(
            RichModule(moduleDynamic = RichModuleDynamic(dynForward = RichMdlDynForward(item = organicForwardTarget)))
        ))))
        val cyclic = RichDynamicItem(modules = emptyList())
        val cyclicForward = RichMdlDynForward(item = cyclic)
        cyclic.mutableModules.add(RichModule(moduleDynamic = RichModuleDynamic(dynForward = cyclicForward)))
        assertFalse(isRemoved(cyclic))
    }

    // ---- 3. 增强正文提取、作者回退与插件视图 --------------------------------

    @Test
    fun `enriched text and author extraction powers keyword filter, semantic text aggregation, and plugin view`() {
        val loader = fullSchemaLoader()
        val members = requireNotNull(DynamicItemProtoInspector.resolve(loader, includePluginMeta = true))

        // Opus 标题 + 摘要 + 段落节点 + 附加通用卡 + 视频卡标题 + 转发文本
        val opusPromo = RichDynamicItem(
            extend = RichExtend(dynIdStr = "9001"),
            modules = listOf(
                RichModule(moduleAuthor = RichModuleAuthor(mid = 5566L, user = RichUserInfo("商单UP", 5566L))),
                RichModule(moduleTitle = RichModuleTitle("品牌合作开箱")),
                RichModule(paragraph = RichModuleParagraph(RichParagraph(text = RichTextParagraph(listOf(
                    RichTextNode(word = RichWordNode("今天推荐这款")),
                    RichTextNode(link = RichLinkNode(showText = RichWordNode("超值联名耳机"))),
                    RichTextNode(word = RichWordNode("，点蓝链领券"))
                ))))),
                RichModule(moduleDynamic = RichModuleDynamic(
                    dynArchive = RichMdlDynArchive("实测某品牌定制礼盒"),
                    dynCommon = RichMdlDynCommon("游戏公测福利", "下载领十连", "推广")
                )),
                RichModule(additional = RichAdditional(
                    typeValue = 4,
                    common = RichAdditionCommon("官方合作", "限定活动页", "限时折扣", "合作")
                ))
            )
        )

        // 1) 关键词可命中 Opus 标题、段落、链接文字、视频标题、通用卡文案，且不跨节点误拼。
        val kwTitle = DynamicPurifyPolicy.Plan(RuleSetCodec.parse("品牌合作"), AuthorRuleSet.EMPTY, false, false)
        assertTrue(DynamicPurifyPolicy.shouldRemove(DynamicItemProtoInspector.readSignals(opusPromo, members, kwTitle), kwTitle))
        val kwLink = DynamicPurifyPolicy.Plan(RuleSetCodec.parse("联名耳机"), AuthorRuleSet.EMPTY, false, false)
        assertTrue(DynamicPurifyPolicy.shouldRemove(DynamicItemProtoInspector.readSignals(opusPromo, members, kwLink), kwLink))
        val kwCard = DynamicPurifyPolicy.Plan(RuleSetCodec.parse("限定活动页"), AuthorRuleSet.EMPTY, false, false)
        assertTrue(DynamicPurifyPolicy.shouldRemove(DynamicItemProtoInspector.readSignals(opusPromo, members, kwCard), kwCard))
        val kwCrossBoundary = DynamicPurifyPolicy.Plan(RuleSetCodec.parse("这款超值"), AuthorRuleSet.EMPTY, false, false)
        assertFalse(DynamicPurifyPolicy.shouldRemove(DynamicItemProtoInspector.readSignals(opusPromo, members, kwCrossBoundary), kwCrossBoundary))

        // 2) 语义送判文本把同段落节点拼成自然整句，并包含标题与附带卡片文案。
        val semanticText = DynamicItemProtoInspector.semanticTextFrom(
            opusPromo, opusPromo.getExtend(), opusPromo.getModulesList(), members
        )
        assertTrue(semanticText.contains("品牌合作开箱"))
        assertTrue(semanticText.contains("今天推荐这款超值联名耳机，点蓝链领券"))
        assertTrue(semanticText.contains("实测某品牌定制礼盒"))
        assertTrue(semanticText.contains("限定活动页"))

        // 3) 超长 Opus 长图文触发段落字符上限时，仍保证后续附带卡片标题被送进语义文本。
        val longParagraphs = (1..20).map { idx ->
            RichModule(paragraph = RichModuleParagraph(RichParagraph(text = RichTextParagraph(listOf(
                RichTextNode(word = RichWordNode("长图文第${idx}段正文" + "测".repeat(80)))
            )))))
        }
        val longOpus = RichDynamicItem(
            modules = longParagraphs + listOf(
                RichModule(additional = RichAdditional(
                    typeValue = 4,
                    common = RichAdditionCommon("底部附带卡片", "赞助商专属入口", "立即领取", "推广")
                ))
            )
        )
        val longSemantic = DynamicItemProtoInspector.semanticTextFrom(longOpus, null, longOpus.getModulesList(), members)
        assertTrue(longSemantic.length <= 1450)
        assertTrue("trailing card text must survive paragraph budget cap", longSemantic.contains("赞助商专属入口"))

        // 4) Extend 缺少作者信息时回退 ModuleAuthor；Extend 有值时优先保留 Extend。
        val byAuthorName = DynamicPurifyPolicy.Plan(emptySet(), AuthorRuleSet.parse("商单UP"), false, false)
        val byAuthorMid = DynamicPurifyPolicy.Plan(emptySet(), AuthorRuleSet.parse("5566"), false, false)
        assertTrue(DynamicPurifyPolicy.shouldRemove(DynamicItemProtoInspector.readSignals(opusPromo, members, byAuthorName), byAuthorName))
        assertTrue(DynamicPurifyPolicy.shouldRemove(DynamicItemProtoInspector.readSignals(opusPromo, members, byAuthorMid), byAuthorMid))

        val extendPreferred = RichDynamicItem(
            extend = RichExtend(origName = "原发布者", uid = 7788L),
            modules = listOf(RichModule(moduleAuthor = RichModuleAuthor(mid = 5566L, user = RichUserInfo("商单UP", 5566L))))
        )
        val signalsPrefer = DynamicItemProtoInspector.readSignals(extendPreferred, members, byAuthorName)
        assertEquals("原发布者", signalsPrefer.authorName)
        assertEquals(7788L, signalsPrefer.authorMid)

        // 5) 转发动态正文可被关键词与语义提取覆盖。
        val forwardPromo = RichDynamicItem(modules = listOf(
            RichModule(moduleDesc = RichModuleDesc(text = "转发看看")),
            RichModule(moduleDynamic = RichModuleDynamic(dynForward = RichMdlDynForward(
                item = RichDynamicItem(modules = listOf(RichModule(moduleDesc = RichModuleDesc(text = "本期由某品牌独家赞助"))))
            )))
        ))
        val kwSponsor = DynamicPurifyPolicy.Plan(RuleSetCodec.parse("独家赞助"), AuthorRuleSet.EMPTY, false, false)
        assertTrue(DynamicPurifyPolicy.shouldRemove(DynamicItemProtoInspector.readSignals(forwardPromo, members, kwSponsor), kwSponsor))

        // 6) 插件管道视图获得一致的文本、作者与推广判定（不把 UP 预约误判为 promoted）。
        var capturedView: DynamicItemView? = null
        val pipeline = ContentFilterPipeline().apply {
            registerContentFilter("test-plugin", object : ContentFilterExtension {
                override fun filterDynamicItem(item: DynamicItemView): FilterDecision {
                    capturedView = item
                    return FilterDecision.KEEP
                }
            })
        }
        val registrar = PlayerPortTestRegistrar()
        val env = environment(loader, registrar, mutableListOf())
        val installer = DynamicPurifyFeatureInstaller(
            keywordFilterEnabled = false,
            rawKeywords = "",
            authorFilterEnabled = false,
            rawAuthorRules = "",
            removePromotion = false,
            removeLockedChargeOnly = false,
            hideTopicList = false,
            removeLiveUpEntries = false,
            pluginPipeline = pipeline
        )
        assertTrue(installer.install(env) is FeatureInstallResult.Installed)
        val reply = RichDynAllReply(RichDynamicList(listOf(opusPromo)))
        registrar.invoke("dynamic.purify.sync.executeDynAll") { reply }
        val view = requireNotNull(capturedView)
        assertEquals("9001", view.dynamicId)
        assertEquals("商单UP", view.authorName)
        assertEquals(5566L, view.authorId)
        assertTrue(view.text.contains("今天推荐这款超值联名耳机，点蓝链领券"))
        assertFalse(view.isPromoted)
    }

    // ---- 4. 旧版精简宿主优雅降级 -------------------------------------------

    @Test
    fun `legacy minimal host without Opus, LinkNode, DrawTag, or DynamicItem builder still resolves and filters goods cleanly`() {
        val legacyLoader = aliasingLoader(
            "com.bapis.bilibili.app.dynamic.v2.DynamicItem" to LegacyMinimalItem::class.java,
            "com.bapis.bilibili.app.dynamic.v2.Module" to LegacyMinimalModule::class.java
        )
        val members = requireNotNull(DynamicItemProtoInspector.resolve(legacyLoader, includePluginMeta = false))
        assertTrue(members.promotion != null)
        val plan = DynamicPurifyPolicy.Plan(emptySet(), AuthorRuleSet.EMPTY, removePromotion = true, removeLockedChargeOnly = false)

        val goodsItem = LegacyMinimalItem(listOf(LegacyMinimalModule(additionalType = 2)))
        val reserveItem = LegacyMinimalItem(listOf(LegacyMinimalModule(additionalType = 8)))
        assertTrue(DynamicPurifyPolicy.shouldRemove(DynamicItemProtoInspector.readSignals(goodsItem, members, plan), plan))
        assertFalse(DynamicPurifyPolicy.shouldRemove(DynamicItemProtoInspector.readSignals(reserveItem, members, plan), plan))
    }

    // ---- Test Harness & Rich Proto Fakes -----------------------------------

    private fun environment(
        loader: ClassLoader,
        registrar: PlayerPortTestRegistrar,
        stages: MutableList<Pair<String, FeatureRuntimeStage>>
    ) = HookEnvironment(
        processName = "tv.danmaku.bili",
        classLoader = loader,
        hookPoints = HookPointRegistry(loader),
        registrar = registrar,
        reportStatus = { _, _ -> },
        logInfo = { _, _ -> },
        logError = { _, _ -> },
        runtimeEvidence = { id, stage, _ -> stages += id to stage }
    )

    private fun fullSchemaLoader(): ClassLoader = aliasingLoader(
        "com.bapis.bilibili.app.dynamic.v2.DynamicMoss" to RichDynamicMoss::class.java,
        "com.bapis.bilibili.app.dynamic.v2.DynAllReply" to RichDynAllReply::class.java,
        "com.bapis.bilibili.app.dynamic.v2.DynamicList" to RichDynamicList::class.java,
        "com.bapis.bilibili.app.dynamic.v2.DynamicItem" to RichDynamicItem::class.java,
        "com.bapis.bilibili.app.dynamic.v2.Module" to RichModule::class.java,
        "com.bapis.bilibili.app.dynamic.v2.Description" to RichDescription::class.java,
        "com.bapis.bilibili.app.dynamic.v2.AdditionalType" to RichAdditionalType::class.java,
        "com.bapis.bilibili.app.dynamic.v2.DynamicType" to RichDynamicType::class.java,
        "com.bapis.bilibili.app.dynamic.v2.DynModuleType" to RichDynModuleType::class.java,
        "com.bapis.bilibili.app.dynamic.v2.DescType" to RichDescType::class.java,
        "com.bapis.bilibili.app.dynamic.v2.LinkNodeType" to RichLinkNodeType::class.java,
        "com.bapis.bilibili.app.dynamic.v2.MdlDynDrawTagType" to RichDrawTagType::class.java,
        "com.bapis.bilibili.app.dynamic.v2.TextNode" to RichTextNode::class.java,
        "com.bapis.bilibili.app.dynamic.v2.MdlDynDrawItem" to RichMdlDynDrawItem::class.java,
        "com.bapis.bilibili.app.dynamic.v2.MdlDynDrawTag" to RichMdlDynDrawTag::class.java,
        "com.bapis.bilibili.app.dynamic.v2.GoodsItem" to RichGoodsItem::class.java,
        "com.bapis.bilibili.app.dynamic.v2.Paragraph" to RichParagraph::class.java
    )

    private fun aliasingLoader(vararg pairs: Pair<String, Class<*>>): ClassLoader {
        val map = pairs.toMap()
        return object : ClassLoader(javaClass.classLoader) {
            override fun loadClass(name: String, resolve: Boolean): Class<*> {
                map[name]?.let { return it }
                if (name.startsWith("com.bapis.bilibili.app.dynamic.v2.")) {
                    throw ClassNotFoundException(name)
                }
                return super.loadClass(name, resolve)
            }
        }
    }

    object RichAdditionalType {
        @JvmField val additional_type_goods_VALUE = 2
        @JvmField val additional_type_up_rcmd_VALUE = 6
        @JvmField val additional_type_up_reservation_VALUE = 8
        @JvmField val additional_type_toy_VALUE = 16
    }

    object RichDynamicType {
        @JvmField val ad_VALUE = 15
        @JvmField val banner_VALUE = 19
    }

    object RichDynModuleType {
        @JvmField val module_ad_VALUE = 14
        @JvmField val module_banner_VALUE = 15
        @JvmField val module_sneaking_ad_VALUE = 37
    }

    object RichDescType {
        @JvmField val desc_type_goods_VALUE = 6
        @JvmField val desc_type_taobao_VALUE = 14
    }

    object RichLinkNodeType {
        @JvmField val GOODS_VALUE = 7
        @JvmField val MEMBER_GOODS_VALUE = 26
        @JvmField val OPENMALL_UP_ITEMS_VALUE = 27
        @JvmField val ARTICLE_GOODS_VALUE = 35
    }

    object RichDrawTagType {
        @JvmField val mdl_draw_tag_goods_VALUE = 2
    }

    class RichDynamicMoss {
        fun executeDynAll(req: Any?): RichDynAllReply = RichDynAllReply()
    }

    data class RichDynAllReply(val dynamicList: RichDynamicList = RichDynamicList()) {
        class Builder(private val original: RichDynAllReply) {
            private var list = original.dynamicList
            fun setDynamicList(value: RichDynamicList) = apply { list = value }
            fun build(): RichDynAllReply = original.copy(dynamicList = list)
        }
        companion object {
            private val DEFAULT = RichDynAllReply()
            @JvmStatic fun getDefaultInstance(): RichDynAllReply = DEFAULT
            @JvmStatic fun newBuilder(original: RichDynAllReply): Builder = Builder(original)
        }
    }

    data class RichDynamicList(
        val items: List<RichDynamicItem> = emptyList(),
        val historyOffset: String = "next",
        val hasMore: Boolean = true,
        val updateBaseline: String = "base"
    ) {
        fun getListList(): List<RichDynamicItem> = items
        fun getList(index: Int): RichDynamicItem = items[index]
        class Builder(private val original: RichDynamicList) {
            private var items = original.items
            fun clearList() = apply { items = emptyList() }
            fun addAllList(values: Iterable<RichDynamicItem>) = apply { items = values.toList() }
            fun build(): RichDynamicList = original.copy(items = items)
        }
        companion object {
            @JvmStatic fun newBuilder(original: RichDynamicList): Builder = Builder(original)
        }
    }

    class RichDynamicItem(
        private val cardTypeValue: Int = 8,
        private val itemTypeValue: Int = 8,
        private val extend: RichExtend = RichExtend(),
        modules: List<RichModule> = emptyList(),
        private val failBuild: Boolean = false
    ) {
        val mutableModules: MutableList<RichModule> = modules.toMutableList()
        var moduleReads: Int = 0
            private set

        fun getCardTypeValue(): Int = cardTypeValue
        fun getItemTypeValue(): Int = itemTypeValue
        fun getExtend(): RichExtend = extend
        fun getModulesList(): List<RichModule> {
            moduleReads += 1
            return mutableModules
        }

        class Builder(private val original: RichDynamicItem) {
            private var modules: List<RichModule> = original.mutableModules.toList()
            fun clearModules() = apply { modules = emptyList() }
            fun addAllModules(values: Iterable<RichModule>) = apply { modules = values.toList() }
            fun build(): RichDynamicItem {
                check(!original.failBuild) { "simulated item build failure" }
                return RichDynamicItem(original.cardTypeValue, original.itemTypeValue, original.extend, modules)
            }
        }

        companion object {
            private val DEFAULT = RichDynamicItem()
            @JvmStatic fun getDefaultInstance(): RichDynamicItem = DEFAULT
            @JvmStatic fun newBuilder(original: RichDynamicItem): Builder = Builder(original)
        }
    }

    class RichExtend(
        private val origDynTypeValue: Int = 0,
        private val origName: String = "",
        private val uid: Long = 0L,
        private val dynIdStr: String = "",
        private val descList: List<RichDescription> = emptyList(),
        private val origDescList: List<RichDescription> = emptyList()
    ) {
        fun getOrigDynTypeValue(): Int = origDynTypeValue
        fun getOrigName(): String = origName
        fun getUid(): Long = uid
        fun getDynIdStr(): String = dynIdStr
        fun getDescList(): List<RichDescription> = descList
        fun getOrigDescList(): List<RichDescription> = origDescList
    }

    class RichDescription(
        private val typeValue: Int = 1,
        private val hasGoods: Boolean = false,
        private val origText: String = ""
    ) {
        fun getTypeValue(): Int = typeValue
        fun hasGoods(): Boolean = hasGoods
        fun getOrigText(): String = origText
    }

    class RichUserInfo(private val name: String, private val mid: Long) {
        fun getName(): String = name
        fun getMid(): Long = mid
    }

    class RichModuleAuthor(private val mid: Long = 0L, private val user: RichUserInfo? = null) {
        fun getMid(): Long = mid
        fun hasAuthor(): Boolean = user != null
        fun getAuthor(): RichUserInfo = user ?: RichUserInfo("", 0L)
    }

    class RichModuleDesc(private val text: String = "", private val descList: List<RichDescription> = emptyList()) {
        fun getText(): String = text
        fun getDescList(): List<RichDescription> = descList
    }

    class RichModuleTitle(private val title: String) {
        fun getTitle(): String = title
    }

    class RichWordNode(private val words: String) {
        fun getWords(): String = words
    }

    class RichLinkNode(
        private val hasGoodsItem: Boolean = false,
        private val linkTypeEnumValue: Int = 0,
        private val showText: RichWordNode? = null,
        private val linkPics: RichMdlDynDraw? = null
    ) {
        fun hasGoodsItem(): Boolean = hasGoodsItem
        fun getLinkTypeEnumValue(): Int = linkTypeEnumValue
        fun hasShowText(): Boolean = showText != null
        fun getShowText(): RichWordNode = showText ?: RichWordNode("")
        fun hasLinkPics(): Boolean = linkPics != null
        fun getLinkPics(): RichMdlDynDraw = linkPics ?: RichMdlDynDraw(emptyList())
    }

    class RichTextNode(
        private val word: RichWordNode? = null,
        private val link: RichLinkNode? = null,
        private val rawText: String = ""
    ) {
        fun hasWord(): Boolean = word != null
        fun getWord(): RichWordNode = word ?: RichWordNode("")
        fun hasLink(): Boolean = link != null
        fun getLink(): RichLinkNode = link ?: RichLinkNode()
        fun getRawText(): String = rawText
    }

    class RichTextParagraph(private val nodes: List<RichTextNode>) {
        fun getNodesList(): List<RichTextNode> = nodes
        fun getNodes(index: Int): RichTextNode = nodes[index]
    }

    class RichCardParagraph(
        private val bizTypeValue: Int = 0,
        private val additionalCard: RichAdditional? = null
    ) {
        fun getBizTypeValue(): Int = bizTypeValue
        fun hasAdditionalCard(): Boolean = additionalCard != null
        fun getAdditionalCard(): RichAdditional = additionalCard ?: RichAdditional()
    }

    class RichPicParagraph(private val pics: RichMdlDynDraw? = null) {
        fun hasPics(): Boolean = pics != null
        fun getPics(): RichMdlDynDraw = pics ?: RichMdlDynDraw(emptyList())
    }

    class RichParagraph(
        private val text: RichTextParagraph? = null,
        private val linkCard: RichCardParagraph? = null,
        private val pic: RichPicParagraph? = null
    ) {
        fun hasText(): Boolean = text != null
        fun getText(): RichTextParagraph = text ?: RichTextParagraph(emptyList())
        fun hasLinkCard(): Boolean = linkCard != null
        fun getLinkCard(): RichCardParagraph = linkCard ?: RichCardParagraph()
        fun hasPic(): Boolean = pic != null
        fun getPic(): RichPicParagraph = pic ?: RichPicParagraph()
    }

    class RichModuleParagraph(private val paragraph: RichParagraph? = null) {
        fun hasParagraph(): Boolean = paragraph != null
        fun getParagraph(): RichParagraph = paragraph ?: RichParagraph()
    }

    class RichModuleOpusSummary(
        private val title: RichParagraph? = null,
        private val summary: RichParagraph? = null,
        private val summaries: List<RichParagraph> = emptyList(),
        private val covers: List<RichMdlDynDrawItem> = emptyList()
    ) {
        fun hasTitle(): Boolean = title != null
        fun getTitle(): RichParagraph = title ?: RichParagraph()
        fun hasSummary(): Boolean = summary != null
        fun getSummary(): RichParagraph = summary ?: RichParagraph()
        fun getSummariesList(): List<RichParagraph> = summaries
        fun getSummaries(index: Int): RichParagraph = summaries[index]
        fun getCoversList(): List<RichMdlDynDrawItem> = covers
        fun getCovers(index: Int): RichMdlDynDrawItem = covers[index]
    }

    class RichMdlDynDrawTag(private val typeValue: Int) {
        fun getTypeValue(): Int = typeValue
    }

    class RichMdlDynDrawItem(private val tags: List<RichMdlDynDrawTag> = emptyList()) {
        fun getTagsList(): List<RichMdlDynDrawTag> = tags
        fun getTags(index: Int): RichMdlDynDrawTag = tags[index]
    }

    class RichMdlDynDraw(private val items: List<RichMdlDynDrawItem>) {
        fun getItemsList(): List<RichMdlDynDrawItem> = items
        fun getItems(index: Int): RichMdlDynDrawItem = items[index]
    }

    class RichMdlDynForward(private val item: RichDynamicItem?) {
        fun hasItem(): Boolean = item != null
        fun getItem(): RichDynamicItem = item ?: RichDynamicItem()
    }

    class RichMdlDynArchive(private val title: String) {
        fun getTitle(): String = title
    }

    class RichMdlDynCommon(private val title: String, private val desc: String, private val label: String) {
        fun getTitle(): String = title
        fun getDesc(): String = desc
        fun getLabel(): String = label
    }

    class RichModuleDynamic(
        private val dynDraw: RichMdlDynDraw? = null,
        private val dynForward: RichMdlDynForward? = null,
        private val dynArchive: RichMdlDynArchive? = null,
        private val dynCommon: RichMdlDynCommon? = null
    ) {
        fun hasDynDraw(): Boolean = dynDraw != null
        fun getDynDraw(): RichMdlDynDraw = dynDraw ?: RichMdlDynDraw(emptyList())
        fun hasDynForward(): Boolean = dynForward != null
        fun getDynForward(): RichMdlDynForward = dynForward ?: RichMdlDynForward(null)
        fun hasDynArchive(): Boolean = dynArchive != null
        fun getDynArchive(): RichMdlDynArchive = dynArchive ?: RichMdlDynArchive("")
        fun hasDynCommon(): Boolean = dynCommon != null
        fun getDynCommon(): RichMdlDynCommon = dynCommon ?: RichMdlDynCommon("", "", "")
    }

    class RichGoodsItem(private val title: String) {
        fun getTitle(): String = title
    }

    class RichAdditionGoods(private val rcmdDesc: String = "", private val items: List<RichGoodsItem> = emptyList()) {
        fun getRcmdDesc(): String = rcmdDesc
        fun getGoodsItemsList(): List<RichGoodsItem> = items
        fun getGoodsItems(index: Int): RichGoodsItem = items[index]
    }

    class RichAdditionCommon(
        private val headText: String = "",
        private val title: String = "",
        private val desc1: String = "",
        private val badge: String = ""
    ) {
        fun getHeadText(): String = headText
        fun getTitle(): String = title
        fun getDescText1(): String = desc1
        fun getBadge(): String = badge
    }

    class RichAdditionUp(private val title: String = "", private val badgeText: String = "") {
        fun getTitle(): String = title
        fun getBadgeText(): String = badgeText
    }

    class RichAdditional(
        private val typeValue: Int = 0,
        private val hasGoods: Boolean = false,
        private val hasUp: Boolean = false,
        private val hasToy: Boolean = false,
        private val goods: RichAdditionGoods? = null,
        private val common: RichAdditionCommon? = null,
        private val up: RichAdditionUp? = null
    ) {
        fun getTypeValue(): Int = typeValue
        fun hasGoods(): Boolean = hasGoods || goods != null
        fun getGoods(): RichAdditionGoods = goods ?: RichAdditionGoods()
        fun hasCommon(): Boolean = common != null
        fun getCommon(): RichAdditionCommon = common ?: RichAdditionCommon()
        fun hasUp(): Boolean = hasUp || up != null
        fun getUp(): RichAdditionUp = up ?: RichAdditionUp()
        fun hasToy(): Boolean = hasToy
    }

    class RichModule(
        private val moduleType: Int = 0,
        private val hasAd: Boolean = false,
        private val hasSneakingAd: Boolean = false,
        private val hasBanner: Boolean = false,
        private val moduleAuthor: RichModuleAuthor? = null,
        private val moduleDesc: RichModuleDesc? = null,
        private val moduleTitle: RichModuleTitle? = null,
        private val paragraph: RichModuleParagraph? = null,
        private val opusSummary: RichModuleOpusSummary? = null,
        private val moduleDynamic: RichModuleDynamic? = null,
        private val additional: RichAdditional? = null
    ) {
        fun getModuleTypeValue(): Int = moduleType
        fun hasModuleAd(): Boolean = hasAd
        fun hasModuleSneakingAd(): Boolean = hasSneakingAd
        fun hasModuleBanner(): Boolean = hasBanner
        fun hasModuleAuthor(): Boolean = moduleAuthor != null
        fun getModuleAuthor(): RichModuleAuthor = moduleAuthor ?: RichModuleAuthor()
        fun hasModuleDesc(): Boolean = moduleDesc != null
        fun getModuleDesc(): RichModuleDesc = moduleDesc ?: RichModuleDesc()
        fun hasModuleTitle(): Boolean = moduleTitle != null
        fun getModuleTitle(): RichModuleTitle = moduleTitle ?: RichModuleTitle("")
        fun hasModuleParagraph(): Boolean = paragraph != null
        fun getModuleParagraph(): RichModuleParagraph = paragraph ?: RichModuleParagraph()
        fun hasModuleOpusSummary(): Boolean = opusSummary != null
        fun getModuleOpusSummary(): RichModuleOpusSummary = opusSummary ?: RichModuleOpusSummary()
        fun hasModuleDynamic(): Boolean = moduleDynamic != null
        fun getModuleDynamic(): RichModuleDynamic = moduleDynamic ?: RichModuleDynamic()
        fun hasModuleAdditional(): Boolean = additional != null
        fun getModuleAdditional(): RichAdditional = additional ?: RichAdditional()
    }

    class LegacyMinimalAdditional(private val typeValue: Int) {
        fun getTypeValue(): Int = typeValue
    }

    class LegacyMinimalModule(private val additionalType: Int) {
        fun hasModuleAdditional(): Boolean = additionalType != 0
        fun getModuleAdditional(): LegacyMinimalAdditional = LegacyMinimalAdditional(additionalType)
    }

    class LegacyMinimalItem(private val modules: List<LegacyMinimalModule>) {
        fun getModulesList(): List<LegacyMinimalModule> = modules
    }
}

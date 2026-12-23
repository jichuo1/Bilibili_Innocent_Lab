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
import com.Bilibili_Innocent_Lab.xposedmodule.hook.config.LiveHomeRules
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.runtime.ContentFilterPipeline
import com.bilab.plugin.api.spi.ContentFilterExtension
import com.bilab.plugin.api.spi.FeedCardView
import com.bilab.plugin.api.spi.FilterDecision
import com.bilibili.pegasus.PegasusHolderData
import com.bilibili.pegasus.data.base.PegasusResponse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** 宿主对同一份响应反复调用 getItems()：过滤只做一次，交回的始终是同一个列表。 */
class HomeRecommendFilterMemoTest {
    private val loader = requireNotNull(javaClass.classLoader)

    private class Card(
        private val title: String,
        private val cardTypeValue: String = "small_cover_v2",
        private val adObject: java.lang.Object? = null
    ) : PegasusHolderData() {
        var titleReads = 0
        var cardTypeReads = 0
        var adInfoReads = 0
        override fun getTitle(): String {
            titleReads += 1
            return title
        }
        override fun getCardType(): String {
            cardTypeReads += 1
            return cardTypeValue
        }
        override fun getAdInfo(): java.lang.Object? {
            adInfoReads += 1
            return adObject
        }
    }

    private inner class Harness(
        liveRules: (() -> LiveHomeRules)? = null,
        removeAds: Boolean = false,
        removeBanner: Boolean = false,
        pluginPipeline: ContentFilterPipeline? = null
    ) {
        val registrar = ContentFilterTestRegistrar(loader)
        val evidence = mutableListOf<Triple<String, FeatureRuntimeStage, Int>>()
        init {
            val environment = HookEnvironment(
                "tv.danmaku.bili", loader, HookPointRegistry(loader), registrar,
                { _, _ -> }, { _, _ -> }, { _, _ -> },
                runtimeEvidence = { id, stage, count -> evidence += Triple(id, stage, count) }
            )
            val installed = HomeRecommendPurifyFeatureInstaller(
                removeAds = removeAds, removeCmV2 = false, removeBanner = removeBanner,
                removePictures = false, removeGamePromotions = false,
                titleFilterEnabled = true, rawTitleKeywords = "blocked",
                removeLive = false, removeCourses = false, removeVertical = false, removeLarge = false,
                minDurationSeconds = 0, maxDurationSeconds = 0,
                points = requireNotNull(VersionAdapter.locateHomeRecommendFeed(loader)),
                liveRules = liveRules,
                pluginPipeline = pluginPipeline
            ).install(environment)
            assertTrue(installed is FeatureInstallResult.Installed)
        }

        fun read(response: Any, source: List<*>) = registrar.items("home.recommend.purify.0", response, source)

        val appliedRemovals get() = evidence.filter {
            it.first == HomeRecommendPurifyFeatureInstaller.ID && it.second == FeatureRuntimeStage.APPLIED
        }.sumOf { it.third }
    }

    fun repeatedReadsOfOneResponseFilterOnceAndReturnTheSameList() {
        val h = Harness()
        val kept = Card("ordinary")
        val blocked = Card("blocked title")
        val source = listOf(kept, blocked)
        val response = PegasusResponse()
        val first = h.read(response, source)
        repeat(12) { assertSame(first, h.read(response, source)) }
        assertEquals(listOf(kept), first)
        assertEquals(1, kept.titleReads)
        assertEquals(1, blocked.titleReads)
        // 迁移前每次读取都会把同一张卡再计一次；现在一份响应只计一次。
        assertEquals(1, h.appliedRemovals)
    }

    fun hostWritesIntoTheReturnedListSurviveLaterReads() {
        val h = Harness()
        val source = listOf(Card("ordinary"), Card("blocked"))
        val response = PegasusResponse()
        @Suppress("UNCHECKED_CAST")
        val first = h.read(response, source) as MutableList<Any?>
        val injected = Card("host injected")
        first.add(0, injected)
        assertSame(injected, h.read(response, source).first())
    }

    fun aGrownSourceListIsFilteredAgain() {
        val h = Harness()
        val source = mutableListOf<Any?>(Card("ordinary"), Card("blocked"))
        val response = PegasusResponse()
        val first = h.read(response, source)
        val later = Card("blocked again")
        source += later
        val second = h.read(response, source)
        assertNotSame(first, second)
        assertEquals(1, second.size)
        assertEquals(1, later.titleReads)
    }

    fun replacedLiveRulesAreAppliedToALaterReadOfTheSameResponse() {
        var rules = LiveHomeRules(setOf("alpha"), VideoDurationRange(0, 0), VideoPlayCountRange(0, 0))
        val h = Harness(liveRules = { rules })
        val beta = Card("beta")
        val source = listOf(Card("alpha"), beta)
        val response = PegasusResponse()
        assertEquals(listOf(beta), h.read(response, source))
        rules = rules.copy(titles = setOf("beta"))
        assertEquals(1, h.read(response, source).size)
        assertTrue(h.read(response, source).none { it === beta })
    }

    fun anUnfilteredListIsStillTheHostsOwnInstance() {
        val h = Harness()
        val source = listOf(Card("ordinary"))
        val response = PegasusResponse()
        assertSame(source, h.read(response, source))
        assertSame(source, h.read(response, source))
    }

    fun replacingPluginFilterWithSameCountInvalidatesMemoAndReusesNativeReads() {
        val pipeline = ContentFilterPipeline()
        val firstHandle = pipeline.registerContentFilter("p1", object : ContentFilterExtension {
            override fun filterFeedCard(card: FeedCardView): FilterDecision =
                if (card.title == "alpha") FilterDecision.DROP else FilterDecision.KEEP
        })
        val h = Harness(removeAds = true, removeBanner = true, pluginPipeline = pipeline)
        val banner = Card("banner_title", cardTypeValue = "banner_v8")
        val alpha = Card("alpha")
        val beta = Card("beta")
        val source = listOf(banner, alpha, beta)
        val response = PegasusResponse()

        // 1. Banner 在廉价判定即短路，绝不触发后续 title/adInfo 反射；存活卡读 title 一次即同时服务原生与插件。
        assertEquals(listOf(beta), h.read(response, source))
        assertEquals(0, banner.titleReads)
        assertEquals(0, banner.adInfoReads)
        assertEquals(1, alpha.titleReads)
        assertEquals(1, beta.titleReads)

        // 2. 用另一个插件替换原插件（过滤器总数保持为 1）：修订令牌变更，缓存必须立即失效！
        firstHandle.close()
        pipeline.registerContentFilter("p2", object : ContentFilterExtension {
            override fun filterFeedCard(card: FeedCardView): FilterDecision =
                if (card.title == "beta") FilterDecision.DROP else FilterDecision.KEEP
        })
        assertEquals(listOf(alpha), h.read(response, source))
    }

    @org.junit.Test
    fun verifyAllCases() {
        fun runIsolated(block: (HomeRecommendFilterMemoTest) -> Unit) {
            val s = HomeRecommendFilterMemoTest()
            block(s)
        }
        runIsolated { s -> s.repeatedReadsOfOneResponseFilterOnceAndReturnTheSameList() }
        runIsolated { s -> s.hostWritesIntoTheReturnedListSurviveLaterReads() }
        runIsolated { s -> s.aGrownSourceListIsFilteredAgain() }
        runIsolated { s -> s.replacedLiveRulesAreAppliedToALaterReadOfTheSameResponse() }
        runIsolated { s -> s.anUnfilteredListIsStillTheHostsOwnInstance() }
        runIsolated { s -> s.replacingPluginFilterWithSameCountInvalidatesMemoAndReusesNativeReads() }
    }
}

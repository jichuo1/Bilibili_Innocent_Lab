// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.Bilibili_Innocent_Lab.xposedmodule.plugin

import com.Bilibili_Innocent_Lab.xposedmodule.hook.HookPointRegistry
import com.Bilibili_Innocent_Lab.xposedmodule.hook.config.SnapshotHookConfigSource
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.CommentFilterFeatureInstaller
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.DanmakuPurifyFeatureInstaller
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.DynamicPurifyFeatureInstaller
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.FeatureInstallResult
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.HomeRecommendPurifyFeatureInstaller
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.HookEnvironment
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.TestHookRegistrar
import com.Bilibili_Innocent_Lab.xposedmodule.hook.modern.FakeXposedFramework
import com.Bilibili_Innocent_Lab.xposedmodule.hook.modern.ModernHookRuntime
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.runtime.HostPluginCoordinator
import com.Bilibili_Innocent_Lab.xposedmodule.settings.remote.RemoteHookConfigContract
import com.bilab.plugin.api.spi.ContentFilterExtension
import com.bilab.plugin.api.spi.DanmakuBatchFilter
import com.bilab.plugin.api.spi.DanmakuBatchView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 验证仅安装非内容过滤插件（如 SponsorBlock / RIFE / AudioOrt / SR 分类器）时：
 * 1. `hasAuthorizedSession()` 为 `true`，不会触发插件包缓存误删；
 * 2. 内置开关全关的 4 个过滤安装器启动期传入 `null` 管道后均静默 `Skipped("disabled")`（零白装 Hook、零 `missing-adapter-point`）；
 * 3. 真正有内容或弹幕过滤插件首次注册（`0 -> 1`）时各自按需触发一次延迟激活。
 */
class PluginContentPipelineLazyActivationTest {

    private fun env(status: MutableList<Pair<String, String>>) = HookEnvironment(
        processName = "tv.danmaku.bili",
        classLoader = null,
        hookPoints = HookPointRegistry(null),
        registrar = TestHookRegistrar,
        logInfo = { _, _ -> },
        logError = { _, _ -> },
        reportStatus = { key, value -> status += key to value }
    )

    @Test
    fun nonFilterPluginSessionPreservesCacheAndSkipsUnusedFilterInstallersUntilFirstFilterRegisters() {
        val coordinator = HostPluginCoordinator()
        coordinator.admit("a".repeat(64), "tv.danmaku.bili")
        assertTrue(coordinator.hasAuthorizedSession())
        val pipeline = requireNotNull(coordinator.prepareContentPipeline())

        val status = mutableListOf<Pair<String, String>>()
        val dynamicCold = DynamicPurifyFeatureInstaller(
            keywordFilterEnabled = false,
            rawKeywords = "",
            authorFilterEnabled = false,
            rawAuthorRules = "",
            removePromotion = false,
            removeLockedChargeOnly = false,
            hideTopicList = false,
            removeLiveUpEntries = false,
            pluginPipeline = null
        ).install(env(status))
        val homeCold = HomeRecommendPurifyFeatureInstaller(
            removeAds = false,
            removeCmV2 = false,
            removeBanner = false,
            removePictures = false,
            removeGamePromotions = false,
            titleFilterEnabled = false,
            rawTitleKeywords = "",
            liveRules = null,
            removeLive = false,
            removeCourses = false,
            removeVertical = false,
            removeLarge = false,
            minDurationSeconds = 0,
            maxDurationSeconds = 0,
            minPlayCount = 0,
            maxPlayCount = 0,
            rawPublishTimeRule = "",
            points = null,
            pluginPipeline = null
        ).install(env(status))
        val commentCold = CommentFilterFeatureInstaller(
            keywordFilterEnabled = false,
            rawKeywords = "",
            minimumLevelFilterEnabled = false,
            minimumLevel = CommentFilterFeatureInstaller.DEFAULT_MIN_LEVEL,
            removeAtOnlyComments = false,
            userFilterEnabled = false,
            rawUserRules = "",
            points = null,
            pluginPipeline = null
        ).install(env(status))
        val danmakuCold = DanmakuPurifyFeatureInstaller(
            weightFilterEnabled = false,
            minimumWeight = 1,
            liveRules = null,
            removeVipColorful = false,
            pluginBatchFilters = { emptyList() },
            pluginFiltersEnabled = false,
            pluginPipeline = null
        ).install(env(status))

        assertEquals(FeatureInstallResult.Skipped("disabled"), dynamicCold)
        assertEquals(FeatureInstallResult.Skipped("disabled"), homeCold)
        assertEquals(FeatureInstallResult.Skipped("disabled"), commentCold)
        assertEquals(FeatureInstallResult.Skipped("disabled"), danmakuCold)
        assertTrue(status.none { it.second == "missing-adapter-point" })

        var contentActivated = 0
        var danmakuActivated = 0
        pipeline.addFirstContentFilterListener { contentActivated++ }
        pipeline.addFirstDanmakuFilterListener { danmakuActivated++ }

        val contentHandle = pipeline.registerContentFilter("plugin.content.demo", object : ContentFilterExtension {})
        assertNotNull(contentHandle)
        assertEquals(1, contentActivated)
        assertEquals(0, danmakuActivated)

        val danmakuHandle = pipeline.registerDanmakuBatchFilter("plugin.danmaku.demo", object : DanmakuBatchFilter {
            override fun filterBatch(view: DanmakuBatchView, actionsOut: ByteArray, colorsOut: IntArray): Boolean = false
        })
        assertNotNull(danmakuHandle)
        assertEquals(1, contentActivated)
        assertEquals(1, danmakuActivated)

        contentHandle.close()
        danmakuHandle.close()
        val reRegistered = pipeline.registerContentFilter("plugin.content.demo2", object : ContentFilterExtension {})
        assertEquals(1, contentActivated)
        reRegistered.close()
    }

    private fun HostPluginCoordinator.admit(digest: String, process: String) {
        acceptAuthorizedConfig(
            config = SnapshotHookConfigSource(mapOf(RemoteHookConfigContract.KEY_PLUGIN_INDEX_DIGEST to digest), 1L),
            targetPackage = "tv.danmaku.bili",
            processName = process,
            hostClassLoader = javaClass.classLoader!!,
            modernRuntime = ModernHookRuntime(FakeXposedFramework().xposed)
        )
    }
}

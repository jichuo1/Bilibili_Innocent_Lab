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
import com.Bilibili_Innocent_Lab.xposedmodule.hook.VersionAdapterTest
import com.Bilibili_Innocent_Lab.xposedmodule.hook.modern.HookExceptionPolicy
import com.Bilibili_Innocent_Lab.xposedmodule.hook.modern.ModernMemberHookCreator
import org.junit.Assert.assertEquals
import org.junit.Test

class PlayerQualityFeatureInstallerTest {

    private val statuses = mutableListOf<Pair<String, String>>()
    private val environment = HookEnvironment(
        processName = "tv.danmaku.bili",
        classLoader = javaClass.classLoader,
        hookPoints = HookPointRegistry(javaClass.classLoader),
        registrar = TestHookRegistrar,
        logInfo = { _, _ -> },
        logError = { _, _ -> },
        reportStatus = { channel, status -> statuses += channel to status }
    )

    fun `normalizes unknown qn to disabled`() {
        assertEquals(0, PlayerQualityConfig.normalize(-1))
        assertEquals(0, PlayerQualityConfig.normalize(999))
        assertEquals(80, PlayerQualityConfig.normalize(80))
    }

    fun `installs verified normal policy without claiming missing Story coverage`() {
        val result = PlayerQualityFeatureInstaller(
            qualityQn = 80,
            points = VersionAdapter.PlayerQualityPoints(
                VersionAdapter.HookPoint("gh6.h", "c", emptyList())
            )
        ).install(environment)

        assertEquals(FeatureInstallResult.Installed(5, complete = false), result)
        assertEquals(listOf("player_quality_status" to "partial:2/3"), statuses)
    }

    fun `host without Story does not add a missing family to coverage`() {
        val loader = object : ClassLoader(javaClass.classLoader) {
            override fun loadClass(name: String, resolve: Boolean): Class<*> {
                if (name == "com.bilibili.video.story.player.quality.StoryQualityService") throw ClassNotFoundException(name)
                return super.loadClass(name, resolve)
            }
        }
        val result = PlayerQualityFeatureInstaller(80, VersionAdapter.PlayerQualityPoints(
            VersionAdapter.HookPoint("gh6.h", "c", emptyList()))).install(environment.copy(classLoader = loader))
        assertEquals(FeatureInstallResult.Installed(5), result)
        assertEquals(listOf("player_quality_status" to "success"), statuses)
    }

    fun `keeps follow host configuration hook free`() {
        val result = PlayerQualityFeatureInstaller(
            qualityQn = 0,
            points = VersionAdapter.PlayerQualityPoints(
                VersionAdapter.HookPoint("gh6.h", "c", emptyList())
            )
        ).install(environment)

        assertEquals(FeatureInstallResult.Skipped("disabled"), result)
        assertEquals(listOf("player_quality_status" to "disabled"), statuses)
    }

    fun `a complete legacy wrapper can gain a distinct verified implementation`() {
        val wrapper = VersionAdapter.HookPoint("com.bilibili.playerbizcommon.utils.PlayerSettingHelper", "getDefaultQuality")
        val leaf = VersionAdapter.HookPoint("fixture.QualityPolicy", "get", emptyList())
        val initial = VersionAdapter.PlayerQualityPoints(wrapper)
        val installer = PlayerQualityFeatureInstaller(80, initial)
        val attempts = mutableListOf<String>()
        var failNext = true
        val env = environment.copy(classLoader = object : ClassLoader(null) {}, registrar = object : HookRegistrar by TestHookRegistrar {
            override fun adapted(id: String, point: VersionAdapter.HookPoint, exceptionPolicy: HookExceptionPolicy,
                                 block: ModernMemberHookCreator.() -> Unit) {
                attempts += point.className
                if (point == leaf && failNext) {
                    failNext = false
                    error("simulated registrar failure")
                }
            }
        })
        val baseline = VersionAdapterTest().result()
        val sameWrapper = baseline.copy(playerQuality = VersionAdapter.PlayerQualityPoints(wrapper.copy(paramClassNames = emptyList())))
        val discovered = baseline.copy(playerQuality = VersionAdapter.PlayerQualityPoints(leaf))
        assertEquals(FeatureInstallResult.Installed(1), installer.install(env))
        assertEquals(false, installer.prepareAdaptedRetry(sameWrapper))
        assertEquals(true, installer.prepareAdaptedRetry(discovered))
        assertEquals(FeatureInstallResult.Installed(1, complete = false), installer.install(env))
        assertEquals(true, installer.prepareAdaptedRetry(discovered))
        assertEquals(FeatureInstallResult.Installed(2), installer.install(env))
        assertEquals(false, installer.prepareAdaptedRetry(discovered))
        assertEquals(false, installer.prepareAdaptedRetry(sameWrapper))
        assertEquals(FeatureInstallResult.Installed(2), installer.install(env))
        assertEquals(listOf(wrapper.className, leaf.className, leaf.className), attempts)
    }

    @org.junit.Test
    fun verifyAllCases() {
        fun runIsolated(block: (PlayerQualityFeatureInstallerTest) -> Unit) {
            val s = PlayerQualityFeatureInstallerTest()
            block(s)
        }
        runIsolated { s -> s.`normalizes unknown qn to disabled`() }
        runIsolated { s -> s.`installs verified normal policy without claiming missing Story coverage`() }
        runIsolated { s -> s.`host without Story does not add a missing family to coverage`() }
        runIsolated { s -> s.`keeps follow host configuration hook free`() }
        runIsolated { s -> s.`a complete legacy wrapper can gain a distinct verified implementation`() }
    }
}

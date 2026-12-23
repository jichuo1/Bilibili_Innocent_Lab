// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature

import com.Bilibili_Innocent_Lab.xposedmodule.hook.VersionAdapter
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.NormalQualityLocator
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.StoryQualityHostAccess
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.StoryQualityLocator

/** 普通默认入口与 Story 会话各自安装；部分家族失败保留在覆盖分母中。 */
internal class PlayerQualityFeatureInstaller(
    qualityQn: Int,
    points: VersionAdapter.PlayerQualityPoints?
) : AdaptRetryableInstaller {

    override val id: String = ID
    private val normalizedQn = PlayerQualityConfig.normalize(qualityQn)
    private val runtime = StoryQualityRuntime(normalizedQn)
    private val story = StoryQualityFeatureHooks(runtime)
    private val normal = NormalQualityFeatureHooks { story.globalTarget(normalizedQn) }
    private var currentPoints = points
    private val installedGlobalPoints = mutableSetOf<VersionAdapter.HookPoint>()
    // Older caches can omit the parameter list. The default quality entry always has signature ()I.
    private fun globalPoint() = currentPoints?.defaultQualityMethod?.let { point ->
        if (point.paramClassNames == null) point.copy(paramClassNames = emptyList()) else point
    }
    private var storyApplicable = true
    private var legacyNormalApplicable = false
    private var modernNormalApplicable = false
    private val normalApplicable: Boolean get() = legacyNormalApplicable || modernNormalApplicable
    @get:Synchronized val requiresAdaptationRetry: Boolean get() = normalizedQn != 0 &&
        (globalPoint() !in installedGlobalPoints || storyApplicable && !story.complete || normalApplicable && !normal.complete)
    override val isAdaptationRetryPending: Boolean get() = requiresAdaptationRetry

    @Synchronized override fun prepareAdaptedRetry(adapted: VersionAdapter.AdaptResult?): Boolean {
        if (normalizedQn == 0) return false
        // Even an already-working wrapper may gain a separately called implementation after cold DEX discovery.
        currentPoints = VersionAdapter.mergePlayerQuality(adapted?.playerQuality, currentPoints)
        return requiresAdaptationRetry
    }

    @Synchronized override fun install(environment: HookEnvironment): FeatureInstallResult {
        if (normalizedQn == 0) {
            environment.reportStatus(CHANNEL_STATUS, "disabled")
            return FeatureInstallResult.Skipped("disabled")
        }
        if (environment.processName != TARGET_PACKAGE) {
            return FeatureInstallResult.Skipped("non-main-process")
        }
        val current = currentPoints
        val loader = environment.classLoader
        legacyNormalApplicable = NormalQualityLocator.applicable(current?.defaultQualityMethod)
        modernNormalApplicable = !legacyNormalApplicable &&
            NormalQualityLocator.applicableModern(loader, current?.defaultQualityMethod, current?.normalAutoSwitch)
        if (legacyNormalApplicable && !normal.complete && loader != null) {
            NormalQualityLocator.resolve(loader)?.let { normal.install(environment, it) }
        } else if (modernNormalApplicable && !normal.complete && loader != null) {
            NormalQualityLocator.resolveAutoSwitch(loader, current?.normalAutoSwitch)
                ?.let { normal.installAutoSwitch(environment, it) }
        }
        storyApplicable = loader == null || StoryQualityLocator.applicable(loader)
        if (storyApplicable && !story.complete && loader != null) {
            val roles = StoryQualityLocator.resolve(loader, current?.story)
            val access = roles?.let { StoryQualityHostAccess.resolve(loader, it) }
            if (access != null) story.install(environment, access)
        }
        val point = globalPoint()
        if (point != null && point !in installedGlobalPoints) {
            runCatching {
                environment.registrar.adapted("player.default_quality", point) {
                    before {
                        story.globalTarget(normalizedQn)?.let { qn ->
                            runCatching { environment.reportRuntimeEvidence(ID, FeatureRuntimeStage.OBSERVED) }
                            result = qn
                            runCatching { environment.reportRuntimeEvidence(ID, FeatureRuntimeStage.APPLIED) }
                        }
                    }
                }
                installedGlobalPoints.add(point)
            }.onFailure {
                environment.logError("player_quality_registration", "[BIL] 播放器默认画质入口注册失败")
            }
        }
        val globalInstalled = point in installedGlobalPoints
        val installed = (if (globalInstalled) 1 else 0) + (if (story.complete) 1 else 0) +
            (if (normal.complete) 1 else 0)
        val expected = 1 + (if (storyApplicable) 1 else 0) + (if (normalApplicable) 1 else 0)
        val hookCount = installedGlobalPoints.size + story.hookCount + normal.hookCount
        val status = when {
            installed == expected -> "success"
            hookCount > 0 -> "partial:$installed/$expected"
            else -> "missing-adapter-point"
        }
        environment.reportStatus(CHANNEL_STATUS, status)
        if (hookCount == 0) return FeatureInstallResult.Skipped("missing-adapter-point")
        environment.reportRuntimeEvidence(ID, FeatureRuntimeStage.ADAPTED)
        environment.logInfo("player_quality_ok", "[BIL] 默认画质家族安装: $installed/$expected")
        return FeatureInstallResult.Installed(hookCount, installed == expected)
    }

    companion object {
        const val ID = "player_default_quality"
        private const val TARGET_PACKAGE = "tv.danmaku.bili"
        private const val CHANNEL_STATUS = "player_quality_status"
    }
}

// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature

import android.app.Activity
import android.app.Instrumentation
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.SponsorStoryAccess
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.sponsor.SponsorDetailHandoff
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.sponsor.SponsorSegmentRepository
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.sponsor.StorySponsorSessions
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.KavaMemberLookup as Lookup
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Story（竖屏短视频）的商单跳过。独立的安装器与诊断 id：和详情页的 `sponsorblock` 分开报告，
 * Story 结构缺失不会改变详情页功能的状态，反之亦然。所有宿主成员都直接按稳定名称或类型解析，不需要语义 DEX 兜底，也就没有适配缓存。
 */
internal class SponsorBlockStoryFeatureInstaller(
    private val enabled: Boolean,
    private val automatic: Boolean,
    private val seekBarHighlight: Boolean,
    private val detailHandoffEnabled: Boolean = false,
    private val detailHandoff: SponsorDetailHandoff? = null,
    private val repository: () -> SponsorSegmentRepository
) : FeatureInstaller {
    constructor(
        enabled: Boolean,
        automatic: Boolean,
        seekBarHighlight: Boolean,
        repository: () -> SponsorSegmentRepository
    ) : this(enabled, automatic, seekBarHighlight, false, null, repository)

    constructor(
        enabled: Boolean,
        automatic: Boolean,
        repository: () -> SponsorSegmentRepository
    ) : this(enabled, automatic, true, false, null, repository)
    private val registrationStarted = AtomicBoolean(false)
    override val id = ID

    override fun install(environment: HookEnvironment): FeatureInstallResult {
        val detailHandoffOnly = !enabled && detailHandoffEnabled
        if (!enabled && !detailHandoffEnabled) return FeatureInstallResult.Skipped("disabled")
        if (environment.processName != "tv.danmaku.bili") {
            return FeatureInstallResult.Skipped(if (detailHandoffOnly) "disabled" else "non-main-process")
        }
        val loader = environment.classLoader ?: return FeatureInstallResult.Skipped(
            if (detailHandoffOnly) "disabled" else "missing-class-loader"
        )
        val access = SponsorStoryAccess.resolve(loader) ?: run {
            if (!detailHandoffOnly) {
                environment.reportStatus(STATUS, MISSING)
                return FeatureInstallResult.Skipped(MISSING)
            }
            return FeatureInstallResult.Skipped("disabled")
        }
        val lifecycle = listOf("callActivityOnResume", "callActivityOnPause", "callActivityOnDestroy").map { name ->
            Lookup.methodOrNull(Instrumentation::class.java, name, Activity::class.java)?.takeIf {
                it.returnType == Void.TYPE && it.parameterTypes.toList() == listOf(Activity::class.java)
            } ?: return FeatureInstallResult.Skipped(if (detailHandoffOnly) "disabled" else "missing-story-lifecycle")
        }
        // 注册开始后不重放部分 Hook，也不重复创建会话。
        if (!registrationStarted.compareAndSet(false, true)) {
            return FeatureInstallResult.Skipped(if (detailHandoffOnly) "disabled" else "already-registered")
        }
        if (detailHandoffOnly) {
            // 仅做详情页->竖屏全屏同视频交接时，故障归属与运行期证据全部归回 "sponsorblock"，
            // 且绝不上报 sponsorblock_story_status，确保未开短视频商单用户的诊断如实保持 DISABLED。
            val baseLogError = environment.rootLogError ?: environment.logError
            val reattributed = environment.copy(
                registrar = FeatureScopedRegistrar(environment.registrar.rootRegistrar, SponsorBlockFeatureInstaller.ID),
                logError = { key, message ->
                    if (environment.runtimePhase?.invoke() == true) {
                        environment.reportRuntimeEvidence(SponsorBlockFeatureInstaller.ID, FeatureRuntimeStage.ERROR)
                    }
                    baseLogError(key, message)
                }
            )
            StorySponsorSessions(
                reattributed,
                access,
                automatic,
                repository(),
                featureId = SponsorBlockFeatureInstaller.ID,
                seekBarHighlight = seekBarHighlight,
                detailHandoffOnly = true,
                detailHandoff = detailHandoff,
                hookIdPrefix = "${SponsorBlockFeatureInstaller.ID}.story_handoff"
            ).install(lifecycle)
            return FeatureInstallResult.Skipped("disabled")
        }
        val count = StorySponsorSessions(
            environment,
            access,
            automatic,
            repository(),
            ID,
            seekBarHighlight,
            detailHandoffOnly = false,
            detailHandoff = detailHandoff
        ).install(lifecycle)
        environment.reportStatus(STATUS, "success")
        return FeatureInstallResult.Installed(count)
    }

    companion object {
        const val ID = "sponsorblock_story"
        const val STATUS = "sponsorblock_story_status"
        const val MISSING = "missing-story-structure"
    }
}

// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature

import com.Bilibili_Innocent_Lab.xposedmodule.hook.VersionAdapter.HookPoint
import io.github.jichuo1.meguviz.hook.api.ParameterAccess
import java.lang.reflect.Method

/** 清理结束页回复及合并后的播放器列表；getter 独立后备。任一路解析/注册失败都不会撤掉另一条防线。 */
internal class PlayerEndPageRecommendFeatureInstaller(
    private val enabled: Boolean,
    private val cachedPoints: () -> HookPoint? = { null },
    private val kmpGrpcWireEngine: HookPoint? = null,
    private val kmpGrpcWireEngineProvider: () -> HookPoint? = { kmpGrpcWireEngine },
    private val resolve: (ClassLoader?) -> PlayerEndPageRecommendLocator.Access? = PlayerEndPageRecommendLocator::resolve
) : FeatureInstaller {
    override val id = ID
    private val registered = linkedSetOf<Method>()
    private val response = PlayerEndPageResponseHooks(PlayerEndPageResponseHooks.Mode.ALL)
    private var directAccess: PlayerEndPageRecommendLocator.Access? = null
    private var replyPolicy: PlayerEndPageRecommendPolicy? = null
    private var initialRun = false
    private var retryConsumed = false
    @Volatile var requiresAdaptationRetry = false
        private set
    override val capabilityIds: List<String> get() = if (enabled) listOf(ID) else emptyList()

    @Synchronized
    override fun install(environment: HookEnvironment): FeatureInstallResult {
        fun skipped(reason: String): FeatureInstallResult.Skipped {
            requiresAdaptationRetry = false
            environment.reportStatus(STATUS, reason)
            val result = FeatureInstallResult.Skipped(reason)
            environment.reportCapability(ID, result)
            return result
        }
        if (!enabled) return skipped("disabled")
        if (environment.processName != "tv.danmaku.bili") return skipped("non-main-process")
        val direct = directAccess ?: resolve(environment.classLoader)?.also { directAccess = it }
            ?: return skipped("missing-host-structure")
        val access = if (direct.mergedList != null) direct else direct.copy(
            mergedList = PlayerEndPageRecommendLocator.cachedMerger(environment.classLoader, cachedPoints()))
        val policy = replyPolicy?.takeIf { it.canCopy } ?: PlayerEndPageRecommendPolicy(direct).also { replyPolicy = it }
        val channels = if (policy.canCopy) response.install(environment, access, kmpGrpcWireEngineProvider(), policy::clean)
            else PlayerEndPageResponseHooks.Coverage(0, false, false, false)
        var installed = channels.javaInstalled
        fun observed() = environment.reportRuntimeEvidence(ID, FeatureRuntimeStage.OBSERVED)
        fun applied(count: Int) = environment.reportRuntimeEvidence(ID, FeatureRuntimeStage.APPLIED, count)
        fun register(path: String, method: Method?, block: com.Bilibili_Innocent_Lab.xposedmodule.hook.modern.ModernMemberHookCreator.() -> Unit) {
            if (method == null) return
            if (method in registered) { installed++; return }
            runCatching {
                environment.registrar.exact("$ID.$path", method.declaringClass, method.name, *method.parameterTypes, block = block)
                registered += method
                installed++
            }.onFailure { environment.logError("${ID}_$path", "[BIL] 结束页推荐入口注册失败") }
        }
        register("merged-list", access.mergedList) {
            after(ParameterAccess.NO_ARGS) {
                if (hasThrowable) return@after
                val original = result as? List<*> ?: return@after
                observed()
                if (original.isNotEmpty()) {
                    result = emptyList<Any>()
                    if ((result as? List<*>)?.isEmpty() == true) applied(original.size)
                }
            }
        }
        register("list", access.list) {
            after {
                if (hasThrowable || policy.transformingResponse) return@after
                val original = result as? List<*> ?: return@after
                observed()
                if (original.isNotEmpty()) {
                    result = emptyList<Any>()
                    if ((result as? List<*>)?.isEmpty() == true) applied(original.size)
                }
            }
        }
        register("count", access.count) {
            after {
                if (hasThrowable || policy.transformingResponse) return@after
                val original = result as? Int ?: return@after
                observed()
                if (original > 0) { result = 0; if (result == 0) applied(original) }
            }
        }
        if (initialRun) {
            retryConsumed = true
            requiresAdaptationRetry = false
        } else {
            initialRun = true
            requiresAdaptationRetry = !retryConsumed && (access.mergedList == null || channels.needsRetry)
        }
        if (installed == 0 && !channels.kotlinInstalled) return skipped("no-safe-hook-point")
        val reportedInstalled = if (installed > 0) installed else 1
        val expected = PlayerEndPageRecommendLocator.EXPECTED_PATHS
        environment.reportCapabilityCoverage(ID, true, reportedInstalled, expected)
        environment.reportStatus(STATUS, if (reportedInstalled == expected) "success" else "partial:$reportedInstalled/$expected")
        environment.reportRuntimeEvidence(ID, FeatureRuntimeStage.ADAPTED)
        return FeatureInstallResult.Installed(reportedInstalled, complete = reportedInstalled == expected)
    }

    companion object {
        const val ID = "player_end_page_recommend"
        private const val STATUS = "player_end_page_recommend_status"
    }
}

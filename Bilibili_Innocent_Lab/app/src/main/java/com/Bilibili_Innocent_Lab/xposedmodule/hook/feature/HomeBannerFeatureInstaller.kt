// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature

import android.view.View
import com.Bilibili_Innocent_Lab.xposedmodule.hook.VersionAdapter
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.KavaMemberLookup
import java.util.Collections

/** 收起首页 V8Banner 以及极旧版本的容器数据入口。 */
internal class HomeBannerFeatureInstaller(
    private val enabled: Boolean,
    private val point: VersionAdapter.BannerPoint?,
    /** 返回 true 表示轮播专用父壳已完整收起；false 表示只安全收起了目标 Banner。 */
    private val collapseBanner: (View) -> Boolean
) : FeatureInstaller {

    override val id: String = ID
    override val capabilityIds: List<String> get() = if (enabled) listOf("home_banner_view") else emptyList()

    override fun install(environment: HookEnvironment): FeatureInstallResult {
        if (!enabled) {
            environment.reportStatus(CHANNEL_STATUS, "disabled")
            return FeatureInstallResult.Skipped("disabled")
        }
        if (environment.processName != TARGET_PACKAGE) {
            environment.reportCapability("home_banner_view", FeatureInstallResult.Skipped("non-main-process"))
            environment.reportStatus(CHANNEL_STATUS, "non-main-process")
            return FeatureInstallResult.Skipped("non-main-process")
        }

        val viewEnvironment = environment.forCapabilityRuntime("home_banner_view")
        val results = LinkedHashMap<String, Boolean>()
        val bannerPoint = point
        if (bannerPoint != null) {
            val bannerClass = KavaMemberLookup.classOrNull(
                environment.classLoader,
                bannerPoint.bannerClassName
            )
            bannerPoint.lifecycleMethods.forEachIndexed { index, lifecyclePoint ->
                val key = "${lifecyclePoint.className}#${lifecyclePoint.methodName}"
                runCatching {
                    environment.registrar.adapted("home_banner.lifecycle.$index", lifecyclePoint) {
                        after {
                            val banner = instance as? View ?: return@after
                            if (bannerClass?.isInstance(banner) != true) return@after
                            if (
                                lifecyclePoint.methodName == "onVisibilityChanged" &&
                                (argOrNull(1) as? Int) != View.VISIBLE
                            ) return@after
                            viewEnvironment.reportRuntimeEvidence("home_banner_view", FeatureRuntimeStage.OBSERVED)
                            if (collapseBanner(banner)) {
                                viewEnvironment.reportRuntimeEvidence("home_banner_view", FeatureRuntimeStage.APPLIED)
                            } else {
                                environment.logInfo(
                                    "banner_parent_unsafe",
                                    "[BIL] Banner 已隐藏，但父容器结构未知，已停止向上收起"
                                )
                            }
                        }
                    }
                    results[key] = true
                }.onFailure { throwable ->
                    results[key] = false
                    environment.logInfo(
                        "banner_adapter_${lifecyclePoint.methodName}_err",
                        "[BIL] Banner Adapter 入口失败: $throwable"
                    )
                }
            }
        }

        val ready = results.any { (key, registered) ->
            registered && key.endsWith("#onAttachedToWindow")
        }
        val successfulPaths = results.count { it.value }
        val complete = ready && results.values.all { it }
        environment.reportCapability("home_banner_view",
            if (successfulPaths > 0) FeatureInstallResult.Installed(successfulPaths,
                complete = complete)
            else FeatureInstallResult.Skipped("no_required_hook_point"))
        environment.reportStatus(CHANNEL_STATUS, if (complete) "success" else if (ready) "partial:$successfulPaths/${results.size}" else "failed")
        if (ready) {
            environment.reportRuntimeEvidence(ID, FeatureRuntimeStage.ADAPTED)
            environment.logInfo("banner_ok", "[BIL] Banner Adapter 已注册 V8Banner 收起入口")
            return FeatureInstallResult.Installed(successfulPaths, complete)
        }
        environment.logError("banner_failed", "[BIL] Banner Adapter 未找到可用入口")
        return FeatureInstallResult.Skipped("no_required_hook_point")
    }

    companion object {
        const val ID = "home_banner"
        private const val TARGET_PACKAGE = "tv.danmaku.bili"
        private const val CHANNEL_STATUS = "banner_ad_status"
        private const val DEDICATED_CONTAINER_CLASS =
            "com.bilibili.pegasus.holders.bannerv8.BannerV8Container"
        private const val INDICATOR_CLASS =
            "com.bilibili.app.comm.list.widget.swiper.CircleIndicator"

        /**
         * 通用父布局只有在子节点全部属于目标 Banner/轮播指示器时才视为专用壳；
         * 精确的 BannerV8Container 本身即是专用壳，可以兼容其内部装饰节点扩展。
         */
        internal fun isDedicatedBannerShell(
            parentClassName: String,
            childClassNames: List<String>,
            bannerClassName: String
        ): Boolean {
            if (parentClassName == DEDICATED_CONTAINER_CLASS) return true
            if (childClassNames.size !in 1..MAX_GENERIC_SHELL_CHILDREN) return false
            if (bannerClassName !in childClassNames) return false
            return childClassNames.all { name ->
                name == bannerClassName || name == INDICATOR_CLASS
            }
        }

        private const val MAX_GENERIC_SHELL_CHILDREN = 3
    }
}

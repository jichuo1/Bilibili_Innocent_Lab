// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature

import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.detail.DetailAutoExpandPolicy
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.KavaMemberLookup
import java.lang.ref.WeakReference
import java.util.Collections
import java.util.WeakHashMap
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 进入视频详情页时自动展开视频标题与简介/标签区域（独立开关，默认关闭）。
 *
 * 设计要点：
 * - 仅在视频详情页初始化/切换新视频时把展开状态置为 `true`，不干预后续点击切换，
 *   因此用户点击标题/箭头手动收起后保持收起；
 * - 同时覆盖 Theseus（View 版，8.84–9.25+）与 Theseus2（Compose 版，9.25+），
 *   全部按稳定锚点类与结构签名定位，不硬编码版本码或混淆字母类名；
 * - 弱引用缓存 `WeakHashMap<Any, WeakReference<Any>>` 绑定服务实例与展开状态流，
 *   零 View/Activity/Service 泄漏。
 */
internal class DetailAutoExpandFeatureInstaller(
    private val enabled: Boolean
) : FeatureInstaller {

    override val id: String = ID
    override val capabilityIds: List<String> = if (enabled) listOf(ID) else emptyList()

    override fun install(environment: HookEnvironment): FeatureInstallResult {
        if (!enabled) {
            environment.reportStatus(CHANNEL_STATUS, "disabled")
            return FeatureInstallResult.Skipped("disabled")
        }
        if (environment.processName != TARGET_PACKAGE) {
            return FeatureInstallResult.Skipped("non-main-process")
        }
        val loader = environment.classLoader ?: return missing(environment, "missing-class-loader")

        val loggedError = AtomicBoolean(false)
        val observedOnce = AtomicBoolean(false)
        fun markObserved() {
            if (observedOnce.compareAndSet(false, true)) {
                environment.reportRuntimeEvidence(ID, FeatureRuntimeStage.OBSERVED)
            }
        }
        fun markApplied() {
            markObserved()
            environment.reportRuntimeEvidence(ID, FeatureRuntimeStage.APPLIED)
        }
        fun logFailure(stage: String, err: Throwable) {
            environment.reportRuntimeEvidence(ID, FeatureRuntimeStage.ERROR)
            if (loggedError.compareAndSet(false, true)) {
                environment.logError(
                    "${ID}_$stage",
                    "[BIL] 自动展开视频详情异常($stage): ${err.javaClass.simpleName}"
                )
            }
        }

        var expected = 0
        var installed = 0

        // 1. Theseus (View 版，8.84–9.25+ 均存在)
        expected++
        if (installTheseusFamily(environment, loader, ::markApplied, ::logFailure)) {
            installed++
        }

        // 2. Theseus2 (Compose 版，9.25+ 存在时计入分母并安装)
        val theseus2Lambda = KavaMemberLookup.classOrNull(
            loader,
            DetailAutoExpandPolicy.THESEUS2_CREATE_HEADLINE_LAMBDA_CLASS
        )
        if (theseus2Lambda != null) {
            expected++
            if (installTheseus2Family(environment, loader, theseus2Lambda, ::markApplied, ::logFailure)) {
                installed++
            }
        }

        environment.reportCapabilityCoverage(ID, true, installed, expected)
        if (installed == 0) {
            environment.reportStatus(CHANNEL_STATUS, "missing-targets")
            return FeatureInstallResult.Skipped("missing-detail-auto-expand-targets")
        }
        environment.reportRuntimeEvidence(ID, FeatureRuntimeStage.ADAPTED)
        val complete = installed == expected
        environment.reportStatus(CHANNEL_STATUS, if (complete) "success" else "partial:$installed/$expected")
        return FeatureInstallResult.Installed(installed, complete = complete)
    }

    private fun installTheseusFamily(
        environment: HookEnvironment,
        loader: ClassLoader,
        onApplied: () -> Unit,
        onError: (String, Throwable) -> Unit
    ): Boolean {
        val serviceClass = KavaMemberLookup.classOrNull(loader, DetailAutoExpandPolicy.THESEUS_HEADLINE_SERVICE_CLASS)
            ?: return false
        val runningUiClass = KavaMemberLookup.classOrNull(loader, DetailAutoExpandPolicy.RUNNING_UI_COMPONENT_CLASS)
            ?: return false
        val headlineFlowLambdaClass = KavaMemberLookup.classOrNull(
            loader,
            DetailAutoExpandPolicy.THESEUS_HEADLINE_FLOW_TRANSFORM_CLASS
        ) ?: return false
        val flowKtClass = KavaMemberLookup.classOrNull(loader, DetailAutoExpandPolicy.FLOW_KT_CLASS)
            ?: return false
        val flowClass = KavaMemberLookup.classOrNull(loader, DetailAutoExpandPolicy.FLOW_CLASS)
            ?: return false
        val stateFlowClass = KavaMemberLookup.classOrNull(loader, DetailAutoExpandPolicy.STATE_FLOW_CLASS)
            ?: return false
        val mutableStateFlowClass = KavaMemberLookup.classOrNull(loader, DetailAutoExpandPolicy.MUTABLE_STATE_FLOW_CLASS)
            ?: return false
        val function4Class = KavaMemberLookup.classOrNull(loader, DetailAutoExpandPolicy.FUNCTION4_CLASS)
            ?: return false
        val setValueMethod = DetailAutoExpandPolicy.resolveMutableStateFlowSetValue(mutableStateFlowClass)
            ?: return false

        val createMethods = DetailAutoExpandPolicy.resolveTheseusCreateMethods(serviceClass, runningUiClass)
        if (createMethods.isEmpty()) return false

        val activeService = ThreadLocal<Any?>()
        val expandFlowByService = Collections.synchronizedMap(WeakHashMap<Any, WeakReference<Any>>())

        val combineHooked = runCatching {
            environment.registrar.exact(
                "$ID.theseus.combine",
                flowKtClass,
                "combine",
                flowClass,
                flowClass,
                flowClass,
                function4Class
            ) {
                before {
                    val transform = argOrNull(3) ?: return@before
                    if (transform.javaClass != headlineFlowLambdaClass) return@before
                    val service = activeService.get() ?: return@before
                    val expandCandidate = argOrNull(0) ?: return@before
                    val mutableFlow = DetailAutoExpandPolicy.unwrapMutableStateFlow(
                        expandCandidate,
                        mutableStateFlowClass,
                        stateFlowClass
                    ) ?: return@before
                    expandFlowByService[service] = WeakReference(mutableFlow)
                }
            }
            true
        }.getOrElse {
            onError("theseus_combine", it)
            false
        }
        if (!combineHooked) return false

        var hookedCreators = 0
        createMethods.forEachIndexed { idx, method ->
            val ok = runCatching {
                environment.registrar.exact(
                    "$ID.theseus.create.$idx",
                    serviceClass,
                    method.name,
                    *method.parameterTypes
                ) {
                    before {
                        activeService.set(instance)
                    }
                    after {
                        val current = instance
                        activeService.remove()
                        if (hasThrowable || current == null) return@after
                        val expandFlow = expandFlowByService[current]?.get() ?: return@after
                        runCatching {
                            setValueMethod.invoke(expandFlow, true)
                            onApplied()
                        }.onFailure { onError("theseus_expand", it) }
                    }
                }
                true
            }.getOrElse {
                onError("theseus_create_$idx", it)
                false
            }
            if (ok) hookedCreators++
        }
        return hookedCreators == createMethods.size
    }

    private fun installTheseus2Family(
        environment: HookEnvironment,
        loader: ClassLoader,
        theseus2Lambda: Class<*>,
        onApplied: () -> Unit,
        onError: (String, Throwable) -> Unit
    ): Boolean {
        val serviceClass = DetailAutoExpandPolicy.resolveTheseus2ServiceClass(theseus2Lambda) ?: return false
        val headlineDataClass = KavaMemberLookup.classOrNull(loader, DetailAutoExpandPolicy.THESEUS2_HEADLINE_DATA_CLASS)
            ?: return false
        val createMethod = DetailAutoExpandPolicy.resolveTheseus2CreateHeadlineMethod(serviceClass, headlineDataClass)
            ?: return false
        val setExpandedMethod = DetailAutoExpandPolicy.resolveTheseus2SetExpandedMethod(serviceClass)
            ?: return false

        return runCatching {
            environment.registrar.exact(
                "$ID.theseus2.create_headline",
                serviceClass,
                createMethod.name,
                *createMethod.parameterTypes
            ) {
                after {
                    if (hasThrowable) return@after
                    val service = instance ?: return@after
                    runCatching {
                        setExpandedMethod.invoke(service, true)
                        onApplied()
                    }.onFailure { onError("theseus2_expand", it) }
                }
            }
            true
        }.getOrElse {
            onError("theseus2_create", it)
            false
        }
    }

    private fun missing(environment: HookEnvironment, reason: String): FeatureInstallResult {
        environment.reportCapabilityCoverage(ID, true, 0, 1)
        environment.reportStatus(CHANNEL_STATUS, reason)
        return FeatureInstallResult.Skipped(reason)
    }

    companion object {
        const val ID = "detail_auto_expand"
        private const val CHANNEL_STATUS = "detail_auto_expand_status"
        private const val TARGET_PACKAGE = "tv.danmaku.bili"
    }
}

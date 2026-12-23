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
import io.github.jichuo1.meguviz.hook.api.ParameterAccess
import java.lang.ref.WeakReference
import java.util.ArrayDeque
import java.util.Collections
import java.util.WeakHashMap
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * 进入视频详情页时自动展开视频标题与简介/标签区域（独立开关，默认关闭）。
 *
 * 设计要点：
 * - **每视频/每状态流只自动展开一次**：首次进入时把展开态由 `false` 置为 `true`，
 *   后续页面重建、旋转、Compose 重组或同服务再次装配组件时绝不覆盖用户手动收起；
 * - **热路径零退化**：`FlowKt.combine` 挂接前先经过进程级 `activeCreateDepth == 0` 原子快路径短路
 *   且使用 `ParameterAccess.READ_ARGS_VIEW`，非详情页装配调用零参数读取/零分配；
 * - **全代家族覆盖**：同时覆盖 Theseus（View 版，8.84–9.25+）与 Theseus2（Compose 版，9.25+），
 *   零版本号分支、零硬编码混淆名，弱键表防任何 View/Activity/Service 强引用泄漏。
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

        val loggedStages = ConcurrentHashMap.newKeySet<String>()
        val observedOnce = AtomicBoolean(false)
        val appliedOnce = AtomicBoolean(false)
        fun markObserved() {
            if (observedOnce.compareAndSet(false, true)) {
                environment.reportRuntimeEvidence(ID, FeatureRuntimeStage.OBSERVED)
            }
        }
        fun markApplied() {
            markObserved()
            if (appliedOnce.compareAndSet(false, true)) {
                environment.reportRuntimeEvidence(ID, FeatureRuntimeStage.APPLIED)
            }
        }
        fun logFailure(stage: String, err: Throwable) {
            environment.reportRuntimeEvidence(ID, FeatureRuntimeStage.ERROR)
            if (loggedStages.add(stage)) {
                environment.logError(
                    "${ID}_$stage",
                    "[BIL] 自动展开视频详情异常($stage): ${err.javaClass.simpleName}"
                )
            }
        }

        var expected = 0
        var installed = 0

        // 1. Theseus (View 版，8.84–9.25+ 均存在，始终留在分母)
        expected++
        if (installTheseusFamily(environment, loader, ::markObserved, ::markApplied, ::logFailure)) {
            installed++
        }

        // 2. Theseus2 (Compose 版，9.25+ 存在时计入分母并安装)
        val theseus2Lambda = KavaMemberLookup.classOrNull(
            loader,
            DetailAutoExpandPolicy.THESEUS2_CREATE_HEADLINE_LAMBDA_CLASS
        )
        if (theseus2Lambda != null) {
            expected++
            if (installTheseus2Family(environment, loader, theseus2Lambda, ::markObserved, ::markApplied, ::logFailure)) {
                installed++
            }
        }

        val ready = installed > 0
        environment.reportCapabilityCoverage(ID, ready, installed, expected)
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
        onObserved: () -> Unit,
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
        val flowClass = KavaMemberLookup.classOrNull(loader, DetailAutoExpandPolicy.FLOW_CLASS)
            ?: return false
        val stateFlowClass = KavaMemberLookup.classOrNull(loader, DetailAutoExpandPolicy.STATE_FLOW_CLASS)
            ?: return false
        val mutableStateFlowClass = KavaMemberLookup.classOrNull(loader, DetailAutoExpandPolicy.MUTABLE_STATE_FLOW_CLASS)
            ?: return false
        val function4Class = KavaMemberLookup.classOrNull(loader, DetailAutoExpandPolicy.FUNCTION4_CLASS)
            ?: return false
        val flowCombineOwner = DetailAutoExpandPolicy.resolveFlowCombineOwner(loader, flowClass, function4Class)
            ?: return false
        val setValueMethod = DetailAutoExpandPolicy.resolveMutableStateFlowSetValue(mutableStateFlowClass)
            ?: return false
        val getValueMethod = DetailAutoExpandPolicy.resolveStateFlowGetValue(stateFlowClass)
            ?: return false

        val createMethods = DetailAutoExpandPolicy.resolveTheseusCreateMethods(serviceClass, runningUiClass)
        if (createMethods.isEmpty()) return false

        // 进程级快路径深度计数：99.99%+ 非详情页装配的 FlowKt.combine 调用仅读一次原子整数即返回。
        val activeCreateDepth = AtomicInteger(0)
        val activeServiceStack = ThreadLocal.withInitial { ArrayDeque<Any>() }
        val expandFlowByService = Collections.synchronizedMap(WeakHashMap<Any, WeakReference<Any>>())
        val autoExpandedFlows = Collections.synchronizedMap(WeakHashMap<Any, Boolean>())

        // 先挂 create*，全部成功后再挂全局 FlowKt.combine，避免部分失败时全局热路径白跑。
        var hookedCreators = 0
        createMethods.forEachIndexed { idx, method ->
            val ok = runCatching {
                environment.registrar.exact(
                    "$ID.theseus.create.$idx",
                    serviceClass,
                    method.name,
                    *method.parameterTypes
                ) {
                    before(ParameterAccess.NO_ARGS) {
                        val service = instance ?: return@before
                        activeServiceStack.get()?.push(service)
                        activeCreateDepth.incrementAndGet()
                    }
                    after(ParameterAccess.NO_ARGS) {
                        val current = instance
                        val stack = activeServiceStack.get()
                        val popped = if (current != null && stack != null && !stack.isEmpty() && stack.peek() === current) {
                            stack.pop()
                        } else {
                            null
                        }
                        if (popped != null) {
                            activeCreateDepth.decrementAndGet()
                        }
                        if (hasThrowable || popped == null) return@after
                        val expandFlow = expandFlowByService[popped]?.get() ?: return@after
                        onObserved()
                        // 每个展开状态流仅首次自动展开一次，防止 createIntroduction / 旋转 / 重建覆盖手动收起。
                        val firstForFlow = synchronized(autoExpandedFlows) {
                            if (autoExpandedFlows.containsKey(expandFlow)) {
                                false
                            } else {
                                autoExpandedFlows[expandFlow] = true
                                true
                            }
                        }
                        if (!firstForFlow) return@after
                        runCatching {
                            val currentValue = getValueMethod.invoke(expandFlow)
                            if (currentValue == false) {
                                setValueMethod.invoke(expandFlow, true)
                                onApplied()
                            }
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
        if (hookedCreators != createMethods.size) return false

        return runCatching {
            environment.registrar.exact(
                "$ID.theseus.combine",
                flowCombineOwner,
                "combine",
                flowClass,
                flowClass,
                flowClass,
                function4Class
            ) {
                before(ParameterAccess.READ_ARGS_VIEW) {
                    if (activeCreateDepth.get() == 0) return@before
                    val stack = activeServiceStack.get()
                    if (stack == null || stack.isEmpty()) return@before
                    val transform = argOrNull(3) ?: return@before
                    if (transform.javaClass != headlineFlowLambdaClass) return@before
                    val service = stack.peek() ?: return@before
                    val expandCandidate = argOrNull(0) ?: return@before
                    val mutableFlow = DetailAutoExpandPolicy.unwrapMutableStateFlow(
                        expandCandidate,
                        mutableStateFlowClass,
                        stateFlowClass,
                        getValueMethod
                    ) ?: return@before
                    expandFlowByService[service] = WeakReference(mutableFlow)
                }
            }
            true
        }.getOrElse {
            onError("theseus_combine", it)
            false
        }
    }

    private fun installTheseus2Family(
        environment: HookEnvironment,
        loader: ClassLoader,
        theseus2Lambda: Class<*>,
        onObserved: () -> Unit,
        onApplied: () -> Unit,
        onError: (String, Throwable) -> Unit
    ): Boolean {
        val headlineDataClass = KavaMemberLookup.classOrNull(loader, DetailAutoExpandPolicy.THESEUS2_HEADLINE_DATA_CLASS)
            ?: return false
        val serviceClass = DetailAutoExpandPolicy.resolveTheseus2ServiceClass(theseus2Lambda, headlineDataClass)
            ?: return false
        val createMethod = DetailAutoExpandPolicy.resolveTheseus2CreateHeadlineMethod(serviceClass, headlineDataClass)
            ?: return false
        val setExpandedMethod = DetailAutoExpandPolicy.resolveTheseus2SetExpandedMethod(serviceClass)
            ?: return false

        // 记录每个 service 已自动展开过的 HeadlineData 指纹，重组/旋转对同一视频不重复覆写用户手动收起。
        val expandedHeadlineKeyByService = Collections.synchronizedMap(WeakHashMap<Any, Int>())

        return runCatching {
            environment.registrar.exact(
                "$ID.theseus2.create_headline",
                serviceClass,
                createMethod.name,
                *createMethod.parameterTypes
            ) {
                after(ParameterAccess.READ_ARGS_VIEW) {
                    if (hasThrowable) return@after
                    val service = instance ?: return@after
                    val headlineData = argOrNull(1)
                    val headlineKey = runCatching { headlineData?.hashCode() }.getOrNull()
                        ?: System.identityHashCode(headlineData)
                    onObserved()
                    val shouldExpand = synchronized(expandedHeadlineKeyByService) {
                        val previous = expandedHeadlineKeyByService[service]
                        if (previous != null && previous == headlineKey) {
                            false
                        } else {
                            expandedHeadlineKeyByService[service] = headlineKey
                            true
                        }
                    }
                    if (!shouldExpand) return@after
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
        environment.reportCapabilityCoverage(ID, false, 0, 1)
        environment.reportStatus(CHANNEL_STATUS, reason)
        return FeatureInstallResult.Skipped(reason)
    }

    companion object {
        const val ID = "detail_auto_expand"
        private const val CHANNEL_STATUS = "detail_auto_expand_status"
        private const val TARGET_PACKAGE = "tv.danmaku.bili"
    }
}

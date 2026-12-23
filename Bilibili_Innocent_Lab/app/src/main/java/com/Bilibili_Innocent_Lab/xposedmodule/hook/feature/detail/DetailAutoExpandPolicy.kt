// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.detail

import com.Bilibili_Innocent_Lab.xposedmodule.runtime.KavaMemberLookup
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.ref.isStatic
import java.lang.reflect.Method

/**
 * 视频详情自动展开的跨代结构解析与辅助策略（纯 JVM 可测）。
 *
 * 覆盖两代视频详情页（8.84–9.25+）：
 * 1. **Theseus（View 版）**：`UgcHeadlineService` 创建 `UgcHeadlineComponent` /
 *    `UgcIntroductionComponent` 时通过 `FlowKt.combine(expandFlow, titleOutline, descOutline, headlineFlow$1)`
 *    装配共享的 `expand` `StateFlow<Boolean>`；校验底层 `MutableStateFlow` 当前值为 `Boolean(false)`
 *    后仅首次写入 `true`，用户后续手动点击收起绝不被重建/重入覆盖。
 * 2. **Theseus2（Compose 版，9.25+）**：通过未混淆协程锚点
 *    `UgcHeadlineService$createHeadlineUi$1` 反查同包 `UgcHeadlineService` 实现类，
 *    解析 `createHeadlineUi(CoroutineScope, HeadlineData)` 与唯一的 `(Boolean) -> Unit` 展开控制方法。
 */
internal object DetailAutoExpandPolicy {
    const val THESEUS_HEADLINE_SERVICE_CLASS =
        "com.bilibili.ship.theseus.ugc.intro.ugcheadline.UgcHeadlineService"
    const val THESEUS_HEADLINE_FLOW_TRANSFORM_CLASS =
        "com.bilibili.ship.theseus.ugc.intro.ugcheadline.UgcHeadlineService\$createHeadline\$headlineFlow\$1"
    const val RUNNING_UI_COMPONENT_CLASS =
        "com.bilibili.app.gemini.ui.RunningUIComponent"

    const val THESEUS2_PACKAGE_PREFIX =
        "com.bilibili.ship.theseus2.ugc.intro.ugcheadline."
    const val THESEUS2_CREATE_HEADLINE_LAMBDA_CLASS =
        "com.bilibili.ship.theseus2.ugc.intro.ugcheadline.UgcHeadlineService\$createHeadlineUi\$1"
    const val THESEUS2_HEADLINE_DATA_CLASS =
        "com.bilibili.ship.theseus2.ugc.intro.ugcheadline.HeadlineData"

    const val FLOW_KT_CLASS = "kotlinx.coroutines.flow.FlowKt"
    const val FLOW_KT_ZIP_CLASS = "kotlinx.coroutines.flow.FlowKt__ZipKt"
    const val FLOW_CLASS = "kotlinx.coroutines.flow.Flow"
    const val STATE_FLOW_CLASS = "kotlinx.coroutines.flow.StateFlow"
    const val MUTABLE_STATE_FLOW_CLASS = "kotlinx.coroutines.flow.MutableStateFlow"
    const val FUNCTION4_CLASS = "kotlin.jvm.functions.Function4"
    const val COROUTINE_SCOPE_CLASS = "kotlinx.coroutines.CoroutineScope"

    private const val MAX_UNWRAP_DEPTH = 3

    fun resolveTheseusCreateMethods(
        serviceClass: Class<*>,
        runningUiComponentClass: Class<*>
    ): List<Method> = KavaMemberLookup.declaredMethods(serviceClass, makeAccessible = true) { method ->
        !method.isStatic &&
            !method.isSynthetic &&
            !method.isBridge &&
            method.returnType == runningUiComponentClass &&
            method.parameterCount == 1
    }.sortedBy { it.name }

    /**
     * 解析 `FlowKt.combine(Flow, Flow, Flow, Function4)`，兼容 R8 剥离门面后直接落在 `FlowKt__ZipKt` 的构建。
     */
    fun resolveFlowCombineOwner(
        loader: ClassLoader,
        flowClass: Class<*>,
        function4Class: Class<*>
    ): Class<*>? {
        for (className in listOf(FLOW_KT_CLASS, FLOW_KT_ZIP_CLASS)) {
            val owner = KavaMemberLookup.classOrNull(loader, className) ?: continue
            val method = KavaMemberLookup.methodOrNull(
                owner,
                "combine",
                flowClass,
                flowClass,
                flowClass,
                function4Class
            )
            if (method != null && method.isStatic) return owner
        }
        return null
    }

    fun resolveTheseus2ServiceClass(
        createHeadlineLambdaClass: Class<*>,
        headlineDataClass: Class<*>? = null
    ): Class<*>? {
        val candidates = KavaMemberLookup.declaredFields(createHeadlineLambdaClass, makeAccessible = true) { field ->
            !field.isStatic &&
                field.type != createHeadlineLambdaClass &&
                field.type != headlineDataClass &&
                field.type.name != THESEUS2_HEADLINE_DATA_CLASS &&
                field.type.name.startsWith(THESEUS2_PACKAGE_PREFIX)
        }
        val syntheticOwners = candidates.filter { it.isSynthetic }.map { it.type }.distinct()
        if (syntheticOwners.size == 1) return syntheticOwners.single()
        return candidates.map { it.type }.distinct().singleOrNull()
    }

    fun resolveTheseus2CreateHeadlineMethod(
        serviceClass: Class<*>,
        headlineDataClass: Class<*>
    ): Method? = KavaMemberLookup.declaredMethods(serviceClass, makeAccessible = true) { method ->
        !method.isStatic &&
            !method.isSynthetic &&
            !method.isBridge &&
            method.parameterCount == 2 &&
            method.parameterTypes[0].name == COROUTINE_SCOPE_CLASS &&
            method.parameterTypes[1] == headlineDataClass
    }.singleOrNull()

    fun resolveTheseus2SetExpandedMethod(serviceClass: Class<*>): Method? =
        KavaMemberLookup.declaredMethods(serviceClass, makeAccessible = true) { method ->
            !method.isStatic &&
                !method.isSynthetic &&
                !method.isBridge &&
                method.returnType == Void.TYPE &&
                method.parameterCount == 1 &&
                method.parameterTypes[0] == Boolean::class.javaPrimitiveType
        }.singleOrNull()

    fun resolveMutableStateFlowSetValue(mutableStateFlowClass: Class<*>): Method? =
        KavaMemberLookup.methodOrNull(mutableStateFlowClass, "setValue", Any::class.java)
            ?: KavaMemberLookup.inheritedMethodOrNull(mutableStateFlowClass, "setValue", Any::class.java)

    fun resolveStateFlowGetValue(stateFlowClass: Class<*>): Method? =
        KavaMemberLookup.methodOrNull(stateFlowClass, "getValue")
            ?: KavaMemberLookup.inheritedMethodOrNull(stateFlowClass, "getValue")

    /**
     * 将 `StateFlow<Boolean>`（如 `asStateFlow()` 生成的 `ReadonlyStateFlow`）还原为其底层
     * `MutableStateFlow<Boolean>`；校验底层当前值为 `Boolean` 以防跨版本流参数顺序变化导致向非布尔流误写。
     */
    fun unwrapMutableStateFlow(
        candidate: Any?,
        mutableStateFlowClass: Class<*>,
        stateFlowClass: Class<*>,
        getValueMethod: Method? = resolveStateFlowGetValue(stateFlowClass)
    ): Any? {
        val flow = unwrapMutableStateFlowDepth(candidate, mutableStateFlowClass, stateFlowClass, 0)
            ?: return null
        if (getValueMethod != null) {
            val currentValue = runCatching { getValueMethod.invoke(flow) }.getOrNull()
            if (currentValue !is Boolean) return null
        }
        return flow
    }

    private fun unwrapMutableStateFlowDepth(
        candidate: Any?,
        mutableStateFlowClass: Class<*>,
        stateFlowClass: Class<*>,
        depth: Int
    ): Any? {
        if (candidate == null || depth > MAX_UNWRAP_DEPTH) return null
        if (mutableStateFlowClass.isInstance(candidate)) return candidate

        val directMutable = mutableListOf<Any>()
        val nestedFlows = mutableListOf<Any>()
        var current: Class<*>? = candidate.javaClass
        while (current != null && current != Any::class.java) {
            val fields = KavaMemberLookup.declaredFields(current, makeAccessible = true) { !it.isStatic }
            for (field in fields) {
                val value = runCatching { field.get(candidate) }.getOrNull() ?: continue
                if (value === candidate) continue
                when {
                    mutableStateFlowClass.isInstance(value) -> directMutable += value
                    stateFlowClass.isInstance(value) -> nestedFlows += value
                }
            }
            current = current.superclass
        }
        val distinctDirect = directMutable.distinctBy { System.identityHashCode(it) }
        if (distinctDirect.size == 1) return distinctDirect.single()
        if (distinctDirect.size > 1) return null

        val unwrapped = nestedFlows
            .distinctBy { System.identityHashCode(it) }
            .mapNotNull { unwrapMutableStateFlowDepth(it, mutableStateFlowClass, stateFlowClass, depth + 1) }
            .distinctBy { System.identityHashCode(it) }
        return unwrapped.singleOrNull()
    }
}

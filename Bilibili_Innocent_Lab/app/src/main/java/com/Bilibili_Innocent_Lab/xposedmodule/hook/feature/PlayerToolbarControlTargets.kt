// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature

import com.Bilibili_Innocent_Lab.xposedmodule.runtime.KavaMemberLookup
import java.lang.reflect.Field
import java.lang.reflect.Method
import java.lang.reflect.Modifier

/**
 * 竖屏/半屏视频播放器顶部栏（含暂停态）原生抑制器目标定义。
 *
 * 经 8.84.0–9.24.0 六版矩阵（8840200 / 9010300 / 9200300 / 9220300 / 9230300 / 9240200）核验：
 * - `ship/theseus/`（View 体系，6/6 全跨度存在）与 `ship/theseus2/`（Compose 体系，9.20–9.24 存在）
 *   的顶栏按钮 Repository 均继承自同一三字段抑制器基类（`Set` + `MutableStateFlow<Boolean>` +
 *   `StateFlow<Boolean>`），通过基类的 `doSuppressionWith` / `undoSuppressionOf` 响应式驱动显隐；
 * - 绝不触碰返回按钮（`ToolbarBackRepository`）与更多菜单（`⋮`）；
 * - 零硬编码混淆基类或短方法名，全部在安装期按结构签名预解析，并在首次实例上核验集合与状态流双向生效。
 */
internal object PlayerToolbarControlTargets {
    const val SUPPRESS_TOKEN = "com.Bilibili_Innocent_Lab.toolbar_hidden"
    private const val MUTABLE_STATE_FLOW_CLASS = "kotlinx.coroutines.flow.MutableStateFlow"
    private const val STATE_FLOW_CLASS = "kotlinx.coroutines.flow.StateFlow"

    val TARGET_CLASSES: Map<PlayerToolbarElement, List<String>> = linkedMapOf(
        PlayerToolbarElement.LISTEN to listOf(
            "com.bilibili.ship.theseus.ugc.toolbar.actionview.listen.ToolbarListenRepository",
            "com.bilibili.ship.theseus2.ugc.toolbar.actionview.listen.ToolbarListenRepository"
        ),
        PlayerToolbarElement.CAST_SCREEN to listOf(
            "com.bilibili.ship.theseus.united.page.toolbar.actionview.projection.ToolbarCastScreenRepository",
            "com.bilibili.ship.theseus2.united.page.toolbar.actionview.projection.ToolbarCastScreenRepository"
        ),
        PlayerToolbarElement.HOME to listOf(
            "com.bilibili.ship.theseus.united.page.toolbar.actionview.home.ToolbarHomeRepository",
            "com.bilibili.ship.theseus2.united.page.toolbar.actionview.home.ToolbarHomeRepository"
        ),
        PlayerToolbarElement.MINI_PLAYER to listOf(
            "com.bilibili.ship.theseus.united.page.toolbar.actionview.miniplayer.ToolbarMiniPlayerRepository",
            "com.bilibili.ship.theseus2.united.page.toolbar.actionview.miniplayer.ToolbarMiniPlayerRepository"
        )
    )

    /** 预解析的宿主基类元数据（仅持有 Class/Field/Method 反射元数据，绝不持有宿主实例或 View）。 */
    internal class SuppressorSpec(
        val baseClass: Class<*>,
        val setField: Field,
        val mutableFlowField: Field,
        val mutableFlowGetter: Method,
        val candidateMethods: List<Method>
    ) {
        @Volatile
        var resolvedMethod: Method? = null
    }

    internal enum class SuppressOutcome {
        SUPPRESSED,
        ALREADY_SUPPRESSED,
        UNSUPPORTED,
        ERROR
    }

    private const val MAX_SUPER_HOPS = 4

    internal fun resolveSuppressorBase(repoClass: Class<*>): SuppressorSpec? {
        var base = repoClass.superclass
        var hops = 0
        while (base != null && base != Any::class.java && hops < MAX_SUPER_HOPS) {
            resolveCandidateBase(base)?.let { return it }
            base = base.superclass
            hops++
        }
        return null
    }

    private fun resolveCandidateBase(base: Class<*>): SuppressorSpec? {
        val fields = KavaMemberLookup.declaredFields(base, makeAccessible = true) {
            !Modifier.isStatic(it.modifiers) && !it.isSynthetic
        }
        val setField = fields.singleOrNull { MutableSet::class.java.isAssignableFrom(it.type) || Set::class.java.isAssignableFrom(it.type) }
            ?: return null
        val mutableFlowField = fields.singleOrNull { it.type.name == MUTABLE_STATE_FLOW_CLASS }
            ?: return null
        val stateFlowFields = fields.filter { it !== mutableFlowField && it.type.name == STATE_FLOW_CLASS }
        if (stateFlowFields.size != 1) return null

        val candidates = KavaMemberLookup.declaredMethods(base, makeAccessible = true) { method ->
            !Modifier.isStatic(method.modifiers) &&
                !Modifier.isAbstract(method.modifiers) &&
                !method.isSynthetic &&
                method.returnType == Void.TYPE &&
                method.parameterTypes.size == 1 &&
                (method.parameterTypes[0] == Any::class.java || method.parameterTypes[0] == String::class.java)
        }.sortedBy { it.name }
        if (candidates.isEmpty() || candidates.size > 2) return null

        val flowGetter = runCatching {
            KavaMemberLookup.publicMethodOrNull(mutableFlowField.type, "getValue")
                ?.takeIf { it.parameterCount == 0 }
        }.getOrNull() ?: return null

        return SuppressorSpec(
            baseClass = base,
            setField = setField,
            mutableFlowField = mutableFlowField,
            mutableFlowGetter = flowGetter,
            candidateMethods = candidates
        )
    }

    @Suppress("UNCHECKED_CAST")
    internal fun applySuppression(instance: Any, spec: SuppressorSpec): SuppressOutcome {
        if (!spec.baseClass.isInstance(instance)) return SuppressOutcome.UNSUPPORTED
        val set = runCatching { spec.setField.get(instance) as? MutableSet<Any> }.getOrNull()
            ?: return SuppressOutcome.UNSUPPORTED
        if (set.contains(SUPPRESS_TOKEN)) return SuppressOutcome.ALREADY_SUPPRESSED

        val cached = spec.resolvedMethod
        if (cached != null) {
            return runCatching {
                cached.invoke(instance, SUPPRESS_TOKEN)
                if (set.contains(SUPPRESS_TOKEN)) SuppressOutcome.SUPPRESSED else SuppressOutcome.ERROR
            }.getOrDefault(SuppressOutcome.ERROR)
        }

        synchronized(spec) {
            val rechecked = spec.resolvedMethod
            if (rechecked != null) {
                return runCatching {
                    rechecked.invoke(instance, SUPPRESS_TOKEN)
                    if (set.contains(SUPPRESS_TOKEN)) SuppressOutcome.SUPPRESSED else SuppressOutcome.ERROR
                }.getOrDefault(SuppressOutcome.ERROR)
            }
            for (candidate in spec.candidateMethods) {
                val matched = runCatching {
                    candidate.invoke(instance, SUPPRESS_TOKEN)
                    if (!set.contains(SUPPRESS_TOKEN)) return@runCatching false
                    val flow = spec.mutableFlowField.get(instance)
                    val flowOk = flow != null && spec.mutableFlowGetter.invoke(flow) == true
                    if (!flowOk) {
                        runCatching { set.remove(SUPPRESS_TOKEN) }
                    }
                    flowOk
                }.getOrDefault(false)
                if (matched) {
                    spec.resolvedMethod = candidate
                    return SuppressOutcome.SUPPRESSED
                }
            }
            return SuppressOutcome.ERROR
        }
    }
}

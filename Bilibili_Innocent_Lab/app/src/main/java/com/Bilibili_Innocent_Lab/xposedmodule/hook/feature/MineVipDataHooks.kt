// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature

import com.Bilibili_Innocent_Lab.xposedmodule.runtime.KavaMemberLookup as Lookup
import io.github.jichuo1.meguviz.hook.api.ParameterAccess
import java.lang.reflect.Field
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import java.util.concurrent.atomic.AtomicBoolean

/** 仅在整张卡片已被 UI Hook 折叠时，拦截各自的卡片模型更新。 */
internal object MineVipDataHooks {
    private const val ACCOUNT = "tv.danmaku.bili.ui.main2.api.AccountMine"
    private const val COMPOSE_UPDATE = "tv.danmaku.bili.ui.main2.mineV2.ui.MineVipComposeManager\$update\$1"
    private const val COMPOSE_PACKAGE = "tv.danmaku.bili.ui.main2.mineV2.ui."
    private const val UPDATE_SUFFIX = "\$update\$1"

    fun installLegacy(environment: HookEnvironment, manager: Class<*>): Boolean = runCatching {
        val loader = environment.classLoader ?: return@runCatching false
        val account = Lookup.classOrNull(loader, ACCOUNT) ?: return@runCatching false
        locateCoroutine(loader, manager.name + UPDATE_SUFFIX, account, manager) ?: return@runCatching false
        val update = Lookup.declaredMethods(manager, makeAccessible = true) {
            Modifier.isPublic(it.modifiers) && !Modifier.isStatic(it.modifiers) && !it.isSynthetic &&
                it.returnType == Void.TYPE && it.parameterTypes.contentEquals(arrayOf(account, Boolean::class.java))
        }.singleOrNull() ?: return@runCatching false
        install(environment, "legacy", update, null)
    }.getOrDefault(false)

    fun installCompose(environment: HookEnvironment, renderer: Method): Boolean = runCatching {
        val loader = environment.classLoader ?: return@runCatching false
        if (renderer.declaringClass.name != MineVipComposeHooks.OWNER) return@runCatching false
        val manager = renderer.parameterTypes.singleOrNull { it.name.startsWith(COMPOSE_PACKAGE) }
            ?: return@runCatching false
        val account = Lookup.classOrNull(loader, ACCOUNT + "V2") ?: return@runCatching false
        // R8 可能内联 manager 的 update 方法，保留下来的专属协程仍负责构建并发布卡片模型。
        val coroutine = locateCoroutine(loader, COMPOSE_UPDATE, account, manager) ?: return@runCatching false
        val label = Lookup.fieldOrNull(coroutine.declaringClass, "label")
            ?.takeIf { it.type == Int::class.java && !Modifier.isStatic(it.modifiers) } ?: return@runCatching false
        val unitClass = Lookup.classOrNull(loader, "kotlin.Unit") ?: return@runCatching false
        val unit = Lookup.fieldOrNull(unitClass, "INSTANCE")?.get(null) ?: return@runCatching false
        install(environment, "compose", coroutine, unit, label)
    }.getOrDefault(false)

    private fun locateCoroutine(loader: ClassLoader, owner: String, account: Class<*>, manager: Class<*>): Method? {
        val coroutine = Lookup.classOrNull(loader, owner) ?: return null
        val suspendLambda = Lookup.classOrNull(loader, "kotlin.coroutines.jvm.internal.SuspendLambda") ?: return null
        if (!suspendLambda.isAssignableFrom(coroutine)) return null
        val continuation = Lookup.classOrNull(loader, "kotlin.coroutines.Continuation") ?: return null
        val cardConstructors = Lookup.declaredConstructors(coroutine) {
            val parameters = it.parameterTypes
            parameters.size == 3 && parameters.last() == continuation && account in parameters && manager in parameters
        }
        if (cardConstructors.size != 1) return null
        val captures = Lookup.declaredFields(coroutine) {
            !Modifier.isStatic(it.modifiers) && Modifier.isFinal(it.modifiers) && (it.type == account || it.type == manager)
        }
        if (captures.size != 2 || captures.none { it.type == account } || captures.none { it.type == manager }) return null
        return Lookup.declaredMethods(coroutine, makeAccessible = true) {
            it.name == "invokeSuspend" && !Modifier.isStatic(it.modifiers) && !it.isBridge &&
                it.parameterTypes.singleOrNull() == Any::class.java && it.returnType == Any::class.java
        }.singleOrNull()
    }

    private fun install(
        environment: HookEnvironment,
        path: String,
        member: Method,
        replacement: Any?,
        entryLabel: Field? = null
    ): Boolean {
        val logged = AtomicBoolean()
        val access = if (entryLabel == null) ParameterAccess.NO_ARGS else ParameterAccess.READ_ARGS_VIEW
        return runCatching {
            environment.registrar.exact("mine.vip.data.$path", member.declaringClass, member.name, *member.parameterTypes) {
                before(access) {
                    // 已由宿主启动并挂起的状态机仍按原路径恢复。
                    if (entryLabel != null &&
                        (argOrNull(0) !== replacement || instance == null || entryLabel.getInt(instance) != 0)
                    ) return@before
                    result = replacement
                    if (logged.compareAndSet(false, true)) {
                        environment.logInfo("mine_vip_data_$path", "[BIL] 已拦截我的页会员卡片数据更新（$path）")
                    }
                }
            }
        }.onFailure {
            environment.logError("mine_vip_data_${path}_error", "[BIL] 我的页会员卡片数据边界注册失败（$path）")
        }.isSuccess
    }
}

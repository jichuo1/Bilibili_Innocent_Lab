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
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import java.util.concurrent.atomic.AtomicBoolean

/** 已隐藏卡片的专属曝光和频控协程。 */
internal object MineVipExposureHooks {
    fun installLegacy(environment: HookEnvironment, manager: Class<*>): Int {
        val reports = listOf("reportExposure", "reportLatencyExposure").count { report ->
            install(environment, "legacy.$report", manager.name + "\$$report\$1", manager)
        }
        return reports + if (installLegacyFrequency(environment, manager)) 1 else 0
    }

    private fun installLegacyFrequency(environment: HookEnvironment, manager: Class<*>): Boolean = runCatching {
        val loader = environment.classLoader ?: return@runCatching false
        val render = Lookup.classOrNull(loader, manager.name + "\$renderEnums\$2") ?: return@runCatching false
        if (captureType(render, "this\$0") != manager) return@runCatching false
        val model = captureType(render, "\$model") ?: return@runCatching false
        install(environment, "legacy.frequency", render.name + "\$3\$1", model, captureName = "\$model")
    }.getOrDefault(false)

    fun installCompose(environment: HookEnvironment, renderer: Method): Int = runCatching {
        val loader = environment.classLoader ?: return@runCatching 0
        if (renderer.declaringClass.name != MineVipComposeHooks.OWNER) return@runCatching 0
        val state = Lookup.classOrNull(loader, "androidx.compose.runtime.State") ?: return@runCatching 0
        val owner = renderer.declaringClass.name + "\$MineVipModule\$2\$1\$2\$1"
        if (install(environment, "compose.frequency", owner, state)) 1 else 0
    }.getOrDefault(0)

    private fun captureType(owner: Class<*>, name: String): Class<*>? = Lookup.fieldOrNull(owner, name)
        ?.takeIf { it.declaringClass == owner && !Modifier.isStatic(it.modifiers) && Modifier.isFinal(it.modifiers) }
        ?.type

    private fun install(
        environment: HookEnvironment,
        path: String,
        owner: String,
        capture: Class<*>,
        captureName: String? = null
    ): Boolean = runCatching {
        val loader = environment.classLoader ?: return@runCatching false
        val coroutine = Lookup.classOrNull(loader, owner) ?: return@runCatching false
        val base = Lookup.classOrNull(loader, "kotlin.coroutines.jvm.internal.SuspendLambda") ?: return@runCatching false
        if (coroutine.superclass != base) return@runCatching false
        if (captureName != null && captureType(coroutine, captureName) != capture) return@runCatching false
        val continuation = Lookup.classOrNull(loader, "kotlin.coroutines.Continuation") ?: return@runCatching false
        if (Lookup.declaredConstructors(coroutine) {
                it.parameterTypes.contentEquals(arrayOf(capture, continuation))
            }.singleOrNull() == null
        ) return@runCatching false
        val label = Lookup.fieldOrNull(coroutine, "label")?.takeIf {
            it.declaringClass == coroutine && !Modifier.isStatic(it.modifiers) && it.type == Int::class.javaPrimitiveType
        } ?: return@runCatching false
        val resume = Lookup.declaredMethods(coroutine, makeAccessible = true) {
            it.name == "invokeSuspend" && !Modifier.isStatic(it.modifiers) && !it.isSynthetic &&
                it.parameterTypes.singleOrNull() == Any::class.java && it.returnType == Any::class.java
        }.singleOrNull() ?: return@runCatching false
        val unitClass = Lookup.classOrNull(loader, "kotlin.Unit") ?: return@runCatching false
        val unit = Lookup.fieldOrNull(unitClass, "INSTANCE")?.get(null) ?: return@runCatching false
        val logged = AtomicBoolean()
        environment.registrar.exact("mine.vip.exposure.$path", coroutine, resume.name, *resume.parameterTypes) {
            before(ParameterAccess.READ_ARGS_VIEW) {
                if (argOrNull(0) !== unit || instance == null || label.getInt(instance) != 0) return@before
                result = unit
                if (logged.compareAndSet(false, true)) {
                    environment.logInfo("mine_vip_exposure_$path", "[BIL] 已拦截我的页会员卡片曝光上报（$path）")
                }
            }
        }
        true
    }.onFailure {
        environment.logError("mine_vip_exposure_${path}_error", "[BIL] 我的页会员卡片曝光边界安装失败（$path）")
    }.getOrDefault(false)
}

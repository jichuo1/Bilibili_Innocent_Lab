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
import java.lang.reflect.Modifier
import java.util.concurrent.atomic.AtomicBoolean

/** The floating card owns this prefetch. A null result keeps the original socket detail. */
internal object LiveRoomShoppingPrefetch {
    private const val SERVICE = "com.bilibili.live.shoppingcard.service.LiveShoppingCardServiceImpl"
    internal const val HOOK_ID = "live.room.shopping_card.prefetch"

    fun install(environment: HookEnvironment): Boolean = runCatching {
        val loader = environment.classLoader ?: return@runCatching false
        val service = Lookup.classOrNull(loader, SERVICE) ?: return@runCatching false
        val coroutine = Lookup.classOrNull(loader, "$SERVICE\$prefetchGoods\$1") ?: return@runCatching false
        val base = Lookup.classOrNull(loader, "kotlin.coroutines.jvm.internal.SuspendLambda") ?: return@runCatching false
        val continuation = Lookup.classOrNull(loader, "kotlin.coroutines.Continuation") ?: return@runCatching false
        if (coroutine.superclass != base) return@runCatching false
        if (Lookup.declaredConstructors(coroutine) {
                it.parameterTypes.contentEquals(arrayOf(Long::class.java, Long::class.java, service, String::class.java, continuation))
            }.singleOrNull() == null) return@runCatching false
        val captures = mapOf("this\$0" to service, "\$waitMs" to Long::class.java, "\$roomId" to Long::class.java, "\$itemId" to String::class.java)
        if (captures.any { (name, type) ->
                Lookup.fieldOrNull(coroutine, name)?.let {
                    it.type == type && Modifier.isFinal(it.modifiers) && !Modifier.isStatic(it.modifiers)
                } != true
            }) return@runCatching false
        val label = Lookup.fieldOrNull(coroutine, "label")?.takeIf {
            it.type == Int::class.java && !Modifier.isStatic(it.modifiers)
        } ?: return@runCatching false
        val resume = Lookup.declaredMethods(coroutine, makeAccessible = true) {
            it.name == "invokeSuspend" && !it.isSynthetic && !Modifier.isStatic(it.modifiers) &&
                it.returnType == Any::class.java && it.parameterTypes.contentEquals(arrayOf(Any::class.java))
        }.singleOrNull() ?: return@runCatching false
        val unitClass = Lookup.classOrNull(loader, "kotlin.Unit") ?: return@runCatching false
        val unit = Lookup.fieldOrNull(unitClass, "INSTANCE")?.get(null) ?: return@runCatching false
        val reported = AtomicBoolean()
        environment.registrar.exact(HOOK_ID, coroutine, resume.name, *resume.parameterTypes) {
            before(ParameterAccess.READ_ARGS_VIEW) {
                if (argOrNull(0) !== unit || instance == null || label.getInt(instance) != 0) return@before
                result = null
                if (reported.compareAndSet(false, true)) {
                    environment.reportStatus("live_room_shopping_card_prefetch", "suppressed")
                }
            }
        }
        true
    }.onFailure {
        environment.logError("live_room_shopping_card_prefetch_registration", "[BIL] 直播浮动商品卡预取边界安装失败")
    }.getOrDefault(false)
}

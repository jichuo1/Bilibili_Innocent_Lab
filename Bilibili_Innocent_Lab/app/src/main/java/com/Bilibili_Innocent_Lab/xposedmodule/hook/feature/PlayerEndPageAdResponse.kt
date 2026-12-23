// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature

import com.Bilibili_Innocent_Lab.xposedmodule.hook.VersionAdapter.HookPoint
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.KavaMemberLookup as Lookup
import java.lang.reflect.Method
import java.lang.reflect.Modifier

/** ViewEndPageReply.relates 的每一项是带位置的 ViewEndPageCard，只裁剪经正向验真的 CM 商业广告卡片。 */
internal class PlayerEndPageAdResponse private constructor(
    private val wrapper: Class<*>,
    private val hasRelate: Method?,
    private val getRelate: Method,
    private val cardType: PlayerEndPageAdLocator.CardType,
    private val relates: PlayerEndPageRelates,
    private val add: Method
) {
    fun clean(original: Any): PlayerEndPageCleanedReply? {
        val source = relates.read(original) ?: return null
        check(source.size <= MAX_CARDS) { "invalid-end-page-relates" }
        if (source.isEmpty()) return null
        check(source.all(wrapper::isInstance)) { "unexpected-end-page-wrapper" }
        val filtered = CopyOnFilter.list(source) { item ->
            if (hasRelate != null && hasRelate.invoke(item) != true) false
            else cardType.isAd(getRelate.invoke(item))
        }
        if (filtered === source) return null
        return relates.replace(original, source, filtered, add)
    }

    companion object {
        private const val WRAPPER = "com.bapis.bilibili.app.viewunite.v1.ViewEndPageCard"
        private const val MAX_CARDS = 512

        data class Coverage(val installed: Int, val expected: Int)

        fun install(
            environment: HookEnvironment,
            wireEngine: HookPoint?,
            hooks: PlayerEndPageResponseHooks,
            rendererCardType: PlayerEndPageAdLocator.CardType?
        ): Coverage? {
            val loader = environment.classLoader ?: return null
            val access = PlayerEndPageRecommendLocator.resolveResponse(loader) ?: return null
            val wrapper = Lookup.classOrNull(loader, WRAPPER)
            val policy = if (wrapper != null) {
                rendererCardType?.let { resolve(access, wrapper, it) }
                    ?: PlayerEndPageAdLocator.cardType(loader)
                        ?.takeIf { it.card != rendererCardType?.card }
                        ?.let { resolve(access, wrapper, it) }
            } else null
            val mounted = hooks.install(environment, access, wireEngine, policy?.let { it::clean })
            val javaExpected = if (access.javaTransportPresent) {
                val routes = (if (access.sync != null) 1 else 0) +
                    (if (access.async != null && access.handler != null) 1 else 0)
                routes.coerceAtLeast(1)
            } else 0
            val expected = javaExpected + if (mounted.kotlinExpected) 1 else 0
            val installed = mounted.javaInstalled + if (mounted.kotlinInstalled) 1 else 0
            return Coverage(installed, expected)
        }

        internal fun resolve(
            access: PlayerEndPageRecommendLocator.Access,
            wrapper: Class<*>,
            type: PlayerEndPageAdLocator.CardType
        ): PlayerEndPageAdResponse? {
            val indexed = Lookup.methodOrNull(access.reply, "getRelates", Int::class.java)
                ?.takeIf { !Modifier.isStatic(it.modifiers) && it.returnType == wrapper } ?: return null
            val hasRelate = Lookup.methodOrNull(indexed.returnType, "hasRelate")
                ?.takeIf { !Modifier.isStatic(it.modifiers) && it.returnType == Boolean::class.javaPrimitiveType }
            val getRelate = Lookup.methodOrNull(indexed.returnType, "getRelate")
                ?.takeIf { !Modifier.isStatic(it.modifiers) && it.returnType == type.card } ?: return null
            val builder = access.plan ?: return null
            val add = builder.method("addAllRelates", Iterable::class.java)
                ?.takeIf { it.returnType == it.declaringClass } ?: return null
            val relates = PlayerEndPageRelates.resolve(access) ?: return null
            return PlayerEndPageAdResponse(wrapper, hasRelate, getRelate, type, relates, add)
        }
    }
}

// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter

import com.Bilibili_Innocent_Lab.xposedmodule.hook.VersionAdapter.HookPoint
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.DexTargetSupport.allowedOwner
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.dex.DexAssistCandidateSelector
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.dex.DexAssistQuery
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.dex.DexAssistResult
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.dex.DexAssistSession
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.KavaMemberLookup as Lookup
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.ref.isStatic
import java.lang.reflect.Method

/**
 * Discovers and structurally verifies KMP's `/x/v2/reply/hate` HTTP helper inside
 * `kntr.common.comment.common.api`.
 *
 * Across 9.1.0–9.24.0 the helper signature is `(Map, ContinuationImpl, Boolean) -> Object`
 * where the primitive `Boolean` parameter forces `ReplyActionData.is_folded_reply = false`
 * without altering the HTTP POST body (`action=1` / `action=0`).
 * Never hardcodes obfuscated class or method names.
 */
internal object CommentDislikeAdapter {
    const val DIAGNOSTIC = "dex.assist.comment_kmp_dislike_http"
    val query = DexAssistQuery.COMMENT_KMP_DISLIKE_HTTP
    const val KMP_API_PACKAGE = "kntr.common.comment.common.api"
    const val HATE_URL = "https://api.bilibili.com/x/v2/reply/hate"
    const val ACTION_DISLIKED = 2L
    private const val KMP_PAGE_STORE = "kntr.common.comment.page.store.PageStore"
    private const val KMP_DISLIKE_CONTINUATION = "kntr.common.comment.common.api.HttpKt\$requestReplyDislike\$1"
    private const val CONTINUATION_CLASS_NAME = "kotlin.coroutines.Continuation"

    internal data class ResolvedTarget(
        val method: Method,
        val boolParamIndex: Int,
        val mapParamIndex: Int
    )

    fun applicable(loader: ClassLoader): Boolean =
        Lookup.hasClass(loader, KMP_PAGE_STORE) || Lookup.hasClass(loader, KMP_DISLIKE_CONTINUATION)

    fun allowedOwnerName(name: String): Boolean = allowedOwner(name, "$KMP_API_PACKAGE.")

    fun validHookPoint(point: HookPoint): Boolean =
        point.className.isNotBlank() &&
            point.methodName.isNotBlank() &&
            point.viewField == null &&
            allowedOwnerName(point.className) &&
            point.paramClassNames?.size == 3 &&
            point.paramClassNames.all { it.isNotBlank() }

    internal fun verifyMethod(method: Method): ResolvedTarget? {
        if (!method.isStatic || method.isBridge || method.isSynthetic) return null
        if (!allowedOwnerName(method.declaringClass.name)) return null
        if (method.returnType != Any::class.java) return null
        val params = method.parameterTypes
        if (params.size != 3) return null
        var boolIndex = -1
        var mapIndex = -1
        var contIndex = -1
        for (i in params.indices) {
            val type = params[i]
            when {
                type == Boolean::class.javaPrimitiveType -> {
                    if (boolIndex != -1) return null
                    boolIndex = i
                }
                Map::class.java.isAssignableFrom(type) -> {
                    if (mapIndex != -1) return null
                    mapIndex = i
                }
                implementsTypeByName(type, CONTINUATION_CLASS_NAME) -> {
                    if (contIndex != -1) return null
                    contIndex = i
                }
                else -> return null
            }
        }
        if (boolIndex == -1 || mapIndex == -1 || contIndex == -1) return null
        return ResolvedTarget(method, boolIndex, mapIndex)
    }

    internal fun resolve(loader: ClassLoader, point: HookPoint?): ResolvedTarget? {
        if (point == null || !validHookPoint(point)) return null
        val owner = Lookup.classOrNull(loader, point.className) ?: return null
        val paramNames = point.paramClassNames ?: return null
        val matches = Lookup.declaredMethods(owner).filter { method ->
            method.name == point.methodName &&
                method.parameterCount == paramNames.size &&
                method.parameterTypes.map { it.name } == paramNames
        }
        val candidate = matches.singleOrNull() ?: return null
        return verifyMethod(candidate)
    }

    fun needsQuery(loader: ClassLoader, cached: HookPoint?, enabled: Boolean, attempted: Boolean): Boolean =
        enabled && !attempted && applicable(loader) && resolve(loader, cached) == null

    fun locate(
        loader: ClassLoader,
        dexAssist: DexAssistSession?,
        enabled: Boolean,
        cached: HookPoint?,
        planned: Boolean
    ): HookPoint? {
        if (!enabled) return cached
        cached?.takeIf { resolve(loader, it) != null }?.let { return it }
        if (!planned) return cached
        val candidates = (dexAssist?.result(query) as? DexAssistResult.Candidates)?.methods.orEmpty()
            .filter { verifyMethod(it) != null }
        val unique = DexAssistCandidateSelector.selectUniqueLeaf(candidates) ?: return null
        return HookPoint(
            className = unique.declaringClass.name,
            methodName = unique.name,
            paramClassNames = unique.parameterTypes.map { it.name }
        )
    }

    private fun implementsTypeByName(type: Class<*>, targetName: String): Boolean {
        val visited = HashSet<Class<*>>()
        val queue = ArrayDeque<Class<*>>()
        queue.addLast(type)
        while (queue.isNotEmpty()) {
            val cur = queue.removeFirst()
            if (!visited.add(cur)) continue
            if (cur.name == targetName) return true
            cur.superclass?.let(queue::addLast)
            cur.interfaces.forEach(queue::addLast)
        }
        return false
    }
}

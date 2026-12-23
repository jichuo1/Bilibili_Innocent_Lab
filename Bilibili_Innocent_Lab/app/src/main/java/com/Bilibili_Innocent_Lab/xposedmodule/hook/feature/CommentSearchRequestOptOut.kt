// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature

import com.Bilibili_Innocent_Lab.xposedmodule.runtime.KavaMemberLookup as Lookup
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.ref.isStatic
import io.github.jichuo1.meguviz.hook.api.ParameterAccess
import java.lang.reflect.Method

/** Shared request rewrite for MainList, which carries the host's opt-out in its extra JSON. */
internal class CommentSearchRequestOptOut private constructor(
    val requestClass: Class<*>,
    private val builder: ProtobufBuilderPlan,
    private val getExtra: Method,
    private val setExtra: Method
) {
    fun rewrite(request: Any): Any {
        if (!requestClass.isInstance(request)) return request
        val updated = CommentKotlinPurifier.withDisableUnderline(readExtra(request)) ?: return request
        val copy = builder.edit(request) { setExtra.invoke(it, updated) }
        return copy.takeIf { readExtra(it) == updated } ?: request
    }

    private fun readExtra(request: Any): String? = KotlinMossChannel.raw { getExtra.invoke(request) as? String }

    fun installJava(environment: HookEnvironment): Boolean = runCatching {
        val loader = environment.classLoader ?: return@runCatching false
        val moss = Lookup.classOrNull(loader, "$REPLY_PACKAGE.ReplyMoss") ?: return@runCatching false
        val handler = Lookup.classOrNull(loader, "com.bilibili.lib.moss.api.MossResponseHandler")
            ?.takeIf { it.isInterface } ?: return@runCatching false
        val entry = Lookup.methodOrNull(moss, "mainList", requestClass, handler)
            ?.takeIf { !it.isStatic && it.returnType == Void.TYPE } ?: return@runCatching false
        environment.registrar.exact("comment.purify.search.java_request", moss, entry.name, *entry.parameterTypes) {
            before(ParameterAccess.MUTABLE_ARGS) {
                val request = argOrNull(0) ?: return@before
                environment.reportRuntimeEvidence("comments_search_links_removed", FeatureRuntimeStage.OBSERVED)
                val updated = runCatching { rewrite(request) }.getOrElse {
                    environment.reportRuntimeEvidence("comments_search_links_removed", FeatureRuntimeStage.ERROR)
                    return@before
                }
                if (updated !== request) {
                    args[0] = updated
                    environment.reportRuntimeEvidence("comments_search_links_removed", FeatureRuntimeStage.APPLIED)
                }
            }
        }
        true
    }.getOrDefault(false)

    companion object {
        const val REPLY_PACKAGE = "com.bapis.bilibili.main.community.reply.v1"

        fun resolve(loader: ClassLoader?): CommentSearchRequestOptOut? = runCatching {
            val type = Lookup.classOrNull(loader, "$REPLY_PACKAGE.MainListReq") ?: return@runCatching null
            val plan = ProtobufBuilderPlan.resolve(type) ?: return@runCatching null
            val getExtra = Lookup.methodOrNull(type, "getExtra")
                ?.takeIf { !it.isStatic && it.returnType == String::class.java } ?: return@runCatching null
            val setExtra = plan.method("setExtra", String::class.java) ?: return@runCatching null
            CommentSearchRequestOptOut(type, plan, getExtra, setExtra)
        }.getOrNull()
    }
}

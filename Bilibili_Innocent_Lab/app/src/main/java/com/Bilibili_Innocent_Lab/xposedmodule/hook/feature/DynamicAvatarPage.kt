// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature

import com.Bilibili_Innocent_Lab.xposedmodule.runtime.KavaMemberLookup as Lookup
import java.lang.reflect.Method
import java.lang.reflect.Modifier

/** The dynamic avatar strip appends this page independently of the DynAll/DynVideo header. */
internal class DynamicAvatarPage private constructor(
    private val builder: ProtobufBuilderPlan,
    private val rows: Method,
    private val clear: Method,
    private val add: Method,
    private val liveState: Method
) {
    /** Copy only when the visible list changes. Cursor, hasMore and the retained rows belong to the host. */
    fun filter(reply: Any, hideAll: Boolean): Any {
        val source = rows.invoke(reply) as? List<*> ?: return reply
        if (source.isEmpty()) return reply
        val kept = if (hideAll) emptyList() else ProtobufListRetention.retainOrNull(source) {
            !isBroadcast(liveState.invoke(it) as Int)
        } ?: return reply
        return builder.edit(reply) { copy ->
            clear.invoke(copy)
            if (kept.isNotEmpty()) add.invoke(copy, kept)
        }
    }

    companion object {
        const val REPLY = "com.bapis.bilibili.app.dynamic.v2.QuickConsumeMoreAvatarListReply"
        const val RPC = "quickConsumeMoreAvatarList"

        // v2 LiveState wire values. Preserve future states until their display semantics are verified.
        fun isBroadcast(value: Int?): Boolean = value == 1 || value == 2

        fun resolve(reply: Class<*>, builder: ProtobufBuilderPlan): DynamicAvatarPage? {
            if (reply.name != REPLY) return null
            val row = Lookup.methodOrNull(reply, "getUpList", Integer.TYPE)?.returnType ?: return null
            if (row.name != "com.bapis.bilibili.app.dynamic.v2.UpListItem") return null
            val rows = Lookup.methodOrNull(reply, "getUpListList")?.takeIf {
                !Modifier.isStatic(it.modifiers) && List::class.java.isAssignableFrom(it.returnType)
            } ?: return null
            val live = Lookup.methodOrNull(row, "getLiveStateValue")?.takeIf {
                !Modifier.isStatic(it.modifiers) && it.returnType == Integer.TYPE
            } ?: return null
            return DynamicAvatarPage(builder, rows, builder.method("clearUpList") ?: return null,
                builder.method("addAllUpList", Iterable::class.java) ?: return null, live)
        }
    }
}

/** The header publishes the number of live avatars separately from its two row lists. */
internal class DynamicAvatarHeaderEdit(owner: Class<*>, private val plan: ProtobufBuilderPlan) {
    private val liveCount = Lookup.methodOrNull(owner, "getShowLiveNum")?.takeIf {
        !Modifier.isStatic(it.modifiers) && it.returnType == Integer.TYPE
    }
    private val clearLiveCount = plan.method("clearShowLiveNum")

    fun edit(original: Any, replaceRows: ((Any) -> Unit)? = null): Any? {
        val clearCount = clearLiveCount != null && (liveCount?.invoke(original) as? Int ?: 0) > 0
        if (!clearCount && replaceRows == null) return null
        return plan.edit(original) { copy ->
            if (clearCount) clearLiveCount?.invoke(copy)
            replaceRows?.invoke(copy)
        }
    }
}

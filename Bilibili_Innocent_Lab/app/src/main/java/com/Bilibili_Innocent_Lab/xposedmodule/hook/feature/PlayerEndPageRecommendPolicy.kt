// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature

import java.lang.reflect.Method

/** 完播回复的复制与读回约定由两种过滤策略共用，默认对象只在安装阶段解析。 */
internal class PlayerEndPageRelates private constructor(
    private val reply: Class<*>,
    private val list: Method,
    private val count: Method,
    private val default: Any,
    private val builder: ProtobufBuilderPlan,
    private val clear: Method
) {
    fun read(original: Any): List<*>? {
        if (!reply.isInstance(original) || original === default) return null
        return (list.invoke(original) as List<*>).also {
            check(count.invoke(original) == it.size) { "inconsistent-relates" }
        }
    }

    fun replace(
        original: Any,
        source: List<*>,
        retained: List<*>,
        add: Method? = null
    ): PlayerEndPageCleanedReply {
        val copy = builder.edit(original) {
            clear.invoke(it)
            if (retained.isNotEmpty()) requireNotNull(add).invoke(it, retained)
        }
        val readback = list.invoke(copy) as List<*>
        check(count.invoke(copy) == retained.size && readback.size == retained.size &&
            readback.indices.all { readback[it] === retained[it] }) { "relates-readback-failed" }
        return PlayerEndPageCleanedReply(copy, source.size - retained.size)
    }

    companion object {
        fun resolve(access: PlayerEndPageRecommendLocator.Access): PlayerEndPageRelates? = runCatching {
            val default = access.defaultInstance?.invoke(null)?.takeIf(access.reply::isInstance) ?: return@runCatching null
            PlayerEndPageRelates(
                access.reply, access.list ?: return@runCatching null, access.count ?: return@runCatching null, default,
                access.plan ?: return@runCatching null, access.clear ?: return@runCatching null
            )
        }.getOrNull()
    }
}

/** 副本清理与真实读回。自身读取时临时绕过后备 getter，不能拿被 Hook 的 0 证明清理成功。 */
internal class PlayerEndPageRecommendPolicy(access: PlayerEndPageRecommendLocator.Access) {
    private val relates = PlayerEndPageRelates.resolve(access)
    val canCopy: Boolean get() = relates != null
    val transformingResponse: Boolean get() = KotlinMossChannel.isRaw()

    internal fun <T> withOriginalReads(action: () -> T): T = KotlinMossChannel.raw(action)

    fun clean(reply: Any?): PlayerEndPageCleanedReply? {
        if (relates == null || reply == null) return null
        return withOriginalReads {
            val cards = relates.read(reply) ?: return@withOriginalReads null
            if (cards.isEmpty()) return@withOriginalReads null
            relates.replace(reply, cards, emptyList<Any>())
        }
    }
}

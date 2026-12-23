// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature

import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.comment.CommentBindingViews
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.KavaMemberLookup
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.ref.isStatic
import java.lang.reflect.Method

/** 三个外观实验可在同一个 APK 中共存；只在安装时解析，不进入逐条绑定热路径。 */
internal object CommentNativeBindingCatalog {
    const val LEGACY = "com.bilibili.app.comment3.ui.holder.handle.CommentContentRichTextHandler"
    const val NEXT = "com.bilibili.app.comment3.ui.nextholder.handle.CommentNextContentRichTextHandler"
    const val EXP3 = "com.bilibili.app.comment3.ui.nextholderexp3.handle.CommentNextExperiment3ContentRichTextHandler"
    val mainHandlers = listOf(EXP3, NEXT, LEGACY)

    fun bindingMethods(owner: Class<*>): List<Method> {
        val hasItemField = KavaMemberLookup.fields(owner, includeSuperclasses = true).any {
            !it.isStatic && it.type.name.endsWith(".CommentItem")
        }
        return KavaMemberLookup.declaredMethods(owner).filter { method ->
            !method.isStatic && !method.isBridge && !method.isSynthetic &&
                method.returnType == Void.TYPE && method.parameterCount in 1..5 &&
                (hasItemField || method.parameterTypes.any { it.name.endsWith(".CommentItem") }) &&
                method.parameterTypes.any(CommentBindingViews::isBindingType)
        }
    }
}

/** 失败单位留在分母里；没有注册的方法不能由“类存在”升级为完整覆盖。 */
internal class CommentFamilyCoverage {
    private val outcomes = linkedMapOf<String, Int>()

    @Synchronized fun record(family: String, installed: Boolean) {
        outcomes[family] = maxOf(outcomes[family] ?: 0, if (installed) 2 else 0)
    }

    @Synchronized fun record(family: String, result: FeatureInstallResult) {
        val state = when (result) {
            is FeatureInstallResult.Installed -> if (result.complete) 2 else 1
            else -> 0
        }
        outcomes[family] = maxOf(outcomes[family] ?: 0, state)
    }

    @Synchronized fun installedCount(): Int = outcomes.values.count { it > 0 }
    @Synchronized fun isComplete(): Boolean = outcomes.isNotEmpty() && outcomes.values.all { it == 2 }
    @Synchronized fun describe(): String = outcomes.entries.joinToString(",") {
        "${it.key}=${when (it.value) { 2 -> "ok"; 1 -> "partial"; else -> "missing" }}"
    }
}

// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.hostui.follow

/** 分组只使用同一模型对象的归属与首尾；不借用顶层扁平列表判断引用块边界。 */
internal object FollowFeedModelPolicy {
    val descriptionModules = setOf("Desc", "OpusDesc", "OpusDescList")

    fun reference(module: Any, identity: Long, localIdentity: Long, localModules: List<*>,
        quoted: Boolean, embeddedVideo: Boolean): FollowFeedReference? = when {
        quoted && localIdentity > 0 -> FollowFeedReference(localIdentity,
            localModules.firstOrNull() === module, localModules.lastOrNull() === module, quoted = true)
        !quoted && embeddedVideo -> FollowFeedReference(identity, first = true, last = true, quoted = false)
        else -> null
    }
}

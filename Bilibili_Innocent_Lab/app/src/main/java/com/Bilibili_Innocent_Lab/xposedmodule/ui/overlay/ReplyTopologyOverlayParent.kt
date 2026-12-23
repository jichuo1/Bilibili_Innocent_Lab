// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.ui.overlay

/** 独立评论窗口优先；过期／错窗口来源不能退回被评论窗口盖住的 Activity。 */
internal fun <T : Any> replyTopologyOverlayParent(
    sourceRoot: T?, activityDecor: T?, activityContent: T?,
    sourceProvided: Boolean, sourceAttached: Boolean, sameWindow: Boolean
): T? {
    if (sourceProvided) {
        if (!sourceAttached || !sameWindow || sourceRoot == null) return null
        // 即使同属 Activity Window，评论也可能是 decor 上高于 content 的弹层。
        return sourceRoot
    }
    return activityContent ?: activityDecor
}

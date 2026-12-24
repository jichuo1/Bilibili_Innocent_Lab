// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature

/** 宿主运行时诊断的分层证据；只记录阶段是否发生，不记录卡片、评论或用户内容。 */
internal enum class FeatureRuntimeStage {
    ADAPTED,
    OBSERVED,
    APPLIED,
    ERROR
}

internal fun HookEnvironment.reportRuntimeEvidence(
    featureId: String,
    stage: FeatureRuntimeStage,
    delta: Int = 1
) {
    if (delta <= 0) return
    // Diagnostic failures must never escape into a business Hook callback.
    runCatching { runtimeEvidence?.invoke(featureId, stage, delta) }
}

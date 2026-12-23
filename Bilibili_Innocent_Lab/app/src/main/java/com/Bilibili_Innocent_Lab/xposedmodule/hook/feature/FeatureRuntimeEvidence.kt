// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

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

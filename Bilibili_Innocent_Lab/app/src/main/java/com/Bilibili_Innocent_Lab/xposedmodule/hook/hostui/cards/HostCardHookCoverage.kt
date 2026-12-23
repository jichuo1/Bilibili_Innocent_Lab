// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.hostui.cards

/** 按实际可辨认的宿主家族计量；缺失和注册失败留在分母，旧类缺席不强造期望。 */
internal data class HostCardHookCoverage(val hooks: Int, val expected: Int, val ready: Int,
    val states: Map<String, String> = emptyMap()) {
    val complete: Boolean get() = ready == expected
    val label: String get() = if (expected == 0) "not-applicable" else "$ready/$expected"
    companion object { val NONE = HostCardHookCoverage(0, 0, 0) }
}

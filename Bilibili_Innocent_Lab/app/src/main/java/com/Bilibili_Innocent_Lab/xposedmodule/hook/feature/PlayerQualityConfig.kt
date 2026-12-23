// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature

/** 播放器默认画质配置；只允许宿主已长期使用的公开 QN 档位。 */
internal object PlayerQualityConfig {
    val supportedQns: List<Int> = listOf(0, 16, 32, 64, 74, 80, 112, 116, 120, 127)

    fun normalize(qn: Int): Int = qn.takeIf { it in supportedQns } ?: 0
}

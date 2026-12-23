// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.ui.overlay

import kotlin.math.roundToInt

internal object ReplyTopologyPanelSizing {
    fun dimension(available: Int, density: Float, fraction: Float, minDp: Int, maxDp: Int): Int {
        val limit = available.coerceAtLeast(1)
        val minimum = (minDp * density).roundToInt().coerceIn(1, limit)
        val maximum = (maxDp * density).roundToInt().coerceIn(minimum, limit)
        return (limit * fraction).roundToInt().coerceIn(minimum, maximum)
    }
}

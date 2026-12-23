// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.ui.release

internal object ReleaseHighlightsLayout {
    data class Budget(val bodyHeight: Int, val scrollWholeContent: Boolean)
    fun budget(available: Int, padding: Int, fixed: Int, bodyMargins: Int,
        desired: Int, minimumReadableBody: Int): Budget {
        val remaining = (available - padding - fixed - bodyMargins).coerceAtLeast(0)
        return if (remaining < minimumReadableBody)
            Budget((available - padding).coerceAtLeast(1),true)
        else Budget(minOf(desired,remaining),false)
    }
}

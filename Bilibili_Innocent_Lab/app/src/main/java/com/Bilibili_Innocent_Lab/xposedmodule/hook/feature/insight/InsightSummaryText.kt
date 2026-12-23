// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.insight

/** 兼容已有结果缓存：每条概括只在开头保留一个代表性定位，不再暴露相邻尾注。 */
internal object InsightSummaryText {
    fun leadingTimes(text: String): String = text.split("\n\n").joinToString("\n\n") { paragraph ->
        val trimmed = paragraph.trim()
        val references = InsightTimestamp.pattern.findAll(trimmed).toList()
        val prose = InsightTimestamp.pattern.replace(trimmed, "").replace(Regex("[ \t]{2,}"), " ").trim()
        if (trimmed.startsWith("•") && references.isNotEmpty()) {
            val second = references.minOf { it.groupValues[1].toInt() }
            "• [[t:$second]] ${prose.removePrefix("•").trim()}"
        } else prose
    }
}

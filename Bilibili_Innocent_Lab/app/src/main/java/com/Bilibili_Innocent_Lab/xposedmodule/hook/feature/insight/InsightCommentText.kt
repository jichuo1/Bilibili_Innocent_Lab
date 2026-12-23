// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.insight

/** Android ICU 严格要求花括号转义；只在 JVM 运行测试无法发现该平台差异。
 * 仅兼容旧结果段末误带的对象分隔符；正文中的括号、代码和引号不作全局删除。 */
internal object InsightCommentText {
    private val trailingSeparator = Regex("""(?:\}\s*,\s*\{[ \t]*)+(?=\r?\n[ \t]*\r?\n|$)""")
    fun hasTrailingSeparator(text: String): Boolean = trailingSeparator.containsMatchIn(text)
    fun cleanLegacy(text: String): String = trailingSeparator.replace(text, "").trim()
}

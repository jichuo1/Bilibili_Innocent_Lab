// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter

import com.Bilibili_Innocent_Lab.xposedmodule.contract.KotlinSourceScanner
import com.Bilibili_Innocent_Lab.xposedmodule.contract.SourceContract
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 全版本家族化适配硬约束契约（禁止单版本特判 / 单版本拍板）：
 *
 * 1. `hook/hostui/` 所有宿主美化与 UI 兼容代码必须 100% 按控件/能力家族（如旧首页 View、khome Compose、
 *    宿主自研/AndroidX SwipeRefreshLayout 等）建模，严禁读取宿主 `versionCode` 或写死单版本字面量；
 * 2. `hook/` 下其余适配与功能层禁止新增针对单个 B 站版本码的硬编码分支；仅既定跨版本全矩阵核验表
 *    （须覆盖 >= 10 个已核验版本且附带结构/语义兜底）允许保留版本码映射。
 */
class CrossVersionAdaptationDisciplineContractTest {

    @Test
    fun hostUiLayerMustRemainVersionCodeAgnosticAcrossAllHostVersions() {
        val violations = ArrayList<String>()
        for ((path, raw) in SourceContract.mainSourcesUnder("hook/hostui")) {
            val masked = KotlinSourceScanner.masked(raw)
            val versionRefs = HOST_VERSION_IDENTIFIER.findAll(masked).map { it.value }.distinct().toList()
            val versionLiterals = BILI_VERSION_LITERAL.findAll(masked).map { it.value }.distinct().toList()
            if (versionRefs.isNotEmpty() || versionLiterals.isNotEmpty()) {
                violations += "$path: versionRefs=$versionRefs literals=$versionLiterals"
            }
        }
        assertTrue(
            "hook/hostui/ 禁止硬编码宿主版本号或按单版本分支；必须按家族/控件契约覆盖全支持版本跨度。" +
                "Violations: $violations",
            violations.isEmpty()
        )
    }

    @Test
    fun hookLayerMustNotIntroduceSingleVersionHardcodedBranches() {
        val unexpectedFiles = ArrayList<String>()
        val undersizedAllowlisted = ArrayList<String>()
        for ((path, raw) in SourceContract.mainSourcesUnder("hook")) {
            val masked = KotlinSourceScanner.masked(raw)
            val literals = BILI_VERSION_LITERAL.findAll(masked).map { it.value }.toSet()
            if (literals.isEmpty()) continue
            if (path !in VERIFIED_MULTI_VERSION_TABLES) {
                unexpectedFiles += "$path: literals=${literals.sorted()}"
            } else if (literals.size < MIN_VERIFIED_MATRIX_VERSIONS) {
                undersizedAllowlisted += "$path: only ${literals.size} versions (< $MIN_VERIFIED_MATRIX_VERSIONS)"
            }
        }
        assertTrue(
            "禁止在未登记全矩阵验证表的 hook 源码中硬编码 B 站版本码；必须改为家族/结构/语义适配，" +
                "并在改前经跨代版本矩阵（最低支持版 + 过渡版 + 复现版 + 最新版）核验。Unexpected: $unexpectedFiles",
            unexpectedFiles.isEmpty()
        )
        assertTrue(
            "已登记的多版本映射表不得退化为单版本/少数版本特判（须覆盖 >= $MIN_VERIFIED_MATRIX_VERSIONS 个已核验版本）。" +
                "Undersized: $undersizedAllowlisted",
            undersizedAllowlisted.isEmpty()
        )
    }

    companion object {
        private const val MIN_VERIFIED_MATRIX_VERSIONS = 10
        private val HOST_VERSION_IDENTIFIER = Regex("""\b(?:bili|host)?[Vv]ersionCode\b""")
        private val BILI_VERSION_LITERAL = Regex("""\b[789]\d{4}00L?\b""")

        private val VERIFIED_MULTI_VERSION_TABLES = setOf(
            "hook/adapter/PlayerSpeedLocator.kt",
            "hook/adapter/WeChatShareVersionProfile.kt",
            "hook/adapter/locators/CommentTopologyLocator.kt",
            "hook/adapter/locators/MediaQualityAndPlayerLocator.kt",
            "hook/feature/PauseRequestCoverage.kt"
        )
    }
}

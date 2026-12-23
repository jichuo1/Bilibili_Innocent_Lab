// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter

import com.Bilibili_Innocent_Lab.xposedmodule.hook.VersionAdapter.AdaptDiagnostic
import com.Bilibili_Innocent_Lab.xposedmodule.hook.VersionAdapter.AdaptState
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.dex.DexAssistQuery

/** 三类历史 DEX 兜底（更新检查、默认画质、评论回复脉络 mapper）的需求与历史门控。 */
internal object AdaptAssistGate {
    const val ID_PREFIX = "dex.assist"
    const val BLOCK_UPDATE_ID = ID_PREFIX
    const val COMMENT_TOPOLOGY_ID = "$ID_PREFIX.comment_topology"
    const val PLAYER_QUALITY_ID = "$ID_PREFIX.player_quality"

    enum class Family(val diagnosticId: String, val prefix: String, val query: DexAssistQuery) {
        BLOCK_UPDATE(BLOCK_UPDATE_ID, "block-update:", DexAssistQuery.BLOCK_UPDATE),
        PLAYER_QUALITY(PLAYER_QUALITY_ID, "player-quality:", DexAssistQuery.PLAYER_DEFAULT_QUALITY),
        COMMENT_TOPOLOGY(COMMENT_TOPOLOGY_ID, "comment-topology:", DexAssistQuery.COMMENT_REPLY_MAPPER)
    }

    enum class Attempt { NOT_REQUESTED, FOUND, CONCLUSIVE_MISSING, RETRYABLE }

    private val retryableReasons = setOf(
        "no_code_path", "native_unavailable", "query_failed", "too_many_archives",
        "previous_attempt_unfinished", "crashed_or_killed", "no-dex-source"
    )

    fun isRetryableDetail(detail: String): Boolean =
        detail.substringBefore(':') in retryableReasons || detail.substringAfter(':').substringBefore(':') in retryableReasons

    fun isConclusiveMissing(diagnostic: AdaptDiagnostic): Boolean =
        diagnostic.state == AdaptState.MISSING && !isRetryableDetail(diagnostic.detail)

    fun isAttemptedInCache(diagnostic: AdaptDiagnostic): Boolean =
        diagnostic.state == AdaptState.MISSING || (diagnostic.state == AdaptState.NOT_APPLICABLE && isRetryableDetail(diagnostic.detail))

    fun attempt(diagnostics: List<AdaptDiagnostic>?, family: Family): Attempt {
        val d = diagnostics?.lastOrNull { it.id == family.diagnosticId } ?: return Attempt.NOT_REQUESTED
        return when (d.state) {
            AdaptState.FOUND -> Attempt.FOUND
            AdaptState.MISSING -> if (isConclusiveMissing(d)) Attempt.CONCLUSIVE_MISSING else Attempt.RETRYABLE
            else -> Attempt.NOT_REQUESTED
        }
    }

    inline fun needsQuery(enabled: Boolean, cachedPresent: Boolean, attempt: Attempt, directFound: () -> Boolean): Boolean =
        enabled && !cachedPresent && attempt != Attempt.CONCLUSIVE_MISSING && !directFound()

    inline fun needsSupplementalScan(enabled: Boolean, cachedPresent: Boolean, attempt: Attempt, directFound: () -> Boolean): Boolean =
        enabled && !cachedPresent && attempt == Attempt.NOT_REQUESTED && !directFound()

    fun skippedDiagnostic(family: Family, enabled: Boolean, previous: AdaptDiagnostic?, attempt: Attempt): AdaptDiagnostic =
        if (previous != null && (attempt == Attempt.FOUND || attempt == Attempt.CONCLUSIVE_MISSING)) previous
        else AdaptDiagnostic(family.diagnosticId, AdaptState.NOT_APPLICABLE, family.prefix + if (enabled) "not-required" else "feature-disabled")
}

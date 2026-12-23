// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter

import com.Bilibili_Innocent_Lab.xposedmodule.hook.StartupAdapterPlan
import com.Bilibili_Innocent_Lab.xposedmodule.hook.VersionAdapter
import com.Bilibili_Innocent_Lab.xposedmodule.hook.VersionAdapter.AdaptDecision
import com.Bilibili_Innocent_Lab.xposedmodule.hook.VersionAdapter.AdaptResult
import com.Bilibili_Innocent_Lab.xposedmodule.hook.VersionAdapter.AdaptState
import com.Bilibili_Innocent_Lab.xposedmodule.hook.VersionAdapter.CommentPurifyPoints
import com.Bilibili_Innocent_Lab.xposedmodule.hook.VersionAdapter.PausePoints
import com.Bilibili_Innocent_Lab.xposedmodule.hook.VersionAdapter.PlayerQualityPoints
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.locators.MediaQualityAndPlayerLocator

/**
 * 启动期适配决策、`AdaptResult` 缓存合并与启动排除裁剪器：
 * 同步 29 家族由 [SyncFamilyRegistry] 驱动，独立 DEX 字段由 [DexFeatureRegistry] 驱动。
 */
internal object AdaptResultMerger {

    internal fun adaptDecision(
        usable: AdaptResult?, refreshRequested: Boolean,
        coverageMissing: Set<PointFamily>, staleDomains: Set<AdaptDomain> = emptySet()
    ): AdaptDecision = when {
        usable == null || refreshRequested -> AdaptDecision.ADAPT
        coverageMissing.isNotEmpty() || staleDomains.isNotEmpty() -> AdaptDecision.SUPPLEMENT_SILENTLY
        else -> AdaptDecision.REUSE
    }

    internal fun mergeRuntimeWithCached(runtime: AdaptResult?, rawCached: AdaptResult?): AdaptResult? {
        val cached = rawCached?.let {
            val stale = AdaptDomainCatalog.staleDomains(it.domainRuleVersions)
            if (stale.isEmpty()) it else it.withoutDomains(stale)
        }
        if (runtime == null) return cached
        if (cached == null) return runtime
        val retainedQuickLocateIds = DexFeatureRegistry.quickLocateMissingRetainedDiagnosticIds
        val mergedDiagnostics = (runtime.diagnostics.asSequence().map { it.id } + cached.diagnostics.asSequence().map { it.id })
            .distinct().mapNotNull { id ->
                val live = runtime.diagnosticsById[id]
                val stored = cached.diagnosticsById[id]
                when {
                    live == null -> stored
                    stored == null -> live
                    live.state == AdaptState.NOT_APPLICABLE && live.detail == VersionAdapter.PLAN_NOT_REQUESTED -> stored
                    live.state == AdaptState.NOT_REQUESTED -> live
                    stored.state == AdaptState.FOUND && live.state != AdaptState.FOUND -> stored
                    id.startsWith(AdaptAssistGate.ID_PREFIX) && stored.state == AdaptState.FOUND -> stored
                    id == KotlinDefaultWordsLocator.DIAGNOSTIC && runtime.homeTopBar?.kotlinDefaultWords == null && stored.state == AdaptState.MISSING -> stored
                    id in retainedQuickLocateIds && stored.state == AdaptState.MISSING && live.state == AdaptState.NOT_APPLICABLE && live.detail == "quick-locate" -> stored
                    else -> live
                }
            }.toList()
        val draft = AdaptResultDraft.from(runtime).apply {
            biliVersionCode = cached.biliVersionCode
            ts = cached.ts
            hostFingerprint = cached.hostFingerprint
            diagnostics = mergedDiagnostics
            dexSourceFingerprint = cached.dexSourceFingerprint
            coverage = AdaptCoverage.merge(runtime.coverage, cached.coverage)
            domainRuleVersions = cached.domainRuleVersions
        }
        SyncFamilyRegistry.mergeAll(runtime, cached, draft)
        // 显式保留 pause.apiEntry 与 commentPurify 合并契约锚点
        draft.pause = PausePoints(
            requestMethods = (runtime.pause.requestMethods + cached.pause.requestMethods).distinct(),
            legacyCallback = runtime.pause.legacyCallback ?: cached.pause.legacyCallback,
            panelShow = runtime.pause.panelShow ?: cached.pause.panelShow,
            countdown = runtime.pause.countdown ?: cached.pause.countdown,
            apiEntry = runtime.pause.apiEntry ?: cached.pause.apiEntry
        )
        draft.commentPurify = mergeCommentPurify(runtime.commentPurify, cached.commentPurify)
        DexFeatureRegistry.mergeAll(runtime, cached, draft)
        return applyStartupExclusions(draft.build())
    }

    internal fun applyStartupExclusions(result: AdaptResult): AdaptResult {
        if (result.startupExcluded.isEmpty()) return result
        val draft = AdaptResultDraft.from(result)
        SyncFamilyRegistry.stripStartupExcluded(result.startupExcluded, draft)
        draft.diagnostics = result.diagnostics.map { d ->
            if (d.id == "protocol.structure" || StartupAdapterPlan.diagnosticFamily(d.id)?.name in result.startupExcluded) {
                d.copy(state = AdaptState.NOT_REQUESTED, detail = "startup-not-requested")
            } else d
        }
        return draft.build()
    }

    internal fun mergePlayerQuality(live: PlayerQualityPoints?, cached: PlayerQualityPoints?): PlayerQualityPoints? {
        live ?: return cached
        cached ?: return live
        val global = if (MediaQualityAndPlayerLocator.usesLegacyQualityHelper(live) &&
            cached.defaultQualityMethod != null && !MediaQualityAndPlayerLocator.usesLegacyQualityHelper(cached)) {
            cached.defaultQualityMethod
        } else live.defaultQualityMethod ?: cached.defaultQualityMethod
        return PlayerQualityPoints(
            global, (live.capabilitySignals + cached.capabilitySignals).distinct(),
            StoryQualityLocator.merge(live.story, cached.story), live.normalAutoSwitch ?: cached.normalAutoSwitch
        )
    }

    internal fun mergeCommentPurify(live: CommentPurifyPoints?, cached: CommentPurifyPoints?): CommentPurifyPoints? = when {
        live == null -> cached
        cached == null -> live
        else -> live.copy(quickReplyDialogMethods = live.quickReplyDialogMethods.ifEmpty { cached.quickReplyDialogMethods })
    }
}

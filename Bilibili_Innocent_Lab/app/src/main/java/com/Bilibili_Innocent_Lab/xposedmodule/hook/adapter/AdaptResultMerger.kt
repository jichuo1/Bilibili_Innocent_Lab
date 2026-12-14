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
 * 启动期适配决策、`AdaptResult` 缓存合并与启动排除裁剪器。
 *
 * 独立 DEX 特性字段的合并策略统一由 [DexFeatureRegistry.mergeAll] 驱动，消除手工逐字段同步。
 */
internal object AdaptResultMerger {

    internal fun adaptDecision(
        usable: AdaptResult?,
        refreshRequested: Boolean,
        coverageMissing: Set<PointFamily>,
        staleDomains: Set<AdaptDomain> = emptySet()
    ): AdaptDecision = when {
        usable == null || refreshRequested -> AdaptDecision.ADAPT
        coverageMissing.isNotEmpty() || staleDomains.isNotEmpty() -> AdaptDecision.SUPPLEMENT_SILENTLY
        else -> AdaptDecision.REUSE
    }

    /**
     * 以实时结构定位为主，只用已经过宿主指纹校验的缓存补齐缺失点。
     */
    internal fun mergeRuntimeWithCached(
        runtime: AdaptResult?,
        rawCached: AdaptResult?
    ): AdaptResult? {
        val cached = rawCached?.let {
            val stale = AdaptDomainCatalog.staleDomains(it.domainRuleVersions)
            if (stale.isEmpty()) it else it.withoutDomains(stale)
        }
        if (runtime == null) return cached
        if (cached == null) return runtime
        val retainedQuickLocateIds = DexFeatureRegistry.quickLocateMissingRetainedDiagnosticIds
        val mergedDiagnostics = (runtime.diagnostics.asSequence().map { it.id } +
            cached.diagnostics.asSequence().map { it.id })
            .distinct()
            .mapNotNull { id ->
                val live = runtime.diagnosticsById[id]
                val stored = cached.diagnosticsById[id]
                when {
                    live == null -> stored
                    stored == null -> live
                    live.state == AdaptState.NOT_APPLICABLE && live.detail == VersionAdapter.PLAN_NOT_REQUESTED -> stored
                    live.state == AdaptState.NOT_REQUESTED -> live
                    stored.state == AdaptState.FOUND && live.state != AdaptState.FOUND -> stored
                    id.startsWith(AdaptAssistGate.ID_PREFIX) && stored.state == AdaptState.FOUND -> stored
                    id == KotlinDefaultWordsLocator.DIAGNOSTIC &&
                        runtime.homeTopBar?.kotlinDefaultWords == null &&
                        stored.state == AdaptState.MISSING -> stored
                    id in retainedQuickLocateIds &&
                        stored.state == AdaptState.MISSING && live.state == AdaptState.NOT_APPLICABLE &&
                        live.detail == "quick-locate" -> stored
                    else -> live
                }
            }
            .toList()
        val draft = AdaptResultDraft.from(runtime).apply {
            biliVersionCode = cached.biliVersionCode
            ts = cached.ts
            commentLow = runtime.commentLow ?: cached.commentLow
            commentHigh = runtime.commentHigh ?: cached.commentHigh
            mineEntry = runtime.mineEntry ?: cached.mineEntry
            pause = PausePoints(
                requestMethods = (runtime.pause.requestMethods + cached.pause.requestMethods).distinct(),
                legacyCallback = runtime.pause.legacyCallback ?: cached.pause.legacyCallback,
                panelShow = runtime.pause.panelShow ?: cached.pause.panelShow,
                countdown = runtime.pause.countdown ?: cached.pause.countdown,
                apiEntry = runtime.pause.apiEntry ?: cached.pause.apiEntry
            )
            banner = runtime.banner ?: cached.banner
            homeTopBar = runtime.homeTopBar?.let { live ->
                live.copy(kotlinDefaultWords = live.kotlinDefaultWords ?: cached.homeTopBar?.kotlinDefaultWords)
            } ?: cached.homeTopBar
            mineVip = runtime.mineVip ?: cached.mineVip
            blockUpdate = runtime.blockUpdate ?: cached.blockUpdate
            dynamicTabs = runtime.dynamicTabs ?: cached.dynamicTabs
            fullNumbers = runtime.fullNumbers ?: cached.fullNumbers
            playerPortrait = runtime.playerPortrait ?: cached.playerPortrait
            playerInteractiveOverlays = runtime.playerInteractiveOverlays ?: cached.playerInteractiveOverlays
            pgcAutoActivityPopup = runtime.pgcAutoActivityPopup ?: cached.pgcAutoActivityPopup
            playerStatusBar = runtime.playerStatusBar ?: cached.playerStatusBar
            homeRecommendFeed = runtime.homeRecommendFeed ?: cached.homeRecommendFeed
            videoRelate = runtime.videoRelate ?: cached.videoRelate
            homeTabs = runtime.homeTabs ?: cached.homeTabs
            homeComponents = runtime.homeComponents ?: cached.homeComponents
            mineComponents = runtime.mineComponents ?: cached.mineComponents
            mineAccountMine = runtime.mineAccountMine ?: cached.mineAccountMine
            storyFeed = runtime.storyFeed ?: cached.storyFeed
            bottomBar = runtime.bottomBar ?: cached.bottomBar
            playerQuality = mergePlayerQuality(runtime.playerQuality, cached.playerQuality)
            teenagersMode = runtime.teenagersMode ?: cached.teenagersMode
            commentPurify = mergeCommentPurify(runtime.commentPurify, cached.commentPurify)
            commentFilter = runtime.commentFilter ?: cached.commentFilter
            commentTopology = runtime.commentTopology ?: cached.commentTopology
            commentSection = runtime.commentSection ?: cached.commentSection
            splashAds = runtime.splashAds ?: cached.splashAds
            hostFingerprint = cached.hostFingerprint
            diagnostics = mergedDiagnostics
            dexSourceFingerprint = cached.dexSourceFingerprint
            coverage = AdaptCoverage.merge(runtime.coverage, cached.coverage)
            domainRuleVersions = cached.domainRuleVersions
        }
        DexFeatureRegistry.mergeAll(runtime, cached, draft)
        return applyStartupExclusions(draft.build())
    }

    internal fun applyStartupExclusions(result: AdaptResult): AdaptResult {
        if (result.startupExcluded.isEmpty()) return result
        fun requested(family: StartupAdapterPlan.Family) = family.name !in result.startupExcluded
        return result.copy(
            dynamicTabs = result.dynamicTabs.takeIf { requested(StartupAdapterPlan.Family.DYNAMIC_TABS) },
            fullNumbers = result.fullNumbers.takeIf { requested(StartupAdapterPlan.Family.FULL_NUMBERS) },
            playerPortrait = result.playerPortrait.takeIf { requested(StartupAdapterPlan.Family.PLAYER_PORTRAIT) },
            playerInteractiveOverlays = result.playerInteractiveOverlays.takeIf { requested(StartupAdapterPlan.Family.PLAYER_INTERACTIVE) },
            pgcAutoActivityPopup = result.pgcAutoActivityPopup.takeIf { requested(StartupAdapterPlan.Family.PGC_POPUP) },
            playerStatusBar = result.playerStatusBar.takeIf { requested(StartupAdapterPlan.Family.PLAYER_STATUS_BAR) },
            playerQuality = result.playerQuality.takeIf { requested(StartupAdapterPlan.Family.PLAYER_QUALITY) },
            teenagersMode = result.teenagersMode.takeIf { requested(StartupAdapterPlan.Family.TEENAGERS) },
            commentPurify = result.commentPurify.takeIf { requested(StartupAdapterPlan.Family.COMMENT_PURIFY) },
            commentFilter = result.commentFilter.takeIf { requested(StartupAdapterPlan.Family.COMMENT_FILTER) },
            commentTopology = result.commentTopology.takeIf { requested(StartupAdapterPlan.Family.COMMENT_TOPOLOGY) },
            commentSection = result.commentSection.takeIf { requested(StartupAdapterPlan.Family.COMMENT_SECTION) },
            splashAds = result.splashAds.takeIf { requested(StartupAdapterPlan.Family.SPLASH) },
            videoRelate = result.videoRelate.takeIf { requested(StartupAdapterPlan.Family.VIDEO_RELATE) },
            diagnostics = result.diagnostics.map { diagnostic ->
                val family = StartupAdapterPlan.diagnosticFamily(diagnostic.id)
                if (diagnostic.id == "protocol.structure" || family?.name in result.startupExcluded) {
                    diagnostic.copy(state = AdaptState.NOT_REQUESTED, detail = "startup-not-requested")
                } else {
                    diagnostic
                }
            }
        )
    }

    internal fun mergePlayerQuality(live: PlayerQualityPoints?, cached: PlayerQualityPoints?): PlayerQualityPoints? {
        live ?: return cached
        cached ?: return live
        val global = if (
            MediaQualityAndPlayerLocator.usesLegacyQualityHelper(live) &&
            cached.defaultQualityMethod != null &&
            !MediaQualityAndPlayerLocator.usesLegacyQualityHelper(cached)
        ) {
            cached.defaultQualityMethod
        } else {
            live.defaultQualityMethod ?: cached.defaultQualityMethod
        }
        return PlayerQualityPoints(
            global,
            (live.capabilitySignals + cached.capabilitySignals).distinct(),
            StoryQualityLocator.merge(live.story, cached.story),
            live.normalAutoSwitch ?: cached.normalAutoSwitch
        )
    }

    internal fun mergeCommentPurify(live: CommentPurifyPoints?, cached: CommentPurifyPoints?): CommentPurifyPoints? = when {
        live == null -> cached
        cached == null -> live
        else -> live.copy(quickReplyDialogMethods = live.quickReplyDialogMethods.ifEmpty { cached.quickReplyDialogMethods })
    }
}

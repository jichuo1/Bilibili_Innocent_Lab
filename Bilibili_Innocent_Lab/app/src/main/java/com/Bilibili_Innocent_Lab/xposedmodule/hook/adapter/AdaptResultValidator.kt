// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter

import com.Bilibili_Innocent_Lab.xposedmodule.hook.VersionAdapter.AdaptResult
import com.Bilibili_Innocent_Lab.xposedmodule.hook.VersionAdapter.AdaptState
import com.Bilibili_Innocent_Lab.xposedmodule.hook.VersionAdapter.CommentTopologyPoints
import com.Bilibili_Innocent_Lab.xposedmodule.hook.VersionAdapter.HomeRecommendFeedPoints
import com.Bilibili_Innocent_Lab.xposedmodule.hook.VersionAdapter.HookPoint
import com.Bilibili_Innocent_Lab.xposedmodule.hook.VersionAdapter.VideoRelatePoints
import com.Bilibili_Innocent_Lab.xposedmodule.hook.VersionAdapterContract
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.PauseRequestCoverage

/** 适配缓存结构与可用性校验器（fail-closed）；独立 DEX 字段统一委托 [DexFeatureRegistry.validateAll]。 */
internal object AdaptResultValidator {

    internal const val PLAYER_INTERACTIVE_PRESERVED_VIDEO_POINT_CLEAR = "clearVideoPoint"
    internal val DEX_SOURCE_FINGERPRINT_PATTERN = Regex("^dex-v1:[1-9][0-9]*:[0-9a-f]{64}$")
    internal val PROTOCOL_FINGERPRINT_PATTERN = Regex("protocol-v1:[0-9]+:[0-9a-f]{24}")
    internal val REBIND_PROTOCOL_FINGERPRINT_PATTERN = Regex("^protocol-v1:[1-9][0-9]*:[0-9a-f]{24}$")

    internal val SPLASH_SIGNAL_METHOD_NAMES: Map<String, Set<String>> = mapOf(
        "is_ad" to setOf("getIsAd", "isAd"), "is_ad_loc" to setOf("getIsAdLoc", "isAdLoc"),
        "cm_mark" to setOf("getCmMark"), "ad_cb" to setOf("getAdCb"),
        "uri" to setOf("getUri"), "card_type" to setOf("getCardType"), "server_type" to setOf("getServerType")
    )
    internal val PLAYER_QUALITY_CAPABILITY_SIGNALS: Set<String> = setOf("stream_quality", "vip_entitlement", "codec")

    internal fun HookPoint.isValidHookPoint(): Boolean =
        className.isNotBlank() && methodName.isNotBlank() && paramClassNames?.all { it.isNotBlank() } != false
    private fun allOptionalHooksValid(vararg points: HookPoint?) = points.all { it == null || it.isValidHookPoint() }
    private fun allHookListsValid(vararg lists: List<HookPoint>) = lists.all { l -> l.all { it.isValidHookPoint() } }
    private fun List<HookPoint>.isNonEmptyValidHooks() = isNotEmpty() && all { it.isValidHookPoint() }

    internal fun isValidLegacyStoryDanmakuBind(point: HookPoint): Boolean =
        point.isValidHookPoint() && point.className == LegacyStoryDanmakuAdapter.OWNER && point.viewField == null &&
            point.paramClassNames?.size == 2 && point.paramClassNames[1] == "int" && point.paramClassNames[0].isNotBlank()

    internal fun isUsableWith(result: AdaptResult, expectedFingerprint: String): Boolean =
        result.startupExcluded.isEmpty() && result.diagnostics.none { it.state == AdaptState.NOT_REQUESTED } &&
            result.hostFingerprint == expectedFingerprint && isStructurallyValid(result)

    internal fun isStructurallyValid(result: AdaptResult): Boolean =
        isCoreMetadataValid(result) && isPlayerAndUiPointsValid(result) && isFeedAndMinePointsValid(result) &&
            isCommentAndSplashPointsValid(result) && DexFeatureRegistry.validateAll(result) && isCoverageAndDiagnosticsValid(result)

    private fun isCoreMetadataValid(r: AdaptResult): Boolean =
        r.startupExcluded.isEmpty() && r.diagnostics.none { it.state == AdaptState.NOT_REQUESTED } &&
            r.biliVersionCode >= 0 && r.hostFingerprint.isNotBlank() &&
            (r.dexSourceFingerprint == AdaptCacheStore.DEX_SOURCE_UNAVAILABLE || r.dexSourceFingerprint.matches(DEX_SOURCE_FINGERPRINT_PATTERN)) &&
            r.protocolFingerprint.matches(PROTOCOL_FINGERPRINT_PATTERN)

    private fun isPlayerAndUiPointsValid(r: AdaptResult): Boolean {
        val pause = r.pause
        if (!pause.requestMethods.all { it.isValidHookPoint() } || !allOptionalHooksValid(pause.legacyCallback, pause.panelShow, pause.countdown)) return false
        if (pause.apiEntry?.let { !it.isValidHookPoint() || it.viewField != null || !PauseRequestCoverage.allowedApiOwnerName(it.className) } == true) return false
        if (r.playerPortrait?.visibilityMethods?.isNonEmptyValidHooks() == false || r.pgcAutoActivityPopup?.isValid() == false) return false
        r.playerInteractiveOverlays?.let { v ->
            val ok = v.families.all { f ->
                f.replyClassName.isNotBlank() && allOptionalHooksValid(f.guideGetter, f.guideDefault, f.dmGetter, f.dmDefault) &&
                    allHookListsValid(f.guideClears, f.dmClears) &&
                    f.guideClears.none { it.methodName == PLAYER_INTERACTIVE_PRESERVED_VIDEO_POINT_CLEAR } &&
                    (f.dmGetter != null || f.dmClears.isEmpty())
            }
            if (!ok || !allHookListsValid(v.mossExecutes, v.mossAsync) ||
                !allOptionalHooksValid(v.commandGetter, v.commandClear, v.commandDefault, v.commandActivityMetaClear) ||
                (v.families.isEmpty() && v.commandClear == null)) return false
        }
        if (r.playerStatusBar?.onCreateMethods?.isNonEmptyValidHooks() == false) return false
        r.playerQuality?.let { v ->
            if ((v.defaultQualityMethod == null && v.story == null && v.normalAutoSwitch == null) ||
                v.defaultQualityMethod?.isValidHookPoint() == false || !v.capabilitySignals.all { it in PLAYER_QUALITY_CAPABILITY_SIGNALS } ||
                v.story?.isStructurallyValid() == false) return false
            if (v.normalAutoSwitch?.let { !it.isValidHookPoint() || it.viewField != null || it.paramClassNames != emptyList<String>() || !NormalQualityLocator.allowedAutoSwitchOwner(it.className) } == true) return false
        }
        return r.teenagersMode?.onCreateMethods?.isNonEmptyValidHooks() != false
    }

    private fun isFeedPointsValid(p: HomeRecommendFeedPoints): Boolean =
        p.responseItemGetters.isNonEmptyValidHooks() && p.holderTypeGetter.isValidHookPoint() &&
            allOptionalHooksValid(
                p.bizTypeGetter, p.adInfoGetter, p.cardGotoGetter, p.goToGetter, p.uriGetter, p.paramGetter,
                p.titleGetter, p.subtitleGetter, p.descGetter, p.playerArgsGetter, p.cardTypeGetter,
                p.playerArgsDurationGetter, p.argsGetter, p.argsTidGetter, p.argsTnameGetter, p.dislikeReasonSetter,
                p.dislikeRecordSetter, p.dislikeAnchorGetter, p.dislikeTypeGetter, p.argsRidGetter,
                p.feedbackItemExtendGetter, p.feedbackItemIdGetter, p.feedbackDialogFragmentCreate,
                p.feedbackGroupItemsGetter, p.feedbackGroupStyleGetter, p.feedbackGroupTitleGetter, p.feedbackGroupCopy,
                p.feedbackItemConstructor, p.feedbackItemTitleGetter, p.feedbackItemTypeGetter,
                p.feedbackItemOnClickGetter, p.argsUpIdGetter, p.argsUpNameGetter, p.intentHandlerOnCreate
            ) &&
            (p.argsGetter != null || (p.argsUpIdGetter == null && p.argsUpNameGetter == null && p.argsRidGetter == null && p.argsTidGetter == null)) &&
            (p.dislikeAnchorGetter != null || (p.dislikeReasonSetter == null && p.dislikeRecordSetter == null)) &&
            if (p.playerArgsGetter == null) p.playerArgsDurationField.isNullOrBlank() && p.playerArgsDurationGetter == null
            else !p.playerArgsDurationField.isNullOrBlank() || p.playerArgsDurationGetter != null

    private fun isRelatePointsValid(p: VideoRelatePoints): Boolean =
        p.responseItemGetters.isNonEmptyValidHooks() &&
            (listOf(p.cardCaseGetters, p.gotoGetters, p.cardTypeGetters, p.relateCardTypeGetters, p.fromSourceTypeGetters,
                p.fromSourceTypeChains, p.relateCardTypeValueGetters, p.directDurationGetters, p.durationChains,
                p.reasonChains, p.commercialEvidenceChains).any { it.isNotEmpty() }) &&
            allHookListsValid(p.cardCaseGetters, p.gotoGetters, p.cardTypeGetters, p.relateCardTypeGetters, p.fromSourceTypeGetters, p.relateCardTypeValueGetters, p.directDurationGetters) &&
            p.fromSourceTypeChains.all { it.itemGetter.isValidHookPoint() && it.sourceTypeGetter.isValidHookPoint() } &&
            p.durationChains.all { it.itemGetter.isValidHookPoint() && it.durationGetter.isValidHookPoint() } &&
            p.commercialEvidenceChains.all { it.steps.size in 1..2 && it.steps.all { s -> s.isValidHookPoint() } } &&
            (p.reasonChains + p.authorNameChains + p.authorMidChains + p.tagNameChains + p.publishTextChains).all { it.steps.size in 1..3 && it.steps.all { s -> s.isValidHookPoint() } } &&
            p.detailRelateService?.let { it.componentFactory.isValidHookPoint() && it.typeField?.isNotBlank() != false && allOptionalHooksValid(it.typeGetter, it.titleGetter) } != false

    private fun isFeedAndMinePointsValid(r: AdaptResult): Boolean {
        if (r.banner?.let { it.bannerClassName.isBlank() || !it.lifecycleMethods.all { m -> m.isValidHookPoint() } } == true) return false
        r.homeTopBar?.let { v ->
            if (v.gameMenu?.let { it.isValidHookPoint() && !it.viewField.isNullOrBlank() } == false ||
                v.composeGameMenu?.isValidHookPoint() == false ||
                v.baseOnViewCreated?.let { it.isValidHookPoint() && !it.viewField.isNullOrBlank() } == false ||
                !v.defaultWordMethods.all { it.isValidHookPoint() } ||
                v.kotlinDefaultWords?.let { it.isValidHookPoint() && it.paramClassNames?.size in 4..5 } == false) return false
        }
        if (r.mineEntry?.let { it.groupListField.isBlank() || !it.buildMethods.all { m -> m.isValidHookPoint() } || !it.clickMethod.isValidHookPoint() } == true) return false
        if (r.mineVip?.let { !it.onResume.isValidHookPoint() || it.onResume.viewField.isNullOrBlank() || it.bindingField.isBlank() || !it.rootGetter.isValidHookPoint() } == true) return false
        if (r.dynamicTabs?.let { !allOptionalHooksValid(it.listGetter, it.addTab, it.tabCustomViewGetter) || listOf(it.mediatorTabClassName, it.itemClassName, it.itemTitleField, it.itemNameField).any(String::isBlank) } == true) return false
        if (r.fullNumbers?.formatterMethods?.isNonEmptyValidHooks() == false || r.homeRecommendFeed?.let(::isFeedPointsValid) == false || r.videoRelate?.let(::isRelatePointsValid) == false) return false
        if (r.homeTabs?.let { !it.buildMethod.isValidHookPoint() || listOf(it.resourceClassName, it.idField, it.titleField, it.uriField).any(String::isBlank) } == true) return false
        if (r.homeComponents?.let { !it.onViewCreated.isValidHookPoint() || !it.parentFragmentGetter.isValidHookPoint() } == true) return false
        r.mineComponents?.let { v ->
            val getterOk = v.itemListGetters.isNonEmptyValidHooks() && v.itemTitleGetters.isNonEmptyValidHooks()
            val legacyOk = v.legacyBuildMethods.isNonEmptyValidHooks() &&
                listOf(v.legacyGroupListField, v.legacyGroupClassName, v.legacyItemListField, v.legacyItemClassName, v.legacyItemTitleField).none { it.isNullOrBlank() }
            if (!getterOk && !legacyOk) return false
        }
        r.storyFeed?.let { v ->
            val targets = arrayOf(v.adGetter, v.liveGetter, v.gameGetter, v.bangumiGetter, v.courseGetter, v.musicGetter, v.cartInfoGetter, v.dramaPromptGetter, v.seasonInfoGetter)
            if ((v.responseItemGetters.isEmpty() && v.pagerListMethods.isEmpty()) || !allHookListsValid(v.responseItemGetters, v.pagerListMethods) ||
                targets.all { it == null } || !allOptionalHooksValid(*targets, v.seasonTypeGetter) || (v.seasonInfoGetter == null) != (v.seasonTypeGetter == null)) return false
        }
        return r.bottomBar?.let { !it.tabsGetter.isValidHookPoint() || !it.bindTabMethod.isValidHookPoint() || it.itemClassName.isBlank() || it.itemStringFields.isEmpty() || it.itemStringFields.any(String::isBlank) } != true
    }

    private fun isCommentAndSplashPointsValid(r: AdaptResult): Boolean {
        if (!allOptionalHooksValid(r.commentLow, r.commentHigh, r.blockUpdate)) return false
        r.commentPurify?.let { v ->
            if ((v.urlMapGetters.isEmpty() && v.emptyPageGetters.isEmpty() && v.voteWidgetMethods.isEmpty() && v.follow == null && v.qoe == null && v.operations.isEmpty() && v.quickReplyDialogMethods.isEmpty() && v.urlSchemaGetters.isEmpty()) ||
                !allHookListsValid(v.urlMapGetters, v.urlSchemaGetters, v.voteWidgetMethods, v.quickReplyDialogMethods) ||
                !v.emptyPageGetters.all { it.contentGetter.isValidHookPoint() && it.defaultInstanceGetter.isValidHookPoint() }) return false
            v.follow?.let { f ->
                if ((f.widgetStateMethods.isEmpty() && f.headerBindMethods.isEmpty()) || !allHookListsValid(f.widgetStateMethods, f.headerBindMethods) ||
                    (f.headerBindMethods.isNotEmpty() && f.followButtonClassName.isNullOrBlank())) return false
            }
            if ((listOfNotNull(v.qoe) + v.operations).any { !it.presenceGetter.isValidHookPoint() || !it.contentGetter.isValidHookPoint() || !it.defaultInstanceGetter.isValidHookPoint() }) return false
        }
        r.commentFilter?.let { v ->
            if (!v.replyListGetters.isNonEmptyValidHooks() || !v.topReplyGetters.all { it.isValidHookPoint() } ||
                !allOptionalHooksValid(v.contentGetter, v.messageGetter, v.memberGetter, v.levelGetter, v.memberV2Getter, v.memberV2BasicGetter,
                    v.memberV2LevelGetter, v.atNameCountGetter, v.atNameMapGetter, v.memberNameGetter, v.memberMidGetter, v.memberV2NameGetter, v.memberV2MidGetter, v.replyDefaultInstanceGetter)) return false
        }
        if (r.commentTopology?.let { v -> v.mapperMethods.isEmpty() || v.mapperMethods.size > CommentTopologyPoints.MAX_MAPPER_METHODS || !v.mapperMethods.all { it.isValidHookPoint() } || v.replyMossClassName.isBlank() || !v.hasRequiredMethods() || !v.methods.values.all { it.isValidHookPoint() } } == true) return false
        if (r.commentSection?.let { v -> v.listConstructors.isEmpty() || v.listConstructors.any { it.className.isBlank() || it.paramClassNames.isEmpty() || it.paramClassNames.any(String::isBlank) || it.listParameterIndex !in it.paramClassNames.indices } || !v.locatableTagGetter.isValidHookPoint() } == true) return false
        return r.splashAds?.let { !it.listGetters.isNonEmptyValidHooks() || !it.itemSignalGetters.all { s -> s.role in SPLASH_SIGNAL_METHOD_NAMES && s.getter.isValidHookPoint() } } != true
    }

    private fun isCoverageAndDiagnosticsValid(r: AdaptResult): Boolean {
        if (r.coverage?.let { cov -> !cov.attempted.all { cov.attempt(it) != AdaptAssistGate.Attempt.FOUND || r.hasPoint(it) } } == true) return false
        if (!r.domainRuleVersions.all { (k, v) -> k in VersionAdapterContract.DOMAIN_RULE_VERSIONS && v >= 0 }) return false
        return r.diagnostics.map { it.id }.let { ids -> ids.all(String::isNotBlank) && ids.distinct().size == ids.size }
    }
}

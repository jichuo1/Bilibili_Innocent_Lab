package com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter

import com.Bilibili_Innocent_Lab.xposedmodule.hook.VersionAdapter.AdaptResult
import com.Bilibili_Innocent_Lab.xposedmodule.hook.VersionAdapter.AdaptState
import com.Bilibili_Innocent_Lab.xposedmodule.hook.VersionAdapter.CommentTopologyPoints
import com.Bilibili_Innocent_Lab.xposedmodule.hook.VersionAdapter.HomeRecommendFeedPoints
import com.Bilibili_Innocent_Lab.xposedmodule.hook.VersionAdapter.HookPoint
import com.Bilibili_Innocent_Lab.xposedmodule.hook.VersionAdapter.VideoRelatePoints
import com.Bilibili_Innocent_Lab.xposedmodule.hook.VersionAdapterContract
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.PauseRequestCoverage

/**
 * 适配缓存结构与可用性校验器（fail-closed）。
 *
 * 独立 DEX 特性字段的结构校验统一委托 [DexFeatureRegistry.validateAll]，避免与编解码校验漂移，
 * 且全程不触发 `VersionAdapter.<clinit>`。
 */
internal object AdaptResultValidator {

    /** 不应被清除的新版本互动入口方法名（全家族共用唯一真值）。 */
    internal const val PLAYER_INTERACTIVE_PRESERVED_VIDEO_POINT_CLEAR = "clearVideoPoint"

    internal val DEX_SOURCE_FINGERPRINT_PATTERN = Regex("^dex-v1:[1-9][0-9]*:[0-9a-f]{64}$")
    internal val PROTOCOL_FINGERPRINT_PATTERN = Regex("protocol-v1:[0-9]+:[0-9a-f]{24}")
    internal val REBIND_PROTOCOL_FINGERPRINT_PATTERN = Regex("^protocol-v1:[1-9][0-9]*:[0-9a-f]{24}$")

    internal val SPLASH_SIGNAL_METHOD_NAMES: Map<String, Set<String>> = mapOf(
        "is_ad" to setOf("getIsAd", "isAd"),
        "is_ad_loc" to setOf("getIsAdLoc", "isAdLoc"),
        "cm_mark" to setOf("getCmMark"),
        "ad_cb" to setOf("getAdCb"),
        "uri" to setOf("getUri"),
        "card_type" to setOf("getCardType"),
        "server_type" to setOf("getServerType")
    )

    internal val PLAYER_QUALITY_CAPABILITY_SIGNALS: Set<String> = setOf("stream_quality", "vip_entitlement", "codec")

    internal fun HookPoint.isValidHookPoint(): Boolean =
        className.isNotBlank() && methodName.isNotBlank() && paramClassNames?.all { it.isNotBlank() } != false

    private fun allOptionalHooksValid(vararg points: HookPoint?): Boolean =
        points.all { it == null || it.isValidHookPoint() }

    private fun allHookListsValid(vararg lists: List<HookPoint>): Boolean =
        lists.all { list -> list.all { it.isValidHookPoint() } }

    private fun List<HookPoint>.isNonEmptyValidHooks(): Boolean =
        isNotEmpty() && all { it.isValidHookPoint() }

    internal fun isValidLegacyStoryDanmakuBind(point: HookPoint): Boolean =
        point.isValidHookPoint() &&
            point.className == LegacyStoryDanmakuAdapter.OWNER &&
            point.viewField == null &&
            point.paramClassNames?.size == 2 &&
            point.paramClassNames[1] == "int" &&
            point.paramClassNames[0].isNotBlank()

    internal fun isUsableWith(result: AdaptResult, expectedFingerprint: String): Boolean =
        result.startupExcluded.isEmpty() &&
            result.diagnostics.none { it.state == AdaptState.NOT_REQUESTED } &&
            result.hostFingerprint == expectedFingerprint &&
            isStructurallyValid(result)

    internal fun isStructurallyValid(result: AdaptResult): Boolean =
        isCoreMetadataValid(result) &&
            isPlayerAndUiPointsValid(result) &&
            isFeedAndMinePointsValid(result) &&
            isCommentAndSplashPointsValid(result) &&
            DexFeatureRegistry.validateAll(result) &&
            isCoverageAndDiagnosticsValid(result)

    private fun isCoreMetadataValid(result: AdaptResult): Boolean =
        result.startupExcluded.isEmpty() &&
            result.diagnostics.none { it.state == AdaptState.NOT_REQUESTED } &&
            result.biliVersionCode >= 0 &&
            result.hostFingerprint.isNotBlank() &&
            (result.dexSourceFingerprint == AdaptCacheStore.DEX_SOURCE_UNAVAILABLE ||
                result.dexSourceFingerprint.matches(DEX_SOURCE_FINGERPRINT_PATTERN)) &&
            result.protocolFingerprint.matches(PROTOCOL_FINGERPRINT_PATTERN)

    private fun isPlayerAndUiPointsValid(result: AdaptResult): Boolean {
        val pause = result.pause
        if (!pause.requestMethods.all { it.isValidHookPoint() } ||
            !allOptionalHooksValid(pause.legacyCallback, pause.panelShow, pause.countdown)
        ) return false
        pause.apiEntry?.let {
            if (!it.isValidHookPoint() || it.viewField != null || !PauseRequestCoverage.allowedApiOwnerName(it.className)) return false
        }
        if (result.playerPortrait?.visibilityMethods?.isNonEmptyValidHooks() == false) return false
        if (result.pgcAutoActivityPopup?.isValid() == false) return false
        result.playerInteractiveOverlays?.let { value ->
            val familiesValid = value.families.all { f ->
                f.replyClassName.isNotBlank() &&
                    allOptionalHooksValid(f.guideGetter, f.guideDefault, f.dmGetter, f.dmDefault) &&
                    allHookListsValid(f.guideClears, f.dmClears) &&
                    f.guideClears.none { it.methodName == PLAYER_INTERACTIVE_PRESERVED_VIDEO_POINT_CLEAR } &&
                    (f.dmGetter != null || f.dmClears.isEmpty())
            }
            if (!familiesValid || !allHookListsValid(value.mossExecutes, value.mossAsync) ||
                !allOptionalHooksValid(value.commandGetter, value.commandClear, value.commandDefault, value.commandActivityMetaClear) ||
                (value.families.isEmpty() && value.commandClear == null)
            ) return false
        }
        if (result.playerStatusBar?.onCreateMethods?.isNonEmptyValidHooks() == false) return false
        result.playerQuality?.let { value ->
            if ((value.defaultQualityMethod == null && value.story == null && value.normalAutoSwitch == null) ||
                value.defaultQualityMethod?.isValidHookPoint() == false ||
                !value.capabilitySignals.all { it in PLAYER_QUALITY_CAPABILITY_SIGNALS } ||
                value.story?.isStructurallyValid() == false
            ) return false
            value.normalAutoSwitch?.let {
                if (!it.isValidHookPoint() || it.viewField != null || it.paramClassNames != emptyList<String>() ||
                    !NormalQualityLocator.allowedAutoSwitchOwner(it.className)
                ) return false
            }
        }
        if (result.teenagersMode?.onCreateMethods?.isNonEmptyValidHooks() == false) return false
        return true
    }

    private fun isFeedPointsValid(p: HomeRecommendFeedPoints): Boolean =
        p.responseItemGetters.isNonEmptyValidHooks() &&
            p.holderTypeGetter.isValidHookPoint() &&
            allOptionalHooksValid(
                p.bizTypeGetter, p.adInfoGetter, p.cardGotoGetter, p.goToGetter, p.uriGetter, p.paramGetter,
                p.titleGetter, p.subtitleGetter, p.descGetter, p.playerArgsGetter, p.cardTypeGetter,
                p.playerArgsDurationGetter, p.argsGetter, p.argsTidGetter, p.argsTnameGetter,
                p.dislikeReasonSetter, p.dislikeRecordSetter, p.dislikeAnchorGetter, p.dislikeTypeGetter,
                p.argsRidGetter, p.feedbackItemExtendGetter, p.feedbackItemIdGetter, p.feedbackDialogFragmentCreate,
                p.feedbackGroupItemsGetter, p.feedbackGroupStyleGetter, p.feedbackGroupTitleGetter, p.feedbackGroupCopy,
                p.feedbackItemConstructor, p.feedbackItemTitleGetter, p.feedbackItemTypeGetter,
                p.feedbackItemOnClickGetter, p.argsUpIdGetter, p.argsUpNameGetter, p.intentHandlerOnCreate
            ) &&
            (p.argsGetter != null || (p.argsUpIdGetter == null && p.argsUpNameGetter == null && p.argsRidGetter == null && p.argsTidGetter == null)) &&
            (p.dislikeAnchorGetter != null || (p.dislikeReasonSetter == null && p.dislikeRecordSetter == null)) &&
            if (p.playerArgsGetter == null) {
                p.playerArgsDurationField.isNullOrBlank() && p.playerArgsDurationGetter == null
            } else {
                !p.playerArgsDurationField.isNullOrBlank() || p.playerArgsDurationGetter != null
            }

    private fun isRelatePointsValid(p: VideoRelatePoints): Boolean =
        p.responseItemGetters.isNonEmptyValidHooks() &&
            (p.cardCaseGetters.isNotEmpty() || p.gotoGetters.isNotEmpty() || p.cardTypeGetters.isNotEmpty() ||
                p.relateCardTypeGetters.isNotEmpty() || p.fromSourceTypeGetters.isNotEmpty() ||
                p.fromSourceTypeChains.isNotEmpty() || p.relateCardTypeValueGetters.isNotEmpty() ||
                p.directDurationGetters.isNotEmpty() || p.durationChains.isNotEmpty() ||
                p.reasonChains.isNotEmpty() || p.commercialEvidenceChains.isNotEmpty()) &&
            allHookListsValid(
                p.cardCaseGetters, p.gotoGetters, p.cardTypeGetters, p.relateCardTypeGetters,
                p.fromSourceTypeGetters, p.relateCardTypeValueGetters, p.directDurationGetters
            ) &&
            p.fromSourceTypeChains.all { it.itemGetter.isValidHookPoint() && it.sourceTypeGetter.isValidHookPoint() } &&
            p.durationChains.all { it.itemGetter.isValidHookPoint() && it.durationGetter.isValidHookPoint() } &&
            p.commercialEvidenceChains.all { it.steps.size in 1..2 && it.steps.all { s -> s.isValidHookPoint() } } &&
            (p.reasonChains + p.authorNameChains + p.authorMidChains + p.tagNameChains + p.publishTextChains)
                .all { it.steps.size in 1..3 && it.steps.all { s -> s.isValidHookPoint() } } &&
            p.detailRelateService?.let { s ->
                s.componentFactory.isValidHookPoint() && s.typeField?.isNotBlank() != false &&
                    allOptionalHooksValid(s.typeGetter, s.titleGetter)
            } != false

    private fun isFeedAndMinePointsValid(result: AdaptResult): Boolean {
        result.banner?.let {
            if (it.bannerClassName.isBlank() || !it.lifecycleMethods.all { m -> m.isValidHookPoint() }) return false
        }
        result.homeTopBar?.let { v ->
            if (v.gameMenu?.let { p -> p.isValidHookPoint() && !p.viewField.isNullOrBlank() } == false ||
                v.composeGameMenu?.isValidHookPoint() == false ||
                v.baseOnViewCreated?.let { p -> p.isValidHookPoint() && !p.viewField.isNullOrBlank() } == false ||
                !v.defaultWordMethods.all { it.isValidHookPoint() } ||
                v.kotlinDefaultWords?.let { it.isValidHookPoint() && it.paramClassNames?.size in 4..5 } == false
            ) return false
        }
        result.mineEntry?.let { m ->
            if (m.groupListField.isBlank() || !m.buildMethods.all { it.isValidHookPoint() } || !m.clickMethod.isValidHookPoint()) return false
        }
        result.mineVip?.let { v ->
            if (!v.onResume.isValidHookPoint() || v.onResume.viewField.isNullOrBlank() ||
                v.bindingField.isBlank() || !v.rootGetter.isValidHookPoint()
            ) return false
        }
        result.dynamicTabs?.let { v ->
            if (!allOptionalHooksValid(v.listGetter, v.addTab, v.tabCustomViewGetter) ||
                v.mediatorTabClassName.isBlank() || v.itemClassName.isBlank() ||
                v.itemTitleField.isBlank() || v.itemNameField.isBlank()
            ) return false
        }
        if (result.fullNumbers?.formatterMethods?.isNonEmptyValidHooks() == false) return false
        if (result.homeRecommendFeed?.let(::isFeedPointsValid) == false) return false
        if (result.videoRelate?.let(::isRelatePointsValid) == false) return false
        result.homeTabs?.let { v ->
            if (!v.buildMethod.isValidHookPoint() || v.resourceClassName.isBlank() ||
                v.idField.isBlank() || v.titleField.isBlank() || v.uriField.isBlank()
            ) return false
        }
        result.homeComponents?.let { v ->
            if (!v.onViewCreated.isValidHookPoint() || !v.parentFragmentGetter.isValidHookPoint()) return false
        }
        result.mineComponents?.let { v ->
            val getterValid = v.itemListGetters.isNonEmptyValidHooks() && v.itemTitleGetters.isNonEmptyValidHooks()
            val legacyValid = v.legacyBuildMethods.isNonEmptyValidHooks() &&
                !v.legacyGroupListField.isNullOrBlank() && !v.legacyGroupClassName.isNullOrBlank() &&
                !v.legacyItemListField.isNullOrBlank() && !v.legacyItemClassName.isNullOrBlank() &&
                !v.legacyItemTitleField.isNullOrBlank()
            if (!getterValid && !legacyValid) return false
        }
        result.storyFeed?.let { v ->
            val targetGetters = arrayOf(
                v.adGetter, v.liveGetter, v.gameGetter, v.bangumiGetter, v.courseGetter,
                v.musicGetter, v.cartInfoGetter, v.dramaPromptGetter, v.seasonInfoGetter
            )
            if ((v.responseItemGetters.isEmpty() && v.pagerListMethods.isEmpty()) ||
                !allHookListsValid(v.responseItemGetters, v.pagerListMethods) ||
                targetGetters.all { it == null } ||
                !allOptionalHooksValid(*targetGetters, v.seasonTypeGetter) ||
                (v.seasonInfoGetter == null) != (v.seasonTypeGetter == null)
            ) return false
        }
        result.bottomBar?.let { v ->
            if (!v.tabsGetter.isValidHookPoint() || !v.bindTabMethod.isValidHookPoint() ||
                v.itemClassName.isBlank() || v.itemStringFields.isEmpty() || !v.itemStringFields.all { it.isNotBlank() }
            ) return false
        }
        return true
    }

    private fun isCommentAndSplashPointsValid(result: AdaptResult): Boolean {
        if (!allOptionalHooksValid(result.commentLow, result.commentHigh, result.blockUpdate)) return false
        result.commentPurify?.let { v ->
            if ((v.urlMapGetters.isEmpty() && v.emptyPageGetters.isEmpty() && v.voteWidgetMethods.isEmpty() &&
                    v.follow == null && v.qoe == null && v.operations.isEmpty() &&
                    v.quickReplyDialogMethods.isEmpty() && v.urlSchemaGetters.isEmpty()) ||
                !allHookListsValid(v.urlMapGetters, v.urlSchemaGetters, v.voteWidgetMethods, v.quickReplyDialogMethods) ||
                !v.emptyPageGetters.all { it.contentGetter.isValidHookPoint() && it.defaultInstanceGetter.isValidHookPoint() }
            ) return false
            v.follow?.let { f ->
                if ((f.widgetStateMethods.isEmpty() && f.headerBindMethods.isEmpty()) ||
                    !allHookListsValid(f.widgetStateMethods, f.headerBindMethods) ||
                    (f.headerBindMethods.isNotEmpty() && f.followButtonClassName.isNullOrBlank())
                ) return false
            }
            if ((listOfNotNull(v.qoe) + v.operations).any {
                    !it.presenceGetter.isValidHookPoint() || !it.contentGetter.isValidHookPoint() || !it.defaultInstanceGetter.isValidHookPoint()
                }
            ) return false
        }
        result.commentFilter?.let { v ->
            if (!v.replyListGetters.isNonEmptyValidHooks() || !v.topReplyGetters.all { it.isValidHookPoint() } ||
                !allOptionalHooksValid(
                    v.contentGetter, v.messageGetter, v.memberGetter, v.levelGetter, v.memberV2Getter,
                    v.memberV2BasicGetter, v.memberV2LevelGetter, v.atNameCountGetter, v.atNameMapGetter,
                    v.memberNameGetter, v.memberMidGetter, v.memberV2NameGetter, v.memberV2MidGetter,
                    v.replyDefaultInstanceGetter
                )
            ) return false
        }
        result.commentTopology?.let { v ->
            if (v.mapperMethods.isEmpty() || v.mapperMethods.size > CommentTopologyPoints.MAX_MAPPER_METHODS ||
                !v.mapperMethods.all { it.isValidHookPoint() } || v.replyMossClassName.isBlank() ||
                !v.hasRequiredMethods() || !v.methods.values.all { it.isValidHookPoint() }
            ) return false
        }
        result.commentSection?.let { v ->
            val ctorsValid = v.listConstructors.isNotEmpty() && v.listConstructors.all { p ->
                p.className.isNotBlank() && p.paramClassNames.isNotEmpty() &&
                    p.paramClassNames.all { it.isNotBlank() } && p.listParameterIndex in p.paramClassNames.indices
            }
            if (!ctorsValid || !v.locatableTagGetter.isValidHookPoint()) return false
        }
        result.splashAds?.let { v ->
            if (!v.listGetters.isNonEmptyValidHooks() ||
                !v.itemSignalGetters.all { it.role in SPLASH_SIGNAL_METHOD_NAMES && it.getter.isValidHookPoint() }
            ) return false
        }
        return true
    }

    private fun isCoverageAndDiagnosticsValid(result: AdaptResult): Boolean {
        result.coverage?.let { cov ->
            if (!cov.attempted.all { cov.attempt(it) != AdaptAssistGate.Attempt.FOUND || result.hasPoint(it) }) return false
        }
        if (!result.domainRuleVersions.all { (key, version) ->
                key in VersionAdapterContract.DOMAIN_RULE_VERSIONS && version >= 0
            }
        ) return false
        return result.diagnostics.map { it.id }.let { ids ->
            ids.all { it.isNotBlank() } && ids.distinct().size == ids.size
        }
    }
}

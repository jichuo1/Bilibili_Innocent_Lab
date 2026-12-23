// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature

import com.Bilibili_Innocent_Lab.xposedmodule.hook.VersionAdapter
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.KavaMemberLookup
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.ref.classOf
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.ref.isPublic
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.ref.isStatic
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.ref.isSubclassOf
import java.lang.reflect.Field
import java.lang.reflect.Method
import java.time.Instant
import java.time.ZoneId
import java.util.concurrent.atomic.AtomicBoolean

/** 只归因本次实际执行的首个过滤条件；未知类型/选区标签保留父组证据。 */
private enum class RelateRemovalCause(val capability: String?) {
    UGC_ONLY("video_related_ugc_only"),
    COMMERCIAL("video_related_commercial_removed"),
    GAME("video_related_game_removed"), LIVE("video_related_live_removed"),
    COURSE("video_related_course_removed"), SPECIAL("video_related_special_removed"),
    AUTHOR("video_related_author_block"), TAG("video_related_tag_block"),
    DURATION("video_related_duration_filter"), PLAY_COUNT("video_related_play_count_filter"),
    PUBLISH_TIME("video_related_publish_time_filter"),
    CUSTOM_REASON("video_related_reason_filter_enabled"),
    MATCHING("video_related_matching_enhancement_enabled"),
    STRONG("video_related_strong_mode_enabled"), SEMANTIC("video_related_semantic_filter_enabled"),
    UNATTRIBUTED(null);

    companion object {
        fun forType(type: String): RelateRemovalCause = when (type) {
            "CM" -> COMMERCIAL
            "GAME" -> GAME
            "LIVE" -> LIVE
            "COURSE" -> COURSE
            "SPECIAL" -> SPECIAL
            else -> UNATTRIBUTED
        }
    }
}

/** 按相关推荐卡片的公开枚举/路由类型做精确过滤。 */
internal class VideoRelateFilterFeatureInstaller(
    private val hiddenTypes: Set<String>,
    minDurationSeconds: Int,
    maxDurationSeconds: Int,
    private val matchingEnhancementEnabled: Boolean = false,
    private val strongModeEnabled: Boolean = false,
    private val reasonFilterEnabled: Boolean = false,
    rawReasonKeywords: String = "",
    private val points: VersionAdapter.VideoRelatePoints?,
    /** 作者黑名单（UP 名或 mid，整串相等）。 */
    rawBlockedAuthors: String = "",
    /** 标签黑名单（分区标签，整串相等）。 */
    rawBlockedTags: String = "",
    private val sectionPickEnabled: Boolean = false,
    rawPickedTagIds: String = "",
    minPlayCount: Int = 0,
    maxPlayCount: Int = 0,
    /** 发布时间规则，见 [VideoPublishTimeRule]；空串表示关闭。 */
    rawPublishTimeRule: String = "",
    private val clock: () -> Instant = Instant::now,
    private val ruleZone: () -> ZoneId = ZoneId::systemDefault,
    /**
     * 智能过滤推荐视频（JEV，按标题）。列表 getter 可能在主线程：主线程只查缓存并投后台；
     * 后台线程且开了"首屏等待"时在当前线程等结果。
     */
    semanticJudge: SemanticJudge? = null,
    /** debug 构建的观测日志目录；release 为 null。 */
    semanticLogDir: java.io.File? = null,
    isMainThread: () -> Boolean = { android.os.Looper.myLooper() == android.os.Looper.getMainLooper() },
    /** 仅展示 UP 主投稿视频：按白名单保留普通投稿与占位卡，过滤番剧/影视/漫画/游戏/直播/课程/推广等非投稿类型。 */
    private val ugcOnlyEnabled: Boolean = false,
    private val kmpGrpcWireEngine: VersionAdapter.HookPoint? = null
) : FeatureInstaller {

    private val semantic = SemanticTitleFilter(semanticJudge, semanticLogDir, isMainThread, "relate")

    private val durationRange = VideoDurationRange(minDurationSeconds, maxDurationSeconds)
    private val playCountRange = VideoPlayCountRange(minPlayCount, maxPlayCount)
    private val publishTimeRule = VideoPublishTimeRule.parse(rawPublishTimeRule)
    private val customReasonKeywords = if (matchingEnhancementEnabled && reasonFilterEnabled) {
        VideoRelateReasonMatcher.parseCustom(rawReasonKeywords)
    } else {
        emptySet()
    }
    private val blockedAuthors = ExactRuleSetCodec.parse(rawBlockedAuthors)
    private val blockedTags = ExactRuleSetCodec.parse(rawBlockedTags)
    private val pickedTagIds = if (sectionPickEnabled) TidBlocklistCodec.parse(rawPickedTagIds) else emptySet()

    override val id: String = ID
    override val capabilityIds: List<String> get() = buildList {
        if (ugcOnlyEnabled) add(CAPABILITY_UGC_ONLY)
        if (hiddenTypes.any { normalizeType(it) == "CM" }) add("video_related_commercial_removed")
        if (hiddenTypes.any { normalizeType(it) == "GAME" }) add("video_related_game_removed")
        if (hiddenTypes.any { normalizeType(it) == "LIVE" }) add("video_related_live_removed")
        if (hiddenTypes.any { normalizeType(it) == "COURSE" }) add("video_related_course_removed")
        if (hiddenTypes.any { normalizeType(it) == "SPECIAL" }) add("video_related_special_removed")
        // 声明口径必须与覆盖判定的 usable 一致：勾的类型里没有广告/话题、也没开仅投稿/强力模式
        // 或自定义理由时，增强逻辑根本不会生效，声明出来只会得到"声明了却不可用"的假覆盖。
        if (matchingEnhancementEnabled && (ugcOnlyEnabled || hiddenTypes.any {
                HostContentSemanticClassifier.hiddenKind(normalizeType(it)) in REASON_ENHANCEMENT_KINDS
            } || customReasonKeywords.isNotEmpty() || strongModeEnabled)
        ) add("video_related_matching_enhancement_enabled")
        if (matchingEnhancementEnabled && strongModeEnabled) add("video_related_strong_mode_enabled")
        if (customReasonKeywords.isNotEmpty()) add("video_related_reason_filter_enabled")
        if (durationRange.isEnabled) add("video_related_duration_filter")
        if (playCountRange.isEnabled) add("video_related_play_count_filter")
        if (publishTimeRule.isEnabled) add("video_related_publish_time_filter")
        if (blockedAuthors.isNotEmpty()) add("video_related_author_block")
        if (blockedTags.isNotEmpty()) add("video_related_tag_block")
        if (semantic.enabled) add(CAPABILITY_SEMANTIC)
    }

    override fun install(environment: HookEnvironment): FeatureInstallResult {
        val normalizedHidden = hiddenTypes.mapTo(linkedSetOf(), ::normalizeType)
            .filterTo(linkedSetOf()) { it.isNotBlank() }
        val promotionTypeFilteringActive = ugcOnlyEnabled || normalizedHidden.any { hidden ->
            HostContentSemanticClassifier.hiddenKind(hidden) in REASON_ENHANCEMENT_KINDS
        }
        val promotionReasonEnhancementActive = matchingEnhancementEnabled && promotionTypeFilteringActive
        val strongModeActive = matchingEnhancementEnabled && strongModeEnabled
        val commercialEvidenceActive = promotionTypeFilteringActive || strongModeActive
        val reasonFilteringActive = promotionReasonEnhancementActive ||
            customReasonKeywords.isNotEmpty() || strongModeActive
        val typeObservationActive = ugcOnlyEnabled || normalizedHidden.isNotEmpty() || strongModeActive
        if (durationRange.isConfigured && !durationRange.isValid) {
            environment.logError(
                "video_relate_duration_invalid",
                "[BIL] 推荐视频时长范围无效，已保守放行: " +
                    "min=${durationRange.minSeconds},max=${durationRange.maxSeconds}"
            )
        }
        if (playCountRange.isConfigured && !playCountRange.isValid) {
            environment.logError(
                "video_relate_play_count_invalid",
                "[BIL] 推荐视频播放量范围无效，已保守放行: " +
                    "min=${playCountRange.minimum},max=${playCountRange.maximum}"
            )
        }
        if (!publishTimeRule.isValid) {
            environment.logError(
                "video_relate_publish_time_invalid",
                "[BIL] 推荐视频发布时间规则无法解析，已保守放行"
            )
        }
        // 作者/标签名单也算"开着"，否则只设名单不勾类型时整个功能会被判 disabled。
        if (!ugcOnlyEnabled && normalizedHidden.isEmpty() && !durationRange.isEnabled && !playCountRange.isEnabled &&
            !publishTimeRule.isEnabled && !reasonFilteringActive &&
            blockedAuthors.isEmpty() && blockedTags.isEmpty() && !sectionPickEnabled && pickedTagIds.isEmpty() &&
            !semantic.enabled
        ) {
            val reason = when {
                durationRange.isConfigured && !durationRange.isValid -> "invalid-duration-range"
                playCountRange.isConfigured && !playCountRange.isValid -> "invalid-play-count-range"
                !publishTimeRule.isValid -> "invalid-publish-time-rule"
                else -> "disabled"
            }
            environment.reportStatus(CHANNEL_STATUS, reason)
            return FeatureInstallResult.Skipped(reason)
        }
        if (environment.processName != TARGET_PACKAGE) {
            return FeatureInstallResult.Skipped("non-main-process")
        }
        val adapted = points ?: return missing(environment, "missing-adapter-point")
        val typeEvidence = if (typeObservationActive) {
            buildList {
                adapted.cardCaseGetters.forEachIndexed { index, point ->
                    resolve(environment, "case.$index", point)?.let(::add)
                }
                adapted.gotoGetters.forEachIndexed { index, point ->
                    resolve(environment, "goto.$index", point)?.let(::add)
                }
                adapted.cardTypeGetters.forEachIndexed { index, point ->
                    resolve(environment, "type.$index", point)?.let(::add)
                }
            }
                .distinctBy(Method::toGenericString)
        } else {
            emptyList()
        }
        val relateTypeEvidence = if (typeObservationActive) {
            adapted.relateCardTypeGetters.mapIndexedNotNull { index, point ->
                resolve(environment, "relate_type.$index", point)
            }.distinctBy(Method::toGenericString)
        } else {
            emptyList()
        }
        val sourceTypeEvidence = if (typeObservationActive) {
            adapted.fromSourceTypeGetters.mapIndexedNotNull { index, point ->
                resolve(environment, "source_type.$index", point)
            }.distinctBy(Method::toGenericString)
        } else {
            emptyList()
        }
        val sourceTypeChainEvidence = if (typeObservationActive) {
            adapted.fromSourceTypeChains.mapIndexedNotNull { index, chain ->
                val itemGetter = resolve(
                    environment,
                    "source_type_chain.item.$index",
                    chain.itemGetter
                ) ?: return@mapIndexedNotNull null
                val sourceTypeGetter = resolve(
                    environment,
                    "source_type_chain.value.$index",
                    chain.sourceTypeGetter
                ) ?: return@mapIndexedNotNull null
                itemGetter to sourceTypeGetter
            }.distinctBy { (itemGetter, sourceTypeGetter) ->
                itemGetter.toGenericString() + "->" + sourceTypeGetter.toGenericString()
            }
        } else {
            emptyList()
        }
        val relateTypeValueEvidence = if (typeObservationActive) {
            adapted.relateCardTypeValueGetters.mapIndexedNotNull { index, point ->
                resolve(environment, "relate_type_value.$index", point)
            }.distinctBy(Method::toGenericString)
        } else {
            emptyList()
        }
        val hasTypeEvidence = typeEvidence.isNotEmpty() || relateTypeEvidence.isNotEmpty() ||
            sourceTypeEvidence.isNotEmpty() || sourceTypeChainEvidence.isNotEmpty() ||
            relateTypeValueEvidence.isNotEmpty()
        val ugcItemClasses = if (ugcOnlyEnabled) {
            buildSet {
                typeEvidence.forEach { add(it.declaringClass) }
                relateTypeEvidence.forEach { add(it.declaringClass) }
                sourceTypeEvidence.forEach { add(it.declaringClass) }
                sourceTypeChainEvidence.forEach { add(it.first.declaringClass) }
                relateTypeValueEvidence.forEach { add(it.declaringClass) }
            }
        } else {
            emptySet()
        }
        val seasonTypeGetters = if (ugcOnlyEnabled) resolveSeasonTypeGetters(ugcItemClasses) else emptyList()
        val uriPaths = if (ugcOnlyEnabled) resolveUriPaths(ugcItemClasses, sourceTypeChainEvidence) else emptyList()
        val durationPaths = resolveDurationPaths(environment, adapted)
        val playCountPaths = resolvePlayCountPaths(environment, adapted)
        val reasonPaths = resolveReasonPaths(environment, adapted, reasonFilteringActive)
        // 作者名与 mid 合成同一组链：两者都按字符串比，用户填名或填 mid 都能命中。
        val authorPaths = resolveChainPaths(
            environment,
            adapted.authorNameChains + adapted.authorMidChains,
            "author",
            blockedAuthors.isNotEmpty()
        )
        val tagPaths = resolveChainPaths(
            environment, adapted.tagNameChains, "tag", blockedTags.isNotEmpty()
        )
        val publishTextPaths = resolveChainPaths(
            environment, adapted.publishTextChains, "publish_text", publishTimeRule.isEnabled
        )
        val commercialEvidencePaths = resolveCommercialEvidencePaths(
            environment,
            adapted,
            commercialEvidenceActive
        )
        val partialReasons = mutableListOf<String>()
        val missingCommercialPayload = promotionTypeFilteringActive &&
            commercialEvidencePaths.count { path ->
                path.methods.size == 1 && path.methods.single().name in setOf("hasCm", "hasCmStock")
            } < adapted.commercialEvidenceChains.count(::isCommercialPayloadChain)
        if (missingCommercialPayload) {
            partialReasons += "missing-commercial-payload-accessor"
            environment.logError(
                "video_relate_commercial_missing",
                "[BIL] 相关推荐广告载体读取适配不完整，类型与其他过滤继续"
            )
        }
        if (typeObservationActive && !hasTypeEvidence) {
            if (!strongModeActive && durationPaths.isEmpty() && reasonPaths.isEmpty() &&
                commercialEvidencePaths.isEmpty()) {
                return missing(environment, "missing-type-getter")
            }
            partialReasons += "missing-type-getter"
            environment.logError(
                "video_relate_type_missing",
                "[BIL] 详情页推荐类型读取适配不完整，按当前模式继续处理"
            )
        }
        if (durationRange.isEnabled && durationPaths.isEmpty()) {
            if (!strongModeActive && !hasTypeEvidence && reasonPaths.isEmpty() &&
                playCountPaths.isEmpty() && publishTextPaths.isEmpty() &&
                blockedAuthors.isEmpty() && blockedTags.isEmpty()
            ) {
                return missing(environment, "missing-duration-accessor")
            }
            partialReasons += "missing-duration-accessor"
            environment.logError(
                "video_relate_duration_missing",
                "[BIL] 详情页推荐时长读取适配不完整，现有类型过滤继续生效"
            )
        }
        if (playCountRange.isEnabled && playCountPaths.isEmpty()) {
            if (!strongModeActive && !hasTypeEvidence && durationPaths.isEmpty() &&
                reasonPaths.isEmpty() && publishTextPaths.isEmpty() &&
                blockedAuthors.isEmpty() && blockedTags.isEmpty()
            ) {
                return missing(environment, "missing-play-count-accessor")
            }
            partialReasons += "missing-play-count-accessor"
            environment.logError(
                "video_relate_play_count_missing",
                "[BIL] 详情页推荐播放量读取适配不完整，现有过滤继续生效"
            )
        }
        if (reasonFilteringActive && reasonPaths.isEmpty()) {
            if (!strongModeActive && !hasTypeEvidence && durationPaths.isEmpty()) {
                return missing(environment, "missing-reason-accessor")
            }
            partialReasons += "missing-reason-accessor"
            environment.logError(
                "video_relate_reason_missing",
                "[BIL] 详情页结构化推荐理由读取适配不完整，按当前模式继续处理"
            )
        }

        // 名单非空却读不到对应字段：必须报 partial，否则每张卡都拿空值、
        // 静默变成"从不命中"，用户只会看到"设了名单但没生效"而状态一路 success。
        if (blockedAuthors.isNotEmpty() && authorPaths.isEmpty()) {
            partialReasons += "missing-author-accessor"
            environment.logError(
                "video_relate_author_missing",
                "[BIL] 详情页作者读取适配不完整，作者档不生效，其余判据继续"
            )
        }
        // 发布时间同理：读不到文案链时该档从不命中，必须如实报 partial。
        if (publishTimeRule.isEnabled && publishTextPaths.isEmpty()) {
            partialReasons += "missing-publish-time-accessor"
            environment.logError(
                "video_relate_publish_time_missing",
                "[BIL] 详情页发布时间文案读取适配不完整，发布时间档不生效，其余判据继续"
            )
        }
        if (blockedTags.isNotEmpty() && tagPaths.isEmpty()) {
            partialReasons += "missing-tag-accessor"
            environment.logError(
                "video_relate_tag_missing",
                "[BIL] 详情页标签读取适配不完整，标签档不生效，其余判据继续"
            )
        }

        val responseListFields = adapted.responseItemGetters.map { point ->
            resolveResponseListField(environment, point)
        }
        if (responseListFields.any { it == null }) {
            partialReasons += "missing-response-writeback"
            environment.logError(
                "video_relate_response_writeback_missing",
                "[BIL] 部分详情页推荐响应缺少唯一列表字段，返回值过滤仍继续生效"
            )
        }
        val detailServiceAccess = adapted.detailRelateService?.let { point ->
            resolveDetailRelateServiceAccess(environment, point)
        }
        if (detailServiceAccess == null) {
            partialReasons += "missing-service-layer"
            environment.logError(
                "video_relate_service_missing",
                "[BIL] 详情页推荐组件第二层未唯一定位，第一层过滤仍继续生效"
            )
        }


        val publishTimeActive = publishTimeRule.isEnabled && publishTextPaths.isNotEmpty()
        val publishTimeProbe = PublishTimeParseProbe()
        fun removedByPublishTime(item: Any, context: PublishTimeContext): Boolean {
            val estimate = VideoPublishTextParser.parseAll(readTexts(item, publishTextPaths), context.now)
            publishTimeProbe.record(estimate != null)?.let { sample ->
                if (sample.parsed == 0) {
                    environment.logError(
                        "video_relate_publish_time_unparsed",
                        "[BIL] 详情页前 ${sample.seen} 张推荐卡片的描述里都没有可识别的发布时间，" +
                            "发布时间过滤在此宿主上可能不会命中"
                    )
                } else {
                    environment.logInfo(
                        "video_relate_publish_time_sample",
                        "[BIL] 详情页发布时间抽样：${sample.parsed}/${sample.seen} 张卡片读出了发布时间"
                    )
                }
            }
            return publishTimeRule.shouldRemove(estimate, context.now, context.zone)
        }
        fun publishContext(): PublishTimeContext? =
            if (publishTimeActive) PublishTimeContext(clock(), ruleZone()) else null

        val commercialCause = when {
            ugcOnlyEnabled -> RelateRemovalCause.UGC_ONLY
            "CM" in normalizedHidden -> RelateRemovalCause.COMMERCIAL
            "SPECIAL" in normalizedHidden -> RelateRemovalCause.SPECIAL
            strongModeActive -> RelateRemovalCause.STRONG
            else -> RelateRemovalCause.UNATTRIBUTED
        }
        val runtimeCapabilities = capabilityIds.toSet()
        fun reportCause(cause: RelateRemovalCause, stage: FeatureRuntimeStage, delta: Int = 1) {
            cause.capability?.takeIf(runtimeCapabilities::contains)?.let {
                environment.reportRuntimeEvidence(it, stage, delta)
            }
        }
        val responseRemovalCause: (Any, PublishTimeContext?) -> RelateRemovalCause? = filter@{ item, publishContext ->
            val evidence = if (typeObservationActive) {
                extractEvidence(
                    item,
                    typeEvidence,
                    relateTypeEvidence,
                    sourceTypeEvidence,
                    sourceTypeChainEvidence,
                    relateTypeValueEvidence
                )
            } else {
                null
            }
            if (ugcOnlyEnabled && evidence != null) {
                if (isPlaceholderEvidence(evidence)) return@filter null
                val commercialPayload = commercialEvidenceActive &&
                    VideoRelateBooleanEvidenceReader.hasPositiveEvidence(item, commercialEvidencePaths)
                val seasonTypes = readLongs(item, seasonTypeGetters)
                val uris = readTexts(item, uriPaths)
                if (shouldRemoveForUgcOnly(evidence, commercialPayload, seasonTypes, uris)) {
                    return@filter RelateRemovalCause.UGC_ONLY
                }
            }
            val typeMatched = if (!ugcOnlyEnabled && normalizedHidden.isNotEmpty() && evidence != null) {
                matchingNormalizedHiddenType(
                    evidence.types,
                    evidence.relateCardTypes,
                    evidence.fromSourceTypes,
                    evidence.relateCardTypeValues,
                    normalizedHidden
                )
            } else {
                null
            }
            if (typeMatched != null) return@filter RelateRemovalCause.forType(typeMatched)
            // 作者与标签是独立维度：整串相等，读不到一律放行。
            // 放在类型之后、时长之前，判据互不依赖，谁缺失都不影响其余档。
            if (blockedAuthors.isNotEmpty() && ExactRuleSetCodec.matches(
                    blockedAuthors, *readTexts(item, authorPaths).toTypedArray()
                )) return@filter RelateRemovalCause.AUTHOR
            if (blockedTags.isNotEmpty() && ExactRuleSetCodec.matches(
                    blockedTags, *readTexts(item, tagPaths).toTypedArray()
                )) return@filter RelateRemovalCause.TAG
            if (durationRange.shouldRemove(
                    VideoDurationReader.fromMethods(item, durationPaths)
                )) return@filter RelateRemovalCause.DURATION
            if (playCountRange.shouldRemove(
                    VideoPlayCountReader.fromMethods(item, playCountPaths)
                )) return@filter RelateRemovalCause.PLAY_COUNT
            if (publishContext != null && removedByPublishTime(item, publishContext)) return@filter RelateRemovalCause.PUBLISH_TIME
            if (!ugcOnlyEnabled && commercialEvidenceActive && VideoRelateBooleanEvidenceReader
                    .hasPositiveEvidence(item, commercialEvidencePaths)
            ) return@filter commercialCause
            if (strongModeActive && (
                    evidence == null || !hasRecognizedTypeEvidence(evidence)
                )
            ) return@filter RelateRemovalCause.STRONG
            if (!reasonFilteringActive) return@filter null
            val observation = VideoRelateReasonReader.observe(item, reasonPaths)
            val reasons = observation.reasons
            if (VideoRelateReasonMatcher.matchesCustom(
                reasons,
                customReasonKeywords
            )) return@filter RelateRemovalCause.CUSTOM_REASON
            if (promotionReasonEnhancementActive &&
                VideoRelateReasonMatcher.matchesHighConfidencePromotion(reasons)
            ) return@filter RelateRemovalCause.MATCHING
            if (strongModeActive && (
                    !observation.hasUsableReason ||
                        VideoRelateReasonMatcher.matchesStrongModePromotion(reasons) ||
                        VideoRelateReasonMatcher.matchesLikeCount(reasons)
                    )
            ) RelateRemovalCause.STRONG else null
        }
        val writeBackFailureLogged = AtomicBoolean(false)
        fun filterRelateList(source: List<*>): Pair<List<Any?>, Map<RelateRemovalCause, Int>>? {
            val semanticVerdicts = semantic.verdicts(source) { item -> SemanticTitleReader.read(item) }
            val publishContext = publishContext()
            val causes = linkedMapOf<RelateRemovalCause, Int>()
            val filtered = CopyOnFilter.list(source) { item ->
                val cause = if (semanticVerdicts?.get(item) == SemanticVerdict.BLOCK) {
                    RelateRemovalCause.SEMANTIC
                } else responseRemovalCause(item, publishContext)
                if (cause != null) causes[cause] = (causes[cause] ?: 0) + 1
                cause != null
            }
            return if (filtered !== source) filtered to causes else null
        }

        var installed = 0
        adapted.responseItemGetters.forEachIndexed { index, point ->
            val responseListField = responseListFields[index]
            runCatching {
                environment.registrar.adapted("video.relate.response.$index", point) {
                    after {
                        if (hasThrowable || KotlinMossChannel.isRaw()) return@after
                        val source = result as? List<*> ?: return@after
                        environment.reportRuntimeEvidence(ID, FeatureRuntimeStage.OBSERVED)
                        val outcome = filterRelateList(source) ?: return@after
                        val (filtered, causes) = outcome
                        result = filtered
                        causes.forEach { (cause, count) -> reportCause(cause, FeatureRuntimeStage.OBSERVED, count) }
                        val writebackFailed = responseListField != null && !writeBackVideoRelateItems(
                                target = thisObject,
                                field = responseListField,
                                items = filtered
                            )
                        if (writebackFailed) {
                            causes.forEach { (cause, count) -> reportCause(cause, FeatureRuntimeStage.ERROR, count) }
                            if (writeBackFailureLogged.compareAndSet(false, true)) environment.logError(
                                "video_relate_response_writeback_failed",
                                "[BIL] 详情页推荐响应列表写回失败，已保留返回值过滤结果"
                            )
                        }
                        causes.forEach { (cause, count) -> reportCause(cause, FeatureRuntimeStage.APPLIED, count) }
                        environment.reportRuntimeEvidence(
                            ID,
                            FeatureRuntimeStage.APPLIED,
                            source.size - filtered.size
                        )
                        environment.logInfo(
                            "video_relate_removed",
                            "[BIL] 视频相关推荐过滤已移除 " +
                                "${source.size - filtered.size} 项"
                        )
                    }
                }
                installed += 1
            }.onFailure { throwable ->
                environment.logError(
                    "video_relate_$index",
                    "[BIL] 视频相关推荐类型过滤 Hook 注册失败(" +
                        "${point.className}#${point.methodName}): $throwable"
                )
            }
        }

        detailServiceAccess?.let { access ->
            val pickedTags = if (sectionPickEnabled || pickedTagIds.isNotEmpty()) {
                access.componentFactory.parameterTypes.firstOrNull()?.let(RelatedFeedbackTags::resolve)
            } else null
            if ((sectionPickEnabled || pickedTagIds.isNotEmpty()) && pickedTags == null) {
                partialReasons += "missing-picked-tag-accessor"
            }
            runCatching {
                environment.registrar.exact(
                    "video.relate.service",
                    access.componentFactory.declaringClass,
                    access.componentFactory.name,
                    *access.componentFactory.parameterTypes
                ) {
                    before {
                        val item = args.firstOrNull() ?: return@before
                        environment.reportRuntimeEvidence(ID, FeatureRuntimeStage.OBSERVED)
                        val tagBlocked = runCatching {
                            pickedTags?.matches(item, pickedTagIds,
                                if (sectionPickEnabled) SectionPickSession.current else emptySet()) == true
                        }.getOrElse {
                            environment.logError("video_relate_picked_tag_read", "[BIL] 所选标签读取失败，保留其他推荐过滤: ${it.javaClass.simpleName}")
                            false
                        }
                        val semanticBlocked = semantic.enabled && semantic.verdictOf(item) { card ->
                            access.titleGetter?.takeIf { it.declaringClass.isInstance(card) }
                                ?.let { runCatching { it.invoke(card) as? String }.getOrNull() }
                                ?: SemanticTitleReader.read(card)
                        } == SemanticVerdict.BLOCK
                        // 第二层同样要看发布时间，否则只经组件工厂构建的卡片会绕过这一档。
                        val publishBlocked = publishContext()?.let { context ->
                            removedByPublishTime(item, context)
                        } == true
                        val cause = when {
                            tagBlocked -> RelateRemovalCause.UNATTRIBUTED
                            semanticBlocked -> RelateRemovalCause.SEMANTIC
                            publishBlocked -> RelateRemovalCause.PUBLISH_TIME
                            else -> detailServiceRemovalCause(
                                item = item,
                                access = access,
                                normalizedHidden = normalizedHidden,
                                typeMethods = typeEvidence,
                                relateTypeMethods = relateTypeEvidence,
                                sourceTypeMethods = sourceTypeEvidence,
                                sourceTypePaths = sourceTypeChainEvidence,
                                relateTypeValueMethods = relateTypeValueEvidence,
                                reasonPaths = reasonPaths,
                                commercialEvidencePaths = commercialEvidencePaths,
                                commercialEvidenceActive = commercialEvidenceActive,
                                commercialCause = commercialCause,
                                promotionReasonEnhancementActive = promotionReasonEnhancementActive,
                                strongModeActive = strongModeActive
                            )
                        } ?: return@before
                        result = null
                        reportCause(cause, FeatureRuntimeStage.OBSERVED)
                        reportCause(cause, FeatureRuntimeStage.APPLIED)
                        environment.reportRuntimeEvidence(ID, FeatureRuntimeStage.APPLIED)
                        environment.logInfo(
                            "video_relate_service_blocked",
                            "[BIL] 详情页推荐组件第二层已阻止一个匹配条目"
                        )
                    }
                }
                installed += 1
            }.onFailure { throwable ->
                partialReasons += "service-registration-failed"
                environment.logError(
                    "video_relate_service_registration",
                    "[BIL] 详情页推荐组件第二层注册失败，第一层仍继续生效: $throwable"
                )
            }
        }
        val kmpMounted = installKmpChannels(environment, ::filterRelateList, ::reportCause)
        if (installed == 0 && kmpMounted > 0) installed = kmpMounted
        if (installed == 0) return missing(environment, "registration-failed")
        val sharedExpected = adapted.responseItemGetters.size.coerceAtLeast(1) + 1 +
            if (responseListFields.any { it == null }) 1 else 0
        for (capability in capabilityIds) {
            val usable = when (capability) {
                "video_related_duration_filter" -> durationPaths.isNotEmpty()
                "video_related_play_count_filter" -> playCountPaths.isNotEmpty()
                "video_related_publish_time_filter" -> publishTextPaths.isNotEmpty()
                "video_related_reason_filter_enabled" -> reasonPaths.isNotEmpty()
                "video_related_matching_enhancement_enabled" ->
                    (promotionReasonEnhancementActive && reasonPaths.isNotEmpty()) ||
                        (customReasonKeywords.isNotEmpty() && reasonPaths.isNotEmpty()) || strongModeActive
                "video_related_strong_mode_enabled" -> strongModeActive
                "video_related_author_block" -> authorPaths.isNotEmpty()
                "video_related_tag_block" -> tagPaths.isNotEmpty()
                CAPABILITY_SEMANTIC -> true // 标题按运行期结构定位；读不到的卡片按规则放行
                "video_related_commercial_removed", "video_related_special_removed" ->
                    hasTypeEvidence || commercialEvidencePaths.isNotEmpty()
                else -> hasTypeEvidence
            }
            // Strong mode's fallbacks are intentional, but missing readable inputs are still partial coverage.
            val incompleteStrongInputs = capability == "video_related_strong_mode_enabled" &&
                (!hasTypeEvidence || reasonPaths.isEmpty())
            val incompleteCommercialPayload = missingCommercialPayload && capability in setOf(
                CAPABILITY_UGC_ONLY, "video_related_commercial_removed", "video_related_special_removed"
            )
            environment.reportCapabilityCoverage(capability, usable, installed,
                sharedExpected + if (incompleteStrongInputs || incompleteCommercialPayload) 1 else 0)
        }
        environment.reportRuntimeEvidence(ID, FeatureRuntimeStage.ADAPTED)
        environment.reportStatus(
            CHANNEL_STATUS,
            partialReasons.takeIf { it.isNotEmpty() }
                ?.joinToString(prefix = "partial:", separator = "+")
                ?: "success"
        )
        environment.logInfo(
            "video_relate_ok",
            "[BIL] 视频相关推荐过滤已安装，ugcOnly=$ugcOnlyEnabled,types=$normalizedHidden," +
                "duration=${durationRange.isEnabled}," +
                "playCount=${playCountRange.isEnabled}," +
                "publishTime=${publishTimeRule.isEnabled}/${publishTextPaths.size}," +
                "reasonEnhancement=$promotionReasonEnhancementActive," +
                "strongMode=$strongModeActive," +
                "responseWriteback=${responseListFields.count { it != null }}," +
                "service=${detailServiceAccess != null}," +
                "commercialEvidence=${commercialEvidencePaths.size}," +
                "customReasonKeywords=${customReasonKeywords.size}"
        )
        return FeatureInstallResult.Installed(installed, complete = partialReasons.isEmpty())
    }

    /**
     * theseus2 / KMP 详情页（9.17+）经 `KViewMoss#view` 与 `KViewMoss#relatesFeed` 读取相关推荐，
     * 返回 Kotlin 数据类而不经过 Java protobuf getter。这里经 [MossRpcChannel.mountKmpWireOrKotlin]
     * 在线格式或 KotlinMoss 桥接边界复用同一套过滤判据做副本改写。
     */
    private fun installKmpChannels(
        environment: HookEnvironment,
        filterRelateList: (List<*>) -> Pair<List<Any?>, Map<RelateRemovalCause, Int>>?,
        reportCause: (RelateRemovalCause, FeatureRuntimeStage, Int) -> Unit
    ): Int {
        val loader = environment.classLoader ?: return 0
        val wireSurface = MossRpcChannel.resolveWireSurface(loader, kmpGrpcWireEngine)
        val relatesFeedCleaner = RelatesFeedKmpCleaner.resolve(loader)
        val viewReplyCleaner = ViewReplyRelatesKmpCleaner.resolve(loader)
        if (relatesFeedCleaner == null && viewReplyCleaner == null) return 0

        fun applyFilter(cards: List<*>, causesOut: MutableMap<RelateRemovalCause, Int>): List<Any>? {
            if (cards.any { it == null }) return null
            val outcome = filterRelateList(cards) ?: return null
            val (filtered, causes) = outcome
            causes.forEach { (cause, count) -> causesOut[cause] = (causesOut[cause] ?: 0) + count }
            return filtered.filterNotNull()
        }

        var mounted = 0
        if (relatesFeedCleaner != null) {
            val result = MossRpcChannel.mountKmpWireOrKotlin(
                environment = environment,
                loader = loader,
                javaMossClassName = UNITED_MOSS_CLASS,
                rpc = RELATES_FEED_RPC,
                javaReplyClass = relatesFeedCleaner.replyClass,
                what = "视频相关推荐过滤",
                logKey = KMOSS_LOG_KEY,
                kotlinHookId = HOOK_KMOSS_RELATES_FEED,
                wireSurface = wireSurface,
                shareUnchangedReply = true
            ) { original ->
                runCatching {
                    environment.reportRuntimeEvidence(ID, FeatureRuntimeStage.OBSERVED)
                    val causes = linkedMapOf<RelateRemovalCause, Int>()
                    val cleaned = KotlinMossChannel.raw {
                        relatesFeedCleaner.clean(original) { cards -> applyFilter(cards, causes) }
                    } ?: return@runCatching original
                    causes.forEach { (cause, count) ->
                        reportCause(cause, FeatureRuntimeStage.OBSERVED, count)
                        reportCause(cause, FeatureRuntimeStage.APPLIED, count)
                    }
                    environment.reportRuntimeEvidence(ID, FeatureRuntimeStage.APPLIED, cleaned.second)
                    environment.logInfo(
                        "video_relate_kmoss_removed",
                        "[BIL] 视频相关推荐 KMP 续页过滤已移除 ${cleaned.second} 项"
                    )
                    cleaned.first
                }.getOrElse { original }
            }
            if (result.installedAny) mounted += 1
        }
        if (viewReplyCleaner != null) {
            val result = MossRpcChannel.mountKmpWireOrKotlin(
                environment = environment,
                loader = loader,
                javaMossClassName = UNITED_MOSS_CLASS,
                rpc = VIEW_RPC,
                javaReplyClass = viewReplyCleaner.replyClass,
                what = "视频相关推荐过滤",
                logKey = KMOSS_LOG_KEY,
                kotlinHookId = HOOK_KMOSS_VIEW,
                wireSurface = wireSurface,
                shareUnchangedReply = true
            ) { original ->
                runCatching {
                    environment.reportRuntimeEvidence(ID, FeatureRuntimeStage.OBSERVED)
                    val causes = linkedMapOf<RelateRemovalCause, Int>()
                    val cleaned = KotlinMossChannel.raw {
                        viewReplyCleaner.clean(original) { cards -> applyFilter(cards, causes) }
                    } ?: return@runCatching original
                    causes.forEach { (cause, count) ->
                        reportCause(cause, FeatureRuntimeStage.OBSERVED, count)
                        reportCause(cause, FeatureRuntimeStage.APPLIED, count)
                    }
                    environment.reportRuntimeEvidence(ID, FeatureRuntimeStage.APPLIED, cleaned.second)
                    environment.logInfo(
                        "video_relate_kmoss_view_removed",
                        "[BIL] 视频相关推荐 KMP 首屏过滤已移除 ${cleaned.second} 项"
                    )
                    cleaned.first
                }.getOrElse { original }
            }
            if (result.installedAny) mounted += 1
        }
        return mounted
    }

    private fun resolveResponseListField(
        environment: HookEnvironment,
        point: VersionAdapter.HookPoint
    ): Field? {
        val fieldName = point.viewField?.takeIf(String::isNotBlank) ?: return null
        val loader = environment.classLoader ?: return null
        val owner = KavaMemberLookup.classOrNull(loader, point.className)
            ?: return null
        return KavaMemberLookup.fields(
            owner,
            includeSuperclasses = true,
            makeAccessible = true
        ) { field -> field.name == fieldName && field.type isSubclassOf classOf<List<*>>() }
            .distinctBy(Field::toGenericString)
            .singleOrNull()
    }

    private fun resolveDetailRelateServiceAccess(
        environment: HookEnvironment,
        point: VersionAdapter.DetailRelateServicePoint
    ): DetailRelateServiceAccess? {
        val componentFactory = resolve(environment, "service.factory", point.componentFactory)
            ?: return null
        if (componentFactory.parameterCount != 1 || componentFactory.returnType.isPrimitive ||
            componentFactory.returnType == Void.TYPE
        ) return null
        val itemClass = componentFactory.parameterTypes.single()
        val typeField = point.typeField?.let { fieldName ->
            KavaMemberLookup.fields(
                itemClass,
                includeSuperclasses = true,
                makeAccessible = true
            ) { field -> field.name == fieldName }
                .distinctBy(Field::toGenericString)
                .singleOrNull()
        }
        val typeGetter = point.typeGetter?.let {
            resolve(environment, "service.type", it)
        }
        val titleGetter = point.titleGetter?.let {
            resolve(environment, "service.title", it)
        }
        return DetailRelateServiceAccess(
            componentFactory = componentFactory,
            typeField = typeField,
            typeGetter = typeGetter,
            titleGetter = titleGetter
        )
    }

    private fun detailServiceRemovalCause(
        item: Any,
        access: DetailRelateServiceAccess,
        normalizedHidden: Set<String>,
        typeMethods: List<Method>,
        relateTypeMethods: List<Method>,
        sourceTypeMethods: List<Method>,
        sourceTypePaths: List<Pair<Method, Method>>,
        relateTypeValueMethods: List<Method>,
        reasonPaths: List<VideoRelateReasonMethodPath>,
        commercialEvidencePaths: List<VideoRelateBooleanMethodPath>,
        commercialEvidenceActive: Boolean,
        commercialCause: RelateRemovalCause,
        promotionReasonEnhancementActive: Boolean,
        strongModeActive: Boolean
    ): RelateRemovalCause? {
        val baseEvidence = extractEvidence(
            item,
            typeMethods,
            relateTypeMethods,
            sourceTypeMethods,
            sourceTypePaths,
            relateTypeValueMethods
        )
        val serviceTypes = buildSet {
            access.typeGetter?.let { getter ->
                if (getter.declaringClass.isInstance(item)) {
                    runCatching { getter.invoke(item) }.getOrNull()
                        ?.let(::normalizedObservedType)
                        ?.let(::add)
                }
            }
            access.typeField?.let { field ->
                if (field.declaringClass.isInstance(item)) {
                    runCatching { field.get(item) }.getOrNull()
                        ?.let(::normalizedObservedType)
                        ?.let(::add)
                }
            }
        }
        val evidence = baseEvidence.copy(types = baseEvidence.types + serviceTypes)
        if (ugcOnlyEnabled) {
            if (isPlaceholderEvidence(evidence)) return null
            val commercialPayload = commercialEvidenceActive && VideoRelateBooleanEvidenceReader.hasPositiveEvidence(
                item,
                commercialEvidencePaths
            )
            if (shouldRemoveForUgcOnly(evidence, commercialPayload)) {
                return RelateRemovalCause.UGC_ONLY
            }
        }
        val matchedType = if (!ugcOnlyEnabled && normalizedHidden.isNotEmpty()) matchingNormalizedHiddenType(
                evidence.types,
                evidence.relateCardTypes,
                evidence.fromSourceTypes,
                evidence.relateCardTypeValues,
                normalizedHidden
            ) else null
        if (matchedType != null) return RelateRemovalCause.forType(matchedType)
        if (!ugcOnlyEnabled && commercialEvidenceActive && VideoRelateBooleanEvidenceReader.hasPositiveEvidence(
                item,
                commercialEvidencePaths
            )
        ) return commercialCause
        if (strongModeActive && !hasRecognizedTypeEvidence(evidence)) return RelateRemovalCause.STRONG

        val reasonObservation = VideoRelateReasonReader.observe(item, reasonPaths)
        val reasons = reasonObservation.reasons
        if (VideoRelateReasonMatcher.matchesCustom(reasons, customReasonKeywords)) return RelateRemovalCause.CUSTOM_REASON
        if (promotionReasonEnhancementActive &&
            VideoRelateReasonMatcher.matchesHighConfidencePromotion(reasons)
        ) return RelateRemovalCause.MATCHING
        val title = access.titleGetter?.takeIf { it.declaringClass.isInstance(item) }
            ?.let { getter -> runCatching { getter.invoke(item) }.getOrNull() as? CharSequence }
            ?.toString()
            ?.trim()
            ?.takeIf { it.isNotEmpty() && it.length <= MAX_SERVICE_TITLE_LENGTH }
        if (promotionReasonEnhancementActive && title != null &&
            VideoRelateReasonMatcher.matchesHighConfidencePromotion(setOf(title))
        ) return RelateRemovalCause.MATCHING
        return if (strongModeActive && (
            !reasonObservation.hasUsableReason ||
                VideoRelateReasonMatcher.matchesStrongModePromotion(reasons) ||
                VideoRelateReasonMatcher.matchesLikeCount(reasons) ||
                title != null && (
                    VideoRelateReasonMatcher.matchesStrongModePromotion(setOf(title)) ||
                        VideoRelateReasonMatcher.matchesLikeCount(setOf(title))
                    )
            )) RelateRemovalCause.STRONG else null
    }

    private fun normalizedObservedType(raw: Any): String? {
        val value = (raw as? Enum<*>)?.name ?: raw.toString()
        return normalizeType(value).takeIf { it.isNotBlank() && it !in UNKNOWN_TYPES }
    }

    private fun resolveDurationPaths(
        environment: HookEnvironment,
        points: VersionAdapter.VideoRelatePoints
    ): List<VideoDurationMethodPath> {
        if (!durationRange.isEnabled) return emptyList()
        val direct = points.directDurationGetters.mapIndexedNotNull { index, point ->
            resolve(environment, "duration.direct.$index", point)
        }
        val chains = points.durationChains.mapIndexedNotNull { index, chain ->
            val itemGetter = resolve(environment, "duration.item.$index", chain.itemGetter)
                ?: return@mapIndexedNotNull null
            val durationGetter = resolve(
                environment,
                "duration.value.$index",
                chain.durationGetter
            ) ?: return@mapIndexedNotNull null
            itemGetter to durationGetter
        }
        return VideoDurationReader.buildMethodPaths(direct, chains)
    }

    private fun resolvePlayCountPaths(
        environment: HookEnvironment,
        points: VersionAdapter.VideoRelatePoints
    ): List<VideoPlayCountMethodPath> {
        if (!playCountRange.isEnabled) return emptyList()
        val chains = points.playCountChains.mapIndexedNotNull { index, chain ->
            val itemGetter = resolve(environment, "play_count.item.$index", chain.itemGetter)
                ?: return@mapIndexedNotNull null
            val statGetter = resolve(environment, "play_count.stat.$index", chain.statGetter)
                ?: return@mapIndexedNotNull null
            val vtGetter = resolve(environment, "play_count.vt.$index", chain.vtGetter)
                ?: return@mapIndexedNotNull null
            val valueGetter = resolve(environment, "play_count.value.$index", chain.valueGetter)
                ?: return@mapIndexedNotNull null
            listOf(itemGetter, statGetter, vtGetter, valueGetter)
        }
        return VideoPlayCountReader.buildMethodPaths(chains)
    }

    private fun resolveReasonPaths(
        environment: HookEnvironment,
        points: VersionAdapter.VideoRelatePoints,
        enabled: Boolean
    ): List<VideoRelateReasonMethodPath> {
        if (!enabled) return emptyList()
        val chains = points.reasonChains.mapIndexedNotNull { chainIndex, chain ->
            val methods = chain.steps.mapIndexed { stepIndex, point ->
                resolve(environment, "reason.$chainIndex.$stepIndex", point)
            }
            if (methods.any { it == null }) return@mapIndexedNotNull null
            methods.filterNotNull()
        }
        return VideoRelateReasonReader.buildMethodPaths(chains)
    }

    /** 与 reason/commercial 同模式的链解析；任一级解析不到就丢掉整条链。 */
    private fun resolveChainPaths(
        environment: HookEnvironment,
        chains: List<VersionAdapter.ReasonMethodChain>,
        tag: String,
        enabled: Boolean
    ): List<List<Method>> {
        if (!enabled) return emptyList()
        return chains.mapIndexedNotNull { chainIndex, chain ->
            val methods = chain.steps.mapIndexed { stepIndex, point ->
                resolve(environment, "$tag.$chainIndex.$stepIndex", point)
            }
            if (methods.any { it == null }) null else methods.filterNotNull()
        }
    }

    /**
     * 走链取值。任一级为 null、接收者类型不匹配或调用抛出，就跳过这条链——
     * **绝不回退到 toString 或标题**，那会把无关文本喂进整串相等的判据里。
     * 数值（作者 mid）按十进制字符串出口，与用户填的 mid 直接可比。
     */
    private fun readTexts(item: Any, paths: List<List<Method>>): List<String> {
        if (paths.isEmpty()) return emptyList()
        return paths.mapNotNull { methods ->
            var current: Any? = item
            for (method in methods) {
                val receiver = current ?: return@mapNotNull null
                if (!method.declaringClass.isInstance(receiver)) return@mapNotNull null
                current = runCatching { method.invoke(receiver) }.getOrNull()
            }
            when (val value = current) {
                is CharSequence -> value.toString().takeIf { it.isNotBlank() }
                is Number -> value.toLong().takeIf { it > 0L }?.toString()
                else -> null
            }
        }
    }

    private fun resolveCommercialEvidencePaths(
        environment: HookEnvironment,
        points: VersionAdapter.VideoRelatePoints,
        enabled: Boolean
    ): List<VideoRelateBooleanMethodPath> {
        if (!enabled) return emptyList()
        // 8.90.2 普通 AV 也带三点反馈菜单，存在反馈不等于商业推广，强力模式也不能据此删除。
        val chains = points.commercialEvidenceChains.filter(::isCommercialPayloadChain)
            .mapIndexedNotNull { chainIndex, chain ->
                val methods = chain.steps.mapIndexed { stepIndex, point ->
                    resolve(environment, "commercial.$chainIndex.$stepIndex", point)
                }
                if (methods.any { it == null }) return@mapIndexedNotNull null
                methods.filterNotNull()
            }
        return VideoRelateBooleanEvidenceReader.buildMethodPaths(chains)
    }

    private fun isCommercialPayloadChain(chain: VersionAdapter.BooleanMethodChain): Boolean =
        chain.steps.size == 1 && chain.steps.single().methodName in setOf("hasCm", "hasCmStock")

    private fun extractEvidence(
        item: Any,
        typeMethods: List<Method>,
        relateTypeMethods: List<Method>,
        sourceTypeMethods: List<Method>,
        sourceTypePaths: List<Pair<Method, Method>>,
        relateTypeValueMethods: List<Method>
    ): VideoRelateTypeEvidence {
        val types = extractTypes(item, typeMethods)
        val relateCardTypes = extractTypes(item, relateTypeMethods)
        val fromSourceTypes = buildSet {
            extractNumbersInto(item, sourceTypeMethods, this) { it.toLong() }
            extractNumbersFromPathsInto(item, sourceTypePaths, this) { it.toLong() }
        }
        val relateCardTypeValues = extractNumbers(item, relateTypeValueMethods) { it.toInt() }
        return VideoRelateTypeEvidence(
            types,
            relateCardTypes,
            fromSourceTypes,
            relateCardTypeValues
        )
    }

    private fun extractTypes(item: Any, methods: List<Method>): Set<String> {
        if (methods.isEmpty()) return emptySet()
        return buildSet {
            methods.forEach { method ->
                if (!method.declaringClass.isInstance(item)) return@forEach
                val raw = runCatching { method.invoke(item) }.getOrNull() ?: return@forEach
                val value = (raw as? Enum<*>)?.name ?: raw.toString()
                val normalized = normalizeType(value)
                if (normalized.isNotBlank() && normalized !in UNKNOWN_TYPES) add(normalized)
            }
        }
    }

    private fun <T> extractNumbers(
        item: Any,
        methods: List<Method>,
        convert: (Number) -> T
    ): Set<T> {
        if (methods.isEmpty()) return emptySet()
        return buildSet { extractNumbersInto(item, methods, this, convert) }
    }

    private inline fun <T> extractNumbersInto(
        item: Any,
        methods: List<Method>,
        destination: MutableSet<T>,
        convert: (Number) -> T
    ) {
        methods.forEach { method ->
            if (!method.declaringClass.isInstance(item)) return@forEach
            val raw = runCatching { method.invoke(item) }.getOrNull() as? Number
                ?: return@forEach
            destination.add(convert(raw))
        }
    }

    private inline fun <T> extractNumbersFromPathsInto(
        item: Any,
        paths: List<Pair<Method, Method>>,
        destination: MutableSet<T>,
        convert: (Number) -> T
    ) {
        paths.forEach { (itemGetter, valueGetter) ->
            if (!itemGetter.declaringClass.isInstance(item)) return@forEach
            val raw = runCatching {
                val nested = itemGetter.invoke(item) ?: return@runCatching null
                if (!valueGetter.declaringClass.isInstance(nested)) return@runCatching null
                valueGetter.invoke(nested)
            }.getOrNull() as? Number ?: return@forEach
            destination.add(convert(raw))
        }
    }

    private fun resolveSeasonTypeGetters(itemClasses: Set<Class<*>>): List<Method> {
        if (itemClasses.isEmpty()) return emptyList()
        return itemClasses.mapNotNull { owner ->
            KavaMemberLookup.methods(owner, includeSuperclasses = true, makeAccessible = true) { method ->
                method.name == "getSeasonType" && method.parameterCount == 0 &&
                    method.isPublic && !method.isStatic && method.returnType in setOf(
                        classOf<Int>(), classOf<Int>(primitiveType = false),
                        classOf<Long>(), classOf<Long>(primitiveType = false)
                    )
            }.distinctBy(Method::toGenericString).singleOrNull()
        }.distinctBy(Method::toGenericString)
    }

    private fun resolveUriPaths(
        itemClasses: Set<Class<*>>,
        sourceTypeChains: List<Pair<Method, Method>>
    ): List<List<Method>> {
        if (itemClasses.isEmpty() && sourceTypeChains.isEmpty()) return emptyList()
        fun uniqueUriGetter(owner: Class<*>): Method? =
            KavaMemberLookup.methods(owner, includeSuperclasses = true, makeAccessible = true) { method ->
                method.name == "getUri" && method.parameterCount == 0 &&
                    method.isPublic && !method.isStatic && method.returnType == classOf<String>()
            }.distinctBy(Method::toGenericString).singleOrNull()
        val paths = mutableListOf<List<Method>>()
        itemClasses.forEach { owner ->
            uniqueUriGetter(owner)?.let { paths += listOf(it) }
            val basicGetter = KavaMemberLookup.methods(owner, includeSuperclasses = true, makeAccessible = true) { method ->
                method.name == "getBasicInfo" && method.parameterCount == 0 &&
                    method.isPublic && !method.isStatic && !method.returnType.isPrimitive &&
                    method.returnType != Void.TYPE
            }.distinctBy(Method::toGenericString).singleOrNull()
            if (basicGetter != null) {
                uniqueUriGetter(basicGetter.returnType)?.let { paths += listOf(basicGetter, it) }
            }
        }
        sourceTypeChains.forEach { (itemGetter, _) ->
            uniqueUriGetter(itemGetter.returnType)?.let { paths += listOf(itemGetter, it) }
        }
        return paths.distinctBy { chain -> chain.joinToString("->") { it.toGenericString() } }
    }

    private fun readLongs(item: Any, methods: List<Method>): Set<Long> {
        if (methods.isEmpty()) return emptySet()
        return buildSet {
            methods.forEach { method ->
                if (!method.declaringClass.isInstance(item)) return@forEach
                val value = runCatching { method.invoke(item) }.getOrNull() as? Number ?: return@forEach
                add(value.toLong())
            }
        }
    }

    private fun resolve(
        environment: HookEnvironment,
        suffix: String,
        point: VersionAdapter.HookPoint
    ): Method? = environment.hookPoints.resolveAdapted(
        "video.relate.resolve.$suffix",
        point.className,
        point.methodName,
        point.paramClassNames
    )

    private fun missing(
        environment: HookEnvironment,
        reason: String
    ): FeatureInstallResult.Skipped {
        environment.reportStatus(CHANNEL_STATUS, reason)
        environment.logError(
            "video_relate_missing",
            "[BIL] 视频相关推荐类型过滤适配不完整: $reason"
        )
        return FeatureInstallResult.Skipped(reason)
    }

    companion object {
        const val CAPABILITY_SEMANTIC = "video_related_semantic_filter_enabled"
        const val CAPABILITY_UGC_ONLY = "video_related_ugc_only"
        const val ID = "video_relate_filter"
        const val HOOK_KMOSS_RELATES_FEED = "video.relate.kmoss.relatesFeed"
        const val HOOK_KMOSS_VIEW = "video.relate.kmoss.view"
        private const val TARGET_PACKAGE = "tv.danmaku.bili"
        private const val CHANNEL_STATUS = "video_relate_filter_status"
        private const val UNITED_MOSS_CLASS = "com.bapis.bilibili.app.viewunite.v1.ViewMoss"
        private const val RELATES_FEED_RPC = "relatesFeed"
        private const val VIEW_RPC = "view"
        private const val KMOSS_LOG_KEY = "video_relate_kmoss"
        private const val MAX_SERVICE_TITLE_LENGTH = 256
        private const val RELATED_PROMOTION_SOURCE_TYPE = 2L
        private const val PLACEHOLDER_RELATE_TYPE_VALUE = 14
        /** 仅展示 UP 主投稿视频模式放行的公开卡型与分页占位符。 */
        private val PLACEHOLDER_TYPE_TOKENS = setOf("PLACEHOLDER", "LOADING_PLACEHOLDER")
        private val ALLOWED_UGC_TYPE_TOKENS = setOf(
            "AV",
            "UGC",
            "VERTICAL_AV",
            "HISTORY_AV",
            "AI_CARD",
            "AI_RECOMMEND",
            "PLACEHOLDER",
            "LOADING_PLACEHOLDER"
        )
        private val ALLOWED_UGC_RELATE_TYPE_VALUES = setOf(1, 7, 13, 14)
        private val NON_UGC_URI_PREFIXES = listOf(
            "bilibili://bangumi/",
            "bilibili://pgc/",
            "bilibili://ogv/",
            "bilibili://comic/",
            "bilibili://manga/",
            "bilibili://live/",
            "bilibili://cheese/",
            "bilibili://ad/",
            "bilibili://game_center",
            "bilibili://game/",
            "bilibili://opus/",
            "bilibili://article/",
            "bilibili://read/",
            "bilibili://mall/",
            "bilibili://mall_",
            "bilibili://mini_program",
            "bilibili://miniprogram",
            "bilibili://topic/",
            "bilibili://pegasus/promo",
            "https://cm.bilibili.com/",
            "http://cm.bilibili.com/",
            "https://manga.bilibili.com/",
            "http://manga.bilibili.com/",
            "https://live.bilibili.com/",
            "http://live.bilibili.com/",
            "https://mall.bilibili.com/",
            "http://mall.bilibili.com/",
            "https://game.bilibili.com/",
            "http://game.bilibili.com/"
        )
        private val NON_UGC_URI_MARKERS = listOf(
            "/bangumi/play/",
            "/cheese/play/",
            "://manga.bilibili.com",
            "://live.bilibili.com/",
            "://cm.bilibili.com/",
            "://mall.bilibili.com/",
            "://game.bilibili.com/",
            "://www.biligame.com/",
            "://app.biligame.com/"
        )
        /** 匹配增强真正能生效的宿主内容类型；能力声明与覆盖判定都以它为准。 */
        private val REASON_ENHANCEMENT_KINDS = setOf(
            HostContentKind.ADVERTISEMENT,
            HostContentKind.SPECIAL
        )
        private val UNKNOWN_TYPES = setOf("UNKNOWN", "CARD_NOT_SET")
        private val KNOWN_CARD_TYPES = setOf(
            "AV",
            "BANGUMI",
            "RESOURCE",
            "GAME",
            "CM",
            "LIVE",
            "BANGUMI_AV",
            "AI_CARD",
            "AI_RECOMMEND",
            "BANGUMI_UGC",
            "SPECIAL",
            "COURSE",
            "MINI_PROGRAM",
            "HISTORY_AV",
            "PLACEHOLDER",
            "LOADING_PLACEHOLDER"
        )
        private val KNOWN_RELATE_TYPE_VALUES = (1..14).toSet()

        internal fun normalizeType(raw: String): String =
            HostContentSemanticClassifier.normalizedToken(raw).orEmpty()

        internal fun isPlaceholderEvidence(evidence: VideoRelateTypeEvidence): Boolean {
            if (PLACEHOLDER_RELATE_TYPE_VALUE in evidence.relateCardTypeValues) return true
            return evidence.types.any { normalizeType(it) in PLACEHOLDER_TYPE_TOKENS } ||
                evidence.relateCardTypes.any { normalizeType(it) in PLACEHOLDER_TYPE_TOKENS }
        }

        internal fun isNonUgcUri(rawUri: String): Boolean {
            val uri = rawUri.trim().lowercase()
            if (uri.isEmpty()) return false
            return NON_UGC_URI_PREFIXES.any(uri::startsWith) ||
                NON_UGC_URI_MARKERS.any(uri::contains)
        }

        internal fun shouldRemoveForUgcOnly(
            evidence: VideoRelateTypeEvidence,
            hasCommercialPayload: Boolean = false,
            seasonTypes: Set<Long> = emptySet(),
            uris: List<String> = emptyList()
        ): Boolean {
            if (isPlaceholderEvidence(evidence)) return false
            if (hasCommercialPayload) return true
            if (RELATED_PROMOTION_SOURCE_TYPE in evidence.fromSourceTypes) return true
            if (seasonTypes.any { it > 0L }) return true
            if (uris.any(::isNonUgcUri)) return true
            if (evidence.relateCardTypeValues.any { it > 0 && it !in ALLOWED_UGC_RELATE_TYPE_VALUES }) {
                return true
            }
            if (evidence.types.any { token ->
                    val normalized = normalizeType(token)
                    normalized.isNotBlank() && normalized !in UNKNOWN_TYPES &&
                        normalized !in ALLOWED_UGC_TYPE_TOKENS
                }
            ) return true
            if (evidence.relateCardTypes.any { token ->
                    val normalized = normalizeType(token)
                    normalized.isNotBlank() && normalized !in UNKNOWN_TYPES &&
                        normalized !in ALLOWED_UGC_TYPE_TOKENS
                }
            ) return true
            return false
        }

        internal fun matchesAnyType(types: Set<String>, hiddenTypes: Set<String>): Boolean {
            return matchesEvidence(types, emptySet(), emptySet(), hiddenTypes)
        }

        internal fun matchesEvidence(
            types: Set<String>,
            fromSourceTypes: Set<Long>,
            relateCardTypeValues: Set<Int>,
            hiddenTypes: Set<String>,
            relateCardTypes: Set<String> = emptySet()
        ): Boolean {
            if (hiddenTypes.isEmpty()) return false
            val normalizedHidden = hiddenTypes.mapTo(linkedSetOf(), ::normalizeType)
            return matchesNormalizedEvidence(
                types,
                relateCardTypes,
                fromSourceTypes,
                relateCardTypeValues,
                normalizedHidden
            )
        }

        private fun matchesNormalizedEvidence(
            types: Set<String>,
            relateCardTypes: Set<String>,
            fromSourceTypes: Set<Long>,
            relateCardTypeValues: Set<Int>,
            normalizedHidden: Set<String>
        ): Boolean = matchingNormalizedHiddenType(types, relateCardTypes, fromSourceTypes,
            relateCardTypeValues, normalizedHidden) != null

        private fun matchingNormalizedHiddenType(
            types: Set<String>, relateCardTypes: Set<String>, fromSourceTypes: Set<Long>,
            relateCardTypeValues: Set<Int>, normalizedHidden: Set<String>
        ): String? {
            types.forEach { raw -> normalizeType(raw).takeIf(normalizedHidden::contains)?.let { return it } }
            relateCardTypes.forEach { raw -> normalizeType(raw).takeIf(normalizedHidden::contains)?.let { return it } }
            val kinds = java.util.EnumSet.noneOf(HostContentKind::class.java)
            types.forEach { type ->
                HostContentSemanticClassifier.classifyFieldsInto(
                    cardCase = type,
                    cardType = type,
                    goTo = type,
                    relateCardType = type,
                    destination = kinds
                )
            }
            relateCardTypes.forEach { type ->
                HostContentSemanticClassifier.classifyFieldsInto(
                    relateCardType = type,
                    destination = kinds
                )
            }
            fromSourceTypes.forEach { sourceType ->
                HostContentSemanticClassifier.classifyFieldsInto(
                    fromSourceType = sourceType,
                    destination = kinds
                )
            }
            relateCardTypeValues.forEach { typeValue ->
                HostContentSemanticClassifier.classifyFieldsInto(
                    relateCardTypeValue = typeValue,
                    destination = kinds
                )
            }
            if (kinds.isEmpty()) return null
            return normalizedHidden.firstOrNull { hidden ->
                HostContentSemanticClassifier.hiddenKind(hidden)?.let(kinds::contains) == true
            }
        }

        internal fun hasRecognizedTypeEvidence(evidence: VideoRelateTypeEvidence): Boolean {
            val kinds = java.util.EnumSet.noneOf(HostContentKind::class.java)
            fun tokenRecognized(raw: String): Boolean {
                val token = normalizeType(raw)
                if (token in KNOWN_CARD_TYPES) return true
                kinds.clear()
                HostContentSemanticClassifier.classifyFieldsInto(
                    cardCase = token,
                    cardType = token,
                    goTo = token,
                    relateCardType = token,
                    destination = kinds
                )
                return kinds.isNotEmpty()
            }
            if (evidence.types.any(::tokenRecognized) ||
                evidence.relateCardTypes.any(::tokenRecognized)
            ) return true
            if (evidence.fromSourceTypes.any { sourceType ->
                    kinds.clear()
                    HostContentSemanticClassifier.classifyFieldsInto(
                        fromSourceType = sourceType,
                        destination = kinds
                    )
                    kinds.isNotEmpty()
                }
            ) return true
            return evidence.relateCardTypeValues.any { it in KNOWN_RELATE_TYPE_VALUES }
        }

        internal fun shouldRemove(type: String?, hiddenTypes: Set<String>): Boolean =
            type != null && matchesAnyType(setOf(type), hiddenTypes)
    }
}

internal data class DetailRelateServiceAccess(
    val componentFactory: Method,
    val typeField: Field?,
    val typeGetter: Method?,
    val titleGetter: Method?
)

/** 同步响应对象内部列表，避免宿主后续绕过 getter 返回值继续读取原集合。 */
internal fun writeBackVideoRelateItems(
    target: Any?,
    field: Field,
    items: List<*>
): Boolean {
    return VideoRelateResponseWriteback.write(target, field, items)
}

internal data class VideoRelateTypeEvidence(
    val types: Set<String>,
    val relateCardTypes: Set<String>,
    val fromSourceTypes: Set<Long>,
    val relateCardTypeValues: Set<Int>
)

/** KMP `viewunite.v1.ViewMoss#relatesFeed` 响应的副本改写器（排除默认实例、按需复制、改完回读）。 */
internal class RelatesFeedKmpCleaner private constructor(
    val replyClass: Class<*>,
    private val defaultInstance: Any?,
    private val relatesList: Method,
    private val plan: ProtobufBuilderPlan,
    private val clearRelates: Method,
    private val addAllRelates: Method
) {
    fun clean(original: Any, filter: (List<*>) -> List<Any>?): Pair<Any, Int>? {
        if (!replyClass.isInstance(original)) return null
        if (defaultInstance != null && original === defaultInstance) return null
        val cards = relatesList.invoke(original) as? List<*> ?: return null
        val retained = filter(cards) ?: return null
        val removed = cards.size - retained.size
        if (removed <= 0) return null
        val updated = plan.edit(original) { target ->
            clearRelates.invoke(target)
            addAllRelates.invoke(target, retained)
        }
        val readback = relatesList.invoke(updated) as? List<*>
        if (readback == null || readback.size != retained.size) return null
        return updated to removed
    }

    companion object {
        const val REPLY_CLASS = "com.bapis.bilibili.app.viewunite.v1.RelatesFeedReply"

        fun resolve(loader: ClassLoader, replyClassName: String = REPLY_CLASS): RelatesFeedKmpCleaner? = runCatching {
            val reply = KavaMemberLookup.classOrNull(loader, replyClassName) ?: return null
            val relatesList = KavaMemberLookup.methodOrNull(reply, "getRelatesList")
                ?.takeIf { it.returnType isSubclassOf classOf<List<*>>() } ?: return null
            val plan = ProtobufBuilderPlan.resolve(reply) ?: return null
            RelatesFeedKmpCleaner(
                replyClass = reply,
                defaultInstance = runCatching {
                    KavaMemberLookup.methodOrNull(reply, "getDefaultInstance")?.invoke(null)
                }.getOrNull(),
                relatesList = relatesList,
                plan = plan,
                clearRelates = plan.method("clearRelates") ?: return null,
                addAllRelates = plan.method("addAllRelates", classOf<Iterable<*>>()) ?: return null
            )
        }.getOrNull()
    }
}

/** KMP `viewunite.v1.ViewMoss#view` 响应内 `Relates.cards` 的六层按需副本改写器。 */
internal class ViewReplyRelatesKmpCleaner private constructor(
    val replyClass: Class<*>,
    private val defaultInstance: Any?,
    private val tabPresence: Method,
    private val tabGetter: Method,
    private val tabModuleList: Method,
    private val introPresence: Method,
    private val introGetter: Method,
    private val modulesList: Method,
    private val moduleClass: Class<*>,
    private val relatesPresence: Method,
    private val relatesGetter: Method,
    private val cardsList: Method,
    private val replyPlan: ProtobufBuilderPlan,
    private val setTab: Method,
    private val tabPlan: ProtobufBuilderPlan,
    private val clearTabModule: Method,
    private val addAllTabModule: Method,
    private val tabModulePlan: ProtobufBuilderPlan,
    private val setIntroduction: Method,
    private val introPlan: ProtobufBuilderPlan,
    private val clearModules: Method,
    private val addAllModules: Method,
    private val modulePlan: ProtobufBuilderPlan,
    private val setRelates: Method,
    private val relatesPlan: ProtobufBuilderPlan,
    private val clearCards: Method,
    private val addAllCards: Method
) {
    fun clean(original: Any, filter: (List<*>) -> List<Any>?): Pair<Any, Int>? {
        if (!replyClass.isInstance(original)) return null
        if (defaultInstance != null && original === defaultInstance) return null
        if (tabPresence.invoke(original) != true) return null
        val tab = tabGetter.invoke(original) ?: return null
        val tabModules = (tabModuleList.invoke(tab) as? List<*>)?.map { it ?: return null } ?: return null
        var beforeTotal = 0
        var removedTotal = 0
        var newTabModules: MutableList<Any>? = null
        tabModules.forEachIndexed { tabIndex, tabModule ->
            if (introPresence.invoke(tabModule) != true) return@forEachIndexed
            val intro = introGetter.invoke(tabModule) ?: return@forEachIndexed
            val modules = (modulesList.invoke(intro) as? List<*>)?.map { it ?: return null } ?: return@forEachIndexed
            var newModules: MutableList<Any>? = null
            modules.forEachIndexed { moduleIndex, module ->
                if (!moduleClass.isInstance(module) || relatesPresence.invoke(module) != true) return@forEachIndexed
                val relates = relatesGetter.invoke(module) ?: return@forEachIndexed
                val cards = cardsList.invoke(relates) as? List<*> ?: return@forEachIndexed
                beforeTotal += cards.size
                val retained = filter(cards) ?: return@forEachIndexed
                val removed = cards.size - retained.size
                if (removed <= 0) return@forEachIndexed
                removedTotal += removed
                val newRelates = relatesPlan.edit(relates) { target ->
                    clearCards.invoke(target)
                    addAllCards.invoke(target, retained)
                }
                val newModule = modulePlan.edit(module) { target -> setRelates.invoke(target, newRelates) }
                (newModules ?: modules.toMutableList().also { newModules = it })[moduleIndex] = newModule
            }
            val rebuiltModules = newModules ?: return@forEachIndexed
            val newIntro = introPlan.edit(intro) { target ->
                clearModules.invoke(target)
                addAllModules.invoke(target, rebuiltModules)
            }
            val newTabModule = tabModulePlan.edit(tabModule) { target -> setIntroduction.invoke(target, newIntro) }
            (newTabModules ?: tabModules.toMutableList().also { newTabModules = it })[tabIndex] = newTabModule
        }
        val rebuiltTabModules = newTabModules ?: return null
        if (removedTotal <= 0) return null
        val newTab = tabPlan.edit(tab) { target ->
            clearTabModule.invoke(target)
            addAllTabModule.invoke(target, rebuiltTabModules)
        }
        val updated = replyPlan.edit(original) { target -> setTab.invoke(target, newTab) }
        if (countCards(updated) != beforeTotal - removedTotal) return null
        return updated to removedTotal
    }

    private fun countCards(reply: Any): Int {
        if (tabPresence.invoke(reply) != true) return -1
        val tab = tabGetter.invoke(reply) ?: return -1
        val tabModules = tabModuleList.invoke(tab) as? List<*> ?: return -1
        var total = 0
        tabModules.forEach { tabModule ->
            if (tabModule == null || introPresence.invoke(tabModule) != true) return@forEach
            val intro = introGetter.invoke(tabModule) ?: return@forEach
            val modules = modulesList.invoke(intro) as? List<*> ?: return@forEach
            modules.forEach { module ->
                if (module == null || !moduleClass.isInstance(module) || relatesPresence.invoke(module) != true) {
                    return@forEach
                }
                val relates = relatesGetter.invoke(module) ?: return@forEach
                val cards = cardsList.invoke(relates) as? List<*> ?: return -1
                total += cards.size
            }
        }
        return total
    }

    companion object {
        private const val V1 = "com.bapis.bilibili.app.viewunite.v1."
        private const val COMMON = "com.bapis.bilibili.app.viewunite.common."

        fun resolve(
            loader: ClassLoader,
            v1: String = V1,
            common: String = COMMON
        ): ViewReplyRelatesKmpCleaner? = runCatching {
            fun cls(name: String) = KavaMemberLookup.classOrNull(loader, name)
            fun getter(owner: Class<*>, name: String): Method? = KavaMemberLookup.methodOrNull(owner, name)
            fun bool(owner: Class<*>, name: String): Method? =
                getter(owner, name)?.takeIf { it.returnType == classOf<Boolean>() }
            fun list(owner: Class<*>, name: String): Method? =
                getter(owner, name)?.takeIf { it.returnType isSubclassOf classOf<List<*>>() }

            val reply = cls(v1 + "ViewReply") ?: return null
            val tab = cls(v1 + "Tab") ?: return null
            val tabModule = cls(v1 + "TabModule") ?: return null
            val intro = cls(v1 + "IntroductionTab") ?: return null
            val module = cls(common + "Module") ?: return null
            val relates = cls(common + "Relates") ?: return null

            val replyPlan = ProtobufBuilderPlan.resolve(reply) ?: return null
            val tabPlan = ProtobufBuilderPlan.resolve(tab) ?: return null
            val tabModulePlan = ProtobufBuilderPlan.resolve(tabModule) ?: return null
            val introPlan = ProtobufBuilderPlan.resolve(intro) ?: return null
            val modulePlan = ProtobufBuilderPlan.resolve(module) ?: return null
            val relatesPlan = ProtobufBuilderPlan.resolve(relates) ?: return null
            val iterable = classOf<Iterable<*>>()

            ViewReplyRelatesKmpCleaner(
                replyClass = reply,
                defaultInstance = runCatching {
                    KavaMemberLookup.methodOrNull(reply, "getDefaultInstance")?.invoke(null)
                }.getOrNull(),
                tabPresence = bool(reply, "hasTab") ?: return null,
                tabGetter = getter(reply, "getTab")?.takeIf { it.returnType == tab } ?: return null,
                tabModuleList = list(tab, "getTabModuleList") ?: return null,
                introPresence = bool(tabModule, "hasIntroduction") ?: return null,
                introGetter = getter(tabModule, "getIntroduction")?.takeIf { it.returnType == intro } ?: return null,
                modulesList = list(intro, "getModulesList") ?: return null,
                moduleClass = module,
                relatesPresence = bool(module, "hasRelates") ?: return null,
                relatesGetter = getter(module, "getRelates")?.takeIf { it.returnType == relates } ?: return null,
                cardsList = list(relates, "getCardsList") ?: return null,
                replyPlan = replyPlan,
                setTab = replyPlan.method("setTab", tab) ?: return null,
                tabPlan = tabPlan,
                clearTabModule = tabPlan.method("clearTabModule") ?: return null,
                addAllTabModule = tabPlan.method("addAllTabModule", iterable) ?: return null,
                tabModulePlan = tabModulePlan,
                setIntroduction = tabModulePlan.method("setIntroduction", intro) ?: return null,
                introPlan = introPlan,
                clearModules = introPlan.method("clearModules") ?: return null,
                addAllModules = introPlan.method("addAllModules", iterable) ?: return null,
                modulePlan = modulePlan,
                setRelates = modulePlan.method("setRelates", relates) ?: return null,
                relatesPlan = relatesPlan,
                clearCards = relatesPlan.method("clearCards") ?: return null,
                addAllCards = relatesPlan.method("addAllCards", iterable) ?: return null
            )
        }.getOrNull()
    }
}

// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature

import com.Bilibili_Innocent_Lab.xposedmodule.runtime.ref.isSubclassOf
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.ref.classOf
import com.Bilibili_Innocent_Lab.xposedmodule.hook.VersionAdapter
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.KmpGrpcWireAdapter
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.conflict.FeatureSuppressionRegistry
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.comment.CommentClassifierRuntimeCoordinator
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.comment.CommentPageContextTracker
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.runtime.ContentFilterPipeline
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.KavaMemberLookup
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.ref.isStatic
import com.bilab.plugin.api.spi.CommentView
import com.bilab.plugin.api.spi.PluginCommentPageItem
import java.io.File
import java.lang.reflect.Method
import java.util.concurrent.ConcurrentHashMap

/**
 * 在公开 protobuf 评论列表边界按正文关键词、用户等级、@ 整条、发布者和 AI 账号特征过滤。
 *
 * 五条判据共用同一批评论列表和置顶 Hook，只在同一次遍历里读取当前启用的判据需要的字段。
 *
 * 覆盖单位口径：
 * - 列表 / 置顶 getter 各算一个单位。
 * - 关键词、等级、@ 整条、发布者与 AI 账号分别校验依赖：**用户开了就各算一个单位**，读取路径缺失时计入分母、
 *   不计入分子，让"开了却读不到"表现为 `partial` 而不是悄悄失效。
 *
 * AI 账号判据（[FishScorePolicy]）最后计算。同一列表和视频资料快照复用规则结论（[ReplyVerdictMemo]）。
 * 子回复用所属的主评论对照复述（[rootEchoOf]），视频评论用自身的类型和对象 ID 匹配已收到的详情资料。
 */
internal class CommentFilterFeatureInstaller(
    keywordFilterEnabled: Boolean,
    rawKeywords: String,
    minimumLevelFilterEnabled: Boolean,
    minimumLevel: Int,
    removeAtOnlyComments: Boolean = false,
    userFilterEnabled: Boolean = false,
    rawUserRules: String = "",
    private val points: VersionAdapter.CommentFilterPoints?,
    /**
     * 智能过滤评论（JEV）。两层：① `ReplyMoss` 评论列表响应到达时（后台线程）只读正文、提前判定，
     * 开了"首屏等待"就在该回调里等结果，第一屏即生效；② 列表 getter 只查缓存，未命中投后台，
     * 下次加载生效。getter 可能在主线程，所以这一层绝不联网。
     */
    private val semanticJudge: SemanticJudge? = null,
    /** debug 构建的观测日志目录；release 为 null。 */
    private val semanticLogDir: java.io.File? = null,
    /** 屏蔽 AI 评论与回复：离线加权打分，启用时才定型出判据。 */
    fishFilter: FishScorePolicy.Config = FishScorePolicy.Config.DISABLED,
    /** 主线程上不做同步联网；单测可替换。 */
    private val isMainThread: () -> Boolean = {
        runCatching { android.os.Looper.myLooper() == android.os.Looper.getMainLooper() }.getOrDefault(true)
    },
    private val fishVideoMetadata: FishVideoMetadata? = if (fishFilter.enabled) FishVideoMetadata() else null,
    private val kmpGrpcWireEngine: VersionAdapter.HookPoint? = null,
    private val pluginPipeline: ContentFilterPipeline? = null,
    private val hostCodeCacheDir: File? = null,
    suppressionRegistry: FeatureSuppressionRegistry? = null,
    private val ojinjinCoordinator: CommentClassifierRuntimeCoordinator? =
        if (fishFilter.active) CommentClassifierRuntimeCoordinator(suppressionRegistry = suppressionRegistry) else null
) : FeatureInstaller {

    override val id: String = ID
    override val capabilityIds: List<String> get() = buildList {
        if (keywords.isNotEmpty()) add("comments_keyword_filter_enabled")
        if (minimumLevel != null) add("comments_minimum_level_filter_enabled")
        if (removeAtOnly) add("comments_at_only_removed")
        if (!userRules.isEmpty()) add("comments_user_filter_enabled")
        if (semanticJudge != null) add("comments_semantic_filter_enabled")
        if (fishPlan?.aiEnabled == true) add("comments_fish_filter_enabled")
        if (fishPlan?.promoEnabled == true) add("comments_promo_filter_enabled")
    }

    private val keywords = if (keywordFilterEnabled) {
        RuleSetCodec.parse(rawKeywords).take(MAX_KEYWORDS).toCollection(linkedSetOf())
    } else {
        emptySet()
    }
    private val minimumLevel = if (minimumLevelFilterEnabled) {
        minimumLevel.coerceIn(MIN_LEVEL, MAX_LEVEL)
    } else {
        null
    }
    private val fishPlan = fishFilter.plan()
    private val promoUnsupportedMode = fishFilter.promoEnabled && !fishFilter.promoEffective
    private val requestedEngineModeId = fishFilter.engineModeId.ifBlank { OjinjinEngineMode.DEFAULT.id }
    private val removeAtOnly = removeAtOnlyComments
    private val userRules = if (userFilterEnabled) {
        AuthorRuleSet.parse(rawUserRules)
    } else {
        AuthorRuleSet.EMPTY
    }

    override fun install(environment: HookEnvironment): FeatureInstallResult {
        if (promoUnsupportedMode && environment.processName == TARGET_PACKAGE) {
            environment.logInfo(
                "comment_promo_unsupported_mode",
                "[BIL] 推广评论屏蔽未生效：当前评论识别方式($requestedEngineModeId)不支持推广识别，请切换为 MeguvizCAC v2.5+ 系列模型"
            )
        }
        if (keywords.isEmpty() && minimumLevel == null && !removeAtOnly && userRules.isEmpty() &&
            semanticJudge == null && fishPlan == null && pluginPipeline == null
        ) {
            environment.reportStatus(CHANNEL_STATUS, "disabled")
            return FeatureInstallResult.Skipped("disabled")
        }
        if (environment.processName != TARGET_PACKAGE) {
            return FeatureInstallResult.Skipped("non-main-process")
        }
        val adapted = points ?: return missing(environment, "missing-adapter-point")
        val accessors = Accessors(
            content = adapted.contentGetter?.let { resolve(environment, "content", it) },
            message = adapted.messageGetter?.let { resolve(environment, "message", it) },
            member = adapted.memberGetter?.let { resolve(environment, "member", it) },
            level = adapted.levelGetter?.let { resolve(environment, "level", it) },
            memberV2 = adapted.memberV2Getter?.let {
                resolve(environment, "member_v2", it)
            },
            memberV2Basic = adapted.memberV2BasicGetter?.let {
                resolve(environment, "member_v2_basic", it)
            },
            memberV2Level = adapted.memberV2LevelGetter?.let {
                resolve(environment, "member_v2_level", it)
            },
            atNameCount = adapted.atNameCountGetter?.let {
                resolve(environment, "at_count", it)
            },
            atNameMap = adapted.atNameMapGetter?.let { resolve(environment, "at_map", it) },
            memberName = adapted.memberNameGetter?.let {
                resolve(environment, "member_name", it)
            },
            memberMid = adapted.memberMidGetter?.let { resolve(environment, "member_mid", it) },
            memberV2Name = adapted.memberV2NameGetter?.let {
                resolve(environment, "member_v2_name", it)
            },
            memberV2Mid = adapted.memberV2MidGetter?.let {
                resolve(environment, "member_v2_mid", it)
            },
            readReplyMid = fishPlan?.aiEnabled == true || pluginPipeline != null,
            readPluginFields = pluginPipeline != null
        )

        // 判据可用性只算一次：热路径只做布尔判断，不再重复检查 Method 是否为 null。
        val plan = JudgementPlan(
            keywords = if (accessors.hasMessagePath) keywords else emptySet(),
            minimumLevel = minimumLevel?.takeIf { accessors.hasLevelPath },
            removeAtOnly = removeAtOnly && accessors.hasAtPath,
            userRules = userRules.available(accessors.hasAuthorNamePath, accessors.hasAuthorMidPath),
            semanticEnabled = semanticJudge != null && accessors.hasMessagePath,
            fish = fishPlan?.takeIf {
                if (it.aiEnabled) accessors.hasMessagePath || accessors.hasAuthorNamePath
                else accessors.hasMessagePath
            }?.takeIf { fish ->
                // 白名单读不到的那一半无法保护任何人：宁可整条判据不装，也不在保护失效时静默删。
                fish.whitelist.available(accessors.hasAuthorNamePath, accessors.hasAuthorMidPath) == fish.whitelist
            },
            pluginEnabled = pluginPipeline != null
        )
        if (!plan.hasAnyJudgement) return missing(environment, "missing-judgement-getter")
        val replyClass = accessors.content?.declaringClass
        val videoIdentity = replyClass?.takeIf { plan.fish?.aiEnabled == true && accessors.hasMessagePath }?.let(VideoIdentity::resolve)
        val peerSource = if (replyClass != null && videoIdentity != null && fishPeerEcho != null) {
            PeerSource.resolve(replyClass, videoIdentity, accessors.replyMid)
        } else null

        var installed = 0
        adapted.replyListGetters.forEachIndexed { index, point ->
            runCatching {
                environment.registrar.adapted("comment.filter.list.$index", point) {
                    after {
                        // Kotlin 新通道读原始列表时不过滤，见 [KotlinMossChannel.raw]。
                        if (KotlinMossChannel.isRaw()) return@after
                        val source = result as? List<*> ?: return@after
                        if (source.isEmpty()) return@after
                        environment.reportRuntimeEvidence(ID, FeatureRuntimeStage.OBSERVED)
                        val semantic = semanticVerdicts(source, accessors, plan)
                        // 同一列表在视频资料到达或更新后重新评分，滚动时复用同一份结论。
                        val rules = if (plan.fish != null) {
                            val snapshots = fishSnapshots(plan.fish.engineMode)
                            ruleVerdictMemo.getOrCompute(source, snapshots) {
                                val root = if (plan.fish.aiEnabled) rootEchoOf(thisObject, accessors) else null
                                ruleVerdicts(source, accessors, plan, root, videoIdentity, peerSource, snapshots)
                            }
                        } else {
                            null
                        }
                        val pluginRevision = pluginPipeline?.takeIf { it.hasContentFilters() }?.contentRevisionToken()
                        val pluginVerdicts = if (pluginRevision != null) {
                            pluginVerdictMemo.forList(source, pluginRevision)
                        } else {
                            null
                        }
                        val filtered = filterComments(source) { reply ->
                            semantic?.get(reply) == SemanticVerdict.BLOCK ||
                                (rules?.get(reply) ?: shouldRemove(readSignals(reply, accessors, plan), plan)) ||
                                (pluginVerdicts != null && pluginVerdicts.getOrPut(reply) {
                                    shouldDropByPlugin(reply, accessors, isPinned = false)
                                })
                        }
                        if (filtered !== source) {
                            result = filtered
                            environment.reportRuntimeEvidence(
                                ID,
                                FeatureRuntimeStage.APPLIED,
                                source.size - filtered.size
                            )
                        }
                    }
                }
                installed += 1
            }.onFailure { throwable ->
                environment.logError(
                    "comment_filter_list_$index",
                    "[BIL] 评论过滤 Hook 注册失败(" +
                        "${point.className}#${point.methodName}): $throwable"
                )
            }
        }

        val defaultReply = adapted.replyDefaultInstanceGetter?.let { point ->
            resolve(environment, "reply_default", point)?.let { getter ->
                runCatching { getter.invoke(null) }.getOrNull()
            }
        }
        if (defaultReply != null) {
            adapted.topReplyGetters.forEachIndexed { index, point ->
                runCatching {
                    environment.registrar.adapted("comment.filter.top.$index", point) {
                        after {
                            if (KotlinMossChannel.isRaw()) return@after
                            val reply = result ?: return@after
                            environment.reportRuntimeEvidence(ID, FeatureRuntimeStage.OBSERVED)
                            // 单条置顶：绕过列表 memo（每次都是新包装，缓存它只会挤掉真正的列表条目）。
                            val fish = plan.fish
                            var snapshots = fish?.let { fishSnapshots(it.engineMode) }
                            if (fish != null && shouldUseOjinjinNeural(plan) && accessors.hasMessagePath) {
                                val text = messageOf(reply, accessors)
                                if (text.isNotEmpty()) {
                                    val item = if (fish.aiEnabled) {
                                        buildPageItem(reply, text, accessors.pageMeta, snapshots?.videos.orEmpty(), fallbackIsTop = true)
                                    } else {
                                        PluginCommentPageItem(text = text)
                                    }
                                    ojinjinCoordinator?.prewarmPageBatch(
                                        listOf(item),
                                        fish.engineMode,
                                        hostCodeCacheDir,
                                        usePageContext = fish.aiEnabled
                                    )
                                    if (snapshots?.builtInRuleSuppressed != true &&
                                        ojinjinCoordinator?.ruleSuppressed(fish.engineMode) == true
                                    ) {
                                        snapshots = fishSnapshots(fish.engineMode)
                                    }
                                }
                            }
                            val semanticBlocked = plan.semanticEnabled &&
                                computeSemanticVerdicts(listOf(reply), accessors)?.get(reply) == SemanticVerdict.BLOCK
                            if (semanticBlocked || shouldRemove(readSignals(
                                    reply, accessors, plan, videoIdentity = videoIdentity, peerSource = peerSource,
                                    snapshots = snapshots
                                ), plan) || shouldDropByPlugin(reply, accessors, isPinned = true)
                            ) {
                                result = defaultReply
                                environment.reportRuntimeEvidence(
                                    ID,
                                    FeatureRuntimeStage.APPLIED
                                )
                            }
                        }
                    }
                    installed += 1
                }.onFailure { throwable ->
                    environment.logError(
                        "comment_filter_top_$index",
                        "[BIL] 置顶评论过滤 Hook 注册失败(" +
                            "${point.className}#${point.methodName}): $throwable"
                    )
                }
            }
        }
        // KMP 评论页走 Kotlin KReplyMoss：兜底通道，不计入覆盖单位；Java getter 一个都装不上时也照装。
        installKotlinChannel(environment, accessors, plan, videoIdentity, peerSource)
        if (videoIdentity != null) fishVideoMetadata?.install(environment, kmpGrpcWireEngine)
        if (plan.fish?.aiEnabled == true && (accessors.replyMid != null || accessors.hasAuthorMidPath)) {
            fishAccountMetadata?.install(environment, kmpGrpcWireEngine)
        }
        if (installed == 0) return missing(environment, "registration-failed")
        // 提前判定层是加速通道，不计入覆盖单位：装不上时仍按"下次加载生效"工作。
        if (plan.semanticEnabled || peerSource != null || shouldUseOjinjinNeural(plan)) {
            installMossPrefetch(environment, accessors, plan, peerSource)
        }
        val sharedInstalled = installed
        val sharedExpected = adapted.replyListGetters.size + adapted.topReplyGetters.size
        for (capability in capabilityIds) {
            val usable = when (capability) {
                "comments_minimum_level_filter_enabled" -> accessors.hasLevelPath
                "comments_at_only_removed" -> plan.removeAtOnly
                "comments_user_filter_enabled" -> !plan.userRules.isEmpty()
                "comments_semantic_filter_enabled" -> plan.semanticEnabled
                "comments_fish_filter_enabled" -> plan.fish?.aiEnabled == true && accessors.hasMessagePath &&
                    accessors.hasAuthorNamePath
                "comments_promo_filter_enabled" -> plan.fish?.promoEnabled == true && accessors.hasMessagePath
                else -> plan.keywords.isNotEmpty()
            }
            environment.reportCapabilityCoverage(capability, usable, sharedInstalled,
                sharedExpected + if (capability == "comments_user_filter_enabled" && plan.userRules != userRules) 1 else 0)
        }

        // 判据覆盖：用户开了但适配读不到的判据，要在分母里留下痕迹。
        var expected = sharedExpected
        val degraded = ArrayList<String>(4)
        if (keywords.isNotEmpty()) {
            expected += 1
            if (plan.keywords.isNotEmpty()) installed += 1 else degraded += "keyword"
        }
        if (minimumLevel != null) {
            expected += 1
            if (plan.minimumLevel != null) installed += 1 else degraded += "level"
        }
        if (removeAtOnly) {
            expected += 1
            if (plan.removeAtOnly) installed += 1 else degraded += "at-only"
        }
        if (!userRules.isEmpty()) {
            expected += 1
            if (plan.userRules == userRules) installed += 1 else degraded += "author"
        }
        if (semanticJudge != null) {
            expected += 1
            if (plan.semanticEnabled) installed += 1 else degraded += "semantic"
        }
        if (fishPlan?.aiEnabled == true) {
            expected += 1
            // 昵称与正文缺一条仍会按剩下的信号打分，但召回大幅下降，要在分母里留下痕迹。
            if (plan.fish?.aiEnabled == true && accessors.hasMessagePath && accessors.hasAuthorNamePath) installed += 1
            else degraded += "fish"
        }
        if (fishPlan?.promoEnabled == true) {
            expected += 1
            if (plan.fish?.promoEnabled == true && accessors.hasMessagePath) installed += 1
            else degraded += "promo"
        }
        if (degraded.isNotEmpty()) {
            environment.logError(
                "comment_filter_degraded",
                "[BIL] 评论过滤判据缺少可用读取路径: ${degraded.joinToString(",")}"
            )
        }

        environment.reportRuntimeEvidence(ID, FeatureRuntimeStage.ADAPTED)
        val status = if (installed == expected) {
            "success"
        } else {
            "partial:$installed/$expected"
        }
        environment.reportStatus(CHANNEL_STATUS, status)
        if (status == "success") {
            environment.logInfo(
                "comment_filter_ok",
                "[BIL] 评论过滤已安装，hooks=$installed，判据=${plan.describe()}"
            )
        } else {
            environment.logError(
                "comment_filter_partial",
                "[BIL] 评论过滤部分安装，status=$status"
            )
        }
        return FeatureInstallResult.Installed(installed, complete = installed == expected)
    }

    /**
     * getter 层：整批取正文，缓存命中直接给结论，未命中投后台（不阻塞、不联网）。
     * 正文读取与 [readSignals] 同一路径，保证缓存键一致。
     */
    private fun semanticVerdicts(
        source: List<*>,
        accessors: Accessors,
        plan: JudgementPlan
    ): java.util.IdentityHashMap<Any, SemanticVerdict>? {
        if (semanticJudge == null || !plan.semanticEnabled) return null
        return semanticMemo.getOrCompute(source) { computeSemanticVerdicts(source, accessors) }
    }

    private val semanticMemo = SemanticListMemo()
    private val ruleVerdictMemo = ReplyVerdictMemo()
    private val pluginVerdictMemo = PluginCommentVerdictMemo()
    private val fishPeerEcho = fishPlan?.takeIf { it.aiEnabled }?.let { FishPeerEcho() }
    private val fishAccountMetadata = fishPlan?.takeIf { it.aiEnabled }?.let { FishAccountMetadata() }

    @Volatile private var lastFishSnapshots = FishSnapshots(emptyMap(), emptyMap(), emptyMap())

    private fun shouldUseOjinjinNeural(plan: JudgementPlan): Boolean {
        val fish = plan.fish ?: return false
        if (fish.engineMode == OjinjinEngineMode.RULES_ONLY) return false
        return fish.aiEnabled || CommentPageContextTracker.supportsPromoDetection(fish.engineMode)
    }

    private fun fishSnapshots(mode: OjinjinEngineMode): FishSnapshots {
        val videos = fishVideoMetadata?.snapshot.orEmpty()
        val peers = fishPeerEcho?.snapshot.orEmpty()
        val accounts = fishAccountMetadata?.snapshot.orEmpty()
        val neuralGen = ojinjinCoordinator?.generation() ?: 0
        val ruleSuppressed = ojinjinCoordinator?.ruleSuppressed(mode) == true
        val previous = lastFishSnapshots
        if (previous.videos === videos && previous.peers === peers &&
            previous.accounts === accounts && previous.neuralGeneration == neuralGen &&
            previous.builtInRuleSuppressed == ruleSuppressed
        ) return previous
        return FishSnapshots(videos, peers, accounts, neuralGen, ruleSuppressed).also { lastFishSnapshots = it }
    }

    private fun observePeers(response: Any, accessors: Accessors, source: PeerSource?) {
        if (source == null) return
        val engine = fishPeerEcho ?: return
        // 同批先读完整样本，再发布结果。观察失败时继续使用已有评论判据。
        runCatching {
            val byVideo = LinkedHashMap<Long, MutableList<FishPeerEcho.Sample>>()
            source.visitor.visit(response, MOSS_MAX_TEXTS) { reply ->
                val aid = source.video.aid(reply) ?: return@visit
                val id = source.id(reply) ?: return@visit
                val mid = source.mid(reply) ?: return@visit
                val root = source.root(reply, id) ?: return@visit
                byVideo.getOrPut(aid, ::ArrayList) += FishPeerEcho.Sample(id, mid, root, messageOf(reply, accessors))
            }
            byVideo.forEach(engine::observe)
        }
    }

    /** 整个列表按规则判据一次判完（含 AI 账号打分）；与逐条 [shouldRemove] 同一条判定。 */
    private fun ruleVerdicts(
        source: List<*>,
        accessors: Accessors,
        plan: JudgementPlan,
        root: FishRootEcho.Root?,
        videoIdentity: VideoIdentity?,
        peerSource: PeerSource?,
        snapshots: FishSnapshots
    ): java.util.IdentityHashMap<Any, Boolean> {
        val coord = ojinjinCoordinator
        val fish = plan.fish
        var effectiveSnapshots = snapshots
        if (coord != null && fish != null && shouldUseOjinjinNeural(plan) && accessors.hasMessagePath) {
            val items = buildPageItemsFromList(
                source = source,
                accessors = accessors,
                videos = if (fish.aiEnabled) snapshots.videos else emptyMap(),
                fallbackIsTop = if (root != null) false else null
            )
            if (items.isNotEmpty()) {
                coord.prewarmPageBatch(items, fish.engineMode, hostCodeCacheDir, usePageContext = fish.aiEnabled)
                if (!effectiveSnapshots.builtInRuleSuppressed && coord.ruleSuppressed(fish.engineMode)) {
                    effectiveSnapshots = fishSnapshots(fish.engineMode)
                }
            }
        }
        val verdicts = java.util.IdentityHashMap<Any, Boolean>(source.size)
        for (reply in source) {
            if (reply != null) verdicts[reply] = shouldRemove(
                readSignals(reply, accessors, plan, root, videoIdentity, peerSource, effectiveSnapshots), plan
            )
        }
        return verdicts
    }

    /**
     * [owner] 是装着这批回复的消息：它是 `ReplyInfo` 时就是这批回复所在楼的主评论（楼中楼预览、详情页、对话页都是这个形状），
     * 否则（主楼列表、置顶位）没有主评论可对照。正文与昵称在分数落进"差一点"区间时才真的读（[FishRootEcho.Root]）。
     */
    private fun rootEchoOf(owner: Any?, accessors: Accessors): FishRootEcho.Root? {
        if (owner == null || !accessors.hasMessagePath) return null
        if (accessors.content?.declaringClass?.isInstance(owner) != true) return null
        return FishRootEcho.Root(
            readText = { messageOf(owner, accessors).takeIf(String::isNotEmpty) },
            readName = { authorNameOf(owner, accessors) }
        )
    }

    private fun authorNameOf(reply: Any, accessors: Accessors): String? {
        val member = invokeCompatible(accessors.member, reply)
        val primary = (invokeCompatible(accessors.memberName, member) as? String)?.takeIf(String::isNotBlank)
        if (primary != null) return primary
        val memberV2Basic = invokeCompatible(accessors.memberV2Basic, invokeCompatible(accessors.memberV2, reply))
        return (invokeCompatible(accessors.memberV2Name, memberV2Basic) as? String)?.takeIf(String::isNotBlank)
    }

    private fun computeSemanticVerdicts(
        source: List<*>,
        accessors: Accessors
    ): java.util.IdentityHashMap<Any, SemanticVerdict>? {
        val judge = semanticJudge ?: return null
        val replies = source.filterNotNull()
        if (replies.isEmpty()) return null
        val texts = replies.map { messageOf(it, accessors) }
        val verdicts = judge.evaluate(texts, SemanticMode.PREFETCH, onReport = reportTo("comment-getter"))
        return java.util.IdentityHashMap<Any, SemanticVerdict>(replies.size).apply {
            replies.forEachIndexed { index, reply -> put(reply, verdicts[index]) }
        }
    }

    private fun messageOf(reply: Any, accessors: Accessors): String {
        val content = invokeCompatible(accessors.content, reply)
        return invokeCompatible(accessors.message, content)?.toString()?.trim().orEmpty()
    }

    /** 观察原始 Java 评论响应，共用跨账号采样、语义预判与 OjinjinNet 批推理入口。 */
    private fun installMossPrefetch(
        environment: HookEnvironment, accessors: Accessors, plan: JudgementPlan, peerSource: PeerSource?
    ) {
        val judge = semanticJudge?.takeIf { plan.semanticEnabled }
        val fish = plan.fish
        val ojinjinMode = fish?.engineMode?.takeIf { shouldUseOjinjinNeural(plan) }
        val coord = ojinjinCoordinator?.takeIf { ojinjinMode != null }
        val replyInfoClass = accessors.content?.declaringClass ?: return
        val loader = replyInfoClass.classLoader ?: return
        val packageName = replyInfoClass.name.substringBeforeLast('.')
        val moss = KavaMemberLookup.classOrNull(loader, "$packageName.ReplyMoss") ?: run {
            environment.logInfo("comment_filter_moss_missing", "[BIL] 评论过滤：未找到 Java 评论响应入口")
            return
        }
        val handlerClass = KavaMemberLookup.classOrNull(loader, MOSS_HANDLER_CLASS)
        val readers = ConcurrentHashMap<Class<*>, List<Method>>()
        val pageVisitor = if (coord != null) ProtobufReplyTreeVisitor(replyInfoClass) else null
        fun observe(response: Any) {
            observePeers(response, accessors, peerSource)
            if (judge == null && coord == null) return
            // 收正文与页级零 PII 上下文必须走原始读取：这里的列表 getter 正是本安装器挂钩的那些，
            // 嵌套调用会让 after 回调抢先以 PREFETCH 认领全部 key，observe 自己的 WAIT 拿到空
            // claimedKeys 直接返回全 UNKNOWN，"首屏等待"永远空转。与 prewarmSemantic 同口径。
            val pageItems = if (coord != null && ojinjinMode != null && pageVisitor != null) {
                collectReplyPageItems(response, pageVisitor, accessors, fishVideoMetadata?.snapshot.orEmpty())
            } else {
                null
            }
            if (judge != null) {
                val texts = pageItems?.asSequence()?.map { it.text }?.distinct()?.toList()
                    ?: KotlinMossChannel.raw { collectReplyTexts(response, replyInfoClass, accessors, readers) }
                if (texts.isNotEmpty()) {
                    val mode = if (judge.waitFirstScreen && !isMainThread()) SemanticMode.WAIT else SemanticMode.PREFETCH
                    judge.evaluate(texts, mode, onReport = reportTo("comment-moss"))
                }
            }
            if (coord != null && ojinjinMode != null && !pageItems.isNullOrEmpty()) {
                coord.prewarmPageBatch(
                    pageItems,
                    ojinjinMode,
                    hostCodeCacheDir,
                    awaitActiveModel = !isMainThread(),
                    usePageContext = fish.aiEnabled
                ) { tag, msg ->
                    environment.logInfo(tag, msg)
                }
            }
        }
        var hooks = 0
        PREFETCH_RPCS.forEach { rpc ->
            if (handlerClass != null) {
                KavaMemberLookup.declaredMethods(moss, makeAccessible = true) {
                    !it.isStatic && it.name == rpc && it.parameterCount == 2 &&
                        it.parameterTypes[1] == handlerClass && it.returnType == Void.TYPE
                }.singleOrNull()?.let { method ->
                    runCatching {
                        environment.registrar.exact("comment.semantic.async.$rpc", method.declaringClass,
                            method.name, *method.parameterTypes) {
                            before {
                                val delegate = args.getOrNull(1) ?: return@before
                                // 模块自己发起的请求（回复拓扑翻页等）不属于正在展示的评论样本。
                                if (isModuleOwnedHandler(delegate)) return@before
                                MossResponseHandlerProxy.wrap(handlerClass, delegate) { response -> observe(response) }
                                    ?.let { args[1] = it }
                            }
                        }
                        hooks += 1
                    }
                }
            }
            val syncName = "execute" + rpc.replaceFirstChar(Char::uppercaseChar)
            KavaMemberLookup.declaredMethods(moss, makeAccessible = true) {
                !it.isStatic && it.name == syncName && it.parameterCount == 1
            }.singleOrNull()?.let { method ->
                runCatching {
                    environment.registrar.exact("comment.semantic.sync.$rpc", method.declaringClass,
                        method.name, *method.parameterTypes) {
                        after {
                            if (hasThrowable) return@after
                            result?.let { observe(it) }
                        }
                    }
                    hooks += 1
                }
            }
        }
        environment.logInfo("comment_filter_moss", "[BIL] 评论过滤：Java 响应观察边界 $hooks 个")
    }

    /**
     * KMP 评论页（`kntr.common.comment.page`，9.14.0 的 `PresetListPageRepo` / `PresetDetailPageRepo`）
     * 直接调 `KReplyMoss.mainList/detailList`，拿到的是 Kotlin 数据类，上面的 Java getter 过滤碰不到。
     * 这里经 [KotlinMossChannel] 往返到 Java `MainListReply` 等，用 [ProtobufReplyTreeRewriter] 删评论
     * （主楼、子回复预览、置顶位），判据与 getter 层完全相同；智能过滤在回调里按"首屏等待"设置判定。
     */
    private fun installKotlinChannel(
        environment: HookEnvironment,
        accessors: Accessors,
        plan: JudgementPlan,
        videoIdentity: VideoIdentity?,
        peerSource: PeerSource?
    ) {
        // 装不上要留下原因，否则末尾那句"N 个"读起来像"不适用"，而不是"类没找到"（按 RPC 有界）。
        fun skip(reason: String) {
            environment.logInfo("comment_filter_kmoss_skip", "[BIL] 评论过滤新通道未接入: $reason")
        }
        val replyInfoClass = accessors.content?.declaringClass ?: return skip("no-reply-info")
        val loader = replyInfoClass.classLoader ?: return skip("no-class-loader")
        val packageName = replyInfoClass.name.substringBeforeLast('.')
        val rewriter = kotlinRewriter(replyInfoClass, "mainList")
        val singleRewriter = kotlinRewriter(replyInfoClass, "replyInfo")
        val readers = ConcurrentHashMap<Class<*>, List<Method>>()
        val pageVisitor = if (ojinjinCoordinator != null) ProtobufReplyTreeVisitor(replyInfoClass) else null
        fun transformFor(rpcRewriter: ProtobufReplyTreeRewriter): (Any) -> KotlinMossResponseHandlerProxy.ConfirmedReply = { javaReply ->
            observePeers(javaReply, accessors, peerSource)
            val needsSemanticPrewarm = semanticJudge != null && plan.semanticEnabled
            val needsNeuralPrewarm = ojinjinCoordinator != null && shouldUseOjinjinNeural(plan)
            // 神经分类器需要完整页级上下文（时间、楼层结构、视频标题、同页群组）；同开语义预热时共用正文列表，仅遍历一次树。
            val pageItems = if (needsNeuralPrewarm && pageVisitor != null) {
                collectReplyPageItems(javaReply, pageVisitor, accessors, fishVideoMetadata?.snapshot.orEmpty())
            } else {
                null
            }
            val sharedTexts = if (needsSemanticPrewarm && pageItems != null) {
                pageItems.asSequence().map { it.text }.distinct().toList()
            } else {
                null
            }
            if (needsSemanticPrewarm) prewarmSemantic(javaReply, replyInfoClass, accessors, plan, readers, sharedTexts)
            if (needsNeuralPrewarm && pageVisitor != null) {
                prewarmOjinjinNeural(environment, javaReply, pageVisitor, accessors, plan, pageItems)
            }
            val snapshots = plan.fish?.let { fishSnapshots(it.engineMode) }
            val result = rpcRewriter.rewrite(javaReply) { replies, owner ->
                kotlinDecide(environment, replies, accessors, plan, owner, videoIdentity, peerSource, snapshots)
            }
            KotlinMossResponseHandlerProxy.ConfirmedReply(result.message) {
                if (result.removed > 0) environment.reportRuntimeEvidence(ID, FeatureRuntimeStage.APPLIED, result.removed)
            }
        }
        val wireSurface = KmpGrpcWireAdapter.resolve(loader, kmpGrpcWireEngine)
        var wireHooks = 0
        val wireActiveByRpc = HashMap<String, java.util.concurrent.atomic.AtomicBoolean>(KMOSS_RPCS.size)
        KMOSS_RPCS.forEach { (rpc, replyName) ->
            val replyClass = KavaMemberLookup.classOrNull(loader, "$packageName.$replyName")
                ?: return@forEach skip("no-reply-class:$rpc")
            val rpcRewriter = if (rpc == "replyInfo") singleRewriter else rewriter
            val wireActive = java.util.concurrent.atomic.AtomicBoolean(false)
            wireActiveByRpc[rpc] = wireActive
            val installed = if (wireSurface != null) {
                KmpGrpcWireChannel.install(
                    environment = environment,
                    surface = wireSurface,
                    javaMossClassName = "$packageName.ReplyMoss",
                    rpc = rpc,
                    javaReplyClass = replyClass,
                    what = "评论过滤",
                    logKey = KMOSS_LOG_KEY,
                    wireActive = wireActive,
                    confirmedTransform = transformFor(rpcRewriter)
                ) { it }
            } else {
                KmpGrpcWireChannel.installOrDefer(
                    environment = environment,
                    surface = null,
                    javaMossClassName = "$packageName.ReplyMoss",
                    rpc = rpc,
                    javaReplyClass = replyClass,
                    what = "评论过滤",
                    logKey = KMOSS_LOG_KEY,
                    wireActive = wireActive,
                    confirmedTransform = transformFor(rpcRewriter)
                ) { it }
            }
            if (installed) wireHooks += 1
        }
        if (wireHooks > 0 && wireHooks == wireActiveByRpc.size) {
            environment.logInfo("comment_filter_kmoss", "[BIL] 评论过滤：线格式通道 $wireHooks 个")
            return
        }
        val members = KotlinMossChannel.prepare(environment, loader, "评论过滤", KMOSS_LOG_KEY) ?: return skip("no-bridge")
        var hooks = 0
        KMOSS_RPCS.forEach { (rpc, replyName) ->
            val wireActive = wireActiveByRpc[rpc] ?: return@forEach
            if (wireActive.get()) return@forEach
            val replyClass = KavaMemberLookup.classOrNull(loader, "$packageName.$replyName")
                ?: return@forEach skip("no-reply-class:$rpc")
            val rpcRewriter = if (rpc == "replyInfo") singleRewriter else rewriter
            val installed = KotlinMossChannel.install(
                environment, loader, members,
                javaMossClassName = "$packageName.ReplyMoss",
                rpc = rpc,
                javaReplyClass = replyClass,
                hookId = "comment.filter.kmoss.$rpc",
                what = "评论过滤",
                logKey = KMOSS_LOG_KEY,
                shareUnchangedReply = true,
                supersededBy = wireActive,
                confirmedTransform = transformFor(rpcRewriter)
            ) { it }
            if (installed) hooks += 1
        }
        environment.logInfo("comment_filter_kmoss", "[BIL] 评论过滤：线格式通道 $wireHooks 个，Kotlin 新通道 $hooks 个")
    }

    /**
     * 整份响应的正文一次性送判（与 Java 链路的提前判定层同一批口径），回调在后台线程且开了"首屏等待"时在这里等；
     * 之后 [kotlinDecide] 按层只查缓存，不会每层各发一次阻塞请求。
     */
    private fun prewarmSemantic(
        javaReply: Any,
        replyInfoClass: Class<*>,
        accessors: Accessors,
        plan: JudgementPlan,
        readers: ConcurrentHashMap<Class<*>, List<Method>>,
        precollectedTexts: List<String>? = null
    ) {
        val judge = semanticJudge?.takeIf { plan.semanticEnabled } ?: return
        val texts = precollectedTexts
            ?: KotlinMossChannel.raw { collectReplyTexts(javaReply, replyInfoClass, accessors, readers) }
        if (texts.isEmpty()) return
        val mode = if (judge.waitFirstScreen && !isMainThread()) SemanticMode.WAIT else SemanticMode.PREFETCH
        judge.evaluate(texts, mode, onReport = reportTo("comment-kmoss"))
    }

    private fun prewarmOjinjinNeural(
        environment: HookEnvironment,
        javaReply: Any,
        pageVisitor: ProtobufReplyTreeVisitor,
        accessors: Accessors,
        plan: JudgementPlan,
        precollectedItems: List<PluginCommentPageItem>? = null
    ) {
        val coord = ojinjinCoordinator ?: return
        val fish = plan.fish ?: return
        if (!shouldUseOjinjinNeural(plan)) return
        val items = precollectedItems
            ?: collectReplyPageItems(javaReply, pageVisitor, accessors, fishVideoMetadata?.snapshot.orEmpty())
        if (items.isEmpty()) return
        coord.prewarmPageBatch(
            items,
            fish.engineMode,
            hostCodeCacheDir,
            awaitActiveModel = !isMainThread(),
            usePageContext = fish.aiEnabled
        ) { tag, msg ->
            environment.logInfo(tag, msg)
        }
    }

    /** 同一层的一批评论 → 要删的那些（按引用）。在 moss 回调里，可能是后台线程。 */
    private fun kotlinDecide(
        environment: HookEnvironment,
        replies: List<Any>,
        accessors: Accessors,
        plan: JudgementPlan,
        owner: Any?,
        videoIdentity: VideoIdentity?,
        peerSource: PeerSource?,
        snapshots: FishSnapshots?
    ): Set<Any> {
        environment.reportRuntimeEvidence(ID, FeatureRuntimeStage.OBSERVED)
        val judge = semanticJudge?.takeIf { plan.semanticEnabled }
        // 整份响应已在 [prewarmSemantic] 里判过，这里只取缓存结论（未命中投后台，不阻塞）。
        val semantic = judge?.evaluate(replies.map { reply -> messageOf(reply, accessors) }, SemanticMode.PREFETCH)
        val root = if (plan.fish?.aiEnabled == true) rootEchoOf(owner, accessors) else null
        val checkPlugin = pluginPipeline != null && pluginPipeline.hasContentFilters()
        val drop = java.util.Collections.newSetFromMap(java.util.IdentityHashMap<Any, Boolean>())
        replies.forEachIndexed { index, reply ->
            if (semantic?.getOrNull(index) == SemanticVerdict.BLOCK ||
                shouldRemove(readSignals(reply, accessors, plan, root, videoIdentity, peerSource, snapshots), plan) ||
                (checkPlugin && shouldDropByPlugin(reply, accessors, isPinned = false))
            ) drop += reply
        }
        return drop
    }

    /** 回调是本模块创建的动态代理（`Proxy` 的调用处理器由模块类加载器加载）。 */
    private fun isModuleOwnedHandler(handler: Any): Boolean = runCatching {
        java.lang.reflect.Proxy.isProxyClass(handler.javaClass) &&
            java.lang.reflect.Proxy.getInvocationHandler(handler).javaClass.classLoader ==
            classOf<CommentFilterFeatureInstaller>().classLoader
    }.getOrDefault(false)

    /** 一层反射：响应对象上所有返回 ReplyInfo 或 List<ReplyInfo> 的 getter，外加每条 ReplyInfo 的子回复。 */
    private fun collectReplyTexts(
        response: Any,
        replyInfoClass: Class<*>,
        accessors: Accessors,
        readers: ConcurrentHashMap<Class<*>, List<Method>>
    ): List<String> {
        fun gettersOf(type: Class<*>): List<Method> = readers.getOrPut(type) {
            type.methods.filter { method ->
                !method.isStatic && method.parameterCount == 0 && method.name.startsWith("get") &&
                    (method.returnType == replyInfoClass || method.returnType isSubclassOf classOf<List<*>>())
            }
        }
        // 预先过滤一次子回复列表 getter，避免递归访问每条 ReplyInfo 时重复 filter 分配列表。
        val replyListGetters = gettersOf(replyInfoClass).filter { it.returnType isSubclassOf classOf<List<*>>() }
        val out = LinkedHashSet<String>()
        fun addReply(reply: Any?, depth: Int) {
            if (reply == null || !replyInfoClass.isInstance(reply) || out.size >= MOSS_MAX_TEXTS) return
            messageOf(reply, accessors).takeIf(String::isNotEmpty)?.let(out::add)
            if (depth > 0) return
            for (index in replyListGetters.indices) {
                (runCatching { replyListGetters[index].invoke(reply) }.getOrNull() as? List<*>)?.forEach {
                    addReply(it, depth + 1)
                }
            }
        }
        gettersOf(response.javaClass).forEach { getter ->
            when (val value = runCatching { getter.invoke(response) }.getOrNull()) {
                is List<*> -> value.forEach { addReply(it, 0) }
                else -> addReply(value, 0)
            }
        }
        return out.toList()
    }

    /** 复用 [ProtobufReplyTreeVisitor] 按精确 `List<ReplyInfo>` / `has<Single>` 形状采集零 PII 页级上下文，覆盖全部评论响应家族且不触发无关列表 getter。 */
    private fun collectReplyPageItems(
        response: Any,
        visitor: ProtobufReplyTreeVisitor,
        accessors: Accessors,
        videos: Map<Long, FishRootEcho.Video>
    ): List<PluginCommentPageItem> {
        val meta = accessors.pageMeta
        val out = ArrayList<PluginCommentPageItem>(32)
        val seenIds = HashSet<Long>(32)
        val seenRefs = java.util.Collections.newSetFromMap(java.util.IdentityHashMap<Any, Boolean>())
        visitor.visit(response, MOSS_MAX_TEXTS) { reply ->
            if (out.size >= MOSS_MAX_TEXTS || !seenRefs.add(reply)) return@visit
            val replyId = meta?.replyId(reply)
            if (replyId != null && !seenIds.add(replyId)) return@visit
            val text = messageOf(reply, accessors)
            if (text.isNotEmpty()) {
                out += buildPageItem(reply, text, meta, videos, fallbackIsTop = null)
            }
        }
        return out
    }

    private fun buildPageItemsFromList(
        source: List<*>,
        accessors: Accessors,
        videos: Map<Long, FishRootEcho.Video>,
        fallbackIsTop: Boolean?
    ): List<PluginCommentPageItem> {
        val meta = accessors.pageMeta
        val out = ArrayList<PluginCommentPageItem>(minOf(source.size, MOSS_MAX_TEXTS))
        for (reply in source) {
            if (out.size >= MOSS_MAX_TEXTS) break
            if (reply == null) continue
            val text = messageOf(reply, accessors)
            if (text.isEmpty()) continue
            out += buildPageItem(reply, text, meta, videos, fallbackIsTop)
        }
        return out
    }

    private fun buildPageItem(
        reply: Any,
        text: String,
        meta: PageMetaAccessors?,
        videos: Map<Long, FishRootEcho.Video>,
        fallbackIsTop: Boolean?
    ): PluginCommentPageItem {
        val videoId = meta?.videoId(reply)
        val videoTitle = meta?.videoAid(reply)?.let(videos::get)?.title?.takeIf(String::isNotBlank)
        return PluginCommentPageItem(
            text = text,
            postedEpochSec = meta?.postedEpochSec(reply),
            isTop = meta?.isTop(reply, fallbackIsTop),
            replyCount = meta?.replyCount(reply),
            videoTitle = videoTitle,
            videoId = videoId
        )
    }

    private fun reportTo(source: String): ((SemanticBatchReport, List<String>, List<SemanticVerdict>) -> Unit)? {
        val dir = semanticLogDir ?: return null
        return { report, texts, verdicts ->
            val blocked = texts.indices.filter { verdicts[it] == SemanticVerdict.BLOCK }
                .joinToString(" | ") { texts[it].take(24) }
            SemanticDebugLog.append(
                dir,
                "${System.currentTimeMillis()} $source thread=${Thread.currentThread().name} total=${report.total} " +
                    "requested=${report.requested} blocked=${report.blocked} ms=${report.elapsedMs} " +
                    "outcome=${report.outcome}${report.extras()} :: $blocked"
            )
        }
    }

    /** 只读当前启用判据真正需要的字段；未启用的判据一次反射都不做。 */
    private fun readSignals(
        reply: Any,
        accessors: Accessors,
        plan: JudgementPlan,
        root: FishRootEcho.Root? = null,
        videoIdentity: VideoIdentity? = null,
        peerSource: PeerSource? = null,
        snapshots: FishSnapshots? = null
    ): Signals {
        val needContent = plan.needsMessage || plan.removeAtOnly
        val content = if (needContent) invokeCompatible(accessors.content, reply) else null
        val message = if (plan.needsMessage) {
            invokeCompatible(accessors.message, content)?.toString()
        } else {
            null
        }
        val atNames = if (plan.removeAtOnly) readAtNames(content, accessors) else null

        var level: Int? = null
        var authorName: String? = null
        var authorMid: Long? = null
        val fish = plan.fish
        val needFishAi = fish?.aiEnabled == true
        val needAuthorName = !plan.userRules.isEmpty() || needFishAi || fish?.whitelist?.names?.isNotEmpty() == true
        val needAuthorMid = !plan.userRules.isEmpty() || fish?.whitelist?.mids?.isNotEmpty() == true
        val needAuthor = needAuthorName || needAuthorMid
        if (plan.minimumLevel != null || needFishAi || needAuthor) {
            val member = invokeCompatible(accessors.member, reply)
            var memberV2Resolved = false
            var memberV2Basic: Any? = null
            fun lazyMemberV2Basic(): Any? {
                if (!memberV2Resolved) {
                    memberV2Resolved = true
                    val memberV2 = invokeCompatible(accessors.memberV2, reply)
                    memberV2Basic = invokeCompatible(accessors.memberV2Basic, memberV2)
                }
                return memberV2Basic
            }
            if (plan.minimumLevel != null || needFishAi) {
                level = (invokeCompatible(accessors.level, member) as? Number)?.toInt()
                    ?: (invokeCompatible(accessors.memberV2Level, lazyMemberV2Basic()) as? Number)
                        ?.toInt()
            }
            if (needAuthorName) {
                authorName = (invokeCompatible(accessors.memberName, member) as? String)
                    ?.takeIf(String::isNotBlank)
                    ?: (invokeCompatible(accessors.memberV2Name, lazyMemberV2Basic()) as? String)
                        ?.takeIf(String::isNotBlank)
            }
            // 成员 UID 仅供既有作者规则和白名单使用，账号资料从评分回调按需读取。
            if (needAuthorMid) {
                authorMid = (invokeCompatible(accessors.memberMid, member) as? Number)?.toLong()
                    ?.takeIf { it > 0L }
                    ?: (invokeCompatible(accessors.memberV2Mid, lazyMemberV2Basic()) as? Number)
                        ?.toLong()
                        ?.takeIf { it > 0L }
            }
        }
        val ruleSuppressed = snapshots?.builtInRuleSuppressed == true ||
            (snapshots == null && fish != null && ojinjinCoordinator?.ruleSuppressed(fish.engineMode) == true)
        val prediction = if (ruleSuppressed && fish != null && !message.isNullOrBlank()) {
            val videoId = if (needFishAi) {
                accessors.pageMeta?.videoId(reply) ?: videoIdentity?.aid(reply)?.let { "1:$it" }
            } else {
                null
            }
            ojinjinCoordinator?.lookupCached(message.trim(), fish.engineMode, videoId)
        } else {
            null
        }
        return Signals(
            message = message,
            level = level,
            atNames = atNames,
            authorName = authorName,
            authorMid = authorMid,
            root = root,
            video = if (needFishAi && videoIdentity != null && snapshots?.videos?.isNotEmpty() == true) {
                { videoIdentity.aid(reply)?.let(snapshots.videos::get) }
            } else null,
            extra = if (needFishAi && snapshots != null && (snapshots.peers.isNotEmpty() || snapshots.accounts.isNotEmpty())) {
                {
                    val peers = if (peerSource != null && snapshots.peers.isNotEmpty()) {
                        videoIdentity?.aid(reply)?.let(snapshots.peers::get)
                    } else null
                    val accountPoints = if (snapshots.accounts.isNotEmpty()) {
                        val mid = (invokeCompatible(accessors.replyMid, reply) as? Long)?.takeIf { it > 0L }
                            ?: authorMid ?: memberMidOf(reply, accessors)
                        mid?.let(snapshots.accounts::get) ?: 0
                    } else 0
                    val peerPoints = if (peers != null) peerSource?.id(reply)?.let(peers::get) ?: 0 else 0
                    FishScorePolicy.Evidence(peerPoints, accountPoints)
                }
            } else null,
            neural = prediction?.score,
            fusionWeights = prediction?.weights,
            builtInRuleSuppressed = ruleSuppressed
        )
    }

    private fun shouldDropByPlugin(reply: Any, accessors: Accessors, isPinned: Boolean): Boolean {
        val pipeline = pluginPipeline ?: return false
        if (!pipeline.hasContentFilters()) return false
        return pipeline.shouldDropComment(HostCommentView(reply, accessors, isPinned, this))
    }

    private fun authorLevelOf(reply: Any, accessors: Accessors): Int? {
        val member = invokeCompatible(accessors.member, reply)
        val direct = (invokeCompatible(accessors.level, member) as? Number)?.toInt()
        if (direct != null) return direct
        val basic = invokeCompatible(accessors.memberV2Basic, invokeCompatible(accessors.memberV2, reply))
        return (invokeCompatible(accessors.memberV2Level, basic) as? Number)?.toInt()
    }

    private fun memberMidOf(reply: Any, accessors: Accessors): Long? {
        val member = invokeCompatible(accessors.member, reply)
        val mid = (invokeCompatible(accessors.memberMid, member) as? Number)?.toLong()?.takeIf { it > 0L }
        if (mid != null) return mid
        val basic = invokeCompatible(accessors.memberV2Basic, invokeCompatible(accessors.memberV2, reply))
        return (invokeCompatible(accessors.memberV2Mid, basic) as? Number)?.toLong()?.takeIf { it > 0L }
    }

    /** 先读计数：没有 @ 的评论（绝大多数）连 Map 视图都不会构造。 */
    private fun readAtNames(content: Any?, accessors: Accessors): Set<String>? {
        content ?: return null
        val count = (invokeCompatible(accessors.atNameCount, content) as? Number)?.toInt()
            ?: return null
        if (count <= 0) return emptySet()
        val map = invokeCompatible(accessors.atNameMap, content) as? Map<*, *> ?: return null
        return map.keys.asSequence()
            .filterIsInstance<String>()
            .filter(String::isNotBlank)
            .toCollection(linkedSetOf())
    }

    private fun invokeCompatible(method: Method?, target: Any?): Any? {
        if (method == null || target == null || !method.declaringClass.isInstance(target)) {
            return null
        }
        return runCatching { method.invoke(target) }.getOrNull()
    }

    private fun resolve(
        environment: HookEnvironment,
        suffix: String,
        point: VersionAdapter.HookPoint
    ): Method? = environment.hookPoints.resolveAdapted(
        "comment.filter.resolve.$suffix",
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
            "comment_filter_missing",
            "[BIL] 评论过滤适配不完整: $reason"
        )
        return FeatureInstallResult.Skipped(reason)
    }

    internal data class Signals(
        val message: String? = null,
        val level: Int? = null,
        /** null = 本次没读 @ 名单（判据未启用或读取失败），不能当成"没有 @"。 */
        val atNames: Set<String>? = null,
        val authorName: String? = null,
        val authorMid: Long? = null,
        /** 这条评论所在楼的主评论（只有楼中楼、且启用了 AI 账号判据时才有）。 */
        val root: FishRootEcho.Root? = null,
        /** 只有原有分数接近阈值时才读取评论对象的类型和 ID。 */
        val video: (() -> FishRootEcho.Video?)? = null,
        val extra: (() -> FishScorePolicy.Evidence)? = null,
        val neural: OjinjinNeuralScore? = null,
        val fusionWeights: OjinjinFusionWeights? = null,
        val builtInRuleSuppressed: Boolean = false
    )

    /** 安装期定型的判据集合；热路径只读它，不再回头判断适配是否完整。 */
    internal data class JudgementPlan(
        val keywords: Set<String>,
        val minimumLevel: Int?,
        val removeAtOnly: Boolean,
        val userRules: AuthorRuleSet,
        /** 智能过滤：语义结论由 getter 层单独读正文取得，不走 [needsMessage]。 */
        val semanticEnabled: Boolean = false,
        /** 屏蔽 AI 评论与回复：null = 未启用，或读取路径 / 白名单保护不可用。 */
        val fish: FishScorePolicy.Plan? = null,
        val pluginEnabled: Boolean = false
    ) {
        val needsMessage: Boolean
            get() = keywords.isNotEmpty() || removeAtOnly || fish != null

        val hasAnyJudgement: Boolean
            get() = keywords.isNotEmpty() || minimumLevel != null || removeAtOnly ||
                !userRules.isEmpty() || semanticEnabled || fish != null || pluginEnabled

        fun describe(): String = buildList {
            if (keywords.isNotEmpty()) add("keyword=${keywords.size}")
            minimumLevel?.let { add("level>=$it") }
            if (removeAtOnly) add("at-only")
            if (!userRules.isEmpty()) {
                add("author=${userRules.mids.size}uid+${userRules.names.size}name")
            }
            if (semanticEnabled) add("semantic")
            fish?.let { add(it.describe()) }
            if (pluginEnabled) add("plugin")
        }.joinToString("/")
    }

    private class HostCommentView(
        private val reply: Any,
        private val accessors: Accessors,
        override val isPinned: Boolean,
        private val owner: CommentFilterFeatureInstaller
    ) : CommentView {
        private val content by lazy(LazyThreadSafetyMode.NONE) {
            owner.invokeCompatible(accessors.content, reply)
        }
        private val member by lazy(LazyThreadSafetyMode.NONE) {
            owner.invokeCompatible(accessors.member, reply)
        }
        private val memberV2Basic by lazy(LazyThreadSafetyMode.NONE) {
            owner.invokeCompatible(accessors.memberV2Basic, owner.invokeCompatible(accessors.memberV2, reply))
        }
        override val commentId: Long by lazy(LazyThreadSafetyMode.NONE) {
            (owner.invokeCompatible(accessors.replyId, reply) as? Number)?.toLong() ?: 0L
        }
        override val authorName: String by lazy(LazyThreadSafetyMode.NONE) {
            (owner.invokeCompatible(accessors.memberName, member) as? String)?.takeIf(String::isNotBlank)
                ?: (owner.invokeCompatible(accessors.memberV2Name, memberV2Basic) as? String)?.takeIf(String::isNotBlank)
                ?: ""
        }
        override val authorId: Long by lazy(LazyThreadSafetyMode.NONE) {
            (owner.invokeCompatible(accessors.replyMid, reply) as? Number)?.toLong()?.takeIf { it > 0L }
                ?: (owner.invokeCompatible(accessors.memberMid, member) as? Number)?.toLong()?.takeIf { it > 0L }
                ?: (owner.invokeCompatible(accessors.memberV2Mid, memberV2Basic) as? Number)?.toLong()?.takeIf { it > 0L }
                ?: 0L
        }
        override val authorLevel: Int by lazy(LazyThreadSafetyMode.NONE) {
            (owner.invokeCompatible(accessors.level, member) as? Number)?.toInt()
                ?: (owner.invokeCompatible(accessors.memberV2Level, memberV2Basic) as? Number)?.toInt()
                ?: 0
        }
        override val message: String by lazy(LazyThreadSafetyMode.NONE) {
            owner.invokeCompatible(accessors.message, content)?.toString()?.trim().orEmpty()
        }
        override val hasImage: Boolean by lazy(LazyThreadSafetyMode.NONE) {
            val container = content ?: return@lazy false
            ((owner.invokeCompatible(accessors.picturesCount, container) as? Number)?.toInt() ?: 0) > 0
        }
    }

    /** 按 `(列表引用, 列表长度, 插件过滤管道修订令牌)` 缓存评论插件结论，消除滚动 getter 重复跑插件过滤。 */
    private class PluginCommentVerdictMemo {
        private class Entry(
            val source: List<*>,
            val size: Int,
            val revision: Any,
            val verdicts: java.util.IdentityHashMap<Any, Boolean>
        )

        private val entries = ArrayDeque<Entry>(CAPACITY)

        @Synchronized
        fun forList(source: List<*>, revision: Any): java.util.IdentityHashMap<Any, Boolean> {
            entries.firstOrNull { it.source === source && it.size == source.size && it.revision === revision }
                ?.let { return it.verdicts }
            entries.removeAll { it.source === source }
            if (entries.size >= CAPACITY) entries.removeFirst()
            val map = java.util.IdentityHashMap<Any, Boolean>(source.size)
            entries.addLast(Entry(source, source.size, revision, map))
            return map
        }

        private companion object {
            const val CAPACITY = 6
        }
    }

    private class VideoIdentity(private val type: Method, private val oid: Method) {
        fun aid(reply: Any): Long? {
            if (!type.declaringClass.isInstance(reply)) return null
            return runCatching {
                if (type.invoke(reply) != VIDEO_REPLY_TYPE) null else (oid.invoke(reply) as Long).takeIf { it > 0L }
            }.getOrNull()
        }

        companion object {
            private const val VIDEO_REPLY_TYPE = 1L

            fun resolve(reply: Class<*>): VideoIdentity? {
                val type = KavaMemberLookup.methodOrNull(reply, "getType")
                    ?.takeIf { !it.isStatic && it.returnType == classOf<Long>() } ?: return null
                val oid = KavaMemberLookup.methodOrNull(reply, "getOid")
                    ?.takeIf { !it.isStatic && it.returnType == classOf<Long>() } ?: return null
                return VideoIdentity(type, oid)
            }
        }
    }

    private class PeerSource(
        reply: Class<*>,
        val video: VideoIdentity,
        private val id: Method,
        private val mid: Method,
        private val root: Method,
        private val parent: Method
    ) {
        val visitor = ProtobufReplyTreeVisitor(reply)

        fun id(reply: Any): Long? = read(id, reply)?.takeIf { it > 0L }
        fun mid(reply: Any): Long? = read(mid, reply)?.takeIf { it > 0L }
        fun root(reply: Any, replyId: Long): Long? {
            val rootId = read(root, reply) ?: return null
            if (rootId > 0L) return rootId
            return replyId.takeIf { rootId == 0L && read(parent, reply) == 0L }
        }

        private fun read(method: Method, reply: Any): Long? =
            if (method.declaringClass.isInstance(reply)) runCatching { method.invoke(reply) as? Long }.getOrNull() else null

        companion object {
            fun resolve(reply: Class<*>, video: VideoIdentity, mid: Method?): PeerSource? {
                fun getter(name: String) = KavaMemberLookup.methodOrNull(reply, name)
                    ?.takeIf { !it.isStatic && it.returnType == classOf<Long>() }
                return PeerSource(
                    reply, video, getter("getId") ?: return null, mid ?: return null,
                    getter("getRoot") ?: return null, getter("getParent") ?: return null
                )
            }
        }
    }

    private class PageMetaAccessors(
        private val id: Method?,
        private val ctime: Method?,
        private val root: Method?,
        private val parent: Method?,
        private val count: Method?,
        private val type: Method?,
        private val oid: Method?
    ) {
        fun replyId(reply: Any): Long? = readLong(id, reply)?.takeIf { it > 0L }

        fun postedEpochSec(reply: Any): Long? = readLong(ctime, reply)?.takeIf { it > MIN_VALID_EPOCH_SEC }

        fun isTop(reply: Any, fallback: Boolean?): Boolean? {
            if (root == null && parent == null) return fallback
            val rootId = readLong(root, reply)
            val parentId = readLong(parent, reply)
            if (rootId == null && parentId == null) return fallback
            return (rootId ?: 0L) == 0L && (parentId ?: 0L) == 0L
        }

        fun replyCount(reply: Any): Int? =
            readLong(count, reply)?.takeIf { it >= 0L }?.coerceAtMost(Int.MAX_VALUE.toLong())?.toInt()

        fun videoAid(reply: Any): Long? {
            if (readLong(type, reply) != VIDEO_REPLY_TYPE) return null
            return readLong(oid, reply)?.takeIf { it > 0L }
        }

        fun videoId(reply: Any): String? {
            val replyOid = readLong(oid, reply)?.takeIf { it > 0L } ?: return null
            val replyType = readLong(type, reply) ?: return null
            return "$replyType:$replyOid"
        }

        private fun readLong(method: Method?, target: Any): Long? {
            if (method == null || !method.declaringClass.isInstance(target)) return null
            return (runCatching { method.invoke(target) }.getOrNull() as? Number)?.toLong()
        }

        companion object {
            private const val VIDEO_REPLY_TYPE = 1L
            private const val MIN_VALID_EPOCH_SEC = 1_000_000_000L

            fun resolve(reply: Class<*>): PageMetaAccessors? {
                fun numGetter(name: String): Method? = KavaMemberLookup.methodOrNull(reply, name)?.takeIf {
                    !it.isStatic && (
                        it.returnType == Long::class.javaPrimitiveType ||
                            it.returnType == Long::class.javaObjectType ||
                            it.returnType == Int::class.javaPrimitiveType ||
                            it.returnType == Int::class.javaObjectType
                        )
                }
                val id = numGetter("getId")
                val ctime = numGetter("getCtime")
                val root = numGetter("getRoot")
                val parent = numGetter("getParent")
                val count = numGetter("getCount") ?: numGetter("getRcount")
                val type = numGetter("getType")
                val oid = numGetter("getOid")
                if (id == null && ctime == null && root == null && parent == null &&
                    count == null && type == null && oid == null
                ) {
                    return null
                }
                return PageMetaAccessors(id, ctime, root, parent, count, type, oid)
            }
        }
    }

    private data class Accessors(
        val content: Method?,
        val message: Method?,
        val member: Method?,
        val level: Method?,
        val memberV2: Method?,
        val memberV2Basic: Method?,
        val memberV2Level: Method?,
        val atNameCount: Method?,
        val atNameMap: Method?,
        val memberName: Method?,
        val memberMid: Method?,
        val memberV2Name: Method?,
        val memberV2Mid: Method?,
        val readReplyMid: Boolean,
        val readPluginFields: Boolean = false
    ) {
        private val replyClass: Class<*>? =
            content?.declaringClass ?: member?.declaringClass ?: memberV2?.declaringClass
        val pageMeta: PageMetaAccessors? = replyClass?.takeIf { readReplyMid }?.let(PageMetaAccessors::resolve)
        val replyMid: Method? = replyClass?.takeIf { readReplyMid }
            ?.let { KavaMemberLookup.methodOrNull(it, "getMid") }
            ?.takeIf { !it.isStatic && it.returnType == classOf<Long>() }
        val replyId: Method? = replyClass?.takeIf { readPluginFields }
            ?.let { KavaMemberLookup.methodOrNull(it, "getId") }
            ?.takeIf { !it.isStatic && it.returnType == classOf<Long>() }
        val picturesCount: Method? = content?.returnType?.takeIf { readPluginFields }
            ?.let { KavaMemberLookup.methodOrNull(it, "getPicturesCount") }
            ?.takeIf { !it.isStatic && it.returnType == Integer.TYPE }
        val hasMessagePath: Boolean get() = content != null && message != null
        val hasLevelPath: Boolean
            get() = (member != null && level != null) ||
                (memberV2 != null && memberV2Basic != null && memberV2Level != null)

        val hasAtPath: Boolean
            get() = hasMessagePath && atNameCount != null && atNameMap != null

        val hasAuthorNamePath: Boolean get() = (member != null && memberName != null) ||
            (memberV2 != null && memberV2Basic != null && memberV2Name != null)
        val hasAuthorMidPath: Boolean get() = (member != null && memberMid != null) ||
            (memberV2 != null && memberV2Basic != null && memberV2Mid != null)
    }

    companion object {
        const val ID = "comment_filter"
        const val DEFAULT_MIN_LEVEL = 3
        private const val TARGET_PACKAGE = "tv.danmaku.bili"
        private const val CHANNEL_STATUS = "comment_filter_status"
        private const val MAX_KEYWORDS = 64
        private const val MIN_LEVEL = 1
        private const val MAX_LEVEL = 6
        private const val MOSS_HANDLER_CLASS = "com.bilibili.lib.moss.api.MossResponseHandler"
        /** 评论列表 RPC：主楼、楼中楼、对话。只观察，不改写响应。 */
        private val PREFETCH_RPCS = listOf("mainList", "detailList", "dialogList")
        /** Kotlin 新通道：RPC → 同一 proto 的 Java 响应类简单名（与 `ReplyMoss` 同包）。 */
        private val KMOSS_RPCS = listOf(
            "mainList" to "MainListReply",
            "detailList" to "DetailListReply",
            "dialogList" to "DialogListReply",
            "foldList" to "FoldListResp",
            "hotspotPage" to "HotspotPageResp",
            "replyInfo" to "ReplyInfoReply"
        )
        internal fun kotlinRewriter(
            replyInfoClass: Class<*>, rpc: String, decide: (List<Any>) -> Set<Any> = { emptySet() }
        ): ProtobufReplyTreeRewriter = ProtobufReplyTreeRewriter(
            replyInfoClass,
            removableSingles = if (rpc == "replyInfo") ProtobufReplyTreeRewriter.DEFAULT_REMOVABLE_SINGLES + "Reply"
                else ProtobufReplyTreeRewriter.DEFAULT_REMOVABLE_SINGLES,
            decide = decide
        )
        private const val KMOSS_LOG_KEY = "comment_filter_kmoss"
        /** 单次响应最多提取的不同正文数（主楼约 20 条 + 子回复预览）。 */
        private const val MOSS_MAX_TEXTS = 80

        /**
         * 去掉 @ 名字后仍算"空正文"的残留标点。
         *
         * 空白另由 Char.isWhitespace 判断，这里只收分隔性标点；表情、汉字、字母数字一律
         * 留给“有正文”那一侧，宁可漏删也不错删。
         */
        private const val AT_ONLY_RESIDUE_PUNCTUATION = ",，.。、;；:：!！?？~～·|/-—_+&*"

        /** 读取失败时保守放行；只有明确命中某条判据才删除。 */
        internal fun shouldRemove(
            signals: Signals,
            plan: JudgementPlan
        ): Boolean = RuleSetCodec.matches(plan.keywords, signals.message) ||
            (plan.minimumLevel != null && signals.level?.let { it < plan.minimumLevel } == true) ||
            (plan.removeAtOnly && isAtOnlyComment(signals.message, signals.atNames)) ||
            (!plan.userRules.isEmpty() &&
                plan.userRules.matches(signals.authorName, signals.authorMid)) ||
            // 最贵的判据放最后：前面任一条命中就不再打分。
            (plan.fish != null && FishScorePolicy.shouldRemove(
                plan.fish, signals.authorName, signals.authorMid, signals.level, signals.message,
                signals.root, signals.video, signals.extra, signals.neural, signals.fusionWeights, signals.builtInRuleSuppressed
            ))

        /** 兼容旧签名的窄入口，供只关心关键词/等级两条判据的单测使用。 */
        internal fun shouldRemove(
            signals: Signals,
            keywords: Set<String>,
            minimumLevel: Int?
        ): Boolean = shouldRemove(
            signals,
            JudgementPlan(keywords, minimumLevel, removeAtOnly = false, userRules = AuthorRuleSet.EMPTY)
        )

        /**
         * 判断整条评论是否只由 @ 组成。
         *
         * [atNames] 为 null 表示这次没能读到 @ 名单——此时一律保留，绝不按"正文很短"猜。
         */
        internal fun isAtOnlyComment(message: String?, atNames: Set<String>?): Boolean {
            if (atNames.isNullOrEmpty()) return false
            val text = message ?: return false
            if (text.isBlank()) return false
            var residue = text
            // 长名字先删，避免"@张三"把"@张三丰"的前缀吃掉后留下孤立的"丰"。
            atNames.sortedByDescending(String::length).forEach { name ->
                residue = residue.replace("@$name", " ")
            }
            return residue.all { it.isWhitespace() || it in AT_ONLY_RESIDUE_PUNCTUATION }
        }

        /** 无命中返回原 List；有命中才创建不可变副本，不改写 protobuf 内部集合。 */
        internal fun filterComments(
            source: List<*>,
            shouldRemove: (Any) -> Boolean
        ): List<*> = ProtobufListRetention.filterOrSame(source, shouldRemove)
    }
}

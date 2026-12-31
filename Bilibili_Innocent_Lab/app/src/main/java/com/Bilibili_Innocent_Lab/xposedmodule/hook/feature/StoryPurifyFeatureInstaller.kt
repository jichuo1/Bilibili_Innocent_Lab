// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature

import android.app.Activity
import android.app.Instrumentation
import android.content.Intent
import android.os.Bundle
import android.os.PersistableBundle
import com.Bilibili_Innocent_Lab.xposedmodule.hook.VersionAdapter
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.KavaMemberLookup
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.ref.classOf
import java.lang.reflect.Method
import java.lang.reflect.Modifier

/** 在 Story 响应与播放器列表边界按 StoryDetail 的公开类型判断过滤。 */
internal class StoryPurifyFeatureInstaller(
    private val removeAds: Boolean,
    private val removeLive: Boolean,
    private val removeGames: Boolean,
    private val removeBangumi: Boolean,
    private val removeCourses: Boolean,
    private val removeShortDrama: Boolean,
    private val removeShopping: Boolean,
    private val removeMovies: Boolean,
    private val removeDocumentaries: Boolean,
    private val removeTv: Boolean,
    private val removeVariety: Boolean,
    private val removeMusic: Boolean,
    private val points: VersionAdapter.StoryFeedPoints?,
    private val targetStore: StoryOpenedTargetSessionStore = StoryOpenedTargetSessionStore()
) : FeatureInstaller {

    override val id: String = ID
    override val capabilityIds: List<String> get() = buildList {
        if (removeAds) add("story_ads_removed")
        if (removeLive) add("story_live_removed")
        if (removeGames) add("story_games_removed")
        if (removeBangumi) add("story_bangumi_removed")
        if (removeCourses) add("story_courses_removed")
        if (removeShortDrama) add("story_short_drama_removed")
        if (removeShopping) add("story_shopping_removed")
        if (removeMovies) add("story_movies_removed")
        if (removeDocumentaries) add("story_documentaries_removed")
        if (removeTv) add("story_tv_removed")
        if (removeVariety) add("story_variety_removed")
        if (removeMusic) add("story_music_removed")
    }

    override fun install(environment: HookEnvironment): FeatureInstallResult {
        if (!removeAds && !removeLive && !removeGames && !removeBangumi && !removeCourses &&
            !removeShortDrama && !removeShopping && !removeMovies && !removeDocumentaries &&
            !removeTv && !removeVariety && !removeMusic
        ) {
            environment.reportStatus(CHANNEL_STATUS, "disabled")
            return FeatureInstallResult.Skipped("disabled")
        }
        if (environment.processName != TARGET_PACKAGE) {
            return FeatureInstallResult.Skipped("non-main-process")
        }
        val adapted = points ?: return missing(environment, "missing-adapter-point")
        val accessors = Accessors(
            ad = resolveOptional(environment, "ad", adapted.adGetter),
            live = resolveOptional(environment, "live", adapted.liveGetter),
            game = resolveOptional(environment, "game", adapted.gameGetter),
            bangumi = resolveOptional(environment, "bangumi", adapted.bangumiGetter),
            course = resolveOptional(environment, "course", adapted.courseGetter),
            music = resolveOptional(environment, "music", adapted.musicGetter),
            cartInfo = resolveOptional(environment, "cart_info", adapted.cartInfoGetter),
            dramaPrompt = resolveOptional(environment, "drama_prompt", adapted.dramaPromptGetter),
            seasonInfo = resolveOptional(environment, "season_info", adapted.seasonInfoGetter),
            seasonType = resolveOptional(environment, "season_type", adapted.seasonTypeGetter)
        )
        val extra = ExtraAccessors.resolve(accessors.storyClass())
        val identity = StoryDetailIdentityAccessors.resolve(accessors.storyClass())
        val readable = capabilityIds.associateWith { capability ->
            when (capability) {
                "story_ads_removed" -> accessors.ad != null || extra.hasAdSignal
                "story_live_removed" -> accessors.live != null
                "story_games_removed" -> accessors.game != null || extra.gameInfo != null
                "story_bangumi_removed" -> accessors.bangumi != null
                "story_courses_removed" -> accessors.course != null || extra.cheeseInfo != null || extra.cheesePreview != null
                "story_short_drama_removed" -> accessors.dramaPrompt != null
                "story_shopping_removed" -> accessors.cartInfo != null
                "story_music_removed" -> accessors.music != null
                else -> accessors.seasonInfo != null && accessors.seasonType != null
            }
        }
        if (readable.values.none { it }) {
            return missing(environment, "missing-enabled-type-getter")
        }

        val memo = FilteredListMemo()
        var installed = 0
        adapted.responseItemGetters.forEachIndexed { index, point ->
            runCatching {
                environment.registrar.adapted("story.response.$index", point) {
                    after {
                        if (hasThrowable) return@after
                        val source = result as? List<*> ?: return@after
                        filter(source, accessors, extra, identity, memo)?.let { filtered -> result = filtered }
                    }
                }
                installed += 1
            }.onFailure { throwable ->
                environment.logError(
                    "story_response_$index",
                    "[BIL] Story 响应过滤 Hook 注册失败: $throwable"
                )
            }
        }
        adapted.pagerListMethods.forEachIndexed { index, point ->
            runCatching {
                environment.registrar.adapted("story.pager.$index", point) {
                    before {
                        val source = args.firstOrNull() as? List<*> ?: return@before
                        filter(source, accessors, extra, identity, memo)?.let { filtered -> args[0] = filtered }
                    }
                }
                installed += 1
            }.onFailure { throwable ->
                environment.logError(
                    "story_pager_$index",
                    "[BIL] Story 播放器过滤 Hook 注册失败: $throwable"
                )
            }
        }
        if (installed == 0) return missing(environment, "registration-failed")
        if (identity.isAvailable) {
            installOpenedTargetProtectionHooks(environment, identity)
        }
        // 缺失一个类型时只降级该类型；其他已选判据继续在原有响应/播放器边界工作。
        val expected = adapted.responseItemGetters.size + adapted.pagerListMethods.size
        capabilityIds.forEach { environment.reportCapabilityCoverage(it, readable.getValue(it), installed, expected) }
        val complete = installed == expected && readable.values.all { it }
        environment.reportStatus(
            CHANNEL_STATUS,
            if (complete) "success" else "partial:$installed/$expected;unreadable=${readable.count { !it.value }}"
        )
        environment.logInfo("story_purify_ok", "[BIL] Story 竖屏视频净化已安装")
        return FeatureInstallResult.Installed(installed, complete)
    }

    /**
     * 安装 Story 显式打开目标追踪辅助钩子：不计入主净化 `complete` 覆盖分母，
     * 仅记录 Story Activity 入口目标身份，避免主动点开的竖屏稿件被过滤后触发“视频不见了”并换播。
     */
    private fun installOpenedTargetProtectionHooks(
        environment: HookEnvironment,
        identity: StoryDetailIdentityAccessors
    ) {
        val instrumentation = classOf<Instrumentation>()
        val readSeed: (Any) -> StoryOpenedTarget? = identity::readIdentity
        fun registerTargetHook(
            id: String,
            methodName: String,
            vararg parameterTypes: Class<*>,
            block: com.Bilibili_Innocent_Lab.xposedmodule.hook.modern.ModernMemberHookCreator.() -> Unit
        ) {
            runCatching {
                environment.registrar.exact(id, instrumentation, methodName, *parameterTypes, block = block)
            }.onFailure { throwable ->
                environment.logError("story_target_hook_$methodName", "[BIL] Story 目标追踪钩子注册失败($id): $throwable")
            }
        }
        registerTargetHook(
            "story.target.create",
            "callActivityOnCreate",
            classOf<Activity>(),
            classOf<Bundle>()
        ) {
            before {
                val activity = argOrNull(0) as? Activity ?: return@before
                targetStore.onActivityCreate(activity, activity.intent, readSeed)
            }
        }
        registerTargetHook(
            "story.target.create_persistable",
            "callActivityOnCreate",
            classOf<Activity>(),
            classOf<Bundle>(),
            classOf<PersistableBundle>()
        ) {
            before {
                val activity = argOrNull(0) as? Activity ?: return@before
                targetStore.onActivityCreate(activity, activity.intent, readSeed)
            }
        }
        registerTargetHook(
            "story.target.new_intent",
            "callActivityOnNewIntent",
            classOf<Activity>(),
            classOf<Intent>()
        ) {
            before {
                val activity = argOrNull(0) as? Activity ?: return@before
                val intent = argOrNull(1) as? Intent ?: activity.intent
                targetStore.onActivityNewIntent(activity, intent, readSeed)
            }
        }
        registerTargetHook(
            "story.target.resume",
            "callActivityOnResume",
            classOf<Activity>()
        ) {
            before {
                val activity = argOrNull(0) as? Activity ?: return@before
                targetStore.onActivityResume(activity)
            }
        }
        registerTargetHook(
            "story.target.destroy",
            "callActivityOnDestroy",
            classOf<Activity>()
        ) {
            after {
                val activity = argOrNull(0) as? Activity ?: return@after
                targetStore.onActivityDestroy(activity)
            }
        }
    }

    private fun filter(
        source: List<*>,
        accessors: Accessors,
        extra: ExtraAccessors,
        identity: StoryDetailIdentityAccessors,
        memo: FilteredListMemo
    ): List<*>? {
        val snapshot = targetStore.currentSnapshot()
        val rules = snapshot.memoRules
        memo.reuse(source, rules)?.let { hit ->
            return hit.result.takeIf { it !== source }
        }
        val activeTarget = snapshot.target
        val filtered = CopyOnFilter.list(source) { item ->
            shouldRemoveItem(item, accessors, extra) &&
                (activeTarget == null || !identity.matches(item, activeTarget))
        }
        memo.remember(source, rules, filtered)
        if (filtered !== source) {
            // 响应 getter 过滤产出的列表马上会被送入 pagerListMethods，登记自引用命中免除第二遍全量反射。
            memo.remember(filtered, rules, filtered)
        }
        return filtered.takeIf { it !== source }
    }

    /** 按廉价顺序短路读取启用的字段，首个命中即停且热路径零 Signals 对象分配。 */
    private fun shouldRemoveItem(item: Any, accessors: Accessors, extra: ExtraAccessors): Boolean {
        if (removeAds && isStoryAd(item, accessors, extra)) return true
        if (removeLive && invokeBoolean(accessors.live, item)) return true
        if (removeGames && (invokeBoolean(accessors.game, item) || invokePresent(extra.gameInfo, item))) {
            return true
        }
        if (removeBangumi && invokeBoolean(accessors.bangumi, item)) return true
        if (removeCourses && (invokeBoolean(accessors.course, item) ||
                invokePresent(extra.cheeseInfo, item) ||
                invokeBoolean(extra.cheesePreview, item))
        ) {
            return true
        }
        if (removeShortDrama && invokePresent(accessors.dramaPrompt, item)) return true
        if (removeShopping && invokePresent(accessors.cartInfo, item)) return true
        if (removeMusic && invokeBoolean(accessors.music, item)) return true
        if (removeMovies || removeDocumentaries || removeTv || removeVariety) {
            val seasonType = invokeInt(accessors.seasonType, invokeCompatible(accessors.seasonInfo, item))
            if ((removeMovies && seasonType == SEASON_TYPE_MOVIE) ||
                (removeDocumentaries && seasonType == SEASON_TYPE_DOCUMENTARY) ||
                (removeTv && seasonType == SEASON_TYPE_TV) ||
                (removeVariety && seasonType == SEASON_TYPE_VARIETY)
            ) {
                return true
            }
        }
        return false
    }

    /**
     * 9.23.0 实证：`StoryDetail.isAd()` 仅在 `getGotoIsAd() && adInfo != null` 时返回 true，
     * 会漏掉原生伪装广告（`isNaturalAd()` / `FeedAdInfo.natureAd == 1`，其 goto 为普通 `vertical_av`）、
     * 电商广告（`FeedAdInfo.ecomAd`）以及 `adInfo == null` 的 `vertical_ad_*` 路由广告。
     *
     * 严格排除 `isAdLocal()` / `isAdStock` 与裸 `adInfo != null`，避免误杀普通视频上的空广告位。
     */
    private fun isStoryAd(item: Any, accessors: Accessors, extra: ExtraAccessors): Boolean {
        if (invokeBoolean(accessors.ad, item)) return true
        if (invokeBoolean(extra.naturalAd, item)) return true
        if (invokeBoolean(extra.gotoIsAd, item)) return true
        if (invokeBoolean(extra.adHardAndFly, item)) return true
        if (invokeBoolean(extra.adImage, item)) return true
        if (invokeBoolean(extra.adLive, item)) return true
        if (extra.adInfoInspector != null && extra.adInfo != null) {
            val payload = invokeCompatible(extra.adInfo, item)
            if (extra.adInfoInspector.isPositiveAd(payload)) return true
        }
        if (isAdToken(invokeString(extra.cardGoto, item)) || isAdToken(invokeString(extra.goTo, item))) {
            return true
        }
        return false
    }

    private fun isAdToken(raw: String?): Boolean {
        val token = HostContentSemanticClassifier.normalizedToken(raw) ?: return false
        return HostContentSemanticClassifier.isAdvertisementToken(token)
    }

    private fun invokeString(method: Method?, target: Any): String? =
        invokeCompatible(method, target) as? String

    private fun resolveOptional(
        environment: HookEnvironment,
        suffix: String,
        point: VersionAdapter.HookPoint?
    ): Method? = point?.let {
        environment.hookPoints.resolveAdapted(
            "story.resolve.$suffix",
            it.className,
            it.methodName,
            it.paramClassNames
        )
    }

    private fun invokeBoolean(method: Method?, target: Any): Boolean =
        (invokeCompatible(method, target) as? Boolean) == true

    private fun invokePresent(method: Method?, target: Any): Boolean =
        invokeCompatible(method, target) != null

    private fun invokeInt(method: Method?, target: Any?): Int? =
        invokeCompatible(method, target) as? Int

    private fun invokeCompatible(method: Method?, target: Any?): Any? {
        if (method == null || target == null || !method.declaringClass.isInstance(target)) return null
        return runCatching { method.invoke(target) }.getOrNull()
    }

    private fun missing(
        environment: HookEnvironment,
        reason: String
    ): FeatureInstallResult.Skipped {
        environment.reportStatus(CHANNEL_STATUS, reason)
        environment.logError("story_purify_missing", "[BIL] Story 净化适配不完整: $reason")
        return FeatureInstallResult.Skipped(reason)
    }

    internal data class Signals(
        val ad: Boolean = false,
        val live: Boolean = false,
        val game: Boolean = false,
        val bangumi: Boolean = false,
        val course: Boolean = false,
        val shortDrama: Boolean = false,
        val shopping: Boolean = false,
        val music: Boolean = false,
        val seasonType: Int? = null
    )

    private data class Accessors(
        val ad: Method?,
        val live: Method?,
        val game: Method?,
        val bangumi: Method?,
        val course: Method?,
        val music: Method?,
        val cartInfo: Method?,
        val dramaPrompt: Method?,
        val seasonInfo: Method?,
        val seasonType: Method?
    ) {
        fun storyClass(): Class<*>? =
            ad?.declaringClass
                ?: live?.declaringClass
                ?: game?.declaringClass
                ?: bangumi?.declaringClass
                ?: course?.declaringClass
                ?: music?.declaringClass
                ?: cartInfo?.declaringClass
                ?: dramaPrompt?.declaringClass
                ?: seasonInfo?.declaringClass
    }

    /** 安装期从 StoryDetail 预解析的可选商业/伪装广告读取器，热路径零反射查找。 */
    private class ExtraAccessors(
        val naturalAd: Method? = null,
        val gotoIsAd: Method? = null,
        val adHardAndFly: Method? = null,
        val adImage: Method? = null,
        val adLive: Method? = null,
        val adInfo: Method? = null,
        val adInfoInspector: AdInfoPayloadInspector? = null,
        val cardGoto: Method? = null,
        val goTo: Method? = null,
        val gameInfo: Method? = null,
        val cheeseInfo: Method? = null,
        val cheesePreview: Method? = null
    ) {
        val hasAdSignal: Boolean
            get() = naturalAd != null || gotoIsAd != null || adHardAndFly != null ||
                adImage != null || adLive != null || adInfoInspector != null ||
                cardGoto != null || goTo != null

        companion object {
            private val EMPTY = ExtraAccessors()

            fun resolve(storyClass: Class<*>?): ExtraAccessors {
                if (storyClass == null) return EMPTY
                fun zeroArg(name: String, accept: (Class<*>) -> Boolean): Method? =
                    KavaMemberLookup.publicMethodOrNull(storyClass, name)
                        ?.takeIf { !Modifier.isStatic(it.modifiers) && accept(it.returnType) }
                val isBool: (Class<*>) -> Boolean = {
                    it == Boolean::class.javaPrimitiveType || it == Boolean::class.javaObjectType
                }
                val isStr: (Class<*>) -> Boolean = { it == String::class.java }
                val isObj: (Class<*>) -> Boolean = { !it.isPrimitive && it != Void.TYPE }
                val adInfoGetter = zeroArg("getAdInfo", isObj)
                val adInfoInspector = AdInfoPayloadInspector.resolve(
                    adInfoGetter?.returnType,
                    treatOpaqueAsAd = false
                )
                return ExtraAccessors(
                    naturalAd = zeroArg("isNaturalAd", isBool),
                    gotoIsAd = zeroArg("getGotoIsAd", isBool),
                    adHardAndFly = zeroArg("isAdHardAndFly", isBool),
                    adImage = zeroArg("isAdImage", isBool),
                    adLive = zeroArg("isAdLive", isBool),
                    adInfo = adInfoGetter.takeIf { adInfoInspector != null },
                    adInfoInspector = adInfoInspector,
                    cardGoto = zeroArg("getCardGoto", isStr),
                    goTo = zeroArg("getGoto", isStr) ?: zeroArg("getGoTo", isStr),
                    gameInfo = zeroArg("getGameInfo", isObj),
                    cheeseInfo = zeroArg("getCheeseInfo", isObj),
                    cheesePreview = zeroArg("isCheesePreviewVideo", isBool)
                )
            }
        }
    }

    companion object {
        const val ID = "story_purify"
        private const val TARGET_PACKAGE = "tv.danmaku.bili"
        private const val CHANNEL_STATUS = "story_purify_status"
        internal const val SEASON_TYPE_MOVIE = 2
        internal const val SEASON_TYPE_DOCUMENTARY = 3
        internal const val SEASON_TYPE_TV = 5
        internal const val SEASON_TYPE_VARIETY = 7

        internal fun shouldRemove(
            signals: Signals,
            removeAds: Boolean,
            removeLive: Boolean,
            removeGames: Boolean,
            removeBangumi: Boolean = false,
            removeCourses: Boolean = false,
            removeShortDrama: Boolean = false,
            removeShopping: Boolean = false,
            removeMovies: Boolean = false,
            removeDocumentaries: Boolean = false,
            removeTv: Boolean = false,
            removeVariety: Boolean = false,
            removeMusic: Boolean = false
        ): Boolean = (removeAds && signals.ad) ||
            (removeLive && signals.live) ||
            (removeGames && signals.game) ||
            (removeBangumi && signals.bangumi) ||
            (removeCourses && signals.course) ||
            (removeShortDrama && signals.shortDrama) ||
            (removeShopping && signals.shopping) ||
            (removeMusic && signals.music) ||
            (removeMovies && signals.seasonType == SEASON_TYPE_MOVIE) ||
            (removeDocumentaries && signals.seasonType == SEASON_TYPE_DOCUMENTARY) ||
            (removeTv && signals.seasonType == SEASON_TYPE_TV) ||
            (removeVariety && signals.seasonType == SEASON_TYPE_VARIETY)
    }
}

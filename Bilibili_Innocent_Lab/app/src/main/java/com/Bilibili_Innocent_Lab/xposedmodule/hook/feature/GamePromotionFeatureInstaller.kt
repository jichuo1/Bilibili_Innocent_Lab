// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature

import android.content.Context
import android.view.View
import android.view.ViewGroup
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.KavaMemberLookup
import com.Bilibili_Innocent_Lab.xposedmodule.hook.modern.ModernMemberHookCreator
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.ref.classOf
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.ref.isAbstract
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.ref.isStatic
import java.lang.reflect.Constructor
import java.lang.reflect.Method
import java.lang.reflect.ParameterizedType
import java.util.Collections

/** 视频详情页“视频提及”游戏推广的数据层与渲染层安装器。 */
internal class GamePromotionFeatureInstaller(
    private val enabled: Boolean
) : FeatureInstaller {

    override val id: String = ID

    override fun install(environment: HookEnvironment): FeatureInstallResult {
        if (!enabled) {
            environment.reportStatus(CHANNEL_STATUS, "disabled")
            return FeatureInstallResult.Skipped("disabled")
        }
        if (environment.processName != TARGET_PACKAGE) {
            environment.reportStatus(CHANNEL_STATUS, "non-main-process")
            return FeatureInstallResult.Skipped("non-main-process")
        }

        val results = LinkedHashMap<String, Boolean>()
        fun hookGetter(
            key: String,
            className: String,
            methodName: String,
            accepts: (Class<*>) -> Boolean,
            block: ModernMemberHookCreator.() -> Unit
        ) {
            results[key] = runCatching {
                val owner = checkNotNull(KavaMemberLookup.classOrNull(environment.classLoader, className))
                val method = checkNotNull(KavaMemberLookup.methodOrNull(owner, methodName))
                check(!method.isStatic && !method.isAbstract && accepts(method.returnType))
                environment.registrar.exact("game_mentioned.$key", owner, methodName, block = block)
            }.isSuccess
        }

        val title: (Class<*>) -> Boolean = { it == classOf<String>() }
        val cards: (Class<*>) -> Boolean = { it == List::class.java }
        val integer: (Class<*>) -> Boolean = { it == classOf<Int>() || it == classOf<Int>(primitiveType = false) }
        val boolean: (Class<*>) -> Boolean = { it == classOf<Boolean>() || it == classOf<Boolean>(primitiveType = false) }
        hookGetter("video_mentions_title", VIDEO_MENTIONS_CLASS, GET_TITLE, title) { replaceTo("") }
        hookGetter("mention_title", MENTION_CLASS, GET_TITLE, title) { replaceTo("") }
        hookGetter("mention_cards", MENTION_CLASS, GET_CARDS_LIST, cards) { replaceTo(Collections.emptyList<Any>()) }
        hookGetter("hidden", GAME_CARD_DATA_CLASS, "hidden", boolean) { replaceToTrue() }
        hookGetter("benefit_group", GAME_FEED_ITEM_CLASS, "getBottomBenefitTipGroup", integer) { replaceTo(0) }
        hookGetter("show_benefit_widget", GAME_FEED_ITEM_CLASS, "getShowBenefitWidget", boolean) { replaceToFalse() }

        val body = KavaMemberLookup.classOrNull(environment.classLoader, MENTIONED_COMPONENT_CLASS)
        val header = KavaMemberLookup.classOrNull(environment.classLoader, MENTIONED_HEADER_COMPONENT_CLASS)
        val bodyEntry = body?.let(MentionViewEntry::resolve)
        val headerEntry = header?.let(MentionViewEntry::resolve)
        results["createViewEntry"] = installEntry(environment, "component_view_entry", bodyEntry, headerEntry)
        results["headerViewEntry"] = installEntry(environment, "header_view_entry", headerEntry, bodyEntry)
        results["headerTitle"] = runCatching {
            val constructor = checkNotNull(header?.let { KavaMemberLookup.constructorOrNull(it, classOf<String>()) })
            environment.registrar.constructor("game_mentioned.header_constructor", constructor) {
                before { args[0] = "" }
            }
        }.isSuccess

        hookGetter("section_cards", MENTIONED_SECTION_CLASS, "getCards", cards) { replaceTo(Collections.emptyList<Any>()) }
        hookGetter("section_height", MENTIONED_SECTION_CLASS, "getHeight", integer) { replaceTo(0) }
        hookGetter("section_header", MENTIONED_SECTION_CLASS, "getHeader", { !it.isPrimitive }) { intercept() }
        hookGetter("section_fold_count", MENTIONED_SECTION_CLASS, "getFoldCount", integer) { replaceTo(0) }

        val theseus2HalfDetail = KavaMemberLookup.classOrNull(environment.classLoader, THESEUS2_HALF_DETAIL_HOST)
        if (theseus2HalfDetail != null) {
            results["theseus2HalfDetail"] = runCatching {
                val show = checkNotNull(resolveTheseus2HalfDetailShow(theseus2HalfDetail))
                environment.registrar.exact(
                    HOOK_THESEUS2_HALF_DETAIL,
                    show.declaringClass,
                    show.name,
                    *show.parameterTypes
                ) { replaceToFalse() }
            }.isSuccess
        }

        val bodyBlocked = listOf(
            "mention_cards",
            "hidden",
            "createViewEntry",
            "section_cards",
            "theseus2HalfDetail"
        ).any { results[it] == true }
        val headerBlocked = listOf(
            "video_mentions_title",
            "mention_title",
            "headerViewEntry",
            "headerTitle",
            "section_header"
        ).any { results[it] == true }
        val ready = bodyBlocked && headerBlocked
        val summary = if (ready) {
            "success"
        } else {
            buildString {
                append("partial:")
                if (!bodyBlocked) append("body")
                if (!bodyBlocked && !headerBlocked) append(',')
                if (!headerBlocked) append("header")
            }
        }
        environment.reportStatus(CHANNEL_STATUS, summary)
        if (ready) {
            environment.logInfo("gamecard_ok", "[BIL] gamecard summary: success")
            return FeatureInstallResult.Installed(results.count { it.value })
        }
        environment.logError("gamecard_partial", "[BIL] gamecard 部分 hook 未命中: $summary")
        val available = results.count { it.value }
        return if (available > 0) FeatureInstallResult.Installed(available, complete = false)
        else FeatureInstallResult.Skipped(summary)
    }

    private fun installEntry(
        environment: HookEnvironment,
        key: String,
        entry: MentionViewEntry?,
        sibling: MentionViewEntry?
    ): Boolean = runCatching {
        entry ?: return false
        val constructor = entry.emptyViewConstructor(sibling) ?: return false
        val rootConstructor = entry.rootConstructor() ?: return false
        val id = "game_mentioned.$key"
        val callback: ModernMemberHookCreator.() -> Unit = {
            before {
                if (method !in entry.methods) return@before
                val context = argOrNull(0) as? Context ?: return@before
                val empty = runCatching { constructor.newInstance(rootConstructor.newInstance(context)) }.getOrNull()
                if (empty == null) {
                    environment.logError("${id}_create", "[BIL] 游戏推广空视图构造失败，已放行宿主入口")
                    return@before
                }
                result = empty
            }
        }
        val method = entry.implementation
        if (entry.methods.size == 1) {
            environment.registrar.exact(id, method.declaringClass, method.name, *method.parameterTypes, block = callback)
        } else {
            // 头部实现可同时由具体类型和擦除后的协议调用。其它重载由回调按已验证成员放行。
            environment.registrar.all(id, method.declaringClass.name, method.name, callback)
        }
        true
    }.getOrDefault(false)

    internal class MentionViewEntry private constructor(val implementation: Method, val methods: Set<Method>) {
        fun rootConstructor(): Constructor<*>? {
            // 头部的具体返回值可为 ViewEntry<ComposeView>，后续绑定可能把根转回该类型。
            val generic = implementation.genericReturnType as? ParameterizedType
            val root = if (generic == null) classOf<View>() else {
                val type = generic.actualTypeArguments.singleOrNull() as? Class<*> ?: return null
                type.takeIf { classOf<View>().isAssignableFrom(it) && !it.isAbstract } ?: return null
            }
            return KavaMemberLookup.constructorOrNull(root, classOf<Context>())
        }

        fun emptyViewConstructor(sibling: MentionViewEntry?): Constructor<*>? {
            val entryType = implementation.returnType
            fun simple(type: Class<*>) = if (type.isAbstract || type.isInterface || !entryType.isAssignableFrom(type)) null
                else KavaMemberLookup.constructorOrNull(type, classOf<View>())

            simple(entryType)?.let { return it }
            // 正文可只声明协议，而同一宿主的头部实现保留具体返回类型。
            sibling?.implementation?.returnType?.let(::simple)?.let { return it }
            return entryType.declaringClass?.declaredClasses.orEmpty().mapNotNull(::simple).singleOrNull()
        }

        companion object {
            fun resolve(owner: Class<*>): MentionViewEntry? {
                val methods = KavaMemberLookup.declaredMethods(owner) {
                    it.name == CREATE_VIEW_ENTRY && !it.isStatic && !it.isAbstract &&
                        it.parameterTypes.contentEquals(arrayOf(classOf<Context>(), classOf<ViewGroup>())) &&
                        !it.returnType.isPrimitive && it.returnType != Any::class.java
                }
                val implementation = methods.singleOrNull { !it.isBridge && !it.isSynthetic } ?: return null
                if (methods.any { !it.returnType.isAssignableFrom(implementation.returnType) }) return null
                return MentionViewEntry(implementation, methods.toSet())
            }
        }
    }

    companion object {
        const val ID = "game_mentioned_promotion"
        private const val TARGET_PACKAGE = "tv.danmaku.bili"
        private const val CHANNEL_STATUS = "gamecard_ad_status"
        private const val MENTIONED_COMPONENT_CLASS =
            "com.bilibili.biligame.videocard.GameVideoMentionedComponent"
        private const val MENTIONED_HEADER_COMPONENT_CLASS =
            "com.bilibili.biligame.videocard.GameVideoMentionedHeaderComponent"
        private const val MENTION_CLASS = "com.bapis.bilibili.app.viewunite.common.Mention"
        private const val VIDEO_MENTIONS_CLASS =
            "com.bapis.bilibili.app.viewunite.common.VideoMentions"
        private const val GET_TITLE = "getTitle"
        private const val GET_CARDS_LIST = "getCardsList"
        private const val GAME_CARD_DATA_CLASS =
            "com.bilibili.biligame.videocard.GameVideoMentionCardData"
        private const val GAME_FEED_ITEM_CLASS =
            "com.bilibili.biligame.ui.feed.bean.GameFeedItem"
        private const val MENTIONED_SECTION_CLASS =
            "com.bilibili.playerbizcommonv2.videomentioned.MentionedSectionItem"
        private const val CREATE_VIEW_ENTRY = "createViewEntry"
        const val HOOK_THESEUS2_HALF_DETAIL = "game_mentioned.theseus2_half_detail"
        internal const val THESEUS2_HALF_DETAIL_HOST =
            "com.bilibili.ship.theseus2.ugc.intro.videomentioned.TheseusGameHalfDetailHost"
        private const val VIDEO_MENTIONED_CARD_CLASS =
            "com.bilibili.playerbizcommon3.videomentioned.VideoMentionedCard"
        private const val FUNCTION1_CLASS = "kotlin.jvm.functions.Function1"

        internal fun resolveTheseus2HalfDetailShow(owner: Class<*>): Method? =
            KavaMemberLookup.declaredMethods(owner) { method ->
                !method.isStatic &&
                    !method.isAbstract &&
                    method.returnType == classOf<Boolean>() &&
                    method.parameterCount == 5 &&
                    method.parameterTypes[0].name == VIDEO_MENTIONED_CARD_CLASS &&
                    method.parameterTypes[3] == classOf<String>() &&
                    method.parameterTypes[4].name == FUNCTION1_CLASS
            }.singleOrNull()
    }
}

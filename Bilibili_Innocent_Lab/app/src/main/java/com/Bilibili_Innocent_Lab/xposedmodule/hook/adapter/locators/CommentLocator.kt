// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.locators

import com.Bilibili_Innocent_Lab.xposedmodule.hook.VersionAdapter.CommentEmptyPagePoint
import com.Bilibili_Innocent_Lab.xposedmodule.hook.VersionAdapter.CommentFilterPoints
import com.Bilibili_Innocent_Lab.xposedmodule.hook.VersionAdapter.CommentFollowPoints
import com.Bilibili_Innocent_Lab.xposedmodule.hook.VersionAdapter.CommentOptionalPayloadPoint
import com.Bilibili_Innocent_Lab.xposedmodule.hook.VersionAdapter.CommentPurifyPoints
import com.Bilibili_Innocent_Lab.xposedmodule.hook.VersionAdapter.CommentSectionPoints
import com.Bilibili_Innocent_Lab.xposedmodule.hook.VersionAdapter.HookPoint
import com.Bilibili_Innocent_Lab.xposedmodule.hook.VersionAdapter.ListConstructorPoint
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.CommentNativeBindingCatalog
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.KavaMemberLookup
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.ref.classOf
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.ref.isPublic
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.ref.isStatic
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.ref.isSubclassOf
import java.lang.reflect.Constructor
import java.lang.reflect.Method
import java.lang.reflect.ParameterizedType

/** 评论区定位器（评论 holder 低/高路径、净化、筛选、分区构造、快捷回复直接定位）。 */
internal object CommentLocator {

    internal val COMMENT_LOW_CANDIDATES = listOf(
        "com.bilibili.app.comment3.ui.holder.t0",
        "com.bilibili.app.comment3.ui.holder.h0"
    )
    internal val COMMENT_HIGH_CANDIDATES = CommentNativeBindingCatalog.mainHandlers
    internal val COMMENT_CONTENT_CLASS_CANDIDATES = listOf("com.bapis.bilibili.main.community.reply.v1.Content")
    internal val COMMENT_URL_CLASS_CANDIDATES = listOf("com.bapis.bilibili.main.community.reply.v1.Url")
    internal val COMMENT_EMPTY_PAGE_OWNER_CANDIDATES = listOf(
        "com.bapis.bilibili.main.community.reply.v1.SubjectControl",
        "com.bapis.bilibili.main.community.reply.v2.SubjectDescriptionReply"
    )
    internal val COMMENT_VOTE_WIDGET_CLASS_CANDIDATES = listOf(
        "com.bilibili.app.comment.ext.widgets.CmtVoteWidget",
        "com.bilibili.app.comment.ext.widgets.CmtMountWidget",
        "com.bilibili.app.comment3.ui.widget.CommentVoteView"
    )
    internal val COMMENT_FOLLOW_WIDGET_CLASS_CANDIDATES = listOf("com.bilibili.app.comm.comment2.phoenix.view.CommentFollowWidget")
    internal val COMMENT_HEADER_DECORATIVE_CLASS_CANDIDATES = listOf("com.bilibili.app.comment3.ui.widget.CommentHeaderDecorativeView")
    internal val COMMENT_FOLLOW_BUTTON_CLASS_CANDIDATES = listOf("com.bilibili.relation.widget.FollowButton")
    internal val COMMENT_MAIN_LIST_REPLY_CLASS_CANDIDATES = listOf("com.bapis.bilibili.main.community.reply.v1.MainListReply")
    internal val COMMENT_EXTRA_LIST_REPLY_CLASS_CANDIDATES = listOf(
        "com.bapis.bilibili.main.community.reply.v1.DialogListReply",
        "com.bapis.bilibili.main.community.reply.v1.FoldListResp",
        "com.bapis.bilibili.main.community.reply.v1.HotspotPageResp"
    )
    internal val COMMENT_SINGLE_REPLY_CLASS_CANDIDATES = listOf("com.bapis.bilibili.main.community.reply.v1.ReplyInfoReply")
    internal val COMMENT_REPLY_INFO_CLASS_CANDIDATES = listOf("com.bapis.bilibili.main.community.reply.v1.ReplyInfo")
    internal val THESEUS_TAB_PAGER_SERVICE_CLASS_CANDIDATES = listOf("com.bilibili.ship.theseus.united.page.tab.TheseusTabPagerService")
    internal val COMMENT_QUICK_REPLY_COLLECTOR_CLASS_CANDIDATES = (4..40).flatMap { i ->
        listOf(
            "com.bilibili.app.comment3.ui.CommentContainerImpl\$attachRepository\$$i",
            "com.bilibili.app.comment3.ui.CommentContainerImpl\$attachRepository\$$i\$2"
        )
    }

    internal fun locateCommentLow(loader: ClassLoader): HookPoint? {
        for (cn in COMMENT_LOW_CANDIDATES) {
            val c = KavaMemberLookup.classOrNull(loader, cn) ?: continue
            val declared = KavaMemberLookup.declaredMethods(c)
            for (mn in listOf("o0", "q0")) if (declared.any { it.name == mn }) return HookPoint(cn, mn)
        }
        return null
    }

    internal fun locateCommentHigh(loader: ClassLoader): HookPoint? {
        for (cn in COMMENT_HIGH_CANDIDATES) {
            val c = KavaMemberLookup.classOrNull(loader, cn) ?: continue
            val best = CommentNativeBindingCatalog.bindingMethods(c).maxWithOrNull(
                compareBy<Method> { if (it.parameterTypes.any { pt -> pt.name.endsWith(".CommentItem") }) 1 else 0 }
                    .thenBy { it.parameterCount }
            )
            if (best != null) return HookPoint(cn, best.name, best.parameterTypes.map { it.name }, null)
        }
        return null
    }

    /** 定位评论筛选的公开 protobuf 读取链；由 ReplyInfo 反推 Content/Member，列表泛型必须精确匹配。 */
    internal fun locateCommentFilter(loader: ClassLoader): CommentFilterPoints? = runCatching {
        val replyInfo = loader.firstClass(COMMENT_REPLY_INFO_CLASS_CANDIDATES) ?: return@runCatching null
        val content = replyInfo.exactNoArg("getContent", publicOnly = true) { !it.returnType.isPrimitive }
        val message = content?.returnType?.exactNoArg("getMessage", publicOnly = true) { it.returnType == classOf<String>() }
        val member = replyInfo.exactNoArg("getMember", publicOnly = true) { !it.returnType.isPrimitive }
        val level = member?.returnType?.exactNoArg("getLevel", publicOnly = true) { it.returnType.isIntegralType() }
        val memberV2 = replyInfo.exactNoArg("getMemberV2", publicOnly = true) { !it.returnType.isPrimitive }
        val v2Basic = memberV2?.returnType?.exactNoArg("getBasic", publicOnly = true) { !it.returnType.isPrimitive }
        val v2Level = v2Basic?.returnType?.exactNoArg("getLevel", publicOnly = true) { it.returnType.isIntegralType() }
        val atCount = content?.returnType?.exactNoArg("getAtNameToMidCount", publicOnly = true) { it.returnType == classOf<Int>() }
        val atMap = content?.returnType?.exactNoArg("getAtNameToMidMap", publicOnly = true) { it.returnType isSubclassOf classOf<Map<*, *>>() }

        fun nameGetter(c: Class<*>?) = c?.exactNoArg("getName", publicOnly = true) { it.returnType == classOf<String>() }
        fun midGetter(c: Class<*>?) = c?.exactNoArg("getMid", publicOnly = true) { it.returnType.isIntegralType() }

        fun Method.returnsReplyInfoList(): Boolean {
            if (!(returnType isSubclassOf classOf<List<*>>())) return false
            val arg = (genericReturnType as? ParameterizedType)?.actualTypeArguments?.singleOrNull() ?: return false
            val name = when (arg) { is Class<*> -> arg.name; is ParameterizedType -> (arg.rawType as? Class<*>)?.name; else -> null }
            return name == replyInfo.name
        }

        val listGetters = loader.collectHookPoints(
            COMMENT_MAIN_LIST_REPLY_CLASS_CANDIDATES + COMMENT_EXTRA_LIST_REPLY_CLASS_CANDIDATES + replyInfo.name, includeSupers = false
        ) { _, m ->
            !m.isStatic && m.parameterCount == 0 && m.isPublic && m.name in setOf("getRepliesList", "getTopRepliesList") && m.returnsReplyInfoList()
        }
        if (listGetters.isEmpty()) return@runCatching null

        val topReplyGetters = (
            loader.loadClasses(COMMENT_MAIN_LIST_REPLY_CLASS_CANDIDATES).flatMap { o ->
                listOf("getUpTop", "getAdminTop", "getVoteTop").asSequence().mapNotNull { o.exactNoArg(it, publicOnly = true) { m -> m.returnType == replyInfo } }
            } + loader.loadClasses(COMMENT_SINGLE_REPLY_CLASS_CANDIDATES).mapNotNull { o ->
                o.exactNoArg("getReply", publicOnly = true) { it.returnType == replyInfo }
            }
            ).distinctBy(Method::toGenericString).map { it.toHookPoint() }.toList()

        val defaultInst = replyInfo.uniqueMethod(includeSupers = false) {
            it.isStatic && it.isPublic && it.name == "getDefaultInstance" && it.parameterCount == 0 && it.returnType == replyInfo
        }
        CommentFilterPoints(
            replyListGetters = listGetters,
            contentGetter = content?.toHookPoint(), messageGetter = message?.toHookPoint(),
            memberGetter = member?.toHookPoint(), levelGetter = level?.toHookPoint(),
            memberV2Getter = memberV2?.toHookPoint(), memberV2BasicGetter = v2Basic?.toHookPoint(),
            memberV2LevelGetter = v2Level?.toHookPoint(), topReplyGetters = topReplyGetters,
            replyDefaultInstanceGetter = defaultInst?.takeIf { topReplyGetters.isNotEmpty() }?.toHookPoint(),
            atNameCountGetter = atCount?.takeIf { atMap != null }?.toHookPoint(),
            atNameMapGetter = atMap?.takeIf { atCount != null }?.toHookPoint(),
            memberNameGetter = nameGetter(member?.returnType)?.toHookPoint(),
            memberMidGetter = midGetter(member?.returnType)?.toHookPoint(),
            memberV2NameGetter = nameGetter(v2Basic?.returnType)?.toHookPoint(),
            memberV2MidGetter = midGetter(v2Basic?.returnType)?.toHookPoint()
        )
    }.getOrNull()

    /** 定位评论净化边界（搜索 URL Map/Schema、空页、投票、关注、QoE/运营、快捷回复）。 */
    internal fun locateCommentPurify(loader: ClassLoader): CommentPurifyPoints? = runCatching {
        val urlMethods = loader.collectHookPoints(COMMENT_CONTENT_CLASS_CANDIDATES, includeSupers = false) { _, m ->
            !m.isStatic && m.parameterCount == 0 && m.name in setOf("getUrls", "getUrlsMap") && m.returnType isSubclassOf classOf<Map<*, *>>()
        }
        val urlSchemaGetters = loader.collectHookPoints(COMMENT_URL_CLASS_CANDIDATES, includeSupers = false) { _, m ->
            !m.isStatic && m.parameterCount == 0 && m.name == "getAppUrlSchema" && m.returnType == classOf<String>()
        }
        val emptyPageGetters = loader.loadClasses(COMMENT_EMPTY_PAGE_OWNER_CANDIDATES).mapNotNull { owner ->
            val content = owner.exactNoArg("getEmptyPage") { it.returnType.simpleName == "EmptyPage" } ?: return@mapNotNull null
            val def = content.returnType.defaultInstanceMethod() ?: return@mapNotNull null
            CommentEmptyPagePoint(content.toHookPoint(), def.toHookPoint())
        }.distinctBy { it.contentGetter.label() }.toList()

        val voteWidgetMethods = loader.collectHookPoints(
            COMMENT_VOTE_WIDGET_CLASS_CANDIDATES, includeSupers = false, classFilter = { it.hasSuperclassNamed("android.view.View") }
        ) { owner, m ->
            if (m.isStatic || m.returnType != Void.TYPE) return@collectHookPoints false
            val pNames = m.parameterTypes.map { it.name }
            when (owner.simpleName) {
                "CmtVoteWidget" -> m.parameterCount == 4 && pNames.count { it.endsWith(".CmtThemeStrategy") } == 1 &&
                    pNames.count { it == "kotlin.jvm.functions.Function0" } == 1 && pNames.count { it == "kotlin.jvm.functions.Function1" } == 1
                "CmtMountWidget" -> m.parameterCount == 2 && pNames.count { it.endsWith(".CmtThemeStrategy") } == 1
                "CommentVoteView" -> m.parameterCount == 1 && m.name.startsWith("setVoteData") && !m.parameterTypes[0].isPrimitive
                else -> false
            }
        }

        val followWidgetMethods = loader.loadClasses(COMMENT_FOLLOW_WIDGET_CLASS_CANDIDATES)
            .filter { it.hasSuperclassNamed("android.view.View") }.flatMap { owner ->
                val direct = KavaMemberLookup.declaredMethods(owner, makeAccessible = true) { m ->
                    !m.isStatic && m.returnType == Void.TYPE &&
                        ((m.parameterCount == 1 && !m.parameterTypes[0].isPrimitive) || (m.parameterCount == 0 && m.name != "onDetachedFromWindow"))
                }.map { it.toHookPoint() }
                val callbacks = owner.declaredClasses.flatMap { cb ->
                    val outer = KavaMemberLookup.declaredFields(cb, makeAccessible = true) { !it.isStatic && it.type == owner }.singleOrNull()
                        ?: return@flatMap emptyList()
                    KavaMemberLookup.declaredMethods(cb, makeAccessible = true) { m ->
                        !m.isStatic && m.returnType == Void.TYPE && m.parameterCount == 2 && m.parameterTypes[1] == classOf<Int>()
                    }.map { it.toHookPoint().copy(viewField = outer.name) }
                }
                (direct + callbacks).asSequence()
            }.distinctBy { it.label() }.toList()

        val followBtn = loader.firstClass(COMMENT_FOLLOW_BUTTON_CLASS_CANDIDATES)
        val headerBindMethods = if (followBtn == null) emptyList() else loader.collectHookPoints(
            COMMENT_HEADER_DECORATIVE_CLASS_CANDIDATES, includeSupers = false, classFilter = { it.hasSuperclassNamed("android.view.ViewGroup") }
        ) { _, m ->
            !m.isStatic && m.returnType == Void.TYPE && m.parameterCount == 2 &&
                m.parameterTypes[0] isSubclassOf classOf<List<*>>() && !m.parameterTypes[1].isPrimitive
        }
        val followPoints = if (followWidgetMethods.isEmpty() && headerBindMethods.isEmpty()) null
        else CommentFollowPoints(followWidgetMethods, headerBindMethods, followBtn?.name)

        val mainListOwner = loader.firstClass(COMMENT_MAIN_LIST_REPLY_CLASS_CANDIDATES)
        fun optionalPayload(presenceName: String, contentName: String): CommentOptionalPayloadPoint? {
            val owner = mainListOwner ?: return null
            val presence = owner.exactNoArg(presenceName) { it.returnType == classOf<Boolean>() } ?: return null
            val content = owner.exactNoArg(contentName) { !it.returnType.isPrimitive } ?: return null
            val def = content.returnType.defaultInstanceMethod() ?: return null
            return CommentOptionalPayloadPoint(presence.toHookPoint(), content.toHookPoint(), def.toHookPoint())
        }

        val qoePoint = optionalPayload("hasQoe", "getQoe")
        val operations = listOfNotNull(optionalPayload("hasOperation", "getOperation"), optionalPayload("hasOperationV2", "getOperationV2"))
        val quickReply = locateCommentQuickReplyDirect(loader)
        if (urlMethods.isEmpty() && emptyPageGetters.isEmpty() && voteWidgetMethods.isEmpty() && followPoints == null &&
            qoePoint == null && operations.isEmpty() && quickReply.isEmpty() && urlSchemaGetters.isEmpty()
        ) null else CommentPurifyPoints(urlMethods, emptyPageGetters, voteWidgetMethods, followPoints, qoePoint, operations, quickReply, urlSchemaGetters)
    }.getOrNull()

    /** 评论快捷回复收集器的同包候选直连定位（Tier-1 零 I/O 快路径）。 */
    internal fun locateCommentQuickReplyDirect(loader: ClassLoader): List<HookPoint> =
        loader.collectHookPoints(COMMENT_QUICK_REPLY_COLLECTOR_CLASS_CANDIDATES, includeSupers = false) { _, m ->
            !m.isStatic && m.parameterCount == 2 &&
                m.parameterTypes[0].name.endsWith(".PublishDialogIntent") && m.parameterTypes[1].name == "kotlin.coroutines.Continuation"
        }

    /** 评论区定位 TheseusTabPagerService 直接配置依赖中的 List<TabPage> 构造器及含 Comment 枚举值的唯一无参 getter。 */
    internal fun locateCommentSection(loader: ClassLoader): CommentSectionPoints? = runCatching {
        val constructors = ArrayList<ListConstructorPoint>()
        var tagGetter: HookPoint? = null
        fun inspectCtor(ctor: Constructor<*>) {
            if (ctor.isSynthetic) return
            ctor.genericParameterTypes.forEachIndexed { i, generic ->
                if (!(ctor.parameterTypes[i] isSubclassOf classOf<List<*>>())) return@forEachIndexed
                val itemClass = generic.singleTypeArgRawClass() ?: return@forEachIndexed
                val getter = itemClass.uniqueMethod { m ->
                    !m.isStatic && m.parameterCount == 0 && m.returnType.isEnum &&
                        m.returnType.enumConstants?.filterIsInstance<Enum<*>>()?.any { it.name.equals("Comment", ignoreCase = true) } == true
                } ?: return@forEachIndexed
                val point = getter.toHookPoint()
                if (tagGetter != null && tagGetter != point) return@forEachIndexed
                tagGetter = point
                constructors += ListConstructorPoint(ctor.declaringClass.name, ctor.parameterTypes.map { it.name }, i)
            }
        }
        loader.loadClasses(THESEUS_TAB_PAGER_SERVICE_CLASS_CANDIDATES).forEach { service ->
            KavaMemberLookup.declaredConstructors(service, makeAccessible = true).forEach { sc ->
                inspectCtor(sc)
                sc.parameterTypes.asSequence().filter { !it.isPrimitive && !it.isArray && it.classLoader === service.classLoader }.forEach { p ->
                    KavaMemberLookup.declaredConstructors(p, makeAccessible = true).forEach(::inspectCtor)
                }
            }
        }
        val distinct = constructors.distinctBy { "${it.className}(${it.paramClassNames.joinToString(",")})#${it.listParameterIndex}" }
        CommentSectionPoints(distinct.ifEmpty { return@runCatching null }, tagGetter ?: return@runCatching null)
    }.getOrNull()
}

// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.locators

import com.Bilibili_Innocent_Lab.xposedmodule.hook.VersionAdapter.CommentTopologyPoints
import com.Bilibili_Innocent_Lab.xposedmodule.hook.VersionAdapter.HookPoint
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.KavaMemberLookup
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.ref.classOf
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.ref.isAbstract
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.ref.isFinal
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.ref.isPublic
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.ref.isStatic
import java.lang.reflect.Method

/** 评论回复脉络定位器（ReplyInfo -> CommentItem 身份桥 + 宿主 MOSS 分页边界）。 */
internal object CommentTopologyLocator {

    internal fun isReplyMapper(method: Method, replyInfo: Class<*>, commentItem: Class<*>): Boolean =
        method.isStatic && !method.isAbstract && !method.isSynthetic &&
            method.returnType == commentItem && method.parameterTypes.firstOrNull() == replyInfo

    internal fun selectMapperMethods(
        replyInfo: Class<*>, commentItem: Class<*>, direct: Sequence<Method>, assisted: List<Method>
    ): List<Method> = (if (assisted.isEmpty()) direct else assisted.asSequence().filter { isReplyMapper(it, replyInfo, commentItem) })
        .distinctBy(Method::toGenericString).sortedBy(Method::toGenericString)
        .take(CommentTopologyPoints.MAX_MAPPER_METHODS + 1).toList()

    internal data class CommentTopologyLocateOutcome(val points: CommentTopologyPoints?, val failureDetail: String)
    internal data class VerifiedCommentReplyMapper(val ownerClassName: String, val methodName: String, val fifthParamClassName: String)

    internal const val COMMENT_ITEM_CLASS = "com.bilibili.app.comment3.data.model.CommentItem"
    internal const val COMMENT_REPLY_MAPPER_PACKAGE = "com.bilibili.app.comment3.data.source.v1"

    // 9.19–9.23 的五参 ReplyInfo -> CommentItem 根包混淆映射器逐构建验真，禁止跨构建串用。
    internal val VERIFIED_COMMENT_REPLY_MAPPERS: Map<Int, VerifiedCommentReplyMapper> = mapOf(
        9190200 to VerifiedCommentReplyMapper("rg40", "B", "tev"),
        9190400 to VerifiedCommentReplyMapper("rg40", "B", "tev"),
        9200100 to VerifiedCommentReplyMapper("w360", "B", "caw"),
        9200200 to VerifiedCommentReplyMapper("v260", "B", "m9w"),
        9200300 to VerifiedCommentReplyMapper("l260", "B", "z8w"),
        9210100 to VerifiedCommentReplyMapper("ot50", "B", "y1w"),
        9210200 to VerifiedCommentReplyMapper("kt50", "B", "b4w"),
        9210300 to VerifiedCommentReplyMapper("kt50", "B", "b4w"),
        9220200 to VerifiedCommentReplyMapper("mc60", "B", "zfw"),
        9220300 to VerifiedCommentReplyMapper("vb60", "B", "hfw"),
        9230300 to VerifiedCommentReplyMapper("vn60", "B", "rmw")
    )

    internal val COMMENT_REPLY_MAPPER_CLASS_CANDIDATES: List<String> = ('a'..'z').map { "$COMMENT_REPLY_MAPPER_PACKAGE.$it" }
    internal val FEED_PAGINATION_CLASS_CANDIDATES = listOf("com.bapis.bilibili.pagination.FeedPagination")

    internal fun locate(loader: ClassLoader, hostVersionCode: Int = 0): CommentTopologyPoints? =
        locateWithDiagnostic(loader, hostVersionCode = hostVersionCode).points

    /** KMP/Compose 评论独立解析公开 protobuf / MOSS 分页边界，不依赖原生混淆映射器。 */
    internal fun resolveComposeHostPoints(loader: ClassLoader): CommentTopologyPoints? = runCatching {
        val replyInfo = loader.firstClass(CommentLocator.COMMENT_REPLY_INFO_CLASS_CANDIDATES) ?: return@runCatching null
        val methods = linkedMapOf<String, HookPoint>()
        val moss = resolvePublicReplyAndMossMethods(loader, replyInfo, methods) {} ?: return@runCatching null
        CommentTopologyPoints(emptyList(), moss, methods)
    }.getOrNull()

    internal fun locateWithDiagnostic(
        loader: ClassLoader, assistedMethods: List<Method> = emptyList(), hostVersionCode: Int = 0
    ): CommentTopologyLocateOutcome {
        var stage = "reply-info-class"
        val attempt = runCatching {
            val replyInfo = loader.firstClass(CommentLocator.COMMENT_REPLY_INFO_CLASS_CANDIDATES) ?: return@runCatching null
            stage = "comment-item-class"
            val commentItem = KavaMemberLookup.classOrNull(loader, COMMENT_ITEM_CLASS) ?: return@runCatching null
            stage = "reply-mapper-methods"
            val specs = if (hostVersionCode > 0) listOfNotNull(VERIFIED_COMMENT_REPLY_MAPPERS[hostVersionCode]) else VERIFIED_COMMENT_REPLY_MAPPERS.values.distinct()
            val relocated = specs.asSequence().mapNotNull { s ->
                val params = listOf(replyInfo.name, "com.bapis.bilibili.main.community.reply.v1.SubjectControl", "boolean", "java.lang.String", s.fifthParamClassName)
                KavaMemberLookup.classOrNull(loader, s.ownerClassName)?.uniqueMethod(includeSupers = false) { m ->
                    m.name == s.methodName && m.isPublic && m.isStatic && m.isFinal && !m.isSynthetic &&
                        m.returnType == commentItem && m.parameterTypes.firstOrNull() == replyInfo && m.parameterTypes.map(Class<*>::getName) == params
                }
            }
            val packaged = loader.loadClasses(COMMENT_REPLY_MAPPER_CLASS_CANDIDATES).distinct().flatMap { owner ->
                KavaMemberLookup.declaredMethods(owner, makeAccessible = true) { isReplyMapper(it, replyInfo, commentItem) }.asSequence()
            }
            val mappers = selectMapperMethods(replyInfo, commentItem, packaged + relocated, assistedMethods)
            if (mappers.isEmpty()) return@runCatching null
            if (mappers.size > CommentTopologyPoints.MAX_MAPPER_METHODS) error("too-many-reply-mappers:${mappers.size}")

            val methods = linkedMapOf<String, HookPoint>()
            val itemId = publicNoArg(commentItem, "getId") ?: throw NoSuchMethodException(CommentTopologyPoints.COMMENT_ITEM_ID)
            methods[CommentTopologyPoints.COMMENT_ITEM_ID] = itemId.toHookPoint()
            val moss = resolvePublicReplyAndMossMethods(loader, replyInfo, methods) { stage = it } ?: return@runCatching null
            stage = "required-method-validation"
            CommentTopologyPoints(mappers.map { it.toHookPoint() }, moss, methods).takeIf(CommentTopologyPoints::hasRequiredMethods)
        }
        val points = attempt.getOrNull()
        val detail = if (points != null) "" else attempt.exceptionOrNull()?.let {
            "${it.javaClass.simpleName}:${it.message?.takeIf(String::isNotBlank) ?: stage}"
        } ?: "unresolved:$stage"
        return CommentTopologyLocateOutcome(points, detail)
    }

    private fun publicNoArg(owner: Class<*>, name: String): Method? =
        KavaMemberLookup.inheritedMethodOrNull(owner, name)?.takeIf { !it.isStatic && it.isPublic && it.parameterCount == 0 }

    private fun publicStaticNoArg(owner: Class<*>, name: String): Method? =
        owner.uniqueMethod(includeSupers = false) { it.isStatic && it.isPublic && it.name == name && it.parameterCount == 0 }

    private fun publicExact(owner: Class<*>, name: String, vararg params: Class<*>): Method? =
        KavaMemberLookup.inheritedMethodOrNull(owner, name, *params)?.takeIf { !it.isStatic && it.isPublic && it.parameterTypes.contentEquals(params) }

    private fun resolvePublicReplyAndMossMethods(
        loader: ClassLoader, replyInfo: Class<*>, methods: MutableMap<String, HookPoint>, onStage: (String) -> Unit
    ): String? {
        val pkg = replyInfo.name.substringBeforeLast('.')
        fun add(key: String, m: Method?): Method = (m ?: throw NoSuchMethodException(key)).also { methods[key] = it.toHookPoint() }
        fun addOpt(key: String, m: Method?): Method? = m?.also { methods[key] = it.toHookPoint() }

        listOf(
            CommentTopologyPoints.REPLY_ID to "getId", CommentTopologyPoints.REPLY_OID to "getOid",
            CommentTopologyPoints.REPLY_TYPE to "getType", CommentTopologyPoints.REPLY_ROOT to "getRoot",
            CommentTopologyPoints.REPLY_PARENT to "getParent", CommentTopologyPoints.REPLY_DIALOG to "getDialog",
            CommentTopologyPoints.REPLY_CTIME to "getCtime", CommentTopologyPoints.REPLY_COUNT to "getCount",
            CommentTopologyPoints.REPLY_MID to "getMid", CommentTopologyPoints.REPLY_CHILDREN to "getRepliesList"
        ).forEach { (k, n) -> add(k, publicNoArg(replyInfo, n)) }

        val contentGetter = add(CommentTopologyPoints.REPLY_CONTENT, publicNoArg(replyInfo, "getContent"))
        add(CommentTopologyPoints.CONTENT_MESSAGE, publicNoArg(contentGetter.returnType, "getMessage"))
        addOpt(CommentTopologyPoints.REPLY_MEMBER, publicNoArg(replyInfo, "getMember"))?.let {
            addOpt(CommentTopologyPoints.MEMBER_NAME, publicNoArg(it.returnType, "getName"))
        }
        val memberV2 = add(CommentTopologyPoints.REPLY_MEMBER_V2, publicNoArg(replyInfo, "getMemberV2"))
        val memberBasic = add(CommentTopologyPoints.MEMBER_V2_BASIC, publicNoArg(memberV2.returnType, "getBasic"))
        add(CommentTopologyPoints.MEMBER_BASIC_NAME, publicNoArg(memberBasic.returnType, "getName"))
        addOpt(CommentTopologyPoints.REPLY_PARENT_MEMBER, publicNoArg(replyInfo, "getParentReplyMember"))?.let {
            addOpt(CommentTopologyPoints.PARENT_MEMBER_NAME, publicNoArg(it.returnType, "getName"))
        }

        onStage("feed-pagination-class")
        val pagination = loader.firstClass(FEED_PAGINATION_CLASS_CANDIDATES) ?: return null
        val pagBuilder = add(CommentTopologyPoints.PAGINATION_NEW_BUILDER, publicStaticNoArg(pagination, "newBuilder")).returnType
        add(CommentTopologyPoints.PAGINATION_SET_OFFSET, publicExact(pagBuilder, "setOffset", classOf<String>()))
        add(CommentTopologyPoints.PAGINATION_BUILD, publicNoArg(pagBuilder, "build"))

        onStage("detail-list-request-class")
        val detailReq = KavaMemberLookup.classOrNull(loader, "$pkg.DetailListReq") ?: return null
        val detBuilder = add(CommentTopologyPoints.DETAIL_NEW_BUILDER, publicStaticNoArg(detailReq, "newBuilder")).returnType
        listOf(
            CommentTopologyPoints.DETAIL_SET_OID to ("setOid" to classOf<Long>()),
            CommentTopologyPoints.DETAIL_SET_TYPE to ("setType" to classOf<Long>()),
            CommentTopologyPoints.DETAIL_SET_MODE to ("setModeValue" to classOf<Int>()),
            CommentTopologyPoints.DETAIL_SET_PAGINATION to ("setPagination" to pagination),
            CommentTopologyPoints.DETAIL_SET_ROOT to ("setRoot" to classOf<Long>()),
            CommentTopologyPoints.DETAIL_SET_RPID to ("setRpid" to classOf<Long>())
        ).forEach { (k, pair) -> add(k, publicExact(detBuilder, pair.first, pair.second)) }
        add(CommentTopologyPoints.DETAIL_BUILD, publicNoArg(detBuilder, "build"))

        onStage("reply-moss-class")
        val replyMoss = KavaMemberLookup.classOrNull(loader, "$pkg.ReplyMoss") ?: return null
        onStage("reply-moss-constructor")
        if (KavaMemberLookup.constructorOrNull(replyMoss) == null) return null
        onStage("reply-moss-detail-list")
        val detailCall = replyMoss.uniqueMethod {
            !it.isStatic && it.isPublic && it.name == "detailList" && it.parameterCount == 2 &&
                it.parameterTypes[0] == detailReq && it.returnType == Void.TYPE
        } ?: return null
        add(CommentTopologyPoints.MOSS_DETAIL, detailCall)

        onStage("detail-list-reply-class")
        val detailReply = KavaMemberLookup.classOrNull(loader, "$pkg.DetailListReply") ?: return null
        val detailRoot = add(CommentTopologyPoints.DETAIL_ROOT, publicNoArg(detailReply, "getRoot"))
        onStage("detail-root-return-type")
        if (detailRoot.returnType != replyInfo) return null
        val detailPag = add(CommentTopologyPoints.DETAIL_PAGINATION, publicNoArg(detailReply, "getPaginationReply"))
        add(CommentTopologyPoints.PAGINATION_NEXT_OFFSET, publicNoArg(detailPag.returnType, "getNextOffset"))
        return replyMoss.name
    }
}

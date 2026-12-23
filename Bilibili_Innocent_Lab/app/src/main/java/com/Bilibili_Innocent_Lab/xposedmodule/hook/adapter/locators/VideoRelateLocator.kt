// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.locators

import com.Bilibili_Innocent_Lab.xposedmodule.hook.VersionAdapter.BooleanMethodChain
import com.Bilibili_Innocent_Lab.xposedmodule.hook.VersionAdapter.DetailRelateServicePoint
import com.Bilibili_Innocent_Lab.xposedmodule.hook.VersionAdapter.DurationMethodChain
import com.Bilibili_Innocent_Lab.xposedmodule.hook.VersionAdapter.PlayCountMethodChain
import com.Bilibili_Innocent_Lab.xposedmodule.hook.VersionAdapter.ReasonMethodChain
import com.Bilibili_Innocent_Lab.xposedmodule.hook.VersionAdapter.SourceTypeMethodChain
import com.Bilibili_Innocent_Lab.xposedmodule.hook.VersionAdapter.VideoRelatePoints
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.KavaMemberLookup
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.ref.classOf
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.ref.isAbstract
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.ref.isPublic
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.ref.isStatic
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.ref.isSubclassOf
import java.lang.reflect.Field
import java.lang.reflect.Method

/** 视频详情相关推荐列表以及公开直接/嵌套类型读取定位器。 */
internal object VideoRelateLocator {

    internal val VIDEO_RELATE_RESPONSE_CLASS_CANDIDATES = listOf(
        "com.bapis.bilibili.app.viewunite.common.Relates", "com.bapis.bilibili.app.viewunite.v1.Relates",
        "com.bapis.bilibili.app.viewunite.v1.RelatesFeedReply", "com.bapis.bilibili.app.view.v1.RelatesFeedReply",
        "com.bapis.bilibili.app.view.v1.ViewReply", "com.bapis.bilibili.app.view.v1.PlayerRelatesReply"
    )
    private const val DETAIL_RELATE_SERVICE_PACKAGE = "com.bilibili.ship.theseus.united.page.intro.module.relate"
    private const val DETAIL_RELATE_SERVICE_CLASS = "$DETAIL_RELATE_SERVICE_PACKAGE.DetailRelateService"
    private val DETAIL_RELATE_TYPE_MEMBER_NAMES = setOf("type", "goto", "cardType")
    private val DETAIL_RELATE_TYPE_GETTER_NAMES = setOf("getType", "getGoto", "getCardType")
    private val VIDEO_RELATE_KNOWN_TYPE_NAMES = setOf(
        "AV", "BANGUMI", "RESOURCE", "GAME", "CM", "LIVE", "BANGUMI_AV", "AI_CARD", "BANGUMI_UGC", "SPECIAL", "COURSE", "MINI_PROGRAM", "HISTORY_AV"
    )
    private val VIDEO_RELATE_ITEM_CLASS_CANDIDATES = listOf(
        "com.bapis.bilibili.app.viewunite.common.RelateCard", "com.bapis.bilibili.app.view.v1.Relate"
    )

    internal fun selectDetailRelateComponentFactory(serviceClass: Class<*>): Method? {
        fun verifiedCurrentDispatcher(m: Method): Boolean {
            if (m.name != "C0" || m.returnType.name != "com.bilibili.app.gemini.ui.RunningUIComponent") return false
            val item = m.parameterTypes.single()
            if (item.name != "$DETAIL_RELATE_SERVICE_PACKAGE.r2") return false
            val type = KavaMemberLookup.fieldOrNull(item, "a")?.takeIf { !it.isStatic }?.type ?: return false
            if (type.name != "$DETAIL_RELATE_SERVICE_PACKAGE.RelateCardType" || !type.isEnum) return false
            val names = KavaMemberLookup.fields(type, includeSuperclasses = false) { it.isEnumConstant }.mapTo(hashSetOf()) { it.name }
            if (!names.containsAll(setOf("AV", "CM", "GAME", "LIVE", "COURSE"))) return false
            return KavaMemberLookup.methodOrNull(item, "y")?.let { !it.isStatic && it.returnType == type } == true
        }
        val candidates = KavaMemberLookup.methods(serviceClass, includeSuperclasses = true, makeAccessible = true) {
            !it.isStatic && !it.isAbstract && it.parameterCount == 1 && it.returnType.isNonPrimitive()
        }.distinctBy(Method::toGenericString)
        return selectUniqueHighestScore(candidates) { m ->
            val pName = m.parameterTypes.single().name
            (if (pName.endsWith("D0") || pName.startsWith("$DETAIL_RELATE_SERVICE_PACKAGE.")) 4 else 0) +
                (if (m.returnType.name.contains("RunningUIComponent")) 4 else 0) +
                (if (m.name == "d") 1 else 0) +
                (if (verifiedCurrentDispatcher(m)) 16 else 0)
        }
    }

    /** 8.90.2 C0/r2 DTO 的 H() 只返回对应卡型的推荐理由；不读取标题或 toString。 */
    internal fun selectDetailRelateServiceReasonGetter(factory: Method): Method? {
        if (factory.name != "C0" || factory.isStatic || factory.parameterCount != 1 ||
            factory.returnType.name != "com.bilibili.app.gemini.ui.RunningUIComponent"
        ) return null
        val itemClass = factory.parameterTypes.single()
        if (itemClass.name != "$DETAIL_RELATE_SERVICE_PACKAGE.r2") return null
        return itemClass.uniqueGetter("H", publicOnly = true) { it.returnType == classOf<String>() }
    }

    internal fun locate(loader: ClassLoader): VideoRelatePoints? = runCatching {
        fun responseListField(getter: Method): Field? {
            val candidates = KavaMemberLookup.fields(getter.declaringClass, includeSuperclasses = true, makeAccessible = true) {
                !it.isStatic && (it.type isSubclassOf classOf<List<*>>())
            }.distinctBy(Field::toGenericString)
            if (candidates.isEmpty()) return null
            val stem = getter.name.removePrefix("get").removeSuffix("List").lowercase()
            fun norm(f: Field) = f.name.trimEnd('_').lowercase()
            return candidates.singleOrNull { norm(it) == stem } ?: candidates.singleOrNull { norm(it).startsWith(stem) } ?: candidates.singleOrNull()
        }

        val responses = loader.collectMethods(VIDEO_RELATE_RESPONSE_CLASS_CANDIDATES) { _, m ->
            m.name in setOf("getCardsList", "getRelatesList", "getListList") && m.parameterCount == 0 &&
                (m.returnType isSubclassOf classOf<List<*>>()) && !m.isStatic && !m.isAbstract
        }.map { it.toHookPoint().copy(viewField = responseListField(it)?.name) }
        if (responses.isEmpty()) return@runCatching null

        fun itemMethods(name: String): List<Method> = loader.collectMethods(VIDEO_RELATE_ITEM_CLASS_CANDIDATES) { _, m ->
            m.name == name && m.parameterCount == 0 && m.isPublic && !m.isStatic && m.returnType != Void.TYPE
        }
        fun Class<*>.isRelateEnum() = isEnum && declaredFields.asSequence().filter(Field::isEnumConstant)
            .map { it.name.removePrefix("CARD_TYPE_").removePrefix("RELATE_CARD_TYPE_") }.any(VIDEO_RELATE_KNOWN_TYPE_NAMES::contains)
        fun List<ReasonMethodChain>.distinctChains() = distinctBy { c -> c.steps.joinToString("->") { it.label() } }

        val detailRelateFactory = KavaMemberLookup.classOrNull(loader, DETAIL_RELATE_SERVICE_CLASS)?.let(::selectDetailRelateComponentFactory)
        val detailRelateService = detailRelateFactory?.let { factory ->
            val itemCls = factory.parameterTypes.single()
            val fields = KavaMemberLookup.fields(itemCls, includeSuperclasses = true, makeAccessible = true) { !it.isStatic }.distinctBy(Field::toGenericString)
            val typeField = selectUniqueHighestScore(fields) { (if (it.name in DETAIL_RELATE_TYPE_MEMBER_NAMES) 4 else 0) + (if (it.type.isRelateEnum()) 3 else 0) }
            val methods = KavaMemberLookup.methods(itemCls, includeSuperclasses = true, makeAccessible = true) {
                it.parameterCount == 0 && it.isPublic && !it.isStatic && it.returnType != Void.TYPE
            }.distinctBy(Method::toGenericString)
            val typeGetter = selectUniqueHighestScore(methods) { (if (it.name in DETAIL_RELATE_TYPE_GETTER_NAMES) 4 else 0) + (if (it.returnType.isRelateEnum()) 3 else 0) }
            val titleGetter = selectUniqueHighestScore(methods.filter { it.returnType == classOf<String>() }) {
                when (it.name) { "getTitle" -> 4; "d" -> 3; else -> 0 }
            }
            DetailRelateServicePoint(factory.toHookPoint(), typeField?.name, typeGetter?.toHookPoint(), titleGetter?.toHookPoint())
        }

        fun reasonChain(prefix: List<Method>): ReasonMethodChain? {
            val last = prefix.lastOrNull() ?: return null
            val steps = if (last.returnType == classOf<String>()) prefix else {
                val text = last.returnType.uniqueGetter("getText", publicOnly = true) { it.returnType == classOf<String>() } ?: return null
                prefix + text
            }
            return if (steps.size in 1..3) ReasonMethodChain(steps.map { it.toHookPoint() }) else null
        }

        val cases = itemMethods("getCardCase").map { it.toHookPoint() }
        val gotos = itemMethods("getGoto").map { it.toHookPoint() }
        val types = itemMethods("getCardType").map { it.toHookPoint() }
        val relateTypes = itemMethods("getRelateCardType").filter { it.returnType.isEnum || it.returnType == classOf<String>() }.map { it.toHookPoint() }
        val sourceTypes = itemMethods("getFromSourceType").filter { it.returnType.isIntegralType() }.map { it.toHookPoint() }
        val sourceTypeChains = itemMethods("getBasicInfo").mapNotNull { g ->
            g.returnType.uniqueGetter("getFromSourceType", publicOnly = true) { it.returnType.isIntegralType() }
                ?.let { SourceTypeMethodChain(g.toHookPoint(), it.toHookPoint()) }
        }.distinctBy { it.itemGetter.label() + "->" + it.sourceTypeGetter.label() }
        val relateTypeValues = itemMethods("getRelateCardTypeValue").filter { it.returnType == classOf<Int>() || it.returnType == classOf<Int>(primitiveType = false) }.map { it.toHookPoint() }
        val directDurations = itemMethods("getDuration").filter { it.returnType == classOf<Long>() }.map { it.toHookPoint() }
        val durationChains = listOf("getAv", "getHistoryAv", "getAiCard").flatMap(::itemMethods).mapNotNull { g ->
            g.returnType.uniqueGetter("getDuration", publicOnly = true) { it.returnType == classOf<Long>() }
                ?.let { DurationMethodChain(g.toHookPoint(), it.toHookPoint()) }
        }.distinctBy { it.itemGetter.label() + "->" + it.durationGetter.label() }

        val playCountChains = listOf("getAv", "getAiCard").flatMap(::itemMethods).mapNotNull { g ->
            val stat = g.returnType.uniqueGetter("getStat", publicOnly = true) { it.returnType.isNonPrimitive() } ?: return@mapNotNull null
            val vt = stat.returnType.uniqueGetter("getVt", publicOnly = true) { it.returnType.isNonPrimitive() } ?: return@mapNotNull null
            val value = vt.returnType.uniqueGetter("getValue", publicOnly = true) { it.returnType.isIntegralType() } ?: return@mapNotNull null
            PlayCountMethodChain(g.toHookPoint(), stat.toHookPoint(), vt.toHookPoint(), value.toHookPoint())
        }.distinctBy { "${it.itemGetter.label()}->${it.statGetter.label()}->${it.vtGetter.label()}->${it.valueGetter.label()}" }

        val directReasons = listOf("getRcmdReason", "getRcmdReasonExtra", "getRcmdReasonStyle", "getBadge", "getBadgeStyle").flatMap(::itemMethods).mapNotNull { reasonChain(listOf(it)) }
        val nestedReasons = listOf("getAv" to "getRcmdReason", "getBangumi" to "getRcmdReason", "getResource" to "getRcmdReason", "getGame" to "getGameRcmdReason", "getSpecial" to "getRcmdReason")
            .flatMap { (c, r) -> itemMethods(c).mapNotNull { g -> g.returnType.uniqueGetter(r, publicOnly = true) { it.returnType != Void.TYPE }?.let { reasonChain(listOf(g, it)) } } }
        val serviceReasons = detailRelateFactory?.let(::selectDetailRelateServiceReasonGetter)?.let { listOf(ReasonMethodChain(listOf(it.toHookPoint()))) }.orEmpty()
        val reasonChains = (directReasons + nestedReasons + serviceReasons).distinctChains()

        val tagNameChains = (itemMethods("getTagName").map(::listOf) + itemMethods("getGame").mapNotNull { g ->
            g.returnType.uniqueGetter("getTagName", publicOnly = true) { it.returnType == classOf<String>() }?.let { listOf(g, it) }
        }).mapNotNull(::reasonChain).distinctChains()

        val authorPaths = itemMethods("getAuthor").map(::listOf) + itemMethods("getBasicInfo").mapNotNull { b ->
            b.returnType.uniqueGetter("getAuthor", publicOnly = true) { !it.returnType.isPrimitive }?.let { listOf(b, it) }
        }
        fun authorLeaf(name: String, accept: (Method) -> Boolean) = authorPaths.mapNotNull { path ->
            val cls = path.last().returnType
            val leafName = if (name == "getName" && cls.name == "com.bapis.bilibili.app.viewunite.common.Owner") "getTitle" else name
            cls.uniqueGetter(leafName, publicOnly = true, accept = accept)?.let { ReasonMethodChain((path + it).map { m -> m.toHookPoint() }) }
        }.distinctChains()
        val authorNameChains = authorLeaf("getName") { it.returnType == classOf<String>() }
        val authorMidChains = authorLeaf("getMid") { it.returnType.isIntegralType() }

        val commercialEvidenceChains = (
            listOf("hasCm", "hasCmStock", "hasMiniProgram").flatMap(::itemMethods).filter { it.returnType.isBooleanType() }.map { BooleanMethodChain(listOf(it.toHookPoint())) } +
                itemMethods("getThreePoint").mapNotNull { g ->
                    g.returnType.uniqueGetter("hasFeedback", publicOnly = true) { it.returnType.isBooleanType() }
                        ?.let { BooleanMethodChain(listOf(g.toHookPoint(), it.toHookPoint())) }
                }
            ).distinctBy { c -> c.steps.joinToString("->") { it.label() } }

        val publishTextChains = (
            itemMethods("getDesc").filter { it.returnType == classOf<String>() }.map { ReasonMethodChain(listOf(it.toHookPoint())) } +
                itemMethods("getBasicInfo").mapNotNull { b ->
                    b.returnType.uniqueGetter("getDesc", publicOnly = true) { it.returnType == classOf<String>() }
                        ?.let { ReasonMethodChain(listOf(b.toHookPoint(), it.toHookPoint())) }
                }
            ).distinctChains()

        if (listOf(cases, gotos, types, relateTypes, sourceTypes, sourceTypeChains, relateTypeValues, directDurations, durationChains, reasonChains, commercialEvidenceChains).all { it.isEmpty() }) {
            return@runCatching null
        }
        VideoRelatePoints(
            responses, cases, gotos, types, relateTypes, sourceTypes, sourceTypeChains, relateTypeValues,
            directDurations, durationChains, playCountChains, reasonChains, commercialEvidenceChains,
            authorNameChains, authorMidChains, tagNameChains, detailRelateService, publishTextChains
        )
    }.getOrNull()
}

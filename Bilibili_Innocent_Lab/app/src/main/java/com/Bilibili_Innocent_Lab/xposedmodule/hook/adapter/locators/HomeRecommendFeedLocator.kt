// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.locators

import android.os.Bundle
import com.Bilibili_Innocent_Lab.xposedmodule.hook.VersionAdapter.HomeRecommendFeedPoints
import com.Bilibili_Innocent_Lab.xposedmodule.hook.VersionAdapter.HookPoint
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.FeedbackGroupCopy
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.KavaMemberLookup
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.ref.classOf
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.ref.isAbstract
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.ref.isPublic
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.ref.isStatic
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.ref.isSubclassOf

/** 首页推荐（Pegasus）响应、卡片字段、三点反馈与竖屏跳转定位器。 */
internal object HomeRecommendFeedLocator {

    private const val HOME_DISLIKE_ITEM_CLASS = "com.bilibili.pegasus.data.card.DislikeItemData"
    private const val HOME_DISLIKE_REASON_CLASS = "com.bilibili.app.comm.list.common.data.DislikeReason"
    private const val HOME_DISLIKE_RECORD_CLASS = "com.bilibili.pegasus.data.card.DislikeRequestRecord"
    private const val HOME_PEGASUS_DATA_CLASS = "com.bilibili.pegasus.data.base.BasePegasusData"
    private const val HOME_FEEDBACK_ITEM_CLASS = "kntr.app.pegasus.feedbackdialog.model.FeedbackItem"
    private const val HOME_FEEDBACK_DIALOG_CLASS = "com.bilibili.pegasus.feedbackdialog.FeedbackDialogFragmentV5"
    private const val HOME_FEEDBACK_GROUP_CLASS = "kntr.app.pegasus.feedbackdialog.model.Feedback"
    private const val HOME_VERTICAL_INTENT_HANDLER_CLASS = "tv.danmaku.bili.ui.intent.IntentHandlerActivity"

    internal val PEGASUS_RESPONSE_CLASS_CANDIDATES = listOf("com.bilibili.pegasus.data.base.PegasusResponse")
    internal const val PEGASUS_HOLDER_DATA_CLASS = "com.bilibili.pegasus.PegasusHolderData"
    private val BASE_PEGASUS_DATA_CLASS_CANDIDATES = listOf("com.bilibili.pegasus.data.base.BasePegasusData")

    internal fun locate(loader: ClassLoader): HomeRecommendFeedPoints? = runCatching {
        val holder = KavaMemberLookup.classOrNull(loader, PEGASUS_HOLDER_DATA_CLASS) ?: return@runCatching null
        val holderType = holder.uniqueGetter("getHolderType") { it.returnType == classOf<String>() } ?: return@runCatching null
        val responseGetters = loader.collectHookPoints(PEGASUS_RESPONSE_CLASS_CANDIDATES) { _, m ->
            m.name == "getItems" && m.parameterCount == 0 && (m.returnType isSubclassOf classOf<List<*>>()) && !m.isStatic && !m.isAbstract
        }
        if (responseGetters.isEmpty()) return@runCatching null

        val base = loader.firstClass(BASE_PEGASUS_DATA_CLASS_CANDIDATES) ?: holder
        fun str(name: String) = base.uniqueGetter(name) { it.returnType == classOf<String>() }?.toHookPoint()
        fun token(name: String) = base.uniqueGetter(name) { it.returnType == classOf<String>() || it.returnType.isEnum }?.toHookPoint()
        val uri = str("getUri") ?: return@runCatching null

        val argsGetter = base.uniqueGetter("getArgs", publicOnly = true)
        val argsCls = argsGetter?.returnType
        val playerArgsGetter = base.uniqueGetter("getPlayerArgs", publicOnly = true)
        val playerArgsCls = playerArgsGetter?.returnType
        val playerArgsDurationGetter = playerArgsCls?.uniqueGetter("getDuration", publicOnly = true) { it.returnType.isIntegralType() }
        val playerArgsDurationField = playerArgsCls?.let { cls ->
            KavaMemberLookup.declaredFields(cls, makeAccessible = true) { f ->
                (f.type == classOf<Int>() || f.type == classOf<Long>()) && f.isPublic && !f.isStatic && f.annotations.any { ann ->
                    val ac = ann.annotationClass.java
                    val attr = when (ac.name) {
                        "com.google.gson.annotations.SerializedName" -> "value"
                        "com.alibaba.fastjson.annotation.JSONField" -> "name"
                        else -> null
                    } ?: return@any false
                    runCatching { ac.getMethod(attr).invoke(ann) as? String }.getOrNull() == "duration"
                }
            }.singleOrNull()
        }

        // 三点面板"不感兴趣"落点：收敛到未混淆的 DislikeItemData / FeedbackItem / Feedback 分组模型。
        val dislikeCls = KavaMemberLookup.classOrNull(loader, HOME_DISLIKE_ITEM_CLASS)
        fun dislikeSetter(name: String, paramName: String) = dislikeCls?.uniqueMethod(includeSupers = false) {
            it.name == name && it.parameterCount == 1 && !it.isStatic && it.parameterTypes[0].name == paramName
        }?.toHookPoint()

        val fbItemCls = KavaMemberLookup.classOrNull(loader, HOME_FEEDBACK_ITEM_CLASS)
        val fbItemCtor = fbItemCls?.let { owner ->
            KavaMemberLookup.declaredConstructors(owner) { c ->
                c.parameterTypes.none { it.name == "kotlin.jvm.internal.DefaultConstructorMarker" }
            }.maxByOrNull { it.parameterCount }?.let { HookPoint(HOME_FEEDBACK_ITEM_CLASS, "<init>", it.parameterTypes.map { p -> p.name }) }
        }
        val fbDialogCreate = KavaMemberLookup.classOrNull(loader, HOME_FEEDBACK_DIALOG_CLASS)?.let { owner ->
            KavaMemberLookup.methodOrNull(owner, "onCreate", classOf<Bundle>())?.takeIf { it.declaringClass == owner && !it.isStatic }?.toHookPoint()
        }
        val fbGroupCls = KavaMemberLookup.classOrNull(loader, HOME_FEEDBACK_GROUP_CLASS)
        val fbGroupItems = fbGroupCls?.uniqueGetter("getItems", includeSupers = false) { it.returnType isSubclassOf classOf<List<*>>() }
        val fbGroupTitle = fbGroupCls?.uniqueGetter("getTitle", includeSupers = false) { it.returnType == classOf<String>() }
        val fbGroupStyle = fbGroupCls?.uniqueGetter("getStyle", includeSupers = false) { it.returnType.isEnum }
        val fbGroupCopy = fbGroupStyle?.let { FeedbackGroupCopy.resolve(it.declaringClass, it.returnType)?.method }

        val intentHandlerOnCreate = KavaMemberLookup.classOrNull(loader, HOME_VERTICAL_INTENT_HANDLER_CLASS)
            ?.takeIf { it.hasSuperclassNamed("android.app.Activity") }?.let { owner ->
                KavaMemberLookup.methodOrNull(owner, "onCreate", classOf<Bundle>())
                    ?.takeIf { it.declaringClass == owner && it.returnType == Void.TYPE && !it.isStatic }?.toHookPoint()
            }

        HomeRecommendFeedPoints(
            responseItemGetters = responseGetters,
            holderTypeGetter = holderType.toHookPoint(),
            bizTypeGetter = token("getBizType"),
            adInfoGetter = base.uniqueGetter("getAdInfo", publicOnly = true)?.toHookPoint(),
            cardTypeGetter = str("getCardType"), cardGotoGetter = str("getCardGoto"), goToGetter = str("getGoTo"),
            uriGetter = uri, paramGetter = str("getParam"), titleGetter = str("getTitle"),
            subtitleGetter = str("getSubtitle"), descGetter = str("getDesc"),
            playerArgsGetter = playerArgsGetter?.toHookPoint(),
            playerArgsDurationField = playerArgsDurationField?.name,
            playerArgsDurationGetter = playerArgsDurationGetter?.toHookPoint(),
            argsGetter = argsGetter?.toHookPoint(),
            argsTidGetter = argsCls?.uniqueGetter("getTid", publicOnly = true) { it.returnType.isIntegralType() }?.toHookPoint(),
            argsTnameGetter = argsCls?.uniqueGetter("getTname", publicOnly = true) { it.returnType == classOf<String>() }?.toHookPoint(),
            argsRidGetter = argsCls?.uniqueGetter("getRid", publicOnly = true) { it.returnType.isIntegralType() }?.toHookPoint(),
            dislikeReasonSetter = dislikeSetter("setSelectedDislikeReason", HOME_DISLIKE_REASON_CLASS),
            dislikeRecordSetter = dislikeSetter("setDislikeRequestRecord", HOME_DISLIKE_RECORD_CLASS),
            dislikeAnchorGetter = dislikeCls?.uniqueGetter("getDislikeAnchor") { it.returnType.name == HOME_PEGASUS_DATA_CLASS }?.toHookPoint(),
            dislikeTypeGetter = dislikeCls?.uniqueGetter("getSelectedDislikeType") { it.returnType.isEnum }?.toHookPoint(),
            feedbackItemExtendGetter = fbItemCls?.uniqueGetter("getExtend", includeSupers = false) { it.returnType == classOf<String>() }?.toHookPoint(),
            feedbackItemIdGetter = fbItemCls?.uniqueGetter("getId", includeSupers = false) { it.returnType.isIntegralType() }?.toHookPoint(),
            feedbackDialogFragmentCreate = fbDialogCreate,
            feedbackGroupItemsGetter = fbGroupItems?.toHookPoint(),
            feedbackGroupStyleGetter = fbGroupStyle?.toHookPoint(),
            feedbackGroupTitleGetter = fbGroupTitle?.toHookPoint(),
            feedbackGroupCopy = fbGroupCopy?.toHookPoint(),
            feedbackItemConstructor = fbItemCtor,
            feedbackItemTitleGetter = fbItemCls?.uniqueGetter("getTitle", includeSupers = false) { it.returnType == classOf<String>() }?.toHookPoint(),
            feedbackItemTypeGetter = fbItemCls?.uniqueGetter("getType", includeSupers = false) { it.returnType.isEnum }?.toHookPoint(),
            feedbackItemOnClickGetter = fbItemCls?.uniqueGetter("getOnClick", includeSupers = false)?.toHookPoint(),
            argsUpIdGetter = argsCls?.uniqueGetter("getUpId", publicOnly = true) { it.returnType.isIntegralType() }?.toHookPoint(),
            argsUpNameGetter = argsCls?.uniqueGetter("getUpName", publicOnly = true) { it.returnType == classOf<String>() }?.toHookPoint(),
            intentHandlerOnCreate = intentHandlerOnCreate
        )
    }.getOrNull()
}

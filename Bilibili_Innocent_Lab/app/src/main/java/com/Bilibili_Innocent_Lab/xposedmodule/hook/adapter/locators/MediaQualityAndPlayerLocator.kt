// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.locators

import android.content.Context
import android.os.Bundle
import com.Bilibili_Innocent_Lab.xposedmodule.hook.VersionAdapter.HookPoint
import com.Bilibili_Innocent_Lab.xposedmodule.hook.VersionAdapter.PausePoints
import com.Bilibili_Innocent_Lab.xposedmodule.hook.VersionAdapter.PgcAutoActivityPopupPoints
import com.Bilibili_Innocent_Lab.xposedmodule.hook.VersionAdapter.PlayerInteractiveFamilySpec
import com.Bilibili_Innocent_Lab.xposedmodule.hook.VersionAdapter.PlayerInteractiveGuideFamily
import com.Bilibili_Innocent_Lab.xposedmodule.hook.VersionAdapter.PlayerInteractiveOverlayPoints
import com.Bilibili_Innocent_Lab.xposedmodule.hook.VersionAdapter.PlayerPortraitPoints
import com.Bilibili_Innocent_Lab.xposedmodule.hook.VersionAdapter.PlayerQualityPoints
import com.Bilibili_Innocent_Lab.xposedmodule.hook.VersionAdapter.PlayerStatusBarPoints
import com.Bilibili_Innocent_Lab.xposedmodule.hook.VersionAdapter.SplashAdPoints
import com.Bilibili_Innocent_Lab.xposedmodule.hook.VersionAdapter.SplashItemSignalPoint
import com.Bilibili_Innocent_Lab.xposedmodule.hook.VersionAdapter.TeenagersModePoints
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.AdaptResultValidator
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.PgcAutoActivityPopupLocator
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.StoryQualityLocator
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.KavaMemberLookup
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.ref.classOf
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.ref.isAbstract
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.ref.isPublic
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.ref.isStatic
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.ref.isSubclassOf
import java.lang.reflect.Method

/** 播放器、媒体默认画质、更新阻断、开屏广告与青少年模式定位器。 */
internal object MediaQualityAndPlayerLocator {

    internal val EMPTY_PAUSE_POINTS = PausePoints(emptyList(), null, null, null)
    internal const val BILI_UPGRADE_INFO_CLASS = "tv.danmaku.bili.update.model.BiliUpgradeInfo"

    // 已按包装层、真实调用与方法体逐构建验真；9.19–9.25 根包短名仅在对应构建使用。
    internal val VERIFIED_MEDIA_OWNERS = mapOf(
        9180100 to ("zy1.c" to "qA1.g"), 9180200 to ("yy1.c" to "pA1.h"), 9180300 to ("zy1.c" to "qA1.h"),
        9190200 to ("gwx1" to "rnr1"), 9190400 to ("gwx1" to "rnr1"),
        9200100 to ("lr72" to "mg12"), 9200200 to ("rt72" to "oh12"), 9200300 to ("jv72" to "wj12"),
        9210100 to ("jg72" to "t612"), 9210200 to ("dd72" to "l212"), 9210300 to ("dd72" to "l212"),
        9220200 to ("uv82" to "ed22"), 9220300 to ("bv82" to "hc22"),
        9230300 to ("wz92" to "na32"),
        9240200 to ("mx92" to "p632"), 9240300 to ("sy92" to "k532"),
        9250200 to ("okb2" to "nm42"), 9250300 to ("imb2" to "rn42")
    )

    internal val BLOCK_UPDATE_OWNER_CANDIDATES = listOf(
        "Bx1.c", "Gs1.c", "rs1.c", "ss1.c", "Dr1.c", "ar1.c", "gr1.c", "qq1.c", "mq1.c",
        "Ip1.c", "Ro1.c", "Sn1.c", "Wm1.c", "wm1.c", "dl1.c", "Uj1.c", "Ch1.c", "kh1.c", "ih1.c",
        "Xg1.c", "Lg1.c", "Kg1.c", "od1.c", "Sb1.c", "xb1.c", "Pa1.c", "si6.c", "oe6.c", "vd6.c",
        "id6.c", "wc6.c", "xc6.c", "aa6.c", "o56.c"
    )

    internal const val PLAYER_QUALITY_LEGACY_HELPER_CLASS = "com.bilibili.playerbizcommon.utils.PlayerSettingHelper"

    internal val PLAYER_DEFAULT_QUALITY_CLASS_CANDIDATES = listOf(
        "tz1.h", "xu1.h", "iu1.h", "ju1.h", "ut1.h", "Rs1.j", "Xs1.j", "is1.h", "es1.i",
        "Ar1.l", "Jq1.l", "Kp1.l", "Oo1.i", "oo1.g", "Vm1.i", "Kl1.j", "tj1.g", "bj1.i", "Zi1.h",
        "Oi1.f", "Ci1.f", "Bi1.f", "Ze1.h", "Dd1.h", "hd1.h", "zc1.h", "dm6.h", "zh6.h", "gh6.h", "tg6.h", "hg6.h",
        PLAYER_QUALITY_LEGACY_HELPER_CLASS
    )

    private val PLAYER_SHARED_CLASS_CANDIDATES = mapOf(
        "stream_info" to listOf("com.bapis.bilibili.playershared.StreamInfo"),
        "dash_video" to listOf("com.bapis.bilibili.playershared.DashVideo"),
        "video_vod" to listOf("com.bapis.bilibili.playershared.VideoVod"),
        "vod_info" to listOf("com.bapis.bilibili.playershared.VodInfo")
    )

    internal val PLAYER_PORTRAIT_CLASS_CANDIDATES = listOf("com.bilibili.app.gemini.player.widget.story.GeminiPlayerFullStoryWidget")
    internal val PLAYER_DETAIL_ACTIVITY_CLASS_CANDIDATES = listOf("com.bilibili.ship.theseus.detail.UnitedBizDetailsActivity")
    internal const val PLAYER_INTERACTIVE_DM_MOSS_CLASS = "com.bapis.bilibili.community.service.dm.v1.DMMoss"
    internal const val PLAYER_INTERACTIVE_DM_REPLY_CLASS = "com.bapis.bilibili.community.service.dm.v1.DmViewReply"
    internal const val PLAYER_INTERACTIVE_DM_COMMAND_CLASS = "com.bapis.bilibili.community.service.dm.v1.Command"
    internal const val PLAYER_INTERACTIVE_DM_REPLY_CLEAR = "clearCommand"
    internal const val PLAYER_INTERACTIVE_DM_ACTIVITY_META_CLEAR = "clearActivityMeta"

    internal val PLAYER_INTERACTIVE_MOSS_FAMILIES = listOf(
        PlayerInteractiveFamilySpec(
            diagnosticFamilyId = "legacy",
            mossClassName = "com.bapis.bilibili.app.view.v1.ViewMoss",
            replyClassName = "com.bapis.bilibili.app.view.v1.ViewProgressReply",
            guideClassName = "com.bapis.bilibili.app.view.v1.VideoGuide",
            clearNames = listOf("clearAttention", "clearCommandDms", "clearContractCard", "clearOperationCard", "clearOperationCardNew", "clearCardsSecond")
        ),
        PlayerInteractiveFamilySpec(
            diagnosticFamilyId = "unified",
            mossClassName = "com.bapis.bilibili.app.viewunite.v1.ViewMoss",
            replyClassName = "com.bapis.bilibili.app.viewunite.v1.ViewProgressReply",
            guideClassName = "com.bapis.bilibili.app.viewunite.v1.VideoGuide",
            // 章节点 clearVideoPoint 必须保留，永远不进名单。
            clearNames = listOf("clearContractCard", "clearMaterial", "clearRightMaterial"),
            dmClassName = "com.bapis.bilibili.app.viewunite.v1.DmResource",
            dmClearNames = listOf("clearAttention", "clearCards", "clearCommandDms")
        )
    )

    internal val PLAYER_INTERACTIVE_CANDIDATE_CLASSES =
        PLAYER_INTERACTIVE_MOSS_FAMILIES.flatMap { listOf(it.mossClassName, it.replyClassName, it.guideClassName) } +
            listOf(PLAYER_INTERACTIVE_DM_MOSS_CLASS, PLAYER_INTERACTIVE_DM_REPLY_CLASS, PLAYER_INTERACTIVE_DM_COMMAND_CLASS)

    internal val TEENAGERS_MODE_ACTIVITY_CANDIDATES = listOf(
        "com.bilibili.teenagersmode.ui.TeenagersModeDialogActivity",
        "com.bilibili.app.preferences.TeenagersModeDialogActivity",
        "tv.danmaku.bili.ui.teenagersmode.TeenagersModeDialogActivity"
    )

    internal val SPLASH_RESPONSE_CLASS_CANDIDATES = listOf(
        "tv.danmaku.bili.splash.ad.model.SplashListResponse", "tv.danmaku.bili.splash.ad.model.SplashShowResponse",
        "tv.danmaku.bili.ui.splash.SplashData", "tv.danmaku.bili.ui.splash.ad.model.SplashData",
        "tv.danmaku.bili.ui.splash.ShowSplashData", "tv.danmaku.bili.ui.splash.ad.model.SplashShowData"
    )
    internal val SPLASH_LIST_GETTER_NAMES = setOf("getSplashList", "getStrategyList", "getShowList", "getAdList")
    internal val SPLASH_ITEM_CLASS_CANDIDATES = listOf(
        "com.bapis.bilibili.app.splash.v1.SplashItem",
        "tv.danmaku.bili.splash.ad.model.SplashItem",
        "tv.danmaku.bili.ui.splash.ad.model.SplashItem"
    )

    internal fun usesLegacyQualityHelper(points: PlayerQualityPoints): Boolean =
        points.defaultQualityMethod?.className == PLAYER_QUALITY_LEGACY_HELPER_CLASS

    internal fun locateBlockUpdate(loader: ClassLoader, hostVersionCode: Int? = null): HookPoint? = runCatching {
        val upgradeInfo = KavaMemberLookup.classOrNull(loader, BILI_UPGRADE_INFO_CLASS) ?: return@runCatching null
        fun upgradeMethods(owner: Class<*>) = KavaMemberLookup.declaredMethods(owner, makeAccessible = true) {
            !it.isStatic && !it.isAbstract && !it.isBridge && !it.isSynthetic &&
                it.returnType == upgradeInfo && it.parameterTypes.contentEquals(arrayOf(classOf<Context>()))
        }
        hostVersionCode?.let { VERIFIED_MEDIA_OWNERS[it]?.first }?.let { verified ->
            val owner = KavaMemberLookup.classOrNull(loader, verified) ?: return@runCatching null
            return@runCatching upgradeMethods(owner).singleOrNull()?.takeIf { it.name == "a" }?.toHookPoint()
        }
        for (ownerName in BLOCK_UPDATE_OWNER_CANDIDATES) {
            val owner = KavaMemberLookup.classOrNull(loader, ownerName) ?: continue
            val candidates = upgradeMethods(owner)
            if (candidates.isEmpty()) continue
            val ifaceSigs = owner.interfaces.flatMap { KavaMemberLookup.declaredMethods(it).map { m -> m.name to m.parameterTypes.toList() } }.toSet()
            val leaves = candidates.filter { (it.name to it.parameterTypes.toList()) !in ifaceSigs }
            val selected = leaves.singleOrNull() ?: candidates.takeIf { leaves.isEmpty() }?.singleOrNull() ?: continue
            return@runCatching selected.toHookPoint()
        }
        null
    }.getOrNull()

    internal fun locateDefaultVideoQuality(
        loader: ClassLoader, assisted: Method? = null, hostVersionCode: Int? = null
    ): PlayerQualityPoints? = runCatching {
        val verifiedOwner = hostVersionCode?.let { VERIFIED_MEDIA_OWNERS[it]?.second }
        val defaultMethod = assisted ?: if (verifiedOwner != null) {
            KavaMemberLookup.classOrNull(loader, verifiedOwner)?.uniqueMethod(includeSupers = false) {
                it.isStatic && !it.isAbstract && !it.isBridge && !it.isSynthetic && it.parameterCount == 0 && it.returnType == classOf<Int>()
            }?.takeIf { it.name == "a" }
        } else {
            PLAYER_DEFAULT_QUALITY_CLASS_CANDIDATES.firstNotNullOfOrNull { name ->
                KavaMemberLookup.classOrNull(loader, name)?.uniqueMethod(includeSupers = false) {
                    !it.isAbstract && !it.isBridge && !it.isSynthetic && it.parameterCount == 0 &&
                        it.returnType == classOf<Int>() && it.name in setOf("a", "c", "getDefaultQuality")
                }
            }
        }
        val story = StoryQualityLocator.direct(loader)
        if (defaultMethod == null && story == null) return@runCatching null

        fun shared(key: String) = loader.firstClass(PLAYER_SHARED_CLASS_CANDIDATES[key].orEmpty())
        fun hasPublicNoArg(owner: Class<*>?, vararg names: String) = owner != null &&
            KavaMemberLookup.methods(owner, includeSuperclasses = true, makeAccessible = true) {
                !it.isStatic && it.isPublic && it.parameterCount == 0 && it.name in names
            }.isNotEmpty()

        val stream = shared("stream_info"); val dash = shared("dash_video"); val vod = shared("video_vod"); val info = shared("vod_info")
        val caps = buildList {
            if (hasPublicNoArg(stream, "getQuality") || hasPublicNoArg(vod, "getQn") || hasPublicNoArg(info, "getQuality")) add("stream_quality")
            if (hasPublicNoArg(stream, "getNeedVip", "getVipFree")) add("vip_entitlement")
            if (hasPublicNoArg(dash, "getCodecid") || hasPublicNoArg(info, "getVideoCodecid")) add("codec")
        }
        PlayerQualityPoints(defaultMethod?.toHookPoint(), caps, story)
    }.getOrNull()

    internal fun locateDefaultInstanceGetter(owner: Class<*>): Method? = owner.defaultInstanceMethod()

    internal fun locatePlayerInteractiveOverlays(loader: ClassLoader): PlayerInteractiveOverlayPoints? = runCatching {
        val families = ArrayList<PlayerInteractiveGuideFamily>(PLAYER_INTERACTIVE_MOSS_FAMILIES.size)
        val mossExecutes = ArrayList<HookPoint>(PLAYER_INTERACTIVE_MOSS_FAMILIES.size)
        val mossAsync = ArrayList<HookPoint>(PLAYER_INTERACTIVE_MOSS_FAMILIES.size)
        fun locateMoss(moss: Class<*>?, reply: Class<*>, sync: String, async: String) {
            val methods = moss?.let { KavaMemberLookup.declaredMethods(it, makeAccessible = true) } ?: return
            methods.singleOrNull { !it.isStatic && it.name == sync && it.parameterCount == 1 && it.returnType == reply }?.let { mossExecutes += it.toHookPoint() }
            methods.singleOrNull {
                !it.isStatic && it.name == async && it.parameterCount == 2 && it.returnType == Void.TYPE &&
                    it.parameterTypes[1].name == "com.bilibili.lib.moss.api.MossResponseHandler"
            }?.let { mossAsync += it.toHookPoint() }
        }
        fun clearMethods(owner: Class<*>?, names: List<String>) = if (owner == null) emptyList() else names.mapNotNull { name ->
            owner.exactNoArg(name) { it.returnType == Void.TYPE && it.name != AdaptResultValidator.PLAYER_INTERACTIVE_PRESERVED_VIDEO_POINT_CLEAR }
        }

        PLAYER_INTERACTIVE_MOSS_FAMILIES.forEach { spec ->
            val reply = KavaMemberLookup.classOrNull(loader, spec.replyClassName) ?: return@forEach
            val guide = KavaMemberLookup.classOrNull(loader, spec.guideClassName)
            val dmClass = spec.dmClassName?.let { KavaMemberLookup.classOrNull(loader, it) }
            val dmGetter = dmClass?.let { dm -> reply.exactNoArg("getDm") { it.returnType == dm } }
            val dmClears = if (dmClass == null || dmGetter == null) emptyList() else clearMethods(dmClass, spec.dmClearNames)
            families += PlayerInteractiveGuideFamily(
                replyClassName = spec.replyClassName,
                guideGetter = reply.exactNoArg("getVideoGuide") { it.returnType == guide }?.toHookPoint(),
                guideClears = clearMethods(guide, spec.clearNames).map { it.toHookPoint() },
                guideDefault = guide?.defaultInstanceMethod()?.toHookPoint(),
                dmGetter = if (dmClears.isEmpty()) null else dmGetter?.toHookPoint(),
                dmClears = dmClears.map { it.toHookPoint() },
                dmDefault = dmClass?.defaultInstanceMethod()?.toHookPoint()
            )
            locateMoss(KavaMemberLookup.classOrNull(loader, spec.mossClassName), reply, "executeViewProgress", "viewProgress")
        }

        val dmReply = KavaMemberLookup.classOrNull(loader, PLAYER_INTERACTIVE_DM_REPLY_CLASS)
        val dmCommand = KavaMemberLookup.classOrNull(loader, PLAYER_INTERACTIVE_DM_COMMAND_CLASS)
        val cmdGetter = dmReply?.exactNoArg("getCommand") { dmCommand == null || it.returnType == dmCommand }
        val cmdClear = dmReply?.exactNoArg(PLAYER_INTERACTIVE_DM_REPLY_CLEAR) { it.returnType == Void.TYPE }
        val activityClear = dmReply?.exactNoArg(PLAYER_INTERACTIVE_DM_ACTIVITY_META_CLEAR) { it.returnType == Void.TYPE }
        val dmMoss = KavaMemberLookup.classOrNull(loader, PLAYER_INTERACTIVE_DM_MOSS_CLASS)
        if (dmMoss != null && dmReply != null) locateMoss(dmMoss, dmReply, "executeDmView", "dmView")

        if (families.isEmpty() && cmdClear == null) return@runCatching null
        PlayerInteractiveOverlayPoints(
            families, mossExecutes.distinctBy { it.label() }, cmdGetter?.toHookPoint(), cmdClear?.toHookPoint(),
            dmCommand?.defaultInstanceMethod()?.toHookPoint(), activityClear?.toHookPoint(), mossAsync.distinctBy { it.label() }
        )
    }.getOrNull()

    internal fun locatePgcAutoActivityPopup(loader: ClassLoader): PgcAutoActivityPopupPoints? = PgcAutoActivityPopupLocator.locate(loader)

    internal fun locatePlayerPortrait(loader: ClassLoader): PlayerPortraitPoints? = runCatching {
        loader.loadClasses(PLAYER_PORTRAIT_CLASS_CANDIDATES).filter { it.hasSuperclassNamed("android.view.View") }
            .mapNotNull { o -> KavaMemberLookup.methodOrNull(o, "setVisibility", classOf<Int>())?.takeIf { it.declaringClass == o && it.returnType == Void.TYPE } }
            .distinctBy(Method::toGenericString).map { it.toHookPoint() }.toList().takeIf { it.isNotEmpty() }?.let(::PlayerPortraitPoints)
    }.getOrNull()

    private fun declaredActivityOnCreate(loader: ClassLoader, candidates: List<String>): List<HookPoint> =
        loader.loadClasses(candidates).filter { it.hasSuperclassNamed("android.app.Activity") }
            .mapNotNull { o -> KavaMemberLookup.methodOrNull(o, "onCreate", classOf<Bundle>())?.takeIf { !it.isStatic && it.declaringClass == o && it.returnType == Void.TYPE } }
            .distinctBy(Method::toGenericString).map { it.toHookPoint() }.toList()

    internal fun locatePlayerStatusBar(loader: ClassLoader): PlayerStatusBarPoints? = runCatching {
        declaredActivityOnCreate(loader, PLAYER_DETAIL_ACTIVITY_CLASS_CANDIDATES).takeIf { it.isNotEmpty() }?.let(::PlayerStatusBarPoints)
    }.getOrNull()

    internal fun locatePausePoints(loader: ClassLoader): PausePoints {
        fun method(cls: String, name: String, pred: (Method) -> Boolean) =
            KavaMemberLookup.classOrNull(loader, cls)?.uniqueMethod(includeSupers = false) { it.name == name && pred(it) }?.toHookPoint()
        val requests = listOfNotNull(
            method("kntr.app.ad.biz.videodetail.pausedpage.AdPausedPageApi\$requestPausedPage\$2", "invokeSuspend") { !it.isStatic && it.parameterCount == 1 },
            method("com.bilibili.ship.theseus.united.page.pausedpage.PausedPageService\$requestPausedPageData\$2", "invokeSuspend") { !it.isStatic && it.parameterCount == 1 }
        )
        return PausePoints(
            requestMethods = requests,
            // 9.15+ 已有现代协程请求载体时，ui.g 是 R8 随机分配的 Compose 点击/提示 lambda，不再作为旧版回调计入。
            legacyCallback = if (requests.isEmpty()) {
                method("kntr.app.ad.biz.videodetail.pausedpage.ui.g", "invoke") { !it.isStatic && it.parameterCount == 0 }
            } else null,
            panelShow = method("com.bilibili.ship.theseus.united.page.ad.AdPanelRepository", "showPanel") { !it.isStatic && it.parameterCount >= 2 },
            countdown = method("com.bilibili.ship.theseus.united.page.pausedpage.PausedPageService\$showPauseBarCountdownToast\$3", "invokeSuspend") { !it.isStatic && it.parameterCount == 1 }
        )
    }

    internal fun locateSplashAds(loader: ClassLoader): SplashAdPoints? = runCatching {
        val getters = loader.collectMethods(SPLASH_RESPONSE_CLASS_CANDIDATES) { _, m ->
            !m.isStatic && !m.isAbstract && m.parameterCount == 0 && m.name in SPLASH_LIST_GETTER_NAMES && (m.returnType isSubclassOf classOf<List<*>>())
        }
        if (getters.isEmpty()) return@runCatching null
        val itemClasses = (getters.mapNotNull { it.genericReturnType.singleTypeArgRawClass()?.takeIf { c -> c != classOf<Any>() } } +
            loader.loadClasses(SPLASH_ITEM_CLASS_CANDIDATES).toList()).distinctBy { it.name }
        val signals = itemClasses.flatMap { cls ->
            AdaptResultValidator.SPLASH_SIGNAL_METHOD_NAMES.flatMap { (role, names) ->
                KavaMemberLookup.methods(cls, includeSuperclasses = true, makeAccessible = true) { m ->
                    !m.isStatic && m.isPublic && m.parameterCount == 0 && m.name in names && when (role) {
                        "is_ad", "is_ad_loc" -> m.returnType.isBooleanType()
                        "cm_mark", "card_type", "server_type" -> m.returnType.isIntegralType()
                        else -> m.returnType == classOf<String>()
                    }
                }.map { SplashItemSignalPoint(role, it.toHookPoint()) }
            }
        }.distinctBy { "${it.role}|${it.getter.label()}" }
        SplashAdPoints(getters.map { it.toHookPoint() }, signals)
    }.getOrNull()

    internal fun locateTeenagersMode(loader: ClassLoader): TeenagersModePoints? = runCatching {
        declaredActivityOnCreate(loader, TEENAGERS_MODE_ACTIVITY_CANDIDATES).takeIf { it.isNotEmpty() }?.let(::TeenagersModePoints)
    }.getOrNull()
}

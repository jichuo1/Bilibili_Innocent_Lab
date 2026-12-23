// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature

import com.Bilibili_Innocent_Lab.xposedmodule.runtime.KavaMemberLookup
import java.lang.reflect.Method
import java.lang.reflect.Modifier

/**
 * 客户端卡片的稳定业务语义。这里只保存公开协议可交叉验证的类别，不保存宿主对象，
 * 也不在运行期扫描对象图。未知或证据不足时返回空集合，由调用方继续走原有判定或放行。
 */
internal enum class HostContentKind {
    ADVERTISEMENT,
    PICTURE,
    GAME,
    LIVE,
    COURSE,
    VERTICAL,
    LARGE,
    BANGUMI,
    SPECIAL
}

internal data class HostContentSignals(
    val holderType: String? = null,
    val bizType: String? = null,
    val cardType: String? = null,
    val cardCase: String? = null,
    val cardGoto: String? = null,
    val goTo: String? = null,
    val uri: String? = null,
    val param: String? = null,
    val title: String? = null,
    val subtitle: String? = null,
    val desc: String? = null,
    val relateCardType: String? = null,
    val fromSourceType: Long? = null,
    val relateCardTypeValue: Int? = null,
    val hasAdInfo: Boolean = false,
    val hasCommercialPayload: Boolean = false
)

/**
 * 首页 app-card 与详情页 view/viewunite 卡片共享的多证据分类器。
 *
 * 分类只使用精确枚举、路由和商业对象存在性；标题只在已经确认商业对象存在时辅助识别
 * 游戏推广，避免把“游戏开发纪录片”“直播录像”等普通视频误删。
 */
internal object HostContentSemanticClassifier {
    /** 首页大卡轮播只接受公开协议中的精确 BANNER_V8 类型，不按标题或模糊路由猜测。 */
    fun isHomeBanner(signals: HostContentSignals): Boolean =
        normalizedToken(signals.holderType) == HOME_BANNER_TOKEN ||
            normalizedToken(signals.bizType) == HOME_BANNER_TOKEN ||
            normalizedToken(signals.cardType) == HOME_BANNER_TOKEN ||
            normalizedToken(signals.cardGoto) == HOME_BANNER_TOKEN ||
            normalizedToken(signals.goTo) == HOME_BANNER_TOKEN

    /**
     * 首页推荐信息流标准广告（cm_v2）：HAR 实证 `card_type=cm_v2/card_goto=ad_web_s`，
     * 顶层无标题/封面/uri，真文案藏在 `ad_info.creative_content`。只认 cardType 精确值，
     * 与伪装成视频/直播/番剧的带 ad_info 卡无关。
     */
    fun isCmV2(signals: HostContentSignals): Boolean =
        normalizedToken(signals.cardType) == CM_V2_TOKEN

    fun classify(signals: HostContentSignals): Set<HostContentKind> = buildSet {
        classifyInto(signals, this)
    }

    /** 向当前响应私有集合追加，不清空、不保存 destination，保持原分类及插入顺序。 */
    internal fun classifyInto(signals: HostContentSignals, destination: MutableSet<HostContentKind>) {
        classifyFieldsInto(
            holderType = signals.holderType,
            bizType = signals.bizType,
            cardType = signals.cardType,
            cardCase = signals.cardCase,
            cardGoto = signals.cardGoto,
            goTo = signals.goTo,
            uri = signals.uri,
            param = signals.param,
            title = signals.title,
            subtitle = signals.subtitle,
            desc = signals.desc,
            relateCardType = signals.relateCardType,
            fromSourceType = signals.fromSourceType,
            relateCardTypeValue = signals.relateCardTypeValue,
            hasAdInfo = signals.hasAdInfo,
            hasCommercialPayload = signals.hasCommercialPayload,
            destination = destination
        )
    }

    /**
     * 零临时 `HostContentSignals` / `List` 分配的分类入口：供高频信息流直接传入已缓存字段，
     * 与 [classifyInto] 产出完全一致的 [HostContentKind] 集合与插入顺序。
     */
    internal fun classifyFieldsInto(
        holderType: String? = null,
        bizType: String? = null,
        cardType: String? = null,
        cardCase: String? = null,
        cardGoto: String? = null,
        goTo: String? = null,
        uri: String? = null,
        param: String? = null,
        title: String? = null,
        subtitle: String? = null,
        desc: String? = null,
        relateCardType: String? = null,
        fromSourceType: Long? = null,
        relateCardTypeValue: Int? = null,
        hasAdInfo: Boolean = false,
        hasCommercialPayload: Boolean = false,
        destination: MutableSet<HostContentKind>
    ) {
        val tHolder = normalizedToken(holderType)
        val tBiz = normalizedToken(bizType)
        val tCardType = normalizedToken(cardType)
        val tCardCase = normalizedToken(cardCase)
        val tCardGoto = normalizedToken(cardGoto)
        val tGoTo = normalizedToken(goTo)
        val relatedType = normalizedToken(relateCardType)

        val isRelatedPromotionSource =
            fromSourceType == RELATED_PROMOTION_SOURCE_TYPE
        val isRelatedPromotionType = relatedType in RELATED_PROMOTION_TOKENS ||
            relateCardTypeValue in RELATED_PROMOTION_TYPE_VALUES
        val normUri = if (uri.isNullOrBlank()) "" else uri.trim().lowercase()
        val normParam = if (param.isNullOrBlank()) "" else param.trim().lowercase()

        if (hasAdInfo || hasCommercialPayload ||
            isRelatedPromotionSource ||
            relatedType in RELATED_COMMERCIAL_TOKENS ||
            relateCardTypeValue in RELATED_COMMERCIAL_TYPE_VALUES ||
            anyToken(tHolder, tBiz, tCardType, tCardCase, tCardGoto, tGoTo, relatedType, ::isAdvertisementToken) ||
            (normUri.isNotEmpty() && isAdvertisementUri(normUri))
        ) destination.add(HostContentKind.ADVERTISEMENT)

        if (anyToken(tHolder, tBiz, tCardType, tCardCase, tCardGoto, tGoTo, relatedType, ::isPictureToken) ||
            (normUri.isNotEmpty() && (normUri.startsWith("bilibili://opus/") ||
                normUri.startsWith("bilibili://article/")))
        ) destination.add(HostContentKind.PICTURE)

        if (relateCardTypeValue == RELATED_GAME_TYPE_VALUE ||
            anyToken(tHolder, tBiz, tCardType, tCardCase, tCardGoto, tGoTo, relatedType, ::isGameToken) ||
            (normUri.isNotEmpty() && containsAnyMarker(normUri, GAME_ROUTE_MARKERS)) ||
            (normParam.isNotEmpty() && containsAnyMarker(normParam, GAME_ROUTE_MARKERS)) ||
            ((hasAdInfo || hasCommercialPayload) && containsGameTextMarker(title, subtitle, desc))
        ) destination.add(HostContentKind.GAME)

        if (anyToken(tHolder, tBiz, tCardType, tCardCase, tCardGoto, tGoTo, relatedType, ::isLiveToken) ||
            (normUri.isNotEmpty() && (normUri.startsWith("bilibili://live/") ||
                normUri.contains("live.bilibili.com/")))
        ) destination.add(HostContentKind.LIVE)

        if (anyToken(tHolder, tBiz, tCardType, tCardCase, tCardGoto, tGoTo, relatedType, ::isCourseToken) ||
            (normUri.isNotEmpty() && (normUri.contains("/cheese/play/") || normUri.startsWith("bilibili://cheese/")))
        ) destination.add(HostContentKind.COURSE)

        if (anyToken(tHolder, tBiz, tCardType, tCardCase, tCardGoto, tGoTo, relatedType, ::isVerticalToken) ||
            (normUri.isNotEmpty() && (normUri.startsWith("bilibili://story/") ||
                normUri.startsWith("bilibili://story_translucent/")))
        ) {
            destination.add(HostContentKind.VERTICAL)
        }

        if (anyToken(tHolder, tBiz, tCardType, tCardCase, tCardGoto, tGoTo, relatedType, ::isLargeToken)) {
            destination.add(HostContentKind.LARGE)
        }
        if (anyToken(tHolder, tBiz, tCardType, tCardCase, tCardGoto, tGoTo, relatedType, ::isBangumiToken)) {
            destination.add(HostContentKind.BANGUMI)
        }
        if (isRelatedPromotionSource || isRelatedPromotionType ||
            anyToken(tHolder, tBiz, tCardType, tCardCase, tCardGoto, tGoTo, relatedType, ::isSpecialToken)
        ) destination.add(HostContentKind.SPECIAL)
    }

    private inline fun anyToken(
        t1: String?,
        t2: String?,
        t3: String?,
        t4: String?,
        t5: String?,
        t6: String?,
        t7: String?,
        predicate: (String) -> Boolean
    ): Boolean =
        (t1 != null && predicate(t1)) ||
            (t2 != null && predicate(t2)) ||
            (t3 != null && predicate(t3)) ||
            (t4 != null && predicate(t4)) ||
            (t5 != null && predicate(t5)) ||
            (t6 != null && predicate(t6)) ||
            (t7 != null && predicate(t7))

    internal fun isCmV2CardType(cardType: String?): Boolean =
        normalizedToken(cardType) == CM_V2_TOKEN

    internal fun isBannerToken(raw: String?): Boolean =
        normalizedToken(raw) == HOME_BANNER_TOKEN

    private fun containsAnyMarker(text: String, markers: List<String>): Boolean {
        for (index in markers.indices) {
            if (text.contains(markers[index])) return true
        }
        return false
    }

    private fun containsGameTextMarker(title: String?, subtitle: String?, desc: String?): Boolean {
        for (index in GAME_TEXT_MARKERS.indices) {
            val marker = GAME_TEXT_MARKERS[index]
            if (title != null && title.contains(marker, ignoreCase = true)) return true
            if (subtitle != null && subtitle.contains(marker, ignoreCase = true)) return true
            if (desc != null && desc.contains(marker, ignoreCase = true)) return true
        }
        return false
    }

    fun normalizedToken(raw: String?): String? = raw
        ?.trim()
        ?.takeIf(String::isNotEmpty)
        ?.uppercase()
        ?.removePrefix("CARD_TYPE_")
        ?.removePrefix("RELATE_CARD_TYPE_")

    fun hiddenKind(raw: String): HostContentKind? = when (normalizedToken(raw)) {
        "AD", "ADVERTISEMENT", "CM", "COMMERCIAL" -> HostContentKind.ADVERTISEMENT
        "PICTURE", "ARTICLE", "OPUS" -> HostContentKind.PICTURE
        "GAME" -> HostContentKind.GAME
        "LIVE" -> HostContentKind.LIVE
        "COURSE", "KETANG", "CHEESE" -> HostContentKind.COURSE
        "VERTICAL", "VERTICAL_AV", "STORY" -> HostContentKind.VERTICAL
        "LARGE", "LARGE_COVER" -> HostContentKind.LARGE
        "BANGUMI", "BANGUMI_AV", "BANGUMI_UGC" -> HostContentKind.BANGUMI
        "SPECIAL" -> HostContentKind.SPECIAL
        else -> null
    }

    internal fun isAdvertisementToken(token: String): Boolean =
        token in ADVERTISEMENT_TOKENS ||
            token.startsWith("AD_") ||
            token.startsWith("CM_") ||
            token.startsWith("VERTICAL_AD_") ||
            token.endsWith("_AD")

    private fun isAdvertisementUri(uri: String): Boolean =
        uri.startsWith("bilibili://ad/") ||
            uri.startsWith("https://cm.bilibili.com/") ||
            uri.startsWith("http://cm.bilibili.com/") ||
            uri.startsWith("https://ad.bilibili.com/") ||
            uri.startsWith("http://ad.bilibili.com/")

    private fun isPictureToken(token: String): Boolean =
        token in PICTURE_TOKENS || token.startsWith("PICTURE_") || token.startsWith("OPUS_")

    private fun isGameToken(token: String): Boolean =
        token in GAME_TOKENS || token.startsWith("GAME_")

    private fun isLiveToken(token: String): Boolean =
        token in LIVE_TOKENS || token.startsWith("LIVE_")

    private fun isCourseToken(token: String): Boolean =
        token in COURSE_TOKENS || token.startsWith("COURSE_")

    private fun isVerticalToken(token: String): Boolean =
        token in VERTICAL_TOKENS || token.startsWith("VERTICAL_")

    private fun isLargeToken(token: String): Boolean =
        token.startsWith("LARGE_COVER") || token in LARGE_TOKENS

    private fun isBangumiToken(token: String): Boolean =
        token == "BANGUMI" || token.startsWith("BANGUMI_") || token == "PGC"

    private fun isSpecialToken(token: String): Boolean = token == "SPECIAL"

    private val ADVERTISEMENT_TOKENS = setOf(
        "AD",
        "ADVERTISEMENT",
        "CM",
        CM_V2_TOKEN,
        "COMMERCIAL",
        "BANNER_V8"
    )
    private const val HOME_BANNER_TOKEN = "BANNER_V8"
    private const val CM_V2_TOKEN = "CM_V2"
    private val PICTURE_TOKENS = setOf("PICTURE", "ARTICLE", "OPUS")
    private val GAME_TOKENS = setOf("GAME", "GAME_CENTER", "MINI_GAME", "H5_GAME")
    private val LIVE_TOKENS = setOf("LIVE", "LIVE_ROOM")
    private val COURSE_TOKENS = setOf("COURSE", "KETANG", "CHEESE")
    private val VERTICAL_TOKENS = setOf("VERTICAL", "VERTICAL_AV", "STORY")
    private val LARGE_TOKENS = setOf("LARGE", "LARGE_COVER")
    private val GAME_ROUTE_MARKERS = listOf(
        "game_center",
        "mini_game",
        "h5_game",
        "biligame",
        "game.bilibili",
        "promotion"
    )
    private val GAME_TEXT_MARKERS = listOf("小游戏", "游戏中心", "试玩", "game")
    private const val RELATED_PROMOTION_SOURCE_TYPE = 2L
    private val RELATED_PROMOTION_TOKENS = setOf("RESOURCE", "GAME", "CM", "SPECIAL", "MINI_PROGRAM")
    private val RELATED_PROMOTION_TYPE_VALUES = setOf(3, 4, 5, 10, 12)
    private val RELATED_COMMERCIAL_TOKENS = setOf("RESOURCE", "MINI_PROGRAM")
    private val RELATED_COMMERCIAL_TYPE_VALUES = setOf(3, 5, 12)
    private const val RELATED_GAME_TYPE_VALUE = 4
}

/**
 * 预解析一次广告载荷对象（`AdInfo` / `FeedAdInfo`）的公开无参判定 getter，热路径零反射扫描。
 *
 * - [treatOpaqueAsAd] = true：首页 `BasePegasusData.getAdInfo()` 路径，兼容无结构化标志的旧宿主/测试桩对象，
 *   但对明确拥有结构化标志的 `AdInfo`/`FeedAdInfo` 会放行“仅空广告位占位（如 `isAdLoc=true` 且无正向广告证据）”的正常卡片。
 * - [treatOpaqueAsAd] = false：Story `StoryDetail.getAdInfo()` 路径，只采信明确正向广告标志
 *   （`isAd` / `getFeedIsAd` / `getNatureAd == 1` / `getEcomAd`），绝不把 `isAdLocal`/`isAdStock` 或未知对象误判为广告。
 */
internal class AdInfoPayloadInspector private constructor(
    private val targetClass: Class<*>,
    private val isAdGetter: Method?,
    private val feedIsAdGetter: Method?,
    private val natureAdGetter: Method?,
    private val ecomAdGetter: Method?,
    private val creativeIdGetter: Method?,
    private val feedCreativeIdGetter: Method?,
    private val creativeContentGetter: Method?,
    private val cmMarkGetter: Method?,
    private val feedCmMarkGetter: Method?,
    private val treatOpaqueAsAd: Boolean
) {
    private val hasStructuredFlags: Boolean =
        isAdGetter != null ||
            feedIsAdGetter != null ||
            natureAdGetter != null ||
            ecomAdGetter != null ||
            creativeIdGetter != null ||
            feedCreativeIdGetter != null ||
            creativeContentGetter != null ||
            cmMarkGetter != null ||
            feedCmMarkGetter != null

    fun isPositiveAd(payload: Any?): Boolean {
        if (payload == null) return false
        if (!targetClass.isInstance(payload)) return treatOpaqueAsAd
        if (!hasStructuredFlags) return treatOpaqueAsAd
        if (readBoolean(isAdGetter, payload)) return true
        if (readBoolean(feedIsAdGetter, payload)) return true
        if (readInt(natureAdGetter, payload) == 1) return true
        if (readBoolean(ecomAdGetter, payload)) return true
        if (treatOpaqueAsAd) {
            if (readLong(creativeIdGetter, payload) > 0L) return true
            if (readLong(feedCreativeIdGetter, payload) > 0L) return true
            if (readObject(creativeContentGetter, payload) != null) return true
            if (readInt(cmMarkGetter, payload) > 0) return true
            if (readInt(feedCmMarkGetter, payload) > 0) return true
        }
        return false
    }

    private fun readBoolean(method: Method?, target: Any): Boolean =
        method != null && runCatching { method.invoke(target) as? Boolean }.getOrNull() == true

    private fun readInt(method: Method?, target: Any): Int =
        if (method == null) 0 else runCatching { (method.invoke(target) as? Number)?.toInt() }.getOrNull() ?: 0

    private fun readLong(method: Method?, target: Any): Long =
        if (method == null) 0L else runCatching { (method.invoke(target) as? Number)?.toLong() }.getOrNull() ?: 0L

    private fun readObject(method: Method?, target: Any): Any? =
        if (method == null) null else runCatching { method.invoke(target) }.getOrNull()

    companion object {
        fun resolve(payloadClass: Class<*>?, treatOpaqueAsAd: Boolean): AdInfoPayloadInspector? {
            if (payloadClass == null || payloadClass == Any::class.java) return null
            fun zeroArg(name: String, accept: (Class<*>) -> Boolean): Method? =
                KavaMemberLookup.publicMethodOrNull(payloadClass, name)
                    ?.takeIf { !Modifier.isStatic(it.modifiers) && accept(it.returnType) }
            val isBool: (Class<*>) -> Boolean = {
                it == Boolean::class.javaPrimitiveType || it == Boolean::class.javaObjectType
            }
            val isInt: (Class<*>) -> Boolean = {
                it == Int::class.javaPrimitiveType || it == Int::class.javaObjectType
            }
            val isLong: (Class<*>) -> Boolean = {
                it == Long::class.javaPrimitiveType || it == Long::class.javaObjectType
            }
            val isObj: (Class<*>) -> Boolean = { !it.isPrimitive && it != Void.TYPE }
            return AdInfoPayloadInspector(
                targetClass = payloadClass,
                isAdGetter = zeroArg("isAd", isBool),
                feedIsAdGetter = zeroArg("getFeedIsAd", isBool),
                natureAdGetter = zeroArg("getNatureAd", isInt),
                ecomAdGetter = zeroArg("getEcomAd", isBool),
                creativeIdGetter = if (treatOpaqueAsAd) zeroArg("getCreativeId", isLong) else null,
                feedCreativeIdGetter = if (treatOpaqueAsAd) zeroArg("getFeedCreativeId", isLong) else null,
                creativeContentGetter = if (treatOpaqueAsAd) zeroArg("getCreativeContent", isObj) else null,
                cmMarkGetter = if (treatOpaqueAsAd) zeroArg("getCmMark", isInt) else null,
                feedCmMarkGetter = if (treatOpaqueAsAd) zeroArg("getFeedCmMark", isInt) else null,
                treatOpaqueAsAd = treatOpaqueAsAd
            )
        }
    }
}

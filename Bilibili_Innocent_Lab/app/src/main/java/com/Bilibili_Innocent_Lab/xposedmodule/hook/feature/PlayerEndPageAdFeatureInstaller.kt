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
import io.github.jichuo1.meguviz.hook.api.ParameterAccess
import java.lang.reflect.Field
import java.lang.reflect.Method
import java.lang.reflect.Modifier

internal object PlayerEndPageAdLocator {
    private const val TRANSFORMER =
        "com.bilibili.ship.theseus.ugc.endpage.relatedrecommand.cm.UGCEndPageCMRelatedComponentsTransformer"
    private const val CARD = "com.bapis.bilibili.app.viewunite.common.RelateCard"
    private const val CARD_TYPE = "com.bapis.bilibili.app.viewunite.common.RelateCardType"
    private const val THESEUS2_SLOTS =
        "com.bilibili.ship.theseus2.ugc.endpage.relatedrecommand.AndroidEndPageSlots"
    private const val THESEUS2_CARD =
        "com.bilibili.ship.theseus2.united.page.intro.module.relate.RelateCard"
    private const val THESEUS2_CARD_TYPE =
        "com.bilibili.ship.theseus2.united.page.intro.module.relate.RelateCardType"
    private const val KOTLIN_ANY = "com.google.protobuf.KAny"

    /** 预解析 RelateCMCard 的正向商业负载信号，排除空壳/缺省 CM 卡片。 */
    internal class CmPayload(
        private val getCm: Method,
        private val hasSourceContent: Method?,
        private val getNatureAd: Method?,
        private val hasLive: Method?
    ) {
        fun hasPositiveSignal(relateCard: Any): Boolean {
            val cm = getCm.invoke(relateCard) ?: return false
            if (hasSourceContent == null && getNatureAd == null && hasLive == null) return true
            if (hasSourceContent != null && hasSourceContent.invoke(cm) == true) return true
            if (getNatureAd != null && (getNatureAd.invoke(cm) as? Int) == 1) return true
            if (hasLive != null && hasLive.invoke(cm) == true) return true
            return false
        }
    }

    /**
     * 完播推荐广告正向分类器（零误杀普通视频）：
     * 1. 首选类型门禁必须精确命中 `RelateCardType.CM`（普通 `AV` 等直接放行）；
     * 2. 若宿主协议暴露 `getCardCase`/`hasAv`，显式拦截任何冲突的普通视频或非 CM oneof；
     * 3. 若宿主协议暴露 `hasCm`/`hasCmStock`，必须存在正向商业载荷（`RelateCMCard` 含 `sourceContent`/`natureAd==1`/`live`，或 `cmStock`），
     *    缺少商业载荷时 fail-open 放行，宁放行不误杀。
     */
    class CardType internal constructor(
        val card: Class<*>,
        private val getType: Method,
        private val cm: Any,
        private val hasAv: Method? = null,
        private val hasCm: Method? = null,
        private val hasCmStock: Method? = null,
        private val getCardCase: Method? = null,
        private val cardCaseCm: Any? = null,
        private val cardCaseNotSet: Any? = null,
        private val cmPayload: CmPayload? = null
    ) {
        private val hasCommercialPayloadContract: Boolean = hasCm != null || hasCmStock != null

        fun isAd(value: Any?): Boolean {
            if (value == null || !card.isInstance(value)) return false
            if (getType.invoke(value) !== cm) return false
            if (getCardCase != null && cardCaseCm != null) {
                val cardCase = getCardCase.invoke(value)
                if (cardCase != null && cardCase !== cardCaseCm &&
                    (cardCaseNotSet == null || cardCase !== cardCaseNotSet)
                ) {
                    return false
                }
            }
            val cmPresent = hasCm?.invoke(value) == true
            val cmStockPresent = hasCmStock?.invoke(value) == true
            if (hasAv != null && hasAv.invoke(value) == true && !cmPresent) return false
            if (!hasCommercialPayloadContract) return true
            if (cmPresent && (cmPayload == null || cmPayload.hasPositiveSignal(value))) return true
            return cmStockPresent
        }
    }

    class Access(val predicate: Method, val cardType: CardType) {
        fun isAd(card: Any?): Boolean = cardType.isAd(card)
    }

    /** 9.23.0+ theseus2（KMP/CMP）完播卡片类型与正向负载校验器，纯结构类型解析，不依赖混淆成员名。 */
    class Theseus2CardType internal constructor(
        val card: Class<*>,
        private val typeField: Field?,
        private val typeGetter: Method?,
        private val cm: Any,
        private val oneofField: Field?,
        private val cmStockField: Field?
    ) {
        private val hasPayloadContract: Boolean = oneofField != null || cmStockField != null

        fun isAd(value: Any?): Boolean {
            if (value == null || !card.isInstance(value)) return false
            val kind = if (typeField != null) typeField.get(value) else typeGetter?.invoke(value)
            if (kind !== cm) return false
            if (!hasPayloadContract) return true
            return oneofField?.get(value) != null || cmStockField?.get(value) != null
        }
    }

    class Theseus2Access(val predicate: Method, val cardType: Theseus2CardType) {
        fun isAd(card: Any?): Boolean = cardType.isAd(card)
    }

    fun hasLegacyTransformer(loader: ClassLoader?): Boolean =
        loader != null && KavaMemberLookup.hasClass(loader, TRANSFORMER)

    fun hasTheseus2Slots(loader: ClassLoader?): Boolean =
        loader != null && KavaMemberLookup.hasClass(loader, THESEUS2_SLOTS)

    fun access(loader: ClassLoader?): Access? {
        val owner = KavaMemberLookup.classOrNull(loader, TRANSFORMER) ?: return null
        val card = KavaMemberLookup.classOrNull(loader, CARD) ?: return null
        val type = KavaMemberLookup.classOrNull(loader, CARD_TYPE) ?: return null
        return access(owner, card, type)
    }

    internal fun access(owner: Class<*>, card: Class<*>, type: Class<*>): Access? {
        val predicate = uniquePredicate(owner, card) ?: return null
        return Access(predicate, cardType(card, type) ?: return null)
    }

    fun theseus2Access(loader: ClassLoader?): Theseus2Access? {
        val owner = KavaMemberLookup.classOrNull(loader, THESEUS2_SLOTS) ?: return null
        val card = KavaMemberLookup.classOrNull(loader, THESEUS2_CARD) ?: return null
        val type = KavaMemberLookup.classOrNull(loader, THESEUS2_CARD_TYPE) ?: return null
        return theseus2Access(owner, card, type)
    }

    internal fun theseus2Access(owner: Class<*>, card: Class<*>, type: Class<*>): Theseus2Access? {
        val predicate = uniquePredicate(owner, card) ?: return null
        return Theseus2Access(predicate, theseus2CardType(card, type) ?: return null)
    }

    fun cardType(loader: ClassLoader): CardType? {
        val card = KavaMemberLookup.classOrNull(loader, CARD) ?: return null
        val type = KavaMemberLookup.classOrNull(loader, CARD_TYPE) ?: return null
        return cardType(card, type)
    }

    internal fun cardType(card: Class<*>, type: Class<*>): CardType? {
        val getter = KavaMemberLookup.declaredMethods(card, makeAccessible = true) {
            it.name == "getRelateCardType" && it.parameterCount == 0 && it.returnType == type &&
                !Modifier.isStatic(it.modifiers) && !Modifier.isAbstract(it.modifiers)
        }.singleOrNull() ?: return null
        val cm = enumConstant(type, "CM") ?: return null
        val hasAv = zeroArgBooleanMethod(card, "hasAv")
        val hasCm = zeroArgBooleanMethod(card, "hasCm")
        val hasCmStock = zeroArgBooleanMethod(card, "hasCmStock")
        val getCardCase = zeroArgMethod(card, "getCardCase")?.takeIf { it.returnType.isEnum }
        val cardCaseCm = getCardCase?.returnType?.let { enumConstant(it, "CM") }
        val cardCaseNotSet = getCardCase?.returnType?.let { enumConstant(it, "CARD_NOT_SET") }
        val cmPayload = zeroArgMethod(card, "getCm")
            ?.takeIf { !it.returnType.isPrimitive && it.returnType != Void.TYPE }
            ?.let(::resolveCmPayload)
        return CardType(
            card = card,
            getType = getter,
            cm = cm,
            hasAv = hasAv,
            hasCm = hasCm,
            hasCmStock = hasCmStock,
            getCardCase = if (cardCaseCm != null) getCardCase else null,
            cardCaseCm = cardCaseCm,
            cardCaseNotSet = cardCaseNotSet,
            cmPayload = cmPayload
        )
    }

    internal fun theseus2CardType(card: Class<*>, type: Class<*>): Theseus2CardType? {
        val cm = enumConstant(type, "CM") ?: return null
        val typeFields = KavaMemberLookup.declaredFields(card, makeAccessible = true) {
            !Modifier.isStatic(it.modifiers) && it.type == type
        }
        if (typeFields.size > 1) return null
        val typeField = typeFields.singleOrNull()
        val typeGetter = if (typeField == null) {
            KavaMemberLookup.declaredMethods(card, makeAccessible = true) {
                it.parameterCount == 0 && it.returnType == type &&
                    !Modifier.isStatic(it.modifiers) && !Modifier.isAbstract(it.modifiers) &&
                    !it.isBridge && !it.isSynthetic
            }.singleOrNull()
        } else null
        if (typeField == null && typeGetter == null) return null
        val oneofField = KavaMemberLookup.declaredFields(card, makeAccessible = true) {
            !Modifier.isStatic(it.modifiers) &&
                it.type.declaringClass == card &&
                Modifier.isAbstract(it.type.modifiers) &&
                !it.type.isEnum
        }.singleOrNull()
        val cmStockField = KavaMemberLookup.declaredFields(card, makeAccessible = true) {
            !Modifier.isStatic(it.modifiers) && it.type.name == KOTLIN_ANY
        }.singleOrNull()
        return Theseus2CardType(card, typeField, typeGetter, cm, oneofField, cmStockField)
    }

    private fun uniquePredicate(owner: Class<*>, card: Class<*>): Method? =
        KavaMemberLookup.declaredMethods(owner, makeAccessible = true) {
            it.returnType == Boolean::class.javaPrimitiveType &&
                it.parameterTypes.contentEquals(arrayOf(card, Boolean::class.javaPrimitiveType)) &&
                !Modifier.isStatic(it.modifiers) && !Modifier.isAbstract(it.modifiers) &&
                !it.isBridge && !it.isSynthetic
        }.singleOrNull()

    private fun resolveCmPayload(getCm: Method): CmPayload {
        val cmClass = getCm.returnType
        val hasSourceContent = zeroArgBooleanMethod(cmClass, "hasSourceContent")
        val getNatureAd = zeroArgMethod(cmClass, "getNatureAd")
            ?.takeIf { it.returnType == Int::class.javaPrimitiveType }
        val hasLive = zeroArgBooleanMethod(cmClass, "hasLive")
        return CmPayload(getCm, hasSourceContent, getNatureAd, hasLive)
    }

    private fun zeroArgMethod(owner: Class<*>, name: String): Method? =
        KavaMemberLookup.declaredMethods(owner, makeAccessible = true) {
            it.name == name && it.parameterCount == 0 &&
                !Modifier.isStatic(it.modifiers) && !Modifier.isAbstract(it.modifiers) &&
                !it.isBridge && !it.isSynthetic
        }.singleOrNull()

    private fun zeroArgBooleanMethod(owner: Class<*>, name: String): Method? =
        zeroArgMethod(owner, name)?.takeIf { it.returnType == Boolean::class.javaPrimitiveType }

    private fun enumConstant(type: Class<*>, name: String): Any? =
        type.enumConstants?.singleOrNull { (it as? Enum<*>)?.name == name }
}

/** 在专属完播响应中仅裁剪已验真的 CM 商业广告，并在旧版 theseus 与 9.23+ theseus2 广告槽保留渲染兜底。 */
internal class PlayerEndPageAdFeatureInstaller(
    private val enabled: Boolean,
    private val responseEnabled: Boolean = true,
    private val kmpGrpcWireEngineProvider: () -> VersionAdapter.HookPoint? = { null },
    private val resolveTheseus2: (ClassLoader?) -> PlayerEndPageAdLocator.Theseus2Access? =
        PlayerEndPageAdLocator::theseus2Access,
    private val hasTheseus2Host: (ClassLoader?) -> Boolean = PlayerEndPageAdLocator::hasTheseus2Slots,
    private val resolve: (ClassLoader?) -> PlayerEndPageAdLocator.Access? = PlayerEndPageAdLocator::access
) : FeatureInstaller {
    override val id = ID
    override val capabilityIds: List<String> get() = if (enabled) listOf(ID) else emptyList()
    private val response = PlayerEndPageResponseHooks(PlayerEndPageResponseHooks.Mode.ADS)
    private val registered = linkedSetOf<Method>()

    override fun install(environment: HookEnvironment): FeatureInstallResult {
        if (!enabled) return FeatureInstallResult.Skipped("disabled")
        if (environment.processName != "tv.danmaku.bili") return FeatureInstallResult.Skipped("non-main-process")
        val loader = environment.classLoader
        val access = runCatching { resolve(loader) }.getOrNull()
        val viewInstalled = access != null && runCatching {
            installPredicateGate(environment, ID, access.predicate, access::isAd)
        }.isSuccess
        val theseus2Present = runCatching { hasTheseus2Host(loader) }.getOrDefault(false)
        val theseus2Access = if (theseus2Present) runCatching { resolveTheseus2(loader) }.getOrNull() else null
        val theseus2Installed = theseus2Access != null && runCatching {
            installPredicateGate(environment, THESEUS2_HOOK_ID, theseus2Access.predicate, theseus2Access::isAd)
        }.isSuccess
        val reply = if (responseEnabled) runCatching {
            PlayerEndPageAdResponse.install(environment, kmpGrpcWireEngineProvider(), response, access?.cardType)
        }.getOrNull() else null
        val legacyPresent = access != null || PlayerEndPageAdLocator.hasLegacyTransformer(loader)
        val legacyExpected = if (legacyPresent || !theseus2Present) 1 else 0
        val theseus2Expected = if (theseus2Present) 1 else 0
        val installedCount =
            (if (viewInstalled) 1 else 0) + (if (theseus2Installed) 1 else 0) + (reply?.installed ?: 0)
        val expected = legacyExpected + theseus2Expected + (reply?.expected ?: 0)
        val installed = if (installedCount > 0) {
            FeatureInstallResult.Installed(installedCount, complete = installedCount == expected)
        } else {
            FeatureInstallResult.Skipped("missing-end-page-ad-boundaries")
        }
        environment.reportCapability(ID, installed)
        if (installedCount > 0) environment.reportRuntimeEvidence(ID, FeatureRuntimeStage.ADAPTED)
        return installed
    }

    private fun installPredicateGate(
        environment: HookEnvironment,
        hookId: String,
        acceptsAd: Method,
        isAd: (Any?) -> Boolean
    ) {
        if (acceptsAd in registered) return
        environment.registrar.exact(hookId, acceptsAd.declaringClass, acceptsAd.name, *acceptsAd.parameterTypes) {
            after(ParameterAccess.READ_ARGS_VIEW) {
                if (!hasThrowable && result == true) {
                    environment.reportRuntimeEvidence(ID, FeatureRuntimeStage.OBSERVED)
                    val ad = runCatching { isAd(argOrNull(0)) }.getOrElse {
                        environment.reportRuntimeEvidence(ID, FeatureRuntimeStage.ERROR)
                        return@after
                    }
                    if (!ad) return@after
                    result = false
                    environment.reportRuntimeEvidence(ID, FeatureRuntimeStage.APPLIED, 1)
                }
            }
        }
        registered += acceptsAd
    }

    companion object {
        const val ID = "player_end_page_ad"
        private const val THESEUS2_HOOK_ID = "$ID.theseus2"
    }
}


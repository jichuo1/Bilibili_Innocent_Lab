package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature

import com.Bilibili_Innocent_Lab.xposedmodule.hook.VersionAdapter
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.KavaMemberLookup
import java.lang.reflect.Method
import java.lang.reflect.Modifier

internal object PlayerEndPageAdLocator {
    private const val TRANSFORMER =
        "com.bilibili.ship.theseus.ugc.endpage.relatedrecommand.cm.UGCEndPageCMRelatedComponentsTransformer"
    private const val CARD = "com.bapis.bilibili.app.viewunite.common.RelateCard"
    private const val CARD_TYPE = "com.bapis.bilibili.app.viewunite.common.RelateCardType"

    class CardType(val card: Class<*>, private val getType: Method, private val cm: Any) {
        fun isAd(value: Any?): Boolean = value != null && getType.invoke(value) === cm
    }

    class Access(val predicate: Method, val cardType: CardType) {
        fun isAd(card: Any?): Boolean = cardType.isAd(card)
    }

    fun access(loader: ClassLoader?): Access? {
        val owner = KavaMemberLookup.classOrNull(loader, TRANSFORMER) ?: return null
        val card = KavaMemberLookup.classOrNull(loader, CARD) ?: return null
        val type = KavaMemberLookup.classOrNull(loader, CARD_TYPE) ?: return null
        return access(owner, card, type)
    }

    internal fun access(owner: Class<*>, card: Class<*>, type: Class<*>): Access? {
        val predicate = KavaMemberLookup.declaredMethods(owner, makeAccessible = true) {
            it.returnType == Boolean::class.javaPrimitiveType &&
                it.parameterTypes.contentEquals(arrayOf(card, Boolean::class.javaPrimitiveType)) &&
                !Modifier.isStatic(it.modifiers) && !Modifier.isAbstract(it.modifiers) &&
                !it.isBridge && !it.isSynthetic
        }.singleOrNull() ?: return null
        return Access(predicate, cardType(card, type) ?: return null)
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
        val cm = type.enumConstants?.singleOrNull { (it as Enum<*>).name == "CM" } ?: return null
        return CardType(card, getter, cm)
    }
}

/** 在专属完播响应中清理 CM，并保留用于处理合并卡片的原生渲染兜底。 */
internal class PlayerEndPageAdFeatureInstaller(
    private val enabled: Boolean,
    private val responseEnabled: Boolean = true,
    private val kmpGrpcWireEngineProvider: () -> VersionAdapter.HookPoint? = { null },
    private val resolve: (ClassLoader?) -> PlayerEndPageAdLocator.Access? = PlayerEndPageAdLocator::access
) : FeatureInstaller {
    override val id = ID
    override val capabilityIds: List<String> get() = if (enabled) listOf(ID) else emptyList()
    private val response = PlayerEndPageResponseHooks(PlayerEndPageResponseHooks.Mode.ADS)

    override fun install(environment: HookEnvironment): FeatureInstallResult {
        if (!enabled) return FeatureInstallResult.Skipped("disabled")
        if (environment.processName != "tv.danmaku.bili") return FeatureInstallResult.Skipped("non-main-process")
        val access = runCatching { resolve(environment.classLoader) }.getOrNull()
        val viewInstalled = access != null && runCatching { installRenderer(environment, access) }.isSuccess
        val reply = if (responseEnabled) runCatching {
            PlayerEndPageAdResponse.install(environment, kmpGrpcWireEngineProvider(), response, access?.cardType)
        }.getOrNull() else null
        val installedCount = (if (viewInstalled) 1 else 0) + (reply?.installed ?: 0)
        val expected = 1 + (reply?.expected ?: 0)
        val installed = if (installedCount > 0) {
            FeatureInstallResult.Installed(installedCount, complete = installedCount == expected)
        } else {
            FeatureInstallResult.Skipped("missing-end-page-ad-boundaries")
        }
        environment.reportCapability(ID, installed)
        if (installedCount > 0) environment.reportRuntimeEvidence(ID, FeatureRuntimeStage.ADAPTED)
        return installed
    }

    private fun installRenderer(environment: HookEnvironment, access: PlayerEndPageAdLocator.Access) {
        val acceptsAd = access.predicate
        environment.registrar.exact(ID, acceptsAd.declaringClass, acceptsAd.name, *acceptsAd.parameterTypes) {
            after {
                if (!hasThrowable && result == true) {
                    environment.reportRuntimeEvidence(ID, FeatureRuntimeStage.OBSERVED)
                    val ad = runCatching { access.isAd(argOrNull(0)) }.getOrElse {
                        environment.reportRuntimeEvidence(ID, FeatureRuntimeStage.ERROR)
                        return@after
                    }
                    if (!ad) return@after
                    result = false
                    environment.reportRuntimeEvidence(ID, FeatureRuntimeStage.APPLIED, 1)
                }
            }
        }
    }

    companion object {
        const val ID = "player_end_page_ad"
    }
}

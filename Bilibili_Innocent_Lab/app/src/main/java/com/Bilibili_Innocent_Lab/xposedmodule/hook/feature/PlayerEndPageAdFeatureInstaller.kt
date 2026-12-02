package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature

import com.Bilibili_Innocent_Lab.xposedmodule.runtime.KavaMemberLookup
import java.lang.reflect.Method
import java.lang.reflect.Modifier

internal object PlayerEndPageAdLocator {
    private const val TRANSFORMER =
        "com.bilibili.ship.theseus.ugc.endpage.relatedrecommand.cm.UGCEndPageCMRelatedComponentsTransformer"
    private const val CARD = "com.bapis.bilibili.app.viewunite.common.RelateCard"
    private const val CARD_TYPE = "com.bapis.bilibili.app.viewunite.common.RelateCardType"

    class Access(val predicate: Method, private val getType: Method, private val cm: Any) {
        fun isAd(card: Any?): Boolean = card != null && getType.invoke(card) === cm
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
        val getter = KavaMemberLookup.declaredMethods(card, makeAccessible = true) {
            it.name == "getRelateCardType" && it.parameterCount == 0 && it.returnType == type &&
                !Modifier.isStatic(it.modifiers) && !Modifier.isAbstract(it.modifiers)
        }.singleOrNull() ?: return null
        val cm = type.enumConstants?.singleOrNull { (it as Enum<*>).name == "CM" } ?: return null
        return Access(predicate, getter, cm)
    }
}

/** The UGC end-page renderer appends a component only when its own transformer accepts the card. */
internal class PlayerEndPageAdFeatureInstaller(
    private val enabled: Boolean,
    private val resolve: (ClassLoader?) -> PlayerEndPageAdLocator.Access? = PlayerEndPageAdLocator::access
) : FeatureInstaller {
    override val id = ID
    override val capabilityIds: List<String> get() = if (enabled) listOf(ID) else emptyList()

    override fun install(environment: HookEnvironment): FeatureInstallResult {
        if (!enabled) return FeatureInstallResult.Skipped("disabled")
        if (environment.processName != "tv.danmaku.bili") return FeatureInstallResult.Skipped("non-main-process")
        val access = resolve(environment.classLoader) ?: return FeatureInstallResult.Skipped("missing-end-page-ad-predicate")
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
        val installed = FeatureInstallResult.Installed(1)
        environment.reportCapability(ID, installed)
        environment.reportRuntimeEvidence(ID, FeatureRuntimeStage.ADAPTED)
        return installed
    }

    companion object {
        const val ID = "player_end_page_ad"
    }
}

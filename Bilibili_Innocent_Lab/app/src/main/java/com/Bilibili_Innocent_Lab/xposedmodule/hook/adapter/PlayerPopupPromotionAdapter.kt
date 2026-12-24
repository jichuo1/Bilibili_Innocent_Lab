// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter

import com.Bilibili_Innocent_Lab.xposedmodule.hook.VersionAdapter.HookPoint
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.DexTargetSupport.allowedOwner
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.DexTargetSupport.isValidAsciiClassName
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.DexTargetSupport.isValidAsciiMethodName
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.DexTargetSupport.resolveHookMethod
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.DexTargetSupport.toHookPoint
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.dex.DexAssistQuery
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.dex.DexAssistResult
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.dex.DexAssistSession
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.KavaMemberLookup as Lookup
import org.json.JSONObject
import java.lang.reflect.Method
import java.lang.reflect.Modifier

/** 仅缓存专用推广成员；复用时重新核对当前宿主的完整 ABI 与 owner 结构。 */
data class PlayerPopupPromotionPoints(val freeDataGuide: HookPoint? = null, val advertFloat: HookPoint? = null) {
    fun toJson() = JSONObject().apply {
        freeDataGuide?.let { put("free_data_guide", it.toJson()) }
        advertFloat?.let { put("advert_float", it.toJson()) }
    }

    companion object {
        fun fromJson(value: JSONObject): PlayerPopupPromotionPoints? = runCatching {
            fun read(key: String, family: String): HookPoint? {
                if (!value.has(key)) return null
                val raw = value.getJSONObject(key)
                require(raw.has("params") && raw.getJSONArray("params").length() == if (key == "free_data_guide") 1 else 0)
                return HookPoint.fromJson(raw).also { point ->
                    val params = requireNotNull(point.paramClassNames)
                    require(point.viewField == null && allowedOwner(point.className, "$family.") &&
                        isValidAsciiClassName(point.className) && isValidAsciiMethodName(point.methodName) &&
                        params.all { it.length in 1..512 })
                    require(if (key == "free_data_guide") params.size == 1 &&
                        params[0] in setOf("kotlin.coroutines.Continuation", "kotlin.coroutines.jvm.internal.ContinuationImpl") else params.isEmpty())
                }
            }
            PlayerPopupPromotionPoints(read("free_data_guide", PlayerPopupPromotionAdapter.NETWORK_PACKAGE), read("advert_float", PlayerPopupPromotionAdapter.MODEL_PACKAGE))
        }.getOrNull()
    }
}

/** 安装期只做有界反射；语义 DEX 查询由 VersionAdapter 后台共享 Session 调度。 */
internal object PlayerPopupPromotionAdapter {
    const val NETWORK_PACKAGE = "com.bilibili.ship.theseus.united.player.mediaplay.network"
    const val THESEUS2_NETWORK_PACKAGE = "com.bilibili.ship.theseus2.united.player.mediaplay.network"
    const val MODEL_PACKAGE = "com.bilibili.adcommon.data.model"
    const val GUIDE_CONTINUATION = "$NETWORK_PACKAGE.NetworkShowToastService\$tryToShowFreeDataGuideToast\$1"
    const val THESEUS2_GUIDE_CONTINUATION = "$THESEUS2_NETWORK_PACKAGE.NetworkShowToastService\$tryToShowFreeDataGuideToast\$1"
    const val TOAST_SERVICE = "tv.danmaku.biliplayerv2.service.IToastService"
    const val GUIDE_FLOW_MARK = "already show free data guide toast in this cold start"
    const val ADVERT_CLASS = "$MODEL_PACKAGE.DmAdvert"
    const val CARD_CLASS = "$MODEL_PACKAGE.Card"
    private const val MAX_CANDIDATES = DexTargetSupport.MAX_CANDIDATES
    private val CONTINUATIONS = setOf("kotlin.coroutines.Continuation", "kotlin.coroutines.jvm.internal.ContinuationImpl")

    enum class Family(val query: DexAssistQuery, val diagnostic: String) {
        FREE_DATA_GUIDE(DexAssistQuery.PLAYER_POPUP_FREE_DATA_GUIDE, "dex.assist.player_popup_guide"),
        ADVERT_FLOAT(DexAssistQuery.PLAYER_POPUP_ADVERT_FLOAT, "dex.assist.player_popup_advert")
    }

    fun direct(loader: ClassLoader): PlayerPopupPromotionPoints =
        PlayerPopupPromotionPoints(directFreeDataGuide(loader)?.toHookPoint(), directAdvertFloat(loader)?.toHookPoint())

    fun directFreeDataGuide(loader: ClassLoader): Method? {
        val continuation = Lookup.classOrNull(loader, GUIDE_CONTINUATION) ?: return null
        if (continuation.superclass?.name != "kotlin.coroutines.jvm.internal.ContinuationImpl") return null
        val owner = Lookup.declaredFields(continuation, true) {
            !Modifier.isStatic(it.modifiers) && it.type.name.startsWith("$NETWORK_PACKAGE.") && it.type != continuation
        }.map { it.type }.distinct().singleOrNull() ?: return null
        val candidates = Lookup.declaredMethods(owner, true, ::verifiedFreeDataGuide)
        return candidates.singleOrNull()
            ?: candidates.singleOrNull { it.parameterTypes[0].name == "kotlin.coroutines.jvm.internal.ContinuationImpl" }
    }

    /** Theseus2 独立承载自动免流引导协程；直接按固定协程续体与同包服务字段验真。 */
    fun theseus2FreeDataGuideApplicable(loader: ClassLoader): Boolean =
        Lookup.classOrNull(loader, THESEUS2_GUIDE_CONTINUATION) != null

    fun directTheseus2FreeDataGuide(loader: ClassLoader): Method? {
        val continuation = Lookup.classOrNull(loader, THESEUS2_GUIDE_CONTINUATION) ?: return null
        val superName = continuation.superclass?.name
        if (superName != "kotlin.coroutines.jvm.internal.SuspendLambda" &&
            superName != "kotlin.coroutines.jvm.internal.ContinuationImpl"
        ) {
            return null
        }
        val hasServiceField = Lookup.declaredFields(continuation, true) {
            !Modifier.isStatic(it.modifiers) &&
                it.type.name.startsWith("$THESEUS2_NETWORK_PACKAGE.") &&
                it.type != continuation
        }.map { it.type }.distinct().size == 1
        if (!hasServiceField) return null
        return Lookup.declaredMethods(continuation, true) { method ->
            safeInstance(method) &&
                method.name == "invokeSuspend" &&
                method.returnType == Any::class.java &&
                method.parameterCount == 1 &&
                method.parameterTypes[0] == Any::class.java
        }.singleOrNull()
    }

    fun directAdvertFloat(loader: ClassLoader): Method? =
        Lookup.classOrNull(loader, ADVERT_CLASS)?.let { o -> Lookup.declaredMethods(o, true) { it.name == "getFloatLayers" && verifiedAdvertFloat(it) }.singleOrNull() }

    fun verifiedFreeDataGuide(method: Method): Boolean {
        if (!safeInstance(method) || method.returnType != Any::class.java || method.parameterCount != 1 ||
            method.parameterTypes[0].name !in CONTINUATIONS || !allowedOwner(method.declaringClass.name, "$NETWORK_PACKAGE.")) return false
        val fields = Lookup.declaredFields(method.declaringClass) { !Modifier.isStatic(it.modifiers) }
        return fields.count { it.type.name == "android.content.Context" } == 1 &&
            fields.count { it.type.name == TOAST_SERVICE } == 1 &&
            fields.count { it.type.name == "android.content.SharedPreferences" } == 1
    }

    fun verifiedAdvertFloat(method: Method): Boolean =
        safeInstance(method) && method.returnType == List::class.java && method.parameterCount == 0 && allowedOwner(method.declaringClass.name, "$MODEL_PACKAGE.")

    fun resolveFreeDataGuide(loader: ClassLoader, point: HookPoint?): Method? = resolve(loader, point, ::verifiedFreeDataGuide)
    fun resolveAdvertFloat(loader: ClassLoader, point: HookPoint?): Method? = resolve(loader, point, ::verifiedAdvertFloat)
    private fun resolve(loader: ClassLoader, point: HookPoint?, verified: (Method) -> Boolean): Method? =
        if (point?.paramClassNames == null || point.paramClassNames.size > 1) null else resolveHookMethod(loader, point, verify = verified)

    fun missing(loader: ClassLoader, cached: PlayerPopupPromotionPoints? = null): Set<Family> = buildSet {
        if (directFreeDataGuide(loader) == null && resolveFreeDataGuide(loader, cached?.freeDataGuide) == null) add(Family.FREE_DATA_GUIDE)
        if (directAdvertFloat(loader) == null && resolveAdvertFloat(loader, cached?.advertFloat) == null) add(Family.ADVERT_FLOAT)
    }

    fun planned(loader: ClassLoader, cached: PlayerPopupPromotionPoints?, attemptedMissing: Set<Family>, enabled: Boolean): Set<Family> =
        if (!enabled) emptySet() else missing(loader, cached) - attemptedMissing

    fun locate(
        loader: ClassLoader, session: DexAssistSession?, enabled: Boolean,
        cached: PlayerPopupPromotionPoints? = null, planned: Set<Family> = Family.entries.toSet()
    ): PlayerPopupPromotionPoints {
        if (!enabled) return cached ?: PlayerPopupPromotionPoints()
        val direct = direct(loader)
        val priorGuide = resolveFreeDataGuide(loader, cached?.freeDataGuide)?.toHookPoint()
        val priorFloat = resolveAdvertFloat(loader, cached?.advertFloat)?.toHookPoint()
        fun assisted(family: Family): HookPoint? {
            if (!enabled || family !in planned) return null
            val methods = (session?.result(family.query) as? DexAssistResult.Candidates)?.methods.orEmpty()
            if (methods.size > MAX_CANDIDATES) return null
            return methods.mapNotNull { c ->
                val d = c.toHookPoint()
                if (family == Family.FREE_DATA_GUIDE) resolveFreeDataGuide(loader, d) else resolveAdvertFloat(loader, d)
            }.distinctBy(Method::toGenericString).singleOrNull()?.toHookPoint()
        }
        return PlayerPopupPromotionPoints(direct.freeDataGuide ?: priorGuide ?: assisted(Family.FREE_DATA_GUIDE), direct.advertFloat ?: priorFloat ?: assisted(Family.ADVERT_FLOAT))
    }

    fun merge(live: PlayerPopupPromotionPoints?, cached: PlayerPopupPromotionPoints?): PlayerPopupPromotionPoints? =
        if (live == null) cached else PlayerPopupPromotionPoints(live.freeDataGuide ?: cached?.freeDataGuide, live.advertFloat ?: cached?.advertFloat)

    fun point(method: Method) = method.toHookPoint()
    private fun safeInstance(method: Method) =
        !Modifier.isStatic(method.modifiers) && !Modifier.isAbstract(method.modifiers) && !method.isBridge && !method.isSynthetic
}

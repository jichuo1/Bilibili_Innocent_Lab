// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter

import com.Bilibili_Innocent_Lab.xposedmodule.hook.VersionAdapter.HookPoint
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.DexTargetSupport.allowedOwner
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.DexTargetSupport.isValidClassName
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.DexTargetSupport.isValidMethodName
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.DexTargetSupport.toHookPoint
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.dex.DexAssistQuery
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.dex.DexAssistResult
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.dex.DexAssistSession
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.KavaMemberLookup
import org.json.JSONObject
import java.lang.reflect.Method
import java.lang.reflect.Modifier

/** 缓存只含成员身份，宿主指纹/reset 由 VersionAdapter 管理；每次安装前完整复核结构。 */
data class PlayerSpeedMenuPoints(
    val adapter: HookPoint? = null, val factory: HookPoint? = null,
    val optionClass: String? = null, val compactOwner: String? = null
) {
    fun isStructurallyValid(): Boolean = (adapter != null || factory != null) &&
        (adapter == null || (validPoint(adapter, PlayerSpeedLocator.SPEED_WIDGET_PKG) &&
            adapter.paramClassNames in listOf(listOf("float"), listOf("float", "java.util.List")))) &&
        (factory == null || (validPoint(factory, PlayerSpeedLocator.SPEED_UTILS_PKG) &&
            PlayerSpeedMenuAdapter.factoryParametersAllowed(factory.className, factory.paramClassNames))) &&
        ((factory == null && optionClass == null) || (factory != null && optionClass != null &&
            PlayerSpeedMenuAdapter.optionOwnerMatches(factory.className, optionClass))) &&
        (compactOwner == null || validClass(compactOwner, PlayerSpeedLocator.THESEUS_SPEED_PKG))

    fun toJson() = JSONObject().apply {
        adapter?.let { put("adapter", it.toJson()) }
        factory?.let { put("factory", it.toJson()) }
        optionClass?.let { put("option", it) }
        compactOwner?.let { put("compact", it) }
    }

    companion object {
        fun fromJson(value: JSONObject): PlayerSpeedMenuPoints? = runCatching {
            PlayerSpeedMenuPoints(
                if (value.has("adapter")) HookPoint.fromJson(value.getJSONObject("adapter")) else null,
                if (value.has("factory")) HookPoint.fromJson(value.getJSONObject("factory")) else null,
                if (value.has("option")) value.getString("option") else null,
                if (value.has("compact")) value.getString("compact") else null
            ).takeIf(PlayerSpeedMenuPoints::isStructurallyValid)
        }.getOrNull()

        private fun validClass(name: String, family: String): Boolean = allowedOwner(name, "$family.") && isValidClassName(name)
        private fun validPoint(p: HookPoint, family: String): Boolean =
            validClass(p.className, family) && p.viewField == null && p.paramClassNames != null && isValidMethodName(p.methodName)
    }
}

internal fun HookPoint.matches(method: Method): Boolean = viewField == null &&
    className == method.declaringClass.name && methodName == method.name &&
    paramClassNames == method.parameterTypes.map(Class<*>::getName)

/** 只在后台共享 DexAssistSession 中查询；候选必须通过原定位器的模型/字段/签名验真。 */
internal object PlayerSpeedMenuAdapter {
    const val DIAGNOSTIC = "dex.assist.player_speed_menu"
    const val OPEN_MARK = "player.player.speed.0.player"
    val query = DexAssistQuery.PLAYER_SPEED_MENU
    private val legacyFactoryParameters = listOf(PlayerSpeedLocator.MEDIA_RESOURCE, "java.lang.Integer", "boolean", "int")
    private val flattenedFactoryParameters = listOf(PlayerSpeedLocator.MEDIA_RESOURCE, "java.lang.Integer", "int")

    internal fun flattenedOwner(name: String): Boolean = DexTargetSupport.isFlattenedOwner(name)

    internal fun factoryParameters(owner: String): List<String>? = when {
        owner.startsWith("${PlayerSpeedLocator.SPEED_UTILS_PKG}.") -> legacyFactoryParameters
        flattenedOwner(owner) -> flattenedFactoryParameters
        else -> null
    }

    internal fun factoryParametersAllowed(owner: String, params: List<String>?): Boolean = when {
        params == null -> false
        owner.startsWith("${PlayerSpeedLocator.SPEED_UTILS_PKG}.") -> params == legacyFactoryParameters
        flattenedOwner(owner) -> params == flattenedFactoryParameters || params == legacyFactoryParameters
        else -> false
    }

    internal fun optionOwnerMatches(factoryOwner: String, optionOwner: String): Boolean =
        if (flattenedOwner(factoryOwner)) flattenedOwner(optionOwner)
        else optionOwner.startsWith("${PlayerSpeedLocator.SPEED_UTILS_PKG}.") && isValidClassName(optionOwner)

    fun resolve(loader: ClassLoader, cached: PlayerSpeedMenuPoints?): PlayerSpeedLocator.SpeedMenuPoint? = PlayerSpeedLocator.speedMenu(loader, cached)

    fun complete(loader: ClassLoader, point: PlayerSpeedLocator.SpeedMenuPoint?): Boolean {
        val adapter = point?.adapter ?: return false
        if (adapter.speedsArrayField != null) return true
        if (point.factory == null) return false
        return KavaMemberLookup.classOrNull(loader, PlayerSpeedLocator.THESEUS_SPEED_WIDGET) == null || point.compactRoute != null
    }

    fun needsQuery(loader: ClassLoader, cached: PlayerSpeedMenuPoints?, enabled: Boolean, attempted: Boolean): Boolean =
        enabled && !attempted && !complete(loader, resolve(loader, cached))

    fun locate(loader: ClassLoader, session: DexAssistSession?, cached: PlayerSpeedMenuPoints?, enabled: Boolean, planned: Boolean): PlayerSpeedMenuPoints? {
        if (!enabled) return cached
        val live = resolve(loader, cached)
        if (!planned) return live?.let(::points)
        val result = session?.result(query) as? DexAssistResult.Candidates ?: return live?.let(::points)
        val selected = select(loader, result, live) ?: return live?.let(::points)
        return resolve(loader, selected)?.let(::points)
    }

    internal fun select(loader: ClassLoader, result: DexAssistResult.Candidates, live: PlayerSpeedLocator.SpeedMenuPoint? = null): PlayerSpeedMenuPoints? {
        if (result.methods.size > DexTargetSupport.MAX_CANDIDATES || result.relatedClasses.values.any { it.size > DexTargetSupport.MAX_CANDIDATES }) return null
        val methods = result.methods.distinct()
        val media = KavaMemberLookup.classOrNull(loader, PlayerSpeedLocator.MEDIA_RESOURCE)
        val factory = live?.factory ?: if (media != null) methods.filter(::factoryAbi).mapNotNull { method ->
            val models = result.relatedClasses[method].orEmpty().filter { optionOwnerMatches(method.declaringClass.name, it.name) }.distinct()
            PlayerSpeedLocator.speedMenuFactory(listOf(method.declaringClass) + models, media)?.takeIf { it.factoryMethod == method }
        }.distinctBy { it.factoryMethod }.singleOrNull() else null
        val recycler = KavaMemberLookup.classOrNull(loader, PlayerSpeedLocator.RECYCLER_ADAPTER) ?: return null
        val widgetAdapter = PlayerSpeedLocator.widgetAdapterClass(KavaMemberLookup.classOrNull(loader, PlayerSpeedLocator.THESEUS_SPEED_WIDGET), recycler)
        val adapterCandidates = methods.filter(::adapterAbi).mapNotNull { method ->
            PlayerSpeedLocator.speedMenuAdapter(method.declaringClass, recycler, factory)?.takeIf { it.populateMethod == method }
        }.distinctBy { it.populateMethod }
        val adapter = live?.adapter ?: adapterCandidates.singleOrNull() ?: widgetAdapter?.let { held ->
            adapterCandidates.singleOrNull { it.adapterClass == held } ?: PlayerSpeedLocator.speedMenuAdapter(held, recycler, factory)
        }
        val compactOwner = live?.compactRoute?.openMethod?.declaringClass?.name ?: methods.filter(::openAbi).map { it.declaringClass.name }.distinct().singleOrNull()
        return PlayerSpeedMenuPoints(
            adapter?.populateMethod?.toHookPoint(), factory?.factoryMethod?.toHookPoint(),
            factory?.optionConstructor?.declaringClass?.name, compactOwner
        ).takeIf(PlayerSpeedMenuPoints::isStructurallyValid)
    }

    internal fun points(resolved: PlayerSpeedLocator.SpeedMenuPoint) = PlayerSpeedMenuPoints(
        resolved.adapter?.populateMethod?.toHookPoint(), resolved.factory?.factoryMethod?.toHookPoint(),
        resolved.factory?.optionConstructor?.declaringClass?.name, resolved.compactRoute?.openMethod?.declaringClass?.name
    )

    internal fun adapterAbi(method: Method) = !Modifier.isStatic(method.modifiers) && !method.isBridge &&
        allowedOwner(method.declaringClass.name, "${PlayerSpeedLocator.SPEED_WIDGET_PKG}.") &&
        method.returnType == Void.TYPE && method.parameterTypes.map(Class<*>::getName) in listOf(listOf("float"), listOf("float", "java.util.List"))

    internal fun factoryAbi(method: Method) = Modifier.isStatic(method.modifiers) && method.returnType == List::class.java &&
        factoryParametersAllowed(method.declaringClass.name, method.parameterTypes.map(Class<*>::getName))

    internal fun openAbi(method: Method) = Modifier.isStatic(method.modifiers) && method.returnType == Void.TYPE &&
        allowedOwner(method.declaringClass.name, "${PlayerSpeedLocator.THESEUS_SPEED_PKG}.") &&
        method.parameterTypes.contentEquals(arrayOf(method.declaringClass))
}

// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter

import android.content.Context
import android.view.LayoutInflater
import android.view.ViewGroup
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.DexTargetSupport.allowedOwner
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.DexTargetSupport.boundedOwners
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.DexTargetSupport.hasAllClasses
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.DexTargetSupport.isConcreteClass
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.dex.DexAssistQuery
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.dex.DexAssistSession
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.KavaMemberLookup as Lookup
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.ref.classOf
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.ref.isAbstract
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.ref.isSubclassOf
import java.lang.reflect.Method

/** 定位详情页相关游戏推广组件与 Gemini UI 抽象基类（支持字母表外扩展与 R8 根包扁平化）。 */
internal object DetailRelateGameAdapter {
    const val DIAGNOSTIC = "dex.assist.detail_relate_game"
    val query = DexAssistQuery.DETAIL_RELATE_GAME_COMPONENT
    const val RELATE_GAME_PACKAGE = "com.bilibili.ship.theseus.united.page.intro.module.relate.game"
    const val GEMINI_UI_PACKAGE = "com.bilibili.app.gemini.ui"
    const val ANDROIDX_VIEW_BINDING = "androidx.viewbinding.ViewBinding"
    const val GEMINI_SIMPLE_VIEW_ENTRY = "com.bilibili.app.gemini.ui.UIComponent\$b"
    const val KOTLIN_CONTINUATION = "kotlin.coroutines.Continuation"
    const val CREATE_VIEW_ENTRY = "createViewEntry"
    const val BIND_TO_VIEW = "bindToView"
    private const val G_AD_BIZ_FACADE = "com.bilibili.gripper.api.ad.biz.GAdBizKt"
    private const val G_AD_VIDEO_DETAIL = "com.bilibili.gripper.api.ad.biz.GAdVideoDetail"
    private const val I_AD_VIDEO_RELATE = "com.bilibili.gripper.api.ad.biz.videodetail.relate.IAdVideoRelate"
    private val RELATE_GAME_COMPONENT_CLASSES = ('a'..'z').map { "$RELATE_GAME_PACKAGE.$it" } + "$RELATE_GAME_PACKAGE.RelateGameComponent"
    private val GEMINI_BINDING_COMPONENT_CLASSES = (listOf("l", "m", "k", "j", "c", "d", "e") + ('a'..'z').map(Char::toString)).distinct().map { "$GEMINI_UI_PACKAGE.$it" }

    data class ResolvedPair(val gameComponent: Class<*>, val baseComponent: Class<*>)

    fun applicable(loader: ClassLoader): Boolean =
        hasAllClasses(loader, G_AD_BIZ_FACADE, G_AD_VIDEO_DETAIL, I_AD_VIDEO_RELATE, ANDROIDX_VIEW_BINDING, GEMINI_SIMPLE_VIEW_ENTRY)

    fun allowedComponentName(name: String): Boolean = allowedOwner(name, "$RELATE_GAME_PACKAGE.")

    private fun verifiedBaseComponent(candidate: Class<*>): Boolean = candidate.isAbstract && !candidate.isInterface &&
        Lookup.methods(candidate, includeSuperclasses = true, makeAccessible = true) {
            it.name == CREATE_VIEW_ENTRY && it.parameterTypes.contentEquals(arrayOf(classOf<Context>(), classOf<ViewGroup>()))
        }.distinctBy(Method::toGenericString).size == 1 &&
        Lookup.methods(candidate, includeSuperclasses = true, makeAccessible = true) {
            it.name == BIND_TO_VIEW && it.parameterCount == 2 && it.parameterTypes[1].name == KOTLIN_CONTINUATION
        }.distinctBy(Method::toGenericString).size == 1

    private fun findBaseComponent(component: Class<*>): Class<*>? {
        var cur: Class<*>? = component.superclass
        while (cur != null && cur != Any::class.java) {
            if (verifiedBaseComponent(cur)) return cur
            cur = cur.superclass
        }
        return null
    }

    fun verifiedComponent(loader: ClassLoader, candidate: Class<*>, viewBindingClass: Class<*>? = Lookup.classOrNull(loader, ANDROIDX_VIEW_BINDING)): ResolvedPair? {
        val vb = viewBindingClass ?: return null
        if (!candidate.isConcreteClass() || !allowedComponentName(candidate.name)) return null
        val base = findBaseComponent(candidate) ?: return null
        val hasCreate = Lookup.declaredMethods(candidate, makeAccessible = true) {
            it.parameterTypes.contentEquals(arrayOf(classOf<Context>(), classOf<LayoutInflater>(), classOf<ViewGroup>())) && it.returnType isSubclassOf vb
        }.isNotEmpty()
        if (!hasCreate) return null
        val hasBind = Lookup.declaredMethods(candidate, makeAccessible = true) {
            it.parameterCount == 2 && it.parameterTypes[0] isSubclassOf vb && it.parameterTypes[1].name == KOTLIN_CONTINUATION
        }.isNotEmpty()
        return if (hasBind) ResolvedPair(candidate, base) else null
    }

    fun directPair(loader: ClassLoader): ResolvedPair? {
        val vb = Lookup.classOrNull(loader, ANDROIDX_VIEW_BINDING) ?: return null
        val base = GEMINI_BINDING_COMPONENT_CLASSES.firstNotNullOfOrNull { Lookup.classOrNull(loader, it)?.takeIf(::verifiedBaseComponent) }
        return RELATE_GAME_COMPONENT_CLASSES.mapNotNull { Lookup.classOrNull(loader, it) }.mapNotNull { c ->
            val pair = verifiedComponent(loader, c, vb) ?: return@mapNotNull null
            if (base != null && !(c isSubclassOf base)) null else if (base != null) ResolvedPair(pair.gameComponent, base) else pair
        }.distinctBy { it.gameComponent.name }.singleOrNull()
    }

    fun resolvePair(loader: ClassLoader, cachedComponentName: String?): ResolvedPair? = resolveCachedPair(loader, cachedComponentName) ?: directPair(loader)
    private fun resolveCachedPair(loader: ClassLoader, cachedComponentName: String?): ResolvedPair? =
        cachedComponentName?.takeIf(::allowedComponentName)?.let { Lookup.classOrNull(loader, it) }?.let { verifiedComponent(loader, it) }
    fun direct(loader: ClassLoader): String? = directPair(loader)?.gameComponent?.name
    fun resolve(loader: ClassLoader, cached: String?): String? = resolveCachedPair(loader, cached)?.gameComponent?.name
    fun needsQuery(loader: ClassLoader, cached: String?, enabled: Boolean, attempted: Boolean): Boolean =
        enabled && !attempted && applicable(loader) && resolve(loader, cached) == null && direct(loader) == null

    fun locate(loader: ClassLoader, session: DexAssistSession?, enabled: Boolean, cached: String?, planned: Boolean): String? {
        if (!enabled) return cached
        resolve(loader, cached)?.let { return it }
        direct(loader)?.let { return it }
        if (!planned) return null
        val vb = Lookup.classOrNull(loader, ANDROIDX_VIEW_BINDING) ?: return null
        val verified = session.boundedOwners(query)?.mapNotNull { verifiedComponent(loader, it, vb) }?.distinctBy { it.gameComponent.name } ?: return null
        return verified.filter { it.gameComponent.name.startsWith("$RELATE_GAME_PACKAGE.") }.ifEmpty { verified }.singleOrNull()?.gameComponent?.name
    }
}

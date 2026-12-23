// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter

import com.Bilibili_Innocent_Lab.xposedmodule.hook.VersionAdapter.HookPoint
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.DexTargetSupport.allowedNonSystemOwner
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.DexTargetSupport.isConcreteMethod
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.dex.DexAssistQuery
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.dex.DexAssistResult
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.dex.DexAssistSession
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.KavaMemberLookup as Lookup
import java.lang.reflect.Method
import java.lang.reflect.Modifier

/** 8.90.2 及 9.15+ 默认画质自动切换偏好边界；不接入手动画质切换或资源响应。 */
internal object NormalQualityLocator {
    const val AUTO_KEY = "pref_player_mediaSource_quality_auto_switch"
    const val DIAGNOSTIC = "dex.assist.normal_quality_auto_switch"
    val query = DexAssistQuery.NORMAL_QUALITY_AUTO_SWITCH
    private const val PREFERENCE = "com.bilibili.player.tangram.basic.d"
    private const val BUILDER = "com.bapis.bilibili.playershared.VideoVod\$b"
    private const val THESEUS_QUALITY_SERVICE = "com.bilibili.ship.theseus.united.page.videoquality.TheseusPlayerQualityService"
    private val EXTRA_BLOCKED = listOf("com.bapis.")
    data class Roles(val preferenceReader: Method, val scopes: List<Method>)

    fun applicable(default: HookPoint?): Boolean = default?.let {
        it.className == "gh6.h" && it.methodName == "c" && it.paramClassNames == emptyList<String>()
    } == true

    fun applicableModern(loader: ClassLoader?, default: HookPoint?, cachedAutoSwitch: HookPoint? = null): Boolean =
        !applicable(default) && (cachedAutoSwitch != null || (loader != null && Lookup.hasClass(loader, THESEUS_QUALITY_SERVICE)))

    fun allowedAutoSwitchOwner(name: String): Boolean = allowedNonSystemOwner(name, EXTRA_BLOCKED)

    fun autoSwitchAbi(method: Method): Boolean =
        method.isConcreteMethod(static = true) && method.parameterCount == 0 && method.returnType == Boolean::class.javaPrimitiveType

    fun selectAutoSwitch(methods: Collection<Method>): Method? = methods.filter {
        autoSwitchAbi(it) && allowedAutoSwitchOwner(it.declaringClass.name)
    }.distinctBy(Method::toGenericString).singleOrNull()

    fun resolveAutoSwitch(loader: ClassLoader, point: HookPoint?): Method? = runCatching {
        if (point == null || point.viewField != null || point.paramClassNames != emptyList<String>() || !allowedAutoSwitchOwner(point.className)) return null
        val owner = Lookup.classOrNull(loader, point.className) ?: return null
        Lookup.methodOrNull(owner, point.methodName)?.takeIf(::autoSwitchAbi)
    }.getOrNull()

    fun needsQuery(loader: ClassLoader, defaultPoint: HookPoint?, cachedAutoSwitch: HookPoint?, enabled: Boolean, attempted: Boolean): Boolean =
        enabled && !attempted && applicableModern(loader, defaultPoint, cachedAutoSwitch) && resolveAutoSwitch(loader, cachedAutoSwitch) == null

    fun locateAutoSwitch(
        loader: ClassLoader, session: DexAssistSession?, defaultPoint: HookPoint?, enabled: Boolean, cachedAutoSwitch: HookPoint?, planned: Boolean
    ): HookPoint? {
        if (!enabled) return cachedAutoSwitch
        resolveAutoSwitch(loader, cachedAutoSwitch)?.let { return cachedAutoSwitch }
        if (!planned || !applicableModern(loader, defaultPoint, cachedAutoSwitch)) return null
        val selected = selectAutoSwitch((session?.result(query) as? DexAssistResult.Candidates)?.methods.orEmpty()) ?: return null
        return HookPoint(selected.declaringClass.name, selected.name, emptyList())
    }

    fun resolve(loader: ClassLoader): Roles? = runCatching {
        fun unique(owner: String, name: String, params: List<String>, ret: String, static: Boolean, public: Boolean): Method? =
            Lookup.classOrNull(loader, owner)?.let { type ->
                Lookup.declaredMethods(type, makeAccessible = true) {
                    it.name == name && it.parameterTypes.map(Class<*>::getName) == params && it.returnType.name == ret &&
                        it.isConcreteMethod(static) && Modifier.isPublic(it.modifiers) == public
                }.singleOrNull()
            }
        val reader = unique(StoryQualityLocator.SETTING_COMPANION, "getBoolean", listOf("java.lang.String", "boolean"), "boolean", false, true) ?: return null
        val request = unique("com.bilibili.ship.theseus.united.page.playview.PlayViewRepository", "b", listOf(BUILDER), BUILDER, false, false) ?: return null
        val pref = unique("com.bilibili.ship.theseus.united.player.mediaplay.n", "a", emptyList(), PREFERENCE, true, true) ?: return null
        val keel = unique("com.bilibili.ship.theseus.keel.player.h", "c", listOf("boolean"), PREFERENCE, true, false) ?: return null
        Roles(reader, listOf(request, pref, keel))
    }.getOrNull()
}

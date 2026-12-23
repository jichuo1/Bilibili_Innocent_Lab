// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter

import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.DexTargetSupport.allowedNonSystemOwner
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.DexTargetSupport.boundedMethodOwners
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.DexTargetSupport.hasAllClasses
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.DexTargetSupport.isConcreteClass
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.dex.DexAssistQuery
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.dex.DexAssistSession
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.KavaMemberLookup as Lookup
import java.lang.reflect.Modifier

/** 定位并结构验真游客/无痕播放器的核心实现类（`IPlayerCoreService`）。 */
internal object GuestPlayerCoreAdapter {
    const val I_PLAYER_CORE_SERVICE = "tv.danmaku.biliplayerv2.service.IPlayerCoreService"
    const val MEDIA_RESOURCE = "com.bilibili.lib.media.resource.MediaResource"
    const val MEDIA_ITEM = "tv.danmaku.videoplayer.coreV2.MediaItem"
    const val MEDIA_ITEM_PARAMS = "tv.danmaku.videoplayer.coreV2.transformer.MediaItemParams"
    const val LEGACY_CORE_CLASS = "lf6.p0"
    const val DIAGNOSTIC = "dex.assist.guest_player_core"
    val query = DexAssistQuery.GUEST_PLAYER_CORE_SERVICE
    private val EXTRA_BLOCKED = listOf("com.mall.", "com.bilibili.ship.theseus.")

    fun applicable(loader: ClassLoader): Boolean = hasAllClasses(loader, I_PLAYER_CORE_SERVICE, MEDIA_RESOURCE, MEDIA_ITEM_PARAMS)

    fun allowedOwnerName(name: String): Boolean =
        name != I_PLAYER_CORE_SERVICE && allowedNonSystemOwner(name, EXTRA_BLOCKED, rejectAnonymous = true)

    fun verify(loader: ClassLoader, owner: Class<*>): Boolean = runCatching {
        if (!allowedOwnerName(owner.name) || !owner.isConcreteClass()) return false
        val iface = Lookup.classOrNull(loader, I_PLAYER_CORE_SERVICE) ?: return false
        if (!iface.isAssignableFrom(owner)) return false
        val resource = Lookup.classOrNull(loader, MEDIA_RESOURCE) ?: return false
        val params = Lookup.classOrNull(loader, MEDIA_ITEM_PARAMS) ?: return false
        val item = Lookup.classOrNull(loader, MEDIA_ITEM)
        val hasPos = Lookup.methodOrNull(owner, "getCurrentPosition")
            ?.takeIf { !Modifier.isStatic(it.modifiers) && it.returnType == Int::class.javaPrimitiveType } != null
        val hasDur = Lookup.methodOrNull(owner, "getDuration")
            ?.takeIf { !Modifier.isStatic(it.modifiers) && (it.returnType == Int::class.javaPrimitiveType || it.returnType == Long::class.javaPrimitiveType) } != null
        if (!hasPos || !hasDur) return false
        val bool = Boolean::class.javaPrimitiveType!!
        val has3 = Lookup.methodOrNull(owner, "setMediaResource", resource, bool, params)?.let { !Modifier.isStatic(it.modifiers) } == true
        val has4 = item != null && Lookup.methodOrNull(owner, "setMediaResource", item, resource, bool, params)?.let { !Modifier.isStatic(it.modifiers) } == true
        has3 || has4
    }.getOrDefault(false)

    fun direct(loader: ClassLoader): Class<*>? = Lookup.classOrNull(loader, LEGACY_CORE_CLASS)?.takeIf { verify(loader, it) }

    fun resolve(loader: ClassLoader, cached: String?): Class<*>? =
        direct(loader) ?: cached?.takeIf(::allowedOwnerName)?.let { Lookup.classOrNull(loader, it) }?.takeIf { verify(loader, it) }

    fun needsQuery(loader: ClassLoader, cached: String?, enabled: Boolean, attempted: Boolean): Boolean =
        enabled && !attempted && applicable(loader) && resolve(loader, cached) == null

    fun locate(loader: ClassLoader, session: DexAssistSession?, enabled: Boolean, cached: String?, planned: Boolean): String? {
        if (!enabled) return cached
        resolve(loader, cached)?.let { return it.name }
        if (!planned) return null
        return session.boundedMethodOwners(query)?.filter { verify(loader, it) }?.singleOrNull()?.name
    }
}

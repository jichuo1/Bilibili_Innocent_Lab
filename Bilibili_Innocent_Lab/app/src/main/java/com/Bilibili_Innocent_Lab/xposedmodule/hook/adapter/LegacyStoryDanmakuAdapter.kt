// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter

import android.widget.ImageView
import com.Bilibili_Innocent_Lab.xposedmodule.hook.VersionAdapter.HookPoint
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.DexTargetSupport.boundedMethods
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.DexTargetSupport.toHookPoint
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.dex.DexAssistQuery
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.dex.DexAssistSession
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.KavaMemberLookup as Lookup
import java.lang.reflect.Method

/** 定位旧 Story 底部弹幕开关绑定方法（同 owner 多 `(player, Int) -> Unit` 重载时用 DEX 读写事实消歧）。 */
internal object LegacyStoryDanmakuAdapter {
    const val DIAGNOSTIC = "dex.assist.legacy_story_danmaku"
    val query = DexAssistQuery.LEGACY_STORY_DANMAKU_BIND
    const val OWNER = LegacyStoryDanmakuAccess.OWNER
    private const val MAX_CANDIDATES = 16

    fun applicable(loader: ClassLoader, toggleType: Class<*> = ImageView::class.java): Boolean =
        Lookup.classOrNull(loader, OWNER)?.let { LegacyStoryDanmakuAccess.resolvePlayerType(it, toggleType) } != null

    fun direct(loader: ClassLoader, toggleType: Class<*> = ImageView::class.java): HookPoint? =
        LegacyStoryDanmakuAccess.resolve(loader, toggleType, cachedBindMethod = null)?.bind?.toHookPoint()

    fun resolve(loader: ClassLoader, cached: HookPoint?, toggleType: Class<*> = ImageView::class.java): HookPoint? {
        if (cached == null || cached.className != OWNER || cached.viewField != null ||
            cached.paramClassNames?.size != 2 || cached.paramClassNames[1] != "int") return null
        return LegacyStoryDanmakuAccess.resolveWithCachedBind(loader, cached, toggleType)?.bind?.toHookPoint()
    }

    fun needsQuery(loader: ClassLoader, cached: HookPoint?, enabled: Boolean, attempted: Boolean, toggleType: Class<*> = ImageView::class.java): Boolean =
        enabled && !attempted && applicable(loader, toggleType) && direct(loader, toggleType) == null && resolve(loader, cached, toggleType) == null

    fun locate(
        loader: ClassLoader, session: DexAssistSession?, enabled: Boolean, cached: HookPoint?, planned: Boolean, toggleType: Class<*> = ImageView::class.java
    ): HookPoint? {
        if (!enabled) return cached
        direct(loader, toggleType)?.let { return cached?.takeIf { resolve(loader, it, toggleType) != null } }
        resolve(loader, cached, toggleType)?.let { return it }
        if (!planned) return null
        val owner = Lookup.classOrNull(loader, OWNER) ?: return null
        val player = LegacyStoryDanmakuAccess.resolvePlayerType(owner, toggleType) ?: return null
        return session.boundedMethods(query, MAX_CANDIDATES)
            ?.filter { it.declaringClass == owner && LegacyStoryDanmakuAccess.matchesBindCandidate(it, player) }
            ?.distinctBy(Method::toGenericString)?.singleOrNull()?.toHookPoint()
    }
}

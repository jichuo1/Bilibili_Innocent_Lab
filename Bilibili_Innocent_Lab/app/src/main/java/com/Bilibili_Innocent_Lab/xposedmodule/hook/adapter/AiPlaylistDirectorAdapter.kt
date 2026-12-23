// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter

import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.DexTargetSupport.allowedOwner
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.DexTargetSupport.boundedOwners
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.DexTargetSupport.hasAllClasses
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.dex.DexAssistQuery
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.dex.DexAssistSession
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.AiPlaylistSkipper

/** 定位 AI 连播跳过导演类（`$run$2` 漂移/根包扁平化兜底）；保留原路径 fast-path 并全 ABI 复核。 */
internal object AiPlaylistDirectorAdapter {
    const val DIAGNOSTIC = "dex.assist.ai_playlist_director"
    val query = DexAssistQuery.AI_PLAYLIST_DIRECTOR
    const val SERVICE_CLASS = AiPlaylistSkipper.SERVICE_CLASS
    private const val PLAYLIST_PACKAGE = "com.bilibili.ship.theseus.playlist."

    fun applicable(loader: ClassLoader): Boolean = hasAllClasses(loader, SERVICE_CLASS, AiPlaylistSkipper.MEDIA_DESCRIPTOR_CLASS)
    fun allowedOwnerName(name: String): Boolean = allowedOwner(name, PLAYLIST_PACKAGE)
    fun direct(loader: ClassLoader): String? = AiPlaylistSkipper.resolve(loader, cachedDirectorClass = null)?.directorClass?.name
    fun resolve(loader: ClassLoader, cached: String?): String? =
        cached?.takeIf(::allowedOwnerName)?.let { AiPlaylistSkipper.resolveDirector(loader, it)?.directorClass?.name }
    fun needsQuery(loader: ClassLoader, cached: String?, enabled: Boolean, attempted: Boolean): Boolean =
        enabled && !attempted && applicable(loader) && direct(loader) == null && resolve(loader, cached) == null

    fun locate(loader: ClassLoader, session: DexAssistSession?, enabled: Boolean, cached: String?, planned: Boolean): String? {
        if (!enabled) return cached
        direct(loader)?.let { return cached?.takeIf { resolve(loader, it) != null } }
        resolve(loader, cached)?.let { return it }
        if (!planned) return null
        return session.boundedOwners(query)
            ?.filter { allowedOwnerName(it.name) && AiPlaylistSkipper.resolveDirector(loader, it.name) != null }
            ?.singleOrNull()?.name
    }
}

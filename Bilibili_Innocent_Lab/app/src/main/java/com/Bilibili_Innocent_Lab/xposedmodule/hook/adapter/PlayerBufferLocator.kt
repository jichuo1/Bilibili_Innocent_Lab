// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter

import android.content.Context
import android.os.Bundle
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.MemberReflectSupport.BOOL
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.MemberReflectSupport.INT
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.MemberReflectSupport.LONG
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.MemberReflectSupport.cls
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.MemberReflectSupport.findMethod
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.MemberReflectSupport.iface
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.MemberReflectSupport.namedField
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.KavaMemberLookup as Lookup
import java.lang.reflect.Field
import java.lang.reflect.Method
import java.lang.reflect.Modifier

/** Only library business anchors; the obfuscated core owner comes from the handler's real result. */
internal object PlayerBufferLocator {
    const val ITEM = "tv.danmaku.ijk.media.player.IjkMediaPlayerItem"
    const val PLAYER = "tv.danmaku.ijk.media.player.IjkMediaPlayer"
    const val ASSET = "tv.danmaku.ijk.media.player.IjkMediaAsset"
    const val CORE = "tv.danmaku.biliplayerv2.service.IPlayerCoreService"

    data class Points(
        val item: Class<*>, val asset: Class<*>, val core: Class<*>, val resource: Class<*>,
        val params: Class<*>, val normalHandler: Class<*>,
        val handlerGetter: Method, val coreCurrent: Method, val realItem: Method,
        val playerCurrent: Method, val playerSelection: List<Method>,
        val init: Method, val options: Method, val bundleMethods: List<Method>,
        val scheme: Method, val assetField: Field, val context: Field, val vodType: Field,
        val stopped: Field, val released: Field, val assetDrm: Method, val streams: Method,
        val streamDrm: Method, val segments: Method, val segmentSize: Method,
        val segmentDuration: Method, val segmentUrl: Method, val lifecycle: List<Method>,
        val existingItemParameter: Class<*>? = null
    ) {
        val creatorCount: Int get() = if (existingItemParameter == null) 2 else 3
    }

    data class CreationMethod(val method: Method, val autoStartIndex: Int?)

    fun resolve(loader: ClassLoader): Points? = runCatching {
        val item = loader.cls(ITEM) ?: return null
        val player = loader.cls(PLAYER) ?: return null
        val asset = loader.cls(ASSET) ?: return null
        val config = loader.cls("tv.danmaku.ijk.media.player.IjkMediaConfigParams") ?: return null
        val core = loader.iface(CORE) ?: return null
        val resource = loader.cls("com.bilibili.lib.media.resource.MediaResource") ?: return null
        val params = loader.cls("tv.danmaku.videoplayer.coreV2.transformer.MediaItemParams") ?: return null
        val normal = loader.cls("tv.danmaku.biliplayerv2.service.NormalVideoPlayHandler") ?: return null
        val handler = loader.cls("tv.danmaku.biliplayerv2.service.VideoPlayHandler") ?: return null
        val wrapper = loader.cls("tv.danmaku.videoplayer.coreV2.adapter.ijk.IjkMediaItem") ?: return null
        val mediaItem = loader.cls("tv.danmaku.videoplayer.coreV2.MediaItem") ?: return null
        val stream = loader.cls("$ASSET\$MediaAssetStream") ?: return null
        val segment = loader.cls("$ASSET\$MediaAssertSegment") ?: return null
        val bundleOwners = listOf("tv.danmaku.ijk.media.player.IIjkMediaPlayerItem\$Stub\$Proxy", "tv.danmaku.ijk.media.player.services.IjkMediaPlayerItemClient")
            .mapNotNull { loader.cls(it) }.ifEmpty { return null }
        val bundleMethods = bundleOwners.map { it.findMethod("setOptionBundle", Void.TYPE, INT, Bundle::class.java) ?: return null }.distinctBy(Method::toGenericString)
        val context = item.namedField("mContext", Context::class.java) ?: return null
        val assetField = item.namedField("mMediaAsset", asset) ?: return null
        val vodType = Lookup.fieldOrNull(item, "mVodType")?.takeIf { it.type.isEnum } ?: return null
        val stopped = item.namedField("mIsStop", BOOL) ?: return null
        val released = item.namedField("mIsReleased", BOOL) ?: return null
        val lifecycle = listOf("stop", "reset", "release").map { item.findMethod(it, Void.TYPE) ?: return null }
        val selection = listOf("setIjkMediaPlayerItem", "replaceCurrentItem", "removeIjkMediaPlayerItem").map { player.findMethod(it, Void.TYPE, item) ?: return null }
        val existingItem = mediaItem.takeIf { core.findMethod("setMediaResource", Void.TYPE, it, resource, BOOL, params, allowAbstract = true) != null }
        Points(
            item, asset, core, resource, params, normal,
            handler.findMethod("getMPlayerCoreService", core) ?: return null,
            core.findMethod("getCurrentMediaItem", mediaItem, allowAbstract = true) ?: return null,
            wrapper.findMethod("realMediaItem", item) ?: return null,
            player.findMethod("getIjkMediaPlayerItem", item) ?: return null, selection,
            item.findMethod("init", Void.TYPE, asset, config) ?: return null,
            item.findMethod("setItemOptions", Void.TYPE) ?: return null, bundleMethods,
            item.findMethod("getScheme", INT) ?: return null,
            assetField, context, vodType, stopped, released,
            asset.findMethod("getDrmType", INT) ?: return null, asset.findMethod("getStreamList", List::class.java) ?: return null,
            stream.findMethod("getDrmType", INT) ?: return null, stream.findMethod("getMediaAssertSegments", List::class.java) ?: return null,
            segment.findMethod("getSize", LONG) ?: return null, segment.findMethod("getDuration", INT) ?: return null,
            segment.findMethod("getUrl", String::class.java) ?: return null, lifecycle, existingItem
        )
    }.getOrNull()

    fun currentCreationMethods(owner: Class<*>, point: Points): List<CreationMethod> {
        if (!point.core.isAssignableFrom(owner)) return emptyList()
        fun concreteVoid(m: Method) = m.returnType == Void.TYPE && !Modifier.isAbstract(m.modifiers) && !Modifier.isStatic(m.modifiers)
        return listOfNotNull(
            Lookup.inheritedMethodOrNull(owner, "play")?.takeIf(::concreteVoid)?.let { CreationMethod(it, null) },
            Lookup.inheritedMethodOrNull(owner, "setMediaResource", point.resource, BOOL, point.params)?.takeIf(::concreteVoid)?.let { CreationMethod(it, 1) },
            point.existingItemParameter?.let { Lookup.inheritedMethodOrNull(owner, "setMediaResource", it, point.resource, BOOL, point.params)?.takeIf(::concreteVoid)?.let { m -> CreationMethod(m, 2) } }
        )
    }
}

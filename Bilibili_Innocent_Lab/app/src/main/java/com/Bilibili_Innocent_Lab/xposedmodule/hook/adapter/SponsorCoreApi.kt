// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter

import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.MemberReflectSupport.BOOL
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.MemberReflectSupport.INT
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.MemberReflectSupport.LONG
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.MemberReflectSupport.cls
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.MemberReflectSupport.iface
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.MemberReflectSupport.inheritedMethod
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.KavaMemberLookup as Lookup
import java.lang.reflect.Method

/** 播放器内核 `IPlayerCoreService` 与观察者框架契约，详情页与 Story 共用同一份校验。 */
internal class SponsorCoreApi private constructor(
    val base: CoreBase,
    val realPosition: Method, val realDuration: Method,
    private val currentMedia: Method, private val mediaId: Method
) {
    val core: Class<*> get() = base.core
    val position: Method get() = base.position
    val duration: Method get() = base.duration
    val state: Method get() = base.state
    val seek: Method get() = base.seek
    val registerProgress: Method get() = base.registerProgress
    val unregisterProgress: Method get() = base.unregisterProgress
    val registerSeek: Method get() = base.registerSeek
    val unregisterSeek: Method get() = base.unregisterSeek
    val registerState: Method get() = base.registerState
    val unregisterState: Method get() = base.unregisterState
    val registerRelease: Method get() = base.registerRelease
    val unregisterRelease: Method get() = base.unregisterRelease
    val progressObserver: Class<*> get() = base.progressObserver
    val seekObserver: Class<*> get() = base.seekObserver
    val stateObserver: Class<*> get() = base.stateObserver
    val releaseObserver: Class<*> get() = base.releaseObserver

    internal class CoreBase(
        val core: Class<*>, val position: Method, val duration: Method, val state: Method, val seek: Method,
        val registerProgress: Method, val unregisterProgress: Method, val registerSeek: Method, val unregisterSeek: Method,
        val registerState: Method, val unregisterState: Method, val registerRelease: Method, val unregisterRelease: Method,
        val progressObserver: Class<*>, val seekObserver: Class<*>, val stateObserver: Class<*>, val releaseObserver: Class<*>
    )

    fun loadedId(target: Any): String? = runCatching { currentMedia.invoke(target)?.let { mediaId.invoke(it) as? String } }.getOrNull()
    fun int(getter: Method, target: Any): Int? = runCatching { getter.invoke(target) as? Int }.getOrNull()

    companion object {
        const val CORE_CLASS = "tv.danmaku.biliplayerv2.service.IPlayerCoreService"
        const val MEDIA_ITEM_CLASS = "tv.danmaku.videoplayer.coreV2.MediaItem"
        private const val SERVICE = "tv.danmaku.biliplayerv2.service."

        internal fun resolveBase(loader: ClassLoader): CoreBase? = runCatching {
            val core = Lookup.classOrNull(loader, CORE_CLASS)?.takeIf { it.isInterface } ?: return null
            val progress = loader.iface(SERVICE + "PlayerProgressObserver") ?: return null
            val seekObs = loader.iface(SERVICE + "PlayerSeekObserver") ?: return null
            val stateObs = loader.iface(SERVICE + "PlayerStateObserver") ?: return null
            val release = loader.iface(SERVICE + "IPlayerReleaseObserver") ?: return null
            if (progress.inheritedMethod("onPlayerProgressChange", Void.TYPE, INT, INT) == null ||
                seekObs.inheritedMethod("onSeekStart", Void.TYPE, LONG) == null ||
                seekObs.inheritedMethod("onSeekComplete", Void.TYPE, LONG) == null ||
                stateObs.inheritedMethod("onPlayerStateChanged", Void.TYPE, INT) == null ||
                release.inheritedMethod("onPlayerWillRelease", Void.TYPE) == null) return null
            CoreBase(
                core,
                core.inheritedMethod("getCurrentPosition", INT) ?: return null,
                core.inheritedMethod("getDuration", INT) ?: return null,
                core.inheritedMethod("getState", INT) ?: return null,
                core.inheritedMethod("seekTo", Void.TYPE, INT, BOOL) ?: return null,
                core.inheritedMethod("registerPlayerProgressObserver", Void.TYPE, progress) ?: return null,
                core.inheritedMethod("unregisterPlayerProgressObserver", Void.TYPE, progress) ?: return null,
                core.inheritedMethod("registerSeekObserver", Void.TYPE, seekObs) ?: return null,
                core.inheritedMethod("unregisterSeekObserver", Void.TYPE, seekObs) ?: return null,
                core.inheritedMethod("registerState", Void.TYPE, stateObs, IntArray::class.java) ?: return null,
                core.inheritedMethod("unregisterState", Void.TYPE, stateObs) ?: return null,
                core.inheritedMethod("addPlayerReleaseObserver", Void.TYPE, release) ?: return null,
                core.inheritedMethod("removePlayerReleaseObserver", Void.TYPE, release) ?: return null,
                progress, seekObs, stateObs, release
            )
        }.getOrNull()

        fun resolve(loader: ClassLoader): SponsorCoreApi? = runCatching {
            val base = resolveBase(loader) ?: return null
            val mediaItem = loader.cls(MEDIA_ITEM_CLASS) ?: return null
            SponsorCoreApi(
                base,
                base.core.inheritedMethod("getRealCurrentPosition", INT) ?: return null,
                base.core.inheritedMethod("getRealDuration", INT) ?: return null,
                base.core.inheritedMethod("getCurrentMediaItem", mediaItem) ?: return null,
                mediaItem.inheritedMethod("getId", String::class.java) ?: return null
            )
        }.getOrNull()
    }
}

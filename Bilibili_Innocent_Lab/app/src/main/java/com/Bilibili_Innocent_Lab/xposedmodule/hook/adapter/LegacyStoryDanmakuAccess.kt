// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter

import android.widget.ImageView
import com.Bilibili_Innocent_Lab.xposedmodule.hook.VersionAdapter
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.MemberReflectSupport.INT
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.MemberReflectSupport.cls
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.MemberReflectSupport.isInstanceMethod
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.MemberReflectSupport.uniqueDeclaredMethod
import java.lang.reflect.Method

/** 旧 Story 底部开关：通过稳定访问器和唯一播放器绑定签名定位，不按混淆生命周期名猜测。 */
internal class LegacyStoryDanmakuAccess private constructor(
    val owner: Class<*>, val setter: Method, val bind: Method, private val getter: Method
) {
    fun toggle(controller: Any): Any? = getter.invoke(controller)

    companion object {
        const val OWNER = "com.bilibili.video.story.action.StoryAbsController"
        private const val REPACKAGED_PLAYER_919 = "iwr0"

        internal fun isAllowedPlayerType(type: Class<*>): Boolean =
            !type.isPrimitive && !type.isArray && !type.isEnum && (type.name.startsWith("com.bilibili.video.story.player.") || '.' !in type.name)

        internal fun matchesBindCandidate(method: Method, playerType: Class<*>): Boolean =
            method.isInstanceMethod() && method.returnType == Void.TYPE && method.parameterTypes.contentEquals(arrayOf(playerType, INT))

        private fun resolveCore(owner: Class<*>, toggleType: Class<*>): Triple<Method, Method, Class<*>>? {
            val getter = owner.uniqueDeclaredMethod { it.isInstanceMethod() && it.name == "getMDanmakuToggle" && it.parameterCount == 0 && it.returnType == toggleType } ?: return null
            val setter = owner.uniqueDeclaredMethod { it.isInstanceMethod() && it.name == "setMDanmakuToggle" && it.returnType == Void.TYPE && it.parameterTypes.contentEquals(arrayOf(toggleType)) } ?: return null
            val player = owner.uniqueDeclaredMethod { it.isInstanceMethod() && it.name == "getMPlayer" && it.parameterCount == 0 && isAllowedPlayerType(it.returnType) }?.returnType ?: return null
            return Triple(getter, setter, player)
        }

        internal fun resolvePlayerType(owner: Class<*>, toggleType: Class<*> = ImageView::class.java): Class<*>? =
            runCatching { resolveCore(owner, toggleType)?.third }.getOrNull()

        private fun resolveCachedBindMethod(owner: Class<*>, player: Class<*>, cached: VersionAdapter.HookPoint?): Method? {
            if (cached == null || cached.className != OWNER || cached.viewField != null) return null
            if (cached.paramClassNames != null && cached.paramClassNames != listOf(player.name, "int")) return null
            return owner.uniqueDeclaredMethod { it.name == cached.methodName && matchesBindCandidate(it, player) }
        }

        internal fun resolveWithCachedBind(loader: ClassLoader, cachedBindMethod: VersionAdapter.HookPoint, toggleType: Class<*> = ImageView::class.java): LegacyStoryDanmakuAccess? = runCatching {
            val owner = loader.cls(OWNER) ?: return null
            val (getter, setter, player) = resolveCore(owner, toggleType) ?: return null
            LegacyStoryDanmakuAccess(owner, setter, resolveCachedBindMethod(owner, player, cachedBindMethod) ?: return null, getter)
        }.getOrNull()

        fun resolve(loader: ClassLoader, toggleType: Class<*> = ImageView::class.java, cachedBindMethod: VersionAdapter.HookPoint? = null): LegacyStoryDanmakuAccess? = runCatching {
            val owner = loader.cls(OWNER) ?: return null
            val (getter, setter, player) = resolveCore(owner, toggleType) ?: return null
            val directBind = owner.uniqueDeclaredMethod { matchesBindCandidate(it, player) && (player.name != REPACKAGED_PLAYER_919 || it.name == "K0") }
            LegacyStoryDanmakuAccess(owner, setter, directBind ?: resolveCachedBindMethod(owner, player, cachedBindMethod) ?: return null, getter)
        }.getOrNull()
    }
}

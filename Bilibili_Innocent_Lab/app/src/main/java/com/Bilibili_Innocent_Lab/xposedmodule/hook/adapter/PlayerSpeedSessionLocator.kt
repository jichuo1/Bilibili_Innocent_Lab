// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter

import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.DexTargetSupport.MAX_CANDIDATES
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.DexTargetSupport.hasAllClasses
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.MemberReflectSupport.BOOL
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.MemberReflectSupport.FLOAT
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.MemberReflectSupport.LONG
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.MemberReflectSupport.cls
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.MemberReflectSupport.exactMethod
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.MemberReflectSupport.isInstanceMethod
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.MemberReflectSupport.namedField
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.MemberReflectSupport.typedField
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.MemberReflectSupport.uniqueDeclaredCtor
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.MemberReflectSupport.uniqueDeclaredField
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.MemberReflectSupport.uniqueDeclaredMethod
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.dex.DexAssistQuery
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.dex.DexAssistResult
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.dex.DexAssistSession
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.KavaMemberLookup as Lookup
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.ref.isStatic
import org.json.JSONObject
import java.lang.reflect.Constructor
import java.lang.reflect.Field
import java.lang.reflect.Method

/** 仅保存已验真的 owner/wrapper 类名；缓存恢复时必须经当前 ClassLoader 以 modern 全 ABI 复验。 */
data class PlayerSpeedSessionClasses(val owner: String, val wrapper: String?) {
    fun toJson() = JSONObject().put("owner", owner).put("wrapper", wrapper ?: JSONObject.NULL)

    companion object {
        fun fromJson(value: JSONObject): PlayerSpeedSessionClasses? {
            fun name(k: String) = value.optString(k).takeIf { it.length in 1..512 && it.all { c -> c.isLetterOrDigit() || c in "._$" } }
            val wrapper = if (value.isNull("wrapper")) null else name("wrapper") ?: return null
            return PlayerSpeedSessionClasses(name("owner") ?: return null, wrapper)
        }
    }
}

/** Stable business anchors; obfuscated owners are derived from validated member types. */
internal object PlayerSpeedSessionLocator {
    const val RUN = "com.bilibili.ship.theseus.keel.player.TheseusKeelPlayer\$runPlayable\$1"
    const val PARAMS = "com.bilibili.app.gemini.base.player.GeminiCommonPlayableParams"
    const val CORE = "tv.danmaku.biliplayerv2.service.IPlayerCoreService"
    const val CONTEXT = "tv.danmaku.videoplayer.coreV2.MediaPlayContextImpl"
    const val PREPARED = "tv.danmaku.ijk.media.player.IMediaPlayer\$OnPreparedListener"
    const val PLAYER = "tv.danmaku.ijk.media.player.IMediaPlayer"
    const val RESOURCE = "com.bilibili.lib.media.resource.MediaResource"
    const val INDEX = "com.bilibili.lib.media.resource.PlayIndex"
    const val ITEM = "tv.danmaku.videoplayer.coreV2.MediaItem"
    const val WRAPPER = "com.bilibili.ship.theseus.united.player.oldway.playercontainer.TheseusPlayerContainerProvider\$providePlayerContainer\$playerContainer\$1\$1\$1"
    private const val KEEL_PACKAGE = "com.bilibili.ship.theseus.keel.player."
    private const val KEEL_PACKAGE_V2 = "com.bilibili.ship.theseus2.keel.player."
    private const val CONTINUATION = "kotlin.coroutines.Continuation"
    private const val CONTINUATION_IMPL = "kotlin.coroutines.jvm.internal.ContinuationImpl"
    const val DIAGNOSTIC = "dex.assist.player_speed_session"
    val queries = setOf(DexAssistQuery.SPONSOR_RUN_PLAYABLE, DexAssistQuery.SPONSOR_PLAYER_WRAPPER)

    data class Modern(val run: Method, val active: Method, val params: Method, val aid: Method, val cid: Method, val manager: Field, val wrapper: Constructor<*>?)
    data class Prepared(
        val register: Method, val core: Class<*>, val listener: Class<*>, val player: Class<*>,
        val media: Method, val item: Method, val itemId: Method, val index: Method, val from: Field,
        val speed: Method, val allowedSources: Set<String>
    )

    private fun isKeelPackage(name: String) = name.startsWith(KEEL_PACKAGE) || name.startsWith(KEEL_PACKAGE_V2)

    fun applicable(loader: ClassLoader): Boolean = hasAllClasses(loader, PARAMS, PlayerSpeedLocator.SPEED_MANAGER)
    fun needsQuery(enabled: Boolean, applicable: Boolean, directFound: Boolean) = enabled && applicable && !directFound
    fun refreshCache(enabled: Boolean, applicable: Boolean, directFound: Boolean, cachedFound: Boolean, attempted: Boolean) =
        needsQuery(enabled, applicable, directFound) && !cachedFound && !attempted
    fun refreshCache(
        enabled: Boolean, applicable: () -> Boolean, directFound: () -> Boolean, cachedFound: () -> Boolean, attempted: () -> Boolean
    ): Boolean = enabled && !attempted() && applicable() && !cachedFound() && !directFound()

    fun modern(loader: ClassLoader): Modern? = runCatching {
        val cont = loader.cls(RUN) ?: return null
        val params = loader.cls(PARAMS) ?: return null
        val manager = loader.cls(PlayerSpeedLocator.SPEED_MANAGER) ?: return null
        val owner = cont.uniqueDeclaredField { !it.isStatic && isKeelPackage(it.type.name) && it.type != cont }?.type ?: return null
        modern(owner, params, manager, loader.cls(WRAPPER))
    }.getOrNull()

    fun modern(loader: ClassLoader, cached: PlayerSpeedSessionClasses?): Modern? = modern(loader) ?: cached?.let { resolve(loader, it) }

    fun resolve(loader: ClassLoader, classes: PlayerSpeedSessionClasses): Modern? = runCatching {
        val owner = loader.cls(classes.owner) ?: return null
        val params = loader.cls(PARAMS) ?: return null
        val manager = loader.cls(PlayerSpeedLocator.SPEED_MANAGER) ?: return null
        val wrapper = classes.wrapper?.let { loader.cls(it) ?: return null }
        modern(owner, params, manager, wrapper)
    }.getOrNull()

    fun assisted(loader: ClassLoader, session: DexAssistSession?): PlayerSpeedSessionClasses? {
        val run = session?.result(DexAssistQuery.SPONSOR_RUN_PLAYABLE) as? DexAssistResult.Candidates ?: return null
        val wrappers = session.result(DexAssistQuery.SPONSOR_PLAYER_WRAPPER) as? DexAssistResult.Candidates ?: return null
        return select(loader, run, wrappers)
    }

    fun select(loader: ClassLoader, run: DexAssistResult.Candidates, wrappers: DexAssistResult.Candidates): PlayerSpeedSessionClasses? {
        if (run.methods.size > MAX_CANDIDATES || wrappers.methods.size > MAX_CANDIDATES) return null
        val params = loader.cls(PARAMS) ?: return null
        val manager = loader.cls(PlayerSpeedLocator.SPEED_MANAGER) ?: return null
        val wrapperClasses = (wrappers.methods.map(Method::getDeclaringClass) + listOfNotNull(loader.cls(WRAPPER))).distinct()
        val verified = run.methods.map(Method::getDeclaringClass).distinct().flatMap { owner ->
            (wrapperClasses + listOf(null)).mapNotNull { w -> modern(owner, params, manager, w)?.let { owner to it.wrapper?.declaringClass } }
        }.distinct()
        val (owner, passed) = verified.groupBy({ it.first }, { it.second }).entries.singleOrNull() ?: return null
        val concrete = passed.filterNotNull().distinct()
        return if (concrete.size > 1) null else PlayerSpeedSessionClasses(owner.name, concrete.singleOrNull()?.name)
    }

    internal fun modern(owner: Class<*>, params: Class<*>, manager: Class<*>, wrapperClass: Class<*>?): Modern? {
        val managerField = owner.typedField(manager) ?: return null
        val aid = params.exactMethod("getAvid", LONG, allowAbstract = true) ?: return null
        val cid = params.exactMethod("getCid", LONG, allowAbstract = true) ?: return null
        val wrapper = wrapperClass?.uniqueDeclaredCtor {
            val p = it.parameterTypes
            p.size == 3 && p[0].name == CORE && p[1] === owner && p[2].name == "kotlinx.coroutines.CoroutineScope"
        }
        val methods = Lookup.declaredMethods(owner, true)
        return methods.mapNotNull { run ->
            if (!run.isInstanceMethod() || run.returnType != Any::class.java || run.parameterCount != 2) return@mapNotNull null
            val (playable, cont) = run.parameterTypes
            if (!playable.isInterface || (cont.name != CONTINUATION && cont.name != CONTINUATION_IMPL)) return@mapNotNull null
            val relocated = wrapper != null && cont.name == CONTINUATION_IMPL && PlayerSpeedMenuAdapter.flattenedOwner(playable.name)
            if (!isKeelPackage(playable.name) && !relocated) return@mapNotNull null
            val active = methods.singleOrNull { it.isInstanceMethod() && it.parameterCount == 0 && it.returnType == playable } ?: return@mapNotNull null
            val getParams = playable.uniqueDeclaredMethod { !it.isStatic && !it.isBridge && it.parameterCount == 0 && it.returnType == params } ?: return@mapNotNull null
            Modern(run, active, getParams, aid, cid, managerField, wrapper)
        }.singleOrNull()
    }

    fun prepared(loader: ClassLoader): Prepared? = runCatching {
        val core = loader.cls(CORE) ?: return null
        val listener = loader.cls(PREPARED) ?: return null
        val context = loader.cls(CONTEXT) ?: return null
        val player = loader.cls(PLAYER) ?: return null
        val resource = loader.cls(RESOURCE) ?: return null
        val item = loader.cls(ITEM) ?: return null
        val index = loader.cls(INDEX) ?: return null
        val register = context.exactMethod("setOnPreparedListener", Void.TYPE, listener, allowAbstract = true) ?: return null
        val sources = listOf("FROM__BANGUMI", "FROM__DOWNLOADED", "FROM__PUGV", "FROM__VOD_COMMON", "FROM__VUPLOAD")
            .mapNotNull { index.namedField(it, String::class.java, static = true)?.get(null) as? String }.toSet()
        if (sources.isEmpty()) return null
        Prepared(
            register, core, listener, player,
            core.exactMethod("getMediaResource", resource, allowAbstract = true) ?: return null,
            core.exactMethod("getCurrentMediaItem", item, allowAbstract = true) ?: return null,
            item.exactMethod("getId", String::class.java, allowAbstract = true) ?: return null,
            resource.exactMethod("getPlayIndex", index, allowAbstract = true) ?: return null,
            index.namedField("mFrom", String::class.java) ?: return null,
            core.exactMethod("getPlaySpeed", FLOAT, BOOL, allowAbstract = true) ?: return null,
            sources
        )
    }.getOrNull()
}

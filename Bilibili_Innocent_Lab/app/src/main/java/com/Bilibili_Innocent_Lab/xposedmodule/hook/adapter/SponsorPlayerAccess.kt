// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter

import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.MemberReflectSupport.INT
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.MemberReflectSupport.LONG
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.MemberReflectSupport.cls
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.MemberReflectSupport.iface
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.MemberReflectSupport.inheritedMethod
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.MemberReflectSupport.isInstanceMethod
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.MemberReflectSupport.namedField
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.MemberReflectSupport.staticSingleton
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.MemberReflectSupport.uniqueDeclaredCtor
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.MemberReflectSupport.uniqueDeclaredField
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.sponsor.SponsorVideoId
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.KavaMemberLookup as Lookup
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.ref.isStatic
import java.lang.reflect.Constructor
import java.lang.reflect.Field
import java.lang.reflect.Method

/** 31 样本共享的业务边界；仅安装期查找，运行期只用已验证的成员。 */
internal class SponsorPlayerAccess private constructor(
    val run: Method, val wrapper: Constructor<*>, val wrapperOwnerIndex: Int, val wrapperCoreIndex: Int,
    val scope: Constructor<*>?, val containerScope: ContainerScope?, val active: Method,
    private val continuation: Class<*>, private val continuationOwner: Field, private val runLabel: Field,
    private val params: Method, private val bvid: Method, private val cid: Method, private val aid: Method,
    private val business: Method, private val ugc: Any,
    private val coreBase: SponsorCoreApi.CoreBase
) {
    val position: Method get() = coreBase.position
    val duration: Method get() = coreBase.duration
    val state: Method get() = coreBase.state
    val seek: Method get() = coreBase.seek
    val registerProgress: Method get() = coreBase.registerProgress
    val unregisterProgress: Method get() = coreBase.unregisterProgress
    val registerSeek: Method get() = coreBase.registerSeek
    val unregisterSeek: Method get() = coreBase.unregisterSeek
    val registerState: Method get() = coreBase.registerState
    val unregisterState: Method get() = coreBase.unregisterState
    val registerRelease: Method get() = coreBase.registerRelease
    val unregisterRelease: Method get() = coreBase.unregisterRelease
    val progressObserver: Class<*> get() = coreBase.progressObserver
    val seekObserver: Class<*> get() = coreBase.seekObserver
    val stateObserver: Class<*> get() = coreBase.stateObserver
    val releaseObserver: Class<*> get() = coreBase.releaseObserver

    class ContainerScope(val constructor: Constructor<*>, val contextIndex: Int, val containerIndex: Int, val core: Method)
    class WrapperBinding(val constructor: Constructor<*>, val ownerIndex: Int, val coreIndex: Int)

    fun bound(owner: Any, requested: Any?, resumed: Any?): Boolean = runCatching {
        val current = active.invoke(owner) ?: return false
        if (requested != null) current === requested
        else resumed != null && continuation.isInstance(resumed) && continuationOwner.get(resumed) === owner && runLabel.getInt(resumed) == 2
    }.getOrDefault(false)

    @Volatile private var derivedBvid: Pair<Long, String>? = null

    fun video(owner: Any, diagnostic: ((String) -> Unit)? = null): SponsorVideoId? = runCatching {
        fun fail(reason: String): SponsorVideoId? { diagnostic?.invoke(reason); return null }
        val playable = active.invoke(owner) ?: return fail("missing-active")
        val values = params.invoke(playable) ?: return fail("missing-params")
        if (business.invoke(values) !== ugc) return fail("non-ugc")
        val avid = (aid.invoke(values) as? Long)?.takeIf { it > 0 } ?: return fail("invalid-aid")
        val part = (cid.invoke(values) as? Long)?.takeIf { it > 0 } ?: return fail("invalid-cid")
        val supplied = bvid.invoke(values) as? String ?: return fail("missing-bvid")
        val id = if (supplied.isEmpty()) {
            val cached = derivedBvid
            val converted = if (cached?.first == avid) cached.second
            else SponsorVideoId.bvidFromAvid(avid)?.also { derivedBvid = avid to it } ?: return fail("invalid-aid")
            diagnostic?.invoke("aid-derived"); converted
        } else supplied
        runCatching { SponsorVideoId(id, part) }.getOrElse { fail("invalid-bvid") }
    }.getOrElse { diagnostic?.invoke("read-failed"); null }

    companion object {
        const val RUN_CLASS = "com.bilibili.ship.theseus.keel.player.TheseusKeelPlayer\$runPlayable\$1"
        const val PARAMS_CLASS = "com.bilibili.app.gemini.base.player.GeminiCommonPlayableParams"
        const val CORE_CLASS = SponsorCoreApi.CORE_CLASS
        const val ACCURATE_SEEK = true
        const val WRAPPER_CLASS = "com.bilibili.ship.theseus.united.player.oldway.playercontainer.TheseusPlayerContainerProvider\$providePlayerContainer\$playerContainer\$1\$1\$1"
        const val SCOPE_CLASS = "com.bilibili.ship.theseus.united.player.oldway.playercontainer.BadNetworkTipService"
        const val CONTAINER_SCOPE_CLASS = "com.bilibili.ship.theseus.united.player.oldway.playercontainer.TheseusPlayerContainerProvider\$providePlayerContainer\$2"
        const val CONTAINER_CLASS = "tv.danmaku.biliplayerv2.PlayerContainer"
        const val CONTAINER_INTERFACE = "tv.danmaku.biliplayerv2.IPlayerContainer"
        private const val FAMILY = "com.bilibili.ship.theseus.keel.player."
        private const val FAMILY_V2 = "com.bilibili.ship.theseus2.keel.player."

        internal fun isKeelPlayerClass(name: String): Boolean = name.startsWith(FAMILY) || name.startsWith(FAMILY_V2)

        internal fun findParamsGetter(playable: Class<*>, paramsClass: Class<*>): Method? =
            Lookup.methods(playable, includeSuperclasses = true, makeAccessible = true) {
                !it.isStatic && !it.isBridge && it.parameterCount == 0 && it.returnType == paramsClass
            }.distinctBy { it.name to it.parameterTypes.toList() }.singleOrNull()

        internal fun isPlayableInterface(candidate: Class<*>, paramsClass: Class<*>): Boolean =
            candidate.isInterface && (isKeelPlayerClass(candidate.name) || PlayerSpeedMenuAdapter.flattenedOwner(candidate.name)) &&
                findParamsGetter(candidate, paramsClass) != null

        internal fun resolveRunSurface(owner: Class<*>, paramsClass: Class<*>): Triple<Method, Method, Method>? {
            val methods = Lookup.declaredMethods(owner, true)
            return methods.mapNotNull { run ->
                if (!run.isInstanceMethod() || run.returnType != Any::class.java || run.parameterCount != 2) return@mapNotNull null
                val (playable, contType) = run.parameterTypes
                if (contType.name != "kotlin.coroutines.Continuation" && contType.name != "kotlin.coroutines.jvm.internal.ContinuationImpl") return@mapNotNull null
                if (!isPlayableInterface(playable, paramsClass)) return@mapNotNull null
                val parameters = findParamsGetter(playable, paramsClass) ?: return@mapNotNull null
                val active = methods.singleOrNull { it.isInstanceMethod() && it.parameterCount == 0 && it.returnType == playable } ?: return@mapNotNull null
                Triple(run, active, parameters)
            }.singleOrNull()
        }

        internal fun resolveContinuationOwnerField(continuation: Class<*>, paramsClass: Class<*>): Field? =
            continuation.uniqueDeclaredField { !it.isStatic && isKeelPlayerClass(it.type.name) && it.type != continuation }
                ?: continuation.uniqueDeclaredField {
                    !it.isStatic && !it.type.isPrimitive && !it.type.isArray && !it.type.isInterface &&
                        it.type != continuation && PlayerSpeedMenuAdapter.flattenedOwner(it.type.name) && resolveRunSurface(it.type, paramsClass) != null
                }

        fun resolve(
            loader: ClassLoader, continuationName: String = RUN_CLASS,
            wrapperName: String = WRAPPER_CLASS, containerScopeName: String? = CONTAINER_SCOPE_CLASS
        ): SponsorPlayerAccess? = runCatching {
            val cont = loader.cls(continuationName) ?: return null
            val runLabel = cont.namedField("label", INT) ?: return null
            val params = loader.cls(PARAMS_CLASS) ?: return null
            val coreBase = SponsorCoreApi.resolveBase(loader) ?: return null
            val core = coreBase.core
            val wrapper = loader.cls(wrapperName) ?: return null
            val contOwner = resolveContinuationOwnerField(cont, params) ?: return null
            val owner = contOwner.type
            val (run, active, parameters) = resolveRunSurface(owner, params) ?: return null
            val binding = resolveWrapper(wrapper, core, owner) ?: return null
            val context = loader.cls("android.content.Context") ?: return null
            val scope = loader.cls(SCOPE_CLASS)?.uniqueDeclaredCtor {
                !it.isSynthetic && it.parameterCount in 3..12 && it.parameterTypes.take(3) == listOf(core, context, owner)
            }
            val container = loader.cls(CONTAINER_CLASS)
            val containerCore = loader.iface(CONTAINER_INTERFACE)?.takeIf { container != null && it.isAssignableFrom(container) }
                ?.inheritedMethod("getPlayerCoreService", core)
            val containerCtor = containerScopeName?.let { loader.cls(it) }?.uniqueDeclaredCtor {
                !it.isSynthetic && it.parameterCount in 3..16 &&
                    it.parameterTypes.count { t -> t == context } == 1 && it.parameterTypes.count { t -> t == container } == 1
            }
            val containerScope = if (containerCtor != null && containerCore != null) ContainerScope(
                containerCtor, containerCtor.parameterTypes.indexOf(context), containerCtor.parameterTypes.indexOf(container), containerCore
            ) else null
            if (scope == null && containerScope == null) return null
            val business = Lookup.inheritedMethodOrNull(params, "getBizType")?.takeIf { !it.isStatic && it.returnType.isEnum } ?: return null
            val ugc = business.returnType.staticSingleton("UGC") ?: return null
            SponsorPlayerAccess(
                run, binding.constructor, binding.ownerIndex, binding.coreIndex, scope, containerScope, active,
                cont, contOwner, runLabel, parameters,
                params.inheritedMethod("getBvId", String::class.java) ?: return null,
                params.inheritedMethod("getCid", LONG) ?: return null,
                params.inheritedMethod("getAvid", LONG) ?: return null,
                business, ugc, coreBase
            )
        }.getOrNull()

        fun resolveWrapper(wrapper: Class<*>, core: Class<*>, owner: Class<*>): WrapperBinding? {
            if (core == owner || !core.isAssignableFrom(wrapper)) return null
            val ctor = wrapper.uniqueDeclaredCtor {
                val t = it.parameterTypes
                t.size == 3 && t.count { c -> c == core } == 1 && t.count { c -> c == owner } == 1 &&
                    t.count { c -> c.name == "kotlinx.coroutines.CoroutineScope" } == 1
            } ?: return null
            return WrapperBinding(ctor, ctor.parameterTypes.indexOf(owner), ctor.parameterTypes.indexOf(core))
        }
    }
}

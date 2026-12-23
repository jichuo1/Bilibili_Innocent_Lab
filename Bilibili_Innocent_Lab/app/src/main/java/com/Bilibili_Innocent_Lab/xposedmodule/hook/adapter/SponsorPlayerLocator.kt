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
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.MemberReflectSupport.INT
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.MemberReflectSupport.cls
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.MemberReflectSupport.isInstanceMethod
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.MemberReflectSupport.namedField
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.dex.DexAssistQuery
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.dex.DexAssistResult
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.dex.DexAssistSession
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.ref.isStatic
import org.json.JSONObject

/** 仅保存成员所属类名；缓存重新使用时必须在当前宿主 ClassLoader 完整验真。 */
data class SponsorPlayerClasses(val continuation: String, val wrapper: String, val containerScope: String?, val seek: String) {
    fun toJson() = JSONObject().put("continuation", continuation).put("wrapper", wrapper)
        .put("container", containerScope ?: JSONObject.NULL).put("seek", seek)

    companion object {
        private fun isAllowedClassName(name: String): Boolean = name.length in 1..512 && (
            ((name.startsWith("com.bilibili.ship.theseus.") || name.startsWith("com.bilibili.ship.theseus2.")) &&
                name.all { c -> c.isLetterOrDigit() || c in "._$" }) || PlayerSpeedMenuAdapter.flattenedOwner(name)
        )

        fun fromJson(value: JSONObject): SponsorPlayerClasses? {
            fun name(k: String) = value.optString(k).takeIf(::isAllowedClassName)
            val container = if (value.isNull("container")) null else name("container") ?: return null
            return SponsorPlayerClasses(name("continuation") ?: return null, name("wrapper") ?: return null, container, name("seek") ?: return null)
        }
    }
}

internal object SponsorPlayerLocator {
    const val DIAGNOSTIC = "dex.assist.sponsor_player"
    const val FAMILY = "com.bilibili.ship.theseus.keel.player"
    const val FAMILY_V2 = "com.bilibili.ship.theseus2.keel.player"
    const val CONTAINER_PACKAGE = "com.bilibili.ship.theseus.united.player.oldway.playercontainer"
    const val COROUTINE_ERROR = "call to 'resume' before 'invoke' with coroutine"
    val queries = setOf(DexAssistQuery.SPONSOR_RUN_PLAYABLE, DexAssistQuery.SPONSOR_PLAYER_WRAPPER, DexAssistQuery.SPONSOR_CONTAINER_SCOPE)

    data class Resolved(val player: SponsorPlayerAccess, val seek: SponsorSeekAccess, val classes: SponsorPlayerClasses)

    fun direct(loader: ClassLoader): Resolved? = resolve(
        loader, SponsorPlayerClasses(SponsorPlayerAccess.RUN_CLASS, SponsorPlayerAccess.WRAPPER_CLASS, SponsorPlayerAccess.CONTAINER_SCOPE_CLASS, SponsorSeekAccess.CLASS)
    )

    fun resolve(loader: ClassLoader, classes: SponsorPlayerClasses): Resolved? {
        val player = SponsorPlayerAccess.resolve(loader, classes.continuation, classes.wrapper, classes.containerScope) ?: return null
        val seek = SponsorSeekAccess.resolve(loader, player, classes.seek) ?: return null
        return Resolved(player, seek, classes.copy(containerScope = player.containerScope?.constructor?.declaringClass?.name))
    }

    fun applicable(loader: ClassLoader): Boolean = hasAllClasses(loader, SponsorPlayerAccess.CORE_CLASS, SponsorPlayerAccess.PARAMS_CLASS)
    fun needsQuery(enabled: Boolean, applicable: Boolean, directFound: Boolean) = enabled && applicable && !directFound
    fun refreshCache(enabled: Boolean, applicable: Boolean, directFound: Boolean, cachedFound: Boolean, attempted: Boolean) =
        needsQuery(enabled, applicable, directFound) && !cachedFound && !attempted

    fun assisted(loader: ClassLoader, session: DexAssistSession?): Resolved? {
        val run = session?.result(DexAssistQuery.SPONSOR_RUN_PLAYABLE) as? DexAssistResult.Candidates ?: return null
        val wrappers = session.result(DexAssistQuery.SPONSOR_PLAYER_WRAPPER) as? DexAssistResult.Candidates ?: return null
        val scopes = session.result(DexAssistQuery.SPONSOR_CONTAINER_SCOPE) as? DexAssistResult.Candidates ?: DexAssistResult.Candidates(emptyList())
        return select(loader, run, wrappers, scopes)
    }

    fun select(loader: ClassLoader, run: DexAssistResult.Candidates, wrappers: DexAssistResult.Candidates, scopes: DexAssistResult.Candidates): Resolved? {
        if (run.methods.size > MAX_CANDIDATES || wrappers.methods.size > MAX_CANDIDATES || scopes.classes.size > MAX_CANDIDATES) return null
        val params = loader.cls(SponsorPlayerAccess.PARAMS_CLASS) ?: return null
        val core = loader.cls(SponsorPlayerAccess.CORE_CLASS) ?: return null
        val (runMethod, cont) = run.methods.flatMap { m ->
            if (!m.isInstanceMethod() || m.returnType != Any::class.java || m.parameterCount != 2 ||
                !SponsorPlayerAccess.isPlayableInterface(m.parameterTypes[0], params) ||
                m.parameterTypes[1].name !in setOf("kotlin.coroutines.Continuation", "kotlin.coroutines.jvm.internal.ContinuationImpl")) return@flatMap emptyList()
            run.relatedClasses[m].orEmpty().takeIf { it.size <= MAX_CANDIDATES }.orEmpty().filter { c ->
                c.superclass?.name == "kotlin.coroutines.jvm.internal.ContinuationImpl" &&
                    c.namedField("label", INT) != null && SponsorPlayerAccess.resolveContinuationOwnerField(c, params)?.type == m.declaringClass
            }.map { m to it }
        }.distinct().singleOrNull() ?: return null
        val wrapperSeek = wrappers.methods.filter { m ->
            m.name == "seekTo" && m.returnType == Void.TYPE && !m.isStatic &&
                m.parameterTypes.contentEquals(arrayOf(INT, BOOL)) &&
                SponsorPlayerAccess.resolveWrapper(m.declaringClass, core, runMethod.declaringClass) != null
        }.distinct().singleOrNull() ?: return null
        val seekClasses = wrappers.relatedClasses[wrapperSeek].orEmpty().takeIf { it.size <= MAX_CANDIDATES } ?: return null
        val containers = (listOf(SponsorPlayerAccess.CONTAINER_SCOPE_CLASS) + scopes.classes.map(Class<*>::getName)).distinct()
        val verified = containers.flatMap { c ->
            seekClasses.mapNotNull { seek ->
                resolve(loader, SponsorPlayerClasses(cont.name, wrapperSeek.declaringClass.name, c, seek.name))?.takeIf {
                    it.player.run == runMethod && it.player.wrapper.declaringClass == wrapperSeek.declaringClass && it.seek.constructor.declaringClass == seek
                }
            }
        }.distinctBy { it.classes }
        val canonical = verified.filter { it.classes.containerScope == SponsorPlayerAccess.CONTAINER_SCOPE_CLASS }
        return canonical.singleOrNull() ?: if (canonical.isNotEmpty()) null else verified.singleOrNull()
    }
}

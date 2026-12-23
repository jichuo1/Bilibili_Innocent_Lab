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
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.MemberReflectSupport.cls
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.MemberReflectSupport.enumConstant
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.MemberReflectSupport.exactMethod
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.MemberReflectSupport.namedField
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.MemberReflectSupport.staticFinalInt
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.KavaMemberLookup as Lookup
import java.lang.ref.WeakReference
import java.lang.reflect.Field
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import java.util.concurrent.atomic.AtomicBoolean

/** 仅用于已确认属于本代私有 resolve 的资源；安装期解析成员，提案与写入由会话 lease 分开保护。 */
internal class StoryQualityResourceAccess private constructor(
    private val resourceClass: Class<*>, private val indexClass: Class<*>,
    private val source: Method, private val flashSource: Int, private val normalSource: Int,
    private val getIndex: Method, private val getResolved: Method, private val setResolved: Method,
    private val findAvailable: Method, private val pairFirst: Method, private val pairSecond: Method,
    private val special: List<Method>, private val specialQns: Set<Int>,
    private val vod: Field, private val list: Field, private val quality: Field,
    private val needLogin: Field, private val needVip: Field, private val drm: Field, private val noDrm: Any,
    private val playError: Field?, private val invalid: Field?,
    private val canWatch: Field?, private val defaultCanWatch: Any?,
    private val limitWatch: Field?, private val defaultLimitWatch: Any?
) {
    class Candidate internal constructor(
        val index: Int, val qn: Int, internal val oldIndex: Int, internal val target: Int,
        internal val login: Boolean, internal val vip: Boolean,
        internal val access: Any, internal val resource: WeakReference<Any>,
        internal val vod: WeakReference<Any>, internal val list: WeakReference<Any>,
        internal val selected: WeakReference<Any>, internal val original: WeakReference<Any>,
        internal val consumed: AtomicBoolean = AtomicBoolean(false)
    )

    private val identity = Any()
    private data class View(val vod: Any, val values: List<*>, val size: Int, val oldIndex: Int, val original: Any)

    fun isPreloaded(resource: Any): Boolean = runCatching { resourceClass.isInstance(resource) && source.invoke(resource) == flashSource }.getOrDefault(false)
    fun currentQuality(resource: Any): Int? = runCatching {
        if (!resourceClass.isInstance(resource)) return null
        val cur = getIndex.invoke(resource)?.takeIf(indexClass::isInstance) ?: return null
        quality.getInt(cur).takeIf { it > 0 }
    }.getOrNull()
    fun isSpecial(resource: Any): Boolean? = runCatching { if (resourceClass.isInstance(resource)) special.any { it.invoke(resource) as Boolean } else null }.getOrNull()
    fun currentEligible(resource: Any, login: Boolean, vip: Boolean): Boolean = runCatching { view(resource)?.let { eligible(it.original, login, vip) } == true }.getOrDefault(false)
    fun accepted(resource: Any, target: Int, login: Boolean, vip: Boolean): Boolean = proposal(resource, target, login, vip, allowSame = true)?.let { it.index == it.oldIndex } == true
    fun selection(resource: Any, target: Int, login: Boolean, vip: Boolean, ownVideo: Boolean = false): Candidate? = if (ownVideo) null else proposal(resource, target, login, vip, allowSame = false)

    private fun proposal(resource: Any, target: Int, login: Boolean, vip: Boolean, allowSame: Boolean): Candidate? = runCatching {
        if (target <= 0) return null
        val (vodValue, values, size, oldIndex, original) = view(resource) ?: return null
        if (!eligible(original, login, vip)) return null
        var ceiling = 0
        for (i in 0 until size) {
            val entry = values[i]?.takeIf(indexClass::isInstance) ?: return null
            val qn = quality.getInt(entry)
            if (qn in 1..target && eligible(entry, login, vip) && qn > ceiling) ceiling = qn
        }
        if (ceiling == 0) return null
        val pair = findAvailable.invoke(resource, ceiling) ?: return null
        val selIdx = pairFirst.invoke(pair) as? Int ?: return null
        val selQn = pairSecond.invoke(pair) as? Int ?: return null
        if (values.size != size || selIdx !in 0 until size || (!allowSame && selIdx == oldIndex) || selQn !in 1..ceiling) return null
        val selected = values[selIdx] ?: return null
        if (quality.getInt(selected) != selQn || !eligible(selected, login, vip) ||
            getResolved.invoke(resource) != oldIndex || getIndex.invoke(resource) !== original) return null
        Candidate(selIdx, selQn, oldIndex, target, login, vip, identity, WeakReference(resource),
            WeakReference(vodValue), WeakReference(values), WeakReference(selected), WeakReference(original))
    }.getOrNull()

    private fun view(resource: Any): View? {
        if (!resourceClass.isInstance(resource) || isSpecial(resource) != false) return null
        val from = source.invoke(resource) as Int
        if (from != flashSource && from != normalSource) return null
        val vodValue = vod.get(resource) ?: return null
        val values = list.get(vodValue) as? List<*> ?: return null
        val size = values.size.takeIf { it in 1..MAX_ITEMS } ?: return null
        val oldIndex = (getResolved.invoke(resource) as Int).takeIf { it in 0 until size } ?: return null
        val original = getIndex.invoke(resource)?.takeIf { indexClass.isInstance(it) && values[oldIndex] === it } ?: return null
        return View(vodValue, values, size, oldIndex, original)
    }

    fun apply(resource: Any, candidate: Candidate): Boolean {
        if (candidate.access !== identity || candidate.resource.get() !== resource || !candidate.consumed.compareAndSet(false, true)) return false
        val fresh = selection(resource, candidate.target, candidate.login, candidate.vip) ?: return false
        if (fresh.index != candidate.index || fresh.qn != candidate.qn || fresh.oldIndex != candidate.oldIndex ||
            fresh.vod.get() !== candidate.vod.get() || fresh.list.get() !== candidate.list.get() ||
            fresh.selected.get() !== candidate.selected.get() || fresh.original.get() !== candidate.original.get()) return false
        return runCatching {
            setResolved.invoke(resource, candidate.index)
            check(getResolved.invoke(resource) == candidate.index && getIndex.invoke(resource) === candidate.selected.get())
            true
        }.getOrElse {
            runCatching { setResolved.invoke(resource, candidate.oldIndex) }
            false
        }
    }

    private fun eligible(entry: Any, login: Boolean, vip: Boolean): Boolean {
        val qn = quality.getInt(entry)
        if (!indexClass.isInstance(entry) || drm.get(entry) !== noDrm || qn <= 0 || qn in specialQns ||
            (needLogin.getBoolean(entry) && !login) || (needVip.getBoolean(entry) && !vip)) return false
        if (playError?.get(entry) != null || invalid?.getBoolean(entry) == true) return false
        val can = canWatch?.get(entry)
        if (can != null && can !== defaultCanWatch) return false
        val limit = limitWatch?.get(entry)
        return limit == null || limit === defaultLimitWatch
    }

    companion object {
        private const val PREFIX = "com.bilibili.lib.media.resource."
        private const val MAX_ITEMS = 128

        fun resolve(loader: ClassLoader): StoryQualityResourceAccess? =
            resolve(loader.cls(PREFIX + "MediaResource") ?: return null, loader.cls(PREFIX + "VodIndex") ?: return null, loader.cls(PREFIX + "PlayIndex") ?: return null)

        internal fun resolve(resource: Class<*>, vodIndex: Class<*>, playIndex: Class<*>): StoryQualityResourceAccess? = runCatching {
            val flash = resource.staticFinalInt("SOURCE_FROM_FLASH") ?: return null
            val normal = resource.staticFinalInt("SOURCE_FROM_NORMAL") ?: return null
            if (flash == normal) return null
            val getIndex = resource.exactMethod("getPlayIndex", playIndex) ?: return null
            val find = Lookup.methodOrNull(resource, "findMaxAvailableQuality", INT)?.takeIf {
                !Modifier.isStatic(it.modifiers) && it.returnType.name == "kotlin.Pair"
            } ?: return null
            val vod = resource.namedField("mVodIndex", vodIndex) ?: return null
            val list = vodIndex.namedField("mVodList")?.takeIf { List::class.java.isAssignableFrom(it.type) } ?: return null
            val drm = playIndex.namedField("mDrmType") ?: return null
            val noDrm = drm.type.enumConstant("No") ?: return null
            val oldError = playIndex.namedField("mPlayError")?.takeIf { !it.type.isPrimitive }
            val invalid = playIndex.namedField("qualityInvalid", BOOL)
            val can = playIndex.namedField("canWatchReason")
            val limit = playIndex.namedField("limitWatchReason")
            val hasNew = invalid != null || can != null || limit != null
            if ((oldError == null && !hasNew) || (hasNew && (invalid == null || can == null || limit == null))) return null
            val defaultCan = can?.let { it.type.enumConstant("CAN_WATCH_QN_REASON_DEFAULT") ?: return null }
            val defaultLimit = limit?.let { it.type.enumConstant("LIMIT_WATCH_QN_REASON_DEFAULT") ?: return null }
            val specials = listOf("isHdr", "isDolbyVision", "isDrm").map { resource.exactMethod(it, BOOL) ?: return null }.toMutableList()
            val vividQn = resource.staticFinalInt("QUALITY_HDRVivid")
            val vivid = resource.exactMethod("isHdrVivid", BOOL)
            if (vivid != null) specials += vivid else if (vividQn != null) return null
            val specialQns = listOfNotNull(resource.staticFinalInt("QUALITY_HDR"), resource.staticFinalInt("QUALITY_DOLBY"), vividQn).toSet()
            if (specialQns.size < 2 || specialQns.any { it <= 0 }) return null
            StoryQualityResourceAccess(
                resource, playIndex, resource.exactMethod("sourceFrom", INT) ?: return null, flash, normal, getIndex,
                resource.exactMethod("getResolvedIndex", INT) ?: return null,
                resource.exactMethod("setResolvedIndex", Void.TYPE, INT) ?: return null,
                find, find.returnType.exactMethod("getFirst", Any::class.java) ?: return null,
                find.returnType.exactMethod("getSecond", Any::class.java) ?: return null,
                specials, specialQns, vod, list,
                playIndex.namedField("mQuality", INT) ?: return null,
                playIndex.namedField("mNeedLogin", BOOL) ?: return null,
                playIndex.namedField("mNeedVip", BOOL) ?: return null,
                drm, noDrm, oldError, invalid, can, defaultCan, limit, defaultLimit
            )
        }.getOrNull()
    }
}

// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter

import com.Bilibili_Innocent_Lab.xposedmodule.hook.VersionAdapter.HookPoint
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.DexTargetSupport.resolveHookMethod
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.DexTargetSupport.toHookPoint
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.dex.DexAssistQuery
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.dex.DexAssistResult
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.dex.DexAssistSession
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.KavaMemberLookup as Lookup
import org.json.JSONArray
import org.json.JSONObject
import java.lang.reflect.Method
import java.lang.reflect.Modifier

/** 仅缓存方法描述；复用前用当前宿主 ClassLoader 验真，不保存实验值或宿主实例。 */
data class CommentClassicStylePoints(val nativeReaders: List<HookPoint>, val kotlinReaders: List<HookPoint>) {
    fun toJson() = JSONObject().put("native", JSONArray(nativeReaders.map { it.toJson() }))
        .put("kotlin", JSONArray(kotlinReaders.map { it.toJson() }))

    companion object {
        fun fromJson(value: JSONObject): CommentClassicStylePoints? = runCatching {
            fun read(key: String): List<HookPoint> {
                val arr = value.getJSONArray(key)
                require(arr.length() <= 16)
                return (0 until arr.length()).map { i ->
                    val item = arr.getJSONObject(i)
                    require(item.getJSONArray("params").length() in 2..8)
                    HookPoint.fromJson(item).also { p ->
                        require(p.viewField == null && p.className.length in 1..512 && p.methodName.length in 1..256 && p.paramClassNames!!.all { it.length in 1..512 })
                    }
                }.distinct()
            }
            CommentClassicStylePoints(read("native"), read("kotlin"))
        }.getOrNull()
    }
}

/** 安装期仅反射；语义 DEX 查询由 VersionAdapter 后台集中调度。 */
internal object CommentClassicStyleLocator {
    const val DIAGNOSTIC = "dex.assist.comment_classic"
    const val NATIVE_OWNER = "com.bilibili.lib.dd.DeviceDecision"
    const val NATIVE_ENTRY = "com.bilibili.app.comment3.CommentV3Fragment"
    const val KOTLIN_OWNER = "kntr.base.dd.IDeviceDecisionKt"
    const val COMPOSE_ENTRY = "kntr.common.comment.entry.CommentSectionComposeFragment"
    const val NATIVE_ANCHOR = "comment.next_appearance"
    const val KOTLIN_ANCHOR = "comment.kntr.enabled"
    private val CONTAINER_KEYS = setOf(KOTLIN_ANCHOR, "comment.kntr.route.enabled", "comment.kntr.landscape.enabled", "comment.kntr.story.enabled")

    enum class Family(val keyIndex: Int, val query: DexAssistQuery) {
        NATIVE(0, DexAssistQuery.COMMENT_CLASSIC_NATIVE),
        KOTLIN(1, DexAssistQuery.COMMENT_CLASSIC_KOTLIN)
    }

    fun matchesKey(key: Any?): Boolean = key == NATIVE_ANCHOR || key == "comment.next_appearance_experiment_3" || key in CONTAINER_KEYS
    fun isContainerKey(key: Any?): Boolean = key in CONTAINER_KEYS
    fun kotlinApplicable(loader: ClassLoader) = DexTargetSupport.hasAnyClass(loader, COMPOSE_ENTRY, "kntr.common.comment.card.model.comment.CommentModel")

    fun verified(method: Method, family: Family): Boolean {
        if (method.returnType != Boolean::class.javaPrimitiveType || Modifier.isAbstract(method.modifiers) || method.isBridge) return false
        val p = method.parameterTypes
        return when (family) {
            Family.NATIVE -> !Modifier.isStatic(method.modifiers) && p.size in 2..8 && p[0] == String::class.java && p[1] == Boolean::class.javaPrimitiveType
            Family.KOTLIN -> Modifier.isStatic(method.modifiers) && (p.size == 4 || p.size == 6) && p[0].isInterface &&
                p[1] == String::class.java && p[2] == Boolean::class.javaPrimitiveType && !p[3].isPrimitive &&
                (p.size == 4 || (p[4] == Int::class.javaPrimitiveType && p[5] == Any::class.java))
        }
    }

    fun direct(loader: ClassLoader, family: Family): List<Method> {
        val owner = Lookup.classOrNull(loader, if (family == Family.NATIVE) NATIVE_OWNER else KOTLIN_OWNER) ?: return emptyList()
        return select(Lookup.declaredMethods(owner, true) {
            (if (family == Family.NATIVE) it.name == "getBoolean" else it.name == "getBool" || it.name == "getBool\$default") && verified(it, family)
        }, family)
    }

    fun isDefaultDelegate(wrapper: Method, reader: Method): Boolean = verified(wrapper, Family.KOTLIN) && wrapper.parameterCount == 6 &&
        verified(reader, Family.KOTLIN) && reader.parameterCount == 4 && reader.declaringClass == wrapper.declaringClass &&
        reader.parameterTypes.toList() == wrapper.parameterTypes.take(4)

    fun resolve(loader: ClassLoader, points: List<HookPoint>, family: Family): List<Method> {
        if (points.size > 16) return emptyList()
        val methods = points.map { p -> resolveHookMethod(loader, p) { verified(it, family) } ?: return emptyList() }
        return select(methods, family)
    }

    fun select(methods: Collection<Method>, family: Family): List<Method> {
        if (methods.size > DexTargetSupport.MAX_CANDIDATES) return emptyList()
        val groups = methods.filter { verified(it, family) }.distinctBy(Method::toGenericString).groupBy { it.declaringClass }
        return groups.values.singleOrNull()?.takeIf { it.size <= 16 }?.sortedBy(Method::toGenericString).orEmpty()
    }

    fun readers(loader: ClassLoader, cached: CommentClassicStylePoints?, family: Family): List<Method> =
        direct(loader, family).ifEmpty { resolve(loader, if (family == Family.NATIVE) cached?.nativeReaders.orEmpty() else cached?.kotlinReaders.orEmpty(), family) }

    fun missing(loader: ClassLoader, cached: CommentClassicStylePoints? = null): Set<Family> = buildSet {
        if (readers(loader, cached, Family.NATIVE).isEmpty()) add(Family.NATIVE)
        if (kotlinApplicable(loader) && readers(loader, cached, Family.KOTLIN).isEmpty()) add(Family.KOTLIN)
    }

    fun locate(
        loader: ClassLoader, session: DexAssistSession?, enabled: Boolean,
        previous: CommentClassicStylePoints? = null, planned: Set<Family> = if (enabled) Family.entries.toSet() else emptySet()
    ): CommentClassicStylePoints {
        fun family(f: Family): List<HookPoint> {
            if (f == Family.KOTLIN && !kotlinApplicable(loader)) return emptyList()
            val prior = if (f == Family.NATIVE) previous?.nativeReaders.orEmpty() else previous?.kotlinReaders.orEmpty()
            val methods = direct(loader, f).ifEmpty { if (prior.isEmpty()) emptyList() else resolve(loader, prior, f) }.ifEmpty {
                if (!enabled || f !in planned) emptyList()
                else select((session?.result(f.query) as? DexAssistResult.Candidates)?.methods.orEmpty(), f)
            }
            return methods.map { it.toHookPoint() }
        }
        return CommentClassicStylePoints(family(Family.NATIVE), family(Family.KOTLIN))
    }

    fun merge(live: CommentClassicStylePoints?, cached: CommentClassicStylePoints?): CommentClassicStylePoints? =
        if (live == null) cached else CommentClassicStylePoints(
            live.nativeReaders.ifEmpty { cached?.nativeReaders.orEmpty() },
            live.kotlinReaders.ifEmpty { cached?.kotlinReaders.orEmpty() }
        )
}

// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter

import com.Bilibili_Innocent_Lab.xposedmodule.hook.VersionAdapter
import com.Bilibili_Innocent_Lab.xposedmodule.hook.VersionAdapter.HookPoint
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.DexTargetSupport.hasAnyClass
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.DexTargetSupport.isConcreteMethod
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.DexTargetSupport.resolveHookMethod
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.DexTargetSupport.toHookPoint
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.dex.DexAssistQuery
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.dex.DexAssistResult
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.dex.DexAssistSession
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.KavaMemberLookup as Lookup
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.ref.isPublic
import java.lang.reflect.Method

/** Resolves the host's KMP gRPC engine entrypoints (`GrpcEngine.a(...)`) independently of `MossInterceptor`. */
internal object KmpGrpcWireAdapter {
    const val ENGINE = "kntr.base.moss.ignet.impl.grpc.GrpcEngine"
    const val INTERCEPTOR = "kntr.base.moss.MossInterceptor"
    const val REPLY_MOSS = "com.bapis.bilibili.main.community.reply.v1.KReplyMoss"
    const val DIAGNOSTIC = "dex.assist.kmp_grpc_wire_engine"
    const val SERIALIZATION_STRATEGY = "kotlinx.serialization.SerializationStrategy"
    const val DESERIALIZATION_STRATEGY = "kotlinx.serialization.DeserializationStrategy"
    const val KCLASS = "kotlin.reflect.KClass"
    val ENTRY_MARKS = listOf("GrpcEngine", "Building IgnetChain with ", "Handler is null for ")
    val query = DexAssistQuery.KMP_GRPC_WIRE_ENGINE

    data class WireSurface(val engine: Class<*>, val engineEntry: Method, val descriptorIndex: Int, val requestBytesIndex: Int, val handlerIndex: Int)

    fun applicable(loader: ClassLoader): Boolean = hasAnyClass(loader, ENGINE, INTERCEPTOR, REPLY_MOSS, "kntr.base.config.KConfig")

    fun inspectEntry(method: Method): WireSurface? {
        if (!method.isPublic || !method.isConcreteMethod(static = false) || method.returnType != Void.TYPE) return null
        val params = method.parameterTypes
        if (params.size !in 4..6) return null
        val bytesIdx = params.indices.filter { params[it] == ByteArray::class.java }.singleOrNull() ?: return null
        val descIdx = params.indices.filter { it != bytesIdx && looksLikeDescriptor(params[it]) }.singleOrNull() ?: return null
        val handlerIdx = params.indices.filter { i ->
            i != bytesIdx && i != descIdx && params[i].isInterface && Lookup.declaredMethods(params[i]).any {
                it.name == "onNext" && it.parameterTypes.contentEquals(arrayOf(ByteArray::class.java))
            }
        }.singleOrNull() ?: return null
        return WireSurface(method.declaringClass, method, descIdx, bytesIdx, handlerIdx)
    }

    fun direct(loader: ClassLoader): WireSurface? = Lookup.classOrNull(loader, ENGINE)?.let { engine ->
        Lookup.declaredMethods(engine, makeAccessible = true) { true }.mapNotNull(::inspectEntry)
            .distinctBy { it.engineEntry.toGenericString() }.singleOrNull()
    }

    fun resolve(loader: ClassLoader, cached: HookPoint?): WireSurface? {
        direct(loader)?.let { return it }
        if (cached?.paramClassNames?.size !in 4..6) return null
        return resolveHookMethod(loader, cached)?.let(::inspectEntry)
    }

    fun needsQuery(loader: ClassLoader, cached: HookPoint?, enabled: Boolean, attempted: Boolean): Boolean =
        enabled && !attempted && applicable(loader) && resolve(loader, cached) == null

    fun locate(loader: ClassLoader, session: DexAssistSession?, enabled: Boolean, cached: HookPoint?, planned: Boolean): HookPoint? {
        if (!enabled) return cached
        resolve(loader, cached)?.let { return point(it.engineEntry) }
        if (!planned) return cached
        val candidates = (session?.result(query) as? DexAssistResult.Candidates)?.methods.orEmpty()
        return candidates.mapNotNull(::inspectEntry).distinctBy { it.engineEntry.toGenericString() }.singleOrNull()?.let { point(it.engineEntry) }
    }

    fun point(method: Method): VersionAdapter.HookPoint = method.toHookPoint()

    private fun looksLikeDescriptor(type: Class<*>): Boolean {
        if (type.isPrimitive || type.isArray || type.name.startsWith("java.") || type.name.startsWith("kotlin.")) return false
        val fieldTypes = Lookup.fields(type, includeSuperclasses = true).map { it.type.name }
        return KCLASS in fieldTypes && (SERIALIZATION_STRATEGY in fieldTypes || DESERIALIZATION_STRATEGY in fieldTypes)
    }
}

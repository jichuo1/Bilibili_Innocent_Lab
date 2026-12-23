// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter

import com.Bilibili_Innocent_Lab.xposedmodule.hook.VersionAdapter.HookPoint
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.DexTargetSupport.allowedOwner
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.DexTargetSupport.boundedMethodOwners
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.DexTargetSupport.hasAnyClass
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.DexTargetSupport.isConcreteClass
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.DexTargetSupport.toHookPoint
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.dex.DexAssistQuery
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.dex.DexAssistSession
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.privacy.IncognitoTelemetryHooks
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.KavaMemberLookup as Lookup
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.ref.classOf
import java.lang.reflect.Field
import java.lang.reflect.Method
import java.lang.reflect.Modifier

/** Discovers and structurally verifies critical incognito privacy boundaries (`IgHttpRequest` and `KNeuron`). */
internal object PrivacyChannelAdapter {
    const val IGNET_REQUEST = "com.bilibili.lib.ighttp.IgHttpRequest"
    const val IGNET_RESPONSE = "com.bilibili.lib.ighttp.IgHttpResponse"
    const val IGNET_STREAM_PROVIDER = "com.bilibili.lib.ighttp.IgHttpStreamDataProvider"
    const val IGNET_ENGINE = "kntr.base.ktor.ignet.IgnetHttpEngine"
    const val KNEURON = "kntr.base.neuron.KNeuron"
    const val DIAGNOSTIC_IGNET = "dex.assist.privacy_ignet_http"
    const val DIAGNOSTIC_KNEURON = "dex.assist.privacy_kneuron"
    val queryIgnet = DexAssistQuery.PRIVACY_IGNET_HTTP
    val queryKNeuron = DexAssistQuery.PRIVACY_KNEURON
    private const val IGNET_PACKAGE = "com.bilibili.lib.ighttp."
    private const val KNTR_NEURON_PACKAGE = "kntr.base.neuron."
    private const val NEURONS_JAVA = "com.bilibili.lib.neuron.api.Neurons"

    data class IgHttpMembers(
        val request: Class<*>, val builder: Class<*>, val build: Method, val setUrl: Method,
        val urlField: Field, val headersField: Field, val bodyField: Field, val streamField: Field?,
        val produce: Method?, val execute: Method, val getUrl: Method, val getMethod: Method, val close: Method
    ) {
        fun executePoint(): HookPoint = execute.toHookPoint()
    }

    fun applicableIgnet(loader: ClassLoader): Boolean = hasAnyClass(loader, IGNET_REQUEST, IGNET_RESPONSE, IGNET_ENGINE)
    fun applicableKNeuron(loader: ClassLoader): Boolean = hasAnyClass(loader, KNEURON, "kntr.base.config.KConfig", "kntr.base.moss.MossInterceptor", IGNET_ENGINE)
    fun allowedIgnetOwnerName(name: String): Boolean = allowedOwner(name, IGNET_PACKAGE)
    fun allowedKNeuronOwnerName(name: String): Boolean = name != NEURONS_JAVA && allowedOwner(name, KNTR_NEURON_PACKAGE)

    fun inspectIgHttpRequest(loader: ClassLoader, request: Class<*>): IgHttpMembers? = runCatching {
        if (!allowedIgnetOwnerName(request.name) || !request.isConcreteClass()) return null
        fun instMethod(owner: Class<*>, name: String, ret: Class<*>? = null, vararg args: Class<*>): Method? =
            Lookup.methodOrNull(owner, name, *args)?.takeIf { !Modifier.isStatic(it.modifiers) && (ret == null || it.returnType == ret) }
        fun instField(owner: Class<*>, name: String, pred: (Class<*>) -> Boolean = { true }): Field? =
            Lookup.fieldOrNull(owner, name)?.takeIf { !Modifier.isStatic(it.modifiers) && pred(it.type) }

        val execute = instMethod(request, "execute")?.takeIf { !it.returnType.isPrimitive && it.returnType != Void.TYPE } ?: return null
        Lookup.classOrNull(loader, IGNET_RESPONSE)?.let { if (execute.returnType != it) return null }
        val getUrl = instMethod(request, "url", String::class.java) ?: return null
        val getMethod = instMethod(request, "method", String::class.java) ?: return null
        val close = instMethod(request, "close", Void.TYPE) ?: return null

        val builder = Lookup.classOrNull(loader, "${request.name}\$Builder")
            ?: Lookup.declaredConstructors(request, makeAccessible = true) { it.parameterCount == 1 }.singleOrNull()?.parameterTypes?.singleOrNull()
            ?: return null
        val build = instMethod(builder, "build", request) ?: return null
        val setUrl = instMethod(builder, "url", null, classOf<String>()) ?: return null
        val urlField = instField(builder, "mUrl") { it == String::class.java } ?: return null
        val headersField = instField(builder, "mHeaders") { MutableMap::class.java.isAssignableFrom(it) } ?: return null
        val bodyField = instField(builder, "mBody") { it == ByteArray::class.java } ?: return null
        val streamProviderType = Lookup.classOrNull(loader, IGNET_STREAM_PROVIDER)
        val streamField = instField(builder, "mStreamDataProvider")
        val produce = streamField?.type?.let { instMethod(it, "onProduceData", ByteArray::class.java, Int::class.javaPrimitiveType!!) }
        val requiresStream = streamProviderType != null || declaresStreamProviderField(request, streamProviderType) || declaresStreamProviderField(builder, streamProviderType)
        if (requiresStream && (streamField == null || !streamField.type.isInterface || produce == null)) return null
        IgHttpMembers(request, builder, build, setUrl, urlField, headersField, bodyField, streamField, produce, execute, getUrl, getMethod, close)
    }.getOrNull()

    fun verifyKNeuron(owner: Class<*>): Boolean = runCatching {
        allowedKNeuronOwnerName(owner.name) && owner.isConcreteClass() && IncognitoTelemetryHooks.kmpProducers(owner) != null
    }.getOrDefault(false)

    fun directIgnet(loader: ClassLoader): IgHttpMembers? = Lookup.classOrNull(loader, IGNET_REQUEST)?.let { inspectIgHttpRequest(loader, it) }

    fun resolveIgHttpRequest(loader: ClassLoader, cached: HookPoint?): IgHttpMembers? {
        directIgnet(loader)?.let { return it }
        if (cached == null || cached.viewField != null || !cached.paramClassNames.isNullOrEmpty() || !allowedIgnetOwnerName(cached.className)) return null
        return Lookup.classOrNull(loader, cached.className)?.let { inspectIgHttpRequest(loader, it) }?.takeIf { it.execute.name == cached.methodName }
    }

    private fun declaresStreamProviderField(owner: Class<*>, streamProviderType: Class<*>?): Boolean =
        Lookup.fields(owner, includeSuperclasses = false).any { field ->
            if (Modifier.isStatic(field.modifiers)) return@any false
            val t = field.type
            if (field.name == "mStreamDataProvider" || (streamProviderType != null && streamProviderType.isAssignableFrom(t))) return@any true
            if (!t.isInterface || t.name.startsWith("java.") || t.name.startsWith("kotlin.") || MutableMap::class.java.isAssignableFrom(t)) return@any false
            t.simpleName.contains("StreamDataProvider") || Lookup.declaredMethods(t) { !Modifier.isStatic(it.modifiers) }.any { m ->
                m.name == "onProduceData" || (m.parameterCount == 1 && m.parameterTypes[0] == Int::class.javaPrimitiveType && m.returnType == ByteArray::class.java)
            }
        }

    fun directKNeuron(loader: ClassLoader): Class<*>? = Lookup.classOrNull(loader, KNEURON)?.takeIf(::verifyKNeuron)
    fun resolveKNeuron(loader: ClassLoader, cached: String?): Class<*>? =
        directKNeuron(loader) ?: cached?.takeIf(::allowedKNeuronOwnerName)?.let { Lookup.classOrNull(loader, it) }?.takeIf(::verifyKNeuron)
    fun needsIgnetQuery(loader: ClassLoader, cached: HookPoint?, enabled: Boolean, attempted: Boolean): Boolean =
        enabled && !attempted && applicableIgnet(loader) && resolveIgHttpRequest(loader, cached) == null
    fun needsKNeuronQuery(loader: ClassLoader, cached: String?, enabled: Boolean, attempted: Boolean): Boolean =
        enabled && !attempted && applicableKNeuron(loader) && resolveKNeuron(loader, cached) == null

    fun locateIgnet(loader: ClassLoader, session: DexAssistSession?, enabled: Boolean, cached: HookPoint?, planned: Boolean): HookPoint? {
        if (!enabled) return cached
        resolveIgHttpRequest(loader, cached)?.let { return it.executePoint() }
        if (!planned) return null
        return session.boundedMethodOwners(queryIgnet)?.mapNotNull { inspectIgHttpRequest(loader, it) }?.singleOrNull()?.executePoint()
    }

    fun locateKNeuron(loader: ClassLoader, session: DexAssistSession?, enabled: Boolean, cached: String?, planned: Boolean): String? {
        if (!enabled) return cached
        resolveKNeuron(loader, cached)?.let { return it.name }
        if (!planned) return null
        return session.boundedMethodOwners(queryKNeuron)?.filter(::verifyKNeuron)?.singleOrNull()?.name
    }
}

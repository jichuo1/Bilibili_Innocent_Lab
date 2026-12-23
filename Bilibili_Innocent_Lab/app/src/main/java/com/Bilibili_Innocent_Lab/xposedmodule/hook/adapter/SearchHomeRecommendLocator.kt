// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter

import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.MemberReflectSupport.LONG
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.MemberReflectSupport.cls
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.MemberReflectSupport.exactMethod
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.MemberReflectSupport.isConcrete
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.MemberReflectSupport.uniqueDeclaredCtor
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.MemberReflectSupport.uniqueDeclaredField
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.KavaMemberLookup as Lookup
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.ref.isAbstract
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.ref.isPublic
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.ref.isStatic
import java.lang.reflect.Constructor
import java.lang.reflect.Field
import java.lang.reflect.Method
import java.lang.reflect.ParameterizedType
import java.lang.reflect.Type
import java.lang.reflect.WildcardType

/** Resolve typed page-delivery boundaries, never global JSON/LiveData or numeric view types. */
internal object SearchHomeRecommendLocator {
    const val SQUARE = "com.bilibili.search2.api.SearchSquareType"
    const val GUESS = "com.bilibili.search2.api.SearchReferral\$Guess"
    const val DISCOVER = "com.bilibili.search2.discover."
    const val STATE = "com.bilibili.search2.main.data."
    private const val MAIN_VM = "com.bilibili.search2.main.MainSearchViewModel"

    fun acceptsDeliveryOwner(name: String): Boolean = name.startsWith(DISCOVER) || ('.' !in name && name.isNotEmpty())
    fun acceptsStateOwner(name: String): Boolean = name.startsWith(STATE) || ('.' !in name && name.isNotEmpty())

    private val ROOT_NAMES: List<String> = ('a'..'z').map { DISCOVER + it } + (DISCOVER + "SearchDiscoverViewModel")
    private val NESTED_SUFFIXES: List<String> = ('a'..'z').map(Char::toString) + ('0'..'9').map(Char::toString)

    data class Delivery(val method: Method, val refresh: Method?, val owner: Field, val sections: Field, val cache: DiscoveryCache?)
    data class DiscoveryCache(val field: Field, val read: Method, val write: Method, val values: Field, val feedback: Field, val constructor: Constructor<*>)
    data class StatePoint(val constructor: Constructor<*>, val sections: Field)
    data class Points(val square: Class<*>, val type: Method, val delivery: Delivery?, val state: StatePoint?, val stateExpected: Boolean, val deliveryCandidateCount: Int = 0)

    internal fun fastCachedDelivery(loader: ClassLoader, cached: PageBoundaryPoints?): Boolean {
        val name = cached?.searchDelivery?.takeIf(::acceptsDeliveryOwner) ?: return false
        return loader.cls(SQUARE) != null && loader.cls(name)?.takeIf { it.isConcrete() }?.let(::delivery) != null
    }

    internal fun fastCachedState(loader: ClassLoader, cached: PageBoundaryPoints?): Boolean {
        if (loader.cls(SQUARE) == null) return false
        if (loader.cls(MAIN_VM) == null) return true
        val name = cached?.searchState?.takeIf(::acceptsStateOwner) ?: return false
        return loader.cls(name)?.takeIf { it.isConcrete() }?.let(::state) != null
    }

    fun locate(loader: ClassLoader, cached: PageBoundaryPoints? = null): Points? = runCatching {
        val square = loader.cls(SQUARE) ?: return null
        val type = square.exactMethod("getType", String::class.java, allowAbstract = true) ?: return null
        val roots = ROOT_NAMES.mapNotNull { loader.cls(it) }
        val enumerated = roots.flatMap { r -> NESTED_SUFFIXES.mapNotNull { loader.cls(r.name + '$' + it) } }
        val declared = roots.flatMap { r -> runCatching { r.declaredClasses.toList() }.getOrDefault(emptyList()) }
        val cachedDelivery = cached?.searchDelivery?.takeIf(::acceptsDeliveryOwner)?.let { loader.cls(it) }
        val callbacks = (listOfNotNull(cachedDelivery) + roots + enumerated + declared).distinct().filter { it.isConcrete() }.mapNotNull(::delivery)
        val cachedState = cached?.searchState?.takeIf(::acceptsStateOwner)?.let { loader.cls(it) }
        val states = (listOfNotNull(cachedState) + ('a'..'z').mapNotNull { loader.cls(STATE + it) }).distinct().filter { it.isConcrete() }.mapNotNull(::state)
        Points(square, type, callbacks.singleOrNull(), states.singleOrNull(), loader.cls(MAIN_VM) != null, callbacks.size)
    }.getOrNull()

    internal fun delivery(owner: Class<*>): Delivery? = runCatching {
        owner.exactMethod("getHistoryList", List::class.java) ?: return null
        val members = Lookup.declaredMethods(owner, true) {
            !it.isStatic && !it.isAbstract && it.returnType == Void.TYPE && it.parameterCount == 1 && it.parameterTypes[0] == List::class.java
        }
        val receive = members.filter { typedList(it.genericParameterTypes[0], SQUARE) }.singleOrNull() ?: return null
        val refresh = members.filter { typedList(it.genericParameterTypes[0], GUESS) }.singleOrNull()
        val carrier = Lookup.declaredFields(owner, true) { !it.isStatic && !it.type.isPrimitive && acceptsDeliveryOwner(it.type.name) }
            .mapNotNull { f -> squareField(f.type)?.let { f to it } }.singleOrNull() ?: return null
        Delivery(receive, refresh, carrier.first, carrier.second, discoveryCache(carrier.first.type))
    }.getOrNull()

    internal fun state(owner: Class<*>): StatePoint? = runCatching {
        val field = squareField(owner) ?: return null
        val ctor = owner.uniqueDeclaredCtor {
            it.parameterTypes.contentEquals(arrayOf(List::class.java)) && typedList(it.genericParameterTypes[0], SQUARE)
        } ?: return null
        StatePoint(ctor, field)
    }.getOrNull()

    private fun squareField(owner: Class<*>): Field? =
        owner.uniqueDeclaredField { !it.isStatic && it.type == List::class.java && typedList(it.genericType, SQUARE) }

    private fun discoveryCache(owner: Class<*>): DiscoveryCache? = Lookup.declaredFields(owner, true) { !it.isStatic }.mapNotNull { f ->
        runCatching {
            if (!writableObservable(f.type)) return@runCatching null
            val payload = (f.genericType as? ParameterizedType)?.actualTypeArguments?.singleOrNull() as? Class<*> ?: return@runCatching null
            if (!acceptsDeliveryOwner(payload.name)) return@runCatching null
            val values = payload.uniqueDeclaredField { !it.isStatic && typedList(it.genericType, GUESS) } ?: return@runCatching null
            val feedback = payload.uniqueDeclaredField { !it.isStatic && it.type.name == "com.bilibili.search2.api.NegativeFeedback" } ?: return@runCatching null
            val ctor = payload.uniqueDeclaredCtor {
                val t = it.parameterTypes
                t.size in setOf(3, 5) && t[0] == List::class.java && t[1] == String::class.java && t[2] == feedback.type && t.drop(3).all { d -> d == LONG }
            } ?: return@runCatching null
            val read = Lookup.inheritedMethodOrNull(f.type, "getValue")?.takeIf { !it.isStatic && it.isPublic } ?: return@runCatching null
            val write = Lookup.inheritedMethodOrNull(f.type, "setValue", Any::class.java)?.takeIf { !it.isStatic && it.isPublic && it.returnType == Void.TYPE } ?: return@runCatching null
            DiscoveryCache(f, read, write, values, feedback, ctor)
        }.getOrNull()
    }.singleOrNull()

    internal fun writableObservable(type: Class<*>): Boolean = type.name != "androidx.lifecycle.LiveData"

    internal fun typedList(type: Type, element: String): Boolean {
        val list = type as? ParameterizedType ?: return false
        if (list.rawType != List::class.java || list.actualTypeArguments.size != 1) return false
        return when (val arg = list.actualTypeArguments[0]) {
            is Class<*> -> arg.name == element
            is WildcardType -> arg.lowerBounds.isEmpty() && (arg.upperBounds.singleOrNull() as? Class<*>)?.name == element
            else -> false
        }
    }
}

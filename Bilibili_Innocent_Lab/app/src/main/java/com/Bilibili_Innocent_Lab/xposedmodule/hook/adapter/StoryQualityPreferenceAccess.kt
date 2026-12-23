// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter

import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.MemberReflectSupport.INT
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.MemberReflectSupport.cls
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.KavaMemberLookup as Lookup
import java.lang.reflect.Constructor
import java.lang.reflect.Field
import java.lang.reflect.Modifier

/** 安装期验证宿主 Auto/Fixed ABI；只保留成员和无状态单例，不持有播放器会话。 */
internal class StoryQualityPreferenceAccess private constructor(
    val auto: Any, private val fixedClass: Class<*>, private val fixedConstructor: Constructor<*>, private val quality: Field
) {
    fun isAuto(value: Any?): Boolean = value === auto
    fun qualityOf(value: Any?): Int? = if (value?.javaClass != fixedClass) null else runCatching { quality.getInt(value) }.getOrNull()
    fun fixed(qn: Int): Any? = if (qn < 0) null else runCatching { create(fixedConstructor, qn).takeIf { qualityOf(it) == qn } }.getOrNull()

    companion object {
        private const val MARKER = "kotlin.jvm.internal.DefaultConstructorMarker"
        private const val MAX_SUBTYPES = 8
        private const val MAX_MEMBERS = 16
        private val ROUND_TRIP_QNS = listOf(16, 80, 127)
        private data class FixedFactory(val owner: Class<*>, val constructor: Constructor<*>, val quality: Field)

        fun resolve(loader: ClassLoader, base: Class<*>): StoryQualityPreferenceAccess? = runCatching {
            if (!Modifier.isAbstract(base.modifiers) || base.isAnnotation || (base.isInterface && base.interfaces.isNotEmpty()) ||
                loader.cls(base.name) !== base || Lookup.declaredFields(base).any { !Modifier.isStatic(it.modifiers) }) return null
            val declared = base.declaredClasses.toList()
            if (declared.size > MAX_SUBTYPES) return null
            val named = listOf("a", "b").mapNotNull { suf -> (base.name + '$' + suf).let { n -> loader.cls(n)?.takeIf { it.name == n } } }
            val children = (declared + named).distinct().filter { it != base && base.isAssignableFrom(it) }
            fun directChild(c: Class<*>) = if (base.isInterface) c.superclass == Any::class.java && c.interfaces.contentEquals(arrayOf(base)) else c.superclass == base
            if (children.size != 2 || children.any { !directChild(it) || !Modifier.isFinal(it.modifiers) || loader.cls(it.name) !== it }) return null
            val marker = loader.cls(MARKER)
            val autos = mutableListOf<Any>()
            val fixed = mutableListOf<FixedFactory>()
            for (child in children) {
                val fields = Lookup.declaredFields(child)
                val ctors = Lookup.declaredConstructors(child)
                if (fields.size > MAX_MEMBERS || ctors.size > MAX_MEMBERS) return null
                val values = fields.filter { !Modifier.isStatic(it.modifiers) }
                if (values.isEmpty()) {
                    val s = fields.filter { Modifier.isStatic(it.modifiers) && Modifier.isFinal(it.modifiers) && it.type == child }.singleOrNull() ?: return null
                    autos += Lookup.fieldOrNull(child, s.name)?.get(null)?.takeIf { it.javaClass == child } ?: return null
                } else {
                    val v = values.singleOrNull()?.takeIf { it.type == INT && Modifier.isFinal(it.modifiers) } ?: return null
                    val q = Lookup.fieldOrNull(child, v.name) ?: return null
                    val factories = ctors.filter { c ->
                        c.parameterTypes.contentEquals(arrayOf(INT)) || (marker != null && c.parameterTypes.contentEquals(arrayOf(INT, marker)))
                    }
                    if (factories.isEmpty() || factories.size != ctors.size) return null
                    val accessible = factories.map { Lookup.constructorOrNull(child, *it.parameterTypes) ?: return null }
                    if (accessible.any { f -> ROUND_TRIP_QNS.any { qn -> create(f, qn).let { it.javaClass != child || q.getInt(it) != qn } } }) return null
                    fixed += FixedFactory(child, accessible.minBy { it.parameterCount }, q)
                }
            }
            val singleton = autos.singleOrNull() ?: return null
            val factory = fixed.singleOrNull() ?: return null
            StoryQualityPreferenceAccess(singleton, factory.owner, factory.constructor, factory.quality)
        }.getOrNull()

        private fun create(ctor: Constructor<*>, qn: Int): Any = if (ctor.parameterCount == 1) ctor.newInstance(qn) else ctor.newInstance(qn, null)
    }
}

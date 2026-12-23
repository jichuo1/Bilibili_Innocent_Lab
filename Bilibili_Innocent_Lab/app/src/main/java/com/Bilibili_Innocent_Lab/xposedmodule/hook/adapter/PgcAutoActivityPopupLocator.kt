// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter

import com.Bilibili_Innocent_Lab.xposedmodule.hook.VersionAdapter
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.DexTargetSupport.toHookPoint
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.MemberReflectSupport.BOOL
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.MemberReflectSupport.cls
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.MemberReflectSupport.typedField
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.MemberReflectSupport.uniqueDeclaredCtor
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.MemberReflectSupport.uniqueDeclaredField
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.MemberReflectSupport.uniqueDeclaredMethod
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.ref.isAbstract
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.ref.isStatic
import java.lang.reflect.Field
import java.lang.reflect.Method
import java.lang.reflect.ParameterizedType
import java.lang.reflect.Type

/** Theseus 活动模型的构造边界。快定位只读成员元数据，不初始化描述器或读取属性表。 */
internal object PgcAutoActivityPopupLocator {
    const val MODEL_CLASS = "com.bilibili.ship.theseus.ogv.activity.OgvActivityVo"
    private const val POPUP_CLASS = "com.bilibili.ship.theseus.ogv.activity.OgvActivityHalfScreenPopup"
    private const val DESCRIPTOR_CLASS = "${MODEL_CLASS}_JsonDescriptor"
    private const val PROPERTY_CLASS = "com.bilibili.bson.common.PojoPropertyDescriptor"
    private const val BASE_CLASS = "com.bilibili.bson.common.PojoClassDescriptor"
    private const val HALF_KEY = "play_half_container"

    internal data class Property(val name: String, val type: Type, val nonNull: Boolean)
    internal data class RuntimePoint(
        val construct: Method, val modelType: Class<*>, val popupType: Class<*>,
        val popupField: Field, val parameterCount: Int, val popupIndex: Int
    )
    private data class Metadata(
        val runtime: RuntimePoint, val constructorTypes: List<Class<*>>, val properties: Field,
        val propertyType: Class<*>, val keyGetter: Method, val typeGetter: Method, val nonNullGetter: Method
    ) {
        fun toPoints() = VersionAdapter.PgcAutoActivityPopupPoints(
            runtime.construct.toHookPoint(), constructorTypes.map(Class<*>::getName), runtime.popupIndex, properties.name
        )
    }

    fun locate(loader: ClassLoader): VersionAdapter.PgcAutoActivityPopupPoints? = runCatching { metadata(loader)?.toPoints() }.getOrNull()

    fun resolveRuntime(loader: ClassLoader, expected: VersionAdapter.PgcAutoActivityPopupPoints): RuntimePoint? = runCatching {
        val m = metadata(loader) ?: return null
        if (m.toPoints() != expected) return null
        val props = m.properties.get(null) as? Array<*> ?: return null
        if (props.size != m.constructorTypes.size) return null
        val descs = props.map { v ->
            if (!m.propertyType.isInstance(v)) return null
            Property(m.keyGetter.invoke(v) as? String ?: return null, m.typeGetter.invoke(v) as? Type ?: return null, m.nonNullGetter.invoke(v) as? Boolean ?: return null)
        }
        m.runtime.takeIf { matchesNullableHalf(m.constructorTypes, m.runtime.popupType, descs) }
    }.getOrNull()

    internal fun matchesNullableHalf(parameters: List<Class<*>>, popupType: Class<*>, properties: List<Property>): Boolean {
        if (parameters.size != properties.size) return false
        val index = uniquePopupIndex(parameters, popupType) ?: return false
        if (properties.count { it.name == HALF_KEY } != 1) return false
        val half = properties[index]
        if (half.name != HALF_KEY || half.type != popupType || half.nonNull) return false
        return properties.indices.all { i ->
            val t = properties[i].type
            (if (t is ParameterizedType) t.rawType else t) == parameters[i]
        }
    }

    internal fun uniquePopupIndex(parameters: List<Class<*>>, popupType: Class<*>): Int? =
        parameters.indices.filter { parameters[it] == popupType }.singleOrNull()

    private fun metadata(loader: ClassLoader): Metadata? {
        val model = loader.cls(MODEL_CLASS) ?: return null
        val popup = loader.cls(POPUP_CLASS) ?: return null
        val descriptor = loader.cls(DESCRIPTOR_CLASS) ?: return null
        val base = loader.cls(BASE_CLASS) ?: return null
        val property = loader.cls(PROPERTY_CLASS) ?: return null
        if (descriptor.superclass != base) return null
        val ctor = model.uniqueDeclaredCtor(false) { !it.isSynthetic && uniquePopupIndex(it.parameterTypes.toList(), popup) != null } ?: return null
        val params = ctor.parameterTypes.toList()
        val index = uniquePopupIndex(params, popup) ?: return null
        val construct = descriptor.uniqueDeclaredMethod {
            it.name == "constructWith" && !it.isStatic && !it.isAbstract && it.returnType == Any::class.java &&
                it.parameterTypes.contentEquals(arrayOf(Array<Any?>::class.java))
        } ?: return null
        val properties = descriptor.uniqueDeclaredField { it.isStatic && it.type.isArray && it.type.componentType == property } ?: return null
        val popupField = model.typedField(popup) ?: return null
        fun getter(name: String, res: Class<*>) = property.uniqueDeclaredMethod { it.name == name && !it.isStatic && it.parameterCount == 0 && it.returnType == res }
        return Metadata(
            RuntimePoint(construct, model, popup, popupField, params.size, index), params, properties, property,
            getter("getKeyName", String::class.java) ?: return null,
            getter("getType", Type::class.java) ?: return null,
            getter("getNonNull", BOOL) ?: return null
        )
    }
}

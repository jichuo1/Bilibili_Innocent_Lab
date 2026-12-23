// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.comment

import android.view.View
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.KavaMemberLookup
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.ref.isStatic
import java.lang.reflect.Field
import java.lang.reflect.Method
import java.util.concurrent.ConcurrentHashMap

/** 评论复制和回复脉络共用同一个绑定根；只缓存成员，不缓存 View 或宿主实例。 */
internal object CommentBindingViews {
    private class Access(val getter: Method?, val fields: List<Field>)
    private val byType = ConcurrentHashMap<Class<*>, Access>()

    private fun access(type: Class<*>): Access = byType.computeIfAbsent(type) {
        val getter = KavaMemberLookup.inheritedMethodOrNull(type, "getRoot")?.takeIf {
            !it.isStatic && View::class.java.isAssignableFrom(it.returnType)
        }
        val fields = if (getter == null) KavaMemberLookup.fields(type, true, makeAccessible = true) {
            !it.isStatic && View::class.java.isAssignableFrom(it.type)
        } else emptyList()
        Access(getter, fields)
    }

    fun isBindingType(type: Class<*>): Boolean {
        if (type.isPrimitive || type.isArray || type.name.startsWith("java.") ||
            type.name.startsWith("android.") || View::class.java.isAssignableFrom(type)) return false
        val access = access(type)
        return access.getter != null || access.fields.isNotEmpty()
    }

    fun root(binding: Any?): View? {
        if (binding == null || binding is View) return binding as? View
        val type = binding.javaClass
        if (!isBindingType(type)) return null
        val access = access(type)
        access.getter?.let { return runCatching { it.invoke(binding) as? View }.getOrNull() }
        val fields = access.fields
        if (fields.size == 1) return runCatching { fields.single().get(binding) as? View }.getOrNull()
        return commonRoot(fields.mapNotNull { field -> runCatching { field.get(binding) as? View }.getOrNull() })
    }

    /** 多个字段或参数必须指向同一棵子树，根本身也必须由宿主绑定提供。 */
    fun commonRoot(views: List<View>): View? {
        val first = views.firstOrNull() ?: return null
        if (views.size == 1) return first
        var root = first
        var parent = first.parent
        while (parent is View) {
            val ancestor = parent
            if (views.any { it === ancestor }) root = ancestor
            parent = ancestor.parent
        }
        return root.takeIf {
            views.all { view ->
                var node: View? = view
                while (node != null && node !== root) node = node.parent as? View
                node === root
            }
        }
    }

    fun holderItemView(holder: Any): View? {
        val field = KavaMemberLookup.fieldOrNull(holder.javaClass, "itemView", includeSuperclasses = true)
            ?.takeIf { !it.isStatic && View::class.java.isAssignableFrom(it.type) } ?: return null
        return runCatching { field.get(holder) as? View }.getOrNull()
    }

    fun clearCache() = byType.clear()
}

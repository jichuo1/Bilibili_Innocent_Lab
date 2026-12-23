// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature

import com.Bilibili_Innocent_Lab.xposedmodule.runtime.KavaMemberLookup
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.ref.isStatic
import java.lang.reflect.Method

/** 根据分组协议中三个不同的类型定位 copy 槽位，供后台适配与实际弹窗共用。 */
internal class FeedbackGroupCopy private constructor(
    val method: Method,
    private val styleIndex: Int,
    private val titleIndex: Int,
    private val itemsIndex: Int
) {
    fun withItems(group: Any, style: Any?, title: Any?, items: List<*>): Any? {
        val args = arrayOfNulls<Any>(3)
        args[styleIndex] = style
        args[titleIndex] = title
        args[itemsIndex] = items
        return method.invoke(group, *args)
    }

    companion object {
        fun resolve(group: Class<*>, styleType: Class<*>): FeedbackGroupCopy? {
            if (!styleType.isEnum) return null
            val expected = setOf(styleType, String::class.java, List::class.java)
            val copy = KavaMemberLookup.declaredMethods(group, makeAccessible = true) {
                it.name == "copy" && !it.isStatic && !it.isBridge && !it.isSynthetic &&
                    it.returnType == group && it.parameterCount == 3 && it.parameterTypes.toSet() == expected
            }.singleOrNull() ?: return null
            val types = copy.parameterTypes
            return FeedbackGroupCopy(copy, types.indexOf(styleType), types.indexOf(String::class.java),
                types.indexOf(List::class.java))
        }
    }
}

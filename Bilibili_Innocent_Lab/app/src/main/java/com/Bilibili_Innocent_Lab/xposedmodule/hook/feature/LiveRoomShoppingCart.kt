// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature

import android.view.View
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.KavaMemberLookup
import java.lang.reflect.Field
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import java.lang.reflect.ParameterizedType
import java.lang.reflect.WildcardType

/** The outer toolbar is shared by multiple businesses. Its shopping entry is business 33. */
internal class LiveRoomShoppingCart private constructor(
    val binder: Method,
    private val itemType: Class<*>,
    private val data: Field,
    private val bizId: Field
) {
    fun filter(items: List<*>): List<*> {
        var kept: ArrayList<Any?>? = null
        for ((index, item) in items.withIndex()) {
            val cart = itemType.isInstance(item) && data.get(item)?.let { bizId.getInt(it) == SHOPPING_BUSINESS } == true
            if (cart && kept == null) kept = ArrayList(items.subList(0, index))
            if (!cart) kept?.add(item)
        }
        return kept ?: items
    }

    companion object {
        private const val SHOPPING_BUSINESS = 33
        private const val PANEL = "com.bilibili.bililive.room.ui.roomv3.settinginteractionpanel.widget.LiveOuterPanelViewV2"
        private const val DATA = "com.bilibili.bililive.videoliveplayer.net.beans.SettingInteractionData"

        fun resolve(loader: ClassLoader?): LiveRoomShoppingCart? {
            val owner = KavaMemberLookup.classOrNull(loader, PANEL)?.takeIf(View::class.java::isAssignableFrom) ?: return null
            val dataType = KavaMemberLookup.classOrNull(loader, DATA) ?: return null
            return resolve(owner, dataType)
        }

        internal fun resolve(owner: Class<*>, dataType: Class<*>): LiveRoomShoppingCart? {
            val fields = KavaMemberLookup.declaredFields(dataType, makeAccessible = true) {
                it.type == Int::class.javaPrimitiveType && !Modifier.isStatic(it.modifiers)
            }.associateWith { it.fastJsonWireName() }
            val named = fields.filterValues { it == "biz_id" }.keys
            val id = if (named.isEmpty()) {
                fields.entries.singleOrNull { (field, wireName) -> field.name == "bizId" && wireName.isNullOrEmpty() }?.key
            } else named.singleOrNull()
            if (id == null) return null
            return KavaMemberLookup.declaredMethods(owner, makeAccessible = true) {
                !it.isBridge && !it.isSynthetic && !Modifier.isStatic(it.modifiers) && !Modifier.isAbstract(it.modifiers) &&
                    it.returnType == Void.TYPE && it.parameterTypes.contentEquals(arrayOf(List::class.java))
            }.mapNotNull { method ->
                val parameter = method.genericParameterTypes.singleOrNull() as? ParameterizedType ?: return@mapNotNull null
                val arg = parameter.actualTypeArguments.singleOrNull()
                val type = (if (arg is WildcardType) arg.upperBounds.singleOrNull() else arg) as? Class<*> ?: return@mapNotNull null
                val field = KavaMemberLookup.declaredFields(type, makeAccessible = true) {
                    it.type == dataType && !Modifier.isStatic(it.modifiers)
                }.singleOrNull() ?: return@mapNotNull null
                LiveRoomShoppingCart(method, type, field, id)
            }.singleOrNull()
        }
    }
}

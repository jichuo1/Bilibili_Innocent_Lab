// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.wire

import com.Bilibili_Innocent_Lab.xposedmodule.runtime.KavaMemberLookup
import java.lang.reflect.Modifier

/** 只移除 MixedCard.item 里的 HotspotCard。字段号来自当前宿主生成的协议定义。 */
internal class CommentHotspotWireFilter(
    private val mixedCardsField: Int,
    private val typeField: Int,
    private val hotspotType: Int,
    private val hotspotField: Int,
    private val itemFields: Set<Int>
) {
    fun rewrite(bytes: ByteArray): ByteArray = ProtobufWireCodec.rewriteFields(bytes) { field ->
        if (field.isDelimited(mixedCardsField) && isHotspot(bytes, field)) WireRewriteAction.Drop else WireRewriteAction.Keep
    }

    private fun isHotspot(bytes: ByteArray, card: WireFieldSlice): Boolean {
        var item = 0; var type = 0L; var invalid = false
        val valid = ProtobufWireCodec.forEachField(bytes, card.payloadStart, card.payloadLength) { f ->
            when (f.fieldNumber) {
                typeField -> if (f.wireType != ProtobufWireCodec.WIRE_TYPE_VARINT) invalid = true else type = f.varintValue
                in itemFields -> {
                    if (f.wireType != ProtobufWireCodec.WIRE_TYPE_LENGTH_DELIMITED ||
                        !ProtobufWireCodec.forEachField(bytes, f.payloadStart, f.payloadLength) { true }
                    ) invalid = true else item = f.fieldNumber // Protobuf 以最后出现的有效 oneof 成员为准
                }
            }
            !invalid
        }
        return valid && !invalid && type == hotspotType.toLong() && item == hotspotField
    }

    companion object {
        private const val MAX_FIELD_NUMBER = ProtobufWireCodec.MAX_FIELD_NUMBER

        fun resolve(replyClass: Class<*>, cardClass: Class<*>): CommentHotspotWireFilter? = runCatching {
            val cards = fieldNumber(replyClass, "MIXED_CARDS_FIELD_NUMBER") ?: return@runCatching null
            val type = fieldNumber(cardClass, "TYPE_FIELD_NUMBER") ?: return@runCatching null
            val hotspotType = hotspotTypeValue(cardClass) ?: return@runCatching null
            val hotspot = fieldNumber(cardClass, "HOTSPOT_FIELD_NUMBER") ?: return@runCatching null
            val (itemCase, getNumber) = enumNumberAccessor(cardClass, "getItemCase") ?: return@runCatching null
            val cases = itemCase.enumConstants ?: return@runCatching null
            val selected = cases.singleOrNull { (it as? Enum<*>)?.name == "HOTSPOT" } ?: return@runCatching null
            if (getNumber.invoke(selected) != hotspot) return@runCatching null
            val numbers = cases.map { getNumber.invoke(it) as Int }.filter { it != 0 }
            if (type in numbers || numbers.any { it !in 1..MAX_FIELD_NUMBER } || numbers.toSet().size != numbers.size) return@runCatching null
            CommentHotspotWireFilter(cards, type, hotspotType, hotspot, numbers.toSet())
        }.getOrNull()

        fun hotspotTypeValue(cardClass: Class<*>): Int? = runCatching {
            val (type, getNumber) = enumNumberAccessor(cardClass, "getType") ?: return@runCatching null
            val hotspot = type.enumConstants?.singleOrNull { (it as? Enum<*>)?.name == "HOTSPOT" } ?: return@runCatching null
            (getNumber.invoke(hotspot) as? Int)?.takeIf { it > 0 }
        }.getOrNull()

        private fun enumNumberAccessor(owner: Class<*>, getter: String): Pair<Class<*>, java.lang.reflect.Method>? {
            val enumType = KavaMemberLookup.methodOrNull(owner, getter)
                ?.takeIf { !Modifier.isStatic(it.modifiers) && it.returnType.isEnum }?.returnType ?: return null
            val getNumber = KavaMemberLookup.methodOrNull(enumType, "getNumber")
                ?.takeIf { !Modifier.isStatic(it.modifiers) && it.returnType == Int::class.javaPrimitiveType } ?: return null
            return enumType to getNumber
        }

        private fun fieldNumber(owner: Class<*>, name: String): Int? =
            KavaMemberLookup.fieldOrNull(owner, name)?.takeIf {
                it.type == Int::class.javaPrimitiveType && Modifier.isStatic(it.modifiers) && Modifier.isFinal(it.modifiers)
            }?.getInt(null)?.takeIf { it in 1..MAX_FIELD_NUMBER }
    }
}

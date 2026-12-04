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
        if (field.fieldNumber == mixedCardsField &&
            field.wireType == ProtobufWireCodec.WIRE_TYPE_LENGTH_DELIMITED && isHotspot(bytes, field)
        ) WireRewriteAction.Drop else WireRewriteAction.Keep
    }

    private fun isHotspot(bytes: ByteArray, card: WireFieldSlice): Boolean {
        var item = 0
        var type = 0L
        var invalid = false
        val valid = ProtobufWireCodec.forEachField(bytes, card.payloadStart, card.payloadLength) { field ->
            when (field.fieldNumber) {
                typeField -> {
                    if (field.wireType != ProtobufWireCodec.WIRE_TYPE_VARINT) invalid = true
                    else type = field.varintValue
                }
                in itemFields -> {
                    if (field.wireType != ProtobufWireCodec.WIRE_TYPE_LENGTH_DELIMITED ||
                        !ProtobufWireCodec.forEachField(bytes, field.payloadStart, field.payloadLength) { true }
                    ) invalid = true
                    // Protobuf 以最后出现的有效 oneof 成员为准。
                    else item = field.fieldNumber
                }
            }
            !invalid
        }
        return valid && !invalid && type == hotspotType.toLong() && item == hotspotField
    }

    companion object {
        fun resolve(replyClass: Class<*>, cardClass: Class<*>): CommentHotspotWireFilter? = runCatching {
            val cards = fieldNumber(replyClass, "MIXED_CARDS_FIELD_NUMBER") ?: return@runCatching null
            val type = fieldNumber(cardClass, "TYPE_FIELD_NUMBER") ?: return@runCatching null
            val hotspotType = hotspotTypeValue(cardClass) ?: return@runCatching null
            val hotspot = fieldNumber(cardClass, "HOTSPOT_FIELD_NUMBER") ?: return@runCatching null
            val itemCase = KavaMemberLookup.methodOrNull(cardClass, "getItemCase")
                ?.takeIf { !Modifier.isStatic(it.modifiers) && it.returnType.isEnum }?.returnType ?: return@runCatching null
            val getNumber = KavaMemberLookup.methodOrNull(itemCase, "getNumber")
                ?.takeIf { !Modifier.isStatic(it.modifiers) && it.returnType == Int::class.javaPrimitiveType } ?: return@runCatching null
            val cases = itemCase.enumConstants ?: return@runCatching null
            val selected = cases.singleOrNull { (it as? Enum<*>)?.name == "HOTSPOT" } ?: return@runCatching null
            if (getNumber.invoke(selected) != hotspot) return@runCatching null
            val numbers = cases.map { getNumber.invoke(it) as Int }.filter { it != 0 }
            if (type in numbers || numbers.any { it !in 1..MAX_FIELD_NUMBER } || numbers.toSet().size != numbers.size) {
                return@runCatching null
            }
            CommentHotspotWireFilter(cards, type, hotspotType, hotspot, numbers.toSet())
        }.getOrNull()

        fun hotspotTypeValue(cardClass: Class<*>): Int? = runCatching {
            val type = KavaMemberLookup.methodOrNull(cardClass, "getType")
                ?.takeIf { !Modifier.isStatic(it.modifiers) && it.returnType.isEnum }?.returnType ?: return@runCatching null
            val hotspot = type.enumConstants?.singleOrNull { (it as? Enum<*>)?.name == "HOTSPOT" }
                ?: return@runCatching null
            val number = KavaMemberLookup.methodOrNull(type, "getNumber")
                ?.takeIf { !Modifier.isStatic(it.modifiers) && it.returnType == Int::class.javaPrimitiveType }
                ?: return@runCatching null
            (number.invoke(hotspot) as? Int)?.takeIf { it > 0 }
        }.getOrNull()

        private fun fieldNumber(owner: Class<*>, name: String): Int? =
            KavaMemberLookup.fieldOrNull(owner, name)?.takeIf {
                it.type == Int::class.javaPrimitiveType && Modifier.isStatic(it.modifiers) && Modifier.isFinal(it.modifiers)
            }?.getInt(null)?.takeIf { it in 1..MAX_FIELD_NUMBER }

        private const val MAX_FIELD_NUMBER = 536_870_911
    }
}

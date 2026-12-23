// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature

import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.wire.CommentHotspotWireFilter
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.wire.ProtobufWireCodec
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class CommentHotspotPurifyTest {
    @Test
    fun wireDropsOnlyHotspotOneofOnTheProbedListField() {
        val filter = requireNotNull(CommentHotspotWireFilter.resolve(Reply::class.java, Card::class.java))
        val hotspot = field(19, type(CardType.HOTSPOT) + field(31, byteArrayOf(8, 1)))
        val folded = field(19, type(CardType.FOLD) + field(29, byteArrayOf()))
        val question = field(19, type(CardType.QUESTION) + field(30, byteArrayOf()))
        val typeConflict = field(19, type(CardType.FOLD) + field(31, byteArrayOf()))
        val missingType = field(19, field(31, byteArrayOf()))
        val ordinary = field(2, hotspot)
        val unknown = field(61, byteArrayOf(3, 2, 1))
        val expected = ordinary + folded + question + typeConflict + missingType + unknown
        val source = ordinary + hotspot + folded + question + hotspot + typeConflict + missingType + unknown

        assertArrayEquals(expected, filter.rewrite(source))
        assertSame(expected, filter.rewrite(expected))
    }

    @Test
    fun wireFollowsTheLastValidOneofMemberAndKeepsMalformedReplies() {
        val filter = requireNotNull(CommentHotspotWireFilter.resolve(Reply::class.java, Card::class.java))
        val kind = type(CardType.HOTSPOT)
        val hotspot = field(31, byteArrayOf(8, 1))
        val fold = field(29, byteArrayOf())
        val good = field(19, kind + hotspot)
        val foldWins = field(19, kind + hotspot + fold)
        val malformedCard = field(19, kind + field(31, byteArrayOf(0)) + hotspot)
        val malformedReply = good + byteArrayOf(0)

        assertSame(foldWins, filter.rewrite(foldWins))
        assertArrayEquals(byteArrayOf(), filter.rewrite(field(19, kind + fold + hotspot)))
        assertArrayEquals(byteArrayOf(), filter.rewrite(field(19, kind + hotspot + hotspot)))
        assertSame(malformedCard, filter.rewrite(malformedCard))
        assertSame(malformedReply, filter.rewrite(malformedReply))
    }

    @Test
    fun javaBuilderCopiesOnlyWhenAPresentHotspotIsRemoved() {
        val filter = requireNotNull(CommentHotspotFeatureInstaller.JavaFilter.resolve(Reply::class.java, Card::class.java))
        val folded = Card(ItemCase.FOLD, CardType.FOLD)
        val question = Card(ItemCase.QUESTION, CardType.QUESTION)
        val hotspot = Card(ItemCase.HOTSPOT, CardType.HOTSPOT)
        val typeConflict = Card(ItemCase.HOTSPOT, CardType.QUESTION)
        val missingType = Card(ItemCase.HOTSPOT, CardType.UNKNOWN)
        val before = Reply(listOf(folded, hotspot, question, hotspot, typeConflict, missingType), ordinary = 43)
        val cleaned = filter.rewrite(before) as Reply

        assertEquals(listOf(folded, question, typeConflict, missingType), cleaned.getMixedCardsList())
        assertEquals(43, cleaned.ordinary)
        assertEquals(listOf(folded, hotspot, question, hotspot, typeConflict, missingType), before.getMixedCardsList())
        assertSame(cleaned, filter.rewrite(cleaned))
    }

    private fun field(number: Int, payload: ByteArray): ByteArray = ProtobufWireCodec.ByteBuf().apply {
        writeLengthDelimited(number, payload)
    }.toByteArray()

    private fun type(cardType: CardType): ByteArray = ProtobufWireCodec.ByteBuf().apply {
        writeVarintField(7, cardType.getNumber().toLong())
    }.toByteArray()

    enum class ItemCase(private val number: Int) {
        ITEM_NOT_SET(0), FOLD(29), QUESTION(30), HOTSPOT(31);

        fun getNumber(): Int = number
    }

    enum class CardType(private val number: Int) {
        UNKNOWN(0), FOLD(15), QUESTION(16), HOTSPOT(17);

        fun getNumber(): Int = number
    }

    class Card(private val item: ItemCase, private val type: CardType) {
        fun hasHotspot(): Boolean = item == ItemCase.HOTSPOT
        fun getItemCase(): ItemCase = item
        fun getType(): CardType = type
        fun getTypeValue(): Int = type.getNumber()

        companion object {
            const val TYPE_FIELD_NUMBER = 7
            const val HOTSPOT_FIELD_NUMBER = 31
        }
    }

    class Reply(private val mixedCards: List<Card>, val ordinary: Int) {
        fun getMixedCardsList(): List<Card> = mixedCards

        class Builder(private val mixedCards: MutableList<Card>, private val ordinary: Int) {
            fun removeMixedCards(index: Int): Builder = apply { mixedCards.removeAt(index) }
            fun build(): Reply = Reply(mixedCards.toList(), ordinary)
        }

        companion object {
            const val MIXED_CARDS_FIELD_NUMBER = 19

            @JvmStatic fun newBuilder(reply: Reply): Builder = Builder(reply.mixedCards.toMutableList(), reply.ordinary)
        }
    }
}

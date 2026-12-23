// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature

import com.alibaba.fastjson.annotation.JSONField
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

class LiveRoomShoppingCartTest {
    private class Business(@JvmField val bizId: Int)
    private class Entry(@JvmField val business: Business?)
    private class OuterPanel {
        fun bind(items: List<Entry>) { items.size }
    }
    private class AmbiguousPanel {
        fun bind(items: List<Entry>) { items.size }
        fun inspect(items: List<Entry>) { items.size }
    }

    private class Renamed(@field:JSONField(name = "biz_id") val a: Int, val bizId: Int)
    private class RenamedEntry(val payload: Renamed)
    private class RenamedPanel { fun bind(items: List<RenamedEntry>) { items.size } }
    private class Ambiguous(@field:JSONField(name = "biz_id") val a: Int, @field:JSONField(name = "biz_id") val bizId: Int)
    private class AmbiguousEntry(val payload: Ambiguous)
    private class DuplicateKeysPanel { fun bind(items: List<AmbiguousEntry>) { items.size } }

    @Test fun wireKeySurvivesRenamingAndAmbiguityPreservesTheToolbar() {
        val filter = requireNotNull(LiveRoomShoppingCart.resolve(RenamedPanel::class.java, Renamed::class.java))
        val ordinary = RenamedEntry(Renamed(7, 33))
        val cart = RenamedEntry(Renamed(33, 7))
        assertEquals(listOf(ordinary), filter.filter(listOf(cart, ordinary)))
        assertNull(LiveRoomShoppingCart.resolve(DuplicateKeysPanel::class.java, Ambiguous::class.java))
    }

    @Test fun onlyCartEntriesAreRemovedFromTheOuterToolbar() {
        val filter = requireNotNull(LiveRoomShoppingCart.resolve(OuterPanel::class.java, Business::class.java))
        val ordinary = Entry(Business(1))
        val unknown = Entry(null)
        val cart = Entry(Business(33))
        val neighbours = listOf(null, ordinary, unknown, 33, ordinary)
        assertSame(neighbours, filter.filter(neighbours))
        val mixed = listOf(cart, null, ordinary, cart, unknown, 33, ordinary)
        assertEquals(neighbours, filter.filter(mixed))
        assertSame(cart, mixed.first())
        assertNull(LiveRoomShoppingCart.resolve(AmbiguousPanel::class.java, Business::class.java))
    }
}

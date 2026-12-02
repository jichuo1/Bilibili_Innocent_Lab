package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature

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

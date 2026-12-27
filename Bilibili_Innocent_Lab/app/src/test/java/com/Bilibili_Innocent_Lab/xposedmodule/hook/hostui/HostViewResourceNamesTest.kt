// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.Bilibili_Innocent_Lab.xposedmodule.hook.hostui

import android.content.res.Resources
import com.Bilibili_Innocent_Lab.xposedmodule.hook.hostui.common.HostViewResourceNames
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test

@Suppress("DEPRECATION")
class HostViewResourceNamesTest {

    private class FakeResources : Resources(null, null, null) {
        val entries = HashMap<Int, String>()
        var lookupCount = 0

        override fun getResourceEntryName(resid: Int): String {
            lookupCount++
            return entries[resid] ?: throw NotFoundException("missing: $resid")
        }
    }

    @After
    fun tearDown() {
        HostViewResourceNames.setClockForTests(null)
    }

    @Test
    fun `missing cache uses bounded LRU eviction instead of clearing whole table`() {
        var now = 1_000L
        HostViewResourceNames.setClockForTests { now }
        val res = FakeResources()

        val firstId = 0x7f010001
        val limit = HostViewResourceNames.MAX_MISSING_PER_TABLE
        for (offset in 0..limit) {
            assertEquals("", HostViewResourceNames.name(res, firstId + offset))
        }
        assertEquals(limit, HostViewResourceNames.missingSizeForTests(res))
        assertEquals(limit + 1, res.lookupCount)

        // 最近仍保留的末尾条目不应被全表清空而触发重复 NotFoundException。
        now = 1_100L
        assertEquals("", HostViewResourceNames.name(res, firstId + limit))
        assertEquals(limit + 1, res.lookupCount)

        // 最旧的条目已被 LRU 单独淘汰，会重新查询一次。
        assertEquals("", HostViewResourceNames.name(res, firstId))
        assertEquals(limit + 2, res.lookupCount)
    }

    @Test
    fun `missing TTL expires cleanly so dynamically loaded resource becomes visible`() {
        var now = 2_000L
        HostViewResourceNames.setClockForTests { now }
        val res = FakeResources()
        val id = 0x7f020001

        assertEquals("", HostViewResourceNames.name(res, id))
        assertEquals(1, res.lookupCount)

        // TTL 内命中负缓存。
        now = 2_500L
        assertEquals("", HostViewResourceNames.name(res, id))
        assertEquals(1, res.lookupCount)

        // 动态资源在 TTL 过后可被重新识别。
        res.entries[id] = "dynamic_banner"
        now = 2_000L + HostViewResourceNames.MISSING_TTL_MS
        assertEquals("dynamic_banner", HostViewResourceNames.name(res, id))
        assertEquals(2, res.lookupCount)
    }

    @Test
    fun `unavailable clock caches missing ids only inside active pass and never permanently`() {
        HostViewResourceNames.setClockForTests { 0L }
        val res = FakeResources()
        val id = 0x7f030001

        HostViewResourceNames.inPass {
            assertEquals("", HostViewResourceNames.name(res, id))
            assertEquals("", HostViewResourceNames.name(res, id))
            assertEquals(1, res.lookupCount)
        }

        // 离开遍历后立即失效，不永久缓存缺失 ID。
        res.entries[id] = "loaded_next_frame"
        assertEquals("loaded_next_frame", HostViewResourceNames.name(res, id))
        assertEquals(2, res.lookupCount)
    }

    @Test
    fun `positive names cache is also bounded by LRU`() {
        HostViewResourceNames.setClockForTests { 1_000L }
        val res = FakeResources()
        val limit = HostViewResourceNames.MAX_NAMES_PER_TABLE
        for (offset in 0..limit) {
            val id = 0x7f040000 + offset
            res.entries[id] = "res_$offset"
            assertEquals("res_$offset", HostViewResourceNames.name(res, id))
        }
        assertEquals(limit, HostViewResourceNames.namesSizeForTests(res))
    }
}

// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature

import com.Bilibili_Innocent_Lab.xposedmodule.hook.HookPointRegistry
import com.bilibili.live.shoppingcard.service.LiveShoppingCardServiceImpl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LiveRoomShoppingPrefetchTest {
    @Test
    fun `floating card prefetch returns the host empty result only on healthy entry`() {
        val loader = javaClass.classLoader
        val registrar = PlayerPortTestRegistrar()
        val statuses = mutableListOf<Pair<String, String>>()
        val environment = HookEnvironment(
            "tv.danmaku.bili", loader, HookPointRegistry(loader), registrar,
            { _, _ -> }, { _, _ -> }, { key, value -> statuses.add(key to value) }
        )
        assertTrue(LiveRoomShoppingPrefetch.install(environment))
        val id = LiveRoomShoppingPrefetch.HOOK_ID
        assertEquals(setOf(id), registrar.hooks.keys)
        val service = LiveShoppingCardServiceImpl()
        val call = LiveShoppingCardServiceImpl.`prefetchGoods$1`(100, 42, service, "product", null)
        assertNull(registrar.invoke(id, call, arrayOf(Unit)) { error("network started") })
        assertEquals(listOf("live_room_shopping_card_prefetch" to "suppressed"), statuses)

        assertEquals("failed", registrar.invoke(id, call, arrayOf(Any())) { "failed" })
        call.label = 1
        assertEquals("resumed", registrar.invoke(id, call, arrayOf(Unit)) { "resumed" })
    }
}

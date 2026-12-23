// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature

import com.Bilibili_Innocent_Lab.xposedmodule.hook.HookPointRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import tv.danmaku.bili.ui.main2.api.AccountMine
import tv.danmaku.bili.ui.main2.mineV2.ui.`MineVipComposeManager$update$1`
import tv.danmaku.bili.ui.main2.mineV2.ui.VipFixtureManager

class MineVipDataHooksTest {
    private val loader = requireNotNull(javaClass.classLoader)
    private val registrar = PlayerPortTestRegistrar()
    private val logs = mutableListOf<String>()
    private val evidence = mutableListOf<FeatureRuntimeStage>()
    private val environment = HookEnvironment(
        "tv.danmaku.bili", loader, HookPointRegistry(loader), registrar,
        { key, _ -> logs += key }, { _, _ -> }, { _, _ -> },
        runtimeEvidence = { _, stage, _ -> evidence += stage }
    )

    @Test
    fun `native updates and the inlined Compose update stop at the card boundary`() {
        assertTrue(MineVipDataHooks.installLegacy(environment, MineVipNativeUpdateFixture::class.java))
        assertTrue(MineVipDataHooks.installCompose(environment, requireNotNull(MineVipComposeHooks.locate(loader))))
        val legacyId = "mine.vip.data.legacy"
        val composeId = "mine.vip.data.compose"
        assertEquals(setOf(legacyId, composeId), registrar.hooks.keys)
        assertEquals("refreshCard", registrar.hooks.getValue(legacyId).member.name)
        assertEquals("invokeSuspend", registrar.hooks.getValue(composeId).member.name)
        val coroutine = `MineVipComposeManager$update$1`(null, VipFixtureManager(), null)
        repeat(2) {
            registrar.invoke(legacyId, MineVipNativeUpdateFixture(), arrayOf(AccountMine(), false)) {
                error("card refresh must not start its coroutine")
            }
            assertSame(Unit, registrar.invoke(composeId, coroutine, arrayOf(Unit)) {
                error("inlined card update must not publish its model")
            })
        }
        val failure = Any()
        assertSame(failure, registrar.invoke(composeId, coroutine, arrayOf(failure)) { it[0] })
        coroutine.label = 1
        assertEquals("resumed", registrar.invoke(composeId, coroutine, arrayOf(Unit)) { "resumed" })
        assertEquals(listOf("mine_vip_data_legacy", "mine_vip_data_compose"), logs)
        assertTrue(evidence.isEmpty())
    }

    @Test
    fun `missing coroutine or an unrelated renderer leaves the host path alone`() {
        assertFalse(MineVipDataHooks.installLegacy(environment, Any::class.java))
        assertFalse(MineVipDataHooks.installCompose(environment, String::class.java.getMethod("length")))
        assertTrue(registrar.hooks.isEmpty())
        assertTrue(logs.isEmpty())
    }
}

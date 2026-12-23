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
import org.junit.Assert.assertSame
import org.junit.Test

class MineVipExposureHooksTest {
    @Test
    fun `only the verified card coroutine skips its initial successful invocation`() {
        val registrar = PlayerPortTestRegistrar()
        val loader = javaClass.classLoader
        val environment = HookEnvironment(
            "tv.danmaku.bili", loader, HookPointRegistry(loader), registrar,
            { _, _ -> }, { _, _ -> }, { _, _ -> }
        )
        val owner = MineVipExposureFixture()
        val coroutine = MineVipExposureFixture.`reportLatencyExposure$1`(owner, null)
        val id = "mine.vip.exposure.legacy.reportLatencyExposure"
        val frequencyId = "mine.vip.exposure.legacy.frequency"

        assertEquals(2, MineVipExposureHooks.installLegacy(environment, owner.javaClass))
        assertEquals(setOf(id, frequencyId), registrar.hooks.keys)
        assertSame(Unit, registrar.invoke(id, coroutine, arrayOf(Unit)) { error("exposure ran") })
        val frequency = MineVipExposureFixture.`renderEnums$2$3$1`(MineVipExposureFixture.CardModel(), null)
        assertSame(Unit, registrar.invoke(frequencyId, frequency, arrayOf(Unit)) { error("frequency report ran") })

        val original = Any()
        assertSame(original, registrar.invoke(id, coroutine, arrayOf(Any())) { original })
        coroutine.label = 1
        assertSame(original, registrar.invoke(id, coroutine, arrayOf(Unit)) { original })

        val partialRegistrar = PlayerPortTestRegistrar(failId = id)
        assertEquals(1, MineVipExposureHooks.installLegacy(environment.copy(registrar = partialRegistrar), owner.javaClass))
        assertEquals(setOf(frequencyId), partialRegistrar.hooks.keys)
    }
}

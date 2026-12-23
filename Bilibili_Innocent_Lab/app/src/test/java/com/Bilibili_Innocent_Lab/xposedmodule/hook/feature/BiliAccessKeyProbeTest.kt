// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature

import aistub.accounts.AccessToken
import aistub.accounts.BiliAccounts
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BiliAccessKeyProbeTest {
    private val probe = checkNotNull(
        BiliAccessKeyProbe.resolve(javaClass.classLoader!!, "aistub.accounts.BiliAccounts", "aistub.accounts.AccessToken")
    )

    fun tearDown() {
        BiliAccounts.current = null
        com.bilibili.lib.accounts.BiliAccounts.current = null
        com.bilibili.lib.accounts.BiliAccounts.fail = false
    }

    fun `production locators use the public service return contract instead of its model`() {
        com.bilibili.lib.accounts.BiliAccounts.fail = false
        val hostProbe = checkNotNull(BiliAccessKeyProbe.resolve(javaClass.classLoader!!))
        assertEquals(BiliAccessKeyState.NOT_LOGGED_IN, hostProbe.state(null))
        com.bilibili.lib.accounts.BiliAccounts.current =
            com.bilibili.lib.accounts.model.AccessToken("fixture-only-secret", true, false)
        assertEquals(BiliAccessKeyState.READY, hostProbe.state(null))
        assertEquals("ready", hostProbe.state(null).code)
        com.bilibili.lib.accounts.BiliAccounts.current =
            com.bilibili.lib.accounts.model.AccessToken("fixture-only-secret", true, true)
        assertEquals(BiliAccessKeyState.EXPIRED, hostProbe.state(null))
    }

    fun `classification follows the host token checks`() {
        assertEquals(BiliAccessKeyState.READY, BiliAccessKeyProbe.classify(hasKey = true, valid = true, expired = false))
        assertEquals(BiliAccessKeyState.EXPIRED, BiliAccessKeyProbe.classify(hasKey = true, valid = true, expired = true))
        assertEquals(BiliAccessKeyState.EXPIRED, BiliAccessKeyProbe.classify(hasKey = true, valid = false, expired = false))
        assertEquals(BiliAccessKeyState.NOT_LOGGED_IN, BiliAccessKeyProbe.classify(hasKey = false, valid = true, expired = false))
    }

    fun `state is read through the host account objects`() {
        assertEquals(BiliAccessKeyState.NOT_LOGGED_IN, probe.state(null))
        BiliAccounts.current = AccessToken("token", true, false)
        assertEquals(BiliAccessKeyState.READY, probe.state(null))
        BiliAccounts.current = AccessToken("token", true, true)
        assertEquals(BiliAccessKeyState.EXPIRED, probe.state(null))
        BiliAccounts.current = AccessToken("  ", true, false)
        assertEquals(BiliAccessKeyState.NOT_LOGGED_IN, probe.state(null))
    }

    /** 只有状态码能离开探测层：状态码里不含令牌原文。 */
    fun `state codes never carry the token`() {
        BiliAccounts.current = AccessToken("secret-token-value", true, false)
        val code = probe.state(null).code
        assertFalse(code.contains("secret"))
        assertTrue(BiliAccessKeyState.entries.all { it.code.matches(Regex("[a-z_]+")) })
    }

    fun `missing host classes disable the probe`() {
        assertNull(BiliAccessKeyProbe.resolve(javaClass.classLoader!!, "aistub.accounts.Missing", "aistub.accounts.AccessToken"))
    }

    fun `recommendation precheck requires the access key authorization`() {
        assertTrue(AiDeclaredVideoPolicy.effectivePrecheck(precheck = true, accessKeyAuthorized = true))
        assertFalse(AiDeclaredVideoPolicy.effectivePrecheck(precheck = true, accessKeyAuthorized = false))
        assertFalse(AiDeclaredVideoPolicy.effectivePrecheck(precheck = false, accessKeyAuthorized = true))
    }

    @org.junit.Test
    fun verifyAllCases() {
        fun runIsolated(block: (BiliAccessKeyProbeTest) -> Unit) {
            val s = BiliAccessKeyProbeTest()
            try {
                block(s)
            } finally {
                s.tearDown()
            }
        }
        runIsolated { s -> s.`production locators use the public service return contract instead of its model`() }
        runIsolated { s -> s.`classification follows the host token checks`() }
        runIsolated { s -> s.`state is read through the host account objects`() }
        runIsolated { s -> s.`state codes never carry the token`() }
        runIsolated { s -> s.`missing host classes disable the probe`() }
        runIsolated { s -> s.`recommendation precheck requires the access key authorization`() }
    }
}

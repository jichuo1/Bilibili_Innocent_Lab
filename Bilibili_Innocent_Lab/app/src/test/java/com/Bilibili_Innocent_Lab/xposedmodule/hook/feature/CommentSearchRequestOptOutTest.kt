// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature

import com.Bilibili_Innocent_Lab.xposedmodule.hook.HookPointRegistry
import com.bapis.bilibili.main.community.reply.v1.MainListReq
import com.bapis.bilibili.main.community.reply.v1.ReplyMoss
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class CommentSearchRequestOptOutTest {
    @Test
    fun `Java request opts out before send without requiring the response adapter`() {
        val loader = requireNotNull(javaClass.classLoader)
        val registrar = PlayerPortTestRegistrar()
        val environment = HookEnvironment(
            "tv.danmaku.bili", loader, HookPointRegistry(loader), registrar,
            { _, _ -> }, { _, _ -> }, { _, _ -> }
        )
        val installer = CommentPurifyFeatureInstaller(true, false, false, false, false, false, points = null)
        val result = installer.install(environment) as FeatureInstallResult.Installed
        assertFalse(result.complete)
        installer.install(environment)

        val hookId = "comment.purify.search.java_request"
        assertEquals(1, registrar.registrationAttempts.count { it.first == hookId })
        val original = MainListReq(42, """{"spmid":"video.detail"}""")
        val handler = Any()
        val received = registrar.invoke(hookId, ReplyMoss(), arrayOf(original, handler)) {
            assertSame(handler, it[1])
            it[0]
        } as MainListReq
        assertNotSame(original, received)
        assertEquals(42L, received.oid)
        assertFalse(JSONObject(original.extra).has("disable_underline"))
        assertTrue(JSONObject(received.extra).getBoolean("disable_underline"))
        assertEquals("video.detail", JSONObject(received.extra).getString("spmid"))

        for (extra in listOf("""{"disable_underline":false}""", "[1]")) {
            val unchanged = MainListReq(42, extra)
            assertSame(unchanged, registrar.invoke(hookId, ReplyMoss(), arrayOf(unchanged, handler)) { it[0] })
        }
    }
}

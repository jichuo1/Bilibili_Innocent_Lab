// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter

import FlatWave1WeChatWrapper
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.dex.DexAssistResult
import org.junit.Assert.*
import org.junit.Test

class WeChatShareDiscoveryTest {
    private val loader = javaClass.classLoader!!
    private val legacyInit = kz3.a::class.java.getMethod("t")
    private val modernInit = kntr.common.share.common.handler.wx.k::class.java.getMethod("j")

    fun shareWrappersAreDiscoveredFromCreateWxApiCallersAndCacheRevalidates() {
        val decoy = String::class.java.getMethod("length")
        val discovered = requireNotNull(WeChatShareCompatAccess.discover(loader,
            DexAssistResult.Candidates(listOf(legacyInit, modernInit, decoy))))
        assertEquals("kz3.a", discovered.legacyOwner)
        assertEquals("t", discovered.legacyInitialize)
        assertEquals("kntr.common.share.common.handler.wx.k", discovered.modernOwner)
        assertEquals("j", discovered.modernInitialize)
        assertTrue(discovered.usesLegacyConstructors)
        val decoded = requireNotNull(WeChatShareClasses.fromJson(discovered.toJson()))
        assertEquals(discovered, decoded)
        assertNotNull(WeChatShareCompatAccess.resolve(loader, decoded))
    }

    fun nonShareCallersAloneCannotProduceWrappers() {
        val decoy = String::class.java.getMethod("length")
        assertNull(WeChatShareCompatAccess.discover(loader, DexAssistResult.Candidates(listOf(decoy))))
        assertNull(WeChatShareCompatAccess.discover(loader, DexAssistResult.Candidates(List(33) { legacyInit })))
    }

    fun missingModernWrapperFailsClosedWhenWxCallersExist() {
        // kntr 包内出现调用者但无一通过全量验真时不得只装 legacy 一半。
        val brokenModern = kntr.common.share.common.handler.wx.i::class.java.getMethod("b")
        // i 的构造是 (WeChatShareActivity, type)，与 legacy 的构造代次不一致，整体必须缺失。
        assertNull(WeChatShareCompatAccess.discover(loader,
            DexAssistResult.Candidates(listOf(legacyInit, brokenModern))))
    }

    fun gatesNeverScanWhenDisabledDirectOrAlreadyAttempted() {
        assertFalse(WeChatShareCompatAccess.needsQuery(false, true, false))
        assertFalse(WeChatShareCompatAccess.needsQuery(true, false, false))
        assertFalse(WeChatShareCompatAccess.needsQuery(true, true, true))
        assertTrue(WeChatShareCompatAccess.needsQuery(true, true, false))
        assertTrue(WeChatShareCompatAccess.refreshCache(true, true, false, false, false))
        assertFalse(WeChatShareCompatAccess.refreshCache(true, true, false, false, true))
        assertFalse(WeChatShareCompatAccess.refreshCache(true, true, false, true, false))

        var probes = 0
        fun failOnLambda(): Boolean {
            probes++
            return true
        }
        assertFalse(WeChatShareCompatAccess.refreshCache(false, ::failOnLambda, ::failOnLambda, ::failOnLambda, ::failOnLambda))
        assertEquals("disabled feature must not evaluate refreshCache lambdas", 0, probes)

        var directChecked = 0
        assertFalse(
            WeChatShareCompatAccess.refreshCache(
                enabled = true,
                applicable = { true },
                directFound = { directChecked++; false },
                cachedFound = { true },
                attempted = { false }
            )
        )
        assertEquals("valid cached hit must short-circuit directFound lambda", 0, directChecked)
    }

    fun flattenedModernWrapperInRootPackageIsDiscoveredByConstructorAndReturnAbi() {
        val flatModernInit = FlatWave1WeChatWrapper::class.java.getMethod("m")
        val discovered = requireNotNull(WeChatShareCompatAccess.discover(loader,
            DexAssistResult.Candidates(listOf(legacyInit, flatModernInit))))
        assertEquals("FlatWave1WeChatWrapper", discovered.modernOwner)
        assertEquals("m", discovered.modernInitialize)
        assertTrue(discovered.usesLegacyConstructors)
        assertNotNull(WeChatShareCompatAccess.resolve(loader, discovered))
    }

    fun modernOnlyHostWithoutLegacyWrapperIsDiscoveredAndRevalidated() {
        val discovered = requireNotNull(
            WeChatShareCompatAccess.discover(loader, DexAssistResult.Candidates(listOf(modernInit)))
        )
        assertNull(discovered.legacyOwner)
        assertNull(discovered.legacyInitialize)
        assertEquals("kntr.common.share.common.handler.wx.k", discovered.modernOwner)
        assertEquals("j", discovered.modernInitialize)
        assertTrue(discovered.usesLegacyConstructors)
        val decoded = requireNotNull(WeChatShareClasses.fromJson(discovered.toJson()))
        assertEquals(discovered, decoded)
        val access = requireNotNull(WeChatShareCompatAccess.resolve(loader, decoded))
        assertEquals(1, access.expectedWrappers)
        assertEquals(1, access.wrappers.size)
        assertEquals("kntr", access.wrappers.single().key)
    }

    fun fromJsonRejectsInvalidNullableLegacyOrEmptyCombinations() {
        val unmatchedLegacy = WeChatShareClasses("wc.a", "t", null, null, true).toJson()
            .put("legacy_init", org.json.JSONObject.NULL)
        assertNull(WeChatShareClasses.fromJson(unmatchedLegacy))
        val bothNull = org.json.JSONObject()
            .put("legacy", org.json.JSONObject.NULL)
            .put("legacy_init", org.json.JSONObject.NULL)
            .put("modern", org.json.JSONObject.NULL)
            .put("modern_init", org.json.JSONObject.NULL)
            .put("legacy_ctors", false)
        assertNull(WeChatShareClasses.fromJson(bothNull))
    }

    @org.junit.Test
    fun verifyAllCases() {
        fun runIsolated(block: (WeChatShareDiscoveryTest) -> Unit) {
            val s = WeChatShareDiscoveryTest()
            block(s)
        }
        runIsolated { s -> s.shareWrappersAreDiscoveredFromCreateWxApiCallersAndCacheRevalidates() }
        runIsolated { s -> s.nonShareCallersAloneCannotProduceWrappers() }
        runIsolated { s -> s.missingModernWrapperFailsClosedWhenWxCallersExist() }
        runIsolated { s -> s.gatesNeverScanWhenDisabledDirectOrAlreadyAttempted() }
        runIsolated { s -> s.flattenedModernWrapperInRootPackageIsDiscoveredByConstructorAndReturnAbi() }
        runIsolated { s -> s.modernOnlyHostWithoutLegacyWrapperIsDiscoveredAndRevalidated() }
        runIsolated { s -> s.fromJsonRejectsInvalidNullableLegacyOrEmptyCombinations() }
    }
}

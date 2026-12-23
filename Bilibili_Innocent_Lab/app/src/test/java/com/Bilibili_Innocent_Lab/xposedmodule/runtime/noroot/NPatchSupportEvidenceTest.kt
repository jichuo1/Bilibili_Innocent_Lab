// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.runtime.noroot

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class NPatchSupportEvidenceTest {
    val temporary = TemporaryFolder()

    fun exceptionMessagesPathsAndUnknownStackOwnersNeverLeaveProcess() {
        val error = IllegalStateException("token=secret /data/user/0/account https://private.example")
        error.stackTrace = arrayOf(StackTraceElement("com.Bilibili_Innocent_Lab.xposedmodule.hook.HookEntry", "test", "secret-file", 7),
            StackTraceElement("secret.account", "token", "private", 1))
        val crash = NPatchSupportCodec.crash(error, 123)
        assertTrue(crash.moduleFrame)
        assertEquals(1, crash.frames.size)
        val raw = NPatchSupportCodec.encode(NPatchSupportEvidence("AVAILABLE", listOf(crash))).toString()
        for (secret in listOf("secret", "/data/", "https://", "private", "account")) assertFalse(raw, raw.contains(secret))
        assertEquals(listOf(crash), NPatchSupportCodec.decode(JSONObject(raw)).crashes)
    }

    fun recognizesOnlyTheInstalledModuleMapAndKeepsShortFrameNamesPrivate() {
        val localMap = "r8-map-id-" + "a".repeat(64)
        val otherMap = "r8-map-id-" + "b".repeat(64)
        fun trace(source: String?) = IllegalStateException().apply {
            stackTrace = arrayOf(StackTraceElement("a", "privateMethod", source, 10))
        }
        val local = NPatchSupportCodec.r8MapSource(localMap)
        assertEquals(localMap, local)
        assertNull(NPatchSupportCodec.r8MapSource("SourceFile"))
        assertNull(NPatchSupportCodec.r8MapSource("r8-map-id-short"))
        val wrapped = RuntimeException(trace(localMap)).apply { stackTrace = emptyArray() }
        val crash = NPatchSupportCodec.crash(wrapped, 5, local)
        assertTrue(crash.moduleFrame)
        assertTrue(crash.frames.isEmpty())
        val exported = NPatchSupportCodec.encode(NPatchSupportEvidence("AVAILABLE", listOf(crash))).toString()
        assertFalse(exported.contains(localMap))
        assertFalse(exported.contains("privateMethod"))
        assertFalse(NPatchSupportCodec.crash(trace(otherMap), 5, local).moduleFrame)
        assertFalse(NPatchSupportCodec.crash(trace(null), 5, null).moduleFrame)
        assertFalse(NPatchSupportCodec.crash(trace(localMap), 5, null).moduleFrame)
    }

    fun mediaExtractsOnlyEventsAndSafeFrameLocations() {
        val result = NPatchSupportCodec.media("""
            [time][process:1;thread:2][E/NPatchCrash] Uncaught exception in user-secret token=secret
            java.lang.IllegalStateException: secret
                at com.Bilibili_Innocent_Lab.xposedmodule.hook.HookEntry.test(secret.java:7)
            [time][process:1;thread:2][I/LSPosed] user https://private?token=secret
            [time][process:1;thread:2][I/Host] token=secret
        """.trimIndent())
        assertEquals(listOf("JAVA_CRASH", "com.Bilibili_Innocent_Lab.xposedmodule.hook.HookEntry.test:7", "FRAMEWORK_EVENT"), result)
        assertEquals(40, NPatchSupportCodec.media((1..250).joinToString("\n") { "[I/NPatch] event secret" }).size)
    }

    fun boundedRotationAndMalformedRecordsAreExplicit() {
        val directory = temporary.newFolder()
        val store = NPatchCrashStore(directory)
        assertEquals("EMPTY", store.read().crashState)
        repeat(5) { store.save(IllegalArgumentException("secret-$it")) }
        assertEquals(3, store.read().crashes.size)
        assertEquals(3, directory.listFiles()!!.size)
        assertTrue(directory.listFiles()!!.all { it.length() <= NPatchCrashStore.MAX_FILE_BYTES })
        java.io.File(directory, "crash-0.json").writeText("{}")
        assertEquals("INVALID", store.read().crashState)
    }

    fun failedPersistenceAlwaysDelegatesOriginalErrorAndThreadOnce() {
        val error = IllegalStateException("original")
        val current = Thread.currentThread()
        var delegated = 0
        var saved = 0
        val previous = Thread.UncaughtExceptionHandler { thread, throwable ->
            assertSame(current, thread); assertSame(error, throwable); delegated++
        }
        val inner = NPatchCrashHandler.chained({ saved++; error("disk failure") }, previous)
        val outer = NPatchCrashHandler.chained({ saved++; error("disk failure") }, inner)
        outer.uncaughtException(current, error)
        assertEquals(1, delegated)
        assertEquals(1, saved)
        outer.uncaughtException(current, error)
        assertEquals(2, delegated)
        assertEquals(2, saved)
    }

    fun attachmentProtocolRejectsTextShapesAndOversizedFrames() {
        val valid = NPatchSupportCodec.encode(NPatchSupportEvidence())
        assertThrows(Exception::class.java) { NPatchSupportCodec.decode(JSONObject(valid.toString()).put("token", "secret")) }
        assertThrows(Exception::class.java) { NPatchSupportCodec.decode(JSONObject(valid.toString()).put("schema", "1")) }
        assertThrows(Exception::class.java) { NPatchSupportCodec.encode(NPatchSupportEvidence(mediaState = "AVAILABLE", mediaLines = listOf("secret"))) }
        assertThrows(Exception::class.java) { NPatchSupportCodec.encode(NPatchSupportEvidence("AVAILABLE", listOf(NPatchCrashEvidence(1, "OTHER", false, listOf("x".repeat(181)))))) }
    }

    fun exitHistoryAllowsOnlyBoundedAllowlistedFieldsAndStaysBackwardCompatible() {
        // Default state stays byte-compatible with the legacy 5-key shape.
        val legacy = NPatchSupportCodec.encode(NPatchSupportEvidence())
        assertEquals(5, legacy.length())
        assertFalse(legacy.has("exitState"))
        assertFalse(legacy.has("exits"))
        val decodedLegacy = NPatchSupportCodec.decode(legacy)
        assertEquals("NOT_QUERIED", decodedLegacy.exitState)
        assertTrue(decodedLegacy.exits.isEmpty())

        assertEquals("CRASH_NATIVE", NPatchSupportCodec.exitReason(5))
        assertEquals("ANR", NPatchSupportCodec.exitReason(6))
        assertEquals("LOW_MEMORY", NPatchSupportCodec.exitReason(3))
        assertEquals("SIGNALED", NPatchSupportCodec.exitReason(2))
        assertEquals("UNKNOWN", NPatchSupportCodec.exitReason(99))

        val exits = listOf(
            NPatchExitEvidence(at = 1_700_000_000_000L, reason = "CRASH_NATIVE", status = 11, importance = 100, pssMb = 420, rssMb = 680),
            NPatchExitEvidence(at = 1_699_999_000_000L, reason = "LOW_MEMORY", status = 0, importance = 125, pssMb = 512, rssMb = 768)
        )
        val encoded = NPatchSupportCodec.encode(NPatchSupportEvidence(exitState = "AVAILABLE", exits = exits))
        assertEquals(7, encoded.length())
        assertEquals("AVAILABLE", encoded.getString("exitState"))
        val decoded = NPatchSupportCodec.decode(encoded)
        assertEquals("AVAILABLE", decoded.exitState)
        assertEquals(exits, decoded.exits)

        // Reject missing partner, extra/PII fields, invalid reasons, string-coerced numbers, and oversized counts.
        assertThrows(Exception::class.java) { NPatchSupportCodec.decode(JSONObject(legacy.toString()).put("exitState", "EMPTY")) }
        assertThrows(Exception::class.java) { NPatchSupportCodec.decode(JSONObject(encoded.toString()).put("description", "secret")) }
        assertThrows(Exception::class.java) {
            NPatchSupportCodec.decode(JSONObject(encoded.toString()).apply {
                getJSONArray("exits").getJSONObject(0).put("pid", 1234)
            })
        }
        assertThrows(Exception::class.java) {
            NPatchSupportCodec.decode(JSONObject(encoded.toString()).apply {
                getJSONArray("exits").getJSONObject(0).put("status", "11")
            })
        }
        assertThrows(Exception::class.java) {
            NPatchSupportCodec.encode(NPatchSupportEvidence(exitState = "AVAILABLE", exits = listOf(exits.first().copy(reason = "CUSTOM_LEAK"))))
        }
        assertThrows(Exception::class.java) {
            NPatchSupportCodec.encode(NPatchSupportEvidence(exitState = "AVAILABLE", exits = List(6) { exits.first() }))
        }
        assertThrows(Exception::class.java) {
            NPatchSupportCodec.encode(NPatchSupportEvidence(exitState = "EMPTY", exits = listOf(exits.first())))
        }
        assertThrows(Exception::class.java) {
            NPatchSupportCodec.encode(NPatchSupportEvidence(exitState = "AVAILABLE", exits = listOf(exits.first().copy(status = 257))))
        }

        // Allowlisted helper-process exit role round-trips cleanly while keeping CURRENT at legacy 6 keys.
        assertEquals("CURRENT", NPatchSupportCodec.exitProcessRole("tv.danmaku.bili", "tv.danmaku.bili", "tv.danmaku.bili"))
        assertEquals("IJK_SERVICE", NPatchSupportCodec.exitProcessRole("tv.danmaku.bili:ijkservice", "tv.danmaku.bili", "tv.danmaku.bili"))
        assertEquals("WEB", NPatchSupportCodec.exitProcessRole("tv.danmaku.bili:web", "tv.danmaku.bili", "tv.danmaku.bili"))
        assertEquals("DOWNLOAD", NPatchSupportCodec.exitProcessRole("tv.danmaku.bili:download", "tv.danmaku.bili", "tv.danmaku.bili"))
        assertEquals("OTHER", NPatchSupportCodec.exitProcessRole("tv.danmaku.bili:secret_custom", "tv.danmaku.bili", "tv.danmaku.bili"))

        val helperExit = exits.first().copy(role = "IJK_SERVICE")
        val helperEncoded = NPatchSupportCodec.encode(NPatchSupportEvidence(exitState = "AVAILABLE", exits = listOf(exits.first(), helperExit)))
        val rows = helperEncoded.getJSONArray("exits")
        assertEquals(6, rows.getJSONObject(0).length())
        assertEquals(7, rows.getJSONObject(1).length())
        assertEquals("IJK_SERVICE", rows.getJSONObject(1).getString("role"))
        assertEquals(listOf(exits.first(), helperExit), NPatchSupportCodec.decode(helperEncoded).exits)

        assertThrows(Exception::class.java) {
            NPatchSupportCodec.encode(NPatchSupportEvidence(exitState = "AVAILABLE", exits = listOf(exits.first().copy(role = "RAW_NAME"))))
        }
        assertThrows(Exception::class.java) {
            NPatchSupportCodec.decode(JSONObject(encoded.toString()).apply {
                getJSONArray("exits").getJSONObject(0).put("role", "CURRENT")
            })
        }
    }

    @org.junit.Test
    fun verifyAllCases() {
        fun runIsolated(block: (NPatchSupportEvidenceTest) -> Unit) {
            val s = NPatchSupportEvidenceTest()
            s.temporary.create()
            try {
                block(s)
            } finally {
                s.temporary.delete()
            }
        }
        runIsolated { s -> s.exceptionMessagesPathsAndUnknownStackOwnersNeverLeaveProcess() }
        runIsolated { s -> s.recognizesOnlyTheInstalledModuleMapAndKeepsShortFrameNamesPrivate() }
        runIsolated { s -> s.mediaExtractsOnlyEventsAndSafeFrameLocations() }
        runIsolated { s -> s.boundedRotationAndMalformedRecordsAreExplicit() }
        runIsolated { s -> s.failedPersistenceAlwaysDelegatesOriginalErrorAndThreadOnce() }
        runIsolated { s -> s.attachmentProtocolRejectsTextShapesAndOversizedFrames() }
        runIsolated { s -> s.exitHistoryAllowsOnlyBoundedAllowlistedFieldsAndStaysBackwardCompatible() }
    
        RemoteScopeFlowCases().verifyAllCases()
    }
}

private class RemoteScopeFlowCases {
    private val host = "tv.danmaku.bili"

    /** 复刻上游 `requestScope`：无确认、直接写入；`approve` 控制写入与回调。 */
    private class ScopeModel(
        initial: List<String> = emptyList(),
        var applies: Boolean = true,
        var callback: ScopeCallbackOutcome = ScopeCallbackOutcome.APPROVED
    ) : RemoteScopeChannel {
        val store = initial.toMutableList()
        var scopeReads = 0
        var requests = 0

        override fun scope(): List<String> {
            scopeReads++
            return store.toList()
        }

        override fun requestScope(packages: List<String>): ScopeCallbackOutcome {
            requests++
            if (applies) packages.forEach { if (it !in store) store += it }
            return callback
        }
    }

    fun `an already present scope is not requested again`() {
        val model = ScopeModel(listOf(host))
        assertEquals(ScopeRequestResult.AlreadyPresent, requestScopeFlow(model, listOf(host)) { true })
        assertEquals(0, model.requests)
    }

    fun `a missing scope is requested and confirmed by reading it back`() {
        val model = ScopeModel()
        assertEquals(ScopeRequestResult.Added, requestScopeFlow(model, listOf(host)) { true })
        assertEquals(1, model.requests)
        assertEquals(listOf(host), model.store)
    }

    fun `success does not depend on the callback arriving`() {
        val model = ScopeModel(callback = ScopeCallbackOutcome.NONE)
        assertEquals(ScopeRequestResult.Added, requestScopeFlow(model, listOf(host)) { true })
    }

    fun `an approved callback without a stored scope is not success`() {
        val model = ScopeModel(applies = false, callback = ScopeCallbackOutcome.APPROVED)
        assertEquals(ScopeRequestResult.Failure("scope_not_applied"), requestScopeFlow(model, listOf(host)) { true })
    }

    fun `a refusal from the framework is reported as such`() {
        val model = ScopeModel(applies = false, callback = ScopeCallbackOutcome.FAILED)
        assertEquals(ScopeRequestResult.Failure("scope_request_refused"), requestScopeFlow(model, listOf(host)) { true })
    }

    fun `a superseded intent never writes`() {
        val model = ScopeModel()
        assertNull(requestScopeFlow(model, listOf(host)) { false })
        assertEquals(0, model.requests)

        var calls = 0
        val late = ScopeModel()
        assertNull(requestScopeFlow(late, listOf(host)) { ++calls == 1 })
        assertEquals("read once, then stopped before the request", 0, late.requests)
    }

    fun `duplicate packages are collapsed and an empty request is rejected`() {
        val model = ScopeModel()
        assertEquals(ScopeRequestResult.Added, requestScopeFlow(model, listOf(host, host)) { true })
        assertEquals(listOf(host), model.store)
        assertThrows(IllegalArgumentException::class.java) { requestScopeFlow(ScopeModel(), emptyList()) { true } }
    }

    fun `other scope entries are left alone`() {
        val model = ScopeModel(listOf("com.example.other"))
        assertEquals(ScopeRequestResult.Added, requestScopeFlow(model, listOf(host)) { true })
        assertEquals(listOf("com.example.other", host), model.store)
    }

    fun verifyAllCases() {
        fun runIsolated(block: (RemoteScopeFlowCases) -> Unit) {
            val s = RemoteScopeFlowCases()
            block(s)
        }
        runIsolated { s -> s.`an already present scope is not requested again`() }
        runIsolated { s -> s.`a missing scope is requested and confirmed by reading it back`() }
        runIsolated { s -> s.`success does not depend on the callback arriving`() }
        runIsolated { s -> s.`an approved callback without a stored scope is not success`() }
        runIsolated { s -> s.`a refusal from the framework is reported as such`() }
        runIsolated { s -> s.`a superseded intent never writes`() }
        runIsolated { s -> s.`duplicate packages are collapsed and an empty request is rejected`() }
        runIsolated { s -> s.`other scope entries are left alone`() }
    }
}

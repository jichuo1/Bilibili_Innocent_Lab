// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.privacy

import com.Bilibili_Innocent_Lab.xposedmodule.hook.HookPointRegistry
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.FeatureRuntimeStage
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.HookEnvironment
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.PlayerPortTestRegistrar
import org.junit.Assert.*
import org.junit.Test

class IncognitoBroadcastConfigTest {
    private class KConfig {
        fun ff(key: String, fallback: Boolean): Boolean = key.isNotEmpty() && fallback
    }

    private interface ConfigContract { fun ff(key: String): Boolean? }
    private open class ConfigImpl : ConfigContract {
        override fun ff(key: String): Boolean? = key.isNotEmpty()
    }
    private class DerivedConfig : ConfigImpl()
    private class RuntimeHelper(val config: ConfigContract) { fun getCm(): ConfigContract = config }
    private class RpcEngine {
        fun createRpc(host: String, port: Int, proxy: String): Long = host.length + port.toLong() + proxy.length
    }

    private val names = IncognitoBroadcastConfig.Names(
        KConfig::class.java.name, RuntimeHelper::class.java.name, ConfigContract::class.java.name,
        RpcEngine::class.java.name, "fixture.Modern", "fixture.Legacy")

    private inner class Harness(
        stack: () -> Array<StackTraceElement> = { emptyArray() },
        failStatus: Boolean = false
    ) {
        val registrar = PlayerPortTestRegistrar()
        val statuses = mutableMapOf<String, String>()
        val stages = mutableListOf<FeatureRuntimeStage>()
        val loader = javaClass.classLoader!!
        val env = HookEnvironment("tv.danmaku.bili", loader, HookPointRegistry(loader), registrar,
            { _, _ -> }, { _, _ -> }, { key, value ->
                if (failStatus) error("diagnostic unavailable")
                statuses[key] = value
            }, runtimeEvidence = { _, stage, _ -> stages += stage })
        init { assertEquals(3, requireNotNull(IncognitoBroadcastConfig(names, stack).prepare(env)).invoke()) }

        fun kmp(key: String, fallback: Boolean = true): Any? = registrar.invoke("incognito.broadcast.kmp",
            KConfig(), arrayOf(key, fallback)) { fallback }

        fun provide(target: ConfigContract): Any? = registrar.invoke("incognito.broadcast.get_cm", RuntimeHelper(target)) { target }
        fun java(key: String): Any? = registrar.invoke("incognito.broadcast.java.${ConfigImpl::class.java.name}",
            ConfigImpl(), arrayOf(key)) { true }
    }

    fun onlyBroadcastSwitchesAreDisabledAndOtherConfigIsUntouched() {
        val h = Harness()
        assertEquals(false, h.kmp("grpc_broadcast_enable"))
        assertEquals(false, h.kmp("grpc_stream_biz_enabled"))
        assertEquals(false, h.kmp("grpc_stream_biz_room_enabled"))
        assertEquals(true, h.kmp("grpc_broadcast_enable_extra"))
        assertEquals(true, h.kmp("GRPC_BROADCAST_ENABLE"))
        assertEquals(false, h.kmp("unrelated", false))
        assertEquals("disabled", h.statuses["incognito_broadcast_kmp_global"])
        assertEquals("disabled", h.statuses["incognito_broadcast_kmp_business"])
        assertEquals("disabled", h.statuses["incognito_broadcast_kmp_room"])
    }

    fun concreteJavaConfigIsHookedBeforeTheCallerUsesTheUnchangedObject() {
        val h = Harness()
        val config = DerivedConfig()
        assertSame(config, h.provide(config))
        assertSame(config, h.provide(config))
        val id = "incognito.broadcast.java.${ConfigImpl::class.java.name}"
        assertEquals(1, h.registrar.registrationAttempts.count { it.first == id })
        assertEquals(false, h.java("grpc_broadcast_enable"))
        assertEquals(false, h.java("grpc_stream_biz_enabled"))
        assertEquals(false, h.java("grpc_stream_biz_room_enabled"))
        assertEquals(true, h.java("other_feature"))
        assertEquals("installed", h.statuses["incognito_broadcast_java_hook"])
        assertEquals("disabled", h.statuses["incognito_broadcast_java_global"])
    }

    fun failedDynamicRegistrationPreservesTheHostResultAndCanBeRetried() {
        val h = Harness()
        val config = DerivedConfig()
        val id = "incognito.broadcast.java.${ConfigImpl::class.java.name}"
        h.registrar.failId = id
        assertSame(config, h.provide(config))
        assertTrue(FeatureRuntimeStage.ERROR in h.stages)
        assertFalse(h.registrar.hooks.containsKey(id))
        h.registrar.failId = null
        assertSame(config, h.provide(config))
        assertEquals(false, h.java("grpc_broadcast_enable"))
        assertEquals(2, h.registrar.registrationAttempts.count { it.first == id })
    }

    fun diagnosticsCannotRestoreTheOriginalConfigValue() {
        val h = Harness(failStatus = true)
        assertEquals(false, h.kmp("grpc_broadcast_enable"))
        h.provide(ConfigImpl())
        assertEquals(false, h.java("grpc_stream_biz_room_enabled"))
    }

    fun observedBroadcastIsReportedWithoutChangingTheNativeCall() {
        val h = Harness(stack = { arrayOf(StackTraceElement("fixture.Modern", "invokeSuspend", "Host.kt", 1)) })
        var calls = 0
        val result = h.registrar.invoke("incognito.broadcast.observe", RpcEngine(), arrayOf("host", 443, "proxy")) {
            calls++
            17L
        }
        assertEquals(17L, result)
        assertEquals(1, calls)
        assertEquals("observed", h.statuses["incognito_broadcast_tunnel_attempt"])
        h.registrar.invoke("incognito.broadcast.observe", RpcEngine(), arrayOf("host", 443, "proxy")) { 18L }
        assertEquals(1, h.stages.count { it == FeatureRuntimeStage.ERROR })
    }

    fun unrelatedNativeCallDoesNotRaiseABroadcastAlarm() {
        val h = Harness(stack = { arrayOf(StackTraceElement("other.Caller", "invokeSuspend", "Host.kt", 1)) })
        assertEquals(17L, h.registrar.invoke("incognito.broadcast.observe", RpcEngine(), arrayOf("host", 443, "proxy")) { 17L })
        assertFalse(h.statuses.containsKey("incognito_broadcast_tunnel_attempt"))
        assertFalse(FeatureRuntimeStage.ERROR in h.stages)
    }

    fun unknownHostStructureRegistersNothing() {
        val h = Harness()
        val fresh = PlayerPortTestRegistrar()
        val env = h.env.copy(registrar = fresh)
        assertNull(IncognitoBroadcastConfig(names.copy(runtimeHelper = "missing.Host")).prepare(env))
        assertTrue(fresh.hooks.isEmpty())
    }

    fun defaultNamesMatchesCreateTunnelVariantsAndObfuscatedStreamFramesAndPrimitiveFf() {
        assertTrue(
            IncognitoBroadcastConfig.isBroadcastCall(
                arrayOf(
                    StackTraceElement(
                        "kntr.base.moss.ignet.impl.stream.tunnel.Tunnel_androidKt\$createTunnel\$9",
                        "invokeSuspend",
                        "Tunnel.android.kt",
                        1
                    )
                )
            )
        )
        assertTrue(
            IncognitoBroadcastConfig.isBroadcastCall(
                arrayOf(StackTraceElement("kntr.base.moss.ignet.impl.stream.p\$1", "a", "p.kt", 1))
            )
        )
        assertFalse(
            IncognitoBroadcastConfig.isBroadcastCall(
                arrayOf(
                    StackTraceElement(
                        "kntr.base.moss.ignet.impl.stream.tunnel.Tunnel_androidKt\$createTunnel\$9",
                        "invokeSuspend",
                        "Tunnel.android.kt",
                        1
                    )
                ),
                names
            )
        )

        class PrimitiveConfig : ConfigContract {
            override fun ff(key: String): Boolean = key.isNotEmpty()
        }
        val h = Harness()
        val primitive = PrimitiveConfig()
        assertSame(primitive, h.provide(primitive))
        assertEquals(false, h.registrar.invoke("incognito.broadcast.java.${PrimitiveConfig::class.java.name}",
            primitive, arrayOf("grpc_broadcast_enable")) { true })
    }

    fun repeatedUnrelatedNativeCallsThrottleStackInspection() {
        var stackChecks = 0
        val h = Harness(stack = {
            stackChecks++
            arrayOf(StackTraceElement("other.Caller", "invokeSuspend", "Host.kt", 1))
        })
        repeat(20) {
            assertEquals(
                17L,
                h.registrar.invoke("incognito.broadcast.observe", RpcEngine(), arrayOf("host", 443, "proxy")) { 17L }
            )
        }
        assertEquals(IncognitoBroadcastConfig.UNTHROTTLED_STACK_CHECKS, stackChecks)
        assertFalse(h.statuses.containsKey("incognito_broadcast_tunnel_attempt"))
        assertFalse(FeatureRuntimeStage.ERROR in h.stages)
    }

    fun revocableGateStopsBlockingImmediatelyWhenPreflightFails() {
        var gate = true
        val registrar = PlayerPortTestRegistrar()
        val loader = javaClass.classLoader!!
        val env = HookEnvironment("tv.danmaku.bili", loader, HookPointRegistry(loader), registrar,
            { _, _ -> }, { _, _ -> }, { _, _ -> })
        assertEquals(3, requireNotNull(IncognitoBroadcastConfig(names, enabled = { gate }).prepare(env)).invoke())
        assertEquals(false, registrar.invoke("incognito.broadcast.kmp", KConfig(), arrayOf("grpc_broadcast_enable", true)) { true })
        // Preflight failed -> gate disarmed: host broadcast switches immediately return original value.
        gate = false
        assertEquals(true, registrar.invoke("incognito.broadcast.kmp", KConfig(), arrayOf("grpc_broadcast_enable", true)) { true })
        val cfg = DerivedConfig()
        assertSame(cfg, registrar.invoke("incognito.broadcast.get_cm", RuntimeHelper(cfg)) { cfg })
        assertFalse(registrar.hooks.containsKey("incognito.broadcast.java.${ConfigImpl::class.java.name}"))
    }

    @org.junit.Test
    fun verifyAllCases() {
        fun runIsolated(block: (IncognitoBroadcastConfigTest) -> Unit) {
            val s = IncognitoBroadcastConfigTest()
            block(s)
        }
        runIsolated { s -> s.onlyBroadcastSwitchesAreDisabledAndOtherConfigIsUntouched() }
        runIsolated { s -> s.concreteJavaConfigIsHookedBeforeTheCallerUsesTheUnchangedObject() }
        runIsolated { s -> s.failedDynamicRegistrationPreservesTheHostResultAndCanBeRetried() }
        runIsolated { s -> s.diagnosticsCannotRestoreTheOriginalConfigValue() }
        runIsolated { s -> s.observedBroadcastIsReportedWithoutChangingTheNativeCall() }
        runIsolated { s -> s.unrelatedNativeCallDoesNotRaiseABroadcastAlarm() }
        runIsolated { s -> s.unknownHostStructureRegistersNothing() }
        runIsolated { s -> s.defaultNamesMatchesCreateTunnelVariantsAndObfuscatedStreamFramesAndPrimitiveFf() }
        runIsolated { s -> s.repeatedUnrelatedNativeCallsThrottleStackInspection() }
        runIsolated { s -> s.revocableGateStopsBlockingImmediatelyWhenPreflightFails() }
    }
}

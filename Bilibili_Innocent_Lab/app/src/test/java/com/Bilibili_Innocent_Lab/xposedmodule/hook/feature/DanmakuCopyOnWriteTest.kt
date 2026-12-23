// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature

import com.Bilibili_Innocent_Lab.xposedmodule.hook.HookPointRegistry
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.KmpGrpcWireAdapter
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.danmakuwire.DanmakuWireTest
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.danmakuwire.WireColorful
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.danmakuwire.WireElem
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.danmakuwire.WireReply
import com.Bilibili_Innocent_Lab.xposedmodule.testsupport.TestRenamingClassLoader
import com.bapis.bilibili.community.service.dm.v1.*
import com.bilab.plugin.api.spi.DanmakuBatchFilter
import com.bilab.plugin.api.spi.DanmakuBatchView
import kmpfixture.modern.Descriptor
import kmpfixture.modern.GrpcEngine
import kmpfixture.modern.Handler
import kmpfixture.modern.KMossException
import kmpfixture.modern.Service
import kotlinx.serialization.SerializationStrategy
import org.junit.Assert.*
import org.junit.Test

class DanmakuCopyOnWriteTest {
    private val errors = mutableListOf<String>()
    private val stages = mutableListOf<FeatureRuntimeStage>()
    private fun purify(reply: DmSegMobileReply, installer: DanmakuPurifyFeatureInstaller = DanmakuPurifyFeatureInstaller(true, 5, true)): DmSegMobileReply {
        val environment = HookEnvironment("tv.danmaku.bili", javaClass.classLoader,
            HookPointRegistry(javaClass.classLoader), TestHookRegistrar,
            { _, _ -> }, { key, _ -> errors += key }, { _, _ -> },
            runtimeEvidence = { _, stage, _ -> stages += stage })
        val resolve = installer.javaClass.declaredMethods.single { it.name == "resolveMembers" }.apply { isAccessible = true }
        val members = resolve.invoke(installer, javaClass.classLoader, DmSegMobileReply::class.java)
        assertNotNull(members)
        return installer.javaClass.declaredMethods.single { it.name == "purify" }.apply { isAccessible = true }
            .invoke(installer, environment, reply, members, DmSegMobileReply.getDefaultInstance()) as DmSegMobileReply
    }

    fun liveRulesChangeTheSameInstallerWithoutMutatingSourceMessages() {
        var rules = com.Bilibili_Innocent_Lab.xposedmodule.hook.config.LiveDanmakuRules(1, false)
        val installer = DanmakuPurifyFeatureInstaller(true, 5, true, liveRules = { rules })
        val original = DmSegMobileReply(listOf(DanmakuElem(2, colorful = 60001), DanmakuElem(9, colorful = 60001)), listOf(DmColorful(60001)))
        assertSame(original, purify(original, installer))
        rules = rules.copy(minimum = 8, colorful = true)
        val updated = purify(original, installer)
        assertEquals(1, updated.elems.size); assertEquals(0, updated.elems.single().getColorfulValue())
        assertTrue(updated.colorful.isEmpty()); assertEquals(2, original.elems.size)
        rules = rules.copy(minimum = 1, colorful = false)
        assertSame(original, purify(original, installer))
    }

    fun `failure at either list or build retains original message and both lists`() {
        for (failure in listOf("elems", "colorful", "build")) {
            stages.clear(); errors.clear()
            val original = DmSegMobileReply(listOf(DanmakuElem(1), DanmakuElem(10)), listOf(DmColorful(60001), DmColorful(0)), failAt = failure)
            assertSame(original, purify(original))
            assertEquals(2, original.elems.size); assertEquals(2, original.colorful.size)
            assertTrue(FeatureRuntimeStage.ERROR in stages)
            assertFalse(FeatureRuntimeStage.APPLIED in stages)
        }
    }

    fun `successful filtering replaces reply without modifying source or unrelated fields`() {
        val kept = DanmakuElem(10)
        val original = DmSegMobileReply(listOf(DanmakuElem(1), kept), listOf(DmColorful(60001), DmColorful(0)))
        val updated = purify(original)
        assertNotSame(original, updated); assertSame(original.unrelated, updated.unrelated)
        assertEquals(listOf(kept), updated.elems); assertEquals(1, updated.colorful.size)
        assertEquals(2, original.elems.size); assertEquals(2, original.colorful.size)
        assertTrue(FeatureRuntimeStage.APPLIED in stages)
    }

    /**
     * 删了会员渐变样式定义，引用它的弹幕必须同时改回普通色。
     * 弹幕分段整包交给原生引擎（libchronos）解析，不能留"条目引用一个已不存在的样式"。
     */
    fun `removing the vip gradient style also neutralizes the danmaku that reference it`() {
        val gradient = DanmakuElem(10, colorful = 60001)
        val plain = DanmakuElem(10, colorful = 0)
        val original = DmSegMobileReply(listOf(gradient, plain), listOf(DmColorful(60001), DmColorful(0)))
        val updated = purify(original)
        assertEquals(listOf(0, 0), updated.elems.map { it.getColorfulValue() })
        assertSame(plain, updated.elems[1])
        assertEquals(listOf(0), updated.colorful.map { it.getTypeValue() })
        // 源消息不被改动。
        assertEquals(60001, original.elems[0].getColorfulValue())
    }

    /** 权重过滤与改色在同一份列表上叠加：先删低权重，再给保留下来的渐变弹幕改色。 */
    fun `weight filtering and colour neutralization compose on the same list`() {
        val original = DmSegMobileReply(
            listOf(DanmakuElem(1, colorful = 60001), DanmakuElem(10, colorful = 60001)),
            listOf(DmColorful(60001))
        )
        val updated = purify(original)
        assertEquals(1, updated.elems.size)
        assertEquals(0, updated.elems.single().getColorfulValue())
        assertTrue(updated.colorful.isEmpty())
    }

    fun `no matching rule and absent weight preserve identity and do not report an error`() {
        val original = DmSegMobileReply(listOf(DanmakuElem(0)), listOf(DmColorful(0)))
        assertSame(original, purify(original)); assertTrue(errors.isEmpty())
        assertFalse(FeatureRuntimeStage.ERROR in stages)
        assertSame(DmSegMobileReply.getDefaultInstance(), purify(DmSegMobileReply.getDefaultInstance()))
    }

    fun wireFastPathFollowsLiveRulesWithoutSnapshotLeakage() {
        var rules = com.Bilibili_Innocent_Lab.xposedmodule.hook.config.LiveDanmakuRules(null, false)
        val installer = DanmakuPurifyFeatureInstaller(true, 5, true, liveRules = { rules })
        val environment = HookEnvironment("tv.danmaku.bili", javaClass.classLoader,
            HookPointRegistry(javaClass.classLoader), TestHookRegistrar,
            { _, _ -> }, { key, _ -> errors += key }, { _, _ -> },
            runtimeEvidence = { _, stage, _ -> stages += stage })
        val resolve = installer.javaClass.declaredMethods.single { it.name == "resolveMembers" }.apply { isAccessible = true }
        val members = resolve.invoke(installer, javaClass.classLoader, WireReply::class.java)
        assertNotNull(members)
        val purifyMethod = installer.javaClass.declaredMethods.single { it.name == "purify" }.apply { isAccessible = true }

        val original = WireReply(
            elems = listOf(WireElem(2, 60001, "low"), WireElem(9, 60001, "high")),
            colorfulSrc = listOf(WireColorful(60001), WireColorful(0)),
            flags = 42L
        )
        // Both minimum=null and colorful=false -> wire fast path must return original immediately.
        assertSame(original, purifyMethod.invoke(installer, environment, original, members, WireReply.getDefaultInstance()))

        rules = com.Bilibili_Innocent_Lab.xposedmodule.hook.config.LiveDanmakuRules(8, true)
        val filtered = purifyMethod.invoke(installer, environment, original, members, WireReply.getDefaultInstance()) as WireReply
        assertEquals(1, filtered.elems.size)
        assertEquals(9, filtered.elems.single().weight)
        assertEquals(0, filtered.elems.single().colorful)
        assertEquals(listOf<Int?>(0), filtered.colorfulSrc.map { it.type })
        assertEquals(42L, filtered.flags)

        rules = com.Bilibili_Innocent_Lab.xposedmodule.hook.config.LiveDanmakuRules(null, true)
        val recoloredOnly = purifyMethod.invoke(installer, environment, original, members, WireReply.getDefaultInstance()) as WireReply
        assertEquals(2, recoloredOnly.elems.size)
        assertEquals(listOf<Int?>(0, 0), recoloredOnly.elems.map { it.colorful })
    }

    private object WireDummyStrategy : SerializationStrategy<Any>

    private class WireStrippedDescriptor(
        pkg: String,
        svc: String,
        mtd: String
    ) : Descriptor(pkg, svc, mtd, Any::class, WireDummyStrategy) {
        override fun toString(): String = "kmp.Descriptor@${Integer.toHexString(System.identityHashCode(this))}"
    }

    fun `wire-first cleans danmaku payload without Java DMMoss`() {
        val dmReg = PlayerPortTestRegistrar()
        val dmLoader = object : ClassLoader(javaClass.classLoader) {
            override fun loadClass(name: String, resolve: Boolean): Class<*> =
                if (name == "com.bapis.bilibili.community.service.dm.v1.DMMoss") throw ClassNotFoundException(name)
                else super.loadClass(name, resolve)
        }
        val wireMethod = GrpcEngine::class.java.getDeclaredMethod(
            "a",
            Service::class.java,
            Descriptor::class.java,
            ByteArray::class.java,
            Handler::class.java,
            Any::class.java
        )
        val dmRes = DanmakuPurifyFeatureInstaller(
            weightFilterEnabled = true,
            minimumWeight = 5,
            removeVipColorful = false,
            kmpGrpcWireEngine = KmpGrpcWireAdapter.point(wireMethod)
        ).install(HookEnvironment(
            processName = "tv.danmaku.bili",
            classLoader = dmLoader,
            hookPoints = HookPointRegistry(dmLoader),
            registrar = dmReg,
            logInfo = { _, _ -> },
            logError = { _, _ -> },
            reportStatus = { _, _ -> }
        ))
        assertEquals(FeatureInstallResult.Installed(3, complete = true), dmRes)
        var received: ByteArray? = null
        val handler = object : Handler {
            override fun onNext(bytes: ByteArray?) { received = bytes }
            override fun onCompleted() = Unit
            override fun onError(error: KMossException) = Unit
        }
        val dmPayload = DmSegMobileReply(elems = listOf(DanmakuElem(2), DanmakuElem(8)))
        val descriptor = WireStrippedDescriptor("bilibili.community.service.dm.v1", "DM", "DmSegMobile")
        dmReg.invoke("kmp.grpc.wire.channel", GrpcEngine(emptyList()), arrayOf(Service("host"), descriptor, ByteArray(0), handler, null)) { passed ->
            (passed[3] as Handler).onNext(dmPayload.toByteArray())
            null
        }
        assertEquals(listOf(8), DmSegMobileReply.parseFrom(requireNotNull(received)).getElemsList().map { it.getWeight() })
    }

    class DummyKConfigTemplate

    fun `plugin recolor zero preserves plain danmaku bytes and applicable wire engine defers cleanly`() {
        var observedColors: List<Int> = emptyList()
        val filter = object : DanmakuBatchFilter {
            override fun filterBatch(view: DanmakuBatchView, actionsOut: ByteArray, colorsOut: IntArray): Boolean {
                observedColors = (0 until view.count).map { view.colorAt(it) }
                for (i in 0 until view.count) {
                    actionsOut[i] = DanmakuBatchFilter.ACTION_RECOLOR
                    colorsOut[i] = 0
                }
                return view.count > 0
            }
        }
        val wireReg = PlayerPortTestRegistrar()
        val wireMethod = GrpcEngine::class.java.getDeclaredMethod(
            "a",
            Service::class.java,
            Descriptor::class.java,
            ByteArray::class.java,
            Handler::class.java,
            Any::class.java
        )
        stages.clear()
        val wireEnv = HookEnvironment(
            processName = "tv.danmaku.bili",
            classLoader = javaClass.classLoader,
            hookPoints = HookPointRegistry(javaClass.classLoader),
            registrar = wireReg,
            logInfo = { _, _ -> },
            logError = { key, _ -> errors += key },
            reportStatus = { _, _ -> },
            runtimeEvidence = { _, stage, _ -> stages += stage }
        )
        DanmakuPurifyFeatureInstaller(
            weightFilterEnabled = false,
            minimumWeight = 5,
            removeVipColorful = false,
            kmpGrpcWireEngine = KmpGrpcWireAdapter.point(wireMethod),
            pluginBatchFilters = { listOf(filter) },
            pluginFiltersEnabled = true
        ).install(wireEnv)

        var outBytes: ByteArray? = null
        val handler = object : Handler {
            override fun onNext(bytes: ByteArray?) { outBytes = bytes }
            override fun onCompleted() = Unit
            override fun onError(error: KMossException) = Unit
        }
        val plainBytes = DmSegMobileReply(listOf(DanmakuElem(8, colorful = 0))).toByteArray()
        val descriptor = WireStrippedDescriptor("bilibili.community.service.dm.v1", "DM", "DmSegMobile")
        wireReg.invoke("kmp.grpc.wire.channel", GrpcEngine(emptyList()), arrayOf(Service("host"), descriptor, ByteArray(0), handler, null)) { passed ->
            (passed[3] as Handler).onNext(plainBytes)
            null
        }
        assertSame(plainBytes, outBytes)
        assertFalse(FeatureRuntimeStage.APPLIED in stages)
        assertEquals(listOf(0), observedColors)

        // With no DMMoss and no immediate wire surface, KmpGrpcWireAdapter.applicable registers deferred hooks.
        val deferredReg = PlayerPortTestRegistrar()
        val statuses = mutableMapOf<String, String>()
        val deferredLoader = TestRenamingClassLoader(
            parent = requireNotNull(javaClass.classLoader),
            templates = mapOf("kntr.base.config.KConfig" to DummyKConfigTemplate::class.java),
            hiddenNames = setOf(
                "com.bapis.bilibili.community.service.dm.v1.DMMoss",
                KmpGrpcWireAdapter.ENGINE,
                KmpGrpcWireAdapter.INTERCEPTOR,
                KmpGrpcWireAdapter.REPLY_MOSS
            )
        )
        val deferredRes = DanmakuPurifyFeatureInstaller(
            weightFilterEnabled = true,
            minimumWeight = 5,
            removeVipColorful = false,
            kmpGrpcWireEngine = null
        ).install(
            HookEnvironment(
                processName = "tv.danmaku.bili",
                classLoader = deferredLoader,
                hookPoints = HookPointRegistry(deferredLoader),
                registrar = deferredReg,
                logInfo = { _, _ -> },
                logError = { _, _ -> },
                reportStatus = { k, v -> statuses[k] = v }
            )
        )
        assertEquals(FeatureInstallResult.Installed(3, complete = true), deferredRes)
        assertEquals("deferred", statuses["danmaku_purify_status"])
    }

    @org.junit.Test
    fun verifyAllCases() {
        fun runIsolated(block: (DanmakuCopyOnWriteTest) -> Unit) {
            val s = DanmakuCopyOnWriteTest()
            block(s)
        }
        runIsolated { s -> s.liveRulesChangeTheSameInstallerWithoutMutatingSourceMessages() }
        runIsolated { s -> s.`failure at either list or build retains original message and both lists`() }
        runIsolated { s -> s.`successful filtering replaces reply without modifying source or unrelated fields`() }
        runIsolated { s -> s.`removing the vip gradient style also neutralizes the danmaku that reference it`() }
        runIsolated { s -> s.`weight filtering and colour neutralization compose on the same list`() }
        runIsolated { s -> s.`no matching rule and absent weight preserve identity and do not report an error`() }
        runIsolated { s -> s.wireFastPathFollowsLiveRulesWithoutSnapshotLeakage() }
        runIsolated { s -> s.`wire-first cleans danmaku payload without Java DMMoss`() }
        runIsolated { s -> s.`plugin recolor zero preserves plain danmaku bytes and applicable wire engine defers cleanly`() }
    }
}

// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature

import FlatWave1EndPageMerger
import FlatWave1EndPageService
import com.Bilibili_Innocent_Lab.xposedmodule.hook.HookPointRegistry
import com.Bilibili_Innocent_Lab.xposedmodule.hook.VersionAdapter
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.KmpGrpcWireAdapter
import kmpfixture.modern.Descriptor
import kmpfixture.modern.GrpcEngine
import kmpfixture.modern.Handler as KmpWireHandler
import kmpfixture.modern.KMossException
import kmpfixture.modern.Service as KmpWireService
import kotlinx.serialization.SerializationStrategy
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream

class PlayerEndPageRecommendTest {
    class Request
    interface Handler { fun onNext(value: Reply); fun onCompleted(); fun onError(error: Throwable) }
    class Moss {
        fun executeViewEndPage(request: Request): Reply = Reply(emptyList())
        fun viewEndPage(request: Request, handler: Handler) = Unit
    }
    class Service {
        fun merge(cards: List<String>): List<String> = cards
    }
    class RenderService {
        fun render(cards: List<String>, container: Any, tag: String): List<String> = cards
    }
    class AmbiguousService {
        fun one(cards: List<String>): List<String> = cards
        fun two(cards: List<String>): List<String> = cards
    }
    class Reply(val cards: List<String>, val other: String = "keep") {
        fun getRelatesList(): List<String> = if (mask?.invoke() == true) emptyList() else cards
        fun getRelatesCount(): Int = if (mask?.invoke() == true) 0 else cards.size
        class OpaqueFactory(private val original: Reply) {
            private var cards=original.cards
            fun clearRelates(): OpaqueFactory { if (!broken) cards=emptyList();return this }
            fun build() = Reply(cards,original.other)
        }
        companion object {
            var broken=false
            var mask:(()->Boolean)?=null
            var factoryCalls=0
            private val default=Reply(emptyList())
            @JvmStatic fun getDefaultInstance()=default
            @JvmStatic fun newBuilder(value: Reply): OpaqueFactory { factoryCalls++;return OpaqueFactory(value) }
        }
    }
    class ReadOnlyReply {
        fun getRelatesList(): List<String> = listOf("card")
        fun getRelatesCount(): Int = 1
    }
    class WrongReply { fun getRelatesList()="wrong";fun getRelatesCount()=1L }
    private val loader=javaClass.classLoader!!
    private val id=PlayerEndPageRecommendFeatureInstaller.ID
    private fun access()=PlayerEndPageRecommendLocator.resolve(Reply::class.java,Moss::class.java,Request::class.java,Handler::class.java,Service::class.java)
    private fun environment(registrar: PlayerPortTestRegistrar, events:MutableList<FeatureRuntimeStage> = mutableListOf()) =
        HookEnvironment("tv.danmaku.bili",loader,HookPointRegistry(loader),registrar,{_,_->},{_,_->},{_,_->},
            runtimeEvidence={feature,stage,_->assertEquals(id,feature);events+=stage})
    fun reset() { Reply.broken=false;Reply.mask=null;Reply.factoryCalls=0 }

    fun `copy only removes end page cards and preserves the original and unrelated fields`() {
        val policy=PlayerEndPageRecommendPolicy(access())
        for (cards in listOf(listOf("one"),listOf("one","two"))) {
            val original=Reply(cards,"unrelated replay metadata")
            val cleaned=policy.clean(original)!!
            assertNotSame(original,cleaned.reply);assertEquals(cards,original.cards)
            assertEquals(cards.size,cleaned.removed)
            val copy=cleaned.reply as Reply
            assertTrue(copy.cards.isEmpty());assertEquals(original.other,copy.other)
            val calls=Reply.factoryCalls;assertNull(policy.clean(copy));assertEquals(calls,Reply.factoryCalls)
        }
    }
    fun `null empty default and different replies do not copy`() {
        val policy=PlayerEndPageRecommendPolicy(access())
        listOf(null,Reply(emptyList()),Reply.getDefaultInstance(),"different reply").forEach { assertNull(policy.clean(it)) }
        assertEquals(0,Reply.factoryCalls)
    }
    fun `getter fallback cannot hide cards or fake successful raw readback inside the primary cleaner`() {
        val getterPolicy=PlayerEndPageRecommendPolicy(access())
        val policy=PlayerEndPageRecommendPolicy(access())
        // 已安装 getter 与后来补装的 wire 不能各持一套原始读取标记。
        Reply.mask={ !getterPolicy.transformingResponse }
        val original=Reply(listOf("card"));assertEquals(0,original.getRelatesCount())
        assertEquals(1,policy.clean(original)!!.removed)
        Reply.broken=true
        assertThrows(IllegalStateException::class.java) { policy.clean(original) }
        assertFalse(policy.transformingResponse);assertEquals(listOf("card"),original.cards)
    }
    fun `nested and failed reads always restore the original-read guard`() {
        val policy=PlayerEndPageRecommendPolicy(access())
        assertThrows(IllegalStateException::class.java) {
            policy.withOriginalReads { policy.withOriginalReads { assertTrue(policy.transformingResponse) };error("failure") }
        }
        assertFalse(policy.transformingResponse)
    }
    fun `actual sync callback replaces only successful populated responses`() {
        val registrar=PlayerPortTestRegistrar();val events=mutableListOf<FeatureRuntimeStage>()
        assertEquals(FeatureInstallResult.Installed(5),PlayerEndPageRecommendFeatureInstaller(true){access()}.install(environment(registrar,events)))
        events.clear();val original=Reply(listOf("card"))
        val copy=registrar.invoke("$id.sync",Moss(),arrayOf(Request())) { original } as Reply
        assertTrue(copy.cards.isEmpty());assertEquals(1,original.cards.size)
        assertEquals(listOf(FeatureRuntimeStage.OBSERVED,FeatureRuntimeStage.APPLIED),events)
        events.clear();val failure=IllegalArgumentException("host error")
        assertSame(failure,assertThrows(IllegalArgumentException::class.java) { registrar.invoke("$id.sync") {throw failure} })
        assertTrue(events.isEmpty())
        Reply.broken=true;events.clear()
        assertSame(original,registrar.invoke("$id.sync") {original});assertFalse(FeatureRuntimeStage.APPLIED in events)
        assertTrue(FeatureRuntimeStage.ERROR in events)
    }
    fun `merged service output is cleared after detail and endpoint lists are combined`() {
        val registrar=PlayerPortTestRegistrar();val events=mutableListOf<FeatureRuntimeStage>()
        PlayerEndPageRecommendFeatureInstaller(true){access()}.install(environment(registrar,events))
        events.clear()
        val original=listOf("detail-card")
        val filtered=registrar.invoke("$id.merged-list",Service(),arrayOf(original)) { original } as List<*>
        assertTrue(filtered.isEmpty())
        assertEquals(listOf(FeatureRuntimeStage.OBSERVED,FeatureRuntimeStage.APPLIED),events)
    }
    fun `912 plus merger in the service package is the merged list unit`() {
        // 9.12.0+：service 只剩 d()/e(String)，合并搬到同包混淆类 d#a(List, List)。
        val access=PlayerEndPageRecommendLocator.resolve(Reply::class.java,null,null,null,
            endpagefixture.UGCEndPageRelatedRecommendService::class.java)
        assertEquals("endpagefixture.d",access.mergedList!!.declaringClass.name)
        assertEquals("a",access.mergedList!!.name)
        val registrar=PlayerPortTestRegistrar();val events=mutableListOf<FeatureRuntimeStage>()
        PlayerEndPageRecommendFeatureInstaller(true){access}.install(environment(registrar,events))
        events.clear()
        val merged=listOf("detail-card","end-card")
        val filtered=registrar.invoke("$id.merged-list",endpagefixture.d(),arrayOf(listOf("detail-card"),listOf("end-card"))) { merged } as List<*>
        assertTrue(filtered.isEmpty())
        assertEquals(listOf(FeatureRuntimeStage.OBSERVED,FeatureRuntimeStage.APPLIED),events)
    }
    fun `old rendered service output is treated as the merged list coverage unit`() {
        val access=PlayerEndPageRecommendLocator.resolve(Reply::class.java,null,null,null,RenderService::class.java)
        assertEquals("render",access.mergedList!!.name)
        val registrar=PlayerPortTestRegistrar();val events=mutableListOf<FeatureRuntimeStage>()
        PlayerEndPageRecommendFeatureInstaller(true){access}.install(environment(registrar,events))
        events.clear()
        val original=listOf("rendered-card")
        val filtered=registrar.invoke("$id.merged-list",RenderService(),arrayOf(original)) { original } as List<*>
        assertTrue(filtered.isEmpty())
        assertEquals(listOf(FeatureRuntimeStage.OBSERVED,FeatureRuntimeStage.APPLIED),events)
    }
    fun `async proxy transforms onNext and preserves host completion and exceptions`() {
        val registrar=PlayerPortTestRegistrar();PlayerEndPageRecommendFeatureInstaller(true){access()}.install(environment(registrar))
        var received:Reply?=null;var completed=0;val failure=IllegalStateException("delegate error")
        val delegate=object:Handler {
            override fun onNext(value:Reply){received=value}
            override fun onCompleted(){completed++}
            override fun onError(error:Throwable){throw error}
        }
        val original=Reply(listOf("card"))
        registrar.invoke("$id.async",Moss(),arrayOf(Request(),delegate)) { args ->
            val proxy=args[1] as Handler;assertNotSame(delegate,proxy)
            proxy.onNext(original);proxy.onCompleted()
            assertSame(failure,assertThrows(IllegalStateException::class.java) {proxy.onError(failure)})
            null
        }
        assertTrue(received!!.cards.isEmpty());assertEquals(1,completed);assertEquals(1,original.cards.size)
    }
    fun `getter fallbacks do not repeat applied after primary copy has been cleaned`() {
        val registrar=PlayerPortTestRegistrar();val events=mutableListOf<FeatureRuntimeStage>()
        PlayerEndPageRecommendFeatureInstaller(true){access()}.install(environment(registrar,events))
        val copy=registrar.invoke("$id.sync") {Reply(listOf("card"))} as Reply
        events.clear()
        assertEquals(emptyList<String>(),registrar.invoke("$id.list",copy){copy.getRelatesList()})
        assertEquals(0,registrar.invoke("$id.count",copy){copy.getRelatesCount()})
        assertFalse(FeatureRuntimeStage.APPLIED in events)
        val raw=Reply(listOf("fallback"));events.clear()
        assertEquals(emptyList<String>(),registrar.invoke("$id.list",raw){raw.getRelatesList()})
        assertEquals(0,registrar.invoke("$id.count",raw){raw.getRelatesCount()})
        assertTrue(FeatureRuntimeStage.APPLIED in events);assertEquals(1,raw.cards.size)
    }
    fun `missing copy machinery preserves independent getter protection with partial coverage`() {
        val access=PlayerEndPageRecommendLocator.resolve(ReadOnlyReply::class.java,null,null,null)
        assertFalse(access.canCopy)
        val registrar=PlayerPortTestRegistrar()
        assertEquals(FeatureInstallResult.Installed(2,false),PlayerEndPageRecommendFeatureInstaller(true){access}.install(environment(registrar)))
        assertEquals(setOf("$id.list","$id.count"),registrar.hooks.keys)
    }
    fun `one failed registration remains in the five-path denominator`() {
        val registrar=PlayerPortTestRegistrar("$id.async")
        var resolutions = 0
        val installer = PlayerEndPageRecommendFeatureInstaller(true) { resolutions++; access() }
        assertEquals(FeatureInstallResult.Installed(4,false),installer.install(environment(registrar)))
        assertEquals(4,registrar.hooks.size)
        registrar.failId = null
        assertEquals(FeatureInstallResult.Installed(5), installer.install(environment(registrar)))
        assertEquals(1, resolutions)
        assertEquals(2, registrar.registrationAttempts.count { it.first == "$id.async" })
        assertEquals(1, registrar.registrationAttempts.count { it.first == "$id.sync" })
    }
    fun `disabled other process absent and incorrect structures install no unsafe hook`() {
        val registrar=PlayerPortTestRegistrar();val environment=environment(registrar)
        val never:(ClassLoader?)->PlayerEndPageRecommendLocator.Access?={error("must not resolve")}
        assertEquals(FeatureInstallResult.Skipped("disabled"),PlayerEndPageRecommendFeatureInstaller(false,resolve = never).install(environment))
        assertEquals(FeatureInstallResult.Skipped("non-main-process"),PlayerEndPageRecommendFeatureInstaller(true,resolve = never).install(environment.copy(processName="tv.danmaku.bili:web")))
        assertEquals(FeatureInstallResult.Skipped("missing-host-structure"),PlayerEndPageRecommendFeatureInstaller(true){null}.install(environment))
        val wrong=PlayerEndPageRecommendLocator.resolve(WrongReply::class.java,null,null,null)
        assertNull(wrong.list);assertNull(wrong.count)
        assertEquals(FeatureInstallResult.Skipped("no-safe-hook-point"),PlayerEndPageRecommendFeatureInstaller(true){wrong}.install(environment))
        assertTrue(registrar.hooks.isEmpty())
    }

    fun `flattened root merger resolves from arbitrary service field without fixed class or method names`() {
        val mergeMethod = FlatWave1EndPageMerger::class.java.getDeclaredMethod("b", List::class.java, List::class.java)
        val mappedLoader = object : ClassLoader(loader) {
            override fun loadClass(name: String, resolve: Boolean): Class<*> = when (name) {
                PlayerEndPageRecommendLocator.REPLY -> Reply::class.java
                PlayerEndPageRecommendLocator.SERVICE -> FlatWave1EndPageService::class.java
                else -> super.loadClass(name, resolve)
            }
        }
        assertTrue(PlayerEndPageRecommendLocator.mergerOwnerSupported("FlatWave1EndPageMerger"))
        assertTrue(PlayerEndPageRecommendLocator.mergerAbi(mergeMethod, mappedLoader))
        val point = com.Bilibili_Innocent_Lab.xposedmodule.hook.VersionAdapter.HookPoint(
            "FlatWave1EndPageMerger", "b", listOf("java.util.List", "java.util.List")
        )
        assertEquals(mergeMethod, PlayerEndPageRecommendLocator.cachedMerger(mappedLoader, point))
        val directAccess = PlayerEndPageRecommendLocator.resolve(mappedLoader, null)!!
        assertEquals(mergeMethod, directAccess.mergedList)
    }

    private object WireDummyStrategy : SerializationStrategy<Any>

    private class WireStrippedDescriptor(
        pkg: String,
        svc: String,
        mtd: String
    ) : Descriptor(pkg, svc, mtd, Any::class, WireDummyStrategy) {
        override fun toString(): String = "kmp.Descriptor@${Integer.toHexString(System.identityHashCode(this))}"
    }

    data class WireEndPageReply(val cards: List<String>) {
        fun getRelatesList(): List<String> = cards
        fun getRelatesCount(): Int = cards.size
        fun toByteArray(): ByteArray = ByteArrayOutputStream().also { out ->
            DataOutputStream(out).use { s ->
                s.writeInt(cards.size)
                cards.forEach(s::writeUTF)
            }
        }.toByteArray()
        class Builder(source: WireEndPageReply) {
            private var cards = source.cards
            fun clearRelates() = apply { cards = emptyList() }
            fun build() = WireEndPageReply(cards)
        }
        companion object {
            private val DEFAULT = WireEndPageReply(emptyList())
            @JvmStatic fun getDefaultInstance() = DEFAULT
            @JvmStatic fun newBuilder(source: WireEndPageReply) = Builder(source)
            @JvmStatic fun parseFrom(bytes: ByteArray): WireEndPageReply =
                DataInputStream(ByteArrayInputStream(bytes)).use { s ->
                    WireEndPageReply(List(s.readInt()) { s.readUTF() })
                }
        }
    }

    fun `wire-first cleans end page relates in KMP-only mode`(deferred: Boolean) {
        val endReg = PlayerPortTestRegistrar()
        val endAccess = PlayerEndPageRecommendLocator.resolve(WireEndPageReply::class.java, null, null, null)
        val wireMethod = GrpcEngine::class.java.getDeclaredMethod(
            "a",
            KmpWireService::class.java,
            Descriptor::class.java,
            ByteArray::class.java,
            KmpWireHandler::class.java,
            Any::class.java
        )
        val wirePoint = KmpGrpcWireAdapter.point(wireMethod)
        var engine = wirePoint.takeUnless { deferred }
        val endInstaller = PlayerEndPageRecommendFeatureInstaller(
            enabled = true,
            kmpGrpcWireEngineProvider = { engine },
            resolve = { endAccess }
        )
        val events = mutableListOf<FeatureRuntimeStage>()
        val env = environment(endReg, events)
        val endResult = endInstaller.install(env)
        assertTrue(endResult is FeatureInstallResult.Installed)
        if (deferred) {
            assertEquals(0, endReg.registrationAttempts.count { it.first == "kmp.grpc.wire.channel" })
            engine = wirePoint
            val surface = requireNotNull(KmpGrpcWireAdapter.resolve(loader, engine))
            assertEquals(1, KmpGrpcWireChannel.bindDeferred(env, surface))
            assertTrue(endInstaller.install(env) is FeatureInstallResult.Installed)
            assertEquals(0, KmpGrpcWireChannel.bindDeferred(env, surface))
        }
        assertEquals(1, endReg.registrationAttempts.count { it.first == "kmp.grpc.wire.channel" })
        var endOut: ByteArray? = null
        val handler = object : KmpWireHandler {
            override fun onNext(bytes: ByteArray?) {
                assertFalse(FeatureRuntimeStage.APPLIED in events)
                endOut = bytes
            }
            override fun onCompleted() = Unit
            override fun onError(error: KMossException) = Unit
        }
        val descriptor = WireStrippedDescriptor("bilibili.app.viewunite.v1", "View", "ViewEndPage")
        endReg.invoke(
            "kmp.grpc.wire.channel",
            GrpcEngine(emptyList()),
            arrayOf(KmpWireService("host"), descriptor, ByteArray(0), handler, null)
        ) { passed ->
            (passed[3] as KmpWireHandler).onNext(WireEndPageReply(listOf("card-1", "card-2")).toByteArray())
            null
        }
        assertTrue(WireEndPageReply.parseFrom(requireNotNull(endOut)).getRelatesList().isEmpty())
        assertEquals(1, events.count { it == FeatureRuntimeStage.APPLIED })
    }

    @org.junit.Test
    fun verifyAllCases() {
        fun runIsolated(block: (PlayerEndPageRecommendTest) -> Unit) {
            val s = PlayerEndPageRecommendTest()
            s.reset()
            block(s)
        }
        runIsolated { s -> s.`copy only removes end page cards and preserves the original and unrelated fields`() }
        runIsolated { s -> s.`null empty default and different replies do not copy`() }
        runIsolated { s -> s.`getter fallback cannot hide cards or fake successful raw readback inside the primary cleaner`() }
        runIsolated { s -> s.`nested and failed reads always restore the original-read guard`() }
        runIsolated { s -> s.`actual sync callback replaces only successful populated responses`() }
        runIsolated { s -> s.`merged service output is cleared after detail and endpoint lists are combined`() }
        val ambiguous = PlayerEndPageRecommendLocator.resolve(Reply::class.java, Moss::class.java,
            Request::class.java, Handler::class.java, AmbiguousService::class.java)
        assertNull(ambiguous.mergedList)
        assertNotNull(ambiguous.sync)
        runIsolated { s -> s.`912 plus merger in the service package is the merged list unit`() }
        runIsolated { s -> s.`old rendered service output is treated as the merged list coverage unit`() }
        runIsolated { s -> s.`async proxy transforms onNext and preserves host completion and exceptions`() }
        runIsolated { s -> s.`getter fallbacks do not repeat applied after primary copy has been cleaned`() }
        runIsolated { s -> s.`missing copy machinery preserves independent getter protection with partial coverage`() }
        runIsolated { s -> s.`one failed registration remains in the five-path denominator`() }
        runIsolated { s -> s.`disabled other process absent and incorrect structures install no unsafe hook`() }
        runIsolated { s -> s.`flattened root merger resolves from arbitrary service field without fixed class or method names`() }
        runIsolated { s -> s.`wire-first cleans end page relates in KMP-only mode`(deferred = false) }
        runIsolated { s -> s.`wire-first cleans end page relates in KMP-only mode`(deferred = true) }
    }
}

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
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.PlayerCapabilityAccess
import com.bapis.bilibili.app.playerunite.v1.PlayViewUniteReply
import com.bapis.bilibili.playershared.ArcConf
import com.bapis.bilibili.playershared.PlayArcConf
import com.bapis.bilibili.app.playurl.v1.ArcConf as LegacyArc
import com.bapis.bilibili.app.playurl.v1.PlayArcConf as LegacyConfig
import com.bapis.bilibili.app.playurl.v1.PlayViewReply
import kmpfixture.modern.Descriptor
import kmpfixture.modern.GrpcEngine
import kmpfixture.modern.Handler
import kmpfixture.modern.KMossException
import kmpfixture.modern.Service
import kotlinx.serialization.SerializationStrategy
import org.junit.Assert.*
import org.junit.Test

class PlayerCapabilityAccessTest {
    private fun access(shared: Boolean, vararg enabled: PlayerCapability) = requireNotNull(
        PlayerCapabilityAccess.resolve(javaClass.classLoader!!,
            if (shared) PlayViewUniteReply::class.java.name else PlayViewReply::class.java.name,
            shared, enabled.toList())
    )

    fun `unite copies only selected slots and preserves listener unknown flags and media`() {
        val background = ArcConf(true, false, "background-extra")
        val listener = ArcConf(true, false, "listener")
        val cast = ArcConf(true, false, "cast")
        val original = PlayArcConf(mapOf(9 to background, 36 to listener, 2 to cast, 999 to listener))
        val payload = Any()
        val reply = PlayViewUniteReply(original, videoPayload = payload)
        val plan = access(true, PlayerCapability.BACKGROUND)
        assertEquals(1, plan.apply(reply))
        val result = reply.getPlayArcConf()
        assertNotSame(original, result)
        assertEquals("keep-container", result.unrelated)
        assertEquals("background-extra", result.arcs[9]!!.unrelated)
        assertFalse(result.arcs[9]!!.getDisabled())
        assertTrue(result.arcs[9]!!.getIsSupport())
        assertSame(listener, result.arcs[36])
        assertSame(listener, result.arcs[999])
        assertSame(cast, result.arcs[2])
        assertTrue(background.getDisabled())
        assertFalse(background.getIsSupport())
        assertSame(payload, reply.videoPayload)
        assertEquals(0, plan.apply(reply))
        assertSame(result, reply.getPlayArcConf())
    }

    fun `default protobuf instances are never modified even when missing slots are filled`() {
        val defaultArc = ArcConf.getDefaultInstance()
        val defaultConfig = PlayArcConf.getDefaultInstance()
        val defaultReply = PlayViewUniteReply.getDefaultInstance()
        val plan = access(true, *PlayerCapability.entries.toTypedArray())
        assertEquals(0, plan.apply(defaultReply))
        val reply = PlayViewUniteReply()
        assertEquals(3, plan.apply(reply))
        assertFalse(defaultArc.getIsSupport())
        assertTrue(defaultConfig.arcs.isEmpty())
        assertSame(defaultConfig, defaultReply.getPlayArcConf())
        assertEquals(setOf(2, 9, 23), reply.getPlayArcConf().arcs.keys)
    }

    fun `video-less and unrelated responses remain untouched`() {
        val config = PlayArcConf(mapOf(9 to ArcConf()))
        val reply = PlayViewUniteReply(config, video = false)
        val plan = access(true, PlayerCapability.BACKGROUND)
        assertEquals(0, plan.apply(reply))
        assertSame(config, reply.getPlayArcConf())
        assertEquals(0, plan.apply(Any()))
    }

    fun `legacy copy retains unselected configuration and default identities`() {
        val background = LegacyArc(true, false, "unchanged")
        val listener = LegacyArc(true, false, "listener")
        val config = LegacyConfig(mapOf(9 to background, 36 to listener))
        val reply = PlayViewReply(config)
        val plan = access(false, PlayerCapability.SMALL_WINDOW, PlayerCapability.CAST)
        assertEquals(2, plan.apply(reply))
        val updated = reply.getPlayArc()
        assertSame(background, updated.arcs[9])
        assertSame(listener, updated.arcs[36])
        assertEquals("keep-container", updated.unrelated)
        assertTrue(updated.getSmallWindowConf().getIsSupport())
        assertFalse(updated.getCastConf().getDisabled())
        assertFalse(LegacyArc.getDefaultInstance().getIsSupport())
        assertTrue(LegacyConfig.getDefaultInstance().arcs.isEmpty())
        assertEquals(0, plan.apply(PlayViewReply.getDefaultInstance()))
        assertEquals(0, plan.apply(reply))
    }

    fun `empty capability selection and unavailable reply produce no access plan`() {
        assertNull(PlayerCapabilityAccess.resolve(javaClass.classLoader!!, PlayViewUniteReply::class.java.name, true, emptyList()))
        assertNull(PlayerCapabilityAccess.resolve(javaClass.classLoader!!, "missing.Reply", true, listOf(PlayerCapability.CAST)))
        assertEquals(listOf(PlayerCapability.BACKGROUND, PlayerCapability.SMALL_WINDOW, PlayerCapability.CAST),
            PlayerCapabilityOptions(true, true, true).enabled)
        assertFalse(PlayerCapability.entries.any { it.wireId == 36 })
    }

    private class CopyOnlyPlayViewUniteReply(
        private val arcConf: PlayArcConf = PlayArcConf(mapOf(9 to ArcConf(blocked = true, allowed = false)))
    ) {
        fun hasVodInfo(): Boolean = true
        fun getPlayArcConf(): PlayArcConf = arcConf

        class Builder(private var conf: PlayArcConf) {
            fun setPlayArcConf(value: PlayArcConf): Builder {
                conf = value
                return this
            }

            fun build(): CopyOnlyPlayViewUniteReply = CopyOnlyPlayViewUniteReply(conf)
        }

        companion object {
            private val DEFAULT = CopyOnlyPlayViewUniteReply(PlayArcConf.getDefaultInstance())
            @JvmStatic fun getDefaultInstance(): CopyOnlyPlayViewUniteReply = DEFAULT
            @JvmStatic fun newBuilder(source: CopyOnlyPlayViewUniteReply): Builder = Builder(source.arcConf)
        }
    }

    private class CachedInplacePlayViewUniteReply(
        private var arcConf: PlayArcConf = PlayArcConf(mapOf(9 to ArcConf(blocked = true, allowed = false)))
    ) {
        @JvmField var memoizedHashCode = 99
        private var serializedSizeCache = 32
        fun hasVodInfo(): Boolean = true
        fun getPlayArcConf(): PlayArcConf = arcConf
        fun setPlayArcConf(value: PlayArcConf) { arcConf = value }
        fun getMemoizedSerializedSize(): Int = serializedSizeCache
        fun setMemoizedSerializedSize(value: Int) { serializedSizeCache = value }

        companion object {
            private val DEFAULT = CachedInplacePlayViewUniteReply(PlayArcConf.getDefaultInstance()).apply {
                serializedSizeCache = Int.MAX_VALUE
                memoizedHashCode = 0
            }
            @JvmStatic fun getDefaultInstance(): CachedInplacePlayViewUniteReply = DEFAULT
        }
    }

    fun `resolve allows copy only reply without inplace setter and inplace apply invalidates proto cache`() {
        val copyOnlyPlan = requireNotNull(
            PlayerCapabilityAccess.resolve(
                javaClass.classLoader!!,
                CopyOnlyPlayViewUniteReply::class.java.name,
                true,
                listOf(PlayerCapability.BACKGROUND)
            )
        )
        assertTrue(copyOnlyPlan.canCopy)
        assertFalse(copyOnlyPlan.canMutateInPlace)
        val src = CopyOnlyPlayViewUniteReply()
        assertEquals(0, copyOnlyPlan.apply(src))
        val copied = copyOnlyPlan.applyCopy(src) as CopyOnlyPlayViewUniteReply
        assertNotSame(src, copied)
        assertFalse(copied.getPlayArcConf().arcs[9]!!.getDisabled())
        assertTrue(copied.getPlayArcConf().arcs[9]!!.getIsSupport())

        val inplacePlan = requireNotNull(
            PlayerCapabilityAccess.resolve(
                javaClass.classLoader!!,
                CachedInplacePlayViewUniteReply::class.java.name,
                true,
                listOf(PlayerCapability.BACKGROUND)
            )
        )
        assertTrue(inplacePlan.canMutateInPlace)
        assertFalse(inplacePlan.canCopy)
        val cached = CachedInplacePlayViewUniteReply()
        assertEquals(1, inplacePlan.apply(cached))
        assertEquals(Int.MAX_VALUE, cached.getMemoizedSerializedSize())
        assertEquals(0, cached.memoizedHashCode)
    }

    private object WireDummyStrategy : SerializationStrategy<Any>

    private class WireStrippedDescriptor(
        pkg: String,
        svc: String,
        mtd: String
    ) : Descriptor(pkg, svc, mtd, Any::class, WireDummyStrategy) {
        override fun toString(): String = "kmp.Descriptor@${Integer.toHexString(System.identityHashCode(this))}"
    }

    fun `PlayViewUnite unlocks capability via Wire-First without Java Moss`() {
        val capReg = PlayerPortTestRegistrar()
        val capLoader = object : ClassLoader(javaClass.classLoader) {
            override fun loadClass(name: String, resolve: Boolean): Class<*> = when (name) {
                "com.bapis.bilibili.app.playerunite.v1.PlayerMoss",
                "com.bapis.bilibili.app.playurl.v1.PlayURLMoss" -> throw ClassNotFoundException(name)
                else -> super.loadClass(name, resolve)
            }
        }
        val wireMethod = GrpcEngine::class.java.getDeclaredMethod(
            "a",
            Service::class.java,
            Descriptor::class.java,
            ByteArray::class.java,
            Handler::class.java,
            Any::class.java
        )
        val capResult = PlayerCapabilityFeatureInstaller(
            PlayerCapabilityOptions(background = true, smallWindow = false, cast = false),
            kmpGrpcWireEngine = KmpGrpcWireAdapter.point(wireMethod)
        ).install(HookEnvironment(
            processName = "tv.danmaku.bili",
            classLoader = capLoader,
            hookPoints = HookPointRegistry(capLoader),
            registrar = capReg,
            logInfo = { _, _ -> },
            logError = { _, _ -> },
            reportStatus = { _, _ -> }
        ))
        assertTrue(capResult is FeatureInstallResult.Installed)
        val lockedUnite = PlayViewUniteReply(
            PlayArcConf(mapOf(PlayerCapability.BACKGROUND.wireId to ArcConf(blocked = true, allowed = false))),
            video = true
        )
        var capOut: ByteArray? = null
        val handler = object : Handler {
            override fun onNext(bytes: ByteArray?) { capOut = bytes }
            override fun onCompleted() = Unit
            override fun onError(error: KMossException) = Unit
        }
        val descriptor = WireStrippedDescriptor("bilibili.app.playerunite.v1", "Player", "PlayViewUnite")
        capReg.invoke("kmp.grpc.wire.channel", GrpcEngine(emptyList()), arrayOf(Service("host"), descriptor, ByteArray(0), handler, null)) { passed ->
            (passed[3] as Handler).onNext(lockedUnite.toByteArray())
            null
        }
        val unlockedUnite = PlayViewUniteReply.parseFrom(requireNotNull(capOut))
        val unlockedBg = unlockedUnite.getPlayArcConf().getArcConfsMap()[PlayerCapability.BACKGROUND.wireId]!!
        assertFalse(unlockedBg.getDisabled())
        assertTrue(unlockedBg.getIsSupport())
        assertTrue(lockedUnite.getPlayArcConf().getArcConfsMap()[PlayerCapability.BACKGROUND.wireId]!!.getDisabled())
    }

    @org.junit.Test
    fun verifyAllCases() {
        fun runIsolated(block: (PlayerCapabilityAccessTest) -> Unit) {
            val s = PlayerCapabilityAccessTest()
            block(s)
        }
        runIsolated { s -> s.`unite copies only selected slots and preserves listener unknown flags and media`() }
        runIsolated { s -> s.`default protobuf instances are never modified even when missing slots are filled`() }
        runIsolated { s -> s.`video-less and unrelated responses remain untouched`() }
        runIsolated { s -> s.`legacy copy retains unselected configuration and default identities`() }
        runIsolated { s -> s.`empty capability selection and unavailable reply produce no access plan`() }
        runIsolated { s -> s.`resolve allows copy only reply without inplace setter and inplace apply invalidates proto cache`() }
        runIsolated { s -> s.`PlayViewUnite unlocks capability via Wire-First without Java Moss`() }
    }
}

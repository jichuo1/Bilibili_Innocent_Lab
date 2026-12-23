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
import com.bapis.bilibili.app.playurl.v1.PlayURLMoss
import com.bapis.bilibili.app.playurl.v1.PlayViewReq
import com.bapis.bilibili.app.playerunite.v1.CodeType
import com.bapis.bilibili.app.playerunite.v1.PlayViewUniteReq
import com.bapis.bilibili.app.playerunite.v1.PlayerMoss
import com.bapis.bilibili.app.playerunite.v1.VideoVod
import com.bilibili.lib.moss.api.MossResponseHandler
import kmpfixture.modern.Descriptor
import kmpfixture.modern.GrpcEngine
import kmpfixture.modern.Handler
import kmpfixture.modern.KMossException
import kmpfixture.modern.Service
import kotlinx.serialization.SerializationStrategy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlayerCodecForceFeatureInstallerTest {
    private val loader = javaClass.classLoader!!

    private fun environment(registrar: PlayerPortTestRegistrar) = HookEnvironment(
        processName = "tv.danmaku.bili",
        classLoader = loader,
        hookPoints = HookPointRegistry(loader),
        registrar = registrar,
        logInfo = { _, _ -> },
        logError = { _, _ -> },
        reportStatus = { _, _ -> }
    )

    fun `request hook copies the nested vod and sets av1 preference`() {
        val registrar = PlayerPortTestRegistrar()
        val result = PlayerCodecForceFeatureInstaller(
            PlayerCodecPreference.AV1.value,
            PlayerDecodeMode.FOLLOW_HOST.value
        ).install(environment(registrar))

        assertEquals(FeatureInstallResult.Installed(4), result)
        val source = PlayViewUniteReq(VideoVod(CodeType.CODE_UNKNOWN, 16))
        val args = arrayOf<Any?>(source)
        val actual = registrar.invoke(
            "player_codec_force.request.PlayViewUniteReq",
            PlayerMoss(), args
        ) { callbackArgs -> callbackArgs[0] } as PlayViewUniteReq

        assertFalse(actual === source)
        assertFalse(actual.getVod() === source.getVod())
        assertEquals(CodeType.CODEAV1, actual.getVod().getPreferCodecType())
        assertEquals(2064, actual.getVod().getFnval())
        assertEquals(CodeType.CODE_UNKNOWN, source.getVod().getPreferCodecType())
        assertEquals(16, source.getVod().getFnval())
    }

    fun `async and legacy request hooks preserve their independent request shapes`() {
        val registrar = PlayerPortTestRegistrar()
        PlayerCodecForceFeatureInstaller(
            PlayerCodecPreference.H265.value,
            PlayerDecodeMode.FOLLOW_HOST.value
        ).install(environment(registrar))

        val asyncSource = PlayViewUniteReq(VideoVod(CodeType.CODE_UNKNOWN, 2064))
        val callback = object : MossResponseHandler {
            override fun onNext(reply: Any?) = Unit
            override fun onError(error: Throwable) = Unit
            override fun onCompleted() = Unit
        }
        var asyncRequest: PlayViewUniteReq? = null
        registrar.invoke(
            "player_codec_force.request.PlayViewUniteReq.async",
            PlayerMoss(),
            arrayOf(asyncSource, callback)
        ) { args ->
            asyncRequest = args[0] as PlayViewUniteReq
            null
        }
        assertEquals(CodeType.CODE265, asyncRequest?.getVod()?.getPreferCodecType())
        assertEquals(16, asyncRequest?.getVod()?.getFnval())
        assertEquals(CodeType.CODE_UNKNOWN, asyncSource.getVod().getPreferCodecType())

        val legacySource = PlayViewReq()
        val legacy = registrar.invoke(
            "player_codec_force.request.PlayViewReq",
            PlayURLMoss(),
            arrayOf(legacySource)
        ) { args -> args[0] } as PlayViewReq
        assertEquals(com.bapis.bilibili.app.playurl.v1.CodeType.CODE265, legacy.getPreferCodecType())
        assertEquals(16, legacy.getFnval())
    }

    /** AV1 × 强制软解按方案硬约束降级：请求改成优先 H.264 并清 AV1 位。 */
    fun `av1 preference with forced software decoding requests h264 instead`() {
        val registrar = PlayerPortTestRegistrar()
        PlayerCodecForceFeatureInstaller(
            PlayerCodecPreference.AV1.value,
            PlayerDecodeMode.FORCE_SOFTWARE.value
        ).install(environment(registrar))
        val actual = registrar.invoke(
            "player_codec_force.request.PlayViewUniteReq",
            PlayerMoss(), arrayOf<Any?>(PlayViewUniteReq(VideoVod(CodeType.CODE_UNKNOWN, 2064)))
        ) { callbackArgs -> callbackArgs[0] } as PlayViewUniteReq
        assertEquals(CodeType.CODE264, actual.getVod().getPreferCodecType())
        assertEquals(16, actual.getVod().getFnval())
    }

    fun `decode mode registers bundle and native option guards`() {
        val registrar = PlayerPortTestRegistrar()
        val result = PlayerCodecForceFeatureInstaller(
            PlayerCodecPreference.FOLLOW_HOST.value,
            PlayerDecodeMode.FORCE_SOFTWARE.value
        ).install(environment(registrar))

        // 3 个 ijk 选项守卫 + 4 个请求入口（强制软解的硬约束：让服务端不下发 AV1 流）。
        assertEquals(FeatureInstallResult.Installed(7), result)
        assertEquals(7, registrar.hooks.size)
        assertTrue(registrar.hooks.containsKey("player_codec_force.bundle"))
        val source = PlayViewUniteReq(VideoVod(CodeType.CODE_UNKNOWN, 2064))
        val stripped = registrar.invoke(
            "player_codec_force.request.PlayViewUniteReq",
            PlayerMoss(), arrayOf<Any?>(source)
        ) { callbackArgs -> callbackArgs[0] } as PlayViewUniteReq
        // 跟随宿主：编码偏好原样，只清 AV1 能力位。
        assertEquals(CodeType.CODE_UNKNOWN, stripped.getVod().getPreferCodecType())
        assertEquals(16, stripped.getVod().getFnval())
        assertEquals(2064, source.getVod().getFnval())
        registrar.hooks.filterKeys { it.startsWith("player_codec_force.option.") }.forEach { (id, entry) ->
            val type = entry.member.parameterTypes[2]
            val args = if (type == String::class.java) {
                arrayOf<Any?>(4, "mediacodec", "1")
            } else {
                arrayOf<Any?>(4, "mediacodec", 1L)
            }
            val rewritten = registrar.invoke(
                id,
                tv.danmaku.ijk.media.player.services.IjkMediaPlayerItemClient(),
                args
            ) { callbackArgs -> callbackArgs[2] }
            assertEquals(if (type == String::class.java) "0" else 0L, rewritten)
        }
        registrar.hooks.filterKeys { it.startsWith("player_codec_force.option.") }.forEach { (id, entry) ->
            val type = entry.member.parameterTypes[2]
            val args = if (type == String::class.java) {
                arrayOf<Any?>(4, "mediacodec", "future-mode")
            } else {
                arrayOf<Any?>(4, "mediacodec", 2L)
            }
            val unchanged = registrar.invoke(
                id,
                tv.danmaku.ijk.media.player.services.IjkMediaPlayerItemClient(),
                args
            ) { callbackArgs -> callbackArgs[2] }
            assertEquals(if (type == String::class.java) "future-mode" else 2L, unchanged)
        }
    }

    fun `coordinator records codec and decode leaves without unverified overwrite`() {
        val registrar = PlayerPortTestRegistrar()
        val events = mutableListOf<FeatureInstallRecord>()
        val record = FeatureInstallCoordinator(
            environment(registrar).copy(installationEvidence = { events += it })
        ).installAll(
            listOf(
                PlayerCodecForceFeatureInstaller(
                    PlayerCodecPreference.AV1.value,
                    PlayerDecodeMode.FORCE_SOFTWARE.value
                )
            )
        ).single()

        assertEquals(FeatureInstallResult.Installed(7), record.result)
        val leaves = events.filter { it.id in setOf("player_codec_preference", "player_decode_mode") }
        assertEquals(setOf("player_codec_preference", "player_decode_mode"), leaves.map { it.id }.toSet())
        assertTrue(leaves.all { it.result !is FeatureInstallResult.Unverified })
        assertEquals(1, leaves.count { it.id == "player_codec_preference" })
        assertEquals(1, leaves.count { it.id == "player_decode_mode" })
    }

    fun `follow host installs nothing`() {
        val registrar = PlayerPortTestRegistrar()
        assertEquals(
            FeatureInstallResult.Skipped("disabled"),
            PlayerCodecForceFeatureInstaller(0, 0).install(environment(registrar))
        )
        assertTrue(registrar.hooks.isEmpty())
    }

    private object DummyWireStrategy : SerializationStrategy<Any>

    fun `wire-first on PlayViewUnite rewrites requests and null engine preserves baseline counts`() {
        val baselineReg = PlayerPortTestRegistrar()
        assertEquals(
            FeatureInstallResult.Installed(4),
            PlayerCodecForceFeatureInstaller(
                PlayerCodecPreference.AV1.value,
                PlayerDecodeMode.FOLLOW_HOST.value,
                kmpGrpcWireEngine = null
            ).install(environment(baselineReg))
        )

        val wirePoint = KmpGrpcWireAdapter.point(GrpcEngine::class.java.declaredMethods.single { it.name == "a" })
        val wireReg = PlayerPortTestRegistrar()
        assertEquals(
            FeatureInstallResult.Installed(5),
            PlayerCodecForceFeatureInstaller(
                PlayerCodecPreference.AV1.value,
                PlayerDecodeMode.FOLLOW_HOST.value,
                kmpGrpcWireEngine = wirePoint
            ).install(environment(wireReg))
        )
        assertTrue(wireReg.hooks.containsKey("kmp.grpc.wire.channel"))

        val descriptor = Descriptor("bilibili.app.playerunite.v1", "Player", "PlayViewUnite", String::class, DummyWireStrategy)
        val srcReq = PlayViewUniteReq(VideoVod(CodeType.CODE_UNKNOWN, 16), "keep-field")
        var forwardedReq: PlayViewUniteReq? = null
        val sink = object : Handler {
            override fun onNext(bytes: ByteArray?) = Unit
            override fun onCompleted() = Unit
            override fun onError(error: KMossException) = Unit
        }
        wireReg.invoke(
            "kmp.grpc.wire.channel",
            GrpcEngine(emptyList()),
            arrayOf(Service("grpc.biliapi.net"), descriptor, srcReq.toByteArray(), sink, null)
        ) { callArgs ->
            forwardedReq = PlayViewUniteReq.parseFrom(callArgs[2] as ByteArray)
            (callArgs[3] as Handler).onNext(ByteArray(0))
            null
        }
        assertNotNull(forwardedReq)
        assertEquals(CodeType.CODEAV1, forwardedReq!!.getVod().getPreferCodecType())
        assertEquals(2064, forwardedReq!!.getVod().getFnval())
        assertEquals("keep-field", forwardedReq!!.unrelated)
    }

    fun `hyphenated 9_20+ decode option keys are normalized alongside underscore keys`() {
        assertTrue("decoder-type" in PlayerCodecForcePolicy.OPTION_KEYS)
        assertTrue("enable-decoder-race" in PlayerCodecForcePolicy.OPTION_KEYS)
        assertEquals(0L, PlayerCodecForcePolicy.optionValue("decoder-type", PlayerDecodeMode.FORCE_HARDWARE))
        assertEquals(1L, PlayerCodecForcePolicy.optionValue("decoder-type", PlayerDecodeMode.FORCE_SOFTWARE))
        assertEquals(0L, PlayerCodecForcePolicy.optionValue("enable-decoder-race", PlayerDecodeMode.FORCE_HARDWARE))
        assertEquals(0L, PlayerCodecForcePolicy.optionValue("enable-decoder-race", PlayerDecodeMode.FORCE_SOFTWARE))
        assertEquals(1L, PlayerCodecForcePolicy.recognizedOptionValue("decoder-type", "1"))
        assertEquals(1L, PlayerCodecForcePolicy.recognizedOptionValue("enable-decoder-race", 1))

        val hwRegistrar = PlayerPortTestRegistrar()
        PlayerCodecForceFeatureInstaller(
            PlayerCodecPreference.FOLLOW_HOST.value,
            PlayerDecodeMode.FORCE_HARDWARE.value
        ).install(environment(hwRegistrar))
        hwRegistrar.hooks.filterKeys { it.startsWith("player_codec_force.option.") }.forEach { (id, entry) ->
            val type = entry.member.parameterTypes[2]
            for (key in listOf("decoder-type", "enable-decoder-race")) {
                val args = if (type == String::class.java) arrayOf<Any?>(4, key, "1") else arrayOf<Any?>(4, key, 1L)
                val rewritten = hwRegistrar.invoke(
                    id,
                    tv.danmaku.ijk.media.player.services.IjkMediaPlayerItemClient(),
                    args
                ) { callbackArgs -> callbackArgs[2] }
                assertEquals(if (type == String::class.java) "0" else 0L, rewritten)
            }
        }

        val swRegistrar = PlayerPortTestRegistrar()
        PlayerCodecForceFeatureInstaller(
            PlayerCodecPreference.FOLLOW_HOST.value,
            PlayerDecodeMode.FORCE_SOFTWARE.value
        ).install(environment(swRegistrar))
        swRegistrar.hooks.filterKeys { it.startsWith("player_codec_force.option.") }.forEach { (id, entry) ->
            val type = entry.member.parameterTypes[2]
            val decoderArgs = if (type == String::class.java) {
                arrayOf<Any?>(4, "decoder-type", "0")
            } else {
                arrayOf<Any?>(4, "decoder-type", 0L)
            }
            val rewrittenDecoder = swRegistrar.invoke(
                id,
                tv.danmaku.ijk.media.player.services.IjkMediaPlayerItemClient(),
                decoderArgs
            ) { callbackArgs -> callbackArgs[2] }
            assertEquals(if (type == String::class.java) "1" else 1L, rewrittenDecoder)

            val raceArgs = if (type == String::class.java) {
                arrayOf<Any?>(4, "enable-decoder-race", "1")
            } else {
                arrayOf<Any?>(4, "enable-decoder-race", 1L)
            }
            val rewrittenRace = swRegistrar.invoke(
                id,
                tv.danmaku.ijk.media.player.services.IjkMediaPlayerItemClient(),
                raceArgs
            ) { callbackArgs -> callbackArgs[2] }
            assertEquals(if (type == String::class.java) "0" else 0L, rewrittenRace)
        }
    }

    @org.junit.Test
    fun verifyAllCases() {
        fun runIsolated(block: (PlayerCodecForceFeatureInstallerTest) -> Unit) {
            val s = PlayerCodecForceFeatureInstallerTest()
            block(s)
        }
        runIsolated { s -> s.`request hook copies the nested vod and sets av1 preference`() }
        runIsolated { s -> s.`async and legacy request hooks preserve their independent request shapes`() }
        runIsolated { s -> s.`av1 preference with forced software decoding requests h264 instead`() }
        runIsolated { s -> s.`decode mode registers bundle and native option guards`() }
        runIsolated { s -> s.`coordinator records codec and decode leaves without unverified overwrite`() }
        runIsolated { s -> s.`follow host installs nothing`() }
        runIsolated { s -> s.`wire-first on PlayViewUnite rewrites requests and null engine preserves baseline counts`() }
        runIsolated { s -> s.`hyphenated 9_20+ decode option keys are normalized alongside underscore keys`() }
    }
}

// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature

import com.Bilibili_Innocent_Lab.xposedmodule.hook.HookPointRegistry
import com.Bilibili_Innocent_Lab.xposedmodule.hook.VersionAdapter
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.KmpGrpcWireAdapter
import com.bapis.bilibili.app.view.v1.VideoGuide
import com.bapis.bilibili.app.view.v1.ViewProgressReply
import kmpfixture.modern.Descriptor
import kmpfixture.modern.GrpcEngine
import kmpfixture.modern.Handler
import kmpfixture.modern.KMossException
import kmpfixture.modern.Service
import kotlinx.serialization.SerializationStrategy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PlayerInteractiveOverlayFeatureInstallerTest {

    private val statuses = mutableListOf<Pair<String, String>>()
    private val environment = HookEnvironment(
        processName = "tv.danmaku.bili",
        classLoader = javaClass.classLoader,
        hookPoints = HookPointRegistry(javaClass.classLoader),
        registrar = TestHookRegistrar,
        logInfo = { _, _ -> },
        logError = { _, _ -> },
        reportStatus = { channel, status -> statuses += channel to status }
    )

    private fun locatedPoints(): VersionAdapter.PlayerInteractiveOverlayPoints =
        requireNotNull(
            VersionAdapter.locatePlayerInteractiveOverlays(requireNotNull(javaClass.classLoader))
        )

    /** 实际注册点：同步/异步响应加 getter 后备，不把注册数量当作叶子完整性。 */
    private fun expectedHooks(
        points: VersionAdapter.PlayerInteractiveOverlayPoints
    ): Int = points.families.count { it.guideGetter != null } +
        points.families.count { it.dmGetter != null && it.dmClears.isNotEmpty() } +
        points.mossExecutes.size +
        points.mossAsync.size +
        1 +
        (if (points.commandActivityMetaClear != null) 1 else 0)

    private fun status(): String = statuses.single()
        .also { assertEquals(CHANNEL, it.first) }
        .second

    fun `skips when disabled`() {
        val result = PlayerInteractiveOverlayFeatureInstaller(
            enabled = false,
            points = VersionAdapter.PlayerInteractiveOverlayPoints(
                families = emptyList(),
                mossExecutes = emptyList(),
                commandGetter = null,
                commandClear = VersionAdapter.HookPoint(
                    "com.bapis.bilibili.community.service.dm.v1.DmViewReply",
                    "clearCommand",
                    emptyList()
                ),
                commandDefault = null
            )
        ).install(environment)

        assertEquals(FeatureInstallResult.Skipped("disabled"), result)
        assertEquals(listOf(CHANNEL to "disabled"), statuses)
    }

    fun `skips when adapter points are missing`() {
        val result = PlayerInteractiveOverlayFeatureInstaller(
            enabled = true,
            points = null
        ).install(environment)

        assertEquals(FeatureInstallResult.Skipped("missing-adapter-point"), result)
        assertEquals(listOf(CHANNEL to "missing-adapter-point"), statuses)
    }

    fun `reports success when every coverage unit installs`() {
        val points = locatedPoints()
        val result = PlayerInteractiveOverlayFeatureInstaller(
            enabled = true,
            points = points
        ).install(environment)

        val expected = expectedHooks(points)
        assertEquals(FeatureInstallResult.Installed(expected), result)
        assertEquals("success", status())
    }

    fun `a family whose whitelist cannot resolve is reported as partial`() {
        val points = locatedPoints()
        val broken = points.copy(
            families = points.families.map { family ->
                if (family.replyClassName.startsWith("com.bapis.bilibili.app.viewunite.")) {
                    family.copy(
                        guideClears = listOf(
                            VersionAdapter.HookPoint(
                                "com.bapis.bilibili.app.viewunite.v1.VideoGuide",
                                "clearNothingHere",
                                emptyList()
                            )
                        )
                    )
                } else {
                    family
                }
            }
        )

        PlayerInteractiveOverlayFeatureInstaller(enabled = true, points = broken)
            .install(environment)

        // 家族被跳过也必须计入分母，否则整组白名单失效会被算成 success。
        // 统一 Guide 的三个白名单叶子各缺少同步/异步两条路径，其他载体不受影响。
        assertEquals("partial:22/28", status())
    }

    fun `command danmaku is not claimed when neither getter rewrite nor moss clear works`() {
        val points = locatedPoints()
        val stranded = points.copy(
            // 拿不到默认 Command，getter 的 after 改不动本次返回值，不注册。
            commandDefault = null,
            // 同时去掉 DM 的 Moss 兜底，指令弹幕就真的没有清除路径了。
            mossExecutes = points.mossExecutes.filterNot {
                it.className == VersionAdapter.PLAYER_INTERACTIVE_DM_MOSS_CLASS
            },
            mossAsync = points.mossAsync.filterNot { it.className == VersionAdapter.PLAYER_INTERACTIVE_DM_MOSS_CLASS }
        )

        PlayerInteractiveOverlayFeatureInstaller(enabled = true, points = stranded)
            .install(environment)

        // 指令和横幅各缺同步/异步两条路径，getter 后备不能把主路径缺口抹掉。
        assertEquals("partial:24/28", status())
    }

    fun `command danmaku falls back to the moss boundary when the default instance is missing`() {
        val points = locatedPoints()
        val fallback = points.copy(commandDefault = null)

        PlayerInteractiveOverlayFeatureInstaller(enabled = true, points = fallback)
            .install(environment)

        // DMMoss 的 executeDmView 仍在，指令弹幕算被覆盖。
        assertTrue(
            fallback.mossExecutes.any {
                it.className == VersionAdapter.PLAYER_INTERACTIVE_DM_MOSS_CLASS
            }
        )
        assertEquals("success", status())
    }

    private object WireDummyStrategy : SerializationStrategy<Any>

    private class WireStrippedDescriptor(
        pkg: String,
        svc: String,
        mtd: String
    ) : Descriptor(pkg, svc, mtd, Any::class, WireDummyStrategy) {
        override fun toString(): String = "kmp.Descriptor@${Integer.toHexString(System.identityHashCode(this))}"
    }

    fun `wire-first strips ViewProgress video guide without moss methods`() {
        val interReg = PlayerPortTestRegistrar()
        val overlayPoints = locatedPoints().copy(mossExecutes = emptyList(), mossAsync = emptyList())
        val wireMethod = GrpcEngine::class.java.getDeclaredMethod(
            "a",
            Service::class.java,
            Descriptor::class.java,
            ByteArray::class.java,
            Handler::class.java,
            Any::class.java
        )
        val interRes = PlayerInteractiveOverlayFeatureInstaller(
            enabled = true,
            points = overlayPoints,
            kmpGrpcWireEngine = KmpGrpcWireAdapter.point(wireMethod)
        ).install(environment.copy(registrar = interReg))
        assertTrue(interRes is FeatureInstallResult.Installed)
        var guideOut: ByteArray? = null
        val handler = object : Handler {
            override fun onNext(bytes: ByteArray?) { guideOut = bytes }
            override fun onCompleted() = Unit
            override fun onError(error: KMossException) = Unit
        }
        val descriptor = WireStrippedDescriptor("bilibili.app.view.v1", "View", "ViewProgress")
        interReg.invoke(
            "kmp.grpc.wire.channel",
            GrpcEngine(emptyList()),
            arrayOf(Service("host"), descriptor, ByteArray(0), handler, null)
        ) { passed ->
            (passed[3] as Handler).onNext(
                ViewProgressReply(VideoGuide(setOf("clearAttention", "clearCardsSecond"))).toByteArray()
            )
            null
        }
        assertTrue(ViewProgressReply.parseFrom(requireNotNull(guideOut)).getVideoGuide().fields.isEmpty())
    }

    private companion object {
        const val CHANNEL = "player_interactive_overlay_status"
    }

    @org.junit.Test
    fun verifyAllCases() {
        fun runIsolated(block: (PlayerInteractiveOverlayFeatureInstallerTest) -> Unit) {
            val s = PlayerInteractiveOverlayFeatureInstallerTest()
            block(s)
        }
        runIsolated { s -> s.`skips when disabled`() }
        runIsolated { s -> s.`skips when adapter points are missing`() }
        runIsolated { s -> s.`reports success when every coverage unit installs`() }
        runIsolated { s -> s.`a family whose whitelist cannot resolve is reported as partial`() }
        runIsolated { s -> s.`command danmaku is not claimed when neither getter rewrite nor moss clear works`() }
        runIsolated { s -> s.`command danmaku falls back to the moss boundary when the default instance is missing`() }
        runIsolated { s -> s.`wire-first strips ViewProgress video guide without moss methods`() }
    }
}

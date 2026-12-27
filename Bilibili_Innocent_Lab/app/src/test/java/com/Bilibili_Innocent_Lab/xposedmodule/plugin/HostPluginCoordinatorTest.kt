// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.Bilibili_Innocent_Lab.xposedmodule.plugin

import com.Bilibili_Innocent_Lab.xposedmodule.hook.config.SnapshotHookConfigSource
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.interpolation.FrameInterpolationProviderBridge
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.interpolation.FrameRifePluginProvider
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.interpolation.FrameRifeProviderState
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.interpolation.OFFICIAL_RIFE_PLUGIN_ID
import com.Bilibili_Innocent_Lab.xposedmodule.hook.modern.FakeXposedFramework
import com.Bilibili_Innocent_Lab.xposedmodule.hook.modern.ModernHookRuntime
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.runtime.ContentFilterPipeline
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.runtime.HostPluginCoordinator
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.runtime.PluginBootstrapResult
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.runtime.PluginBootstrapStatus
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.state.MediaPluginUiStatus
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.HostThreadGuard
import com.Bilibili_Innocent_Lab.xposedmodule.settings.remote.RemoteHookConfigContract
import com.bilab.plugin.api.spi.ContentFilterExtension
import com.bilab.plugin.api.spi.DanmakuBatchFilter
import com.bilab.plugin.api.spi.DanmakuBatchView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class HostPluginCoordinatorTest {
    @Test
    fun emptyDigestDoesNotCreateAPipelineOrActivateAgentTools() {
        val coordinator = HostPluginCoordinator()
        assertFalse(coordinator.hasAuthorizedSession())
        coordinator.admit(" ", MAIN_PROCESS)
        assertFalse(coordinator.hasAuthorizedSession())
        assertNull(coordinator.prepareContentPipeline())
        assertNull(coordinator.currentAgentTools())
        assertFalse(coordinator.suppressionChecker().invoke("comment.ai_rule"))

        coordinator.admit("a".repeat(64), MAIN_PROCESS)
        assertTrue(coordinator.hasAuthorizedSession())
        assertNotNull(coordinator.prepareContentPipeline())
    }

    @Test
    fun laterConfigurationCannotReplaceTheFirstAdmittedSessionOrPipeline() {
        val coordinator = HostPluginCoordinator()
        coordinator.admit("a".repeat(64), MAIN_PROCESS)
        val pipeline = coordinator.prepareContentPipeline()
        coordinator.admit("b".repeat(64), MEDIA_PROCESS)
        assertNotNull(pipeline)
        assertSame(pipeline, coordinator.prepareContentPipeline())
        assertNull(coordinator.currentAgentTools())
    }

    @Test
    fun mediaProcessNeverPreparesTheSharedMainContentPipeline() {
        val coordinator = HostPluginCoordinator()
        coordinator.admit("a".repeat(64), MEDIA_PROCESS)
        assertTrue(coordinator.hasAuthorizedSession())
        assertNull(coordinator.prepareContentPipeline())

        coordinator.admit("b".repeat(64), MAIN_PROCESS)
        assertTrue(coordinator.hasAuthorizedSession())
        assertNull(coordinator.prepareContentPipeline())
    }

    @Test
    fun contentFilterPipelineNotifiesFirstFilterListenersOncePerChannelAndIsolatesFailures() {
        HostThreadGuard.resetForTests()
        try {
            val pipeline = ContentFilterPipeline()
            var contentCalls = 0
            var danmakuCalls = 0
            var isolatedContentSurvivor = 0
            var isolatedDanmakuSurvivor = 0
            var reentrantContentCalls = 0
            val noOpContent = object : ContentFilterExtension {}
            val noOpDanmaku = object : DanmakuBatchFilter {
                override fun filterBatch(
                    view: DanmakuBatchView,
                    actionsOut: ByteArray,
                    colorsOut: IntArray
                ): Boolean = false
            }

            pipeline.addFirstContentFilterListener {
                contentCalls++
                // Must dispatch outside snapshotLock so re-entrant listener attachment never deadlocks.
                pipeline.addFirstContentFilterListener { reentrantContentCalls++ }
            }
            pipeline.addFirstContentFilterListener { error("listener failure must not block peers") }
            pipeline.addFirstContentFilterListener { isolatedContentSurvivor++ }

            pipeline.addFirstDanmakuFilterListener { danmakuCalls++ }
            pipeline.addFirstDanmakuFilterListener { error("danmaku listener failure must not block peers") }
            pipeline.addFirstDanmakuFilterListener { isolatedDanmakuSurvivor++ }

            // 0 -> 1 on content channel fires content listeners once without firing danmaku listeners.
            val contentHandle1 = pipeline.registerContentFilter("plugin.content.a", noOpContent)
            assertEquals(1, contentCalls)
            assertEquals(1, isolatedContentSurvivor)
            assertEquals(1, reentrantContentCalls)
            assertEquals(0, danmakuCalls)
            assertEquals(0, isolatedDanmakuSurvivor)

            // 1 -> 2 and 1 -> 0 -> 1 must not re-fire already-notified listeners.
            val contentHandle2 = pipeline.registerContentFilter("plugin.content.b", noOpContent)
            assertEquals(1, contentCalls)
            assertEquals(1, isolatedContentSurvivor)
            contentHandle1.close()
            contentHandle2.close()
            val contentHandle3 = pipeline.registerContentFilter("plugin.content.c", noOpContent)
            assertEquals(1, contentCalls)
            assertEquals(1, isolatedContentSurvivor)

            // Late listener attached while channel is already non-empty fires immediately once.
            var lateContentCalls = 0
            pipeline.addFirstContentFilterListener { lateContentCalls++ }
            assertEquals(1, lateContentCalls)
            pipeline.registerContentFilter("plugin.content.d", noOpContent).close()
            assertEquals(1, lateContentCalls)
            contentHandle3.close()

            // 0 -> 1 on danmaku channel fires danmaku listeners independently, once, with fault isolation.
            val danmakuHandle1 = pipeline.registerDanmakuBatchFilter("plugin.danmaku.a", noOpDanmaku)
            assertEquals(1, danmakuCalls)
            assertEquals(1, isolatedDanmakuSurvivor)
            val danmakuHandle2 = pipeline.registerDanmakuBatchFilter("plugin.danmaku.b", noOpDanmaku)
            assertEquals(1, danmakuCalls)
            danmakuHandle1.close()
            danmakuHandle2.close()
            val danmakuHandle3 = pipeline.registerDanmakuBatchFilter("plugin.danmaku.c", noOpDanmaku)
            assertEquals(1, danmakuCalls)
            assertEquals(1, isolatedDanmakuSurvivor)

            var lateDanmakuCalls = 0
            pipeline.addFirstDanmakuFilterListener { lateDanmakuCalls++ }
            assertEquals(1, lateDanmakuCalls)
            danmakuHandle3.close()

            val guardFailures = HostThreadGuard.failureCounts()
            assertEquals(1L, guardFailures["plugin.filter.first_listener.content"])
            assertEquals(1L, guardFailures["plugin.filter.first_listener.danmaku"])
        } finally {
            HostThreadGuard.resetForTests()
        }
    }

    @Test
    fun blankDigestSettlesFrameInterpolationBridgeAndRetryHelperBoundsTransientFailures() {
        FrameInterpolationProviderBridge.reset()
        try {
            assertFalse(FrameInterpolationProviderBridge.isBootstrapSettled())
            HostPluginCoordinator().admit(" ", MEDIA_PROCESS)
            assertTrue(FrameInterpolationProviderBridge.isBootstrapSettled())

            val stubProvider = object : FrameRifePluginProvider {
                override val state: FrameRifeProviderState = FrameRifeProviderState.READY
                override val materializeCount: Int = 0
                override fun prepare(runtimeAbi: String?): FrameRifeProviderState = FrameRifeProviderState.READY
            }
            FrameInterpolationProviderBridge.install(stubProvider)
            MediaPluginUiStatus.clearLocalFramePluginBridge("com.bilab.plugin.unrelated")
            assertSame(stubProvider, FrameInterpolationProviderBridge.activeProvider())
            MediaPluginUiStatus.clearLocalFramePluginBridge(OFFICIAL_RIFE_PLUGIN_ID)
            assertNull(FrameInterpolationProviderBridge.activeProvider())
        } finally {
            FrameInterpolationProviderBridge.reset()
        }

        // Retries INDEX_UNAVAILABLE with bounded backoff and succeeds on third attempt.
        var unavailableCalls = 0
        val recordedDelays = mutableListOf<Long>()
        val recovered = HostPluginCoordinator.runBootstrapWithRetry(
            sleep = { recordedDelays += it }
        ) {
            unavailableCalls++
            if (unavailableCalls < 3) {
                PluginBootstrapResult(PluginBootstrapStatus.INDEX_UNAVAILABLE, "d".repeat(64))
            } else {
                PluginBootstrapResult(PluginBootstrapStatus.SUCCEEDED, "d".repeat(64))
            }
        }
        assertEquals(3, unavailableCalls)
        assertEquals(listOf(250L, 500L), recordedDelays)
        assertEquals(PluginBootstrapStatus.SUCCEEDED, recovered?.status)

        // Retries transient exception and succeeds on second attempt.
        var throwCalls = 0
        val afterThrow = HostPluginCoordinator.runBootstrapWithRetry(sleep = {}) {
            throwCalls++
            if (throwCalls == 1) throw IllegalStateException("provider restarting")
            PluginBootstrapResult(PluginBootstrapStatus.SUCCEEDED, "e".repeat(64))
        }
        assertEquals(2, throwCalls)
        assertEquals(PluginBootstrapStatus.SUCCEEDED, afterThrow?.status)

        // Non-transient digest mismatch must not retry.
        var mismatchCalls = 0
        val mismatchDelays = mutableListOf<Long>()
        val mismatch = HostPluginCoordinator.runBootstrapWithRetry(sleep = { mismatchDelays += it }) {
            mismatchCalls++
            PluginBootstrapResult(PluginBootstrapStatus.INDEX_DIGEST_MISMATCH, "f".repeat(64))
        }
        assertEquals(1, mismatchCalls)
        assertTrue(mismatchDelays.isEmpty())
        assertEquals(PluginBootstrapStatus.INDEX_DIGEST_MISMATCH, mismatch?.status)
    }

    private fun HostPluginCoordinator.admit(digest: String, process: String) {
        acceptAuthorizedConfig(
            config = SnapshotHookConfigSource(mapOf(RemoteHookConfigContract.KEY_PLUGIN_INDEX_DIGEST to digest), 1L),
            targetPackage = MAIN_PROCESS,
            processName = process,
            hostClassLoader = javaClass.classLoader!!,
            modernRuntime = ModernHookRuntime(FakeXposedFramework().xposed)
        )
    }

    private companion object {
        const val MAIN_PROCESS = "tv.danmaku.bili"
        const val MEDIA_PROCESS = "$MAIN_PROCESS:ijkservice"
    }
}

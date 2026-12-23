// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.plugin

import com.Bilibili_Innocent_Lab.xposedmodule.hook.config.SnapshotHookConfigSource
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.interpolation.FrameInterpolationProviderBridge
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.interpolation.FrameRifePluginProvider
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.interpolation.FrameRifeProviderState
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.interpolation.OFFICIAL_RIFE_PLUGIN_ID
import com.Bilibili_Innocent_Lab.xposedmodule.hook.modern.FakeXposedFramework
import com.Bilibili_Innocent_Lab.xposedmodule.hook.modern.ModernHookRuntime
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.runtime.HostPluginCoordinator
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.runtime.PluginBootstrapResult
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.runtime.PluginBootstrapStatus
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.state.MediaPluginUiStatus
import com.Bilibili_Innocent_Lab.xposedmodule.settings.remote.RemoteHookConfigContract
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
        coordinator.admit(" ", MAIN_PROCESS)
        assertNull(coordinator.prepareContentPipeline())
        assertNull(coordinator.currentAgentTools())
        assertFalse(coordinator.suppressionChecker().invoke("comment.ai_rule"))

        coordinator.admit("a".repeat(64), MAIN_PROCESS)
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
        assertNull(coordinator.prepareContentPipeline())

        coordinator.admit("b".repeat(64), MAIN_PROCESS)
        assertNull(coordinator.prepareContentPipeline())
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

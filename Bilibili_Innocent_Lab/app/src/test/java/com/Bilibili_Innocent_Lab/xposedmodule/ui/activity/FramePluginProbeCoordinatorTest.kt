// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.Bilibili_Innocent_Lab.xposedmodule.ui.activity

import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.interpolation.FrameGpuCapabilities
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.interpolation.FrameGpuCapabilityProbe
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.interpolation.FrameGpuProbeResult
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.interpolation.OFFICIAL_RIFE_PLUGIN_ID
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.state.MediaPluginStatusSnapshot
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.state.MediaPluginUiState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class FramePluginProbeCoordinatorTest {

    private fun packRaw(
        vendorId: Int,
        subgroupSize: Int = 64,
        flags: Long
    ): Long = flags or ((subgroupSize.toLong() and 0xFFL) shl 16) or ((vendorId.toLong() and 0xFFFFFFFFL) shl 32)

    private fun adrenoCapabilities(qcomLibraryReady: Boolean = true): FrameGpuCapabilities =
        FrameGpuCapabilityProbe.unpack(
            raw = packRaw(
                vendorId = 0x5143,
                flags = FrameGpuCapabilityProbe.FLAG_VULKAN_AVAILABLE or
                    FrameGpuCapabilityProbe.FLAG_VULKAN_COMPUTE or
                    FrameGpuCapabilityProbe.FLAG_QCOM_BLOCK_MATCH or
                    FrameGpuCapabilityProbe.FLAG_SHADER_FP16
            ),
            qcomLibraryReady = qcomLibraryReady,
            supportedRuntimeAbi = true
        )

    private fun cpuOnlyCapabilities(): FrameGpuCapabilities =
        FrameGpuCapabilityProbe.unpack(
            raw = packRaw(
                vendorId = 0x1AE0,
                subgroupSize = 0,
                flags = FrameGpuCapabilityProbe.FLAG_VULKAN_AVAILABLE
            ),
            qcomLibraryReady = false,
            supportedRuntimeAbi = true
        )

    private fun snapshot(
        state: MediaPluginUiState,
        inspectError: String? = null
    ): MediaPluginStatusSnapshot = MediaPluginStatusSnapshot(
        pluginId = OFFICIAL_RIFE_PLUGIN_ID,
        state = state,
        versionName = if (state == MediaPluginUiState.NOT_INSTALLED) null else "1.1.1",
        runtimeAbi = "arm64-v8a",
        inspectError = inspectError
    )

    @Test
    fun coalescesConcurrentRefreshesAndUpgradesForceProbeWithoutDroppingWork() {
        val coordinator = FramePluginProbeCoordinator()
        val provider = Any()
        val readyCaps = adrenoCapabilities(qcomLibraryReady = true)

        val first = coordinator.requestRefresh(forceProbe = false)
        assertNotNull(first)
        assertFalse(first!!.forceProbe)
        assertTrue(coordinator.isInFlight())
        assertFalse(coordinator.hasPendingRefresh())

        // Multiple triggers while in-flight coalesce into one pending wave; forceProbe only upgrades.
        assertNull(coordinator.requestRefresh(forceProbe = false))
        assertTrue(coordinator.hasPendingRefresh())
        assertNull(coordinator.requestRefresh(forceProbe = true))
        assertNull(coordinator.requestRefresh(forceProbe = false))

        val firstCompletion = coordinator.complete(
            token = first.token,
            pluginSnapshot = snapshot(MediaPluginUiState.READY),
            probeResult = FrameGpuProbeResult.Ready(readyCaps),
            provider = provider
        )
        assertTrue(firstCompletion.accepted)
        assertEquals(readyCaps, firstCompletion.state.capabilities)
        assertTrue(firstCompletion.state.probeFinished)
        val followUp = firstCompletion.nextRequest
        assertNotNull("Coalesced refresh must dispatch one trailing wave", followUp)
        assertTrue("Upgraded forceProbe intent must be preserved", followUp!!.forceProbe)
        assertTrue(followUp.token > first.token)
        assertTrue(coordinator.isInFlight())
        assertFalse(coordinator.hasPendingRefresh())

        val secondCompletion = coordinator.complete(
            token = followUp.token,
            pluginSnapshot = snapshot(MediaPluginUiState.READY),
            probeResult = FrameGpuProbeResult.Ready(readyCaps),
            provider = provider
        )
        assertTrue(secondCompletion.accepted)
        assertNull(secondCompletion.nextRequest)
        assertFalse(coordinator.isInFlight())
        assertFalse(coordinator.hasPendingRefresh())
    }

    @Test
    fun invalidatePrunesStaleTokenBeforeTaskExecutionAndRejectsLateCompletion() {
        val coordinator = FramePluginProbeCoordinator()
        val provider = Any()
        val readyCaps = adrenoCapabilities()

        val first = requireNotNull(coordinator.requestRefresh(forceProbe = false))
        assertNull(coordinator.requestRefresh(forceProbe = true))
        assertTrue(coordinator.hasPendingRefresh())

        var queuedRunnable: (() -> Unit)? = null
        var taskExecuted = false
        val submitted = coordinator.submitWithGuard(
            token = first.token,
            submit = { runnable ->
                queuedRunnable = runnable
                true
            }
        ) {
            taskExecuted = true
        }
        assertTrue(submitted)
        assertNotNull(queuedRunnable)

        val nextGen = coordinator.invalidate()
        assertTrue(nextGen > first.token)
        assertFalse(coordinator.isCurrent(first.token))
        assertFalse(coordinator.isInFlight())
        assertFalse(coordinator.hasPendingRefresh())

        // Deferred runnable captured prior to invalidate must prune before invoking task().
        queuedRunnable!!.invoke()
        assertFalse("Stale runnable must be pruned before bind/probe", taskExecuted)

        // Direct submitWithGuard with stale token must not even invoke submit().
        var submitInvoked = false
        assertFalse(
            coordinator.submitWithGuard(
                token = first.token,
                submit = {
                    submitInvoked = true
                    true
                }
            ) {
                taskExecuted = true
            }
        )
        assertFalse(submitInvoked)
        assertFalse(taskExecuted)

        // Late complete/fail from invalidated token must be ignored cleanly.
        val lateComplete = coordinator.complete(
            token = first.token,
            pluginSnapshot = snapshot(MediaPluginUiState.READY),
            probeResult = FrameGpuProbeResult.Ready(readyCaps),
            provider = provider
        )
        assertFalse(lateComplete.accepted)
        assertNull(lateComplete.nextRequest)
        assertNull(coordinator.currentState().capabilities)

        val lateFail = coordinator.fail(token = first.token, errorReason = "late_io")
        assertFalse(lateFail.accepted)
        assertFalse(coordinator.isInFlight())
    }

    @Test
    fun submitWithGuardResetsInFlightOnFalseOrExceptionAndPreservesCachedCapabilities() {
        // 1. Cold start: submit returning false resets inFlight, clears pending, and avoids deadlock.
        val coldCoordinator = FramePluginProbeCoordinator()
        val req1 = requireNotNull(coldCoordinator.requestRefresh(forceProbe = false))
        assertNull(coldCoordinator.requestRefresh(forceProbe = true))

        var rejectedCompletion: FramePluginProbeCompletion? = null
        var taskRan = false
        val accepted = coldCoordinator.submitWithGuard(
            token = req1.token,
            submit = { false },
            errorReason = "executor_shutdown",
            onRejected = { rejectedCompletion = it }
        ) {
            taskRan = true
        }
        assertFalse(accepted)
        assertFalse(taskRan)
        assertFalse("Rejected submit must reset inFlight", coldCoordinator.isInFlight())
        assertFalse("Rejected submit must clear pendingRefresh to prevent retry storm", coldCoordinator.hasPendingRefresh())
        assertNotNull(rejectedCompletion)
        assertTrue(rejectedCompletion!!.accepted)
        assertTrue(rejectedCompletion!!.state.probeFinished)
        assertEquals(FrameGpuProbeResult.TransientFailure("executor_shutdown"), rejectedCompletion!!.state.probeResult)
        assertNull(rejectedCompletion!!.nextRequest)

        // Subsequent refresh after recovery is no longer wedged.
        val reqAfterReject = coldCoordinator.requestRefresh(forceProbe = false)
        assertNotNull(reqAfterReject)
        assertTrue(coldCoordinator.isInFlight())

        // 2. With existing valid Ready capabilities: rejected/throwing submit preserves cached caps and resets inFlight.
        val provider = Any()
        val readyCaps = adrenoCapabilities()
        val warmCoordinator = FramePluginProbeCoordinator(
            initialCapabilities = readyCaps,
            initialProvider = provider
        )
        val req2 = requireNotNull(warmCoordinator.requestRefresh(forceProbe = false))
        var warmRejected: FramePluginProbeCompletion? = null
        assertFalse(
            warmCoordinator.submitWithGuard(
                token = req2.token,
                submit = { false },
                onRejected = { warmRejected = it }
            ) {}
        )
        assertFalse(warmCoordinator.isInFlight())
        assertEquals(readyCaps, warmRejected?.state?.capabilities)
        assertTrue(warmRejected?.state?.preservedPreviousCapabilities == true)
        assertEquals("executor_rejected", warmRejected?.state?.lastTransientError)

        val req3 = requireNotNull(warmCoordinator.requestRefresh(forceProbe = true))
        var thrownRejected: FramePluginProbeCompletion? = null
        assertThrows(IllegalStateException::class.java) {
            warmCoordinator.submitWithGuard(
                token = req3.token,
                submit = { throw IllegalStateException("pool_closed") },
                onRejected = { thrownRejected = it }
            ) {}
        }
        assertFalse(warmCoordinator.isInFlight())
        assertEquals(readyCaps, thrownRejected?.state?.capabilities)
        assertEquals("IllegalStateException", thrownRejected?.state?.lastTransientError)
    }

    @Test
    fun transientFailuresPreserveSameProviderCapabilitiesButClearOnProviderChangeOrTerminalStates() {
        val providerA = Any()
        val providerB = Any()
        val fullAdreno = adrenoCapabilities(qcomLibraryReady = true)
        val qcomMissedAdreno = adrenoCapabilities(qcomLibraryReady = false)
        val cpuCaps = cpuOnlyCapabilities()

        val coordinator = FramePluginProbeCoordinator()
        val initReq = requireNotNull(coordinator.requestRefresh())
        val readyDone = coordinator.complete(
            token = initReq.token,
            pluginSnapshot = snapshot(MediaPluginUiState.READY),
            probeResult = FrameGpuProbeResult.Ready(fullAdreno),
            provider = providerA
        )
        assertEquals(fullAdreno, readyDone.state.capabilities)
        assertFalse(readyDone.state.preservedPreviousCapabilities)

        // 1. Transient GPU probe failure on SAME provider preserves valid capabilities.
        val transientReq = requireNotNull(coordinator.requestRefresh())
        val transientDone = coordinator.complete(
            token = transientReq.token,
            pluginSnapshot = snapshot(MediaPluginUiState.READY),
            probeResult = FrameGpuProbeResult.TransientFailure("vulkan_probe_incomplete"),
            provider = providerA
        )
        assertEquals(fullAdreno, transientDone.state.capabilities)
        assertTrue(transientDone.state.preservedPreviousCapabilities)
        assertEquals("vulkan_probe_incomplete", transientDone.state.lastTransientError)

        // 2. Repository inspectError on SAME provider preserves valid capabilities.
        val inspectErrReq = requireNotNull(coordinator.requestRefresh())
        val inspectErrDone = coordinator.complete(
            token = inspectErrReq.token,
            pluginSnapshot = snapshot(MediaPluginUiState.NOT_INSTALLED, inspectError = "IOException"),
            probeResult = null,
            provider = providerA
        )
        assertEquals(fullAdreno, inspectErrDone.state.capabilities)
        assertTrue(inspectErrDone.state.preservedPreviousCapabilities)
        assertEquals("IOException", inspectErrDone.state.lastTransientError)

        // 3. Transient QCOM library miss on SAME provider preserves full QCOM-ready capabilities.
        val qcomMissReq = requireNotNull(coordinator.requestRefresh())
        val qcomMissDone = coordinator.complete(
            token = qcomMissReq.token,
            pluginSnapshot = snapshot(MediaPluginUiState.READY),
            probeResult = FrameGpuProbeResult.Ready(qcomMissedAdreno),
            provider = providerA
        )
        assertEquals(fullAdreno, qcomMissDone.state.capabilities)
        assertTrue(qcomMissDone.state.capabilities!!.qcomMotionSupported)
        assertTrue(qcomMissDone.state.preservedPreviousCapabilities)
        assertEquals("transient_qcom_library_miss", qcomMissDone.state.lastTransientError)

        // 4. fail() on SAME provider retains prior snapshot + capabilities and drains pending refresh.
        val failReq = requireNotNull(coordinator.requestRefresh())
        assertNull(coordinator.requestRefresh(forceProbe = true))
        val failDone = coordinator.fail(
            token = failReq.token,
            errorReason = "unexpected_io",
            pluginSnapshot = null,
            provider = providerA
        )
        assertTrue(failDone.accepted)
        assertEquals(fullAdreno, failDone.state.capabilities)
        assertNotNull(failDone.state.pluginSnapshot)
        assertEquals("unexpected_io", failDone.state.lastTransientError)
        val afterFailNext = requireNotNull(failDone.nextRequest)
        assertTrue(afterFailNext.forceProbe)

        // 5. Transient failure on DIFFERENT provider must NOT reuse providerA's capabilities.
        val diffProviderDone = coordinator.complete(
            token = afterFailNext.token,
            pluginSnapshot = snapshot(MediaPluginUiState.READY),
            probeResult = FrameGpuProbeResult.TransientFailure("vulkan_probe_zero"),
            provider = providerB
        )
        assertNull(diffProviderDone.state.capabilities)
        assertFalse(diffProviderDone.state.preservedPreviousCapabilities)
        assertEquals(FrameGpuProbeResult.TransientFailure("vulkan_probe_zero"), diffProviderDone.state.probeResult)

        // Re-establish providerA Ready, then verify RestartRequired / HardwareUnsupported / Disabled clear old Ready state.
        val reReadyReq = requireNotNull(coordinator.requestRefresh())
        coordinator.complete(
            token = reReadyReq.token,
            pluginSnapshot = snapshot(MediaPluginUiState.READY),
            probeResult = FrameGpuProbeResult.Ready(fullAdreno),
            provider = providerA
        )

        val restartReq = requireNotNull(coordinator.requestRefresh())
        val restartDone = coordinator.complete(
            token = restartReq.token,
            pluginSnapshot = snapshot(MediaPluginUiState.READY),
            probeResult = FrameGpuProbeResult.RestartRequired("native_digest_changed"),
            provider = providerA
        )
        assertNull(restartDone.state.capabilities)
        assertEquals(FrameGpuProbeResult.RestartRequired("native_digest_changed"), restartDone.state.probeResult)
        assertFalse(restartDone.state.preservedPreviousCapabilities)

        val hwReq = requireNotNull(coordinator.requestRefresh())
        val hwDone = coordinator.complete(
            token = hwReq.token,
            pluginSnapshot = snapshot(MediaPluginUiState.READY),
            probeResult = FrameGpuProbeResult.HardwareUnsupported(cpuCaps),
            provider = providerA
        )
        assertEquals(cpuCaps, hwDone.state.capabilities)
        assertEquals(FrameGpuProbeResult.HardwareUnsupported(cpuCaps), hwDone.state.probeResult)

        val disabledReq = requireNotNull(coordinator.requestRefresh())
        val disabledDone = coordinator.complete(
            token = disabledReq.token,
            pluginSnapshot = snapshot(MediaPluginUiState.DISABLED),
            probeResult = null,
            provider = providerA
        )
        assertNull(disabledDone.state.capabilities)
        assertEquals(FrameGpuProbeResult.PluginUnavailable("DISABLED"), disabledDone.state.probeResult)
    }
}

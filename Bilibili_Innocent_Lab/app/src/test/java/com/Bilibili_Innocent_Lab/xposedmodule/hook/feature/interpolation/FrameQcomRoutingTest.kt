// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.interpolation

import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.PlayerCodecForcePolicy
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.visual.VisualHdrConfig
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.visual.VisualHdrScope
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.visual.VisualHdrStrength
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.visual.VisualSrConfig
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.visual.VisualStreamEligibility
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.state.MediaPluginUiStatus
import com.bilab.plugin.api.spi.PluginFrameQcomFactory
import com.bilab.plugin.api.spi.PluginFrameReceipt
import com.bilab.plugin.api.spi.PluginFrameWindowBackend
import java.lang.reflect.InvocationTargetException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class FrameQcomRoutingTest {
    private fun packRaw(
        vendorId: Int,
        subgroupSize: Int = 0,
        flags: Long = 0L
    ): Long = flags or ((subgroupSize.toLong() and 0xFFL) shl 16) or ((vendorId.toLong() and 0xFFFFFFFFL) shl 32)

    private class FakeWindowBackend : PluginFrameWindowBackend {
        override fun capture(oesTexture: Int, transform: FloatArray, frameId: Long, ptsUs: Long): Any? = null
        override fun submit(leftFrame: Any, rightFrame: Any, deadlineNs: Long): Long = 0L
        override fun poll(): PluginFrameReceipt? = null
        override fun draw(frame: Any, width: Int, height: Int) = Unit
        override fun release(frame: Any) = Unit
        override fun close() = Unit
    }

    @Test
    fun rifeWindowKeepsEngineUntilRetirementActuallySucceeds() {
        var attempts = 0
        var releases = 0
        val lease = FrameWindowLease(AutoCloseable {
            attempts++
            if (attempts == 1) error("GPU retirement pending")
        }) { releases++ }
        assertThrows(IllegalStateException::class.java) { lease.close() }
        assertEquals(0, releases)
        lease.close()
        lease.close()
        assertEquals(2, attempts)
        assertEquals(1, releases)
    }

    @Test fun rgbPresenterTimeoutKeepsCaptureUntilTheOwnerDisconnectsAndRestores() {
        val events = mutableListOf<String>()
        var allowRestore = true
        var current = true
        val handoff = FrameRgbOutputHandoff({ current }, { events += "queue-disconnect" }, { events += "close" })
        fun ownerFinished() = handoff.restore(Unit) { events += "switch-output"; allowRestore }

        assertTrue(handoff.presenterUnavailable(redirected = true))
        assertEquals(listOf("queue-disconnect"), events)
        assertTrue(ownerFinished())
        assertEquals(listOf("queue-disconnect", "switch-output", "close"), events)

        events.clear()
        allowRestore = false
        assertTrue(handoff.presenterUnavailable(redirected = true))
        assertFalse(ownerFinished())
        assertEquals(listOf("queue-disconnect", "switch-output"), events)
        events.clear()
        assertTrue(handoff.presenterUnavailable(redirected = true))
        current = false  // stop or a new configure wins before the owner callback
        assertFalse(ownerFinished())
        assertEquals(listOf("queue-disconnect", "close"), events)

        events.clear()
        current = true
        assertFalse(handoff.presenterUnavailable(redirected = false))
        assertTrue(events.isEmpty())
        assertFalse(handoff.restore<Any>(null) { error("released decoder") })
        assertEquals(listOf("close"), events)
    }

    @Test fun interruptedRgbSetupUsesTheSameRollbackAsATimeout() {
        val latch = java.util.concurrent.CountDownLatch(1)
        try {
            Thread.currentThread().interrupt()
            assertFalse(latch.awaitFrameSetup(10_000))
            assertTrue(Thread.currentThread().isInterrupted)
        } finally {
            Thread.interrupted()
        }
    }

    @Test
    fun verifyGpuArchitectureAndAutoRouteStrategies() {
        // huawei maleoon vendor id maps cleanly and auto routes non-qcom gpus to rife without qcom bridge
        run {
            val maleoon = FrameGpuCapabilityProbe.unpack(
                packRaw(
                    vendorId = 0x19E5,
                    subgroupSize = 16,
                    flags = FrameGpuCapabilityProbe.FLAG_VULKAN_AVAILABLE or
                        FrameGpuCapabilityProbe.FLAG_VULKAN_COMPUTE or
                        FrameGpuCapabilityProbe.FLAG_VULKAN_AHB or
                        FrameGpuCapabilityProbe.FLAG_SHADER_FP16
                ),
                qcomLibraryReady = false,
                supportedRuntimeAbi = true
            )
            assertEquals(GpuArchitecture.HUAWEI_MALEOON, maleoon.architecture)
            assertFalse(maleoon.qcomMotionSupported)
            assertTrue(maleoon.rifeVulkanSupported)
            assertEquals(listOf(FrameInterpolationMode.RIFE), FrameInterpolationMode.supportedCandidates(maleoon))

            val adrenoMissingNamespace = FrameGpuCapabilityProbe.unpack(
                packRaw(
                    vendorId = 0x5143,
                    flags = FrameGpuCapabilityProbe.FLAG_VULKAN_AVAILABLE or
                        FrameGpuCapabilityProbe.FLAG_VULKAN_COMPUTE or
                        FrameGpuCapabilityProbe.FLAG_QCOM_BLOCK_MATCH
                ),
                qcomLibraryReady = false,
                supportedRuntimeAbi = true
            )
            assertEquals(GpuArchitecture.QUALCOMM_ADRENO, adrenoMissingNamespace.architecture)
            assertFalse(adrenoMissingNamespace.qcomMotionSupported)
            assertTrue(adrenoMissingNamespace.rifeVulkanSupported)

            val installer = FrameInterpolationFeatureInstaller(enabled = true, verificationAllowed = false, moduleApk = null)
            val autoPolicy = FrameInterpolationModePolicy(forceMode = false)
            for (caps in listOf(maleoon, adrenoMissingNamespace)) {
                val strategy = installer.resolveRouteStrategy(autoPolicy, caps)
                assertFalse(strategy.allowsQcom)
                assertTrue(strategy.allowsRife)
                assertFalse("Auto RIFE route must preserve frame budget fallback", strategy.bypassFrameBudget)
                assertEquals("auto:rife", strategy.logName)
            }
        }

        // auto mode enables qcom only when qcomMotionSupported is true and disables cpu software renderers
        run {
            val installer = FrameInterpolationFeatureInstaller(enabled = true, verificationAllowed = false, moduleApk = null)
            val autoPolicy = FrameInterpolationModePolicy(forceMode = false)

            val fullAdreno = FrameGpuCapabilityProbe.unpack(
                packRaw(
                    vendorId = 0x5143,
                    flags = FrameGpuCapabilityProbe.FLAG_VULKAN_AVAILABLE or
                        FrameGpuCapabilityProbe.FLAG_VULKAN_COMPUTE or
                        FrameGpuCapabilityProbe.FLAG_QCOM_BLOCK_MATCH
                ),
                qcomLibraryReady = true,
                supportedRuntimeAbi = true
            )
            assertSame(FramePlaybackRoutes.Strategy.Auto, installer.resolveRouteStrategy(autoPolicy, fullAdreno))

            val swiftShaderCpu = FrameGpuCapabilityProbe.unpack(
                packRaw(vendorId = 0x1AE0, flags = FrameGpuCapabilityProbe.FLAG_VULKAN_AVAILABLE),
                qcomLibraryReady = false,
                supportedRuntimeAbi = true
            )
            assertEquals(GpuArchitecture.UNAVAILABLE, swiftShaderCpu.architecture)
            assertFalse(swiftShaderCpu.rifeVulkanSupported)
            assertFalse(swiftShaderCpu.qcomMotionSupported)
            assertSame(FramePlaybackRoutes.Strategy.Unavailable, installer.resolveRouteStrategy(autoPolicy, swiftShaderCpu))
            assertSame(
                FramePlaybackRoutes.Strategy.Unavailable,
                installer.resolveRouteStrategy(FrameInterpolationModePolicy(forceMode = true, configuredMode = "rife"), swiftShaderCpu)
            )

            val fallbackOnNullProbe = installer.resolveRouteStrategy(autoPolicy, null)
            assertFalse(fallbackOnNullProbe.allowsQcom)
            assertTrue(fallbackOnNullProbe.allowsRife)
            assertFalse(fallbackOnNullProbe.bypassFrameBudget)

            val forcedRifeOnNullProbe = installer.resolveRouteStrategy(
                FrameInterpolationModePolicy(forceMode = true, configuredMode = "rife"),
                null
            )
            assertFalse(forcedRifeOnNullProbe.allowsQcom)
            assertTrue(forcedRifeOnNullProbe.allowsRife)
            assertTrue(forcedRifeOnNullProbe.bypassFrameBudget)
            assertEquals("forced:rife", forcedRifeOnNullProbe.logName)

            val forcedDefaultOnNullProbe = installer.resolveRouteStrategy(
                FrameInterpolationModePolicy(forceMode = true, configuredMode = ""),
                null
            )
            assertFalse(forcedDefaultOnNullProbe.allowsQcom)
            assertTrue(forcedDefaultOnNullProbe.allowsRife)
            assertTrue(forcedDefaultOnNullProbe.bypassFrameBudget)
            assertEquals("forced:rife", forcedDefaultOnNullProbe.logName)

            val forcedQcomOnNullProbe = installer.resolveRouteStrategy(
                FrameInterpolationModePolicy(forceMode = true, configuredMode = "qcom"),
                null
            )
            assertSame(FramePlaybackRoutes.Strategy.Unavailable, forcedQcomOnNullProbe)
        }

        // qcom library probe returns false on linkage errors from isolated classloader namespaces
        run {
            assertTrue(FrameGpuCapabilityProbe.probeQcomMotionLibraryWith { })
            assertFalse(FrameGpuCapabilityProbe.probeQcomMotionLibraryWith {
                throw UnsatisfiedLinkError("dlopen failed: libmeguviz_qcom_motion.so not found")
            })
            assertFalse(FrameGpuCapabilityProbe.probeQcomMotionLibraryWith {
                throw ExceptionInInitializerError(UnsatisfiedLinkError("isolated namespace"))
            })
            assertFalse(FrameGpuCapabilityProbe.probeQcomMotionLibraryWith {
                throw NoClassDefFoundError("Could not initialize class io.github.jichuo1.meguviz.media.QcomMotionNative")
            })
            assertFalse(FrameGpuCapabilityProbe.probeQcomMotionLibraryWith {
                throw ClassNotFoundException("io.github.jichuo1.meguviz.media.QcomMotionNative")
            })
        }
    }

    @Test
    fun verifyQcomBridgeFallbackAndEglPresentationTime() {
        // openQcomBackend retries async PBO when AHB throws VULKAN_QCOM_UNAVAILABLE_MESSAGE,
        // and only latches off QCOM when async PBO also fails or on LinkageError.
        run {
            FrameQcomBridge.resetQcomUnavailableForTest()
            try {
                val attempts = mutableListOf<Pair<Boolean, Boolean>>()
                val pboBackend = FakeWindowBackend()
                val (opened, usedAhb) = FrameQcomBridge.openQcomBackend(1920, 1080, tryAhb = true) { _, _, asyncReadback, useAhb ->
                    attempts += asyncReadback to useAhb
                    if (useAhb) throw IllegalStateException(FrameQcomBridge.VULKAN_QCOM_UNAVAILABLE_MESSAGE)
                    pboBackend
                }
                assertSame(pboBackend, opened)
                assertFalse(usedAhb)
                assertEquals(listOf(false to true, true to false), attempts)
                assertFalse(FrameQcomBridge.isQcomUnavailable())
            } finally {
                FrameQcomBridge.resetQcomUnavailableForTest()
            }

            try {
                val attempts = mutableListOf<Pair<Boolean, Boolean>>()
                val failure = assertThrows(IllegalStateException::class.java) {
                    FrameQcomBridge.openQcomBackend(1920, 1080, tryAhb = true) { _, _, asyncReadback, useAhb ->
                        attempts += asyncReadback to useAhb
                        throw IllegalStateException(FrameQcomBridge.VULKAN_QCOM_UNAVAILABLE_MESSAGE)
                    }
                }
                assertEquals(FrameQcomBridge.VULKAN_QCOM_UNAVAILABLE_MESSAGE, failure.message)
                assertEquals(listOf(false to true, true to false), attempts)
                assertTrue(FrameQcomBridge.isQcomUnavailable())

                assertThrows(IllegalStateException::class.java) {
                    FrameQcomBridge.openQcomBackend(1920, 1080, tryAhb = true) { _, _, asyncReadback, useAhb ->
                        attempts += asyncReadback to useAhb
                        FakeWindowBackend()
                    }
                }
                assertEquals(2, attempts.size)
            } finally {
                FrameQcomBridge.resetQcomUnavailableForTest()
            }

            try {
                val attempts = mutableListOf<Pair<Boolean, Boolean>>()
                assertThrows(ExceptionInInitializerError::class.java) {
                    FrameQcomBridge.openQcomBackend(1920, 1080, tryAhb = true) { _, _, asyncReadback, useAhb ->
                        attempts += asyncReadback to useAhb
                        throw ExceptionInInitializerError(UnsatisfiedLinkError("isolated namespace"))
                    }
                }
                assertEquals(listOf(false to true), attempts)
                assertTrue(FrameQcomBridge.isQcomUnavailable())
            } finally {
                FrameQcomBridge.resetQcomUnavailableForTest()
            }
        }

        // openQcomBackend falls back to async pbo only on compact luma AHB preflight failure
        run {
            FrameQcomBridge.resetQcomUnavailableForTest()
            try {
                val attempts = mutableListOf<Pair<Boolean, Boolean>>()
                val pboBackend = FakeWindowBackend()
                val (opened, usedAhb) = FrameQcomBridge.openQcomBackend(1920, 1080, tryAhb = true) { _, _, asyncReadback, useAhb ->
                    attempts += asyncReadback to useAhb
                    if (useAhb) throw IllegalStateException(FrameQcomBridge.COMPACT_LUMA_AHB_PREFLIGHT_FAILED_MESSAGE)
                    pboBackend
                }
                assertSame(pboBackend, opened)
                assertFalse(usedAhb)
                assertEquals(listOf(false to true, true to false), attempts)
                assertFalse(FrameQcomBridge.isQcomUnavailable())
            } finally {
                FrameQcomBridge.resetQcomUnavailableForTest()
            }
        }

        // FrameQcomEgl presentation time tracker handles unsupported extension and rejections non-fatally
        run {
            assertTrue(FrameQcomEgl.supportsPresentationTime("EGL_KHR_image EGL_ANDROID_presentation_time EGL_KHR_fence_sync"))
            assertFalse(FrameQcomEgl.supportsPresentationTime("EGL_KHR_image EGL_KHR_fence_sync"))
            assertTrue(FrameQcomEgl.supportsPresentationTime(null))

            val unsupported = FrameQcomEgl.PresentationTimeTracker()
            unsupported.configure("EGL_KHR_image")
            var invoked = false
            assertFalse(unsupported.apply { invoked = true; true })
            assertFalse(invoked)
            assertEquals(1L, unsupported.rejectedCount)

            val supported = FrameQcomEgl.PresentationTimeTracker()
            supported.configure("EGL_ANDROID_presentation_time")
            assertTrue(supported.apply { true })
            assertEquals(0L, supported.rejectedCount)
            assertFalse(supported.apply { false })
            assertEquals(1L, supported.rejectedCount)
            assertFalse(supported.apply { throw IllegalStateException("surface abandoned") })
            assertEquals(2L, supported.rejectedCount)
        }

        // Transient QCOM plugin not-ready error never latches qcomUnavailable and skips PBO retry.
        run {
            FrameQcomBridge.resetQcomUnavailableForTest()
            try {
                val attempts = mutableListOf<Pair<Boolean, Boolean>>()
                val failure = assertThrows(IllegalStateException::class.java) {
                    FrameQcomBridge.openQcomBackend(1920, 1080, tryAhb = true) { _, _, asyncReadback, useAhb ->
                        attempts += asyncReadback to useAhb
                        throw IllegalStateException(FrameQcomBridge.QCOM_PLUGIN_NOT_READY_MESSAGE)
                    }
                }
                assertEquals(FrameQcomBridge.QCOM_PLUGIN_NOT_READY_MESSAGE, failure.message)
                assertEquals(listOf(false to true), attempts)
                assertFalse(FrameQcomBridge.isQcomUnavailable())

                val readyBackend = FakeWindowBackend()
                val (opened, usedAhb) = FrameQcomBridge.openQcomBackend(1920, 1080, tryAhb = true) { _, _, asyncReadback, useAhb ->
                    attempts += asyncReadback to useAhb
                    readyBackend
                }
                assertSame(readyBackend, opened)
                assertTrue(usedAhb)
                assertEquals(2, attempts.size)
            } finally {
                FrameQcomBridge.resetQcomUnavailableForTest()
            }
        }

        // Cold-start bootstrap race guard: defer null-provider route publication until settled.
        run {
            FrameInterpolationProviderBridge.reset()
            try {
                assertFalse(FrameInterpolationProviderBridge.isBootstrapSettled())
                assertTrue(FrameInterpolationFeatureInstaller.shouldDeferRoutePublish(null, verifying = false, bootstrapSettled = false))
                assertFalse(FrameInterpolationFeatureInstaller.shouldDeferRoutePublish(null, verifying = true, bootstrapSettled = false))
                assertFalse(FrameInterpolationFeatureInstaller.shouldDeferRoutePublish(null, verifying = false, bootstrapSettled = true))

                val notified = mutableListOf<FrameRifePluginProvider?>()
                FrameInterpolationProviderBridge.addListener { notified += it }
                FrameInterpolationProviderBridge.markBootstrapSettled()
                assertTrue(FrameInterpolationProviderBridge.isBootstrapSettled())
                assertEquals(listOf<FrameRifePluginProvider?>(null), notified)

                FrameInterpolationProviderBridge.reset()
                assertFalse(FrameInterpolationProviderBridge.isBootstrapSettled())
            } finally {
                FrameInterpolationProviderBridge.reset()
            }
        }
    }

    @Test
    fun verifyDetailedGpuCapabilityProbeRetryCachingAndUnverifiedReprobeBounds() {
        fun fakeFactory(
            probeRaw: () -> Long,
            qcomAvailable: () -> Boolean = { true }
        ): PluginFrameQcomFactory = object : PluginFrameQcomFactory {
            override fun probeSurfaceExtent(surface: Any): IntArray? = null
            override fun probeGpuCapabilities(): Long = probeRaw()
            override fun isQcomAvailable(): Boolean = qcomAvailable()
            override fun openQcomWindow(
                width: Int,
                height: Int,
                asyncReadback: Boolean,
                useAhb: Boolean
            ): PluginFrameWindowBackend = FakeWindowBackend()
        }

        fun fakeProvider(
            factory: PluginFrameQcomFactory?,
            qcomState: () -> FrameRifeProviderState = {
                if (factory != null) FrameRifeProviderState.READY else FrameRifeProviderState.FAILED
            },
            qcomError: () -> String? = { null }
        ): FrameRifePluginProvider = object : FrameRifePluginProvider {
            override val state: FrameRifeProviderState = FrameRifeProviderState.READY
            override val materializeCount: Int = 0
            override fun qcomStatus(): FrameRifeProviderState = qcomState()
            override fun lastQcomError(): String? = qcomError()
            override fun prepare(runtimeAbi: String?): FrameRifeProviderState = FrameRifeProviderState.READY
            override fun prepareQcom(runtimeAbi: String?): PluginFrameQcomFactory? = factory
            override fun qcomFactoryOrNull(): PluginFrameQcomFactory? = factory
        }

        val adrenoRaw = packRaw(
            vendorId = 0x5143,
            subgroupSize = 64,
            flags = FrameGpuCapabilityProbe.FLAG_VULKAN_AVAILABLE or
                FrameGpuCapabilityProbe.FLAG_VULKAN_COMPUTE or
                FrameGpuCapabilityProbe.FLAG_QCOM_BLOCK_MATCH or
                FrameGpuCapabilityProbe.FLAG_SHADER_FP16
        )
        val cpuOnlyRaw = packRaw(
            vendorId = 0x1AE0,
            flags = FrameGpuCapabilityProbe.FLAG_VULKAN_AVAILABLE
        )

        FrameGpuCapabilityProbe.resetCache()
        FrameInterpolationProviderBridge.reset()
        try {
            // 1. Legacy frame_window.cpp bare 1L fails twice then recovers on 3rd attempt with bounded backoff.
            run {
                var calls = 0
                val delays = mutableListOf<Long>()
                val provider = fakeProvider(fakeFactory(probeRaw = {
                    calls++
                    if (calls <= 2) FrameGpuCapabilityProbe.FLAG_VULKAN_AVAILABLE else adrenoRaw
                }))
                FrameInterpolationProviderBridge.install(provider)
                val res = FrameGpuCapabilityProbe.probeDetailed(
                    provider = provider,
                    sleepMs = { delays += it },
                    runtimeAbi = "arm64-v8a"
                )
                assertTrue("Expected Ready after transient bare-1L recovery, got $res", res is FrameGpuProbeResult.Ready)
                assertEquals(3, calls)
                assertEquals(listOf(30L, 80L), delays)
                assertEquals(GpuArchitecture.QUALCOMM_ADRENO, (res as FrameGpuProbeResult.Ready).capabilities.architecture)
                assertTrue(res.capabilities.qcomMotionSupported)
                assertEquals(res.capabilities, FrameGpuCapabilityProbe.cached(provider))

                // Cached hit must not re-invoke native probe.
                val cachedRes = FrameGpuCapabilityProbe.probeDetailed(
                    provider = provider,
                    sleepMs = { delays += it },
                    runtimeAbi = "arm64-v8a"
                )
                assertEquals(res, cachedRes)
                assertEquals(3, calls)
            }

            // 2. Persistent bare 1L / 0L returns TransientFailure and NEVER populates negative cache.
            FrameGpuCapabilityProbe.resetCache()
            run {
                var returnRaw = FrameGpuCapabilityProbe.FLAG_VULKAN_AVAILABLE
                var calls = 0
                val delays = mutableListOf<Long>()
                val provider = fakeProvider(fakeFactory(probeRaw = {
                    calls++
                    returnRaw
                }))
                FrameInterpolationProviderBridge.install(provider)

                val bareOneRes = FrameGpuCapabilityProbe.probeDetailed(
                    provider = provider,
                    sleepMs = { delays += it },
                    runtimeAbi = "arm64-v8a"
                )
                assertEquals(FrameGpuProbeResult.TransientFailure("vulkan_probe_incomplete"), bareOneRes)
                assertEquals(listOf(30L, 80L), delays)
                assertNull("Transient bare-1L must never poison cache", FrameGpuCapabilityProbe.cached(provider))

                delays.clear()
                returnRaw = 0L
                val zeroRes = FrameGpuCapabilityProbe.probeDetailed(
                    provider = provider,
                    sleepMs = { delays += it },
                    runtimeAbi = "arm64-v8a"
                )
                assertEquals(FrameGpuProbeResult.TransientFailure("vulkan_probe_zero"), zeroRes)
                assertEquals(listOf(30L, 80L), delays)
                assertNull("Transient 0L must never poison cache", FrameGpuCapabilityProbe.cached(provider))

                // Once ICD recovers, next probe immediately transitions to Ready.
                delays.clear()
                returnRaw = adrenoRaw
                val recovered = FrameGpuCapabilityProbe.probeDetailed(
                    provider = provider,
                    sleepMs = { delays += it },
                    runtimeAbi = "arm64-v8a"
                )
                assertTrue(recovered is FrameGpuProbeResult.Ready)
                assertTrue(delays.isEmpty())
                assertEquals((recovered as FrameGpuProbeResult.Ready).capabilities, FrameGpuCapabilityProbe.cached(provider))
            }

            // 3. Verified non-compute / CPU-only device with non-zero vendorId maps to HardwareUnsupported without retry.
            FrameGpuCapabilityProbe.resetCache()
            run {
                val delays = mutableListOf<Long>()
                val provider = fakeProvider(fakeFactory(probeRaw = { cpuOnlyRaw }))
                FrameInterpolationProviderBridge.install(provider)
                val res = FrameGpuCapabilityProbe.probeDetailed(
                    provider = provider,
                    sleepMs = { delays += it },
                    runtimeAbi = "arm64-v8a"
                )
                assertTrue(res is FrameGpuProbeResult.HardwareUnsupported)
                assertTrue("Verified HardwareUnsupported must not trigger transient backoff", delays.isEmpty())
                assertEquals(
                    (res as FrameGpuProbeResult.HardwareUnsupported).capabilities,
                    FrameGpuCapabilityProbe.cached(provider)
                )
            }

            // 4. TOCTOU guard: concurrent clearLocalFramePluginBridge mid-probe must not crash locked probe or pollute active cache.
            FrameGpuCapabilityProbe.resetCache()
            run {
                var calls = 0
                val lockedProvider = fakeProvider(fakeFactory(probeRaw = {
                    calls++
                    MediaPluginUiStatus.clearLocalFramePluginBridge(OFFICIAL_RIFE_PLUGIN_ID)
                    adrenoRaw
                }))
                FrameInterpolationProviderBridge.install(lockedProvider)
                val res = FrameGpuCapabilityProbe.probeDetailed(
                    provider = lockedProvider,
                    sleepMs = {},
                    runtimeAbi = "arm64-v8a"
                )
                assertTrue("Locked provider probe must survive concurrent bridge clear, got $res", res is FrameGpuProbeResult.Ready)
                assertEquals(1, calls)
                assertNull(FrameInterpolationProviderBridge.activeProvider())
                assertNull("Cleared bridge must not retain stale provider cache", FrameGpuCapabilityProbe.cached())
                assertNull(FrameGpuCapabilityProbe.cached(lockedProvider))
            }

            // 5. LinkageError cause-chain & RESTART_REQUIRED evict stale cache and surface RestartRequired.
            FrameGpuCapabilityProbe.resetCache()
            run {
                val wrapped = RuntimeException(
                    "outer",
                    InvocationTargetException(UnsatisfiedLinkError("dlopen conflict"))
                )
                assertTrue(BilpRifePluginProvider.findLinkageErrorInCauseChain(wrapped) is UnsatisfiedLinkError)

                // Self-cycle and >8 depth cause chains must terminate cleanly without hanging.
                val selfCycle = object : RuntimeException("cycle") {
                    override val cause: Throwable get() = this
                }
                assertNull(BilpRifePluginProvider.findLinkageErrorInCauseChain(selfCycle))
                var deep: Throwable = UnsatisfiedLinkError("too-deep")
                repeat(10) { deep = RuntimeException("layer-$it", deep) }
                assertNull(BilpRifePluginProvider.findLinkageErrorInCauseChain(deep))

                var state = FrameRifeProviderState.READY
                var errDetail: String? = null
                var shouldThrowWrappedLinkage = false
                val provider = fakeProvider(
                    factory = fakeFactory(probeRaw = {
                        if (shouldThrowWrappedLinkage) throw wrapped
                        adrenoRaw
                    }),
                    qcomState = { state },
                    qcomError = { errDetail }
                )
                FrameInterpolationProviderBridge.install(provider)
                assertTrue(
                    FrameGpuCapabilityProbe.probeDetailed(provider, runtimeAbi = "arm64-v8a") is FrameGpuProbeResult.Ready
                )
                assertTrue(FrameGpuCapabilityProbe.cached(provider) != null)

                shouldThrowWrappedLinkage = true
                val linkageOutcome = FrameGpuCapabilityProbe.probeDetailed(
                    provider = provider,
                    forceRefresh = true,
                    runtimeAbi = "arm64-v8a"
                )
                assertTrue(linkageOutcome is FrameGpuProbeResult.RestartRequired)
                assertNull("RestartRequired must evict stale provider cache", FrameGpuCapabilityProbe.cached(provider))

                state = FrameRifeProviderState.RESTART_REQUIRED
                errDetail = "qcom_gpu_probe:UnsatisfiedLinkError"
                val lockedOutcome = FrameGpuCapabilityProbe.probeDetailed(provider, runtimeAbi = "arm64-v8a")
                assertEquals(FrameGpuProbeResult.RestartRequired("qcom_gpu_probe:UnsatisfiedLinkError"), lockedOutcome)
            }

            // 6. Host unverified reprobe policy enforces 5s cooldown and MAX_UNVERIFIED_REPROBES=3 cap.
            run {
                val interval = FrameInterpolationFeatureInstaller.UNVERIFIED_REPROBE_MIN_INTERVAL_NS
                assertTrue(FrameInterpolationFeatureInstaller.shouldAllowUnverifiedReprobe(0, 0L, 1_000L))
                assertFalse(FrameInterpolationFeatureInstaller.shouldAllowUnverifiedReprobe(0, 10_000L, 10_000L + interval - 1L))
                assertTrue(FrameInterpolationFeatureInstaller.shouldAllowUnverifiedReprobe(0, 10_000L, 10_000L + interval))
                assertTrue(
                    FrameInterpolationFeatureInstaller.shouldAllowUnverifiedReprobe(
                        FrameInterpolationFeatureInstaller.MAX_UNVERIFIED_REPROBES - 1,
                        10_000L,
                        10_000L + interval
                    )
                )
                assertFalse(
                    FrameInterpolationFeatureInstaller.shouldAllowUnverifiedReprobe(
                        FrameInterpolationFeatureInstaller.MAX_UNVERIFIED_REPROBES,
                        0L,
                        10_000L + interval
                    )
                )
            }
        } finally {
            MediaPluginUiStatus.resetLocalFrameProbeCacheForTest()
            FrameGpuCapabilityProbe.resetCache()
            FrameInterpolationProviderBridge.reset()
        }
    }

    @Test
    fun verifyChainedSrPreparedExtentAndSurfaceTextureRateAlias() {
        // Offscreen Surface(SurfaceTexture) compositor with SR enabled must expand prepared extent
        // so QCOM/RIFE+SR chaining activates instead of staying at native 480p buffer size.
        assertEquals(
            1704 to 960,
            FrameQcomBridge.resolvePreparedExtent(
                sourceWidth = 852,
                sourceHeight = 480,
                probedWindowExtent = 852 to 480,
                srEnabled = true,
                hasBackingSurfaceTexture = true,
                displayBounds = 1080 to 2340
            )
        )
        // Native 1080p on 1080p display keeps 1920x1080 regardless of enhance1080p;
        // 1080p on 1.5K display (1220x2712) expands to 2168x1220 when enhance1080p is ON and stays 1920x1080 when OFF.
        assertEquals(
            1920 to 1080,
            FrameQcomBridge.resolvePreparedExtent(
                sourceWidth = 1920,
                sourceHeight = 1080,
                probedWindowExtent = 1920 to 1080,
                srEnabled = true,
                hasBackingSurfaceTexture = true,
                displayBounds = 1080 to 2340,
                enhance1080p = true
            )
        )
        assertEquals(
            2168 to 1220,
            FrameQcomBridge.resolvePreparedExtent(
                sourceWidth = 1920,
                sourceHeight = 1080,
                probedWindowExtent = 1920 to 1080,
                srEnabled = true,
                hasBackingSurfaceTexture = true,
                displayBounds = 1220 to 2712,
                enhance1080p = true
            )
        )
        assertEquals(
            1920 to 1080,
            FrameQcomBridge.resolvePreparedExtent(
                sourceWidth = 1920,
                sourceHeight = 1080,
                probedWindowExtent = 1920 to 1080,
                srEnabled = true,
                hasBackingSurfaceTexture = true,
                displayBounds = 1220 to 2712,
                enhance1080p = false
            )
        )
        // 4K stays native passthrough even with SR & enhance1080p enabled.
        assertEquals(
            3840 to 2160,
            FrameQcomBridge.resolvePreparedExtent(
                sourceWidth = 3840,
                sourceHeight = 2160,
                probedWindowExtent = 3840 to 2160,
                srEnabled = true,
                hasBackingSurfaceTexture = true,
                displayBounds = 1440 to 3200,
                enhance1080p = true
            )
        )
        assertEquals(
            852 to 480,
            FrameQcomBridge.resolvePreparedExtent(
                sourceWidth = 852,
                sourceHeight = 480,
                probedWindowExtent = 852 to 480,
                srEnabled = false,
                hasBackingSurfaceTexture = true,
                displayBounds = 1080 to 2340
            )
        )
        // Standard SurfaceView (no backing SurfaceTexture) preserves probed display size.
        assertEquals(
            2340 to 1080,
            FrameQcomBridge.resolvePreparedExtent(
                sourceWidth = 852,
                sourceHeight = 480,
                probedWindowExtent = 2340 to 1080,
                srEnabled = true,
                hasBackingSurfaceTexture = false,
                displayBounds = 1080 to 2340
            )
        )

        // Main-process Surface(SurfaceTexture) alias must still read active player's playback speed.
        val ownership = FrameSurfaceOwnership<Any, Any>()
        val playerOwner = Any()
        val displaySurface = Any()
        val offscreenStSurface = Any()
        assertTrue(ownership.bind(playerOwner, displaySurface, inMainPlayer = true))
        ownership.updateSpeed(playerOwner, 2.0f, allowNew = true)
        assertEquals(1.0, ownership.rateReader(offscreenStSurface, allowServiceAlias = false)(), 1e-6)
        assertEquals(2.0, ownership.rateReader(offscreenStSurface, allowServiceAlias = true)(), 1e-6)
    }

    @Test
    fun verifySrChainStateTransitionsRotationCoverageAndCapabilityIsolation() {
        val srOn = VisualSrConfig(enabled = true)

        // Symmetric STANDBY <-> ACTIVE transitions across portrait mini-window and fullscreen resizes.
        assertFalse(FrameQcomBridge.canChainSrForExtent(FrameStatus.Backend.QCOM, 1280, 720, 1080, 608, srOn))
        assertTrue(FrameQcomBridge.canChainSrForExtent(FrameStatus.Backend.QCOM, 1280, 720, 2168, 1220, srOn))
        // QCOM requires out >= src for FBO 0 capture; RIFE allows 0.95..1.0 near-native 1080p.
        assertFalse(FrameQcomBridge.canChainSrForExtent(FrameStatus.Backend.QCOM, 1920, 1080, 1840, 1035, srOn))
        assertTrue(FrameQcomBridge.canChainSrForExtent(FrameStatus.Backend.RIFE, 1920, 1080, 1840, 1035, srOn))

        assertEquals(
            FrameQcomBridge.SrChainState.ACTIVE,
            FrameQcomBridge.transitionSrChainState(FrameQcomBridge.SrChainState.STANDBY, canChain = true)
        )
        assertEquals(
            FrameQcomBridge.SrChainState.STANDBY,
            FrameQcomBridge.transitionSrChainState(FrameQcomBridge.SrChainState.ACTIVE, canChain = false)
        )
        // FAULTED and DISABLED are absorbing (SR errors bypass SR without reviving or crashing VFI).
        assertEquals(
            FrameQcomBridge.SrChainState.FAULTED,
            FrameQcomBridge.transitionSrChainState(FrameQcomBridge.SrChainState.FAULTED, canChain = true)
        )
        assertEquals(
            FrameQcomBridge.SrChainState.DISABLED,
            FrameQcomBridge.transitionSrChainState(FrameQcomBridge.SrChainState.DISABLED, canChain = true)
        )

        // KEY_ROTATION 90/270 swaps coded width/height so SR & SurfaceTexture match upright display aspect.
        assertEquals(1920 to 1080, FrameCaptureBridge.applyRotationToExtent(1920, 1080, null))
        assertEquals(1920 to 1080, FrameCaptureBridge.applyRotationToExtent(1920, 1080, 0))
        assertEquals(1920 to 1080, FrameCaptureBridge.applyRotationToExtent(1920, 1080, 180))
        assertEquals(1080 to 1920, FrameCaptureBridge.applyRotationToExtent(1920, 1080, 90))
        assertEquals(1080 to 1920, FrameCaptureBridge.applyRotationToExtent(1920, 1080, 270))
        assertEquals(1080 to 1920, FrameCaptureBridge.applyRotationToExtent(1920, 1080, -90))

        // Pure-SR hook coverage does not require AudioTrack hooks, whereas interpolation still requires audio.ctor.
        val srMainRoles = setOf(
            "display", "op", "surface", "surface.holder", "surface.release", "speed",
            "configure", "start", "output.surface", "flush", "stop", "reset", "release"
        )
        assertTrue(FrameHookCoverage.complete(srMainRoles, playerProcess = false, audioRequired = false))
        assertFalse(FrameHookCoverage.complete(srMainRoles, playerProcess = false, audioRequired = true))
        assertTrue(FrameHookCoverage.complete(srMainRoles + "audio.ctor", playerProcess = false, audioRequired = true))

        // capabilityIds strictly isolates player_super_resolution from player_frame_interpolation.
        val srOnly = FrameInterpolationFeatureInstaller(enabled = false, verificationAllowed = false, moduleApk = null, srConfig = srOn)
        assertEquals(listOf(FrameInterpolationFeatureInstaller.SR_ID), srOnly.capabilityIds)
        val vfiOnly = FrameInterpolationFeatureInstaller(enabled = true, verificationAllowed = false, moduleApk = null, srConfig = VisualSrConfig.DISABLED)
        assertEquals(listOf(FrameInterpolationFeatureInstaller.ID), vfiOnly.capabilityIds)
        val both = FrameInterpolationFeatureInstaller(enabled = true, verificationAllowed = false, moduleApk = null, srConfig = srOn)
        assertEquals(listOf(FrameInterpolationFeatureInstaller.ID, FrameInterpolationFeatureInstaller.SR_ID), both.capabilityIds)
        val neither = FrameInterpolationFeatureInstaller(enabled = false, verificationAllowed = false, moduleApk = null, srConfig = VisualSrConfig.DISABLED)
        assertTrue(neither.capabilityIds.isEmpty())

        // Bounded SR metadata wait avoids infinite WaitForMedia loops when outputFormat omits color keys.
        val attempt = FramePlaybackRoutes.Attempt()
        repeat(VisualStreamEligibility.MAX_SR_METADATA_WAIT_ATTEMPTS) {
            assertTrue(attempt.waitForSrMetadata())
        }
        assertFalse(attempt.waitForSrMetadata())
    }

    @Test
    fun verifyAutoHdrCombinationsSurfaceIsolationDolbyVisionAndDecoderRacePolicy() {
        val srOn = VisualSrConfig(enabled = true)
        val hdrOn = VisualHdrConfig(
            enabled = true,
            scope = VisualHdrScope.FULLSCREEN_ONLY,
            strength = VisualHdrStrength.STANDARD
        )

        // 1. capabilityIds isolation across HDR-only, SR+HDR, FI+HDR, FI+SR+HDR, and all-off.
        val hdrOnly = FrameInterpolationFeatureInstaller(
            enabled = false,
            verificationAllowed = false,
            moduleApk = null,
            srConfig = VisualSrConfig.DISABLED,
            hdrConfig = hdrOn
        )
        assertEquals(listOf(FrameInterpolationFeatureInstaller.HDR_ID), hdrOnly.capabilityIds)

        val srAndHdr = FrameInterpolationFeatureInstaller(
            enabled = false,
            verificationAllowed = false,
            moduleApk = null,
            srConfig = srOn,
            hdrConfig = hdrOn
        )
        assertEquals(
            listOf(FrameInterpolationFeatureInstaller.SR_ID, FrameInterpolationFeatureInstaller.HDR_ID),
            srAndHdr.capabilityIds
        )

        val fiAndHdr = FrameInterpolationFeatureInstaller(
            enabled = true,
            verificationAllowed = false,
            moduleApk = null,
            srConfig = VisualSrConfig.DISABLED,
            hdrConfig = hdrOn
        )
        assertEquals(
            listOf(FrameInterpolationFeatureInstaller.ID, FrameInterpolationFeatureInstaller.HDR_ID),
            fiAndHdr.capabilityIds
        )

        val fiSrHdr = FrameInterpolationFeatureInstaller(
            enabled = true,
            verificationAllowed = false,
            moduleApk = null,
            srConfig = srOn,
            hdrConfig = hdrOn
        )
        assertEquals(
            listOf(
                FrameInterpolationFeatureInstaller.ID,
                FrameInterpolationFeatureInstaller.SR_ID,
                FrameInterpolationFeatureInstaller.HDR_ID
            ),
            fiSrHdr.capabilityIds
        )

        val allOff = FrameInterpolationFeatureInstaller(
            enabled = false,
            verificationAllowed = false,
            moduleApk = null,
            srConfig = VisualSrConfig.DISABLED,
            hdrConfig = VisualHdrConfig.DISABLED
        )
        assertTrue(allOff.capabilityIds.isEmpty())

        // 2. Surface eligibility strictly blocks non-HDR displays, backing SurfaceTexture, and
        //    cross-process :ijkservice external render surfaces (prevents 8-bit mis-promotion).
        val directHdr = FramePlaybackRoutes.evaluateHdrSurface(
            hdrConfig = hdrOn,
            displaySupportsHdr = true,
            hasBackingSurfaceTexture = false,
            isExternalRenderSurface = false
        )
        assertTrue(directHdr.hdrEligible)
        assertTrue(directHdr.directSurface)
        assertNull(directHdr.skipReason)

        val nonHdrDisplay = FramePlaybackRoutes.evaluateHdrSurface(
            hdrConfig = hdrOn,
            displaySupportsHdr = false,
            hasBackingSurfaceTexture = false,
            isExternalRenderSurface = false
        )
        assertFalse(nonHdrDisplay.hdrEligible)
        assertEquals("display_unsupported", nonHdrDisplay.skipReason)

        val externalRenderInIjkService = FramePlaybackRoutes.evaluateHdrSurface(
            hdrConfig = hdrOn,
            displaySupportsHdr = true,
            hasBackingSurfaceTexture = false,
            isExternalRenderSurface = true
        )
        assertFalse(externalRenderInIjkService.hdrEligible)
        assertFalse(externalRenderInIjkService.directSurface)
        assertEquals("external_render_surface", externalRenderInIjkService.skipReason)

        val backingStInMainProcess = FramePlaybackRoutes.evaluateHdrSurface(
            hdrConfig = hdrOn,
            displaySupportsHdr = true,
            hasBackingSurfaceTexture = true,
            isExternalRenderSurface = false
        )
        assertFalse(backingStInMainProcess.hdrEligible)
        assertFalse(backingStInMainProcess.directSurface)
        assertEquals("backing_surface_texture", backingStInMainProcess.skipReason)

        val disabledHdr = FramePlaybackRoutes.evaluateHdrSurface(
            hdrConfig = VisualHdrConfig.DISABLED,
            displaySupportsHdr = true,
            hasBackingSurfaceTexture = false,
            isExternalRenderSurface = false
        )
        assertFalse(disabledHdr.hdrEligible)
        assertNull(disabledHdr.skipReason)

        // 3. Visual-only backend selection covers HDR-only, SR-only, and SR+HDR cleanly.
        assertEquals("hdr-only", FramePlaybackRoutes.selectVisualOnlyBackend(srEnabled = false, hdrEligible = true))
        assertEquals("sr-only", FramePlaybackRoutes.selectVisualOnlyBackend(srEnabled = true, hdrEligible = false))
        assertEquals("sr+hdr", FramePlaybackRoutes.selectVisualOnlyBackend(srEnabled = true, hdrEligible = true))

        // 4. Stream eligibility: 4K SDR passes in HDR-only & SR+HDR, while Dolby Vision, PQ/HLG,
        //    Linear transfer, and unknown-metadata first frame (WAIT_FOR_MEDIA) are properly gated.
        val sdr4k = FrameHostMediaSignals.Values(
            mime = "video/hevc",
            colorStandard = 1, // COLOR_STANDARD_BT709
            colorTransfer = 3, // COLOR_TRANSFER_SDR_VIDEO
            profile = 1 // HEVCProfileMain (8-bit)
        )
        assertEquals(
            VisualStreamEligibility.AttachDecision.NATIVE_EXTENT,
            VisualStreamEligibility.evaluateAttach(
                configured = sdr4k,
                decoded = sdr4k,
                width = 3840,
                height = 2160,
                displayBounds = 1080 to 2400,
                protectedContent = false,
                secureDecoder = false,
                tunneled = false,
                config = srOn,
                hasOutputFormat = true,
                hdrActive = false
            )
        )
        assertEquals(
            VisualStreamEligibility.AttachDecision.ELIGIBLE,
            VisualStreamEligibility.evaluateAttach(
                configured = sdr4k,
                decoded = sdr4k,
                width = 3840,
                height = 2160,
                displayBounds = 1080 to 2400,
                protectedContent = false,
                secureDecoder = false,
                tunneled = false,
                config = VisualSrConfig.DISABLED,
                hasOutputFormat = true,
                hdrActive = true
            )
        )
        assertEquals(
            VisualStreamEligibility.AttachDecision.ELIGIBLE,
            VisualStreamEligibility.evaluateAttach(
                configured = sdr4k,
                decoded = sdr4k,
                width = 3840,
                height = 2160,
                displayBounds = 1080 to 2400,
                protectedContent = false,
                secureDecoder = false,
                tunneled = false,
                config = srOn,
                hasOutputFormat = true,
                hdrActive = true
            )
        )

        val dolbyVisionMime = FrameHostMediaSignals.Values(mime = "video/dolby-vision")
        assertEquals(
            VisualStreamEligibility.AttachDecision.INELIGIBLE_STREAM,
            VisualStreamEligibility.evaluateAttach(
                configured = dolbyVisionMime,
                decoded = dolbyVisionMime,
                width = 1920,
                height = 1080,
                displayBounds = 1080 to 2400,
                protectedContent = false,
                secureDecoder = false,
                tunneled = false,
                config = VisualSrConfig.DISABLED,
                hasOutputFormat = true,
                hdrActive = true
            )
        )
        val dolbyVisionCodec = FrameHostMediaSignals.Values(mime = "video/hevc", codecs = "dvh1.05.06")
        assertEquals(
            VisualStreamEligibility.AttachDecision.INELIGIBLE_STREAM,
            VisualStreamEligibility.evaluateAttach(
                configured = dolbyVisionCodec,
                decoded = dolbyVisionCodec,
                width = 1920,
                height = 1080,
                displayBounds = 1080 to 2400,
                protectedContent = false,
                secureDecoder = false,
                tunneled = false,
                config = srOn,
                hasOutputFormat = true,
                hdrActive = true
            )
        )
        val linearTransfer = FrameHostMediaSignals.Values(
            mime = "video/avc",
            colorStandard = 1,
            colorTransfer = 1 // COLOR_TRANSFER_LINEAR
        )
        assertEquals(
            VisualStreamEligibility.AttachDecision.INELIGIBLE_STREAM,
            VisualStreamEligibility.evaluateAttach(
                configured = linearTransfer,
                decoded = linearTransfer,
                width = 1920,
                height = 1080,
                displayBounds = 1080 to 2400,
                protectedContent = false,
                secureDecoder = false,
                tunneled = false,
                config = VisualSrConfig.DISABLED,
                hasOutputFormat = true,
                hdrActive = true
            )
        )
        val unknownInitial = FrameHostMediaSignals.Values(mime = "video/hevc")
        assertEquals(
            VisualStreamEligibility.AttachDecision.WAIT_FOR_MEDIA,
            VisualStreamEligibility.evaluateAttach(
                configured = unknownInitial,
                decoded = null,
                width = 1920,
                height = 1080,
                displayBounds = 1080 to 2400,
                protectedContent = false,
                secureDecoder = false,
                tunneled = false,
                config = VisualSrConfig.DISABLED,
                hasOutputFormat = false,
                hdrActive = true
            )
        )

        // 5. Render-layer & main-player option gating prevents leaking into Multi/Float/Pip/Panorama/Ad players.
        assertTrue(FrameInterpolationFeatureInstaller.shouldForceSurfaceViewRenderLayer(null, disallowedFlagActive = false))
        assertTrue(FrameInterpolationFeatureInstaller.shouldForceSurfaceViewRenderLayer("Single", disallowedFlagActive = false))
        assertFalse(FrameInterpolationFeatureInstaller.shouldForceSurfaceViewRenderLayer("Multi", disallowedFlagActive = false))
        assertFalse(FrameInterpolationFeatureInstaller.shouldForceSurfaceViewRenderLayer("FloatWindow", disallowedFlagActive = false))
        assertFalse(FrameInterpolationFeatureInstaller.shouldForceSurfaceViewRenderLayer("MiniPlayer", disallowedFlagActive = false))
        assertFalse(FrameInterpolationFeatureInstaller.shouldForceSurfaceViewRenderLayer("PipMode", disallowedFlagActive = false))
        assertFalse(FrameInterpolationFeatureInstaller.shouldForceSurfaceViewRenderLayer("StoryFeed", disallowedFlagActive = false))
        assertFalse(FrameInterpolationFeatureInstaller.shouldForceSurfaceViewRenderLayer("Panorama360", disallowedFlagActive = false))
        assertFalse(FrameInterpolationFeatureInstaller.shouldForceSurfaceViewRenderLayer("Single", disallowedFlagActive = true))

        assertTrue(FrameInterpolationFeatureInstaller.isDisallowedRenderLayerFlagGetterName("isPanoramic"))
        assertTrue(FrameInterpolationFeatureInstaller.isDisallowedRenderLayerFlagGetterName("isFloatWindow"))
        assertTrue(FrameInterpolationFeatureInstaller.isDisallowedRenderLayerFlagGetterName("getExternalRenderEnabled"))
        assertFalse(FrameInterpolationFeatureInstaller.isDisallowedRenderLayerFlagGetterName("getPlayerType"))

        assertTrue(
            FrameInterpolationFeatureInstaller.isMainPlayerOptionTarget(
                playerProcess = true,
                isServiceItemClient = false,
                inMainOp = false,
                inMainDisplay = false,
                trackedMainPlayerOwner = false
            )
        )
        assertTrue(
            FrameInterpolationFeatureInstaller.isMainPlayerOptionTarget(
                playerProcess = false,
                isServiceItemClient = true,
                inMainOp = false,
                inMainDisplay = false,
                trackedMainPlayerOwner = false
            )
        )
        assertFalse(
            FrameInterpolationFeatureInstaller.isMainPlayerOptionTarget(
                playerProcess = false,
                isServiceItemClient = false,
                inMainOp = false,
                inMainDisplay = false,
                trackedMainPlayerOwner = false
            )
        )
        assertTrue(
            FrameInterpolationFeatureInstaller.isMainPlayerOptionTarget(
                playerProcess = false,
                isServiceItemClient = false,
                inMainOp = false,
                inMainDisplay = false,
                trackedMainPlayerOwner = true
            )
        )

        // 6. Single-source PlayerCodecForcePolicy decoder-race helpers cover Long/Int/String and both keys.
        assertEquals(setOf("enable-decoder-race", "enable_decoder_race"), PlayerCodecForcePolicy.DECODER_RACE_KEYS)
        assertTrue(PlayerCodecForcePolicy.OPTION_KEYS.containsAll(PlayerCodecForcePolicy.DECODER_RACE_KEYS))
        assertEquals("enable-decoder-race", PlayerCodecForcePolicy.findActiveDecoderRaceKey { if (it == "enable-decoder-race") 1L else null })
        assertEquals("enable_decoder_race", PlayerCodecForcePolicy.findActiveDecoderRaceKey { if (it == "enable_decoder_race") 1 else null })
        assertEquals("enable-decoder-race", PlayerCodecForcePolicy.findActiveDecoderRaceKey { if (it == "enable-decoder-race") "1" else "0" })
        assertNull(PlayerCodecForcePolicy.findActiveDecoderRaceKey { 0L })
        assertEquals(0L, PlayerCodecForcePolicy.rewriteDecoderRaceOptionArg("enable-decoder-race", 1L))
        assertEquals(0, PlayerCodecForcePolicy.rewriteDecoderRaceOptionArg("enable_decoder_race", 1))
        assertEquals("0", PlayerCodecForcePolicy.rewriteDecoderRaceOptionArg("enable-decoder-race", "1"))
        assertNull(PlayerCodecForcePolicy.rewriteDecoderRaceOptionArg("enable-decoder-race", 0L))
        assertNull(PlayerCodecForcePolicy.rewriteDecoderRaceOptionArg("unrelated-option", 1L))
    }

    @Test
    fun verifyCadenceAlignmentColorInitRetiredAdvanceAndTransientQcomPolicy() {
        // 1. FrameQcomCadence handles 25fps (40_000_000ns) on 30fps default period (33_333_333ns) without 1ns truncation bug
        val cadence30 = FrameQcomCadence(33_333_333L)
        assertTrue(cadence30.matches(40_000_000L))
        assertFalse(cadence30.matches(16_666_667L))

        // 2. normalizeObservedCadence normalizes 24/25/30fps and rejects 60fps
        assertEquals(24, FrameQcomBridge.normalizeObservedCadence(longArrayOf(41_666_667L, 41_700_000L, 41_600_000L, 41_667_000L, 41_650_000L, 41_680_000L)))
        assertEquals(25, FrameQcomBridge.normalizeObservedCadence(longArrayOf(40_000_000L, 40_000_000L, 39_999_000L, 40_001_000L, 40_000_000L, 40_000_000L)))
        assertEquals(30, FrameQcomBridge.normalizeObservedCadence(longArrayOf(33_366_667L, 33_333_333L, 33_366_667L, 33_300_000L, 33_366_667L, 33_333_333L)))
        assertNull(FrameQcomBridge.normalizeObservedCadence(longArrayOf(16_666_667L, 16_666_667L, 16_666_667L, 16_666_667L, 16_666_667L, 16_666_667L)))

        // 3. Symmetric < 64px alignment tolerance vs genuine ABR resolution switch
        val bt709 = FrameHostMediaSignals.Values(
            mime = "video/hevc",
            colorStandard = 1, // COLOR_STANDARD_BT709
            colorTransfer = 3, // COLOR_TRANSFER_SDR_VIDEO
            colorRange = 2,    // COLOR_RANGE_LIMITED
            profile = 1        // HEVCProfileMain (8-bit)
        )
        val bt601Pal = FrameHostMediaSignals.Values(
            mime = "video/hevc",
            colorStandard = 4, // COLOR_STANDARD_BT601_PAL
            colorTransfer = 3, // COLOR_TRANSFER_SDR_VIDEO
            colorRange = 2,    // COLOR_RANGE_LIMITED
            profile = 1        // HEVCProfileMain (8-bit)
        )
        val pcmAudio = FrameMediaPolicy.Audio(
            output = FrameMediaPolicy.AudioOutput.PCM,
            offloaded = FrameMediaPolicy.Evidence.NO,
            tunneled = FrameMediaPolicy.Evidence.NO
        )
        assertEquals(
            FrameQcomBridge.RuntimeEligibility.Eligible,
            FrameQcomBridge.evaluateRuntimeEligibility(
                mode = FrameStatus.Backend.QCOM,
                sourceWidth = 1920,
                sourceHeight = 1080,
                configuredSource = bt709,
                input = null,
                output = bt709,
                audio = pcmAudio,
                outputWidth = 1920,
                outputHeight = 1088,
                initialColorStandard = 1,
                rawOutputWidth = 1920,
                rawOutputHeight = 1088
            )
        )
        assertEquals(
            FrameQcomBridge.RuntimeEligibility.SourceSizeChanged,
            FrameQcomBridge.evaluateRuntimeEligibility(
                mode = FrameStatus.Backend.QCOM,
                sourceWidth = 1920,
                sourceHeight = 1080,
                configuredSource = bt709,
                input = null,
                output = bt709,
                audio = pcmAudio,
                outputWidth = 1280,
                outputHeight = 720,
                initialColorStandard = 1,
                rawOutputWidth = 1280,
                rawOutputHeight = 720
            )
        )

        // 4. RIFE AHB initial color discovery after attach returns ColorInitialized (not wasting error budget)
        assertEquals(
            FrameQcomBridge.RuntimeEligibility.ColorInitialized,
            FrameQcomBridge.evaluateRuntimeEligibility(
                mode = FrameStatus.Backend.RIFE,
                sourceWidth = 1920,
                sourceHeight = 1080,
                configuredSource = bt601Pal,
                input = null,
                output = bt709,
                audio = pcmAudio,
                outputWidth = 1920,
                outputHeight = 1080,
                initialColorStandard = 4,
                outputColorInitializedBefore = false
            )
        )
        assertEquals(
            FrameQcomBridge.RuntimeEligibility.ColorChanged,
            FrameQcomBridge.evaluateRuntimeEligibility(
                mode = FrameStatus.Backend.RIFE,
                sourceWidth = 1920,
                sourceHeight = 1080,
                configuredSource = bt601Pal,
                input = null,
                output = bt709,
                audio = pcmAudio,
                outputWidth = 1920,
                outputHeight = 1080,
                initialColorStandard = 4,
                outputColorInitializedBefore = true
            )
        )

        // 5. retireQcom allows bounded source_size reattach; retireRifeWindow gives free one-time color_initialized reopen
        val qcomAttempt = FramePlaybackRoutes.Attempt()
        assertTrue(qcomAttempt.retireQcom("source_size", hadMidpoint = false, allowRifeFallback = false))
        assertTrue(qcomAttempt.retireQcom("source_size", hadMidpoint = false, allowRifeFallback = false))
        assertFalse(qcomAttempt.retireQcom("source_size", hadMidpoint = false, allowRifeFallback = false))

        val rifeAttempt = FramePlaybackRoutes.Attempt()
        assertTrue(rifeAttempt.claimRifeAhb(modelLoaded = true))
        rifeAttempt.retireRifeWindow("color_initialized", hadMidpoint = false)
        assertFalse(rifeAttempt.rifeAhbTried)
        assertTrue(rifeAttempt.claimRifeAhb(modelLoaded = true))
        // Second color_initialized must NOT loop forever
        rifeAttempt.retireRifeWindow("color_initialized", hadMidpoint = false)
        assertTrue(rifeAttempt.rifeAhbTried)

        // 6. Forced QCOM on Qualcomm transientQcomLibraryMiss must NOT silently switch to RIFE,
        // while Mali (!qcomBlockMatch) preserves backup-restore fallback to RIFE.
        val adrenoTransient = FrameGpuCapabilities(
            vulkanAvailable = true,
            vulkanCompute = true,
            qcomBlockMatch = true,
            qcomLibraryReady = false,
            qcomAhbZeroCopy = false,
            vulkanAhbZeroCopy = true,
            vulkanSyncFd = true,
            fp16 = true,
            subgroupOps = true,
            subgroupSize = 64,
            cooperativeMatrix = false,
            integerDotProduct = true,
            architecture = GpuArchitecture.QUALCOMM_ADRENO,
            supportedRuntimeAbi = true
        )
        assertTrue(adrenoTransient.transientQcomLibraryMiss)
        val forcedQcomPolicy = FrameInterpolationModePolicy(forceMode = true, configuredMode = "qcom")
        assertNull(forcedQcomPolicy.resolveForcedMode(adrenoTransient))

        val maliCaps = adrenoTransient.copy(
            qcomBlockMatch = false,
            architecture = GpuArchitecture.ARM_MALI
        )
        assertFalse(maliCaps.transientQcomLibraryMiss)
        assertEquals(FrameInterpolationMode.RIFE, forcedQcomPolicy.resolveForcedMode(maliCaps))

        // 7. FrameInterpolationProviderBridge deferred reprobe on bootstrap unavailable
        FrameInterpolationProviderBridge.reset()
        try {
            var reprobeCalls = 0
            FrameInterpolationProviderBridge.registerDeferredReprobe { reprobeCalls++ }
            FrameInterpolationProviderBridge.markBootstrapSettled(unavailable = true)
            assertTrue(FrameInterpolationProviderBridge.isBootstrapSettled())
            assertTrue(FrameInterpolationProviderBridge.isBootstrapUnavailable())
            assertTrue(FrameInterpolationProviderBridge.requestDeferredReprobe())
            assertEquals(1, reprobeCalls)
        } finally {
            FrameInterpolationProviderBridge.reset()
        }
    }
}

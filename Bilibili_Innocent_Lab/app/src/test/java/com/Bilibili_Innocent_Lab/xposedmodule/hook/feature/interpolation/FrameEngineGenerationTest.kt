// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.interpolation

import com.bilab.plugin.api.spi.PluginAhbWindowRequest
import com.bilab.plugin.api.spi.PluginFrameRifeEngine
import com.bilab.plugin.api.spi.PluginFrameWindowBackend
import java.io.File
import java.nio.ByteBuffer
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class FrameEngineGenerationTest {
    fun sessionCannotBorrowAReplacementEngineAfterDeviceLoss() {
        val holder = FrameInterpolationEngineHolder(File("module.apk"), File("cache"), { null }, { _, _ -> })
        val unprepared = holder.synthesizer()
        val state = holder.javaClass.getDeclaredField("state").apply { isAccessible = true }
        val current = holder.javaClass.getDeclaredField("backend").apply { isAccessible = true }
        current.set(holder, engine(1L))
        state.set(holder, FrameInterpolationEngineHolder.State.READY)
        val old = holder.synthesizer()
        state.set(holder, FrameInterpolationEngineHolder.State.FAILED)
        current.set(holder, null)
        assertEquals(FrameInterpolationBackend.Status.GPU_UNAVAILABLE, probe(old))

        current.set(holder, engine(2L))
        state.set(holder, FrameInterpolationEngineHolder.State.READY)
        assertEquals(FrameInterpolationBackend.Status.NOT_LOADED, probe(unprepared))
        assertEquals(FrameInterpolationBackend.Status.GPU_UNAVAILABLE, probe(old))
    }

    fun warmupFailureCanRetryWithoutClearingTheReplacementEnginesClaim() {
        val first = engine(1L)
        val replacement = engine(2L)
        val size = 640 to 360
        assertTrue(first.claimWarmup(size))
        assertFalse(first.claimWarmup(size))
        assertTrue(replacement.claimWarmup(size))
        first.finishWarmup(size, FrameInterpolationBackend.Status.INFERENCE_FAILED)
        assertTrue(first.claimWarmup(size))
        assertFalse(replacement.claimWarmup(size))
        replacement.finishWarmup(size, FrameInterpolationBackend.Status.OK)
        assertFalse(replacement.claimWarmup(size))
    }

    fun releaseIfIdleRespectsActiveSynthesizerAndResetsToIdle() {
        val holder = FrameInterpolationEngineHolder(File("module.apk"), File("cache"), { null }, { _, _ -> })
        assertFalse(holder.releaseIfIdle())
        val state = holder.javaClass.getDeclaredField("state").apply { isAccessible = true }
        val current = holder.javaClass.getDeclaredField("backend").apply { isAccessible = true }
        val byScaleField = holder.javaClass.getDeclaredField("measuredByScale").apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST")
        val byScale = byScaleField.get(holder) as MutableMap<Pair<Long, Int>, Double>
        byScale[1280L * 720L to 4] = 6.5
        current.set(holder, engine(0L))
        state.set(holder, FrameInterpolationEngineHolder.State.READY)
        assertTrue(byScale.isNotEmpty())

        val syn = holder.synthesizer()
        assertFalse(holder.releaseIfIdle())
        assertEquals(FrameInterpolationEngineHolder.State.READY, holder.state)
        assertTrue(byScale.isNotEmpty())

        syn.close()
        assertTrue(holder.releaseIfIdle())
        assertEquals(FrameInterpolationEngineHolder.State.IDLE, holder.state)
        assertTrue("releaseIfIdle must clear per-scale capability measurements", byScale.isEmpty())
        assertEquals(0.0, holder.inferenceMsFor(1280L * 720L), 0.001)
        assertFalse(holder.releaseIfIdle())
    }

    fun forcedModeDoesNotDropStandardClassWhenOnlyHighPassesBudget() {
        val logs = mutableListOf<String>()
        val holder = FrameInterpolationEngineHolder(
            moduleApk = File("module.apk"),
            hostCodeCache = File("cache"),
            modelSource = { null },
            log = { event, detail -> logs += "$event:$detail" },
            bypassFrameBudget = true
        )
        val probeEngine = timedEngine { width, _, flowScale ->
            when {
                width <= 1280 -> 30L // > 24ms budget even on 720p
                width <= 1920 -> if (flowScale == 8) 28L else 36L
                else -> 16L // 1440p passes budget
            }
        }
        val backendField = holder.javaClass.getDeclaredField("backend").apply { isAccessible = true }
        backendField.set(holder, probeEngine)
        assertTrue("remeasure failed: $logs", holder.remeasureCapability())
        assertEquals(1920L * 1080L, holder.capability.standard)
        assertEquals(2560L * 1440L, holder.capability.high)
        assertEquals(8, holder.standardFlowScale)
        assertTrue(
            FrameProcessingSize.choose(1920, 1080, holder.capability, 2400, 1080) != null
        )
    }

    fun autoModeRemeasuresStandardAfterHighBoostsClocksAndAllowsLowFlowFallback() {
        val holder = FrameInterpolationEngineHolder(
            moduleApk = File("module.apk"),
            hostCodeCache = File("cache"),
            modelSource = { null },
            log = { _, _ -> },
            bypassFrameBudget = false
        )
        var highMeasured = false
        val probeEngine = timedEngine { width, _, flowScale ->
            if (width >= 2560) {
                highMeasured = true
                15L
            } else if (!highMeasured) {
                32L // cold clock exceeds 24ms/26ms on initial 720p & 1080p pass
            } else if (width <= 1280) {
                if (flowScale == 4) 28L else 12L // 720p steps down to 1/6
            } else {
                if (flowScale == 8) 18L else 29L // 1080p steps down to 1/8
            }
        }
        val backendField = holder.javaClass.getDeclaredField("backend").apply { isAccessible = true }
        backendField.set(holder, probeEngine)
        assertTrue(holder.remeasureCapability())
        assertEquals(1920L * 1080L, holder.capability.standard)
        assertEquals(2560L * 1440L, holder.capability.high)
        assertEquals(6, holder.lowFlowScale)
        assertEquals(8, holder.standardFlowScale)
        assertEquals(6, holder.flowScaleFor(1280L * 720L))
        assertEquals(8, holder.flowScaleFor(1920L * 1080L))
        assertTrue(holder.inferenceMsFor(1280L * 720L) > 0.0)
        assertTrue(holder.inferenceMsFor(1920L * 1080L) > 0.0)
    }

    fun remeasures1080pEvenWhen720pPassedDegradedAndRuntimeLowFlowStepDownKeepsPositiveEstimate() {
        val holder = FrameInterpolationEngineHolder(
            moduleApk = File("module.apk"),
            hostCodeCache = File("cache"),
            modelSource = { null },
            log = { _, _ -> },
            bypassFrameBudget = false
        )
        var highMeasured = false
        val probeEngine = timedEngine { width, _, flowScale ->
            when {
                width >= 2560 -> {
                    highMeasured = true
                    14L
                }
                !highMeasured && width <= 1280 -> if (flowScale == 8) 16L else 30L // 720p cold-degraded to 1/8
                !highMeasured && width <= 1920 -> 34L // 1080p cold-fails all tiers
                width <= 1280 -> 10L // warm 720p passes at 1/4!
                else -> if (flowScale == 4) 18L else 12L // warm 1080p passes at 1/4!
            }
        }
        val backendField = holder.javaClass.getDeclaredField("backend").apply { isAccessible = true }
        backendField.set(holder, probeEngine)
        assertTrue(holder.remeasureCapability())
        assertEquals(1920L * 1080L, holder.capability.standard)
        assertEquals(2560L * 1440L, holder.capability.high)
        assertEquals(4, holder.lowFlowScale)
        assertEquals(4, holder.standardFlowScale)

        // 模拟运行期过载把 720p 光流从 1/4 降到 1/6（即便 1/6 从未直测），inferenceMsFor(720p) 不得退回 0.0。
        val byScaleField = holder.javaClass.getDeclaredField("measuredByScale").apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST")
        val byScale = byScaleField.get(holder) as MutableMap<Pair<Long, Int>, Double>
        byScale.remove(1280L * 720L to 6)
        val lowScaleField = holder.javaClass.getDeclaredField("lowFlowScale").apply { isAccessible = true }
        lowScaleField.setInt(holder, 6)
        assertTrue(holder.inferenceMsFor(1280L * 720L) > 0.0)
    }

    fun fp16ProbeInvalidModelFallsBackToFp32ForRgbAhbAndSubsequentPlaybacks() {
        val openedFlags = CopyOnWriteArrayList<Boolean>()
        val fp16Closed = AtomicInteger(0)
        val fp32Engines = CopyOnWriteArrayList<FrameInterpolationBackend>()
        val logs = CopyOnWriteArrayList<String>()
        val holder = FrameInterpolationEngineHolder(
            moduleApk = File("module.apk"),
            hostCodeCache = File("cache"),
            modelSource = { null },
            log = { event, detail -> logs += "$event:$detail" },
            nativePreparer = { FrameInterpolationNative.Status.READY },
            vulkanOpener = { fp16, _, _ ->
                openedFlags += fp16
                if (fp16) {
                    FrameInterpolationBackend.OpenResult(
                        FrameInterpolationBackend.Status.OK,
                        scriptedEngine(
                            onProbe = { _, _, _ -> FrameInterpolationBackend.Status.INVALID_MODEL },
                            onClose = { fp16Closed.incrementAndGet() }
                        )
                    )
                } else {
                    val fp32 = scriptedEngine(onProbe = { _, _, _ -> FrameInterpolationBackend.Status.OK })
                    fp32Engines += fp32
                    FrameInterpolationBackend.OpenResult(FrameInterpolationBackend.Status.OK, fp32)
                }
            }
        )
        try {
            awaitWarmUp(holder, windowOnly = false, FrameInterpolationEngineHolder.State.READY)
            assertEquals(listOf(true, false), openedFlags.toList())
            assertEquals(1, fp16Closed.get())
            assertSame(fp32Engines.first(), holder.windowEngine())
            assertEquals(1920L * 1080L, holder.capability.standard)
            assertEquals(2560L * 1440L, holder.capability.high)
            assertTrue("expected fp16.probe fallback log: $logs", logs.any { it == "engine.precision:fp16.probe=INVALID_MODEL retry=fp32" })

            // After idle release, the process-level FP16 disable latch must skip broken FP16 directly.
            assertTrue(holder.releaseIfIdle())
            awaitWarmUp(holder, windowOnly = true, FrameInterpolationEngineHolder.State.MODEL_READY)
            assertEquals(listOf(true, false, false), openedFlags.toList())
            assertSame(fp32Engines.last(), holder.windowEngine())
        } finally {
            holder.retire()
        }

        // Cold AHB-first (windowOnly = true) must also probe FP16 and fall back to FP32 before MODEL_READY.
        val ahbOpened = CopyOnWriteArrayList<Boolean>()
        val ahbFp16Closed = AtomicInteger(0)
        lateinit var ahbFp32Engine: FrameInterpolationBackend
        val ahbHolder = FrameInterpolationEngineHolder(
            moduleApk = File("module.apk"),
            hostCodeCache = File("cache"),
            modelSource = { null },
            log = { _, _ -> },
            nativePreparer = { FrameInterpolationNative.Status.READY },
            vulkanOpener = { fp16, _, _ ->
                ahbOpened += fp16
                if (fp16) {
                    FrameInterpolationBackend.OpenResult(
                        FrameInterpolationBackend.Status.OK,
                        scriptedEngine(
                            onProbe = { _, _, _ -> FrameInterpolationBackend.Status.INVALID_MODEL },
                            onClose = { ahbFp16Closed.incrementAndGet() }
                        )
                    )
                } else {
                    ahbFp32Engine = scriptedEngine(onProbe = { _, _, _ -> FrameInterpolationBackend.Status.OK })
                    FrameInterpolationBackend.OpenResult(FrameInterpolationBackend.Status.OK, ahbFp32Engine)
                }
            }
        )
        try {
            awaitWarmUp(ahbHolder, windowOnly = true, FrameInterpolationEngineHolder.State.MODEL_READY)
            assertEquals(listOf(true, false), ahbOpened.toList())
            assertEquals(1, ahbFp16Closed.get())
            assertSame(ahbFp32Engine, ahbHolder.windowEngine())
        } finally {
            ahbHolder.retire()
        }
    }

    fun healthyFp16ReusesProbeWarmupWithoutRedundant640x360Inference() {
        val openedFlags = CopyOnWriteArrayList<Boolean>()
        val probedSizes = CopyOnWriteArrayList<Pair<Int, Int>>()
        val holder = FrameInterpolationEngineHolder(
            moduleApk = File("module.apk"),
            hostCodeCache = File("cache"),
            modelSource = { null },
            log = { _, _ -> },
            capabilitySizes = listOf(1280 to 720),
            nativePreparer = { FrameInterpolationNative.Status.READY },
            vulkanOpener = { fp16, _, _ ->
                openedFlags += fp16
                FrameInterpolationBackend.OpenResult(
                    FrameInterpolationBackend.Status.OK,
                    scriptedEngine(onProbe = { w, h, _ ->
                        probedSizes += w to h
                        FrameInterpolationBackend.Status.OK
                    })
                )
            }
        )
        try {
            awaitWarmUp(holder, windowOnly = false, FrameInterpolationEngineHolder.State.READY)
            assertEquals(listOf(true), openedFlags.toList())
            assertEquals(1, probedSizes.count { it == FrameInterpolationEngineHolder.WARM_SIZES.last() })
            assertEquals(1, probedSizes.count { it == FrameInterpolationEngineHolder.WARM_SIZES.first() })
            assertEquals(1280L * 720L, holder.capability.standard)
        } finally {
            holder.retire()
        }
    }

    fun fp16ProbeAllocationFailureOrDeviceLossDoesNotFallbackToFp32OrExposeEngine() {
        // OOM / ALLOCATION_FAILED during probe must abort and retry LOAD rather than doubling VRAM with FP32.
        val oomOpened = CopyOnWriteArrayList<Boolean>()
        val oomClosed = AtomicInteger(0)
        val oomLogs = CopyOnWriteArrayList<String>()
        val oomHolder = FrameInterpolationEngineHolder(
            moduleApk = File("module.apk"),
            hostCodeCache = File("cache"),
            modelSource = { null },
            log = { event, detail -> oomLogs += "$event:$detail" },
            nativePreparer = { FrameInterpolationNative.Status.READY },
            vulkanOpener = { fp16, _, _ ->
                oomOpened += fp16
                FrameInterpolationBackend.OpenResult(
                    FrameInterpolationBackend.Status.OK,
                    scriptedEngine(
                        onProbe = { _, _, _ -> FrameInterpolationBackend.Status.ALLOCATION_FAILED },
                        onClose = { oomClosed.incrementAndGet() }
                    )
                )
            }
        )
        try {
            awaitWarmUp(oomHolder, windowOnly = true, FrameInterpolationEngineHolder.State.FAILED)
            assertEquals(listOf(true), oomOpened.toList())
            assertEquals(1, oomClosed.get())
            assertNull(oomHolder.windowEngine())
            assertTrue(oomHolder.recoveryPending())
            assertTrue(oomLogs.any { it == "engine.precision:fp16.probe=ALLOCATION_FAILED abort=retry" })
        } finally {
            oomHolder.retire()
        }

        // Transient Vulkan device loss during probe must retry LOAD without latching FP16 off.
        val lostOpened = CopyOnWriteArrayList<Boolean>()
        val lostClosed = AtomicInteger(0)
        var firstAttempt = true
        val lostHolder = FrameInterpolationEngineHolder(
            moduleApk = File("module.apk"),
            hostCodeCache = File("cache"),
            modelSource = { null },
            log = { _, _ -> },
            capabilitySizes = listOf(1280 to 720),
            nativePreparer = { FrameInterpolationNative.Status.READY },
            vulkanOpener = { fp16, _, _ ->
                lostOpened += fp16
                val loseThis = firstAttempt
                firstAttempt = false
                FrameInterpolationBackend.OpenResult(
                    FrameInterpolationBackend.Status.OK,
                    scriptedEngine(
                        onProbe = { _, _, _ ->
                            if (loseThis) FrameInterpolationBackend.Status.INFERENCE_FAILED
                            else FrameInterpolationBackend.Status.OK
                        },
                        isDeviceLost = { loseThis },
                        onClose = { lostClosed.incrementAndGet() }
                    )
                )
            }
        )
        try {
            awaitWarmUp(lostHolder, windowOnly = true, FrameInterpolationEngineHolder.State.FAILED)
            assertEquals(listOf(true), lostOpened.toList())
            assertEquals(1, lostClosed.get())
            assertTrue(lostHolder.recoveryPending())

            val retryDone = CountDownLatch(1)
            lostHolder.onPreparationChanged = {
                if (lostHolder.state == FrameInterpolationEngineHolder.State.MODEL_READY) retryDone.countDown()
            }
            assertTrue(lostHolder.retryIfDue(nowNs = System.nanoTime() + 60_000_000_000L, newPlayback = true))
            assertTrue("retry after device loss timed out", retryDone.await(10, TimeUnit.SECONDS))
            assertEquals(listOf(true, true), lostOpened.toList())
        } finally {
            lostHolder.retire()
        }
    }

    fun fp16CapabilityAllInferenceFailureFallsBackToFp32AfterScratchRelease() {
        val openedFlags = CopyOnWriteArrayList<Boolean>()
        val fp16Closed = AtomicInteger(0)
        val logs = CopyOnWriteArrayList<String>()
        lateinit var fp32Engine: FrameInterpolationBackend
        val holder = FrameInterpolationEngineHolder(
            moduleApk = File("module.apk"),
            hostCodeCache = File("cache"),
            modelSource = { null },
            log = { event, detail -> logs += "$event:$detail" },
            capabilitySizes = listOf(1280 to 720, 1920 to 1080),
            nativePreparer = { FrameInterpolationNative.Status.READY },
            vulkanOpener = { fp16, _, _ ->
                openedFlags += fp16
                if (fp16) {
                    FrameInterpolationBackend.OpenResult(
                        FrameInterpolationBackend.Status.OK,
                        scriptedEngine(
                            onProbe = { w, _, _ ->
                                if (w <= 854) FrameInterpolationBackend.Status.OK
                                else FrameInterpolationBackend.Status.INVALID_OUTPUT
                            },
                            onClose = { fp16Closed.incrementAndGet() }
                        )
                    )
                } else {
                    fp32Engine = scriptedEngine(onProbe = { _, _, _ -> FrameInterpolationBackend.Status.OK })
                    FrameInterpolationBackend.OpenResult(FrameInterpolationBackend.Status.OK, fp32Engine)
                }
            }
        )
        try {
            awaitWarmUp(holder, windowOnly = false, FrameInterpolationEngineHolder.State.READY)
            assertEquals(listOf(true, false), openedFlags.toList())
            assertEquals(1, fp16Closed.get())
            assertSame(fp32Engine, holder.windowEngine())
            assertEquals(1920L * 1080L, holder.capability.standard)
            assertTrue("expected capability fallback log: $logs", logs.any { it == "engine.precision:fp16.capability=INVALID_OUTPUT retry=fp32" })
        } finally {
            holder.retire()
        }
    }

    fun slowFp16ExceedingBudgetDoesNotTriggerFp32Fallback() {
        val openedFlags = CopyOnWriteArrayList<Boolean>()
        val logs = CopyOnWriteArrayList<String>()
        val holder = FrameInterpolationEngineHolder(
            moduleApk = File("module.apk"),
            hostCodeCache = File("cache"),
            modelSource = { null },
            log = { event, detail -> logs += "$event:$detail" },
            capabilitySizes = listOf(1280 to 720),
            bypassFrameBudget = false,
            nativePreparer = { FrameInterpolationNative.Status.READY },
            vulkanOpener = { fp16, _, _ ->
                openedFlags += fp16
                FrameInterpolationBackend.OpenResult(
                    FrameInterpolationBackend.Status.OK,
                    scriptedEngine(onProbe = { w, _, _ ->
                        if (w >= 1280) Thread.sleep(30L)
                        FrameInterpolationBackend.Status.OK
                    })
                )
            }
        )
        try {
            awaitWarmUp(holder, windowOnly = false, FrameInterpolationEngineHolder.State.FAILED)
            assertEquals(listOf(true), openedFlags.toList())
            assertTrue(holder.recoveryPending())
            assertTrue(logs.any { it == "engine.failed:capability" })
            assertFalse(logs.any { it.startsWith("engine.precision:fp16.capability=") })
        } finally {
            holder.retire()
        }
    }

    private fun awaitWarmUp(
        holder: FrameInterpolationEngineHolder,
        windowOnly: Boolean,
        expectedState: FrameInterpolationEngineHolder.State
    ) {
        val done = CountDownLatch(1)
        val signal = {
            if (holder.state == expectedState || holder.state == FrameInterpolationEngineHolder.State.FAILED) {
                done.countDown()
            }
        }
        holder.onReady = signal
        holder.onPreparationChanged = signal
        holder.warmUp(windowOnly = windowOnly)
        assertTrue(
            "timed out waiting for $expectedState (actual=${holder.state})",
            done.await(10, TimeUnit.SECONDS)
        )
        assertEquals(expectedState, holder.state)
    }

    private fun scriptedEngine(
        onProbe: (width: Int, height: Int, flowScale: Int) -> FrameInterpolationBackend.Status,
        isDeviceLost: () -> Boolean = { false },
        onClose: () -> Unit = {}
    ): FrameInterpolationBackend {
        val fakeEngine = object : PluginFrameRifeEngine {
            override fun process(
                left: ByteBuffer,
                right: ByteBuffer,
                output: ByteBuffer,
                width: Int,
                height: Int,
                alpha: Float,
                leftStride: Int,
                rightStride: Int,
                outputStride: Int,
                leftId: Long,
                rightId: Long,
                flowScale: Int
            ): Int = onProbe(width, height, flowScale).nativeValue

            override fun probeInterpolation(
                left: ByteBuffer,
                right: ByteBuffer,
                output: ByteBuffer,
                width: Int,
                height: Int,
                flowScale: Int,
                leftId: Long,
                rightId: Long
            ): Int = onProbe(width, height, flowScale).nativeValue

            override fun rgbaToRgb(rgba: ByteBuffer, width: Int, height: Int, rgbOut: ByteBuffer, outputStride: Int): Int = 0
            override fun isDuplicate(previous: ByteBuffer, current: ByteBuffer, width: Int, height: Int, stride: Int): Boolean = false
            override fun analyzeScene(left: ByteBuffer, right: ByteBuffer, width: Int, height: Int, stride: Int): Int = 0
            override fun unreliablePermille(): Int = 0
            override fun histogramPermille(): Int = 0
            override fun patchedTiles(): Int = 0
            override fun setMotionGuard(enabled: Boolean) = Unit
            override fun stageNanos(): LongArray = LongArray(3)
            override fun executionInfo(): String? = null
            override fun deviceLost(): Boolean = isDeviceLost()
            override fun openAhbWindow(
                request: PluginAhbWindowRequest,
                isCurrent: () -> Boolean,
                onProbeLog: (String) -> Unit
            ): PluginFrameWindowBackend? = null

            override fun nativeWorkerCpuNanos(): Long? = null
            override fun close() = onClose()
        }
        return FrameInterpolationBackend::class.java
            .getDeclaredConstructor(PluginFrameRifeEngine::class.java, Long::class.javaPrimitiveType)
            .apply { isAccessible = true }
            .newInstance(fakeEngine, 16L * 1024L * 1024L)
    }

    private fun timedEngine(delayMs: (width: Int, height: Int, flowScale: Int) -> Long): FrameInterpolationBackend {
        val fakeEngine = object : PluginFrameRifeEngine {
            override fun process(
                left: ByteBuffer,
                right: ByteBuffer,
                output: ByteBuffer,
                width: Int,
                height: Int,
                alpha: Float,
                leftStride: Int,
                rightStride: Int,
                outputStride: Int,
                leftId: Long,
                rightId: Long,
                flowScale: Int
            ): Int = FrameInterpolationBackend.Status.OK.nativeValue

            override fun probeInterpolation(
                left: ByteBuffer,
                right: ByteBuffer,
                output: ByteBuffer,
                width: Int,
                height: Int,
                flowScale: Int,
                leftId: Long,
                rightId: Long
            ): Int {
                val ms = delayMs(width, height, flowScale)
                if (ms > 0L) Thread.sleep(ms)
                return FrameInterpolationBackend.Status.OK.nativeValue
            }

            override fun rgbaToRgb(rgba: ByteBuffer, width: Int, height: Int, rgbOut: ByteBuffer, outputStride: Int): Int = 0
            override fun isDuplicate(previous: ByteBuffer, current: ByteBuffer, width: Int, height: Int, stride: Int): Boolean = false
            override fun analyzeScene(left: ByteBuffer, right: ByteBuffer, width: Int, height: Int, stride: Int): Int = 0
            override fun unreliablePermille(): Int = 0
            override fun histogramPermille(): Int = 0
            override fun patchedTiles(): Int = 0
            override fun setMotionGuard(enabled: Boolean) = Unit
            override fun stageNanos(): LongArray = LongArray(3)
            override fun executionInfo(): String? = null
            override fun deviceLost(): Boolean = false
            override fun openAhbWindow(
                request: PluginAhbWindowRequest,
                isCurrent: () -> Boolean,
                onProbeLog: (String) -> Unit
            ): PluginFrameWindowBackend? = null

            override fun nativeWorkerCpuNanos(): Long? = null
            override fun close() = Unit
        }
        return FrameInterpolationBackend::class.java
            .getDeclaredConstructor(PluginFrameRifeEngine::class.java, Long::class.javaPrimitiveType)
            .apply { isAccessible = true }
            .newInstance(fakeEngine, 16L * 1024L * 1024L)
    }

    private fun engine(@Suppress("UNUSED_PARAMETER") handle: Long): FrameInterpolationBackend {
        val fakeEngine = object : PluginFrameRifeEngine {
            override fun process(
                left: ByteBuffer,
                right: ByteBuffer,
                output: ByteBuffer,
                width: Int,
                height: Int,
                alpha: Float,
                leftStride: Int,
                rightStride: Int,
                outputStride: Int,
                leftId: Long,
                rightId: Long,
                flowScale: Int
            ): Int = FrameInterpolationBackend.Status.NOT_LOADED.nativeValue

            override fun probeInterpolation(
                left: ByteBuffer,
                right: ByteBuffer,
                output: ByteBuffer,
                width: Int,
                height: Int,
                flowScale: Int,
                leftId: Long,
                rightId: Long
            ): Int = FrameInterpolationBackend.Status.NOT_LOADED.nativeValue

            override fun rgbaToRgb(
                rgba: ByteBuffer,
                width: Int,
                height: Int,
                rgbOut: ByteBuffer,
                outputStride: Int
            ): Int = -1

            override fun isDuplicate(
                previous: ByteBuffer,
                current: ByteBuffer,
                width: Int,
                height: Int,
                stride: Int
            ): Boolean = false

            override fun analyzeScene(
                left: ByteBuffer,
                right: ByteBuffer,
                width: Int,
                height: Int,
                stride: Int
            ): Int = -1

            override fun unreliablePermille(): Int = 0
            override fun histogramPermille(): Int = 0
            override fun patchedTiles(): Int = 0
            override fun setMotionGuard(enabled: Boolean) = Unit
            override fun stageNanos(): LongArray = LongArray(3)
            override fun executionInfo(): String? = null
            override fun deviceLost(): Boolean = false
            override fun openAhbWindow(
                request: PluginAhbWindowRequest,
                isCurrent: () -> Boolean,
                onProbeLog: (String) -> Unit
            ): PluginFrameWindowBackend? = null

            override fun nativeWorkerCpuNanos(): Long? = null
            override fun close() = Unit
        }
        return FrameInterpolationBackend::class.java
            .getDeclaredConstructor(PluginFrameRifeEngine::class.java, Long::class.javaPrimitiveType)
            .apply { isAccessible = true }
            .newInstance(fakeEngine, 64L)
    }

    private fun probe(synthesizer: FrameInterpolationSession.Synthesizer): FrameInterpolationBackend.Status {
        val input = ByteBuffer.allocateDirect(3)
        return synthesizer.process(input, input, input, FrameBufferLedger.Format(1, 1, 3), 0.5f, 1L, 2L)
    }

    @org.junit.Test
    fun verifyAllCases() {
        fun runIsolated(block: (FrameEngineGenerationTest) -> Unit) {
            val s = FrameEngineGenerationTest()
            block(s)
        }
        runIsolated { s -> s.sessionCannotBorrowAReplacementEngineAfterDeviceLoss() }
        runIsolated { s -> s.warmupFailureCanRetryWithoutClearingTheReplacementEnginesClaim() }
        runIsolated { s -> s.releaseIfIdleRespectsActiveSynthesizerAndResetsToIdle() }
        runIsolated { s -> s.forcedModeDoesNotDropStandardClassWhenOnlyHighPassesBudget() }
        runIsolated { s -> s.autoModeRemeasuresStandardAfterHighBoostsClocksAndAllowsLowFlowFallback() }
        runIsolated { s -> s.remeasures1080pEvenWhen720pPassedDegradedAndRuntimeLowFlowStepDownKeepsPositiveEstimate() }
        runIsolated { s -> s.fp16ProbeInvalidModelFallsBackToFp32ForRgbAhbAndSubsequentPlaybacks() }
        runIsolated { s -> s.healthyFp16ReusesProbeWarmupWithoutRedundant640x360Inference() }
        runIsolated { s -> s.fp16ProbeAllocationFailureOrDeviceLossDoesNotFallbackToFp32OrExposeEngine() }
        runIsolated { s -> s.fp16CapabilityAllInferenceFailureFallsBackToFp32AfterScratchRelease() }
        runIsolated { s -> s.slowFp16ExceedingBudgetDoesNotTriggerFp32Fallback() }
        runIsolated { s -> s.warmUpUpgradesInFlightWindowOnlyAndPreservesModelReadyOnQueueFull() }
        runIsolated { s -> s.surfaceOwnershipFiltersInvalidSurfacesAndRetiredHolderStopsAdvancing() }
    }

    private fun warmUpUpgradesInFlightWindowOnlyAndPreservesModelReadyOnQueueFull() {
        val modelGate = CountDownLatch(1)
        val loadStarted = CountDownLatch(1)
        val readyLatch = CountDownLatch(1)
        val holder = FrameInterpolationEngineHolder(
            moduleApk = File("module.apk"),
            hostCodeCache = File("cache"),
            modelSource = { null },
            log = { _, _ -> },
            capabilitySizes = listOf(640 to 360),
            nativePreparer = { FrameInterpolationNative.Status.READY },
            vulkanOpener = { _, _, _ ->
                loadStarted.countDown()
                modelGate.await(3, TimeUnit.SECONDS)
                FrameInterpolationBackend.OpenResult(
                    FrameInterpolationBackend.Status.OK,
                    scriptedEngine(onProbe = { _, _, _ -> FrameInterpolationBackend.Status.OK })
                )
            }
        )
        try {
            holder.onReady = { readyLatch.countDown() }
            holder.warmUp(windowOnly = true)
            assertTrue(loadStarted.await(3, TimeUnit.SECONDS))
            // Upgrade while PREPARING(windowOnly = true) must not be dropped.
            holder.warmUp(windowOnly = false)
            modelGate.countDown()
            assertTrue(readyLatch.await(5, TimeUnit.SECONDS))
            assertEquals(FrameInterpolationEngineHolder.State.READY, holder.state)
        } finally {
            holder.retire()
        }

        // Queue full when upgrading MODEL_READY -> READY must preserve MODEL_READY instead of demoting to FAILED.
        val modelReadyLatch = CountDownLatch(1)
        val queueHolder = FrameInterpolationEngineHolder(
            moduleApk = File("module.apk"),
            hostCodeCache = File("cache"),
            modelSource = { null },
            log = { _, _ -> },
            capabilitySizes = listOf(640 to 360),
            nativePreparer = { FrameInterpolationNative.Status.READY },
            vulkanOpener = { _, _, _ ->
                FrameInterpolationBackend.OpenResult(
                    FrameInterpolationBackend.Status.OK,
                    scriptedEngine(onProbe = { _, _, _ -> FrameInterpolationBackend.Status.OK })
                )
            }
        )
        val blockQueue = CountDownLatch(1)
        val workerBusy = CountDownLatch(1)
        try {
            queueHolder.onPreparationChanged = { modelReadyLatch.countDown() }
            queueHolder.warmUp(windowOnly = true)
            assertTrue(modelReadyLatch.await(3, TimeUnit.SECONDS))
            assertEquals(FrameInterpolationEngineHolder.State.MODEL_READY, queueHolder.state)

            val executorField = queueHolder.javaClass.getDeclaredField("executor").apply { isAccessible = true }
            val exec = executorField.get(queueHolder) as java.util.concurrent.ThreadPoolExecutor
            exec.execute {
                workerBusy.countDown()
                blockQueue.await(3, TimeUnit.SECONDS)
            }
            assertTrue(workerBusy.await(3, TimeUnit.SECONDS))
            exec.execute { blockQueue.await(3, TimeUnit.SECONDS) }
            exec.execute { blockQueue.await(3, TimeUnit.SECONDS) }

            queueHolder.warmUp(windowOnly = false)
            assertEquals(FrameInterpolationEngineHolder.State.MODEL_READY, queueHolder.state)

            // Retired MODEL_READY holder must NOT return true from rifeCanAdvance() (prevents spin loop).
            val routes = FramePlaybackRoutes(
                rife = queueHolder,
                strategy = FramePlaybackRoutes.Strategy.Forced(FrameInterpolationMode.RIFE)
            )
            val attempt = FramePlaybackRoutes.Attempt()
            assertTrue(routes.rifeCanAdvance(attempt))
            queueHolder.retire()
            assertFalse(routes.rifeCanAdvance(attempt))
        } finally {
            blockQueue.countDown()
            queueHolder.retire()
        }
    }

    private fun surfaceOwnershipFiltersInvalidSurfacesAndRetiredHolderStopsAdvancing() {
        val validFlags = mutableMapOf("s1" to true, "s2" to true)
        val ownership = FrameSurfaceOwnership<Any, String>(surfaceValid = { validFlags[it] == true })
        val owner1 = Any()
        val owner2 = Any()
        assertTrue(ownership.bind(owner1, "s1", inMainPlayer = true))
        assertTrue(ownership.bind(owner2, "s2", inMainPlayer = true))
        assertFalse(ownership.hasSingleActiveSurface())

        // Invalidating s1 immediately restores unambiguous single active surface ownership for s2.
        validFlags["s1"] = false
        assertTrue(ownership.hasSingleActiveSurface())
        assertFalse(ownership.contains("s1"))
        assertTrue(ownership.contains("s2"))

        // Updating speed on owner2 works cleanly when owner1's surface is invalid.
        ownership.updateSpeed(owner2, 1.5f, allowNew = false)
        assertEquals(1.5, ownership.rateReader("s2", allowServiceAlias = false)(), 0.001)

        // Releasing owner2 (e.g., on reset/syncReset) clears active surface cleanly.
        ownership.release(owner2)
        assertFalse(ownership.hasActiveSurface())
    }
}

// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.interpolation

import com.bilab.plugin.api.spi.PluginAhbWindowRequest
import com.bilab.plugin.api.spi.PluginFrameRifeEngine
import com.bilab.plugin.api.spi.PluginFrameWindowBackend
import java.io.File
import java.nio.ByteBuffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
    }
}

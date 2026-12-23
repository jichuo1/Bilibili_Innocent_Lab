// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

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
        current.set(holder, engine(0L))
        state.set(holder, FrameInterpolationEngineHolder.State.READY)

        val syn = holder.synthesizer()
        assertFalse(holder.releaseIfIdle())
        assertEquals(FrameInterpolationEngineHolder.State.READY, holder.state)

        syn.close()
        assertTrue(holder.releaseIfIdle())
        assertEquals(FrameInterpolationEngineHolder.State.IDLE, holder.state)
        assertFalse(holder.releaseIfIdle())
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
    }
}

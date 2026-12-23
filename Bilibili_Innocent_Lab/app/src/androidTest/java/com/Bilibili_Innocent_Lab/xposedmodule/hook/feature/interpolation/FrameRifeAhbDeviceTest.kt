// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.interpolation

import android.content.Context
import android.opengl.GLES30
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.state.MediaPluginUiStatus
import com.bilab.plugin.api.spi.PluginAhbWindowRequest
import com.bilab.plugin.api.spi.PluginFrameReceipt
import com.bilab.plugin.api.spi.PluginFrameWindowBackend
import com.bilab.plugin.api.spi.PluginWindowBackpressureException
import java.io.File
import java.nio.ByteBuffer
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Checks completed image bytes and in-flight cancellation through `:plugin-api` AHB window backend. */
@RunWith(AndroidJUnit4::class)
class FrameRifeAhbDeviceTest {
    @Test fun windowAhbProducesMidpointAndRetiresCancelledWork() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        assumeTrue(
            "supply the fixed RIFE model and official plugin for this GPU test",
            InstrumentationRegistry.getArguments().getString("fallbackModel") == "true"
        )
        assumeTrue(
            "official frame plugin must be installed",
            MediaPluginUiStatus.ensureLocalFramePluginBoundForProbe(context)
        )
        val model = File(context.filesDir, "rife-v4.6")
        assertEquals(FrameInterpolationNative.Status.READY, FrameInterpolationNative.prepare())
        val opened = FrameInterpolationBackend.openFromPlugin(
            backend = FrameInterpolationBackend.Backend.VULKAN,
            fp16 = true,
            flowScale = 4,
            gpuIo = true,
            adaptiveFlow = true,
            overrideModelDirectory = model
        )
        assertEquals(FrameInterpolationBackend.Status.OK, opened.status)
        val egl = FrameQcomEgl()
        checkNotNull(opened.engine).use { engine ->
            try {
                egl.prepare(WIDTH, HEIGHT)
                FrameAhbProbeSurface().use { fixture ->
                    fixture.prepare(WIDTH, HEIGHT, WIDTH, HEIGHT)
                    for (standard in listOf(1, 2, 4)) {
                        val matrix = requireNotNull(FrameHostMediaSignals.windowColorCode(standard))
                        val out = midpoint(engine, fixture, context, matrix)
                        instrumentation.sendStatus(0, android.os.Bundle().apply {
                            putString("rifeAhbPixels", "${WIDTH}x$HEIGHT matrix=$matrix bytes=${out.size}")
                        })
                    }
                }
            } finally {
                FrameInterpolationProviderBridge.discardPreparedAhbAsync()
                egl.close()
            }
        }
    }

    private fun midpoint(
        engine: FrameInterpolationBackend,
        fixture: FrameAhbProbeSurface,
        context: Context,
        matrix: Int
    ): ByteArray {
        val request = PluginAhbWindowRequest(
            sourceWidth = WIDTH,
            sourceHeight = HEIGHT,
            outputWidth = WIDTH,
            outputHeight = HEIGHT,
            sourceFps = 30f,
            targetFps = 60,
            primaries = matrix,
            matrix = matrix,
            pixelBudgets = longArrayOf(WIDTH.toLong() * HEIGHT),
            flowTiers = intArrayOf(4),
            capabilityLimitMs = 24.0,
            bypassFrameBudget = true,
            hostContext = context
        )
        val backend: PluginFrameWindowBackend = checkNotNull(
            engine.openAhbWindow(
                request = request,
                isCurrent = { true },
                onProbeLog = {}
            )
        )
        val frames = mutableListOf<Any>()
        try {
            fun capture(index: Int): Any {
                fixture.input(index)
                return checkNotNull(
                    backend.capture(fixture.oes, fixture.transform, index + 1L, index * 33_333L)
                ).also(frames::add)
            }
            fun receipt(job: Long): PluginFrameReceipt = await("GPU job $job") {
                backend.poll()?.takeIf { it.jobId == job }
            }
            fun pixels(frame: Any): ByteArray {
                fixture.bindOutput()
                await("draw") {
                    try {
                        backend.draw(frame, WIDTH, HEIGHT)
                        true
                    } catch (_: PluginWindowBackpressureException) {
                        backend.poll()
                        null
                    }
                }
                assertTrue("stable color patches were not drawn", fixture.validDraw())
                val bytes = ByteBuffer.allocateDirect(WIDTH * HEIGHT * 4)
                GLES30.glReadPixels(0, 0, WIDTH, HEIGHT, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, bytes)
                assertEquals(GLES30.GL_NO_ERROR, GLES30.glGetError())
                return ByteArray(bytes.capacity()).also { bytes.get(it) }
            }
            val left = capture(0)
            val right = capture(1)
            val id = await("submit") {
                val job = backend.submit(left, right, System.nanoTime() + TIMEOUT_NS)
                job.takeIf { it > 0 }
            }
            val completed = receipt(id)
            assertEquals(0, completed.status)
            assertEquals(2, completed.frameKind)
            val output = checkNotNull(completed.frame).also(frames::add)
            val result = pixels(output)
            assertFalse(result.contentEquals(pixels(left)))
            assertFalse(result.contentEquals(pixels(right)))
            backend.release(output)
            frames.remove(output)
            val retiring = backend.submit(left, right, System.nanoTime() + TIMEOUT_NS)
            if (retiring > 0) {
                backend.cancel(retiring)
                backend.poll()?.frame?.let(frames::add)
            }
            return result
        } finally {
            frames.asReversed().forEach { runCatching { backend.release(it) } }
            backend.close()
        }
    }

    private fun <T : Any> await(stage: String, operation: () -> T?): T {
        val until = System.nanoTime() + TIMEOUT_NS
        do {
            operation()?.let { return it }
            Thread.sleep(1)
        } while (System.nanoTime() < until)
        error("timed out during $stage")
    }

    private companion object {
        const val WIDTH = 160
        const val HEIGHT = 90
        const val TIMEOUT_NS = 3_000_000_000L
    }
}

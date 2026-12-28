// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.interpolation

import android.content.Context
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.media.ImageReader
import android.opengl.GLES30
import android.os.Build
import android.os.Bundle
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.container.BilpPackageVerifier
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.container.TrustedSigner
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.container.TrustedSignerRegistry
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.HostRuntimeDiagnosticsQueryContract
import com.bilab.plugin.api.spi.PluginAhbWindowRequest
import com.bilab.plugin.api.spi.PluginFrameReceipt
import com.bilab.plugin.api.spi.PluginWindowBackpressureException
import java.io.File
import java.nio.ByteBuffer
import java.util.concurrent.TimeUnit
import kotlin.math.log10
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Real-device verification for a locally built `frame-rife` `.bilp v2` package signed with a
 * test key supplied via instrumentation arguments (`testBilpPath`, `testBilpKeyId`,
 * `testBilpAlg`, `testBilpPubKeyBase64`, `testBilpPubKeySha256`).
 *
 * Uses [TrustedSignerRegistry]'s test-isolated constructor solely inside the instrumentation
 * process; production signature verification remains unchanged. Skips cleanly when args are absent.
 */
@RunWith(AndroidJUnit4::class)
class FrameRifeBilpVerificationDeviceTest {

    @Test
    fun locallySignedFrameRifeBilpLoadsAndRunsOnRealGpu() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val args = InstrumentationRegistry.getArguments()
        val bilpPath = args.getString("testBilpPath")?.trim().orEmpty()
        val keyId = args.getString("testBilpKeyId")?.trim().orEmpty()
        val alg = args.getString("testBilpAlg")?.trim().orEmpty()
        val pubBase64 = args.getString("testBilpPubKeyBase64")?.trim().orEmpty()
        val pubSha256 = args.getString("testBilpPubKeySha256")?.trim().orEmpty()
        assumeTrue(
            "supply testBilpPath/testBilpKeyId/testBilpAlg/testBilpPubKeyBase64/testBilpPubKeySha256",
            bilpPath.isNotEmpty() && keyId.isNotEmpty() && alg.isNotEmpty() &&
                pubBase64.isNotEmpty() && pubSha256.isNotEmpty()
        )

        val sourceBilp = File(bilpPath)
        assertTrue("test bilp missing or unreadable: $bilpPath", sourceBilp.isFile && sourceBilp.canRead())

        val context = instrumentation.targetContext
        val sandboxRoot = File(context.cacheDir, "frame_rife_bilp_verify_${System.currentTimeMillis()}")
        sandboxRoot.mkdirs()
        val localBilp = File(sandboxRoot, sourceBilp.name)
        sourceBilp.copyTo(localBilp, overwrite = true)

        val testRegistry = TrustedSignerRegistry(
            signers = listOf(
                TrustedSigner(
                    keyId = keyId,
                    algorithm = alg,
                    publicKeyBase64 = pubBase64,
                    publicKeySha256 = pubSha256
                )
            )
        )

        @Suppress("DEPRECATION")
        val hostVersionCode = runCatching {
            val info = context.packageManager.getPackageInfo(HostRuntimeDiagnosticsQueryContract.TARGET_PACKAGE, 0)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) info.longVersionCode else info.versionCode.toLong()
        }.getOrElse { 9_000_000L }

        val bundle = BilpPackageVerifier.verify(
            packageFile = localBilp,
            hostVersionCode = hostVersionCode,
            signerRegistry = testRegistry
        )
        assertEquals(OFFICIAL_RIFE_PLUGIN_ID, bundle.manifest.id)
        assertTrue("Expected non-blank versionName", bundle.manifest.versionName.isNotBlank())
        assertTrue(
            "Expected versionCode >= $MIN_RIFE_V422_PLUGIN_VERSION_CODE, got ${bundle.manifest.versionCode}",
            bundle.manifest.versionCode >= MIN_RIFE_V422_PLUGIN_VERSION_CODE
        )
        assertEquals(2, bundle.manifest.minApiLevel)
        assertEquals(2, bundle.manifest.maxApiLevel)

        val provider = BilpRifePluginProvider(
            bundle = bundle,
            packageFile = localBilp,
            pluginCacheRoot = File(sandboxRoot, "cache"),
            enabled = true
        )

        FrameInterpolationProviderBridge.resetForTest()
        try {
            FrameInterpolationProviderBridge.install(provider)
            assertEquals(FrameInterpolationNative.Status.READY, FrameInterpolationNative.prepare())

            val modelFiles = checkNotNull(FrameInterpolationProviderBridge.preparedRifeModelFiles())
            assertTrue(
                "bundled param digest mismatch",
                FrameModelSpec.matches(FrameModelSpec.PARAM, modelFiles.first)
            )
            assertTrue(
                "bundled weights digest mismatch",
                FrameModelSpec.matches(FrameModelSpec.WEIGHTS, modelFiles.second)
            )
            sendStatus("modelVerified", "${modelFiles.first.name}+${modelFiles.second.name} (${FrameModelSpec.NAME})")

            // 1. CPU FP32 reference vs Vulkan FP16-storage/FP32-math parity check at 320x180
            verifyCpuVsVulkanParity(320, 180)

            // 2. Production Vulkan FP16-storage/FP32-math + OPT_RIFE_V422_RECOMMENDED at 720p & 1080p
            verifyProductionVulkan(1280, 720, runs = 6)
            verifyProductionVulkan(1920, 1080, runs = 5)

            // 3. Real AHB window path + modelId qualification across all SDR color matrices
            verifyAhbWindow(context)

            // 4. QCOM 1.2.3 factory load (+ PBO execution when GPU supports QCOM block matcher)
            verifyQcomPboWindow()
        } finally {
            FrameInterpolationProviderBridge.discardPreparedAhbAsync()
            FrameInterpolationProviderBridge.resetForTest()
            sandboxRoot.deleteRecursively()
        }
    }

    private fun verifyCpuVsVulkanParity(width: Int, height: Int) {
        val left = syntheticFrame(width, height, shift = 0)
        val right = syntheticFrame(width, height, shift = 8)
        val cpuOut = ByteBuffer.allocateDirect(width * height * 3)
        val vkOptOut = ByteBuffer.allocateDirect(width * height * 3)

        val cpuOpened = FrameInterpolationBackend.openFromPlugin(
            backend = FrameInterpolationBackend.Backend.CPU_RESEARCH,
            threads = 4
        )
        assertEquals("open CPU ref", FrameInterpolationBackend.Status.OK, cpuOpened.status)
        val cpuBytes = checkNotNull(cpuOpened.engine).use { cpuEngine ->
            assertEquals(
                "CPU ref process",
                FrameInterpolationBackend.Status.OK,
                cpuEngine.process(left, right, cpuOut, width, height, 0.5f)
            )
            val cpuBytes = snapshotBytes(cpuOut)
        }

        val vkOptOpened = FrameInterpolationBackend.openFromPlugin(
            backend = FrameInterpolationBackend.Backend.VULKAN,
            threads = 1,
            fp16 = true,
            flowScale = 4,
            gpuIo = true,
            adaptiveFlow = true
        )
        assertEquals("open VK opt parity", FrameInterpolationBackend.Status.OK, vkOptOpened.status)
        checkNotNull(vkOptOpened.engine).use { vkOptEngine ->
            val info = vkOptEngine.executionInfo().orEmpty()
            assertTrue("expected rife-v4.22-lite in executionInfo: $info", info.contains(FrameModelSpec.NAME))
            assertTrue("expected fp16_storage=true in executionInfo: $info", info.contains("\"use_fp16_storage\":true"))
            assertTrue("expected fp16_arithmetic=false in executionInfo: $info", info.contains("\"use_fp16_arithmetic\":false"))
            assertEquals(
                "VK opt process ${width}x$height",
                FrameInterpolationBackend.Status.OK,
                vkOptEngine.process(left, right, vkOptOut, width, height, 0.5f)
            )
            assertFalse("Vulkan device lost", vkOptEngine.deviceLost())
            val vkOptBytes = snapshotBytes(vkOptOut)
            val psnrDb = psnr(cpuBytes, vkOptBytes)
            val diffStats = diffStats(cpuBytes, vkOptBytes)
            sendStatus("vk_opt_vs_cpu_psnr", "%.2fdB mae=%.3f max=%d".format(psnrDb, diffStats.first, diffStats.second))
            assertTrue("unexpectedly low PSNR vs CPU FP32 ref: $psnrDb dB", psnrDb >= 24.0)
        }
    }

    private fun verifyProductionVulkan(width: Int, height: Int, runs: Int) {
        val left = syntheticFrame(width, height, shift = 0)
        val right = syntheticFrame(width, height, shift = 16)
        val optOut = ByteBuffer.allocateDirect(width * height * 3)

        val optOpened = FrameInterpolationBackend.openFromPlugin(
            backend = FrameInterpolationBackend.Backend.VULKAN,
            threads = 1,
            fp16 = true,
            flowScale = 4,
            gpuIo = true,
            adaptiveFlow = true
        )
        assertEquals("open optimized ${width}x$height", FrameInterpolationBackend.Status.OK, optOpened.status)
        checkNotNull(optOpened.engine).use { optEngine ->
            repeat(2) {
                assertEquals(
                    "warmup ${width}x$height",
                    FrameInterpolationBackend.Status.OK,
                    optEngine.process(left, right, optOut, width, height, 0.5f)
                )
            }
            val stages = DoubleArray(3)
            val times = List(runs) {
                val began = System.nanoTime()
                assertEquals(
                    "run ${width}x$height",
                    FrameInterpolationBackend.Status.OK,
                    optEngine.process(left, right, optOut, width, height, 0.5f)
                )
                val ms = (System.nanoTime() - began) / 1e6
                optEngine.stageNanos().forEachIndexed { idx, ns -> stages[idx] += ns / 1e6 / runs }
                ms
            }.sorted()

            val outBytes = snapshotBytes(optOut)
            assertFalse("output must not equal left input", outBytes.contentEquals(snapshotBytes(left)))
            assertFalse("output must not equal right input", outBytes.contentEquals(snapshotBytes(right)))
            assertFalse("Vulkan device lost", optEngine.deviceLost())
            val median = times[times.size / 2]
            val p90 = times[(times.size * 9 / 10).coerceAtMost(times.size - 1)]
            val stageStr = stages.joinToString("/") { "%.1f".format(it) }
            val summary = "${width}x$height median=%.1fms p90=%.1fms min=%.1fms stages=$stageStr"
                .format(median, p90, times.first())
            Log.i(TAG, summary)
            sendStatus("vulkan_${width}x$height", summary)
        }
    }

    private fun verifyAhbWindow(context: Context) {
        val width = 160
        val height = 90
        val opened = FrameInterpolationBackend.openFromPlugin(
            backend = FrameInterpolationBackend.Backend.VULKAN,
            fp16 = true,
            flowScale = 4,
            gpuIo = true,
            adaptiveFlow = true
        )
        assertEquals(FrameInterpolationBackend.Status.OK, opened.status)
        val egl = FrameQcomEgl()
        checkNotNull(opened.engine).use { engine ->
            try {
                egl.prepare(width, height)
                FrameAhbProbeSurface().use { fixture ->
                    fixture.prepare(width, height, width, height)
                    for (standard in listOf(1, 2, 4)) {
                        val matrix = requireNotNull(FrameHostMediaSignals.windowColorCode(standard))
                        val request = PluginAhbWindowRequest(
                            sourceWidth = width,
                            sourceHeight = height,
                            outputWidth = width,
                            outputHeight = height,
                            sourceFps = 30f,
                            targetFps = 60,
                            primaries = matrix,
                            matrix = matrix,
                            pixelBudgets = longArrayOf(width.toLong() * height),
                            flowTiers = intArrayOf(4),
                            // Functional verification across both mid-range/older Adreno 650 (305 MHz) and flagship GPUs.
                            capabilityLimitMs = 80.0,
                            bypassFrameBudget = true,
                            hostContext = context
                        )
                        val probeLogs = mutableListOf<String>()
                        val backend = checkNotNull(
                            engine.openAhbWindow(request, isCurrent = { true }, onProbeLog = probeLogs::add)
                        ) { "openAhbWindow returned null for matrix=$matrix: $probeLogs" }
                        val frames = mutableListOf<Any>()
                        try {
                            fun capture(index: Int): Any {
                                fixture.input(index)
                                return checkNotNull(
                                    backend.capture(fixture.oes, fixture.transform, index + 1L, index * 33_333L)
                                ).also(frames::add)
                            }
                            fun drawBytes(frame: Any): ByteArray {
                                fixture.bindOutput()
                                await("ahb draw") {
                                    try {
                                        backend.draw(frame, width, height)
                                        true
                                    } catch (_: PluginWindowBackpressureException) {
                                        backend.poll()
                                        null
                                    }
                                }
                                assertTrue("stable color patches were not drawn", fixture.validDraw())
                                val buf = ByteBuffer.allocateDirect(width * height * 4)
                                GLES30.glReadPixels(0, 0, width, height, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, buf)
                                assertEquals(GLES30.GL_NO_ERROR, GLES30.glGetError())
                                return ByteArray(buf.capacity()).also { buf.get(it) }
                            }
                            val left = capture(0)
                            val right = capture(1)
                            val jobId = await("ahb submit") {
                                backend.submit(left, right, System.nanoTime() + TIMEOUT_NS).takeIf { it > 0 }
                            }
                            val receipt = await("ahb poll $jobId") {
                                backend.poll()?.takeIf { it.jobId == jobId }
                            }
                            assertEquals(0, receipt.status)
                            assertEquals(2, receipt.frameKind)
                            val midpoint = checkNotNull(receipt.frame).also(frames::add)
                            val midBytes = drawBytes(midpoint)
                            assertFalse(midBytes.contentEquals(drawBytes(left)))
                            assertFalse(midBytes.contentEquals(drawBytes(right)))
                            backend.release(midpoint)
                            frames.remove(midpoint)
                            val cancelId = backend.submit(left, right, System.nanoTime() + TIMEOUT_NS)
                            if (cancelId > 0) {
                                backend.cancel(cancelId)
                                val cancelled = await("ahb cancel drain $cancelId") {
                                    backend.poll()?.takeIf { it.jobId == cancelId }
                                }
                                cancelled.frame?.let(frames::add)
                            }
                            sendStatus("ahb_matrix_$matrix", "PASS ${width}x$height bytes=${midBytes.size}")
                        } finally {
                            frames.asReversed().forEach {
                                try {
                                    backend.release(it)
                                } catch (_: Throwable) {
                                }
                            }
                            await("ahb close") {
                                try {
                                    backend.close()
                                    true
                                } catch (_: PluginWindowBackpressureException) {
                                    Thread.sleep(5)
                                    null
                                }
                            }
                        }
                    }
                }
            } finally {
                egl.close()
            }
        }
    }

    private fun verifyQcomPboWindow() {
        val factory = FrameInterpolationProviderBridge.prepareQcom()
        assertNotNull("QCOM plugin factory should load from frame-rife bilp", factory)
        val width = 640
        val height = 360
        val egl = FrameQcomEgl()
        ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 3).use { display ->
            try {
                egl.prepare(width, height)
                egl.connect(display.surface, 60)
                val warp = try {
                    factory!!.openQcomWindow(width, height, asyncReadback = true, useAhb = false)
                } catch (unsupported: Throwable) {
                    if (unsupported.javaClass.name.endsWith("\$Unsupported") ||
                        unsupported.javaClass.simpleName == "Unsupported"
                    ) {
                        sendStatus("qcom_pbo", "UNSUPPORTED_ON_THIS_GPU: ${unsupported.message}")
                        return
                    }
                    throw unsupported
                }
                val owned = mutableListOf<Any>()
                try {
                    val paint = Paint().apply { color = Color.WHITE }
                    fun capture(index: Int): Any {
                        val source = checkNotNull(egl.input)
                        val canvas = source.lockCanvas(null)
                        try {
                            canvas.drawColor(Color.DKGRAY)
                            for (column in 0..5) {
                                val x = (column * 100 + index * 12).toFloat()
                                canvas.drawRect(x, height / 4f, x + 36, height * 3 / 4f, paint)
                            }
                        } finally {
                            source.unlockCanvasAndPost(canvas)
                        }
                        val queue = checkNotNull(egl.texture)
                        queue.updateTexImage()
                        val transform = FloatArray(16).also(queue::getTransformMatrix)
                        return checkNotNull(warp.capture(egl.oes, transform, index.toLong(), index * 33_333L)).also(owned::add)
                    }
                    val left = capture(1)
                    val right = capture(2)
                    val deadline = System.nanoTime() + TIMEOUT_NS
                    var job = 0L
                    while (job <= 0 && System.nanoTime() < deadline) {
                        warp.poll()
                        job = warp.submit(left, right, deadline)
                        if (job <= 0) Thread.sleep(1)
                    }
                    assertTrue("QCOM PBO pair rejected", job > 0)
                    var receipt: PluginFrameReceipt? = null
                    while (receipt == null && System.nanoTime() < deadline) {
                        receipt = warp.poll()
                        if (receipt == null) Thread.sleep(1)
                    }
                    val terminal = checkNotNull(receipt)
                    assertEquals(job, terminal.jobId)
                    assertEquals(0, terminal.status)
                    assertEquals(2, terminal.frameKind)
                    val mid = checkNotNull(terminal.frame).also(owned::add)
                    fun scan(frame: Any): ByteArray {
                        warp.draw(frame, width, height)
                        egl.swap(System.nanoTime())
                        val end = System.nanoTime() + TimeUnit.SECONDS.toNanos(1)
                        var image = display.acquireNextImage()
                        while (image == null && System.nanoTime() < end) {
                            Thread.sleep(1)
                            image = display.acquireNextImage()
                        }
                        return checkNotNull(image).use { rendered ->
                            val plane = rendered.planes[0]
                            ByteArray(width) { x -> plane.buffer.get(height / 2 * plane.rowStride + x * plane.pixelStride) }
                        }
                    }
                    val midScan = scan(mid)
                    assertFalse(midScan.contentEquals(scan(left)))
                    assertFalse(midScan.contentEquals(scan(right)))
                    sendStatus("qcom_pbo", "PASS ${width}x$height")
                } finally {
                    owned.asReversed().forEach(warp::release)
                    warp.close()
                }
            } finally {
                egl.close()
            }
        }
    }

    private fun syntheticFrame(width: Int, height: Int, shift: Int): ByteBuffer {
        val buffer = ByteBuffer.allocateDirect(width * height * 3)
        for (y in 0 until height) for (x in 0 until width) {
            val sx = x - shift
            val box = (sx / 64 + y / 64) % 2 == 0
            buffer.put(((sx * 255 / width) and 0xff).toByte())
            buffer.put(((y * 255 / height) and 0xff).toByte())
            buffer.put((if (box) 220 else 30).toByte())
        }
        buffer.flip()
        return buffer
    }

    private fun snapshotBytes(buffer: ByteBuffer): ByteArray {
        val dup = buffer.duplicate()
        dup.clear()
        return ByteArray(dup.remaining()).also(dup::get)
    }

    private fun diffStats(reference: ByteArray, candidate: ByteArray): Pair<Double, Int> {
        var sum = 0L
        var maxDiff = 0
        for (i in reference.indices) {
            val d = kotlin.math.abs((reference[i].toInt() and 0xff) - (candidate[i].toInt() and 0xff))
            sum += d
            if (d > maxDiff) maxDiff = d
        }
        return (sum.toDouble() / reference.size) to maxDiff
    }

    private fun psnr(reference: ByteArray, candidate: ByteArray): Double {
        var sum = 0.0
        for (i in reference.indices) {
            val d = (reference[i].toInt() and 0xff) - (candidate[i].toInt() and 0xff)
            sum += d * d
        }
        val mse = sum / reference.size
        return if (mse == 0.0) Double.POSITIVE_INFINITY else 10.0 * log10(255.0 * 255.0 / mse)
    }

    private fun <T : Any> await(stage: String, operation: () -> T?): T {
        val until = System.nanoTime() + TIMEOUT_NS
        do {
            operation()?.let { return it }
            Thread.sleep(1)
        } while (System.nanoTime() < until)
        error("timed out during $stage")
    }

    private fun sendStatus(key: String, value: String) {
        InstrumentationRegistry.getInstrumentation().sendStatus(
            0,
            Bundle().apply { putString(key, value) }
        )
    }

    private companion object {
        const val TAG = "FrameRifeBilpVerify"
        const val TIMEOUT_NS = 5_000_000_000L
    }
}

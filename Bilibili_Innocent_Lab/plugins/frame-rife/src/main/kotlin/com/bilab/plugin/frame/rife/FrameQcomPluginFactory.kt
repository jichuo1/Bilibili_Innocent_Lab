// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.bilab.plugin.frame.rife

import android.view.Surface
import dalvik.system.BaseDexClassLoader
import com.bilab.plugin.api.spi.PluginFrameQcomFactory
import com.bilab.plugin.api.spi.PluginFrameReceipt
import com.bilab.plugin.api.spi.PluginFrameWindowBackend
import com.bilab.plugin.api.spi.PluginWindowBackpressureException
import io.github.jichuo1.meguviz.media.GlesMotionWarp
import io.github.jichuo1.meguviz.media.WindowBackend

/**
 * Capability provider for `host.media.frame_qcom`.
 * Materializes only `libbil_frame_window.so` and `libmeguviz_qcom_motion.so` without unpacking RIFE weights.
 */
class FrameQcomPluginFactory : PluginFrameQcomFactory {

    private class QcomWindowAdapter(
        private val delegate: WindowBackend
    ) : PluginFrameWindowBackend {
        override fun capture(oesTexture: Int, transform: FloatArray, frameId: Long, ptsUs: Long): Any? =
            delegate.capture(oesTexture, transform, frameId, ptsUs)

        override fun lastCaptureStatus(): Int = delegate.lastCaptureStatus()

        override fun inputsReady(leftFrame: Any, rightFrame: Any): Boolean =
            delegate.inputsReady(leftFrame, rightFrame)

        override fun submit(leftFrame: Any, rightFrame: Any, deadlineNs: Long): Long =
            delegate.submit(leftFrame, rightFrame, deadlineNs)

        override fun cancel(jobId: Long) = delegate.cancel(jobId)

        override fun poll(): PluginFrameReceipt? = delegate.poll()?.let { c ->
            PluginFrameReceipt(
                jobId = c.jobId,
                status = c.status,
                frameKind = c.frameKind,
                frame = c.frame,
                workDurationNs = c.workDurationNs
            )
        }

        override fun draw(frame: Any, width: Int, height: Int) {
            try {
                delegate.draw(frame, width, height)
            } catch (bp: WindowBackend.Backpressure) {
                throw PluginWindowBackpressureException(bp.status, bp.message ?: "draw backpressure")
            }
        }

        override fun release(frame: Any) = delegate.release(frame)

        override fun close() {
            try {
                delegate.close()
            } catch (bp: WindowBackend.Backpressure) {
                throw PluginWindowBackpressureException(bp.status, bp.message ?: "close backpressure")
            }
        }
    }

    override fun probeSurfaceExtent(surface: Any): IntArray? {
        val androidSurface = surface as? Surface ?: return null
        if (!androidSurface.isValid || !ensureWindowLibLoaded()) return null
        val packed = runCatching { FrameWindowGeometryNative.extent(androidSurface) }.getOrNull() ?: return null
        val w = (packed ushr 32).toInt()
        val h = packed.toInt()
        return if (w > 0 && h > 0) intArrayOf(w, h) else null
    }

    override fun probeGpuCapabilities(): Long {
        if (!ensureWindowLibLoaded()) {
            throw IllegalStateException("bil_frame_window unavailable", lastWindowLoadError)
        }
        return FrameWindowGeometryNative.probeGpuCapabilities()
    }

    override fun isQcomAvailable(): Boolean = ensureQcomMotionLoaded()

    override fun openQcomWindow(
        width: Int,
        height: Int,
        asyncReadback: Boolean,
        useAhb: Boolean
    ): PluginFrameWindowBackend {
        check(ensureQcomMotionLoaded()) { "Vulkan QCOM block matcher unavailable" }
        return QcomWindowAdapter(GlesMotionWarp(width, height, asyncReadback, useAhb))
    }

    companion object {
        private val windowLock = Any()
        private val qcomLock = Any()

        @Volatile
        private var windowLoaded = false

        @Volatile
        private var lastWindowLoadError: Throwable? = null

        @Volatile
        private var qcomLoaded = false

        @Volatile
        private var lastQcomLoadError: Throwable? = null

        internal fun lastQcomLoadErrorForDiagnostics(): Throwable? = lastQcomLoadError

        private fun ensureWindowLibLoaded(): Boolean {
            if (windowLoaded) return true
            synchronized(windowLock) {
                if (windowLoaded) return true
                val directResult = runCatching { System.loadLibrary("bil_frame_window") }
                if (directResult.isSuccess) {
                    lastWindowLoadError = null
                    windowLoaded = true
                    return true
                }
                var failure: Throwable? = directResult.exceptionOrNull()
                val resolvedPath = runCatching {
                    (FrameQcomPluginFactory::class.java.classLoader as? BaseDexClassLoader)
                        ?.findLibrary("bil_frame_window")
                }.getOrNull()
                if (!resolvedPath.isNullOrEmpty()) {
                    val pathResult = runCatching { System.load(resolvedPath) }
                    if (pathResult.isSuccess) {
                        lastWindowLoadError = null
                        windowLoaded = true
                        return true
                    }
                    failure = pathResult.exceptionOrNull() ?: failure
                }
                lastWindowLoadError = failure
                return false
            }
        }

        private fun ensureQcomMotionLoaded(): Boolean {
            if (qcomLoaded) return true
            synchronized(qcomLock) {
                if (qcomLoaded) return true
                val preloadedPath = try {
                    (FrameQcomPluginFactory::class.java.classLoader as? BaseDexClassLoader)
                        ?.findLibrary("meguviz_qcom_motion")
                } catch (_: Throwable) {
                    null
                }
                return try {
                    // Preload the native library before initializing QcomMotionNative so a failed
                    // <clinit> cannot permanently poison the class inside this ClassLoader.
                    loadQcomMotionWithPreload(
                        preloadedPath = preloadedPath,
                        loadAbsolutePath = { path -> System.load(path) },
                        invokeEnsureLoaded = {
                            val cls = Class.forName(
                                "io.github.jichuo1.meguviz.media.QcomMotionNative",
                                true,
                                FrameQcomPluginFactory::class.java.classLoader
                            )
                            val ensureMethod = cls.getDeclaredMethod("ensureLoaded").apply { isAccessible = true }
                            ensureMethod.invoke(null)
                        }
                    )
                    lastQcomLoadError = null
                    qcomLoaded = true
                    true
                } catch (failure: Throwable) {
                    lastQcomLoadError = failure
                    false
                }
            }
        }

        internal fun loadQcomMotionWithPreload(
            preloadedPath: String?,
            loadAbsolutePath: (String) -> Unit,
            invokeEnsureLoaded: () -> Unit
        ) {
            var preloadFailure: Throwable? = null
            if (!preloadedPath.isNullOrEmpty()) {
                preloadFailure = runCatching { loadAbsolutePath(preloadedPath) }.exceptionOrNull()
            }
            try {
                invokeEnsureLoaded()
            } catch (primary: Throwable) {
                if (preloadFailure != null && preloadFailure !== primary) {
                    runCatching { primary.addSuppressed(preloadFailure) }
                }
                throw primary
            }
        }
    }
}

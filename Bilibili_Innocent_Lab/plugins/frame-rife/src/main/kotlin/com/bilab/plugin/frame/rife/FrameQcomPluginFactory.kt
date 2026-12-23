// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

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

        override fun close() = delegate.close()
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
        check(ensureWindowLibLoaded()) { "bil_frame_window unavailable" }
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
        private var qcomLoaded = false

        private fun ensureWindowLibLoaded(): Boolean {
            if (windowLoaded) return true
            synchronized(windowLock) {
                if (windowLoaded) return true
                val loadedDirect = runCatching { System.loadLibrary("bil_frame_window") }.isSuccess
                if (loadedDirect) {
                    windowLoaded = true
                    return true
                }
                val resolvedPath = runCatching {
                    (FrameQcomPluginFactory::class.java.classLoader as? BaseDexClassLoader)
                        ?.findLibrary("bil_frame_window")
                }.getOrNull()
                if (!resolvedPath.isNullOrEmpty() && runCatching { System.load(resolvedPath) }.isSuccess) {
                    windowLoaded = true
                    return true
                }
                return false
            }
        }

        private fun ensureQcomMotionLoaded(): Boolean {
            if (qcomLoaded) return true
            synchronized(qcomLock) {
                if (qcomLoaded) return true
                return runCatching {
                    val cls = Class.forName(
                        "io.github.jichuo1.meguviz.media.QcomMotionNative",
                        true,
                        FrameQcomPluginFactory::class.java.classLoader
                    )
                    cls.getDeclaredMethod("ensureLoaded").apply { isAccessible = true }.invoke(null)
                    qcomLoaded = true
                    true
                }.getOrDefault(false)
            }
        }
    }
}

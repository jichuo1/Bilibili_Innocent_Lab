package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.interpolation

import android.content.Context
import android.media.MediaFormat
import com.Bilibili_Innocent_Lab.xposedmodule.hook.modern.ReflectAccess
import com.bilab.plugin.api.spi.PluginAhbWindowRequest
import com.bilab.plugin.api.spi.PluginFrameWindowBackend
import com.bilab.plugin.api.spi.PluginWindowRetirementPendingException
import java.util.concurrent.TimeUnit
import kotlin.math.roundToLong

/** A failed preflight still owns native work. Retirement must continue on the same EGL thread. */
internal class FrameWindowRetirementPending(val retirement: AutoCloseable, cause: Throwable) : Exception(cause)

internal object FrameRifeAhbBackend {
    private var preparing = 0

    @Synchronized private fun beginPreparation() { preparing++ }

    @Synchronized private fun finishPreparation() {
        if (--preparing == 0) FrameInterpolationProviderBridge.discardPreparedAhbAsync()
    }

    private class TrackedWindowBackend(
        private val delegate: PluginFrameWindowBackend,
        private val onClose: () -> Unit
    ) : PluginFrameWindowBackend by delegate {
        override fun invalidate() = delegate.invalidate()
        override fun close() {
            try {
                delegate.close()
            } finally {
                onClose()
            }
        }
    }

    fun open(
        holder: FrameInterpolationEngineHolder,
        width: Int,
        height: Int,
        outputWidth: Int,
        outputHeight: Int,
        sourceFps: Float,
        targetFps: Int,
        standard: FrameMediaPolicy.Standard,
        isCurrent: () -> Boolean = { true },
        androidColorStandard: Int? = null,
        bypassFrameBudget: Boolean = false,
        context: Context? = null
    ): PluginFrameWindowBackend? {
        val engine = holder.windowEngine() ?: return null
        val color = when (standard) {
            FrameMediaPolicy.Standard.BT709 -> 1
            FrameMediaPolicy.Standard.BT601 -> when (androidColorStandard) {
                MediaFormat.COLOR_STANDARD_BT601_PAL -> 5
                MediaFormat.COLOR_STANDARD_BT601_NTSC -> 6
                else -> return null
            }
            else -> return null
        }
        if (!sourceFps.isFinite() || sourceFps <= 0f || targetFps <= 0 || !isCurrent()) return null
        val sizes = holder.windowPixelBudgets().mapNotNull { pixels ->
            FrameProcessingSize.fit(
                width,
                height,
                pixels,
                maxOf(outputWidth, outputHeight),
                minOf(outputWidth, outputHeight)
            )
        }.distinct()
        if (sizes.isEmpty()) return null
        val pixelBudgets = sizes.map { it.width.toLong() * it.height }.toLongArray()
        val request = PluginAhbWindowRequest(
            sourceWidth = width,
            sourceHeight = height,
            outputWidth = outputWidth,
            outputHeight = outputHeight,
            sourceFps = sourceFps,
            targetFps = targetFps,
            primaries = color,
            matrix = color,
            pixelBudgets = pixelBudgets,
            flowTiers = FrameInterpolationEngineHolder.STANDARD_TIERS.toIntArray(),
            capabilityLimitMs = FrameInterpolationEngineHolder.CAPABILITY_LIMIT_MS,
            bypassFrameBudget = bypassFrameBudget,
            hostContext = context ?: ReflectAccess.currentApplication()
        )
        val openToken = Any()
        if (holder.retainUser(openToken) !== engine) {
            holder.releaseUser(openToken)
            return null
        }
        var handedOff = false
        var pendingRetirement = false
        return try {
            beginPreparation()
            try {
                val opened = engine.openAhbWindow(
                    request = request,
                    isCurrent = { isCurrent() && holder.windowEngine() === engine },
                    onProbeLog = holder::reportWindowProbe
                ) ?: return null
                val wrapped = TrackedWindowBackend(opened) { holder.releaseUser(openToken) }
                handedOff = true
                wrapped
            } catch (pending: PluginWindowRetirementPendingException) {
                pendingRetirement = true
                throw FrameWindowRetirementPending(
                    AutoCloseable {
                        try {
                            pending.retirement.close()
                        } finally {
                            holder.releaseUser(openToken)
                        }
                    },
                    pending.cause ?: pending
                )
            } finally {
                finishPreparation()
            }
        } finally {
            if (!handedOff && !pendingRetirement) {
                holder.releaseUser(openToken)
            }
        }
    }
}

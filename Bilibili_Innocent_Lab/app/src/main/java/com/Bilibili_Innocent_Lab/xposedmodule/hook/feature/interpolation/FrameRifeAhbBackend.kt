// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.interpolation

import android.content.Context
import com.Bilibili_Innocent_Lab.xposedmodule.hook.modern.ReflectAccess
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.HostThreadGuard
import com.bilab.plugin.api.spi.PluginAhbWindowRequest
import com.bilab.plugin.api.spi.PluginFrameWindowBackend
import com.bilab.plugin.api.spi.PluginWindowRetirementPendingException
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import kotlin.math.roundToLong

/** A failed preflight still owns native work. Retirement must continue on the same EGL thread. */
internal class FrameWindowRetirementPending(val retirement: AutoCloseable, cause: Throwable) : Exception(cause)

/** The EGL owner retries close while a native fence is outstanding. */
internal class FrameWindowLease(
    private val window: AutoCloseable,
    private val releaseEngine: () -> Unit
) : AutoCloseable {
    private var closed = false

    override fun close() {
        if (closed) return
        window.close()
        closed = true
        releaseEngine()
    }
}

internal object FrameRifeAhbBackend {
    private const val DISCARD_GRACE_MS = 500L
    private var preparing = 0
    private var preparationGeneration = 0L
    private var pendingDiscardTask: ScheduledFuture<*>? = null
    private val discardScheduler: ScheduledExecutorService by lazy {
        Executors.newSingleThreadScheduledExecutor { runnable ->
            Thread(runnable, "BIL-AhbDiscard").apply { isDaemon = true }
        }
    }

    @Synchronized private fun beginPreparation(): Long {
        preparing++
        pendingDiscardTask?.cancel(false)
        pendingDiscardTask = null
        return ++preparationGeneration
    }

    @Synchronized private fun finishPreparation(gen: Long, handedOff: Boolean) {
        if (--preparing > 0) return
        // Avoid eagerly calling discardPreparedAhbAsync() right after handoff or while an immediate
        // next video is about to invoke prepareCreationAsync(); only clean up after a short grace window
        // when no newer preparation has started and the failed attempt did not hand off a live window.
        if (handedOff) return
        pendingDiscardTask?.cancel(false)
        pendingDiscardTask = runCatching {
            discardScheduler.schedule({
                HostThreadGuard.run("frame_rife.discard_prepared") {
                    val shouldDiscard = synchronized(this@FrameRifeAhbBackend) {
                        if (preparing == 0 && preparationGeneration == gen) {
                            pendingDiscardTask = null
                            true
                        } else {
                            false
                        }
                    }
                    if (shouldDiscard) {
                        FrameInterpolationProviderBridge.discardPreparedAhbAsync()
                    }
                }
            }, DISCARD_GRACE_MS, TimeUnit.MILLISECONDS)
        }.getOrNull()
    }

    private class TrackedWindowBackend(
        private val delegate: PluginFrameWindowBackend,
        onClose: () -> Unit
    ) : PluginFrameWindowBackend by delegate {
        private val lease = FrameWindowLease(delegate, onClose)
        override fun close() = lease.close()
    }

    fun open(
        holder: FrameInterpolationEngineHolder,
        width: Int,
        height: Int,
        outputWidth: Int,
        outputHeight: Int,
        sourceFps: Float,
        targetFps: Int,
        androidColorStandard: Int,
        isCurrent: () -> Boolean = { true },
        bypassFrameBudget: Boolean = false,
        context: Context? = null
    ): PluginFrameWindowBackend? {
        val engine = holder.windowEngine() ?: return null
        val color = FrameHostMediaSignals.windowColorCode(androidColorStandard) ?: return null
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
            val prepGen = beginPreparation()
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
                    FrameWindowLease(pending.retirement) { holder.releaseUser(openToken) },
                    pending.cause ?: pending
                )
            } finally {
                finishPreparation(prepGen, handedOff)
            }
        } finally {
            if (!handedOff && !pendingRetirement) {
                holder.releaseUser(openToken)
            }
        }
    }
}

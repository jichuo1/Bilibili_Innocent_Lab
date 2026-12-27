// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.visual

import android.content.Context
import android.os.Handler
import android.view.Surface
import android.view.SurfaceView
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.interpolation.FrameQcomEgl
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.HostThreadGuard
import java.lang.ref.WeakReference
import kotlin.math.abs

/**
 * Shared HDR display telemetry, EGL colorspace reconciliation, API 35+ `SurfaceView` headroom
 * budgeting, and guarded geometry-change scheduling reused by both `FrameQcomBridge` and
 * `VisualSrOnlyBridge` (single source of truth).
 */
internal class VisualHdrSurfaceController(
    private val hdrConfig: VisualHdrConfig,
    private val isDirectSurfaceView: Boolean,
    private val displayBoundsProvider: () -> Pair<Int, Int>?,
    private val activeDisplayIdProvider: () -> Int,
    private val targetSurfaceView: WeakReference<SurfaceView>?,
    private val contextProvider: () -> Context?,
    private val log: (String, String) -> Unit
) {
    internal data class FrameHdrState(
        val active: Boolean,
        val boost: Float,
        val transfer: VisualHdrTransfer,
        val hlgDiffuseWhite: Float
    )

    private var cachedProbe: VisualHdrCapabilities.ProbeResult? = null
    var hdrDisplayReady: Boolean = false
        private set
    var preferredHdrColorSpace: FrameQcomEgl.SurfaceColorSpace? = null
        private set
    private var cachedBrightness01: Float = -1f
    private var cachedHdrSdrRatio: Float = Float.NaN
    private var cachedLandscape: Boolean = false

    @Volatile private var lastAppliedHeadroom: Float = Float.NaN
    @Volatile private var pendingHeadroom: Float = Float.NaN
    @Volatile private var pendingHeadroomNs: Long = 0L

    /** Step 1 (before `egl.prepare`): probes per-display HDR10/HLG10 support; returns `prefer10Bit`. */
    fun probeForEgl(): Boolean {
        if (!hdrConfig.enabled || !isDirectSurfaceView) {
            cachedProbe = null
            hdrDisplayReady = false
            return false
        }
        val probe = VisualHdrCapabilities.probe(contextProvider(), activeDisplayIdProvider())
        cachedProbe = probe
        hdrDisplayReady = probe.anyHdr10Ready
        return hdrDisplayReady
    }

    /** Step 2 (after `egl.prepare`): resolves effective HDR config based on actual EGL context format. */
    fun resolveEffectiveConfig(egl: FrameQcomEgl): VisualHdrConfig {
        val probe = cachedProbe
        preferredHdrColorSpace = if (hdrDisplayReady && probe != null) {
            egl.preferredHdrColorSpace(probe.displaySupportsPq, probe.displaySupportsHlg)
        } else {
            null
        }
        if (probe != null) {
            log(
                "hdr.probe",
                "dispPq=${probe.displaySupportsPq} dispHlg=${probe.displaySupportsHlg} eglPq10=${probe.eglSupportsPq10} eglHlg10=${probe.eglSupportsHlg10} ctx10=${egl.is10BitContext} cs=${preferredHdrColorSpace?.wireLabel ?: "none"}"
            )
        }
        return if (preferredHdrColorSpace != null) hdrConfig else VisualHdrConfig.DISABLED
    }

    val allowHlgFallback: Boolean
        get() = cachedProbe?.displaySupportsHlg == true

    fun activeTransfer(egl: FrameQcomEgl): VisualHdrTransfer =
        if (egl.activeColorSpace == FrameQcomEgl.SurfaceColorSpace.BT2020_HLG) {
            VisualHdrTransfer.HLG10
        } else {
            VisualHdrTransfer.PQ10
        }

    val hlgDiffuseWhite: Float
        get() = VisualHdrPolicy.hlgDiffuseWhiteAnchor(cachedHdrSdrRatio)

    fun refreshTelemetry() {
        if (!hdrDisplayReady) return
        val ctx = contextProvider()
        val displayId = activeDisplayIdProvider()
        cachedLandscape = VisualHdrCapabilities.isLandscapeDisplay(ctx, displayId, displayBoundsProvider())
        cachedBrightness01 = VisualHdrCapabilities.readScreenBrightness01(ctx)
        cachedHdrSdrRatio = VisualHdrCapabilities.readHdrSdrRatio(ctx, displayId)
    }

    fun isFullscreen(outW: Int, outH: Int): Boolean {
        val bounds = displayBoundsProvider()
        return VisualHdrPolicy.isFullscreenExtent(
            outWidth = outW,
            outHeight = outH,
            displayWidth = bounds?.first ?: 0,
            displayHeight = bounds?.second ?: 0,
            isLandscapeDisplay = cachedLandscape
        )
    }

    fun initialColorSpace(outW: Int, outH: Int): FrameQcomEgl.SurfaceColorSpace {
        val targetHdrCs = preferredHdrColorSpace ?: return FrameQcomEgl.SurfaceColorSpace.DEFAULT_SDR
        return if (VisualHdrPolicy.shouldPresentHdrSurface(
                config = hdrConfig,
                isFullscreen = isFullscreen(outW, outH),
                hardwareHdrSupported = true,
                isDirectSurfaceView = isDirectSurfaceView
            )
        ) {
            targetHdrCs
        } else {
            FrameQcomEgl.SurfaceColorSpace.DEFAULT_SDR
        }
    }

    fun reconcile(
        egl: FrameQcomEgl,
        display: Surface,
        outW: Int,
        outH: Int,
        backendTag: String,
        onColorSpaceSwitched: () -> Unit = {}
    ): FrameHdrState {
        val targetHdrCs = preferredHdrColorSpace
            ?: return FrameHdrState(false, 0f, VisualHdrTransfer.PQ10, hlgDiffuseWhite)
        if (!isDirectSurfaceView) {
            return FrameHdrState(false, 0f, VisualHdrTransfer.PQ10, hlgDiffuseWhite)
        }
        val fs = isFullscreen(outW, outH)
        val wantHdr = VisualHdrPolicy.shouldPresentHdrSurface(
            config = hdrConfig,
            isFullscreen = fs,
            hardwareHdrSupported = true,
            isDirectSurfaceView = true
        )
        val targetCs = if (wantHdr) targetHdrCs else FrameQcomEgl.SurfaceColorSpace.DEFAULT_SDR
        if (egl.reconfigureColorSpace(display, targetCs, allowHlgFallback = allowHlgFallback)) {
            onColorSpaceSwitched()
            log("hdr.colorspace.switch", "backend=$backendTag cs=${egl.activeColorSpace.wireLabel} fs=$fs out=${egl.width}x${egl.height}")
        }
        val active = wantHdr && egl.activeColorSpace.isHdr
        val headroom = if (active) VisualHdrPolicy.desiredHeadroom(hdrConfig, fs, cachedBrightness01) else 1.0f
        applyHeadroomCoalesced(headroom)
        val boost = if (active) {
            VisualHdrPolicy.effectiveBoost(hdrConfig, fs, cachedBrightness01, cachedHdrSdrRatio)
        } else {
            0f
        }
        return FrameHdrState(
            active = active,
            boost = boost,
            transfer = activeTransfer(egl),
            hlgDiffuseWhite = hlgDiffuseWhite
        )
    }

    /** Forces SDR surface colorspace and resets SurfaceView headroom to `1.0f` for non-chained frames. */
    fun forceSdr(
        egl: FrameQcomEgl,
        display: Surface,
        backendTag: String,
        onColorSpaceSwitched: () -> Unit = {}
    ) {
        if (egl.activeColorSpace.isHdr) {
            if (egl.reconfigureColorSpace(display, FrameQcomEgl.SurfaceColorSpace.DEFAULT_SDR)) {
                onColorSpaceSwitched()
                log("hdr.colorspace.switch", "backend=$backendTag cs=${egl.activeColorSpace.wireLabel} reason=sdr_reset")
            }
        }
        if ((lastAppliedHeadroom.isFinite() && lastAppliedHeadroom > 1.01f) ||
            (pendingHeadroom.isFinite() && pendingHeadroom > 1.01f)
        ) {
            applyHeadroomCoalesced(1.0f)
        }
    }

    /** Resets per-layer `SurfaceView` HDR headroom back to `1.0f` on bridge stop / teardown. */
    fun resetHeadroom() {
        val hadBoost = (lastAppliedHeadroom.isFinite() && lastAppliedHeadroom > 1.01f) ||
            (pendingHeadroom.isFinite() && pendingHeadroom > 1.01f)
        if (!hadBoost) return
        val syncApplied = VisualHdrCapabilities.applySurfaceViewHeadroom(
            surfaceView = targetSurfaceView?.get(),
            desiredHeadroom = 1.0f,
            lastAppliedHeadroom = lastAppliedHeadroom,
            onApplied = { applied ->
                lastAppliedHeadroom = applied
                pendingHeadroom = Float.NaN
                pendingHeadroomNs = 0L
            }
        )
        if (syncApplied.isFinite() && abs(syncApplied - 1.0f) < 0.05f) {
            lastAppliedHeadroom = syncApplied
            pendingHeadroom = Float.NaN
            pendingHeadroomNs = 0L
        } else {
            lastAppliedHeadroom = syncApplied
            pendingHeadroom = 1.0f
            pendingHeadroomNs = System.nanoTime()
        }
    }

    fun scheduleGeometryChange(
        handler: Handler,
        surface: Surface?,
        expectedDisplay: () -> Surface?,
        isActive: () -> Boolean,
        action: () -> Unit
    ) {
        val task = Runnable {
            HostThreadGuard.run("visual.hdr.geometry") {
                if (!isActive()) return@run
                val display = expectedDisplay() ?: return@run
                if (surface != null && display !== surface) return@run
                action()
            }
        }
        handler.post(task)
        if (surface == null) handler.postDelayed(task, GEOMETRY_SETTLE_DELAY_MS)
    }

    private fun applyHeadroomCoalesced(desired: Float) {
        val clamped = if (desired.isFinite()) desired.coerceIn(1.0f, 10.0f) else 1.0f
        if (lastAppliedHeadroom.isFinite() && abs(lastAppliedHeadroom - clamped) < 0.05f) return
        val now = System.nanoTime()
        if (pendingHeadroom.isFinite() &&
            abs(pendingHeadroom - clamped) < 0.05f &&
            (now - pendingHeadroomNs) < HEADROOM_POST_COOLDOWN_NS
        ) {
            return
        }
        pendingHeadroom = clamped
        pendingHeadroomNs = now
        val syncApplied = VisualHdrCapabilities.applySurfaceViewHeadroom(
            surfaceView = targetSurfaceView?.get(),
            desiredHeadroom = clamped,
            lastAppliedHeadroom = lastAppliedHeadroom,
            onApplied = { applied ->
                lastAppliedHeadroom = applied
                pendingHeadroom = Float.NaN
                pendingHeadroomNs = 0L
            }
        )
        if (syncApplied.isFinite() && abs(syncApplied - clamped) < 0.05f) {
            lastAppliedHeadroom = syncApplied
            pendingHeadroom = Float.NaN
            pendingHeadroomNs = 0L
        }
    }

    companion object {
        private const val GEOMETRY_SETTLE_DELAY_MS = 160L
        private const val HEADROOM_POST_COOLDOWN_NS = 250_000_000L
    }
}

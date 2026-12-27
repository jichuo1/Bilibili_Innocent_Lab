// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.visual

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.Configuration
import android.content.res.Resources
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.Looper
import android.provider.Settings
import android.view.Display
import android.view.Surface
import android.view.SurfaceView
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.interpolation.FrameGl
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.HostThreadGuard
import java.lang.ref.WeakReference
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs

/**
 * Runtime HDR capability probe and live display telemetry (per-display PQ10/HLG10 support, screen
 * orientation, normalized brightness, API 34+ `hdrSdrRatio`, and API 35+
 * `SurfaceView.setDesiredHdrHeadroom`).
 *
 * Fail-closed: prefers 10-bit `BT2020_PQ` (HDR10) when BOTH the Android display reports
 * `HDR_TYPE_HDR10`/`HDR10+` and EGL exposes `R10G10B10A2` + `EGL_EXT_gl_colorspace_bt2020_pq`,
 * falling back to 10-bit `BT2020_HLG` on HLG-only devices.
 *
 * Hook hot paths call [displaySupportsHdr] (cache-only, zero Binder IPC); callers populate the
 * cache off the hot path via [prewarmDisplaySupport] or [probe] and clear it on `DisplayListener`
 * changes via [invalidateProbe].
 */
internal object VisualHdrCapabilities {
    private const val SCREEN_BRIGHTNESS_FLOAT_KEY = "screen_brightness_float"

    internal data class ProbeResult(
        val displaySupportsHlg: Boolean,
        val displaySupportsPq: Boolean,
        val eglSupportsHlg10: Boolean,
        val eglSupportsPq10: Boolean
    ) {
        val hlg10Ready: Boolean get() = displaySupportsHlg && eglSupportsHlg10
        val pq10Ready: Boolean get() = displaySupportsPq && eglSupportsPq10
        val anyHdr10Ready: Boolean get() = pq10Ready || hlg10Ready
        val preferredTransfer: VisualHdrTransfer?
            get() = when {
                pq10Ready -> VisualHdrTransfer.PQ10
                hlg10Ready -> VisualHdrTransfer.HLG10
                else -> null
            }
    }

    private val cachedProbes = ConcurrentHashMap<Int, ProbeResult>()
    private val cachedDisplayHdr = ConcurrentHashMap<Int, Pair<Boolean, Boolean>>()
    private val headroomApiUnavailable = AtomicBoolean(false)

    @Volatile
    private var cachedMaxBrightnessSetting: Int = -1

    fun invalidateProbe(displayId: Int? = null) {
        if (displayId == null) {
            cachedProbes.clear()
            cachedDisplayHdr.clear()
        } else {
            cachedProbes.remove(displayId)
            cachedDisplayHdr.remove(displayId)
        }
    }

    /** Off-hot-path prewarm for display-only HDR capability cache (never touches EGL). */
    fun prewarmDisplaySupport(context: Context?, displayId: Int = Display.DEFAULT_DISPLAY): Boolean {
        context ?: return false
        val pair = queryDisplayHdrTypes(context, displayId)
        cachedDisplayHdr[displayId] = pair
        return pair.first || pair.second
    }

    /**
     * Cache-only display HDR check safe for synchronous hook callbacks (zero Binder IPC, zero EGL).
     * Returns `null` if [prewarmDisplaySupport] / [probe] has not yet cached [displayId].
     */
    fun cachedDisplaySupportsHdr(displayId: Int = Display.DEFAULT_DISPLAY): Boolean? {
        cachedProbes[displayId]?.let { return it.displaySupportsPq || it.displaySupportsHlg }
        cachedDisplayHdr[displayId]?.let { return it.first || it.second }
        return null
    }

    /**
     * UI-safe display HDR check that populates the per-display cache when called from Settings UI
     * or initialization paths (never touches EGL).
     */
    fun displaySupportsHdr(context: Context?, displayId: Int = Display.DEFAULT_DISPLAY): Boolean {
        cachedDisplaySupportsHdr(displayId)?.let { return it }
        return prewarmDisplaySupport(context, displayId)
    }

    fun probe(context: Context?, displayId: Int = Display.DEFAULT_DISPLAY): ProbeResult {
        cachedProbes[displayId]?.let { return it }
        synchronized(this) {
            cachedProbes[displayId]?.let { return it }
            val dispPair = cachedDisplayHdr[displayId] ?: queryDisplayHdrTypes(context, displayId).also {
                cachedDisplayHdr[displayId] = it
            }
            val (dispHlg, dispPq) = dispPair
            // Skip EGL initialization completely on SDR-only displays.
            val (eglHlg10, eglPq10) = if (dispHlg || dispPq) {
                FrameGl.probe10BitHdrSupport()
            } else {
                false to false
            }
            return ProbeResult(
                displaySupportsHlg = dispHlg,
                displaySupportsPq = dispPq,
                eglSupportsHlg10 = eglHlg10,
                eglSupportsPq10 = eglPq10
            ).also { cachedProbes[displayId] = it }
        }
    }

    /**
     * Prefers explicit window/display bounds aspect ratio or `Configuration.ORIENTATION_LANDSCAPE`
     * over raw rotation so landscape-natural tablets and foldables are classified accurately.
     */
    fun isLandscapeDisplay(
        context: Context?,
        displayId: Int = Display.DEFAULT_DISPLAY,
        displayBounds: Pair<Int, Int>? = null
    ): Boolean {
        if (displayBounds != null && displayBounds.first > 0 && displayBounds.second > 0) {
            return displayBounds.first > displayBounds.second
        }
        context ?: return false
        val configOrientation = runCatching { context.resources?.configuration?.orientation }.getOrNull()
        if (configOrientation == Configuration.ORIENTATION_LANDSCAPE) return true
        if (configOrientation == Configuration.ORIENTATION_PORTRAIT) return false
        val rotation = runCatching {
            context.getSystemService(DisplayManager::class.java)?.getDisplay(displayId)?.rotation
        }.getOrNull()
        return rotation == Surface.ROTATION_90 || rotation == Surface.ROTATION_270
    }

    /**
     * Reads normalized system screen brightness in `[0f, 1f]`, or `-1f` if inaccessible.
     * Prefers `screen_brightness_float` when present, then normalizes integer `SCREEN_BRIGHTNESS`
     * against the platform `config_screenBrightnessSettingMaximum` resource.
     */
    fun readScreenBrightness01(context: Context?): Float {
        context ?: return -1f
        val cr = runCatching { context.contentResolver }.getOrNull() ?: return -1f
        val floatVal = runCatching {
            Settings.System.getFloat(cr, SCREEN_BRIGHTNESS_FLOAT_KEY, -1f)
        }.getOrDefault(-1f)
        if (floatVal.isFinite() && floatVal in 0f..1f) return floatVal

        return runCatching {
            val raw = Settings.System.getInt(cr, Settings.System.SCREEN_BRIGHTNESS, -1)
            if (raw < 0) return@runCatching -1f
            val maxSetting = resolveMaxBrightnessSetting()
            val scaleMax = if (maxSetting > 0 && raw <= maxSetting) {
                maxSetting.toFloat()
            } else {
                when {
                    raw <= 255 -> 255f
                    raw <= 4095 -> 4095f
                    else -> 16383f
                }
            }
            (raw.toFloat() / scaleMax).coerceIn(0f, 1f)
        }.getOrDefault(-1f)
    }

    @SuppressLint("DiscouragedApi")
    private fun resolveMaxBrightnessSetting(): Int {
        val cached = cachedMaxBrightnessSetting
        if (cached >= 0) return cached
        val resolved = runCatching {
            val sys = Resources.getSystem()
            val resId = sys.getIdentifier("config_screenBrightnessSettingMaximum", "integer", "android")
            if (resId != 0) sys.getInteger(resId) else 0
        }.getOrDefault(0).coerceAtLeast(0)
        cachedMaxBrightnessSetting = resolved
        return resolved
    }

    /** Reads live `Display.getHdrSdrRatio()` on Android 14+, or `Float.NaN` when unavailable. */
    fun readHdrSdrRatio(context: Context?, displayId: Int = Display.DEFAULT_DISPLAY): Float {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE || context == null) return Float.NaN
        return runCatching {
            val display = context.getSystemService(DisplayManager::class.java)?.getDisplay(displayId)
                ?: return@runCatching Float.NaN
            if (!display.isHdrSdrRatioAvailable) return@runCatching Float.NaN
            val ratio = display.hdrSdrRatio
            if (ratio.isFinite() && ratio > 0f) ratio else Float.NaN
        }.getOrDefault(Float.NaN)
    }

    /**
     * Applies per-layer `SurfaceView.setDesiredHdrHeadroom(headroom)` on Android 15+ (API 35+).
     * Uses a [WeakReference] to avoid pinning the view and only reports success via [onApplied]
     * after the call actually completes on an attached view without throwing.
     */
    fun applySurfaceViewHeadroom(
        surfaceView: SurfaceView?,
        desiredHeadroom: Float,
        lastAppliedHeadroom: Float,
        onApplied: (Float) -> Unit = {}
    ): Float {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.VANILLA_ICE_CREAM ||
            headroomApiUnavailable.get() ||
            surfaceView == null
        ) {
            return lastAppliedHeadroom
        }
        val clamped = if (desiredHeadroom.isFinite()) desiredHeadroom.coerceIn(1.0f, 10.0f) else 1.0f
        if (lastAppliedHeadroom.isFinite() && abs(lastAppliedHeadroom - clamped) < 0.05f) return lastAppliedHeadroom

        val ref = WeakReference(surfaceView)
        var appliedSync = lastAppliedHeadroom
        val apply = Runnable {
            HostThreadGuard.run("visual.hdr.headroom") {
                val view = ref.get() ?: return@run
                if (!view.isAttachedToWindow) return@run
                try {
                    view.setDesiredHdrHeadroom(clamped)
                    appliedSync = clamped
                    onApplied(clamped)
                } catch (_: LinkageError) {
                    headroomApiUnavailable.set(true)
                }
            }
        }
        val onMain = runCatching { Looper.myLooper() == Looper.getMainLooper() }.getOrDefault(false)
        if (onMain) {
            apply.run()
            return appliedSync
        }
        try {
            surfaceView.post(apply)
        } catch (_: Throwable) {
        }
        return lastAppliedHeadroom
    }

    internal fun resetCacheForTest() {
        cachedProbes.clear()
        cachedDisplayHdr.clear()
        headroomApiUnavailable.set(false)
        cachedMaxBrightnessSetting = -1
    }

    private fun queryDisplayHdrTypes(context: Context?, displayId: Int): Pair<Boolean, Boolean> {
        context ?: return false to false
        return runCatching {
            val display = context.getSystemService(DisplayManager::class.java)?.getDisplay(displayId)
                ?: return@runCatching false to false
            val types: IntArray = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                display.mode?.supportedHdrTypes?.takeIf { it.isNotEmpty() }
                    ?: @Suppress("DEPRECATION") display.hdrCapabilities?.supportedHdrTypes
                    ?: IntArray(0)
            } else {
                @Suppress("DEPRECATION")
                display.hdrCapabilities?.supportedHdrTypes ?: IntArray(0)
            }
            val hasHlg = types.contains(Display.HdrCapabilities.HDR_TYPE_HLG)
            val hasPq = types.contains(Display.HdrCapabilities.HDR_TYPE_HDR10) ||
                (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q &&
                    types.contains(Display.HdrCapabilities.HDR_TYPE_HDR10_PLUS))
            hasHlg to hasPq
        }.getOrDefault(false to false)
    }
}

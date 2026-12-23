// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.livepip

import android.annotation.SuppressLint
import android.content.Context
import android.os.Build
import android.util.DisplayMetrics
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.livepip.LivePipEdgeHidePolicy.WindowBounds

/**
 * 直播小窗安全边界与显示密度解析辅助（兼容 API 27–37、折叠屏跨屏 DPI 切换与挖孔屏）。
 */
internal object LivePipWindowBoundsResolver {

    fun resolveDensity(root: View, windowManager: WindowManager?): Float {
        val display = root.display
        if (display != null) {
            val dm = DisplayMetrics()
            @Suppress("DEPRECATION")
            try {
                display.getRealMetrics(dm)
            } catch (_: Throwable) {
                // Ignore display metric lookup failures on detaching displays.
            }
            if (dm.density > 0f) return dm.density.coerceAtLeast(1f)
        }
        if (windowManager != null) {
            val dm = DisplayMetrics()
            @Suppress("DEPRECATION")
            try {
                windowManager.defaultDisplay?.getRealMetrics(dm)
            } catch (_: Throwable) {
                // Fallback to resources metrics below.
            }
            if (dm.density > 0f) return dm.density.coerceAtLeast(1f)
        }
        return root.resources.displayMetrics.density.coerceAtLeast(1f)
    }

    fun resolveBounds(root: View, wm: WindowManager?): WindowBounds? {
        if (wm == null) return null
        return runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val metrics = wm.currentWindowMetrics
                val rect = metrics.bounds
                val insets = metrics.windowInsets.getInsetsIgnoringVisibility(
                    WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout()
                )
                WindowBounds(
                    screenWidth = rect.width(),
                    screenHeight = rect.height(),
                    safeLeft = insets.left,
                    safeTop = insets.top,
                    safeRight = insets.right,
                    safeBottom = insets.bottom
                )
            } else {
                val dm = DisplayMetrics()
                @Suppress("DEPRECATION")
                wm.defaultDisplay?.getRealMetrics(dm)
                val rootInsets = root.rootWindowInsets
                var cutLeft = 0
                var cutTop = 0
                var cutRight = 0
                var cutBottom = 0
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    val cutout = rootInsets?.displayCutout
                    if (cutout != null) {
                        cutLeft = cutout.safeInsetLeft
                        cutTop = cutout.safeInsetTop
                        cutRight = cutout.safeInsetRight
                        cutBottom = cutout.safeInsetBottom
                    }
                }
                @Suppress("DEPRECATION")
                val safeLeft = maxOf(rootInsets?.stableInsetLeft ?: 0, cutLeft)
                @Suppress("DEPRECATION")
                val safeTop = maxOf(
                    rootInsets?.stableInsetTop ?: fallbackStatusBarHeight(root.context),
                    cutTop
                )
                @Suppress("DEPRECATION")
                val safeRight = maxOf(rootInsets?.stableInsetRight ?: 0, cutRight)
                @Suppress("DEPRECATION")
                val safeBottom = maxOf(rootInsets?.stableInsetBottom ?: 0, cutBottom)
                WindowBounds(
                    screenWidth = dm.widthPixels,
                    screenHeight = dm.heightPixels,
                    safeLeft = safeLeft,
                    safeTop = safeTop,
                    safeRight = safeRight,
                    safeBottom = safeBottom
                )
            }
        }.getOrNull()?.takeIf { it.isValid }
    }

    @SuppressLint("InternalInsetResource", "DiscouragedApi")
    private fun fallbackStatusBarHeight(context: Context): Int {
        val id = context.resources.getIdentifier("status_bar_height", "dimen", "android")
        return if (id != 0) runCatching { context.resources.getDimensionPixelSize(id) }.getOrDefault(0) else 0
    }
}

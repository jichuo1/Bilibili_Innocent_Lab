// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.hostui.common

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.os.Build
import android.view.View
import android.view.Window
import androidx.annotation.DoNotInline
import androidx.annotation.RequiresApi
import java.util.Collections
import java.util.WeakHashMap

/**
 * 宿主系统栏浅/深色前景的统一读写层。
 *
 * AOSP 的 `InsetsController.getSystemBarsAppearance()` 在窗口尚未由 `WindowInsetsController`
 * 接管（`PRIVATE_FLAG_APPEARANCE_CONTROLLED == 0` 且资源未静态声明 `windowLightStatusBar`）
 * 时恒返回 `0`，即便宿主已通过旧版 `decorView.setSystemUiVisibility(SYSTEM_UI_FLAG_LIGHT_STATUS_BAR)`
 * 启用浅色状态栏（深色图标）。且一旦调用 `WindowInsetsController.setSystemBarsAppearance(...)`，
 * `ViewRootImpl` 会永久置位 `PRIVATE_FLAG_APPEARANCE_CONTROLLED`，导致宿主后续所有
 * `setSystemUiVisibility` 均被框架忽略。
 *
 * 因此读写先识别窗口当前真实生效通道：
 * - `CONTROLLER` 已有非零外观位或本模块已在该窗口写入 controller：走 `WindowInsetsController`；
 * - 否则若旧版 `systemUiVisibility / windowSystemUiVisibility` 存在浅色或沉浸布局位：走
 *   `decorView.systemUiVisibility`，既读取真实有效值也不触发 `PRIVATE_FLAG_APPEARANCE_CONTROLLED`；
 * - 两者皆为 0 时（如 API 30+ 现代 edge-to-edge / `WindowCompat` 暗色窗口）：走 `WindowInsetsController`
 *   （API 30..34 同步镜像 `decorView.systemUiVisibility`，对齐 AndroidX `Impl30`）。
 */
internal object HostSystemBarsAppearance {

    internal enum class Channel { CONTROLLER, LEGACY }

    internal const val NO_CONTROLLER = Int.MIN_VALUE
    internal const val STATE_UNKNOWN = -1
    internal const val STATE_DARK = 0
    internal const val STATE_LIGHT = 1
    internal const val MASK_LIGHT_STATUS = 1 shl 0
    internal const val MASK_LIGHT_NAV = 1 shl 1

    internal const val APPEARANCE_LIGHT_STATUS_BARS_COMPAT = 1 shl 3
    internal const val APPEARANCE_LIGHT_NAVIGATION_BARS_COMPAT = 1 shl 4

    @Suppress("DEPRECATION")
    internal const val LEGACY_LIGHT_STATUS = View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR

    @Suppress("DEPRECATION")
    internal const val LEGACY_LIGHT_NAV = View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR

    @Suppress("DEPRECATION")
    private const val LEGACY_LIGHT_BARS = LEGACY_LIGHT_STATUS or LEGACY_LIGHT_NAV

    @Suppress("DEPRECATION")
    internal const val LEGACY_LAYOUT_BARS =
        View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or
            View.SYSTEM_UI_FLAG_LAYOUT_STABLE or
            View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION

    @Volatile
    private var anyControllerLatched = false
    private val latchedDecorViews: MutableSet<View> = Collections.newSetFromMap(WeakHashMap())

    internal fun isDecorControllerLatched(decor: View?): Boolean {
        if (decor == null || !anyControllerLatched) return false
        return synchronized(latchedDecorViews) { decor in latchedDecorViews }
    }

    internal fun markDecorControllerLatched(decor: View?) {
        if (decor == null) return
        synchronized(latchedDecorViews) {
            latchedDecorViews.add(decor)
            anyControllerLatched = true
        }
    }

    internal fun clearDecorControllerLatchesForTest() {
        synchronized(latchedDecorViews) {
            latchedDecorViews.clear()
            anyControllerLatched = false
        }
    }

    internal fun resolveChannel(
        sdkInt: Int,
        controllerAvailable: Boolean,
        controllerAppearance: Int,
        legacyVisibility: Int,
        controllerLatched: Boolean = false
    ): Channel {
        if (sdkInt < Build.VERSION_CODES.R || !controllerAvailable) return Channel.LEGACY
        if (controllerLatched || controllerAppearance != 0) return Channel.CONTROLLER
        if ((legacyVisibility and (LEGACY_LIGHT_BARS or LEGACY_LAYOUT_BARS)) != 0) return Channel.LEGACY
        return Channel.CONTROLLER
    }

    internal fun readLightBit(
        sdkInt: Int,
        controllerAvailable: Boolean,
        controllerAppearance: Int,
        legacyVisibility: Int,
        controllerBit: Int,
        legacyBit: Int,
        controllerLatched: Boolean = false
    ): Boolean = when (
        resolveChannel(sdkInt, controllerAvailable, controllerAppearance, legacyVisibility, controllerLatched)
    ) {
        Channel.CONTROLLER -> (controllerAppearance and controllerBit) != 0
        Channel.LEGACY -> (legacyVisibility and legacyBit) != 0
    }

    internal fun legacyAfterControllerWrite(
        sdkInt: Int,
        currentLegacyVisibility: Int,
        legacyMask: Int,
        legacyValue: Int
    ): Int = if (sdkInt < 35) {
        // API 30..34：与 AndroidX WindowInsetsControllerCompat$Impl30 读口保持一致。
        (currentLegacyVisibility and legacyMask.inv()) or (legacyValue and legacyMask)
    } else {
        // API 35+：只清不置位，防止外部 Impl35 将 controller 清零后残留旧位误判回旧通道。
        currentLegacyVisibility and (legacyMask and legacyValue.inv()).inv()
    }

    /**
     * 子树旧位回退至 `WindowInsetsController` 且仅改写单栏时，保留另一系统栏当前的旧浅色位，
     * 防止 `PRIVATE_FLAG_APPEARANCE_CONTROLLED` 首次置位把未参与掩码的另一栏意外清成深色。
     */
    internal fun peerLegacyLightAppearance(controllerMask: Int, windowLegacyVisibility: Int): Int {
        var extra = 0
        if ((controllerMask and APPEARANCE_LIGHT_STATUS_BARS_COMPAT) == 0 &&
            (windowLegacyVisibility and LEGACY_LIGHT_STATUS) != 0
        ) {
            extra = extra or APPEARANCE_LIGHT_STATUS_BARS_COMPAT
        }
        if ((controllerMask and APPEARANCE_LIGHT_NAVIGATION_BARS_COMPAT) == 0 &&
            (windowLegacyVisibility and LEGACY_LIGHT_NAV) != 0
        ) {
            extra = extra or APPEARANCE_LIGHT_NAVIGATION_BARS_COMPAT
        }
        return extra
    }

    fun readLightStatusBarState(view: View, controllerLatched: Boolean = false): Int =
        readBarState(view, APPEARANCE_LIGHT_STATUS_BARS_COMPAT, LEGACY_LIGHT_STATUS, controllerLatched)

    fun readLightStatusBars(view: View, controllerLatched: Boolean = false): Boolean? =
        when (readLightStatusBarState(view, controllerLatched)) {
            STATE_LIGHT -> true
            STATE_DARK -> false
            else -> null
        }

    fun readLightNavigationBars(view: View, controllerLatched: Boolean = false): Boolean? =
        when (readBarState(view, APPEARANCE_LIGHT_NAVIGATION_BARS_COMPAT, LEGACY_LIGHT_NAV, controllerLatched)) {
            STATE_LIGHT -> true
            STATE_DARK -> false
            else -> null
        }

    /** 单次快照同时读取状态栏与导航栏浅色掩码；不可用时返回 `-1`。 */
    fun readSystemBarsLightMask(view: View, controllerLatched: Boolean = false): Int {
        val decor = resolveDecorView(view)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val controllerAppearance = Api30.readAppearance(view, decor)
            if (controllerAppearance == NO_CONTROLLER && decor == null) return STATE_UNKNOWN
            val legacyVisibility = readLegacyVisibility(decor)
            val latched = controllerLatched || isDecorControllerLatched(decor)
            val channel = resolveChannel(
                sdkInt = Build.VERSION.SDK_INT,
                controllerAvailable = controllerAppearance != NO_CONTROLLER,
                controllerAppearance = if (controllerAppearance != NO_CONTROLLER) controllerAppearance else 0,
                legacyVisibility = legacyVisibility,
                controllerLatched = latched
            )
            return if (channel == Channel.CONTROLLER) {
                (if ((controllerAppearance and APPEARANCE_LIGHT_STATUS_BARS_COMPAT) != 0) MASK_LIGHT_STATUS else 0) or
                    (if ((controllerAppearance and APPEARANCE_LIGHT_NAVIGATION_BARS_COMPAT) != 0) MASK_LIGHT_NAV else 0)
            } else {
                (if ((legacyVisibility and LEGACY_LIGHT_STATUS) != 0) MASK_LIGHT_STATUS else 0) or
                    (if ((legacyVisibility and LEGACY_LIGHT_NAV) != 0) MASK_LIGHT_NAV else 0)
            }
        }
        if (decor == null) return STATE_UNKNOWN
        val legacyVisibility = readLegacyVisibility(decor)
        return (if ((legacyVisibility and LEGACY_LIGHT_STATUS) != 0) MASK_LIGHT_STATUS else 0) or
            (if ((legacyVisibility and LEGACY_LIGHT_NAV) != 0) MASK_LIGHT_NAV else 0)
    }

    /** 写入状态栏浅/深色前景；返回本次是否使用了 WindowInsetsController 通道。 */
    fun writeLightStatusBars(view: View, light: Boolean, controllerLatched: Boolean = false): Boolean =
        writeBars(
            view = view,
            controllerMask = APPEARANCE_LIGHT_STATUS_BARS_COMPAT,
            controllerValue = if (light) APPEARANCE_LIGHT_STATUS_BARS_COMPAT else 0,
            legacyMask = LEGACY_LIGHT_STATUS,
            legacyValue = if (light) LEGACY_LIGHT_STATUS else 0,
            controllerLatched = controllerLatched
        )

    /** 同步状态栏与导航栏浅/深色前景；单次快照比对，仅在真实有效状态不同时执行写入。 */
    fun applySystemBars(
        view: View,
        lightStatusBars: Boolean,
        lightNavigationBars: Boolean,
        controllerLatched: Boolean = false
    ): Boolean {
        val decor = resolveDecorView(view)
        val controllerMask = APPEARANCE_LIGHT_STATUS_BARS_COMPAT or APPEARANCE_LIGHT_NAVIGATION_BARS_COMPAT
        val controllerValue =
            (if (lightStatusBars) APPEARANCE_LIGHT_STATUS_BARS_COMPAT else 0) or
                (if (lightNavigationBars) APPEARANCE_LIGHT_NAVIGATION_BARS_COMPAT else 0)
        val legacyMask = LEGACY_LIGHT_STATUS or LEGACY_LIGHT_NAV
        val legacyValue =
            (if (lightStatusBars) LEGACY_LIGHT_STATUS else 0) or
                (if (lightNavigationBars) LEGACY_LIGHT_NAV else 0)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val controllerAppearance = Api30.readAppearance(view, decor)
            if (controllerAppearance == NO_CONTROLLER && decor == null) return controllerLatched
            val legacyVisibility = readLegacyVisibility(decor)
            val latched = controllerLatched || isDecorControllerLatched(decor)
            val channel = resolveChannel(
                sdkInt = Build.VERSION.SDK_INT,
                controllerAvailable = controllerAppearance != NO_CONTROLLER,
                controllerAppearance = if (controllerAppearance != NO_CONTROLLER) controllerAppearance else 0,
                legacyVisibility = legacyVisibility,
                controllerLatched = latched
            )
            val alreadyMatches = if (channel == Channel.CONTROLLER) {
                (controllerAppearance and controllerMask) == controllerValue
            } else {
                (legacyVisibility and legacyMask) == legacyValue
            }
            if (alreadyMatches) return latched
            return writeBarsApi30(
                view = view,
                decor = decor,
                controllerAppearance = controllerAppearance,
                channel = channel,
                latched = latched,
                controllerMask = controllerMask,
                controllerValue = controllerValue,
                legacyMask = legacyMask,
                legacyValue = legacyValue
            )
        }
        if (decor != null) {
            val legacyVisibility = readLegacyVisibility(decor)
            if ((legacyVisibility and legacyMask) != legacyValue) {
                writeLegacyDecor(decor, legacyMask, legacyValue)
            }
        }
        return false
    }

    internal fun resolveDecorView(view: View): View? {
        if (view.isAttachedToWindow) {
            view.rootView?.let { return it }
        }
        return resolveHostWindow(view.context)?.decorView ?: view.rootView
    }

    private fun readBarState(
        view: View,
        controllerBit: Int,
        legacyBit: Int,
        controllerLatched: Boolean
    ): Int {
        val decor = resolveDecorView(view)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val controllerAppearance = Api30.readAppearance(view, decor)
            if (controllerAppearance == NO_CONTROLLER && decor == null) return STATE_UNKNOWN
            val light = readLightBit(
                sdkInt = Build.VERSION.SDK_INT,
                controllerAvailable = controllerAppearance != NO_CONTROLLER,
                controllerAppearance = if (controllerAppearance != NO_CONTROLLER) controllerAppearance else 0,
                legacyVisibility = readLegacyVisibility(decor),
                controllerBit = controllerBit,
                legacyBit = legacyBit,
                controllerLatched = controllerLatched || isDecorControllerLatched(decor)
            )
            return if (light) STATE_LIGHT else STATE_DARK
        }
        if (decor == null) return STATE_UNKNOWN
        return if ((readLegacyVisibility(decor) and legacyBit) != 0) STATE_LIGHT else STATE_DARK
    }

    private fun writeBars(
        view: View,
        controllerMask: Int,
        controllerValue: Int,
        legacyMask: Int,
        legacyValue: Int,
        controllerLatched: Boolean
    ): Boolean {
        val decor = resolveDecorView(view)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val controllerAppearance = Api30.readAppearance(view, decor)
            val legacyVisibility = readLegacyVisibility(decor)
            val latched = controllerLatched || isDecorControllerLatched(decor)
            val channel = resolveChannel(
                sdkInt = Build.VERSION.SDK_INT,
                controllerAvailable = controllerAppearance != NO_CONTROLLER,
                controllerAppearance = if (controllerAppearance != NO_CONTROLLER) controllerAppearance else 0,
                legacyVisibility = legacyVisibility,
                controllerLatched = latched
            )
            return writeBarsApi30(
                view = view,
                decor = decor,
                controllerAppearance = controllerAppearance,
                channel = channel,
                latched = latched,
                controllerMask = controllerMask,
                controllerValue = controllerValue,
                legacyMask = legacyMask,
                legacyValue = legacyValue
            )
        }
        if (decor != null) writeLegacyDecor(decor, legacyMask, legacyValue)
        return false
    }

    @RequiresApi(Build.VERSION_CODES.R)
    private fun writeBarsApi30(
        view: View,
        decor: View?,
        controllerAppearance: Int,
        channel: Channel,
        latched: Boolean,
        controllerMask: Int,
        controllerValue: Int,
        legacyMask: Int,
        legacyValue: Int
    ): Boolean {
        if (channel == Channel.CONTROLLER && controllerAppearance != NO_CONTROLLER) {
            if ((controllerAppearance and controllerMask) != controllerValue) {
                Api30.writeAppearance(view, decor, controllerValue, controllerMask)
                markDecorControllerLatched(decor)
                if (decor != null) syncDecorLegacyAfterControllerWrite(decor, legacyMask, legacyValue)
                return true
            }
            return latched || controllerAppearance != 0
        }
        if (decor != null) {
            @Suppress("DEPRECATION")
            val currentDecorVis = decor.systemUiVisibility
            @Suppress("DEPRECATION")
            val windowVis = decor.windowSystemUiVisibility
            val clearedBitsOnlyInSubtree =
                ((legacyMask and legacyValue.inv()) and currentDecorVis.inv() and windowVis) != 0
            if (clearedBitsOnlyInSubtree && controllerAppearance != NO_CONTROLLER) {
                // 浅色位挂在子树 View 而非 DecorView 时，仅清 DecorView 无法覆盖，切至 controller，
                // 并保留另一栏既有浅色位，避免首次置位 PRIVATE_FLAG_APPEARANCE_CONTROLLED 误清另一栏。
                val preservedPeer = peerLegacyLightAppearance(controllerMask, windowVis)
                Api30.writeAppearance(
                    view = view,
                    decor = decor,
                    appearance = controllerValue or preservedPeer,
                    mask = controllerMask or preservedPeer
                )
                markDecorControllerLatched(decor)
                syncDecorLegacyAfterControllerWrite(decor, legacyMask, legacyValue)
                return true
            }
            val updated = (currentDecorVis and legacyMask.inv()) or (legacyValue and legacyMask)
            if (updated != currentDecorVis) {
                @Suppress("DEPRECATION")
                decor.systemUiVisibility = updated
            }
            return false
        }
        if (controllerAppearance != NO_CONTROLLER) {
            if ((controllerAppearance and controllerMask) != controllerValue) {
                Api30.writeAppearance(view, decor, controllerValue, controllerMask)
                return true
            }
            return latched || controllerAppearance != 0
        }
        return latched
    }

    private fun writeLegacyDecor(decor: View, legacyMask: Int, legacyValue: Int) {
        @Suppress("DEPRECATION")
        val currentDecorVis = decor.systemUiVisibility
        val updated = (currentDecorVis and legacyMask.inv()) or (legacyValue and legacyMask)
        if (updated != currentDecorVis) {
            @Suppress("DEPRECATION")
            decor.systemUiVisibility = updated
        }
    }

    @RequiresApi(Build.VERSION_CODES.R)
    private object Api30 {
        @DoNotInline
        fun readAppearance(view: View, decor: View?): Int {
            val controller = view.windowInsetsController ?: decor?.windowInsetsController ?: return NO_CONTROLLER
            return controller.systemBarsAppearance
        }

        @DoNotInline
        fun writeAppearance(view: View, decor: View?, appearance: Int, mask: Int) {
            val controller = view.windowInsetsController ?: decor?.windowInsetsController ?: return
            controller.setSystemBarsAppearance(appearance, mask)
        }
    }

    private fun syncDecorLegacyAfterControllerWrite(decor: View, legacyMask: Int, legacyValue: Int) {
        @Suppress("DEPRECATION")
        val current = decor.systemUiVisibility
        val updated = legacyAfterControllerWrite(Build.VERSION.SDK_INT, current, legacyMask, legacyValue)
        if (updated != current) {
            @Suppress("DEPRECATION")
            decor.systemUiVisibility = updated
        }
    }

    @Suppress("DEPRECATION")
    private fun readLegacyVisibility(decor: View?): Int {
        if (decor == null) return 0
        return decor.systemUiVisibility or decor.windowSystemUiVisibility
    }

    private fun resolveHostWindow(context: Context): Window? {
        var current: Context? = context
        while (current is ContextWrapper) {
            if (current is Activity) return current.window
            current = current.baseContext
        }
        return (current as? Activity)?.window
    }
}

/** 只恢复自己写入的状态栏前景；宿主在页面切换时晚到的设置会成为新的原始值。 */
internal class HostStatusBarContrast internal constructor(
    private val readLight: ((View) -> Boolean?)? = null,
    private val writeLight: ((View, Boolean) -> Unit)? = null
) {
    constructor() : this(readLight = null, writeLight = null)

    private var originalLightStatus: Int = HostSystemBarsAppearance.STATE_UNKNOWN
    private var appliedLightStatus: Int = HostSystemBarsAppearance.STATE_UNKNOWN

    private fun readState(view: View): Int {
        val custom = readLight
        if (custom != null) {
            return when (custom(view)) {
                true -> HostSystemBarsAppearance.STATE_LIGHT
                false -> HostSystemBarsAppearance.STATE_DARK
                null -> HostSystemBarsAppearance.STATE_UNKNOWN
            }
        }
        return HostSystemBarsAppearance.readLightStatusBarState(view)
    }

    private fun write(view: View, light: Boolean) {
        val custom = writeLight
        if (custom != null) {
            custom(view, light)
            return
        }
        HostSystemBarsAppearance.writeLightStatusBars(view, light)
    }

    fun apply(view: View, darkContent: Boolean) {
        val current = readState(view)
        if (current == HostSystemBarsAppearance.STATE_UNKNOWN) return
        val applied = appliedLightStatus
        if (applied == HostSystemBarsAppearance.STATE_UNKNOWN) {
            if (originalLightStatus == HostSystemBarsAppearance.STATE_UNKNOWN) originalLightStatus = current
        } else if (current != applied) {
            originalLightStatus = current
        }
        val target = if (!darkContent) HostSystemBarsAppearance.STATE_LIGHT else HostSystemBarsAppearance.STATE_DARK
        if (current != target) write(view, !darkContent)
        appliedLightStatus = target
    }

    fun restore(view: View) {
        val original = originalLightStatus
        if (original == HostSystemBarsAppearance.STATE_UNKNOWN) return
        val current = readState(view)
        if (current != HostSystemBarsAppearance.STATE_UNKNOWN &&
            current == appliedLightStatus &&
            original != current
        ) {
            write(view, original == HostSystemBarsAppearance.STATE_LIGHT)
        }
        originalLightStatus = HostSystemBarsAppearance.STATE_UNKNOWN
        appliedLightStatus = HostSystemBarsAppearance.STATE_UNKNOWN
    }
}

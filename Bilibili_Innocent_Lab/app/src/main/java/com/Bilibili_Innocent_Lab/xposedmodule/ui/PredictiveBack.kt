// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.ui

import com.Bilibili_Innocent_Lab.xposedmodule.runtime.KavaMemberLookup
import io.github.jichuo1.meguviz.android.extensions.AndroidVersion
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.ref.classOf

/**
 * 预见式返回（Predictive Back）运行时应用。
 *
 * 能力开关是清单级声明（android:enableOnBackInvokedCallback=true，已在 manifest 声明），
 * 公开 SDK 没有 per-window/per-app 的运行时开关，仅有两条隐藏接口（AOSP/CTS 同款通道）：
 * 1. Window#setEnableOnBackInvokedCallback(boolean) —— 即时作用于当前 window；
 * 2. ApplicationInfo#setEnableOnBackInvokedCallback(boolean)（置/清 PRIVATE_FLAG_EXT_
 *    ENABLE_ON_BACK_INVOKED_CALLBACK）—— 影响此后新建的 window/Activity。
 *
 * 两条都反射尽力而为（runCatching 静默），失败（hidden API 限制或 ROM 无此方法）时
 * 保持清单默认（预见式开启），开关语义为「尝试开启/关闭」；实时性上当前 window 走
 * 通道 1，新开界面走通道 2。
 */
object PredictiveBack {

    /**
     * Android 16（API 36）起，系统对 targetSdk 36+ 的应用强制启用预测性返回：
     * Window / ApplicationInfo 的隐藏开关被系统忽略，运行时无法再关闭。
     * 此时设置页开关不再有实际效果，直接隐藏（targetApi 已抬升到 37）。
     */
    val isSystemEnforced: Boolean
        get() = AndroidVersion.isAtLeast(AndroidVersion.BAKLAVA)

    internal fun shouldApplyRuntimeToggle(sdkInt: Int = AndroidVersion.code): Boolean =
        sdkInt >= AndroidVersion.U && sdkInt < AndroidVersion.BAKLAVA

    /** Window 隐藏方法反射缓存（不存在/被拦截时为 null，resolved 标记防止重复探测） */
    @Volatile
    private var windowMethod: java.lang.reflect.Method? = null

    @Volatile
    private var windowMethodResolved = false

    /** ApplicationInfo 隐藏方法反射缓存（同上） */
    @Volatile
    private var appInfoMethod: java.lang.reflect.Method? = null

    @Volatile
    private var appInfoMethodResolved = false

    fun apply(window: android.view.Window?, enabled: Boolean) {
        if (isSystemEnforced || AndroidVersion.isLessThan(AndroidVersion.U) || window == null) return
        // 通道 1：当前 window 即时生效
        val wm = windowMethod ?: if (!windowMethodResolved) {
            KavaMemberLookup.methodOrNull(
                classOf<android.view.Window>(),
                "setEnableOnBackInvokedCallback",
                java.lang.Boolean.TYPE
            ).also {
                windowMethod = it
                windowMethodResolved = true
            }
        } else null
        if (wm != null) runCatching { wm.invoke(window, enabled) }
        // 通道 2：此后新建的 window（重开界面后完全生效）
        val appInfo = runCatching { window.context?.applicationInfo }.getOrNull() ?: return
        val am = appInfoMethod ?: if (!appInfoMethodResolved) {
            KavaMemberLookup.methodOrNull(
                classOf<android.content.pm.ApplicationInfo>(),
                "setEnableOnBackInvokedCallback",
                java.lang.Boolean.TYPE
            ).also {
                appInfoMethod = it
                appInfoMethodResolved = true
            }
        } else null
        if (am != null) runCatching { am.invoke(appInfo, enabled) }
    }
}

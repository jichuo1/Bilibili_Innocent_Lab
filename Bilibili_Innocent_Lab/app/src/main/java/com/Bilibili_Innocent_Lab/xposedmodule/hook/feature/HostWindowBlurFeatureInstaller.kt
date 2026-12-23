// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature

import android.app.Activity
import android.app.Dialog
import android.app.Instrumentation
import android.os.Build
import android.view.View
import android.widget.PopupWindow
import androidx.annotation.DoNotInline
import androidx.annotation.RequiresApi

internal class HostWindowBlurFeatureInstaller(private val enabled: Boolean) : FeatureInstaller {
    override val id = "host_window_blur"

    override fun install(environment: HookEnvironment): FeatureInstallResult {
        if (!enabled) return FeatureInstallResult.Skipped("disabled")
        if (environment.processName != HOST_PACKAGE) return FeatureInstallResult.Skipped("non-main-process")
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return FeatureInstallResult.Skipped("not-applicable-host")
        return installOnS(environment)
    }

    @RequiresApi(31)
    @DoNotInline
    private fun installOnS(environment: HookEnvironment): FeatureInstallResult {
        val windows = HostWindowBlur(HOST_PACKAGE) { stage -> environment.reportRuntimeEvidence(id, stage) }
        val registrar = environment.registrar
        var installed = 0
        runCatching {
            registrar.exact("$id.dialog", Dialog::class.java, "show") {
                after {
                    if (!hasThrowable) (instance as? Dialog)?.window?.let(windows::window)
                }
            }
            installed++
        }.onFailure {
            environment.logError("${id}_dialog", "[BIL] 窗口模糊 Dialog Hook 注册失败: ${it.javaClass.simpleName}")
        }
        runCatching {
            registrar.exact("$id.activity", Instrumentation::class.java, "callActivityOnResume", Activity::class.java) {
                after {
                    if (hasThrowable) return@after
                    val window = (args.firstOrNull() as? Activity)?.window ?: return@after
                    if (window.isFloating) windows.window(window)
                }
            }
            installed++
        }.onFailure {
            environment.logError("${id}_activity", "[BIL] 窗口模糊 Activity Hook 注册失败: ${it.javaClass.simpleName}")
        }
        val integer = Int::class.javaPrimitiveType!!
        // Shorter public overloads delegate to these two entry points.
        for (method in listOf("showAtLocation", "showAsDropDown")) {
            runCatching {
                registrar.exact("$id.$method", PopupWindow::class.java, method, View::class.java, integer, integer, integer) {
                    after {
                        if (hasThrowable) return@after
                        val popup = instance as? PopupWindow ?: return@after
                        val anchor = args.firstOrNull() as? View ?: return@after
                        windows.popup(popup, anchor)
                    }
                }
                installed++
            }.onFailure {
                environment.logError("${id}_$method", "[BIL] 窗口模糊 PopupWindow.$method 注册失败: ${it.javaClass.simpleName}")
            }
        }
        if (installed == 0) return FeatureInstallResult.Skipped("registration-failed")
        environment.reportRuntimeEvidence(id, FeatureRuntimeStage.ADAPTED)
        return FeatureInstallResult.Installed(installed, complete = installed == 4)
    }

    private companion object {
        const val HOST_PACKAGE = "tv.danmaku.bili"
    }
}

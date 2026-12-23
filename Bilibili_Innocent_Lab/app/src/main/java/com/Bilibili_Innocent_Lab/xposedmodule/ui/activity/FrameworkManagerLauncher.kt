// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.ui.activity

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Process
import com.Bilibili_Innocent_Lab.xposedmodule.settings.remote.ModernFrameworkStatus
import io.github.jichuo1.meguviz.android.extensions.AndroidVersion

/**
 * libxposed Service API 没有标准管理器启动接口。这里只返回当前设备上能够解析且允许
 * 普通模块应用启动的显式入口；寄生管理器未导出时保持无入口，不猜测或强行绕过权限。
 */
internal object FrameworkManagerLauncher {
    fun resolve(context: Context, status: ModernFrameworkStatus): Intent? {
        for (target in frameworkManagerTargets(status.name)) {
            val intent = runCatching {
                if (target.activityName == null) {
                    context.packageManager.getLaunchIntentForPackage(target.packageName)
                } else {
                    Intent(Intent.ACTION_MAIN)
                        .addCategory(requireNotNull(target.category))
                        .setComponent(ComponentName(target.packageName, target.activityName))
                }
            }.getOrNull() ?: continue
            if (isLaunchable(context, intent)) return intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return null
    }

    /** 只按包名解析入口；框架名不可用（如 Manager 已被回收）时的兜底。 */
    fun resolvePackage(context: Context, packageName: String): Intent? {
        val intent = runCatching {
            context.packageManager.getLaunchIntentForPackage(packageName)
        }.getOrNull() ?: return null
        return if (isLaunchable(context, intent)) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        else null
    }

    private fun isLaunchable(context: Context, intent: Intent): Boolean {
        val resolveInfo = runCatching {
            if (AndroidVersion.isAtLeast(AndroidVersion.T)) {
                context.packageManager.resolveActivity(
                    intent,
                    PackageManager.ResolveInfoFlags.of(0L)
                )
            } else {
                @Suppress("DEPRECATION")
                context.packageManager.resolveActivity(intent, 0)
            }
        }.getOrNull() ?: return false
        val activityInfo = resolveInfo.activityInfo ?: return false
        val applicationInfo = activityInfo.applicationInfo ?: return false
        val permissionGranted = activityInfo.permission.isNullOrEmpty() || runCatching {
            context.checkSelfPermission(activityInfo.permission) == PackageManager.PERMISSION_GRANTED
        }.getOrDefault(false)
        return canLaunchFrameworkManager(
            activityEnabled = activityInfo.enabled,
            applicationEnabled = applicationInfo.enabled,
            exported = activityInfo.exported,
            sameUid = applicationInfo.uid == Process.myUid(),
            permissionGranted = permissionGranted
        )
    }
}

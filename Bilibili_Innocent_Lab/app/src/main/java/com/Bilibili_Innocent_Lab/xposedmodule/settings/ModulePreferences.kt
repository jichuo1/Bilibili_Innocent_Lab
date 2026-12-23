// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.settings

import android.content.Context
import android.content.SharedPreferences

/**
 * 模块 UI 的私有权威设置。
 *
 * 文件名沿用历史 YukiHookAPI 默认值，迁移到 Modern Xposed API 时不会丢失现有设置。
 */
internal fun Context.modulePreferences(): SharedPreferences {
    val appContext = applicationContext ?: this
    return appContext.getSharedPreferences(
        "${appContext.packageName}_preferences",
        Context.MODE_PRIVATE
    )
}

/** 迁移期保持原有调用形状，来源已是标准 Android 私有偏好。 */
internal fun Context.prefs(): SharedPreferences = modulePreferences()

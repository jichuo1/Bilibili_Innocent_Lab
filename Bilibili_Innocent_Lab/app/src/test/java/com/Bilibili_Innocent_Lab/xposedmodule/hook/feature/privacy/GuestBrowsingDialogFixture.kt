// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.bilibili.app.dialogmanager

import android.content.Context

/** 8.90.2 的精确签名；队列行为由测试 Chain 模拟，不运行 Android Context。 */
class MainDialogManager {
    class DialogManagerInfo(private val mKey: String?, private val failRead: Boolean = false) {
        fun getKey(): String? {
            check(!failRead) { "fixture key read failure" }
            return mKey
        }
    }

    companion object {
        @JvmStatic
        fun addDialog(info: DialogManagerInfo, context: Context?): Boolean =
            context != null && info.getKey() != null

        @JvmStatic
        fun addDialog(info: DialogManagerInfo): Boolean = info.getKey() != null
    }
}

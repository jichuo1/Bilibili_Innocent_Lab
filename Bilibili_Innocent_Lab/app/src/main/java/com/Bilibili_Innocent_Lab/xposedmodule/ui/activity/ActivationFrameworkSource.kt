// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.ui.activity

import com.Bilibili_Innocent_Lab.xposedmodule.settings.remote.ModernFrameworkStatus
import com.Bilibili_Innocent_Lab.xposedmodule.settings.remote.isLspatch

/** 宿主回执确认了加载框架；只有同框架的在线服务才能补充 API 版本。 */
internal data class ActivationFrameworkSource(val name: String, val apiVersion: Int?) {
    companion object {
        fun lspatch(service: ModernFrameworkStatus) = ActivationFrameworkSource(
            name = "LSPatch",
            apiVersion = service.apiVersion.takeIf {
                service.connected && service.capable && service.isLspatch && it > 0
            }
        )
    }
}

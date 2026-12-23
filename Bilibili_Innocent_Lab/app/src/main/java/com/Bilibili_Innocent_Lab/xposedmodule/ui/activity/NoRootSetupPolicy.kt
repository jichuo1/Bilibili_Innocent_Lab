// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.ui.activity

import com.Bilibili_Innocent_Lab.xposedmodule.runtime.noroot.HostConfigChannel

/** 配置入口跟随实际宿主通道，不跟随最后连接的管理器。 */
internal data class NoRootSetupPolicy(val lspatch: Boolean) {
    val needsOptIn: Boolean get() = !lspatch
    val managerPackage: String get() = if (lspatch) "org.lsposed.lspatch" else "top.nkbe.npatch"

    companion object {
        fun forChannel(channel: HostConfigChannel) = NoRootSetupPolicy(channel == HostConfigChannel.LSPATCH)
    }
}

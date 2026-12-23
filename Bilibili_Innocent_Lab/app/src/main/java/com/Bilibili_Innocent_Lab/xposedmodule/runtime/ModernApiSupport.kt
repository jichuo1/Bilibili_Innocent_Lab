// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.runtime

/**
 * Modern 接口边界。MeguvizHook 一个 APK 只选一个后端，本模块固定使用 API 102 后端，
 * 所以只提供 API 101 的框架不再受支持（module.prop 的 minApiVersion 同为 102，由框架拒绝加载）。
 */
internal object ModernApiSupport {
    const val MIN_API = 102
}

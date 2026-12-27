// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.hostperf

/**
 * 宿主性能优化 4 域独立配置真源（全部默认关闭，不绑定宿主界面省电策略）。
 *
 * 仅当启用了需要后台 DEX 结构适配的域（[lazyProcessEnabled] 或 [runtimeTrimEnabled]）时，
 * [requiresPerfAdapter] 才为 `true`，避免未启用用户白耗 `AdaptDomain.HOST_PERF` 扫描开销。
 */
internal data class HostPerfConfig(
    val idleRenderEnabled: Boolean = false,
    val chronosEnabled: Boolean = false,
    val lazyProcessEnabled: Boolean = false,
    val runtimeTrimEnabled: Boolean = false
) {
    val requiresPerfAdapter: Boolean
        get() = lazyProcessEnabled || runtimeTrimEnabled
}

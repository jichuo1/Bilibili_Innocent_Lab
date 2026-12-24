// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.Bilibili_Innocent_Lab.xposedmodule.plugin.runtime

import com.bilab.plugin.api.model.PluginProcessScope

/**
 * 双进程（主进程与 `:ijkservice` 媒体进程）作用域匹配器。
 */
internal object PluginProcessMatcher {
    private const val DEFAULT_MAIN_PACKAGE = "tv.danmaku.bili"
    private const val IJK_SUFFIX = ":ijkservice"

    fun resolveScope(
        processName: String,
        mainPackage: String = DEFAULT_MAIN_PACKAGE
    ): PluginProcessScope? = when (processName) {
        mainPackage -> PluginProcessScope.MAIN
        "$mainPackage$IJK_SUFFIX" -> PluginProcessScope.IJK_SERVICE
        else -> null
    }

    fun matchesTargetProcesses(
        processName: String,
        targetProcesses: Set<PluginProcessScope>,
        mainPackage: String = DEFAULT_MAIN_PACKAGE
    ): Boolean {
        val current = resolveScope(processName, mainPackage) ?: return false
        return current in targetProcesses
    }

    /**
     * 索引预过滤重载：空列表表示旧索引未持久化作用域声明，放行交由解包后 manifest 二次校验。
     */
    fun matchesTargetProcesses(
        targetProcesses: List<String>,
        processName: String,
        mainPackage: String = DEFAULT_MAIN_PACKAGE
    ): Boolean {
        if (targetProcesses.isEmpty()) return true
        val scopes = targetProcesses.mapNotNullTo(HashSet()) { name ->
            PluginProcessScope.entries.firstOrNull { it.name == name }
        }
        if (scopes.isEmpty()) return false
        return matchesTargetProcesses(processName, scopes, mainPackage)
    }
}

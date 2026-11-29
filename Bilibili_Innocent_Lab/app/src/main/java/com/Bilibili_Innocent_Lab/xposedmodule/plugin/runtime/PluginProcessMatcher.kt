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
}

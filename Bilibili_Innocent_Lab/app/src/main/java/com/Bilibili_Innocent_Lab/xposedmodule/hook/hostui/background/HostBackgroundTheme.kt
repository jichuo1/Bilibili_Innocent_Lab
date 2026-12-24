// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.Bilibili_Innocent_Lab.xposedmodule.hook.hostui.background

import android.content.Context
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.HookEnvironment
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.KavaMemberLookup
import java.util.concurrent.atomic.AtomicBoolean

/** 只覆盖宿主主题读取，不写主题偏好；换回其他预设后冷启动即恢复宿主原选择。 */
internal object HostBackgroundTheme {
    fun install(environment: HookEnvironment, preset: HostBackgroundPreset): Int {
        if (!preset.isCelestial) return 0
        if (environment.processName != "tv.danmaku.bili" && !environment.processName.startsWith("tv.danmaku.bili:")) return 0
        val loader = environment.classLoader ?: return 0
        return runCatching {
            val theme = KavaMemberLookup.classOrNull(loader, "com.bilibili.lib.ui.util.MultipleThemeUtils")
                ?: error("Missing host theme utility")
            val current = KavaMemberLookup.methodOrNull(theme, "getCurrentThemeId", Context::class.java)
                ?: error("Missing host theme selection")
            val follow = KavaMemberLookup.methodOrNull(theme, "isNightFollowSystem", Context::class.java)
                ?: error("Missing host system-theme policy")
            val night = KavaMemberLookup.fieldOrNull(theme, "NIGHT_THEME_ID")?.getInt(null)
                ?: error("Missing host night theme id")
            // 仅在两条 Hook 全部注册成功后才原子开启覆盖，避免第二条失败后残留半套主题覆盖。
            val activated = AtomicBoolean(false)
            environment.registrar.exact("host_background.theme", current.declaringClass, current.name, *current.parameterTypes) {
                after { if (!hasThrowable && activated.get()) result = night }
            }
            environment.registrar.exact("host_background.theme_follow_system", follow.declaringClass, follow.name, *follow.parameterTypes) {
                after { if (!hasThrowable && activated.get()) result = false }
            }
            activated.set(true)
            environment.logInfo("host_background_night_theme", "[BIL] 夜空背景自动使用宿主深色主题，原主题偏好保留")
            2
        }.getOrElse {
            environment.logError("host_background_night_theme_error", "[BIL] 夜空背景深色主题安装失败: $it")
            0
        }
    }
}

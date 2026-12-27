// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.Bilibili_Innocent_Lab.xposedmodule.settings.backup.specs

import com.Bilibili_Innocent_Lab.xposedmodule.R
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.FeaturePreferences
import com.Bilibili_Innocent_Lab.xposedmodule.settings.backup.SettingSpec
import com.Bilibili_Innocent_Lab.xposedmodule.settings.backup.SettingsCatalog

internal object HostPerfCatalogSpecs {
    val hostPerfSpecs: List<SettingSpec> = listOf(
        boolSpec(
            SettingsCatalog.ID_HOST_PERF_IDLE_RENDER,
            FeaturePreferences.HOST_PERF_IDLE_RENDER,
            R.string.host_perf_idle_render,
            default = false,
            introducedCatalogVersion = 102
        ),
        boolSpec(
            SettingsCatalog.ID_HOST_PERF_CHRONOS,
            FeaturePreferences.HOST_PERF_CHRONOS,
            R.string.host_perf_chronos,
            default = false,
            introducedCatalogVersion = 102
        ),
        boolSpec(
            SettingsCatalog.ID_HOST_PERF_LAZY_PROCESS,
            FeaturePreferences.HOST_PERF_LAZY_PROCESS,
            R.string.host_perf_lazy_process,
            default = false,
            introducedCatalogVersion = 102
        ),
        boolSpec(
            SettingsCatalog.ID_HOST_PERF_RUNTIME_TRIM,
            FeaturePreferences.HOST_PERF_RUNTIME_TRIM,
            R.string.host_perf_runtime_trim,
            default = false,
            introducedCatalogVersion = 102
        )
    )
}

// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.ui.theme

import android.app.UiModeManager
import android.app.WallpaperManager
import android.content.Context
import android.content.res.Configuration
import android.os.Build
import androidx.annotation.DoNotInline
import androidx.annotation.RequiresApi
import com.Bilibili_Innocent_Lab.xposedmodule.settings.appearance.MaterialColorSpec
import com.Bilibili_Innocent_Lab.xposedmodule.settings.appearance.MaterialColorSource
import com.Bilibili_Innocent_Lab.xposedmodule.settings.appearance.MaterialColorSpecStore
import io.github.jichuo1.meguviz.android.extensions.AndroidVersion
import com.kyant.m3color.dynamiccolor.ColorSpec
import com.kyant.m3color.dynamiccolor.DynamicScheme
import com.kyant.m3color.dynamiccolor.MaterialDynamicColors
import com.kyant.m3color.hct.Hct
import com.kyant.m3color.scheme.SchemeTonalSpot

/**
 * Material You（莫奈）动态取色工具。
 *
 * 使用 GitHub 开源项目 Kyant0/m3color（Google material-color-utilities 的 Java 端口）
 * 从壁纸提取种子色，并生成完整的 Material 3 动态调色板（HCT 色彩空间 + TonalSpot 方案）。
 *
 * @property primary 主色（ARGB）
 * @property onPrimary 主色上的文字色
 * @property secondary 次色
 * @property tertiary 第三色
 * @property surface 表面色
 * @property background 背景色
 * @property surfaceVariant 表面变体色（用于强调区域）
 */
class MonetColors(
    val primary: Int,
    val onPrimary: Int,
    val secondary: Int,
    val tertiary: Int,
    val surface: Int,
    val background: Int,
    val surfaceVariant: Int
) {
    companion object {
        /** 回退种子色（取壁纸失败时使用） */
        private const val FALLBACK_SEED = 0xFF656565.toInt()

        /** 从系统壁纸提取种子色并生成 Monet 调色板 */
        fun fromWallpaper(context: Context): MonetColors =
            fromModuleSource(context, ModulePaletteSource(MaterialColorSource.SYSTEM))

        internal fun fromModuleSource(context: Context, source: ModulePaletteSource): MonetColors {
            val seed = MonetSeedPolicy.forSource(source.mode, source.imageSeed) { systemSeed(context) } ?: FALLBACK_SEED
            return fromSeed(seed, context.isSystemInDarkMode(), MaterialColorSpecStore.read(context), readSystemContrast(context))
        }

        private fun systemSeed(context: Context): Int? {
            // 来源链见 MonetSeedPolicy：壁纸取色 → 平台强调色 → 上次成功值 → 中性灰。
            // 旧实现只有"壁纸取色 ?: 中性灰"，而壁纸取色对动态壁纸/部分 OEM ROM 会返回
            // null——灰种子 chroma≈0，推导出的整套调色板完全去饱和，现场就是"全界面没有颜色"。
            val wallpaper = extractSeedColor(context)
            // 壁纸取色成功时不再多查一次平台资源：保持旧路径的取值与开销逐字不变。
            val systemAccent = if (wallpaper == null) systemAccentSeed(context) else null
            val cached = MonetSeedCache.read(context)
            val live = wallpaper ?: systemAccent
            if (live != null && MonetSeedPolicy.shouldRemember(live, cached)) {
                MonetSeedCache.remember(context, live)
            }
            return MonetSeedPolicy.resolve(wallpaper, systemAccent, cached)
        }

        /** 从指定种子色生成 Monet 调色板 */
        fun fromSeed(seedArgb: Int, isDark: Boolean): MonetColors =
            fromSeed(seedArgb, isDark, MaterialColorSpec.DEFAULT, 0.0)

        /** 按用户选择的 Material 规范从指定种子色生成调色板。 */
        internal fun fromSeed(
            seedArgb: Int,
            isDark: Boolean,
            colorSpec: MaterialColorSpec,
            contrastLevel: Double = 0.0
        ): MonetColors {
            val hct = Hct.fromInt(seedArgb)
            val specVersion = when (colorSpec) {
                MaterialColorSpec.SPEC_2021 -> ColorSpec.SpecVersion.SPEC_2021
                MaterialColorSpec.SPEC_2025 -> ColorSpec.SpecVersion.SPEC_2025
            }
            val safeContrast = if (contrastLevel.isFinite()) contrastLevel.coerceIn(-1.0, 1.0) else 0.0
            val scheme = SchemeTonalSpot(
                hct,
                isDark,
                safeContrast,
                specVersion,
                DynamicScheme.Platform.PHONE
            )
            val dynamicColors = MaterialDynamicColors()
            return MonetColors(
                primary = dynamicColors.primary().getArgb(scheme),
                onPrimary = dynamicColors.onPrimary().getArgb(scheme),
                secondary = dynamicColors.secondary().getArgb(scheme),
                tertiary = dynamicColors.tertiary().getArgb(scheme),
                surface = dynamicColors.surface().getArgb(scheme),
                background = dynamicColors.background().getArgb(scheme),
                surfaceVariant = dynamicColors.surfaceVariant().getArgb(scheme)
            )
        }

        internal fun sanitizeContrastLevel(rawContrast: Float): Double =
            if (rawContrast.isFinite()) rawContrast.toDouble().coerceIn(-1.0, 1.0) else 0.0

        internal fun canQueryWallpaperColors(
            sdkInt: Int = AndroidVersion.code,
            wallpaperSupported: Boolean = true
        ): Boolean = sdkInt >= Build.VERSION_CODES.O_MR1 && wallpaperSupported

        private fun readSystemContrast(context: Context): Double {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) return 0.0
            return ContrastApi34.readContrast(context)
        }

        @RequiresApi(34)
        private object ContrastApi34 {
            @DoNotInline
            fun readContrast(context: Context): Double = runCatching {
                val uiModeManager = context.getSystemService(Context.UI_MODE_SERVICE) as? UiModeManager
                uiModeManager?.contrast?.let(::sanitizeContrastLevel) ?: 0.0
            }.getOrDefault(0.0)
        }

        /**
         * 平台 Material You 强调色（API 31+）。
         *
         * 它由系统自己从壁纸/主题算出，无需任何权限，且**能反映用户在主题设置里手动挑的
         * 颜色**——`getWallpaperColors` 反映不了这一层，对动态壁纸还会直接返回 null。
         * 作为壁纸取色的第一顺位兜底，把"取不到颜色"的概率压到接近零。
         */
        private fun systemAccentSeed(context: Context): Int? {
            if (AndroidVersion.isLessThan(AndroidVersion.S)) return null
            return runCatching {
                context.getColor(android.R.color.system_accent1_500)
            }.getOrNull()
        }

        /** Android 8.1+ (API 27+) 在壁纸能力可用且权限允许时提取壁纸主色。 */
        private fun extractSeedColor(context: Context): Int? {
            if (!canQueryWallpaperColors()) return null
            return try {
                val manager = WallpaperManager.getInstance(context)
                if (!manager.isWallpaperSupported) return null
                val colors = manager.getWallpaperColors(WallpaperManager.FLAG_SYSTEM)
                colors?.primaryColor?.toArgb()
            } catch (t: Throwable) {
                null
            }
        }
    }
}

/** 判断系统是否处于夜间模式 */
private fun Context.isSystemInDarkMode(): Boolean {
    val mask = resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK
    return mask == Configuration.UI_MODE_NIGHT_YES
}

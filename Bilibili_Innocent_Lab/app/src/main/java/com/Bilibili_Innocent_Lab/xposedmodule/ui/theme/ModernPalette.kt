// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.ui.theme

import android.content.Context
import io.github.jichuo1.meguviz.android.extensions.isUiInNightMode

/** Module windows use the selected accents and keep large surfaces neutral and readable. */
internal object ModernPalette {
    fun resolve(context: Context, source: ModulePaletteSource = ModuleBackgroundSeed.selection(context)): MonetColors = from(
        MonetColors.fromModuleSource(context, source),
        context.resources.configuration.isUiInNightMode
    )

    fun from(accent: MonetColors, dark: Boolean): MonetColors = MonetColors(
        primary = accent.primary,
        onPrimary = accent.onPrimary,
        secondary = accent.secondary,
        tertiary = accent.tertiary,
        background = if (dark) 0xFF101114.toInt() else 0xFFF3F2F6.toInt(),
        surface = if (dark) 0xFF24252A.toInt() else 0xFFFCFBFE.toInt(),
        surfaceVariant = if (dark) 0xFF292A30.toInt() else 0xFFF8F7FB.toInt()
    )
}

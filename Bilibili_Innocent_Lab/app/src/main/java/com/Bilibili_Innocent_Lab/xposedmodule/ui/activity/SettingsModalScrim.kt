// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.ui.activity

import android.graphics.Color
import androidx.core.graphics.ColorUtils

/** 浅色使用背景色薄纱，深色使用 40% 黑；所有设置弹窗共用同一背板。 */
internal object SettingsModalScrim {
    fun color(surface: Int, background: Int): Int =
        if (ColorUtils.calculateLuminance(surface) < 0.5) 0x66000000
        else ColorUtils.setAlphaComponent(ColorUtils.blendARGB(background, Color.BLACK, 0.08f), 0x80)
}

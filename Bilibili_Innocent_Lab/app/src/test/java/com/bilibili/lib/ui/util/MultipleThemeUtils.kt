// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.bilibili.lib.ui.util

import android.content.Context

object MultipleThemeUtils {
    @JvmField val NIGHT_THEME_ID = 1
    @JvmField var savedTheme = 8
    @JvmField var followSystem = true
    @JvmStatic fun getCurrentThemeId(context: Context?): Int = savedTheme
    @JvmStatic fun isNightFollowSystem(context: Context?): Boolean = followSystem
}

// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.Bilibili_Innocent_Lab.xposedmodule.ui.activity

import android.content.Context
import android.util.AttributeSet
import com.lumen.coacervation.engine.controls.LumenControls
import com.lumen.coacervation.engine.motion.pager.LumenPagePager

/** Host switch drawable adapter; LCE owns paging, gestures and animation. */
internal class SettingsPagePager(context: Context, attrs: AttributeSet? = null) : LumenPagePager(context, attrs) {
    init {
        switchParts = { view -> LumenControls.switchParts(view) ?: frameworkSwitchParts(view) }
    }
}

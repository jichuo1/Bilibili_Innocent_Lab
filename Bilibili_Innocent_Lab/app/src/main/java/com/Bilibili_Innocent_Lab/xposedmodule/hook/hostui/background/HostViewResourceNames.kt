// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.hostui.background

import android.content.res.Resources
import android.view.View
import com.Bilibili_Innocent_Lab.xposedmodule.hook.hostui.common.HostViewResourceNames as SharedHostViewResourceNames

/** 委托至 [com.Bilibili_Innocent_Lab.xposedmodule.hook.hostui.common.HostViewResourceNames]；保留同包测试入口。 */
internal object HostViewResourceNames {
    fun <T> inPass(block: () -> T): T = SharedHostViewResourceNames.inPass(block)

    fun name(view: View): String = SharedHostViewResourceNames.name(view)

    internal fun name(resources: Resources, id: Int): String = SharedHostViewResourceNames.name(resources, id)
}

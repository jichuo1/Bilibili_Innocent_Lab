// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.hostui.cards

import androidx.annotation.DoNotInline
import androidx.annotation.RequiresApi
import com.lumen.coacervation.engine.host.LumenDrawableScene

@RequiresApi(29)
internal class HostCardMaterialSceneApi29(scale: Float = 1f) :
    HostCardMaterialScene by LumenDrawableScene.create(hardware = true, scale = scale) {
    companion object {
        @DoNotInline
        @JvmStatic
        fun create(scale: Float = 1f): HostCardMaterialScene = HostCardMaterialSceneApi29(scale)
    }
}

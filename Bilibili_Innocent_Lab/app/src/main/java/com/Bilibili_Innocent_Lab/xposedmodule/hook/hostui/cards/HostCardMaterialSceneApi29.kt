// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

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

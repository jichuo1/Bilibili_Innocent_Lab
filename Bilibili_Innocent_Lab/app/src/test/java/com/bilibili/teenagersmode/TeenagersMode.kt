// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.bilibili.teenagersmode

class TeenagersMode {
    var enabled = false
    fun isEnable(scene: String) = enabled
    companion object {
        private val singleton = TeenagersMode()
        @JvmStatic fun getInstance() = singleton
    }
}

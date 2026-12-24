// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.bilibili.app.comm.restrict

enum class RestrictedType { LESSONS }
class RestrictedMode {
    companion object {
        var enabled = false
        @JvmStatic fun isEnable(type: RestrictedType, scene: String) = enabled
    }
}

// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package tv.danmaku.biliplayerv2.service.setting

interface IPlayerSettingService {
    companion object {
        fun getInt(key: String, defaultValue: Int): Int = defaultValue
        fun getBoolean(key: String, defaultValue: Boolean): Boolean = defaultValue
    }
}

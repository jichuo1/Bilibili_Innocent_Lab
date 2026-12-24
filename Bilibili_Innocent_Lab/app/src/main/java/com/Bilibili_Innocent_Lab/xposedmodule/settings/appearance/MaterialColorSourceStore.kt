// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.Bilibili_Innocent_Lab.xposedmodule.settings.appearance

import android.annotation.SuppressLint
import android.content.Context
import com.Bilibili_Innocent_Lab.xposedmodule.settings.modulePreferences

internal enum class MaterialColorSource(val storageValue: String) {
    SYSTEM("system"),
    IMAGE("image"),
    MIXED("mixed");

    companion object {
        val DEFAULT = SYSTEM

        fun fromStorageValue(value: String?): MaterialColorSource =
            entries.firstOrNull { it.storageValue == value } ?: DEFAULT
    }
}

internal object MaterialColorSourceStore {
    const val PREF_KEY = "material_color_source"

    fun read(context: Context): MaterialColorSource = runCatching {
        MaterialColorSource.fromStorageValue(context.modulePreferences().getString(PREF_KEY, null))
    }.getOrDefault(MaterialColorSource.DEFAULT)

    @SuppressLint("UseKtx")
    fun write(context: Context, source: MaterialColorSource): Boolean = runCatching {
        val prefs = context.modulePreferences()
        prefs.edit().putString(PREF_KEY, source.storageValue).commit() &&
            prefs.getString(PREF_KEY, null) == source.storageValue
    }.getOrDefault(false)
}

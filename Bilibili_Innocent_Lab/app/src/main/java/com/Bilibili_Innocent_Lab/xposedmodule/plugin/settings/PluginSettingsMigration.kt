// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.plugin.settings

import android.content.Context
import android.util.Log
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.container.PluginRepository
import com.Bilibili_Innocent_Lab.xposedmodule.provider.PluginPayloadProvider
import com.bilab.core.settings.PluginSettingKeySpace
import java.util.concurrent.atomic.AtomicBoolean

@Volatile
private var migratedInProcess = false
private val migrationLock = Any()
private val backgroundScheduled = AtomicBoolean(false)

internal fun scheduleLegacyPluginSettingsMigration(context: Context) {
    if (migratedInProcess || !backgroundScheduled.compareAndSet(false, true)) return
    val appContext = context.applicationContext ?: context
    val thread = Thread({
        ensureLegacyPluginSettingsMigrated(appContext)
    }, "bil-plugin-settings-migrate")
    thread.isDaemon = true
    thread.start()
}

internal fun ensureLegacyPluginSettingsMigrated(context: Context) {
    if (migratedInProcess) return
    synchronized(migrationLock) {
        if (migratedInProcess) return
        val target = context.getSharedPreferences(PluginPayloadProvider.SETTINGS_PREFS_NAME, Context.MODE_PRIVATE)
        if (target.contains("migration_complete")) {
            migratedInProcess = true
            return
        }
        val legacy = context.getSharedPreferences("plugin_settings", Context.MODE_PRIVATE).all
        runCatching {
            val owners = if (legacy.isEmpty()) {
                emptyList()
            } else {
                PluginRepository.fromContext(context).exportIndexDocument().entries.map { it.pluginId }
            }
            val editor = target.edit()
            migrateLegacyPluginSettingsEntries(
                legacyEntries = legacy,
                owners = owners,
                existingKeys = target.all.keys,
                putBoolean = editor::putBoolean,
                putInt = editor::putInt,
                putString = editor::putString
            )
            check(editor.putBoolean("migration_complete", true).commit())
            migratedInProcess = true
        }.onFailure {
            Log.w("BIL", "Plugin settings migration deferred")
        }
    }
}

internal fun migrateLegacyPluginSettings(context: Context) =
    ensureLegacyPluginSettingsMigrated(context)

internal fun migrateLegacyPluginSettingsEntries(
    legacyEntries: Map<String, *>,
    owners: List<String>,
    existingKeys: Set<String>,
    putBoolean: (String, Boolean) -> Unit,
    putInt: (String, Int) -> Unit,
    putString: (String, String) -> Unit
) {
    for ((key, value) in legacyEntries) {
        // The old flat format cannot establish ownership where installed namespaces overlap.
        val owner = owners.singleOrNull { key.startsWith("plg.$it.") } ?: continue
        val scopedKey = runCatching {
            PluginSettingKeySpace.keyFor(owner, key.removePrefix("plg.$owner."))
        }.getOrNull() ?: continue
        if (scopedKey in existingKeys) continue
        when (value) {
            is Boolean -> putBoolean(scopedKey, value)
            is Int -> putInt(scopedKey, value)
            is String -> putString(scopedKey, value)
        }
    }
}

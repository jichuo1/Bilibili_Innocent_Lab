package com.Bilibili_Innocent_Lab.xposedmodule.plugin.settings

import android.content.Context
import android.util.Log
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.container.PluginRepository
import com.Bilibili_Innocent_Lab.xposedmodule.provider.PluginPayloadProvider
import com.bilab.core.settings.PluginSettingKeySpace

internal fun migrateLegacyPluginSettings(context: Context) {
    val target = context.getSharedPreferences(PluginPayloadProvider.SETTINGS_PREFS_NAME, Context.MODE_PRIVATE)
    if (target.contains("migration_complete")) return
    val legacy = context.getSharedPreferences("plugin_settings", Context.MODE_PRIVATE).all
    runCatching {
        val owners = if (legacy.isEmpty()) emptyList() else
            PluginRepository.fromContext(context).exportIndexDocument().entries.map { it.pluginId }
        val editor = target.edit()
        for ((key, value) in legacy) {
            // The old flat format cannot establish ownership where installed namespaces overlap.
            val owner = owners.singleOrNull { key.startsWith("plg.$it.") } ?: continue
            val scopedKey = PluginSettingKeySpace.keyFor(owner, key.removePrefix("plg.$owner."))
            if (target.contains(scopedKey)) continue
            when (value) {
                is Boolean -> editor.putBoolean(scopedKey, value)
                is Int -> editor.putInt(scopedKey, value)
                is String -> editor.putString(scopedKey, value)
            }
        }
        check(editor.putBoolean("migration_complete", true).commit())
    }.onFailure { Log.w("BIL", "Plugin settings migration deferred", it) }
}

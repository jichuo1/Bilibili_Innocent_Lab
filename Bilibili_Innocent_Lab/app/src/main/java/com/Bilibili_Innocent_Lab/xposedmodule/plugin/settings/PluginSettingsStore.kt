// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.Bilibili_Innocent_Lab.xposedmodule.plugin.settings

import android.content.SharedPreferences
import com.bilab.core.settings.CoreSettingDefinition
import com.bilab.core.settings.CoreSettingValidator
import com.bilab.core.settings.CoreSettingValue
import com.bilab.core.settings.CoreSettingValueType
import com.bilab.core.settings.PluginSettingKeySpace
import com.bilab.plugin.api.model.PluginManifest
import com.bilab.plugin.api.model.PluginSettingExportPolicy
import com.bilab.plugin.api.model.PluginSettingField
import com.bilab.plugin.api.model.PluginSettingSchema
import org.json.JSONArray
import org.json.JSONObject
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap

internal data class PluginSettingsRawSnapshot(
    val pluginId: String,
    val schemaVersion: Int = 1,
    val entries: Map<String, Any>
)

internal data class PluginSettingsRestoreReport(
    val pluginId: String,
    val restoredKeys: Set<String>,
    val unknownFromNewerKeys: Set<String>,
    val skippedExportNeverKeys: Set<String>,
    val rejectedForeignKeys: Set<String>,
    val rejectedInvalidKeys: Set<String>
)

/**
 * Abstract storage backend for plugin-namespaced preferences (`plg.<pluginId>.<localKey>`).
 */
internal interface PluginPreferenceBackend {
    fun getBoolean(key: String, default: Boolean): Boolean
    fun getInt(key: String, default: Int): Int
    fun getString(key: String, default: String): String
    fun putBoolean(key: String, value: Boolean)
    fun putInt(key: String, value: Int)
    fun putString(key: String, value: String)
    fun rawAllEntries(): Map<String, Any> = emptyMap()
    fun removeKey(key: String) {}
}

/**
 * Thread-safe in-memory backend for JVM tests and isolated plugin snapshots.
 */
internal class InMemoryPluginPreferenceBackend(
    initial: Map<String, Any> = emptyMap()
) : PluginPreferenceBackend {
    private val store = ConcurrentHashMap<String, Any>().apply {
        initial.forEach { (key, value) ->
            if (value is Boolean || value is Int || value is String) {
                put(key, value)
            }
        }
    }

    override fun getBoolean(key: String, default: Boolean): Boolean =
        store[key] as? Boolean ?: default

    override fun getInt(key: String, default: Int): Int =
        store[key] as? Int ?: default

    override fun getString(key: String, default: String): String =
        store[key] as? String ?: default

    override fun putBoolean(key: String, value: Boolean) {
        store[key] = value
    }

    override fun putInt(key: String, value: Int) {
        store[key] = value
    }

    override fun putString(key: String, value: String) {
        store[key] = value
    }

    fun contains(key: String): Boolean = store.containsKey(key)

    fun keys(): Set<String> = store.keys.toSet()

    fun remove(key: String): Any? = store.remove(key)

    fun clear() = store.clear()

    fun rawSnapshot(): Map<String, Any> = Collections.unmodifiableMap(LinkedHashMap(store))

    override fun rawAllEntries(): Map<String, Any> = rawSnapshot()

    override fun removeKey(key: String) {
        store.remove(key)
    }
}

/**
 * Android [SharedPreferences]-backed storage adapter strictly scoped for plugin preferences.
 */
internal class SharedPreferencesPluginPreferenceBackend(
    private val prefs: SharedPreferences
) : PluginPreferenceBackend {
    override fun getBoolean(key: String, default: Boolean): Boolean =
        prefs.getBoolean(key, default)

    override fun getInt(key: String, default: Int): Int =
        prefs.getInt(key, default)

    override fun getString(key: String, default: String): String =
        prefs.getString(key, default) ?: default

    override fun putBoolean(key: String, value: Boolean) {
        prefs.edit().putBoolean(key, value).apply()
    }

    override fun putInt(key: String, value: Int) {
        prefs.edit().putInt(key, value).apply()
    }

    override fun putString(key: String, value: String) {
        prefs.edit().putString(key, value).apply()
    }

    override fun rawAllEntries(): Map<String, Any> = Collections.unmodifiableMap(
        LinkedHashMap<String, Any>().apply {
            for ((k, v) in prefs.all) {
                if (v is Boolean || v is Int || v is String) {
                    put(k, v)
                }
            }
        }
    )

    override fun removeKey(key: String) {
        prefs.edit().remove(key).apply()
    }
}

/**
 * Strictly isolated plugin settings store enforced by [PluginSettingKeySpace] and [CoreSettingValidator].
 *
 * Every read, write, default materialization, and snapshot export stays confined to
 * `"plg.<pluginId>.<localKey>"` and never accesses core preferences, backup catalogs, or runtime API keys.
 */
internal class PluginSettingsStore(
    private val backend: PluginPreferenceBackend = InMemoryPluginPreferenceBackend()
) {
    private val lock = Any()
    private val definitionsByPlugin = ConcurrentHashMap<String, Map<String, CoreSettingDefinition>>()
    private val schemasByPlugin = ConcurrentHashMap<String, PluginSettingSchema>()
    private val trackedTypesByPlugin = ConcurrentHashMap<String, ConcurrentHashMap<String, CoreSettingValueType>>()

    fun registerSchema(schema: PluginSettingSchema) {
        schema.requireValid()
        val definitions = LinkedHashMap<String, CoreSettingDefinition>(schema.fields.size)
        for (field in schema.fields) {
            val isolatedKey = PluginSettingKeySpace.requireIsolatedKey(schema.pluginId, field.key)
            val previous = definitions.put(isolatedKey, toCoreDefinition(schema.pluginId, field))
            require(previous == null) {
                "Duplicate isolated setting key '$isolatedKey' in schema for '${schema.pluginId}'"
            }
        }
        synchronized(lock) {
            schemasByPlugin[schema.pluginId] = schema
            definitionsByPlugin[schema.pluginId] = Collections.unmodifiableMap(definitions)
            val types = trackedTypesByPlugin.computeIfAbsent(schema.pluginId) { ConcurrentHashMap() }
            definitions.forEach { (key, def) -> types[key] = def.type }
        }
    }

    fun materializeDefaults(
        schema: PluginSettingSchema,
        overwriteExisting: Boolean = false
    ): Map<String, Any> {
        registerSchema(schema)
        val defs = definitionsByPlugin.getValue(schema.pluginId)
        for (field in schema.fields) {
            val isolatedKey = PluginSettingKeySpace.requireIsolatedKey(schema.pluginId, field.key)
            val def = defs.getValue(isolatedKey)
            when (field) {
                is PluginSettingField.BoolField -> {
                    val value = if (overwriteExisting) {
                        field.defaultValue
                    } else {
                        readExistingBoolean(isolatedKey) ?: field.defaultValue
                    }
                    if (overwriteExisting || readExistingBoolean(isolatedKey) != value) {
                        backend.putBoolean(isolatedKey, value)
                    }
                }
                is PluginSettingField.IntField -> {
                    val existing = if (overwriteExisting) null else readExistingInt(isolatedKey, field.defaultValue)
                    val normalized = if (existing == null) {
                        field.defaultValue
                    } else {
                        val candidate = CoreSettingValue.IntValue(existing)
                        val resolved = if (CoreSettingValidator.accepts(def, candidate)) {
                            candidate
                        } else {
                            CoreSettingValidator.normalizeForBackup(def, candidate) ?: def.defaultValue
                        }
                        (resolved as CoreSettingValue.IntValue).value
                    }
                    if (overwriteExisting || existing != normalized) {
                        backend.putInt(isolatedKey, normalized)
                    }
                }
                is PluginSettingField.TextField -> {
                    val existing = if (overwriteExisting) null else readExistingString(isolatedKey)
                    val normalized = if (existing == null) {
                        field.defaultValue
                    } else {
                        val candidate = CoreSettingValue.Text(existing)
                        val resolved = if (CoreSettingValidator.accepts(def, candidate)) {
                            candidate
                        } else {
                            CoreSettingValidator.normalizeForBackup(def, candidate) ?: def.defaultValue
                        }
                        (resolved as CoreSettingValue.Text).value
                    }
                    if (overwriteExisting || existing != normalized) {
                        backend.putString(isolatedKey, normalized)
                    }
                }
                is PluginSettingField.EnumField -> {
                    val existing = if (overwriteExisting) null else readExistingString(isolatedKey)
                    val normalized = if (existing == null) {
                        field.defaultValue
                    } else {
                        val candidate = CoreSettingValue.Text(existing)
                        val resolved = if (CoreSettingValidator.accepts(def, candidate)) {
                            candidate
                        } else {
                            CoreSettingValidator.normalizeForBackup(def, candidate) ?: def.defaultValue
                        }
                        (resolved as CoreSettingValue.Text).value
                    }
                    if (overwriteExisting || existing != normalized) {
                        backend.putString(isolatedKey, normalized)
                    }
                }
            }
        }
        return snapshot(schema.pluginId)
    }

    fun getBoolean(pluginId: String, key: String, defaultValue: Boolean = false): Boolean {
        val isolatedKey = PluginSettingKeySpace.requireIsolatedKey(pluginId, key)
        val def = definitionFor(pluginId, isolatedKey)
        if (def != null) {
            require(def.type == CoreSettingValueType.BOOLEAN) {
                "Setting '$isolatedKey' expects ${def.type.serializedName}, not boolean"
            }
        }
        return backend.getBoolean(isolatedKey, defaultValue)
    }

    fun getInt(pluginId: String, key: String, defaultValue: Int = 0): Int {
        val isolatedKey = PluginSettingKeySpace.requireIsolatedKey(pluginId, key)
        val def = definitionFor(pluginId, isolatedKey)
        if (def != null) {
            require(def.type == CoreSettingValueType.INTEGER) {
                "Setting '$isolatedKey' expects ${def.type.serializedName}, not integer"
            }
            val candidate = readExistingInt(isolatedKey, defaultValue) ?: defaultValue
            return if (CoreSettingValidator.accepts(def, CoreSettingValue.IntValue(candidate))) {
                candidate
            } else {
                (def.defaultValue as CoreSettingValue.IntValue).value
            }
        }
        return backend.getInt(isolatedKey, defaultValue)
    }

    fun getString(pluginId: String, key: String, defaultValue: String = ""): String {
        val isolatedKey = PluginSettingKeySpace.requireIsolatedKey(pluginId, key)
        val def = definitionFor(pluginId, isolatedKey)
        if (def != null) {
            require(def.type == CoreSettingValueType.STRING) {
                "Setting '$isolatedKey' expects ${def.type.serializedName}, not string"
            }
            val candidate = readExistingString(isolatedKey) ?: defaultValue
            return if (CoreSettingValidator.accepts(def, CoreSettingValue.Text(candidate))) {
                candidate
            } else {
                (def.defaultValue as CoreSettingValue.Text).value
            }
        }
        return backend.getString(isolatedKey, defaultValue)
    }

    fun putBoolean(pluginId: String, key: String, value: Boolean) {
        val isolatedKey = PluginSettingKeySpace.requireIsolatedKey(pluginId, key)
        val def = definitionFor(pluginId, isolatedKey)
        if (def != null) {
            require(CoreSettingValidator.accepts(def, CoreSettingValue.Bool(value))) {
                "Value '$value' violates schema constraints for '$isolatedKey'"
            }
        }
        backend.putBoolean(isolatedKey, value)
        trackKey(pluginId, isolatedKey, CoreSettingValueType.BOOLEAN)
    }

    fun putInt(pluginId: String, key: String, value: Int) {
        val isolatedKey = PluginSettingKeySpace.requireIsolatedKey(pluginId, key)
        val def = definitionFor(pluginId, isolatedKey)
        if (def != null) {
            require(CoreSettingValidator.accepts(def, CoreSettingValue.IntValue(value))) {
                "Value '$value' violates schema constraints for '$isolatedKey'"
            }
        }
        backend.putInt(isolatedKey, value)
        trackKey(pluginId, isolatedKey, CoreSettingValueType.INTEGER)
    }

    fun putString(pluginId: String, key: String, value: String) {
        val isolatedKey = PluginSettingKeySpace.requireIsolatedKey(pluginId, key)
        val def = definitionFor(pluginId, isolatedKey)
        if (def != null) {
            require(CoreSettingValidator.accepts(def, CoreSettingValue.Text(value))) {
                "Value for '$isolatedKey' violates schema constraints"
            }
        }
        backend.putString(isolatedKey, value)
        trackKey(pluginId, isolatedKey, CoreSettingValueType.STRING)
    }

    fun readFieldValue(pluginId: String, field: PluginSettingField): Any {
        val isolatedKey = PluginSettingKeySpace.requireIsolatedKey(pluginId, field.key)
        val def = toCoreDefinition(pluginId, field)
        return when (field) {
            is PluginSettingField.BoolField -> readExistingBoolean(isolatedKey) ?: field.defaultValue
            is PluginSettingField.IntField -> {
                val candidate = readExistingInt(isolatedKey, field.defaultValue) ?: field.defaultValue
                if (CoreSettingValidator.accepts(def, CoreSettingValue.IntValue(candidate))) {
                    candidate
                } else {
                    field.defaultValue
                }
            }
            is PluginSettingField.TextField -> {
                val candidate = readExistingString(isolatedKey) ?: field.defaultValue
                if (CoreSettingValidator.accepts(def, CoreSettingValue.Text(candidate))) {
                    candidate
                } else {
                    field.defaultValue
                }
            }
            is PluginSettingField.EnumField -> {
                val candidate = readExistingString(isolatedKey) ?: field.defaultValue
                if (CoreSettingValidator.accepts(def, CoreSettingValue.Text(candidate))) {
                    candidate
                } else {
                    field.defaultValue
                }
            }
        }
    }

    fun writeFieldValue(pluginId: String, field: PluginSettingField, value: Any) {
        val isolatedKey = PluginSettingKeySpace.requireIsolatedKey(pluginId, field.key)
        val def = toCoreDefinition(pluginId, field)
        when (field) {
            is PluginSettingField.BoolField -> {
                val boolVal = value as? Boolean
                    ?: throw IllegalArgumentException("Expected Boolean for '$isolatedKey'")
                require(CoreSettingValidator.accepts(def, CoreSettingValue.Bool(boolVal))) {
                    "Value '$boolVal' violates schema constraints for '$isolatedKey'"
                }
                backend.putBoolean(isolatedKey, boolVal)
                trackKey(pluginId, isolatedKey, CoreSettingValueType.BOOLEAN)
            }
            is PluginSettingField.IntField -> {
                val intVal = value as? Int
                    ?: throw IllegalArgumentException("Expected Int for '$isolatedKey'")
                require(CoreSettingValidator.accepts(def, CoreSettingValue.IntValue(intVal))) {
                    "Value '$intVal' outside ${field.min}..${field.max} for '$isolatedKey'"
                }
                backend.putInt(isolatedKey, intVal)
                trackKey(pluginId, isolatedKey, CoreSettingValueType.INTEGER)
            }
            is PluginSettingField.TextField -> {
                val textVal = value as? String
                    ?: throw IllegalArgumentException("Expected String for '$isolatedKey'")
                require(CoreSettingValidator.accepts(def, CoreSettingValue.Text(textVal))) {
                    "Text exceeds maxLength=${field.maxLength} for '$isolatedKey'"
                }
                backend.putString(isolatedKey, textVal)
                trackKey(pluginId, isolatedKey, CoreSettingValueType.STRING)
            }
            is PluginSettingField.EnumField -> {
                val enumVal = value as? String
                    ?: throw IllegalArgumentException("Expected String for '$isolatedKey'")
                require(CoreSettingValidator.accepts(def, CoreSettingValue.Text(enumVal))) {
                    "Option '$enumVal' not allowed for '$isolatedKey'"
                }
                backend.putString(isolatedKey, enumVal)
                trackKey(pluginId, isolatedKey, CoreSettingValueType.STRING)
            }
        }
    }

    /**
     * Exports a read-only snapshot strictly scoped to [pluginId]'s isolated namespace.
     */
    fun snapshot(pluginId: String): Map<String, Any> {
        require(PluginManifest.ID_REGEX.matches(pluginId) && !pluginId.contains("..")) {
            "Invalid pluginId '$pluginId'"
        }
        val result = LinkedHashMap<String, Any>()
        val schema = schemasByPlugin[pluginId]
        if (schema != null) {
            for (field in schema.fields) {
                val isolatedKey = PluginSettingKeySpace.requireIsolatedKey(pluginId, field.key)
                result[isolatedKey] = readFieldValue(pluginId, field)
            }
        }
        val tracked = trackedTypesByPlugin[pluginId]
        if (tracked != null) {
            for ((key, type) in tracked.entries.sortedBy { it.key }) {
                if (key in result) continue
                if (!PluginSettingKeySpace.belongsToPlugin(key, pluginId)) continue
                when (type) {
                    CoreSettingValueType.BOOLEAN -> readExistingBoolean(key)?.let { result[key] = it }
                    CoreSettingValueType.INTEGER -> readExistingInt(key, 0)?.let { result[key] = it }
                    CoreSettingValueType.STRING -> readExistingString(key)?.let { result[key] = it }
                }
            }
        }
        if (backend is InMemoryPluginPreferenceBackend) {
            for ((key, value) in backend.rawSnapshot().entries.sortedBy { it.key }) {
                if (key in result) continue
                if (!PluginSettingKeySpace.belongsToPlugin(key, pluginId)) continue
                result[key] = value
            }
        }
        return Collections.unmodifiableMap(result)
    }

    /**
     * Exports a backup-safe raw settings snapshot for [pluginId], including forward/unknown keys
     * under `"plg.<pluginId>."` while excluding any field marked [PluginSettingExportPolicy.EXPORT_NEVER].
     */
    fun exportRawSnapshot(
        pluginId: String,
        schema: PluginSettingSchema? = null
    ): PluginSettingsRawSnapshot {
        require(PluginManifest.ID_REGEX.matches(pluginId) && !pluginId.contains("..")) {
            "Invalid pluginId '$pluginId'"
        }
        val effectiveSchema = schema?.also {
            it.requireValid()
            require(it.pluginId == pluginId) { "Schema pluginId '${it.pluginId}' != '$pluginId'" }
        } ?: schemasByPlugin[pluginId]

        val exportNeverKeys = HashSet<String>()
        val result = LinkedHashMap<String, Any>()
        if (effectiveSchema != null) {
            for (field in effectiveSchema.fields) {
                if (field.exportPolicy == PluginSettingExportPolicy.EXPORT_NEVER) {
                    exportNeverKeys += PluginSettingKeySpace.requireIsolatedKey(pluginId, field.key)
                }
            }
            for (field in effectiveSchema.fields) {
                val isolatedKey = PluginSettingKeySpace.requireIsolatedKey(pluginId, field.key)
                if (isolatedKey in exportNeverKeys) continue
                result[isolatedKey] = readFieldValue(pluginId, field)
            }
        }
        val tracked = trackedTypesByPlugin[pluginId]
        if (tracked != null) {
            for ((key, type) in tracked.entries.sortedBy { it.key }) {
                if (key in result || key in exportNeverKeys) continue
                if (!PluginSettingKeySpace.belongsToPlugin(key, pluginId)) continue
                when (type) {
                    CoreSettingValueType.BOOLEAN -> readExistingBoolean(key)?.let { result[key] = it }
                    CoreSettingValueType.INTEGER -> readExistingInt(key, 0)?.let { result[key] = it }
                    CoreSettingValueType.STRING -> readExistingString(key)?.let { result[key] = it }
                }
            }
        }
        for ((key, value) in backend.rawAllEntries().entries.sortedBy { it.key }) {
            if (key in result || key in exportNeverKeys) continue
            if (!PluginSettingKeySpace.belongsToPlugin(key, pluginId)) continue
            if (value is Boolean || value is Int || value is String) {
                result[key] = value
            }
        }
        return PluginSettingsRawSnapshot(
            pluginId = pluginId,
            schemaVersion = effectiveSchema?.schemaVersion ?: 1,
            entries = Collections.unmodifiableMap(result)
        )
    }

    /**
     * Restores a plugin settings snapshot without clearing the underlying backend, isolating foreign
     * keys, honoring [PluginSettingExportPolicy.EXPORT_NEVER], validating known fields fail-closed,
     * and preserving unknown keys belonging to `"plg.<pluginId>."`.
     */
    fun restoreRawSnapshot(
        pluginId: String,
        snapshot: PluginSettingsRawSnapshot,
        schema: PluginSettingSchema? = null
    ): PluginSettingsRestoreReport {
        require(PluginManifest.ID_REGEX.matches(pluginId) && !pluginId.contains("..")) {
            "Invalid pluginId '$pluginId'"
        }
        require(snapshot.pluginId == pluginId) {
            "Snapshot pluginId '${snapshot.pluginId}' does not match '$pluginId'"
        }
        val effectiveSchema = schema?.also {
            it.requireValid()
            require(it.pluginId == pluginId) { "Schema pluginId '${it.pluginId}' != '$pluginId'" }
            registerSchema(it)
        } ?: schemasByPlugin[pluginId]

        val exportNeverKeys = HashSet<String>()
        val fieldByKey = LinkedHashMap<String, PluginSettingField>()
        if (effectiveSchema != null) {
            for (field in effectiveSchema.fields) {
                val isolatedKey = PluginSettingKeySpace.requireIsolatedKey(pluginId, field.key)
                if (field.exportPolicy == PluginSettingExportPolicy.EXPORT_NEVER) {
                    exportNeverKeys += isolatedKey
                }
                fieldByKey.putIfAbsent(isolatedKey, field)
            }
        }

        val restoredKeys = LinkedHashSet<String>()
        val unknownFromNewerKeys = LinkedHashSet<String>()
        val skippedExportNeverKeys = LinkedHashSet<String>()
        val rejectedForeignKeys = LinkedHashSet<String>()
        val rejectedInvalidKeys = LinkedHashSet<String>()

        for ((sourceKey, rawValue) in snapshot.entries) {
            val key = when {
                PluginSettingKeySpace.belongsToPlugin(sourceKey, pluginId) -> sourceKey
                else -> runCatching { PluginSettingKeySpace.requireIsolatedKey(pluginId, sourceKey) }
                    .getOrNull()
                    ?.takeIf { it in fieldByKey || it in exportNeverKeys }
            }
            if (key == null) {
                rejectedForeignKeys += sourceKey
                continue
            }
            if (key in exportNeverKeys) {
                skippedExportNeverKeys += key
                continue
            }
            val field = fieldByKey[key]
            if (field != null) {
                val def = definitionFor(pluginId, key) ?: toCoreDefinition(pluginId, field)
                when (field) {
                    is PluginSettingField.BoolField -> {
                        if (rawValue !is Boolean) {
                            rejectedInvalidKeys += key
                            continue
                        }
                        backend.putBoolean(key, rawValue)
                        trackKey(pluginId, key, CoreSettingValueType.BOOLEAN)
                        restoredKeys += key
                    }
                    is PluginSettingField.IntField -> {
                        if (rawValue !is Int || !CoreSettingValidator.accepts(def, CoreSettingValue.IntValue(rawValue))) {
                            rejectedInvalidKeys += key
                            continue
                        }
                        backend.putInt(key, rawValue)
                        trackKey(pluginId, key, CoreSettingValueType.INTEGER)
                        restoredKeys += key
                    }
                    is PluginSettingField.TextField, is PluginSettingField.EnumField -> {
                        if (rawValue !is String || !CoreSettingValidator.accepts(def, CoreSettingValue.Text(rawValue))) {
                            rejectedInvalidKeys += key
                            continue
                        }
                        backend.putString(key, rawValue)
                        trackKey(pluginId, key, CoreSettingValueType.STRING)
                        restoredKeys += key
                    }
                }
            } else {
                when (rawValue) {
                    is Boolean -> {
                        backend.putBoolean(key, rawValue)
                        trackKey(pluginId, key, CoreSettingValueType.BOOLEAN)
                        unknownFromNewerKeys += key
                    }
                    is Int -> {
                        backend.putInt(key, rawValue)
                        trackKey(pluginId, key, CoreSettingValueType.INTEGER)
                        unknownFromNewerKeys += key
                    }
                    is String -> {
                        backend.putString(key, rawValue)
                        trackKey(pluginId, key, CoreSettingValueType.STRING)
                        unknownFromNewerKeys += key
                    }
                    else -> rejectedInvalidKeys += key
                }
            }
        }

        return PluginSettingsRestoreReport(
            pluginId = pluginId,
            restoredKeys = Collections.unmodifiableSet(restoredKeys),
            unknownFromNewerKeys = Collections.unmodifiableSet(unknownFromNewerKeys),
            skippedExportNeverKeys = Collections.unmodifiableSet(skippedExportNeverKeys),
            rejectedForeignKeys = Collections.unmodifiableSet(rejectedForeignKeys),
            rejectedInvalidKeys = Collections.unmodifiableSet(rejectedInvalidKeys)
        )
    }

    private fun definitionFor(pluginId: String, isolatedKey: String): CoreSettingDefinition? =
        definitionsByPlugin[pluginId]?.get(isolatedKey)

    private fun trackKey(pluginId: String, isolatedKey: String, type: CoreSettingValueType) {
        trackedTypesByPlugin.computeIfAbsent(pluginId) { ConcurrentHashMap() }[isolatedKey] = type
    }

    private fun readExistingBoolean(key: String): Boolean? {
        val asTrue = backend.getBoolean(key, true)
        val asFalse = backend.getBoolean(key, false)
        return if (asTrue == asFalse) asTrue else null
    }

    private fun readExistingInt(key: String, hint: Int): Int? {
        val s1 = if (hint == Int.MIN_VALUE) Int.MIN_VALUE + 1 else Int.MIN_VALUE
        val s2 = if (hint == Int.MAX_VALUE) Int.MAX_VALUE - 1 else Int.MAX_VALUE
        val v1 = backend.getInt(key, s1)
        val v2 = backend.getInt(key, s2)
        return if (v1 == v2) v1 else null
    }

    private fun readExistingString(key: String): String? {
        val v1 = backend.getString(key, UNSET_SENTINEL_A)
        val v2 = backend.getString(key, UNSET_SENTINEL_B)
        return if (v1 == v2) v1 else null
    }

    companion object {
        private const val UNSET_SENTINEL_A = "\u0000__bilab_plugin_unset_a__"
        private const val UNSET_SENTINEL_B = "\u0000__bilab_plugin_unset_b__"

        internal fun toCoreDefinition(
            pluginId: String,
            field: PluginSettingField
        ): CoreSettingDefinition {
            val isolatedKey = PluginSettingKeySpace.requireIsolatedKey(pluginId, field.key)
            return when (field) {
                is PluginSettingField.BoolField -> CoreSettingDefinition(
                    id = isolatedKey,
                    storageKey = isolatedKey,
                    type = CoreSettingValueType.BOOLEAN,
                    defaultValue = CoreSettingValue.Bool(field.defaultValue)
                )
                is PluginSettingField.IntField -> CoreSettingDefinition(
                    id = isolatedKey,
                    storageKey = isolatedKey,
                    type = CoreSettingValueType.INTEGER,
                    defaultValue = CoreSettingValue.IntValue(field.defaultValue),
                    integerRange = field.min..field.max
                )
                is PluginSettingField.TextField -> CoreSettingDefinition(
                    id = isolatedKey,
                    storageKey = isolatedKey,
                    type = CoreSettingValueType.STRING,
                    defaultValue = CoreSettingValue.Text(field.defaultValue),
                    maxStringLength = field.maxLength
                )
                is PluginSettingField.EnumField -> CoreSettingDefinition(
                    id = isolatedKey,
                    storageKey = isolatedKey,
                    type = CoreSettingValueType.STRING,
                    defaultValue = CoreSettingValue.Text(field.defaultValue),
                    allowedStrings = field.options.toSet()
                )
            }
        }

        internal fun encodeRawSnapshotJson(snapshot: PluginSettingsRawSnapshot): String {
            require(PluginManifest.ID_REGEX.matches(snapshot.pluginId) && !snapshot.pluginId.contains("..")) {
                "Invalid pluginId '${snapshot.pluginId}'"
            }
            require(snapshot.schemaVersion >= 1) { "Invalid schemaVersion=${snapshot.schemaVersion}" }
            val entriesArr = JSONArray()
            for ((key, value) in snapshot.entries.entries.sortedBy { it.key }) {
                val (typeName, jsonValue) = when (value) {
                    is Boolean -> "bool" to value
                    is Int -> "int" to value
                    is String -> "string" to value
                    else -> error("Unsupported setting snapshot value type for '$key'")
                }
                entriesArr.put(
                    JSONObject()
                        .put("key", key)
                        .put("type", typeName)
                        .put("value", jsonValue)
                )
            }
            return JSONObject()
                .put("pluginId", snapshot.pluginId)
                .put("schemaVersion", snapshot.schemaVersion)
                .put("entries", entriesArr)
                .toString()
        }

        internal fun decodeRawSnapshotJson(rawJson: String): PluginSettingsRawSnapshot {
            val root = JSONObject(rawJson)
            val pluginId = (root.opt("pluginId") as? String)?.trim().orEmpty()
            require(PluginManifest.ID_REGEX.matches(pluginId) && !pluginId.contains("..")) {
                "Invalid settings snapshot pluginId '$pluginId'"
            }
            val schemaVersion = root.optInt("schemaVersion", -1)
            require(schemaVersion >= 1) { "Invalid settings snapshot schemaVersion=$schemaVersion" }
            val arr = root.get("entries") as? JSONArray ?: error("entries must be array")
            val map = LinkedHashMap<String, Any>(arr.length())
            for (i in 0 until arr.length()) {
                val obj = arr.opt(i) as? JSONObject ?: error("snapshot entry must be object")
                val key = (obj.opt("key") as? String)?.takeIf { it.isNotEmpty() } ?: error("missing entry key")
                val type = (obj.opt("type") as? String)?.trim().orEmpty()
                val raw = obj.opt("value") ?: error("missing entry value for '$key'")
                val typedValue: Any = when (type) {
                    "bool" -> raw as? Boolean ?: error("expected bool for '$key'")
                    "int" -> when (raw) {
                        is Int -> raw
                        is Long -> {
                            require(raw in Int.MIN_VALUE..Int.MAX_VALUE) { "int overflow for '$key'" }
                            raw.toInt()
                        }
                        else -> error("expected int for '$key'")
                    }
                    "string" -> raw as? String ?: error("expected string for '$key'")
                    else -> error("unsupported type '$type'")
                }
                map[key] = typedValue
            }
            return PluginSettingsRawSnapshot(
                pluginId = pluginId,
                schemaVersion = schemaVersion,
                entries = Collections.unmodifiableMap(map)
            )
        }
    }
}

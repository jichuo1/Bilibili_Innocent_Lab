// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.plugin.group

import android.content.Context
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.container.PluginIndexCodec
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.state.PluginStoreCorruptException
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.state.PluginStoreSupport
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.payload.SecurePayloadStore
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import java.io.File
import java.nio.channels.FileChannel
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.StandardOpenOption.CREATE
import java.nio.file.StandardOpenOption.WRITE
import java.util.Collections
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

internal data class PluginGroup(val id: String, val name: String, val pluginIds: List<String>)

/** 模块私有排序及归属，独立于插件加载索引、权限和设置。 */
internal class PluginGroupStore(
    private val rootDir: File,
    private val enforcePosixPermissions: Boolean = true
) {
    private val lock = locks.computeIfAbsent(rootDir.canonicalPath) { ReentrantLock() }

    fun readGroups(): List<PluginGroup> = lock.withLock { readLocked() }

    fun create(name: String): PluginGroup = importGroup(name, emptyList())

    fun rename(groupId: String, name: String): PluginGroup {
        val normalized = normalizedName(name)
        return mutate { groups ->
            val index = groups.indexOfFirst { it.id == groupId }
            require(index >= 0) { "Plugin group no longer exists" }
            groups[index].copy(name = normalized).also { groups[index] = it }
        }
    }

    fun remove(groupId: String): Boolean = mutate { groups -> groups.removeAll { it.id == groupId } }

    fun moveGroup(groupId: String, delta: Int): Boolean = mutate { groups ->
        groups.moveAtOffset(groups.indexOfFirst { it.id == groupId }, delta)
    }

    fun moveMember(groupId: String, pluginId: String, delta: Int): Boolean = mutate { groups ->
        val index = groups.indexOfFirst { it.id == groupId }
        if (index < 0) return@mutate false
        val group = groups[index]
        val members = group.pluginIds.toMutableList()
        if (!members.moveAtOffset(members.indexOf(pluginId), delta)) return@mutate false
        groups[index] = group.copy(pluginIds = immutableMembers(members))
        true
    }

    fun movePlugin(
        pluginId: String,
        destinationGroupId: String?,
        anchorPluginId: String? = null,
        placeAfterAnchor: Boolean = false
    ): Boolean {
        require(PluginStoreSupport.isValidPluginId(pluginId)) { "Invalid plugin ID" }
        return mutate { groups ->
            val destination = groups.indexOfFirst { it.id == destinationGroupId }
            require(destinationGroupId == null || destination >= 0) { "Plugin group no longer exists" }
            val origin = groups.indexOfFirst { pluginId in it.pluginIds }
            if (origin == destination) return@mutate false
            val destinationMembers = groups.getOrNull(destination)?.pluginIds.orEmpty().toMutableList()
            if (anchorPluginId != null) {
                val anchorPosition = destinationMembers.indexOf(anchorPluginId)
                if (anchorPosition < 0) return@mutate false
                destinationMembers.add(anchorPosition + if (placeAfterAnchor) 1 else 0, pluginId)
            } else if (destination >= 0) {
                destinationMembers.add(pluginId)
            }
            if (origin >= 0) {
                val group = groups[origin]
                groups[origin] = group.copy(pluginIds = immutableMembers(group.pluginIds - pluginId))
            }
            if (destination >= 0) {
                val group = groups[destination]
                groups[destination] = group.copy(pluginIds = immutableMembers(destinationMembers))
            }
            true
        }
    }

    fun importGroup(name: String, pluginIds: List<String>): PluginGroup {
        val group = PluginGroup(UUID.randomUUID().toString(), normalizedName(name), immutableMembers(pluginIds))
        validateMembers(group.pluginIds)
        val moved = group.pluginIds.toHashSet()
        return mutate { groups ->
            require(groups.size < MAX_GROUPS) { "Too many plugin groups" }
            groups.removeMemberships(moved)
            groups.add(group)
            group
        }
    }

    fun removeMembers(pluginIds: Set<String>): Int {
        val removed = pluginIds.toSet()
        if (removed.isEmpty()) return 0
        require(removed.all(PluginStoreSupport::isValidPluginId)) { "Invalid plugin ID" }
        return mutate { groups -> groups.removeMemberships(removed) }
    }

    private fun MutableList<PluginGroup>.removeMemberships(pluginIds: Set<String>): Int {
        var count = 0
        if (pluginIds.isEmpty()) return count
        for (index in indices) {
            val group = this[index]
            val retained = group.pluginIds.filterNot { it in pluginIds }
            if (retained.size != group.pluginIds.size) {
                this[index] = group.copy(pluginIds = immutableMembers(retained))
                count += group.pluginIds.size - retained.size
            }
        }
        return count
    }

    private fun <T> mutate(action: (MutableList<PluginGroup>) -> T): T = lock.withLock {
        require(!java.nio.file.Files.isSymbolicLink(rootDir.toPath())) { "Unsafe plugin group store" }
        val directory = SecurePayloadStore.prepareDirectory(rootDir, DIRECTORY, enforcePermissions = enforcePosixPermissions)
            .getOrThrow()
        FileChannel.open(File(directory, LOCK_FILE).toPath(), CREATE, WRITE, NOFOLLOW_LINKS).use { channel ->
            channel.lock().use {
                val before = readLocked()
                val groups = before.toMutableList()
                val result = action(groups)
                if (groups != before) {
                    validate(groups)
                    PluginStoreSupport.writeUtf8Atomically(
                        STORE, rootDir, DIRECTORY, DATA_FILE, encode(groups), enforcePosixPermissions, lock
                    )
                }
                result
            }
        }
    }

    private fun readLocked(): List<PluginGroup> {
        val raw = PluginStoreSupport.readUtf8Strict(STORE, rootDir, DIRECTORY, DATA_FILE) ?: return emptyList()
        return try {
            val document = strictGroupJson(raw)
            require(document.keys().asSequence().toSet() == setOf("schemaVersion", "groups"))
            require(PluginStoreSupport.reqInt(document, "schemaVersion") == SCHEMA_VERSION)
            val array = document.getJSONArray("groups")
            require(array.length() <= MAX_GROUPS)
            val groups = List(array.length()) { index ->
                val obj = array.getJSONObject(index)
                require(obj.keys().asSequence().toSet() == setOf("id", "name", "pluginIds"))
                val members = obj.getJSONArray("pluginIds")
                require(members.length() <= MAX_MEMBERS)
                PluginGroup(
                    id = PluginStoreSupport.reqString(obj, "id"),
                    name = PluginStoreSupport.reqString(obj, "name"),
                    pluginIds = immutableMembers(List(members.length()) { members.get(it) as String })
                )
            }
            validate(groups)
            Collections.unmodifiableList(groups)
        } catch (err: Exception) {
            throw PluginStoreCorruptException(STORE, "Invalid plugin group document", err)
        }
    }

    private fun encode(groups: List<PluginGroup>): String = JSONObject()
        .put("schemaVersion", SCHEMA_VERSION)
        .put("groups", JSONArray(groups.map { group ->
            JSONObject().put("id", group.id).put("name", group.name).put("pluginIds", JSONArray(group.pluginIds))
        })).toString()

    private fun validate(groups: List<PluginGroup>) {
        require(groups.size <= MAX_GROUPS) { "Too many plugin groups" }
        val groupIds = HashSet<String>()
        val pluginIds = HashSet<String>()
        for (group in groups) {
            require(UUID.fromString(group.id).toString() == group.id && groupIds.add(group.id))
            require(normalizedName(group.name) == group.name)
            validateMembers(group.pluginIds)
            require(group.pluginIds.all(pluginIds::add)) { "One plugin cannot belong to multiple groups" }
        }
    }

    private fun <T> MutableList<T>.moveAtOffset(index: Int, delta: Int): Boolean {
        if (index !in indices) return false
        val target = (index.toLong() + delta).coerceIn(0L, lastIndex.toLong()).toInt()
        if (target == index) return false
        add(target, removeAt(index))
        return true
    }

    companion object {
        const val MAX_NAME_LENGTH = 80
        const val MAX_GROUPS = 128
        const val MAX_MEMBERS = PluginIndexCodec.MAX_ENTRIES
        private const val SCHEMA_VERSION = 1
        private const val STORE = "plugin_groups"
        private const val DIRECTORY = "groups"
        private const val DATA_FILE = "plugin_groups.json"
        private const val LOCK_FILE = ".groups.lock"
        private val locks = ConcurrentHashMap<String, ReentrantLock>()

        fun fromContext(context: Context): PluginGroupStore = PluginGroupStore(
            File(context.noBackupFilesDir ?: context.filesDir, "bilab_plugins")
        )

        internal fun normalizedName(name: String): String = name.trim().also { normalized ->
            require(normalized.length in 1..MAX_NAME_LENGTH && normalized.none(Char::isISOControl)) {
                "Invalid plugin group name"
            }
        }

        internal fun validateMembers(pluginIds: List<String>) {
            require(pluginIds.size <= MAX_MEMBERS && pluginIds.all(PluginStoreSupport::isValidPluginId) &&
                pluginIds.toSet().size == pluginIds.size) { "Invalid or duplicate plugin group members" }
        }

        private fun immutableMembers(values: List<String>): List<String> =
            Collections.unmodifiableList(values.toList())
    }
}

internal fun strictGroupJson(raw: String): JSONObject {
    val tokenizer = JSONTokener(raw)
    val result = tokenizer.nextValue() as? JSONObject ?: error("Plugin group JSON object required")
    require(tokenizer.nextClean() == '\u0000') { "Trailing plugin group JSON data" }
    return result
}

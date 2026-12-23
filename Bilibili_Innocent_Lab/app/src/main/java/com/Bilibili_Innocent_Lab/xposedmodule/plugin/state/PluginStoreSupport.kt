// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.plugin.state

import com.Bilibili_Innocent_Lab.xposedmodule.runtime.payload.SecurePayloadStore
import com.bilab.plugin.api.model.PluginManifest
import org.json.JSONObject
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.util.Locale

/**
 * Wave 1 安全持久化公共辅助：统一实施 `NOFOLLOW_LINKS`、大小上限、规范父目录校验与原子写，
 * 并在发现损坏/截断/符号链接时 fail-closed 抛出 [PluginStoreCorruptException]。
 */
internal object PluginStoreSupport {
    const val MAX_STORE_JSON_BYTES = 1024 * 1024
    val LOWER_SHA256_REGEX = Regex("[0-9a-f]{64}")

    fun isValidPluginId(pluginId: String): Boolean =
        PluginManifest.ID_REGEX.matches(pluginId) && !pluginId.contains("..")

    fun normalizeSha256Strict(raw: String?, label: String): String {
        val value = raw?.trim()?.lowercase(Locale.ROOT).orEmpty()
        require(LOWER_SHA256_REGEX.matches(value)) { "$label must be 64-char hex" }
        return value
    }

    fun normalizeNullableSha256Strict(raw: String?, label: String): String? =
        raw?.let { normalizeSha256Strict(it, label) }

    fun readUtf8Strict(
        storeName: String,
        rootDir: File,
        relativeDir: String,
        fileName: String,
        maxBytes: Int = MAX_STORE_JSON_BYTES
    ): String? {
        if (Files.isSymbolicLink(rootDir.toPath())) {
            throw PluginStoreCorruptException(storeName, "Store root directory is a symbolic link")
        }
        val dir = File(rootDir, relativeDir)
        val dirPath = dir.toPath()
        if (Files.isSymbolicLink(dirPath)) {
            throw PluginStoreCorruptException(storeName, "Store directory '$relativeDir' is a symbolic link")
        }
        if (!Files.exists(dirPath, NOFOLLOW_LINKS)) {
            return null
        }
        if (!SecurePayloadStore.isSafeDirectory(dir, expectedParent = rootDir)) {
            throw PluginStoreCorruptException(storeName, "Unsafe store directory '$relativeDir'")
        }
        val canonicalDir = runCatching { dir.canonicalFile.toPath() }.getOrElse { err ->
            throw PluginStoreCorruptException(storeName, "Cannot canonicalize '$relativeDir'", err)
        }
        val target = File(dir, fileName)
        val targetPath = target.toPath()
        if (Files.isSymbolicLink(targetPath)) {
            throw PluginStoreCorruptException(storeName, "Store file '$fileName' is a symbolic link")
        }
        if (!Files.exists(targetPath, NOFOLLOW_LINKS)) {
            return null
        }
        val canonicalParent = runCatching { target.canonicalFile.toPath().parent }.getOrNull()
        if (canonicalParent != canonicalDir || !SecurePayloadStore.isSafeRegularFile(target)) {
            throw PluginStoreCorruptException(storeName, "Unsafe store file path '$fileName'")
        }
        val length = target.length()
        if (length <= 0L || length > maxBytes.toLong()) {
            throw PluginStoreCorruptException(storeName, "Store file '$fileName' size out of bounds: $length")
        }
        return try {
            Files.newInputStream(targetPath, NOFOLLOW_LINKS).use { input ->
                val bytes = input.readBytes()
                if (bytes.isEmpty() || bytes.size > maxBytes) {
                    throw PluginStoreCorruptException(storeName, "Store file '$fileName' byte length out of bounds")
                }
                String(bytes, Charsets.UTF_8)
            }
        } catch (ex: PluginStoreCorruptException) {
            throw ex
        } catch (err: Throwable) {
            throw PluginStoreCorruptException(storeName, "Failed to read '$fileName': ${err.message}", err)
        }
    }

    fun writeUtf8Atomically(
        storeName: String,
        rootDir: File,
        relativeDir: String,
        fileName: String,
        json: String,
        enforcePermissions: Boolean,
        publicationLock: Any
    ) {
        val dir = SecurePayloadStore.prepareDirectory(
            root = rootDir,
            relativePath = relativeDir,
            enforcePermissions = enforcePermissions
        ).getOrElse { err ->
            throw PluginStoreCorruptException(storeName, "Failed to prepare directory '$relativeDir'", err)
        }
        val target = File(dir, fileName)
        if (Files.isSymbolicLink(target.toPath())) {
            throw PluginStoreCorruptException(storeName, "Target store file '$fileName' is a symbolic link")
        }
        val bytes = json.toByteArray(Charsets.UTF_8)
        if (bytes.size > MAX_STORE_JSON_BYTES) {
            throw PluginStoreCorruptException(storeName, "Serialized payload exceeds limit: ${bytes.size}")
        }
        SecurePayloadStore.writeAtomically(
            target = target,
            bytes = bytes,
            enforcePermissions = enforcePermissions,
            fileMode = SecurePayloadStore.MODE_FILE_READONLY,
            publicationLock = publicationLock
        ).getOrElse { err ->
            throw PluginStoreCorruptException(storeName, "Atomic write failed for '$fileName'", err)
        }
    }

    fun deleteIfExistsStrict(
        storeName: String,
        rootDir: File,
        relativeDir: String,
        fileName: String
    ) {
        val dir = File(rootDir, relativeDir)
        if (!Files.exists(dir.toPath(), NOFOLLOW_LINKS)) return
        if (!SecurePayloadStore.isSafeDirectory(dir, expectedParent = rootDir)) {
            throw PluginStoreCorruptException(storeName, "Unsafe store directory '$relativeDir'")
        }
        val target = File(dir, fileName)
        val path = target.toPath()
        if (Files.isSymbolicLink(path)) {
            throw PluginStoreCorruptException(storeName, "Target store file '$fileName' is a symbolic link")
        }
        if (Files.exists(path, NOFOLLOW_LINKS)) {
            if (!SecurePayloadStore.isSafeRegularFile(target)) {
                throw PluginStoreCorruptException(storeName, "Unsafe store file '$fileName'")
            }
            Files.deleteIfExists(path)
        }
    }

    fun reqString(obj: JSONObject, key: String): String {
        require(obj.has(key) && !obj.isNull(key)) { "Missing required string '$key'" }
        return (obj.get(key) as? String)?.takeIf { it.isNotEmpty() }
            ?: error("Field '$key' must be non-empty string")
    }

    fun optNullableString(obj: JSONObject, key: String): String? {
        if (!obj.has(key) || obj.isNull(key)) return null
        return obj.get(key) as? String ?: error("Field '$key' must be string")
    }

    fun reqInt(obj: JSONObject, key: String): Int {
        require(obj.has(key) && !obj.isNull(key)) { "Missing required int '$key'" }
        return exactInt(obj.get(key), key)
    }

    fun reqLong(obj: JSONObject, key: String): Long {
        require(obj.has(key) && !obj.isNull(key)) { "Missing required long '$key'" }
        return exactLong(obj.get(key), key)
    }

    fun optLong(obj: JSONObject, key: String, defaultValue: Long): Long {
        if (!obj.has(key) || obj.isNull(key)) return defaultValue
        return exactLong(obj.get(key), key)
    }

    fun reqBoolean(obj: JSONObject, key: String): Boolean {
        require(obj.has(key) && !obj.isNull(key)) { "Missing required boolean '$key'" }
        return obj.get(key) as? Boolean ?: error("Field '$key' must be boolean")
    }

    fun optBoolean(obj: JSONObject, key: String, defaultValue: Boolean): Boolean {
        if (!obj.has(key) || obj.isNull(key)) return defaultValue
        return obj.get(key) as? Boolean ?: error("Field '$key' must be boolean")
    }

    private fun exactInt(value: Any?, key: String): Int = when (value) {
        is Int -> value
        is Long -> {
            require(value in Int.MIN_VALUE.toLong()..Int.MAX_VALUE.toLong()) { "Field '$key' out of Int range" }
            value.toInt()
        }
        else -> error("Field '$key' must be int")
    }

    private fun exactLong(value: Any?, key: String): Long = when (value) {
        is Int -> value.toLong()
        is Long -> value
        else -> error("Field '$key' must be long")
    }
}

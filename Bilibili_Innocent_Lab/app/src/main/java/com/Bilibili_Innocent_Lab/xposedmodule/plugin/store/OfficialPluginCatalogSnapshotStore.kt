// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.plugin.store

import org.json.JSONObject
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption

internal data class CachedOfficialCatalogSnapshot(
    val result: CatalogFetchResult,
    val fetchedAtElapsedMs: Long,
    val savedAtEpochMs: Long,
    val fromDiskSnapshot: Boolean
)

/**
 * 模块进程侧官方插件目录双层快照缓存（L1 内存 + L2 私有缓存盘）：
 * - L1 内存缓存按 TTL 直接命中，短时间内重复进入插件管理页零网络等待、零转圈；
 * - L2 盘快照在冷启动时提供即时首屏渲染（stale-while-revalidate），读取必经
 *   [OfficialPluginCatalogCodec.decodeJson] 完整 schema / 仓库 / HTTPS URL / SHA-256 校验，
 *   损坏或越界文件 fail-closed 丢弃；
 * - 仅限模块进程 UI/store 使用，不进入宿主 Hook 进程。
 */
internal object OfficialPluginCatalogSnapshotStore {
    const val MEMORY_FRESH_TTL_MS = 5L * 60L * 1000L
    const val DISK_SNAPSHOT_MAX_AGE_MS = 7L * 24L * 60L * 60L * 1000L
    private const val SNAPSHOT_SCHEMA_VERSION = 1
    private const val MAX_ENVELOPE_BYTES = OfficialPluginCatalogConfig.MAX_CATALOG_BYTES + 16 * 1024
    private const val SNAPSHOT_DIR_NAME = "bilab_plugin_catalog"
    private const val SNAPSHOT_FILE_NAME = "catalog_snapshot.json"

    @Volatile
    private var memorySnapshot: CachedOfficialCatalogSnapshot? = null

    private val diskLock = Any()

    fun snapshotFile(cacheDir: File): File =
        File(File(cacheDir, SNAPSHOT_DIR_NAME), SNAPSHOT_FILE_NAME)

    fun peekMemory(): CachedOfficialCatalogSnapshot? = memorySnapshot

    fun isMemoryFresh(
        snapshot: CachedOfficialCatalogSnapshot?,
        nowElapsedMs: Long
    ): Boolean {
        if (snapshot == null || snapshot.fromDiskSnapshot) return false
        val age = nowElapsedMs - snapshot.fetchedAtElapsedMs
        return age in 0L until MEMORY_FRESH_TTL_MS
    }

    /** 标记内存快照需要重新联网校验，但保留现有条目用于无闪烁展示。 */
    fun markMemoryStale() {
        val current = memorySnapshot ?: return
        memorySnapshot = current.copy(fromDiskSnapshot = true)
    }

    fun recordNetworkResult(
        cacheFile: File?,
        result: CatalogFetchResult,
        nowElapsedMs: Long,
        nowEpochMs: Long
    ): CachedOfficialCatalogSnapshot {
        val snapshot = CachedOfficialCatalogSnapshot(
            result = result,
            fetchedAtElapsedMs = nowElapsedMs,
            savedAtEpochMs = nowEpochMs,
            fromDiskSnapshot = false
        )
        memorySnapshot = snapshot
        if (cacheFile != null) {
            runCatching { writeDiskSnapshot(cacheFile, snapshot) }
        }
        return snapshot
    }

    fun readDiskSnapshot(
        cacheFile: File,
        expectedRepository: String = OfficialPluginCatalogConfig.DEFAULT_REPOSITORY,
        nowElapsedMs: Long,
        nowEpochMs: Long
    ): CachedOfficialCatalogSnapshot? = synchronized(diskLock) {
        val snapshot = runCatching {
            val parent = cacheFile.parentFile
            if (parent != null && Files.isSymbolicLink(parent.toPath())) return@runCatching null
            if (!cacheFile.exists() || !cacheFile.isFile || Files.isSymbolicLink(cacheFile.toPath())) {
                return@runCatching null
            }
            val length = cacheFile.length()
            if (length <= 0L || length > MAX_ENVELOPE_BYTES) {
                deleteQuietly(cacheFile)
                return@runCatching null
            }
            val raw = cacheFile.readText(Charsets.UTF_8)
            val envelope = JSONObject(raw)
            if (envelope.optInt("schemaVersion", -1) != SNAPSHOT_SCHEMA_VERSION) {
                deleteQuietly(cacheFile)
                return@runCatching null
            }
            val savedAtEpochMs = envelope.optLong("savedAtEpochMs", -1L)
            if (savedAtEpochMs <= 0L) {
                deleteQuietly(cacheFile)
                return@runCatching null
            }
            val age = nowEpochMs - savedAtEpochMs
            if (age < 0L || age > DISK_SNAPSHOT_MAX_AGE_MS) {
                deleteQuietly(cacheFile)
                return@runCatching null
            }
            val catalogJson = envelope.optString("catalogJson", "")
            val catalog = OfficialPluginCatalogCodec.decodeJson(catalogJson, expectedRepository)
            val endpointName = envelope.optString("endpointName", "disk-snapshot")
                .trim()
                .ifEmpty { "disk-snapshot" }
            val usedMirror = envelope.optBoolean("usedMirror", false)
            CachedOfficialCatalogSnapshot(
                result = CatalogFetchResult(
                    catalog = catalog,
                    endpointName = endpointName,
                    usedMirror = usedMirror
                ),
                fetchedAtElapsedMs = nowElapsedMs,
                savedAtEpochMs = savedAtEpochMs,
                fromDiskSnapshot = true
            )
        }.getOrElse {
            deleteQuietly(cacheFile)
            null
        }
        if (snapshot != null && memorySnapshot == null) {
            memorySnapshot = snapshot
        }
        snapshot
    }

    private fun writeDiskSnapshot(cacheFile: File, snapshot: CachedOfficialCatalogSnapshot) {
        synchronized(diskLock) {
            val dir = cacheFile.parentFile ?: return
            if (Files.isSymbolicLink(dir.toPath())) return
            if (!dir.exists() && !dir.mkdirs()) return
            if (Files.isSymbolicLink(cacheFile.toPath())) return
            val catalogJson = OfficialPluginCatalogCodec.encodeJson(snapshot.result.catalog)
            val payload = JSONObject()
                .put("schemaVersion", SNAPSHOT_SCHEMA_VERSION)
                .put("savedAtEpochMs", snapshot.savedAtEpochMs)
                .put("endpointName", snapshot.result.endpointName)
                .put("usedMirror", snapshot.result.usedMirror)
                .put("catalogJson", catalogJson)
                .toString()
            val bytes = payload.toByteArray(Charsets.UTF_8)
            if (bytes.size > MAX_ENVELOPE_BYTES) return
            val tmp = File(dir, "$SNAPSHOT_FILE_NAME.tmp.${System.nanoTime()}")
            try {
                tmp.writeBytes(bytes)
                runCatching {
                    Files.move(
                        tmp.toPath(),
                        cacheFile.toPath(),
                        StandardCopyOption.REPLACE_EXISTING,
                        StandardCopyOption.ATOMIC_MOVE
                    )
                }.getOrElse {
                    Files.move(
                        tmp.toPath(),
                        cacheFile.toPath(),
                        StandardCopyOption.REPLACE_EXISTING
                    )
                }
            } catch (_: Throwable) {
                deleteQuietly(tmp)
            }
        }
    }

    private fun deleteQuietly(file: File) {
        runCatching { Files.deleteIfExists(file.toPath()) }
    }

    internal fun clearMemoryForTest() {
        memorySnapshot = null
    }
}

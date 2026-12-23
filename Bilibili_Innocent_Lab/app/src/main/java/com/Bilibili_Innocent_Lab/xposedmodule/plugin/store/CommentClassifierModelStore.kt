// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.plugin.store

import android.content.Context
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.comment.CommentClassifierModelCatalog
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.comment.InstalledCommentModelRecord
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.comment.OfficialCommentModelSpec
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.openSafeRedirectedConnection
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URL
import java.nio.channels.Channels
import java.nio.channels.FileChannel
import java.nio.charset.StandardCharsets
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.nio.file.StandardOpenOption.CREATE
import java.nio.file.StandardOpenOption.WRITE
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import java.util.zip.ZipFile

internal data class CommentModelDeviceBenchmark(
    val modelId: String,
    val sha256: String,
    val throughputPerSec: Double,
    val avgLatencyMs: Double,
    val pageLatencyMs: Double,
    val sampleCount: Int
) {
    fun toJson(): JSONObject = JSONObject()
        .put("sha256", sha256)
        .put("throughputPerSec", throughputPerSec)
        .put("avgLatencyMs", avgLatencyMs)
        .put("pageLatencyMs", pageLatencyMs)
        .put("sampleCount", sampleCount)

    companion object {
        fun fromJson(modelId: String, obj: JSONObject): CommentModelDeviceBenchmark? {
            val sha = obj.optString("sha256", "").trim().lowercase(Locale.ROOT)
            val tps = obj.optDouble("throughputPerSec", Double.NaN)
            val avg = obj.optDouble("avgLatencyMs", Double.NaN)
            val page = obj.optDouble("pageLatencyMs", Double.NaN)
            val count = obj.optInt("sampleCount", 0)
            if (sha.isEmpty() || !tps.isFinite() || tps <= 0.0 ||
                !avg.isFinite() || avg <= 0.0 || !page.isFinite() || page <= 0.0 || count <= 0
            ) {
                return null
            }
            return CommentModelDeviceBenchmark(modelId, sha, tps, avg, page, count)
        }
    }
}

internal class CommentModelDownloadControl {
    private val cancelled = AtomicBoolean(false)
    @Volatile
    private var connection: HttpURLConnection? = null

    fun cancel() {
        cancelled.set(true)
        connection?.disconnect()
    }

    fun isCancelled(): Boolean = cancelled.get()

    fun check() {
        if (cancelled.get() || Thread.currentThread().isInterrupted) {
            throw CommentModelDownloadFailure("cancelled")
        }
    }

    fun connect(conn: HttpURLConnection) {
        connection = conn
        if (cancelled.get()) {
            conn.disconnect()
            check()
        }
    }

    fun disconnect() {
        connection?.disconnect()
        connection = null
    }
}

internal class CommentModelDownloadFailure(
    val code: String,
    val detail: String = "",
    cause: Throwable? = null
) : IOException(if (detail.isEmpty()) code else "$code:$detail", cause)

/**
 * 模块侧评论 AI 模型仓库与按需下载/本地导入管理器（仅模块进程运行）：
 * - 所有官方模型与本地导入模型均以 `.zip` 形式存于模块私有 `noBackupFilesDir/bil_comment_models`；
 * - 下载复用 [openSafeRedirectedConnection]（HTTPS 主机白名单 + `Range` 断点续传 + SHA-256 强校验）；
 * - 本地导入严格校验 Zip-Slip / 解压体积上限与 ONNX / 词表结构完整性；
 * - 宿主进程仅通过 `PluginPayloadProvider` 只读通道拉取已落盘模型，全程不触网。
 */
internal class CommentClassifierModelStore(
    val modelsDir: File,
    private val officialModels: List<OfficialCommentModelSpec> = CommentClassifierModelCatalog.OFFICIAL_MODELS,
    private val openConnection: (URL) -> HttpURLConnection = { it.openConnection() as HttpURLConnection },
    private val clock: () -> Long = System::nanoTime
) {

    fun installedModelFile(modelId: String): File? {
        if (!CommentClassifierModelCatalog.isValidModelId(modelId)) return null
        val target = File(modelsDir, "$modelId.zip")
        if (!isSafeRegularFile(target)) return null
        return target
    }

    fun installedOfficialIds(): Set<String> = buildSet {
        for (rec in listInstalledRecords()) {
            if (rec.id != CommentClassifierModelCatalog.CUSTOM_LOCAL_MODEL_ID) {
                add(rec.id)
            }
        }
    }

    fun installedAllModelIds(): Set<String> = buildSet {
        for (rec in listInstalledRecords()) {
            add(rec.id)
        }
    }

    fun customModelRecord(): InstalledCommentModelRecord? =
        readMetaRecord(CommentClassifierModelCatalog.CUSTOM_LOCAL_MODEL_ID, "自定义模型")

    private fun readMetaRecord(modelId: String, defaultName: String): InstalledCommentModelRecord? {
        val zipFile = File(modelsDir, "$modelId.zip")
        val metaFile = File(modelsDir, "$modelId.meta.json")
        if (!isSafeRegularFile(zipFile) || !isSafeRegularFile(metaFile)) return null
        return runCatching {
            val obj = JSONObject(metaFile.readText(StandardCharsets.UTF_8))
            val sha = obj.optString("sha256", "").trim().lowercase(Locale.ROOT)
            val size = obj.optLong("sizeBytes", -1L)
            if (!CommentClassifierModelCatalog.isValidSha256(sha) || size <= 0L || zipFile.length() != size) {
                return@runCatching null
            }
            InstalledCommentModelRecord(
                id = modelId,
                sizeBytes = size,
                sha256 = sha,
                displayName = obj.optString("displayName", defaultName).ifBlank { defaultName },
                formatHint = obj.optString("formatHint", "onnx"),
                repoId = obj.optString("repoId", ""),
                versionTag = obj.optString("versionTag", ""),
                roleHint = obj.optString("roleHint", ""),
                installedAtMs = obj.optLong("installedAtMs", 0L)
            )
        }.getOrNull()
    }

    fun listInstalledRecords(): List<InstalledCommentModelRecord> {
        if (!modelsDir.isDirectory || Files.isSymbolicLink(modelsDir.toPath())) return emptyList()
        val files = modelsDir.listFiles() ?: return emptyList()
        val found = LinkedHashMap<String, InstalledCommentModelRecord>(files.size)
        for (file in files) {
            if (!file.name.endsWith(".zip") || !isSafeRegularFile(file)) continue
            val id = file.name.removeSuffix(".zip")
            if (!CommentClassifierModelCatalog.isValidModelId(id)) continue
            if (id == CommentClassifierModelCatalog.CUSTOM_LOCAL_MODEL_ID) {
                readMetaRecord(id, "自定义模型")?.let { found[id] = it }
                continue
            }
            val metaRec = readMetaRecord(id, id)
            if (metaRec != null) {
                found[id] = metaRec
                continue
            }
            val fallbackSpec = CommentClassifierModelCatalog.findOfficial(id, officialModels)
            if (fallbackSpec != null && file.length() == fallbackSpec.sizeBytes && fallbackSpec.sha256.isNotEmpty()) {
                found[id] = InstalledCommentModelRecord(
                    id = id,
                    sizeBytes = fallbackSpec.sizeBytes,
                    sha256 = fallbackSpec.sha256,
                    displayName = fallbackSpec.title,
                    formatHint = fallbackSpec.family.id,
                    repoId = fallbackSpec.repo.id,
                    versionTag = fallbackSpec.versionTag,
                    roleHint = fallbackSpec.roleHint.id
                )
            }
        }
        return found.values.sortedWith(
            compareBy<InstalledCommentModelRecord> {
                it.id == CommentClassifierModelCatalog.CUSTOM_LOCAL_MODEL_ID
            }.then { a, b ->
                CommentClassifierModelCatalog.compareVersionTagsDesc(a.versionTag, b.versionTag)
            }.thenBy { it.id }
        )
    }

    fun loadCachedCatalog(): List<OfficialCommentModelSpec> {
        val cacheFile = File(modelsDir, CATALOG_CACHE_FILE_NAME)
        if (!isSafeRegularFile(cacheFile)) return officialModels
        return runCatching {
            val raw = cacheFile.readText(StandardCharsets.UTF_8)
            require(JSONObject(raw).optJSONArray("models") != null)
            CommentClassifierModelCatalog.decodeCatalogJson(raw)
        }.getOrElse { officialModels }
    }

    fun saveCachedCatalog(items: List<OfficialCommentModelSpec>) {
        ensureSafeDirectory()
        val cacheFile = File(modelsDir, CATALOG_CACHE_FILE_NAME)
        val tmpFile = File(modelsDir, "$CATALOG_CACHE_FILE_NAME.tmp")
        if (Files.isSymbolicLink(cacheFile.toPath()) || Files.isSymbolicLink(tmpFile.toPath())) {
            throw CommentModelDownloadFailure("unsafe_path")
        }
        tmpFile.writeText(CommentClassifierModelCatalog.encodeCatalogJson(items), StandardCharsets.UTF_8)
        moveAtomically(tmpFile, cacheFile)
    }

    fun exportIndexJson(): String {
        val arr = JSONArray()
        for (rec in listInstalledRecords()) {
            arr.put(
                JSONObject()
                    .put("id", rec.id)
                    .put("sizeBytes", rec.sizeBytes)
                    .put("sha256", rec.sha256)
                    .put("displayName", rec.displayName)
                    .put("formatHint", rec.formatHint)
                    .put("repoId", rec.repoId)
                    .put("versionTag", rec.versionTag)
                    .put("roleHint", rec.roleHint)
                    .put("installedAtMs", rec.installedAtMs)
            )
        }
        return JSONObject()
            .put("schemaVersion", 1)
            .put("models", arr)
            .toString()
    }

    @Throws(IOException::class)
    fun downloadOfficialModel(
        spec: OfficialCommentModelSpec,
        control: CommentModelDownloadControl = CommentModelDownloadControl(),
        onProgress: (Long, Long) -> Unit = { _, _ -> }
    ): File {
        if (!CommentClassifierModelCatalog.isValidModelId(spec.id)) {
            throw CommentModelDownloadFailure("unsafe_model_id", spec.id)
        }
        if (!CommentClassifierModelCatalog.isValidSha256(spec.sha256)) {
            throw CommentModelDownloadFailure("hash_mismatch")
        }
        if (spec.sizeBytes !in 1..MAX_CUSTOM_ZIP_BYTES) {
            throw CommentModelDownloadFailure("size_overflow")
        }
        ensureSafeDirectory()
        val finalFile = File(modelsDir, "${spec.id}.zip")
        val resumeFile = File(modelsDir, "${spec.id}.part")
        val metaFile = File(modelsDir, "${spec.id}.meta.json")
        if (Files.isSymbolicLink(finalFile.toPath()) ||
            Files.isSymbolicLink(resumeFile.toPath()) ||
            Files.isSymbolicLink(metaFile.toPath())
        ) {
            throw CommentModelDownloadFailure("unsafe_path")
        }
        if (isSafeRegularFile(finalFile) && finalFile.length() == spec.sizeBytes) {
            val actualSha = sha256Hex(finalFile)
            val expectedOk = MessageDigest.isEqual(
                actualSha.toByteArray(Charsets.US_ASCII),
                spec.sha256.lowercase(Locale.ROOT).toByteArray(Charsets.US_ASCII)
            )
            if (expectedOk) {
                if (!isSafeRegularFile(metaFile)) {
                    val formatHint = inspectModelZip(finalFile)
                    writeModelMeta(metaFile, spec, actualSha, formatHint)
                }
                onProgress(spec.sizeBytes, spec.sizeBytes)
                return finalFile
            }
        }
        runCatching { Files.deleteIfExists(finalFile.toPath()) }
        runCatching { Files.deleteIfExists(metaFile.toPath()) }
        if (resumeFile.exists() && resumeFile.length() > spec.sizeBytes) {
            runCatching { Files.deleteIfExists(resumeFile.toPath()) }
        }

        val sources = spec.downloadSources().filter(CommentClassifierModelCatalog::isAllowedOfficialSourceUrl)
        if (sources.isEmpty()) throw CommentModelDownloadFailure("no_source")

        var lastError: CommentModelDownloadFailure? = null
        for (url in sources) {
            control.check()
            try {
                if (!resumeFile.exists() || resumeFile.length() != spec.sizeBytes) {
                    transferOfficial(spec, url, resumeFile, control, onProgress)
                }
                control.check()
                if (resumeFile.length() != spec.sizeBytes) {
                    runCatching { Files.deleteIfExists(resumeFile.toPath()) }
                    throw CommentModelDownloadFailure("hash_mismatch")
                }
                val actualSha = sha256Hex(resumeFile)
                if (!MessageDigest.isEqual(
                        actualSha.toByteArray(Charsets.US_ASCII),
                        spec.sha256.lowercase(Locale.ROOT).toByteArray(Charsets.US_ASCII)
                    )
                ) {
                    runCatching { Files.deleteIfExists(resumeFile.toPath()) }
                    throw CommentModelDownloadFailure("hash_mismatch")
                }
                val formatHint = inspectModelZip(resumeFile)
                moveAtomically(resumeFile, finalFile)
                writeModelMeta(metaFile, spec, actualSha, formatHint)
                removeDeviceBenchmark(spec.id)
                onProgress(spec.sizeBytes, spec.sizeBytes)
                return finalFile
            } catch (err: Exception) {
                control.check()
                val failure = err as? CommentModelDownloadFailure ?: CommentModelDownloadFailure(
                    code = if (err is SocketTimeoutException) "network_timeout" else "network_io",
                    detail = err.javaClass.simpleName,
                    cause = err
                )
                lastError = failure
                if (failure.code in setOf("hash_mismatch", "size_overflow", "range_invalid", "invalid_zip")) {
                    runCatching { Files.deleteIfExists(resumeFile.toPath()) }
                }
            } finally {
                control.disconnect()
            }
        }
        throw lastError ?: CommentModelDownloadFailure("no_source")
    }

    @Throws(IOException::class)
    fun importCustomModelZip(
        input: InputStream,
        displayName: String
    ): InstalledCommentModelRecord {
        ensureSafeDirectory()
        val id = CommentClassifierModelCatalog.CUSTOM_LOCAL_MODEL_ID
        val tempFile = File(modelsDir, "$id.import.tmp")
        val targetFile = File(modelsDir, "$id.zip")
        val metaFile = File(modelsDir, "$id.meta.json")
        runCatching { Files.deleteIfExists(tempFile.toPath()) }
        try {
            val digest = MessageDigest.getInstance("SHA-256")
            var totalBytes = 0L
            val buf = ByteArray(64 * 1024)
            tempFile.outputStream().buffered().use { out ->
                while (true) {
                    val read = input.read(buf)
                    if (read < 0) break
                    if (read == 0) continue
                    totalBytes += read
                    if (totalBytes > MAX_CUSTOM_ZIP_BYTES) {
                        throw IOException("Custom model zip exceeds ${MAX_CUSTOM_ZIP_BYTES / (1024 * 1024)} MB limit")
                    }
                    digest.update(buf, 0, read)
                    out.write(buf, 0, read)
                }
            }
            if (totalBytes <= 0L) throw IOException("Empty custom model zip")
            val formatHint = inspectModelZip(tempFile)
            val shaHex = digest.digest().joinToString("") { "%02x".format(Locale.ROOT, it) }
            val safeName = displayName.trim().ifBlank { "自定义模型.zip" }.take(64)
            moveAtomically(tempFile, targetFile)
            val metaTmp = File(modelsDir, "$id.meta.tmp")
            metaTmp.writeText(
                JSONObject()
                    .put("id", id)
                    .put("sizeBytes", totalBytes)
                    .put("sha256", shaHex)
                    .put("displayName", safeName)
                    .put("formatHint", formatHint)
                    .toString(),
                StandardCharsets.UTF_8
            )
            moveAtomically(metaTmp, metaFile)
            removeDeviceBenchmark(id)
            return InstalledCommentModelRecord(id, totalBytes, shaHex, safeName, formatHint)
        } catch (err: Throwable) {
            runCatching { Files.deleteIfExists(tempFile.toPath()) }
            throw (err as? IOException ?: IOException(err.message ?: "import_failed", err))
        }
    }

    fun deleteModel(modelId: String): Boolean {
        if (!CommentClassifierModelCatalog.isValidModelId(modelId)) return false
        var changed = false
        for (suffix in listOf(".zip", ".part", ".meta.json")) {
            val f = File(modelsDir, "$modelId$suffix")
            if (f.exists() && runCatching { Files.deleteIfExists(f.toPath()) }.getOrDefault(false)) {
                changed = true
            }
        }
        removeDeviceBenchmark(modelId)
        return changed
    }

    private fun transferOfficial(
        spec: OfficialCommentModelSpec,
        sourceUrl: String,
        partial: File,
        control: CommentModelDownloadControl,
        onProgress: (Long, Long) -> Unit
    ) {
        val start = if (partial.isFile) partial.length().coerceAtLeast(0L) else 0L
        val headers = LinkedHashMap<String, String>().apply {
            put("Accept-Encoding", "identity")
            if (start > 0L) put("Range", "bytes=$start-")
        }
        val conn = openSafeRedirectedConnection(
            open = openConnection,
            initialUrl = sourceUrl,
            connectTimeoutMs = 15_000,
            readTimeoutMs = 30_000,
            headers = headers,
            onConnectionOpened = control::connect,
            userAgent = OfficialPluginCatalogConfig.USER_AGENT,
            isAllowedRouteUrl = OfficialPluginCatalogConfig::isAllowedRedirectUrl
        )
        val status = conn.responseCode
        if (status != 200 && status != 206) {
            throw CommentModelDownloadFailure("http_status", "status=$status")
        }
        val offset = if (status == 206) start else 0L
        if (status == 206 && conn.getHeaderField("Content-Range") != "bytes $offset-${spec.sizeBytes - 1}/${spec.sizeBytes}") {
            throw CommentModelDownloadFailure("range_invalid")
        }
        val contentLength = conn.contentLengthLong
        if (contentLength >= 0L && contentLength != spec.sizeBytes - offset) {
            throw CommentModelDownloadFailure("response_size", "bytes=$contentLength")
        }
        val deadlineNs = clock() + DOWNLOAD_DEADLINE_NS
        conn.inputStream.use { input ->
            FileChannel.open(partial.toPath(), CREATE, WRITE, NOFOLLOW_LINKS).use { channel ->
                channel.truncate(offset)
                channel.position(offset)
                val out = Channels.newOutputStream(channel)
                var total = offset
                var lastProgressAt = 0L
                val buf = ByteArray(64 * 1024)
                try {
                    while (true) {
                        control.check()
                        if (clock() >= deadlineNs) throw CommentModelDownloadFailure("network_deadline")
                        val remaining = (spec.sizeBytes - total + 1L).coerceAtMost(buf.size.toLong()).toInt()
                        val read = input.read(buf, 0, remaining)
                        if (read < 0) break
                        if (read == 0) continue
                        total += read
                        if (total > spec.sizeBytes) throw CommentModelDownloadFailure("size_overflow")
                        out.write(buf, 0, read)
                        if (total == spec.sizeBytes || total - lastProgressAt >= 128 * 1024) {
                            lastProgressAt = total
                            onProgress(total, spec.sizeBytes)
                        }
                    }
                    if (total != spec.sizeBytes) {
                        throw CommentModelDownloadFailure("size_mismatch", "bytes=$total")
                    }
                } finally {
                    channel.force(true)
                }
            }
        }
    }

    private fun ensureSafeDirectory() {
        val path = modelsDir.toPath()
        if (Files.isSymbolicLink(path)) throw CommentModelDownloadFailure("unsafe_dir")
        if (!modelsDir.exists() && !modelsDir.mkdirs() && !modelsDir.isDirectory) {
            throw CommentModelDownloadFailure("dir_unavailable")
        }
        if (Files.isSymbolicLink(path) || !modelsDir.isDirectory) {
            throw CommentModelDownloadFailure("unsafe_dir")
        }
    }

    private fun isSafeRegularFile(file: File): Boolean =
        file.isFile && !Files.isSymbolicLink(file.toPath())

    private fun writeModelMeta(
        metaFile: File,
        spec: OfficialCommentModelSpec,
        shaHex: String,
        formatHint: String
    ) {
        val metaTmp = File(modelsDir, "${spec.id}.meta.tmp")
        metaTmp.writeText(
            JSONObject()
                .put("id", spec.id)
                .put("sizeBytes", spec.sizeBytes)
                .put("sha256", shaHex)
                .put("displayName", spec.title)
                .put("formatHint", formatHint)
                .put("repoId", spec.repo.id)
                .put("versionTag", spec.versionTag)
                .put("roleHint", spec.roleHint.id)
                .put("installedAtMs", System.currentTimeMillis())
                .toString(),
            StandardCharsets.UTF_8
        )
        moveAtomically(metaTmp, metaFile)
    }

    private fun moveAtomically(src: File, dst: File) {
        try {
            Files.move(src.toPath(), dst.toPath(), ATOMIC_MOVE, REPLACE_EXISTING)
        } catch (_: AtomicMoveNotSupportedException) {
            Files.move(src.toPath(), dst.toPath(), REPLACE_EXISTING)
        }
    }

    private fun sha256Hex(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val buf = ByteArray(64 * 1024)
        Files.newInputStream(file.toPath(), NOFOLLOW_LINKS).use { input ->
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                if (n > 0) digest.update(buf, 0, n)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(Locale.ROOT, it) }
    }

    fun loadDeviceBenchmarks(): Map<String, CommentModelDeviceBenchmark> {
        val cacheFile = File(modelsDir, DEVICE_BENCHMARKS_FILE_NAME)
        if (!isSafeRegularFile(cacheFile)) return emptyMap()
        val raw = runCatching { cacheFile.readText(StandardCharsets.UTF_8) }.getOrNull() ?: return emptyMap()
        val root = runCatching { JSONObject(raw) }.getOrNull() ?: return emptyMap()
        val items = root.optJSONObject("benchmarks") ?: return emptyMap()
        val out = LinkedHashMap<String, CommentModelDeviceBenchmark>(items.length())
        val keys = items.keys()
        while (keys.hasNext()) {
            val id = keys.next().trim()
            if (!CommentClassifierModelCatalog.isValidModelId(id)) continue
            val obj = items.optJSONObject(id) ?: continue
            CommentModelDeviceBenchmark.fromJson(id, obj)?.let { out[id] = it }
        }
        return out
    }

    fun deviceBenchmarkFor(modelId: String, sha256: String): CommentModelDeviceBenchmark? {
        if (sha256.isBlank()) return null
        val rec = loadDeviceBenchmarks()[modelId] ?: return null
        return rec.takeIf { it.sha256.equals(sha256, ignoreCase = true) }
    }

    fun saveDeviceBenchmark(result: CommentModelDeviceBenchmark) {
        if (!CommentClassifierModelCatalog.isValidModelId(result.modelId)) return
        ensureSafeDirectory()
        val current = LinkedHashMap(loadDeviceBenchmarks())
        current[result.modelId] = result
        writeDeviceBenchmarks(current)
    }

    fun removeDeviceBenchmark(modelId: String) {
        if (!CommentClassifierModelCatalog.isValidModelId(modelId)) return
        val cacheFile = File(modelsDir, DEVICE_BENCHMARKS_FILE_NAME)
        if (!isSafeRegularFile(cacheFile)) return
        val current = LinkedHashMap(loadDeviceBenchmarks())
        if (current.remove(modelId) != null) {
            writeDeviceBenchmarks(current)
        }
    }

    private fun writeDeviceBenchmarks(entries: Map<String, CommentModelDeviceBenchmark>) {
        val benchmarksObj = JSONObject()
        for ((id, rec) in entries) {
            benchmarksObj.put(id, rec.toJson())
        }
        val payload = JSONObject()
            .put("schemaVersion", 1)
            .put("benchmarks", benchmarksObj)
            .toString()
        val tmp = File(modelsDir, "$DEVICE_BENCHMARKS_FILE_NAME.tmp")
        val target = File(modelsDir, DEVICE_BENCHMARKS_FILE_NAME)
        tmp.writeText(payload, StandardCharsets.UTF_8)
        moveAtomically(tmp, target)
    }

    companion object {
        private const val CATALOG_CACHE_FILE_NAME = "remote_catalog_cache.json"
        private const val DEVICE_BENCHMARKS_FILE_NAME = "device_benchmarks.json"
        private const val DOWNLOAD_DEADLINE_NS = 300_000_000_000L
        private const val MAX_CUSTOM_ZIP_BYTES = 128L * 1024L * 1024L
        private const val MAX_ZIP_ENTRIES = 64
        private const val MAX_ZIP_UNCOMPRESSED_BYTES = 256L * 1024L * 1024L

        fun fromContext(context: Context): CommentClassifierModelStore {
            val appContext = context.applicationContext ?: context
            return CommentClassifierModelStore(File(appContext.noBackupFilesDir, "bil_comment_models"))
        }

        fun inspectModelZip(zipFile: File): String {
            var count = 0
            var totalUncompressed = 0L
            val baseNames = LinkedHashSet<String>()
            ZipFile(zipFile).use { zip ->
                val entries = zip.entries()
                while (entries.hasMoreElements()) {
                    val e = entries.nextElement()
                    count++
                    if (count > MAX_ZIP_ENTRIES) {
                        throw CommentModelDownloadFailure("invalid_zip", "too_many_entries")
                    }
                    val name = e.name.replace('\\', '/')
                    if (name.startsWith("/") || ".." in name.split('/')) {
                        throw CommentModelDownloadFailure("invalid_zip", "unsafe_entry")
                    }
                    if (e.isDirectory) continue
                    val size = e.size
                    if (size > MAX_ZIP_UNCOMPRESSED_BYTES) {
                        throw CommentModelDownloadFailure("invalid_zip", "entry_too_large")
                    }
                    if (size > 0L) {
                        totalUncompressed += size
                        if (totalUncompressed > MAX_ZIP_UNCOMPRESSED_BYTES) {
                            throw CommentModelDownloadFailure("invalid_zip", "archive_too_large")
                        }
                    }
                    val leaf = name.substringAfterLast('/')
                    if (leaf.isEmpty() || !baseNames.add(leaf)) {
                        throw CommentModelDownloadFailure("invalid_zip", "duplicate_or_empty_entry")
                    }
                }
            }
            val hasMgvz12Pair = baseNames.any { it.endsWith(".mgvz", ignoreCase = true) } &&
                baseNames.count { it.endsWith(".skel.onnx", ignoreCase = true) } >= 2 &&
                baseNames.any {
                    val lower = it.lowercase(Locale.ROOT)
                    lower.endsWith(".json") && (lower == "tokenizer.json" || "wp" in lower || "tokenizer" in lower)
                }
            return when {
                hasMgvz12Pair && "manifest.json" in baseNames -> {
                    "cac_v25"
                }
                "prelude.onnx" in baseNames && "core_step.onnx" in baseNames && "manifest.json" in baseNames -> {
                    if ("vocab.txt" !in baseNames && "tokenizer.json" !in baseNames) {
                        throw CommentModelDownloadFailure("invalid_zip", "missing_vocab")
                    }
                    "cac_v03"
                }
                "model_int8.onnx" in baseNames -> {
                    if ("vocab.txt" !in baseNames) {
                        throw CommentModelDownloadFailure("invalid_zip", "missing_vocab")
                    }
                    "ojinjin"
                }
                baseNames.any { it.endsWith(".onnx", ignoreCase = true) } &&
                    ("manifest.json" in baseNames || "vocab.txt" in baseNames || "tokenizer.json" in baseNames) -> {
                    if ("vocab.txt" !in baseNames && "tokenizer.json" !in baseNames) {
                        throw CommentModelDownloadFailure("invalid_zip", "missing_vocab")
                    }
                    "cac_v02"
                }
                else -> throw CommentModelDownloadFailure("invalid_zip", "unrecognized_model_layout")
            }
        }
    }
}

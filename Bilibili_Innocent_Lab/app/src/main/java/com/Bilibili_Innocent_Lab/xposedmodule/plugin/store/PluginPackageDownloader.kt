// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.plugin.store

import com.Bilibili_Innocent_Lab.xposedmodule.plugin.container.BilpPackageBudgets
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.openSafeRedirectedConnection
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.payload.SecurePayloadStore
import com.bilab.plugin.api.model.PluginManifest
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URL
import java.nio.channels.Channels
import java.nio.channels.FileChannel
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption.CREATE
import java.nio.file.StandardOpenOption.WRITE
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

internal class PluginDownloadControl {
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
            throw PluginDownloadFailure("cancelled")
        }
    }

    fun connect(value: HttpURLConnection) {
        connection = value
        if (cancelled.get()) {
            value.disconnect()
            check()
        }
    }

    fun disconnect() {
        connection?.disconnect()
        connection = null
    }
}

/** 仅携带稳定脱敏错误码与概要细节，绝不泄露来源 URL 或设备私有路径。 */
internal class PluginDownloadFailure(
    val code: String,
    val detail: String = "",
    cause: Throwable? = null
) : IOException(if (detail.isEmpty()) code else "$code:$detail", cause)

/**
 * `.bilp v2` 官方插件包流式下载器（仅模块进程调用）：
 * - 强制 HTTPS + 重定向主机白名单 + 严格字节上限与 300s 截止时间；
 * - 支持 HTTP `Range`（206 `Content-Range` 校验）断点续传；
 * - 完成后必须通过整包精确长度与常量时间 SHA-256 校验，再交付 `PluginInstallPreviewCoordinator`。
 */
internal class PluginPackageDownloader(
    private val open: (URL) -> HttpURLConnection = { it.openConnection() as HttpURLConnection },
    private val clock: () -> Long = System::nanoTime,
    private val expectedRepository: String = OfficialPluginCatalogConfig.DEFAULT_REPOSITORY
) {
    @Throws(IOException::class)
    fun download(
        entry: OfficialPluginCatalogEntry,
        stagingDir: File,
        control: PluginDownloadControl,
        onProgress: (Long, Long) -> Unit = { _, _ -> }
    ): File {
        require(PluginManifest.ID_REGEX.matches(entry.pluginId) && !entry.pluginId.contains("..")) {
            "Unsafe pluginId '${entry.pluginId}'"
        }
        require(entry.sizeBytes in 1L..BilpPackageBudgets.MAX_V2_PACKAGE_BYTES) {
            "Invalid plugin package size: ${entry.sizeBytes}"
        }
        val expectedHash = entry.sha256.trim().lowercase(Locale.ROOT)
        require(SHA256_REGEX.matches(expectedHash)) { "Invalid expected SHA-256" }

        val sources = OfficialPluginCatalogCodec.expandDownloadSources(entry, expectedRepository)
        if (sources.isEmpty()) throw PluginDownloadFailure("no_source")

        val dirPath = stagingDir.toPath()
        if (Files.isSymbolicLink(dirPath)) throw PluginDownloadFailure("unsafe_staging")
        if (!stagingDir.exists() && !stagingDir.mkdirs() && !stagingDir.isDirectory) {
            throw PluginDownloadFailure("staging_unavailable")
        }
        if (Files.isSymbolicLink(dirPath) || !stagingDir.isDirectory) {
            throw PluginDownloadFailure("unsafe_staging")
        }

        val prefix = "${entry.pluginId}-v${entry.versionCode}-${expectedHash.take(16)}"
        val partial = File(stagingDir, "$prefix.part")
        val target = File(stagingDir, "$prefix.bilp")
        if (Files.isSymbolicLink(partial.toPath()) || Files.isSymbolicLink(target.toPath())) {
            throw PluginDownloadFailure("unsafe_staging")
        }

        if (target.isFile && target.length() == entry.sizeBytes && verifyFileHash(target, expectedHash, entry.sizeBytes)) {
            onProgress(entry.sizeBytes, entry.sizeBytes)
            return target
        }
        runCatching { Files.deleteIfExists(target.toPath()) }
        if (partial.exists() && partial.length() > entry.sizeBytes) {
            runCatching { Files.deleteIfExists(partial.toPath()) }
        }

        var lastError: PluginDownloadFailure? = null
        for (source in sources) {
            control.check()
            try {
                if (!partial.exists() || partial.length() != entry.sizeBytes) {
                    transfer(entry, source, partial, control, onProgress)
                }
                control.check()
                if (!verifyFileHash(partial, expectedHash, entry.sizeBytes)) {
                    runCatching { Files.deleteIfExists(partial.toPath()) }
                    throw PluginDownloadFailure("hash_mismatch")
                }
                moveAtomically(partial, target)
                onProgress(entry.sizeBytes, entry.sizeBytes)
                return target
            } catch (err: Exception) {
                control.check()
                val failure = err as? PluginDownloadFailure ?: PluginDownloadFailure(
                    code = if (err is SocketTimeoutException) "network_timeout" else "network_io",
                    detail = err.javaClass.simpleName,
                    cause = err
                )
                lastError = failure
                if (failure.code in setOf("hash_mismatch", "size_overflow", "range_invalid", "encoding_invalid")) {
                    runCatching { Files.deleteIfExists(partial.toPath()) }
                }
            } finally {
                control.disconnect()
            }
        }
        throw lastError ?: PluginDownloadFailure("no_source")
    }

    private fun transfer(
        entry: OfficialPluginCatalogEntry,
        source: String,
        partial: File,
        control: PluginDownloadControl,
        onProgress: (Long, Long) -> Unit
    ) {
        val start = if (partial.isFile) partial.length().coerceAtLeast(0L) else 0L
        val headers = LinkedHashMap<String, String>().apply {
            put("Accept-Encoding", "identity")
            if (start > 0L) put("Range", "bytes=$start-")
        }
        val conn = openSafeRedirectedConnection(
            open = open,
            initialUrl = source,
            connectTimeoutMs = CONNECT_TIMEOUT_MS,
            readTimeoutMs = READ_TIMEOUT_MS,
            headers = headers,
            onConnectionOpened = control::connect,
            userAgent = OfficialPluginCatalogConfig.USER_AGENT,
            isAllowedRouteUrl = OfficialPluginCatalogConfig::isAllowedRedirectUrl
        )
        val status = conn.responseCode
        if (status != 200 && status != 206) {
            throw PluginDownloadFailure("http_status", "status=$status")
        }
        if (conn.contentEncoding?.let { !it.equals("identity", ignoreCase = true) } == true) {
            throw PluginDownloadFailure("encoding_invalid")
        }
        val offset = if (status == 206) start else 0L
        if (status == 206 &&
            conn.getHeaderField("Content-Range") != "bytes $offset-${entry.sizeBytes - 1}/${entry.sizeBytes}"
        ) {
            throw PluginDownloadFailure("range_invalid")
        }
        val length = conn.contentLengthLong
        if (length >= 0 && length != entry.sizeBytes - offset) {
            throw PluginDownloadFailure("response_size", "bytes=$length")
        }
        val deadline = clock() + TRANSFER_DEADLINE_NS
        conn.inputStream.use { input ->
            FileChannel.open(partial.toPath(), CREATE, WRITE, NOFOLLOW_LINKS).use { channel ->
                channel.truncate(offset)
                channel.position(offset)
                val out = Channels.newOutputStream(channel)
                var total = offset
                val buffer = ByteArray(64 * 1024)
                try {
                    while (true) {
                        control.check()
                        if (clock() >= deadline) throw PluginDownloadFailure("network_deadline")
                        val maxRead = minOf(buffer.size.toLong(), entry.sizeBytes - total + 1L).toInt()
                        val count = input.read(buffer, 0, maxRead)
                        if (count < 0) break
                        if (count == 0) continue
                        total += count
                        if (total > entry.sizeBytes) throw PluginDownloadFailure("size_overflow")
                        out.write(buffer, 0, count)
                        onProgress(total, entry.sizeBytes)
                    }
                    if (total != entry.sizeBytes) {
                        throw PluginDownloadFailure("size_mismatch", "bytes=$total")
                    }
                } finally {
                    channel.force(true)
                }
            }
        }
    }

    private fun verifyFileHash(file: File, expectedHash: String, expectedSize: Long): Boolean {
        val digestResult = runCatching {
            Files.newInputStream(file.toPath(), NOFOLLOW_LINKS).use { input ->
                SecurePayloadStore.digestStream(input, maxBytes = expectedSize)
            }
        }.getOrNull() ?: return false
        if (digestResult.size != expectedSize) return false
        return MessageDigest.isEqual(
            digestResult.sha256.lowercase(Locale.ROOT).toByteArray(Charsets.US_ASCII),
            expectedHash.toByteArray(Charsets.US_ASCII)
        )
    }

    private fun moveAtomically(src: File, dst: File) {
        try {
            Files.move(src.toPath(), dst.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        } catch (_: AtomicMoveNotSupportedException) {
            Files.move(src.toPath(), dst.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
    }

    companion object {
        private const val CONNECT_TIMEOUT_MS = 15_000
        private const val READ_TIMEOUT_MS = 25_000
        private const val TRANSFER_DEADLINE_NS = 300_000_000_000L
        private val SHA256_REGEX = Regex("[0-9a-f]{64}")
    }
}

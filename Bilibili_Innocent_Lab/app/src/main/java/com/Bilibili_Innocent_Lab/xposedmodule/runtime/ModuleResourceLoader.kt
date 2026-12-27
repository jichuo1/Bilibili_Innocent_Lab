// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.Bilibili_Innocent_Lab.xposedmodule.runtime

import java.io.ByteArrayOutputStream
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.atomic.AtomicBoolean
import java.util.zip.GZIPInputStream
import java.util.zip.ZipFile

/**
 * Loads module-packaged resources/assets safely inside both standalone JVM tests and Xposed host
 * processes (LSPosed / LSPatch / NPatch) without calling `Context.createPackageContext`.
 *
 * Lookup order:
 * 1. `fallbackClassLoader.getResourceAsStream(entryPath)` (zero extra file descriptors on JVM and
 *    standard module `PathClassLoader`).
 * 2. `ModuleNativeLoader.canonicalRegisteredApk()` via `ZipFile` (covers `InMemoryDexClassLoader`,
 *    embedded LSPatch/NPatch APKs, and `assets/` entries not exposed on the classpath).
 */
internal object ModuleResourceLoader {
    private const val IO_BUFFER_BYTES = 8192

    fun openAssetOrResource(
        entryPath: String,
        fallbackClassLoader: ClassLoader? = ModuleResourceLoader::class.java.classLoader
    ): InputStream? {
        val normalized = normalizeSafeEntryPath(entryPath) ?: return null
        val fromLoader = runCatching { fallbackClassLoader?.getResourceAsStream(normalized) }.getOrNull()
        if (fromLoader != null) return fromLoader
        val apkPath = ModuleNativeLoader.canonicalRegisteredApk() ?: return null
        return openZipEntryStream(apkPath, normalized)
    }

    /**
     * Reads [entryPath] completely up to [maxBytes]. Returns `null` if the entry is absent;
     * throws [IOException] if the payload exceeds [maxBytes] or fails to read.
     */
    fun readBytes(
        entryPath: String,
        maxBytes: Int,
        fallbackClassLoader: ClassLoader? = ModuleResourceLoader::class.java.classLoader
    ): ByteArray? {
        require(maxBytes > 0) { "maxBytes must be positive: $maxBytes" }
        val stream = openAssetOrResource(entryPath, fallbackClassLoader) ?: return null
        return stream.use { readBounded(it, maxBytes) }
    }

    /**
     * Reads and inflates a gzip-compressed [entryPath] with a strict [maxDecompressedBytes] cap
     * to guard against gzip bombs. Returns `null` if absent; throws [IOException] on overflow or
     * corrupt gzip stream.
     */
    fun readGzipBytes(
        entryPath: String,
        maxDecompressedBytes: Int,
        fallbackClassLoader: ClassLoader? = ModuleResourceLoader::class.java.classLoader
    ): ByteArray? {
        require(maxDecompressedBytes > 0) { "maxDecompressedBytes must be positive: $maxDecompressedBytes" }
        val stream = openAssetOrResource(entryPath, fallbackClassLoader) ?: return null
        return stream.use { raw ->
            GZIPInputStream(raw).use { gzip -> readBounded(gzip, maxDecompressedBytes) }
        }
    }

    internal fun readBounded(stream: InputStream, maxBytes: Int): ByteArray {
        require(maxBytes > 0) { "maxBytes must be positive: $maxBytes" }
        val out = ByteArrayOutputStream(minOf(maxBytes, 65536))
        val buf = ByteArray(IO_BUFFER_BYTES)
        var total = 0L
        while (true) {
            val read = stream.read(buf)
            if (read < 0) break
            if (read == 0) continue
            total += read.toLong()
            if (total > maxBytes.toLong()) {
                throw IOException("Resource exceeds maxBytes ($maxBytes)")
            }
            out.write(buf, 0, read)
        }
        return out.toByteArray()
    }

    internal fun normalizeSafeEntryPath(entryPath: String): String? {
        if (entryPath.isEmpty() || entryPath.length > 512) return null
        if (entryPath.startsWith('/') || entryPath.endsWith('/') || entryPath.contains('\\')) return null
        for (ch in entryPath) {
            if (ch < ' ' || ch == '\u007f') return null
        }
        val segments = entryPath.split('/')
        if (segments.any { it.isEmpty() || it == "." || it == ".." }) return null
        return entryPath
    }

    private fun openZipEntryStream(apkPath: String, entryPath: String): InputStream? {
        val zip = try {
            ZipFile(apkPath)
        } catch (_: Throwable) {
            return null
        }
        val entry = try {
            zip.getEntry(entryPath)
        } catch (_: Throwable) {
            runCatching { zip.close() }
            return null
        }
        if (entry == null || entry.isDirectory) {
            runCatching { zip.close() }
            return null
        }
        val rawStream = try {
            zip.getInputStream(entry)
        } catch (_: Throwable) {
            runCatching { zip.close() }
            return null
        }
        if (rawStream == null) {
            runCatching { zip.close() }
            return null
        }
        return ZipBackedInputStream(zip, rawStream)
    }

    private class ZipBackedInputStream(
        private val zip: ZipFile,
        private val delegate: InputStream
    ) : FilterInputStream(delegate) {
        private val closed = AtomicBoolean(false)

        override fun close() {
            if (!closed.compareAndSet(false, true)) return
            var firstError: Throwable? = null
            try {
                delegate.close()
            } catch (t: Throwable) {
                firstError = t
            } finally {
                try {
                    zip.close()
                } catch (t: Throwable) {
                    if (firstError == null) firstError = t
                }
            }
            if (firstError != null) throw firstError
        }
    }
}

// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.dex

import android.content.pm.ApplicationInfo
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.zip.CRC32
import java.util.zip.ZipFile

/**
 * 从宿主 APK 的 ZIP 中央目录生成稳定 DEX 指纹（只读 `classes*.dex` CRC/尺寸元数据，不加载 DEX）；
 * NPatch/LSPatch 外层仅 loader 时先有界提取并验证原包。
 */
internal object DexSourceFingerprint {

    private const val FORMAT_VERSION = 1
    private const val MAX_ARCHIVES = 64
    private const val MAX_RAW_ARCHIVES = 512
    internal const val MAX_CODE_ARCHIVES = 8
    private const val MAX_DEX_ENTRIES = 512
    private const val MAX_SPLIT_CACHE_ENTRIES = 8
    private const val COPY_BUFFER_BYTES = 128 * 1024
    private const val VERIFIED_SUFFIX = ".ok"
    private const val MAX_STAMP_BYTES = 64L
    private val PATCH_ROOTS = listOf("assets/npatch", "assets/lspatch")
    private val DEX_ENTRY_PATTERN = Regex("^classes(?:[2-9]|[1-9][0-9]+)?\\.dex$")
    private val SOURCE_NAME = Regex("(?:origin-[0-9]+-[0-9]+|view-[a-f0-9]{64})\\.apk")

    private val splitNameCacheLock = Any()
    private val splitNameCache = object : LinkedHashMap<List<String>, List<String?>>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: Map.Entry<List<String>, List<String?>>): Boolean = size > MAX_SPLIT_CACHE_ENTRIES
    }

    data class Result(val value: String, val codePaths: List<String>, val dexEntryCount: Int, val splitNames: List<String?> = emptyList())

    internal fun splitNamesFor(codePaths: List<String>): List<String?> =
        if (codePaths.isEmpty()) emptyList()
        else synchronized(splitNameCacheLock) {
            splitNameCache[codePaths]
                ?: codePaths.map { p -> runCatching { File(p).canonicalPath }.getOrDefault(p) }.let(splitNameCache::get)
                ?: emptyList()
        }

    fun inspect(applicationInfo: ApplicationInfo?, originalCacheDirectory: File? = null, materializeArchiveView: Boolean = false): Result? {
        if (applicationInfo == null) return null
        val base = applicationInfo.sourceDir?.takeIf(String::isNotBlank) ?: applicationInfo.publicSourceDir?.takeIf(String::isNotBlank)
        val rawSplits = applicationInfo.splitSourceDirs?.takeIf { it.isNotEmpty() } ?: applicationInfo.splitPublicSourceDirs.orEmpty()
        val rawNames = applicationInfo.splitNames.orEmpty()
        val splitEntries = rawSplits.mapIndexedNotNull { i, p ->
            p?.takeIf(String::isNotBlank)?.let { it to rawNames.getOrNull(i)?.takeIf(String::isNotBlank) }
        }.sortedBy { (p, _) -> File(p).name }
        val paired = buildList { base?.let { add(it to null) }; addAll(splitEntries) }
        return inspectCodePathsWithSplitNames(
            paired.map { it.first }, if (splitEntries.any { it.second != null }) paired.map { it.second } else emptyList(),
            originalCacheDirectory, materializeArchiveView = materializeArchiveView
        )
    }

    internal fun inspectCodePaths(
        paths: List<String>, originalCacheDirectory: File? = null, maximumOriginalBytes: Long = 512L * 1024 * 1024,
        materializeArchiveView: Boolean = false, maxArchives: Int = MAX_ARCHIVES
    ): Result? = inspectCodePathsWithSplitNames(paths, emptyList(), originalCacheDirectory, maximumOriginalBytes, materializeArchiveView, maxArchives)

    internal fun inspectCodePathsWithSplitNames(
        paths: List<String>, splitNames: List<String?> = emptyList(), originalCacheDirectory: File? = null,
        maximumOriginalBytes: Long = 512L * 1024 * 1024, materializeArchiveView: Boolean = false, maxArchives: Int = MAX_ARCHIVES
    ): Result? = runCatching {
        require(maxArchives in 1..MAX_ARCHIVES)
        val raw = paths.mapIndexed { i, p -> File(p) to splitNames.getOrNull(i)?.takeIf(String::isNotBlank) }
            .distinctBy { (f, _) -> f.canonicalPath }
        if (raw.isEmpty() || raw.size > MAX_RAW_ARCHIVES || raw.any { (f, _) -> !f.isFile }) return@runCatching null
        val archives = raw.filter { (f, s) -> !isNonCodeConfigSplit(f, s) && hasDexOrPatchCarrier(f) }
        if (archives.isEmpty() || archives.size > maxArchives) return@runCatching null

        val lines = mutableListOf<String>(); val codePaths = mutableListOf<String>(); val resolvedSplits = mutableListOf<String?>()
        val recordSplits = splitNames.isNotEmpty(); var dexCount = 0
        for ((outer, splitName) in archives) {
            val resolved = resolveArchiveAndDexEntries(outer, originalCacheDirectory, maximumOriginalBytes, materializeArchiveView)
            if (resolved.dexEntries.isEmpty()) continue
            dexCount += resolved.dexEntries.size
            if (dexCount > MAX_DEX_ENTRIES) return@runCatching null
            val idx = codePaths.size
            codePaths += resolved.archive.canonicalPath
            if (recordSplits) resolvedSplits += splitName
            resolved.dexEntries.forEach { lines += "$idx:$it" }
        }
        if (dexCount == 0) return@runCatching null
        originalCacheDirectory?.let { retainRecentSources(it, codePaths.toSet()) }
        val immPaths = codePaths.toList(); val immSplits = if (recordSplits) resolvedSplits.toList() else emptyList()
        if (immSplits.isNotEmpty()) synchronized(splitNameCacheLock) { splitNameCache[immPaths] = immSplits }
        Result("dex-v$FORMAT_VERSION:$dexCount:${sha256Hex(lines.joinToString("\n"))}", immPaths, dexCount, immSplits)
    }.getOrNull()

    private class ResolvedArchive(val archive: File, val dexEntries: List<String>)

    private fun sha256Hex(text: String): String = MessageDigest.getInstance("SHA-256")
        .digest(text.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it.toInt() and 0xff) }

    private fun streamBounded(
        input: InputStream, maxBytes: Long, output: OutputStream? = null, crc: CRC32? = null, buffer: ByteArray = ByteArray(COPY_BUFFER_BYTES)
    ): Long {
        var total = 0L
        while (true) {
            val read = input.read(buffer); if (read < 0) break
            total += read; check(total <= maxBytes)
            crc?.update(buffer, 0, read); output?.write(buffer, 0, read)
        }
        return total
    }

    private fun publishAtomicReadOnly(cache: File, prefix: String, target: File, writeAndVerify: (File) -> Unit): File {
        val tmp = File.createTempFile(prefix, ".tmp", cache)
        return try {
            writeAndVerify(tmp); check(tmp.setReadOnly()); moveReplacing(tmp, target); markVerified(target); target
        } finally { tmp.delete() }
    }

    private fun isNonCodeConfigSplit(file: File, splitName: String?): Boolean =
        splitName?.lowercase()?.startsWith("config.") == true || (file.name.lowercase().let { it.startsWith("split_config.") && it.endsWith(".apk") })

    private fun hasDexOrPatchCarrier(file: File): Boolean = ZipFile(file).use { z ->
        z.entries().asSequence().any { e -> !e.isDirectory && (DEX_ENTRY_PATTERN.matches(e.name) || PATCH_ROOTS.any { e.name == "$it/origin.apk" }) }
    }

    private fun readDexEntries(zip: ZipFile): List<String> = zip.entries().asSequence()
        .filter { !it.isDirectory && DEX_ENTRY_PATTERN.matches(it.name) }
        .map { "${it.name}:${it.crc}:${it.size}:${it.compressedSize}" }.sorted().toList()

    private fun resolveArchiveAndDexEntries(outer: File, directory: File?, maxBytes: Long, materializeView: Boolean): ResolvedArchive = ZipFile(outer).use { zip ->
        val patchEntries = ArrayList<java.util.zip.ZipEntry>(5); val outerDex = ArrayList<String>()
        val entries = zip.entries()
        while (entries.hasMoreElements()) {
            val e = entries.nextElement()
            if (patchEntries.size < 5 && PATCH_ROOTS.any { e.name == "$it/origin.apk" || e.name == "$it/config.json" }) patchEntries.add(e)
            if (!e.isDirectory && DEX_ENTRY_PATTERN.matches(e.name)) outerDex.add("${e.name}:${e.crc}:${e.size}:${e.compressedSize}")
        }
        outerDex.sort()
        if (patchEntries.isEmpty()) {
            return@use if (!materializeView || outerDex.isEmpty()) ResolvedArchive(outer, outerDex)
            else ResolvedArchive(snapshotReadableView(outer, outerDex, requireNotNull(directory), maxBytes), outerDex)
        }
        val root = requireNotNull(PATCH_ROOTS.singleOrNull { r -> patchEntries.any { it.name.startsWith("$r/") } }) { "Ambiguous patched source" }
        val origins = patchEntries.filter { it.name == "$root/origin.apk" }
        val configs = patchEntries.filter { it.name == "$root/config.json" }
        require(origins.size == 1 && configs.size == 1 && !configs.single().isDirectory) { "Incomplete patched source" }
        val origin = origins.single()
        require(!origin.isDirectory && origin.size in 1..maxBytes && origin.crc >= 0)
        val cache = requireNotNull(directory) { "Patched original source requires a private cache" }
        require(cache.isDirectory || cache.mkdirs())
        val target = File(cache, "origin-${origin.crc}-${origin.size}.apk")

        fun matches(file: File) = file.isFile && file.length() == origin.size && runCatching {
            val crc = CRC32()
            file.inputStream().buffered().use { streamBounded(it, origin.size, crc = crc) } == origin.size && crc.value == origin.crc
        }.getOrDefault(false)

        val inner = when {
            target.length() == origin.size && isVerified(target) -> target
            matches(target) -> target.also(::markVerified)
            else -> publishAtomicReadOnly(cache, "origin-", target) { tmp ->
                val crc = CRC32()
                val total = zip.getInputStream(origin).buffered().use { i ->
                    tmp.outputStream().buffered().use { o -> streamBounded(i, minOf(origin.size, maxBytes), o, crc) }
                }
                check(total == origin.size && crc.value == origin.crc)
            }
        }
        ResolvedArchive(inner, ZipFile(inner).use(::readDexEntries))
    }

    private fun snapshotReadableView(outer: File, expected: List<String>, cache: File, maxBytes: Long): File {
        require(expected.isNotEmpty() && expected.size <= MAX_DEX_ENTRIES && (cache.isDirectory || cache.mkdirs()))
        val target = File(cache, "view-${sha256Hex(expected.joinToString("\n"))}.apk")
        fun verifiedView(file: File) = runCatching {
            ZipFile(file).use { c ->
                if (readDexEntries(c) != expected) return@use false
                var rem = maxBytes; val buf = ByteArray(COPY_BUFFER_BYTES)
                c.entries().asSequence().filter { DEX_ENTRY_PATTERN.matches(it.name) }.all { e ->
                    val crc = CRC32()
                    val sz = c.getInputStream(e).use { streamBounded(it, minOf(e.size, rem), crc = crc, buffer = buf) }
                    rem -= sz; sz == e.size && crc.value == e.crc
                }
            }
        }.getOrDefault(false)
        if (target.isFile && target.length() in 1..maxBytes && (isVerified(target) || verifiedView(target).also { if (it) markVerified(target) })) return target
        return publishAtomicReadOnly(cache, "view-", target) { tmp ->
            val total = outer.inputStream().buffered().use { i -> tmp.outputStream().buffered().use { o -> streamBounded(i, maxBytes, o) } }
            check(total > 0 && verifiedView(tmp))
        }
    }

    private fun marker(source: File) = File(source.parentFile, source.name + VERIFIED_SUFFIX)
    private fun stamp(source: File) = "${source.length()}:${source.lastModified()}"

    internal fun isVerified(source: File): Boolean = runCatching {
        val mark = marker(source)
        source.isFile && !source.canWrite() && mark.isFile && mark.length() <= MAX_STAMP_BYTES && mark.readText() == stamp(source)
    }.getOrDefault(false)

    private fun markVerified(source: File) {
        runCatching {
            val tmp = File.createTempFile("verified-", ".tmp", source.parentFile)
            try { tmp.writeText(stamp(source)); moveReplacing(tmp, marker(source)) } finally { tmp.delete() }
        }
    }

    private fun moveReplacing(tmp: File, target: File) {
        try { Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING) }
        catch (_: AtomicMoveNotSupportedException) { Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING) }
    }

    private fun retainRecentSources(cache: File, activePaths: Set<String>) {
        val now = System.currentTimeMillis(); val canonicalCache = cache.canonicalFile
        activePaths.forEach { p ->
            File(p).takeIf { it.parentFile?.canonicalFile == canonicalCache }?.let { f ->
                marker(f).takeIf(File::isFile)?.setLastModified(now) ?: f.setLastModified(now)
            }
        }
        fun recency(f: File) = maxOf(f.lastModified(), marker(f).lastModified())
        cache.listFiles()?.filter { it.canonicalPath !in activePaths && it.name.matches(SOURCE_NAME) }
            ?.sortedByDescending(::recency)?.drop(1)?.forEach { it.delete(); marker(it).delete() }
        cache.listFiles()?.filter { it.name.endsWith(VERIFIED_SUFFIX) && !File(cache, it.name.removeSuffix(VERIFIED_SUFFIX)).exists() }
            ?.forEach { it.delete() }
    }
}

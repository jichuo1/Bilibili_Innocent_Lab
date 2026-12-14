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
 * 从宿主 APK 的 ZIP 中央目录生成稳定的 DEX 内容指纹。
 * 只读取 `classes*.dex` 的 CRC 与尺寸元数据，不加载 DEX；NPatch/LSPatch 外层仅 loader 时先有界提取并验证原包。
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

    data class Result(
        val value: String,
        val codePaths: List<String>,
        val dexEntryCount: Int,
        val splitNames: List<String?> = emptyList()
    )

    internal fun splitNamesFor(codePaths: List<String>): List<String?> {
        if (codePaths.isEmpty()) return emptyList()
        synchronized(splitNameCacheLock) {
            return splitNameCache[codePaths]
                ?: codePaths.map { p -> runCatching { File(p).canonicalPath }.getOrDefault(p) }.let(splitNameCache::get)
                ?: emptyList()
        }
    }

    fun inspect(
        applicationInfo: ApplicationInfo?,
        originalCacheDirectory: File? = null,
        materializeArchiveView: Boolean = false
    ): Result? {
        if (applicationInfo == null) return null
        val basePath = applicationInfo.sourceDir?.takeIf(String::isNotBlank)
            ?: applicationInfo.publicSourceDir?.takeIf(String::isNotBlank)
        val rawSplits = applicationInfo.splitSourceDirs?.takeIf { it.isNotEmpty() }
            ?: applicationInfo.splitPublicSourceDirs.orEmpty()
        val rawSplitNames = applicationInfo.splitNames.orEmpty()
        val splitEntries = rawSplits.mapIndexedNotNull { index, path ->
            path?.takeIf(String::isNotBlank)?.let { it to rawSplitNames.getOrNull(index)?.takeIf(String::isNotBlank) }
        }.sortedBy { (path, _) -> File(path).name }
        val paired = buildList { basePath?.let { add(it to null) }; addAll(splitEntries) }
        val hasNamedSplits = splitEntries.any { it.second != null }
        return inspectCodePathsWithSplitNames(
            paths = paired.map { it.first },
            splitNames = if (hasNamedSplits) paired.map { it.second } else emptyList(),
            originalCacheDirectory = originalCacheDirectory,
            materializeArchiveView = materializeArchiveView
        )
    }

    internal fun inspectCodePaths(
        paths: List<String>,
        originalCacheDirectory: File? = null,
        maximumOriginalBytes: Long = 512L * 1024 * 1024,
        materializeArchiveView: Boolean = false,
        maxArchives: Int = MAX_ARCHIVES
    ): Result? = inspectCodePathsWithSplitNames(
        paths, emptyList(), originalCacheDirectory, maximumOriginalBytes, materializeArchiveView, maxArchives
    )

    internal fun inspectCodePathsWithSplitNames(
        paths: List<String>,
        splitNames: List<String?> = emptyList(),
        originalCacheDirectory: File? = null,
        maximumOriginalBytes: Long = 512L * 1024 * 1024,
        materializeArchiveView: Boolean = false,
        maxArchives: Int = MAX_ARCHIVES
    ): Result? = runCatching {
        require(maxArchives in 1..MAX_ARCHIVES)
        val rawArchives = paths.mapIndexed { index, path ->
            File(path) to splitNames.getOrNull(index)?.takeIf(String::isNotBlank)
        }.distinctBy { (file, _) -> file.canonicalPath }
        if (rawArchives.isEmpty() || rawArchives.size > MAX_RAW_ARCHIVES || rawArchives.any { (file, _) -> !file.isFile }) {
            return@runCatching null
        }
        val archives = rawArchives.filter { (file, splitName) -> !isNonCodeConfigSplit(file, splitName) && hasDexOrPatchCarrier(file) }
        if (archives.isEmpty() || archives.size > maxArchives) return@runCatching null

        val canonicalLines = mutableListOf<String>()
        val codePaths = mutableListOf<String>()
        val resolvedSplitNames = mutableListOf<String?>()
        val recordSplits = splitNames.isNotEmpty()
        var dexCount = 0
        archives.forEach { (outer, splitName) ->
            val resolved = resolveArchiveAndDexEntries(outer, originalCacheDirectory, maximumOriginalBytes, materializeArchiveView)
            if (resolved.dexEntries.isEmpty()) return@forEach
            dexCount += resolved.dexEntries.size
            if (dexCount > MAX_DEX_ENTRIES) return@runCatching null
            val idx = codePaths.size
            codePaths += resolved.archive.canonicalPath
            if (recordSplits) resolvedSplitNames += splitName
            resolved.dexEntries.forEach { canonicalLines += "$idx:$it" }
        }
        if (dexCount == 0) return@runCatching null
        originalCacheDirectory?.let { retainRecentSources(it, codePaths.toSet()) }

        val immutableCodePaths = codePaths.toList()
        val immutableSplitNames = if (recordSplits) resolvedSplitNames.toList() else emptyList()
        if (immutableSplitNames.isNotEmpty()) {
            synchronized(splitNameCacheLock) { splitNameCache[immutableCodePaths] = immutableSplitNames }
        }
        Result("dex-v$FORMAT_VERSION:$dexCount:${sha256Hex(canonicalLines.joinToString("\n"))}", immutableCodePaths, dexCount, immutableSplitNames)
    }.getOrNull()

    private class ResolvedArchive(val archive: File, val dexEntries: List<String>)

    private fun sha256Hex(text: String): String = MessageDigest.getInstance("SHA-256")
        .digest(text.toByteArray(Charsets.UTF_8))
        .joinToString("") { "%02x".format(it.toInt() and 0xff) }

    /** 统一有界流读取/复制与可选 CRC32 校验，避免多处手写 128KB 循环。 */
    private fun streamBounded(
        input: InputStream,
        maxBytes: Long,
        output: OutputStream? = null,
        crc: CRC32? = null,
        buffer: ByteArray = ByteArray(COPY_BUFFER_BYTES)
    ): Long {
        var total = 0L
        while (true) {
            val read = input.read(buffer)
            if (read < 0) break
            total += read
            check(total <= maxBytes)
            crc?.update(buffer, 0, read)
            output?.write(buffer, 0, read)
        }
        return total
    }

    private fun publishAtomicReadOnly(cache: File, prefix: String, target: File, writeAndVerify: (File) -> Unit): File {
        val temporary = File.createTempFile(prefix, ".tmp", cache)
        try {
            writeAndVerify(temporary)
            check(temporary.setReadOnly())
            moveReplacing(temporary, target)
            markVerified(target)
            return target
        } finally { temporary.delete() }
    }

    private fun isNonCodeConfigSplit(file: File, splitName: String?): Boolean {
        if (splitName?.lowercase()?.startsWith("config.") == true) return true
        val name = file.name.lowercase()
        return name.startsWith("split_config.") && name.endsWith(".apk")
    }

    private fun hasDexOrPatchCarrier(file: File): Boolean = ZipFile(file).use { zip ->
        zip.entries().asSequence().any { e ->
            !e.isDirectory && (DEX_ENTRY_PATTERN.matches(e.name) || PATCH_ROOTS.any { e.name == "$it/origin.apk" })
        }
    }

    private fun readDexEntries(zip: ZipFile): List<String> = zip.entries().asSequence()
        .filter { !it.isDirectory && DEX_ENTRY_PATTERN.matches(it.name) }
        .map { "${it.name}:${it.crc}:${it.size}:${it.compressedSize}" }
        .sorted().toList()

    private fun resolveArchiveAndDexEntries(
        outer: File, directory: File?, maximumBytes: Long, materializeView: Boolean
    ): ResolvedArchive = ZipFile(outer).use { zip ->
        val patchEntries = ArrayList<java.util.zip.ZipEntry>(5)
        val outerDexEntries = ArrayList<String>()
        val enumEntries = zip.entries()
        while (enumEntries.hasMoreElements()) {
            val entry = enumEntries.nextElement()
            if (patchEntries.size < 5 && PATCH_ROOTS.any { entry.name == "$it/origin.apk" || entry.name == "$it/config.json" }) {
                patchEntries.add(entry)
            }
            if (!entry.isDirectory && DEX_ENTRY_PATTERN.matches(entry.name)) {
                outerDexEntries.add("${entry.name}:${entry.crc}:${entry.size}:${entry.compressedSize}")
            }
        }
        outerDexEntries.sort()
        if (patchEntries.isEmpty()) {
            if (!materializeView || outerDexEntries.isEmpty()) return@use ResolvedArchive(outer, outerDexEntries)
            return@use ResolvedArchive(snapshotReadableView(outer, outerDexEntries, requireNotNull(directory), maximumBytes), outerDexEntries)
        }
        val root = requireNotNull(PATCH_ROOTS.singleOrNull { r -> patchEntries.any { it.name.startsWith("$r/") } }) { "Ambiguous patched source" }
        val origins = patchEntries.filter { it.name == "$root/origin.apk" }
        val configs = patchEntries.filter { it.name == "$root/config.json" }
        require(origins.size == 1 && configs.size == 1 && !configs.single().isDirectory) { "Incomplete patched source" }
        val origin = origins.single()
        require(!origin.isDirectory && origin.size in 1..maximumBytes && origin.crc >= 0)
        val cache = requireNotNull(directory) { "Patched original source requires a private cache" }
        require(cache.isDirectory || cache.mkdirs())
        val target = File(cache, "origin-${origin.crc}-${origin.size}.apk")

        fun matches(file: File): Boolean = file.isFile && file.length() == origin.size && runCatching {
            val crc = CRC32()
            val total = file.inputStream().buffered().use { streamBounded(it, origin.size, crc = crc) }
            total == origin.size && crc.value == origin.crc
        }.getOrDefault(false)

        val innerArchive = when {
            target.length() == origin.size && isVerified(target) -> target
            matches(target) -> target.also(::markVerified)
            else -> publishAtomicReadOnly(cache, "origin-", target) { tmp ->
                val crc = CRC32()
                val total = zip.getInputStream(origin).buffered().use { input ->
                    tmp.outputStream().buffered().use { output -> streamBounded(input, minOf(origin.size, maximumBytes), output, crc) }
                }
                check(total == origin.size && crc.value == origin.crc)
            }
        }
        ResolvedArchive(innerArchive, ZipFile(innerArchive).use(::readDexEntries))
    }

    private fun snapshotReadableView(outer: File, expected: List<String>, cache: File, maximumBytes: Long): File {
        require(expected.isNotEmpty() && expected.size <= MAX_DEX_ENTRIES)
        require(cache.isDirectory || cache.mkdirs())
        val target = File(cache, "view-${sha256Hex(expected.joinToString("\n"))}.apk")
        fun verifiedView(file: File): Boolean = runCatching {
            ZipFile(file).use { candidate ->
                if (readDexEntries(candidate) != expected) return@use false
                var remaining = maximumBytes
                val buffer = ByteArray(COPY_BUFFER_BYTES)
                candidate.entries().asSequence().filter { DEX_ENTRY_PATTERN.matches(it.name) }.all { entry ->
                    val crc = CRC32()
                    val size = candidate.getInputStream(entry).use { streamBounded(it, minOf(entry.size, remaining), crc = crc, buffer = buffer) }
                    remaining -= size
                    size == entry.size && crc.value == entry.crc
                }
            }
        }.getOrDefault(false)
        if (target.isFile && target.length() in 1..maximumBytes &&
            (isVerified(target) || verifiedView(target).also { if (it) markVerified(target) })) return target
        return publishAtomicReadOnly(cache, "view-", target) { tmp ->
            val total = outer.inputStream().buffered().use { input ->
                tmp.outputStream().buffered().use { output -> streamBounded(input, maximumBytes, output) }
            }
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
            val temporary = File.createTempFile("verified-", ".tmp", source.parentFile)
            try { temporary.writeText(stamp(source)); moveReplacing(temporary, marker(source)) } finally { temporary.delete() }
        }
    }

    private fun moveReplacing(temporary: File, target: File) {
        try {
            Files.move(temporary.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } catch (_: AtomicMoveNotSupportedException) {
            Files.move(temporary.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
    }

    private fun retainRecentSources(cache: File, activePaths: Set<String>) {
        val now = System.currentTimeMillis()
        val canonicalCache = cache.canonicalFile
        activePaths.forEach { path ->
            File(path).takeIf { it.parentFile?.canonicalFile == canonicalCache }?.let { file ->
                marker(file).takeIf(File::isFile)?.setLastModified(now) ?: file.setLastModified(now)
            }
        }
        fun recency(source: File) = maxOf(source.lastModified(), marker(source).lastModified())
        cache.listFiles()?.filter { it.canonicalPath !in activePaths && it.name.matches(SOURCE_NAME) }
            ?.sortedByDescending(::recency)?.drop(1)?.forEach { it.delete(); marker(it).delete() }
        cache.listFiles()?.filter { it.name.endsWith(VERIFIED_SUFFIX) && !File(cache, it.name.removeSuffix(VERIFIED_SUFFIX)).exists() }
            ?.forEach { it.delete() }
    }
}

// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.plugin.sandbox

import com.Bilibili_Innocent_Lab.xposedmodule.plugin.container.BilpPackageBudgets
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.container.BilpPayloadEntry
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.container.BilpPayloadKind
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.container.VerifiedBilpBundle
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.StartupTrace
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.payload.Elf16KbVerifier
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.payload.SecurePayloadStore
import java.io.File
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.util.Collections
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.zip.ZipFile

internal enum class MaterializeStatus {
    READY,
    ABI_UNSUPPORTED,
    HASH_MISMATCH,
    NOT_DECLARED,
    RESTART_REQUIRED,
    FAILED
}

internal data class MaterializeResult(
    val status: MaterializeStatus,
    val capabilityDir: File? = null,
    val nativeSearchDir: File? = null,
    val nativeSearchDirs: List<File> = listOfNotNull(nativeSearchDir),
    val dexFiles: List<File> = emptyList(),
    val assetFiles: Map<String, File> = emptyMap(),
    val extractedEntryCount: Int = 0,
    val extractedBytes: Long = 0L,
    val reusedEntryCount: Int = 0,
    val deduplicatedNativeCount: Int = 0,
    val deduplicatedNativeBytes: Long = 0L,
    val nativeBundleDigest: String? = null,
    val usedIsolatedNativeFallback: Boolean = false,
    val detail: String = ""
)

/**
 * `.bilp v2` 按能力、按 ABI、按实际使用路径惰性物化器：
 * - 未请求/已禁用/能力未启用时不碰磁盘（零目录与零原生解压）；
 * - 首次调用仅从 `ZipFile` 中解压当前 `capabilityId` 且匹配当前 `runtimeAbi` 的条目；
 * - 所有条目通过 `SecurePayloadStore.installVerified` 核验长度、SHA-256 及 `.so` ELF 页对齐并设为只读；
 * - 若同进程内已加载同一 `.so` 的另一哈希版本，立即返回 `RESTART_REQUIRED` 防止同进程混载；
 * - 配置 [sharedNativeStore] 后，原生 `.so` 自动走内容寻址跨插件去重与路径归并。
 */
internal class LazyPayloadMaterializer @JvmOverloads constructor(
    private val rootDir: File,
    private val loadedNativeRegistry: ConcurrentHashMap<String, String> = PROCESS_LOADED_NATIVES,
    private val sharedNativeStore: SharedNativeLibraryStore? = null
) {
    private val rootKey: String by lazy(LazyThreadSafetyMode.PUBLICATION) {
        runCatching { rootDir.canonicalPath }.getOrElse { rootDir.absolutePath }
    }

    fun markNativeLoaded(
        pluginId: String,
        capabilityId: String,
        soName: String,
        sha256: String
    ) {
        markNativeLoaded(
            pluginId = pluginId,
            capabilityId = capabilityId,
            runtimeAbi = null,
            soName = soName,
            sha256 = sha256,
            sharedRuntimeGroupKey = null
        )
    }

    fun markNativeLoaded(
        pluginId: String,
        capabilityId: String,
        runtimeAbi: String?,
        soName: String,
        sha256: String,
        sharedRuntimeGroupKey: String? = null
    ) {
        val normalized = sha256.lowercase(Locale.ROOT)
        loadedNativeRegistry[nativeRegistryKey(pluginId, capabilityId, soName)] = normalized
        sharedNativeStore?.markNativeLoaded(
            pluginId = pluginId,
            capabilityId = capabilityId,
            abi = runtimeAbi,
            soName = soName,
            sha256 = normalized,
            sharedRuntimeGroupKey = sharedRuntimeGroupKey
        )
    }

    @JvmOverloads
    fun prepareCapability(
        packageFile: File,
        bundle: VerifiedBilpBundle,
        capabilityId: String,
        runtimeAbi: String?,
        enforcePosixPermissions: Boolean = true,
        sharedRuntimeGroupKey: String? = null,
        requireSingleNativeDir: Boolean = true
    ): MaterializeResult = StartupTrace.measure("plugin.prewarm.payload") {
        prepareDeclaredCapability(
            packageFile, bundle, capabilityId, runtimeAbi, enforcePosixPermissions, sharedRuntimeGroupKey,
            requireSingleNativeDir
        ).also { result ->
            when (result.status) {
                MaterializeStatus.HASH_MISMATCH -> StartupTrace.mark("plugin.risk.payload_integrity")
                MaterializeStatus.NOT_DECLARED -> StartupTrace.mark("plugin.risk.capability_missing")
                else -> Unit
            }
        }
    }

    private fun prepareDeclaredCapability(
        packageFile: File,
        bundle: VerifiedBilpBundle,
        capabilityId: String,
        runtimeAbi: String?,
        enforcePosixPermissions: Boolean,
        sharedRuntimeGroupKey: String?,
        requireSingleNativeDir: Boolean
    ): MaterializeResult {
        if (!SecurePayloadStore.isSafeRegularFile(packageFile)) {
            return MaterializeResult(
                status = MaterializeStatus.FAILED,
                detail = "package_file_unavailable"
            )
        }
        val payloadIndex = bundle.payloadIndex ?: return MaterializeResult(
            status = MaterializeStatus.NOT_DECLARED,
            detail = "missing_payload_index"
        )
        val capAllEntries = payloadIndex.entries.filter { it.capabilityId == capabilityId }
        if (capAllEntries.isEmpty()) {
            return MaterializeResult(
                status = MaterializeStatus.NOT_DECLARED,
                detail = "capability_not_in_payload_index:$capabilityId"
            )
        }

        val normalizedAbi = runtimeAbi?.trim()?.takeIf { it.isNotEmpty() }
        val requiresAbi = payloadIndex.hasNativeEntriesFor(capabilityId) ||
            capAllEntries.any { it.abi != null }
        if (requiresAbi && (normalizedAbi == null || normalizedAbi !in SUPPORTED_ABIS)) {
            return MaterializeResult(
                status = MaterializeStatus.ABI_UNSUPPORTED,
                detail = "unsupported_abi:$normalizedAbi"
            )
        }

        val matchingEntries = payloadIndex.entriesFor(capabilityId, normalizedAbi)
        if (matchingEntries.isEmpty()) {
            return MaterializeResult(
                status = MaterializeStatus.ABI_UNSUPPORTED,
                detail = "no_entries_for_abi:$normalizedAbi"
            )
        }
        if (payloadIndex.hasNativeEntriesFor(capabilityId) &&
            matchingEntries.none { it.kind == BilpPayloadKind.NATIVE_LIB }
        ) {
            return MaterializeResult(
                status = MaterializeStatus.ABI_UNSUPPORTED,
                detail = "missing_native_entries_for_abi:$normalizedAbi"
            )
        }

        val pluginId = bundle.manifest.id
        for (entry in matchingEntries) {
            if (entry.kind != BilpPayloadKind.NATIVE_LIB) continue
            val fileName = entry.path.substringAfterLast('/')
            val loadedHash = loadedNativeRegistry[nativeRegistryKey(pluginId, capabilityId, fileName)]
            if (loadedHash != null && loadedHash != entry.sha256.lowercase(Locale.ROOT)) {
                return MaterializeResult(
                    status = MaterializeStatus.RESTART_REQUIRED,
                    detail = "loaded_native_hash_conflict:$fileName"
                )
            }
            if (sharedNativeStore != null && normalizedAbi != null) {
                val conflict = sharedNativeStore.checkProcessConflict(normalizedAbi, fileName, entry.sha256)
                if (conflict != null) {
                    return MaterializeResult(
                        status = MaterializeStatus.RESTART_REQUIRED,
                        detail = "loaded_native_hash_conflict:$fileName"
                    )
                }
            }
        }

        val nativeEntries = matchingEntries.filter { it.kind == BilpPayloadKind.NATIVE_LIB }
        val nonNativeEntries = if (sharedNativeStore != null) {
            matchingEntries.filter { it.kind != BilpPayloadKind.NATIVE_LIB }
        } else {
            matchingEntries
        }

        val zipSession = LazyZipSession(packageFile)
        return try {
            var sharedNativeResult: SharedNativeMaterializeResult? = null
            if (sharedNativeStore != null && nativeEntries.isNotEmpty()) {
                val sources = nativeEntries.map { entry ->
                    val soName = entry.path.substringAfterLast('/')
                    NativeLibrarySource(
                        soName = soName,
                        expectedSize = entry.size,
                        expectedSha256 = entry.sha256,
                        openStream = {
                            val zip = zipSession.open()
                            val ze = zip.getEntry(entry.path)
                                ?: throw MissingPayloadZipEntryException(entry.path)
                            BoundedZipStream(zip.getInputStream(ze), entry.size)
                        },
                        validateStagedElf = { staged -> validateStagedNativeElf(staged, entry, normalizedAbi!!) }
                    )
                }
                val nativeRes = try {
                    sharedNativeStore.prepareNativeBundle(
                        pluginId = pluginId,
                        capabilityId = capabilityId,
                        abi = normalizedAbi!!,
                        sources = sources,
                        sharedRuntimeGroupKey = sharedRuntimeGroupKey,
                        requireSingleDir = requireSingleNativeDir,
                        enforcePosixPermissions = enforcePosixPermissions
                    )
                } catch (missing: MissingPayloadZipEntryException) {
                    return MaterializeResult(
                        status = MaterializeStatus.HASH_MISMATCH,
                        detail = "missing_zip_entry:${missing.entryPath}"
                    )
                } catch (_: Throwable) {
                    return MaterializeResult(
                        status = MaterializeStatus.FAILED,
                        detail = "package_open_failed"
                    )
                }
                if (nativeRes.status != MaterializeStatus.READY) {
                    return MaterializeResult(
                        status = nativeRes.status,
                        detail = nativeRes.detail
                    )
                }
                sharedNativeResult = nativeRes
            }

            val safePlugin = sanitizeSegment(pluginId)
            val safeCap = sanitizeSegment(capabilityId)
            val pkgShort = bundle.packageSha256.take(16).ifEmpty { "0" }
            val abiSegment = normalizedAbi?.takeIf { it in SUPPORTED_ABIS } ?: "common"
            val relativeCapDir = "$safePlugin/v${bundle.manifest.versionCode}-$pkgShort/$safeCap/$abiSegment"
            val capDir = SecurePayloadStore.prepareDirectory(
                root = rootDir,
                relativePath = relativeCapDir,
                mode = SecurePayloadStore.MODE_DIR_PRIVATE,
                enforcePermissions = enforcePosixPermissions
            ).getOrElse { err ->
                return MaterializeResult(
                    status = MaterializeStatus.FAILED,
                    detail = "cap_dir_prepare_failed:${err.javaClass.simpleName}"
                )
            }

            val needsLocalNativeDir = sharedNativeStore == null && nativeEntries.isNotEmpty()
            val localNativeDir = if (needsLocalNativeDir) {
                SecurePayloadStore.prepareDirectory(
                    root = capDir,
                    relativePath = "lib",
                    mode = SecurePayloadStore.MODE_DIR_PRIVATE,
                    enforcePermissions = enforcePosixPermissions
                ).getOrElse { err ->
                    return MaterializeResult(
                        status = MaterializeStatus.FAILED,
                        detail = "native_dir_prepare_failed:${err.javaClass.simpleName}"
                    )
                }
            } else {
                null
            }
            val dexDir = if (nonNativeEntries.any { it.kind == BilpPayloadKind.DEX }) {
                SecurePayloadStore.prepareDirectory(
                    root = capDir,
                    relativePath = "dex",
                    mode = SecurePayloadStore.MODE_DIR_PRIVATE,
                    enforcePermissions = enforcePosixPermissions
                ).getOrElse { err ->
                    return MaterializeResult(
                        status = MaterializeStatus.FAILED,
                        detail = "dex_dir_prepare_failed:${err.javaClass.simpleName}"
                    )
                }
            } else {
                null
            }
            val assetsDir = if (nonNativeEntries.any { it.kind == BilpPayloadKind.MODEL_ASSET || it.kind == BilpPayloadKind.RESOURCE }) {
                SecurePayloadStore.prepareDirectory(
                    root = capDir,
                    relativePath = "assets",
                    mode = SecurePayloadStore.MODE_DIR_PRIVATE,
                    enforcePermissions = enforcePosixPermissions
                ).getOrElse { err ->
                    return MaterializeResult(
                        status = MaterializeStatus.FAILED,
                        detail = "assets_dir_prepare_failed:${err.javaClass.simpleName}"
                    )
                }
            } else {
                null
            }

            val dexFiles = ArrayList<File>()
            val assetFiles = LinkedHashMap<String, File>()
            val missingEntries = ArrayList<Pair<BilpPayloadEntry, Pair<File, String>>>()
            var reusedCount = sharedNativeResult?.reusedCount ?: 0

            for (entry in nonNativeEntries) {
                val subRelative = entry.path.removePrefix("payloads/$capabilityId/")
                val (targetParent, targetName) = when (entry.kind) {
                    BilpPayloadKind.NATIVE_LIB -> localNativeDir!! to entry.path.substringAfterLast('/')
                    BilpPayloadKind.DEX -> dexDir!! to flattenRelativeName(subRelative)
                    BilpPayloadKind.MODEL_ASSET, BilpPayloadKind.RESOURCE ->
                        assetsDir!! to stripScopePrefix(subRelative, entry.abi)
                }
                val candidateFile = File(targetParent, targetName)
                if (SecurePayloadStore.verifyFile(candidateFile, entry.size, entry.sha256)) {
                    if (enforcePosixPermissions) {
                        runCatching {
                            SecurePayloadStore.enforcePosixMode(
                                candidateFile.toPath(),
                                SecurePayloadStore.MODE_FILE_READONLY
                            )
                        }
                    }
                    reusedCount++
                    when (entry.kind) {
                        BilpPayloadKind.DEX -> dexFiles += candidateFile
                        BilpPayloadKind.MODEL_ASSET, BilpPayloadKind.RESOURCE ->
                            assetFiles[targetName] = candidateFile
                        BilpPayloadKind.NATIVE_LIB -> Unit
                    }
                } else {
                    missingEntries += entry to (targetParent to targetName)
                }
            }

            var extractedCount = sharedNativeResult?.extractedCount ?: 0
            var extractedBytes = sharedNativeResult?.extractedBytes ?: 0L
            if (missingEntries.isNotEmpty()) {
                try {
                    val zip = zipSession.open()
                    for ((entry, targetPair) in missingEntries) {
                        val zipEntry = zip.getEntry(entry.path)
                            ?: return MaterializeResult(
                                status = MaterializeStatus.HASH_MISMATCH,
                                detail = "missing_zip_entry:${entry.path}"
                            )
                        val (targetParent, targetName) = targetPair
                        val installed = SecurePayloadStore.installVerified(
                            directory = targetParent,
                            targetFileName = targetName,
                            expectedSize = entry.size,
                            expectedSha256 = entry.sha256,
                            input = { BoundedZipStream(zip.getInputStream(zipEntry), entry.size) },
                            enforcePermissions = enforcePosixPermissions,
                            fileMode = SecurePayloadStore.MODE_FILE_READONLY,
                            validateStagedFile = if (entry.kind == BilpPayloadKind.NATIVE_LIB) {
                                { staged -> validateStagedNativeElf(staged, entry, normalizedAbi!!) }
                            } else {
                                null
                            }
                        ).getOrElse {
                            return MaterializeResult(
                                status = MaterializeStatus.HASH_MISMATCH,
                                detail = "install_verify_failed:${entry.path}"
                            )
                        }
                        extractedCount++
                        extractedBytes += entry.size
                        when (entry.kind) {
                            BilpPayloadKind.DEX -> dexFiles += installed
                            BilpPayloadKind.MODEL_ASSET, BilpPayloadKind.RESOURCE ->
                                assetFiles[targetName] = installed
                            BilpPayloadKind.NATIVE_LIB -> Unit
                        }
                    }
                } catch (_: Throwable) {
                    return MaterializeResult(
                        status = MaterializeStatus.FAILED,
                        detail = "package_open_failed"
                    )
                }
            }

            val resolvedPrimaryNative = sharedNativeResult?.primaryDir ?: localNativeDir
            val resolvedNativeDirs = sharedNativeResult?.searchDirs ?: listOfNotNull(localNativeDir)
            MaterializeResult(
                status = MaterializeStatus.READY,
                capabilityDir = capDir,
                nativeSearchDir = resolvedPrimaryNative,
                nativeSearchDirs = resolvedNativeDirs,
                dexFiles = Collections.unmodifiableList(dexFiles.sortedBy { it.name }),
                assetFiles = Collections.unmodifiableMap(assetFiles),
                extractedEntryCount = extractedCount,
                extractedBytes = extractedBytes,
                reusedEntryCount = reusedCount,
                deduplicatedNativeCount = sharedNativeResult?.deduplicatedCount ?: 0,
                deduplicatedNativeBytes = sharedNativeResult?.deduplicatedBytes ?: 0L,
                nativeBundleDigest = sharedNativeResult?.bundleDigest,
                usedIsolatedNativeFallback = sharedNativeResult?.usedIsolatedFallback ?: false
            )
        } finally {
            zipSession.close()
        }
    }

    private fun validateStagedNativeElf(stagedPath: Path, entry: BilpPayloadEntry, abi: String) {
        val file = stagedPath.toFile()
        val head20 = ByteArray(20)
        Files.newInputStream(stagedPath, NOFOLLOW_LINKS).use { input ->
            var offset = 0
            while (offset < head20.size) {
                val n = input.read(head20, offset, head20.size - offset)
                if (n < 0) break
                offset += n
            }
            require(offset == 20) { "Truncated ELF header for ${entry.path}" }
        }
        require(
            head20[0] == 0x7F.toByte() &&
                head20[1] == 'E'.code.toByte() &&
                head20[2] == 'L'.code.toByte() &&
                head20[3] == 'F'.code.toByte() &&
                head20[5].toInt() == 1
        ) { "Invalid ELF magic or endianness for ${entry.path}" }

        val eiClass = head20[4].toInt() and 0xFF
        val eMachine = (head20[18].toInt() and 0xFF) or ((head20[19].toInt() and 0xFF) shl 8)
        when (abi) {
            "arm64-v8a" -> {
                require(eiClass == 2 && eMachine == 183) {
                    "ELF64 AArch64 mismatch for ${entry.path}"
                }
                Elf16KbVerifier.verifyElf64FilePageAlignment(file, entry.path, BilpPackageBudgets.MAX_NATIVE_ENTRY_BYTES)
                    .getOrThrow()
            }
            "armeabi-v7a" -> {
                require(eiClass == 1 && eMachine == 40) {
                    "ELF32 ARM mismatch for ${entry.path}"
                }
                Elf16KbVerifier.verifyElf32FilePageAlignment(file, entry.path, BilpPackageBudgets.MAX_NATIVE_ENTRY_BYTES)
                    .getOrThrow()
            }
            else -> error("Unsupported ABI: $abi")
        }
    }

    private fun nativeRegistryKey(pluginId: String, capabilityId: String, soName: String): String =
        "$rootKey::$pluginId::$capabilityId::$soName"

    private fun stripScopePrefix(subRelative: String, abi: String?): String {
        val stripped = when {
            abi != null && subRelative.startsWith("$abi/") -> subRelative.removePrefix("$abi/")
            abi == null && subRelative.startsWith("common/") -> subRelative.removePrefix("common/")
            else -> subRelative
        }
        return flattenRelativeName(stripped)
    }

    private fun flattenRelativeName(relative: String): String =
        relative.replace('/', '_').replace('\\', '_')
            .trim('.')
            .ifEmpty { "entry" }

    private fun sanitizeSegment(raw: String): String =
        raw.replace(Regex("[^a-zA-Z0-9._-]"), "_").trim('.').ifEmpty { "item" }

    private class MissingPayloadZipEntryException(val entryPath: String) :
        RuntimeException("Missing zip entry: $entryPath")

    private class LazyZipSession(private val file: File) : AutoCloseable {
        private var opened: ZipFile? = null

        fun open(): ZipFile {
            opened?.let { return it }
            return ZipFile(file).also { opened = it }
        }

        override fun close() {
            val z = opened ?: return
            opened = null
            runCatching { z.close() }
        }
    }

    private class BoundedZipStream(
        private val delegate: InputStream,
        private val maxBytes: Long
    ) : InputStream() {
        private var readTotal = 0L

        override fun read(): Int {
            if (readTotal >= maxBytes) return -1
            val b = delegate.read()
            if (b >= 0) readTotal++
            return b
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (len == 0) return 0
            val remaining = maxBytes - readTotal
            if (remaining <= 0L) return -1
            val boundedLen = minOf(len.toLong(), remaining).toInt()
            val n = delegate.read(b, off, boundedLen)
            if (n > 0) readTotal += n.toLong()
            return n
        }

        override fun close() {
            delegate.close()
        }
    }

    companion object {
        private val SUPPORTED_ABIS = setOf("arm64-v8a", "armeabi-v7a")
        private val PROCESS_LOADED_NATIVES = ConcurrentHashMap<String, String>()
    }
}

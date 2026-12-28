// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.Bilibili_Innocent_Lab.xposedmodule.plugin.sandbox

import com.Bilibili_Innocent_Lab.xposedmodule.runtime.payload.PayloadVerifyException
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.payload.SecurePayloadStore
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.nio.channels.FileChannel
import java.nio.channels.FileLock
import java.nio.channels.OverlappingFileLockException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.nio.file.StandardOpenOption.CREATE
import java.nio.file.StandardOpenOption.WRITE
import java.util.Collections
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

internal class NativeLibrarySource(
    val soName: String,
    val expectedSize: Long,
    val expectedSha256: String,
    val openStream: () -> InputStream,
    val validateStagedElf: (Path) -> Unit = {}
)

internal data class LoadedNativeRecord(
    val abi: String?,
    val soName: String,
    val sha256: String,
    val ownerPluginId: String,
    val ownerCapabilityId: String?,
    val sharedRuntimeGroupKey: String? = null
)

internal data class NativeLibraryConflict(
    val existing: LoadedNativeRecord,
    val requestedSha256: String
)

internal data class SharedNativeMaterializeResult(
    val status: MaterializeStatus,
    val primaryDir: File? = null,
    val searchDirs: List<File> = emptyList(),
    val bundleDigest: String? = null,
    val extractedCount: Int = 0,
    val extractedBytes: Long = 0L,
    val reusedCount: Int = 0,
    val deduplicatedCount: Int = 0,
    val deduplicatedBytes: Long = 0L,
    val usedIsolatedFallback: Boolean = false,
    val detail: String = ""
)

/**
 * 内容寻址跨插件共享原生库存储与同进程加载冲突守卫：
 * - 完全相同的 `.so` 集合（如 `audio-ort` 与 `comment-classifier` 同携 `{libonnxruntime.so, libonnxruntime4j_jni.so}`）
 *   自动复用同一规范目录 `bundles/<abi>/<bundleDigest>/`，零重复解压、零重复占用；
 * - 部分重叠且支持多搜索路径 (`requireSingleDir == false`) 时，先拆分归并共享运行时家族目录
 *   (`bundles/<abi>/<familyDigest>/`) 再拼接其余单库内容目录 (`blobs/<abi>/<sha256>/`)；
 * - 严格惰性：构造阶段不创建任何磁盘目录，所有落盘均经 [SecurePayloadStore] 验证长度、SHA-256、ELF 对齐与只读权限，
 *   绝不创建符号链接；
 * - 同进程内若已加载同一 `(abi, soName)` 的另一 SHA-256，立即 fail-closed 拦截以防混载；
 * - 若同一未声明共享 ClassLoader 协议的旧版 `.bilp` 在同进程中二次请求已由其他孤立 ClassLoader 加载的 `.so`，
 *   自动转入 `isolated/` 避免 ART `Shared library already opened by ClassLoader` 异常。
 */
internal class SharedNativeLibraryStore(
    private val storeRoot: File,
    private val loadedNativeRegistry: ConcurrentHashMap<String, LoadedNativeRecord> = PROCESS_LOADED_NATIVES
) {
    private val storeRootKey: String by lazy(LazyThreadSafetyMode.PUBLICATION) {
        runCatching { storeRoot.canonicalPath }.getOrElse { storeRoot.absolutePath }
    }

    fun checkProcessConflict(
        abi: String,
        soName: String,
        expectedSha256: String
    ): NativeLibraryConflict? {
        val normalizedHash = expectedSha256.lowercase(Locale.ROOT)
        val exact = loadedNativeRegistry[exactRegistryKey(abi, soName)]
        if (exact != null && exact.sha256 != normalizedHash) {
            return NativeLibraryConflict(exact, normalizedHash)
        }
        val wildcard = loadedNativeRegistry[wildcardRegistryKey(soName)]
        if (wildcard != null && wildcard.sha256 != normalizedHash) {
            return NativeLibraryConflict(wildcard, normalizedHash)
        }
        return null
    }

    fun needsIsolatedCopyForSameProcess(
        pluginId: String,
        capabilityId: String?,
        abi: String,
        libs: List<Pair<String, String>>,
        sharedRuntimeGroupKey: String?
    ): Boolean {
        for ((soName, expectedSha) in libs) {
            val normalizedHash = expectedSha.lowercase(Locale.ROOT)
            val existing = loadedNativeRegistry[exactRegistryKey(abi, soName)]
                ?: loadedNativeRegistry[wildcardRegistryKey(soName)]
                ?: continue
            if (existing.sha256 != normalizedHash) continue
            val sameOwner = existing.ownerPluginId == pluginId &&
                (capabilityId == null || existing.ownerCapabilityId == null || existing.ownerCapabilityId == capabilityId)
            if (sameOwner) continue
            val sameSharedGroup = sharedRuntimeGroupKey != null &&
                existing.sharedRuntimeGroupKey != null &&
                existing.sharedRuntimeGroupKey == sharedRuntimeGroupKey
            if (!sameSharedGroup) {
                return true
            }
        }
        return false
    }

    fun markNativeLoaded(
        pluginId: String,
        capabilityId: String?,
        abi: String?,
        soName: String,
        sha256: String,
        sharedRuntimeGroupKey: String? = null
    ) {
        val normalizedAbi = abi?.trim()?.takeIf { it.isNotEmpty() }
        val normalizedHash = sha256.lowercase(Locale.ROOT)
        val record = LoadedNativeRecord(
            abi = normalizedAbi,
            soName = soName,
            sha256 = normalizedHash,
            ownerPluginId = pluginId,
            ownerCapabilityId = capabilityId,
            sharedRuntimeGroupKey = sharedRuntimeGroupKey
        )
        if (normalizedAbi != null) {
            loadedNativeRegistry.putIfAbsent(exactRegistryKey(normalizedAbi, soName), record)
        } else {
            loadedNativeRegistry.putIfAbsent(wildcardRegistryKey(soName), record)
        }
    }

    fun prepareNativeBundle(
        pluginId: String,
        capabilityId: String?,
        abi: String,
        sources: List<NativeLibrarySource>,
        sharedRuntimeGroupKey: String? = null,
        requireSingleDir: Boolean = true,
        enforcePosixPermissions: Boolean = true
    ): SharedNativeMaterializeResult {
        if (sources.isEmpty()) {
            return SharedNativeMaterializeResult(
                status = MaterializeStatus.NOT_DECLARED,
                detail = "empty_native_sources"
            )
        }
        val normalizedAbi = abi.trim()
        if (normalizedAbi !in SUPPORTED_ABIS) {
            return SharedNativeMaterializeResult(
                status = MaterializeStatus.ABI_UNSUPPORTED,
                detail = "unsupported_abi:$normalizedAbi"
            )
        }

        val sortedSources = sources.sortedBy { it.soName }
        for (src in sortedSources) {
            val conflict = checkProcessConflict(normalizedAbi, src.soName, src.expectedSha256)
            if (conflict != null) {
                return SharedNativeMaterializeResult(
                    status = MaterializeStatus.RESTART_REQUIRED,
                    detail = "native_version_conflict:${src.soName}:loaded=${conflict.existing.sha256}:requested=${conflict.requestedSha256}"
                )
            }
        }

        val libDigests = sortedSources.map { it.soName to it.expectedSha256.lowercase(Locale.ROOT) }
        val bundleDigest = SharedRuntimeFamilyRegistry.computeBundleDigest(libDigests)
        val ownerTag = ownerKey(pluginId, capabilityId)
        val isolateSameProcess = needsIsolatedCopyForSameProcess(
            pluginId = pluginId,
            capabilityId = capabilityId,
            abi = normalizedAbi,
            libs = libDigests,
            sharedRuntimeGroupKey = sharedRuntimeGroupKey
        )

        if (isolateSameProcess) {
            val safePlugin = sanitizeSegment(pluginId)
            val safeCap = capabilityId?.let { sanitizeSegment(it) } ?: "default"
            val isolatedDir = prepareDir("isolated/$safePlugin/$safeCap/$normalizedAbi/$bundleDigest", enforcePosixPermissions)
                ?: return SharedNativeMaterializeResult(
                    status = MaterializeStatus.FAILED,
                    detail = "isolated_dir_prepare_failed"
                )
            val step = when (
                val outcome = installIntoDirectory(
                    targetDir = isolatedDir,
                    abi = normalizedAbi,
                    sources = sortedSources,
                    ownerTag = ownerTag,
                    pruneExtraFiles = true,
                    allowHardLinkFromVerifiedPool = false,
                    enforcePosixPermissions = enforcePosixPermissions
                )
            ) {
                is InstallStepOutcome.Ready -> outcome.stats
                is InstallStepOutcome.Failed -> return SharedNativeMaterializeResult(
                    status = outcome.status,
                    detail = "isolated_${outcome.detail}"
                )
            }
            return SharedNativeMaterializeResult(
                status = MaterializeStatus.READY,
                primaryDir = isolatedDir.canonicalFile,
                searchDirs = listOf(isolatedDir.canonicalFile),
                bundleDigest = bundleDigest,
                extractedCount = step.extractedCount,
                extractedBytes = step.extractedBytes,
                reusedCount = step.reusedCount,
                deduplicatedCount = 0,
                deduplicatedBytes = 0L,
                usedIsolatedFallback = true
            )
        }

        if (requireSingleDir) {
            return prepareSingleBundleDirectory(
                abi = normalizedAbi,
                bundleDigest = bundleDigest,
                sources = sortedSources,
                ownerTag = ownerTag,
                enforcePosixPermissions = enforcePosixPermissions
            )
        }

        // 多路径模式：完全命中单一共享家族或只有 1 个库且存在多库复用时优先规范目录，否则按共享家族 + 单库 blob 拆分归并
        val matchedFamilies = SharedRuntimeFamilyRegistry.matchingFamilies(sortedSources.map { it.soName })
        if (matchedFamilies.size == 1 &&
            matchedFamilies.first().let { fam ->
                sortedSources.all { it.soName in fam.requiredLibraries || it.soName in fam.optionalLibraries }
            }
        ) {
            return prepareSingleBundleDirectory(
                abi = normalizedAbi,
                bundleDigest = bundleDigest,
                sources = sortedSources,
                ownerTag = ownerTag,
                enforcePosixPermissions = enforcePosixPermissions
            )
        }

        val searchDirs = LinkedHashSet<File>()
        var totalExtractedCount = 0
        var totalExtractedBytes = 0L
        var totalReusedCount = 0
        var totalDedupCount = 0
        var totalDedupBytes = 0L
        val claimedLibs = HashSet<String>()

        for (family in matchedFamilies) {
            val familySources = sortedSources.filter {
                (it.soName in family.requiredLibraries || it.soName in family.optionalLibraries) &&
                    it.soName !in claimedLibs
            }
            if (familySources.isEmpty()) continue
            val famDigest = SharedRuntimeFamilyRegistry.computeBundleDigest(
                familySources.map { it.soName to it.expectedSha256 }
            )
            val famRes = prepareSingleBundleDirectory(
                abi = normalizedAbi,
                bundleDigest = famDigest,
                sources = familySources,
                ownerTag = ownerTag,
                enforcePosixPermissions = enforcePosixPermissions
            )
            if (famRes.status != MaterializeStatus.READY) {
                return famRes.copy(bundleDigest = bundleDigest)
            }
            famRes.primaryDir?.let { searchDirs += it }
            totalExtractedCount += famRes.extractedCount
            totalExtractedBytes += famRes.extractedBytes
            totalReusedCount += famRes.reusedCount
            totalDedupCount += famRes.deduplicatedCount
            totalDedupBytes += famRes.deduplicatedBytes
            familySources.forEach { claimedLibs += it.soName }
        }

        for (src in sortedSources) {
            if (src.soName in claimedLibs) continue
            val shaLower = src.expectedSha256.lowercase(Locale.ROOT)
            val blobDir = prepareDir("blobs/$normalizedAbi/$shaLower", enforcePosixPermissions)
                ?: return SharedNativeMaterializeResult(
                    status = MaterializeStatus.FAILED,
                    detail = "blob_dir_prepare_failed:${src.soName}"
                )
            val step = when (
                val outcome = installIntoDirectory(
                    targetDir = blobDir,
                    abi = normalizedAbi,
                    sources = listOf(src),
                    ownerTag = ownerTag,
                    pruneExtraFiles = true,
                    allowHardLinkFromVerifiedPool = true,
                    enforcePosixPermissions = enforcePosixPermissions
                )
            ) {
                is InstallStepOutcome.Ready -> outcome.stats
                is InstallStepOutcome.Failed -> return SharedNativeMaterializeResult(
                    status = outcome.status,
                    detail = "blob_${outcome.detail}"
                )
            }
            searchDirs += blobDir.canonicalFile
            totalExtractedCount += step.extractedCount
            totalExtractedBytes += step.extractedBytes
            totalReusedCount += step.reusedCount
            totalDedupCount += step.deduplicatedCount
            totalDedupBytes += step.deduplicatedBytes
        }

        val orderedDirs = searchDirs.toList()
        return SharedNativeMaterializeResult(
            status = MaterializeStatus.READY,
            primaryDir = orderedDirs.firstOrNull(),
            searchDirs = Collections.unmodifiableList(orderedDirs),
            bundleDigest = bundleDigest,
            extractedCount = totalExtractedCount,
            extractedBytes = totalExtractedBytes,
            reusedCount = totalReusedCount,
            deduplicatedCount = totalDedupCount,
            deduplicatedBytes = totalDedupBytes,
            usedIsolatedFallback = false
        )
    }

    fun pruneUnused(
        retainedBundleDigestsByAbi: Map<String, Set<String>>,
        retainedBlobSha256sByAbi: Map<String, Set<String>>,
        clearAllWhenEmpty: Boolean = false
    ) {
        if (!SecurePayloadStore.isSafeDirectory(storeRoot)) return
        if (clearAllWhenEmpty &&
            retainedBundleDigestsByAbi.isEmpty() &&
            retainedBlobSha256sByAbi.isEmpty()
        ) {
            deleteSubtreeSafely(File(storeRoot, "bundles"), expectedParent = storeRoot)
            deleteSubtreeSafely(File(storeRoot, "blobs"), expectedParent = storeRoot)
            deleteSubtreeSafely(File(storeRoot, "isolated"), expectedParent = storeRoot)
            return
        }
        pruneScopedSubdirs(
            parentName = "bundles",
            retainedByAbi = retainedBundleDigestsByAbi
        )
        pruneScopedSubdirs(
            parentName = "blobs",
            retainedByAbi = retainedBlobSha256sByAbi
        )
        deleteSubtreeSafely(File(storeRoot, "isolated"), expectedParent = storeRoot)
    }

    private fun prepareSingleBundleDirectory(
        abi: String,
        bundleDigest: String,
        sources: List<NativeLibrarySource>,
        ownerTag: String,
        enforcePosixPermissions: Boolean
    ): SharedNativeMaterializeResult {
        val bundleDir = prepareDir("bundles/$abi/$bundleDigest", enforcePosixPermissions)
            ?: return SharedNativeMaterializeResult(
                status = MaterializeStatus.FAILED,
                detail = "bundle_dir_prepare_failed"
            )
        val step = when (
            val outcome = installIntoDirectory(
                targetDir = bundleDir,
                abi = abi,
                sources = sources,
                ownerTag = ownerTag,
                pruneExtraFiles = true,
                allowHardLinkFromVerifiedPool = true,
                enforcePosixPermissions = enforcePosixPermissions
            )
        ) {
            is InstallStepOutcome.Ready -> outcome.stats
            is InstallStepOutcome.Failed -> return SharedNativeMaterializeResult(
                status = outcome.status,
                detail = "bundle_${outcome.detail}"
            )
        }
        val canonicalDir = bundleDir.canonicalFile
        return SharedNativeMaterializeResult(
            status = MaterializeStatus.READY,
            primaryDir = canonicalDir,
            searchDirs = listOf(canonicalDir),
            bundleDigest = bundleDigest,
            extractedCount = step.extractedCount,
            extractedBytes = step.extractedBytes,
            reusedCount = step.reusedCount,
            deduplicatedCount = step.deduplicatedCount,
            deduplicatedBytes = step.deduplicatedBytes,
            usedIsolatedFallback = false
        )
    }

    private data class InstallStepStats(
        val extractedCount: Int,
        val extractedBytes: Long,
        val reusedCount: Int,
        val deduplicatedCount: Int,
        val deduplicatedBytes: Long
    )

    private sealed class InstallStepOutcome {
        data class Ready(val stats: InstallStepStats) : InstallStepOutcome()
        data class Failed(val status: MaterializeStatus, val detail: String) : InstallStepOutcome()
    }

    private fun installIntoDirectory(
        targetDir: File,
        abi: String,
        sources: List<NativeLibrarySource>,
        ownerTag: String,
        pruneExtraFiles: Boolean,
        allowHardLinkFromVerifiedPool: Boolean,
        enforcePosixPermissions: Boolean
    ): InstallStepOutcome {
        val canonicalTarget = runCatching { targetDir.canonicalFile }.getOrElse { targetDir }
        val dirKey = canonicalTarget.absolutePath
        val lock = DIR_LOCKS.computeIfAbsent(dirKey) { ReentrantLock() }
        return lock.withLock {
            if (!SecurePayloadStore.isSafeDirectory(targetDir)) {
                return@withLock InstallStepOutcome.Failed(MaterializeStatus.FAILED, "unsafe_target_dir")
            }
            val expectedDirPath = runCatching { targetDir.canonicalFile.toPath() }.getOrNull()
                ?: return@withLock InstallStepOutcome.Failed(MaterializeStatus.FAILED, "target_dir_canonical_failed")
            val lockFile = File(targetDir, DIR_LOCK_FILE_NAME)
            val lockPath = lockFile.toPath()
            if (Files.isSymbolicLink(lockPath)) {
                return@withLock InstallStepOutcome.Failed(MaterializeStatus.FAILED, "unsafe_lock_symlink")
            }
            var fileChannel: FileChannel? = null
            var fileLock: FileLock? = null
            try {
                val canonicalLockParent = runCatching { lockFile.canonicalFile.toPath().parent }.getOrNull()
                if (canonicalLockParent == null || canonicalLockParent != expectedDirPath) {
                    return@withLock InstallStepOutcome.Failed(MaterializeStatus.FAILED, "unsafe_lock_parent")
                }
                try {
                    fileChannel = FileChannel.open(lockPath, CREATE, WRITE)
                    fileLock = fileChannel.lock()
                } catch (_: OverlappingFileLockException) {
                    // 同进程已由 DIR_LOCKS 串行化；同一进程内重复持有通道锁时安全降级继续。
                    runCatching { fileChannel?.close() }
                    fileChannel = null
                    fileLock = null
                } catch (err: Throwable) {
                    runCatching { fileChannel?.close() }
                    return@withLock InstallStepOutcome.Failed(
                        status = MaterializeStatus.FAILED,
                        detail = "dir_lock_io_failed:${err.javaClass.simpleName}"
                    )
                }
                if (enforcePosixPermissions) {
                    runCatching {
                        SecurePayloadStore.enforcePosixMode(targetDir.toPath(), SecurePayloadStore.MODE_DIR_PRIVATE)
                    }
                }
                val expectedNames = sources.mapTo(HashSet()) { it.soName }
                if (pruneExtraFiles) {
                    val nowMs = System.currentTimeMillis()
                    targetDir.listFiles()?.forEach { child ->
                        if (!Files.isSymbolicLink(child.toPath()) &&
                            child.isFile &&
                            child.name !in expectedNames &&
                            !isProtectedDirectoryFile(child, nowMs)
                        ) {
                            runCatching { Files.deleteIfExists(child.toPath()) }
                        }
                    }
                }

                val owners = PROCESS_BUNDLE_OWNERS.computeIfAbsent(dirKey) { ConcurrentHashMap.newKeySet() }
                val hasPriorOtherOwner = owners.any { it != ownerTag }
                var extractedCount = 0
                var extractedBytes = 0L
                var reusedCount = 0
                var deduplicatedCount = 0
                var deduplicatedBytes = 0L

                for (src in sources) {
                    val shaLower = src.expectedSha256.lowercase(Locale.ROOT)
                    val targetFile = File(targetDir, src.soName)
                    if (SecurePayloadStore.verifyFile(targetFile, src.expectedSize, shaLower)) {
                        if (enforcePosixPermissions) {
                            runCatching {
                                SecurePayloadStore.enforcePosixMode(
                                    targetFile.toPath(),
                                    SecurePayloadStore.MODE_FILE_READONLY
                                )
                            }
                        }
                        reusedCount++
                        if (hasPriorOtherOwner) {
                            deduplicatedCount++
                            deduplicatedBytes += src.expectedSize
                        }
                        recordVerifiedBlobLocation(abi, src.soName, shaLower, targetFile)
                        continue
                    }

                    val linked = if (allowHardLinkFromVerifiedPool) {
                        tryHardLinkFromVerifiedPool(
                            targetDir = targetDir,
                            abi = abi,
                            source = src,
                            shaLower = shaLower,
                            enforcePosixPermissions = enforcePosixPermissions
                        )
                    } else {
                        false
                    }
                    if (linked) {
                        reusedCount++
                        deduplicatedCount++
                        deduplicatedBytes += src.expectedSize
                        recordVerifiedBlobLocation(abi, src.soName, shaLower, targetFile)
                        continue
                    }

                    val installed = SecurePayloadStore.installVerified(
                        directory = targetDir,
                        targetFileName = src.soName,
                        expectedSize = src.expectedSize,
                        expectedSha256 = shaLower,
                        input = src.openStream,
                        enforcePermissions = enforcePosixPermissions,
                        fileMode = SecurePayloadStore.MODE_FILE_READONLY,
                        validateStagedFile = src.validateStagedElf
                    ).getOrElse { err ->
                        val (status, reason) = when {
                            err is PayloadVerifyException && err.code == "cancelled" ->
                                MaterializeStatus.FAILED to "install_cancelled"
                            err is PayloadVerifyException ->
                                MaterializeStatus.HASH_MISMATCH to "install_verify_${err.code}"
                            err is SecurityException ||
                                err is IllegalArgumentException ||
                                err is IllegalStateException ->
                                MaterializeStatus.HASH_MISMATCH to "install_verify_${err.javaClass.simpleName}"
                            err is IOException && (
                                err.cause is IllegalArgumentException ||
                                    err.cause is IllegalStateException ||
                                    err.message?.contains("alignment", ignoreCase = true) == true
                                ) ->
                                MaterializeStatus.HASH_MISMATCH to "install_elf_verify_failed"
                            else ->
                                MaterializeStatus.FAILED to "install_io_${err.javaClass.simpleName}"
                        }
                        return@withLock InstallStepOutcome.Failed(
                            status = status,
                            detail = "$reason:${src.soName}"
                        )
                    }
                    extractedCount++
                    extractedBytes += src.expectedSize
                    recordVerifiedBlobLocation(abi, src.soName, shaLower, installed)
                }

                owners.add(ownerTag)
                InstallStepOutcome.Ready(
                    InstallStepStats(
                        extractedCount = extractedCount,
                        extractedBytes = extractedBytes,
                        reusedCount = reusedCount,
                        deduplicatedCount = deduplicatedCount,
                        deduplicatedBytes = deduplicatedBytes
                    )
                )
            } finally {
                runCatching { fileLock?.release() }
                runCatching { fileChannel?.close() }
            }
        }
    }

    private fun tryHardLinkFromVerifiedPool(
        targetDir: File,
        abi: String,
        source: NativeLibrarySource,
        shaLower: String,
        enforcePosixPermissions: Boolean
    ): Boolean {
        val poolKey = verifiedPoolKey(abi, source.soName, shaLower)
        val candidates = PROCESS_VERIFIED_LOCATIONS[poolKey]?.toList().orEmpty()
        for (existing in candidates) {
            if (existing.parentFile?.canonicalPath == targetDir.canonicalPath) continue
            if (!SecurePayloadStore.verifyFile(existing, source.expectedSize, shaLower)) continue
            val tempName = ".link-${UUID.randomUUID().toString().replace("-", "").take(12)}.part"
            val tempPath = File(targetDir, tempName).toPath()
            val targetPath = File(targetDir, source.soName).toPath()
            try {
                Files.createLink(tempPath, existing.toPath())
                source.validateStagedElf(tempPath)
                if (!SecurePayloadStore.verifyFile(tempPath.toFile(), source.expectedSize, shaLower)) {
                    continue
                }
                if (enforcePosixPermissions) {
                    runCatching {
                        SecurePayloadStore.enforcePosixMode(tempPath, SecurePayloadStore.MODE_FILE_READONLY)
                    }
                }
                try {
                    Files.move(tempPath, targetPath, ATOMIC_MOVE, REPLACE_EXISTING)
                } catch (_: AtomicMoveNotSupportedException) {
                    Files.move(tempPath, targetPath, REPLACE_EXISTING)
                    if (enforcePosixPermissions) {
                        runCatching {
                            SecurePayloadStore.enforcePosixMode(targetPath, SecurePayloadStore.MODE_FILE_READONLY)
                        }
                    }
                }
                return SecurePayloadStore.verifyFile(targetPath.toFile(), source.expectedSize, shaLower)
            } catch (_: Throwable) {
                // 硬链接不受支持、跨挂载点或受 SELinux 策略限制时安全回退正常核验落盘
            } finally {
                runCatching { Files.deleteIfExists(tempPath) }
            }
        }
        return false
    }

    private fun recordVerifiedBlobLocation(abi: String, soName: String, shaLower: String, file: File) {
        val canonical = runCatching { file.canonicalFile }.getOrElse { file }
        val poolKey = verifiedPoolKey(abi, soName, shaLower)
        val set = PROCESS_VERIFIED_LOCATIONS.computeIfAbsent(poolKey) { ConcurrentHashMap.newKeySet() }
        set.add(canonical)
    }

    private fun prepareDir(relativePath: String, enforcePermissions: Boolean): File? =
        SecurePayloadStore.prepareDirectory(
            root = storeRoot,
            relativePath = relativePath,
            mode = SecurePayloadStore.MODE_DIR_PRIVATE,
            enforcePermissions = enforcePermissions
        ).getOrNull()

    private fun pruneScopedSubdirs(
        parentName: String,
        retainedByAbi: Map<String, Set<String>>
    ) {
        val baseDir = File(storeRoot, parentName)
        if (!Files.exists(baseDir.toPath(), NOFOLLOW_LINKS)) return
        if (!SecurePayloadStore.isSafeDirectory(baseDir, expectedParent = storeRoot)) return
        for (abiDir in baseDir.listFiles().orEmpty()) {
            if (!SecurePayloadStore.isSafeDirectory(abiDir, expectedParent = baseDir)) continue
            val retained = retainedByAbi[abiDir.name].orEmpty()
            for (entryDir in abiDir.listFiles().orEmpty()) {
                if (!SecurePayloadStore.isSafeDirectory(entryDir, expectedParent = abiDir)) continue
                if (entryDir.name !in retained) {
                    deleteSubtreeSafely(entryDir, expectedParent = abiDir)
                }
            }
            if (abiDir.listFiles().isNullOrEmpty()) {
                runCatching { Files.deleteIfExists(abiDir.toPath()) }
            }
        }
    }

    private fun deleteSubtreeSafely(dir: File, expectedParent: File) {
        val path = dir.toPath()
        if (!Files.exists(path, NOFOLLOW_LINKS)) return
        if (!SecurePayloadStore.isSafeDirectory(dir, expectedParent = expectedParent)) return
        for (child in dir.listFiles().orEmpty()) {
            val childPath = child.toPath()
            if (Files.isSymbolicLink(childPath)) continue
            if (Files.isDirectory(childPath, NOFOLLOW_LINKS)) {
                deleteSubtreeSafely(child, expectedParent = dir)
            } else if (Files.isRegularFile(childPath, NOFOLLOW_LINKS)) {
                runCatching { Files.deleteIfExists(childPath) }
            }
        }
        runCatching { Files.deleteIfExists(path) }
    }

    private fun exactRegistryKey(abi: String, soName: String): String =
        "$storeRootKey::$abi::$soName"

    private fun wildcardRegistryKey(soName: String): String =
        "$storeRootKey::*::$soName"

    private fun verifiedPoolKey(abi: String, soName: String, shaLower: String): String =
        "$storeRootKey::$abi::$soName::$shaLower"

    private fun ownerKey(pluginId: String, capabilityId: String?): String =
        if (capabilityId != null) "$pluginId::$capabilityId" else pluginId

    private fun sanitizeSegment(raw: String): String =
        raw.replace(Regex("[^a-zA-Z0-9._-]"), "_").trim('.').ifEmpty { "item" }

    companion object {
        internal const val DIR_LOCK_FILE_NAME = ".dir.lock"
        internal const val ACTIVE_STAGING_GRACE_MS = 60_000L
        private val SUPPORTED_ABIS = setOf("arm64-v8a", "armeabi-v7a")
        private val PROCESS_LOADED_NATIVES = ConcurrentHashMap<String, LoadedNativeRecord>()
        private val PROCESS_BUNDLE_OWNERS = ConcurrentHashMap<String, MutableSet<String>>()
        private val PROCESS_VERIFIED_LOCATIONS = ConcurrentHashMap<String, MutableSet<File>>()
        private val DIR_LOCKS = ConcurrentHashMap<String, ReentrantLock>()

        internal fun isProtectedDirectoryFile(child: File, nowMs: Long = System.currentTimeMillis()): Boolean {
            val name = child.name
            if (name == DIR_LOCK_FILE_NAME) return true
            val isStagingPart = (name.startsWith(".payload-") || name.startsWith(".link-")) &&
                name.endsWith(".part")
            if (!isStagingPart) return false
            val lastModified = child.lastModified()
            return lastModified > 0L && (nowMs - lastModified) <= ACTIVE_STAGING_GRACE_MS
        }

        fun canonicalSearchPath(dirs: List<File>): String? {
            if (dirs.isEmpty()) return null
            val seen = LinkedHashSet<String>(dirs.size)
            for (dir in dirs) {
                val path = runCatching { dir.canonicalFile.absolutePath }.getOrElse { dir.absolutePath }
                if (path.isNotBlank()) seen += path
            }
            return if (seen.isEmpty()) null else seen.joinToString(File.pathSeparator)
        }

        internal fun resetForTest() {
            PROCESS_LOADED_NATIVES.clear()
            PROCESS_BUNDLE_OWNERS.clear()
            PROCESS_VERIFIED_LOCATIONS.clear()
            DIR_LOCKS.clear()
        }
    }
}

// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.plugin.sandbox

import com.Bilibili_Innocent_Lab.xposedmodule.plugin.container.BilpPackageBudgets
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.container.BilpPackageVerifier
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.container.BilpPayloadIndexCodec
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.container.BilpPayloadKind
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.container.PluginRepository
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.container.VerifiedBilpBundle
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.payload.ArchiveVerifier
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.payload.SecurePayloadStore
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.security.MessageDigest
import java.util.Collections
import java.util.Locale
import java.util.zip.ZipFile
import java.util.zip.ZipInputStream

/**
 * 可跨插件共享运行时家族定义：
 * 如 ONNX Runtime (`libonnxruntime.so` + `libonnxruntime4j_jni.so` + `ai.onnxruntime.*`)。
 */
internal data class SharedRuntimeFamilySpec(
    val familyId: String,
    val displayName: String,
    val requiredLibraries: Set<String>,
    val optionalLibraries: Set<String> = emptySet(),
    val sharedClassPrefixes: List<String>,
    val sharedResourcePrefixes: List<String>,
    val compatMarkerToken: String
)

internal object SharedRuntimeFamilyRegistry {
    const val ORT_COMPAT_MARKER = "bilab.shared_runtime.onnxruntime.v1"

    val ONNX_RUNTIME = SharedRuntimeFamilySpec(
        familyId = "onnxruntime",
        displayName = "ONNX Runtime",
        requiredLibraries = setOf("libonnxruntime.so", "libonnxruntime4j_jni.so"),
        optionalLibraries = setOf("libonnxruntime_providers_shared.so"),
        sharedClassPrefixes = listOf("ai.onnxruntime."),
        sharedResourcePrefixes = listOf("ai/onnxruntime/"),
        compatMarkerToken = ORT_COMPAT_MARKER
    )

    val FAMILIES: List<SharedRuntimeFamilySpec> = listOf(ONNX_RUNTIME)

    fun familyForLibrary(soName: String): SharedRuntimeFamilySpec? =
        FAMILIES.firstOrNull { family ->
            soName in family.requiredLibraries || soName in family.optionalLibraries
        }

    fun matchingFamilies(soNames: Collection<String>): List<SharedRuntimeFamilySpec> {
        if (soNames.isEmpty()) return emptyList()
        val nameSet = soNames.toSet()
        return FAMILIES.filter { family ->
            family.requiredLibraries.all { it in nameSet }
        }
    }

    /**
     * 对一组 `(soName, sha256)` 生成与插件 ID 无关的规范内容摘要（32 位十六进制），
     * 用于将携带相同原生库集合的不同插件映射到同一规范目录与调用路径。
     */
    fun computeBundleDigest(libDigests: Collection<Pair<String, String>>): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val normalized = libDigests
            .map { (name, sha) -> name to sha.lowercase(Locale.ROOT) }
            .distinctBy { it.first }
            .sortedBy { it.first }
        for ((soName, sha) in normalized) {
            digest.update("$soName=$sha\n".toByteArray(Charsets.UTF_8))
        }
        return toHex(digest.digest()).take(32)
    }

    private fun toHex(bytes: ByteArray): String {
        val sb = StringBuilder(bytes.size * 2)
        for (b in bytes) {
            val v = b.toInt() and 0xFF
            sb.append("0123456789abcdef"[v ushr 4])
            sb.append("0123456789abcdef"[v and 0x0F])
        }
        return sb.toString()
    }
}

internal data class BundledNativeLibrarySpec(
    val pluginId: String,
    val versionCode: Int,
    val capabilityId: String?,
    val abi: String,
    val soName: String,
    val size: Long,
    val sha256: String,
    val runtimeFamilyId: String? = SharedRuntimeFamilyRegistry.familyForLibrary(soName)?.familyId
)

internal enum class BundledLibraryGroupStatus {
    UNIQUE,
    DEDUPLICABLE,
    VERSION_CONFLICT
}

internal data class BundledLibraryGroup(
    val abi: String,
    val soName: String,
    val runtimeFamilyId: String?,
    val status: BundledLibraryGroupStatus,
    val canonicalSha256: String?,
    val canonicalSize: Long?,
    val entries: List<BundledNativeLibrarySpec>,
    val distinctPluginIds: Set<String>,
    val distinctSha256s: Set<String>,
    val dedupSavedBytes: Long
)

internal data class BundledLibraryAuditReport(
    val abiFilter: String?,
    val scannedPluginCount: Int,
    val groups: List<BundledLibraryGroup>,
    val deduplicableGroups: List<BundledLibraryGroup>,
    val conflictGroups: List<BundledLibraryGroup>,
    val totalEstimatedSavedBytes: Long
)

internal data class BundledLibraryPreviewImpact(
    val sharedDedupGroups: List<BundledLibraryGroup>,
    val conflictGroups: List<BundledLibraryGroup>,
    val estimatedSavedBytes: Long
)

/**
 * 插件附带原生库（`.so`）跨包只读检测与去重分析器：
 * - 同时兼容 `.bilp v2` (`payload-index.json` `NATIVE_LIB`) 与 `.bilp v1` (`lib/<abi>/<lib>.so`)；
 * - 区分可自动去重归并的同摘要库 ([BundledLibraryGroupStatus.DEDUPLICABLE]) 与
 *   同 `(abi, soName)` 异摘要冲突 ([BundledLibraryGroupStatus.VERSION_CONFLICT])；
 * - 严禁篡改原 `.bilp` 签名包，严格校验 `NOFOLLOW_LINKS` 与条目体积上界。
 */
internal object PluginBundledLibraryDetector {

    private val SUPPORTED_ABIS = setOf("arm64-v8a", "armeabi-v7a")

    fun inspectBundle(
        bundle: VerifiedBilpBundle,
        packageFile: File? = null,
        abiFilter: String? = null
    ): List<BundledNativeLibrarySpec> {
        val normalizedAbi = normalizeAbi(abiFilter)
        val fromIndex = inspectFromPayloadIndex(bundle, normalizedAbi)
        if (fromIndex != null) return fromIndex
        val fromVerified = inspectFromVerifiedV1Map(bundle, normalizedAbi)
        if (fromVerified.isNotEmpty() || packageFile == null) return fromVerified
        return inspectPackageFile(bundle.manifest.id, bundle.manifest.versionCode, packageFile, normalizedAbi)
    }

    fun inspectBundle(
        bundle: VerifiedBilpBundle,
        packageBytes: ByteArray?,
        abiFilter: String? = null
    ): List<BundledNativeLibrarySpec> {
        val normalizedAbi = normalizeAbi(abiFilter)
        val fromIndex = inspectFromPayloadIndex(bundle, normalizedAbi)
        if (fromIndex != null) return fromIndex
        val fromVerified = inspectFromVerifiedV1Map(bundle, normalizedAbi)
        if (fromVerified.isNotEmpty() || packageBytes == null || packageBytes.isEmpty()) return fromVerified
        return inspectPackageBytes(bundle.manifest.id, bundle.manifest.versionCode, packageBytes, normalizedAbi)
    }

    fun inspectPackageFile(
        pluginId: String,
        versionCode: Int,
        packageFile: File,
        abiFilter: String? = null
    ): List<BundledNativeLibrarySpec> {
        if (!SecurePayloadStore.isSafeRegularFile(packageFile)) return emptyList()
        val normalizedAbi = normalizeAbi(abiFilter)
        return runCatching {
            ZipFile(packageFile).use { zip ->
                val payloadIndexEntry = zip.getEntry(BilpPackageVerifier.ENTRY_PAYLOAD_INDEX)
                if (payloadIndexEntry != null && !payloadIndexEntry.isDirectory) {
                    val jsonBytes = readEntryBounded(
                        zip.getInputStream(payloadIndexEntry),
                        BilpPackageBudgets.MAX_JSON_ENTRY_BYTES.toLong()
                    ) ?: return@use emptyList()
                    val index = BilpPayloadIndexCodec.decodeJson(String(jsonBytes, Charsets.UTF_8))
                    return@use index.entries.mapNotNull { entry ->
                        if (entry.kind != BilpPayloadKind.NATIVE_LIB) return@mapNotNull null
                        val abi = entry.abi?.takeIf { it in SUPPORTED_ABIS } ?: return@mapNotNull null
                        if (normalizedAbi != null && abi != normalizedAbi) return@mapNotNull null
                        val soName = entry.path.substringAfterLast('/')
                        BundledNativeLibrarySpec(
                            pluginId = pluginId,
                            versionCode = versionCode,
                            capabilityId = entry.capabilityId,
                            abi = abi,
                            soName = soName,
                            size = entry.size,
                            sha256 = entry.sha256.lowercase(Locale.ROOT)
                        )
                    }
                }

                val result = ArrayList<BundledNativeLibrarySpec>()
                var totalNativeBytes = 0L
                val entries = zip.entries()
                var count = 0
                while (entries.hasMoreElements()) {
                    val entry = entries.nextElement()
                    count++
                    if (count > BilpPackageBudgets.MAX_ENTRIES_V2) break
                    if (entry.isDirectory) continue
                    val parsed = parseV1NativePath(entry.name) ?: continue
                    val (abi, soName) = parsed
                    if (normalizedAbi != null && abi != normalizedAbi) continue
                    val digest = zip.getInputStream(entry).use { input ->
                        SecurePayloadStore.digestStream(
                            input = input,
                            maxBytes = BilpPackageBudgets.MAX_NATIVE_ENTRY_BYTES
                        )
                    }
                    totalNativeBytes += digest.size
                    if (totalNativeBytes > BilpPackageBudgets.MAX_NATIVE_ENTRY_BYTES * 2L) break
                    result += BundledNativeLibrarySpec(
                        pluginId = pluginId,
                        versionCode = versionCode,
                        capabilityId = null,
                        abi = abi,
                        soName = soName,
                        size = digest.size,
                        sha256 = digest.sha256.lowercase(Locale.ROOT)
                    )
                }
                result
            }
        }.getOrDefault(emptyList())
    }

    fun inspectPackageBytes(
        pluginId: String,
        versionCode: Int,
        packageBytes: ByteArray,
        abiFilter: String? = null
    ): List<BundledNativeLibrarySpec> {
        if (packageBytes.isEmpty()) return emptyList()
        val normalizedAbi = normalizeAbi(abiFilter)
        return runCatching {
            val v1Specs = ArrayList<BundledNativeLibrarySpec>()
            var payloadIndexJson: String? = null
            var totalNativeBytes = 0L
            var count = 0
            ZipInputStream(ByteArrayInputStream(packageBytes)).use { zis ->
                while (true) {
                    val entry = zis.nextEntry ?: break
                    count++
                    if (count > BilpPackageBudgets.MAX_ENTRIES_V2) break
                    if (!entry.isDirectory) {
                        if (entry.name == BilpPackageVerifier.ENTRY_PAYLOAD_INDEX) {
                            val bytes = readEntryBounded(
                                zis,
                                BilpPackageBudgets.MAX_JSON_ENTRY_BYTES.toLong()
                            )
                            if (bytes != null) {
                                payloadIndexJson = String(bytes, Charsets.UTF_8)
                            }
                        } else {
                            val parsed = parseV1NativePath(entry.name)
                            if (parsed != null) {
                                val (abi, soName) = parsed
                                if (normalizedAbi == null || abi == normalizedAbi) {
                                    val digest = SecurePayloadStore.digestStream(
                                        input = zis,
                                        maxBytes = BilpPackageBudgets.MAX_NATIVE_ENTRY_BYTES
                                    )
                                    totalNativeBytes += digest.size
                                    if (totalNativeBytes > BilpPackageBudgets.MAX_NATIVE_ENTRY_BYTES * 2L) break
                                    v1Specs += BundledNativeLibrarySpec(
                                        pluginId = pluginId,
                                        versionCode = versionCode,
                                        capabilityId = null,
                                        abi = abi,
                                        soName = soName,
                                        size = digest.size,
                                        sha256 = digest.sha256.lowercase(Locale.ROOT)
                                    )
                                }
                            }
                        }
                    }
                    zis.closeEntry()
                }
            }
            val indexText = payloadIndexJson
            if (indexText != null) {
                val index = BilpPayloadIndexCodec.decodeJson(indexText)
                index.entries.mapNotNull { entry ->
                    if (entry.kind != BilpPayloadKind.NATIVE_LIB) return@mapNotNull null
                    val abi = entry.abi?.takeIf { it in SUPPORTED_ABIS } ?: return@mapNotNull null
                    if (normalizedAbi != null && abi != normalizedAbi) return@mapNotNull null
                    BundledNativeLibrarySpec(
                        pluginId = pluginId,
                        versionCode = versionCode,
                        capabilityId = entry.capabilityId,
                        abi = abi,
                        soName = entry.path.substringAfterLast('/'),
                        size = entry.size,
                        sha256 = entry.sha256.lowercase(Locale.ROOT)
                    )
                }
            } else {
                v1Specs
            }
        }.getOrDefault(emptyList())
    }

    fun analyze(
        entries: List<BundledNativeLibrarySpec>,
        abiFilter: String? = null,
        scannedPluginCount: Int = entries.mapTo(HashSet()) { it.pluginId }.size
    ): BundledLibraryAuditReport {
        val normalizedAbi = normalizeAbi(abiFilter)
        val filtered = if (normalizedAbi == null) {
            entries
        } else {
            entries.filter { it.abi == normalizedAbi }
        }
        val grouped = filtered.groupBy { it.abi to it.soName }
        val sortedKeys = grouped.keys.sortedWith(compareBy({ it.first }, { it.second }))
        val groups = ArrayList<BundledLibraryGroup>(sortedKeys.size)
        for ((abi, soName) in sortedKeys) {
            val groupEntries = grouped.getValue(abi to soName)
            val distinctSha = groupEntries.mapTo(linkedSetOf()) { it.sha256.lowercase(Locale.ROOT) }
            val distinctPlugins = groupEntries.mapTo(linkedSetOf()) { it.pluginId }
            val status = when {
                distinctSha.size > 1 -> BundledLibraryGroupStatus.VERSION_CONFLICT
                groupEntries.size >= 2 -> BundledLibraryGroupStatus.DEDUPLICABLE
                else -> BundledLibraryGroupStatus.UNIQUE
            }
            val canonicalSha = if (distinctSha.size == 1) distinctSha.first() else null
            val canonicalSize = if (distinctSha.size == 1) groupEntries.first().size else null
            val savedBytes = if (status == BundledLibraryGroupStatus.DEDUPLICABLE && canonicalSize != null) {
                (groupEntries.size - 1L).coerceAtLeast(0L) * canonicalSize
            } else {
                0L
            }
            groups += BundledLibraryGroup(
                abi = abi,
                soName = soName,
                runtimeFamilyId = groupEntries.firstNotNullOfOrNull { it.runtimeFamilyId },
                status = status,
                canonicalSha256 = canonicalSha,
                canonicalSize = canonicalSize,
                entries = Collections.unmodifiableList(groupEntries),
                distinctPluginIds = Collections.unmodifiableSet(distinctPlugins),
                distinctSha256s = Collections.unmodifiableSet(distinctSha),
                dedupSavedBytes = savedBytes
            )
        }
        val dedupGroups = groups.filter { it.status == BundledLibraryGroupStatus.DEDUPLICABLE }
        val conflictGroups = groups.filter { it.status == BundledLibraryGroupStatus.VERSION_CONFLICT }
        return BundledLibraryAuditReport(
            abiFilter = normalizedAbi,
            scannedPluginCount = scannedPluginCount,
            groups = Collections.unmodifiableList(groups),
            deduplicableGroups = Collections.unmodifiableList(dedupGroups),
            conflictGroups = Collections.unmodifiableList(conflictGroups),
            totalEstimatedSavedBytes = dedupGroups.sumOf { it.dedupSavedBytes }
        )
    }

    fun auditRepository(
        repo: PluginRepository,
        abiFilter: String? = null,
        includeDisabled: Boolean = false
    ): BundledLibraryAuditReport {
        val indexEntries = runCatching { repo.exportIndexDocument().entries }.getOrDefault(emptyList())
        val eligible = indexEntries.filter { entry ->
            entry.quarantineReason == null && (includeDisabled || entry.enabled)
        }
        val collected = ArrayList<BundledNativeLibrarySpec>()
        for (entry in eligible) {
            val file = runCatching { repo.installedPackageFile(entry.pluginId) }.getOrNull() ?: continue
            collected += inspectPackageFile(entry.pluginId, entry.versionCode, file, abiFilter)
        }
        return analyze(
            entries = collected,
            abiFilter = abiFilter,
            scannedPluginCount = eligible.size
        )
    }

    fun previewImpact(
        candidateBundle: VerifiedBilpBundle,
        candidatePackageFile: File? = null,
        candidatePackageBytes: ByteArray? = null,
        repo: PluginRepository,
        abiFilter: String? = null
    ): BundledLibraryPreviewImpact {
        val candidateSpecs = when {
            candidatePackageFile != null -> inspectBundle(candidateBundle, candidatePackageFile, abiFilter)
            candidatePackageBytes != null -> inspectBundle(candidateBundle, candidatePackageBytes, abiFilter)
            else -> inspectBundle(candidateBundle, null as File?, abiFilter)
        }
        if (candidateSpecs.isEmpty()) {
            return BundledLibraryPreviewImpact(emptyList(), emptyList(), 0L)
        }
        val candidateKeys = candidateSpecs.mapTo(HashSet()) { it.abi to it.soName }
        val otherEntries = runCatching { repo.exportIndexDocument().entries }.getOrDefault(emptyList())
            .filter { entry ->
                entry.pluginId != candidateBundle.manifest.id &&
                    entry.quarantineReason == null &&
                    entry.enabled
            }
        val peerSpecs = ArrayList<BundledNativeLibrarySpec>()
        for (peer in otherEntries) {
            val file = runCatching { repo.installedPackageFile(peer.pluginId) }.getOrNull() ?: continue
            peerSpecs += inspectPackageFile(peer.pluginId, peer.versionCode, file, abiFilter)
                .filter { (it.abi to it.soName) in candidateKeys }
        }
        if (peerSpecs.isEmpty()) {
            val selfReport = analyze(candidateSpecs, abiFilter)
            return BundledLibraryPreviewImpact(
                sharedDedupGroups = selfReport.deduplicableGroups,
                conflictGroups = selfReport.conflictGroups,
                estimatedSavedBytes = selfReport.totalEstimatedSavedBytes
            )
        }
        val peerKeys = peerSpecs.mapTo(HashSet()) { it.abi to it.soName }
        val combined = candidateSpecs.filter { (it.abi to it.soName) in peerKeys || candidateSpecs.count { c -> c.abi == it.abi && c.soName == it.soName } >= 2 } +
            peerSpecs
        val report = analyze(combined, abiFilter)
        val saved = report.deduplicableGroups.sumOf { group ->
            val candidateEntries = group.entries.filter { it.pluginId == candidateBundle.manifest.id }
            val hasPeerPlugin = group.entries.any { it.pluginId != candidateBundle.manifest.id }
            if (hasPeerPlugin) {
                candidateEntries.sumOf { it.size }
            } else {
                val unitSize = group.canonicalSize ?: candidateEntries.firstOrNull()?.size ?: 0L
                (candidateEntries.size - 1L).coerceAtLeast(0L) * unitSize
            }
        }
        return BundledLibraryPreviewImpact(
            sharedDedupGroups = report.deduplicableGroups,
            conflictGroups = report.conflictGroups,
            estimatedSavedBytes = saved
        )
    }

    private fun inspectFromPayloadIndex(
        bundle: VerifiedBilpBundle,
        normalizedAbi: String?
    ): List<BundledNativeLibrarySpec>? {
        val index = bundle.payloadIndex ?: return null
        return index.entries.mapNotNull { entry ->
            if (entry.kind != BilpPayloadKind.NATIVE_LIB) return@mapNotNull null
            val abi = entry.abi?.takeIf { it in SUPPORTED_ABIS } ?: return@mapNotNull null
            if (normalizedAbi != null && abi != normalizedAbi) return@mapNotNull null
            BundledNativeLibrarySpec(
                pluginId = bundle.manifest.id,
                versionCode = bundle.manifest.versionCode,
                capabilityId = entry.capabilityId,
                abi = abi,
                soName = entry.path.substringAfterLast('/'),
                size = entry.size,
                sha256 = entry.sha256.lowercase(Locale.ROOT)
            )
        }
    }

    private fun inspectFromVerifiedV1Map(
        bundle: VerifiedBilpBundle,
        normalizedAbi: String?
    ): List<BundledNativeLibrarySpec> {
        if (bundle.verifiedNativeLibs.isEmpty()) return emptyList()
        val result = ArrayList<BundledNativeLibrarySpec>(bundle.verifiedNativeLibs.size)
        for ((path, bytes) in bundle.verifiedNativeLibs) {
            val parsed = parseV1NativePath(path) ?: continue
            val (abi, soName) = parsed
            if (normalizedAbi != null && abi != normalizedAbi) continue
            result += BundledNativeLibrarySpec(
                pluginId = bundle.manifest.id,
                versionCode = bundle.manifest.versionCode,
                capabilityId = null,
                abi = abi,
                soName = soName,
                size = bytes.size.toLong(),
                sha256 = sha256Hex(bytes)
            )
        }
        return result
    }

    private fun parseV1NativePath(name: String): Pair<String, String>? {
        if (!ArchiveVerifier.isSafeRelativePath(name)) return null
        if (!name.startsWith("lib/") || !name.endsWith(".so")) return null
        val rest = name.removePrefix("lib/")
        val slashIdx = rest.indexOf('/')
        if (slashIdx <= 0) return null
        val abi = rest.substring(0, slashIdx)
        if (abi !in SUPPORTED_ABIS) return null
        val soName = rest.substring(slashIdx + 1)
        if (soName.isEmpty() || soName.contains('/') || soName.contains('\\') || soName.contains('\u0000')) {
            return null
        }
        return abi to soName
    }

    private fun normalizeAbi(raw: String?): String? =
        raw?.trim()?.takeIf { it.isNotEmpty() && it in SUPPORTED_ABIS }

    private fun readEntryBounded(input: InputStream, maxBytes: Long): ByteArray? {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(4096)
        var total = 0L
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            if (n == 0) continue
            total += n.toLong()
            if (total > maxBytes) return null
            out.write(buf, 0, n)
        }
        return out.toByteArray()
    }

    private fun sha256Hex(bytes: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
        val sb = StringBuilder(digest.size * 2)
        for (b in digest) {
            val v = b.toInt() and 0xFF
            sb.append("0123456789abcdef"[v ushr 4])
            sb.append("0123456789abcdef"[v and 0x0F])
        }
        return sb.toString()
    }
}

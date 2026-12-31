// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.Bilibili_Innocent_Lab.xposedmodule.plugin.container

import com.Bilibili_Innocent_Lab.xposedmodule.plugin.state.PluginTrustOrigin
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.StartupTrace
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.payload.ArchiveVerifier
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.payload.Elf16KbVerifier
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.payload.SecurePayloadStore
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.payload.VerifiedZipEntry
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.payload.ZipLimits
import com.bilab.core.settings.PluginSettingKeySpace
import com.bilab.plugin.api.model.AdaptPatchEntry
import com.bilab.plugin.api.model.AdaptPatchTable
import com.bilab.plugin.api.model.CapabilityVersionRange
import com.bilab.plugin.api.model.DeclarativeFilterRules
import com.bilab.plugin.api.model.DexQuerySpec
import com.bilab.plugin.api.model.FilterRuleEntry
import com.bilab.plugin.api.model.FilterSurface
import com.bilab.plugin.api.model.PluginApiVersion
import com.bilab.plugin.api.model.PluginCapabilityAccessMode
import com.bilab.plugin.api.model.PluginCapabilityDecl
import com.bilab.plugin.api.model.PluginCapabilityRequestTiming
import com.bilab.plugin.api.model.PluginCapabilityRequirement
import com.bilab.plugin.api.model.PluginManifest
import com.bilab.plugin.api.model.PluginPermission
import com.bilab.plugin.api.model.PluginProcessScope
import com.bilab.plugin.api.model.PluginQuarantineReason
import com.bilab.plugin.api.model.PluginSettingExportPolicy
import com.bilab.plugin.api.model.PluginSettingField
import com.bilab.plugin.api.model.PluginSettingSchema
import com.bilab.plugin.api.model.PluginTier
import com.bilab.plugin.api.model.SemanticTemplateRule
import com.bilab.plugin.api.model.ThemeRecipe
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.File
import java.io.InputStream
import java.io.PushbackInputStream
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.security.MessageDigest
import java.util.Base64
import java.util.Locale
import java.util.zip.ZipFile
import java.util.zip.ZipInputStream

/**
 * 经过完整容器校验、验签与载荷解析的 `.bilp` 插件包快照。
 */
internal data class VerifiedBilpBundle(
    val manifest: PluginManifest,
    val packageSha256: String,
    val settingsSchema: PluginSettingSchema? = null,
    val filterRules: DeclarativeFilterRules? = null,
    val adaptPatches: AdaptPatchTable? = null,
    val dexQueries: List<DexQuerySpec> = emptyList(),
    val semanticTemplates: List<SemanticTemplateRule> = emptyList(),
    val themeRecipe: ThemeRecipe? = null,
    val verifiedNativeLibs: Map<String, ByteArray> = emptyMap(),
    val hasDexCode: Boolean = false,
    val verifiedSignerKeyId: String? = null,
    val verifiedPublicKeySha256: String? = null,
    val trustOrigin: PluginTrustOrigin = PluginTrustOrigin.UNSIGNED_DECLARATIVE,
    val formatVersion: Int = 1,
    val payloadIndex: BilpPayloadIndex? = null,
    val verifiedRotationProof: BilpKeyRotationProof? = null,
    val minModuleVersionCode: Long = 0L
) {
    fun continuesSigner(previous: String?): Boolean =
        previous.equals(verifiedPublicKeySha256, ignoreCase = true) ||
            (previous != null && verifiedRotationProof?.let { proof ->
                proof.previousPublicKeySha256.equals(previous, ignoreCase = true) &&
                    proof.newPublicKeySha256.equals(verifiedPublicKeySha256, ignoreCase = true) &&
                    manifest.versionCode >= proof.minSafeVersionCode
            } == true)
}

/**
 * `.bilp` 容器验证异常，携带着明确的隔离原因 [reason]。
 */
internal open class BilpVerifyException(
    val reason: PluginQuarantineReason,
    message: String,
    cause: Throwable? = null
) : RuntimeException(message, cause)

/** Reading the expected archive failed before container semantics could be verified. */
internal class BilpPackageReadException(
    reason: PluginQuarantineReason,
    message: String,
    cause: Throwable? = null
) : BilpVerifyException(reason, message, cause)

/**
 * `.bilp` 归档整包校验器：
 * - 复用 [ArchiveVerifier] 防御路径穿越、绝对路径、重复条目、压缩炸弹与超大体积；
 * - 强制 [PluginTier.DECLARATIVE_BUNDLE] 零可执行字节码/原生库/L3 边界；
 * - 强制 [PluginTier.SIGNED_CODE] `META-INF/BILP_SIG.json` 验签、清单摘要绑定与 ELF64 16KB 对齐；
 * - 解析并校验所有声明式 JSON 载荷，任何违规均 fail-closed 抛出 [BilpVerifyException]。
 */
internal object BilpPackageVerifier {
    const val ENTRY_MANIFEST = "manifest.json"
    const val ENTRY_PAYLOAD_INDEX = "payload-index.json"
    const val ENTRY_SIGNATURE = "META-INF/BILP_SIG.json"
    const val ENTRY_EXTERNAL_SIGNER = "META-INF/BILP_SIGNER.json"
    const val ENTRY_KEY_ROTATION = BilpKeyRotationVerifier.ENTRY_KEY_ROTATION
    const val ENTRY_SETTINGS_SCHEMA = "settings_schema.json"
    const val ENTRY_FILTER_RULES = "filter_rules.json"
    const val ENTRY_ADAPT_PATCHES = "adapt_patches.json"
    const val ENTRY_DEX_QUERIES = "dex_queries.json"
    const val ENTRY_SEMANTIC_TEMPLATES = "semantic_templates.json"
    const val ENTRY_THEME_RECIPE = "theme_recipe.json"

    const val MAX_PACKAGE_FILE_BYTES = BilpPackageBudgets.MAX_V1_PACKAGE_BYTES
    const val MAX_JSON_ENTRY_BYTES = BilpPackageBudgets.MAX_JSON_ENTRY_BYTES
    const val MAX_REGEX_PATTERN_LENGTH = 512

    private val SHA256_HEX_REGEX = Regex("[0-9a-f]{64}")
    private const val PAYLOADS_PREFIX = "payloads/"
    private const val V2_IN_MEMORY_ELF_VERIFY_THRESHOLD = 2 * 1024 * 1024
    private const val ARM64_SO_PREFIX = "lib/arm64-v8a/"
    private const val ARMEABI_V7A_SO_PREFIX = "lib/armeabi-v7a/"
    private const val ELF_CLASS_32 = 1
    private const val ELF_CLASS_64 = 2
    private const val ELF_MACHINE_ARM = 40
    private const val ELF_MACHINE_AARCH64 = 183
    private const val MIN_COMPRESSION_RATIO_CHECK_BYTES = 262_144L
    private val JSON_ENTRY_NAMES = setOf(
        ENTRY_MANIFEST,
        ENTRY_PAYLOAD_INDEX,
        ENTRY_SETTINGS_SCHEMA,
        ENTRY_FILTER_RULES,
        ENTRY_ADAPT_PATCHES,
        ENTRY_DEX_QUERIES,
        ENTRY_SEMANTIC_TEMPLATES,
        ENTRY_THEME_RECIPE
    )
    private val TIER_B_FORBIDDEN_EXTENSIONS = setOf(".dex", ".so", ".jar", ".apk")
    private val SIGNED_CODE_ZIP_LIMITS = ZipLimits(
        maxEntries = 256,
        maxEntryBytes = 8L * 1024L * 1024L,
        maxTotalBytes = 32L * 1024L * 1024L,
        maxCompressionRatio = 50.0,
        forbiddenExtensions = emptySet()
    )
    private val HEX_DIGITS = charArrayOf(
        '0', '1', '2', '3', '4', '5', '6', '7',
        '8', '9', 'a', 'b', 'c', 'd', 'e', 'f'
    )

    fun verify(
        packageBytes: ByteArray,
        hostVersionCode: Long,
        signerRegistry: TrustedSignerRegistry = TrustedSignerRegistry(),
        apiLevel: Int = PluginApiVersion.CURRENT_API_LEVEL,
        allowExternalSelfSigned: Boolean = false,
        revokedSignerSha256: Set<String> = emptySet(),
        expectedPackageSha256: String? = null,
        moduleVersionCode: Long? = null
    ): VerifiedBilpBundle {
        if (packageBytes.isEmpty() || packageBytes.size.toLong() > MAX_PACKAGE_FILE_BYTES) {
            throw BilpPackageReadException(
                PluginQuarantineReason.INVALID_PACKAGE,
                "Invalid .bilp package size: ${packageBytes.size}"
            )
        }
        if (expectedPackageSha256 == null) verifyZipHeaderBytes(packageBytes)
        val packageSha256 = StartupTrace.measure("plugin.package.sha") {
            sha256Hex(MessageDigest.getInstance("SHA-256").digest(packageBytes))
        }
        if (expectedPackageSha256 != null) {
            verifyExpectedPackageDigest(packageSha256, expectedPackageSha256)
            verifyZipHeaderBytes(packageBytes)
        }
        val (verifiedEntries, capturedBytes) = scanZipWithSha256(
            archiveLength = packageBytes.size.toLong(),
            maxTotalBytes = MAX_PACKAGE_FILE_BYTES,
            maxEntries = BilpPackageBudgets.MAX_ENTRIES_V2
        ) { ByteArrayInputStream(packageBytes) }
        return verifyResolvedEntries(
            verifiedEntries = verifiedEntries,
            packageSha256 = packageSha256,
            hostVersionCode = hostVersionCode,
            signerRegistry = signerRegistry,
            apiLevel = apiLevel,
            allowExternalSelfSigned = allowExternalSelfSigned,
            revokedSignerSha256 = revokedSignerSha256,
            moduleVersionCode = moduleVersionCode
        ) { meta, maxBytes ->
            readCapturedEntryBytes(capturedBytes, meta, maxBytes)
        }
    }

    fun verify(
        packageFile: File,
        hostVersionCode: Long,
        signerRegistry: TrustedSignerRegistry = TrustedSignerRegistry(),
        apiLevel: Int = PluginApiVersion.CURRENT_API_LEVEL,
        allowExternalSelfSigned: Boolean = false,
        revokedSignerSha256: Set<String> = emptySet(),
        expectedPackageSha256: String? = null,
        moduleVersionCode: Long? = null
    ): VerifiedBilpBundle {
        if (!SecurePayloadStore.isSafeRegularFile(packageFile)) {
            throw BilpPackageReadException(
                PluginQuarantineReason.INVALID_PACKAGE,
                "Package is missing or not a regular non-symlink file: ${packageFile.name}"
            )
        }
        val headerBytes = ByteArray(4)
        var headerRead = 0
        fun verifyHeader() {
            if (headerRead < headerBytes.size) {
                throw BilpVerifyException(PluginQuarantineReason.INVALID_PACKAGE, "Package file is truncated")
            }
            verifyZipHeaderBytes(headerBytes)
        }
        val streamDigest = StartupTrace.measure("plugin.package.sha") {
            runCatching {
                val stream = Files.newInputStream(packageFile.toPath(), NOFOLLOW_LINKS)
                PushbackInputStream(stream, headerBytes.size).use { input ->
                    while (headerRead < headerBytes.size) {
                        val count = input.read(headerBytes, headerRead, headerBytes.size - headerRead)
                        if (count < 0) break
                        headerRead += count
                    }
                    if (expectedPackageSha256 == null) verifyHeader()
                    input.unread(headerBytes, 0, headerRead)
                    SecurePayloadStore.digestStream(input, maxBytes = BilpPackageBudgets.MAX_V2_PACKAGE_BYTES)
                }
            }.getOrElse { err ->
                if (err is BilpVerifyException) throw err
                throw BilpPackageReadException(
                    PluginQuarantineReason.INVALID_PACKAGE,
                    "Failed to read package stream: ${err.message}",
                    err
                )
            }
        }
        if (streamDigest.size <= 0L) {
            throw BilpPackageReadException(PluginQuarantineReason.INVALID_PACKAGE, "Package file is empty")
        }
        if (expectedPackageSha256 != null) {
            verifyExpectedPackageDigest(streamDigest.sha256, expectedPackageSha256)
            verifyHeader()
        }

        val (verifiedEntries, capturedBytes) = scanZipFileWithSha256(
            packageFile = packageFile,
            archiveLength = streamDigest.size,
            maxTotalBytes = BilpPackageBudgets.MAX_V2_PACKAGE_BYTES,
            maxEntries = BilpPackageBudgets.MAX_ENTRIES_V2
        )
        return verifyResolvedEntries(
            verifiedEntries = verifiedEntries,
            packageSha256 = streamDigest.sha256,
            hostVersionCode = hostVersionCode,
            signerRegistry = signerRegistry,
            apiLevel = apiLevel,
            allowExternalSelfSigned = allowExternalSelfSigned,
            revokedSignerSha256 = revokedSignerSha256,
            moduleVersionCode = moduleVersionCode
        ) { meta, maxBytes ->
            readCapturedEntryBytes(capturedBytes, meta, maxBytes)
        }
    }

    private fun verifyExpectedPackageDigest(actual: String, expected: String) {
        if (!MessageDigest.isEqual(
                actual.toByteArray(Charsets.US_ASCII), expected.lowercase(Locale.ROOT).toByteArray(Charsets.US_ASCII)
            )
        ) {
            throw BilpPackageReadException(PluginQuarantineReason.SIGNATURE_MISMATCH, "Package SHA-256 does not match the index")
        }
    }

    /**
     * 计算用于 `META-INF/BILP_SIG.json` 验签的整包条目规范摘要（包含除签名信封外的所有条目）。
     */
    fun computeSignableDigest(entries: Map<String, ByteArray>): String =
        computeEntriesDigest(
            entries.entries
                .filter { it.key != ENTRY_SIGNATURE }
                .map { (name, bytes) ->
                    Triple(
                        name,
                        bytes.size.toLong(),
                        sha256Hex(MessageDigest.getInstance("SHA-256").digest(bytes))
                    )
                }
        )

    /**
     * 计算不含 `manifest.json` 与 `META-INF/BILP_SIG.json` 的载荷内容摘要（供清单 `manifest.sha256` 绑定）。
     */
    fun computeContentDigest(entries: Map<String, ByteArray>): String =
        computeEntriesDigest(
            entries.entries
                .filter { it.key != ENTRY_SIGNATURE && it.key != ENTRY_MANIFEST }
                .map { (name, bytes) ->
                    Triple(
                        name,
                        bytes.size.toLong(),
                        sha256Hex(MessageDigest.getInstance("SHA-256").digest(bytes))
                    )
                }
        )

    private data class VerifiedSignatureOutcome(
        val signature: SignatureVerifyResult.Verified,
        val trustOrigin: PluginTrustOrigin,
        val rotationProof: BilpKeyRotationProof? = null
    )

    private data class ParsedManifest(
        val manifest: PluginManifest,
        val minModuleVersionCode: Long
    )

    private fun verifyResolvedEntries(
        verifiedEntries: List<VerifiedZipEntry>,
        packageSha256: String,
        hostVersionCode: Long,
        signerRegistry: TrustedSignerRegistry,
        apiLevel: Int,
        allowExternalSelfSigned: Boolean,
        revokedSignerSha256: Set<String> = emptySet(),
        moduleVersionCode: Long? = null,
        readBytesBounded: (VerifiedZipEntry, Int) -> ByteArray
    ): VerifiedBilpBundle {
        val entryByName = verifiedEntries.associateBy { it.name }
        val manifestMeta = entryByName[ENTRY_MANIFEST]
            ?: throw BilpVerifyException(PluginQuarantineReason.INVALID_PACKAGE, "Missing $ENTRY_MANIFEST")

        val manifestJson = String(
            readBytesBounded(manifestMeta, BilpPackageBudgets.MAX_MANIFEST_JSON_BYTES),
            Charsets.UTF_8
        )
        val parsedManifest = parseManifestWithCompat(manifestJson)
        val manifest = parsedManifest.manifest
        val minModuleVersionCode = parsedManifest.minModuleVersionCode
        validateManifestStrict(manifest)

        val verifiedOutcome = when (manifest.tier) {
            PluginTier.DECLARATIVE_BUNDLE -> verifyDeclarativeBoundaries(
                verifiedEntries = verifiedEntries,
                entryByName = entryByName,
                manifest = manifest,
                signerRegistry = signerRegistry,
                allowExternalSelfSigned = allowExternalSelfSigned,
                revokedSignerSha256 = revokedSignerSha256,
                readBytesBounded = readBytesBounded
            )
            PluginTier.SIGNED_CODE -> verifySignedCodeBoundaries(
                verifiedEntries = verifiedEntries,
                entryByName = entryByName,
                manifest = manifest,
                signerRegistry = signerRegistry,
                allowExternalSelfSigned = allowExternalSelfSigned,
                revokedSignerSha256 = revokedSignerSha256,
                readBytesBounded = readBytesBounded
            )
        }

        if (!PluginApiVersion.supportsRange(manifest.minApiLevel, manifest.maxApiLevel, apiLevel)) {
            throw BilpVerifyException(
                PluginQuarantineReason.API_LEVEL_INCOMPATIBLE,
                "Plugin '${manifest.id}' requires API level ${manifest.minApiLevel}..${manifest.maxApiLevel}, current=$apiLevel"
            )
        }
        if (hostVersionCode !in manifest.minHostVersionCode..manifest.maxHostVersionCode) {
            throw BilpVerifyException(
                PluginQuarantineReason.HOST_VERSION_INCOMPATIBLE,
                "Plugin '${manifest.id}' requires host version ${manifest.minHostVersionCode}..${manifest.maxHostVersionCode}, current=$hostVersionCode"
            )
        }
        if (moduleVersionCode != null && minModuleVersionCode > 0L && moduleVersionCode < minModuleVersionCode) {
            throw BilpVerifyException(
                PluginQuarantineReason.API_LEVEL_INCOMPATIBLE,
                "Plugin '${manifest.id}' requires module version >= $minModuleVersionCode, current=$moduleVersionCode"
            )
        }

        val payloadIndex = if (manifest.tier == PluginTier.SIGNED_CODE) {
            verifyPayloadIndexAndEntries(
                verifiedEntries = verifiedEntries,
                entryByName = entryByName,
                manifest = manifest,
                readBytesBounded = readBytesBounded
            )
        } else {
            null
        }

        val nativeLibs = if (manifest.tier == PluginTier.SIGNED_CODE) {
            verifyAndCollectNativeLibs(verifiedEntries, manifest, readBytesBounded)
        } else {
            emptyMap()
        }

        val hasDexCode = verifiedEntries.any {
            it.name.lowercase(Locale.ROOT).endsWith(".dex")
        }

        val settingsSchema = entryByName[ENTRY_SETTINGS_SCHEMA]?.let {
            parseSettingsSchema(String(readBytesBounded(it, MAX_JSON_ENTRY_BYTES), Charsets.UTF_8), manifest.id)
        }
        val filterRules = entryByName[ENTRY_FILTER_RULES]?.let {
            parseFilterRules(String(readBytesBounded(it, MAX_JSON_ENTRY_BYTES), Charsets.UTF_8))
        }
        val adaptPatches = entryByName[ENTRY_ADAPT_PATCHES]?.let {
            parseAdaptPatches(String(readBytesBounded(it, MAX_JSON_ENTRY_BYTES), Charsets.UTF_8))
        }
        val dexQueries = entryByName[ENTRY_DEX_QUERIES]?.let {
            parseDexQueries(String(readBytesBounded(it, MAX_JSON_ENTRY_BYTES), Charsets.UTF_8))
        }.orEmpty()
        val semanticTemplates = entryByName[ENTRY_SEMANTIC_TEMPLATES]?.let {
            parseSemanticTemplates(String(readBytesBounded(it, MAX_JSON_ENTRY_BYTES), Charsets.UTF_8))
        }.orEmpty()
        val themeRecipe = entryByName[ENTRY_THEME_RECIPE]?.let {
            parseThemeRecipe(String(readBytesBounded(it, MAX_JSON_ENTRY_BYTES), Charsets.UTF_8))
        }

        return VerifiedBilpBundle(
            manifest = manifest,
            packageSha256 = packageSha256,
            settingsSchema = settingsSchema,
            filterRules = filterRules,
            adaptPatches = adaptPatches,
            dexQueries = dexQueries,
            semanticTemplates = semanticTemplates,
            themeRecipe = themeRecipe,
            verifiedNativeLibs = nativeLibs,
            hasDexCode = hasDexCode,
            verifiedSignerKeyId = verifiedOutcome?.signature?.signerKeyId,
            verifiedPublicKeySha256 = verifiedOutcome?.signature?.publicKeySha256?.lowercase(Locale.ROOT),
            trustOrigin = verifiedOutcome?.trustOrigin ?: PluginTrustOrigin.UNSIGNED_DECLARATIVE,
            formatVersion = if (payloadIndex != null) 2 else 1,
            payloadIndex = payloadIndex,
            verifiedRotationProof = verifiedOutcome?.rotationProof,
            minModuleVersionCode = minModuleVersionCode
        )
    }

    private fun verifyZipHeaderBytes(bytes: ByteArray) {
        if (bytes.size < 4 ||
            bytes[0] != 0x50.toByte() ||
            bytes[1] != 0x4B.toByte() ||
            !((bytes[2] == 0x03.toByte() && bytes[3] == 0x04.toByte()) ||
                (bytes[2] == 0x05.toByte() && bytes[3] == 0x06.toByte()))
        ) {
            throw BilpVerifyException(
                PluginQuarantineReason.INVALID_PACKAGE,
                "Archive verification failed: invalid ZIP header"
            )
        }
    }

    private fun scanZipWithSha256(
        archiveLength: Long,
        maxTotalBytes: Long,
        maxEntries: Int,
        openStream: () -> InputStream
    ): Pair<List<VerifiedZipEntry>, Map<String, ByteArray>> {
        val verified = ArrayList<VerifiedZipEntry>()
        val capturedBytes = HashMap<String, ByteArray>()
        val seenNames = HashSet<String>()
        val buffer = ByteArray(64 * 1024)
        val digest = MessageDigest.getInstance("SHA-256")
        var entryCount = 0
        var totalBytes = 0L

        try {
            ZipInputStream(openStream()).use { zis ->
                while (true) {
                    val entry = zis.nextEntry ?: break
                    entryCount++
                    require(entryCount <= maxEntries) {
                        "Zip entry count exceeds limit $maxEntries"
                    }
                    val name = entry.name
                    require(seenNames.add(name)) { "Duplicate zip entry: $name" }
                    if (entry.isDirectory) {
                        validateZipDirectoryName(name)
                        zis.closeEntry()
                        continue
                    }
                    val (entryMeta, captured) = drainAndVerifyEntry(
                        name = name,
                        declaredSize = entry.size,
                        compressedSize = entry.compressedSize,
                        archiveLength = archiveLength,
                        entryInput = zis,
                        totalBytesSoFar = totalBytes,
                        maxTotalBytes = maxTotalBytes,
                        buffer = buffer,
                        digest = digest
                    )
                    zis.closeEntry()
                    val resolvedDeclaredSize = entry.size
                    if (resolvedDeclaredSize >= 0L) {
                        require(entryMeta.size == resolvedDeclaredSize) {
                            "Zip entry $name size mismatch: actual=${entryMeta.size} declared=$resolvedDeclaredSize"
                        }
                    }
                    totalBytes += entryMeta.size
                    verified += entryMeta
                    if (captured != null) {
                        capturedBytes[name] = captured
                    }
                }
            }
        } catch (ex: BilpVerifyException) {
            throw ex
        } catch (err: Throwable) {
            throw BilpVerifyException(
                PluginQuarantineReason.INVALID_PACKAGE,
                "Archive verification failed: ${err.message}",
                err
            )
        }
        return verified to capturedBytes
    }

    private fun scanZipFileWithSha256(
        packageFile: File,
        archiveLength: Long,
        maxTotalBytes: Long,
        maxEntries: Int
    ): Pair<List<VerifiedZipEntry>, Map<String, ByteArray>> {
        val verified = ArrayList<VerifiedZipEntry>()
        val capturedBytes = HashMap<String, ByteArray>()
        val seenNames = HashSet<String>()
        val buffer = ByteArray(64 * 1024)
        val digest = MessageDigest.getInstance("SHA-256")
        var entryCount = 0
        var totalBytes = 0L

        try {
            ZipFile(packageFile).use { zip ->
                val entries = zip.entries()
                while (entries.hasMoreElements()) {
                    val entry = entries.nextElement()
                    entryCount++
                    require(entryCount <= maxEntries) {
                        "Zip entry count exceeds limit $maxEntries"
                    }
                    val name = entry.name
                    require(seenNames.add(name)) { "Duplicate zip entry: $name" }
                    if (entry.isDirectory) {
                        validateZipDirectoryName(name)
                        continue
                    }
                    val (entryMeta, captured) = zip.getInputStream(entry).use { entryInput ->
                        drainAndVerifyEntry(
                            name = name,
                            declaredSize = entry.size,
                            compressedSize = entry.compressedSize,
                            archiveLength = archiveLength,
                            entryInput = entryInput,
                            totalBytesSoFar = totalBytes,
                            maxTotalBytes = maxTotalBytes,
                            buffer = buffer,
                            digest = digest
                        )
                    }
                    totalBytes += entryMeta.size
                    verified += entryMeta
                    if (captured != null) {
                        capturedBytes[name] = captured
                    }
                }
            }
        } catch (ex: BilpVerifyException) {
            throw ex
        } catch (err: Throwable) {
            throw BilpVerifyException(
                PluginQuarantineReason.INVALID_PACKAGE,
                "Archive verification failed: ${err.message}",
                err
            )
        }
        return verified to capturedBytes
    }

    private fun validateZipDirectoryName(name: String) {
        require(name.endsWith("/")) { "Invalid zip directory entry: $name" }
        val trimmed = name.dropLast(1)
        require(trimmed.isNotEmpty() && ArchiveVerifier.isSafeRelativePath(trimmed)) {
            "Unsafe zip directory path: $name"
        }
    }

    private fun drainAndVerifyEntry(
        name: String,
        declaredSize: Long,
        compressedSize: Long,
        archiveLength: Long,
        entryInput: InputStream,
        totalBytesSoFar: Long,
        maxTotalBytes: Long,
        buffer: ByteArray,
        digest: MessageDigest
    ): Pair<VerifiedZipEntry, ByteArray?> {
        require(ArchiveVerifier.isSafeRelativePath(name)) { "Unsafe zip entry path: $name" }
        val maxEntryBytes = maxEntryBytesForName(name)
        if (declaredSize >= 0L) {
            require(declaredSize <= maxEntryBytes) {
                "Zip entry $name declared size $declaredSize exceeds $maxEntryBytes"
            }
        }
        val captureLimit = captureMaxBytesForEntry(name)
        val captureOut = if (captureLimit > 0) ByteArrayOutputStream() else null
        val isV2PayloadSo = isV2PayloadSoEntry(name)
        val elfAbi = if (isV2PayloadSo) extractV2NativeAbi(name) else null
        var elfMetadata = elfAbi?.let { Elf16KbVerifier.StreamMetadata(is64Bit = it == "arm64-v8a") }
        var elfMemOut: ByteArrayOutputStream? = null
        var elfTempFile: Path? = null
        var elfTempOut: BufferedOutputStream? = null

        fun appendStagedElf(offset: Int, count: Int) {
            val memory = checkNotNull(elfMemOut)
            if (elfTempOut == null && memory.size() + count <= V2_IN_MEMORY_ELF_VERIFY_THRESHOLD) {
                memory.write(buffer, offset, count)
                return
            }
            val staged = elfTempOut ?: run {
                val tempPath = Files.createTempFile("bilp-v2-so-", ".tmp")
                elfTempFile = tempPath
                val output = BufferedOutputStream(Files.newOutputStream(tempPath))
                elfTempOut = output
                memory.writeTo(output)
                memory.reset()
                output
            }
            staged.write(buffer, offset, count)
        }

        digest.reset()
        var entryBytes = 0L
        var runningTotal = totalBytesSoFar
        try {
            while (true) {
                val remainingEntry = maxEntryBytes - entryBytes
                val remainingTotal = maxTotalBytes - runningTotal
                val remaining = minOf(remainingEntry, remainingTotal)
                val maxRead = if (remaining < buffer.size.toLong()) (remaining + 1L).toInt() else buffer.size
                val count = entryInput.read(buffer, 0, maxRead)
                if (count < 0) break
                if (count == 0) continue
                entryBytes += count.toLong()
                runningTotal += count.toLong()
                require(entryBytes <= maxEntryBytes) {
                    "Zip entry $name exceeds maxEntryBytes=$maxEntryBytes"
                }
                require(runningTotal <= maxTotalBytes) {
                    "Zip archive exceeds maxTotalBytes=$maxTotalBytes"
                }
                digest.update(buffer, 0, count)
                if (captureOut != null) {
                    require(entryBytes <= captureLimit.toLong()) {
                        "Entry '$name' exceeds max size $captureLimit"
                    }
                    captureOut.write(buffer, 0, count)
                }
                val metadata = elfMetadata
                if (metadata != null) {
                    val uncollected = metadata.append(buffer, count)
                    if (uncollected != null) {
                        elfMemOut = ByteArrayOutputStream().also(metadata::writePrefixTo)
                        elfMetadata = null
                        appendStagedElf(uncollected, count - uncollected)
                    }
                } else if (elfMemOut != null) {
                    appendStagedElf(0, count)
                }
            }
            elfTempOut?.close()
            elfTempOut = null

            if (declaredSize >= 0L) {
                require(entryBytes == declaredSize) {
                    "Zip entry $name size mismatch: actual=$entryBytes declared=$declaredSize"
                }
            }
            if (compressedSize >= 0L) {
                require(compressedSize <= archiveLength) {
                    "Invalid compressed size for $name: $compressedSize"
                }
                if (entryBytes > 0L) {
                    require(compressedSize > 0L) {
                        "Zip entry $name has non-empty payload with compressedSize=$compressedSize"
                    }
                    if (entryBytes >= MIN_COMPRESSION_RATIO_CHECK_BYTES) {
                        val ratio = entryBytes.toDouble() / compressedSize.toDouble()
                        require(ratio <= BilpPackageBudgets.MAX_COMPRESSION_RATIO) {
                            "Zip entry $name compression ratio $ratio exceeds ${BilpPackageBudgets.MAX_COMPRESSION_RATIO}"
                        }
                    }
                }
            }
            if (isV2PayloadSo) {
                StartupTrace.measure("plugin.package.elf") {
                    verifyV2PayloadSoElf(name, elfAbi, elfMetadata, elfMemOut, elfTempFile)
                }
            }
        } finally {
            runCatching { elfTempOut?.close() }
            elfTempFile?.let { tmp -> runCatching { Files.deleteIfExists(tmp) } }
        }

        val entrySha = sha256Hex(digest.digest())
        val meta = VerifiedZipEntry(
            name = name,
            size = entryBytes,
            compressedSize = compressedSize.coerceAtLeast(0L),
            sha256 = entrySha
        )
        return meta to captureOut?.toByteArray()
    }

    private fun isV2PayloadSoEntry(name: String): Boolean =
        name.startsWith(PAYLOADS_PREFIX) && name.lowercase(Locale.ROOT).endsWith(".so")

    private fun maxEntryBytesForName(name: String): Long {
        val lower = name.lowercase(Locale.ROOT)
        return when {
            name == ENTRY_MANIFEST -> BilpPackageBudgets.MAX_MANIFEST_JSON_BYTES.toLong()
            name == ENTRY_SIGNATURE ||
                name == ENTRY_EXTERNAL_SIGNER ||
                name == ENTRY_KEY_ROTATION -> PluginSignatureVerifier.MAX_ENVELOPE_BYTES.toLong()
            name in JSON_ENTRY_NAMES -> MAX_JSON_ENTRY_BYTES.toLong()
            lower.endsWith(".dex") -> BilpPackageBudgets.MAX_DEX_ENTRY_BYTES.toLong()
            lower.endsWith(".so") -> BilpPackageBudgets.MAX_NATIVE_ENTRY_BYTES
            name.startsWith(PAYLOADS_PREFIX) -> BilpPackageBudgets.MAX_MODEL_ENTRY_BYTES
            else -> SIGNED_CODE_ZIP_LIMITS.maxEntryBytes
        }
    }

    private fun captureMaxBytesForEntry(name: String): Int = when {
        name == ENTRY_SIGNATURE ||
            name == ENTRY_EXTERNAL_SIGNER ||
            name == ENTRY_KEY_ROTATION -> PluginSignatureVerifier.MAX_ENVELOPE_BYTES
        name in JSON_ENTRY_NAMES -> MAX_JSON_ENTRY_BYTES
        !name.startsWith(PAYLOADS_PREFIX) && name.lowercase(Locale.ROOT).endsWith(".so") ->
            SIGNED_CODE_ZIP_LIMITS.maxEntryBytes.toInt()
        else -> 0
    }

    private fun readCapturedEntryBytes(
        capturedBytes: Map<String, ByteArray>,
        meta: VerifiedZipEntry,
        maxBytes: Int
    ): ByteArray {
        if (meta.size > maxBytes.toLong()) {
            throw BilpVerifyException(
                PluginQuarantineReason.INVALID_PACKAGE,
                "Entry '${meta.name}' exceeds max size $maxBytes"
            )
        }
        val bytes = capturedBytes[meta.name]
            ?: throw BilpVerifyException(PluginQuarantineReason.INVALID_PACKAGE, "Missing entry ${meta.name}")
        if (bytes.size.toLong() != meta.size) {
            throw BilpVerifyException(
                PluginQuarantineReason.INVALID_PACKAGE,
                "Entry '${meta.name}' size mismatch"
            )
        }
        return bytes
    }

    private fun validateManifestStrict(manifest: PluginManifest) {
        if (manifest.tier == PluginTier.DECLARATIVE_BUNDLE &&
            PluginPermission.L3_NATIVE_OR_PRIVILEGED in manifest.permissions
        ) {
            throw BilpVerifyException(
                PluginQuarantineReason.PERMISSION_DENIED,
                "DECLARATIVE_BUNDLE '${manifest.id}' cannot request L3_NATIVE_OR_PRIVILEGED"
            )
        }
        val errors = manifest.validate()
        if (errors.isNotEmpty()) {
            throw BilpVerifyException(
                PluginQuarantineReason.INVALID_PACKAGE,
                "Invalid manifest for '${manifest.id}': ${errors.joinToString("; ")}"
            )
        }
    }

    private fun verifyDeclarativeBoundaries(
        verifiedEntries: List<VerifiedZipEntry>,
        entryByName: Map<String, VerifiedZipEntry>,
        manifest: PluginManifest,
        signerRegistry: TrustedSignerRegistry,
        allowExternalSelfSigned: Boolean,
        revokedSignerSha256: Set<String> = emptySet(),
        readBytesBounded: (VerifiedZipEntry, Int) -> ByteArray
    ): VerifiedSignatureOutcome? {
        if (manifest.entryClass != null) {
            throw BilpVerifyException(
                PluginQuarantineReason.INVALID_PACKAGE,
                "DECLARATIVE_BUNDLE must have null entryClass"
            )
        }
        val tierBLimits = ZipLimits.TIER_B_DEFAULTS
        if (verifiedEntries.size > tierBLimits.maxEntries) {
            throw BilpVerifyException(
                PluginQuarantineReason.INVALID_PACKAGE,
                "DECLARATIVE_BUNDLE entry count ${verifiedEntries.size} exceeds ${tierBLimits.maxEntries}"
            )
        }
        var totalBytes = 0L
        for (entry in verifiedEntries) {
            if (entry.size > tierBLimits.maxEntryBytes) {
                throw BilpVerifyException(
                    PluginQuarantineReason.INVALID_PACKAGE,
                    "DECLARATIVE_BUNDLE entry '${entry.name}' size ${entry.size} exceeds ${tierBLimits.maxEntryBytes}"
                )
            }
            totalBytes += entry.size
            if (totalBytes > tierBLimits.maxTotalBytes) {
                throw BilpVerifyException(
                    PluginQuarantineReason.INVALID_PACKAGE,
                    "DECLARATIVE_BUNDLE total size exceeds ${tierBLimits.maxTotalBytes}"
                )
            }
            val lower = entry.name.lowercase(Locale.ROOT)
            if (entry.name == ENTRY_PAYLOAD_INDEX || entry.name.startsWith(PAYLOADS_PREFIX)) {
                throw BilpVerifyException(
                    PluginQuarantineReason.PERMISSION_DENIED,
                    "DECLARATIVE_BUNDLE forbids v2 executable/native payloads '${entry.name}'"
                )
            }
            if (TIER_B_FORBIDDEN_EXTENSIONS.any { lower.endsWith(it) }) {
                throw BilpVerifyException(
                    PluginQuarantineReason.PERMISSION_DENIED,
                    "DECLARATIVE_BUNDLE forbids executable/native entry '${entry.name}'"
                )
            }
        }
        val sigEntry = entryByName[ENTRY_SIGNATURE]
        val verifiedSig = if (sigEntry != null || manifest.publicKeySha256 != null) {
            verifySignatureBinding(
                verifiedEntries = verifiedEntries,
                entryByName = entryByName,
                sigEntry = sigEntry,
                manifest = manifest,
                signerRegistry = signerRegistry,
                allowExternalSelfSigned = allowExternalSelfSigned,
                revokedSignerSha256 = revokedSignerSha256,
                readBytesBounded = readBytesBounded
            )
        } else {
            null
        }
        verifyOptionalContentDigest(verifiedEntries, manifest)
        return verifiedSig
    }

    private fun verifySignedCodeBoundaries(
        verifiedEntries: List<VerifiedZipEntry>,
        entryByName: Map<String, VerifiedZipEntry>,
        manifest: PluginManifest,
        signerRegistry: TrustedSignerRegistry,
        allowExternalSelfSigned: Boolean,
        revokedSignerSha256: Set<String> = emptySet(),
        readBytesBounded: (VerifiedZipEntry, Int) -> ByteArray
    ): VerifiedSignatureOutcome {
        val sigEntry = entryByName[ENTRY_SIGNATURE]
            ?: throw BilpVerifyException(
                PluginQuarantineReason.SIGNATURE_MISMATCH,
                "SIGNED_CODE plugin '${manifest.id}' missing $ENTRY_SIGNATURE"
            )
        val verifiedSig = verifySignatureBinding(
            verifiedEntries = verifiedEntries,
            entryByName = entryByName,
            sigEntry = sigEntry,
            manifest = manifest,
            signerRegistry = signerRegistry,
            allowExternalSelfSigned = allowExternalSelfSigned,
            revokedSignerSha256 = revokedSignerSha256,
            readBytesBounded = readBytesBounded
        )
        verifyOptionalContentDigest(verifiedEntries, manifest)
        for (entry in verifiedEntries) {
            val lower = entry.name.lowercase(Locale.ROOT)
            if (lower.endsWith(".apk") || lower.endsWith(".jar")) {
                throw BilpVerifyException(
                    PluginQuarantineReason.INVALID_PACKAGE,
                    "Nested APK/JAR entry is forbidden in .bilp: ${entry.name}"
                )
            }
        }
        return verifiedSig
    }

    private fun verifyPayloadIndexAndEntries(
        verifiedEntries: List<VerifiedZipEntry>,
        entryByName: Map<String, VerifiedZipEntry>,
        manifest: PluginManifest,
        readBytesBounded: (VerifiedZipEntry, Int) -> ByteArray
    ): BilpPayloadIndex? {
        val indexEntry = entryByName[ENTRY_PAYLOAD_INDEX]
        val zipPayloads = verifiedEntries.filter { it.name.startsWith(PAYLOADS_PREFIX) }
        if (indexEntry == null) {
            if (zipPayloads.isNotEmpty()) {
                throw BilpVerifyException(
                    PluginQuarantineReason.INVALID_PACKAGE,
                    "v2 payload entries require $ENTRY_PAYLOAD_INDEX"
                )
            }
            if (verifiedEntries.size > SIGNED_CODE_ZIP_LIMITS.maxEntries) {
                throw BilpVerifyException(
                    PluginQuarantineReason.INVALID_PACKAGE,
                    "v1 package entry count ${verifiedEntries.size} exceeds ${SIGNED_CODE_ZIP_LIMITS.maxEntries}"
                )
            }
            var totalBytes = 0L
            for (entry in verifiedEntries) {
                totalBytes += entry.size
                if (totalBytes > MAX_PACKAGE_FILE_BYTES) {
                    throw BilpVerifyException(
                        PluginQuarantineReason.INVALID_PACKAGE,
                        "v1 package uncompressed size exceeds $MAX_PACKAGE_FILE_BYTES"
                    )
                }
            }
            return null
        }

        val indexJson = String(readBytesBounded(indexEntry, MAX_JSON_ENTRY_BYTES), Charsets.UTF_8)
        val payloadIndex = invalidOnError(ENTRY_PAYLOAD_INDEX) {
            BilpPayloadIndexCodec.decodeJson(indexJson)
        }
        val zipPayloadByName = zipPayloads.associateBy { it.name }
        val indexedByPath = payloadIndex.entries.associateBy { it.path }

        for (entry in payloadIndex.entries) {
            val zipMeta = zipPayloadByName[entry.path]
                ?: throw BilpVerifyException(
                    PluginQuarantineReason.INVALID_PACKAGE,
                    "Missing payload entry '${entry.path}' declared in $ENTRY_PAYLOAD_INDEX"
                )
            if (zipMeta.size != entry.size ||
                !MessageDigest.isEqual(
                    zipMeta.sha256.lowercase(Locale.ROOT).toByteArray(Charsets.US_ASCII),
                    entry.sha256.lowercase(Locale.ROOT).toByteArray(Charsets.US_ASCII)
                )
            ) {
                throw BilpVerifyException(
                    PluginQuarantineReason.SIGNATURE_MISMATCH,
                    "Payload digest or size mismatch for '${entry.path}'"
                )
            }
        }
        for (zipPath in zipPayloadByName.keys) {
            if (zipPath !in indexedByPath) {
                throw BilpVerifyException(
                    PluginQuarantineReason.INVALID_PACKAGE,
                    "Undeclared payload entry '$zipPath' not present in $ENTRY_PAYLOAD_INDEX"
                )
            }
        }
        if (payloadIndex.hasNativeEntries() &&
            manifest.permissions.none { it.includes(PluginPermission.L3_NATIVE_OR_PRIVILEGED) }
        ) {
            throw BilpVerifyException(
                PluginQuarantineReason.PERMISSION_DENIED,
                "Native payload entries require ${PluginPermission.L3_NATIVE_OR_PRIVILEGED} permission"
            )
        }
        return payloadIndex
    }

    private fun verifySignatureBinding(
        verifiedEntries: List<VerifiedZipEntry>,
        entryByName: Map<String, VerifiedZipEntry>,
        sigEntry: VerifiedZipEntry?,
        manifest: PluginManifest,
        signerRegistry: TrustedSignerRegistry,
        allowExternalSelfSigned: Boolean,
        revokedSignerSha256: Set<String> = emptySet(),
        readBytesBounded: (VerifiedZipEntry, Int) -> ByteArray
    ): VerifiedSignatureOutcome {
        if (sigEntry == null) {
            throw BilpVerifyException(
                PluginQuarantineReason.SIGNATURE_MISMATCH,
                "Missing $ENTRY_SIGNATURE for '${manifest.id}'"
            )
        }
        val normalizedRevoked = revokedSignerSha256.mapTo(HashSet()) { it.lowercase(Locale.ROOT) }
        val sigJson = String(readBytesBounded(sigEntry, PluginSignatureVerifier.MAX_ENVELOPE_BYTES), Charsets.UTF_8)
        val signableDigest = computeEntriesDigest(
            verifiedEntries
                .filter { it.name != ENTRY_SIGNATURE }
                .map { Triple(it.name, it.size, it.sha256) }
        )
        val officialResult = signerRegistry.verifySignature(signableDigest, sigJson)
        val (verified, trustOrigin, rotationProof) = when (officialResult) {
            is SignatureVerifyResult.Verified -> {
                Triple(officialResult, PluginTrustOrigin.OFFICIAL_SIGNED, null)
            }
            is SignatureVerifyResult.Rejected -> {
                val rotationEntry = entryByName[ENTRY_KEY_ROTATION]
                if (rotationEntry != null) {
                    val rotation = BilpKeyRotationVerifier.verifyRotation(
                        rawJson = String(
                            readBytesBounded(rotationEntry, PluginSignatureVerifier.MAX_ENVELOPE_BYTES),
                            Charsets.UTF_8
                        ),
                        expectedPluginId = manifest.id,
                        currentVersionCode = manifest.versionCode,
                        signerRegistry = signerRegistry,
                        revokedSignerSha256 = normalizedRevoked,
                        allowExternalSelfSigned = allowExternalSelfSigned
                    )
                    val rotResult = TrustedSignerRegistry(listOf(rotation.proof.toNewTrustedSigner()))
                        .verifySignature(signableDigest, sigJson)
                    if (rotResult !is SignatureVerifyResult.Verified) {
                        val detail = (rotResult as? SignatureVerifyResult.Rejected)?.detail ?: "rotation verify failed"
                        throw BilpVerifyException(
                            PluginQuarantineReason.SIGNATURE_MISMATCH,
                            "Rotated key signature rejected for '${manifest.id}': $detail"
                        )
                    }
                    Triple(rotResult, rotation.trustOrigin, rotation.proof)
                } else {
                    val signerEntry = entryByName[ENTRY_EXTERNAL_SIGNER]
                    if (!allowExternalSelfSigned || signerEntry == null) {
                        throw BilpVerifyException(
                            officialResult.reason,
                            "Signature verification rejected for '${manifest.id}': ${officialResult.detail}"
                        )
                    }
                    val lowerId = manifest.id.lowercase(Locale.ROOT)
                    if (lowerId.startsWith("com.bilab.") ||
                        lowerId == "com.bilab" ||
                        lowerId.startsWith("com.bilibili_innocent_lab.") ||
                        lowerId == "com.bilibili_innocent_lab"
                    ) {
                        throw BilpVerifyException(
                            PluginQuarantineReason.SIGNATURE_MISMATCH,
                            "External publisher cannot claim reserved official plugin id '${manifest.id}'"
                        )
                    }
                    val externalSigner = parseExternalSignerDescriptor(
                        String(readBytesBounded(signerEntry, PluginSignatureVerifier.MAX_ENVELOPE_BYTES), Charsets.UTF_8)
                    )
                    val extResult = TrustedSignerRegistry(listOf(externalSigner))
                        .verifySignature(signableDigest, sigJson)
                    if (extResult !is SignatureVerifyResult.Verified) {
                        val detail = (extResult as? SignatureVerifyResult.Rejected)?.detail ?: "external verify failed"
                        throw BilpVerifyException(
                            PluginQuarantineReason.SIGNATURE_MISMATCH,
                            "External publisher signature rejected for '${manifest.id}': $detail"
                        )
                    }
                    Triple(extResult, PluginTrustOrigin.EXTERNAL_SIGNED, null)
                }
            }
        }
        val expectedKeySha = manifest.publicKeySha256?.lowercase(Locale.ROOT)
        val actualKeySha = verified.publicKeySha256.lowercase(Locale.ROOT)
        if (expectedKeySha != null &&
            !MessageDigest.isEqual(
                actualKeySha.toByteArray(Charsets.US_ASCII),
                expectedKeySha.toByteArray(Charsets.US_ASCII)
            )
        ) {
            throw BilpVerifyException(
                PluginQuarantineReason.SIGNATURE_MISMATCH,
                "Manifest publicKeySha256 mismatch for '${manifest.id}'"
            )
        }
        return VerifiedSignatureOutcome(verified, trustOrigin, rotationProof)
    }

    private fun parseExternalSignerDescriptor(rawJson: String): TrustedSigner = try {
        val obj = JSONObject(rawJson)
        val keyId = reqString(obj, "keyId")
        val algorithm = reqString(obj, "algorithm")
        require(algorithm in TrustedSignerRegistry.SUPPORTED_ALGORITHMS) {
            "Unsupported external signer algorithm '$algorithm'"
        }
        val publicKeyBase64 = reqString(obj, "publicKeyBase64")
        val declaredSha = reqString(obj, "publicKeySha256").lowercase(Locale.ROOT)
        require(SHA256_HEX_REGEX.matches(declaredSha)) {
            "Invalid external signer publicKeySha256"
        }
        val decodedPub = Base64.getDecoder().decode(publicKeyBase64)
        val computedSha = PluginSignatureVerifier.computePublicKeySha256(decodedPub)
        require(
            MessageDigest.isEqual(
                computedSha.toByteArray(Charsets.US_ASCII),
                declaredSha.toByteArray(Charsets.US_ASCII)
            )
        ) {
            "External signer publicKeySha256 mismatch against publicKeyBase64"
        }
        TrustedSigner(
            keyId = keyId,
            algorithm = algorithm,
            publicKeyBase64 = publicKeyBase64,
            publicKeySha256 = computedSha
        )
    } catch (e: BilpVerifyException) {
        throw e
    } catch (e: Throwable) {
        throw BilpVerifyException(
            PluginQuarantineReason.SIGNATURE_MISMATCH,
            "Invalid $ENTRY_EXTERNAL_SIGNER: ${e.message}",
            e
        )
    }

    private fun verifyOptionalContentDigest(
        verifiedEntries: List<VerifiedZipEntry>,
        manifest: PluginManifest
    ) {
        val declaredSha = manifest.sha256?.lowercase(Locale.ROOT) ?: return
        val actualContentDigest = computeEntriesDigest(
            verifiedEntries
                .filter { it.name != ENTRY_SIGNATURE && it.name != ENTRY_MANIFEST }
                .map { Triple(it.name, it.size, it.sha256) }
        )
        if (!MessageDigest.isEqual(
                actualContentDigest.toByteArray(Charsets.US_ASCII),
                declaredSha.toByteArray(Charsets.US_ASCII)
            )
        ) {
            throw BilpVerifyException(
                PluginQuarantineReason.SIGNATURE_MISMATCH,
                "Manifest sha256 mismatch for '${manifest.id}'"
            )
        }
    }

    private fun verifyAndCollectNativeLibs(
        verifiedEntries: List<VerifiedZipEntry>,
        manifest: PluginManifest,
        readBytesBounded: (VerifiedZipEntry, Int) -> ByteArray
    ): Map<String, ByteArray> {
        val soEntries = verifiedEntries.filter {
            it.name.lowercase(Locale.ROOT).endsWith(".so") && !it.name.startsWith(PAYLOADS_PREFIX)
        }
        if (soEntries.isEmpty()) return emptyMap()

        val maxSoBytes = SIGNED_CODE_ZIP_LIMITS.maxEntryBytes.toInt()
        val result = linkedMapOf<String, ByteArray>()
        for (entry in soEntries) {
            val isArm64 = isSingleLibEntryUnder(entry.name, ARM64_SO_PREFIX)
            val isArmeabiV7a = isSingleLibEntryUnder(entry.name, ARMEABI_V7A_SO_PREFIX)
            if (!isArm64 && !isArmeabiV7a) {
                throw BilpVerifyException(
                    PluginQuarantineReason.INVALID_PACKAGE,
                    "Unsupported native library path '${entry.name}'; expected $ARM64_SO_PREFIX<name>.so or $ARMEABI_V7A_SO_PREFIX<name>.so"
                )
            }
            val bytes = readBytesBounded(entry, maxSoBytes)
            if (isArm64) {
                Elf16KbVerifier.verifyElf64PageAlignment(bytes, entry.name).getOrElse { err ->
                    throw BilpVerifyException(
                        PluginQuarantineReason.ELF_ALIGNMENT_INVALID,
                        "Native library '${entry.name}' failed 16KB ELF64 alignment check: ${err.message}",
                        err
                    )
                }
                verifyElfClassAndMachine(bytes, ELF_CLASS_64, ELF_MACHINE_AARCH64, entry.name)
            } else {
                Elf16KbVerifier.verifyElf32PageAlignment(bytes, entry.name).getOrElse { err ->
                    throw BilpVerifyException(
                        PluginQuarantineReason.ELF_ALIGNMENT_INVALID,
                        "Native library '${entry.name}' failed 4KB ELF32 alignment check: ${err.message}",
                        err
                    )
                }
                verifyElfClassAndMachine(bytes, ELF_CLASS_32, ELF_MACHINE_ARM, entry.name)
            }
            result[entry.name] = bytes
        }

        if (manifest.permissions.none { it.includes(PluginPermission.L3_NATIVE_OR_PRIVILEGED) }) {
            throw BilpVerifyException(
                PluginQuarantineReason.PERMISSION_DENIED,
                "Native libraries require ${PluginPermission.L3_NATIVE_OR_PRIVILEGED} permission"
            )
        }
        return result.toMap()
    }

    private fun isSingleLibEntryUnder(name: String, prefix: String): Boolean =
        name.startsWith(prefix) &&
            name.length > prefix.length &&
            !name.substring(prefix.length).contains('/')

    private fun verifyV2PayloadSoElf(
        entryName: String,
        abi: String?,
        metadata: Elf16KbVerifier.StreamMetadata?,
        memOut: ByteArrayOutputStream?,
        tempFile: Path?
    ) {
        if (abi == null) {
            throw BilpVerifyException(
                PluginQuarantineReason.INVALID_PACKAGE,
                "Unsupported v2 native library path '$entryName'; expected $PAYLOADS_PREFIX<capability>/(arm64-v8a|armeabi-v7a)/<name>.so"
            )
        }
        val fileObj = tempFile?.toFile()
        val memBytes = memOut?.takeIf { fileObj == null }?.toByteArray()
        val head20 = if (metadata != null) {
            metadata.machineHeader()
        } else if (fileObj != null) {
            ByteArray(20).also { buf ->
                Files.newInputStream(tempFile, NOFOLLOW_LINKS).use { input ->
                    var offset = 0
                    while (offset < buf.size) {
                        val read = input.read(buf, offset, buf.size - offset)
                        if (read < 0) break
                        offset += read
                    }
                    if (offset < 20) {
                        throw BilpVerifyException(
                            PluginQuarantineReason.ELF_ALIGNMENT_INVALID,
                            "Native library '$entryName' truncated before ELF e_machine"
                        )
                    }
                }
            }
        } else {
            memBytes!!
        }

        val is64Bit = abi == "arm64-v8a"
        val alignResult = metadata?.verify(entryName) ?: if (is64Bit) {
            if (fileObj != null) Elf16KbVerifier.verifyElf64FilePageAlignment(fileObj, entryName, BilpPackageBudgets.MAX_NATIVE_ENTRY_BYTES)
            else Elf16KbVerifier.verifyElf64PageAlignment(memBytes!!, entryName)
        } else {
            if (fileObj != null) Elf16KbVerifier.verifyElf32FilePageAlignment(fileObj, entryName, BilpPackageBudgets.MAX_NATIVE_ENTRY_BYTES)
            else Elf16KbVerifier.verifyElf32PageAlignment(memBytes!!, entryName)
        }
        alignResult.getOrElse { err ->
            val alignment = if (is64Bit) "16KB ELF64" else "4KB ELF32"
            throw BilpVerifyException(
                PluginQuarantineReason.ELF_ALIGNMENT_INVALID,
                "Native library '$entryName' failed $alignment alignment check: ${err.message}",
                err
            )
        }
        if (is64Bit) {
            verifyElfClassAndMachine(head20, ELF_CLASS_64, ELF_MACHINE_AARCH64, entryName)
        } else {
            verifyElfClassAndMachine(head20, ELF_CLASS_32, ELF_MACHINE_ARM, entryName)
        }
    }

    private fun extractV2NativeAbi(entryName: String): String? {
        val segments = entryName.split('/')
        if (segments.size != 4) return null
        if (segments[0] != "payloads") return null
        val abi = segments[2]
        return abi.takeIf { it == "arm64-v8a" || it == "armeabi-v7a" }
    }

    private fun verifyElfClassAndMachine(
        bytes: ByteArray,
        expectedClass: Int,
        expectedMachine: Int,
        entryName: String
    ) {
        if (bytes.size < 20) {
            throw BilpVerifyException(
                PluginQuarantineReason.ELF_ALIGNMENT_INVALID,
                "Native library '$entryName' truncated before ELF e_machine"
            )
        }
        val eiClass = bytes[4].toInt() and 0xFF
        val eMachine = (bytes[18].toInt() and 0xFF) or ((bytes[19].toInt() and 0xFF) shl 8)
        if (eiClass != expectedClass || eMachine != expectedMachine) {
            throw BilpVerifyException(
                PluginQuarantineReason.ELF_ALIGNMENT_INVALID,
                "Native library '$entryName' ELF architecture mismatch (EI_CLASS=$eiClass, e_machine=$eMachine)"
            )
        }
    }

    private fun parseManifestWithCompat(json: String): ParsedManifest = invalidOnError("manifest.json") {
        val obj = JSONObject(json)
        val id = reqString(obj, "id")
        val versionCode = reqInt(obj, "versionCode")
        val versionName = reqString(obj, "versionName")
        val displayName = reqString(obj, "displayName")
        val tierName = reqString(obj, "tier")
        val tier = PluginTier.entries.firstOrNull { it.name == tierName }
            ?: error("Unknown tier '$tierName'")
        val minApiLevel = optInt(obj, "minApiLevel", PluginApiVersion.CURRENT_API_LEVEL)
        val maxApiLevel = optInt(obj, "maxApiLevel", PluginApiVersion.CURRENT_API_LEVEL)
        val minHostVersionCode = optLong(obj, "minHostVersionCode", 0L)
        val maxHostVersionCode = optLong(obj, "maxHostVersionCode", Long.MAX_VALUE)
        val minModuleVersionCode = optLong(obj, "minModuleVersionCode", 0L)
        require(minModuleVersionCode >= 0L) {
            "minModuleVersionCode must be non-negative, got $minModuleVersionCode"
        }

        val permissions = linkedSetOf<PluginPermission>()
        if (obj.has("permissions") && !obj.isNull("permissions")) {
            val arr = obj.get("permissions") as? JSONArray ?: error("permissions must be array")
            for (i in 0 until arr.length()) {
                val pName = arr.opt(i) as? String ?: error("permission must be string")
                permissions += PluginPermission.entries.firstOrNull { it.name == pName }
                    ?: error("Unknown permission '$pName'")
            }
        }

        val capabilities = mutableListOf<PluginCapabilityDecl>()
        val capsSourceKey = when {
            obj.has("capabilities") && !obj.isNull("capabilities") -> "capabilities"
            obj.has("provides") && !obj.isNull("provides") -> "provides"
            else -> null
        }
        if (capsSourceKey != null) {
            val arr = obj.get(capsSourceKey) as? JSONArray ?: error("$capsSourceKey must be array")
            for (i in 0 until arr.length()) {
                val capObj = arr.opt(i) as? JSONObject ?: error("capability must be object")
                val localId = reqString(capObj, "localId")
                val capDisplayName = reqString(capObj, "displayName")
                val capPermName = reqString(capObj, "permission")
                val capPerm = PluginPermission.entries.firstOrNull { it.name == capPermName }
                    ?: error("Unknown capability permission '$capPermName'")
                capabilities += PluginCapabilityDecl(localId, capDisplayName, capPerm)
            }
        }

        val requires = mutableListOf<PluginCapabilityRequirement>()
        if (obj.has("requires") && !obj.isNull("requires")) {
            val arr = obj.get("requires") as? JSONArray ?: error("requires must be array")
            for (i in 0 until arr.length()) {
                val reqObj = arr.opt(i) as? JSONObject ?: error("requirement must be object")
                val capabilityId = reqString(reqObj, "capabilityId")
                val minVersion = optInt(reqObj, "minVersion", 1)
                val maxVersion = optInt(reqObj, "maxVersion", Int.MAX_VALUE)
                val accessModeName = optString(reqObj, "accessMode", PluginCapabilityAccessMode.OBSERVE.name)
                val accessMode = PluginCapabilityAccessMode.entries.firstOrNull { it.name == accessModeName }
                    ?: error("Unknown accessMode '$accessModeName'")
                val optional = optBoolean(reqObj, "optional", false)
                val processNames = optStringList(reqObj, "processes")
                val processes = if (processNames.isEmpty()) {
                    setOf(PluginProcessScope.MAIN)
                } else {
                    processNames.mapTo(linkedSetOf()) { procName ->
                        PluginProcessScope.entries.firstOrNull { it.name == procName }
                            ?: error("Unknown process scope '$procName'")
                    }
                }
                val timingName = optString(reqObj, "requestTiming", PluginCapabilityRequestTiming.INSTALL_TIME.name)
                val requestTiming = PluginCapabilityRequestTiming.entries.firstOrNull { it.name == timingName }
                    ?: error("Unknown requestTiming '$timingName'")
                requires += PluginCapabilityRequirement(
                    capabilityId = capabilityId,
                    versionRange = CapabilityVersionRange(minVersion, maxVersion),
                    accessMode = accessMode,
                    optional = optional,
                    processes = processes,
                    requestTiming = requestTiming
                )
            }
        }

        val targetProcessNames = optStringList(obj, "targetProcesses")
        val targetProcesses = if (targetProcessNames.isEmpty()) {
            setOf(PluginProcessScope.MAIN)
        } else {
            targetProcessNames.mapTo(linkedSetOf()) { procName ->
                PluginProcessScope.entries.firstOrNull { it.name == procName }
                    ?: error("Unknown targetProcess '$procName'")
            }
        }

        val entryClass = optNullableString(obj, "entryClass")
        val sha256 = optNullableString(obj, "sha256")
        val publicKeySha256 = optNullableString(obj, "publicKeySha256")

        ParsedManifest(
            manifest = PluginManifest(
                id = id,
                versionCode = versionCode,
                versionName = versionName,
                displayName = displayName,
                tier = tier,
                minApiLevel = minApiLevel,
                maxApiLevel = maxApiLevel,
                minHostVersionCode = minHostVersionCode,
                maxHostVersionCode = maxHostVersionCode,
                permissions = permissions,
                capabilities = capabilities,
                entryClass = entryClass,
                sha256 = sha256,
                publicKeySha256 = publicKeySha256,
                requires = requires,
                targetProcesses = targetProcesses
            ),
            minModuleVersionCode = minModuleVersionCode
        )
    }

    private fun parseSettingsSchema(json: String, expectedPluginId: String): PluginSettingSchema =
        invalidOnError(ENTRY_SETTINGS_SCHEMA) {
            val obj = JSONObject(json)
            val pluginId = reqString(obj, "pluginId")
            require(pluginId == expectedPluginId) {
                "settings_schema pluginId '$pluginId' does not match manifest id '$expectedPluginId'"
            }
            val schemaVersion = optInt(obj, "schemaVersion", 1)
            val fieldsArr = obj.get("fields") as? JSONArray ?: error("fields must be array")
            val fields = ArrayList<PluginSettingField>(fieldsArr.length())
            for (i in 0 until fieldsArr.length()) {
                val f = fieldsArr.opt(i) as? JSONObject ?: error("field must be object")
                val type = reqString(f, "type").lowercase(Locale.ROOT)
                val key = reqString(f, "key")
                val title = reqString(f, "title")
                val description = optString(f, "description", "")
                val exportPolicyName = optNullableString(f, "exportPolicy")
                val exportPolicy = if (exportPolicyName == null) {
                    PluginSettingExportPolicy.EXPORTABLE
                } else {
                    PluginSettingExportPolicy.entries.firstOrNull { it.name == exportPolicyName }
                        ?: error("Unknown exportPolicy '$exportPolicyName'")
                }
                fields += when (type) {
                    "bool", "boolean" -> PluginSettingField.BoolField(
                        key = key,
                        title = title,
                        defaultValue = optBoolean(f, "defaultValue", false),
                        description = description,
                        exportPolicy = exportPolicy
                    )
                    "int", "integer" -> PluginSettingField.IntField(
                        key = key,
                        title = title,
                        defaultValue = reqInt(f, "defaultValue"),
                        min = optInt(f, "min", Int.MIN_VALUE),
                        max = optInt(f, "max", Int.MAX_VALUE),
                        description = description,
                        exportPolicy = exportPolicy
                    )
                    "text", "string" -> PluginSettingField.TextField(
                        key = key,
                        title = title,
                        defaultValue = optString(f, "defaultValue", ""),
                        maxLength = optInt(f, "maxLength", PluginSettingField.TextField.DEFAULT_MAX_LENGTH),
                        description = description,
                        exportPolicy = exportPolicy
                    )
                    "enum" -> {
                        val optsArr = f.get("options") as? JSONArray ?: error("options must be array")
                        val options = (0 until optsArr.length()).map { idx ->
                            optsArr.opt(idx) as? String ?: error("enum option must be string")
                        }
                        val defaultValue = if (f.has("defaultValue") && !f.isNull("defaultValue")) {
                            reqString(f, "defaultValue")
                        } else {
                            options.firstOrNull().orEmpty()
                        }
                        PluginSettingField.EnumField(
                            key = key,
                            title = title,
                            options = options,
                            defaultValue = defaultValue,
                            description = description,
                            exportPolicy = exportPolicy
                        )
                    }
                    else -> error("Unsupported setting field type '$type'")
                }
            }
            PluginSettingSchema(pluginId = pluginId, fields = fields, schemaVersion = schemaVersion).also {
                it.requireValid()
                val isolatedKeys = HashSet<String>(it.fields.size)
                for (field in it.fields) {
                    val isolated = PluginSettingKeySpace.requireIsolatedKey(pluginId, field.key)
                    require(isolatedKeys.add(isolated)) {
                        "Duplicate isolated setting key '$isolated' from '${field.key}'"
                    }
                }
            }
        }

    private fun parseFilterRules(json: String): DeclarativeFilterRules = invalidOnError(ENTRY_FILTER_RULES) {
        val obj = JSONObject(json)
        val rulesetId = reqString(obj, "rulesetId")
        require(rulesetId.isNotBlank()) { "rulesetId must not be blank" }
        val version = optInt(obj, "version", 1)
        require(version > 0) { "filter_rules version must be positive" }
        val arr = obj.get("rules") as? JSONArray ?: error("rules must be array")
        val rules = ArrayList<FilterRuleEntry>(arr.length())
        for (i in 0 until arr.length()) {
            val r = arr.opt(i) as? JSONObject ?: error("rule must be object")
            val ruleId = reqString(r, "ruleId")
            require(ruleId.isNotBlank()) { "ruleId must not be blank" }
            val surfaceName = reqString(r, "surface")
            val surface = FilterSurface.entries.firstOrNull { it.name == surfaceName }
                ?: error("Unknown FilterSurface '$surfaceName'")
            val keywords = optStringList(r, "keywords")
            val blockedAuthors = optStringList(r, "blockedAuthors")
            val blockedAuthorIds = optLongSet(r, "blockedAuthorIds")
            val minWeight = if (r.has("minWeight") && !r.isNull("minWeight")) reqInt(r, "minWeight") else null
            val regexPattern = optNullableString(r, "regexPattern")
            if (regexPattern != null) {
                require(regexPattern.isNotEmpty() && regexPattern.length <= MAX_REGEX_PATTERN_LENGTH) {
                    "regexPattern length out of bounds"
                }
                Regex(regexPattern)
            }
            rules += FilterRuleEntry(
                ruleId = ruleId,
                surface = surface,
                keywords = keywords,
                blockedAuthors = blockedAuthors,
                blockedAuthorIds = blockedAuthorIds,
                minWeight = minWeight,
                regexPattern = regexPattern
            )
        }
        DeclarativeFilterRules(rulesetId = rulesetId, version = version, rules = rules)
    }

    private fun parseAdaptPatches(json: String): AdaptPatchTable = invalidOnError(ENTRY_ADAPT_PATCHES) {
        val obj = JSONObject(json)
        val tableId = reqString(obj, "tableId")
        require(tableId.isNotBlank()) { "tableId must not be blank" }
        val schemaVersion = optInt(obj, "schemaVersion", 1)
        require(schemaVersion > 0) { "adapt_patches schemaVersion must be positive" }
        val arr = obj.get("entries") as? JSONArray ?: error("entries must be array")
        val entries = ArrayList<AdaptPatchEntry>(arr.length())
        for (i in 0 until arr.length()) {
            val e = arr.opt(i) as? JSONObject ?: error("adapt entry must be object")
            val key = reqString(e, "key")
            val ownerClassName = reqString(e, "ownerClassName")
            val memberName = reqString(e, "memberName")
            require(key.isNotBlank() && ownerClassName.isNotBlank() && memberName.isNotBlank()) {
                "adapt patch entry fields must not be blank"
            }
            val descriptor = optString(e, "descriptor", "")
            val minHostVersionCode = optLong(e, "minHostVersionCode", 0L)
            val maxHostVersionCode = optLong(e, "maxHostVersionCode", Long.MAX_VALUE)
            require(minHostVersionCode in 0L..maxHostVersionCode) {
                "Invalid host version range in adapt patch '$key'"
            }
            entries += AdaptPatchEntry(
                key = key,
                ownerClassName = ownerClassName,
                memberName = memberName,
                descriptor = descriptor,
                minHostVersionCode = minHostVersionCode,
                maxHostVersionCode = maxHostVersionCode
            )
        }
        AdaptPatchTable(tableId = tableId, schemaVersion = schemaVersion, entries = entries)
    }

    private fun parseDexQueries(json: String): List<DexQuerySpec> = invalidOnError(ENTRY_DEX_QUERIES) {
        val trimmed = json.trim()
        val arr = when {
            trimmed.startsWith("[") -> JSONArray(trimmed)
            trimmed.startsWith("{") -> JSONObject(trimmed).get("queries") as? JSONArray
                ?: error("queries must be array")
            else -> error("dex_queries.json must be array or object with queries")
        }
        require(arr.length() <= DexQuerySpec.MAX_QUERIES_PER_PLUGIN) {
            "dex_queries count ${arr.length()} exceeds limit ${DexQuerySpec.MAX_QUERIES_PER_PLUGIN}"
        }
        val list = ArrayList<DexQuerySpec>(arr.length())
        val seenQueryIds = HashSet<String>()
        for (i in 0 until arr.length()) {
            val q = arr.opt(i) as? JSONObject ?: error("query must be object")
            val queryId = reqString(q, "queryId")
            require(seenQueryIds.add(queryId)) { "Duplicate queryId '$queryId'" }
            val spec = DexQuerySpec(
                queryId = queryId,
                withinPackages = optStringList(q, "withinPackages"),
                methodName = optNullableString(q, "methodName"),
                returnType = optNullableString(q, "returnType"),
                parameterTypes = if (q.has("parameterTypes") && !q.isNull("parameterTypes")) {
                    optStringList(q, "parameterTypes")
                } else {
                    null
                },
                requiredStrings = optStringList(q, "requiredStrings"),
                invokedMethods = optStringList(q, "invokedMethods"),
                uniqueOnly = optBoolean(q, "uniqueOnly", true)
            )
            val errs = spec.validate()
            require(errs.isEmpty()) { errs.joinToString("; ") }
            list += spec
        }
        list
    }

    private fun parseSemanticTemplates(json: String): List<SemanticTemplateRule> =
        invalidOnError(ENTRY_SEMANTIC_TEMPLATES) {
            val trimmed = json.trim()
            val arr = when {
                trimmed.startsWith("[") -> JSONArray(trimmed)
                trimmed.startsWith("{") -> JSONObject(trimmed).get("templates") as? JSONArray
                    ?: error("templates must be array")
                else -> error("semantic_templates.json must be array or object with templates")
            }
            val list = ArrayList<SemanticTemplateRule>(arr.length())
            for (i in 0 until arr.length()) {
                val t = arr.opt(i) as? JSONObject ?: error("template must be object")
                val templateId = reqString(t, "templateId")
                val surfaceName = reqString(t, "surface")
                val surface = FilterSurface.entries.firstOrNull { it.name == surfaceName }
                    ?: error("Unknown FilterSurface '$surfaceName'")
                val displayName = reqString(t, "displayName")
                val promptTemplate = reqString(t, "promptTemplate")
                require(templateId.isNotBlank() && displayName.isNotBlank() && promptTemplate.isNotBlank()) {
                    "semantic template fields must not be blank"
                }
                val maxInputChars = optInt(t, "maxInputChars", 1024)
                require(maxInputChars > 0) { "maxInputChars must be positive" }
                list += SemanticTemplateRule(
                    templateId = templateId,
                    surface = surface,
                    displayName = displayName,
                    promptTemplate = promptTemplate,
                    positiveHints = optStringList(t, "positiveHints"),
                    negativeHints = optStringList(t, "negativeHints"),
                    maxInputChars = maxInputChars
                )
            }
            list
        }

    private fun parseThemeRecipe(json: String): ThemeRecipe = invalidOnError(ENTRY_THEME_RECIPE) {
        val obj = JSONObject(json)
        val recipeId = reqString(obj, "recipeId")
        val displayName = reqString(obj, "displayName")
        require(recipeId.isNotBlank() && displayName.isNotBlank()) {
            "theme_recipe id and displayName must not be blank"
        }
        val cornerRadiusDp = optFloat(obj, "cornerRadiusDp", 16f)
        val backdropBlurDp = optFloat(obj, "backdropBlurDp", 0f)
        require(cornerRadiusDp.isFinite() && cornerRadiusDp >= 0f) { "invalid cornerRadiusDp" }
        require(backdropBlurDp.isFinite() && backdropBlurDp >= 0f) { "invalid backdropBlurDp" }
        ThemeRecipe(
            recipeId = recipeId,
            displayName = displayName,
            preferDark = optNullableBoolean(obj, "preferDark"),
            surfaceArgb = optNullableInt(obj, "surfaceArgb"),
            accentArgb = optNullableInt(obj, "accentArgb"),
            textPrimaryArgb = optNullableInt(obj, "textPrimaryArgb"),
            textSecondaryArgb = optNullableInt(obj, "textSecondaryArgb"),
            cornerRadiusDp = cornerRadiusDp,
            backdropBlurDp = backdropBlurDp
        )
    }

    private fun computeEntriesDigest(entries: List<Triple<String, Long, String>>): String {
        val sorted = entries.sortedBy { it.first }
        val canonical = ByteArrayOutputStream().use { baos ->
            DataOutputStream(baos).use { out ->
                out.writeInt(sorted.size)
                for ((name, size, entrySha256) in sorted) {
                    val nameBytes = name.toByteArray(Charsets.UTF_8)
                    out.writeInt(nameBytes.size)
                    out.write(nameBytes)
                    out.writeLong(size)
                    val shaBytes = entrySha256.lowercase(Locale.ROOT).toByteArray(Charsets.US_ASCII)
                    out.writeInt(shaBytes.size)
                    out.write(shaBytes)
                }
            }
            baos.toByteArray()
        }
        return sha256Hex(MessageDigest.getInstance("SHA-256").digest(canonical))
    }

    private inline fun <T> invalidOnError(label: String, block: () -> T): T = try {
        block()
    } catch (e: BilpVerifyException) {
        throw e
    } catch (e: Throwable) {
        throw BilpVerifyException(
            PluginQuarantineReason.INVALID_PACKAGE,
            "Invalid $label: ${e.message}",
            e
        )
    }

    private fun reqString(obj: JSONObject, key: String): String {
        require(obj.has(key) && !obj.isNull(key)) { "Missing required string '$key'" }
        return obj.get(key) as? String ?: error("Field '$key' must be string")
    }

    private fun optString(obj: JSONObject, key: String, defaultValue: String): String {
        if (!obj.has(key) || obj.isNull(key)) return defaultValue
        return obj.get(key) as? String ?: error("Field '$key' must be string")
    }

    private fun optNullableString(obj: JSONObject, key: String): String? {
        if (!obj.has(key) || obj.isNull(key)) return null
        return obj.get(key) as? String ?: error("Field '$key' must be string")
    }

    private fun reqInt(obj: JSONObject, key: String): Int {
        require(obj.has(key) && !obj.isNull(key)) { "Missing required int '$key'" }
        return exactInt(obj.get(key), key)
    }

    private fun optInt(obj: JSONObject, key: String, defaultValue: Int): Int {
        if (!obj.has(key) || obj.isNull(key)) return defaultValue
        return exactInt(obj.get(key), key)
    }

    private fun optNullableInt(obj: JSONObject, key: String): Int? {
        if (!obj.has(key) || obj.isNull(key)) return null
        return exactInt(obj.get(key), key)
    }

    private fun optLong(obj: JSONObject, key: String, defaultValue: Long): Long {
        if (!obj.has(key) || obj.isNull(key)) return defaultValue
        return when (val v = obj.get(key)) {
            is Int -> v.toLong()
            is Long -> v
            else -> error("Field '$key' must be integer/long")
        }
    }

    private fun optBoolean(obj: JSONObject, key: String, defaultValue: Boolean): Boolean {
        if (!obj.has(key) || obj.isNull(key)) return defaultValue
        return obj.get(key) as? Boolean ?: error("Field '$key' must be boolean")
    }

    private fun optNullableBoolean(obj: JSONObject, key: String): Boolean? {
        if (!obj.has(key) || obj.isNull(key)) return null
        return obj.get(key) as? Boolean ?: error("Field '$key' must be boolean")
    }

    private fun optFloat(obj: JSONObject, key: String, defaultValue: Float): Float {
        if (!obj.has(key) || obj.isNull(key)) return defaultValue
        return when (val v = obj.get(key)) {
            is Number -> v.toFloat()
            else -> error("Field '$key' must be number")
        }
    }

    private fun optStringList(obj: JSONObject, key: String): List<String> {
        if (!obj.has(key) || obj.isNull(key)) return emptyList()
        val arr = obj.get(key) as? JSONArray ?: error("Field '$key' must be array")
        return (0 until arr.length()).map { idx ->
            arr.opt(idx) as? String ?: error("Element $idx in '$key' must be string")
        }
    }

    private fun optLongSet(obj: JSONObject, key: String): Set<Long> {
        if (!obj.has(key) || obj.isNull(key)) return emptySet()
        val arr = obj.get(key) as? JSONArray ?: error("Field '$key' must be array")
        val set = linkedSetOf<Long>()
        for (i in 0 until arr.length()) {
            set += when (val v = arr.opt(i)) {
                is Int -> v.toLong()
                is Long -> v
                else -> error("Element $i in '$key' must be long")
            }
        }
        return set
    }

    private fun exactInt(value: Any?, key: String): Int = when (value) {
        is Int -> value
        is Long -> {
            require(value in Int.MIN_VALUE.toLong()..Int.MAX_VALUE.toLong()) { "Field '$key' out of Int range" }
            value.toInt()
        }
        else -> error("Field '$key' must be int")
    }

    private fun sha256Hex(bytes: ByteArray): String {
        val chars = CharArray(bytes.size * 2)
        for (i in bytes.indices) {
            val v = bytes[i].toInt() and 0xFF
            chars[i * 2] = HEX_DIGITS[v ushr 4]
            chars[i * 2 + 1] = HEX_DIGITS[v and 0x0F]
        }
        return String(chars)
    }
}

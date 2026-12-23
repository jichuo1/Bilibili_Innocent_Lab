// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.plugin.backup

import com.Bilibili_Innocent_Lab.xposedmodule.plugin.container.BilpVerifyException
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.container.PluginInstallRejectedException
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.container.PluginRepository
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.settings.PluginSettingsRestoreReport
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.settings.PluginSettingsStore
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.state.PluginInstallAction
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.state.PluginInstallOptions
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.state.PluginInstallRejectReason
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.state.PluginStoreSupport
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.payload.ArchiveVerifier
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.payload.SecurePayloadStore
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.payload.VerifiedZipEntry
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.payload.ZipLimits
import com.bilab.plugin.api.model.PluginApiVersion
import com.bilab.plugin.api.model.PluginManifest
import com.bilab.plugin.api.model.PluginQuarantineReason
import com.bilab.plugin.api.model.PluginTier
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.security.DigestOutputStream
import java.security.MessageDigest
import java.util.Collections
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

internal data class PluginBackupEntrySpec(
    val pluginId: String,
    val versionCode: Int,
    val versionName: String,
    val tier: PluginTier,
    val packageEntryName: String,
    val packageSha256: String,
    val packageSize: Long,
    val signerSha256: String? = null,
    val settingsEntryName: String? = null,
    val settingsSha256: String? = null,
    val settingsSchemaVersion: Int = 1
)

internal data class PluginBackupManifest(
    val schemaVersion: Int = CURRENT_SCHEMA_VERSION,
    val createdAtMs: Long,
    val plugins: List<PluginBackupEntrySpec>
) {
    companion object {
        const val CURRENT_SCHEMA_VERSION = 1
    }
}

internal data class PluginBackupInspection(
    val manifest: PluginBackupManifest,
    val zipEntries: List<VerifiedZipEntry>
)

internal enum class BackupRestorePluginStatus {
    RESTORED_DISABLED,
    KEPT_EXISTING_SETTINGS_RESTORED,
    BLOCKED,
    INVALID_ENTRY
}

internal data class BackupRestoreItemReport(
    val pluginId: String,
    val status: BackupRestorePluginStatus,
    val rejectReason: PluginInstallRejectReason? = null,
    val quarantineReason: PluginQuarantineReason? = null,
    val settingsReport: PluginSettingsRestoreReport? = null,
    val detail: String = ""
)

internal data class PluginBackupRestoreReport(
    val items: List<BackupRestoreItemReport>
)

/**
 * 原 `.bilp` 包导出与 `.bilpbak` 用户备份恢复协调器。
 *
 * 硬约束：
 * - `.bilpbak` 只包含通过校验的 `.bilp` 原包与 `EXPORTABLE` 插件设置原始快照，绝不含授权记录
 *   ([PluginGrantStore]) 或撤销/反回放记录 ([PluginRevocationStore])；
 * - 恢复安装的插件一律保持禁用且不继承/自动授予任何权限，防降级/防撤销绕过 fail-closed。
 */
internal object PluginBackupManager {
    const val ENTRY_BACKUP_MANIFEST = "backup_manifest.json"
    private const val PACKAGES_DIR_PREFIX = "packages/"
    private const val SETTINGS_DIR_PREFIX = "settings/"
    private const val MAX_BACKUP_MANIFEST_BYTES = 1024 * 1024
    private const val MAX_SETTINGS_ENTRY_BYTES = 2 * 1024 * 1024L

    private val BACKUP_ZIP_LIMITS = ZipLimits(
        maxEntries = 1024,
        maxEntryBytes = 160L * 1024L * 1024L,
        maxTotalBytes = 512L * 1024L * 1024L,
        maxCompressionRatio = 50.0,
        forbiddenExtensions = emptySet()
    )

    private val HEX_DIGITS = charArrayOf(
        '0', '1', '2', '3', '4', '5', '6', '7',
        '8', '9', 'a', 'b', 'c', 'd', 'e', 'f'
    )

    fun exportOriginalBilp(
        repo: PluginRepository,
        pluginId: String,
        destFile: File
    ): Result<File> = runCatching {
        require(PluginStoreSupport.isValidPluginId(pluginId)) { "Invalid pluginId '$pluginId'" }
        val (entry, sourceFile) = repo.exportablePackageFile(pluginId)
            ?: throw IllegalStateException("Verified non-revoked package not available for '$pluginId'")
        val parentDir = destFile.parentFile ?: throw IllegalArgumentException("Invalid destination path")
        if (!parentDir.exists()) {
            Files.createDirectories(parentDir.toPath())
        }
        val tmpFile = File(parentDir, ".${destFile.name}.export.tmp.${System.nanoTime()}")
        try {
            val md = MessageDigest.getInstance("SHA-256")
            Files.newInputStream(sourceFile.toPath(), NOFOLLOW_LINKS).use { input ->
                Files.newOutputStream(tmpFile.toPath()).use { out ->
                    DigestOutputStream(out, md).use { digestOut ->
                        val buf = ByteArray(16 * 1024)
                        while (true) {
                            val read = input.read(buf)
                            if (read < 0) break
                            if (read > 0) digestOut.write(buf, 0, read)
                        }
                    }
                }
            }
            val actualSha = sha256Hex(md.digest())
            check(actualSha == entry.packageSha256) {
                "Exported package sha256 mismatch for '$pluginId'"
            }
            moveReplacing(tmpFile, destFile)
            destFile
        } finally {
            runCatching { Files.deleteIfExists(tmpFile.toPath()) }
        }
    }

    fun exportBackupArchive(
        repo: PluginRepository,
        settingsStore: PluginSettingsStore,
        destFile: File,
        pluginIds: Set<String>? = null,
        hostVersionCode: Long,
        nowMs: Long = System.currentTimeMillis()
    ): Result<PluginBackupManifest> = runCatching {
        val parentDir = destFile.parentFile ?: throw IllegalArgumentException("Invalid destination path")
        if (!parentDir.exists()) {
            Files.createDirectories(parentDir.toPath())
        }
        val indexDoc = repo.exportIndexDocument()
        val selectedEntries = indexDoc.entries.filter { entry ->
            pluginIds == null || entry.pluginId in pluginIds
        }.sortedBy { it.pluginId }

        val tmpFile = File(parentDir, ".${destFile.name}.bak.tmp.${System.nanoTime()}")
        val backupSpecs = ArrayList<PluginBackupEntrySpec>()
        try {
            val manifest = ZipOutputStream(Files.newOutputStream(tmpFile.toPath()).buffered()).use { zos ->
                for (entry in selectedEntries) {
                    val exportPair = repo.exportablePackageFile(entry.pluginId) ?: continue
                    val (verifiedEntry, pkgFile) = exportPair
                    val pkgEntryName = "$PACKAGES_DIR_PREFIX${verifiedEntry.pluginId}.bilp"
                    zos.putNextEntry(ZipEntry(pkgEntryName))
                    val (pkgSize, pkgSha) = copyAndHashFile(pkgFile, zos)
                    zos.closeEntry()
                    check(pkgSha == verifiedEntry.packageSha256) {
                        "Package digest changed while backing up '${verifiedEntry.pluginId}'"
                    }

                    val schema = repo.verifiedSettingsSchema(verifiedEntry.pluginId, pkgSha, hostVersionCode)
                    val snapshot = schema?.let { settingsStore.exportRawSnapshot(verifiedEntry.pluginId, it) }
                    val settingsEntryName: String?
                    val settingsSha: String?
                    if (snapshot != null && snapshot.entries.isNotEmpty()) {
                        val rawSettingsBytes = PluginSettingsStore
                            .encodeRawSnapshotJson(snapshot)
                            .toByteArray(Charsets.UTF_8)
                        settingsEntryName = "$SETTINGS_DIR_PREFIX${verifiedEntry.pluginId}.json"
                        settingsSha = sha256Hex(MessageDigest.getInstance("SHA-256").digest(rawSettingsBytes))
                        zos.putNextEntry(ZipEntry(settingsEntryName))
                        zos.write(rawSettingsBytes)
                        zos.closeEntry()
                    } else {
                        settingsEntryName = null
                        settingsSha = null
                    }

                    backupSpecs += PluginBackupEntrySpec(
                        pluginId = verifiedEntry.pluginId,
                        versionCode = verifiedEntry.versionCode,
                        versionName = verifiedEntry.versionName,
                        tier = verifiedEntry.tier,
                        packageEntryName = pkgEntryName,
                        packageSha256 = pkgSha,
                        packageSize = pkgSize,
                        signerSha256 = verifiedEntry.publicKeySha256,
                        settingsEntryName = settingsEntryName,
                        settingsSha256 = settingsSha,
                        settingsSchemaVersion = snapshot?.schemaVersion ?: 1
                    )
                }

                val manifest = PluginBackupManifest(
                    schemaVersion = PluginBackupManifest.CURRENT_SCHEMA_VERSION,
                    createdAtMs = nowMs,
                    plugins = Collections.unmodifiableList(backupSpecs)
                )
                val manifestBytes = encodeManifestJson(manifest).toByteArray(Charsets.UTF_8)
                zos.putNextEntry(ZipEntry(ENTRY_BACKUP_MANIFEST))
                zos.write(manifestBytes)
                zos.closeEntry()

                zos.finish()
                manifest
            }
            moveReplacing(tmpFile, destFile)
            manifest
        } finally {
            runCatching { Files.deleteIfExists(tmpFile.toPath()) }
        }
    }

    fun inspectBackupArchive(archiveFile: File): Result<PluginBackupInspection> = runCatching {
        require(SecurePayloadStore.isSafeRegularFile(archiveFile)) {
            "Backup archive does not exist or is unsafe: ${archiveFile.name}"
        }
        val zipEntries = ArchiveVerifier.verifyZip(archiveFile, BACKUP_ZIP_LIMITS).getOrThrow()
        val manifestEntry = zipEntries.firstOrNull { it.name == ENTRY_BACKUP_MANIFEST }
            ?: throw IllegalArgumentException("Missing $ENTRY_BACKUP_MANIFEST")
        val manifestBytes = readSingleEntryBounded(
            archiveFile = archiveFile,
            entryName = manifestEntry.name,
            maxBytes = MAX_BACKUP_MANIFEST_BYTES.toLong()
        ) ?: throw IllegalArgumentException("Unable to read $ENTRY_BACKUP_MANIFEST")
        val manifest = decodeManifestJson(String(manifestBytes, Charsets.UTF_8))
        PluginBackupInspection(
            manifest = manifest,
            zipEntries = Collections.unmodifiableList(zipEntries)
        )
    }

    fun restoreBackupArchive(
        archiveFile: File,
        repo: PluginRepository,
        settingsStore: PluginSettingsStore,
        hostVersionCode: Long,
        apiLevel: Int = PluginApiVersion.CURRENT_API_LEVEL
    ): Result<PluginBackupRestoreReport> = runCatching {
        val inspection = inspectBackupArchive(archiveFile).getOrThrow()
        val entryByName = inspection.zipEntries.associateBy { it.name }
        val tempDir = Files.createTempDirectory("bilab_bak_restore_").toFile()
        val reports = ArrayList<BackupRestoreItemReport>(inspection.manifest.plugins.size)
        try {
            for (spec in inspection.manifest.plugins) {
                val pkgMeta = entryByName[spec.packageEntryName]
                if (pkgMeta == null ||
                    !spec.packageEntryName.startsWith(PACKAGES_DIR_PREFIX) ||
                    pkgMeta.sha256 != spec.packageSha256 ||
                    pkgMeta.size != spec.packageSize
                ) {
                    reports += BackupRestoreItemReport(
                        pluginId = spec.pluginId,
                        status = BackupRestorePluginStatus.INVALID_ENTRY,
                        detail = "Missing or digest-mismatched backup package entry '${spec.packageEntryName}'"
                    )
                    continue
                }

                val extractedPkg = File(tempDir, "${spec.pluginId}.bilp")
                val copiedOk = copySingleEntryToFile(
                    archiveFile = archiveFile,
                    entryName = spec.packageEntryName,
                    expectedSha256 = spec.packageSha256,
                    maxBytes = BACKUP_ZIP_LIMITS.maxEntryBytes,
                    targetFile = extractedPkg
                )
                if (!copiedOk) {
                    reports += BackupRestoreItemReport(
                        pluginId = spec.pluginId,
                        status = BackupRestorePluginStatus.INVALID_ENTRY,
                        detail = "Failed streaming extraction or digest check for '${spec.pluginId}'"
                    )
                    continue
                }

                val installRes = repo.installWithPolicy(
                    packageFile = extractedPkg,
                    hostVersionCode = hostVersionCode,
                    options = PluginInstallOptions(
                        enableOnInstall = false,
                        autoGrantUpgradePermissions = false,
                        allowIdentityMigration = false
                    ),
                    apiLevel = apiLevel
                )
                runCatching { Files.deleteIfExists(extractedPkg.toPath()) }

                val outcome = installRes.getOrNull()
                if (outcome == null) {
                    val err = installRes.exceptionOrNull()
                    val rejectReason = (err as? PluginInstallRejectedException)?.rejectReason
                    val quarantineReason = (err as? BilpVerifyException)?.reason
                    reports += BackupRestoreItemReport(
                        pluginId = spec.pluginId,
                        status = BackupRestorePluginStatus.BLOCKED,
                        rejectReason = rejectReason,
                        quarantineReason = quarantineReason,
                        detail = err?.message ?: "Install policy rejected backup plugin"
                    )
                    continue
                }

                var settingsReport: PluginSettingsRestoreReport? = null
                if (spec.settingsEntryName != null && spec.settingsSha256 != null) {
                    val settingsMeta = entryByName[spec.settingsEntryName]
                    if (settingsMeta == null ||
                        !spec.settingsEntryName.startsWith(SETTINGS_DIR_PREFIX) ||
                        settingsMeta.sha256 != spec.settingsSha256
                    ) {
                        reports += BackupRestoreItemReport(
                            pluginId = spec.pluginId,
                            status = BackupRestorePluginStatus.INVALID_ENTRY,
                            detail = "Settings digest mismatch for '${spec.pluginId}'"
                        )
                        continue
                    }
                    val rawSettingsBytes = readSingleEntryBounded(
                        archiveFile = archiveFile,
                        entryName = spec.settingsEntryName,
                        maxBytes = MAX_SETTINGS_ENTRY_BYTES
                    )
                    if (rawSettingsBytes == null) {
                        reports += BackupRestoreItemReport(
                            pluginId = spec.pluginId,
                            status = BackupRestorePluginStatus.INVALID_ENTRY,
                            detail = "Unable to read settings snapshot for '${spec.pluginId}'"
                        )
                        continue
                    }
                    val parsedSnapshot = PluginSettingsStore.decodeRawSnapshotJson(
                        String(rawSettingsBytes, Charsets.UTF_8)
                    )
                    val schema = repo.verifiedSettingsSchema(spec.pluginId, outcome.packageSha256, hostVersionCode, apiLevel)
                    if (schema != null) {
                        settingsReport = settingsStore.restoreRawSnapshot(spec.pluginId, parsedSnapshot, schema)
                    }
                }

                val status = if (outcome.action == PluginInstallAction.IDEMPOTENT_NOOP) {
                    BackupRestorePluginStatus.KEPT_EXISTING_SETTINGS_RESTORED
                } else {
                    BackupRestorePluginStatus.RESTORED_DISABLED
                }
                reports += BackupRestoreItemReport(
                    pluginId = spec.pluginId,
                    status = status,
                    settingsReport = settingsReport,
                    detail = when {
                        status == BackupRestorePluginStatus.RESTORED_DISABLED ->
                            "Restored disabled (grants omitted)"
                        !outcome.enabledAfterAction ->
                            "Kept existing package (disabled until re-authorized) and restored settings"
                        else ->
                            "Kept existing package and restored settings"
                    }
                )
            }
        } finally {
            runCatching { tempDir.deleteRecursively() }
        }
        PluginBackupRestoreReport(items = Collections.unmodifiableList(reports))
    }

    private fun encodeManifestJson(manifest: PluginBackupManifest): String {
        val arr = JSONArray()
        for (p in manifest.plugins) {
            val obj = JSONObject()
                .put("pluginId", p.pluginId)
                .put("versionCode", p.versionCode)
                .put("versionName", p.versionName)
                .put("tier", p.tier.name)
                .put("packageEntryName", p.packageEntryName)
                .put("packageSha256", p.packageSha256)
                .put("packageSize", p.packageSize)
                .put("settingsSchemaVersion", p.settingsSchemaVersion)
            p.signerSha256?.let { obj.put("signerSha256", it) }
            p.settingsEntryName?.let { obj.put("settingsEntryName", it) }
            p.settingsSha256?.let { obj.put("settingsSha256", it) }
            arr.put(obj)
        }
        return JSONObject()
            .put("schemaVersion", manifest.schemaVersion)
            .put("createdAtMs", manifest.createdAtMs)
            .put("plugins", arr)
            .toString()
    }

    private fun decodeManifestJson(rawJson: String): PluginBackupManifest {
        val root = JSONObject(rawJson)
        val schemaVersion = root.optInt("schemaVersion", -1)
        require(schemaVersion == PluginBackupManifest.CURRENT_SCHEMA_VERSION) {
            "Unsupported backup manifest schemaVersion=$schemaVersion"
        }
        val createdAtMs = root.optLong("createdAtMs", 0L)
        val arr = root.get("plugins") as? JSONArray ?: error("plugins must be array")
        val seenIds = HashSet<String>()
        val list = ArrayList<PluginBackupEntrySpec>(arr.length())
        for (i in 0 until arr.length()) {
            val obj = arr.opt(i) as? JSONObject ?: error("plugin entry must be object")
            val pluginId = (obj.opt("pluginId") as? String)?.trim().orEmpty()
            require(PluginManifest.ID_REGEX.matches(pluginId) && !pluginId.contains("..")) {
                "Invalid pluginId '$pluginId'"
            }
            require(seenIds.add(pluginId)) { "Duplicate pluginId '$pluginId' in backup manifest" }
            val versionCode = obj.optInt("versionCode", -1)
            require(versionCode > 0) { "Invalid versionCode=$versionCode" }
            val versionName = (obj.opt("versionName") as? String)?.trim().orEmpty()
            require(versionName.isNotEmpty()) { "Blank versionName for '$pluginId'" }
            val tier = PluginTier.valueOf((obj.opt("tier") as? String)?.trim().orEmpty())
            val pkgEntry = (obj.opt("packageEntryName") as? String)?.trim().orEmpty()
            require(pkgEntry.startsWith(PACKAGES_DIR_PREFIX) && !pkgEntry.contains("..")) {
                "Unsafe packageEntryName '$pkgEntry'"
            }
            val pkgSha = PluginStoreSupport.normalizeSha256Strict(
                (obj.opt("packageSha256") as? String).orEmpty(),
                "packageSha256"
            )
            val pkgSize = obj.optLong("packageSize", -1L)
            require(pkgSize > 0L) { "Invalid packageSize=$pkgSize" }
            val signerSha = obj.optString("signerSha256", "").trim().ifEmpty { null }?.let {
                PluginStoreSupport.normalizeSha256Strict(it, "signerSha256")
            }
            val settingsEntry = obj.optString("settingsEntryName", "").trim().ifEmpty { null }?.also {
                require(it.startsWith(SETTINGS_DIR_PREFIX) && !it.contains("..")) {
                    "Unsafe settingsEntryName '$it'"
                }
            }
            val settingsSha = obj.optString("settingsSha256", "").trim().ifEmpty { null }?.let {
                PluginStoreSupport.normalizeSha256Strict(it, "settingsSha256")
            }
            val settingsSchemaVer = obj.optInt("settingsSchemaVersion", 1).coerceAtLeast(1)
            list += PluginBackupEntrySpec(
                pluginId = pluginId,
                versionCode = versionCode,
                versionName = versionName,
                tier = tier,
                packageEntryName = pkgEntry,
                packageSha256 = pkgSha,
                packageSize = pkgSize,
                signerSha256 = signerSha,
                settingsEntryName = settingsEntry,
                settingsSha256 = settingsSha,
                settingsSchemaVersion = settingsSchemaVer
            )
        }
        return PluginBackupManifest(
            schemaVersion = schemaVersion,
            createdAtMs = createdAtMs,
            plugins = Collections.unmodifiableList(list)
        )
    }

    private fun copyAndHashFile(source: File, out: OutputStream): Pair<Long, String> {
        val md = MessageDigest.getInstance("SHA-256")
        var total = 0L
        Files.newInputStream(source.toPath(), NOFOLLOW_LINKS).use { input ->
            val buf = ByteArray(16 * 1024)
            while (true) {
                val read = input.read(buf)
                if (read < 0) break
                if (read > 0) {
                    md.update(buf, 0, read)
                    out.write(buf, 0, read)
                    total += read
                }
            }
        }
        return total to sha256Hex(md.digest())
    }

    private fun readSingleEntryBounded(
        archiveFile: File,
        entryName: String,
        maxBytes: Long
    ): ByteArray? {
        ZipInputStream(BufferedInputStream(Files.newInputStream(archiveFile.toPath(), NOFOLLOW_LINKS))).use { zis ->
            while (true) {
                val entry = zis.nextEntry ?: break
                if (entry.name == entryName) {
                    val out = ByteArrayOutputStream()
                    val buf = ByteArray(8 * 1024)
                    var total = 0L
                    while (true) {
                        val read = zis.read(buf)
                        if (read < 0) break
                        if (read > 0) {
                            total += read
                            if (total > maxBytes) return null
                            out.write(buf, 0, read)
                        }
                    }
                    return out.toByteArray()
                }
            }
        }
        return null
    }

    private fun copySingleEntryToFile(
        archiveFile: File,
        entryName: String,
        expectedSha256: String,
        maxBytes: Long,
        targetFile: File
    ): Boolean {
        ZipInputStream(BufferedInputStream(Files.newInputStream(archiveFile.toPath(), NOFOLLOW_LINKS))).use { zis ->
            while (true) {
                val entry = zis.nextEntry ?: break
                if (entry.name == entryName) {
                    val md = MessageDigest.getInstance("SHA-256")
                    var total = 0L
                    Files.newOutputStream(targetFile.toPath()).use { out ->
                        val buf = ByteArray(16 * 1024)
                        while (true) {
                            val read = zis.read(buf)
                            if (read < 0) break
                            if (read > 0) {
                                total += read
                                if (total > maxBytes) return false
                                md.update(buf, 0, read)
                                out.write(buf, 0, read)
                            }
                        }
                    }
                    val actualSha = sha256Hex(md.digest())
                    return actualSha.equals(expectedSha256, ignoreCase = true)
                }
            }
        }
        return false
    }

    private fun moveReplacing(source: File, dest: File) {
        try {
            Files.move(source.toPath(), dest.toPath(), REPLACE_EXISTING, ATOMIC_MOVE)
        } catch (_: Throwable) {
            Files.move(source.toPath(), dest.toPath(), REPLACE_EXISTING)
        }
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

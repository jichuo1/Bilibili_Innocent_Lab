// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.plugin.group

import com.Bilibili_Innocent_Lab.xposedmodule.plugin.container.BilpPackageBudgets
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.container.PluginInstallRejectedException
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.container.PluginRepository
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.state.PluginInstallOutcome
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.state.PluginInstallPreview
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.state.PluginInstallPreviewCoordinator
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.state.PluginInstallUserDecision
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.state.PluginStoreSupport
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.payload.ArchiveVerifier
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.payload.SecurePayloadStore
import org.json.JSONArray
import org.json.JSONObject
import java.io.Closeable
import java.io.DataInputStream
import java.io.File
import java.io.FilterOutputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.StandardOpenOption.READ
import java.util.Collections
import java.util.zip.Deflater
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

internal data class PluginGroupImportItem(
    val pluginId: String,
    val versionCode: Int,
    val packageSha256: String,
    val preview: PluginInstallPreview?,
    val failure: Throwable?,
    internal val stagedFile: File?
)

internal class PluginGroupImportPreview internal constructor(
    val groupName: String,
    val items: List<PluginGroupImportItem>,
    private val stagingDirectory: File
) : Closeable {
    private enum class State { READY, COMMITTING, CLOSED }
    private var state = State.READY

    internal fun <T> commitOnce(action: () -> T): T {
        synchronized(this) {
            check(state == State.READY) { "Plugin group review is no longer available" }
            state = State.COMMITTING
        }
        return try {
            action()
        } finally {
            synchronized(this) { state = State.CLOSED }
            deleteStagedGroup(stagingDirectory)
        }
    }

    override fun close() {
        synchronized(this) {
            if (state != State.READY) return
            state = State.CLOSED
        }
        deleteStagedGroup(stagingDirectory)
    }
}

internal data class PluginGroupImportOutcome(
    val pluginId: String,
    val outcome: PluginInstallOutcome? = null,
    val failure: Throwable? = null
)

internal data class PluginGroupImportReport(
    val group: PluginGroup?,
    val groupFailure: Throwable?,
    val items: List<PluginGroupImportOutcome>
)

/** 分组包只携带顺序和原始制品。每个子包继续独立验签和确认安装。 */
internal object PluginGroupArchive {
    const val FILE_EXTENSION = "bilgroup"
    private const val MANIFEST = "bilgroup-manifest.json"
    private const val SCHEMA_VERSION = 1
    private const val MAX_MANIFEST_BYTES = 64 * 1024
    private const val MAX_CENTRAL_DIRECTORY_BYTES = 1024 * 1024L
    private const val ZIP_END_BYTES = 22
    private const val ZIP_COMMENT_MAX_BYTES = 65_535
    private const val ZIP_END_SIGNATURE = 0x06054b50
    private const val MAX_TOTAL_PACKAGE_BYTES = 512L * 1024 * 1024
    const val MAX_ARCHIVE_BYTES = MAX_TOTAL_PACKAGE_BYTES + 2L * 1024 * 1024

    private data class PackageSpec(
        val pluginId: String,
        val versionCode: Int,
        val sizeBytes: Long,
        val sha256: String
    ) {
        val fileName get() = "$pluginId.bilp"
        val entryName get() = "packages/$fileName"
    }

    fun export(group: PluginGroup, repo: PluginRepository, output: OutputStream) {
        val name = PluginGroupStore.normalizedName(group.name)
        val pluginIds = group.pluginIds.toList()
        PluginGroupStore.validateMembers(pluginIds)

        val index = repo.exportIndexDocument().entries.associateBy { it.pluginId }
        val installed = pluginIds.mapNotNull(index::get)
        require(installed.isNotEmpty()) { "Plugin group has no installed packages" }
        val packages = installed.map { snapshot ->
            val id = snapshot.pluginId
            val (entry, file) = repo.exportablePackageFile(id) ?: error("Plugin package cannot be exported")
            check(snapshot.packageSha256 == entry.packageSha256 && snapshot.versionCode == entry.versionCode) {
                "Plugin changed while preparing group export"
            }
            PackageSpec(id, entry.versionCode, Files.size(file.toPath()), entry.packageSha256) to file
        }
        val specs = packages.map { it.first }
        validateSpecs(specs)
        val manifestBytes = encodeManifest(name, specs).toByteArray(Charsets.UTF_8)
        require(manifestBytes.size <= MAX_MANIFEST_BYTES)

        val buffered = output.buffered()
        val keepOutputOpen = object : FilterOutputStream(buffered) {
            override fun write(bytes: ByteArray, offset: Int, length: Int) = out.write(bytes, offset, length)
            override fun close() = flush()
        }
        ZipOutputStream(keepOutputOpen).use { zip ->
            zip.setLevel(Deflater.NO_COMPRESSION)
            zip.putNextEntry(ZipEntry(MANIFEST))
            zip.write(manifestBytes)
            zip.closeEntry()
            for ((spec, file) in packages) {
                zip.putNextEntry(ZipEntry(spec.entryName))
                Files.newInputStream(file.toPath(), NOFOLLOW_LINKS).use { input ->
                    SecurePayloadStore.verifyStream(
                        input = input,
                        expectedSize = spec.sizeBytes,
                        expectedSha256 = spec.sha256,
                        output = zip
                    )
                }
                zip.closeEntry()
            }
        }
    }

    fun inspect(file: File, stagingRoot: File, repo: PluginRepository, hostVersionCode: Long): PluginGroupImportPreview {
        requireSafeArchive(file)
        return ZipFile(file).use { zip ->
            val entries = readInventory(zip)
            val manifestHeader = entries[MANIFEST] ?: error("Plugin group manifest missing")
            val rawManifest = readManifest(zip, manifestHeader)
            val (name, specs) = decodeManifest(rawManifest)
            require(entries.keys == specs.mapTo(linkedSetOf(MANIFEST)) { it.entryName }) {
                "Plugin group archive and manifest entries differ"
            }
            val parent = SecurePayloadStore.prepareDirectory(stagingRoot, "group-imports").getOrThrow()
            val stage = Files.createTempDirectory(parent.toPath(), "group-").toFile()
            try {
                val items = specs.map { spec -> inspectPackage(zip, entries.getValue(spec.entryName), spec, stage, repo, hostVersionCode) }
                PluginGroupImportPreview(name, Collections.unmodifiableList(items), stage)
            } catch (err: Throwable) {
                deleteStagedGroup(stage)
                throw err
            }
        }
    }

    fun importReviewed(
        preview: PluginGroupImportPreview,
        groupName: String,
        groups: PluginGroupStore,
        repo: PluginRepository,
        hostVersionCode: Long,
        decisions: Map<String, PluginInstallUserDecision>
    ): PluginGroupImportReport {
        val name = PluginGroupStore.normalizedName(groupName)
        val reviewed = preview.items.mapTo(HashSet()) { it.pluginId }
        val selected = decisions.toMap()
        require(reviewed.containsAll(selected.keys)) {
            "Plugin group selection no longer matches the reviewed package"
        }
        return preview.commitOnce {
            val outcomes = preview.items.map { item ->
                val decision = selected[item.pluginId] ?: PluginInstallUserDecision.CANCEL
                importItem(item, decision, repo, hostVersionCode)
            }
            val installedIds = outcomes.mapNotNull { it.outcome?.pluginId }
            val group = runCatching {
                if (installedIds.isEmpty()) null else groups.importGroup(name, installedIds)
            }
            PluginGroupImportReport(group.getOrNull(), group.exceptionOrNull(), Collections.unmodifiableList(outcomes))
        }
    }

    private fun inspectPackage(
        zip: ZipFile,
        entry: ZipEntry,
        spec: PackageSpec,
        stage: File,
        repo: PluginRepository,
        hostVersionCode: Long
    ): PluginGroupImportItem {
        val result = runCatching {
            require(entry.size == spec.sizeBytes) { "Plugin group package size differs from manifest" }
            requireBoundedCompression(entry)
            val staged = SecurePayloadStore.installVerified(
                directory = stage,
                targetFileName = spec.fileName,
                expectedSize = spec.sizeBytes,
                expectedSha256 = spec.sha256,
                input = { zip.getInputStream(entry) }
            ).getOrThrow()
            val preview = PluginInstallPreviewCoordinator.inspectPackageFile(
                packageFile = staged,
                hostVersionCode = hostVersionCode,
                repo = repo,
                allowExternalSelfSigned = true
            ).getOrThrow()
            check(preview.packageSha256 == spec.sha256 && preview.pluginId == spec.pluginId &&
                preview.versionCode == spec.versionCode) { "Plugin group package identity differs from manifest" }
            staged to preview
        }
        val inspected = result.getOrNull()
        return PluginGroupImportItem(
            pluginId = spec.pluginId,
            versionCode = spec.versionCode,
            packageSha256 = spec.sha256,
            preview = inspected?.second,
            failure = result.exceptionOrNull(),
            stagedFile = inspected?.first
        )
    }

    private fun importItem(
        item: PluginGroupImportItem,
        decision: PluginInstallUserDecision,
        repo: PluginRepository,
        hostVersionCode: Long
    ): PluginGroupImportOutcome {
        if (decision == PluginInstallUserDecision.CANCEL) return PluginGroupImportOutcome(item.pluginId)
        var installed: PluginInstallOutcome? = null
        val result = runCatching {
            item.failure?.let { throw it }
            val reviewed = requireNotNull(item.preview)
            val blocked = reviewed.blockedReason
            if (blocked != null) {
                throw PluginInstallRejectedException(blocked, "Plugin group member is blocked by install policy")
            }
            PluginInstallPreviewCoordinator.commitReviewedInstall(
                packageFile = requireNotNull(item.stagedFile),
                hostVersionCode = hostVersionCode,
                decision = decision,
                repo = repo,
                expectedPackageSha256 = item.packageSha256,
                onPackageInstalled = { installed = it }
            ).getOrThrow()
        }
        return PluginGroupImportOutcome(item.pluginId, result.getOrNull() ?: installed, result.exceptionOrNull())
    }

    private fun requireSafeArchive(file: File) {
        require(SecurePayloadStore.isSafeRegularFile(file) && file.length() in 1L..MAX_ARCHIVE_BYTES) {
            "Invalid plugin group archive size or path"
        }
        // ZipFile 会在可查询条目数之前读取中央目录。先限定经典单卷 ZIP 的尾部元数据。
        FileChannel.open(file.toPath(), READ, NOFOLLOW_LINKS).use { channel ->
            val size = channel.size()
            require(size in ZIP_END_BYTES.toLong()..MAX_ARCHIVE_BYTES)
            val tailSize = minOf(size, (ZIP_END_BYTES + ZIP_COMMENT_MAX_BYTES).toLong()).toInt()
            val tail = ByteBuffer.allocate(tailSize).order(ByteOrder.LITTLE_ENDIAN)
            val tailOffset = size - tailSize
            channel.position(tailOffset)
            while (tail.hasRemaining()) {
                require(channel.read(tail) > 0) { "Truncated plugin group archive" }
            }
            fun shortAt(offset: Int) = tail.getShort(offset).toInt() and 0xffff
            val end = (tailSize - ZIP_END_BYTES downTo 0).firstOrNull { offset ->
                tail.getInt(offset) == ZIP_END_SIGNATURE &&
                    ZIP_END_BYTES + shortAt(offset + 20) == tailSize - offset
            } ?: error("Plugin group ZIP footer missing")
            val entries = shortAt(end + 10)
            val directorySize = tail.getInt(end + 12).toLong() and 0xffffffffL
            val directoryOffset = tail.getInt(end + 16).toLong() and 0xffffffffL
            require(shortAt(end + 4) == 0 && shortAt(end + 6) == 0 && shortAt(end + 8) == entries &&
                entries in 2..(PluginGroupStore.MAX_MEMBERS + 1) &&
                directorySize in 1..MAX_CENTRAL_DIRECTORY_BYTES &&
                directoryOffset + directorySize == tailOffset + end) {
                "Invalid plugin group central directory"
            }
        }
    }

    private fun readInventory(zip: ZipFile): Map<String, ZipEntry> {
        require(zip.size() in 2..(PluginGroupStore.MAX_MEMBERS + 1)) { "Invalid plugin group archive entry count" }
        val entries = LinkedHashMap<String, ZipEntry>()
        val cursor = zip.entries()
        while (cursor.hasMoreElements()) {
            val entry = cursor.nextElement()
            require(!entry.isDirectory && ArchiveVerifier.isSafeRelativePath(entry.name)) { "Unsafe plugin group entry path" }
            require(entries.put(entry.name, entry) == null) { "Duplicate plugin group archive entry" }
        }
        return entries
    }

    private fun readManifest(zip: ZipFile, header: ZipEntry): String {
        require(header.size in 1L..MAX_MANIFEST_BYTES.toLong()) { "Plugin group manifest exceeds size limit" }
        val bytes = ByteArray(header.size.toInt())
        DataInputStream(zip.getInputStream(header)).use { input ->
            input.readFully(bytes)
            require(input.read() == -1) { "Plugin group manifest exceeds declared size" }
        }
        return Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString()
    }

    private fun decodeManifest(raw: String): Pair<String, List<PackageSpec>> {
        val manifest = strictGroupJson(raw)
        require(manifest.keys().asSequence().toSet() == setOf("schemaVersion", "groupName", "plugins"))
        require(PluginStoreSupport.reqInt(manifest, "schemaVersion") == SCHEMA_VERSION)
        val groupName = PluginGroupStore.normalizedName(PluginStoreSupport.reqString(manifest, "groupName"))
        val members = manifest.getJSONArray("plugins")
        require(members.length() in 1..PluginGroupStore.MAX_MEMBERS)
        val specs = List(members.length()) { index ->
            val item = members.getJSONObject(index)
            require(item.keys().asSequence().toSet() == setOf("pluginId", "versionCode", "sizeBytes", "packageSha256"))
            PackageSpec(
                pluginId = PluginStoreSupport.reqString(item, "pluginId"),
                versionCode = PluginStoreSupport.reqInt(item, "versionCode"),
                sizeBytes = PluginStoreSupport.reqLong(item, "sizeBytes"),
                sha256 = PluginStoreSupport.normalizeSha256Strict(PluginStoreSupport.reqString(item, "packageSha256"), "packageSha256")
            )
        }
        validateSpecs(specs)
        return groupName to specs
    }

    private fun validateSpecs(specs: List<PackageSpec>) {
        PluginGroupStore.validateMembers(specs.map { it.pluginId })
        require(specs.isNotEmpty() && specs.all {
            it.versionCode > 0 && it.sizeBytes in 1L..BilpPackageBudgets.MAX_V2_PACKAGE_BYTES &&
                PluginStoreSupport.LOWER_SHA256_REGEX.matches(it.sha256)
        }) { "Invalid plugin group package metadata" }
        require(specs.sumOf { it.sizeBytes } <= MAX_TOTAL_PACKAGE_BYTES) { "Plugin group package bytes exceed limit" }
    }

    private fun requireBoundedCompression(entry: ZipEntry) {
        require(entry.compressedSize > 0L && (entry.size < 256L * 1024 ||
            entry.size.toDouble() / entry.compressedSize <= BilpPackageBudgets.MAX_COMPRESSION_RATIO)) {
            "Plugin group entry compression exceeds limit"
        }
    }

    private fun encodeManifest(name: String, specs: List<PackageSpec>): String = JSONObject()
        .put("schemaVersion", SCHEMA_VERSION)
        .put("groupName", name)
        .put("plugins", JSONArray(specs.map {
            JSONObject().put("pluginId", it.pluginId).put("versionCode", it.versionCode)
                .put("sizeBytes", it.sizeBytes).put("packageSha256", it.sha256)
        })).toString()
}

private fun deleteStagedGroup(directory: File) {
    if (!SecurePayloadStore.isSafeDirectory(directory)) return
    for (file in directory.listFiles().orEmpty()) {
        runCatching { Files.deleteIfExists(file.toPath()) }
    }
    runCatching { Files.deleteIfExists(directory.toPath()) }
}

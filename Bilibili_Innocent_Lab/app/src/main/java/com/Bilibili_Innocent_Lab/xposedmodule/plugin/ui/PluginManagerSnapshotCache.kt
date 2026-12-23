// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.plugin.ui

import com.Bilibili_Innocent_Lab.xposedmodule.plugin.container.PluginIndexEntry
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.diagnostics.PluginDiagnosticEntry
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.diagnostics.PluginRuntimeDiagnosticsSnapshot
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.diagnostics.PluginRuntimeStatus
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.group.PluginGroup
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.sandbox.BundledLibraryAuditReport
import com.bilab.plugin.api.model.PluginQuarantineReason
import com.bilab.plugin.api.model.PluginSettingSchema
import java.io.File

internal data class InspectedPluginPackage(
    val displayName: String,
    val settingsSchema: PluginSettingSchema?,
    val schemaRejected: Boolean
)

internal data class PluginDisplayItem(
    val entry: PluginIndexEntry,
    val displayName: String,
    val settingsSchema: PluginSettingSchema?,
    val schemaRejected: Boolean,
    val runtimeEntry: PluginDiagnosticEntry?,
    val localBootQuarantineReason: PluginQuarantineReason?,
    val localBootFailureCount: Int,
    val hasPreviousGood: Boolean
) {
    private val quarantineReasons = listOfNotNull(
        entry.quarantineReason,
        localBootQuarantineReason,
        runtimeEntry?.quarantineReason
    )

    val effectiveQuarantineReason: PluginQuarantineReason? =
        quarantineReasons.firstOrNull {
            !com.Bilibili_Innocent_Lab.xposedmodule.plugin.container.PluginRepository.isRecoverableFaultReason(it)
        } ?: quarantineReasons.firstOrNull()

    val isQuarantined: Boolean =
        effectiveQuarantineReason != null ||
            runtimeEntry?.quarantineReason != null ||
            runtimeEntry?.status == PluginRuntimeStatus.QUARANTINED

    val canClearFault: Boolean =
        effectiveQuarantineReason?.let {
            com.Bilibili_Innocent_Lab.xposedmodule.plugin.container.PluginRepository.isRecoverableFaultReason(it)
        } == true
}

internal data class LoadedPluginCatalogState(
    val items: List<PluginDisplayItem>,
    val orphanRuntimeEntries: List<PluginDiagnosticEntry>,
    val snapshot: PluginRuntimeDiagnosticsSnapshot?,
    val groups: List<PluginGroup>,
    val libraryAudit: BundledLibraryAuditReport? = null,
    val includesGroups: Boolean = true
) {
    /**
     * 比较两份页面渲染快照在视觉内容上是否完全一致（忽略 `capturedAtEpochMs` 等易变时间戳）。
     * 用于静默后台复核命中无变化时跳过整树 `removeAllViews()` 重建。
     */
    fun isVisuallyEquivalentTo(other: LoadedPluginCatalogState?): Boolean {
        if (other == null) return false
        return includesGroups == other.includesGroups &&
            items == other.items &&
            orphanRuntimeEntries == other.orphanRuntimeEntries &&
            groups == other.groups &&
            libraryAudit == other.libraryAudit &&
            PluginManagerSnapshotCache.areDiagnosticsVisuallyEquivalent(snapshot, other.snapshot)
    }

    /** 将最新宿主诊断投影到当前本地已加载快照，避免诊断到达前的过渡闪烁。 */
    fun withDiagnostics(nextSnapshot: PluginRuntimeDiagnosticsSnapshot?): LoadedPluginCatalogState {
        if (PluginManagerSnapshotCache.areDiagnosticsVisuallyEquivalent(snapshot, nextSnapshot)) {
            return if (snapshot === nextSnapshot) this else copy(snapshot = nextSnapshot)
        }
        val runtimeById = nextSnapshot?.plugins?.associateBy { it.pluginId }.orEmpty()
        val knownIds = items.mapTo(HashSet(items.size)) { it.entry.pluginId }
        val updatedItems = items.map { item ->
            val nextRuntime = runtimeById[item.entry.pluginId]
            if (item.runtimeEntry == nextRuntime) item else item.copy(runtimeEntry = nextRuntime)
        }
        val nextOrphans = nextSnapshot?.plugins?.filterNot { it.pluginId in knownIds }.orEmpty()
        return copy(
            items = updatedItems,
            orphanRuntimeEntries = nextOrphans,
            snapshot = nextSnapshot
        )
    }
}

internal data class PackageInspectionCacheKey(
    val canonicalPath: String,
    val fileLength: Long,
    val lastModifiedMs: Long,
    val packageSha256: String,
    val hostVersionCode: Long
)

internal data class LibraryAuditPackageFingerprint(
    val pluginId: String,
    val versionCode: Int,
    val packageSha256: String,
    val canonicalPath: String,
    val fileLength: Long,
    val lastModifiedMs: Long
)

internal data class LibraryAuditCacheKey(
    val repoRootPath: String,
    val abiFilter: String?,
    val includeDisabled: Boolean,
    val eligiblePackages: List<LibraryAuditPackageFingerprint>
)

/**
 * 插件管理页进程级纯数据快照与内容寻址解析缓存（仅缓存不可变值对象，绝不持有 Activity/View/Context）：
 * 1. `InspectedPluginPackage` 按 `(canonicalPath, length, lastModified, packageSha256, hostVersionCode)` 缓存，
 *    避免重复打开 `.bilp` ZIP 执行全包 SHA-256、Ed25519 验签与 16KB ELF 校验；
 * 2. `BundledLibraryAuditReport` 按启用包指纹列表缓存，消除主列表与诊断摘要对 `.so` 的重复扫描；
 * 3. 保存最新的 `LoadedPluginCatalogState` 与 `PluginPermissionItem` 快照，支持二次/预热进入 0ms 首帧直出，
 *    并配合后台静默复核与视觉等价去重消除“每次进都转圈圈”和重复整页重建。
 */
internal object PluginManagerSnapshotCache {
    private const val MAX_PACKAGE_CACHE_ENTRIES = 64
    private const val MAX_AUDIT_CACHE_ENTRIES = 8
    private const val HOST_VERSION_TTL_MS = 15_000L

    private val lock = Any()
    private val inspectedPackages = object : LinkedHashMap<PackageInspectionCacheKey, InspectedPluginPackage>(32, 0.75f, true) {
        override fun removeEldestEntry(
            eldest: MutableMap.MutableEntry<PackageInspectionCacheKey, InspectedPluginPackage>?
        ): Boolean = size > MAX_PACKAGE_CACHE_ENTRIES
    }
    private val libraryAudits = object : LinkedHashMap<LibraryAuditCacheKey, BundledLibraryAuditReport>(8, 0.75f, true) {
        override fun removeEldestEntry(
            eldest: MutableMap.MutableEntry<LibraryAuditCacheKey, BundledLibraryAuditReport>?
        ): Boolean = size > MAX_AUDIT_CACHE_ENTRIES
    }

    private data class CachedPermissionSnapshot(
        val items: List<PluginPermissionItem>,
        val localBootQuarantinedIds: Set<String>
    )

    @Volatile
    private var latestCatalogState: LoadedPluginCatalogState? = null

    @Volatile
    private var latestPermissions: CachedPermissionSnapshot? = null

    @Volatile
    private var cachedHostVersionCode: Long? = null

    @Volatile
    private var cachedHostVersionAtElapsedMs: Long = 0L

    fun areDiagnosticsVisuallyEquivalent(
        a: PluginRuntimeDiagnosticsSnapshot?,
        b: PluginRuntimeDiagnosticsSnapshot?
    ): Boolean {
        if (a === b) return true
        if (a == null || b == null) return false
        return a.processName == b.processName && a.plugins == b.plugins
    }

    fun packageInspectionKey(
        packageFile: File,
        packageSha256: String,
        hostVersionCode: Long
    ): PackageInspectionCacheKey = PackageInspectionCacheKey(
        canonicalPath = canonicalPathOf(packageFile),
        fileLength = packageFile.length(),
        lastModifiedMs = packageFile.lastModified(),
        packageSha256 = packageSha256,
        hostVersionCode = hostVersionCode
    )

    fun getOrInspectPackage(
        packageFile: File,
        packageSha256: String,
        hostVersionCode: Long,
        inspector: () -> InspectedPluginPackage
    ): InspectedPluginPackage {
        val key = packageInspectionKey(packageFile, packageSha256, hostVersionCode)
        synchronized(lock) {
            inspectedPackages[key]?.let { return it }
        }
        val inspected = inspector()
        // 仅缓存完整性校验通过的结果；异常/篡改态每次实时复核，确保 fail-closed。
        if (!inspected.schemaRejected) {
            synchronized(lock) {
                inspectedPackages[key] = inspected
            }
        }
        return inspected
    }

    fun getOrAuditLibraries(
        key: LibraryAuditCacheKey,
        auditor: () -> BundledLibraryAuditReport
    ): BundledLibraryAuditReport {
        synchronized(lock) {
            libraryAudits[key]?.let { return it }
        }
        val report = auditor()
        synchronized(lock) {
            libraryAudits[key] = report
        }
        return report
    }

    fun buildLibraryAuditKey(
        repoRootPath: String,
        abiFilter: String?,
        includeDisabled: Boolean,
        eligibleEntriesWithFiles: List<Pair<PluginIndexEntry, File?>>
    ): LibraryAuditCacheKey {
        val fingerprints = eligibleEntriesWithFiles.mapNotNull { (entry, file) ->
            if (file == null || !file.isFile) return@mapNotNull null
            LibraryAuditPackageFingerprint(
                pluginId = entry.pluginId,
                versionCode = entry.versionCode,
                packageSha256 = entry.packageSha256,
                canonicalPath = canonicalPathOf(file),
                fileLength = file.length(),
                lastModifiedMs = file.lastModified()
            )
        }
        return LibraryAuditCacheKey(
            repoRootPath = repoRootPath,
            abiFilter = abiFilter,
            includeDisabled = includeDisabled,
            eligiblePackages = fingerprints
        )
    }

    fun getOrResolveHostVersionCode(
        nowElapsedMs: Long,
        resolver: () -> Long
    ): Long {
        val cached = cachedHostVersionCode
        if (cached != null && nowElapsedMs - cachedHostVersionAtElapsedMs in 0L until HOST_VERSION_TTL_MS) {
            return cached
        }
        val resolved = resolver()
        cachedHostVersionCode = resolved
        cachedHostVersionAtElapsedMs = nowElapsedMs
        return resolved
    }

    fun updateCatalogState(state: LoadedPluginCatalogState) {
        val existing = latestCatalogState
        // 弹窗模式不带 groups，不要用缺省空列表覆盖已预热好的完整 embedded 快照。
        if (!state.includesGroups && existing != null && existing.includesGroups) {
            latestCatalogState = state.copy(groups = existing.groups, includesGroups = true)
        } else {
            latestCatalogState = state
        }
    }

    fun peekCatalogState(
        requireGroups: Boolean,
        diagnosticsSnapshot: PluginRuntimeDiagnosticsSnapshot?
    ): LoadedPluginCatalogState? {
        val cached = latestCatalogState ?: return null
        if (requireGroups && !cached.includesGroups) return null
        return if (diagnosticsSnapshot != null) cached.withDiagnostics(diagnosticsSnapshot) else cached
    }

    fun cachedDisplayNames(): Map<String, Pair<String, String>> {
        val fromCatalog = latestCatalogState?.items.orEmpty()
        if (fromCatalog.isNotEmpty()) {
            return fromCatalog.associate { it.entry.pluginId to (it.entry.packageSha256 to it.displayName) }
        }
        val fromPermissions = latestPermissions?.items.orEmpty()
        if (fromPermissions.isNotEmpty()) {
            return fromPermissions.associate { it.state.entry.pluginId to (it.state.entry.packageSha256 to it.displayName) }
        }
        return emptyMap()
    }

    fun peekGroupManagementState(
        diagnosticsSnapshot: PluginRuntimeDiagnosticsSnapshot?
    ): PluginGroupManagementState? {
        val cached = latestCatalogState?.takeIf { it.includesGroups } ?: return null
        val projected = if (diagnosticsSnapshot != null) cached.withDiagnostics(diagnosticsSnapshot) else cached
        return PluginGroupManagementState(
            groups = projected.groups,
            installed = projected.items.map { item ->
                PluginGroupMember(
                    entry = item.entry,
                    name = item.displayName,
                    quarantined = item.isQuarantined
                )
            }
        )
    }

    fun updatePermissionItems(
        items: List<PluginPermissionItem>,
        localBootQuarantinedIds: Set<String>
    ) {
        latestPermissions = CachedPermissionSnapshot(items, localBootQuarantinedIds)
    }

    fun peekPermissionItems(
        diagnosticsSnapshot: PluginRuntimeDiagnosticsSnapshot?
    ): List<PluginPermissionItem>? {
        val cached = latestPermissions ?: return null
        if (diagnosticsSnapshot == null) return cached.items
        val runtimeQuarantined = diagnosticsSnapshot.plugins
            .filter { it.quarantineReason != null || it.status == PluginRuntimeStatus.QUARANTINED }
            .mapTo(HashSet()) { it.pluginId }
        return cached.items.map { item ->
            val pluginId = item.state.entry.pluginId
            val nextQuarantined = item.state.entry.quarantineReason != null ||
                pluginId in cached.localBootQuarantinedIds ||
                pluginId in runtimeQuarantined
            if (nextQuarantined == item.isQuarantined) item else item.copy(isQuarantined = nextQuarantined)
        }
    }

    fun invalidateUiSnapshots(
        clearPackageInspection: Boolean = false,
        clearHostVersion: Boolean = false
    ) {
        latestCatalogState = null
        latestPermissions = null
        if (clearHostVersion) {
            cachedHostVersionCode = null
            cachedHostVersionAtElapsedMs = 0L
        }
        if (clearPackageInspection) {
            synchronized(lock) {
                inspectedPackages.clear()
                libraryAudits.clear()
            }
        }
    }

    fun clearAllForTest() {
        invalidateUiSnapshots(clearPackageInspection = true, clearHostVersion = true)
    }

    private fun canonicalPathOf(file: File): String =
        runCatching { file.canonicalPath }.getOrElse { file.absolutePath }
}

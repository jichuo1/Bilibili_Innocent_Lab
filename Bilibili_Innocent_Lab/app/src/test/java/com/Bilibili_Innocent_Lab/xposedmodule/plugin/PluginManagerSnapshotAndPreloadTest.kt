// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.plugin

import com.Bilibili_Innocent_Lab.xposedmodule.plugin.container.PluginIndexEntry
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.container.PluginRepository
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.diagnostics.PluginDiagnosticEntry
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.diagnostics.PluginRuntimeDiagnosticsSnapshot
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.diagnostics.PluginRuntimeStatus
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.group.PluginGroup
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.sandbox.BundledLibraryAuditReport
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.store.CatalogFetchResult
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.store.OfficialPluginCatalog
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.store.OfficialPluginCatalogCodec
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.store.OfficialPluginCatalogConfig
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.store.OfficialPluginCatalogEntry
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.store.OfficialPluginCatalogSnapshotStore
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.ui.InspectedPluginPackage
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.ui.LoadedPluginCatalogState
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.ui.PluginDisplayItem
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.ui.PluginManagerSnapshotCache
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.ui.PluginPermissionItem
import com.bilab.plugin.api.model.PluginPermission
import com.bilab.plugin.api.model.PluginQuarantineReason
import com.bilab.plugin.api.model.PluginTier
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

class PluginManagerSnapshotAndPreloadTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Before
    fun setUp() {
        PluginManagerSnapshotCache.clearAllForTest()
        OfficialPluginCatalogSnapshotStore.clearMemoryForTest()
    }

    @After
    fun tearDown() {
        PluginManagerSnapshotCache.clearAllForTest()
        OfficialPluginCatalogSnapshotStore.clearMemoryForTest()
    }

    @Test
    fun packageInspectionCacheReusesSameArtifactAndInvalidatesOnChangeOrRejection() {
        val pkg = tempFolder.newFile("sample.bilp")
        pkg.writeBytes("v1-bytes".toByteArray())
        val shaA = "a".repeat(64)
        val shaB = "b".repeat(64)
        val calls = AtomicInteger(0)

        val first = PluginManagerSnapshotCache.getOrInspectPackage(pkg, shaA, hostVersionCode = 9_200_000L) {
            calls.incrementAndGet()
            InspectedPluginPackage("Sample Plugin", settingsSchema = null, schemaRejected = false)
        }
        val second = PluginManagerSnapshotCache.getOrInspectPackage(pkg, shaA, hostVersionCode = 9_200_000L) {
            calls.incrementAndGet()
            InspectedPluginPackage("Should Not Run", settingsSchema = null, schemaRejected = false)
        }
        assertEquals(1, calls.get())
        assertEquals("Sample Plugin", first.displayName)
        assertEquals(first, second)

        // Package SHA changes -> must re-inspect
        val changedSha = PluginManagerSnapshotCache.getOrInspectPackage(pkg, shaB, hostVersionCode = 9_200_000L) {
            calls.incrementAndGet()
            InspectedPluginPackage("Updated Plugin", settingsSchema = null, schemaRejected = false)
        }
        assertEquals(2, calls.get())
        assertEquals("Updated Plugin", changedSha.displayName)

        // Host version changes -> must re-inspect
        PluginManagerSnapshotCache.getOrInspectPackage(pkg, shaB, hostVersionCode = 9_300_000L) {
            calls.incrementAndGet()
            InspectedPluginPackage("Updated Plugin", settingsSchema = null, schemaRejected = false)
        }
        assertEquals(3, calls.get())

        // File content/size changes on disk -> must re-inspect
        pkg.writeBytes("v2-longer-bytes-content".toByteArray())
        PluginManagerSnapshotCache.getOrInspectPackage(pkg, shaB, hostVersionCode = 9_300_000L) {
            calls.incrementAndGet()
            InspectedPluginPackage("Disk Changed", settingsSchema = null, schemaRejected = false)
        }
        assertEquals(4, calls.get())

        // Rejected/tampered inspection result must NEVER be cached (fail-closed)
        val badPkg = tempFolder.newFile("bad.bilp")
        badPkg.writeBytes("corrupt".toByteArray())
        repeat(2) {
            val rejected = PluginManagerSnapshotCache.getOrInspectPackage(badPkg, shaA, hostVersionCode = 9_300_000L) {
                calls.incrementAndGet()
                InspectedPluginPackage("bad.id", settingsSchema = null, schemaRejected = true)
            }
            assertTrue(rejected.schemaRejected)
        }
        assertEquals(6, calls.get())
    }

    @Test
    fun libraryAuditCacheReusesUnchangedFingerprintsAndInvalidatesWhenCleared() {
        val pkg = tempFolder.newFile("ort.bilp")
        pkg.writeBytes("native-so-package".toByteArray())
        val entry = sampleIndexEntry("bilab.plugin.ort", "c".repeat(64))
        val auditCalls = AtomicInteger(0)

        val key1 = PluginManagerSnapshotCache.buildLibraryAuditKey(
            repoRootPath = tempFolder.root.absolutePath,
            abiFilter = "arm64-v8a",
            includeDisabled = false,
            eligibleEntriesWithFiles = listOf(entry to pkg)
        )
        val report1 = PluginManagerSnapshotCache.getOrAuditLibraries(key1) {
            auditCalls.incrementAndGet()
            BundledLibraryAuditReport(
                abiFilter = "arm64-v8a",
                scannedPluginCount = 1,
                groups = emptyList(),
                deduplicableGroups = emptyList(),
                conflictGroups = emptyList(),
                totalEstimatedSavedBytes = 0L
            )
        }
        val key2 = PluginManagerSnapshotCache.buildLibraryAuditKey(
            repoRootPath = tempFolder.root.absolutePath,
            abiFilter = "arm64-v8a",
            includeDisabled = false,
            eligibleEntriesWithFiles = listOf(entry to pkg)
        )
        val report2 = PluginManagerSnapshotCache.getOrAuditLibraries(key2) {
            auditCalls.incrementAndGet()
            error("Audit should hit cache")
        }
        assertEquals(1, auditCalls.get())
        assertEquals(report1, report2)

        PluginManagerSnapshotCache.invalidateUiSnapshots(clearPackageInspection = true)
        PluginManagerSnapshotCache.getOrAuditLibraries(key2) {
            auditCalls.incrementAndGet()
            report1
        }
        assertEquals(2, auditCalls.get())
    }

    @Test
    fun catalogStateVisualEquivalenceIgnoresDiagnosticsTimestampAndProjectsUpdates() {
        val entry = sampleIndexEntry("bilab.plugin.demo", "d".repeat(64))
        val diag1 = PluginRuntimeDiagnosticsSnapshot(
            capturedAtEpochMs = 1_000L,
            plugins = listOf(
                PluginDiagnosticEntry(
                    pluginId = entry.pluginId,
                    tier = PluginTier.DECLARATIVE_BUNDLE,
                    status = PluginRuntimeStatus.ACTIVE,
                    hookCount = 3,
                    faultCount = 0
                )
            )
        )
        val diag2SameContentNewTimestamp = diag1.copy(capturedAtEpochMs = 9_999L)
        val diag3ChangedHooks = diag1.copy(
            capturedAtEpochMs = 10_000L,
            plugins = listOf(diag1.plugins.single().copy(hookCount = 5))
        )

        val item1 = PluginDisplayItem(
            entry = entry,
            displayName = "Demo Plugin",
            settingsSchema = null,
            schemaRejected = false,
            runtimeEntry = diag1.plugins.single(),
            localBootQuarantineReason = null,
            localBootFailureCount = 0,
            hasPreviousGood = false
        )
        val group = PluginGroup(id = "grp-1", name = "Media", pluginIds = listOf(entry.pluginId))
        val state1 = LoadedPluginCatalogState(
            items = listOf(item1),
            orphanRuntimeEntries = emptyList(),
            snapshot = diag1,
            groups = listOf(group),
            libraryAudit = null,
            includesGroups = true
        )
        val state2 = state1.copy(snapshot = diag2SameContentNewTimestamp)
        assertTrue(state1.isVisuallyEquivalentTo(state2))

        val projected = state1.withDiagnostics(diag3ChangedHooks)
        assertFalse(state1.isVisuallyEquivalentTo(projected))
        assertEquals(5, projected.items.single().runtimeEntry?.hookCount)

        // Updating with modal-mode state (includesGroups = false) preserves embedded groups snapshot
        PluginManagerSnapshotCache.updateCatalogState(state1)
        val modalState = state1.copy(groups = emptyList(), includesGroups = false)
        PluginManagerSnapshotCache.updateCatalogState(modalState)
        val peekedEmbedded = PluginManagerSnapshotCache.peekCatalogState(requireGroups = true, diagnosticsSnapshot = diag3ChangedHooks)
        assertNotNull(peekedEmbedded)
        assertEquals(listOf(group), peekedEmbedded!!.groups)
        assertEquals(5, peekedEmbedded.items.single().runtimeEntry?.hookCount)

        // Group management projection works instantly from cached catalog state
        val groupProjection = PluginManagerSnapshotCache.peekGroupManagementState(diag3ChangedHooks)
        assertNotNull(groupProjection)
        assertEquals(1, groupProjection!!.groups.size)
        assertEquals("Demo Plugin", groupProjection.installed.single().name)
    }

    @Test
    fun permissionSnapshotTracksLiveRuntimeQuarantineOnsetAndClearance() {
        val entry = sampleIndexEntry("bilab.plugin.perm", "e".repeat(64))
        val permState = PluginRepository.PermissionState(
            entry = entry,
            requestedPermissions = setOf(PluginPermission.L0_DATA_ONLY),
            grantedPermissions = setOf(PluginPermission.L0_DATA_ONLY),
            canAuthorize = false,
            canRevoke = true
        )
        PluginManagerSnapshotCache.updatePermissionItems(
            items = listOf(PluginPermissionItem(permState, "Perm Plugin", isQuarantined = false)),
            localBootQuarantinedIds = emptySet()
        )

        val quarantinedDiag = PluginRuntimeDiagnosticsSnapshot(
            capturedAtEpochMs = 2_000L,
            plugins = listOf(
                PluginDiagnosticEntry(
                    pluginId = entry.pluginId,
                    tier = PluginTier.DECLARATIVE_BUNDLE,
                    status = PluginRuntimeStatus.QUARANTINED,
                    quarantineReason = PluginQuarantineReason.CALLBACK_FAULT_STORM
                )
            )
        )
        val whileQuarantined = PluginManagerSnapshotCache.peekPermissionItems(quarantinedDiag)
        assertEquals(true, whileQuarantined?.single()?.isQuarantined)

        val healthyDiag = PluginRuntimeDiagnosticsSnapshot(
            capturedAtEpochMs = 3_000L,
            plugins = listOf(
                PluginDiagnosticEntry(
                    pluginId = entry.pluginId,
                    tier = PluginTier.DECLARATIVE_BUNDLE,
                    status = PluginRuntimeStatus.ACTIVE
                )
            )
        )
        val afterClear = PluginManagerSnapshotCache.peekPermissionItems(healthyDiag)
        assertEquals(false, afterClear?.single()?.isQuarantined)
    }

    @Test
    fun officialCatalogSnapshotStoreRoundtripsAndRejectsTamperedOrExpiredDiskSnapshot() {
        val cacheFile = OfficialPluginCatalogSnapshotStore.snapshotFile(tempFolder.root)
        val result = sampleCatalogFetchResult()

        val recorded = OfficialPluginCatalogSnapshotStore.recordNetworkResult(
            cacheFile = cacheFile,
            result = result,
            nowElapsedMs = 10_000L,
            nowEpochMs = 1_700_000_000_000L
        )
        assertTrue(cacheFile.isFile)
        assertTrue(OfficialPluginCatalogSnapshotStore.isMemoryFresh(recorded, nowElapsedMs = 10_000L + 60_000L))
        assertFalse(
            OfficialPluginCatalogSnapshotStore.isMemoryFresh(
                recorded,
                nowElapsedMs = 10_000L + OfficialPluginCatalogSnapshotStore.MEMORY_FRESH_TTL_MS + 1L
            )
        )

        // Simulate cold process restart: clear memory, read disk snapshot
        OfficialPluginCatalogSnapshotStore.clearMemoryForTest()
        assertNull(OfficialPluginCatalogSnapshotStore.peekMemory())

        val fromDisk = OfficialPluginCatalogSnapshotStore.readDiskSnapshot(
            cacheFile = cacheFile,
            nowElapsedMs = 20_000L,
            nowEpochMs = 1_700_000_000_000L + 3_600_000L
        )
        assertNotNull(fromDisk)
        assertTrue(fromDisk!!.fromDiskSnapshot)
        assertFalse(OfficialPluginCatalogSnapshotStore.isMemoryFresh(fromDisk, nowElapsedMs = 20_000L))
        assertEquals(result.catalog, fromDisk.result.catalog)
        assertEquals(fromDisk, OfficialPluginCatalogSnapshotStore.peekMemory())

        // Expired disk snapshot must be rejected and cleaned up
        OfficialPluginCatalogSnapshotStore.clearMemoryForTest()
        val expired = OfficialPluginCatalogSnapshotStore.readDiskSnapshot(
            cacheFile = cacheFile,
            nowElapsedMs = 30_000L,
            nowEpochMs = 1_700_000_000_000L + OfficialPluginCatalogSnapshotStore.DISK_SNAPSHOT_MAX_AGE_MS + 1_000L
        )
        assertNull(expired)
        assertFalse(cacheFile.exists())

        // Tampered catalog JSON (foreign repository) must fail closed and be removed
        cacheFile.parentFile?.mkdirs()
        val badCatalogJson = JSONObject(OfficialPluginCatalogCodec.encodeJson(result.catalog))
            .put("repository", "evil/attacker-repo")
            .toString()
        val badEnvelope = JSONObject()
            .put("schemaVersion", 1)
            .put("savedAtEpochMs", 1_700_000_000_000L)
            .put("endpointName", "GitHub Raw")
            .put("usedMirror", false)
            .put("catalogJson", badCatalogJson)
            .toString()
        cacheFile.writeText(badEnvelope, Charsets.UTF_8)
        val rejected = OfficialPluginCatalogSnapshotStore.readDiskSnapshot(
            cacheFile = cacheFile,
            nowElapsedMs = 40_000L,
            nowEpochMs = 1_700_000_000_000L + 1_000L
        )
        assertNull(rejected)
        assertFalse(cacheFile.exists())
    }

    @Test
    fun hostVersionCodeCacheHonorsTtlAndInvalidation() {
        val calls = AtomicInteger(0)
        val v1 = PluginManagerSnapshotCache.getOrResolveHostVersionCode(1_000L) {
            calls.incrementAndGet()
            9_210_000L
        }
        val v2 = PluginManagerSnapshotCache.getOrResolveHostVersionCode(5_000L) {
            calls.incrementAndGet()
            9_999_999L
        }
        assertEquals(1, calls.get())
        assertEquals(v1, v2)

        PluginManagerSnapshotCache.invalidateUiSnapshots(clearHostVersion = true)
        val v3 = PluginManagerSnapshotCache.getOrResolveHostVersionCode(6_000L) {
            calls.incrementAndGet()
            9_220_000L
        }
        assertEquals(2, calls.get())
        assertEquals(9_220_000L, v3)
    }

    private fun sampleIndexEntry(pluginId: String, sha256: String): PluginIndexEntry = PluginIndexEntry(
        pluginId = pluginId,
        versionCode = 100,
        versionName = "1.0.0",
        tier = PluginTier.DECLARATIVE_BUNDLE,
        enabled = true,
        packageSha256 = sha256,
        permissions = setOf(PluginPermission.L0_DATA_ONLY)
    )

    private fun sampleCatalogFetchResult(): CatalogFetchResult {
        val entry = OfficialPluginCatalogEntry(
            pluginId = "com.bilab.plugin.sample",
            displayName = "Sample Official Plugin",
            displayNameZh = "官方示例插件",
            summary = "Sample description",
            versionCode = 100,
            versionName = "1.0.0",
            supportedAbis = listOf("arm64-v8a"),
            fileName = "sample-v1.0.0.bilp",
            sizeBytes = 64 * 1024L,
            sha256 = "f".repeat(64),
            releaseTag = "sample-v1.0.0",
            downloadUrls = listOf(
                "https://github.com/${OfficialPluginCatalogConfig.DEFAULT_REPOSITORY}/releases/download/sample-v1.0.0/sample-v1.0.0.bilp"
            )
        )
        return CatalogFetchResult(
            catalog = OfficialPluginCatalog(
                schemaVersion = OfficialPluginCatalogCodec.CURRENT_SCHEMA_VERSION,
                generatedAt = "2026-12-03T00:00:00Z",
                repository = OfficialPluginCatalogConfig.DEFAULT_REPOSITORY,
                plugins = listOf(entry)
            ),
            endpointName = "GitHub Raw",
            usedMirror = false
        )
    }
}

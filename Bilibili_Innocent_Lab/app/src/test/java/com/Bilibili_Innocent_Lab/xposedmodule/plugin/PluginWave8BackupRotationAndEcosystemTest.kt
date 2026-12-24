// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.Bilibili_Innocent_Lab.xposedmodule.plugin

import com.Bilibili_Innocent_Lab.xposedmodule.plugin.backup.BackupRestorePluginStatus
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.backup.PluginBackupManager
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.container.BilpKeyRotationVerifier
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.container.BilpPackageVerifier
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.container.PluginInstallRejectedException
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.container.PluginRepository
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.container.PluginSignatureVerifier
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.container.TrustedSigner
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.container.TrustedSignerRegistry
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.diagnostics.PluginDiagnosticEntry
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.diagnostics.PluginRuntimeDiagnostics
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.diagnostics.PluginRuntimeDiagnosticsCodec
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.diagnostics.PluginRuntimeDiagnosticsSnapshot
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.diagnostics.PluginRuntimeStatus
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.settings.InMemoryPluginPreferenceBackend
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.settings.PluginSettingsStore
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.state.PluginInstallAction
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.state.PluginInstallOptions
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.state.PluginInstallRejectReason
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.state.PluginRevocationSource
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.HostRuntimeDiagnosticsSource
import com.bilab.plugin.api.model.PluginPermission
import com.bilab.plugin.api.model.PluginQuarantineReason
import com.bilab.plugin.api.model.PluginSettingExportPolicy
import com.bilab.plugin.api.model.PluginSettingField
import com.bilab.plugin.api.model.PluginSettingSchema
import com.bilab.plugin.api.model.PluginTier
import com.bilab.testfixtures.TestZipBuilder
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.spec.ECGenParameterSpec
import java.util.Base64
import java.util.Locale

class PluginWave8BackupRotationAndEcosystemTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun multiProcessPluginDiagnosticsMergeAndBackupArchiveClosesZipBeforeMove() {
        PluginRuntimeDiagnostics.resetForTests()
        try {
            val source = HostRuntimeDiagnosticsSource(9_210_000L, 123456L, 23L)
            val mainSnap = PluginRuntimeDiagnosticsSnapshot(
                capturedAtEpochMs = 1000L,
                processName = PluginRuntimeDiagnosticsCodec.TARGET_PACKAGE,
                plugins = listOf(
                    PluginDiagnosticEntry(
                        pluginId = "com.bilab.plugin.sponsorblock",
                        tier = PluginTier.SIGNED_CODE,
                        status = PluginRuntimeStatus.ACTIVE,
                        hookCount = 2
                    ),
                    PluginDiagnosticEntry(
                        pluginId = "com.bilab.plugin.frame.rife",
                        tier = PluginTier.SIGNED_CODE,
                        status = PluginRuntimeStatus.ACTIVE,
                        faultCount = 1,
                        hookCount = 3
                    )
                )
            )
            val mediaSnap = PluginRuntimeDiagnosticsSnapshot(
                capturedAtEpochMs = 2000L,
                processName = PluginRuntimeDiagnosticsCodec.MEDIA_PROCESS_NAME,
                plugins = listOf(
                    PluginDiagnosticEntry(
                        pluginId = "com.bilab.plugin.frame.rife",
                        tier = PluginTier.SIGNED_CODE,
                        status = PluginRuntimeStatus.QUARANTINED,
                        quarantineReason = PluginQuarantineReason.BOOT_CRASH_LOOP,
                        faultCount = 2,
                        hookCount = 0
                    ),
                    PluginDiagnosticEntry(
                        pluginId = "com.bilab.plugin.audio.ort",
                        tier = PluginTier.SIGNED_CODE,
                        status = PluginRuntimeStatus.ACTIVE,
                        hookCount = 1
                    )
                )
            )

            val mainEncoded = PluginRuntimeDiagnosticsCodec.encode(mainSnap)
            val mediaEncoded = PluginRuntimeDiagnosticsCodec.encode(mediaSnap)
            assertEquals(
                PluginRuntimeDiagnosticsCodec.MEDIA_PROCESS_NAME,
                PluginRuntimeDiagnosticsCodec.decodeOrNull(mediaEncoded)?.processName
            )
            val rogueProcess = JSONObject(mediaEncoded).put("process", "tv.danmaku.bili:push").toString()
            assertNull("Arbitrary process names must be rejected", PluginRuntimeDiagnosticsCodec.decodeOrNull(rogueProcess))

            assertTrue(PluginRuntimeDiagnostics.receivePayload(mainEncoded, source))
            assertTrue(PluginRuntimeDiagnostics.receivePayload(mediaEncoded, source))
            val merged = requireNotNull(PluginRuntimeDiagnostics.latestReceived()).snapshot
            assertEquals(2000L, merged.capturedAtEpochMs)
            assertEquals(3, merged.plugins.size)
            val mergedRife = merged.plugins.first { it.pluginId == "com.bilab.plugin.frame.rife" }
            assertEquals(PluginRuntimeStatus.QUARANTINED, mergedRife.status)
            assertEquals(PluginQuarantineReason.BOOT_CRASH_LOOP, mergedRife.quarantineReason)
            assertEquals(3, mergedRife.faultCount)
            assertEquals(3, mergedRife.hookCount)
            assertEquals(
                PluginRuntimeStatus.ACTIVE,
                merged.plugins.first { it.pluginId == "com.bilab.plugin.audio.ort" }.status
            )
            assertEquals(
                PluginRuntimeStatus.ACTIVE,
                merged.plugins.first { it.pluginId == "com.bilab.plugin.sponsorblock" }.status
            )
        } finally {
            PluginRuntimeDiagnostics.resetForTests()
        }

        // Verify PluginBackupManager closes ZipOutputStream before moving final archive into place.
        val signer = createEcdsaSigner("backup-close-order")
        val registry = TrustedSignerRegistry(listOf(signer.signer))
        val repoDir = tempFolder.newFolder("backup-close-repo")
        val repo = PluginRepository(repoDir, registry, enforcePosixPermissions = false)
        val settingsStore = PluginSettingsStore(InMemoryPluginPreferenceBackend())
        val pkgBytes = buildDeclarativeSignedBilp(
            pluginId = "com.bilab.plugin.backupclose",
            versionCode = 1,
            signer = signer.signer,
            privateKey = signer.privateKey,
            permissions = setOf(PluginPermission.L0_DATA_ONLY)
        )
        repo.installWithPolicy(pkgBytes, HOST_VERSION).getOrThrow()
        val destArchive = File(tempFolder.newFolder("backup-out"), "closed-archive.bilpbak")
        val manifest = PluginBackupManager.exportBackupArchive(
            repo = repo,
            settingsStore = settingsStore,
            destFile = destArchive,
            hostVersionCode = HOST_VERSION
        ).getOrThrow()
        assertEquals(1, manifest.plugins.size)
        java.util.zip.ZipFile(destArchive).use { zip ->
            assertNotNull(zip.getEntry(PluginBackupManager.ENTRY_BACKUP_MANIFEST))
        }
        val inspected = PluginBackupManager.inspectBackupArchive(destArchive).getOrThrow()
        assertEquals(1, inspected.manifest.plugins.size)
    }

    @Test
    fun keyRotationContinuityPreservesGrantsRaisesAntiReplayFloorAndRejectsRevokedOldKey() {
        val oldSigner = createEcdsaSigner("rot-old-ecdsa")
        val newSigner = createEd25519Signer("rot-new-ed25519")
        // Note: ONLY oldSigner is pre-pinned in TrustedSignerRegistry; newSigner must authenticate via BILP_ROTATION.json
        val registry = TrustedSignerRegistry(listOf(oldSigner.signer))
        val repoDir = tempFolder.newFolder("repo-rot")
        val repo = PluginRepository(
            rootDir = repoDir,
            signerRegistry = registry,
            enforcePosixPermissions = false,
            allowExternalSelfSigned = false
        )

        val pluginId = "com.bilab.plugin.rotdemo"
        val v1Bytes = buildDeclarativeSignedBilp(
            pluginId = pluginId,
            versionCode = 1,
            signer = oldSigner.signer,
            privateKey = oldSigner.privateKey,
            permissions = setOf(PluginPermission.L1_CONTENT_FILTER)
        )
        val v1Install = repo.installWithPolicy(
            packageBytes = v1Bytes,
            hostVersionCode = HOST_VERSION,
            options = PluginInstallOptions(enableOnInstall = true)
        ).getOrThrow()
        assertEquals(PluginInstallAction.INSTALLED, v1Install.action)
        assertEquals(oldSigner.signer.publicKeySha256, repo.grantStore().grantFor(pluginId)?.verifiedSignerSha256)

        val proof = BilpKeyRotationVerifier.createSignedProof(
            pluginId = pluginId,
            previousSigner = oldSigner.signer,
            previousPrivateKey = oldSigner.privateKey,
            newSigner = newSigner.signer,
            newPrivateKey = newSigner.privateKey,
            minSafeVersionCode = 2,
            issuedAtEpochSec = 1_800_000_000L
        )
        val v2Bytes = buildDeclarativeSignedBilp(
            pluginId = pluginId,
            versionCode = 2,
            signer = newSigner.signer,
            privateKey = newSigner.privateKey,
            permissions = setOf(PluginPermission.L1_CONTENT_FILTER),
            extraEntries = mapOf(
                BilpPackageVerifier.ENTRY_KEY_ROTATION to BilpKeyRotationVerifier.encodeJson(proof).toByteArray(Charsets.UTF_8)
            )
        )
        val preview = com.Bilibili_Innocent_Lab.xposedmodule.plugin.state.PluginInstallPreviewCoordinator
            .inspectPackageBytes(v2Bytes, HOST_VERSION, repo, registry).getOrThrow()
        assertNull(preview.blockedReason)
        assertFalse(preview.requiresIdentityMigration)
        assertEquals(false, preview.permissionDiff?.requiresReauthorization)
        val v2Install = repo.installWithPolicy(
            packageBytes = v2Bytes,
            hostVersionCode = HOST_VERSION,
            options = PluginInstallOptions(allowIdentityMigration = false, autoGrantUpgradePermissions = false)
        ).getOrThrow()
        assertEquals(PluginInstallAction.UPGRADED, v2Install.action)
        assertTrue(v2Install.enabledAfterAction)
        assertFalse(v2Install.requiresReauthorization)
        assertEquals(newSigner.signer.publicKeySha256, v2Install.verifiedSignerSha256)
        assertEquals(newSigner.signer.publicKeySha256, repo.grantStore().grantFor(pluginId)?.verifiedSignerSha256)
        assertEquals(2, repo.revocationStore().readDocument().versionFloors[pluginId]?.minAcceptedVersionCode)

        // Uninstalling and re-installing older v1 signed by old key must fail due to anti-replay floor
        assertTrue(repo.uninstall(pluginId))
        val replayResult = repo.installWithPolicy(v1Bytes, HOST_VERSION)
        assertTrue(replayResult.isFailure)
        val replayEx = replayResult.exceptionOrNull() as PluginInstallRejectedException
        assertEquals(PluginInstallRejectReason.BELOW_MIN_SAFE_VERSION, replayEx.rejectReason)

        // Compromised/revoked old key CANNOT rotate to a new key
        val compOld = createEcdsaSigner("comp-old")
        val compNew = createEcdsaSigner("comp-new")
        val repo2 = PluginRepository(
            rootDir = tempFolder.newFolder("repo-rot-revoked"),
            signerRegistry = TrustedSignerRegistry(listOf(compOld.signer)),
            enforcePosixPermissions = false
        )
        repo2.revocationStore().revokeSigner(
            signerSha256 = compOld.signer.publicKeySha256,
            source = PluginRevocationSource.SECURITY_GATEWAY
        )
        val evilProof = BilpKeyRotationVerifier.createSignedProof(
            pluginId = "com.bilab.plugin.evilrot",
            previousSigner = compOld.signer,
            previousPrivateKey = compOld.privateKey,
            newSigner = compNew.signer,
            newPrivateKey = compNew.privateKey,
            minSafeVersionCode = 1,
            issuedAtEpochSec = 1_800_000_100L
        )
        val evilBytes = buildDeclarativeSignedBilp(
            pluginId = "com.bilab.plugin.evilrot",
            versionCode = 1,
            signer = compNew.signer,
            privateKey = compNew.privateKey,
            permissions = emptySet(),
            extraEntries = mapOf(
                BilpPackageVerifier.ENTRY_KEY_ROTATION to BilpKeyRotationVerifier.encodeJson(evilProof).toByteArray(Charsets.UTF_8)
            )
        )
        assertTrue(repo2.installWithPolicy(evilBytes, HOST_VERSION).isFailure)
    }

    @Test
    fun rawSettingsExportAndRestoreIsolatesNamespacesHonorsExportNeverAndPreservesUnknownKeys() {
        val pluginId = "com.bilab.plugin.prefs"
        val sourceBackend = InMemoryPluginPreferenceBackend(
            mapOf(
                "plg.$pluginId.enable_extra" to true,
                "plg.$pluginId.threshold" to 42,
                "plg.$pluginId.mode" to "strict",
                "plg.$pluginId.api_token" to "top_secret_never_leave",
                "plg.$pluginId.future_v3_flag" to "beta_enabled",
                "plg.com.other.plugin.leak" to "foreign_secret",
                "host_core_setting" to "do_not_export"
            )
        )
        val schema = PluginSettingSchema(
            pluginId = pluginId,
            schemaVersion = 2,
            fields = listOf(
                PluginSettingField.BoolField("plg.$pluginId.enable_extra", "Enable"),
                PluginSettingField.IntField("plg.$pluginId.threshold", "Threshold", 10, min = 1, max = 100),
                PluginSettingField.EnumField("plg.$pluginId.mode", "Mode", listOf("normal", "strict"), "normal"),
                PluginSettingField.TextField(
                    key = "plg.$pluginId.api_token",
                    title = "Token",
                    exportPolicy = PluginSettingExportPolicy.EXPORT_NEVER
                )
            )
        )
        val sourceStore = PluginSettingsStore(sourceBackend)
        sourceStore.registerSchema(schema)

        val snapshot = sourceStore.exportRawSnapshot(pluginId)
        assertEquals(2, snapshot.schemaVersion)
        assertTrue("EXPORT_NEVER key must never be exported", "plg.$pluginId.api_token" !in snapshot.entries)
        assertTrue("Foreign plugin key must never be exported", "plg.com.other.plugin.leak" !in snapshot.entries)
        assertTrue("Host setting must never be exported", "host_core_setting" !in snapshot.entries)
        assertEquals(true, snapshot.entries["plg.$pluginId.enable_extra"])
        assertEquals(42, snapshot.entries["plg.$pluginId.threshold"])
        assertEquals("strict", snapshot.entries["plg.$pluginId.mode"])
        assertEquals("beta_enabled", snapshot.entries["plg.$pluginId.future_v3_flag"])

        // Round-trip through JSON and inject invalid/foreign/EXPORT_NEVER attempts
        val decoded = PluginSettingsStore.decodeRawSnapshotJson(
            PluginSettingsStore.encodeRawSnapshotJson(snapshot)
        )
        val crafted = decoded.copy(
            entries = decoded.entries + mapOf(
                "plg.com.attacker.foreign.x" to "evil",
                "plg.$pluginId.threshold" to 999, // out of max=100
                "plg.$pluginId.mode" to "invalid_enum_choice",
                "plg.$pluginId.api_token" to "overwrite_attempt"
            )
        )

        val targetBackend = InMemoryPluginPreferenceBackend(
            mapOf(
                "unrelated_existing_key" to "keep_me",
                "plg.$pluginId.api_token" to "local_secret_stay_intact"
            )
        )
        val targetStore = PluginSettingsStore(targetBackend)
        val report = targetStore.restoreRawSnapshot(pluginId, crafted, schema)

        assertTrue("plg.$pluginId.enable_extra" in report.restoredKeys)
        assertTrue("plg.$pluginId.future_v3_flag" in report.unknownFromNewerKeys)
        assertTrue("plg.$pluginId.api_token" in report.skippedExportNeverKeys)
        assertTrue("plg.com.attacker.foreign.x" in report.rejectedForeignKeys)
        assertTrue("plg.$pluginId.threshold" in report.rejectedInvalidKeys)
        assertTrue("plg.$pluginId.mode" in report.rejectedInvalidKeys)

        // Verify backend integrity: never cleared, never overwrote EXPORT_NEVER, kept unknown future key
        assertEquals("keep_me", targetBackend.rawSnapshot()["unrelated_existing_key"])
        assertEquals("local_secret_stay_intact", targetBackend.rawSnapshot()["plg.$pluginId.api_token"])
        assertEquals("beta_enabled", targetBackend.rawSnapshot()["plg.$pluginId.future_v3_flag"])
        assertEquals(true, targetBackend.rawSnapshot()["plg.$pluginId.enable_extra"])
        assertNull(targetBackend.rawSnapshot()["plg.com.attacker.foreign.x"])
    }

    @Test
    fun backupManagerExportsOriginalPackageAndRestoresDisabledWithoutGrantsAndRespectsRevocation() {
        val signerA = createEcdsaSigner("bak-a")
        val signerB = createEcdsaSigner("bak-b")
        val registry = TrustedSignerRegistry(listOf(signerA.signer, signerB.signer))

        val srcRepo = PluginRepository(
            rootDir = tempFolder.newFolder("src-repo"),
            signerRegistry = registry,
            enforcePosixPermissions = false
        )
        val idA = "com.bilab.plugin.bakalpha"
        val idB = "com.bilab.plugin.bakbeta"
        val schemaA = PluginSettingSchema(
            pluginId = idA,
            fields = listOf(
                PluginSettingField.BoolField("plg.$idA.clean", "Clean", defaultValue = false),
                PluginSettingField.TextField(
                    key = "plg.$idA.secret",
                    title = "Secret",
                    exportPolicy = PluginSettingExportPolicy.EXPORT_NEVER
                )
            )
        )
        val pkgABytes = buildDeclarativeSignedBilp(
            pluginId = idA,
            versionCode = 2,
            signer = signerA.signer,
            privateKey = signerA.privateKey,
            permissions = setOf(PluginPermission.L1_CONTENT_FILTER),
            schema = schemaA
        )
        val pkgBBytes = buildDeclarativeSignedBilp(
            pluginId = idB,
            versionCode = 1,
            signer = signerB.signer,
            privateKey = signerB.privateKey,
            permissions = setOf(PluginPermission.L1_CONTENT_FILTER)
        )
        assertTrue(srcRepo.installWithPolicy(pkgABytes, HOST_VERSION).isSuccess)
        assertTrue(srcRepo.installWithPolicy(pkgBBytes, HOST_VERSION).isSuccess)

        val srcSettings = PluginSettingsStore(
            InMemoryPluginPreferenceBackend(
                mapOf(
                    "plg.$idA.clean" to true,
                    "plg.$idA.secret" to "local_only"
                )
            )
        )

        // 1. Export original .bilp and check exact digest match
        val exportedOriginal = File(tempFolder.root, "alpha_original.bilp")
        val expRes = PluginBackupManager.exportOriginalBilp(srcRepo, idA, exportedOriginal)
        assertTrue(expRes.isSuccess)
        assertEquals(sha256Hex(pkgABytes), sha256Hex(exportedOriginal.readBytes()))

        // 2. Export .bilpbak archive and inspect contents
        val bakFile = File(tempFolder.root, "plugins.bilpbak")
        val bakManifest = PluginBackupManager.exportBackupArchive(
            repo = srcRepo,
            settingsStore = srcSettings,
            destFile = bakFile,
            hostVersionCode = HOST_VERSION
        ).getOrThrow()
        java.util.zip.ZipFile(bakFile).use { zip ->
            val entry = zip.getEntry(bakManifest.plugins.single { it.pluginId == idA }.settingsEntryName)
            val json = zip.getInputStream(entry).bufferedReader().use { it.readText() }
            assertFalse(json.contains("local_only"))
            assertTrue(json.contains("plg.$idA.clean"))
        }
        assertEquals(2, bakManifest.plugins.size)
        val inspection = PluginBackupManager.inspectBackupArchive(bakFile).getOrThrow()
        assertTrue(inspection.zipEntries.none { it.name.contains("grant") || it.name.contains("revocation") })

        // 3. Restore into dstRepo where idB is pre-revoked -> idA restores DISABLED with 0 grants, idB is BLOCKED
        val dstRepo = PluginRepository(
            rootDir = tempFolder.newFolder("dst-repo"),
            signerRegistry = registry,
            enforcePosixPermissions = false
        )
        dstRepo.revocationStore().revokePlugin(idB, source = PluginRevocationSource.USER_LOCAL)
        val dstSettings = PluginSettingsStore(InMemoryPluginPreferenceBackend())

        val report = PluginBackupManager.restoreBackupArchive(
            archiveFile = bakFile,
            repo = dstRepo,
            settingsStore = dstSettings,
            hostVersionCode = HOST_VERSION
        ).getOrThrow()

        val itemA = report.items.first { it.pluginId == idA }
        val itemB = report.items.first { it.pluginId == idB }
        assertEquals(BackupRestorePluginStatus.RESTORED_DISABLED, itemA.status)
        assertEquals(BackupRestorePluginStatus.BLOCKED, itemB.status)
        assertEquals(PluginInstallRejectReason.REVOKED_PLUGIN, itemB.rejectReason)

        val dstIndexA = dstRepo.exportIndexDocument().entries.first { it.pluginId == idA }
        assertFalse("Restored plugin must stay disabled until user reviews", dstIndexA.enabled)
        assertNull("Restored plugin must not auto-grant permissions", dstRepo.grantStore().grantFor(idA))
        assertTrue(dstRepo.exportIndexDocument().entries.none { it.pluginId == idB })
        assertTrue(dstRepo.revocationStore().readDocument().revokedPlugins.containsKey(idB))
        assertEquals(true, dstSettings.getBoolean(idA, "plg.$idA.clean", false))
        assertEquals("", dstSettings.getString(idA, "plg.$idA.secret", ""))

        assertTrue(dstRepo.authorizeAndEnable(idA, HOST_VERSION).isSuccess)
        PluginBackupManager.restoreBackupArchive(bakFile, dstRepo, dstSettings, HOST_VERSION).getOrThrow()
        assertFalse(dstRepo.exportIndexDocument().entries.single { it.pluginId == idA }.enabled)

        // 4. Attempting to restore an older backup onto a repo with newer version v5 is blocked as DOWNGRADE_REJECTED
        val newerRepo = PluginRepository(
            rootDir = tempFolder.newFolder("newer-repo"),
            signerRegistry = registry,
            enforcePosixPermissions = false
        )
        val v5Alpha = buildDeclarativeSignedBilp(
            pluginId = idA,
            versionCode = 5,
            signer = signerA.signer,
            privateKey = signerA.privateKey,
            permissions = setOf(PluginPermission.L1_CONTENT_FILTER),
            schema = schemaA
        )
        assertTrue(newerRepo.installWithPolicy(v5Alpha, HOST_VERSION).isSuccess)
        val downgradeReport = PluginBackupManager.restoreBackupArchive(
            archiveFile = bakFile,
            repo = newerRepo,
            settingsStore = PluginSettingsStore(InMemoryPluginPreferenceBackend()),
            hostVersionCode = HOST_VERSION
        ).getOrThrow()
        val downA = downgradeReport.items.first { it.pluginId == idA }
        assertEquals(BackupRestorePluginStatus.BLOCKED, downA.status)
        assertEquals(PluginInstallRejectReason.DOWNGRADE_REJECTED, downA.rejectReason)
        assertEquals(5, newerRepo.exportIndexDocument().entries.first { it.pluginId == idA }.versionCode)
    }

    @Test
    fun pendingJournalRecoveryReplaysCommittedGrantRotationAndMinSafeVersion() {
        val root = tempFolder.newFolder("wave8_journal_replay")
        val oldSigner = createEcdsaSigner("w8-j-old")
        val newSigner = createEcdsaSigner("w8-j-new")
        val registry = TrustedSignerRegistry(listOf(oldSigner.signer, newSigner.signer))
        val repo = PluginRepository(
            rootDir = root,
            signerRegistry = registry,
            enforcePosixPermissions = false
        )
        val pluginId = "com.bilab.wave8.journal"
        val v1Bytes = buildDeclarativeSignedBilp(
            pluginId = pluginId,
            versionCode = 1,
            signer = oldSigner.signer,
            privateKey = oldSigner.privateKey,
            permissions = setOf(PluginPermission.L1_CONTENT_FILTER)
        )
        val v1Out = repo.install(v1Bytes, HOST_VERSION, enableOnInstall = true).getOrThrow()
        assertEquals(oldSigner.signer.publicKeySha256, repo.grantStore().grantFor(pluginId)?.verifiedSignerSha256)

        val v2Bytes = buildDeclarativeSignedBilp(
            pluginId = pluginId,
            versionCode = 2,
            signer = newSigner.signer,
            privateKey = newSigner.privateKey,
            permissions = setOf(PluginPermission.L1_CONTENT_FILTER)
        )
        val v2Sha = sha256Hex(v2Bytes)
        val committedFile = java.io.File(root, "store/packages/$pluginId/2-$v2Sha.bilp").apply {
            parentFile?.mkdirs()
            writeBytes(v2Bytes)
        }
        val v2Entry = com.Bilibili_Innocent_Lab.xposedmodule.plugin.container.PluginIndexEntry(
            pluginId = pluginId,
            versionCode = 2,
            versionName = "2.0.0",
            tier = PluginTier.DECLARATIVE_BUNDLE,
            enabled = true,
            packageSha256 = v2Sha,
            publicKeySha256 = newSigner.signer.publicKeySha256,
            permissions = setOf(PluginPermission.L1_CONTENT_FILTER)
        )
        java.io.File(root, "store/plugin_index.json").writeText(
            com.Bilibili_Innocent_Lab.xposedmodule.plugin.container.PluginIndexCodec.encodeJson(
                com.Bilibili_Innocent_Lab.xposedmodule.plugin.container.PluginIndexDocument(
                    revision = 2L,
                    entries = listOf(v2Entry)
                )
            ),
            Charsets.UTF_8
        )
        val genStore = com.Bilibili_Innocent_Lab.xposedmodule.plugin.container.PluginGenerationStore(
            rootDir = root,
            enforcePosixPermissions = false
        )
        genStore.writeJournal(
            com.Bilibili_Innocent_Lab.xposedmodule.plugin.state.PluginActivationJournalEntry(
                transactionId = "tx-replay-rotation",
                pluginId = pluginId,
                action = PluginInstallAction.UPGRADED,
                status = com.Bilibili_Innocent_Lab.xposedmodule.plugin.state.PluginActivationJournalStatus.PREPARED,
                previousActiveGeneration = 1L,
                previousPackageSha256 = v1Out.packageSha256,
                targetGeneration = 2L,
                targetVersionCode = 2,
                targetPackageSha256 = v2Sha,
                targetEnabled = true,
                targetRelativePackagePath = "$pluginId/2-$v2Sha.bilp",
                createdAtMs = 9999L,
                grantAdded = true,
                rotationPredecessor = oldSigner.signer.publicKeySha256,
                minimumSafeVersion = 3
            )
        )

        repo.recoverPendingTransactions()

        assertTrue(committedFile.isFile)
        assertNull(genStore.readJournalStrict())
        assertEquals(2, repo.exportGenerationsDocument().slots.getValue(pluginId).active?.versionCode)
        assertEquals(newSigner.signer.publicKeySha256, repo.grantStore().grantFor(pluginId)?.verifiedSignerSha256)
        val floor = repo.revocationStore().readDocument().versionFloors[pluginId]
        assertNotNull(floor)
        assertEquals(3, floor!!.minAcceptedVersionCode)
    }

    @Test
    fun needsAuthorizationToEnableAndAuthorizeAndEnableDigestGuard() {
        val root = tempFolder.newFolder("wave8_auth_guard")
        val signer = createEcdsaSigner("w8-auth")
        val repo = PluginRepository(
            rootDir = root,
            signerRegistry = TrustedSignerRegistry(listOf(signer.signer)),
            enforcePosixPermissions = false
        )
        val pluginId = "com.bilab.wave8.auth"
        val pkgBytes = buildDeclarativeSignedBilp(
            pluginId = pluginId,
            versionCode = 1,
            signer = signer.signer,
            privateKey = signer.privateKey,
            permissions = setOf(PluginPermission.L1_CONTENT_FILTER)
        )
        val outcome = repo.install(pkgBytes, HOST_VERSION, enableOnInstall = false).getOrThrow()

        assertTrue(repo.needsAuthorizationToEnable(pluginId))
        assertTrue(repo.authorizeAndEnable(pluginId, HOST_VERSION, expectedPackageSha256 = "0".repeat(64)).isFailure)
        assertTrue(repo.needsAuthorizationToEnable(pluginId))

        val authorized = repo.authorizeAndEnable(
            pluginId = pluginId,
            hostVersionCode = HOST_VERSION,
            expectedPackageSha256 = outcome.packageSha256
        )
        assertTrue(authorized.isSuccess)
        assertEquals(false, repo.needsAuthorizationToEnable(pluginId))
        assertEquals(true, repo.exportIndexDocument().entries.first { it.pluginId == pluginId }.enabled)
    }

    @Test
    fun backupExportSkipsIncompatiblePluginSchemaWithoutFailingHealthyPlugins() {
        val root = tempFolder.newFolder("wave8_backup_partial_schema")
        val signer = createEcdsaSigner("w8-bak-partial")
        val repo = PluginRepository(
            rootDir = root,
            signerRegistry = TrustedSignerRegistry(listOf(signer.signer)),
            enforcePosixPermissions = false
        )
        val healthyId = "com.bilab.wave8.healthy"
        val oldId = "com.bilab.wave8.oldhost"
        val schemaHealthy = PluginSettingSchema(
            pluginId = healthyId,
            fields = listOf(PluginSettingField.BoolField("plg.$healthyId.flag", "Flag", false))
        )
        val healthyBytes = buildDeclarativeSignedBilp(
            pluginId = healthyId,
            versionCode = 1,
            signer = signer.signer,
            privateKey = signer.privateKey,
            permissions = setOf(PluginPermission.L0_DATA_ONLY),
            schema = schemaHealthy
        )
        repo.install(healthyBytes, HOST_VERSION, enableOnInstall = true).getOrThrow()

        val oldSchemaJson = JSONObject()
            .put("pluginId", oldId)
            .put("schemaVersion", 1)
            .put(
                "fields",
                JSONArray().put(
                    JSONObject()
                        .put("key", "plg.$oldId.legacy_flag")
                        .put("type", "bool")
                        .put("title", "Legacy")
                        .put("defaultValue", false)
                )
            )
            .toString()
        val oldManifest = JSONObject()
            .put("id", oldId)
            .put("versionCode", 1)
            .put("versionName", "1.0.0")
            .put("displayName", "Old MaxHost Plugin")
            .put("tier", PluginTier.DECLARATIVE_BUNDLE.name)
            .put("minApiLevel", 1)
            .put("maxApiLevel", 2)
            .put("minHostVersionCode", 9_000_000L)
            .put("maxHostVersionCode", HOST_VERSION - 1L)
            .put("permissions", JSONArray(listOf(PluginPermission.L0_DATA_ONLY.name)))
            .put("publicKeySha256", signer.signer.publicKeySha256)
        val oldUnsigned = linkedMapOf(
            com.Bilibili_Innocent_Lab.xposedmodule.plugin.container.BilpPackageVerifier.ENTRY_MANIFEST to
                oldManifest.toString().toByteArray(Charsets.UTF_8),
            com.Bilibili_Innocent_Lab.xposedmodule.plugin.container.BilpPackageVerifier.ENTRY_SETTINGS_SCHEMA to
                oldSchemaJson.toByteArray(Charsets.UTF_8)
        )
        val oldDigest = com.Bilibili_Innocent_Lab.xposedmodule.plugin.container.BilpPackageVerifier.computeSignableDigest(oldUnsigned)
        val oldSig = com.Bilibili_Innocent_Lab.xposedmodule.plugin.container.PluginSignatureVerifier.signPayloadSha256(
            payloadSha256 = oldDigest,
            keyId = signer.signer.keyId,
            algorithm = signer.signer.algorithm,
            privateKey = signer.privateKey,
            publicKeySha256 = signer.signer.publicKeySha256
        ).toByteArray(Charsets.UTF_8)
        val oldBytes = TestZipBuilder.buildZipBytes(
            LinkedHashMap(oldUnsigned).apply {
                put(com.Bilibili_Innocent_Lab.xposedmodule.plugin.container.BilpPackageVerifier.ENTRY_SIGNATURE, oldSig)
            }
        )
        repo.install(oldBytes, HOST_VERSION - 1L, enableOnInstall = true).getOrThrow()
        val store = PluginSettingsStore(
            InMemoryPluginPreferenceBackend(
                mapOf(
                    "plg.$healthyId.flag" to true,
                    "plg.$oldId.legacy_flag" to true
                )
            )
        )

        val bakFile = tempFolder.newFile("partial-schema-backup.bilbak")
        val exportResult = PluginBackupManager.exportBackupArchive(
            repo = repo,
            settingsStore = store,
            destFile = bakFile,
            hostVersionCode = HOST_VERSION
        )
        assertTrue(exportResult.isSuccess)
        val zipEntries = java.util.zip.ZipFile(bakFile).use { zip ->
            zip.entries().asSequence().map { it.name }.toSet()
        }
        assertTrue("Healthy plugin settings must still be backed up", "settings/$healthyId.json" in zipEntries)
        assertEquals(
            "Incompatible plugin schema must be skipped rather than aborting backup",
            false,
            "settings/$oldId.json" in zipEntries
        )
    }

    @Test
    fun restoreRawSnapshotRejectsUnverifiedChildPrefixKeysAndLegacyMigrationSkipsMalformedKeys() {
        val pluginId = "com.bilab"
        val rawSchemaFilterKey = "plg.$pluginId.filter.enabled"
        val expectedFilterKey = com.bilab.core.settings.PluginSettingKeySpace.keyFor(pluginId, "filter.enabled")
        val schema = PluginSettingSchema(
            pluginId = pluginId,
            fields = listOf(PluginSettingField.BoolField(rawSchemaFilterKey, "Filter", false))
        )
        val store = PluginSettingsStore(InMemoryPluginPreferenceBackend())
        val crafted = com.Bilibili_Innocent_Lab.xposedmodule.plugin.settings.PluginSettingsRawSnapshot(
            pluginId = pluginId,
            entries = mapOf(
                rawSchemaFilterKey to true,
                "plg.$pluginId.sub.secret" to "spoofed",
                "com.bilab.child.foreign" to "foreign"
            )
        )
        val report = store.restoreRawSnapshot(pluginId, crafted, schema)
        assertTrue(expectedFilterKey in report.restoredKeys)
        assertTrue("plg.$pluginId.sub.secret" in report.rejectedForeignKeys)
        assertTrue("com.bilab.child.foreign" in report.rejectedForeignKeys)
        assertEquals(true, store.getBoolean(pluginId, expectedFilterKey, false))

        val bools = LinkedHashMap<String, Boolean>()
        val ints = LinkedHashMap<String, Int>()
        val strings = LinkedHashMap<String, String>()
        val existingAlphaKey = com.bilab.core.settings.PluginSettingKeySpace.keyFor("com.bilab", "already")
        com.Bilibili_Innocent_Lab.xposedmodule.plugin.settings.migrateLegacyPluginSettingsEntries(
            legacyEntries = linkedMapOf(
                "plg.com.bilab.alpha.enabled" to true,
                "plg.com.bilab.already" to false,
                "plg.com.bilab.sub.ambiguous" to 42,
                "plg.com.bilab.bad key with spaces" to "bad",
                "plg.com.bilab.gamma" to "ok"
            ),
            owners = listOf("com.bilab", "com.bilab.sub"),
            existingKeys = setOf(existingAlphaKey),
            putBoolean = { k, v -> bools[k] = v },
            putInt = { k, v -> ints[k] = v },
            putString = { k, v -> strings[k] = v }
        )
        assertEquals(
            mapOf(com.bilab.core.settings.PluginSettingKeySpace.keyFor("com.bilab", "alpha.enabled") to true),
            bools
        )
        assertTrue("Ambiguous child-prefix legacy setting must be skipped", ints.isEmpty())
        assertEquals(
            mapOf(com.bilab.core.settings.PluginSettingKeySpace.keyFor("com.bilab", "gamma") to "ok"),
            strings
        )
    }

    @Test
    fun `plugin settings schema alias collision is rejected fail-closed before export or restore`() {
        val pluginId = "com.bilab.alias.secret"
        val dotSecret = PluginSettingField.TextField(
            key = "plg.$pluginId.api.token",
            title = "Secret",
            defaultValue = "secret-val",
            exportPolicy = PluginSettingExportPolicy.EXPORT_NEVER
        )
        val percentAlias = PluginSettingField.TextField(
            key = "plg.$pluginId.api%token",
            title = "Alias",
            defaultValue = "alias-val",
            exportPolicy = PluginSettingExportPolicy.EXPORTABLE
        )

        val store = PluginSettingsStore()
        for (fields in listOf(listOf(dotSecret, percentAlias), listOf(percentAlias, dotSecret))) {
            val badSchema = PluginSettingSchema(pluginId = pluginId, fields = fields)
            assertTrue(badSchema.validate().isNotEmpty())
            assertThrows(IllegalArgumentException::class.java) { store.registerSchema(badSchema) }
            assertThrows(IllegalArgumentException::class.java) { store.exportRawSnapshot(pluginId, badSchema) }
        }
    }

    private fun buildDeclarativeSignedBilp(
        pluginId: String,
        versionCode: Int,
        signer: TrustedSigner,
        privateKey: PrivateKey,
        permissions: Set<PluginPermission>,
        schema: PluginSettingSchema? = null,
        extraEntries: Map<String, ByteArray> = emptyMap()
    ): ByteArray {
        val manifestObj = JSONObject()
            .put("id", pluginId)
            .put("versionCode", versionCode)
            .put("versionName", "$versionCode.0.0")
            .put("displayName", "Wave8 $pluginId")
            .put("tier", PluginTier.DECLARATIVE_BUNDLE.name)
            .put("minApiLevel", 1)
            .put("maxApiLevel", 1)
            .put("minHostVersionCode", 9000000L)
            .put("maxHostVersionCode", 9999999L)
            .put("permissions", JSONArray(permissions.map { it.name }))
            .put("publicKeySha256", signer.publicKeySha256)

        val unsigned = LinkedHashMap<String, ByteArray>().apply {
            put(BilpPackageVerifier.ENTRY_MANIFEST, manifestObj.toString().toByteArray(Charsets.UTF_8))
            if (schema != null) {
                val arr = JSONArray()
                for (f in schema.fields) {
                    val obj = JSONObject()
                        .put("key", f.key)
                        .put("title", f.title)
                        .put("exportPolicy", f.exportPolicy.name)
                    when (f) {
                        is PluginSettingField.BoolField -> obj.put("type", "bool").put("defaultValue", f.defaultValue)
                        is PluginSettingField.IntField -> obj.put("type", "int").put("defaultValue", f.defaultValue)
                            .put("min", f.min).put("max", f.max)
                        is PluginSettingField.TextField -> obj.put("type", "text").put("defaultValue", f.defaultValue)
                        is PluginSettingField.EnumField -> obj.put("type", "enum").put("options", JSONArray(f.options))
                            .put("defaultValue", f.defaultValue)
                    }
                    arr.put(obj)
                }
                val schemaJson = JSONObject()
                    .put("pluginId", schema.pluginId)
                    .put("schemaVersion", schema.schemaVersion)
                    .put("fields", arr)
                    .toString()
                put(BilpPackageVerifier.ENTRY_SETTINGS_SCHEMA, schemaJson.toByteArray(Charsets.UTF_8))
            }
            for ((k, v) in extraEntries) {
                put(k, v)
            }
        }
        val signableDigest = BilpPackageVerifier.computeSignableDigest(unsigned)
        val sigJson = PluginSignatureVerifier.signPayloadSha256(
            payloadSha256 = signableDigest,
            keyId = signer.keyId,
            algorithm = signer.algorithm,
            privateKey = privateKey,
            publicKeySha256 = signer.publicKeySha256
        ).toByteArray(Charsets.UTF_8)
        return TestZipBuilder.buildZipBytes(
            LinkedHashMap(unsigned).apply { put(BilpPackageVerifier.ENTRY_SIGNATURE, sigJson) }
        )
    }

    private data class SignerFixture(val signer: TrustedSigner, val privateKey: PrivateKey)

    private fun createEcdsaSigner(keyId: String): SignerFixture {
        val kpg = KeyPairGenerator.getInstance("EC")
        kpg.initialize(ECGenParameterSpec("secp256r1"))
        val kp = kpg.generateKeyPair()
        val pubEncoded = kp.public.encoded
        return SignerFixture(
            signer = TrustedSigner(
                keyId = keyId,
                algorithm = TrustedSignerRegistry.ALGORITHM_ECDSA_SHA256,
                publicKeyBase64 = Base64.getEncoder().encodeToString(pubEncoded),
                publicKeySha256 = PluginSignatureVerifier.computePublicKeySha256(pubEncoded)
            ),
            privateKey = kp.private
        )
    }

    private fun createEd25519Signer(keyId: String): SignerFixture {
        val kpg = KeyPairGenerator.getInstance("Ed25519")
        val kp = kpg.generateKeyPair()
        val pubEncoded = kp.public.encoded
        return SignerFixture(
            signer = TrustedSigner(
                keyId = keyId,
                algorithm = TrustedSignerRegistry.ALGORITHM_ED25519,
                publicKeyBase64 = Base64.getEncoder().encodeToString(pubEncoded),
                publicKeySha256 = PluginSignatureVerifier.computePublicKeySha256(pubEncoded)
            ),
            privateKey = kp.private
        )
    }

    private fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256")
            .digest(bytes)
            .joinToString("") { "%02x".format(Locale.ROOT, it) }

    companion object {
        private const val HOST_VERSION = 9_210_000L
    }
}

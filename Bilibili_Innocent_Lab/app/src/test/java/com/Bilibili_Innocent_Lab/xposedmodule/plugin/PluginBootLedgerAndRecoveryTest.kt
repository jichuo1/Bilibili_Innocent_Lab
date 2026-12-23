// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.plugin

import com.Bilibili_Innocent_Lab.xposedmodule.plugin.container.BilpPackageVerifier
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.container.PluginIndexCodec
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.container.PluginIndexDocument
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.container.PluginIndexEntry
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.container.PluginRepository
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.sandbox.FileBootLedgerStore
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.sandbox.PluginBootLedger
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.sandbox.TierCPluginRuntime
import com.bilab.plugin.api.model.PluginPermission
import com.bilab.plugin.api.model.PluginQuarantineReason
import com.bilab.plugin.api.model.PluginTier
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.File
import java.lang.reflect.InvocationTargetException
import java.nio.file.Files
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class PluginBootLedgerAndRecoveryTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun bootCrashLoopAutoRecoversAcrossModuleUpgradeAndQuarantinesAgainOnRepeatFailure() {
        val dir = tempFolder.newFolder("ledger-upgrade")
        val ledgerFile = File(dir, "boot_ledger.json")
        // Simulate legacy ledger file written without module_version_code or quarantine_reset_epoch.
        val sha = "a".repeat(64)
        val pluginId = "com.bilab.plugin.frame.rife"
        ledgerFile.writeText(
            """{"schema_version":1,"entries":[{"plugin_id":"$pluginId","version_code":1,"consecutive_failures":2,"quarantine_reason":"BOOT_CRASH_LOOP","package_sha256":"$sha"}]}""",
            Charsets.UTF_8
        )

        val store = FileBootLedgerStore(ledgerFile, enforcePermissions = false)
        val ledger = PluginBootLedger(store, maxFailures = 2)
        val legacyLoaded = store.loadAll().getValue(pluginId)
        assertNull(legacyLoaded.moduleVersionCode)
        assertEquals(0L, legacyLoaded.quarantineResetEpoch)

        // With null moduleVersionCode (old behavior), legacy quarantine still blocks.
        assertTrue(ledger.isQuarantinedForArtifact(pluginId, 1, sha))

        // Upgrading to module versionCode 24 gives BOOT_CRASH_LOOP an automatic clean retry.
        assertFalse(ledger.isQuarantinedForArtifact(pluginId, 1, sha, moduleVersionCode = 24L))
        assertTrue(ledger.recordAttempt(pluginId, 1, sha, moduleVersionCode = 24L))
        assertEquals(1, ledger.consecutiveFailureCount(pluginId))
        assertEquals(24L, store.loadAll().getValue(pluginId).moduleVersionCode)

        // If version 24 fails twice, it re-quarantines and stays blocked on subsequent version 24 boots.
        ledger.markFailed(pluginId, 1, sha, moduleVersionCode = 24L)
        assertNull(ledger.quarantineReason(pluginId))
        assertTrue(ledger.recordAttempt(pluginId, 1, sha, moduleVersionCode = 24L))
        ledger.markFailed(pluginId, 1, sha, moduleVersionCode = 24L)
        assertEquals(PluginQuarantineReason.BOOT_CRASH_LOOP, ledger.quarantineReason(pluginId))
        assertTrue(ledger.isQuarantinedForArtifact(pluginId, 1, sha, moduleVersionCode = 24L))
        assertFalse(ledger.recordAttempt(pluginId, 1, sha, moduleVersionCode = 24L))

        // Upgrading again to module versionCode 25 allows recovery and succeeds cleanly.
        assertFalse(ledger.isQuarantinedForArtifact(pluginId, 1, sha, moduleVersionCode = 25L))
        assertTrue(ledger.recordAttempt(pluginId, 1, sha, moduleVersionCode = 25L))
        ledger.markSucceeded(pluginId, 1, sha, moduleVersionCode = 25L)
        assertEquals(0, ledger.consecutiveFailureCount(pluginId))
        assertNull(ledger.quarantineReason(pluginId))
        assertEquals(25L, store.loadAll().getValue(pluginId).moduleVersionCode)
    }

    @Test
    fun bootCrashLoopRecoversOnQuarantineResetEpochWhileSecurityQuarantinesNeverRecover() {
        val dir = tempFolder.newFolder("ledger-reset-epoch")
        val ledgerFile = File(dir, "boot_ledger.json")
        val ledger = PluginBootLedger(FileBootLedgerStore(ledgerFile, enforcePermissions = false), maxFailures = 2)
        val pluginId = "com.bilab.plugin.audio.ort"
        val sha = "b".repeat(64)

        assertTrue(ledger.recordAttempt(pluginId, 1, sha, moduleVersionCode = 24L, quarantineResetEpoch = 0L))
        ledger.markFailed(pluginId, 1, sha, moduleVersionCode = 24L, quarantineResetEpoch = 0L)
        assertTrue(ledger.recordAttempt(pluginId, 1, sha, moduleVersionCode = 24L, quarantineResetEpoch = 0L))
        ledger.markFailed(pluginId, 1, sha, moduleVersionCode = 24L, quarantineResetEpoch = 0L)
        assertEquals(PluginQuarantineReason.BOOT_CRASH_LOOP, ledger.quarantineReason(pluginId))

        // Same epoch stays quarantined; advancing reset epoch to 1 clears quarantine and persists epoch.
        assertTrue(ledger.isQuarantinedForArtifact(pluginId, 1, sha, moduleVersionCode = 24L, quarantineResetEpoch = 0L))
        assertFalse(ledger.isQuarantinedForArtifact(pluginId, 1, sha, moduleVersionCode = 24L, quarantineResetEpoch = 1L))
        assertTrue(ledger.recordAttempt(pluginId, 1, sha, moduleVersionCode = 24L, quarantineResetEpoch = 1L))
        ledger.markSucceeded(pluginId, 1, sha, moduleVersionCode = 24L, quarantineResetEpoch = 1L)
        assertNull(ledger.quarantineReason(pluginId))

        val reloadedStore = FileBootLedgerStore(ledgerFile, enforcePermissions = false)
        assertEquals(1L, reloadedStore.loadAll().getValue(pluginId).quarantineResetEpoch)

        // Fault quarantine recorded during active lifetime preserves moduleVersionCode & resetEpoch,
        // so only an upgrade / higher reset epoch clears it.
        ledger.quarantine(pluginId, PluginQuarantineReason.CALLBACK_FAULT_STORM)
        assertTrue(ledger.isQuarantinedForArtifact(pluginId, 1, sha, moduleVersionCode = 24L, quarantineResetEpoch = 1L))
        assertFalse(ledger.isQuarantinedForArtifact(pluginId, 1, sha, moduleVersionCode = 24L, quarantineResetEpoch = 2L))

        // Security quarantines must NEVER clear across module upgrades, reset epochs, or artifact bumps.
        for (securityReason in listOf(
            PluginQuarantineReason.SIGNATURE_MISMATCH,
            PluginQuarantineReason.PERMISSION_DENIED
        )) {
            ledger.quarantine(pluginId, securityReason)
            assertTrue(ledger.isQuarantinedForArtifact(pluginId, 99, "c".repeat(64), moduleVersionCode = 999L, quarantineResetEpoch = 99L))
            assertFalse(ledger.recordAttempt(pluginId, 99, "c".repeat(64), moduleVersionCode = 999L, quarantineResetEpoch = 99L))
        }
    }

    @Test
    fun ledgerFileNameForProcessIsolatesSubprocessesAndFileLockRejectsSymlink() {
        assertEquals("boot_ledger.json", PluginBootLedger.ledgerFileNameForProcess("tv.danmaku.bili"))
        assertEquals("boot_ledger.json", PluginBootLedger.ledgerFileNameForProcess(""))
        assertEquals("boot_ledger.ijkservice.json", PluginBootLedger.ledgerFileNameForProcess("tv.danmaku.bili:ijkservice"))
        assertEquals("boot_ledger.download.json", PluginBootLedger.ledgerFileNameForProcess("tv.danmaku.bili:download"))

        val dir = tempFolder.newFolder("ledger-symlink-lock")
        val ledgerFile = File(dir, "boot_ledger.ijkservice.json")
        val target = File(dir, "target.txt").apply { writeText("ok", Charsets.UTF_8) }
        val lockLink = File(dir, "boot_ledger.ijkservice.json.lock")
        val created = runCatching {
            Files.createSymbolicLink(lockLink.toPath(), target.toPath())
            true
        }.getOrDefault(false)
        if (created) {
            val ledger = PluginBootLedger(FileBootLedgerStore(ledgerFile, enforcePermissions = false))
            assertThrows(SecurityException::class.java) {
                ledger.recordAttempt("com.bilab.plugin.frame.rife", 1, "a".repeat(64), moduleVersionCode = 24L)
            }
        }
    }

    @Test
    fun pluginIndexCodecPreservesLegacyCanonicalDigestAtZeroEpochAndProtectsPositiveResetEpoch() {
        val baseEntry = PluginIndexEntry(
            pluginId = "com.bilab.plugin.frame.rife",
            versionCode = 1,
            versionName = "1.0.0",
            tier = PluginTier.SIGNED_CODE,
            enabled = true,
            packageSha256 = "e".repeat(64),
            publicKeySha256 = "f".repeat(64),
            permissions = setOf(PluginPermission.L2_ADAPT_AND_HOOK, PluginPermission.L3_NATIVE_OR_PRIVILEGED),
            quarantineResetEpoch = 0L
        )
        val docZero = PluginIndexDocument(revision = 5L, entries = listOf(baseEntry))
        val encodedZero = PluginIndexCodec.encodeJson(docZero)
        assertFalse(encodedZero.contains("quarantineResetEpoch"))

        val expectedLegacyDigest = computeLegacyCanonicalDigest(docZero)
        assertEquals(expectedLegacyDigest, PluginIndexCodec.canonicalDigest(docZero))
        assertTrue(PluginIndexCodec.verifyIndexDigest(encodedZero, expectedLegacyDigest))

        val docBumped = PluginIndexDocument(revision = 5L, entries = listOf(baseEntry.copy(quarantineResetEpoch = 1L)))
        val encodedBumped = PluginIndexCodec.encodeJson(docBumped)
        assertTrue(encodedBumped.contains("\"quarantineResetEpoch\":1"))
        val decodedBumped = PluginIndexCodec.decodeJson(encodedBumped)!!
        assertEquals(1L, decodedBumped.entries.single().quarantineResetEpoch)

        val bumpedDigest = PluginIndexCodec.canonicalDigest(docBumped)
        assertFalse(bumpedDigest == expectedLegacyDigest)
        assertTrue(PluginIndexCodec.verifyIndexDigest(encodedBumped, bumpedDigest))
        assertFalse(PluginIndexCodec.verifyIndexDigest(encodedBumped, expectedLegacyDigest))
    }

    @Test
    fun repositoryClearFaultQuarantineAdvancesResetEpochForRepoAndHostOnlyQuarantine() {
        val repoRoot = tempFolder.newFolder("repo-reset-epoch")
        val repo = PluginRepository(repoRoot, enforcePosixPermissions = false)
        val pluginId = "com.example.recovery.decl"
        val bilp = buildDeclarativeBilp(pluginId, versionCode = 1)
        repo.installWithPolicy(bilp, HOST_VERSION).getOrThrow()

        assertEquals(0L, repo.exportIndexDocument().entries.single().quarantineResetEpoch)

        // Host-only BOOT_CRASH_LOOP (repo quarantineReason == null) still increments reset epoch.
        val clearedHostOnly = repo.clearFaultQuarantine(pluginId, HOST_VERSION).getOrThrow()
        assertEquals(1L, clearedHostOnly.quarantineResetEpoch)
        assertNull(clearedHostOnly.quarantineReason)
        assertTrue(clearedHostOnly.enabled)

        // Repo-level fault quarantine also increments reset epoch on clear.
        assertTrue(repo.markQuarantined(pluginId, PluginQuarantineReason.BOOT_CRASH_LOOP))
        val clearedRepo = repo.clearFaultQuarantine(pluginId, HOST_VERSION).getOrThrow()
        assertEquals(2L, clearedRepo.quarantineResetEpoch)
        assertNull(clearedRepo.quarantineReason)
        assertTrue(clearedRepo.enabled)
    }

    @Test
    fun tierCFormatThrowableSummaryUnwrapsCausesWithoutLeakingMessages() {
        val wrapped = InvocationTargetException(NoClassDefFoundError("secret/internal/path"))
        val summary = TierCPluginRuntime.formatThrowableSummary(wrapped)
        assertEquals("InvocationTargetException->NoClassDefFoundError", summary)
        assertFalse(summary.contains("secret"))
        assertFalse(summary.contains("/"))

        val deep = IllegalStateException(
            "outer-secret",
            InvocationTargetException(NoSuchMethodError("inner-secret"))
        )
        assertEquals("IllegalStateException->InvocationTargetException->NoSuchMethodError", TierCPluginRuntime.formatThrowableSummary(deep))
    }

    private fun computeLegacyCanonicalDigest(doc: PluginIndexDocument): String {
        val sorted = doc.entries.sortedBy { it.pluginId }
        val baos = ByteArrayOutputStream()
        DataOutputStream(baos).use { out ->
            out.writeInt(doc.schemaVersion)
            out.writeLong(doc.revision)
            out.writeInt(sorted.size)
            for (entry in sorted) {
                fun writeStr(s: String) {
                    val b = s.toByteArray(Charsets.UTF_8)
                    out.writeInt(b.size)
                    out.write(b)
                }
                writeStr(entry.pluginId)
                out.writeInt(entry.versionCode)
                writeStr(entry.versionName)
                writeStr(entry.tier.name)
                out.writeBoolean(entry.enabled)
                writeStr(entry.packageSha256)
                if (entry.publicKeySha256 == null) out.writeBoolean(false) else {
                    out.writeBoolean(true)
                    writeStr(entry.publicKeySha256)
                }
                val perms = entry.permissions.map { it.name }.sorted()
                out.writeInt(perms.size)
                for (p in perms) writeStr(p)
                if (entry.quarantineReason == null) out.writeBoolean(false) else {
                    out.writeBoolean(true)
                    writeStr(entry.quarantineReason.name)
                }
            }
        }
        return MessageDigest.getInstance("SHA-256").digest(baos.toByteArray())
            .joinToString("") { "%02x".format(it.toInt() and 0xFF) }
    }

    private fun buildDeclarativeBilp(pluginId: String, versionCode: Int): ByteArray {
        val manifest = """
            {
              "id": "$pluginId",
              "versionCode": $versionCode,
              "versionName": "$versionCode.0.0",
              "displayName": "Recovery Test Plugin",
              "tier": "DECLARATIVE_BUNDLE",
              "minApiLevel": 1,
              "maxApiLevel": 1,
              "minHostVersionCode": 9000000,
              "maxHostVersionCode": 9999999,
              "permissions": ["L1_CONTENT_FILTER"]
            }
        """.trimIndent().toByteArray(Charsets.UTF_8)
        val baos = ByteArrayOutputStream()
        ZipOutputStream(baos).use { zos ->
            zos.putNextEntry(ZipEntry(BilpPackageVerifier.ENTRY_MANIFEST).apply { time = 0L })
            zos.write(manifest)
            zos.closeEntry()
        }
        return baos.toByteArray()
    }

    companion object {
        private const val HOST_VERSION = 9_210_000L
    }
}

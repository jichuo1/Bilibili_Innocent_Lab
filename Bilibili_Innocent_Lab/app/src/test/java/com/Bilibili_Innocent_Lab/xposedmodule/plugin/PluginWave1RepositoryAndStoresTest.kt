// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.Bilibili_Innocent_Lab.xposedmodule.plugin

import com.Bilibili_Innocent_Lab.xposedmodule.plugin.container.BilpPackageVerifier
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.container.BilpVerifyException
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.container.PluginGenerationStore
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.container.PluginIndexCodec
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.container.PluginIndexCorruptException
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.container.PluginIndexDocument
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.container.PluginIndexEntry
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.container.PluginInstallRejectedException
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.container.PluginRepository
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.container.PluginSignatureVerifier
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.container.TrustedSigner
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.container.TrustedSignerRegistry
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.runtime.PluginBootstrap
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.runtime.PluginBootstrapStatus
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.runtime.PluginPackageSource
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.runtime.TierBPluginRuntime
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.sandbox.FileBootLedgerStore
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.sandbox.PluginBootLedger
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.sandbox.TierCPluginRuntime
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.state.PluginActivationJournalEntry
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.state.PluginActivationJournalStatus
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.state.PluginGenerationState
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.state.PluginGrantStore
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.state.PluginInstallAction
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.state.PluginInstallOptions
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.state.PluginInstallPreviewCoordinator
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.state.PluginInstallRejectReason
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.state.PluginMaliciousEvidenceCode
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.state.PluginRevocationAction
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.state.PluginRevocationSource
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.state.PluginRevocationStore
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.state.PluginStoreCorruptException
import com.bilab.plugin.api.model.HostAppInfo
import com.bilab.plugin.api.model.HostThemeSnapshot
import com.bilab.plugin.api.model.PluginManifest
import com.bilab.plugin.api.model.PluginPermission
import com.bilab.plugin.api.model.PluginQuarantineReason
import com.bilab.plugin.api.model.PluginTier
import com.bilab.plugin.api.spi.BilPlugin
import com.bilab.plugin.api.spi.PluginHostContext
import com.bilab.plugin.api.spi.PluginSession
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.spec.ECGenParameterSpec
import java.util.Base64
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class PluginWave1RepositoryAndStoresTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun installOnlyCanBeEnabledAfterExplicitPackageBoundAuthorization() {
        val repo = PluginRepository(tempFolder.newFolder("install-only"), enforcePosixPermissions = false)
        val pluginId = "com.example.wave1.installonly"
        fun buildPackage(version: Int) = buildDeclarativeBilp(
            pluginId = pluginId,
            versionCode = version,
            displayName = "Install only",
            permissions = setOf(PluginPermission.L1_CONTENT_FILTER)
        )
        val installOnly = PluginInstallOptions(enableOnInstall = false)
        val firstPackage = buildPackage(1)
        val first = repo.installWithPolicy(firstPackage, HOST_VERSION, installOnly).getOrThrow()
        assertFalse(first.enabledAfterAction)
        assertNull(repo.exportIndexDocument().entries.single().quarantineReason)
        assertNull(repo.grantStore().grantFor(pluginId))
        assertEquals(
            PluginRepository.ToggleResult.AUTHORIZATION_REQUIRED,
            repo.setEnabledWithResult(pluginId, true, first.packageSha256)
        )
        assertNull(repo.verifiedPackageFile(pluginId))
        assertTrue(repo.authorizeAndEnable(
            pluginId, HOST_VERSION, expectedPackageSha256 = first.packageSha256
        ).getOrThrow().enabled)
        val reinstalled = repo.installWithPolicy(firstPackage, HOST_VERSION, installOnly).getOrThrow()
        assertEquals(PluginInstallAction.IDEMPOTENT_NOOP, reinstalled.action)
        assertFalse(reinstalled.enabledAfterAction)
        assertFalse(repo.exportIndexDocument().entries.single().enabled)
        assertTrue(repo.setEnabled(pluginId, true))

        val second = repo.installWithPolicy(buildPackage(2), HOST_VERSION, installOnly).getOrThrow()
        assertFalse(second.enabledAfterAction)
        assertEquals(
            PluginRepository.ToggleResult.REJECTED,
            repo.setEnabledWithResult(pluginId, true, first.packageSha256)
        )
        assertTrue(repo.authorizeAndEnable(
            pluginId, HOST_VERSION, expectedPackageSha256 = first.packageSha256
        ).isFailure)
        assertNull(repo.verifiedPackageFile(pluginId))
        assertTrue(repo.authorizeAndEnable(
            pluginId, HOST_VERSION, expectedPackageSha256 = second.packageSha256
        ).getOrThrow().enabled)
    }

    @Test
    fun faultRecoveryClearsQuarantineWithoutGrantingPermissionOrOverridingSecurity() {
        val repo = PluginRepository(tempFolder.newFolder("quarantine-grant"), enforcePosixPermissions = false)
        val pluginId = "com.example.wave1.quarantinegrant"
        val pack = buildDeclarativeBilp(
            pluginId = pluginId,
            versionCode = 1,
            displayName = "Quarantine grant",
            permissions = setOf(PluginPermission.L1_CONTENT_FILTER)
        )
        val installed = repo.installWithPolicy(
            pack, HOST_VERSION, PluginInstallOptions(enableOnInstall = false)
        ).getOrThrow()
        assertTrue(repo.markQuarantined(pluginId, PluginQuarantineReason.CALLBACK_FAULT_STORM))
        assertEquals(PluginRepository.ToggleResult.QUARANTINED, repo.setEnabledWithResult(pluginId, true))
        assertTrue(repo.clearFaultQuarantine(
            pluginId, HOST_VERSION, expectedPackageSha256 = "0".repeat(64)
        ).isFailure)
        val cleared = repo.clearFaultQuarantine(
            pluginId, HOST_VERSION, expectedPackageSha256 = installed.packageSha256
        ).getOrThrow()
        assertNull(cleared.quarantineReason)
        assertFalse(cleared.enabled)
        assertNull(repo.grantStore().grantFor(pluginId))
        assertEquals(PluginRepository.ToggleResult.AUTHORIZATION_REQUIRED, repo.setEnabledWithResult(pluginId, true))

        assertTrue(repo.markQuarantined(pluginId, PluginQuarantineReason.SIGNATURE_MISMATCH))
        assertTrue(repo.clearFaultQuarantine(pluginId, HOST_VERSION).isFailure)
        assertEquals(PluginQuarantineReason.SIGNATURE_MISMATCH, repo.exportIndexDocument().entries.single().quarantineReason)
    }

    @Test
    fun permissionCenterAuthorizesWithoutEnablingAndRevocationSurvivesReopenAndUpgrade() {
        val repoRoot = tempFolder.newFolder("permission-center")
        val repo = PluginRepository(repoRoot, enforcePosixPermissions = false)
        val pluginId = "com.example.wave1.permissioncenter"
        val declared = setOf(PluginPermission.L1_CONTENT_FILTER)
        val closure = setOf(PluginPermission.L0_DATA_ONLY, PluginPermission.L1_CONTENT_FILTER)
        fun buildPackage(version: Int) = buildDeclarativeBilp(pluginId, version, "Permission center", declared)

        val installOnly = PluginInstallOptions(enableOnInstall = false)
        val v1 = repo.installWithPolicy(buildPackage(1), HOST_VERSION, installOnly).getOrThrow()
        val current = repo.permissionStates().single()
        assertEquals(closure, current.requestedPermissions)
        assertTrue(current.grantedPermissions.isEmpty())
        assertTrue(current.canAuthorize)
        assertFalse(current.canRevoke)
        assertTrue(repo.authorizeInstalledPermissions(pluginId, HOST_VERSION, "0".repeat(64)).isFailure)
        assertNull(repo.grantStore().grantFor(pluginId))

        val revision = repo.exportIndexDocument().revision
        val authorized = repo.authorizeInstalledPermissions(pluginId, HOST_VERSION, v1.packageSha256).getOrThrow()
        assertFalse(authorized.enabled)
        assertEquals(revision, repo.exportIndexDocument().revision)
        assertEquals("", repo.currentRemoteDigest())
        val allowed = repo.permissionStates().single()
        assertEquals(closure, allowed.grantedPermissions)
        assertFalse(allowed.canAuthorize)
        assertTrue(allowed.canRevoke)
        assertTrue(repo.setEnabled(pluginId, true))
        assertNotNull(repo.verifiedPackageFile(pluginId))

        assertTrue(repo.revokeAuthorization(pluginId, "0".repeat(64)).isFailure)
        assertTrue(repo.exportIndexDocument().entries.single().enabled)
        assertFalse(repo.revokeAuthorization(pluginId, v1.packageSha256).getOrThrow().enabled)
        assertNull(repo.verifiedPackageFile(pluginId))
        assertNotNull(repo.installedPackageFile(pluginId))
        assertEquals("", repo.currentRemoteDigest())
        val reopened = PluginRepository(repoRoot, enforcePosixPermissions = false)
        assertNull(reopened.grantStore().grantFor(pluginId))
        assertTrue(reopened.permissionStates().single().canAuthorize)
        assertEquals(PluginRepository.ToggleResult.AUTHORIZATION_REQUIRED, reopened.setEnabledWithResult(pluginId, true))

        val nextPackage = buildPackage(2)
        val preview = PluginInstallPreviewCoordinator.inspectPackageBytes(nextPackage, HOST_VERSION, reopened).getOrThrow()
        assertEquals(closure, preview.permissionDiff?.addedPermissions)
        assertTrue(preview.permissionDiff?.requiresReauthorization == true)
        val v2 = reopened.installWithPolicy(nextPackage, HOST_VERSION, installOnly).getOrThrow()
        assertFalse(v2.enabledAfterAction)
        assertTrue(v2.requiresReauthorization)
        assertTrue(reopened.authorizeInstalledPermissions(pluginId, HOST_VERSION, v1.packageSha256).isFailure)
        assertTrue(reopened.revokeAuthorization(pluginId, v1.packageSha256).isFailure)
        assertTrue(reopened.permissionStates().single().grantedPermissions.isEmpty())
    }

    @Test
    fun permissionCenterRejectsAReviewWhenTheIndexMisstatesManifestPermissions() {
        val repoRoot = tempFolder.newFolder("permission-center-index")
        val repo = PluginRepository(repoRoot, enforcePosixPermissions = false)
        val pluginId = "com.example.wave1.permissioncenterindex"
        val pack = buildDeclarativeBilp(
            pluginId = pluginId,
            versionCode = 1,
            displayName = "Permission center index",
            permissions = setOf(PluginPermission.L1_CONTENT_FILTER)
        )
        val installed = repo.installWithPolicy(
            pack, HOST_VERSION, PluginInstallOptions(enableOnInstall = false)
        ).getOrThrow()
        val document = repo.exportIndexDocument()
        val understated = document.entries.single().copy(permissions = setOf(PluginPermission.L0_DATA_ONLY))
        File(repoRoot, "store/plugin_index.json").writeText(
            PluginIndexCodec.encodeJson(document.copy(entries = listOf(understated))),
            Charsets.UTF_8
        )
        val rejected = repo.authorizeInstalledPermissions(pluginId, HOST_VERSION, installed.packageSha256)
        assertEquals(PluginQuarantineReason.INVALID_PACKAGE, (rejected.exceptionOrNull() as BilpVerifyException).reason)
        assertNull(repo.grantStore().grantFor(pluginId))
        assertFalse(repo.exportIndexDocument().entries.single().enabled)
    }

    @Test
    fun corruptIndexAndStoresFailClosedAndPreserveExistingArtifacts() {
        val repoRoot = tempFolder.newFolder("corrupt-repo")
        val repo = PluginRepository(repoRoot, enforcePosixPermissions = false)
        val pkgId = "com.example.wave1.corrupt"
        val v1Bytes = buildDeclarativeBilp(pluginId = pkgId, versionCode = 1)
        val outcome = repo.installWithPolicy(v1Bytes, HOST_VERSION).getOrThrow()
        val existingPkg = repo.installedPackageFile(pkgId)
        assertNotNull(existingPkg)
        assertTrue(existingPkg!!.exists())

        val indexFile = File(repoRoot, "store/plugin_index.json")
        assertTrue(indexFile.exists())
        indexFile.writeText("{corrupt-json", Charsets.UTF_8)

        assertThrows(PluginIndexCorruptException::class.java) {
            repo.exportIndexDocument()
        }
        val upgradeRes = repo.installWithPolicy(
            buildDeclarativeBilp(pluginId = pkgId, versionCode = 2),
            HOST_VERSION
        )
        assertTrue(upgradeRes.isFailure)
        assertTrue(upgradeRes.exceptionOrNull() is PluginIndexCorruptException)
        assertThrows(PluginIndexCorruptException::class.java) {
            repo.setEnabled(pkgId, false)
        }
        assertThrows(PluginIndexCorruptException::class.java) {
            repo.uninstall(pkgId)
        }
        assertEquals("{corrupt-json", indexFile.readText(Charsets.UTF_8))
        assertTrue("Corrupt index must preserve immutable packages", existingPkg.exists())

        val storeRoot = tempFolder.newFolder("corrupt-substores")
        File(storeRoot, "store").mkdirs()
        File(storeRoot, "grants").mkdirs()
        File(storeRoot, "security").mkdirs()
        File(storeRoot, "store/plugin_generations.json").writeText("{bad", Charsets.UTF_8)
        File(storeRoot, "grants/plugin_grants.json").writeText("{bad", Charsets.UTF_8)
        File(storeRoot, "security/plugin_revocations.json").writeText("{bad", Charsets.UTF_8)
        File(storeRoot, "security/revocation_outbox.json").writeText("bad", Charsets.UTF_8)

        val genStore = PluginGenerationStore(storeRoot, enforcePosixPermissions = false)
        val grantStore = PluginGrantStore(storeRoot, enforcePosixPermissions = false)
        val revStore = PluginRevocationStore(storeRoot, enforcePosixPermissions = false)
        assertThrows(PluginStoreCorruptException::class.java) { genStore.readGenerationsStrict() }
        assertThrows(PluginStoreCorruptException::class.java) { grantStore.readDocument() }
        assertThrows(PluginStoreCorruptException::class.java) { revStore.readDocument() }
        assertThrows(PluginStoreCorruptException::class.java) { revStore.pendingOutbox() }
        assertNotNull(outcome.packageSha256)
    }

    @Test
    fun readInstalledPackageSnapshotReturnsAtomicSnapshotAndPropagatesCorruptOrIoErrors() {
        val repoRoot = tempFolder.newFolder("atomic-snapshot-repo")
        val repo = PluginRepository(repoRoot, enforcePosixPermissions = false)
        val pkgId = "com.example.wave1.snapshot"

        // 1. Confirmed absent plugin returns clean (null, null).
        val absent = repo.readInstalledPackageSnapshot(pkgId)
        assertNull(absent.entry)
        assertNull(absent.packageFile)

        // 2. Installed plugin returns matching entry + verified immutable package file.
        val v1Bytes = buildDeclarativeBilp(pluginId = pkgId, versionCode = 1)
        val installed = repo.installWithPolicy(v1Bytes, HOST_VERSION).getOrThrow()
        val present = repo.readInstalledPackageSnapshot(pkgId)
        assertEquals(pkgId, present.entry?.pluginId)
        assertEquals(installed.packageSha256, present.entry?.packageSha256)
        assertNotNull(present.packageFile)
        assertTrue(present.packageFile!!.isFile)

        // 3. Missing physical package file yields (entry, null) without throwing.
        val pkgFile = requireNotNull(present.packageFile)
        assertTrue(pkgFile.delete())
        val missingFile = repo.readInstalledPackageSnapshot(pkgId)
        assertEquals(pkgId, missingFile.entry?.pluginId)
        assertNull(missingFile.packageFile)

        // 4. Corrupt index must propagate PluginIndexCorruptException rather than masquerading as uninstalled.
        val indexFile = File(repoRoot, "store/plugin_index.json")
        indexFile.writeText("{corrupt-snapshot-index", Charsets.UTF_8)
        assertThrows(PluginIndexCorruptException::class.java) {
            repo.readInstalledPackageSnapshot(pkgId)
        }
    }

    @Test
    fun verifiedSignerPropagatedWhenOmittedFromManifestAndBootstrapRejectsMismatch() {
        val signerA = createEcdsaSigner("key-a")
        val signerB = createEcdsaSigner("key-b")
        val registry = TrustedSignerRegistry(listOf(signerA.signer, signerB.signer))

        val repoRoot = tempFolder.newFolder("signer-prop-repo")
        val repo = PluginRepository(repoRoot, signerRegistry = registry, enforcePosixPermissions = false)
        val pluginId = "com.example.wave1.signercheck"

        val signedWithoutManifestPub = buildSignedCodeBilp(
            pluginId = pluginId,
            versionCode = 1,
            entryClass = Wave1SampleTierCPlugin::class.java.name,
            signer = signerA.signer,
            privateKey = signerA.privateKey,
            permissions = setOf(PluginPermission.L1_CONTENT_FILTER),
            includePublicKeyInManifest = false
        )

        val outcome = repo.installWithPolicy(signedWithoutManifestPub, HOST_VERSION).getOrThrow()
        assertNull(outcome.manifest.publicKeySha256)
        assertEquals(signerA.signer.publicKeySha256.lowercase(Locale.ROOT), outcome.verifiedSignerSha256)

        val indexDoc = repo.exportIndexDocument()
        val entry = indexDoc.entries.single()
        assertEquals(signerA.signer.publicKeySha256.lowercase(Locale.ROOT), entry.publicKeySha256)

        val matchingBoot = runSignedBootstrap(
            indexDoc = indexDoc,
            packageBytes = signedWithoutManifestPub,
            registry = registry
        )
        assertEquals(PluginBootstrapStatus.SUCCEEDED, matchingBoot.status)
        assertTrue(matchingBoot.quarantined.isEmpty())

        val tamperedSignerDoc = indexDoc.copy(
            entries = listOf(entry.copy(publicKeySha256 = signerB.signer.publicKeySha256.lowercase(Locale.ROOT)))
        )
        val wrongSignerBoot = runSignedBootstrap(
            indexDoc = tamperedSignerDoc,
            packageBytes = signedWithoutManifestPub,
            registry = registry
        )
        assertEquals(PluginBootstrapStatus.PARTIAL_QUARANTINED, wrongSignerBoot.status)
        assertEquals(PluginQuarantineReason.SIGNATURE_MISMATCH, wrongSignerBoot.quarantined[pluginId])

        val clearedSignerDoc = indexDoc.copy(
            entries = listOf(entry.copy(publicKeySha256 = null))
        )
        val clearedSignerBoot = runSignedBootstrap(
            indexDoc = clearedSignerDoc,
            packageBytes = signedWithoutManifestPub,
            registry = registry
        )
        assertEquals(PluginBootstrapStatus.PARTIAL_QUARANTINED, clearedSignerBoot.status)
        assertEquals(PluginQuarantineReason.SIGNATURE_MISMATCH, clearedSignerBoot.quarantined[pluginId])
    }

    @Test
    fun immutableMultiGenLayoutAndLegacyFlatFallback() {
        val repoRoot = tempFolder.newFolder("multigen-layout")
        val repo = PluginRepository(repoRoot, enforcePosixPermissions = false)
        val pluginId = "com.example.wave1.layout"
        val v1 = buildDeclarativeBilp(pluginId = pluginId, versionCode = 1)
        val v1Outcome = repo.installWithPolicy(v1, HOST_VERSION).getOrThrow()

        val expectedImmutable = File(repoRoot, "store/packages/$pluginId/1-${v1Outcome.packageSha256}.bilp")
        val legacyFlat = File(repoRoot, "store/packages/$pluginId.bilp")
        assertTrue(expectedImmutable.exists())
        assertFalse(legacyFlat.exists())
        assertEquals(expectedImmutable.canonicalPath, repo.installedPackageFile(pluginId)?.canonicalPath)
        assertEquals(expectedImmutable.canonicalPath, repo.verifiedPackageFile(pluginId)?.canonicalPath)

        // Legacy flat layout seeded directly on disk should resolve until upgraded, then migrate cleanly.
        val legacyRoot = tempFolder.newFolder("legacy-flat-repo")
        val legacyPackagesDir = File(legacyRoot, "store/packages").apply { mkdirs() }
        val seededLegacyFile = File(legacyPackagesDir, "$pluginId.bilp")
        seededLegacyFile.writeBytes(v1)
        val v1Bundle = BilpPackageVerifier.verify(v1, HOST_VERSION)
        val seededDoc = PluginIndexDocument(
            revision = 1L,
            entries = listOf(
                PluginIndexEntry(
                    pluginId = pluginId,
                    versionCode = 1,
                    versionName = "1.0.0",
                    tier = PluginTier.DECLARATIVE_BUNDLE,
                    enabled = true,
                    packageSha256 = v1Bundle.packageSha256,
                    publicKeySha256 = null,
                    permissions = setOf(PluginPermission.L1_CONTENT_FILTER)
                )
            )
        )
        File(legacyRoot, "store/plugin_index.json").writeText(PluginIndexCodec.encodeJson(seededDoc), Charsets.UTF_8)

        val legacyRepo = PluginRepository(legacyRoot, enforcePosixPermissions = false)
        assertEquals(seededLegacyFile.canonicalPath, legacyRepo.installedPackageFile(pluginId)?.canonicalPath)
        assertEquals(seededLegacyFile.canonicalPath, legacyRepo.verifiedPackageFile(pluginId)?.canonicalPath)

        val v2 = buildDeclarativeBilp(pluginId = pluginId, versionCode = 2)
        val v2Outcome = legacyRepo.installWithPolicy(v2, HOST_VERSION).getOrThrow()
        val migratedFile = File(legacyRoot, "store/packages/$pluginId/2-${v2Outcome.packageSha256}.bilp")
        assertTrue(migratedFile.exists())
        assertFalse("Upgrading must clean legacy flat file", seededLegacyFile.exists())
        assertEquals(migratedFile.canonicalPath, legacyRepo.verifiedPackageFile(pluginId)?.canonicalPath)
    }

    @Test
    fun upgradeDowngradeSameVersionIdentityAndPermissionReauthPolicies() {
        val signerA = createEcdsaSigner("signer-a")
        val signerB = createEcdsaSigner("signer-b")
        val registry = TrustedSignerRegistry(listOf(signerA.signer, signerB.signer))
        val repoRoot = tempFolder.newFolder("policy-repo")
        val repo = PluginRepository(repoRoot, signerRegistry = registry, enforcePosixPermissions = false)
        val pluginId = "com.example.wave1.policy"

        val v1 = buildDeclarativeBilp(
            pluginId = pluginId,
            versionCode = 1,
            displayName = "Policy v1",
            permissions = setOf(PluginPermission.L1_CONTENT_FILTER)
        )
        val firstInstall = repo.installWithPolicy(v1, HOST_VERSION).getOrThrow()
        assertEquals(PluginInstallAction.INSTALLED, firstInstall.action)
        val revAfterInstall = repo.exportIndexDocument().revision

        val idempotent = repo.installWithPolicy(v1, HOST_VERSION).getOrThrow()
        assertEquals(PluginInstallAction.IDEMPOTENT_NOOP, idempotent.action)
        assertEquals(revAfterInstall, repo.exportIndexDocument().revision)

        val v1Repacked = buildDeclarativeBilp(
            pluginId = pluginId,
            versionCode = 1,
            displayName = "Policy v1 Tampered",
            permissions = setOf(PluginPermission.L1_CONTENT_FILTER)
        )
        val sameVerDiffRes = repo.installWithPolicy(v1Repacked, HOST_VERSION)
        assertTrue(sameVerDiffRes.isFailure)
        assertEquals(
            PluginInstallRejectReason.SAME_VERSION_DIFFERENT_PACKAGE,
            (sameVerDiffRes.exceptionOrNull() as PluginInstallRejectedException).rejectReason
        )

        val v2ExpandedPerms = buildDeclarativeBilp(
            pluginId = pluginId,
            versionCode = 2,
            displayName = "Policy v2",
            permissions = setOf(PluginPermission.L1_CONTENT_FILTER, PluginPermission.L2_ADAPT_AND_HOOK)
        )
        val expandedOutcome = repo.installWithPolicy(v2ExpandedPerms, HOST_VERSION).getOrThrow()
        assertEquals(PluginInstallAction.UPGRADED, expandedOutcome.action)
        assertTrue(expandedOutcome.requiresReauthorization)
        assertFalse(expandedOutcome.enabledAfterAction)
        assertEquals(setOf(PluginPermission.L2_ADAPT_AND_HOOK), expandedOutcome.permissionDiff?.addedPermissions)
        assertEquals(
            setOf(PluginPermission.L0_DATA_ONLY, PluginPermission.L1_CONTENT_FILTER),
            repo.grantStore().grantFor(pluginId)?.grantedPermissions
        )
        assertFalse(
            "setEnabled(true) must fail while added permissions remain ungranted",
            repo.setEnabled(pluginId, true)
        )
        assertNull(repo.verifiedPackageFile(pluginId))

        val reauthed = repo.authorizeAndEnable(pluginId, HOST_VERSION).getOrThrow()
        assertTrue(reauthed.enabled)
        assertEquals(
            setOf(
                PluginPermission.L0_DATA_ONLY,
                PluginPermission.L1_CONTENT_FILTER,
                PluginPermission.L2_ADAPT_AND_HOOK
            ),
            repo.grantStore().grantFor(pluginId)?.grantedPermissions
        )
        assertNotNull(repo.verifiedPackageFile(pluginId))

        // Downgrade rejected
        val downgradeRes = repo.installWithPolicy(v1, HOST_VERSION)
        assertTrue(downgradeRes.isFailure)
        assertEquals(
            PluginInstallRejectReason.DOWNGRADE_REJECTED,
            (downgradeRes.exceptionOrNull() as PluginInstallRejectedException).rejectReason
        )

        // Disabled state preserved across upgrade with no new permissions
        assertTrue(repo.setEnabled(pluginId, false))
        val v3SamePerms = buildDeclarativeBilp(
            pluginId = pluginId,
            versionCode = 3,
            displayName = "Policy v3",
            permissions = setOf(PluginPermission.L1_CONTENT_FILTER, PluginPermission.L2_ADAPT_AND_HOOK)
        )
        val disabledUpgrade = repo.installWithPolicy(v3SamePerms, HOST_VERSION).getOrThrow()
        assertFalse(disabledUpgrade.enabledAfterAction)
        assertFalse(disabledUpgrade.requiresReauthorization)

        // Tier switch requires explicit allowIdentityMigration = true
        val v4TierC = buildSignedCodeBilp(
            pluginId = pluginId,
            versionCode = 4,
            entryClass = Wave1SampleTierCPlugin::class.java.name,
            signer = signerA.signer,
            privateKey = signerA.privateKey,
            permissions = setOf(PluginPermission.L1_CONTENT_FILTER, PluginPermission.L2_ADAPT_AND_HOOK)
        )
        val tierMismatch = repo.installWithPolicy(v4TierC, HOST_VERSION)
        assertTrue(tierMismatch.isFailure)
        assertEquals(
            PluginInstallRejectReason.TIER_MISMATCH,
            (tierMismatch.exceptionOrNull() as PluginInstallRejectedException).rejectReason
        )

        val migratedTierC = repo.installWithPolicy(
            v4TierC,
            HOST_VERSION,
            PluginInstallOptions(allowIdentityMigration = true)
        ).getOrThrow()
        assertTrue(migratedTierC.requiresReauthorization)
        assertFalse(migratedTierC.enabledAfterAction)

        // Signer switch requires explicit allowIdentityMigration = true
        val v5SignerB = buildSignedCodeBilp(
            pluginId = pluginId,
            versionCode = 5,
            entryClass = Wave1SampleTierCPlugin::class.java.name,
            signer = signerB.signer,
            privateKey = signerB.privateKey,
            permissions = setOf(PluginPermission.L1_CONTENT_FILTER)
        )
        val signerMismatch = repo.installWithPolicy(v5SignerB, HOST_VERSION)
        assertTrue(signerMismatch.isFailure)
        assertEquals(
            PluginInstallRejectReason.SIGNER_MISMATCH,
            (signerMismatch.exceptionOrNull() as PluginInstallRejectedException).rejectReason
        )
        val migratedSignerB = repo.installWithPolicy(
            v5SignerB,
            HOST_VERSION,
            PluginInstallOptions(allowIdentityMigration = true)
        ).getOrThrow()
        assertTrue(migratedSignerB.requiresReauthorization)
        assertFalse(migratedSignerB.enabledAfterAction)
        assertEquals(signerB.signer.publicKeySha256.lowercase(Locale.ROOT), migratedSignerB.verifiedSignerSha256)
    }

    @Test
    fun stageCommitRollbackAndRevocationBlocks() {
        val repoRoot = tempFolder.newFolder("stage-rollback-repo")
        val repo = PluginRepository(repoRoot, enforcePosixPermissions = false)
        val pluginId = "com.example.wave1.stage"
        val v1 = buildDeclarativeBilp(pluginId = pluginId, versionCode = 1, displayName = "v1")
        val v2 = buildDeclarativeBilp(pluginId = pluginId, versionCode = 2, displayName = "v2")

        val v1Out = repo.installWithPolicy(v1, HOST_VERSION).getOrThrow()
        val staged = repo.stageCandidate(v2, HOST_VERSION).getOrThrow()
        assertEquals(PluginGenerationState.CANDIDATE, staged.state)
        assertEquals(1, repo.exportIndexDocument().entries.single().versionCode)
        assertEquals(staged.packageSha256, repo.exportGenerationsDocument().slots[pluginId]?.candidate?.packageSha256)

        val committed = repo.commitCandidate(pluginId, HOST_VERSION).getOrThrow()
        assertEquals(2, committed.manifest.versionCode)
        assertEquals(2, repo.exportIndexDocument().entries.single().versionCode)
        val slotAfterCommit = repo.exportGenerationsDocument().slots.getValue(pluginId)
        assertEquals(2, slotAfterCommit.active?.versionCode)
        assertNull(slotAfterCommit.candidate)
        assertEquals(PluginGenerationState.PREVIOUS_GOOD, slotAfterCommit.history.single().state)
        assertEquals(1, slotAfterCommit.history.single().versionCode)

        val rolledBack = repo.rollbackToPreviousGood(pluginId, HOST_VERSION).getOrThrow()
        assertEquals(PluginInstallAction.ROLLED_BACK, rolledBack.action)
        assertEquals(1, rolledBack.manifest.versionCode)
        val slotAfterRollback = repo.exportGenerationsDocument().slots.getValue(pluginId)
        assertEquals(1, slotAfterRollback.active?.versionCode)
        assertEquals(PluginGenerationState.RETIRED, slotAfterRollback.history.single().state)
        assertEquals(2, slotAfterRollback.history.single().versionCode)

        // Upgrade back to v2, then raise version floor to 2 -> rollback to v1 must be blocked.
        repo.installWithPolicy(v2, HOST_VERSION).getOrThrow()
        repo.revocationStore().raiseMinSafeVersion(pluginId, 2)
        val blockedByFloor = repo.rollbackToPreviousGood(pluginId, HOST_VERSION)
        assertTrue(blockedByFloor.isFailure)
        assertEquals(
            PluginInstallRejectReason.BELOW_MIN_SAFE_VERSION,
            (blockedByFloor.exceptionOrNull() as PluginInstallRejectedException).rejectReason
        )

        // Package-hash revocation also blocks rollback even without raising floor.
        val pkgRevRoot = tempFolder.newFolder("rollback-pkg-rev-repo")
        val pkgRevRepo = PluginRepository(pkgRevRoot, enforcePosixPermissions = false)
        pkgRevRepo.installWithPolicy(v1, HOST_VERSION).getOrThrow()
        pkgRevRepo.installWithPolicy(v2, HOST_VERSION).getOrThrow()
        pkgRevRepo.revocationStore().revokePackage(
            packageSha256 = v1Out.packageSha256,
            pluginId = pluginId,
            source = PluginRevocationSource.SECURITY_GATEWAY
        )
        val blockedByPkgRev = pkgRevRepo.rollbackToPreviousGood(pluginId, HOST_VERSION)
        assertTrue(blockedByPkgRev.isFailure)
        assertEquals(
            PluginInstallRejectReason.REVOKED_PACKAGE,
            (blockedByPkgRev.exceptionOrNull() as PluginInstallRejectedException).rejectReason
        )
    }

    @Test
    fun activationJournalCrashRecoveryBeforeAndAfterIndexCommit() {
        val pluginId = "com.example.wave1.journal"
        val v1 = buildDeclarativeBilp(pluginId = pluginId, versionCode = 1, displayName = "v1")
        val v2 = buildDeclarativeBilp(pluginId = pluginId, versionCode = 2, displayName = "v2")
        val v2Sha = sha256Hex(v2)

        // Case A: crash before index commit (uncommitted v2 package + PREPARED journal, index still at v1)
        val beforeCommitRoot = tempFolder.newFolder("journal-before-commit")
        val repoA = PluginRepository(beforeCommitRoot, enforcePosixPermissions = false)
        repoA.installWithPolicy(v1, HOST_VERSION).getOrThrow()
        val uncommittedFile = File(beforeCommitRoot, "store/packages/$pluginId/2-$v2Sha.bilp")
        uncommittedFile.writeBytes(v2)
        val genStoreA = PluginGenerationStore(beforeCommitRoot, enforcePosixPermissions = false)
        genStoreA.writeJournal(
            PluginActivationJournalEntry(
                transactionId = "tx-before",
                pluginId = pluginId,
                action = PluginInstallAction.UPGRADED,
                status = PluginActivationJournalStatus.PREPARED,
                previousActiveGeneration = 1L,
                previousPackageSha256 = repoA.exportIndexDocument().entries.single().packageSha256,
                targetGeneration = 2L,
                targetVersionCode = 2,
                targetPackageSha256 = v2Sha,
                targetEnabled = true,
                targetRelativePackagePath = "$pluginId/2-$v2Sha.bilp",
                createdAtMs = 1234L
            )
        )
        repoA.recoverPendingTransactions()
        assertEquals(1, repoA.exportIndexDocument().entries.single().versionCode)
        assertNull(genStoreA.readJournalStrict())
        assertFalse("Uncommitted immutable package must be pruned", uncommittedFile.exists())

        // Case B: crash after index commit (index points to v2, generations still at v1, PREPARED journal)
        val afterCommitRoot = tempFolder.newFolder("journal-after-commit")
        val repoB = PluginRepository(afterCommitRoot, enforcePosixPermissions = false)
        val v1Out = repoB.installWithPolicy(v1, HOST_VERSION).getOrThrow()
        val committedFile = File(afterCommitRoot, "store/packages/$pluginId/2-$v2Sha.bilp")
        committedFile.writeBytes(v2)
        val v2Entry = PluginIndexEntry(
            pluginId = pluginId,
            versionCode = 2,
            versionName = "2.0.0",
            tier = PluginTier.DECLARATIVE_BUNDLE,
            enabled = true,
            packageSha256 = v2Sha,
            publicKeySha256 = null,
            permissions = setOf(PluginPermission.L1_CONTENT_FILTER)
        )
        File(afterCommitRoot, "store/plugin_index.json").writeText(
            PluginIndexCodec.encodeJson(PluginIndexDocument(revision = 2L, entries = listOf(v2Entry))),
            Charsets.UTF_8
        )
        val genStoreB = PluginGenerationStore(afterCommitRoot, enforcePosixPermissions = false)
        genStoreB.writeJournal(
            PluginActivationJournalEntry(
                transactionId = "tx-after",
                pluginId = pluginId,
                action = PluginInstallAction.UPGRADED,
                status = PluginActivationJournalStatus.PREPARED,
                previousActiveGeneration = 1L,
                previousPackageSha256 = v1Out.packageSha256,
                targetGeneration = 2L,
                targetVersionCode = 2,
                targetPackageSha256 = v2Sha,
                targetEnabled = true,
                targetRelativePackagePath = "$pluginId/2-$v2Sha.bilp",
                createdAtMs = 5678L
            )
        )
        repoB.recoverPendingTransactions()
        val recoveredSlot = repoB.exportGenerationsDocument().slots.getValue(pluginId)
        assertEquals(2, recoveredSlot.active?.versionCode)
        assertEquals(v2Sha, recoveredSlot.active?.packageSha256)
        assertEquals(PluginGenerationState.ACTIVE, recoveredSlot.active?.state)
        assertEquals(1, recoveredSlot.history.single().versionCode)
        assertEquals(PluginGenerationState.PREVIOUS_GOOD, recoveredSlot.history.single().state)
        assertEquals(2, repoB.revocationStore().readDocument().versionFloors[pluginId]?.highestSeenVersionCode)
        assertNull(genStoreB.readJournalStrict())
        assertTrue(committedFile.exists())
    }

    @Test
    fun grantStoreClosureDiffAndMonotonicAuthorizationRevision() {
        assertEquals(emptySet<PluginPermission>(), PluginGrantStore.expandPermissionClosure(emptySet()))
        assertEquals(
            setOf(PluginPermission.L0_DATA_ONLY, PluginPermission.L1_CONTENT_FILTER, PluginPermission.L2_ADAPT_AND_HOOK),
            PluginGrantStore.expandPermissionClosure(setOf(PluginPermission.L2_ADAPT_AND_HOOK))
        )
        assertEquals(
            PluginPermission.entries.toSet(),
            PluginGrantStore.expandPermissionClosure(setOf(PluginPermission.L3_NATIVE_OR_PRIVILEGED))
        )

        val grantRoot = tempFolder.newFolder("grant-store-unit")
        val store = PluginGrantStore(grantRoot, enforcePosixPermissions = false)
        val pluginId = "com.example.wave1.grants"
        val signerA = "a".repeat(64)
        val signerB = "b".repeat(64)
        val pkg1 = "1".repeat(64)
        val pkg2 = "2".repeat(64)
        val pkg3 = "3".repeat(64)

        store.recordGrant(
            pluginId = pluginId,
            versionCode = 1,
            packageSha256 = pkg1,
            tier = PluginTier.SIGNED_CODE,
            verifiedSignerSha256 = signerA,
            permissions = setOf(PluginPermission.L2_ADAPT_AND_HOOK)
        )
        assertEquals(1L, store.readDocument().authorizationRevision)

        val diffShrink = store.applyUpgradeGrant(
            manifest = PluginManifest(
                id = pluginId,
                versionCode = 2,
                versionName = "2.0.0",
                displayName = "Grants",
                tier = PluginTier.SIGNED_CODE,
                permissions = setOf(PluginPermission.L1_CONTENT_FILTER),
                entryClass = "com.example.Main"
            ),
            packageSha256 = pkg2,
            verifiedSignerSha256 = signerA,
            grantAdded = false
        )
        assertEquals(2L, store.readDocument().authorizationRevision)
        assertTrue(diffShrink.signerContinuous)
        assertTrue(diffShrink.tierUnchanged)
        assertFalse(diffShrink.requiresReauthorization)
        assertEquals(
            setOf(PluginPermission.L0_DATA_ONLY, PluginPermission.L1_CONTENT_FILTER),
            diffShrink.retainedPermissions
        )
        assertEquals(emptySet<PluginPermission>(), diffShrink.addedPermissions)
        assertEquals(setOf(PluginPermission.L2_ADAPT_AND_HOOK), diffShrink.removedPermissions)
        assertEquals(
            setOf(PluginPermission.L0_DATA_ONLY, PluginPermission.L1_CONTENT_FILTER),
            store.grantFor(pluginId)?.grantedPermissions
        )

        val diffExpand = store.applyUpgradeGrant(
            manifest = PluginManifest(
                id = pluginId,
                versionCode = 3,
                versionName = "3.0.0",
                displayName = "Grants",
                tier = PluginTier.SIGNED_CODE,
                permissions = setOf(PluginPermission.L3_NATIVE_OR_PRIVILEGED),
                entryClass = "com.example.Main"
            ),
            packageSha256 = pkg2,
            verifiedSignerSha256 = signerA,
            grantAdded = false
        )
        assertEquals(3L, store.readDocument().authorizationRevision)
        assertTrue(diffExpand.requiresReauthorization)
        assertEquals(
            setOf(PluginPermission.L0_DATA_ONLY, PluginPermission.L1_CONTENT_FILTER),
            diffExpand.retainedPermissions
        )
        assertEquals(
            setOf(PluginPermission.L2_ADAPT_AND_HOOK, PluginPermission.L3_NATIVE_OR_PRIVILEGED),
            diffExpand.addedPermissions
        )
        assertEquals(
            setOf(PluginPermission.L0_DATA_ONLY, PluginPermission.L1_CONTENT_FILTER),
            store.grantFor(pluginId)?.grantedPermissions
        )

        val diffSignerChanged = store.applyUpgradeGrant(
            manifest = PluginManifest(
                id = pluginId,
                versionCode = 4,
                versionName = "4.0.0",
                displayName = "Grants",
                tier = PluginTier.SIGNED_CODE,
                permissions = setOf(PluginPermission.L1_CONTENT_FILTER),
                entryClass = "com.example.Main"
            ),
            packageSha256 = pkg3,
            verifiedSignerSha256 = signerB,
            grantAdded = false
        )
        assertEquals(4L, store.readDocument().authorizationRevision)
        assertFalse(diffSignerChanged.signerContinuous)
        assertTrue(diffSignerChanged.requiresReauthorization)
        assertNull("Signer change must clear inherited grants", store.grantFor(pluginId))
    }

    @Test
    fun revocationStoreOutboxPersistenceAndBootLedgerHashReset() {
        val signerA = createEcdsaSigner("rev-a")
        val registry = TrustedSignerRegistry(listOf(signerA.signer))
        val repoRoot = tempFolder.newFolder("revocation-repo")
        val repo = PluginRepository(repoRoot, signerRegistry = registry, enforcePosixPermissions = false)
        val plugin1 = "com.example.wave1.rev1"
        val plugin2 = "com.example.wave1.rev2"

        val pkg1V1 = buildSignedCodeBilp(
            pluginId = plugin1,
            versionCode = 1,
            entryClass = Wave1SampleTierCPlugin::class.java.name,
            signer = signerA.signer,
            privateKey = signerA.privateKey
        )
        val pkg1V2 = buildSignedCodeBilp(
            pluginId = plugin1,
            versionCode = 2,
            entryClass = Wave1SampleTierCPlugin::class.java.name,
            signer = signerA.signer,
            privateKey = signerA.privateKey
        )
        val pkg2V1 = buildSignedCodeBilp(
            pluginId = plugin2,
            versionCode = 1,
            entryClass = Wave1SampleTierCPlugin::class.java.name,
            signer = signerA.signer,
            privateKey = signerA.privateKey
        )

        repo.installWithPolicy(pkg1V1, HOST_VERSION).getOrThrow()
        repo.revokePlugin(
            pluginId = plugin1,
            source = PluginRevocationSource.SECURITY_GATEWAY,
            reason = PluginQuarantineReason.PERMISSION_DENIED,
            evidenceCode = PluginMaliciousEvidenceCode.FORGED_OR_FOREIGN_REF,
            revokeActivePackageHash = true
        )

        val outbox = repo.revocationStore().pendingOutbox()
        assertEquals(1, outbox.size)
        assertEquals(PluginRevocationAction.QUARANTINE_SECURITY, outbox.single().action)
        assertNull(repo.verifiedPackageFile(plugin1))
        assertFalse(repo.setEnabled(plugin1, true))
        assertTrue(repo.clearFaultQuarantine(plugin1, HOST_VERSION).isFailure)

        assertTrue(repo.uninstall(plugin1))
        val reinstallV1 = repo.installWithPolicy(pkg1V1, HOST_VERSION)
        assertTrue(reinstallV1.isFailure)
        val reinstallV2 = repo.installWithPolicy(pkg1V2, HOST_VERSION)
        assertTrue(reinstallV2.isFailure)
        assertEquals(
            PluginInstallRejectReason.REVOKED_PLUGIN,
            (reinstallV2.exceptionOrNull() as PluginInstallRejectedException).rejectReason
        )
        assertFalse(repo.revocationStore().clearUserTombstoneExplicitly(plugin1))

        assertTrue(repo.revocationStore().acknowledgeOutbox(outbox.single().outboxId))
        assertTrue(repo.revocationStore().pendingOutbox().isEmpty())

        // Publisher revocation blocks sibling plugins under the same signer.
        repo.revokePublisher(signerA.signer.publicKeySha256, PluginRevocationSource.OFFICIAL_SIGNED_FEED)
        val blockedBySigner = repo.installWithPolicy(pkg2V1, HOST_VERSION)
        assertTrue(blockedBySigner.isFailure)
        assertEquals(
            PluginInstallRejectReason.REVOKED_SIGNER,
            (blockedBySigner.exceptionOrNull() as PluginInstallRejectedException).rejectReason
        )

        // USER_LOCAL tombstone can be cleared explicitly without affecting remote revocations.
        val localPlugin = "com.example.wave1.userlocal"
        repo.revocationStore().revokePlugin(
            pluginId = localPlugin,
            source = PluginRevocationSource.USER_LOCAL
        )
        assertTrue(repo.revocationStore().clearUserTombstoneExplicitly(localPlugin))

        // BootLedger packageSha256 dimension resets recoverable faults on repack/re-sign.
        val ledgerFile = File(tempFolder.newFolder("ledger-dir"), "boot_ledger.json")
        val ledger = PluginBootLedger(FileBootLedgerStore(ledgerFile, enforcePermissions = false), maxFailures = 2)
        val sha1 = "1".repeat(64)
        val sha2 = "2".repeat(64)
        val sha3 = "3".repeat(64)
        val ledgerPlugin = "com.example.wave1.ledger"

        assertTrue(ledger.recordAttempt(ledgerPlugin, 1, sha1))
        assertTrue(ledger.recordAttempt(ledgerPlugin, 1, sha1))
        assertFalse(ledger.recordAttempt(ledgerPlugin, 1, sha1))
        assertEquals(PluginQuarantineReason.BOOT_CRASH_LOOP, ledger.quarantineReason(ledgerPlugin))
        assertTrue(ledger.isQuarantinedForArtifact(ledgerPlugin, 1, sha1))

        assertFalse(ledger.isQuarantinedForArtifact(ledgerPlugin, 1, sha2))
        assertTrue(ledger.recordAttempt(ledgerPlugin, 1, sha2))
        assertEquals(1, ledger.consecutiveFailureCount(ledgerPlugin))
        ledger.markSucceeded(ledgerPlugin, 1, sha2)
        assertEquals(0, ledger.consecutiveFailureCount(ledgerPlugin))
        assertNull(ledger.quarantineReason(ledgerPlugin))

        ledger.quarantine(ledgerPlugin, PluginQuarantineReason.CALLBACK_FAULT_STORM)
        assertFalse(ledger.isQuarantinedForArtifact(ledgerPlugin, 1, sha3))
        assertTrue(ledger.recordAttempt(ledgerPlugin, 1, sha3))
        ledger.markSucceeded(ledgerPlugin, 1, sha3)

        ledger.quarantine(ledgerPlugin, PluginQuarantineReason.SIGNATURE_MISMATCH)
        assertTrue(ledger.isQuarantinedForArtifact(ledgerPlugin, 99, sha1))
        assertFalse(ledger.recordAttempt(ledgerPlugin, 99, sha1))
    }

    private fun runSignedBootstrap(
        indexDoc: PluginIndexDocument,
        packageBytes: ByteArray,
        registry: TrustedSignerRegistry
    ) = PluginBootstrap.bootstrap(
        pluginIndexDigest = PluginIndexCodec.expectedRemoteDigest(indexDoc),
        hostVersionCode = HOST_VERSION,
        hostAppInfo = HostAppInfo("tv.danmaku.bili", HOST_VERSION, "9.21.0", "tv.danmaku.bili", "arm64-v8a"),
        themeSnapshot = HostThemeSnapshot(
            isDark = false,
            surfaceColor = 0xFFFFFFFF.toInt(),
            accentColor = 0xFFFB7299.toInt(),
            textPrimaryColor = 0xFF18191C.toInt(),
            textSecondaryColor = 0xFF61666D.toInt(),
            density = 1.0f
        ),
        hostClassLoader = javaClass.classLoader,
        source = object : PluginPackageSource {
            override fun fetchIndexJson(): String = PluginIndexCodec.encodeJson(indexDoc)
            override fun fetchPackageBytes(entry: PluginIndexEntry): ByteArray = packageBytes
        },
        tierBRuntime = TierBPluginRuntime(),
        tierCRuntime = TierCPluginRuntime(
            classLoaderFactory = { _, _, bridgeParent ->
                IsolatedSingleClassLoader(Wave1SampleTierCPlugin::class.java.name, bridgeParent)
            }
        ),
        signerRegistry = registry
    )

    private data class SignerFixture(
        val signer: TrustedSigner,
        val privateKey: PrivateKey
    )

    private fun createEcdsaSigner(keyId: String): SignerFixture {
        val kpg = KeyPairGenerator.getInstance("EC")
        kpg.initialize(ECGenParameterSpec("secp256r1"))
        val kp = kpg.generateKeyPair()
        val pubEncoded = kp.public.encoded
        val pubSha = PluginSignatureVerifier.computePublicKeySha256(pubEncoded)
        return SignerFixture(
            signer = TrustedSigner(
                keyId = keyId,
                algorithm = TrustedSignerRegistry.ALGORITHM_ECDSA_SHA256,
                publicKeyBase64 = Base64.getEncoder().encodeToString(pubEncoded),
                publicKeySha256 = pubSha
            ),
            privateKey = kp.private
        )
    }

    private fun buildDeclarativeBilp(
        pluginId: String,
        versionCode: Int,
        displayName: String = "Tier-B Wave1",
        permissions: Set<PluginPermission> = setOf(PluginPermission.L1_CONTENT_FILTER)
    ): ByteArray {
        val permJson = permissions.joinToString(",") { "\"${it.name}\"" }
        val manifestJson = """
            {
              "id": "$pluginId",
              "versionCode": $versionCode,
              "versionName": "$versionCode.0.0",
              "displayName": "$displayName",
              "tier": "DECLARATIVE_BUNDLE",
              "minApiLevel": 1,
              "maxApiLevel": 1,
              "minHostVersionCode": 9000000,
              "maxHostVersionCode": 9999999,
              "permissions": [$permJson]
            }
        """.trimIndent().toByteArray(Charsets.UTF_8)
        val filterRulesJson = """
            {
              "rulesetId": "wave1-rules-v$versionCode",
              "version": $versionCode,
              "rules": [
                { "ruleId": "rule-$versionCode", "surface": "FEED", "keywords": ["spam_$versionCode"] }
              ]
            }
        """.trimIndent().toByteArray(Charsets.UTF_8)
        return buildZipBytes(
            linkedMapOf(
                BilpPackageVerifier.ENTRY_MANIFEST to manifestJson,
                BilpPackageVerifier.ENTRY_FILTER_RULES to filterRulesJson
            )
        )
    }

    private fun buildSignedCodeBilp(
        pluginId: String,
        versionCode: Int,
        entryClass: String,
        signer: TrustedSigner,
        privateKey: PrivateKey,
        permissions: Set<PluginPermission> = setOf(PluginPermission.L1_CONTENT_FILTER),
        includePublicKeyInManifest: Boolean = true
    ): ByteArray {
        val permJson = permissions.joinToString(",") { "\"${it.name}\"" }
        val pubField = if (includePublicKeyInManifest) {
            ",\n              \"publicKeySha256\": \"${signer.publicKeySha256}\""
        } else {
            ""
        }
        val manifestJson = """
            {
              "id": "$pluginId",
              "versionCode": $versionCode,
              "versionName": "$versionCode.0.0",
              "displayName": "Signed Wave1 Plugin v$versionCode",
              "tier": "SIGNED_CODE",
              "minApiLevel": 1,
              "maxApiLevel": 1,
              "minHostVersionCode": 9000000,
              "maxHostVersionCode": 9999999,
              "permissions": [$permJson],
              "entryClass": "$entryClass"$pubField
            }
        """.trimIndent().toByteArray(Charsets.UTF_8)
        val unsignedEntries = linkedMapOf(
            BilpPackageVerifier.ENTRY_MANIFEST to manifestJson,
            "classes.dex" to byteArrayOf(0x64, 0x65, 0x78, 0x0a, 0x30, 0x33, 0x35, 0x00)
        )
        val signableDigest = BilpPackageVerifier.computeSignableDigest(unsignedEntries)
        val sigJson = PluginSignatureVerifier.signPayloadSha256(
            payloadSha256 = signableDigest,
            keyId = signer.keyId,
            algorithm = signer.algorithm,
            privateKey = privateKey,
            publicKeySha256 = signer.publicKeySha256
        ).toByteArray(Charsets.UTF_8)
        val allEntries = LinkedHashMap(unsignedEntries).apply {
            put(BilpPackageVerifier.ENTRY_SIGNATURE, sigJson)
        }
        return buildZipBytes(allEntries)
    }

    private fun buildZipBytes(entries: Map<String, ByteArray>): ByteArray {
        val baos = ByteArrayOutputStream()
        ZipOutputStream(baos).use { zos ->
            for ((name, bytes) in entries) {
                val entry = ZipEntry(name).apply { time = 0L }
                zos.putNextEntry(entry)
                zos.write(bytes)
                zos.closeEntry()
            }
        }
        return baos.toByteArray()
    }

    private fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256")
            .digest(bytes)
            .joinToString("") { "%02x".format(Locale.ROOT, it) }

    private class IsolatedSingleClassLoader(
        private val targetClassName: String,
        parent: ClassLoader
    ) : ClassLoader(parent) {
        override fun loadClass(name: String, resolve: Boolean): Class<*> {
            if (name == targetClassName || name.startsWith("$targetClassName$")) {
                findLoadedClass(name)?.let { return it }
                val res = name.replace('.', '/') + ".class"
                val bytes = requireNotNull(
                    PluginWave1RepositoryAndStoresTest::class.java.classLoader?.getResourceAsStream(res)
                ).use { it.readBytes() }
                return defineClass(name, bytes, 0, bytes.size).also {
                    if (resolve) resolveClass(it)
                }
            }
            return super.loadClass(name, resolve)
        }
    }

    companion object {
        private const val HOST_VERSION = 9_210_000L
    }
}

internal class Wave1SampleTierCPlugin : BilPlugin {
    override val manifest: PluginManifest = PluginManifest(
        id = "com.example.wave1.signercheck",
        versionCode = 1,
        versionName = "1.0.0",
        displayName = "Wave1 Sample Tier-C",
        tier = PluginTier.SIGNED_CODE,
        permissions = setOf(PluginPermission.L1_CONTENT_FILTER),
        entryClass = Wave1SampleTierCPlugin::class.java.name
    )

    override fun onLoad(host: PluginHostContext): PluginSession {
        return object : PluginSession {
            private val active = AtomicBoolean(true)
            override val pluginId: String = manifest.id
            override val isActive: Boolean get() = active.get()
            override fun close() {
                active.set(false)
            }
        }
    }
}

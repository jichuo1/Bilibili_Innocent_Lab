// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.Bilibili_Innocent_Lab.xposedmodule.plugin.container

import android.content.Context
import com.Bilibili_Innocent_Lab.xposedmodule.BuildConfig
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.capability.HostCapabilityCatalog
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.state.PluginActivationJournalEntry
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.state.PluginActivationJournalStatus
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.state.PluginGenerationRecord
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.state.PluginGenerationSlot
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.state.PluginGenerationState
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.state.PluginGenerationsDocument
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.state.PluginGrantStore
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.state.PluginInstallAction
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.state.PluginInstallOptions
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.state.PluginInstallOutcome
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.state.PluginInstallRejectReason
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.state.PluginMaliciousEvidenceCode
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.state.PluginPermissionGrantRecord
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.state.PluginPermissionUpgradeDiff
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.state.PluginRevocationSource
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.state.PluginRevocationStore
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.state.PluginStoreCorruptException
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.state.RevocationCheckResult
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.payload.PayloadVerifyException
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.payload.SecurePayloadStore
import com.bilab.plugin.api.model.PluginApiVersion
import com.bilab.plugin.api.model.PluginManifest
import com.bilab.plugin.api.model.PluginPermission
import com.bilab.plugin.api.model.PluginQuarantineReason
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.nio.channels.FileChannel
import java.nio.channels.OverlappingFileLockException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardOpenOption.CREATE
import java.nio.file.StandardOpenOption.WRITE
import java.util.Collections
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

internal class PluginIndexCorruptException(
    message: String,
    cause: Throwable? = null
) : RuntimeException(message, cause)

internal class PluginInstallRejectedException(
    val rejectReason: PluginInstallRejectReason,
    message: String
) : RuntimeException(message)

/**
 * 模块进程侧安全 `.bilp` 多代插件仓储：
 * - 索引严格 fail-closed：损坏的 `plugin_index.json` 抛 [PluginIndexCorruptException]，绝不重建抹掉其余插件；
 * - 不可变多代包存储：`store/packages/<pluginId>/<versionCode>-<packageSha256>.bilp`（向下兼容历史扁平路径）；
 * - 升级/降级/同版策略：同版同 hash 幂等、同版异包拒绝、低版本只能显式回滚、换 signer/tier 默认拒绝、
 *   原停用保持停用、新增权限触发 `requiresReauthorization` 且不静默放权；
 * - `activation_journal.json` 以 `plugin_index.json` 为提交点执行崩溃前滚/回滚；
 * - 独立维护 [PluginGrantStore] 与 [PluginRevocationStore]，卸载/重装/升级/清故障账本均不清除安全撤销。
 */
internal class PluginRepository(
    private val rootDir: File,
    private val signerRegistry: TrustedSignerRegistry = TrustedSignerRegistry(),
    private val enforcePosixPermissions: Boolean = true,
    private val allowExternalSelfSigned: Boolean = false
) {
    private val canonicalRootPath: Path = resolveCanonicalPath(rootDir)
    private val repoLock: ReentrantLock = LOCKS_BY_CANONICAL_ROOT.computeIfAbsent(
        canonicalRootPath.toString()
    ) { ReentrantLock() }
    private val activeFileLockDepth = ThreadLocal.withInitial { 0 }

    private val generationStore = PluginGenerationStore(rootDir, enforcePosixPermissions)
    private val grantStore = PluginGrantStore(rootDir, enforcePosixPermissions)
    private val revocationStore = PluginRevocationStore(rootDir, enforcePosixPermissions)

    fun generationStore(): PluginGenerationStore = generationStore

    fun grantStore(): PluginGrantStore = grantStore

    fun revocationStore(): PluginRevocationStore = revocationStore

    fun packagesDirectory(): File = withRepoLock(createLockDir = true) {
        ensurePackagesDir()
    }

    fun install(
        packageBytes: ByteArray,
        hostVersionCode: Long,
        enableOnInstall: Boolean = true,
        apiLevel: Int = PluginApiVersion.CURRENT_API_LEVEL
    ): Result<VerifiedBilpBundle> = runCatching {
        val bundle = BilpPackageVerifier.verify(
            packageBytes = packageBytes,
            hostVersionCode = hostVersionCode,
            signerRegistry = signerRegistry,
            apiLevel = apiLevel,
            allowExternalSelfSigned = allowExternalSelfSigned,
            revokedSignerSha256 = currentRevokedSigners()
        )
        installWithPolicy(
            bundle = bundle,
            options = PluginInstallOptions(enableOnInstall = enableOnInstall)
        ) { ByteArrayInputStream(packageBytes) }
        bundle
    }

    fun install(
        packageFile: File,
        hostVersionCode: Long,
        enableOnInstall: Boolean = true,
        apiLevel: Int = PluginApiVersion.CURRENT_API_LEVEL
    ): Result<VerifiedBilpBundle> = runCatching {
        val bundle = BilpPackageVerifier.verify(
            packageFile = packageFile,
            hostVersionCode = hostVersionCode,
            signerRegistry = signerRegistry,
            apiLevel = apiLevel,
            allowExternalSelfSigned = allowExternalSelfSigned,
            revokedSignerSha256 = currentRevokedSigners()
        )
        installWithPolicy(
            bundle = bundle,
            options = PluginInstallOptions(enableOnInstall = enableOnInstall)
        ) { Files.newInputStream(packageFile.toPath(), NOFOLLOW_LINKS) }
        bundle
    }

    fun installWithPolicy(
        packageBytes: ByteArray,
        hostVersionCode: Long,
        options: PluginInstallOptions = PluginInstallOptions(),
        apiLevel: Int = PluginApiVersion.CURRENT_API_LEVEL
    ): Result<PluginInstallOutcome> = runCatching {
        val bundle = BilpPackageVerifier.verify(
            packageBytes = packageBytes,
            hostVersionCode = hostVersionCode,
            signerRegistry = signerRegistry,
            apiLevel = apiLevel,
            allowExternalSelfSigned = allowExternalSelfSigned,
            revokedSignerSha256 = currentRevokedSigners()
        )
        installWithPolicy(bundle, options) { ByteArrayInputStream(packageBytes) }
    }

    fun installWithPolicy(
        packageFile: File,
        hostVersionCode: Long,
        options: PluginInstallOptions = PluginInstallOptions(),
        apiLevel: Int = PluginApiVersion.CURRENT_API_LEVEL,
        expectedPackageSha256: String? = null
    ): Result<PluginInstallOutcome> = runCatching {
        val bundle = BilpPackageVerifier.verify(
            packageFile = packageFile,
            hostVersionCode = hostVersionCode,
            signerRegistry = signerRegistry,
            apiLevel = apiLevel,
            allowExternalSelfSigned = allowExternalSelfSigned,
            revokedSignerSha256 = currentRevokedSigners(),
            expectedPackageSha256 = expectedPackageSha256
        )
        installWithPolicy(bundle, options) { Files.newInputStream(packageFile.toPath(), NOFOLLOW_LINKS) }
    }

    private fun installWithPolicy(
        bundle: VerifiedBilpBundle,
        options: PluginInstallOptions,
        streamOpener: () -> InputStream
    ): PluginInstallOutcome = withRepoLock(createLockDir = true) {
        recoverPendingJournalLocked()
        commitVerifiedBundleLocked(
            bundle = bundle,
            options = options,
            isCandidateCommit = false,
            streamOpener = streamOpener
        )
    }

    fun stageCandidate(
        packageBytes: ByteArray,
        hostVersionCode: Long,
        allowIdentityMigration: Boolean = false,
        apiLevel: Int = PluginApiVersion.CURRENT_API_LEVEL
    ): Result<PluginGenerationRecord> = runCatching {
        val bundle = BilpPackageVerifier.verify(
            packageBytes = packageBytes,
            hostVersionCode = hostVersionCode,
            signerRegistry = signerRegistry,
            apiLevel = apiLevel,
            allowExternalSelfSigned = allowExternalSelfSigned,
            revokedSignerSha256 = currentRevokedSigners()
        )
        stageCandidateInternal(bundle, allowIdentityMigration) { ByteArrayInputStream(packageBytes) }
    }

    fun stageCandidate(
        packageFile: File,
        hostVersionCode: Long,
        allowIdentityMigration: Boolean = false,
        apiLevel: Int = PluginApiVersion.CURRENT_API_LEVEL
    ): Result<PluginGenerationRecord> = runCatching {
        val bundle = BilpPackageVerifier.verify(
            packageFile = packageFile,
            hostVersionCode = hostVersionCode,
            signerRegistry = signerRegistry,
            apiLevel = apiLevel,
            allowExternalSelfSigned = allowExternalSelfSigned,
            revokedSignerSha256 = currentRevokedSigners()
        )
        stageCandidateInternal(bundle, allowIdentityMigration) {
            Files.newInputStream(packageFile.toPath(), NOFOLLOW_LINKS)
        }
    }

    private fun stageCandidateInternal(
        bundle: VerifiedBilpBundle,
        allowIdentityMigration: Boolean,
        streamOpener: () -> InputStream
    ): PluginGenerationRecord = withRepoLock(createLockDir = true) {
        recoverPendingJournalLocked()
        val pluginId = bundle.manifest.id
        val verifiedSigner = bundle.verifiedPublicKeySha256?.lowercase(Locale.ROOT)
        enforceCapabilityAndModuleCompatibilityLocked(bundle)
        enforceRevocationAdmissionLocked(
            pluginId = pluginId,
            versionCode = bundle.manifest.versionCode,
            packageSha256 = bundle.packageSha256,
            verifiedSignerSha256 = verifiedSigner
        )
        val indexDoc = readIndexDocumentStrictLocked()
        val existing = indexDoc.entries.firstOrNull { it.pluginId == pluginId }
        if (existing != null) {
            validateUpgradeCompatibilityLocked(
                existing = existing,
                incoming = bundle,
                allowIdentityMigration = allowIdentityMigration,
                allowSameVersionSameHash = false
            )
        }
        val genDoc = generationStore.readGenerationsStrict()
        val slot = genDoc.slots[pluginId] ?: PluginGenerationSlot(pluginId = pluginId)
        val relPath = writeImmutablePackageLocked(
            pluginId = pluginId,
            versionCode = bundle.manifest.versionCode,
            packageSha256 = bundle.packageSha256,
            streamOpener = streamOpener
        )
        val candidateGen = slot.nextGeneration
        val candidateRecord = PluginGenerationRecord(
            pluginId = pluginId,
            generation = candidateGen,
            versionCode = bundle.manifest.versionCode,
            versionName = bundle.manifest.versionName,
            tier = bundle.manifest.tier,
            packageSha256 = bundle.packageSha256,
            verifiedSignerSha256 = verifiedSigner,
            relativePackagePath = relPath,
            state = PluginGenerationState.CANDIDATE,
            enabledOnCommit = existing?.enabled ?: true,
            createdAtMs = System.currentTimeMillis()
        )
        val nextSlot = slot.copy(
            nextGeneration = candidateGen + 1L,
            candidate = candidateRecord
        )
        generationStore.writeGenerations(
            PluginGenerationsDocument(
                schemaVersion = PluginGenerationsDocument.CURRENT_SCHEMA_VERSION,
                revision = nextRevision(genDoc.revision),
                slots = Collections.unmodifiableMap(genDoc.slots + (pluginId to nextSlot))
            )
        )
        candidateRecord
    }

    fun commitCandidate(
        pluginId: String,
        hostVersionCode: Long,
        options: PluginInstallOptions = PluginInstallOptions(),
        apiLevel: Int = PluginApiVersion.CURRENT_API_LEVEL
    ): Result<PluginInstallOutcome> = runCatching {
        withRepoLock(createLockDir = true) {
            require(isValidPluginId(pluginId)) { "Invalid pluginId '$pluginId'" }
            recoverPendingJournalLocked()
            val genDoc = generationStore.readGenerationsStrict()
            val candidate = genDoc.slots[pluginId]?.candidate
                ?: throw PluginInstallRejectedException(
                    PluginInstallRejectReason.NO_PREVIOUS_GENERATION,
                    "No staged candidate for '$pluginId'"
                )
            val packagesDir = ensurePackagesDir()
            val candidateFile = resolveImmutablePackageFileLocked(
                packagesDir = packagesDir,
                pluginId = candidate.pluginId,
                versionCode = candidate.versionCode,
                packageSha256 = candidate.packageSha256
            ) ?: throw PluginInstallRejectedException(
                PluginInstallRejectReason.UNSAFE_PATH,
                "Unsafe candidate path for '$pluginId'"
            )
            val bundle = BilpPackageVerifier.verify(
                packageFile = candidateFile,
                hostVersionCode = hostVersionCode,
                signerRegistry = signerRegistry,
                apiLevel = apiLevel,
                allowExternalSelfSigned = allowExternalSelfSigned,
                revokedSignerSha256 = currentRevokedSigners()
            )
            if (bundle.packageSha256 != candidate.packageSha256 || bundle.manifest.id != pluginId) {
                throw PluginInstallRejectedException(
                    PluginInstallRejectReason.SAME_VERSION_DIFFERENT_PACKAGE,
                    "Staged candidate digest mismatch for '$pluginId'"
                )
            }
            commitVerifiedBundleLocked(
                bundle = bundle,
                options = options,
                isCandidateCommit = true
            ) { Files.newInputStream(candidateFile.toPath(), NOFOLLOW_LINKS) }
        }
    }

    fun rollbackToPreviousGood(
        pluginId: String,
        hostVersionCode: Long,
        options: PluginInstallOptions = PluginInstallOptions(autoGrantUpgradePermissions = false),
        apiLevel: Int = PluginApiVersion.CURRENT_API_LEVEL
    ): Result<PluginInstallOutcome> = runCatching {
        withRepoLock(createLockDir = true) {
            if (!isValidPluginId(pluginId)) {
                throw PluginInstallRejectedException(
                    PluginInstallRejectReason.UNSAFE_PATH,
                    "Invalid pluginId '$pluginId'"
                )
            }
            recoverPendingJournalLocked()
            val indexDoc = readIndexDocumentStrictLocked()
            val currentEntry = indexDoc.entries.firstOrNull { it.pluginId == pluginId }
            val genDoc = generationStore.readGenerationsStrict()
            val slot = genDoc.slots[pluginId]
                ?: throw PluginInstallRejectedException(
                    PluginInstallRejectReason.NO_PREVIOUS_GENERATION,
                    "No generation slot for '$pluginId'"
                )
            val targetRecord = slot.history.firstOrNull { it.state == PluginGenerationState.PREVIOUS_GOOD }
                ?: throw PluginInstallRejectedException(
                    PluginInstallRejectReason.NO_PREVIOUS_GENERATION,
                    "No previous-known-good generation for '$pluginId'"
                )
            val packagesDir = existingSafePackagesDirLocked()
                ?: throw PluginInstallRejectedException(
                    PluginInstallRejectReason.NO_PREVIOUS_GENERATION,
                    "Missing packages directory for rollback"
                )
            val targetFile = resolveImmutablePackageFileLocked(
                packagesDir = packagesDir,
                pluginId = targetRecord.pluginId,
                versionCode = targetRecord.versionCode,
                packageSha256 = targetRecord.packageSha256
            ) ?: throw PluginInstallRejectedException(
                PluginInstallRejectReason.UNSAFE_PATH,
                "Unsafe rollback package path for '$pluginId'"
            )
            val bundle = BilpPackageVerifier.verify(
                packageFile = targetFile,
                hostVersionCode = hostVersionCode,
                signerRegistry = signerRegistry,
                apiLevel = apiLevel,
                allowExternalSelfSigned = allowExternalSelfSigned,
                revokedSignerSha256 = currentRevokedSigners()
            )
            if (bundle.packageSha256 != targetRecord.packageSha256) {
                throw PluginInstallRejectedException(
                    PluginInstallRejectReason.SAME_VERSION_DIFFERENT_PACKAGE,
                    "Rollback package digest mismatch for '$pluginId'"
                )
            }
            val verifiedSigner = bundle.verifiedPublicKeySha256?.lowercase(Locale.ROOT)
            enforceRevocationAdmissionLocked(
                pluginId = pluginId,
                versionCode = bundle.manifest.versionCode,
                packageSha256 = bundle.packageSha256,
                verifiedSignerSha256 = verifiedSigner
            )
            if (currentEntry != null) {
                if (currentEntry.tier != bundle.manifest.tier && !options.allowIdentityMigration) {
                    throw PluginInstallRejectedException(
                        PluginInstallRejectReason.TIER_MISMATCH,
                        "Rollback tier mismatch for '$pluginId'"
                    )
                }
                val existingSigner = currentEntry.publicKeySha256?.lowercase(Locale.ROOT)
                if (existingSigner != verifiedSigner && !options.allowIdentityMigration) {
                    throw PluginInstallRejectedException(
                        PluginInstallRejectReason.SIGNER_MISMATCH,
                        "Rollback signer mismatch for '$pluginId'"
                    )
                }
            }

            val baselineGrant = resolveExistingGrantBaseline(pluginId, currentEntry)
            val diff = PluginGrantStore.computeUpgradeDiff(baselineGrant, bundle.manifest, verifiedSigner)
            val nextEnabled = computeEnabledAfterChange(
                existing = currentEntry,
                defaultEnable = options.enableOnInstall,
                diff = diff,
                autoGrantUpgradePermissions = options.autoGrantUpgradePermissions,
                nextQuarantineReason = preserveSecurityQuarantineOnly(currentEntry?.quarantineReason)
            )
            val nextQuarantine = preserveSecurityQuarantineOnly(currentEntry?.quarantineReason)
            val nextGeneration = slot.nextGeneration

            val journalEntry = PluginActivationJournalEntry(
                transactionId = UUID.randomUUID().toString(),
                pluginId = pluginId,
                action = PluginInstallAction.ROLLED_BACK,
                status = PluginActivationJournalStatus.PREPARED,
                previousActiveGeneration = slot.active?.generation,
                previousPackageSha256 = slot.active?.packageSha256,
                targetGeneration = nextGeneration,
                targetVersionCode = bundle.manifest.versionCode,
                targetPackageSha256 = bundle.packageSha256,
                targetEnabled = nextEnabled,
                targetRelativePackagePath = targetRecord.relativePackagePath,
                grantAdded = options.autoGrantUpgradePermissions,
                createdAtMs = System.currentTimeMillis()
            )
            generationStore.writeJournal(journalEntry)

            val nextEntries = indexDoc.entries.filterNot { it.pluginId == pluginId } + PluginIndexEntry(
                pluginId = pluginId,
                versionCode = bundle.manifest.versionCode,
                versionName = bundle.manifest.versionName,
                tier = bundle.manifest.tier,
                enabled = nextEnabled,
                packageSha256 = bundle.packageSha256,
                publicKeySha256 = verifiedSigner,
                permissions = bundle.manifest.permissions,
                quarantineReason = nextQuarantine,
                targetProcesses = bundle.manifest.targetProcesses.map { it.name }.sorted()
            )
            writeIndexDocumentLocked(
                PluginIndexDocument(
                    schemaVersion = PluginIndexCodec.CURRENT_SCHEMA_VERSION,
                    revision = nextRevision(indexDoc.revision),
                    entries = nextEntries.sortedBy { it.pluginId }
                )
            )

            grantStore.applyUpgradeGrant(
                manifest = bundle.manifest,
                packageSha256 = bundle.packageSha256,
                verifiedSignerSha256 = verifiedSigner,
                grantAdded = options.autoGrantUpgradePermissions
            )

            val promoted = PluginGenerationRecord(
                pluginId = pluginId,
                generation = nextGeneration,
                versionCode = bundle.manifest.versionCode,
                versionName = bundle.manifest.versionName,
                tier = bundle.manifest.tier,
                packageSha256 = bundle.packageSha256,
                verifiedSignerSha256 = verifiedSigner,
                relativePackagePath = targetRecord.relativePackagePath,
                state = PluginGenerationState.ACTIVE,
                enabledOnCommit = nextEnabled,
                createdAtMs = System.currentTimeMillis()
            )
            val retiredPrior = slot.active
                ?.takeIf { it.packageSha256 != targetRecord.packageSha256 }
                ?.copy(state = PluginGenerationState.RETIRED)
            val remainingHistory = slot.history
                .filterNot { it.packageSha256 == targetRecord.packageSha256 }
                .let { list -> if (retiredPrior != null) listOf(retiredPrior) + list else list }
                .take(PluginGenerationsDocument.MAX_HISTORY_PER_PLUGIN)
            val nextSlot = PluginGenerationSlot(
                pluginId = pluginId,
                nextGeneration = nextGeneration + 1L,
                active = promoted,
                candidate = slot.candidate,
                history = Collections.unmodifiableList(remainingHistory)
            )
            generationStore.writeGenerations(
                PluginGenerationsDocument(
                    schemaVersion = PluginGenerationsDocument.CURRENT_SCHEMA_VERSION,
                    revision = nextRevision(genDoc.revision),
                    slots = Collections.unmodifiableMap(genDoc.slots + (pluginId to nextSlot))
                )
            )
            generationStore.clearJournal()

            PluginInstallOutcome(
                pluginId = pluginId,
                manifest = bundle.manifest,
                packageSha256 = bundle.packageSha256,
                verifiedSignerKeyId = bundle.verifiedSignerKeyId,
                verifiedSignerSha256 = verifiedSigner,
                generation = nextGeneration,
                action = PluginInstallAction.ROLLED_BACK,
                enabledAfterAction = nextEnabled,
                requiresReauthorization = diff.requiresReauthorization && !options.autoGrantUpgradePermissions,
                permissionDiff = diff
            )
        }
    }

    private fun commitVerifiedBundleLocked(
        bundle: VerifiedBilpBundle,
        options: PluginInstallOptions,
        isCandidateCommit: Boolean,
        streamOpener: () -> InputStream
    ): PluginInstallOutcome {
        val pluginId = bundle.manifest.id
        val verifiedSigner = bundle.verifiedPublicKeySha256?.lowercase(Locale.ROOT)
        enforceCapabilityAndModuleCompatibilityLocked(bundle)
        enforceRevocationAdmissionLocked(
            pluginId = pluginId,
            versionCode = bundle.manifest.versionCode,
            packageSha256 = bundle.packageSha256,
            verifiedSignerSha256 = verifiedSigner
        )

        val current = readIndexDocumentStrictLocked()
        val existing = current.entries.firstOrNull { it.pluginId == pluginId }
        val genDoc = generationStore.readGenerationsStrict()
        val slot = genDoc.slots[pluginId] ?: PluginGenerationSlot(pluginId = pluginId)

        if (existing != null) {
            validateUpgradeCompatibilityLocked(
                existing = existing,
                incoming = bundle,
                allowIdentityMigration = options.allowIdentityMigration,
                allowSameVersionSameHash = true
            )
            if (existing.versionCode == bundle.manifest.versionCode &&
                existing.packageSha256 == bundle.packageSha256
            ) {
                // 幂等重装可补写不可变副本，显式选择仅安装时也要保存禁用状态。
                val packagesDir = ensurePackagesDir()
                val targetImmutable = resolveImmutablePackageFileLocked(
                    packagesDir = packagesDir,
                    pluginId = pluginId,
                    versionCode = bundle.manifest.versionCode,
                    packageSha256 = bundle.packageSha256
                )
                if (targetImmutable == null || !SecurePayloadStore.isSafeRegularFile(targetImmutable)) {
                    writeImmutablePackageLocked(
                        pluginId = pluginId,
                        versionCode = bundle.manifest.versionCode,
                        packageSha256 = bundle.packageSha256,
                        streamOpener = streamOpener
                    )
                }
                if (existing.enabled && !options.enableOnInstall) {
                    check(setEnabled(pluginId, false))
                }
                return PluginInstallOutcome(
                    pluginId = pluginId,
                    manifest = bundle.manifest,
                    packageSha256 = bundle.packageSha256,
                    verifiedSignerKeyId = bundle.verifiedSignerKeyId,
                    verifiedSignerSha256 = verifiedSigner,
                    generation = slot.active?.generation ?: 1L,
                    action = PluginInstallAction.IDEMPOTENT_NOOP,
                    enabledAfterAction = existing.enabled && options.enableOnInstall,
                    requiresReauthorization = false,
                    permissionDiff = null
                )
            }
        }

        val action = if (existing == null) PluginInstallAction.INSTALLED else PluginInstallAction.UPGRADED
        val diff: PluginPermissionUpgradeDiff?
        val nextQuarantine: PluginQuarantineReason?
        val nextEnabled: Boolean

        if (existing == null) {
            diff = null
            nextQuarantine = null
            nextEnabled = options.enableOnInstall
        } else {
            val baselineGrant = resolveExistingGrantBaseline(pluginId, existing)
            diff = PluginGrantStore.computeUpgradeDiff(
                existing = baselineGrant,
                incomingManifest = bundle.manifest,
                incomingVerifiedSignerSha256 = verifiedSigner,
                trustedPreviousSignerSha256 = bundle.verifiedRotationProof?.previousPublicKeySha256
            )
            nextQuarantine = preserveSecurityQuarantineOnly(existing.quarantineReason)
            nextEnabled = computeEnabledAfterChange(
                existing = existing,
                defaultEnable = options.enableOnInstall,
                diff = diff,
                autoGrantUpgradePermissions = options.autoGrantUpgradePermissions,
                nextQuarantineReason = nextQuarantine
            )
        }

        val relPath = writeImmutablePackageLocked(
            pluginId = pluginId,
            versionCode = bundle.manifest.versionCode,
            packageSha256 = bundle.packageSha256,
            streamOpener = streamOpener
        )
        val targetGeneration = if (isCandidateCommit && slot.candidate?.packageSha256 == bundle.packageSha256) {
            slot.candidate.generation
        } else {
            slot.nextGeneration
        }

        val journalEntry = PluginActivationJournalEntry(
            transactionId = UUID.randomUUID().toString(),
            pluginId = pluginId,
            action = action,
            status = PluginActivationJournalStatus.PREPARED,
            previousActiveGeneration = slot.active?.generation,
            previousPackageSha256 = slot.active?.packageSha256,
            targetGeneration = targetGeneration,
            targetVersionCode = bundle.manifest.versionCode,
            targetPackageSha256 = bundle.packageSha256,
            targetEnabled = nextEnabled,
            targetRelativePackagePath = relPath,
            grantAdded = options.autoGrantUpgradePermissions,
            rotationPredecessor = bundle.verifiedRotationProof?.previousPublicKeySha256,
            minimumSafeVersion = bundle.verifiedRotationProof?.minSafeVersionCode,
            createdAtMs = System.currentTimeMillis()
        )
        generationStore.writeJournal(journalEntry)

        val nextEntries = current.entries.filterNot { it.pluginId == pluginId } + PluginIndexEntry(
            pluginId = pluginId,
            versionCode = bundle.manifest.versionCode,
            versionName = bundle.manifest.versionName,
            tier = bundle.manifest.tier,
            enabled = nextEnabled,
            packageSha256 = bundle.packageSha256,
            publicKeySha256 = verifiedSigner,
            permissions = bundle.manifest.permissions,
            quarantineReason = nextQuarantine,
            targetProcesses = bundle.manifest.targetProcesses.map { it.name }.sorted()
        )
        writeIndexDocumentLocked(
            PluginIndexDocument(
                schemaVersion = PluginIndexCodec.CURRENT_SCHEMA_VERSION,
                revision = nextRevision(current.revision),
                entries = nextEntries.sortedBy { it.pluginId }
            )
        )

        if (existing == null) {
            if (nextEnabled) {
                grantStore.recordGrant(
                    pluginId = pluginId,
                    versionCode = bundle.manifest.versionCode,
                    packageSha256 = bundle.packageSha256,
                    tier = bundle.manifest.tier,
                    verifiedSignerSha256 = verifiedSigner,
                    permissions = bundle.manifest.permissions
                )
            }
        } else {
            grantStore.applyUpgradeGrant(
                manifest = bundle.manifest,
                packageSha256 = bundle.packageSha256,
                verifiedSignerSha256 = verifiedSigner,
                grantAdded = options.autoGrantUpgradePermissions,
                trustedPreviousSignerSha256 = bundle.verifiedRotationProof?.previousPublicKeySha256
            )
        }

        val promotedRecord = PluginGenerationRecord(
            pluginId = pluginId,
            generation = targetGeneration,
            versionCode = bundle.manifest.versionCode,
            versionName = bundle.manifest.versionName,
            tier = bundle.manifest.tier,
            packageSha256 = bundle.packageSha256,
            verifiedSignerSha256 = verifiedSigner,
            relativePackagePath = relPath,
            state = PluginGenerationState.ACTIVE,
            enabledOnCommit = nextEnabled,
            createdAtMs = System.currentTimeMillis()
        )
        val nextHistory = buildUpdatedHistory(slot.active, slot.history, bundle.packageSha256)
        val nextCandidate = if (slot.candidate?.packageSha256 == bundle.packageSha256) null else slot.candidate
        val nextSlot = PluginGenerationSlot(
            pluginId = pluginId,
            nextGeneration = maxOf(slot.nextGeneration, targetGeneration + 1L),
            active = promotedRecord,
            candidate = nextCandidate,
            history = nextHistory
        )
        val updatedGenDoc = PluginGenerationsDocument(
            schemaVersion = PluginGenerationsDocument.CURRENT_SCHEMA_VERSION,
            revision = nextRevision(genDoc.revision),
            slots = Collections.unmodifiableMap(genDoc.slots + (pluginId to nextSlot))
        )
        generationStore.writeGenerations(updatedGenDoc)
        revocationStore.recordSeenVersion(pluginId, bundle.manifest.versionCode)
        bundle.verifiedRotationProof?.let { proof ->
            revocationStore.raiseMinSafeVersion(pluginId, proof.minSafeVersionCode)
        }
        pruneUnreferencedImmutablePackagesLocked(pluginId, nextSlot)
        deleteLegacyFlatFileIfPresentLocked(pluginId)
        generationStore.clearJournal()

        return PluginInstallOutcome(
            pluginId = pluginId,
            manifest = bundle.manifest,
            packageSha256 = bundle.packageSha256,
            verifiedSignerKeyId = bundle.verifiedSignerKeyId,
            verifiedSignerSha256 = verifiedSigner,
            generation = targetGeneration,
            action = action,
            enabledAfterAction = nextEnabled,
            requiresReauthorization = diff != null && diff.requiresReauthorization && !options.autoGrantUpgradePermissions,
            permissionDiff = diff
        )
    }

    fun uninstall(pluginId: String, expectedPackageSha256: String? = null): Boolean = withRepoLock(createLockDir = true) {
        if (!isValidPluginId(pluginId)) return@withRepoLock false
        recoverPendingJournalLocked()
        val current = readIndexDocumentStrictLocked()
        val indexed = current.entries.firstOrNull { it.pluginId == pluginId }
        if (expectedPackageSha256 != null && indexed?.packageSha256 != expectedPackageSha256) return@withRepoLock false
        val removedFromIndex = indexed != null

        val packagesDir = ensurePackagesDir()
        var deletedFiles = false
        resolveLegacyPackageFileLocked(packagesDir, pluginId)?.let { legacy ->
            if (SecurePayloadStore.isSafeRegularFile(legacy)) {
                deletedFiles = runCatching { Files.deleteIfExists(legacy.toPath()) }.getOrDefault(false) || deletedFiles
            }
        }
        val pluginGenDir = File(packagesDir, pluginId)
        if (Files.exists(pluginGenDir.toPath(), NOFOLLOW_LINKS)) {
            if (SecurePayloadStore.isSafeDirectory(pluginGenDir, expectedParent = packagesDir)) {
                pluginGenDir.listFiles()?.forEach { child ->
                    if (!Files.isSymbolicLink(child.toPath()) && SecurePayloadStore.isSafeRegularFile(child)) {
                        if (runCatching { Files.deleteIfExists(child.toPath()) }.getOrDefault(false)) {
                            deletedFiles = true
                        }
                    }
                }
                runCatching { Files.deleteIfExists(pluginGenDir.toPath()) }
            }
        }

        if (removedFromIndex) {
            writeIndexDocumentLocked(
                PluginIndexDocument(
                    schemaVersion = PluginIndexCodec.CURRENT_SCHEMA_VERSION,
                    revision = nextRevision(current.revision),
                    entries = current.entries.filterNot { it.pluginId == pluginId }
                )
            )
        }
        val genDoc = generationStore.readGenerationsStrict()
        if (genDoc.slots.containsKey(pluginId)) {
            generationStore.writeGenerations(
                PluginGenerationsDocument(
                    schemaVersion = PluginGenerationsDocument.CURRENT_SCHEMA_VERSION,
                    revision = nextRevision(genDoc.revision),
                    slots = Collections.unmodifiableMap(genDoc.slots - pluginId)
                )
            )
        }
        // 清理授予的权限记录，但绝不清除 revocationStore 中的撤销 tombstone 与反回放记录。
        grantStore.revokeGrant(pluginId)
        removedFromIndex || deletedFiles
    }

    enum class ToggleResult { APPLIED, AUTHORIZATION_REQUIRED, QUARANTINED, REJECTED }

    data class PermissionState(
        val entry: PluginIndexEntry,
        val requestedPermissions: Set<PluginPermission>,
        val grantedPermissions: Set<PluginPermission>,
        val canAuthorize: Boolean,
        val canRevoke: Boolean
    )

    fun permissionStates(): List<PermissionState> = withRepoLock(createLockDir = false) {
        val entries = readIndexDocumentStrictLocked().entries
        val grants = grantStore.readDocument().records
        entries.map { entry ->
            val requested = PluginGrantStore.expandPermissionClosure(entry.permissions)
            val grant = grants[entry.pluginId] ?: legacyGrantFor(entry)
            val granted = grant?.takeIf { it.matches(entry) }?.grantedPermissions
                ?.intersect(requested).orEmpty()
            PermissionState(
                entry = entry,
                requestedPermissions = requested,
                grantedPermissions = granted,
                canAuthorize = entry.quarantineReason == null && !granted.containsAll(requested) &&
                    !isAdmissionBlockedLocked(entry),
                canRevoke = granted.isNotEmpty()
            )
        }
    }

    fun setEnabled(pluginId: String, enabled: Boolean): Boolean =
        setEnabledWithResult(pluginId, enabled) == ToggleResult.APPLIED

    fun setEnabledWithResult(
        pluginId: String,
        enabled: Boolean,
        expectedPackageSha256: String? = null
    ): ToggleResult = withRepoLock(createLockDir = true) {
        if (!isValidPluginId(pluginId)) return@withRepoLock ToggleResult.REJECTED
        recoverPendingJournalLocked()
        val current = readIndexDocumentStrictLocked()
        val target = current.entries.firstOrNull { it.pluginId == pluginId }
            ?: return@withRepoLock ToggleResult.REJECTED
        if (expectedPackageSha256 != null && expectedPackageSha256 != target.packageSha256) {
            return@withRepoLock ToggleResult.REJECTED
        }
        if (enabled) {
            if (target.quarantineReason != null) return@withRepoLock ToggleResult.QUARANTINED
            if (isAdmissionBlockedLocked(target)) return@withRepoLock ToggleResult.REJECTED
            if (!hasRequiredGrantLocked(target)) {
                return@withRepoLock ToggleResult.AUTHORIZATION_REQUIRED
            }
        }
        if (target.enabled == enabled) return@withRepoLock ToggleResult.APPLIED
        writeChangedEntryLocked(current, target.copy(enabled = enabled))
        ToggleResult.APPLIED
    }

    private fun writeChangedEntryLocked(current: PluginIndexDocument, updated: PluginIndexEntry) {
        writeIndexDocumentLocked(
            PluginIndexDocument(
                schemaVersion = PluginIndexCodec.CURRENT_SCHEMA_VERSION,
                revision = nextRevision(current.revision),
                entries = current.entries.map { if (it.pluginId == updated.pluginId) updated else it }
            )
        )
    }

    fun needsAuthorizationToEnable(pluginId: String): Boolean = withRepoLock(createLockDir = false) {
        if (!isValidPluginId(pluginId)) return@withRepoLock false
        recoverPendingJournalLocked()
        val entry = readIndexDocumentStrictLocked().entries.firstOrNull { it.pluginId == pluginId }
            ?: return@withRepoLock false
        entry.quarantineReason == null && !isAdmissionBlockedLocked(entry) && !hasRequiredGrantLocked(entry)
    }

    private fun isAdmissionBlockedLocked(entry: PluginIndexEntry): Boolean =
        revocationStore.evaluateAdmission(
            pluginId = entry.pluginId,
            versionCode = entry.versionCode,
            packageSha256 = entry.packageSha256,
            verifiedSignerSha256 = entry.publicKeySha256
        ) is RevocationCheckResult.Blocked

    private fun hasRequiredGrantLocked(entry: PluginIndexEntry): Boolean {
        val required = PluginGrantStore.expandPermissionClosure(entry.permissions)
        if (required.isEmpty()) return true
        val grant = grantStore.grantFor(entry.pluginId) ?: return false
        return grant.matches(entry) && grant.grantedPermissions.containsAll(required)
    }

    private fun PluginPermissionGrantRecord.matches(entry: PluginIndexEntry): Boolean =
        verifiedSignerSha256 == entry.publicKeySha256?.lowercase(Locale.ROOT) && tier == entry.tier

    fun authorizeAndEnable(
        pluginId: String,
        hostVersionCode: Long,
        apiLevel: Int = PluginApiVersion.CURRENT_API_LEVEL,
        expectedPackageSha256: String? = null
    ): Result<PluginIndexEntry> =
        authorizeInstalled(pluginId, hostVersionCode, apiLevel, expectedPackageSha256, enable = true)

    fun authorizeInstalledPermissions(
        pluginId: String,
        hostVersionCode: Long,
        expectedPackageSha256: String
    ): Result<PluginIndexEntry> = authorizeInstalled(
        pluginId, hostVersionCode, PluginApiVersion.CURRENT_API_LEVEL, expectedPackageSha256, enable = false
    )

    private fun authorizeInstalled(
        pluginId: String,
        hostVersionCode: Long,
        apiLevel: Int,
        expectedPackageSha256: String?,
        enable: Boolean
    ): Result<PluginIndexEntry> = runCatching {
        withRepoLock(createLockDir = true) {
            require(isValidPluginId(pluginId)) { "Invalid pluginId '$pluginId'" }
            recoverPendingJournalLocked()
            val current = readIndexDocumentStrictLocked()
            val entry = current.entries.firstOrNull { it.pluginId == pluginId }
                ?: throw IllegalStateException("Plugin '$pluginId' is not installed")
            require(expectedPackageSha256 == null || expectedPackageSha256 == entry.packageSha256) {
                "Package changed since review"
            }
            if (entry.quarantineReason != null) {
                throw PluginInstallRejectedException(
                    PluginInstallRejectReason.REVOKED_PLUGIN,
                    "Quarantined plugin '$pluginId' cannot be authorized without clearing quarantine"
                )
            }
            enforceRevocationAdmissionLocked(
                pluginId = entry.pluginId,
                versionCode = entry.versionCode,
                packageSha256 = entry.packageSha256,
                verifiedSignerSha256 = entry.publicKeySha256
            )
            val pkgFile = resolveVerifiedEntryFileLocked(entry)
                ?: throw BilpVerifyException(
                    PluginQuarantineReason.INVALID_PACKAGE,
                    "Missing or tampered package file"
                )
            val verified = BilpPackageVerifier.verify(
                packageFile = pkgFile,
                hostVersionCode = hostVersionCode,
                signerRegistry = signerRegistry,
                apiLevel = apiLevel,
                allowExternalSelfSigned = allowExternalSelfSigned,
                revokedSignerSha256 = currentRevokedSigners()
            )
            if (verified.packageSha256 != entry.packageSha256) {
                throw BilpVerifyException(
                    PluginQuarantineReason.SIGNATURE_MISMATCH,
                    "Package sha256 mismatch while authorizing '$pluginId'"
                )
            }
            val verifiedSigner = verified.verifiedPublicKeySha256?.lowercase(Locale.ROOT)
            if (verifiedSigner != entry.publicKeySha256?.lowercase(Locale.ROOT)) {
                throw PluginInstallRejectedException(
                    PluginInstallRejectReason.SIGNER_MISMATCH,
                    "Verified signer mismatch while authorizing '$pluginId'"
                )
            }
            val manifest = verified.manifest
            if (manifest.id != entry.pluginId || manifest.versionCode != entry.versionCode ||
                manifest.versionName != entry.versionName || manifest.tier != entry.tier ||
                manifest.permissions != entry.permissions
            ) {
                throw BilpVerifyException(
                    PluginQuarantineReason.INVALID_PACKAGE,
                    "Verified manifest does not match the recorded review for '$pluginId'"
                )
            }
            grantStore.recordGrant(
                pluginId = pluginId,
                versionCode = manifest.versionCode,
                packageSha256 = verified.packageSha256,
                tier = manifest.tier,
                verifiedSignerSha256 = verifiedSigner,
                permissions = manifest.permissions
            )
            if (!enable || entry.enabled) return@withRepoLock entry
            entry.copy(enabled = true).also { writeChangedEntryLocked(current, it) }
        }
    }

    fun revokeAuthorization(
        pluginId: String,
        expectedPackageSha256: String
    ): Result<PluginIndexEntry> = runCatching {
        withRepoLock(createLockDir = true) {
            require(isValidPluginId(pluginId)) { "Invalid pluginId '$pluginId'" }
            recoverPendingJournalLocked()
            val current = readIndexDocumentStrictLocked()
            val entry = current.entries.firstOrNull { it.pluginId == pluginId }
                ?: throw IllegalStateException("Plugin '$pluginId' is not installed")
            require(expectedPackageSha256 == entry.packageSha256) { "Package changed since review" }

            val hasStoredGrant = grantStore.grantFor(pluginId) != null
            // 先禁用启动索引，授予记录删除失败或中断时宿主也不会重新加载该插件。
            val disabled = if (entry.enabled) {
                entry.copy(enabled = false).also { writeChangedEntryLocked(current, it) }
            } else {
                entry
            }
            if (hasStoredGrant) grantStore.revokeGrant(pluginId)
            disabled
        }
    }

    fun markQuarantined(pluginId: String, reason: PluginQuarantineReason): Boolean = withRepoLock(createLockDir = true) {
        if (!isValidPluginId(pluginId)) return@withRepoLock false
        recoverPendingJournalLocked()
        val current = readIndexDocumentStrictLocked()
        if (current.entries.none { it.pluginId == pluginId }) return@withRepoLock false
        val updated = current.entries.map { entry ->
            if (entry.pluginId == pluginId) {
                entry.copy(enabled = false, quarantineReason = reason)
            } else {
                entry
            }
        }
        writeIndexDocumentLocked(
            PluginIndexDocument(
                schemaVersion = PluginIndexCodec.CURRENT_SCHEMA_VERSION,
                revision = nextRevision(current.revision),
                entries = updated
            )
        )
        true
    }

    fun clearFaultQuarantine(
        pluginId: String,
        hostVersionCode: Long,
        enableAfterClear: Boolean = true,
        apiLevel: Int = PluginApiVersion.CURRENT_API_LEVEL,
        expectedPackageSha256: String? = null
    ): Result<PluginIndexEntry> = runCatching {
        withRepoLock(createLockDir = true) {
            require(isValidPluginId(pluginId)) { "Invalid pluginId '$pluginId'" }
            recoverPendingJournalLocked()
            val current = readIndexDocumentStrictLocked()
            val entry = current.entries.firstOrNull { it.pluginId == pluginId }
                ?: throw IllegalStateException("Plugin '$pluginId' is not installed")
            require(expectedPackageSha256 == null || expectedPackageSha256 == entry.packageSha256) {
                "Package changed since review"
            }
            if (entry.quarantineReason != null && !isRecoverableFaultReason(entry.quarantineReason)) {
                throw PluginInstallRejectedException(
                    PluginInstallRejectReason.REVOKED_PLUGIN,
                    "Security quarantine '${entry.quarantineReason}' cannot be cleared as fault"
                )
            }
            enforceRevocationAdmissionLocked(
                pluginId = entry.pluginId,
                versionCode = entry.versionCode,
                packageSha256 = entry.packageSha256,
                verifiedSignerSha256 = entry.publicKeySha256
            )
            val pkgFile = resolveVerifiedEntryFileLocked(entry)
                ?: throw BilpVerifyException(PluginQuarantineReason.INVALID_PACKAGE, "Missing or tampered package file")
            val verified = BilpPackageVerifier.verify(
                packageFile = pkgFile,
                hostVersionCode = hostVersionCode,
                signerRegistry = signerRegistry,
                apiLevel = apiLevel,
                allowExternalSelfSigned = allowExternalSelfSigned,
                revokedSignerSha256 = currentRevokedSigners()
            )
            if (verified.packageSha256 != entry.packageSha256) {
                throw BilpVerifyException(
                    PluginQuarantineReason.SIGNATURE_MISMATCH,
                    "Package sha256 mismatch while clearing quarantine"
                )
            }
            val nextEntry = entry.copy(
                enabled = enableAfterClear && hasRequiredGrantLocked(entry),
                quarantineReason = null,
                quarantineResetEpoch = entry.quarantineResetEpoch + 1L
            )
            val updated = current.entries.map { if (it.pluginId == pluginId) nextEntry else it }
            writeIndexDocumentLocked(
                PluginIndexDocument(
                    schemaVersion = PluginIndexCodec.CURRENT_SCHEMA_VERSION,
                    revision = nextRevision(current.revision),
                    entries = updated
                )
            )
            nextEntry
        }
    }

    fun revokePlugin(
        pluginId: String,
        source: PluginRevocationSource,
        reason: PluginQuarantineReason = PluginQuarantineReason.PERMISSION_DENIED,
        evidenceCode: PluginMaliciousEvidenceCode? = null,
        revokeActivePackageHash: Boolean = false
    ) = withRepoLock(createLockDir = true) {
        require(isValidPluginId(pluginId)) { "Invalid pluginId '$pluginId'" }
        recoverPendingJournalLocked()
        val current = readIndexDocumentStrictLocked()
        val entry = current.entries.firstOrNull { it.pluginId == pluginId }
        revocationStore.revokePlugin(
            pluginId = pluginId,
            signerSha256 = entry?.publicKeySha256,
            packageSha256 = entry?.packageSha256,
            source = source,
            reason = reason,
            evidenceCode = evidenceCode
        )
        if (revokeActivePackageHash && entry != null) {
            revocationStore.revokePackage(
                packageSha256 = entry.packageSha256,
                pluginId = pluginId,
                signerSha256 = entry.publicKeySha256,
                source = source,
                reason = reason,
                evidenceCode = evidenceCode,
                enqueueOutbox = false
            )
        }
        grantStore.revokeGrant(pluginId)
        if (entry != null) {
            val updated = current.entries.map { item ->
                if (item.pluginId == pluginId) item.copy(enabled = false, quarantineReason = reason) else item
            }
            writeIndexDocumentLocked(
                PluginIndexDocument(
                    schemaVersion = PluginIndexCodec.CURRENT_SCHEMA_VERSION,
                    revision = nextRevision(current.revision),
                    entries = updated
                )
            )
        }
    }

    fun revokePublisher(
        signerSha256: String,
        source: PluginRevocationSource,
        reason: PluginQuarantineReason = PluginQuarantineReason.SIGNATURE_MISMATCH,
        evidenceCode: PluginMaliciousEvidenceCode? = null
    ) = withRepoLock(createLockDir = true) {
        val normalizedSigner = signerSha256.trim().lowercase(Locale.ROOT)
        recoverPendingJournalLocked()
        revocationStore.revokeSigner(
            signerSha256 = normalizedSigner,
            source = source,
            reason = reason,
            evidenceCode = evidenceCode
        )
        grantStore.revokeBySigner(normalizedSigner)
        val current = readIndexDocumentStrictLocked()
        var touched = false
        val updated = current.entries.map { item ->
            if (item.publicKeySha256?.lowercase(Locale.ROOT) == normalizedSigner) {
                touched = true
                item.copy(enabled = false, quarantineReason = reason)
            } else {
                item
            }
        }
        if (touched) {
            writeIndexDocumentLocked(
                PluginIndexDocument(
                    schemaVersion = PluginIndexCodec.CURRENT_SCHEMA_VERSION,
                    revision = nextRevision(current.revision),
                    entries = updated
                )
            )
        }
    }

    fun exportIndexDocument(): PluginIndexDocument = withRepoLock(createLockDir = false) {
        readIndexDocumentStrictLocked()
    }

    fun exportGenerationsDocument(): PluginGenerationsDocument = withRepoLock(createLockDir = false) {
        recoverPendingJournalLocked()
        generationStore.readGenerationsStrict()
    }

    fun recoverPendingTransactions() = withRepoLock(createLockDir = false) {
        recoverPendingJournalLocked()
    }

    fun exportIndexJson(): String = PluginIndexCodec.encodeJson(exportIndexDocument())

    fun currentRemoteDigest(): String = PluginIndexCodec.expectedRemoteDigest(exportIndexDocument())

    data class InstalledPackageSnapshot(
        val entry: PluginIndexEntry?,
        val packageFile: File?
    )

    /**
     * 在单次仓库锁内原子读取目标插件索引条目与候选路径，锁外校验文件摘要：
     * - 确认未安装或包文件缺失时返回 `InstalledPackageSnapshot(entry, null)` / `(null, null)`；
     * - 仓库锁超时、索引损坏或已有包文件读取 I/O 异常直接向上抛出，避免调用方误判为未安装。
     */
    fun readInstalledPackageSnapshot(pluginId: String): InstalledPackageSnapshot {
        val lookup = withRepoLock(createLockDir = false) {
            if (!isValidPluginId(pluginId)) return@withRepoLock null
            val doc = readIndexDocumentStrictLocked()
            val entry = doc.entries.firstOrNull { it.pluginId == pluginId } ?: return@withRepoLock null
            CandidatePackageLookup(entry, collectCandidatePackageFilesLocked(entry))
        } ?: return InstalledPackageSnapshot(entry = null, packageFile = null)
        val file = verifyCandidatePackageFileStrict(lookup.entry, lookup.candidates)
        return InstalledPackageSnapshot(entry = lookup.entry, packageFile = file)
    }

    fun installedPackageFile(pluginId: String): File? = withRepoLock(createLockDir = false) {
        if (!isValidPluginId(pluginId)) return@withRepoLock null
        val doc = readIndexDocumentStrictLocked()
        val entry = doc.entries.firstOrNull { it.pluginId == pluginId } ?: return@withRepoLock null
        resolveVerifiedEntryFileLocked(entry)
    }

    fun verifiedSettingsSchema(
        pluginId: String,
        digest: String,
        hostVersionCode: Long,
        apiLevel: Int = PluginApiVersion.CURRENT_API_LEVEL
    ): com.bilab.plugin.api.model.PluginSettingSchema? = runCatching {
        exportablePackageFile(pluginId)
            ?.takeIf { (entry, _) -> entry.packageSha256 == digest }
            ?.let { (_, file) ->
                BilpPackageVerifier.verify(
                    packageFile = file,
                    hostVersionCode = hostVersionCode,
                    signerRegistry = signerRegistry,
                    apiLevel = apiLevel,
                    allowExternalSelfSigned = allowExternalSelfSigned,
                    revokedSignerSha256 = currentRevokedSigners()
                ).takeIf { it.packageSha256 == digest }?.settingsSchema
            }
    }.getOrNull()

    private data class CandidatePackageLookup(
        val entry: PluginIndexEntry,
        val candidates: List<File>
    )

    fun exportablePackageFile(pluginId: String): Pair<PluginIndexEntry, File>? {
        val lookup = withRepoLock(createLockDir = false) {
            if (!isValidPluginId(pluginId)) return@withRepoLock null
            val doc = readIndexDocumentStrictLocked()
            val entry = doc.entries.firstOrNull { it.pluginId == pluginId } ?: return@withRepoLock null
            if (entry.quarantineReason != null) return@withRepoLock null
            val admission = revocationStore.evaluateAdmission(
                pluginId = entry.pluginId,
                versionCode = entry.versionCode,
                packageSha256 = entry.packageSha256,
                verifiedSignerSha256 = entry.publicKeySha256
            )
            if (admission is RevocationCheckResult.Blocked) return@withRepoLock null
            CandidatePackageLookup(entry, collectCandidatePackageFilesLocked(entry))
        } ?: return null
        val file = verifyCandidatePackageFile(lookup.entry, lookup.candidates) ?: return null
        return lookup.entry to file
    }

    fun verifiedPackageFile(pluginId: String): File? {
        val lookup = withRepoLock(createLockDir = false) {
            if (!isValidPluginId(pluginId)) return@withRepoLock null
            val doc = readIndexDocumentStrictLocked()
            val entry = doc.entries.firstOrNull { it.pluginId == pluginId } ?: return@withRepoLock null
            if (!entry.enabled || entry.quarantineReason != null) return@withRepoLock null
            val admission = revocationStore.evaluateAdmission(
                pluginId = entry.pluginId,
                versionCode = entry.versionCode,
                packageSha256 = entry.packageSha256,
                verifiedSignerSha256 = entry.publicKeySha256
            )
            if (admission is RevocationCheckResult.Blocked) return@withRepoLock null
            CandidatePackageLookup(entry, collectCandidatePackageFilesLocked(entry))
        } ?: return null
        return verifyCandidatePackageFile(lookup.entry, lookup.candidates)
    }

    fun openVerifiedPackageStream(pluginId: String): InputStream? {
        val file = verifiedPackageFile(pluginId) ?: return null
        return runCatching { Files.newInputStream(file.toPath(), NOFOLLOW_LINKS) }.getOrNull()
    }

    private fun collectCandidatePackageFilesLocked(entry: PluginIndexEntry): List<File> {
        val packagesDir = existingSafePackagesDirLocked() ?: return emptyList()
        return listOfNotNull(
            resolveImmutablePackageFileLocked(packagesDir, entry.pluginId, entry.versionCode, entry.packageSha256),
            resolveLegacyPackageFileLocked(packagesDir, entry.pluginId)
        )
    }

    private fun resolveVerifiedEntryFileLocked(entry: PluginIndexEntry): File? =
        verifyCandidatePackageFile(entry, collectCandidatePackageFilesLocked(entry))

    private fun verifyCandidatePackageFileStrict(entry: PluginIndexEntry, candidates: List<File>): File? {
        var lastIoFailure: Throwable? = null
        for (candidate in candidates) {
            val path = candidate.toPath()
            if (!Files.exists(path, NOFOLLOW_LINKS)) continue
            if (!SecurePayloadStore.isSafeRegularFile(candidate)) continue
            val actual = try {
                Files.newInputStream(path, NOFOLLOW_LINKS).use { input ->
                    SecurePayloadStore.digestStream(input, maxBytes = BilpPackageBudgets.MAX_V2_PACKAGE_BYTES)
                }
            } catch (err: PayloadVerifyException) {
                if (err.code == "cancelled") {
                    lastIoFailure = err
                }
                continue
            } catch (err: IOException) {
                lastIoFailure = err
                continue
            }
            if (actual.sha256 == entry.packageSha256) {
                return candidate
            }
        }
        if (lastIoFailure != null) throw lastIoFailure
        return null
    }

    private fun verifyCandidatePackageFile(entry: PluginIndexEntry, candidates: List<File>): File? {
        for (candidate in candidates) {
            if (!SecurePayloadStore.isSafeRegularFile(candidate)) continue
            val actual = runCatching {
                Files.newInputStream(candidate.toPath(), NOFOLLOW_LINKS).use { input ->
                    SecurePayloadStore.digestStream(input, maxBytes = BilpPackageBudgets.MAX_V2_PACKAGE_BYTES)
                }
            }.getOrNull() ?: continue
            if (actual.sha256 == entry.packageSha256) {
                return candidate
            }
        }
        return null
    }

    private fun currentRevokedSigners(): Set<String> =
        revocationStore.readDocument().revokedSignerKeyHashes.keys

    private fun enforceCapabilityAndModuleCompatibilityLocked(bundle: VerifiedBilpBundle) {
        val pluginId = bundle.manifest.id
        val currentModuleVersion = BuildConfig.VERSION_CODE.toLong()
        if (bundle.minModuleVersionCode > 0L && currentModuleVersion < bundle.minModuleVersionCode) {
            throw PluginInstallRejectedException(
                PluginInstallRejectReason.MODULE_VERSION_INCOMPATIBLE,
                "Plugin '$pluginId' requires module version >= ${bundle.minModuleVersionCode}, current=$currentModuleVersion"
            )
        }
        val unsupportedMandatory = HostCapabilityCatalog.unsupportedMandatoryRequirements(bundle.manifest.requires)
        if (unsupportedMandatory.isNotEmpty()) {
            throw PluginInstallRejectedException(
                PluginInstallRejectReason.UNSUPPORTED_CAPABILITY,
                "Plugin '$pluginId' requires unsupported capabilities: ${unsupportedMandatory.joinToString(", ") { it.capabilityId }}"
            )
        }
    }

    private fun enforceRevocationAdmissionLocked(
        pluginId: String,
        versionCode: Int,
        packageSha256: String,
        verifiedSignerSha256: String?
    ) {
        when (val result = revocationStore.evaluateAdmission(pluginId, versionCode, packageSha256, verifiedSignerSha256)) {
            is RevocationCheckResult.Allowed -> Unit
            is RevocationCheckResult.Blocked -> throw PluginInstallRejectedException(result.rejectReason, result.detail)
        }
    }

    private fun validateUpgradeCompatibilityLocked(
        existing: PluginIndexEntry,
        incoming: VerifiedBilpBundle,
        allowIdentityMigration: Boolean,
        allowSameVersionSameHash: Boolean
    ) {
        val pluginId = incoming.manifest.id
        if (incoming.manifest.versionCode == existing.versionCode) {
            if (incoming.packageSha256 == existing.packageSha256 && allowSameVersionSameHash) {
                return
            }
            throw PluginInstallRejectedException(
                PluginInstallRejectReason.SAME_VERSION_DIFFERENT_PACKAGE,
                "Same versionCode=${existing.versionCode} with different package digest for '$pluginId'"
            )
        }
        if (incoming.manifest.versionCode < existing.versionCode) {
            throw PluginInstallRejectedException(
                PluginInstallRejectReason.DOWNGRADE_REJECTED,
                "Downgrade rejected for '$pluginId': ${incoming.manifest.versionCode} < ${existing.versionCode}"
            )
        }
        if (existing.tier != incoming.manifest.tier && !allowIdentityMigration) {
            throw PluginInstallRejectedException(
                PluginInstallRejectReason.TIER_MISMATCH,
                "Tier change from ${existing.tier} to ${incoming.manifest.tier} requires explicit migration"
            )
        }
        val existingSigner = existing.publicKeySha256?.lowercase(Locale.ROOT)
        if (!incoming.continuesSigner(existingSigner) && !allowIdentityMigration) {
            throw PluginInstallRejectedException(
                PluginInstallRejectReason.SIGNER_MISMATCH,
                "Signer continuity broken for '$pluginId'"
            )
        }
    }

    private fun resolveExistingGrantBaseline(
        pluginId: String,
        existing: PluginIndexEntry?
    ): PluginPermissionGrantRecord? = grantStore.grantFor(pluginId) ?: legacyGrantFor(existing)

    private fun preserveSecurityQuarantineOnly(reason: PluginQuarantineReason?): PluginQuarantineReason? =
        reason?.takeUnless(::isRecoverableFaultReason)

    private fun computeEnabledAfterChange(
        existing: PluginIndexEntry?,
        defaultEnable: Boolean,
        diff: PluginPermissionUpgradeDiff,
        autoGrantUpgradePermissions: Boolean,
        nextQuarantineReason: PluginQuarantineReason?
    ): Boolean {
        if (nextQuarantineReason != null) return false
        val baseEnabled = defaultEnable && existing?.enabled != false
        if (!baseEnabled) return false
        if (diff.requiresReauthorization && !autoGrantUpgradePermissions) return false
        return true
    }

    private fun buildUpdatedHistory(
        previousActive: PluginGenerationRecord?,
        existingHistory: List<PluginGenerationRecord>,
        promotedSha256: String
    ): List<PluginGenerationRecord> {
        val demoted = previousActive
            ?.takeIf { it.packageSha256 != promotedSha256 }
            ?.copy(state = PluginGenerationState.PREVIOUS_GOOD)
        val filtered = existingHistory.filter {
            it.packageSha256 != promotedSha256 && it.packageSha256 != previousActive?.packageSha256
        }
        return Collections.unmodifiableList(
            ((listOfNotNull(demoted) + filtered)).take(PluginGenerationsDocument.MAX_HISTORY_PER_PLUGIN)
        )
    }

    private fun writeImmutablePackageLocked(
        pluginId: String,
        versionCode: Int,
        packageSha256: String,
        streamOpener: () -> InputStream
    ): String {
        val packagesDir = ensurePackagesDir()
        val pluginDir = SecurePayloadStore.prepareDirectory(
            root = packagesDir,
            relativePath = pluginId,
            enforcePermissions = enforcePosixPermissions
        ).getOrElse { err ->
            throw PluginInstallRejectedException(
                PluginInstallRejectReason.UNSAFE_PATH,
                "Failed to prepare generation package dir for '$pluginId': ${err.message}"
            )
        }
        val fileName = immutableFileName(versionCode, packageSha256)
        val target = resolveImmutablePackageFileLocked(packagesDir, pluginId, versionCode, packageSha256)
            ?: throw PluginInstallRejectedException(
                PluginInstallRejectReason.UNSAFE_PATH,
                "Unsafe immutable package destination for '$pluginId'"
            )
        val expectedSize = streamOpener().use { input ->
            SecurePayloadStore.digestStream(input, maxBytes = BilpPackageBudgets.MAX_V2_PACKAGE_BYTES).size
        }
        SecurePayloadStore.installVerified(
            directory = pluginDir,
            targetFileName = fileName,
            expectedSize = expectedSize,
            expectedSha256 = packageSha256,
            input = streamOpener,
            enforcePermissions = enforcePosixPermissions,
            fileMode = SecurePayloadStore.MODE_FILE_READONLY,
            publicationLock = repoLock
        ).getOrThrow()
        check(target.canonicalFile.toPath().parent == pluginDir.canonicalFile.toPath())
        return "$pluginId/$fileName"
    }

    private fun pruneUnreferencedImmutablePackagesLocked(pluginId: String, slot: PluginGenerationSlot) {
        val packagesDir = existingSafePackagesDirLocked() ?: return
        val pluginDir = File(packagesDir, pluginId)
        if (!SecurePayloadStore.isSafeDirectory(pluginDir, expectedParent = packagesDir)) return
        val retainedNames = buildSet {
            slot.active?.let { add(immutableFileName(it.versionCode, it.packageSha256)) }
            slot.candidate?.let { add(immutableFileName(it.versionCode, it.packageSha256)) }
            slot.history.forEach { add(immutableFileName(it.versionCode, it.packageSha256)) }
        }
        pluginDir.listFiles()?.forEach { child ->
            if (!Files.isSymbolicLink(child.toPath()) &&
                SecurePayloadStore.isSafeRegularFile(child) &&
                child.name !in retainedNames
            ) {
                runCatching { Files.deleteIfExists(child.toPath()) }
            }
        }
    }

    private fun deleteLegacyFlatFileIfPresentLocked(pluginId: String) {
        val packagesDir = existingSafePackagesDirLocked() ?: return
        val legacy = resolveLegacyPackageFileLocked(packagesDir, pluginId) ?: return
        if (SecurePayloadStore.isSafeRegularFile(legacy)) {
            runCatching { Files.deleteIfExists(legacy.toPath()) }
        }
    }

    private fun recoverPendingJournalLocked() {
        val journal = generationStore.readJournalStrict() ?: return
        if (journal.status != PluginActivationJournalStatus.PREPARED) {
            generationStore.clearJournal()
            return
        }
        val indexDoc = readIndexDocumentStrictLocked()
        val activeEntry = indexDoc.entries.firstOrNull { it.pluginId == journal.pluginId }
        val genDoc = generationStore.readGenerationsStrict()
        val slot = genDoc.slots[journal.pluginId] ?: PluginGenerationSlot(pluginId = journal.pluginId)
        if (activeEntry != null && activeEntry.packageSha256 == journal.targetPackageSha256) {
            // 提交点 plugin_index.json 已切换，前滚补齐 plugin_generations.json 与版本下限。
            val alreadySynced = slot.active?.packageSha256 == journal.targetPackageSha256 &&
                slot.active.generation == journal.targetGeneration
            val syncedSlot = if (!alreadySynced) {
                val promoted = PluginGenerationRecord(
                    pluginId = journal.pluginId,
                    generation = journal.targetGeneration,
                    versionCode = journal.targetVersionCode,
                    versionName = activeEntry.versionName,
                    tier = activeEntry.tier,
                    packageSha256 = journal.targetPackageSha256,
                    verifiedSignerSha256 = activeEntry.publicKeySha256,
                    relativePackagePath = journal.targetRelativePackagePath,
                    state = PluginGenerationState.ACTIVE,
                    enabledOnCommit = journal.targetEnabled,
                    createdAtMs = journal.createdAtMs
                )
                val nextHistory = if (journal.action == PluginInstallAction.ROLLED_BACK) {
                    val retiredPrior = slot.active
                        ?.takeIf { it.packageSha256 != promoted.packageSha256 }
                        ?.copy(state = PluginGenerationState.RETIRED)
                    Collections.unmodifiableList(
                        slot.history
                            .filterNot { it.packageSha256 == promoted.packageSha256 }
                            .let { list -> if (retiredPrior != null) listOf(retiredPrior) + list else list }
                            .take(PluginGenerationsDocument.MAX_HISTORY_PER_PLUGIN)
                    )
                } else {
                    buildUpdatedHistory(slot.active, slot.history, promoted.packageSha256)
                }
                val nextCandidate = slot.candidate?.takeUnless { it.packageSha256 == promoted.packageSha256 }
                PluginGenerationSlot(
                    pluginId = journal.pluginId,
                    nextGeneration = maxOf(slot.nextGeneration, journal.targetGeneration + 1L),
                    active = promoted,
                    candidate = nextCandidate,
                    history = nextHistory
                ).also { nextSlot ->
                    generationStore.writeGenerations(
                        PluginGenerationsDocument(
                            schemaVersion = PluginGenerationsDocument.CURRENT_SCHEMA_VERSION,
                            revision = nextRevision(genDoc.revision),
                            slots = Collections.unmodifiableMap(genDoc.slots + (journal.pluginId to nextSlot))
                        )
                    )
                }
            } else {
                slot
            }
            replayCommittedGrant(journal, activeEntry)
            journal.minimumSafeVersion?.let { revocationStore.raiseMinSafeVersion(journal.pluginId, it) }
            revocationStore.recordSeenVersion(journal.pluginId, journal.targetVersionCode)
            pruneUnreferencedImmutablePackagesLocked(journal.pluginId, syncedSlot)
            deleteLegacyFlatFileIfPresentLocked(journal.pluginId)
        } else {
            // 提交点尚未切换：清理未提交前提前写入的不可变包文件。
            pruneUnreferencedImmutablePackagesLocked(journal.pluginId, slot)
        }
        generationStore.clearJournal()
    }

    private fun replayCommittedGrant(journal: PluginActivationJournalEntry, entry: PluginIndexEntry) {
        if (grantStore.grantFor(entry.pluginId)?.packageSha256 == entry.packageSha256) return
        if (journal.action == PluginInstallAction.INSTALLED) {
            if (entry.enabled) grantStore.recordGrant(entry.pluginId, entry.versionCode, entry.packageSha256,
                entry.tier, entry.publicKeySha256, entry.permissions)
            return
        }
        val grantAdded = journal.grantAdded ?: false
        val manifest = PluginManifest(id = entry.pluginId, versionCode = entry.versionCode,
            versionName = entry.versionName, displayName = entry.pluginId, tier = entry.tier,
            permissions = entry.permissions)
        grantStore.applyUpgradeGrant(manifest, entry.packageSha256, entry.publicKeySha256,
            grantAdded = grantAdded, trustedPreviousSignerSha256 = journal.rotationPredecessor)
    }

    private inline fun <T> withRepoLock(createLockDir: Boolean, block: () -> T): T = repoLock.withLock {
        val depth = activeFileLockDepth.get() ?: 0
        if (depth > 0) {
            return@withLock block()
        }
        val lockDir = if (createLockDir) {
            runCatching { ensureBaseDir() }.getOrNull()
        } else {
            val baseDir = File(rootDir, REPO_DIR_NAME)
            if (Files.exists(baseDir.toPath(), NOFOLLOW_LINKS) &&
                SecurePayloadStore.isSafeDirectory(baseDir, expectedParent = rootDir)
            ) {
                baseDir
            } else {
                null
            }
        }
        val lockFile = lockDir?.let { File(it, REPO_LOCK_FILE_NAME) }
        var fileChannel: FileChannel? = null
        var fileLock: java.nio.channels.FileLock? = null
        if (lockFile != null && !Files.isSymbolicLink(lockFile.toPath())) {
            val canonicalLockParent = runCatching { lockFile.canonicalFile.toPath().parent }.getOrNull()
            val canonicalLockDir = runCatching { lockDir.canonicalFile.toPath() }.getOrNull()
            if (canonicalLockParent != null && canonicalLockParent == canonicalLockDir) {
                runCatching {
                    fileChannel = FileChannel.open(lockFile.toPath(), CREATE, WRITE)
                    fileLock = fileChannel?.lock()
                }.onFailure { err ->
                    if (err !is OverlappingFileLockException) {
                        runCatching { fileChannel?.close() }
                        fileChannel = null
                        fileLock = null
                    }
                }
            }
        }
        activeFileLockDepth.set(depth + 1)
        try {
            block()
        } finally {
            activeFileLockDepth.set(depth)
            runCatching { fileLock?.release() }
            runCatching { fileChannel?.close() }
        }
    }

    private fun existingSafePackagesDirLocked(): File? {
        val baseDir = existingSafeBaseDirOrNullIfAbsentLocked() ?: return null
        val packagesDir = File(baseDir, PACKAGES_DIR_NAME)
        val path = packagesDir.toPath()
        if (!Files.exists(path, NOFOLLOW_LINKS)) return null
        return if (SecurePayloadStore.isSafeDirectory(packagesDir, expectedParent = baseDir)) packagesDir else null
    }

    private fun existingSafeBaseDirOrNullIfAbsentLocked(): File? {
        if (Files.isSymbolicLink(rootDir.toPath())) {
            throw PluginIndexCorruptException("Plugin root directory is a symbolic link")
        }
        val baseDir = File(rootDir, REPO_DIR_NAME)
        val basePath = baseDir.toPath()
        if (Files.isSymbolicLink(basePath)) {
            throw PluginIndexCorruptException("Plugin store directory is a symbolic link")
        }
        if (!Files.exists(basePath, NOFOLLOW_LINKS)) return null
        if (!SecurePayloadStore.isSafeDirectory(baseDir, expectedParent = rootDir)) {
            throw PluginIndexCorruptException("Unsafe plugin store directory")
        }
        return baseDir
    }

    private fun resolveImmutablePackageFileLocked(
        packagesDir: File,
        pluginId: String,
        versionCode: Int,
        packageSha256: String
    ): File? {
        if (!isValidPluginId(pluginId) || versionCode <= 0) return null
        val pluginDir = File(packagesDir, pluginId)
        val pluginDirPath = pluginDir.toPath()
        if (!Files.exists(pluginDirPath, NOFOLLOW_LINKS)) return null
        if (!SecurePayloadStore.isSafeDirectory(pluginDir, expectedParent = packagesDir)) return null
        val canonicalDir = runCatching { pluginDir.canonicalFile.toPath() }.getOrNull() ?: return null
        val target = File(pluginDir, immutableFileName(versionCode, packageSha256))
        if (Files.isSymbolicLink(target.toPath())) return null
        val canonicalTarget = runCatching { target.canonicalFile.toPath() }.getOrNull() ?: return null
        if (canonicalTarget.parent != canonicalDir) return null
        return target
    }

    private fun resolveLegacyPackageFileLocked(packagesDir: File, pluginId: String): File? {
        if (!isValidPluginId(pluginId)) return null
        if (!SecurePayloadStore.isSafeDirectory(packagesDir)) return null
        val canonicalDir = runCatching { packagesDir.canonicalFile.toPath() }.getOrNull() ?: return null
        val target = File(packagesDir, "$pluginId.bilp")
        if (Files.isSymbolicLink(target.toPath())) return null
        val canonicalTarget = runCatching { target.canonicalFile.toPath() }.getOrNull() ?: return null
        if (canonicalTarget.parent != canonicalDir) return null
        return target
    }

    private fun readIndexDocumentStrictLocked(): PluginIndexDocument {
        val baseDir = existingSafeBaseDirOrNullIfAbsentLocked()
            ?: return PluginIndexDocument(revision = 0L, entries = emptyList())
        val canonicalBase = runCatching { baseDir.canonicalFile.toPath() }.getOrElse { err ->
            throw PluginIndexCorruptException("Failed to resolve store base directory", err)
        }
        val indexFile = File(baseDir, INDEX_FILE_NAME)
        val indexPath = indexFile.toPath()
        if (Files.isSymbolicLink(indexPath)) {
            throw PluginIndexCorruptException("plugin_index.json is a symbolic link")
        }
        if (!Files.exists(indexPath, NOFOLLOW_LINKS)) {
            return PluginIndexDocument(revision = 0L, entries = emptyList())
        }
        val canonicalIndexParent = runCatching { indexFile.canonicalFile.toPath().parent }.getOrNull()
        if (canonicalIndexParent != canonicalBase || !SecurePayloadStore.isSafeRegularFile(indexFile)) {
            throw PluginIndexCorruptException("plugin_index.json has unsafe path or file type")
        }
        val length = indexFile.length()
        if (length <= 0L || length > PluginIndexCodec.MAX_INDEX_JSON_BYTES.toLong()) {
            throw PluginIndexCorruptException("plugin_index.json length out of bounds: $length")
        }
        val raw = try {
            Files.newInputStream(indexPath, NOFOLLOW_LINKS).use { input ->
                String(input.readBytes(), Charsets.UTF_8)
            }
        } catch (err: Throwable) {
            throw PluginIndexCorruptException("Failed to read plugin_index.json: ${err.message}", err)
        }
        return PluginIndexCodec.decodeJson(raw)
            ?: throw PluginIndexCorruptException("Malformed or unsupported plugin_index.json")
    }

    private fun writeIndexDocumentLocked(doc: PluginIndexDocument) {
        val baseDir = ensureBaseDir()
        val indexFile = File(baseDir, INDEX_FILE_NAME)
        val encodedBytes = PluginIndexCodec.encodeJson(doc).toByteArray(Charsets.UTF_8)
        SecurePayloadStore.writeAtomically(
            target = indexFile,
            bytes = encodedBytes,
            enforcePermissions = enforcePosixPermissions,
            fileMode = SecurePayloadStore.MODE_FILE_READONLY,
            publicationLock = repoLock
        ).getOrThrow()
    }

    private fun ensureBaseDir(): File {
        val baseDir = SecurePayloadStore.prepareDirectory(
            root = rootDir,
            relativePath = REPO_DIR_NAME,
            enforcePermissions = enforcePosixPermissions
        ).getOrThrow()
        val canonicalBase = baseDir.canonicalFile.toPath()
        check(canonicalBase.parent == canonicalRootPath) {
            "Unsafe plugin repository base directory"
        }
        return baseDir
    }

    private fun ensurePackagesDir(): File {
        val packagesDir = SecurePayloadStore.prepareDirectory(
            root = rootDir,
            relativePath = "$REPO_DIR_NAME/$PACKAGES_DIR_NAME",
            enforcePermissions = enforcePosixPermissions
        ).getOrThrow()
        val canonicalPackages = packagesDir.canonicalFile.toPath()
        val canonicalBase = ensureBaseDir().canonicalFile.toPath()
        check(canonicalPackages.parent == canonicalBase) {
            "Unsafe plugin repository packages directory"
        }
        return packagesDir
    }

    private fun immutableFileName(versionCode: Int, packageSha256: String): String =
        "$versionCode-${packageSha256.lowercase(Locale.ROOT)}.bilp"

    private fun isValidPluginId(pluginId: String): Boolean =
        PluginManifest.ID_REGEX.matches(pluginId) && !pluginId.contains("..")

    private fun nextRevision(current: Long): Long =
        if (current == Long.MAX_VALUE) Long.MAX_VALUE else (current + 1L).coerceAtLeast(1L)

    companion object {
        private const val REPO_DIR_NAME = "store"
        private const val PACKAGES_DIR_NAME = "packages"
        private const val INDEX_FILE_NAME = "plugin_index.json"
        private const val REPO_LOCK_FILE_NAME = ".repo.lock"
        private val RECOVERABLE_FAULT_REASONS = setOf(
            PluginQuarantineReason.BOOT_CRASH_LOOP,
            PluginQuarantineReason.CALLBACK_FAULT_STORM
        )
        private val LOCKS_BY_CANONICAL_ROOT = ConcurrentHashMap<String, ReentrantLock>()

        fun isRecoverableFaultReason(reason: PluginQuarantineReason): Boolean =
            reason in RECOVERABLE_FAULT_REASONS

        fun legacyGrantFor(entry: PluginIndexEntry?): PluginPermissionGrantRecord? {
            val enabled = entry?.takeIf { it.enabled && it.quarantineReason == null } ?: return null
            return PluginPermissionGrantRecord(
                pluginId = enabled.pluginId,
                versionCode = enabled.versionCode,
                packageSha256 = enabled.packageSha256,
                tier = enabled.tier,
                verifiedSignerSha256 = enabled.publicKeySha256?.lowercase(Locale.ROOT),
                grantedPermissions = PluginGrantStore.expandPermissionClosure(enabled.permissions)
            )
        }

        private fun resolveCanonicalPath(file: File): Path = runCatching {
            file.canonicalFile.toPath()
        }.getOrElse {
            file.toPath().toAbsolutePath().normalize()
        }

        fun fromContext(
            context: Context,
            signerRegistry: TrustedSignerRegistry = TrustedSignerRegistry(),
            allowExternalSelfSigned: Boolean = false
        ): PluginRepository {
            val baseRoot = context.noBackupFilesDir ?: context.filesDir
            val base = File(baseRoot, "bilab_plugins")
            return PluginRepository(
                rootDir = base,
                signerRegistry = signerRegistry,
                allowExternalSelfSigned = allowExternalSelfSigned
            )
        }
    }
}

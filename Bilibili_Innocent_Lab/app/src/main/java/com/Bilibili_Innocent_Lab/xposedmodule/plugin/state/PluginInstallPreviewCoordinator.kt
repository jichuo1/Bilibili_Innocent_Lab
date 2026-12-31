// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.Bilibili_Innocent_Lab.xposedmodule.plugin.state

import com.Bilibili_Innocent_Lab.xposedmodule.BuildConfig
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.capability.HostCapabilityCatalog
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.catalog.CoreFeatureConflictCatalog
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.catalog.FeatureSuspensionMode
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.container.BilpPackageVerifier
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.container.PluginIndexEntry
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.container.PluginRepository
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.container.TrustedSignerRegistry
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.container.VerifiedBilpBundle
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.sandbox.PluginBundledLibraryDetector
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.ModuleNativeLoader
import com.bilab.plugin.api.model.PluginApiVersion
import com.bilab.plugin.api.model.PluginCapabilityRequirement
import com.bilab.plugin.api.model.PluginPermission
import com.bilab.plugin.api.model.PluginTier
import java.io.File
import java.util.Locale

internal enum class PluginInstallUserDecision {
    CANCEL,
    INSTALL_DISABLED,
    INSTALL_AND_AUTHORIZE
}

internal data class PluginInstallPreview(
    val pluginId: String,
    val versionCode: Int,
    val versionName: String,
    val displayName: String,
    val tier: PluginTier,
    val packageSha256: String,
    val trustOrigin: PluginTrustOrigin,
    val verifiedSignerKeyId: String?,
    val verifiedSignerSha256: String?,
    val isUpgrade: Boolean,
    val existingVersionCode: Int?,
    val permissionDiff: PluginPermissionUpgradeDiff?,
    val declaredPermissions: Set<PluginPermission>,
    val declaredCapabilities: List<String>,
    val requiredCapabilities: List<PluginCapabilityRequirement>,
    val unknownRequiredCapabilities: List<String>,
    val conflictFeatureIds: Set<String>,
    val requiresIdentityMigration: Boolean,
    val blockedReason: PluginInstallRejectReason?,
    val blockedDetail: String?,
    val sharedDedupLibraries: List<String> = emptyList(),
    val estimatedDedupSavedBytes: Long = 0L,
    val conflictingNativeLibraries: List<String> = emptyList()
)

/**
 * 安装前 Inspect/Commit 授权协调器（模块进程专用）：
 * - [inspectPackageBytes] / [inspectPackageFile] 严格只读：绝不修改 `plugin_index.json`、`plugin_generations.json` 或 `plugin_grants.json`；
 * - [commitReviewedInstall] 只接受原始包字节/文件与真实用户决定，在 [PluginRepository] 内部重新完整验包，绝不信任未验真的预览 DTO。
 */
internal object PluginInstallPreviewCoordinator {

    private val SUPPORTED_PREVIEW_ABIS = setOf("arm64-v8a", "armeabi-v7a")

    private fun defaultPreviewAbiFilter(): String? =
        ModuleNativeLoader.runtimeAbi()?.takeIf { it in SUPPORTED_PREVIEW_ABIS }

    fun inspectPackageBytes(
        packageBytes: ByteArray,
        hostVersionCode: Long,
        repo: PluginRepository,
        signerRegistry: TrustedSignerRegistry = TrustedSignerRegistry(),
        allowExternalSelfSigned: Boolean = false,
        apiLevel: Int = PluginApiVersion.CURRENT_API_LEVEL,
        abiFilter: String? = defaultPreviewAbiFilter(),
        moduleVersionCode: Long = BuildConfig.VERSION_CODE.toLong()
    ): Result<PluginInstallPreview> = runCatching {
        val bundle = BilpPackageVerifier.verify(
            packageBytes = packageBytes,
            hostVersionCode = hostVersionCode,
            signerRegistry = signerRegistry,
            apiLevel = apiLevel,
            allowExternalSelfSigned = allowExternalSelfSigned
        )
        buildPreview(
            bundle = bundle,
            repo = repo,
            packageBytes = packageBytes,
            abiFilter = abiFilter,
            moduleVersionCode = moduleVersionCode
        )
    }

    fun inspectPackageFile(
        packageFile: File,
        hostVersionCode: Long,
        repo: PluginRepository,
        signerRegistry: TrustedSignerRegistry = TrustedSignerRegistry(),
        allowExternalSelfSigned: Boolean = false,
        apiLevel: Int = PluginApiVersion.CURRENT_API_LEVEL,
        abiFilter: String? = defaultPreviewAbiFilter(),
        moduleVersionCode: Long = BuildConfig.VERSION_CODE.toLong()
    ): Result<PluginInstallPreview> = runCatching {
        val bundle = BilpPackageVerifier.verify(
            packageFile = packageFile,
            hostVersionCode = hostVersionCode,
            signerRegistry = signerRegistry,
            apiLevel = apiLevel,
            allowExternalSelfSigned = allowExternalSelfSigned
        )
        buildPreview(
            bundle = bundle,
            repo = repo,
            packageFile = packageFile,
            abiFilter = abiFilter,
            moduleVersionCode = moduleVersionCode
        )
    }

    fun commitReviewedInstall(
        packageBytes: ByteArray,
        hostVersionCode: Long,
        decision: PluginInstallUserDecision,
        allowIdentityMigration: Boolean = false,
        repo: PluginRepository,
        apiLevel: Int = PluginApiVersion.CURRENT_API_LEVEL
    ): Result<PluginInstallOutcome?> = runCatching {
        if (decision == PluginInstallUserDecision.CANCEL) return@runCatching null
        val authorize = decision == PluginInstallUserDecision.INSTALL_AND_AUTHORIZE
        val outcome = repo.installWithPolicy(
            packageBytes = packageBytes,
            hostVersionCode = hostVersionCode,
            options = PluginInstallOptions(
                enableOnInstall = authorize,
                allowIdentityMigration = allowIdentityMigration,
                autoGrantUpgradePermissions = authorize
            ),
            apiLevel = apiLevel
        ).getOrThrow()
        MediaPluginUiChangeBus.notifyChanged(outcome.pluginId)
        if (authorize && !outcome.enabledAfterAction) {
            repo.authorizeAndEnable(outcome.pluginId, hostVersionCode, apiLevel).getOrThrow()
            MediaPluginUiChangeBus.notifyChanged(outcome.pluginId)
            outcome.copy(enabledAfterAction = true, requiresReauthorization = false)
        } else {
            outcome
        }
    }

    fun commitReviewedInstall(
        packageFile: File,
        hostVersionCode: Long,
        decision: PluginInstallUserDecision,
        allowIdentityMigration: Boolean = false,
        repo: PluginRepository,
        apiLevel: Int = PluginApiVersion.CURRENT_API_LEVEL,
        expectedPackageSha256: String? = null,
        onPackageInstalled: (PluginInstallOutcome) -> Unit = {}
    ): Result<PluginInstallOutcome?> = runCatching {
        if (decision == PluginInstallUserDecision.CANCEL) return@runCatching null
        val authorize = decision == PluginInstallUserDecision.INSTALL_AND_AUTHORIZE
        val outcome = repo.installWithPolicy(
            packageFile = packageFile,
            hostVersionCode = hostVersionCode,
            options = PluginInstallOptions(
                enableOnInstall = authorize,
                allowIdentityMigration = allowIdentityMigration,
                autoGrantUpgradePermissions = authorize
            ),
            apiLevel = apiLevel,
            expectedPackageSha256 = expectedPackageSha256
        ).getOrThrow()
        MediaPluginUiChangeBus.notifyChanged(outcome.pluginId)
        onPackageInstalled(outcome)
        if (authorize && !outcome.enabledAfterAction) {
            repo.authorizeAndEnable(
                outcome.pluginId, hostVersionCode, apiLevel, expectedPackageSha256 = outcome.packageSha256
            ).getOrThrow()
            MediaPluginUiChangeBus.notifyChanged(outcome.pluginId)
            outcome.copy(enabledAfterAction = true, requiresReauthorization = false)
        } else {
            outcome
        }
    }

    private fun buildPreview(
        bundle: VerifiedBilpBundle,
        repo: PluginRepository,
        packageFile: File? = null,
        packageBytes: ByteArray? = null,
        abiFilter: String? = defaultPreviewAbiFilter(),
        moduleVersionCode: Long = BuildConfig.VERSION_CODE.toLong()
    ): PluginInstallPreview {
        val manifest = bundle.manifest
        val pluginId = manifest.id
        val verifiedSigner = bundle.verifiedPublicKeySha256?.lowercase(Locale.ROOT)
        val indexDoc = repo.exportIndexDocument()
        val existing: PluginIndexEntry? = indexDoc.entries.firstOrNull { it.pluginId == pluginId }
        val existingGrant = repo.grantStore().grantFor(pluginId) ?: PluginRepository.legacyGrantFor(existing)
        val diff = if (existing != null) {
            PluginGrantStore.computeUpgradeDiff(existingGrant, manifest, verifiedSigner, bundle.verifiedRotationProof?.previousPublicKeySha256)
        } else {
            null
        }

        val admission = repo.revocationStore().evaluateAdmission(
            pluginId = pluginId,
            versionCode = manifest.versionCode,
            packageSha256 = bundle.packageSha256,
            verifiedSignerSha256 = verifiedSigner
        )
        var blockedReason: PluginInstallRejectReason? = (admission as? RevocationCheckResult.Blocked)?.rejectReason
        var blockedDetail: String? = (admission as? RevocationCheckResult.Blocked)?.detail
        var requiresMigration = false

        if (blockedReason == null && existing != null) {
            val existingSigner = existing.publicKeySha256?.lowercase(Locale.ROOT)
            when {
                manifest.versionCode == existing.versionCode && bundle.packageSha256 != existing.packageSha256 -> {
                    blockedReason = PluginInstallRejectReason.SAME_VERSION_DIFFERENT_PACKAGE
                    blockedDetail = "Same versionCode=${existing.versionCode} with different digest"
                }
                manifest.versionCode < existing.versionCode -> {
                    blockedReason = PluginInstallRejectReason.DOWNGRADE_REJECTED
                    blockedDetail = "Downgrade ${manifest.versionCode} < ${existing.versionCode}"
                }
                existing.tier != manifest.tier -> {
                    requiresMigration = true
                    blockedReason = PluginInstallRejectReason.TIER_MISMATCH
                    blockedDetail = "Tier changed from ${existing.tier} to ${manifest.tier}"
                }
                !bundle.continuesSigner(existingSigner) -> {
                    requiresMigration = true
                    blockedReason = PluginInstallRejectReason.SIGNER_MISMATCH
                    blockedDetail = "Signer continuity changed"
                }
            }
        }

        val unknownCaps = manifest.requires
            .filter { HostCapabilityCatalog.spec(it.capabilityId) == null }
            .map { it.capabilityId }
        val unsupportedMandatoryCaps = HostCapabilityCatalog.unsupportedMandatoryRequirements(manifest.requires)
        if (blockedReason == null && bundle.minModuleVersionCode > 0L && moduleVersionCode < bundle.minModuleVersionCode) {
            blockedReason = PluginInstallRejectReason.MODULE_VERSION_INCOMPATIBLE
            blockedDetail = "requires module >= ${bundle.minModuleVersionCode}, current=$moduleVersionCode"
        } else if (blockedReason == null && unsupportedMandatoryCaps.isNotEmpty()) {
            blockedReason = PluginInstallRejectReason.UNSUPPORTED_CAPABILITY
            blockedDetail = unsupportedMandatoryCaps.joinToString(", ") { it.capabilityId }
        }
        val requestedFamilies = manifest.requires
            .mapNotNull { HostCapabilityCatalog.spec(it.capabilityId) }
            .flatMapTo(linkedSetOf()) { it.requiredFamilies.map { f -> f.key } }
        val conflictFeatures = CoreFeatureConflictCatalog.allSpecs()
            .filter { spec ->
                spec.mode != FeatureSuspensionMode.FORBIDDEN &&
                    (spec.familyKeys.any { it in requestedFamilies } ||
                        (bundle.trustOrigin == PluginTrustOrigin.OFFICIAL_SIGNED &&
                            manifest.id == CoreFeatureConflictCatalog.COMMENT_CLASSIFIER_PLUGIN_ID &&
                            manifest.requires.any { !it.optional && it.capabilityId == spec.takeoverCapabilityId }))
            }
            .mapTo(linkedSetOf()) { it.featureId }

        val libImpact = PluginBundledLibraryDetector.previewImpact(
            candidateBundle = bundle,
            candidatePackageFile = packageFile,
            candidatePackageBytes = packageBytes,
            repo = repo,
            abiFilter = abiFilter
        )

        return PluginInstallPreview(
            pluginId = pluginId,
            versionCode = manifest.versionCode,
            versionName = manifest.versionName,
            displayName = manifest.displayName,
            tier = manifest.tier,
            packageSha256 = bundle.packageSha256,
            trustOrigin = bundle.trustOrigin,
            verifiedSignerKeyId = bundle.verifiedSignerKeyId,
            verifiedSignerSha256 = verifiedSigner,
            isUpgrade = existing != null,
            existingVersionCode = existing?.versionCode,
            permissionDiff = diff,
            declaredPermissions = manifest.permissions,
            declaredCapabilities = manifest.capabilities.map { it.localId },
            requiredCapabilities = manifest.requires,
            unknownRequiredCapabilities = unknownCaps,
            conflictFeatureIds = conflictFeatures,
            requiresIdentityMigration = requiresMigration,
            blockedReason = blockedReason,
            blockedDetail = blockedDetail,
            sharedDedupLibraries = libImpact.sharedDedupGroups.map { it.soName }.distinct(),
            estimatedDedupSavedBytes = libImpact.estimatedSavedBytes,
            conflictingNativeLibraries = libImpact.conflictGroups.map { "${it.soName} (${it.abi})" }.distinct()
        )
    }
}

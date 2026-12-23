// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.plugin.state

import com.bilab.plugin.api.model.PluginManifest
import com.bilab.plugin.api.model.PluginPermission
import com.bilab.plugin.api.model.PluginQuarantineReason
import com.bilab.plugin.api.model.PluginTier

/**
 * 持久化安全存储损坏或越界时抛出的 fail-closed 异常，禁止调用方将其静默当空文档重建。
 */
internal class PluginStoreCorruptException(
    val storeName: String,
    message: String,
    cause: Throwable? = null
) : RuntimeException("$storeName corrupt: $message", cause)

/** 插件信任来源分类（声明来源与运行能力目录解耦）。 */
internal enum class PluginTrustOrigin {
    OFFICIAL_BUILTIN,
    OFFICIAL_SIGNED,
    EXTERNAL_SIGNED,
    UNSIGNED_DECLARATIVE
}

/** 逻辑身份：`pluginId` + 实际验签公钥摘要（无签名则为 null）。 */
internal data class PluginLogicalIdentity(
    val pluginId: String,
    val verifiedSignerSha256: String?
)

/** 不可变制品身份：`pluginId` + `versionCode` + 整包 SHA-256。 */
internal data class PluginArtifactIdentity(
    val pluginId: String,
    val versionCode: Int,
    val packageSha256: String
)

/** 仓储安装/升级/回滚 fail-closed 拒绝原因。 */
internal enum class PluginInstallRejectReason {
    INDEX_CORRUPT,
    REVOKED_PACKAGE,
    REVOKED_PLUGIN,
    REVOKED_SIGNER,
    BELOW_MIN_SAFE_VERSION,
    SAME_VERSION_DIFFERENT_PACKAGE,
    DOWNGRADE_REJECTED,
    SIGNER_MISMATCH,
    TIER_MISMATCH,
    UNSAFE_PATH,
    NO_PREVIOUS_GENERATION
}

/** 安装或升级的显式策略选项。 */
internal data class PluginInstallOptions(
    val enableOnInstall: Boolean = true,
    val allowIdentityMigration: Boolean = false,
    val autoGrantUpgradePermissions: Boolean = false
)

internal enum class PluginInstallAction {
    INSTALLED,
    UPGRADED,
    IDEMPOTENT_NOOP,
    STAGED_CANDIDATE,
    ROLLED_BACK
}

/** 权限授予生命周期。 */
internal enum class PluginGrantScope {
    ONCE,
    SESSION,
    PERSISTENT
}

/** 升级或重签前后的权限闭包变化摘要。 */
internal data class PluginPermissionUpgradeDiff(
    val signerContinuous: Boolean,
    val tierUnchanged: Boolean,
    val retainedPermissions: Set<PluginPermission>,
    val addedPermissions: Set<PluginPermission>,
    val removedPermissions: Set<PluginPermission>,
    val requiresReauthorization: Boolean
)

/** 独立授权存储中的单个插件长期授权记录（仅模块私有读写，不进入自动备份）。 */
internal data class PluginPermissionGrantRecord(
    val pluginId: String,
    val versionCode: Int,
    val packageSha256: String,
    val tier: PluginTier,
    val verifiedSignerSha256: String?,
    val grantedPermissions: Set<PluginPermission>,
    val scope: PluginGrantScope = PluginGrantScope.PERSISTENT,
    val updatedAtMs: Long = 0L
)

internal data class PluginGrantDocument(
    val schemaVersion: Int = CURRENT_SCHEMA_VERSION,
    val authorizationRevision: Long = 0L,
    val records: Map<String, PluginPermissionGrantRecord> = emptyMap()
) {
    companion object {
        const val CURRENT_SCHEMA_VERSION = 1
    }
}

/** 吊销作用域。 */
internal enum class PluginRevocationScope {
    PACKAGE,
    PLUGIN_AND_SIGNER,
    PUBLISHER_SIGNER
}

/** 吊销信息来源。 */
internal enum class PluginRevocationSource {
    USER_LOCAL,
    SECURITY_GATEWAY,
    OFFICIAL_SIGNED_FEED
}

/**
 * 严格 deny-only 的热撤销通道动作，严禁包含任何 ENABLE / UNBLOCK 反向语义。
 */
internal enum class PluginRevocationAction {
    REVOKE_PLUGIN,
    QUARANTINE_SECURITY,
    REVOKE_PUBLISHER
}

/**
 * 明确可阻断的恶意证据分类（不含偶发崩溃、超限等可用性故障或普通网络/IO/反射）。
 */
internal enum class PluginMaliciousEvidenceCode {
    KNOWN_MALICIOUS_PACKAGE,
    KNOWN_MALICIOUS_SIGNER,
    FORGED_IDENTITY,
    TAMPERED_SECONDARY_PAYLOAD,
    REVOCATION_OR_LEDGER_TAMPER,
    FORGED_OR_FOREIGN_REF,
    CROSS_PLUGIN_SETTINGS_TAMPER,
    AUTHORIZATION_POINT_ATTACK,
    SECRET_EXFILTRATION,
    EXPLICIT_MALICIOUS_RULE_MATCH
}

internal data class PluginRevocationEntry(
    val id: String,
    val scope: PluginRevocationScope,
    val source: PluginRevocationSource,
    val reason: PluginQuarantineReason = PluginQuarantineReason.PERMISSION_DENIED,
    val evidenceCode: PluginMaliciousEvidenceCode? = null,
    val pluginId: String? = null,
    val signerSha256: String? = null,
    val minSafeVersionCode: Int? = null,
    val recordedAtMs: Long = 0L
)

internal data class PluginRevocationOutboxItem(
    val outboxId: String,
    val revision: Long,
    val action: PluginRevocationAction,
    val pluginId: String?,
    val packageSha256: String?,
    val signerSha256: String?,
    val source: PluginRevocationSource,
    val evidenceCode: PluginMaliciousEvidenceCode? = null,
    val createdAtMs: Long = 0L
)

internal data class PluginVersionFloor(
    val pluginId: String,
    val highestSeenVersionCode: Int,
    val minAcceptedVersionCode: Int
)

internal data class PluginRevocationDocument(
    val schemaVersion: Int = CURRENT_SCHEMA_VERSION,
    val revocationRevision: Long = 0L,
    val revokedPackageSha256: Map<String, PluginRevocationEntry> = emptyMap(),
    val revokedPlugins: Map<String, PluginRevocationEntry> = emptyMap(),
    val revokedSignerKeyHashes: Map<String, PluginRevocationEntry> = emptyMap(),
    val versionFloors: Map<String, PluginVersionFloor> = emptyMap()
) {
    companion object {
        const val CURRENT_SCHEMA_VERSION = 1
    }
}

internal sealed interface RevocationCheckResult {
    data object Allowed : RevocationCheckResult

    data class Blocked(
        val rejectReason: PluginInstallRejectReason,
        val quarantineReason: PluginQuarantineReason,
        val detail: String,
        val entry: PluginRevocationEntry? = null
    ) : RevocationCheckResult
}

internal enum class PluginGenerationState {
    ACTIVE,
    CANDIDATE,
    PREVIOUS_GOOD,
    RETIRED
}

/** 不可变制品代次快照，存储路径固定为 `packages/<pluginId>/<versionCode>-<packageSha256>.bilp`。 */
internal data class PluginGenerationRecord(
    val pluginId: String,
    val generation: Long,
    val versionCode: Int,
    val versionName: String,
    val tier: PluginTier,
    val packageSha256: String,
    val verifiedSignerSha256: String?,
    val relativePackagePath: String,
    val state: PluginGenerationState,
    val enabledOnCommit: Boolean = true,
    val createdAtMs: Long = 0L
)

internal data class PluginGenerationSlot(
    val pluginId: String,
    val nextGeneration: Long = 1L,
    val active: PluginGenerationRecord? = null,
    val candidate: PluginGenerationRecord? = null,
    val history: List<PluginGenerationRecord> = emptyList()
)

internal data class PluginGenerationsDocument(
    val schemaVersion: Int = CURRENT_SCHEMA_VERSION,
    val revision: Long = 0L,
    val slots: Map<String, PluginGenerationSlot> = emptyMap()
) {
    companion object {
        const val CURRENT_SCHEMA_VERSION = 1
        const val MAX_HISTORY_PER_PLUGIN = 2
    }
}

internal enum class PluginActivationJournalStatus {
    PREPARED,
    COMMITTED,
    ROLLED_BACK
}

/** 多代切换前的提交日志，以 `plugin_index.json` 为提交点做崩溃前滚或回滚。 */
internal data class PluginActivationJournalEntry(
    val transactionId: String,
    val pluginId: String,
    val action: PluginInstallAction,
    val status: PluginActivationJournalStatus,
    val previousActiveGeneration: Long?,
    val previousPackageSha256: String?,
    val targetGeneration: Long,
    val targetVersionCode: Int,
    val targetPackageSha256: String,
    val targetEnabled: Boolean,
    val targetRelativePackagePath: String,
    val createdAtMs: Long = 0L,
    val grantAdded: Boolean? = null,
    val rotationPredecessor: String? = null,
    val minimumSafeVersion: Int? = null
)

internal data class PluginInstallOutcome(
    val pluginId: String,
    val manifest: PluginManifest,
    val packageSha256: String,
    val verifiedSignerKeyId: String?,
    val verifiedSignerSha256: String?,
    val generation: Long,
    val action: PluginInstallAction,
    val enabledAfterAction: Boolean,
    val requiresReauthorization: Boolean,
    val permissionDiff: PluginPermissionUpgradeDiff? = null
)

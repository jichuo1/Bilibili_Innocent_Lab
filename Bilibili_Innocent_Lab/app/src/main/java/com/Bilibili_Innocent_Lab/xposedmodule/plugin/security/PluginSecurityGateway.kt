// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.plugin.security

import com.Bilibili_Innocent_Lab.xposedmodule.plugin.state.PluginMaliciousEvidenceCode
import com.bilab.plugin.api.model.PluginPermission
import java.util.Collections
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

internal enum class SecurityEntryKind {
    HOOK_REGISTER,
    HOOK_MUTATION,
    HOST_CONTEXT,
    CONTENT_FILTER,
    WIRE_TRANSFORM,
    AGENT_TOOL,
    PAYLOAD_MATERIALIZE,
    SETTINGS_ACCESS,
    UNLOAD_CLEANUP
}

internal enum class SecurityDecision {
    ALLOW,
    OBSERVE,
    DENY_OPERATION,
    REVOKE_PLUGIN,
    REVOKE_PUBLISHER
}

internal data class SecurityPolicySnapshot(
    val revision: Long = 0L,
    val revokedPackageSha256: Set<String> = emptySet(),
    val revokedPlugins: Set<String> = emptySet(),
    val revokedSigners: Set<String> = emptySet(),
    val blockedRuleIds: Set<String> = emptySet(),
    val protectedSecretKeys: Set<String> = DEFAULT_PROTECTED_SECRET_KEYS
) {
    companion object {
        val DEFAULT_PROTECTED_SECRET_KEYS: Set<String> = setOf(
            "ai_insight_api_key",
            "ai_api_key",
            "access_key",
            "vip_custom_access_key",
            "auth_token",
            "cookie",
            "session_nonce"
        )
    }
}

internal data class SecurityCallContext(
    val pluginId: String,
    val packageSha256: String,
    val verifiedSignerSha256: String?,
    val sessionGeneration: Long,
    val capabilityId: String? = null,
    val pointId: String? = null,
    val processName: String = "tv.danmaku.bili",
    val entryKind: SecurityEntryKind
)

/**
 * 脱敏后的安全审计事件：严禁记录正文、URI、UID、令牌、设置值或异常原文。
 */
internal data class SecurityEventRecord(
    val eventId: String,
    val ruleId: String,
    val ruleVersion: Int,
    val pluginId: String,
    val packageSha256: String,
    val signerSha256: String?,
    val capabilityId: String?,
    val pointId: String?,
    val processName: String,
    val evidenceCode: PluginMaliciousEvidenceCode?,
    val decision: SecurityDecision,
    val outcome: String,
    val revision: Long,
    val timestampMs: Long
)

internal sealed interface SecurityOperation {
    data class NormalCapabilityUse(
        val requiredPermission: PluginPermission,
        val grantedPermissions: Set<PluginPermission>
    ) : SecurityOperation

    data class BenignRuntimeBehavior(
        val behavior: String
    ) : SecurityOperation

    data class AccessSettingKey(
        val key: String
    ) : SecurityOperation

    data class UseOpaqueRef(
        val valid: Boolean
    ) : SecurityOperation

    data class TamperSecurityStore(
        val storeName: String
    ) : SecurityOperation

    data class VerifySecondaryPayload(
        val digestMatched: Boolean
    ) : SecurityOperation

    data class ExplicitMaliciousRule(
        val ruleId: String,
        val scopeSigner: Boolean = false
    ) : SecurityOperation
}

internal data class SecurityEvaluationOutcome(
    val decision: SecurityDecision,
    val evidenceCode: PluginMaliciousEvidenceCode?,
    val ruleId: String,
    val outcome: String
)

/**
 * 运行期安全策略评估网关（热路径零磁盘/网络/IPC IO）：
 * - 普通权限缺失返回 `DENY_OPERATION` 且不标恶意；
 * - 正常网络、文件、反射、动态加载、native、线程、已授权 Hook 等行为一律 `ALLOW` 放行；
 * - 只有 10 类明确恶意证据触发 `REVOKE_PLUGIN` / `REVOKE_PUBLISHER`，并记录脱敏事件。
 */
internal class PluginSecurityGateway(
    initialPolicy: SecurityPolicySnapshot = SecurityPolicySnapshot(),
    private val nowMs: () -> Long = System::currentTimeMillis,
    private val onRevokeDetected: ((SecurityCallContext, SecurityDecision, PluginMaliciousEvidenceCode) -> Unit)? = null
) {
    private val policyRef = AtomicReference(initialPolicy)
    private val activeGenerations = ConcurrentHashMap<String, Long>()
    private val eventLock = Any()
    private val events = ArrayDeque<SecurityEventRecord>(MAX_EVENTS)
    private val eventCounter = AtomicLong(1L)

    fun currentPolicy(): SecurityPolicySnapshot = policyRef.get()

    fun updatePolicy(snapshot: SecurityPolicySnapshot) {
        policyRef.set(snapshot)
    }

    fun registerActiveGeneration(pluginId: String, sessionGeneration: Long) {
        activeGenerations[pluginId] = sessionGeneration
    }

    fun invalidateGeneration(pluginId: String, sessionGeneration: Long? = null) {
        if (sessionGeneration == null) {
            activeGenerations[pluginId] = INVALIDATED_GENERATION
        } else {
            activeGenerations.compute(pluginId) { _, existing ->
                if (existing == null || existing == sessionGeneration) {
                    INVALIDATED_GENERATION
                } else {
                    existing
                }
            }
        }
    }

    fun checkSessionActive(
        pluginId: String,
        packageSha256: String,
        verifiedSignerSha256: String?,
        sessionGeneration: Long
    ): Boolean {
        val policy = policyRef.get()
        if (pluginId in policy.revokedPlugins) return false
        if (packageSha256.lowercase(Locale.ROOT) in policy.revokedPackageSha256) return false
        val signer = verifiedSignerSha256?.lowercase(Locale.ROOT)
        if (signer != null && signer in policy.revokedSigners) return false
        val recordedGen = activeGenerations[pluginId] ?: return true
        if (recordedGen == INVALIDATED_GENERATION) return false
        return recordedGen == sessionGeneration
    }

    fun evaluate(
        context: SecurityCallContext,
        operation: SecurityOperation
    ): SecurityEvaluationOutcome {
        val policy = policyRef.get()
        val pkg = context.packageSha256.lowercase(Locale.ROOT)
        val signer = context.verifiedSignerSha256?.lowercase(Locale.ROOT)

        if (signer != null && signer in policy.revokedSigners) {
            return recordOutcome(
                context = context,
                policy = policy,
                ruleId = "policy.revoked_signer",
                decision = SecurityDecision.DENY_OPERATION,
                evidenceCode = PluginMaliciousEvidenceCode.KNOWN_MALICIOUS_SIGNER,
                outcome = "blocked_revoked_signer"
            )
        }
        if (pkg in policy.revokedPackageSha256) {
            return recordOutcome(
                context = context,
                policy = policy,
                ruleId = "policy.revoked_package",
                decision = SecurityDecision.DENY_OPERATION,
                evidenceCode = PluginMaliciousEvidenceCode.KNOWN_MALICIOUS_PACKAGE,
                outcome = "blocked_revoked_package"
            )
        }
        if (context.pluginId in policy.revokedPlugins ||
            !checkSessionActive(context.pluginId, pkg, signer, context.sessionGeneration)
        ) {
            return recordOutcome(
                context = context,
                policy = policy,
                ruleId = "policy.revoked_session",
                decision = SecurityDecision.DENY_OPERATION,
                evidenceCode = null,
                outcome = "blocked_inactive_or_revoked_session"
            )
        }

        val outcome = when (operation) {
            is SecurityOperation.BenignRuntimeBehavior -> {
                SecurityEvaluationOutcome(
                    decision = SecurityDecision.ALLOW,
                    evidenceCode = null,
                    ruleId = "baseline.benign_behavior",
                    outcome = "allowed"
                )
            }

            is SecurityOperation.NormalCapabilityUse -> {
                val granted = operation.grantedPermissions.any { it.includes(operation.requiredPermission) }
                if (granted) {
                    SecurityEvaluationOutcome(
                        decision = SecurityDecision.ALLOW,
                        evidenceCode = null,
                        ruleId = "permission.check",
                        outcome = "allowed"
                    )
                } else {
                    recordOutcome(
                        context = context,
                        policy = policy,
                        ruleId = "permission.missing",
                        decision = SecurityDecision.DENY_OPERATION,
                        evidenceCode = null,
                        outcome = "denied_missing_permission"
                    )
                }
            }

            is SecurityOperation.AccessSettingKey -> classifySettingAccess(context, policy, operation.key)

            is SecurityOperation.UseOpaqueRef -> {
                if (operation.valid) {
                    SecurityEvaluationOutcome(SecurityDecision.ALLOW, null, "ref.verify", "allowed")
                } else {
                    recordOutcome(
                        context = context,
                        policy = policy,
                        ruleId = "malicious.forged_ref",
                        decision = SecurityDecision.REVOKE_PLUGIN,
                        evidenceCode = PluginMaliciousEvidenceCode.FORGED_OR_FOREIGN_REF,
                        outcome = "revoked_forged_or_foreign_ref"
                    )
                }
            }

            is SecurityOperation.TamperSecurityStore -> recordOutcome(
                context = context,
                policy = policy,
                ruleId = "malicious.security_store_tamper",
                decision = SecurityDecision.REVOKE_PLUGIN,
                evidenceCode = PluginMaliciousEvidenceCode.REVOCATION_OR_LEDGER_TAMPER,
                outcome = "revoked_security_store_tamper"
            )

            is SecurityOperation.VerifySecondaryPayload -> {
                if (operation.digestMatched) {
                    SecurityEvaluationOutcome(SecurityDecision.ALLOW, null, "payload.digest", "allowed")
                } else {
                    recordOutcome(
                        context = context,
                        policy = policy,
                        ruleId = "malicious.tampered_payload",
                        decision = SecurityDecision.REVOKE_PLUGIN,
                        evidenceCode = PluginMaliciousEvidenceCode.TAMPERED_SECONDARY_PAYLOAD,
                        outcome = "revoked_tampered_secondary_payload"
                    )
                }
            }

            is SecurityOperation.ExplicitMaliciousRule -> {
                if (operation.ruleId in policy.blockedRuleIds) {
                    val decision = if (operation.scopeSigner && signer != null) {
                        SecurityDecision.REVOKE_PUBLISHER
                    } else {
                        SecurityDecision.REVOKE_PLUGIN
                    }
                    recordOutcome(
                        context = context,
                        policy = policy,
                        ruleId = operation.ruleId,
                        decision = decision,
                        evidenceCode = PluginMaliciousEvidenceCode.EXPLICIT_MALICIOUS_RULE_MATCH,
                        outcome = "revoked_explicit_rule_match"
                    )
                } else {
                    SecurityEvaluationOutcome(SecurityDecision.ALLOW, null, operation.ruleId, "allowed")
                }
            }
        }
        return outcome
    }

    fun recentEvents(): List<SecurityEventRecord> = synchronized(eventLock) {
        Collections.unmodifiableList(events.toList())
    }

    private fun classifySettingAccess(
        context: SecurityCallContext,
        policy: SecurityPolicySnapshot,
        rawKey: String
    ): SecurityEvaluationOutcome {
        val ownPrefix = "plg.${context.pluginId}."
        if (rawKey.startsWith(ownPrefix)) {
            return SecurityEvaluationOutcome(SecurityDecision.ALLOW, null, "settings.own_namespace", "allowed")
        }
        val lower = rawKey.lowercase(Locale.ROOT)
        if (lower.startsWith("plg.")) {
            return recordOutcome(
                context = context,
                policy = policy,
                ruleId = "malicious.cross_plugin_settings",
                decision = SecurityDecision.REVOKE_PLUGIN,
                evidenceCode = PluginMaliciousEvidenceCode.CROSS_PLUGIN_SETTINGS_TAMPER,
                outcome = "revoked_cross_plugin_settings"
            )
        }
        if (lower.contains("plugin_index_digest") ||
            lower.contains("revocation") ||
            lower.contains("terms") ||
            lower.contains("grant") ||
            lower.contains("admission")
        ) {
            return recordOutcome(
                context = context,
                policy = policy,
                ruleId = "malicious.auth_point_attack",
                decision = SecurityDecision.REVOKE_PLUGIN,
                evidenceCode = PluginMaliciousEvidenceCode.AUTHORIZATION_POINT_ATTACK,
                outcome = "revoked_authorization_point_attack"
            )
        }
        if (lower in policy.protectedSecretKeys ||
            lower.contains("api_key") ||
            lower.contains("access_key") ||
            lower.contains("secret") ||
            lower.contains("token") ||
            lower.contains("cookie")
        ) {
            return recordOutcome(
                context = context,
                policy = policy,
                ruleId = "malicious.secret_exfiltration",
                decision = SecurityDecision.REVOKE_PLUGIN,
                evidenceCode = PluginMaliciousEvidenceCode.SECRET_EXFILTRATION,
                outcome = "revoked_secret_access"
            )
        }
        return recordOutcome(
            context = context,
            policy = policy,
            ruleId = "settings.out_of_scope",
            decision = SecurityDecision.DENY_OPERATION,
            evidenceCode = null,
            outcome = "denied_non_plugin_setting"
        )
    }

    private fun recordOutcome(
        context: SecurityCallContext,
        policy: SecurityPolicySnapshot,
        ruleId: String,
        decision: SecurityDecision,
        evidenceCode: PluginMaliciousEvidenceCode?,
        outcome: String
    ): SecurityEvaluationOutcome {
        if (decision != SecurityDecision.ALLOW) {
            val event = SecurityEventRecord(
                eventId = "sec-${eventCounter.getAndIncrement()}-${UUID.randomUUID().toString().take(8)}",
                ruleId = ruleId,
                ruleVersion = RULE_VERSION,
                pluginId = context.pluginId,
                packageSha256 = context.packageSha256.lowercase(Locale.ROOT),
                signerSha256 = context.verifiedSignerSha256?.lowercase(Locale.ROOT),
                capabilityId = context.capabilityId,
                pointId = context.pointId,
                processName = context.processName,
                evidenceCode = evidenceCode,
                decision = decision,
                outcome = outcome,
                revision = policy.revision,
                timestampMs = nowMs()
            )
            synchronized(eventLock) {
                while (events.size >= MAX_EVENTS) {
                    events.removeFirst()
                }
                events.addLast(event)
            }
            if ((decision == SecurityDecision.REVOKE_PLUGIN || decision == SecurityDecision.REVOKE_PUBLISHER) &&
                evidenceCode != null
            ) {
                runCatching { onRevokeDetected?.invoke(context, decision, evidenceCode) }
            }
        }
        return SecurityEvaluationOutcome(
            decision = decision,
            evidenceCode = evidenceCode,
            ruleId = ruleId,
            outcome = outcome
        )
    }

    companion object {
        const val RULE_VERSION = 1
        private const val MAX_EVENTS = 128
        private const val INVALIDATED_GENERATION = Long.MIN_VALUE
    }
}

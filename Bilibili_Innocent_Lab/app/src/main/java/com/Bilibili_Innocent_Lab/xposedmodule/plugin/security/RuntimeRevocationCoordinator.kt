// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.plugin.security

import com.Bilibili_Innocent_Lab.xposedmodule.plugin.container.PluginSignatureVerifier
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.container.SignatureVerifyResult
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.container.TrustedSignerRegistry
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.state.PluginMaliciousEvidenceCode
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.state.PluginRevocationSource
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.state.PluginRevocationStore
import com.bilab.plugin.api.model.PluginQuarantineReason
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

internal enum class RevocationConfirmStatus {
    DENY_RECORDED,
    HOT_ENTRIES_CLOSED,
    STOP_PENDING,
    RESTART_REQUIRED,
    HOT_BLOCKED_CONFIRMED
}

internal data class SignedRevocationFeed(
    val feedRevision: Long,
    val revokedPackageSha256: Set<String> = emptySet(),
    val revokedSigners: Set<String> = emptySet(),
    val minSafeVersions: Map<String, Int> = emptyMap(),
    val blockedRuleIds: Set<String> = emptySet()
)

internal data class RevocationReceipt(
    val pluginId: String?,
    val signerSha256: String?,
    val revision: Long,
    val status: RevocationConfirmStatus,
    val closedHookCount: Int = 0,
    val unloadTimedOutOrFailed: Boolean = false,
    val requiresRestart: Boolean = false
)

/**
 * 宿主侧 deny-only 运行时热撤销协调器：
 * - 激活四阶段竞态拦截（fetch前 / 验签后 / onLoad前 / 插入activeRecord前）通过 monotonic revision 闭环；
 * - 撤销时立即更新内存 deny 集合并同步 [PluginSecurityGateway]，确保迟到回调与迟到修改全部丢弃；
 * - 遵循「宿主优先清理、插件后置超时保护」：先关所有宿主入口，再带短超时守护尝试 `onUnload`，恶意死循环永不阻塞宿主；
 * - 严格区分 `HOT_BLOCKED_CONFIRMED` 与 `RESTART_REQUIRED`（含 native、未终止线程或 `onUnload` 超时）。
 */
internal class RuntimeRevocationCoordinator(
    private val securityGateway: PluginSecurityGateway = PluginSecurityGateway(),
    private val unloadTimeoutMs: Long = DEFAULT_UNLOAD_TIMEOUT_MS
) {
    private val lock = Any()
    private val nextSessionGeneration = AtomicLong(1L)
    private val revision = AtomicLong(0L)
    private var lastAppliedFeedRevision: Long = 0L

    private val revokedPlugins = LinkedHashSet<String>()
    private val revokedPackages = LinkedHashSet<String>()
    private val revokedSigners = LinkedHashSet<String>()
    private val minSafeVersions = LinkedHashMap<String, Int>()
    private val blockedRuleIds = LinkedHashSet<String>()
    private val activeGenerations = LinkedHashMap<String, Long>()

    fun currentRevision(): Long = revision.get()

    fun isRevoked(
        pluginId: String,
        versionCode: Int? = null,
        packageSha256: String? = null,
        signerSha256: String? = null
    ): Boolean = synchronized(lock) {
        if (pluginId in revokedPlugins) return@synchronized true
        val normPkg = packageSha256?.trim()?.lowercase(Locale.ROOT)
        if (normPkg != null && normPkg in revokedPackages) return@synchronized true
        val normSigner = signerSha256?.trim()?.lowercase(Locale.ROOT)
        if (normSigner != null && normSigner in revokedSigners) return@synchronized true
        val floor = minSafeVersions[pluginId]
        if (floor != null && versionCode != null && versionCode < floor) return@synchronized true
        false
    }

    fun beginActivation(
        pluginId: String,
        versionCode: Int,
        packageSha256: String?,
        signerSha256: String?
    ): Long? = synchronized(lock) {
        if (isRevoked(pluginId, versionCode, packageSha256, signerSha256)) {
            return@synchronized null
        }
        val gen = nextSessionGeneration.getAndIncrement()
        activeGenerations[pluginId] = gen
        securityGateway.registerActiveGeneration(pluginId, gen)
        gen
    }

    fun isActivationStillValid(
        pluginId: String,
        versionCode: Int,
        packageSha256: String?,
        signerSha256: String?,
        sessionGeneration: Long
    ): Boolean = synchronized(lock) {
        if (isRevoked(pluginId, versionCode, packageSha256, signerSha256)) return@synchronized false
        activeGenerations[pluginId] == sessionGeneration
    }

    fun revokePluginNow(
        pluginId: String,
        packageSha256: String? = null,
        hasNativeLibs: Boolean = false,
        closedHookCount: Int = 0,
        onHostTeardown: () -> Unit = {},
        onPluginUnload: (() -> Unit)? = null
    ): RevocationReceipt {
        val newRevision: Long
        synchronized(lock) {
            revokedPlugins += pluginId
            packageSha256?.trim()?.lowercase(Locale.ROOT)?.takeIf { it.isNotEmpty() }?.let {
                revokedPackages += it
            }
            activeGenerations.remove(pluginId)
            securityGateway.invalidateGeneration(pluginId)
            newRevision = bumpRevisionAndSyncLocked()
        }

        // 严格顺序：宿主拥有的入口/过滤器/Hook/Agent/资源首先关闭，逐项隔离异常。
        runCatching { onHostTeardown() }

        var unloadTimedOutOrFailed = false
        if (onPluginUnload != null) {
            val done = LatchRunner.runWithTimeout(unloadTimeoutMs, onPluginUnload)
            unloadTimedOutOrFailed = !done.completedNormally
        }

        val requiresRestart = hasNativeLibs || unloadTimedOutOrFailed
        val status = if (requiresRestart) {
            RevocationConfirmStatus.RESTART_REQUIRED
        } else {
            RevocationConfirmStatus.HOT_BLOCKED_CONFIRMED
        }
        return RevocationReceipt(
            pluginId = pluginId,
            signerSha256 = null,
            revision = newRevision,
            status = status,
            closedHookCount = closedHookCount,
            unloadTimedOutOrFailed = unloadTimedOutOrFailed,
            requiresRestart = requiresRestart
        )
    }

    fun revokePublisherNow(
        signerSha256: String,
        activePluginsUnderSigner: List<String> = emptyList(),
        hasNativeByPlugin: Map<String, Boolean> = emptyMap(),
        teardownByPlugin: Map<String, () -> Unit> = emptyMap(),
        unloadByPlugin: Map<String, () -> Unit> = emptyMap()
    ): RevocationReceipt {
        val normSigner = signerSha256.trim().lowercase(Locale.ROOT)
        require(SHA256_REGEX.matches(normSigner)) { "signerSha256 must be 64-char hex" }
        val newRevision: Long
        synchronized(lock) {
            revokedSigners += normSigner
            for (pluginId in activePluginsUnderSigner) {
                activeGenerations.remove(pluginId)
                securityGateway.invalidateGeneration(pluginId)
            }
            newRevision = bumpRevisionAndSyncLocked()
        }

        var anyRestartRequired = false
        var anyUnloadProblem = false
        for (pluginId in activePluginsUnderSigner) {
            runCatching { teardownByPlugin[pluginId]?.invoke() }
            val unloadAction = unloadByPlugin[pluginId]
            if (unloadAction != null) {
                val res = LatchRunner.runWithTimeout(unloadTimeoutMs, unloadAction)
                if (!res.completedNormally) anyUnloadProblem = true
            }
            if (hasNativeByPlugin[pluginId] == true || anyUnloadProblem) {
                anyRestartRequired = true
            }
        }
        return RevocationReceipt(
            pluginId = null,
            signerSha256 = normSigner,
            revision = newRevision,
            status = if (anyRestartRequired) RevocationConfirmStatus.RESTART_REQUIRED else RevocationConfirmStatus.HOT_BLOCKED_CONFIRMED,
            unloadTimedOutOrFailed = anyUnloadProblem,
            requiresRestart = anyRestartRequired
        )
    }

    /**
     * 应用官方签名撤销推送（严格 deny-only）：
     * - 校验签名信封，并与官方注册表绑定；
     * - feedRevision 单调递增防重放；
     * - 只增添 `revokedPackageSha256`/`revokedSigners`/`minSafeVersions`，永不启用插件或清除用户 `USER_LOCAL` tombstone。
     */
    fun applySignedRevocationFeed(
        feedJson: String,
        signatureEnvelopeJson: String,
        officialRegistry: TrustedSignerRegistry,
        revocationStore: PluginRevocationStore? = null
    ): Result<SignedRevocationFeed> = runCatching {
        val payloadSha = sha256Hex(feedJson.toByteArray(Charsets.UTF_8))
        val verifyResult = officialRegistry.verifySignature(payloadSha, signatureEnvelopeJson)
        if (verifyResult !is SignatureVerifyResult.Verified) {
            val detail = (verifyResult as? SignatureVerifyResult.Rejected)?.detail ?: "untrusted revocation feed"
            throw SecurityException("Revocation feed signature rejected: $detail")
        }
        val parsed = parseFeed(feedJson)
        synchronized(lock) {
            if (parsed.feedRevision <= lastAppliedFeedRevision) {
                throw SecurityException(
                    "Stale revocation feed revision=${parsed.feedRevision} <= current=$lastAppliedFeedRevision"
                )
            }
            revokedPackages += parsed.revokedPackageSha256
            revokedSigners += parsed.revokedSigners
            blockedRuleIds += parsed.blockedRuleIds
            for ((pluginId, floor) in parsed.minSafeVersions) {
                val existing = minSafeVersions[pluginId] ?: 1
                minSafeVersions[pluginId] = maxOf(existing, floor)
            }
            lastAppliedFeedRevision = parsed.feedRevision
            bumpRevisionAndSyncLocked()
        }

        if (revocationStore != null) {
            for (pkgSha in parsed.revokedPackageSha256) {
                revocationStore.revokePackage(
                    packageSha256 = pkgSha,
                    source = PluginRevocationSource.OFFICIAL_SIGNED_FEED,
                    reason = PluginQuarantineReason.SIGNATURE_MISMATCH,
                    evidenceCode = PluginMaliciousEvidenceCode.KNOWN_MALICIOUS_PACKAGE,
                    enqueueOutbox = false
                )
            }
            for (signer in parsed.revokedSigners) {
                revocationStore.revokeSigner(
                    signerSha256 = signer,
                    source = PluginRevocationSource.OFFICIAL_SIGNED_FEED,
                    reason = PluginQuarantineReason.SIGNATURE_MISMATCH,
                    evidenceCode = PluginMaliciousEvidenceCode.KNOWN_MALICIOUS_SIGNER,
                    enqueueOutbox = false
                )
            }
            for ((pluginId, minSafe) in parsed.minSafeVersions) {
                revocationStore.raiseMinSafeVersion(pluginId, minSafe)
            }
        }
        parsed
    }

    private fun bumpRevisionAndSyncLocked(): Long {
        val next = revision.incrementAndGet()
        securityGateway.updatePolicy(
            SecurityPolicySnapshot(
                revision = next,
                revokedPackageSha256 = revokedPackages.toSet(),
                revokedPlugins = revokedPlugins.toSet(),
                revokedSigners = revokedSigners.toSet(),
                blockedRuleIds = blockedRuleIds.toSet()
            )
        )
        return next
    }

    private fun parseFeed(raw: String): SignedRevocationFeed {
        val obj = JSONObject(raw)
        val feedRevision = obj.getLong("feedRevision")
        require(feedRevision > 0L) { "feedRevision must be positive" }
        val revokedPkgs = readShaSet(obj.optJSONArray("revokedPackageSha256"))
        val revokedKeys = readShaSet(obj.optJSONArray("revokedSigners"))
        val blockedRules = linkedSetOf<String>()
        obj.optJSONArray("blockedRuleIds")?.let { arr ->
            for (i in 0 until arr.length()) {
                arr.optString(i, "").trim().takeIf { it.isNotEmpty() }?.let { blockedRules += it }
            }
        }
        val minFloors = LinkedHashMap<String, Int>()
        obj.optJSONObject("minSafeVersions")?.let { floorsObj ->
            val keys = floorsObj.keys()
            while (keys.hasNext()) {
                val pluginId = keys.next()
                val minVer = floorsObj.getInt(pluginId)
                require(minVer > 0) { "Invalid minSafeVersion for $pluginId" }
                minFloors[pluginId] = minVer
            }
        }
        return SignedRevocationFeed(
            feedRevision = feedRevision,
            revokedPackageSha256 = revokedPkgs,
            revokedSigners = revokedKeys,
            minSafeVersions = minFloors,
            blockedRuleIds = blockedRules
        )
    }

    private fun readShaSet(arr: JSONArray?): Set<String> {
        if (arr == null) return emptySet()
        val set = linkedSetOf<String>()
        for (i in 0 until arr.length()) {
            val s = arr.getString(i).trim().lowercase(Locale.ROOT)
            require(SHA256_REGEX.matches(s)) { "Invalid sha256 entry '$s'" }
            set += s
        }
        return set
    }

    private fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256")
            .digest(bytes)
            .joinToString("") { "%02x".format(Locale.ROOT, it) }

    private object LatchRunner {
        data class Result(val completedNormally: Boolean)

        fun runWithTimeout(timeoutMs: Long, action: () -> Unit): Result {
            val latch = CountDownLatch(1)
            val failed = AtomicBoolean(false)
            val worker = Thread({
                try {
                    action()
                } catch (_: Throwable) {
                    failed.set(true)
                } finally {
                    latch.countDown()
                }
            }, "bil-plugin-unload-guard")
            worker.isDaemon = true
            worker.start()
            val finishedInTime = runCatching {
                latch.await(timeoutMs.coerceAtLeast(10L), TimeUnit.MILLISECONDS)
            }.getOrDefault(false)
            if (!finishedInTime) {
                runCatching { worker.interrupt() }
                return Result(completedNormally = false)
            }
            return Result(completedNormally = !failed.get())
        }
    }

    companion object {
        const val DEFAULT_UNLOAD_TIMEOUT_MS = 250L
        private val SHA256_REGEX = Regex("[0-9a-f]{64}")
    }
}

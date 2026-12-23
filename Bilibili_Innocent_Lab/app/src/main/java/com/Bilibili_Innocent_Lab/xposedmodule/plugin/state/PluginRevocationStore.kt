// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.plugin.state

import com.bilab.plugin.api.model.PluginQuarantineReason
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.Collections
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * 独立于普通设置、索引与运行故障账本的安全撤销与反回放存储
 * （`security/plugin_revocations.json` 与 `security/revocation_outbox.json`）。
 *
 * 设计约束：
 * - deny-only outbox 仅允许写入负向动作，永不产生正向启用命令；
 * - 卸载、重装、升级、备份恢复或清除 `PluginBootLedger` 故障均不得清除本存储的撤销或反回放版本下限；
 * - 文件存在但损坏时严格 fail-closed 抛出 [PluginStoreCorruptException]。
 */
internal class PluginRevocationStore(
    private val rootDir: File,
    private val enforcePosixPermissions: Boolean = true
) {
    private val lock = ReentrantLock()

    fun readDocument(): PluginRevocationDocument = lock.withLock {
        readDocumentLocked()
    }

    fun pendingOutbox(): List<PluginRevocationOutboxItem> = lock.withLock {
        readOutboxLocked()
    }

    fun evaluateAdmission(
        pluginId: String,
        versionCode: Int,
        packageSha256: String,
        verifiedSignerSha256: String?
    ): RevocationCheckResult = lock.withLock {
        val doc = readDocumentLocked()
        val pkgSha = PluginStoreSupport.normalizeSha256Strict(packageSha256, "packageSha256")
        val signerSha = PluginStoreSupport.normalizeNullableSha256Strict(verifiedSignerSha256, "verifiedSignerSha256")

        doc.revokedPackageSha256[pkgSha]?.let { entry ->
            return@withLock RevocationCheckResult.Blocked(
                rejectReason = PluginInstallRejectReason.REVOKED_PACKAGE,
                quarantineReason = entry.reason,
                detail = "Package sha256 revoked ($pkgSha)",
                entry = entry
            )
        }
        if (signerSha != null) {
            doc.revokedSignerKeyHashes[signerSha]?.let { entry ->
                return@withLock RevocationCheckResult.Blocked(
                    rejectReason = PluginInstallRejectReason.REVOKED_SIGNER,
                    quarantineReason = entry.reason,
                    detail = "Publisher signer revoked ($signerSha)",
                    entry = entry
                )
            }
        }
        doc.revokedPlugins[pluginId]?.let { entry ->
            return@withLock RevocationCheckResult.Blocked(
                rejectReason = PluginInstallRejectReason.REVOKED_PLUGIN,
                quarantineReason = entry.reason,
                detail = "Plugin '$pluginId' is revoked (${entry.source})",
                entry = entry
            )
        }
        val floor = doc.versionFloors[pluginId]
        if (floor != null && versionCode < floor.minAcceptedVersionCode) {
            return@withLock RevocationCheckResult.Blocked(
                rejectReason = PluginInstallRejectReason.BELOW_MIN_SAFE_VERSION,
                quarantineReason = PluginQuarantineReason.PERMISSION_DENIED,
                detail = "Plugin '$pluginId' versionCode=$versionCode < minAcceptedVersionCode=${floor.minAcceptedVersionCode}"
            )
        }
        RevocationCheckResult.Allowed
    }

    fun revokePackage(
        packageSha256: String,
        pluginId: String? = null,
        signerSha256: String? = null,
        source: PluginRevocationSource,
        reason: PluginQuarantineReason = PluginQuarantineReason.PERMISSION_DENIED,
        evidenceCode: PluginMaliciousEvidenceCode? = null,
        enqueueOutbox: Boolean = true,
        nowMs: Long = System.currentTimeMillis()
    ): PluginRevocationDocument = lock.withLock {
        val pkgSha = PluginStoreSupport.normalizeSha256Strict(packageSha256, "packageSha256")
        val signerSha = PluginStoreSupport.normalizeNullableSha256Strict(signerSha256, "signerSha256")
        pluginId?.let { require(PluginStoreSupport.isValidPluginId(it)) { "Invalid pluginId '$it'" } }
        val doc = readDocumentLocked()
        val revision = nextRevision(doc.revocationRevision)
        val entry = PluginRevocationEntry(
            id = "pkg:$pkgSha",
            scope = PluginRevocationScope.PACKAGE,
            source = source,
            reason = reason,
            evidenceCode = evidenceCode,
            pluginId = pluginId,
            signerSha256 = signerSha,
            recordedAtMs = nowMs
        )
        val nextDoc = doc.copy(
            revocationRevision = revision,
            revokedPackageSha256 = Collections.unmodifiableMap(doc.revokedPackageSha256 + (pkgSha to entry))
        )
        writeDocumentLocked(nextDoc)
        if (enqueueOutbox) {
            appendOutboxLocked(
                PluginRevocationOutboxItem(
                    outboxId = "outbox-$revision-pkg-$pkgSha",
                    revision = revision,
                    action = if (evidenceCode != null) PluginRevocationAction.QUARANTINE_SECURITY else PluginRevocationAction.REVOKE_PLUGIN,
                    pluginId = pluginId,
                    packageSha256 = pkgSha,
                    signerSha256 = signerSha,
                    source = source,
                    evidenceCode = evidenceCode,
                    createdAtMs = nowMs
                )
            )
        }
        nextDoc
    }

    fun revokePlugin(
        pluginId: String,
        signerSha256: String? = null,
        packageSha256: String? = null,
        source: PluginRevocationSource,
        reason: PluginQuarantineReason = PluginQuarantineReason.PERMISSION_DENIED,
        evidenceCode: PluginMaliciousEvidenceCode? = null,
        enqueueOutbox: Boolean = true,
        nowMs: Long = System.currentTimeMillis()
    ): PluginRevocationDocument = lock.withLock {
        require(PluginStoreSupport.isValidPluginId(pluginId)) { "Invalid pluginId '$pluginId'" }
        val pkgSha = PluginStoreSupport.normalizeNullableSha256Strict(packageSha256, "packageSha256")
        val signerSha = PluginStoreSupport.normalizeNullableSha256Strict(signerSha256, "signerSha256")
        val doc = readDocumentLocked()
        val revision = nextRevision(doc.revocationRevision)
        val entry = PluginRevocationEntry(
            id = "plugin:$pluginId",
            scope = PluginRevocationScope.PLUGIN_AND_SIGNER,
            source = source,
            reason = reason,
            evidenceCode = evidenceCode,
            pluginId = pluginId,
            signerSha256 = signerSha,
            recordedAtMs = nowMs
        )
        val nextDoc = doc.copy(
            revocationRevision = revision,
            revokedPlugins = Collections.unmodifiableMap(doc.revokedPlugins + (pluginId to entry))
        )
        writeDocumentLocked(nextDoc)
        if (enqueueOutbox) {
            appendOutboxLocked(
                PluginRevocationOutboxItem(
                    outboxId = "outbox-$revision-plugin-$pluginId",
                    revision = revision,
                    action = if (evidenceCode != null) PluginRevocationAction.QUARANTINE_SECURITY else PluginRevocationAction.REVOKE_PLUGIN,
                    pluginId = pluginId,
                    packageSha256 = pkgSha,
                    signerSha256 = signerSha,
                    source = source,
                    evidenceCode = evidenceCode,
                    createdAtMs = nowMs
                )
            )
        }
        nextDoc
    }

    fun revokeSigner(
        signerSha256: String,
        source: PluginRevocationSource,
        reason: PluginQuarantineReason = PluginQuarantineReason.SIGNATURE_MISMATCH,
        evidenceCode: PluginMaliciousEvidenceCode? = null,
        enqueueOutbox: Boolean = true,
        nowMs: Long = System.currentTimeMillis()
    ): PluginRevocationDocument = lock.withLock {
        val normalizedSigner = PluginStoreSupport.normalizeSha256Strict(signerSha256, "signerSha256")
        val doc = readDocumentLocked()
        val revision = nextRevision(doc.revocationRevision)
        val entry = PluginRevocationEntry(
            id = "signer:$normalizedSigner",
            scope = PluginRevocationScope.PUBLISHER_SIGNER,
            source = source,
            reason = reason,
            evidenceCode = evidenceCode,
            signerSha256 = normalizedSigner,
            recordedAtMs = nowMs
        )
        val nextDoc = doc.copy(
            revocationRevision = revision,
            revokedSignerKeyHashes = Collections.unmodifiableMap(doc.revokedSignerKeyHashes + (normalizedSigner to entry))
        )
        writeDocumentLocked(nextDoc)
        if (enqueueOutbox) {
            appendOutboxLocked(
                PluginRevocationOutboxItem(
                    outboxId = "outbox-$revision-signer-$normalizedSigner",
                    revision = revision,
                    action = PluginRevocationAction.REVOKE_PUBLISHER,
                    pluginId = null,
                    packageSha256 = null,
                    signerSha256 = normalizedSigner,
                    source = source,
                    evidenceCode = evidenceCode,
                    createdAtMs = nowMs
                )
            )
        }
        nextDoc
    }

    fun raiseMinSafeVersion(pluginId: String, minSafeVersionCode: Int): PluginRevocationDocument = lock.withLock {
        require(PluginStoreSupport.isValidPluginId(pluginId)) { "Invalid pluginId '$pluginId'" }
        require(minSafeVersionCode > 0) { "minSafeVersionCode must be positive: $minSafeVersionCode" }
        val doc = readDocumentLocked()
        val existing = doc.versionFloors[pluginId]
        val nextMin = maxOf(existing?.minAcceptedVersionCode ?: 1, minSafeVersionCode)
        val nextSeen = maxOf(existing?.highestSeenVersionCode ?: minSafeVersionCode, nextMin)
        if (existing != null && existing.minAcceptedVersionCode == nextMin && existing.highestSeenVersionCode == nextSeen) {
            return@withLock doc
        }
        val nextDoc = doc.copy(
            revocationRevision = nextRevision(doc.revocationRevision),
            versionFloors = Collections.unmodifiableMap(
                doc.versionFloors + (pluginId to PluginVersionFloor(pluginId, nextSeen, nextMin))
            )
        )
        writeDocumentLocked(nextDoc)
        nextDoc
    }

    fun recordSeenVersion(pluginId: String, versionCode: Int): PluginRevocationDocument = lock.withLock {
        require(PluginStoreSupport.isValidPluginId(pluginId)) { "Invalid pluginId '$pluginId'" }
        require(versionCode > 0) { "versionCode must be positive: $versionCode" }
        val doc = readDocumentLocked()
        val existing = doc.versionFloors[pluginId]
        val nextSeen = maxOf(existing?.highestSeenVersionCode ?: 0, versionCode)
        val nextMin = existing?.minAcceptedVersionCode ?: 1
        if (existing != null && existing.highestSeenVersionCode == nextSeen) {
            return@withLock doc
        }
        val nextDoc = doc.copy(
            revocationRevision = nextRevision(doc.revocationRevision),
            versionFloors = Collections.unmodifiableMap(
                doc.versionFloors + (pluginId to PluginVersionFloor(pluginId, nextSeen, nextMin))
            )
        )
        writeDocumentLocked(nextDoc)
        nextDoc
    }

    /**
     * 仅允许在用户主动重新启用本地曾手工撤销的插件时清除 `USER_LOCAL` 插件级 tombstone；
     * 来自 `SECURITY_GATEWAY` 或 `OFFICIAL_SIGNED_FEED` 的撤销永不被本接口清除。
     */
    fun clearUserTombstoneExplicitly(pluginId: String): Boolean = lock.withLock {
        if (!PluginStoreSupport.isValidPluginId(pluginId)) return@withLock false
        val doc = readDocumentLocked()
        val existing = doc.revokedPlugins[pluginId] ?: return@withLock false
        if (existing.source != PluginRevocationSource.USER_LOCAL) return@withLock false
        val nextDoc = doc.copy(
            revocationRevision = nextRevision(doc.revocationRevision),
            revokedPlugins = Collections.unmodifiableMap(doc.revokedPlugins - pluginId)
        )
        writeDocumentLocked(nextDoc)
        true
    }

    fun acknowledgeOutbox(outboxId: String): Boolean = lock.withLock {
        val current = readOutboxLocked()
        val filtered = current.filterNot { it.outboxId == outboxId }
        if (filtered.size == current.size) return@withLock false
        writeOutboxLocked(filtered)
        true
    }

    private fun readDocumentLocked(): PluginRevocationDocument {
        val raw = PluginStoreSupport.readUtf8Strict(
            storeName = STORE_REVOCATIONS,
            rootDir = rootDir,
            relativeDir = SECURITY_DIR,
            fileName = REVOCATIONS_FILE
        ) ?: return PluginRevocationDocument()
        return try {
            decodeDocument(raw)
        } catch (ex: PluginStoreCorruptException) {
            throw ex
        } catch (err: Throwable) {
            throw PluginStoreCorruptException(STORE_REVOCATIONS, "Malformed revocations JSON: ${err.message}", err)
        }
    }

    private fun writeDocumentLocked(doc: PluginRevocationDocument) {
        PluginStoreSupport.writeUtf8Atomically(
            storeName = STORE_REVOCATIONS,
            rootDir = rootDir,
            relativeDir = SECURITY_DIR,
            fileName = REVOCATIONS_FILE,
            json = encodeDocument(doc),
            enforcePermissions = enforcePosixPermissions,
            publicationLock = lock
        )
    }

    private fun readOutboxLocked(): List<PluginRevocationOutboxItem> {
        val raw = PluginStoreSupport.readUtf8Strict(
            storeName = STORE_OUTBOX,
            rootDir = rootDir,
            relativeDir = SECURITY_DIR,
            fileName = OUTBOX_FILE
        ) ?: return emptyList()
        return try {
            decodeOutbox(raw)
        } catch (ex: PluginStoreCorruptException) {
            throw ex
        } catch (err: Throwable) {
            throw PluginStoreCorruptException(STORE_OUTBOX, "Malformed outbox JSON: ${err.message}", err)
        }
    }

    private fun writeOutboxLocked(items: List<PluginRevocationOutboxItem>) {
        PluginStoreSupport.writeUtf8Atomically(
            storeName = STORE_OUTBOX,
            rootDir = rootDir,
            relativeDir = SECURITY_DIR,
            fileName = OUTBOX_FILE,
            json = encodeOutbox(items),
            enforcePermissions = enforcePosixPermissions,
            publicationLock = lock
        )
    }

    private fun appendOutboxLocked(item: PluginRevocationOutboxItem) {
        val current = readOutboxLocked()
        val bounded = (current + item).takeLast(MAX_OUTBOX_ITEMS)
        writeOutboxLocked(bounded)
    }

    private fun nextRevision(current: Long): Long =
        if (current == Long.MAX_VALUE) Long.MAX_VALUE else (current + 1L).coerceAtLeast(1L)

    companion object {
        private const val STORE_REVOCATIONS = "plugin_revocations"
        private const val STORE_OUTBOX = "revocation_outbox"
        private const val SECURITY_DIR = "security"
        private const val REVOCATIONS_FILE = "plugin_revocations.json"
        private const val OUTBOX_FILE = "revocation_outbox.json"
        private const val OUTBOX_SCHEMA_VERSION = 1
        private const val MAX_OUTBOX_ITEMS = 256

        private fun encodeDocument(doc: PluginRevocationDocument): String {
            require(doc.schemaVersion == PluginRevocationDocument.CURRENT_SCHEMA_VERSION) {
                "Unsupported revocation schemaVersion=${doc.schemaVersion}"
            }
            require(doc.revocationRevision >= 0L) { "Negative revocationRevision" }
            val pkgs = JSONObject()
            for (k in doc.revokedPackageSha256.keys.sorted()) {
                pkgs.put(k, encodeEntry(doc.revokedPackageSha256.getValue(k)))
            }
            val plugins = JSONObject()
            for (k in doc.revokedPlugins.keys.sorted()) {
                plugins.put(k, encodeEntry(doc.revokedPlugins.getValue(k)))
            }
            val signers = JSONObject()
            for (k in doc.revokedSignerKeyHashes.keys.sorted()) {
                signers.put(k, encodeEntry(doc.revokedSignerKeyHashes.getValue(k)))
            }
            val floors = JSONArray()
            for (pluginId in doc.versionFloors.keys.sorted()) {
                val floor = doc.versionFloors.getValue(pluginId)
                floors.put(
                    JSONObject()
                        .put("pluginId", floor.pluginId)
                        .put("highestSeenVersionCode", floor.highestSeenVersionCode)
                        .put("minAcceptedVersionCode", floor.minAcceptedVersionCode)
                )
            }
            return JSONObject()
                .put("schemaVersion", doc.schemaVersion)
                .put("revocationRevision", doc.revocationRevision)
                .put("revokedPackageSha256", pkgs)
                .put("revokedPlugins", plugins)
                .put("revokedSignerKeyHashes", signers)
                .put("versionFloors", floors)
                .toString()
        }

        private fun decodeDocument(raw: String): PluginRevocationDocument {
            val root = JSONObject(raw)
            val schema = PluginStoreSupport.reqInt(root, "schemaVersion")
            require(schema == PluginRevocationDocument.CURRENT_SCHEMA_VERSION) {
                "Unsupported plugin_revocations schemaVersion=$schema"
            }
            val revision = PluginStoreSupport.reqLong(root, "revocationRevision")
            require(revision >= 0L) { "Negative revocationRevision" }

            val pkgsObj = root.get("revokedPackageSha256") as? JSONObject ?: error("revokedPackageSha256 must be object")
            val pkgs = LinkedHashMap<String, PluginRevocationEntry>()
            val pkgKeys = pkgsObj.keys()
            while (pkgKeys.hasNext()) {
                val key = pkgKeys.next()
                val normalized = PluginStoreSupport.normalizeSha256Strict(key, "revokedPackageSha256 key")
                pkgs[normalized] = decodeEntry(pkgsObj.getJSONObject(key))
            }

            val pluginsObj = root.get("revokedPlugins") as? JSONObject ?: error("revokedPlugins must be object")
            val plugins = LinkedHashMap<String, PluginRevocationEntry>()
            val pluginKeys = pluginsObj.keys()
            while (pluginKeys.hasNext()) {
                val key = pluginKeys.next()
                require(PluginStoreSupport.isValidPluginId(key)) { "Invalid revoked pluginId '$key'" }
                plugins[key] = decodeEntry(pluginsObj.getJSONObject(key))
            }

            val signersObj = root.get("revokedSignerKeyHashes") as? JSONObject ?: error("revokedSignerKeyHashes must be object")
            val signers = LinkedHashMap<String, PluginRevocationEntry>()
            val signerKeys = signersObj.keys()
            while (signerKeys.hasNext()) {
                val key = signerKeys.next()
                val normalized = PluginStoreSupport.normalizeSha256Strict(key, "revokedSignerKeyHashes key")
                signers[normalized] = decodeEntry(signersObj.getJSONObject(key))
            }

            val floorsArr = root.get("versionFloors") as? JSONArray ?: error("versionFloors must be array")
            val floors = LinkedHashMap<String, PluginVersionFloor>(floorsArr.length())
            for (i in 0 until floorsArr.length()) {
                val f = floorsArr.opt(i) as? JSONObject ?: error("versionFloor must be object")
                val pluginId = PluginStoreSupport.reqString(f, "pluginId")
                require(PluginStoreSupport.isValidPluginId(pluginId)) { "Invalid floor pluginId '$pluginId'" }
                val highest = PluginStoreSupport.reqInt(f, "highestSeenVersionCode")
                val minAcc = PluginStoreSupport.reqInt(f, "minAcceptedVersionCode")
                require(highest > 0 && minAcc > 0 && minAcc <= highest) {
                    "Invalid version floor range ($minAcc..$highest) for '$pluginId'"
                }
                floors[pluginId] = PluginVersionFloor(pluginId, highest, minAcc)
            }

            return PluginRevocationDocument(
                schemaVersion = schema,
                revocationRevision = revision,
                revokedPackageSha256 = Collections.unmodifiableMap(pkgs),
                revokedPlugins = Collections.unmodifiableMap(plugins),
                revokedSignerKeyHashes = Collections.unmodifiableMap(signers),
                versionFloors = Collections.unmodifiableMap(floors)
            )
        }

        private fun encodeEntry(entry: PluginRevocationEntry): JSONObject {
            val obj = JSONObject()
                .put("id", entry.id)
                .put("scope", entry.scope.name)
                .put("source", entry.source.name)
                .put("reason", entry.reason.name)
                .put("recordedAtMs", entry.recordedAtMs)
            entry.evidenceCode?.let { obj.put("evidenceCode", it.name) }
            entry.pluginId?.let { obj.put("pluginId", it) }
            entry.signerSha256?.let { obj.put("signerSha256", PluginStoreSupport.normalizeSha256Strict(it, "signerSha256")) }
            entry.minSafeVersionCode?.let { obj.put("minSafeVersionCode", it) }
            return obj
        }

        private fun decodeEntry(obj: JSONObject): PluginRevocationEntry {
            val evidenceCode = PluginStoreSupport.optNullableString(obj, "evidenceCode")
                ?.let { PluginMaliciousEvidenceCode.valueOf(it) }
            val minSafeVersion = if (obj.has("minSafeVersionCode") && !obj.isNull("minSafeVersionCode")) {
                PluginStoreSupport.reqInt(obj, "minSafeVersionCode").also { require(it > 0) }
            } else null
            val pluginId = PluginStoreSupport.optNullableString(obj, "pluginId")?.also {
                require(PluginStoreSupport.isValidPluginId(it)) { "Invalid pluginId '$it'" }
            }
            val signer = PluginStoreSupport.normalizeNullableSha256Strict(
                PluginStoreSupport.optNullableString(obj, "signerSha256"),
                "signerSha256"
            )
            return PluginRevocationEntry(
                id = PluginStoreSupport.reqString(obj, "id"),
                scope = PluginRevocationScope.valueOf(PluginStoreSupport.reqString(obj, "scope")),
                source = PluginRevocationSource.valueOf(PluginStoreSupport.reqString(obj, "source")),
                reason = PluginQuarantineReason.valueOf(PluginStoreSupport.reqString(obj, "reason")),
                evidenceCode = evidenceCode,
                pluginId = pluginId,
                signerSha256 = signer,
                minSafeVersionCode = minSafeVersion,
                recordedAtMs = PluginStoreSupport.optLong(obj, "recordedAtMs", 0L)
            )
        }

        private fun encodeOutbox(items: List<PluginRevocationOutboxItem>): String {
            val arr = JSONArray()
            for (item in items) {
                val obj = JSONObject()
                    .put("outboxId", item.outboxId)
                    .put("revision", item.revision)
                    .put("action", item.action.name)
                    .put("source", item.source.name)
                    .put("createdAtMs", item.createdAtMs)
                item.pluginId?.let { obj.put("pluginId", it) }
                item.packageSha256?.let { obj.put("packageSha256", it) }
                item.signerSha256?.let { obj.put("signerSha256", it) }
                item.evidenceCode?.let { obj.put("evidenceCode", it.name) }
                arr.put(obj)
            }
            return JSONObject()
                .put("schemaVersion", OUTBOX_SCHEMA_VERSION)
                .put("items", arr)
                .toString()
        }

        private fun decodeOutbox(raw: String): List<PluginRevocationOutboxItem> {
            val root = JSONObject(raw)
            val schema = PluginStoreSupport.reqInt(root, "schemaVersion")
            require(schema == OUTBOX_SCHEMA_VERSION) { "Unsupported outbox schemaVersion=$schema" }
            val arr = root.get("items") as? JSONArray ?: error("items must be array")
            val items = ArrayList<PluginRevocationOutboxItem>(arr.length())
            for (i in 0 until arr.length()) {
                val obj = arr.opt(i) as? JSONObject ?: error("outbox item must be object")
                val action = PluginRevocationAction.valueOf(PluginStoreSupport.reqString(obj, "action"))
                val evidence = PluginStoreSupport.optNullableString(obj, "evidenceCode")
                    ?.let { PluginMaliciousEvidenceCode.valueOf(it) }
                items += PluginRevocationOutboxItem(
                    outboxId = PluginStoreSupport.reqString(obj, "outboxId"),
                    revision = PluginStoreSupport.reqLong(obj, "revision"),
                    action = action,
                    pluginId = PluginStoreSupport.optNullableString(obj, "pluginId"),
                    packageSha256 = PluginStoreSupport.normalizeNullableSha256Strict(
                        PluginStoreSupport.optNullableString(obj, "packageSha256"),
                        "packageSha256"
                    ),
                    signerSha256 = PluginStoreSupport.normalizeNullableSha256Strict(
                        PluginStoreSupport.optNullableString(obj, "signerSha256"),
                        "signerSha256"
                    ),
                    source = PluginRevocationSource.valueOf(PluginStoreSupport.reqString(obj, "source")),
                    evidenceCode = evidence,
                    createdAtMs = PluginStoreSupport.optLong(obj, "createdAtMs", 0L)
                )
            }
            return Collections.unmodifiableList(items)
        }
    }
}

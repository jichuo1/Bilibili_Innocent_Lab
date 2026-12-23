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
import com.bilab.plugin.api.model.PluginTier
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.Collections
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * 模块私有独立权限授权存储（`grants/plugin_grants.json`）。
 *
 * 与清单、普通设置及 SAF 备份彻底隔离：
 * - 声明即请求，必须经模块侧用户授权写入本存储；
 * - 升级按权限闭包计算 diff：signer 连续且仍声明的旧授权保留，新增不继承，删除即失效；
 * - signer/tier 变化或损坏一律 fail-closed 并撤销旧继承。
 */
internal class PluginGrantStore(
    private val rootDir: File,
    private val enforcePosixPermissions: Boolean = true
) {
    private val lock = ReentrantLock()

    fun readDocument(): PluginGrantDocument = lock.withLock {
        readDocumentLocked()
    }

    fun grantFor(pluginId: String): PluginPermissionGrantRecord? = lock.withLock {
        if (!PluginStoreSupport.isValidPluginId(pluginId)) return@withLock null
        readDocumentLocked().records[pluginId]
    }

    fun recordGrant(
        pluginId: String,
        versionCode: Int,
        packageSha256: String,
        tier: PluginTier,
        verifiedSignerSha256: String?,
        permissions: Set<PluginPermission>,
        scope: PluginGrantScope = PluginGrantScope.PERSISTENT,
        nowMs: Long = System.currentTimeMillis()
    ): PluginPermissionGrantRecord = lock.withLock {
        require(PluginStoreSupport.isValidPluginId(pluginId)) { "Invalid pluginId '$pluginId'" }
        require(versionCode > 0) { "Invalid versionCode=$versionCode" }
        val normalizedPkg = PluginStoreSupport.normalizeSha256Strict(packageSha256, "packageSha256")
        val normalizedSigner = PluginStoreSupport.normalizeNullableSha256Strict(verifiedSignerSha256, "verifiedSignerSha256")
        val doc = readDocumentLocked()
        val record = PluginPermissionGrantRecord(
            pluginId = pluginId,
            versionCode = versionCode,
            packageSha256 = normalizedPkg,
            tier = tier,
            verifiedSignerSha256 = normalizedSigner,
            grantedPermissions = expandPermissionClosure(permissions),
            scope = scope,
            updatedAtMs = nowMs
        )
        val nextRecords = doc.records.toMutableMap().apply { put(pluginId, record) }
        writeDocumentLocked(
            PluginGrantDocument(
                schemaVersion = PluginGrantDocument.CURRENT_SCHEMA_VERSION,
                authorizationRevision = nextRevision(doc.authorizationRevision),
                records = Collections.unmodifiableMap(nextRecords)
            )
        )
        record
    }

    fun applyUpgradeGrant(
        manifest: PluginManifest,
        packageSha256: String,
        verifiedSignerSha256: String?,
        grantAdded: Boolean = false,
        nowMs: Long = System.currentTimeMillis(),
        trustedPreviousSignerSha256: String? = null
    ): PluginPermissionUpgradeDiff = lock.withLock {
        val doc = readDocumentLocked()
        val existing = doc.records[manifest.id]
        val normalizedPkg = PluginStoreSupport.normalizeSha256Strict(packageSha256, "packageSha256")
        val normalizedSigner = PluginStoreSupport.normalizeNullableSha256Strict(verifiedSignerSha256, "verifiedSignerSha256")
        val diff = computeUpgradeDiff(
            existing = existing,
            incomingManifest = manifest,
            incomingVerifiedSignerSha256 = normalizedSigner,
            trustedPreviousSignerSha256 = trustedPreviousSignerSha256
        )

        val nextGranted: Set<PluginPermission>? = when {
            grantAdded -> expandPermissionClosure(manifest.permissions)
            existing != null && diff.signerContinuous && diff.tierUnchanged -> diff.retainedPermissions
            else -> null
        }

        val nextRecords = doc.records.toMutableMap()
        if (nextGranted != null) {
            nextRecords[manifest.id] = PluginPermissionGrantRecord(
                pluginId = manifest.id,
                versionCode = manifest.versionCode,
                packageSha256 = normalizedPkg,
                tier = manifest.tier,
                verifiedSignerSha256 = normalizedSigner,
                grantedPermissions = nextGranted,
                scope = existing?.scope ?: PluginGrantScope.PERSISTENT,
                updatedAtMs = nowMs
            )
        } else {
            nextRecords.remove(manifest.id)
        }
        writeDocumentLocked(
            PluginGrantDocument(
                schemaVersion = PluginGrantDocument.CURRENT_SCHEMA_VERSION,
                authorizationRevision = nextRevision(doc.authorizationRevision),
                records = Collections.unmodifiableMap(nextRecords)
            )
        )
        diff
    }

    fun revokeGrant(pluginId: String): Boolean = lock.withLock {
        if (!PluginStoreSupport.isValidPluginId(pluginId)) return@withLock false
        val doc = readDocumentLocked()
        if (!doc.records.containsKey(pluginId)) return@withLock false
        val nextRecords = doc.records.toMutableMap().apply { remove(pluginId) }
        writeDocumentLocked(
            PluginGrantDocument(
                schemaVersion = PluginGrantDocument.CURRENT_SCHEMA_VERSION,
                authorizationRevision = nextRevision(doc.authorizationRevision),
                records = Collections.unmodifiableMap(nextRecords)
            )
        )
        true
    }

    fun revokeBySigner(signerSha256: String): Int = lock.withLock {
        val normalizedSigner = PluginStoreSupport.normalizeSha256Strict(signerSha256, "signerSha256")
        val doc = readDocumentLocked()
        val nextRecords = doc.records.filterValues { it.verifiedSignerSha256 != normalizedSigner }
        val removedCount = doc.records.size - nextRecords.size
        if (removedCount > 0) {
            writeDocumentLocked(
                PluginGrantDocument(
                    schemaVersion = PluginGrantDocument.CURRENT_SCHEMA_VERSION,
                    authorizationRevision = nextRevision(doc.authorizationRevision),
                    records = Collections.unmodifiableMap(nextRecords)
                )
            )
        }
        removedCount
    }

    private fun readDocumentLocked(): PluginGrantDocument {
        val raw = PluginStoreSupport.readUtf8Strict(
            storeName = STORE_NAME,
            rootDir = rootDir,
            relativeDir = GRANTS_DIR,
            fileName = GRANTS_FILE
        ) ?: return PluginGrantDocument()
        return try {
            decodeDocument(raw)
        } catch (ex: PluginStoreCorruptException) {
            throw ex
        } catch (err: Throwable) {
            throw PluginStoreCorruptException(STORE_NAME, "Malformed grants JSON: ${err.message}", err)
        }
    }

    private fun writeDocumentLocked(doc: PluginGrantDocument) {
        PluginStoreSupport.writeUtf8Atomically(
            storeName = STORE_NAME,
            rootDir = rootDir,
            relativeDir = GRANTS_DIR,
            fileName = GRANTS_FILE,
            json = encodeDocument(doc),
            enforcePermissions = enforcePosixPermissions,
            publicationLock = lock
        )
    }

    private fun nextRevision(current: Long): Long =
        if (current == Long.MAX_VALUE) Long.MAX_VALUE else (current + 1L).coerceAtLeast(1L)

    companion object {
        private const val STORE_NAME = "plugin_grants"
        private const val GRANTS_DIR = "grants"
        private const val GRANTS_FILE = "plugin_grants.json"

        fun expandPermissionClosure(permissions: Set<PluginPermission>): Set<PluginPermission> {
            if (permissions.isEmpty()) return emptySet()
            return PluginPermission.entries.filterTo(linkedSetOf()) { candidate ->
                permissions.any { declared -> declared.includes(candidate) }
            }.let(Collections::unmodifiableSet)
        }

        fun computeUpgradeDiff(
            existing: PluginPermissionGrantRecord?,
            incomingManifest: PluginManifest,
            incomingVerifiedSignerSha256: String?,
            trustedPreviousSignerSha256: String? = null
        ): PluginPermissionUpgradeDiff {
            val normalizedIncomingSigner = PluginStoreSupport.normalizeNullableSha256Strict(
                incomingVerifiedSignerSha256,
                "incomingVerifiedSignerSha256"
            )
            val normalizedPreviousSigner = PluginStoreSupport.normalizeNullableSha256Strict(
                trustedPreviousSignerSha256,
                "trustedPreviousSignerSha256"
            )
            val incomingClosure = expandPermissionClosure(incomingManifest.permissions)
            if (existing == null) {
                return PluginPermissionUpgradeDiff(
                    signerContinuous = false,
                    tierUnchanged = false,
                    retainedPermissions = emptySet(),
                    addedPermissions = incomingClosure,
                    removedPermissions = emptySet(),
                    requiresReauthorization = incomingClosure.isNotEmpty()
                )
            }
            val existingClosure = expandPermissionClosure(existing.grantedPermissions)
            val signerContinuous = existing.verifiedSignerSha256 == normalizedIncomingSigner ||
                (normalizedPreviousSigner != null && existing.verifiedSignerSha256 == normalizedPreviousSigner)
            val tierUnchanged = existing.tier == incomingManifest.tier
            if (!signerContinuous || !tierUnchanged) {
                return PluginPermissionUpgradeDiff(
                    signerContinuous = signerContinuous,
                    tierUnchanged = tierUnchanged,
                    retainedPermissions = emptySet(),
                    addedPermissions = incomingClosure,
                    removedPermissions = existingClosure,
                    requiresReauthorization = true
                )
            }
            val retained = existingClosure.filterTo(linkedSetOf()) { it in incomingClosure }
                .let(Collections::unmodifiableSet)
            val added = incomingClosure.filterTo(linkedSetOf()) { it !in existingClosure }
                .let(Collections::unmodifiableSet)
            val removed = existingClosure.filterTo(linkedSetOf()) { it !in incomingClosure }
                .let(Collections::unmodifiableSet)
            return PluginPermissionUpgradeDiff(
                signerContinuous = true,
                tierUnchanged = true,
                retainedPermissions = retained,
                addedPermissions = added,
                removedPermissions = removed,
                requiresReauthorization = added.isNotEmpty()
            )
        }

        private fun encodeDocument(doc: PluginGrantDocument): String {
            require(doc.schemaVersion == PluginGrantDocument.CURRENT_SCHEMA_VERSION) {
                "Unsupported grant schemaVersion=${doc.schemaVersion}"
            }
            require(doc.authorizationRevision >= 0L) { "Negative authorizationRevision" }
            val arr = JSONArray()
            for (pluginId in doc.records.keys.sorted()) {
                val r = doc.records.getValue(pluginId)
                require(PluginStoreSupport.isValidPluginId(r.pluginId) && r.pluginId == pluginId) {
                    "Invalid grant pluginId '$pluginId'"
                }
                val perms = JSONArray(r.grantedPermissions.map { it.name }.sorted())
                val obj = JSONObject()
                    .put("pluginId", r.pluginId)
                    .put("versionCode", r.versionCode)
                    .put("packageSha256", PluginStoreSupport.normalizeSha256Strict(r.packageSha256, "packageSha256"))
                    .put("tier", r.tier.name)
                    .put("grantedPermissions", perms)
                    .put("scope", r.scope.name)
                    .put("updatedAtMs", r.updatedAtMs)
                PluginStoreSupport.normalizeNullableSha256Strict(r.verifiedSignerSha256, "verifiedSignerSha256")
                    ?.let { obj.put("verifiedSignerSha256", it) }
                arr.put(obj)
            }
            return JSONObject()
                .put("schemaVersion", doc.schemaVersion)
                .put("authorizationRevision", doc.authorizationRevision)
                .put("records", arr)
                .toString()
        }

        private fun decodeDocument(raw: String): PluginGrantDocument {
            val root = JSONObject(raw)
            val schema = PluginStoreSupport.reqInt(root, "schemaVersion")
            require(schema == PluginGrantDocument.CURRENT_SCHEMA_VERSION) {
                "Unsupported plugin_grants schemaVersion=$schema"
            }
            val revision = PluginStoreSupport.reqLong(root, "authorizationRevision")
            require(revision >= 0L) { "Negative authorizationRevision" }
            val arr = root.get("records") as? JSONArray ?: error("records must be array")
            val records = LinkedHashMap<String, PluginPermissionGrantRecord>(arr.length())
            for (i in 0 until arr.length()) {
                val obj = arr.opt(i) as? JSONObject ?: error("grant record must be object")
                val pluginId = PluginStoreSupport.reqString(obj, "pluginId")
                require(PluginStoreSupport.isValidPluginId(pluginId)) { "Invalid grant pluginId '$pluginId'" }
                require(!records.containsKey(pluginId)) { "Duplicate grant record '$pluginId'" }
                val versionCode = PluginStoreSupport.reqInt(obj, "versionCode")
                require(versionCode > 0) { "Invalid grant versionCode=$versionCode" }
                val packageSha256 = PluginStoreSupport.normalizeSha256Strict(
                    PluginStoreSupport.reqString(obj, "packageSha256"),
                    "packageSha256"
                )
                val tier = PluginTier.valueOf(PluginStoreSupport.reqString(obj, "tier"))
                val signer = PluginStoreSupport.normalizeNullableSha256Strict(
                    PluginStoreSupport.optNullableString(obj, "verifiedSignerSha256"),
                    "verifiedSignerSha256"
                )
                val permsArr = obj.get("grantedPermissions") as? JSONArray ?: error("grantedPermissions must be array")
                val perms = linkedSetOf<PluginPermission>()
                for (j in 0 until permsArr.length()) {
                    val permName = permsArr.opt(j) as? String ?: error("permission must be string")
                    perms += PluginPermission.valueOf(permName)
                }
                val scope = PluginGrantScope.valueOf(PluginStoreSupport.reqString(obj, "scope"))
                val updatedAtMs = PluginStoreSupport.optLong(obj, "updatedAtMs", 0L)
                records[pluginId] = PluginPermissionGrantRecord(
                    pluginId = pluginId,
                    versionCode = versionCode,
                    packageSha256 = packageSha256,
                    tier = tier,
                    verifiedSignerSha256 = signer,
                    grantedPermissions = Collections.unmodifiableSet(perms),
                    scope = scope,
                    updatedAtMs = updatedAtMs
                )
            }
            return PluginGrantDocument(
                schemaVersion = schema,
                authorizationRevision = revision,
                records = Collections.unmodifiableMap(records)
            )
        }
    }
}

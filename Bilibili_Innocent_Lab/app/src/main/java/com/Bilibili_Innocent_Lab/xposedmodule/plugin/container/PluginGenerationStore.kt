// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.plugin.container

import com.Bilibili_Innocent_Lab.xposedmodule.plugin.state.PluginActivationJournalEntry
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.state.PluginActivationJournalStatus
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.state.PluginGenerationRecord
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.state.PluginGenerationSlot
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.state.PluginGenerationState
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.state.PluginGenerationsDocument
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.state.PluginInstallAction
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.state.PluginStoreCorruptException
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.state.PluginStoreSupport
import com.bilab.plugin.api.model.PluginTier
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.Collections

/**
 * 不可变多代仓储与激活提交日志存储（`plugin_generations.json` 与 `activation_journal.json`）。
 *
 * 读取严格执行 fail-closed：任何存在但损坏、越界或非法版本的存储直接抛出 [PluginStoreCorruptException]。
 */
internal class PluginGenerationStore(
    private val rootDir: File,
    private val enforcePosixPermissions: Boolean = true
) {
    private val publicationLock = Any()

    fun readGenerationsStrict(): PluginGenerationsDocument {
        val raw = PluginStoreSupport.readUtf8Strict(
            storeName = STORE_GENERATIONS,
            rootDir = rootDir,
            relativeDir = STORE_DIR,
            fileName = GENERATIONS_FILE
        ) ?: return PluginGenerationsDocument()
        return try {
            decodeGenerations(raw)
        } catch (ex: PluginStoreCorruptException) {
            throw ex
        } catch (err: Throwable) {
            throw PluginStoreCorruptException(STORE_GENERATIONS, "Malformed generations JSON: ${err.message}", err)
        }
    }

    fun writeGenerations(doc: PluginGenerationsDocument) {
        val encoded = encodeGenerations(doc)
        PluginStoreSupport.writeUtf8Atomically(
            storeName = STORE_GENERATIONS,
            rootDir = rootDir,
            relativeDir = STORE_DIR,
            fileName = GENERATIONS_FILE,
            json = encoded,
            enforcePermissions = enforcePosixPermissions,
            publicationLock = publicationLock
        )
    }

    fun readJournalStrict(): PluginActivationJournalEntry? {
        val raw = PluginStoreSupport.readUtf8Strict(
            storeName = STORE_JOURNAL,
            rootDir = rootDir,
            relativeDir = STORE_DIR,
            fileName = JOURNAL_FILE
        ) ?: return null
        return try {
            decodeJournal(raw)
        } catch (ex: PluginStoreCorruptException) {
            throw ex
        } catch (err: Throwable) {
            throw PluginStoreCorruptException(STORE_JOURNAL, "Malformed journal JSON: ${err.message}", err)
        }
    }

    fun writeJournal(entry: PluginActivationJournalEntry) {
        val encoded = encodeJournal(entry)
        PluginStoreSupport.writeUtf8Atomically(
            storeName = STORE_JOURNAL,
            rootDir = rootDir,
            relativeDir = STORE_DIR,
            fileName = JOURNAL_FILE,
            json = encoded,
            enforcePermissions = enforcePosixPermissions,
            publicationLock = publicationLock
        )
    }

    fun clearJournal() {
        PluginStoreSupport.deleteIfExistsStrict(
            storeName = STORE_JOURNAL,
            rootDir = rootDir,
            relativeDir = STORE_DIR,
            fileName = JOURNAL_FILE
        )
    }

    companion object {
        private const val STORE_GENERATIONS = "plugin_generations"
        private const val STORE_JOURNAL = "activation_journal"
        private const val STORE_DIR = "store"
        private const val GENERATIONS_FILE = "plugin_generations.json"
        private const val JOURNAL_FILE = "activation_journal.json"
        private const val JOURNAL_SCHEMA_VERSION = 1

        fun encodeGenerations(doc: PluginGenerationsDocument): String {
            require(doc.schemaVersion == PluginGenerationsDocument.CURRENT_SCHEMA_VERSION) {
                "Unsupported schemaVersion=${doc.schemaVersion}"
            }
            require(doc.revision >= 0L) { "Negative revision=${doc.revision}" }
            val slotsArray = JSONArray()
            for (pluginId in doc.slots.keys.sorted()) {
                val slot = doc.slots.getValue(pluginId)
                require(PluginStoreSupport.isValidPluginId(slot.pluginId) && slot.pluginId == pluginId) {
                    "Invalid slot pluginId '$pluginId'"
                }
                require(slot.nextGeneration >= 1L) { "Invalid nextGeneration=${slot.nextGeneration}" }
                val slotObj = JSONObject()
                    .put("pluginId", slot.pluginId)
                    .put("nextGeneration", slot.nextGeneration)
                slot.active?.let { slotObj.put("active", encodeRecord(it)) }
                slot.candidate?.let { slotObj.put("candidate", encodeRecord(it)) }
                val historyArr = JSONArray()
                for (hist in slot.history.take(PluginGenerationsDocument.MAX_HISTORY_PER_PLUGIN)) {
                    historyArr.put(encodeRecord(hist))
                }
                slotObj.put("history", historyArr)
                slotsArray.put(slotObj)
            }
            return JSONObject()
                .put("schemaVersion", doc.schemaVersion)
                .put("revision", doc.revision)
                .put("slots", slotsArray)
                .toString()
        }

        fun decodeGenerations(raw: String): PluginGenerationsDocument {
            val root = JSONObject(raw)
            val schema = PluginStoreSupport.reqInt(root, "schemaVersion")
            require(schema == PluginGenerationsDocument.CURRENT_SCHEMA_VERSION) {
                "Unsupported plugin_generations schemaVersion=$schema"
            }
            val revision = PluginStoreSupport.reqLong(root, "revision")
            require(revision >= 0L) { "Negative revision" }
            val slotsArr = root.get("slots") as? JSONArray ?: error("slots must be array")
            val slots = LinkedHashMap<String, PluginGenerationSlot>(slotsArr.length())
            for (i in 0 until slotsArr.length()) {
                val obj = slotsArr.opt(i) as? JSONObject ?: error("slot must be object")
                val pluginId = PluginStoreSupport.reqString(obj, "pluginId")
                require(PluginStoreSupport.isValidPluginId(pluginId)) { "Invalid pluginId '$pluginId'" }
                require(!slots.containsKey(pluginId)) { "Duplicate slot for '$pluginId'" }
                val nextGeneration = PluginStoreSupport.reqLong(obj, "nextGeneration")
                require(nextGeneration >= 1L) { "Invalid nextGeneration=$nextGeneration" }
                val active = if (obj.has("active") && !obj.isNull("active")) {
                    decodeRecord(obj.getJSONObject("active"), expectedPluginId = pluginId)
                } else null
                val candidate = if (obj.has("candidate") && !obj.isNull("candidate")) {
                    decodeRecord(obj.getJSONObject("candidate"), expectedPluginId = pluginId)
                } else null
                val historyArr = obj.optJSONArray("history") ?: JSONArray()
                val history = ArrayList<PluginGenerationRecord>(historyArr.length())
                for (j in 0 until historyArr.length()) {
                    val item = historyArr.opt(j) as? JSONObject ?: error("history record must be object")
                    history += decodeRecord(item, expectedPluginId = pluginId)
                }
                slots[pluginId] = PluginGenerationSlot(
                    pluginId = pluginId,
                    nextGeneration = nextGeneration,
                    active = active,
                    candidate = candidate,
                    history = Collections.unmodifiableList(history)
                )
            }
            return PluginGenerationsDocument(
                schemaVersion = schema,
                revision = revision,
                slots = Collections.unmodifiableMap(slots)
            )
        }

        private fun encodeRecord(record: PluginGenerationRecord): JSONObject {
            require(PluginStoreSupport.isValidPluginId(record.pluginId)) { "Invalid record pluginId '${record.pluginId}'" }
            require(record.generation >= 1L && record.versionCode > 0) { "Invalid generation/versionCode" }
            val obj = JSONObject()
                .put("pluginId", record.pluginId)
                .put("generation", record.generation)
                .put("versionCode", record.versionCode)
                .put("versionName", record.versionName)
                .put("tier", record.tier.name)
                .put("packageSha256", PluginStoreSupport.normalizeSha256Strict(record.packageSha256, "packageSha256"))
                .put("relativePackagePath", record.relativePackagePath)
                .put("state", record.state.name)
                .put("enabledOnCommit", record.enabledOnCommit)
                .put("createdAtMs", record.createdAtMs)
            PluginStoreSupport.normalizeNullableSha256Strict(record.verifiedSignerSha256, "verifiedSignerSha256")
                ?.let { obj.put("verifiedSignerSha256", it) }
            return obj
        }

        private fun decodeRecord(obj: JSONObject, expectedPluginId: String): PluginGenerationRecord {
            val pluginId = PluginStoreSupport.reqString(obj, "pluginId")
            require(pluginId == expectedPluginId) { "Record pluginId '$pluginId' != slot '$expectedPluginId'" }
            val generation = PluginStoreSupport.reqLong(obj, "generation")
            val versionCode = PluginStoreSupport.reqInt(obj, "versionCode")
            require(generation >= 1L && versionCode > 0) { "Invalid generation/versionCode" }
            val versionName = PluginStoreSupport.reqString(obj, "versionName")
            val tier = PluginTier.valueOf(PluginStoreSupport.reqString(obj, "tier"))
            val sha = PluginStoreSupport.normalizeSha256Strict(
                PluginStoreSupport.reqString(obj, "packageSha256"),
                "packageSha256"
            )
            val signer = PluginStoreSupport.normalizeNullableSha256Strict(
                PluginStoreSupport.optNullableString(obj, "verifiedSignerSha256"),
                "verifiedSignerSha256"
            )
            val relPath = PluginStoreSupport.reqString(obj, "relativePackagePath")
            require(!relPath.startsWith("/") && !relPath.contains("..")) { "Unsafe relative path '$relPath'" }
            val state = PluginGenerationState.valueOf(PluginStoreSupport.reqString(obj, "state"))
            val enabledOnCommit = PluginStoreSupport.optBoolean(obj, "enabledOnCommit", true)
            val createdAtMs = PluginStoreSupport.optLong(obj, "createdAtMs", 0L)
            return PluginGenerationRecord(
                pluginId = pluginId,
                generation = generation,
                versionCode = versionCode,
                versionName = versionName,
                tier = tier,
                packageSha256 = sha,
                verifiedSignerSha256 = signer,
                relativePackagePath = relPath,
                state = state,
                enabledOnCommit = enabledOnCommit,
                createdAtMs = createdAtMs
            )
        }

        private fun encodeJournal(entry: PluginActivationJournalEntry): String {
            require(PluginStoreSupport.isValidPluginId(entry.pluginId)) { "Invalid journal pluginId" }
            val obj = JSONObject()
                .put("schemaVersion", JOURNAL_SCHEMA_VERSION)
                .put("transactionId", entry.transactionId)
                .put("pluginId", entry.pluginId)
                .put("action", entry.action.name)
                .put("status", entry.status.name)
                .put("targetGeneration", entry.targetGeneration)
                .put("targetVersionCode", entry.targetVersionCode)
                .put("targetPackageSha256", PluginStoreSupport.normalizeSha256Strict(entry.targetPackageSha256, "targetPackageSha256"))
                .put("targetEnabled", entry.targetEnabled)
                .put("targetRelativePackagePath", entry.targetRelativePackagePath)
                .put("createdAtMs", entry.createdAtMs)
            entry.grantAdded?.let { obj.put("grantAdded", it) }
            entry.rotationPredecessor?.let { obj.put("rotationPredecessor", it) }
            entry.minimumSafeVersion?.let { obj.put("minimumSafeVersion", it) }
            entry.previousActiveGeneration?.let { obj.put("previousActiveGeneration", it) }
            entry.previousPackageSha256?.let {
                obj.put("previousPackageSha256", PluginStoreSupport.normalizeSha256Strict(it, "previousPackageSha256"))
            }
            return obj.toString()
        }

        private fun decodeJournal(raw: String): PluginActivationJournalEntry {
            val obj = JSONObject(raw)
            val schema = PluginStoreSupport.reqInt(obj, "schemaVersion")
            require(schema == JOURNAL_SCHEMA_VERSION) { "Unsupported journal schemaVersion=$schema" }
            val pluginId = PluginStoreSupport.reqString(obj, "pluginId")
            require(PluginStoreSupport.isValidPluginId(pluginId)) { "Invalid journal pluginId '$pluginId'" }
            val previousActiveGen = if (obj.has("previousActiveGeneration") && !obj.isNull("previousActiveGeneration")) {
                PluginStoreSupport.reqLong(obj, "previousActiveGeneration")
            } else null
            val previousSha = PluginStoreSupport.normalizeNullableSha256Strict(
                PluginStoreSupport.optNullableString(obj, "previousPackageSha256"),
                "previousPackageSha256"
            )
            val relPath = PluginStoreSupport.reqString(obj, "targetRelativePackagePath")
            require(!relPath.startsWith("/") && !relPath.contains("..")) { "Unsafe targetRelativePackagePath '$relPath'" }
            return PluginActivationJournalEntry(
                transactionId = PluginStoreSupport.reqString(obj, "transactionId"),
                pluginId = pluginId,
                action = PluginInstallAction.valueOf(PluginStoreSupport.reqString(obj, "action")),
                status = PluginActivationJournalStatus.valueOf(PluginStoreSupport.reqString(obj, "status")),
                previousActiveGeneration = previousActiveGen,
                previousPackageSha256 = previousSha,
                targetGeneration = PluginStoreSupport.reqLong(obj, "targetGeneration"),
                targetVersionCode = PluginStoreSupport.reqInt(obj, "targetVersionCode"),
                targetPackageSha256 = PluginStoreSupport.normalizeSha256Strict(
                    PluginStoreSupport.reqString(obj, "targetPackageSha256"),
                    "targetPackageSha256"
                ),
                targetEnabled = PluginStoreSupport.reqBoolean(obj, "targetEnabled"),
                targetRelativePackagePath = relPath,
                grantAdded = if (obj.has("grantAdded")) PluginStoreSupport.reqBoolean(obj, "grantAdded") else null,
                rotationPredecessor = PluginStoreSupport.normalizeNullableSha256Strict(
                    PluginStoreSupport.optNullableString(obj, "rotationPredecessor"), "rotationPredecessor"
                ),
                minimumSafeVersion = if (obj.has("minimumSafeVersion")) PluginStoreSupport.reqInt(obj, "minimumSafeVersion") else null,
                createdAtMs = PluginStoreSupport.optLong(obj, "createdAtMs", 0L)
            )
        }
    }
}

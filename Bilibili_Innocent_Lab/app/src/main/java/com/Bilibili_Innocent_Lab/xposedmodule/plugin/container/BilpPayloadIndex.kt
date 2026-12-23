// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.plugin.container

import com.Bilibili_Innocent_Lab.xposedmodule.runtime.payload.ArchiveVerifier
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

internal enum class BilpPayloadKind {
    NATIVE_LIB,
    MODEL_ASSET,
    DEX,
    RESOURCE
}

internal data class BilpPayloadEntry(
    val path: String,
    val capabilityId: String,
    val abi: String?,
    val kind: BilpPayloadKind,
    val size: Long,
    val sha256: String
)

internal data class BilpPayloadIndex(
    val formatVersion: Int = 2,
    val entries: List<BilpPayloadEntry> = emptyList()
) {
    fun entriesFor(capabilityId: String, runtimeAbi: String?): List<BilpPayloadEntry> =
        entries.filter { entry ->
            entry.capabilityId == capabilityId && (entry.abi == null || entry.abi == runtimeAbi)
        }

    fun hasNativeEntries(): Boolean = entries.any { it.kind == BilpPayloadKind.NATIVE_LIB }

    fun hasNativeEntriesFor(capabilityId: String): Boolean =
        entries.any { it.capabilityId == capabilityId && it.kind == BilpPayloadKind.NATIVE_LIB }
}

internal object BilpPackageBudgets {
    const val MAX_V1_PACKAGE_BYTES = 32L * 1024L * 1024L
    const val MAX_V2_PACKAGE_BYTES = 160L * 1024L * 1024L
    const val MAX_MANIFEST_JSON_BYTES = 256 * 1024
    const val MAX_JSON_ENTRY_BYTES = 2 * 1024 * 1024
    const val MAX_DEX_ENTRY_BYTES = 16 * 1024 * 1024
    const val MAX_NATIVE_ENTRY_BYTES = 64L * 1024L * 1024L
    const val MAX_MODEL_ENTRY_BYTES = 64L * 1024L * 1024L
    const val MAX_CAPABILITY_TOTAL_BYTES = 96L * 1024L * 1024L
    const val MAX_ENTRIES_V2 = 512
    const val MAX_COMPRESSION_RATIO = 50.0
}

/**
 * `.bilp v2` (`payload-index.json`) 严格编解码器与预算校验器：
 * - 所有载荷条目必须位于 `payloads/<capabilityId>/` 命名空间下；
 * - 强制按条目域（native / model / dex / resource）、单能力总大小与总条目数执行 fail-closed 检查；
 * - `NATIVE_LIB` 必须显式绑定受支持 ABI（`arm64-v8a` / `armeabi-v7a`），禁止无归属原生库与嵌套 `.apk`/`.jar`。
 */
internal object BilpPayloadIndexCodec {
    private val SUPPORTED_ABIS = setOf("arm64-v8a", "armeabi-v7a")
    private val CAPABILITY_ID_REGEX = Regex("[a-zA-Z0-9._-]+")
    private val SHA256_REGEX = Regex("[0-9a-f]{64}")

    fun decodeJson(jsonText: String): BilpPayloadIndex {
        require(jsonText.isNotBlank() && jsonText.toByteArray(Charsets.UTF_8).size <= BilpPackageBudgets.MAX_JSON_ENTRY_BYTES) {
            "Invalid payload-index.json size"
        }
        val root = JSONObject(jsonText)
        val formatVersion = root.optInt("formatVersion", -1)
        require(formatVersion == 2) { "Unsupported payload-index formatVersion=$formatVersion" }
        val arr = root.optJSONArray("entries")
            ?: throw IllegalArgumentException("payload-index.json missing 'entries' array")
        require(arr.length() <= BilpPackageBudgets.MAX_ENTRIES_V2) {
            "payload-index entry count ${arr.length()} exceeds ${BilpPackageBudgets.MAX_ENTRIES_V2}"
        }

        val entries = ArrayList<BilpPayloadEntry>(arr.length())
        val seenPaths = HashSet<String>(arr.length())
        val perCapabilityTotals = LinkedHashMap<String, Long>()

        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i)
                ?: throw IllegalArgumentException("payload-index entry $i is not an object")
            val path = obj.opt("path") as? String
                ?: throw IllegalArgumentException("payload-index entry $i missing 'path'")
            val capabilityId = obj.opt("capabilityId") as? String
                ?: throw IllegalArgumentException("payload-index entry $i missing 'capabilityId'")
            val rawAbi = if (obj.has("abi") && !obj.isNull("abi")) {
                obj.get("abi") as? String
                    ?: throw IllegalArgumentException("payload-index entry $i invalid 'abi'")
            } else {
                null
            }
            val abi = rawAbi?.trim()?.takeIf { it.isNotEmpty() }
            val kindRaw = obj.opt("kind") as? String
                ?: throw IllegalArgumentException("payload-index entry $i missing 'kind'")
            val kind = BilpPayloadKind.entries.firstOrNull { it.name == kindRaw }
                ?: throw IllegalArgumentException("Unknown payload kind '$kindRaw'")
            val size = when (val rawSize = obj.opt("size")) {
                is Int -> rawSize.toLong()
                is Long -> rawSize
                else -> throw IllegalArgumentException("payload-index entry $i missing integer 'size'")
            }
            val sha256 = (obj.opt("sha256") as? String)
                ?.lowercase(Locale.ROOT)
                ?: throw IllegalArgumentException("payload-index entry $i missing 'sha256'")

            val entry = BilpPayloadEntry(
                path = path,
                capabilityId = capabilityId,
                abi = abi,
                kind = kind,
                size = size,
                sha256 = sha256
            )
            validateEntry(entry)
            require(seenPaths.add(entry.path)) { "Duplicate payload-index path '${entry.path}'" }
            val updatedCapTotal = (perCapabilityTotals[entry.capabilityId] ?: 0L) + entry.size
            require(updatedCapTotal <= BilpPackageBudgets.MAX_CAPABILITY_TOTAL_BYTES) {
                "Capability '${entry.capabilityId}' total bytes $updatedCapTotal exceeds ${BilpPackageBudgets.MAX_CAPABILITY_TOTAL_BYTES}"
            }
            perCapabilityTotals[entry.capabilityId] = updatedCapTotal
            entries += entry
        }
        return BilpPayloadIndex(formatVersion = formatVersion, entries = entries.toList())
    }

    fun encodeJson(index: BilpPayloadIndex): String {
        require(index.formatVersion == 2) { "Unsupported payload-index formatVersion=${index.formatVersion}" }
        val root = JSONObject()
        root.put("formatVersion", index.formatVersion)
        val arr = JSONArray()
        val seenPaths = HashSet<String>()
        val perCapabilityTotals = LinkedHashMap<String, Long>()
        for (entry in index.entries) {
            validateEntry(entry)
            require(seenPaths.add(entry.path)) { "Duplicate payload-index path '${entry.path}'" }
            val updatedCapTotal = (perCapabilityTotals[entry.capabilityId] ?: 0L) + entry.size
            require(updatedCapTotal <= BilpPackageBudgets.MAX_CAPABILITY_TOTAL_BYTES) {
                "Capability '${entry.capabilityId}' total bytes exceeds limit"
            }
            perCapabilityTotals[entry.capabilityId] = updatedCapTotal
            arr.put(
                JSONObject().apply {
                    put("path", entry.path)
                    put("capabilityId", entry.capabilityId)
                    if (entry.abi != null) put("abi", entry.abi)
                    put("kind", entry.kind.name)
                    put("size", entry.size)
                    put("sha256", entry.sha256.lowercase(Locale.ROOT))
                }
            )
        }
        root.put("entries", arr)
        return root.toString()
    }

    private fun validateEntry(entry: BilpPayloadEntry) {
        require(ArchiveVerifier.isSafeRelativePath(entry.path)) {
            "Unsafe payload entry path '${entry.path}'"
        }
        val lower = entry.path.lowercase(Locale.ROOT)
        require(!lower.endsWith(".apk") && !lower.endsWith(".jar")) {
            "Forbidden archive extension in payload entry '${entry.path}'"
        }
        require(entry.capabilityId.isNotEmpty() && CAPABILITY_ID_REGEX.matches(entry.capabilityId)) {
            "Invalid capabilityId '${entry.capabilityId}'"
        }
        val capPrefix = "payloads/${entry.capabilityId}/"
        require(entry.path.startsWith(capPrefix)) {
            "Payload path '${entry.path}' must reside under '$capPrefix'"
        }
        val subPath = entry.path.substring(capPrefix.length)
        require(subPath.isNotEmpty()) { "Empty payload subPath for '${entry.path}'" }
        require(SHA256_REGEX.matches(entry.sha256)) {
            "Invalid sha256 digest for '${entry.path}'"
        }

        when (entry.kind) {
            BilpPayloadKind.NATIVE_LIB -> {
                val abi = entry.abi
                require(abi != null && abi in SUPPORTED_ABIS) {
                    "NATIVE_LIB '${entry.path}' requires supported ABI, got '$abi'"
                }
                val abiPrefix = "$abi/"
                require(subPath.startsWith(abiPrefix)) {
                    "NATIVE_LIB '${entry.path}' must match '$capPrefix$abiPrefix<lib>.so'"
                }
                val fileName = subPath.substring(abiPrefix.length)
                require(
                    fileName.isNotEmpty() &&
                        !fileName.contains('/') &&
                        fileName.lowercase(Locale.ROOT).endsWith(".so")
                ) {
                    "NATIVE_LIB '${entry.path}' must be a single .so file under '$abiPrefix'"
                }
                require(entry.size in 1L..BilpPackageBudgets.MAX_NATIVE_ENTRY_BYTES) {
                    "NATIVE_LIB '${entry.path}' size ${entry.size} out of bounds"
                }
            }

            BilpPayloadKind.MODEL_ASSET, BilpPayloadKind.RESOURCE -> {
                val expectedPrefix = if (entry.abi == null) {
                    "common/"
                } else {
                    require(entry.abi in SUPPORTED_ABIS) {
                        "Payload '${entry.path}' has unsupported ABI '${entry.abi}'"
                    }
                    "${entry.abi}/"
                }
                require(subPath.startsWith(expectedPrefix)) {
                    "Payload '${entry.path}' must reside under '$capPrefix$expectedPrefix'"
                }
                require(subPath.length > expectedPrefix.length) {
                    "Missing filename in '${entry.path}'"
                }
                require(entry.size in 1L..BilpPackageBudgets.MAX_MODEL_ENTRY_BYTES) {
                    "Payload '${entry.path}' size ${entry.size} out of bounds"
                }
            }

            BilpPayloadKind.DEX -> {
                if (entry.abi != null) {
                    require(entry.abi in SUPPORTED_ABIS) {
                        "DEX '${entry.path}' has unsupported ABI '${entry.abi}'"
                    }
                    require(subPath.startsWith("${entry.abi}/")) {
                        "ABI-scoped DEX '${entry.path}' must start with '${entry.abi}/'"
                    }
                }
                require(lower.endsWith(".dex")) {
                    "DEX entry '${entry.path}' must end with .dex"
                }
                require(entry.size in 1L..BilpPackageBudgets.MAX_DEX_ENTRY_BYTES.toLong()) {
                    "DEX '${entry.path}' size ${entry.size} exceeds ${BilpPackageBudgets.MAX_DEX_ENTRY_BYTES}"
                }
            }
        }
    }
}

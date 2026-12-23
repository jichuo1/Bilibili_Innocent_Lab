// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.bilab.plugin.sponsorblock

import java.net.URI
import java.net.URL
import java.util.Locale

internal data class SponsorServerPreset(
    val id: String,
    val optionLabel: String,
    val baseUrl: String
)

/**
 * Built-in server presets imported from `https://nkbe.top/bilisponsorblock/servers.json` (schema v1)
 * plus strict fail-closed validation for user-supplied custom HTTPS endpoints.
 */
internal object SponsorBlockServerCatalog {
    const val PLUGIN_ID = "com.bilab.plugin.sponsorblock"
    const val KEY_SERVER_PRESET = "plg.$PLUGIN_ID.server_preset"
    const val KEY_CUSTOM_SERVER_URL = "plg.$PLUGIN_ID.custom_server_url"

    const val OPTION_PRIMARY = "主服务器 (bsb.prts.cc)"
    const val OPTION_MIRROR_NKBE = "镜像 1 (bsb.nkbe.top)"
    const val OPTION_MIRROR_MUGENDAI = "镜像 2 (bsb.mugendaimewtype.com)"
    const val OPTION_CUSTOM = "自定义"

    const val PRIMARY_BASE_URL = "https://bsb.prts.cc"
    const val MIRROR_NKBE_BASE_URL = "https://bsb.nkbe.top"
    const val MIRROR_MUGENDAI_BASE_URL = "https://bsb.mugendaimewtype.com"

    val PRESETS: List<SponsorServerPreset> = listOf(
        SponsorServerPreset(
            id = "primary",
            optionLabel = OPTION_PRIMARY,
            baseUrl = PRIMARY_BASE_URL
        ),
        SponsorServerPreset(
            id = "mirror_nkbe",
            optionLabel = OPTION_MIRROR_NKBE,
            baseUrl = MIRROR_NKBE_BASE_URL
        ),
        SponsorServerPreset(
            id = "mirror_mugendai",
            optionLabel = OPTION_MIRROR_MUGENDAI,
            baseUrl = MIRROR_MUGENDAI_BASE_URL
        )
    )

    val SCHEMA_OPTIONS: List<String> = PRESETS.map(SponsorServerPreset::optionLabel) + OPTION_CUSTOM

    private val HASH_PREFIX_REGEX = Regex("[0-9a-f]{4}")
    private val HOST_CHARS_REGEX = Regex("[A-Za-z0-9._:\\[\\]-]+")
    private const val MAX_CUSTOM_URL_LENGTH = 256

    /**
     * Resolves the single active HTTPS base URL from plugin settings.
     *
     * Returns `null` when custom mode is chosen with an empty/invalid URL or when an unknown
     * preset value is supplied; callers must fail closed rather than silently falling back to a
     * different host.
     */
    fun resolveServerBaseUrl(settings: Map<String, String>): String? {
        val rawPreset = settings[KEY_SERVER_PRESET]?.trim().orEmpty()
        if (rawPreset.isEmpty()) return PRIMARY_BASE_URL
        val lowered = rawPreset.lowercase(Locale.ROOT).trimEnd('/')
        return when {
            rawPreset == OPTION_PRIMARY ||
                lowered == "primary" ||
                lowered == "bsb.prts.cc" ||
                lowered == PRIMARY_BASE_URL -> PRIMARY_BASE_URL

            rawPreset == OPTION_MIRROR_NKBE ||
                lowered == "mirror_nkbe" ||
                lowered == "bsb.nkbe.top" ||
                lowered == MIRROR_NKBE_BASE_URL -> MIRROR_NKBE_BASE_URL

            rawPreset == OPTION_MIRROR_MUGENDAI ||
                lowered == "mirror_mugendai" ||
                lowered == "bsb.mugendaimewtype.com" ||
                lowered == MIRROR_MUGENDAI_BASE_URL -> MIRROR_MUGENDAI_BASE_URL

            rawPreset == OPTION_CUSTOM || lowered == "custom" ->
                normalizeCustomHttpsBaseUrl(settings[KEY_CUSTOM_SERVER_URL])

            else -> null
        }
    }

    fun normalizeCustomHttpsBaseUrl(raw: String?): String? {
        val trimmed = raw?.trim()?.takeIf { it.isNotEmpty() && it.length <= MAX_CUSTOM_URL_LENGTH } ?: return null
        if (trimmed.any { it.isWhitespace() || it.code < 0x20 || it.code == 0x7F }) return null
        if ('\\' in trimmed || '?' in trimmed || '#' in trimmed || '@' in trimmed) return null
        val uri = runCatching { URI(trimmed) }.getOrNull() ?: return null
        if (!uri.scheme.equals("https", ignoreCase = true)) return null
        if (uri.rawUserInfo != null || uri.rawQuery != null || uri.rawFragment != null) return null
        val host = uri.host?.trim()?.lowercase(Locale.ROOT)?.takeIf { it.isNotEmpty() } ?: return null
        if (!HOST_CHARS_REGEX.matches(host) || host.startsWith('.') || host.endsWith('.') || ".." in host) {
            return null
        }
        val port = uri.port
        if (port != -1 && port !in 1..65535) return null
        val rawPath = uri.rawPath.orEmpty()
        if (".." in rawPath || "//" in rawPath || ';' in rawPath) return null
        val normalizedPath = rawPath.trimEnd('/')
        val portPart = if (port == -1 || port == 443) "" else ":$port"
        val normalized = "https://$host$portPart$normalizedPath"
        val parsedUrl = runCatching { URL(normalized) }.getOrNull() ?: return null
        if (!parsedUrl.protocol.equals("https", ignoreCase = true) || parsedUrl.host.isNullOrBlank()) {
            return null
        }
        return normalized
    }

    fun skipSegmentsEndpoint(baseUrl: String, hashPrefix: String): String {
        val normalizedPrefix = hashPrefix.trim().lowercase(Locale.ROOT)
        require(HASH_PREFIX_REGEX.matches(normalizedPrefix)) { "Invalid hashPrefix" }
        return "${baseUrl.trimEnd('/')}/api/skipSegments/$normalizedPrefix"
    }
}

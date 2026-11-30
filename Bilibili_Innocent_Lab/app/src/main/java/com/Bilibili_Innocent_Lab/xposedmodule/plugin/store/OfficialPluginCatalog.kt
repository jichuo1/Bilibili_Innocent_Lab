package com.Bilibili_Innocent_Lab.xposedmodule.plugin.store

import com.Bilibili_Innocent_Lab.xposedmodule.plugin.container.BilpPackageBudgets
import com.bilab.plugin.api.model.PluginApiVersion
import com.bilab.plugin.api.model.PluginManifest
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale

internal object OfficialPluginCatalogConfig {
    const val DEFAULT_REPOSITORY = "jichuo1/Bilibili_Innocent_Lab_Plugins"
    const val REPOSITORY_URL = "https://github.com/jichuo1/Bilibili_Innocent_Lab_Plugins"
    const val CATALOG_PATH = "catalog.json"
    const val MAX_CATALOG_BYTES = 512 * 1024
    const val MAX_REDIRECTS = 5
    const val USER_AGENT = "Bilibili-Innocent-Lab-PluginStore/1"

    val ALLOWED_REDIRECT_HOSTS: Set<String> = linkedSetOf(
        "github.com",
        "objects.githubusercontent.com",
        "release-assets.githubusercontent.com",
        "github-releases.githubusercontent.com",
        "raw.githubusercontent.com",
        "cdn.jsdelivr.net",
        "gh-proxy.com"
    )

    val CATALOG_ENDPOINTS: List<CatalogEndpoint> = listOf(
        CatalogEndpoint(
            name = "GitHub Raw",
            url = "https://raw.githubusercontent.com/$DEFAULT_REPOSITORY/main/$CATALOG_PATH"
        ),
        CatalogEndpoint(
            name = "jsDelivr",
            url = "https://cdn.jsdelivr.net/gh/$DEFAULT_REPOSITORY@main/$CATALOG_PATH"
        ),
        CatalogEndpoint(
            name = "gh-proxy.com",
            url = "https://gh-proxy.com/https://raw.githubusercontent.com/$DEFAULT_REPOSITORY/main/$CATALOG_PATH"
        )
    )

    fun isAllowedRedirectUrl(url: URL): Boolean {
        if (!url.protocol.equals("https", ignoreCase = true)) return false
        if (url.userInfo != null) return false
        if (url.port != -1 && url.port != 443) return false
        val host = url.host.lowercase(Locale.ROOT)
        return host in ALLOWED_REDIRECT_HOSTS
    }

    fun isAllowedOfficialDownloadUrl(
        rawUrl: String,
        expectedRepository: String = DEFAULT_REPOSITORY
    ): Boolean {
        val parsed = runCatching { URL(rawUrl.trim()) }.getOrNull() ?: return false
        if (!parsed.protocol.equals("https", ignoreCase = true)) return false
        if (parsed.userInfo != null) return false
        if (!parsed.host.equals("github.com", ignoreCase = true)) return false
        if (parsed.port != -1 && parsed.port != 443) return false
        if (parsed.ref != null) return false
        val path = parsed.path
        val prefix = "/$expectedRepository/releases/download/"
        if (!path.startsWith(prefix) || path.contains("..") || path.contains('\\')) return false
        val tail = path.removePrefix(prefix)
        val slash = tail.indexOf('/')
        if (slash <= 0 || slash >= tail.length - 1) return false
        val fileName = tail.substring(slash + 1)
        if ('/' in fileName) return false
        return fileName.endsWith(".bilp")
    }
}

internal data class CatalogEndpoint(
    val name: String,
    val url: String,
    val connectTimeoutMs: Int = 8_000,
    val readTimeoutMs: Int = 10_000
)

internal data class OfficialPluginCatalogEntry(
    val pluginId: String,
    val displayName: String,
    val displayNameZh: String? = null,
    val displayNameZhHant: String? = null,
    val summary: String = "",
    val summaryZh: String? = null,
    val summaryZhHant: String? = null,
    val versionCode: Int,
    val versionName: String,
    val minHostVersionCode: Long = 1L,
    val maxHostVersionCode: Long? = null,
    val minApiLevel: Int = 1,
    val maxApiLevel: Int? = 1,
    val supportedAbis: List<String> = emptyList(),
    val fileName: String,
    val sizeBytes: Long,
    val sha256: String,
    val releaseTag: String,
    val downloadUrls: List<String>
) {
    fun localizedDisplayName(locale: Locale): String {
        if (!locale.language.equals("zh", ignoreCase = true)) return displayName
        val isHant = locale.script.equals("Hant", ignoreCase = true) ||
            locale.country.equals("TW", ignoreCase = true) ||
            locale.country.equals("HK", ignoreCase = true) ||
            locale.country.equals("MO", ignoreCase = true)
        return if (isHant) {
            displayNameZhHant ?: displayNameZh ?: displayName
        } else {
            displayNameZh ?: displayName
        }
    }

    fun localizedSummary(locale: Locale): String {
        if (!locale.language.equals("zh", ignoreCase = true)) return summary
        val isHant = locale.script.equals("Hant", ignoreCase = true) ||
            locale.country.equals("TW", ignoreCase = true) ||
            locale.country.equals("HK", ignoreCase = true) ||
            locale.country.equals("MO", ignoreCase = true)
        return if (isHant) {
            summaryZhHant ?: summaryZh ?: summary
        } else {
            summaryZh ?: summary
        }
    }

    fun supportsAbi(runtimeAbi: String?): Boolean {
        if (supportedAbis.isEmpty()) return true
        if (runtimeAbi.isNullOrBlank()) return false
        return runtimeAbi in supportedAbis
    }

    fun isHostCompatible(hostVersionCode: Long, apiLevel: Int): Boolean {
        if (hostVersionCode < minHostVersionCode) return false
        if (maxHostVersionCode != null && hostVersionCode > maxHostVersionCode) return false
        return PluginApiVersion.supportsRange(minApiLevel, maxApiLevel ?: Int.MAX_VALUE, apiLevel)
    }
}

internal data class OfficialPluginCatalog(
    val schemaVersion: Int,
    val generatedAt: String?,
    val repository: String,
    val plugins: List<OfficialPluginCatalogEntry>
)

internal object OfficialPluginCatalogCodec {
    const val CURRENT_SCHEMA_VERSION = 1
    private val SHA256_REGEX = Regex("[0-9a-f]{64}")
    private val FILE_NAME_REGEX = Regex("[a-zA-Z0-9._-]+\\.bilp")
    private val SUPPORTED_ABIS = setOf("arm64-v8a", "armeabi-v7a")

    fun decodeJson(
        rawJson: String,
        expectedRepository: String = OfficialPluginCatalogConfig.DEFAULT_REPOSITORY
    ): OfficialPluginCatalog {
        require(rawJson.isNotBlank() && rawJson.toByteArray(Charsets.UTF_8).size <= OfficialPluginCatalogConfig.MAX_CATALOG_BYTES) {
            "Catalog JSON missing or exceeds max size"
        }
        val root = JSONObject(rawJson)
        val schemaVersion = root.getInt("schemaVersion")
        require(schemaVersion == CURRENT_SCHEMA_VERSION) {
            "Unsupported catalog schemaVersion=$schemaVersion"
        }
        val repository = root.getString("repository").trim()
        require(repository == expectedRepository) {
            "Unexpected plugin catalog repository '$repository'"
        }
        val generatedAt = root.optString("generatedAt", "").trim().takeIf { it.isNotEmpty() }
        val pluginsArr = root.getJSONArray("plugins")
        val seenIds = LinkedHashSet<String>()
        val entries = ArrayList<OfficialPluginCatalogEntry>(pluginsArr.length())
        for (i in 0 until pluginsArr.length()) {
            val obj = pluginsArr.getJSONObject(i)
            val entry = decodeEntry(obj, expectedRepository)
            require(seenIds.add(entry.pluginId)) {
                "Duplicate pluginId '${entry.pluginId}' in catalog"
            }
            entries += entry
        }
        return OfficialPluginCatalog(
            schemaVersion = schemaVersion,
            generatedAt = generatedAt,
            repository = repository,
            plugins = entries
        )
    }

    private fun decodeEntry(
        obj: JSONObject,
        expectedRepository: String
    ): OfficialPluginCatalogEntry {
        val pluginId = obj.getString("pluginId").trim()
        require(PluginManifest.ID_REGEX.matches(pluginId) && !pluginId.contains("..")) {
            "Invalid pluginId '$pluginId'"
        }
        val displayName = obj.getString("displayName").trim()
        require(displayName.isNotEmpty()) { "Missing displayName for $pluginId" }
        val versionCode = obj.getInt("versionCode")
        require(versionCode > 0) { "Invalid versionCode=$versionCode for $pluginId" }
        val versionName = obj.getString("versionName").trim()
        require(versionName.isNotEmpty()) { "Missing versionName for $pluginId" }
        val minHostVersionCode = obj.optLong("minHostVersionCode", 1L)
        require(minHostVersionCode > 0L) { "Invalid minHostVersionCode=$minHostVersionCode" }
        val maxHostVersionCode = if (obj.has("maxHostVersionCode") && !obj.isNull("maxHostVersionCode")) {
            obj.getLong("maxHostVersionCode").also { require(it >= minHostVersionCode) }
        } else {
            null
        }
        val minApiLevel = obj.optInt("minApiLevel", 1)
        require(minApiLevel >= 1) { "Invalid minApiLevel=$minApiLevel" }
        val maxApiLevel = if (obj.has("maxApiLevel") && !obj.isNull("maxApiLevel")) {
            obj.getInt("maxApiLevel").also { require(it >= minApiLevel) }
        } else {
            null
        }
        val abis = optStringList(obj, "supportedAbis")
        for (abi in abis) {
            require(abi in SUPPORTED_ABIS) { "Unsupported ABI '$abi' for $pluginId" }
        }
        val fileName = obj.getString("fileName").trim()
        require(FILE_NAME_REGEX.matches(fileName) && !fileName.contains("..")) {
            "Invalid catalog fileName '$fileName'"
        }
        val sizeBytes = obj.getLong("sizeBytes")
        require(sizeBytes in 1L..BilpPackageBudgets.MAX_V2_PACKAGE_BYTES) {
            "Out-of-range sizeBytes=$sizeBytes for $pluginId"
        }
        val sha256 = obj.getString("sha256").trim().lowercase(Locale.ROOT)
        require(SHA256_REGEX.matches(sha256)) { "Invalid sha256 for $pluginId" }
        val releaseTag = obj.getString("releaseTag").trim()
        require(releaseTag.isNotEmpty() && !releaseTag.contains("..") && '/' !in releaseTag && '\\' !in releaseTag) {
            "Invalid releaseTag '$releaseTag'"
        }
        val rawUrls = optStringList(obj, "downloadUrls")
        require(rawUrls.isNotEmpty()) { "Missing downloadUrls for $pluginId" }
        for (url in rawUrls) {
            require(OfficialPluginCatalogConfig.isAllowedOfficialDownloadUrl(url, expectedRepository)) {
                "Disallowed official download URL for $pluginId"
            }
        }
        return OfficialPluginCatalogEntry(
            pluginId = pluginId,
            displayName = displayName,
            displayNameZh = obj.optString("displayNameZh", "").trim().takeIf { it.isNotEmpty() },
            displayNameZhHant = obj.optString("displayNameZhHant", "").trim().takeIf { it.isNotEmpty() },
            summary = obj.optString("summary", "").trim(),
            summaryZh = obj.optString("summaryZh", "").trim().takeIf { it.isNotEmpty() },
            summaryZhHant = obj.optString("summaryZhHant", "").trim().takeIf { it.isNotEmpty() },
            versionCode = versionCode,
            versionName = versionName,
            minHostVersionCode = minHostVersionCode,
            maxHostVersionCode = maxHostVersionCode,
            minApiLevel = minApiLevel,
            maxApiLevel = maxApiLevel,
            supportedAbis = abis,
            fileName = fileName,
            sizeBytes = sizeBytes,
            sha256 = sha256,
            releaseTag = releaseTag,
            downloadUrls = rawUrls
        )
    }

    fun expandDownloadSources(
        entry: OfficialPluginCatalogEntry,
        expectedRepository: String = OfficialPluginCatalogConfig.DEFAULT_REPOSITORY
    ): List<String> {
        val direct = entry.downloadUrls.filter {
            OfficialPluginCatalogConfig.isAllowedOfficialDownloadUrl(it, expectedRepository)
        }
        val mirrors = direct.map { url -> "https://gh-proxy.com/$url" }
        return (direct + mirrors).distinct()
    }

    fun encodeJson(catalog: OfficialPluginCatalog): String {
        val arr = JSONArray()
        for (entry in catalog.plugins) {
            val obj = JSONObject()
                .put("pluginId", entry.pluginId)
                .put("displayName", entry.displayName)
                .put("summary", entry.summary)
                .put("versionCode", entry.versionCode)
                .put("versionName", entry.versionName)
                .put("minHostVersionCode", entry.minHostVersionCode)
                .put("minApiLevel", entry.minApiLevel)
                .put("supportedAbis", JSONArray(entry.supportedAbis))
                .put("fileName", entry.fileName)
                .put("sizeBytes", entry.sizeBytes)
                .put("sha256", entry.sha256)
                .put("releaseTag", entry.releaseTag)
                .put("downloadUrls", JSONArray(entry.downloadUrls))
            entry.displayNameZh?.let { obj.put("displayNameZh", it) }
            entry.displayNameZhHant?.let { obj.put("displayNameZhHant", it) }
            entry.summaryZh?.let { obj.put("summaryZh", it) }
            entry.summaryZhHant?.let { obj.put("summaryZhHant", it) }
            entry.maxHostVersionCode?.let { obj.put("maxHostVersionCode", it) }
            entry.maxApiLevel?.let { obj.put("maxApiLevel", it) }
            arr.put(obj)
        }
        return JSONObject()
            .put("schemaVersion", catalog.schemaVersion)
            .put("repository", catalog.repository)
            .apply { catalog.generatedAt?.let { put("generatedAt", it) } }
            .put("plugins", arr)
            .toString()
    }

    private fun optStringList(obj: JSONObject, key: String): List<String> {
        val arr = obj.optJSONArray(key) ?: return emptyList()
        return List(arr.length()) { idx -> arr.getString(idx).trim() }
    }
}

/**
 * 共享的安全 HTTPS 重定向打开器：禁止自动跳转（防止降级到 HTTP 或跳出白名单主机）。
 */
internal fun openSafeRedirectedConnection(
    open: (URL) -> HttpURLConnection,
    initialUrl: String,
    connectTimeoutMs: Int,
    readTimeoutMs: Int,
    headers: Map<String, String> = emptyMap(),
    onConnectionOpened: (HttpURLConnection) -> Unit = {},
    maxRedirects: Int = OfficialPluginCatalogConfig.MAX_REDIRECTS
): HttpURLConnection {
    var currentUrl = runCatching { URL(initialUrl) }.getOrElse {
        throw IOException("Malformed catalog/plugin URL", it)
    }
    var redirects = 0
    while (true) {
        if (!OfficialPluginCatalogConfig.isAllowedRedirectUrl(currentUrl)) {
            throw IOException("Disallowed redirect/endpoint host: ${currentUrl.host}")
        }
        val conn = open(currentUrl).apply {
            requestMethod = "GET"
            connectTimeout = connectTimeoutMs
            readTimeout = readTimeoutMs
            instanceFollowRedirects = false
            useCaches = false
            setRequestProperty("User-Agent", OfficialPluginCatalogConfig.USER_AGENT)
            for ((k, v) in headers) {
                setRequestProperty(k, v)
            }
        }
        onConnectionOpened(conn)
        val status = conn.responseCode
        if (status in listOf(301, 302, 303, 307, 308)) {
            val location = conn.getHeaderField("Location")?.trim().orEmpty()
            conn.disconnect()
            if (location.isEmpty()) {
                throw IOException("HTTP $status redirect missing Location")
            }
            if (++redirects > maxRedirects) {
                throw IOException("Too many redirects (>$maxRedirects)")
            }
            currentUrl = runCatching { URL(currentUrl, location) }.getOrElse {
                throw IOException("Malformed redirect target", it)
            }
            continue
        }
        return conn
    }
}

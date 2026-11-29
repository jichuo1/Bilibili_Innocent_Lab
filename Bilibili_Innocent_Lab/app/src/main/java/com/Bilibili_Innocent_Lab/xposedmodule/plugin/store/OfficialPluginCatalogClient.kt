package com.Bilibili_Innocent_Lab.xposedmodule.plugin.store

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

internal data class CatalogFetchResult(
    val catalog: OfficialPluginCatalog,
    val endpointName: String,
    val usedMirror: Boolean
)

/**
 * 独立官方插件仓库目录客户端（仅限模块进程调用）：
 * 按官方直连 -> CDN -> 镜像顺序拉取 `catalog.json`，严格限制响应大小、HTTPS 与跳转域名。
 */
internal class OfficialPluginCatalogClient(
    private val open: (URL) -> HttpURLConnection = { it.openConnection() as HttpURLConnection },
    private val endpoints: List<CatalogEndpoint> = OfficialPluginCatalogConfig.CATALOG_ENDPOINTS,
    private val expectedRepository: String = OfficialPluginCatalogConfig.DEFAULT_REPOSITORY
) {
    @Throws(IOException::class)
    fun fetchCatalog(): CatalogFetchResult {
        require(endpoints.isNotEmpty()) { "At least one catalog endpoint is required" }
        val failures = ArrayList<IOException>(endpoints.size)
        for ((index, endpoint) in endpoints.withIndex()) {
            try {
                val raw = fetchPayload(endpoint)
                val catalog = OfficialPluginCatalogCodec.decodeJson(raw, expectedRepository)
                return CatalogFetchResult(
                    catalog = catalog,
                    endpointName = endpoint.name,
                    usedMirror = index > 0
                )
            } catch (err: Exception) {
                failures += err as? IOException ?: IOException("${endpoint.name} catalog invalid: ${err.message}", err)
            }
        }
        throw IOException(
            "Unable to fetch official plugin catalog from GitHub or fallback mirrors",
            failures.lastOrNull()
        ).also { combined ->
            failures.dropLast(1).forEach(combined::addSuppressed)
        }
    }

    @Throws(IOException::class)
    private fun fetchPayload(endpoint: CatalogEndpoint): String {
        val conn = openSafeRedirectedConnection(
            open = open,
            initialUrl = endpoint.url,
            connectTimeoutMs = endpoint.connectTimeoutMs,
            readTimeoutMs = endpoint.readTimeoutMs,
            headers = mapOf("Accept" to "application/json")
        )
        try {
            val status = conn.responseCode
            if (status !in 200..299) {
                throw IOException("${endpoint.name} returned HTTP $status")
            }
            val length = conn.contentLengthLong
            if (length > OfficialPluginCatalogConfig.MAX_CATALOG_BYTES) {
                throw IOException("${endpoint.name} catalog exceeds size limit")
            }
            val out = ByteArrayOutputStream()
            val buf = ByteArray(16 * 1024)
            conn.inputStream.use { input ->
                while (true) {
                    val read = input.read(buf)
                    if (read < 0) break
                    if (out.size() + read > OfficialPluginCatalogConfig.MAX_CATALOG_BYTES) {
                        throw IOException("${endpoint.name} catalog stream exceeds size limit")
                    }
                    out.write(buf, 0, read)
                }
            }
            return out.toString(Charsets.UTF_8.name())
        } finally {
            conn.disconnect()
        }
    }
}

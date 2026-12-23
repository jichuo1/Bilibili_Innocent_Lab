// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.plugin.store

import com.Bilibili_Innocent_Lab.xposedmodule.runtime.GitHubTransport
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
        val fetched = GitHubTransport.fetchFirst(
            endpoints,
            "Unable to fetch official plugin catalog from GitHub or fallback mirrors",
            "catalog request failed"
        ) { endpoint ->
            val raw = GitHubTransport.fetchText(
                endpoint = endpoint,
                maxBytes = OfficialPluginCatalogConfig.MAX_CATALOG_BYTES,
                userAgent = OfficialPluginCatalogConfig.USER_AGENT,
                headers = mapOf("Accept" to "application/json"),
                open = open
            )
            try {
                OfficialPluginCatalogCodec.decodeJson(raw, expectedRepository)
            } catch (error: Exception) {
                throw IOException("Invalid official plugin catalog", error)
            }
        }
        return CatalogFetchResult(
            catalog = fetched.value,
            endpointName = fetched.endpoint.name,
            usedMirror = fetched.usedFallback
        )
    }
}

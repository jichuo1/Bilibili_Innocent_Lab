// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.plugin.store

import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.comment.CommentClassifierModelCatalog
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.comment.CommentModelProfile
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.comment.CommentModelRepo
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.comment.OfficialCommentModelSpec
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.nio.charset.StandardCharsets

internal data class CommentClassifierReleaseFetchResult(
    val models: List<OfficialCommentModelSpec>,
    val syncedRepoIds: Set<String>,
    val failedRepos: Map<CommentModelRepo, String>,
    val fromRemote: Boolean
)

/**
 * GitHub Releases 与各仓库 `bil_models.json` 拉取客户端，仅限在 UI 模块进程按需运行：
 * - 从 `api.github.com` 发现 `LiJiaHua1024/OjinjinNet` 与 `jichuo1/MeguvizCAC` 全部发布版本；
 * - 可选读取各仓库根目录 `bil_models.json` 评测/简介约定文件；仓库未提供时直接省略，不伪造数据。
 */
internal object CommentClassifierReleaseClient {

    private const val CONNECT_TIMEOUT_MS = 10_000
    private const val READ_TIMEOUT_MS = 15_000
    private const val PROFILE_CONNECT_TIMEOUT_MS = 8_000
    private const val PROFILE_READ_TIMEOUT_MS = 10_000
    private const val MAX_JSON_BYTES = 4 * 1024 * 1024
    private const val MAX_PROFILE_BYTES = 512 * 1024
    private const val MAX_REDIRECTS = 3

    private val ALLOWED_GITHUB_API_HOSTS = setOf("api.github.com")
    private val ALLOWED_PROFILE_HOSTS = setOf("raw.githubusercontent.com", "gh-proxy.com")

    fun fetchAllReleases(
        cachedCatalog: List<OfficialCommentModelSpec> = CommentClassifierModelCatalog.BUILTIN_FALLBACK_MODELS,
        fetcher: (CommentModelRepo) -> String = ::fetchRepoReleasesJson,
        profileFetcher: (CommentModelRepo) -> String? = ::fetchRepoProfileJson
    ): CommentClassifierReleaseFetchResult {
        val remoteCollected = ArrayList<OfficialCommentModelSpec>()
        val syncedRepos = LinkedHashSet<CommentModelRepo>()
        val synced = LinkedHashSet<String>()
        val failed = LinkedHashMap<CommentModelRepo, String>()
        val profilesByRepo = LinkedHashMap<CommentModelRepo, Map<String, CommentModelProfile>>()
        val fallbackPool = cachedCatalog

        for (repo in CommentModelRepo.entries) {
            try {
                val json = fetcher(repo)
                val parsed = CommentClassifierModelCatalog.parseGitHubReleasesJson(
                    repo = repo,
                    rawJson = json,
                    fallbackCatalog = fallbackPool
                )
                remoteCollected += parsed
                syncedRepos += repo
                synced += repo.id
            } catch (t: Throwable) {
                failed[repo] = t.message ?: t.javaClass.simpleName
            }
            val rawProfile = runCatching { profileFetcher(repo) }.getOrNull()
            if (!rawProfile.isNullOrBlank()) {
                profilesByRepo[repo] = CommentClassifierModelCatalog.parseRepoModelProfilesJson(rawProfile)
            }
        }

        val merged = CommentClassifierModelCatalog.mergeCatalog(
            remoteModels = remoteCollected,
            fallbackModels = fallbackPool,
            authoritativeRepos = syncedRepos
        )
        val withProfiles = CommentClassifierModelCatalog.applyProfiles(merged, profilesByRepo)
        return CommentClassifierReleaseFetchResult(
            models = withProfiles,
            syncedRepoIds = synced,
            failedRepos = failed,
            fromRemote = synced.isNotEmpty() || profilesByRepo.isNotEmpty()
        )
    }

    fun fetchRepoReleasesJson(repo: CommentModelRepo): String {
        val conn = openStrictHttpsConnection(
            initialUrl = repo.releaseApiUrl,
            allowedHosts = ALLOWED_GITHUB_API_HOSTS,
            connectTimeoutMs = CONNECT_TIMEOUT_MS,
            readTimeoutMs = READ_TIMEOUT_MS,
            acceptHeader = "application/vnd.github+json",
            gitHubApiVersionHeader = true
        )
        try {
            val code = conn.responseCode
            if (code !in 200..299) {
                throw IOException("HTTP $code from GitHub Releases (${repo.displayName})")
            }
            return readUtf8Bounded(conn, MAX_JSON_BYTES, "GitHub Releases")
        } finally {
            conn.disconnect()
        }
    }

    fun fetchRepoProfileJson(repo: CommentModelRepo): String? {
        val sources = repo.profileSources().filter(CommentClassifierModelCatalog::isAllowedProfileSourceUrl)
        for (sourceUrl in sources) {
            try {
                val conn = openStrictHttpsConnection(
                    initialUrl = sourceUrl,
                    allowedHosts = ALLOWED_PROFILE_HOSTS,
                    connectTimeoutMs = PROFILE_CONNECT_TIMEOUT_MS,
                    readTimeoutMs = PROFILE_READ_TIMEOUT_MS,
                    acceptHeader = "application/json",
                    gitHubApiVersionHeader = false
                )
                try {
                    val code = conn.responseCode
                    if (code == HttpURLConnection.HTTP_NOT_FOUND) {
                        return null
                    }
                    if (code !in 200..299) {
                        continue
                    }
                    return readUtf8Bounded(conn, MAX_PROFILE_BYTES, "bil_models.json")
                } finally {
                    conn.disconnect()
                }
            } catch (_: Throwable) {
                // 网络瞬断或未托管时继续尝试镜像或静默省略评测信息。
            }
        }
        return null
    }

    private fun readUtf8Bounded(conn: HttpURLConnection, maxBytes: Int, label: String): String {
        val bytes = conn.inputStream.use { input ->
            val out = ByteArrayOutputStream()
            val buf = ByteArray(16 * 1024)
            var total = 0
            while (true) {
                val read = input.read(buf)
                if (read <= 0) break
                total += read
                if (total > maxBytes) {
                    throw IOException("$label payload too large ($total B)")
                }
                out.write(buf, 0, read)
            }
            out.toByteArray()
        }
        return bytes.toString(StandardCharsets.UTF_8)
    }

    private fun openStrictHttpsConnection(
        initialUrl: String,
        allowedHosts: Set<String>,
        connectTimeoutMs: Int,
        readTimeoutMs: Int,
        acceptHeader: String,
        gitHubApiVersionHeader: Boolean
    ): HttpURLConnection {
        var current = initialUrl
        repeat(MAX_REDIRECTS + 1) { hop ->
            val url = URL(current)
            val host = url.host.lowercase()
            if (!url.protocol.equals("https", ignoreCase = true) ||
                host !in allowedHosts ||
                url.userInfo != null
            ) {
                throw IOException("Disallowed endpoint: $current")
            }
            val conn = (url.openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = false
                connectTimeout = connectTimeoutMs
                readTimeout = readTimeoutMs
                setRequestProperty("Accept", acceptHeader)
                if (gitHubApiVersionHeader) {
                    setRequestProperty("X-GitHub-Api-Version", "2022-11-28")
                }
                setRequestProperty("User-Agent", "Bilibili-Innocent-Lab")
            }
            val code = conn.responseCode
            if (code == HttpURLConnection.HTTP_MOVED_PERM ||
                code == HttpURLConnection.HTTP_MOVED_TEMP ||
                code == 307 ||
                code == 308
            ) {
                val nextLoc = conn.getHeaderField("Location").orEmpty().trim()
                conn.disconnect()
                if (nextLoc.isEmpty() || hop == MAX_REDIRECTS) {
                    throw IOException("Invalid or excessive redirects for $initialUrl")
                }
                current = URL(url, nextLoc).toString()
            } else {
                return conn
            }
        }
        throw IOException("Failed to reach $initialUrl")
    }
}

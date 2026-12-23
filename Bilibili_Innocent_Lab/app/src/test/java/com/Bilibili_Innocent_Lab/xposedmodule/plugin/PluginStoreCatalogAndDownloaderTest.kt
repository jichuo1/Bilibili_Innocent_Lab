// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.plugin

import com.Bilibili_Innocent_Lab.xposedmodule.plugin.container.BilpPackageBudgets
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.container.BilpPackageVerifier
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.container.BilpPayloadEntry
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.container.BilpPayloadIndex
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.container.BilpPayloadIndexCodec
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.container.BilpPayloadKind
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.container.BilpVerifyException
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.container.PluginIndexCodec
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.container.PluginIndexDocument
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.container.PluginIndexEntry
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.container.PluginRepository
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.container.PluginSignatureVerifier
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.container.TrustedSigner
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.container.TrustedSignerRegistry
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.runtime.ContentFilterPipeline
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.runtime.PluginBootstrap
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.runtime.PluginBootstrapStatus
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.runtime.PluginPackageSource
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.runtime.TierBPluginRuntime
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.sandbox.InMemoryBootLedgerStore
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.sandbox.PluginBootLedger
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.sandbox.TierCPluginRuntime
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.state.PluginInstallPreviewCoordinator
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.state.PluginInstallUserDecision
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.state.PluginTrustOrigin
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.store.CatalogEndpoint
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.store.OfficialPluginCatalog
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.store.OfficialPluginCatalogClient
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.store.OfficialPluginCatalogCodec
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.store.OfficialPluginCatalogConfig
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.store.OfficialPluginCatalogEntry
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.store.PluginDownloadControl
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.store.PluginDownloadFailure
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.store.PluginPackageDownloader
import com.bilab.plugin.api.model.HostAppInfo
import com.bilab.plugin.api.model.HostThemeSnapshot
import com.bilab.plugin.api.model.PluginManifest
import com.bilab.plugin.api.model.PluginPermission
import com.bilab.plugin.api.model.PluginQuarantineReason
import com.bilab.plugin.api.model.PluginTier
import com.bilab.plugin.api.spi.BilPlugin
import com.bilab.plugin.api.spi.PluginHostContext
import com.bilab.plugin.api.spi.PluginSession
import com.bilab.testfixtures.TestZipBuilder
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.spec.ECGenParameterSpec
import java.security.spec.X509EncodedKeySpec
import java.util.Base64
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

class PluginStoreCatalogAndDownloaderTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun defaultTrustedSignersAreValidPublicKeysMatchingDeclaredDigests() {
        val registry = TrustedSignerRegistry()
        val ecdsa = registry.findSigner("bilab-root-ecdsa-p256-v1")
        val ed25519 = registry.findSigner("bilab-root-ed25519-v1")
        assertNotNull(ecdsa)
        assertNotNull(ed25519)

        for (signer in TrustedSignerRegistry.DEFAULT_TRUSTED_SIGNERS) {
            val spki = Base64.getDecoder().decode(signer.publicKeyBase64)
            assertEquals(
                signer.publicKeySha256,
                PluginSignatureVerifier.computePublicKeySha256(spki)
            )
            val keyAlg = when (signer.algorithm) {
                TrustedSignerRegistry.ALGORITHM_ECDSA_SHA256 -> "EC"
                TrustedSignerRegistry.ALGORITHM_ED25519 -> "Ed25519"
                else -> error("Unexpected algorithm: ${signer.algorithm}")
            }
            assertNotNull(KeyFactory.getInstance(keyAlg).generatePublic(X509EncodedKeySpec(spki)))
        }
    }

    @Test
    fun thirdPartyStandardsRepositoryConstantsAndExternalHttpsGuard() {
        assertEquals(
            "jichuo1/Bilibili_Innocent_Lab_Plugins",
            OfficialPluginCatalogConfig.DEFAULT_REPOSITORY
        )
        assertEquals(
            "https://github.com/jichuo1/Bilibili_Innocent_Lab_Plugins",
            OfficialPluginCatalogConfig.REPOSITORY_URL
        )
        assertEquals(
            "jichuo1/Bilibili_Innocent_Lab_Plugin_Standard",
            OfficialPluginCatalogConfig.THIRD_PARTY_STANDARDS_REPOSITORY
        )
        assertEquals(
            "https://github.com/jichuo1/Bilibili_Innocent_Lab_Plugin_Standard",
            OfficialPluginCatalogConfig.THIRD_PARTY_STANDARDS_REPOSITORY_URL
        )

        assertTrue(
            OfficialPluginCatalogConfig.isAllowedExternalHttpsUrl(
                OfficialPluginCatalogConfig.THIRD_PARTY_STANDARDS_REPOSITORY_URL
            )
        )
        assertTrue(
            OfficialPluginCatalogConfig.isAllowedExternalHttpsUrl(
                OfficialPluginCatalogConfig.REPOSITORY_URL
            )
        )

        val rejectedUrls = listOf(
            "",
            "   ",
            "http://github.com/jichuo1/Bilibili_Innocent_Lab_Plugin_Standard",
            "javascript:alert(1)",
            "file:///etc/passwd",
            "intent://github.com/jichuo1/Bilibili_Innocent_Lab_Plugin_Standard#Intent;end",
            "https:///jichuo1/Bilibili_Innocent_Lab_Plugin_Standard",
            "https://user:pass@github.com/jichuo1/Bilibili_Innocent_Lab_Plugin_Standard",
            "https://github.com:8443/jichuo1/Bilibili_Innocent_Lab_Plugin_Standard",
            "https://github.com/jichuo1/Bilibili_Innocent_Lab_Plugin_Standard#section",
            "not-a-url"
        )
        for (url in rejectedUrls) {
            assertFalse(
                "External HTTPS guard must reject unsafe URL: $url",
                OfficialPluginCatalogConfig.isAllowedExternalHttpsUrl(url)
            )
        }
    }

    @Test
    fun catalogCodecRoundtripLocalizationCompatibilityAndFailClosedValidation() {
        val sampleHash = "a".repeat(64)
        val entry = OfficialPluginCatalogEntry(
            pluginId = "com.bilab.plugin.audio.ort",
            displayName = "Audio Rescue ORT",
            displayNameZh = "音质拯救 ORT",
            displayNameZhHant = "音質拯救 ORT",
            summary = "AI audio restoration powered by ONNX Runtime",
            summaryZh = "基于 ONNX Runtime 的 AI 人声恢复",
            summaryZhHant = "基於 ONNX Runtime 的 AI 人聲恢復",
            versionCode = 200,
            versionName = "1.2.0",
            minHostVersionCode = 9_000_000L,
            maxHostVersionCode = 9_999_999L,
            minApiLevel = 1,
            maxApiLevel = 1,
            supportedAbis = listOf("arm64-v8a", "armeabi-v7a"),
            fileName = "bilab-audio-ort-v1.2.0.bilp",
            sizeBytes = 1024L * 1024L,
            sha256 = sampleHash,
            releaseTag = "audio-ort-v1.2.0",
            downloadUrls = listOf(
                "https://github.com/${OfficialPluginCatalogConfig.DEFAULT_REPOSITORY}/releases/download/audio-ort-v1.2.0/bilab-audio-ort-v1.2.0.bilp"
            )
        )
        val catalog = OfficialPluginCatalog(
            schemaVersion = OfficialPluginCatalogCodec.CURRENT_SCHEMA_VERSION,
            generatedAt = "2026-11-29T00:00:00Z",
            repository = OfficialPluginCatalogConfig.DEFAULT_REPOSITORY,
            plugins = listOf(entry)
        )

        val rawJson = OfficialPluginCatalogCodec.encodeJson(catalog)
        val decoded = OfficialPluginCatalogCodec.decodeJson(rawJson)
        assertEquals(catalog, decoded)

        val roundtripEntry = decoded.plugins.single()
        assertEquals("音质拯救 ORT", roundtripEntry.localizedDisplayName(Locale.SIMPLIFIED_CHINESE))
        assertEquals("音質拯救 ORT", roundtripEntry.localizedDisplayName(Locale.TRADITIONAL_CHINESE))
        assertEquals("Audio Rescue ORT", roundtripEntry.localizedDisplayName(Locale.US))
        assertEquals("基于 ONNX Runtime 的 AI 人声恢复", roundtripEntry.localizedSummary(Locale.SIMPLIFIED_CHINESE))
        assertEquals("基於 ONNX Runtime 的 AI 人聲恢復", roundtripEntry.localizedSummary(Locale.TRADITIONAL_CHINESE))
        assertEquals("AI audio restoration powered by ONNX Runtime", roundtripEntry.localizedSummary(Locale.US))

        assertTrue(roundtripEntry.supportsAbi("arm64-v8a"))
        assertTrue(roundtripEntry.supportsAbi("armeabi-v7a"))
        assertFalse(roundtripEntry.supportsAbi("x86_64"))
        assertTrue(roundtripEntry.isHostCompatible(hostVersionCode = 9_210_000L, apiLevel = 1))
        assertFalse(roundtripEntry.isHostCompatible(hostVersionCode = 8_999_999L, apiLevel = 1))
        assertFalse(roundtripEntry.isHostCompatible(hostVersionCode = 10_000_000L, apiLevel = 1))
        assertTrue(roundtripEntry.isHostCompatible(hostVersionCode = 9_210_000L, apiLevel = 2))

        val expanded = OfficialPluginCatalogCodec.expandDownloadSources(roundtripEntry)
        assertEquals(
            listOf(
                "https://github.com/${OfficialPluginCatalogConfig.DEFAULT_REPOSITORY}/releases/download/audio-ort-v1.2.0/bilab-audio-ort-v1.2.0.bilp",
                "https://gh-proxy.org/https://github.com/${OfficialPluginCatalogConfig.DEFAULT_REPOSITORY}/releases/download/audio-ort-v1.2.0/bilab-audio-ort-v1.2.0.bilp",
                "https://gh-proxy.com/https://github.com/${OfficialPluginCatalogConfig.DEFAULT_REPOSITORY}/releases/download/audio-ort-v1.2.0/bilab-audio-ort-v1.2.0.bilp"
            ),
            expanded
        )

        fun mutateRoot(block: (JSONObject) -> Unit): String {
            val obj = JSONObject(rawJson)
            block(obj)
            return obj.toString()
        }

        fun mutateEntry(block: (JSONObject) -> Unit): String {
            val obj = JSONObject(rawJson)
            block(obj.getJSONArray("plugins").getJSONObject(0))
            return obj.toString()
        }

        // Unsupported schemaVersion
        assertThrows(IllegalArgumentException::class.java) {
            OfficialPluginCatalogCodec.decodeJson(mutateRoot { it.put("schemaVersion", 99) })
        }
        // Wrong repository
        assertThrows(IllegalArgumentException::class.java) {
            OfficialPluginCatalogCodec.decodeJson(mutateRoot { it.put("repository", "attacker/Plugins") })
        }
        // Cleartext http URL
        assertThrows(IllegalArgumentException::class.java) {
            OfficialPluginCatalogCodec.decodeJson(mutateEntry {
                it.put(
                    "downloadUrls",
                    JSONArray(listOf("http://github.com/${OfficialPluginCatalogConfig.DEFAULT_REPOSITORY}/releases/download/v1/a.bilp"))
                )
            })
        }
        // SSRF / non-repo host / foreign GitHub repository
        assertThrows(IllegalArgumentException::class.java) {
            OfficialPluginCatalogCodec.decodeJson(mutateEntry {
                it.put("downloadUrls", JSONArray(listOf("https://evil.example.com/a.bilp")))
            })
        }
        assertThrows(IllegalArgumentException::class.java) {
            OfficialPluginCatalogCodec.decodeJson(mutateEntry {
                it.put(
                    "downloadUrls",
                    JSONArray(listOf("https://github.com/otheruser/Bilibili_Innocent_Lab_Plugins/releases/download/v1/a.bilp"))
                )
            })
        }
        // Path traversal in URL / fileName / releaseTag
        assertThrows(IllegalArgumentException::class.java) {
            OfficialPluginCatalogCodec.decodeJson(mutateEntry {
                it.put(
                    "downloadUrls",
                    JSONArray(listOf("https://github.com/${OfficialPluginCatalogConfig.DEFAULT_REPOSITORY}/releases/download/v1/../a.bilp"))
                )
            })
        }
        assertThrows(IllegalArgumentException::class.java) {
            OfficialPluginCatalogCodec.decodeJson(mutateEntry { it.put("fileName", "../evil.bilp") })
        }
        assertThrows(IllegalArgumentException::class.java) {
            OfficialPluginCatalogCodec.decodeJson(mutateEntry { it.put("releaseTag", "v1/../evil") })
        }
        // Exceeding MAX_V2_PACKAGE_BYTES
        assertThrows(IllegalArgumentException::class.java) {
            OfficialPluginCatalogCodec.decodeJson(mutateEntry {
                it.put("sizeBytes", BilpPackageBudgets.MAX_V2_PACKAGE_BYTES + 1L)
            })
        }
        // Invalid sha256
        assertThrows(IllegalArgumentException::class.java) {
            OfficialPluginCatalogCodec.decodeJson(mutateEntry { it.put("sha256", "not-a-sha256") })
        }
        // Duplicate pluginId
        assertThrows(IllegalArgumentException::class.java) {
            OfficialPluginCatalogCodec.decodeJson(mutateRoot {
                val arr = it.getJSONArray("plugins")
                arr.put(JSONObject(arr.getJSONObject(0).toString()))
            })
        }
    }

    @Test
    fun catalogClientOfficialFirstMirrorFallbackRedirectAllowlistAndSizeCaps() {
        val validJson = OfficialPluginCatalogCodec.encodeJson(
            OfficialPluginCatalog(
                schemaVersion = 1,
                generatedAt = null,
                repository = OfficialPluginCatalogConfig.DEFAULT_REPOSITORY,
                plugins = listOf(sampleCatalogEntry("0".repeat(64), 128L))
            )
        )
        val endpoints = listOf(
            CatalogEndpoint("GitHub Raw", "https://raw.githubusercontent.com/jichuo1/Bilibili_Innocent_Lab_Plugins/main/catalog.json"),
            CatalogEndpoint("jsDelivr", "https://cdn.jsdelivr.net/gh/jichuo1/Bilibili_Innocent_Lab_Plugins@main/catalog.json")
        )

        // 1. Official direct succeeds (zero mirror) & enforces instanceFollowRedirects = false
        val openedConnections = mutableListOf<FakeHttpURLConnection>()
        val directClient = OfficialPluginCatalogClient(
            open = { url ->
                FakeHttpURLConnection(url, statusCode = 200, body = validJson.toByteArray(Charsets.UTF_8))
                    .also { openedConnections += it }
            },
            endpoints = endpoints
        )
        val directResult = directClient.fetchCatalog()
        assertFalse(directResult.usedMirror)
        assertEquals("GitHub Raw", directResult.endpointName)
        assertEquals(1, directResult.catalog.plugins.size)
        assertTrue(openedConnections.all { !it.instanceFollowRedirects })

        // 2. Direct fails with 503 -> falls back to mirror with usedMirror = true
        val fallbackClient = OfficialPluginCatalogClient(
            open = { url ->
                if (url.host == "raw.githubusercontent.com") {
                    FakeHttpURLConnection(url, statusCode = 503, body = ByteArray(0))
                } else {
                    FakeHttpURLConnection(url, statusCode = 200, body = validJson.toByteArray(Charsets.UTF_8))
                }
            },
            endpoints = endpoints
        )
        val fallbackResult = fallbackClient.fetchCatalog()
        assertTrue(fallbackResult.usedMirror)
        assertEquals("jsDelivr", fallbackResult.endpointName)

        // 3. A relative redirect to the same endpoint succeeds; disallowed host or HTTP downgrade fails.
        var sameEndpointRequests = 0
        val allowedRedirectClient = OfficialPluginCatalogClient(
            open = { url ->
                if (++sameEndpointRequests == 1) {
                    FakeHttpURLConnection(
                        url = url,
                        statusCode = 302,
                        headers = mapOf("Location" to "catalog.json")
                    )
                } else {
                    FakeHttpURLConnection(
                        url = url,
                        statusCode = 200,
                        body = validJson.toByteArray(Charsets.UTF_8)
                    )
                }
            },
            endpoints = listOf(endpoints.first())
        )
        assertFalse(allowedRedirectClient.fetchCatalog().usedMirror)
        assertEquals(2, sameEndpointRequests)

        val evilRedirectClient = OfficialPluginCatalogClient(
            open = { url ->
                FakeHttpURLConnection(
                    url = url,
                    statusCode = 302,
                    headers = mapOf("Location" to "https://evil.example.com/catalog.json")
                )
            },
            endpoints = listOf(endpoints.first())
        )
        assertThrows(IOException::class.java) { evilRedirectClient.fetchCatalog() }

        val downgradeRedirectClient = OfficialPluginCatalogClient(
            open = { url ->
                FakeHttpURLConnection(
                    url = url,
                    statusCode = 302,
                    headers = mapOf("Location" to "http://raw.githubusercontent.com/jichuo1/Bilibili_Innocent_Lab_Plugins/main/catalog.json")
                )
            },
            endpoints = listOf(endpoints.first())
        )
        assertThrows(IOException::class.java) { downgradeRedirectClient.fetchCatalog() }

        // 4. Oversized catalog rejected via Content-Length and via stream read
        val oversizedHeaderClient = OfficialPluginCatalogClient(
            open = { url ->
                FakeHttpURLConnection(
                    url = url,
                    statusCode = 200,
                    contentLength = OfficialPluginCatalogConfig.MAX_CATALOG_BYTES + 1L,
                    body = validJson.toByteArray(Charsets.UTF_8)
                )
            },
            endpoints = listOf(endpoints.first())
        )
        assertThrows(IOException::class.java) { oversizedHeaderClient.fetchCatalog() }

        val oversizedBody = ByteArray(OfficialPluginCatalogConfig.MAX_CATALOG_BYTES + 64) { 'a'.code.toByte() }
        val oversizedStreamClient = OfficialPluginCatalogClient(
            open = { url ->
                FakeHttpURLConnection(
                    url = url,
                    statusCode = 200,
                    contentLength = -1L,
                    body = oversizedBody
                )
            },
            endpoints = listOf(endpoints.first())
        )
        assertThrows(IOException::class.java) { oversizedStreamClient.fetchCatalog() }
    }

    @Test
    fun catalogDefaultRoutesTryPrimaryProxyThenBackupAndDisconnectFailedConnections() {
        val body = officialCatalogBody(listOf(sampleCatalogEntry("a".repeat(64), 128L)))
        val repository = OfficialPluginCatalogConfig.DEFAULT_REPOSITORY
        val raw = "https://raw.githubusercontent.com/$repository/main/catalog.json"
        val cdn = "https://cdn.jsdelivr.net/gh/$repository@main/catalog.json"
        val primary = "https://gh-proxy.org/$raw"
        val backup = "https://gh-proxy.com/$raw"
        for ((successUrl, expectedRequests) in listOf(
            primary to listOf(raw, cdn, primary),
            backup to listOf(raw, cdn, primary, backup)
        )) {
            val opened = mutableListOf<FakeHttpURLConnection>()
            val client = OfficialPluginCatalogClient(open = { url ->
                val connection = when (url.toExternalForm()) {
                    raw -> FakeHttpURLConnection(url, statusCode = 200, onConnectCapture = {
                        throw IOException("response unavailable")
                    })
                    successUrl -> FakeHttpURLConnection(url, statusCode = 200, body = body)
                    else -> FakeHttpURLConnection(url, statusCode = 503)
                }
                connection.also { opened += it }
            })

            val result = client.fetchCatalog()
            assertTrue(result.usedMirror)
            assertEquals(URL(successUrl).host, result.endpointName)
            assertEquals(1, result.catalog.plugins.size)
            assertEquals(expectedRequests, opened.map { it.url.toExternalForm() })
            assertTrue(opened.all { it.disconnected })
        }
    }

    @Test
    fun emptyOfficialCatalogStopsBeforeAnyMirror() {
        val requests = mutableListOf<String>()
        val client = OfficialPluginCatalogClient(open = { url ->
            requests += url.host
            FakeHttpURLConnection(url, statusCode = 200, body = officialCatalogBody(emptyList()))
        })

        val result = client.fetchCatalog()
        assertFalse(result.usedMirror)
        assertTrue(result.catalog.plugins.isEmpty())
        assertEquals(listOf("raw.githubusercontent.com"), requests)
    }

    @Test
    fun catalogRedirectCannotChangeTheConfiguredHostPathQueryOrFragment() {
        val body = officialCatalogBody(listOf(sampleCatalogEntry("a".repeat(64), 128L)))
        val repository = OfficialPluginCatalogConfig.DEFAULT_REPOSITORY
        val raw = "https://raw.githubusercontent.com/$repository/main/catalog.json"
        val cdn = "https://cdn.jsdelivr.net/gh/$repository@main/catalog.json"
        val invalidTargets = listOf(
            "https://objects.githubusercontent.com/$repository/main/catalog.json",
            "https://raw.githubusercontent.com/$repository/main/other.json",
            "$raw?alternate=1",
            "$raw#alternate"
        )
        for (target in invalidTargets) {
            val requests = mutableListOf<String>()
            val client = OfficialPluginCatalogClient(open = { url ->
                val requested = url.toExternalForm()
                requests += requested
                if (requested == raw) {
                    FakeHttpURLConnection(url, statusCode = 302, headers = mapOf("Location" to target))
                } else {
                    FakeHttpURLConnection(url, statusCode = 200, body = body)
                }
            })

            val result = client.fetchCatalog()
            assertTrue(target, result.usedMirror)
            assertEquals(target, "jsDelivr", result.endpointName)
            assertEquals(target, listOf(raw, cdn), requests)
        }
    }

    @Test
    fun downloadCandidatesMustMatchTheCatalogReleaseTagAndFilename() {
        val entry = sampleCatalogEntry("a".repeat(64), 128L)
        val release = "https://github.com/${OfficialPluginCatalogConfig.DEFAULT_REPOSITORY}/releases/download"
        val mismatches = listOf(
            "$release/another-tag/${entry.fileName}",
            "$release/${entry.releaseTag}/another-file.bilp"
        )
        for (url in mismatches) {
            val wrong = entry.copy(downloadUrls = listOf(url))
            assertThrows(IllegalArgumentException::class.java) {
                OfficialPluginCatalogCodec.decodeJson(officialCatalogBody(listOf(wrong)).toString(Charsets.UTF_8))
            }
            assertTrue("Mismatched release URLs must not create mirror candidates", OfficialPluginCatalogCodec.expandDownloadSources(wrong).isEmpty())
        }
    }

    @Test
    fun downloaderSupportsStreamingResumeFailureRecoveryAndCancellation() {
        val officialSigner = createEcdsaSigner("official-root")
        val pkgBytes = buildV2BilpBytes(
            pluginId = "com.bilab.plugin.audio.ort",
            versionCode = 12,
            entryClass = StoreOfficialSamplePlugin::class.java.name,
            signer = officialSigner.signer,
            privateKey = officialSigner.privateKey,
            permissions = setOf(PluginPermission.L2_ADAPT_AND_HOOK, PluginPermission.L3_NATIVE_OR_PRIVILEGED)
        )
        val pkgSha = sha256Hex(pkgBytes)
        val entry = sampleCatalogEntry(
            sha256 = pkgSha,
            sizeBytes = pkgBytes.size.toLong(),
            pluginId = "com.bilab.plugin.audio.ort",
            versionCode = 12
        )

        // 1. Full download + 302 -> objects.githubusercontent.com + progress callback + atomic move
        val staging1 = tempFolder.newFolder("dl-full")
        val progressEvents = mutableListOf<Pair<Long, Long>>()
        val downloader1 = PluginPackageDownloader(
            open = { url ->
                if (url.host == "github.com") {
                    FakeHttpURLConnection(
                        url = url,
                        statusCode = 302,
                        headers = mapOf("Location" to "https://objects.githubusercontent.com/assets/plugin.bilp")
                    )
                } else {
                    assertEquals("objects.githubusercontent.com", url.host)
                    FakeHttpURLConnection(
                        url = url,
                        statusCode = 200,
                        body = pkgBytes,
                        contentLength = pkgBytes.size.toLong()
                    )
                }
            }
        )
        val resultFile = downloader1.download(entry, staging1, PluginDownloadControl()) { rec, total ->
            progressEvents += rec to total
        }
        assertTrue(resultFile.isFile)
        assertArrayEquals(pkgBytes, resultFile.readBytes())
        assertTrue(progressEvents.isNotEmpty())
        assertEquals(entry.sizeBytes to entry.sizeBytes, progressEvents.last())
        assertFalse(
            "Partial .part file must be moved away after completion",
            staging1.listFiles().orEmpty().any { it.name.endsWith(".part") }
        )

        // 2. HTTP 206 Range / Content-Range resume from existing .part prefix
        val staging2 = tempFolder.newFolder("dl-resume")
        val prefix = "${entry.pluginId}-v${entry.versionCode}-${pkgSha.take(16)}"
        val splitPoint = pkgBytes.size / 3
        val partialFile = File(staging2, "$prefix.part").apply {
            writeBytes(pkgBytes.copyOfRange(0, splitPoint))
        }
        var capturedRangeHeader: String? = null
        var capturedAcceptEncoding: String? = null
        val downloader2 = PluginPackageDownloader(
            open = { url ->
                FakeHttpURLConnection(
                    url = url,
                    statusCode = 206,
                    headers = mapOf(
                        "Content-Range" to "bytes $splitPoint-${pkgBytes.size - 1}/${pkgBytes.size}"
                    ),
                    contentLength = (pkgBytes.size - splitPoint).toLong(),
                    body = pkgBytes.copyOfRange(splitPoint, pkgBytes.size),
                    onConnectCapture = { req ->
                        capturedRangeHeader = req["Range"]
                        capturedAcceptEncoding = req["Accept-Encoding"]
                    }
                )
            }
        )
        val resumedFile = downloader2.download(entry, staging2, PluginDownloadControl())
        assertEquals("bytes=$splitPoint-", capturedRangeHeader)
        assertEquals("identity", capturedAcceptEncoding)
        assertFalse(partialFile.exists())
        assertArrayEquals(pkgBytes, resumedFile.readBytes())

        // 3. Invalid Content-Range triggers range_invalid, deletes bad .part, and cleanly fails if unrecovered
        val staging3 = tempFolder.newFolder("dl-range-bad")
        val badPart = File(staging3, "$prefix.part").apply {
            writeBytes(ByteArray(splitPoint) { 0x11 })
        }
        val badRangeDownloader = PluginPackageDownloader(
            open = { url ->
                if (url.host == "github.com") {
                    FakeHttpURLConnection(
                        url = url,
                        statusCode = 206,
                        headers = mapOf("Content-Range" to "bytes 0-${pkgBytes.size - 1}/${pkgBytes.size}"),
                        contentLength = (pkgBytes.size - splitPoint).toLong(),
                        body = pkgBytes.copyOfRange(splitPoint, pkgBytes.size)
                    )
                } else {
                    FakeHttpURLConnection(url = url, statusCode = 502)
                }
            }
        )
        assertThrows(PluginDownloadFailure::class.java) {
            badRangeDownloader.download(entry, staging3, PluginDownloadControl())
        }
        assertFalse("Invalid Content-Range must delete corrupt .part", badPart.exists())

        // Invalid Content-Range on source 1 followed by HTTP 200 full recovery on mirror source 2
        val staging3Recover = tempFolder.newFolder("dl-range-recover")
        File(staging3Recover, "$prefix.part").writeBytes(ByteArray(splitPoint) { 0x22 })
        var mirrorSawRangeHeader: String? = "UNSET"
        val recoverDownloader = PluginPackageDownloader(
            open = { url ->
                if (url.host == "github.com") {
                    FakeHttpURLConnection(
                        url = url,
                        statusCode = 206,
                        headers = mapOf("Content-Range" to "bytes 999-${pkgBytes.size - 1}/${pkgBytes.size}"),
                        contentLength = (pkgBytes.size - splitPoint).toLong(),
                        body = ByteArray(10)
                    )
                } else {
                    FakeHttpURLConnection(
                        url = url,
                        statusCode = 200,
                        contentLength = pkgBytes.size.toLong(),
                        body = pkgBytes,
                        onConnectCapture = { req -> mirrorSawRangeHeader = req["Range"] }
                    )
                }
            }
        )
        val recoveredFile = recoverDownloader.download(entry, staging3Recover, PluginDownloadControl())
        assertNull("Mirror retry after range_invalid must start fresh without Range", mirrorSawRangeHeader)
        assertArrayEquals(pkgBytes, recoveredFile.readBytes())

        // 4. size_overflow fail-closed & .part cleanup
        val stagingOverflow = tempFolder.newFolder("dl-overflow")
        val overflowDownloader = PluginPackageDownloader(
            open = { url ->
                FakeHttpURLConnection(
                    url = url,
                    statusCode = 200,
                    contentLength = -1L,
                    body = pkgBytes + byteArrayOf(1, 2, 3, 4)
                )
            }
        )
        val overflowEx = assertThrows(PluginDownloadFailure::class.java) {
            overflowDownloader.download(entry, stagingOverflow, PluginDownloadControl())
        }
        assertEquals("size_overflow", overflowEx.code)
        assertFalse(File(stagingOverflow, "$prefix.part").exists())

        // 5. hash_mismatch fail-closed & .part cleanup
        val stagingTamper = tempFolder.newFolder("dl-tamper")
        val tamperedBytes = pkgBytes.copyOf().also { it[it.size - 1] = (it.last().toInt() xor 0xFF).toByte() }
        val tamperDownloader = PluginPackageDownloader(
            open = { url ->
                FakeHttpURLConnection(
                    url = url,
                    statusCode = 200,
                    contentLength = tamperedBytes.size.toLong(),
                    body = tamperedBytes
                )
            }
        )
        val tamperEx = assertThrows(PluginDownloadFailure::class.java) {
            tamperDownloader.download(entry, stagingTamper, PluginDownloadControl())
        }
        assertEquals("hash_mismatch", tamperEx.code)
        assertFalse(File(stagingTamper, "$prefix.part").exists())

        // 6. Disallowed redirect host blocked
        val stagingEvil = tempFolder.newFolder("dl-evil-redirect")
        val evilDownloader = PluginPackageDownloader(
            open = { url ->
                FakeHttpURLConnection(
                    url = url,
                    statusCode = 302,
                    headers = mapOf("Location" to "https://evil.example.com/fake.bilp")
                )
            }
        )
        assertThrows(PluginDownloadFailure::class.java) {
            evilDownloader.download(entry, stagingEvil, PluginDownloadControl())
        }

        // 7. Control cancellation interrupts cleanly with code == "cancelled"
        val stagingCancel = tempFolder.newFolder("dl-cancel")
        val cancelControl = PluginDownloadControl()
        val cancelDownloader = PluginPackageDownloader(
            open = { url ->
                FakeHttpURLConnection(
                    url = url,
                    statusCode = 200,
                    contentLength = pkgBytes.size.toLong(),
                    body = pkgBytes,
                    chunkSizeOnRead = 64
                )
            }
        )
        val cancelEx = assertThrows(PluginDownloadFailure::class.java) {
            cancelDownloader.download(entry, stagingCancel, cancelControl) { _, _ ->
                cancelControl.cancel()
            }
        }
        assertEquals("cancelled", cancelEx.code)
    }

    @Test
    fun downloadedOfficialV2CommitsWhileExternalSignerIsRejectedOnOfficialStorePathAndPinnedOnBootstrap() {
        val officialSigner = createEcdsaSigner("official-root")
        val externalSigner = createEcdsaSigner("ext-dev")
        val officialRegistry = TrustedSignerRegistry(listOf(officialSigner.signer))

        val officialBytes = buildV2BilpBytes(
            pluginId = "com.bilab.plugin.audio.ort",
            versionCode = 21,
            entryClass = StoreOfficialSamplePlugin::class.java.name,
            signer = officialSigner.signer,
            privateKey = officialSigner.privateKey,
            permissions = setOf(PluginPermission.L2_ADAPT_AND_HOOK, PluginPermission.L3_NATIVE_OR_PRIVILEGED)
        )
        val officialEntry = sampleCatalogEntry(
            sha256 = sha256Hex(officialBytes),
            sizeBytes = officialBytes.size.toLong(),
            pluginId = "com.bilab.plugin.audio.ort",
            versionCode = 21
        )
        val dlOfficialDir = tempFolder.newFolder("e2e-official-dl")
        val downloadedOfficial = PluginPackageDownloader(
            open = { url -> FakeHttpURLConnection(url, statusCode = 200, body = officialBytes, contentLength = officialBytes.size.toLong()) }
        ).download(officialEntry, dlOfficialDir, PluginDownloadControl())

        // Official repo path: allowExternalSelfSigned = false accepts OFFICIAL_SIGNED
        val officialRepoDir = tempFolder.newFolder("e2e-official-repo")
        val officialRepo = PluginRepository(
            rootDir = officialRepoDir,
            signerRegistry = officialRegistry,
            enforcePosixPermissions = false,
            allowExternalSelfSigned = false
        )
        val officialPreview = PluginInstallPreviewCoordinator.inspectPackageFile(
            packageFile = downloadedOfficial,
            hostVersionCode = HOST_VERSION,
            repo = officialRepo,
            signerRegistry = officialRegistry,
            allowExternalSelfSigned = false
        ).getOrThrow()
        assertEquals(PluginTrustOrigin.OFFICIAL_SIGNED, officialPreview.trustOrigin)
        assertNull(officialPreview.blockedReason)
        assertEquals(21, officialPreview.versionCode)

        val officialCommit = PluginInstallPreviewCoordinator.commitReviewedInstall(
            packageFile = downloadedOfficial,
            hostVersionCode = HOST_VERSION,
            decision = PluginInstallUserDecision.INSTALL_AND_AUTHORIZE,
            repo = officialRepo
        ).getOrThrow()!!
        assertTrue(officialCommit.enabledAfterAction)
        assertEquals("com.bilab.plugin.audio.ort", officialCommit.pluginId)

        // External self-signed .bilp v2 packaged & served cleanly
        val externalBytes = buildExternalSelfSignedV2BilpBytes(
            pluginId = "org.thirdparty.storetest",
            versionCode = 5,
            entryClass = StoreExternalSamplePlugin::class.java.name,
            signer = externalSigner.signer,
            privateKey = externalSigner.privateKey
        )
        val externalEntry = sampleCatalogEntry(
            sha256 = sha256Hex(externalBytes),
            sizeBytes = externalBytes.size.toLong(),
            pluginId = "org.thirdparty.storetest",
            versionCode = 5
        )
        val dlExternalDir = tempFolder.newFolder("e2e-ext-dl")
        val downloadedExternal = PluginPackageDownloader(
            open = { url -> FakeHttpURLConnection(url, statusCode = 200, body = externalBytes, contentLength = externalBytes.size.toLong()) }
        ).download(externalEntry, dlExternalDir, PluginDownloadControl())

        // Online store path (allowExternalSelfSigned = false) MUST reject external-signed package even when SHA matches catalog
        val officialReject = PluginInstallPreviewCoordinator.inspectPackageFile(
            packageFile = downloadedExternal,
            hostVersionCode = HOST_VERSION,
            repo = officialRepo,
            signerRegistry = officialRegistry,
            allowExternalSelfSigned = false
        )
        assertTrue(officialReject.isFailure)
        val rejectEx = officialReject.exceptionOrNull() as BilpVerifyException
        assertEquals(PluginQuarantineReason.SIGNATURE_MISMATCH, rejectEx.reason)

        // Local import path (allowExternalSelfSigned = true) accepts EXTERNAL_SIGNED and pins signer in index
        val importRepoDir = tempFolder.newFolder("e2e-import-repo")
        val importRepo = PluginRepository(
            rootDir = importRepoDir,
            signerRegistry = officialRegistry,
            enforcePosixPermissions = false,
            allowExternalSelfSigned = true
        )
        val importPreview = PluginInstallPreviewCoordinator.inspectPackageFile(
            packageFile = downloadedExternal,
            hostVersionCode = HOST_VERSION,
            repo = importRepo,
            signerRegistry = officialRegistry,
            allowExternalSelfSigned = true
        ).getOrThrow()
        assertEquals(PluginTrustOrigin.EXTERNAL_SIGNED, importPreview.trustOrigin)
        assertEquals(externalSigner.signer.publicKeySha256, importPreview.verifiedSignerSha256)

        val extCommit = PluginInstallPreviewCoordinator.commitReviewedInstall(
            packageFile = downloadedExternal,
            hostVersionCode = HOST_VERSION,
            decision = PluginInstallUserDecision.INSTALL_AND_AUTHORIZE,
            repo = importRepo
        ).getOrThrow()!!
        assertTrue(extCommit.enabledAfterAction)

        // Bootstrap with allowExternalSelfSigned = true loads pinned external plugin
        val indexDoc = importRepo.exportIndexDocument()
        assertEquals(externalSigner.signer.publicKeySha256, indexDoc.entries.single().publicKeySha256)

        val bootSuccess = runBootstrap(
            indexDoc = indexDoc,
            packageBytes = externalBytes,
            registry = officialRegistry,
            allowExternalSelfSigned = true
        )
        assertEquals(PluginBootstrapStatus.SUCCEEDED, bootSuccess.status)
        assertTrue("org.thirdparty.storetest" in bootSuccess.activeTierCIds)
        assertTrue(bootSuccess.quarantined.isEmpty())

        // Clearing publicKeySha256 from index OR mismatching signer fails closed
        val unpinnedIndex = indexDoc.copy(
            entries = listOf(indexDoc.entries.single().copy(publicKeySha256 = null))
        )
        val unpinnedBoot = runBootstrap(
            indexDoc = unpinnedIndex,
            packageBytes = externalBytes,
            registry = officialRegistry,
            allowExternalSelfSigned = true
        )
        assertEquals(PluginBootstrapStatus.PARTIAL_QUARANTINED, unpinnedBoot.status)
        assertEquals(PluginQuarantineReason.SIGNATURE_MISMATCH, unpinnedBoot.quarantined["org.thirdparty.storetest"])

        val mismatchedIndex = indexDoc.copy(
            entries = listOf(indexDoc.entries.single().copy(publicKeySha256 = "f".repeat(64)))
        )
        val mismatchedBoot = runBootstrap(
            indexDoc = mismatchedIndex,
            packageBytes = externalBytes,
            registry = officialRegistry,
            allowExternalSelfSigned = true
        )
        assertEquals(PluginBootstrapStatus.PARTIAL_QUARANTINED, mismatchedBoot.status)
        assertEquals(PluginQuarantineReason.SIGNATURE_MISMATCH, mismatchedBoot.quarantined["org.thirdparty.storetest"])

        // External signer claiming reserved com.bilab.* namespace is rejected even with allowExternalSelfSigned = true
        val spoofBytes = buildExternalSelfSignedV2BilpBytes(
            pluginId = "com.bilab.spoofed",
            versionCode = 1,
            entryClass = StoreExternalSamplePlugin::class.java.name,
            signer = externalSigner.signer,
            privateKey = externalSigner.privateKey
        )
        val spoofIndex = PluginIndexDocument(
            revision = 1L,
            entries = listOf(
                PluginIndexEntry(
                    pluginId = "com.bilab.spoofed",
                    versionCode = 1,
                    versionName = "1.0.0",
                    tier = PluginTier.SIGNED_CODE,
                    enabled = true,
                    packageSha256 = sha256Hex(spoofBytes),
                    publicKeySha256 = externalSigner.signer.publicKeySha256,
                    permissions = setOf(PluginPermission.L1_CONTENT_FILTER)
                )
            )
        )
        val spoofBoot = runBootstrap(
            indexDoc = spoofIndex,
            packageBytes = spoofBytes,
            registry = officialRegistry,
            allowExternalSelfSigned = true
        )
        assertEquals(PluginBootstrapStatus.PARTIAL_QUARANTINED, spoofBoot.status)
        assertEquals(PluginQuarantineReason.SIGNATURE_MISMATCH, spoofBoot.quarantined["com.bilab.spoofed"])
    }

    private fun runBootstrap(
        indexDoc: PluginIndexDocument,
        packageBytes: ByteArray,
        registry: TrustedSignerRegistry,
        allowExternalSelfSigned: Boolean
    ) = PluginBootstrap.bootstrap(
        pluginIndexDigest = PluginIndexCodec.expectedRemoteDigest(indexDoc),
        hostVersionCode = HOST_VERSION,
        hostAppInfo = HostAppInfo("tv.danmaku.bili", HOST_VERSION, "9.21.0", "tv.danmaku.bili", "arm64-v8a"),
        themeSnapshot = HostThemeSnapshot(
            isDark = false,
            surfaceColor = 0xFFFFFFFF.toInt(),
            accentColor = 0xFFFB7299.toInt(),
            textPrimaryColor = 0xFF18191C.toInt(),
            textSecondaryColor = 0xFF61666D.toInt(),
            density = 1.0f
        ),
        hostClassLoader = javaClass.classLoader,
        source = object : PluginPackageSource {
            override fun fetchIndexJson(): String = PluginIndexCodec.encodeJson(indexDoc)
            override fun fetchPackageBytes(entry: PluginIndexEntry): ByteArray = packageBytes
        },
        tierBRuntime = TierBPluginRuntime(ContentFilterPipeline()),
        tierCRuntime = TierCPluginRuntime(
            bootLedger = PluginBootLedger(InMemoryBootLedgerStore()),
            classLoaderFactory = { manifest, _, parent -> IsolatedTestLoader(manifest.entryClass!!, parent) }
        ),
        signerRegistry = registry,
        diagnosticsSink = null,
        allowExternalSelfSigned = allowExternalSelfSigned
    )

    private fun officialCatalogBody(entries: List<OfficialPluginCatalogEntry>): ByteArray =
        OfficialPluginCatalogCodec.encodeJson(
            OfficialPluginCatalog(
                schemaVersion = OfficialPluginCatalogCodec.CURRENT_SCHEMA_VERSION,
                generatedAt = null,
                repository = OfficialPluginCatalogConfig.DEFAULT_REPOSITORY,
                plugins = entries
            )
        ).toByteArray(Charsets.UTF_8)

    private fun sampleCatalogEntry(
        sha256: String,
        sizeBytes: Long,
        pluginId: String = "com.bilab.plugin.audio.ort",
        versionCode: Int = 100
    ) = OfficialPluginCatalogEntry(
        pluginId = pluginId,
        displayName = "Plugin $pluginId",
        versionCode = versionCode,
        versionName = "$versionCode.0.0",
        minHostVersionCode = 1L,
        maxHostVersionCode = null,
        minApiLevel = 1,
        maxApiLevel = 1,
        supportedAbis = listOf("arm64-v8a", "armeabi-v7a"),
        fileName = "plugin-$versionCode.bilp",
        sizeBytes = sizeBytes,
        sha256 = sha256,
        releaseTag = "v$versionCode.0.0",
        downloadUrls = listOf(
            "https://github.com/${OfficialPluginCatalogConfig.DEFAULT_REPOSITORY}/releases/download/v$versionCode.0.0/plugin-$versionCode.bilp"
        )
    )

    private data class SignerFixture(
        val signer: TrustedSigner,
        val privateKey: PrivateKey
    )

    private fun createEcdsaSigner(keyId: String): SignerFixture {
        val kpg = KeyPairGenerator.getInstance("EC")
        kpg.initialize(ECGenParameterSpec("secp256r1"))
        val kp = kpg.generateKeyPair()
        val pubEncoded = kp.public.encoded
        val pubSha = PluginSignatureVerifier.computePublicKeySha256(pubEncoded)
        return SignerFixture(
            signer = TrustedSigner(
                keyId = keyId,
                algorithm = TrustedSignerRegistry.ALGORITHM_ECDSA_SHA256,
                publicKeyBase64 = Base64.getEncoder().encodeToString(pubEncoded),
                publicKeySha256 = pubSha
            ),
            privateKey = kp.private
        )
    }

    private fun buildV2BilpBytes(
        pluginId: String,
        versionCode: Int,
        entryClass: String,
        signer: TrustedSigner,
        privateKey: PrivateKey,
        permissions: Set<PluginPermission>
    ): ByteArray {
        val modelBytes = byteArrayOf(0x4f, 0x52, 0x54, 0x01, 0x02)
        val dexBytes = byteArrayOf(0x64, 0x65, 0x78, 0x0a, 0x30, 0x33, 0x35, 0x00)
        val payloadPath = "payloads/host.media.audio_ort/common/model.onnx"
        val payloadIndex = BilpPayloadIndex(
            formatVersion = 2,
            entries = listOf(
                BilpPayloadEntry(
                    path = payloadPath,
                    capabilityId = "host.media.audio_ort",
                    abi = null,
                    kind = BilpPayloadKind.MODEL_ASSET,
                    size = modelBytes.size.toLong(),
                    sha256 = sha256Hex(modelBytes)
                )
            )
        )
        val manifestObj = JSONObject()
            .put("id", pluginId)
            .put("versionCode", versionCode)
            .put("versionName", "$versionCode.0.0")
            .put("displayName", "Official $pluginId")
            .put("tier", "SIGNED_CODE")
            .put("minApiLevel", 1)
            .put("maxApiLevel", 1)
            .put("minHostVersionCode", 9_000_000L)
            .put("maxHostVersionCode", 9_999_999L)
            .put("permissions", JSONArray(permissions.map { it.name }))
            .put("entryClass", entryClass)
            .put("publicKeySha256", signer.publicKeySha256)

        val unsigned = linkedMapOf(
            BilpPackageVerifier.ENTRY_MANIFEST to manifestObj.toString().toByteArray(Charsets.UTF_8),
            BilpPackageVerifier.ENTRY_PAYLOAD_INDEX to BilpPayloadIndexCodec.encodeJson(payloadIndex).toByteArray(Charsets.UTF_8),
            "classes.dex" to dexBytes,
            payloadPath to modelBytes
        )
        val sigDigest = BilpPackageVerifier.computeSignableDigest(unsigned)
        val sigJson = PluginSignatureVerifier.signPayloadSha256(
            payloadSha256 = sigDigest,
            keyId = signer.keyId,
            algorithm = signer.algorithm,
            privateKey = privateKey,
            publicKeySha256 = signer.publicKeySha256
        ).toByteArray(Charsets.UTF_8)
        return TestZipBuilder.buildZipBytes(LinkedHashMap(unsigned).apply { put(BilpPackageVerifier.ENTRY_SIGNATURE, sigJson) })
    }

    private fun buildExternalSelfSignedV2BilpBytes(
        pluginId: String,
        versionCode: Int,
        entryClass: String,
        signer: TrustedSigner,
        privateKey: PrivateKey
    ): ByteArray {
        val dexBytes = byteArrayOf(0x64, 0x65, 0x78, 0x0a, 0x30, 0x33, 0x35, 0x00)
        val ruleBytes = byteArrayOf(0x7b, 0x7d)
        val payloadPath = "payloads/host.comment.observe/common/rule.bin"
        val payloadIndex = BilpPayloadIndex(
            formatVersion = 2,
            entries = listOf(
                BilpPayloadEntry(
                    path = payloadPath,
                    capabilityId = "host.comment.observe",
                    abi = null,
                    kind = BilpPayloadKind.MODEL_ASSET,
                    size = ruleBytes.size.toLong(),
                    sha256 = sha256Hex(ruleBytes)
                )
            )
        )
        val manifestObj = JSONObject()
            .put("id", pluginId)
            .put("versionCode", versionCode)
            .put("versionName", "$versionCode.0.0")
            .put("displayName", "External $pluginId")
            .put("tier", "SIGNED_CODE")
            .put("minApiLevel", 1)
            .put("maxApiLevel", 1)
            .put("minHostVersionCode", 9_000_000L)
            .put("maxHostVersionCode", 9_999_999L)
            .put("permissions", JSONArray(listOf(PluginPermission.L1_CONTENT_FILTER.name)))
            .put("entryClass", entryClass)
            .put("publicKeySha256", signer.publicKeySha256)
        val extSignerJson = JSONObject()
            .put("keyId", signer.keyId)
            .put("algorithm", signer.algorithm)
            .put("publicKeyBase64", signer.publicKeyBase64)
            .put("publicKeySha256", signer.publicKeySha256)
            .toString()
            .toByteArray(Charsets.UTF_8)

        val unsigned = linkedMapOf(
            BilpPackageVerifier.ENTRY_MANIFEST to manifestObj.toString().toByteArray(Charsets.UTF_8),
            BilpPackageVerifier.ENTRY_PAYLOAD_INDEX to BilpPayloadIndexCodec.encodeJson(payloadIndex).toByteArray(Charsets.UTF_8),
            BilpPackageVerifier.ENTRY_EXTERNAL_SIGNER to extSignerJson,
            "classes.dex" to dexBytes,
            payloadPath to ruleBytes
        )
        val sigDigest = BilpPackageVerifier.computeSignableDigest(unsigned)
        val sigJson = PluginSignatureVerifier.signPayloadSha256(
            payloadSha256 = sigDigest,
            keyId = signer.keyId,
            algorithm = signer.algorithm,
            privateKey = privateKey,
            publicKeySha256 = signer.publicKeySha256
        ).toByteArray(Charsets.UTF_8)
        return TestZipBuilder.buildZipBytes(LinkedHashMap(unsigned).apply { put(BilpPackageVerifier.ENTRY_SIGNATURE, sigJson) })
    }

    private fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256")
            .digest(bytes)
            .joinToString("") { "%02x".format(Locale.ROOT, it) }

    private class FakeHttpURLConnection(
        url: URL,
        private val statusCode: Int,
        private val body: ByteArray = ByteArray(0),
        private val headers: Map<String, String> = emptyMap(),
        private val contentLength: Long = -1L,
        private val chunkSizeOnRead: Int = Int.MAX_VALUE,
        private val onConnectCapture: ((Map<String, String>) -> Unit)? = null
    ) : HttpURLConnection(url) {
        private val reqHeaders = LinkedHashMap<String, String>()
        private val invokedCapture = AtomicBoolean(false)
        var disconnected = false
            private set

        override fun setRequestProperty(key: String?, value: String?) {
            if (key != null && value != null) reqHeaders[key] = value
        }

        override fun getResponseCode(): Int {
            if (invokedCapture.compareAndSet(false, true)) {
                onConnectCapture?.invoke(LinkedHashMap(reqHeaders))
            }
            return statusCode
        }

        override fun getHeaderField(name: String?): String? =
            headers.entries.firstOrNull { it.key.equals(name, ignoreCase = true) }?.value

        override fun getContentLengthLong(): Long = contentLength

        override fun getContentEncoding(): String? = getHeaderField("Content-Encoding")

        override fun getInputStream(): InputStream {
            if (chunkSizeOnRead == Int.MAX_VALUE) {
                return ByteArrayInputStream(body)
            }
            val pos = AtomicInteger(0)
            return object : InputStream() {
                override fun read(): Int {
                    val i = pos.getAndIncrement()
                    return if (i < body.size) body[i].toInt() and 0xFF else -1
                }

                override fun read(b: ByteArray, off: Int, len: Int): Int {
                    val cur = pos.get()
                    if (cur >= body.size) return -1
                    val n = minOf(len, chunkSizeOnRead, body.size - cur)
                    System.arraycopy(body, cur, b, off, n)
                    pos.addAndGet(n)
                    return n
                }
            }
        }

        override fun disconnect() {
            disconnected = true
        }
        override fun usingProxy(): Boolean = false
        override fun connect() {}
    }

    private class IsolatedTestLoader(
        private val targetClassName: String,
        parent: ClassLoader
    ) : ClassLoader(parent) {
        override fun loadClass(name: String, resolve: Boolean): Class<*> {
            if (name == targetClassName || name.startsWith("$targetClassName$")) {
                findLoadedClass(name)?.let { return it }
                val res = name.replace('.', '/') + ".class"
                val bytes = requireNotNull(
                    PluginStoreCatalogAndDownloaderTest::class.java.classLoader?.getResourceAsStream(res)
                ).use { it.readBytes() }
                return defineClass(name, bytes, 0, bytes.size).also {
                    if (resolve) resolveClass(it)
                }
            }
            return super.loadClass(name, resolve)
        }
    }

    companion object {
        private const val HOST_VERSION = 9_210_000L
    }
}

internal class StoreOfficialSamplePlugin : BilPlugin {
    override val manifest: PluginManifest = PluginManifest(
        id = "com.bilab.plugin.audio.ort",
        versionCode = 21,
        versionName = "21.0.0",
        displayName = "Official Store Sample",
        tier = PluginTier.SIGNED_CODE,
        permissions = setOf(PluginPermission.L2_ADAPT_AND_HOOK, PluginPermission.L3_NATIVE_OR_PRIVILEGED),
        entryClass = StoreOfficialSamplePlugin::class.java.name
    )

    override fun onLoad(host: PluginHostContext): PluginSession = object : PluginSession {
        private val active = AtomicBoolean(true)
        override val pluginId: String = manifest.id
        override val isActive: Boolean get() = active.get()
        override fun close() {
            active.set(false)
        }
    }
}

internal class StoreExternalSamplePlugin : BilPlugin {
    override val manifest: PluginManifest = PluginManifest(
        id = "org.thirdparty.storetest",
        versionCode = 5,
        versionName = "5.0.0",
        displayName = "External Store Sample",
        tier = PluginTier.SIGNED_CODE,
        permissions = setOf(PluginPermission.L1_CONTENT_FILTER),
        entryClass = StoreExternalSamplePlugin::class.java.name
    )

    override fun onLoad(host: PluginHostContext): PluginSession = object : PluginSession {
        private val active = AtomicBoolean(true)
        override val pluginId: String = manifest.id
        override val isActive: Boolean get() = active.get()
        override fun close() {
            active.set(false)
        }
    }
}

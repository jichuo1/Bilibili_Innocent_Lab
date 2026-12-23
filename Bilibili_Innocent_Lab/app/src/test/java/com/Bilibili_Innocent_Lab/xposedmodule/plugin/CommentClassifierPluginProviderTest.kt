// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.plugin

import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.FishScorePolicy
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.OjinjinEngineMode
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.OjinjinFusionWeights
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.OjinjinNeuralScore
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.comment.BilpCommentClassifierPluginProvider
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.comment.CAPABILITY_CLASSIFIER_RUNTIME
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.comment.CommentClassifierAtomicValidator
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.comment.CommentClassifierModelCatalog
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.comment.CommentClassifierPluginProvider
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.comment.CommentClassifierProviderBridge
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.comment.CommentClassifierProviderState
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.comment.CommentClassifierRuntimeCoordinator
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.comment.CommentPageContextTracker
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.comment.CommentModelProfile
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.comment.CommentModelRoleHint
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.comment.CommentModelRepo
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.comment.CommentModelSource
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.comment.InstalledCommentModelRecord
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.comment.OFFICIAL_COMMENT_CLASSIFIER_PLUGIN_ID
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.comment.OfficialCommentModelFamily
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.comment.OfficialCommentModelSpec
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.comment.defaultClassifierThreads
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.store.CommentClassifierModelStore
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.store.CommentClassifierReleaseClient
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.store.CommentModelDeviceBenchmark
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.store.CommentModelDownloadControl
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.store.CommentModelLocalBenchmark
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.catalog.CoreFeatureConflictCatalog
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.conflict.FeatureSuppressionRegistry
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.container.BilpPackageVerifier
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.container.PluginRepository
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.state.PluginInstallPreviewCoordinator
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.state.PluginInstallUserDecision
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.container.BilpPayloadEntry
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.container.BilpPayloadIndex
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.container.BilpPayloadIndexCodec
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.container.BilpPayloadKind
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.container.PluginIndexCodec
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.container.PluginIndexDocument
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.container.PluginIndexEntry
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
import com.bilab.plugin.api.model.HostAppInfo
import com.bilab.plugin.api.model.HostThemeSnapshot
import com.bilab.plugin.api.model.PluginManifest
import com.bilab.plugin.api.model.PluginPermission
import com.bilab.plugin.api.model.PluginProcessScope
import com.bilab.plugin.api.model.PluginTier
import com.bilab.plugin.api.spi.BilPlugin
import com.bilab.plugin.api.spi.PluginCommentBatchScore
import com.bilab.plugin.api.spi.PluginCommentClassifier
import com.bilab.plugin.api.spi.PluginCommentPageItem
import com.bilab.plugin.api.spi.PluginHostContext
import com.bilab.plugin.api.spi.PluginSession
import com.bilab.testfixtures.TestElf16KbBuilder
import com.bilab.testfixtures.TestZipBuilder
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.spec.ECGenParameterSpec
import java.util.Base64
import java.util.Locale
import java.util.concurrent.AbstractExecutorService
import java.util.concurrent.TimeUnit
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * End-to-end tests for thin `:plugins:comment-classifier`, on-demand model store/download/import,
 * provider lifecycle, calibrated MeguvizCAC score propagation, and PluginBootstrap routing.
 */
class CommentClassifierPluginProviderTest {

    @Test
    fun `larger worker budget applies to Ojinjin and MeguvizCAC v2+ on devices with eight available CPUs`() {
        for (id in listOf(
            "nano", "lite", "pro", "cascade", "ojinjin_lite", "ojinjinnet_v1_5_0_pro",
            "meguvizcac_v2_5_0_apexprism_zenith_bootable_v12", "meguvizcac_v3_0_0_preview"
        )) {
            val mode = OjinjinEngineMode.fromId(id)
            assertEquals(4, defaultClassifierThreads(mode, 8))
            assertEquals(2, defaultClassifierThreads(mode, 6))
        }
        for (id in listOf("custom_local", "cac_v02", "meguvizcac_v0_3_0_loop_2x4_e192", "rules")) {
            assertEquals(2, defaultClassifierThreads(OjinjinEngineMode.fromId(id), 8))
        }
    }

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `official catalog SHA256, URL allowlist, download with Range resume, and local zip import work securely`() {
        // 1. Built-in fallback catalog covers stable OjinjinNet releases + gh-proxy mirror only.
        assertEquals(3, CommentClassifierModelCatalog.OFFICIAL_MODELS.size)
        assertTrue(CommentClassifierModelCatalog.OFFICIAL_MODELS.all { it.repo == CommentModelRepo.OJINJIN_NET })
        for (spec in CommentClassifierModelCatalog.OFFICIAL_MODELS) {
            assertTrue(CommentClassifierModelCatalog.isValidSha256(spec.sha256))
            assertTrue(spec.sizeBytes > 0L)
            for (url in spec.downloadSources()) {
                assertTrue("URL must pass allowlist: $url", CommentClassifierModelCatalog.isAllowedOfficialSourceUrl(url))
            }
        }
        assertFalse(CommentClassifierModelCatalog.isAllowedOfficialSourceUrl("https://evil.example.com/model.zip"))
        assertFalse(CommentClassifierModelCatalog.isAllowedOfficialSourceUrl("http://github.com/jichuo1/MeguvizCAC/releases/download/v0.3.0/x.zip"))

        // 2. Mock HTTP download + Range resume + SHA-256 verification.
        val sampleCacZip = buildZipBytes(
            mapOf(
                "manifest.json" to """{"name":"MeguvizCAC","prelude_file":"prelude.onnx","core_file":"core_step.onnx"}""".toByteArray(),
                "vocab.txt" to "[PAD]\n[UNK]\n[CLS]\n[SEP]\n".toByteArray(),
                "prelude.onnx" to byteArrayOf(1, 2, 3, 4),
                "core_step.onnx" to byteArrayOf(5, 6, 7, 8)
            )
        )
        val spec = OfficialCommentModelSpec(
            id = "cac_v03_2x4_e192",
            repo = CommentModelRepo.MEGUVIZ_CAC,
            versionTag = "v0.3.0",
            family = OfficialCommentModelFamily.MEGUVIZ_CAC_V03,
            roleHint = CommentModelRoleHint.CAC,
            title = "MeguvizCAC Test",
            subtitle = "Test",
            fileName = "meguvizcac-v0.3-loop-2x4-e192-int8.zip",
            sizeBytes = sampleCacZip.size.toLong(),
            sha256 = sha256Hex(sampleCacZip),
            downloadUrl = "https://github.com/jichuo1/MeguvizCAC/releases/download/v0.3.0/meguvizcac-v0.3-loop-2x4-e192-int8.zip"
        )
        val modelsDir = tempFolder.newFolder("models_store")
        val partialSplit = sampleCacZip.size / 2
        File(modelsDir, "${spec.id}.part").writeBytes(sampleCacZip.copyOfRange(0, partialSplit))

        val store = CommentClassifierModelStore(
            modelsDir = modelsDir,
            officialModels = listOf(spec),
            openConnection = { url -> MockRangeConnection(url, sampleCacZip) }
        )
        val downloaded = store.downloadOfficialModel(spec, CommentModelDownloadControl())
        assertTrue(downloaded.isFile)
        assertEquals(spec.sizeBytes, downloaded.length())
        assertEquals(setOf("cac_v03_2x4_e192"), CommentClassifierModelCatalog.parseIndexJson(store.exportIndexJson()).keys)

        // 3. Local .zip import (valid MeguvizCAC v0.3 vs Zip-Slip rejected).
        val imported = store.importCustomModelZip(ByteArrayInputStream(sampleCacZip), "my-cac-v04.zip")
        assertEquals("custom_local", imported.id)
        assertEquals("cac_v03", imported.formatHint)
        assertNotNull(store.customModelRecord())

        val maliciousZip = buildZipBytes(
            mapOf(
                "../../evil.txt" to "pwn".toByteArray(),
                "vocab.txt" to "[PAD]\n".toByteArray(),
                "model_int8.onnx" to byteArrayOf(1)
            )
        )
        try {
            store.importCustomModelZip(ByteArrayInputStream(maliciousZip), "bad.zip")
            fail("Expected Zip-Slip import to fail")
        } catch (_: Exception) {
            // Expected fail-closed rejection; previously imported valid custom model must remain intact.
        }
        assertNotNull(store.customModelRecord())
        assertTrue(store.deleteModel("custom_local"))
        assertNull(store.customModelRecord())
    }

    @Test
    fun `thin provider validates runtime package, materializes models on demand, propagates CAC probs, and locks restart on native failure`() {
        val (signer, privateKey) = createEcdsaKeyPair("comment-classifier-test-key")
        val registry = TrustedSignerRegistry(listOf(signer))
        val minimalDex = ByteArray(128) { idx -> if (idx < 4) "dex\n"[idx].code.toByte() else idx.toByte() }
        val arm64Elf = TestElf16KbBuilder.buildElf64(16384L)

        val runtimePayload = listOf(
            "payloads/$CAPABILITY_CLASSIFIER_RUNTIME/comment_classifier.dex" to Triple(
                CAPABILITY_CLASSIFIER_RUNTIME,
                null to BilpPayloadKind.DEX,
                minimalDex
            ),
            "payloads/$CAPABILITY_CLASSIFIER_RUNTIME/arm64-v8a/libonnxruntime.so" to Triple(
                CAPABILITY_CLASSIFIER_RUNTIME,
                "arm64-v8a" to BilpPayloadKind.NATIVE_LIB,
                arm64Elf
            ),
            "payloads/$CAPABILITY_CLASSIFIER_RUNTIME/arm64-v8a/libonnxruntime4j_jni.so" to Triple(
                CAPABILITY_CLASSIFIER_RUNTIME,
                "arm64-v8a" to BilpPayloadKind.NATIVE_LIB,
                arm64Elf
            )
        )

        val validFile = tempFolder.newFile("classifier-thin.bilp")
        writeV2Package(validFile, OFFICIAL_COMMENT_CLASSIFIER_PLUGIN_ID, signer, privateKey, runtimePayload)
        val validBundle = BilpPackageVerifier.verify(validFile, HOST_VERSION, registry)
        val repository = PluginRepository(tempFolder.newFolder("classifier_repository"), registry, enforcePosixPermissions = false)
        val preview = PluginInstallPreviewCoordinator.inspectPackageFile(
            validFile, HOST_VERSION, repository, registry
        ).getOrThrow()
        assertEquals(setOf(CoreFeatureConflictCatalog.COMMENT_AI_RULE), preview.conflictFeatureIds)
        assertTrue(preview.unknownRequiredCapabilities.isEmpty())
        assertTrue(PluginInstallPreviewCoordinator.inspectPackageFile(
            validFile, HOST_VERSION, repository, registry, apiLevel = 1
        ).isFailure)
        val installedPackage = PluginInstallPreviewCoordinator.commitReviewedInstall(
            validFile, HOST_VERSION, PluginInstallUserDecision.INSTALL_AND_AUTHORIZE, repo = repository
        ).getOrThrow()
        assertTrue(installedPackage?.enabledAfterAction == true)

        val validatorOk = CommentClassifierAtomicValidator.validateBundle(
            bundle = validBundle,
            runtimeAbi = "arm64-v8a",
            enforcePinnedOrtSpec = false
        )
        assertTrue(validatorOk.valid)

        // Prepare synthetic custom_local + cac_v03_2x4_e192 zip in a mock CommentModelSource.
        val fakeCacDir = tempFolder.newFolder("src_models")
        val cacZipBytes = buildZipBytes(
            mapOf(
                "manifest.json" to """{"name":"MeguvizCAC","prelude_file":"prelude.onnx","core_file":"core_step.onnx"}""".toByteArray(),
                "vocab.txt" to "[PAD]\n[UNK]\n[CLS]\n[SEP]\n".toByteArray(),
                "prelude.onnx" to byteArrayOf(11, 22),
                "core_step.onnx" to byteArrayOf(33, 44)
            )
        )
        val modelStoreDir = File(fakeCacDir, "store").apply { mkdirs() }
        val modelStore = CommentClassifierModelStore(modelStoreDir)
        modelStore.importCustomModelZip(ByteArrayInputStream(cacZipBytes), "local-cac.zip")

        var exposeModels = false
        val mockSource = object : CommentModelSource {
            override fun fetchModelIndexJson(): String? = if (exposeModels) modelStore.exportIndexJson() else "{}"
            override fun openModelZip(modelId: String): InputStream? =
                if (exposeModels) modelStore.installedModelFile(modelId)?.inputStream() else null
        }

        val cacheRoot = tempFolder.newFolder("provider_cache")
        val openedDirsHistory = mutableListOf<Set<String>>()
        val provider = BilpCommentClassifierPluginProvider(
            bundle = validBundle,
            packageFile = validFile,
            pluginCacheRoot = cacheRoot,
            enforcePosixPermissions = false,
            modelSourceLookup = { mockSource },
            classifierLoader = { _, _, dirs ->
                openedDirsHistory += dirs.keys.toSet()
                object : PluginCommentClassifier {
                    override fun availableModes(): Set<String> = dirs.keys
                    override fun predictBatch(texts: List<String>, mode: String): PluginCommentBatchScore {
                        val probs = FloatArray(texts.size) { idx -> if (texts[idx].contains("AI")) 0.87f else 0.14f }
                        val logits = FloatArray(texts.size) { idx -> if (texts[idx].contains("AI")) 1.9f else -1.8f }
                        return PluginCommentBatchScore(
                            logits = logits,
                            usedTiers = Array(texts.size) { mode },
                            escalatedCount = 0,
                            calibratedProbs = probs
                        )
                    }
                }
            }
        )

        val directExecutor = object : AbstractExecutorService() {
            override fun shutdown() = Unit
            override fun shutdownNow(): List<Runnable> = emptyList()
            override fun isShutdown(): Boolean = false
            override fun isTerminated(): Boolean = false
            override fun awaitTermination(timeout: Long, unit: TimeUnit): Boolean = true
            override fun execute(command: Runnable) = command.run()
        }

        // An unavailable model keeps the selected offline rule active.
        assertEquals(
            CommentClassifierProviderState.MODELS_MISSING,
            provider.prepareForMode(OjinjinEngineMode.CUSTOM_LOCAL, cacheRoot, "arm64-v8a")
        )

        // Expose imported model -> prepare succeeds, extracts zip, and caches calibratedProb.
        exposeModels = true
        val suppression = FeatureSuppressionRegistry()
        val coordinator = CommentClassifierRuntimeCoordinator(
            providerLookup = { provider },
            abiResolver = { "arm64-v8a" },
            backgroundExecutor = directExecutor,
            suppressionRegistry = suppression
        )
        assertFalse(coordinator.ruleSuppressed(OjinjinEngineMode.CUSTOM_LOCAL))
        coordinator.prewarmBatch(listOf("AI 评论", "普通评论"), OjinjinEngineMode.CUSTOM_LOCAL, cacheRoot)
        assertTrue(coordinator.ruleSuppressed(OjinjinEngineMode.CUSTOM_LOCAL))
        assertFalse(coordinator.ruleSuppressed(OjinjinEngineMode.RULES_ONLY))
        assertEquals(setOf(OFFICIAL_COMMENT_CLASSIFIER_PLUGIN_ID), suppression.activeOwners(CoreFeatureConflictCatalog.COMMENT_AI_RULE))
        assertFalse(suppression.isSuppressed("comment.filter"))
        assertEquals(CommentClassifierProviderState.READY, provider.state)
        assertTrue(provider.isReadyFor(OjinjinEngineMode.CUSTOM_LOCAL))
        assertEquals(listOf(setOf("custom_local")), openedDirsHistory)
        assertEquals(
            OjinjinNeuralScore(1.9f, "custom_local", 0.87f),
            coordinator.lookupCached("AI 评论", OjinjinEngineMode.CUSTOM_LOCAL)?.score
        )
        assertEquals(
            OjinjinNeuralScore(-1.8f, "custom_local", 0.14f),
            coordinator.lookupCached("普通评论", OjinjinEngineMode.CUSTOM_LOCAL)?.score
        )

        suppression.releaseAllForPlugin(OFFICIAL_COMMENT_CLASSIFIER_PLUGIN_ID)
        assertFalse(coordinator.ruleSuppressed(OjinjinEngineMode.CUSTOM_LOCAL))
        assertNull(coordinator.lookupCached("AI 评论", OjinjinEngineMode.CUSTOM_LOCAL))

        // Native init UnsatisfiedLinkError locks RESTART_REQUIRED.
        val failingProvider = BilpCommentClassifierPluginProvider(
            bundle = validBundle,
            packageFile = validFile,
            pluginCacheRoot = tempFolder.newFolder("failing_cache"),
            enforcePosixPermissions = false,
            modelSourceLookup = { mockSource },
            classifierLoader = { _, _, _ -> throw UnsatisfiedLinkError("simulated native link error") }
        )
        assertEquals(
            CommentClassifierProviderState.RESTART_REQUIRED,
            failingProvider.prepareForMode(OjinjinEngineMode.CUSTOM_LOCAL, cacheRoot, "arm64-v8a")
        )
        assertEquals(
            CommentClassifierProviderState.RESTART_REQUIRED,
            failingProvider.prepareForMode(OjinjinEngineMode.CUSTOM_LOCAL, cacheRoot, "arm64-v8a")
        )
    }

    @Test
    fun `plugin bootstrap routes official comment-classifier package into media binder`() {
        val (signer, privateKey) = createEcdsaKeyPair("boot-classifier-key")
        val registry = TrustedSignerRegistry(listOf(signer))
        val pkgFile = tempFolder.newFile("boot-classifier.bilp")
        val dexPayload = ByteArray(64) { idx -> idx.toByte() }
        writeV2Package(
            target = pkgFile,
            pluginId = OFFICIAL_COMMENT_CLASSIFIER_PLUGIN_ID,
            signer = signer,
            privateKey = privateKey,
            payloadSpecs = listOf(
                "payloads/$CAPABILITY_CLASSIFIER_RUNTIME/comment_classifier.dex" to Triple(
                    CAPABILITY_CLASSIFIER_RUNTIME,
                    null to BilpPayloadKind.DEX,
                    dexPayload
                )
            ),
            entryClass = BootstrapDummyClassifierPlugin::class.java.name
        )
        val pkgSha = sha256Hex(pkgFile.readBytes())
        val indexEntry = PluginIndexEntry(
            pluginId = OFFICIAL_COMMENT_CLASSIFIER_PLUGIN_ID,
            versionCode = 1,
            versionName = "1.0.0",
            tier = PluginTier.SIGNED_CODE,
            enabled = true,
            packageSha256 = pkgSha,
            publicKeySha256 = signer.publicKeySha256,
            permissions = setOf(PluginPermission.L2_ADAPT_AND_HOOK, PluginPermission.L3_NATIVE_OR_PRIVILEGED)
        )
        val indexDoc = PluginIndexDocument(revision = 1L, entries = listOf(indexEntry))
        val indexJson = PluginIndexCodec.encodeJson(indexDoc)
        val indexDigest = PluginIndexCodec.canonicalDigest(indexDoc)
        val cacheRoot = tempFolder.newFolder("boot_cache")
        val source = object : PluginPackageSource {
            override fun fetchIndexJson(): String = indexJson
            override fun fetchPackageBytes(entry: PluginIndexEntry): ByteArray? = null
            override fun fetchPackageFile(entry: PluginIndexEntry, cacheDir: File): File = pkgFile
        }
        val runtime = TierCPluginRuntime(
            bootLedger = PluginBootLedger(InMemoryBootLedgerStore()),
            classLoaderFactory = { _, _, _ -> ClassifierBootLoader(javaClass.classLoader!!) }
        )
        try {
            val res = PluginBootstrap.bootstrap(
                pluginIndexDigest = indexDigest,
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
                source = source,
                tierBRuntime = TierBPluginRuntime(ContentFilterPipeline()),
                tierCRuntime = runtime,
                signerRegistry = registry,
                diagnosticsSink = null,
                cacheDir = cacheRoot
            )
            assertEquals(PluginBootstrapStatus.SUCCEEDED, res.status)
            assertNotNull(CommentClassifierProviderBridge.activeProvider())
            assertTrue(runtime.unload(OFFICIAL_COMMENT_CLASSIFIER_PLUGIN_ID))
            assertNull(CommentClassifierProviderBridge.activeProvider())
        } finally {
            CommentClassifierProviderBridge.resetForTest()
        }
    }

    private class MockRangeConnection(url: URL, private val data: ByteArray) : HttpURLConnection(url) {
        private var startOffset = 0
        private var code = 200

        override fun connect() = Unit
        override fun disconnect() = Unit
        override fun usingProxy(): Boolean = false

        override fun getResponseCode(): Int {
            val range = getRequestProperty("Range")
            if (range != null && range.startsWith("bytes=") && range.endsWith("-")) {
                startOffset = range.removePrefix("bytes=").removeSuffix("-").toInt()
                code = 206
            } else {
                startOffset = 0
                code = 200
            }
            return code
        }

        override fun getHeaderField(name: String?): String? = when (name) {
            "Content-Range" -> if (code == 206) "bytes $startOffset-${data.size - 1}/${data.size}" else null
            else -> null
        }

        override fun getContentLengthLong(): Long = (data.size - startOffset).toLong()

        override fun getInputStream(): InputStream =
            ByteArrayInputStream(data, startOffset, data.size - startOffset)
    }

    private class ClassifierBootLoader(parent: ClassLoader) : ClassLoader(parent) {
        override fun loadClass(name: String, resolve: Boolean): Class<*> =
            if (name == BootstrapDummyClassifierPlugin::class.java.name) BootstrapDummyClassifierPlugin::class.java
            else super.loadClass(name, resolve)
    }

    class BootstrapDummyClassifierPlugin : BilPlugin {
        override val manifest = PluginManifest(
            id = OFFICIAL_COMMENT_CLASSIFIER_PLUGIN_ID,
            versionCode = 1,
            versionName = "1.0.0",
            displayName = "Comment Classifier",
            tier = PluginTier.SIGNED_CODE,
            permissions = setOf(PluginPermission.L2_ADAPT_AND_HOOK, PluginPermission.L3_NATIVE_OR_PRIVILEGED),
            entryClass = BootstrapDummyClassifierPlugin::class.java.name,
            targetProcesses = setOf(PluginProcessScope.MAIN)
        )

        override fun onLoad(host: PluginHostContext): PluginSession = object : PluginSession {
            override val pluginId: String = manifest.id
            override var isActive: Boolean = true
            override fun close() { isActive = false }
        }
    }

    private data class SignerKeyPair(val signer: TrustedSigner, val privateKey: PrivateKey)

    private fun createEcdsaKeyPair(keyId: String): SignerKeyPair {
        val kpg = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }
        val kp = kpg.generateKeyPair()
        val pubB64 = Base64.getEncoder().encodeToString(kp.public.encoded)
        val pubSha = PluginSignatureVerifier.computePublicKeySha256(kp.public.encoded)
        return SignerKeyPair(TrustedSigner(keyId, "SHA256withECDSA", pubB64, pubSha), kp.private)
    }

    private fun buildZipBytes(entries: Map<String, ByteArray>): ByteArray {
        val baos = ByteArrayOutputStream()
        ZipOutputStream(baos).use { zos ->
            for ((name, data) in entries) {
                zos.putNextEntry(ZipEntry(name))
                zos.write(data)
                zos.closeEntry()
            }
        }
        return baos.toByteArray()
    }

    private fun writeV2Package(
        target: File,
        pluginId: String,
        signer: TrustedSigner,
        privateKey: PrivateKey,
        payloadSpecs: List<Pair<String, Triple<String, Pair<String?, BilpPayloadKind>, ByteArray>>>,
        entryClass: String = "$pluginId.Entry"
    ) {
        val indexEntries = payloadSpecs.map { (path, spec) ->
            val (capId, abiAndKind, rawBytes) = spec
            BilpPayloadEntry(path, capId, abiAndKind.first, abiAndKind.second, rawBytes.size.toLong(), sha256Hex(rawBytes))
        }
        val payloadIndexJson = BilpPayloadIndexCodec.encodeJson(BilpPayloadIndex(2, indexEntries)).toByteArray(Charsets.UTF_8)
        val manifestBytes = JSONObject()
            .put("id", pluginId)
            .put("versionCode", 1)
            .put("versionName", "1.0.0")
            .put("displayName", pluginId)
            .put("tier", PluginTier.SIGNED_CODE.name)
            .put("minApiLevel", 2)
            .put("maxApiLevel", 2)
            .put("requires", JSONArray().put(JSONObject().put("capabilityId", CAPABILITY_CLASSIFIER_RUNTIME)))
            .put("minHostVersionCode", 1L)
            .put("permissions", JSONArray().put(PluginPermission.L2_ADAPT_AND_HOOK.name).put(PluginPermission.L3_NATIVE_OR_PRIVILEGED.name))
            .put("entryClass", entryClass)
            .put("publicKeySha256", signer.publicKeySha256)
            .put("targetProcesses", JSONArray().put(PluginProcessScope.MAIN.name))
            .toString().toByteArray(Charsets.UTF_8)

        val entries = linkedMapOf<String, ByteArray>(
            "manifest.json" to manifestBytes,
            "payload-index.json" to payloadIndexJson,
            "classes.dex" to byteArrayOf(0x64, 0x65, 0x78, 0x0a, 0x30, 0x33, 0x35, 0x00)
        )
        for ((path, spec) in payloadSpecs) {
            entries[path] = spec.third
        }
        val digest = BilpPackageVerifier.computeSignableDigest(entries)
        val sigBytes = java.security.Signature.getInstance(signer.algorithm).apply {
            initSign(privateKey)
            update("bilp.sig.v1:$digest".toByteArray(Charsets.UTF_8))
        }.sign()
        entries["META-INF/BILP_SIG.json"] = JSONObject()
            .put("schemaVersion", 1)
            .put("keyId", signer.keyId)
            .put("algorithm", signer.algorithm)
            .put("payloadSha256", digest)
            .put("signature", Base64.getEncoder().encodeToString(sigBytes))
            .put("publicKeySha256", signer.publicKeySha256)
            .toString().toByteArray(Charsets.UTF_8)

        TestZipBuilder.buildZip(target, entries)
    }

    private fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(Locale.ROOT, it) }

    @Test
    fun `dynamic GitHub releases discovery handles new and historical models, partial failures, cache round-trip, and cascade resolution`() {
        val ojZipNew = buildZipBytes(
            mapOf("vocab.txt" to "[PAD]\n[UNK]\n".toByteArray(), "model_int8.onnx" to byteArrayOf(1, 2, 3))
        )
        val ojZipOld = buildZipBytes(
            mapOf("vocab.txt" to "[PAD]\n[UNK]\n".toByteArray(), "model_int8.onnx" to byteArrayOf(4, 5, 6, 7))
        )
        val ojShaNew = sha256Hex(ojZipNew)
        val ojShaOld = sha256Hex(ojZipOld)
        val ojJson = """
            [
              {
                "tag_name": "v1.6.0",
                "draft": false,
                "published_at": "2026-12-01T00:00:00Z",
                "assets": [
                  {
                    "name": "ojinjinnet-nano-int8-v1.6.0.zip",
                    "size": ${ojZipNew.size},
                    "digest": "sha256:$ojShaNew",
                    "browser_download_url": "https://github.com/LiJiaHua1024/OjinjinNet/releases/download/v1.6.0/ojinjinnet-nano-int8-v1.6.0.zip"
                  },
                  {
                    "name": "ojinjinnet-pro-int8-v1.6.0.zip",
                    "size": ${ojZipNew.size},
                    "digest": "sha256:$ojShaNew",
                    "browser_download_url": "https://github.com/LiJiaHua1024/OjinjinNet/releases/download/v1.6.0/ojinjinnet-pro-int8-v1.6.0.zip"
                  },
                  {
                    "name": "SHA256SUMS.txt",
                    "size": 128,
                    "browser_download_url": "https://github.com/LiJiaHua1024/OjinjinNet/releases/download/v1.6.0/SHA256SUMS.txt"
                  }
                ]
              },
              {
                "tag_name": "v1.4.0",
                "draft": false,
                "published_at": "2026-11-15T00:00:00Z",
                "assets": [
                  {
                    "name": "ojinjinnet-pro-int8-v1.4.0.zip",
                    "size": ${ojZipOld.size},
                    "digest": "sha256:$ojShaOld",
                    "browser_download_url": "https://github.com/LiJiaHua1024/OjinjinNet/releases/download/v1.4.0/ojinjinnet-pro-int8-v1.4.0.zip"
                  }
                ]
              }
            ]
        """.trimIndent()
        val cacJson = """
            [
              {
                "tag_name": "v0.4-data",
                "draft": false,
                "assets": [
                  {
                    "name": "stage2_qwen_bundle.zip",
                    "size": 999999,
                    "browser_download_url": "https://github.com/jichuo1/MeguvizCAC/releases/download/v0.4-data/stage2_qwen_bundle.zip"
                  }
                ]
              },
              {
                "tag_name": "v0.3.0",
                "draft": false,
                "assets": [
                  {
                    "name": "meguvizcac-v0.3-loop-2x4-e192-int8.zip",
                    "size": 9931485,
                    "digest": "sha256:0c81dd68fa7ead21d3bc16441bbc189d033f9d28655926e0227ce039d1824a97",
                    "browser_download_url": "https://github.com/jichuo1/MeguvizCAC/releases/download/v0.3.0/meguvizcac-v0.3-loop-2x4-e192-int8.zip"
                  }
                ]
              },
              {
                "tag_name": "v0.2.0",
                "draft": false,
                "assets": [
                  {
                    "name": "meguvizcac-v0.2-int8.zip",
                    "size": 14563981,
                    "digest": "sha256:3619dd0b61104bcc6ef6dfe81d022e0d2c667714c57baf63956c6ca368d61bb6",
                    "browser_download_url": "https://github.com/jichuo1/MeguvizCAC/releases/download/v0.2.0/meguvizcac-v0.2-int8.zip"
                  }
                ]
              }
            ]
        """.trimIndent()

        val ojParsed = CommentClassifierModelCatalog.parseGitHubReleasesJson(CommentModelRepo.OJINJIN_NET, ojJson)
        assertEquals(listOf("ojinjinnet_v1_6_0_pro", "ojinjinnet_v1_6_0_nano", "ojinjinnet_v1_4_0_pro"), ojParsed.map { it.id })
        assertTrue(ojParsed[0].isLatestInRepo)
        assertTrue(ojParsed[1].isLatestInRepo)
        assertFalse(ojParsed[2].isLatestInRepo)

        val cacParsed = CommentClassifierModelCatalog.parseGitHubReleasesJson(CommentModelRepo.MEGUVIZ_CAC, cacJson)
        assertEquals(listOf("meguvizcac_v0_3_0_loop_2x4_e192", "meguvizcac_v0_2_0"), cacParsed.map { it.id })
        assertTrue(cacParsed[0].isLatestInRepo)
        assertFalse(cacParsed[1].isLatestInRepo)

        // Partial remote failure keeps built-in CAC fallback while adopting remote OjinjinNet releases + per-repo bil_models.json profiles.
        val ojProfileJson = """
            {
              "schemaVersion": 1,
              "updatedAt": "2026-11-30",
              "benchmarkNote": "Blind test CPU INT8",
              "models": {
                "ojinjinnet_v1_6_0_pro": {
                  "title": "OjinjinNet v1.6.0 Pro Custom",
                  "shortDescription": "High accuracy tier",
                  "catchRatePct": 96.5,
                  "falsePositivePct": 0.4,
                  "throughputPerSec": 180.0
                },
                "ojinjinnet-nano-int8-v1.6.0.zip": {
                  "shortDescription": "Latency converted monotonically to throughput",
                  "catchRatePct": 91.0,
                  "falsePositivePct": 1.2,
                  "latencyMs": 1.25
                }
              }
            }
        """.trimIndent()
        val partialResult = CommentClassifierReleaseClient.fetchAllReleases(
            cachedCatalog = CommentClassifierModelCatalog.BUILTIN_FALLBACK_MODELS + cacParsed,
            fetcher = { repo ->
                when (repo) {
                    CommentModelRepo.OJINJIN_NET -> ojJson
                    CommentModelRepo.MEGUVIZ_CAC -> error("timeout")
                }
            },
            profileFetcher = { repo ->
                when (repo) {
                    CommentModelRepo.OJINJIN_NET -> ojProfileJson
                    CommentModelRepo.MEGUVIZ_CAC -> null
                }
            }
        )
        assertTrue(partialResult.fromRemote)
        assertEquals(setOf("ojinjinnet"), partialResult.syncedRepoIds)
        assertTrue(partialResult.failedRepos.containsKey(CommentModelRepo.MEGUVIZ_CAC))
        val proWithProfile = partialResult.models.first { it.id == "ojinjinnet_v1_6_0_pro" }
        val nanoWithProfile = partialResult.models.first { it.id == "ojinjinnet_v1_6_0_nano" }
        val cacWithoutProfile = partialResult.models.first { it.id == "meguvizcac_v0_3_0_loop_2x4_e192" }
        assertEquals("OjinjinNet v1.6.0 Pro Custom", proWithProfile.profile?.title)
        assertEquals(96, proWithProfile.profile?.resolvedCatchBar())
        assertEquals(180.0, proWithProfile.profile?.throughputPerSec ?: 0.0, 1e-6)
        assertEquals(800.0, nanoWithProfile.profile?.throughputPerSec ?: 0.0, 1e-6)
        assertTrue(
            "Faster model must have strictly longer speed bar",
            (nanoWithProfile.profile?.resolvedSpeedBar() ?: 0) > (proWithProfile.profile?.resolvedSpeedBar() ?: 0)
        )
        assertTrue(
            "Lower FPR model must have longer safe bar",
            (proWithProfile.profile?.resolvedSafeBar() ?: 0) > (nanoWithProfile.profile?.resolvedSafeBar() ?: 0)
        )
        assertNull("Missing repo bil_models.json must omit profile gracefully", cacWithoutProfile.profile)

        // When a synced repo returns empty releases ("[]"), purge stale cached entries rather than keeping dead links.
        val emptyCacResult = CommentClassifierReleaseClient.fetchAllReleases(
            cachedCatalog = partialResult.models,
            fetcher = { repo ->
                when (repo) {
                    CommentModelRepo.OJINJIN_NET -> ojJson
                    CommentModelRepo.MEGUVIZ_CAC -> "[]"
                }
            },
            profileFetcher = { repo ->
                when (repo) {
                    CommentModelRepo.OJINJIN_NET -> ojProfileJson
                    CommentModelRepo.MEGUVIZ_CAC -> null
                }
            }
        )
        assertTrue(emptyCacResult.fromRemote)
        assertEquals(setOf("ojinjinnet", "meguvizcac"), emptyCacResult.syncedRepoIds)
        assertTrue(emptyCacResult.failedRepos.isEmpty())
        assertTrue(emptyCacResult.models.none { it.repo == CommentModelRepo.MEGUVIZ_CAC })
        assertEquals(listOf("ojinjinnet_v1_6_0_pro", "ojinjinnet_v1_6_0_nano", "ojinjinnet_v1_4_0_pro"), emptyCacResult.models.map { it.id })

        val cacheRoot = tempFolder.newFolder("empty_catalog_readback")
        val catalogStore = CommentClassifierModelStore(cacheRoot)
        catalogStore.saveCachedCatalog(partialResult.models)
        val allWithdrawn = CommentClassifierReleaseClient.fetchAllReleases(
            cachedCatalog = catalogStore.loadCachedCatalog(),
            fetcher = { "[]" },
            profileFetcher = { null }
        )
        assertTrue(allWithdrawn.models.isEmpty())
        catalogStore.saveCachedCatalog(allWithdrawn.models)
        assertTrue(catalogStore.loadCachedCatalog().isEmpty())

        // Once MeguvizCAC publishes releases again, discovery restores them automatically.
        val restoredCacResult = CommentClassifierReleaseClient.fetchAllReleases(
            cachedCatalog = emptyCacResult.models,
            fetcher = { repo ->
                when (repo) {
                    CommentModelRepo.OJINJIN_NET -> ojJson
                    CommentModelRepo.MEGUVIZ_CAC -> cacJson
                }
            },
            profileFetcher = { null }
        )
        assertTrue(restoredCacResult.models.any { it.id == "meguvizcac_v0_3_0_loop_2x4_e192" })
        assertTrue(
            CommentClassifierModelCatalog.isAllowedProfileSourceUrl(
                "https://raw.githubusercontent.com/LiJiaHua1024/OjinjinNet/HEAD/bil_models.json"
            )
        )
        assertFalse(
            CommentClassifierModelCatalog.isAllowedProfileSourceUrl(
                "https://raw.githubusercontent.com/evil/repo/HEAD/bil_models.json"
            )
        )

        val dir = tempFolder.newFolder("dynamic_store")
        val payloads = mapOf(
            ojParsed[0].downloadUrl to ojZipNew,
            ojParsed[1].downloadUrl to ojZipNew,
            ojParsed[2].downloadUrl to ojZipOld
        )
        val store = CommentClassifierModelStore(
            modelsDir = dir,
            openConnection = { url ->
                val data = payloads[url.toString().removePrefix("https://gh-proxy.com/")]
                    ?: error("Unexpected url $url")
                MockRangeConnection(url, data)
            }
        )
        store.saveCachedCatalog(partialResult.models)
        val loadedCatalog = store.loadCachedCatalog()
        assertEquals(partialResult.models.map { it.id }, loadedCatalog.map { it.id })
        assertEquals(
            800.0,
            loadedCatalog.first { it.id == "ojinjinnet_v1_6_0_nano" }.profile?.throughputPerSec ?: 0.0,
            1e-6
        )

        // Download future v1.6.0 Nano + Pro AND historical v1.4.0 Pro simultaneously without overwriting.
        store.downloadOfficialModel(ojParsed[1]) // v1.6.0 Nano
        store.downloadOfficialModel(ojParsed[0]) // v1.6.0 Pro
        store.downloadOfficialModel(ojParsed[2]) // v1.4.0 Pro
        val installed = store.listInstalledRecords().associateBy { it.id }
        assertEquals(
            setOf("ojinjinnet_v1_6_0_pro", "ojinjinnet_v1_6_0_nano", "ojinjinnet_v1_4_0_pro"),
            installed.keys
        )

        // Cascade picks newest installed Nano + Pro; selecting v1.4.0 Pro resolves directly to historical model.
        val cascadeResolved = CommentClassifierModelCatalog.resolveSelectionToInstalled(
            OjinjinEngineMode.CASCADE,
            installed,
            loadedCatalog
        )
        assertTrue(cascadeResolved.isReady)
        assertEquals("ojinjinnet_v1_6_0_nano", cascadeResolved.modelMappings["ojinjin_nano"])
        assertEquals("ojinjinnet_v1_6_0_pro", cascadeResolved.modelMappings["ojinjin_pro"])
        assertEquals(
            cascadeResolved.modelMappings,
            CommentClassifierModelCatalog.resolveSelectionToInstalled(OjinjinEngineMode.CASCADE, installed).modelMappings
        )
        val proOnly = installed.filterKeys { it.endsWith("_pro") }
        assertFalse(CommentClassifierModelCatalog.resolveSelectionToInstalled(
            OjinjinEngineMode.CASCADE, proOnly, emptyList()
        ).isReady)

        val oldDirectResolved = CommentClassifierModelCatalog.resolveSelectionToInstalled(
            OjinjinEngineMode.fromId("ojinjinnet_v1_4_0_pro"),
            installed,
            loadedCatalog
        )
        assertTrue(oldDirectResolved.isReady)
        assertEquals(mapOf("ojinjinnet_v1_4_0_pro" to "ojinjinnet_v1_4_0_pro"), oldDirectResolved.modelMappings)

        // OjinjinNet zip without vocab.txt (only tokenizer.json) must fail fast on import instead of later at prepare time.
        val ojMissingVocabZip = buildZipBytes(
            mapOf(
                "tokenizer.json" to "{}".toByteArray(),
                "model_int8.onnx" to byteArrayOf(1, 2, 3)
            )
        )
        try {
            store.importCustomModelZip(ByteArrayInputStream(ojMissingVocabZip), "bad-ojinjin.zip")
            fail("Expected OjinjinNet zip without vocab.txt to fail inspection")
        } catch (_: Exception) {
            // Expected missing_vocab failure.
        }

        // Keyed listener replaces previous listener under the same key rather than accumulating.
        CommentClassifierProviderBridge.resetForTest()
        var firstCount = 0
        var secondCount = 0
        CommentClassifierProviderBridge.setListener("feature") { firstCount++ }
        CommentClassifierProviderBridge.setListener("feature") { secondCount++ }
        CommentClassifierProviderBridge.install(null)
        assertEquals(0, firstCount)
        assertEquals(1, secondCount)
        CommentClassifierProviderBridge.resetForTest()
    }

    @Test
    fun `mflops hardware-independent bars, device throughput override, local benchmark, and persistence invalidation`() {
        val rawProfileJson = """
            {
              "schemaVersion": 1,
              "benchmarkNote": "OjinjinBench-v3 Hard（端到端）",
              "models": {
                "ojinjinnet_v1_5_0_nano": {
                  "shortDescription": "体积最小速度最快，日常评论区已够用。",
                  "catchRatePct": 90.7,
                  "falsePositivePct": 0.57,
                  "mflops": 12.2
                },
                "ojinjinnet_v1_5_0_lite": {
                  "shortDescription": "单模型主力档。",
                  "catchRatePct": 93.9,
                  "falsePositivePct": 0.66,
                  "mflops": 666.9
                },
                "ojinjinnet_v1_5_0_pro": {
                  "shortDescription": "高难隐蔽水军识别最强。",
                  "catchRatePct": 94.4,
                  "falsePositivePct": 0.41,
                  "gmacs": 2.7934
                }
              }
            }
        """.trimIndent()
        val parsedProfiles = CommentClassifierModelCatalog.parseRepoModelProfilesJson(rawProfileJson)
        val nanoProfile = parsedProfiles.getValue("ojinjinnet_v1_5_0_nano")
        val liteProfile = parsedProfiles.getValue("ojinjinnet_v1_5_0_lite")
        val proProfile = parsedProfiles.getValue("ojinjinnet_v1_5_0_pro")

        assertEquals(12.2, nanoProfile.mflops ?: 0.0, 1e-6)
        assertEquals(666.9, liteProfile.mflops ?: 0.0, 1e-6)
        assertEquals(5586.8, proProfile.mflops ?: 0.0, 1e-3)
        assertTrue(
            "Lower MFLOPs must map monotonically to longer speed bars",
            (nanoProfile.resolvedSpeedBar() ?: 0) > (liteProfile.resolvedSpeedBar() ?: 0) &&
                (liteProfile.resolvedSpeedBar() ?: 0) > (proProfile.resolvedSpeedBar() ?: 0)
        )
        // Device-measured throughput overrides MFLOPs bar monotonically.
        val slowDeviceBar = nanoProfile.resolvedSpeedBar(deviceThroughputPerSec = 50.0) ?: 0
        val fastDeviceBar = proProfile.resolvedSpeedBar(deviceThroughputPerSec = 950.0) ?: 0
        assertTrue(fastDeviceBar > slowDeviceBar)

        // Catalog JSON round-trip preserves mflops without fabrication.
        val merged = CommentClassifierModelCatalog.applyProfiles(
            CommentClassifierModelCatalog.BUILTIN_FALLBACK_MODELS,
            mapOf(CommentModelRepo.OJINJIN_NET to parsedProfiles)
        )
        val dir = tempFolder.newFolder("local_bench_store")
        val store = CommentClassifierModelStore(modelsDir = dir)
        store.saveCachedCatalog(merged)
        val reloadedNano = store.loadCachedCatalog().first { it.id == "ojinjinnet_v1_5_0_nano" }.profile!!
        assertEquals(12.2, reloadedNano.mflops ?: 0.0, 1e-6)

        // Local benchmark runs 2-sample warmup + 20-sample timed pass.
        val calls = ArrayList<Int>()
        var fakeNs = 1_000_000_000L
        val fakeClassifier = object : PluginCommentClassifier {
            override fun availableModes(): Set<String> = setOf("ojinjinnet_v1_5_0_lite")
            override fun predictBatch(texts: List<String>, mode: String): PluginCommentBatchScore {
                calls += texts.size
                if (texts.size == CommentModelLocalBenchmark.BENCHMARK_SAMPLE_COMMENTS.size) {
                    fakeNs += 40_000_000L // 40 ms for 20 comments => 500.0 comments/s, 2.0 ms/comment
                }
                return PluginCommentBatchScore(
                    logits = FloatArray(texts.size) { -1.0f },
                    usedTiers = Array(texts.size) { mode }
                )
            }
        }
        val sha = "a".repeat(64)
        val bench = CommentModelLocalBenchmark.runWithClassifier(
            modelId = "ojinjinnet_v1_5_0_lite",
            sha256 = sha,
            modeId = "ojinjinnet_v1_5_0_lite",
            classifier = fakeClassifier,
            nanoClock = { fakeNs }
        )
        assertEquals(listOf(2, 20), calls)
        assertEquals(40.0, bench.pageLatencyMs, 1e-6)
        assertEquals(2.0, bench.avgLatencyMs, 1e-6)
        assertEquals(500.0, bench.throughputPerSec, 1e-6)

        // Persist, verify sha256 match/mismatch invalidation, and clean up on deleteModel.
        store.saveDeviceBenchmark(bench)
        assertEquals(500.0, store.deviceBenchmarkFor("ojinjinnet_v1_5_0_lite", sha)?.throughputPerSec ?: 0.0, 1e-6)
        assertNull(store.deviceBenchmarkFor("ojinjinnet_v1_5_0_lite", "b".repeat(64)))

        val zipFile = File(dir, "ojinjinnet_v1_5_0_lite.zip")
        zipFile.writeBytes(byteArrayOf(1, 2, 3))
        assertTrue(store.deleteModel("ojinjinnet_v1_5_0_lite"))
        assertNull(store.deviceBenchmarkFor("ojinjinnet_v1_5_0_lite", sha))

        // Verify thin-loader fallback & remote specs contain only objective metadata (no hardcoded prose).
        for (spec in CommentClassifierModelCatalog.BUILTIN_FALLBACK_MODELS) {
            assertNull(spec.profile)
            assertTrue("Objective subtitle must mention repo: ${spec.subtitle}", spec.repo.displayName in spec.subtitle)
            assertFalse("Must not hardcode subjective copy in ${spec.id}", "误杀" in spec.subtitle || "正文语义" in spec.subtitle)
        }
        val cacRemoteJson = """
            [
              {
                "tag_name": "v0.3.0",
                "draft": false,
                "assets": [
                  {
                    "name": "meguvizcac-v0.3-loop-2x4-e192-int8.zip",
                    "size": 9931485,
                    "browser_download_url": "https://github.com/jichuo1/MeguvizCAC/releases/download/v0.3.0/meguvizcac-v0.3-loop-2x4-e192-int8.zip"
                  }
                ]
              }
            ]
        """.trimIndent()
        assertTrue(CommentClassifierModelCatalog.parseGitHubReleasesJson(CommentModelRepo.MEGUVIZ_CAC, cacRemoteJson).isEmpty())
        val withDigest = cacRemoteJson.replace(
            "\"size\": 9931485,",
            "\"size\": 9931485, \"digest\": \"sha256:0c81dd68fa7ead21d3bc16441bbc189d033f9d28655926e0227ce039d1824a97\","
        )
        val cacRemote = CommentClassifierModelCatalog.parseGitHubReleasesJson(CommentModelRepo.MEGUVIZ_CAC, withDigest).single()
        assertEquals("MeguvizCAC v0.3.0 (2x4-e192)", cacRemote.title)
        assertEquals("9.47 MB · MeguvizCAC v0.3.0", cacRemote.subtitle)
    }

    @Test
    fun modeSwitchAcrossDifferentThreadBudgetsOnEightCoreDeviceInvalidatesReadinessAndRebuilds() {
        val signer = createEcdsaKeyPair("provider-threads")
        val registry = TrustedSignerRegistry(listOf(signer.signer))
        val pkgFile = tempFolder.newFile("classifier-threads.bilp")
        val elf64 = TestElf16KbBuilder.buildElf64(16384L)
        writeV2Package(
            target = pkgFile,
            pluginId = OFFICIAL_COMMENT_CLASSIFIER_PLUGIN_ID,
            signer = signer.signer,
            privateKey = signer.privateKey,
            payloadSpecs = listOf(
                "payloads/$CAPABILITY_CLASSIFIER_RUNTIME/classes.dex" to
                    Triple(CAPABILITY_CLASSIFIER_RUNTIME, null to BilpPayloadKind.DEX, byteArrayOf(0x64, 0x65, 0x78, 0x0a, 0x30, 0x33, 0x35, 0x00)),
                "payloads/$CAPABILITY_CLASSIFIER_RUNTIME/arm64-v8a/libonnxruntime.so" to
                    Triple(CAPABILITY_CLASSIFIER_RUNTIME, "arm64-v8a" to BilpPayloadKind.NATIVE_LIB, elf64),
                "payloads/$CAPABILITY_CLASSIFIER_RUNTIME/arm64-v8a/libonnxruntime4j_jni.so" to
                    Triple(CAPABILITY_CLASSIFIER_RUNTIME, "arm64-v8a" to BilpPayloadKind.NATIVE_LIB, elf64)
            )
        )
        val bundle = BilpPackageVerifier.verify(pkgFile, HOST_VERSION, registry)

        val nanoZip = buildZipBytes(
            mapOf("vocab.txt" to "[PAD]\n[UNK]\n".toByteArray(), "model_int8.onnx" to byteArrayOf(1, 2, 3))
        )
        val customZip = buildZipBytes(
            mapOf(
                "manifest.json" to """{"name":"Custom","prelude_file":"prelude.onnx","core_file":"core_step.onnx"}""".toByteArray(),
                "vocab.txt" to "[PAD]\n[UNK]\n".toByteArray(),
                "prelude.onnx" to byteArrayOf(4, 5),
                "core_step.onnx" to byteArrayOf(6, 7)
            )
        )
        val indexJson = JSONObject()
            .put("schemaVersion", 1)
            .put(
                "models",
                JSONArray()
                    .put(
                        JSONObject()
                            .put("id", "ojinjin_nano")
                            .put("sizeBytes", nanoZip.size.toLong())
                            .put("sha256", sha256Hex(nanoZip))
                            .put("displayName", "Ojinjin Nano")
                            .put("formatHint", "ojinjin")
                            .put("repoId", "ojinjinnet")
                            .put("versionTag", "v1.5.0")
                            .put("roleHint", "ojinjin_nano")
                    )
                    .put(
                        JSONObject()
                            .put("id", "custom_local")
                            .put("sizeBytes", customZip.size.toLong())
                            .put("sha256", sha256Hex(customZip))
                            .put("displayName", "Custom Local")
                            .put("formatHint", "cac_v03")
                    )
            )
            .toString()
        val source = object : CommentModelSource {
            override fun fetchModelIndexJson(): String = indexJson
            override fun openModelZip(modelId: String) = when (modelId) {
                "ojinjin_nano" -> java.io.ByteArrayInputStream(nanoZip)
                "custom_local" -> java.io.ByteArrayInputStream(customZip)
                else -> null
            }
        }

        val cacheRoot = tempFolder.newFolder("provider_threads_cache")
        var loaderOpens = 0
        val advertisedModes = setOf(
            OjinjinEngineMode.NANO.id,
            "ojinjin_nano",
            OjinjinEngineMode.CUSTOM_LOCAL.id
        )
        val provider = BilpCommentClassifierPluginProvider(
            bundle = bundle,
            packageFile = pkgFile,
            pluginCacheRoot = cacheRoot,
            enforcePosixPermissions = false,
            availableProcessors = 8,
            intraOpThreads = null,
            modelSourceLookup = { source },
            classifierLoader = { _, _, _ ->
                loaderOpens++
                object : PluginCommentClassifier {
                    override fun availableModes(): Set<String> = advertisedModes
                    override fun predictBatch(texts: List<String>, mode: String): PluginCommentBatchScore =
                        PluginCommentBatchScore(
                            logits = FloatArray(texts.size),
                            usedTiers = Array(texts.size) { mode },
                            escalatedCount = 0
                        )
                }
            }
        )

        assertEquals(4, defaultClassifierThreads(OjinjinEngineMode.NANO, 8))
        assertEquals(2, defaultClassifierThreads(OjinjinEngineMode.CUSTOM_LOCAL, 8))

        assertEquals(
            CommentClassifierProviderState.READY,
            provider.prepareForMode(OjinjinEngineMode.NANO, cacheRoot, "arm64-v8a")
        )
        assertTrue(provider.isReadyFor(OjinjinEngineMode.NANO))
        assertEquals(1, loaderOpens)
        // Switching to a 2-thread mode after 4-thread Ojinjin init must not hit stale fast-path readiness.
        assertFalse(provider.isReadyFor(OjinjinEngineMode.CUSTOM_LOCAL))

        assertEquals(
            CommentClassifierProviderState.READY,
            provider.prepareForMode(OjinjinEngineMode.CUSTOM_LOCAL, cacheRoot, "arm64-v8a")
        )
        assertEquals(2, loaderOpens)
        assertTrue(provider.isReadyFor(OjinjinEngineMode.CUSTOM_LOCAL))
        assertFalse(provider.isReadyFor(OjinjinEngineMode.NANO))
    }

    @Test
    fun `v250 ApexPrism-Zenith catalog discovery, bil_models profile, inspectModelZip, and SPI extension`() {
        val v250Sha = "05e235fd1caf8bfa8f2c86e46fca75badb6c34f4c11a730be030374839a4007d"
        val v250Asset = "meguvizcac-v2.5.0-ApexPrism-Zenith-bootable-v12.zip"
        assertEquals(
            "meguvizcac_v2_5_0_apexprism_zenith_bootable_v12",
            CommentClassifierModelCatalog.deriveModelId(CommentModelRepo.MEGUVIZ_CAC, "v2.5.0", v250Asset)
        )
        assertEquals(
            OfficialCommentModelFamily.MEGUVIZ_CAC_V25,
            CommentClassifierModelCatalog.inferFamily(CommentModelRepo.MEGUVIZ_CAC, "v2.5.0", v250Asset)
        )
        assertEquals(
            OfficialCommentModelFamily.MEGUVIZ_CAC_V25,
            CommentClassifierModelCatalog.inferFamily(CommentModelRepo.MEGUVIZ_CAC, "v2.3.0", "meguvizcac-v2.3.0-prism.zip")
        )
        assertEquals(
            OfficialCommentModelFamily.MEGUVIZ_CAC_V03,
            CommentClassifierModelCatalog.inferFamily(CommentModelRepo.MEGUVIZ_CAC, "v0.3.0", "meguvizcac-v0.3-loop-2x4-e192-int8.zip")
        )
        assertEquals(
            OfficialCommentModelFamily.MEGUVIZ_CAC_V02,
            CommentClassifierModelCatalog.inferFamily(CommentModelRepo.MEGUVIZ_CAC, "v0.2.0", "meguvizcac-v0.2-int8.zip")
        )
        assertFalse(
            "v2.5.0 must not be hardcoded into BUILTIN_FALLBACK_MODELS",
            CommentClassifierModelCatalog.BUILTIN_FALLBACK_MODELS.any {
                it.id == "meguvizcac_v2_5_0_apexprism_zenith_bootable_v12"
            }
        )

        val releasesJson = """
            [
              {
                "tag_name": "v2.5.0",
                "published_at": "2026-12-07T00:00:00Z",
                "draft": false,
                "assets": [
                  {
                    "name": "$v250Asset",
                    "size": 9613550,
                    "digest": "sha256:$v250Sha",
                    "browser_download_url": "https://github.com/jichuo1/MeguvizCAC/releases/download/v2.5.0/$v250Asset"
                  }
                ]
              },
              {
                "tag_name": "v0.3.0",
                "published_at": "2026-10-01T00:00:00Z",
                "draft": false,
                "assets": [
                  {
                    "name": "meguvizcac-v0.3-loop-2x4-e192-int8.zip",
                    "size": 9930000,
                    "digest": "sha256:${"a".repeat(64)}",
                    "browser_download_url": "https://github.com/jichuo1/MeguvizCAC/releases/download/v0.3.0/meguvizcac-v0.3-loop-2x4-e192-int8.zip"
                  }
                ]
              }
            ]
        """.trimIndent()
        val parsed = CommentClassifierModelCatalog.parseGitHubReleasesJson(
            repo = CommentModelRepo.MEGUVIZ_CAC,
            rawJson = releasesJson
        )
        assertEquals(2, parsed.size)
        val v25Spec = parsed.first { it.id == "meguvizcac_v2_5_0_apexprism_zenith_bootable_v12" }
        assertEquals(OfficialCommentModelFamily.MEGUVIZ_CAC_V25, v25Spec.family)
        assertTrue(v25Spec.isLatestInRepo)
        assertEquals(v250Sha, v25Spec.sha256)

        val bilModelsJson = """
            {
              "schemaVersion": 1,
              "benchmarkNote": "CACBench v1.0（ONNX 端到端，Core @1% FPR）",
              "updatedAt": "2026-12-07",
              "models": {
                "meguvizcac_v2_5_0_apexprism_zenith_bootable_v12": {
                  "title": "MeguvizCAC v2.5.0 ApexPrism-Zenith",
                  "shortDescription": "2.x 世代终极封版",
                  "catchRatePct": 89.3,
                  "falsePositivePct": 0.98,
                  "mflops": 1370.6,
                  "latencyMs": 4.24
                }
              }
            }
        """.trimIndent()
        val profiles = CommentClassifierModelCatalog.parseRepoModelProfilesJson(bilModelsJson)
        val withProfiles = CommentClassifierModelCatalog.applyProfiles(
            parsed,
            mapOf(CommentModelRepo.MEGUVIZ_CAC to profiles)
        )
        val v25Profiled = withProfiles.first { it.id == "meguvizcac_v2_5_0_apexprism_zenith_bootable_v12" }
        assertEquals("MeguvizCAC v2.5.0 ApexPrism-Zenith", v25Profiled.profile?.title)
        assertEquals(89.3, v25Profiled.profile?.catchRatePct ?: 0.0, 1e-6)

        // inspectModelZip recognizes full 8-file and minimal 5-file cac_v25 bundles
        val fullV25Zip = tempFolder.newFile("cac_v25_full.zip").apply {
            writeBytes(
                buildZipBytes(
                    mapOf(
                        "bundle_v12_prism_hybrid.mgvz" to byteArrayOf(1, 2, 3),
                        "v230_r0_fp32.skel.onnx" to byteArrayOf(4),
                        "v230_deep_fp32.skel.onnx" to byteArrayOf(5),
                        "bili_zero_unk_wp_v210.json" to "{}".toByteArray(),
                        "charlm_v180.bin" to byteArrayOf(6),
                        "manifest.json" to """{"version":"v2.5.0-ApexPrism-Zenith"}""".toByteArray(),
                        "v212_meta_v22_fusion.onnx" to byteArrayOf(7),
                        "meta_v22_fusion_head_v212.json" to "{}".toByteArray()
                    )
                )
            )
        }
        assertEquals("cac_v25", CommentClassifierModelStore.inspectModelZip(fullV25Zip))

        val minimalV25Zip = tempFolder.newFile("cac_v25_min.zip").apply {
            writeBytes(
                buildZipBytes(
                    mapOf(
                        "bundle_v12_prism_hybrid.mgvz" to byteArrayOf(1, 2, 3),
                        "v230_r0_fp32.skel.onnx" to byteArrayOf(4),
                        "v230_deep_fp32.skel.onnx" to byteArrayOf(5),
                        "bili_zero_unk_wp_v210.json" to "{}".toByteArray(),
                        "manifest.json" to """{"version":"v2.5.0"}""".toByteArray()
                    )
                )
            )
        }
        assertEquals("cac_v25", CommentClassifierModelStore.inspectModelZip(minimalV25Zip))

        // Forward-compatible v3.x MGVZ12 naming and bare single-ONNX custom local zips.
        val futureV30Zip = tempFolder.newFile("cac_v30_future.zip").apply {
            writeBytes(
                buildZipBytes(
                    mapOf(
                        "bundle_v30_prism.mgvz" to byteArrayOf(1, 2, 3),
                        "v300_r0_fp32.skel.onnx" to byteArrayOf(4),
                        "v300_deep_fp32.skel.onnx" to byteArrayOf(5),
                        "tokenizer.json" to "{}".toByteArray(),
                        "manifest.json" to """{"version":"v3.0.0"}""".toByteArray()
                    )
                )
            )
        }
        assertEquals("cac_v25", CommentClassifierModelStore.inspectModelZip(futureV30Zip))

        val bareOnnxZip = tempFolder.newFile("bare_custom.zip").apply {
            writeBytes(
                buildZipBytes(
                    mapOf(
                        "custom_classifier.onnx" to byteArrayOf(1, 2, 3),
                        "vocab.txt" to "[PAD]\n[UNK]\n".toByteArray()
                    )
                )
            )
        }
        assertEquals("cac_v02", CommentClassifierModelStore.inspectModelZip(bareOnnxZip))

        // SPI extension backward compatibility: legacy 4-arg score + default predictPageBatch fallback
        val legacyScore = PluginCommentBatchScore(
            logits = floatArrayOf(1.2f),
            usedTiers = arrayOf("cac_v03"),
            escalatedCount = 1,
            calibratedProbs = floatArrayOf(0.8f)
        )
        assertNull(legacyScore.promoProbs)
        val promoScore = PluginCommentBatchScore(
            logits = floatArrayOf(1.2f),
            usedTiers = arrayOf("cac_v25"),
            escalatedCount = 1,
            calibratedProbs = floatArrayOf(0.8f),
            promoProbs = floatArrayOf(0.95f)
        )
        assertEquals(0.95f, promoScore.promoProbs!![0], 1e-6f)

        val legacyClassifier = object : PluginCommentClassifier {
            override fun availableModes(): Set<String> = setOf("cac_v03")
            override fun predictBatch(texts: List<String>, mode: String): PluginCommentBatchScore =
                PluginCommentBatchScore(FloatArray(texts.size) { 0.5f }, Array(texts.size) { mode })
        }
        val pageFallback = legacyClassifier.predictPageBatch(
            listOf(com.bilab.plugin.api.spi.PluginCommentPageItem(text = "hello", isTop = true)),
            "cac_v03"
        )
        assertEquals(1, pageFallback.logits.size)
        assertEquals(0.5f, pageFallback.logits[0], 1e-6f)
    }

    @Test
    fun `coordinator trims cache keys and logs deduplicated class-only predict failures`() {
        val (signer, privateKey) = createEcdsaKeyPair("predict-fail-key")
        val registry = TrustedSignerRegistry(listOf(signer))
        val minimalDex = ByteArray(128) { idx -> if (idx < 4) "dex\n"[idx].code.toByte() else idx.toByte() }
        val arm64Elf = TestElf16KbBuilder.buildElf64(16384L)
        val pkgFile = tempFolder.newFile("classifier-fail-diag.bilp")
        writeV2Package(
            pkgFile,
            OFFICIAL_COMMENT_CLASSIFIER_PLUGIN_ID,
            signer,
            privateKey,
            listOf(
                "payloads/$CAPABILITY_CLASSIFIER_RUNTIME/comment_classifier.dex" to Triple(
                    CAPABILITY_CLASSIFIER_RUNTIME, null to BilpPayloadKind.DEX, minimalDex
                ),
                "payloads/$CAPABILITY_CLASSIFIER_RUNTIME/arm64-v8a/libonnxruntime.so" to Triple(
                    CAPABILITY_CLASSIFIER_RUNTIME, "arm64-v8a" to BilpPayloadKind.NATIVE_LIB, arm64Elf
                ),
                "payloads/$CAPABILITY_CLASSIFIER_RUNTIME/arm64-v8a/libonnxruntime4j_jni.so" to Triple(
                    CAPABILITY_CLASSIFIER_RUNTIME, "arm64-v8a" to BilpPayloadKind.NATIVE_LIB, arm64Elf
                )
            )
        )
        val bundle = BilpPackageVerifier.verify(pkgFile, HOST_VERSION, registry)
        val modelStore = CommentClassifierModelStore(tempFolder.newFolder("diag_store"))
        modelStore.importCustomModelZip(
            ByteArrayInputStream(
                buildZipBytes(
                    mapOf(
                        "manifest.json" to """{"name":"MeguvizCAC","prelude_file":"prelude.onnx","core_file":"core_step.onnx"}""".toByteArray(),
                        "vocab.txt" to "[PAD]\n[UNK]\n".toByteArray(),
                        "prelude.onnx" to byteArrayOf(1),
                        "core_step.onnx" to byteArrayOf(2)
                    )
                )
            ),
            "diag.zip"
        )
        val source = object : CommentModelSource {
            override fun fetchModelIndexJson(): String = modelStore.exportIndexJson()
            override fun openModelZip(modelId: String): InputStream? = modelStore.installedModelFile(modelId)?.inputStream()
        }
        var shouldFail = true
        val cacheRoot = tempFolder.newFolder("diag_cache")
        val provider = BilpCommentClassifierPluginProvider(
            bundle = bundle,
            packageFile = pkgFile,
            pluginCacheRoot = cacheRoot,
            enforcePosixPermissions = false,
            modelSourceLookup = { source },
            classifierLoader = { _, _, dirs ->
                object : PluginCommentClassifier {
                    override fun availableModes(): Set<String> = dirs.keys
                    override fun predictBatch(texts: List<String>, mode: String): PluginCommentBatchScore {
                        if (shouldFail) {
                            throw ExceptionInInitializerError(
                                IllegalArgumentException("secret comment payload must never leak")
                            )
                        }
                        return PluginCommentBatchScore(
                            logits = FloatArray(texts.size) { 2.5f },
                            usedTiers = Array(texts.size) { mode },
                            escalatedCount = 0,
                            calibratedProbs = FloatArray(texts.size) { 0.92f }
                        )
                    }
                }
            }
        )
        val directExecutor = object : AbstractExecutorService() {
            override fun shutdown() = Unit
            override fun shutdownNow(): List<Runnable> = emptyList()
            override fun isShutdown(): Boolean = false
            override fun isTerminated(): Boolean = false
            override fun awaitTermination(timeout: Long, unit: TimeUnit): Boolean = true
            override fun execute(command: Runnable) = command.run()
        }
        val coordinator = CommentClassifierRuntimeCoordinator(
            providerLookup = { provider },
            abiResolver = { "arm64-v8a" },
            backgroundExecutor = directExecutor
        )
        val logs = mutableListOf<Pair<String, String>>()
        val logSink: (String, String) -> Unit = { tag, msg -> logs += tag to msg }

        coordinator.prewarmBatch(listOf("第一条评论"), OjinjinEngineMode.CUSTOM_LOCAL, cacheRoot, log = logSink)
        coordinator.prewarmBatch(listOf("第二条评论"), OjinjinEngineMode.CUSTOM_LOCAL, cacheRoot, log = logSink)

        assertEquals(
            "ExceptionInInitializerError:IllegalArgumentException",
            provider.lastPredictFailureCause()
        )
        val failureLogs = logs.filter { it.first == "comment_classifier.predict_failed" }
        assertEquals("Identical failures must be deduplicated", 1, failureLogs.size)
        assertTrue(failureLogs.single().second.contains("cause=ExceptionInInitializerError:IllegalArgumentException"))
        assertFalse(failureLogs.single().second.contains("secret comment"))
        assertFalse(coordinator.ruleSuppressed(OjinjinEngineMode.CUSTOM_LOCAL))

        // Recovery clears lastPredictFailureCause and normalizes cache keys with trim().
        shouldFail = false
        coordinator.prewarmBatch(listOf("  带空白的评论 \n"), OjinjinEngineMode.CUSTOM_LOCAL, cacheRoot, log = logSink)
        assertNull(provider.lastPredictFailureCause())
        assertTrue(coordinator.ruleSuppressed(OjinjinEngineMode.CUSTOM_LOCAL))
        assertEquals(
            OjinjinNeuralScore(2.5f, "custom_local", 0.92f),
            coordinator.lookupCached("带空白的评论", OjinjinEngineMode.CUSTOM_LOCAL)?.score
        )
        assertEquals(
            OjinjinNeuralScore(2.5f, "custom_local", 0.92f),
            coordinator.lookupCached("  带空白的评论  ", OjinjinEngineMode.CUSTOM_LOCAL)?.score
        )
    }

    @Test
    fun `validator enforces paired 1_32_0 and 1_31_0 ort digests without mixing`() {
        val (signer, privateKey) = createEcdsaKeyPair("classifier-pinned-test-key")
        val registry = TrustedSignerRegistry(listOf(signer))
        val minimalDex = ByteArray(128) { idx -> if (idx < 4) "dex\n"[idx].code.toByte() else idx.toByte() }
        val arm64Elf = TestElf16KbBuilder.buildElf64(16384L)
        val pkgFile = tempFolder.newFile("classifier-pinned.bilp")
        writeV2Package(
            pkgFile,
            OFFICIAL_COMMENT_CLASSIFIER_PLUGIN_ID,
            signer,
            privateKey,
            listOf(
                "payloads/$CAPABILITY_CLASSIFIER_RUNTIME/comment_classifier.dex" to Triple(
                    CAPABILITY_CLASSIFIER_RUNTIME,
                    null to BilpPayloadKind.DEX,
                    minimalDex
                ),
                "payloads/$CAPABILITY_CLASSIFIER_RUNTIME/arm64-v8a/libonnxruntime.so" to Triple(
                    CAPABILITY_CLASSIFIER_RUNTIME,
                    "arm64-v8a" to BilpPayloadKind.NATIVE_LIB,
                    arm64Elf
                ),
                "payloads/$CAPABILITY_CLASSIFIER_RUNTIME/arm64-v8a/libonnxruntime4j_jni.so" to Triple(
                    CAPABILITY_CLASSIFIER_RUNTIME,
                    "arm64-v8a" to BilpPayloadKind.NATIVE_LIB,
                    arm64Elf
                )
            )
        )
        val baseBundle = BilpPackageVerifier.verify(pkgFile, HOST_VERSION, registry)
        val dexEntry = baseBundle.payloadIndex!!.entries.first { it.kind == BilpPayloadKind.DEX }

        fun bundleWithNative(abi: String, ortSize: Long, ortSha: String, jniSize: Long, jniSha: String) =
            baseBundle.copy(
                payloadIndex = BilpPayloadIndex(
                    formatVersion = 2,
                    entries = listOf(
                        dexEntry,
                        BilpPayloadEntry("payloads/$CAPABILITY_CLASSIFIER_RUNTIME/$abi/libonnxruntime.so", CAPABILITY_CLASSIFIER_RUNTIME, abi, BilpPayloadKind.NATIVE_LIB, ortSize, ortSha),
                        BilpPayloadEntry("payloads/$CAPABILITY_CLASSIFIER_RUNTIME/$abi/libonnxruntime4j_jni.so", CAPABILITY_CLASSIFIER_RUNTIME, abi, BilpPayloadKind.NATIVE_LIB, jniSize, jniSha)
                    )
                )
            )

        // 1.32.0 pair passes
        val v132 = bundleWithNative(
            "arm64-v8a",
            36307784L, "cdb41e8b7d0e3cb5e000c705e9904979c3b11de6e4614d2e4398e04ae8dcb1bb",
            122192L, "9fcb6da1a9f6e76949a3a4e5902010d67c3db359b6b3e319b7c3b92c5db2e86e"
        )
        assertTrue(CommentClassifierAtomicValidator.validateBundle(v132, "arm64-v8a", enforcePinnedOrtSpec = true).valid)

        // 1.31.0 pair passes for transition compatibility
        val v131 = bundleWithNative(
            "armeabi-v7a",
            24182012L, "2a63f9a56b211511209dbf4b5bc143f18d0b365977dd7a0afd57d95c85479af6",
            89900L, "6cc9816ea72fa290c6b13627412efad178eca031421ac9c367ebf4523b971b3d"
        )
        assertTrue(CommentClassifierAtomicValidator.validateBundle(v131, "armeabi-v7a", enforcePinnedOrtSpec = true).valid)

        // Mixed 1.32.0 + 1.31.0 rejected
        val mixed = bundleWithNative(
            "arm64-v8a",
            36307784L, "cdb41e8b7d0e3cb5e000c705e9904979c3b11de6e4614d2e4398e04ae8dcb1bb",
            122576L, "5f2f1a99fd9f65fd6271eed825632f4ae5ada95f5cc13d66605888ccb80cdc29"
        )
        assertEquals(
            CommentClassifierProviderState.HASH_MISMATCH,
            CommentClassifierAtomicValidator.validateBundle(mixed, "arm64-v8a", enforcePinnedOrtSpec = true).state
        )

        // Tampered digest rejected
        val tampered = bundleWithNative(
            "arm64-v8a",
            36307784L, "f".repeat(64),
            122192L, "9fcb6da1a9f6e76949a3a4e5902010d67c3db359b6b3e319b7c3b92c5db2e86e"
        )
        assertEquals(
            CommentClassifierProviderState.HASH_MISMATCH,
            CommentClassifierAtomicValidator.validateBundle(tampered, "arm64-v8a", enforcePinnedOrtSpec = true).state
        )
    }

    @Test
    fun `coordinator routes meguvizcac v3 through predictPageBatch with cohort peers, title upgrade, and cross-video isolation`() {
        val v320Mode = OjinjinEngineMode.fromId("meguvizcac_v3_2_0_aegisprism_zenith_crown_bootable_v12")
        val pageCalls = mutableListOf<List<PluginCommentPageItem>>()
        val textCalls = mutableListOf<List<String>>()
        val provider = object : CommentClassifierPluginProvider {
            override var state: CommentClassifierProviderState = CommentClassifierProviderState.READY
            override fun isReadyFor(mode: OjinjinEngineMode): Boolean = true
            override fun prepareForMode(
                mode: OjinjinEngineMode,
                hostCodeCache: File,
                runtimeAbi: String?,
                log: (String, String) -> Unit
            ): CommentClassifierProviderState = CommentClassifierProviderState.READY

            override fun predictBatch(texts: List<String>, mode: OjinjinEngineMode): PluginCommentBatchScore {
                textCalls += texts
                return PluginCommentBatchScore(
                    logits = FloatArray(texts.size) { 0.5f },
                    usedTiers = Array(texts.size) { mode.id },
                    escalatedCount = texts.size,
                    calibratedProbs = FloatArray(texts.size) { 0.25f }
                )
            }

            override fun predictPageBatch(
                items: List<PluginCommentPageItem>,
                mode: OjinjinEngineMode
            ): PluginCommentBatchScore {
                pageCalls += items
                val probs = FloatArray(items.size) { idx ->
                    val item = items[idx]
                    when {
                        item.crossVideoExactDupCount >= 2 -> 0.88f
                        item.videoTitle?.contains("5060ti") == true && item.text.contains("5060ti") -> 0.52f
                        else -> 0.497f
                    }
                }
                return PluginCommentBatchScore(
                    logits = FloatArray(items.size) { 4.07f },
                    usedTiers = Array(items.size) { mode.id },
                    escalatedCount = items.size,
                    calibratedProbs = probs
                )
            }

            override fun fusionWeights(tier: String): OjinjinFusionWeights? = null
            override fun releaseIfIdle(): Boolean = true
        }
        val directExecutor = object : AbstractExecutorService() {
            override fun shutdown() = Unit
            override fun shutdownNow(): List<Runnable> = emptyList()
            override fun isShutdown(): Boolean = false
            override fun isTerminated(): Boolean = false
            override fun awaitTermination(timeout: Long, unit: TimeUnit): Boolean = true
            override fun execute(command: Runnable) = command.run()
        }
        val coordinator = CommentClassifierRuntimeCoordinator(
            providerLookup = { provider },
            abiResolver = { "arm64-v8a" },
            backgroundExecutor = directExecutor
        )
        val cacheRoot = tempFolder.newFolder("page_fusion_cache")
        val logs = mutableListOf<Pair<String, String>>()
        val targetText = "给矿老板组 20 多张卡，这手艺是真硬。5060ti 16G 版确实值得等，8G 位宽卡在高分辨率下早晚得掉帧。"

        // 1. MainList arrives BEFORE View/View (videoTitle == null): scores without title.
        coordinator.prewarmPageBatch(
            items = listOf(
                PluginCommentPageItem("主楼一", 1795673820L, true, 3, null, "1:100"),
                PluginCommentPageItem("主楼二", 1795673880L, true, 0, null, "1:100"),
                PluginCommentPageItem("主楼三", 1795673940L, true, 1, null, "1:100"),
                PluginCommentPageItem(targetText, 1795674000L, false, 0, null, "1:100")
            ),
            mode = v320Mode,
            hostCodeCache = cacheRoot,
            log = { tag, msg -> logs += tag to msg }
        )
        assertEquals(1, pageCalls.size)
        assertTrue(textCalls.isEmpty())
        assertEquals(0.497f, coordinator.lookupCached(targetText, v320Mode, "1:100")!!.score.calibratedProb!!, 1e-5f)
        // Video-scoped cache must NOT leak into another video.
        assertNull(coordinator.lookupCached(targetText, v320Mode, "1:200"))

        // 2. DetailList arrives AFTER View/View (videoTitle present) with only 2 items:
        //    must upgrade cached score with title AND pull unbiased MainList peers without duplicating targetText!
        coordinator.prewarmPageBatch(
            items = listOf(
                PluginCommentPageItem("是不是手贱刷了16G的vbios呢", 1795673900L, false, 0, "修一张5060ti 16G显卡", "1:100"),
                PluginCommentPageItem(targetText, 1795674000L, false, 0, "修一张5060ti 16G显卡", "1:100")
            ),
            mode = v320Mode,
            hostCodeCache = cacheRoot,
            log = { tag, msg -> logs += tag to msg }
        )
        assertEquals(2, pageCalls.size)
        val detailBatch = pageCalls[1]
        assertEquals("DetailList targets + 3 unique MainList peers", 5, detailBatch.size)
        assertEquals("Target must not be duplicated into its own LOO cohort", 1, detailBatch.count { it.text == targetText })
        assertTrue("Peers should be backfilled with newly arrived video title", detailBatch.all { it.videoTitle == "修一张5060ti 16G显卡" })
        assertEquals(0.52f, coordinator.lookupCached(targetText, v320Mode, "1:100")!!.score.calibratedProb!!, 1e-5f)
        assertTrue(logs.any { it.first == "comment_classifier.page_fusion_titled" && "title=5" in it.second })

        // 3. Same comment seen on a second distinct video triggers crossVideoExactDupCount >= 2.
        coordinator.prewarmPageBatch(
            items = listOf(
                PluginCommentPageItem(targetText, 1795675000L, true, 0, "另一个视频", "1:200")
            ),
            mode = v320Mode,
            hostCodeCache = cacheRoot
        )
        assertEquals(3, pageCalls.size)
        assertEquals(2, pageCalls[2].single().crossVideoExactDupCount)
        assertEquals(0.88f, coordinator.lookupCached(targetText, v320Mode, "1:200")!!.score.calibratedProb!!, 1e-5f)
        assertEquals("Video 1:100 score remains isolated", 0.52f, coordinator.lookupCached(targetText, v320Mode, "1:100")!!.score.calibratedProb!!, 1e-5f)

        // 4. Non-CAC OjinjinNet mode stays on lightweight text-only predictBatch without peer expansion.
        coordinator.prewarmPageBatch(
            items = listOf(
                PluginCommentPageItem("普通测试评论", 1795675000L, true, 0, "标题", "1:300")
            ),
            mode = OjinjinEngineMode.NANO,
            hostCodeCache = cacheRoot
        )
        assertEquals(1, textCalls.size)
        assertEquals(listOf("普通测试评论"), textCalls.single())

        // 5. Rapid non-awaited scroll prefetches coalesce into a single worker execution instead of piling up duplicates.
        val deferredQueue = ArrayDeque<Runnable>()
        val deferredExecutor = object : AbstractExecutorService() {
            override fun shutdown() = Unit
            override fun shutdownNow(): List<Runnable> = emptyList()
            override fun isShutdown(): Boolean = false
            override fun isTerminated(): Boolean = false
            override fun awaitTermination(timeout: Long, unit: TimeUnit): Boolean = true
            override fun execute(command: Runnable) {
                deferredQueue.addLast(command)
            }
        }
        val coalescedCalls = mutableListOf<List<PluginCommentPageItem>>()
        val coalescingProvider = object : CommentClassifierPluginProvider by provider {
            override fun predictPageBatch(
                items: List<PluginCommentPageItem>,
                mode: OjinjinEngineMode
            ): PluginCommentBatchScore {
                coalescedCalls += items
                return provider.predictPageBatch(items, mode)
            }
        }
        val coalescingCoord = CommentClassifierRuntimeCoordinator(
            providerLookup = { coalescingProvider },
            abiResolver = { "arm64-v8a" },
            backgroundExecutor = deferredExecutor
        )
        coalescingCoord.prewarmPageBatch(
            listOf(PluginCommentPageItem("滚动评论甲", 1795676000L, true, 0, "标题A", "1:400")),
            v320Mode,
            cacheRoot
        )
        coalescingCoord.prewarmPageBatch(
            listOf(PluginCommentPageItem("滚动评论乙", 1795676060L, true, 0, "标题A", "1:400")),
            v320Mode,
            cacheRoot
        )
        while (deferredQueue.isNotEmpty()) {
            deferredQueue.removeFirst().run()
        }
        assertEquals("Coalesced prefetches should execute once with latest batch", 1, coalescedCalls.size)
        assertTrue(coalescedCalls.single().any { it.text == "滚动评论乙" })
    }

    @Test
    fun `family capability routing resolves page fusion across model generations and artifact layouts`() {
        val futureV4Mode = OjinjinEngineMode.fromId("meguvizcac_v4_0_0_next")
        assertTrue(CommentPageContextTracker.isCacV25PlusId("meguvizcac_v2_5_0_aegisprism"))
        assertTrue(CommentPageContextTracker.isCacV25PlusId("meguvizcac_v3_2_0_aegisprism_zenith_crown_bootable_v12"))
        assertTrue(CommentPageContextTracker.isCacV25PlusId(futureV4Mode.id))
        assertTrue(CommentPageContextTracker.isCacV25PlusId("cac_v25"))
        assertTrue(CommentPageContextTracker.isCacV25PlusId("cac_v30"))
        assertFalse(CommentPageContextTracker.isCacV25PlusId("meguvizcac_v0_3_0_loop_2x4_e192"))
        assertFalse(CommentPageContextTracker.isCacV25PlusId("meguvizcac_v1_0_0"))
        assertFalse(CommentPageContextTracker.isCacV25PlusId("cac_v03"))
        assertFalse(CommentPageContextTracker.isCacV25PlusId("ojinjin_pro"))

        assertTrue(CommentPageContextTracker.isCacV25PlusTier("custom_local:cac_v25"))
        assertTrue(CommentPageContextTracker.isCacV25PlusTier("custom_local:cac_v30"))
        assertTrue(CommentPageContextTracker.isCacV25PlusTier(futureV4Mode.id))
        assertFalse(CommentPageContextTracker.isCacV25PlusTier("custom_local:ojinjin"))
        assertFalse(CommentPageContextTracker.isCacV25PlusTier("custom_local:cac_v03"))

        assertEquals(4, defaultClassifierThreads(futureV4Mode, availableProcessors = 8))
        assertEquals(2, defaultClassifierThreads(OjinjinEngineMode.fromId("meguvizcac_v0_3_0_loop_2x4_e192"), availableProcessors = 8))

        val standardPlan = FishScorePolicy.Config(enabled = true, sensitivityId = "standard").plan()!!
        val v4Verdict = FishScorePolicy.score(
            plan = standardPlan,
            name = "测试",
            level = 2,
            message = "测试评论",
            neural = OjinjinNeuralScore(4.0f, "custom_local:cac_v30", 0.51f)
        )
        val ojinjinVerdict = FishScorePolicy.score(
            plan = standardPlan,
            name = "测试",
            level = 2,
            message = "测试评论",
            neural = OjinjinNeuralScore(4.0f, "custom_local:ojinjin", 0.51f)
        )
        assertEquals(60, v4Verdict)
        assertEquals(51, ojinjinVerdict)

        val (signer, privateKey) = createEcdsaKeyPair("family-cap-key")
        val registry = TrustedSignerRegistry(listOf(signer))
        val minimalDex = ByteArray(128) { idx -> if (idx < 4) "dex\n"[idx].code.toByte() else idx.toByte() }
        val arm64Elf = TestElf16KbBuilder.buildElf64(16384L)
        val pkgFile = tempFolder.newFile("family-cap.bilp")
        writeV2Package(
            pkgFile,
            OFFICIAL_COMMENT_CLASSIFIER_PLUGIN_ID,
            signer,
            privateKey,
            listOf(
                "payloads/$CAPABILITY_CLASSIFIER_RUNTIME/comment_classifier.dex" to Triple(
                    CAPABILITY_CLASSIFIER_RUNTIME, null to BilpPayloadKind.DEX, minimalDex
                ),
                "payloads/$CAPABILITY_CLASSIFIER_RUNTIME/arm64-v8a/libonnxruntime.so" to Triple(
                    CAPABILITY_CLASSIFIER_RUNTIME, "arm64-v8a" to BilpPayloadKind.NATIVE_LIB, arm64Elf
                ),
                "payloads/$CAPABILITY_CLASSIFIER_RUNTIME/arm64-v8a/libonnxruntime4j_jni.so" to Triple(
                    CAPABILITY_CLASSIFIER_RUNTIME, "arm64-v8a" to BilpPayloadKind.NATIVE_LIB, arm64Elf
                )
            )
        )
        val bundle = BilpPackageVerifier.verify(pkgFile, HOST_VERSION, registry)

        fun prepareCustomAndCheckFusion(zipEntries: Map<String, ByteArray>, tag: String): Boolean {
            val storeDir = tempFolder.newFolder("family_store_$tag")
            val store = CommentClassifierModelStore(storeDir)
            store.importCustomModelZip(ByteArrayInputStream(buildZipBytes(zipEntries)), "$tag.zip")
            val source = object : CommentModelSource {
                override fun fetchModelIndexJson(): String? = store.exportIndexJson()
                override fun openModelZip(modelId: String): InputStream? =
                    store.installedModelFile(modelId)?.inputStream()
            }
            val provider = BilpCommentClassifierPluginProvider(
                bundle = bundle,
                packageFile = pkgFile,
                pluginCacheRoot = tempFolder.newFolder("family_cache_$tag"),
                enforcePosixPermissions = false,
                modelSourceLookup = { source },
                classifierLoader = { _, _, dirs ->
                    object : PluginCommentClassifier {
                        override fun availableModes(): Set<String> = dirs.keys
                        override fun predictBatch(texts: List<String>, mode: String) = PluginCommentBatchScore(
                            logits = FloatArray(texts.size),
                            usedTiers = Array(texts.size) { mode },
                            escalatedCount = 0
                        )
                    }
                }
            )
            assertEquals(
                CommentClassifierProviderState.READY,
                provider.prepareForMode(OjinjinEngineMode.CUSTOM_LOCAL, tempFolder.newFolder("hc_$tag"), "arm64-v8a")
            )
            return provider.supportsPageContext(OjinjinEngineMode.CUSTOM_LOCAL)
        }

        val plainOjinjinFusion = prepareCustomAndCheckFusion(
            mapOf(
                "vocab.txt" to "[PAD]\n[UNK]\n".toByteArray(),
                "model_int8.onnx" to byteArrayOf(1, 2, 3)
            ),
            tag = "ojinjin"
        )
        assertFalse("Plain OjinjinNet custom zip must not report page-fusion capability", plainOjinjinFusion)

        val futureMetaFusion = prepareCustomAndCheckFusion(
            mapOf(
                "manifest.json" to """{"name":"FutureCAC"}""".toByteArray(),
                "vocab.txt" to "[PAD]\n[UNK]\n".toByteArray(),
                "v240_backbone.onnx" to byteArrayOf(4, 5, 6),
                "v240_meta_v25_fusion.onnx" to byteArrayOf(7, 8, 9)
            ),
            tag = "future_meta_onnx"
        )
        assertTrue("Future meta-fusion ONNX layout must report page-fusion capability", futureMetaFusion)

        val futureMgvzFusion = prepareCustomAndCheckFusion(
            mapOf(
                "manifest.json" to """{"name":"FutureMGVZ"}""".toByteArray(),
                "tokenizer.json" to """{}""".toByteArray(),
                "v240_r0.skel.onnx" to byteArrayOf(1),
                "v240_deep.skel.onnx" to byteArrayOf(2),
                "bundle_v13_future.mgvz" to byteArrayOf(3, 4)
            ),
            tag = "future_mgvz"
        )
        assertTrue("Future MGVZ bundle layout must report page-fusion capability", futureMgvzFusion)
    }

    private companion object {
        const val HOST_VERSION = 9_210_000L
    }
}

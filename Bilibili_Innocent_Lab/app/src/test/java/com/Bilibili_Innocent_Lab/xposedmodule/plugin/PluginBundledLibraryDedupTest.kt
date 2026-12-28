// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.Bilibili_Innocent_Lab.xposedmodule.plugin

import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.audio.AudioOrtAtomicValidator
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.audio.AudioOrtProviderState
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.audio.AudioSpeechModel
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.audio.BilpAudioOrtPluginProvider
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.audio.CAPABILITY_AUDIO_ORT
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.audio.OFFICIAL_AUDIO_ORT_PLUGIN_ID
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.comment.BilpCommentClassifierPluginProvider
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.comment.CAPABILITY_CLASSIFIER_RUNTIME
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.comment.CommentClassifierProviderState
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.comment.CommentModelSource
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.comment.OFFICIAL_COMMENT_CLASSIFIER_PLUGIN_ID
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.OjinjinEngineMode
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.container.BilpPackageVerifier
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.container.BilpPayloadEntry
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.container.BilpPayloadIndex
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.container.BilpPayloadIndexCodec
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.container.BilpPayloadKind
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.container.PluginRepository
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.container.PluginSignatureVerifier
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.container.TrustedSigner
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.container.TrustedSignerRegistry
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.sandbox.BundledLibraryGroupStatus
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.sandbox.DexStringInspector
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.sandbox.MaterializeResult
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.sandbox.MaterializeStatus
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.sandbox.NativeLibrarySource
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.sandbox.PluginApiBridgeClassLoader
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.sandbox.PluginBundledLibraryDetector
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.sandbox.SharedNativeLibraryStore
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.sandbox.SharedPluginRuntimeRegistry
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.sandbox.SharedRuntimeFamilyRegistry
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.sandbox.TierCPluginRuntime
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.state.PluginInstallPreviewCoordinator
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.state.PluginInstallUserDecision
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.state.PluginTrustOrigin
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.store.CommentClassifierModelStore
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.KavaMemberLookup
import com.bilab.plugin.api.model.PluginApiVersion
import com.bilab.plugin.api.model.PluginCapabilityAccessMode
import com.bilab.plugin.api.model.PluginPermission
import com.bilab.plugin.api.model.PluginProcessScope
import com.bilab.plugin.api.model.PluginTier
import com.bilab.plugin.api.spi.PluginCommentBatchScore
import com.bilab.plugin.api.spi.PluginCommentClassifier
import com.bilab.testfixtures.TestElf16KbBuilder
import com.bilab.testfixtures.TestZipBuilder
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.File
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.spec.ECGenParameterSpec
import java.util.Base64
import java.util.Locale

class PluginBundledLibraryDedupTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @After
    fun tearDown() {
        SharedPluginRuntimeRegistry.resetForTest()
        SharedNativeLibraryStore.resetForTest()
        KavaMemberLookup.resetForTests()
    }

    @Test
    fun detectorIdentifiesCrossPluginSharedLibrariesConflictsAndInstallPreviewImpact() {
        val signer = createEcdsaSigner("dedup-detector")
        val registry = TrustedSignerRegistry(listOf(signer.signer))
        val elfOrt = TestElf16KbBuilder.buildElf64(16384L)
        val elfOrtJni = TestElf16KbBuilder.buildElf64WithSegments(listOf(16384L, 32768L))
        val elfConflict = TestElf16KbBuilder.buildElf64WithSegments(listOf(16384L, 32768L, 49152L))
        val dexBytes = buildMinimalDexWithStrings(listOf(SharedRuntimeFamilyRegistry.ORT_COMPAT_MARKER))
        val gtcrnModel = byteArrayOf(1, 2, 3, 4)

        val audioFile = tempFolder.newFile("audio-ort.bilp")
        writeV2Package(
            target = audioFile,
            pluginId = OFFICIAL_AUDIO_ORT_PLUGIN_ID,
            signer = signer.signer,
            privateKey = signer.privateKey,
            payloadSpecs = listOf(
                "payloads/$CAPABILITY_AUDIO_ORT/audio_ort.dex" to Triple(CAPABILITY_AUDIO_ORT, null to BilpPayloadKind.DEX, dexBytes),
                "payloads/$CAPABILITY_AUDIO_ORT/arm64-v8a/${AudioOrtAtomicValidator.LIB_ORT}" to Triple(CAPABILITY_AUDIO_ORT, "arm64-v8a" to BilpPayloadKind.NATIVE_LIB, elfOrt),
                "payloads/$CAPABILITY_AUDIO_ORT/arm64-v8a/${AudioOrtAtomicValidator.LIB_ORT_JNI}" to Triple(CAPABILITY_AUDIO_ORT, "arm64-v8a" to BilpPayloadKind.NATIVE_LIB, elfOrtJni),
                "payloads/$CAPABILITY_AUDIO_ORT/common/${AudioOrtAtomicValidator.MODEL_NAME}" to Triple(CAPABILITY_AUDIO_ORT, null to BilpPayloadKind.MODEL_ASSET, gtcrnModel)
            )
        )

        val classifierFile = tempFolder.newFile("comment-classifier.bilp")
        writeV2Package(
            target = classifierFile,
            pluginId = OFFICIAL_COMMENT_CLASSIFIER_PLUGIN_ID,
            signer = signer.signer,
            privateKey = signer.privateKey,
            payloadSpecs = listOf(
                "payloads/$CAPABILITY_CLASSIFIER_RUNTIME/classifier.dex" to Triple(CAPABILITY_CLASSIFIER_RUNTIME, null to BilpPayloadKind.DEX, dexBytes),
                "payloads/$CAPABILITY_CLASSIFIER_RUNTIME/arm64-v8a/${AudioOrtAtomicValidator.LIB_ORT}" to Triple(CAPABILITY_CLASSIFIER_RUNTIME, "arm64-v8a" to BilpPayloadKind.NATIVE_LIB, elfOrt),
                "payloads/$CAPABILITY_CLASSIFIER_RUNTIME/arm64-v8a/${AudioOrtAtomicValidator.LIB_ORT_JNI}" to Triple(CAPABILITY_CLASSIFIER_RUNTIME, "arm64-v8a" to BilpPayloadKind.NATIVE_LIB, elfOrtJni)
            )
        )

        val v1OrtFile = tempFolder.newFile("v1-ort.bilp")
        writeV1Package(
            target = v1OrtFile,
            pluginId = "com.bilab.plugin.v1.ort",
            signer = signer.signer,
            privateKey = signer.privateKey,
            dexBytes = dexBytes,
            nativeLibs = mapOf(
                "lib/arm64-v8a/${AudioOrtAtomicValidator.LIB_ORT}" to elfOrt
            )
        )

        val conflictFile = tempFolder.newFile("ort-conflict.bilp")
        writeV2Package(
            target = conflictFile,
            pluginId = "com.bilab.plugin.ort.other",
            signer = signer.signer,
            privateKey = signer.privateKey,
            payloadSpecs = listOf(
                "payloads/other.cap/classes.dex" to Triple("other.cap", null to BilpPayloadKind.DEX, dexBytes),
                "payloads/other.cap/arm64-v8a/${AudioOrtAtomicValidator.LIB_ORT}" to Triple("other.cap", "arm64-v8a" to BilpPayloadKind.NATIVE_LIB, elfConflict)
            )
        )

        val specsAudio = PluginBundledLibraryDetector.inspectPackageFile(OFFICIAL_AUDIO_ORT_PLUGIN_ID, 1, audioFile, "arm64-v8a")
        val specsClassifier = PluginBundledLibraryDetector.inspectPackageFile(OFFICIAL_COMMENT_CLASSIFIER_PLUGIN_ID, 1, classifierFile, "arm64-v8a")
        val specsV1 = PluginBundledLibraryDetector.inspectPackageFile("com.bilab.plugin.v1.ort", 1, v1OrtFile, "arm64-v8a")
        val specsConflict = PluginBundledLibraryDetector.inspectPackageFile("com.bilab.plugin.ort.other", 1, conflictFile, "arm64-v8a")

        val sharedReport = PluginBundledLibraryDetector.analyze(specsAudio + specsClassifier + specsV1, "arm64-v8a")
        assertEquals(2, sharedReport.deduplicableGroups.size)
        assertTrue(sharedReport.conflictGroups.isEmpty())
        val ortGroup = sharedReport.deduplicableGroups.first { it.soName == AudioOrtAtomicValidator.LIB_ORT }
        assertEquals(BundledLibraryGroupStatus.DEDUPLICABLE, ortGroup.status)
        assertEquals("onnxruntime", ortGroup.runtimeFamilyId)
        assertEquals(3, ortGroup.distinctPluginIds.size)
        assertEquals(2L * elfOrt.size, ortGroup.dedupSavedBytes)
        assertEquals(2L * elfOrt.size + elfOrtJni.size.toLong(), sharedReport.totalEstimatedSavedBytes)

        val conflictReport = PluginBundledLibraryDetector.analyze(specsAudio + specsConflict, "arm64-v8a")
        assertEquals(1, conflictReport.conflictGroups.size)
        assertEquals(BundledLibraryGroupStatus.VERSION_CONFLICT, conflictReport.conflictGroups.single().status)
        assertNull(conflictReport.conflictGroups.single().canonicalSha256)
        assertEquals(0L, conflictReport.totalEstimatedSavedBytes)

        // Repository & Install Preview integration
        val repoDir = tempFolder.newFolder("preview_repo")
        val repo = PluginRepository(repoDir, registry, enforcePosixPermissions = false)
        PluginInstallPreviewCoordinator.commitReviewedInstall(
            packageFile = audioFile,
            hostVersionCode = HOST_VERSION,
            decision = PluginInstallUserDecision.INSTALL_AND_AUTHORIZE,
            repo = repo
        ).getOrThrow()

        val previewClassifier = PluginInstallPreviewCoordinator.inspectPackageFile(
            packageFile = classifierFile,
            hostVersionCode = HOST_VERSION,
            repo = repo,
            signerRegistry = registry,
            abiFilter = "arm64-v8a"
        ).getOrThrow()
        assertEquals(
            listOf(AudioOrtAtomicValidator.LIB_ORT, AudioOrtAtomicValidator.LIB_ORT_JNI),
            previewClassifier.sharedDedupLibraries
        )
        assertEquals((elfOrt.size + elfOrtJni.size).toLong(), previewClassifier.estimatedDedupSavedBytes)
        assertTrue(previewClassifier.conflictingNativeLibraries.isEmpty())

        val previewConflict = PluginInstallPreviewCoordinator.inspectPackageFile(
            packageFile = conflictFile,
            hostVersionCode = HOST_VERSION,
            repo = repo,
            signerRegistry = registry,
            abiFilter = "arm64-v8a"
        ).getOrThrow()
        assertEquals(listOf("libonnxruntime.so (arm64-v8a)"), previewConflict.conflictingNativeLibraries)
        assertEquals(0L, previewConflict.estimatedDedupSavedBytes)

        PluginInstallPreviewCoordinator.commitReviewedInstall(
            packageFile = classifierFile,
            hostVersionCode = HOST_VERSION,
            decision = PluginInstallUserDecision.INSTALL_AND_AUTHORIZE,
            repo = repo
        ).getOrThrow()
        val audit = PluginBundledLibraryDetector.auditRepository(repo, abiFilter = "arm64-v8a")
        assertEquals(2, audit.deduplicableGroups.size)
        assertEquals((elfOrt.size + elfOrtJni.size).toLong(), audit.totalEstimatedSavedBytes)
    }

    @Test
    fun sharedNativeLibraryStoreLocksDirectoryAndPreservesDirLockAndActivePartFiles() {
        val storeRoot = tempFolder.newFolder("shared_native_lock_test")
        val store = SharedNativeLibraryStore(storeRoot)
        val elfBytes = TestElf16KbBuilder.buildElf64(16384L)
        val elfSha = sha256Hex(elfBytes)
        val source = NativeLibrarySource(
            soName = "libtest_rife.so",
            expectedSize = elfBytes.size.toLong(),
            expectedSha256 = elfSha,
            openStream = { ByteArrayInputStream(elfBytes) }
        )

        val first = store.prepareNativeBundle(
            pluginId = "com.bilab.plugin.frame.rife",
            capabilityId = "host.media.frame_interpolation",
            abi = "arm64-v8a",
            sources = listOf(source),
            enforcePosixPermissions = false
        )
        assertEquals(MaterializeStatus.READY, first.status)
        val primaryDir = requireNotNull(first.primaryDir)
        val lockFile = File(primaryDir, SharedNativeLibraryStore.DIR_LOCK_FILE_NAME)
        assertTrue("Directory lock file must exist", lockFile.isFile)

        // Active .part files (modified now) must be preserved; stale .part and junk files must be pruned.
        val activePayloadPart = File(primaryDir, ".payload-active1234.part").apply { writeText("inflight") }
        val activeLinkPart = File(primaryDir, ".link-active5678.part").apply { writeText("inflight") }
        val stalePayloadPart = File(primaryDir, ".payload-stale9999.part").apply {
            writeText("orphan")
            setLastModified(System.currentTimeMillis() - SharedNativeLibraryStore.ACTIVE_STAGING_GRACE_MS - 30_000L)
        }
        val junkFile = File(primaryDir, "unexpected.tmp").apply { writeText("junk") }

        val second = store.prepareNativeBundle(
            pluginId = "com.bilab.plugin.frame.rife",
            capabilityId = "host.media.frame_interpolation",
            abi = "arm64-v8a",
            sources = listOf(source),
            enforcePosixPermissions = false
        )
        assertEquals(MaterializeStatus.READY, second.status)
        assertTrue(".dir.lock must survive prune", lockFile.exists())
        assertTrue("Active .payload-*.part must survive prune", activePayloadPart.exists())
        assertTrue("Active .link-*.part must survive prune", activeLinkPart.exists())
        assertFalse("Stale .payload-*.part must be pruned", stalePayloadPart.exists())
        assertFalse("Unexpected junk file must be pruned", junkFile.exists())

        // Concurrent prepares on the same bundle directory must all succeed without HASH_MISMATCH.
        val pool = java.util.concurrent.Executors.newFixedThreadPool(4)
        try {
            val startGate = java.util.concurrent.CountDownLatch(1)
            val futures = (0 until 8).map { idx ->
                pool.submit<MaterializeStatus> {
                    startGate.await(5, java.util.concurrent.TimeUnit.SECONDS)
                    SharedNativeLibraryStore(storeRoot).prepareNativeBundle(
                        pluginId = "com.bilab.plugin.frame.rife",
                        capabilityId = "host.media.frame_interpolation",
                        abi = "arm64-v8a",
                        sources = listOf(
                            NativeLibrarySource(
                                soName = "libtest_rife.so",
                                expectedSize = elfBytes.size.toLong(),
                                expectedSha256 = elfSha,
                                openStream = { ByteArrayInputStream(elfBytes) }
                            )
                        ),
                        enforcePosixPermissions = false
                    ).status
                }
            }
            startGate.countDown()
            futures.forEach { fut ->
                assertEquals(MaterializeStatus.READY, fut.get(10, java.util.concurrent.TimeUnit.SECONDS))
            }
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun sharedNativeLibraryStoreDistinguishesLockIoFailureFromHashMismatch() {
        val elfBytes = TestElf16KbBuilder.buildElf64(16384L)
        val elfSha = sha256Hex(elfBytes)
        val soName = "libtest_lock_io.so"
        val bundleDigest = SharedRuntimeFamilyRegistry.computeBundleDigest(
            listOf(soName to elfSha.lowercase(Locale.ROOT))
        )

        // 1. Pre-create a directory at .dir.lock so FileChannel.open(CREATE, WRITE) throws IOException.
        val lockFailureRoot = tempFolder.newFolder("shared_native_lock_io_fail")
        val lockPathAsDir = File(
            lockFailureRoot,
            "bundles/arm64-v8a/$bundleDigest/${SharedNativeLibraryStore.DIR_LOCK_FILE_NAME}"
        )
        assertTrue("Failed to pre-create blocking lock directory", lockPathAsDir.mkdirs())

        val lockFailStore = SharedNativeLibraryStore(lockFailureRoot)
        val lockResult = lockFailStore.prepareNativeBundle(
            pluginId = "com.bilab.plugin.frame.rife",
            capabilityId = "host.media.frame_qcom",
            abi = "arm64-v8a",
            sources = listOf(
                NativeLibrarySource(
                    soName = soName,
                    expectedSize = elfBytes.size.toLong(),
                    expectedSha256 = elfSha,
                    openStream = { ByteArrayInputStream(elfBytes) }
                )
            ),
            enforcePosixPermissions = false
        )
        assertEquals(
            "Directory lock I/O error must map to MaterializeStatus.FAILED, not HASH_MISMATCH",
            MaterializeStatus.FAILED,
            lockResult.status
        )
        assertTrue(
            "Expected dir_lock_io_failed detail, got ${lockResult.detail}",
            lockResult.detail.contains("dir_lock_io_failed")
        )

        // 2. Real digest corruption on a healthy directory still fails closed with HASH_MISMATCH.
        val mismatchRoot = tempFolder.newFolder("shared_native_real_mismatch")
        val corruptedBytes = elfBytes.copyOf().also { it[it.lastIndex] = (it[it.lastIndex].toInt() xor 0x5A).toByte() }
        val mismatchStore = SharedNativeLibraryStore(mismatchRoot)
        val mismatchResult = mismatchStore.prepareNativeBundle(
            pluginId = "com.bilab.plugin.frame.rife",
            capabilityId = "host.media.frame_qcom",
            abi = "arm64-v8a",
            sources = listOf(
                NativeLibrarySource(
                    soName = soName,
                    expectedSize = elfBytes.size.toLong(),
                    expectedSha256 = elfSha,
                    openStream = { ByteArrayInputStream(corruptedBytes) }
                )
            ),
            enforcePosixPermissions = false
        )
        assertEquals(MaterializeStatus.HASH_MISMATCH, mismatchResult.status)
    }

    @Test
    fun audioOrtAndCommentClassifierProvidersShareSingleCanonicalNativeBundleDir() {
        val official = createEcdsaSigner("official-shared-media")
        val registry = TrustedSignerRegistry(listOf(official.signer))
        val elfOrt = TestElf16KbBuilder.buildElf64(16384L)
        val elfOrtJni = TestElf16KbBuilder.buildElf64WithSegments(listOf(16384L, 32768L))
        val sharedDex = buildMinimalDexWithStrings(listOf(SharedRuntimeFamilyRegistry.ORT_COMPAT_MARKER))
        val gtcrnModel = byteArrayOf(5, 6, 7, 8, 9)

        val audioFile = tempFolder.newFile("shared-audio.bilp")
        writeV2Package(
            target = audioFile,
            pluginId = OFFICIAL_AUDIO_ORT_PLUGIN_ID,
            signer = official.signer,
            privateKey = official.privateKey,
            payloadSpecs = listOf(
                "payloads/$CAPABILITY_AUDIO_ORT/audio_ort.dex" to Triple(CAPABILITY_AUDIO_ORT, null to BilpPayloadKind.DEX, sharedDex),
                "payloads/$CAPABILITY_AUDIO_ORT/arm64-v8a/${AudioOrtAtomicValidator.LIB_ORT}" to Triple(CAPABILITY_AUDIO_ORT, "arm64-v8a" to BilpPayloadKind.NATIVE_LIB, elfOrt),
                "payloads/$CAPABILITY_AUDIO_ORT/arm64-v8a/${AudioOrtAtomicValidator.LIB_ORT_JNI}" to Triple(CAPABILITY_AUDIO_ORT, "arm64-v8a" to BilpPayloadKind.NATIVE_LIB, elfOrtJni),
                "payloads/$CAPABILITY_AUDIO_ORT/common/${AudioOrtAtomicValidator.MODEL_NAME}" to Triple(CAPABILITY_AUDIO_ORT, null to BilpPayloadKind.MODEL_ASSET, gtcrnModel)
            )
        )
        val audioBundle = BilpPackageVerifier.verify(audioFile, HOST_VERSION, registry)

        val classifierFile = tempFolder.newFile("shared-classifier.bilp")
        writeV2Package(
            target = classifierFile,
            pluginId = OFFICIAL_COMMENT_CLASSIFIER_PLUGIN_ID,
            signer = official.signer,
            privateKey = official.privateKey,
            payloadSpecs = listOf(
                "payloads/$CAPABILITY_CLASSIFIER_RUNTIME/classifier.dex" to Triple(CAPABILITY_CLASSIFIER_RUNTIME, null to BilpPayloadKind.DEX, sharedDex),
                "payloads/$CAPABILITY_CLASSIFIER_RUNTIME/arm64-v8a/${AudioOrtAtomicValidator.LIB_ORT}" to Triple(CAPABILITY_CLASSIFIER_RUNTIME, "arm64-v8a" to BilpPayloadKind.NATIVE_LIB, elfOrt),
                "payloads/$CAPABILITY_CLASSIFIER_RUNTIME/arm64-v8a/${AudioOrtAtomicValidator.LIB_ORT_JNI}" to Triple(CAPABILITY_CLASSIFIER_RUNTIME, "arm64-v8a" to BilpPayloadKind.NATIVE_LIB, elfOrtJni)
            )
        )
        val classifierBundle = BilpPackageVerifier.verify(classifierFile, HOST_VERSION, registry)

        val mediaCacheRoot = File(tempFolder.root, "media_cache")
        lateinit var audioMat: MaterializeResult
        val audioProvider = BilpAudioOrtPluginProvider(
            bundle = audioBundle,
            packageFile = audioFile,
            pluginCacheRoot = mediaCacheRoot,
            enforcePosixPermissions = false,
            managedAvailable = { false },
            modelLoader = { mat, _, _ ->
                audioMat = mat
                object : AudioSpeechModel {
                    override fun infer(spectrum: FloatArray, caches: Array<FloatArray>) = FloatArray(514)
                    override fun profile() = longArrayOf(1L)
                    override fun close() = Unit
                }
            }
        )
        assertEquals(AudioOrtProviderState.READY, audioProvider.prepare(mediaCacheRoot, "arm64-v8a"))
        assertEquals(0, audioMat.deduplicatedNativeCount)

        // Set up local CAC model source for CommentClassifierPluginProvider
        val modelStoreDir = File(tempFolder.newFolder("cac_src"), "store").apply { mkdirs() }
        val modelStore = CommentClassifierModelStore(modelStoreDir)
        val cacZip = TestZipBuilder.buildZipBytes(
            mapOf(
                "manifest.json" to """{"name":"MeguvizCAC","prelude_file":"prelude.onnx","core_file":"core_step.onnx"}""".toByteArray(),
                "vocab.txt" to "[PAD]\n[UNK]\n[CLS]\n[SEP]\n".toByteArray(),
                "prelude.onnx" to byteArrayOf(1, 2),
                "core_step.onnx" to byteArrayOf(3, 4)
            )
        )
        modelStore.importCustomModelZip(ByteArrayInputStream(cacZip), "custom.zip")
        val modelSource = object : CommentModelSource {
            override fun fetchModelIndexJson(): String = modelStore.exportIndexJson()
            override fun openModelZip(modelId: String): InputStream? = modelStore.installedModelFile(modelId)?.inputStream()
        }

        lateinit var classifierMat: MaterializeResult
        val classifierProvider = BilpCommentClassifierPluginProvider(
            bundle = classifierBundle,
            packageFile = classifierFile,
            pluginCacheRoot = mediaCacheRoot,
            enforcePosixPermissions = false,
            modelSourceLookup = { modelSource },
            classifierLoader = { mat, _, _ ->
                classifierMat = mat
                object : PluginCommentClassifier {
                    override fun availableModes(): Set<String> = setOf(OjinjinEngineMode.CUSTOM_LOCAL.id)
                    override fun predictBatch(texts: List<String>, mode: String) =
                        PluginCommentBatchScore(FloatArray(texts.size), Array(texts.size) { mode }, 0)
                }
            }
        )
        assertEquals(
            CommentClassifierProviderState.READY,
            classifierProvider.prepareForMode(OjinjinEngineMode.CUSTOM_LOCAL, mediaCacheRoot, "arm64-v8a")
        )

        assertNotNull(audioMat.nativeSearchDir)
        assertNotNull(classifierMat.nativeSearchDir)
        assertEquals(
            "Both plugins must share the exact canonical nativeSearchDir",
            audioMat.nativeSearchDir!!.canonicalPath,
            classifierMat.nativeSearchDir!!.canonicalPath
        )
        assertEquals(2, classifierMat.deduplicatedNativeCount)
        assertEquals((elfOrt.size + elfOrtJni.size).toLong(), classifierMat.deduplicatedNativeBytes)
        assertEquals(sharedDex.size.toLong(), classifierMat.extractedBytes)
        assertFalse(classifierMat.usedIsolatedNativeFallback)

        val diskOrtFiles = File(mediaCacheRoot, "shared_native").walkTopDown()
            .filter { it.isFile && it.name == AudioOrtAtomicValidator.LIB_ORT }
            .toList()
        assertEquals("Only one libonnxruntime.so copy may exist on disk", 1, diskOrtFiles.size)
    }

    @Test
    fun tierCNativeExtractionMergesSharedFamilyAndPrivateBlobSearchPaths() {
        val signer = createEcdsaSigner("tierc-merge")
        val registry = TrustedSignerRegistry(listOf(signer.signer))
        val elfOrt = TestElf16KbBuilder.buildElf64(16384L)
        val elfOrtJni = TestElf16KbBuilder.buildElf64WithSegments(listOf(16384L, 32768L))
        val elfCustom = TestElf16KbBuilder.buildElf64WithSegments(listOf(16384L, 32768L, 49152L))
        val dexBytes = buildMinimalDexWithStrings(listOf("stub"))

        val v1OrtOnly = tempFolder.newFile("v1-ort-only.bilp")
        writeV1Package(
            target = v1OrtOnly,
            pluginId = "com.bilab.plugin.v1.ortonly",
            signer = signer.signer,
            privateKey = signer.privateKey,
            dexBytes = dexBytes,
            nativeLibs = mapOf(
                "lib/arm64-v8a/${AudioOrtAtomicValidator.LIB_ORT}" to elfOrt,
                "lib/arm64-v8a/${AudioOrtAtomicValidator.LIB_ORT_JNI}" to elfOrtJni
            )
        )
        val bundle1 = BilpPackageVerifier.verify(v1OrtOnly, HOST_VERSION, registry)

        val v1Mixed = tempFolder.newFile("v1-mixed.bilp")
        writeV1Package(
            target = v1Mixed,
            pluginId = "com.bilab.plugin.v1.mixed",
            signer = signer.signer,
            privateKey = signer.privateKey,
            dexBytes = dexBytes,
            nativeLibs = mapOf(
                "lib/arm64-v8a/${AudioOrtAtomicValidator.LIB_ORT}" to elfOrt,
                "lib/arm64-v8a/${AudioOrtAtomicValidator.LIB_ORT_JNI}" to elfOrtJni,
                "lib/arm64-v8a/libcustom_filter.so" to elfCustom
            )
        )
        val bundle2 = BilpPackageVerifier.verify(v1Mixed, HOST_VERSION, registry)

        val sharedRoot = tempFolder.newFolder("tierc_shared_native")
        val path1 = TierCPluginRuntime.extractVerifiedNativeLibrariesFromFile(
            manifest = bundle1.manifest,
            packageFile = v1OrtOnly,
            nativeRootDir = sharedRoot,
            preferredAbi = "arm64-v8a"
        )
        val path2 = TierCPluginRuntime.extractVerifiedNativeLibrariesFromFile(
            manifest = bundle2.manifest,
            packageFile = v1Mixed,
            nativeRootDir = sharedRoot,
            preferredAbi = "arm64-v8a"
        )

        assertNotNull(path1)
        assertNotNull(path2)
        val dirs1 = path1!!.split(File.pathSeparator)
        val dirs2 = path2!!.split(File.pathSeparator)
        assertEquals(1, dirs1.size)
        assertEquals(2, dirs2.size)
        assertEquals("Shared ORT search dir must lead merged librarySearchPath", dirs1[0], dirs2[0])
        assertTrue(File(dirs2[0], AudioOrtAtomicValidator.LIB_ORT).isFile)
        assertTrue(File(dirs2[0], AudioOrtAtomicValidator.LIB_ORT_JNI).isFile)
        assertFalse(File(dirs2[0], "libcustom_filter.so").exists())
        assertTrue(File(dirs2[1], "libcustom_filter.so").isFile)
        assertFalse(File(dirs2[1], AudioOrtAtomicValidator.LIB_ORT).exists())

        val onDiskOrtCount = sharedRoot.walkTopDown().count { it.isFile && it.name == AudioOrtAtomicValidator.LIB_ORT }
        assertEquals(1, onDiskOrtCount)
    }

    @Test
    fun sameProcessHashConflictFailsClosedAndLegacyUnsharedPluginsIsolateSafely() {
        val elfA = TestElf16KbBuilder.buildElf64(16384L)
        val elfB = TestElf16KbBuilder.buildElf64WithSegments(listOf(16384L, 32768L))
        val elfJni = TestElf16KbBuilder.buildElf64WithSegments(listOf(16384L, 32768L, 49152L))
        val shaA = sha256Hex(elfA)
        val shaB = sha256Hex(elfB)
        val shaJni = sha256Hex(elfJni)

        // 1. Legacy non-shared plugins in the same process use isolated fallback after first owner loads
        val legacyRoot = File(tempFolder.root, "legacy_store")
        val storeLegacy = SharedNativeLibraryStore(legacyRoot)
        val legacyFirst = storeLegacy.prepareNativeBundle(
            pluginId = "com.bilab.legacy.a",
            capabilityId = "cap.a",
            abi = "arm64-v8a",
            sources = listOf(
                NativeLibrarySource(AudioOrtAtomicValidator.LIB_ORT, elfA.size.toLong(), shaA, { ByteArrayInputStream(elfA) }),
                NativeLibrarySource(AudioOrtAtomicValidator.LIB_ORT_JNI, elfJni.size.toLong(), shaJni, { ByteArrayInputStream(elfJni) })
            ),
            sharedRuntimeGroupKey = null
        )
        assertEquals(MaterializeStatus.READY, legacyFirst.status)
        assertFalse(legacyFirst.usedIsolatedFallback)
        storeLegacy.markNativeLoaded("com.bilab.legacy.a", "cap.a", "arm64-v8a", AudioOrtAtomicValidator.LIB_ORT, shaA, sharedRuntimeGroupKey = null)

        val legacySecond = storeLegacy.prepareNativeBundle(
            pluginId = "com.bilab.legacy.b",
            capabilityId = "cap.b",
            abi = "arm64-v8a",
            sources = listOf(
                NativeLibrarySource(AudioOrtAtomicValidator.LIB_ORT, elfA.size.toLong(), shaA, { ByteArrayInputStream(elfA) }),
                NativeLibrarySource(AudioOrtAtomicValidator.LIB_ORT_JNI, elfJni.size.toLong(), shaJni, { ByteArrayInputStream(elfJni) })
            ),
            sharedRuntimeGroupKey = null
        )
        assertEquals(MaterializeStatus.READY, legacySecond.status)
        assertTrue(legacySecond.usedIsolatedFallback)
        assertNotEquals(legacyFirst.primaryDir!!.canonicalPath, legacySecond.primaryDir!!.canonicalPath)

        // 2. Conflicting SHA-256 for already-loaded library fails closed with RESTART_REQUIRED
        val conflict = storeLegacy.prepareNativeBundle(
            pluginId = "com.bilab.legacy.c",
            capabilityId = "cap.c",
            abi = "arm64-v8a",
            sources = listOf(
                NativeLibrarySource(AudioOrtAtomicValidator.LIB_ORT, elfB.size.toLong(), shaB, { ByteArrayInputStream(elfB) })
            ),
            sharedRuntimeGroupKey = "shared:group"
        )
        assertEquals(MaterializeStatus.RESTART_REQUIRED, conflict.status)

        // 3. Shared-protocol plugins with identical groupKey never trigger isolated fallback and reuse 1 directory
        val sharedRoot = File(tempFolder.root, "shared_store")
        val storeShared = SharedNativeLibraryStore(sharedRoot)
        val firstShared = storeShared.prepareNativeBundle(
            pluginId = "com.bilab.shared.a",
            capabilityId = "cap.a",
            abi = "arm64-v8a",
            sources = listOf(
                NativeLibrarySource(AudioOrtAtomicValidator.LIB_ORT, elfA.size.toLong(), shaA, { ByteArrayInputStream(elfA) }),
                NativeLibrarySource(AudioOrtAtomicValidator.LIB_ORT_JNI, elfJni.size.toLong(), shaJni, { ByteArrayInputStream(elfJni) })
            ),
            sharedRuntimeGroupKey = "ort:arm64-v8a:same"
        )
        assertEquals(MaterializeStatus.READY, firstShared.status)
        assertFalse(firstShared.usedIsolatedFallback)
        storeShared.markNativeLoaded("com.bilab.shared.a", "cap.a", "arm64-v8a", AudioOrtAtomicValidator.LIB_ORT, shaA, sharedRuntimeGroupKey = "ort:arm64-v8a:same")

        val secondShared = storeShared.prepareNativeBundle(
            pluginId = "com.bilab.shared.b",
            capabilityId = "cap.b",
            abi = "arm64-v8a",
            sources = listOf(
                NativeLibrarySource(AudioOrtAtomicValidator.LIB_ORT, elfA.size.toLong(), shaA, { ByteArrayInputStream(elfA) }),
                NativeLibrarySource(AudioOrtAtomicValidator.LIB_ORT_JNI, elfJni.size.toLong(), shaJni, { ByteArrayInputStream(elfJni) })
            ),
            sharedRuntimeGroupKey = "ort:arm64-v8a:same"
        )
        assertEquals(MaterializeStatus.READY, secondShared.status)
        assertFalse(secondShared.usedIsolatedFallback)
        assertEquals(firstShared.primaryDir!!.canonicalPath, secondShared.primaryDir!!.canonicalPath)
        assertEquals(2, secondShared.deduplicatedCount)
        assertEquals((elfA.size + elfJni.size).toLong(), secondShared.deduplicatedBytes)
    }

    @Test
    fun sharedLibraryClassLoaderSharesOrtClassesIsolatesPluginsAndEnforcesFirewall() {
        val storeRoot = tempFolder.newFolder("cl_shared_native")
        val bundleDir = File(storeRoot, "bundles/arm64-v8a/digest1").apply { mkdirs() }
        val bundleDirOther = File(storeRoot, "bundles/arm64-v8a/digest2").apply { mkdirs() }

        val signerHash1 = "a".repeat(64)
        val signerHash2 = "b".repeat(64)
        val libs1 = listOf(
            AudioOrtAtomicValidator.LIB_ORT to "1".repeat(64),
            AudioOrtAtomicValidator.LIB_ORT_JNI to "2".repeat(64)
        )
        val libsOther = listOf(
            AudioOrtAtomicValidator.LIB_ORT to "3".repeat(64),
            AudioOrtAtomicValidator.LIB_ORT_JNI to "2".repeat(64)
        )

        // Unsigned or missing compatibility marker never qualifies
        assertNull(
            SharedPluginRuntimeRegistry.computeEligibleGroup(
                storeRoot = storeRoot,
                abi = "arm64-v8a",
                trustOrigin = PluginTrustOrigin.UNSIGNED_DECLARATIVE,
                verifiedSignerSha256 = signerHash1,
                nativeLibs = libs1,
                supportsSharedProtocol = true
            )
        )
        assertNull(
            SharedPluginRuntimeRegistry.computeEligibleGroup(
                storeRoot = storeRoot,
                abi = "arm64-v8a",
                trustOrigin = PluginTrustOrigin.OFFICIAL_SIGNED,
                verifiedSignerSha256 = signerHash1,
                nativeLibs = libs1,
                supportsSharedProtocol = false
            )
        )

        val group1 = requireNotNull(
            SharedPluginRuntimeRegistry.computeEligibleGroup(
                storeRoot = storeRoot,
                abi = "arm64-v8a",
                trustOrigin = PluginTrustOrigin.OFFICIAL_SIGNED,
                verifiedSignerSha256 = signerHash1,
                nativeLibs = libs1,
                supportsSharedProtocol = true
            )
        )
        val groupDiffSigner = requireNotNull(
            SharedPluginRuntimeRegistry.computeEligibleGroup(
                storeRoot = storeRoot,
                abi = "arm64-v8a",
                trustOrigin = PluginTrustOrigin.OFFICIAL_SIGNED,
                verifiedSignerSha256 = signerHash2,
                nativeLibs = libs1,
                supportsSharedProtocol = true
            )
        )
        val groupDiffBundle = requireNotNull(
            SharedPluginRuntimeRegistry.computeEligibleGroup(
                storeRoot = storeRoot,
                abi = "arm64-v8a",
                trustOrigin = PluginTrustOrigin.OFFICIAL_SIGNED,
                verifiedSignerSha256 = signerHash1,
                nativeLibs = libsOther,
                supportsSharedProtocol = true
            )
        )

        val sharedOrtClassBytes = buildEmptyPublicClass("ai/onnxruntime/SharedTestEnv")
        val pluginAClassBytes = buildEmptyPublicClass("com/pluginA/AudioPrivateService")
        val pluginBClassBytes = buildEmptyPublicClass("com/pluginB/ClassifierPrivateService")

        val moduleParent = javaClass.classLoader!!
        val sharedParentA = SharedPluginRuntimeRegistry.getOrCreateSharedParent(
            eligibleGroup = group1,
            nativeBundleDir = bundleDir,
            moduleApiParent = moduleParent
        ) { bridge, _ ->
            InMemoryByteClassLoader(
                parent = bridge,
                classMap = mapOf(
                    "ai.onnxruntime.SharedTestEnv" to sharedOrtClassBytes,
                    "com.pluginA.AudioPrivateService" to pluginAClassBytes
                )
            )
        }
        val sharedParentB = SharedPluginRuntimeRegistry.getOrCreateSharedParent(
            eligibleGroup = group1,
            nativeBundleDir = bundleDir,
            moduleApiParent = moduleParent
        ) { bridge, _ ->
            InMemoryByteClassLoader(parent = bridge, classMap = emptyMap())
        }
        assertSame(sharedParentA, sharedParentB)

        val parentDiffSigner = SharedPluginRuntimeRegistry.getOrCreateSharedParent(
            eligibleGroup = groupDiffSigner,
            nativeBundleDir = bundleDir,
            moduleApiParent = moduleParent
        ) { bridge, _ ->
            InMemoryByteClassLoader(parent = bridge, classMap = mapOf("ai.onnxruntime.SharedTestEnv" to sharedOrtClassBytes))
        }
        val parentDiffBundle = SharedPluginRuntimeRegistry.getOrCreateSharedParent(
            eligibleGroup = groupDiffBundle,
            nativeBundleDir = bundleDirOther,
            moduleApiParent = moduleParent
        ) { bridge, _ ->
            InMemoryByteClassLoader(parent = bridge, classMap = mapOf("ai.onnxruntime.SharedTestEnv" to sharedOrtClassBytes))
        }
        assertNotSame(sharedParentA, parentDiffSigner)
        assertNotSame(sharedParentA, parentDiffBundle)

        // Two child plugin ClassLoaders (parent-first, each also carrying its own copy of ai.onnxruntime.*)
        val childA = InMemoryByteClassLoader(
            parent = sharedParentA,
            classMap = mapOf(
                "ai.onnxruntime.SharedTestEnv" to sharedOrtClassBytes,
                "com.pluginA.AudioPrivateService" to pluginAClassBytes
            )
        )
        val childB = InMemoryByteClassLoader(
            parent = sharedParentB,
            classMap = mapOf(
                "ai.onnxruntime.SharedTestEnv" to sharedOrtClassBytes,
                "com.pluginB.ClassifierPrivateService" to pluginBClassBytes
            )
        )

        val ortClsFromA = childA.loadClass("ai.onnxruntime.SharedTestEnv")
        val ortClsFromB = childB.loadClass("ai.onnxruntime.SharedTestEnv")
        assertSame("Shared runtime class identity must match across sibling plugins", ortClsFromA, ortClsFromB)
        assertNotSame(childA, ortClsFromA.classLoader)
        assertNotSame(childB, ortClsFromB.classLoader)

        val arrClsA = Class.forName("[Lai.onnxruntime.SharedTestEnv;", false, childA)
        val arrClsB = Class.forName("[Lai.onnxruntime.SharedTestEnv;", false, childB)
        assertSame("Array descriptor for shared class must resolve consistently", arrClsA, arrClsB)
        assertTrue(sharedParentA.isSharedClassName("[Lai.onnxruntime.SharedTestEnv;"))

        assertSame(childA, childA.loadClass("com.pluginA.AudioPrivateService").classLoader)
        assertSame(childB, childB.loadClass("com.pluginB.ClassifierPrivateService").classLoader)

        // Private business classes must never leak via sharedParent between sibling plugins
        assertThrows(ClassNotFoundException::class.java) {
            childB.loadClass("com.pluginA.AudioPrivateService")
        }
        assertThrows(ClassNotFoundException::class.java) {
            childA.loadClass("com.pluginB.ClassifierPrivateService")
        }

        // Firewall checks on SharedPluginLibraryClassLoader
        for (forbidden in listOf(
            "com.Bilibili_Innocent_Lab.xposedmodule.hook.HookEntry",
            "io.github.libxposed.api.XposedInterface",
            "dalvik.system.VMDebug",
            "com.bilab.core.settings.SettingsCatalog"
        )) {
            assertThrows(ClassNotFoundException::class.java) { sharedParentA.loadClass(forbidden) }
            assertThrows(ClassNotFoundException::class.java) { childB.loadClass(forbidden) }
        }

        // Constructor rejects overriding reserved / bridge prefixes
        assertThrows(IllegalArgumentException::class.java) {
            val bridge = PluginApiBridgeClassLoader(moduleParent)
            com.Bilibili_Innocent_Lab.xposedmodule.plugin.sandbox.SharedPluginLibraryClassLoader(
                runtimeGroupKey = "bad",
                familyId = "bad",
                nativeBundleDir = bundleDir,
                bridgeParent = bridge,
                runtimeDelegateLoader = InMemoryByteClassLoader(bridge, emptyMap()),
                sharedClassPrefixes = listOf("com.bilab.plugin.api.")
            )
        }

        // KavaMemberLookup must treat SharedPluginLibraryClassLoader & children as non-cacheable
        assertFalse(KavaMemberLookup.isCacheableLoader(sharedParentA))
        assertFalse(KavaMemberLookup.isCacheableLoader(childA))
        assertFalse(KavaMemberLookup.isCacheableLoader(childB))
    }

    @Test
    fun dexStringInspectorAndSharedStorePruneUnusedBehaveSafely() {
        val dexWithMarker = buildMinimalDexWithStrings(
            listOf(
                "Lcom/bilab/plugin/audio/ort/AudioOrtPluginFactory;",
                SharedRuntimeFamilyRegistry.ORT_COMPAT_MARKER,
                "other_token"
            )
        )
        val dexWithoutMarker = buildMinimalDexWithStrings(listOf("Lcom/bilab/plugin/Other;", "other"))
        val dexFile = tempFolder.newFile("test.dex").apply { writeBytes(dexWithMarker) }

        assertTrue(DexStringInspector.containsString(dexWithMarker, SharedRuntimeFamilyRegistry.ORT_COMPAT_MARKER))
        assertFalse(DexStringInspector.containsString(dexWithoutMarker, SharedRuntimeFamilyRegistry.ORT_COMPAT_MARKER))
        assertFalse(DexStringInspector.containsString(byteArrayOf(0x64, 0x65, 0x78, 0x0a, 0x30, 0x33, 0x35, 0x00), SharedRuntimeFamilyRegistry.ORT_COMPAT_MARKER))
        assertFalse(DexStringInspector.containsString(ByteArray(200) { 0xFF.toByte() }, SharedRuntimeFamilyRegistry.ORT_COMPAT_MARKER))
        assertTrue(DexStringInspector.containsString(listOf(dexFile), SharedRuntimeFamilyRegistry.ORT_COMPAT_MARKER))

        val zipWithDex = tempFolder.newFile("probe.zip")
        TestZipBuilder.buildZip(zipWithDex, mapOf("payloads/cap/classes.dex" to dexWithMarker))
        assertTrue(
            DexStringInspector.containsStringInZip(
                zipWithDex,
                listOf("payloads/cap/classes.dex"),
                SharedRuntimeFamilyRegistry.ORT_COMPAT_MARKER
            )
        )

        // SharedNativeLibraryStore pruneUnused cleans stale digests and preserves active ones
        val storeRoot = File(tempFolder.root, "prune_store")
        val keepBundle = File(storeRoot, "bundles/arm64-v8a/keep_digest").apply { mkdirs() }
        val staleBundle = File(storeRoot, "bundles/arm64-v8a/stale_digest").apply { mkdirs() }
        val keepBlob = File(storeRoot, "blobs/arm64-v8a/keep_sha").apply { mkdirs() }
        val staleBlob = File(storeRoot, "blobs/arm64-v8a/stale_sha").apply { mkdirs() }
        val staleIso = File(storeRoot, "isolated/old/arm64-v8a/d").apply { mkdirs() }
        File(keepBundle, "liba.so").writeBytes(byteArrayOf(1))
        File(staleBundle, "liba.so").writeBytes(byteArrayOf(1))
        File(keepBlob, "libb.so").writeBytes(byteArrayOf(2))
        File(staleBlob, "libb.so").writeBytes(byteArrayOf(2))
        File(staleIso, "libc.so").writeBytes(byteArrayOf(3))

        val store = SharedNativeLibraryStore(storeRoot)
        store.pruneUnused(
            retainedBundleDigestsByAbi = mapOf("arm64-v8a" to setOf("keep_digest")),
            retainedBlobSha256sByAbi = mapOf("arm64-v8a" to setOf("keep_sha"))
        )
        assertTrue(keepBundle.isDirectory)
        assertTrue(keepBlob.isDirectory)
        assertFalse(staleBundle.exists())
        assertFalse(staleBlob.exists())
        assertFalse(staleIso.exists())

        store.pruneUnused(emptyMap(), emptyMap(), clearAllWhenEmpty = true)
        assertFalse(keepBundle.exists())
        assertFalse(keepBlob.exists())
    }

    private class InMemoryByteClassLoader(
        parent: ClassLoader,
        private val classMap: Map<String, ByteArray>
    ) : ClassLoader(parent) {
        override fun findClass(name: String): Class<*> {
            val bytes = classMap[name] ?: throw ClassNotFoundException(name)
            return defineClass(name, bytes, 0, bytes.size)
        }
    }

    private fun buildEmptyPublicClass(internalName: String): ByteArray {
        val baos = ByteArrayOutputStream()
        DataOutputStream(baos).use { out ->
            out.writeInt(0xCAFEBABE.toInt())
            out.writeShort(0) // minor
            out.writeShort(52) // Java 8
            out.writeShort(10) // constant_pool_count
            // #1 Utf8 internalName
            out.writeByte(1); out.writeUTF(internalName)
            // #2 Class #1
            out.writeByte(7); out.writeShort(1)
            // #3 Utf8 java/lang/Object
            out.writeByte(1); out.writeUTF("java/lang/Object")
            // #4 Class #3
            out.writeByte(7); out.writeShort(3)
            // #5 Utf8 <init>
            out.writeByte(1); out.writeUTF("<init>")
            // #6 Utf8 ()V
            out.writeByte(1); out.writeUTF("()V")
            // #7 NameAndType #5 #6
            out.writeByte(12); out.writeShort(5); out.writeShort(6)
            // #8 Methodref #4 #7
            out.writeByte(10); out.writeShort(4); out.writeShort(7)
            // #9 Utf8 Code
            out.writeByte(1); out.writeUTF("Code")

            out.writeShort(0x0021) // ACC_PUBLIC | ACC_SUPER
            out.writeShort(2) // this_class
            out.writeShort(4) // super_class
            out.writeShort(0) // interfaces_count
            out.writeShort(0) // fields_count
            out.writeShort(1) // methods_count
            // <init>()V
            out.writeShort(0x0001) // ACC_PUBLIC
            out.writeShort(5)
            out.writeShort(6)
            out.writeShort(1) // attributes_count
            out.writeShort(9) // Code
            out.writeInt(17) // attr len
            out.writeShort(1) // max_stack
            out.writeShort(1) // max_locals
            out.writeInt(5) // code_length
            out.writeByte(0x2A) // aload_0
            out.writeByte(0xB7) // invokespecial
            out.writeShort(8)
            out.writeByte(0xB1) // return
            out.writeShort(0) // exception_table_length
            out.writeShort(0) // code attributes_count
            out.writeShort(0) // class attributes_count
        }
        return baos.toByteArray()
    }

    private fun buildMinimalDexWithStrings(rawStrings: List<String>): ByteArray {
        val strings = rawStrings.distinct()
        val headerSize = 112
        val stringIdsOff = headerSize
        val dataCursorBase = stringIdsOff + strings.size * 4
        val dataStream = ByteArrayOutputStream()
        val stringOffsets = IntArray(strings.size)
        strings.forEachIndexed { idx, s ->
            stringOffsets[idx] = dataCursorBase + dataStream.size()
            val utf8 = s.toByteArray(StandardCharsets.UTF_8)
            writeUleb128(dataStream, s.length)
            dataStream.write(utf8)
            dataStream.write(0)
        }
        while ((dataCursorBase + dataStream.size()) % 4 != 0) dataStream.write(0)

        val totalSize = dataCursorBase + dataStream.size()
        val buf = ByteBuffer.allocate(totalSize).order(ByteOrder.LITTLE_ENDIAN)
        buf.put("dex\n039\u0000".toByteArray(StandardCharsets.US_ASCII))
        buf.putInt(32, totalSize)
        buf.putInt(36, headerSize)
        buf.putInt(40, 0x1234_5678)
        buf.putInt(56, strings.size)
        buf.putInt(60, stringIdsOff)
        stringOffsets.forEachIndexed { idx, off ->
            buf.putInt(stringIdsOff + idx * 4, off)
        }
        buf.position(dataCursorBase)
        buf.put(dataStream.toByteArray())
        return buf.array()
    }

    private fun writeUleb128(out: ByteArrayOutputStream, value: Int) {
        var rem = value
        do {
            var b = rem and 0x7F
            rem = rem ushr 7
            if (rem != 0) b = b or 0x80
            out.write(b)
        } while (rem != 0)
    }

    private data class SignerFixture(val signer: TrustedSigner, val privateKey: PrivateKey)

    private fun createEcdsaSigner(keyId: String): SignerFixture {
        val kpg = KeyPairGenerator.getInstance("EC")
        kpg.initialize(ECGenParameterSpec("secp256r1"))
        val kp = kpg.generateKeyPair()
        val pubEncoded = kp.public.encoded
        return SignerFixture(
            signer = TrustedSigner(
                keyId = keyId,
                algorithm = TrustedSignerRegistry.ALGORITHM_ECDSA_SHA256,
                publicKeyBase64 = Base64.getEncoder().encodeToString(pubEncoded),
                publicKeySha256 = PluginSignatureVerifier.computePublicKeySha256(pubEncoded)
            ),
            privateKey = kp.private
        )
    }

    private fun writeV2Package(
        target: File,
        pluginId: String,
        signer: TrustedSigner,
        privateKey: PrivateKey,
        payloadSpecs: List<Pair<String, Triple<String, Pair<String?, BilpPayloadKind>, ByteArray>>>
    ) {
        val indexEntries = payloadSpecs.map { (path, spec) ->
            val (capId, abiAndKind, bytes) = spec
            val (abi, kind) = abiAndKind
            BilpPayloadEntry(
                path = path,
                capabilityId = capId,
                abi = abi,
                kind = kind,
                size = bytes.size.toLong(),
                sha256 = sha256Hex(bytes)
            )
        }
        val payloadIndexJson = BilpPayloadIndexCodec.encodeJson(
            BilpPayloadIndex(formatVersion = 2, entries = indexEntries)
        ).toByteArray(Charsets.UTF_8)

        val manifestObj = JSONObject()
            .put("id", pluginId)
            .put("versionCode", 1)
            .put("versionName", "1.0.0")
            .put("displayName", pluginId)
            .put("tier", PluginTier.SIGNED_CODE.name)
            .put("minApiLevel", PluginApiVersion.CURRENT_API_LEVEL)
            .put("maxApiLevel", PluginApiVersion.CURRENT_API_LEVEL)
            .put("minHostVersionCode", 9_000_000L)
            .put("maxHostVersionCode", 9_999_999L)
            .put(
                "permissions",
                JSONArray(
                    listOf(
                        PluginPermission.L2_ADAPT_AND_HOOK.name,
                        PluginPermission.L3_NATIVE_OR_PRIVILEGED.name
                    )
                )
            )
            .put("targetProcesses", JSONArray(listOf(PluginProcessScope.MAIN.name)))
            .put("entryClass", "$pluginId.Entry")
            .put("publicKeySha256", signer.publicKeySha256)
        if (pluginId == OFFICIAL_COMMENT_CLASSIFIER_PLUGIN_ID) {
            manifestObj.put(
                "requires",
                JSONArray().put(
                    JSONObject()
                        .put("capabilityId", CAPABILITY_CLASSIFIER_RUNTIME)
                        .put("minVersion", 1)
                        .put("maxVersion", 1)
                        .put("accessMode", PluginCapabilityAccessMode.EXCLUSIVE.name)
                        .put("optional", false)
                )
            )
        }

        val unsigned = LinkedHashMap<String, ByteArray>().apply {
            put(BilpPackageVerifier.ENTRY_MANIFEST, manifestObj.toString().toByteArray(Charsets.UTF_8))
            put(BilpPackageVerifier.ENTRY_PAYLOAD_INDEX, payloadIndexJson)
            put("classes.dex", buildMinimalDexWithStrings(listOf("$pluginId.Entry")))
            for ((path, spec) in payloadSpecs) {
                put(path, spec.third)
            }
        }
        val signableDigest = BilpPackageVerifier.computeSignableDigest(unsigned)
        val sigJson = PluginSignatureVerifier.signPayloadSha256(
            payloadSha256 = signableDigest,
            keyId = signer.keyId,
            algorithm = signer.algorithm,
            privateKey = privateKey,
            publicKeySha256 = signer.publicKeySha256
        ).toByteArray(Charsets.UTF_8)
        TestZipBuilder.buildZip(target, LinkedHashMap(unsigned).apply { put(BilpPackageVerifier.ENTRY_SIGNATURE, sigJson) })
    }

    private fun writeV1Package(
        target: File,
        pluginId: String,
        signer: TrustedSigner,
        privateKey: PrivateKey,
        dexBytes: ByteArray,
        nativeLibs: Map<String, ByteArray>
    ) {
        val manifestObj = JSONObject()
            .put("id", pluginId)
            .put("versionCode", 1)
            .put("versionName", "1.0.0")
            .put("displayName", pluginId)
            .put("tier", PluginTier.SIGNED_CODE.name)
            .put("minApiLevel", PluginApiVersion.CURRENT_API_LEVEL)
            .put("maxApiLevel", PluginApiVersion.CURRENT_API_LEVEL)
            .put("minHostVersionCode", 9_000_000L)
            .put("maxHostVersionCode", 9_999_999L)
            .put(
                "permissions",
                JSONArray(
                    listOf(
                        PluginPermission.L2_ADAPT_AND_HOOK.name,
                        PluginPermission.L3_NATIVE_OR_PRIVILEGED.name
                    )
                )
            )
            .put("targetProcesses", JSONArray(listOf(PluginProcessScope.MAIN.name)))
            .put("entryClass", "$pluginId.Entry")
            .put("publicKeySha256", signer.publicKeySha256)
        if (pluginId == OFFICIAL_COMMENT_CLASSIFIER_PLUGIN_ID) {
            manifestObj.put(
                "requires",
                JSONArray().put(
                    JSONObject()
                        .put("capabilityId", CAPABILITY_CLASSIFIER_RUNTIME)
                        .put("minVersion", 1)
                        .put("maxVersion", 1)
                        .put("accessMode", PluginCapabilityAccessMode.EXCLUSIVE.name)
                        .put("optional", false)
                )
            )
        }

        val unsigned = LinkedHashMap<String, ByteArray>().apply {
            put(BilpPackageVerifier.ENTRY_MANIFEST, manifestObj.toString().toByteArray(Charsets.UTF_8))
            put("classes.dex", dexBytes)
            for ((path, bytes) in nativeLibs) {
                put(path, bytes)
            }
        }
        val signableDigest = BilpPackageVerifier.computeSignableDigest(unsigned)
        val sigJson = PluginSignatureVerifier.signPayloadSha256(
            payloadSha256 = signableDigest,
            keyId = signer.keyId,
            algorithm = signer.algorithm,
            privateKey = privateKey,
            publicKeySha256 = signer.publicKeySha256
        ).toByteArray(Charsets.UTF_8)
        TestZipBuilder.buildZip(target, LinkedHashMap(unsigned).apply { put(BilpPackageVerifier.ENTRY_SIGNATURE, sigJson) })
    }

    private fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256")
            .digest(bytes)
            .joinToString("") { "%02x".format(Locale.ROOT, it) }

    companion object {
        private const val HOST_VERSION = 9_210_000L
    }
}

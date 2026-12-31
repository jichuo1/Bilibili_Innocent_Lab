// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.Bilibili_Innocent_Lab.xposedmodule.plugin

import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.audio.AudioMemoryAllocator
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.audio.AudioMemoryMode
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.audio.AudioOrtAtomicValidator
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.audio.AudioOrtProviderState
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.audio.AudioRescueModel
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.audio.AudioSpeechProviderBridge
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.audio.BilpAudioOrtPluginProvider
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.audio.CAPABILITY_AUDIO_ORT
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.audio.OFFICIAL_AUDIO_ORT_PLUGIN_ID
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.audio.assets.AudioAssetSpec
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.interpolation.BilpRifePluginProvider
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.interpolation.CAPABILITY_FRAME_INTERPOLATION
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.interpolation.CAPABILITY_FRAME_QCOM
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.interpolation.FRAME_WINDOW_SO_NAME
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.interpolation.FramePlaybackRoutes
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.interpolation.FrameQcomAtomicValidator
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.interpolation.FrameRifeAtomicValidator
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.interpolation.FrameRifeProviderState
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.interpolation.FrameRouteSelectionCoordinator
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.interpolation.OFFICIAL_RIFE_PLUGIN_ID
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.interpolation.QCOM_SO_NAME
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.interpolation.RIFE_SO_NAME
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.container.BilpPackageVerifier
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.container.BilpPayloadEntry
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.container.BilpPayloadIndex
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.container.BilpPayloadIndexCodec
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.container.BilpPayloadKind
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.container.BilpVerifyException
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.container.PluginIndexCodec
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.container.PluginIndexDocument
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.container.PluginIndexEntry
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.container.PluginInstallRejectedException
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.container.PluginRepository
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.container.PluginSignatureVerifier
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.container.TrustedSigner
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.container.TrustedSignerRegistry
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.container.VerifiedBilpBundle
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.diagnostics.PluginRuntimeStatus
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.runtime.ContentFilterPipeline
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.runtime.HostPluginPackageCache
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.runtime.PluginBootstrap
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.runtime.PluginBootstrapStatus
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.runtime.PluginPackageSource
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.runtime.TierBPluginRuntime
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.sandbox.InMemoryBootLedgerStore
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.sandbox.PluginBootLedger
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.sandbox.PluginDiagnosticSink
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.sandbox.SharedNativeLibraryStore
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.sandbox.TierCPluginRuntime
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.state.MediaPluginUiStatus
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.state.PluginInstallPreviewCoordinator
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.state.PluginInstallRejectReason
import com.bilab.plugin.api.model.CapabilityVersionRange
import com.bilab.plugin.api.model.HostAppInfo
import com.bilab.plugin.api.model.HostThemeSnapshot
import com.bilab.plugin.api.model.PluginCapabilityAccessMode
import com.bilab.plugin.api.model.PluginCapabilityRequirement
import com.bilab.plugin.api.model.PluginManifest
import com.bilab.plugin.api.model.PluginPermission
import com.bilab.plugin.api.model.PluginProcessScope
import com.bilab.plugin.api.model.PluginQuarantineReason
import com.bilab.plugin.api.model.PluginTier
import com.bilab.plugin.api.spi.BilPlugin
import com.bilab.plugin.api.spi.PluginFrameQcomFactory
import com.bilab.plugin.api.spi.PluginFrameWindowBackend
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
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.ByteBuffer
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.spec.ECGenParameterSpec
import java.util.Base64
import java.util.Locale

class PluginWave5And6MediaPluginsTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun wave5AudioOrtAtomicValidatorProviderLifecycleRestartLockAndMemoryFallback() {
        val official = createEcdsaSigner("official-audio")
        val external = createEcdsaSigner("external-audio")
        val registry = TrustedSignerRegistry(listOf(official.signer))

        val elfOrt = TestElf16KbBuilder.buildElf64(16384L)
        val elfOrtJni = TestElf16KbBuilder.buildElf64WithSegments(listOf(16384L, 16384L))
        val modelBytes = byteArrayOf(1, 2, 3, 4, 5, 6, 7, 8)
        val audioDex = byteArrayOf(0x64, 0x65, 0x78, 0x0a, 0x30, 0x33, 0x35, 0x00)

        val validPayloads = listOf(
            "payloads/$CAPABILITY_AUDIO_ORT/audio_ort.dex" to Triple(CAPABILITY_AUDIO_ORT, null to BilpPayloadKind.DEX, audioDex),
            "payloads/$CAPABILITY_AUDIO_ORT/arm64-v8a/${AudioOrtAtomicValidator.LIB_ORT}" to Triple(CAPABILITY_AUDIO_ORT, "arm64-v8a" to BilpPayloadKind.NATIVE_LIB, elfOrt),
            "payloads/$CAPABILITY_AUDIO_ORT/arm64-v8a/${AudioOrtAtomicValidator.LIB_ORT_JNI}" to Triple(CAPABILITY_AUDIO_ORT, "arm64-v8a" to BilpPayloadKind.NATIVE_LIB, elfOrtJni),
            "payloads/$CAPABILITY_AUDIO_ORT/common/${AudioOrtAtomicValidator.MODEL_NAME}" to Triple(CAPABILITY_AUDIO_ORT, null to BilpPayloadKind.MODEL_ASSET, modelBytes)
        )

        val validFile = tempFolder.newFile("audio-ort-valid.bilp")
        writeV2Package(
            target = validFile,
            pluginId = OFFICIAL_AUDIO_ORT_PLUGIN_ID,
            signer = official.signer,
            privateKey = official.privateKey,
            payloadSpecs = validPayloads
        )
        val validBundle = BilpPackageVerifier.verify(validFile, HOST_VERSION, registry)

        val validCheck = AudioOrtAtomicValidator.validateBundle(validBundle, "arm64-v8a")
        assertTrue(validCheck.valid)
        assertEquals(AudioOrtProviderState.READY, validCheck.state)

        // Unsupported ABI
        val abiFail = AudioOrtAtomicValidator.validateBundle(validBundle, "x86_64")
        assertFalse(abiFail.valid)
        assertEquals(AudioOrtProviderState.ABI_UNSUPPORTED, abiFail.state)

        // Missing second .so (libonnxruntime4j_jni.so) -> HASH_MISMATCH
        val partialFile = tempFolder.newFile("audio-ort-partial.bilp")
        writeV2Package(
            target = partialFile,
            pluginId = OFFICIAL_AUDIO_ORT_PLUGIN_ID,
            signer = official.signer,
            privateKey = official.privateKey,
            payloadSpecs = validPayloads.filterNot { it.first.endsWith(AudioOrtAtomicValidator.LIB_ORT_JNI) }
        )
        val partialBundle = BilpPackageVerifier.verify(partialFile, HOST_VERSION, registry)
        assertEquals(AudioOrtProviderState.HASH_MISMATCH, AudioOrtAtomicValidator.validateBundle(partialBundle, "arm64-v8a").state)

        // External self-signed signer cannot pass official validator
        val externalFile = tempFolder.newFile("audio-ort-external.bilp")
        writeV2Package(
            target = externalFile,
            pluginId = "org.thirdparty.audio",
            signer = external.signer,
            privateKey = external.privateKey,
            payloadSpecs = validPayloads,
            includeExternalSigner = true
        )
        val externalBundle = BilpPackageVerifier.verify(
            packageFile = externalFile,
            hostVersionCode = HOST_VERSION,
            signerRegistry = registry,
            allowExternalSelfSigned = true
        )
        assertEquals(AudioOrtProviderState.HASH_MISMATCH, AudioOrtAtomicValidator.validateBundle(externalBundle, "arm64-v8a").state)

        // Native load failure after entering init locks RESTART_REQUIRED
        val cacheRoot = File(tempFolder.root, "audio_cache")
        val failingProvider = BilpAudioOrtPluginProvider(
            bundle = validBundle,
            packageFile = validFile,
            pluginCacheRoot = cacheRoot,
            enforcePosixPermissions = false,
            managedAvailable = { false },
            modelLoader = { _, _, _ -> throw UnsatisfiedLinkError("simulated native init failure") }
        )
        assertEquals(AudioOrtProviderState.RESTART_REQUIRED, failingProvider.prepare(cacheRoot, "arm64-v8a"))
        assertEquals(AudioOrtProviderState.RESTART_REQUIRED, failingProvider.prepare(cacheRoot, "arm64-v8a"))

        // acquire()/release() must never block on prepare()'s heavy modelLoader lock
        val enteredLoader = java.util.concurrent.CountDownLatch(1)
        val allowLoaderFinish = java.util.concurrent.CountDownLatch(1)
        val nonBlockingCache = File(tempFolder.root, "audio_nonblocking_cache")
        val slowProvider = BilpAudioOrtPluginProvider(
            bundle = validBundle,
            packageFile = validFile,
            pluginCacheRoot = nonBlockingCache,
            enforcePosixPermissions = false,
            warmupOnLoad = false,
            managedAvailable = { false },
            modelLoader = { _, _, _ ->
                enteredLoader.countDown()
                assertTrue(allowLoaderFinish.await(5, java.util.concurrent.TimeUnit.SECONDS))
                object : com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.audio.AudioSpeechModel {
                    override fun infer(spectrum: FloatArray, caches: Array<FloatArray>): FloatArray = FloatArray(spectrum.size)
                    override fun close() {}
                }
            }
        )
        val prepareDone = java.util.concurrent.CountDownLatch(1)
        val prepareThread = Thread {
            try {
                assertEquals(AudioOrtProviderState.READY, slowProvider.prepare(nonBlockingCache, "arm64-v8a"))
            } finally {
                prepareDone.countDown()
            }
        }
        prepareThread.start()
        try {
            assertTrue(enteredLoader.await(5, java.util.concurrent.TimeUnit.SECONDS))
            val holder = Any()
            val acquireFinished = java.util.concurrent.CountDownLatch(1)
            Thread {
                assertNull(slowProvider.acquire(holder))
                slowProvider.release(holder)
                acquireFinished.countDown()
            }.start()
            assertTrue(
                "acquire()/release() must complete immediately while prepare() is loading",
                acquireFinished.await(1, java.util.concurrent.TimeUnit.SECONDS)
            )
        } finally {
            allowLoaderFinish.countDown()
            assertTrue(prepareDone.await(5, java.util.concurrent.TimeUnit.SECONDS))
        }

        // Bridge reports "not_installed" when plugin required & absent, never faking ready
        try {
            AudioSpeechProviderBridge.setRequirePluginProvider(true)
            AudioSpeechProviderBridge.install(null)
            assertEquals("not_installed", AudioRescueModel.status())
            assertNull(AudioRescueModel.acquire(Any()))
        } finally {
            AudioSpeechProviderBridge.resetForTest()
        }

        // Memory allocator falls back cleanly to DirectBuffer when mgmem is absent
        val (fallbackBuf, fallbackMode) = AudioMemoryAllocator.allocate(
            bytes = 256,
            managedAvailable = { false }
        )
        assertTrue(fallbackBuf.isDirect)
        assertEquals(AudioMemoryMode.DIRECT_BUFFER_FALLBACK, fallbackMode)

        val (managedBuf, managedMode) = AudioMemoryAllocator.allocate(
            bytes = 256,
            managedAvailable = { true },
            onManaged = { sz -> ByteBuffer.allocateDirect(sz) }
        )
        assertTrue(managedBuf.isDirect)
        assertEquals(AudioMemoryMode.MGMEM_MANAGED, managedMode)
    }

    @Test
    fun wave6RifeAtomicValidatorAndStrictQcomOneOfRouteSelection() {
        val official = createEcdsaSigner("official-rife")
        val registry = TrustedSignerRegistry(listOf(official.signer))
        val elf64Rife = TestElf16KbBuilder.buildElf64(16384L)
        val elf64Qcom = TestElf16KbBuilder.buildElf64WithSegments(listOf(16384L, 32768L))
        val mediaDex = byteArrayOf(0x64, 0x65, 0x78, 0x0a, 0x30, 0x33, 0x35, 0x00)
        val paramBytes = byteArrayOf(0x70, 0x61, 0x72, 0x61, 0x6d)
        val weightsBytes = byteArrayOf(0x77, 0x65, 0x69, 0x67, 0x68, 0x74, 0x73)

        val validPayloads = listOf(
            "payloads/$CAPABILITY_FRAME_INTERPOLATION/classes.dex" to Triple(CAPABILITY_FRAME_INTERPOLATION, null to BilpPayloadKind.DEX, mediaDex),
            "payloads/$CAPABILITY_FRAME_INTERPOLATION/arm64-v8a/$RIFE_SO_NAME" to Triple(CAPABILITY_FRAME_INTERPOLATION, "arm64-v8a" to BilpPayloadKind.NATIVE_LIB, elf64Rife),
            "payloads/$CAPABILITY_FRAME_INTERPOLATION/common/rife.param" to Triple(CAPABILITY_FRAME_INTERPOLATION, null to BilpPayloadKind.MODEL_ASSET, paramBytes),
            "payloads/$CAPABILITY_FRAME_INTERPOLATION/common/rife.weights" to Triple(CAPABILITY_FRAME_INTERPOLATION, null to BilpPayloadKind.MODEL_ASSET, weightsBytes)
        )

        val rifeFile = tempFolder.newFile("rife-valid.bilp")
        writeV2Package(
            target = rifeFile,
            pluginId = OFFICIAL_RIFE_PLUGIN_ID,
            signer = official.signer,
            privateKey = official.privateKey,
            payloadSpecs = validPayloads
        )
        val rifeBundle = BilpPackageVerifier.verify(rifeFile, HOST_VERSION, registry)

        assertTrue(FrameRifeAtomicValidator.validateBundle(rifeBundle, "arm64-v8a").valid)

        // ClassLoader mismatch fails closed with CLASSLOADER_MISMATCH
        val loaderA = object : ClassLoader(javaClass.classLoader) {}
        val loaderB = object : ClassLoader(javaClass.classLoader) {}
        val clMismatch = FrameRifeAtomicValidator.validateBundle(
            bundle = rifeBundle,
            runtimeAbi = "arm64-v8a",
            expectedAttachOwnerLoader = loaderA,
            actualMediaBindingLoader = loaderB
        )
        assertFalse(clMismatch.valid)
        assertEquals(FrameRifeProviderState.CLASSLOADER_MISMATCH, clMismatch.state)

        // Mixing libmeguviz_qcom_motion.so into RIFE Media payload must fail
        val mixedFile = tempFolder.newFile("rife-qcom-mixed.bilp")
        writeV2Package(
            target = mixedFile,
            pluginId = OFFICIAL_RIFE_PLUGIN_ID,
            signer = official.signer,
            privateKey = official.privateKey,
            payloadSpecs = validPayloads + (
                "payloads/$CAPABILITY_FRAME_INTERPOLATION/arm64-v8a/$QCOM_SO_NAME" to
                    Triple(CAPABILITY_FRAME_INTERPOLATION, "arm64-v8a" to BilpPayloadKind.NATIVE_LIB, elf64Qcom)
                )
        )
        val mixedBundle = BilpPackageVerifier.verify(mixedFile, HOST_VERSION, registry)
        assertEquals(FrameRifeProviderState.HASH_MISMATCH, FrameRifeAtomicValidator.validateBundle(mixedBundle, "arm64-v8a").state)

        // Strict ONE_OF QCOM -> RIFE route selection
        val cacheRoot = File(tempFolder.root, "rife_cache")
        val sharedBindingLoader = object : ClassLoader(javaClass.classLoader) {}
        val rifeProvider = BilpRifePluginProvider(
            bundle = rifeBundle,
            packageFile = rifeFile,
            pluginCacheRoot = cacheRoot,
            enforcePosixPermissions = false,
            expectedAttachOwnerLoader = sharedBindingLoader,
            bindingLoaderResolver = { sharedBindingLoader }
        )

        // 1. QCOM succeeds -> ZERO RIFE preparation / materialization
        val qcomWin = FrameRouteSelectionCoordinator.selectRoute(
            strategy = FramePlaybackRoutes.Strategy.Auto,
            tryQcom = { true },
            runtimeAbi = "arm64-v8a",
            rifeProvider = rifeProvider
        )
        assertEquals(FrameRouteSelectionCoordinator.SelectedRoute.QCOM, qcomWin.route)
        assertFalse(qcomWin.rifePrepared)
        assertEquals(0, rifeProvider.materializeCount)
        assertFalse("QCOM route must not materialize RIFE cache dir", File(cacheRoot, "rife_frame_plugin").exists())

        // 2. QCOM fails -> lazily materializes RIFE once for current ABI
        val rifeFallback = FrameRouteSelectionCoordinator.selectRoute(
            strategy = FramePlaybackRoutes.Strategy.Auto,
            tryQcom = { false },
            runtimeAbi = "arm64-v8a",
            rifeProvider = rifeProvider
        )
        assertEquals(FrameRouteSelectionCoordinator.SelectedRoute.RIFE_PLUGIN, rifeFallback.route)
        assertTrue(rifeFallback.rifePrepared)
        assertEquals(FrameRifeProviderState.READY, rifeFallback.rifeState)
        assertEquals(1, rifeProvider.materializeCount)

        // 3. Missing RIFE plugin -> ORIGINAL_NOT_INSTALLED
        val missingRife = FrameRouteSelectionCoordinator.selectRoute(
            strategy = FramePlaybackRoutes.Strategy.Auto,
            tryQcom = { false },
            runtimeAbi = "arm64-v8a",
            rifeProvider = null,
            requireRifePlugin = true
        )
        assertEquals(FrameRouteSelectionCoordinator.SelectedRoute.ORIGINAL_NOT_INSTALLED, missingRife.route)
        assertEquals(FrameRifeProviderState.NOT_INSTALLED, missingRife.rifeState)

        // 4. Dual-capability package keeps QCOM and RIFE strictly isolated
        val elf64Window = TestElf16KbBuilder.buildElf64(16384L)
        val dualPayloads = validPayloads + listOf(
            "payloads/$CAPABILITY_FRAME_QCOM/qcom.dex" to Triple(CAPABILITY_FRAME_QCOM, null to BilpPayloadKind.DEX, mediaDex),
            "payloads/$CAPABILITY_FRAME_QCOM/arm64-v8a/$QCOM_SO_NAME" to Triple(CAPABILITY_FRAME_QCOM, "arm64-v8a" to BilpPayloadKind.NATIVE_LIB, elf64Qcom),
            "payloads/$CAPABILITY_FRAME_QCOM/arm64-v8a/$FRAME_WINDOW_SO_NAME" to Triple(CAPABILITY_FRAME_QCOM, "arm64-v8a" to BilpPayloadKind.NATIVE_LIB, elf64Window)
        )
        val dualFile = tempFolder.newFile("rife-dual-capabilities.bilp")
        writeV2Package(
            target = dualFile,
            pluginId = OFFICIAL_RIFE_PLUGIN_ID,
            signer = official.signer,
            privateKey = official.privateKey,
            payloadSpecs = dualPayloads
        )
        val dualBundle = BilpPackageVerifier.verify(dualFile, HOST_VERSION, registry)
        assertTrue(FrameQcomAtomicValidator.validateBundle(dualBundle, "arm64-v8a").valid)
        assertTrue(FrameRifeAtomicValidator.validateBundle(dualBundle, "arm64-v8a").valid)

        // Mixing RIFE .so into CAPABILITY_FRAME_QCOM must fail closed
        val qcomPollutedFile = tempFolder.newFile("rife-qcom-polluted.bilp")
        writeV2Package(
            target = qcomPollutedFile,
            pluginId = OFFICIAL_RIFE_PLUGIN_ID,
            signer = official.signer,
            privateKey = official.privateKey,
            payloadSpecs = dualPayloads + (
                "payloads/$CAPABILITY_FRAME_QCOM/arm64-v8a/$RIFE_SO_NAME" to
                    Triple(CAPABILITY_FRAME_QCOM, "arm64-v8a" to BilpPayloadKind.NATIVE_LIB, elf64Rife)
                )
        )
        val qcomPollutedBundle = BilpPackageVerifier.verify(qcomPollutedFile, HOST_VERSION, registry)
        assertEquals(FrameRifeProviderState.HASH_MISMATCH, FrameQcomAtomicValidator.validateBundle(qcomPollutedBundle, "arm64-v8a").state)

        // Preparing QCOM never materializes RIFE binaries or weights
        val dualCacheRoot = File(tempFolder.root, "dual_cache")
        val qcomOnlyProvider = BilpRifePluginProvider(
            bundle = dualBundle,
            packageFile = dualFile,
            pluginCacheRoot = dualCacheRoot,
            enforcePosixPermissions = false,
            expectedAttachOwnerLoader = sharedBindingLoader,
            bindingLoaderResolver = { sharedBindingLoader }
        )
        qcomOnlyProvider.prepareQcom("arm64-v8a")
        assertEquals(1, qcomOnlyProvider.qcomMaterializeCount)
        assertEquals(0, qcomOnlyProvider.materializeCount)
        assertTrue("QCOM preparation must materialize QCOM library", dualCacheRoot.walkTopDown().any { it.name == QCOM_SO_NAME })
        assertTrue(
            "QCOM preparation must not materialize RIFE libraries or weights",
            dualCacheRoot.walkTopDown().none { it.name == RIFE_SO_NAME || it.name == "rife.param" || it.name == "rife.weights" }
        )
    }

    @Test
    fun wave6QcomDeferredPerSoTrackingAndRestartLockBoundaries() {
        val official = createEcdsaSigner("official-rife-tracking")
        val registry = TrustedSignerRegistry(listOf(official.signer))
        val mediaDex = byteArrayOf(0x64, 0x65, 0x78, 0x0a, 0x30, 0x33, 0x35, 0x00, 0x44, 0x55)
        val elf64Rife = TestElf16KbBuilder.buildElf64(16384L)
        val elf64Qcom = TestElf16KbBuilder.buildElf64WithSegments(listOf(16384L, 32768L))
        val elf64Window = TestElf16KbBuilder.buildElf64WithSegments(listOf(16384L, 32768L, 49152L))
        val otherSha = "f".repeat(64)

        val dualPayloads = listOf(
            "payloads/$CAPABILITY_FRAME_INTERPOLATION/media.dex" to Triple(CAPABILITY_FRAME_INTERPOLATION, null to BilpPayloadKind.DEX, mediaDex),
            "payloads/$CAPABILITY_FRAME_INTERPOLATION/arm64-v8a/$RIFE_SO_NAME" to Triple(CAPABILITY_FRAME_INTERPOLATION, "arm64-v8a" to BilpPayloadKind.NATIVE_LIB, elf64Rife),
            "payloads/$CAPABILITY_FRAME_INTERPOLATION/common/rife.param" to Triple(CAPABILITY_FRAME_INTERPOLATION, null to BilpPayloadKind.MODEL_ASSET, "param".toByteArray()),
            "payloads/$CAPABILITY_FRAME_INTERPOLATION/common/rife.weights" to Triple(CAPABILITY_FRAME_INTERPOLATION, null to BilpPayloadKind.MODEL_ASSET, "weights".toByteArray()),
            "payloads/$CAPABILITY_FRAME_QCOM/qcom.dex" to Triple(CAPABILITY_FRAME_QCOM, null to BilpPayloadKind.DEX, mediaDex),
            "payloads/$CAPABILITY_FRAME_QCOM/arm64-v8a/$QCOM_SO_NAME" to Triple(CAPABILITY_FRAME_QCOM, "arm64-v8a" to BilpPayloadKind.NATIVE_LIB, elf64Qcom),
            "payloads/$CAPABILITY_FRAME_QCOM/arm64-v8a/$FRAME_WINDOW_SO_NAME" to Triple(CAPABILITY_FRAME_QCOM, "arm64-v8a" to BilpPayloadKind.NATIVE_LIB, elf64Window)
        )
        val dualFile = tempFolder.newFile("rife-deferred-tracking.bilp")
        writeV2Package(
            target = dualFile,
            pluginId = OFFICIAL_RIFE_PLUGIN_ID,
            signer = official.signer,
            privateKey = official.privateKey,
            payloadSpecs = dualPayloads
        )
        val dualBundle = BilpPackageVerifier.verify(dualFile, HOST_VERSION, registry)
        val qcomNativeEntries = dualBundle.payloadIndex
            ?.entriesFor(CAPABILITY_FRAME_QCOM, "arm64-v8a")
            ?.filter { it.kind == BilpPayloadKind.NATIVE_LIB }
            .orEmpty()
        assertEquals(2, qcomNativeEntries.size)

        SharedNativeLibraryStore.resetForTest()
        MediaPluginUiStatus.resetLocalFrameProbeCacheForTest()
        try {
            val cacheRoot = File(tempFolder.root, "deferred_qcom_cache")
            val provider = BilpRifePluginProvider(
                bundle = dualBundle,
                packageFile = dualFile,
                pluginCacheRoot = cacheRoot,
                enforcePosixPermissions = false
            )
            val probeStore = SharedNativeLibraryStore(File(cacheRoot, "shared_native"))

            // 1. Failing prepareQcom (missing FrameQcomPluginFactory in synthetic DEX) records FAILED,
            // never locks RESTART_REQUIRED, and never prematurely marks native libs loaded.
            assertNull(provider.prepareQcom("arm64-v8a"))
            assertEquals(FrameRifeProviderState.FAILED, provider.qcomStatus())
            assertTrue(
                "Expected sanitized qcom_prepare error, got ${provider.lastQcomError()}",
                provider.lastQcomError()?.startsWith("qcom_prepare:") == true
            )
            assertNull(probeStore.checkProcessConflict("arm64-v8a", FRAME_WINDOW_SO_NAME, otherSha))
            assertNull(probeStore.checkProcessConflict("arm64-v8a", QCOM_SO_NAME, otherSha))

            // 2. TrackingPluginFrameQcomFactory marks each .so ONLY after its actual native path succeeds.
            var qcomAvailableResult = false
            var probeAction: () -> Long = { (0x5143L shl 32) or 3L }
            val fakeDelegate = object : PluginFrameQcomFactory {
                override fun probeSurfaceExtent(surface: Any): IntArray? = null
                override fun probeGpuCapabilities(): Long = probeAction()
                override fun isQcomAvailable(): Boolean = qcomAvailableResult
                override fun openQcomWindow(
                    width: Int,
                    height: Int,
                    asyncReadback: Boolean,
                    useAhb: Boolean
                ): PluginFrameWindowBackend = throw UnsupportedOperationException("unused")
            }

            val trackingCls = BilpRifePluginProvider::class.java.declaredClasses
                .first { it.simpleName == "TrackingPluginFrameQcomFactory" }
            val trackingCtor = trackingCls.getDeclaredConstructor(
                BilpRifePluginProvider::class.java,
                PluginFrameQcomFactory::class.java,
                String::class.java,
                List::class.java
            ).apply { isAccessible = true }
            val tracking = trackingCtor.newInstance(
                provider,
                fakeDelegate,
                "arm64-v8a",
                qcomNativeEntries
            ) as PluginFrameQcomFactory

            val cachedField = BilpRifePluginProvider::class.java.getDeclaredField("cachedQcomFactory")
                .apply { isAccessible = true }
            val stateField = BilpRifePluginProvider::class.java.getDeclaredField("currentQcomState")
                .apply { isAccessible = true }
            cachedField.set(provider, tracking)
            stateField.set(provider, FrameRifeProviderState.READY)

            // Before any call on tracking: neither .so is marked loaded.
            assertNull(probeStore.checkProcessConflict("arm64-v8a", FRAME_WINDOW_SO_NAME, otherSha))
            assertNull(probeStore.checkProcessConflict("arm64-v8a", QCOM_SO_NAME, otherSha))

            // probeGpuCapabilities() succeeds -> marks ONLY libbil_frame_window.so, NOT libmeguviz_qcom_motion.so.
            assertEquals((0x5143L shl 32) or 3L, tracking.probeGpuCapabilities())
            assertNotNull(
                "libbil_frame_window.so must be marked loaded after probeGpuCapabilities succeeds",
                probeStore.checkProcessConflict("arm64-v8a", FRAME_WINDOW_SO_NAME, otherSha)
            )
            assertNull(
                "libmeguviz_qcom_motion.so must remain unmarked until QCOM motion native loads",
                probeStore.checkProcessConflict("arm64-v8a", QCOM_SO_NAME, otherSha)
            )

            // isQcomAvailable() == false -> still must not mark libmeguviz_qcom_motion.so.
            assertFalse(tracking.isQcomAvailable())
            assertNull(probeStore.checkProcessConflict("arm64-v8a", QCOM_SO_NAME, otherSha))

            // isQcomAvailable() == true -> now marks libmeguviz_qcom_motion.so.
            qcomAvailableResult = true
            assertTrue(tracking.isQcomAvailable())
            assertNotNull(
                "libmeguviz_qcom_motion.so must be marked loaded once isQcomAvailable returns true",
                probeStore.checkProcessConflict("arm64-v8a", QCOM_SO_NAME, otherSha)
            )

            // Non-LinkageError failure records error but does NOT lock qcomRestartLocked or null out factory.
            probeAction = { throw IllegalStateException("transient_vk_error") }
            assertThrows(IllegalStateException::class.java) { tracking.probeGpuCapabilities() }
            assertEquals("qcom_gpu_probe:IllegalStateException", provider.lastQcomError())
            assertEquals(FrameRifeProviderState.READY, provider.qcomStatus())
            assertNotNull(provider.qcomFactoryOrNull())

            // Wrapped LinkageError permanently locks qcomRestartLocked and hides qcomFactoryOrNull().
            probeAction = { throw RuntimeException("jni_wrap", UnsatisfiedLinkError("already opened by ClassLoader")) }
            assertThrows(RuntimeException::class.java) { tracking.probeGpuCapabilities() }
            assertEquals(FrameRifeProviderState.RESTART_REQUIRED, provider.qcomStatus())
            assertEquals("qcom_gpu_probe:UnsatisfiedLinkError", provider.lastQcomError())
            assertNull("Restart-locked provider must stop vending cachedQcomFactory", provider.qcomFactoryOrNull())
        } finally {
            SharedNativeLibraryStore.resetForTest()
            MediaPluginUiStatus.resetLocalFrameProbeCacheForTest()
        }
    }

    @Test
    fun bootstrapStreamsPackageFileBindsMediaHandlerAndUnregistersOnUnload() {
        val official = createEcdsaSigner("official-bootstrap")
        val registry = TrustedSignerRegistry(listOf(official.signer))
        val elfOrt = TestElf16KbBuilder.buildElf64(16384L)
        val elfOrtJni = TestElf16KbBuilder.buildElf64WithSegments(listOf(16384L, 16384L))
        val modelBytes = byteArrayOf(9, 8, 7, 6)
        val dexBytes = byteArrayOf(0x64, 0x65, 0x78, 0x0a, 0x30, 0x33, 0x35, 0x00)
        val payloads = listOf(
            "payloads/$CAPABILITY_AUDIO_ORT/audio_ort.dex" to Triple(CAPABILITY_AUDIO_ORT, null to BilpPayloadKind.DEX, dexBytes),
            "payloads/$CAPABILITY_AUDIO_ORT/arm64-v8a/${AudioOrtAtomicValidator.LIB_ORT}" to Triple(CAPABILITY_AUDIO_ORT, "arm64-v8a" to BilpPayloadKind.NATIVE_LIB, elfOrt),
            "payloads/$CAPABILITY_AUDIO_ORT/arm64-v8a/${AudioOrtAtomicValidator.LIB_ORT_JNI}" to Triple(CAPABILITY_AUDIO_ORT, "arm64-v8a" to BilpPayloadKind.NATIVE_LIB, elfOrtJni),
            "payloads/$CAPABILITY_AUDIO_ORT/common/${AudioOrtAtomicValidator.MODEL_NAME}" to Triple(CAPABILITY_AUDIO_ORT, null to BilpPayloadKind.MODEL_ASSET, modelBytes)
        )

        val pkgFile = tempFolder.newFile("bootstrap-audio-ort.bilp")
        writeV2Package(
            target = pkgFile,
            pluginId = OFFICIAL_AUDIO_ORT_PLUGIN_ID,
            signer = official.signer,
            privateKey = official.privateKey,
            payloadSpecs = payloads,
            entryClass = Wave6BootstrapMediaPlugin::class.java.name
        )
        val pkgBytes = pkgFile.readBytes()
        val indexEntry = PluginIndexEntry(
            pluginId = OFFICIAL_AUDIO_ORT_PLUGIN_ID,
            versionCode = 1,
            versionName = "1.0.0",
            tier = PluginTier.SIGNED_CODE,
            enabled = true,
            packageSha256 = sha256Hex(pkgBytes),
            publicKeySha256 = official.signer.publicKeySha256,
            permissions = setOf(PluginPermission.L2_ADAPT_AND_HOOK, PluginPermission.L3_NATIVE_OR_PRIVILEGED)
        )
        val indexDoc = PluginIndexDocument(revision = 1L, entries = listOf(indexEntry))
        val indexJson = PluginIndexCodec.encodeJson(indexDoc)
        val indexDigest = PluginIndexCodec.canonicalDigest(indexDoc)

        val cacheRoot = tempFolder.newFolder("bootstrap_cache")
        var streamFileCalls = 0
        var fetchBytesCalls = 0
        val source = object : PluginPackageSource {
            override fun fetchIndexJson(): String = indexJson
            override fun fetchPackageBytes(entry: PluginIndexEntry): ByteArray? {
                fetchBytesCalls++
                return null
            }
            override fun fetchPackageFile(entry: PluginIndexEntry, cacheDir: File): File {
                streamFileCalls++
                assertEquals(cacheRoot, cacheDir)
                return pkgFile
            }
        }

        val boundIds = mutableListOf<String>()
        val unregistered = mutableListOf<String>()
        val runtime = TierCPluginRuntime(
            bootLedger = PluginBootLedger(InMemoryBootLedgerStore()),
            classLoaderFactory = { manifest, _, parent -> Wave6BootstrapLoader(manifest.entryClass!!, parent) }
        )
        val result = PluginBootstrap.bootstrap(
            pluginIndexDigest = indexDigest,
            hostVersionCode = HOST_VERSION,
            hostAppInfo = HostAppInfo("tv.danmaku.bili", HOST_VERSION, "9.21.0", "tv.danmaku.bili", "arm64-v8a"),
            themeSnapshot = THEME_SNAPSHOT,
            hostClassLoader = javaClass.classLoader,
            source = source,
            tierBRuntime = TierBPluginRuntime(ContentFilterPipeline()),
            tierCRuntime = runtime,
            signerRegistry = registry,
            diagnosticsSink = null,
            cacheDir = cacheRoot,
            mediaPluginBinder = { bundle, file, cache ->
                assertEquals(pkgFile, file)
                assertEquals(cacheRoot, cache)
                boundIds += bundle.manifest.id
                AutoCloseable { unregistered += bundle.manifest.id }
            }
        )

        assertEquals(PluginBootstrapStatus.SUCCEEDED, result.status)
        assertEquals(1, streamFileCalls)
        assertEquals(0, fetchBytesCalls)
        assertEquals(listOf(OFFICIAL_AUDIO_ORT_PLUGIN_ID), boundIds)
        assertTrue(unregistered.isEmpty())

        assertTrue(runtime.unload(OFFICIAL_AUDIO_ORT_PLUGIN_ID))
        assertEquals(listOf(OFFICIAL_AUDIO_ORT_PLUGIN_ID), unregistered)
    }

    @Test
    fun offlinePluginCacheSupportsFrozenProviderWithoutFalseQuarantineAndEnforcesGates() {
        val official = createEcdsaSigner("official-offline-cache")
        val registry = TrustedSignerRegistry(listOf(official.signer))
        val audioDex = byteArrayOf(0x64, 0x65, 0x78, 0x0a, 0x30, 0x33, 0x35, 0x00)
        val elfOrt = TestElf16KbBuilder.buildElf64(16384L)
        val pkgFile = tempFolder.newFile("audio-ort-offline.bilp")
        writeV2Package(
            target = pkgFile,
            pluginId = OFFICIAL_AUDIO_ORT_PLUGIN_ID,
            signer = official.signer,
            privateKey = official.privateKey,
            entryClass = Wave6BootstrapMediaPlugin::class.java.name,
            payloadSpecs = listOf(
                "payloads/$CAPABILITY_AUDIO_ORT/audio_ort.dex" to Triple(CAPABILITY_AUDIO_ORT, null to BilpPayloadKind.DEX, audioDex),
                "payloads/$CAPABILITY_AUDIO_ORT/arm64-v8a/${AudioOrtAtomicValidator.LIB_ORT}" to Triple(CAPABILITY_AUDIO_ORT, "arm64-v8a" to BilpPayloadKind.NATIVE_LIB, elfOrt)
            )
        )
        val pkgBytes = pkgFile.readBytes()
        val pkgSha = sha256Hex(pkgBytes)
        val cacheRoot = tempFolder.newFolder("offline_cache_root")

        val entry = PluginIndexEntry(
            pluginId = OFFICIAL_AUDIO_ORT_PLUGIN_ID,
            versionCode = 1,
            versionName = "1.0.0",
            tier = PluginTier.SIGNED_CODE,
            enabled = true,
            packageSha256 = pkgSha,
            publicKeySha256 = official.signer.publicKeySha256,
            permissions = setOf(PluginPermission.L2_ADAPT_AND_HOOK, PluginPermission.L3_NATIVE_OR_PRIVILEGED),
            targetProcesses = listOf(PluginProcessScope.MAIN.name, PluginProcessScope.IJK_SERVICE.name)
        )
        val indexDoc = PluginIndexDocument(revision = 7L, entries = listOf(entry))
        val indexJson = PluginIndexCodec.encodeJson(indexDoc)
        val indexDigest = PluginIndexCodec.canonicalDigest(indexDoc)
        val onlineSettings = JSONObject()
            .put("plg.$OFFICIAL_AUDIO_ORT_PLUGIN_ID.enabled_flag", true)
            .put("plg.$OFFICIAL_AUDIO_ORT_PLUGIN_ID.threshold", 3)
            .put("non_plugin_secret", "must_not_persist")
            .toString()

        // 1. Online bootstrap caches index.json, filtered plg.* settings.json, and verified .bilp file.
        val onlineSource = object : PluginPackageSource {
            override fun fetchIndexJson(): String = indexJson
            override fun fetchSettingsJson(): String = onlineSettings
            override fun fetchPackageBytes(entry: PluginIndexEntry): ByteArray = pkgBytes
        }
        val runtime1 = TierCPluginRuntime(
            bootLedger = PluginBootLedger(InMemoryBootLedgerStore()),
            classLoaderFactory = { manifest, _, parent -> Wave6BootstrapLoader(manifest.entryClass!!, parent) }
        )
        val onlineResult = PluginBootstrap.bootstrap(
            pluginIndexDigest = indexDigest,
            hostVersionCode = HOST_VERSION,
            hostAppInfo = HostAppInfo("tv.danmaku.bili", HOST_VERSION, "9.24.0", "tv.danmaku.bili", "arm64-v8a"),
            themeSnapshot = THEME_SNAPSHOT,
            hostClassLoader = javaClass.classLoader,
            source = onlineSource,
            tierBRuntime = TierBPluginRuntime(ContentFilterPipeline()),
            tierCRuntime = runtime1,
            signerRegistry = registry,
            diagnosticsSink = null,
            cacheDir = cacheRoot,
            mediaPluginBinder = { _, _, _ -> AutoCloseable {} }
        )
        assertEquals(PluginBootstrapStatus.SUCCEEDED, onlineResult.status)
        assertFalse(onlineResult.offlineCacheUsed)
        assertTrue(File(cacheRoot, PluginBootstrap.CACHED_INDEX_FILE).isFile)
        val cachedSettingsFile = File(cacheRoot, PluginBootstrap.CACHED_SETTINGS_FILE)
        assertTrue(cachedSettingsFile.isFile)
        assertFalse(cachedSettingsFile.readText().contains("non_plugin_secret"))
        runtime1.unloadAll()

        // 2. Offline bootstrap (provider tombstone-frozen returning null) succeeds from local verified cache.
        val frozenSource = object : PluginPackageSource {
            override fun fetchIndexJson(): String? = null
            override fun fetchSettingsJson(): String? = null
            override fun fetchPackageBytes(entry: PluginIndexEntry): ByteArray? = null
        }
        val runtime2 = TierCPluginRuntime(
            bootLedger = PluginBootLedger(InMemoryBootLedgerStore()),
            classLoaderFactory = { manifest, _, parent -> Wave6BootstrapLoader(manifest.entryClass!!, parent) }
        )
        val offlineResult = PluginBootstrap.bootstrap(
            pluginIndexDigest = indexDigest,
            hostVersionCode = HOST_VERSION,
            hostAppInfo = HostAppInfo("tv.danmaku.bili", HOST_VERSION, "9.24.0", "tv.danmaku.bili", "arm64-v8a"),
            themeSnapshot = THEME_SNAPSHOT,
            hostClassLoader = javaClass.classLoader,
            source = frozenSource,
            tierBRuntime = TierBPluginRuntime(ContentFilterPipeline()),
            tierCRuntime = runtime2,
            signerRegistry = registry,
            diagnosticsSink = null,
            cacheDir = cacheRoot,
            mediaPluginBinder = { _, _, _ -> AutoCloseable {} }
        )
        assertEquals(PluginBootstrapStatus.SUCCEEDED, offlineResult.status)
        assertTrue(offlineResult.offlineCacheUsed)
        assertEquals(listOf(OFFICIAL_AUDIO_ORT_PLUGIN_ID), offlineResult.activeTierCIds)
        runtime2.unloadAll()

        // 3. Offline digest mismatch returns INDEX_UNAVAILABLE and MUST NOT emit QUARANTINED / SIGNATURE_MISMATCH.
        val diagStatuses = mutableListOf<Pair<PluginRuntimeStatus, PluginQuarantineReason?>>()
        val mismatchResult = PluginBootstrap.bootstrap(
            pluginIndexDigest = "0".repeat(64),
            hostVersionCode = HOST_VERSION,
            hostAppInfo = HostAppInfo("tv.danmaku.bili", HOST_VERSION, "9.24.0", "tv.danmaku.bili", "arm64-v8a"),
            themeSnapshot = THEME_SNAPSHOT,
            hostClassLoader = javaClass.classLoader,
            source = frozenSource,
            tierBRuntime = TierBPluginRuntime(ContentFilterPipeline()),
            tierCRuntime = TierCPluginRuntime(bootLedger = PluginBootLedger(InMemoryBootLedgerStore())),
            signerRegistry = registry,
            diagnosticsSink = PluginDiagnosticSink { _, _, status, reason, _, _ -> diagStatuses += status to reason },
            cacheDir = cacheRoot
        )
        assertEquals(PluginBootstrapStatus.INDEX_UNAVAILABLE, mismatchResult.status)
        assertTrue(mismatchResult.offlineCacheUsed)
        assertTrue(diagStatuses.isEmpty())

        // 4. Multi-process partial cache offline: missing .bilp skips transiently without calling quarantineEntry(INVALID_PACKAGE).
        val partialCacheRoot = tempFolder.newFolder("partial_offline_root")
        assertTrue(PluginBootstrap.persistCachedJsonAtomically(partialCacheRoot, PluginBootstrap.CACHED_INDEX_FILE, indexJson))
        val partialResult = PluginBootstrap.bootstrap(
            pluginIndexDigest = indexDigest,
            hostVersionCode = HOST_VERSION,
            hostAppInfo = HostAppInfo("tv.danmaku.bili", HOST_VERSION, "9.24.0", "tv.danmaku.bili", "arm64-v8a"),
            themeSnapshot = THEME_SNAPSHOT,
            hostClassLoader = javaClass.classLoader,
            source = frozenSource,
            tierBRuntime = TierBPluginRuntime(ContentFilterPipeline()),
            tierCRuntime = TierCPluginRuntime(bootLedger = PluginBootLedger(InMemoryBootLedgerStore())),
            signerRegistry = registry,
            diagnosticsSink = PluginDiagnosticSink { _, _, status, reason, _, _ -> diagStatuses += status to reason },
            cacheDir = partialCacheRoot
        )
        assertEquals(PluginBootstrapStatus.INDEX_UNAVAILABLE, partialResult.status)
        assertTrue(partialResult.quarantined.isEmpty())
        assertEquals(listOf(OFFICIAL_AUDIO_ORT_PLUGIN_ID), partialResult.offlineMissingPluginIds)
        assertTrue(diagStatuses.isEmpty())

        // 5. Official v2 payload plugin whose mediaPluginBinder returns null is unloaded and quarantined instead of ACTIVE.
        val runtimeNullBind = TierCPluginRuntime(
            bootLedger = PluginBootLedger(InMemoryBootLedgerStore()),
            classLoaderFactory = { manifest, _, parent -> Wave6BootstrapLoader(manifest.entryClass!!, parent) }
        )
        val nullBindResult = PluginBootstrap.bootstrap(
            pluginIndexDigest = indexDigest,
            hostVersionCode = HOST_VERSION,
            hostAppInfo = HostAppInfo("tv.danmaku.bili", HOST_VERSION, "9.24.0", "tv.danmaku.bili", "arm64-v8a"),
            themeSnapshot = THEME_SNAPSHOT,
            hostClassLoader = javaClass.classLoader,
            source = frozenSource,
            tierBRuntime = TierBPluginRuntime(ContentFilterPipeline()),
            tierCRuntime = runtimeNullBind,
            signerRegistry = registry,
            diagnosticsSink = null,
            cacheDir = cacheRoot,
            mediaPluginBinder = { _, _, _ -> null }
        )
        assertEquals(PluginBootstrapStatus.PARTIAL_QUARANTINED, nullBindResult.status)
        assertTrue(nullBindResult.activeTierCIds.isEmpty())
        assertEquals(PluginQuarantineReason.API_LEVEL_INCOMPATIBLE, nullBindResult.quarantined[OFFICIAL_AUDIO_ORT_PLUGIN_ID])
        assertFalse(runtimeNullBind.isActive(OFFICIAL_AUDIO_ORT_PLUGIN_ID))

        // 6. HostPluginPackageCache.deleteCachedMetadataFiles cleans index.json & settings.json even without packages/ dir.
        val metaOnlyRoot = tempFolder.newFolder("meta_only_root")
        assertTrue(PluginBootstrap.persistCachedJsonAtomically(metaOnlyRoot, PluginBootstrap.CACHED_INDEX_FILE, indexJson))
        assertTrue(PluginBootstrap.persistCachedJsonAtomically(metaOnlyRoot, PluginBootstrap.CACHED_SETTINGS_FILE, "{}"))
        HostPluginPackageCache.deleteCachedMetadataFiles(metaOnlyRoot)
        assertFalse(File(metaOnlyRoot, PluginBootstrap.CACHED_INDEX_FILE).exists())
        assertFalse(File(metaOnlyRoot, PluginBootstrap.CACHED_SETTINGS_FILE).exists())
    }

    @Test
    fun mandatoryCapabilityAndMinModuleVersionCodeGatesBlockIncompatiblePlugins() {
        val official = createEcdsaSigner("official-compat-gate")
        val registry = TrustedSignerRegistry(listOf(official.signer))
        val audioDex = byteArrayOf(0x64, 0x65, 0x78, 0x0a, 0x30, 0x33, 0x35, 0x00)
        val elfOrt = TestElf16KbBuilder.buildElf64(16384L)
        val repoRoot = tempFolder.newFolder("compat_gate_repo")
        val repo = PluginRepository(repoRoot, signerRegistry = registry, enforcePosixPermissions = false)

        // Mandatory unknown capability -> blocked in preview, rejected in repository, quarantined in runtime.
        val unknownCapFile = tempFolder.newFile("unknown-cap.bilp")
        writeV2Package(
            target = unknownCapFile,
            pluginId = OFFICIAL_AUDIO_ORT_PLUGIN_ID,
            signer = official.signer,
            privateKey = official.privateKey,
            entryClass = Wave6BootstrapMediaPlugin::class.java.name,
            requiresJson = JSONArray().put(
                JSONObject().put("capabilityId", "host.future.nonexistent").put("optional", false)
            ),
            payloadSpecs = listOf(
                "payloads/$CAPABILITY_AUDIO_ORT/audio_ort.dex" to Triple(CAPABILITY_AUDIO_ORT, null to BilpPayloadKind.DEX, audioDex),
                "payloads/$CAPABILITY_AUDIO_ORT/arm64-v8a/${AudioOrtAtomicValidator.LIB_ORT}" to Triple(CAPABILITY_AUDIO_ORT, "arm64-v8a" to BilpPayloadKind.NATIVE_LIB, elfOrt)
            )
        )
        val capPreview = PluginInstallPreviewCoordinator.inspectPackageFile(
            packageFile = unknownCapFile,
            hostVersionCode = HOST_VERSION,
            repo = repo,
            signerRegistry = registry
        ).getOrThrow()
        assertEquals(PluginInstallRejectReason.UNSUPPORTED_CAPABILITY, capPreview.blockedReason)
        val capInstallErr = repo.installWithPolicy(unknownCapFile, HOST_VERSION).exceptionOrNull()
        assertTrue(capInstallErr is PluginInstallRejectedException)
        assertEquals(PluginInstallRejectReason.UNSUPPORTED_CAPABILITY, (capInstallErr as PluginInstallRejectedException).rejectReason)

        val verifiedUnknownCap = BilpPackageVerifier.verify(unknownCapFile, HOST_VERSION, registry)
        val runtime = TierCPluginRuntime(
            bootLedger = PluginBootLedger(InMemoryBootLedgerStore()),
            classLoaderFactory = { manifest, _, parent -> Wave6BootstrapLoader(manifest.entryClass!!, parent) }
        )
        val diag = mutableListOf<PluginQuarantineReason?>()
        assertNull(
            runtime.activate(
                bundle = verifiedUnknownCap,
                packageFile = unknownCapFile,
                hostAppInfo = HostAppInfo("tv.danmaku.bili", HOST_VERSION, "9.24.0", "tv.danmaku.bili", "arm64-v8a"),
                themeSnapshot = THEME_SNAPSHOT,
                hostClassLoader = javaClass.classLoader,
                diagnosticsSink = PluginDiagnosticSink { _, _, _, reason, _, _ -> diag += reason }
            )
        )
        assertEquals(listOf(PluginQuarantineReason.API_LEVEL_INCOMPATIBLE), diag)

        // minModuleVersionCode > current module version -> blocked in preview, rejected in verifier & runtime.
        val highModuleVerFile = tempFolder.newFile("high-module-ver.bilp")
        writeV2Package(
            target = highModuleVerFile,
            pluginId = OFFICIAL_AUDIO_ORT_PLUGIN_ID,
            signer = official.signer,
            privateKey = official.privateKey,
            entryClass = Wave6BootstrapMediaPlugin::class.java.name,
            minModuleVersionCode = 999_999L,
            payloadSpecs = listOf(
                "payloads/$CAPABILITY_AUDIO_ORT/audio_ort.dex" to Triple(CAPABILITY_AUDIO_ORT, null to BilpPayloadKind.DEX, audioDex),
                "payloads/$CAPABILITY_AUDIO_ORT/arm64-v8a/${AudioOrtAtomicValidator.LIB_ORT}" to Triple(CAPABILITY_AUDIO_ORT, "arm64-v8a" to BilpPayloadKind.NATIVE_LIB, elfOrt)
            )
        )
        val verPreview = PluginInstallPreviewCoordinator.inspectPackageFile(
            packageFile = highModuleVerFile,
            hostVersionCode = HOST_VERSION,
            repo = repo,
            signerRegistry = registry,
            moduleVersionCode = 27L
        ).getOrThrow()
        assertEquals(PluginInstallRejectReason.MODULE_VERSION_INCOMPATIBLE, verPreview.blockedReason)
        assertTrue(
            runCatching {
                BilpPackageVerifier.verify(highModuleVerFile, HOST_VERSION, registry, moduleVersionCode = 27L)
            }.exceptionOrNull() is BilpVerifyException
        )
        val verifiedWhenNewEnough = BilpPackageVerifier.verify(highModuleVerFile, HOST_VERSION, registry, moduleVersionCode = 999_999L)
        assertEquals(999_999L, verifiedWhenNewEnough.minModuleVersionCode)

        // Tier B mandatory unknown capability must be blocked at both TierBPluginRuntime and PluginBootstrap,
        // while unknown optional capability remains allowed.
        val tierBMandatoryUnknown = VerifiedBilpBundle(
            manifest = PluginManifest(
                id = "com.test.tierb.mandatory.unknown",
                versionCode = 1,
                versionName = "1.0.0",
                displayName = "TierB Mandatory Unknown",
                tier = PluginTier.DECLARATIVE_BUNDLE,
                permissions = setOf(PluginPermission.L0_DATA_ONLY),
                requires = listOf(
                    PluginCapabilityRequirement(
                        capabilityId = "host.future.tierb.required",
                        versionRange = CapabilityVersionRange(1, 1),
                        accessMode = PluginCapabilityAccessMode.OBSERVE,
                        optional = false
                    )
                )
            ),
            packageSha256 = "a".repeat(64)
        )
        val tierBRuntime = TierBPluginRuntime(ContentFilterPipeline())
        assertNull(tierBRuntime.activate(tierBMandatoryUnknown, HOST_VERSION))

        val tierBOptionalUnknown = tierBMandatoryUnknown.copy(
            manifest = tierBMandatoryUnknown.manifest.copy(
                id = "com.test.tierb.optional.unknown",
                requires = listOf(
                    PluginCapabilityRequirement(
                        capabilityId = "host.future.tierb.optional",
                        versionRange = CapabilityVersionRange(1, 1),
                        accessMode = PluginCapabilityAccessMode.OBSERVE,
                        optional = true
                    )
                )
            )
        )
        assertNotNull(tierBRuntime.activate(tierBOptionalUnknown, HOST_VERSION))
    }

    @Test
    fun wave5AudioOrtEnforcePinnedSpecSupports132And131PairsWithoutMixing() {
        val official = createEcdsaSigner("official-audio-pinned")
        val registry = TrustedSignerRegistry(listOf(official.signer))
        val elfOrt = TestElf16KbBuilder.buildElf64(16384L)
        val elfOrtJni = TestElf16KbBuilder.buildElf64WithSegments(listOf(16384L, 16384L))
        val modelBytes = byteArrayOf(1, 2, 3, 4)
        val audioDex = byteArrayOf(0x64, 0x65, 0x78, 0x0a, 0x30, 0x33, 0x35, 0x00)
        val pkgFile = tempFolder.newFile("audio-ort-pinned.bilp")
        writeV2Package(
            target = pkgFile,
            pluginId = OFFICIAL_AUDIO_ORT_PLUGIN_ID,
            signer = official.signer,
            privateKey = official.privateKey,
            payloadSpecs = listOf(
                "payloads/$CAPABILITY_AUDIO_ORT/audio_ort.dex" to Triple(CAPABILITY_AUDIO_ORT, null to BilpPayloadKind.DEX, audioDex),
                "payloads/$CAPABILITY_AUDIO_ORT/arm64-v8a/${AudioOrtAtomicValidator.LIB_ORT}" to Triple(CAPABILITY_AUDIO_ORT, "arm64-v8a" to BilpPayloadKind.NATIVE_LIB, elfOrt),
                "payloads/$CAPABILITY_AUDIO_ORT/arm64-v8a/${AudioOrtAtomicValidator.LIB_ORT_JNI}" to Triple(CAPABILITY_AUDIO_ORT, "arm64-v8a" to BilpPayloadKind.NATIVE_LIB, elfOrtJni),
                "payloads/$CAPABILITY_AUDIO_ORT/common/${AudioOrtAtomicValidator.MODEL_NAME}" to Triple(CAPABILITY_AUDIO_ORT, null to BilpPayloadKind.MODEL_ASSET, modelBytes)
            )
        )
        val baseBundle = BilpPackageVerifier.verify(pkgFile, HOST_VERSION, registry)
        val dexEntry = baseBundle.payloadIndex!!.entries.first { it.kind == BilpPayloadKind.DEX }
        val modelEntry = BilpPayloadEntry(
            path = "payloads/$CAPABILITY_AUDIO_ORT/common/${AudioAssetSpec.model.name}",
            capabilityId = CAPABILITY_AUDIO_ORT,
            abi = null,
            kind = BilpPayloadKind.MODEL_ASSET,
            size = AudioAssetSpec.model.size,
            sha256 = AudioAssetSpec.model.sha256
        )

        fun bundleWithNative(abi: String, ortSize: Long, ortSha: String, jniSize: Long, jniSha: String) =
            baseBundle.copy(
                payloadIndex = BilpPayloadIndex(
                    formatVersion = 2,
                    entries = listOf(
                        dexEntry,
                        modelEntry,
                        BilpPayloadEntry("payloads/$CAPABILITY_AUDIO_ORT/$abi/${AudioOrtAtomicValidator.LIB_ORT}", CAPABILITY_AUDIO_ORT, abi, BilpPayloadKind.NATIVE_LIB, ortSize, ortSha),
                        BilpPayloadEntry("payloads/$CAPABILITY_AUDIO_ORT/$abi/${AudioOrtAtomicValidator.LIB_ORT_JNI}", CAPABILITY_AUDIO_ORT, abi, BilpPayloadKind.NATIVE_LIB, jniSize, jniSha)
                    )
                )
            )

        // 1.32.0 arm64-v8a pair passes
        val v132Bundle = bundleWithNative(
            "arm64-v8a",
            36307784L, "cdb41e8b7d0e3cb5e000c705e9904979c3b11de6e4614d2e4398e04ae8dcb1bb",
            122192L, "9fcb6da1a9f6e76949a3a4e5902010d67c3db359b6b3e319b7c3b92c5db2e86e"
        )
        assertTrue(AudioOrtAtomicValidator.validateBundle(v132Bundle, "arm64-v8a", enforcePinnedSpec = true).valid)

        // 1.31.0 legacy pair remains compatible
        val v131Bundle = bundleWithNative(
            "arm64-v8a",
            34208680L, "8005a741e57117b4d7b476417706c0e9af13cf1b89db47e60f0cbc56e1af91e0",
            122576L, "5f2f1a99fd9f65fd6271eed825632f4ae5ada95f5cc13d66605888ccb80cdc29"
        )
        assertTrue(AudioOrtAtomicValidator.validateBundle(v131Bundle, "arm64-v8a", enforcePinnedSpec = true).valid)

        // Mixing 1.32.0 libonnxruntime.so with 1.31.0 libonnxruntime4j_jni.so must be rejected
        val mixedBundle = bundleWithNative(
            "arm64-v8a",
            36307784L, "cdb41e8b7d0e3cb5e000c705e9904979c3b11de6e4614d2e4398e04ae8dcb1bb",
            122576L, "5f2f1a99fd9f65fd6271eed825632f4ae5ada95f5cc13d66605888ccb80cdc29"
        )
        assertEquals(
            AudioOrtProviderState.HASH_MISMATCH,
            AudioOrtAtomicValidator.validateBundle(mixedBundle, "arm64-v8a", enforcePinnedSpec = true).state
        )

        // Tampered digest is rejected
        val tamperedBundle = bundleWithNative(
            "arm64-v8a",
            36307784L, "0".repeat(64),
            122192L, "9fcb6da1a9f6e76949a3a4e5902010d67c3db359b6b3e319b7c3b92c5db2e86e"
        )
        assertEquals(
            AudioOrtProviderState.HASH_MISMATCH,
            AudioOrtAtomicValidator.validateBundle(tamperedBundle, "arm64-v8a", enforcePinnedSpec = true).state
        )
    }

    private fun writeV2Package(
        target: File,
        pluginId: String,
        signer: TrustedSigner,
        privateKey: PrivateKey,
        payloadSpecs: List<Pair<String, Triple<String, Pair<String?, BilpPayloadKind>, ByteArray>>>,
        includeExternalSigner: Boolean = false,
        entryClass: String = "$pluginId.Entry",
        requiresJson: JSONArray? = null,
        minModuleVersionCode: Long = 0L
    ) {
        val indexEntries = payloadSpecs.map { (path, spec) ->
            val (capId, abiAndKind, rawBytes) = spec
            val (abi, kind) = abiAndKind
            BilpPayloadEntry(
                path = path,
                capabilityId = capId,
                abi = abi,
                kind = kind,
                size = rawBytes.size.toLong(),
                sha256 = sha256Hex(rawBytes)
            )
        }
        val payloadIndexJson = BilpPayloadIndexCodec.encodeJson(
            BilpPayloadIndex(formatVersion = 2, entries = indexEntries)
        ).toByteArray(Charsets.UTF_8)

        val manifestObj = JSONObject()
            .put("id", pluginId)
            .put("versionCode", 1)
            .put("versionName", "1.0.0")
            .put("displayName", "Media $pluginId")
            .put("tier", "SIGNED_CODE")
            .put("minApiLevel", 1)
            .put("maxApiLevel", 1)
            .put("minHostVersionCode", 9000000L)
            .put("maxHostVersionCode", 9999999L)
            .put(
                "permissions",
                JSONArray(
                    listOf(
                        PluginPermission.L2_ADAPT_AND_HOOK.name,
                        PluginPermission.L3_NATIVE_OR_PRIVILEGED.name
                    )
                )
            )
            .put("targetProcesses", JSONArray(listOf(PluginProcessScope.MAIN.name, PluginProcessScope.IJK_SERVICE.name)))
            .put("entryClass", entryClass)
            .put("publicKeySha256", signer.publicKeySha256)
        if (requiresJson != null) {
            manifestObj.put("requires", requiresJson)
        }
        if (minModuleVersionCode > 0L) {
            manifestObj.put("minModuleVersionCode", minModuleVersionCode)
        }

        val unsigned = LinkedHashMap<String, ByteArray>().apply {
            put(BilpPackageVerifier.ENTRY_MANIFEST, manifestObj.toString().toByteArray(Charsets.UTF_8))
            put(BilpPackageVerifier.ENTRY_PAYLOAD_INDEX, payloadIndexJson)
            put("classes.dex", byteArrayOf(0x64, 0x65, 0x78, 0x0a, 0x30, 0x33, 0x35, 0x00))
            if (includeExternalSigner) {
                val extJson = JSONObject()
                    .put("keyId", signer.keyId)
                    .put("algorithm", signer.algorithm)
                    .put("publicKeyBase64", signer.publicKeyBase64)
                    .put("publicKeySha256", signer.publicKeySha256)
                    .toString()
                    .toByteArray(Charsets.UTF_8)
                put(BilpPackageVerifier.ENTRY_EXTERNAL_SIGNER, extJson)
            }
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

    private fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256")
            .digest(bytes)
            .joinToString("") { "%02x".format(Locale.ROOT, it) }

    private class Wave6BootstrapLoader(
        private val targetClassName: String,
        parent: ClassLoader
    ) : ClassLoader(parent) {
        override fun loadClass(name: String, resolve: Boolean): Class<*> {
            val sessionName = Wave6BootstrapSession::class.java.name
            if (name == targetClassName ||
                name.startsWith("$targetClassName$") ||
                name == sessionName ||
                name.startsWith("$sessionName$")
            ) {
                findLoadedClass(name)?.let { return it }
                val res = name.replace('.', '/') + ".class"
                val bytes = requireNotNull(
                    PluginWave5And6MediaPluginsTest::class.java.classLoader?.getResourceAsStream(res)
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
        private val THEME_SNAPSHOT = HostThemeSnapshot(
            isDark = false,
            surfaceColor = 0xFFFFFFFF.toInt(),
            accentColor = 0xFFFB7299.toInt(),
            textPrimaryColor = 0xFF18191C.toInt(),
            textSecondaryColor = 0xFF61666D.toInt(),
            density = 1.0f
        )
    }
}

internal class Wave6BootstrapMediaPlugin : BilPlugin {
    override val manifest: PluginManifest = PluginManifest(
        id = OFFICIAL_AUDIO_ORT_PLUGIN_ID,
        versionCode = 1,
        versionName = "1.0.0",
        displayName = "Audio ORT Test",
        tier = PluginTier.SIGNED_CODE,
        permissions = setOf(PluginPermission.L2_ADAPT_AND_HOOK, PluginPermission.L3_NATIVE_OR_PRIVILEGED),
        entryClass = Wave6BootstrapMediaPlugin::class.java.name,
        targetProcesses = setOf(PluginProcessScope.MAIN, PluginProcessScope.IJK_SERVICE)
    )

    override fun onLoad(host: PluginHostContext): PluginSession = Wave6BootstrapSession(manifest.id)
}

private class Wave6BootstrapSession(override val pluginId: String) : PluginSession {
    @Volatile override var isActive: Boolean = true
    override fun close() {
        isActive = false
    }
}

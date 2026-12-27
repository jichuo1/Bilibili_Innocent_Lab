// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.visual

import com.Bilibili_Innocent_Lab.xposedmodule.plugin.container.BilpPayloadEntry
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.container.BilpPayloadIndex
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.container.BilpPayloadKind
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.container.VerifiedBilpBundle
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.state.PluginTrustOrigin
import com.bilab.plugin.api.model.PluginCapabilityAccessMode
import com.bilab.plugin.api.model.PluginCapabilityRequirement
import com.bilab.plugin.api.model.PluginManifest
import com.bilab.plugin.api.model.PluginProcessScope
import com.bilab.plugin.api.model.PluginTier
import com.bilab.plugin.api.spi.PluginSrSceneClassifier
import com.bilab.plugin.api.spi.PluginSrSceneClassifierFactory
import com.bilab.plugin.api.spi.PluginSrSceneClassifierOpenResult
import com.bilab.plugin.api.spi.PluginSrScenePrediction
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class VisualSrClsPluginProviderAndDegradeTest {

    @Before
    fun setUp() {
        VisualSrClsProviderBridge.resetForTest()
    }

    @After
    fun tearDown() {
        VisualSrClsProviderBridge.resetForTest()
    }

    @Test
    fun atomicValidatorEnforcesTrustScopeAbiAndWeightsPin() {
        val valid = buildTestBundle()
        val ok = VisualSrClsAtomicValidator.validateBundle(valid, "arm64-v8a")
        assertTrue("Expected valid arm64-v8a bundle, got ${ok.detail}", ok.valid)
        assertEquals(VisualSrClsProviderState.READY, ok.state)

        val badAbi = VisualSrClsAtomicValidator.validateBundle(valid, "x86_64")
        assertFalse(badAbi.valid)
        assertEquals(VisualSrClsProviderState.ABI_UNSUPPORTED, badAbi.state)

        val untrusted = buildTestBundle(trustOrigin = PluginTrustOrigin.UNSIGNED_DECLARATIVE)
        assertEquals(
            VisualSrClsProviderState.HASH_MISMATCH,
            VisualSrClsAtomicValidator.validateBundle(untrusted, "arm64-v8a").state
        )

        val mainOnly = buildTestBundle(processes = setOf(PluginProcessScope.MAIN))
        assertEquals(
            VisualSrClsProviderState.PLUGIN_UPDATE_REQUIRED,
            VisualSrClsAtomicValidator.validateBundle(mainOnly, "arm64-v8a").state
        )

        val writeMode = buildTestBundle(accessMode = PluginCapabilityAccessMode.WRITE)
        assertEquals(
            VisualSrClsProviderState.HASH_MISMATCH,
            VisualSrClsAtomicValidator.validateBundle(writeMode, "arm64-v8a").state
        )

        val badHash = buildTestBundle(weightsSha = "0".repeat(64))
        assertEquals(
            VisualSrClsProviderState.HASH_MISMATCH,
            VisualSrClsAtomicValidator.validateBundle(badHash, "arm64-v8a").state
        )

        val mixedNative = buildTestBundle(extraNativeAbiNull = true)
        assertEquals(
            VisualSrClsProviderState.HASH_MISMATCH,
            VisualSrClsAtomicValidator.validateBundle(mixedNative, "arm64-v8a").state
        )
    }

    @Test
    fun bilpProviderRefcountsReleaseIfIdleAndLatchesRestartOnLinkageError() {
        val tempDir = Files.createTempDirectory("bil_sr_cls_provider_test").toFile()
        try {
            val weightsFile = locatePluginWeightsFile()
            val weightsBytes = weightsFile.readBytes()
            assertEquals(VISUAL_SR_CLS_EXPECTED_WEIGHTS_SIZE, weightsBytes.size.toLong())
            assertEquals(VISUAL_SR_CLS_EXPECTED_WEIGHTS_SHA256, sha256Hex(weightsBytes))
            val dexBytes = byteArrayOf(0x64, 0x65, 0x78, 0x0A, 0x30, 0x33, 0x35, 0x00)
            val elfBytes = buildMinimalElf64Arm64()
            val dexSha = sha256Hex(dexBytes)
            val soSha = sha256Hex(elfBytes)
            val zipFile = File(tempDir, "visual_sr_cls.bilp")
            ZipOutputStream(FileOutputStream(zipFile)).use { zos ->
                zos.putNextEntry(ZipEntry("payloads/$VISUAL_SR_CLS_CAPABILITY_ID/visual_sr_cls.dex"))
                zos.write(dexBytes)
                zos.closeEntry()
                zos.putNextEntry(ZipEntry("payloads/$VISUAL_SR_CLS_CAPABILITY_ID/arm64-v8a/$VISUAL_SR_CLS_SO_NAME"))
                zos.write(elfBytes)
                zos.closeEntry()
                zos.putNextEntry(ZipEntry("payloads/$VISUAL_SR_CLS_CAPABILITY_ID/common/$VISUAL_SR_CLS_WEIGHTS_FILE_NAME"))
                zos.write(weightsBytes)
                zos.closeEntry()
            }
            val bundle = buildTestBundle(
                dexSha = dexSha,
                dexSize = dexBytes.size.toLong(),
                soSha = soSha,
                soSize = elfBytes.size.toLong()
            )
            val closeCount = AtomicInteger(0)
            val fakeClassifier = FakePluginClassifier(
                responses = ArrayDeque(),
                onClose = { closeCount.incrementAndGet() }
            )
            val provider = BilpVisualSrClsPluginProvider(
                verifiedBundle = bundle,
                packageFile = zipFile,
                cacheRootDir = File(tempDir, "cache"),
                enabled = true,
                enforcePosixPermissions = false,
                bindingLoaderResolver = { BilpVisualSrClsPluginProvider::class.java.classLoader },
                factoryOverride = object : PluginSrSceneClassifierFactory {
                    override val factoryApiVersion: Int = 1
                    override fun open(
                        nativeDir: File,
                        weightsFile: File,
                        expectedSize: Long,
                        expectedSha256: String
                    ): PluginSrSceneClassifierOpenResult {
                        assertEquals(VISUAL_SR_CLS_EXPECTED_WEIGHTS_SIZE, expectedSize)
                        assertEquals(VISUAL_SR_CLS_EXPECTED_WEIGHTS_SHA256, expectedSha256)
                        return PluginSrSceneClassifierOpenResult(
                            PluginSrSceneClassifierOpenResult.STATUS_OK,
                            fakeClassifier,
                            PluginSrSceneClassifier.BACKEND_KOTLIN,
                            PluginSrSceneClassifierOpenResult.ERROR_NONE
                        )
                    }
                }
            )
            assertEquals(VisualSrClsProviderState.READY, provider.prepare("arm64-v8a"))
            val session = assertNotNullSession(provider.openSession())
            assertEquals(1, provider.activeSessionCount)
            // Provider release must defer clearing handles while session is active.
            assertFalse(provider.releaseIfIdle())
            assertNull(provider.openSession())
            assertEquals(0, closeCount.get())
            session.close()
            session.close() // idempotent
            assertEquals(1, closeCount.get())
            assertEquals(0, provider.activeSessionCount)
            assertEquals(VisualSrClsProviderState.NOT_INSTALLED, provider.state)

            // LinkageError during factory.open must latch RESTART_REQUIRED permanently.
            val linkageProvider = BilpVisualSrClsPluginProvider(
                verifiedBundle = bundle,
                packageFile = zipFile,
                cacheRootDir = File(tempDir, "cache_linkage"),
                enabled = true,
                enforcePosixPermissions = false,
                bindingLoaderResolver = { BilpVisualSrClsPluginProvider::class.java.classLoader },
                factoryOverride = object : PluginSrSceneClassifierFactory {
                    override val factoryApiVersion: Int = 1
                    override fun open(
                        nativeDir: File,
                        weightsFile: File,
                        expectedSize: Long,
                        expectedSha256: String
                    ): PluginSrSceneClassifierOpenResult {
                        throw UnsatisfiedLinkError("synthetic_secret_path_must_not_leak")
                    }
                }
            )
            assertEquals(VisualSrClsProviderState.READY, linkageProvider.prepare("arm64-v8a"))
            assertNull(linkageProvider.openSession())
            assertEquals(VisualSrClsProviderState.RESTART_REQUIRED, linkageProvider.state)
            assertEquals("UnsatisfiedLinkError", linkageProvider.lastFailureReason)
            assertEquals(VisualSrClsProviderState.RESTART_REQUIRED, linkageProvider.prepare("arm64-v8a"))
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun bridgeNotifiesListenersTracksBootstrapSettleAndResets() {
        val observed = mutableListOf<VisualSrClsPluginProvider?>()
        VisualSrClsProviderBridge.addListener { observed += it }
        assertFalse(VisualSrClsProviderBridge.isBootstrapSettled())
        assertEquals("waiting_bootstrap", VisualSrClsProviderBridge.status())

        VisualSrClsProviderBridge.markBootstrapSettled()
        assertTrue(VisualSrClsProviderBridge.isBootstrapSettled())
        assertEquals("not_installed", VisualSrClsProviderBridge.status())

        val fake = FakeSrClsProvider(initialState = VisualSrClsProviderState.READY)
        VisualSrClsProviderBridge.install(fake)
        assertEquals("ready", VisualSrClsProviderBridge.status())
        assertEquals(2, observed.size)

        VisualSrClsProviderBridge.resetForTest()
        assertNull(VisualSrClsProviderBridge.activeProvider())
        assertFalse(VisualSrClsProviderBridge.isBootstrapSettled())
    }

    @Test
    fun pipelineHandlesMissingLateBootstrapHotAttachFailureNoRetryAndRevoke() {
        val cfg = VisualSrConfig(enabled = true, mode = VisualSrMode.AUTO, qualityTier = VisualSrQualityTier.BALANCED)
        val events = mutableListOf<String>()
        val pipeline = VisualSrGlPipeline(cfg) { ev, dt -> events += "$ev:$dt" }
        var attachCalls = 0

        // 1. Cold start before bootstrap settles: logs waiting_bootstrap once, zero attach calls.
        pipeline.reconcileAutoClassifierProvider(
            allowAttach = true,
            activeProvider = null,
            bootstrapSettled = false,
            attachFactory = {
                attachCalls++
                null
            }
        )
        pipeline.reconcileAutoClassifierProvider(
            allowAttach = true,
            activeProvider = null,
            bootstrapSettled = false,
            attachFactory = {
                attachCalls++
                null
            }
        )
        assertEquals(0, attachCalls)
        assertEquals("auto->live(balanced)", pipeline.activeModeLabel())
        assertEquals(1, events.count { it.startsWith("sr.auto.waiting_bootstrap:") })

        // 2. Bootstrap settles with no plugin: logs not_installed once, stays degraded.
        pipeline.reconcileAutoClassifierProvider(
            allowAttach = true,
            activeProvider = null,
            bootstrapSettled = true,
            attachFactory = {
                attachCalls++
                null
            }
        )
        pipeline.reconcileAutoClassifierProvider(
            allowAttach = true,
            activeProvider = null,
            bootstrapSettled = true,
            attachFactory = {
                attachCalls++
                null
            }
        )
        assertEquals(0, attachCalls)
        assertEquals(1, events.count { it == "sr.auto.degraded:reason=not_installed" })

        // 3. Late bootstrap installs provider -> hot-attaches cleanly (skipped during passthrough).
        val providerA = FakeSrClsProvider(
            classifier = FakePluginClassifier(
                ArrayDeque(
                    listOf(
                        PluginSrScenePrediction(PluginSrScenePrediction.STATUS_OK, 0.95f, 0.03f, 0.02f, false, 0),
                        PluginSrScenePrediction(PluginSrScenePrediction.STATUS_OK, 0.95f, 0.03f, 0.02f, false, 0),
                        PluginSrScenePrediction(PluginSrScenePrediction.STATUS_TRANSITION, 0f, 0f, 0f, true, 0),
                        PluginSrScenePrediction(PluginSrScenePrediction.STATUS_INFERENCE_ERROR, 0f, 0f, 0f, false, 4)
                    )
                )
            )
        )
        pipeline.reconcileAutoClassifierProvider(
            allowAttach = false,
            activeProvider = providerA,
            bootstrapSettled = true,
            attachFactory = { p ->
                attachCalls++
                VisualSrAutoClassifierController(0, 0, p) { ev, dt -> events += "$ev:$dt" }
            }
        )
        assertEquals("Must not allocate controller during passthrough", 0, attachCalls)

        lateinit var ctrlA: VisualSrAutoClassifierController
        pipeline.reconcileAutoClassifierProvider(
            allowAttach = true,
            activeProvider = providerA,
            bootstrapSettled = true,
            attachFactory = { p ->
                attachCalls++
                VisualSrAutoClassifierController(0, 0, p) { ev, dt -> events += "$ev:$dt" }.also { ctrlA = it }
            }
        )
        assertEquals(1, attachCalls)
        assertEquals("auto:live(balanced)", pipeline.activeModeLabel())

        // 4. Two ANIME hits switch to ANIME; STATUS_TRANSITION freezes; STATUS_INFERENCE_ERROR degrades.
        ctrlA.invokeWorkerForTest(jobGen = 0L, sampleNs = 1_000_000_000L, runtimeAbi = "arm64-v8a")
        ctrlA.invokeWorkerForTest(jobGen = 0L, sampleNs = 1_500_000_000L, runtimeAbi = "arm64-v8a")
        assertEquals(VisualSrScene.ANIME, ctrlA.activeScene)

        ctrlA.invokeWorkerForTest(jobGen = 0L, sampleNs = 2_000_000_000L, runtimeAbi = "arm64-v8a")
        assertEquals("STATUS_TRANSITION must freeze ANIME", VisualSrScene.ANIME, ctrlA.activeScene)
        assertFalse(ctrlA.isDegraded)

        ctrlA.invokeWorkerForTest(jobGen = 0L, sampleNs = 2_500_000_000L, runtimeAbi = "arm64-v8a")
        assertTrue(ctrlA.isDegraded)
        assertEquals(VisualSrScene.LIVE, ctrlA.activeScene)
        assertEquals("auto->live(balanced)", pipeline.activeModeLabel())

        // 5. Reconcile tears down degraded controller even during passthrough and does NOT retry providerA.
        pipeline.reconcileAutoClassifierProvider(
            allowAttach = false,
            activeProvider = providerA,
            bootstrapSettled = true,
            attachFactory = { p ->
                attachCalls++
                VisualSrAutoClassifierController(0, 0, p) { ev, dt -> events += "$ev:$dt" }
            }
        )
        assertEquals("Failed provider must not be retried per frame", 1, attachCalls)
        assertEquals(1, providerA.closeCalls.get())

        // 6. Uninstall revokes cleanly; installing providerB attaches once.
        pipeline.reconcileAutoClassifierProvider(
            allowAttach = false,
            activeProvider = null,
            bootstrapSettled = true,
            attachFactory = {
                attachCalls++
                null
            }
        )
        val providerB = FakeSrClsProvider(initialState = VisualSrClsProviderState.FAILED)
        lateinit var ctrlB: VisualSrAutoClassifierController
        pipeline.reconcileAutoClassifierProvider(
            allowAttach = true,
            activeProvider = providerB,
            bootstrapSettled = true,
            attachFactory = { p ->
                attachCalls++
                VisualSrAutoClassifierController(0, 0, p) { ev, dt -> events += "$ev:$dt" }.also { ctrlB = it }
            }
        )
        assertEquals(2, attachCalls)
        ctrlB.invokeWorkerForTest(jobGen = 0L, sampleNs = 1_000_000_000L, runtimeAbi = "arm64-v8a")
        assertTrue(ctrlB.isDegraded)
        pipeline.reconcileAutoClassifierProvider(
            allowAttach = true,
            activeProvider = null,
            bootstrapSettled = true,
            attachFactory = {
                attachCalls++
                null
            }
        )
        assertEquals("auto->live(balanced)", pipeline.activeModeLabel())
        pipeline.release()
    }

    private fun assertNotNullSession(handle: VisualSrClsSessionHandle?): VisualSrClsSessionHandle {
        assertNotNull("Expected non-null session handle", handle)
        return handle!!
    }

    private fun buildTestBundle(
        trustOrigin: PluginTrustOrigin = PluginTrustOrigin.OFFICIAL_SIGNED,
        accessMode: PluginCapabilityAccessMode = PluginCapabilityAccessMode.OBSERVE,
        processes: Set<PluginProcessScope> = setOf(PluginProcessScope.MAIN, PluginProcessScope.IJK_SERVICE),
        dexSha: String = "a".repeat(64),
        dexSize: Long = 8L,
        soSha: String = "b".repeat(64),
        soSize: Long = 64L,
        weightsSha: String = VISUAL_SR_CLS_EXPECTED_WEIGHTS_SHA256,
        weightsSize: Long = VISUAL_SR_CLS_EXPECTED_WEIGHTS_SIZE,
        extraNativeAbiNull: Boolean = false
    ): VerifiedBilpBundle {
        val entries = mutableListOf(
            BilpPayloadEntry(
                path = "payloads/$VISUAL_SR_CLS_CAPABILITY_ID/visual_sr_cls.dex",
                capabilityId = VISUAL_SR_CLS_CAPABILITY_ID,
                abi = null,
                kind = BilpPayloadKind.DEX,
                size = dexSize,
                sha256 = dexSha
            ),
            BilpPayloadEntry(
                path = "payloads/$VISUAL_SR_CLS_CAPABILITY_ID/arm64-v8a/$VISUAL_SR_CLS_SO_NAME",
                capabilityId = VISUAL_SR_CLS_CAPABILITY_ID,
                abi = "arm64-v8a",
                kind = BilpPayloadKind.NATIVE_LIB,
                size = soSize,
                sha256 = soSha
            ),
            BilpPayloadEntry(
                path = "payloads/$VISUAL_SR_CLS_CAPABILITY_ID/common/$VISUAL_SR_CLS_WEIGHTS_FILE_NAME",
                capabilityId = VISUAL_SR_CLS_CAPABILITY_ID,
                abi = null,
                kind = BilpPayloadKind.MODEL_ASSET,
                size = weightsSize,
                sha256 = weightsSha
            )
        )
        if (extraNativeAbiNull) {
            entries += BilpPayloadEntry(
                path = "payloads/$VISUAL_SR_CLS_CAPABILITY_ID/common/evil.so",
                capabilityId = VISUAL_SR_CLS_CAPABILITY_ID,
                abi = null,
                kind = BilpPayloadKind.NATIVE_LIB,
                size = 64L,
                sha256 = "c".repeat(64)
            )
        }
        val manifest = PluginManifest(
            id = OFFICIAL_VISUAL_SR_CLS_PLUGIN_ID,
            versionCode = 1,
            versionName = "1.0.0",
            displayName = "Visual SR Auto Classifier",
            tier = PluginTier.SIGNED_CODE,
            requires = listOf(
                PluginCapabilityRequirement(
                    capabilityId = VISUAL_SR_CLS_CAPABILITY_ID,
                    accessMode = accessMode,
                    processes = processes
                )
            ),
            targetProcesses = processes
        )
        return VerifiedBilpBundle(
            manifest = manifest,
            packageSha256 = "d".repeat(64),
            hasDexCode = true,
            trustOrigin = trustOrigin,
            formatVersion = 2,
            payloadIndex = BilpPayloadIndex(formatVersion = 2, entries = entries)
        )
    }

    private fun locatePluginWeightsFile(): File {
        val relative = "plugins/visual-sr-cls/src/main/models/$VISUAL_SR_CLS_WEIGHTS_FILE_NAME"
        val start = File(".").canonicalFile
        var dir: File? = start
        while (dir != null) {
            val direct = File(dir, relative)
            if (direct.isFile) return direct
            val nested = File(dir, "Bilibili_Innocent_Lab/$relative")
            if (nested.isFile) return nested
            dir = dir.parentFile
        }
        error("Unable to locate $relative from $start")
    }

    private fun buildMinimalElf64Arm64(align: Long = 16384L): ByteArray {
        val totalSize = 64 + 56
        val buf = ByteBuffer.allocate(totalSize).order(ByteOrder.LITTLE_ENDIAN)
        buf.put(0, 0x7F)
        buf.put(1, 'E'.code.toByte())
        buf.put(2, 'L'.code.toByte())
        buf.put(3, 'F'.code.toByte())
        buf.put(4, 2) // ELFCLASS64
        buf.put(5, 1) // ELFDATA2LSB
        buf.putShort(16, 3) // ET_DYN
        buf.putShort(18, 183) // EM_AARCH64
        buf.putInt(20, 1) // EV_CURRENT
        buf.putLong(32, 64L) // e_phoff
        buf.putShort(52, 64) // e_ehsize
        buf.putShort(54, 56) // e_phentsize
        buf.putShort(56, 1) // e_phnum

        val phOff = 64
        buf.putInt(phOff, 1) // PT_LOAD
        buf.putInt(phOff + 4, 5) // PF_R | PF_X
        buf.putLong(phOff + 8, 0L)
        buf.putLong(phOff + 16, 0L)
        buf.putLong(phOff + 24, 0L)
        buf.putLong(phOff + 32, totalSize.toLong())
        buf.putLong(phOff + 40, totalSize.toLong())
        buf.putLong(phOff + 48, align)
        return buf.array()
    }

    private fun sha256Hex(bytes: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
        return buildString(digest.size * 2) {
            for (b in digest) {
                val v = b.toInt() and 0xFF
                append("0123456789abcdef"[v ushr 4])
                append("0123456789abcdef"[v and 0x0F])
            }
        }
    }

    private class FakePluginClassifier(
        private val responses: ArrayDeque<PluginSrScenePrediction>,
        private val onClose: () -> Unit = {}
    ) : PluginSrSceneClassifier {
        override val inputSize: Int = 224
        override val enterAnimeThreshold: Float = 0.84f
        override val exitAnimeThreshold: Float = 0.52f
        override val isAvailable: Boolean = true
        override val isNativeLoaded: Boolean = false
        override val backendCode: Int = PluginSrSceneClassifier.BACKEND_KOTLIN

        override fun classifyRgba(
            rgba: ByteArray,
            width: Int,
            height: Int,
            flipVertical: Boolean
        ): PluginSrScenePrediction = responses.removeFirstOrNull()
            ?: PluginSrScenePrediction(PluginSrScenePrediction.STATUS_OK, 0.05f, 0.90f, 0.05f, false, 0)

        override fun close() {
            onClose()
        }
    }

    private class FakeSrClsProvider(
        private val initialState: VisualSrClsProviderState = VisualSrClsProviderState.READY,
        private val classifier: FakePluginClassifier? = null
    ) : VisualSrClsPluginProvider {
        val closeCalls = AtomicInteger(0)
        override var state: VisualSrClsProviderState = initialState
        override val lastFailureReason: String?
            get() = if (state == VisualSrClsProviderState.READY) null else state.name.lowercase()
        override val materializeCount: Int = 1
        override val activeSessionCount: Int = 0

        override fun prepare(runtimeAbi: String?): VisualSrClsProviderState = state

        override fun openSession(): VisualSrClsSessionHandle? {
            if (state != VisualSrClsProviderState.READY) return null
            val target = classifier ?: return null
            return object : VisualSrClsSessionHandle {
                override val inputSize: Int get() = target.inputSize
                override val enterAnimeThreshold: Float get() = target.enterAnimeThreshold
                override val exitAnimeThreshold: Float get() = target.exitAnimeThreshold
                override val isAvailable: Boolean get() = target.isAvailable
                override val isNativeLoaded: Boolean get() = target.isNativeLoaded
                override val backendCode: Int get() = target.backendCode
                override fun classifyRgba(rgba: ByteArray, width: Int, height: Int, flipVertical: Boolean) =
                    target.classifyRgba(rgba, width, height, flipVertical)
                override fun close() {
                    closeCalls.incrementAndGet()
                    target.close()
                }
            }
        }

        override fun releaseIfIdle(): Boolean = true
    }
}

// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.plugin

import com.Bilibili_Innocent_Lab.xposedmodule.hook.VersionAdapter
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.AdaptPlanner
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.DexFeatureFlags
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.PointFamily
import com.Bilibili_Innocent_Lab.xposedmodule.hook.config.SnapshotHookConfigSource
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.capability.HostPointSnapshot
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.capability.PluginAuxiliaryAdaptDemand
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.capability.PluginPreflight
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.capability.PluginPreflightCandidate
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.container.BilpPackageVerifier
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.container.BilpPayloadEntry
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.container.BilpPayloadIndex
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.container.BilpPayloadIndexCodec
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.container.BilpPayloadKind
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.container.BilpVerifyException
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.container.PluginIndexCodec
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.container.PluginIndexDocument
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.container.PluginIndexEntry
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.container.PluginSignatureVerifier
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.container.TrustedSigner
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.container.TrustedSignerRegistry
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.runtime.ContentFilterPipeline
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.runtime.HostPluginPackageFiles
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.runtime.PluginBootstrap
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.runtime.PluginBootstrapStatus
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.runtime.PluginPackageSource
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.runtime.PluginProcessMatcher
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.runtime.TierBPluginRuntime
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.sandbox.ClassLoaderStrategy
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.sandbox.InMemoryBootLedgerStore
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.sandbox.LazyPayloadMaterializer
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.sandbox.MaterializeStatus
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.sandbox.PluginBootLedger
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.sandbox.PluginClassLoaderFactory
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.sandbox.TierCPluginRuntime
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
import com.bilab.plugin.api.spi.PluginHostContext
import com.bilab.plugin.api.spi.PluginSession
import com.bilab.testfixtures.TestElf16KbBuilder
import com.bilab.testfixtures.TestZipBuilder
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.spec.ECGenParameterSpec
import java.util.Base64
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.random.Random

class PluginWave4StreamingAndNativeTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun packageCachePrunesOnlyUnreferencedPackageFiles() {
        val dir = tempFolder.newFolder("packages")
        val active = File(dir, "com.example.test-0123456789abcdef.bilp").apply { writeText("active") }
        val old = File(dir, "com.example.test-0000000000000000.bilp").apply { writeText("old") }
        val lock = File(dir, ".readers").apply { createNewFile() }
        com.Bilibili_Innocent_Lab.xposedmodule.plugin.runtime.HostPluginPackageCache.prune(dir, setOf(active.name))
        assertTrue(active.exists())
        assertFalse(old.exists())
        assertTrue(lock.exists())
    }

    @Test
    fun auxiliaryDexDemandMergesIntoAdaptPlanAndSnapshotEvenWhenCoreOff() {
        val coreConfig = SnapshotHookConfigSource(emptyMap(), revision = 1L)
        val corePlan = AdaptPlanner.build(coreConfig)
        val coreFlags = DexFeatureFlags()

        // Empty demand leaves core OFF flags completely false (zero implied DEX scan).
        val (unchangedPlan, unchangedFlags) = VersionAdapter.mergePluginAuxiliaryDemand(
            corePlan,
            coreFlags,
            PluginAuxiliaryAdaptDemand.EMPTY
        )
        assertFalse(unchangedFlags.blockUpdateEnabled)
        assertFalse(unchangedFlags.playerQualityEnabled)
        assertFalse(unchangedFlags.pausedAdEnabled)
        assertFalse(unchangedFlags.commentQuickReplyEnabled)
        assertFalse(unchangedFlags.commentTopologyEnabled)
        assertFalse(unchangedFlags.kmpGrpcWireEnabled)
        assertFalse(unchangedPlan.needs(PointFamily.BLOCK_UPDATE))

        val candidate = PluginPreflightCandidate(
            pluginId = "com.example.aux",
            versionCode = 1,
            packageSha256 = "a".repeat(64),
            tier = PluginTier.SIGNED_CODE,
            enabled = true,
            grantedPermissions = setOf(PluginPermission.L2_ADAPT_AND_HOOK),
            requires = listOf(
                PluginCapabilityRequirement("host.update.block", CapabilityVersionRange(1, 1), PluginCapabilityAccessMode.OBSERVE),
                PluginCapabilityRequirement("host.player.quality", CapabilityVersionRange(1, 1), PluginCapabilityAccessMode.OBSERVE),
                PluginCapabilityRequirement("host.player.pause_ad", CapabilityVersionRange(1, 1), PluginCapabilityAccessMode.OBSERVE),
                PluginCapabilityRequirement("host.comment.purify", CapabilityVersionRange(1, 1), PluginCapabilityAccessMode.OBSERVE),
                PluginCapabilityRequirement("host.comment.topology", CapabilityVersionRange(1, 1), PluginCapabilityAccessMode.OBSERVE)
            )
        )
        val preflight = PluginPreflight.evaluate(listOf(candidate))
        val auxDemand = preflight.demand.toAuxiliaryDemand()
        assertTrue(auxDemand.hasAnyDexDemand)
        assertTrue(auxDemand.blockUpdateRequested)
        assertTrue(auxDemand.playerQualityRequested)
        assertTrue(auxDemand.pauseAdRequested)
        assertTrue(auxDemand.commentPurifyRequested)
        assertTrue(auxDemand.commentTopologyRequested)
        assertTrue(auxDemand.kmpGrpcWireRequested)

        val (mergedPlan, mergedFlags) = VersionAdapter.mergePluginAuxiliaryDemand(corePlan, coreFlags, auxDemand)
        assertTrue(mergedPlan.needs(PointFamily.BLOCK_UPDATE))
        assertTrue(mergedPlan.needs(PointFamily.PLAYER_QUALITY))
        assertTrue(mergedPlan.needs(PointFamily.PAUSE))
        assertTrue(mergedPlan.needs(PointFamily.COMMENT_PURIFY))
        assertTrue(mergedPlan.needs(PointFamily.COMMENT_TOPOLOGY))
        assertTrue(mergedFlags.blockUpdateEnabled)
        assertTrue(mergedFlags.playerQualityEnabled)
        assertTrue(mergedFlags.pausedAdEnabled)
        assertTrue(mergedFlags.commentQuickReplyEnabled)
        assertTrue(mergedFlags.commentTopologyEnabled)
        assertTrue(mergedFlags.kmpGrpcWireEnabled)

        // Verify compose_kmp_wire requires BOTH commentComposeMenu and kmpGrpcWireEngine
        val incompleteTopology = emptyAdaptResult().copy(
            commentTopology = VersionAdapter.CommentTopologyPoints(emptyList(), "com.Moss", emptyMap()),
            commentComposeMenu = VersionAdapter.CommentComposeMenuPoints(
                bubbleRow = VersionAdapter.HookPoint("com.Compose", "menu")
            ),
            kmpGrpcWireEngine = null
        )
        val incompleteAux = HostPointSnapshot.deriveAuxiliaryReadyKeys(incompleteTopology)
        assertTrue("dex.assist.comment_topology" in incompleteAux)
        assertFalse("compose_kmp_wire" in incompleteAux)

        val completeTopology = incompleteTopology.copy(
            kmpGrpcWireEngine = VersionAdapter.HookPoint("com.Kmp", "wire")
        )
        val completeAux = HostPointSnapshot.deriveAuxiliaryReadyKeys(completeTopology)
        assertTrue("compose_kmp_wire" in completeAux)
    }

    @Test
    fun bilpV2StreamingVerificationAcceptsDualAbiAndRejectsNestedApkTamperOrMissingPermission() {
        val signerFixture = createEcdsaSigner("official-v2")
        val registry = TrustedSignerRegistry(listOf(signerFixture.signer))
        val elf64 = TestElf16KbBuilder.buildElf64(16384L)
        val elf32 = buildElf32(4096L)
        val dexBytes = MINIMAL_DEX_BYTES
        val modelBytes = byteArrayOf(0x4d, 0x4f, 0x44, 0x45, 0x4c, 0x01)

        val payloadSpecs = listOf(
            "payloads/host.comment.observe/classes.dex" to Triple("host.comment.observe", null to BilpPayloadKind.DEX, dexBytes),
            "payloads/host.media.audio_ort/arm64-v8a/libort.so" to Triple("host.media.audio_ort", "arm64-v8a" to BilpPayloadKind.NATIVE_LIB, elf64),
            "payloads/host.media.audio_ort/armeabi-v7a/libort.so" to Triple("host.media.audio_ort", "armeabi-v7a" to BilpPayloadKind.NATIVE_LIB, elf32),
            "payloads/host.media.audio_ort/common/gtcrn-dns3.onnx" to Triple("host.media.audio_ort", null to BilpPayloadKind.MODEL_ASSET, modelBytes)
        )

        val validV2File = tempFolder.newFile("valid-v2.bilp")
        writeV2BilpFile(
            target = validV2File,
            pluginId = "com.bilab.plugin.v2demo",
            signer = signerFixture.signer,
            privateKey = signerFixture.privateKey,
            permissions = setOf(PluginPermission.L2_ADAPT_AND_HOOK, PluginPermission.L3_NATIVE_OR_PRIVILEGED),
            payloadSpecs = payloadSpecs
        )

        val verified = BilpPackageVerifier.verify(validV2File, HOST_VERSION, registry)
        assertEquals(2, verified.formatVersion)
        assertNotNull(verified.payloadIndex)
        assertEquals(4, verified.payloadIndex!!.entries.size)
        assertTrue("v2 native libraries must not be eagerly retained on VerifiedBilpBundle heap", verified.verifiedNativeLibs.isEmpty())

        // Nested APK inside signed archive must fail with INVALID_PACKAGE
        val nestedApkFile = tempFolder.newFile("nested-apk.bilp")
        writeV2BilpFile(
            target = nestedApkFile,
            pluginId = "com.bilab.plugin.nestedapk",
            signer = signerFixture.signer,
            privateKey = signerFixture.privateKey,
            permissions = setOf(PluginPermission.L2_ADAPT_AND_HOOK, PluginPermission.L3_NATIVE_OR_PRIVILEGED),
            payloadSpecs = payloadSpecs,
            extraRawEntries = mapOf("assets/evil.apk" to byteArrayOf(0x50, 0x4b))
        )
        val nestedEx = assertThrows(BilpVerifyException::class.java) {
            BilpPackageVerifier.verify(nestedApkFile, HOST_VERSION, registry)
        }
        assertEquals(PluginQuarantineReason.INVALID_PACKAGE, nestedEx.reason)

        // Tampered payload hash vs payload-index must fail
        val tamperedFile = tempFolder.newFile("tampered-v2.bilp")
        writeV2BilpFile(
            target = tamperedFile,
            pluginId = "com.bilab.plugin.tampered",
            signer = signerFixture.signer,
            privateKey = signerFixture.privateKey,
            permissions = setOf(PluginPermission.L2_ADAPT_AND_HOOK, PluginPermission.L3_NATIVE_OR_PRIVILEGED),
            payloadSpecs = payloadSpecs,
            overrideIndexShaForPath = mapOf("payloads/host.media.audio_ort/common/gtcrn-dns3.onnx" to "f".repeat(64))
        )
        val tamperEx = assertThrows(BilpVerifyException::class.java) {
            BilpPackageVerifier.verify(tamperedFile, HOST_VERSION, registry)
        }
        assertEquals(PluginQuarantineReason.SIGNATURE_MISMATCH, tamperEx.reason)

        // Undeclared payload under payloads/** must fail with INVALID_PACKAGE
        val undeclaredFile = tempFolder.newFile("undeclared-v2.bilp")
        writeV2BilpFile(
            target = undeclaredFile,
            pluginId = "com.bilab.plugin.undeclared",
            signer = signerFixture.signer,
            privateKey = signerFixture.privateKey,
            permissions = setOf(PluginPermission.L2_ADAPT_AND_HOOK, PluginPermission.L3_NATIVE_OR_PRIVILEGED),
            payloadSpecs = payloadSpecs,
            extraRawEntries = mapOf("payloads/host.media.audio_ort/common/extra.bin" to byteArrayOf(1, 2, 3))
        )
        val undeclaredEx = assertThrows(BilpVerifyException::class.java) {
            BilpPackageVerifier.verify(undeclaredFile, HOST_VERSION, registry)
        }
        assertEquals(PluginQuarantineReason.INVALID_PACKAGE, undeclaredEx.reason)

        // NATIVE_LIB without L3_NATIVE_OR_PRIVILEGED must fail with PERMISSION_DENIED
        val noPermFile = tempFolder.newFile("noperm-v2.bilp")
        writeV2BilpFile(
            target = noPermFile,
            pluginId = "com.bilab.plugin.noperm",
            signer = signerFixture.signer,
            privateKey = signerFixture.privateKey,
            permissions = setOf(PluginPermission.L2_ADAPT_AND_HOOK),
            payloadSpecs = payloadSpecs
        )
        val noPermEx = assertThrows(BilpVerifyException::class.java) {
            BilpPackageVerifier.verify(noPermFile, HOST_VERSION, registry)
        }
        assertEquals(PluginQuarantineReason.PERMISSION_DENIED, noPermEx.reason)
    }

    @Test
    fun largeV2NativeEntriesVerifyWithCompactAndDistantProgramTables() {
        val signer = createEcdsaSigner("official-v2-large")
        val compact = TestElf16KbBuilder.buildElf64(16384L)
        val common = Random(5).nextBytes(2 * 1024 * 1024 + 65536)
        compact.copyInto(common)
        val distant = common.copyOf()
        val tableOffset = 300 * 1024
        compact.copyInto(distant, tableOffset, 64, 64 + 56)
        ByteBuffer.wrap(distant).order(ByteOrder.LITTLE_ENDIAN).putLong(32, tableOffset.toLong())
        val capability = "host.media.audio_ort"
        val target = tempFolder.newFile("large-native-v2.bilp")
        writeV2BilpFile(
            target = target,
            pluginId = "com.bilab.plugin.largev2",
            signer = signer.signer,
            privateKey = signer.privateKey,
            permissions = setOf(PluginPermission.L3_NATIVE_OR_PRIVILEGED),
            payloadSpecs = listOf(
                "payloads/$capability/arm64-v8a/libcommon.so" to Triple(capability, "arm64-v8a" to BilpPayloadKind.NATIVE_LIB, common),
                "payloads/$capability/arm64-v8a/libdistant.so" to Triple(capability, "arm64-v8a" to BilpPayloadKind.NATIVE_LIB, distant)
            )
        )
        val verified = BilpPackageVerifier.verify(target, HOST_VERSION, TrustedSignerRegistry(listOf(signer.signer)))
        assertEquals(listOf(common.size.toLong(), distant.size.toLong()), verified.payloadIndex!!.entries.map { it.size })
        assertTrue(verified.verifiedNativeLibs.isEmpty())
    }

    @Test
    fun lazyPayloadMaterializerExtractsOnlyRequestedCapabilityAndAbiReusesCacheAndDetectsNativeConflict() {
        val signerFixture = createEcdsaSigner("official-mat")
        val registry = TrustedSignerRegistry(listOf(signerFixture.signer))
        val elf64A = TestElf16KbBuilder.buildElf64(16384L)
        val elf32A = buildElf32(4096L)
        val elf64B = TestElf16KbBuilder.buildElf64WithSegments(listOf(16384L, 32768L))
        val modelBytes = byteArrayOf(10, 20, 30, 40, 50)

        val pkgFile = tempFolder.newFile("mat-v1.bilp")
        writeV2BilpFile(
            target = pkgFile,
            pluginId = "com.bilab.plugin.mat",
            versionCode = 1,
            signer = signerFixture.signer,
            privateKey = signerFixture.privateKey,
            permissions = setOf(PluginPermission.L2_ADAPT_AND_HOOK, PluginPermission.L3_NATIVE_OR_PRIVILEGED),
            payloadSpecs = listOf(
                "payloads/host.media.audio_ort/arm64-v8a/libort.so" to Triple("host.media.audio_ort", "arm64-v8a" to BilpPayloadKind.NATIVE_LIB, elf64A),
                "payloads/host.media.audio_ort/armeabi-v7a/libort.so" to Triple("host.media.audio_ort", "armeabi-v7a" to BilpPayloadKind.NATIVE_LIB, elf32A),
                "payloads/host.media.audio_ort/common/gtcrn-dns3.onnx" to Triple("host.media.audio_ort", null to BilpPayloadKind.MODEL_ASSET, modelBytes),
                "payloads/host.media.frame_interpolation/arm64-v8a/librife.so" to Triple("host.media.frame_interpolation", "arm64-v8a" to BilpPayloadKind.NATIVE_LIB, elf64B)
            )
        )
        val bundle = BilpPackageVerifier.verify(pkgFile, HOST_VERSION, registry)
        val materializeRoot = File(tempFolder.root, "lazy_root").apply { mkdirs() }
        val materializer = LazyPayloadMaterializer(materializeRoot)

        // Before prepareCapability: zero directories/files materialized on disk
        assertTrue(materializeRoot.listFiles().isNullOrEmpty())

        // First prepare for capability A on arm64-v8a extracts ONLY capA common + arm64-v8a
        val first = materializer.prepareCapability(
            packageFile = pkgFile,
            bundle = bundle,
            capabilityId = "host.media.audio_ort",
            runtimeAbi = "arm64-v8a",
            enforcePosixPermissions = false
        )
        assertEquals(MaterializeStatus.READY, first.status)
        assertEquals(2, first.extractedEntryCount)
        assertEquals((elf64A.size + modelBytes.size).toLong(), first.extractedBytes)
        assertTrue(File(first.nativeSearchDir, "libort.so").isFile)
        assertTrue(first.assetFiles.values.any { it.isFile })
        val materializedTree = materializeRoot.walkTopDown().filter { it.isFile }.map { it.name }.toSet()
        assertFalse("Unrequested capability native lib must not be extracted", "librife.so" in materializedTree)
        assertFalse("armeabi-v7a dir must not be materialized", materializeRoot.walkTopDown().any { it.name == "armeabi-v7a" })

        // Second call hits verified cache cleanly
        val second = materializer.prepareCapability(
            packageFile = pkgFile,
            bundle = bundle,
            capabilityId = "host.media.audio_ort",
            runtimeAbi = "arm64-v8a",
            enforcePosixPermissions = false
        )
        assertEquals(MaterializeStatus.READY, second.status)
        assertEquals(0L, second.extractedBytes)
        assertEquals(2, second.reusedEntryCount)

        // Marking native loaded with v1 hash, then preparing v2 with different libort.so hash -> RESTART_REQUIRED
        materializer.markNativeLoaded("com.bilab.plugin.mat", "host.media.audio_ort", "libort.so", sha256Hex(elf64A))
        val pkgV2File = tempFolder.newFile("mat-v2.bilp")
        writeV2BilpFile(
            target = pkgV2File,
            pluginId = "com.bilab.plugin.mat",
            versionCode = 2,
            signer = signerFixture.signer,
            privateKey = signerFixture.privateKey,
            permissions = setOf(PluginPermission.L2_ADAPT_AND_HOOK, PluginPermission.L3_NATIVE_OR_PRIVILEGED),
            payloadSpecs = listOf(
                "payloads/host.media.audio_ort/arm64-v8a/libort.so" to Triple("host.media.audio_ort", "arm64-v8a" to BilpPayloadKind.NATIVE_LIB, elf64B),
                "payloads/host.media.audio_ort/common/gtcrn-dns3.onnx" to Triple("host.media.audio_ort", null to BilpPayloadKind.MODEL_ASSET, modelBytes)
            )
        )
        val bundleV2 = BilpPackageVerifier.verify(pkgV2File, HOST_VERSION, registry)
        val conflict = materializer.prepareCapability(
            packageFile = pkgV2File,
            bundle = bundleV2,
            capabilityId = "host.media.audio_ort",
            runtimeAbi = "arm64-v8a",
            enforcePosixPermissions = false
        )
        assertEquals(MaterializeStatus.RESTART_REQUIRED, conflict.status)
    }

    @Test
    fun classLoaderFactoryEnforcesApiTieringAndFailClosedOnMissingStagingRoot() {
        assertEquals(ClassLoaderStrategy.FILE_DEX_WITH_NATIVE_API27_28, PluginClassLoaderFactory.selectStrategy(27, true))
        assertEquals(ClassLoaderStrategy.FILE_DEX_WITH_NATIVE_API27_28, PluginClassLoaderFactory.selectStrategy(28, true))
        assertEquals(ClassLoaderStrategy.IN_MEMORY_WITH_NATIVE_API29_PLUS, PluginClassLoaderFactory.selectStrategy(29, true))
        assertEquals(ClassLoaderStrategy.IN_MEMORY_WITH_NATIVE_API29_PLUS, PluginClassLoaderFactory.selectStrategy(34, true))
        assertEquals(ClassLoaderStrategy.IN_MEMORY_NO_NATIVE, PluginClassLoaderFactory.selectStrategy(27, false))
        assertEquals(ClassLoaderStrategy.IN_MEMORY_NO_NATIVE, PluginClassLoaderFactory.selectStrategy(34, false))

        assertThrows(IllegalStateException::class.java) {
            PluginClassLoaderFactory.createClassLoader(
                pluginId = "com.bilab.plugin.api27",
                versionCode = 1,
                packageSha256 = "a".repeat(64),
                dexBuffers = arrayOf(ByteBuffer.wrap(MINIMAL_DEX_BYTES)),
                parent = javaClass.classLoader!!,
                librarySearchPath = "/data/local/tmp/native",
                dexStagingRoot = null,
                apiLevel = 27
            )
        }
    }

    @Test
    fun dualProcessBootstrapSkipsNonMatchingProcessWithoutQuarantineAndActivatesDualTarget() {
        val signerFixture = createEcdsaSigner("dual-proc")
        val registry = TrustedSignerRegistry(listOf(signerFixture.signer))

        val mainOnlyBytes = buildDualTargetBilp(
            pluginId = "com.bilab.plugin.mainonly",
            entryClass = Wave4MainOnlyPlugin::class.java.name,
            targetProcesses = setOf(PluginProcessScope.MAIN),
            signer = signerFixture.signer,
            privateKey = signerFixture.privateKey
        )
        val dualTargetBytes = buildDualTargetBilp(
            pluginId = "com.bilab.plugin.dualtarget",
            entryClass = Wave4DualProcessPlugin::class.java.name,
            targetProcesses = setOf(PluginProcessScope.MAIN, PluginProcessScope.IJK_SERVICE),
            signer = signerFixture.signer,
            privateKey = signerFixture.privateKey
        )

        val entries = listOf(
            PluginIndexEntry(
                pluginId = "com.bilab.plugin.mainonly",
                versionCode = 1,
                versionName = "1.0.0",
                tier = PluginTier.SIGNED_CODE,
                enabled = true,
                packageSha256 = sha256Hex(mainOnlyBytes),
                publicKeySha256 = signerFixture.signer.publicKeySha256,
                permissions = setOf(PluginPermission.L2_ADAPT_AND_HOOK)
            ),
            PluginIndexEntry(
                pluginId = "com.bilab.plugin.dualtarget",
                versionCode = 1,
                versionName = "1.0.0",
                tier = PluginTier.SIGNED_CODE,
                enabled = true,
                packageSha256 = sha256Hex(dualTargetBytes),
                publicKeySha256 = signerFixture.signer.publicKeySha256,
                permissions = setOf(PluginPermission.L2_ADAPT_AND_HOOK)
            )
        )
        val indexDoc = PluginIndexDocument(revision = 1L, entries = entries)
        val indexJson = PluginIndexCodec.encodeJson(indexDoc)
        val indexDigest = PluginIndexCodec.canonicalDigest(indexDoc)

        val pkgSource = object : PluginPackageSource {
            override fun fetchIndexJson(): String = indexJson
            override fun fetchPackageBytes(entry: PluginIndexEntry): ByteArray? = when (entry.pluginId) {
                "com.bilab.plugin.mainonly" -> mainOnlyBytes
                "com.bilab.plugin.dualtarget" -> dualTargetBytes
                else -> null
            }
        }

        val mainRuntime = TierCPluginRuntime(
            bootLedger = PluginBootLedger(InMemoryBootLedgerStore()),
            classLoaderFactory = { manifest, _, parent -> IsolatedTestLoader(manifest.entryClass!!, parent) }
        )
        val mainResult = PluginBootstrap.bootstrap(
            pluginIndexDigest = indexDigest,
            hostVersionCode = HOST_VERSION,
            hostAppInfo = HostAppInfo("tv.danmaku.bili", HOST_VERSION, "9.21.0", "tv.danmaku.bili", "arm64-v8a"),
            themeSnapshot = THEME_SNAPSHOT,
            hostClassLoader = javaClass.classLoader,
            source = pkgSource,
            tierBRuntime = TierBPluginRuntime(ContentFilterPipeline()),
            tierCRuntime = mainRuntime,
            signerRegistry = registry,
            diagnosticsSink = null
        )
        assertEquals(PluginBootstrapStatus.SUCCEEDED, mainResult.status)
        assertTrue("com.bilab.plugin.mainonly" in mainResult.activeTierCIds)
        assertTrue("com.bilab.plugin.dualtarget" in mainResult.activeTierCIds)
        assertTrue(mainResult.quarantined.isEmpty())

        val ijkRuntime = TierCPluginRuntime(
            bootLedger = PluginBootLedger(InMemoryBootLedgerStore()),
            classLoaderFactory = { manifest, _, parent -> IsolatedTestLoader(manifest.entryClass!!, parent) }
        )
        val ijkResult = PluginBootstrap.bootstrap(
            pluginIndexDigest = indexDigest,
            hostVersionCode = HOST_VERSION,
            hostAppInfo = HostAppInfo("tv.danmaku.bili", HOST_VERSION, "9.21.0", "tv.danmaku.bili:ijkservice", "arm64-v8a"),
            themeSnapshot = THEME_SNAPSHOT,
            hostClassLoader = javaClass.classLoader,
            source = pkgSource,
            tierBRuntime = TierBPluginRuntime(ContentFilterPipeline()),
            tierCRuntime = ijkRuntime,
            signerRegistry = registry,
            diagnosticsSink = null
        )
        assertEquals(PluginBootstrapStatus.SUCCEEDED, ijkResult.status)
        assertFalse("com.bilab.plugin.mainonly" in ijkResult.activeTierCIds)
        assertTrue("com.bilab.plugin.dualtarget" in ijkResult.activeTierCIds)
        assertTrue("Process mismatch must skip without quarantining", ijkResult.quarantined.isEmpty())
    }

    @Test
    fun indexTargetProcessesPreFiltersBeforePackageFetchAndSupportsStagedMove() {
        val signerFixture = createEcdsaSigner("prefilter-proc")
        val registry = TrustedSignerRegistry(listOf(signerFixture.signer))
        val mainOnlyBytes = buildDualTargetBilp(
            pluginId = "com.bilab.plugin.mainonly",
            entryClass = Wave4MainOnlyPlugin::class.java.name,
            targetProcesses = setOf(PluginProcessScope.MAIN),
            signer = signerFixture.signer,
            privateKey = signerFixture.privateKey
        )
        val dualTargetBytes = buildDualTargetBilp(
            pluginId = "com.bilab.plugin.dualtarget",
            entryClass = Wave4DualProcessPlugin::class.java.name,
            targetProcesses = setOf(PluginProcessScope.MAIN, PluginProcessScope.IJK_SERVICE),
            signer = signerFixture.signer,
            privateKey = signerFixture.privateKey
        )

        // 1. Index codec round-trip + backward compatibility + invalid scope rejection.
        val legacyEntry = PluginIndexEntry(
            pluginId = "com.bilab.plugin.mainonly",
            versionCode = 1,
            versionName = "1.0.0",
            tier = PluginTier.SIGNED_CODE,
            enabled = true,
            packageSha256 = sha256Hex(mainOnlyBytes),
            publicKeySha256 = signerFixture.signer.publicKeySha256,
            permissions = setOf(PluginPermission.L2_ADAPT_AND_HOOK)
        )
        val legacyDoc = PluginIndexDocument(revision = 1L, entries = listOf(legacyEntry))
        val legacyJson = PluginIndexCodec.encodeJson(legacyDoc)
        assertFalse("Legacy empty targetProcesses must omit JSON key", legacyJson.contains("targetProcesses"))
        assertEquals(emptyList<String>(), PluginIndexCodec.decodeJson(legacyJson)?.entries?.single()?.targetProcesses)

        val scopedEntries = listOf(
            legacyEntry.copy(targetProcesses = listOf("MAIN")),
            PluginIndexEntry(
                pluginId = "com.bilab.plugin.dualtarget",
                versionCode = 1,
                versionName = "1.0.0",
                tier = PluginTier.SIGNED_CODE,
                enabled = true,
                packageSha256 = sha256Hex(dualTargetBytes),
                publicKeySha256 = signerFixture.signer.publicKeySha256,
                permissions = setOf(PluginPermission.L2_ADAPT_AND_HOOK),
                targetProcesses = listOf("IJK_SERVICE", "MAIN")
            )
        )
        val scopedDoc = PluginIndexDocument(revision = 2L, entries = scopedEntries)
        val scopedJson = PluginIndexCodec.encodeJson(scopedDoc)
        val decodedScoped = requireNotNull(PluginIndexCodec.decodeJson(scopedJson))
        assertEquals(listOf("MAIN"), decodedScoped.entries.first { it.pluginId == "com.bilab.plugin.mainonly" }.targetProcesses)
        assertEquals(listOf("IJK_SERVICE", "MAIN"), decodedScoped.entries.first { it.pluginId == "com.bilab.plugin.dualtarget" }.targetProcesses)
        val scopedDigest = PluginIndexCodec.canonicalDigest(scopedDoc)
        assertTrue(PluginIndexCodec.verifyDigest(decodedScoped, scopedDigest))
        assertNotEquals(
            PluginIndexCodec.canonicalDigest(legacyDoc),
            PluginIndexCodec.canonicalDigest(PluginIndexDocument(revision = 1L, entries = listOf(legacyEntry.copy(targetProcesses = listOf("MAIN")))))
        )

        val invalidScopeJson = scopedJson.replace("\"MAIN\"", "\"UNKNOWN_PROC\"")
        assertNull(PluginIndexCodec.decodeJson(invalidScopeJson))

        // 2. Process matcher honors explicit mainPackage and legacy empty list.
        assertTrue(PluginProcessMatcher.matchesTargetProcesses(emptyList(), "com.custom.bili:ijkservice", "com.custom.bili"))
        assertTrue(PluginProcessMatcher.matchesTargetProcesses(listOf("IJK_SERVICE"), "com.custom.bili:ijkservice", "com.custom.bili"))
        assertFalse(PluginProcessMatcher.matchesTargetProcesses(listOf("MAIN"), "com.custom.bili:ijkservice", "com.custom.bili"))

        // 3. Bootstrap in :ijkservice skips MAIN-only plugin BEFORE fetching package bytes.
        val fetchedIds = mutableListOf<String>()
        val trackingSource = object : PluginPackageSource {
            override fun fetchIndexJson(): String = scopedJson
            override fun fetchPackageBytes(entry: PluginIndexEntry): ByteArray? {
                fetchedIds += entry.pluginId
                return when (entry.pluginId) {
                    "com.bilab.plugin.mainonly" -> mainOnlyBytes
                    "com.bilab.plugin.dualtarget" -> dualTargetBytes
                    else -> null
                }
            }
        }
        val ijkRuntime = TierCPluginRuntime(
            bootLedger = PluginBootLedger(InMemoryBootLedgerStore()),
            classLoaderFactory = { manifest, _, parent -> IsolatedTestLoader(manifest.entryClass!!, parent) }
        )
        val ijkResult = PluginBootstrap.bootstrap(
            pluginIndexDigest = scopedDigest,
            hostVersionCode = HOST_VERSION,
            hostAppInfo = HostAppInfo("com.custom.bili", HOST_VERSION, "9.21.0", "com.custom.bili:ijkservice", "arm64-v8a"),
            themeSnapshot = THEME_SNAPSHOT,
            hostClassLoader = javaClass.classLoader,
            source = trackingSource,
            tierBRuntime = TierBPluginRuntime(ContentFilterPipeline()),
            tierCRuntime = ijkRuntime,
            signerRegistry = registry,
            diagnosticsSink = null
        )
        assertEquals(PluginBootstrapStatus.SUCCEEDED, ijkResult.status)
        assertEquals(listOf("com.bilab.plugin.dualtarget"), fetchedIds)
        assertEquals(listOf("com.bilab.plugin.dualtarget"), ijkResult.activeTierCIds)
        assertTrue(ijkResult.quarantined.isEmpty())

        // 4. HostPluginPackageFiles.moveStagedPackage replaces existing target cleanly.
        val dir = tempFolder.newFolder("staged_move")
        val target = File(dir, "pkg.bilp").apply { writeText("old-content") }
        val staged = File(dir, "pkg.tmp").apply { writeText("new-verified-content") }
        assertTrue(HostPluginPackageFiles.moveStagedPackage(staged, target))
        assertEquals("new-verified-content", target.readText())
        assertFalse(staged.exists())
    }

    @Test
    fun bootstrapSucceedsWhenSourcePrepareCacheThrows() {
        val signerFixture = createEcdsaSigner("official-cache-fail")
        val registry = TrustedSignerRegistry(listOf(signerFixture.signer))
        val mainOnlyBytes = buildDualTargetBilp(
            pluginId = "com.bilab.plugin.mainonly",
            entryClass = Wave4MainOnlyPlugin::class.java.name,
            targetProcesses = setOf(PluginProcessScope.MAIN),
            signer = signerFixture.signer,
            privateKey = signerFixture.privateKey
        )
        val entries = listOf(
            PluginIndexEntry(
                pluginId = "com.bilab.plugin.mainonly",
                versionCode = 1,
                versionName = "1.0.0",
                tier = PluginTier.SIGNED_CODE,
                enabled = true,
                packageSha256 = sha256Hex(mainOnlyBytes),
                publicKeySha256 = signerFixture.signer.publicKeySha256,
                permissions = setOf(PluginPermission.L2_ADAPT_AND_HOOK)
            )
        )
        val indexDoc = PluginIndexDocument(revision = 1L, entries = entries)
        val indexJson = PluginIndexCodec.encodeJson(indexDoc)
        val indexDigest = PluginIndexCodec.canonicalDigest(indexDoc)
        val prepareCalled = AtomicBoolean(false)

        val pkgSource = object : PluginPackageSource {
            override fun prepareCache(root: File, entries: List<PluginIndexEntry>) {
                prepareCalled.set(true)
                throw java.io.IOException("disk read-only")
            }

            override fun fetchIndexJson(): String = indexJson

            override fun fetchPackageBytes(entry: PluginIndexEntry): ByteArray? =
                if (entry.pluginId == "com.bilab.plugin.mainonly") mainOnlyBytes else null
        }

        val runtime = TierCPluginRuntime(
            bootLedger = PluginBootLedger(InMemoryBootLedgerStore()),
            classLoaderFactory = { manifest, _, parent -> IsolatedTestLoader(manifest.entryClass!!, parent) }
        )
        val result = PluginBootstrap.bootstrap(
            pluginIndexDigest = indexDigest,
            hostVersionCode = HOST_VERSION,
            hostAppInfo = HostAppInfo("tv.danmaku.bili", HOST_VERSION, "9.21.0", "tv.danmaku.bili", "arm64-v8a"),
            themeSnapshot = THEME_SNAPSHOT,
            hostClassLoader = javaClass.classLoader,
            source = pkgSource,
            tierBRuntime = TierBPluginRuntime(
                com.Bilibili_Innocent_Lab.xposedmodule.plugin.runtime.ContentFilterPipeline()
            ),
            tierCRuntime = runtime,
            signerRegistry = registry,
            diagnosticsSink = null,
            cacheDir = tempFolder.newFolder("prepare_cache_fail_root")
        )
        assertTrue(prepareCalled.get())
        assertEquals(PluginBootstrapStatus.SUCCEEDED, result.status)
        assertTrue("com.bilab.plugin.mainonly" in result.activeTierCIds)
        runtime.unloadAll()
    }

    @Test
    fun tierCRuntimeEvaluatesV2NativePayloadReadinessByHostAbi() {
        val signerFixture = createEcdsaSigner("official-native-abi")
        val registry = TrustedSignerRegistry(listOf(signerFixture.signer))
        val elf64 = TestElf16KbBuilder.buildElf64(16384L)
        val pkgId = "com.bilab.plugin.nativecap"
        val payloadSpecs = listOf(
            "payloads/host.media.audio_ort/arm64-v8a/libort.so" to
                Triple("host.media.audio_ort", "arm64-v8a" to BilpPayloadKind.NATIVE_LIB, elf64)
        )
        val payloadEntries = payloadSpecs.map { (path, spec) ->
            BilpPayloadEntry(
                path = path,
                capabilityId = spec.first,
                abi = spec.second.first,
                kind = spec.second.second,
                size = spec.third.size.toLong(),
                sha256 = sha256Hex(spec.third)
            )
        }
        val manifestObj = org.json.JSONObject()
            .put("id", pkgId)
            .put("versionCode", 1)
            .put("versionName", "1.0.0")
            .put("displayName", "Native Cap Plugin")
            .put("tier", PluginTier.SIGNED_CODE.name)
            .put("minApiLevel", 1)
            .put("maxApiLevel", 2)
            .put("minHostVersionCode", 9000000L)
            .put("maxHostVersionCode", 9999999L)
            .put(
                "permissions",
                org.json.JSONArray(
                    listOf(
                        PluginPermission.L2_ADAPT_AND_HOOK.name,
                        PluginPermission.L3_NATIVE_OR_PRIVILEGED.name
                    )
                )
            )
            .put("entryClass", Wave4NativeCapPlugin::class.java.name)
            .put("publicKeySha256", signerFixture.signer.publicKeySha256)
            .put(
                "requires",
                org.json.JSONArray().put(
                    org.json.JSONObject()
                        .put("capabilityId", "host.media.audio_ort")
                        .put("minVersion", 1)
                        .put("maxVersion", 1)
                        .put("accessMode", PluginCapabilityAccessMode.OBSERVE.name)
                )
            )
        val unsigned = LinkedHashMap<String, ByteArray>().apply {
            put(BilpPackageVerifier.ENTRY_MANIFEST, manifestObj.toString().toByteArray(Charsets.UTF_8))
            put(
                BilpPackageVerifier.ENTRY_PAYLOAD_INDEX,
                BilpPayloadIndexCodec.encodeJson(BilpPayloadIndex(2, payloadEntries)).toByteArray(Charsets.UTF_8)
            )
            put("classes.dex", MINIMAL_DEX_BYTES)
            for ((path, spec) in payloadSpecs) {
                put(path, spec.third)
            }
        }
        val sigJson = PluginSignatureVerifier.signPayloadSha256(
            payloadSha256 = BilpPackageVerifier.computeSignableDigest(unsigned),
            keyId = signerFixture.signer.keyId,
            algorithm = signerFixture.signer.algorithm,
            privateKey = signerFixture.privateKey,
            publicKeySha256 = signerFixture.signer.publicKeySha256
        ).toByteArray(Charsets.UTF_8)
        val pkgFile = tempFolder.newFile("native-cap-v2.bilp")
        pkgFile.writeBytes(
            TestZipBuilder.buildZipBytes(
                LinkedHashMap(unsigned).apply { put(BilpPackageVerifier.ENTRY_SIGNATURE, sigJson) }
            )
        )

        val bundle = BilpPackageVerifier.verify(pkgFile, HOST_VERSION, registry)

        val runtimeArm64 = TierCPluginRuntime(
            bootLedger = PluginBootLedger(InMemoryBootLedgerStore()),
            nativeLibRootDir = tempFolder.newFolder("native_arm64"),
            classLoaderFactory = { manifest, _, parent -> IsolatedTestLoader(manifest.entryClass!!, parent) }
        )
        val loadedArm64 = runtimeArm64.activate(
            bundle = bundle,
            packageFile = pkgFile,
            hostAppInfo = HostAppInfo("tv.danmaku.bili", HOST_VERSION, "9.21.0", "tv.danmaku.bili", "arm64-v8a"),
            themeSnapshot = THEME_SNAPSHOT,
            hostClassLoader = javaClass.classLoader
        )
        assertNotNull(loadedArm64)
        assertTrue(
            loadedArm64!!.hostContext.capabilityClient.prepare("host.media.audio_ort")
                is com.bilab.plugin.api.model.CapabilityPrepareResult.Ready
        )
        val acquired = loadedArm64.hostContext.capabilityClient.acquire(
            "host.media.audio_ort",
            PluginCapabilityAccessMode.OBSERVE
        ) as? com.bilab.plugin.api.model.CapabilityAcquireResult.Acquired
        assertNotNull(acquired)
        acquired!!.handle.close()
        runtimeArm64.unloadAll()

        val runtimeX86 = TierCPluginRuntime(
            bootLedger = PluginBootLedger(InMemoryBootLedgerStore()),
            nativeLibRootDir = tempFolder.newFolder("native_x86"),
            classLoaderFactory = { manifest, _, parent -> IsolatedTestLoader(manifest.entryClass!!, parent) }
        )
        val loadedX86 = runtimeX86.activate(
            bundle = bundle,
            packageFile = pkgFile,
            hostAppInfo = HostAppInfo("tv.danmaku.bili", HOST_VERSION, "9.21.0", "tv.danmaku.bili", "x86_64"),
            themeSnapshot = THEME_SNAPSHOT,
            hostClassLoader = javaClass.classLoader
        )
        assertNotNull(loadedX86)
        val x86Prep = loadedX86!!.hostContext.capabilityClient.prepare("host.media.audio_ort")
            as? com.bilab.plugin.api.model.CapabilityPrepareResult.Failed
        assertNotNull(x86Prep)
        assertEquals(
            com.bilab.plugin.api.model.PluginCapabilityFailureReason.PREPARING,
            x86Prep!!.reason
        )
        runtimeX86.unloadAll()
    }

    @Test
    fun extractVerifiedNativeLibrariesReturnsNullForNullBlankOrUnsupportedAbi() {
        val signerFixture = createEcdsaSigner("official-ext-abi")
        val registry = TrustedSignerRegistry(listOf(signerFixture.signer))
        val elf64 = TestElf16KbBuilder.buildElf64(16384L)
        val manifestObj = org.json.JSONObject()
            .put("id", "com.bilab.plugin.v1ext")
            .put("versionCode", 1)
            .put("versionName", "1.0.0")
            .put("displayName", "V1 Native Ext")
            .put("tier", PluginTier.SIGNED_CODE.name)
            .put("minApiLevel", 1)
            .put("maxApiLevel", 1)
            .put("minHostVersionCode", 9000000L)
            .put("maxHostVersionCode", 9999999L)
            .put(
                "permissions",
                org.json.JSONArray(listOf(PluginPermission.L3_NATIVE_OR_PRIVILEGED.name))
            )
            .put("entryClass", Wave4MainOnlyPlugin::class.java.name)
            .put("publicKeySha256", signerFixture.signer.publicKeySha256)
        val unsigned = linkedMapOf(
            BilpPackageVerifier.ENTRY_MANIFEST to manifestObj.toString().toByteArray(Charsets.UTF_8),
            "classes.dex" to MINIMAL_DEX_BYTES,
            "lib/arm64-v8a/libort.so" to elf64
        )
        val sigJson = PluginSignatureVerifier.signPayloadSha256(
            payloadSha256 = BilpPackageVerifier.computeSignableDigest(unsigned),
            keyId = signerFixture.signer.keyId,
            algorithm = signerFixture.signer.algorithm,
            privateKey = signerFixture.privateKey,
            publicKeySha256 = signerFixture.signer.publicKeySha256
        ).toByteArray(Charsets.UTF_8)
        val pkgBytes = TestZipBuilder.buildZipBytes(
            LinkedHashMap(unsigned).apply { put(BilpPackageVerifier.ENTRY_SIGNATURE, sigJson) }
        )
        val bundle = BilpPackageVerifier.verify(pkgBytes, HOST_VERSION, registry)
        val extRoot = tempFolder.newFolder("extract_abi_filter")

        org.junit.Assert.assertNull(TierCPluginRuntime.extractVerifiedNativeLibraries(bundle.manifest, pkgBytes, extRoot, null))
        org.junit.Assert.assertNull(TierCPluginRuntime.extractVerifiedNativeLibraries(bundle.manifest, pkgBytes, extRoot, "   "))
        org.junit.Assert.assertNull(TierCPluginRuntime.extractVerifiedNativeLibraries(bundle.manifest, pkgBytes, extRoot, "x86_64"))
        assertNotNull(TierCPluginRuntime.extractVerifiedNativeLibraries(bundle.manifest, pkgBytes, extRoot, "arm64-v8a"))
    }

    private fun buildElf32(pageAlign: Long = 4096L): ByteArray {
        val totalSize = 52 + 32
        val bytes = ByteArray(totalSize)
        val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        bytes[0] = 0x7F
        bytes[1] = 'E'.code.toByte()
        bytes[2] = 'L'.code.toByte()
        bytes[3] = 'F'.code.toByte()
        bytes[4] = 1 // ELFCLASS32
        bytes[5] = 1 // ELFDATA2LSB
        bytes[6] = 1 // EV_CURRENT
        buf.putShort(16, 3.toShort()) // ET_DYN
        buf.putShort(18, 40.toShort()) // EM_ARM
        buf.putInt(20, 1)
        buf.putInt(28, 52) // e_phoff
        buf.putShort(42, 32.toShort()) // e_phentsize
        buf.putShort(44, 1.toShort()) // e_phnum
        buf.putInt(52, 1) // PT_LOAD
        buf.putInt(56, 0) // p_offset
        buf.putInt(60, 0) // p_vaddr
        buf.putInt(64, 0) // p_paddr
        buf.putInt(68, totalSize) // p_filesz
        buf.putInt(72, totalSize) // p_memsz
        buf.putInt(76, 5) // PF_R | PF_X
        buf.putInt(80, pageAlign.toInt())
        return bytes
    }

    private fun writeV2BilpFile(
        target: File,
        pluginId: String,
        versionCode: Int = 1,
        signer: TrustedSigner,
        privateKey: PrivateKey,
        permissions: Set<PluginPermission>,
        payloadSpecs: List<Pair<String, Triple<String, Pair<String?, BilpPayloadKind>, ByteArray>>>,
        extraRawEntries: Map<String, ByteArray> = emptyMap(),
        overrideIndexShaForPath: Map<String, String> = emptyMap()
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
                sha256 = overrideIndexShaForPath[path] ?: sha256Hex(rawBytes)
            )
        }
        val payloadIndexJson = BilpPayloadIndexCodec.encodeJson(
            BilpPayloadIndex(formatVersion = 2, entries = indexEntries)
        ).toByteArray(Charsets.UTF_8)

        val manifestObj = JSONObject()
            .put("id", pluginId)
            .put("versionCode", versionCode)
            .put("versionName", "$versionCode.0.0")
            .put("displayName", "V2 $pluginId")
            .put("tier", "SIGNED_CODE")
            .put("minApiLevel", 1)
            .put("maxApiLevel", 1)
            .put("minHostVersionCode", 9000000L)
            .put("maxHostVersionCode", 9999999L)
            .put("permissions", JSONArray(permissions.map { it.name }))
            .put("entryClass", Wave4DualProcessPlugin::class.java.name)
            .put("publicKeySha256", signer.publicKeySha256)

        val unsigned = LinkedHashMap<String, ByteArray>().apply {
            put(BilpPackageVerifier.ENTRY_MANIFEST, manifestObj.toString().toByteArray(Charsets.UTF_8))
            put(BilpPackageVerifier.ENTRY_PAYLOAD_INDEX, payloadIndexJson)
            put("classes.dex", MINIMAL_DEX_BYTES)
            for ((path, spec) in payloadSpecs) {
                put(path, spec.third)
            }
            for ((path, raw) in extraRawEntries) {
                put(path, raw)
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

    private fun buildDualTargetBilp(
        pluginId: String,
        entryClass: String,
        targetProcesses: Set<PluginProcessScope>,
        signer: TrustedSigner,
        privateKey: PrivateKey
    ): ByteArray {
        val manifestObj = JSONObject()
            .put("id", pluginId)
            .put("versionCode", 1)
            .put("versionName", "1.0.0")
            .put("displayName", "Proc $pluginId")
            .put("tier", "SIGNED_CODE")
            .put("minApiLevel", 1)
            .put("maxApiLevel", 1)
            .put("minHostVersionCode", 9000000L)
            .put("maxHostVersionCode", 9999999L)
            .put("permissions", JSONArray(listOf(PluginPermission.L2_ADAPT_AND_HOOK.name)))
            .put("targetProcesses", JSONArray(targetProcesses.map { it.name }))
            .put("entryClass", entryClass)
            .put("publicKeySha256", signer.publicKeySha256)
        val unsigned = linkedMapOf(
            BilpPackageVerifier.ENTRY_MANIFEST to manifestObj.toString().toByteArray(Charsets.UTF_8),
            "classes.dex" to MINIMAL_DEX_BYTES
        )
        val signableDigest = BilpPackageVerifier.computeSignableDigest(unsigned)
        val sigJson = PluginSignatureVerifier.signPayloadSha256(
            payloadSha256 = signableDigest,
            keyId = signer.keyId,
            algorithm = signer.algorithm,
            privateKey = privateKey,
            publicKeySha256 = signer.publicKeySha256
        ).toByteArray(Charsets.UTF_8)
        return TestZipBuilder.buildZipBytes(
            LinkedHashMap(unsigned).apply { put(BilpPackageVerifier.ENTRY_SIGNATURE, sigJson) }
        )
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

    private fun emptyAdaptResult(): VersionAdapter.AdaptResult = VersionAdapter.AdaptResult(
        biliVersionCode = 9210000,
        ts = 1L,
        commentLow = null,
        commentHigh = null,
        mineEntry = null,
        pause = VersionAdapter.PausePoints(emptyList(), null, null, null),
        banner = null,
        homeTopBar = null,
        mineVip = null,
        blockUpdate = null,
        dynamicTabs = null,
        fullNumbers = null,
        playerPortrait = null,
        playerStatusBar = null,
        homeRecommendFeed = null,
        videoRelate = null,
        homeTabs = null,
        homeComponents = null,
        mineComponents = null,
        storyFeed = null,
        bottomBar = null,
        playerQuality = null,
        teenagersMode = null,
        commentPurify = null,
        commentFilter = null,
        hostFingerprint = "fp",
        protocolFingerprint = "proto",
        diagnostics = emptyList(),
        coverage = null
    )

    private fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256")
            .digest(bytes)
            .joinToString("") { "%02x".format(Locale.ROOT, it) }

    private class IsolatedTestLoader(
        private val targetClassName: String,
        parent: ClassLoader
    ) : ClassLoader(parent) {
        override fun loadClass(name: String, resolve: Boolean): Class<*> {
            val simpleSessionName = SimpleWave4Session::class.java.name
            if (name == targetClassName ||
                name.startsWith("$targetClassName$") ||
                name == simpleSessionName ||
                name.startsWith("$simpleSessionName$")
            ) {
                findLoadedClass(name)?.let { return it }
                val res = name.replace('.', '/') + ".class"
                val bytes = requireNotNull(
                    PluginWave4StreamingAndNativeTest::class.java.classLoader?.getResourceAsStream(res)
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
        private val MINIMAL_DEX_BYTES = byteArrayOf(0x64, 0x65, 0x78, 0x0a, 0x30, 0x33, 0x35, 0x00)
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

internal class Wave4MainOnlyPlugin : BilPlugin {
    override val manifest: PluginManifest = PluginManifest(
        id = "com.bilab.plugin.mainonly",
        versionCode = 1,
        versionName = "1.0.0",
        displayName = "Main Only",
        tier = PluginTier.SIGNED_CODE,
        permissions = setOf(PluginPermission.L2_ADAPT_AND_HOOK),
        entryClass = Wave4MainOnlyPlugin::class.java.name,
        targetProcesses = setOf(PluginProcessScope.MAIN)
    )

    override fun onLoad(host: PluginHostContext): PluginSession = SimpleWave4Session(manifest.id)
}

internal class Wave4DualProcessPlugin : BilPlugin {
    override val manifest: PluginManifest = PluginManifest(
        id = "com.bilab.plugin.dualtarget",
        versionCode = 1,
        versionName = "1.0.0",
        displayName = "Dual Target",
        tier = PluginTier.SIGNED_CODE,
        permissions = setOf(PluginPermission.L2_ADAPT_AND_HOOK),
        entryClass = Wave4DualProcessPlugin::class.java.name,
        targetProcesses = setOf(PluginProcessScope.MAIN, PluginProcessScope.IJK_SERVICE)
    )

    override fun onLoad(host: PluginHostContext): PluginSession = SimpleWave4Session(manifest.id)
}

internal class Wave4NativeCapPlugin : BilPlugin {
    override val manifest: PluginManifest = PluginManifest(
        id = "com.bilab.plugin.nativecap",
        versionCode = 1,
        versionName = "1.0.0",
        displayName = "Native Cap Plugin",
        tier = PluginTier.SIGNED_CODE,
        permissions = setOf(PluginPermission.L2_ADAPT_AND_HOOK, PluginPermission.L3_NATIVE_OR_PRIVILEGED),
        entryClass = Wave4NativeCapPlugin::class.java.name,
        requires = listOf(
            PluginCapabilityRequirement(
                capabilityId = "host.media.audio_ort",
                versionRange = CapabilityVersionRange(1, 1),
                accessMode = PluginCapabilityAccessMode.OBSERVE
            )
        )
    )

    override fun onLoad(host: PluginHostContext): PluginSession = SimpleWave4Session(manifest.id)
}

private class SimpleWave4Session(override val pluginId: String) : PluginSession {
    private val active = AtomicBoolean(true)
    override val isActive: Boolean get() = active.get()
    override fun close() {
        active.set(false)
    }
}

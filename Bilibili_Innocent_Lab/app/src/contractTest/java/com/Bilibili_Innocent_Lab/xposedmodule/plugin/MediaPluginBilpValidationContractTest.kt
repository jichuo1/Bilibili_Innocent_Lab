// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.Bilibili_Innocent_Lab.xposedmodule.plugin

import com.Bilibili_Innocent_Lab.xposedmodule.contract.SourceContract
import com.Bilibili_Innocent_Lab.xposedmodule.contract.after
import com.Bilibili_Innocent_Lab.xposedmodule.contract.before
import java.io.ByteArrayOutputStream
import java.io.File
import java.lang.reflect.InvocationTargetException
import java.net.URLClassLoader
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets
import java.security.KeyPairGenerator
import java.security.PrivateKey
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.util.Base64
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * 官方 `.bilp v2` 插件包 DEX 边界校验契约：
 * - 插件构建任务必须经 `BilDexClassDefCheck` 解析 DEX `class_defs` 检查是否定义了 `:plugin-api` 类，
 *   禁止以全文子串扫描误杀合法引用 `:plugin-api`（如 `PluginManifest`）的声明式插件入口；
 * - 对合法引用放行、对实际定义禁用包前缀或空 `class_defs` / 损坏 DEX 严格失败封闭。
 */
class MediaPluginBilpValidationContractTest {

    @Test
    fun mediaPluginBuildScriptsValidateDexClassDefsWithoutRawSubstringFalsePositives() {
        for (relPath in listOf(
            "plugins/audio-ort/build.gradle.kts",
            "plugins/frame-rife/build.gradle.kts",
            "plugins/comment-classifier/build.gradle.kts",
            "plugins/comment-visibility/build.gradle.kts",
            "plugins/sponsorblock/build.gradle.kts",
            "plugins/visual-sr-cls/build.gradle.kts"
        )) {
            val script = SourceContract.readRepoFile(relPath)
            assertTrue(
                "$relPath must import BilDexClassDefCheck",
                script.contains("import com.bilibili.innocentlab.buildlogic.BilDexClassDefCheck")
            )
            assertTrue(
                "$relPath must inspect DEX class_defs via verifyNoDefinedPackagePrefix",
                script.contains(
                    "BilDexClassDefCheck.verifyNoDefinedPackagePrefix(\n" +
                        "                        bytes,\n" +
                        "                        name,\n" +
                        "                        \"Lcom/bilab/plugin/api/\"\n" +
                        "                    )"
                )
            )
            assertFalse(
                "$relPath must not use raw byte substring matching on PluginManifest;",
                script.contains(".contains(\"Lcom/bilab/plugin/api/model/PluginManifest;\")")
            )
        }
    }

    @Test
    fun appBuildWiresR8PluginRuntimeAbiVerificationOnApkAndMinifyOutputs() {
        val appBuild = SourceContract.readRepoFile("app/build.gradle.kts")
        assertTrue(
            "app/build.gradle.kts VerifyMediaApk must call BilDexClassDefCheck.verifyPluginRuntimeAbi",
            appBuild.contains("BilDexClassDefCheck.verifyPluginRuntimeAbi(\n                    apkDexFiles,\n                    apk.name\n                )")
        )
        assertTrue(
            "app/build.gradle.kts must register verifyReleasePluginRuntimeAbi task",
            appBuild.contains("register<VerifyPluginRuntimeAbiDexTask>(\n    \"verifyReleasePluginRuntimeAbi\"\n)")
        )
        assertTrue(
            "app/build.gradle.kts must finalize minifyReleaseWithR8 with verifyReleasePluginRuntimeAbi",
            appBuild.contains("it.name == \"minifyReleaseWithR8\"") &&
                appBuild.contains("finalizedBy(verifyReleasePluginRuntimeAbi)")
        )
    }

    @Test
    fun dexClassDefCheckAcceptsApiReferencesAndRejectsDefinedLeaksOrCorruptDex() {
        val checker = loadBilDexClassDefCheck()
        val readDefined = checker.getMethod(
            "readDefinedClassDescriptors",
            ByteArray::class.java,
            String::class.java
        )
        val verifyPrefix = checker.getMethod(
            "verifyNoDefinedPackagePrefix",
            ByteArray::class.java,
            String::class.java,
            String::class.java
        )

        // Scenario 1: DEX references PluginManifest in string_ids/type_ids, only defines plugin entry.
        val validPluginDex = buildSyntheticDex(
            typeDescriptors = listOf(
                "Lcom/bilab/plugin/api/model/PluginManifest;",
                "Lcom/bilab/plugin/audio/ort/AudioOrtPluginEntry;"
            ),
            definedTypeIndices = listOf(1)
        )
        verifyPrefix.invoke(null, validPluginDex, "classes.dex", "Lcom/bilab/plugin/api/")
        @Suppress("UNCHECKED_CAST")
        val defined = readDefined.invoke(null, validPluginDex, "classes.dex") as Set<String>
        assertEquals(setOf("Lcom/bilab/plugin/audio/ort/AudioOrtPluginEntry;"), defined)

        // Scenario 2: DEX actually defines a class inside :plugin-api -> must fail closed.
        val leakedDex = buildSyntheticDex(
            typeDescriptors = listOf(
                "Lcom/bilab/plugin/api/model/PluginManifest;",
                "Lcom/bilab/plugin/audio/ort/AudioOrtPluginEntry;"
            ),
            definedTypeIndices = listOf(0, 1)
        )
        assertInvocationFailsWith(IllegalStateException::class.java, "PluginManifest") {
            verifyPrefix.invoke(null, leakedDex, "classes.dex", "Lcom/bilab/plugin/api/")
        }

        // Scenario 3: Valid DEX with zero class_defs -> must fail closed.
        val emptyClassDefsDex = buildSyntheticDex(
            typeDescriptors = listOf("Lcom/bilab/plugin/api/model/PluginManifest;"),
            definedTypeIndices = emptyList()
        )
        assertInvocationFailsWith(IllegalStateException::class.java, "zero class_defs") {
            verifyPrefix.invoke(null, emptyClassDefsDex, "classes.dex", "Lcom/bilab/plugin/api/")
        }

        // Scenario 4: Corrupt / truncated DEX -> must fail closed.
        assertInvocationFailsWith(IllegalStateException::class.java, "magic") {
            readDefined.invoke(null, ByteArray(128) { 0x41 }, "corrupt.dex")
        }
        assertInvocationFailsWith(IllegalStateException::class.java, "too small") {
            readDefined.invoke(null, ByteArray(16), "tiny.dex")
        }
    }

    @Test
    fun pluginRuntimeAbiCheckAcceptsCompleteAbiAndRejectsMissingOrObfuscatedSignatures() {
        val checker = loadBilDexClassDefCheck()
        val verifyAbi = checker.getMethod(
            "verifyPluginRuntimeAbi",
            List::class.java,
            String::class.java
        )

        val validDex = buildSyntheticAbiDex()
        verifyAbi.invoke(null, listOf(validDex), "synthetic-valid")

        val obfuscatedDex = buildSyntheticAbiDex(AbiFault.OBFUSCATED_MARKER)
        assertInvocationFailsWith(IllegalStateException::class.java, "DefaultConstructorMarker") {
            verifyAbi.invoke(null, listOf(obfuscatedDex), "synthetic-obfuscated")
        }

        for ((fault, missing) in listOf(
            AbiFault.RENAMED_ON_LOAD to "BilPlugin;->onLoad(",
            AbiFault.STATIC_ON_LOAD to "BilPlugin;->onLoad(",
            AbiFault.INHERITED_MANIFEST_CONSTRUCTOR to "PluginManifest;-><init>(",
            AbiFault.RENAMED_SR_CLASSIFY_RGBA to "PluginSrSceneClassifier;->classifyRgba(",
            AbiFault.WRONG_SR_OPEN_RESULT_CTOR to "PluginSrSceneClassifierOpenResult;-><init>("
        )) {
            assertInvocationFailsWith(IllegalStateException::class.java, missing) {
                verifyAbi.invoke(null, listOf(buildSyntheticAbiDex(fault)), fault.name)
            }
        }

        val strippedDex = buildSyntheticDex(
            typeDescriptors = listOf("Lcom/bilab/plugin/api/spi/BilPlugin;"),
            definedTypeIndices = listOf(0)
        )
        assertInvocationFailsWith(IllegalStateException::class.java, "missingClasses") {
            verifyAbi.invoke(null, listOf(strippedDex), "synthetic-stripped")
        }
    }

    @Test
    fun commentVisibilityModuleIsRegisteredInsideMediaPluginsGate() {
        val settings = SourceContract.readRepoFile("settings.gradle.kts")
        val gateAnchor = "if (providers.gradleProperty(\"innocentLab.includeMediaPlugins\").orNull == \"true\")"
        val mediaPluginsBlock = settings.after(gateAnchor).before("\n}")
        assertTrue(
            "comment-visibility must be included inside innocentLab.includeMediaPlugins gate",
            mediaPluginsBlock.contains("\":plugins:comment-visibility\"")
        )
        assertFalse(
            "comment-visibility must not be unconditionally included before the mediaPlugins gate",
            settings.before(gateAnchor).contains("\":plugins:comment-visibility\"")
        )
        assertFalse(
            "comment-visibility must not be unconditionally included after the mediaPlugins gate",
            settings.after(gateAnchor).after("\n}").contains("\":plugins:comment-visibility\"")
        )
    }

    @Test
    fun commentVisibilityBilpScriptDeclaresPureDexSplitSettingsAndStrictValidation() {
        val script = SourceContract.readRepoFile("plugins/comment-visibility/build.gradle.kts")
        val pkgTask = script
            .after("abstract class PackageCommentVisibilityBilpTask : DefaultTask()")
            .before("abstract class ValidateCommentVisibilityBilpTask : DefaultTask()")
        val validateTask = script
            .after("abstract class ValidateCommentVisibilityBilpTask : DefaultTask()")
            .before("val bilpVersionCode =")

        for (token in listOf(
            "namespace = \"com.bilab.plugin.comment.visibility\"",
            "compileOnly(project(\":plugin-api\"))",
            "testImplementation(project(\":plugin-api\"))",
            "testImplementation(libs.junit)",
            "private const val PLUGIN_ID = \"com.bilab.plugin.comment.visibility\"",
            "private const val ENTRY_CLASS = \"com.bilab.plugin.comment.visibility.CommentVisibilityPluginEntry\"",
            "private const val CAPABILITY_EVIDENCE = \"host.comment.visibility_evidence\"",
            "private const val PAYLOAD_DEX_PATH = \"payloads/host.comment.visibility_evidence/comment_visibility.dex\"",
            "tasks.register<PackageCommentVisibilityBilpTask>(\"packageBilp\")",
            "tasks.register<ValidateCommentVisibilityBilpTask>(\"validateBilp\")",
            "providers.gradleProperty(\"bilp.versionCode\")",
            "providers.gradleProperty(\"bilp.versionName\")",
            ".orElse(1)",
            ".orElse(\"1.0.0\")",
            "\"displayName\":\"评论可见性核验\"",
            "\"tier\":\"SIGNED_CODE\"",
            "\"minApiLevel\":2,\"maxApiLevel\":2,\"minHostVersionCode\":1",
            "\"permissions\":[\"L1_CONTENT_FILTER\"]",
            "\"targetProcesses\":[\"MAIN\"]",
            "\"minVersion\":1,\"maxVersion\":1,\"accessMode\":\"OBSERVE\"",
            "\"key\":\"plg.com.bilab.plugin.comment.visibility.freshness\"",
            "\"options\":[\"1 分钟\",\"5 分钟\",\"15 分钟\"]",
            "\"defaultValue\":\"5 分钟\"",
            "过期后只展示证据不足",
            "修改后重启生效",
            "不提供虚假的公开可见核验承诺",
            "plg.com.bilab.plugin.comment.visibility.auto_check_on_send",
            "plg.com.bilab.plugin.comment.visibility.recheck_delay",
            "plg.com.bilab.plugin.comment.visibility.anonymous_fingerprint"
        )) {
            assertTrue("comment-visibility build script missing required token: $token", script.contains(token))
        }

        for (token in listOf(
            "BilBilpPureDexSupport.isRootEntryClassFile(rel)",
            "BilBilpPureDexSupport.verifyCommentVisibilityDexLayout(rootDex, runtimeDex)",
            "BilBilpPureDexSupport.resolveSigningMaterial(",
            "BilBilpPureDexSupport.computeSignableDigest(entries)",
            "BilBilpPureDexSupport.signEnvelope(material, signableDigest)",
            "BilBilpPureDexSupport.writeDeterministicZip(target, entries)"
        )) {
            assertTrue("packageBilp task missing required logic: $token", pkgTask.contains(token))
        }

        for (token in listOf(
            "BilDexClassDefCheck.verifyNoDefinedPackagePrefix(",
            "BilBilpPureDexSupport.verifyCommentVisibilityDexLayout(rootDex, payloadDex)",
            "BilBilpPureDexSupport.computeSignableDigest(entries)",
            "\"META-INF/BILP_SIGNER.json\" !in entries",
            "\"payload-index.json\" in entries",
            "\"settings_schema.json\" in entries",
            "\"META-INF/BILP_SIG.json\" in entries",
            "pe[\"sha256\"] == BilBilpPureDexSupport.sha256Hex(payloadDex)",
            "4L * 1024L * 1024L",
            "MAX_SINGLE_ENTRY_BYTES",
            "MAX_TOTAL_UNCOMPRESSED_BYTES"
        )) {
            assertTrue("validateBilp task missing required check: $token", validateTask.contains(token))
        }

        for (forbidden in listOf(
            "externalNativeBuild",
            "abiFilters",
            "CMakeLists.txt",
            "allowExternalSelfSigned",
            "\"NATIVE_LIB\""
        )) {
            assertFalse("Pure-DEX comment-visibility build must not reference $forbidden", script.contains(forbidden))
        }
        assertFalse(
            "comment-visibility must not add implementation(...) production dependencies",
            Regex("""\bimplementation\s*\(""").containsMatchIn(script)
        )
    }

    @Test
    fun commentVisibilityDexShardSeparationAndFactoryPresenceAreEnforced() {
        val supportClass = loadBilBilpPureDexSupport()
        val verifyLayout = supportClass.getMethod(
            "verifyCommentVisibilityDexLayout",
            ByteArray::class.java,
            ByteArray::class.java
        )
        val isRootEntryFile = supportClass.getMethod("isRootEntryClassFile", String::class.java)

        val entryPrefix = "com/bilab/plugin/comment/visibility/"
        assertTrue(isRootEntryFile.invoke(null, "${entryPrefix}CommentVisibilityPluginEntry.class") as Boolean)
        assertTrue(isRootEntryFile.invoke(null, "${entryPrefix}CommentVisibilityPluginEntry\$Session.class") as Boolean)
        assertFalse(isRootEntryFile.invoke(null, "${entryPrefix}CommentVisibilityPluginEntryKt.class") as Boolean)
        assertFalse(isRootEntryFile.invoke(null, "${entryPrefix}CommentVisibilityPluginFactory.class") as Boolean)
        assertFalse(isRootEntryFile.invoke(null, "${entryPrefix}evidence/CommentEvidenceReducer.class") as Boolean)

        val apiDesc = "Lcom/bilab/plugin/api/model/PluginManifest;"
        val entryDesc = "Lcom/bilab/plugin/comment/visibility/CommentVisibilityPluginEntry;"
        val entryInnerDesc = "Lcom/bilab/plugin/comment/visibility/CommentVisibilityPluginEntry\$Session;"
        val factoryDesc = "Lcom/bilab/plugin/comment/visibility/CommentVisibilityPluginFactory;"
        val evidenceDesc = "Lcom/bilab/plugin/comment/visibility/evidence/CommentEvidenceReducer;"
        val runtimeHelperDesc = "Lcom/bilab/plugin/comment/visibility/CommentVisibilityRuntime;"
        val kotlinIntrinsicsDesc = "Lkotlin/jvm/internal/Intrinsics;"

        fun dexWith(defined: List<String>, referenced: List<String> = listOf(apiDesc)): ByteArray {
            val all = (defined + referenced).distinct()
            val indices = defined.map { all.indexOf(it) }
            return buildSyntheticDex(all, indices)
        }

        // Root references PluginManifest/Factory and payload references Entry via type_ids only:
        // class_defs inspection must allow cross-shard and :plugin-api external references.
        val validRoot = dexWith(
            defined = listOf(entryDesc, entryInnerDesc),
            referenced = listOf(apiDesc, factoryDesc)
        )
        val validPayload = dexWith(
            defined = listOf(factoryDesc, evidenceDesc, runtimeHelperDesc, kotlinIntrinsicsDesc),
            referenced = listOf(entryDesc, apiDesc)
        )
        verifyLayout.invoke(null, validRoot, validPayload)

        assertInvocationFailsWith(IllegalStateException::class.java, "Root classes.dex") {
            verifyLayout.invoke(null, dexWith(listOf(entryDesc, factoryDesc)), validPayload)
        }
        assertInvocationFailsWith(IllegalStateException::class.java, "Root classes.dex") {
            verifyLayout.invoke(null, dexWith(listOf(entryDesc, evidenceDesc)), validPayload)
        }
        assertInvocationFailsWith(IllegalStateException::class.java, "Root classes.dex") {
            verifyLayout.invoke(null, dexWith(listOf(entryDesc, kotlinIntrinsicsDesc)), validPayload)
        }
        assertInvocationFailsWith(IllegalStateException::class.java, "missing required entry") {
            verifyLayout.invoke(null, dexWith(listOf(entryInnerDesc)), validPayload)
        }
        assertInvocationFailsWith(IllegalStateException::class.java, "contains zero class_defs") {
            verifyLayout.invoke(null, dexWith(emptyList(), listOf(entryDesc)), validPayload)
        }
        assertInvocationFailsWith(IllegalStateException::class.java, "defined forbidden classes") {
            verifyLayout.invoke(null, dexWith(listOf(entryDesc, apiDesc)), validPayload)
        }
        assertInvocationFailsWith(IllegalStateException::class.java, "missing required factory") {
            verifyLayout.invoke(null, validRoot, dexWith(listOf(evidenceDesc, runtimeHelperDesc)))
        }
        assertInvocationFailsWith(IllegalStateException::class.java, "must not define root entry") {
            verifyLayout.invoke(null, validRoot, dexWith(listOf(factoryDesc, evidenceDesc, entryDesc)))
        }
        assertInvocationFailsWith(IllegalStateException::class.java, "must not define root entry") {
            verifyLayout.invoke(null, validRoot, dexWith(listOf(factoryDesc, evidenceDesc, entryInnerDesc)))
        }
        assertInvocationFailsWith(IllegalStateException::class.java, "evidence runtime classes") {
            verifyLayout.invoke(null, validRoot, dexWith(listOf(factoryDesc, runtimeHelperDesc)))
        }
        assertInvocationFailsWith(IllegalStateException::class.java, "defined forbidden classes") {
            verifyLayout.invoke(null, validRoot, dexWith(listOf(factoryDesc, evidenceDesc, apiDesc)))
        }
        assertInvocationFailsWith(IllegalStateException::class.java, "too small to be a valid DEX") {
            verifyLayout.invoke(null, byteArrayOf(100, 101, 120), validPayload)
        }
    }

    @Test
    fun commentVisibilityCanonicalDigestSignatureAndKeyFailClosedAreEnforced() {
        val supportClass = loadBilBilpPureDexSupport()
        val materialClass = Class.forName(
            "com.bilibili.innocentlab.buildlogic.BilBilpPureDexSupport\$SigningMaterial",
            true,
            supportClass.classLoader
        )
        val digestMethod = supportClass.getMethod("computeSignableDigest", Map::class.java)
        val sha256Hex = supportClass.getMethod("sha256Hex", ByteArray::class.java)

        val entriesA = linkedMapOf(
            "manifest.json" to "{}".toByteArray(StandardCharsets.UTF_8),
            "classes.dex" to byteArrayOf(1, 2, 3, 4),
            "payloads/host.comment.visibility_evidence/comment_visibility.dex" to byteArrayOf(5, 6, 7)
        )
        val entriesB = linkedMapOf(
            "payloads/host.comment.visibility_evidence/comment_visibility.dex" to byteArrayOf(5, 6, 7),
            "classes.dex" to byteArrayOf(1, 2, 3, 4),
            "META-INF/BILP_SIG.json" to "must-be-excluded".toByteArray(StandardCharsets.UTF_8),
            "manifest.json" to "{}".toByteArray(StandardCharsets.UTF_8)
        )
        val digest = digestMethod.invoke(null, entriesA) as String
        assertEquals(digest, digestMethod.invoke(null, entriesB))

        val tamperedEntries = linkedMapOf(
            "manifest.json" to "{}".toByteArray(StandardCharsets.UTF_8),
            "classes.dex" to byteArrayOf(1, 2, 3, 9),
            "payloads/host.comment.visibility_evidence/comment_visibility.dex" to byteArrayOf(5, 6, 7)
        )
        assertFalse(digest == digestMethod.invoke(null, tamperedEntries))

        // Pure in-memory EC key pair: no files, environment secrets or real signing identity are touched.
        val kpg = KeyPairGenerator.getInstance("EC")
        kpg.initialize(ECGenParameterSpec("secp256r1"))
        val kp = kpg.generateKeyPair()
        val pubSha = sha256Hex.invoke(null, kp.public.encoded) as String
        val material = materialClass.getConstructor(
            String::class.java,
            String::class.java,
            PrivateKey::class.java,
            String::class.java
        ).newInstance("contract-in-memory-ec", "SHA256withECDSA", kp.private, pubSha)

        val signEnvelope = supportClass.getMethod("signEnvelope", materialClass, String::class.java)
        val envelope = JSONObject(signEnvelope.invoke(null, material, digest) as String)
        assertEquals(1, envelope.getInt("schemaVersion"))
        assertEquals("contract-in-memory-ec", envelope.getString("keyId"))
        assertEquals("SHA256withECDSA", envelope.getString("algorithm"))
        assertEquals(digest, envelope.getString("payloadSha256"))
        assertEquals(pubSha, envelope.getString("publicKeySha256"))

        val signedBytes = Base64.getDecoder().decode(envelope.getString("signature"))
        val verifier = Signature.getInstance("SHA256withECDSA")
        verifier.initVerify(kp.public)
        verifier.update("bilp.sig.v1:$digest".toByteArray(StandardCharsets.UTF_8))
        assertTrue(verifier.verify(signedBytes))

        val wrongDigestVerifier = Signature.getInstance("SHA256withECDSA")
        wrongDigestVerifier.initVerify(kp.public)
        wrongDigestVerifier.update("bilp.sig.v1:${"0".repeat(64)}".toByteArray(StandardCharsets.UTF_8))
        assertFalse(wrongDigestVerifier.verify(signedBytes))

        val resolveSigning = supportClass.getMethod(
            "resolveSigningMaterial",
            File::class.java,
            String::class.java,
            String::class.java,
            String::class.java,
            String::class.java,
            Boolean::class.javaPrimitiveType!!
        )
        assertInvocationFailsWith(IllegalStateException::class.java, "Missing BILP signing key") {
            resolveSigning.invoke(
                null, null, null, "bilab-root-ecdsa-p256-v1", "SHA256withECDSA", null, false
            )
        }
    }

    private fun loadBilBilpPureDexSupport(): Class<*> {
        val root = SourceContract.projectRoot()
        val candidates = listOf(
            File(root, "build-logic/build/classes/java/main"),
            File(root, "build-logic/build/libs/build-logic.jar")
        ).filter { it.exists() }
        assertTrue(
            "Expected compiled build-logic outputs under ${root.absolutePath}/build-logic/build",
            candidates.isNotEmpty()
        )
        val loader = URLClassLoader(candidates.map { it.toURI().toURL() }.toTypedArray(), javaClass.classLoader)
        return Class.forName("com.bilibili.innocentlab.buildlogic.BilBilpPureDexSupport", true, loader)
    }

    private fun loadBilDexClassDefCheck(): Class<*> {
        val root = SourceContract.projectRoot()
        val candidates = listOf(
            File(root, "build-logic/build/classes/java/main"),
            File(root, "build-logic/build/libs/build-logic.jar")
        ).filter { it.exists() }
        assertTrue(
            "Expected compiled build-logic outputs under ${root.absolutePath}/build-logic/build",
            candidates.isNotEmpty()
        )
        val loader = URLClassLoader(candidates.map { it.toURI().toURL() }.toTypedArray(), javaClass.classLoader)
        return Class.forName("com.bilibili.innocentlab.buildlogic.BilDexClassDefCheck", true, loader)
    }

    private fun assertInvocationFailsWith(
        expectedException: Class<out Throwable>,
        messageToken: String,
        block: () -> Unit
    ) {
        try {
            block()
            fail("Expected ${expectedException.simpleName} containing '$messageToken'")
        } catch (ite: InvocationTargetException) {
            val cause = ite.targetException
            assertTrue(
                "Expected ${expectedException.name}, got ${cause.javaClass.name}: ${cause.message}",
                expectedException.isInstance(cause)
            )
            assertTrue(
                "Expected message containing '$messageToken', got: ${cause.message}",
                cause.message?.contains(messageToken) == true
            )
        }
    }

    private fun buildSyntheticDex(
        typeDescriptors: List<String>,
        definedTypeIndices: List<Int>
    ): ByteArray {
        val headerSize = 112
        val stringIdsOff = headerSize
        val stringIdsBytes = typeDescriptors.size * 4
        val typeIdsOff = stringIdsOff + stringIdsBytes
        val typeIdsBytes = typeDescriptors.size * 4
        val classDefsOff = typeIdsOff + typeIdsBytes
        val classDefsBytes = definedTypeIndices.size * 32
        val stringDataBase = classDefsOff + classDefsBytes

        val stringDataStream = ByteArrayOutputStream()
        val stringDataOffsets = IntArray(typeDescriptors.size)
        typeDescriptors.forEachIndexed { idx, descriptor ->
            stringDataOffsets[idx] = stringDataBase + stringDataStream.size()
            val utf8 = descriptor.toByteArray(StandardCharsets.UTF_8)
            writeUleb128(stringDataStream, descriptor.length)
            stringDataStream.write(utf8)
            stringDataStream.write(0)
        }

        val totalSize = stringDataBase + stringDataStream.size()
        val buf = ByteBuffer.allocate(totalSize).order(ByteOrder.LITTLE_ENDIAN)
        buf.put("dex\n039\u0000".toByteArray(StandardCharsets.US_ASCII))
        buf.putInt(32, totalSize)
        buf.putInt(36, headerSize)
        buf.putInt(40, 0x1234_5678)
        buf.putInt(56, typeDescriptors.size)
        buf.putInt(60, if (typeDescriptors.isEmpty()) 0 else stringIdsOff)
        buf.putInt(64, typeDescriptors.size)
        buf.putInt(68, if (typeDescriptors.isEmpty()) 0 else typeIdsOff)
        buf.putInt(96, definedTypeIndices.size)
        buf.putInt(100, if (definedTypeIndices.isEmpty()) 0 else classDefsOff)

        stringDataOffsets.forEachIndexed { idx, off ->
            buf.putInt(stringIdsOff + idx * 4, off)
            buf.putInt(typeIdsOff + idx * 4, idx)
        }
        definedTypeIndices.forEachIndexed { idx, typeIdx ->
            buf.putInt(classDefsOff + idx * 32, typeIdx)
        }
        buf.position(stringDataBase)
        buf.put(stringDataStream.toByteArray())
        return buf.array()
    }

    private fun writeUleb128(out: ByteArrayOutputStream, value: Int) {
        var remaining = value
        while (true) {
            val next = remaining and 0x7F
            remaining = remaining ushr 7
            if (remaining == 0) {
                out.write(next)
                break
            } else {
                out.write(next or 0x80)
            }
        }
    }

    private enum class AbiFault {
        NONE,
        OBFUSCATED_MARKER,
        RENAMED_ON_LOAD,
        STATIC_ON_LOAD,
        INHERITED_MANIFEST_CONSTRUCTOR,
        RENAMED_SR_CLASSIFY_RGBA,
        WRONG_SR_OPEN_RESULT_CTOR
    }

    private fun buildSyntheticAbiDex(fault: AbiFault = AbiFault.NONE): ByteArray {
        val markerDesc = if (fault == AbiFault.OBFUSCATED_MARKER) "Ld20;" else "Lkotlin/jvm/internal/DefaultConstructorMarker;"
        val plugin = "Lcom/bilab/plugin/api/spi/BilPlugin;"
        val context = "Lcom/bilab/plugin/api/spi/PluginHostContext;"
        val session = "Lcom/bilab/plugin/api/spi/PluginSession;"
        val manifest = "Lcom/bilab/plugin/api/model/PluginManifest;"
        val srPrediction = "Lcom/bilab/plugin/api/spi/PluginSrScenePrediction;"
        val srClassifier = "Lcom/bilab/plugin/api/spi/PluginSrSceneClassifier;"
        val srOpenResult = "Lcom/bilab/plugin/api/spi/PluginSrSceneClassifierOpenResult;"
        val srFactory = "Lcom/bilab/plugin/api/spi/PluginSrSceneClassifierFactory;"
        val setsFacade = "Lkotlin/collections/SetsKt;"
        val setsImplementation = "Lkotlin/collections/SetsKt__SetsKt;"
        val manifestParent = "Lfixture/ManifestBase;"
        val requiredClasses = listOf(
            plugin, context, session, manifest, manifestParent, setsImplementation,
            "Lcom/bilab/plugin/api/spi/PluginFrameRifeOpenResult;",
            srPrediction, srClassifier, srOpenResult, srFactory,
            "Lkotlin/jvm/internal/DefaultConstructorMarker;",
            "Lkotlin/jvm/internal/Intrinsics;",
            setsFacade,
            "Lkotlin/collections/CollectionsKt;",
            "Lkotlin/collections/ArraysKt;",
            "Lkotlin/Result;",
            "Lkotlin/ResultKt;",
            "Lkotlin/Pair;",
            "Lkotlin/TuplesKt;",
            "Lkotlin/Unit;",
            "Lkotlin/io/CloseableKt;",
            "Lkotlin/jvm/functions/Function0;",
            "Lkotlin/jvm/functions/Function1;",
            "Lkotlin/jvm/functions/Function2;",
            "Lkotlin/math/MathKt;",
            "Lkotlin/ranges/IntRange;",
            "Lkotlin/ranges/RangesKt;",
            "Lkotlin/text/Charsets;"
        )
        val extraTypes = listOf(
            "V", "I", "J", "F", "Z", "[B",
            "Ljava/io/File;",
            "Ljava/lang/String;",
            "Lcom/bilab/plugin/api/model/PluginTier;",
            "Ljava/util/Set;",
            "Ljava/util/List;",
            "Lcom/bilab/plugin/api/spi/PluginFrameRifeEngine;",
            "[Ljava/lang/Object;",
            "Ljava/lang/Throwable;",
            "Ljava/lang/Object;",
            "Ld20;"
        ).distinct()
        val typeDescriptors = (requiredClasses + extraTypes).distinct()
        val typeIdx = typeDescriptors.withIndex().associate { it.value to it.index }

        data class ProtoSpec(val ret: String, val params: List<String>)
        data class MethodSpec(val cls: String, val name: String, val proto: ProtoSpec, val isStatic: Boolean = false)

        val protoManifestCtor = ProtoSpec(
            "V",
            listOf(
                "Ljava/lang/String;", "I", "Ljava/lang/String;", "Ljava/lang/String;",
                "Lcom/bilab/plugin/api/model/PluginTier;", "I", "I", "J", "J",
                "Ljava/util/Set;", "Ljava/util/List;", "Ljava/lang/String;", "Ljava/lang/String;",
                "Ljava/lang/String;", "Ljava/util/List;", "Ljava/util/Set;", "I", markerDesc
            )
        )
        val protoRifeCtor = ProtoSpec("V", listOf("I", "Lcom/bilab/plugin/api/spi/PluginFrameRifeEngine;", "I", markerDesc))
        val protoSrPredictionCtor = ProtoSpec("V", listOf("I", "F", "F", "F", "Z", "I"))
        val protoSrOpenResultCtor = if (fault == AbiFault.WRONG_SR_OPEN_RESULT_CTOR) {
            ProtoSpec("V", listOf("I", srClassifier, "I", "I", markerDesc))
        } else {
            ProtoSpec("V", listOf("I", srClassifier, "I", "I"))
        }
        val protoVoid = ProtoSpec("V", emptyList())
        val protoInt = ProtoSpec("I", emptyList())
        val protoFloat = ProtoSpec("F", emptyList())
        val protoBool = ProtoSpec("Z", emptyList())
        val protoSetOf = ProtoSpec("Ljava/util/Set;", listOf("[Ljava/lang/Object;"))
        val protoCreateFailure = ProtoSpec("Ljava/lang/Object;", listOf("Ljava/lang/Throwable;"))
        val protoAreEqual = ProtoSpec("Z", listOf("Ljava/lang/Object;", "Ljava/lang/Object;"))

        val methodSpecs = listOf(
            MethodSpec(plugin, "getManifest", ProtoSpec(manifest, emptyList())),
            MethodSpec(plugin, if (fault == AbiFault.RENAMED_ON_LOAD) "a" else "onLoad", ProtoSpec(session, listOf(context)),
                isStatic = fault == AbiFault.STATIC_ON_LOAD),
            MethodSpec(plugin, "onUnload", ProtoSpec("V", listOf(session))),
            MethodSpec(session, "getPluginId", ProtoSpec("Ljava/lang/String;", emptyList())),
            MethodSpec(if (fault == AbiFault.INHERITED_MANIFEST_CONSTRUCTOR) manifestParent else manifest, "<init>", protoManifestCtor),
            MethodSpec("Lcom/bilab/plugin/api/spi/PluginFrameRifeOpenResult;", "<init>", protoRifeCtor),
            MethodSpec(srPrediction, "<init>", protoSrPredictionCtor),
            MethodSpec(srPrediction, "getStatusCode", protoInt),
            MethodSpec(srPrediction, "getAnimeProb", protoFloat),
            MethodSpec(srPrediction, "getLiveProb", protoFloat),
            MethodSpec(srPrediction, "getUiProb", protoFloat),
            MethodSpec(srPrediction, "isTransition", protoBool),
            MethodSpec(srPrediction, "getErrorCode", protoInt),
            MethodSpec(srClassifier, "getInputSize", protoInt),
            MethodSpec(srClassifier, "getEnterAnimeThreshold", protoFloat),
            MethodSpec(srClassifier, "getExitAnimeThreshold", protoFloat),
            MethodSpec(srClassifier, "isAvailable", protoBool),
            MethodSpec(srClassifier, "isNativeLoaded", protoBool),
            MethodSpec(srClassifier, "getBackendCode", protoInt),
            MethodSpec(
                srClassifier,
                if (fault == AbiFault.RENAMED_SR_CLASSIFY_RGBA) "c" else "classifyRgba",
                ProtoSpec(srPrediction, listOf("[B", "I", "I", "Z"))
            ),
            MethodSpec(srClassifier, "close", protoVoid),
            MethodSpec(srOpenResult, "<init>", protoSrOpenResultCtor),
            MethodSpec(srOpenResult, "getStatusCode", protoInt),
            MethodSpec(srOpenResult, "getClassifier", ProtoSpec(srClassifier, emptyList())),
            MethodSpec(srOpenResult, "getBackendCode", protoInt),
            MethodSpec(srOpenResult, "getErrorCode", protoInt),
            MethodSpec(srFactory, "getFactoryApiVersion", protoInt),
            MethodSpec(
                srFactory,
                "open",
                ProtoSpec(srOpenResult, listOf("Ljava/io/File;", "Ljava/io/File;", "J", "Ljava/lang/String;"))
            ),
            MethodSpec(setsImplementation, "setOf", protoSetOf, isStatic = true),
            MethodSpec("Lkotlin/ResultKt;", "createFailure", protoCreateFailure, isStatic = true),
            MethodSpec("Lkotlin/jvm/internal/Intrinsics;", "areEqual", protoAreEqual, isStatic = true)
        )
        val protos = methodSpecs.map { it.proto }.distinct()
        val protoIdx = protos.withIndex().associate { it.value to it.index }
        val methodIdxByClass = methodSpecs.withIndex().groupBy { it.value.cls }

        val methodNames = methodSpecs.map { it.name }.distinct()
        val strings = (typeDescriptors + methodNames + "shorty").distinct()
        val strIdx = strings.withIndex().associate { it.value to it.index }
        val shortyIdx = strIdx.getValue("shorty")

        val headerSize = 112
        val stringIdsOff = headerSize
        val typeIdsOff = stringIdsOff + strings.size * 4
        val protoIdsOff = typeIdsOff + typeDescriptors.size * 4
        val methodIdsOff = protoIdsOff + protos.size * 12
        val classDefsOff = methodIdsOff + methodSpecs.size * 8
        val dataCursorBase = classDefsOff + requiredClasses.size * 32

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
        val protoParamOffsets = IntArray(protos.size)
        protos.forEachIndexed { idx, p ->
            if (p.params.isNotEmpty()) {
                protoParamOffsets[idx] = dataCursorBase + dataStream.size()
                val tl = ByteBuffer.allocate(4 + p.params.size * 2).order(ByteOrder.LITTLE_ENDIAN)
                tl.putInt(p.params.size)
                p.params.forEach { tl.putShort(typeIdx.getValue(it).toShort()) }
                dataStream.write(tl.array())
                while ((dataCursorBase + dataStream.size()) % 4 != 0) dataStream.write(0)
            }
        }
        val classDataOffsets = IntArray(requiredClasses.size)
        requiredClasses.forEachIndexed { idx, cls ->
            val methods = methodIdxByClass[cls].orEmpty().sortedBy { it.index }
            if (methods.isNotEmpty()) {
                classDataOffsets[idx] = dataCursorBase + dataStream.size()
                writeUleb128(dataStream, 0) // static_fields_size
                writeUleb128(dataStream, 0) // instance_fields_size
                val (direct, virtual) = methods.partition { it.value.name == "<init>" || it.value.isStatic }
                writeUleb128(dataStream, direct.size)
                writeUleb128(dataStream, virtual.size)
                for (group in listOf(direct, virtual)) {
                    var prev = 0
                    for (m in group) {
                        writeUleb128(dataStream, m.index - prev)
                        writeUleb128(dataStream, if (m.value.isStatic) 9 else 1) // public static / public
                        writeUleb128(dataStream, 0) // stub code_off
                        prev = m.index
                    }
                }
            }
        }

        val totalSize = dataCursorBase + dataStream.size()
        val buf = ByteBuffer.allocate(totalSize).order(ByteOrder.LITTLE_ENDIAN)
        buf.put("dex\n039\u0000".toByteArray(StandardCharsets.US_ASCII))
        buf.putInt(32, totalSize)
        buf.putInt(36, headerSize)
        buf.putInt(40, 0x1234_5678)
        buf.putInt(56, strings.size); buf.putInt(60, stringIdsOff)
        buf.putInt(64, typeDescriptors.size); buf.putInt(68, typeIdsOff)
        buf.putInt(72, protos.size); buf.putInt(76, protoIdsOff)
        buf.putInt(88, methodSpecs.size); buf.putInt(92, methodIdsOff)
        buf.putInt(96, requiredClasses.size); buf.putInt(100, classDefsOff)

        stringOffsets.forEachIndexed { idx, off -> buf.putInt(stringIdsOff + idx * 4, off) }
        typeDescriptors.forEachIndexed { idx, desc -> buf.putInt(typeIdsOff + idx * 4, strIdx.getValue(desc)) }
        protos.forEachIndexed { idx, p ->
            val pos = protoIdsOff + idx * 12
            buf.putInt(pos, shortyIdx)
            buf.putInt(pos + 4, typeIdx.getValue(p.ret))
            buf.putInt(pos + 8, protoParamOffsets[idx])
        }
        methodSpecs.forEachIndexed { idx, m ->
            val pos = methodIdsOff + idx * 8
            buf.putShort(pos, typeIdx.getValue(m.cls).toShort())
            buf.putShort(pos + 2, protoIdx.getValue(m.proto).toShort())
            buf.putInt(pos + 4, strIdx.getValue(m.name))
        }
        requiredClasses.forEachIndexed { idx, cls ->
            val pos = classDefsOff + idx * 32
            buf.putInt(pos, typeIdx.getValue(cls))
            val parent = when (cls) {
                setsFacade -> setsImplementation
                manifest -> manifestParent
                else -> null
            }
            buf.putInt(pos + 8, parent?.let(typeIdx::getValue) ?: -1)
            buf.putInt(pos + 24, classDataOffsets[idx])
        }
        buf.position(dataCursorBase)
        buf.put(dataStream.toByteArray())
        return buf.array()
    }
}

// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.Bilibili_Innocent_Lab.xposedmodule.plugin

import com.Bilibili_Innocent_Lab.xposedmodule.contract.SourceContract
import java.io.ByteArrayOutputStream
import java.io.File
import java.lang.reflect.InvocationTargetException
import java.net.URLClassLoader
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets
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

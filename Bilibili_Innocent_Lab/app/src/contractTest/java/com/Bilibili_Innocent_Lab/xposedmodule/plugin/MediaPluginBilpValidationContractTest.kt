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
            "plugins/frame-rife/build.gradle.kts"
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
}

// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.plugin.sandbox

import android.os.Build
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.container.BilpPackageBudgets
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.payload.SecurePayloadStore
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

internal enum class ClassLoaderStrategy {
    IN_MEMORY_NO_NATIVE,
    IN_MEMORY_WITH_NATIVE_API29_PLUS,
    FILE_DEX_WITH_NATIVE_API27_28
}

/**
 * Android API 分级插件 `ClassLoader` 工厂：
 * - 无 native 搜索路径时统一走内存 `InMemoryDexClassLoader`；
 * - API 29+ 携 native 时优先三参 `InMemoryDexClassLoader(dexBuffers, librarySearchPath, parent)`；
 *   若 OEM 上三参不可用，仅回退至文件型 `DexClassLoader`，绝不静默丢弃 `librarySearchPath`；
 * - API 27/28 携 native 时强制落盘只读 `classes.jar` 并通过 `DexClassLoader` 传入 `librarySearchPath`，
 *   缺失 `dexStagingRoot` 时 fail-closed 抛异常。
 */
internal object PluginClassLoaderFactory {

    fun selectStrategy(apiLevel: Int, hasNativeSearchPath: Boolean): ClassLoaderStrategy = when {
        !hasNativeSearchPath -> ClassLoaderStrategy.IN_MEMORY_NO_NATIVE
        apiLevel >= 29 -> ClassLoaderStrategy.IN_MEMORY_WITH_NATIVE_API29_PLUS
        else -> ClassLoaderStrategy.FILE_DEX_WITH_NATIVE_API27_28
    }

    @JvmOverloads
    fun createClassLoader(
        pluginId: String,
        versionCode: Int,
        packageSha256: String,
        dexBuffers: Array<ByteBuffer>,
        parent: ClassLoader,
        librarySearchPath: String? = null,
        dexStagingRoot: File? = null,
        apiLevel: Int = currentSdkInt(),
        enforcePosixPermissions: Boolean = true
    ): ClassLoader {
        require(dexBuffers.isNotEmpty()) { "Empty dexBuffers for '$pluginId'" }
        val normalizedSearchPath = librarySearchPath?.trim()?.takeIf { it.isNotEmpty() }
        return when (selectStrategy(apiLevel, normalizedSearchPath != null)) {
            ClassLoaderStrategy.IN_MEMORY_NO_NATIVE -> {
                instantiateInMemoryNoNative(dexBuffers, parent)
            }

            ClassLoaderStrategy.IN_MEMORY_WITH_NATIVE_API29_PLUS -> {
                val threeArg = runCatching {
                    val cls = Class.forName("dalvik.system.InMemoryDexClassLoader")
                    val ctor = cls.getConstructor(
                        Array<ByteBuffer>::class.java,
                        String::class.java,
                        ClassLoader::class.java
                    )
                    ctor.newInstance(dexBuffers, normalizedSearchPath!!, parent) as ClassLoader
                }.getOrNull()
                threeArg ?: createFileBackedDexClassLoader(
                    pluginId = pluginId,
                    versionCode = versionCode,
                    packageSha256 = packageSha256,
                    capabilityId = "entry",
                    dexBuffers = dexBuffers,
                    parent = parent,
                    librarySearchPath = normalizedSearchPath!!,
                    dexStagingRoot = dexStagingRoot
                        ?: throw IllegalStateException(
                            "dexStagingRoot required as fallback when 3-arg InMemoryDexClassLoader fails on API $apiLevel"
                        ),
                    enforcePosixPermissions = enforcePosixPermissions
                )
            }

            ClassLoaderStrategy.FILE_DEX_WITH_NATIVE_API27_28 -> {
                val root = dexStagingRoot
                    ?: throw IllegalStateException(
                        "dexStagingRoot required on API $apiLevel when librarySearchPath is set"
                    )
                createFileBackedDexClassLoader(
                    pluginId = pluginId,
                    versionCode = versionCode,
                    packageSha256 = packageSha256,
                    capabilityId = "entry",
                    dexBuffers = dexBuffers,
                    parent = parent,
                    librarySearchPath = normalizedSearchPath!!,
                    dexStagingRoot = root,
                    enforcePosixPermissions = enforcePosixPermissions
                )
            }
        }
    }

    @JvmOverloads
    fun createCapabilityClassLoader(
        pluginId: String,
        versionCode: Int,
        packageSha256: String,
        capabilityId: String,
        dexFiles: List<File>,
        nativeSearchDir: File?,
        parent: ClassLoader,
        dexStagingRoot: File?,
        apiLevel: Int = currentSdkInt(),
        enforcePosixPermissions: Boolean = true
    ): ClassLoader = createCapabilityClassLoader(
        pluginId = pluginId,
        versionCode = versionCode,
        packageSha256 = packageSha256,
        capabilityId = capabilityId,
        dexFiles = dexFiles,
        nativeSearchDirs = listOfNotNull(nativeSearchDir),
        parent = parent,
        dexStagingRoot = dexStagingRoot,
        apiLevel = apiLevel,
        enforcePosixPermissions = enforcePosixPermissions
    )

    @JvmOverloads
    fun createCapabilityClassLoader(
        pluginId: String,
        versionCode: Int,
        packageSha256: String,
        capabilityId: String,
        dexFiles: List<File>,
        nativeSearchDirs: List<File>,
        parent: ClassLoader,
        dexStagingRoot: File?,
        apiLevel: Int = currentSdkInt(),
        enforcePosixPermissions: Boolean = true
    ): ClassLoader {
        require(dexFiles.isNotEmpty()) {
            "Capability '$capabilityId' for '$pluginId' has no DEX files"
        }
        val dexBuffers = Array(dexFiles.size) { idx ->
            val file = dexFiles[idx]
            require(SecurePayloadStore.isSafeRegularFile(file)) {
                "Unsafe DEX file for capability '$capabilityId': ${file.name}"
            }
            val length = file.length()
            require(length in 1L..BilpPackageBudgets.MAX_DEX_ENTRY_BYTES.toLong()) {
                "DEX file size out of bounds for capability '$capabilityId': $length"
            }
            val bytes = Files.readAllBytes(file.toPath())
            ByteBuffer.wrap(bytes)
        }
        val searchPath = SharedNativeLibraryStore.canonicalSearchPath(nativeSearchDirs)
        return when (selectStrategy(apiLevel, searchPath != null)) {
            ClassLoaderStrategy.IN_MEMORY_NO_NATIVE -> instantiateInMemoryNoNative(dexBuffers, parent)
            ClassLoaderStrategy.IN_MEMORY_WITH_NATIVE_API29_PLUS -> {
                createClassLoader(
                    pluginId = pluginId,
                    versionCode = versionCode,
                    packageSha256 = packageSha256,
                    dexBuffers = dexBuffers,
                    parent = parent,
                    librarySearchPath = searchPath,
                    dexStagingRoot = dexStagingRoot ?: dexFiles.first().parentFile,
                    apiLevel = apiLevel,
                    enforcePosixPermissions = enforcePosixPermissions
                )
            }
            ClassLoaderStrategy.FILE_DEX_WITH_NATIVE_API27_28 -> {
                val effectiveRoot = dexStagingRoot
                    ?: throw IllegalStateException(
                        "dexStagingRoot required on API $apiLevel when librarySearchPath is set"
                    )
                createFileBackedDexClassLoader(
                    pluginId = pluginId,
                    versionCode = versionCode,
                    packageSha256 = packageSha256,
                    capabilityId = capabilityId,
                    dexBuffers = dexBuffers,
                    parent = parent,
                    librarySearchPath = searchPath!!,
                    dexStagingRoot = effectiveRoot,
                    enforcePosixPermissions = enforcePosixPermissions
                )
            }
        }
    }

    private fun instantiateInMemoryNoNative(
        dexBuffers: Array<ByteBuffer>,
        parent: ClassLoader
    ): ClassLoader {
        val cls = Class.forName("dalvik.system.InMemoryDexClassLoader")
        if (dexBuffers.size == 1) {
            val single = runCatching {
                val ctor = cls.getConstructor(ByteBuffer::class.java, ClassLoader::class.java)
                ctor.newInstance(dexBuffers[0], parent) as ClassLoader
            }.getOrNull()
            if (single != null) return single
        }
        val arrayCtor = cls.getConstructor(Array<ByteBuffer>::class.java, ClassLoader::class.java)
        return arrayCtor.newInstance(dexBuffers, parent) as ClassLoader
    }

    private fun createFileBackedDexClassLoader(
        pluginId: String,
        versionCode: Int,
        packageSha256: String,
        capabilityId: String,
        dexBuffers: Array<ByteBuffer>,
        parent: ClassLoader,
        librarySearchPath: String,
        dexStagingRoot: File,
        enforcePosixPermissions: Boolean
    ): ClassLoader {
        val jarBytes = packDexBuffersAsJar(dexBuffers)
        val jarSha = sha256Hex(jarBytes)
        val safePlugin = sanitizeSegment(pluginId)
        val safeCap = sanitizeSegment(capabilityId)
        val pkgShort = packageSha256.take(16).ifEmpty { "0" }
        val targetDir = SecurePayloadStore.prepareDirectory(
            root = dexStagingRoot,
            relativePath = "$safePlugin/v$versionCode-$pkgShort/$safeCap",
            mode = SecurePayloadStore.MODE_DIR_PRIVATE,
            enforcePermissions = enforcePosixPermissions
        ).getOrThrow()
        val optDir = SecurePayloadStore.prepareDirectory(
            root = targetDir,
            relativePath = "oat",
            mode = SecurePayloadStore.MODE_DIR_PRIVATE,
            enforcePermissions = enforcePosixPermissions
        ).getOrThrow()
        val jarFile = SecurePayloadStore.installVerified(
            directory = targetDir,
            targetFileName = "classes.jar",
            expectedSize = jarBytes.size.toLong(),
            expectedSha256 = jarSha,
            input = { ByteArrayInputStream(jarBytes) },
            enforcePermissions = enforcePosixPermissions,
            fileMode = SecurePayloadStore.MODE_FILE_READONLY
        ).getOrThrow()

        val dexCls = Class.forName("dalvik.system.DexClassLoader")
        val ctor = dexCls.getConstructor(
            String::class.java,
            String::class.java,
            String::class.java,
            ClassLoader::class.java
        )
        return ctor.newInstance(
            jarFile.canonicalPath,
            optDir.canonicalPath,
            librarySearchPath,
            parent
        ) as ClassLoader
    }

    private fun packDexBuffersAsJar(dexBuffers: Array<ByteBuffer>): ByteArray {
        val baos = ByteArrayOutputStream()
        ZipOutputStream(baos).use { zos ->
            dexBuffers.forEachIndexed { idx, buf ->
                val slice = buf.duplicate()
                val bytes = ByteArray(slice.remaining())
                slice.get(bytes)
                val name = if (idx == 0) "classes.dex" else "classes${idx + 1}.dex"
                val entry = ZipEntry(name).apply { time = 0L }
                zos.putNextEntry(entry)
                zos.write(bytes)
                zos.closeEntry()
            }
        }
        return baos.toByteArray()
    }

    private fun currentSdkInt(): Int = runCatching { Build.VERSION.SDK_INT }.getOrDefault(29)

    private fun sanitizeSegment(raw: String): String =
        raw.replace(Regex("[^a-zA-Z0-9._-]"), "_").trim('.').ifEmpty { "item" }

    private fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes)
            .joinToString("") { "%02x".format(it.toInt() and 0xFF) }
}

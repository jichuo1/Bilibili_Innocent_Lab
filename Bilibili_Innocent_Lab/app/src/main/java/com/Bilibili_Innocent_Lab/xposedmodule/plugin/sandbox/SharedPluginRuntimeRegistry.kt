// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.plugin.sandbox

import com.Bilibili_Innocent_Lab.xposedmodule.plugin.container.BilpPayloadKind
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.container.VerifiedBilpBundle
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.state.PluginTrustOrigin
import java.io.File
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

internal data class EligibleSharedRuntimeGroup(
    val family: SharedRuntimeFamilySpec,
    val groupKey: String,
    val familyNativeDigest: String,
    val requiredLibraryNames: Set<String>
)

/**
 * 进程级跨插件共享运行时 `ClassLoader` 协调注册表：
 * - 严格安全门禁：只允许同一信任边界与同一已验签公钥指纹 (`trustOrigin + verifiedSignerSha256`)、
 *   携带完全同哈希原生库家族、且 DEX 内声明了对应兼容协议标记的插件共享父 `ClassLoader`；
 * - 未签名的声明式包或无签名者指纹绝不参与共享；
 * - 解决 Android ART 下两个独立 `ClassLoader` 加载同一 `.so` 引发 `UnsatisfiedLinkError` 的问题。
 */
internal object SharedPluginRuntimeRegistry {

    private data class CacheKey(
        val groupKey: String,
        val moduleParentId: Int,
        val hostLoaderId: Int,
        val hostPackagePrefix: String
    )

    private val SUPPORTED_ABIS = setOf("arm64-v8a", "armeabi-v7a")
    private val sharedLoaders = ConcurrentHashMap<CacheKey, SharedPluginLibraryClassLoader>()

    fun computeEligibleGroup(
        storeRoot: File,
        abi: String?,
        trustOrigin: PluginTrustOrigin,
        verifiedSignerSha256: String?,
        nativeLibs: List<Pair<String, String>>,
        supportsSharedProtocol: Boolean
    ): EligibleSharedRuntimeGroup? {
        if (!supportsSharedProtocol) return null
        if (trustOrigin == PluginTrustOrigin.UNSIGNED_DECLARATIVE) return null
        val normalizedSigner = verifiedSignerSha256?.trim()?.lowercase(Locale.ROOT)?.takeIf { it.isNotEmpty() }
            ?: return null
        val normalizedAbi = abi?.trim()?.takeIf { it in SUPPORTED_ABIS } ?: return null
        if (nativeLibs.isEmpty()) return null

        val family = SharedRuntimeFamilyRegistry.matchingFamilies(nativeLibs.map { it.first }).firstOrNull()
            ?: return null
        val familyLibs = nativeLibs.filter {
            it.first in family.requiredLibraries || it.first in family.optionalLibraries
        }
        val familyDigest = SharedRuntimeFamilyRegistry.computeBundleDigest(familyLibs)
        val storeKey = runCatching { storeRoot.canonicalPath }.getOrElse { storeRoot.absolutePath }
        val groupKey = "${family.familyId}:$normalizedAbi:$familyDigest:${trustOrigin.name}:$normalizedSigner@$storeKey"
        return EligibleSharedRuntimeGroup(
            family = family,
            groupKey = groupKey,
            familyNativeDigest = familyDigest,
            requiredLibraryNames = familyLibs.mapTo(linkedSetOf()) { it.first }
        )
    }

    fun getOrCreateSharedParent(
        eligibleGroup: EligibleSharedRuntimeGroup,
        nativeBundleDir: File,
        moduleApiParent: ClassLoader,
        hostClassLoader: ClassLoader? = null,
        hostPackagePrefix: String? = null,
        dexFiles: List<File> = emptyList(),
        dexStagingRoot: File? = null,
        enforcePosixPermissions: Boolean = true,
        delegateLoaderFactory: ((PluginApiBridgeClassLoader, File) -> ClassLoader)? = null
    ): SharedPluginLibraryClassLoader {
        val canonicalNativeDir = runCatching { nativeBundleDir.canonicalFile }.getOrElse { nativeBundleDir }
        val key = CacheKey(
            groupKey = eligibleGroup.groupKey,
            moduleParentId = System.identityHashCode(moduleApiParent),
            hostLoaderId = hostClassLoader?.let(System::identityHashCode) ?: 0,
            hostPackagePrefix = hostPackagePrefix.orEmpty()
        )
        return sharedLoaders.computeIfAbsent(key) {
            val bridge = PluginApiBridgeClassLoader(
                moduleApiParent = moduleApiParent,
                hostClassLoader = hostClassLoader,
                hostPackagePrefix = hostPackagePrefix
            )
            val delegateLoader = if (delegateLoaderFactory != null) {
                delegateLoaderFactory(bridge, canonicalNativeDir)
            } else {
                require(dexFiles.isNotEmpty()) {
                    "Shared runtime '${eligibleGroup.family.familyId}' requires dexFiles when delegateLoaderFactory is absent"
                }
                PluginClassLoaderFactory.createCapabilityClassLoader(
                    pluginId = "shared.${eligibleGroup.family.familyId}",
                    versionCode = 1,
                    packageSha256 = eligibleGroup.familyNativeDigest,
                    capabilityId = eligibleGroup.family.familyId,
                    dexFiles = dexFiles,
                    nativeSearchDirs = listOf(canonicalNativeDir),
                    parent = bridge,
                    dexStagingRoot = dexStagingRoot ?: canonicalNativeDir.parentFile,
                    enforcePosixPermissions = enforcePosixPermissions
                )
            }
            SharedPluginLibraryClassLoader(
                runtimeGroupKey = eligibleGroup.groupKey,
                familyId = eligibleGroup.family.familyId,
                nativeBundleDir = canonicalNativeDir,
                bridgeParent = bridge,
                runtimeDelegateLoader = delegateLoader,
                sharedClassPrefixes = eligibleGroup.family.sharedClassPrefixes,
                sharedResourcePrefixes = eligibleGroup.family.sharedResourcePrefixes
            )
        }
    }

    fun computeEligibleGroupForCapability(
        storeRoot: File,
        packageFile: File,
        bundle: VerifiedBilpBundle,
        capabilityId: String,
        runtimeAbi: String?
    ): EligibleSharedRuntimeGroup? {
        val index = bundle.payloadIndex ?: return null
        val normalizedAbi = runtimeAbi?.trim()?.takeIf { it in SUPPORTED_ABIS } ?: return null
        val matchingEntries = index.entriesFor(capabilityId, normalizedAbi)
        val nativeLibs = matchingEntries
            .filter { it.kind == BilpPayloadKind.NATIVE_LIB }
            .map { it.path.substringAfterLast('/') to it.sha256 }
        if (nativeLibs.isEmpty()) return null
        val candidateFamilies = SharedRuntimeFamilyRegistry.matchingFamilies(nativeLibs.map { it.first })
        if (candidateFamilies.isEmpty()) return null
        val dexEntryPaths = matchingEntries
            .filter { it.kind == BilpPayloadKind.DEX }
            .map { it.path }
        val supportsShared = candidateFamilies.any { fam ->
            DexStringInspector.containsStringInZip(packageFile, dexEntryPaths, fam.compatMarkerToken)
        }
        return computeEligibleGroup(
            storeRoot = storeRoot,
            abi = normalizedAbi,
            trustOrigin = bundle.trustOrigin,
            verifiedSignerSha256 = bundle.verifiedPublicKeySha256,
            nativeLibs = nativeLibs,
            supportsSharedProtocol = supportsShared
        )
    }

    fun createCapabilityChildClassLoader(
        storeRoot: File,
        packageFile: File,
        bundle: VerifiedBilpBundle,
        capabilityId: String,
        runtimeAbi: String?,
        materialized: MaterializeResult,
        moduleApiParent: ClassLoader,
        dexStagingRoot: File,
        enforcePosixPermissions: Boolean,
        precomputedEligibleGroup: EligibleSharedRuntimeGroup? = null
    ): Pair<ClassLoader, Boolean> {
        val eligible = precomputedEligibleGroup ?: computeEligibleGroupForCapability(
            storeRoot = storeRoot,
            packageFile = packageFile,
            bundle = bundle,
            capabilityId = capabilityId,
            runtimeAbi = runtimeAbi
        )
        val sharedBundleDir = if (eligible != null && !materialized.usedIsolatedNativeFallback) {
            materialized.nativeSearchDirs.firstOrNull { dir ->
                eligible.requiredLibraryNames.all { lib -> File(dir, lib).isFile }
            }
        } else {
            null
        }
        if (eligible != null && sharedBundleDir != null) {
            val sharedParent = getOrCreateSharedParent(
                eligibleGroup = eligible,
                nativeBundleDir = sharedBundleDir,
                moduleApiParent = moduleApiParent,
                dexFiles = materialized.dexFiles,
                dexStagingRoot = dexStagingRoot,
                enforcePosixPermissions = enforcePosixPermissions
            )
            val sharedPath = runCatching { sharedBundleDir.canonicalPath }.getOrElse { sharedBundleDir.absolutePath }
            val remainingDirs = materialized.nativeSearchDirs.filterNot { dir ->
                val p = runCatching { dir.canonicalPath }.getOrElse { dir.absolutePath }
                p == sharedPath
            }
            val childLoader = PluginClassLoaderFactory.createCapabilityClassLoader(
                pluginId = bundle.manifest.id,
                versionCode = bundle.manifest.versionCode,
                packageSha256 = bundle.packageSha256,
                capabilityId = capabilityId,
                dexFiles = materialized.dexFiles,
                nativeSearchDirs = remainingDirs,
                parent = sharedParent,
                dexStagingRoot = dexStagingRoot,
                enforcePosixPermissions = enforcePosixPermissions
            )
            return childLoader to true
        }
        val bridge = PluginApiBridgeClassLoader(moduleApiParent = moduleApiParent)
        val standaloneLoader = PluginClassLoaderFactory.createCapabilityClassLoader(
            pluginId = bundle.manifest.id,
            versionCode = bundle.manifest.versionCode,
            packageSha256 = bundle.packageSha256,
            capabilityId = capabilityId,
            dexFiles = materialized.dexFiles,
            nativeSearchDirs = materialized.nativeSearchDirs,
            parent = bridge,
            dexStagingRoot = dexStagingRoot,
            enforcePosixPermissions = enforcePosixPermissions
        )
        return standaloneLoader to false
    }

    internal fun activeSharedCount(): Int = sharedLoaders.size

    internal fun resetForTest() {
        sharedLoaders.clear()
    }
}

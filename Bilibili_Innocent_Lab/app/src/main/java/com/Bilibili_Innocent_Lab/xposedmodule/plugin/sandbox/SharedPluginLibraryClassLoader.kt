// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.plugin.sandbox

import java.io.File
import java.io.InputStream
import java.net.URL
import java.util.Collections
import java.util.Enumeration

/**
 * 面向多插件共享原生依赖的受限父 `ClassLoader`：
 * - 继承 `ClassLoader(bridgeParent)`，与 [PluginApiBridgeClassLoader] 同属不可持久化缓存命名空间
 *   （满足 `KavaMemberLookup.isIsolatedOrDynamicLoader`）；
 * - 先复用 [PluginApiBridgeClassLoader.isBlockedClass] / [PluginApiBridgeClassLoader.isBlockedResource] 拦截敏感类与资源；
 * - 仅将明确声明的共享运行时前缀（如 `ai.onnxruntime.`）委派给唯一持有规范原生库路径的 [runtimeDelegateLoader]，
 *   严禁将插件私有业务类泄漏给兄弟插件，其他一切请求均交回 [bridgeParent]。
 */
internal class SharedPluginLibraryClassLoader(
    val runtimeGroupKey: String,
    val familyId: String,
    val nativeBundleDir: File,
    private val bridgeParent: PluginApiBridgeClassLoader,
    private val runtimeDelegateLoader: ClassLoader,
    sharedClassPrefixes: List<String>,
    sharedResourcePrefixes: List<String> = emptyList()
) : ClassLoader(bridgeParent) {

    private val allowedClassPrefixes: List<String>
    private val allowedResourcePrefixes: List<String>
    private val loadLock = Any()

    init {
        val normalizedClasses = ArrayList<String>(sharedClassPrefixes.size)
        for (raw in sharedClassPrefixes) {
            val normalized = normalizeClassPrefix(raw)
                ?: throw IllegalArgumentException("Invalid shared class prefix: '$raw'")
            require(!isReservedOrBlockedPrefix(normalized)) {
                "Shared class prefix '$normalized' cannot overlap bridge/boot/blocked namespace"
            }
            normalizedClasses += normalized
        }
        require(normalizedClasses.isNotEmpty()) {
            "SharedPluginLibraryClassLoader requires at least one sharedClassPrefix"
        }
        allowedClassPrefixes = Collections.unmodifiableList(normalizedClasses.distinct())

        val normalizedResources = ArrayList<String>()
        for (raw in sharedResourcePrefixes) {
            val norm = normalizeResourcePrefix(raw) ?: continue
            if (!PluginApiBridgeClassLoader.isBlockedResource("${norm}probe")) {
                normalizedResources += norm
            }
        }
        allowedResourcePrefixes = Collections.unmodifiableList(normalizedResources.distinct())
    }

    fun isSharedClassName(name: String): Boolean {
        if (PluginApiBridgeClassLoader.isBlockedClass(name)) return false
        val unwrapped = PluginApiBridgeClassLoader.unwrapClassDescriptor(name) ?: return false
        return matchesAnyPrefix(unwrapped, allowedClassPrefixes)
    }

    fun isSharedResourceName(name: String): Boolean {
        if (PluginApiBridgeClassLoader.isBlockedResource(name)) return false
        return matchesAnyPrefix(name.trimStart('/'), allowedResourcePrefixes)
    }

    override fun loadClass(name: String, resolve: Boolean): Class<*> {
        synchronized(loadLock) {
            if (PluginApiBridgeClassLoader.isBlockedClass(name)) {
                throw ClassNotFoundException("Access denied by SharedPluginLibraryClassLoader: $name")
            }
            val unwrapped = PluginApiBridgeClassLoader.unwrapClassDescriptor(name)
                ?: throw ClassNotFoundException("Blocked malformed class name: $name")
            findLoadedClass(name)?.let { existing ->
                if (resolve) resolveClass(existing)
                return existing
            }
            val loaded = if (matchesAnyPrefix(unwrapped, allowedClassPrefixes)) {
                runtimeDelegateLoader.loadClass(name)
            } else {
                bridgeParent.loadClass(name)
            }
            if (resolve) {
                resolveClass(loaded)
            }
            return loaded
        }
    }

    override fun findClass(name: String): Class<*> {
        throw ClassNotFoundException("SharedPluginLibraryClassLoader delegates only allow-listed shared runtime classes: $name")
    }

    override fun getResource(name: String): URL? {
        if (PluginApiBridgeClassLoader.isBlockedResource(name)) return null
        val trimmed = name.trimStart('/')
        return if (matchesAnyPrefix(trimmed, allowedResourcePrefixes)) {
            runtimeDelegateLoader.getResource(trimmed)
        } else {
            bridgeParent.getResource(name)
        }
    }

    override fun getResources(name: String): Enumeration<URL> {
        if (PluginApiBridgeClassLoader.isBlockedResource(name)) return Collections.emptyEnumeration()
        val trimmed = name.trimStart('/')
        return if (matchesAnyPrefix(trimmed, allowedResourcePrefixes)) {
            runtimeDelegateLoader.getResources(trimmed)
        } else {
            bridgeParent.getResources(name)
        }
    }

    override fun getResourceAsStream(name: String): InputStream? {
        if (PluginApiBridgeClassLoader.isBlockedResource(name)) return null
        val trimmed = name.trimStart('/')
        return if (matchesAnyPrefix(trimmed, allowedResourcePrefixes)) {
            runtimeDelegateLoader.getResourceAsStream(trimmed)
        } else {
            bridgeParent.getResourceAsStream(name)
        }
    }

    override fun findResource(name: String): URL? = null

    override fun findResources(name: String): Enumeration<URL> = Collections.emptyEnumeration()

    companion object {
        private val FORBIDDEN_SHARED_PREFIXES = listOf(
            "com.bilab.plugin.api.",
            "java.",
            "javax.",
            "kotlin.",
            "kotlinx.",
            "android.",
            "androidx.",
            "org.json.",
            "org.w3c.",
            "org.xml.",
            "org.xmlpull."
        )

        private fun normalizeClassPrefix(raw: String): String? {
            val trimmed = raw.trim().replace('/', '.')
            if (trimmed.isEmpty() || trimmed.indexOf('\u0000') >= 0 || trimmed.contains("..")) return null
            return if (trimmed.endsWith(".")) trimmed else "$trimmed."
        }

        private fun normalizeResourcePrefix(raw: String): String? {
            val trimmed = raw.trim().replace('\\', '/').trimStart('/')
            if (trimmed.isEmpty() || trimmed.indexOf('\u0000') >= 0 || trimmed.contains("..")) return null
            return if (trimmed.endsWith("/")) trimmed else "$trimmed/"
        }

        private fun isReservedOrBlockedPrefix(normalizedPrefix: String): Boolean {
            if (PluginApiBridgeClassLoader.isBlockedClass("${normalizedPrefix}Probe")) return true
            return FORBIDDEN_SHARED_PREFIXES.any { reserved ->
                normalizedPrefix.startsWith(reserved) || reserved.startsWith(normalizedPrefix)
            }
        }

        private fun matchesAnyPrefix(value: String, prefixes: List<String>): Boolean {
            for (prefix in prefixes) {
                if (value.startsWith(prefix)) return true
            }
            return false
        }
    }
}

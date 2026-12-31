// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.Bilibili_Innocent_Lab.xposedmodule.plugin.runtime

import android.app.ActivityManager
import android.content.Context
import android.os.Process
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.container.PluginIndexEntry
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.sandbox.PluginBundledLibraryDetector
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.sandbox.SharedNativeLibraryStore
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.sandbox.SharedRuntimeFamilyRegistry
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.HostThreadGuard
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.payload.SecurePayloadStore
import java.io.File
import java.nio.channels.FileChannel
import java.nio.channels.FileLock
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.StandardOpenOption.CREATE
import java.nio.file.StandardOpenOption.READ
import java.nio.file.StandardOpenOption.WRITE
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

internal object HostPluginPackageCache {
    // Providers may reopen the package long after bootstrap to materialize a model or native library.
    @Volatile
    private var processLease: FileLock? = null
    private val cleanScheduled = AtomicBoolean(false)
    private val packageName = Regex("[a-zA-Z0-9._-]+-[0-9a-f]{16}\\.bilp")

    fun cleanIfUnused(context: Context) {
        if (processLease != null || !cleanScheduled.compareAndSet(false, true)) return
        val appContext = context.applicationContext ?: context
        val thread = Thread({
            HostThreadGuard.run("plugin.cache.clean") {
                val root = File(appContext.noBackupFilesDir, "bil_plugins")
                if (File(root, "packages").isDirectory) {
                    prepare(appContext, root, emptyList())
                } else {
                    synchronized(this@HostPluginPackageCache) {
                        if (processLease == null &&
                            !File(root, "packages").isDirectory &&
                            isSoloHostProcess(appContext)
                        ) {
                            deleteCachedMetadataFiles(root)
                        }
                    }
                }
            }
        }, "bil-plugin-cache-clean")
        thread.isDaemon = true
        thread.start()
    }

    @Synchronized
    fun prepare(context: Context, root: File, entries: List<PluginIndexEntry>) {
        if (processLease != null) return
        val dir = File(root, "packages")
        val keep = entries.filter { it.enabled && it.quarantineReason == null }
            .mapTo(hashSetOf()) { entry ->
                val safeId = entry.pluginId.replace(Regex("[^a-zA-Z0-9._-]"), "_")
                "$safeId-${entry.packageSha256.lowercase(Locale.ROOT).take(16)}.bilp"
            }
        if (keep.isEmpty() && !dir.exists()) return
        if (!dir.exists()) dir.mkdirs()
        check(SecurePayloadStore.isSafeDirectory(dir, root))
        val channel = FileChannel.open(File(dir, ".readers").toPath(), READ, WRITE, CREATE, NOFOLLOW_LINKS)
        try {
            channel.tryLock()?.use {
                // A host still running the older module has no reader lock.
                if (isSoloHostProcess(context)) {
                    prune(dir, keep)
                    pruneSharedNativeStore(root, dir, entries, keep)
                    if (keep.isEmpty()) {
                        deleteCachedMetadataFiles(root)
                    }
                }
            }
            if (keep.isNotEmpty()) processLease = channel.lock(0, Long.MAX_VALUE, true)
        } finally {
            if (processLease == null) channel.close()
        }
    }

    internal fun prune(directory: File, keep: Set<String>) {
        for (file in directory.listFiles().orEmpty()) {
            if (packageName.matches(file.name) && file.name !in keep && SecurePayloadStore.isSafeRegularFile(file)) {
                Files.deleteIfExists(file.toPath())
            }
        }
    }

    private fun isSoloHostProcess(context: Context): Boolean {
        val processes = context.getSystemService(ActivityManager::class.java)?.runningAppProcesses
            ?: return false
        return processes.any { it.pid == Process.myPid() } &&
            processes.none {
                it.uid == Process.myUid() &&
                    it.pid != Process.myPid() &&
                    PluginProcessMatcher.resolveScope(it.processName, context.packageName) != null
            }
    }

    internal fun deleteCachedMetadataFiles(root: File) {
        if (!Files.exists(root.toPath(), NOFOLLOW_LINKS)) return
        if (!SecurePayloadStore.isSafeDirectory(root)) return
        for (name in listOf(PluginBootstrap.CACHED_INDEX_FILE, PluginBootstrap.CACHED_SETTINGS_FILE)) {
            val target = File(root, name)
            if (SecurePayloadStore.isSafeRegularFile(target)) {
                runCatching { Files.deleteIfExists(target.toPath()) }
            }
        }
    }

    private fun pruneSharedNativeStore(
        root: File,
        packagesDir: File,
        entries: List<PluginIndexEntry>,
        keep: Set<String>
    ) {
        val sharedRoot = File(root, "media_cache/shared_native")
        if (!Files.exists(sharedRoot.toPath(), NOFOLLOW_LINKS)) return
        if (!SecurePayloadStore.isSafeDirectory(sharedRoot)) return
        val store = SharedNativeLibraryStore(sharedRoot)
        if (keep.isEmpty()) {
            store.pruneUnused(emptyMap(), emptyMap(), clearAllWhenEmpty = true)
            return
        }
        val activeEntries = entries.filter { it.enabled && it.quarantineReason == null }
        val activeFiles = activeEntries.mapNotNull { entry ->
            val safeId = entry.pluginId.replace(Regex("[^a-zA-Z0-9._-]"), "_")
            val pkgFile = File(packagesDir, "$safeId-${entry.packageSha256.lowercase(Locale.ROOT).take(16)}.bilp")
            if (SecurePayloadStore.isSafeRegularFile(pkgFile)) entry to pkgFile else null
        }
        // Only prune shared native cache when all enabled packages are materialized locally in packages/
        if (activeFiles.size != activeEntries.size) return

        val bundleDigestsByAbi = LinkedHashMap<String, MutableSet<String>>()
        val blobShaByAbi = LinkedHashMap<String, MutableSet<String>>()
        for ((entry, pkgFile) in activeFiles) {
            val specs = PluginBundledLibraryDetector.inspectPackageFile(entry.pluginId, entry.versionCode, pkgFile)
            for ((abi, abiSpecs) in specs.groupBy { it.abi }) {
                val blobs = blobShaByAbi.getOrPut(abi) { LinkedHashSet() }
                val bundles = bundleDigestsByAbi.getOrPut(abi) { LinkedHashSet() }
                abiSpecs.forEach { blobs += it.sha256 }

                val byCap = abiSpecs.groupBy { it.capabilityId }
                for (capSpecs in byCap.values) {
                    val pairs = capSpecs.map { it.soName to it.sha256 }
                    bundles += SharedRuntimeFamilyRegistry.computeBundleDigest(pairs)
                    for (fam in SharedRuntimeFamilyRegistry.matchingFamilies(capSpecs.map { it.soName })) {
                        val famPairs = pairs.filter {
                            it.first in fam.requiredLibraries || it.first in fam.optionalLibraries
                        }
                        if (famPairs.isNotEmpty()) {
                            bundles += SharedRuntimeFamilyRegistry.computeBundleDigest(famPairs)
                        }
                    }
                }
            }
        }
        store.pruneUnused(bundleDigestsByAbi, blobShaByAbi)
    }
}

package com.Bilibili_Innocent_Lab.xposedmodule.plugin.runtime

import android.app.ActivityManager
import android.content.Context
import android.os.Process
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.container.PluginIndexEntry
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
                val processes = context.getSystemService(ActivityManager::class.java)?.runningAppProcesses
                if (processes != null && processes.any { it.pid == Process.myPid() } &&
                    processes.none { it.uid == Process.myUid() && it.pid != Process.myPid() &&
                        PluginProcessMatcher.resolveScope(it.processName, context.packageName) != null }
                ) prune(dir, keep)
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
}

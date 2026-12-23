// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.plugin.ui

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.view.View
import android.widget.Toast
import com.Bilibili_Innocent_Lab.xposedmodule.R
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.container.PluginRepository
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.group.PluginGroupArchive
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.group.PluginGroupImportPreview
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.group.PluginGroupStore
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.HostReceiptWire
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.HostRuntimeDiagnosticsQueryContract
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.payload.SecurePayloadStore
import com.Bilibili_Innocent_Lab.xposedmodule.settings.modulePreferences
import com.Bilibili_Innocent_Lab.xposedmodule.settings.remote.RemoteHookConfigContract
import io.github.jichuo1.meguviz.android.extensions.toast
import io.github.jichuo1.meguviz.android.extensions.versionCodeCompat
import io.github.jichuo1.meguviz.android.runtime.platform.MainThreadDispatcher
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.atomic.AtomicBoolean

/** SAF transfers are module-side and never publish permissions before the review is confirmed. */
internal object PluginGroupTransfers {
    private val worker = HostReceiptWire.executor("bil-plugin-group")
    private val main by lazy { MainThreadDispatcher() }

    fun importGroup(host: PluginModalHost, uri: Uri, anchor: View? = null, onFinished: (changed: Boolean) -> Unit = {}) {
        val activity = host.activity
        val context = activity.applicationContext
        val cancelled = AtomicBoolean(false)
        var heldPreview: PluginGroupImportPreview? = null
        var committing = false
        var finished = false
        fun finish(changed: Boolean) {
            if (finished) return
            finished = true
            if (host.isLive()) onFinished(changed)
        }
        val review = PluginGroupInstallDialog(host) {
            cancelled.set(true)
            heldPreview?.let(::dispose)
            heldPreview = null
            if (!committing) finish(false)
        }
        if (!review.show(anchor)) {
            finish(false)
            return
        }
        val submitted = runCatching { worker.execute {
            val result = runCatching {
                require(uri.scheme == ContentResolver.SCHEME_CONTENT)
                val staging = stagingDirectory(context)
                val repo = PluginRepository.fromContext(context, allowExternalSelfSigned = true)
                withStagedArchive(staging) { source ->
                    val input = checkNotNull(context.contentResolver.openInputStream(uri))
                    input.use { incoming ->
                        source.outputStream().buffered().use { output -> copyArchive(incoming, output, cancelled::get) }
                    }
                    check(!cancelled.get())
                    PluginGroupArchive.inspect(source, staging, repo, resolveHostVersionCode(context))
                }
            }
            main.post {
                val preview = result.getOrNull()
                if (!review.active || cancelled.get()) {
                    preview?.let(::dispose)
                    finish(false)
                    return@post
                }
                if (preview == null) {
                    review.showFailure(R.string.plugin_group_import_read_failed)
                    finish(false)
                    return@post
                }
                heldPreview = preview
                review.showReview(preview) { name, decisions ->
                    heldPreview = null
                    committing = true
                    val committed = runCatching { worker.execute {
                        val report = runCatching {
                            preview.use {
                                val repo = PluginRepository.fromContext(context, allowExternalSelfSigned = true)
                                val result = PluginGroupArchive.importReviewed(
                                    preview, name, PluginGroupStore.fromContext(context), repo,
                                    resolveHostVersionCode(context), decisions
                                )
                                val changed = result.group != null || result.items.any { item -> item.outcome != null }
                                val published = if (result.items.any { item -> item.outcome != null }) {
                                    runCatching { publishDigest(context, repo) }.getOrDefault(false)
                                } else true
                                Triple(result, changed, published)
                            }
                        }
                        main.post {
                            val value = report.getOrNull()
                            if (value == null) {
                                review.showFailure(R.string.plugin_group_import_commit_failed)
                                finish(false)
                            } else {
                                val (result, changed, published) = value
                                review.showReport(result, published)
                                finish(changed)
                            }
                        }
                    } }.isSuccess
                    if (!committed) {
                        dispose(preview)
                        review.showFailure(R.string.plugin_group_import_commit_failed)
                        finish(false)
                    }
                }
            }
        } }.isSuccess
        if (!submitted) {
            review.showFailure(R.string.plugin_group_import_read_failed)
            finish(false)
        }
    }

    fun exportGroup(host: PluginModalHost, groupId: String, uri: Uri, onFinished: () -> Unit = {}) {
        val context = host.activity.applicationContext
        if (!host.isLive()) return
        fun finish(success: Boolean) {
            if (!host.isLive()) return
            host.activity.toast(
                host.activity.getString(
                    if (success) R.string.plugin_group_export_success else R.string.plugin_group_export_failed
                ),
                Toast.LENGTH_LONG
            )
            onFinished()
        }
        val submitted = runCatching { worker.execute {
            val success = runCatching {
                require(uri.scheme == ContentResolver.SCHEME_CONTENT)
                val group = checkNotNull(PluginGroupStore.fromContext(context).readGroups().firstOrNull { it.id == groupId })
                val repo = PluginRepository.fromContext(context, allowExternalSelfSigned = true)
                withStagedArchive(stagingDirectory(context)) { archive ->
                    archive.outputStream().buffered().use { PluginGroupArchive.export(group, repo, it) }
                    check(archive.length() in 1..PluginGroupArchive.MAX_ARCHIVE_BYTES)
                    val output = checkNotNull(context.contentResolver.openOutputStream(uri, "wt"))
                    output.use { destination -> archive.inputStream().use { copyArchive(it, destination) } }
                }
            }.isSuccess
            main.post { finish(success) }
        } }.isSuccess
        if (submitted) host.activity.toast(host.activity.getString(R.string.plugin_group_export_progress))
        else finish(false)
    }

    private fun publishDigest(context: Context, repo: PluginRepository): Boolean = context.modulePreferences().edit()
        .putString(RemoteHookConfigContract.KEY_PLUGIN_INDEX_DIGEST, repo.currentRemoteDigest()).commit()

    private fun dispose(preview: PluginGroupImportPreview) {
        runCatching { worker.execute { runCatching(preview::close) } }.onFailure { runCatching(preview::close) }
    }

    private fun stagingDirectory(context: Context): File = SecurePayloadStore.prepareDirectory(
        context.cacheDir, "bilgroup-transfers"
    ).getOrThrow()

    private inline fun <T> withStagedArchive(directory: File, block: (File) -> T): T {
        val file = File.createTempFile("group-", ".${PluginGroupArchive.FILE_EXTENSION}", directory)
        return try { block(file) } finally { file.delete() }
    }

    private fun copyArchive(input: InputStream, output: OutputStream, cancelled: () -> Boolean = { false }) {
        val buffer = ByteArray(64 * 1024)
        var total = 0L
        while (true) {
            check(!cancelled())
            val count = input.read(buffer)
            if (count < 0) break
            if (count == 0) continue
            total += count
            require(total <= PluginGroupArchive.MAX_ARCHIVE_BYTES) { "Plugin group exceeds archive limit" }
            output.write(buffer, 0, count)
        }
        require(total > 0L) { "Plugin group archive is empty" }
    }

    @Suppress("DEPRECATION")
    private fun resolveHostVersionCode(context: Context): Long = runCatching {
        context.packageManager.getPackageInfo(HostRuntimeDiagnosticsQueryContract.TARGET_PACKAGE, 0).versionCodeCompat
    }.getOrDefault(0L)

    private fun PluginModalHost.isLive(): Boolean = !activity.isFinishing && !activity.isDestroyed
}

// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.Bilibili_Innocent_Lab.xposedmodule.plugin.runtime

import android.content.ContentProviderClient
import android.content.Context
import android.net.Uri
import android.os.ParcelFileDescriptor
import com.Bilibili_Innocent_Lab.xposedmodule.BuildConfig
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.audio.AudioSpeechProviderBridge
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.audio.BilpAudioOrtPluginProvider
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.audio.OFFICIAL_AUDIO_ORT_PLUGIN_ID
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.comment.BilpCommentClassifierPluginProvider
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.comment.BilpCommentVisibilityPluginProvider
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.comment.CommentClassifierProviderBridge
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.comment.CommentVisibilityProviderBridge
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.comment.OFFICIAL_COMMENT_CLASSIFIER_PLUGIN_ID
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.comment.OFFICIAL_COMMENT_VISIBILITY_PLUGIN_ID
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.interpolation.BilpRifePluginProvider
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.interpolation.FrameInterpolationProviderBridge
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.interpolation.OFFICIAL_RIFE_PLUGIN_ID
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.sponsor.BilpSponsorBlockPluginProvider
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.sponsor.OFFICIAL_SPONSORBLOCK_PLUGIN_ID
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.sponsor.SponsorBlockProviderBridge
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.visual.BilpVisualSrClsPluginProvider
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.visual.OFFICIAL_VISUAL_SR_CLS_PLUGIN_ID
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.visual.VisualSrClsProviderBridge
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.container.BilpPackageBudgets
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.capability.HostCapabilityCatalog
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.container.BilpPackageReadException
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.container.BilpPackageVerifier
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.container.BilpVerifyException
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.container.PluginIndexCodec
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.container.PluginIndexEntry
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.container.TrustedSignerRegistry
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.container.VerifiedBilpBundle
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.diagnostics.PluginRuntimeDiagnostics
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.diagnostics.PluginRuntimeStatus
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.sandbox.HostResolvedFieldRef
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.sandbox.HostResolvedMemberRef
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.sandbox.PluginDiagnosticSink
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.sandbox.PluginHookBridge
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.sandbox.PluginSettingsReader
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.sandbox.SandboxedPluginHookRegistrar
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.sandbox.TierCExtensionSink
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.sandbox.TierCPluginRuntime
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.security.PluginSecurityGateway
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.security.RuntimeRevocationCoordinator
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.state.PluginTrustOrigin
import com.Bilibili_Innocent_Lab.xposedmodule.provider.PluginPayloadProvider
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.HostThreadGuard
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.StartupTrace
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.payload.DualChannelFdOpener
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.payload.SecurePayloadStore
import com.bilab.core.settings.PluginSettingKeySpace
import com.bilab.plugin.api.model.AdaptPatchEntry
import com.bilab.plugin.api.model.DexQuerySpec
import com.bilab.plugin.api.model.HostAppInfo
import com.bilab.plugin.api.model.HostThemeSnapshot
import com.bilab.plugin.api.model.PluginApiVersion
import com.bilab.plugin.api.model.PluginProcessScope
import com.bilab.plugin.api.model.PluginQuarantineReason
import com.bilab.plugin.api.model.PluginTier
import com.bilab.plugin.api.spi.ContentFilterExtension
import com.bilab.plugin.api.spi.DanmakuBatchFilter
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FilterInputStream
import java.io.InputStream
import java.lang.reflect.Executable
import java.lang.reflect.Field
import java.lang.reflect.Member
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.Collections
import java.util.Locale

internal interface PluginPackageSource {
    fun prepareCache(root: File, entries: List<PluginIndexEntry>) {}
    fun fetchIndexJson(): String?
    fun fetchPackageBytes(entry: PluginIndexEntry): ByteArray?
    fun fetchPackageFile(entry: PluginIndexEntry, cacheDir: File): File? = null
    fun fetchSettingsJson(): String? = null
}

internal data class VerifiedPluginPackageFile(val file: File, val bundle: VerifiedBilpBundle)

internal object HostPluginPackageFiles {
    private val invalidFileNameChars = Regex("[^a-zA-Z0-9._-]")

    fun prepareDirectory(cacheDir: File): File? =
        SecurePayloadStore.prepareDirectory(cacheDir, "packages").getOrNull()

    fun targetFile(packagesDir: File, entry: PluginIndexEntry): File {
        val safeId = entry.pluginId.replace(invalidFileNameChars, "_")
        val shaPrefix = entry.packageSha256.lowercase(Locale.ROOT).take(16)
        return File(packagesDir, "$safeId-$shaPrefix.bilp")
    }

    fun loadCachedOnly(
        entry: PluginIndexEntry,
        cacheDir: File,
        verify: (File) -> VerifiedBilpBundle
    ): VerifiedPluginPackageFile? {
        val packagesDir = File(cacheDir, "packages")
        if (!SecurePayloadStore.isSafeDirectory(packagesDir, cacheDir)) return null
        val target = targetFile(packagesDir, entry)
        if (!SecurePayloadStore.isSafeRegularFile(target)) return null
        return try {
            VerifiedPluginPackageFile(target, verify(target))
        } catch (_: BilpPackageReadException) {
            null
        }
    }

    fun load(
        entry: PluginIndexEntry,
        cacheDir: File,
        openTrustedSource: () -> InputStream?,
        verify: (File) -> VerifiedBilpBundle
    ): VerifiedPluginPackageFile? {
        val packagesDir = prepareDirectory(cacheDir) ?: return null
        val target = targetFile(packagesDir, entry)
        if (SecurePayloadStore.isSafeRegularFile(target)) {
            try {
                return VerifiedPluginPackageFile(target, verify(target))
            } catch (_: BilpPackageReadException) {
                // 原始文件缺损只回源一次。摘要匹配后的容器/验签失败保留原原因。
            }
        }

        // 在打开 Provider 文件描述符前准备私有暂存，失败时允许调用方使用有界内存路径。
        val staged = runCatching { File.createTempFile("bilp-stream-", ".tmp", packagesDir) }.getOrNull()
            ?: return null
        try {
            try {
                StartupTrace.measure("plugin.package.fetch") {
                    val stream = openTrustedSource() ?: return null
                    stream.use { input ->
                        staged.outputStream().buffered().use { out ->
                            val scratch = ByteArray(64 * 1024)
                            var total = 0L
                            while (true) {
                                val count = input.read(scratch)
                                if (count < 0) break
                                if (count == 0) continue
                                total += count
                                if (total > BilpPackageBudgets.MAX_V2_PACKAGE_BYTES) {
                                    throw BilpVerifyException(PluginQuarantineReason.INVALID_PACKAGE, "Plugin package exceeds size limit")
                                }
                                out.write(scratch, 0, count)
                            }
                        }
                    }
                }
                SecurePayloadStore.enforcePosixMode(staged.toPath(), SecurePayloadStore.MODE_FILE_READONLY)
            } catch (ex: BilpVerifyException) {
                throw ex
            } catch (_: Exception) {
                return null
            }
            val bundle = verify(staged)
            // 仅发布已验的同一私有制品。读者不会看到复制或验证中的临时文件。
            if (!moveStagedPackage(staged, target)) {
                return null
            }
            return VerifiedPluginPackageFile(target, bundle)
        } finally {
            runCatching { Files.deleteIfExists(staged.toPath()) }
        }
    }

    internal fun moveStagedPackage(staged: File, target: File): Boolean {
        val stagedPath = staged.toPath()
        val targetPath = target.toPath()
        try {
            Files.move(stagedPath, targetPath, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            return true
        } catch (_: AtomicMoveNotSupportedException) {
            // 挂载点或底层文件系统不支持原子移动时，回退普通替换或同目录二次拷贝替换。
        } catch (_: Exception) {
            return false
        }
        return runCatching {
            try {
                Files.move(stagedPath, targetPath, StandardCopyOption.REPLACE_EXISTING)
            } catch (_: Exception) {
                val fallbackCopy = File.createTempFile("bilp-copy-", ".tmp", target.parentFile)
                try {
                    Files.copy(stagedPath, fallbackCopy.toPath(), StandardCopyOption.REPLACE_EXISTING)
                    SecurePayloadStore.enforcePosixMode(fallbackCopy.toPath(), SecurePayloadStore.MODE_FILE_READONLY)
                    Files.move(fallbackCopy.toPath(), targetPath, StandardCopyOption.REPLACE_EXISTING)
                } finally {
                    runCatching { Files.deleteIfExists(fallbackCopy.toPath()) }
                }
            }
            SecurePayloadStore.enforcePosixMode(targetPath, SecurePayloadStore.MODE_FILE_READONLY)
            true
        }.getOrDefault(false)
    }
}

/**
 * Host-side read-only [PluginPackageSource] backed by [PluginPayloadProvider].
 * Uses unstable [ContentProviderClient] channels so provider restarts or crashes never tear down the host.
 */
internal class ProviderPluginPackageSource(
    private val context: Context
) : PluginPackageSource {

    private class ClientBackedInputStream(
        delegate: InputStream,
        private val client: ContentProviderClient
    ) : FilterInputStream(delegate) {
        override fun close() {
            try {
                super.close()
            } finally {
                runCatching { client.close() }
            }
        }
    }

    override fun prepareCache(root: File, entries: List<PluginIndexEntry>) = HostPluginPackageCache.prepare(context, root, entries)

    override fun fetchIndexJson(): String? =
        querySingleStringColumn(
            uri = PluginPayloadProvider.INDEX_URI,
            columnName = PluginPayloadProvider.COLUMN_INDEX_JSON
        )

    override fun fetchSettingsJson(): String? =
        querySingleStringColumn(
            uri = PluginPayloadProvider.SETTINGS_URI,
            columnName = PluginPayloadProvider.COLUMN_SETTINGS_JSON
        )

    private fun openPackageStream(entry: PluginIndexEntry): InputStream? {
        val resolver = context.contentResolver ?: return null
        val uri = PluginPayloadProvider.PACKAGE_URI.buildUpon()
            .appendQueryParameter(PluginPayloadProvider.PARAM_PLUGIN_ID, entry.pluginId)
            .build()
        val unstableClient = runCatching {
            resolver.acquireUnstableContentProviderClient(PluginPayloadProvider.AUTHORITY)
        }.getOrNull()
        return DualChannelFdOpener.openReadOnly(
            openRemote = {
                val client = unstableClient ?: return@openReadOnly null
                try {
                    val pfd = client.openFile(uri, "r")
                    if (pfd != null) {
                        ClientBackedInputStream(ParcelFileDescriptor.AutoCloseInputStream(pfd), client)
                    } else {
                        runCatching { client.close() }
                        null
                    }
                } catch (_: Throwable) {
                    runCatching { client.close() }
                    null
                }
            },
            openProvider = {
                // Only fall back to ContentResolver when acquireUnstableContentProviderClient is unavailable
                // (e.g., Robolectric/mock resolvers) so a crashed remote provider never kills the host.
                if (unstableClient != null) {
                    null
                } else {
                    resolver.openFileDescriptor(uri, "r")?.let { pfd ->
                        ParcelFileDescriptor.AutoCloseInputStream(pfd)
                    }
                }
            }
        )
    }

    override fun fetchPackageBytes(entry: PluginIndexEntry): ByteArray? {
        val stream = openPackageStream(entry) ?: return null
        return stream.use { input ->
            val maxBytes = BilpPackageVerifier.MAX_PACKAGE_FILE_BYTES.toInt()
            val out = ByteArrayOutputStream()
            val buffer = ByteArray(16 * 1024)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                if (read == 0) continue
                if (out.size() + read > maxBytes) {
                    return null
                }
                out.write(buffer, 0, read)
            }
            out.toByteArray()
        }
    }

    internal fun fetchVerifiedPackageFile(
        entry: PluginIndexEntry,
        cacheDir: File,
        verify: (File) -> VerifiedBilpBundle
    ): VerifiedPluginPackageFile? =
        HostPluginPackageFiles.load(entry, cacheDir, { openPackageStream(entry) }, verify)

    private fun querySingleStringColumn(uri: Uri, columnName: String): String? {
        val resolver = context.contentResolver ?: return null
        val unstableClient = runCatching {
            resolver.acquireUnstableContentProviderClient(PluginPayloadProvider.AUTHORITY)
        }.getOrNull()
        val cursor = if (unstableClient != null) {
            try {
                unstableClient.query(uri, arrayOf(columnName), null, null, null)
            } catch (_: Throwable) {
                null
            }
        } else {
            runCatching {
                resolver.query(uri, arrayOf(columnName), null, null, null)
            }.getOrNull()
        }
        return try {
            cursor?.use { c ->
                if (!c.moveToFirst()) return@use null
                val idx = c.getColumnIndex(columnName)
                if (idx < 0) null else c.getString(idx)
            }
        } finally {
            runCatching { unstableClient?.close() }
        }
    }
}

internal enum class PluginBootstrapStatus {
    SKIPPED_NO_PLUGINS,
    SUCCEEDED,
    INDEX_UNAVAILABLE,
    INDEX_DIGEST_MISMATCH,
    PARTIAL_QUARANTINED
}

internal data class PluginBootstrapResult(
    val status: PluginBootstrapStatus,
    val indexDigest: String = "",
    val activeTierBIds: List<String> = emptyList(),
    val activeTierCIds: List<String> = emptyList(),
    val quarantined: Map<String, PluginQuarantineReason> = emptyMap(),
    val adaptResolution: PluginAdaptResolution = PluginAdaptResolution.EMPTY,
    val offlineCacheUsed: Boolean = false,
    val offlineMissingPluginIds: List<String> = emptyList()
) {
    val activePlugins: List<String> = Collections.unmodifiableList(activeTierBIds + activeTierCIds)
    val isEmpty: Boolean get() = status == PluginBootstrapStatus.SKIPPED_NO_PLUGINS

    companion object {
        val EMPTY = PluginBootstrapResult(status = PluginBootstrapStatus.SKIPPED_NO_PLUGINS)
    }
}

/**
 * Host-side plugin bootstrap coordinator with strict zero-overhead fast-path when
 * [pluginIndexDigest] is blank, fail-closed index/package verification, and per-plugin isolation.
 */
internal object PluginBootstrap {

    internal const val CACHED_INDEX_FILE = "index.json"
    internal const val CACHED_SETTINGS_FILE = "settings.json"

    private val DEFAULT_DIAGNOSTIC_SINK = PluginDiagnosticSink { id, tier, status, reason, faults, hooks ->
        PluginRuntimeDiagnostics.record(id, tier, status, reason, faults, hooks)
    }

    private val DEFAULT_MEDIA_PLUGIN_BINDER: (VerifiedBilpBundle, File, File) -> AutoCloseable? =
        { bundle, packageFile, cacheDir ->
            bindDefaultOfficialPlugin(bundle, packageFile, cacheDir, emptyMap())
        }

    private fun bindDefaultOfficialPlugin(
        bundle: VerifiedBilpBundle,
        packageFile: File,
        cacheDir: File,
        pluginSettings: Map<String, String>
    ): AutoCloseable? = when (bundle.manifest.id) {
        OFFICIAL_AUDIO_ORT_PLUGIN_ID -> {
            val provider = BilpAudioOrtPluginProvider(
                bundle = bundle,
                packageFile = packageFile,
                pluginCacheRoot = File(cacheDir, "media_cache"),
                enabled = true,
                enforcePinnedSpec = true,
                warmupOnLoad = false
            )
            AudioSpeechProviderBridge.install(provider)
            AutoCloseable {
                if (AudioSpeechProviderBridge.activeProvider() === provider) {
                    AudioSpeechProviderBridge.install(null)
                }
                provider.releaseIfIdle()
            }
        }
        OFFICIAL_RIFE_PLUGIN_ID -> {
            val provider = BilpRifePluginProvider(
                bundle = bundle,
                packageFile = packageFile,
                pluginCacheRoot = File(cacheDir, "media_cache"),
                enabled = true
            )
            FrameInterpolationProviderBridge.install(provider)
            AutoCloseable {
                if (FrameInterpolationProviderBridge.activeProvider() === provider) {
                    FrameInterpolationProviderBridge.install(null)
                }
            }
        }
        OFFICIAL_COMMENT_CLASSIFIER_PLUGIN_ID -> {
            val provider = BilpCommentClassifierPluginProvider(
                bundle = bundle,
                packageFile = packageFile,
                pluginCacheRoot = File(cacheDir, "media_cache"),
                enabled = true,
                enforcePinnedOrtSpec = true
            )
            CommentClassifierProviderBridge.install(provider)
            AutoCloseable {
                if (CommentClassifierProviderBridge.activeProvider() === provider) {
                    CommentClassifierProviderBridge.install(null)
                }
                provider.releaseIfIdle()
            }
        }
        OFFICIAL_SPONSORBLOCK_PLUGIN_ID -> {
            val provider = BilpSponsorBlockPluginProvider(
                bundle = bundle,
                packageFile = packageFile,
                pluginCacheRoot = File(cacheDir, "media_cache"),
                moduleVersion = BuildConfig.VERSION_NAME,
                pluginSettings = pluginSettings,
                enabled = true
            )
            SponsorBlockProviderBridge.install(provider)
            AutoCloseable {
                if (SponsorBlockProviderBridge.activeProvider() === provider) {
                    SponsorBlockProviderBridge.install(null)
                }
                provider.close()
            }
        }
        OFFICIAL_COMMENT_VISIBILITY_PLUGIN_ID -> {
            val provider = BilpCommentVisibilityPluginProvider(
                bundle = bundle,
                packageFile = packageFile,
                pluginCacheRoot = File(cacheDir, "media_cache"),
                moduleVersion = BuildConfig.VERSION_NAME,
                pluginSettings = pluginSettings,
                enabled = true
            )
            CommentVisibilityProviderBridge.install(provider)
            AutoCloseable {
                if (CommentVisibilityProviderBridge.activeProvider() === provider) {
                    CommentVisibilityProviderBridge.install(null)
                }
                provider.close()
            }
        }
        OFFICIAL_VISUAL_SR_CLS_PLUGIN_ID -> {
            val provider = BilpVisualSrClsPluginProvider(
                verifiedBundle = bundle,
                packageFile = packageFile,
                cacheRootDir = File(cacheDir, "media_cache"),
                enabled = true
            )
            VisualSrClsProviderBridge.install(provider)
            AutoCloseable {
                if (VisualSrClsProviderBridge.activeProvider() === provider) {
                    VisualSrClsProviderBridge.install(null)
                }
                provider.releaseIfIdle()
            }
        }
        else -> null
    }

    private class PendingTierCPlugin(
        val entry: PluginIndexEntry,
        val bundle: VerifiedBilpBundle,
        val packageBytes: ByteArray?,
        val packageFile: File?
    )

    fun bootstrap(
        pluginIndexDigest: String,
        hostVersionCode: Long,
        hostAppInfo: HostAppInfo,
        themeSnapshot: HostThemeSnapshot,
        hostClassLoader: ClassLoader?,
        source: PluginPackageSource,
        tierBRuntime: TierBPluginRuntime,
        tierCRuntime: TierCPluginRuntime? = null,
        hookBridge: PluginHookBridge = PluginHookBridge.NO_OP,
        signerRegistry: TrustedSignerRegistry = TrustedSignerRegistry(),
        settingsReader: PluginSettingsReader = PluginSettingsReader.EMPTY,
        diagnosticsSink: PluginDiagnosticSink? = DEFAULT_DIAGNOSTIC_SINK,
        apiLevel: Int = PluginApiVersion.CURRENT_API_LEVEL,
        apkPaths: List<File> = emptyList(),
        revocationCoordinator: RuntimeRevocationCoordinator? = null,
        securityGateway: PluginSecurityGateway? = null,
        cacheDir: File? = null,
        mediaPluginBinder: ((VerifiedBilpBundle, File, File) -> AutoCloseable?)? = DEFAULT_MEDIA_PLUGIN_BINDER,
        allowExternalSelfSigned: Boolean = false,
        moduleVersionCode: Long? = null
    ): PluginBootstrapResult {
        val processScope = PluginProcessMatcher.resolveScope(
            processName = hostAppInfo.processName,
            mainPackage = hostAppInfo.packageName
        )
        val isMainProcess = processScope == PluginProcessScope.MAIN
        val isVisualSrClsProcess = processScope == PluginProcessScope.MAIN ||
            processScope == PluginProcessScope.IJK_SERVICE
        if (pluginIndexDigest.isBlank()) {
            if (isMainProcess) SponsorBlockProviderBridge.markBootstrapSettled()
            if (isVisualSrClsProcess) VisualSrClsProviderBridge.markBootstrapSettled()
            return PluginBootstrapResult.EMPTY
        }
        return try {
            bootstrapInternal(
                pluginIndexDigest = pluginIndexDigest,
                hostVersionCode = hostVersionCode,
                hostAppInfo = hostAppInfo,
                themeSnapshot = themeSnapshot,
                hostClassLoader = hostClassLoader,
                source = source,
                tierBRuntime = tierBRuntime,
                tierCRuntime = tierCRuntime,
                hookBridge = hookBridge,
                signerRegistry = signerRegistry,
                settingsReader = settingsReader,
                diagnosticsSink = diagnosticsSink,
                apiLevel = apiLevel,
                apkPaths = apkPaths,
                revocationCoordinator = revocationCoordinator,
                securityGateway = securityGateway,
                cacheDir = cacheDir,
                mediaPluginBinder = mediaPluginBinder,
                allowExternalSelfSigned = allowExternalSelfSigned,
                moduleVersionCode = moduleVersionCode
            )
        } finally {
            if (isMainProcess) SponsorBlockProviderBridge.markBootstrapSettled()
            if (isVisualSrClsProcess) VisualSrClsProviderBridge.markBootstrapSettled()
        }
    }

    private fun bootstrapInternal(
        pluginIndexDigest: String,
        hostVersionCode: Long,
        hostAppInfo: HostAppInfo,
        themeSnapshot: HostThemeSnapshot,
        hostClassLoader: ClassLoader?,
        source: PluginPackageSource,
        tierBRuntime: TierBPluginRuntime,
        tierCRuntime: TierCPluginRuntime?,
        hookBridge: PluginHookBridge,
        signerRegistry: TrustedSignerRegistry,
        settingsReader: PluginSettingsReader,
        diagnosticsSink: PluginDiagnosticSink?,
        apiLevel: Int,
        apkPaths: List<File>,
        revocationCoordinator: RuntimeRevocationCoordinator?,
        securityGateway: PluginSecurityGateway?,
        cacheDir: File?,
        mediaPluginBinder: ((VerifiedBilpBundle, File, File) -> AutoCloseable?)?,
        allowExternalSelfSigned: Boolean,
        moduleVersionCode: Long?
    ): PluginBootstrapResult {

        val onlineIndexJson = StartupTrace.measure("plugin.index.fetch") {
            HostThreadGuard.call("plugin.bootstrap.fetch_index", null) { source.fetchIndexJson() }
        }
        var offlineCacheUsed = false
        val indexJson = if (!onlineIndexJson.isNullOrBlank()) {
            onlineIndexJson
        } else {
            val cached = cacheDir?.let { dir ->
                HostThreadGuard.call("plugin.bootstrap.read_cached_index", null) {
                    readCachedJson(dir, CACHED_INDEX_FILE, BilpPackageVerifier.MAX_JSON_ENTRY_BYTES.toLong())
                }
            }
            if (cached.isNullOrBlank()) {
                return PluginBootstrapResult(
                    status = PluginBootstrapStatus.INDEX_UNAVAILABLE,
                    indexDigest = pluginIndexDigest
                )
            }
            offlineCacheUsed = true
            cached
        }

        val (indexDoc, indexVerified) = StartupTrace.measure("plugin.index.verify") {
            val decoded = PluginIndexCodec.decodeJson(indexJson)
            decoded to (decoded != null && PluginIndexCodec.verifyDigest(decoded, pluginIndexDigest))
        }
        if (indexDoc == null || !indexVerified) {
            if (offlineCacheUsed) {
                return PluginBootstrapResult(
                    status = PluginBootstrapStatus.INDEX_UNAVAILABLE,
                    indexDigest = pluginIndexDigest,
                    offlineCacheUsed = true
                )
            }
            if (indexDoc != null) {
                StartupTrace.mark("plugin.risk.payload_integrity")
                for (entry in indexDoc.entries) {
                    if (entry.enabled) {
                        recordDiagnostic(
                            diagnosticsSink,
                            entry.pluginId,
                            entry.tier,
                            PluginRuntimeStatus.QUARANTINED,
                            PluginQuarantineReason.SIGNATURE_MISMATCH
                        )
                    }
                }
            }
            return PluginBootstrapResult(
                status = PluginBootstrapStatus.INDEX_DIGEST_MISMATCH,
                indexDigest = pluginIndexDigest
            )
        }

        if (!offlineCacheUsed && cacheDir != null) {
            HostThreadGuard.run("plugin.bootstrap.persist_cached_index") {
                persistCachedJsonAtomically(cacheDir, CACHED_INDEX_FILE, indexJson)
            }
        }

        if (cacheDir != null) {
            HostThreadGuard.run("plugin.bootstrap.prepare_cache") {
                source.prepareCache(cacheDir, indexDoc.entries)
            }
        }
        val settingsSnapshot = StartupTrace.measure("plugin.settings.fetch") {
            val onlineSettingsJson = HostThreadGuard.call("plugin.bootstrap.fetch_settings", null) {
                source.fetchSettingsJson()
            }
            if (!onlineSettingsJson.isNullOrBlank()) {
                val decoded = decodePluginSettingsSnapshot(onlineSettingsJson)
                if (cacheDir != null) {
                    HostThreadGuard.run("plugin.bootstrap.persist_cached_settings") {
                        persistCachedJsonAtomically(
                            cacheDir,
                            CACHED_SETTINGS_FILE,
                            serializeFilteredSettingsSnapshot(decoded)
                        )
                    }
                }
                decoded
            } else {
                val cachedSettingsJson = cacheDir?.let { dir ->
                    HostThreadGuard.call("plugin.bootstrap.read_cached_settings", null) {
                        readCachedJson(dir, CACHED_SETTINGS_FILE, BilpPackageVerifier.MAX_JSON_ENTRY_BYTES.toLong())
                    }
                }
                decodePluginSettingsSnapshot(cachedSettingsJson)
            }
        }

        val activeTierB = ArrayList<String>()
        val activeTierC = ArrayList<String>()
        val quarantined = LinkedHashMap<String, PluginQuarantineReason>()
        val offlineMissing = ArrayList<String>()
        val activeQueryMap = LinkedHashMap<String, List<DexQuerySpec>>()
        val activePatchesByPlugin = LinkedHashMap<String, List<AdaptPatchEntry>>()
        val pendingTierC = ArrayDeque<PendingTierCPlugin>()
        val alreadyActiveTierB = tierBRuntime.activePluginIds()

        for (entry in indexDoc.entries) {
            if (entry.targetProcesses.isNotEmpty() &&
                !PluginProcessMatcher.matchesTargetProcesses(
                    targetProcesses = entry.targetProcesses,
                    processName = hostAppInfo.processName,
                    mainPackage = hostAppInfo.packageName
                )
            ) {
                continue
            }
            if (entry.quarantineReason != null) {
                quarantined[entry.pluginId] = entry.quarantineReason
                recordDiagnostic(
                    diagnosticsSink,
                    entry.pluginId,
                    entry.tier,
                    PluginRuntimeStatus.QUARANTINED,
                    entry.quarantineReason
                )
                continue
            }
            if (!entry.enabled) {
                recordDiagnostic(
                    diagnosticsSink,
                    entry.pluginId,
                    entry.tier,
                    PluginRuntimeStatus.DISABLED,
                    null
                )
                continue
            }
            if (entry.tier == PluginTier.DECLARATIVE_BUNDLE && entry.pluginId in alreadyActiveTierB) {
                activeTierB += entry.pluginId
                continue
            }
            if (entry.tier == PluginTier.SIGNED_CODE && tierCRuntime?.isActive(entry.pluginId) == true) {
                activeTierC += entry.pluginId
                continue
            }
            if (revocationCoordinator?.isRevoked(
                    pluginId = entry.pluginId,
                    versionCode = entry.versionCode,
                    packageSha256 = entry.packageSha256,
                    signerSha256 = entry.publicKeySha256
                ) == true
            ) {
                StartupTrace.mark("plugin.risk.revoked")
                quarantineEntry(
                    entry,
                    PluginQuarantineReason.PERMISSION_DENIED,
                    quarantined,
                    diagnosticsSink
                )
                continue
            }

            try {
                val expectedSha = entry.packageSha256.lowercase(Locale.ROOT)
                fun verifyFile(file: File): VerifiedBilpBundle = StartupTrace.measure("plugin.package.verify") {
                    BilpPackageVerifier.verify(
                        packageFile = file,
                        hostVersionCode = hostVersionCode,
                        signerRegistry = signerRegistry,
                        apiLevel = apiLevel,
                        allowExternalSelfSigned = allowExternalSelfSigned,
                        expectedPackageSha256 = expectedSha,
                        moduleVersionCode = moduleVersionCode
                    ).also { requireMatchingIndexEntry(entry, it) }
                }
                val verifiedFile = when {
                    cacheDir == null -> null
                    source is ProviderPluginPackageSource -> source.fetchVerifiedPackageFile(entry, cacheDir, ::verifyFile)
                    else -> StartupTrace.measure("plugin.package.fetch") {
                        source.fetchPackageFile(entry, cacheDir)
                    }?.let { VerifiedPluginPackageFile(it, verifyFile(it)) }
                        ?: HostPluginPackageFiles.loadCachedOnly(entry, cacheDir, ::verifyFile)
                }
                var resolvedFile = verifiedFile?.file
                var resolvedBytes: ByteArray? = null
                val bundle = verifiedFile?.bundle ?: run {
                    val packageBytes = StartupTrace.measure("plugin.package.fetch") {
                        source.fetchPackageBytes(entry)
                    }
                    if (packageBytes == null) {
                        if (offlineCacheUsed) {
                            offlineMissing += entry.pluginId
                            continue
                        }
                        throw BilpVerifyException(PluginQuarantineReason.INVALID_PACKAGE, "Plugin package unavailable")
                    }
                    val verified = StartupTrace.measure("plugin.package.verify") {
                        BilpPackageVerifier.verify(
                            packageBytes = packageBytes,
                            hostVersionCode = hostVersionCode,
                            signerRegistry = signerRegistry,
                            apiLevel = apiLevel,
                            allowExternalSelfSigned = allowExternalSelfSigned,
                            expectedPackageSha256 = expectedSha,
                            moduleVersionCode = moduleVersionCode
                        ).also { requireMatchingIndexEntry(entry, it) }
                    }
                    if (cacheDir != null &&
                        verified.formatVersion == 2 &&
                        entry.tier == PluginTier.SIGNED_CODE
                    ) {
                        resolvedFile = persistVerifiedPackageBytes(cacheDir, entry, packageBytes)
                    }
                    if (entry.tier == PluginTier.SIGNED_CODE && resolvedFile == null) {
                        resolvedBytes = packageBytes
                    }
                    verified
                }
                if (revocationCoordinator?.isRevoked(
                        pluginId = entry.pluginId,
                        versionCode = bundle.manifest.versionCode,
                        packageSha256 = bundle.packageSha256,
                        signerSha256 = bundle.verifiedPublicKeySha256
                    ) == true
                ) {
                    StartupTrace.mark("plugin.risk.revoked")
                    quarantineEntry(
                        entry,
                        PluginQuarantineReason.PERMISSION_DENIED,
                        quarantined,
                        diagnosticsSink
                    )
                    continue
                }
                if (!PluginProcessMatcher.matchesTargetProcesses(
                        processName = hostAppInfo.processName,
                        targetProcesses = bundle.manifest.targetProcesses,
                        mainPackage = hostAppInfo.packageName
                    )
                ) {
                    continue
                }
                if (HostCapabilityCatalog.unsupportedMandatoryRequirements(bundle.manifest.requires).isNotEmpty()) {
                    quarantineEntry(
                        entry,
                        PluginQuarantineReason.API_LEVEL_INCOMPATIBLE,
                        quarantined,
                        diagnosticsSink
                    )
                    continue
                }

                when (bundle.manifest.tier) {
                    PluginTier.DECLARATIVE_BUNDLE -> {
                        val loaded = HostThreadGuard.call("plugin.tierb.${entry.pluginId}", null) {
                            StartupTrace.measure("plugin.activate.tierb") {
                                tierBRuntime.activate(bundle, hostVersionCode)
                            }
                        }
                        if (loaded == null) {
                            quarantineEntry(
                                entry,
                                PluginQuarantineReason.INVALID_PACKAGE,
                                quarantined,
                                diagnosticsSink
                            )
                        } else {
                            activeTierB += entry.pluginId
                            if (loaded.dexQueries.isNotEmpty()) {
                                activeQueryMap[entry.pluginId] = loaded.dexQueries
                            }
                            if (loaded.adaptPatches.isNotEmpty()) {
                                activePatchesByPlugin[entry.pluginId] = loaded.adaptPatches
                            }
                            recordDiagnostic(
                                diagnosticsSink,
                                entry.pluginId,
                                PluginTier.DECLARATIVE_BUNDLE,
                                PluginRuntimeStatus.ACTIVE,
                                null
                            )
                        }
                    }

                    PluginTier.SIGNED_CODE -> {
                        if (tierCRuntime == null) {
                            quarantineEntry(
                                entry,
                                PluginQuarantineReason.PERMISSION_DENIED,
                                quarantined,
                                diagnosticsSink
                            )
                            continue
                        }
                        if (bundle.dexQueries.isNotEmpty()) {
                            activeQueryMap[entry.pluginId] = bundle.dexQueries
                        }
                        val patches = bundle.adaptPatches?.entries.orEmpty()
                        if (patches.isNotEmpty()) {
                            activePatchesByPlugin[entry.pluginId] = patches
                        }
                        pendingTierC += PendingTierCPlugin(
                            entry = entry,
                            bundle = bundle,
                            packageBytes = resolvedBytes,
                            packageFile = resolvedFile
                        )
                    }
                }
            } catch (ex: BilpVerifyException) {
                if (ex.reason == PluginQuarantineReason.SIGNATURE_MISMATCH) {
                    StartupTrace.mark("plugin.risk.payload_integrity")
                }
                quarantineEntry(entry, ex.reason, quarantined, diagnosticsSink)
            } catch (throwable: Throwable) {
                HostThreadGuard.report("plugin.bootstrap.${entry.pluginId}", throwable)
                quarantineEntry(entry, PluginQuarantineReason.INVALID_PACKAGE, quarantined, diagnosticsSink)
            }
        }

        val adaptResolution = StartupTrace.measure("plugin.adapt.resolve") {
            PluginAdaptIntegration.resolveAll(
                apkPaths = apkPaths,
                hostVersionCode = hostVersionCode,
                hostClassLoader = hostClassLoader,
                pluginQueries = activeQueryMap,
                adaptPatchesByPlugin = activePatchesByPlugin
            )
        }
        activePatchesByPlugin.clear()

        if (tierCRuntime != null) {
            while (pendingTierC.isNotEmpty()) {
                val pending = pendingTierC.removeFirst()
                val entry = pending.entry
                try {
                    val pluginId = entry.pluginId
                    if (revocationCoordinator?.isRevoked(
                            pluginId = pluginId,
                            versionCode = pending.bundle.manifest.versionCode,
                            packageSha256 = pending.bundle.packageSha256,
                            signerSha256 = pending.bundle.verifiedPublicKeySha256
                        ) == true
                    ) {
                        StartupTrace.mark("plugin.risk.revoked")
                        quarantineEntry(entry, PluginQuarantineReason.PERMISSION_DENIED, quarantined, diagnosticsSink)
                        continue
                    }
                    val extensionSink = BootstrapTierCExtensionSink(
                        pipeline = tierBRuntime.contentFilterPipeline,
                        circuitBreaker = tierCRuntime.circuitBreaker,
                        resolvedMembersByPlugin = mapOf(pluginId to adaptResolution.resolvedMembersByPlugin[pluginId].orEmpty())
                    )
                    val pluginSettingsReader = buildPluginSettingsReader(
                        pluginId = pluginId,
                        snapshot = settingsSnapshot,
                        fallback = settingsReader
                    )
                    val loaded = HostThreadGuard.call("plugin.tierc.$pluginId", null) {
                        StartupTrace.measure("plugin.activate.tierc") {
                            if (pending.packageFile != null) {
                                tierCRuntime.activate(
                                    bundle = pending.bundle,
                                    packageFile = pending.packageFile,
                                    hostAppInfo = hostAppInfo,
                                    themeSnapshot = themeSnapshot,
                                    hostClassLoader = hostClassLoader,
                                    hookBridge = hookBridge,
                                    settingsReader = pluginSettingsReader,
                                    diagnosticsSink = diagnosticsSink,
                                    extensionSink = extensionSink,
                                    moduleVersionCode = moduleVersionCode,
                                    quarantineResetEpoch = entry.quarantineResetEpoch
                                )
                            } else {
                                tierCRuntime.activate(
                                    bundle = pending.bundle,
                                    packageBytes = requireNotNull(pending.packageBytes),
                                    hostAppInfo = hostAppInfo,
                                    themeSnapshot = themeSnapshot,
                                    hostClassLoader = hostClassLoader,
                                    hookBridge = hookBridge,
                                    settingsReader = pluginSettingsReader,
                                    diagnosticsSink = diagnosticsSink,
                                    extensionSink = extensionSink,
                                    moduleVersionCode = moduleVersionCode,
                                    quarantineResetEpoch = entry.quarantineResetEpoch
                                )
                            }
                        }
                    }
                    if (loaded == null) {
                        val ledgerReason = runCatching {
                            tierCRuntime.bootLedger.quarantineReason(pluginId)
                        }.getOrNull() ?: PluginQuarantineReason.INVALID_PACKAGE
                        quarantined[pluginId] = ledgerReason
                    } else {
                        val requiresOfficialBinder = isOfficialPayloadPlugin(pending.bundle)
                        if (pending.packageFile != null && cacheDir != null && mediaPluginBinder != null) {
                            val handle = runCatching {
                                StartupTrace.measure("plugin.media.bind") {
                                    if (mediaPluginBinder === DEFAULT_MEDIA_PLUGIN_BINDER) {
                                        bindDefaultOfficialPlugin(
                                            bundle = pending.bundle,
                                            packageFile = pending.packageFile,
                                            cacheDir = cacheDir,
                                            pluginSettings = extractPluginStringSettings(pluginId, settingsSnapshot)
                                        )
                                    } else {
                                        mediaPluginBinder(pending.bundle, pending.packageFile, cacheDir)
                                    }
                                }
                            }.onFailure { err ->
                                HostThreadGuard.report("plugin.media_bind.$pluginId", err)
                            }.getOrNull()
                            if (handle != null) {
                                loaded.resourceScope.register("media.binder.$pluginId", handle)
                                activeTierC += pluginId
                            } else if (requiresOfficialBinder) {
                                runCatching { tierCRuntime.unload(pluginId) }
                                quarantineEntry(
                                    entry,
                                    PluginQuarantineReason.API_LEVEL_INCOMPATIBLE,
                                    quarantined,
                                    diagnosticsSink
                                )
                            } else {
                                activeTierC += pluginId
                            }
                        } else if (requiresOfficialBinder && mediaPluginBinder != null) {
                            runCatching { tierCRuntime.unload(pluginId) }
                            quarantineEntry(
                                entry,
                                PluginQuarantineReason.INVALID_PACKAGE,
                                quarantined,
                                diagnosticsSink
                            )
                        } else {
                            activeTierC += pluginId
                        }
                    }
                } catch (throwable: Throwable) {
                    HostThreadGuard.report("plugin.bootstrap.${entry.pluginId}", throwable)
                    quarantineEntry(entry, PluginQuarantineReason.INVALID_PACKAGE, quarantined, diagnosticsSink)
                }
            }
        }

        val finalStatus = when {
            quarantined.isNotEmpty() -> PluginBootstrapStatus.PARTIAL_QUARANTINED
            offlineMissing.isNotEmpty() && activeTierB.isEmpty() && activeTierC.isEmpty() ->
                PluginBootstrapStatus.INDEX_UNAVAILABLE
            else -> PluginBootstrapStatus.SUCCEEDED
        }
        return PluginBootstrapResult(
            status = finalStatus,
            indexDigest = pluginIndexDigest,
            activeTierBIds = Collections.unmodifiableList(activeTierB),
            activeTierCIds = Collections.unmodifiableList(activeTierC),
            quarantined = Collections.unmodifiableMap(quarantined),
            adaptResolution = adaptResolution,
            offlineCacheUsed = offlineCacheUsed,
            offlineMissingPluginIds = Collections.unmodifiableList(offlineMissing)
        )
    }

    private fun isOfficialPayloadPlugin(bundle: VerifiedBilpBundle): Boolean =
        bundle.trustOrigin == PluginTrustOrigin.OFFICIAL_SIGNED &&
            bundle.formatVersion == 2 &&
            bundle.payloadIndex != null

    internal fun persistCachedJsonAtomically(cacheDir: File, fileName: String, content: String): Boolean =
        runCatching {
            if (!cacheDir.exists()) {
                cacheDir.mkdirs()
                SecurePayloadStore.enforcePosixMode(cacheDir.toPath(), SecurePayloadStore.MODE_DIR_PRIVATE)
            }
            if (!SecurePayloadStore.isSafeDirectory(cacheDir)) return@runCatching false
            val target = File(cacheDir, fileName)
            val tempFile = File.createTempFile("bil-meta-", ".tmp", cacheDir)
            try {
                tempFile.writeText(content, Charsets.UTF_8)
                SecurePayloadStore.enforcePosixMode(tempFile.toPath(), SecurePayloadStore.MODE_FILE_READONLY)
                HostPluginPackageFiles.moveStagedPackage(tempFile, target)
            } finally {
                runCatching { Files.deleteIfExists(tempFile.toPath()) }
            }
        }.getOrDefault(false)

    internal fun readCachedJson(cacheDir: File, fileName: String, maxBytes: Long): String? =
        runCatching {
            if (!SecurePayloadStore.isSafeDirectory(cacheDir)) return@runCatching null
            val target = File(cacheDir, fileName)
            if (!SecurePayloadStore.isSafeRegularFile(target)) return@runCatching null
            val length = target.length()
            if (length <= 0L || length > maxBytes) return@runCatching null
            target.readText(Charsets.UTF_8)
        }.getOrNull()

    internal fun serializeFilteredSettingsSnapshot(snapshot: Map<String, Any>): String {
        val obj = JSONObject()
        for ((key, value) in snapshot) {
            if (!PluginSettingKeySpace.isPluginKey(key)) continue
            when (value) {
                is Boolean, is Int, is Long, is String -> obj.put(key, value)
            }
        }
        return obj.toString()
    }

    internal fun extractPluginStringSettings(
        pluginId: String,
        snapshot: Map<String, Any>
    ): Map<String, String> {
        if (snapshot.isEmpty()) return emptyMap()
        val scoped = LinkedHashMap<String, String>()
        for ((key, value) in snapshot) {
            if (PluginSettingKeySpace.belongsToPlugin(key, pluginId)) {
                when (value) {
                    is String -> scoped[key] = value
                    is Boolean, is Int, is Long -> scoped[key] = value.toString()
                }
            }
        }
        return if (scoped.isEmpty()) emptyMap() else Collections.unmodifiableMap(scoped)
    }

    internal fun decodePluginSettingsSnapshot(rawJson: String?): Map<String, Any> {
        if (rawJson.isNullOrBlank()) return emptyMap()
        return runCatching {
            val json = JSONObject(rawJson)
            val result = LinkedHashMap<String, Any>()
            val keys = json.keys()
            while (keys.hasNext()) {
                val key = keys.next() ?: continue
                if (!PluginSettingKeySpace.isPluginKey(key)) continue
                when (val value = json.opt(key)) {
                    is Boolean, is Int, is String -> result[key] = value
                    is Long -> if (value in Int.MIN_VALUE..Int.MAX_VALUE) {
                        result[key] = value.toInt()
                    }
                }
            }
            Collections.unmodifiableMap(result)
        }.getOrDefault(emptyMap())
    }

    private fun buildPluginSettingsReader(
        pluginId: String,
        snapshot: Map<String, Any>,
        fallback: PluginSettingsReader
    ): PluginSettingsReader {
        val hasPluginKeys = snapshot.keys.any { PluginSettingKeySpace.belongsToPlugin(it, pluginId) }
        if (!hasPluginKeys) return fallback
        return object : PluginSettingsReader {
            override fun getBoolean(key: String, defaultValue: Boolean): Boolean {
                if (!PluginSettingKeySpace.belongsToPlugin(key, pluginId)) {
                    return fallback.getBoolean(key, defaultValue)
                }
                return snapshot[key] as? Boolean ?: fallback.getBoolean(key, defaultValue)
            }

            override fun getInt(key: String, defaultValue: Int): Int {
                if (!PluginSettingKeySpace.belongsToPlugin(key, pluginId)) {
                    return fallback.getInt(key, defaultValue)
                }
                return snapshot[key] as? Int ?: fallback.getInt(key, defaultValue)
            }

            override fun getString(key: String, defaultValue: String): String {
                if (!PluginSettingKeySpace.belongsToPlugin(key, pluginId)) {
                    return fallback.getString(key, defaultValue)
                }
                return snapshot[key] as? String ?: fallback.getString(key, defaultValue)
            }
        }
    }

    private fun matchesIndexEntry(entry: PluginIndexEntry, bundle: VerifiedBilpBundle): Boolean {
        val m = bundle.manifest
        if (m.id != entry.pluginId) return false
        if (m.versionCode != entry.versionCode) return false
        if (m.tier != entry.tier) return false
        if (m.permissions != entry.permissions) return false
        val indexPub = entry.publicKeySha256?.lowercase(Locale.ROOT)?.takeIf { it.isNotBlank() }
        val actualPub = bundle.verifiedPublicKeySha256?.lowercase(Locale.ROOT)?.takeIf { it.isNotBlank() }
            ?: m.publicKeySha256?.lowercase(Locale.ROOT)?.takeIf { it.isNotBlank() }
        if (m.tier == PluginTier.SIGNED_CODE) {
            if (indexPub == null || actualPub == null || indexPub != actualPub) return false
        } else if (indexPub != actualPub) {
            return false
        }
        if (entry.targetProcesses.isNotEmpty()) {
            val manifestScopes = m.targetProcesses.map { it.name }.sorted()
            if (entry.targetProcesses.distinct().sorted() != manifestScopes) return false
        }
        return true
    }

    private fun requireMatchingIndexEntry(entry: PluginIndexEntry, bundle: VerifiedBilpBundle) {
        if (!matchesIndexEntry(entry, bundle)) {
            throw BilpVerifyException(PluginQuarantineReason.SIGNATURE_MISMATCH, "Verified package identity changed")
        }
    }

    private fun quarantineEntry(
        entry: PluginIndexEntry,
        reason: PluginQuarantineReason,
        quarantined: MutableMap<String, PluginQuarantineReason>,
        diagnosticsSink: PluginDiagnosticSink?
    ) {
        quarantined[entry.pluginId] = reason
        recordDiagnostic(
            diagnosticsSink,
            entry.pluginId,
            entry.tier,
            PluginRuntimeStatus.QUARANTINED,
            reason
        )
    }

    private fun recordDiagnostic(
        sink: PluginDiagnosticSink?,
        pluginId: String,
        tier: PluginTier,
        status: PluginRuntimeStatus,
        reason: PluginQuarantineReason?
    ) {
        if (sink == null) return
        runCatching {
            sink.record(pluginId, tier, status, reason, faultCount = 0, hookCount = 0)
        }
    }

    private fun persistVerifiedPackageBytes(
        cacheDir: File,
        entry: PluginIndexEntry,
        packageBytes: ByteArray
    ): File? = runCatching {
        val packagesDir = HostPluginPackageFiles.prepareDirectory(cacheDir) ?: return@runCatching null
        val target = HostPluginPackageFiles.targetFile(packagesDir, entry)
        val expectedSha = entry.packageSha256.lowercase(Locale.ROOT)
        if (SecurePayloadStore.isSafeRegularFile(target)) {
            val cachedDigest = runCatching {
                target.inputStream().buffered().use { input ->
                    SecurePayloadStore.digestStream(input, maxBytes = BilpPackageBudgets.MAX_V2_PACKAGE_BYTES)
                }
            }.getOrNull()
            if (cachedDigest != null &&
                MessageDigest.isEqual(
                    cachedDigest.sha256.lowercase(Locale.ROOT).toByteArray(Charsets.US_ASCII),
                    expectedSha.toByteArray(Charsets.US_ASCII)
                )
            ) {
                return@runCatching target
            }
        }
        val tempFile = File.createTempFile("bilp-bytes-", ".tmp", packagesDir)
        try {
            tempFile.writeBytes(packageBytes)
            SecurePayloadStore.enforcePosixMode(tempFile.toPath(), SecurePayloadStore.MODE_FILE_READONLY)
            if (!HostPluginPackageFiles.moveStagedPackage(tempFile, target)) return@runCatching null
            target
        } finally {
            if (tempFile.exists()) {
                tempFile.delete()
            }
        }
    }.getOrNull()

    private class BootstrapTierCExtensionSink(
        private val pipeline: ContentFilterPipeline,
        private val circuitBreaker: com.Bilibili_Innocent_Lab.xposedmodule.plugin.sandbox.PluginFaultCircuitBreaker,
        private val resolvedMembersByPlugin: Map<String, Map<String, Member>>
    ) : TierCExtensionSink {
        override fun handlesContentFilterFor(pipeline: ContentFilterPipeline): Boolean =
            this.pipeline === pipeline

        override fun registerContentFilter(pluginId: String, extension: ContentFilterExtension): AutoCloseable =
            pipeline.registerContentFilter(pluginId, extension) {
                circuitBreaker.recordFault(pluginId)
            }

        override fun registerDanmakuBatchFilter(pluginId: String, filter: DanmakuBatchFilter): AutoCloseable =
            pipeline.registerDanmakuBatchFilter(pluginId, filter) {
                circuitBreaker.recordFault(pluginId)
            }

        override fun resolveMember(
            pluginId: String,
            queryId: String,
            registrar: SandboxedPluginHookRegistrar
        ): HostResolvedMemberRef? {
            val member = resolvedMembersByPlugin[pluginId]?.get(queryId) ?: return null
            return (member as? Executable)?.let { registrar.issueMemberRef(it) }
        }

        override fun resolveField(
            pluginId: String,
            queryId: String,
            registrar: SandboxedPluginHookRegistrar
        ): HostResolvedFieldRef? {
            val member = resolvedMembersByPlugin[pluginId]?.get(queryId) ?: return null
            return (member as? Field)?.let { registrar.issueFieldRef(it) }
        }
    }
}

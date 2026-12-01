package com.Bilibili_Innocent_Lab.xposedmodule.plugin.runtime

import android.content.ContentProviderClient
import android.content.Context
import android.net.Uri
import android.os.ParcelFileDescriptor
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.audio.AudioSpeechProviderBridge
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.audio.BilpAudioOrtPluginProvider
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.audio.OFFICIAL_AUDIO_ORT_PLUGIN_ID
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.comment.BilpCommentClassifierPluginProvider
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.comment.CommentClassifierProviderBridge
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.comment.OFFICIAL_COMMENT_CLASSIFIER_PLUGIN_ID
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.interpolation.BilpRifePluginProvider
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.interpolation.FrameInterpolationProviderBridge
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.interpolation.OFFICIAL_RIFE_PLUGIN_ID
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.container.BilpPackageBudgets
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
import com.Bilibili_Innocent_Lab.xposedmodule.provider.PluginPayloadProvider
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.HostThreadGuard
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.payload.DualChannelFdOpener
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.payload.SecurePayloadStore
import com.bilab.core.settings.PluginSettingKeySpace
import com.bilab.plugin.api.model.AdaptPatchEntry
import com.bilab.plugin.api.model.DexQuerySpec
import com.bilab.plugin.api.model.HostAppInfo
import com.bilab.plugin.api.model.HostThemeSnapshot
import com.bilab.plugin.api.model.PluginApiVersion
import com.bilab.plugin.api.model.PluginQuarantineReason
import com.bilab.plugin.api.model.PluginTier
import com.bilab.plugin.api.spi.ContentFilterExtension
import com.bilab.plugin.api.spi.DanmakuBatchFilter
import org.json.JSONObject
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.FilterInputStream
import java.io.InputStream
import java.lang.reflect.Executable
import java.lang.reflect.Field
import java.lang.reflect.Member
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

    override fun fetchPackageFile(entry: PluginIndexEntry, cacheDir: File): File? {
        val expectedSha = entry.packageSha256.lowercase(Locale.ROOT)
        val safeId = entry.pluginId.replace(Regex("[^a-zA-Z0-9._-]"), "_")
        val packagesDir = File(cacheDir, "packages").apply { mkdirs() }
        val target = File(packagesDir, "$safeId-${expectedSha.take(16)}.bilp")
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
                return target
            }
            runCatching { Files.deleteIfExists(target.toPath()) }
        }
        val stream = openPackageStream(entry) ?: return null
        val tempFile = File.createTempFile("bilp-stream-", ".tmp", packagesDir)
        return try {
            val digest = MessageDigest.getInstance("SHA-256")
            var total = 0L
            val buffer = ByteArray(16 * 1024)
            stream.use { input ->
                BufferedOutputStream(FileOutputStream(tempFile)).use { out ->
                    while (true) {
                        val read = input.read(buffer)
                        if (read < 0) break
                        if (read == 0) continue
                        total += read.toLong()
                        if (total > BilpPackageBudgets.MAX_V2_PACKAGE_BYTES) {
                            return null
                        }
                        digest.update(buffer, 0, read)
                        out.write(buffer, 0, read)
                    }
                }
            }
            val actualSha = PluginBootstrap.sha256HexFromDigest(digest.digest())
            if (!MessageDigest.isEqual(
                    actualSha.toByteArray(Charsets.US_ASCII),
                    expectedSha.toByteArray(Charsets.US_ASCII)
                )
            ) {
                return null
            }
            tempFile.setReadOnly()
            Files.move(
                tempFile.toPath(),
                target.toPath(),
                StandardCopyOption.REPLACE_EXISTING
            )
            target.setReadOnly()
            target
        } catch (_: Throwable) {
            null
        } finally {
            if (tempFile.exists()) {
                runCatching { tempFile.delete() }
            }
        }
    }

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
    val adaptResolution: PluginAdaptResolution = PluginAdaptResolution.EMPTY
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

    private val HEX_DIGITS = charArrayOf(
        '0', '1', '2', '3', '4', '5', '6', '7',
        '8', '9', 'a', 'b', 'c', 'd', 'e', 'f'
    )

    private val DEFAULT_DIAGNOSTIC_SINK = PluginDiagnosticSink { id, tier, status, reason, faults, hooks ->
        PluginRuntimeDiagnostics.record(id, tier, status, reason, faults, hooks)
    }

    private val DEFAULT_MEDIA_PLUGIN_BINDER: (VerifiedBilpBundle, File, File) -> AutoCloseable? =
        { bundle, packageFile, cacheDir ->
            when (bundle.manifest.id) {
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
                else -> null
            }
        }

    private class PendingTierCPlugin(
        val entry: PluginIndexEntry,
        val bundle: VerifiedBilpBundle,
        val packageBytes: ByteArray = ByteArray(0),
        val packageFile: File? = null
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
        if (pluginIndexDigest.isBlank()) return PluginBootstrapResult.EMPTY

        val indexJson = HostThreadGuard.call("plugin.bootstrap.fetch_index", null) {
            source.fetchIndexJson()
        }
        if (indexJson.isNullOrBlank()) {
            return PluginBootstrapResult(
                status = PluginBootstrapStatus.INDEX_UNAVAILABLE,
                indexDigest = pluginIndexDigest
            )
        }

        val indexDoc = PluginIndexCodec.decodeJson(indexJson)
        if (indexDoc == null || !PluginIndexCodec.verifyIndexDigest(indexJson, pluginIndexDigest)) {
            if (indexDoc != null) {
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

        if (cacheDir != null) {
            HostThreadGuard.run("plugin.bootstrap.prepare_cache") {
                source.prepareCache(cacheDir, indexDoc.entries)
            }
        }
        val settingsJson = HostThreadGuard.call("plugin.bootstrap.fetch_settings", null) {
            source.fetchSettingsJson()
        }
        val settingsSnapshot = decodePluginSettingsSnapshot(settingsJson)

        val activeTierB = ArrayList<String>()
        val activeTierC = ArrayList<String>()
        val quarantined = LinkedHashMap<String, PluginQuarantineReason>()
        val activeQueryMap = LinkedHashMap<String, List<DexQuerySpec>>()
        val activePatchEntries = ArrayList<AdaptPatchEntry>()
        val pendingTierC = ArrayList<PendingTierCPlugin>()

        for (entry in indexDoc.entries) {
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
            if (revocationCoordinator?.isRevoked(
                    pluginId = entry.pluginId,
                    versionCode = entry.versionCode,
                    packageSha256 = entry.packageSha256,
                    signerSha256 = entry.publicKeySha256
                ) == true
            ) {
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
                var resolvedFile: File? = if (cacheDir != null) {
                    source.fetchPackageFile(entry, cacheDir)
                } else {
                    null
                }
                var resolvedBytes = ByteArray(0)
                val bundle: VerifiedBilpBundle = if (resolvedFile != null) {
                    val verified = BilpPackageVerifier.verify(
                        packageFile = resolvedFile,
                        hostVersionCode = hostVersionCode,
                        signerRegistry = signerRegistry,
                        apiLevel = apiLevel,
                        allowExternalSelfSigned = allowExternalSelfSigned
                    )
                    if (!MessageDigest.isEqual(
                            verified.packageSha256.lowercase(Locale.ROOT).toByteArray(Charsets.US_ASCII),
                            expectedSha.toByteArray(Charsets.US_ASCII)
                        )
                    ) {
                        quarantineEntry(
                            entry,
                            PluginQuarantineReason.SIGNATURE_MISMATCH,
                            quarantined,
                            diagnosticsSink
                        )
                        continue
                    }
                    verified
                } else {
                    val packageBytes = source.fetchPackageBytes(entry)
                    if (packageBytes == null || packageBytes.isEmpty()) {
                        quarantineEntry(
                            entry,
                            PluginQuarantineReason.INVALID_PACKAGE,
                            quarantined,
                            diagnosticsSink
                        )
                        continue
                    }
                    val actualSha = sha256Hex(packageBytes)
                    if (!MessageDigest.isEqual(
                            actualSha.toByteArray(Charsets.US_ASCII),
                            expectedSha.toByteArray(Charsets.US_ASCII)
                        )
                    ) {
                        quarantineEntry(
                            entry,
                            PluginQuarantineReason.SIGNATURE_MISMATCH,
                            quarantined,
                            diagnosticsSink
                        )
                        continue
                    }

                    val verified = BilpPackageVerifier.verify(
                        packageBytes = packageBytes,
                        hostVersionCode = hostVersionCode,
                        signerRegistry = signerRegistry,
                        apiLevel = apiLevel,
                        allowExternalSelfSigned = allowExternalSelfSigned
                    )
                    if (cacheDir != null &&
                        verified.formatVersion == 2 &&
                        entry.tier == PluginTier.SIGNED_CODE
                    ) {
                        resolvedFile = persistVerifiedPackageBytes(cacheDir, entry.pluginId, expectedSha, packageBytes)
                    }
                    resolvedBytes = packageBytes
                    verified
                }
                if (!matchesIndexEntry(entry, bundle)) {
                    quarantineEntry(
                        entry,
                        PluginQuarantineReason.SIGNATURE_MISMATCH,
                        quarantined,
                        diagnosticsSink
                    )
                    continue
                }
                if (revocationCoordinator?.isRevoked(
                        pluginId = entry.pluginId,
                        versionCode = bundle.manifest.versionCode,
                        packageSha256 = bundle.packageSha256,
                        signerSha256 = bundle.verifiedPublicKeySha256
                    ) == true
                ) {
                    quarantineEntry(
                        entry,
                        PluginQuarantineReason.PERMISSION_DENIED,
                        quarantined,
                        diagnosticsSink
                    )
                    continue
                }
                if (!PluginProcessMatcher.matchesTargetProcesses(hostAppInfo.processName, bundle.manifest.targetProcesses)) {
                    continue
                }

                when (bundle.manifest.tier) {
                    PluginTier.DECLARATIVE_BUNDLE -> {
                        val loaded = HostThreadGuard.call("plugin.tierb.${entry.pluginId}", null) {
                            tierBRuntime.activate(bundle, hostVersionCode)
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
                            for (patch in loaded.adaptPatches) {
                                if (PluginAdaptIntegration.isEntryActiveForHost(patch, hostVersionCode)) {
                                    activePatchEntries += patch
                                }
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
                        for (patch in patches) {
                            if (PluginAdaptIntegration.isEntryActiveForHost(patch, hostVersionCode)) {
                                activePatchEntries += patch
                            }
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
                quarantineEntry(entry, ex.reason, quarantined, diagnosticsSink)
            } catch (throwable: Throwable) {
                HostThreadGuard.report("plugin.bootstrap.${entry.pluginId}", throwable)
                quarantineEntry(entry, PluginQuarantineReason.INVALID_PACKAGE, quarantined, diagnosticsSink)
            }
        }

        val adaptResolution = PluginAdaptIntegration.resolveAll(
            apkPaths = apkPaths,
            hostVersionCode = hostVersionCode,
            hostClassLoader = hostClassLoader,
            pluginQueries = activeQueryMap,
            adaptPatches = activePatchEntries
        )

        if (tierCRuntime != null && pendingTierC.isNotEmpty()) {
            val acceptedQueryIdsByPlugin = LinkedHashMap<String, MutableSet<String>>()
            for (qualified in adaptResolution.plan.accepted) {
                acceptedQueryIdsByPlugin
                    .getOrPut(qualified.pluginId) { LinkedHashSet() }
                    .add(qualified.spec.queryId)
            }

            for (pending in pendingTierC) {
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
                        quarantineEntry(entry, PluginQuarantineReason.PERMISSION_DENIED, quarantined, diagnosticsSink)
                        continue
                    }
                    val resolvedMembers = LinkedHashMap<String, Member>()
                    val pluginQueryIds = acceptedQueryIdsByPlugin[pluginId].orEmpty()
                    for (queryId in pluginQueryIds) {
                        adaptResolution.resolvedMethods[queryId]?.let { member ->
                            resolvedMembers[queryId] = member
                        }
                    }
                    val pluginPatches = pending.bundle.adaptPatches?.entries.orEmpty()
                    if (pluginPatches.isNotEmpty()) {
                        val patchResolved = PluginAdaptIntegration.resolveAdaptPatchEntries(
                            entries = pluginPatches,
                            hostVersionCode = hostVersionCode,
                            hostClassLoader = hostClassLoader
                        )
                        for ((key, member) in patchResolved) {
                            if (member != null) {
                                resolvedMembers[key] = member
                            }
                        }
                    }

                    val extensionSink = BootstrapTierCExtensionSink(
                        pipeline = tierBRuntime.contentFilterPipeline,
                        circuitBreaker = tierCRuntime.circuitBreaker,
                        resolvedMembersByPlugin = mapOf(pluginId to resolvedMembers)
                    )
                    val pluginSettingsReader = buildPluginSettingsReader(
                        pluginId = pluginId,
                        snapshot = settingsSnapshot,
                        fallback = settingsReader
                    )
                    val loaded = HostThreadGuard.call("plugin.tierc.$pluginId", null) {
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
                                packageBytes = pending.packageBytes,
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
                    if (loaded == null) {
                        val ledgerReason = runCatching {
                            tierCRuntime.bootLedger.quarantineReason(pluginId)
                        }.getOrNull() ?: PluginQuarantineReason.INVALID_PACKAGE
                        quarantined[pluginId] = ledgerReason
                    } else {
                        activeTierC += pluginId
                        if (pending.packageFile != null && cacheDir != null && mediaPluginBinder != null) {
                            runCatching {
                                mediaPluginBinder(pending.bundle, pending.packageFile, cacheDir)
                            }.onFailure { err ->
                                HostThreadGuard.report("plugin.media_bind.$pluginId", err)
                            }.getOrNull()?.let { handle ->
                                loaded.resourceScope.register("media.binder.$pluginId", handle)
                            }
                        }
                    }
                } catch (throwable: Throwable) {
                    HostThreadGuard.report("plugin.bootstrap.${entry.pluginId}", throwable)
                    quarantineEntry(entry, PluginQuarantineReason.INVALID_PACKAGE, quarantined, diagnosticsSink)
                }
            }
        }

        val finalStatus = if (quarantined.isEmpty()) {
            PluginBootstrapStatus.SUCCEEDED
        } else {
            PluginBootstrapStatus.PARTIAL_QUARANTINED
        }
        return PluginBootstrapResult(
            status = finalStatus,
            indexDigest = pluginIndexDigest,
            activeTierBIds = Collections.unmodifiableList(activeTierB),
            activeTierCIds = Collections.unmodifiableList(activeTierC),
            quarantined = Collections.unmodifiableMap(quarantined),
            adaptResolution = adaptResolution
        )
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
        return true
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
        pluginId: String,
        expectedSha: String,
        packageBytes: ByteArray
    ): File? = runCatching {
        val safeId = pluginId.replace(Regex("[^a-zA-Z0-9._-]"), "_")
        val packagesDir = File(cacheDir, "packages").apply { mkdirs() }
        val target = File(packagesDir, "$safeId-${expectedSha.take(16)}.bilp")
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
            tempFile.setReadOnly()
            Files.move(tempFile.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
            target.setReadOnly()
            target
        } finally {
            if (tempFile.exists()) {
                tempFile.delete()
            }
        }
    }.getOrNull()

    internal fun sha256HexFromDigest(digest: ByteArray): String {
        val chars = CharArray(digest.size * 2)
        for (i in digest.indices) {
            val v = digest[i].toInt() and 0xFF
            chars[i * 2] = HEX_DIGITS[v ushr 4]
            chars[i * 2 + 1] = HEX_DIGITS[v and 0x0F]
        }
        return String(chars)
    }

    private fun sha256Hex(bytes: ByteArray): String =
        sha256HexFromDigest(MessageDigest.getInstance("SHA-256").digest(bytes))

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

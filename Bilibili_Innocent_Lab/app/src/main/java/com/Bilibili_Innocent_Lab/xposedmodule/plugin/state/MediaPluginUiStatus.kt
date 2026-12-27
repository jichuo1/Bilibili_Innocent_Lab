// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.Bilibili_Innocent_Lab.xposedmodule.plugin.state

import android.content.Context
import android.os.Build
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.interpolation.BilpRifePluginProvider
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.interpolation.FrameGpuCapabilityProbe
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.interpolation.FrameInterpolationProviderBridge
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.interpolation.OFFICIAL_RIFE_PLUGIN_ID
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.container.BilpPackageVerifier
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.container.PluginRepository
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.container.TrustedSignerRegistry
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.diagnostics.PluginRuntimeDiagnosticsSnapshot
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.diagnostics.PluginRuntimeStatus
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.HostReceiptClient
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.HostRuntimeDiagnosticsQueryContract
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.ModuleNativeLoader
import com.bilab.plugin.api.model.PluginQuarantineReason
import java.io.File
import java.util.Locale
import java.util.concurrent.Executor
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

internal enum class MediaPluginUiState {
    NOT_INSTALLED,
    DISABLED,
    INSTALLED_RESTART_REQUIRED,
    READY,
    QUARANTINED,
    ABI_UNSUPPORTED
}

internal data class MediaPluginStatusSnapshot(
    val pluginId: String,
    val state: MediaPluginUiState,
    val versionName: String? = null,
    val quarantineReason: PluginQuarantineReason? = null,
    val runtimeAbi: String? = null
)

/**
 * UI-safe status inspector for official self-contained `.bilp v2` plugins
 * (audio, frame interpolation, comment classifier, SponsorBlock, visual SR classifier).
 */
internal object MediaPluginUiStatus {
    private val SUPPORTED_ABIS = setOf("arm64-v8a", "armeabi-v7a")
    private val localProbeBindLock = Any()
    private val inspectExecutor: ExecutorService = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "bil-plugin-ui-status").apply { isDaemon = true }
    }

    fun ensureLocalFramePluginBoundForProbe(context: Context): Boolean {
        val abi = ModuleNativeLoader.runtimeAbi()
        if (abi !in SUPPORTED_ABIS) {
            clearLocalFramePluginBridge()
            return false
        }
        val appContext = context.applicationContext ?: context
        var clearBridgeOutsideLock = false
        val bound = synchronized(localProbeBindLock) {
            val repo = PluginRepository.fromContext(appContext)
            val entry = runCatching {
                repo.exportIndexDocument().entries.firstOrNull { it.pluginId == OFFICIAL_RIFE_PLUGIN_ID }
            }.getOrNull()
            val packageFile = entry?.let {
                runCatching { repo.installedPackageFile(OFFICIAL_RIFE_PLUGIN_ID) }.getOrNull()
            }?.takeIf { it.isFile }
            if (entry == null || !entry.enabled || entry.quarantineReason != null || packageFile == null) {
                clearBridgeOutsideLock = true
                return@synchronized false
            }
            if (FrameInterpolationProviderBridge.activeProvider() != null) return@synchronized true
            val hostVersionCode = resolveTargetHostVersionCode(appContext)
            val bundle = runCatching {
                BilpPackageVerifier.verify(
                    packageFile = packageFile,
                    hostVersionCode = hostVersionCode,
                    signerRegistry = TrustedSignerRegistry()
                )
            }.getOrNull() ?: return@synchronized false
            val provider = BilpRifePluginProvider(
                bundle = bundle,
                packageFile = packageFile,
                pluginCacheRoot = File(appContext.noBackupFilesDir, "bil_plugins/media_cache"),
                enabled = true
            )
            FrameInterpolationProviderBridge.install(provider)
            true
        }
        if (clearBridgeOutsideLock) {
            clearLocalFramePluginBridge()
        }
        return bound
    }

    fun clearLocalFramePluginBridge(pluginId: String = OFFICIAL_RIFE_PLUGIN_ID) {
        if (pluginId != OFFICIAL_RIFE_PLUGIN_ID) return
        val hadProvider = synchronized(localProbeBindLock) {
            FrameInterpolationProviderBridge.activeProvider() != null
        }
        if (hadProvider) {
            FrameInterpolationProviderBridge.install(null)
        }
        FrameGpuCapabilityProbe.resetCache()
    }

    fun clearLocalFramePluginIfInactive(context: Context) {
        val appContext = context.applicationContext ?: context
        val shouldClear = synchronized(localProbeBindLock) {
            if (FrameInterpolationProviderBridge.activeProvider() == null) return@synchronized false
            val repo = PluginRepository.fromContext(appContext)
            val entry = runCatching {
                repo.exportIndexDocument().entries.firstOrNull { it.pluginId == OFFICIAL_RIFE_PLUGIN_ID }
            }.getOrNull()
            val packageFile = entry?.let {
                runCatching { repo.installedPackageFile(OFFICIAL_RIFE_PLUGIN_ID) }.getOrNull()
            }?.takeIf { it.isFile }
            entry == null || !entry.enabled || entry.quarantineReason != null || packageFile == null
        }
        if (shouldClear) {
            clearLocalFramePluginBridge()
        }
    }

    @Suppress("DEPRECATION")
    private fun resolveTargetHostVersionCode(context: Context): Long = runCatching {
        val info = context.packageManager.getPackageInfo(HostRuntimeDiagnosticsQueryContract.TARGET_PACKAGE, 0)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) info.longVersionCode else info.versionCode.toLong()
    }.getOrElse { 9_000_000L }

    fun inspect(
        context: Context,
        pluginId: String,
        runtimeAbi: String? = ModuleNativeLoader.runtimeAbi(),
        diagnosticsSnapshot: PluginRuntimeDiagnosticsSnapshot? = null,
        requireNativeAbi: Boolean = true
    ): MediaPluginStatusSnapshot {
        val appContext = context.applicationContext ?: context
        val repo = PluginRepository.fromContext(appContext)
        val entry = runCatching {
            repo.exportIndexDocument().entries.firstOrNull { it.pluginId == pluginId }
        }.getOrNull()
        val packageFile = if (entry != null) {
            runCatching { repo.installedPackageFile(pluginId) }.getOrNull()
        } else {
            null
        }
        if (entry == null || packageFile == null || !packageFile.isFile) {
            clearLocalFramePluginBridge(pluginId)
            return MediaPluginStatusSnapshot(
                pluginId = pluginId,
                state = MediaPluginUiState.NOT_INSTALLED,
                runtimeAbi = runtimeAbi
            )
        }
        val normalizedAbi = runtimeAbi?.trim()?.lowercase(Locale.ROOT)
        if (requireNativeAbi && normalizedAbi != null && normalizedAbi !in SUPPORTED_ABIS) {
            return MediaPluginStatusSnapshot(
                pluginId = pluginId,
                state = MediaPluginUiState.ABI_UNSUPPORTED,
                versionName = entry.versionName,
                runtimeAbi = normalizedAbi
            )
        }
        if (entry.quarantineReason != null) {
            clearLocalFramePluginBridge(pluginId)
            return MediaPluginStatusSnapshot(
                pluginId = pluginId,
                state = MediaPluginUiState.QUARANTINED,
                versionName = entry.versionName,
                quarantineReason = entry.quarantineReason,
                runtimeAbi = normalizedAbi
            )
        }
        if (!entry.enabled) {
            clearLocalFramePluginBridge(pluginId)
            return MediaPluginStatusSnapshot(
                pluginId = pluginId,
                state = MediaPluginUiState.DISABLED,
                versionName = entry.versionName,
                runtimeAbi = normalizedAbi
            )
        }
        val runtimeEntry = diagnosticsSnapshot?.plugins?.firstOrNull { it.pluginId == pluginId }
        if (runtimeEntry != null) {
            return when (runtimeEntry.status) {
                PluginRuntimeStatus.ACTIVE -> MediaPluginStatusSnapshot(
                    pluginId = pluginId,
                    state = MediaPluginUiState.READY,
                    versionName = entry.versionName,
                    runtimeAbi = normalizedAbi
                )
                PluginRuntimeStatus.QUARANTINED -> MediaPluginStatusSnapshot(
                    pluginId = pluginId,
                    state = MediaPluginUiState.QUARANTINED,
                    versionName = entry.versionName,
                    quarantineReason = runtimeEntry.quarantineReason,
                    runtimeAbi = normalizedAbi
                )
                PluginRuntimeStatus.DISABLED -> MediaPluginStatusSnapshot(
                    pluginId = pluginId,
                    state = MediaPluginUiState.DISABLED,
                    versionName = entry.versionName,
                    runtimeAbi = normalizedAbi
                )
                PluginRuntimeStatus.UNLOADED -> MediaPluginStatusSnapshot(
                    pluginId = pluginId,
                    state = MediaPluginUiState.INSTALLED_RESTART_REQUIRED,
                    versionName = entry.versionName,
                    runtimeAbi = normalizedAbi
                )
            }
        }
        return MediaPluginStatusSnapshot(
            pluginId = pluginId,
            state = MediaPluginUiState.INSTALLED_RESTART_REQUIRED,
            versionName = entry.versionName,
            runtimeAbi = normalizedAbi
        )
    }

    fun inspectAsync(
        context: Context,
        pluginId: String,
        requireNativeAbi: Boolean = true,
        onResult: (MediaPluginStatusSnapshot) -> Unit
    ) {
        val appContext = context.applicationContext ?: context
        inspectAsyncWithQuery(
            pluginId = pluginId,
            queryDiagnostics = { onSnapshot ->
                HostReceiptClient.queryPluginDiagnostics(appContext, allowWake = false, callback = onSnapshot)
            },
            inspectSnapshot = { snapshot ->
                inspect(
                    context = appContext,
                    pluginId = pluginId,
                    diagnosticsSnapshot = snapshot,
                    requireNativeAbi = requireNativeAbi
                )
            },
            onResult = onResult
        )
    }

    internal fun inspectAsyncWithQuery(
        pluginId: String,
        queryDiagnostics: ((PluginRuntimeDiagnosticsSnapshot?) -> Unit) -> Unit,
        inspectSnapshot: (PluginRuntimeDiagnosticsSnapshot?) -> MediaPluginStatusSnapshot,
        onResult: (MediaPluginStatusSnapshot) -> Unit,
        executor: Executor = inspectExecutor
    ) {
        val deliverFallback = {
            runCatching {
                onResult(
                    MediaPluginStatusSnapshot(
                        pluginId = pluginId,
                        state = MediaPluginUiState.NOT_INSTALLED
                    )
                )
            }
        }
        try {
            queryDiagnostics { snapshot ->
                try {
                    executor.execute {
                        val resolved = try {
                            inspectSnapshot(snapshot)
                        } catch (_: Throwable) {
                            MediaPluginStatusSnapshot(
                                pluginId = pluginId,
                                state = MediaPluginUiState.NOT_INSTALLED
                            )
                        }
                        runCatching { onResult(resolved) }
                    }
                } catch (_: Throwable) {
                    deliverFallback()
                }
            }
        } catch (_: Throwable) {
            deliverFallback()
        }
    }
}

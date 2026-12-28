// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.Bilibili_Innocent_Lab.xposedmodule.plugin.state

import android.content.Context
import android.os.Build
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.interpolation.BilpRifePluginProvider
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.interpolation.FrameGpuCapabilityProbe
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.interpolation.FrameInterpolationProviderBridge
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.interpolation.FrameRifeProviderState
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.interpolation.OFFICIAL_RIFE_PLUGIN_ID
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.container.BilpPackageReadException
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.container.BilpPackageVerifier
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.container.BilpVerifyException
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.container.PluginRepository
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.container.TrustedSignerRegistry
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.diagnostics.PluginRuntimeDiagnosticsSnapshot
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.diagnostics.PluginRuntimeStatus
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.HostReceiptClient
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.HostRuntimeDiagnosticsQueryContract
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.ModuleNativeLoader
import com.bilab.plugin.api.model.PluginQuarantineReason
import java.io.File
import java.io.IOException
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executor
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

internal enum class MediaPluginUiState {
    NOT_INSTALLED,
    DISABLED,
    INSTALLED_RESTART_REQUIRED,
    READY,
    QUARANTINED,
    ABI_UNSUPPORTED;

    val allowsFeatureSelection: Boolean
        get() = this == READY || this == INSTALLED_RESTART_REQUIRED

    val canGuideToPluginManager: Boolean
        get() = this == NOT_INSTALLED || this == DISABLED || this == QUARANTINED
}

internal data class MediaPluginStatusSnapshot(
    val pluginId: String,
    val state: MediaPluginUiState,
    val versionName: String? = null,
    val quarantineReason: PluginQuarantineReason? = null,
    val runtimeAbi: String? = null,
    val inspectError: String? = null
) {
    val isTransientError: Boolean
        get() = inspectError != null

    val allowsFeatureSelection: Boolean
        get() = inspectError == null && state.allowsFeatureSelection

    val canGuideToPluginManager: Boolean
        get() = inspectError == null && state.canGuideToPluginManager
}

internal sealed class LocalFrameBindResult {
    data class Ready(
        val provider: BilpRifePluginProvider,
        val newlyBound: Boolean
    ) : LocalFrameBindResult()

    data object NotInstalled : LocalFrameBindResult()
    data object Disabled : LocalFrameBindResult()
    data class Quarantined(val reason: PluginQuarantineReason?) : LocalFrameBindResult()
    data class AbiUnsupported(val runtimeAbi: String?) : LocalFrameBindResult()
    data class RestartRequired(val detail: String?) : LocalFrameBindResult()
    data class TransientError(val errorType: String) : LocalFrameBindResult()
}

/**
 * UI-safe status inspector for official self-contained `.bilp v2` plugins
 * (audio, frame interpolation, comment classifier, SponsorBlock, visual SR classifier).
 */
internal object MediaPluginUiStatus {
    private data class LocalFrameProbeKey(
        val pluginId: String,
        val versionCode: Int,
        val packageSha256: String,
        val abi: String
    )

    private val SUPPORTED_ABIS = setOf("arm64-v8a", "armeabi-v7a")
    private const val MAX_CACHED_LOCAL_PROVIDERS = 2
    private val localProbeBindLock = Any()
    private val loadedNativeDigests: MutableSet<String> = ConcurrentHashMap.newKeySet()
    private val restartLockedDigests: MutableSet<String> = ConcurrentHashMap.newKeySet()
    private val cachedLocalProviders = LinkedHashMap<LocalFrameProbeKey, BilpRifePluginProvider>(4, 0.75f, true)
    private var bridgeEpoch: Long = 0L
    private var desiredBridgeProvider: BilpRifePluginProvider? = null
    private val inspectExecutor: ExecutorService = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "bil-plugin-ui-status").apply { isDaemon = true }
    }

    /**
     * 无锁登记当前模块进程已经加载原生 `.so` 的 `.bilp` 摘要，避免在 `FrameGpuCapabilityProbe`
     * 临界区内反向获取 [localProbeBindLock]（彻底阻断 `L3 -> L1` 反向锁边）。
     */
    fun noteLocalNativeLoaded(packageSha256: String) {
        val normalized = packageSha256.trim().lowercase(Locale.ROOT)
        if (normalized.isNotEmpty()) {
            loadedNativeDigests.add(normalized)
        }
    }

    fun bindLocalFramePluginForProbe(context: Context): LocalFrameBindResult {
        val normalizedAbi = ModuleNativeLoader.runtimeAbi()?.trim()?.lowercase(Locale.ROOT)?.takeIf { it.isNotEmpty() }
        if (normalizedAbi == null || normalizedAbi !in SUPPORTED_ABIS) {
            clearLocalFramePluginBridge()
            return LocalFrameBindResult.AbiUnsupported(normalizedAbi)
        }
        val appContext = context.applicationContext ?: context
        val repo = PluginRepository.fromContext(appContext)
        val packageSnapshot = try {
            repo.readInstalledPackageSnapshot(OFFICIAL_RIFE_PLUGIN_ID)
        } catch (err: Throwable) {
            // 读盘/锁瞬态异常禁止拆毁活跃桥接，返回结构化瞬态错误供 UI 保留或重试。
            return LocalFrameBindResult.TransientError(err.javaClass.simpleName)
        }
        val entry = packageSnapshot.entry
        val packageFile = packageSnapshot.packageFile
        if (entry == null || packageFile == null || !packageFile.isFile) {
            clearLocalFramePluginBridge()
            return LocalFrameBindResult.NotInstalled
        }
        if (entry.quarantineReason != null) {
            clearLocalFramePluginBridge()
            return LocalFrameBindResult.Quarantined(entry.quarantineReason)
        }
        if (!entry.enabled) {
            clearLocalFramePluginBridge()
            return LocalFrameBindResult.Disabled
        }

        val normalizedSha = entry.packageSha256.trim().lowercase(Locale.ROOT)
        if (loadedNativeDigests.isNotEmpty() && normalizedSha !in loadedNativeDigests) {
            clearLocalFramePluginBridge()
            return LocalFrameBindResult.RestartRequired("native_digest_changed")
        }
        if (normalizedSha in restartLockedDigests) {
            clearLocalFramePluginBridge()
            return LocalFrameBindResult.RestartRequired("provider_restart_locked")
        }

        val key = LocalFrameProbeKey(
            pluginId = OFFICIAL_RIFE_PLUGIN_ID,
            versionCode = entry.versionCode,
            packageSha256 = normalizedSha,
            abi = normalizedAbi
        )

        var cachedHit: BilpRifePluginProvider? = null
        var cachedRestartLocked = false
        var cachedNewlyBound = false
        var publishEpoch = -1L
        synchronized(localProbeBindLock) {
            val existing = cachedLocalProviders[key]
            if (existing != null) {
                if (isProviderRestartLocked(existing)) {
                    restartLockedDigests.add(normalizedSha)
                    cachedRestartLocked = true
                    cachedLocalProviders.remove(key)
                    publishEpoch = scheduleBridgeStateLocked(null)
                } else {
                    cachedHit = existing
                    cachedNewlyBound =
                        desiredBridgeProvider !== existing || FrameInterpolationProviderBridge.activeProvider() !== existing
                    publishEpoch = scheduleBridgeStateLocked(existing)
                }
            }
        }
        if (cachedRestartLocked) {
            publishBridgeOutsideLock(publishEpoch)
            FrameGpuCapabilityProbe.resetCache()
            return LocalFrameBindResult.RestartRequired("provider_restart_locked")
        }
        if (cachedHit != null) {
            publishBridgeOutsideLock(publishEpoch)
            return LocalFrameBindResult.Ready(provider = cachedHit!!, newlyBound = cachedNewlyBound)
        }

        // 重 IPC 与多 MB 包验签全部移出 localProbeBindLock，防止阻塞并发启停/卸载。
        val hostVersionCode = resolveTargetHostVersionCode(appContext)
        val bundle = try {
            BilpPackageVerifier.verify(
                packageFile = packageFile,
                hostVersionCode = hostVersionCode,
                signerRegistry = TrustedSignerRegistry(),
                expectedPackageSha256 = normalizedSha
            )
        } catch (err: BilpPackageReadException) {
            if (err.cause is IOException) {
                return LocalFrameBindResult.TransientError(err.cause?.javaClass?.simpleName ?: err.javaClass.simpleName)
            }
            if (!packageFile.exists()) {
                return LocalFrameBindResult.TransientError("package_disappeared")
            }
            return LocalFrameBindResult.Quarantined(err.reason)
        } catch (err: BilpVerifyException) {
            return LocalFrameBindResult.Quarantined(err.reason)
        } catch (err: IOException) {
            return LocalFrameBindResult.TransientError(err.javaClass.simpleName)
        } catch (err: Throwable) {
            return LocalFrameBindResult.TransientError(err.javaClass.simpleName)
        }

        val created = BilpRifePluginProvider(
            bundle = bundle,
            packageFile = packageFile,
            pluginCacheRoot = File(appContext.noBackupFilesDir, "bil_plugins/media_cache"),
            enabled = true
        )

        var finalProvider: BilpRifePluginProvider? = null
        var newlyBound = true
        var conflictReason: String? = null
        synchronized(localProbeBindLock) {
            if (loadedNativeDigests.isNotEmpty() && normalizedSha !in loadedNativeDigests) {
                conflictReason = "native_digest_changed"
                publishEpoch = scheduleBridgeStateLocked(null)
            } else if (normalizedSha in restartLockedDigests) {
                cachedLocalProviders.remove(key)
                conflictReason = "provider_restart_locked"
                publishEpoch = scheduleBridgeStateLocked(null)
            } else {
                val raceWinner = cachedLocalProviders[key]
                if (raceWinner != null) {
                    if (isProviderRestartLocked(raceWinner)) {
                        restartLockedDigests.add(normalizedSha)
                        cachedLocalProviders.remove(key)
                        conflictReason = "provider_restart_locked"
                        publishEpoch = scheduleBridgeStateLocked(null)
                    } else {
                        finalProvider = raceWinner
                        newlyBound =
                            desiredBridgeProvider !== raceWinner ||
                                FrameInterpolationProviderBridge.activeProvider() !== raceWinner
                        publishEpoch = scheduleBridgeStateLocked(raceWinner)
                    }
                } else {
                    cachedLocalProviders[key] = created
                    evictLocalProviderCacheLocked(protectedKey = key)
                    finalProvider = created
                    newlyBound = true
                    publishEpoch = scheduleBridgeStateLocked(created)
                }
            }
        }
        if (conflictReason != null) {
            publishBridgeOutsideLock(publishEpoch)
            FrameGpuCapabilityProbe.resetCache()
            return LocalFrameBindResult.RestartRequired(conflictReason)
        }
        val readyProvider = finalProvider ?: return LocalFrameBindResult.TransientError("bind_missing_provider")
        publishBridgeOutsideLock(publishEpoch)
        return LocalFrameBindResult.Ready(provider = readyProvider, newlyBound = newlyBound)
    }

    fun ensureLocalFramePluginBoundForProbe(context: Context): Boolean =
        bindLocalFramePluginForProbe(context) is LocalFrameBindResult.Ready

    fun clearLocalFramePluginBridge(pluginId: String = OFFICIAL_RIFE_PLUGIN_ID) {
        if (pluginId != OFFICIAL_RIFE_PLUGIN_ID) return
        val epoch = synchronized(localProbeBindLock) {
            scheduleBridgeStateLocked(null)
        }
        publishBridgeOutsideLock(epoch)
        FrameGpuCapabilityProbe.resetCache()
    }

    fun clearLocalFramePluginIfInactive(context: Context) {
        val hasBridge = synchronized(localProbeBindLock) {
            desiredBridgeProvider != null || FrameInterpolationProviderBridge.activeProvider() != null
        }
        if (!hasBridge) return
        val appContext = context.applicationContext ?: context
        val repo = PluginRepository.fromContext(appContext)
        val packageSnapshot = try {
            repo.readInstalledPackageSnapshot(OFFICIAL_RIFE_PLUGIN_ID)
        } catch (_: Throwable) {
            // 瞬时读盘异常禁止误拆活跃桥接。
            return
        }
        val entry = packageSnapshot.entry
        val packageFile = packageSnapshot.packageFile
        val inactive = entry == null || !entry.enabled || entry.quarantineReason != null ||
            packageFile == null || !packageFile.isFile
        if (inactive) {
            clearLocalFramePluginBridge()
        }
    }

    private fun isProviderRestartLocked(provider: BilpRifePluginProvider): Boolean =
        isRestartLockedState(provider.state) || isRestartLockedState(provider.qcomStatus())

    private fun isRestartLockedState(state: FrameRifeProviderState): Boolean =
        state == FrameRifeProviderState.RESTART_REQUIRED ||
            state == FrameRifeProviderState.CLASSLOADER_MISMATCH

    private fun scheduleBridgeStateLocked(nextProvider: BilpRifePluginProvider?): Long {
        desiredBridgeProvider = nextProvider
        bridgeEpoch += 1L
        return bridgeEpoch
    }

    private fun publishBridgeOutsideLock(expectedEpoch: Long) {
        val initialDesired = synchronized(localProbeBindLock) {
            if (bridgeEpoch != expectedEpoch) return
            desiredBridgeProvider
        }
        if (FrameInterpolationProviderBridge.activeProvider() !== initialDesired) {
            FrameInterpolationProviderBridge.install(initialDesired)
        }
        // 若在无锁 install() 期间有更新的 epoch 改写了期望值，且当前桥接被旧值覆盖，则收敛至最新期望值。
        while (true) {
            val (latestEpoch, latestDesired) = synchronized(localProbeBindLock) {
                if (bridgeEpoch == expectedEpoch || FrameInterpolationProviderBridge.activeProvider() === desiredBridgeProvider) {
                    return
                }
                bridgeEpoch to desiredBridgeProvider
            }
            if (FrameInterpolationProviderBridge.activeProvider() === latestDesired) return
            FrameInterpolationProviderBridge.install(latestDesired)
            val converged = synchronized(localProbeBindLock) {
                bridgeEpoch == latestEpoch || FrameInterpolationProviderBridge.activeProvider() === desiredBridgeProvider
            }
            if (converged) return
        }
    }

    private fun evictLocalProviderCacheLocked(protectedKey: LocalFrameProbeKey) {
        while (cachedLocalProviders.size > MAX_CACHED_LOCAL_PROVIDERS) {
            val victim = cachedLocalProviders.keys.firstOrNull { candidate ->
                candidate != protectedKey && candidate.packageSha256 !in loadedNativeDigests
            } ?: break
            cachedLocalProviders.remove(victim)
        }
    }

    internal fun resetLocalFrameProbeCacheForTest() {
        loadedNativeDigests.clear()
        restartLockedDigests.clear()
        val epoch = synchronized(localProbeBindLock) {
            cachedLocalProviders.clear()
            scheduleBridgeStateLocked(null)
        }
        publishBridgeOutsideLock(epoch)
        FrameGpuCapabilityProbe.resetCache()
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
        val normalizedAbi = runtimeAbi?.trim()?.lowercase(Locale.ROOT)?.takeIf { it.isNotEmpty() }
        val packageSnapshot = try {
            repo.readInstalledPackageSnapshot(pluginId)
        } catch (err: Throwable) {
            return MediaPluginStatusSnapshot(
                pluginId = pluginId,
                state = MediaPluginUiState.NOT_INSTALLED,
                runtimeAbi = normalizedAbi,
                inspectError = err.javaClass.simpleName
            )
        }
        val entry = packageSnapshot.entry
        val packageFile = packageSnapshot.packageFile
        if (entry == null || packageFile == null || !packageFile.isFile) {
            clearLocalFramePluginBridge(pluginId)
            return MediaPluginStatusSnapshot(
                pluginId = pluginId,
                state = MediaPluginUiState.NOT_INSTALLED,
                runtimeAbi = normalizedAbi
            )
        }
        if (requireNativeAbi && (normalizedAbi == null || normalizedAbi !in SUPPORTED_ABIS)) {
            clearLocalFramePluginBridge(pluginId)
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
                PluginRuntimeStatus.DISABLED,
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
        val deliverFailure: (Throwable) -> Unit = { err ->
            runCatching {
                onResult(
                    MediaPluginStatusSnapshot(
                        pluginId = pluginId,
                        state = MediaPluginUiState.NOT_INSTALLED,
                        inspectError = err.javaClass.simpleName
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
                        } catch (err: Throwable) {
                            MediaPluginStatusSnapshot(
                                pluginId = pluginId,
                                state = MediaPluginUiState.NOT_INSTALLED,
                                inspectError = err.javaClass.simpleName
                            )
                        }
                        runCatching { onResult(resolved) }
                    }
                } catch (err: Throwable) {
                    deliverFailure(err)
                }
            }
        } catch (err: Throwable) {
            deliverFailure(err)
        }
    }
}

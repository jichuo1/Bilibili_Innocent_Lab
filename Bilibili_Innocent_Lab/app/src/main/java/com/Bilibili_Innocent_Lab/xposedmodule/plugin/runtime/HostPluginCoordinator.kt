// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.Bilibili_Innocent_Lab.xposedmodule.plugin.runtime

import android.content.Context
import android.content.res.Configuration
import com.Bilibili_Innocent_Lab.xposedmodule.BuildConfig
import com.Bilibili_Innocent_Lab.xposedmodule.hook.VersionAdapter
import com.Bilibili_Innocent_Lab.xposedmodule.hook.config.HookConfigSource
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.comment.CommentModelSourceBridge
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.comment.ProviderCommentModelSource
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.freecopy.FreeCopyRuntimeConfig
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.interpolation.FrameInterpolationProviderBridge
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.sponsor.SponsorBlockProviderBridge
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.visual.VisualSrClsProviderBridge
import com.Bilibili_Innocent_Lab.xposedmodule.hook.modern.HookExceptionPolicy
import com.Bilibili_Innocent_Lab.xposedmodule.hook.modern.ModernHookRuntime
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.capability.HostPointSnapshot
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.conflict.FeatureSuppressionRegistry
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.diagnostics.PluginRuntimeDiagnostics
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.diagnostics.PluginRuntimeStatus
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.dispatch.PhysicalHookFrame
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.dispatch.PhysicalHookHandle
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.dispatch.PhysicalHookInstaller
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.dispatch.SharedHookDispatcher
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.sandbox.FileBootLedgerStore
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.sandbox.InMemoryBootLedgerStore
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.sandbox.PluginBootLedger
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.sandbox.PluginDiagnosticSink
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.sandbox.PluginFaultCircuitBreaker
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.sandbox.PluginHookBridge
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.sandbox.SandboxedPluginAgentTools
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.sandbox.TierCPluginRuntime
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.security.PluginSecurityGateway
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.security.RuntimeRevocationCoordinator
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.HostReceiptHost
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.HostRuntimeDiagnosticsSource
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.HostThreadGuard
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.ModuleNativeLoader
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.StartupTrace
import com.Bilibili_Innocent_Lab.xposedmodule.settings.remote.RemoteHookConfigContract
import com.bilab.plugin.api.model.HostAppInfo
import com.bilab.plugin.api.model.HostThemeSnapshot
import com.bilab.plugin.api.model.PluginProcessScope
import io.github.jichuo1.meguviz.android.extensions.versionCodeCompat
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/** Owns the admitted plugin set, runtime, and core filter projection for one host process. */
internal class HostPluginCoordinator {
    private val session = AtomicReference<Session?>(null)

    fun acceptAuthorizedConfig(
        config: HookConfigSource,
        targetPackage: String,
        processName: String,
        hostClassLoader: ClassLoader,
        modernRuntime: ModernHookRuntime,
        pluginPhysicalInstaller: PhysicalHookInstaller? = null
    ) {
        val pluginIndexDigest = config.getString(RemoteHookConfigContract.KEY_PLUGIN_INDEX_DIGEST, "").orEmpty()
        if (pluginIndexDigest.isBlank()) {
            val scope = PluginProcessMatcher.resolveScope(processName, targetPackage)
            if (scope == PluginProcessScope.MAIN) SponsorBlockProviderBridge.markBootstrapSettled()
            if (scope == PluginProcessScope.MAIN || scope == PluginProcessScope.IJK_SERVICE) {
                VisualSrClsProviderBridge.markBootstrapSettled()
            }
            FrameInterpolationProviderBridge.markBootstrapSettled()
            return
        }
        if (session.get() != null) return
        session.compareAndSet(
            null,
            Session(
                pluginIndexDigest = pluginIndexDigest,
                targetPackage = targetPackage,
                processName = processName,
                hostClassLoader = hostClassLoader,
                modernRuntime = modernRuntime,
                pluginPhysicalInstaller = pluginPhysicalInstaller
            )
        )
    }

    fun hasAuthorizedSession(): Boolean = session.get() != null

    fun prepareContentPipeline(): ContentFilterPipeline? = session.get()?.takeIf { it.isMainProcess }?.pipeline

    fun onHostAdaptation(result: VersionAdapter.AdaptResult?) {
        session.get()?.publishHostPoints(result)
    }

    fun featureSuppressionRegistry(): FeatureSuppressionRegistry? = session.get()?.suppressionRegistry

    fun suppressionChecker(): (String) -> Boolean = featureSuppressionRegistry()?.let { it::isSuppressed }
        ?: KEEP_CORE_ACTIVE

    fun currentAgentTools(): SandboxedPluginAgentTools? = session.get()?.runtime?.agentTools

    fun onMainStartupReady(context: Context) {
        session.get()?.takeIf { it.isMainProcess }?.start(context)
    }

    fun onMediaCoreInstalled(context: Context) {
        session.get()?.takeUnless { it.isMainProcess }?.start(context)
    }

    private class Session(
        private val pluginIndexDigest: String,
        private val targetPackage: String,
        private val processName: String,
        private val hostClassLoader: ClassLoader,
        private val modernRuntime: ModernHookRuntime,
        private val pluginPhysicalInstaller: PhysicalHookInstaller?
    ) {
        val isMainProcess = processName == targetPackage
        val pipeline by lazy { ContentFilterPipeline() }
        val suppressionRegistry = FeatureSuppressionRegistry()
        private val hostPointSnapshots = AtomicReference(HostPointSnapshot())
        @Volatile var runtime: TierCPluginRuntime? = null
            private set
        private val started = AtomicBoolean(false)

        fun publishHostPoints(result: VersionAdapter.AdaptResult?) {
            hostPointSnapshots.set(HostPointSnapshot.fromAdaptation(result, hostClassLoader))
        }

        fun start(context: Context) {
            if (!started.compareAndSet(false, true)) return
            HostThreadGuard.run("plugin.bootstrap.start") {
                Thread(HostThreadGuard.runnable("plugin.bootstrap") {
                    StartupTrace.measure("plugin.bootstrap") { activate(context) }
                }, "bil-plugin-bootstrap").apply { isDaemon = true }.start()
            }
        }

        private fun activate(appContext: Context) {
            val tierBRuntime = TierBPluginRuntime(pipeline)
            val cacheRoot = File(appContext.noBackupFilesDir, "bil_plugins")
            val ledgerFile = File(
                cacheRoot,
                PluginBootLedger.ledgerFileNameForProcess(processName, targetPackage)
            )
            val ledgerStore = runCatching {
                FileBootLedgerStore(ledgerFile)
            }.getOrElse {
                InMemoryBootLedgerStore()
            }
            val securityGateway = PluginSecurityGateway()
            val revocationCoordinator = RuntimeRevocationCoordinator(
                securityGateway = securityGateway
            )
            // 优先联动进程级 NativeHookCoordinator 共享物理 Hook 槽，避免原生功能与插件叠加多层跳板；
            // 未传入协调器桥接时（如独立单测）回退直装 ModernHookRuntime。
            val sharedDispatcher = SharedHookDispatcher(
                pluginPhysicalInstaller ?: PhysicalHookInstaller { executable, onBeforeFrame, onAfterFrame ->
                    val hookKey = "plugin.shared:${executable.declaringClass.name}#${executable.name}"
                    val extraKey = "bil.shd.frame"
                    val paramCount = executable.parameterCount
                    val modernHandle = modernRuntime.install(
                        hookKey,
                        executable,
                        HookExceptionPolicy.PROTECT_HOST
                    ) {
                        before {
                            val param = this
                            val locals = java.util.HashMap<String, Any?>()
                            param.setObjectExtra(extraKey, locals)
                            val frame = object : PhysicalHookFrame {
                                override val thisObject: Any? = param.thisObject
                                override val argCount: Int = paramCount
                                override fun argOrNull(index: Int): Any? = param.argOrNull(index)
                                override fun setArg(index: Int, value: Any?) {
                                    if (index in 0 until paramCount) {
                                        param.args[index] = value
                                    }
                                }
                                override fun hasResult(): Boolean = param.wasResultAssignedByHook()
                                override fun resultOrNull(): Any? = param.result
                                override fun setResult(value: Any?) {
                                    param.result = value
                                }
                                override val hasFailure: Boolean = param.hasThrowable
                                override fun getExtra(key: String): Any? = locals[key]
                                override fun setExtra(key: String, value: Any?) {
                                    locals[key] = value
                                }
                            }
                            onBeforeFrame(frame)
                        }
                        after {
                            val param = this
                            @Suppress("UNCHECKED_CAST")
                            val locals = (param.getObjectExtra(extraKey) as? MutableMap<String, Any?>)
                                ?: java.util.HashMap()
                            val frame = object : PhysicalHookFrame {
                                override val thisObject: Any? = param.thisObject
                                override val argCount: Int = paramCount
                                override fun argOrNull(index: Int): Any? = param.argOrNull(index)
                                override fun setArg(index: Int, value: Any?) = Unit
                                override fun hasResult(): Boolean = param.wasResultAssignedByHook()
                                override fun resultOrNull(): Any? = param.result
                                override fun setResult(value: Any?) {
                                    param.result = value
                                }
                                override val hasFailure: Boolean = param.hasThrowable
                                override fun getExtra(key: String): Any? = locals[key]
                                override fun setExtra(key: String, value: Any?) {
                                    locals[key] = value
                                }
                            }
                            onAfterFrame(frame)
                        }
                    }
                    object : PhysicalHookHandle {
                        override fun unhook() {
                            modernHandle.unhook()
                        }
                    }
                }
            )
            val circuitBreaker = PluginFaultCircuitBreaker()
            val agentTools = SandboxedPluginAgentTools(
                onFault = { pluginId -> circuitBreaker.recordFault(pluginId) }
            )
            val tierCRuntime = TierCPluginRuntime(
                bootLedger = PluginBootLedger(ledgerStore),
                circuitBreaker = circuitBreaker,
                agentTools = agentTools,
                nativeLibRootDir = File(cacheRoot, "media_cache/shared_native"),
                securityGateway = securityGateway,
                revocationCoordinator = revocationCoordinator,
                sharedHookDispatcher = sharedDispatcher,
                suppressionRegistry = suppressionRegistry,
                hostPointSnapshots = hostPointSnapshots
            )
            FreeCopyRuntimeConfig.coreSuppressionChecker =
                suppressionRegistry::isSuppressed
            runtime = tierCRuntime
            @Suppress("DEPRECATION")
            val pkgInfo = runCatching {
                appContext.packageManager.getPackageInfo(targetPackage, 0)
            }.getOrNull()
            val hostVersionCode = pkgInfo?.versionCodeCompat ?: 0L
            val hostVersionName = pkgInfo?.versionName.orEmpty()
            if (!isMainProcess && pkgInfo != null) {
                val mediaSource = HostRuntimeDiagnosticsSource(
                    targetVersionCode = hostVersionCode,
                    targetUpdateTime = pkgInfo.lastUpdateTime,
                    moduleVersionCode = BuildConfig.VERSION_CODE.toLong()
                )
                if (mediaSource.isComplete) {
                    runCatching {
                        HostReceiptHost.initializePluginOnly(
                            application = appContext,
                            processSource = mediaSource,
                            processName = processName
                        )
                    }
                }
            }
            val hostAppInfo = HostAppInfo(
                packageName = targetPackage,
                versionCode = hostVersionCode,
                versionName = hostVersionName,
                processName = processName,
                abi = ModuleNativeLoader.runtimeAbi().orEmpty()
            )
            val res = appContext.resources
            val isDark = (res.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
                Configuration.UI_MODE_NIGHT_YES
            val themeSnapshot = HostThemeSnapshot(
                isDark = isDark,
                surfaceColor = if (isDark) 0xFF18191C.toInt() else 0xFFFFFFFF.toInt(),
                accentColor = 0xFFFB7299.toInt(),
                textPrimaryColor = if (isDark) 0xFFE3E5E7.toInt() else 0xFF18191C.toInt(),
                textSecondaryColor = if (isDark) 0xFF9499A0.toInt() else 0xFF61666D.toInt(),
                density = res.displayMetrics.density
            )
            val apkPaths = runCatching {
                val info = appContext.applicationInfo
                buildList {
                    info.sourceDir?.let { add(File(it)) }
                    info.splitSourceDirs?.forEach { add(File(it)) }
                }
            }.getOrDefault(emptyList())
            val hookBridge = PluginHookBridge.fromSharedDispatcher(
                dispatcher = sharedDispatcher,
                securityGateProvider = { member ->
                    val pluginId = member.pluginId
                    { pluginId == null || !revocationCoordinator.isRevoked(pluginId) }
                }
            )
            val diagnosticsSink = PluginDiagnosticSink { id, tier, status, reason, faults, hooks ->
                PluginRuntimeDiagnostics.record(
                    id, tier, status, reason, faults, hooks
                )
                if (status == PluginRuntimeStatus.QUARANTINED ||
                    status == PluginRuntimeStatus.UNLOADED
                ) {
                    HostReceiptHost.publishPluginDiagnostics()
                }
            }
            if (isMainProcess) CommentModelSourceBridge.install(ProviderCommentModelSource(appContext))
            val source = ProviderPluginPackageSource(appContext)
            try {
                runBootstrapWithRetry {
                    PluginBootstrap.bootstrap(
                        pluginIndexDigest = pluginIndexDigest,
                        hostVersionCode = hostVersionCode,
                        hostAppInfo = hostAppInfo,
                        themeSnapshot = themeSnapshot,
                        hostClassLoader = hostClassLoader,
                        source = source,
                        tierBRuntime = tierBRuntime,
                        tierCRuntime = tierCRuntime,
                        hookBridge = hookBridge,
                        diagnosticsSink = diagnosticsSink,
                        apkPaths = apkPaths,
                        revocationCoordinator = revocationCoordinator,
                        securityGateway = securityGateway,
                        cacheDir = cacheRoot,
                        allowExternalSelfSigned = true,
                        moduleVersionCode = BuildConfig.VERSION_CODE.toLong()
                    )
                }
            } finally {
                if (isMainProcess) SponsorBlockProviderBridge.markBootstrapSettled()
                val scope = PluginProcessMatcher.resolveScope(processName, targetPackage)
                if (scope == PluginProcessScope.MAIN || scope == PluginProcessScope.IJK_SERVICE) {
                    VisualSrClsProviderBridge.markBootstrapSettled()
                }
                FrameInterpolationProviderBridge.markBootstrapSettled()
            }
            HostReceiptHost.publishPluginDiagnostics()
        }
    }

    companion object {
        val process = HostPluginCoordinator()
        private val KEEP_CORE_ACTIVE: (String) -> Boolean = { false }
        internal const val MAX_BOOTSTRAP_RETRIES = 2
        internal val BOOTSTRAP_RETRY_DELAYS_MS = longArrayOf(250L, 500L)

        internal fun runBootstrapWithRetry(
            maxRetries: Int = MAX_BOOTSTRAP_RETRIES,
            retryDelaysMs: LongArray = BOOTSTRAP_RETRY_DELAYS_MS,
            sleep: (Long) -> Unit = Thread::sleep,
            attempt: () -> PluginBootstrapResult
        ): PluginBootstrapResult? {
            var attemptIndex = 0
            while (true) {
                val result = try {
                    attempt()
                } catch (interrupted: InterruptedException) {
                    Thread.currentThread().interrupt()
                    return null
                } catch (_: Throwable) {
                    null
                }
                if (result != null && result.status != PluginBootstrapStatus.INDEX_UNAVAILABLE) {
                    return result
                }
                if (attemptIndex >= maxRetries) {
                    return result
                }
                val delayMs = retryDelaysMs.getOrElse(attemptIndex) { retryDelaysMs.lastOrNull() ?: 250L }
                try {
                    if (delayMs > 0L) sleep(delayMs)
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                    return result
                }
                attemptIndex++
            }
        }
    }
}

// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.Bilibili_Innocent_Lab.xposedmodule.plugin.sandbox

import com.Bilibili_Innocent_Lab.xposedmodule.hook.hostui.common.HostResourceRegistry
import com.Bilibili_Innocent_Lab.xposedmodule.hook.hostui.common.HostTrimSeverity
import com.Bilibili_Innocent_Lab.xposedmodule.hook.modern.ModernHookLog
import com.Bilibili_Innocent_Lab.xposedmodule.hook.modern.ReflectAccess
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.capability.PluginPreflight
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.runtime.PluginProcessMatcher
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.state.PluginGrantStore
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.capability.HostPointSnapshot
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.capability.HostCapabilityCatalog
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.conflict.FeatureSuppressionRegistry
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.container.BilpPayloadIndex
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.container.BilpPayloadKind
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.container.VerifiedBilpBundle
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.diagnostics.PluginRuntimeStatus
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.dispatch.SharedHookDispatcher
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.runtime.ContentFilterPipeline
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.security.PluginSecurityGateway
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.security.RevocationConfirmStatus
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.security.RevocationReceipt
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.security.RuntimeRevocationCoordinator
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.settings.PluginSettingsStore
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.state.PluginMaliciousEvidenceCode
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.state.PluginTrustOrigin
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.payload.Elf16KbVerifier
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.payload.SecurePayloadStore
import com.bilab.core.settings.PluginSettingKeySpace
import com.bilab.plugin.api.model.CapabilityAcquireResult
import com.bilab.plugin.api.model.CapabilityLeaseToken
import com.bilab.plugin.api.model.CapabilityPrepareResult
import com.bilab.plugin.api.model.HostAppInfo
import com.bilab.plugin.api.model.HostCapabilityDescriptor
import com.bilab.plugin.api.model.HostCapabilityHandle
import com.bilab.plugin.api.model.HostThemeSnapshot
import com.bilab.plugin.api.model.PluginApiVersion
import com.bilab.plugin.api.model.PluginCapabilityAccessMode
import com.bilab.plugin.api.model.PluginCapabilityFailureReason
import com.bilab.plugin.api.model.PluginManifest
import com.bilab.plugin.api.model.PluginPermission
import com.bilab.plugin.api.model.PluginQuarantineReason
import com.bilab.plugin.api.model.PluginTier
import com.bilab.plugin.api.spi.AgentToolExtension
import com.bilab.plugin.api.spi.BilPlugin
import com.bilab.plugin.api.spi.ContentFilterExtension
import com.bilab.plugin.api.spi.DanmakuBatchFilter
import com.bilab.plugin.api.spi.HookHandle
import com.bilab.plugin.api.spi.PluginCapabilityClient
import com.bilab.plugin.api.spi.PluginHostContext
import com.bilab.plugin.api.spi.PluginHookRegistrar
import com.bilab.plugin.api.spi.PluginResourceScope
import com.bilab.plugin.api.spi.PluginSession
import com.bilab.plugin.api.spi.ResolvedFieldRef
import com.bilab.plugin.api.spi.ResolvedMemberRef
import com.bilab.plugin.api.spi.WireExtension
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.lang.ref.WeakReference
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.Collections
import java.util.LinkedHashMap
import java.util.LinkedHashSet
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import java.util.zip.ZipFile
import java.util.zip.ZipInputStream

/**
 * Read-only settings access surface injected into [TierCPluginRuntime] for plugin-namespaced keys.
 */
internal interface PluginSettingsReader {
    fun getBoolean(key: String, defaultValue: Boolean): Boolean
    fun getInt(key: String, defaultValue: Int): Int
    fun getString(key: String, defaultValue: String): String

    companion object {
        val EMPTY: PluginSettingsReader = object : PluginSettingsReader {
            override fun getBoolean(key: String, defaultValue: Boolean): Boolean = defaultValue
            override fun getInt(key: String, defaultValue: Int): Int = defaultValue
            override fun getString(key: String, defaultValue: String): String = defaultValue
        }
    }
}

/**
 * Sanitized lifecycle diagnostic sink invoked on plugin activation, unload, or quarantine.
 */
internal fun interface PluginDiagnosticSink {
    fun record(
        pluginId: String,
        tier: PluginTier,
        status: PluginRuntimeStatus,
        quarantineReason: PluginQuarantineReason?,
        faultCount: Int,
        hookCount: Int
    )
}

/**
 * Host extension bridge connecting active Tier-C plugins to host pipelines and member resolution.
 */
internal interface TierCExtensionSink {
    fun registerContentFilter(pluginId: String, extension: ContentFilterExtension): AutoCloseable =
        AutoCloseable { }

    fun registerDanmakuBatchFilter(pluginId: String, filter: DanmakuBatchFilter): AutoCloseable =
        AutoCloseable { }

    val supportsWireExtensions: Boolean get() = false

    fun registerWireExtension(pluginId: String, extension: WireExtension): AutoCloseable =
        throw UnsupportedOperationException("Host wire dispatch is unavailable")

    fun registerAgentToolExtension(pluginId: String, extension: AgentToolExtension): AutoCloseable =
        AutoCloseable { }

    fun handlesContentFilterFor(pipeline: ContentFilterPipeline): Boolean = false

    fun resolveMember(
        pluginId: String,
        queryId: String,
        registrar: SandboxedPluginHookRegistrar
    ): HostResolvedMemberRef? = null

    fun resolveField(
        pluginId: String,
        queryId: String,
        registrar: SandboxedPluginHookRegistrar
    ): HostResolvedFieldRef? = null

    companion object {
        val NO_OP: TierCExtensionSink = object : TierCExtensionSink {}
    }
}

internal class TierCPluginResourceScope(
    val pluginId: String
) : PluginResourceScope {
    private class ScopedHandle(
        private val onClose: () -> Unit
    ) : AutoCloseable {
        private val closed = AtomicBoolean(false)

        override fun close() {
            if (!closed.compareAndSet(false, true)) return
            runCatching { onClose() }
        }
    }

    private val lock = Any()
    private val closed = AtomicBoolean(false)
    private val resources = LinkedHashSet<ScopedHandle>()
    private val trimCallbacks = LinkedHashMap<ScopedHandle, (Int) -> Unit>()

    private val registryLease: AutoCloseable =
        HostResourceRegistry.register("tier_c:$pluginId") { severity ->
            val level = when (severity) {
                HostTrimSeverity.HIDDEN -> PluginResourceScope.TRIM_HIDDEN
                HostTrimSeverity.MODERATE -> PluginResourceScope.TRIM_MODERATE
                HostTrimSeverity.CRITICAL -> PluginResourceScope.TRIM_CRITICAL
            }
            dispatchTrim(level)
        }

    val isClosed: Boolean
        get() = closed.get()

    override fun register(tag: String, resource: AutoCloseable): AutoCloseable {
        if (closed.get()) {
            runCatching { resource.close() }
            return AutoCloseable { }
        }
        lateinit var handle: ScopedHandle
        handle = ScopedHandle {
            synchronized(lock) { resources.remove(handle) }
            resource.close()
        }
        val accepted = synchronized(lock) {
            if (closed.get()) {
                false
            } else {
                resources.add(handle)
                true
            }
        }
        if (!accepted) {
            runCatching { resource.close() }
            return AutoCloseable { }
        }
        return handle
    }

    override fun registerTrimCallback(tag: String, onTrim: (severityLevel: Int) -> Unit): AutoCloseable {
        if (closed.get()) return AutoCloseable { }
        lateinit var handle: ScopedHandle
        handle = ScopedHandle {
            synchronized(lock) { trimCallbacks.remove(handle) }
        }
        val accepted = synchronized(lock) {
            if (closed.get()) {
                false
            } else {
                trimCallbacks[handle] = onTrim
                true
            }
        }
        if (!accepted) return AutoCloseable { }
        return handle
    }

    fun dispatchTrim(severityLevel: Int): Int {
        if (closed.get()) return 0
        val snapshot = synchronized(lock) { trimCallbacks.values.toList() }
        var count = 0
        for (callback in snapshot) {
            if (closed.get()) break
            runCatching { callback(severityLevel) }
            count++
        }
        return count
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        runCatching { registryLease.close() }
        val toClose = synchronized(lock) {
            trimCallbacks.clear()
            resources.toList().also { resources.clear() }
        }
        for (handle in toClose.asReversed()) {
            handle.close()
        }
    }
}

/**
 * Capability-gated and namespace-isolated [PluginHostContext] exposed to Tier-C plugins.
 */
internal class PluginHostContextImpl(
    val manifest: PluginManifest,
    override val appInfo: HostAppInfo,
    override val themeSnapshot: HostThemeSnapshot,
    override val resourceScope: PluginResourceScope,
    private val sandboxedHookRegistrar: SandboxedPluginHookRegistrar?,
    private val settingsReader: PluginSettingsReader,
    private val extensionSink: TierCExtensionSink,
    private val filterPipeline: ContentFilterPipeline?,
    private val agentTools: SandboxedPluginAgentTools,
    private val onPluginFault: (Throwable) -> Unit,
    private val logSink: (isError: Boolean, pluginId: String, tag: String, message: String) -> Unit,
    private val boundCapabilityClient: PluginCapabilityClient = PluginCapabilityClient.NO_OP
) : PluginHostContext {

    private val pluginId: String = manifest.id
    private val rejectedSettingsReads = AtomicInteger(0)

    override val hookRegistrar: PluginHookRegistrar?
        get() = if (isPermissionGranted(PluginPermission.L2_ADAPT_AND_HOOK)) sandboxedHookRegistrar else null

    override val capabilityClient: PluginCapabilityClient
        get() = boundCapabilityClient

    val rejectedSettingReadCount: Int
        get() = rejectedSettingsReads.get()

    fun resolveSettingsReadAllowed(key: String): Boolean =
        runCatching { PluginSettingKeySpace.requireIsolatedKey(pluginId, key) }.isSuccess

    override fun isPermissionGranted(permission: PluginPermission): Boolean =
        manifest.permissions.any { it.includes(permission) }

    override fun resolveMember(queryId: String): ResolvedMemberRef? {
        if (!isPermissionGranted(PluginPermission.L2_ADAPT_AND_HOOK)) return null
        val registrar = sandboxedHookRegistrar ?: return null
        return extensionSink.resolveMember(pluginId, queryId, registrar)
    }

    override fun resolveField(queryId: String): ResolvedFieldRef? {
        if (!isPermissionGranted(PluginPermission.L2_ADAPT_AND_HOOK)) return null
        val registrar = sandboxedHookRegistrar ?: return null
        return extensionSink.resolveField(pluginId, queryId, registrar)
    }

    override fun readSettingBool(key: String, defaultValue: Boolean): Boolean {
        if (!resolveSettingsReadAllowed(key)) {
            rejectedSettingsReads.incrementAndGet()
            return defaultValue
        }
        return settingsReader.getBoolean(PluginSettingKeySpace.requireIsolatedKey(pluginId, key), defaultValue)
    }

    override fun readSettingInt(key: String, defaultValue: Int): Int {
        if (!resolveSettingsReadAllowed(key)) {
            rejectedSettingsReads.incrementAndGet()
            return defaultValue
        }
        return settingsReader.getInt(PluginSettingKeySpace.requireIsolatedKey(pluginId, key), defaultValue)
    }

    override fun readSettingString(key: String, defaultValue: String): String {
        if (!resolveSettingsReadAllowed(key)) {
            rejectedSettingsReads.incrementAndGet()
            return defaultValue
        }
        return settingsReader.getString(PluginSettingKeySpace.requireIsolatedKey(pluginId, key), defaultValue)
    }

    override fun registerContentFilter(extension: ContentFilterExtension): AutoCloseable {
        requirePermission(PluginPermission.L1_CONTENT_FILTER, "registerContentFilter")
        val pipeline = filterPipeline
        val beforeCount = pipeline?.contentFilterCount() ?: 0
        val sinkHandle = extensionSink.registerContentFilter(pluginId, extension)
        val registeredBySink = pipeline != null && (
            extensionSink.handlesContentFilterFor(pipeline) ||
                pipeline.contentFilterCount() > beforeCount
            )
        val pipelineHandle = if (pipeline != null && !registeredBySink) {
            try {
                pipeline.registerContentFilter(pluginId, extension) { err ->
                    onPluginFault(err)
                }
            } catch (throwable: Throwable) {
                runCatching { sinkHandle.close() }
                throw throwable
            }
        } else {
            null
        }
        val combined = AutoCloseable {
            runCatching { sinkHandle.close() }
            runCatching { pipelineHandle?.close() }
        }
        return resourceScope.register("content_filter:$pluginId", combined)
    }

    override fun registerDanmakuBatchFilter(filter: DanmakuBatchFilter): AutoCloseable {
        requirePermission(PluginPermission.L1_CONTENT_FILTER, "registerDanmakuBatchFilter")
        val pipeline = filterPipeline
        val beforeCount = pipeline?.danmakuFilterCount() ?: 0
        val sinkHandle = extensionSink.registerDanmakuBatchFilter(pluginId, filter)
        val registeredBySink = pipeline != null && (
            extensionSink.handlesContentFilterFor(pipeline) ||
                pipeline.danmakuFilterCount() > beforeCount
            )
        val pipelineHandle = if (pipeline != null && !registeredBySink) {
            try {
                pipeline.registerDanmakuBatchFilter(pluginId, filter) { err ->
                    onPluginFault(err)
                }
            } catch (throwable: Throwable) {
                runCatching { sinkHandle.close() }
                throw throwable
            }
        } else {
            null
        }
        val combined = AutoCloseable {
            runCatching { sinkHandle.close() }
            runCatching { pipelineHandle?.close() }
        }
        return resourceScope.register("danmaku_filter:$pluginId", combined)
    }

    override fun registerWireExtension(extension: WireExtension): AutoCloseable {
        requirePermission(PluginPermission.L2_ADAPT_AND_HOOK, "registerWireExtension")
        val handle = extensionSink.registerWireExtension(pluginId, extension)
        return resourceScope.register("wire_extension:$pluginId", handle)
    }

    override fun registerAgentToolExtension(extension: AgentToolExtension): AutoCloseable {
        requirePermission(PluginPermission.L1_CONTENT_FILTER, "registerAgentToolExtension")
        val registryHandle = agentTools.register(pluginId, extension)
        val sinkHandle = try {
            extensionSink.registerAgentToolExtension(pluginId, extension)
        } catch (throwable: Throwable) {
            runCatching { registryHandle.close() }
            throw throwable
        }
        val combined = AutoCloseable {
            runCatching { sinkHandle.close() }
            runCatching { registryHandle.close() }
        }
        return resourceScope.register("agent_tool:$pluginId", combined)
    }

    override fun logInfo(tag: String, message: String) {
        runCatching { logSink(false, pluginId, tag, message) }
    }

    override fun logError(tag: String, message: String) {
        runCatching { logSink(true, pluginId, tag, message) }
    }

    private fun requirePermission(required: PluginPermission, action: String) {
        if (!isPermissionGranted(required)) {
            throw SecurityException(
                "Plugin '$pluginId' lacks permission ${required.name} for $action"
            )
        }
    }
}

/**
 * Active handle for a loaded Tier-C signed-code plugin.
 *
 * Keeps only [WeakReference] links to ClassLoaders so unloading allows full GC reclamation
 * even if callers retain a reference to [LoadedTierCPlugin].
 */
internal class LoadedTierCPlugin internal constructor(
    val pluginId: String,
    val manifest: PluginManifest,
    val hostContext: PluginHostContextImpl,
    val hookRegistrar: SandboxedPluginHookRegistrar?,
    val resourceScope: TierCPluginResourceScope,
    pluginClassLoader: ClassLoader,
    bridgeClassLoader: PluginApiBridgeClassLoader,
    private val onClose: () -> Unit
) : AutoCloseable {
    private val classLoaderRef = WeakReference(pluginClassLoader)
    private val bridgeClassLoaderRef = WeakReference(bridgeClassLoader)
    private val active = AtomicBoolean(true)

    val classLoader: ClassLoader?
        get() = classLoaderRef.get()

    val bridgeClassLoader: PluginApiBridgeClassLoader?
        get() = bridgeClassLoaderRef.get()

    val isActive: Boolean
        get() = active.get() && !resourceScope.isClosed

    val activeHookCount: Int
        get() = hookRegistrar?.activeHookCount ?: 0

    val rejectedSettingReadCount: Int
        get() = hostContext.rejectedSettingReadCount

    internal fun markInactive() {
        active.set(false)
    }

    override fun close() {
        if (!active.compareAndSet(true, false)) return
        runCatching { onClose() }
    }
}

/**
 * Lifecycle manager for Tier-C [PluginTier.SIGNED_CODE] plugins.
 *
 * Coordinates [PluginBootLedger] crash-loop detection, [PluginApiBridgeClassLoader] isolation,
 * [SandboxedPluginHookRegistrar] identity/error isolation, [PluginFaultCircuitBreaker] tripping,
 * [SandboxedPluginAgentToolRegistry], and [HostResourceRegistry] lease cleanup.
 */
internal class TierCPluginRuntime @JvmOverloads constructor(
    val bootLedger: PluginBootLedger = PluginBootLedger(),
    val circuitBreaker: PluginFaultCircuitBreaker = PluginFaultCircuitBreaker(),
    private val filterPipeline: ContentFilterPipeline? = null,
    private val settingsStore: PluginSettingsStore? = null,
    val agentTools: SandboxedPluginAgentTools = SandboxedPluginAgentTools(),
    private val defaultExtensionSink: TierCExtensionSink = TierCExtensionSink.NO_OP,
    private val hostPackagePrefix: String? = null,
    private val classLoaderFactory: (
        manifest: PluginManifest,
        packageBytes: ByteArray,
        bridgeParent: PluginApiBridgeClassLoader
    ) -> ClassLoader = DEFAULT_CLASS_LOADER_FACTORY,
    private val logSink: (isError: Boolean, pluginId: String, tag: String, message: String) -> Unit =
        ::defaultLogSink,
    private val nativeLibRootDir: File? = null,
    private val securityGateway: PluginSecurityGateway? = null,
    private val revocationCoordinator: RuntimeRevocationCoordinator? = null,
    private val sharedHookDispatcher: SharedHookDispatcher? = null,
    private val suppressionRegistry: FeatureSuppressionRegistry? = null,
    private val hostPointSnapshots: AtomicReference<HostPointSnapshot> = AtomicReference(HostPointSnapshot())
) {
    private class ActiveRecord(
        val pluginId: String,
        val manifest: PluginManifest,
        var plugin: BilPlugin?,
        var session: PluginSession?,
        var pluginClassLoader: ClassLoader?,
        var bridgeClassLoader: PluginApiBridgeClassLoader?,
        var hookRegistrar: SandboxedPluginHookRegistrar?,
        val resourceScope: TierCPluginResourceScope,
        var diagnosticsSink: PluginDiagnosticSink?,
        var breakerListenerHandle: AutoCloseable?,
        val handle: LoadedTierCPlugin,
        val packageSha256: String? = null,
        val verifiedSignerSha256: String? = null,
        val sessionGeneration: Long = 0L,
        val hasNativeLibs: Boolean = false
    ) {
        val unloaded = AtomicBoolean(false)

        fun clearStrongRefs() {
            plugin = null
            session = null
            pluginClassLoader = null
            bridgeClassLoader = null
            hookRegistrar = null
            diagnosticsSink = null
            breakerListenerHandle = null
        }
    }

    private val lifecycleLock = Any()
    private val activeRecords = ConcurrentHashMap<String, ActiveRecord>()
    private val fallbackQuarantines = ConcurrentHashMap<String, PluginQuarantineReason>()

    fun activate(
        bundle: VerifiedBilpBundle,
        packageBytes: ByteArray,
        hostAppInfo: HostAppInfo,
        themeSnapshot: HostThemeSnapshot,
        hostClassLoader: ClassLoader?,
        hookBridge: PluginHookBridge = PluginHookBridge.NO_OP,
        settingsReader: PluginSettingsReader? = null,
        diagnosticsSink: PluginDiagnosticSink? = null,
        extensionSink: TierCExtensionSink = defaultExtensionSink,
        moduleVersionCode: Long? = null,
        quarantineResetEpoch: Long = 0L
    ): LoadedTierCPlugin? = activateManifest(
        manifest = bundle.manifest,
        packageBytes = packageBytes,
        packageFile = null,
        hasLazyV2Payloads = bundle.formatVersion == 2 && bundle.payloadIndex != null,
        payloadIndex = bundle.payloadIndex,
        hostAppInfo = hostAppInfo,
        themeSnapshot = themeSnapshot,
        hostClassLoader = hostClassLoader,
        hookBridge = hookBridge,
        settingsReader = settingsReader,
        diagnosticsSink = diagnosticsSink,
        extensionSink = extensionSink,
        hasNativeLibs = bundle.verifiedNativeLibs.isNotEmpty() ||
            bundle.payloadIndex?.hasNativeEntries() == true,
        packageSha256 = bundle.packageSha256.takeIf { it.isNotBlank() },
        verifiedSignerSha256 = bundle.verifiedPublicKeySha256,
        trustOrigin = bundle.trustOrigin,
        moduleVersionCode = moduleVersionCode,
        minModuleVersionCode = bundle.minModuleVersionCode,
        quarantineResetEpoch = quarantineResetEpoch
    )

    fun activate(
        bundle: VerifiedBilpBundle,
        packageFile: File,
        hostAppInfo: HostAppInfo,
        themeSnapshot: HostThemeSnapshot,
        hostClassLoader: ClassLoader?,
        hookBridge: PluginHookBridge = PluginHookBridge.NO_OP,
        settingsReader: PluginSettingsReader? = null,
        diagnosticsSink: PluginDiagnosticSink? = null,
        extensionSink: TierCExtensionSink = defaultExtensionSink,
        moduleVersionCode: Long? = null,
        quarantineResetEpoch: Long = 0L
    ): LoadedTierCPlugin? = activateManifest(
        manifest = bundle.manifest,
        packageBytes = ByteArray(0),
        packageFile = packageFile,
        hasLazyV2Payloads = bundle.formatVersion == 2 && bundle.payloadIndex != null,
        payloadIndex = bundle.payloadIndex,
        hostAppInfo = hostAppInfo,
        themeSnapshot = themeSnapshot,
        hostClassLoader = hostClassLoader,
        hookBridge = hookBridge,
        settingsReader = settingsReader,
        diagnosticsSink = diagnosticsSink,
        extensionSink = extensionSink,
        hasNativeLibs = bundle.verifiedNativeLibs.isNotEmpty() ||
            bundle.payloadIndex?.hasNativeEntries() == true,
        packageSha256 = bundle.packageSha256.takeIf { it.isNotBlank() },
        verifiedSignerSha256 = bundle.verifiedPublicKeySha256,
        trustOrigin = bundle.trustOrigin,
        moduleVersionCode = moduleVersionCode,
        minModuleVersionCode = bundle.minModuleVersionCode,
        quarantineResetEpoch = quarantineResetEpoch
    )

    fun activateManifest(
        manifest: PluginManifest,
        packageBytes: ByteArray = ByteArray(0),
        packageFile: File? = null,
        hasLazyV2Payloads: Boolean = false,
        payloadIndex: BilpPayloadIndex? = null,
        hostAppInfo: HostAppInfo = DEFAULT_HOST_APP_INFO,
        themeSnapshot: HostThemeSnapshot = DEFAULT_THEME_SNAPSHOT,
        hostClassLoader: ClassLoader? = TierCPluginRuntime::class.java.classLoader,
        hookBridge: PluginHookBridge = PluginHookBridge.NO_OP,
        settingsReader: PluginSettingsReader? = null,
        diagnosticsSink: PluginDiagnosticSink? = null,
        extensionSink: TierCExtensionSink = defaultExtensionSink,
        hasNativeLibs: Boolean = false,
        packageSha256: String? = null,
        verifiedSignerSha256: String? = null,
        trustOrigin: PluginTrustOrigin = PluginTrustOrigin.OFFICIAL_SIGNED,
        moduleVersionCode: Long? = null,
        minModuleVersionCode: Long = 0L,
        quarantineResetEpoch: Long = 0L
    ): LoadedTierCPlugin? {
        val pluginId = manifest.id
        if (manifest.tier != PluginTier.SIGNED_CODE || manifest.validate().isNotEmpty()) {
            reportDiagnostic(
                diagnosticsSink,
                pluginId,
                manifest.tier,
                PluginRuntimeStatus.QUARANTINED,
                PluginQuarantineReason.INVALID_PACKAGE,
                faultCount = 0,
                hookCount = 0
            )
            return null
        }
        if (!PluginApiVersion.isCompatible(manifest.minApiLevel, manifest.maxApiLevel)) {
            reportDiagnostic(
                diagnosticsSink,
                pluginId,
                manifest.tier,
                PluginRuntimeStatus.QUARANTINED,
                PluginQuarantineReason.API_LEVEL_INCOMPATIBLE,
                faultCount = 0,
                hookCount = 0
            )
            return null
        }
        if (!manifest.isCompatibleWith(hostAppInfo.versionCode, PluginApiVersion.CURRENT_API_LEVEL)) {
            reportDiagnostic(
                diagnosticsSink,
                pluginId,
                manifest.tier,
                PluginRuntimeStatus.QUARANTINED,
                PluginQuarantineReason.HOST_VERSION_INCOMPATIBLE,
                faultCount = 0,
                hookCount = 0
            )
            return null
        }
        if (moduleVersionCode != null && minModuleVersionCode > 0L && moduleVersionCode < minModuleVersionCode) {
            reportDiagnostic(
                diagnosticsSink,
                pluginId,
                manifest.tier,
                PluginRuntimeStatus.QUARANTINED,
                PluginQuarantineReason.API_LEVEL_INCOMPATIBLE,
                faultCount = 0,
                hookCount = 0
            )
            return null
        }
        if (HostCapabilityCatalog.unsupportedMandatoryRequirements(manifest.requires).isNotEmpty()) {
            reportDiagnostic(
                diagnosticsSink,
                pluginId,
                manifest.tier,
                PluginRuntimeStatus.QUARANTINED,
                PluginQuarantineReason.API_LEVEL_INCOMPATIBLE,
                faultCount = 0,
                hookCount = 0
            )
            return null
        }
        if (hasNativeLibs && manifest.permissions.none { it.includes(PluginPermission.L3_NATIVE_OR_PRIVILEGED) }) {
            reportDiagnostic(
                diagnosticsSink,
                pluginId,
                manifest.tier,
                PluginRuntimeStatus.QUARANTINED,
                PluginQuarantineReason.PERMISSION_DENIED,
                faultCount = 0,
                hookCount = 0
            )
            return null
        }

        val entryClassName = manifest.entryClass?.trim().orEmpty()
        if (entryClassName.isEmpty()) {
            reportDiagnostic(
                diagnosticsSink,
                pluginId,
                manifest.tier,
                PluginRuntimeStatus.QUARANTINED,
                PluginQuarantineReason.INVALID_PACKAGE,
                faultCount = 0,
                hookCount = 0
            )
            return null
        }

        if (circuitBreaker.isTripped(pluginId)) {
            safeQuarantine(pluginId, PluginQuarantineReason.CALLBACK_FAULT_STORM)
            reportDiagnostic(
                diagnosticsSink,
                pluginId,
                manifest.tier,
                PluginRuntimeStatus.QUARANTINED,
                PluginQuarantineReason.CALLBACK_FAULT_STORM,
                faultCount = circuitBreaker.faultCount(pluginId),
                hookCount = 0
            )
            return null
        }

        if (safeIsQuarantined(pluginId, manifest.versionCode, packageSha256, moduleVersionCode, quarantineResetEpoch)) {
            reportDiagnostic(
                diagnosticsSink,
                pluginId,
                manifest.tier,
                PluginRuntimeStatus.QUARANTINED,
                safeQuarantineReason(pluginId),
                faultCount = circuitBreaker.faultCount(pluginId),
                hookCount = 0
            )
            return null
        }

        if (activeRecords.containsKey(pluginId)) {
            unload(pluginId)
        }

        if (!safeRecordAttempt(pluginId, manifest.versionCode, packageSha256, moduleVersionCode, quarantineResetEpoch)) {
            reportDiagnostic(
                diagnosticsSink,
                pluginId,
                manifest.tier,
                PluginRuntimeStatus.QUARANTINED,
                safeQuarantineReason(pluginId) ?: PluginQuarantineReason.BOOT_CRASH_LOOP,
                faultCount = circuitBreaker.faultCount(pluginId),
                hookCount = 0
            )
            return null
        }

        val sessionGeneration = if (revocationCoordinator != null) {
            revocationCoordinator.beginActivation(
                pluginId = pluginId,
                versionCode = manifest.versionCode,
                packageSha256 = packageSha256,
                signerSha256 = verifiedSignerSha256
            ) ?: run {
                safeQuarantine(pluginId, PluginQuarantineReason.PERMISSION_DENIED)
                reportDiagnostic(
                    diagnosticsSink,
                    pluginId,
                    manifest.tier,
                    PluginRuntimeStatus.QUARANTINED,
                    PluginQuarantineReason.PERMISSION_DENIED,
                    faultCount = circuitBreaker.faultCount(pluginId),
                    hookCount = 0
                )
                return null
            }
        } else {
            1L.also { gen ->
                securityGateway?.registerActiveGeneration(pluginId, gen)
            }
        }
        val sessionSecurityGate: () -> Boolean = {
            (revocationCoordinator == null || revocationCoordinator.isActivationStillValid(
                pluginId = pluginId,
                versionCode = manifest.versionCode,
                packageSha256 = packageSha256,
                signerSha256 = verifiedSignerSha256,
                sessionGeneration = sessionGeneration
            )) && (securityGateway == null || securityGateway.checkSessionActive(
                pluginId = pluginId,
                packageSha256 = packageSha256.orEmpty(),
                verifiedSignerSha256 = verifiedSignerSha256,
                sessionGeneration = sessionGeneration
            ))
        }

        val moduleApiParent = TierCPluginRuntime::class.java.classLoader
            ?: ClassLoader.getSystemClassLoader()
        val bridgeParent = PluginApiBridgeClassLoader(
            moduleApiParent = moduleApiParent,
            hostClassLoader = hostClassLoader,
            hostPackagePrefix = hostPackagePrefix
        )
        val resourceScope = TierCPluginResourceScope(pluginId)
        val hookAllowed = manifest.permissions.any { it.includes(PluginPermission.L2_ADAPT_AND_HOOK) }
        val hookRegistrar = if (hookAllowed) {
            SandboxedPluginHookRegistrar(
                pluginId = pluginId,
                hookBridge = hookBridge,
                circuitBreaker = circuitBreaker,
                onTrip = {
                    handleCircuitBreakerTrip(pluginId)
                },
                securityGate = sessionSecurityGate
            )
        } else {
            null
        }
        val effectiveSettingsReader = settingsReader ?: settingsStore?.let { store ->
            object : PluginSettingsReader {
                override fun getBoolean(key: String, defaultValue: Boolean): Boolean =
                    store.getBoolean(pluginId, key, defaultValue)

                override fun getInt(key: String, defaultValue: Int): Int =
                    store.getInt(pluginId, key, defaultValue)

                override fun getString(key: String, defaultValue: String): String =
                    store.getString(pluginId, key, defaultValue)
            }
        } ?: PluginSettingsReader.EMPTY

        var pluginClassLoader: ClassLoader? = null
        var pluginInstance: BilPlugin? = null
        var session: PluginSession? = null
        var breakerListener: AutoCloseable? = null

        return try {
            val effectiveNativeRootDir = resolveEffectiveNativeRootDir()
            val preExtractedDexBuffers = if (
                !hasLazyV2Payloads &&
                effectiveNativeRootDir != null &&
                classLoaderFactory === DEFAULT_CLASS_LOADER_FACTORY &&
                (hasNativeLibs || manifest.permissions.any { it.includes(PluginPermission.L3_NATIVE_OR_PRIVILEGED) })
            ) {
                if (packageFile != null) {
                    require(SecurePayloadStore.isSafeRegularFile(packageFile)) {
                        "Unavailable package file for Tier-C plugin '${manifest.id}'"
                    }
                    extractDexBuffersFromFile(packageFile)
                } else if (packageBytes.isNotEmpty()) {
                    extractDexBuffers(packageBytes)
                } else {
                    null
                }
            } else {
                null
            }
            val resolveSharedGroup: (List<Pair<String, String>>) -> EligibleSharedRuntimeGroup? = { libs ->
                if (effectiveNativeRootDir != null &&
                    preExtractedDexBuffers != null &&
                    verifiedSignerSha256 != null
                ) {
                    val matchedFamily = SharedRuntimeFamilyRegistry.matchingFamilies(libs.map { it.first }).firstOrNull()
                    val supportsProtocol = matchedFamily != null &&
                        DexStringInspector.containsString(preExtractedDexBuffers, matchedFamily.compatMarkerToken)
                    SharedPluginRuntimeRegistry.computeEligibleGroup(
                        storeRoot = effectiveNativeRootDir,
                        abi = hostAppInfo.abi,
                        trustOrigin = trustOrigin,
                        verifiedSignerSha256 = verifiedSignerSha256,
                        nativeLibs = libs,
                        supportsSharedProtocol = supportsProtocol
                    )
                } else {
                    null
                }
            }
            val extractedV1 = if (hasLazyV2Payloads || effectiveNativeRootDir == null) {
                null
            } else if (packageFile != null) {
                extractVerifiedNativeLibrariesInternal(
                    manifest = manifest,
                    openZipStream = { ZipInputStream(packageFile.inputStream().buffered()) },
                    nativeRootDir = effectiveNativeRootDir,
                    preferredAbi = hostAppInfo.abi,
                    resolveSharedGroup = resolveSharedGroup
                )
            } else {
                extractVerifiedNativeLibrariesInternal(
                    manifest = manifest,
                    openZipStream = { ZipInputStream(ByteArrayInputStream(packageBytes)) },
                    nativeRootDir = effectiveNativeRootDir,
                    preferredAbi = hostAppInfo.abi,
                    resolveSharedGroup = resolveSharedGroup
                )
            }
            val nativeSearchPath = extractedV1?.canonicalSearchPath
            val pluginNativeReadyCapabilities = resolveNativeReadyCapabilities(
                manifest = manifest,
                payloadIndex = payloadIndex,
                abi = hostAppInfo.abi.takeIf { it.isNotBlank() },
                hasExtractedV1NativeLibs = nativeSearchPath != null
            )
            val boundCapabilityClient = buildPluginCapabilityClient(
                manifest = manifest,
                hostAppInfo = hostAppInfo,
                packageSha256 = packageSha256.orEmpty(),
                sessionGeneration = sessionGeneration,
                resourceScope = resourceScope,
                supportsWireExtensions = extensionSink.supportsWireExtensions,
                pluginNativeReadyCapabilities = pluginNativeReadyCapabilities,
                hookRegistrar = hookRegistrar,
                sessionSecurityGate = sessionSecurityGate
            )
            val hostContext = PluginHostContextImpl(
                manifest = manifest,
                appInfo = hostAppInfo,
                themeSnapshot = themeSnapshot,
                resourceScope = resourceScope,
                sandboxedHookRegistrar = hookRegistrar,
                settingsReader = effectiveSettingsReader,
                extensionSink = extensionSink,
                filterPipeline = filterPipeline,
                agentTools = agentTools,
                onPluginFault = {
                    if (circuitBreaker.recordFault(pluginId)) {
                        handleCircuitBreakerTrip(pluginId)
                    }
                },
                logSink = logSink,
                boundCapabilityClient = boundCapabilityClient
            )
            val dexStagingRoot = effectiveNativeRootDir?.let { File(it.parentFile ?: it, "bilab_plugin_dex") }
            val loader = if (classLoaderFactory === DEFAULT_CLASS_LOADER_FACTORY) {
                val dexBuffers = preExtractedDexBuffers ?: if (packageFile != null) {
                    require(SecurePayloadStore.isSafeRegularFile(packageFile)) {
                        "Unavailable package file for Tier-C plugin '${manifest.id}'"
                    }
                    extractDexBuffersFromFile(packageFile)
                } else {
                    require(packageBytes.isNotEmpty()) {
                        "Empty package bytes for Tier-C plugin '${manifest.id}'"
                    }
                    extractDexBuffers(packageBytes)
                }
                require(dexBuffers.isNotEmpty()) {
                    "No classes*.dex entries found in Tier-C plugin '${manifest.id}'"
                }
                val eligibleGroup = extractedV1?.eligibleGroup
                val sharedBundleDir = if (
                    eligibleGroup != null &&
                    !extractedV1.materializeResult.usedIsolatedFallback
                ) {
                    extractedV1.materializeResult.searchDirs.firstOrNull { dir ->
                        eligibleGroup.requiredLibraryNames.all { lib -> File(dir, lib).isFile }
                    }
                } else {
                    null
                }
                if (eligibleGroup != null && sharedBundleDir != null) {
                    val sharedParent = SharedPluginRuntimeRegistry.getOrCreateSharedParent(
                        eligibleGroup = eligibleGroup,
                        nativeBundleDir = sharedBundleDir,
                        moduleApiParent = moduleApiParent,
                        hostClassLoader = hostClassLoader,
                        hostPackagePrefix = hostPackagePrefix,
                        dexStagingRoot = dexStagingRoot ?: sharedBundleDir.parentFile,
                        enforcePosixPermissions = true
                    ) { delegateBridge, bundleDir ->
                        PluginClassLoaderFactory.createClassLoader(
                            pluginId = "shared.${eligibleGroup.family.familyId}",
                            versionCode = 1,
                            packageSha256 = eligibleGroup.familyNativeDigest,
                            dexBuffers = dexBuffers,
                            parent = delegateBridge,
                            librarySearchPath = bundleDir.canonicalPath,
                            dexStagingRoot = dexStagingRoot ?: bundleDir.parentFile
                        )
                    }
                    val sharedPath = runCatching { sharedBundleDir.canonicalPath }.getOrElse { sharedBundleDir.absolutePath }
                    val remainingDirs = extractedV1.materializeResult.searchDirs.filterNot { dir ->
                        runCatching { dir.canonicalPath }.getOrElse { dir.absolutePath } == sharedPath
                    }
                    PluginClassLoaderFactory.createClassLoader(
                        pluginId = manifest.id,
                        versionCode = manifest.versionCode,
                        packageSha256 = packageSha256.orEmpty(),
                        dexBuffers = dexBuffers,
                        parent = sharedParent,
                        librarySearchPath = SharedNativeLibraryStore.canonicalSearchPath(remainingDirs),
                        dexStagingRoot = dexStagingRoot
                    )
                } else {
                    PluginClassLoaderFactory.createClassLoader(
                        pluginId = manifest.id,
                        versionCode = manifest.versionCode,
                        packageSha256 = packageSha256.orEmpty(),
                        dexBuffers = dexBuffers,
                        parent = bridgeParent,
                        librarySearchPath = nativeSearchPath,
                        dexStagingRoot = dexStagingRoot
                    )
                }
            } else {
                classLoaderFactory(manifest, packageBytes, bridgeParent)
            }
            require(
                loader !== hostClassLoader &&
                    loader !== TierCPluginRuntime::class.java.classLoader
            ) {
                "Tier-C plugin loader must be isolated from host ClassLoader"
            }
            pluginClassLoader = loader
            val entryCls = loader.loadClass(entryClassName)
            val ctor = entryCls.getDeclaredConstructor()
            ctor.isAccessible = true
            val instance = ctor.newInstance() as? BilPlugin
                ?: throw IllegalStateException("Entry class '$entryClassName' does not implement BilPlugin")
            require(instance.manifest.id == pluginId) {
                "Loaded plugin manifest id '${instance.manifest.id}' does not match '$pluginId'"
            }
            pluginInstance = instance
            val loadedSession = instance.onLoad(hostContext)
            require(loadedSession.pluginId == pluginId) {
                "PluginSession id '${loadedSession.pluginId}' does not match '$pluginId'"
            }
            session = loadedSession

            // 激活竞态收口：onLoad 期间或插入 activeRecords 前若发生热撤销，立刻回收宿主资源并拒收会话。
            if (!sessionSecurityGate()) {
                securityGateway?.invalidateGeneration(pluginId, sessionGeneration)
                runCatching { hookRegistrar?.close() }
                runCatching { sharedHookDispatcher?.unsubscribeOwner(pluginId) }
                runCatching { resourceScope.close() }
                runCatching { agentTools.unregisterPlugin(pluginId) }
                runCatching { filterPipeline?.unregisterPlugin(pluginId) }
                runCatching { suppressionRegistry?.releaseAllForPlugin(pluginId) }
                runCatching { loadedSession.close() }
                safeQuarantine(pluginId, PluginQuarantineReason.PERMISSION_DENIED)
                reportDiagnostic(
                    diagnosticsSink,
                    pluginId,
                    manifest.tier,
                    PluginRuntimeStatus.QUARANTINED,
                    PluginQuarantineReason.PERMISSION_DENIED,
                    faultCount = circuitBreaker.faultCount(pluginId),
                    hookCount = 0
                )
                return null
            }

            val loadedHandle = LoadedTierCPlugin(
                pluginId = pluginId,
                manifest = manifest,
                hostContext = hostContext,
                hookRegistrar = hookRegistrar,
                resourceScope = resourceScope,
                pluginClassLoader = loader,
                bridgeClassLoader = bridgeParent,
                onClose = { unload(pluginId) }
            )

            breakerListener = circuitBreaker.addOnTripListener { trippedPluginId ->
                if (trippedPluginId == pluginId) {
                    handleCircuitBreakerTrip(pluginId)
                }
            }

            val record = ActiveRecord(
                pluginId = pluginId,
                manifest = manifest,
                plugin = instance,
                session = loadedSession,
                pluginClassLoader = loader,
                bridgeClassLoader = bridgeParent,
                hookRegistrar = hookRegistrar,
                resourceScope = resourceScope,
                diagnosticsSink = diagnosticsSink,
                breakerListenerHandle = breakerListener,
                handle = loadedHandle,
                packageSha256 = packageSha256,
                verifiedSignerSha256 = verifiedSignerSha256,
                sessionGeneration = sessionGeneration,
                hasNativeLibs = hasNativeLibs
            )
            val committedIntoActive = synchronized(lifecycleLock) {
                if (!sessionSecurityGate()) {
                    false
                } else {
                    activeRecords[pluginId] = record
                    true
                }
            }
            if (!committedIntoActive) {
                securityGateway?.invalidateGeneration(pluginId, sessionGeneration)
                loadedHandle.markInactive()
                runCatching { breakerListener.close() }
                runCatching { hookRegistrar?.close() }
                runCatching { sharedHookDispatcher?.unsubscribeOwner(pluginId) }
                runCatching { resourceScope.close() }
                runCatching { agentTools.unregisterPlugin(pluginId) }
                runCatching { filterPipeline?.unregisterPlugin(pluginId) }
                runCatching { suppressionRegistry?.releaseAllForPlugin(pluginId) }
                runCatching { loadedSession.close() }
                safeQuarantine(pluginId, PluginQuarantineReason.PERMISSION_DENIED)
                reportDiagnostic(
                    diagnosticsSink,
                    pluginId,
                    manifest.tier,
                    PluginRuntimeStatus.QUARANTINED,
                    PluginQuarantineReason.PERMISSION_DENIED,
                    faultCount = circuitBreaker.faultCount(pluginId),
                    hookCount = 0
                )
                return null
            }

            if (extractedV1 != null && effectiveNativeRootDir != null) {
                val store = SharedNativeLibraryStore(effectiveNativeRootDir)
                for ((soName, _, sha256) in extractedV1.nativeSpecs) {
                    store.markNativeLoaded(
                        pluginId = pluginId,
                        capabilityId = null,
                        abi = hostAppInfo.abi,
                        soName = soName,
                        sha256 = sha256,
                        sharedRuntimeGroupKey = extractedV1.eligibleGroup?.groupKey
                    )
                }
            }

            safeMarkSucceeded(pluginId, manifest.versionCode, packageSha256, moduleVersionCode, quarantineResetEpoch)

            if (circuitBreaker.isTripped(pluginId)) {
                handleCircuitBreakerTrip(pluginId)
                return null
            }

            reportDiagnostic(
                diagnosticsSink,
                pluginId,
                manifest.tier,
                PluginRuntimeStatus.ACTIVE,
                quarantineReason = null,
                faultCount = circuitBreaker.faultCount(pluginId),
                hookCount = hookRegistrar?.activeHookCount ?: 0
            )
            loadedHandle
        } catch (throwable: Throwable) {
            securityGateway?.invalidateGeneration(pluginId, sessionGeneration)
            runCatching { breakerListener?.close() }
            if (session != null) {
                val failedSession = session
                val failedPlugin = pluginInstance
                runUnloadWithGuard {
                    runCatching { failedPlugin?.onUnload(failedSession) }
                    runCatching { failedSession.close() }
                }
            }
            runCatching { hookRegistrar?.close() }
            runCatching { sharedHookDispatcher?.unsubscribeOwner(pluginId) }
            runCatching { resourceScope.close() }
            runCatching { agentTools.unregisterPlugin(pluginId) }
            runCatching { filterPipeline?.unregisterPlugin(pluginId) }
            runCatching { suppressionRegistry?.releaseAllForPlugin(pluginId) }
            pluginClassLoader = null
            pluginInstance = null
            session = null

            safeMarkFailed(pluginId, manifest.versionCode, packageSha256, moduleVersionCode, quarantineResetEpoch)
            val quarantine = safeQuarantineReason(pluginId)
            val status = if (quarantine != null) PluginRuntimeStatus.QUARANTINED else PluginRuntimeStatus.UNLOADED
            reportDiagnostic(
                diagnosticsSink,
                pluginId,
                manifest.tier,
                status,
                quarantineReason = quarantine,
                faultCount = circuitBreaker.faultCount(pluginId),
                hookCount = 0
            )
            runCatching {
                logSink(true, pluginId, "TierCPluginRuntime", "Activation failed: ${formatThrowableSummary(throwable)}")
            }
            null
        }
    }

    fun unload(pluginId: String, quarantineReason: PluginQuarantineReason? = null): Boolean {
        val record = synchronized(lifecycleLock) {
            activeRecords.remove(pluginId)
        } ?: return false
        if (!record.unloaded.compareAndSet(false, true)) return false

        val sink = record.diagnosticsSink
        val tier = record.manifest.tier
        val faults = circuitBreaker.faultCount(pluginId)

        // 先撤销代次并关闭所有宿主托管入口，再尝试调用插件 onUnload（永不依赖 onUnload 才能清理宿主）。
        securityGateway?.invalidateGeneration(pluginId, record.sessionGeneration)
        closeHostResourcesForRecord(record)
        val activeSession = record.session
        val activePlugin = record.plugin
        if (activeSession != null) {
            runUnloadWithGuard {
                runCatching { activePlugin?.onUnload(activeSession) }
                runCatching { activeSession.close() }
            }
        }
        record.clearStrongRefs()

        val status = if (quarantineReason != null) PluginRuntimeStatus.QUARANTINED else PluginRuntimeStatus.UNLOADED
        reportDiagnostic(
            sink,
            pluginId,
            tier,
            status,
            quarantineReason = quarantineReason,
            faultCount = faults,
            hookCount = 0
        )
        return true
    }

    fun revokeActivePlugin(
        pluginId: String,
        quarantineReason: PluginQuarantineReason = PluginQuarantineReason.PERMISSION_DENIED,
        evidenceCode: PluginMaliciousEvidenceCode? = null
    ): RevocationReceipt? {
        val record = synchronized(lifecycleLock) {
            activeRecords.remove(pluginId)
        }
        val coordinator = revocationCoordinator
        val closedHooks = record?.hookRegistrar?.activeHookCount ?: 0
        safeQuarantine(pluginId, quarantineReason)

        if (coordinator == null) {
            if (record != null && record.unloaded.compareAndSet(false, true)) {
                securityGateway?.invalidateGeneration(pluginId, record.sessionGeneration)
                closeHostResourcesForRecord(record)
                val activeSession = record.session
                val activePlugin = record.plugin
                val timedOut = if (activeSession != null) {
                    !runUnloadWithGuard {
                        activePlugin?.onUnload(activeSession)
                        activeSession.close()
                    }
                } else {
                    false
                }
                val sink = record.diagnosticsSink
                record.clearStrongRefs()
                reportDiagnostic(
                    sink,
                    pluginId,
                    record.manifest.tier,
                    PluginRuntimeStatus.QUARANTINED,
                    quarantineReason,
                    faultCount = circuitBreaker.faultCount(pluginId),
                    hookCount = 0
                )
                val restartReq = record.hasNativeLibs || timedOut
                return RevocationReceipt(
                    pluginId = pluginId,
                    signerSha256 = null,
                    revision = 0L,
                    status = if (restartReq) RevocationConfirmStatus.RESTART_REQUIRED else RevocationConfirmStatus.HOT_BLOCKED_CONFIRMED,
                    closedHookCount = closedHooks,
                    unloadTimedOutOrFailed = timedOut,
                    requiresRestart = restartReq
                )
            }
            releaseHostResourcesByPluginId(pluginId)
            return null
        }

        val unloadAction: (() -> Unit)? = if (record != null && record.unloaded.compareAndSet(false, true)) {
            val activeSession = record.session
            val activePlugin = record.plugin
            if (activeSession != null) {
                {
                    activePlugin?.onUnload(activeSession)
                    activeSession.close()
                }
            } else {
                null
            }
        } else {
            null
        }
        val receipt = coordinator.revokePluginNow(
            pluginId = pluginId,
            packageSha256 = record?.packageSha256,
            hasNativeLibs = record?.hasNativeLibs ?: false,
            closedHookCount = closedHooks,
            onHostTeardown = {
                if (record != null) {
                    closeHostResourcesForRecord(record)
                } else {
                    releaseHostResourcesByPluginId(pluginId)
                }
            },
            onPluginUnload = unloadAction
        )
        if (record != null) {
            val sink = record.diagnosticsSink
            record.clearStrongRefs()
            reportDiagnostic(
                sink,
                pluginId,
                record.manifest.tier,
                PluginRuntimeStatus.QUARANTINED,
                quarantineReason = quarantineReason,
                faultCount = circuitBreaker.faultCount(pluginId),
                hookCount = 0
            )
        }
        return receipt
    }

    private fun closeHostResourcesForRecord(record: ActiveRecord) {
        record.handle.markInactive()
        runCatching { record.breakerListenerHandle?.close() }
        runCatching { record.hookRegistrar?.close() }
        runCatching { record.resourceScope.close() }
        releaseHostResourcesByPluginId(record.pluginId)
    }

    private fun releaseHostResourcesByPluginId(pluginId: String) {
        runCatching { sharedHookDispatcher?.unsubscribeOwner(pluginId) }
        runCatching { agentTools.unregisterPlugin(pluginId) }
        runCatching { filterPipeline?.unregisterPlugin(pluginId) }
        runCatching { suppressionRegistry?.releaseAllForPlugin(pluginId) }
    }

    private fun runUnloadWithGuard(timeoutMs: Long = RuntimeRevocationCoordinator.DEFAULT_UNLOAD_TIMEOUT_MS, action: () -> Unit): Boolean {
        val latch = java.util.concurrent.CountDownLatch(1)
        val ok = AtomicBoolean(true)
        val worker = Thread({
            try {
                action()
            } catch (_: Throwable) {
                ok.set(false)
            } finally {
                latch.countDown()
            }
        }, "bil-tierc-unload")
        worker.isDaemon = true
        worker.start()
        val completed = runCatching {
            latch.await(timeoutMs, java.util.concurrent.TimeUnit.MILLISECONDS)
        }.getOrDefault(false)
        if (!completed) {
            runCatching { worker.interrupt() }
            return false
        }
        return ok.get()
    }

    private fun resolveNativeReadyCapabilities(
        manifest: PluginManifest,
        payloadIndex: BilpPayloadIndex?,
        abi: String?,
        hasExtractedV1NativeLibs: Boolean
    ): Set<String> {
        val readyIds = LinkedHashSet<String>()
        for (req in manifest.requires) {
            val capId = req.capabilityId
            val capSpec = HostCapabilityCatalog.spec(capId) ?: continue
            if (!capSpec.descriptor.requiresNativePayload) continue
            val ready = if (payloadIndex != null) {
                val entries = payloadIndex.entriesFor(capId, abi)
                entries.isNotEmpty() &&
                    (!payloadIndex.hasNativeEntriesFor(capId) ||
                        (abi != null && entries.any { it.kind == BilpPayloadKind.NATIVE_LIB && it.abi == abi }))
            } else {
                hasExtractedV1NativeLibs
            }
            if (ready) {
                readyIds += capId
            }
        }
        return readyIds
    }

    private fun buildPluginCapabilityClient(
        manifest: PluginManifest,
        hostAppInfo: HostAppInfo,
        packageSha256: String,
        sessionGeneration: Long,
        resourceScope: TierCPluginResourceScope,
        supportsWireExtensions: Boolean,
        pluginNativeReadyCapabilities: Set<String>,
        hookRegistrar: SandboxedPluginHookRegistrar?,
        sessionSecurityGate: () -> Boolean
    ): PluginCapabilityClient {
        val pluginId = manifest.id
        val declaredReqById = manifest.requires.associateBy { it.capabilityId }
        val scope = PluginProcessMatcher.resolveScope(hostAppInfo.processName, hostAppInfo.packageName)
        val permissions = PluginGrantStore.expandPermissionClosure(manifest.permissions)
        val leaseSeq = java.util.concurrent.atomic.AtomicLong(1L)
        return object : PluginCapabilityClient {
            override fun describe(capabilityId: String): HostCapabilityDescriptor? {
                if (!sessionSecurityGate()) return null
                return HostCapabilityCatalog.spec(capabilityId)?.descriptor
            }

            override fun listDeclaredCapabilities(): List<HostCapabilityDescriptor> {
                if (!sessionSecurityGate()) return emptyList()
                return manifest.requires.mapNotNull { HostCapabilityCatalog.spec(it.capabilityId)?.descriptor }
            }

            override fun prepare(capabilityId: String): CapabilityPrepareResult =
                prepare(capabilityId, hostPointSnapshots.get())

            private fun prepare(capabilityId: String, hostPoints: HostPointSnapshot): CapabilityPrepareResult {
                if (!sessionSecurityGate()) {
                    return CapabilityPrepareResult.Failed(PluginCapabilityFailureReason.QUARANTINED, "Session inactive or revoked")
                }
                val spec = HostCapabilityCatalog.spec(capabilityId)
                    ?: return CapabilityPrepareResult.Failed(PluginCapabilityFailureReason.HOST_POINT_MISSING, "Unknown capability '$capabilityId'")
                val req = declaredReqById[capabilityId]
                    ?: return CapabilityPrepareResult.Failed(PluginCapabilityFailureReason.PERMISSION_DENIED, "Capability '$capabilityId' is not declared in requires")
                if (scope == null) return CapabilityPrepareResult.Failed(PluginCapabilityFailureReason.DISABLED, "Unknown process")
                val rejection = PluginPreflight.validateRequirement(
                    req = req,
                    tier = manifest.tier,
                    grantedClosure = permissions,
                    processScope = scope,
                    supportsWireExtensions = supportsWireExtensions
                )
                if (rejection != null) return CapabilityPrepareResult.Failed(rejection, "Requirement unavailable in current host")
                val readiness = hostPoints.evaluateCapabilityReadiness(
                    capabilityId = capabilityId,
                    processScope = scope,
                    payloadReadyOverride = if (capabilityId in pluginNativeReadyCapabilities) true else null
                )
                if (!readiness.ready) return CapabilityPrepareResult.Failed(
                    readiness.failureReason ?: PluginCapabilityFailureReason.HOST_POINT_MISSING, readiness.detail
                )
                if (spec.requiredFamilies.isNotEmpty() && !spec.pointIds.all(hostPoints::hasResolvedPoint)) {
                    return CapabilityPrepareResult.Failed(PluginCapabilityFailureReason.HOST_POINT_MISSING, "Unresolved public hook point")
                }
                return CapabilityPrepareResult.Ready(spec.descriptor)
            }

            override fun acquire(
                capabilityId: String,
                accessMode: PluginCapabilityAccessMode
            ): CapabilityAcquireResult {
                // Validate and issue all references for one lease against the same adaptation.
                val hostPoints = hostPointSnapshots.get()
                val prepared = prepare(capabilityId, hostPoints)
                if (prepared is CapabilityPrepareResult.Failed) return CapabilityAcquireResult.Failed(prepared.reason, prepared.detail)
                if (prepared !is CapabilityPrepareResult.Ready) return CapabilityAcquireResult.Failed(
                    PluginCapabilityFailureReason.PREPARING, "Capability is being prepared"
                )
                val spec = HostCapabilityCatalog.spec(capabilityId)!!
                val declared = declaredReqById.getValue(capabilityId).accessMode
                if (accessMode !in spec.descriptor.supportedAccessModes ||
                    (accessMode != declared && accessMode != PluginCapabilityAccessMode.OBSERVE)
                ) return CapabilityAcquireResult.Failed(PluginCapabilityFailureReason.PERMISSION_DENIED, "Undeclared access mode $accessMode")
                val closed = AtomicBoolean(false)
                val leaseLock = Any()
                val leaseHandles = ArrayList<HookHandle>()
                val token = CapabilityLeaseToken(
                    leaseId = "lease-$pluginId-${leaseSeq.getAndIncrement()}",
                    pluginId = pluginId,
                    packageSha256 = packageSha256,
                    sessionGeneration = sessionGeneration,
                    capabilityId = capabilityId,
                    accessMode = accessMode,
                    processName = hostAppInfo.processName
                )
                val handle = object : HostCapabilityHandle {
                    override val lease: CapabilityLeaseToken = token
                    override val isActive: Boolean
                        get() = !closed.get() && sessionSecurityGate()

                    override fun resolvedPoint(pointId: String): ResolvedMemberRef? {
                        if (!isActive || pointId !in spec.pointIds) return null
                        val registrar = hookRegistrar ?: return null
                        return hostPoints.issueOpaqueMemberRef(
                            registrar = registrar,
                            capabilityId = capabilityId,
                            pointId = pointId,
                            accessMode = accessMode,
                            leaseActive = { isActive },
                            onHookRegistered = { hookHandle ->
                                val active = synchronized(leaseLock) {
                                    if (isActive) {
                                        leaseHandles += hookHandle
                                        true
                                    } else {
                                        false
                                    }
                                }
                                if (!active) {
                                    runCatching { hookHandle.close() }
                                }
                            }
                        )
                    }

                    override fun resolvedField(fieldId: String): ResolvedFieldRef? {
                        if (!isActive || fieldId !in spec.pointIds) return null
                        val registrar = hookRegistrar ?: return null
                        return hostPoints.issueOpaqueFieldRef(registrar, capabilityId, fieldId)
                    }

                    override fun close() {
                        closed.set(true)
                        val handlesToClose = synchronized(leaseLock) {
                            leaseHandles.toList().also { leaseHandles.clear() }
                        }
                        for (hookHandle in handlesToClose) {
                            runCatching { hookHandle.close() }
                        }
                    }
                }
                resourceScope.register("cap_lease:$pluginId:${token.leaseId}", handle)
                return CapabilityAcquireResult.Acquired(handle)
            }
        }
    }

    fun unloadAll() {
        val ids = synchronized(lifecycleLock) { activeRecords.keys.toList() }
        for (id in ids) {
            unload(id)
        }
    }

    fun activeSessions(): List<LoadedTierCPlugin> =
        Collections.unmodifiableList(activeRecords.values.map { it.handle }.filter { it.isActive })

    fun sessionFor(pluginId: String): LoadedTierCPlugin? =
        activeRecords[pluginId]?.handle?.takeIf { it.isActive }

    fun isActive(pluginId: String): Boolean =
        sessionFor(pluginId) != null

    fun activeHookCount(pluginId: String): Int =
        activeRecords[pluginId]?.hookRegistrar?.activeHookCount ?: 0

    private fun handleCircuitBreakerTrip(pluginId: String) {
        safeQuarantine(pluginId, PluginQuarantineReason.CALLBACK_FAULT_STORM)
        unload(pluginId, quarantineReason = PluginQuarantineReason.CALLBACK_FAULT_STORM)
    }

    private fun safeIsQuarantined(
        pluginId: String,
        versionCode: Int,
        packageSha256: String?,
        moduleVersionCode: Long? = null,
        quarantineResetEpoch: Long = 0L
    ): Boolean {
        if (fallbackQuarantines.containsKey(pluginId)) return true
        return runCatching {
            bootLedger.isQuarantinedForArtifact(
                pluginId = pluginId,
                versionCode = versionCode,
                packageSha256 = packageSha256,
                moduleVersionCode = moduleVersionCode,
                quarantineResetEpoch = quarantineResetEpoch
            )
        }
            .onFailure { err ->
                runCatching {
                    logSink(true, pluginId, "TierCPluginRuntime", "Boot ledger read error: ${err::class.java.simpleName}")
                }
            }
            .getOrDefault(false)
    }

    private fun safeQuarantineReason(pluginId: String): PluginQuarantineReason? {
        fallbackQuarantines[pluginId]?.let { return it }
        return runCatching { bootLedger.quarantineReason(pluginId) }
            .onFailure { err ->
                runCatching {
                    logSink(true, pluginId, "TierCPluginRuntime", "Boot ledger reason read error: ${err::class.java.simpleName}")
                }
            }
            .getOrNull()
    }

    private fun safeQuarantine(pluginId: String, reason: PluginQuarantineReason) {
        runCatching { bootLedger.quarantine(pluginId, reason) }
            .onSuccess { fallbackQuarantines.remove(pluginId) }
            .onFailure { err ->
                fallbackQuarantines[pluginId] = reason
                runCatching {
                    logSink(true, pluginId, "TierCPluginRuntime", "Boot ledger quarantine error: ${err::class.java.simpleName}")
                }
            }
    }

    private fun safeRecordAttempt(
        pluginId: String,
        versionCode: Int,
        packageSha256: String?,
        moduleVersionCode: Long? = null,
        quarantineResetEpoch: Long = 0L
    ): Boolean {
        if (fallbackQuarantines.containsKey(pluginId)) return false
        return runCatching {
            bootLedger.recordAttempt(
                pluginId = pluginId,
                versionCode = versionCode,
                packageSha256 = packageSha256,
                moduleVersionCode = moduleVersionCode,
                quarantineResetEpoch = quarantineResetEpoch
            )
        }
            .onFailure { err ->
                runCatching {
                    logSink(true, pluginId, "TierCPluginRuntime", "Boot ledger attempt error: ${err::class.java.simpleName}")
                }
            }
            .getOrDefault(true)
    }

    private fun safeMarkSucceeded(
        pluginId: String,
        versionCode: Int,
        packageSha256: String?,
        moduleVersionCode: Long? = null,
        quarantineResetEpoch: Long = 0L
    ) {
        runCatching {
            bootLedger.markSucceeded(
                pluginId = pluginId,
                versionCode = versionCode,
                packageSha256 = packageSha256,
                moduleVersionCode = moduleVersionCode,
                quarantineResetEpoch = quarantineResetEpoch
            )
        }
            .onSuccess { fallbackQuarantines.remove(pluginId) }
            .onFailure { err ->
                runCatching {
                    logSink(true, pluginId, "TierCPluginRuntime", "Boot ledger success error: ${err::class.java.simpleName}")
                }
            }
    }

    private fun safeMarkFailed(
        pluginId: String,
        versionCode: Int,
        packageSha256: String?,
        moduleVersionCode: Long? = null,
        quarantineResetEpoch: Long = 0L
    ) {
        runCatching {
            bootLedger.markFailed(
                pluginId = pluginId,
                versionCode = versionCode,
                packageSha256 = packageSha256,
                moduleVersionCode = moduleVersionCode,
                quarantineResetEpoch = quarantineResetEpoch
            )
        }
            .onFailure { err ->
                fallbackQuarantines.putIfAbsent(pluginId, PluginQuarantineReason.BOOT_CRASH_LOOP)
                runCatching {
                    logSink(true, pluginId, "TierCPluginRuntime", "Boot ledger failure mark error: ${err::class.java.simpleName}")
                }
            }
    }

    private fun resolveEffectiveNativeRootDir(): File? {
        if (nativeLibRootDir != null) return nativeLibRootDir
        val app = ReflectAccess.currentApplication() ?: return null
        val baseDir = runCatching { app.codeCacheDir }.getOrNull()
            ?: runCatching { app.noBackupFilesDir }.getOrNull()
            ?: return null
        return File(baseDir, "bilab_plugin_native")
    }

    private fun reportDiagnostic(
        sink: PluginDiagnosticSink?,
        pluginId: String,
        tier: PluginTier,
        status: PluginRuntimeStatus,
        quarantineReason: PluginQuarantineReason?,
        faultCount: Int,
        hookCount: Int
    ) {
        if (sink == null) return
        runCatching {
            sink.record(pluginId, tier, status, quarantineReason, faultCount, hookCount)
        }
    }

    companion object {
        private const val MAX_DEX_BYTES = 16 * 1024 * 1024
        private const val MAX_NATIVE_SO_BYTES = 16 * 1024 * 1024
        private const val MAX_TOTAL_NATIVE_BYTES = 32 * 1024 * 1024
        private val SUPPORTED_NATIVE_ABIS = setOf("arm64-v8a", "armeabi-v7a")

        internal val DEFAULT_CLASS_LOADER_FACTORY: (
            manifest: PluginManifest,
            packageBytes: ByteArray,
            bridgeParent: PluginApiBridgeClassLoader
        ) -> ClassLoader = { manifest, packageBytes, bridgeParent ->
            defaultTierCClassLoader(manifest, packageBytes, bridgeParent)
        }

        private val DEFAULT_HOST_APP_INFO = HostAppInfo(
            packageName = "tv.danmaku.bili",
            versionCode = 1L,
            versionName = "1.0.0",
            processName = "tv.danmaku.bili",
            abi = "arm64-v8a"
        )

        private val DEFAULT_THEME_SNAPSHOT = HostThemeSnapshot(
            isDark = false,
            surfaceColor = 0xFFFFFFFF.toInt(),
            accentColor = 0xFFFB7299.toInt(),
            textPrimaryColor = 0xFF18191C.toInt(),
            textSecondaryColor = 0xFF61666D.toInt(),
            density = 1.0f
        )

        internal fun formatThrowableSummary(throwable: Throwable): String {
            val chain = ArrayList<String>(3)
            var current: Throwable? = throwable
            while (current != null && chain.size < 3) {
                val simple = current::class.java.simpleName.ifEmpty { current::class.java.name }
                chain += simple
                val next = when (current) {
                    is java.lang.reflect.InvocationTargetException -> current.targetException ?: current.cause
                    else -> current.cause
                }
                if (next === current) break
                current = next
            }
            return chain.joinToString("->")
        }

        private fun defaultLogSink(isError: Boolean, pluginId: String, tag: String, message: String) {
            val formatted = "[BIL:Plugin:$pluginId][$tag] $message"
            if (isError) ModernHookLog.error(formatted) else ModernHookLog.info(formatted)
        }

        @JvmOverloads
        internal fun defaultTierCClassLoader(
            manifest: PluginManifest,
            packageBytes: ByteArray,
            bridgeParent: PluginApiBridgeClassLoader,
            librarySearchPath: String? = null,
            dexStagingRoot: File? = null,
            packageSha256: String = ""
        ): ClassLoader {
            require(packageBytes.isNotEmpty()) {
                "Empty package bytes for Tier-C plugin '${manifest.id}'"
            }
            val dexBuffers = extractDexBuffers(packageBytes)
            require(dexBuffers.isNotEmpty()) {
                "No classes*.dex entries found in Tier-C plugin '${manifest.id}'"
            }
            return PluginClassLoaderFactory.createClassLoader(
                pluginId = manifest.id,
                versionCode = manifest.versionCode,
                packageSha256 = packageSha256,
                dexBuffers = dexBuffers,
                parent = bridgeParent,
                librarySearchPath = librarySearchPath,
                dexStagingRoot = dexStagingRoot
            )
        }

        @JvmOverloads
        internal fun defaultTierCClassLoaderFromFile(
            manifest: PluginManifest,
            packageFile: File,
            bridgeParent: PluginApiBridgeClassLoader,
            librarySearchPath: String? = null,
            dexStagingRoot: File? = null,
            packageSha256: String = ""
        ): ClassLoader {
            require(SecurePayloadStore.isSafeRegularFile(packageFile)) {
                "Unavailable package file for Tier-C plugin '${manifest.id}'"
            }
            val dexBuffers = extractDexBuffersFromFile(packageFile)
            require(dexBuffers.isNotEmpty()) {
                "No classes*.dex entries found in Tier-C plugin '${manifest.id}'"
            }
            return PluginClassLoaderFactory.createClassLoader(
                pluginId = manifest.id,
                versionCode = manifest.versionCode,
                packageSha256 = packageSha256,
                dexBuffers = dexBuffers,
                parent = bridgeParent,
                librarySearchPath = librarySearchPath,
                dexStagingRoot = dexStagingRoot
            )
        }

        internal fun extractDexBuffersFromFile(packageFile: File): Array<ByteBuffer> {
            val dexEntries = ArrayList<Pair<String, ByteBuffer>>()
            val seenNames = HashSet<String>()
            val scratch = ByteArray(16 * 1024)
            var totalBytes = 0
            ZipFile(packageFile).use { zip ->
                val entries = zip.entries()
                while (entries.hasMoreElements()) {
                    val entry = entries.nextElement()
                    val name = entry.name
                    if (!entry.isDirectory && isRootDexEntry(name)) {
                        require(seenNames.add(name)) {
                            "Duplicate root dex entry '$name'"
                        }
                        val out = ByteArrayOutputStream()
                        zip.getInputStream(entry).use { zis ->
                            while (true) {
                                val read = zis.read(scratch)
                                if (read < 0) break
                                if (read == 0) continue
                                totalBytes += read
                                require(totalBytes <= MAX_DEX_BYTES) {
                                    "Tier-C dex payload exceeds $MAX_DEX_BYTES bytes"
                                }
                                out.write(scratch, 0, read)
                            }
                        }
                        dexEntries += name to ByteBuffer.wrap(out.toByteArray())
                    }
                }
            }
            dexEntries.sortWith(
                compareBy<Pair<String, ByteBuffer>>(
                    { rootDexOrderIndex(it.first) ?: Int.MAX_VALUE },
                    { it.first }
                )
            )
            return Array(dexEntries.size) { index -> dexEntries[index].second }
        }

        internal fun extractDexBuffers(packageBytes: ByteArray): Array<ByteBuffer> {
            val dexEntries = ArrayList<Pair<String, ByteBuffer>>()
            val seenNames = HashSet<String>()
            val scratch = ByteArray(16 * 1024)
            var totalBytes = 0
            ZipInputStream(ByteArrayInputStream(packageBytes)).use { zis ->
                while (true) {
                    val entry = zis.nextEntry ?: break
                    val name = entry.name
                    if (!entry.isDirectory && isRootDexEntry(name)) {
                        require(seenNames.add(name)) {
                            "Duplicate root dex entry '$name'"
                        }
                        val out = ByteArrayOutputStream()
                        while (true) {
                            val read = zis.read(scratch)
                            if (read < 0) break
                            if (read == 0) continue
                            totalBytes += read
                            require(totalBytes <= MAX_DEX_BYTES) {
                                "Tier-C dex payload exceeds $MAX_DEX_BYTES bytes"
                            }
                            out.write(scratch, 0, read)
                        }
                        dexEntries += name to ByteBuffer.wrap(out.toByteArray())
                    }
                    zis.closeEntry()
                }
            }
            dexEntries.sortWith(
                compareBy<Pair<String, ByteBuffer>>(
                    { rootDexOrderIndex(it.first) ?: Int.MAX_VALUE },
                    { it.first }
                )
            )
            return Array(dexEntries.size) { index -> dexEntries[index].second }
        }

        internal fun rootDexOrderIndex(name: String): Int? {
            if (!isRootDexEntry(name)) return null
            if (name == "classes.dex") return 1
            val suffix = name.substring("classes".length, name.length - ".dex".length)
            return suffix.toIntOrNull()?.takeIf { it >= 1 } ?: Int.MAX_VALUE
        }

        private fun isRootDexEntry(name: String): Boolean {
            if (name.contains('/') || name.contains('\\')) return false
            return name == "classes.dex" ||
                (name.startsWith("classes") && name.endsWith(".dex") && name.length > "classes.dex".length)
        }

        internal data class ExtractedV1NativeLibraries(
            val materializeResult: SharedNativeMaterializeResult,
            val eligibleGroup: EligibleSharedRuntimeGroup?,
            val nativeSpecs: List<Triple<String, Long, String>>,
            val canonicalSearchPath: String?
        )

        internal fun extractVerifiedNativeLibraries(
            manifest: PluginManifest,
            packageBytes: ByteArray,
            nativeRootDir: File,
            preferredAbi: String?
        ): String? = extractVerifiedNativeLibrariesInternal(
            manifest = manifest,
            openZipStream = { ZipInputStream(ByteArrayInputStream(packageBytes)) },
            nativeRootDir = nativeRootDir,
            preferredAbi = preferredAbi
        )?.canonicalSearchPath

        internal fun extractVerifiedNativeLibrariesFromFile(
            manifest: PluginManifest,
            packageFile: File,
            nativeRootDir: File,
            preferredAbi: String?
        ): String? {
            if (!SecurePayloadStore.isSafeRegularFile(packageFile)) return null
            return extractVerifiedNativeLibrariesInternal(
                manifest = manifest,
                openZipStream = { ZipInputStream(packageFile.inputStream().buffered()) },
                nativeRootDir = nativeRootDir,
                preferredAbi = preferredAbi
            )?.canonicalSearchPath
        }

        internal fun extractVerifiedNativeLibrariesInternal(
            manifest: PluginManifest,
            openZipStream: () -> ZipInputStream,
            nativeRootDir: File,
            preferredAbi: String?,
            resolveSharedGroup: ((List<Pair<String, String>>) -> EligibleSharedRuntimeGroup?)? = null
        ): ExtractedV1NativeLibraries? {
            val hasNativePrivilege = manifest.permissions.any {
                it.includes(PluginPermission.L3_NATIVE_OR_PRIVILEGED)
            }
            if (!hasNativePrivilege) {
                return null
            }

            val targetAbi = preferredAbi?.takeIf { it in SUPPORTED_NATIVE_ABIS } ?: return null
            val expectedPrefix = "lib/$targetAbi/"
            val verifiedLibs = LinkedHashMap<String, Pair<ByteArray, String>>()
            val scratch = ByteArray(16 * 1024)
            var totalNativeBytes = 0

            openZipStream().use { zis ->
                while (true) {
                    val entry = zis.nextEntry ?: break
                    val name = entry.name
                    if (!entry.isDirectory && name.startsWith(expectedPrefix) && name.endsWith(".so")) {
                        val fileName = name.substring(expectedPrefix.length)
                        require(
                            fileName.isNotEmpty() &&
                                fileName != "." &&
                                fileName != ".." &&
                                !fileName.contains('/') &&
                                !fileName.contains('\\') &&
                                fileName.indexOf('\u0000') < 0
                        ) {
                            "Invalid native library entry name: $name"
                        }
                        require(!verifiedLibs.containsKey(fileName)) {
                            "Duplicate native library entry: $name"
                        }
                        val out = ByteArrayOutputStream()
                        var entryBytes = 0
                        while (true) {
                            val read = zis.read(scratch)
                            if (read < 0) break
                            if (read == 0) continue
                            entryBytes += read
                            totalNativeBytes += read
                            require(entryBytes <= MAX_NATIVE_SO_BYTES) {
                                "Native library $name exceeds $MAX_NATIVE_SO_BYTES bytes"
                            }
                            require(totalNativeBytes <= MAX_TOTAL_NATIVE_BYTES) {
                                "Total native libraries exceed $MAX_TOTAL_NATIVE_BYTES bytes"
                            }
                            out.write(scratch, 0, read)
                        }
                        val bytes = out.toByteArray()
                        val sha256 = sha256Hex(bytes)
                        verifyElfForAbi(targetAbi, name, bytes)
                        verifiedLibs[fileName] = bytes to sha256
                    }
                    zis.closeEntry()
                }
            }

            if (verifiedLibs.isEmpty()) {
                return null
            }

            val libDigests = verifiedLibs.map { (soName, pair) -> soName to pair.second }
            val eligibleGroup = resolveSharedGroup?.invoke(libDigests)
            val sharedStore = SharedNativeLibraryStore(nativeRootDir)
            val sources = verifiedLibs.map { (soName, pair) ->
                val (bytes, sha256) = pair
                NativeLibrarySource(
                    soName = soName,
                    expectedSize = bytes.size.toLong(),
                    expectedSha256 = sha256,
                    openStream = { ByteArrayInputStream(bytes) }
                )
            }
            val result = sharedStore.prepareNativeBundle(
                pluginId = manifest.id,
                capabilityId = null,
                abi = targetAbi,
                sources = sources,
                sharedRuntimeGroupKey = eligibleGroup?.groupKey,
                requireSingleDir = false,
                enforcePosixPermissions = true
            )
            if (result.status == MaterializeStatus.RESTART_REQUIRED) {
                throw IllegalStateException("Native library version conflict for '${manifest.id}': ${result.detail}")
            }
            check(result.status == MaterializeStatus.READY) {
                "Failed to prepare native libraries for '${manifest.id}': ${result.status} ${result.detail}"
            }
            val searchPath = SharedNativeLibraryStore.canonicalSearchPath(result.searchDirs)
            val nativeSpecs = verifiedLibs.map { (soName, pair) ->
                Triple(soName, pair.first.size.toLong(), pair.second)
            }
            return ExtractedV1NativeLibraries(
                materializeResult = result,
                eligibleGroup = eligibleGroup,
                nativeSpecs = nativeSpecs,
                canonicalSearchPath = searchPath
            )
        }



        private fun verifyElfForAbi(abi: String, entryName: String, bytes: ByteArray) {
            require(bytes.size >= 20) { "Native library too small: $entryName" }
            require(
                bytes[0] == 0x7F.toByte() &&
                    bytes[1] == 'E'.code.toByte() &&
                    bytes[2] == 'L'.code.toByte() &&
                    bytes[3] == 'F'.code.toByte()
            ) {
                "Invalid ELF magic in $entryName"
            }
            require(bytes[5].toInt() == 1) {
                "Unsupported non-little-endian ELF in $entryName"
            }
            val eMachine = (bytes[18].toInt() and 0xFF) or ((bytes[19].toInt() and 0xFF) shl 8)
            when (abi) {
                "arm64-v8a" -> {
                    require(bytes[4].toInt() == 2) {
                        "Expected ELF64 for arm64-v8a in $entryName"
                    }
                    require(eMachine == 183) {
                        "Expected e_machine=183 (EM_AARCH64) in $entryName, got $eMachine"
                    }
                    Elf16KbVerifier.verifyElf64PageAlignment(bytes, entryName).getOrThrow()
                }
                "armeabi-v7a" -> {
                    require(bytes[4].toInt() == 1) {
                        "Expected ELF32 for armeabi-v7a in $entryName"
                    }
                    require(eMachine == 40) {
                        "Expected e_machine=40 (EM_ARM) in $entryName, got $eMachine"
                    }
                    Elf16KbVerifier.verifyElf32PageAlignment(bytes, entryName).getOrThrow()
                }
                else -> error("Unsupported native ABI: $abi")
            }
        }

        private fun sanitizePathSegment(raw: String): String {
            val cleaned = raw.replace(Regex("[^a-zA-Z0-9._-]"), "_")
                .trim('.')
            return cleaned.ifEmpty { "plugin" }
        }

        private fun sha256Hex(bytes: ByteArray): String {
            val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
            val sb = StringBuilder(digest.size * 2)
            for (b in digest) {
                val v = b.toInt() and 0xFF
                sb.append("0123456789abcdef"[v ushr 4])
                sb.append("0123456789abcdef"[v and 0x0F])
            }
            return sb.toString()
        }
    }
}

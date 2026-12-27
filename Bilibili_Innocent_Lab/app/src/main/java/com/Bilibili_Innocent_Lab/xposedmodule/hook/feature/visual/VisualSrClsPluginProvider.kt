// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.visual

import com.Bilibili_Innocent_Lab.xposedmodule.plugin.container.BilpPayloadKind
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.container.VerifiedBilpBundle
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.sandbox.LazyPayloadMaterializer
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.sandbox.MaterializeResult
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.sandbox.MaterializeStatus
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.sandbox.PluginApiBridgeClassLoader
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.sandbox.PluginClassLoaderFactory
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.sandbox.SharedNativeLibraryStore
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.state.PluginTrustOrigin
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.KavaMemberLookup
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.StartupTrace
import com.bilab.plugin.api.model.PluginCapabilityAccessMode
import com.bilab.plugin.api.model.PluginProcessScope
import com.bilab.plugin.api.model.PluginTier
import com.bilab.plugin.api.spi.PluginSrSceneClassifier
import com.bilab.plugin.api.spi.PluginSrSceneClassifierFactory
import com.bilab.plugin.api.spi.PluginSrSceneClassifierOpenResult
import com.bilab.plugin.api.spi.PluginSrScenePrediction
import java.io.Closeable
import java.io.File
import java.util.Locale
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

internal const val OFFICIAL_VISUAL_SR_CLS_PLUGIN_ID = "com.bilab.plugin.visual.sr_cls"
internal const val VISUAL_SR_CLS_CAPABILITY_ID = "host.media.visual_sr_cls"
internal const val VISUAL_SR_CLS_FACTORY_CLASS = "com.bilab.plugin.visual.srcls.VisualSrClsPluginFactory"
internal const val VISUAL_SR_CLS_NATIVE_LIB_NAME = "bil_visual_sr_cls"
internal const val VISUAL_SR_CLS_SO_NAME = "libbil_visual_sr_cls.so"
internal const val VISUAL_SR_CLS_WEIGHTS_FILE_NAME = "auto_cls_weights.bin"
internal const val VISUAL_SR_CLS_EXPECTED_WEIGHTS_SIZE = 985_733L
internal const val VISUAL_SR_CLS_EXPECTED_WEIGHTS_SHA256 =
    "d5c1c62993f49834858c5bde0d2c7df5f7e41a6eb964095d70d77c8331917df8"

internal enum class VisualSrClsProviderState {
    NOT_INSTALLED,
    DISABLED,
    PREPARING,
    READY,
    ABI_UNSUPPORTED,
    HASH_MISMATCH,
    PLUGIN_UPDATE_REQUIRED,
    CLASSLOADER_MISMATCH,
    RESTART_REQUIRED,
    FAILED
}

internal data class VisualSrClsValidationResult(
    val valid: Boolean,
    val state: VisualSrClsProviderState,
    val detail: String = ""
)

/**
 * Refcounted session wrapper around [PluginSrSceneClassifier] so closing or uninstalling
 * the backing provider never invalidates an in-flight inference session.
 */
internal interface VisualSrClsSessionHandle : Closeable {
    val inputSize: Int
    val enterAnimeThreshold: Float
    val exitAnimeThreshold: Float
    val isAvailable: Boolean
    val isNativeLoaded: Boolean
    val backendCode: Int

    fun classifyRgba(
        rgba: ByteArray,
        width: Int,
        height: Int,
        flipVertical: Boolean
    ): PluginSrScenePrediction

    override fun close()
}

internal interface VisualSrClsPluginProvider {
    val state: VisualSrClsProviderState
    val lastFailureReason: String?
    val materializeCount: Int
    val activeSessionCount: Int
    val isPluginEnabled: Boolean get() = state != VisualSrClsProviderState.DISABLED

    fun prepare(runtimeAbi: String?): VisualSrClsProviderState
    fun openSession(): VisualSrClsSessionHandle?
    fun releaseIfIdle(): Boolean
}

/**
 * Atomic validator for the official `.bilp v2` super-resolution scene classifier bundle:
 * - Enforces `OFFICIAL_SIGNED` origin, `SIGNED_CODE` tier, exact plugin id, `OBSERVE` mode,
 *   and dual-process (`MAIN` + `IJK_SERVICE`) capability declaration.
 * - Enforces capability DEX, exact single-ABI `libbil_visual_sr_cls.so` (zero ABI mixing),
 *   and pinned `auto_cls_weights.bin` size/SHA-256.
 */
internal object VisualSrClsAtomicValidator {
    private val SUPPORTED_ABIS = setOf("arm64-v8a", "armeabi-v7a")
    private val REQUIRED_PROCESSES = setOf(PluginProcessScope.MAIN, PluginProcessScope.IJK_SERVICE)
    private val SHA256_HEX_REGEX = Regex("^[0-9a-fA-F]{64}$")

    fun validateBundle(
        bundle: VerifiedBilpBundle,
        runtimeAbi: String?,
        expectedAttachOwnerLoader: ClassLoader? = null,
        actualBindingLoader: ClassLoader? = null
    ): VisualSrClsValidationResult {
        val normalizedAbi = runtimeAbi?.trim()?.takeIf { it.isNotEmpty() }
        if (normalizedAbi == null || normalizedAbi !in SUPPORTED_ABIS) {
            return VisualSrClsValidationResult(
                valid = false,
                state = VisualSrClsProviderState.ABI_UNSUPPORTED,
                detail = "unsupported_abi"
            )
        }
        if (bundle.trustOrigin != PluginTrustOrigin.OFFICIAL_SIGNED) {
            return VisualSrClsValidationResult(
                valid = false,
                state = VisualSrClsProviderState.HASH_MISMATCH,
                detail = "untrusted_origin"
            )
        }
        if (bundle.manifest.tier != PluginTier.SIGNED_CODE) {
            return VisualSrClsValidationResult(
                valid = false,
                state = VisualSrClsProviderState.HASH_MISMATCH,
                detail = "unexpected_tier"
            )
        }
        if (bundle.manifest.id != OFFICIAL_VISUAL_SR_CLS_PLUGIN_ID) {
            return VisualSrClsValidationResult(
                valid = false,
                state = VisualSrClsProviderState.HASH_MISMATCH,
                detail = "unexpected_plugin_id"
            )
        }
        val req = bundle.manifest.requires.firstOrNull { it.capabilityId == VISUAL_SR_CLS_CAPABILITY_ID }
            ?: return VisualSrClsValidationResult(
                valid = false,
                state = VisualSrClsProviderState.PLUGIN_UPDATE_REQUIRED,
                detail = "missing_capability_requirement"
            )
        if (req.accessMode != PluginCapabilityAccessMode.OBSERVE) {
            return VisualSrClsValidationResult(
                valid = false,
                state = VisualSrClsProviderState.HASH_MISMATCH,
                detail = "unexpected_access_mode"
            )
        }
        if (!req.processes.containsAll(REQUIRED_PROCESSES)) {
            return VisualSrClsValidationResult(
                valid = false,
                state = VisualSrClsProviderState.PLUGIN_UPDATE_REQUIRED,
                detail = "missing_required_process_scope"
            )
        }
        val payloadIndex = bundle.payloadIndex ?: return VisualSrClsValidationResult(
            valid = false,
            state = VisualSrClsProviderState.HASH_MISMATCH,
            detail = "missing_payload_index"
        )
        val capEntries = payloadIndex.entries.filter { it.capabilityId == VISUAL_SR_CLS_CAPABILITY_ID }
        if (capEntries.isEmpty()) {
            return VisualSrClsValidationResult(
                valid = false,
                state = VisualSrClsProviderState.HASH_MISMATCH,
                detail = "missing_visual_sr_cls_capability"
            )
        }
        val selected = payloadIndex.entriesFor(VISUAL_SR_CLS_CAPABILITY_ID, normalizedAbi)
        if (selected.none { it.kind == BilpPayloadKind.DEX }) {
            return VisualSrClsValidationResult(
                valid = false,
                state = VisualSrClsProviderState.HASH_MISMATCH,
                detail = "missing_capability_dex"
            )
        }
        val nativeEntries = selected.filter { it.kind == BilpPayloadKind.NATIVE_LIB }
        if (nativeEntries.isEmpty()) {
            return VisualSrClsValidationResult(
                valid = false,
                state = VisualSrClsProviderState.ABI_UNSUPPORTED,
                detail = "missing_native_for_abi"
            )
        }
        if (nativeEntries.any {
                it.abi != normalizedAbi ||
                    it.path.substringAfterLast('/') != VISUAL_SR_CLS_SO_NAME ||
                    it.size <= 0L ||
                    !SHA256_HEX_REGEX.matches(it.sha256)
            }
        ) {
            return VisualSrClsValidationResult(
                valid = false,
                state = VisualSrClsProviderState.HASH_MISMATCH,
                detail = "invalid_native_entry"
            )
        }
        if (nativeEntries.size != 1) {
            return VisualSrClsValidationResult(
                valid = false,
                state = VisualSrClsProviderState.HASH_MISMATCH,
                detail = "duplicate_native_entry"
            )
        }
        val modelEntries = selected.filter { it.kind == BilpPayloadKind.MODEL_ASSET }
        if (modelEntries.size != 1) {
            return VisualSrClsValidationResult(
                valid = false,
                state = VisualSrClsProviderState.HASH_MISMATCH,
                detail = "invalid_model_asset_count"
            )
        }
        val weightsEntry = modelEntries[0]
        if (weightsEntry.path.substringAfterLast('/') != VISUAL_SR_CLS_WEIGHTS_FILE_NAME) {
            return VisualSrClsValidationResult(
                valid = false,
                state = VisualSrClsProviderState.HASH_MISMATCH,
                detail = "unexpected_weights_filename"
            )
        }
        if (weightsEntry.size != VISUAL_SR_CLS_EXPECTED_WEIGHTS_SIZE) {
            return VisualSrClsValidationResult(
                valid = false,
                state = VisualSrClsProviderState.HASH_MISMATCH,
                detail = "weights_size_mismatch"
            )
        }
        if (!weightsEntry.sha256.equals(VISUAL_SR_CLS_EXPECTED_WEIGHTS_SHA256, ignoreCase = true)) {
            return VisualSrClsValidationResult(
                valid = false,
                state = VisualSrClsProviderState.HASH_MISMATCH,
                detail = "weights_sha256_mismatch"
            )
        }
        if (expectedAttachOwnerLoader != null &&
            actualBindingLoader != null &&
            expectedAttachOwnerLoader !== actualBindingLoader
        ) {
            return VisualSrClsValidationResult(
                valid = false,
                state = VisualSrClsProviderState.CLASSLOADER_MISMATCH,
                detail = "attach_owner_classloader_mismatch"
            )
        }
        return VisualSrClsValidationResult(
            valid = true,
            state = VisualSrClsProviderState.READY
        )
    }
}

/**
 * `.bilp v2` provider backing `host.media.visual_sr_cls`.
 *
 * Keeps core APK free of `auto_cls_weights.bin` and `libbil_visual_sr_cls.so`.
 * Materialization and native init happen strictly on demand inside [prepare] (called from the
 * classifier background worker thread, never on UI/GL hot paths).
 * Any `LinkageError` or failure after entering native init permanently latches
 * [VisualSrClsProviderState.RESTART_REQUIRED] for the process lifetime.
 * Calling [releaseIfIdle] marks the provider closed to new sessions and defers clearing cached
 * factory/paths until the last active [VisualSrClsSessionHandle] finishes closing.
 */
internal class BilpVisualSrClsPluginProvider(
    private val verifiedBundle: VerifiedBilpBundle,
    private val packageFile: File,
    private val cacheRootDir: File,
    private val enabled: Boolean = true,
    private val enforcePosixPermissions: Boolean = true,
    private val dexStagingRoot: File? = null,
    private val expectedAttachOwnerLoader: ClassLoader? = null,
    private val bindingLoaderResolver: ((MaterializeResult) -> ClassLoader?)? = null,
    private val factoryOverride: PluginSrSceneClassifierFactory? = null
) : VisualSrClsPluginProvider {

    private val lock = Any()
    private val sharedNativeStore = SharedNativeLibraryStore(File(cacheRootDir, "shared_native"))
    private val materializer = LazyPayloadMaterializer(
        rootDir = File(cacheRootDir, "visual_sr_cls_plugin"),
        sharedNativeStore = sharedNativeStore
    )
    private val prepareCounter = AtomicInteger(0)
    private val activeSessions = AtomicInteger(0)

    @Volatile
    private var currentState: VisualSrClsProviderState =
        if (enabled) VisualSrClsProviderState.NOT_INSTALLED else VisualSrClsProviderState.DISABLED

    @Volatile
    private var currentFailureReason: String? = null

    @Volatile
    private var restartLocked = false

    @Volatile
    private var pendingRelease = false

    @Volatile
    private var cachedFactory: PluginSrSceneClassifierFactory? = null

    @Volatile
    private var cachedNativeDir: File? = null

    @Volatile
    private var cachedWeightsFile: File? = null

    override val state: VisualSrClsProviderState
        get() = currentState

    override val lastFailureReason: String?
        get() = currentFailureReason

    override val materializeCount: Int
        get() = prepareCounter.get()

    override val activeSessionCount: Int
        get() = activeSessions.get()

    override fun prepare(runtimeAbi: String?): VisualSrClsProviderState =
        StartupTrace.measure("plugin.prewarm.visual_sr_cls") { prepareInternal(runtimeAbi) }

    private fun prepareInternal(runtimeAbi: String?): VisualSrClsProviderState {
        if (!enabled) {
            currentState = VisualSrClsProviderState.DISABLED
            currentFailureReason = "disabled"
            return currentState
        }
        if (restartLocked) {
            currentState = VisualSrClsProviderState.RESTART_REQUIRED
            return currentState
        }
        synchronized(lock) {
            if (!enabled) {
                currentState = VisualSrClsProviderState.DISABLED
                currentFailureReason = "disabled"
                return currentState
            }
            if (restartLocked) {
                currentState = VisualSrClsProviderState.RESTART_REQUIRED
                return currentState
            }
            if (pendingRelease) {
                currentFailureReason = "provider_released"
                return VisualSrClsProviderState.NOT_INSTALLED
            }
            if (currentState == VisualSrClsProviderState.READY && cachedFactory != null) {
                return VisualSrClsProviderState.READY
            }

            val preCheck = VisualSrClsAtomicValidator.validateBundle(
                bundle = verifiedBundle,
                runtimeAbi = runtimeAbi
            )
            if (!preCheck.valid) {
                currentFailureReason = preCheck.detail
                currentState = preCheck.state
                return currentState
            }
            val normalizedAbi = runtimeAbi!!.trim()

            currentState = VisualSrClsProviderState.PREPARING
            prepareCounter.incrementAndGet()
            val materialized = materializer.prepareCapability(
                packageFile = packageFile,
                bundle = verifiedBundle,
                capabilityId = VISUAL_SR_CLS_CAPABILITY_ID,
                runtimeAbi = normalizedAbi,
                enforcePosixPermissions = enforcePosixPermissions
            )
            if (materialized.status != MaterializeStatus.READY) {
                currentFailureReason = "materialize_${materialized.status.name.lowercase(Locale.US)}"
                currentState = when (materialized.status) {
                    MaterializeStatus.ABI_UNSUPPORTED -> VisualSrClsProviderState.ABI_UNSUPPORTED
                    MaterializeStatus.HASH_MISMATCH -> VisualSrClsProviderState.HASH_MISMATCH
                    MaterializeStatus.RESTART_REQUIRED -> {
                        restartLocked = true
                        VisualSrClsProviderState.RESTART_REQUIRED
                    }
                    else -> VisualSrClsProviderState.FAILED
                }
                return currentState
            }

            var enteredNativeInit = false
            return try {
                val createdLoader = bindingLoaderResolver?.invoke(materialized) ?: run {
                    val parentLoader = checkNotNull(BilpVisualSrClsPluginProvider::class.java.classLoader) {
                        "Missing module classloader"
                    }
                    val bridge = PluginApiBridgeClassLoader(moduleApiParent = parentLoader)
                    PluginClassLoaderFactory.createCapabilityClassLoader(
                        pluginId = verifiedBundle.manifest.id,
                        versionCode = verifiedBundle.manifest.versionCode,
                        packageSha256 = verifiedBundle.packageSha256,
                        capabilityId = VISUAL_SR_CLS_CAPABILITY_ID,
                        dexFiles = materialized.dexFiles,
                        nativeSearchDir = materialized.nativeSearchDir,
                        parent = bridge,
                        dexStagingRoot = dexStagingRoot ?: materialized.capabilityDir,
                        enforcePosixPermissions = enforcePosixPermissions
                    )
                }
                val loaderCheck = VisualSrClsAtomicValidator.validateBundle(
                    bundle = verifiedBundle,
                    runtimeAbi = normalizedAbi,
                    expectedAttachOwnerLoader = expectedAttachOwnerLoader ?: createdLoader,
                    actualBindingLoader = createdLoader
                )
                if (!loaderCheck.valid) {
                    currentFailureReason = loaderCheck.detail
                    currentState = loaderCheck.state
                    return currentState
                }
                val nativeDir = materialized.nativeSearchDir ?: run {
                    currentFailureReason = "missing_native_dir"
                    currentState = VisualSrClsProviderState.FAILED
                    return currentState
                }
                val weightsFile = materialized.assetFiles[VISUAL_SR_CLS_WEIGHTS_FILE_NAME]
                    ?: materialized.assetFiles.entries.firstOrNull { (key, _) ->
                        key.substringAfterLast('/').equals(VISUAL_SR_CLS_WEIGHTS_FILE_NAME, ignoreCase = true)
                    }?.value
                    ?: run {
                        currentFailureReason = "missing_weights_file"
                        currentState = VisualSrClsProviderState.HASH_MISMATCH
                        return currentState
                    }
                val createdFactory = factoryOverride ?: run {
                    val factoryClass = checkNotNull(
                        KavaMemberLookup.classOrNull(createdLoader, VISUAL_SR_CLS_FACTORY_CLASS)
                    ) { "Missing factory class" }
                    factoryClass.getDeclaredConstructor().newInstance() as? PluginSrSceneClassifierFactory
                        ?: throw IllegalStateException("Factory SPI mismatch")
                }
                val nativeEntries = verifiedBundle.payloadIndex
                    ?.entriesFor(VISUAL_SR_CLS_CAPABILITY_ID, normalizedAbi)
                    ?.filter { it.kind == BilpPayloadKind.NATIVE_LIB }
                    .orEmpty()
                enteredNativeInit = true
                for (lib in nativeEntries) {
                    materializer.markNativeLoaded(
                        pluginId = verifiedBundle.manifest.id,
                        capabilityId = VISUAL_SR_CLS_CAPABILITY_ID,
                        runtimeAbi = normalizedAbi,
                        soName = lib.path.substringAfterLast('/'),
                        sha256 = lib.sha256
                    )
                }
                cachedNativeDir = nativeDir
                cachedWeightsFile = weightsFile
                cachedFactory = createdFactory
                currentFailureReason = null
                currentState = VisualSrClsProviderState.READY
                currentState
            } catch (err: LinkageError) {
                restartLocked = true
                currentFailureReason = err.javaClass.simpleName
                currentState = VisualSrClsProviderState.RESTART_REQUIRED
                currentState
            } catch (err: Throwable) {
                currentFailureReason = err.javaClass.simpleName
                currentState = if (enteredNativeInit) {
                    restartLocked = true
                    VisualSrClsProviderState.RESTART_REQUIRED
                } else {
                    VisualSrClsProviderState.FAILED
                }
                currentState
            }
        }
    }

    override fun openSession(): VisualSrClsSessionHandle? {
        val factory: PluginSrSceneClassifierFactory
        val nativeDir: File
        val weightsFile: File
        synchronized(lock) {
            if (!enabled ||
                restartLocked ||
                pendingRelease ||
                currentState != VisualSrClsProviderState.READY
            ) {
                return null
            }
            factory = cachedFactory ?: return null
            nativeDir = cachedNativeDir ?: return null
            weightsFile = cachedWeightsFile ?: return null
            // Reserve refcount before leaving the lock so releaseIfIdle() defers cleanup while opening.
            activeSessions.incrementAndGet()
        }

        val opened = try {
            factory.open(
                nativeDir,
                weightsFile,
                VISUAL_SR_CLS_EXPECTED_WEIGHTS_SIZE,
                VISUAL_SR_CLS_EXPECTED_WEIGHTS_SHA256
            )
        } catch (err: LinkageError) {
            latchRestartLocked(err.javaClass.simpleName)
            releaseSessionSlot()
            return null
        } catch (err: Throwable) {
            synchronized(lock) {
                currentFailureReason = err.javaClass.simpleName
                if (!restartLocked) {
                    currentState = VisualSrClsProviderState.FAILED
                }
            }
            releaseSessionSlot()
            return null
        }

        val classifier = opened.classifier
        if (opened.statusCode != PluginSrSceneClassifierOpenResult.STATUS_OK ||
            classifier == null ||
            !classifier.isAvailable
        ) {
            if (classifier != null) {
                runCatching { classifier.close() }
            }
            synchronized(lock) {
                currentFailureReason = "open_status_${opened.statusCode}_err_${opened.errorCode}"
                if (!restartLocked) {
                    currentState = when (opened.statusCode) {
                        PluginSrSceneClassifierOpenResult.STATUS_WEIGHTS_INVALID,
                        PluginSrSceneClassifierOpenResult.STATUS_WEIGHTS_HASH_MISMATCH ->
                            VisualSrClsProviderState.HASH_MISMATCH
                        PluginSrSceneClassifierOpenResult.STATUS_UNSUPPORTED_FORMAT ->
                            VisualSrClsProviderState.PLUGIN_UPDATE_REQUIRED
                        else -> VisualSrClsProviderState.FAILED
                    }
                }
            }
            releaseSessionSlot()
            return null
        }

        return RefCountedSessionHandle(classifier) { releaseSessionSlot() }
    }

    override fun releaseIfIdle(): Boolean {
        synchronized(lock) {
            pendingRelease = true
            if (activeSessions.get() > 0) {
                return false
            }
            clearCachedHandlesLocked()
            return true
        }
    }

    private fun releaseSessionSlot() {
        val remaining = activeSessions.decrementAndGet()
        if (remaining <= 0) {
            synchronized(lock) {
                if (pendingRelease && activeSessions.get() == 0) {
                    clearCachedHandlesLocked()
                }
            }
        }
    }

    private fun latchRestartLocked(reason: String) {
        synchronized(lock) {
            restartLocked = true
            currentFailureReason = reason
            currentState = VisualSrClsProviderState.RESTART_REQUIRED
        }
    }

    private fun clearCachedHandlesLocked() {
        cachedFactory = null
        cachedNativeDir = null
        cachedWeightsFile = null
        if (!restartLocked) {
            currentState = if (enabled) {
                VisualSrClsProviderState.NOT_INSTALLED
            } else {
                VisualSrClsProviderState.DISABLED
            }
        }
    }

    private class RefCountedSessionHandle(
        private val delegate: PluginSrSceneClassifier,
        private val onClosed: () -> Unit
    ) : VisualSrClsSessionHandle {
        private val closed = AtomicBoolean(false)

        override val inputSize: Int
            get() = delegate.inputSize
        override val enterAnimeThreshold: Float
            get() = delegate.enterAnimeThreshold
        override val exitAnimeThreshold: Float
            get() = delegate.exitAnimeThreshold
        override val isAvailable: Boolean
            get() = !closed.get() && delegate.isAvailable
        override val isNativeLoaded: Boolean
            get() = delegate.isNativeLoaded
        override val backendCode: Int
            get() = delegate.backendCode

        override fun classifyRgba(
            rgba: ByteArray,
            width: Int,
            height: Int,
            flipVertical: Boolean
        ): PluginSrScenePrediction {
            if (closed.get()) {
                return PluginSrScenePrediction(
                    PluginSrScenePrediction.STATUS_CLOSED,
                    0f,
                    0f,
                    0f,
                    false,
                    PluginSrScenePrediction.ERROR_SESSION_CLOSED
                )
            }
            return delegate.classifyRgba(rgba, width, height, flipVertical)
        }

        override fun close() {
            if (!closed.compareAndSet(false, true)) return
            try {
                runCatching { delegate.close() }
            } finally {
                onClosed()
            }
        }
    }
}

/**
 * Process-local bridge connecting `PluginBootstrap` (in both `MAIN` and `IJK_SERVICE`)
 * to [VisualSrGlPipeline] without adding any static dependency on plugin payloads.
 */
internal object VisualSrClsProviderBridge {
    @Volatile
    private var provider: VisualSrClsPluginProvider? = null

    @Volatile
    private var bootstrapSettled = false

    private val listeners = CopyOnWriteArraySet<(VisualSrClsPluginProvider?) -> Unit>()

    fun install(provider: VisualSrClsPluginProvider?) {
        this.provider = provider
        for (listener in listeners) {
            runCatching { listener(provider) }
        }
    }

    fun activeProvider(): VisualSrClsPluginProvider? = provider

    fun markBootstrapSettled() {
        bootstrapSettled = true
        val active = provider
        for (listener in listeners) {
            runCatching { listener(active) }
        }
    }

    fun isBootstrapSettled(): Boolean = bootstrapSettled

    fun addListener(listener: (VisualSrClsPluginProvider?) -> Unit) {
        listeners += listener
    }

    fun removeListener(listener: (VisualSrClsPluginProvider?) -> Unit) {
        listeners -= listener
    }

    fun status(): String {
        val active = provider ?: return if (bootstrapSettled) "not_installed" else "waiting_bootstrap"
        return active.state.name.lowercase(Locale.US)
    }

    fun resetForTest() {
        provider = null
        bootstrapSettled = false
        listeners.clear()
    }
}

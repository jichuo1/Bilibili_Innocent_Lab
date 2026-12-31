// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.interpolation

import com.Bilibili_Innocent_Lab.xposedmodule.plugin.container.BilpPayloadEntry
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.container.BilpPayloadKind
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.container.VerifiedBilpBundle
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.sandbox.LazyPayloadMaterializer
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.sandbox.MaterializeResult
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.sandbox.MaterializeStatus
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.sandbox.PluginApiBridgeClassLoader
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.sandbox.PluginClassLoaderFactory
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.sandbox.SharedNativeLibraryStore
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.state.MediaPluginUiStatus
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.state.PluginTrustOrigin
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.KavaMemberLookup
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.ModuleNativeLoader
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.StartupTrace
import com.bilab.plugin.api.spi.PluginFrameQcomFactory
import com.bilab.plugin.api.spi.PluginFrameRifeFactory
import com.bilab.plugin.api.spi.PluginFrameWindowBackend
import java.io.File
import java.nio.ByteBuffer
import java.util.Locale
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

internal const val OFFICIAL_RIFE_PLUGIN_ID = "com.bilab.plugin.frame.rife"
internal const val CAPABILITY_FRAME_QCOM = "host.media.frame_qcom"
internal const val CAPABILITY_FRAME_INTERPOLATION = "host.media.frame_interpolation"
internal const val RIFE_SO_NAME = "libmeguviz_media_rife_ncnn.so"
internal const val QCOM_SO_NAME = "libmeguviz_qcom_motion.so"
internal const val FRAME_WINDOW_SO_NAME = "libbil_frame_window.so"
internal const val MIN_RIFE_V422_PLUGIN_VERSION_CODE = 6

internal enum class FrameRifeProviderState {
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

internal data class FrameRifeValidationResult(
    val valid: Boolean,
    val state: FrameRifeProviderState,
    val detail: String = ""
)

/**
 * QCOM 与窗口几何能力原子校验器（`host.media.frame_qcom`）：
 * - 验证官方签名、支持 ABI、`frame_qcom` DEX、`libmeguviz_qcom_motion.so` 与 `libbil_frame_window.so`；
 * - 严格禁止混入 `libmeguviz_media_rife_ncnn.so` 或 RIFE 模型载荷，保证 QCOM-only 零 RIFE 物化。
 */
internal object FrameQcomAtomicValidator {
    private val SUPPORTED_ABIS = setOf("arm64-v8a", "armeabi-v7a")

    fun validateBundle(
        bundle: VerifiedBilpBundle,
        runtimeAbi: String?
    ): FrameRifeValidationResult {
        val normalizedAbi = runtimeAbi?.trim()?.takeIf { it.isNotEmpty() }
        if (normalizedAbi == null || normalizedAbi !in SUPPORTED_ABIS) {
            return FrameRifeValidationResult(
                valid = false,
                state = FrameRifeProviderState.ABI_UNSUPPORTED,
                detail = "unsupported_abi:$runtimeAbi"
            )
        }
        if (bundle.trustOrigin != PluginTrustOrigin.OFFICIAL_SIGNED) {
            return FrameRifeValidationResult(
                valid = false,
                state = FrameRifeProviderState.HASH_MISMATCH,
                detail = "untrusted_origin:${bundle.trustOrigin}"
            )
        }
        if (bundle.manifest.id != OFFICIAL_RIFE_PLUGIN_ID) {
            return FrameRifeValidationResult(
                valid = false,
                state = FrameRifeProviderState.HASH_MISMATCH,
                detail = "unexpected_plugin_id:${bundle.manifest.id}"
            )
        }
        val payloadIndex = bundle.payloadIndex ?: return FrameRifeValidationResult(
            valid = false,
            state = FrameRifeProviderState.HASH_MISMATCH,
            detail = "missing_payload_index"
        )
        val capEntries = payloadIndex.entries.filter { it.capabilityId == CAPABILITY_FRAME_QCOM }
        if (capEntries.isEmpty()) {
            return FrameRifeValidationResult(
                valid = false,
                state = FrameRifeProviderState.HASH_MISMATCH,
                detail = "missing_frame_qcom_capability"
            )
        }
        if (capEntries.any {
                val file = it.path.substringAfterLast('/').lowercase()
                file == RIFE_SO_NAME || file.endsWith(".param") || file.endsWith(".bin")
            }
        ) {
            return FrameRifeValidationResult(
                valid = false,
                state = FrameRifeProviderState.HASH_MISMATCH,
                detail = "rife_mixed_into_qcom_payload"
            )
        }
        val selected = payloadIndex.entriesFor(CAPABILITY_FRAME_QCOM, normalizedAbi)
        if (selected.any { it.kind == BilpPayloadKind.NATIVE_LIB && it.abi != normalizedAbi }) {
            return FrameRifeValidationResult(
                valid = false,
                state = FrameRifeProviderState.HASH_MISMATCH,
                detail = "qcom_abi_mix_detected"
            )
        }
        val nativeNames = selected
            .filter { it.kind == BilpPayloadKind.NATIVE_LIB }
            .mapTo(HashSet()) { it.path.substringAfterLast('/') }
        if (QCOM_SO_NAME !in nativeNames || FRAME_WINDOW_SO_NAME !in nativeNames) {
            return FrameRifeValidationResult(
                valid = false,
                state = FrameRifeProviderState.HASH_MISMATCH,
                detail = "incomplete_qcom_native_pair:$normalizedAbi"
            )
        }
        if (selected.none { it.kind == BilpPayloadKind.DEX }) {
            return FrameRifeValidationResult(
                valid = false,
                state = FrameRifeProviderState.HASH_MISMATCH,
                detail = "missing_qcom_dex"
            )
        }
        return FrameRifeValidationResult(
            valid = true,
            state = FrameRifeProviderState.READY
        )
    }
}

/**
 * RIFE 插件原子边界校验器（`host.media.frame_interpolation`）：
 * - 验证官方签名、支持 ABI、Media Java Binding (`DEX`)、`libmeguviz_media_rife_ncnn.so` 与 RIFE 模型同源同 ABI；
 * - 拒绝将 QCOM 库（`libmeguviz_qcom_motion.so` / `libbil_frame_window.so`）混入 RIFE ABI 载荷；
 * - 校验证书绑定与 ClassLoader 所有者一致性（`attachAlreadyLoaded` 与 Media Binding 不一致即 `CLASSLOADER_MISMATCH`）。
 */
internal object FrameRifeAtomicValidator {
    private val SUPPORTED_ABIS = setOf("arm64-v8a", "armeabi-v7a")

    fun validateBundle(
        bundle: VerifiedBilpBundle,
        runtimeAbi: String?,
        expectedAttachOwnerLoader: ClassLoader? = null,
        actualMediaBindingLoader: ClassLoader? = null
    ): FrameRifeValidationResult {
        val normalizedAbi = runtimeAbi?.trim()?.takeIf { it.isNotEmpty() }
        if (normalizedAbi == null || normalizedAbi !in SUPPORTED_ABIS) {
            return FrameRifeValidationResult(
                valid = false,
                state = FrameRifeProviderState.ABI_UNSUPPORTED,
                detail = "unsupported_abi:$runtimeAbi"
            )
        }
        if (bundle.trustOrigin != PluginTrustOrigin.OFFICIAL_SIGNED) {
            return FrameRifeValidationResult(
                valid = false,
                state = FrameRifeProviderState.HASH_MISMATCH,
                detail = "untrusted_origin:${bundle.trustOrigin}"
            )
        }
        val payloadIndex = bundle.payloadIndex ?: return FrameRifeValidationResult(
            valid = false,
            state = FrameRifeProviderState.HASH_MISMATCH,
            detail = "missing_payload_index"
        )
        val capEntries = payloadIndex.entries.filter { it.capabilityId == CAPABILITY_FRAME_INTERPOLATION }
        if (capEntries.isEmpty()) {
            return FrameRifeValidationResult(
                valid = false,
                state = FrameRifeProviderState.HASH_MISMATCH,
                detail = "missing_frame_interpolation_capability"
            )
        }
        if (capEntries.any {
                val file = it.path.substringAfterLast('/')
                file == QCOM_SO_NAME || file == FRAME_WINDOW_SO_NAME
            }
        ) {
            return FrameRifeValidationResult(
                valid = false,
                state = FrameRifeProviderState.HASH_MISMATCH,
                detail = "qcom_library_mixed_into_rife_payload"
            )
        }

        val selected = payloadIndex.entriesFor(CAPABILITY_FRAME_INTERPOLATION, normalizedAbi)
        if (selected.any { it.kind == BilpPayloadKind.NATIVE_LIB && it.abi != normalizedAbi }) {
            return FrameRifeValidationResult(
                valid = false,
                state = FrameRifeProviderState.HASH_MISMATCH,
                detail = "abi_mix_detected"
            )
        }
        val hasRifeSo = selected.any {
            it.kind == BilpPayloadKind.NATIVE_LIB && it.path.substringAfterLast('/') == RIFE_SO_NAME
        }
        if (!hasRifeSo) {
            return FrameRifeValidationResult(
                valid = false,
                state = FrameRifeProviderState.HASH_MISMATCH,
                detail = "missing_rife_so:$normalizedAbi"
            )
        }
        val hasMediaDex = selected.any { it.kind == BilpPayloadKind.DEX }
        if (!hasMediaDex) {
            return FrameRifeValidationResult(
                valid = false,
                state = FrameRifeProviderState.HASH_MISMATCH,
                detail = "missing_media_dex"
            )
        }
        val models = selected.filter { it.kind == BilpPayloadKind.MODEL_ASSET }
        if (models.any { FrameModelSpec.isLegacyV46ModelEntry(it.size, it.sha256) }) {
            return FrameRifeValidationResult(
                valid = false,
                state = FrameRifeProviderState.PLUGIN_UPDATE_REQUIRED,
                detail = "legacy_v46_model_requires_plugin_update:versionCode=${bundle.manifest.versionCode},min=$MIN_RIFE_V422_PLUGIN_VERSION_CODE"
            )
        }
        val hasParam = models.any {
            val file = it.path.substringAfterLast('/').lowercase()
            file.contains("param") || file.endsWith(".param")
        }
        val hasWeights = models.any {
            val file = it.path.substringAfterLast('/').lowercase()
            file.contains("weights") || file.endsWith(".bin")
        }
        if (!hasParam || !hasWeights) {
            return FrameRifeValidationResult(
                valid = false,
                state = FrameRifeProviderState.HASH_MISMATCH,
                detail = "incomplete_rife_model_assets"
            )
        }
        if (expectedAttachOwnerLoader != null &&
            actualMediaBindingLoader != null &&
            expectedAttachOwnerLoader !== actualMediaBindingLoader
        ) {
            return FrameRifeValidationResult(
                valid = false,
                state = FrameRifeProviderState.CLASSLOADER_MISMATCH,
                detail = "attach_owner_classloader_mismatch"
            )
        }
        return FrameRifeValidationResult(
            valid = true,
            state = FrameRifeProviderState.READY
        )
    }
}

internal interface FrameRifePluginProvider {
    val state: FrameRifeProviderState
    val materializeCount: Int
    val qcomMaterializeCount: Int get() = 0
    val isPluginEnabled: Boolean get() = state != FrameRifeProviderState.DISABLED
    fun qcomStatus(): FrameRifeProviderState =
        if (qcomFactoryOrNull() != null) FrameRifeProviderState.READY else state
    fun lastQcomError(): String? = null
    fun prepare(runtimeAbi: String?): FrameRifeProviderState
    fun prepareQcom(runtimeAbi: String?): PluginFrameQcomFactory? = null
    fun qcomFactoryOrNull(): PluginFrameQcomFactory? = null
    fun prepareRifeFactory(runtimeAbi: String?): PluginFrameRifeFactory? = null
    fun rifeFactoryOrNull(): PluginFrameRifeFactory? = null
    fun preparedRifeModelFiles(): Pair<File, File>? = null
    fun preparedRifeNativeDir(): File? = null
}

internal class BilpRifePluginProvider(
    private val bundle: VerifiedBilpBundle,
    private val packageFile: File,
    pluginCacheRoot: File,
    private val enabled: Boolean = true,
    private val enforcePosixPermissions: Boolean = true,
    private val dexStagingRoot: File? = null,
    private val expectedAttachOwnerLoader: ClassLoader? = null,
    private val bindingLoaderResolver: ((MaterializeResult) -> ClassLoader?)? = null,
    private val onPrepareLoaded: ((MaterializeResult, ClassLoader) -> Unit)? = null
) : FrameRifePluginProvider {

    private val lock = Any()
    private val qcomLock = Any()
    private val sharedNativeStore = SharedNativeLibraryStore(File(pluginCacheRoot, "shared_native"))
    private val materializer = LazyPayloadMaterializer(
        rootDir = File(pluginCacheRoot, "rife_frame_plugin"),
        sharedNativeStore = sharedNativeStore
    )
    private val prepareCounter = AtomicInteger(0)
    private val qcomPrepareCounter = AtomicInteger(0)

    @Volatile
    private var currentState: FrameRifeProviderState =
        if (enabled) FrameRifeProviderState.NOT_INSTALLED else FrameRifeProviderState.DISABLED

    @Volatile
    private var currentQcomState: FrameRifeProviderState =
        if (enabled) FrameRifeProviderState.NOT_INSTALLED else FrameRifeProviderState.DISABLED

    @Volatile
    private var lastQcomErrorReason: String? = null

    @Volatile
    private var restartLocked = false

    @Volatile
    private var qcomRestartLocked = false

    @Volatile
    private var cachedQcomFactory: PluginFrameQcomFactory? = null

    @Volatile
    private var cachedRifeFactory: PluginFrameRifeFactory? = null

    @Volatile
    private var cachedRifeModelFiles: Pair<File, File>? = null

    @Volatile
    private var cachedRifeNativeDir: File? = null

    override val state: FrameRifeProviderState
        get() = currentState

    override val materializeCount: Int
        get() = prepareCounter.get()

    override val qcomMaterializeCount: Int
        get() = qcomPrepareCounter.get()

    override val isPluginEnabled: Boolean
        get() = enabled

    override fun qcomStatus(): FrameRifeProviderState = when {
        !enabled -> FrameRifeProviderState.DISABLED
        qcomRestartLocked -> FrameRifeProviderState.RESTART_REQUIRED
        else -> currentQcomState
    }

    override fun lastQcomError(): String? = lastQcomErrorReason

    override fun qcomFactoryOrNull(): PluginFrameQcomFactory? =
        if (!enabled || qcomRestartLocked) null else cachedQcomFactory

    override fun rifeFactoryOrNull(): PluginFrameRifeFactory? = cachedRifeFactory

    override fun preparedRifeModelFiles(): Pair<File, File>? = cachedRifeModelFiles

    override fun preparedRifeNativeDir(): File? = cachedRifeNativeDir

    override fun prepareQcom(runtimeAbi: String?): PluginFrameQcomFactory? =
        StartupTrace.measure("plugin.prewarm.qcom") { prepareQcomBackend(runtimeAbi) }

    private fun recordQcomFailure(stage: String, err: Throwable) {
        val linkage = findLinkageErrorInCauseChain(err)
        if (linkage != null) {
            qcomRestartLocked = true
            currentQcomState = FrameRifeProviderState.RESTART_REQUIRED
            lastQcomErrorReason = "$stage:${linkage.javaClass.simpleName}"
        } else {
            lastQcomErrorReason = "$stage:${err.javaClass.simpleName}"
        }
    }

    private fun prepareQcomBackend(runtimeAbi: String?): PluginFrameQcomFactory? {
        if (!enabled) {
            currentQcomState = FrameRifeProviderState.DISABLED
            return null
        }
        if (qcomRestartLocked) {
            currentQcomState = FrameRifeProviderState.RESTART_REQUIRED
            return null
        }
        cachedQcomFactory?.let { return it }
        synchronized(qcomLock) {
            if (!enabled) {
                currentQcomState = FrameRifeProviderState.DISABLED
                return null
            }
            if (qcomRestartLocked) {
                currentQcomState = FrameRifeProviderState.RESTART_REQUIRED
                return null
            }
            cachedQcomFactory?.let { return it }

            val preValidation = FrameQcomAtomicValidator.validateBundle(bundle, runtimeAbi)
            if (!preValidation.valid) {
                currentQcomState = preValidation.state
                lastQcomErrorReason = "qcom_validate:${preValidation.state.name.lowercase(Locale.ROOT)}"
                return null
            }

            currentQcomState = FrameRifeProviderState.PREPARING
            qcomPrepareCounter.incrementAndGet()
            val materialized = materializer.prepareCapability(
                packageFile = packageFile,
                bundle = bundle,
                capabilityId = CAPABILITY_FRAME_QCOM,
                runtimeAbi = runtimeAbi,
                enforcePosixPermissions = enforcePosixPermissions
            )
            if (materialized.status != MaterializeStatus.READY) {
                currentQcomState = when (materialized.status) {
                    MaterializeStatus.ABI_UNSUPPORTED -> FrameRifeProviderState.ABI_UNSUPPORTED
                    MaterializeStatus.HASH_MISMATCH -> FrameRifeProviderState.HASH_MISMATCH
                    MaterializeStatus.RESTART_REQUIRED -> {
                        qcomRestartLocked = true
                        FrameRifeProviderState.RESTART_REQUIRED
                    }
                    else -> FrameRifeProviderState.FAILED
                }
                lastQcomErrorReason = "qcom_materialize:${materialized.status.name.lowercase(Locale.ROOT)}"
                return null
            }

            return try {
                val bridge = PluginApiBridgeClassLoader(
                    moduleApiParent = checkNotNull(BilpRifePluginProvider::class.java.classLoader)
                )
                val qcomLoader = PluginClassLoaderFactory.createCapabilityClassLoader(
                    pluginId = bundle.manifest.id,
                    versionCode = bundle.manifest.versionCode,
                    packageSha256 = bundle.packageSha256,
                    capabilityId = CAPABILITY_FRAME_QCOM,
                    dexFiles = materialized.dexFiles,
                    nativeSearchDir = materialized.nativeSearchDir,
                    parent = bridge,
                    dexStagingRoot = dexStagingRoot ?: materialized.capabilityDir,
                    enforcePosixPermissions = enforcePosixPermissions
                )
                val nativeEntries = bundle.payloadIndex
                    ?.entriesFor(CAPABILITY_FRAME_QCOM, runtimeAbi)
                    ?.filter { it.kind == BilpPayloadKind.NATIVE_LIB }
                    .orEmpty()
                val cls = checkNotNull(KavaMemberLookup.classOrNull(qcomLoader, QCOM_FACTORY_CLASS)) {
                    "Missing $QCOM_FACTORY_CLASS"
                }
                val rawFactory = cls.getDeclaredConstructor().newInstance() as? PluginFrameQcomFactory
                    ?: error("$QCOM_FACTORY_CLASS does not implement PluginFrameQcomFactory")
                val factory = TrackingPluginFrameQcomFactory(
                    delegate = rawFactory,
                    runtimeAbi = runtimeAbi,
                    nativeEntries = nativeEntries
                )
                cachedQcomFactory = factory
                currentQcomState = FrameRifeProviderState.READY
                lastQcomErrorReason = null
                factory
            } catch (err: Throwable) {
                recordQcomFailure("qcom_prepare", err)
                if (!qcomRestartLocked) {
                    currentQcomState = FrameRifeProviderState.FAILED
                }
                null
            }
        }
    }

    /**
     * 按 `.so` 精确分账延迟登记原生加载状态，避免工厂实例化阶段提前污染进程级 native 登记表。
     */
    private inner class TrackingPluginFrameQcomFactory(
        private val delegate: PluginFrameQcomFactory,
        private val runtimeAbi: String?,
        private val nativeEntries: List<BilpPayloadEntry>
    ) : PluginFrameQcomFactory {
        private val windowLibMarked = AtomicBoolean(false)
        private val qcomLibMarked = AtomicBoolean(false)

        private fun markSoLoadedOnce(soName: String, marked: AtomicBoolean) {
            if (!marked.compareAndSet(false, true)) return
            val lib = nativeEntries.firstOrNull { it.path.substringAfterLast('/') == soName }
            if (lib != null) {
                materializer.markNativeLoaded(
                    pluginId = bundle.manifest.id,
                    capabilityId = CAPABILITY_FRAME_QCOM,
                    runtimeAbi = runtimeAbi,
                    soName = soName,
                    sha256 = lib.sha256
                )
            }
            MediaPluginUiStatus.noteLocalNativeLoaded(bundle.packageSha256)
        }

        override fun probeSurfaceExtent(surface: Any): IntArray? = try {
            delegate.probeSurfaceExtent(surface)?.also {
                markSoLoadedOnce(FRAME_WINDOW_SO_NAME, windowLibMarked)
            }
        } catch (err: Throwable) {
            recordQcomFailure("qcom_extent", err)
            throw err
        }

        override fun probeGpuCapabilities(): Long = try {
            delegate.probeGpuCapabilities().also {
                // probeGpuCapabilities 正常返回（含 0L/1L）即表明 libbil_frame_window.so 已绑定至当前 ClassLoader。
                markSoLoadedOnce(FRAME_WINDOW_SO_NAME, windowLibMarked)
            }
        } catch (err: Throwable) {
            recordQcomFailure("qcom_gpu_probe", err)
            throw err
        }

        override fun isQcomAvailable(): Boolean = try {
            delegate.isQcomAvailable().also { available ->
                if (available) {
                    markSoLoadedOnce(QCOM_SO_NAME, qcomLibMarked)
                }
            }
        } catch (err: Throwable) {
            recordQcomFailure("qcom_available", err)
            throw err
        }

        override fun openQcomWindow(
            width: Int,
            height: Int,
            asyncReadback: Boolean,
            useAhb: Boolean
        ): PluginFrameWindowBackend = try {
            delegate.openQcomWindow(width, height, asyncReadback, useAhb).also {
                markSoLoadedOnce(QCOM_SO_NAME, qcomLibMarked)
            }
        } catch (err: Throwable) {
            recordQcomFailure("qcom_open_window", err)
            throw err
        }
    }

    override fun prepareRifeFactory(runtimeAbi: String?): PluginFrameRifeFactory? {
        if (prepare(runtimeAbi) != FrameRifeProviderState.READY) return null
        return cachedRifeFactory
    }

    override fun prepare(runtimeAbi: String?): FrameRifeProviderState =
        StartupTrace.measure("plugin.prewarm.rife") { prepareRifeBackend(runtimeAbi) }

    private fun prepareRifeBackend(runtimeAbi: String?): FrameRifeProviderState {
        if (!enabled) {
            currentState = FrameRifeProviderState.DISABLED
            return currentState
        }
        if (restartLocked) {
            currentState = FrameRifeProviderState.RESTART_REQUIRED
            return currentState
        }
        synchronized(lock) {
            if (!enabled) {
                currentState = FrameRifeProviderState.DISABLED
                return currentState
            }
            if (restartLocked) {
                currentState = FrameRifeProviderState.RESTART_REQUIRED
                return currentState
            }
            if (currentState == FrameRifeProviderState.READY) {
                return FrameRifeProviderState.READY
            }

            val preValidation = FrameRifeAtomicValidator.validateBundle(
                bundle = bundle,
                runtimeAbi = runtimeAbi
            )
            if (!preValidation.valid) {
                currentState = preValidation.state
                return currentState
            }

            currentState = FrameRifeProviderState.PREPARING
            prepareCounter.incrementAndGet()
            val materialized = materializer.prepareCapability(
                packageFile = packageFile,
                bundle = bundle,
                capabilityId = CAPABILITY_FRAME_INTERPOLATION,
                runtimeAbi = runtimeAbi,
                enforcePosixPermissions = enforcePosixPermissions
            )
            if (materialized.status != MaterializeStatus.READY) {
                currentState = when (materialized.status) {
                    MaterializeStatus.ABI_UNSUPPORTED -> FrameRifeProviderState.ABI_UNSUPPORTED
                    MaterializeStatus.HASH_MISMATCH -> FrameRifeProviderState.HASH_MISMATCH
                    MaterializeStatus.RESTART_REQUIRED -> {
                        restartLocked = true
                        FrameRifeProviderState.RESTART_REQUIRED
                    }
                    else -> FrameRifeProviderState.FAILED
                }
                return currentState
            }

            var enteredNativeInit = false
            return try {
                val createdLoader = bindingLoaderResolver?.invoke(materialized) ?: run {
                    val bridge = PluginApiBridgeClassLoader(
                        moduleApiParent = checkNotNull(BilpRifePluginProvider::class.java.classLoader)
                    )
                    PluginClassLoaderFactory.createCapabilityClassLoader(
                        pluginId = bundle.manifest.id,
                        versionCode = bundle.manifest.versionCode,
                        packageSha256 = bundle.packageSha256,
                        capabilityId = CAPABILITY_FRAME_INTERPOLATION,
                        dexFiles = materialized.dexFiles,
                        nativeSearchDir = materialized.nativeSearchDir,
                        parent = bridge,
                        dexStagingRoot = dexStagingRoot ?: materialized.capabilityDir,
                        enforcePosixPermissions = enforcePosixPermissions
                    )
                }
                val loaderCheck = FrameRifeAtomicValidator.validateBundle(
                    bundle = bundle,
                    runtimeAbi = runtimeAbi,
                    expectedAttachOwnerLoader = expectedAttachOwnerLoader ?: createdLoader,
                    actualMediaBindingLoader = createdLoader
                )
                if (!loaderCheck.valid) {
                    currentState = loaderCheck.state
                    return currentState
                }
                val nativeEntries = bundle.payloadIndex
                    ?.entriesFor(CAPABILITY_FRAME_INTERPOLATION, runtimeAbi)
                    ?.filter { it.kind == BilpPayloadKind.NATIVE_LIB }
                    .orEmpty()
                val paramFile = materialized.assetFiles.entries.firstOrNull { (k, _) ->
                    val lower = k.lowercase()
                    lower.endsWith(".param") || lower.contains("param")
                }?.value
                val weightsFile = materialized.assetFiles.entries.firstOrNull { (k, _) ->
                    val lower = k.lowercase()
                    lower.endsWith(".bin") || lower.contains("weights")
                }?.value
                val createdFactory = if (bindingLoaderResolver == null) {
                    val cls = checkNotNull(KavaMemberLookup.classOrNull(createdLoader, RIFE_FACTORY_CLASS)) {
                        "Missing $RIFE_FACTORY_CLASS"
                    }
                    cls.getDeclaredConstructor().newInstance() as? PluginFrameRifeFactory
                        ?: error("$RIFE_FACTORY_CLASS does not implement PluginFrameRifeFactory")
                } else null
                onPrepareLoaded?.invoke(materialized, createdLoader)
                enteredNativeInit = true
                for (lib in nativeEntries) {
                    materializer.markNativeLoaded(
                        pluginId = bundle.manifest.id,
                        capabilityId = CAPABILITY_FRAME_INTERPOLATION,
                        runtimeAbi = runtimeAbi,
                        soName = lib.path.substringAfterLast('/'),
                        sha256 = lib.sha256
                    )
                }
                if (nativeEntries.isNotEmpty()) {
                    MediaPluginUiStatus.noteLocalNativeLoaded(bundle.packageSha256)
                }
                if (paramFile != null && weightsFile != null) {
                    cachedRifeModelFiles = paramFile to weightsFile
                }
                cachedRifeNativeDir = materialized.nativeSearchDir
                if (createdFactory != null) {
                    cachedRifeFactory = createdFactory
                }
                currentState = FrameRifeProviderState.READY
                currentState
            } catch (_: Throwable) {
                currentState = if (enteredNativeInit) {
                    restartLocked = true
                    FrameRifeProviderState.RESTART_REQUIRED
                } else {
                    FrameRifeProviderState.FAILED
                }
                currentState
            }
        }
    }

    companion object {
        internal const val QCOM_FACTORY_CLASS = "com.bilab.plugin.frame.rife.FrameQcomPluginFactory"
        internal const val RIFE_FACTORY_CLASS = "com.bilab.plugin.frame.rife.FrameRifePluginFactory"
        private const val MAX_CAUSE_CHAIN_DEPTH = 8

        internal fun findLinkageErrorInCauseChain(error: Throwable): LinkageError? {
            var current: Throwable? = error
            var depth = 0
            while (current != null && depth < MAX_CAUSE_CHAIN_DEPTH) {
                if (current is LinkageError) return current
                val next = current.cause
                if (next === current) break
                current = next
                depth++
            }
            return null
        }
    }
}

/**
 * 插帧官方 `.bilp v2` 插件桥接单例：
 * - 主 APK 不再内嵌 `libmeguviz_media_rife_ncnn.so`、`libmeguviz_qcom_motion.so` 或 `libbil_frame_window.so`；
 * - QCOM 与窗口几何能力通过 `prepareQcom` 独立按需物化；RIFE 与权重仅在 RIFE 路由选中时物化。
 */
internal object FrameInterpolationProviderBridge {
    @Volatile
    private var provider: FrameRifePluginProvider? = null

    @Volatile
    private var bootstrapSettled = false

    @Volatile
    private var bootstrapUnavailable = false

    @Volatile
    private var deferredReprobe: (() -> Unit)? = null

    private val listeners = CopyOnWriteArraySet<(FrameRifePluginProvider?) -> Unit>()

    fun install(provider: FrameRifePluginProvider?) {
        this.provider = provider
        if (provider != null) {
            bootstrapUnavailable = false
            deferredReprobe = null
        }
        val snapshot = listeners.toList()
        for (listener in snapshot) {
            runCatching { listener(provider) }
        }
    }

    fun isBootstrapSettled(): Boolean = bootstrapSettled

    fun isBootstrapUnavailable(): Boolean = bootstrapUnavailable && provider == null

    fun registerDeferredReprobe(action: (() -> Unit)?) {
        deferredReprobe = action
    }

    fun requestDeferredReprobe(): Boolean {
        if (provider != null || !bootstrapUnavailable) return false
        val action = deferredReprobe ?: return false
        return runCatching {
            action()
            true
        }.getOrDefault(false)
    }

    fun markBootstrapSettled() = markBootstrapSettled(unavailable = false)

    fun markBootstrapSettled(unavailable: Boolean) {
        bootstrapUnavailable = unavailable && provider == null
        bootstrapSettled = true
        val active = provider
        val snapshot = listeners.toList()
        for (listener in snapshot) {
            runCatching { listener(active) }
        }
    }

    fun activeProvider(): FrameRifePluginProvider? = provider

    fun addListener(listener: (FrameRifePluginProvider?) -> Unit) {
        listeners += listener
    }

    fun removeListener(listener: (FrameRifePluginProvider?) -> Unit) {
        listeners -= listener
    }

    fun isPluginInstalled(): Boolean = provider != null

    fun qcomFactory(): PluginFrameQcomFactory? = provider?.qcomFactoryOrNull()

    fun prepareQcom(runtimeAbi: String? = ModuleNativeLoader.runtimeAbi()): PluginFrameQcomFactory? =
        provider?.prepareQcom(runtimeAbi)

    fun rifeFactory(): PluginFrameRifeFactory? = provider?.rifeFactoryOrNull()

    fun prepareRifeFactory(runtimeAbi: String? = ModuleNativeLoader.runtimeAbi()): PluginFrameRifeFactory? =
        provider?.prepareRifeFactory(runtimeAbi)

    fun preparedRifeModelFiles(): Pair<File, File>? = provider?.preparedRifeModelFiles()

    fun preparedRifeNativeDir(): File? = provider?.preparedRifeNativeDir()

    fun rgbaToRgb(rgba: ByteBuffer, width: Int, height: Int, rgbOut: ByteBuffer, stride: Int): Int =
        rifeFactory()?.rgbaToRgb(rgba, width, height, rgbOut, stride) ?: -1

    fun isDuplicate(previous: ByteBuffer, current: ByteBuffer, width: Int, height: Int, stride: Int): Boolean =
        rifeFactory()?.isDuplicate(previous, current, width, height, stride) == true

    fun analyzeScene(left: ByteBuffer, right: ByteBuffer, width: Int, height: Int, stride: Int): Int =
        rifeFactory()?.analyzeScene(left, right, width, height, stride) ?: -1

    fun discardPreparedAhbAsync() {
        runCatching { rifeFactory()?.discardPreparedAhbAsync() }
    }

    fun status(): String {
        val active = provider ?: return "not_installed"
        return when (active.state) {
            FrameRifeProviderState.NOT_INSTALLED -> "not_installed"
            FrameRifeProviderState.DISABLED -> "disabled"
            FrameRifeProviderState.PREPARING -> "preparing"
            FrameRifeProviderState.READY -> "ready"
            FrameRifeProviderState.ABI_UNSUPPORTED -> "unsupported_abi"
            FrameRifeProviderState.HASH_MISMATCH -> "hash_mismatch"
            FrameRifeProviderState.PLUGIN_UPDATE_REQUIRED -> "plugin_update_required"
            FrameRifeProviderState.CLASSLOADER_MISMATCH -> "classloader_mismatch"
            FrameRifeProviderState.RESTART_REQUIRED -> "restart_required"
            FrameRifeProviderState.FAILED -> "runtime_failed"
        }
    }

    fun reset() {
        provider = null
        bootstrapSettled = false
        bootstrapUnavailable = false
        deferredReprobe = null
        listeners.clear()
    }

    fun resetForTest() = reset()
}

/**
 * `QCOM -> RIFE` 严格 `ONE_OF` 备选路由协调器：
 * - `QCOM` 成功时零 RIFE 解压、零物化（`rifePrepared = false`）；
 * - `QCOM` 失败或被策略排除且允许 `RIFE` 时，才按需触发当前 ABI 的 RIFE 插件物化；
 * - 插件缺失时不伪造开启状态，明确返回 `ORIGINAL_NOT_INSTALLED`。
 */
internal object FrameRouteSelectionCoordinator {
    enum class SelectedRoute {
        QCOM,
        RIFE_PLUGIN,
        ORIGINAL_NOT_INSTALLED,
        ORIGINAL_FAILED
    }

    data class RouteSelectionOutcome(
        val route: SelectedRoute,
        val rifePrepared: Boolean,
        val rifeState: FrameRifeProviderState?
    )

    fun selectRoute(
        strategy: FramePlaybackRoutes.Strategy,
        tryQcom: () -> Boolean,
        runtimeAbi: String?,
        rifeProvider: FrameRifePluginProvider?,
        requireRifePlugin: Boolean = true
    ): RouteSelectionOutcome {
        if (strategy.allowsQcom && tryQcom()) {
            return RouteSelectionOutcome(
                route = SelectedRoute.QCOM,
                rifePrepared = false,
                rifeState = null
            )
        }
        if (!strategy.allowsRife) {
            return RouteSelectionOutcome(
                route = SelectedRoute.ORIGINAL_FAILED,
                rifePrepared = false,
                rifeState = null
            )
        }
        if (rifeProvider == null) {
            return RouteSelectionOutcome(
                route = if (requireRifePlugin) SelectedRoute.ORIGINAL_NOT_INSTALLED else SelectedRoute.ORIGINAL_FAILED,
                rifePrepared = false,
                rifeState = if (requireRifePlugin) FrameRifeProviderState.NOT_INSTALLED else null
            )
        }
        val beforeCount = rifeProvider.materializeCount
        val state = rifeProvider.prepare(runtimeAbi)
        val prepared = rifeProvider.materializeCount > beforeCount || state == FrameRifeProviderState.READY
        return if (state == FrameRifeProviderState.READY) {
            RouteSelectionOutcome(
                route = SelectedRoute.RIFE_PLUGIN,
                rifePrepared = prepared,
                rifeState = state
            )
        } else {
            RouteSelectionOutcome(
                route = SelectedRoute.ORIGINAL_FAILED,
                rifePrepared = prepared,
                rifeState = state
            )
        }
    }
}

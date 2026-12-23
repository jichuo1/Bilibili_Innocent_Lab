// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.audio

import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.audio.assets.AudioAssetSpec
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.container.BilpPayloadKind
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.container.VerifiedBilpBundle
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.sandbox.EligibleSharedRuntimeGroup
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.sandbox.LazyPayloadMaterializer
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.sandbox.MaterializeResult
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.sandbox.MaterializeStatus
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.sandbox.PluginApiBridgeClassLoader
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.sandbox.PluginClassLoaderFactory
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.sandbox.SharedNativeLibraryStore
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.sandbox.SharedPluginRuntimeRegistry
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.state.PluginTrustOrigin
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.KavaMemberLookup
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.ModuleNativeLoader
import com.bilab.plugin.api.spi.PluginAudioSpeechFactory
import com.bilab.plugin.api.spi.PluginSpeechModel
import io.github.jichuo1.meguviz.memory.android.ManagedMemoryDomain
import java.io.File
import java.nio.ByteBuffer
import java.nio.file.Files
import java.util.WeakHashMap
import java.util.concurrent.CopyOnWriteArraySet

internal const val OFFICIAL_AUDIO_ORT_PLUGIN_ID = "com.bilab.plugin.audio.ort"
internal const val CAPABILITY_AUDIO_ORT = "host.media.audio_ort"

internal enum class AudioOrtProviderState {
    NOT_INSTALLED,
    DISABLED,
    PREPARING,
    READY,
    ABI_UNSUPPORTED,
    HASH_MISMATCH,
    RESTART_REQUIRED,
    FAILED
}

internal enum class AudioMemoryMode {
    MGMEM_MANAGED,
    DIRECT_BUFFER_FALLBACK
}

/**
 * 音频插件内存分配器：优先使用核心共享 `mgmem` (`ManagedMemoryDomain`) 能力；
 * 缺失时回退到 `ByteBuffer.allocateDirect`，绝不在插件包内重复携带同名 `libmgmem.so`。
 */
internal object AudioMemoryAllocator {
    private const val ALIGNMENT = 64L
    private const val SKIP_NATIVE_LOAD_PROP = "io.github.jichuo1.meguviz.memory.skipNativeLoad"

    fun isMgmemAvailable(): Boolean = runCatching {
        ModuleNativeLoader.load("mgmem")
        ModuleNativeLoader.load("mgmem_pressure_jni")
        System.setProperty(SKIP_NATIVE_LOAD_PROP, "true")
        true
    }.getOrDefault(false)

    fun allocate(
        bytes: Int,
        managedAvailable: () -> Boolean = ::isMgmemAvailable,
        onManaged: ((Int) -> ByteBuffer?)? = null
    ): Pair<ByteBuffer, AudioMemoryMode> {
        require(bytes > 0) { "Allocation size must be positive: $bytes" }
        if (managedAvailable()) {
            val managedBuffer = runCatching {
                onManaged?.invoke(bytes) ?: run {
                    ManagedMemoryDomain.system(((bytes + ALIGNMENT - 1) / ALIGNMENT) * ALIGNMENT).use { domain ->
                        var out: ByteBuffer? = null
                        domain.allocate(bytes.toLong(), ALIGNMENT).use { owner ->
                            owner.borrowWrite().use { lease ->
                                lease.withDirectBuffer { buf ->
                                    val copy = ByteBuffer.allocateDirect(bytes)
                                    val dup = buf.duplicate()
                                    dup.limit(bytes)
                                    copy.put(dup)
                                    copy.rewind()
                                    out = copy
                                }
                            }
                        }
                        out
                    }
                }
            }.getOrNull()
            if (managedBuffer != null) {
                return managedBuffer to AudioMemoryMode.MGMEM_MANAGED
            }
        }
        return ByteBuffer.allocateDirect(bytes) to AudioMemoryMode.DIRECT_BUFFER_FALLBACK
    }
}

internal data class AudioOrtValidationResult(
    val valid: Boolean,
    val state: AudioOrtProviderState,
    val detail: String = ""
)

/**
 * 音频 ORT 官方插件原子边界校验器：
 * 要求官方签名、支持 ABI、`libonnxruntime.so` + `libonnxruntime4j_jni.so` + `gtcrn-dns3.onnx`
 * 与至少一份插件运行时 `DEX` 同源同 ABI，禁止混入不匹配 ABI 或遗漏任一载荷。
 */
internal object AudioOrtAtomicValidator {
    const val LIB_ORT = "libonnxruntime.so"
    const val LIB_ORT_JNI = "libonnxruntime4j_jni.so"
    const val MODEL_NAME = "gtcrn-dns3.onnx"
    private val SUPPORTED_ABIS = setOf("arm64-v8a", "armeabi-v7a")

    fun validateBundle(
        bundle: VerifiedBilpBundle,
        runtimeAbi: String?,
        enforcePinnedSpec: Boolean = false
    ): AudioOrtValidationResult {
        val normalizedAbi = runtimeAbi?.trim()?.takeIf { it.isNotEmpty() }
        if (normalizedAbi == null || normalizedAbi !in SUPPORTED_ABIS) {
            return AudioOrtValidationResult(
                valid = false,
                state = AudioOrtProviderState.ABI_UNSUPPORTED,
                detail = "unsupported_abi:$runtimeAbi"
            )
        }
        if (bundle.trustOrigin != PluginTrustOrigin.OFFICIAL_SIGNED) {
            return AudioOrtValidationResult(
                valid = false,
                state = AudioOrtProviderState.HASH_MISMATCH,
                detail = "untrusted_origin:${bundle.trustOrigin}"
            )
        }
        if (bundle.manifest.id != OFFICIAL_AUDIO_ORT_PLUGIN_ID) {
            return AudioOrtValidationResult(
                valid = false,
                state = AudioOrtProviderState.HASH_MISMATCH,
                detail = "unexpected_plugin_id:${bundle.manifest.id}"
            )
        }
        val payloadIndex = bundle.payloadIndex ?: return AudioOrtValidationResult(
            valid = false,
            state = AudioOrtProviderState.HASH_MISMATCH,
            detail = "missing_payload_index"
        )
        val capEntries = payloadIndex.entries.filter { it.capabilityId == CAPABILITY_AUDIO_ORT }
        if (capEntries.isEmpty()) {
            return AudioOrtValidationResult(
                valid = false,
                state = AudioOrtProviderState.HASH_MISMATCH,
                detail = "missing_audio_ort_capability"
            )
        }
        val selected = payloadIndex.entriesFor(CAPABILITY_AUDIO_ORT, normalizedAbi)
        if (selected.any { it.kind == BilpPayloadKind.NATIVE_LIB && it.abi != normalizedAbi }) {
            return AudioOrtValidationResult(
                valid = false,
                state = AudioOrtProviderState.HASH_MISMATCH,
                detail = "abi_mix_detected"
            )
        }
        if (selected.none { it.kind == BilpPayloadKind.DEX }) {
            return AudioOrtValidationResult(
                valid = false,
                state = AudioOrtProviderState.HASH_MISMATCH,
                detail = "missing_audio_ort_dex"
            )
        }
        val nativeByName = selected
            .filter { it.kind == BilpPayloadKind.NATIVE_LIB }
            .associateBy { it.path.substringAfterLast('/') }
        if (LIB_ORT !in nativeByName || LIB_ORT_JNI !in nativeByName) {
            return AudioOrtValidationResult(
                valid = false,
                state = AudioOrtProviderState.HASH_MISMATCH,
                detail = "incomplete_ort_native_pair:$normalizedAbi"
            )
        }
        val modelEntry = selected.firstOrNull {
            it.kind == BilpPayloadKind.MODEL_ASSET && it.path.substringAfterLast('/') == MODEL_NAME
        } ?: return AudioOrtValidationResult(
            valid = false,
            state = AudioOrtProviderState.HASH_MISMATCH,
            detail = "missing_gtcrn_model"
        )

        if (enforcePinnedSpec) {
            val matchedSet = AudioAssetSpec.compatibleNativeSets.any { nativeSet ->
                val expectedNative = nativeSet[normalizedAbi].orEmpty().associateBy { it.name }
                expectedNative.isNotEmpty() && expectedNative.all { (libName, expected) ->
                    val actual = nativeByName[libName]
                    actual != null &&
                        actual.size == expected.size &&
                        actual.sha256.equals(expected.sha256, ignoreCase = true)
                }
            }
            if (!matchedSet) {
                return AudioOrtValidationResult(
                    valid = false,
                    state = AudioOrtProviderState.HASH_MISMATCH,
                    detail = "pinned_native_hash_mismatch"
                )
            }
            if (modelEntry.size != AudioAssetSpec.model.size ||
                !modelEntry.sha256.equals(AudioAssetSpec.model.sha256, ignoreCase = true)
            ) {
                return AudioOrtValidationResult(
                    valid = false,
                    state = AudioOrtProviderState.HASH_MISMATCH,
                    detail = "pinned_model_hash_mismatch"
                )
            }
        }
        return AudioOrtValidationResult(
            valid = true,
            state = AudioOrtProviderState.READY
        )
    }
}

internal interface AudioSpeechPluginProvider {
    val state: AudioOrtProviderState
    fun currentModel(): AudioSpeechModel? = null
    fun prepare(
        hostCodeCache: File,
        runtimeAbi: String?,
        log: (String, String) -> Unit = { _, _ -> }
    ): AudioOrtProviderState

    fun acquire(holder: Any): AudioSpeechModel?
    fun release(holder: Any)
    fun releaseIfIdle(): Boolean
}

/**
 * 基于已验签官方 `.bilp v2` 的 ORT 语音模型提供者：
 * - 使用独立的插件物化缓存目录；
 * - 首次需要时仅物化当前运行 ABI 的插件 DEX、ORT 双库与 GTCRN 模型；
 * - 通过 `:plugin-api` [PluginAudioSpeechFactory] 在隔离 ClassLoader 中运行推理；
 * - 原生初始化阶段失败即锁定为 `RESTART_REQUIRED`。
 */
internal class BilpAudioOrtPluginProvider(
    private val bundle: VerifiedBilpBundle,
    private val packageFile: File,
    pluginCacheRoot: File,
    private val enabled: Boolean = true,
    private val enforcePinnedSpec: Boolean = false,
    private val enforcePosixPermissions: Boolean = true,
    private val dexStagingRoot: File? = null,
    private val managedAvailable: () -> Boolean = AudioMemoryAllocator::isMgmemAvailable,
    private val warmupOnLoad: Boolean = false,
    private val modelLoader: ((MaterializeResult, File?, ByteBuffer) -> AudioSpeechModel)? = null
) : AudioSpeechPluginProvider {

    private class PluginSpeechModelAdapter(
        private val delegate: PluginSpeechModel
    ) : AudioSpeechModel {
        override fun infer(spectrum: FloatArray, caches: Array<FloatArray>): FloatArray =
            delegate.infer(spectrum, caches)

        override fun infer(
            spectrum: FloatArray,
            caches: Array<FloatArray>,
            output: FloatArray
        ): FloatArray = delegate.infer(spectrum, caches, output)

        override fun profile(): LongArray = delegate.profile()

        override fun close() = delegate.close()
    }

    private val lock = Any()
    private val activeHolders = WeakHashMap<Any, Boolean>()
    private val sharedNativeRoot = File(pluginCacheRoot, "shared_native")
    private val sharedNativeStore = SharedNativeLibraryStore(sharedNativeRoot)
    private val materializer = LazyPayloadMaterializer(
        rootDir = File(pluginCacheRoot, "audio_ort_plugin"),
        sharedNativeStore = sharedNativeStore
    )

    @Volatile
    private var currentState: AudioOrtProviderState =
        if (enabled) AudioOrtProviderState.NOT_INSTALLED else AudioOrtProviderState.DISABLED

    @Volatile
    private var readyModel: AudioSpeechModel? = null

    @Volatile
    private var restartLocked: Boolean = false

    override val state: AudioOrtProviderState
        get() = currentState

    override fun currentModel(): AudioSpeechModel? = readyModel

    override fun prepare(
        hostCodeCache: File,
        runtimeAbi: String?,
        log: (String, String) -> Unit
    ): AudioOrtProviderState {
        if (!enabled) {
            currentState = AudioOrtProviderState.DISABLED
            return currentState
        }
        if (restartLocked) {
            currentState = AudioOrtProviderState.RESTART_REQUIRED
            return currentState
        }
        synchronized(lock) {
            if (!enabled) {
                currentState = AudioOrtProviderState.DISABLED
                return currentState
            }
            if (restartLocked) {
                currentState = AudioOrtProviderState.RESTART_REQUIRED
                return currentState
            }
            if (readyModel != null && currentState == AudioOrtProviderState.READY) {
                return AudioOrtProviderState.READY
            }

            val validation = AudioOrtAtomicValidator.validateBundle(bundle, runtimeAbi, enforcePinnedSpec)
            if (!validation.valid) {
                currentState = validation.state
                log("audio_ort_plugin.validate", "state=${validation.state} detail=${validation.detail}")
                return currentState
            }

            currentState = AudioOrtProviderState.PREPARING
            val eligibleGroup = SharedPluginRuntimeRegistry.computeEligibleGroupForCapability(
                storeRoot = sharedNativeRoot,
                packageFile = packageFile,
                bundle = bundle,
                capabilityId = CAPABILITY_AUDIO_ORT,
                runtimeAbi = runtimeAbi
            )
            val materialized = materializer.prepareCapability(
                packageFile = packageFile,
                bundle = bundle,
                capabilityId = CAPABILITY_AUDIO_ORT,
                runtimeAbi = runtimeAbi,
                enforcePosixPermissions = enforcePosixPermissions,
                sharedRuntimeGroupKey = eligibleGroup?.groupKey
            )
            if (materialized.status != MaterializeStatus.READY) {
                currentState = when (materialized.status) {
                    MaterializeStatus.ABI_UNSUPPORTED -> AudioOrtProviderState.ABI_UNSUPPORTED
                    MaterializeStatus.HASH_MISMATCH -> AudioOrtProviderState.HASH_MISMATCH
                    MaterializeStatus.RESTART_REQUIRED -> {
                        restartLocked = true
                        AudioOrtProviderState.RESTART_REQUIRED
                    }
                    else -> AudioOrtProviderState.FAILED
                }
                log("audio_ort_plugin.materialize", "status=${materialized.status} detail=${materialized.detail}")
                return currentState
            }

            val modelFile = materialized.assetFiles.entries
                .firstOrNull { it.key.endsWith(AudioOrtAtomicValidator.MODEL_NAME) }
                ?.value
            if (modelFile == null || !modelFile.isFile) {
                currentState = AudioOrtProviderState.HASH_MISMATCH
                return currentState
            }

            val modelBytes = runCatching { Files.readAllBytes(modelFile.toPath()) }.getOrNull()
            if (modelBytes == null || modelBytes.isEmpty()) {
                currentState = AudioOrtProviderState.HASH_MISMATCH
                return currentState
            }
            val (directBuffer, _) = AudioMemoryAllocator.allocate(
                bytes = modelBytes.size,
                managedAvailable = managedAvailable
            )
            directBuffer.clear()
            directBuffer.put(modelBytes)
            directBuffer.flip()
            val readonlyModel = directBuffer.asReadOnlyBuffer()

            var enteredNativeInit = false
            var loaded: AudioSpeechModel? = null
            return try {
                val nativeEntries = bundle.payloadIndex
                    ?.entriesFor(CAPABILITY_AUDIO_ORT, runtimeAbi)
                    ?.filter { it.kind == BilpPayloadKind.NATIVE_LIB }
                    .orEmpty()
                enteredNativeInit = true
                for (lib in nativeEntries) {
                    materializer.markNativeLoaded(
                        pluginId = bundle.manifest.id,
                        capabilityId = CAPABILITY_AUDIO_ORT,
                        runtimeAbi = runtimeAbi,
                        soName = lib.path.substringAfterLast('/'),
                        sha256 = lib.sha256,
                        sharedRuntimeGroupKey = eligibleGroup?.groupKey
                    )
                }
                val staging = dexStagingRoot ?: materialized.capabilityDir ?: hostCodeCache
                var sharedClUsed = false
                val created = if (modelLoader != null) {
                    modelLoader.invoke(materialized, staging, readonlyModel)
                } else {
                    val (model, usedShared) = instantiateFromPluginDex(
                        materialized = materialized,
                        stagingRoot = staging,
                        modelBuffer = readonlyModel,
                        runtimeAbi = runtimeAbi,
                        eligibleGroup = eligibleGroup
                    )
                    sharedClUsed = usedShared
                    model
                }
                loaded = created
                if (warmupOnLoad) {
                    created.infer(FloatArray(514), arrayOf(FloatArray(16896), FloatArray(96), FloatArray(1056)))
                    val warm = AudioSpeechEnhancer(48000, 2, created)
                    repeat(12000) { warm.process(0.0, 0.0) }
                }
                log(
                    "audio_ort_plugin.ready",
                    "abi=$runtimeAbi extracted=${materialized.extractedEntryCount} reused=${materialized.reusedEntryCount} " +
                        "dedup=${materialized.deduplicatedNativeCount} savedBytes=${materialized.deduplicatedNativeBytes} sharedCl=$sharedClUsed"
                )
                currentState = AudioOrtProviderState.READY
                readyModel = created
                currentState
            } catch (failure: Throwable) {
                runCatching { loaded?.close() }
                currentState = if (enteredNativeInit) {
                    restartLocked = true
                    AudioOrtProviderState.RESTART_REQUIRED
                } else {
                    AudioOrtProviderState.FAILED
                }
                log(
                    "audio_ort_plugin.load_failed",
                    "state=$currentState cause=${failure.javaClass.simpleName}"
                )
                currentState
            }
        }
    }

    private fun instantiateFromPluginDex(
        materialized: MaterializeResult,
        stagingRoot: File,
        modelBuffer: ByteBuffer,
        runtimeAbi: String?,
        eligibleGroup: EligibleSharedRuntimeGroup?
    ): Pair<AudioSpeechModel, Boolean> {
        require(materialized.dexFiles.isNotEmpty()) { "Missing audio_ort DEX files" }
        val nativeDir = checkNotNull(materialized.nativeSearchDir) { "Missing audio_ort nativeSearchDir" }
        val moduleParent = checkNotNull(BilpAudioOrtPluginProvider::class.java.classLoader)
        val (loader, sharedClUsed) = SharedPluginRuntimeRegistry.createCapabilityChildClassLoader(
            storeRoot = sharedNativeRoot,
            packageFile = packageFile,
            bundle = bundle,
            capabilityId = CAPABILITY_AUDIO_ORT,
            runtimeAbi = runtimeAbi,
            materialized = materialized,
            moduleApiParent = moduleParent,
            dexStagingRoot = stagingRoot,
            enforcePosixPermissions = enforcePosixPermissions,
            precomputedEligibleGroup = eligibleGroup
        )
        val factoryCls = checkNotNull(KavaMemberLookup.classOrNull(loader, FACTORY_CLASS)) {
            "Missing $FACTORY_CLASS in plugin DEX"
        }
        val ctor = checkNotNull(KavaMemberLookup.constructorOrNull(factoryCls)) {
            "Missing no-arg constructor on $FACTORY_CLASS"
        }
        val factory = ctor.newInstance() as? PluginAudioSpeechFactory
            ?: error("$FACTORY_CLASS does not implement PluginAudioSpeechFactory")
        return PluginSpeechModelAdapter(factory.openFromBuffer(nativeDir, modelBuffer)) to sharedClUsed
    }

    override fun acquire(holder: Any): AudioSpeechModel? = synchronized(lock) {
        val model = readyModel ?: return null
        activeHolders[holder] = true
        model
    }

    override fun release(holder: Any) {
        synchronized(lock) {
            activeHolders.remove(holder)
        }
    }

    override fun releaseIfIdle(): Boolean {
        if (readyModel == null) return false
        val toClose = synchronized(lock) {
            if (activeHolders.isNotEmpty()) return false
            val current = readyModel ?: return false
            readyModel = null
            if (!restartLocked && enabled) {
                currentState = AudioOrtProviderState.NOT_INSTALLED
            }
            current
        }
        runCatching { toClose.close() }
        return true
    }

    companion object {
        internal const val FACTORY_CLASS = "com.bilab.plugin.audio.ort.AudioOrtPluginFactory"
    }
}

/**
 * 音频插件窄桥接口：
 * - 主 APK 已完全剥离 ORT，`requirePluginProvider` 默认为 `true`；
 * - 无已安装/可用提供者时，明确报告 `"not_installed"` 而不是伪造开启状态；
 * - 支持监听晚到的 `.bilp` Bootstrap 注册，在 `:ijkservice` 等独立进程自动续接准备流程。
 */
internal object AudioSpeechProviderBridge {
    @Volatile
    private var provider: AudioSpeechPluginProvider? = null

    @Volatile
    private var requirePluginProvider: Boolean = true

    private val listeners = CopyOnWriteArraySet<(AudioSpeechPluginProvider?) -> Unit>()

    fun install(provider: AudioSpeechPluginProvider?) {
        this.provider = provider
        for (listener in listeners) {
            runCatching { listener(provider) }
        }
    }

    fun setRequirePluginProvider(required: Boolean) {
        requirePluginProvider = required
    }

    fun isPluginRequired(): Boolean = requirePluginProvider

    fun activeProvider(): AudioSpeechPluginProvider? = provider

    fun addListener(listener: (AudioSpeechPluginProvider?) -> Unit) {
        listeners += listener
    }

    fun removeListener(listener: (AudioSpeechPluginProvider?) -> Unit) {
        listeners -= listener
    }

    fun status(fallbackState: String): String {
        val active = provider
        if (active == null) {
            return if (requirePluginProvider) "not_installed" else fallbackState
        }
        return when (active.state) {
            AudioOrtProviderState.NOT_INSTALLED -> "not_installed"
            AudioOrtProviderState.DISABLED -> "disabled"
            AudioOrtProviderState.PREPARING -> "preparing"
            AudioOrtProviderState.READY -> "ready"
            AudioOrtProviderState.ABI_UNSUPPORTED -> "unsupported_abi"
            AudioOrtProviderState.HASH_MISMATCH -> "hash_mismatch"
            AudioOrtProviderState.RESTART_REQUIRED -> "restart_required"
            AudioOrtProviderState.FAILED -> "runtime_failed"
        }
    }

    fun resetForTest() {
        provider = null
        requirePluginProvider = true
        listeners.clear()
    }
}

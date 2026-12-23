// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.comment

import android.content.Context
import androidx.core.net.toUri
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.OjinjinEngineMode
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.OjinjinFusionScorer
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.OjinjinFusionWeights
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.OjinjinNeuralScore
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.catalog.CoreFeatureConflictCatalog
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.conflict.FeatureSuppressionLease
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.conflict.FeatureSuppressionRegistry
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.container.BilpPayloadKind
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.container.VerifiedBilpBundle
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.sandbox.EligibleSharedRuntimeGroup
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.sandbox.LazyPayloadMaterializer
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.sandbox.MaterializeResult
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.sandbox.MaterializeStatus
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.sandbox.SharedNativeLibraryStore
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.sandbox.SharedPluginRuntimeRegistry
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.state.PluginTrustOrigin
import com.Bilibili_Innocent_Lab.xposedmodule.provider.PluginPayloadProvider
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.KavaMemberLookup
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.ModuleNativeLoader
import com.bilab.plugin.api.model.PluginTier
import com.bilab.plugin.api.spi.PluginCommentBatchScore
import com.bilab.plugin.api.spi.PluginCommentClassifier
import com.bilab.plugin.api.spi.PluginCommentClassifierFactory
import com.bilab.plugin.api.spi.PluginCommentPageItem
import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.security.MessageDigest
import java.util.Collections
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.ZipInputStream

internal const val OFFICIAL_COMMENT_CLASSIFIER_PLUGIN_ID = CoreFeatureConflictCatalog.COMMENT_CLASSIFIER_PLUGIN_ID
internal const val CAPABILITY_CLASSIFIER_RUNTIME = CoreFeatureConflictCatalog.COMMENT_CLASSIFIER_CAPABILITY

internal enum class CommentClassifierProviderState {
    NOT_INSTALLED,
    DISABLED,
    PREPARING,
    MODELS_MISSING,
    READY,
    ABI_UNSUPPORTED,
    HASH_MISMATCH,
    RESTART_REQUIRED,
    FAILED
}

internal interface CommentClassifierPluginProvider {
    val state: CommentClassifierProviderState
    fun isReadyFor(mode: OjinjinEngineMode): Boolean
    fun prepareForMode(
        mode: OjinjinEngineMode,
        hostCodeCache: File,
        runtimeAbi: String?,
        log: (String, String) -> Unit = { _, _ -> }
    ): CommentClassifierProviderState

    fun predictBatch(texts: List<String>, mode: OjinjinEngineMode): PluginCommentBatchScore?
    fun predictPageBatch(items: List<PluginCommentPageItem>, mode: OjinjinEngineMode): PluginCommentBatchScore? =
        predictBatch(items.map { it.text }, mode)
    fun supportsPageContext(mode: OjinjinEngineMode): Boolean =
        CommentPageContextTracker.supportsPageCohortFusion(mode)
    fun lastPredictFailureCause(): String? = null
    fun fusionWeights(tier: String): OjinjinFusionWeights?
    fun releaseIfIdle(): Boolean
}

internal interface CommentModelSource {
    fun fetchModelIndexJson(): String?
    fun openModelZip(modelId: String): InputStream?
}

internal object CommentModelSourceBridge {
    @Volatile
    private var source: CommentModelSource? = null

    fun install(newSource: CommentModelSource?) {
        source = newSource
    }

    fun activeSource(): CommentModelSource? = source

    fun resetForTest() {
        source = null
    }
}

/**
 * 宿主侧只读评论模型数据源：经 [PluginPayloadProvider] 从模块进程按需拉取已下载/导入的模型索引与只读 FD。
 * 宿主 `tv.danmaku.bili` 全程不触网、不写模块存储目录。
 */
internal class ProviderCommentModelSource(
    context: Context
) : CommentModelSource {
    private val appContext = context.applicationContext ?: context

    override fun fetchModelIndexJson(): String? = runCatching {
        val resolver = appContext.contentResolver
        val client = resolver.acquireUnstableContentProviderClient(PluginPayloadProvider.AUTHORITY)
        try {
            if (client != null) {
                client.query(
                    PluginPayloadProvider.COMMENT_MODEL_INDEX_URI,
                    arrayOf(PluginPayloadProvider.COLUMN_MODEL_INDEX_JSON),
                    null,
                    null,
                    null
                )?.use { cursor ->
                    if (!cursor.moveToFirst()) return@runCatching null
                    val idx = cursor.getColumnIndex(PluginPayloadProvider.COLUMN_MODEL_INDEX_JSON)
                    if (idx >= 0) cursor.getString(idx) else null
                }
            } else {
                resolver.query(
                    PluginPayloadProvider.COMMENT_MODEL_INDEX_URI,
                    arrayOf(PluginPayloadProvider.COLUMN_MODEL_INDEX_JSON),
                    null,
                    null,
                    null
                )?.use { cursor ->
                    if (!cursor.moveToFirst()) return@runCatching null
                    val idx = cursor.getColumnIndex(PluginPayloadProvider.COLUMN_MODEL_INDEX_JSON)
                    if (idx >= 0) cursor.getString(idx) else null
                }
            }
        } finally {
            @Suppress("DEPRECATION")
            client?.release()
        }
    }.getOrNull()

    override fun openModelZip(modelId: String): InputStream? = runCatching {
        if (!CommentClassifierModelCatalog.isValidModelId(modelId)) return@runCatching null
        val uri = PluginPayloadProvider.COMMENT_MODEL_URI.buildUpon()
            .appendQueryParameter(PluginPayloadProvider.PARAM_MODEL_ID, modelId)
            .build()
        val resolver = appContext.contentResolver
        val client = resolver.acquireUnstableContentProviderClient(PluginPayloadProvider.AUTHORITY)
        if (client != null) {
            try {
                val pfd = client.openFile(uri, "r") ?: return@runCatching null
                android.os.ParcelFileDescriptor.AutoCloseInputStream(pfd)
            } finally {
                @Suppress("DEPRECATION")
                client.release()
            }
        } else {
            resolver.openFileDescriptor(uri, "r")?.let {
                android.os.ParcelFileDescriptor.AutoCloseInputStream(it)
            }
        }
    }.getOrNull()
}

internal object CommentClassifierAtomicValidator {
    data class ValidationResult(
        val valid: Boolean,
        val state: CommentClassifierProviderState,
        val detail: String = ""
    )

    private val SUPPORTED_ABIS = setOf("arm64-v8a", "armeabi-v7a")

    private val REQUIRED_SO_NAMES = listOf("libonnxruntime.so", "libonnxruntime4j_jni.so")

    private val PINNED_ORT_SO_SETS: List<Map<String, Map<String, Pair<Long, String>>>> = listOf(
        // 1.32.0 (preferred)
        mapOf(
            "arm64-v8a" to mapOf(
                "libonnxruntime.so" to (36307784L to "cdb41e8b7d0e3cb5e000c705e9904979c3b11de6e4614d2e4398e04ae8dcb1bb"),
                "libonnxruntime4j_jni.so" to (122192L to "9fcb6da1a9f6e76949a3a4e5902010d67c3db359b6b3e319b7c3b92c5db2e86e")
            ),
            "armeabi-v7a" to mapOf(
                "libonnxruntime.so" to (25791836L to "082422326f55cf41b97818a319175489cff44aadbc745d629ad30098079c8b55"),
                "libonnxruntime4j_jni.so" to (89588L to "62d0904ed2d3f8e3875542a71ead1018c3f82471ac3ae60eaf5d14162bde61f1")
            )
        ),
        // 1.31.0 (legacy compatible official plugin)
        mapOf(
            "arm64-v8a" to mapOf(
                "libonnxruntime.so" to (34208680L to "8005a741e57117b4d7b476417706c0e9af13cf1b89db47e60f0cbc56e1af91e0"),
                "libonnxruntime4j_jni.so" to (122576L to "5f2f1a99fd9f65fd6271eed825632f4ae5ada95f5cc13d66605888ccb80cdc29")
            ),
            "armeabi-v7a" to mapOf(
                "libonnxruntime.so" to (24182012L to "2a63f9a56b211511209dbf4b5bc143f18d0b365977dd7a0afd57d95c85479af6"),
                "libonnxruntime4j_jni.so" to (89900L to "6cc9816ea72fa290c6b13627412efad178eca031421ac9c367ebf4523b971b3d")
            )
        )
    )

    fun validateBundle(
        bundle: VerifiedBilpBundle,
        runtimeAbi: String?,
        enforcePinnedOrtSpec: Boolean = true
    ): ValidationResult {
        if (bundle.manifest.id != OFFICIAL_COMMENT_CLASSIFIER_PLUGIN_ID) {
            return ValidationResult(false, CommentClassifierProviderState.NOT_INSTALLED, "plugin_id_mismatch")
        }
        if (bundle.manifest.tier != PluginTier.SIGNED_CODE || bundle.trustOrigin != PluginTrustOrigin.OFFICIAL_SIGNED) {
            return ValidationResult(false, CommentClassifierProviderState.NOT_INSTALLED, "unsupported_tier")
        }
        if (bundle.manifest.minApiLevel < 2 || bundle.manifest.requires.none {
                !it.optional && it.capabilityId == CAPABILITY_CLASSIFIER_RUNTIME
            }
        ) {
            return ValidationResult(false, CommentClassifierProviderState.NOT_INSTALLED, "missing_runtime_requirement")
        }
        val normalizedAbi = runtimeAbi?.trim()?.lowercase(Locale.ROOT).orEmpty()
        if (normalizedAbi !in SUPPORTED_ABIS) {
            return ValidationResult(false, CommentClassifierProviderState.ABI_UNSUPPORTED, "unsupported_abi:$normalizedAbi")
        }
        val index = bundle.payloadIndex
            ?: return ValidationResult(false, CommentClassifierProviderState.HASH_MISMATCH, "missing_payload_index")

        val runtimeEntries = index.entriesFor(CAPABILITY_CLASSIFIER_RUNTIME, normalizedAbi)
        if (runtimeEntries.none { it.kind == BilpPayloadKind.DEX }) {
            return ValidationResult(false, CommentClassifierProviderState.HASH_MISMATCH, "missing_runtime_dex")
        }
        val nativeByName = runtimeEntries
            .filter { it.kind == BilpPayloadKind.NATIVE_LIB }
            .associateBy { it.path.substringAfterLast('/') }
        for (soName in REQUIRED_SO_NAMES) {
            if (soName !in nativeByName) {
                return ValidationResult(false, CommentClassifierProviderState.HASH_MISMATCH, "missing_so:$soName")
            }
        }
        if (enforcePinnedOrtSpec) {
            val matchedSet = PINNED_ORT_SO_SETS.any { soSet ->
                val expectedSos = soSet[normalizedAbi].orEmpty()
                expectedSos.isNotEmpty() && expectedSos.all { (soName, expectedSpec) ->
                    val actual = nativeByName[soName]
                    actual != null &&
                        actual.size == expectedSpec.first &&
                        actual.sha256.equals(expectedSpec.second, ignoreCase = true)
                }
            }
            if (!matchedSet) {
                return ValidationResult(false, CommentClassifierProviderState.HASH_MISMATCH, "ort_digest_mismatch")
            }
        }
        return ValidationResult(true, CommentClassifierProviderState.READY)
    }
}

internal fun defaultClassifierThreads(mode: OjinjinEngineMode, availableProcessors: Int): Int {
    if (availableProcessors < 8) return 2
    return when (mode) {
        OjinjinEngineMode.CASCADE, OjinjinEngineMode.NANO, OjinjinEngineMode.LITE, OjinjinEngineMode.PRO -> 4
        else -> if (mode.id.startsWith("ojinjin_") || mode.id.startsWith("ojinjinnet_") ||
            CommentPageContextTracker.isCacV25PlusId(mode.id)
        ) 4 else 2
    }
}

/**
 * 基于薄运行时的统一 `.bilp v2` 评论 AI 模型宿主提供器：
 * - 插件本身仅包含 ONNX Runtime + WordPiece/ByteFallback 分词与双图调度器，零权重打包；
 * - 按 [OjinjinEngineMode] 需求从 [CommentModelSource] 拉取已下载/导入的模型 `.zip` 并经 SHA-256 校验后安全解包到宿主私有缓存；
 * - 若所选模型尚未在模块端下载，则返回 [CommentClassifierProviderState.MODELS_MISSING]，宿主无感继续使用内置 OjinjinRules v2.1 Pro。
 */
internal class BilpCommentClassifierPluginProvider(
    private val bundle: VerifiedBilpBundle,
    private val packageFile: File,
    private val pluginCacheRoot: File,
    private val enabled: Boolean = true,
    private val enforcePinnedOrtSpec: Boolean = false,
    private val enforcePosixPermissions: Boolean = true,
    private val dexStagingRoot: File? = null,
    private val intraOpThreads: Int? = null,
    private val modelSourceLookup: () -> CommentModelSource? = CommentModelSourceBridge::activeSource,
    private val classifierLoader: ((MaterializeResult, File?, Map<String, File>) -> PluginCommentClassifier)? = null,
    private val availableProcessors: Int = Runtime.getRuntime().availableProcessors()
) : CommentClassifierPluginProvider {

    private val lock = Any()
    private val sharedNativeRoot = File(pluginCacheRoot, "shared_native")
    private val sharedNativeStore = SharedNativeLibraryStore(sharedNativeRoot)
    private val materializer = LazyPayloadMaterializer(
        rootDir = File(pluginCacheRoot, "comment_classifier_plugin"),
        sharedNativeStore = sharedNativeStore
    )
    private val modelsExtractRoot = File(pluginCacheRoot, "comment_classifier_models")
    private val preparedModelDirs = LinkedHashMap<String, File>(8)
    private val preparedModeSlots = HashMap<String, Set<String>>(4)
    private val pageContextSupportedModes = HashMap<String, Boolean>(4)
    private val loadedFusionWeights = HashMap<String, OjinjinFusionWeights>(4)

    @Volatile
    private var currentState: CommentClassifierProviderState =
        if (enabled) CommentClassifierProviderState.NOT_INSTALLED else CommentClassifierProviderState.DISABLED

    @Volatile
    private var restartLocked: Boolean = false

    @Volatile
    private var runtimeResult: MaterializeResult? = null

    @Volatile
    private var cachedEligibleGroup: EligibleSharedRuntimeGroup? = null

    @Volatile
    private var cachedSharedClUsed: Boolean = false

    @Volatile
    private var classifierFactory: PluginCommentClassifierFactory? = null

    @Volatile
    private var activeClassifier: PluginCommentClassifier? = null
    @Volatile
    private var activeThreadCount = 0
    @Volatile
    private var lastPredictFailure: String? = null

    override val state: CommentClassifierProviderState
        get() = currentState

    override fun isReadyFor(mode: OjinjinEngineMode): Boolean {
        if (!enabled || restartLocked || mode == OjinjinEngineMode.RULES_ONLY) return false
        val expectedThreads = threadsFor(mode)
        if (activeClassifier == null || currentState != CommentClassifierProviderState.READY || activeThreadCount != expectedThreads) {
            return false
        }
        synchronized(lock) {
            val cls = activeClassifier ?: return false
            if (currentState != CommentClassifierProviderState.READY || activeThreadCount != expectedThreads) return false
            val requiredSlots = preparedModeSlots[mode.id] ?: mode.requiredModelIds().toSet()
            return requiredSlots.isNotEmpty() &&
                requiredSlots.all { it in preparedModelDirs } &&
                mode.id in cls.availableModes()
        }
    }

    private fun threadsFor(mode: OjinjinEngineMode): Int =
        intraOpThreads ?: defaultClassifierThreads(mode, availableProcessors)

    override fun prepareForMode(
        mode: OjinjinEngineMode,
        hostCodeCache: File,
        runtimeAbi: String?,
        log: (String, String) -> Unit
    ): CommentClassifierProviderState {
        if (!enabled) {
            currentState = CommentClassifierProviderState.DISABLED
            return currentState
        }
        if (restartLocked) {
            currentState = CommentClassifierProviderState.RESTART_REQUIRED
            return currentState
        }
        if (mode == OjinjinEngineMode.RULES_ONLY) {
            return currentState
        }
        synchronized(lock) {
            if (!enabled) {
                currentState = CommentClassifierProviderState.DISABLED
                return currentState
            }
            if (restartLocked) {
                currentState = CommentClassifierProviderState.RESTART_REQUIRED
                return currentState
            }
            if (isReadyFor(mode)) {
                return CommentClassifierProviderState.READY
            }

            val validation = CommentClassifierAtomicValidator.validateBundle(
                bundle = bundle,
                runtimeAbi = runtimeAbi,
                enforcePinnedOrtSpec = enforcePinnedOrtSpec
            )
            if (!validation.valid) {
                currentState = validation.state
                log("comment_classifier.validate", "state=${validation.state} detail=${validation.detail}")
                return currentState
            }

            currentState = CommentClassifierProviderState.PREPARING
            val source = modelSourceLookup()
            if (source == null) {
                currentState = CommentClassifierProviderState.MODELS_MISSING
                log("comment_classifier.models", "missing modelSource")
                return currentState
            }

            val remoteIndex = runCatching {
                CommentClassifierModelCatalog.parseIndexJson(source.fetchModelIndexJson())
            }.getOrElse { emptyMap() }

            val resolved = CommentClassifierModelCatalog.resolveSelectionToInstalled(mode, remoteIndex)
            if (!resolved.isReady) {
                currentState = CommentClassifierProviderState.MODELS_MISSING
                log("comment_classifier.models", "not_downloaded mode=${mode.id}")
                return currentState
            }

            val neededSlots = LinkedHashSet<String>(resolved.modelMappings.size)
            var modeSupportsPageContext = false
            for ((slotKey, actualModelId) in resolved.modelMappings) {
                val expectedRecord = remoteIndex[actualModelId]
                val expectedSha = expectedRecord?.sha256
                val expectedSize = expectedRecord?.sizeBytes
                if (expectedRecord == null || expectedSha.isNullOrEmpty() || expectedSize == null || expectedSize <= 0L) {
                    currentState = CommentClassifierProviderState.MODELS_MISSING
                    log("comment_classifier.models", "not_downloaded model=$actualModelId")
                    return currentState
                }
                val alreadyCached = preparedModelDirs[slotKey]
                val expectedDirName = "${actualModelId}_$expectedSha"
                if (alreadyCached != null && alreadyCached.name == expectedDirName && alreadyCached.isDirectory) {
                    if (supportsPageContextForArtifact(expectedRecord, alreadyCached)) {
                        modeSupportsPageContext = true
                    }
                    neededSlots += slotKey
                    continue
                }
                val materializedDir = materializeModelFromSource(
                    source = source,
                    modelId = actualModelId,
                    expectedSha = expectedSha,
                    expectedSize = expectedSize,
                    dirName = expectedDirName
                )
                if (materializedDir == null) {
                    currentState = CommentClassifierProviderState.MODELS_MISSING
                    log("comment_classifier.models", "materialize_failed model=$actualModelId")
                    return currentState
                }
                if (supportsPageContextForArtifact(expectedRecord, materializedDir)) {
                    modeSupportsPageContext = true
                }
                preparedModelDirs[slotKey] = materializedDir
                neededSlots += slotKey
            }
            preparedModeSlots[mode.id] = neededSlots
            pageContextSupportedModes[mode.id] = modeSupportsPageContext

            val eligibleGroup = cachedEligibleGroup ?: SharedPluginRuntimeRegistry.computeEligibleGroupForCapability(
                storeRoot = sharedNativeRoot,
                packageFile = packageFile,
                bundle = bundle,
                capabilityId = CAPABILITY_CLASSIFIER_RUNTIME,
                runtimeAbi = runtimeAbi
            ).also { cachedEligibleGroup = it }
            val runtimeMat = runtimeResult ?: materializer.prepareCapability(
                packageFile = packageFile,
                bundle = bundle,
                capabilityId = CAPABILITY_CLASSIFIER_RUNTIME,
                runtimeAbi = runtimeAbi,
                enforcePosixPermissions = enforcePosixPermissions,
                sharedRuntimeGroupKey = eligibleGroup?.groupKey
            ).also { res ->
                if (res.status == MaterializeStatus.READY) runtimeResult = res
            }
            if (runtimeMat.status != MaterializeStatus.READY) {
                currentState = mapMaterializeFailure(runtimeMat.status)
                log("comment_classifier.materialize_runtime", "status=${runtimeMat.status} detail=${runtimeMat.detail}")
                return currentState
            }

            var enteredNativeInit = false
            return try {
                val nativeEntries = bundle.payloadIndex
                    ?.entriesFor(CAPABILITY_CLASSIFIER_RUNTIME, runtimeAbi)
                    ?.filter { it.kind == BilpPayloadKind.NATIVE_LIB }
                    .orEmpty()
                enteredNativeInit = classifierLoader == null && classifierFactory == null
                for (lib in nativeEntries) {
                    materializer.markNativeLoaded(
                        pluginId = bundle.manifest.id,
                        capabilityId = CAPABILITY_CLASSIFIER_RUNTIME,
                        runtimeAbi = runtimeAbi,
                        soName = lib.path.substringAfterLast('/'),
                        sha256 = lib.sha256,
                        sharedRuntimeGroupKey = eligibleGroup?.groupKey
                    )
                }
                val staging = dexStagingRoot ?: runtimeMat.capabilityDir ?: hostCodeCache
                val snapshotDirs = Collections.unmodifiableMap(LinkedHashMap(preparedModelDirs))
                val threadCount = threadsFor(mode)
                val created = if (classifierLoader != null) {
                    classifierLoader.invoke(runtimeMat, staging, snapshotDirs)
                } else {
                    val factory = classifierFactory ?: run {
                        val (loadedFactory, sharedUsed) = loadPluginFactory(
                            runtimeMat = runtimeMat,
                            stagingDir = staging,
                            runtimeAbi = runtimeAbi,
                            eligibleGroup = eligibleGroup
                        )
                        cachedSharedClUsed = sharedUsed
                        classifierFactory = loadedFactory
                        loadedFactory
                    }
                    val nativeDir = checkNotNull(runtimeMat.nativeSearchDir) { "Missing classifier nativeSearchDir" }
                    factory.open(nativeDir, snapshotDirs, threadCount)
                }
                val previous = activeClassifier
                activeThreadCount = threadCount
                activeClassifier = created
                if (previous != null && previous !== created) {
                    runCatching { previous.close() }
                }
                loadedFusionWeights.clear()
                for ((key, _) in snapshotDirs) {
                    val lookupKey = key.removePrefix("ojinjin_")
                    val parsed = created.fusionWeightsJson(lookupKey)?.let(OjinjinFusionScorer::parseFusionWeightsJson)
                        ?: created.fusionWeightsJson(key)?.let(OjinjinFusionScorer::parseFusionWeightsJson)
                    if (parsed != null) {
                        loadedFusionWeights[lookupKey] = parsed
                        loadedFusionWeights[key] = parsed
                    } else if (key.startsWith("ojinjin", ignoreCase = true)) {
                        log("comment_classifier.fusion_fallback", "model=$key")
                    }
                }
                currentState = CommentClassifierProviderState.READY
                log(
                    "comment_classifier.ready",
                    "abi=$runtimeAbi mode=${mode.id} models=${snapshotDirs.keys.joinToString(",")} " +
                        "dedup=${runtimeMat.deduplicatedNativeCount} savedBytes=${runtimeMat.deduplicatedNativeBytes} sharedCl=$cachedSharedClUsed"
                )
                currentState
            } catch (failure: Throwable) {
                currentState = if (enteredNativeInit || failure is LinkageError) {
                    restartLocked = true
                    CommentClassifierProviderState.RESTART_REQUIRED
                } else {
                    CommentClassifierProviderState.FAILED
                }
                log(
                    "comment_classifier.load_failed",
                    "state=$currentState cause=${failure.javaClass.simpleName}"
                )
                currentState
            }
        }
    }

    private fun materializeModelFromSource(
        source: CommentModelSource,
        modelId: String,
        expectedSha: String,
        expectedSize: Long,
        dirName: String
    ): File? {
        val targetDir = File(modelsExtractRoot, dirName)
        val readyMarker = File(targetDir, ".ready")
        if (Files.isRegularFile(readyMarker.toPath(), NOFOLLOW_LINKS) &&
            Files.isDirectory(targetDir.toPath(), NOFOLLOW_LINKS) &&
            runCatching { readyMarker.length() == expectedSha.length.toLong() && readyMarker.readText() == expectedSha }
                .getOrDefault(false)
        ) {
            return targetDir
        }
        modelsExtractRoot.mkdirs()
        val tempZip = File(modelsExtractRoot, "$dirName.tmp.zip")
        val tempExtract = File(modelsExtractRoot, "$dirName.tmp.dir")
        runCatching {
            source.openModelZip(modelId)?.use { input ->
                val digest = MessageDigest.getInstance("SHA-256")
                var total = 0L
                val buf = ByteArray(64 * 1024)
                tempZip.outputStream().buffered().use { out ->
                    while (true) {
                        val read = input.read(buf)
                        if (read < 0) break
                        if (read == 0) continue
                        total += read
                        if (total > MAX_HOST_MODEL_ZIP_BYTES) {
                            throw IllegalStateException("Model zip too large")
                        }
                        digest.update(buf, 0, read)
                        out.write(buf, 0, read)
                    }
                }
                if (total != expectedSize) return@runCatching null
                val actualSha = digest.digest().joinToString("") { "%02x".format(Locale.ROOT, it) }
                if (!MessageDigest.isEqual(
                        actualSha.toByteArray(Charsets.US_ASCII),
                        expectedSha.lowercase(Locale.ROOT).toByteArray(Charsets.US_ASCII)
                    )
                ) {
                    return@runCatching null
                }
                tempExtract.deleteRecursively()
                tempExtract.mkdirs()
                unzipFlattenChecked(tempZip, tempExtract)
                if (targetDir.exists()) targetDir.deleteRecursively()
                Files.move(tempExtract.toPath(), targetDir.toPath(), REPLACE_EXISTING)
                File(targetDir, ".ready").writeText(expectedSha)
                targetDir
            }
        }.also {
            runCatching { Files.deleteIfExists(tempZip.toPath()) }
            runCatching { if (tempExtract.exists()) tempExtract.deleteRecursively() }
        }.getOrNull()?.let { return it }
        return null
    }

    private fun unzipFlattenChecked(zipFile: File, destDir: File) {
        val destCanonical = destDir.canonicalFile.toPath()
        var entriesCount = 0
        var uncompressedTotal = 0L
        val names = HashSet<String>()
        val buf = ByteArray(32 * 1024)
        ZipInputStream(BufferedInputStream(FileInputStream(zipFile))).use { zis ->
            while (true) {
                val entry = zis.nextEntry ?: break
                entriesCount++
                if (entriesCount > 64) throw IllegalStateException("Too many entries in model zip")
                val rawName = entry.name.replace('\\', '/')
                if (rawName.startsWith("/") || ".." in rawName.split('/')) {
                    throw SecurityException("Zip path traversal: $rawName")
                }
                if (!entry.isDirectory) {
                    val leaf = rawName.substringAfterLast('/')
                    if (leaf.isNotEmpty()) {
                        check(names.add(leaf)) { "Duplicate flattened model entry" }
                        val outFile = destDir.toPath().resolve(leaf).toFile()
                        if (!outFile.canonicalFile.toPath().startsWith(destCanonical)) {
                            throw SecurityException("Escaped entry: $leaf")
                        }
                        if (Files.isSymbolicLink(outFile.toPath())) {
                            throw SecurityException("Symlink target: $leaf")
                        }
                        outFile.outputStream().buffered().use { out ->
                            while (true) {
                                val n = zis.read(buf)
                                if (n < 0) break
                                uncompressedTotal += n
                                if (uncompressedTotal > MAX_HOST_UNCOMPRESSED_BYTES) {
                                    throw IllegalStateException("Uncompressed model exceeds budget")
                                }
                                out.write(buf, 0, n)
                            }
                        }
                    }
                }
                zis.closeEntry()
            }
        }
    }

    override fun predictBatch(texts: List<String>, mode: OjinjinEngineMode): PluginCommentBatchScore? = synchronized(lock) {
        val classifier = activeClassifier ?: return@synchronized null
        if (currentState != CommentClassifierProviderState.READY || texts.isEmpty()) return@synchronized null
        runCatching { classifier.predictBatch(texts, mode.id) }
            .onSuccess { lastPredictFailure = null }
            .onFailure { failure -> lastPredictFailure = formatFailureClassOnly(failure) }
            .getOrNull()
    }

    override fun predictPageBatch(items: List<PluginCommentPageItem>, mode: OjinjinEngineMode): PluginCommentBatchScore? = synchronized(lock) {
        val classifier = activeClassifier ?: return@synchronized null
        if (currentState != CommentClassifierProviderState.READY || items.isEmpty()) return@synchronized null
        runCatching {
            try {
                classifier.predictPageBatch(items, mode.id)
            } catch (_: AbstractMethodError) {
                classifier.predictBatch(items.map { it.text }, mode.id)
            } catch (_: NoSuchMethodError) {
                classifier.predictBatch(items.map { it.text }, mode.id)
            } catch (_: IncompatibleClassChangeError) {
                classifier.predictBatch(items.map { it.text }, mode.id)
            }
        }
            .onSuccess { lastPredictFailure = null }
            .onFailure { failure -> lastPredictFailure = formatFailureClassOnly(failure) }
            .getOrNull()
    }

    override fun supportsPageContext(mode: OjinjinEngineMode): Boolean = synchronized(lock) {
        pageContextSupportedModes[mode.id] ?: CommentPageContextTracker.supportsPageCohortFusion(mode)
    }

    private fun supportsPageContextForArtifact(record: InstalledCommentModelRecord, modelDir: File): Boolean {
        if (CommentPageContextTracker.isCacV25PlusId(record.formatHint)) return true
        val files = modelDir.listFiles() ?: return false
        return files.any { file ->
            if (!file.isFile) return@any false
            val name = file.name.lowercase(Locale.ROOT)
            name.endsWith(".mgvz") ||
                ("meta" in name && "fusion" in name && (name.endsWith(".onnx") || name.endsWith(".json")))
        }
    }

    override fun lastPredictFailureCause(): String? = lastPredictFailure

    private fun formatFailureClassOnly(failure: Throwable): String {
        val top = failure.javaClass.simpleName.ifEmpty { "Throwable" }
        val cause = failure.cause?.javaClass?.simpleName?.takeIf { it.isNotEmpty() && it != top }
        return if (cause != null) "$top:$cause" else top
    }

    override fun fusionWeights(tier: String): OjinjinFusionWeights? =
        synchronized(lock) { loadedFusionWeights[tier] }

    override fun releaseIfIdle(): Boolean {
        val toClose = synchronized(lock) {
            val current = activeClassifier ?: return false
            activeClassifier = null
            if (!restartLocked) {
                currentState = if (enabled) CommentClassifierProviderState.NOT_INSTALLED else CommentClassifierProviderState.DISABLED
            }
            current
        }
        return runCatching {
            toClose.close()
            true
        }.getOrDefault(false)
    }

    private fun loadPluginFactory(
        runtimeMat: MaterializeResult,
        stagingDir: File,
        runtimeAbi: String?,
        eligibleGroup: EligibleSharedRuntimeGroup?
    ): Pair<PluginCommentClassifierFactory, Boolean> {
        check(runtimeMat.dexFiles.isNotEmpty()) { "Missing comment-classifier runtime dex" }
        stagingDir.mkdirs()
        val moduleParent = checkNotNull(
            BilpCommentClassifierPluginProvider::class.java.classLoader
                ?: PluginCommentClassifierFactory::class.java.classLoader
        )
        val (loader, sharedClUsed) = SharedPluginRuntimeRegistry.createCapabilityChildClassLoader(
            storeRoot = sharedNativeRoot,
            packageFile = packageFile,
            bundle = bundle,
            capabilityId = CAPABILITY_CLASSIFIER_RUNTIME,
            runtimeAbi = runtimeAbi,
            materialized = runtimeMat,
            moduleApiParent = moduleParent,
            dexStagingRoot = stagingDir,
            enforcePosixPermissions = enforcePosixPermissions,
            precomputedEligibleGroup = eligibleGroup
        )
        val clazz = checkNotNull(KavaMemberLookup.classOrNull(loader, FACTORY_CLASS)) {
            "Missing $FACTORY_CLASS in plugin DEX"
        }
        val ctor = checkNotNull(KavaMemberLookup.constructorOrNull(clazz)) {
            "Missing no-arg constructor on $FACTORY_CLASS"
        }
        val instance = ctor.newInstance()
        val factory = instance as? PluginCommentClassifierFactory
            ?: error("$FACTORY_CLASS does not implement PluginCommentClassifierFactory")
        return factory to sharedClUsed
    }

    private fun mapMaterializeFailure(status: MaterializeStatus): CommentClassifierProviderState = when (status) {
        MaterializeStatus.READY -> CommentClassifierProviderState.READY
        MaterializeStatus.ABI_UNSUPPORTED -> CommentClassifierProviderState.ABI_UNSUPPORTED
        MaterializeStatus.NOT_DECLARED -> CommentClassifierProviderState.NOT_INSTALLED
        MaterializeStatus.HASH_MISMATCH -> CommentClassifierProviderState.HASH_MISMATCH
        MaterializeStatus.RESTART_REQUIRED -> CommentClassifierProviderState.RESTART_REQUIRED
        MaterializeStatus.FAILED -> CommentClassifierProviderState.FAILED
    }

    companion object {
        internal const val FACTORY_CLASS = "com.bilab.plugin.comment.classifier.CommentClassifierPluginFactory"
        private const val MAX_HOST_MODEL_ZIP_BYTES = 128L * 1024L * 1024L
        private const val MAX_HOST_UNCOMPRESSED_BYTES = 256L * 1024L * 1024L
    }
}

internal object CommentClassifierProviderBridge {
    @Volatile
    private var provider: CommentClassifierPluginProvider? = null
    private val listeners = CopyOnWriteArrayList<(CommentClassifierPluginProvider?) -> Unit>()
    private val keyedListeners = java.util.concurrent.ConcurrentHashMap<String, (CommentClassifierPluginProvider?) -> Unit>()

    fun install(newProvider: CommentClassifierPluginProvider?) {
        provider = newProvider
        for (listener in keyedListeners.values) {
            runCatching { listener(newProvider) }
        }
        for (listener in listeners) {
            runCatching { listener(newProvider) }
        }
    }

    fun activeProvider(): CommentClassifierPluginProvider? = provider

    fun addListener(listener: (CommentClassifierPluginProvider?) -> Unit) {
        listeners += listener
    }

    fun setListener(key: String, listener: (CommentClassifierPluginProvider?) -> Unit) {
        keyedListeners[key] = listener
    }

    fun removeListener(key: String) {
        keyedListeners.remove(key)
    }

    fun status(): String {
        val active = provider ?: return "not_installed"
        return when (active.state) {
            CommentClassifierProviderState.NOT_INSTALLED -> "not_installed"
            CommentClassifierProviderState.DISABLED -> "disabled"
            CommentClassifierProviderState.PREPARING -> "preparing"
            CommentClassifierProviderState.MODELS_MISSING -> "models_missing"
            CommentClassifierProviderState.READY -> "ready"
            CommentClassifierProviderState.ABI_UNSUPPORTED -> "unsupported_abi"
            CommentClassifierProviderState.HASH_MISMATCH -> "hash_mismatch"
            CommentClassifierProviderState.RESTART_REQUIRED -> "restart_required"
            CommentClassifierProviderState.FAILED -> "runtime_failed"
        }
    }

    fun resetForTest() {
        provider = null
        listeners.clear()
        keyedListeners.clear()
    }
}

/** 模型准备、预测和权重读取统一在后台执行。宿主回调只提交最新批次并读内存。 */
internal class CommentClassifierRuntimeCoordinator(
    private val providerLookup: () -> CommentClassifierPluginProvider? = CommentClassifierProviderBridge::activeProvider,
    private val abiResolver: () -> String? = ModuleNativeLoader::runtimeAbi,
    private val backgroundExecutor: ExecutorService = sharedExecutor,
    private val suppressionRegistry: FeatureSuppressionRegistry? = null
) {
    data class CachedPrediction(val score: OjinjinNeuralScore, val weights: OjinjinFusionWeights?)

    private data class ScoreCacheKey(val videoId: String?, val text: String)

    private data class CachedEntry(
        val prediction: CachedPrediction,
        val hasTitle: Boolean,
        val cohortSize: Int,
        val hasMeta: Boolean,
        val hasCrossVideoDup: Boolean
    ) {
        fun isRicherOrEqual(other: CachedEntry): Boolean {
            if (hasMeta != other.hasMeta) return hasMeta
            if (hasTitle != other.hasTitle) return hasTitle
            if (hasCrossVideoDup != other.hasCrossVideoDup) return hasCrossVideoDup
            return cohortSize >= other.cohortSize
        }
    }

    private data class Work(
        val provider: CommentClassifierPluginProvider,
        val mode: OjinjinEngineMode,
        val hostCodeCache: File,
        val items: List<PluginCommentPageItem>,
        val targetCount: Int,
        val hasMeta: Boolean,
        val completed: CountDownLatch?,
        val log: (String, String) -> Unit
    )

    private data class Active(
        val provider: CommentClassifierPluginProvider,
        val mode: OjinjinEngineMode,
        val lease: FeatureSuppressionLease?
    )

    private val cacheLock = Any()
    private val scoreCache = object : LinkedHashMap<ScoreCacheKey, CachedEntry>(256, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<ScoreCacheKey, CachedEntry>?): Boolean =
            size > MAX_CACHED_SCORES
    }
    private val pageContext = CommentPageContextTracker()
    private val pendingLock = Any()
    private val pendingQueue = ArrayDeque<Work>(MAX_PENDING_WORKS + 1)
    private var active: Active? = null
    private val cacheGeneration = AtomicInteger(0)
    private val workerScheduled = AtomicBoolean(false)
    @Volatile
    private var lastLoggedFailureKey: String? = null

    fun generation(): Int = cacheGeneration.get()

    fun ruleSuppressed(mode: OjinjinEngineMode): Boolean = synchronized(cacheLock) {
        activeFor(mode)
    }

    fun lookupCached(text: String, mode: OjinjinEngineMode, videoId: String? = null): CachedPrediction? {
        val key = text.trim()
        if (key.isEmpty()) return null
        val normalizedVideoId = videoId?.trim()?.takeIf(String::isNotEmpty)
        return synchronized(cacheLock) {
            if (!activeFor(mode)) return null
            val scoped = normalizedVideoId?.let { scoreCache[ScoreCacheKey(it, key)] }
            (scoped ?: scoreCache[ScoreCacheKey(null, key)])?.prediction
        }
    }

    private fun activeFor(mode: OjinjinEngineMode): Boolean {
        val session = active ?: return false
        return session.provider === providerLookup() && mode == session.mode &&
            (suppressionRegistry == null || session.lease?.let(suppressionRegistry::isActive) == true)
    }

    fun prewarmBatch(
        texts: List<String>,
        mode: OjinjinEngineMode,
        hostCodeCache: File?,
        awaitActiveModel: Boolean = false,
        log: (String, String) -> Unit = { _, _ -> }
    ) {
        if (texts.isEmpty()) return
        prewarmPageBatch(
            items = texts.map { PluginCommentPageItem(text = it) },
            mode = mode,
            hostCodeCache = hostCodeCache,
            awaitActiveModel = awaitActiveModel,
            log = log
        )
    }

    fun prewarmPageBatch(
        items: List<PluginCommentPageItem>,
        mode: OjinjinEngineMode,
        hostCodeCache: File?,
        awaitActiveModel: Boolean = false,
        usePageContext: Boolean = true,
        log: (String, String) -> Unit = { _, _ -> }
    ) {
        if (mode == OjinjinEngineMode.RULES_ONLY || hostCodeCache == null || items.isEmpty()) return
        val provider = providerLookup() ?: return
        val fusionCapable = usePageContext && provider.supportsPageContext(mode)
        val prepared = pageContext.prepareInputs(items, computeDigests = fusionCapable)
        if (prepared.isEmpty()) return

        val workItems: List<PluginCommentPageItem>
        val targetCount: Int
        val hasMeta: Boolean
        synchronized(cacheLock) {
            val cacheUsable = activeFor(mode)
            val usePageFusion = fusionCapable && prepared.any { CommentPageContextTracker.hasPageMeta(it.item) }
            if (!usePageFusion) {
                val missingTexts = prepared.asSequence()
                    .map { it.item.text }
                    .distinct()
                    .filter { !cacheUsable || ScoreCacheKey(null, it) !in scoreCache }
                    .take(CommentPageContextTracker.MAX_BATCH_SIZE)
                    .map { PluginCommentPageItem(text = it) }
                    .toList()
                if (missingTexts.isEmpty()) return
                workItems = missingTexts
                targetCount = missingTexts.size
                hasMeta = false
            } else {
                val assembled = pageContext.assembleLocked(prepared)
                if (cacheUsable && targetsSatisfiedLocked(
                        assembled.items,
                        assembled.targetCount,
                        assembled.cohortCountByVid
                    )
                ) {
                    return
                }
                workItems = assembled.items
                targetCount = assembled.targetCount
                hasMeta = true
            }
        }

        val completed = if (awaitActiveModel && ruleSuppressed(mode)) CountDownLatch(1) else null
        enqueueWork(Work(provider, mode, hostCodeCache, workItems, targetCount, hasMeta, completed, log))
        scheduleWorker()
        if (completed != null) {
            // KMP 的响应只改写一次。仅后台回调为已接管的模型等待一小段时间，超时照常交付。
            try {
                completed.await(READY_REPLY_BUDGET_MS, TimeUnit.MILLISECONDS)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
            }
        }
    }

    private fun targetsSatisfiedLocked(
        items: List<PluginCommentPageItem>,
        targetCount: Int,
        cohortByVid: Map<String, Int>
    ): Boolean {
        for (i in 0 until minOf(targetCount, items.size)) {
            val item = items[i]
            val cached = scoreCache[ScoreCacheKey(item.videoId, item.text)] ?: return false
            if (!cached.hasMeta && CommentPageContextTracker.hasPageMeta(item)) return false
            if (!cached.hasTitle && item.videoTitle != null) return false
            if (!cached.hasCrossVideoDup && item.crossVideoExactDupCount >= 2) return false
            val plannedCohort = item.videoId?.let(cohortByVid::get) ?: 1
            if (cached.cohortSize < CommentPageContextTracker.MIN_RICH_COHORT_SIZE &&
                plannedCohort >= CommentPageContextTracker.MIN_RICH_COHORT_SIZE
            ) {
                return false
            }
        }
        return true
    }

    private fun enqueueWork(work: Work) {
        synchronized(pendingLock) {
            // 非阻塞预热（例如列表滚动触发）按最新一次合并，防止同一批次在队列里堆积重复推理。
            if (work.completed == null) {
                val existingPrefetch = pendingQueue.indexOfFirst { it.completed == null && it.mode == work.mode }
                if (existingPrefetch >= 0) {
                    pendingQueue[existingPrefetch] = work
                    return
                }
            }
            while (pendingQueue.size >= MAX_PENDING_WORKS) {
                val nonAwaitedIndex = pendingQueue.indexOfFirst { it.completed == null }
                val evicted = if (nonAwaitedIndex >= 0) {
                    pendingQueue.removeAt(nonAwaitedIndex)
                } else {
                    pendingQueue.removeFirst()
                }
                evicted.completed?.countDown()
            }
            pendingQueue.addLast(work)
        }
    }

    private fun pollWork(): Work? = synchronized(pendingLock) {
        pendingQueue.removeFirstOrNull()
    }

    private fun hasPendingWork(): Boolean = synchronized(pendingLock) {
        pendingQueue.isNotEmpty()
    }

    private fun scheduleWorker() {
        if (!workerScheduled.compareAndSet(false, true)) return
        backgroundExecutor.execute {
            try {
                while (true) {
                    val work = pollWork() ?: break
                    try {
                        runCatching { evaluate(work) }.onFailure { err ->
                            logFailureOnce(work, "worker", err.javaClass.simpleName.ifEmpty { "Throwable" })
                            deactivate(work)
                        }
                    } finally {
                        work.completed?.countDown()
                    }
                }
            } finally {
                workerScheduled.set(false)
                if (hasPendingWork()) scheduleWorker()
            }
        }
    }

    private fun evaluate(work: Work) {
        val provider = work.provider
        if (providerLookup() !== provider) return
        val cohortByVid = if (work.hasMeta) CommentPageContextTracker.countByVideoId(work.items) else emptyMap()
        // 非阻塞预热在排队期间若已被前一批推理覆盖满足，则直接跳过冗余 ONNX 计算。
        if (work.completed == null) {
            val alreadySatisfied = synchronized(cacheLock) {
                activeFor(work.mode) && if (work.hasMeta) {
                    targetsSatisfiedLocked(work.items, work.targetCount, cohortByVid)
                } else {
                    work.items.all { ScoreCacheKey(null, it.text) in scoreCache }
                }
            }
            if (alreadySatisfied) return
        }
        if (!provider.isReadyFor(work.mode)) {
            val state = provider.prepareForMode(work.mode, work.hostCodeCache, abiResolver(), work.log)
            if (state != CommentClassifierProviderState.READY) {
                deactivate(work)
                return
            }
        }
        val batch = if (work.hasMeta) {
            provider.predictPageBatch(work.items, work.mode)
        } else {
            provider.predictBatch(work.items.map { it.text }, work.mode)
        }
        val calibrated = batch?.calibratedProbs
        if (batch == null || batch.logits.size != work.items.size || batch.usedTiers.size != work.items.size ||
            (calibrated != null && calibrated.size != work.items.size)
        ) {
            val cause = if (batch == null) {
                provider.lastPredictFailureCause() ?: "null_batch"
            } else {
                "size_mismatch:${batch.logits.size}/${work.items.size}"
            }
            logFailureOnce(work, "predict", cause)
            deactivate(work)
            return
        }
        val promoProbs = runCatching { batch.promoProbs }.getOrNull()?.takeIf { it.size == work.items.size }
        lastLoggedFailureKey = null
        val weightsByTier = batch.usedTiers.toSet().associateWith(provider::fusionWeights)
        val entries = ArrayList<Triple<ScoreCacheKey, CachedEntry, Boolean>>(work.items.size)
        for (index in work.items.indices) {
            val logit = batch.logits[index]
            val probability = calibrated?.get(index)
            if (!logit.isFinite() || probability?.isFinite() == false) continue
            val promoProbability = promoProbs?.get(index)?.takeIf { it.isFinite() }
            val tier = batch.usedTiers[index]
            val item = work.items[index]
            val score = OjinjinNeuralScore(logit, tier, probability, promoProbability)
            val key = ScoreCacheKey(item.videoId, item.text)
            val entry = CachedEntry(
                prediction = CachedPrediction(score, weightsByTier[tier]),
                hasTitle = item.videoTitle != null,
                cohortSize = item.videoId?.let(cohortByVid::get) ?: 1,
                hasMeta = work.hasMeta && CommentPageContextTracker.hasPageMeta(item),
                hasCrossVideoDup = item.crossVideoExactDupCount >= 2
            )
            entries += Triple(key, entry, index < work.targetCount)
        }
        if (entries.isEmpty()) {
            logFailureOnce(work, "predict", "empty_finite_predictions")
            deactivate(work)
            return
        }
        if (work.hasMeta) {
            logPageFusionActiveOnce(work, cohortByVid)
        }
        synchronized(cacheLock) {
            if (providerLookup() !== provider) return
            if (!activeFor(work.mode)) {
                clearActive()
                val lease = suppressionRegistry?.suppress(
                    CoreFeatureConflictCatalog.COMMENT_AI_RULE,
                    OFFICIAL_COMMENT_CLASSIFIER_PLUGIN_ID,
                    reason = "model_ready"
                )
                if (providerLookup() !== provider || (suppressionRegistry != null && lease == null)) {
                    lease?.let { suppressionRegistry.releaseLease(it.leaseId) }
                    return
                }
                active = Active(provider, work.mode, lease)
            }
            val batchWinners = HashMap<ScoreCacheKey, Pair<CachedEntry, Boolean>>(entries.size)
            for ((key, entry, isTarget) in entries) {
                val prev = batchWinners[key]
                if (prev == null) {
                    batchWinners[key] = entry to isTarget
                } else {
                    val prevScore = prev.first.prediction.score
                    val curScore = entry.prediction.score
                    val prevProb = prevScore.calibratedProb ?: prevScore.logit
                    val curProb = curScore.calibratedProb ?: curScore.logit
                    val bestPromo = when {
                        prevScore.promoProb == null -> curScore.promoProb
                        curScore.promoProb == null -> prevScore.promoProb
                        else -> maxOf(prevScore.promoProb, curScore.promoProb)
                    }
                    val chosen = if (curProb >= prevProb || (isTarget && !prev.second)) entry else prev.first
                    val merged = if (chosen.prediction.score.promoProb == bestPromo) {
                        chosen
                    } else {
                        chosen.copy(
                            prediction = chosen.prediction.copy(
                                score = chosen.prediction.score.copy(promoProb = bestPromo)
                            )
                        )
                    }
                    batchWinners[key] = merged to (isTarget || prev.second)
                }
            }
            for ((key, winner) in batchWinners) {
                val (entry, isTarget) = winner
                val existing = scoreCache[key]
                if (existing == null || isTarget || entry.isRicherOrEqual(existing)) {
                    scoreCache[key] = entry
                }
            }
            cacheGeneration.incrementAndGet()
        }
    }

    private fun logPageFusionActiveOnce(work: Work, cohortByVid: Map<String, Int>) {
        val summary = CommentPageContextTracker.summarizeMetaGroups(work.items, cohortByVid)
        val logTag = if (summary.titleCount > 0) {
            "comment_classifier.page_fusion_titled"
        } else {
            "comment_classifier.page_fusion_active"
        }
        work.log(
            logTag,
            "mode=${work.mode.id} batch=${work.items.size} targets=${work.targetCount} " +
                "clock=${summary.clockCount} struct=${summary.structCount} reply=${summary.replyCount} " +
                "title=${summary.titleCount} cohort=${summary.cohortCount}"
        )
    }

    private fun logFailureOnce(work: Work, stage: String, cause: String) {
        val key = "${work.mode.id}|$stage|$cause"
        if (lastLoggedFailureKey == key) return
        lastLoggedFailureKey = key
        work.log("comment_classifier.${stage}_failed", "mode=${work.mode.id} cause=$cause")
    }

    private fun deactivate(work: Work) = synchronized(cacheLock) {
        val session = active
        if (session?.provider === work.provider && session.mode == work.mode) clearActive()
    }

    private fun clearActive() {
        active?.lease?.let { suppressionRegistry?.releaseLease(it.leaseId) }
        active = null
        scoreCache.clear()
        cacheGeneration.incrementAndGet()
    }

    companion object {
        private const val READY_REPLY_BUDGET_MS = 500L
        private const val MAX_CACHED_SCORES = 2048
        private const val MAX_PENDING_WORKS = 3

        private val sharedExecutor: ExecutorService by lazy {
            Executors.newSingleThreadExecutor { runnable ->
                Thread(runnable, "bil-comment-classifier-ort").apply { isDaemon = true }
            }
        }
    }
}

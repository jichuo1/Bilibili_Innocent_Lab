package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.comment

import android.content.Context
import androidx.core.net.toUri
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.OjinjinEngineMode
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.OjinjinFusionScorer
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.OjinjinFusionWeights
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.OjinjinNeuralScore
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.container.BilpPayloadKind
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.container.VerifiedBilpBundle
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.sandbox.LazyPayloadMaterializer
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.sandbox.MaterializeResult
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.sandbox.MaterializeStatus
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.sandbox.PluginApiBridgeClassLoader
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.sandbox.PluginClassLoaderFactory
import com.Bilibili_Innocent_Lab.xposedmodule.provider.PluginPayloadProvider
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.KavaMemberLookup
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.ModuleNativeLoader
import com.bilab.plugin.api.model.PluginTier
import com.bilab.plugin.api.spi.PluginCommentBatchScore
import com.bilab.plugin.api.spi.PluginCommentClassifier
import com.bilab.plugin.api.spi.PluginCommentClassifierFactory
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
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.ZipInputStream

internal const val OFFICIAL_COMMENT_CLASSIFIER_PLUGIN_ID = "com.bilab.plugin.comment.classifier"
internal const val CAPABILITY_CLASSIFIER_RUNTIME = "host.comment.classifier_runtime"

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

    private val PINNED_ORT_SOS: Map<String, Map<String, Pair<Long, String>>> = mapOf(
        "arm64-v8a" to mapOf(
            "libonnxruntime.so" to (34208680L to "8005a741e57117b4d7b476417706c0e9af13cf1b89db47e60f0cbc56e1af91e0"),
            "libonnxruntime4j_jni.so" to (122576L to "5f2f1a99fd9f65fd6271eed825632f4ae5ada95f5cc13d66605888ccb80cdc29")
        ),
        "armeabi-v7a" to mapOf(
            "libonnxruntime.so" to (24182012L to "2a63f9a56b211511209dbf4b5bc143f18d0b365977dd7a0afd57d95c85479af6"),
            "libonnxruntime4j_jni.so" to (89900L to "6cc9816ea72fa290c6b13627412efad178eca031421ac9c367ebf4523b971b3d")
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
        if (bundle.manifest.tier != PluginTier.SIGNED_CODE) {
            return ValidationResult(false, CommentClassifierProviderState.NOT_INSTALLED, "unsupported_tier")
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
        val expectedSos = PINNED_ORT_SOS.getValue(normalizedAbi)
        for ((soName, expectedSpec) in expectedSos) {
            val actual = nativeByName[soName]
                ?: return ValidationResult(false, CommentClassifierProviderState.HASH_MISMATCH, "missing_so:$soName")
            if (enforcePinnedOrtSpec &&
                (actual.size != expectedSpec.first || !actual.sha256.equals(expectedSpec.second, ignoreCase = true))
            ) {
                return ValidationResult(false, CommentClassifierProviderState.HASH_MISMATCH, "ort_digest_mismatch:$soName")
            }
        }
        return ValidationResult(true, CommentClassifierProviderState.READY)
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
    private val intraOpThreads: Int = 2,
    private val modelSourceLookup: () -> CommentModelSource? = CommentModelSourceBridge::activeSource,
    private val classifierLoader: ((MaterializeResult, File?, Map<String, File>) -> PluginCommentClassifier)? = null
) : CommentClassifierPluginProvider {

    private val lock = Any()
    private val materializer = LazyPayloadMaterializer(File(pluginCacheRoot, "comment_classifier_plugin"))
    private val modelsExtractRoot = File(pluginCacheRoot, "comment_classifier_models")
    private val preparedModelDirs = LinkedHashMap<String, File>(8)
    private val preparedModeSlots = HashMap<String, Set<String>>(4)
    private val loadedFusionWeights = HashMap<String, OjinjinFusionWeights>(4)

    @Volatile
    private var currentState: CommentClassifierProviderState =
        if (enabled) CommentClassifierProviderState.NOT_INSTALLED else CommentClassifierProviderState.DISABLED

    @Volatile
    private var restartLocked: Boolean = false

    @Volatile
    private var runtimeResult: MaterializeResult? = null

    @Volatile
    private var classifierFactory: PluginCommentClassifierFactory? = null

    @Volatile
    private var activeClassifier: PluginCommentClassifier? = null

    override val state: CommentClassifierProviderState
        get() = currentState

    override fun isReadyFor(mode: OjinjinEngineMode): Boolean {
        if (!enabled || restartLocked || mode == OjinjinEngineMode.RULES_ONLY) return false
        val cls = activeClassifier ?: return false
        if (currentState != CommentClassifierProviderState.READY) return false
        val requiredSlots = synchronized(lock) {
            preparedModeSlots[mode.id] ?: mode.requiredModelIds().toSet()
        }
        synchronized(lock) {
            return requiredSlots.isNotEmpty() &&
                requiredSlots.all { it in preparedModelDirs } &&
                mode.id in cls.availableModes()
        }
    }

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
            for ((slotKey, actualModelId) in resolved.modelMappings) {
                val expectedRecord = remoteIndex[actualModelId]
                val officialSpec = CommentClassifierModelCatalog.findOfficial(actualModelId)
                val expectedSha = officialSpec?.sha256?.takeIf { it.isNotEmpty() } ?: expectedRecord?.sha256
                val expectedSize = officialSpec?.sizeBytes?.takeIf { it > 0L } ?: expectedRecord?.sizeBytes
                if (expectedRecord == null || expectedSha.isNullOrEmpty() || expectedSize == null || expectedSize <= 0L) {
                    currentState = CommentClassifierProviderState.MODELS_MISSING
                    log("comment_classifier.models", "not_downloaded model=$actualModelId")
                    return currentState
                }
                val alreadyCached = preparedModelDirs[slotKey]
                val expectedDirName = "${actualModelId}_${expectedSha.take(16)}"
                if (alreadyCached != null && alreadyCached.name == expectedDirName && alreadyCached.isDirectory) {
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
                preparedModelDirs[slotKey] = materializedDir
                neededSlots += slotKey
            }
            preparedModeSlots[mode.id] = neededSlots

            val runtimeMat = runtimeResult ?: materializer.prepareCapability(
                packageFile = packageFile,
                bundle = bundle,
                capabilityId = CAPABILITY_CLASSIFIER_RUNTIME,
                runtimeAbi = runtimeAbi,
                enforcePosixPermissions = enforcePosixPermissions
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
                        soName = lib.path.substringAfterLast('/'),
                        sha256 = lib.sha256
                    )
                }
                val staging = dexStagingRoot ?: runtimeMat.capabilityDir ?: hostCodeCache
                val snapshotDirs = Collections.unmodifiableMap(LinkedHashMap(preparedModelDirs))
                val created = if (classifierLoader != null) {
                    classifierLoader.invoke(runtimeMat, staging, snapshotDirs)
                } else {
                    val factory = classifierFactory ?: loadPluginFactory(runtimeMat, staging).also {
                        classifierFactory = it
                    }
                    val nativeDir = checkNotNull(runtimeMat.nativeSearchDir) { "Missing classifier nativeSearchDir" }
                    factory.open(nativeDir, snapshotDirs, intraOpThreads)
                }
                val previous = activeClassifier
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
                    "abi=$runtimeAbi mode=${mode.id} models=${snapshotDirs.keys.joinToString(",")}"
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
        if (readyMarker.isFile && targetDir.isDirectory && !Files.isSymbolicLink(targetDir.toPath())) {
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

    override fun predictBatch(texts: List<String>, mode: OjinjinEngineMode): PluginCommentBatchScore? {
        val classifier = activeClassifier ?: return null
        if (currentState != CommentClassifierProviderState.READY || texts.isEmpty()) return null
        return runCatching { classifier.predictBatch(texts, mode.id) }.getOrNull()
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
        stagingDir: File
    ): PluginCommentClassifierFactory {
        check(runtimeMat.dexFiles.isNotEmpty()) { "Missing comment-classifier runtime dex" }
        stagingDir.mkdirs()
        val moduleParent = checkNotNull(
            BilpCommentClassifierPluginProvider::class.java.classLoader
                ?: PluginCommentClassifierFactory::class.java.classLoader
        )
        val bridgeLoader = PluginApiBridgeClassLoader(moduleApiParent = moduleParent)
        val loader = PluginClassLoaderFactory.createCapabilityClassLoader(
            pluginId = bundle.manifest.id,
            versionCode = bundle.manifest.versionCode,
            packageSha256 = bundle.packageSha256,
            capabilityId = CAPABILITY_CLASSIFIER_RUNTIME,
            dexFiles = runtimeMat.dexFiles,
            nativeSearchDir = runtimeMat.nativeSearchDir,
            parent = bridgeLoader,
            dexStagingRoot = stagingDir,
            enforcePosixPermissions = enforcePosixPermissions
        )
        val clazz = checkNotNull(KavaMemberLookup.classOrNull(loader, FACTORY_CLASS)) {
            "Missing $FACTORY_CLASS in plugin DEX"
        }
        val ctor = checkNotNull(KavaMemberLookup.constructorOrNull(clazz)) {
            "Missing no-arg constructor on $FACTORY_CLASS"
        }
        val instance = ctor.newInstance()
        return instance as? PluginCommentClassifierFactory
            ?: error("$FACTORY_CLASS does not implement PluginCommentClassifierFactory")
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

/**
 * 宿主侧 AI 评论分类运行协调器：
 * - 对评论分页响应提供后台批处理预热（`prewarmBatch`），热路径 getter 只做 O(1) 非阻塞缓存查表；
 * - 插件首次物化与模型解包全部放在单线程守护池异步执行，绝不卡主线程或拖慢首屏加载。
 */
internal class CommentClassifierRuntimeCoordinator(
    private val providerLookup: () -> CommentClassifierPluginProvider? = CommentClassifierProviderBridge::activeProvider,
    private val abiResolver: () -> String? = ModuleNativeLoader::runtimeAbi,
    private val backgroundExecutor: ExecutorService = sharedExecutor
) {
    private val cacheLock = Any()
    private val scoreCache = object : LinkedHashMap<String, OjinjinNeuralScore>(256, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, OjinjinNeuralScore>?): Boolean =
            size > MAX_CACHED_SCORES
    }
    private val cacheGeneration = AtomicInteger(0)
    private val prepareScheduled = AtomicBoolean(false)

    fun generation(): Int = cacheGeneration.get()

    fun lookupCached(text: String, mode: OjinjinEngineMode): OjinjinNeuralScore? {
        if (mode == OjinjinEngineMode.RULES_ONLY || text.isBlank()) return null
        val key = cacheKey(mode, text)
        return synchronized(cacheLock) { scoreCache[key] }
    }

    fun fusionWeights(tier: String): OjinjinFusionWeights? =
        providerLookup()?.fusionWeights(tier)

    fun scheduleWarmup(
        mode: OjinjinEngineMode,
        hostCodeCache: File?,
        log: (String, String) -> Unit = { _, _ -> }
    ) {
        if (mode == OjinjinEngineMode.RULES_ONLY || hostCodeCache == null) return
        val provider = providerLookup() ?: return
        if (provider.isReadyFor(mode) || !prepareScheduled.compareAndSet(false, true)) return
        backgroundExecutor.execute {
            try {
                if (!provider.isReadyFor(mode)) {
                    val state = provider.prepareForMode(mode, hostCodeCache, abiResolver(), log)
                    if (state == CommentClassifierProviderState.READY) {
                        cacheGeneration.incrementAndGet()
                    }
                }
            } finally {
                prepareScheduled.set(false)
            }
        }
    }

    fun prewarmBatch(
        texts: List<String>,
        mode: OjinjinEngineMode,
        hostCodeCache: File?,
        isMainThread: Boolean,
        log: (String, String) -> Unit = { _, _ -> }
    ) {
        if (mode == OjinjinEngineMode.RULES_ONLY || texts.isEmpty()) return
        val provider = providerLookup() ?: return
        val uniqueMissing = ArrayList<String>(texts.size)
        val seen = HashSet<String>(texts.size)
        synchronized(cacheLock) {
            for (raw in texts) {
                if (raw.isBlank() || !seen.add(raw)) continue
                if (scoreCache[cacheKey(mode, raw)] == null) {
                    uniqueMissing += raw
                }
            }
        }
        if (uniqueMissing.isEmpty()) return

        if (provider.isReadyFor(mode) && !isMainThread) {
            scoreAndCache(provider, uniqueMissing, mode)
            return
        }

        if (prepareScheduled.compareAndSet(false, true)) {
            backgroundExecutor.execute {
                try {
                    if (!provider.isReadyFor(mode) && hostCodeCache != null) {
                        provider.prepareForMode(mode, hostCodeCache, abiResolver(), log)
                    }
                    if (provider.isReadyFor(mode)) {
                        scoreAndCache(provider, uniqueMissing, mode)
                    }
                } finally {
                    prepareScheduled.set(false)
                }
            }
        } else if (provider.isReadyFor(mode)) {
            backgroundExecutor.execute {
                scoreAndCache(provider, uniqueMissing, mode)
            }
        }
    }

    private fun scoreAndCache(
        provider: CommentClassifierPluginProvider,
        texts: List<String>,
        mode: OjinjinEngineMode
    ) {
        val batch = provider.predictBatch(texts, mode) ?: return
        val count = minOf(texts.size, batch.logits.size, batch.usedTiers.size)
        if (count <= 0) return
        val cal = batch.calibratedProbs
        synchronized(cacheLock) {
            for (i in 0 until count) {
                val calProb = cal?.getOrNull(i)
                scoreCache[cacheKey(mode, texts[i])] = OjinjinNeuralScore(
                    logit = batch.logits[i],
                    tier = batch.usedTiers[i],
                    calibratedProb = calProb
                )
            }
        }
        cacheGeneration.incrementAndGet()
    }

    companion object {
        private const val MAX_CACHED_SCORES = 2048

        private val sharedExecutor: ExecutorService by lazy {
            Executors.newSingleThreadExecutor { runnable ->
                Thread(runnable, "bil-comment-classifier-ort").apply { isDaemon = true }
            }
        }

        private fun cacheKey(mode: OjinjinEngineMode, text: String): String =
            "${mode.id}\u0000$text"
    }
}

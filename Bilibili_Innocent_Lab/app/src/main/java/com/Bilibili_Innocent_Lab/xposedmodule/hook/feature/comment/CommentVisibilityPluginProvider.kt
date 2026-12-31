// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.comment

import com.Bilibili_Innocent_Lab.xposedmodule.plugin.container.BilpPayloadKind
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.container.VerifiedBilpBundle
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.sandbox.LazyPayloadMaterializer
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.sandbox.MaterializeResult
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.sandbox.MaterializeStatus
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.sandbox.PluginApiBridgeClassLoader
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.sandbox.PluginClassLoaderFactory
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.state.PluginTrustOrigin
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.KavaMemberLookup
import com.bilab.plugin.api.model.PluginCapabilityAccessMode
import com.bilab.plugin.api.model.PluginTier
import com.bilab.plugin.api.spi.PluginCommentProbeCancellation
import com.bilab.plugin.api.spi.PluginCommentProbeFailure
import com.bilab.plugin.api.spi.PluginCommentProbeHistoryEntry
import com.bilab.plugin.api.spi.PluginCommentProbeResult
import com.bilab.plugin.api.spi.PluginCommentProbeTarget
import com.bilab.plugin.api.spi.PluginCommentVisibilityClient
import com.bilab.plugin.api.spi.PluginCommentVisibilityFactory
import com.bilab.plugin.api.spi.PluginCommentVisibilityVerdict
import java.io.File
import java.util.Collections

internal const val OFFICIAL_COMMENT_VISIBILITY_PLUGIN_ID = "com.bilab.plugin.comment.visibility"
internal const val CAPABILITY_COMMENT_VISIBILITY_EVIDENCE = "host.comment.visibility_evidence"

internal enum class CommentVisibilityProviderState {
    NOT_INSTALLED,
    DISABLED,
    PREPARING,
    READY,
    HASH_MISMATCH,
    FAILED
}

internal interface CommentVisibilityPluginProvider : AutoCloseable {
    val state: CommentVisibilityProviderState

    fun probe(
        target: PluginCommentProbeTarget,
        cancellation: PluginCommentProbeCancellation
    ): PluginCommentProbeResult

    fun recentHistory(limit: Int = 20): List<PluginCommentProbeHistoryEntry> = emptyList()

    fun clearHistory() = Unit

    fun isAutoCheckOnSendEnabled(): Boolean = true

    fun delayedRecheckDelayMillis(): Long = 60_000L

    override fun close() = Unit
}

internal object CommentVisibilityProviderBridge {
    @Volatile
    private var provider: CommentVisibilityPluginProvider? = null

    @Volatile
    private var bootstrapUnavailable = false

    @Volatile
    private var deferredReprobe: (() -> Unit)? = null

    fun install(next: CommentVisibilityPluginProvider?) {
        val prev = provider
        provider = next
        if (next != null) {
            bootstrapUnavailable = false
            deferredReprobe = null
        }
        // Preserve in-flight auto-probe tasks scheduled during deferred bootstrap recovery (null -> provider);
        // only cancel on uninstall or live provider replacement.
        if (next == null || (prev != null && prev !== next)) {
            CommentVisibilityAutoProbeCoordinator.cancelAllPending()
        }
    }

    fun activeProvider(): CommentVisibilityPluginProvider? = provider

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

    fun markBootstrapSettled(unavailable: Boolean = false) {
        bootstrapUnavailable = unavailable && provider == null
        if (!bootstrapUnavailable) {
            deferredReprobe = null
        }
    }

    fun reset() {
        val hadProvider = provider != null
        provider = null
        bootstrapUnavailable = false
        deferredReprobe = null
        if (hadProvider) {
            CommentVisibilityAutoProbeCoordinator.cancelAllPending()
        }
    }
}

internal object CommentVisibilityAtomicValidator {
    data class ValidationResult(
        val valid: Boolean,
        val state: CommentVisibilityProviderState,
        val detail: String = ""
    )

    fun validateBundle(bundle: VerifiedBilpBundle): ValidationResult {
        if (bundle.manifest.id != OFFICIAL_COMMENT_VISIBILITY_PLUGIN_ID) {
            return ValidationResult(false, CommentVisibilityProviderState.NOT_INSTALLED, "plugin_id_mismatch")
        }
        if (bundle.manifest.tier != PluginTier.SIGNED_CODE || bundle.trustOrigin != PluginTrustOrigin.OFFICIAL_SIGNED) {
            return ValidationResult(false, CommentVisibilityProviderState.NOT_INSTALLED, "unsupported_tier")
        }
        if (bundle.manifest.minApiLevel < 2 || bundle.manifest.requires.none {
                !it.optional &&
                    it.capabilityId == CAPABILITY_COMMENT_VISIBILITY_EVIDENCE &&
                    it.accessMode == PluginCapabilityAccessMode.OBSERVE
            }
        ) {
            return ValidationResult(false, CommentVisibilityProviderState.NOT_INSTALLED, "missing_evidence_requirement")
        }
        val index = bundle.payloadIndex
            ?: return ValidationResult(false, CommentVisibilityProviderState.HASH_MISMATCH, "missing_payload_index")
        val entries = index.entriesFor(CAPABILITY_COMMENT_VISIBILITY_EVIDENCE, runtimeAbi = null)
        if (entries.none { it.kind == BilpPayloadKind.DEX }) {
            return ValidationResult(false, CommentVisibilityProviderState.HASH_MISMATCH, "missing_evidence_dex")
        }
        if (entries.any { it.kind == BilpPayloadKind.NATIVE_LIB } ||
            index.hasNativeEntriesFor(CAPABILITY_COMMENT_VISIBILITY_EVIDENCE)
        ) {
            return ValidationResult(false, CommentVisibilityProviderState.HASH_MISMATCH, "unexpected_native_payload")
        }
        return ValidationResult(true, CommentVisibilityProviderState.READY)
    }
}

/**
 * 官方 `.bilp v2` 纯 DEX 评论可见性核验插件的宿主提供器：
 * - 首次实际核验时才惰性物化 `host.comment.visibility_evidence` DEX 并经 `PluginApiBridgeClassLoader` 隔离加载；
 * - 透传只读插件设置，不向插件传递任何宿主 Cookie、登录凭据或评论正文；
 * - 返回结果仅含枚举与计数，经边界二次规整后再送入 UI，并对旧版插件缺失的新方法做优雅降级。
 */
internal class BilpCommentVisibilityPluginProvider(
    private val bundle: VerifiedBilpBundle,
    private val packageFile: File,
    private val pluginCacheRoot: File,
    private val moduleVersion: String,
    pluginSettings: Map<String, String> = emptyMap(),
    private val enabled: Boolean = true,
    private val enforcePosixPermissions: Boolean = true,
    private val dexStagingRoot: File? = null,
    private val clientLoader: ((MaterializeResult, String, Map<String, String>) -> PluginCommentVisibilityClient)? = null
) : CommentVisibilityPluginProvider {

    private val lock = Any()
    private val immutableSettings: Map<String, String> =
        Collections.unmodifiableMap(LinkedHashMap(pluginSettings))
    private val cachedAutoCheckOnSend: Boolean = parseAutoCheckSetting(immutableSettings)
    private val cachedRecheckDelayMs: Long = parseRecheckDelaySetting(immutableSettings)
    private val materializer = LazyPayloadMaterializer(
        rootDir = File(pluginCacheRoot, "comment_visibility_plugin")
    )

    @Volatile
    private var currentState: CommentVisibilityProviderState =
        if (enabled) CommentVisibilityProviderState.NOT_INSTALLED else CommentVisibilityProviderState.DISABLED

    @Volatile
    private var closed = false

    @Volatile
    private var activeClient: PluginCommentVisibilityClient? = null

    @Volatile
    private var clientAutoCheckSupported = true

    @Volatile
    private var clientRecheckDelaySupported = true

    override val state: CommentVisibilityProviderState
        get() = currentState

    override fun isAutoCheckOnSendEnabled(): Boolean {
        if (!enabled || closed) return false
        val client = activeClient
        if (client != null && clientAutoCheckSupported) {
            return try {
                client.isAutoCheckOnSendEnabled()
            } catch (_: LinkageError) {
                clientAutoCheckSupported = false
                cachedAutoCheckOnSend
            } catch (_: Throwable) {
                cachedAutoCheckOnSend
            }
        }
        return cachedAutoCheckOnSend
    }

    override fun delayedRecheckDelayMillis(): Long {
        if (!enabled || closed) return 0L
        val client = activeClient
        if (client != null && clientRecheckDelaySupported) {
            return try {
                client.delayedRecheckDelayMillis().coerceIn(0L, 600_000L)
            } catch (_: LinkageError) {
                clientRecheckDelaySupported = false
                cachedRecheckDelayMs
            } catch (_: Throwable) {
                cachedRecheckDelayMs
            }
        }
        return cachedRecheckDelayMs
    }

    override fun recentHistory(limit: Int): List<PluginCommentProbeHistoryEntry> {
        val client = activeClient ?: return emptyList()
        return try {
            client.recentHistory(limit.coerceIn(1, 64))
        } catch (_: LinkageError) {
            emptyList()
        } catch (_: Throwable) {
            emptyList()
        }
    }

    override fun clearHistory() {
        val client = activeClient ?: return
        try {
            client.clearHistory()
        } catch (_: LinkageError) {
        } catch (_: Throwable) {
        }
    }

    override fun probe(
        target: PluginCommentProbeTarget,
        cancellation: PluginCommentProbeCancellation
    ): PluginCommentProbeResult {
        if (cancellation.isCancelled) {
            return unavailable(target, PluginCommentProbeFailure.CANCELLED)
        }
        val (client, failure) = ensureClient()
        if (failure != null) return unavailable(target, failure)
        val ready = client ?: return unavailable(target, PluginCommentProbeFailure.UNKNOWN)
        return try {
            sanitizeResult(target, ready.probe(target, cancellation))
        } catch (_: Throwable) {
            if (cancellation.isCancelled) {
                unavailable(target, PluginCommentProbeFailure.CANCELLED)
            } else {
                unavailable(target, PluginCommentProbeFailure.UNKNOWN)
            }
        }
    }

    private fun ensureClient(): Pair<PluginCommentVisibilityClient?, PluginCommentProbeFailure?> {
        if (closed) return null to PluginCommentProbeFailure.CANCELLED
        if (!enabled) {
            currentState = CommentVisibilityProviderState.DISABLED
            return null to PluginCommentProbeFailure.ACCESS_UNAVAILABLE
        }
        activeClient?.let { return it to null }
        synchronized(lock) {
            if (closed) return null to PluginCommentProbeFailure.CANCELLED
            if (!enabled) {
                currentState = CommentVisibilityProviderState.DISABLED
                return null to PluginCommentProbeFailure.ACCESS_UNAVAILABLE
            }
            activeClient?.let { return it to null }

            val validation = CommentVisibilityAtomicValidator.validateBundle(bundle)
            if (!validation.valid) {
                currentState = validation.state
                return null to PluginCommentProbeFailure.CONTRACT_MISMATCH
            }

            currentState = CommentVisibilityProviderState.PREPARING
            val materialized = materializer.prepareCapability(
                packageFile = packageFile,
                bundle = bundle,
                capabilityId = CAPABILITY_COMMENT_VISIBILITY_EVIDENCE,
                runtimeAbi = null,
                enforcePosixPermissions = enforcePosixPermissions
            )
            if (materialized.status != MaterializeStatus.READY) {
                currentState = mapMaterializeFailure(materialized.status)
                return null to PluginCommentProbeFailure.ACCESS_UNAVAILABLE
            }

            return try {
                val created = if (clientLoader != null) {
                    clientLoader.invoke(materialized, moduleVersion, immutableSettings)
                } else {
                    loadClientFromMaterializedDex(materialized)
                }
                activeClient = created
                currentState = CommentVisibilityProviderState.READY
                created to null
            } catch (_: Throwable) {
                currentState = CommentVisibilityProviderState.FAILED
                null to PluginCommentProbeFailure.UNKNOWN
            }
        }
    }

    private fun loadClientFromMaterializedDex(materialized: MaterializeResult): PluginCommentVisibilityClient {
        check(materialized.dexFiles.isNotEmpty()) { "Missing comment visibility evidence dex" }
        val moduleParent = checkNotNull(
            BilpCommentVisibilityPluginProvider::class.java.classLoader
                ?: PluginCommentVisibilityFactory::class.java.classLoader
        )
        val bridgeParent = PluginApiBridgeClassLoader(moduleApiParent = moduleParent)
        val loader = PluginClassLoaderFactory.createCapabilityClassLoader(
            pluginId = bundle.manifest.id,
            versionCode = bundle.manifest.versionCode,
            packageSha256 = bundle.packageSha256,
            capabilityId = CAPABILITY_COMMENT_VISIBILITY_EVIDENCE,
            dexFiles = materialized.dexFiles,
            nativeSearchDir = null,
            parent = bridgeParent,
            dexStagingRoot = dexStagingRoot ?: materialized.capabilityDir,
            enforcePosixPermissions = enforcePosixPermissions
        )
        val clazz = checkNotNull(KavaMemberLookup.classOrNull(loader, FACTORY_CLASS)) {
            "Missing $FACTORY_CLASS in plugin DEX"
        }
        val ctor = checkNotNull(KavaMemberLookup.constructorOrNull(clazz)) {
            "Missing no-arg constructor on $FACTORY_CLASS"
        }
        val instance = ctor.newInstance()
        val factory = instance as? PluginCommentVisibilityFactory
            ?: error("$FACTORY_CLASS does not implement PluginCommentVisibilityFactory")
        return factory.open(moduleVersion, immutableSettings)
    }

    override fun close() {
        val toClose = synchronized(lock) {
            closed = true
            val current = activeClient
            activeClient = null
            current
        }
        try {
            toClose?.close()
        } catch (_: Throwable) {
        }
    }

    private fun mapMaterializeFailure(status: MaterializeStatus): CommentVisibilityProviderState = when (status) {
        MaterializeStatus.READY -> CommentVisibilityProviderState.READY
        MaterializeStatus.NOT_DECLARED -> CommentVisibilityProviderState.NOT_INSTALLED
        MaterializeStatus.HASH_MISMATCH -> CommentVisibilityProviderState.HASH_MISMATCH
        MaterializeStatus.ABI_UNSUPPORTED,
        MaterializeStatus.RESTART_REQUIRED,
        MaterializeStatus.FAILED -> CommentVisibilityProviderState.FAILED
    }

    companion object {
        internal const val FACTORY_CLASS = "com.bilab.plugin.comment.visibility.CommentVisibilityPluginFactory"
        private const val KEY_AUTO_CHECK = "plg.com.bilab.plugin.comment.visibility.auto_check_on_send"
        private const val KEY_RECHECK_DELAY = "plg.com.bilab.plugin.comment.visibility.recheck_delay"

        private fun parseAutoCheckSetting(settings: Map<String, String>): Boolean =
            when (settings[KEY_AUTO_CHECK]?.trim()?.lowercase()) {
                "false", "0", "no", "off" -> false
                else -> true
            }

        private fun parseRecheckDelaySetting(settings: Map<String, String>): Long =
            when (settings[KEY_RECHECK_DELAY]?.trim()) {
                "关闭", "off", "0", "false" -> 0L
                "30 秒", "30s", "30", "30000" -> 30_000L
                "180 秒", "180s", "180", "180000" -> 180_000L
                else -> 60_000L
            }

        private fun unavailable(target: PluginCommentProbeTarget, failure: PluginCommentProbeFailure) =
            PluginCommentProbeResult(
                verdict = PluginCommentVisibilityVerdict.INSUFFICIENT_EVIDENCE,
                failure = failure,
                seenInCurrentView = target.seenInCurrentView,
                filteredLocally = target.filteredLocally,
                isRootComment = target.targetRpid == target.rootRpid
            )

        internal fun sanitizeResult(
            target: PluginCommentProbeTarget,
            raw: PluginCommentProbeResult
        ): PluginCommentProbeResult = raw.copy(
            freshnessWindowMs = raw.freshnessWindowMs.coerceIn(1_000L, 3_600_000L),
            seenInCurrentView = target.seenInCurrentView,
            filteredLocally = target.filteredLocally,
            coveredPages = raw.coveredPages.coerceIn(0, 64),
            totalExpectedPages = raw.totalExpectedPages?.takeIf { it >= 0 },
            isRootComment = target.targetRpid == target.rootRpid,
            probeStrategy = raw.probeStrategy.take(64)
        )
    }
}

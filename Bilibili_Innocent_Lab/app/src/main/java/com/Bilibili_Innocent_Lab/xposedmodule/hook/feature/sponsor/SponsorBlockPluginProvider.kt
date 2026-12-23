// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.sponsor

import com.Bilibili_Innocent_Lab.xposedmodule.plugin.container.BilpPayloadKind
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.container.VerifiedBilpBundle
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.sandbox.LazyPayloadMaterializer
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.sandbox.MaterializeResult
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.sandbox.MaterializeStatus
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.sandbox.PluginApiBridgeClassLoader
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.sandbox.PluginClassLoaderFactory
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.state.PluginTrustOrigin
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.KavaMemberLookup
import com.bilab.plugin.api.model.PluginTier
import com.bilab.plugin.api.spi.PluginSponsorBlockClient
import com.bilab.plugin.api.spi.PluginSponsorBlockFactory
import com.bilab.plugin.api.spi.PluginSponsorCancellation
import com.bilab.plugin.api.spi.PluginSponsorFetchResult
import java.io.File
import java.util.Collections

internal const val OFFICIAL_SPONSORBLOCK_PLUGIN_ID = "com.bilab.plugin.sponsorblock"
internal const val CAPABILITY_SPONSORBLOCK_CLIENT = "host.player.sponsorblock_client"

internal enum class SponsorBlockProviderState {
    NOT_INSTALLED,
    DISABLED,
    PREPARING,
    READY,
    HASH_MISMATCH,
    FAILED
}

internal interface SponsorBlockPluginProvider : AutoCloseable {
    val state: SponsorBlockProviderState
    fun fetch(video: SponsorVideoId, cancellation: SponsorRequestCancellation): SponsorFetchResult
    override fun close() {}
}

internal object SponsorBlockAtomicValidator {
    data class ValidationResult(
        val valid: Boolean,
        val state: SponsorBlockProviderState,
        val detail: String = ""
    )

    fun validateBundle(bundle: VerifiedBilpBundle): ValidationResult {
        if (bundle.manifest.id != OFFICIAL_SPONSORBLOCK_PLUGIN_ID) {
            return ValidationResult(false, SponsorBlockProviderState.NOT_INSTALLED, "plugin_id_mismatch")
        }
        if (bundle.manifest.tier != PluginTier.SIGNED_CODE || bundle.trustOrigin != PluginTrustOrigin.OFFICIAL_SIGNED) {
            return ValidationResult(false, SponsorBlockProviderState.NOT_INSTALLED, "unsupported_tier")
        }
        if (bundle.manifest.minApiLevel < 2 || bundle.manifest.requires.none {
                !it.optional && it.capabilityId == CAPABILITY_SPONSORBLOCK_CLIENT
            }
        ) {
            return ValidationResult(false, SponsorBlockProviderState.NOT_INSTALLED, "missing_client_requirement")
        }
        val index = bundle.payloadIndex
            ?: return ValidationResult(false, SponsorBlockProviderState.HASH_MISMATCH, "missing_payload_index")
        val entries = index.entriesFor(CAPABILITY_SPONSORBLOCK_CLIENT, runtimeAbi = null)
        if (entries.none { it.kind == BilpPayloadKind.DEX }) {
            return ValidationResult(false, SponsorBlockProviderState.HASH_MISMATCH, "missing_client_dex")
        }
        if (entries.any { it.kind == BilpPayloadKind.NATIVE_LIB } || index.hasNativeEntriesFor(CAPABILITY_SPONSORBLOCK_CLIENT)) {
            return ValidationResult(false, SponsorBlockProviderState.HASH_MISMATCH, "unexpected_native_payload")
        }
        return ValidationResult(true, SponsorBlockProviderState.READY)
    }
}

/**
 * 官方 `.bilp v2` 纯 DEX 商单跳过插件的宿主提供器：
 * - 首次实际查询时才惰性物化 `host.player.sponsorblock_client` DEX 并经 `PluginApiBridgeClassLoader` 隔离加载；
 * - 将模块端持久化的插件设置（服务器预设与可选自定义地址）只读透传至插件工厂；
 * - 跨插件边界返回的所有商单片段与诊断原因均重新按宿主预算与白名单校验。
 */
internal class BilpSponsorBlockPluginProvider(
    private val bundle: VerifiedBilpBundle,
    private val packageFile: File,
    private val pluginCacheRoot: File,
    private val moduleVersion: String,
    pluginSettings: Map<String, String> = emptyMap(),
    private val enabled: Boolean = true,
    private val enforcePosixPermissions: Boolean = true,
    private val dexStagingRoot: File? = null,
    private val clientLoader: ((MaterializeResult, String, Map<String, String>) -> PluginSponsorBlockClient)? = null
) : SponsorBlockPluginProvider {

    private val lock = Any()
    private val immutableSettings: Map<String, String> =
        Collections.unmodifiableMap(LinkedHashMap(pluginSettings))
    private val materializer = LazyPayloadMaterializer(
        rootDir = File(pluginCacheRoot, "sponsorblock_plugin")
    )

    @Volatile
    private var currentState: SponsorBlockProviderState =
        if (enabled) SponsorBlockProviderState.NOT_INSTALLED else SponsorBlockProviderState.DISABLED

    @Volatile
    private var closed = false

    @Volatile
    private var activeClient: PluginSponsorBlockClient? = null

    override val state: SponsorBlockProviderState
        get() = currentState

    override fun fetch(
        video: SponsorVideoId,
        cancellation: SponsorRequestCancellation
    ): SponsorFetchResult {
        if (cancellation.isCancelled) return SponsorFetchResult.Unavailable("cancelled")
        val (client, failure) = ensureClient()
        if (failure != null) return failure
        val readyClient = client ?: return SponsorFetchResult.Unavailable("plugin-failed")
        val bridgedCancellation = object : PluginSponsorCancellation {
            override val isCancelled: Boolean get() = cancellation.isCancelled
            override fun onCancel(action: () -> Unit) = cancellation.onCancel(action)
        }
        return try {
            translateResult(readyClient.fetch(video.bvid, video.cid, video.hashPrefix, bridgedCancellation))
        } catch (_: Throwable) {
            if (cancellation.isCancelled) {
                SponsorFetchResult.Unavailable("cancelled")
            } else {
                SponsorFetchResult.Unavailable("plugin-failed")
            }
        }
    }

    private fun ensureClient(): Pair<PluginSponsorBlockClient?, SponsorFetchResult.Unavailable?> {
        if (closed) return null to SponsorFetchResult.Unavailable("closed")
        if (!enabled) {
            currentState = SponsorBlockProviderState.DISABLED
            return null to SponsorFetchResult.Unavailable("plugin-disabled")
        }
        activeClient?.let { return it to null }
        synchronized(lock) {
            if (closed) return null to SponsorFetchResult.Unavailable("closed")
            if (!enabled) {
                currentState = SponsorBlockProviderState.DISABLED
                return null to SponsorFetchResult.Unavailable("plugin-disabled")
            }
            activeClient?.let { return it to null }

            val validation = SponsorBlockAtomicValidator.validateBundle(bundle)
            if (!validation.valid) {
                currentState = validation.state
                return null to SponsorFetchResult.Unavailable(reasonForState(validation.state))
            }

            currentState = SponsorBlockProviderState.PREPARING
            val materialized = materializer.prepareCapability(
                packageFile = packageFile,
                bundle = bundle,
                capabilityId = CAPABILITY_SPONSORBLOCK_CLIENT,
                runtimeAbi = null,
                enforcePosixPermissions = enforcePosixPermissions
            )
            if (materialized.status != MaterializeStatus.READY) {
                currentState = mapMaterializeFailure(materialized.status)
                return null to SponsorFetchResult.Unavailable(reasonForState(currentState))
            }

            return try {
                val created = if (clientLoader != null) {
                    clientLoader.invoke(materialized, moduleVersion, immutableSettings)
                } else {
                    loadClientFromMaterializedDex(materialized)
                }
                activeClient = created
                currentState = SponsorBlockProviderState.READY
                created to null
            } catch (_: Throwable) {
                currentState = SponsorBlockProviderState.FAILED
                null to SponsorFetchResult.Unavailable("plugin-failed")
            }
        }
    }

    private fun loadClientFromMaterializedDex(materialized: MaterializeResult): PluginSponsorBlockClient {
        check(materialized.dexFiles.isNotEmpty()) { "Missing sponsorblock client dex" }
        val moduleParent = checkNotNull(
            BilpSponsorBlockPluginProvider::class.java.classLoader
                ?: PluginSponsorBlockFactory::class.java.classLoader
        )
        val bridgeParent = PluginApiBridgeClassLoader(moduleApiParent = moduleParent)
        val loader = PluginClassLoaderFactory.createCapabilityClassLoader(
            pluginId = bundle.manifest.id,
            versionCode = bundle.manifest.versionCode,
            packageSha256 = bundle.packageSha256,
            capabilityId = CAPABILITY_SPONSORBLOCK_CLIENT,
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
        val factory = instance as? PluginSponsorBlockFactory
            ?: error("$FACTORY_CLASS does not implement PluginSponsorBlockFactory")
        return factory.open(moduleVersion, immutableSettings)
    }

    override fun close() {
        val toClose = synchronized(lock) {
            closed = true
            val current = activeClient
            activeClient = null
            current
        }
        runCatching { toClose?.close() }
    }

    private fun mapMaterializeFailure(status: MaterializeStatus): SponsorBlockProviderState = when (status) {
        MaterializeStatus.READY -> SponsorBlockProviderState.READY
        MaterializeStatus.NOT_DECLARED -> SponsorBlockProviderState.NOT_INSTALLED
        MaterializeStatus.HASH_MISMATCH -> SponsorBlockProviderState.HASH_MISMATCH
        MaterializeStatus.ABI_UNSUPPORTED,
        MaterializeStatus.RESTART_REQUIRED,
        MaterializeStatus.FAILED -> SponsorBlockProviderState.FAILED
    }

    private fun reasonForState(state: SponsorBlockProviderState): String = when (state) {
        SponsorBlockProviderState.NOT_INSTALLED -> "plugin-not-installed"
        SponsorBlockProviderState.DISABLED -> "plugin-disabled"
        SponsorBlockProviderState.PREPARING -> "plugin-preparing"
        SponsorBlockProviderState.HASH_MISMATCH -> "plugin-hash-mismatch"
        SponsorBlockProviderState.READY,
        SponsorBlockProviderState.FAILED -> "plugin-failed"
    }

    companion object {
        internal const val FACTORY_CLASS = "com.bilab.plugin.sponsorblock.SponsorBlockPluginFactory"
        private const val MAX_SEGMENTS = 512
        private const val MAX_RETRY_AFTER_MS = 60_000L
        private val UUID_REGEX = Regex("[A-Za-z0-9_-]{1,128}")
        private val REASON_REGEX = Regex("[a-z0-9.-]{1,48}")

        internal fun translateResult(result: PluginSponsorFetchResult): SponsorFetchResult = when (result) {
            is PluginSponsorFetchResult.Available -> {
                val dedup = LinkedHashMap<String, SponsorSegment>()
                for (seg in result.segments.take(MAX_SEGMENTS)) {
                    if (!UUID_REGEX.matches(seg.uuid)) continue
                    if (seg.startMs < 0L || seg.startMs >= seg.endMs || seg.endMs > Int.MAX_VALUE) continue
                    if (seg.declaredDurationMs < 0L || seg.declaredDurationMs > Int.MAX_VALUE) continue
                    val converted = SponsorSegment(seg.uuid, seg.startMs, seg.endMs, seg.declaredDurationMs)
                    val previous = dedup.putIfAbsent(seg.uuid, converted)
                    if (previous != null && previous != converted) {
                        return SponsorFetchResult.Unavailable("invalid-response")
                    }
                }
                val summary = result.summary?.let { s ->
                    SponsorParseSummary(
                        total = s.total.coerceAtLeast(0),
                        category = s.category.coerceAtLeast(0),
                        action = s.action.coerceAtLeast(0),
                        cid = s.cid.coerceAtLeast(0),
                        invalid = s.invalid.coerceAtLeast(0)
                    )
                }
                SponsorFetchResult.Available(dedup.values.sortedBy { it.startMs }, summary)
            }

            is PluginSponsorFetchResult.Unavailable -> {
                val safeReason = result.reason.takeIf(REASON_REGEX::matches) ?: "plugin-error"
                val safeRetryAfter = result.retryAfterMs.coerceIn(0L, MAX_RETRY_AFTER_MS)
                SponsorFetchResult.Unavailable(safeReason, safeRetryAfter)
            }
        }
    }
}

internal object SponsorBlockProviderBridge {
    @Volatile
    private var provider: SponsorBlockPluginProvider? = null

    @Volatile
    private var bootstrapSettled: Boolean = false

    fun install(newProvider: SponsorBlockPluginProvider?) {
        provider = newProvider
    }

    fun markBootstrapSettled() {
        bootstrapSettled = true
    }

    fun activeProvider(): SponsorBlockPluginProvider? = provider

    fun isBootstrapSettled(): Boolean = bootstrapSettled

    fun status(): String {
        val active = provider ?: return if (bootstrapSettled) "not_installed" else "preparing"
        return when (active.state) {
            SponsorBlockProviderState.NOT_INSTALLED -> "not_installed"
            SponsorBlockProviderState.DISABLED -> "disabled"
            SponsorBlockProviderState.PREPARING -> "preparing"
            SponsorBlockProviderState.READY -> "ready"
            SponsorBlockProviderState.HASH_MISMATCH -> "hash_mismatch"
            SponsorBlockProviderState.FAILED -> "runtime_failed"
        }
    }

    fun resetForTest() {
        provider = null
        bootstrapSettled = false
    }
}

/**
 * 商单查询唯一数据源：严格经由已安装并启用的官方 SponsorBlock 插件获取商单片段。
 * - 宿主冷启动插件引导尚未结束时返回 `plugin-preparing` 并允许短时重试；
 * - 引导完成后若插件未安装/已禁用/被隔离，立即 fail-closed 返回 `plugin-not-installed`，不访问本地旧缓存也不直连任何外部站点。
 */
internal class PluginBackedSponsorSegmentSource(
    private val store: SponsorSegmentStore?,
    private val providerLookup: () -> SponsorBlockPluginProvider? = SponsorBlockProviderBridge::activeProvider,
    private val isBootstrapSettled: () -> Boolean = SponsorBlockProviderBridge::isBootstrapSettled,
    private val clock: () -> Long = System::currentTimeMillis
) : SponsorSegmentSource {
    override fun fetch(video: SponsorVideoId, cancellation: SponsorRequestCancellation): SponsorFetchResult {
        val provider = providerLookup()
        if (provider == null) {
            return if (!isBootstrapSettled()) {
                SponsorFetchResult.Unavailable(REASON_PLUGIN_PREPARING, PREPARING_RETRY_MS)
            } else {
                SponsorFetchResult.Unavailable(REASON_PLUGIN_NOT_INSTALLED, 0L)
            }
        }
        val network = SponsorSegmentSource { target, cancel -> provider.fetch(target, cancel) }
        return if (store != null) {
            SponsorCachingSource(network, store, clock).fetch(video, cancellation)
        } else {
            network.fetch(video, cancellation)
        }
    }

    companion object {
        const val REASON_PLUGIN_PREPARING = "plugin-preparing"
        const val REASON_PLUGIN_NOT_INSTALLED = "plugin-not-installed"
        const val PREPARING_RETRY_MS = 1_500L
    }
}

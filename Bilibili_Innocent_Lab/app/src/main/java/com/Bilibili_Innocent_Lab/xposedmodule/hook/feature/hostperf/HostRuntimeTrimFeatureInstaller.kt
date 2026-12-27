// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.hostperf

import android.graphics.Bitmap
import android.os.SystemClock
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.HostPerfOptimizationAdapter
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.HostPerfOptimizationPoints
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.FeatureInstallCoordinator
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.FeatureInstallResult
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.FeatureInstaller
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.FeatureRuntimeStage
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.HookEnvironment
import com.Bilibili_Innocent_Lab.xposedmodule.hook.modern.ModernHookParam
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.HostThreadGuard
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.KavaMemberLookup
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.ref.classOf
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.ref.isStatic
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.ref.makeAccessible
import io.github.jichuo1.meguviz.hook.api.ParameterAccess
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import java.nio.ByteBuffer
import java.util.WeakHashMap
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 宿主运行时精简优化安装器（`host_perf_runtime_trim`，独立开关默认关闭，仅主进程生效）。
 *
 * 收束覆盖 6 项经零信任复审保留并加固的低风险优化：
 * 1. `LogSetting.getLogcatPriority` / `getLogfilePriority` 初始化级别钳制至 `WARN`（零热路径开销，不盲猜字段、不吞 `event()`）；
 * 2. Fresco `DiskStorageCache` 磁盘驱逐防抖与 75% 滞回（锁内一致性读取、低存储自动让位、异常不锁冷却、去双自触发）；
 * 3. 首页内联播放卡片 `getInlineLogDescription` / `getInternalInlineLogDescription` 调试描述短路（仅非混淆基类 + `declaredClasses` 结构发现）；
 * 4. 广告计费/MMA/UI 上报精简（完全经 `HostPerfOptimizationAdapter` 跨版本适配复验，仅短路 `void` 分发/入队，不宽泛改写 `boolean` 门禁）；
 * 5. `OkHttpReporter.report` 与 `Neurons` 安全技术遥测子集（仅 `trackImage` / `trackNet` / `reportIjk`）；
 * 6. AVIF 静态图 `dav1d` 解码线程上限治理（`<= 1MP` 单线程、`> 1MP` 上限 2 线程）。
 */
internal class HostRuntimeTrimFeatureInstaller(
    private val enabled: Boolean,
    private val hostPerfOptProvider: () -> HostPerfOptimizationPoints? = { null }
) : FeatureInstaller {

    override val id: String = ID

    @Volatile
    var requiresAdaptationRetry: Boolean = false
        private set

    @Volatile
    private var adaptationFinished: Boolean = false

    private val installedHookKeys = linkedSetOf<String>()
    private val completedAdaptedFamilies = linkedSetOf<HostPerfOptimizationAdapter.Family>()
    private val adaptedReported = AtomicBoolean(false)
    private val observedReported = AtomicBoolean(false)
    private val appliedReported = AtomicBoolean(false)
    private val feeMmaLogged = AtomicBoolean(false)
    private val blogLogged = AtomicBoolean(false)
    private val frescoLogged = AtomicBoolean(false)
    private val inlineLogged = AtomicBoolean(false)
    private val telemetryLogged = AtomicBoolean(false)
    private val avifLogged = AtomicBoolean(false)

    private val blogBreaker = HostPerfHookSupport.CircuitBreaker()
    private val frescoBreaker = HostPerfHookSupport.CircuitBreaker()
    private val inlineBreaker = HostPerfHookSupport.CircuitBreaker()
    private val feeMmaBreaker = HostPerfHookSupport.CircuitBreaker()
    private val telemetryBreaker = HostPerfHookSupport.CircuitBreaker()
    private val avifBreaker = HostPerfHookSupport.CircuitBreaker()

    private class FrescoCacheClockState {
        @Volatile var lastEvictUptimeMs: Long = 0L
        @Volatile var lastLimitSyncUptimeMs: Long = 0L
        @Volatile var lowDiskSpace: Boolean = false
    }

    private val frescoCacheStatesLock = Any()
    private val frescoCacheStates = WeakHashMap<Any, FrescoCacheClockState>()
    private val frescoPurgeLock = Any()
    private val frescoLastPurgeMs = WeakHashMap<Any, Long>()
    @Volatile private var anyFrescoLowDiskSpace: Boolean = false
    private val frescoInternalEvict = ThreadLocal<Boolean>()

    /**
     * 在后台版本适配完成后执行末次补装。
     * 先置位 [adaptationFinished] 再执行 [FeatureInstallCoordinator.installAll]，
     * 保证最终上报的 `complete` 与 [requiresAdaptationRetry] 语义完全一致。
     */
    fun retryAdaptation(coordinator: FeatureInstallCoordinator) {
        if (!requiresAdaptationRetry) return
        adaptationFinished = true
        requiresAdaptationRetry = false
        coordinator.installAll(listOf(this))
    }

    fun markAdaptationFinished() {
        adaptationFinished = true
        requiresAdaptationRetry = false
    }

    @Synchronized
    override fun install(environment: HookEnvironment): FeatureInstallResult {
        if (!enabled) {
            requiresAdaptationRetry = false
            environment.reportStatus(CHANNEL_STATUS, "disabled")
            return FeatureInstallResult.Skipped("disabled")
        }
        if (!HostPerfHookSupport.isMainProcess(environment)) {
            requiresAdaptationRetry = false
            return FeatureInstallResult.Skipped("non-main-process")
        }
        val loader = environment.classLoader ?: run {
            requiresAdaptationRetry = false
            return FeatureInstallResult.Skipped("missing-class-loader")
        }
        val points = hostPerfOptProvider()
        val coverage = HostPerfHookSupport.UnitCoverage()

        installBLogPriorityClamp(environment, coverage)
        installFrescoDiskCacheOptimization(environment, loader, coverage)
        installInlineLogDescriptionCut(environment, coverage)
        installFeeMmaAndAdUiCut(environment, loader, points, coverage)
        installSafeTelemetryCut(environment, coverage)
        installAvifDecodeThreadCap(environment, coverage)

        val pendingAdapt = hasPendingAdaptedFamilies(loader)
        requiresAdaptationRetry = pendingAdapt

        val result = coverage.toInstallResult(pendingAdaptation = pendingAdapt)
        when (result) {
            is FeatureInstallResult.Installed -> {
                HostPerfHookSupport.reportOnce(
                    flag = adaptedReported,
                    env = environment,
                    featureId = ID,
                    stage = FeatureRuntimeStage.ADAPTED
                )
                val status = if (result.complete) {
                    "installed:${result.hookCount}"
                } else {
                    "partial:${result.hookCount}/${coverage.expectedUnits}"
                }
                environment.reportStatus(CHANNEL_STATUS, status)
                environment.logInfo(
                    "host_perf_runtime_trim_ok_$status",
                    "[BIL] 宿主运行时精简优化已安装: $status"
                )
            }
            is FeatureInstallResult.Skipped -> {
                environment.reportStatus(
                    CHANNEL_STATUS,
                    if (pendingAdapt) "pending-adapt" else result.reason
                )
            }
            FeatureInstallResult.Unverified -> Unit
        }
        return result
    }

    private fun hasPendingAdaptedFamilies(loader: ClassLoader): Boolean {
        if (adaptationFinished) return false
        for (family in HostPerfOptimizationAdapter.runtimeOptFamilies) {
            if (family !in completedAdaptedFamilies &&
                HostPerfOptimizationAdapter.applicable(loader, family)
            ) {
                return true
            }
        }
        return false
    }

    private fun recordObserved(environment: HookEnvironment) {
        HostPerfHookSupport.reportOnce(
            flag = observedReported,
            env = environment,
            featureId = ID,
            stage = FeatureRuntimeStage.OBSERVED
        )
    }

    private fun recordApplied(
        environment: HookEnvironment,
        unitFlag: AtomicBoolean,
        logKey: String,
        logMessage: String
    ) {
        HostPerfHookSupport.reportOnce(
            flag = appliedReported,
            env = environment,
            featureId = ID,
            stage = FeatureRuntimeStage.APPLIED
        )
        if (unitFlag.compareAndSet(false, true)) {
            HostThreadGuard.run("host_perf.applied_log") {
                environment.logInfo(logKey, logMessage)
            }
        }
    }

    private fun registerUnitHook(
        environment: HookEnvironment,
        coverage: HostPerfHookSupport.UnitCoverage,
        hookKey: String,
        method: Method,
        access: ParameterAccess = ParameterAccess.READ_ARGS_VIEW,
        breaker: HostPerfHookSupport.CircuitBreaker,
        before: (ModernHookParam.() -> Unit)? = null,
        after: (ModernHookParam.() -> Unit)? = null
    ): Boolean {
        coverage.addExpected(1)
        if (hookKey in installedHookKeys) {
            coverage.recordSuccess(1)
            return true
        }
        val ok = HostPerfHookSupport.registerExactGuarded(
            env = environment,
            featureId = ID,
            hookKey = hookKey,
            method = method,
            access = access,
            breaker = breaker,
            before = before,
            after = after
        )
        coverage.record(ok)
        if (ok) installedHookKeys += hookKey
        return ok
    }

    private fun registerVoidShortCircuit(
        environment: HookEnvironment,
        coverage: HostPerfHookSupport.UnitCoverage,
        hookKey: String,
        method: Method,
        breaker: HostPerfHookSupport.CircuitBreaker,
        unitFlag: AtomicBoolean,
        logKey: String,
        logMessage: String
    ): Boolean = registerUnitHook(
        environment = environment,
        coverage = coverage,
        hookKey = hookKey,
        method = method,
        access = ParameterAccess.NO_ARGS,
        breaker = breaker,
        before = {
            recordObserved(environment)
            result = null
            recordApplied(environment, unitFlag, logKey, logMessage)
        }
    )

    private fun registerInlineDescCut(
        environment: HookEnvironment,
        coverage: HostPerfHookSupport.UnitCoverage,
        hookKey: String,
        method: Method
    ): Boolean = registerUnitHook(
        environment = environment,
        coverage = coverage,
        hookKey = hookKey,
        method = method,
        access = ParameterAccess.NO_ARGS,
        breaker = inlineBreaker,
        before = {
            recordObserved(environment)
            val target = instance
            result = if (target != null) {
                "PegasusInline@${Integer.toHexString(System.identityHashCode(target))}"
            } else {
                "PegasusInline"
            }
            recordApplied(
                environment,
                inlineLogged,
                "host_perf_runtime_trim_inline_log",
                "[BIL] 已短路首页内联卡片调试日志描述构建"
            )
        }
    )

    // region 1. BLog LogSetting 优先级钳制

    private fun installBLogPriorityClamp(
        environment: HookEnvironment,
        coverage: HostPerfHookSupport.UnitCoverage
    ) {
        val logSettingClass = HostPerfHookSupport.resolveClassTracked(
            environment,
            "$ID.blog_log_setting",
            BLOG_LOG_SETTING_CLASS
        ) ?: return

        for (getterName in arrayOf("getLogcatPriority", "getLogfilePriority")) {
            val hookKey = "$ID.blog_setting_$getterName"
            val getter = environment.hookPoints.resolveExact(hookKey, logSettingClass, getterName)
                ?.takeIf {
                    !it.isStatic &&
                        !Modifier.isAbstract(it.modifiers) &&
                        it.returnType == Int::class.javaPrimitiveType
                }
            if (getter == null) {
                coverage.addExpected(1)
                coverage.recordFailure(1)
                continue
            }
            registerUnitHook(
                environment = environment,
                coverage = coverage,
                hookKey = hookKey,
                method = getter,
                access = ParameterAccess.NO_ARGS,
                breaker = blogBreaker,
                after = after@ {
                    recordObserved(environment)
                    val raw = result as? Int ?: return@after
                    val clamped = HostRuntimeTrimPolicy.clampBLogPriority(raw)
                    if (clamped != raw) {
                        result = clamped
                        recordApplied(
                            environment,
                            blogLogged,
                            "host_perf_runtime_trim_blog",
                            "[BIL] 已启用 LogSetting 日志优先级阈值钳制(minLevel=WARN)"
                        )
                    }
                }
            )
        }
    }

    // endregion

    // region 2. Fresco 磁盘缓存驱逐防抖与低存储保底

    private fun installFrescoDiskCacheOptimization(
        environment: HookEnvironment,
        loader: ClassLoader,
        coverage: HostPerfHookSupport.UnitCoverage
    ) {
        val cacheClass = HostPerfHookSupport.resolveClassTracked(
            environment,
            "$ID.fresco_disk_cache",
            FRESCO_DISK_CACHE_CLASS
        ) ?: return
        fun failFrescoStructure() {
            coverage.addExpected(1)
            coverage.recordFailure(1)
        }
        val evictionReasonClass = HostPerfHookSupport.resolveClassTracked(
            environment,
            "$ID.fresco_eviction_reason",
            FRESCO_EVICTION_REASON_CLASS
        ) ?: return failFrescoStructure()

        val cacheFullReason = HostPerfHookSupport.resolveFieldTracked(
            environment,
            "$ID.fresco_cache_full_reason",
            evictionReasonClass,
            "CACHE_FULL"
        )?.takeIf { it.isStatic }?.let { runCatching { it.get(null) }.getOrNull() }
            ?: return failFrescoStructure()

        val maybeEvictMethod = environment.hookPoints.resolveExact(
            "$ID.fresco_maybe_evict",
            cacheClass,
            "maybeEvictFilesInCacheDir"
        )?.takeIf { !it.isStatic && it.returnType == Void.TYPE } ?: return failFrescoStructure()

        val evictAboveSizeMethod = environment.hookPoints.resolveExact(
            "$ID.fresco_evict_above_size",
            cacheClass,
            "evictAboveSize",
            Long::class.javaPrimitiveType!!,
            evictionReasonClass
        )?.takeIf { !it.isStatic && it.returnType == Void.TYPE } ?: return failFrescoStructure()

        val lockField = HostPerfHookSupport.resolveFieldTracked(environment, "$ID.fresco_lock", cacheClass, "mLock")
            ?: return failFrescoStructure()
        val statsField = HostPerfHookSupport.resolveFieldTracked(environment, "$ID.fresco_stats", cacheClass, "mCacheStats")
            ?: return failFrescoStructure()
        val sizeLimitField = HostPerfHookSupport.resolveFieldTracked(environment, "$ID.fresco_limit", cacheClass, "mCacheSizeLimit")
            ?: return failFrescoStructure()
        val minLimitField = HostPerfHookSupport.resolveFieldTracked(environment, "$ID.fresco_min_limit", cacheClass, "mCacheSizeLimitMinimum")
            ?: return failFrescoStructure()
        val lastUpdateField = HostPerfHookSupport.resolveFieldTracked(environment, "$ID.fresco_last_update", cacheClass, "mCacheSizeLastUpdateTime")
            ?: return failFrescoStructure()
        val clockField = HostPerfHookSupport.resolveFieldTracked(environment, "$ID.fresco_clock", cacheClass, "mClock")
            ?: return failFrescoStructure()
        val defaultLimitField = KavaMemberLookup.fieldOrNull(cacheClass, "mDefaultCacheSizeLimit")
            ?.takeIf { !it.isStatic && it.type == Long::class.javaPrimitiveType && it.makeAccessible() }
        val updatePeriodField = KavaMemberLookup.fieldOrNull(cacheClass, "FILECACHE_SIZE_UPDATE_PERIOD_MS")
            ?.takeIf { it.isStatic && it.makeAccessible() }
        val updatePeriodMs = updatePeriodField?.let { runCatching { it.getLong(null) }.getOrNull() }
            ?.takeIf { it > 0L } ?: DEFAULT_FRESCO_SIZE_UPDATE_PERIOD_MS

        val statsClass = statsField.type
        val isInitializedMethod = environment.hookPoints.resolveExact(
            "$ID.fresco_stats_init",
            statsClass,
            "isInitialized"
        )?.takeIf { !it.isStatic && it.returnType == Boolean::class.javaPrimitiveType } ?: return failFrescoStructure()
        val getSizeMethod = environment.hookPoints.resolveExact(
            "$ID.fresco_stats_size",
            statsClass,
            "getSize"
        )?.takeIf { !it.isStatic && it.returnType == Long::class.javaPrimitiveType } ?: return failFrescoStructure()
        val clockNowMethod = KavaMemberLookup.inheritedMethodOrNull(clockField.type, "now")
            ?.takeIf { !it.isStatic && it.parameterCount == 0 && it.makeAccessible() } ?: return failFrescoStructure()

        registerUnitHook(
            environment = environment,
            coverage = coverage,
            hookKey = "$ID.fresco_maybe_evict",
            method = maybeEvictMethod,
            access = ParameterAccess.NO_ARGS,
            breaker = frescoBreaker,
            before = before@ {
                recordObserved(environment)
                val cache = instance ?: return@before
                val lock = lockField.get(cache) ?: return@before
                val stats = statsField.get(cache) ?: return@before
                val clock = clockField.get(cache) ?: return@before
                val state = frescoStateFor(cache)

                synchronized(lock) {
                    if (isInitializedMethod.invoke(stats) != true) return@before
                    val lastUpdate = lastUpdateField.getLong(cache)
                    if (lastUpdate == -1L) return@before
                    val clockNow = clockNowMethod.invoke(clock) as? Long ?: return@before
                    if (clockNow - lastUpdate > updatePeriodMs) return@before

                    val currentLimit = sizeLimitField.getLong(cache)
                    if (currentLimit <= 0L) return@before
                    val defaultLimit = defaultLimitField?.getLong(cache) ?: 0L
                    val lowDiskSpace = HostRuntimeTrimPolicy.isLowDiskSpaceMode(currentLimit, defaultLimit)
                    updateFrescoLowDiskSpace(state, lowDiskSpace)
                    // 低存储模式立即交还原生执行 updateFileCacheSizeLimit 与完整驱逐，严禁延迟。
                    if (lowDiskSpace) return@before

                    val currentSize = getSizeMethod.invoke(stats) as? Long ?: return@before
                    val uptimeNow = SystemClock.uptimeMillis()

                    if (currentSize <= currentLimit) {
                        if (HostRuntimeTrimPolicy.shouldSkipFrescoSizeLimitSync(
                                lastCheckUptimeMs = state.lastLimitSyncUptimeMs,
                                nowUptimeMs = uptimeNow,
                                lowDiskSpace = false
                            )
                        ) {
                            result = null
                        } else {
                            state.lastLimitSyncUptimeMs = uptimeNow
                        }
                        return@before
                    }

                    if (HostRuntimeTrimPolicy.shouldDeferFrescoEviction(
                            cacheSize = currentSize,
                            cacheLimit = currentLimit,
                            lastEvictUptimeMs = state.lastEvictUptimeMs,
                            nowUptimeMs = uptimeNow,
                            lowDiskSpace = false
                        )
                    ) {
                        result = null
                        recordApplied(
                            environment,
                            frescoLogged,
                            "host_perf_runtime_trim_fresco",
                            "[BIL] 已生效 Fresco 磁盘缓存驱逐防抖与 75% 滞回优化"
                        )
                        return@before
                    }

                    val minLimit = minLimitField.getLong(cache)
                    val targetSize = HostRuntimeTrimPolicy.computeFrescoTargetSize(currentLimit, minLimit)
                    frescoInternalEvict.set(true)
                    try {
                        evictAboveSizeMethod.invoke(cache, targetSize, cacheFullReason)
                    } finally {
                        frescoInternalEvict.remove()
                    }
                    // 仅在驱逐成功返回后刷新冷却时间戳，防止 I/O 异常时误锁死 60s 冷却。
                    state.lastEvictUptimeMs = SystemClock.uptimeMillis()
                }
                result = null
                recordApplied(
                    environment,
                    frescoLogged,
                    "host_perf_runtime_trim_fresco",
                    "[BIL] 已生效 Fresco 磁盘缓存驱逐防抖与 75% 滞回优化"
                )
            }
        )

        registerUnitHook(
            environment = environment,
            coverage = coverage,
            hookKey = "$ID.fresco_evict_above_size",
            method = evictAboveSizeMethod,
            access = ParameterAccess.MUTABLE_ARGS,
            breaker = frescoBreaker,
            before = before@ {
                if (frescoInternalEvict.get() == true) return@before
                recordObserved(environment)
                val cache = instance ?: return@before
                if (argOrNull(1) !== cacheFullReason) return@before
                val desired = argOrNull(0) as? Long ?: return@before
                val limit = sizeLimitField.getLong(cache)
                if (limit <= 0L) return@before
                val defaultLimit = defaultLimitField?.getLong(cache) ?: 0L
                val lowDiskSpace = HostRuntimeTrimPolicy.isLowDiskSpaceMode(limit, defaultLimit)
                updateFrescoLowDiskSpace(frescoStateFor(cache), lowDiskSpace)
                if (lowDiskSpace) {
                    return@before
                }
                val minLimit = minLimitField.getLong(cache)
                val target = HostRuntimeTrimPolicy.computeFrescoTargetSize(limit, minLimit)
                if (target < desired) {
                    args[0] = target
                }
            },
            after = after@ {
                if (hasThrowable || frescoInternalEvict.get() == true) return@after
                val cache = instance ?: return@after
                if (argOrNull(1) !== cacheFullReason) return@after
                val state = frescoStateFor(cache)
                val limit = sizeLimitField.getLong(cache)
                val defaultLimit = defaultLimitField?.getLong(cache) ?: 0L
                val lowDiskSpace = HostRuntimeTrimPolicy.isLowDiskSpaceMode(limit, defaultLimit)
                updateFrescoLowDiskSpace(state, lowDiskSpace)
                if (lowDiskSpace) return@after
                state.lastEvictUptimeMs = SystemClock.uptimeMillis()
            }
        )

        val storageClass = HostPerfHookSupport.resolveClassTracked(
            environment,
            "$ID.fresco_default_disk_storage",
            FRESCO_DEFAULT_DISK_STORAGE_CLASS
        )
        if (storageClass != null) {
            val purgeMethod = environment.hookPoints.resolveExact(
                "$ID.fresco_purge_unexpected",
                storageClass,
                "purgeUnexpectedResources"
            )?.takeIf { !it.isStatic && it.returnType == Void.TYPE }
            if (purgeMethod != null) {
                registerUnitHook(
                    environment = environment,
                    coverage = coverage,
                    hookKey = "$ID.fresco_purge_unexpected",
                    method = purgeMethod,
                    access = ParameterAccess.NO_ARGS,
                    breaker = frescoBreaker,
                    before = before@ {
                        val storage = instance ?: return@before
                        if (anyFrescoLowDiskSpace) return@before
                        val now = SystemClock.uptimeMillis()
                        val skip = synchronized(frescoPurgeLock) {
                            val last = frescoLastPurgeMs[storage] ?: 0L
                            HostRuntimeTrimPolicy.shouldSkipFrescoPurge(last, now, lowDiskSpace = false)
                        }
                        if (skip) result = null
                    },
                    after = after@ {
                        if (hasThrowable) return@after
                        val storage = instance ?: return@after
                        val now = SystemClock.uptimeMillis()
                        synchronized(frescoPurgeLock) {
                            frescoLastPurgeMs[storage] = now
                        }
                    }
                )
            }
        }
    }

    // endregion

    // region 3. 首页内联播放调试日志描述短路（零混淆名、零全局 Uri Hook）

    private fun installInlineLogDescriptionCut(
        environment: HookEnvironment,
        coverage: HostPerfHookSupport.UnitCoverage
    ) {
        val inlinePlayItemClass = HostPerfHookSupport.resolveClassTracked(
            environment,
            "$ID.inline_play_item",
            INLINE_PLAY_ITEM_CLASS
        )
        if (inlinePlayItemClass != null) {
            for (ownerName in arrayOf(BASE_PEGASUS_PLAYER_DATA_CLASS, BASE_PLAYER_ITEM_CLASS)) {
                val ownerSimple = ownerName.substringAfterLast('.')
                val ownerClass = HostPerfHookSupport.resolveClassTracked(
                    environment,
                    "$ID.inline_owner_$ownerSimple",
                    ownerName
                ) ?: continue
                val playItemImpls = HostPerfHookSupport.resolveNestedSubtypes(
                    ownerClass = ownerClass,
                    superType = inlinePlayItemClass,
                    includeOwner = true
                )
                for (implClass in playItemImpls) {
                    val getLogDesc = KavaMemberLookup.declaredMethods(implClass, makeAccessible = true) {
                        !it.isStatic &&
                            !Modifier.isAbstract(it.modifiers) &&
                            it.name == "getInlineLogDescription" &&
                            it.parameterCount == 0 &&
                            isSafeStringReturnType(it.returnType)
                    }.singleOrNull() ?: continue
                    registerInlineDescCut(
                        environment = environment,
                        coverage = coverage,
                        hookKey = "$ID.inline_log_desc_${ownerSimple}_${implClass.simpleName}",
                        method = getLogDesc
                    )
                }
            }
        }

        val basePlayerItemClass = HostPerfHookSupport.resolveClassTracked(
            environment,
            "$ID.inline_base_player_item",
            BASE_PLAYER_ITEM_CLASS
        ) ?: return
        val internalLogMethod = KavaMemberLookup.declaredMethods(basePlayerItemClass, makeAccessible = true) {
            !it.isStatic &&
                !Modifier.isAbstract(it.modifiers) &&
                it.name == "getInternalInlineLogDescription" &&
                it.parameterCount == 0 &&
                isSafeStringReturnType(it.returnType)
        }.singleOrNull() ?: return
        registerInlineDescCut(
            environment = environment,
            coverage = coverage,
            hookKey = "$ID.inline_internal_log_desc_base_item",
            method = internalLogMethod
        )
    }

    // endregion

    // region 4. FeeMMA / AdUI 广告上报精简（完全由 HostPerfOptimizationAdapter 驱动）

    private fun installFeeMmaAndAdUiCut(
        environment: HookEnvironment,
        loader: ClassLoader,
        points: HostPerfOptimizationPoints?,
        coverage: HostPerfHookSupport.UnitCoverage
    ) {
        installFeeMmaProcessorHooks(environment, loader, points, coverage)
        installFeeMmaFacadeHooks(environment, loader, points, coverage)
        installFeeMmaBaseReporterHooks(environment, loader, points, coverage)
        installAdUiDispatcherHooks(environment, loader, points, coverage)
        installAdUiQueueHooks(environment, loader, points, coverage)
    }

    private fun installFeeMmaProcessorHooks(
        environment: HookEnvironment,
        loader: ClassLoader,
        points: HostPerfOptimizationPoints?,
        coverage: HostPerfHookSupport.UnitCoverage
    ) {
        val family = HostPerfOptimizationAdapter.Family.FEE_MMA_PROCESSOR
        if (!HostPerfOptimizationAdapter.applicable(loader, family)) return
        val baseRecordClass = HostPerfHookSupport.resolveClassTracked(
            environment,
            "$ID.fee_mma_base_record",
            HostPerfOptimizationAdapter.FEE_MMA_BASE_RECORD
        ) ?: return
        val processorClass = HostPerfOptimizationAdapter.resolveClass(loader, family, points)
        if (processorClass == null) {
            coverage.addExpected(1)
            coverage.recordFailure(1)
            return
        }
        val dispatchMethods = HostPerfOptimizationAdapter.findFeeMmaDispatchMethods(processorClass, baseRecordClass)
        if (dispatchMethods.isEmpty()) {
            coverage.addExpected(1)
            coverage.recordFailure(1)
            return
        }
        var allOk = true
        for (dispatchMethod in dispatchMethods) {
            val sig = HostPerfHookSupport.methodSignatureTag(dispatchMethod)
            val ok = registerVoidShortCircuit(
                environment, coverage, "$ID.fee_mma_dispatch_$sig", dispatchMethod,
                feeMmaBreaker, feeMmaLogged, LOG_KEY_FEE_MMA, LOG_MSG_FEE_MMA
            )
            if (!ok) allOk = false
        }
        if (allOk) completedAdaptedFamilies += family
    }

    private fun installFeeMmaFacadeHooks(
        environment: HookEnvironment,
        loader: ClassLoader,
        points: HostPerfOptimizationPoints?,
        coverage: HostPerfHookSupport.UnitCoverage
    ) {
        val family = HostPerfOptimizationAdapter.Family.FEE_MMA_FACADE
        if (!HostPerfOptimizationAdapter.applicable(loader, family)) return
        val adReportInfoClass = HostPerfHookSupport.resolveClassTracked(
            environment,
            "$ID.fee_mma_ad_report_info",
            HostPerfOptimizationAdapter.AD_REPORT_INFO
        ) ?: return
        val facadeClass = HostPerfOptimizationAdapter.resolveClass(loader, family, points)
        if (facadeClass == null) {
            coverage.addExpected(1)
            coverage.recordFailure(1)
            return
        }
        // 仅短路 void 上报入口，严禁对 boolean 门禁方法一刀切返回 false 误伤广告/商单交互。
        val entryMethods = KavaMemberLookup.declaredMethods(facadeClass, makeAccessible = true) { method ->
            val isDefaultBridge = method.isStatic &&
                method.parameterCount >= 3 &&
                method.parameterTypes[0] == facadeClass &&
                method.parameterTypes[method.parameterCount - 2] == Int::class.javaPrimitiveType &&
                method.parameterTypes[method.parameterCount - 1] == Any::class.java
            !Modifier.isAbstract(method.modifiers) &&
                !method.isBridge &&
                !method.isSynthetic &&
                !isDefaultBridge &&
                method.returnType == Void.TYPE &&
                method.parameterTypes.any { it == adReportInfoClass }
        }
        if (entryMethods.isEmpty()) {
            coverage.addExpected(1)
            coverage.recordFailure(1)
            return
        }
        var allOk = true
        for (method in entryMethods) {
            val sig = HostPerfHookSupport.methodSignatureTag(method)
            val ok = registerVoidShortCircuit(
                environment, coverage, "$ID.fee_mma_facade_$sig", method,
                feeMmaBreaker, feeMmaLogged, LOG_KEY_FEE_MMA, LOG_MSG_FEE_MMA
            )
            if (!ok) allOk = false
        }
        if (allOk) completedAdaptedFamilies += family
    }

    private fun installFeeMmaBaseReporterHooks(
        environment: HookEnvironment,
        loader: ClassLoader,
        points: HostPerfOptimizationPoints?,
        coverage: HostPerfHookSupport.UnitCoverage
    ) {
        val family = HostPerfOptimizationAdapter.Family.FEE_MMA_BASE_REPORTER
        if (!HostPerfOptimizationAdapter.applicable(loader, family)) return
        val baseReporterClass = HostPerfOptimizationAdapter.resolveClass(loader, family, points)
        if (baseReporterClass == null) {
            coverage.addExpected(1)
            coverage.recordFailure(1)
            return
        }
        val replayMethod = KavaMemberLookup.declaredMethods(baseReporterClass, makeAccessible = true) {
            !it.isStatic &&
                !Modifier.isAbstract(it.modifiers) &&
                !it.isBridge &&
                !it.isSynthetic &&
                it.returnType == Void.TYPE &&
                it.parameterCount == 1 &&
                it.parameterTypes[0] == Int::class.javaPrimitiveType
        }.singleOrNull()
        if (replayMethod == null) {
            coverage.addExpected(1)
            coverage.recordFailure(1)
            return
        }
        val ok = registerVoidShortCircuit(
            environment, coverage, "$ID.fee_mma_replay_${HostPerfHookSupport.methodSignatureTag(replayMethod)}",
            replayMethod, feeMmaBreaker, feeMmaLogged, LOG_KEY_FEE_MMA, LOG_MSG_FEE_MMA
        )
        if (ok) completedAdaptedFamilies += family
    }

    private fun installAdUiDispatcherHooks(
        environment: HookEnvironment,
        loader: ClassLoader,
        points: HostPerfOptimizationPoints?,
        coverage: HostPerfHookSupport.UnitCoverage
    ) {
        val family = HostPerfOptimizationAdapter.Family.AD_UI_EVENT_DISPATCHER
        if (!HostPerfOptimizationAdapter.applicable(loader, family)) return
        val reportPresetClass = HostPerfHookSupport.resolveClassTracked(
            environment,
            "$ID.ad_ui_report_preset",
            HostPerfOptimizationAdapter.AD_REPORT_PRESET
        ) ?: return
        val dispatcherClass = HostPerfOptimizationAdapter.resolveClass(loader, family, points)
        if (dispatcherClass == null) {
            coverage.addExpected(1)
            coverage.recordFailure(1)
            return
        }
        val dispatchMethods = HostPerfOptimizationAdapter.findAdUiDispatcherMethods(
            dispatcherClass,
            reportPresetClass
        )
        if (dispatchMethods.isEmpty()) {
            coverage.addExpected(1)
            coverage.recordFailure(1)
            return
        }
        var allOk = true
        for (dispatchMethod in dispatchMethods) {
            val sig = HostPerfHookSupport.methodSignatureTag(dispatchMethod)
            val ok = registerVoidShortCircuit(
                environment, coverage, "$ID.ad_ui_dispatch_$sig", dispatchMethod,
                feeMmaBreaker, feeMmaLogged, LOG_KEY_FEE_MMA, LOG_MSG_FEE_MMA
            )
            if (!ok) allOk = false
        }
        if (allOk) completedAdaptedFamilies += family
    }

    private fun installAdUiQueueHooks(
        environment: HookEnvironment,
        loader: ClassLoader,
        points: HostPerfOptimizationPoints?,
        coverage: HostPerfHookSupport.UnitCoverage
    ) {
        val family = HostPerfOptimizationAdapter.Family.AD_UI_EVENT_QUEUE
        if (!HostPerfOptimizationAdapter.applicable(loader, family)) return
        val fastJsonObjectClass = HostPerfHookSupport.resolveClassTracked(
            environment,
            "$ID.ad_ui_fastjson",
            HostPerfOptimizationAdapter.FASTJSON_OBJECT
        ) ?: return
        val queueClass = HostPerfOptimizationAdapter.resolveClass(loader, family, points)
        if (queueClass == null) {
            coverage.addExpected(2)
            coverage.recordFailure(2)
            return
        }
        val enqueueMethod = KavaMemberLookup.declaredMethods(queueClass, makeAccessible = true) {
            it.isStatic &&
                !it.isBridge &&
                !it.isSynthetic &&
                it.returnType == Void.TYPE &&
                it.parameterCount == 1 &&
                it.parameterTypes[0] == fastJsonObjectClass
        }.singleOrNull()
        val flushMethod = KavaMemberLookup.declaredMethods(queueClass, makeAccessible = true) {
            it.isStatic &&
                !it.isBridge &&
                !it.isSynthetic &&
                it.returnType == Void.TYPE &&
                it.parameterCount == 1 &&
                it.parameterTypes[0] == Boolean::class.javaPrimitiveType
        }.singleOrNull()
        if (enqueueMethod == null || flushMethod == null) {
            coverage.addExpected(2)
            coverage.recordFailure(2)
            return
        }
        var allOk = true
        for (method in listOf(enqueueMethod, flushMethod)) {
            val sig = HostPerfHookSupport.methodSignatureTag(method)
            val ok = registerVoidShortCircuit(
                environment, coverage, "$ID.ad_ui_queue_$sig", method,
                feeMmaBreaker, feeMmaLogged, LOG_KEY_FEE_MMA, LOG_MSG_FEE_MMA
            )
            if (!ok) allOk = false
        }
        if (allOk) completedAdaptedFamilies += family
    }

    // endregion

    // region 5. OkHttpReporter & Neurons 安全技术遥测子集

    private fun installSafeTelemetryCut(
        environment: HookEnvironment,
        coverage: HostPerfHookSupport.UnitCoverage
    ) {
        val reporterClass = HostPerfHookSupport.resolveClassTracked(
            environment,
            "$ID.okhttp_reporter",
            OKHTTP_REPORTER_CLASS
        )
        if (reporterClass != null) {
            val reportMethod = KavaMemberLookup.declaredMethods(reporterClass, makeAccessible = true) {
                !it.isStatic &&
                    Modifier.isPublic(it.modifiers) &&
                    !Modifier.isAbstract(it.modifiers) &&
                    it.name == "report" &&
                    it.parameterCount == 1 &&
                    it.returnType == Void.TYPE &&
                    !it.parameterTypes[0].isPrimitive &&
                    it.parameterTypes[0] != String::class.java
            }.singleOrNull()
            if (reportMethod != null) {
                registerVoidShortCircuit(
                    environment, coverage,
                    "$ID.okhttp_reporter_${HostPerfHookSupport.methodSignatureTag(reportMethod)}",
                    reportMethod, telemetryBreaker, telemetryLogged, LOG_KEY_TELEMETRY, LOG_MSG_TELEMETRY
                )
            } else {
                coverage.addExpected(1)
                coverage.recordFailure(1)
            }
        }

        val neuronsClass = HostPerfHookSupport.resolveClassTracked(
            environment,
            "$ID.neurons",
            NEURONS_CLASS
        ) ?: return
        val telemetryMethods = KavaMemberLookup.declaredMethods(neuronsClass, makeAccessible = true) {
            Modifier.isPublic(it.modifiers) &&
                !Modifier.isAbstract(it.modifiers) &&
                !it.isBridge &&
                !it.isSynthetic &&
                it.returnType == Void.TYPE &&
                HostRuntimeTrimPolicy.isSafeNeuronTelemetryMethod(it.name)
        }
        if (telemetryMethods.isEmpty()) {
            coverage.addExpected(1)
            coverage.recordFailure(1)
            return
        }
        for (method in telemetryMethods) {
            val sig = HostPerfHookSupport.methodSignatureTag(method)
            registerVoidShortCircuit(
                environment, coverage, "$ID.neurons_$sig", method,
                telemetryBreaker, telemetryLogged, LOG_KEY_TELEMETRY, LOG_MSG_TELEMETRY
            )
        }
    }

    // endregion

    // region 6. AVIF dav1d 解码线程上限治理

    private fun installAvifDecodeThreadCap(
        environment: HookEnvironment,
        coverage: HostPerfHookSupport.UnitCoverage
    ) {
        val intType = classOf<Int>()
        val boolType = classOf<Boolean>()

        fun hookDecodeMethod(hookTag: String, className: String, onlyIfNative: Boolean): Boolean {
            val clazz = HostPerfHookSupport.resolveClassTracked(environment, hookTag, className) ?: return false
            val decodeMethod = KavaMemberLookup.declaredMethods(clazz, makeAccessible = true) {
                !it.isStatic &&
                    it.name == "decode" &&
                    it.returnType == boolType &&
                    it.parameterCount == 4 &&
                    it.parameterTypes[0] == ByteBuffer::class.java &&
                    it.parameterTypes[1] == intType &&
                    it.parameterTypes[2] == Bitmap::class.java &&
                    it.parameterTypes[3] == intType
            }.singleOrNull() ?: return false
            if (onlyIfNative && !Modifier.isNative(decodeMethod.modifiers)) {
                return false
            }
            return registerUnitHook(
                environment = environment,
                coverage = coverage,
                hookKey = hookTag,
                method = decodeMethod,
                access = ParameterAccess.MUTABLE_ARGS,
                breaker = avifBreaker,
                before = before@ {
                    recordObserved(environment)
                    val requested = argOrNull(3) as? Int ?: return@before
                    if (requested <= 1) return@before
                    val bitmap = argOrNull(2) as? Bitmap ?: return@before
                    if (bitmap.isRecycled) return@before
                    val width = bitmap.width
                    val height = bitmap.height
                    val capped = HostRuntimeTrimPolicy.resolveAvifDecodeMaxThreads(
                        width = width,
                        height = height,
                        requestedThreads = requested
                    )
                    if (capped == requested) return@before
                    args[3] = capped
                    recordApplied(
                        environment,
                        avifLogged,
                        "host_perf_runtime_trim_avif",
                        "[BIL] 已限制 AVIF 静态图解码 dav1d 线程数上限"
                    )
                }
            )
        }

        val hookedNative = hookDecodeMethod(
            hookTag = "$ID.native_avif_decode",
            className = NATIVE_AVIF_DECODER_CLASS,
            onlyIfNative = false
        )
        hookDecodeMethod(
            hookTag = "$ID.origin_avif_decode",
            className = ORIGIN_AVIF_DECODER_CLASS,
            onlyIfNative = hookedNative
        )
    }

    // endregion

    private fun frescoStateFor(cache: Any): FrescoCacheClockState = synchronized(frescoCacheStatesLock) {
        frescoCacheStates.getOrPut(cache) { FrescoCacheClockState() }
    }

    private fun updateFrescoLowDiskSpace(state: FrescoCacheClockState, lowDiskSpace: Boolean) {
        if (state.lowDiskSpace == lowDiskSpace) {
            if (lowDiskSpace) anyFrescoLowDiskSpace = true
            return
        }
        synchronized(frescoCacheStatesLock) {
            state.lowDiskSpace = lowDiskSpace
            anyFrescoLowDiskSpace = lowDiskSpace || frescoCacheStates.values.any { it.lowDiskSpace }
        }
    }

    private fun isSafeStringReturnType(type: Class<*>): Boolean =
        type == String::class.java || type == CharSequence::class.java

    companion object {
        const val ID = "host_perf_runtime_trim"
        private const val CHANNEL_STATUS = "host_perf_runtime_trim_status"
        private const val LOG_KEY_FEE_MMA = "host_perf_runtime_trim_fee_mma"
        private const val LOG_MSG_FEE_MMA = "[BIL] 已精简广告计费与 UI 上报链路"
        private const val LOG_KEY_TELEMETRY = "host_perf_runtime_trim_telemetry"
        private const val LOG_MSG_TELEMETRY = "[BIL] 已精简 OkHttpReporter 与 Neurons 安全技术遥测"
        private const val BLOG_LOG_SETTING_CLASS = "tv.danmaku.android.log.LogSetting"
        private const val FRESCO_DISK_CACHE_CLASS = "com.facebook.cache.disk.DiskStorageCache"
        private const val FRESCO_EVICTION_REASON_CLASS =
            "com.facebook.cache.common.CacheEventListener\$EvictionReason"
        private const val FRESCO_DEFAULT_DISK_STORAGE_CLASS = "com.facebook.cache.disk.DefaultDiskStorage"
        private const val DEFAULT_FRESCO_SIZE_UPDATE_PERIOD_MS = 30L * 60L * 1000L
        private const val INLINE_PLAY_ITEM_CLASS = "com.bilibili.inline.card.IInlinePlayItem"
        private const val BASE_PEGASUS_PLAYER_DATA_CLASS = "com.bilibili.pegasus.data.base.BasePegasusPlayerData"
        private const val BASE_PLAYER_ITEM_CLASS = "com.bilibili.pegasus.api.modelv2.BasePlayerItem"
        private const val OKHTTP_REPORTER_CLASS = "tv.danmaku.bili.report.biz.api.consume.OkHttpReporter"
        private const val NEURONS_CLASS = "com.bilibili.lib.neuron.api.Neurons"
        private const val NATIVE_AVIF_DECODER_CLASS = "kntr.base.avif.jni.NativeAvifDecoder"
        private const val ORIGIN_AVIF_DECODER_CLASS = "com.bilibili.lib.image2.fresco.decode.avif.OriginAvifDecoder"
    }
}

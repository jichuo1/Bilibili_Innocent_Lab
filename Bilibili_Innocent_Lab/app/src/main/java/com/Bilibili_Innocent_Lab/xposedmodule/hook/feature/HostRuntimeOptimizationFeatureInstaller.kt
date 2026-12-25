// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature

import android.net.Uri
import android.os.SystemClock
import android.util.LruCache
import com.Bilibili_Innocent_Lab.xposedmodule.hook.hostui.common.HostRuntimeOptimizationPolicy
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.KavaMemberLookup
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.ref.isStatic
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.ref.makeAccessible
import java.lang.reflect.Field
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import java.util.WeakHashMap
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 宿主运行时性能优化（零画质/零功能损失）：
 *
 * 1. 广告计费与三方 MMA 监测链路短路（`com.bilibili.ad.core.report.fee_mma.*`）：
 *    消除滑动与详情页中 `thread_ad` 的 Brotli 压缩、磁盘落盘重试与 HTTP 上报开销（实测占全进程 ~2% CPU），
 *    同时在调用线程源头跳过 `Record`/`MMARecord` 与 JSON 序列化分配。
 * 2. 宿主 `BLog` / `KLog` 低级别日志短路（动态解析 `BLog.getLogger()` 实现类，零混淆类名硬编码）：
 *    保留 `WARN` / `ERROR` / `ASSERT`，短路 `VERBOSE` / `DEBUG` / `INFO` 与 `event()`，
 *    消除高频日志的装箱、Lambda 分配、`CopyOnWriteArrayList` 遍历与 `libblog.so` mmap 写入。
 * 3. Fresco `DiskStorageCache` 磁盘驱逐防抖（未混淆开源类，实测 `Fresco#IO` 占首页滑动 12.7% CPU）：
 *    当图库缓存满载时，消除官方 `maybeEvictFilesInCacheDir` 在驱逐前先 `reset() + maybeUpdateFileCacheSize()`
 *    造成的冗余全目录 `sdcardfs` 遍历（Walk #1）、冷却 `purgeUnexpectedResources()`（Walk #3）、
 *    将驱逐水位由 90% 调整至 75% 降低 2.5 倍驱逐频次，并在活跃滑动期提供 60s / +20% 突发缓冲。
 * 4. 首页信息流内联播放日志与 `player_preload` URI 参数解析优化（实测占首页快滑主线程 9.55%）：
 *    - 短路 `BasePegasusPlayerData` / `BasePlayerItem` 的 `getInlineLogDescription()`：官方仅用于拼装调试日志，
 *      却为此每次新建完整 `PlayableParams` 并解码 10–30 KB `player_preload` JSON 后立即丢弃（占主线程 7.89%）；
 *    - 为 `PlayerParamsBuilderKt.addBasicPlayerParams` 与 `player_preload` 查询提供零 JNI 纯 UTF-8 快速解码与小容量 LRU 缓存，
 *      消除 AOSP `UriCodec.appendDecoded -> CharsetDecoderICU -> NativeConverter_decode` 在主线程的数千次 JNI 调用。
 */
internal class HostRuntimeOptimizationFeatureInstaller(
    private val enabled: Boolean
) : FeatureInstaller {

    override val id: String = ID

    private class FrescoCacheClockState {
        @Volatile var lastEvictUptimeMs: Long = 0L
        @Volatile var lastLimitSyncUptimeMs: Long = 0L
    }

    private val frescoCacheStatesLock = Any()
    private val frescoCacheStates = WeakHashMap<Any, FrescoCacheClockState>()
    private val frescoPurgeLock = Any()
    private val frescoLastPurgeMs = WeakHashMap<Any, Long>()
    private val inlineParamsDepth = ThreadLocal<Int>()
    private val playerPreloadQueryCache = LruCache<String, String>(
        HostRuntimeOptimizationPolicy.INLINE_PRELOAD_CACHE_MAX_ENTRIES
    )

    override fun install(environment: HookEnvironment): FeatureInstallResult {
        if (!enabled) {
            environment.reportStatus(CHANNEL_STATUS, "disabled")
            return FeatureInstallResult.Skipped("disabled")
        }
        val loader = environment.classLoader ?: return FeatureInstallResult.Skipped("missing-class-loader")

        var installed = 0
        if (installFeeMmaReportCut(environment, loader)) installed++
        if (installBLogLevelFilter(environment, loader)) installed++
        if (installFrescoDiskCacheOptimization(environment, loader)) installed++
        if (installInlinePlayerParamsOptimization(environment, loader)) installed++

        if (installed == 0) {
            environment.reportStatus(CHANNEL_STATUS, "not-applicable-host")
            return FeatureInstallResult.Skipped("not-applicable-host")
        }
        environment.reportRuntimeEvidence(ID, FeatureRuntimeStage.ADAPTED)
        environment.reportStatus(CHANNEL_STATUS, "installed:$installed")
        environment.logInfo("host_runtime_opt_ok", "[BIL] 宿主运行时性能优化已安装: groups=$installed")
        return FeatureInstallResult.Installed(installed, complete = installed == 4)
    }

    private fun installFeeMmaReportCut(
        environment: HookEnvironment,
        loader: ClassLoader
    ): Boolean {
        var hookedAny = false
        val logged = AtomicBoolean(false)

        fun noteApplied(source: String) {
            if (logged.compareAndSet(false, true)) {
                environment.reportRuntimeEvidence(ID, FeatureRuntimeStage.APPLIED)
                environment.logInfo("host_runtime_opt_fee_mma", "[BIL] 已短路广告计费/MMA 上报链路: $source")
            }
        }

        val baseRecordClass = KavaMemberLookup.classOrNull(loader, FEE_MMA_BASE_RECORD_CLASS)
        val processorClass = KavaMemberLookup.classOrNull(loader, FEE_MMA_PROCESSOR_CLASS)
        if (baseRecordClass != null && processorClass != null) {
            // 中央分发器 m.d(BaseRecord, te.d) 与 ContentRecord 构造入口 m.a / m.b
            val dispatchMethod = KavaMemberLookup.declaredMethods(processorClass, makeAccessible = true) {
                !it.isStatic &&
                    it.returnType == Void.TYPE &&
                    it.parameterCount == 2 &&
                    it.parameterTypes[0] == baseRecordClass
            }.singleOrNull()
            if (dispatchMethod != null) {
                val ok = runCatching {
                    environment.registrar.exact(
                        "$ID.fee_mma_dispatch",
                        dispatchMethod.declaringClass,
                        dispatchMethod.name,
                        *dispatchMethod.parameterTypes
                    ) {
                        before {
                            result = null
                            noteApplied("m.${dispatchMethod.name}")
                        }
                    }
                }.onFailure { throwable ->
                    environment.logError("host_runtime_opt_fee_mma_m_err", "[BIL] fee_mma.m 注册失败: $throwable")
                }.isSuccess
                if (ok) hookedAny = true
            }

            val contentBuilders = KavaMemberLookup.declaredMethods(processorClass, makeAccessible = true) {
                !it.isStatic &&
                    it.returnType == Void.TYPE &&
                    it.parameterCount == 9 &&
                    it.parameterTypes[0] == Boolean::class.javaPrimitiveType
            }
            for (method in contentBuilders) {
                val ok = runCatching {
                    environment.registrar.exact(
                        "$ID.fee_mma_content_${method.name}",
                        method.declaringClass,
                        method.name,
                        *method.parameterTypes
                    ) {
                        before {
                            result = null
                            noteApplied("m.${method.name}")
                        }
                    }
                }.onFailure { throwable ->
                    environment.logError("host_runtime_opt_fee_mma_mb_err", "[BIL] fee_mma.m.${method.name} 注册失败: $throwable")
                }.isSuccess
                if (ok) hookedAny = true
            }
        }

        // 源头入口 fee_mma.d 中以 IAdReportInfo 为参数的曝光/点击/关闭上报方法，避免在主线程构建 Record/JSON。
        val adReportInfoClass = KavaMemberLookup.classOrNull(loader, AD_REPORT_INFO_CLASS)
        val facadeClass = KavaMemberLookup.classOrNull(loader, FEE_MMA_FACADE_CLASS)
        if (adReportInfoClass != null && facadeClass != null) {
            val entryMethods = KavaMemberLookup.declaredMethods(facadeClass, makeAccessible = true) { method ->
                method.isStatic &&
                    (method.returnType == Void.TYPE || method.returnType == Boolean::class.javaPrimitiveType) &&
                    method.parameterTypes.any { it == adReportInfoClass }
            }
            for (method in entryMethods) {
                val returnsBoolean = method.returnType == Boolean::class.javaPrimitiveType
                val ok = runCatching {
                    environment.registrar.exact(
                        "$ID.fee_mma_facade_${method.name}_${method.parameterCount}",
                        method.declaringClass,
                        method.name,
                        *method.parameterTypes
                    ) {
                        before {
                            result = if (returnsBoolean) false else null
                            noteApplied("d.${method.name}")
                        }
                    }
                }.onFailure { throwable ->
                    environment.logError("host_runtime_opt_fee_mma_d_err", "[BIL] fee_mma.d.${method.name} 注册失败: $throwable")
                }.isSuccess
                if (ok) hookedAny = true
            }
        }

        // 磁盘落盘重试回放器 fee_mma.a.h(int)
        val baseReporterClass = KavaMemberLookup.classOrNull(loader, FEE_MMA_BASE_REPORTER_CLASS)
        if (baseReporterClass != null) {
            val replayMethod = KavaMemberLookup.declaredMethods(baseReporterClass, makeAccessible = true) {
                !it.isStatic &&
                    it.returnType == Void.TYPE &&
                    it.parameterCount == 1 &&
                    it.parameterTypes[0] == Int::class.javaPrimitiveType
            }.singleOrNull()
            if (replayMethod != null) {
                val ok = runCatching {
                    environment.registrar.exact(
                        "$ID.fee_mma_replay",
                        replayMethod.declaringClass,
                        replayMethod.name,
                        *replayMethod.parameterTypes
                    ) {
                        before {
                            result = null
                            noteApplied("a.${replayMethod.name}")
                        }
                    }
                }.onFailure { throwable ->
                    environment.logError("host_runtime_opt_fee_mma_a_err", "[BIL] fee_mma.a.${replayMethod.name} 注册失败: $throwable")
                }.isSuccess
                if (ok) hookedAny = true
            }
        }

        // 触控点位上报协程体 AdTouchSpotReportKt$launch$1$1.invokeSuspend
        val touchLambdaClass = KavaMemberLookup.classOrNull(loader, AD_TOUCH_SPOT_LAMBDA_CLASS)
        val hostUnit = resolveHostKotlinUnit(loader)
        if (touchLambdaClass != null && hostUnit != null) {
            val invokeSuspend = KavaMemberLookup.declaredMethods(touchLambdaClass, makeAccessible = true) {
                !it.isStatic && it.name == "invokeSuspend" && it.parameterCount == 1
            }.singleOrNull()
            if (invokeSuspend != null) {
                val ok = runCatching {
                    environment.registrar.exact(
                        "$ID.fee_mma_touch_spot",
                        invokeSuspend.declaringClass,
                        invokeSuspend.name,
                        *invokeSuspend.parameterTypes
                    ) {
                        before {
                            result = hostUnit
                            noteApplied("AdTouchSpotReportKt")
                        }
                    }
                }.onFailure { throwable ->
                    environment.logError("host_runtime_opt_fee_mma_touch_err", "[BIL] AdTouchSpotReportKt 注册失败: $throwable")
                }.isSuccess
                if (ok) hookedAny = true
            }
        }

        // 广告 UI 事件上报（te.g.a / ue.b.d/f -> thread_ad Brotli 压缩与 HTTP）：
        // 严禁在 Application.attach 阶段主动调用 GAdCoreKt.getGAdReport()，其 <clinit> 依赖
        // Foundation.instance() 尚未初始化。直接按结构特征挂钩 te.g 与 ue.b，零静态初始化副作用。
        val reportPresetClass = KavaMemberLookup.classOrNull(loader, AD_REPORT_PRESET_CLASS)
        val fastJsonObjectClass = KavaMemberLookup.classOrNull(loader, FASTJSON_OBJECT_CLASS)
        if (reportPresetClass != null) {
            KavaMemberLookup.classOrNull(loader, AD_UI_EVENT_DISPATCHER_CLASS)?.let { dispatcherClass ->
                val dispatchMethod = KavaMemberLookup.declaredMethods(dispatcherClass, makeAccessible = true) {
                    it.isStatic &&
                        it.returnType == Void.TYPE &&
                        it.parameterCount == 3 &&
                        it.parameterTypes[0] == String::class.java &&
                        it.parameterTypes[1] == reportPresetClass
                }.singleOrNull()
                if (dispatchMethod != null) {
                    val ok = runCatching {
                        environment.registrar.exact(
                            "$ID.ad_ui_dispatch",
                            dispatchMethod.declaringClass,
                            dispatchMethod.name,
                            *dispatchMethod.parameterTypes
                        ) {
                            before {
                                result = null
                                noteApplied("te.g.a")
                            }
                        }
                    }.onFailure { throwable ->
                        environment.logError("host_runtime_opt_te_g_err", "[BIL] te.g.a 注册失败: $throwable")
                    }.isSuccess
                    if (ok) hookedAny = true
                }
            }
        }
        if (fastJsonObjectClass != null) {
            KavaMemberLookup.classOrNull(loader, AD_UI_EVENT_QUEUE_CLASS)?.let { queueClass ->
                val enqueueMethod = KavaMemberLookup.declaredMethods(queueClass, makeAccessible = true) {
                    it.isStatic &&
                        it.returnType == Void.TYPE &&
                        it.parameterCount == 1 &&
                        it.parameterTypes[0] == fastJsonObjectClass
                }.singleOrNull()
                val flushMethod = KavaMemberLookup.declaredMethods(queueClass, makeAccessible = true) {
                    it.isStatic &&
                        it.returnType == Void.TYPE &&
                        it.parameterCount == 1 &&
                        it.parameterTypes[0] == Boolean::class.javaPrimitiveType
                }.singleOrNull()
                if (enqueueMethod != null && flushMethod != null) {
                    for (method in listOf(enqueueMethod, flushMethod)) {
                        val ok = runCatching {
                            environment.registrar.exact(
                                "$ID.ad_ui_queue_${method.name}",
                                method.declaringClass,
                                method.name,
                                *method.parameterTypes
                            ) {
                                before {
                                    result = null
                                    noteApplied("ue.b.${method.name}")
                                }
                            }
                        }.onFailure { throwable ->
                            environment.logError("host_runtime_opt_ue_b_err", "[BIL] ue.b.${method.name} 注册失败: $throwable")
                        }.isSuccess
                        if (ok) hookedAny = true
                    }
                }
            }
        }

        return hookedAny
    }

    private fun installBLogLevelFilter(
        environment: HookEnvironment,
        loader: ClassLoader
    ): Boolean {
        val blogClass = KavaMemberLookup.classOrNull(loader, BLOG_CLASS) ?: return false
        val getLogger = KavaMemberLookup.declaredMethods(blogClass, makeAccessible = true) {
            it.isStatic && it.name == "getLogger" && it.parameterCount == 0
        }.singleOrNull() ?: return false
        val loggerInstance = runCatching { getLogger.invoke(null) }.getOrNull() ?: return false
        val loggerClass = loggerInstance.javaClass

        val levelMethods = KavaMemberLookup.declaredMethods(loggerClass, makeAccessible = true) {
            !it.isStatic &&
                it.returnType == Void.TYPE &&
                it.parameterCount >= 3 &&
                it.parameterTypes[0] == Int::class.javaPrimitiveType &&
                it.parameterTypes[1] == String::class.java
        }
        val eventMethod = KavaMemberLookup.declaredMethods(loggerClass, makeAccessible = true) {
            !it.isStatic &&
                it.name == "event" &&
                it.returnType == Void.TYPE &&
                it.parameterCount == 2 &&
                it.parameterTypes[0] == String::class.java &&
                it.parameterTypes[1] == String::class.java
        }.singleOrNull()

        if (levelMethods.isEmpty() && eventMethod == null) return false

        val logged = AtomicBoolean(false)
        var hookedCount = 0
        for (method in levelMethods) {
            val ok = runCatching {
                environment.registrar.exact(
                    "$ID.blog_${method.name}_${method.parameterCount}",
                    method.declaringClass,
                    method.name,
                    *method.parameterTypes
                ) {
                    before {
                        val level = argOrNull(0) as? Int ?: return@before
                        if (HostRuntimeOptimizationPolicy.shouldSuppressBLogLevel(level)) {
                            result = null
                            if (logged.compareAndSet(false, true)) {
                                environment.reportRuntimeEvidence(ID, FeatureRuntimeStage.APPLIED)
                                environment.logInfo(
                                    "host_runtime_opt_blog",
                                    "[BIL] 已启用 BLog/KLog 低级别日志短路(impl=${loggerClass.name}, minLevel=WARN)"
                                )
                            }
                        }
                    }
                }
            }.onFailure { throwable ->
                environment.logError("host_runtime_opt_blog_err", "[BIL] BLog.${method.name} 注册失败: $throwable")
            }.isSuccess
            if (ok) hookedCount++
        }

        if (eventMethod != null) {
            val ok = runCatching {
                environment.registrar.exact(
                    "$ID.blog_event",
                    eventMethod.declaringClass,
                    eventMethod.name,
                    *eventMethod.parameterTypes
                ) {
                    before {
                        result = null
                        if (logged.compareAndSet(false, true)) {
                            environment.reportRuntimeEvidence(ID, FeatureRuntimeStage.APPLIED)
                            environment.logInfo(
                                "host_runtime_opt_blog",
                                "[BIL] 已启用 BLog/KLog 低级别日志短路(impl=${loggerClass.name}, minLevel=WARN)"
                            )
                        }
                    }
                }
            }.onFailure { throwable ->
                environment.logError("host_runtime_opt_blog_event_err", "[BIL] BLog.event 注册失败: $throwable")
            }.isSuccess
            if (ok) hookedCount++
        }

        return hookedCount > 0
    }

    private fun installFrescoDiskCacheOptimization(
        environment: HookEnvironment,
        loader: ClassLoader
    ): Boolean {
        val cacheClass = KavaMemberLookup.classOrNull(loader, FRESCO_DISK_CACHE_CLASS) ?: return false
        val evictionReasonClass = KavaMemberLookup.classOrNull(loader, FRESCO_EVICTION_REASON_CLASS) ?: return false
        val cacheFullReason = KavaMemberLookup.fieldOrNull(evictionReasonClass, "CACHE_FULL")
            ?.takeIf { it.isStatic && it.makeAccessible() }
            ?.let { runCatching { it.get(null) }.getOrNull() }
            ?: return false

        val maybeEvictMethod = KavaMemberLookup.declaredMethods(cacheClass, makeAccessible = true) {
            !it.isStatic && it.name == "maybeEvictFilesInCacheDir" && it.parameterCount == 0 && it.returnType == Void.TYPE
        }.singleOrNull() ?: return false
        val evictAboveSizeMethod = KavaMemberLookup.declaredMethods(cacheClass, makeAccessible = true) {
            !it.isStatic &&
                it.name == "evictAboveSize" &&
                it.parameterCount == 2 &&
                it.parameterTypes[0] == Long::class.javaPrimitiveType &&
                it.parameterTypes[1] == evictionReasonClass
        }.singleOrNull() ?: return false

        val lockField = declaredField(cacheClass, "mLock") ?: return false
        val statsField = declaredField(cacheClass, "mCacheStats") ?: return false
        val sizeLimitField = declaredField(cacheClass, "mCacheSizeLimit") ?: return false
        val minLimitField = declaredField(cacheClass, "mCacheSizeLimitMinimum") ?: return false
        val lastUpdateField = declaredField(cacheClass, "mCacheSizeLastUpdateTime") ?: return false
        val clockField = declaredField(cacheClass, "mClock") ?: return false
        val updatePeriodField = declaredField(cacheClass, "FILECACHE_SIZE_UPDATE_PERIOD_MS")
        val updatePeriodMs = updatePeriodField?.takeIf { it.isStatic }?.let {
            runCatching { it.getLong(null) }.getOrNull()
        }?.takeIf { it > 0L } ?: DEFAULT_FRESCO_SIZE_UPDATE_PERIOD_MS

        val statsClass = statsField.type
        val isInitializedMethod: Method = KavaMemberLookup.declaredMethods(statsClass, makeAccessible = true) {
            !it.isStatic && it.name == "isInitialized" && it.parameterCount == 0 && it.returnType == Boolean::class.javaPrimitiveType
        }.singleOrNull() ?: return false
        val getSizeMethod: Method = KavaMemberLookup.declaredMethods(statsClass, makeAccessible = true) {
            !it.isStatic && it.name == "getSize" && it.parameterCount == 0 && it.returnType == Long::class.javaPrimitiveType
        }.singleOrNull() ?: return false
        val clockNowMethod: Method = KavaMemberLookup.inheritedMethodOrNull(clockField.type, "now")
            ?.takeIf { !it.isStatic && it.parameterCount == 0 && it.makeAccessible() } ?: return false

        val logged = AtomicBoolean(false)
        var hookedAny = false

        val maybeEvictOk = runCatching {
            environment.registrar.exact(
                "$ID.fresco_maybe_evict",
                maybeEvictMethod.declaringClass,
                maybeEvictMethod.name
            ) {
                before {
                    val cache = instance ?: return@before
                    val stats = statsField.get(cache) ?: return@before
                    if (isInitializedMethod.invoke(stats) != true) return@before

                    val lastUpdate = lastUpdateField.getLong(cache)
                    if (lastUpdate == -1L) return@before
                    val clock = clockField.get(cache) ?: return@before
                    val clockNow = clockNowMethod.invoke(clock) as? Long ?: return@before
                    if (clockNow - lastUpdate > updatePeriodMs) return@before

                    val limit = sizeLimitField.getLong(cache)
                    if (limit <= 0L) return@before
                    val size = getSizeMethod.invoke(stats) as? Long ?: return@before
                    val state = frescoStateFor(cache)
                    val uptimeNow = SystemClock.uptimeMillis()

                    if (size <= limit) {
                        if (HostRuntimeOptimizationPolicy.shouldSkipFrescoSizeLimitSync(
                                state.lastLimitSyncUptimeMs,
                                uptimeNow
                            )
                        ) {
                            result = null
                        } else {
                            state.lastLimitSyncUptimeMs = uptimeNow
                        }
                        return@before
                    }

                    if (HostRuntimeOptimizationPolicy.shouldDeferFrescoEviction(
                            cacheSize = size,
                            cacheLimit = limit,
                            lastEvictUptimeMs = state.lastEvictUptimeMs,
                            nowUptimeMs = uptimeNow
                        )
                    ) {
                        result = null
                        if (logged.compareAndSet(false, true)) {
                            environment.reportRuntimeEvidence(ID, FeatureRuntimeStage.APPLIED)
                            environment.logInfo(
                                "host_runtime_opt_fresco",
                                "[BIL] 已生效 Fresco 磁盘缓存驱逐防抖与 75% 滞回优化"
                            )
                        }
                        return@before
                    }

                    val lock = lockField.get(cache) ?: return@before
                    synchronized(lock) {
                        val currentLimit = sizeLimitField.getLong(cache)
                        val currentSize = getSizeMethod.invoke(stats) as? Long ?: return@before
                        val nowInLock = SystemClock.uptimeMillis()
                        if (currentLimit <= 0L || currentSize <= currentLimit) {
                            result = null
                            return@before
                        }
                        if (HostRuntimeOptimizationPolicy.shouldDeferFrescoEviction(
                                cacheSize = currentSize,
                                cacheLimit = currentLimit,
                                lastEvictUptimeMs = state.lastEvictUptimeMs,
                                nowUptimeMs = nowInLock
                            )
                        ) {
                            result = null
                            return@before
                        }
                        state.lastEvictUptimeMs = nowInLock
                        val minLimit = minLimitField.getLong(cache)
                        val targetSize = HostRuntimeOptimizationPolicy.computeFrescoTargetSize(currentLimit, minLimit)
                        // 直接执行单次 evictAboveSize(75%)，跳过官方在驱逐前重复触发的 reset() + 全目录重算。
                        evictAboveSizeMethod.invoke(cache, targetSize, cacheFullReason)
                    }
                    result = null
                    if (logged.compareAndSet(false, true)) {
                        environment.reportRuntimeEvidence(ID, FeatureRuntimeStage.APPLIED)
                        environment.logInfo(
                            "host_runtime_opt_fresco",
                            "[BIL] 已生效 Fresco 磁盘缓存驱逐防抖与 75% 滞回优化"
                        )
                    }
                }
            }
        }.onFailure { throwable ->
            environment.logError("host_runtime_opt_fresco_maybe_err", "[BIL] DiskStorageCache.maybeEvict 注册失败: $throwable")
        }.isSuccess
        if (maybeEvictOk) hookedAny = true

        // 兜底：首次冷启动初始化后的第一次 CACHE_FULL 驱逐也采用 75% 目标水位并记录冷却时间。
        val evictOk = runCatching {
            environment.registrar.exact(
                "$ID.fresco_evict_above_size",
                evictAboveSizeMethod.declaringClass,
                evictAboveSizeMethod.name,
                *evictAboveSizeMethod.parameterTypes
            ) {
                before {
                    val cache = instance ?: return@before
                    if (argOrNull(1) !== cacheFullReason) return@before
                    val desired = argOrNull(0) as? Long ?: return@before
                    val limit = sizeLimitField.getLong(cache)
                    if (limit <= 0L) return@before
                    val minLimit = minLimitField.getLong(cache)
                    val target = HostRuntimeOptimizationPolicy.computeFrescoTargetSize(limit, minLimit)
                    if (target < desired) {
                        args[0] = target
                    }
                    frescoStateFor(cache).lastEvictUptimeMs = SystemClock.uptimeMillis()
                }
            }
        }.onFailure { throwable ->
            environment.logError("host_runtime_opt_fresco_evict_err", "[BIL] DiskStorageCache.evictAboveSize 注册失败: $throwable")
        }.isSuccess
        if (evictOk) hookedAny = true

        // DefaultDiskStorage.purgeUnexpectedResources 5 分钟冷却，避免每次驱逐结束后再全量遍历一次 sdcardfs。
        KavaMemberLookup.classOrNull(loader, FRESCO_DEFAULT_DISK_STORAGE_CLASS)?.let { storageClass ->
            val purgeMethod = KavaMemberLookup.declaredMethods(storageClass, makeAccessible = true) {
                !it.isStatic && it.name == "purgeUnexpectedResources" && it.parameterCount == 0 && it.returnType == Void.TYPE
            }.singleOrNull()
            if (purgeMethod != null) {
                val ok = runCatching {
                    environment.registrar.exact(
                        "$ID.fresco_purge_unexpected",
                        purgeMethod.declaringClass,
                        purgeMethod.name
                    ) {
                        before {
                            val storage = instance ?: return@before
                            val now = SystemClock.uptimeMillis()
                            val skip = synchronized(frescoPurgeLock) {
                                val last = frescoLastPurgeMs[storage] ?: 0L
                                if (HostRuntimeOptimizationPolicy.shouldSkipFrescoPurge(last, now)) {
                                    true
                                } else {
                                    frescoLastPurgeMs[storage] = now
                                    false
                                }
                            }
                            if (skip) result = null
                        }
                    }
                }.onFailure { throwable ->
                    environment.logError("host_runtime_opt_fresco_purge_err", "[BIL] DefaultDiskStorage.purgeUnexpectedResources 注册失败: $throwable")
                }.isSuccess
                if (ok) hookedAny = true
            }
        }

        return hookedAny
    }

    private fun installInlinePlayerParamsOptimization(
        environment: HookEnvironment,
        loader: ClassLoader
    ): Boolean {
        var hookedAny = false
        val logDescLogged = AtomicBoolean(false)
        val uriFastLogged = AtomicBoolean(false)

        // 1) 短路 BasePegasusPlayerData / BasePlayerItem 的内联日志描述，避免仅为打日志构建整份 PlayableParams。
        val inlinePlayItemClass = KavaMemberLookup.classOrNull(loader, INLINE_PLAY_ITEM_CLASS)
        if (inlinePlayItemClass != null) {
            val owners = listOf(BASE_PEGASUS_PLAYER_DATA_CLASS, BASE_PLAYER_ITEM_CLASS)
            for (ownerName in owners) {
                val playItemImpls = resolveInlinePlayItemClasses(loader, ownerName, inlinePlayItemClass)
                for (implClass in playItemImpls) {
                    val getLogDesc = KavaMemberLookup.declaredMethods(implClass, makeAccessible = true) {
                        !it.isStatic &&
                            !Modifier.isAbstract(it.modifiers) &&
                            it.name == "getInlineLogDescription" &&
                            it.parameterCount == 0 &&
                            CharSequence::class.java.isAssignableFrom(it.returnType)
                    }.singleOrNull() ?: continue
                    val ownerSimple = ownerName.substringAfterLast('.')
                    val ok = runCatching {
                        environment.registrar.exact(
                            "$ID.inline_log_desc_${ownerSimple}_${implClass.simpleName}",
                            getLogDesc.declaringClass,
                            getLogDesc.name
                        ) {
                            before {
                                val target = instance
                                result = if (target != null) {
                                    "PegasusInline@${Integer.toHexString(System.identityHashCode(target))}"
                                } else {
                                    "PegasusInline"
                                }
                                if (logDescLogged.compareAndSet(false, true)) {
                                    environment.reportRuntimeEvidence(ID, FeatureRuntimeStage.APPLIED)
                                    environment.logInfo(
                                        "host_runtime_opt_inline_log_desc",
                                        "[BIL] 已短路首页内联卡片调试日志描述构建(${implClass.name})"
                                    )
                                }
                            }
                        }
                    }.onFailure { throwable ->
                        environment.logError(
                            "host_runtime_opt_inline_log_desc_err",
                            "[BIL] ${implClass.name}.getInlineLogDescription 注册失败: $throwable"
                        )
                    }.isSuccess
                    if (ok) hookedAny = true
                }
            }
        }

        // 同时兜底 BasePlayerItem.getInternalInlineLogDescription()（抽象类上的具体方法，官方甚至会构建两遍 PlayableParams）。
        KavaMemberLookup.classOrNull(loader, BASE_PLAYER_ITEM_CLASS)?.let { basePlayerItemClass ->
            val internalLogMethod = KavaMemberLookup.declaredMethods(basePlayerItemClass, makeAccessible = true) {
                !it.isStatic &&
                    !Modifier.isAbstract(it.modifiers) &&
                    it.name == "getInternalInlineLogDescription" &&
                    it.parameterCount == 0 &&
                    CharSequence::class.java.isAssignableFrom(it.returnType)
            }.singleOrNull()
            if (internalLogMethod != null) {
                val ok = runCatching {
                    environment.registrar.exact(
                        "$ID.inline_internal_log_desc_base_item",
                        internalLogMethod.declaringClass,
                        internalLogMethod.name
                    ) {
                        before {
                            val target = instance
                            result = if (target != null) {
                                "PegasusInline@${Integer.toHexString(System.identityHashCode(target))}"
                            } else {
                                "PegasusInline"
                            }
                            if (logDescLogged.compareAndSet(false, true)) {
                                environment.reportRuntimeEvidence(ID, FeatureRuntimeStage.APPLIED)
                                environment.logInfo(
                                    "host_runtime_opt_inline_log_desc",
                                    "[BIL] 已短路首页内联卡片调试日志描述构建(BasePlayerItem)"
                                )
                            }
                        }
                    }
                }.onFailure { throwable ->
                    environment.logError(
                        "host_runtime_opt_inline_internal_log_err",
                        "[BIL] BasePlayerItem.getInternalInlineLogDescription 注册失败: $throwable"
                    )
                }.isSuccess
                if (ok) hookedAny = true
            }
        }

        // 2) 为 PlayerParamsBuilderKt.addBasicPlayerParams 作用域与 player_preload 参数启用零 JNI UTF-8 快速解码。
        KavaMemberLookup.classOrNull(loader, PLAYER_PARAMS_BUILDER_CLASS)?.let { builderClass ->
            val addBasicMethod = KavaMemberLookup.declaredMethods(builderClass, makeAccessible = true) {
                it.isStatic &&
                    it.name == "addBasicPlayerParams" &&
                    it.parameterCount == 4 &&
                    it.returnType == Void.TYPE
            }.singleOrNull()
            if (addBasicMethod != null) {
                runCatching {
                    environment.registrar.exact(
                        "$ID.inline_add_basic_params_scope",
                        addBasicMethod.declaringClass,
                        addBasicMethod.name,
                        *addBasicMethod.parameterTypes
                    ) {
                        before {
                            inlineParamsDepth.set((inlineParamsDepth.get() ?: 0) + 1)
                        }
                        after {
                            val next = (inlineParamsDepth.get() ?: 1) - 1
                            inlineParamsDepth.set(if (next > 0) next else 0)
                        }
                    }
                }.onFailure { throwable ->
                    environment.logError(
                        "host_runtime_opt_add_basic_scope_err",
                        "[BIL] PlayerParamsBuilderKt.addBasicPlayerParams 作用域注册失败: $throwable"
                    )
                }
            }
        }

        val uriGetQueryParam = KavaMemberLookup.methodOrNull(
            Uri::class.java,
            "getQueryParameter",
            String::class.java
        )?.takeIf { !it.isStatic && !Modifier.isAbstract(it.modifiers) && it.makeAccessible() }
        if (uriGetQueryParam != null) {
            val ok = runCatching {
                environment.registrar.exact(
                    "$ID.uri_fast_query_param",
                    uriGetQueryParam.declaringClass,
                    uriGetQueryParam.name,
                    String::class.java
                ) {
                    before {
                        val key = argOrNull(0) as? String ?: return@before
                        val inInlineScope = (inlineParamsDepth.get() ?: 0) > 0
                        if (!inInlineScope && !HostRuntimeOptimizationPolicy.shouldFastDecodeQueryKey(key)) {
                            return@before
                        }
                        val uri = instance as? Uri ?: return@before
                        if (uri.isOpaque) return@before
                        val encodedQuery = uri.encodedQuery
                        if (encodedQuery == null) {
                            result = null
                            return@before
                        }
                        val cacheable = key == HostRuntimeOptimizationPolicy.PLAYER_PRELOAD_QUERY_KEY &&
                            encodedQuery.length >= HostRuntimeOptimizationPolicy.INLINE_PRELOAD_CACHE_MIN_QUERY_LEN
                        if (cacheable) {
                            playerPreloadQueryCache.get(encodedQuery)?.let { cached ->
                                result = cached
                                return@before
                            }
                        }
                        val decoded = HostRuntimeOptimizationPolicy.extractQueryParameterFast(encodedQuery, key)
                        if (decoded === HostRuntimeOptimizationPolicy.QUERY_DECODE_FALLBACK) return@before
                        if (cacheable &&
                            decoded != null &&
                            decoded.length <= HostRuntimeOptimizationPolicy.INLINE_PRELOAD_CACHE_MAX_VALUE_LEN
                        ) {
                            playerPreloadQueryCache.put(encodedQuery, decoded)
                        }
                        result = decoded
                        if (uriFastLogged.compareAndSet(false, true)) {
                            environment.reportRuntimeEvidence(ID, FeatureRuntimeStage.APPLIED)
                            environment.logInfo(
                                "host_runtime_opt_uri_query_fast",
                                "[BIL] 已启用内联播放参数零 JNI 快速查询解码(key=$key, queryLen=${encodedQuery.length})"
                            )
                        }
                    }
                }
            }.onFailure { throwable ->
                environment.logError(
                    "host_runtime_opt_uri_query_fast_err",
                    "[BIL] Uri.getQueryParameter 快速解码注册失败: $throwable"
                )
            }.isSuccess
            if (ok) hookedAny = true
        }

        return hookedAny
    }

    private fun resolveInlinePlayItemClasses(
        loader: ClassLoader,
        ownerClassName: String,
        inlinePlayItemClass: Class<*>
    ): List<Class<*>> {
        val ownerClass = KavaMemberLookup.classOrNull(loader, ownerClassName) ?: return emptyList()
        val found = LinkedHashSet<Class<*>>()
        runCatching { ownerClass.declaredClasses }.getOrNull()?.forEach { nested ->
            if (!nested.isInterface && inlinePlayItemClass.isAssignableFrom(nested)) {
                found.add(nested)
            }
        }
        if (found.isEmpty()) {
            for (suffix in INLINE_PLAY_ITEM_INNER_SUFFIXES) {
                val candidate = KavaMemberLookup.classOrNull(loader, "$ownerClassName\$$suffix") ?: continue
                if (!candidate.isInterface && inlinePlayItemClass.isAssignableFrom(candidate)) {
                    found.add(candidate)
                }
            }
        }
        return found.toList()
    }

    private fun frescoStateFor(cache: Any): FrescoCacheClockState = synchronized(frescoCacheStatesLock) {
        frescoCacheStates.getOrPut(cache) { FrescoCacheClockState() }
    }

    private fun declaredField(owner: Class<*>, name: String): Field? =
        KavaMemberLookup.fieldOrNull(owner, name)?.takeIf { it.makeAccessible() }

    private fun resolveHostKotlinUnit(loader: ClassLoader): Any? {
        val unitClass = KavaMemberLookup.classOrNull(loader, KOTLIN_UNIT_CLASS) ?: return null
        val instanceField: Field = KavaMemberLookup.fieldOrNull(unitClass, "INSTANCE")
            ?.takeIf { it.isStatic && it.makeAccessible() } ?: return null
        return runCatching { instanceField.get(null) }.getOrNull()
    }

    companion object {
        const val ID = "host_runtime_opt"
        private const val CHANNEL_STATUS = "host_runtime_opt_status"
        private const val KOTLIN_UNIT_CLASS = "kotlin.Unit"
        private const val FEE_MMA_BASE_RECORD_CLASS = "com.bilibili.ad.core.report.fee_mma.BaseRecord"
        private const val FEE_MMA_PROCESSOR_CLASS = "com.bilibili.ad.core.report.fee_mma.m"
        private const val FEE_MMA_FACADE_CLASS = "com.bilibili.ad.core.report.fee_mma.d"
        private const val FEE_MMA_BASE_REPORTER_CLASS = "com.bilibili.ad.core.report.fee_mma.a"
        private const val AD_REPORT_INFO_CLASS = "com.bilibili.adcommon.data.IAdReportInfo"
        private const val AD_TOUCH_SPOT_LAMBDA_CLASS =
            "com.bilibili.ad.core.report.fee_mma.AdTouchSpotReportKt\$launch\$1\$1"
        private const val AD_REPORT_PRESET_CLASS = "com.bilibili.gripper.api.ad.core.report.IReportPreset"
        private const val FASTJSON_OBJECT_CLASS = "com.alibaba.fastjson.JSONObject"
        private const val AD_UI_EVENT_DISPATCHER_CLASS = "te.g"
        private const val AD_UI_EVENT_QUEUE_CLASS = "ue.b"
        private const val BLOG_CLASS = "tv.danmaku.android.log.BLog"
        private const val FRESCO_DISK_CACHE_CLASS = "com.facebook.cache.disk.DiskStorageCache"
        private const val FRESCO_EVICTION_REASON_CLASS =
            "com.facebook.cache.common.CacheEventListener\$EvictionReason"
        private const val FRESCO_DEFAULT_DISK_STORAGE_CLASS = "com.facebook.cache.disk.DefaultDiskStorage"
        private const val DEFAULT_FRESCO_SIZE_UPDATE_PERIOD_MS = 30L * 60L * 1000L
        private const val INLINE_PLAY_ITEM_CLASS = "com.bilibili.inline.card.IInlinePlayItem"
        private const val BASE_PEGASUS_PLAYER_DATA_CLASS = "com.bilibili.pegasus.data.base.BasePegasusPlayerData"
        private const val BASE_PLAYER_ITEM_CLASS = "com.bilibili.pegasus.api.modelv2.BasePlayerItem"
        private const val PLAYER_PARAMS_BUILDER_CLASS = "com.bilibili.pegasus.common.inline.PlayerParamsBuilderKt"
        private val INLINE_PLAY_ITEM_INNER_SUFFIXES = arrayOf("a", "b", "c", "d", "1", "2")
    }
}

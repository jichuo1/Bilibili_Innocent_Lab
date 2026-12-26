// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Path
import android.net.Uri
import android.os.SystemClock
import android.text.Layout
import android.text.TextPaint
import android.util.LruCache
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.HostPerfOptimizationAdapter
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.HostPerfOptimizationPoints
import com.Bilibili_Innocent_Lab.xposedmodule.hook.hostui.common.HostBlConfigDdCache
import com.Bilibili_Innocent_Lab.xposedmodule.hook.hostui.common.HostChronosCanvasOptimizer
import com.Bilibili_Innocent_Lab.xposedmodule.hook.hostui.common.HostHookMissTracker
import com.Bilibili_Innocent_Lab.xposedmodule.hook.hostui.common.HostRuntimeOptimizationPolicy
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.KavaMemberLookup
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.ref.classOf
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.ref.isStatic
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.ref.makeAccessible
import java.lang.reflect.Field
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import java.nio.ByteBuffer
import java.util.WeakHashMap
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ThreadLocalRandom
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 宿主运行时性能优化（零画质/零功能损失）：
 *
 * 1. 广告计费与三方 MMA 监测链路短路（`com.bilibili.ad.core.report.fee_mma.*`）：
 *    消除滑动与详情页中 `thread_ad` 的 Brotli 压缩、磁盘落盘重试与 HTTP 上报开销（实测占全进程 ~2% CPU），
 *    同时在调用线程源头跳过 `Record`/`MMARecord` 与 JSON 序列化分配。
 * 2. 宿主 `BLog` / `KLog` / `NativeLogger` 低级别日志治理（零混淆类名硬编码，热路径零 Hook 开销）：
 *    - 挂钩 `LogSetting.getLogcatPriority()` / `getLogfilePriority()` 将初始化阈值抬高到不低于 `WARN`（5），
 *      同步生效于 `NativeLogger` Java `minLevel` 字段、`libblog.so` 原生日志阈值（含 `IJKLogInfo`）与回退适配器，
 *      使高频 `BLog.i/d/v` 在 `NativeLogger` 入口 `if (level < minLevel) return` 即刻返回，零跳板开销；
 *    - 辅以 `NativeLogger` 构造后兜底钳制、短路无级别检查的 `NativeLogger.event()`，并保留启动早期占位日志器过滤。
 * 3. Fresco `DiskStorageCache` 磁盘驱逐防抖（未混淆开源类，实测 `Fresco#IO` 占首页滑动 12.7% CPU）：
 *    当图库缓存满载时，消除官方 `maybeEvictFilesInCacheDir` 在驱逐前先 `reset() + maybeUpdateFileCacheSize()`
 *    造成的冗余全目录 `sdcardfs` 遍历（Walk #1）、冷却 `purgeUnexpectedResources()`（Walk #3）、
 *    将驱逐水位由 90% 调整至 75% 降低 2.5 倍驱逐频次，并在活跃滑动期提供 60s / +20% 突发缓冲。
 * 4. 首页信息流内联播放日志与 `player_preload` URI 参数解析优化（实测占首页快滑主线程 9.55%）：
 *    - 短路 `BasePegasusPlayerData` / `BasePlayerItem` 的 `getInlineLogDescription()`：官方仅用于拼装调试日志，
 *      却为此每次新建完整 `PlayableParams` 并解码 10–30 KB `player_preload` JSON 后立即丢弃（占主线程 7.89%）；
 *    - 为 `PlayerParamsBuilderKt.addBasicPlayerParams` 与 `player_preload` 查询提供零 JNI 纯 UTF-8 快速解码与小容量 LRU 缓存，
 *      消除 AOSP `UriCodec.appendDecoded -> CharsetDecoderICU -> NativeConverter_decode` 在主线程的数千次 JNI 调用。
 * 5. 宿主 `BLConfig` / `GDynamicConfig` / `OverrideFF` / `OverrideConfig` / `DDContainer`（`kntr.base.dd`）无锁短 TTL 缓存（实测占全进程 ~1.8%、主线程 ~2.8%）：
 *    - 在顶层 `GDynamicConfig` 实现与 `ConfigManager.Companion.isHitFF` 注册单 `before` 快速命中路径，
 *      命中时仅过单次 Hook 跳板，直接跳过 `ConfigManager.getAb/getConfig`、`OverrideFF`/`OverrideConfig` 与 `DDContainer.get`；
 *    - 缓存 `ConfigManager.getAb()` / `getConfig()` 返回的稳定 `Contract` 引用，消除每次读配置触发的 `String` 拼接、Lambda 分配与全局 `synchronized`；
 *    - 对 `OverrideFF`、`OverrideConfig` 与 `DDContainer.get`（仅 `context == null` 且不可变标量结果）启用 10s 无锁短 TTL 缓存，
 *      跳过 `OverrideFF` 每次调用的两次 `Thread.getName()` + `StringBuilder` + `Logger.log` 与 `DecisionCenter` 因非可观测属性（如 `buvid`）重复执行的规则树求值与 OpenSSL MD5 JNI；
 *    - 挂钩 `OverrideFF.clear`、`OverrideConfig.clear`、`DDContainer.changeEnv/update/updateToLatest/fallback`、`PropertyCenter.onPropertyUpdated`、
 *      `DecisionCenter` 键更新与 `DateCenterFlow` 版本更新，配置/属性/环境变动时即时失效并通过 epoch 防止在途陈旧回填。
 * 6. 宿主 `OkHttpReporter` 与 `Neuron` 纯技术遥测治理及 `EventFilterInterceptor` 零行为改动快速路径（实测 `Neuron` 全链占全进程 ~3.4%）：
 *    - 短路 `OkHttpReporter.report(NetworkEvent)` 及 `Neurons` 中纯技术 APM/CDN/播放器监控入口（`trackImage`/`trackNet`/`track`/`trackT`/`trackTInCurrentProcess`/`reportIjk`/`reportTracker`/`reportH5Tracker`），
 *      完整保留 `reportClick`/`reportExposure`/`reportPageView`/`reportPlayer`/`report`/崩溃上报；
 *    - 对保留下来的用户行为事件，在 `EventFilterInterceptor.intercept` 中当调试白名单为空（99.99% 常规用户）时跳过无意义的 `BuildersKt.runBlocking` 查 `buvid` 与被丢弃事件的 `Gson().toJson` 调试日志，
 *      直接执行等价的采样判定，白名单非空或结构变化时自动回退原生实现。
 * 7. Chronos 弹幕/字幕 `com.bilibili.cron.Canvas` 文本测量与绘制快路径（未混淆 JNI 类，实测 `CRON.DFM_WORKER` 47% CPU 耗时于此）：
 *    - 用线程局部 256 项 LRU 缓存与单行零 `StaticLayout` 快路径替代宿主单条弹幕 8 次 `StaticLayout.Builder.build()` 重建，
 *      垂直度量按字体/字号/脚本桶由真实 `StaticLayout` 一次性标定，多行/复杂文本走 `StaticLayout` 回退并消除多余二次重建。
 * 8. 宿主 AVIF 静态图解码 `dav1d` 线程过度订阅治理（未混淆 JNI 类 `kntr.base.avif.jni.NativeAvifDecoder` 与 `OriginAvifDecoder`）：
 *    - 宿主 Fresco（`Fresco#Decode-1..5`）与 KMP Compose ImageLoader（`DefaultDispatcher`）对每张小图均将
 *      `Runtime.availableProcessors()`（8 核手机为 8）传给 `NativeAvifDecoder.decode(..., maxThreads)`，引发
 *      `dav1d_open` 反复 `pthread_create`/`pthread_join` 短命 `dav1d-worker` 线程风暴与严重 `futex`/自旋锁争用；
 *    - 按目标 `Bitmap` 像素面积将 `<= 1MP` 常规图（封面、头像、表情）限制为 `maxThreads = 1`（零 worker 线程创建）、
 *      `> 1MP` 超大图限制为最多 `2` 线程，像素结果逐位一致。
 */
internal class HostRuntimeOptimizationFeatureInstaller(
    private val enabled: Boolean,
    private val hostPerfOptProvider: () -> HostPerfOptimizationPoints? = { null }
) : FeatureInstaller {

    override val id: String = ID

    @Volatile
    var requiresAdaptationRetry: Boolean = false
        private set

    @Volatile
    private var adaptationFinished: Boolean = false

    private val installedGroups = linkedSetOf<String>()
    private val installedFeeMmaParts = linkedSetOf<String>()
    private val adaptedReported = AtomicBoolean(false)
    private val feeMmaLogged = AtomicBoolean(false)

    private class FrescoCacheClockState {
        @Volatile var lastEvictUptimeMs: Long = 0L
        @Volatile var lastLimitSyncUptimeMs: Long = 0L
    }

    private class NeuronFilterSnapshot(
        val owner: Any,
        val useFastPath: Boolean,
        val eventRates: Map<*, *>,
        val trackTRate: Double?,
        val cachedAtMs: Long
    )

    private val frescoCacheStatesLock = Any()
    private val frescoCacheStates = WeakHashMap<Any, FrescoCacheClockState>()
    private val frescoPurgeLock = Any()
    private val frescoLastPurgeMs = WeakHashMap<Any, Long>()
    private val inlineParamsDepth = ThreadLocal<Int>()
    private val playerPreloadQueryCache = LruCache<String, String>(
        HostRuntimeOptimizationPolicy.INLINE_PRELOAD_CACHE_MAX_ENTRIES
    )
    private val blConfigDdCache = HostBlConfigDdCache()
    private val contractTrack = HostHookMissTracker()
    private val overrideFfTrack = HostHookMissTracker()
    private val overrideConfigTrack = HostHookMissTracker()
    private val ddGetTrack = HostHookMissTracker()
    @Volatile private var checkedOverrideFfOwner: Any? = null
    @Volatile private var checkedOverrideFfSafe: Boolean = false
    @Volatile private var checkedOverrideConfigOwner: Any? = null
    @Volatile private var checkedOverrideConfigSafe: Boolean = false
    @Volatile private var neuronFilterSnapshot: NeuronFilterSnapshot? = null
    private val neuronEventSelfSamplerFields = ConcurrentHashMap<Class<*>, Any>()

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
        val loader = environment.classLoader ?: run {
            requiresAdaptationRetry = false
            return FeatureInstallResult.Skipped("missing-class-loader")
        }
        val points = hostPerfOptProvider()
        runRuntimeInstallPasses(environment, loader, points)
        requiresAdaptationRetry = hasPendingAdaptedRuntimeFamilies(loader)

        val installed = installedGroups.size
        if (installed == 0) {
            environment.reportStatus(CHANNEL_STATUS, if (requiresAdaptationRetry) "pending-adapt" else "not-applicable-host")
            return FeatureInstallResult.Skipped(if (requiresAdaptationRetry) "missing-adapter-point" else "not-applicable-host")
        }
        if (adaptedReported.compareAndSet(false, true)) {
            environment.reportRuntimeEvidence(ID, FeatureRuntimeStage.ADAPTED)
        }
        environment.reportStatus(CHANNEL_STATUS, "installed:$installed")
        environment.logInfo("host_runtime_opt_ok_$installed", "[BIL] 宿主运行时性能优化已安装: groups=$installed")
        return FeatureInstallResult.Installed(installed, complete = installed == 8 && !requiresAdaptationRetry)
    }

    private fun runRuntimeInstallPasses(
        environment: HookEnvironment,
        loader: ClassLoader,
        points: HostPerfOptimizationPoints?
    ) {
        for (group in RUNTIME_GROUPS) {
            if (group in installedGroups && group != GROUP_FEE_MMA) continue
            val ok = when (group) {
                GROUP_FEE_MMA -> installFeeMmaReportCut(environment, loader, points)
                GROUP_BLOG -> installBLogLevelFilter(environment, loader)
                GROUP_FRESCO -> installFrescoDiskCacheOptimization(environment, loader)
                GROUP_INLINE_PLAYER -> installInlinePlayerParamsOptimization(environment, loader)
                GROUP_BLCONFIG_DD -> installBlConfigAndDdCacheOptimization(environment, loader)
                GROUP_NEURON -> installNeuronTelemetryOptimization(environment, loader)
                GROUP_CHRONOS -> installChronosCanvasTextOptimization(environment, loader)
                GROUP_AVIF -> installAvifDecodeThreadOptimization(environment, loader)
                else -> false
            }
            if (ok) installedGroups += group
        }
    }

    private fun hasPendingAdaptedRuntimeFamilies(loader: ClassLoader): Boolean {
        if (adaptationFinished) return false
        for (family in HostPerfOptimizationAdapter.runtimeOptFamilies) {
            if (feeMmaPartFor(family) !in installedFeeMmaParts &&
                HostPerfOptimizationAdapter.applicable(loader, family)
            ) {
                return true
            }
        }
        return false
    }

    private fun noteFeeMmaApplied(environment: HookEnvironment, source: String) {
        if (feeMmaLogged.compareAndSet(false, true)) {
            environment.reportRuntimeEvidence(ID, FeatureRuntimeStage.APPLIED)
            environment.logInfo("host_runtime_opt_fee_mma", "[BIL] 已短路广告计费/MMA 上报链路: $source")
        }
    }

    private fun installFeeMmaReportCut(
        environment: HookEnvironment,
        loader: ClassLoader,
        points: HostPerfOptimizationPoints?
    ): Boolean {
        installFeeMmaProcessorHooks(environment, loader, points)
        installFeeMmaFacadeHooks(environment, loader, points)
        installFeeMmaBaseReporterHooks(environment, loader, points)
        installFeeMmaTouchSpotHooks(environment, loader)
        installAdUiDispatcherHooks(environment, loader, points)
        installAdUiQueueHooks(environment, loader, points)
        return installedFeeMmaParts.isNotEmpty()
    }

    private fun installFeeMmaProcessorHooks(
        environment: HookEnvironment,
        loader: ClassLoader,
        points: HostPerfOptimizationPoints?
    ) {
        if (PART_FEE_MMA_PROCESSOR in installedFeeMmaParts) return
        val baseRecordClass = KavaMemberLookup.classOrNull(loader, HostPerfOptimizationAdapter.FEE_MMA_BASE_RECORD) ?: return
        val processorClass = HostPerfOptimizationAdapter.resolveClass(
            loader,
            HostPerfOptimizationAdapter.Family.FEE_MMA_PROCESSOR,
            points
        ) ?: return
        var hookedProcessor = false
        // 中央分发器 (BaseRecord, <obf>)V（8.97–9.25 为单方法 d，8.84–8.94 为 q/r/s/x 等 4 个直接入口）
        val dispatchMethods = HostPerfOptimizationAdapter.findFeeMmaDispatchMethods(processorClass, baseRecordClass)
        for (dispatchMethod in dispatchMethods) {
            val ok = runCatching {
                environment.registrar.exact(
                    "$ID.fee_mma_dispatch_${dispatchMethod.name}_${dispatchMethod.parameterCount}",
                    dispatchMethod.declaringClass,
                    dispatchMethod.name,
                    *dispatchMethod.parameterTypes
                ) {
                    before {
                        result = null
                        noteFeeMmaApplied(environment, "processor.${dispatchMethod.name}")
                    }
                }
            }.onFailure { throwable ->
                environment.logError("host_runtime_opt_fee_mma_m_err", "[BIL] fee_mma processor.${dispatchMethod.name} 注册失败: $throwable")
            }.isSuccess
            if (ok) hookedProcessor = true
        }

        // ContentRecord 构造入口（8.84–9.16.1 为 9/23 参，9.25 为 25 参，均以 (boolean, String, ...) 起首）
        val contentBuilders = KavaMemberLookup.declaredMethods(processorClass, makeAccessible = true) {
            !it.isStatic &&
                !it.isBridge &&
                !it.isSynthetic &&
                it.returnType == Void.TYPE &&
                it.parameterCount >= 9 &&
                it.parameterTypes[0] == Boolean::class.javaPrimitiveType &&
                it.parameterTypes[1] == String::class.java
        }
        for (method in contentBuilders) {
            val ok = runCatching {
                environment.registrar.exact(
                    "$ID.fee_mma_content_${method.name}_${method.parameterCount}",
                    method.declaringClass,
                    method.name,
                    *method.parameterTypes
                ) {
                    before {
                        result = null
                        noteFeeMmaApplied(environment, "processor.${method.name}")
                    }
                }
            }.onFailure { throwable ->
                environment.logError("host_runtime_opt_fee_mma_mb_err", "[BIL] fee_mma processor.${method.name} 注册失败: $throwable")
            }.isSuccess
            if (ok) hookedProcessor = true
        }
        if (hookedProcessor) installedFeeMmaParts += PART_FEE_MMA_PROCESSOR
    }

    private fun installFeeMmaFacadeHooks(
        environment: HookEnvironment,
        loader: ClassLoader,
        points: HostPerfOptimizationPoints?
    ) {
        if (PART_FEE_MMA_FACADE in installedFeeMmaParts) return
        val adReportInfoClass = KavaMemberLookup.classOrNull(loader, HostPerfOptimizationAdapter.AD_REPORT_INFO) ?: return
        val extraParamsClass = KavaMemberLookup.classOrNull(loader, HostPerfOptimizationAdapter.AD_EXTRA_PARAMS)
        val facadeClass = HostPerfOptimizationAdapter.resolveClass(
            loader,
            HostPerfOptimizationAdapter.Family.FEE_MMA_FACADE,
            points
        ) ?: return
        var hookedFacade = false
        val entryMethods = KavaMemberLookup.declaredMethods(facadeClass, makeAccessible = true) { method ->
            val isDefaultBridge = method.isStatic &&
                method.parameterCount >= 3 &&
                method.parameterTypes[0] == facadeClass &&
                method.parameterTypes[method.parameterCount - 2] == Int::class.javaPrimitiveType &&
                method.parameterTypes[method.parameterCount - 1] == Any::class.java
            val validReturn = method.returnType == Void.TYPE ||
                (method.returnType == Boolean::class.javaPrimitiveType &&
                    method.parameterCount >= 2 &&
                    (extraParamsClass == null || method.parameterTypes.any { it == extraParamsClass }))
            !Modifier.isAbstract(method.modifiers) &&
                !method.isBridge &&
                !method.isSynthetic &&
                !isDefaultBridge &&
                validReturn &&
                method.parameterTypes.any { it == adReportInfoClass }
        }
        for (method in entryMethods) {
            val returnsBoolean = method.returnType == Boolean::class.javaPrimitiveType
            val paramSig = method.parameterTypes.joinToString("_") { it.simpleName }
            val ok = runCatching {
                environment.registrar.exact(
                    "$ID.fee_mma_facade_${method.name}_${method.parameterCount}_$paramSig",
                    method.declaringClass,
                    method.name,
                    *method.parameterTypes
                ) {
                    before {
                        result = if (returnsBoolean) false else null
                        noteFeeMmaApplied(environment, "facade.${method.name}")
                    }
                }
            }.onFailure { throwable ->
                environment.logError("host_runtime_opt_fee_mma_d_err", "[BIL] fee_mma facade.${method.name} 注册失败: $throwable")
            }.isSuccess
            if (ok) hookedFacade = true
        }
        if (hookedFacade) installedFeeMmaParts += PART_FEE_MMA_FACADE
    }

    private fun installFeeMmaBaseReporterHooks(
        environment: HookEnvironment,
        loader: ClassLoader,
        points: HostPerfOptimizationPoints?
    ) {
        if (PART_FEE_MMA_BASE_REPORTER in installedFeeMmaParts) return
        val baseReporterClass = HostPerfOptimizationAdapter.resolveClass(
            loader,
            HostPerfOptimizationAdapter.Family.FEE_MMA_BASE_REPORTER,
            points
        ) ?: return
        val replayMethod = KavaMemberLookup.declaredMethods(baseReporterClass, makeAccessible = true) {
            !it.isStatic &&
                !Modifier.isAbstract(it.modifiers) &&
                !it.isBridge &&
                !it.isSynthetic &&
                it.returnType == Void.TYPE &&
                it.parameterCount == 1 &&
                it.parameterTypes[0] == Int::class.javaPrimitiveType
        }.singleOrNull() ?: return
        val ok = runCatching {
            environment.registrar.exact(
                "$ID.fee_mma_replay",
                replayMethod.declaringClass,
                replayMethod.name,
                *replayMethod.parameterTypes
            ) {
                before {
                    result = null
                    noteFeeMmaApplied(environment, "baseReporter.${replayMethod.name}")
                }
            }
        }.onFailure { throwable ->
            environment.logError("host_runtime_opt_fee_mma_a_err", "[BIL] fee_mma baseReporter.${replayMethod.name} 注册失败: $throwable")
        }.isSuccess
        if (ok) installedFeeMmaParts += PART_FEE_MMA_BASE_REPORTER
    }

    private fun installFeeMmaTouchSpotHooks(
        environment: HookEnvironment,
        loader: ClassLoader
    ) {
        if (PART_FEE_MMA_TOUCH_SPOT in installedFeeMmaParts) return
        val touchLambdaClass = KavaMemberLookup.classOrNull(loader, AD_TOUCH_SPOT_LAMBDA_CLASS) ?: return
        val hostUnit = resolveHostKotlinUnit(loader) ?: return
        val invokeSuspend = KavaMemberLookup.declaredMethods(touchLambdaClass, makeAccessible = true) {
            !it.isStatic && it.name == "invokeSuspend" && it.parameterCount == 1
        }.singleOrNull() ?: return
        val ok = runCatching {
            environment.registrar.exact(
                "$ID.fee_mma_touch_spot",
                invokeSuspend.declaringClass,
                invokeSuspend.name,
                *invokeSuspend.parameterTypes
            ) {
                before {
                    result = hostUnit
                    noteFeeMmaApplied(environment, "AdTouchSpotReportKt")
                }
            }
        }.onFailure { throwable ->
            environment.logError("host_runtime_opt_fee_mma_touch_err", "[BIL] AdTouchSpotReportKt 注册失败: $throwable")
        }.isSuccess
        if (ok) installedFeeMmaParts += PART_FEE_MMA_TOUCH_SPOT
    }

    private fun installAdUiDispatcherHooks(
        environment: HookEnvironment,
        loader: ClassLoader,
        points: HostPerfOptimizationPoints?
    ) {
        // 广告 UI 事件上报分发器与队列（经 HostPerfOptimizationAdapter 跨版本结构适配）：
        // 严禁在 Application.attach 阶段主动调用 GAdCoreKt.getGAdReport()，其 <clinit> 依赖
        // Foundation.instance() 尚未初始化。直接按适配并复验后的类挂钩，零静态初始化副作用。
        if (PART_AD_UI_DISPATCHER in installedFeeMmaParts) return
        val reportPresetClass = KavaMemberLookup.classOrNull(loader, HostPerfOptimizationAdapter.AD_REPORT_PRESET) ?: return
        val dispatcherClass = HostPerfOptimizationAdapter.resolveClass(
            loader,
            HostPerfOptimizationAdapter.Family.AD_UI_EVENT_DISPATCHER,
            points
        ) ?: return
        var hookedDispatcher = false
        val dispatchMethods = HostPerfOptimizationAdapter.findAdUiDispatcherMethods(
            dispatcherClass,
            reportPresetClass
        )
        for (dispatchMethod in dispatchMethods) {
            val paramSig = dispatchMethod.parameterTypes.joinToString("_") { it.simpleName }
            val ok = runCatching {
                environment.registrar.exact(
                    "$ID.ad_ui_dispatch_${dispatchMethod.name}_${dispatchMethod.parameterCount}_$paramSig",
                    dispatchMethod.declaringClass,
                    dispatchMethod.name,
                    *dispatchMethod.parameterTypes
                ) {
                    before {
                        result = null
                        noteFeeMmaApplied(environment, "adUiDispatcher.${dispatchMethod.name}")
                    }
                }
            }.onFailure { throwable ->
                environment.logError("host_runtime_opt_ad_ui_disp_err", "[BIL] adUiDispatcher.${dispatchMethod.name} 注册失败: $throwable")
            }.isSuccess
            if (ok) hookedDispatcher = true
        }
        if (hookedDispatcher) installedFeeMmaParts += PART_AD_UI_DISPATCHER
    }

    private fun installAdUiQueueHooks(
        environment: HookEnvironment,
        loader: ClassLoader,
        points: HostPerfOptimizationPoints?
    ) {
        if (PART_AD_UI_QUEUE in installedFeeMmaParts) return
        val fastJsonObjectClass = KavaMemberLookup.classOrNull(loader, HostPerfOptimizationAdapter.FASTJSON_OBJECT) ?: return
        val queueClass = HostPerfOptimizationAdapter.resolveClass(
            loader,
            HostPerfOptimizationAdapter.Family.AD_UI_EVENT_QUEUE,
            points
        ) ?: return
        val enqueueMethod = KavaMemberLookup.declaredMethods(queueClass, makeAccessible = true) {
            it.isStatic &&
                !it.isBridge &&
                !it.isSynthetic &&
                it.returnType == Void.TYPE &&
                it.parameterCount == 1 &&
                it.parameterTypes[0] == fastJsonObjectClass
        }.singleOrNull() ?: return
        val flushMethod = KavaMemberLookup.declaredMethods(queueClass, makeAccessible = true) {
            it.isStatic &&
                !it.isBridge &&
                !it.isSynthetic &&
                it.returnType == Void.TYPE &&
                it.parameterCount == 1 &&
                it.parameterTypes[0] == Boolean::class.javaPrimitiveType
        }.singleOrNull() ?: return
        var hookedQueue = false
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
                        noteFeeMmaApplied(environment, "adUiQueue.${method.name}")
                    }
                }
            }.onFailure { throwable ->
                environment.logError("host_runtime_opt_ad_ui_queue_err", "[BIL] adUiQueue.${method.name} 注册失败: $throwable")
            }.isSuccess
            if (ok) hookedQueue = true
        }
        if (hookedQueue) installedFeeMmaParts += PART_AD_UI_QUEUE
    }

    private fun installBLogLevelFilter(
        environment: HookEnvironment,
        loader: ClassLoader
    ): Boolean {
        val logged = AtomicBoolean(false)
        var hookedCount = 0

        fun noteApplied(detail: String) {
            if (!logged.get() && logged.compareAndSet(false, true)) {
                environment.reportRuntimeEvidence(ID, FeatureRuntimeStage.APPLIED)
                environment.logInfo(
                    "host_runtime_opt_blog",
                    "[BIL] 已启用 BLog/NativeLogger 低级别日志治理($detail, minLevel=WARN)"
                )
            }
        }

        // 1) 在 LogSetting.getLogcatPriority() / getLogfilePriority() 出口抬高阈值（仅初始化阶段调用，热路径零 Hook 开销）。
        //    BLog.initialize(LogSetting) 与 NativeLogger.<init>(LogSetting) 均通过这两个 getter 读取优先级，
        //    会同时把 NativeLogger Java minLevel 字段与 libblog.so 原生层阈值一起抬到 >= WARN(5)。
        KavaMemberLookup.classOrNull(loader, BLOG_LOG_SETTING_CLASS)?.let { logSettingClass ->
            for (getterName in arrayOf("getLogcatPriority", "getLogfilePriority")) {
                val getter = KavaMemberLookup.declaredMethods(logSettingClass, makeAccessible = true) {
                    !it.isStatic &&
                        !Modifier.isAbstract(it.modifiers) &&
                        it.name == getterName &&
                        it.parameterCount == 0 &&
                        it.returnType == Int::class.javaPrimitiveType
                }.singleOrNull() ?: continue
                val ok = runCatching {
                    environment.registrar.exact(
                        "$ID.blog_setting_$getterName",
                        getter.declaringClass,
                        getter.name
                    ) {
                        after {
                            val raw = result as? Int ?: return@after
                            val clamped = HostRuntimeOptimizationPolicy.clampBLogPriority(raw)
                            if (clamped != raw) {
                                result = clamped
                                noteApplied("LogSetting.$getterName=$raw->$clamped")
                            }
                        }
                    }
                }.onFailure { throwable ->
                    environment.logError(
                        "host_runtime_opt_blog_setting_err",
                        "[BIL] LogSetting.$getterName 注册失败: $throwable"
                    )
                }.isSuccess
                if (ok) hookedCount++
            }
        }

        // 2) NativeLogger 构造兜底钳制 minLevel 字段（结构定位唯一非静态 int 字段）+ 短路不检查级别的 event(String, String)。
        val nativeLoggerClass = KavaMemberLookup.classOrNull(loader, BLOG_NATIVE_LOGGER_CLASS)
        val nativeMinLevelField = nativeLoggerClass?.let { cls ->
            KavaMemberLookup.declaredFields(cls, makeAccessible = true) {
                !it.isStatic && it.type == Int::class.javaPrimitiveType
            }.singleOrNull()
        }
        fun clampNativeLoggerMinLevel(logger: Any): Boolean {
            val field = nativeMinLevelField ?: return false
            return runCatching {
                val raw = field.getInt(logger)
                val clamped = HostRuntimeOptimizationPolicy.clampBLogPriority(raw)
                if (clamped != raw) {
                    field.setInt(logger, clamped)
                    noteApplied("NativeLogger.minLevel=$raw->$clamped")
                    true
                } else {
                    false
                }
            }.getOrDefault(false)
        }
        if (nativeLoggerClass != null) {
            if (nativeMinLevelField != null) {
                KavaMemberLookup.declaredConstructors(nativeLoggerClass, makeAccessible = true)
                    .forEachIndexed { index, ctor ->
                        val ok = runCatching {
                            environment.registrar.constructor("$ID.blog_native_ctor_$index", ctor) {
                                after {
                                    val logger = instance ?: return@after
                                    clampNativeLoggerMinLevel(logger)
                                }
                            }
                        }.onFailure { throwable ->
                            environment.logError(
                                "host_runtime_opt_blog_native_ctor_err",
                                "[BIL] NativeLogger.<init> 注册失败: $throwable"
                            )
                        }.isSuccess
                        if (ok) hookedCount++
                    }
            }

            val nativeEvent = KavaMemberLookup.declaredMethods(nativeLoggerClass, makeAccessible = true) {
                !it.isStatic &&
                    it.name == "event" &&
                    it.returnType == Void.TYPE &&
                    it.parameterCount == 2 &&
                    it.parameterTypes[0] == String::class.java &&
                    it.parameterTypes[1] == String::class.java
            }.singleOrNull()
            if (nativeEvent != null) {
                val ok = runCatching {
                    environment.registrar.exact(
                        "$ID.blog_native_event",
                        nativeEvent.declaringClass,
                        nativeEvent.name,
                        String::class.java,
                        String::class.java
                    ) {
                        before {
                            result = null
                            noteApplied("NativeLogger.event")
                        }
                    }
                }.onFailure { throwable ->
                    environment.logError(
                        "host_runtime_opt_blog_native_event_err",
                        "[BIL] NativeLogger.event 注册失败: $throwable"
                    )
                }.isSuccess
                if (ok) hookedCount++
            }
        }

        // 3) 兼容启动早期占位日志器（BLog.initialize 前）以及延迟注入时已经完成初始化的场景。
        val blogClass = KavaMemberLookup.classOrNull(loader, BLOG_CLASS)
        val getLogger = blogClass?.let { cls ->
            KavaMemberLookup.declaredMethods(cls, makeAccessible = true) {
                it.isStatic && it.name == "getLogger" && it.parameterCount == 0
            }.singleOrNull()
        }
        val loggerInstance = getLogger?.let { runCatching { it.invoke(null) }.getOrNull() }
        if (loggerInstance != null) {
            if (nativeLoggerClass != null && nativeLoggerClass.isInstance(loggerInstance)) {
                if (clampNativeLoggerMinLevel(loggerInstance)) hookedCount++
            } else {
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
                                    noteApplied("early=${loggerClass.name}")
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
                                noteApplied("early=${loggerClass.name}")
                            }
                        }
                    }.onFailure { throwable ->
                        environment.logError("host_runtime_opt_blog_event_err", "[BIL] BLog.event 注册失败: $throwable")
                    }.isSuccess
                    if (ok) hookedCount++
                }
            }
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

        // 1) 短路 BasePegasusPlayerData（8.84–8.94 为 pegasus.data.base.a）/ BasePlayerItem 的内联日志描述，
        //    避免仅为打日志构建整份 PlayableParams。
        val inlinePlayItemClass = KavaMemberLookup.classOrNull(loader, INLINE_PLAY_ITEM_CLASS)
        if (inlinePlayItemClass != null) {
            val pegasusOwner = if (KavaMemberLookup.classOrNull(loader, BASE_PEGASUS_PLAYER_DATA_CLASS) != null) {
                BASE_PEGASUS_PLAYER_DATA_CLASS
            } else {
                LEGACY_BASE_PEGASUS_PLAYER_DATA_CLASS
            }
            val owners = listOf(pegasusOwner, BASE_PLAYER_ITEM_CLASS)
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

    private fun installBlConfigAndDdCacheOptimization(
        environment: HookEnvironment,
        loader: ClassLoader
    ): Boolean {
        var hookedAny = false
        val logged = AtomicBoolean(false)

        fun noteApplied(source: String) {
            if (logged.compareAndSet(false, true)) {
                environment.reportRuntimeEvidence(ID, FeatureRuntimeStage.APPLIED)
                environment.logInfo("host_runtime_opt_blconfig_dd", "[BIL] 已启用 BLConfig/DD 无锁短 TTL 缓存($source)")
            }
        }

        fun invalidateAll(includeContracts: Boolean) {
            if (includeContracts) {
                checkedOverrideFfOwner = null
                checkedOverrideFfSafe = false
                checkedOverrideConfigOwner = null
                checkedOverrideConfigSafe = false
            }
            blConfigDdCache.invalidateAll(includeContracts = includeContracts)
        }

        // 0) 顶层 GDynamicConfig 实现与 ConfigManager.Companion.isHitFF 单 before 快速命中路径：
        //    仅在 OverrideFF/OverrideConfig 已验证安全且缓存命中时直接返回，未命中走原生链路并在内层回填缓存，
        //    避免单次读配置穿越两次 Xposed 跳板与 after 回调。
        KavaMemberLookup.classOrNull(loader, GDYNAMIC_CONFIG_CLASS)?.let { gDynamicConfigClass ->
            for (implClass in resolveGDynamicConfigClasses(loader, gDynamicConfigClass)) {
                val implTag = implClass.name.substringAfterLast('.')
                val ffWithDefault = KavaMemberLookup.declaredMethods(implClass, makeAccessible = true) {
                    !it.isStatic &&
                        !it.isBridge &&
                        it.name == "ffWithDefault" &&
                        it.parameterCount == 2 &&
                        it.parameterTypes[0] == String::class.java &&
                        it.parameterTypes[1] == Boolean::class.javaPrimitiveType &&
                        it.returnType == Boolean::class.javaPrimitiveType
                }.singleOrNull()
                if (ffWithDefault != null) {
                    val ok = runCatching {
                        environment.registrar.exact(
                            "$ID.gdynamic_ff_with_default_$implTag",
                            ffWithDefault.declaringClass,
                            ffWithDefault.name,
                            String::class.java,
                            Boolean::class.javaPrimitiveType!!
                        ) {
                            before {
                                if (!checkedOverrideFfSafe) return@before
                                val key = argOrNull(0) as? String ?: return@before
                                val defVal = argOrNull(1) as? Boolean ?: return@before
                                val cached = blConfigDdCache.getOverrideFfWithDefault(
                                    key,
                                    defVal,
                                    SystemClock.uptimeMillis()
                                )
                                if (cached != null) {
                                    result = cached
                                    noteApplied("GDynamicConfig.ffWithDefault")
                                }
                            }
                        }
                    }.onFailure { throwable ->
                        environment.logError(
                            "host_runtime_opt_gdynamic_ff_def_err",
                            "[BIL] GDynamicConfig.ffWithDefault 注册失败: $throwable"
                        )
                    }.isSuccess
                    if (ok) hookedAny = true
                }

                val ffMethod = KavaMemberLookup.declaredMethods(implClass, makeAccessible = true) {
                    !it.isStatic &&
                        !it.isBridge &&
                        it.name == "ff" &&
                        it.parameterCount == 1 &&
                        it.parameterTypes[0] == String::class.java &&
                        it.returnType == Boolean::class.javaPrimitiveType
                }.singleOrNull()
                if (ffMethod != null) {
                    val ok = runCatching {
                        environment.registrar.exact(
                            "$ID.gdynamic_ff_$implTag",
                            ffMethod.declaringClass,
                            ffMethod.name,
                            String::class.java
                        ) {
                            before {
                                if (!checkedOverrideFfSafe) return@before
                                val key = argOrNull(0) as? String ?: return@before
                                val cached = blConfigDdCache.getOverrideFfNullable(
                                    key,
                                    true,
                                    SystemClock.uptimeMillis()
                                )
                                if (cached is Boolean) {
                                    result = cached
                                    noteApplied("GDynamicConfig.ff")
                                }
                            }
                        }
                    }.onFailure { throwable ->
                        environment.logError(
                            "host_runtime_opt_gdynamic_ff_err",
                            "[BIL] GDynamicConfig.ff 注册失败: $throwable"
                        )
                    }.isSuccess
                    if (ok) hookedAny = true
                }

                val configMethod = KavaMemberLookup.declaredMethods(implClass, makeAccessible = true) {
                    !it.isStatic &&
                        !it.isBridge &&
                        it.name == "config" &&
                        it.parameterCount == 2 &&
                        it.parameterTypes[0] == String::class.java &&
                        it.parameterTypes[1] == String::class.java &&
                        it.returnType == String::class.java
                }.singleOrNull()
                if (configMethod != null) {
                    val ok = runCatching {
                        environment.registrar.exact(
                            "$ID.gdynamic_config_$implTag",
                            configMethod.declaringClass,
                            configMethod.name,
                            String::class.java,
                            String::class.java
                        ) {
                            before {
                                if (!checkedOverrideConfigSafe) return@before
                                val key = argOrNull(0) as? String ?: return@before
                                val rawDef = argOrNull(1)
                                if (rawDef != null && rawDef !is String) return@before
                                val cached = blConfigDdCache.getStringConfig(
                                    key,
                                    rawDef,
                                    SystemClock.uptimeMillis()
                                )
                                if (cached !== HostRuntimeOptimizationPolicy.CACHE_MISS) {
                                    result = cached
                                    noteApplied("GDynamicConfig.config")
                                }
                            }
                        }
                    }.onFailure { throwable ->
                        environment.logError(
                            "host_runtime_opt_gdynamic_cfg_err",
                            "[BIL] GDynamicConfig.config 注册失败: $throwable"
                        )
                    }.isSuccess
                    if (ok) hookedAny = true
                }
            }
        }

        KavaMemberLookup.classOrNull(loader, CONFIG_MANAGER_COMPANION_CLASS)?.let { companionClass ->
            val isHitFf = KavaMemberLookup.declaredMethods(companionClass, makeAccessible = true) {
                !it.isStatic &&
                    !it.isBridge &&
                    it.name == "isHitFF" &&
                    it.parameterCount == 1 &&
                    it.parameterTypes[0] == String::class.java &&
                    it.returnType == Boolean::class.javaPrimitiveType
            }.singleOrNull()
            if (isHitFf != null) {
                val ok = runCatching {
                    environment.registrar.exact(
                        "$ID.blconfig_companion_is_hit_ff",
                        isHitFf.declaringClass,
                        isHitFf.name,
                        String::class.java
                    ) {
                        before {
                            if (!checkedOverrideFfSafe) return@before
                            val key = argOrNull(0) as? String ?: return@before
                            val cached = blConfigDdCache.getOverrideFfNullable(
                                key,
                                true,
                                SystemClock.uptimeMillis()
                            )
                            if (cached is Boolean) {
                                result = cached
                                noteApplied("ConfigManager.isHitFF")
                            }
                        }
                    }
                }.onFailure { throwable ->
                    environment.logError(
                        "host_runtime_opt_is_hit_ff_err",
                        "[BIL] ConfigManager.Companion.isHitFF 注册失败: $throwable"
                    )
                }.isSuccess
                if (ok) hookedAny = true
            }
        }

        // 1) ConfigManager.getAb() / getConfig() 稳定 Contract 引用缓存。
        KavaMemberLookup.classOrNull(loader, CONFIG_MANAGER_CLASS)?.let { configManagerClass ->
            val getAb = KavaMemberLookup.declaredMethods(configManagerClass, makeAccessible = true) {
                !it.isStatic && !Modifier.isAbstract(it.modifiers) && it.name == "getAb" && it.parameterCount == 0
            }.singleOrNull()
            if (getAb != null) {
                val ok = runCatching {
                    environment.registrar.exact(
                        "$ID.blconfig_get_ab",
                        getAb.declaringClass,
                        getAb.name
                    ) {
                        before {
                            val owner = instance
                            if (owner == null) {
                                contractTrack.enterHit()
                                return@before
                            }
                            val cached = blConfigDdCache.getAbContract(owner, SystemClock.uptimeMillis())
                            if (cached != null) {
                                result = cached
                                contractTrack.enterHit()
                                noteApplied("ConfigManager.getAb")
                                return@before
                            }
                            contractTrack.enterMiss(blConfigDdCache.currentEpoch())
                        }
                        after {
                            val missEpoch = contractTrack.exitMissEpoch()
                            if (missEpoch == HostHookMissTracker.NO_MISS_EPOCH || hasThrowable) return@after
                            val owner = instance ?: return@after
                            val contract = result ?: return@after
                            blConfigDdCache.putAbContract(owner, contract, missEpoch, SystemClock.uptimeMillis())
                        }
                    }
                }.onFailure { throwable ->
                    environment.logError("host_runtime_opt_get_ab_err", "[BIL] ConfigManager.getAb 注册失败: $throwable")
                }.isSuccess
                if (ok) hookedAny = true
            }

            val getConfig = KavaMemberLookup.declaredMethods(configManagerClass, makeAccessible = true) {
                !it.isStatic && !Modifier.isAbstract(it.modifiers) && it.name == "getConfig" && it.parameterCount == 0
            }.singleOrNull()
            if (getConfig != null) {
                val ok = runCatching {
                    environment.registrar.exact(
                        "$ID.blconfig_get_config",
                        getConfig.declaringClass,
                        getConfig.name
                    ) {
                        before {
                            val owner = instance
                            if (owner == null) {
                                contractTrack.enterHit()
                                return@before
                            }
                            val cached = blConfigDdCache.getConfigContract(owner, SystemClock.uptimeMillis())
                            if (cached != null) {
                                result = cached
                                contractTrack.enterHit()
                                noteApplied("ConfigManager.getConfig")
                                return@before
                            }
                            contractTrack.enterMiss(blConfigDdCache.currentEpoch())
                        }
                        after {
                            val missEpoch = contractTrack.exitMissEpoch()
                            if (missEpoch == HostHookMissTracker.NO_MISS_EPOCH || hasThrowable) return@after
                            val owner = instance ?: return@after
                            val contract = result ?: return@after
                            blConfigDdCache.putConfigContract(owner, contract, missEpoch, SystemClock.uptimeMillis())
                        }
                    }
                }.onFailure { throwable ->
                    environment.logError("host_runtime_opt_get_cfg_err", "[BIL] ConfigManager.getConfig 注册失败: $throwable")
                }.isSuccess
                if (ok) hookedAny = true
            }

            for (invMethod in KavaMemberLookup.declaredMethods(configManagerClass, makeAccessible = true) {
                !it.isStatic && !Modifier.isAbstract(it.modifiers) &&
                    (it.name == "clear" || it.name == "onLoggingStateChanged")
            }) {
                runCatching {
                    environment.registrar.exact(
                        "$ID.blconfig_inv_${invMethod.name}_${invMethod.parameterCount}",
                        invMethod.declaringClass,
                        invMethod.name,
                        *invMethod.parameterTypes
                    ) {
                        before { invalidateAll(includeContracts = true) }
                    }
                }.onFailure { throwable ->
                    environment.logError(
                        "host_runtime_opt_blconfig_inv_err",
                        "[BIL] ConfigManager.${invMethod.name} 失效注册失败: $throwable"
                    )
                }
            }
        }

        // 2) OverrideFF 与 OverrideConfig 短 TTL 缓存 + clear() 即时失效。
        val userDelegateClass = KavaMemberLookup.classOrNull(loader, CONFIG_USER_DELEGATE_CLASS)
        val getReportDiff = userDelegateClass?.let { delegateCls ->
            KavaMemberLookup.declaredMethods(delegateCls, makeAccessible = true) {
                !it.isStatic && it.name == "getReportDiff" && it.parameterCount == 0 &&
                    it.returnType == Boolean::class.javaPrimitiveType
            }.singleOrNull()
        }
        val getFallbackToOrigin = userDelegateClass?.let { delegateCls ->
            KavaMemberLookup.declaredMethods(delegateCls, makeAccessible = true) {
                !it.isStatic && it.name == "getFallbackToOrigin" && it.parameterCount == 0 &&
                    it.returnType == Boolean::class.javaPrimitiveType
            }.singleOrNull()
        }

        val overrideFfClass = KavaMemberLookup.classOrNull(loader, OVERRIDE_FF_CLASS)
        if (overrideFfClass != null && userDelegateClass != null && getReportDiff != null && getFallbackToOrigin != null) {
            val delegateField = KavaMemberLookup.declaredFields(overrideFfClass, makeAccessible = true) {
                !it.isStatic && userDelegateClass.isAssignableFrom(it.type)
            }.singleOrNull()

            if (delegateField != null) {
                fun isSafeOverrideFf(owner: Any): Boolean {
                    if (owner === checkedOverrideFfOwner) return checkedOverrideFfSafe
                    val safe = runCatching {
                        val delegate = delegateField.get(owner) ?: return@runCatching false
                        val reportDiff = getReportDiff.invoke(delegate) as? Boolean ?: true
                        val fallback = getFallbackToOrigin.invoke(delegate) as? Boolean ?: true
                        !reportDiff && !fallback
                    }.getOrDefault(false)
                    checkedOverrideFfOwner = owner
                    checkedOverrideFfSafe = safe
                    return safe
                }

                val getWithDefault = KavaMemberLookup.declaredMethods(overrideFfClass, makeAccessible = true) {
                    !it.isStatic &&
                        !it.isBridge &&
                        it.name == "getWithDefault" &&
                        it.parameterCount == 2 &&
                        it.parameterTypes[0] == String::class.java &&
                        it.parameterTypes[1] == Boolean::class.javaPrimitiveType &&
                        it.returnType == Boolean::class.javaPrimitiveType
                }.singleOrNull()
                if (getWithDefault != null) {
                    val ok = runCatching {
                        environment.registrar.exact(
                            "$ID.override_ff_get_with_default",
                            getWithDefault.declaringClass,
                            getWithDefault.name,
                            *getWithDefault.parameterTypes
                        ) {
                            before {
                                val owner = instance
                                val key = argOrNull(0) as? String
                                val defVal = argOrNull(1) as? Boolean
                                if (owner == null || key == null || defVal == null || !isSafeOverrideFf(owner)) {
                                    overrideFfTrack.enterHit()
                                    return@before
                                }
                                val cached = blConfigDdCache.getOverrideFfWithDefault(
                                    key,
                                    defVal,
                                    SystemClock.uptimeMillis()
                                )
                                if (cached != null) {
                                    result = cached
                                    overrideFfTrack.enterHit()
                                    noteApplied("OverrideFF.getWithDefault")
                                    return@before
                                }
                                overrideFfTrack.enterMiss(blConfigDdCache.currentEpoch())
                            }
                            after {
                                val missEpoch = overrideFfTrack.exitMissEpoch()
                                if (missEpoch == HostHookMissTracker.NO_MISS_EPOCH || hasThrowable) return@after
                                val key = argOrNull(0) as? String ?: return@after
                                val defVal = argOrNull(1) as? Boolean ?: return@after
                                val value = result as? Boolean ?: return@after
                                blConfigDdCache.putOverrideFfWithDefault(
                                    key,
                                    defVal,
                                    value,
                                    missEpoch,
                                    SystemClock.uptimeMillis()
                                )
                            }
                        }
                    }.onFailure { throwable ->
                        environment.logError(
                            "host_runtime_opt_override_ff_def_err",
                            "[BIL] OverrideFF.getWithDefault 注册失败: $throwable"
                        )
                    }.isSuccess
                    if (ok) hookedAny = true
                }

                // 挂钩具体实现方法 (String, Boolean): Boolean（覆盖 Contract.get(String, Object) 桥接入口），零混淆方法名。
                val getNullableBool = KavaMemberLookup.declaredMethods(overrideFfClass, makeAccessible = true) {
                    !it.isStatic &&
                        !it.isBridge &&
                        !it.isSynthetic &&
                        it.parameterCount == 2 &&
                        it.parameterTypes[0] == String::class.java &&
                        it.parameterTypes[1] == Boolean::class.javaObjectType &&
                        it.returnType == Boolean::class.javaObjectType
                }.singleOrNull()
                if (getNullableBool != null) {
                    val ok = runCatching {
                        environment.registrar.exact(
                            "$ID.override_ff_get_nullable",
                            getNullableBool.declaringClass,
                            getNullableBool.name,
                            *getNullableBool.parameterTypes
                        ) {
                            before {
                                val owner = instance
                                val key = argOrNull(0) as? String
                                val rawDef = argOrNull(1)
                                if (owner == null ||
                                    key == null ||
                                    (rawDef != null && rawDef !is Boolean) ||
                                    !isSafeOverrideFf(owner)
                                ) {
                                    overrideFfTrack.enterHit()
                                    return@before
                                }
                                val cached = blConfigDdCache.getOverrideFfNullable(
                                    key,
                                    rawDef,
                                    SystemClock.uptimeMillis()
                                )
                                if (cached !== HostRuntimeOptimizationPolicy.CACHE_MISS) {
                                    result = cached
                                    overrideFfTrack.enterHit()
                                    noteApplied("OverrideFF.get")
                                    return@before
                                }
                                overrideFfTrack.enterMiss(blConfigDdCache.currentEpoch())
                            }
                            after {
                                val missEpoch = overrideFfTrack.exitMissEpoch()
                                if (missEpoch == HostHookMissTracker.NO_MISS_EPOCH || hasThrowable) return@after
                                val key = argOrNull(0) as? String ?: return@after
                                val rawDef = argOrNull(1)
                                if (rawDef != null && rawDef !is Boolean) return@after
                                val value = result
                                if (value != null && value !is Boolean) return@after
                                blConfigDdCache.putOverrideFfNullable(
                                    key,
                                    rawDef,
                                    value,
                                    missEpoch,
                                    SystemClock.uptimeMillis()
                                )
                            }
                        }
                    }.onFailure { throwable ->
                        environment.logError(
                            "host_runtime_opt_override_ff_get_err",
                            "[BIL] OverrideFF.get 注册失败: $throwable"
                        )
                    }.isSuccess
                    if (ok) hookedAny = true
                }

                val clearFf = KavaMemberLookup.declaredMethods(overrideFfClass, makeAccessible = true) {
                    !it.isStatic && !Modifier.isAbstract(it.modifiers) && it.name == "clear" && it.parameterCount == 0
                }.singleOrNull()
                if (clearFf != null) {
                    runCatching {
                        environment.registrar.exact(
                            "$ID.override_ff_clear",
                            clearFf.declaringClass,
                            clearFf.name
                        ) {
                            before { invalidateAll(includeContracts = true) }
                        }
                    }.onFailure { throwable ->
                        environment.logError(
                            "host_runtime_opt_override_ff_clear_err",
                            "[BIL] OverrideFF.clear 失效注册失败: $throwable"
                        )
                    }
                }
            }
        }

        val overrideConfigClass = KavaMemberLookup.classOrNull(loader, OVERRIDE_CONFIG_CLASS)
        if (overrideConfigClass != null && userDelegateClass != null && getReportDiff != null && getFallbackToOrigin != null) {
            val delegateField = KavaMemberLookup.declaredFields(overrideConfigClass, makeAccessible = true) {
                !it.isStatic && userDelegateClass.isAssignableFrom(it.type)
            }.singleOrNull()

            if (delegateField != null) {
                fun isSafeOverrideConfig(owner: Any): Boolean {
                    if (owner === checkedOverrideConfigOwner) return checkedOverrideConfigSafe
                    val safe = runCatching {
                        val delegate = delegateField.get(owner) ?: return@runCatching false
                        val reportDiff = getReportDiff.invoke(delegate) as? Boolean ?: true
                        val fallback = getFallbackToOrigin.invoke(delegate) as? Boolean ?: true
                        !reportDiff && !fallback
                    }.getOrDefault(false)
                    checkedOverrideConfigOwner = owner
                    checkedOverrideConfigSafe = safe
                    return safe
                }

                // 挂钩具体实现方法 (String, String): String（覆盖 Contract.get(String, Object) 桥接入口），零混淆方法名。
                val getStringConfig = KavaMemberLookup.declaredMethods(overrideConfigClass, makeAccessible = true) {
                    !it.isStatic &&
                        !it.isBridge &&
                        !it.isSynthetic &&
                        it.parameterCount == 2 &&
                        it.parameterTypes[0] == String::class.java &&
                        it.parameterTypes[1] == String::class.java &&
                        it.returnType == String::class.java
                }.singleOrNull()
                if (getStringConfig != null) {
                    val ok = runCatching {
                        environment.registrar.exact(
                            "$ID.override_config_get_string",
                            getStringConfig.declaringClass,
                            getStringConfig.name,
                            *getStringConfig.parameterTypes
                        ) {
                            before {
                                val owner = instance
                                val key = argOrNull(0) as? String
                                val rawDef = argOrNull(1)
                                if (owner == null ||
                                    key == null ||
                                    (rawDef != null && rawDef !is String) ||
                                    !isSafeOverrideConfig(owner)
                                ) {
                                    overrideConfigTrack.enterHit()
                                    return@before
                                }
                                val cached = blConfigDdCache.getStringConfig(
                                    key,
                                    rawDef,
                                    SystemClock.uptimeMillis()
                                )
                                if (cached !== HostRuntimeOptimizationPolicy.CACHE_MISS) {
                                    result = cached
                                    overrideConfigTrack.enterHit()
                                    noteApplied("OverrideConfig.get")
                                    return@before
                                }
                                overrideConfigTrack.enterMiss(blConfigDdCache.currentEpoch())
                            }
                            after {
                                val missEpoch = overrideConfigTrack.exitMissEpoch()
                                if (missEpoch == HostHookMissTracker.NO_MISS_EPOCH || hasThrowable) return@after
                                val key = argOrNull(0) as? String ?: return@after
                                val rawDef = argOrNull(1)
                                if (rawDef != null && rawDef !is String) return@after
                                val value = result
                                if (value != null && value !is String) return@after
                                blConfigDdCache.putStringConfig(
                                    key,
                                    rawDef,
                                    value,
                                    missEpoch,
                                    SystemClock.uptimeMillis()
                                )
                            }
                        }
                    }.onFailure { throwable ->
                        environment.logError(
                            "host_runtime_opt_override_cfg_get_err",
                            "[BIL] OverrideConfig.get 注册失败: $throwable"
                        )
                    }.isSuccess
                    if (ok) hookedAny = true
                }

                val clearCfg = KavaMemberLookup.declaredMethods(overrideConfigClass, makeAccessible = true) {
                    !it.isStatic && !Modifier.isAbstract(it.modifiers) && it.name == "clear" && it.parameterCount == 0
                }.singleOrNull()
                if (clearCfg != null) {
                    runCatching {
                        environment.registrar.exact(
                            "$ID.override_config_clear",
                            clearCfg.declaringClass,
                            clearCfg.name
                        ) {
                            before { invalidateAll(includeContracts = true) }
                        }
                    }.onFailure { throwable ->
                        environment.logError(
                            "host_runtime_opt_override_cfg_clear_err",
                            "[BIL] OverrideConfig.clear 失效注册失败: $throwable"
                        )
                    }
                }
            }
        }

        // 3) DDContainer.get(String, KSerializer, Object, Context) 短 TTL 缓存（仅 context == null 且不可变值）。
        KavaMemberLookup.classOrNull(loader, DD_CONTAINER_CLASS)?.let { ddContainerClass ->
            val getMethod = KavaMemberLookup.declaredMethods(ddContainerClass, makeAccessible = true) {
                !it.isStatic &&
                    it.name == "get" &&
                    it.parameterCount == 4 &&
                    it.parameterTypes[0] == String::class.java &&
                    it.returnType == Any::class.java
            }.singleOrNull()
            if (getMethod != null) {
                val ok = runCatching {
                    environment.registrar.exact(
                        "$ID.dd_container_get",
                        getMethod.declaringClass,
                        getMethod.name,
                        *getMethod.parameterTypes
                    ) {
                        before {
                            val owner = instance
                            val key = argOrNull(0) as? String
                            val serializer = argOrNull(1)
                            val defaultValue = argOrNull(2)
                            val context = argOrNull(3)
                            if (owner == null ||
                                key == null ||
                                serializer == null ||
                                context != null ||
                                !HostRuntimeOptimizationPolicy.isCacheableDdValue(defaultValue)
                            ) {
                                ddGetTrack.enterHit()
                                return@before
                            }
                            val cached = blConfigDdCache.getDdValue(
                                owner = owner,
                                key = key,
                                serializer = serializer,
                                defaultValue = defaultValue,
                                nowUptimeMs = SystemClock.uptimeMillis()
                            )
                            if (cached !== HostRuntimeOptimizationPolicy.CACHE_MISS) {
                                result = cached
                                ddGetTrack.enterHit()
                                noteApplied("DDContainer.get")
                                return@before
                            }
                            ddGetTrack.enterMiss(blConfigDdCache.currentEpoch())
                        }
                        after {
                            val missEpoch = ddGetTrack.exitMissEpoch()
                            if (missEpoch == HostHookMissTracker.NO_MISS_EPOCH || hasThrowable) return@after
                            val owner = instance ?: return@after
                            val key = argOrNull(0) as? String ?: return@after
                            val serializer = argOrNull(1) ?: return@after
                            val defaultValue = argOrNull(2)
                            blConfigDdCache.putDdValue(
                                owner = owner,
                                key = key,
                                serializer = serializer,
                                defaultValue = defaultValue,
                                value = result,
                                enteredEpoch = missEpoch,
                                nowUptimeMs = SystemClock.uptimeMillis()
                            )
                        }
                    }
                }.onFailure { throwable ->
                    environment.logError(
                        "host_runtime_opt_dd_get_err",
                        "[BIL] DDContainer.get 注册失败: $throwable"
                    )
                }.isSuccess
                if (ok) hookedAny = true
            }

            // DDContainer 变更/切环境/更新/回退即时失效。
            for (mutMethod in KavaMemberLookup.declaredMethods(ddContainerClass, makeAccessible = true) {
                !it.isStatic &&
                    (it.name == "changeEnv" || it.name == "update" || it.name == "updateToLatest" || it.name == "fallback")
            }) {
                val includeContracts = mutMethod.name == "changeEnv"
                runCatching {
                    environment.registrar.exact(
                        "$ID.dd_inv_${mutMethod.name}_${mutMethod.parameterCount}",
                        mutMethod.declaringClass,
                        mutMethod.name,
                        *mutMethod.parameterTypes
                    ) {
                        before { invalidateAll(includeContracts = includeContracts) }
                        after { invalidateAll(includeContracts = includeContracts) }
                    }
                }.onFailure { throwable ->
                    environment.logError(
                        "host_runtime_opt_dd_inv_err",
                        "[BIL] DDContainer.${mutMethod.name} 失效注册失败: $throwable"
                    )
                }
            }
        }

        // 4) PropertyCenter.onPropertyUpdated(String) / DecisionCenter 键更新 / DateCenterFlow 版本更新即时失效。
        KavaMemberLookup.classOrNull(loader, DD_PROPERTY_CENTER_CLASS)?.let { propCenterClass ->
            val onPropUpdated = KavaMemberLookup.declaredMethods(propCenterClass, makeAccessible = true) {
                !it.isStatic &&
                    it.name == "onPropertyUpdated" &&
                    it.parameterCount == 1 &&
                    it.parameterTypes[0] == String::class.java
            }.singleOrNull()
            if (onPropUpdated != null) {
                runCatching {
                    environment.registrar.exact(
                        "$ID.dd_inv_prop_updated",
                        onPropUpdated.declaringClass,
                        onPropUpdated.name,
                        String::class.java
                    ) {
                        before { invalidateAll(includeContracts = false) }
                    }
                }.onFailure { throwable ->
                    environment.logError(
                        "host_runtime_opt_dd_prop_inv_err",
                        "[BIL] PropertyCenter.onPropertyUpdated 失效注册失败: $throwable"
                    )
                }
            }
        }

        KavaMemberLookup.classOrNull(loader, DD_DECISION_CENTER_CLASS)?.let { decisionCenterClass ->
            val didKeysUpdated = KavaMemberLookup.declaredMethods(decisionCenterClass, makeAccessible = true) {
                !it.isStatic &&
                    it.returnType == Void.TYPE &&
                    it.parameterCount == 1 &&
                    Set::class.java.isAssignableFrom(it.parameterTypes[0])
            }.singleOrNull()
            if (didKeysUpdated != null) {
                runCatching {
                    environment.registrar.exact(
                        "$ID.dd_inv_decision_keys",
                        didKeysUpdated.declaringClass,
                        didKeysUpdated.name,
                        *didKeysUpdated.parameterTypes
                    ) {
                        before {
                            val keys = argOrNull(0) as? Collection<*>
                            blConfigDdCache.invalidateKeys(keys)
                        }
                    }
                }.onFailure { throwable ->
                    environment.logError(
                        "host_runtime_opt_dd_keys_inv_err",
                        "[BIL] DecisionCenter 键更新失效注册失败: $throwable"
                    )
                }
            }
        }

        val ddVersionClass = KavaMemberLookup.classOrNull(loader, DD_VERSION_CLASS)
        val dataCenterFlowClass = KavaMemberLookup.classOrNull(loader, DD_DATA_CENTER_FLOW_CLASS)
        if (ddVersionClass != null && dataCenterFlowClass != null) {
            val didVersionUpdated = KavaMemberLookup.declaredMethods(dataCenterFlowClass, makeAccessible = true) {
                !it.isStatic &&
                    it.returnType == Void.TYPE &&
                    it.parameterCount == 1 &&
                    it.parameterTypes[0] == ddVersionClass
            }.singleOrNull()
            if (didVersionUpdated != null) {
                runCatching {
                    environment.registrar.exact(
                        "$ID.dd_inv_version_updated",
                        didVersionUpdated.declaringClass,
                        didVersionUpdated.name,
                        ddVersionClass
                    ) {
                        before { invalidateAll(includeContracts = false) }
                    }
                }.onFailure { throwable ->
                    environment.logError(
                        "host_runtime_opt_dd_ver_inv_err",
                        "[BIL] DateCenterFlow 版本失效注册失败: $throwable"
                    )
                }
            }
        }

        return hookedAny
    }

    private fun installNeuronTelemetryOptimization(
        environment: HookEnvironment,
        loader: ClassLoader
    ): Boolean {
        var hookedAny = false
        val logged = AtomicBoolean(false)

        fun noteApplied(source: String) {
            if (!logged.get() && logged.compareAndSet(false, true)) {
                environment.reportRuntimeEvidence(ID, FeatureRuntimeStage.APPLIED)
                environment.logInfo("host_runtime_opt_neuron", "[BIL] 已启用 OkHttpReporter/Neuron 技术遥测治理($source)")
            }
        }

        // 1) 短路纯网络/图片 APM 遥测入口 OkHttpReporter.report(NetworkEvent)。
        KavaMemberLookup.classOrNull(loader, OKHTTP_REPORTER_CLASS)?.let { reporterClass ->
            val reportMethod = KavaMemberLookup.declaredMethods(reporterClass, makeAccessible = true) {
                !it.isStatic &&
                    !Modifier.isAbstract(it.modifiers) &&
                    it.name == "report" &&
                    it.parameterCount == 1 &&
                    it.returnType == Void.TYPE
            }.singleOrNull()
            if (reportMethod != null) {
                val ok = runCatching {
                    environment.registrar.exact(
                        "$ID.okhttp_reporter_report",
                        reportMethod.declaringClass,
                        reportMethod.name,
                        *reportMethod.parameterTypes
                    ) {
                        before {
                            result = null
                            noteApplied("OkHttpReporter.report")
                        }
                    }
                }.onFailure { throwable ->
                    environment.logError(
                        "host_runtime_opt_okhttp_reporter_err",
                        "[BIL] OkHttpReporter.report 注册失败: $throwable"
                    )
                }.isSuccess
                if (ok) hookedAny = true
            }
        }

        // 2) 短路 Neurons 中纯技术 APM/CDN/IJK 监控方法（完整保留点击/曝光/PV/播放器行为/通用业务与崩溃上报）。
        KavaMemberLookup.classOrNull(loader, NEURONS_CLASS)?.let { neuronsClass ->
            val telemetryMethods = KavaMemberLookup.declaredMethods(neuronsClass, makeAccessible = true) {
                !Modifier.isAbstract(it.modifiers) &&
                    !it.isBridge &&
                    !it.isSynthetic &&
                    it.returnType == Void.TYPE &&
                    it.name in NEURON_PURE_TELEMETRY_METHODS
            }
            for (method in telemetryMethods) {
                val ok = runCatching {
                    environment.registrar.exact(
                        "$ID.neurons_${method.name}_${method.parameterCount}",
                        method.declaringClass,
                        method.name,
                        *method.parameterTypes
                    ) {
                        before {
                            result = null
                            noteApplied("Neurons.${method.name}")
                        }
                    }
                }.onFailure { throwable ->
                    environment.logError(
                        "host_runtime_opt_neurons_err",
                        "[BIL] Neurons.${method.name} 注册失败: $throwable"
                    )
                }.isSuccess
                if (ok) hookedAny = true
            }
        }

        // 3) 优化 EventFilterInterceptor.intercept(Event)：调试白名单为空时跳过无意义的 runBlocking 查 buvid，
        //    按 10s TTL 缓存配置快照并执行与原生字节码等价的采样判定；白名单非空或结构不符时回退原生实现。
        val filterClass = KavaMemberLookup.classOrNull(loader, NEURON_EVENT_FILTER_CLASS)
        val eventInterface = KavaMemberLookup.classOrNull(loader, NEURON_EVENT_INTERFACE)
        val hostFunction0Class = KavaMemberLookup.classOrNull(loader, KOTLIN_FUNCTION0_CLASS)
        if (filterClass != null && eventInterface != null && hostFunction0Class != null) {
            val interceptMethod = KavaMemberLookup.declaredMethods(filterClass, makeAccessible = true) {
                !it.isStatic &&
                    !it.isBridge &&
                    !Modifier.isAbstract(it.modifiers) &&
                    it.name == "intercept" &&
                    (
                        (it.parameterCount == 1 &&
                            it.parameterTypes[0] == eventInterface &&
                            it.returnType == eventInterface) ||
                            (it.parameterCount == 2 &&
                                it.parameterTypes[0] == eventInterface &&
                                it.parameterTypes[1].name == KOTLIN_CONTINUATION_CLASS &&
                                it.returnType == Any::class.java)
                        )
            }.singleOrNull()
            val getEventId = KavaMemberLookup.declaredMethods(eventInterface, makeAccessible = true) {
                !it.isStatic && it.name == "getEventId" && it.parameterCount == 0 &&
                    it.returnType == String::class.java
            }.singleOrNull()
            val getLogId = KavaMemberLookup.declaredMethods(eventInterface, makeAccessible = true) {
                !it.isStatic && it.name == "getLogId" && it.parameterCount == 0 &&
                    it.returnType == String::class.java
            }.singleOrNull()
            val function0Invoke = KavaMemberLookup.declaredMethods(hostFunction0Class, makeAccessible = true) {
                !it.isStatic && it.name == "invoke" && it.parameterCount == 0
            }.singleOrNull()

            // 结构定位 EventFilterInterceptor 上 3 个同类型配置持有者字段（oh0/b），零混淆名依赖。
            val holderGroups = KavaMemberLookup.declaredFields(filterClass, makeAccessible = true) { !it.isStatic }
                .groupBy { it.type }
                .entries
                .filter { (type, fields) ->
                    fields.size == 3 && !type.isPrimitive &&
                        KavaMemberLookup.declaredMethods(type, makeAccessible = true) {
                            !it.isStatic && !Modifier.isAbstract(it.modifiers) &&
                                it.name == "get" && it.parameterCount == 0 && it.returnType == Any::class.java
                        }.singleOrNull() != null
                }
            val holderEntry = holderGroups.singleOrNull()
            val holderFields = holderEntry?.value
            val holderGetMethod = holderEntry?.key?.let { holderType ->
                KavaMemberLookup.declaredMethods(holderType, makeAccessible = true) {
                    !it.isStatic && !Modifier.isAbstract(it.modifiers) &&
                        it.name == "get" && it.parameterCount == 0 && it.returnType == Any::class.java
                }.singleOrNull()
            }

            if (interceptMethod != null &&
                getEventId != null &&
                getLogId != null &&
                function0Invoke != null &&
                holderFields != null &&
                holderGetMethod != null
            ) {
                fun loadFilterSnapshot(owner: Any, nowUptimeMs: Long): NeuronFilterSnapshot {
                    val existing = neuronFilterSnapshot
                    if (existing != null &&
                        existing.owner === owner &&
                        HostRuntimeOptimizationPolicy.isCacheFresh(
                            existing.cachedAtMs,
                            nowUptimeMs,
                            HostRuntimeOptimizationPolicy.NEURON_FILTER_SNAPSHOT_TTL_MS
                        )
                    ) {
                        return existing
                    }
                    val snapshot = runCatching {
                        var whitelist: Set<*>? = null
                        var eventRates: Map<*, *>? = null
                        var trackTRate: Double? = null
                        var matchedSets = 0
                        var matchedMaps = 0
                        for (field in holderFields) {
                            val holder = field.get(owner) ?: return@runCatching NeuronFilterSnapshot(
                                owner,
                                useFastPath = false,
                                eventRates = emptyMap<Any, Any>(),
                                trackTRate = null,
                                cachedAtMs = nowUptimeMs
                            )
                            when (val value = holderGetMethod.invoke(holder)) {
                                is Set<*> -> {
                                    whitelist = value
                                    matchedSets++
                                }
                                is Map<*, *> -> {
                                    eventRates = value
                                    matchedMaps++
                                }
                                is Number -> trackTRate = value.toDouble()
                                null -> Unit
                                else -> return@runCatching NeuronFilterSnapshot(
                                    owner,
                                    useFastPath = false,
                                    eventRates = emptyMap<Any, Any>(),
                                    trackTRate = null,
                                    cachedAtMs = nowUptimeMs
                                )
                            }
                        }
                        val resolvedWhitelist = whitelist
                        val resolvedEventRates = eventRates
                        val validStructure = matchedSets == 1 &&
                            matchedMaps == 1 &&
                            resolvedWhitelist != null &&
                            resolvedEventRates != null
                        NeuronFilterSnapshot(
                            owner = owner,
                            useFastPath = validStructure && resolvedWhitelist.isEmpty(),
                            eventRates = resolvedEventRates ?: emptyMap<Any, Any>(),
                            trackTRate = trackTRate,
                            cachedAtMs = nowUptimeMs
                        )
                    }.getOrElse {
                        NeuronFilterSnapshot(
                            owner = owner,
                            useFastPath = false,
                            eventRates = emptyMap<Any, Any>(),
                            trackTRate = null,
                            cachedAtMs = nowUptimeMs
                        )
                    }
                    neuronFilterSnapshot = snapshot
                    return snapshot
                }

                fun resolveSelfSamplerField(eventClass: Class<*>): Field? {
                    val cached = neuronEventSelfSamplerFields[eventClass]
                    if (cached != null) return cached as? Field
                    val matched = KavaMemberLookup.declaredFields(eventClass, makeAccessible = true) {
                        !it.isStatic && hostFunction0Class.isAssignableFrom(it.type)
                    }.singleOrNull()
                    neuronEventSelfSamplerFields[eventClass] = matched ?: NO_FIELD_SENTINEL
                    return matched
                }

                val ok = runCatching {
                    environment.registrar.exact(
                        "$ID.neuron_event_filter_fast",
                        interceptMethod.declaringClass,
                        interceptMethod.name,
                        *interceptMethod.parameterTypes
                    ) {
                        before {
                            val owner = instance ?: return@before
                            val event = argOrNull(0) ?: return@before
                            if (!eventInterface.isInstance(event)) return@before
                            val snapshot = loadFilterSnapshot(owner, SystemClock.uptimeMillis())
                            if (!snapshot.useFastPath) return@before
                            val selfSamplerField = resolveSelfSamplerField(event.javaClass) ?: return@before
                            val decision = runCatching {
                                val selfSampler = selfSamplerField.get(event)
                                val selfSamplePass = if (selfSampler != null) {
                                    function0Invoke.invoke(selfSampler) as? Boolean
                                } else {
                                    null
                                }
                                val logId = getLogId.invoke(event) as? String
                                val eventId = getEventId.invoke(event) as? String
                                HostRuntimeOptimizationPolicy.shouldKeepNeuronEvent(
                                    selfSamplePass = selfSamplePass,
                                    logId = logId,
                                    eventId = eventId,
                                    trackTRate = snapshot.trackTRate,
                                    eventRates = snapshot.eventRates,
                                    nextRandomUnit = { ThreadLocalRandom.current().nextDouble() }
                                )
                            }.getOrNull() ?: return@before
                            result = if (decision) event else null
                            noteApplied("EventFilterInterceptor.intercept")
                        }
                    }
                }.onFailure { throwable ->
                    environment.logError(
                        "host_runtime_opt_neuron_filter_err",
                        "[BIL] EventFilterInterceptor.intercept 注册失败: $throwable"
                    )
                }.isSuccess
                if (ok) hookedAny = true
            }
        }

        return hookedAny
    }

    private fun resolveGDynamicConfigClasses(
        loader: ClassLoader,
        gDynamicConfigClass: Class<*>
    ): List<Class<*>> {
        val found = LinkedHashSet<Class<*>>()
        for (ownerClassName in BLCONFIG_INIT_TASK_OWNER_CANDIDATES) {
            val ownerClass = KavaMemberLookup.classOrNull(loader, ownerClassName) ?: continue
            var matchedInOwner = false
            runCatching { ownerClass.declaredClasses }.getOrNull()?.forEach { nested ->
                if (!nested.isInterface && gDynamicConfigClass.isAssignableFrom(nested)) {
                    found.add(nested)
                    matchedInOwner = true
                }
            }
            if (!matchedInOwner) {
                for (suffix in INLINE_PLAY_ITEM_INNER_SUFFIXES) {
                    val candidate = KavaMemberLookup.classOrNull(loader, "$ownerClassName\$$suffix")
                        ?: continue
                    if (!candidate.isInterface && gDynamicConfigClass.isAssignableFrom(candidate)) {
                        found.add(candidate)
                    }
                }
            }
        }
        return found.toList()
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

    private fun installChronosCanvasTextOptimization(
        environment: HookEnvironment,
        loader: ClassLoader
    ): Boolean {
        val cronCanvasClass = KavaMemberLookup.classOrNull(loader, CHRONOS_CANVAS_CLASS) ?: return false
        val bitmapField = KavaMemberLookup.fieldOrNull(cronCanvasClass, "bitmap")
            ?.takeIf { !it.isStatic && it.makeAccessible() } ?: return false
        val canvasField = KavaMemberLookup.fieldOrNull(cronCanvasClass, "canvas")
            ?.takeIf { !it.isStatic && Canvas::class.java.isAssignableFrom(it.type) && it.makeAccessible() }
            ?: return false
        val paintField = KavaMemberLookup.fieldOrNull(cronCanvasClass, "paint")
            ?.takeIf { !it.isStatic && TextPaint::class.java.isAssignableFrom(it.type) && it.makeAccessible() }
            ?: return false
        val matrixField = KavaMemberLookup.fieldOrNull(cronCanvasClass, "matrix")
            ?.takeIf { !it.isStatic && Matrix::class.java.isAssignableFrom(it.type) && it.makeAccessible() }
            ?: return false
        val clipPathField = KavaMemberLookup.fieldOrNull(cronCanvasClass, "clipPath")
            ?.takeIf { !it.isStatic && Path::class.java.isAssignableFrom(it.type) && it.makeAccessible() }
            ?: return false
        val maxWidthField = KavaMemberLookup.fieldOrNull(cronCanvasClass, "maxWidth")
            ?.takeIf { !it.isStatic && it.type == classOf<Float>() && it.makeAccessible() }
            ?: return false
        val alignmentField = KavaMemberLookup.fieldOrNull(cronCanvasClass, "alignment")
            ?.takeIf { !it.isStatic && Layout.Alignment::class.java.isAssignableFrom(it.type) && it.makeAccessible() }
            ?: return false
        val fillColorField = KavaMemberLookup.fieldOrNull(cronCanvasClass, "fillColor")
            ?.takeIf { !it.isStatic && it.type == classOf<Int>() && it.makeAccessible() }
            ?: return false
        val strokeColorField = KavaMemberLookup.fieldOrNull(cronCanvasClass, "strokeColor")
            ?.takeIf { !it.isStatic && it.type == classOf<Int>() && it.makeAccessible() }
            ?: return false

        val measureTextMethod = KavaMemberLookup.declaredMethods(cronCanvasClass, makeAccessible = true) {
            !it.isStatic && it.name == "measureText" &&
                it.parameterCount == 1 && it.parameterTypes[0] == String::class.java
        }.singleOrNull() ?: return false

        val floatType = classOf<Float>()
        val booleanType = classOf<Boolean>()
        val drawTextMethod = KavaMemberLookup.declaredMethods(cronCanvasClass, makeAccessible = true) {
            !it.isStatic && it.name == "drawText" &&
                it.parameterCount == 4 &&
                it.parameterTypes[0] == String::class.java &&
                it.parameterTypes[1] == floatType &&
                it.parameterTypes[2] == floatType &&
                it.parameterTypes[3] == booleanType
        }.singleOrNull() ?: return false

        fun readFields(target: Any): HostChronosCanvasOptimizer.CanvasFields? {
            val androidCanvas = canvasField.get(target) as? Canvas ?: return null
            val paint = paintField.get(target) as? TextPaint ?: return null
            val matrix = matrixField.get(target) as? Matrix ?: return null
            val alignment = alignmentField.get(target) as? Layout.Alignment ?: return null
            return HostChronosCanvasOptimizer.CanvasFields(
                bitmap = bitmapField.get(target),
                canvas = androidCanvas,
                paint = paint,
                matrix = matrix,
                clipPath = clipPathField.get(target) as? Path,
                maxWidth = maxWidthField.getFloat(target),
                alignment = alignment,
                fillColor = fillColorField.getInt(target),
                strokeColor = strokeColorField.getInt(target)
            )
        }

        val optimizer = HostChronosCanvasOptimizer(
            onFirstFastMeasure = {
                environment.reportRuntimeEvidence(ID, FeatureRuntimeStage.APPLIED)
                environment.logInfo("host_runtime_opt_chronos_measure", "[BIL] 已启用 Chronos Canvas 文本测量缓存与单行快路径")
            },
            onFirstFastDraw = {
                environment.reportRuntimeEvidence(ID, FeatureRuntimeStage.APPLIED)
                environment.logInfo("host_runtime_opt_chronos_draw", "[BIL] 已启用 Chronos Canvas 文本直绘快路径")
            }
        )

        return runCatching {
            environment.registrar.exact(
                "$ID.chronos_canvas_measure_text",
                measureTextMethod.declaringClass,
                measureTextMethod.name,
                String::class.java
            ) {
                before {
                    val target = instance ?: return@before
                    val text = argOrNull(0) as? String ?: return@before
                    val fields = readFields(target) ?: return@before
                    val rect = optimizer.measureText(text, fields) ?: return@before
                    result = rect
                }
            }
            environment.registrar.exact(
                "$ID.chronos_canvas_draw_text",
                drawTextMethod.declaringClass,
                drawTextMethod.name,
                String::class.java,
                floatType,
                floatType,
                booleanType
            ) {
                before {
                    val target = instance ?: return@before
                    val text = argOrNull(0) as? String ?: return@before
                    val x = argOrNull(1) as? Float ?: return@before
                    val y = argOrNull(2) as? Float ?: return@before
                    val isStroke = argOrNull(3) as? Boolean ?: return@before
                    val fields = readFields(target) ?: return@before
                    if (optimizer.drawText(text, x, y, isStroke, fields)) {
                        result = null
                    }
                }
            }
        }.onFailure { throwable ->
            environment.logError("host_runtime_opt_chronos_canvas", "[BIL] Chronos Canvas 文本优化注册失败: $throwable")
        }.isSuccess
    }

    private fun installAvifDecodeThreadOptimization(
        environment: HookEnvironment,
        loader: ClassLoader
    ): Boolean {
        val intType = classOf<Int>()
        val boolType = classOf<Boolean>()
        val logged = AtomicBoolean(false)

        fun hookDecodeMethod(hookTag: String, className: String, onlyIfNative: Boolean): Boolean {
            val clazz = KavaMemberLookup.classOrNull(loader, className) ?: return false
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
            return runCatching {
                environment.registrar.exact(
                    hookTag,
                    decodeMethod.declaringClass,
                    decodeMethod.name,
                    ByteBuffer::class.java,
                    intType,
                    Bitmap::class.java,
                    intType
                ) {
                    before {
                        val requested = argOrNull(3) as? Int ?: return@before
                        if (requested <= 1) return@before
                        val bitmap = argOrNull(2) as? Bitmap ?: return@before
                        val width = bitmap.width
                        val height = bitmap.height
                        val capped = HostRuntimeOptimizationPolicy.resolveAvifDecodeMaxThreads(
                            width = width,
                            height = height,
                            requestedThreads = requested
                        )
                        if (capped == requested) return@before
                        args[3] = capped
                        if (logged.compareAndSet(false, true)) {
                            environment.reportRuntimeEvidence(ID, FeatureRuntimeStage.APPLIED)
                            environment.logInfo(
                                "host_runtime_opt_avif_threads",
                                "[BIL] 已限制 AVIF 解码线程数: ${width}x${height} $requested->$capped ($className)"
                            )
                        }
                    }
                }
            }.onFailure { throwable ->
                environment.logError(
                    "host_runtime_opt_avif_threads_err",
                    "[BIL] AVIF 解码线程数优化注册失败 ($className): $throwable"
                )
            }.isSuccess
        }

        val hookedNative = hookDecodeMethod(
            hookTag = "$ID.native_avif_decode",
            className = NATIVE_AVIF_DECODER_CLASS,
            onlyIfNative = false
        )
        // 9.16.1 中 OriginAvifDecoder.decode 直接转发至 NativeAvifDecoder.decode；
        // 仅在旧版本缺失 NativeAvifDecoder 或 OriginAvifDecoder 自身直接声明 native decode 时补挂，避免双跳板。
        val hookedOrigin = hookDecodeMethod(
            hookTag = "$ID.origin_avif_decode",
            className = ORIGIN_AVIF_DECODER_CLASS,
            onlyIfNative = hookedNative
        )
        return hookedNative || hookedOrigin
    }

    private fun resolveHostKotlinUnit(loader: ClassLoader): Any? {
        val unitClass = KavaMemberLookup.classOrNull(loader, KOTLIN_UNIT_CLASS) ?: return null
        val instanceField: Field = KavaMemberLookup.fieldOrNull(unitClass, "INSTANCE")
            ?.takeIf { it.isStatic && it.makeAccessible() } ?: return null
        return runCatching { instanceField.get(null) }.getOrNull()
    }

    companion object {
        const val ID = "host_runtime_opt"
        private const val CHANNEL_STATUS = "host_runtime_opt_status"
        private const val GROUP_FEE_MMA = "fee_mma"
        private const val GROUP_BLOG = "blog"
        private const val GROUP_FRESCO = "fresco"
        private const val GROUP_INLINE_PLAYER = "inline_player"
        private const val GROUP_BLCONFIG_DD = "blconfig_dd"
        private const val GROUP_NEURON = "neuron"
        private const val GROUP_CHRONOS = "chronos"
        private const val GROUP_AVIF = "avif"
        private val RUNTIME_GROUPS = arrayOf(
            GROUP_FEE_MMA,
            GROUP_BLOG,
            GROUP_FRESCO,
            GROUP_INLINE_PLAYER,
            GROUP_BLCONFIG_DD,
            GROUP_NEURON,
            GROUP_CHRONOS,
            GROUP_AVIF
        )
        private const val PART_FEE_MMA_PROCESSOR = "processor"
        private const val PART_FEE_MMA_FACADE = "facade"
        private const val PART_FEE_MMA_BASE_REPORTER = "base_reporter"
        private const val PART_FEE_MMA_TOUCH_SPOT = "touch_spot"
        private const val PART_AD_UI_DISPATCHER = "ad_ui_dispatcher"
        private const val PART_AD_UI_QUEUE = "ad_ui_queue"
        private const val KOTLIN_UNIT_CLASS = "kotlin.Unit"
        private const val AD_TOUCH_SPOT_LAMBDA_CLASS =
            "com.bilibili.ad.core.report.fee_mma.AdTouchSpotReportKt\$launch\$1\$1"
        private const val BLOG_CLASS = "tv.danmaku.android.log.BLog"
        private const val BLOG_LOG_SETTING_CLASS = "tv.danmaku.android.log.LogSetting"
        private const val BLOG_NATIVE_LOGGER_CLASS = "tv.danmaku.android.log.internal.NativeLogger"
        private const val FRESCO_DISK_CACHE_CLASS = "com.facebook.cache.disk.DiskStorageCache"
        private const val FRESCO_EVICTION_REASON_CLASS =
            "com.facebook.cache.common.CacheEventListener\$EvictionReason"
        private const val FRESCO_DEFAULT_DISK_STORAGE_CLASS = "com.facebook.cache.disk.DefaultDiskStorage"
        private const val DEFAULT_FRESCO_SIZE_UPDATE_PERIOD_MS = 30L * 60L * 1000L
        private const val INLINE_PLAY_ITEM_CLASS = "com.bilibili.inline.card.IInlinePlayItem"
        private const val BASE_PEGASUS_PLAYER_DATA_CLASS = "com.bilibili.pegasus.data.base.BasePegasusPlayerData"
        private const val LEGACY_BASE_PEGASUS_PLAYER_DATA_CLASS = "com.bilibili.pegasus.data.base.a"
        private const val BASE_PLAYER_ITEM_CLASS = "com.bilibili.pegasus.api.modelv2.BasePlayerItem"
        private const val PLAYER_PARAMS_BUILDER_CLASS = "com.bilibili.pegasus.common.inline.PlayerParamsBuilderKt"
        private const val GDYNAMIC_CONFIG_CLASS = "com.bilibili.gripper.api.blconfig.GDynamicConfig"
        private val BLCONFIG_INIT_TASK_OWNER_CANDIDATES = arrayOf(
            "com.bilibili.gripper.container.blconfig.BLConfigInitTaskKt",
            "com.bilibili.gripper.container.blconfig.BLConfigInitTask"
        )

        private fun feeMmaPartFor(family: HostPerfOptimizationAdapter.Family): String = when (family) {
            HostPerfOptimizationAdapter.Family.FEE_MMA_PROCESSOR -> PART_FEE_MMA_PROCESSOR
            HostPerfOptimizationAdapter.Family.FEE_MMA_FACADE -> PART_FEE_MMA_FACADE
            HostPerfOptimizationAdapter.Family.FEE_MMA_BASE_REPORTER -> PART_FEE_MMA_BASE_REPORTER
            HostPerfOptimizationAdapter.Family.AD_UI_EVENT_DISPATCHER -> PART_AD_UI_DISPATCHER
            HostPerfOptimizationAdapter.Family.AD_UI_EVENT_QUEUE -> PART_AD_UI_QUEUE
            else -> ""
        }
        private const val CONFIG_MANAGER_CLASS = "com.bilibili.lib.blconfig.ConfigManager"
        private const val CONFIG_MANAGER_COMPANION_CLASS = "com.bilibili.lib.blconfig.ConfigManager\$Companion"
        private const val CONFIG_USER_DELEGATE_CLASS = "com.bilibili.lib.blconfig.ConfigManager\$UserDelegate"
        private const val OVERRIDE_FF_CLASS = "com.bilibili.lib.blconfig.internal.OverrideFF"
        private const val OVERRIDE_CONFIG_CLASS = "com.bilibili.lib.blconfig.internal.OverrideConfig"
        private const val DD_CONTAINER_CLASS = "kntr.base.dd.impl.internal.container.DDContainer"
        private const val DD_PROPERTY_CENTER_CLASS = "kntr.base.dd.impl.internal.property.PropertyCenter"
        private const val DD_DECISION_CENTER_CLASS = "kntr.base.dd.impl.internal.decide.DecisionCenter"
        private const val DD_DATA_CENTER_FLOW_CLASS = "kntr.base.dd.impl.internal.data.DateCenterFlow"
        private const val DD_VERSION_CLASS = "kntr.base.dd.IDeviceDecision\$Version"
        private const val OKHTTP_REPORTER_CLASS = "tv.danmaku.bili.report.biz.api.consume.OkHttpReporter"
        private const val NEURONS_CLASS = "com.bilibili.lib.neuron.api.Neurons"
        private const val NEURON_EVENT_FILTER_CLASS =
            "com.bilibili.lib.neuron.core.interceptors.EventFilterInterceptor"
        private const val NEURON_EVENT_INTERFACE = "com.bilibili.lib.neuron.api.Event"
        private const val CHRONOS_CANVAS_CLASS = "com.bilibili.cron.Canvas"
        private const val NATIVE_AVIF_DECODER_CLASS = "kntr.base.avif.jni.NativeAvifDecoder"
        private const val ORIGIN_AVIF_DECODER_CLASS = "com.bilibili.lib.image2.fresco.decode.avif.OriginAvifDecoder"
        private const val KOTLIN_FUNCTION0_CLASS = "kotlin.jvm.functions.Function0"
        private const val KOTLIN_CONTINUATION_CLASS = "kotlin.coroutines.Continuation"
        private val NO_FIELD_SENTINEL = Any()
        private val NEURON_PURE_TELEMETRY_METHODS = setOf(
            "trackImage",
            "trackNet",
            "track",
            "trackT",
            "trackTInCurrentProcess",
            "reportIjk",
            "reportTracker",
            "reportH5Tracker"
        )
        private val INLINE_PLAY_ITEM_INNER_SUFFIXES = arrayOf("a", "b", "c", "d", "1", "2")
    }
}

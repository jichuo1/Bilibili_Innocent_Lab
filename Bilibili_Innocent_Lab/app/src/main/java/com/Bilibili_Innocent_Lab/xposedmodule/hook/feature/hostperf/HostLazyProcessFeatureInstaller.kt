// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.hostperf

import android.app.Activity
import android.app.Application
import android.appwidget.AppWidgetManager
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Bundle
import android.os.SystemClock
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.HostPerfOptimizationAdapter
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.HostPerfOptimizationPoints
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.FeatureInstallCoordinator
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.FeatureInstallResult
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.FeatureInstaller
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.FeatureRuntimeStage
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.HookEnvironment
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.reportRuntimeEvidence
import com.Bilibili_Innocent_Lab.xposedmodule.hook.modern.ReflectAccess
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.HostThreadGuard
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.KavaMemberLookup
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.ref.isStatic
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.ref.makeAccessible
import io.github.jichuo1.meguviz.hook.api.ParameterAccess
import java.lang.ref.WeakReference
import java.lang.reflect.Field
import java.lang.reflect.Method
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

/**
 * 宿主子进程懒启动优化（默认关闭，独立开关 `host_perf_lazy_process`，与宿主 UI 省电开关完全解耦）。
 *
 * 仅保留经零信任审计通过的 4 个低风险单元（已移除同进程存储代理、UA 改写、视频/游戏/广告下载拦截）：
 * 1. `preheat`：跳过冷启 `PreheatMiniRuntimeXKt.preheatMiniRuntimeX`；
 * 2. `prewarm_web`：拦截 `SmallAppService`/`NeulService` 及显式 `action_preload_by_url(s)` 的
 *    `MallPreloadService`（放行 `action == null` 及其他业务动作）；
 * 3. `kdownloader`：通过 `HostPerfOptimizationAdapter` 定位 `provideIDownloader`，2 参重载读
 *    `KDownloaderFeature.getEnableKmpDownloader()` 带短 TTL 缓存与异常/`null` fail-open；
 * 4. `widget_broadcast`：`ContextImpl.sendBroadcast` 热路径零同步 IPC，仅消费后台异步刷新的
 *    `AppWidgetManager` 快照，并在缓存未就绪、过期、非权威、显式添加/引导动作及后台回前台时 fail-open 重刷。
 */
internal class HostLazyProcessFeatureInstaller(
    private val enabled: Boolean,
    private val hostPerfOptProvider: () -> HostPerfOptimizationPoints? = { null },
    private val clockMs: () -> Long = { safeElapsedRealtime() },
    private val widgetCache: AsyncWidgetInventoryCache = AsyncWidgetInventoryCache(clockMs = clockMs)
) : FeatureInstaller {

    override val id: String = ID

    @Volatile
    var requiresAdaptationRetry: Boolean = false
        private set

    @Volatile
    private var adaptationFinished: Boolean = false

    private val installedGroups = linkedSetOf<String>()
    private val failedGroups = linkedSetOf<String>()
    private val installedWidgetMethods = linkedSetOf<String>()
    private var prewarmStartInstalled = false
    private var prewarmBindInstalled = false
    private val widgetLifecycleInitialized = AtomicBoolean(false)
    private val adaptedReported = AtomicBoolean(false)

    private val preheatBreaker = HostPerfHookSupport.CircuitBreaker()
    private val prewarmWebBreaker = HostPerfHookSupport.CircuitBreaker()
    private val kDownloaderBreaker = HostPerfHookSupport.CircuitBreaker()
    private val widgetBreaker = HostPerfHookSupport.CircuitBreaker()

    private val preheatApplied = AtomicBoolean(false)
    private val prewarmObserved = AtomicBoolean(false)
    private val prewarmApplied = AtomicBoolean(false)
    private val kDownloaderObserved = AtomicBoolean(false)
    private val kDownloaderApplied = AtomicBoolean(false)
    private val kDownloaderFlagErrLogged = AtomicBoolean(false)
    private val widgetObserved = AtomicBoolean(false)
    private val widgetApplied = AtomicBoolean(false)

    fun markAdaptationFinished() {
        adaptationFinished = true
        requiresAdaptationRetry = false
    }

    /**
     * 末次适配重试：先标记 `adaptationFinished = true` 再重跑 `installAll`，
     * 保证本次返回值直接体现真实 `complete` 状态，避免自相矛盾。
     */
    fun retryAdaptation(coordinator: FeatureInstallCoordinator) {
        if (!requiresAdaptationRetry) return
        adaptationFinished = true
        requiresAdaptationRetry = false
        coordinator.installAll(listOf(this))
    }

    fun release() {
        widgetCache.release()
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
        val pendingGroups = runInstallPasses(environment, loader, points)
        requiresAdaptationRetry = !adaptationFinished && pendingGroups.isNotEmpty()

        val coverage = HostPerfHookSupport.UnitCoverage(LAZY_GROUPS.size)
        for (group in LAZY_GROUPS) {
            when {
                group in installedGroups -> coverage.recordSuccess()
                group in pendingGroups && !adaptationFinished -> Unit
                group in failedGroups -> coverage.recordFailure()
            }
        }

        val result = coverage.toInstallResult(pendingAdaptation = requiresAdaptationRetry)
        if (coverage.installedUnits > 0) {
            HostPerfHookSupport.reportOnce(adaptedReported, environment, ID, FeatureRuntimeStage.ADAPTED)
            environment.reportStatus(CHANNEL_STATUS, "installed:${coverage.installedUnits}/${coverage.totalUnits}")
            environment.logInfo(
                "host_perf_lazy_installed_${coverage.installedUnits}",
                "[BIL] 宿主子进程懒启动优化已安装: ${coverage.installedUnits}/${coverage.totalUnits}"
            )
        } else {
            environment.reportStatus(
                CHANNEL_STATUS,
                if (requiresAdaptationRetry) "pending-adapt" else "not-applicable-host"
            )
        }
        return result
    }

    private fun runInstallPasses(
        environment: HookEnvironment,
        loader: ClassLoader,
        points: HostPerfOptimizationPoints?
    ): Set<String> {
        val pending = linkedSetOf<String>()
        for (group in LAZY_GROUPS) {
            if (group in installedGroups) continue
            when (group) {
                GROUP_PREHEAT -> recordGroupOutcome(group, installPreheatMiniRuntimeCut(environment))
                GROUP_PREWARM_WEB -> recordGroupOutcome(group, installPrewarmWebServiceCut(environment))
                GROUP_KDOWNLOADER -> {
                    val outcome = installKDownloaderLazyBind(environment, loader, points)
                    when (outcome) {
                        GroupOutcome.INSTALLED -> {
                            installedGroups += group
                            failedGroups -= group
                        }
                        GroupOutcome.PENDING_ADAPT -> pending += group
                        GroupOutcome.FAILED -> failedGroups += group
                    }
                }
                GROUP_WIDGET_BROADCAST -> recordGroupOutcome(group, installUnusedWidgetBroadcastCut(environment))
            }
        }
        return pending
    }

    private fun recordGroupOutcome(group: String, installed: Boolean) {
        if (installed) {
            installedGroups += group
            failedGroups -= group
        } else {
            failedGroups += group
        }
    }

    private enum class GroupOutcome {
        INSTALLED,
        PENDING_ADAPT,
        FAILED
    }

    private fun installPreheatMiniRuntimeCut(environment: HookEnvironment): Boolean {
        val hookKey = "$ID.preheat_mini_runtime_x"
        val preheatClass = HostPerfHookSupport.resolveClassTracked(
            environment,
            "$ID.preheat_owner",
            PREHEAT_MINI_RUNTIME_CLASS
        ) ?: return false

        val method = KavaMemberLookup.declaredMethods(preheatClass, makeAccessible = true) {
            it.isStatic && it.name == "preheatMiniRuntimeX" && it.parameterCount == 2
        }.singleOrNull() ?: run {
            environment.hookPoints.markFailed(hookKey, null, NoSuchMethodException("preheatMiniRuntimeX#2"))
            HostPerfHookSupport.logSanitizedError(
                env = environment,
                featureId = ID,
                key = "${hookKey}_missing",
                summary = "preheatMiniRuntimeX(arity=2) missing or ambiguous",
                reportRuntimeError = true
            )
            return false
        }

        return HostPerfHookSupport.registerExactGuarded(
            env = environment,
            featureId = ID,
            hookKey = hookKey,
            method = method,
            access = ParameterAccess.NO_ARGS,
            breaker = preheatBreaker,
            before = before@{
                result = null
                HostPerfHookSupport.reportOnce(
                    preheatApplied,
                    environment,
                    ID,
                    FeatureRuntimeStage.APPLIED,
                    "host_perf_lazy_preheat",
                    "[BIL] 已跳过冷启动 MiniRuntimeX 预热"
                )
            }
        )
    }

    private fun installPrewarmWebServiceCut(environment: HookEnvironment): Boolean {
        val contextImplClass = HostPerfHookSupport.resolveClassTracked(
            environment,
            "$ID.context_impl",
            CONTEXT_IMPL_CLASS
        ) ?: return false

        val startKey = "$ID.context_start_service"
        if (!prewarmStartInstalled) {
            val startService = KavaMemberLookup.methodOrNull(contextImplClass, "startService", Intent::class.java)
                ?.takeIf { !it.isStatic && it.makeAccessible() }
                ?: run {
                    environment.hookPoints.markFailed(startKey, null, NoSuchMethodException("startService(Intent)"))
                    HostPerfHookSupport.logSanitizedError(
                        env = environment,
                        featureId = ID,
                        key = "${startKey}_missing",
                        summary = "ContextImpl.startService(Intent) missing",
                        reportRuntimeError = true
                    )
                    return false
                }

            prewarmStartInstalled = HostPerfHookSupport.registerExactGuarded(
                env = environment,
                featureId = ID,
                hookKey = startKey,
                method = startService,
                access = ParameterAccess.READ_ARGS_VIEW,
                breaker = prewarmWebBreaker,
                before = before@{
                    val intent = argOrNull(0) as? Intent ?: return@before
                    val component = intent.component
                    val componentPkg = component?.packageName
                    val componentName = component?.className
                    if (!HostLazyProcessPolicy.isPrewarmWebServiceCandidate(componentPkg, componentName)) {
                        return@before
                    }
                    HostPerfHookSupport.reportOnce(prewarmObserved, environment, ID, FeatureRuntimeStage.OBSERVED)
                    if (HostLazyProcessPolicy.shouldSkipPrewarmWebService(componentPkg, componentName, intent.action)) {
                        result = component
                        HostPerfHookSupport.reportOnce(
                            prewarmApplied,
                            environment,
                            ID,
                            FeatureRuntimeStage.APPLIED,
                            "host_perf_lazy_web_start",
                            "[BIL] 已拦截冷启动 :web 预热服务: $componentName"
                        )
                    }
                }
            )
        }
        if (!prewarmStartInstalled) return false

        val bindKey = "$ID.context_bind_service"
        if (!prewarmBindInstalled) {
            val bindService = KavaMemberLookup.methodOrNull(
                contextImplClass,
                "bindService",
                Intent::class.java,
                ServiceConnection::class.java,
                Int::class.javaPrimitiveType!!
            )?.takeIf { !it.isStatic && it.makeAccessible() }
            if (bindService == null) {
                environment.hookPoints.markFailed(
                    bindKey,
                    null,
                    NoSuchMethodException("bindService(Intent,ServiceConnection,int)")
                )
                HostPerfHookSupport.logSanitizedError(
                    env = environment,
                    featureId = ID,
                    key = "${bindKey}_missing",
                    summary = "ContextImpl.bindService missing",
                    reportRuntimeError = true
                )
                return false
            }

            prewarmBindInstalled = HostPerfHookSupport.registerExactGuarded(
                env = environment,
                featureId = ID,
                hookKey = bindKey,
                method = bindService,
                access = ParameterAccess.READ_ARGS_VIEW,
                breaker = prewarmWebBreaker,
                before = before@{
                    val intent = argOrNull(0) as? Intent ?: return@before
                    val component = intent.component
                    val componentPkg = component?.packageName
                    val componentName = component?.className
                    if (!HostLazyProcessPolicy.isPrewarmWebServiceCandidate(componentPkg, componentName)) {
                        return@before
                    }
                    HostPerfHookSupport.reportOnce(prewarmObserved, environment, ID, FeatureRuntimeStage.OBSERVED)
                    if (HostLazyProcessPolicy.shouldSkipPrewarmWebService(componentPkg, componentName, intent.action)) {
                        result = false
                        HostPerfHookSupport.reportOnce(
                            prewarmApplied,
                            environment,
                            ID,
                            FeatureRuntimeStage.APPLIED,
                            "host_perf_lazy_web_bind",
                            "[BIL] 已拦截冷启动 :web 预热绑定: $componentName"
                        )
                    }
                }
            )
        }
        return prewarmStartInstalled && prewarmBindInstalled
    }

    private class KDownloaderFeatureAccessor(
        private val instanceField: Field,
        private val getter: Method
    ) {
        @Volatile
        private var cachedFlag: Int = FLAG_UNKNOWN

        @Volatile
        private var cachedAtMs: Long = 0L

        fun readEnableKmp(nowMs: Long): Boolean? {
            if (nowMs > 0L && cachedAtMs > 0L && nowMs >= cachedAtMs &&
                nowMs - cachedAtMs < FEATURE_FLAG_TTL_MS && cachedFlag != FLAG_UNKNOWN
            ) {
                return cachedFlag == FLAG_TRUE
            }
            val value = try {
                val instance = instanceField.get(null) ?: return clearAndNull()
                getter.invoke(instance) as? Boolean ?: return clearAndNull()
            } catch (_: Throwable) {
                return clearAndNull()
            }
            if (nowMs > 0L) {
                cachedFlag = if (value) FLAG_TRUE else FLAG_FALSE
                cachedAtMs = nowMs
            } else {
                cachedFlag = FLAG_UNKNOWN
                cachedAtMs = 0L
            }
            return value
        }

        private fun clearAndNull(): Boolean? {
            cachedFlag = FLAG_UNKNOWN
            cachedAtMs = 0L
            return null
        }

        private companion object {
            const val FLAG_UNKNOWN = -1
            const val FLAG_FALSE = 0
            const val FLAG_TRUE = 1
            const val FEATURE_FLAG_TTL_MS = 5_000L
        }
    }

    private fun installKDownloaderLazyBind(
        environment: HookEnvironment,
        loader: ClassLoader,
        points: HostPerfOptimizationPoints?
    ): GroupOutcome {
        val ownerKey = "$ID.kdownloader_provider"
        val providerClass = HostPerfOptimizationAdapter.resolveClass(
            loader,
            HostPerfOptimizationAdapter.Family.KDOWNLOADER_PROVIDER,
            points
        )
        if (providerClass == null) {
            if (!adaptationFinished && HostPerfOptimizationAdapter.applicable(
                    loader,
                    HostPerfOptimizationAdapter.Family.KDOWNLOADER_PROVIDER
                )
            ) {
                return GroupOutcome.PENDING_ADAPT
            }
            environment.hookPoints.markFailed(ownerKey, null, ClassNotFoundException("kdownloader_provider"))
            return GroupOutcome.FAILED
        }

        val iDownloaderClass = HostPerfHookSupport.resolveClassTracked(
            environment,
            "$ID.kdownloader_interface",
            HostPerfOptimizationAdapter.KDOWNLOADER_INTERFACE
        ) ?: return GroupOutcome.FAILED

        val method = HostPerfOptimizationAdapter.findProvideIDownloaderMethod(providerClass, iDownloaderClass)
            ?: run {
                environment.hookPoints.markFailed(
                    "$ID.kdownloader_provide",
                    null,
                    NoSuchMethodException("provideIDownloader")
                )
                return GroupOutcome.FAILED
            }

        val isTwoParam = method.parameterCount == 2
        val featureAccessor = if (isTwoParam) resolveKDownloaderFeatureAccessor(environment, loader) else null
        if (isTwoParam && featureAccessor == null) return GroupOutcome.FAILED

        val hookKey = "$ID.kdownloader_${HostPerfHookSupport.methodSignatureTag(method)}"
        val ok = HostPerfHookSupport.registerExactGuarded(
            env = environment,
            featureId = ID,
            hookKey = hookKey,
            method = method,
            access = ParameterAccess.READ_ARGS_VIEW,
            breaker = kDownloaderBreaker,
            before = before@{
                val primary = argOrNull(0) ?: return@before
                HostPerfHookSupport.reportOnce(kDownloaderObserved, environment, ID, FeatureRuntimeStage.OBSERVED)
                val fallback = if (isTwoParam) argOrNull(1) else null
                val enableKmp = if (isTwoParam) {
                    val value = featureAccessor?.readEnableKmp(clockMs())
                    if (value == null) {
                        kDownloaderBreaker.recordFailure()
                        if (kDownloaderFlagErrLogged.compareAndSet(false, true)) {
                            HostPerfHookSupport.logSanitizedError(
                                env = environment,
                                featureId = ID,
                                key = "${ID}_kdownloader_flag_failopen",
                                summary = "KDownloaderFeature flag unavailable; fail-open",
                                reportRuntimeError = true
                            )
                        }
                        return@before
                    }
                    value
                } else {
                    null
                }
                val chosen = HostLazyProcessPolicy.chooseKDownloader(isTwoParam, primary, fallback, enableKmp)
                    ?: return@before
                result = chosen
                HostPerfHookSupport.reportOnce(
                    kDownloaderApplied,
                    environment,
                    ID,
                    FeatureRuntimeStage.APPLIED,
                    "host_perf_lazy_kdownloader",
                    "[BIL] 已延迟冷启动 KDownloadService 预绑定"
                )
            }
        )
        return if (ok) GroupOutcome.INSTALLED else GroupOutcome.FAILED
    }

    private fun resolveKDownloaderFeatureAccessor(
        environment: HookEnvironment,
        loader: ClassLoader
    ): KDownloaderFeatureAccessor? {
        val featureClass = HostPerfHookSupport.resolveClassTracked(
            environment,
            "$ID.kdownloader_feature",
            HostPerfOptimizationAdapter.KDOWNLOADER_FEATURE
        ) ?: return null
        val instanceField = HostPerfHookSupport.resolveFieldTracked(
            environment,
            "$ID.kdownloader_feature_instance",
            featureClass,
            "INSTANCE"
        )?.takeIf { it.isStatic } ?: run {
            environment.hookPoints.markFailed(
                "$ID.kdownloader_feature_instance",
                null,
                NoSuchFieldException("INSTANCE")
            )
            return null
        }
        val getter = KavaMemberLookup.declaredMethods(featureClass, makeAccessible = true) {
            !it.isStatic &&
                it.name == "getEnableKmpDownloader" &&
                it.parameterCount == 0 &&
                it.returnType == Boolean::class.javaPrimitiveType
        }.singleOrNull() ?: run {
            environment.hookPoints.markFailed(
                "$ID.kdownloader_feature_getter",
                null,
                NoSuchMethodException("getEnableKmpDownloader")
            )
            return null
        }
        return KDownloaderFeatureAccessor(instanceField, getter)
    }

    private fun installUnusedWidgetBroadcastCut(environment: HookEnvironment): Boolean {
        val contextImplClass = HostPerfHookSupport.resolveClassTracked(
            environment,
            "$ID.widget_context_impl",
            CONTEXT_IMPL_CLASS
        ) ?: return false

        val send1 = KavaMemberLookup.methodOrNull(contextImplClass, "sendBroadcast", Intent::class.java)
            ?.takeIf { !it.isStatic && it.makeAccessible() }
        val send2 = KavaMemberLookup.methodOrNull(
            contextImplClass,
            "sendBroadcast",
            Intent::class.java,
            String::class.java
        )?.takeIf { !it.isStatic && it.makeAccessible() }
        if (send1 == null) {
            environment.hookPoints.markFailed(
                "$ID.widget_sendBroadcast_1",
                null,
                NoSuchMethodException("sendBroadcast(Intent)")
            )
        }
        if (send2 == null) {
            environment.hookPoints.markFailed(
                "$ID.widget_sendBroadcast_2",
                null,
                NoSuchMethodException("sendBroadcast(Intent,String)")
            )
        }
        val methods = listOfNotNull(send1, send2)
        if (methods.isEmpty()) return false

        for (method in methods) {
            val hookKey = "$ID.widget_${HostPerfHookSupport.methodSignatureTag(method)}"
            if (hookKey in installedWidgetMethods) continue
            val ok = HostPerfHookSupport.registerExactGuarded(
                env = environment,
                featureId = ID,
                hookKey = hookKey,
                method = method,
                access = ParameterAccess.READ_ARGS_VIEW,
                breaker = widgetBreaker,
                before = before@{
                    val intent = argOrNull(0) as? Intent ?: return@before
                    val component = intent.component
                    val targetPackage = intent.`package` ?: component?.packageName
                    val decision = HostLazyProcessPolicy.decideWidgetBroadcast(
                        targetPackage = targetPackage,
                        componentClassName = component?.className,
                        action = intent.action,
                        snapshot = widgetCache.snapshot,
                        nowMs = clockMs()
                    )
                    when (decision) {
                        HostLazyProcessPolicy.WidgetBroadcastDecision.ALLOW -> Unit
                        HostLazyProcessPolicy.WidgetBroadcastDecision.ALLOW_AND_REFRESH -> {
                            HostPerfHookSupport.reportOnce(widgetObserved, environment, ID, FeatureRuntimeStage.OBSERVED)
                            widgetCache.requestRefreshAsync(environment, force = false)
                        }
                        HostLazyProcessPolicy.WidgetBroadcastDecision.ALLOW_AND_INVALIDATE_REFRESH -> {
                            HostPerfHookSupport.reportOnce(widgetObserved, environment, ID, FeatureRuntimeStage.OBSERVED)
                            widgetCache.invalidateAndRefreshAsync(environment)
                        }
                        HostLazyProcessPolicy.WidgetBroadcastDecision.SKIP -> {
                            HostPerfHookSupport.reportOnce(widgetObserved, environment, ID, FeatureRuntimeStage.OBSERVED)
                            result = null
                            HostPerfHookSupport.reportOnce(
                                widgetApplied,
                                environment,
                                ID,
                                FeatureRuntimeStage.APPLIED,
                                "host_perf_lazy_widget_cut",
                                "[BIL] 已跳过无桌面实例的 :widgetProvider 自发广播"
                            )
                        }
                    }
                }
            )
            if (ok) installedWidgetMethods += hookKey
        }

        if (installedWidgetMethods.isNotEmpty() && widgetLifecycleInitialized.compareAndSet(false, true)) {
            widgetCache.bindLifecycleIfAvailable(environment)
            widgetCache.requestRefreshAsync(environment, force = true)
            environment.postToMain?.invoke {
                HostThreadGuard.run("host_perf_lazy.widget_lifecycle_bind") {
                    widgetCache.bindLifecycleIfAvailable(environment)
                }
            }
        }
        return methods.size == 2 && installedWidgetMethods.size == 2
    }

    /**
     * 异步桌面小组件状态快照缓存（严禁在 `ContextImpl.sendBroadcast` 等 Hook 回调内做同步 IPC）。
     *
     * 刷新触发来源：
     * 1. 安装完成后的首次后台拉取；
     * 2. 宿主从后台返回前台（Activity 0 -> >0）时立即失效并后台重刷；
     * 3. 命中系统或显式添加/固定/引导广播动作时立即失效并后台重刷；
     * 4. 快照超过 TTL（30s）或非权威状态时 fail-open 放行并节流后台重刷。
     */
    internal class AsyncWidgetInventoryCache(
        private val clockMs: () -> Long = { safeElapsedRealtime() },
        private val fetcher: ((Context?) -> HostLazyProcessPolicy.WidgetInventorySnapshot?)? = null,
        private val taskRunner: ((Runnable) -> Unit)? = null
    ) {
        @Volatile
        var snapshot: HostLazyProcessPolicy.WidgetInventorySnapshot? = null
            private set

        private val refreshInFlight = AtomicBoolean(false)
        private val pendingRerun = AtomicBoolean(false)
        private val refreshGeneration = AtomicLong(0L)
        private val lastRefreshAttemptMs = AtomicLong(0L)
        private val appContextRef = AtomicReference<WeakReference<Context>?>(null)
        private val lifecycleAppRef = AtomicReference<WeakReference<Application>?>(null)
        private val lifecycleCallbacksRef = AtomicReference<Application.ActivityLifecycleCallbacks?>(null)
        private val startedActivityCount = AtomicInteger(0)
        private val refreshErrLogged = AtomicBoolean(false)
        private val executorLock = Any()

        @Volatile
        private var executor: ExecutorService? = null

        fun bindLifecycleIfAvailable(environment: HookEnvironment) {
            val app = ReflectAccess.currentApplication() ?: return
            appContextRef.set(WeakReference(app.applicationContext ?: app))
            if (lifecycleCallbacksRef.get() != null) return
            val callbacks = object : Application.ActivityLifecycleCallbacks {
                override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
                override fun onActivityStarted(activity: Activity) {
                    HostThreadGuard.run("host_perf_lazy.widget_fg") {
                        val prev = startedActivityCount.getAndIncrement()
                        if (HostLazyProcessPolicy.shouldInvalidateWidgetCacheOnForeground(prev, prev + 1)) {
                            invalidateAndRefreshAsync(environment)
                        }
                    }
                }
                override fun onActivityResumed(activity: Activity) = Unit
                override fun onActivityPaused(activity: Activity) = Unit
                override fun onActivityStopped(activity: Activity) {
                    HostThreadGuard.run("host_perf_lazy.widget_bg") {
                        startedActivityCount.updateAndGet { cur -> if (cur > 0) cur - 1 else 0 }
                    }
                }
                override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
                override fun onActivityDestroyed(activity: Activity) = Unit
            }
            if (!lifecycleCallbacksRef.compareAndSet(null, callbacks)) return
            lifecycleAppRef.set(WeakReference(app))
            runCatching { app.registerActivityLifecycleCallbacks(callbacks) }.onFailure { throwable ->
                lifecycleCallbacksRef.compareAndSet(callbacks, null)
                lifecycleAppRef.set(null)
                HostPerfHookSupport.logSanitizedError(
                    env = environment,
                    featureId = ID,
                    key = "${ID}_widget_lifecycle_err",
                    summary = "widget foreground observer registration failed",
                    throwable = throwable,
                    reportRuntimeError = false
                )
            }
        }

        fun invalidateAndRefreshAsync(environment: HookEnvironment?) {
            refreshGeneration.incrementAndGet()
            snapshot = snapshot?.copy(authoritative = false)
            pendingRerun.set(true)
            requestRefreshAsync(environment, force = true)
        }

        fun requestRefreshAsync(environment: HookEnvironment?, force: Boolean) {
            val nowMs = clockMs()
            if (!force) {
                val last = lastRefreshAttemptMs.get()
                if (last > 0L && nowMs >= last && nowMs - last < HostLazyProcessPolicy.WIDGET_REFRESH_MIN_INTERVAL_MS) {
                    return
                }
            }
            if (!refreshInFlight.compareAndSet(false, true)) {
                if (force) pendingRerun.set(true)
                return
            }
            pendingRerun.set(false)
            val enqueuedGen = refreshGeneration.get()
            lastRefreshAttemptMs.set(nowMs)
            val task = HostThreadGuard.runnable("host_perf_lazy.widget_refresh") {
                try {
                    refreshSnapshotOnBackground(environment, enqueuedGen)
                } finally {
                    refreshInFlight.set(false)
                    if (pendingRerun.compareAndSet(true, false)) {
                        requestRefreshAsync(environment, force = true)
                    }
                }
            }
            val runner = taskRunner
            if (runner != null) {
                runCatching { runner(task) }.onFailure {
                    refreshInFlight.set(false)
                    pendingRerun.set(false)
                }
                return
            }
            val exec = getOrCreateExecutor()
            runCatching { exec.execute(task) }.onFailure {
                refreshInFlight.set(false)
                pendingRerun.set(false)
            }
        }

        private fun refreshSnapshotOnBackground(environment: HookEnvironment?, enqueuedGen: Long) {
            if (refreshGeneration.get() != enqueuedGen) return
            val customFetcher = fetcher
            val next = try {
                if (customFetcher != null) {
                    customFetcher(appContextRef.get()?.get())
                } else {
                    val context = appContextRef.get()?.get()
                        ?: ReflectAccess.currentApplication()?.let { app ->
                            val appCtx = app.applicationContext ?: app
                            appContextRef.set(WeakReference(appCtx))
                            appCtx
                        }
                        ?: return
                    queryWidgetInventory(context, clockMs())
                }
            } catch (throwable: Throwable) {
                if (throwable is VirtualMachineError) throw throwable
                if (refreshGeneration.get() == enqueuedGen) {
                    snapshot = snapshot?.copy(authoritative = false)
                }
                if (environment != null && refreshErrLogged.compareAndSet(false, true)) {
                    HostPerfHookSupport.logSanitizedError(
                        env = environment,
                        featureId = ID,
                        key = "${ID}_widget_refresh_err",
                        summary = "async widget inventory query failed; fail-open",
                        throwable = throwable,
                        reportRuntimeError = false
                    )
                }
                return
            }
            // 仅在入队至返回期间未发生失效/前后台切换时提交快照，防旧任务覆盖失效状态。
            if (refreshGeneration.get() == enqueuedGen) {
                snapshot = next
            }
        }

        // 仅在后台守护线程 bil-lazy-widget-refresh 上执行，严禁在任何 Hook 回调中调用。
        private fun queryWidgetInventory(
            context: Context,
            nowMs: Long
        ): HostLazyProcessPolicy.WidgetInventorySnapshot {
            val manager = AppWidgetManager.getInstance(context)
                ?: return HostLazyProcessPolicy.WidgetInventorySnapshot(
                    knownProviderClasses = emptySet(),
                    activeProviderClasses = emptySet(),
                    refreshedAtMs = nowMs,
                    authoritative = false
                )
            val providers = manager.getInstalledProvidersForPackage(HostLazyProcessPolicy.TARGET_PACKAGE, null)
            if (providers.isNullOrEmpty()) {
                return HostLazyProcessPolicy.WidgetInventorySnapshot(
                    knownProviderClasses = emptySet(),
                    activeProviderClasses = emptySet(),
                    refreshedAtMs = nowMs,
                    authoritative = false
                )
            }
            val known = LinkedHashSet<String>(providers.size)
            val active = LinkedHashSet<String>()
            for (info in providers) {
                val component = info?.provider ?: continue
                if (component.packageName != HostLazyProcessPolicy.TARGET_PACKAGE) continue
                known += component.className
                val ids = manager.getAppWidgetIds(component)
                if (ids != null && ids.isNotEmpty()) {
                    active += component.className
                }
            }
            return HostLazyProcessPolicy.WidgetInventorySnapshot(
                knownProviderClasses = known,
                activeProviderClasses = active,
                refreshedAtMs = nowMs,
                authoritative = known.isNotEmpty()
            )
        }

        private fun getOrCreateExecutor(): ExecutorService {
            executor?.let { return it }
            return synchronized(executorLock) {
                executor ?: Executors.newSingleThreadExecutor { runnable ->
                    Thread(runnable, "bil-lazy-widget-refresh").apply { isDaemon = true }
                }.also { executor = it }
            }
        }

        fun release() {
            val callbacks = lifecycleCallbacksRef.getAndSet(null)
            val app = lifecycleAppRef.getAndSet(null)?.get()
            if (callbacks != null && app != null) {
                try {
                    app.unregisterActivityLifecycleCallbacks(callbacks)
                } catch (_: Throwable) {
                }
            }
            val exec = synchronized(executorLock) {
                val existing = executor
                executor = null
                existing
            }
            exec?.shutdownNow()
        }
    }

    companion object {
        const val ID = "host_perf_lazy_process"
        private const val CHANNEL_STATUS = "host_perf_lazy_process_status"

        private const val GROUP_PREHEAT = "preheat"
        private const val GROUP_PREWARM_WEB = "prewarm_web"
        private const val GROUP_KDOWNLOADER = "kdownloader"
        private const val GROUP_WIDGET_BROADCAST = "widget_broadcast"

        private val LAZY_GROUPS = arrayOf(
            GROUP_PREHEAT,
            GROUP_PREWARM_WEB,
            GROUP_KDOWNLOADER,
            GROUP_WIDGET_BROADCAST
        )

        private const val CONTEXT_IMPL_CLASS = "android.app.ContextImpl"
        private const val PREHEAT_MINI_RUNTIME_CLASS =
            "com.bilibili.gripper.container.flash.miniruntime.PreheatMiniRuntimeXKt"

        private fun safeElapsedRealtime(): Long =
            runCatching { SystemClock.elapsedRealtime() }.getOrDefault(0L)
    }
}
